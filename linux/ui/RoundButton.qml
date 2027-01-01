import QtQuick

// A round button with an icon. [name] is what it does, for screen readers and as a hint.
Push {
    id: button
    property string symbol
    property string name
    property color ink: Look.colors.text_primary
    property real turned: 0
    property bool hintAbove: true

    implicitWidth: 56
    implicitHeight: 56
    radius: 999
    fill: Look.colors.surface_soft
    Accessible.name: name
    contentItem: Item {
        Icon { anchors.centerIn: parent; name: button.symbol; color: button.ink; rotation: button.turned }
    }

    Rectangle {
        y: button.hintAbove ? -height - 10 : button.height + 6
        x: Math.max(8 - button.mapToItem(null, 0, 0).x, Math.min((button.width - width) / 2, (button.Window.width ?? 9999) - 8 - width - button.mapToItem(null, 0, 0).x))
        width: hint.implicitWidth + 20
        height: hint.implicitHeight + 10
        radius: 8
        color: Look.colors.text_primary
        opacity: wait.reached ? 1 : 0
        visible: opacity > 0
        Behavior on opacity { NumberAnimation { duration: 120 } }
        Words { id: hint; anchors.centerIn: parent; text: button.name; kind: "caption"; color: Look.colors.on_color; wrapMode: Text.NoWrap }
    }
    Timer {
        id: wait
        property bool reached: false
        interval: 500
        running: button.hovered && !button.down
        onTriggered: reached = true
        onRunningChanged: if (!running) reached = false
    }
}
