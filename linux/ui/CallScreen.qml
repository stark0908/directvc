import QtQuick

// A running call. The other side's video fills the window, always whole; the own one sits in a corner.
Item {
    id: root
    readonly property var screen: App.state.screen ?? ({})
    readonly property bool active: screen.type === "InCall"
    /** The size that shows the big video without empty edges. */
    readonly property size videoSize: (swapped ? App.localVideo : App.remoteVideo).size
    readonly property alias previewX: preview.x
    property bool swapped: false
    property bool chrome: true
    property bool held: false // while settings or diagnostics are open
    property bool clickedAway: false // the controls, by a click at [clickedAt]
    property point clickedAt

    readonly property string covered: !active ? "" : screen.peerOnHold ? "call_on_hold" : screen.peerCameraOff ? "camera_off"
        : screen.peerVideoPaused ? "peer_s_video_paused" : ""
    readonly property bool canPreview: active && screen.video && !screen.cameraOff
    readonly property var notes: {
        if (!active)
            return []
        const all = [...(screen.notes ?? [])]
        if (screen.reconnecting) all.unshift(Look.words.reconnecting)
        if (screen.sharing) all.push(Look.words.sharing_screen)
        return all
    }

    onActiveChanged: { swapped = false; wake() }
    onCanPreviewChanged: if (!canPreview) swapped = false
    onHeldChanged: wake()

    function wake() {
        chrome = true
        clickedAway = false
        if (active && !held) idle.restart()
        else idle.stop()
    }
    /** A click on the video: away with the controls at once, or back. */
    function toggleChrome() {
        if (!chrome || held || dock.hovered)
            return wake()
        idle.stop()
        clickedAway = true
        clickedAt = pointer.point.position
        chrome = false
    }
    Timer { id: idle; interval: 5000; onTriggered: root.chrome = dock.hovered }

    HoverHandler {
        id: pointer
        property point last
        cursorShape: root.chrome ? Qt.ArrowCursor : Qt.BlankCursor
        onPointChanged: {
            if (point.position === last)
                return
            last = point.position
            // A hand is never quite still after a click.
            if (!root.clickedAway || Math.hypot(last.x - root.clickedAt.x, last.y - root.clickedAt.y) > 24)
                root.wake()
        }
    }
    TapHandler { onTapped: root.toggleChrome() }

    Rectangle { anchors.fill: parent; color: Look.colors.call_surface }
    VideoView {
        anchors.fill: parent
        visible: root.screen.video !== false
        feed: root.active ? (root.swapped ? App.localVideo : App.remoteVideo) : null
        mirrored: root.swapped && !root.screen.sharing
        frozen: !root.swapped && root.covered !== ""
    }
    Cover { anchors.fill: parent; visible: !root.swapped && root.covered !== ""; text: Look.say(root.covered) }

    Item {
        id: preview
        readonly property size shape: (root.swapped ? App.remoteVideo : App.localVideo).size
        readonly property real fit: shape.width > 0 ? Math.min(Math.min(240, root.width * 0.3) / shape.width, Math.min(178, root.height * 0.32) / shape.height) : 0
        // The corner it belongs to; dragging moves it to the one it is thrown at.
        property bool atLeft: false
        property bool atBottom: false
        readonly property real restX: atLeft ? 16 : root.width - width - 16
        readonly property real restY: atBottom ? root.height - height - (root.chrome ? 110 : 16) : root.chrome || root.notes.length > 0 ? Math.max(60, pill.y + pill.height + 12) : 16

        visible: root.canPreview && fit > 0
        width: Math.round(shape.width * fit)
        height: Math.round(shape.height * fit)
        x: drag.active ? x : restX
        y: drag.active ? y : restY
        Behavior on x { enabled: !drag.active && preview.visible; SpringAnimation { spring: 5; damping: 0.45; epsilon: 0.25 } }
        Behavior on y { enabled: !drag.active && preview.visible; SpringAnimation { spring: 5; damping: 0.45; epsilon: 0.25 } }

        Rectangle { anchors.fill: parent; color: Look.colors.call_surface }
        VideoView {
            anchors.fill: parent
            feed: preview.visible ? (root.swapped ? App.remoteVideo : App.localVideo) : null
            mirrored: !root.swapped && !root.screen.sharing // only here; the other side sees it the right way round
            frozen: root.swapped && root.covered !== ""
        }
        Cover { anchors.fill: parent; small: true; visible: root.swapped && root.covered !== ""; text: Look.say(root.covered) }
        Rectangle { anchors.fill: parent; color: "transparent"; border { width: 1; color: Look.colors.ripple_light } }
        HoverHandler { cursorShape: Qt.PointingHandCursor }
        TapHandler { gesturePolicy: TapHandler.ReleaseWithinBounds; onTapped: root.swapped = !root.swapped } // not a double click on the window too
        DragHandler {
            id: drag
            xAxis { minimum: 0; maximum: root.width - preview.width }
            yAxis { minimum: 0; maximum: root.height - preview.height }
            onActiveChanged: if (!active) {
                const speed = centroid.velocity
                preview.atLeft = preview.x + speed.x * 0.15 + preview.width / 2 < root.width / 2
                preview.atBottom = preview.y + speed.y * 0.15 + preview.height / 2 > root.height / 2
                preview.x = Qt.binding(() => preview.restX)
                preview.y = Qt.binding(() => preview.restY)
            }
        }
    }

    Rectangle {
        id: pill
        y: 6
        anchors.horizontalCenter: parent.horizontalCenter
        width: Math.max(top.width, lines.visible ? lines.width : 0) + 28
        height: column.height + (lines.visible ? 8 : 0)
        radius: 16
        color: Look.colors.call_scrim
        opacity: root.active && (root.chrome || root.notes.length > 0 || root.screen.peerMicMuted) ? 1 : 0
        visible: opacity > 0
        Behavior on opacity { NumberAnimation { duration: 220 } }
        Column {
            id: column
            anchors.horizontalCenter: parent.horizontalCenter
            Row {
                id: top
                height: 36
                spacing: 8
                anchors.horizontalCenter: parent.horizontalCenter
                Words { visible: root.chrome; height: 36; verticalAlignment: Text.AlignVCenter; kind: "timer"; color: Look.colors.on_color; text: App.state.time ?? "" }
                Icon { visible: root.screen.peerMicMuted === true; width: 20; height: 20; y: 8; name: "mic_off"; color: Look.colors.on_color; Accessible.name: Look.words.peer_microphone_muted }
                Spinner { visible: root.screen.reconnecting === true; width: 18; height: 18; y: 9; line: 2; color: Look.colors.on_color }
            }
            Words { id: lines; visible: root.notes.length > 0; width: Math.min(implicitWidth, root.width - 260); kind: "caption"; color: Look.colors.on_color; text: root.notes.join("\n") }
        }
    }

    Rectangle {
        id: dock
        readonly property bool hovered: over.hovered
        anchors { bottom: parent.bottom; bottomMargin: 24; horizontalCenter: parent.horizontalCenter }
        width: buttons.width + 16
        height: buttons.height + 16
        radius: height / 2
        color: Look.colors.call_scrim
        border { width: 1; color: Look.colors.ripple_light }
        opacity: root.chrome ? 1 : 0
        visible: opacity > 0
        Behavior on opacity { NumberAnimation { duration: 220 } }
        HoverHandler { id: over }
        Row {
            id: buttons
            anchors.centerIn: parent
            spacing: 8
            RoundButton {
                readonly property bool off: root.screen.micMuted === true
                symbol: off ? "mic_off" : "mic_on"
                name: off ? Look.words.unmute_audio : Look.words.mute_audio
                fill: off ? Look.colors.call_off : Look.colors.surface_soft
                ink: off ? Look.colors.on_color : Look.colors.text_primary
                onClicked: App.act("mic")
            }
            RoundButton {
                readonly property bool off: root.screen.cameraOff === true
                symbol: off ? "camera_off" : "camera_on"
                name: off ? Look.words.turn_on_camera : Look.words.toggle_video
                fill: off ? Look.colors.call_off : Look.colors.surface_soft
                ink: off ? Look.colors.on_color : Look.colors.text_primary
                onClicked: App.act("camera")
            }
            RoundButton {
                readonly property bool on: root.screen.sharing === true
                symbol: "screen_share"
                name: on ? "Stop sharing" : Look.words.share_screen
                fill: on ? Look.colors.positive : Look.colors.surface_soft
                ink: on ? Look.colors.on_color : Look.colors.text_primary
                onClicked: App.act("share")
            }
            RoundButton { symbol: "switch_camera"; name: Look.words.switch_camera; onClicked: App.act("next_camera") }
            RoundButton { symbol: "call_end"; name: Look.words.end_call; fill: Look.colors.danger; ink: Look.colors.on_color
                onClicked: App.act("cancel", { id: App.state.callId }) }
        }
    }
}
