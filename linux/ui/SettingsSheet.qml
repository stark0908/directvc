import QtQuick

// Comes up from the bottom, as on the phone.
Item {
    id: root
    property bool open: false
    readonly property var facts: App.state
    readonly property bool inCall: facts.screen?.type === "InCall"
    /** From the first ring to the end of a call nothing here can be changed. */
    readonly property bool locked: facts.live === true
    readonly property var phones: facts.phones ?? []
    readonly property bool several: phones.length > 1
    signal askReset()
    signal askRemove(string key, string name)

    visible: open || sheet.shift < sheet.height
    onOpenChanged: {
        choices.open = false
        if (open) {
            address.text = facts.address ?? ""
            scroll.contentY = 0
            sheet.forceActiveFocus()
        }
    }
    onLockedChanged: if (!locked) address.text = facts.address ?? ""

    Rectangle {
        anchors.fill: parent
        color: Look.colors.backdrop
        opacity: 1 - sheet.shift / sheet.height
        TapHandler { enabled: root.open; gesturePolicy: TapHandler.ReleaseWithinBounds; onTapped: root.open = false }
        HoverHandler {} // what lies below must not react
        WheelHandler {}
    }

    Rectangle {
        id: sheet
        property real shift: root.open ? 0 : height
        Behavior on shift { enabled: !grip.active; NumberAnimation { duration: 280; easing.type: Easing.OutQuint } }
        width: Math.min(parent.width, 480)
        height: Math.min(parent.height - 24, content.height)
        anchors.horizontalCenter: parent.horizontalCenter
        y: parent.height - height + shift
        topLeftRadius: 24
        topRightRadius: 24
        color: Look.colors.on_color
        TapHandler { gesturePolicy: TapHandler.ReleaseWithinBounds }

        Flickable {
            id: scroll
            anchors.fill: parent
            contentHeight: content.height
            boundsBehavior: Flickable.StopAtBounds
            clip: true
            Column {
                id: content
                x: 24
                width: parent.width - 48
                topPadding: 16
                bottomPadding: 28

                Item {
                    width: parent.width
                    height: 80
                    DragHandler {
                        id: grip
                        target: null
                        xAxis.enabled: false
                        onActiveTranslationChanged: if (active) sheet.shift = Math.max(0, activeTranslation.y)
                        onActiveChanged: if (!active) {
                            const close = sheet.shift > sheet.height * 0.25 || centroid.velocity.y > 1000
                            sheet.shift = Qt.binding(() => root.open ? 0 : sheet.height)
                            if (close) root.open = false
                        }
                    }
                    Rectangle { width: 36; height: 4; radius: 2; anchors.horizontalCenter: parent.horizontalCenter; color: Look.colors.border }
                    Words { y: 28; kind: "title"; text: Look.words.settings }
                    Push {
                        anchors { right: parent.right; rightMargin: -8; top: parent.top; topMargin: 18 }
                        width: 48
                        height: 48
                        radius: 24
                        Accessible.name: Look.words.close
                        contentItem: Words { text: Look.words.label_; color: Look.colors.text_secondary; verticalAlignment: Text.AlignVCenter }
                        onClicked: root.open = false
                    }
                }

                // During a call
                Card {
                    visible: root.inCall
                    width: parent.width
                    symbol: "✓"
                    title: Look.words.in_call_with_user
                    detail: Look.words.direct_p2p_encrypted
                }
                Words { visible: root.locked; width: parent.width; topPadding: root.inCall ? 12 : 0; kind: "caption"; color: Look.colors.text_secondary
                    text: Look.words.network_address_pairing_settings_are_locked_during_active_call }

                // Otherwise
                Rectangle {
                    visible: !root.locked && root.several
                    width: parent.width
                    height: names.height + 8
                    radius: 24
                    color: Look.colors.surface_soft
                    border { width: 1; color: Look.colors.border }
                    Column {
                        id: names
                        y: 4
                        width: parent.width
                        Repeater {
                            model: root.several ? root.phones : []
                            Item {
                                id: row
                                required property var modelData
                                width: names.width
                                height: 48
                                Words { anchors { left: parent.left; leftMargin: 16; right: tools.left; verticalCenter: parent.verticalCenter }
                                    horizontalAlignment: Text.AlignLeft; kind: "status"; text: row.modelData.name; elide: Text.ElideRight; wrapMode: Text.NoWrap }
                                Row {
                                    id: tools
                                    visible: root.facts.canManage === true
                                    anchors { right: parent.right; rightMargin: 4 }
                                    TextButton { kind: "plain"; textKind: "status"; leftPadding: 12; rightPadding: 12; text: Look.words.rename
                                        Accessible.name: Look.say("rename_named", row.modelData.name)
                                        onClicked: { root.open = false; App.act("edit_name", { key: row.modelData.key }) } }
                                    TextButton { kind: "plain"; textKind: "status"; leftPadding: 12; rightPadding: 12; text: Look.words.remove; ink: Look.colors.danger
                                        Accessible.name: Look.say("remove_named", row.modelData.name)
                                        onClicked: root.askRemove(row.modelData.key, row.modelData.name) }
                                }
                            }
                        }
                    }
                }
                Card {
                    visible: !root.locked && !root.several
                    width: parent.width
                    title: root.facts.damaged ? Look.words.pairing_data_is_damaged : root.phones.length ? Look.words.paired_with_user : Look.words.unpaired
                    detail: root.phones.length ? Look.say("paired_key", root.phones[0].key.slice(0, 12) + "…") : Look.words.no_pinned_key
                    plain: true
                }
                Gap { visible: !root.locked && root.facts.canPair === true; height: 8 }
                TextButton { visible: !root.locked && root.facts.canPair === true; width: parent.width; kind: "secondary"; radius: 999; textKind: "status"; text: Look.words.pair_new_phone
                    onClicked: { root.open = false; App.act("start_pairing") } }
                Words { visible: !root.locked; topPadding: 16; bottomPadding: 6; kind: "caption"; color: Look.colors.text_secondary; text: Look.words.pairing_server_address }
                Field { id: address; visible: !root.locked; width: parent.width; height: 48; hint: Look.words.wss_ws; font { family: "monospace"; pixelSize: 13 }
                    onAccepted: saving.click() }
                Gap { visible: !root.locked; height: 8 }
                TextButton { id: saving; visible: !root.locked; width: parent.width; kind: "secondary"; radius: 999; textKind: "status"; text: Look.words.save_reconnect
                    onClicked: { root.open = false; App.act("address", { address: address.text }) } }
                Item {
                    readonly property bool needed: !root.locked && (root.phones.length > 0 || root.facts.damaged === true)
                    visible: needed
                    width: parent.width
                    height: 16 + 1 + 12 + 48
                    Rectangle { y: 16; width: parent.width; height: 1; color: Look.colors.border }
                    TextButton { y: 29; width: parent.width; kind: "outline"; radius: 999; textKind: "status"; ink: Look.colors.danger
                        text: root.several ? Look.words.reset_pairing_all : Look.words.reset_pairing
                        onClicked: App.act("ask_reset") }
                }

                Gap { height: 12 }
                Push {
                    width: parent.width
                    height: 52
                    radius: 24
                    fill: Look.colors.surface_soft
                    outline: Look.colors.border
                    text: Look.words.video_quality
                    onClicked: choices.open = !choices.open
                    contentItem: Item {
                        Words { anchors { left: parent.left; leftMargin: 16; verticalCenter: parent.verticalCenter } kind: "status"; text: Look.words.video_quality }
                        Words { anchors { right: light.left; rightMargin: 8; verticalCenter: parent.verticalCenter } kind: "caption"; text: root.facts.quality ?? "" }
                        Dot { id: light; width: 10; anchors { right: parent.right; rightMargin: 16; verticalCenter: parent.verticalCenter }
                            color: root.facts.advisory === "RED" ? Look.colors.danger : root.facts.advisory === "YELLOW" ? Look.colors.warning : Look.colors.positive }
                    }
                }
                Item {
                    id: choices
                    property bool open: false
                    width: parent.width
                    height: open ? 58 : 0
                    clip: true
                    opacity: open ? 1 : 0
                    enabled: open
                    Behavior on height { NumberAnimation { duration: 200; easing.type: Easing.OutCubic } }
                    Behavior on opacity { NumberAnimation { duration: 200 } }
                    Row {
                        y: 6
                        spacing: 8
                        Repeater {
                            model: ["SD", "HD", "FHD"]
                            TextButton {
                                required property string modelData
                                width: (choices.width - 16) / 3
                                height: 52
                                kind: root.facts.quality === modelData ? "success" : "secondary"
                                textKind: "caption"
                                text: modelData
                                onClicked: App.act("quality", { mode: modelData })
                            }
                        }
                    }
                }
                TextButton { width: parent.width; kind: "plain"; textKind: "caption"; text: Look.words.developer_diagnostics_2
                    onClicked: { root.open = false; App.act("diagnostics", { open: true }) } }
            }
        }
    }
}
