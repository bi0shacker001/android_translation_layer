// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <QCryptographicHash>
#include <QDBusArgument>
#include <QDBusConnection>
#include <QDBusMessage>
#include <QDBusUnixFileDescriptor>
#include <QDBusVirtualObject>
#include <QFile>
#include <QFileInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QRegularExpression>
#include <QStringList>
#include <QTimer>

// A real isolated session bus, with synthetic package records only. It plays the part of
// Android1 as doc/RuntimeService.md specifies it: package actions need an active profile,
// Install returns an operation id at once and ends with an OperationProgress receipt, and
// Install(expectedSha256) fails that receipt when the bytes are not the inspected ones.
class InventoryFixture : public QDBusVirtualObject
{
public:
	// How Install reports, to exercise the orderings a client must survive.
	enum class InstallMode {
		Normal,               // reply, then PackagesChanged, then done
		EarlyReceipts,        // running, PackagesChanged and done all before the reply
		PackagesChangedFirst, // reply, PackagesChanged at once, done only 400 ms later
		Fail,                 // reply, then a failed receipt (SignerMismatch)
		WrongPackage,         // done, but for another package than the file's
		Silent,               // reply, and no receipt ever
	};

	QStringList requested;     // profiles whose ListPackages was asked
	QStringList calls;         // package actions: "Method:profile:package"
	QStringList inspectedFiles; // path of every Inspect
	QJsonObject lastInstallOptions;
	QString lastInstallProfile;
	QByteArray lastInstallBytes;
	int installCalls = 0;
	InstallMode installMode = InstallMode::Normal;
	QString failMethod;        // this method answers Busy
	bool denyPackages = false;
	bool denyProfiles = false;
	bool denyActions = false;  // package actions answer NotAllowed
	bool secondPersonalApp = false;
	bool holdWork = false;
	bool privateUnlocked = false;
	bool holdPrivate = false;
	QString malformedProfile;

	void resetActions()
	{
		calls.clear();
		inspectedFiles.clear();
		lastInstallOptions = {};
		lastInstallProfile.clear();
		lastInstallBytes.clear();
		installCalls = 0;
		installMode = InstallMode::Normal;
		failMethod.clear();
		denyActions = false;
	}

	QString introspect(const QString &) const override { return {}; }

	bool handleMessage(const QDBusMessage &message, const QDBusConnection &connection) override
	{
		if (message.interface() != QStringLiteral("com.oniimediaworks.rainbow.Android1"))
			return false;
		const QString member = message.member();
		if (member == QStringLiteral("ListProfiles")) {
			if (denyProfiles) {
				connection.send(message.createErrorReply(error("NotAllowed"), QStringLiteral("fixture")));
			} else {
				QJsonArray profiles{
					QJsonObject{{"id", "personal"}, {"name", "Personal"}, {"kind", "personal"}, {"state", "active"}},
					QJsonObject{{"id", "work"}, {"name", "Work"}, {"kind", "work"}, {"state", "active"}},
					QJsonObject{{"id", "nap"}, {"name", "Napping"}, {"kind", "work"}, {"state", "paused"}},
					QJsonObject{{"id", "secret"}, {"name", "Private"}, {"kind", "private"}, {"state", privateUnlocked ? "active" : "locked"}},
				};
				if (!malformedProfile.isEmpty())
					profiles.append(QJsonObject{{"id", malformedProfile}, {"name", "Bad"}, {"kind", "custom"}, {"state", "active"}});
				connection.send(message.createReply(QVariantList{QString::fromUtf8(QJsonDocument(profiles).toJson())}));
			}
			return true;
		}
		if (member == QStringLiteral("Inspect"))
			return inspect(message, connection);
		if (member == QStringLiteral("Install"))
			return install(message, connection);
		if (member == QStringLiteral("Uninstall") || member == QStringLiteral("Launch") || member == QStringLiteral("ClearData")
		    || member == QStringLiteral("ClearCache") || member == QStringLiteral("GetStorage"))
			return packageAction(member, message, connection);
		if (member != QStringLiteral("ListPackages") || message.arguments().size() != 1)
			return false;
		const QString profile = message.arguments().first().toString();
		requested.append(profile);
		if (denyPackages) {
			connection.send(message.createErrorReply(error("NotAllowed"), QStringLiteral("fixture")));
			return true;
		}
		const QString label = profile == "personal" ? "Personal copy" : "Work copy";
		QJsonArray apps{
			QJsonObject{{"packageName", "org.example.same"}, {"label", label}, {"versionName", "1.0"}, {"versionCode", 1},
			            {"source", profile == "personal" ? "file" : "link"}},
		};
		if (profile == "personal" && secondPersonalApp)
			apps.append(QJsonObject{{"packageName", "org.example.other"}, {"label", "Other personal app"}, {"versionName", "1.0"}, {"versionCode", 1}});
		auto answer = [connection, message, apps]() {
			connection.send(message.createReply(QVariantList{QString::fromUtf8(QJsonDocument(apps).toJson())}));
		};
		if ((profile == "work" && holdWork) || (profile == "secret" && holdPrivate))
			QTimer::singleShot(250, this, answer);
		else
			answer();
		return true;
	}

private:
	int nextOperation = 0;

	static QString error(const char *name) { return QStringLiteral("com.oniimediaworks.rainbow.Android1.Error.") + QLatin1String(name); }

	// The error the service gives for a profile that cannot take package actions, else "".
	QString profileError(const QString &profile) const
	{
		if (profile == "personal" || profile == "work")
			return {};
		if (profile == "nap")
			return QStringLiteral("Paused");
		if (profile == "secret")
			return privateUnlocked ? QString() : QStringLiteral("Locked");
		return QStringLiteral("NoSuchProfile");
	}

	// Replies with an error and returns true when the call must not go on.
	bool refuse(const QDBusMessage &message, const QDBusConnection &connection, const QString &profile) const
	{
		if (denyActions) {
			connection.send(message.createErrorReply(error("NotAllowed"), QStringLiteral("fixture")));
			return true;
		}
		const QString problem = profileError(profile);
		if (problem.isEmpty())
			return false;
		connection.send(message.createErrorReply(error(problem.toLatin1().constData()), QStringLiteral("fixture")));
		return true;
	}

	static QByteArray readAll(const QDBusUnixFileDescriptor &descriptor, QString *path)
	{
		QFile file;
		if (!descriptor.isValid() || !file.open(descriptor.fileDescriptor(), QIODevice::ReadOnly, QFileDevice::DontCloseHandle))
			return {};
		if (path)
			*path = QFile::symLinkTarget(QStringLiteral("/proc/self/fd/%1").arg(descriptor.fileDescriptor()));
		return file.readAll();
	}

	static QString sha256Of(const QByteArray &bytes) { return QString::fromLatin1(QCryptographicHash::hash(bytes, QCryptographicHash::Sha256).toHex()); }

	// What ATL's --inspect would say. A JSON file describes itself; any other file is described
	// by its name, as the old command-line stand-in did.
	static QJsonObject describe(const QByteArray &bytes, const QString &path)
	{
		const QJsonObject own = QJsonDocument::fromJson(bytes).object();
		if (!own.isEmpty())
			return own;
		QString name = QFileInfo(path).fileName();
		if (name.endsWith(QStringLiteral(".apk")))
			name.chop(4);
		static const QRegularExpression valid(QStringLiteral("\\A[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+\\z"));
		if (!valid.match(name).hasMatch())
			return {};
		return QJsonObject{{"packageName", name}, {"label", name == "org.example.same" ? "Personal copy" : "Other personal app"},
		                   {"versionName", "1.0"}, {"versionCode", 1}, {"verdict", "reinstall"},
		                   {"permissions", QJsonArray{"android.permission.CAMERA"}}};
	}

	bool inspect(const QDBusMessage &message, const QDBusConnection &connection)
	{
		if (message.arguments().size() != 2)
			return false;
		const QString profile = message.arguments().at(0).toString();
		if (refuse(message, connection, profile))
			return true;
		QString path;
		const QByteArray bytes = readAll(message.arguments().at(1).value<QDBusUnixFileDescriptor>(), &path);
		inspectedFiles.append(path);
		QJsonObject info = describe(bytes, path);
		if (info.isEmpty()) {
			connection.send(message.createErrorReply(error("Invalid"), QStringLiteral("ATL could not read the file as an Android app")));
			return true;
		}
		const QString log = qEnvironmentVariable("ATL_TEST_INSPECT_LOG");
		if (!log.isEmpty()) {
			QFile out(log);
			if (out.open(QIODevice::Append))
				out.write((info.value("packageName").toString() + QLatin1Char('\n') + path + QLatin1Char('\n')).toUtf8());
		}
		info.insert("apkSha256", sha256Of(bytes));
		info.insert("apkSize", double(bytes.size()));
		info.insert("profile", profile);
		connection.send(message.createReply(QVariantList{QString::fromUtf8(QJsonDocument(info).toJson(QJsonDocument::Compact))}));
		return true;
	}

	static void progress(const QDBusConnection &connection, const QString &operation, const QString &state, const QVariantMap &details = {})
	{
		auto signal = QDBusMessage::createSignal(QStringLiteral("/com/oniimediaworks/rainbow/Android1"),
		                                         QStringLiteral("com.oniimediaworks.rainbow.Android1"), QStringLiteral("OperationProgress"));
		signal << operation << state << (state == QStringLiteral("done") ? 1.0 : 0.0) << details;
		connection.send(signal);
	}

	static void packagesChanged(const QDBusConnection &connection, const QString &profile)
	{
		auto signal = QDBusMessage::createSignal(QStringLiteral("/com/oniimediaworks/rainbow/Android1"),
		                                         QStringLiteral("com.oniimediaworks.rainbow.Android1"), QStringLiteral("PackagesChanged"));
		signal << profile;
		connection.send(signal);
	}

	bool install(const QDBusMessage &message, const QDBusConnection &connection)
	{
		if (message.arguments().size() != 3)
			return false;
		const QString profile = message.arguments().at(0).toString();
		const QVariantMap options = qdbus_cast<QVariantMap>(message.arguments().at(2).value<QDBusArgument>());
		++installCalls;
		lastInstallProfile = profile;
		lastInstallOptions = QJsonObject::fromVariantMap(options);
		if (refuse(message, connection, profile))
			return true;
		if (options.value(QStringLiteral("confirmed")).toBool() != true) {
			connection.send(message.createErrorReply(error("NotAllowed"), QStringLiteral("Show the install confirmation before installing")));
			return true;
		}
		const QByteArray bytes = readAll(message.arguments().at(1).value<QDBusUnixFileDescriptor>(), nullptr);
		lastInstallBytes = bytes;
		const QString operation = QStringLiteral("op%1").arg(++nextOperation);
		const QString package = describe(bytes, QString()).value("packageName").toString(
		    QStringLiteral("org.example.app"));
		const bool sameBytes = options.value(QStringLiteral("expectedSha256")).toString() == sha256Of(bytes);
		const QJsonObject own = QJsonDocument::fromJson(bytes).object();
		const auto finish = [=]() {
			if (!sameBytes) {
				progress(connection, operation, QStringLiteral("failed"),
				         {{"error", "Invalid"}, {"message", "The file is not the one that was checked; choose it again"}});
			} else if (installMode == InstallMode::Fail || own.value("failWith").isString()) {
				progress(connection, operation, QStringLiteral("failed"),
				         {{"error", own.value("failWith").toString("SignerMismatch")},
				          {"message", "This APK is not signed by the same developer as the installed app"}});
			} else {
				packagesChanged(connection, profile);
				progress(connection, operation, QStringLiteral("done"),
				         {{"package", installMode == InstallMode::WrongPackage ? QStringLiteral("org.example.wrong") : package},
				          {"menuEntry", true}});
			}
		};
		switch (installMode) {
		case InstallMode::EarlyReceipts:
			progress(connection, operation, QStringLiteral("running"));
			finish();
			connection.send(message.createReply(QVariantList{operation}));
			break;
		case InstallMode::PackagesChangedFirst:
			connection.send(message.createReply(QVariantList{operation}));
			progress(connection, operation, QStringLiteral("running"));
			packagesChanged(connection, profile);
			QTimer::singleShot(400, this, [=]() {
				progress(connection, operation, sameBytes ? QStringLiteral("done") : QStringLiteral("failed"),
				         sameBytes ? QVariantMap{{"package", package}, {"menuEntry", true}}
				                   : QVariantMap{{"error", "Invalid"}, {"message", "The file is not the one that was checked; choose it again"}});
			});
			break;
		case InstallMode::Silent:
			connection.send(message.createReply(QVariantList{operation}));
			progress(connection, operation, QStringLiteral("running"));
			break;
		default:
			connection.send(message.createReply(QVariantList{operation}));
			QTimer::singleShot(30, this, [=]() {
				progress(connection, operation, QStringLiteral("running"));
				finish();
			});
			break;
		}
		return true;
	}

	bool packageAction(const QString &member, const QDBusMessage &message, const QDBusConnection &connection)
	{
		if (message.arguments().size() < 2)
			return false;
		const QString profile = message.arguments().at(0).toString();
		const QString package = message.arguments().at(1).toString();
		calls.append(member + QLatin1Char(':') + profile + QLatin1Char(':') + package
		             + (member == QStringLiteral("Uninstall") ? (message.arguments().at(2).toBool() ? QStringLiteral(":keep") : QStringLiteral(":delete")) : QString()));
		if (refuse(message, connection, profile))
			return true;
		if (member == failMethod) {
			connection.send(message.createErrorReply(error("Busy"), QStringLiteral("still running")));
			return true;
		}
		if (member == QStringLiteral("GetStorage")) {
			const bool personal = profile == "personal";
			const QJsonObject sizes{{"app", personal ? 1000 : 2000}, {"data", personal ? 200 : 400}, {"cache", personal ? 30 : 60}};
			connection.send(message.createReply(QVariantList{QString::fromUtf8(QJsonDocument(sizes).toJson(QJsonDocument::Compact))}));
			return true;
		}
		connection.send(message.createReply());
		return true;
	}
};
