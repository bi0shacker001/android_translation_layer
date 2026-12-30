// SPDX-License-Identifier: GPL-3.0-only
import QtQuick
import org.kde.kirigami as Kirigami
import org.kde.kcmutils as KCM
import "qrc:/org/oniimediaworks/rainbow/androidapps/qml" as Apps

KCM.AbstractKCM {
    id: root

    function beginLink() {
        const link = kcm.appLink
        routes.beginAppLink(link.length === 2 ? link[0] : "", link.length === 2 ? link[1] : "")
    }

    Component.onCompleted: beginLink()
    Connections {
        target: kcm
        function onAppLinkChanged() { root.beginLink() }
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
