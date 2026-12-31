// SPDX-License-Identifier: GPL-3.0-only
// Screen C of tracker #1011: one installed app.
import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Layouts
import org.kde.kirigami as Kirigami

Kirigami.ScrollablePage {
    id: page
    objectName: "androidAppDetails"

    required property var backend
    required property var navigation

    property string packageName
    property bool askUninstall: false
    property var info: null
    property bool loadingInfo: true
    // The installed APK is read directly only in Personal, for its permission list.
    readonly property string apkPath: page.backend.installedApk(packageName)
    // Sizes from the service for this profile's copy; empty until they arrive.
    property var store: ({})
    ListModel { id: permissionGroups }
    property int webview: page.backend.webviewState(packageName)
    property string notice: ""

    readonly property var app: {
        for (const a of page.backend.apps)
            if (a.packageName === packageName)
                return a
        return null
    }
    readonly property string label: app ? app.label : info ? info.label : packageName

    title: label

    function reloadStorage() { page.backend.loadStorage(packageName) }

    function sizeText(bytes) {
        return bytes === undefined ? qsTr("Unknown") : page.backend.formatSize(bytes)
    }

    function reloadInfo() {
        if (!page.backend.personalActions) {
            // Permissions come from the APK, which only Personal's files let this window read.
            loadingInfo = false
            return
        }
        if (!apkPath) {
            loadingInfo = false
            notice = qsTr("App information is unavailable.")
            return
        }
        loadingInfo = true
        notice = ""
        page.backend.inspect(apkPath)
    }

    Component.onCompleted: { reloadInfo(); reloadStorage() }
    onAppChanged: if (app && askUninstall) { askUninstall = false; uninstallDialog.open() }

    Connections {
        target: page.backend
        function onInspected(p, i) {
            if (p !== page.apkPath)
                return
            page.loadingInfo = false
            page.info = i
            permissionGroups.clear()
            for (const group of page.backend.permissionGroups(page.packageName, i.permissions))
                permissionGroups.append({ groupId: group.id, groupLabel: group.label, groupState: group.state })
        }
        function onInspectFailed(p, message) {
            if (p !== page.apkPath)
                return
            page.loadingInfo = false
            page.notice = message
        }
        function onUninstallFinished(p, ok, message) {
            if (p !== page.packageName)
                return
            if (ok)
                page.navigation.closePage()
            else
                page.notice = message
        }
        function onStorageLoaded(p, sizes) {
            if (p === page.packageName)
                page.store = sizes
        }
        function onActionFinished(p, action, ok, message) {
            if (p !== page.packageName)
                return
            if (!ok)
                page.notice = message
            if (action !== "launch")
                page.reloadStorage()
        }
    }

    ColumnLayout {
        spacing: Kirigami.Units.largeSpacing

        Kirigami.InlineMessage {
            Layout.fillWidth: true
            visible: !page.app && !page.backend.loading
            type: Kirigami.MessageType.Warning
            text: qsTr("%1 is not installed.").arg(page.packageName)
        }
        Kirigami.InlineMessage {
            Layout.fillWidth: true
            visible: page.notice !== ""
            type: Kirigami.MessageType.Error
            text: page.notice
        }

        RowLayout {
            spacing: Kirigami.Units.largeSpacing
            Kirigami.Icon {
                source: (page.app && page.app.icon) || "application-vnd.android.package-archive"
                fallback: "application-vnd.android.package-archive"
                Layout.preferredWidth: Kirigami.Units.iconSizes.huge
                Layout.preferredHeight: Kirigami.Units.iconSizes.huge
            }
            ColumnLayout {
                spacing: 0
                Layout.fillWidth: true
                Kirigami.Heading {
                    Layout.fillWidth: true
                    text: page.label
                    wrapMode: Text.Wrap
                }
                QQC2.Label {
                    objectName: "androidAppVersion"
                    text: page.app ? qsTr("Version %1").arg(page.app.versionName || page.app.versionCode) : ""
                }
                QQC2.Label {
                    objectName: "androidAppSource"
                    readonly property string sourceText: page.app ? page.backend.sourceText(page.app.source) : ""
                    visible: sourceText !== ""
                    text: sourceText
                    color: Kirigami.Theme.disabledTextColor
                }
                QQC2.Label {
                    visible: page.app !== null && page.app.runsHereKnown && !page.app.runsHere
                    text: qsTr("Cannot run on this device")
                    color: Kirigami.Theme.negativeTextColor
                }
            }
        }

        RowLayout {
            visible: page.app !== null
            enabled: page.backend.packageActions
            QQC2.Button {
                objectName: "androidAppOpen"
                highlighted: true
                // Unknown compatibility is not treated as unsupported.
                enabled: page.app !== null && (!page.app.runsHereKnown || page.app.runsHere)
                text: qsTr("Open")
                icon.name: "media-playback-start"
                onClicked: {
                    page.notice = ""
                    if (!page.backend.launch(page.packageName))
                        page.notice = qsTr("Could not start the app.")
                }
            }
            QQC2.Button {
                objectName: "androidAppUninstall"
                text: qsTr("Uninstall")
                icon.name: "edit-delete"
                onClicked: uninstallDialog.open()
            }
        }

        // Permission grants and web content are this window's own Personal files; no other
        // profile's settings are read or written here.
        Kirigami.FormLayout {
            objectName: "androidPersonalSettings"
            visible: page.app !== null && page.backend.personalActions
            enabled: page.backend.personalActions
            Layout.fillWidth: true

            Kirigami.Separator {
                Kirigami.FormData.isSection: true
                Kirigami.FormData.label: qsTr("Permissions")
            }
            QQC2.BusyIndicator {
                visible: page.loadingInfo
                running: visible
            }
            QQC2.Button {
                visible: !page.loadingInfo && page.info === null
                text: qsTr("Try again")
                onClicked: page.reloadInfo()
            }
            QQC2.Label {
                visible: page.info !== null && permissionGroups.count === 0
                text: qsTr("It doesn't ask for the microphone, location or camera.")
                wrapMode: Text.Wrap
                Layout.fillWidth: true
            }
            ColumnLayout {
                visible: permissionGroups.count > 0
                Layout.fillWidth: true
                Repeater {
                    model: permissionGroups
                    RowLayout {
                        id: permissionRow
                        required property int index
                        required property string groupId
                        required property string groupLabel
                        required property string groupState
                        Layout.fillWidth: true
                        QQC2.Label {
                            text: permissionRow.groupLabel + ":"
                            Layout.fillWidth: true
                            wrapMode: Text.Wrap
                        }
                        QQC2.ComboBox {
                            objectName: "androidPermissionChoice"
                            Accessible.name: permissionRow.groupLabel
                            Layout.fillWidth: true
                            readonly property var states: ["allow", "ask", "deny"]
                            model: [qsTr("Allow"), qsTr("Ask every time"), qsTr("Don't allow")]
                            currentIndex: states.indexOf(permissionRow.groupState)
                            onActivated: choice => {
                                const state = states[choice]
                                if (!page.backend.setPermission(page.packageName, permissionRow.groupId, state)) {
                                    page.notice = qsTr("Could not save the %1 permission.").arg(permissionRow.groupLabel)
                                    currentIndex = states.indexOf(permissionRow.groupState)
                                    return
                                }
                                // Keep the active control and its focus when persisting a permission.
                                permissionGroups.setProperty(permissionRow.index, "groupState", state)
                            }
                        }
                    }
                }
            }

            Kirigami.Separator {
                Kirigami.FormData.isSection: true
                Kirigami.FormData.label: qsTr("Web content")
            }
            QQC2.Switch {
                text: qsTr("Allow web content in this app")
                checked: page.webview > 0
                enabled: page.webview !== 2
                onToggled: {
                    if (!page.backend.setWebview(page.packageName, checked))
                        page.notice = qsTr("Could not save the web content setting.")
                    page.webview = page.backend.webviewState(page.packageName)
                }
            }
            QQC2.Label {
                Layout.fillWidth: true
                wrapMode: Text.Wrap
                font: Kirigami.Theme.smallFont
                color: Kirigami.Theme.disabledTextColor
                text: page.webview === 2 ? qsTr("Always on for this app, which needs it to work.")
                    : qsTr("Needed by browsers, mail and apps that show web pages. Off hides ads and tracking inside other apps. Takes effect the next time the app starts.")
            }

            Kirigami.Separator {
                Kirigami.FormData.isSection: true
                Kirigami.FormData.label: qsTr("Google Play services")
            }
            QQC2.Label {
                Layout.fillWidth: true
                wrapMode: Text.Wrap
                text: qsTr("Not available: requests fail immediately. Features that need Google, such as Google sign-in, push messages and Play Integrity checks, won't work in this app.")
            }
        }

        Kirigami.FormLayout {
            objectName: "androidStorage"
            visible: page.app !== null
            enabled: page.backend.packageActions
            Layout.fillWidth: true

            Kirigami.Separator {
                Kirigami.FormData.isSection: true
                Kirigami.FormData.label: qsTr("Storage")
            }
            QQC2.Label {
                objectName: "androidStorageApp"
                Kirigami.FormData.label: qsTr("App:")
                text: page.sizeText(page.store.app)
            }
            QQC2.Label {
                objectName: "androidStorageData"
                Kirigami.FormData.label: qsTr("Data:")
                text: page.sizeText(page.store.data)
            }
            QQC2.Label {
                objectName: "androidStorageCache"
                Kirigami.FormData.label: qsTr("Cache:")
                text: page.sizeText(page.store.cache)
            }
            RowLayout {
                QQC2.Button {
                    objectName: "androidClearCache"
                    text: qsTr("Clear cache")
                    onClicked: clearCacheDialog.open()
                }
                QQC2.Button {
                    objectName: "androidClearData"
                    text: qsTr("Clear data")
                    onClicked: clearDataDialog.open()
                }
            }
        }
    }

    Kirigami.PromptDialog {
        id: uninstallDialog
        objectName: "androidUninstallDialog"
        title: qsTr("Remove %1?").arg(page.label)
        standardButtons: Kirigami.Dialog.NoButton
        QQC2.CheckBox {
            id: deleteData
            text: qsTr("Also delete its data")
            checked: true
        }
        customFooterActions: [
            Kirigami.Action {
                text: qsTr("Uninstall")
                icon.name: "edit-delete"
                onTriggered: {
                    uninstallDialog.close()
                    page.notice = ""
                    page.backend.uninstall(page.packageName, deleteData.checked)
                }
            },
            Kirigami.Action {
                text: qsTr("Cancel")
                icon.name: "dialog-cancel"
                onTriggered: uninstallDialog.close()
            }
        ]
    }

    Kirigami.PromptDialog {
        id: clearCacheDialog
        title: qsTr("Clear the cache of %1?").arg(page.label)
        subtitle: qsTr("The app rebuilds its cache when it needs it. Close the app first if it is open.")
        standardButtons: Kirigami.Dialog.NoButton
        customFooterActions: [
            Kirigami.Action {
                text: qsTr("Clear cache")
                onTriggered: {
                    clearCacheDialog.close()
                    page.notice = ""
                    // The dialog is the explicit confirmation the backend requires.
                    if (!page.backend.clearCache(page.packageName, true))
                        page.notice = qsTr("Could not clear the cache.")
                }
            },
            Kirigami.Action {
                text: qsTr("Cancel")
                onTriggered: clearCacheDialog.close()
            }
        ]
    }

    Kirigami.PromptDialog {
        id: clearDataDialog
        title: qsTr("Delete all data of %1?").arg(page.label)
        subtitle: qsTr("Its settings, accounts and files are deleted, as if it was just installed. Close the app first if it is open.")
        standardButtons: Kirigami.Dialog.NoButton
        customFooterActions: [
            Kirigami.Action {
                text: qsTr("Delete data")
                icon.name: "edit-delete"
                onTriggered: {
                    clearDataDialog.close()
                    page.notice = ""
                    // The dialog is the explicit confirmation the backend requires.
                    if (!page.backend.clearData(page.packageName, true))
                        page.notice = qsTr("Could not delete the data.")
                }
            },
            Kirigami.Action {
                text: qsTr("Cancel")
                onTriggered: clearDataDialog.close()
            }
        ]
    }
}
