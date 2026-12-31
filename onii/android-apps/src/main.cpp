// SPDX-License-Identifier: GPL-3.0-only
// Android apps: installs and manages the Android apps that ATL runs (mytop-project/tracker#1011).
#include "backend.h"
#include "confirm.h"

#include <QApplication>
#include <QCommandLineParser>
#include <QFileInfo>
#include <QRegularExpression>
#include <QTextStream>
#include <QIcon>
#include <QQmlApplicationEngine>
#include <QQmlContext>
#include <QUrl>

int main(int argc, char *argv[])
{
	// The runtime service's install question (doc/RuntimeService.md, `atl.install`): only this exact
	// single argument, with the reviewed metadata on standard input and never on the command line.
	if (argc >= 2 && QByteArray(argv[1]) == "--confirm-install")
		return InstallConfirm::runStandalone(argc, argv);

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
	QCommandLineOption profileOption(QStringLiteral("profile"), QObject::tr("Select the Android profile for --app or --uninstall (default: personal)."), QStringLiteral("profile"));
	parser.addOption(profileOption);
	parser.addOption(appOption);
	parser.addOption(uninstallOption);
	parser.addPositionalArgument(QStringLiteral("file"), QObject::tr("An .apk, .xapk, .apkm or .apks file to install."), QStringLiteral("[file]"));
	parser.process(app);

	// Menu entries call --app/--uninstall PACKAGE --profile ID (src/main-executable/main.c,
	// write_own_launcher): exactly one package, in exactly one profile.
	const auto profile = parser.isSet(profileOption) ? parser.value(profileOption) : QStringLiteral("personal");
	static const QRegularExpression profilePattern(QStringLiteral("\\A[a-z][a-z0-9-]{0,31}\\z"));
	const bool appLink = parser.isSet(appOption), uninstallLink = parser.isSet(uninstallOption);
	const QString package = appLink ? parser.value(appOption) : parser.value(uninstallOption);
	if ((parser.isSet(profileOption) && (appLink == uninstallLink || parser.values(profileOption).size() != 1
	      || !parser.positionalArguments().isEmpty()))
	    || ((appLink || uninstallLink) && (parser.values(appLink ? appOption : uninstallOption).size() != 1
	      || !Backend::validPackage(package) || !profilePattern.match(profile).hasMatch()))) {
		QTextStream(stderr) << QObject::tr("Expected --app PACKAGE or --uninstall PACKAGE, with an optional --profile PROFILE.") << Qt::endl;
		return 2;
	}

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
	engine.rootContext()->setContextProperty(QStringLiteral("startProfile"), profile);
	engine.rootContext()->setContextProperty(QStringLiteral("startUninstall"), parser.value(uninstallOption));
	QObject::connect(&engine, &QQmlApplicationEngine::objectCreationFailed, &app, [] { QCoreApplication::exit(1); }, Qt::QueuedConnection);
	engine.load(QUrl(QStringLiteral("qrc:/org/oniimediaworks/rainbow/androidapps/qml/Main.qml")));
	backend.refresh();
	return app.exec();
}
