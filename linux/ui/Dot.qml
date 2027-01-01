import QtQuick

Rectangle {
    width: 8
    height: width
    radius: width / 2
    Behavior on color { ColorAnimation { duration: 180 } }
}
