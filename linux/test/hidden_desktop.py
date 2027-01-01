import os
import subprocess
import sys
import time

BUS = """<!DOCTYPE busconfig PUBLIC "-//freedesktop//DTD D-Bus Bus Configuration 1.0//EN" "http://www.freedesktop.org/standards/dbus/1.0/busconfig.dtd">
<busconfig><type>session</type><listen>unix:dir=%s</listen>
<policy context="default"><allow send_destination="*" eavesdrop="true"/><allow eavesdrop="true"/><allow own="*"/></policy></busconfig>"""


class HiddenDesktop:
    """A desktop nobody sees. It has its own folders and a message bus that starts nothing, so the real session is not touched."""

    def __init__(self, folder, log, width=1600, height=1000):
        run = f"{folder}/run"
        os.makedirs(run, 0o700)
        with open(f"{folder}/bus.conf", "w") as file:
            file.write(BUS % run)
        own = {"XDG_RUNTIME_DIR": run, "XDG_CONFIG_HOME": f"{folder}/config", "XDG_CACHE_HOME": f"{folder}/cache", "XDG_DATA_HOME": f"{folder}/data",
               "DBUS_SESSION_BUS_ADDRESS": ""}
        self.environment = {**os.environ, **own, "WAYLAND_DISPLAY": "hidden", "QT_QPA_PLATFORM": "wayland", "QT_FORCE_STDERR_LOGGING": "1"}
        for name in ("DISPLAY", "QT_IM_MODULE", "XMODIFIERS"):
            self.environment.pop(name, None)
        self.bus = subprocess.Popen(["dbus-daemon", f"--config-file={folder}/bus.conf", "--nofork", "--print-address"], stdout=subprocess.PIPE, text=True,
                                    stderr=log, env=self.environment)
        self.environment["DBUS_SESSION_BUS_ADDRESS"] = self.bus.stdout.readline().strip()
        outer = {**self.environment}
        outer.pop("WAYLAND_DISPLAY")
        outer.pop("QT_QPA_PLATFORM")
        self.desktop = subprocess.Popen(["kwin_wayland", "--virtual", "--no-lockscreen", "--no-global-shortcuts", "--width", str(width), "--height", str(height),
                                         "--socket", "hidden"], stdout=log, stderr=log, env=outer)
        end = time.monotonic() + 10
        while not os.path.exists(f"{run}/hidden"):
            if time.monotonic() > end or self.desktop.poll() is not None:
                self.close()
                sys.exit("The hidden desktop does not start")
            time.sleep(0.05)

    def close(self):
        for process in (getattr(self, "desktop", None), self.bus):
            if process and process.poll() is None:
                process.terminate()
                process.wait(10)
