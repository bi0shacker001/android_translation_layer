// SPDX-License-Identifier: GPL-3.0-only
// Checks the Android apps backend against a private session bus that plays Android1
// (doc/RuntimeService.md) and against the file formats in ATL's doc/PackageState.md.
// No Android runtime, no ATL command line and no real profile is involved.
#include "backend.h"

#include <QCryptographicHash>
#include <QDBusConnection>
#include <QDBusMessage>
#include <QDBusVirtualObject>
#include <QDateTime>
#include <QDir>
#include <QFile>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QSignalSpy>
#include <QTemporaryDir>
#include <QTest>
#include <QTimer>

#include "inventory_fixture.h"

class BackendTest : public QObject
{
	Q_OBJECT

	QTemporaryDir tmp;
	QString base;
	QDBusConnection bus{QStringLiteral("inventory-fixture-server")};
	InventoryFixture service;

	// Waits for the inventory of `profile` (Personal first, then the chosen one).
	void ready(Backend &backend, const QString &profile = QStringLiteral("personal"))
	{
		backend.refresh();
		QTRY_VERIFY_WITH_TIMEOUT(!backend.loading(), 5000);
		if (profile != QStringLiteral("personal")) {
			backend.selectProfile(profile);
			QTRY_VERIFY_WITH_TIMEOUT(!backend.loading(), 5000);
		}
		QCOMPARE(backend.selectedProfile(), profile);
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

	// A synthetic "APK": a JSON file the fixture reports as its own inspection.
	QString apk(const QString &name, const QString &verdict, int versionCode = 2, const char *package = "org.example.app")
	{
		QJsonObject doc{{"packageName", package}, {"label", "Example"}, {"versionName", QString::number(versionCode) + ".0"},
		                {"versionCode", versionCode}, {"verdict", verdict}, {"signers", QJsonArray{"aa"}},
		                {"permissions", QJsonArray{}}, {"size", 123}};
		if (verdict == "update")
			doc.insert("installed", QJsonObject{{"versionName", "1.0"}, {"versionCode", 1}, {"signers", QJsonArray{"aa"}}});
		const QString path = tmp.path() + QStringLiteral("/apks/") + name;
		write(path, QJsonDocument(doc).toJson(QJsonDocument::Compact));
		return path;
	}

	static QString sha256Of(const QString &path)
	{
		return QString::fromLatin1(QCryptographicHash::hash(read(path), QCryptographicHash::Sha256).toHex());
	}

	// Inspects `path` and waits for the answer.
	QVariantMap inspectOk(Backend &b, const QString &path)
	{
		QSignalSpy inspected(&b, &Backend::inspected);
		QSignalSpy failed(&b, &Backend::inspectFailed);
		b.inspect(path);
		if (!inspected.wait(10000) || !failed.isEmpty()) {
			QTest::qFail(failed.isEmpty() ? "no inspection" : qPrintable(failed.first().at(1).toString()), __FILE__, __LINE__);
			return {};
		}
		return inspected.first().at(1).toMap();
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
		service.resetActions();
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
			{"packageName":"org.b.app","label":"Zeta","versionName":"1.0","versionCode":3,"abis":["arm64-v8a"],"runsHere":false,"source":"link"},
			{"packageName":"org.a.app","label":"","versionName":"2","versionCode":1},
			{"packageName":"../evil","label":"x"}
		])", &error);
		QVERIFY(error.isEmpty());
		QCOMPARE(apps.size(), 2);
		QCOMPARE(apps[0].toMap().value("label").toString(), QStringLiteral("org.a.app")); // empty label falls back, sorted
		QCOMPARE(apps[0].toMap().value("runsHereKnown").toBool(), false);
		QCOMPARE(apps[0].toMap().value("runsHere").toBool(), false);
		QCOMPARE(apps[0].toMap().value("source").toString(), QString());
		QCOMPARE(apps[1].toMap().value("runsHere").toBool(), false);
		QCOMPARE(apps[1].toMap().value("source").toString(), QStringLiteral("link"));
		Backend::parseList("not json", &error);
		QVERIFY(!error.isEmpty());
	}

	void sourceTextIsOnlyWhatTheRecordSays()
	{
		Backend b;
		QVERIFY(b.sourceText("file").contains("file"));
		QVERIFY(b.sourceText("link").contains("link"));
		QVERIFY(b.sourceText("catalog:fdroid").contains("fdroid"));
		QVERIFY(b.sourceText("app:org.store.app").contains("org.store.app"));
		QVERIFY(b.sourceText("").isEmpty());
		QVERIFY(b.sourceText("something-else").isEmpty());
	}

	void activeWorkProfileGetsPackageActionsButNoPersonalFiles()
	{
		Backend b;
		ready(b);
		QCOMPARE(b.apps().size(), 1);
		QCOMPARE(b.apps().first().toMap().value("label").toString(), QStringLiteral("Personal copy"));
		QCOMPARE(b.apps().first().toMap().value("source").toString(), QStringLiteral("file"));
		QVERIFY(!b.apps().first().toMap().contains("icon"));
		QVERIFY(b.packageActions());
		QVERIFY(b.personalActions());
		b.selectProfile("work");
		QVERIFY(b.apps().isEmpty());
		QVERIFY(!b.packageActions());
		QVERIFY(!b.personalActions());
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QCOMPARE(b.selectedProfile(), QStringLiteral("work"));
		QCOMPARE(b.apps().first().toMap().value("label").toString(), QStringLiteral("Work copy"));
		QCOMPARE(b.apps().first().toMap().value("source").toString(), QStringLiteral("link"));
		QVERIFY(b.packageActions());
		QVERIFY(!b.personalActions()); // Personal's settings are never offered for Work

		const QString file = base + "/org.example.same_/save";
		write(file, "private fixture");
		QVERIFY(!b.setPermission("org.example.same", "camera", "allow"));
		QVERIFY(!b.setWebview("org.example.same", true));
		QVERIFY(!b.webviewState("org.example.same"));
		QVERIFY(b.installedApk("org.example.same").isEmpty());
		QVERIFY(b.iconFor("org.example.same").isEmpty());
		QVERIFY(b.permissionGroups("org.example.same", {"android.permission.CAMERA"}).isEmpty());
		QCOMPARE(read(file), QByteArray("private fixture"));
		QVERIFY(!QFile::exists(base + "/_registry_/org.example.same.grants.json"));
		QCOMPARE(service.requested, QStringList({"personal", "work"}));
		QVERIFY(service.calls.isEmpty());
	}

	void pausedLockedAndDeniedProfilesOfferNoPackageActions()
	{
		Backend b;
		ready(b);
		const QString file = apk("paused.apk", "install");

		// Paused: listed, but nothing can be changed and the service is not asked.
		b.selectProfile("nap");
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QCOMPARE(b.apps().size(), 1);
		QVERIFY(!b.packageActions());
		QVERIFY(!b.personalActions());
		QSignalSpy inspectFailed(&b, &Backend::inspectFailed);
		QSignalSpy installed(&b, &Backend::installFinished);
		QSignalSpy removed(&b, &Backend::uninstallFinished);
		QSignalSpy storage(&b, &Backend::storageLoaded);
		b.inspect(file);
		b.install(file);
		b.uninstall("org.example.same", true);
		b.loadStorage("org.example.same");
		QVERIFY(!b.launch("org.example.same"));
		QVERIFY(!b.clearData("org.example.same", true));
		QVERIFY(!b.clearCache("org.example.same", true));
		QCOMPARE(inspectFailed.size(), 1);
		QCOMPARE(installed.size(), 1);
		QCOMPARE(installed[0][1].toBool(), false);
		QCOMPARE(removed.size(), 1);
		QCOMPARE(removed[0][1].toBool(), false);
		QCOMPARE(storage.size(), 1);
		QVERIFY(storage[0][1].toMap().isEmpty());
		QVERIFY(service.calls.isEmpty());
		QVERIFY(service.inspectedFiles.isEmpty());
		QCOMPARE(service.installCalls, 0);

		// Locked: not even listed, never asked.
		b.selectProfile("secret");
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QVERIFY(b.apps().isEmpty());
		QVERIFY(!b.packageActions());
		QVERIFY(b.listError().contains("locked"));
		QVERIFY(!service.requested.contains("secret"));
		QVERIFY(!b.launch("org.example.same"));
		QVERIFY(service.calls.isEmpty());

		// Denied by the service.
		service.denyPackages = true;
		b.selectProfile("work");
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QVERIFY(b.apps().isEmpty());
		QVERIFY(b.listError().contains("denied"));
		QVERIFY(!b.packageActions());
		QVERIFY(!b.launch("org.example.same"));
		QVERIFY(service.calls.isEmpty());
	}

	void staleProfileReplyCannotReplaceNewSelection()
	{
		Backend b;
		ready(b);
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
		QVERIFY(b.packageActions());
	}

	void lockingProfileDiscardsAnOutstandingInventoryReply()
	{
		Backend b;
		service.privateUnlocked = true;
		service.holdPrivate = true;
		ready(b);
		b.selectProfile("secret");
		QTRY_VERIFY_WITH_TIMEOUT(service.requested.contains("secret"), 5000);
		service.privateUnlocked = false;
		auto changed = QDBusMessage::createSignal("/com/oniimediaworks/rainbow/Android1",
		                                          "com.oniimediaworks.rainbow.Android1", "ProfilesChanged");
		QVERIFY(bus.send(changed));
		QTRY_VERIFY_WITH_TIMEOUT(b.listError().contains("locked"), 5000);
		QTest::qWait(400);
		QVERIFY(b.apps().isEmpty());
		QVERIFY(!b.packageActions());
		QVERIFY(!b.personalActions());
		QCOMPARE(service.requested.count("secret"), 1);
	}

	void deniedLockedAndUnavailableNeverFallBack()
	{
		Backend b;
		ready(b);
		b.selectProfile("secret");
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QVERIFY(b.apps().isEmpty());
		QVERIFY(!b.packageActions());
		QVERIFY(b.listError().contains("locked"));
		QVERIFY(!service.requested.contains("secret"));

		service.denyPackages = true;
		b.selectProfile("work");
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QVERIFY(b.apps().isEmpty());
		QVERIFY(b.listError().contains("denied"));
		QVERIFY(!b.packageActions());

		service.denyPackages = false;
		service.denyProfiles = true;
		b.refresh();
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QVERIFY(b.profiles().isEmpty());
		QVERIFY(b.apps().isEmpty());
		QVERIFY(b.listError().contains("denied"));
		QVERIFY(!b.packageActions());
		QVERIFY(!b.personalActions());

		// Simulate a malformed response, then an absent service.
		service.denyProfiles = false;
		service.malformedProfile = "../bad";
		b.refresh();
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QVERIFY(b.listError().contains("invalid profile"));
		QVERIFY(!b.packageActions());
		service.malformedProfile.clear();
		QVERIFY(bus.unregisterService("com.oniimediaworks.rainbow.Android1"));
		b.refresh();
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QVERIFY(b.apps().isEmpty());
		QVERIFY(!b.listError().isEmpty());
		QVERIFY(!b.packageActions());
		QVERIFY(!b.personalActions());
		QVERIFY(service.calls.isEmpty());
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
		ready(b);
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
		ready(b);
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
		ready(b);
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

	// ---- File inspect and install through the service ----

	void inspectSendsTheFileDescriptorAndShowsTheServicesVerdict()
	{
		Backend b;
		ready(b);
		const QString file = apk("update.apk", "update");
		const QVariantMap info = inspectOk(b, file);
		QCOMPARE(info.value("verdict").toString(), QStringLiteral("update"));
		QCOMPARE(info.value("profile").toString(), QStringLiteral("personal"));
		QCOMPARE(info.value("installed").toMap().value("versionName").toString(), QStringLiteral("1.0"));
		QCOMPARE(info.value("versionName").toString(), QStringLiteral("2.0"));
		QCOMPARE(info.value("apkSha256").toString(), sha256Of(file));
		QCOMPARE(service.inspectedFiles, QStringList({file}));
	}

	void inspectFailureIsOneSentence()
	{
		Backend b;
		ready(b);
		QSignalSpy failed(&b, &Backend::inspectFailed);
		write(tmp.path() + "/apks/not-an-app.txt", "not an app");
		b.inspect(tmp.path() + "/apks/not-an-app.txt");
		QTRY_COMPARE_WITH_TIMEOUT(failed.size(), 1, 10000);
		QCOMPARE(failed[0][1].toString(), QStringLiteral("This file is not an Android app."));
		// A path that cannot be opened never reaches the service.
		const int before = service.inspectedFiles.size();
		b.inspect(tmp.path() + "/apks/missing.apk");
		QCOMPARE(failed.size(), 2);
		QVERIFY(failed[1][1].toString().startsWith(QStringLiteral("Could not read this file")));
		QCOMPARE(service.inspectedFiles.size(), before);
		// Neither does a directory or a pipe-like special file.
		b.inspect(tmp.path());
		QCOMPARE(failed.size(), 3);
		QCOMPARE(service.inspectedFiles.size(), before);
	}

	void matchedUpdateGoesToTheInspectedProfileWithTheInspectedBytes_data()
	{
		QTest::addColumn<QString>("profile");
		QTest::newRow("personal") << QStringLiteral("personal");
		QTest::newRow("work") << QStringLiteral("work");
	}

	void matchedUpdateGoesToTheInspectedProfileWithTheInspectedBytes()
	{
		QFETCH(QString, profile);
		Backend b;
		ready(b, profile);
		const QString file = apk("matched.apk", "update");
		const QVariantMap info = inspectOk(b, file);
		QCOMPARE(info.value("profile").toString(), profile);
		QSignalSpy finished(&b, &Backend::installFinished);
		b.install(file);
		QTRY_COMPARE_WITH_TIMEOUT(finished.size(), 1, 10000);
		QCOMPARE(finished[0][1].toBool(), true);
		QCOMPARE(finished[0][2].toString(), QString());
		QCOMPARE(service.installCalls, 1);
		QCOMPARE(service.lastInstallProfile, profile);
		QCOMPARE(service.lastInstallOptions.value("confirmed").toBool(), true);
		QCOMPARE(service.lastInstallOptions.value("source").toString(), QStringLiteral("file"));
		QCOMPARE(service.lastInstallOptions.value("expectedSha256").toString(), sha256Of(file));
		QCOMPARE(service.lastInstallBytes, read(file));
		// The inspection is used once.
		b.install(file);
		QCOMPARE(finished.size(), 2);
		QCOMPARE(finished[1][1].toBool(), false);
		QCOMPARE(service.installCalls, 1);
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
	}

	void successIsOnlyTheServicesDoneReceipt_data()
	{
		QTest::addColumn<int>("mode");
		QTest::addColumn<bool>("ok");
		QTest::addColumn<QString>("message");
		using Mode = InventoryFixture::InstallMode;
		QTest::newRow("normal") << int(Mode::Normal) << true << QString();
		QTest::newRow("receipt-before-reply") << int(Mode::EarlyReceipts) << true << QString();
		QTest::newRow("failed-receipt") << int(Mode::Fail) << false << QStringLiteral("signed by someone other");
		QTest::newRow("receipt-for-another-app") << int(Mode::WrongPackage) << false << QStringLiteral("did not confirm");
	}

	void successIsOnlyTheServicesDoneReceipt()
	{
		QFETCH(int, mode);
		QFETCH(bool, ok);
		QFETCH(QString, message);
		Backend b;
		ready(b, "work");
		const QString file = apk("receipt.apk", "update");
		inspectOk(b, file);
		service.installMode = static_cast<InventoryFixture::InstallMode>(mode);
		QSignalSpy finished(&b, &Backend::installFinished);
		b.install(file);
		QTRY_COMPARE_WITH_TIMEOUT(finished.size(), 1, 10000);
		QCOMPARE(finished[0][0].toString(), file);
		QCOMPARE(finished[0][1].toBool(), ok);
		if (ok)
			QVERIFY(finished[0][2].toString().isEmpty());
		else
			QVERIFY2(finished[0][2].toString().contains(message), qPrintable(finished[0][2].toString()));
		QTest::qWait(300);
		QCOMPARE(finished.size(), 1); // one result per install
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
	}

	void packagesChangedBeforeDoneIsNotSuccess()
	{
		Backend b;
		ready(b);
		const QString file = apk("early-change.apk", "update");
		inspectOk(b, file);
		service.installMode = InventoryFixture::InstallMode::PackagesChangedFirst;
		QSignalSpy finished(&b, &Backend::installFinished);
		const int listed = service.requested.size();
		b.install(file);
		// The change hint makes the window reload the list, but that is not a result.
		QTRY_VERIFY_WITH_TIMEOUT(service.requested.size() > listed, 5000);
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QCOMPARE(finished.size(), 0);
		QTRY_COMPARE_WITH_TIMEOUT(finished.size(), 1, 10000);
		QCOMPARE(finished[0][1].toBool(), true);
	}

	void anotherInstallCannotStartWhileOneIsWaitingForItsReceipt()
	{
		Backend b;
		ready(b);
		const QString first = apk("first.apk", "install", 1, "org.example.first");
		const QString second = apk("second.apk", "install", 1, "org.example.second");
		inspectOk(b, first);
		service.installMode = InventoryFixture::InstallMode::Silent;
		QSignalSpy finished(&b, &Backend::installFinished);
		b.install(first);
		QTRY_COMPARE_WITH_TIMEOUT(service.installCalls, 1, 5000);
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		inspectOk(b, second);
		b.install(second);
		QCOMPARE(finished.size(), 1);
		QCOMPARE(finished[0][0].toString(), second);
		QCOMPARE(finished[0][1].toBool(), false);
		QCOMPARE(service.installCalls, 1);
	}

	void nothingStaleIsAccepted()
	{
		Backend b;
		ready(b);
		QSignalSpy finished(&b, &Backend::installFinished);
		int expected = 0;
		const auto refused = [&](const QString &path) {
			b.install(path);
			++expected;
			QCOMPARE(finished.size(), expected);
			QCOMPARE(finished.last()[1].toBool(), false);
			QCOMPARE(service.installCalls, 0);
		};

		// Never inspected.
		refused(apk("never.apk", "install"));

		// A refusing verdict.
		refused([&] { const QString f = apk("down.apk", "downgrade"); inspectOk(b, f); return f; }());

		// A refresh after the inspection.
		const QString refreshed = apk("refreshed.apk", "install");
		inspectOk(b, refreshed);
		b.refresh();
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		refused(refreshed);

		// Another profile selected after the inspection.
		const QString moved = apk("moved.apk", "install");
		inspectOk(b, moved);
		b.selectProfile("work");
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		refused(moved);
		b.selectProfile("personal");
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		refused(moved);

		// The path now names a different file.
		const QString swapped = apk("swapped.apk", "install");
		inspectOk(b, swapped);
		const QString other = apk("swapped-other.apk", "install");
		QVERIFY(QFile::remove(swapped));
		QVERIFY(QFile::rename(other, swapped));
		refused(swapped);
		QVERIFY(finished.last()[2].toString().contains("changed"));

		// The same file grew after the inspection.
		const QString grown = apk("grown.apk", "install");
		inspectOk(b, grown);
		{
			QFile f(grown);
			QVERIFY(f.open(QIODevice::Append));
			f.write(" ");
		}
		refused(grown);
		QVERIFY(finished.last()[2].toString().contains("changed"));
	}

	void sameSizeSameTimeButOtherBytesIsRefusedByTheService()
	{
		Backend b;
		ready(b);
		const QString file = apk("pinned.apk", "install");
		const QDateTime fixed = QDateTime::fromSecsSinceEpoch(1700000000);
		{
			QFile f(file);
			QVERIFY(f.open(QIODevice::ReadWrite));
			QVERIFY(f.setFileTime(fixed, QFileDevice::FileModificationTime));
		}
		inspectOk(b, file);
		const QByteArray original = read(file);
		QByteArray tampered = original;
		tampered.replace("Example", "Exampl3");
		QCOMPARE(tampered.size(), original.size());
		{
			QFile f(file);
			QVERIFY(f.open(QIODevice::ReadWrite));
			QVERIFY(f.write(tampered) == tampered.size());
			QVERIFY(f.flush()); // the write must reach the file before its time is put back
			QVERIFY(f.setFileTime(fixed, QFileDevice::FileModificationTime));
		}
		QSignalSpy finished(&b, &Backend::installFinished);
		b.install(file);
		QTRY_COMPARE_WITH_TIMEOUT(finished.size(), 1, 10000);
		QCOMPARE(finished[0][1].toBool(), false);
		QVERIFY2(finished[0][2].toString().contains("not the one that was checked"), qPrintable(finished[0][2].toString()));
		QCOMPARE(service.lastInstallBytes, tampered); // the service saw the new bytes and refused them
	}

	// ---- Bundle files (.xapk, .apkm, .apks) ----

	// A synthetic bundle: the fixture reports the JSON as the service's inspection of the set.
	QString bundle(const QString &name, const QString &verdict, const QJsonObject &extra = {}, int versionCode = 2)
	{
		QJsonObject doc{{"packageName", "org.example.app"}, {"label", "Example"}, {"versionName", QString::number(versionCode) + ".0"},
		                {"versionCode", versionCode}, {"verdict", verdict}, {"signers", QJsonArray{"aa"}},
		                {"permissions", QJsonArray{}}, {"size", 456},
		                {"bundle", QJsonObject{{"kind", "xapk"}, {"base", "base.apk"}, {"splits", QJsonArray{"config.en.apk"}},
		                                       {"dropped", QJsonArray{}}, {"obb", QJsonArray{}}, {"consistentVersions", true}}}};
		for (auto it = extra.begin(); it != extra.end(); ++it)
			doc.insert(it.key(), it.value());
		const QString path = tmp.path() + QStringLiteral("/apks/") + name;
		write(path, QJsonDocument(doc).toJson(QJsonDocument::Compact));
		return path;
	}

	void bundleFileIsInspectedAndInstalledWithItsExactBytes_data()
	{
		QTest::addColumn<QString>("name");
		QTest::newRow("xapk") << QStringLiteral("set.xapk");
		QTest::newRow("apkm") << QStringLiteral("set.apkm");
		QTest::newRow("apks") << QStringLiteral("set.apks");
	}

	void bundleFileIsInspectedAndInstalledWithItsExactBytes()
	{
		QFETCH(QString, name);
		Backend b;
		ready(b, QStringLiteral("work"));
		const QString file = bundle(name, "update");
		const QVariantMap info = inspectOk(b, file);
		QCOMPARE(info.value("verdict").toString(), QStringLiteral("update"));
		QCOMPARE(info.value("bundle").toMap().value("splits").toStringList(), QStringList({"config.en.apk"}));
		QCOMPARE(info.value("apkSha256").toString(), sha256Of(file));
		QSignalSpy finished(&b, &Backend::installFinished);
		b.install(file);
		QTRY_COMPARE_WITH_TIMEOUT(finished.size(), 1, 10000);
		QCOMPARE(finished[0][1].toBool(), true);
		QCOMPARE(service.lastInstallProfile, QStringLiteral("work"));
		QCOMPARE(service.lastInstallOptions.value("expectedSha256").toString(), sha256Of(file));
		QCOMPARE(service.lastInstallBytes, read(file));
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
	}

	void unsupportedBundleIsShownWithItsReasonAndNeverInstalled()
	{
		Backend b;
		ready(b);
		const QString file = bundle("obb.xapk", "unsupported",
		                            {{"refusal", "This bundle has OBB expansion files, which can't be installed here yet"}});
		const QVariantMap info = inspectOk(b, file);
		QCOMPARE(info.value("verdict").toString(), QStringLiteral("unsupported"));
		QVERIFY(info.value("refusal").toString().contains("OBB"));
		QSignalSpy finished(&b, &Backend::installFinished);
		b.install(file);
		QCOMPARE(finished.size(), 1);
		QCOMPARE(finished[0][1].toBool(), false);
		QCOMPARE(service.installCalls, 0);
	}

	void aBundleThatIsNotReadableSaysItMayBeEncrypted()
	{
		Backend b;
		ready(b);
		QSignalSpy failed(&b, &Backend::inspectFailed);
		write(tmp.path() + "/apks/locked bundle.apkm", "PK encrypted");
		b.inspect(tmp.path() + "/apks/locked bundle.apkm");
		QTRY_COMPARE_WITH_TIMEOUT(failed.size(), 1, 10000);
		QVERIFY(failed[0][1].toString().contains("encrypted"));
		// A plain APK keeps its short sentence.
		write(tmp.path() + "/apks/plain.apk", "not an app");
		b.inspect(tmp.path() + "/apks/plain.apk");
		QTRY_COMPARE_WITH_TIMEOUT(failed.size(), 2, 10000);
		QCOMPARE(failed[1][1].toString(), QStringLiteral("This file is not an Android app."));
	}

	void aChangedBundleIsRefusedBeforeAndByTheService()
	{
		Backend b;
		ready(b);
		QSignalSpy finished(&b, &Backend::installFinished);

		// Replaced by another file after the inspection.
		const QString swapped = bundle("swapped.xapk", "install");
		inspectOk(b, swapped);
		const QString other = bundle("swapped-other.xapk", "install", {}, 3);
		QVERIFY(QFile::remove(swapped));
		QVERIFY(QFile::rename(other, swapped));
		b.install(swapped);
		QCOMPARE(finished.size(), 1);
		QCOMPARE(finished[0][1].toBool(), false);
		QVERIFY(finished[0][2].toString().contains("changed"));

		// Same size and time, other bytes: the service compares the hash and refuses.
		const QString file = bundle("pinned.xapk", "install");
		const QDateTime fixed = QDateTime::fromSecsSinceEpoch(1700000000);
		{
			QFile f(file);
			QVERIFY(f.open(QIODevice::ReadWrite));
			QVERIFY(f.setFileTime(fixed, QFileDevice::FileModificationTime));
		}
		inspectOk(b, file);
		QByteArray tampered = read(file);
		tampered.replace("config.en.apk", "config.fr.apk");
		{
			QFile f(file);
			QVERIFY(f.open(QIODevice::ReadWrite));
			QVERIFY(f.write(tampered) == tampered.size());
			QVERIFY(f.flush());
			QVERIFY(f.setFileTime(fixed, QFileDevice::FileModificationTime));
		}
		b.install(file);
		QTRY_COMPARE_WITH_TIMEOUT(finished.size(), 2, 10000);
		QCOMPARE(finished[1][1].toBool(), false);
		QVERIFY2(finished[1][2].toString().contains("not the one that was checked"), qPrintable(finished[1][2].toString()));
		QCOMPARE(service.lastInstallBytes, tampered);
	}

	// ---- Actions on the exact selected profile ----

	void theSamePackageInTwoProfilesIsAddressedByProfile()
	{
		Backend b;
		ready(b);
		QSignalSpy removed(&b, &Backend::uninstallFinished);
		QSignalSpy action(&b, &Backend::actionFinished);
		QSignalSpy storage(&b, &Backend::storageLoaded);

		QVERIFY(b.launch("org.example.same"));
		b.loadStorage("org.example.same");
		QTRY_COMPARE_WITH_TIMEOUT(storage.size(), 1, 5000);
		QCOMPARE(storage[0][1].toMap().value("app").toLongLong(), qint64(1000));
		QCOMPARE(storage[0][1].toMap().value("data").toLongLong(), qint64(200));
		QCOMPARE(storage[0][1].toMap().value("cache").toLongLong(), qint64(30));

		b.selectProfile("work");
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QVERIFY(b.launch("org.example.same"));
		b.loadStorage("org.example.same");
		QTRY_COMPARE_WITH_TIMEOUT(storage.size(), 2, 5000);
		QCOMPARE(storage[1][1].toMap().value("app").toLongLong(), qint64(2000));
		b.uninstall("org.example.same", true); // and delete its data
		QTRY_COMPARE_WITH_TIMEOUT(removed.size(), 1, 5000);
		QCOMPARE(removed[0][1].toBool(), true);
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QTRY_COMPARE_WITH_TIMEOUT(action.size(), 2, 5000);

		QCOMPARE(service.calls, QStringList({"Launch:personal:org.example.same", "GetStorage:personal:org.example.same",
		                                     "Launch:work:org.example.same", "GetStorage:work:org.example.same",
		                                     "Uninstall:work:org.example.same:delete"}));
		QCOMPARE(action[0][0].toString(), QStringLiteral("org.example.same"));
		QCOMPARE(action[0][1].toString(), QStringLiteral("launch"));
		QCOMPARE(action[0][2].toBool(), true);
	}

	void uninstallKeepsDataOnlyWhenAsked()
	{
		Backend b;
		ready(b, "work");
		QSignalSpy removed(&b, &Backend::uninstallFinished);
		b.uninstall("org.example.same", false); // keep the data
		QTRY_COMPARE_WITH_TIMEOUT(removed.size(), 1, 5000);
		QCOMPARE(service.calls, QStringList({"Uninstall:work:org.example.same:keep"}));
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		// An app that is not in this profile's inventory is never sent.
		b.uninstall("org.example.missing", true);
		QCOMPARE(removed.size(), 2);
		QCOMPARE(removed[1][1].toBool(), false);
		QCOMPARE(service.calls.size(), 1);
	}

	void dataAndCacheNeedTheExplicitConfirmation()
	{
		Backend b;
		ready(b, "work");
		QSignalSpy action(&b, &Backend::actionFinished);
		QVERIFY(!b.clearData("org.example.same", false));
		QVERIFY(!b.clearCache("org.example.same", false));
		QVERIFY(!b.clearData("org.example.missing", true));
		QVERIFY(!b.clearData("../x", true));
		QTest::qWait(100);
		QVERIFY(service.calls.isEmpty());

		QVERIFY(b.clearCache("org.example.same", true));
		QTRY_COMPARE_WITH_TIMEOUT(action.size(), 1, 5000);
		QVERIFY(b.clearData("org.example.same", true));
		QTRY_COMPARE_WITH_TIMEOUT(action.size(), 2, 5000);
		QCOMPARE(service.calls, QStringList({"ClearCache:work:org.example.same", "ClearData:work:org.example.same"}));
		QCOMPARE(action[0][1].toString(), QStringLiteral("clear-cache"));
		QCOMPARE(action[1][1].toString(), QStringLiteral("clear-data"));
		QCOMPARE(action[1][2].toBool(), true);
	}

	void failedDataReceiptIsReported()
	{
		Backend b;
		ready(b, "work");
		QSignalSpy action(&b, &Backend::actionFinished);
		service.failMethod = "ClearData"; // the app would not stop
		QVERIFY(b.clearData("org.example.same", true));
		QTRY_COMPARE_WITH_TIMEOUT(action.size(), 1, 5000);
		QCOMPARE(action[0][2].toBool(), false);
		QVERIFY(action[0][3].toString().contains("still running"));
		service.failMethod.clear();
		service.denyActions = true;
		QVERIFY(b.launch("org.example.same"));
		QTRY_COMPARE_WITH_TIMEOUT(action.size(), 2, 5000);
		QCOMPARE(action[1][2].toBool(), false);
		QVERIFY(action[1][3].toString().contains("denied"));
	}

	void lateAnswerForAnotherProfileIsDropped()
	{
		Backend b;
		ready(b);
		QSignalSpy storage(&b, &Backend::storageLoaded);
		b.loadStorage("org.example.same");
		b.selectProfile("work"); // before the personal answer is handled
		QTRY_VERIFY_WITH_TIMEOUT(!b.loading(), 5000);
		QTest::qWait(200);
		QCOMPARE(storage.size(), 0);
		QCOMPARE(b.selectedProfile(), QStringLiteral("work"));
	}
};

QTEST_GUILESS_MAIN(BackendTest)
#include "backend_test.moc"
