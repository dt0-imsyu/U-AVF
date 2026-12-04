#!/usr/bin/env python3
"""Fixed UCTL software-X11 operation. Runtime-only, never modifies Xorg defaults."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

# The control unit runs with ProtectSystem=full. /run is expected to be
# writable, but the Live mount namespace has already refused it once, so the
# state falls back to /dev/shm. The frame bridge reads both locations.
CANDIDATES = (Path("/run/uavf"), Path("/dev/shm/uavf"))
NAME = "graphics-profile.json"
RENDERER_PROOF = Path(__file__).with_name("uavf-renderer-proof.py")
SOFTWARE_ENV = Path(__file__).with_name("uavf-llvmpipe-env.sh")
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


def verify_software_renderer():
    if not RENDERER_PROOF.is_file() or not SOFTWARE_ENV.is_file():
        return {"ok": False, "code": "RENDERER_PROBE_NOT_BUNDLED"}
    # Compile shaders with the same conservative CPU settings used by the desktop.
    with tempfile.TemporaryDirectory(prefix="uavf-renderer-") as directory:
        command = ["/bin/sh", "-c",
                   '. "$1"; uavf_configure_llvmpipe "$2" && exec /usr/bin/python3 "$3"',
                   "uavf-proof", str(SOFTWARE_ENV), directory, str(RENDERER_PROOF)]
        try:
            result = subprocess.run(command, capture_output=True, text=True, timeout=8, check=True)
            proof = json.loads(result.stdout)
        except subprocess.TimeoutExpired:
            return {"ok": False, "code": "RENDERER_PROOF_TIMEOUT"}
        except subprocess.CalledProcessError as error:
            return {"ok": False, "code": "RENDERER_PROOF_EXIT", "exit_status": error.returncode}
        except (OSError, ValueError):
            return {"ok": False, "code": "RENDERER_PROOF_UNAVAILABLE"}
    if not isinstance(proof, dict):
        return {"ok": False, "code": "RENDERER_PROOF_INVALID"}
    renderer = proof.get("renderer", "")
    if not isinstance(renderer, str) or not renderer.lower().startswith("llvmpipe") or proof.get("pixel_readback") is not True:
        return {"ok": False, "code": "LLVMPIPE_READBACK_UNCONFIRMED"}
    return {"ok": True, "renderer": renderer, "pixel_readback": True}


def handle(request):
    """uavf-control.py: allowlist GRAPHICS_SOFTWARE_X11; result.update(handle(request))."""
    if request.get("type") not in {"GRAPHICS_SOFTWARE_X11", "GRAPHICS_RENDERER_PROOF"} or set(request) != {"version", "id", "type"}:
        raise ValueError("Unsupported graphics operation")
    try:
        if request["type"] == "GRAPHICS_RENDERER_PROOF":
            return verify_software_renderer()
        return select_software()
    except (OSError, ValueError) as error:
        return {"ok": False, "error": "Software profile: " + str(error)}
