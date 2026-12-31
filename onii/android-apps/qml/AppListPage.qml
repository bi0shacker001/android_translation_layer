// SPDX-License-Identifier: GPL-3.0-only
// Screen A of tracker #1011: the installed apps.
import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Dialogs
import QtQuick.Layouts
import org.kde.kirigami as Kirigami

Kirigami.ScrollablePage {
    id: page

    required property var backend
    required property var navigation

    title: qsTr("Android apps")

    property string query: ""
    readonly property var shown: page.backend.apps.filter(app => query === ""
        || app.label.toLowerCase().indexOf(query.toLowerCase()) >= 0
        || app.packageName.toLowerCase().indexOf(query.toLowerCase()) >= 0)

    function cannotRunText(abis) {
        const arm = abis.some(a => a.indexOf("arm") === 0)
        const x86 = abis.some(a => a.indexOf("x86") === 0)
        if (arm && !x86)
            return qsTr("Cannot run: needs ARM")
        if (x86 && !arm)
            return qsTr("Cannot run: needs x86")
        return qsTr("Cannot run on this device")
    }

    actions: [
        Kirigami.Action {
            id: addFromFile
            icon.name: "list-add"
            text: qsTr("Add from file…")
            enabled: page.backend.packageActions
            onTriggered: fileDialog.open()
        },
        Kirigami.Action {
            id: refreshAction
            icon.name: "view-refresh"
            text: qsTr("Refresh")
            displayHint: Kirigami.DisplayHint.AlwaysHide
            onTriggered: page.backend.refresh()
        }
    ]

    header: QQC2.Control {
        padding: Kirigami.Units.smallSpacing
        contentItem: ColumnLayout {
            // Why a menu entry's "App info" or "Uninstall", or a Settings link, did not open
            // the app it named (AppsNavigation.linkProblem).
            Kirigami.InlineMessage {
                objectName: "androidAppLinkProblem"
                Layout.fillWidth: true
                type: Kirigami.MessageType.Warning
                text: page.navigation.linkProblem
                visible: text !== ""
            }
            RowLayout {
                Layout.fillWidth: true
                visible: page.backend.profiles.length > 0
                QQC2.Label { text: qsTr("Profile") }
                QQC2.ComboBox {
                    id: profilePicker
                    objectName: "androidProfilePicker"
                    Accessible.name: qsTr("Android profile")
                    Layout.fillWidth: true
                    model: page.backend.profiles
                    textRole: "name"
                    valueRole: "id"
                    currentIndex: indexOfValue(page.backend.selectedProfile)
                    onActivated: page.navigation.selectProfile(currentValue)
                }
            }
            QQC2.Label {
                objectName: "androidProfileHint"
                Layout.fillWidth: true
                visible: page.backend.profiles.length > 0 && !page.backend.listError && !page.backend.loading
                         && !page.backend.personalActions
                text: page.backend.packageActions
                      ? qsTr("Permission and web content settings are available in Personal.")
                      : qsTr("This profile is paused. Resume it to change its apps.")
                wrapMode: Text.Wrap
                font: Kirigami.Theme.smallFont
            }
            Kirigami.SearchField {
                id: search
                Layout.fillWidth: true
                visible: page.backend.apps.length > 0
                onTextChanged: page.query = text
            }
        }
    }

    ListView {
        id: list
        objectName: "androidAppList"
        model: page.shown
        delegate: QQC2.ItemDelegate {
            id: row
            objectName: "androidAppRow"
            required property var modelData
            width: ListView.view.width
            enabled: page.backend.packageActions
            onClicked: page.navigation.openApp(modelData.packageName, false)

            contentItem: RowLayout {
                spacing: Kirigami.Units.largeSpacing
                Kirigami.Icon {
                    source: "application-vnd.android.package-archive"
                    fallback: "application-vnd.android.package-archive"
                    Layout.preferredWidth: Kirigami.Units.iconSizes.large
                    Layout.preferredHeight: Kirigami.Units.iconSizes.large
                }
                ColumnLayout {
                    Layout.fillWidth: true
                    spacing: 0
                    QQC2.Label {
                        Layout.fillWidth: true
                        text: row.modelData.label
                        elide: Text.ElideRight
                    }
                    QQC2.Label {
                        Layout.fillWidth: true
                        readonly property string sourceText: page.backend.sourceText(row.modelData.source)
                        text: (row.modelData.versionName || row.modelData.versionCode
                              ? qsTr("Version %1").arg(row.modelData.versionName || row.modelData.versionCode)
                              : qsTr("Version unknown")) + (sourceText !== "" ? " · " + sourceText : "")
                        elide: Text.ElideRight
                        font: Kirigami.Theme.smallFont
                        color: Kirigami.Theme.disabledTextColor
                    }
                    QQC2.Label {
                        visible: row.modelData.runsHereKnown && !row.modelData.runsHere
                        text: page.cannotRunText(row.modelData.abis)
                        font: Kirigami.Theme.smallFont
                        color: Kirigami.Theme.negativeTextColor
                    }
                }
            }
        }

        Kirigami.PlaceholderMessage {
            anchors.centerIn: parent
            width: parent.width - Kirigami.Units.gridUnit * 4
            visible: list.count === 0 && !page.backend.loading
            icon.name: page.backend.listError ? "dialog-error" : "application-vnd.android.package-archive"
            text: page.backend.listError ? qsTr("Could not list your Android apps")
                : page.query ? qsTr("No apps match") : qsTr("No Android apps yet")
            explanation: page.backend.listError ? page.backend.listError : page.query || !page.backend.packageActions ? "" : qsTr("Add one from a file.")
            helpfulAction: page.backend.listError ? refreshAction : page.query || !page.backend.packageActions ? null : addFromFile
        }

        QQC2.BusyIndicator {
            anchors.centerIn: parent
            visible: page.backend.loading && list.count === 0
            running: visible
        }
    }

    FileDialog {
        id: fileDialog
        title: qsTr("Choose an Android app")
        nameFilters: [qsTr("Android apps (*.apk *.xapk *.apkm *.apks)"), qsTr("All files (*)")]
        onAccepted: page.navigation.openFile(page.backend.urlToPath(selectedFile))
    }
}
