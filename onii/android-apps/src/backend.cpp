// SPDX-License-Identifier: GPL-3.0-only
#include "backend.h"

#include <QDBusConnection>
#include <QDBusMessage>
#include <QDBusPendingCallWatcher>
#include <QDBusPendingReply>
#include <QDir>
#include <QDirIterator>
#include <QFile>
#include <QFileInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLocale>
#include <QRegularExpression>
#include <QProcessEnvironment>
#include <QSet>
#include <QSaveFile>
#include <QStandardPaths>

#include <algorithm>
#include <memory>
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

bool ownedRealDir(const QString &path)
{
	QFileInfo info(path);
	return info.exists() && !info.isSymLink() && info.isDir() && info.ownerId() == getuid();
}

// The Android1 service is the inventory authority. Do not run a CLI fallback.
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

QProcessEnvironment personalEnvironment(const QString &base)
{
	auto environment = QProcessEnvironment::systemEnvironment();
	environment.remove(QStringLiteral("ATL_DATA_ROOT"));
	environment.insert(QStringLiteral("ANDROID_APP_DATA_DIR"), base);
	environment.insert(QStringLiteral("ATL_PROFILE"), QStringLiteral("personal"));
	return environment;
}

QString lastLine(const QByteArray &text)
{
	const QStringList lines = QString::fromUtf8(text).split(QLatin1Char('\n'), Qt::SkipEmptyParts);
	return lines.isEmpty() ? QString() : lines.last().trimmed();
}

} // namespace

Backend::Backend(QObject *parent)
	: QObject(parent)
{
	auto bus = QDBusConnection::sessionBus();
	bus.connect(androidService, androidPath, androidService, QStringLiteral("ProfilesChanged"), this, SLOT(profilesUpdated()));
	bus.connect(androidService, androidPath, androidService, QStringLiteral("PackagesChanged"), this, SLOT(packagesUpdated(QString)));
}

void Backend::profilesUpdated() { refresh(); }
void Backend::packagesUpdated(const QString &profile)
{
	if (profile == m_selectedProfile)
		refresh();
}

QString Backend::atlProgram()
{
	const QString program = qEnvironmentVariable("ATL_PROGRAM");
	return program.isEmpty() ? QStringLiteral("android-translation-layer") : program;
}

QString Backend::dataBase() const
{
	// Mirrors ATLPaths.java and main.c.
	const QString configured = qEnvironmentVariable("ANDROID_APP_DATA_DIR");
	if (!configured.isEmpty())
		return QDir::cleanPath(QDir(configured).absolutePath());
	return QStandardPaths::writableLocation(QStandardPaths::GenericDataLocation) + QStringLiteral("/android_translation_layer");
}

QString Backend::registryDir() const { return dataBase() + QStringLiteral("/_registry_"); }

QString Backend::installedApk(const QString &package) const
{
	return personalActions() && validPackage(package)
	       ? dataBase() + QStringLiteral("/_installed_apks_/") + package + QStringLiteral(".apk") : QString();
}

QString Backend::dataDir(const QString &package) const { return dataBase() + QLatin1Char('/') + package + QLatin1Char('_'); }

QString Backend::cacheDir(const QString &package) const { return QStringLiteral("/tmp/atl_cache/") + package; }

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
		result.append(app);
	}
	std::sort(result.begin(), result.end(), [](const QVariant &a, const QVariant &b) {
		// Case-insensitive, also where no locale is set.
		return QString::localeAwareCompare(a.toMap().value(QStringLiteral("label")).toString().toCaseFolded(),
		                                   b.toMap().value(QStringLiteral("label")).toString().toCaseFolded()) < 0;
	});
	return result;
}

void Backend::run(const QStringList &args, std::function<void(int, const QByteArray &, const QByteArray &)> done)
{
	auto *process = new QProcess(this);
	auto finished = std::make_shared<bool>(false);
	connect(process, &QProcess::finished, this, [process, done, finished](int code, QProcess::ExitStatus status) {
		if (*finished)
			return;
		*finished = true;
		done(status == QProcess::NormalExit ? code : -1, process->readAllStandardOutput(), process->readAllStandardError());
		process->deleteLater();
	});
	connect(process, &QProcess::errorOccurred, this, [process, done, finished](QProcess::ProcessError error) {
		if (error != QProcess::FailedToStart || *finished)
			return;
		*finished = true;
		done(-1, QByteArray(), QByteArrayLiteral("Android Translation Layer is not installed."));
		process->deleteLater();
	});
	process->setProcessEnvironment(personalEnvironment(dataBase()));
	process->start(atlProgram(), args);
}

void Backend::finishInventory(quint64 generation, QVariantList apps, const QString &error, bool personal)
{
	if (generation != m_generation)
		return;
	m_apps = error.isEmpty() ? std::move(apps) : QVariantList{};
	m_listError = error;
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
	m_verdicts.clear();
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
			finishInventory(generation, {}, reply.isError() ? inventoryError(reply.error()) : error, false);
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
			finishInventory(generation, {}, tr("This profile is no longer available."), false);
			return;
		}
		const QString state = profile.value(QStringLiteral("state")).toString();
		if (state == QStringLiteral("locked")) {
			finishInventory(generation, {}, tr("This profile is locked."), false);
			return;
		}
		const bool personal = selected == QStringLiteral("personal") && state == QStringLiteral("active");
		callInventory(this, QStringLiteral("ListPackages"), {selected},
		              [this, generation, personal](const QDBusPendingReply<QString> &packages) {
			if (generation != m_generation)
				return;
			QString error;
			auto apps = packages.isError() ? QVariantList() : parseList(packages.value().toUtf8(), &error, true);
			finishInventory(generation, apps, packages.isError() ? inventoryError(packages.error()) : error, personal);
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
		refresh();
		emit profilesChanged();
		return;
	}
}

void Backend::inspect(const QString &path)
{
	if (!personalActions()) {
		emit inspectFailed(path, tr("App management is available only in the Personal profile."));
		return;
	}
	const quint64 generation = m_generation;
	run({QStringLiteral("--inspect"), path}, [this, path, generation](int code, const QByteArray &out, const QByteArray &err) {
		if (generation != m_generation || !personalActions())
			return;
		const QJsonDocument doc = QJsonDocument::fromJson(out);
		if (code != 0 || !doc.isObject()) {
			const QString detail = lastLine(err);
			m_verdicts.remove(path);
			emit inspectFailed(path, detail.contains(QStringLiteral("Not an Android app"))
			                             ? tr("This file is not an Android app.")
			                             : tr("Could not read this file: %1").arg(detail.isEmpty() ? tr("unknown error") : detail));
			return;
		}
		const QVariantMap info = doc.object().toVariantMap();
		m_verdicts.insert(path, info.value(QStringLiteral("verdict")).toString());
		emit inspected(path, info);
	});
}

void Backend::install(const QString &path)
{
	if (!personalActions()) {
		emit installFinished(path, false, tr("App management is available only in the Personal profile."));
		return;
	}
	// Only a file that was inspected here, with a verdict that allows it (tracker #1011,
	// decision 5): never over a different signer, never an older version.
	const QString verdict = m_verdicts.value(path);
	static const QStringList allowed = {QStringLiteral("install"), QStringLiteral("update"), QStringLiteral("reinstall")};
	if (!allowed.contains(verdict)) {
		emit installFinished(path, false, tr("This file can't be installed."));
		return;
	}
	m_verdicts.remove(path);
	run({QStringLiteral("--install"), QStringLiteral("--no-portal"), path},
	    [this, path](int code, const QByteArray &, const QByteArray &err) {
		    emit installFinished(path, code == 0, code == 0 ? QString() : tr("Installing failed: %1").arg(lastLine(err)));
		    refresh();
	    });
}

void Backend::uninstall(const QString &package, bool deleteData)
{
	if (!personalActions()) {
		emit uninstallFinished(package, false, tr("App management is available only in the Personal profile."));
		return;
	}
	if (!validPackage(package)) {
		emit uninstallFinished(package, false, tr("Not an installed app."));
		return;
	}
	QStringList args = {QStringLiteral("--uninstall"), package};
	if (!deleteData)
		args << QStringLiteral("--keep-data");
	run(args, [this, package](int code, const QByteArray &, const QByteArray &err) {
		emit uninstallFinished(package, code == 0, code == 0 ? QString() : tr("Removing failed: %1").arg(lastLine(err)));
		refresh();
	});
}

bool Backend::launch(const QString &package)
{
	if (!personalActions() || !validPackage(package) || !QFileInfo::exists(installedApk(package)))
		return false;
	QProcess process;
	process.setProgram(atlProgram());
	process.setArguments({QStringLiteral("--gapplication-app-id"), package, installedApk(package)});
	process.setProcessEnvironment(personalEnvironment(dataBase()));
	return process.startDetached();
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

qint64 Backend::treeSize(const QString &path)
{
	QFileInfo root(path);
	if (!root.exists() || root.isSymLink())
		return 0;
	qint64 total = 0;
	QDirIterator it(path, QDir::Files | QDir::Hidden | QDir::System | QDir::NoDotAndDotDot, QDirIterator::Subdirectories);
	while (it.hasNext()) {
		it.next();
		if (!it.fileInfo().isSymLink())
			total += it.fileInfo().size();
	}
	return total;
}

QVariantMap Backend::storage(const QString &package) const
{
	if (!personalActions() || !validPackage(package))
		return {};
	return {
		{QStringLiteral("app"), QFileInfo(installedApk(package)).size() + treeSize(dataDir(package) + QStringLiteral("/lib"))},
		{QStringLiteral("data"), treeSize(dataDir(package)) - treeSize(dataDir(package) + QStringLiteral("/lib"))},
		{QStringLiteral("cache"), treeSize(cacheDir(package))},
	};
}

bool Backend::emptyTree(const QString &path, const QStringList &keep)
{
	if (!QFileInfo::exists(path))
		return true;
	if (!ownedRealDir(path))
		return false;
	bool ok = true;
	const QFileInfoList entries = QDir(path).entryInfoList(QDir::AllEntries | QDir::Hidden | QDir::System | QDir::NoDotAndDotDot);
	for (const QFileInfo &entry : entries) {
		if (keep.contains(entry.fileName()))
			continue;
		// Never follow a link: remove the link itself.
		if (entry.isSymLink() || !entry.isDir())
			ok = QFile::remove(entry.absoluteFilePath()) && ok;
		else
			ok = QDir(entry.absoluteFilePath()).removeRecursively() && ok;
	}
	return ok;
}

bool Backend::clearCache(const QString &package)
{
	// /tmp is shared, so both levels must be real directories that belong to this user.
	if (!personalActions() || !validPackage(package) || (QFileInfo::exists(QStringLiteral("/tmp/atl_cache")) && !ownedRealDir(QStringLiteral("/tmp/atl_cache"))))
		return false;
	return emptyTree(cacheDir(package), {});
}

bool Backend::clearData(const QString &package)
{
	// Everything but the native libraries extracted from the APK (doc/PackageState.md).
	return personalActions() && validPackage(package) && (!QFileInfo::exists(dataBase()) || ownedRealDir(dataBase())) &&
	       emptyTree(dataDir(package), {QStringLiteral("lib")});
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
