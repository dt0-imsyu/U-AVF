#!/usr/bin/env python3
"""Fixed UCTL software-X11 operation. Runtime-only, never modifies Xorg defaults."""
import json
import os
from pathlib import Path

STATE = Path("/run/uavf/graphics-profile.json")
# The Live image already runs GDM on X11 (winavf-xvnc shares that session), so
# selecting the CPU renderer must not restart GDM. It also must not write to
# /run/systemd/system: the control unit runs with ProtectSystem=full and that
# write made every request fail with OSError before the state file existed.
SELECTION = Path("/run/uavf/software-x11.selected")


def select_software():
    if os.geteuid() != 0:
        return {"ok": False, "error": "Software profile requires root control service"}
    if STATE.is_file():
        state = json.loads(STATE.read_text())
        if state.get("profile") == "software-x11":
            return {"ok": True, "graphics_profile": "software-x11", "desktop_verified": False}
    # Published before the frame bridge checks it: the bridge switches to the
    # isolated X11 capture on its next frame, and it never re-reads a stale state.
    STATE.parent.mkdir(parents=True, exist_ok=True)
    temporary = STATE.with_suffix(".tmp")
    temporary.write_text(json.dumps({"profile": "software-x11", "transport": "raw-rfb"}))
    temporary.replace(STATE)
    SELECTION.parent.mkdir(parents=True, exist_ok=True)
    SELECTION.write_text("LIBGL_ALWAYS_SOFTWARE=1\nGALLIUM_DRIVER=llvmpipe\n")
    return {"ok": True, "graphics_profile": "software-x11", "desktop_verified": False}


def handle(request):
    """uavf-control.py: allowlist GRAPHICS_SOFTWARE_X11; result.update(handle(request))."""
    if request.get("type") != "GRAPHICS_SOFTWARE_X11" or set(request) != {"version", "id", "type"}:
        raise ValueError("Unsupported graphics operation")
    try:
        return select_software()
    except (OSError, ValueError) as error:
        return {"ok": False, "error": "Software profile: " + type(error).__name__}
