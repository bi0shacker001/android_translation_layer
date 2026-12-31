// SPDX-License-Identifier: GPL-3.0-only
#include "backend.h"

#include <QDBusConnection>
#include <QDBusError>
#include <QDBusMessage>
#include <QDBusMetaType>
#include <QDBusPendingCallWatcher>
#include <QDBusPendingReply>
#include <QDBusUnixFileDescriptor>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLocale>
#include <QRegularExpression>
#include <QSet>
#include <QSaveFile>
#include <QStandardPaths>

#include <algorithm>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

namespace {

// The groups of ATL's runtime permission prompt (ATLPermissions.java); one answer covers a group.
struct Group {
	const char *id;
	const char *label;
	QStringList permissions;
};

const QList<Group> &groups()
{
	static const QList<Group> list = {
		{"microphone", QT_TR_NOOP("Microphone"), {QStringLiteral("android.permission.RECORD_AUDIO")}},
		{"location", QT_TR_NOOP("Location"),
		 {QStringLiteral("android.permission.ACCESS_FINE_LOCATION"), QStringLiteral("android.permission.ACCESS_COARSE_LOCATION"),
		  QStringLiteral("android.permission.ACCESS_BACKGROUND_LOCATION")}},
		{"camera", QT_TR_NOOP("Camera"), {QStringLiteral("android.permission.CAMERA")}},
	};
	return list;
}

// ATL's built-in WebView list (android_webkit_WebView.c).
const QStringList builtinWebview = {
	QStringLiteral("de.baumann.browser"), QStringLiteral("org.wikipedia"), QStringLiteral("com.fsck.k9"),
	QStringLiteral("im.vector.app"), QStringLiteral("org.tasks"),
};

// The Android1 service is the inventory and package authority. There is no CLI fallback.
const QString androidService = QStringLiteral("com.oniimediaworks.rainbow.Android1");
const QString androidPath = QStringLiteral("/com/oniimediaworks/rainbow/Android1");

void callInventory(QObject *owner, const QString &method, const QVariantList &args,
                   std::function<void(const QDBusPendingReply<QString> &)> done)
{
	auto message = QDBusMessage::createMethodCall(androidService, androidPath, androidService, method);
	message.setArguments(args);
	auto *watcher = new QDBusPendingCallWatcher(QDBusConnection::sessionBus().asyncCall(message, 5000), owner);
	QObject::connect(watcher, &QDBusPendingCallWatcher::finished, owner,
	                 [watcher, done = std::move(done)]() {
	                     QDBusPendingReply<QString> reply = *watcher;
	                     done(reply);
	                     watcher->deleteLater();
	                 });
}

QString inventoryError(const QDBusError &error)
{
	const QString name = error.name();
	if (name.endsWith(QStringLiteral(".NotAllowed")) || error.type() == QDBusError::AccessDenied)
		return Backend::tr("The Android service denied access to these apps.");
	if (name.endsWith(QStringLiteral(".Locked")))
		return Backend::tr("This profile is locked.");
	if (name.endsWith(QStringLiteral(".NoSuchProfile")))
		return Backend::tr("This profile is no longer available.");
	return Backend::tr("Could not read the Android service. Try again.");
}

// Bundle files are told apart by name only to word a refusal; the service decides by content.
bool isBundlePath(const QString &path)
{
	for (const char *suffix : {".xapk", ".apkm", ".apks"})
		if (path.endsWith(QLatin1String(suffix), Qt::CaseInsensitive))
			return true;
	return false;
}

// The sentence for a service error that means the same thing wherever it comes from;
// empty when the caller has to say it in its own words.
QString commonError(const QString &name)
{
	const auto is = [&name](const char *suffix) { return name.endsWith(QLatin1String(suffix)); };
	if (is(".NotAllowed") || is(".AccessDenied"))
		return Backend::tr("The Android service denied access to these apps.");
	if (is(".Locked"))
		return Backend::tr("This profile is locked.");
	if (is(".Paused"))
		return Backend::tr("This profile is paused.");
	if (is(".NoSuchProfile"))
		return Backend::tr("This profile is no longer available.");
	if (is(".NoSuchPackage"))
		return Backend::tr("This app is not installed in this profile.");
	if (is(".Busy"))
		return Backend::tr("This app is still running or being changed. Close it and try again.");
	if (is(".ServiceUnknown") || is(".NoReply") || is(".Disconnected"))
		return Backend::tr("The Android service did not answer. Try again.");
	return {};
}

QString installFailure(const QString &name, const QString &message)
{
	const auto is = [&name](const char *suffix) { return name.endsWith(QLatin1String(suffix)); };
	if (is("SignerMismatch"))
		return Backend::tr("This file is signed by someone other than whoever signed the installed app, so it can't replace it.");
	if (is("Downgrade"))
		return Backend::tr("This is an older version than the installed one, so it can't replace it.");
	if (is("CannotRun"))
		return Backend::tr("This app can't run on this device: %1").arg(message);
	if (is("Invalid") && !message.isEmpty())
		return Backend::tr("Installing failed: %1").arg(message);
	const QString common = commonError(name);
	if (!common.isEmpty())
		return common;
	return Backend::tr("Installing failed: %1").arg(message.isEmpty() ? Backend::tr("unknown error") : message);
}

QVariantList parseProfiles(const QString &json, QString *error)
{
	const auto document = QJsonDocument::fromJson(json.toUtf8());
	QVariantList result;
	QSet<QString> ids;
	static const QRegularExpression idPattern(QStringLiteral("\\A[a-z][a-z0-9-]{0,31}\\z"));
	if (!document.isArray()) {
		*error = Backend::tr("The Android service returned an invalid profile list.");
		return {};
	}
	for (const QJsonValue &value : document.array()) {
		const auto record = value.toObject();
		const auto id = record.value(QStringLiteral("id")).toString();
		const auto name = record.value(QStringLiteral("name")).toString();
		const auto state = record.value(QStringLiteral("state")).toString();
		const auto kind = record.value(QStringLiteral("kind")).toString();
		if (!idPattern.match(id).hasMatch() || ids.contains(id) || name.trimmed().isEmpty()
		    || !QStringList{QStringLiteral("active"), QStringLiteral("paused"), QStringLiteral("locked")}.contains(state)
		    || !QStringList{QStringLiteral("personal"), QStringLiteral("work"), QStringLiteral("private"),
		                    QStringLiteral("disposable"), QStringLiteral("custom")}.contains(kind)
		    || ((id == QStringLiteral("personal")) != (kind == QStringLiteral("personal")))) {
			*error = Backend::tr("The Android service returned an invalid profile list.");
			return {};
		}
		ids.insert(id);
		result.append(QVariantMap{{QStringLiteral("id"), id}, {QStringLiteral("name"), name},
		                          {QStringLiteral("state"), state}, {QStringLiteral("kind"), kind}});
	}
	return result;
}

// Opens a regular file for the service to read, never blocking on a pipe or device.
// Returns -1 for anything else. `st` describes the very file that was opened.
int openRegular(const QString &path, struct stat *st)
{
	const QByteArray name = QFile::encodeName(path);
	const int fd = ::open(name.constData(), O_RDONLY | O_CLOEXEC | O_NONBLOCK | O_NOCTTY);
	if (fd < 0)
		return -1;
	if (::fstat(fd, st) != 0 || !S_ISREG(st->st_mode)) {
		::close(fd);
		return -1;
	}
	::fcntl(fd, F_SETFL, ::fcntl(fd, F_GETFL) & ~O_NONBLOCK);
	return fd;
}

bool validSha256(const QString &sha)
{
	static const QRegularExpression pattern(QStringLiteral("\\A[0-9a-f]{64}\\z"));
	return pattern.match(sha).hasMatch();
}

constexpr int actionTimeoutMs = 30000;

} // namespace

Backend::Backend(QObject *parent)
	: QObject(parent)
{
	// OperationProgress carries a{sv}; make sure a slot can receive it as a QVariantMap.
	qDBusRegisterMetaType<QVariantMap>();
	auto bus = QDBusConnection::sessionBus();
	bus.connect(androidService, androidPath, androidService, QStringLiteral("ProfilesChanged"), this, SLOT(profilesUpdated()));
	bus.connect(androidService, androidPath, androidService, QStringLiteral("PackagesChanged"), this, SLOT(packagesUpdated(QString)));
	bus.connect(androidService, androidPath, androidService, QStringLiteral("OperationProgress"), this,
	            SLOT(operationProgress(QString,QString,double,QVariantMap)));
	// The service always ends an operation with a receipt; this only guards a service that went away.
	m_installWatchdog.setSingleShot(true);
	m_installWatchdog.setInterval(10 * 60 * 1000);
	connect(&m_installWatchdog, &QTimer::timeout, this, [this] {
		if (m_install.active)
			finishInstall(false, tr("The Android service did not report whether the app was installed. Refresh the list to check."));
	});
}

void Backend::profilesUpdated() { refresh(); }
void Backend::packagesUpdated(const QString &profile)
{
	// Only a hint to reload. It never decides whether an install worked: that is the receipt.
	if (profile == m_selectedProfile)
		refresh();
}

QString Backend::dataBase() const
{
	// Mirrors ATLPaths.java and main.c.
	const QString configured = qEnvironmentVariable("ANDROID_APP_DATA_DIR");
	if (!configured.isEmpty())
		return QDir::cleanPath(QDir(configured).absolutePath());
	return QDir::home().filePath(QStringLiteral(".local/share/android_translation_layer"));
}

QString Backend::registryDir() const { return dataBase() + QStringLiteral("/_registry_"); }

QString Backend::installedApk(const QString &package) const
{
	return personalActions() && validPackage(package)
	       ? dataBase() + QStringLiteral("/_installed_apks_/") + package + QStringLiteral(".apk") : QString();
}

QString Backend::allowlistPath() const
{
	return QStandardPaths::writableLocation(QStandardPaths::GenericConfigLocation) + QStringLiteral("/atl/webview-allowlist");
}

bool Backend::validPackage(const QString &package)
{
	static const QRegularExpression re(QStringLiteral("\\A[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+\\z"));
	return package.size() <= 247 && re.match(package).hasMatch();
}

QVariantList Backend::parseList(const QByteArray &json, QString *error, bool strict)
{
	QJsonParseError parse;
	const QJsonDocument doc = QJsonDocument::fromJson(json, &parse);
	if (!doc.isArray()) {
		if (error)
			*error = parse.error != QJsonParseError::NoError ? parse.errorString() : QStringLiteral("not a list");
		return {};
	}
	QVariantList result;
	QSet<QString> seen;
	for (const QJsonValue &value : doc.array()) {
		const QJsonObject o = value.toObject();
		const QString package = o.value(QStringLiteral("packageName")).toString();
		if (!validPackage(package) || seen.contains(package)) {
			if (strict) {
				if (error)
					*error = tr("The Android service returned an invalid package list.");
				return {};
			}
			continue;
		}
		seen.insert(package);
		QVariantMap app;
		app[QStringLiteral("packageName")] = package;
		const QString label = o.value(QStringLiteral("label")).toString();
		app[QStringLiteral("label")] = label.isEmpty() ? package : label;
		app[QStringLiteral("versionName")] = o.value(QStringLiteral("versionName")).toString();
		app[QStringLiteral("versionCode")] = o.value(QStringLiteral("versionCode")).toVariant();
		app[QStringLiteral("abis")] = o.value(QStringLiteral("abis")).toArray().toVariantList();
		app[QStringLiteral("runsHereKnown")] = o.value(QStringLiteral("runsHere")).isBool();
		app[QStringLiteral("runsHere")] = o.value(QStringLiteral("runsHere")).toBool(false);
		// Only what the package record says. There is no catalog, so no update information.
		app[QStringLiteral("source")] = o.value(QStringLiteral("source")).toString();
		app[QStringLiteral("lastUpdateTime")] = o.value(QStringLiteral("lastUpdateTime")).toString();
		result.append(app);
	}
	std::sort(result.begin(), result.end(), [](const QVariant &a, const QVariant &b) {
		// Case-insensitive, also where no locale is set.
		return QString::localeAwareCompare(a.toMap().value(QStringLiteral("label")).toString().toCaseFolded(),
		                                   b.toMap().value(QStringLiteral("label")).toString().toCaseFolded()) < 0;
	});
	return result;
}

void Backend::callService(const QString &method, const QVariantList &args, int timeoutMs,
                          std::function<void(const QDBusMessage &)> done)
{
	auto message = QDBusMessage::createMethodCall(androidService, androidPath, androidService, method);
	message.setArguments(args);
	auto *watcher = new QDBusPendingCallWatcher(QDBusConnection::sessionBus().asyncCall(message, timeoutMs), this);
	connect(watcher, &QDBusPendingCallWatcher::finished, this, [watcher, done = std::move(done)]() {
		const QDBusMessage reply = watcher->reply();
		watcher->deleteLater();
		done(reply);
	});
}

void Backend::finishInventory(quint64 generation, QVariantList apps, const QString &error, bool packages, bool personal)
{
	if (generation != m_generation)
		return;
	m_apps = error.isEmpty() ? std::move(apps) : QVariantList{};
	m_listError = error;
	m_packageActions = packages && error.isEmpty();
	m_personalActions = personal && error.isEmpty();
	m_loading = false;
	emit appsChanged();
	emit loadingChanged();
}

void Backend::refresh()
{
	const quint64 generation = ++m_generation;
	const QString selected = m_selectedProfile;
	m_apps.clear();
	m_listError.clear();
	// Nothing checked before a refresh may be accepted after it.
	m_inspections.clear();
	m_packageActions = false;
	m_personalActions = false;
	m_loading = true;
	emit appsChanged();
	emit loadingChanged();
	callInventory(this, QStringLiteral("ListProfiles"), {}, [this, generation, selected](const QDBusPendingReply<QString> &reply) {
		if (generation != m_generation)
			return;
		QString error;
		m_profiles = reply.isError() ? QVariantList() : parseProfiles(reply.value(), &error);
		emit profilesChanged();
		if (generation != m_generation)
			return;
		if (reply.isError() || !error.isEmpty()) {
			finishInventory(generation, {}, reply.isError() ? inventoryError(reply.error()) : error, false, false);
			return;
		}
		QVariantMap profile;
		for (const QVariant &item : m_profiles) {
			const auto row = item.toMap();
			if (row.value(QStringLiteral("id")).toString() == selected) {
				profile = row;
				break;
			}
		}
		if (profile.isEmpty()) {
			finishInventory(generation, {}, tr("This profile is no longer available."), false, false);
			return;
		}
		const QString state = profile.value(QStringLiteral("state")).toString();
		if (state == QStringLiteral("locked")) {
			finishInventory(generation, {}, tr("This profile is locked."), false, false);
			return;
		}
		// Packages may be changed only in an unlocked, active profile (paused ones are listed only).
		const bool active = state == QStringLiteral("active");
		const bool personal = active && selected == QStringLiteral("personal");
		callInventory(this, QStringLiteral("ListPackages"), {selected},
		              [this, generation, active, personal](const QDBusPendingReply<QString> &packages) {
			if (generation != m_generation)
				return;
			QString error;
			auto apps = packages.isError() ? QVariantList() : parseList(packages.value().toUtf8(), &error, true);
			finishInventory(generation, apps, packages.isError() ? inventoryError(packages.error()) : error, active, personal);
		});
	});
}

void Backend::selectProfile(const QString &profile)
{
	for (const QVariant &item : m_profiles) {
		if (item.toMap().value(QStringLiteral("id")).toString() != profile)
			continue;
		if (m_selectedProfile == profile)
			return;
		m_selectedProfile = profile;
		m_inspections.clear();
		refresh();
		emit profilesChanged();
		return;
	}
}

bool Backend::hasApp(const QString &package) const
{
	for (const QVariant &item : m_apps)
		if (item.toMap().value(QStringLiteral("packageName")).toString() == package)
			return true;
	return false;
}

void Backend::inspect(const QString &path)
{
	m_inspections.remove(path);
	if (!m_packageActions) {
		emit inspectFailed(path, tr("Apps can't be changed in this profile right now."));
		return;
	}
	struct stat st {};
	const int fd = openRegular(path, &st);
	if (fd < 0) {
		emit inspectFailed(path, tr("Could not read this file: %1").arg(tr("it can't be opened")));
		return;
	}
	// The inspection is valid for this profile, this file and these bytes only.
	Inspection pin;
	pin.profile = m_selectedProfile;
	pin.device = qint64(st.st_dev);
	pin.inode = qint64(st.st_ino);
	pin.size = qint64(st.st_size);
	pin.mtimeSec = qint64(st.st_mtim.tv_sec);
	pin.mtimeNsec = qint64(st.st_mtim.tv_nsec);
	const quint64 generation = m_generation;
	const QDBusUnixFileDescriptor descriptor(fd); // the bus library keeps its own copy
	::close(fd);
	callService(QStringLiteral("Inspect"), {pin.profile, QVariant::fromValue(descriptor)}, 120000,
	            [this, path, pin, generation](const QDBusMessage &reply) mutable {
		if (generation != m_generation || m_selectedProfile != pin.profile || !m_packageActions) {
			emit inspectFailed(path, tr("The apps changed while this file was being checked. Choose it again."));
			return;
		}
		if (reply.type() == QDBusMessage::ErrorMessage) {
			const QString common = commonError(reply.errorName());
			if (!common.isEmpty())
				emit inspectFailed(path, common);
			else if (reply.errorName().endsWith(QStringLiteral(".Invalid")))
				emit inspectFailed(path, isBundlePath(path)
				                             ? tr("This file is not an Android app. If it is an app bundle, it may be encrypted, which isn't supported.")
				                             : tr("This file is not an Android app."));
			else
				emit inspectFailed(path, tr("Could not read this file: %1")
				                             .arg(reply.errorMessage().isEmpty() ? tr("unknown error") : reply.errorMessage()));
			return;
		}
		const QJsonDocument doc = QJsonDocument::fromJson(reply.arguments().value(0).toString().toUtf8());
		const QVariantMap info = doc.object().toVariantMap();
		const QString package = info.value(QStringLiteral("packageName")).toString();
		const QString sha = info.value(QStringLiteral("apkSha256")).toString();
		if (!doc.isObject() || !validPackage(package) || !validSha256(sha)
		    || info.value(QStringLiteral("profile")).toString() != pin.profile) {
			emit inspectFailed(path, tr("The Android service returned an invalid answer for this file."));
			return;
		}
		pin.package = package;
		pin.sha256 = sha;
		pin.verdict = info.value(QStringLiteral("verdict")).toString();
		m_inspections.insert(path, pin);
		emit inspected(path, info);
	});
}

void Backend::install(const QString &path)
{
	const auto fail = [this, &path](const QString &message) { emit installFinished(path, false, message); };
	if (!m_packageActions)
		return fail(tr("Apps can't be changed in this profile right now."));
	if (m_install.active)
		return fail(tr("Another install is still running."));
	// Only a file that was inspected here, for this profile, with a verdict that allows it
	// (tracker #1011, decision 5): never over a different signer, never an older version.
	// An inspection is used once; selecting a profile or refreshing discards it.
	const auto found = m_inspections.constFind(path);
	if (found == m_inspections.constEnd())
		return fail(tr("This file was not checked for this profile. Choose it again."));
	const Inspection pin = found.value();
	m_inspections.remove(path);
	static const QStringList allowed = {QStringLiteral("install"), QStringLiteral("update"), QStringLiteral("reinstall")};
	if (!allowed.contains(pin.verdict))
		return fail(tr("This file can't be installed."));
	if (pin.profile != m_selectedProfile)
		return fail(tr("The selected profile changed. Choose the file again."));
	// The file must still be the one that was checked; the service then compares the bytes.
	struct stat st {};
	const int fd = openRegular(path, &st);
	if (fd < 0 || qint64(st.st_dev) != pin.device || qint64(st.st_ino) != pin.inode || qint64(st.st_size) != pin.size
	    || qint64(st.st_mtim.tv_sec) != pin.mtimeSec || qint64(st.st_mtim.tv_nsec) != pin.mtimeNsec) {
		if (fd >= 0)
			::close(fd);
		return fail(tr("The file changed after it was checked. Choose it again."));
	}
	const QDBusUnixFileDescriptor descriptor(fd);
	::close(fd);

	m_install.active = true;
	m_install.path = path;
	m_install.profile = pin.profile;
	m_install.package = pin.package;
	m_install.operation.clear();
	m_earlyReceipts.clear();
	QVariantMap options;
	options.insert(QStringLiteral("source"), QStringLiteral("file"));
	options.insert(QStringLiteral("confirmed"), true);
	options.insert(QStringLiteral("expectedSha256"), pin.sha256);
	callService(QStringLiteral("Install"), {pin.profile, QVariant::fromValue(descriptor), options}, 60000,
	            [this](const QDBusMessage &reply) {
		if (!m_install.active)
			return;
		if (reply.type() == QDBusMessage::ErrorMessage) {
			finishInstall(false, installFailure(reply.errorName(), reply.errorMessage()));
			return;
		}
		const QString operation = reply.arguments().value(0).toString();
		if (operation.isEmpty()) {
			finishInstall(false, tr("The Android service did not start the install."));
			return;
		}
		m_install.operation = operation;
		// A quick operation can end before its id reached us.
		const auto early = m_earlyReceipts.constFind(operation);
		if (early != m_earlyReceipts.constEnd()) {
			const Receipt receipt = early.value();
			completeInstall(receipt.state, receipt.details);
			return;
		}
		m_earlyReceipts.clear();
		m_installWatchdog.start();
	});
}

void Backend::operationProgress(const QString &operation, const QString &state, double, const QVariantMap &details)
{
	if (!m_install.active)
		return;
	if (state != QStringLiteral("done") && state != QStringLiteral("failed") && state != QStringLiteral("cancelled"))
		return;
	if (m_install.operation.isEmpty()) {
		// The reply that names our operation has not arrived; keep every ending seen meanwhile.
		if (m_earlyReceipts.size() < 64)
			m_earlyReceipts.insert(operation, Receipt{state, details});
		return;
	}
	if (operation == m_install.operation)
		completeInstall(state, details);
}

void Backend::completeInstall(const QString &state, const QVariantMap &details)
{
	if (state == QStringLiteral("done")) {
		// Success is the service's own receipt, and for exactly the app that was checked.
		if (details.value(QStringLiteral("package")).toString() == m_install.package)
			finishInstall(true, QString());
		else
			finishInstall(false, tr("The Android service did not confirm that the app was installed."));
	} else if (state == QStringLiteral("cancelled")) {
		finishInstall(false, tr("Installing was cancelled."));
	} else {
		finishInstall(false, installFailure(details.value(QStringLiteral("error")).toString(),
		                                    details.value(QStringLiteral("message")).toString()));
	}
}

void Backend::finishInstall(bool ok, const QString &message)
{
	const QString path = m_install.path;
	m_install = PendingInstall();
	m_earlyReceipts.clear();
	m_installWatchdog.stop();
	emit installFinished(path, ok, message);
	refresh();
}

void Backend::uninstall(const QString &package, bool deleteData)
{
	if (!m_packageActions) {
		emit uninstallFinished(package, false, tr("Apps can't be changed in this profile right now."));
		return;
	}
	if (!validPackage(package) || !hasApp(package)) {
		emit uninstallFinished(package, false, tr("Not an installed app."));
		return;
	}
	const QString profile = m_selectedProfile;
	callService(QStringLiteral("Uninstall"), {profile, package, !deleteData}, 60000,
	            [this, profile, package](const QDBusMessage &reply) {
		const bool ok = reply.type() != QDBusMessage::ErrorMessage;
		if (profile == m_selectedProfile) {
			const QString common = ok ? QString() : commonError(reply.errorName());
			emit uninstallFinished(package, ok,
			                       ok ? QString()
			                          : !common.isEmpty() ? common
			                                              : tr("Removing failed: %1").arg(reply.errorMessage().isEmpty()
			                                                                                  ? tr("unknown error") : reply.errorMessage()));
		}
		refresh();
	});
}

bool Backend::requestAction(const QString &method, const QString &action, const QString &package,
                            const QVariantList &args, int timeoutMs)
{
	const QString profile = m_selectedProfile;
	callService(method, args, timeoutMs, [this, profile, action, package](const QDBusMessage &reply) {
		if (profile != m_selectedProfile)
			return; // answered for a profile that is no longer the one on screen
		const bool ok = reply.type() != QDBusMessage::ErrorMessage;
		QString message;
		if (!ok) {
			message = commonError(reply.errorName());
			if (message.isEmpty())
				message = action == QStringLiteral("launch") ? tr("Could not start the app.")
				          : action == QStringLiteral("clear-cache") ? tr("Could not clear the cache.")
				                                                    : tr("Could not delete the data.");
		}
		emit actionFinished(package, action, ok, message);
	});
	return true;
}

bool Backend::launch(const QString &package)
{
	if (!m_packageActions || !validPackage(package))
		return false;
	return requestAction(QStringLiteral("Launch"), QStringLiteral("launch"), package,
	                     {m_selectedProfile, package, QString()}, actionTimeoutMs);
}

bool Backend::clearCache(const QString &package, bool confirmed)
{
	if (!confirmed || !m_packageActions || !validPackage(package) || !hasApp(package))
		return false;
	return requestAction(QStringLiteral("ClearCache"), QStringLiteral("clear-cache"), package,
	                     {m_selectedProfile, package}, actionTimeoutMs);
}

bool Backend::clearData(const QString &package, bool confirmed)
{
	if (!confirmed || !m_packageActions || !validPackage(package) || !hasApp(package))
		return false;
	// The service stops the app and waits for it before it deletes anything.
	return requestAction(QStringLiteral("ClearData"), QStringLiteral("clear-data"), package,
	                     {m_selectedProfile, package}, actionTimeoutMs);
}

void Backend::loadStorage(const QString &package)
{
	if (!m_packageActions || !validPackage(package)) {
		emit storageLoaded(package, {});
		return;
	}
	const QString profile = m_selectedProfile;
	callService(QStringLiteral("GetStorage"), {profile, package}, actionTimeoutMs,
	            [this, profile, package](const QDBusMessage &reply) {
		if (profile != m_selectedProfile)
			return;
		QVariantMap sizes;
		if (reply.type() != QDBusMessage::ErrorMessage) {
			const QJsonObject o = QJsonDocument::fromJson(reply.arguments().value(0).toString().toUtf8()).object();
			for (const char *key : {"app", "data", "cache"}) {
				const QJsonValue value = o.value(QLatin1String(key));
				if (!value.isDouble() || value.toDouble() < 0) {
					sizes.clear();
					break;
				}
				sizes.insert(QLatin1String(key), qint64(value.toDouble()));
			}
		}
		emit storageLoaded(package, sizes);
	});
}

QString Backend::iconFor(const QString &package) const
{
	if (!personalActions() || !validPackage(package))
		return {};
	for (const char *ext : {"png", "webp", "jpg", "svg"}) {
		const QString path = registryDir() + QLatin1Char('/') + package + QStringLiteral(".icon.") + QLatin1String(ext);
		QFileInfo info(path);
		if (info.isFile() && !info.isSymLink())
			return QUrl::fromLocalFile(path).toString();
	}
	return {};
}

bool Backend::registryUsable() const
{
	const QFileInfo base(dataBase()), registry(registryDir());
	return base.isDir() && !base.isSymLink() && (!registry.exists() || (registry.isDir() && !registry.isSymLink()));
}

QVariantList Backend::permissionGroups(const QString &package, const QStringList &requested) const
{
	if (!personalActions())
		return {};
	QJsonObject grants;
	const QString path = registryDir() + QLatin1Char('/') + package + QStringLiteral(".grants.json");
	QFile file(path);
	if (validPackage(package) && registryUsable() && !QFileInfo(path).isSymLink() && file.open(QIODevice::ReadOnly))
		grants = QJsonDocument::fromJson(file.readAll()).object().value(QStringLiteral("grants")).toObject();

	QVariantList result;
	for (const Group &group : groups()) {
		QStringList asked;
		for (const QString &permission : group.permissions)
			if (requested.contains(permission))
				asked << permission;
		if (asked.isEmpty())
			continue;
		// The group's answer is the one ATL would act on: any grant allows, a remembered
		// "Don't allow" (2 or more denials) blocks, anything else asks.
		QString state = QStringLiteral("ask");
		for (const QString &permission : asked) {
			const QJsonObject entry = grants.value(permission).toObject();
			if (entry.value(QStringLiteral("state")).toString() == QLatin1String("granted")) {
				state = QStringLiteral("allow");
				break;
			}
			if (entry.value(QStringLiteral("state")).toString() == QLatin1String("denied") &&
			    entry.value(QStringLiteral("denials")).toDouble() >= 2)
				state = QStringLiteral("deny");
		}
		result.append(QVariantMap{{QStringLiteral("id"), QString::fromLatin1(group.id)},
		                          {QStringLiteral("label"), tr(group.label)},
		                          {QStringLiteral("state"), state}});
	}
	return result;
}

bool Backend::setPermission(const QString &package, const QString &groupId, const QString &state)
{
	const Group *group = nullptr;
	for (const Group &g : groups())
		if (groupId == QLatin1String(g.id))
			group = &g;
	if (!personalActions() || !group || !validPackage(package) || !registryUsable())
		return false;
	if (state != QLatin1String("allow") && state != QLatin1String("ask") && state != QLatin1String("deny"))
		return false;
	if (!QDir().mkpath(registryDir()))
		return false;

	const QString path = registryDir() + QLatin1Char('/') + package + QStringLiteral(".grants.json");
	if (QFileInfo(path).isSymLink())
		return false;
	QJsonObject root;
	QFile in(path);
	if (in.open(QIODevice::ReadOnly))
		root = QJsonDocument::fromJson(in.readAll()).object(); // unreadable files count as empty
	in.close();
	QJsonObject grants = root.value(QStringLiteral("grants")).toObject();
	for (const QString &permission : group->permissions) {
		QJsonObject entry = grants.value(permission).toObject(); // keeps unknown keys
		if (state == QLatin1String("ask")) {
			grants.remove(permission);
			continue;
		}
		entry[QStringLiteral("state")] = state == QLatin1String("allow") ? QStringLiteral("granted") : QStringLiteral("denied");
		if (state == QLatin1String("allow"))
			entry.remove(QStringLiteral("denials"));
		else
			entry[QStringLiteral("denials")] = std::max(2.0, entry.value(QStringLiteral("denials")).toDouble());
		grants[permission] = entry;
	}
	root[QStringLiteral("version")] = 1;
	root[QStringLiteral("grants")] = grants;

	QSaveFile out(path); // a temporary file in _registry_, then rename
	return out.open(QIODevice::WriteOnly) && out.write(QJsonDocument(root).toJson()) >= 0 && out.commit();
}

int Backend::webviewState(const QString &package) const
{
	if (!personalActions())
		return 0;
	if (builtinWebview.contains(package))
		return 2;
	QFile file(allowlistPath());
	if (!file.open(QIODevice::ReadOnly))
		return 0;
	for (const QByteArray &raw : file.readAll().split('\n')) {
		const QString line = QString::fromUtf8(raw).trimmed();
		if (!line.startsWith(QLatin1Char('#')) && line == package)
			return 1;
	}
	return 0;
}

bool Backend::setWebview(const QString &package, bool allowed)
{
	if (!personalActions() || !validPackage(package) || builtinWebview.contains(package))
		return false;
	const QString path = allowlistPath();
	if (QFileInfo(path).isSymLink() || !QDir().mkpath(QFileInfo(path).absolutePath()))
		return false;
	QStringList lines;
	QFile in(path);
	if (in.open(QIODevice::ReadOnly)) {
		for (const QByteArray &raw : in.readAll().split('\n'))
			lines << QString::fromUtf8(raw);
		if (!lines.isEmpty() && lines.last().isEmpty())
			lines.removeLast();
	}
	in.close();
	QStringList kept;
	for (const QString &line : lines)
		if (line.trimmed() != package)
			kept << line; // comments and other apps stay as they are
	if (allowed)
		kept << package;
	QSaveFile out(path);
	const QByteArray text = kept.isEmpty() ? QByteArray() : (kept.join(QLatin1Char('\n')) + QLatin1Char('\n')).toUtf8();
	return out.open(QIODevice::WriteOnly) && out.write(text) >= 0 && out.commit();
}

QString Backend::formatSize(qint64 bytes) const
{
	return QLocale().formattedDataSize(bytes);
}

QString Backend::urlToPath(const QUrl &url) const
{
	return url.isLocalFile() ? url.toLocalFile() : url.toString();
}

QString Backend::sourceText(const QString &source) const
{
	if (source == QStringLiteral("file"))
		return tr("Installed from a file");
	if (source == QStringLiteral("link"))
		return tr("Installed from a link");
	if (source.startsWith(QStringLiteral("catalog:")))
		return tr("Installed from the catalog %1").arg(source.mid(8));
	if (source.startsWith(QStringLiteral("app:")))
		return tr("Installed by %1").arg(source.mid(4));
	return {};
}

QString Backend::profileName(const QString &profile) const
{
	for (const QVariant &item : m_profiles)
		if (item.toMap().value(QStringLiteral("id")).toString() == profile)
			return item.toMap().value(QStringLiteral("name")).toString();
	return profile;
}
