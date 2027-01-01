import QtQuick
import QtQuick.Templates as T

// What every button shares: it gives way when pressed and can be used from the keyboard.
T.Button {
    id: push
    property color fill: "transparent"
    property color outline: "transparent"
    property real radius: 16
    readonly property color shown: !enabled ? Look.colors.border : down ? Qt.darker(fill, 1.16) : hovered ? Qt.darker(fill, 1.06) : fill

    scale: down ? 0.96 : 1
    Behavior on scale { NumberAnimation { duration: 100; easing.type: Easing.OutQuad } }
    hoverEnabled: true
    focusPolicy: Qt.TabFocus
    Keys.onReturnPressed: click()
    Keys.onEnterPressed: click()
    HoverHandler { cursorShape: Qt.PointingHandCursor }

    background: Rectangle {
        radius: Math.min(push.radius, height / 2)
        color: push.fill.a === 0 ? Qt.alpha(Look.colors.text_primary, push.down ? 0.12 : push.hovered ? 0.06 : 0) : push.shown
        border.color: push.outline
        border.width: push.outline.a > 0 ? 1 : 0
        Rectangle {
            visible: push.visualFocus
            anchors { fill: parent; margins: -3 }
            radius: parent.radius + 3
            color: "transparent"
            border { width: 2; color: Look.colors.positive }
        }
    }
}
