// SPDX-License-Identifier: GPL-3.0-only
#include "backend.h"

#include <KPluginFactory>
#include <KQuickConfigModule>

class AndroidAppsKcm : public KQuickConfigModule
{
    Q_OBJECT
    Q_PROPERTY(Backend *backend READ backend CONSTANT)
    Q_PROPERTY(QStringList appLink READ appLink NOTIFY appLinkChanged)

public:
    AndroidAppsKcm(QObject *parent, const KPluginMetaData &metadata, const QVariantList &args)
        : KQuickConfigModule(parent, metadata)
    {
        setButtons(NoAdditionalButton);
        // The same profile-aware Backend is used by the standalone manager.
        setAppLink(args);
        connect(this, &KQuickConfigModule::activationRequested, this, &AndroidAppsKcm::setAppLink);
        m_backend->refresh();
    }

    Backend *backend() { return m_backend; }
    QStringList appLink() const { return m_appLink; }

Q_SIGNALS:
    void appLinkChanged();

private:
    void setAppLink(const QVariantList &args)
    {
        // Settings --args supplies an explicit profile and package. Never infer
        // a profile from the package name or reinterpret an invalid link.
        m_appLink.clear();
        if (args.size() == 2 && !args[0].toString().isEmpty() && Backend::validPackage(args[1].toString())) {
            m_appLink = {args[0].toString(), args[1].toString()};
        }
        // Re-activation of the same link still requests a fresh navigation.
        Q_EMIT appLinkChanged();
    }

    Backend *const m_backend = new Backend(this);
    QStringList m_appLink;
};

K_PLUGIN_CLASS_WITH_JSON(AndroidAppsKcm, "kcm_rainbow_android_apps.json")

#include "android_apps_kcm.moc"
