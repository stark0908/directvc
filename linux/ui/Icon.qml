import QtQuick
import QtQuick.Window

// One of the phone's icons.
Image {
    property string name
    property color color: Look.colors.text_primary
    width: 24
    height: 24
    sourceSize: Qt.size(Math.ceil(width * Screen.devicePixelRatio), Math.ceil(height * Screen.devicePixelRatio))
    smooth: true
    source: !Look.icons[name] ? "" : "data:image/svg+xml;utf8," + encodeURIComponent(
        `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill="${color}" d="${Look.icons[name]}"/></svg>`)
}
