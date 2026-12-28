// SPDX-License-Identifier: GPL-3.0-only
import QtQuick
import org.kde.kirigami as Kirigami

Kirigami.ApplicationWindow {
    id: root

    title: qsTr("Android apps")
    width: Kirigami.Units.gridUnit * 44
    height: Kirigami.Units.gridUnit * 34
    minimumWidth: Kirigami.Units.gridUnit * 18

    pageStack.initialPage: AppListPage {}
    pageStack.columnView.columnResizeMode: pageStack.wideMode ? Kirigami.ColumnView.FixedColumns : Kirigami.ColumnView.SingleColumn

    function openFile(path) {
        if (!Atl.personalActions)
            return
        pageStack.push(Qt.resolvedUrl("InstallPage.qml"), { path: path })
    }

    function openApp(packageName, askUninstall) {
        if (!Atl.personalActions)
            return
        while (pageStack.depth > 1)
            pageStack.pop()
        pageStack.push(Qt.resolvedUrl("AppPage.qml"), { packageName: packageName, askUninstall: askUninstall })
    }

    function selectProfile(profile) {
        while (pageStack.depth > 1)
            pageStack.pop()
        Atl.selectProfile(profile)
    }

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
            openFile(startFile)
        else if (startApp)
            openApp(startApp, false)
        else if (startUninstall)
            openApp(startUninstall, true)
    }
}
