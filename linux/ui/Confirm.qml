import QtQuick

// Asks before something that cannot be undone.
Item {
    id: root
    property string title
    property string message
    property string yes
    property var then: null
    property bool open: false

    function ask(title_, message_, yes_, then_) {
        title = title_; message = message_; yes = yes_; then = then_
        open = true
        no.forceActiveFocus()
    }

    visible: box.opacity > 0
    enabled: open

    Rectangle {
        anchors.fill: parent
        color: Look.colors.backdrop
        opacity: box.opacity
        TapHandler { enabled: root.open; gesturePolicy: TapHandler.ReleaseWithinBounds; onTapped: root.open = false }
        HoverHandler {}
        WheelHandler {}
    }
    Rectangle {
        id: box
        anchors.centerIn: parent
        width: Math.min(parent.width - 48, 380)
        height: content.height + 48
        radius: 24
        color: Look.colors.on_color
        opacity: root.open ? 1 : 0
        scale: root.open ? 1 : 0.96
        Behavior on opacity { NumberAnimation { duration: 180 } }
        Behavior on scale { NumberAnimation { duration: 180; easing.type: Easing.OutCubic } }
        TapHandler { gesturePolicy: TapHandler.ReleaseWithinBounds }
        Column {
            id: content
            x: 24
            y: 24
            width: parent.width - 48
            spacing: 12
            Words { width: parent.width; kind: "title"; text: root.title }
            Words { width: parent.width; kind: "status"; color: Look.colors.text_secondary; text: root.message }
            Gap { height: 4 }
            TextButton { width: parent.width; text: root.yes; fill: Look.colors.danger; onClicked: { root.open = false; root.then() } }
            TextButton { id: no; width: parent.width; kind: "secondary"; text: "Cancel"; onClicked: root.open = false }
        }
    }
}
