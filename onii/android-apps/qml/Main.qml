// SPDX-License-Identifier: GPL-3.0-only
import QtQuick
import org.kde.kirigami as Kirigami

Kirigami.ApplicationWindow {
    id: root

    title: qsTr("Android apps")
    width: Kirigami.Units.gridUnit * 44
    height: Kirigami.Units.gridUnit * 34
    minimumWidth: Kirigami.Units.gridUnit * 18

    AppsNavigation {
        id: routes
        backend: Atl
        stack: root.pageStack
    }

    pageStack.initialPage: AppListPage { backend: Atl; navigation: routes }
    pageStack.columnView.columnResizeMode: pageStack.wideMode ? Kirigami.ColumnView.FixedColumns : Kirigami.ColumnView.SingleColumn

    // The open-file/app route is personal. Wait until Android1 confirms it.
    property bool startHandled: false
    Connections {
        target: Atl
        function onAppsChanged() { Qt.callLater(root.openStart) }
    }
    Component.onCompleted: Qt.callLater(openStart)

    function openStart() {
        if (!Atl.personalActions || startHandled)
            return
        startHandled = true
        if (startFile)
            routes.openFile(startFile)
        else if (startApp)
            routes.openApp(startApp, false)
        else if (startUninstall)
            routes.openApp(startUninstall, true)
    }
}
