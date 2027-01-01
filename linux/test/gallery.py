#!/usr/bin/env python3
"""Saves a picture of every screen: gallery.py BUILD_FOLDER OUTPUT_FOLDER. Uses a hidden desktop of its own (kwin_wayland)."""
import json
import os
import subprocess
import sys
import tempfile
import time

from hidden_desktop import HiddenDesktop

HEIGHTS = {"wide": (960, 640), "narrow": (420, 760)}
PHONES = [{"key": "MFkwEwYHKoZIzj0C%d" % n, "name": name, "approved": True} for n, name in enumerate(["Bea", "Cal at home", "Person 3", "A name of 24 characters"])]
BASE = {"server": True, "peer": "READY", "advisory": "GREEN", "address": "wss://example.org/ws", "quality": "HD", "canManage": True, "canPair": True,
        "phones": PHONES[:1], "live": False, "damaged": False, "callId": None}
CALL = {"type": "InCall", "video": True, "reconnecting": False, "micMuted": False, "cameraOff": False, "sharing": False, "peerCameraOff": False,
        "peerMicMuted": False, "peerVideoPaused": False, "peerOnHold": False, "notes": []}
READY = {"type": "Standby", "title": "ready_to_call", "message": "ready_for_call", "presence": "READY", "action": "start_call", "canCall": True, "waitsForNamed": False}
SCREENS = {
    "enter_address": ({"type": "EnterAddress"}, {"phones": [], "peer": "OFFLINE", "server": False}),
    "waiting_for_peer": ({"type": "WaitingForPeer"}, {"back": "leave_pairing"}),
    "compare_code": ({"type": "CompareCode", "code": "12345678", "id": "1"}, {"back": "leave_pairing"}),
    "awaiting_approval": ({"type": "AwaitingApproval", "code": "12345678", "checking": False}, {"phone": "Bea", "back": "back"}),
    "pairing_failed": ({"type": "PairingFailed", "reason": "codes_mismatch"}, {}),
    "damaged": ({"type": "DamagedRecord"}, {}),
    "name_phone": ({"type": "NamePhone", "key": "k", "name": "Person 2", "earlier": False}, {"back": "idle"}),
    "connecting_to_server": ({"type": "ConnectingToServer", "retry": True}, {"server": False, "peer": "OFFLINE"}),
    "phone_list": ({"type": "PhoneList", "serverLost": False, "phones": [{**p, "status": s} for p, s in zip(PHONES, ["READY", "BUSY", "OFFLINE", "WAITING"])]}, {"phones": PHONES}),
    "standby": (READY, {}),
    "standby_named": (READY, {"phone": "Bea", "back": "back"}),
    "standby_waiting": ({**READY, "title": "waiting_for_person", "message": "waiting_app_open", "presence": "OFFLINE", "canCall": False}, {"peer": "OFFLINE"}),
    "outgoing": ({"type": "OutgoingCall", "id": "1"}, {"canCancel": True, "live": True}),
    "incoming": ({"type": "IncomingCall", "id": "1"}, {"live": True, "phone": "Bea"}),
    "connecting": ({"type": "Connecting", "message": "connecting_to_peer"}, {"canCancel": True, "live": True, "callId": "1"}),
    "call_ended": ({"type": "CallEnded", "title": "call_ended", "message": "other_ended_call", "duration": "01:23", "id": "1"}, {}),
    "error": ({"type": "Error", "title": "Check the server address", "message": "It should start with wss://", "action": "Back"}, {}),
    "in_call": (CALL, {"live": True, "time": "01:23", "callId": "1"}),
    "in_call_notes": ({**CALL, "reconnecting": True, "micMuted": True, "cameraOff": True, "peerCameraOff": True, "peerMicMuted": True,
                       "notes": ["Video paused – weak network"]}, {"live": True, "time": "01:23", "callId": "1"}),
    "settings": (READY, {"open": True}),
    "settings_people": (READY, {"open": True, "phones": PHONES}),
    "settings_calling": ({"type": "OutgoingCall", "id": "1"}, {"open": True, "live": True, "canCancel": True}),
    "settings_call": (CALL, {"open": True, "live": True, "time": "01:23", "callId": "1"}),
}


def main():
    build, out = (os.path.abspath(path) for path in sys.argv[1:3])
    os.makedirs(out, exist_ok=True)
    with tempfile.TemporaryDirectory() as folder, open(f"{out}/log.txt", "w") as log:
        hidden = HiddenDesktop(folder, log)
        try:
            pictures(build, out, folder, hidden, log)
        finally:
            hidden.close()
    print(len(SCREENS) * len(HEIGHTS), "pictures in", out)


def pictures(build, out, folder, hidden, log):
    app = subprocess.Popen([f"{build}/reminder", "--script", "--window"], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=log, text=True,
                           env={**hidden.environment, "DIRECTVC_TEST_FOLDER": folder, "DIRECTVC_TEST_FAKE_DEVICES": "1"})
    try:
        def tell(text):
            app.stdin.write(text + "\n")
            app.stdin.flush()
        time.sleep(2)
        # Naming two people in a row: the second question brings its own name.
        for key, name in (("a", "Person 2"), ("b", "Person 1")):
            tell("#state " + json.dumps({**BASE, "screen": {"type": "NamePhone", "key": key, "name": name, "earlier": key == "b"}}))
            tell("#ask nameField")
            while not (line := app.stdout.readline()).startswith("VALUE"):
                if not line:
                    sys.exit(f"The app ended; see {out}/log.txt")
            if line.strip() != f"VALUE {name}":
                sys.exit(f"The name to change is {line.strip()!r}, not {name}")
        # Someone who types in settings keeps the keyboard when the question arrives behind them.
        def focused():
            time.sleep(0.5)
            tell("#ask nameFocused")
            while not (line := app.stdout.readline()).startswith("VALUE"):
                if not line:
                    sys.exit(f"The app ended; see {out}/log.txt")
            return line.strip() == "VALUE true"
        tell("#state " + json.dumps({**BASE, "screen": READY}))
        tell("#set settingsOpen true")
        tell("#state " + json.dumps({**BASE, "screen": {"type": "NamePhone", "key": "c", "name": "Person 2", "earlier": False}}))
        if focused():
            sys.exit("The question for a name takes the keyboard from the settings")
        tell("#set settingsOpen false")
        if not focused():
            sys.exit("The name cannot be typed once settings are closed")
        for size, (width, height) in HEIGHTS.items():
            tell(f"#set width {width}")
            tell(f"#set height {height}")
            for name, (screen, more) in SCREENS.items():
                more = dict(more)
                opened = more.pop("open", False)
                tell("#state " + json.dumps({**BASE, **more, "screen": screen}))
                tell(f"#set settingsOpen {'true' if opened else 'false'}")
                time.sleep(0.9)
                tell(f"#shot {out}/{name}_{size}.png")
                while line := app.stdout.readline():
                    if line.startswith("SHOT"):
                        break
                else:
                    sys.exit(f"The app ended at {name}; see {out}/log.txt")
    finally:
        app.stdin.close()
        try:
            app.wait(10)
        except subprocess.TimeoutExpired:
            app.kill()


if __name__ == "__main__":
    main()
