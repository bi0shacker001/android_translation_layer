// SPDX-License-Identifier: GPL-3.0-only
// Run the actual built/installed Android Apps executable against the existing private Android1 fixture.
#include "inventory_fixture.h"
#include <QCoreApplication>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QProcess>
#include <QProcessEnvironment>
#include <QScopeGuard>
#include <QTemporaryDir>
#include <QTest>

class StandaloneCliTest : public QObject
{
    Q_OBJECT
    QTemporaryDir temp;
    QDBusConnection bus{QStringLiteral("standalone-cli-fixture")};
    InventoryFixture service;
    QString executable;
    QString inspectLog;

private Q_SLOTS:
    void initTestCase()
    {
        executable = qEnvironmentVariable("ATL_APPS_EXECUTABLE");
        QVERIFY(QFileInfo(executable).isExecutable());
        QVERIFY(temp.isValid());
        qputenv("ANDROID_APP_DATA_DIR", QFile::encodeName(temp.filePath("data")));
        qputenv("XDG_CONFIG_HOME", QFile::encodeName(temp.filePath("config")));
        qputenv("QT_QPA_PLATFORM", "offscreen");
        qputenv("QT_QUICK_BACKEND", "software");
        QDir().mkpath(temp.filePath("data/_installed_apks_"));
        QFile apk(temp.filePath("data/_installed_apks_/org.example.same.apk"));
        QVERIFY(apk.open(QIODevice::WriteOnly));
        apk.write("synthetic APK");
        apk.close();
        // The fixture service describes a plain file by its name and logs what it was asked to inspect.
        inspectLog = temp.filePath("inspect.log");
        qputenv("ATL_TEST_INSPECT_LOG", QFile::encodeName(inspectLog));
        bus =QDBusConnection::connectToBus(QDBusConnection::SessionBus, QStringLiteral("standalone-cli-fixture"));
        QVERIFY(bus.registerService(QStringLiteral("com.oniimediaworks.rainbow.Android1")));
        QVERIFY(bus.registerVirtualObject(QStringLiteral("/com/oniimediaworks/rainbow/Android1"), &service));
    }

    void helpAndIncompatibleArguments()
    {
        QProcess help;
        help.start(executable, {QStringLiteral("--help")});
        QVERIFY(help.waitForFinished(10000));
        QCOMPARE(help.exitCode(), 0);
        QVERIFY(help.readAllStandardOutput().contains("--profile <profile>"));
        // Menu entries pass exactly one of --app/--uninstall with one --profile (main.c write_own_launcher).
        for (const auto &arguments : {QStringList{"--profile", "work"},
                 QStringList{"--profile", "work", "--app", "org.example.same", "--uninstall", "org.example.same"},
                 QStringList{"--uninstall", "../org.example.same", "--profile", "work"},
                 QStringList{"--uninstall", "org.example.same", "--profile", "work", "/tmp/file.apk"},
                 QStringList{"--app", "org.example.same", "--profile", "invalid_"}, QStringList{"--app", "org.example.same", "--profile", "work", "--profile", "personal"}}) {
            QProcess invalid;
            invalid.start(executable, arguments);
            QVERIFY(invalid.waitForFinished(10000));
            QCOMPARE(invalid.exitCode(), 2);
        }
    }

    void actualProfileRoute_data()
    {
        QTest::addColumn<QStringList>("arguments");
        QTest::addColumn<QString>("requestedProfile");
        QTest::addColumn<bool>("detail");
        QTest::addColumn<bool>("inspects");
        QTest::newRow("legacy-personal") << QStringList{"--app", "org.example.same"} << QStringLiteral("personal") << true << true;
        QTest::newRow("explicit-personal") << QStringList{"--profile", "personal", "--app", "org.example.same"} << QStringLiteral("personal") << true << true;
        // Work's own detail page: storage from the service, nothing of Work read from disk.
        QTest::newRow("work-same-id") << QStringList{"--profile", "work", "--app", "org.example.same"} << QStringLiteral("work") << true << false;
        QTest::newRow("locked") << QStringList{"--profile", "secret", "--app", "org.example.same"} << QStringLiteral("personal") << false << false;
        QTest::newRow("missing-profile") << QStringList{"--profile", "missing", "--app", "org.example.same"} << QStringLiteral("personal") << false << false;
        QTest::newRow("missing-package") << QStringList{"--profile", "personal", "--app", "org.example.missing"} << QStringLiteral("personal") << false << false;
        // The work menu entry's Uninstall action opens Work's own page (which asks first), never Personal's.
        QTest::newRow("uninstall-work") << QStringList{"--uninstall", "org.example.same", "--profile", "work"} << QStringLiteral("work") << true << false;
        QTest::newRow("uninstall-missing-profile") << QStringList{"--uninstall", "org.example.same", "--profile", "missing"} << QStringLiteral("personal") << false << false;
    }

    void actualProfileRoute()
    {
        QFETCH(QStringList, arguments);
        QFETCH(QString, requestedProfile);
        QFETCH(bool, detail);
        QFETCH(bool, inspects);
        service.requested.clear();
        service.calls.clear();
        QFile::remove(inspectLog);
        QProcess process;
        process.start(executable, arguments);
        const auto stop = qScopeGuard([&] {
            if (process.state() != QProcess::NotRunning) {
                process.kill();
                process.waitForFinished(2000);
            }
        });
        QVERIFY(process.waitForStarted());
        QTRY_VERIFY_WITH_TIMEOUT(service.requested.contains(requestedProfile) || process.state() == QProcess::NotRunning, 15000);
        QVERIFY2(process.state() == QProcess::Running, qPrintable(QString::fromUtf8(process.readAllStandardError())));
        if (detail && inspects) {
            QTRY_VERIFY_WITH_TIMEOUT(QFileInfo(inspectLog).size() > 0, 15000);
            QFile log(inspectLog);
            QVERIFY(log.open(QIODevice::ReadOnly));
            QVERIFY(log.readAll().contains("org.example.same.apk"));
        } else if (detail) {
            QTRY_VERIFY_WITH_TIMEOUT(service.calls.contains(QStringLiteral("GetStorage:%1:org.example.same").arg(requestedProfile)), 15000);
            QTest::qWait(300);
            QVERIFY(!QFile::exists(inspectLog));
        } else {
            QTest::qWait(600);
            QVERIFY(!QFile::exists(inspectLog));
        }
        QVERIFY(!service.requested.contains(QStringLiteral("secret")));
        QVERIFY(!service.requested.contains(QStringLiteral("missing")));
        QVERIFY(process.state() == QProcess::Running);
    }
};
QTEST_GUILESS_MAIN(StandaloneCliTest)
#include "standalone_cli_test.moc"
