import QtQuick

// A text in the phone's sizes.
Text {
    property string kind: "body"
    readonly property var sizes: ({ display: 26, title: 21, body: 16, status: 14, caption: 13, timer: 16, code: 36 })

    color: Look.colors.text_primary
    font.pixelSize: sizes[kind]
    font.weight: ["display", "title", "code"].includes(kind) ? Font.DemiBold : ["status", "timer"].includes(kind) ? Font.Medium : Font.Normal
    font.features: ["timer", "code"].includes(kind) ? { "tnum": 1 } : ({})
    textFormat: Text.PlainText
    wrapMode: Text.Wrap
    horizontalAlignment: Text.AlignHCenter
}
