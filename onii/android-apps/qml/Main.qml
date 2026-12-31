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

    // A file goes to the selected profile (Personal at start) once it is active and unlocked.
    // --app and --uninstall go to their exact profile (--profile, else Personal) and say why
    // when that profile or app is not there.
    property bool startHandled: false
    Connections {
        target: Atl
        function onAppsChanged() { Qt.callLater(root.openStart) }
    }
    Component.onCompleted: Qt.callLater(openStart)

    function openStart() {
        if (startHandled)
            return
        if (startApp || startUninstall) {
            startHandled = true
            routes.beginAppLink(startProfile, startApp || startUninstall, !startApp)
            return
        }
        if (!Atl.packageActions)
            return
        startHandled = true
        if (startFile)
            routes.openFile(startFile)
    }
}
