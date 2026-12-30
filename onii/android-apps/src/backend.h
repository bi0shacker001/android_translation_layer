// SPDX-License-Identifier: GPL-3.0-only
#pragma once

#include <QHash>
#include <QObject>
#include <QString>
#include <QStringList>
#include <QTimer>
#include <QVariantList>
#include <QVariantMap>
#include <QUrl>

#include <functional>

class QDBusMessage;

/*
 * Lists and manages the Android apps of the selected profile through Android1
 * (doc/RuntimeService.md). Two separate permissions are exposed to the UI:
 *
 *  - packageActions: the selected profile is unlocked and active, so the service may be
 *    asked to inspect/install/update from a file, launch, uninstall, clear cache/data and
 *    report storage for exactly that profile. Nothing is read from the profile's files.
 *  - personalActions: the selected profile is the active Personal profile, whose
 *    permission grants, web-content allow-list and icons this window still reads and
 *    writes directly. They are never offered for any other profile.
 */
class Backend : public QObject
{
	Q_OBJECT
	Q_PROPERTY(QVariantList apps READ apps NOTIFY appsChanged)
	Q_PROPERTY(bool loading READ loading NOTIFY loadingChanged)
	Q_PROPERTY(QString listError READ listError NOTIFY appsChanged)
	Q_PROPERTY(QVariantList profiles READ profiles NOTIFY profilesChanged)
	Q_PROPERTY(QString selectedProfile READ selectedProfile NOTIFY profilesChanged)
	Q_PROPERTY(bool packageActions READ packageActions NOTIFY appsChanged)
	Q_PROPERTY(bool personalActions READ personalActions NOTIFY appsChanged)

public:
	explicit Backend(QObject *parent = nullptr);

	QVariantList apps() const { return m_apps; }
	bool loading() const { return m_loading; }
	QString listError() const { return m_listError; }
	QVariantList profiles() const { return m_profiles; }
	QString selectedProfile() const { return m_selectedProfile; }
	bool packageActions() const { return m_packageActions; }
	bool personalActions() const { return m_personalActions; }

	// Personal-only paths, from the same environment variables ATL reads.
	QString dataBase() const;
	QString registryDir() const;
	Q_INVOKABLE QString installedApk(const QString &package) const;
	QString allowlistPath() const;

	// Parsing, public for tests.
	static QVariantList parseList(const QByteArray &json, QString *error, bool strict = false);
	static bool validPackage(const QString &package);

	Q_INVOKABLE void refresh();
	Q_INVOKABLE void selectProfile(const QString &profile);

	// File install and update, through the service. inspect() pins the selected profile and
	// the file (its identity and the bytes the service read); install() sends only that file
	// to that profile, and reports success only on the service's own "done" receipt.
	Q_INVOKABLE void inspect(const QString &path);
	Q_INVOKABLE void install(const QString &path);
	Q_INVOKABLE void uninstall(const QString &package, bool deleteData);
	Q_INVOKABLE bool launch(const QString &package);

	// Sizes come from the service; the answer arrives as storageLoaded().
	Q_INVOKABLE void loadStorage(const QString &package);
	// Both need the explicit confirmation the caller's dialog collected.
	Q_INVOKABLE bool clearCache(const QString &package, bool confirmed);
	Q_INVOKABLE bool clearData(const QString &package, bool confirmed);

	// Personal profile only: icons, permission groups the app asked for, each {id, label,
	// state}; state is "allow", "ask" or "deny". Groups match ATL's runtime prompt.
	Q_INVOKABLE QString iconFor(const QString &package) const;
	Q_INVOKABLE QVariantList permissionGroups(const QString &package, const QStringList &requested) const;
	Q_INVOKABLE bool setPermission(const QString &package, const QString &group, const QString &state);

	// 0: off, 1: on (this person's list), 2: on (ATL's built-in list, cannot be turned off here).
	Q_INVOKABLE int webviewState(const QString &package) const;
	Q_INVOKABLE bool setWebview(const QString &package, bool allowed);

	Q_INVOKABLE QString formatSize(qint64 bytes) const;
	Q_INVOKABLE QString urlToPath(const QUrl &url) const;
	// What the package record says it came from, in a sentence; empty when it says nothing.
	Q_INVOKABLE QString sourceText(const QString &source) const;
	Q_INVOKABLE QString profileName(const QString &profile) const;

signals:
	void appsChanged();
	void profilesChanged();
	void loadingChanged();
	void inspected(const QString &path, const QVariantMap &info);
	void inspectFailed(const QString &path, const QString &message);
	void installFinished(const QString &path, bool ok, const QString &message);
	void uninstallFinished(const QString &package, bool ok, const QString &message);
	// action: "launch", "clear-cache" or "clear-data".
	void actionFinished(const QString &package, const QString &action, bool ok, const QString &message);
	// An empty map when the service could not tell.
	void storageLoaded(const QString &package, const QVariantMap &storage);

private slots:
	void profilesUpdated();
	void packagesUpdated(const QString &profile);
	void operationProgress(const QString &operation, const QString &state, double fraction, const QVariantMap &details);

private:
	struct Inspection {
		QString profile;
		QString verdict;
		QString package;
		QString sha256;
		qint64 device = 0;
		qint64 inode = 0;
		qint64 size = 0;
		qint64 mtimeSec = 0;
		qint64 mtimeNsec = 0;
	};
	struct PendingInstall {
		bool active = false;
		QString path;
		QString profile;
		QString package;
		QString operation; // empty until the service's reply names it
	};
	struct Receipt {
		QString state;
		QVariantMap details;
	};

	void finishInventory(quint64 generation, QVariantList apps, const QString &error, bool packages, bool personal);
	bool hasApp(const QString &package) const;
	void completeInstall(const QString &state, const QVariantMap &details);
	void finishInstall(bool ok, const QString &message);
	void callService(const QString &method, const QVariantList &args, int timeoutMs,
	                 std::function<void(const QDBusMessage &)> done);
	// One request for the selected profile; the outcome arrives as actionFinished().
	bool requestAction(const QString &method, const QString &action, const QString &package,
	                   const QVariantList &args, int timeoutMs);
	bool registryUsable() const;

	QVariantList m_apps;
	QVariantList m_profiles;
	QString m_selectedProfile = QStringLiteral("personal");
	quint64 m_generation = 0;
	bool m_packageActions = false;
	bool m_personalActions = false;
	bool m_loading = false;
	QString m_listError;
	QHash<QString, Inspection> m_inspections; // path -> what its last inspection pinned
	PendingInstall m_install;
	QHash<QString, Receipt> m_earlyReceipts; // terminal receipts seen before the reply named their operation
	QTimer m_installWatchdog;
};
