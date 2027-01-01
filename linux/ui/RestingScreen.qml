import QtQuick

// Every screen outside a running call. [describe] says what each one shows; the layout is the same for all.
Flickable {
    id: root
    readonly property var state_: App.state
    readonly property var screen: state_.screen ?? ({ type: "ConnectingToServer" })
    readonly property var shows: describe(screen)
    readonly property string type: screen.type
    readonly property alias nameField: input.text
    readonly property alias nameFocused: input.activeFocus
    function typeName() { input.forceActiveFocus() }

    contentHeight: Math.max(height, column.height + 104)
    boundsBehavior: Flickable.StopAtBounds
    clip: true

    function describe(s) {
        const pairing = (badge, title, message, more) => Object.assign({ badge: badge, title: title, message: message }, more)
        const waits = (title, message) => pairing("warning", title, message, { busy: true })
        const problem = (title, message, button, action, more) =>
            Object.assign({ warning: true, title: title, message: message, button: { text: button, does: action } }, more)
        const presence = { READY: "positive", BUSY: "warning", OFFLINE: "danger" }
        switch (s.type) {
        case "EnterAddress": return pairing("danger", "directvc_setup", "connect_with_user_using_hardware_accelerated_encrypted_p2p",
            { button: { text: "start_pairing", does: "start_pairing" } })
        case "PairingConnecting": return waits("connecting_to_server", "joining_the_pairing_room")
        case "WaitingForPeer": return waits("waiting_for_the_other_phone", "connected_to_server_open_the_app_on_the_other_phone_and_start_")
        case "ExchangingCodes": return waits("verifying_peer", "exchanging_verification_codes_with_the_other_phone")
        case "Confirming": return waits("waiting_for_peer_confirmation", "you_confirmed_the_code_the_other_phone_must_also_tap_match")
        case "PairingServerUnreachable": return waits("unable_to_connect_to_server", "check_the_server_address_and_your_connection_retrying")
        case "WindowClosed": return pairing("warning", "pairing_is_closed", "run_directvc_pair_on_the_server_then_tap_try_pairing_again",
            { button: { text: "try_pairing_again", does: "start_pairing" } })
        case "CompareCode": return pairing("warning", "verify_security_code", "ensure_this_8_digit_code_matches_the_code_on_user_s_phone",
            { code: s.code, matching: true })
        case "AwaitingApproval": {
            const known = /^[0-9]{8}$/.test(s.code)
            return pairing("warning", known ? "codes_matched" : "awaiting_server_approval",
                known ? "both_phones_confirmed_run_the_approval_command_on_your_server" : "this_device_has_a_pinned_peer_check_pending_pairing_on_the_ser",
                { command: known ? Look.say("approval_command", s.code) : "", removable: !!root.state_.phone,
                  progress: s.checking ? "checking_server_approval" : "awaiting_server_confirmation_directvc_approve",
                  button: { text: "check_server_approval", does: "check_approval" } })
        }
        case "PairingFailed": return problem("pairing_failed", s.reason, "try_pairing_again", "start_pairing")
        case "SaveFailed": return problem("pairing_couldn_t_be_saved", "retry_saving_before_continuing", "retry_saving", "retry_save")
        case "DamagedRecord": return problem("pairing_data_is_damaged", "confirm_your_screen_lock_to_reset_and_pair_again", "reset_and_pair_again", "ask_reset")
        case "ServerRejected": return problem("server_no_longer_recognises_this_device", "check_again_or_confirm_your_screen_lock_to_reset_pairing",
            "check_again", "reconnect", { removable: true })
        case "InternalError": return problem("pairing_couldn_t_continue", "an_internal_pairing_error_occurred_return_to_setup_to_recover", "back_to_setup", "leave_pairing")
        case "NamePhone": return { title: s.earlier ? "name_earlier" : "name_this_phone", message: "name_this_phone_detail", naming: true }
        case "ConnectingToServer": return waits("connecting_to_server", s.retry ? "server_unreachable_retrying_in_1_ss" : "")
        case "PhoneList": return { title: "phones", message: s.serverLost ? "server_unreachable_retrying_in_1_ss" : "phones_detail", list: s.phones }
        case "Standby": return pairing(presence[s.presence], s.waitsForNamed ? Look.say("waiting_for_named", s.name) : s.title, s.message,
            { call: s.canCall ? { text: s.action, does: "call" } : null })
        case "OutgoingCall": return pairing("positive", "calling_1_s", "waiting_for_1_s_to_accept")
        case "IncomingCall": return pairing("positive", "label_1_s_is_calling", "incoming_encrypted_1080p_video_call", { ringing: true })
        case "Connecting": return waits("connecting_to_peer", s.message)
        case "CallEnded": return pairing("danger", s.title, s.message, { duration: s.duration ?? "",
            call: { text: "call_again", does: "call_again", id: s.id }, button: { text: "done", does: "return", id: s.id, quiet: true } })
        case "Error": return problem(s.title, s.message, s.action, "error_action")
        }
        return { title: "", message: "" }
    }

    function run(button) { App.act(button.does, button.id ? { id: button.id } : {}) }

    // Two people can be named one after the other, without another screen in between.
    readonly property string naming: type === "NamePhone" ? screen.key : ""
    onNamingChanged: if (naming) {
        input.text = screen.name
        input.selectAll()
    }

    // A new screen fades in; one person's screen comes from the right and the list from the left.
    property string before: ""
    onTypeChanged: {
        const one = t => ["Standby", "AwaitingApproval", "ServerRejected"].includes(t)
        arrive.from = before === "PhoneList" && one(type) ? 24 : one(before) && type === "PhoneList" ? -24 : 0
        before = type
        contentY = 0
        arrive.restart()
        appear.restart()
    }
    NumberAnimation { id: appear; target: column; property: "opacity"; from: 0; to: 1; duration: 180 }
    NumberAnimation { id: arrive; target: shift; property: "x"; to: 0; duration: 220; easing.type: Easing.OutCubic }

    Column {
        id: column
        width: Math.min(root.width - 48, 400)
        x: (root.width - width) / 2
        y: Math.max(80, (root.contentHeight - height) / 2)
        transform: Translate { id: shift }

        Item {
            visible: !!root.shows.badge
            width: 104
            height: 128
            anchors.horizontalCenter: parent.horizontalCenter
            Rectangle {
                width: 104; height: 104; radius: 52
                color: Look.colors.on_color
                border { width: 1; color: Look.colors.border }
                Icon { width: 48; height: 48; anchors.centerIn: parent; name: "status_wait"; color: Look.colors.text_secondary }
                Spinner { anchors.fill: parent; visible: !!root.shows.busy }
                Dot {
                    width: 18
                    anchors { right: parent.right; bottom: parent.bottom; margins: 4 }
                    color: Look.colors[root.shows.badge ?? "danger"]
                    border { width: 3; color: Look.colors.on_color }
                }
            }
        }
        Item {
            visible: !!root.shows.warning
            width: parent.width
            height: 72
            Rectangle {
                width: 48; height: 48; radius: 24
                anchors.horizontalCenter: parent.horizontalCenter
                color: "transparent"
                border { width: 3; color: Look.colors.text_primary }
                Words { anchors.centerIn: parent; text: "!"; kind: "display" }
                Accessible.name: Look.words.status_icon
            }
        }
        Words { visible: text !== ""; width: parent.width; kind: "title"; color: Look.colors.text_secondary; text: root.state_.phone ?? ""; bottomPadding: 8 }
        Words {
            id: title
            width: parent.width
            kind: "display"
            text: Look.say(root.shows.title)
            TapHandler { enabled: root.type === "Standby"; onTapped: App.act("dismiss") }
        }
        Words {
            id: message
            visible: text !== "" && text !== title.text
            width: parent.width
            topPadding: 8
            lineHeight: 1.15
            color: Look.colors.text_secondary
            text: Look.say(root.shows.message ?? "")
        }
        Item {
            visible: !!root.shows.duration
            width: parent.width
            height: 16 + badge.height
            Rectangle {
                id: badge
                y: 16
                anchors.horizontalCenter: parent.horizontalCenter
                width: lasted.implicitWidth + 32
                height: lasted.implicitHeight + 12
                radius: height / 2
                color: Look.colors.surface_soft
                border { width: 1; color: Look.colors.border }
                Words { id: lasted; anchors.centerIn: parent; kind: "caption"; text: Look.say("call_duration", root.shows.duration ?? "") }
            }
        }

        Column {
            visible: !!root.shows.list
            width: parent.width
            topPadding: 24
            spacing: 12
            Repeater {
                model: root.shows.list ?? []
                Push {
                    id: row
                    required property var modelData
                    readonly property var status: ({
                        READY: ["dot_green", "phone_ready", "status_ready"], BUSY: ["diag_warn", "phone_busy", "on_another_call"],
                        OFFLINE: ["dot_red", "phone_offline", "status_not_available"], WAITING: ["dot_grey", "phone_waiting", "awaiting_server_approval"]
                    })[modelData.status]
                    width: parent.width
                    height: 64
                    radius: 24
                    fill: Look.colors.surface_soft
                    outline: Look.colors.border
                    leftPadding: 20
                    rightPadding: 20
                    Accessible.name: Look.say(status[1], modelData.name)
                    onClicked: App.act("open", { key: modelData.key })
                    contentItem: Item {
                        Column {
                            anchors { left: parent.left; right: light.left; rightMargin: 12; verticalCenter: parent.verticalCenter }
                            spacing: 2
                            Words { width: parent.width; horizontalAlignment: Text.AlignLeft; text: row.modelData.name; elide: Text.ElideRight; wrapMode: Text.NoWrap }
                            Words { width: parent.width; horizontalAlignment: Text.AlignLeft; kind: "caption"; color: Look.colors.text_secondary; text: Look.say(row.status[2]) }
                        }
                        Dot { id: light; width: 12; anchors { right: parent.right; verticalCenter: parent.verticalCenter } color: Look.colors[row.status[0]] }
                    }
                }
            }
        }

        Item {
            visible: !!root.shows.naming
            width: parent.width
            height: 76
            Field { id: input; y: 24; width: parent.width; maximumLength: 24; hint: Look.words.phone_name; onAccepted: save.click() }
        }
        Words { visible: !!root.shows.code; width: parent.width; topPadding: 24; kind: "code"; text: (root.shows.code ?? "").replace(/^(\d{4})(\d{4})$/, "$1  $2") }
        Words { visible: !!root.shows.matching; width: parent.width; topPadding: 8; kind: "caption"; color: Look.colors.text_secondary
            text: Look.words.confirm_this_code_matches_the_code_on_user_s_device }

        Column {
            visible: !!root.shows.matching
            width: parent.width
            topPadding: 24
            spacing: 12
            TextButton { width: parent.width; kind: "success"; text: Look.words.match; onClicked: App.act("match", { id: root.screen.id }) }
            TextButton { width: parent.width; kind: "secondary"; ink: Look.colors.danger; text: Look.words.reject; onClicked: App.act("reject", { id: root.screen.id }) }
        }
        Item {
            visible: !!root.shows.command
            width: parent.width
            height: card.height + 24
            Rectangle {
                id: card
                y: 24
                width: parent.width
                height: 48 + 32
                radius: 24
                color: Look.colors.text_primary
                TextEdit {
                    id: command
                    anchors { left: parent.left; leftMargin: 20; right: copy.left; rightMargin: 12; verticalCenter: parent.verticalCenter }
                    text: root.shows.command ?? ""
                    readOnly: true
                    selectByMouse: true
                    wrapMode: TextEdit.Wrap
                    color: Look.colors.on_color
                    font { family: "monospace"; pixelSize: 16 }
                }
                TextButton {
                    id: copy
                    anchors { right: parent.right; rightMargin: 16; verticalCenter: parent.verticalCenter }
                    kind: "secondary"
                    textKind: "caption"
                    text: Look.words.copy
                    onClicked: { command.selectAll(); command.copy(); command.deselect() }
                }
            }
        }
        Words { visible: !!root.shows.progress; width: parent.width; topPadding: 12; kind: "caption"; color: Look.colors.text_secondary; text: Look.say(root.shows.progress ?? "") }

        Column {
            visible: !!(root.shows.call || root.shows.button || root.shows.naming || root.shows.removable)
            width: parent.width
            topPadding: 24
            spacing: 12
            TextButton { visible: !!root.shows.call; width: parent.width; kind: "success"; symbol: "call_start"
                text: Look.say(root.shows.call?.text ?? ""); onClicked: root.run(root.shows.call) }
            TextButton { visible: !!root.shows.button; width: parent.width; kind: root.shows.button?.quiet ? "secondary" : "primary"
                text: Look.say(root.shows.button?.text ?? ""); onClicked: root.run(root.shows.button) }
            TextButton { id: save; visible: !!root.shows.naming; width: parent.width; enabled: input.text.trim() !== ""
                text: Look.words.save_name; onClicked: App.act("rename", { key: root.screen.key, name: input.text }) }
            TextButton { visible: !!root.shows.removable; anchors.horizontalCenter: parent.horizontalCenter; kind: "secondary"; textKind: "status"
                text: Look.words.remove_phone; onClicked: root.askRemove(root.state_.viewed ?? root.state_.phones[0]?.key, root.state_.phone ?? "") }
        }

        Item {
            visible: root.state_.canCancel === true
            width: parent.width
            height: 88
            RoundButton { y: 32; anchors.horizontalCenter: parent.horizontalCenter; symbol: "call_end"; name: Look.words.end_call
                fill: Look.colors.danger; ink: Look.colors.on_color; onClicked: App.act("cancel", { id: root.screen.id ?? root.state_.callId }) }
        }
        Item {
            visible: !!root.shows.ringing
            width: parent.width
            height: 88
            Row {
                y: 32
                anchors.horizontalCenter: parent.horizontalCenter
                spacing: 44
                RoundButton { symbol: "call_end"; name: Look.words.decline_call; fill: Look.colors.danger; ink: Look.colors.on_color
                    onClicked: App.act("decline", { id: root.screen.id }) }
                RoundButton { symbol: "call_end"; turned: 135; name: Look.words.accept_call; fill: Look.colors.positive; ink: Look.colors.on_color
                    onClicked: App.act("accept", { id: root.screen.id }) }
            }
        }
    }

    signal askRemove(string key, string name)
}
