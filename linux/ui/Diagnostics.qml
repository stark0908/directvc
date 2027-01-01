import QtQuick

// Live numbers of the call, beside the video. What they say and how healthy they are is decided in core.
Rectangle {
    id: root
    readonly property var page: App.state.diagnostics ?? null
    readonly property bool open: page !== null
    readonly property var tones: ({ PLAIN: Look.colors.on_color, QUIET: quiet, GOOD: Look.colors.dot_green, WARN: Look.colors.diag_warn, BAD: Look.colors.dot_red })
    readonly property color quiet: Qt.alpha(Look.colors.on_color, 0.62)
    function close() { App.act("diagnostics", { open: false }) }

    visible: open
    color: Look.colors.call_scrim
    HoverHandler { cursorShape: Qt.ArrowCursor }
    TapHandler { gesturePolicy: TapHandler.ReleaseWithinBounds } // not for what lies below

    Item {
        id: header
        width: parent.width
        height: 56
        Words { anchors { left: parent.left; leftMargin: 20; verticalCenter: parent.verticalCenter } kind: "status"; color: Look.colors.on_color; text: Look.words.diagnostics }
        Row {
            anchors { right: parent.right; rightMargin: 8; verticalCenter: parent.verticalCenter }
            TextButton { kind: "plain"; textKind: "status"; leftPadding: 12; rightPadding: 12; ink: Look.colors.on_color; text: Look.words.copy
                onClicked: { everything.selectAll(); everything.copy(); everything.deselect() } }
            TextButton { kind: "plain"; textKind: "status"; leftPadding: 12; rightPadding: 12; ink: Look.colors.on_color; text: Look.words.close; onClicked: root.close() }
        }
        TextEdit { id: everything; visible: false; text: root.page?.copy ?? "" }
    }
    Flickable {
        anchors { top: header.bottom; bottom: parent.bottom; left: parent.left; right: parent.right; leftMargin: 20; rightMargin: 20 }
        contentHeight: lines.height + 20
        boundsBehavior: Flickable.StopAtBounds
        clip: true
        Column {
            id: lines
            width: parent.width
            Words { kind: "caption"; color: root.quiet; text: root.page?.intro ?? "" }
            Flow {
                width: parent.width
                topPadding: 12
                spacing: 16
                Repeater {
                    model: root.page?.chips ?? []
                    Row {
                        required property var modelData
                        spacing: 6
                        Dot { anchors.verticalCenter: parent.verticalCenter; color: root.tones[modelData.tone] }
                        Words { kind: "caption"; color: Look.colors.on_color; text: modelData.text }
                    }
                }
            }
            Repeater {
                model: root.page?.sections ?? []
                Column {
                    id: section
                    required property var modelData
                    width: lines.width
                    topPadding: 18
                    spacing: 4
                    Words { kind: "caption"; font.bold: true; color: Qt.alpha(Look.colors.on_color, 0.5); text: section.modelData.title }
                    Repeater {
                        model: section.modelData.rows
                        Item {
                            id: row
                            required property var modelData
                            width: section.width
                            height: value.height
                            Words { kind: "caption"; color: root.quiet; text: row.modelData.label }
                            Words { id: value; x: 112; width: parent.width - x; horizontalAlignment: Text.AlignLeft; kind: "caption"; color: root.tones[row.modelData.tone]; text: row.modelData.value }
                        }
                    }
                }
            }
        }
    }
}
