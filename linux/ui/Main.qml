import QtQuick
import QtQuick.Window

Window {
    id: window
    readonly property var facts: App.state
    readonly property bool inCall: facts.screen?.type === "InCall"
    readonly property bool chrome: !inCall || call.chrome
    readonly property color ink: inCall ? Look.colors.on_color : Look.colors.text_primary
    property alias settingsOpen: sheet.open
    readonly property alias swapped: call.swapped
    readonly property alias controlsShown: call.chrome
    readonly property alias previewX: call.previewX
    readonly property alias diagnosticsOpen: diagnostics.open
    readonly property alias nameField: resting.nameField
    readonly property alias nameFocused: resting.nameFocused
    readonly property bool ringing: facts.screen?.type === "IncomingCall"
    onRingingChanged: if (ringing) { confirm.open = false; sheet.open = false; diagnostics.close() } // they would cover the answer button
    onInCallChanged: if (!inCall) diagnostics.close() // its numbers are over, and it would cover what comes next
    property int calmVisibility: Window.Windowed

    width: 960
    height: 640
    minimumWidth: 360
    minimumHeight: 360
    visible: true
    title: Look.words.app_name
    color: inCall ? Look.colors.call_surface : Look.colors.canvas

    function toggleFullScreen() {
        if (visibility === Window.FullScreen) {
            visibility = calmVisibility
        } else {
            calmVisibility = visibility
            visibility = Window.FullScreen
        }
    }

    /** The window takes the shape of the video and keeps about its size. Only ever on request. */
    function fitToVideo() {
        const video = call.videoSize
        if (video.width <= 0)
            return
        const most = Math.min(Screen.desktopAvailableWidth * 0.95 / video.width, Screen.desktopAvailableHeight * 0.9 / video.height)
        const least = Math.max(minimumWidth / video.width, minimumHeight / video.height)
        const scale = Math.min(most, Math.max(least, Math.sqrt(width * height / (video.width * video.height))))
        visibility = Window.Windowed
        width = Math.round(video.width * scale)
        height = Math.round(video.height * scale)
    }

    function askRemove(key, name) {
        confirm.ask("Remove " + (facts.phones.length > 1 && name ? name : "this person") + "?",
            "This can’t be undone. To call each other again, you must pair again.", Look.words.remove, () => { sheet.open = false; App.act("remove", { key: key }) })
    }

    // What held the keyboard is gone or switched off; without this Esc would do nothing from then on.
    onActiveFocusItemChanged: if (!activeFocusItem || activeFocusItem === contentItem) Qt.callLater(giveKeyboard)

    /** To the name that is asked for, or to the window itself, which knows what Esc means. */
    function giveKeyboard() {
        if (confirm.open)
            return
        if (resting.naming && !inCall && !sheet.open)
            resting.typeName()
        else
            stage.forceActiveFocus()
    }

    Item {
        id: stage
        anchors.fill: parent
        focus: true
        Keys.onEscapePressed: {
            if (confirm.open) confirm.open = false
            else if (sheet.open) sheet.open = false
            else if (diagnostics.open) diagnostics.close()
            else if (window.visibility === Window.FullScreen) window.toggleFullScreen()
            else if (window.facts.back) App.act(window.facts.back)
        }

        RestingScreen { id: resting; anchors.fill: parent; visible: !window.inCall; enabled: visible; onNamingChanged: if (!sheet.open) window.giveKeyboard(); onAskRemove: (key, name) => window.askRemove(key, name) }
        CallScreen {
            id: call
            anchors.fill: parent
            visible: window.inCall
            enabled: visible
            held: sheet.open || diagnostics.open
            opacity: window.inCall ? 1 : 0
            Behavior on opacity { NumberAnimation { duration: 180 } }
            TapHandler { onDoubleTapped: window.toggleFullScreen() }
        }

        Row {
            x: 8
            height: 48
            spacing: 0
            opacity: window.chrome ? 1 : 0
            visible: opacity > 0
            Behavior on opacity { NumberAnimation { duration: 220 } }
            RoundButton {
                visible: !!window.facts.back
                width: 48
                height: 48
                fill: "transparent"
                name: "Back"
                hintAbove: false
                contentItem: Item {
                    Words { anchors.centerIn: parent; anchors.verticalCenterOffset: -2; text: "‹"; kind: "display"; color: window.ink }
                }
                onClicked: App.act(window.facts.back)
            }
            Row {
                leftPadding: 12
                spacing: 8
                Dot { y: 20; color: window.facts.server ? Look.colors.dot_green : Look.colors.dot_red }
                Dot {
                    y: 20
                    visible: window.facts.screen?.type !== "PhoneList" // each row has its own
                    color: window.facts.peer === "READY" ? Look.colors.dot_green : window.facts.peer === "BUSY" ? Look.colors.diag_warn : Look.colors.dot_red
                }
            }
        }
        Row {
            anchors { right: parent.right; rightMargin: 12 }
            opacity: window.chrome ? 1 : 0
            visible: opacity > 0
            Behavior on opacity { NumberAnimation { duration: 220 } }
            RoundButton {
                visible: window.inCall && window.visibility !== Window.FullScreen && call.videoSize.width > 0
                width: 48
                height: 48
                fill: "transparent"
                hintAbove: false
                name: "Fit window to video"
                contentItem: Item {
                    Rectangle { anchors.centerIn: parent; width: 20; height: 14; radius: 3; color: "transparent"; border { width: 2; color: window.ink } }
                }
                onClicked: window.fitToVideo()
            }
            RoundButton { width: 48; height: 48; fill: "transparent"; hintAbove: false; symbol: "settings"; ink: window.ink; name: Look.words.settings; onClicked: sheet.open = true }
        }

        Diagnostics { // between the top row and the call buttons, which stay usable
            id: diagnostics
            y: 48
            width: Math.min(parent.width, 420)
            height: parent.height - y - (window.inCall ? 108 : 0)
        }
        SettingsSheet {
            id: sheet
            anchors.fill: parent
            onOpenChanged: if (!open) window.giveKeyboard() // hidden things keep the keyboard otherwise
            onAskRemove: (key, name) => window.askRemove(key, name)
        }
        Confirm { id: confirm; anchors.fill: parent }

        Rectangle {
            id: toast
            property alias text: said.text
            anchors { bottom: parent.bottom; bottomMargin: window.inCall ? 116 : 32; horizontalCenter: parent.horizontalCenter }
            width: Math.min(said.implicitWidth, window.width - 96) + 32
            height: said.height + 20
            radius: 16
            color: Look.colors.text_primary
            opacity: shown.running ? 1 : 0
            visible: opacity > 0
            Behavior on opacity { NumberAnimation { duration: 180 } }
            Words { id: said; anchors.centerIn: parent; width: parent.width - 32; kind: "status"; color: Look.colors.on_color }
            Timer { id: shown; interval: 3500 }
        }
    }

    Connections {
        target: App
        function onNotice(text) { toast.text = text; shown.restart() }
        function onAsked(what) {
            if (what === "reset") {
                confirm.ask("Reset pairing with everyone?", "This can’t be undone. To call again, each person must remove you and pair with you again.",
                    Look.words.reset_pairing, () => { sheet.open = false; App.act("reset") })
            } else if (what === "settings") {
                sheet.open = true
            } else if (what === "close") {
                window.close()
            }
        }
    }
}
