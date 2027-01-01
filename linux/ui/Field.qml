import QtQuick
import QtQuick.Templates as T

T.TextField {
    id: field
    property string hint
    implicitHeight: 52
    leftPadding: 16
    rightPadding: 16
    color: Look.colors.text_primary
    selectionColor: Look.colors.text_primary
    selectedTextColor: Look.colors.on_color
    font.pixelSize: 16
    verticalAlignment: TextInput.AlignVCenter
    selectByMouse: true
    Accessible.name: hint
    background: Rectangle {
        radius: 24
        color: Look.colors.surface_soft
        border { width: field.activeFocus ? 2 : 1; color: field.activeFocus ? Look.colors.text_primary : Look.colors.border }
        Text {
            visible: field.text === "" && field.preeditText === ""
            anchors { left: parent.left; leftMargin: field.leftPadding; verticalCenter: parent.verticalCenter }
            text: field.hint
            font: field.font
            color: Look.colors.text_secondary
        }
    }
}
