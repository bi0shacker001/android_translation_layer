// SPDX-License-Identifier: GPL-3.0-only
import QtQuick

// Both the standalone window and the settings page use the same list/detail navigation.
// A profile may be listed without granting access to its app or package actions: those need
// an unlocked, active profile (backend.packageActions). Personal-only settings are separate.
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
        if (!backend.packageActions || typeof path !== "string" || path.length === 0)
            return false
        stack.push(Qt.resolvedUrl("InstallPage.qml"), { path: path, backend: backend, navigation: navigation })
        return true
    }

    function openApp(packageName, askUninstall) {
        if (!backend.packageActions || typeof packageName !== "string"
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

    // Shared startup/activation deep link. Wait for the confirmed inventory, and never
    // reinterpret a read-only/locked or missing profile as the personal copy of a package.
    property var pendingLink: []
    readonly property bool linkPending: pendingLink.length === 2
    property string expectedProfile: ""

    function beginAppLink(profile, packageName) {
        pendingLink = profile && packageName ? [profile, packageName] : []
        expectedProfile = backend.selectedProfile
        clearToRoot()
        Qt.callLater(followAppLink)
    }

    function followAppLink() {
        if (pendingLink.length !== 2)
            return
        if (backend.selectedProfile !== expectedProfile) {
            pendingLink = []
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
            selectProfile(profile)
            return
        }
        const packageName = pendingLink[1]
        pendingLink = []
        openApp(packageName, false)
    }

    property Connections linkSignals: Connections {
        target: navigation.backend
        function onAppsChanged() { Qt.callLater(navigation.followAppLink) }
        function onProfilesChanged() { Qt.callLater(navigation.followAppLink) }
    }

    function closePage() {
        if (stack.depth <= 1)
            return false
        stack.pop()
        return true
    }
}
