// SPDX-License-Identifier: GPL-3.0-only
#include "backend.h"

#include <KPluginFactory>
#include <KQuickConfigModule>

class AndroidAppsKcm : public KQuickConfigModule
{
    Q_OBJECT
    Q_PROPERTY(Backend *backend READ backend CONSTANT)

public:
    AndroidAppsKcm(QObject *parent, const KPluginMetaData &metadata)
        : KQuickConfigModule(parent, metadata)
    {
        setButtons(NoAdditionalButton);
        // The same profile-aware Backend is used by the standalone manager.
        m_backend->refresh();
    }

    Backend *backend() { return m_backend; }

private:
    Backend *const m_backend = new Backend(this);
};

K_PLUGIN_CLASS_WITH_JSON(AndroidAppsKcm, "kcm_rainbow_android_apps.json")

#include "android_apps_kcm.moc"
