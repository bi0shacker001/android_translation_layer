// SPDX-License-Identifier: GPL-3.0-only
// The actual installed plugin and standalone QML entry points share the same screens.
// No real Android app, profile, launcher or runtime is used by this test.
#include "backend.h"
#include "inventory_fixture.h"

#ifndef ATL_STANDALONE_TEST
#include <KPluginMetaData>
#include <KQuickConfigModule>
#include <KQuickConfigModuleLoader>
#endif
#include <QDir>
#include <QFile>
#include <QImage>
#include <QIcon>
#include <QQmlApplicationEngine>
#include <QQmlContext>
#include <QPointer>
#include <QProcess>
#include <QProcessEnvironment>
#include <QElapsedTimer>
#include <QScopeGuard>
#include <QQuickItem>
#include <QQuickWindow>
#include <QTemporaryDir>
#include <QTest>

namespace {
const QString pluginId = QStringLiteral("kcm_rainbow_android_apps");
const QString pluginNamespace = QStringLiteral("plasma/kcms/systemsettings");

QQuickItem *findItem(QQuickItem *start, const QString &name)
{
    if (!start)
        return nullptr;
    if (start->objectName() == name)
        return start;
    for (auto *child : start->childItems()) {
        if (auto *found = findItem(child, name))
            return found;
    }
    return nullptr;
}

QQuickItem *findButton(QQuickItem *start, const QString &text)
{
    if (!start)
        return nullptr;
    if (start->isVisible() && start->isEnabled() && start->property("text").toString() == text)
        return start;
    for (auto *child : start->childItems()) {
        if (auto *found = findButton(child, text))
            return found;
    }
    return nullptr;
}

void click(QQuickItem *item)
{
    QTest::mouseClick(item->window(), Qt::LeftButton, Qt::NoModifier,
        item->mapToScene(QPointF(item->width()/2, item->height()/2)).toPoint());
}
}

class AppsUiTest : public QObject
{
    Q_OBJECT
    QTemporaryDir temp;
    QDBusConnection bus{QStringLiteral("ui-fixture-server")};
    InventoryFixture service;

    void saveCapture(QQuickWindow &window, const QString &name)
    {
        QTest::qWait(300); // Wait for Kirigami column and toolbar transitions to settle.
        const QImage image = window.grabWindow();
        QVERIFY(!image.isNull());
        const QString out = qEnvironmentVariable("ATL_UI_EVIDENCE");
        if (!out.isEmpty())
            QVERIFY(image.save(QDir(out).filePath(name + QStringLiteral(".png"))));
    }

    static bool navigate(QObject *routes, const char *method, const QVariant &argument)
    {
        QVariant result;
        return QMetaObject::invokeMethod(routes, method, Q_RETURN_ARG(QVariant, result),
                                        Q_ARG(QVariant, argument)) && result.toBool();
    }

    static bool closePage(QObject *routes)
    {
        QVariant result;
        return QMetaObject::invokeMethod(routes, "closePage", Q_RETURN_ARG(QVariant, result)) && result.toBool();
    }

    static bool openApp(QObject *routes)
    {
        QVariant result;
        return QMetaObject::invokeMethod(routes, "openApp", Q_RETURN_ARG(QVariant, result),
                                        Q_ARG(QVariant, QVariant(QStringLiteral("org.example.same"))),
                                        Q_ARG(QVariant, QVariant(false))) && result.toBool();
    }

private Q_SLOTS:
    void initTestCase()
    {
        QVERIFY(temp.isValid());
        QIcon::setThemeName(QStringLiteral("breeze"));
        qputenv("ANDROID_APP_DATA_DIR", QFile::encodeName(temp.filePath("data")));
        qputenv("XDG_CONFIG_HOME", QFile::encodeName(temp.filePath("config")));
        // Inventory, inspection and every package action come only from the D-Bus fixture;
        // it describes a plain file by its name. There is no ATL command line to call.
        QDir().mkpath(temp.filePath("data/_installed_apks_"));
        QFile apk(temp.filePath("data/_installed_apks_/org.example.same.apk"));
        QVERIFY(apk.open(QIODevice::WriteOnly));
        apk.write("synthetic apk");
        apk.close();
        QFile otherApk(temp.filePath("data/_installed_apks_/org.example.other.apk"));
        QVERIFY(otherApk.open(QIODevice::WriteOnly));
        otherApk.write("synthetic second apk");
        otherApk.close();
        qputenv("ATL_TEST_INSPECT_LOG", QFile::encodeName(temp.filePath("inspect.log")));
        bus =QDBusConnection::connectToBus(QDBusConnection::SessionBus, QStringLiteral("ui-fixture-server"));
        QVERIFY(bus.registerService(QStringLiteral("com.oniimediaworks.rainbow.Android1")));
        QVERIFY(bus.registerVirtualObject(QStringLiteral("/com/oniimediaworks/rainbow/Android1"), &service));
    }

#ifndef ATL_STANDALONE_TEST
    void privateSettingsPluginUsesSameProfileAwareViews()
    {
        QVERIFY(!KPluginMetaData::findPluginById(pluginNamespace, pluginId).isValid());
        QCoreApplication::addLibraryPath(qEnvironmentVariable("ATL_KCM_PLUGIN_ROOT"));
        const auto metadata = KPluginMetaData::findPluginById(pluginNamespace, pluginId);
        QVERIFY(metadata.isValid());
        // Settings enumerates the sidebar before opening a module by id.
        int matches = 0;
        for (const auto &entry : KPluginMetaData::findPlugins(pluginNamespace)) {
            if (entry.pluginId() == pluginId) {
                ++matches;
                QCOMPARE(entry.fileName(), metadata.fileName());
                QVERIFY(!entry.name().isEmpty());
                QVERIFY(entry.rawData().value("X-Rainbow-Android-AppLink").toBool());
            }
        }
        QCOMPARE(matches, 1);
        QCOMPARE(metadata.rawData().value("X-KDE-System-Settings-Parent-Category").toString(), QStringLiteral("applications"));
        const auto result = KQuickConfigModuleLoader::loadModule(metadata, this);
        QVERIFY2(result, qPrintable(result.errorString));
        std::unique_ptr<KQuickConfigModule> module(result.plugin);
        auto *ui = module->mainUi();
        QVERIFY2(ui, qPrintable(module->errorString()));
        QObject *backend = module->property("backend").value<QObject *>();
        QVERIFY(backend);
        QQuickWindow window;
        window.resize(1024, 700);
        ui->setParentItem(window.contentItem());
        ui->setSize(QSizeF(window.size()));
        window.show();
        QTRY_VERIFY(backend->property("personalActions").toBool());
        QTRY_VERIFY(findItem(ui, "androidAppRow"));
        auto *row = findItem(ui, "androidAppRow");
        QVERIFY(row->isEnabled());
        auto *stack = findItem(ui, "androidAppsPageRow");
        QVERIFY(stack);
        QCOMPARE(stack->property("depth").toInt(), 1);
        saveCapture(window, "settings-list-wide");

        // A real pointer press in the KCM opens the existing app detail screen. The service
        // refuses the inspection first, then answers when asked again.
        service.denyActions = true;
        click(row);
        QTRY_COMPARE(stack->property("depth").toInt(), 2);
        QTRY_VERIFY(findItem(ui, "androidAppDetails"));
        QCOMPARE(findItem(ui, "androidAppDetails")->property("packageName").toString(), QStringLiteral("org.example.same"));
        QTRY_VERIFY(!findItem(ui, "androidAppDetails")->property("loadingInfo").toBool());
        QVERIFY(!findItem(ui, "androidAppDetails")->property("notice").toString().isEmpty());
        QTRY_VERIFY(findButton(ui, QStringLiteral("Try again")));
        saveCapture(window, "settings-inspect-error");
        service.denyActions = false;
        click(findButton(ui, QStringLiteral("Try again")));
        QTRY_VERIFY(findItem(ui, "androidPermissionChoice"));
        QTRY_VERIFY(!findItem(ui, "androidAppDetails")->property("loadingInfo").toBool());
        auto *permission = findItem(ui, "androidPermissionChoice");
        QVERIFY(permission->isEnabled());
        QTest::qWait(300);
        const QPointer<QQuickItem> samePermission(permission);
        saveCapture(window, "settings-permission-before");
        QVERIFY(QRect(QPoint(), window.size()).contains(permission->mapToScene(QPointF(permission->width()/2, permission->height()/2)).toPoint()));
        click(permission);
        auto *popup = permission->property("popup").value<QObject *>();
        QVERIFY(popup);
        QTRY_VERIFY(popup->property("visible").toBool());
        auto *popupContent = popup->property("contentItem").value<QQuickItem *>();
        QVERIFY(popupContent);
        QTRY_VERIFY(findButton(popupContent, QStringLiteral("Allow")));
        click(findButton(popupContent, QStringLiteral("Allow")));
        QTRY_COMPARE(permission->property("currentIndex").toInt(), 0);
        QFile grants(temp.filePath("data/_registry_/org.example.same.grants.json"));
        QTRY_VERIFY(grants.exists());
        QVERIFY(grants.open(QIODevice::ReadOnly));
        const QJsonObject stored = QJsonDocument::fromJson(grants.readAll()).object();
        QCOMPARE(stored.value("grants").toObject().value("android.permission.CAMERA").toObject().value("state").toString(), QStringLiteral("granted"));
        QVERIFY(samePermission);
        QCOMPARE(findItem(ui, "androidPermissionChoice"), samePermission.data());
        saveCapture(window, "settings-details-wide");
        auto *routes = ui->findChild<QObject *>("androidAppsNavigation");
        QVERIFY(routes);
        // Switching profile returns to the list. An active Work profile gets package actions
        // from the service, but never Personal's permission and web content settings.
        QVERIFY(QMetaObject::invokeMethod(routes, "selectProfile", Q_ARG(QVariant, QVariant(QStringLiteral("work")))));
        QTRY_COMPARE(stack->property("depth").toInt(), 1);
        QTRY_COMPARE(backend->property("selectedProfile").toString(), QStringLiteral("work"));
        QTRY_VERIFY(!backend->property("loading").toBool());
        QVERIFY(!backend->property("personalActions").toBool());
        QVERIFY(backend->property("packageActions").toBool());
        QTRY_VERIFY(findItem(ui, "androidAppRow"));
        QVERIFY(findItem(ui, "androidAppRow")->isEnabled());
        QVERIFY(service.requested.contains("work"));
        const auto inspectedBefore = service.inspectedFiles;
        service.calls.clear();
        QVERIFY(openApp(routes));
        QTRY_COMPARE(stack->property("depth").toInt(), 2);
        QTRY_VERIFY(findItem(ui, "androidAppDetails"));
        QCOMPARE(findItem(ui, "androidAppDetails")->property("packageName").toString(), QStringLiteral("org.example.same"));
        QTRY_VERIFY(service.calls.contains("GetStorage:work:org.example.same"));
        QTRY_VERIFY(findItem(ui, "androidStorageApp")->property("text").toString() != QStringLiteral("Unknown"));
        QVERIFY(findItem(ui, "androidAppSource")->isVisible()); // "Installed from a link", from the record
        QVERIFY(!findItem(ui, "androidPersonalSettings")->isVisible());
        QVERIFY(!findItem(ui, "androidPermissionChoice"));
        QVERIFY(findItem(ui, "androidClearData")->isEnabled());
        QTest::qWait(100);
        QCOMPARE(service.inspectedFiles, inspectedBefore); // nothing of Work was read to describe it
        saveCapture(window, "settings-work-details-wide");
        QVERIFY(closePage(routes));
        QTRY_COMPARE(stack->property("depth").toInt(), 1);
        QVERIFY(navigate(routes, "openFile", QStringLiteral("/tmp/fixture.apk")));
        QTRY_COMPARE(stack->property("depth").toInt(), 2);
        QTRY_VERIFY(findItem(ui, "androidInstallConfirm"));
        QVERIFY(closePage(routes));
        QTRY_COMPARE(stack->property("depth").toInt(), 1);
        saveCapture(window, "settings-work-list-wide");

        // A locked profile is not queried and presents an unavailable list, not personal data.
        QVERIFY(QMetaObject::invokeMethod(routes, "selectProfile", Q_ARG(QVariant, QVariant(QStringLiteral("secret")))));
        QTRY_VERIFY(!backend->property("loading").toBool());
        QVERIFY(backend->property("listError").toString().contains("locked", Qt::CaseInsensitive));
        QVERIFY(!service.requested.contains("secret"));
        QVERIFY(!openApp(routes));
        QCOMPARE(stack->property("depth").toInt(), 1);
        saveCapture(window, "settings-locked-wide");
        QTRY_VERIFY(findButton(ui, QStringLiteral("Refresh")));
        click(findButton(ui, QStringLiteral("Refresh")));
        QTRY_VERIFY(!backend->property("loading").toBool());
        QVERIFY(backend->property("listError").toString().contains("locked", Qt::CaseInsensitive));
        QVERIFY(!service.requested.contains("secret"));

        // Restore Personal, resize to phone-scale width, and exercise detail/back/confirm/cancel.
        QVERIFY(QMetaObject::invokeMethod(routes, "selectProfile", Q_ARG(QVariant, QVariant(QStringLiteral("personal")))));
        QTRY_VERIFY(backend->property("personalActions").toBool());
        window.resize(390, 720);
        ui->setSize(QSizeF(window.size()));
        QTRY_VERIFY(findItem(ui, "androidAppRow"));
        saveCapture(window, "settings-list-narrow");
        click(findItem(ui, "androidAppRow"));
        QTRY_COMPARE(stack->property("depth").toInt(), 2);
        QTRY_VERIFY(findItem(ui, "androidAppDetails"));
        QTRY_COMPARE(stack->property("currentIndex").toInt(), 1);
        QTest::qWait(300);
        QVERIFY(findItem(ui, "androidAppDetails")->mapToScene(QPointF(10,10)).x() >= 0);
        QVERIFY(findItem(ui, "androidAppDetails")->mapToScene(QPointF(10,10)).x() < window.width());
        saveCapture(window, "settings-details-narrow");
        // The standard Kirigami back control is visible and returns to the list on a narrow window.
        QTRY_VERIFY(findButton(ui, QStringLiteral("Navigate Back")));
        click(findButton(ui, QStringLiteral("Navigate Back")));
        QTRY_COMPARE(stack->property("currentIndex").toInt(), 0);
        QVariant closed;
        QVERIFY(navigate(routes, "openFile", QStringLiteral("/tmp/fixture.apk")));
        QTRY_COMPARE(stack->property("depth").toInt(), 2);
        QTRY_VERIFY(findItem(ui, "androidInstallConfirm"));
        QTRY_VERIFY(findItem(ui, "androidInstallCancel"));
        QTest::qWait(300);
        click(findItem(ui, "androidInstallCancel"));
        QTRY_COMPARE(stack->property("depth").toInt(), 1);
        QVERIFY(QMetaObject::invokeMethod(routes, "closePage", Q_RETURN_ARG(QVariant, closed)));
        QVERIFY(!closed.toBool());
        ui->setParentItem(nullptr);
    }

    void nativeKcmDeepLinkAndActivationUseExactProfile()
    {
        service.secondPersonalApp = true;
        const auto reset = qScopeGuard([&] { service.secondPersonalApp = false; service.denyPackages = false; });
        QCoreApplication::addLibraryPath(qEnvironmentVariable("ATL_KCM_PLUGIN_ROOT"));
        const auto metadata = KPluginMetaData::findPluginById(pluginNamespace, pluginId);
        QVERIFY(metadata.isValid());
        const QVariantList initial{QStringLiteral("personal"), QStringLiteral("org.example.same")};
        const auto result = KQuickConfigModuleLoader::loadModule(metadata, this, initial);
        QVERIFY2(result, qPrintable(result.errorString));
        std::unique_ptr<KQuickConfigModule> module(result.plugin);
        auto *ui = module->mainUi();
        QVERIFY(ui);
        auto *backend = module->property("backend").value<QObject *>();
        auto *stack = findItem(ui, "androidAppsPageRow");
        QVERIFY(backend);
        QVERIFY(stack);
        QQuickWindow window;
        window.resize(900, 700);
        ui->setParentItem(window.contentItem());
        ui->setSize(QSizeF(window.size()));
        window.show();
        QTRY_VERIFY(backend->property("personalActions").toBool());
        QTRY_COMPARE(stack->property("depth").toInt(), 2);
        QTRY_VERIFY(findItem(ui, "androidAppDetails"));
        QCOMPARE(findItem(ui, "androidAppDetails")->property("packageName").toString(), QStringLiteral("org.example.same"));

        // Same already-loaded KCM, new exact target.
        Q_EMIT module->activationRequested({QStringLiteral("personal"), QStringLiteral("org.example.other")});
        QTRY_VERIFY(findItem(ui, "androidAppDetails"));
        QTRY_VERIFY(findItem(ui, "androidAppDetails") &&
                    findItem(ui, "androidAppDetails")->property("packageName").toString() == QStringLiteral("org.example.other"));
        QTRY_VERIFY(findItem(ui, "androidPermissionChoice"));

        // The same package ID in an active Work profile opens Work's own detail page: package
        // actions yes, Personal's files and settings never.
        Q_EMIT module->activationRequested({QStringLiteral("work"), QStringLiteral("org.example.same")});
        QTRY_COMPARE(backend->property("selectedProfile").toString(), QStringLiteral("work"));
        QTRY_VERIFY(!backend->property("loading").toBool());
        QVERIFY(!backend->property("personalActions").toBool());
        QVERIFY(backend->property("packageActions").toBool());
        QTRY_COMPARE(stack->property("depth").toInt(), 2);
        QTRY_VERIFY(findItem(ui, "androidAppDetails"));
        QCOMPARE(findItem(ui, "androidAppDetails")->property("packageName").toString(), QStringLiteral("org.example.same"));
        QVERIFY(!findItem(ui, "androidPermissionChoice"));
        QVERIFY(service.requested.contains("work"));

        // A paused profile is listed but nothing opens.
        Q_EMIT module->activationRequested({QStringLiteral("nap"), QStringLiteral("org.example.same")});
        QTRY_COMPARE(backend->property("selectedProfile").toString(), QStringLiteral("nap"));
        QTRY_VERIFY(!backend->property("loading").toBool());
        QVERIFY(!backend->property("packageActions").toBool());
        QTRY_COMPARE(stack->property("depth").toInt(), 1);

        Q_EMIT module->activationRequested({QStringLiteral("secret"), QStringLiteral("org.example.same")});
        QTRY_COMPARE(backend->property("selectedProfile").toString(), QStringLiteral("secret"));
        QTRY_VERIFY(!backend->property("loading").toBool());
        QVERIFY(backend->property("listError").toString().contains("locked", Qt::CaseInsensitive));
        QVERIFY(!service.requested.contains("secret"));
        QCOMPARE(stack->property("depth").toInt(), 1);

        // Wrong/absent packages and malformed links are not converted to another app.
        Q_EMIT module->activationRequested({QStringLiteral("personal"), QStringLiteral("org.example.missing")});
        QTRY_COMPARE(backend->property("selectedProfile").toString(), QStringLiteral("personal"));
        QTRY_VERIFY(backend->property("personalActions").toBool());
        QTRY_COMPARE(stack->property("depth").toInt(), 1);
        Q_EMIT module->activationRequested({QStringLiteral("unknown"), QStringLiteral("org.example.same")});
        QTest::qWait(50);
        QCOMPARE(stack->property("depth").toInt(), 1);
        QVERIFY(!service.requested.contains("unknown"));

        Q_EMIT module->activationRequested(initial);
        QTRY_COMPARE(stack->property("depth").toInt(), 2);
        QTRY_VERIFY(findItem(ui, "androidAppDetails"));
        Q_EMIT module->activationRequested({QStringLiteral("personal"), QStringLiteral("../org.example.same")});
        QTRY_COMPARE(stack->property("depth").toInt(), 1);

        Q_EMIT module->activationRequested({QStringLiteral("work"), QStringLiteral("org.example.same")});
        QTRY_COMPARE(backend->property("selectedProfile").toString(), QStringLiteral("work"));
        QTRY_VERIFY(!backend->property("loading").toBool());
        service.denyPackages = true;
        Q_EMIT module->activationRequested(initial);
        QTRY_COMPARE(backend->property("selectedProfile").toString(), QStringLiteral("personal"));
        QTRY_VERIFY(!backend->property("loading").toBool());
        QVERIFY(!backend->property("personalActions").toBool());
        QVERIFY(backend->property("listError").toString().contains("denied", Qt::CaseInsensitive));
        QCOMPARE(stack->property("depth").toInt(), 1);
        ui->setParentItem(nullptr);
    }

    void actualLavenderSettingsCommandLineReactivates()
    {
        const QString executable = qEnvironmentVariable("ATL_LAVENDER_SETTINGS_EXECUTABLE");
        if (executable.isEmpty())
            QSKIP("The focused Fedora native Settings test supplies the exact qualified maintained executable.");
        service.secondPersonalApp = true;
        const auto reset = qScopeGuard([&] { service.secondPersonalApp = false; });
        QFile::remove(temp.filePath("inspect.log"));
        auto environment = QProcessEnvironment::systemEnvironment();
        if (!environment.value(QStringLiteral("DISPLAY")).isEmpty())
            environment.insert(QStringLiteral("QT_QPA_PLATFORM"), QStringLiteral("xcb"));
        QProcess list;
        list.setProcessEnvironment(environment);
        list.start(executable, {QStringLiteral("--list")});
        QVERIFY(list.waitForFinished(15000));
        const QByteArray modules = list.readAllStandardOutput();
        QVERIFY2(modules.contains(pluginId.toUtf8()), qPrintable(QString::fromUtf8(modules + list.readAllStandardError())));
        auto inspected = [&] {
            QFile log(temp.filePath("inspect.log"));
            if (!log.open(QIODevice::ReadOnly))
                return QStringList{};
            return QString::fromUtf8(log.readAll()).split(QLatin1Char('\n'), Qt::SkipEmptyParts);
        };
        QProcess first;
        first.setProcessEnvironment(environment);
        first.start(executable, {pluginId, QStringLiteral("--args"), QStringLiteral("personal org.example.same")});
        const auto stop = qScopeGuard([&] {
            if (first.state() != QProcess::NotRunning) {
                first.kill();
                first.waitForFinished(2000);
            }
        });
        QVERIFY(first.waitForStarted());
        const auto waitForInspection = [&](const QString &package) {
            QElapsedTimer timer;
            timer.start();
            while (!inspected().contains(package) && timer.elapsed() < 20000 && first.state() == QProcess::Running)
                QTest::qWait(100);
            return inspected().contains(package);
        };
        QVERIFY2(waitForInspection(QStringLiteral("org.example.same")),
                 qPrintable(first.errorString() + QString::fromUtf8(first.readAllStandardError() + first.readAllStandardOutput())));
        QVERIFY(first.state() == QProcess::Running);

        QProcess second;
        second.setProcessEnvironment(environment);
        second.start(executable, {pluginId, QStringLiteral("--args"), QStringLiteral("personal org.example.other")});
        QVERIFY(second.waitForStarted());
        QVERIFY2(waitForInspection(QStringLiteral("org.example.other")),
                 qPrintable(first.errorString() + QString::fromUtf8(first.readAllStandardError() + second.readAllStandardError())));
        QTRY_COMPARE(second.state(), QProcess::NotRunning);
        QCOMPARE(second.exitCode(), 0);
        QVERIFY(first.state() == QProcess::Running);
    }

#else
    void standaloneDeepLinkUsesSameNavigation_data()
    {
        QTest::addColumn<QString>("profile");
        QTest::addColumn<QString>("package");
        QTest::addColumn<QString>("selected");
        QTest::addColumn<bool>("detail");
        QTest::newRow("personal") << QStringLiteral("personal") << QStringLiteral("org.example.same") << QStringLiteral("personal") << true;
        QTest::newRow("work-same-id") << QStringLiteral("work") << QStringLiteral("org.example.same") << QStringLiteral("work") << true;
        QTest::newRow("paused") << QStringLiteral("nap") << QStringLiteral("org.example.same") << QStringLiteral("nap") << false;
        QTest::newRow("locked") << QStringLiteral("secret") << QStringLiteral("org.example.same") << QStringLiteral("secret") << false;
        QTest::newRow("missing-profile") << QStringLiteral("missing") << QStringLiteral("org.example.same") << QStringLiteral("personal") << false;
        QTest::newRow("missing-package") << QStringLiteral("personal") << QStringLiteral("org.example.missing") << QStringLiteral("personal") << false;
    }

    // What the list page says when a menu entry's App info or Uninstall cannot open its app.
    static QString linkProblem(QQuickWindow *window)
    {
        auto *message = findItem(window->contentItem(), "androidAppLinkProblem");
        return message && message->isVisible() ? message->property("text").toString() : QString();
    }

    void standaloneDeepLinkUsesSameNavigation()
    {
        QFETCH(QString, profile);
        QFETCH(QString, package);
        QFETCH(QString, selected);
        QFETCH(bool, detail);
        service.requested.clear();
        service.calls.clear();
        QFile::remove(temp.filePath("inspect.log"));
        Backend backend;
        QQmlApplicationEngine engine;
        engine.rootContext()->setContextProperty(QStringLiteral("Atl"), &backend);
        engine.rootContext()->setContextProperty(QStringLiteral("startFile"), QString());
        engine.rootContext()->setContextProperty(QStringLiteral("startApp"), package);
        engine.rootContext()->setContextProperty(QStringLiteral("startProfile"), profile);
        engine.rootContext()->setContextProperty(QStringLiteral("startUninstall"), QString());
        engine.load(QUrl(QStringLiteral("qrc:/org/oniimediaworks/rainbow/androidapps/qml/Main.qml")));
        QVERIFY(!engine.rootObjects().isEmpty());
        auto *window = qobject_cast<QQuickWindow *>(engine.rootObjects().first());
        QVERIFY(window);
        backend.refresh();
        QTRY_COMPARE(backend.selectedProfile(), selected);
        QTRY_VERIFY(!backend.loading());
        auto *routes = window->findChild<QObject *>("androidAppsNavigation");
        QVERIFY(routes);
        QTRY_VERIFY(!routes->property("linkPending").toBool());
        if (detail) {
            QVERIFY(linkProblem(window).isEmpty());
            QTRY_VERIFY(findItem(window->contentItem(), "androidAppDetails"));
            QCOMPARE(findItem(window->contentItem(), "androidAppDetails")->property("packageName").toString(), package);
            if (profile == QStringLiteral("work")) {
                // Work's own copy, through the service: no personal settings, nothing inspected from disk.
                QVERIFY(service.requested.contains(profile));
                QVERIFY(!backend.personalActions());
                QVERIFY(backend.packageActions());
                QCOMPARE(backend.apps().first().toMap().value("label").toString(), QStringLiteral("Work copy"));
                QTRY_VERIFY(service.calls.contains("GetStorage:work:org.example.same"));
                QVERIFY(!findItem(window->contentItem(), "androidPermissionChoice"));
                QVERIFY(!QFile::exists(temp.filePath("inspect.log")));
                saveCapture(*window, "standalone-work-details");
            } else {
                QTRY_VERIFY(findItem(window->contentItem(), "androidPermissionChoice"));
                saveCapture(*window, "standalone-details");
            }
        } else {
            QVERIFY(!findItem(window->contentItem(), "androidAppDetails"));
            QVERIFY(!QFile::exists(temp.filePath("inspect.log")));
            // Never a silent landing on another list: the reason is on screen.
            QTRY_VERIFY(!linkProblem(window).isEmpty());
            const QString problem = linkProblem(window);
            if (profile == QStringLiteral("nap"))
                QVERIFY2(problem.contains("paused"), qPrintable(problem));
            else if (profile == QStringLiteral("secret"))
                QVERIFY2(problem.contains("locked"), qPrintable(problem));
            else if (profile == QStringLiteral("missing"))
                QVERIFY2(problem.contains("“missing”") && problem.contains(package), qPrintable(problem));
            else
                QVERIFY2(problem.contains(package) && problem.contains("Personal"), qPrintable(problem));
            saveCapture(*window, QStringLiteral("standalone-link-%1").arg(QString::fromUtf8(QTest::currentDataTag())));
            if (profile == QStringLiteral("nap")) {
                QVERIFY(service.requested.contains(profile));
                QVERIFY(!backend.packageActions());
            }
            if (profile == QStringLiteral("secret")) {
                QVERIFY(!backend.packageActions());
                QVERIFY(!service.requested.contains(profile));
                QVERIFY(backend.listError().contains("locked", Qt::CaseInsensitive));
            }
        }
    }

    // A work menu entry's Uninstall action: Work's page with the uninstall question open, and
    // nothing removed until the person answers.
    void standaloneUninstallLinkOpensProfileQuestion()
    {
        service.requested.clear();
        service.calls.clear();
        Backend backend;
        QQmlApplicationEngine engine;
        engine.rootContext()->setContextProperty(QStringLiteral("Atl"), &backend);
        engine.rootContext()->setContextProperty(QStringLiteral("startFile"), QString());
        engine.rootContext()->setContextProperty(QStringLiteral("startApp"), QString());
        engine.rootContext()->setContextProperty(QStringLiteral("startProfile"), QStringLiteral("work"));
        engine.rootContext()->setContextProperty(QStringLiteral("startUninstall"), QStringLiteral("org.example.same"));
        engine.load(QUrl(QStringLiteral("qrc:/org/oniimediaworks/rainbow/androidapps/qml/Main.qml")));
        QVERIFY(!engine.rootObjects().isEmpty());
        auto *window = qobject_cast<QQuickWindow *>(engine.rootObjects().first());
        QVERIFY(window);
        backend.refresh();
        QTRY_COMPARE(backend.selectedProfile(), QStringLiteral("work"));
        QTRY_VERIFY(findItem(window->contentItem(), "androidAppDetails"));
        QCOMPARE(findItem(window->contentItem(), "androidAppDetails")->property("packageName").toString(), QStringLiteral("org.example.same"));
        auto *dialog = findItem(window->contentItem(), "androidAppDetails")->findChild<QObject *>("androidUninstallDialog");
        QVERIFY(dialog);
        QTRY_VERIFY(dialog->property("opened").toBool() || dialog->property("visible").toBool());
        QVERIFY(linkProblem(window).isEmpty());
        for (const auto &call : std::as_const(service.calls))
            QVERIFY2(!call.startsWith(QStringLiteral("Uninstall")), qPrintable(call));
        saveCapture(*window, "standalone-work-uninstall-question");
    }
#endif
};

QTEST_MAIN(AppsUiTest)
#include "apps_ui_test.moc"
