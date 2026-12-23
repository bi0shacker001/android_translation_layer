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
 * Everything the Android apps window knows about installed apps. It runs ATL's command
 * line for anything that reads an APK (--list, --inspect, --install, --uninstall) and
 * edits the files ATL reads for per-app settings. All of those are specified in ATL's
 * doc/PackageState.md; this class follows that file.
 */
class Backend : public QObject
{
	Q_OBJECT
	Q_PROPERTY(QVariantList apps READ apps NOTIFY appsChanged)
	Q_PROPERTY(bool loading READ loading NOTIFY loadingChanged)
	Q_PROPERTY(QString listError READ listError NOTIFY appsChanged)

public:
	explicit Backend(QObject *parent = nullptr);

	QVariantList apps() const { return m_apps; }
	bool loading() const { return m_loading; }
	QString listError() const { return m_listError; }

	// Paths, from the same environment variables ATL reads.
	QString dataBase() const;
	QString registryDir() const;
	Q_INVOKABLE QString installedApk(const QString &package) const;
	QString dataDir(const QString &package) const;
	QString cacheDir(const QString &package) const;
	QString allowlistPath() const;
	static QString atlProgram();

	// Parsing, public for tests.
	static QVariantList parseList(const QByteArray &json, QString *error);
	static bool validPackage(const QString &package);

	Q_INVOKABLE void refresh();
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
	void loadingChanged();
	void inspected(const QString &path, const QVariantMap &info);
	void inspectFailed(const QString &path, const QString &message);
	void installFinished(const QString &path, bool ok, const QString &message);
	void uninstallFinished(const QString &package, bool ok, const QString &message);

private:
	void run(const QStringList &args, std::function<void(int, const QByteArray &, const QByteArray &)> done);
	static qint64 treeSize(const QString &path);
	static bool emptyTree(const QString &path, const QStringList &keep);
	bool registryUsable() const;

	QVariantList m_apps;
	bool m_loading = false;
	QString m_listError;
	QHash<QString, QString> m_verdicts; // path -> verdict of its last --inspect
};
