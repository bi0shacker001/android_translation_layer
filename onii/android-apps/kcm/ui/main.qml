// SPDX-License-Identifier: GPL-3.0-only
import QtQuick
import org.kde.kirigami as Kirigami
import org.kde.kcmutils as KCM
import "qrc:/org/oniimediaworks/rainbow/androidapps/qml" as Apps

KCM.AbstractKCM {
    id: root

    // A link is consumed once, after Android1 has confirmed the selected
    // profile and its exact inventory. Read-only/locked profiles keep their list.
    property var pendingLink: []
    property string expectedProfile: ""

    function beginLink() {
        pendingLink = kcm.appLink
        expectedProfile = kcm.backend.selectedProfile
        routes.clearToRoot()
        Qt.callLater(followLink)
    }

    function followLink() {
        if (pendingLink.length !== 2)
            return
        const backend = kcm.backend
        if (backend.selectedProfile !== expectedProfile) {
            pendingLink = [] // the user selected another profile
            return
        }
        if (backend.loading)
            return
        const profile = pendingLink[0]
        if (!backend.profiles.some(item => item.id === profile)) {
            pendingLink = []
            return
        }
        if (backend.selectedProfile !== profile) {
            expectedProfile = profile
            routes.selectProfile(profile)
            return
        }
        const packageName = pendingLink[1]
        pendingLink = []
        // AppsNavigation also checks the confirmed exact installed package.
        routes.openApp(packageName, false)
    }

    Component.onCompleted: beginLink()
    Connections {
        target: kcm
        function onAppLinkChanged() { root.beginLink() }
    }
    Connections {
        target: kcm.backend
        function onAppsChanged() { Qt.callLater(root.followLink) }
        function onProfilesChanged() { Qt.callLater(root.followLink) }
    }

    Apps.AppsNavigation {
        id: routes
        backend: kcm.backend
        stack: pages
    }

    Kirigami.PageRow {
        id: pages
        objectName: "androidAppsPageRow"
        anchors.fill: parent
        globalToolBar.style: Kirigami.ApplicationHeaderStyle.ToolBar
        globalToolBar.showNavigationButtons: Kirigami.ApplicationHeaderStyle.ShowBackButton
        initialPage: Apps.AppListPage { backend: kcm.backend; navigation: routes }
        columnView.columnResizeMode: wideMode ? Kirigami.ColumnView.FixedColumns : Kirigami.ColumnView.SingleColumn
    }
}
