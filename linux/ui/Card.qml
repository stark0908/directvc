import QtQuick

// A line of facts with a round sign.
Rectangle {
    id: card
    property string symbol
    property string title
    property string detail
    property bool plain: false
    height: 64
    radius: 24
    color: Look.colors.surface_soft
    border { width: 1; color: Look.colors.border }
    Rectangle {
        x: 14
        width: 36
        height: 36
        radius: card.plain ? 18 : 16
        anchors.verticalCenter: parent.verticalCenter
        color: card.plain ? Look.colors.on_color : Look.colors.positive
        border { width: card.plain ? 1 : 0; color: Look.colors.border }
        Icon { visible: card.plain; anchors.centerIn: parent; name: "status_wait"; color: Look.colors.text_secondary }
        Words { visible: !card.plain; anchors.centerIn: parent; text: card.symbol; color: Look.colors.on_color }
    }
    Column {
        anchors { left: parent.left; leftMargin: 62; right: parent.right; rightMargin: 14; verticalCenter: parent.verticalCenter }
        spacing: 2
        Words { kind: "status"; text: card.title }
        Words { kind: "caption"; text: card.detail; color: card.plain ? Look.colors.text_secondary : Look.colors.positive; font.family: card.plain ? "monospace" : Qt.application.font.family }
    }
}
