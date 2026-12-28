// SPDX-License-Identifier: GPL-3.0-only
// Checks the Android apps backend against the file formats in ATL's doc/PackageState.md,
// with a fake ATL command line so no Android runtime is needed.
#include "backend.h"

#include <QDBusConnection>
#include <QDBusMessage>
#include <QDBusVirtualObject>
#include <QDir>
#include <QFile>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QSignalSpy>
#include <QTemporaryDir>
#include <QTest>
#include <QTimer>

// A real isolated session bus, with synthetic package records only.
class InventoryFixture : public QDBusVirtualObject
{
public:
	QStringList requested;
	bool denyPackages = false;
	bool denyProfiles = false;
	bool holdWork = false;
	bool privateUnlocked = false;
	bool holdPrivate = false;
	QString malformedProfile;

	QString introspect(const QString &) const override { return {}; }
	bool handleMessage(const QDBusMessage &message, const QDBusConnection &connection) override
	{
		if (message.interface() != QStringLiteral("com.oniimediaworks.rainbow.Android1"))
			return false;
		if (message.member() == QStringLiteral("ListProfiles")) {
			if (denyProfiles) {
				connection.send(message.createErrorReply(QStringLiteral("com.oniimediaworks.rainbow.Android1.Error.NotAllowed"), QStringLiteral("fixture")));
			} else {
				QJsonArray profiles{
					QJsonObject{{"id", "personal"}, {"name", "Personal"}, {"kind", "personal"}, {"state", "active"}},
					QJsonObject{{"id", "work"}, {"name", "Work"}, {"kind", "work"}, {"state", "active"}},
					QJsonObject{{"id", "secret"}, {"name", "Private"}, {"kind", "private"}, {"state", privateUnlocked ? "active" : "locked"}},
				};
				if (!malformedProfile.isEmpty())
					profiles.append(QJsonObject{{"id", malformedProfile}, {"name", "Bad"}, {"kind", "custom"}, {"state", "active"}});
				connection.send(message.createReply(QVariantList{QString::fromUtf8(QJsonDocument(profiles).toJson())}));
			}
			return true;
		}
		if (message.member() != QStringLiteral("ListPackages") || message.arguments().size() != 1)
			return false;
		const QString profile = message.arguments().first().toString();
		requested.append(profile);
		if (denyPackages) {
			connection.send(message.createErrorReply(QStringLiteral("com.oniimediaworks.rainbow.Android1.Error.NotAllowed"), QStringLiteral("fixture")));
			return true;
		}
		const QString label = profile == "personal" ? "Personal copy" : "Work copy";
		const QJsonArray apps{
			QJsonObject{{"packageName", "org.example.same"}, {"label", label}, {"versionName", "1.0"}, {"versionCode", 1}},
		};
		auto answer = [connection, message, apps]() {
			connection.send(message.createReply(QVariantList{QString::fromUtf8(QJsonDocument(apps).toJson())}));
		};
		if ((profile == "work" && holdWork) || (profile == "secret" && holdPrivate))
			QTimer::singleShot(250, this, answer);
		else
			answer();
		return true;
	}
};

class BackendTest : public QObject
{
	Q_OBJECT

	QTemporaryDir tmp;
	QString base;
	QDBusConnection bus{QStringLiteral("inventory-fixture-server")};
	InventoryFixture service;

	void readyPersonal(Backend &backend)
	{
		backend.refresh();
		QTRY_VERIFY_WITH_TIMEOUT(!backend.loading(), 5000);
		QVERIFY(backend.personalActions());
	}

	static void write(const QString &path, const QByteArray &data)
	{
		QDir().mkpath(QFileInfo(path).absolutePath());
		QFile f(path);
		QVERIFY(f.open(QIODevice::WriteOnly));
		f.write(data);
	}

	static QByteArray read(const QString &path)
	{
		QFile f(path);
		return f.open(QIODevice::ReadOnly) ? f.readAll() : QByteArray();
	}

	// A stand-in for android-translation-layer that prints what the test puts in FAKE_OUT.
	void fakeAtl(const QByteArray &stdoutText, int code)
	{
		const QString script = tmp.path() + QStringLiteral("/fake-atl");
		write(tmp.path() + QStringLiteral("/fake-out"), stdoutText);
		write(script, "#!/bin/sh\necho \"$@\" >> \"" + tmp.path().toUtf8() + "/fake-args\"\ncat \"" + tmp.path().toUtf8() +
		                  "/fake-out\"\nexit " + QByteArray::number(code) + "\n");
		QFile::setPermissions(script, QFile::ReadOwner | QFile::WriteOwner | QFile::ExeOwner);
		qputenv("ATL_PROGRAM", script.toUtf8());
	}

private slots:
	void initTestCase()
	{
		QVERIFY(tmp.isValid());
		base = tmp.path() + QStringLiteral("/data");
		QDir().mkpath(base);
		qputenv("ANDROID_APP_DATA_DIR", base.toUtf8());
		qputenv("XDG_CONFIG_HOME", (tmp.path() + QStringLiteral("/config")).toUtf8());
		// Use a separately named connection, so calls cross a real D-Bus transport.
		bus = QDBusConnection::connectToBus(QDBusConnection::SessionBus, QStringLiteral("inventory-fixture-server"));
		QVERIFY(bus.isConnected());
		QVERIFY(bus.registerService(QStringLiteral("com.oniimediaworks.rainbow.Android1")));
		QVERIFY(bus.registerVirtualObject(QStringLiteral("/com/oniimediaworks/rainbow/Android1"), &service));
	}

	void init()
	{
		service.requested.clear();
		service.denyPackages = false;
		service.denyProfiles = false;
		service.holdWork = false;
		service.privateUnlocked = false;
		service.holdPrivate = false;
		service.malformedProfile.clear();
	}

	void cleanupTestCase()
	{
		bus.unregisterObject(QStringLiteral("/com/oniimediaworks/rainbow/Android1"));
		bus.unregisterService(QStringLiteral("com.oniimediaworks.rainbow.Android1"));
		QDBusConnection::disconnectFromBus(QStringLiteral("inventory-fixture-server"));
	}

	void parsesList()
	{
		QString error;
		const QVariantList apps = Backend::parseList(R"([
			{"packageName":"org.b.app","label":"Zeta","versionName":"1.0","versionCode":3,"abis":["arm64-v8a"],"runsHere":false},
			{"packageName":"org.a.app","label":"","versionName":"2","versionCode":1},
			{"packageName":"../evil","label":"x"}
		])", &error);
		QVERIFY(error.isEmpty());
		QCOMPARE(apps.size(), 2);
		QCOMPARE(apps[0].toMap().value("label").toString(), QStringLiteral("org.a.app")); // empty label falls back, sorted
		QCOMPARE(apps[0].toMap().value("runsHereKnown").toBool(), false);
		QCOMPARE(apps[0].toMap().value("runsHere").toBool(), false);
		QCOMPARE(apps[1].toMap().value("runsHere").toBool(), false);
		Backend::parseList("not json", &error);
		QVERIFY(!error.isEmpty());
	}

	void profileInventoryCannotUsePersonalActionsAndDoesNotReadPrivateFiles()
	{
		Backend b;
		fakeAtl("[]", 0);
		readyPersonal(b);
		QCOMPARE(b.apps().size(), 1);
		QCOMPARE(b.apps().first().toMap().value("label").toString(), QStringLiteral("Personal copy"));
		QVERIFY(!b.apps().first().toMap().contains("icon"));
		QVERIFY(!b.apps().first().toMap().contains("size"));
		QVERIFY(!b.apps().first().toMap().value("runsHereKnown").toBool());
		b.selectProfile("work");
		QVERIFY(b.apps().isEmpty());
		QVERIFY(!b.personalActions());
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QCOMPARE(b.selectedProfile(), QStringLiteral("work"));
		QCOMPARE(b.apps().first().toMap().value("label").toString(), QStringLiteral("Work copy"));
		const QString file = base + "/org.example.same_/save";
		write(file, "private fixture");
		const QByteArray calls = read(tmp.path() + "/fake-args");
		b.inspect("/tmp/synthetic.apk");
		b.install("/tmp/synthetic.apk");
		b.uninstall("org.example.same", true);
		QVERIFY(!b.launch("org.example.same"));
		QVERIFY(!b.clearData("org.example.same"));
		QVERIFY(!b.clearCache("org.example.same"));
		QVERIFY(!b.setPermission("org.example.same", "camera", "allow"));
		QVERIFY(!b.setWebview("org.example.same", true));
		QVERIFY(b.installedApk("org.example.same").isEmpty());
		QVERIFY(b.iconFor("org.example.same").isEmpty());
		QVERIFY(b.storage("org.example.same").isEmpty());
		QVERIFY(b.permissionGroups("org.example.same", {"android.permission.CAMERA"}).isEmpty());
		QCOMPARE(read(file), QByteArray("private fixture"));
		QCOMPARE(read(tmp.path() + "/fake-args"), calls);
		QCOMPARE(service.requested, QStringList({"personal", "work"}));
	}

	void staleProfileReplyCannotReplaceNewSelection()
	{
		Backend b;
		readyPersonal(b);
		service.holdWork = true;
		b.selectProfile("work");
		QTRY_VERIFY_WITH_TIMEOUT(service.requested.contains("work"), 5000);
		b.selectProfile("personal");
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QCOMPARE(b.apps().first().toMap().value("label").toString(), QStringLiteral("Personal copy"));
		QTest::qWait(400);
		QCOMPARE(b.selectedProfile(), QStringLiteral("personal"));
		QCOMPARE(b.apps().first().toMap().value("label").toString(), QStringLiteral("Personal copy"));
		QVERIFY(b.personalActions());
	}

	void lockingProfileDiscardsAnOutstandingInventoryReply()
	{
		Backend b;
		service.privateUnlocked = true;
		service.holdPrivate = true;
		readyPersonal(b);
		b.selectProfile("secret");
		QTRY_VERIFY_WITH_TIMEOUT(service.requested.contains("secret"), 5000);
		service.privateUnlocked = false;
		auto changed = QDBusMessage::createSignal("/com/oniimediaworks/rainbow/Android1",
		                                          "com.oniimediaworks.rainbow.Android1", "ProfilesChanged");
		QVERIFY(bus.send(changed));
		QTRY_VERIFY_WITH_TIMEOUT(b.listError().contains("locked"), 5000);
		QTest::qWait(400);
		QVERIFY(b.apps().isEmpty());
		QVERIFY(!b.personalActions());
		QCOMPARE(service.requested.count("secret"), 1);
	}

	void deniedLockedAndUnavailableNeverFallBack()
	{
		Backend b;
		fakeAtl("[]", 0);
		readyPersonal(b);
		const QByteArray calls = read(tmp.path() + "/fake-args");
		b.selectProfile("secret");
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QVERIFY(b.apps().isEmpty());
		QVERIFY(!b.personalActions());
		QVERIFY(b.listError().contains("locked"));
		QVERIFY(!service.requested.contains("secret"));

		service.denyPackages = true;
		b.selectProfile("work");
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QVERIFY(b.apps().isEmpty());
		QVERIFY(b.listError().contains("denied"));
		QVERIFY(!b.personalActions());

		service.denyPackages = false;
		service.denyProfiles = true;
		b.refresh();
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QVERIFY(b.profiles().isEmpty());
		QVERIFY(b.apps().isEmpty());
		QVERIFY(b.listError().contains("denied"));
		QVERIFY(!b.personalActions());

		// Simulate a malformed response, then an absent service.
		service.denyProfiles = false;
		service.malformedProfile = "../bad";
		b.refresh();
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QVERIFY(b.listError().contains("invalid profile"));
		QVERIFY(!b.personalActions());
		service.malformedProfile.clear();
		QVERIFY(bus.unregisterService("com.oniimediaworks.rainbow.Android1"));
		b.refresh();
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QVERIFY(b.apps().isEmpty());
		QVERIFY(!b.listError().isEmpty());
		QVERIFY(!b.personalActions());
		QCOMPARE(read(tmp.path() + "/fake-args"), calls);
		QVERIFY(bus.registerService("com.oniimediaworks.rainbow.Android1"));
	}

	void validatesPackageNames()
	{
		QVERIFY(Backend::validPackage(QStringLiteral("org.example.app")));
		QVERIFY(!Backend::validPackage(QStringLiteral("single")));
		QVERIFY(!Backend::validPackage(QStringLiteral("org/../etc")));
		QVERIFY(!Backend::validPackage(QStringLiteral("org.example.")));
	}

	void writesGrants()
	{
		Backend b;
		readyPersonal(b);
		const QString file = base + QStringLiteral("/_registry_/org.example.app.grants.json");
		write(file, R"({"version":1,"extra":true,"grants":{"android.permission.CAMERA":{"state":"denied","denials":1,"note":"kept"}}})");
		const QStringList requested = {"android.permission.CAMERA", "android.permission.RECORD_AUDIO", "android.permission.INTERNET"};

		QVariantList groups = b.permissionGroups("org.example.app", requested);
		QCOMPARE(groups.size(), 2); // microphone and camera; location was not asked for
		QCOMPARE(groups[1].toMap().value("id").toString(), QStringLiteral("camera"));
		QCOMPARE(groups[1].toMap().value("state").toString(), QStringLiteral("ask")); // one denial still asks

		QVERIFY(b.setPermission("org.example.app", "camera", "deny"));
		QJsonObject root = QJsonDocument::fromJson(read(file)).object();
		QJsonObject camera = root["grants"].toObject()["android.permission.CAMERA"].toObject();
		QCOMPARE(camera["state"].toString(), QStringLiteral("denied"));
		QCOMPARE(camera["denials"].toInt(), 2);
		QCOMPARE(camera["note"].toString(), QStringLiteral("kept"));
		QVERIFY(root["extra"].toBool());
		QCOMPARE(b.permissionGroups("org.example.app", requested)[1].toMap().value("state").toString(), QStringLiteral("deny"));

		QVERIFY(b.setPermission("org.example.app", "microphone", "allow"));
		QCOMPARE(b.permissionGroups("org.example.app", requested)[0].toMap().value("state").toString(), QStringLiteral("allow"));

		QVERIFY(b.setPermission("org.example.app", "camera", "ask"));
		root = QJsonDocument::fromJson(read(file)).object();
		QVERIFY(!root["grants"].toObject().contains("android.permission.CAMERA"));
		QVERIFY(root["grants"].toObject().contains("android.permission.RECORD_AUDIO"));

		QVERIFY(!b.setPermission("org.example.app", "contacts", "allow"));
		QVERIFY(!b.setPermission("../x", "camera", "allow"));
	}

	void refusesLinkedGrants()
	{
		Backend b;
		readyPersonal(b);
		const QString target = tmp.path() + QStringLiteral("/elsewhere.json");
		write(target, "{}");
		const QString link = base + QStringLiteral("/_registry_/org.linked.app.grants.json");
		QVERIFY(QFile::link(target, link));
		QVERIFY(!b.setPermission("org.linked.app", "camera", "allow"));
		QCOMPARE(read(target), QByteArray("{}"));
	}

	void editsWebviewList()
	{
		Backend b;
		readyPersonal(b);
		const QString list = b.allowlistPath();
		write(list, "# mine\norg.keep.app\n");
		QCOMPARE(b.webviewState("org.example.app"), 0);
		QVERIFY(b.setWebview("org.example.app", true));
		QCOMPARE(b.webviewState("org.example.app"), 1);
		QCOMPARE(read(list), QByteArray("# mine\norg.keep.app\norg.example.app\n"));
		QVERIFY(b.setWebview("org.example.app", false));
		QCOMPARE(read(list), QByteArray("# mine\norg.keep.app\n"));
		QCOMPARE(b.webviewState("org.wikipedia"), 2);
		QVERIFY(!b.setWebview("org.wikipedia", false));
	}

	void clearsDataButKeepsLibraries()
	{
		Backend b;
		readyPersonal(b);
		const QString dir = base + QStringLiteral("/org.example.app_");
		write(dir + QStringLiteral("/lib/libfoo.so"), "lib");
		write(dir + QStringLiteral("/shared_prefs/a.xml"), "prefs");
		write(tmp.path() + QStringLiteral("/outside/keep.txt"), "outside");
		QVERIFY(QFile::link(tmp.path() + QStringLiteral("/outside"), dir + QStringLiteral("/link")));
		QVERIFY(b.clearData("org.example.app"));
		QVERIFY(QFile::exists(dir + QStringLiteral("/lib/libfoo.so")));
		QVERIFY(!QFile::exists(dir + QStringLiteral("/shared_prefs")));
		QVERIFY(!QFileInfo(dir + QStringLiteral("/link")).isSymLink());
		QVERIFY(QFile::exists(tmp.path() + QStringLiteral("/outside/keep.txt"))); // the link was removed, not followed
	}

	void refusesLinkedDataDir()
	{
		Backend b;
		readyPersonal(b);
		write(tmp.path() + QStringLiteral("/victim/file"), "x");
		QVERIFY(QFile::link(tmp.path() + QStringLiteral("/victim"), base + QStringLiteral("/org.victim.app_")));
		QVERIFY(!b.clearData("org.victim.app"));
		QVERIFY(QFile::exists(tmp.path() + QStringLiteral("/victim/file")));
	}

	void installNeedsAnAllowedVerdict()
	{
		Backend b;
		readyPersonal(b);
		QSignalSpy finished(&b, &Backend::installFinished);
		b.install("/never/inspected.apk");
		QCOMPARE(finished.size(), 1);
		QCOMPARE(finished[0][1].toBool(), false);

		fakeAtl(R"({"version":1,"packageName":"org.example.app","verdict":"signer-mismatch"})", 0);
		QSignalSpy inspected(&b, &Backend::inspected);
		b.inspect("/tmp/other.apk");
		QVERIFY(inspected.wait(10000));
		b.install("/tmp/other.apk");
		QCOMPARE(finished.size(), 2);
		QCOMPARE(finished[1][1].toBool(), false);
		QVERIFY(!read(tmp.path() + "/fake-args").contains("--install"));

		fakeAtl(R"({"version":1,"packageName":"org.example.app","verdict":"update"})", 0);
		b.inspect("/tmp/newer.apk");
		QVERIFY(inspected.wait(10000));
		b.install("/tmp/newer.apk");
		QTRY_COMPARE_WITH_TIMEOUT(finished.size(), 3, 10000);
		QCOMPARE(finished[2][1].toBool(), true);
		QVERIFY(read(tmp.path() + "/fake-args").contains("--install --no-portal /tmp/newer.apk"));
	}

	void inspectFailureIsOneSentence()
	{
		Backend b;
		readyPersonal(b);
		fakeAtl("", 1);
		QSignalSpy failed(&b, &Backend::inspectFailed);
		b.inspect("/tmp/broken.apk");
		QVERIFY(failed.wait(10000));
		QVERIFY(failed[0][1].toString().startsWith(QStringLiteral("Could not read this file")));
	}

	void uninstallPassesKeepData()
	{
		Backend b;
		readyPersonal(b);
		fakeAtl("[]", 0);
		QSignalSpy done(&b, &Backend::uninstallFinished);
		b.uninstall("org.example.app", false);
		QVERIFY(done.wait(10000));
		QVERIFY(read(tmp.path() + "/fake-args").contains("--uninstall org.example.app --keep-data"));
	}
};

QTEST_GUILESS_MAIN(BackendTest)
#include "backend_test.moc"
