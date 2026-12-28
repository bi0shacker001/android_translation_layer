// SPDX-License-Identifier: GPL-3.0-only
// Screen A of tracker #1011: the installed apps.
import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Dialogs
import QtQuick.Layouts
import org.kde.kirigami as Kirigami

Kirigami.ScrollablePage {
    id: page

    title: qsTr("Android apps")

    property string query: ""
    readonly property var shown: Atl.apps.filter(app => query === ""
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
            enabled: Atl.personalActions
            onTriggered: fileDialog.open()
        },
        Kirigami.Action {
            icon.name: "view-refresh"
            text: qsTr("Refresh")
            displayHint: Kirigami.DisplayHint.AlwaysHide
            onTriggered: Atl.refresh()
        }
    ]

    header: QQC2.Control {
        padding: Kirigami.Units.smallSpacing
        contentItem: ColumnLayout {
            RowLayout {
                Layout.fillWidth: true
                visible: Atl.profiles.length > 0
                QQC2.Label { text: qsTr("Profile") }
                QQC2.ComboBox {
                    id: profilePicker
                    Accessible.name: qsTr("Android profile")
                    Layout.fillWidth: true
                    model: Atl.profiles
                    textRole: "name"
                    valueRole: "id"
                    currentIndex: indexOfValue(Atl.selectedProfile)
                    onActivated: applicationWindow().selectProfile(currentValue)
                }
            }
            QQC2.Label {
                Layout.fillWidth: true
                visible: Atl.profiles.length > 0 && Atl.selectedProfile !== "personal" && !Atl.listError
                text: qsTr("View apps in this profile. App management is available in Personal.")
                wrapMode: Text.Wrap
                font: Kirigami.Theme.smallFont
            }
            Kirigami.SearchField {
                id: search
                Layout.fillWidth: true
                visible: Atl.apps.length > 0
                onTextChanged: page.query = text
            }
        }
    }

    ListView {
        id: list
        model: page.shown
        delegate: QQC2.ItemDelegate {
            id: row
            required property var modelData
            width: ListView.view.width
            enabled: Atl.personalActions
            onClicked: applicationWindow().openApp(modelData.packageName, false)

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
                        text: row.modelData.versionName || row.modelData.versionCode
                              ? qsTr("Version %1").arg(row.modelData.versionName || row.modelData.versionCode)
                              : qsTr("Version unknown")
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
            visible: list.count === 0 && !Atl.loading
            icon.name: Atl.listError ? "dialog-error" : "application-vnd.android.package-archive"
            text: Atl.listError ? qsTr("Could not list your Android apps")
                : page.query ? qsTr("No apps match") : qsTr("No Android apps yet")
            explanation: Atl.listError ? Atl.listError : page.query || !Atl.personalActions ? "" : qsTr("Add one from a file.")
            helpfulAction: Atl.listError || page.query || !Atl.personalActions ? null : addFromFile
        }

        QQC2.BusyIndicator {
            anchors.centerIn: parent
            visible: Atl.loading && list.count === 0
            running: visible
        }
    }

    FileDialog {
        id: fileDialog
        title: qsTr("Choose an Android app")
        nameFilters: [qsTr("Android apps (*.apk)")]
        onAccepted: applicationWindow().openFile(Atl.urlToPath(selectedFile))
    }
}
