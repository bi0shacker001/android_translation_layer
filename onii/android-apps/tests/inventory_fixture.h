// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <QDBusConnection>
#include <QDBusMessage>
#include <QDBusVirtualObject>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QStringList>
#include <QTimer>

// A real isolated session bus, with synthetic package records only.
class InventoryFixture : public QDBusVirtualObject
{
public:
	QStringList requested;
	bool denyPackages = false;
	bool denyProfiles = false;
	bool secondPersonalApp = false;
	bool holdWork = false;
	bool privateUnlocked = false;
	bool holdPrivate = false;
	QString malformedProfile;

	QString introspect(const QString &) const override { return {}; }
	bool handleMessage(const QDBusMessage &message, const QDBusConnection &connection) override
	{
		if (message.interface() != QStringLiteral("com.oniimediaworks.rainbow.Android1"))
			return false;
		if (message.member() == QStringLiteral("ListProfiles")) {
			if (denyProfiles) {
				connection.send(message.createErrorReply(QStringLiteral("com.oniimediaworks.rainbow.Android1.Error.NotAllowed"), QStringLiteral("fixture")));
			} else {
				QJsonArray profiles{
					QJsonObject{{"id", "personal"}, {"name", "Personal"}, {"kind", "personal"}, {"state", "active"}},
					QJsonObject{{"id", "work"}, {"name", "Work"}, {"kind", "work"}, {"state", "active"}},
					QJsonObject{{"id", "secret"}, {"name", "Private"}, {"kind", "private"}, {"state", privateUnlocked ? "active" : "locked"}},
				};
				if (!malformedProfile.isEmpty())
					profiles.append(QJsonObject{{"id", malformedProfile}, {"name", "Bad"}, {"kind", "custom"}, {"state", "active"}});
				connection.send(message.createReply(QVariantList{QString::fromUtf8(QJsonDocument(profiles).toJson())}));
			}
			return true;
		}
		if (message.member() != QStringLiteral("ListPackages") || message.arguments().size() != 1)
			return false;
		const QString profile = message.arguments().first().toString();
		requested.append(profile);
		if (denyPackages) {
			connection.send(message.createErrorReply(QStringLiteral("com.oniimediaworks.rainbow.Android1.Error.NotAllowed"), QStringLiteral("fixture")));
			return true;
		}
		const QString label = profile == "personal" ? "Personal copy" : "Work copy";
		QJsonArray apps{
			QJsonObject{{"packageName", "org.example.same"}, {"label", label}, {"versionName", "1.0"}, {"versionCode", 1}},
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
};
