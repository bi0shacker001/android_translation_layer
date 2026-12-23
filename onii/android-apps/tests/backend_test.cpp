// SPDX-License-Identifier: GPL-3.0-only
// Checks the Android apps backend against the file formats in ATL's doc/PackageState.md,
// with a fake ATL command line so no Android runtime is needed.
#include "backend.h"

#include <QDir>
#include <QFile>
#include <QJsonDocument>
#include <QJsonObject>
#include <QSignalSpy>
#include <QTemporaryDir>
#include <QTest>

class BackendTest : public QObject
{
	Q_OBJECT

	QTemporaryDir tmp;
	QString base;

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
		QCOMPARE(apps[0].toMap().value("runsHere").toBool(), true);
		QCOMPARE(apps[1].toMap().value("runsHere").toBool(), false);
		Backend::parseList("not json", &error);
		QVERIFY(!error.isEmpty());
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
		write(tmp.path() + QStringLiteral("/victim/file"), "x");
		QVERIFY(QFile::link(tmp.path() + QStringLiteral("/victim"), base + QStringLiteral("/org.victim.app_")));
		QVERIFY(!b.clearData("org.victim.app"));
		QVERIFY(QFile::exists(tmp.path() + QStringLiteral("/victim/file")));
	}

	void installNeedsAnAllowedVerdict()
	{
		Backend b;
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
		fakeAtl("", 1);
		QSignalSpy failed(&b, &Backend::inspectFailed);
		b.inspect("/tmp/broken.apk");
		QVERIFY(failed.wait(10000));
		QVERIFY(failed[0][1].toString().startsWith(QStringLiteral("Could not read this file")));
	}

	void uninstallPassesKeepData()
	{
		Backend b;
		fakeAtl("[]", 0);
		QSignalSpy done(&b, &Backend::uninstallFinished);
		b.uninstall("org.example.app", false);
		QVERIFY(done.wait(10000));
		QVERIFY(read(tmp.path() + "/fake-args").contains("--uninstall org.example.app --keep-data"));
	}
};

QTEST_GUILESS_MAIN(BackendTest)
#include "backend_test.moc"
