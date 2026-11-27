#!/usr/bin/env python3
"""Fixed UCTL software-X11 operation. Runtime-only, never modifies Xorg defaults."""
import json
import os
from pathlib import Path
import subprocess
import sys
import threading

# The control unit runs with ProtectSystem=full. /run is expected to be
# writable, but the Live mount namespace has already refused it once, so the
# state falls back to /dev/shm. The frame bridge reads both locations.
CANDIDATES = (Path("/run/uavf"), Path("/dev/shm/uavf"))
NAME = "graphics-profile.json"
SESSION_COMMS = ("gnome-shell", "gdm-x-session", "Xorg")


def log(line):
    """One bounded line per fact; the unit sends stderr to the journal/UART."""
    print("UAVF_DIAG " + line, file=sys.stderr, flush=True)


def run(argv, timeout=4):
    try:
        done = subprocess.run(argv, capture_output=True, text=True,
                              timeout=timeout, errors="replace")
        return (done.stdout or "").strip()
    except (OSError, subprocess.SubprocessError) as error:
        return "ERROR:" + type(error).__name__


def published():
    for directory in CANDIDATES:
        state = directory / NAME
        try:
            if state.is_file() and json.loads(state.read_text()).get("profile") == "software-x11":
                return True
        except (OSError, ValueError):
            continue
    return False


def publish(payload):
    failures = []
    for directory in CANDIDATES:
        try:
            directory.mkdir(parents=True, exist_ok=True)
            temporary = directory / (NAME + ".tmp")
            temporary.write_text(json.dumps(payload))
            temporary.replace(directory / NAME)
            return None
        except OSError as error:
            failures.append("%s:%s" % (directory, error.strerror or type(error).__name__))
    raise OSError("; ".join(failures) or "no writable state directory")


def session_processes():
    """Return (comm, uid, environ) for the graphical session, read-only."""
    found = []
    for pid in os.listdir("/proc"):
        if not pid.isdigit():
            continue
        try:
            with open("/proc/" + pid + "/comm", "rb") as source:
                comm = source.read().strip().decode("ascii", "replace")
            if comm not in SESSION_COMMS:
                continue
            uid = os.stat("/proc/" + pid).st_uid
            with open("/proc/" + pid + "/environ", "rb") as source:
                entries = source.read().split(b"\0")
            environ = dict(entry.decode("utf-8", "replace").split("=", 1)
                           for entry in entries if b"=" in entry)
            found.append((comm, uid, environ))
        except (OSError, ValueError):
            continue
    return found


def describe_render_environment():
    """Answers whether GDM actually received the CPU renderer variables."""
    log("GDM_ENVIRONMENT=" + run(["systemctl", "show", "-p", "Environment", "--value",
                                  "gdm.service"])[:400])
    for name in ("90-uavf-software.conf",):
        path = "/etc/systemd/system/gdm.service.d/" + name
        log("GDM_DROPIN_PRESENT=%s PATH=%s" % (os.path.isfile(path), path))
    for comm, uid, environ in session_processes():
        if comm != "gnome-shell":
            continue
        keys = ("LIBGL_ALWAYS_SOFTWARE", "GALLIUM_DRIVER", "DISPLAY",
                "XDG_SESSION_TYPE", "WAYLAND_DISPLAY", "XAUTHORITY")
        log("GNOME_SHELL_UID=%d ENV=%s" % (uid, json.dumps(
            {key: environ.get(key, "<unset>") for key in keys})))
        break
    log("XWAYLAND_PROCESSES=" + run(["pgrep", "-a", "Xwayland"])[:200] or "none")


def describe_mesa():
    """Lists the driver libraries that decide whether llvmpipe can exist."""
    log("DRI_LLVMPIPE=%s SWRAST=%s" % (
        os.path.isfile("/usr/lib/aarch64-linux-gnu/dri/llvmpipe_dri.so"),
        os.path.isfile("/usr/lib/aarch64-linux-gnu/dri/swrast_dri.so")))
    log("MESA_LIBS=" + run(["sh", "-c",
        "ls /usr/lib/aarch64-linux-gnu/libEGL*.so* /usr/lib/aarch64-linux-gnu/libGL*.so* "
        "2>/dev/null | head -6 | tr '\\n' ','"])[:300])
    log("MESA_SNAP_MOUNTS=" + run(["sh", "-c",
        "ls -d /snap/mesa-2404/* 2>/dev/null | head -3 | tr '\\n' ','"])[:200] or "none")


def describe_graphics_journal():
    for unit in ("gdm.service", "gdm3.service"):
        text = run(["journalctl", "-b", "--no-pager", "-n", "40", "-u", unit], timeout=6)
        if text and "No entries" not in text:
            log("JOURNAL_%s=%s" % (unit, text.replace("\n", " | ")[:900]))
    shell = run(["journalctl", "-b", "_COMM=gnome-shell", "--no-pager", "-n", "40"], timeout=6)
    log("JOURNAL_GNOME_SHELL=" + shell.replace("\n", " | ")[:900])


def describe_x11_surface():
    """Counts the drawables a capture could read on the discovered display."""
    session = next(((comm, uid, environ) for comm, uid, environ in session_processes()
                    if comm == "gnome-shell"), None)
    if session is None:
        log("X11_SURFACE=NO_GNOME_SHELL")
        return
    _, _, environ = session
    display = environ.get("DISPLAY", "")
    authority = environ.get("XAUTHORITY", "")
    log("X11_TARGET DISPLAY=%s XAUTHORITY_PRESENT=%s" % (display, os.path.isfile(authority)))
    for tool in ("xdpyinfo", "xwininfo", "xrandr"):
        if os.path.isfile("/usr/bin/" + tool):
            if tool == "xdpyinfo":
                info = run(["xdpyinfo", "-display", display], timeout=5)
                log("XDPYINFO=" + info.replace("\n", " | ")[:600])
            elif tool == "xwininfo":
                tree = run(["xwininfo", "-display", display, "-root", "-tree"], timeout=5)
                log("XWININFO_TREE=" + tree.replace("\n", " | ")[:900])
            else:
                log("XRANDR=" + run(["xrandr", "--display", display], timeout=5)
                    .replace("\n", " | ")[:400])
            return
    log("X11_TOOLS=NONE")


def diagnose():
    """Runs once, in the background, and never blocks or alters UCTL replies."""
    try:
        describe_render_environment()
        describe_mesa()
        describe_x11_surface()
        describe_graphics_journal()
    except Exception as error:  # diagnostics must never take control down
        log("DIAG_FAILED=%s:%s" % (type(error).__name__, error))


def select_software():
    if os.geteuid() != 0:
        return {"ok": False, "error": "Software profile requires root control service"}
    if published():
        threading.Thread(target=diagnose, daemon=True, name="uavf-graphics-diag").start()
        return {"ok": True, "graphics_profile": "software-x11", "desktop_verified": False}
    # Published before the frame bridge checks it: the bridge switches to the
    # isolated X11 capture on its next frame instead of keeping the boot frame.
    publish({"profile": "software-x11", "transport": "raw-rfb"})
    threading.Thread(target=diagnose, daemon=True, name="uavf-graphics-diag").start()
    return {"ok": True, "graphics_profile": "software-x11", "desktop_verified": False}


def handle(request):
    """uavf-control.py: allowlist GRAPHICS_SOFTWARE_X11; result.update(handle(request))."""
    if request.get("type") != "GRAPHICS_SOFTWARE_X11" or set(request) != {"version", "id", "type"}:
        raise ValueError("Unsupported graphics operation")
    try:
        return select_software()
    except (OSError, ValueError) as error:
        return {"ok": False, "error": "Software profile: " + str(error)}
