// SPDX-License-Identifier: GPL-3.0-only
import QtQuick

// Both the standalone window and the settings page use the same list/detail navigation.
// A profile may be listed without granting access to its app or package actions.
QtObject {
    id: navigation
    objectName: "androidAppsNavigation"
    required property var backend
    required property var stack

    function clearToRoot() {
        if (stack.depth > 1)
            stack.pop(stack.get(0))
    }

    function openFile(path) {
        if (!backend.personalActions || typeof path !== "string" || path.length === 0)
            return false
        stack.push(Qt.resolvedUrl("InstallPage.qml"), { path: path, backend: backend, navigation: navigation })
        return true
    }

    function openApp(packageName, askUninstall) {
        if (!backend.personalActions || typeof packageName !== "string"
                || !backend.apps.some(app => app.packageName === packageName))
            return false
        clearToRoot()
        stack.push(Qt.resolvedUrl("AppPage.qml"), { packageName: packageName, askUninstall: askUninstall === true,
                                                   backend: backend, navigation: navigation })
        return true
    }

    function selectProfile(profile) {
        clearToRoot()
        backend.selectProfile(profile)
    }

    function closePage() {
        if (stack.depth <= 1)
            return false
        stack.pop()
        return true
    }
}
