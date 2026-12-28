// SPDX-License-Identifier: GPL-3.0-only
// Screen C of tracker #1011: one installed app.
import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Layouts
import org.kde.kirigami as Kirigami

Kirigami.ScrollablePage {
    id: page

    property string packageName
    property bool askUninstall: false
    property var info: null
    property var store: Atl.storage(packageName)
    property var groups: []
    property int webview: Atl.webviewState(packageName)
    property string notice: ""

    readonly property var app: {
        for (const a of Atl.apps)
            if (a.packageName === packageName)
                return a
        return null
    }
    readonly property string label: app ? app.label : info ? info.label : packageName

    title: label

    function reloadStorage() { store = Atl.storage(packageName) }

    Component.onCompleted: Atl.inspect(Atl.installedApk(packageName))
    onAppChanged: if (app && askUninstall) { askUninstall = false; uninstallDialog.open() }

    Connections {
        target: Atl
        function onInspected(p, i) {
            if (p !== Atl.installedApk(page.packageName))
                return
            page.info = i
            page.groups = Atl.permissionGroups(page.packageName, i.permissions)
        }
        function onUninstallFinished(p, ok, message) {
            if (p !== page.packageName)
                return
            if (ok)
                applicationWindow().pageStack.pop()
            else
                page.notice = message
        }
    }

    ColumnLayout {
        spacing: Kirigami.Units.largeSpacing

        Kirigami.InlineMessage {
            Layout.fillWidth: true
            visible: !page.app && !Atl.loading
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
                    text: page.app ? qsTr("Version %1").arg(page.app.versionName || page.app.versionCode) : ""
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
            QQC2.Button {
                highlighted: true
                enabled: page.app !== null && page.app.runsHere
                text: qsTr("Open")
                icon.name: "media-playback-start"
                onClicked: Atl.launch(page.packageName)
            }
            QQC2.Button {
                text: qsTr("Uninstall")
                icon.name: "edit-delete"
                onClicked: uninstallDialog.open()
            }
        }

        Kirigami.FormLayout {
            visible: page.app !== null
            Layout.fillWidth: true

            Kirigami.Separator {
                Kirigami.FormData.isSection: true
                Kirigami.FormData.label: qsTr("Permissions")
            }
            QQC2.BusyIndicator {
                visible: page.info === null
                running: visible
            }
            QQC2.Label {
                visible: page.info !== null && page.groups.length === 0
                text: qsTr("It doesn't ask for the microphone, location or camera.")
                wrapMode: Text.Wrap
                Layout.fillWidth: true
            }
            Repeater {
                model: page.groups
                QQC2.ComboBox {
                    required property var modelData
                    Kirigami.FormData.label: modelData.label + ":"
                    model: [qsTr("Allow"), qsTr("Ask every time"), qsTr("Don't allow")]
                    currentIndex: ["allow", "ask", "deny"].indexOf(modelData.state)
                    onActivated: index => {
                        if (!Atl.setPermission(page.packageName, modelData.id, ["allow", "ask", "deny"][index]))
                            page.notice = qsTr("Could not save the %1 permission.").arg(modelData.label)
                        page.groups = Atl.permissionGroups(page.packageName, page.info.permissions)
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
                    if (!Atl.setWebview(page.packageName, checked))
                        page.notice = qsTr("Could not save the web content setting.")
                    page.webview = Atl.webviewState(page.packageName)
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

            Kirigami.Separator {
                Kirigami.FormData.isSection: true
                Kirigami.FormData.label: qsTr("Storage")
            }
            QQC2.Label {
                Kirigami.FormData.label: qsTr("App:")
                text: Atl.formatSize(page.store.app || 0)
            }
            QQC2.Label {
                Kirigami.FormData.label: qsTr("Data:")
                text: Atl.formatSize(page.store.data || 0)
            }
            QQC2.Label {
                Kirigami.FormData.label: qsTr("Cache:")
                text: Atl.formatSize(page.store.cache || 0)
            }
            RowLayout {
                QQC2.Button {
                    text: qsTr("Clear cache")
                    onClicked: clearCacheDialog.open()
                }
                QQC2.Button {
                    text: qsTr("Clear data")
                    onClicked: clearDataDialog.open()
                }
            }
        }
    }

    Kirigami.PromptDialog {
        id: uninstallDialog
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
                    Atl.uninstall(page.packageName, deleteData.checked)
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
                    if (!Atl.clearCache(page.packageName))
                        page.notice = qsTr("Could not clear the cache.")
                    page.reloadStorage()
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
                    if (!Atl.clearData(page.packageName))
                        page.notice = qsTr("Could not delete the data.")
                    page.reloadStorage()
                }
            },
            Kirigami.Action {
                text: qsTr("Cancel")
                onTriggered: clearDataDialog.close()
            }
        ]
    }
}
