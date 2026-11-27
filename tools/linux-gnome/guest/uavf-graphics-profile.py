#!/usr/bin/env python3
"""Fixed UCTL software-X11 operation. Runtime-only, never modifies Xorg defaults."""
import json
import os
from pathlib import Path
import subprocess
import sys

# The control unit runs with ProtectSystem=full. /run is expected to be
# writable, but the Live mount namespace has already refused it once, so the
# state falls back to /dev/shm. The frame bridge reads both locations.
CANDIDATES = (Path("/run/uavf"), Path("/dev/shm/uavf"))
NAME = "graphics-profile.json"
SESSION_COMMS = ("gnome-shell", "gdm-x-session", "Xorg")


def log(line):
    """Diagnostics live in the frame bridge, which owns the UART console."""
    print("UAVF_DIAG " + line, file=sys.stderr, flush=True)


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


def select_software():
    if os.geteuid() != 0:
        return {"ok": False, "error": "Software profile requires root control service"}
    if published():
        return {"ok": True, "graphics_profile": "software-x11", "desktop_verified": False}
    # Published before the frame bridge checks it: the bridge switches to the
    # isolated X11 capture on its next frame instead of keeping the boot frame.
    publish({"profile": "software-x11", "transport": "raw-rfb"})
    return {"ok": True, "graphics_profile": "software-x11", "desktop_verified": False}


def handle(request):
    """uavf-control.py: allowlist GRAPHICS_SOFTWARE_X11; result.update(handle(request))."""
    if request.get("type") != "GRAPHICS_SOFTWARE_X11" or set(request) != {"version", "id", "type"}:
        raise ValueError("Unsupported graphics operation")
    try:
        return select_software()
    except (OSError, ValueError) as error:
        return {"ok": False, "error": "Software profile: " + str(error)}
