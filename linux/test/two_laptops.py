#!/usr/bin/env python3
"""Two copies of the Linux app pair and call each other through the real server, all on this computer.

Usage: two_laptops.py BUILD_FOLDER [scenario ...]      (a Debug build; scenarios: pair, call)
Everything lives in a temporary folder. The server must be free to use port 8787.
"""
import json, os, queue, shutil, signal, socket, ssl, subprocess, sys, tempfile, threading, time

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
    def __init__(self, name, binary, folder, extra=()):
        self.name, self.folder, self.state, self.lines, self.seen = name, f"{folder}/{name}", {}, None, []
        self.binary, self.ca, self.extra = binary, f"{folder}/ca.crt", list(extra)
        os.makedirs(self.folder, exist_ok=True)
        self.start()

    def start(self):
        self.log = open(f"{self.folder}/output.txt", "a")
        self.state, self.lines = {}, queue.Queue()
        env = dict(os.environ, DIRECTVC_TEST_FOLDER=self.folder, DIRECTVC_TEST_CA=self.ca)
        env.setdefault("QT_QPA_PLATFORM", "offscreen")
        self.process = subprocess.Popen([self.binary, "--script", *self.extra], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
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
        self.binary = os.path.abspath(f"{build}/reminder")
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

    def laptop(self, name, *extra):
        self.laptops.append(Laptop(name, self.binary, self.folder, extra))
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


SCENARIOS = {"pair": scenario_pair}


def main():
    build, chosen = sys.argv[1], sys.argv[2:] or list(SCENARIOS)
    failed = False
    for name in chosen:
        print(f"{name}:", flush=True)
        world, begin = None, time.monotonic()
        try:
            world = World(build)
            SCENARIOS[name](world)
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
