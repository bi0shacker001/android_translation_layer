// SPDX-License-Identifier: GPL-3.0-only
// Screen B of tracker #1011: confirm before installing or updating from a file.
import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Layouts
import org.kde.kirigami as Kirigami

Kirigami.ScrollablePage {
    id: page
    objectName: "androidInstallConfirm"

    required property var backend
    required property var navigation

    property string path
    property var info: null
    property string failure: ""
    property bool installing: false
    property bool installed: false
    property bool showAllSigners: false
    property bool showPermissions: false

    readonly property bool isUpdate: info !== null && info.installed !== undefined
    readonly property bool allowed: info !== null && ["install", "update", "reinstall"].indexOf(info.verdict) >= 0

    title: !info ? qsTr("Android app") : isUpdate ? qsTr("Update %1").arg(info.label) : qsTr("Install %1").arg(info.label)

    function fingerprint(sha) {
        return showAllSigners ? sha.match(/.{1,4}/g).join(" ") : sha.substring(0, 16).match(/.{1,4}/g).join(" ") + " …"
    }

    function shortPermission(name) {
        return name.replace(/^android\.permission\./, "")
    }

    // What the service's own inspection says will happen; nothing is guessed here.
    function verdictText() {
        if (!info)
            return ""
        switch (info.verdict) {
        case "install": return qsTr("Is not installed in this profile yet")
        case "update": return qsTr("Is newer than the installed version")
        case "reinstall": return qsTr("Is the same version as the installed one")
        case "downgrade": return qsTr("Is older than the installed version")
        case "signer-mismatch": return qsTr("Is signed by someone else")
        case "cannot-run": return qsTr("Cannot run on this device")
        case "unsupported": return qsTr("Cannot be installed here")
        default: return qsTr("Cannot be checked")
        }
    }

    function refusal() {
        if (!info)
            return ""
        if (info.verdict === "signer-mismatch")
            return qsTr("This file is signed by someone other than whoever signed the installed %1, so it can't replace it.").arg(info.label)
        if (info.verdict === "downgrade")
            return qsTr("This is an older version (%1) than the installed one (%2), so it can't replace it.")
                .arg(info.versionName).arg(info.installed.versionName)
        if (info.verdict === "unsupported" && info.refusal)
            return info.refusal
        return ""
    }

    // A bundle file is one app made of a base APK and split APKs; say so, and what is left out.
    function bundleText() {
        if (!info || !info.bundle)
            return ""
        const splits = info.bundle.splits ? info.bundle.splits.length : 0
        const dropped = info.bundle.dropped ? info.bundle.dropped.length : 0
        const text = qsTr("%1 file with a base app and %2 add-on parts").arg(String(info.bundle.kind).toUpperCase()).arg(splits)
        return dropped > 0 ? text + qsTr(" (%1 parts for other processors are left out)").arg(dropped) : text
    }

    Component.onCompleted: page.backend.inspect(path)

    Connections {
        target: page.backend
        function onInspected(p, i) { if (p === page.path) page.info = i }
        function onInspectFailed(p, message) { if (p === page.path) page.failure = message }
        function onInstallFinished(p, ok, message) {
            if (p !== page.path)
                return
            page.installing = false
            page.installed = ok
            if (!ok)
                page.failure = message
        }
    }

    ColumnLayout {
        spacing: Kirigami.Units.largeSpacing

        QQC2.BusyIndicator {
            Layout.alignment: Qt.AlignHCenter
            visible: !page.info && !page.failure
            running: visible
        }

        Kirigami.InlineMessage {
            Layout.fillWidth: true
            type: Kirigami.MessageType.Error
            visible: page.failure !== ""
            text: page.failure
        }

        Kirigami.InlineMessage {
            Layout.fillWidth: true
            type: Kirigami.MessageType.Positive
            visible: page.installed
            text: page.info ? (page.isUpdate ? qsTr("%1 was updated.") : qsTr("%1 was installed.")).arg(page.info.label) : ""
            actions: [
                Kirigami.Action {
                    text: qsTr("Open")
                    enabled: page.backend.packageActions
                    onTriggered: page.backend.launch(page.info.packageName)
                }
            ]
        }

        RowLayout {
            visible: page.info !== null
            spacing: Kirigami.Units.largeSpacing
            Image {
                id: apkIcon
                visible: status === Image.Ready
                source: page.info && page.info.icon ? "data:image/" + page.info.iconType + ";base64," + page.info.icon : ""
                sourceSize.width: Kirigami.Units.iconSizes.huge
                sourceSize.height: Kirigami.Units.iconSizes.huge
                Layout.preferredWidth: Kirigami.Units.iconSizes.huge
                Layout.preferredHeight: Kirigami.Units.iconSizes.huge
            }
            Kirigami.Icon {
                visible: !apkIcon.visible
                source: "application-vnd.android.package-archive"
                Layout.preferredWidth: Kirigami.Units.iconSizes.huge
                Layout.preferredHeight: Kirigami.Units.iconSizes.huge
            }
            ColumnLayout {
                spacing: 0
                Layout.fillWidth: true
                Kirigami.Heading {
                    Layout.fillWidth: true
                    text: page.info ? page.info.label : ""
                    wrapMode: Text.Wrap
                }
                QQC2.Label {
                    Layout.fillWidth: true
                    text: page.info ? page.info.packageName : ""
                    color: Kirigami.Theme.disabledTextColor
                    elide: Text.ElideMiddle
                }
                QQC2.Label {
                    text: page.info ? qsTr("Version %1").arg(page.info.versionName || page.info.versionCode) : ""
                }
            }
        }

        Kirigami.InlineMessage {
            Layout.fillWidth: true
            type: Kirigami.MessageType.Error
            visible: page.refusal() !== ""
            text: page.refusal()
        }

        Kirigami.FormLayout {
            visible: page.info !== null
            Layout.fillWidth: true

            QQC2.Label {
                Kirigami.FormData.label: qsTr("Can it run here:")
                Layout.fillWidth: true
                wrapMode: Text.Wrap
                text: !page.info ? "" : page.info.cannotRun ? qsTr("Cannot run on this device: %1").arg(page.info.cannotRun)
                                                            : qsTr("Runs on this device")
                color: page.info && page.info.cannotRun ? Kirigami.Theme.negativeTextColor : Kirigami.Theme.textColor
            }
            QQC2.Label {
                objectName: "androidInstallProfile"
                Kirigami.FormData.label: qsTr("Profile:")
                Layout.fillWidth: true
                wrapMode: Text.Wrap
                text: page.info ? page.backend.profileName(page.info.profile) : ""
            }
            QQC2.Label {
                objectName: "androidInstallVerdict"
                Kirigami.FormData.label: qsTr("This file:")
                Layout.fillWidth: true
                wrapMode: Text.Wrap
                text: page.verdictText()
            }
            QQC2.Label {
                Kirigami.FormData.label: qsTr("Update:")
                visible: page.isUpdate
                Layout.fillWidth: true
                wrapMode: Text.Wrap
                text: page.isUpdate ? qsTr("Updates %1 from %2 to %3").arg(page.info.label)
                                      .arg(page.info.installed.versionName).arg(page.info.versionName) : ""
            }
            QQC2.Label {
                Kirigami.FormData.label: qsTr("Same signer:")
                visible: page.isUpdate
                text: page.info && page.info.verdict === "signer-mismatch" ? qsTr("No") : qsTr("Yes")
            }
            ColumnLayout {
                Kirigami.FormData.label: qsTr("Signed by:")
                spacing: 0
                Repeater {
                    model: page.info ? page.info.signers : []
                    QQC2.Label {
                        required property string modelData
                        text: page.fingerprint(modelData)
                        font.family: "monospace"
                        wrapMode: Text.WrapAnywhere
                        Layout.fillWidth: true
                        TapHandler { onTapped: page.showAllSigners = !page.showAllSigners }
                    }
                }
                QQC2.Label {
                    visible: page.info !== null && page.info.signers.length === 0
                    text: qsTr("Not signed")
                }
            }
            QQC2.Label {
                Kirigami.FormData.label: qsTr("Contents:")
                visible: page.info !== null && !!page.info.bundle
                text: page.bundleText()
                wrapMode: Text.Wrap
            }
            QQC2.Label {
                Kirigami.FormData.label: qsTr("Size:")
                text: page.info ? page.backend.formatSize(page.info.size) : ""
            }
        }

        Kirigami.InlineMessage {
            Layout.fillWidth: true
            type: Kirigami.MessageType.Warning
            visible: page.info !== null && page.info.playIntegrity
            text: qsTr("Play Integrity and SafetyNet checks in this app will fail.")
        }

        QQC2.ToolButton {
            visible: page.info !== null && page.info.permissions.length > 0
            text: page.info ? qsTr("Permissions it can ask for (%1)").arg(page.info.permissions.length) : ""
            icon.name: page.showPermissions ? "arrow-down" : "arrow-right"
            onClicked: page.showPermissions = !page.showPermissions
        }
        Repeater {
            model: page.showPermissions && page.info ? page.info.permissions : []
            QQC2.Label {
                required property string modelData
                Layout.leftMargin: Kirigami.Units.gridUnit
                Layout.fillWidth: true
                text: page.shortPermission(modelData)
                elide: Text.ElideRight
            }
        }

        RowLayout {
            Layout.alignment: Qt.AlignRight
            visible: !page.installed
            QQC2.Button {
                objectName: "androidInstallCancel"
                text: qsTr("Cancel")
                onClicked: page.navigation.closePage()
            }
            QQC2.Button {
                highlighted: true
                enabled: page.backend.packageActions && page.allowed && !page.installing
                text: !page.info ? qsTr("Install") : page.info.verdict === "update" ? qsTr("Update") : page.info.verdict === "reinstall" ? qsTr("Reinstall") : qsTr("Install")
                icon.name: "install"
                onClicked: {
                    page.installing = true
                    page.failure = ""
                    page.backend.install(page.path)
                }
            }
        }
        QQC2.BusyIndicator {
            Layout.alignment: Qt.AlignHCenter
            visible: page.installing
            running: visible
        }
        QQC2.Button {
            Layout.alignment: Qt.AlignRight
            visible: page.installed
            text: qsTr("Done")
            onClicked: page.navigation.closePage()
        }
    }
}
