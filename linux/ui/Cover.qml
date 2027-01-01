import QtQuick

// Lies over the other side's last picture while no new ones come.
Rectangle {
    id: cover
    property string text
    property bool small: false
    color: Qt.alpha(Look.colors.call_surface, 0.55)
    Column {
        anchors.centerIn: parent
        spacing: cover.small ? 8 : 16
        Rectangle {
            width: cover.small ? 48 : 104
            height: width
            radius: width / 2
            anchors.horizontalCenter: parent.horizontalCenter
            color: Look.colors.call_surface
            border { width: 1; color: Look.colors.ripple_light }
            Icon { width: cover.small ? 24 : 48; height: width; anchors.centerIn: parent; name: "status_wait"; color: Look.colors.on_color }
        }
        Words { width: cover.width - 16; kind: cover.small ? "caption" : "title"; color: Look.colors.on_color; text: cover.text }
    }
}
