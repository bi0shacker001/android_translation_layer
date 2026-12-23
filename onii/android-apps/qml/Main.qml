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
        pageStack.push(Qt.resolvedUrl("InstallPage.qml"), { path: path })
    }

    function openApp(packageName, askUninstall) {
        while (pageStack.depth > 1)
            pageStack.pop()
        pageStack.push(Qt.resolvedUrl("AppPage.qml"), { packageName: packageName, askUninstall: askUninstall })
    }

    // After the first page is in place, so a pushed page lands in the scene.
    Component.onCompleted: Qt.callLater(openStart)

    function openStart() {
        if (startFile)
            openFile(startFile)
        else if (startApp)
            openApp(startApp, false)
        else if (startUninstall)
            openApp(startUninstall, true)
    }
}
