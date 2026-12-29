// SPDX-License-Identifier: GPL-3.0-only
// Android apps: installs and manages the Android apps that ATL runs (mytop-project/tracker#1011).
#include "backend.h"

#include <QApplication>
#include <QCommandLineParser>
#include <QFileInfo>
#include <QIcon>
#include <QQmlApplicationEngine>
#include <QQmlContext>
#include <QUrl>

int main(int argc, char *argv[])
{
	QApplication app(argc, argv);
	app.setApplicationName(QStringLiteral("rainbow-android-apps"));
	app.setApplicationDisplayName(QObject::tr("Android apps"));
	app.setOrganizationDomain(QStringLiteral("oniimediaworks.com"));
	app.setDesktopFileName(QStringLiteral("com.oniimediaworks.rainbow.AndroidApps"));
	app.setWindowIcon(QIcon::fromTheme(QStringLiteral("application-vnd.android.package-archive")));

	QCommandLineParser parser;
	parser.setApplicationDescription(QObject::tr("Install and manage Android apps."));
	parser.addHelpOption();
	QCommandLineOption appOption(QStringLiteral("app"), QObject::tr("Open the page of an installed app."), QStringLiteral("package"));
	QCommandLineOption uninstallOption(QStringLiteral("uninstall"), QObject::tr("Ask to remove an installed app."), QStringLiteral("package"));
	parser.addOption(appOption);
	parser.addOption(uninstallOption);
	parser.addPositionalArgument(QStringLiteral("file"), QObject::tr("An .apk file to install."), QStringLiteral("[file.apk]"));
	parser.process(app);

	QString file;
	if (!parser.positionalArguments().isEmpty()) {
		const QString arg = parser.positionalArguments().constFirst();
		const QUrl url = QUrl::fromUserInput(arg, QFileInfo(arg).absolutePath());
		file = url.isLocalFile() ? QFileInfo(url.toLocalFile()).absoluteFilePath() : arg;
	}

	Backend backend;
	QQmlApplicationEngine engine;
	engine.rootContext()->setContextProperty(QStringLiteral("Atl"), &backend);
	engine.rootContext()->setContextProperty(QStringLiteral("startFile"), file);
	engine.rootContext()->setContextProperty(QStringLiteral("startApp"), parser.value(appOption));
	engine.rootContext()->setContextProperty(QStringLiteral("startUninstall"), parser.value(uninstallOption));
	QObject::connect(&engine, &QQmlApplicationEngine::objectCreationFailed, &app, [] { QCoreApplication::exit(1); }, Qt::QueuedConnection);
	engine.load(QUrl(QStringLiteral("qrc:/org/oniimediaworks/rainbow/androidapps/qml/Main.qml")));
	backend.refresh();
	return app.exec();
}
