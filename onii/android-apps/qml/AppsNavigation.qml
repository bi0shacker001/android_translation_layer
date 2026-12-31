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
        linkProblem = ""
        stack.push(Qt.resolvedUrl("InstallPage.qml"), { path: path, backend: backend, navigation: navigation })
        return true
    }

    function openApp(packageName, askUninstall) {
        if (!backend.packageActions || typeof packageName !== "string"
                || !backend.apps.some(app => app.packageName === packageName))
            return false
        linkProblem = ""
        clearToRoot()
        stack.push(Qt.resolvedUrl("AppPage.qml"), { packageName: packageName, askUninstall: askUninstall === true,
                                                   backend: backend, navigation: navigation })
        return true
    }

    function selectProfile(profile) {
        linkProblem = ""
        clearToRoot()
        backend.selectProfile(profile)
    }

    // Shared startup/activation deep link (menu entry actions, Settings --args). Wait for the
    // confirmed inventory, and never reinterpret a read-only/locked or missing profile as the
    // personal copy of a package. A link that cannot open says why in linkProblem, which the
    // list page shows, instead of leaving the person on another profile's list without a word.
    property var pendingLink: []
    readonly property bool linkPending: pendingLink.length === 3
    property string expectedProfile: ""
    property string linkProblem: ""

    function beginAppLink(profile, packageName, askUninstall) {
        pendingLink = profile && packageName ? [profile, packageName, askUninstall === true] : []
        expectedProfile = backend.selectedProfile
        linkProblem = ""
        clearToRoot()
        Qt.callLater(followAppLink)
    }

    function profileRecord(profile) {
        return backend.profiles.find(item => item.id === profile)
    }

    // Why a link to packageName in profile could not open, in words for the person.
    function linkProblemText(profile, packageName) {
        const record = profileRecord(profile)
        if (!record)
            return qsTr("No Android profile called “%1” is available, so the app “%2” can't be shown.").arg(profile).arg(packageName)
        if (record.state === "locked")
            return qsTr("%1 is locked. Unlock it to see this app.").arg(record.name)
        if (record.state === "paused")
            return qsTr("%1 is paused. Resume it to see this app.").arg(record.name)
        if (backend.listError)
            return qsTr("The apps in %1 can't be listed right now, so this app can't be shown.").arg(record.name)
        return qsTr("“%1” isn't installed in %2.").arg(packageName).arg(record.name)
    }

    function followAppLink() {
        if (pendingLink.length !== 3)
            return
        if (backend.selectedProfile !== expectedProfile) {
            pendingLink = []
            return
        }
        if (backend.loading)
            return
        const profile = pendingLink[0]
        const packageName = pendingLink[1]
        if (!profileRecord(profile)) {
            pendingLink = []
            // An empty list means the service itself could not answer; the list page says that.
            if (backend.profiles.length > 0)
                linkProblem = linkProblemText(profile, packageName)
            return
        }
        if (backend.selectedProfile !== profile) {
            expectedProfile = profile
            clearToRoot()
            backend.selectProfile(profile)
            return
        }
        const askUninstall = pendingLink[2]
        pendingLink = []
        if (!openApp(packageName, askUninstall))
            linkProblem = linkProblemText(profile, packageName)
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
