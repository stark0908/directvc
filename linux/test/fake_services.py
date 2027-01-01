"""Stands in for the desktop's notifications and sleep blocker on a hidden desktop. Prints what it is asked; `click N` on stdin clicks message N."""
import sys

from gi.repository import Gio, GLib

MESSAGES, SCREEN = "org.freedesktop.Notifications", "org.freedesktop.ScreenSaver"
ABOUT = f"""<node>
<interface name="{MESSAGES}">
<method name="Notify"><arg type="s" direction="in"/><arg type="u" direction="in"/><arg type="s" direction="in"/><arg type="s" direction="in"/>
<arg type="s" direction="in"/><arg type="as" direction="in"/><arg type="a{{sv}}" direction="in"/><arg type="i" direction="in"/><arg type="u" direction="out"/></method>
<method name="CloseNotification"><arg type="u" direction="in"/></method>
</interface>
<interface name="{SCREEN}">
<method name="Inhibit"><arg type="s" direction="in"/><arg type="s" direction="in"/><arg type="u" direction="out"/></method>
<method name="UnInhibit"><arg type="u" direction="in"/></method>
</interface></node>"""
last = 0


def asked(bus, sender, path, interface, method, details, answer):
    global last
    values = details.unpack()
    if method in ("Notify", "Inhibit"):
        last += 1
        print(last, f"message {values[3]}: {values[4]}" if method == "Notify" else f"awake {values[1]}", flush=True)
        answer.return_value(GLib.Variant("(u)", (last,)))
    else:
        print(values[0], "closed" if method == "CloseNotification" else "may sleep", flush=True)
        answer.return_value(None)


def order(source, _):
    line = source.readline()
    if not line:
        loop.quit()
        return False
    bus.emit_signal(None, "/org/freedesktop/Notifications", MESSAGES, "ActionInvoked", GLib.Variant("(us)", (int(line.split()[1]), "default")))
    return True


bus = Gio.bus_get_sync(Gio.BusType.SESSION)
for interface in Gio.DBusNodeInfo.new_for_xml(ABOUT).interfaces:
    bus.register_object("/" + interface.name.replace(".", "/"), interface, asked, None, None)
    bus.call_sync("org.freedesktop.DBus", "/org/freedesktop/DBus", "org.freedesktop.DBus", "RequestName", GLib.Variant("(su)", (interface.name, 0)),
                  None, 0, -1, None)
loop = GLib.MainLoop()
GLib.io_add_watch(sys.stdin, GLib.IO_IN | GLib.IO_HUP, order)
print("ready", flush=True)
loop.run()
