// SPDX-License-Identifier: GPL-3.0-only
#pragma once

#include <QHash>
#include <QObject>
#include <QProcess>
#include <QString>
#include <QStringList>
#include <QVariantList>
#include <QVariantMap>
#include <QUrl>

#include <functional>

/*
 * Lists installed apps by profile through Android1. The existing personal-profile
 * actions use ATL's command line and per-app settings files; they never act on another
 * profile's inventory. See doc/RuntimeService.md and doc/PackageState.md.
 */
class Backend : public QObject
{
	Q_OBJECT
	Q_PROPERTY(QVariantList apps READ apps NOTIFY appsChanged)
	Q_PROPERTY(bool loading READ loading NOTIFY loadingChanged)
	Q_PROPERTY(QString listError READ listError NOTIFY appsChanged)
	Q_PROPERTY(QVariantList profiles READ profiles NOTIFY profilesChanged)
	Q_PROPERTY(QString selectedProfile READ selectedProfile NOTIFY profilesChanged)
	Q_PROPERTY(bool personalActions READ personalActions NOTIFY appsChanged)

public:
	explicit Backend(QObject *parent = nullptr);

	QVariantList apps() const { return m_apps; }
	bool loading() const { return m_loading; }
	QString listError() const { return m_listError; }
	QVariantList profiles() const { return m_profiles; }
	QString selectedProfile() const { return m_selectedProfile; }
	bool personalActions() const { return m_personalActions; }

	// Paths, from the same environment variables ATL reads.
	QString dataBase() const;
	QString registryDir() const;
	Q_INVOKABLE QString installedApk(const QString &package) const;
	QString dataDir(const QString &package) const;
	QString cacheDir(const QString &package) const;
	QString allowlistPath() const;
	static QString atlProgram();

	// Parsing, public for tests.
	static QVariantList parseList(const QByteArray &json, QString *error, bool strict = false);
	static bool validPackage(const QString &package);

	Q_INVOKABLE void refresh();
	Q_INVOKABLE void selectProfile(const QString &profile);
	Q_INVOKABLE void inspect(const QString &path);
	Q_INVOKABLE void install(const QString &path);
	Q_INVOKABLE void uninstall(const QString &package, bool deleteData);
	Q_INVOKABLE bool launch(const QString &package);

	Q_INVOKABLE QString iconFor(const QString &package) const;
	Q_INVOKABLE QVariantMap storage(const QString &package) const;
	Q_INVOKABLE bool clearCache(const QString &package);
	Q_INVOKABLE bool clearData(const QString &package);

	// Permission groups the app asked for, each {id, label, state}; state is
	// "allow", "ask" or "deny". Groups match ATL's runtime prompt.
	Q_INVOKABLE QVariantList permissionGroups(const QString &package, const QStringList &requested) const;
	Q_INVOKABLE bool setPermission(const QString &package, const QString &group, const QString &state);

	// 0: off, 1: on (this person's list), 2: on (ATL's built-in list, cannot be turned off here).
	Q_INVOKABLE int webviewState(const QString &package) const;
	Q_INVOKABLE bool setWebview(const QString &package, bool allowed);

	Q_INVOKABLE QString formatSize(qint64 bytes) const;
	Q_INVOKABLE QString urlToPath(const QUrl &url) const;

signals:
	void appsChanged();
	void profilesChanged();
	void loadingChanged();
	void inspected(const QString &path, const QVariantMap &info);
	void inspectFailed(const QString &path, const QString &message);
	void installFinished(const QString &path, bool ok, const QString &message);
	void uninstallFinished(const QString &package, bool ok, const QString &message);

private slots:
	void profilesUpdated();
	void packagesUpdated(const QString &profile);

private:
	void run(const QStringList &args, std::function<void(int, const QByteArray &, const QByteArray &)> done);
	void finishInventory(quint64 generation, QVariantList apps, const QString &error, bool personal);
	static qint64 treeSize(const QString &path);
	static bool emptyTree(const QString &path, const QStringList &keep);
	bool registryUsable() const;

	QVariantList m_apps;
	QVariantList m_profiles;
	QString m_selectedProfile = QStringLiteral("personal");
	quint64 m_generation = 0;
	bool m_personalActions = false;
	bool m_loading = false;
	QString m_listError;
	QHash<QString, QString> m_verdicts; // path -> verdict of its last --inspect
};
