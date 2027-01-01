import QtQuick

// kind: primary, success, secondary, outline or plain.
Push {
    id: button
    property string kind: "primary"
    property string symbol: ""
    property string textKind: "body"
    property color ink: kind === "primary" || kind === "success" ? Look.colors.on_color : Look.colors.text_primary

    fill: kind === "primary" ? Look.colors.text_primary : kind === "success" ? Look.colors.positive : kind === "secondary" ? Look.colors.surface_soft : "transparent"
    outline: kind === "outline" ? ink : "transparent"
    implicitHeight: kind === "primary" || kind === "success" ? 52 : 48
    implicitWidth: label.implicitWidth + leftPadding + rightPadding
    leftPadding: 24
    rightPadding: 24

    contentItem: Item {
        implicitWidth: label.implicitWidth
        Words {
            id: label
            anchors.fill: parent
            text: button.text
            kind: button.textKind
            color: button.enabled ? button.ink : Look.colors.text_secondary
            verticalAlignment: Text.AlignVCenter
            elide: Text.ElideRight
            wrapMode: Text.NoWrap
        }
        Icon {
            visible: button.symbol !== ""
            name: button.symbol
            color: button.ink
            anchors { left: parent.left; leftMargin: 8; verticalCenter: parent.verticalCenter }
        }
    }
}
