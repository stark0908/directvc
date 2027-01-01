#!/usr/bin/env python3
"""Two copies of the Linux app pair and call each other through the real server, all on this computer.

Usage: two_laptops.py BUILD_FOLDER [scenario ...]      (a Debug build; scenarios: see SCENARIOS and ON_REQUEST)
Everything lives in a temporary folder. The server must be free to use port 8787.
"""
import json, os, queue, shutil, signal, socket, ssl, subprocess, sys, tempfile, threading, time

from hidden_desktop import HiddenDesktop

REPO = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))


class Failure(Exception):
    pass


def tls_front(folder):
    """The server itself speaks plain HTTP; in real use Tailscale or Azure adds the encryption, here this does."""
    def openssl(*args):
        subprocess.run(["openssl", *args], check=True, capture_output=True, cwd=folder)
    openssl("req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:P-256", "-nodes", "-days", "2", "-keyout", "ca.key",
            "-out", "ca.crt", "-subj", "/CN=test", "-addext", "subjectAltName=DNS:localhost")
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(f"{folder}/ca.crt", f"{folder}/ca.key")
    listener = socket.create_server(("127.0.0.1", 0))

    def pump(a, b):
        try:
            while data := a.recv(65536):
                b.sendall(data)
        except OSError:
            pass
        for s in (a, b):
            try:
                s.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass

    def serve(raw):
        try:
            client = context.wrap_socket(raw, server_side=True)
            upstream = socket.create_connection(("127.0.0.1", 8787))
        except OSError:
            return raw.close()
        threading.Thread(target=pump, args=(client, upstream), daemon=True).start()
        pump(upstream, client)

    def accept():
        while True:
            raw, _ = listener.accept()
            threading.Thread(target=serve, args=(raw,), daemon=True).start()
    threading.Thread(target=accept, daemon=True).start()
    return f"wss://localhost:{listener.getsockname()[1]}/ws"


class Laptop:
    def __init__(self, name, binary, folder, window=False, **settings):
        self.window = window
        self.name, self.folder, self.state, self.lines, self.seen = name, f"{folder}/{name}", {}, None, []
        self.binary, self.ca, self.settings = binary, f"{folder}/ca.crt", settings
        os.makedirs(self.folder, exist_ok=True)
        self.start()

    def start(self):
        self.log = open(f"{self.folder}/output.txt", "a")
        self.state, self.lines, self.video = {}, queue.Queue(), []
        env = dict(os.environ, DIRECTVC_TEST_FOLDER=self.folder, DIRECTVC_TEST_CA=self.ca)
        env["DIRECTVC_TEST_FAKE_DEVICES"] = "1"
        env.update(self.settings)
        env.setdefault("QT_QPA_PLATFORM", "offscreen")
        self.process = subprocess.Popen([self.binary, "--script", *(["--window"] if self.window else [])], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                        stderr=self.log, text=True, env=env)
        threading.Thread(target=self._read, args=(self.process.stdout, self.lines), daemon=True).start()

    def _read(self, out, lines):
        for line in out:
            self.log.write(line)
            self.log.flush()
            lines.put(line)
        lines.put(None)

    def _next(self, timeout):
        line = self.lines.get(timeout=max(0.01, timeout))
        if line is None:
            raise Failure(f"{self.name} stopped with {self.process.wait(5)}")
        kind, _, rest = line.partition(" ")
        if kind == "STATE":
            self.state = json.loads(rest)
            self.seen.append(self.screen)
        elif kind == "VIDEO":
            self.video.append((time.monotonic(), json.loads(rest)))
        return kind, rest

    @property
    def screen(self):
        return self.state.get("screen", {}).get("type")

    def until(self, what, check, timeout=15):
        end = time.monotonic() + timeout
        while not (self.state and check(self.state)):
            try:
                self._next(end - time.monotonic())
            except queue.Empty:
                raise Failure(f"{self.name}: no {what} after {timeout} s; screen is {json.dumps(self.state.get('screen'))}")
        return self.state["screen"]

    def on(self, *screens, timeout=15):
        return self.until("/".join(screens), lambda s: s["screen"]["type"] in screens, timeout)

    def do(self, what, **details):
        self.process.stdin.write(json.dumps({"do": what, **details}) + "\n")
        self.process.stdin.flush()

    def tell(self, line):
        """A line for the window, see linux/src/script.cpp."""
        self.process.stdin.write(f"#{line}\n")
        self.process.stdin.flush()

    def answer(self, line, kind):
        self.tell(line)
        end = time.monotonic() + 5
        while True:
            got, rest = self._next(end - time.monotonic())
            if got == kind:
                return rest.strip()

    def shot(self, file):
        self.answer(f"shot {file}", "SHOT")

    def press(self, name):
        """Clicks a button with the mouse, as soon as it can be used and has stopped moving."""
        time.sleep(0.35)
        for _ in range(20):
            if self.answer(f"press {name}", "PRESS") == "ok":
                return
            time.sleep(0.1)
        raise Failure(f"{self.name}: there is no button {name!r} on {self.screen}")

    def ask(self, name):
        return self.answer(f"ask {name}", "VALUE")

    def stop(self):
        if self.process.poll() is None:
            self.process.stdin.close()
            try:
                code = self.process.wait(10)
            except subprocess.TimeoutExpired:
                self.process.kill()
                raise Failure(f"{self.name} did not stop")
            if code:
                raise Failure(f"{self.name} stopped with {code}")

    def drain(self):
        """Takes in what has already arrived."""
        try:
            while True:
                self._next(0.3)
        except queue.Empty:
            return self.state


class World:
    def __init__(self, build):
        self.folder = tempfile.mkdtemp(prefix="directvc-test-")
        self.laptops, self.server = [], None
        with socket.socket() as probe:
            if probe.connect_ex(("127.0.0.1", 8787)) == 0:
                raise Failure("Port 8787 is in use, so a server is already running. Stop it first.")
        # Away from the build folder, as when installed, so it cannot use files that lie there.
        self.binary = shutil.copy(f"{build}/reminder", self.folder)
        self.home = dict(os.environ, HOME=f"{self.folder}/server")
        os.makedirs(self.home["HOME"])
        # Built with the real home, so Go finds its cache.
        subprocess.run(["go", "build", "-o", f"{self.folder}/directvc", "."], cwd=f"{REPO}/server", check=True)
        self.start_server()
        self.address = tls_front(self.folder)

    def start_server(self):
        self.server = subprocess.Popen([f"{self.folder}/directvc", "serve"], env=self.home,
                                       stdout=open(f"{self.folder}/server.txt", "a"), stderr=subprocess.STDOUT)
        for _ in range(50):
            with socket.socket() as probe:
                if probe.connect_ex(("127.0.0.1", 8787)) == 0:
                    return
            time.sleep(0.1)
        raise Failure("The server did not start")

    def stop_server(self):
        self.server.send_signal(signal.SIGTERM)
        self.server.wait(10)

    def admin(self, *args):
        done = subprocess.run([f"{self.folder}/directvc", *args], env=self.home, capture_output=True, text=True)
        if done.returncode:
            raise Failure(f"directvc {args}: {done.stderr}")
        return done.stdout

    def laptop(self, name, **settings):
        self.laptops.append(Laptop(name, self.binary, self.folder, **settings))
        return self.laptops[-1]

    def pair(self, a, b):
        self.admin("pair")
        codes = []
        for one in (a, b):
            one.do("start_pairing") if one.state.get("address") else one.do("address", address=self.address)
            one.on("WaitingForPeer", "ExchangingCodes", "CompareCode")
        for one in (a, b):
            codes.append(one.on("CompareCode"))
        if codes[0]["code"] != codes[1]["code"]:
            raise Failure("The codes differ")
        for one, code in zip((a, b), codes):
            one.do("match", id=code["id"])
        approval = [one.until("approval code", lambda s: any(not p["approved"] for p in s["phones"])) and one for one in (a, b)]
        code = None
        for _ in range(50):
            text = self.admin("pending")
            code = next((w.strip(".:") for w in text.split() if w.strip(".:").isdigit() and len(w.strip(".:")) == 8), None)
            if code:
                break
            time.sleep(0.1)
        if not code:
            raise Failure(f"No pairing waits for approval: {text}")
        self.admin("approve", code)
        for one in approval:
            one.until("approved phone", lambda s: s["phones"] and all(p["approved"] for p in s["phones"]))

    def close(self):
        problems = []
        for one in self.laptops:
            try:
                one.stop()
            except Failure as e:
                problems.append(str(e))
        if self.server and self.server.poll() is None:
            self.stop_server()
        if problems:
            raise Failure("; ".join(problems))


def ready(one, timeout=20):
    """Leaves the naming step and waits until the other side can be called."""
    one.drain()
    for _ in range(3):
        if one.screen != "NamePhone":
            break
        one.do("rename", key=one.state["screen"]["key"], name=one.state["screen"]["name"])
        one.until("next screen", lambda s: s["screen"]["type"] != "NamePhone")
    one.until("ready", lambda s: s["screen"]["type"] == "Standby" and s["screen"]["canCall"], timeout)


def scenario_pair(world):
    a, b = world.laptop("one"), world.laptop("two")
    for one in (a, b):
        one.on("EnterAddress")
        one.do("address", address="http://localhost")
        one.on("Error")
        one.do("error_action")
        one.on("EnterAddress")
    world.pair(a, b)
    for one in (a, b):
        ready(one)
    print("  paired, both ready")

    # Saved phones and the key survive a restart; the other side sees it leave and come back.
    b.stop()
    a.until("other side offline", lambda s: s["screen"].get("presence") == "OFFLINE")
    b.start()
    for one in (a, b):
        ready(one)
    print("  restart: both ready again")

    world.stop_server()
    for one in (a, b):
        one.until("server lost", lambda s: not s["server"])
    world.start_server()
    for one in (a, b):
        ready(one, 60)
    print("  server restart: both ready again")

    a.do("remove", key=a.state["phones"][0]["key"])
    a.on("EnterAddress", "Error")
    b.until("removal", lambda s: not s["screen"].get("canCall"))
    print("  removed on one side: the other cannot call any more")


def watch(one, seconds):
    """Waits and returns what the other side's pictures did meanwhile: number per second, size, and if they went on."""
    one.drain()
    one.video.clear()
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        try:
            one._next(end - time.monotonic())
        except queue.Empty:
            pass
    seen = [(t, v["remote"]) for t, v in one.video if "number" in v["remote"]]
    if len(seen) < 2:
        raise Failure(f"{one.name}: no pictures from the other side")
    (t0, first), (t1, last) = seen[0], seen[-1]
    return {"fps": round((last["count"] - first["count"]) / (t1 - t0), 1), "drawn": round(((last["number"] - first["number"]) & 0xffff) / (t1 - t0), 1),
            "size": (last["width"], last["height"])}


def check_sound(one, muted=False):
    """How loud the other side's sound arrives, from the newest line of the fake loudspeaker."""
    time.sleep(2.2)
    with open(f"{one.folder}/output.txt") as log:
        level = int([line for line in log if line.startswith("SOUND")][-1].split()[1])
    print(f"  {one.name} hears a level of {level}", flush=True)
    if (level > 20) if muted else (level < 200):
        raise Failure(f"{one.name}: wrong sound level {level}")


def check_video(one, seconds=5, least=25):
    video = watch(one, seconds)
    print(f"  {one.name} sees {video['fps']} pictures per second, {video['size'][0]}x{video['size'][1]}", flush=True)
    if video["fps"] < least or video["drawn"] < least:
        raise Failure(f"{one.name}: too few pictures: {video}")
    return video


def call(a, b):
    a.do("call")
    incoming = b.on("IncomingCall")
    b.do("accept", id=incoming["id"])
    begin = time.monotonic()
    for one in (a, b):
        one.on("InCall", timeout=20)
        one.until("pictures", lambda s: True)
    return time.monotonic() - begin


def scenario_call(world):
    a, b = world.laptop("one"), world.laptop("two")
    for one in (a, b):
        one.on("EnterAddress")
    world.pair(a, b)
    for one in (a, b):
        ready(one)

    a.do("call")
    a.do("cancel", id=a.on("OutgoingCall")["id"])
    for one in (a, b):
        ready(one)
    print("  a cancelled call ends on both sides")

    b.do("call")
    a.do("decline", id=a.on("IncomingCall")["id"])
    b.until("declined", lambda s: s["screen"].get("title") == "call_declined")
    for one in (a, b):
        ready(one)
    print("  a declined call ends on both sides")

    print(f"  in a call after {call(a, b):.1f} s")
    for one in (a, b):
        check_video(one, 8)
        check_sound(one)

    a.do("camera")
    b.until("camera off", lambda s: s["screen"].get("peerCameraOff"))
    a.do("camera")
    b.until("camera on", lambda s: s["screen"].get("peerCameraOff") is False)
    check_video(b)
    a.do("mic")
    b.until("muted", lambda s: s["screen"].get("peerMicMuted"))
    check_sound(b, muted=True)
    for one in (a, b):
        if "RECOVERING" in open(f"{one.folder}/output.txt").read():
            raise Failure(f"{one.name}: the connection was lost on the way")

    a.do("next_camera")  # as if a phone was turned upright
    time.sleep(1)
    video = check_video(b)
    if video["size"][0] > video["size"][1]:
        raise Failure("The turned picture did not arrive turned")

    a.do("end")
    for one in (a, b):
        one.until("end", lambda s: s["screen"]["type"] in ("CallEnded", "Standby"))
        if one.screen == "CallEnded":
            one.do("return", id=one.state["screen"]["id"])
        ready(one)
    call(a, b)
    check_video(a)
    b.stop()  # quits in the middle of a call
    a.until("end", lambda s: s["screen"]["type"] in ("CallEnded", "Standby"))
    print("  a second call, ended by quitting")


def log_of(one):
    with open(f"{one.folder}/output.txt") as log:
        return log.read()


def start_pair(world, both=False, **settings):
    a, b = world.laptop("one", **settings), world.laptop("two", **(settings if both else {}))
    for one in (a, b):
        one.on("EnterAddress")
    world.pair(a, b)
    for one in (a, b):
        ready(one)
    return a, b


def scenario_quality(world):
    """Full HD with both kinds of video. One laptop without H.265 is enough to make both use H.264."""
    a, b = start_pair(world)
    for kind in ("H265", "H264"):
        if kind == "H264":
            a.stop()
            a.settings["DIRECTVC_TEST_H264"] = "1"
            a.start()
            for one in (a, b):
                ready(one)
        call(a, b)
        for one in (a, b):
            one.do("quality", mode="FHD")
        time.sleep(25)  # the picture only grows while the line proves good
        print(f"  {kind}:")
        for one in (a, b):
            if check_video(one, 6)["size"] != (1920, 1080):
                raise Failure("Full HD was not reached")
        a.do("end")
        for one in (a, b):
            one.on("CallEnded", "Standby")
            if one.screen == "CallEnded":
                one.do("return", id=one.state["screen"]["id"])
            ready(one)


def scenario_recover(world):
    """The line is cut for some seconds, as when a laptop changes its network."""
    a, b = start_pair(world)
    call(a, b)
    check_video(a)
    b.process.send_signal(signal.SIGSTOP)
    a.until("reconnecting", lambda s: s["screen"].get("reconnecting"), 10)
    time.sleep(2)
    b.process.send_signal(signal.SIGCONT)
    for one in (a, b):
        one.until("recovered", lambda s: s["screen"]["type"] == "InCall" and not s["screen"]["reconnecting"], 20)
    print("  the call recovered")
    for one in (a, b):
        check_video(one)
    check_sound(a)


def scenario_share(world):
    """A very low window is shared, and the camera comes back afterwards."""
    a, b = start_pair(world)
    call(a, b)
    check_video(b)
    a.do("share")
    a.until("sharing", lambda s: s["screen"].get("sharing"), 10)
    time.sleep(3)
    video = watch(b, 4)
    print(f"  two sees {video['fps']} pictures per second, {video['size'][0]}x{video['size'][1]}")
    if video["size"] != (1200, 128) or video["fps"] < 10:
        raise Failure("The shared window does not arrive")
    a.do("share")
    a.until("sharing ended", lambda s: not s["screen"].get("sharing"), 10)
    time.sleep(3)
    if check_video(b)["size"][0] == 1200:
        raise Failure("The camera did not come back")


def scenario_clicks(world):
    """Everything a user does, with the mouse and the keyboard in real windows."""
    def check(one, name, wanted):
        time.sleep(0.5)
        if one.ask(name) != wanted:
            raise Failure(f"{one.name}: {name} is {one.ask(name)}, not {wanted}")

    with open(f"{world.folder}/desktop.txt", "w") as log:
        hidden = HiddenDesktop(f"{world.folder}/desktop", log)
        try:
            a, b = (world.laptop(name, window=True, **hidden.environment) for name in ("one", "two"))
            world.admin("pair")
            for one in (a, b):
                one.on("EnterAddress")
                one.do("address", address=world.address) # starts pairing too
            codes = [one.on("CompareCode")["code"] for one in (a, b)]
            for one in (a, b):
                one.press("Codes match")
            for one in (a, b):
                one.on("AwaitingApproval")
            world.admin("approve", codes[0])
            for one in (a, b):
                one.on("NamePhone", "Standby", timeout=20)
                if one.screen == "NamePhone":
                    one.press("Save name")
                one.until("ready", lambda s: s["screen"].get("canCall"), 20)
            print("  paired with clicks")

            a.press("Settings")
            check(a, "settingsOpen", "true")
            a.press("Video quality")
            time.sleep(0.4)
            a.press("HD")
            a.until("HD", lambda s: s["quality"] == "HD")
            a.tell("at 20 300")
            check(a, "settingsOpen", "false")
            a.press("Settings")
            check(a, "settingsOpen", "true")
            a.tell("key 0x01000000")
            check(a, "settingsOpen", "false")
            print("  settings open and close; the quality changes")

            a.press("Start call")
            b.on("IncomingCall")
            b.press("Accept call")
            for one in (a, b):
                one.on("InCall")
                one.until("pictures", lambda s: True)
            time.sleep(2)
            if {one.state["peer"] for one in (a, b)} != {"READY"}:
                raise Failure("The dot shows the other side as busy in a call with us")
            a.press("Settings")
            a.press("Developer diagnostics")
            def value(name):
                rows = (row for section in (a.state.get("diagnostics") or {}).get("sections", []) for row in section["rows"])
                return next((row["value"] for row in rows if row["label"] == name), "")
            a.until("live numbers", lambda s: "960x540" in value("Receiving") or "540x960" in value("Receiving"))
            if "AES 256 GCM" not in value("Media"):
                raise Failure(f"Diagnostics say {value('Media')!r} about the encryption")
            time.sleep(0.5)
            a.shot(f"{tempfile.gettempdir()}/reminder-diagnostics.png")
            a.press("Mute microphone") # the panel leaves the buttons free
            a.until("muted", lambda s: s["screen"]["micMuted"])
            time.sleep(6)
            check(a, "controlsShown", "true")
            check(a, "diagnosticsOpen", "true")
            a.tell("key 0x01000000")
            check(a, "diagnosticsOpen", "false")
            a.tell("at 300 300")
            check(a, "controlsShown", "false")
            a.tell("at 305 303")
            check(a, "controlsShown", "true")
            a.tell("at 300 300")
            check(a, "controlsShown", "false")
            a.tell("at 400 400") # the way there shows them, the click hides them again
            check(a, "controlsShown", "false")
            a.tell("at 400 400")
            check(a, "controlsShown", "true")
            b.until("muted there", lambda s: s["screen"]["peerMicMuted"])
            a.press("Unmute microphone")
            a.press("Turn off camera")
            b.until("camera off there", lambda s: s["screen"]["peerCameraOff"])
            a.press("Turn on camera")
            b.until("camera on there", lambda s: not s["screen"]["peerCameraOff"])
            a.tell("double 300 300")
            check(a, "visibility", "FullScreen")
            a.tell("key 0x01000000")
            check(a, "visibility", "Windowed")
            before = a.ask("width"), a.ask("height")
            b.do("next_camera")
            time.sleep(1)
            check(a, "width", before[0])
            a.press("Fit window to video")
            time.sleep(0.5)
            width, height = int(a.ask("width")), int(a.ask("height"))
            if abs(width / height - 9 / 16) > 0.02:
                raise Failure(f"The window is {width}x{height}, not the shape of the video")
            a.press("Settings")
            a.press("Developer diagnostics")
            check(a, "diagnosticsOpen", "true")
            a.press("Mute microphone")
            a.until("muted", lambda s: s["screen"]["micMuted"])
            a.press("Unmute microphone")
            a.until("not muted", lambda s: not s["screen"]["micMuted"])
            a.shot(f"{tempfile.gettempdir()}/reminder-diagnostics-portrait.png")
            a.tell("key 0x01000000")
            check(a, "diagnosticsOpen", "false")
            check(a, "swapped", "false")
            a.tell(f"at {width - 40} 100")
            check(a, "swapped", "true")
            a.tell(f"double {width - 40} 100")
            check(a, "swapped", "true")
            check(a, "visibility", "Windowed")
            a.tell(f"drag {width - 40} 100 60 100")
            time.sleep(1.5)
            check(a, "previewX", "16")
            check(a, "swapped", "true")
            print("  the buttons of the call, full screen, the shape of the window and the swap work")
            a.tell("set width 960")
            a.tell("set height 640")
            time.sleep(0.5)
            b.do("next_camera")
            time.sleep(1)
            a.press("Settings")
            check(a, "settingsOpen", "true")
            time.sleep(6)
            check(a, "controlsShown", "true")
            a.tell("at 876 24") # beside the sheet, where the button for the shape of the window lies
            check(a, "settingsOpen", "false")
            check(a, "width", "960")
            check(a, "height", "640")
            print("  a click beside the settings only closes them")
            a.press("Settings")
            a.press("Developer diagnostics")
            check(a, "diagnosticsOpen", "true")
            a.press("End call")
            a.on("CallEnded")
            check(a, "diagnosticsOpen", "false")
            a.press("Done")
            a.until("ready again", lambda s: s["screen"].get("canCall"))
            b.until("other side ready", lambda s: s["screen"]["type"] == "CallEnded" and s["peer"] == "READY")
            a.press("Settings")
            a.press("Developer diagnostics")
            check(a, "diagnosticsOpen", "true")
            a.press("Settings")
            check(a, "settingsOpen", "true")
            b.press("Call again")
            a.on("IncomingCall")
            check(a, "settingsOpen", "false")
            check(a, "diagnosticsOpen", "false")
            a.press("Decline call")
            for one in (a, b):
                one.until("ready again", lambda s: s["screen"]["type"] == "Standby")
            a.press("Settings")
            a.press("Reset pairing")
            time.sleep(0.5)
            a.press("Cancel")
            time.sleep(0.5)
            if not a.state["phones"]:
                raise Failure("Cancel removed the pairing")
            a.tell("key 0x01000000")
            check(a, "settingsOpen", "false")
            a.press("Settings")
            a.press("Reset pairing")
            time.sleep(0.5)
            a.press("Reset pairing")
            a.on("EnterAddress")
            print("  ending, calling again, declining and resetting work")
        finally:
            for one in world.laptops:
                one.stop()
            hidden.close()


def scenario_desktop(world):
    """Ringing, the message about a call, and staying awake, with stand-ins for the desktop's services."""
    with open(f"{world.folder}/desktop.txt", "w") as log:
        hidden = HiddenDesktop(f"{world.folder}/desktop", log)
        fake = subprocess.Popen([sys.executable, f"{REPO}/linux/test/fake_services.py"], stdin=subprocess.PIPE, stdout=open(f"{world.folder}/asked.txt", "w"),
                                stderr=log, text=True, env=hidden.environment)
        def asked():
            return open(f"{world.folder}/asked.txt").read().splitlines()
        def expect(*wanted):
            end = time.monotonic() + 5
            while asked() != ["ready", *wanted]:
                if time.monotonic() > end:
                    raise Failure(f"The desktop was asked {asked()}, not {wanted}")
                time.sleep(0.1)
        try:
            expect()
            a, b = start_pair(world, both=True, window=True, **hidden.environment)
            away, here = (a, b) if b.ask("active") == "true" else (b, a)
            here.do("call")
            away.on("IncomingCall")
            time.sleep(5)
            if log_of(away).count("CHIME") < 3:
                raise Failure("It does not keep ringing")
            expect("1 message Reminder: Incoming call")
            fake.stdin.write("click 1\n")
            fake.stdin.flush()
            time.sleep(1)
            print("  the click on the message brings the window to the front:", away.ask("active"))
            away.do("accept", id=away.state["screen"]["id"])
            for one in (a, b):
                one.on("InCall")
            time.sleep(1)
            rung = log_of(away).count("CHIME")
            lines = asked()[1:]
            if sorted(line.split(" ", 1)[1] for line in lines) != ["awake Call in progress"] * 2 + ["closed", "message Reminder: Incoming call"]:
                raise Failure(f"Wrong in a call: {lines}")
            time.sleep(3)
            if log_of(away).count("CHIME") != rung:
                raise Failure("It rings on")
            a.do("end")
            for one in (a, b):
                one.on("CallEnded", "Standby")
            time.sleep(0.5)
            if sum("may sleep" in line for line in asked()) != 2:
                raise Failure(f"Sleep stays blocked: {asked()}")
            for one in (a, b):
                one.do("return", id=one.state["screen"].get("id"))
                one.until("ready", lambda s: s["screen"].get("canCall"), 20)
            away, here = (a, b) if b.ask("active") == "true" else (b, a)
            here.do("call")
            away.on("IncomingCall")
            time.sleep(0.5)
            number = asked()[-1].split()[0]
            away.stop()
            if f"{number} message" not in asked()[-2] or asked()[-1] != f"{number} closed":
                raise Failure(f"The message stays after quitting: {asked()}")
            print("  rings, shows a message while the window is away, and blocks sleep only during the call")
        finally:
            for one in world.laptops:
                one.stop()
            fake.terminate()
            hidden.close()


def scenario_window(world):
    """Real windows on a hidden desktop. Leaves pictures of a call to look at."""
    pictures = f"{tempfile.gettempdir()}/reminder-pictures"
    os.makedirs(pictures, exist_ok=True)
    with open(f"{world.folder}/desktop.txt", "w") as log:
        hidden = HiddenDesktop(f"{world.folder}/desktop", log)
        try:
            a, b = start_pair(world, window=True, **hidden.environment)
            call(a, b)
            time.sleep(2)
            def shot(name):
                time.sleep(1.2)
                a.shot(f"{pictures}/{name}.png")
            shot("call")
            b.do("next_camera")
            time.sleep(1)
            shot("other_side_turned")
            a.tell("call fitToVideo")
            shot("window_fits_video")
            a.tell("call toggleFullScreen")
            shot("full_screen")
            a.tell("call toggleFullScreen")
            a.tell("set width 480")
            a.tell("set height 640")
            b.do("next_camera")
            time.sleep(1)
            shot("narrow_window")
            b.do("camera")
            shot("other_camera_off")
            b.do("camera")
            a.do("share")
            shot("sharing")
            a.do("share")
            for one in (a, b):
                check_video(one)
            used = open(f"/proc/{a.process.pid}/status").read().split("VmRSS:")[1].split()[0]
            print(f"  memory in a call with its window: {int(used) // 1024} MB; pictures in {pictures}")
            a.do("end")
            for one in (a, b):
                one.on("CallEnded", "Standby")
        finally:
            for one in world.laptops:
                one.stop()
            hidden.close()


def scenario_devices(world):
    """Laptop one uses this computer's real camera, microphone and loudspeaker. Only on request."""
    a, b = start_pair(world, DIRECTVC_TEST_FAKE_DEVICES="0")
    call(a, b)
    time.sleep(2)
    first, second = b.drain() and watch(b, 6), watch(a, 3)
    print(f"  the camera gives {first['fps']} pictures per second, {first['size'][0]}x{first['size'][1]}")
    if first["fps"] < 10 or second["fps"] < 25:
        raise Failure("Too few pictures")
    time.sleep(1)
    print("  sound levels from the microphone:", [int(line.split()[1]) for line in log_of(b).splitlines() if line.startswith("SOUND")][-5:])
    a.do("camera")
    time.sleep(1)
    if "/dev/video" in " ".join(os.readlink(f"/proc/{a.process.pid}/fd/{fd}") for fd in os.listdir(f"/proc/{a.process.pid}/fd")):
        raise Failure("The camera stays open while it is off")


SCENARIOS = {"pair": scenario_pair, "call": scenario_call, "quality": scenario_quality, "recover": scenario_recover, "share": scenario_share}
ON_REQUEST = {"desktop": scenario_desktop, "clicks": scenario_clicks, "window": scenario_window, "devices": scenario_devices}


def main():
    build, chosen = sys.argv[1], sys.argv[2:] or list(SCENARIOS)
    failed = False
    for name in chosen:
        print(f"{name}:", flush=True)
        world, begin = None, time.monotonic()
        try:
            world = World(build)
            {**SCENARIOS, **ON_REQUEST}[name](world)
            world.close()
            print(f"  passed in {time.monotonic() - begin:.0f} s", flush=True)
            shutil.rmtree(world.folder)
        except (Failure, subprocess.SubprocessError) as problem:
            failed = True
            print(f"  FAILED: {problem}")
            if world:
                print(f"  logs: {world.folder}")
                try:
                    world.close()
                except Failure as more:
                    print(f"  {more}")
    sys.exit(failed)


if __name__ == "__main__":
    main()
