#!/usr/bin/env python3
"""Host-only fault injection: never opens a VM, X server, or guest/user disk."""
import importlib.util
import io
import json
import os
from pathlib import Path
import struct
import sys
import tempfile
import time
import unittest
import types
from unittest import mock

HERE = Path(__file__).resolve().parent


def load(name):
    spec = importlib.util.spec_from_file_location(name.replace("-", "_"), HERE / "guest" / (name + ".py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


supervisor = load("uavf-capture-supervisor")
graphics = load("uavf-graphics-profile")
with mock.patch.dict(sys.modules, {"fcntl": types.SimpleNamespace()}):
    control = load("uavf-control")


class CaptureRecovery(unittest.TestCase):
    def child(self, code, **kwargs):
        return supervisor.CaptureProcess("test", timeout=.2, max_restarts=1,
                                         command=[sys.executable, "-c", code], **kwargs)

    def test_success(self):
        with_frame = "import sys,struct;sys.stdout.buffer.write(struct.pack('<IQ',4,123)+b'BGRA');sys.stdout.buffer.flush()"
        child = self.child(with_frame)
        try:
            self.assertEqual(child.next_frame(), (b"BGRA", 123))
        finally:
            child.close()

    def test_hang_partial_header_partial_payload_crash_and_oversize_are_bounded(self):
        faults = [
            "import time;time.sleep(30)",
            "import sys,time;sys.stdout.buffer.write(b'x');sys.stdout.buffer.flush();time.sleep(30)",
            "import sys,time,struct;sys.stdout.buffer.write(struct.pack('<IQ',20,1)+b'x');sys.stdout.buffer.flush();time.sleep(30)",
            "import os;os._exit(17)",
            "import sys,struct;sys.stdout.buffer.write(struct.pack('<IQ',2**31,0));sys.stdout.buffer.flush()",
        ]
        for fault in faults:
            with self.subTest(fault=fault):
                child = self.child(fault)
                before = time.monotonic()
                try:
                    with self.assertRaises((OSError, ValueError, EOFError)):
                        child.next_frame(wait_for_recovery=False)
                    self.assertEqual(child.restarts, 0)
                    self.assertIsNone(child.child)
                    self.assertLess(time.monotonic() - before, 6)
                finally:
                    child.close()

    def test_restart_can_recover(self):
        with tempfile.TemporaryDirectory() as temporary:
            marker = str(Path(temporary) / "attempt")
            code = ("import pathlib,sys,struct;"
                    "p=pathlib.Path(" + repr(marker) + ");"
                    "first=not p.exists();p.write_text('attempt');"
                    "sys.exit(9) if first else None;"
                    "sys.stdout.buffer.write(struct.pack('<IQ',4,9)+b'BGRA');sys.stdout.buffer.flush()")
            child = self.child(code)
            try:
                self.assertEqual(child.next_frame(), (b"BGRA", 9))
                self.assertEqual(child.restarts, 1)
            finally:
                child.close()

    def test_encoded_software_worker_reuses_authenticated_session(self):
        pixels = b"\x00\x00\xff\xff"
        with mock.patch.object(supervisor.importlib.util, "spec_from_file_location") as make_spec:
            bridge = mock.Mock()
            bridge.find_display.side_effect = AssertionError("worker repeated session discovery")
            bridge.capture_x11.return_value = (1, 1, pixels)
            with mock.patch.object(supervisor.importlib.util, "module_from_spec", return_value=bridge), \
                    mock.patch.object(supervisor.sys, "stdin", types.SimpleNamespace(buffer=io.BytesIO(b"F"))), \
                    mock.patch.dict(os.environ, {"DISPLAY": ":0", "XAUTHORITY": "/run/user/120/gdm/Xauthority"}), \
                    mock.patch.object(supervisor, "emit") as emit:
                supervisor.worker("raw-session")
            make_spec.return_value.loader.exec_module.assert_called_once_with(bridge)
            bridge.capture_x11.assert_called_once_with(os.environ)
            self.assertEqual(emit.call_args.args[0], struct.pack("<II", 1, 1) + pixels)

    def test_software_configuration_is_runtime_scoped_and_idempotent(self):
        with tempfile.TemporaryDirectory() as temporary:
            state = Path(temporary) / "run/uavf"
            with mock.patch.object(graphics, "CANDIDATES", (state,)), mock.patch.object(
                    graphics.os, "geteuid", return_value=0, create=True):
                first = graphics.select_software()
                self.assertTrue(first["ok"])
                self.assertFalse(first["desktop_verified"])
                self.assertEqual(json.loads((state / graphics.NAME).read_text())["profile"], "software-x11")
                with mock.patch.object(graphics, "publish") as publish:
                    self.assertTrue(graphics.select_software()["ok"])
                    publish.assert_not_called()

    def test_nonroot_rejects_without_writes(self):
        with mock.patch.object(graphics.os, "geteuid", return_value=1000, create=True):
            self.assertFalse(graphics.select_software()["ok"])

    def test_control_graphics_allowlist_no_arbitrary_rpc(self):
        def read(request):
            data = json.dumps(request).encode()
            return control.read_message(io.BytesIO(control.HEADER.pack(b"UCTL", 1, 0, len(data)) + data))
        operation = {"version": 1, "id": 4, "type": "GRAPHICS_SOFTWARE_X11"}
        self.assertEqual(read(operation), operation)
        for kind in ("EXEC", "SHELL", "GRAPHICS_CUSTOM", "../../bin/sh"):
            with self.assertRaises(ValueError):
                read(dict(operation, type=kind))
        with mock.patch.object(control.os.path, "isfile", return_value=True), \
                mock.patch("runpy.run_path", return_value={"handle": lambda request: {
                    "ok": True, "graphics_profile": "software-x11", "desktop_verified": False}}) as helper:
            result = control.handle(operation)
            self.assertTrue(result["ok"])
            self.assertFalse(result["desktop_verified"])
            self.assertEqual(helper.call_args.args, (control.GRAPHICS_HELPER,))
            self.assertFalse(control.handle(dict(operation, command="touch /etc/X11/xorg.conf"))["ok"])
            self.assertEqual(helper.call_count, 1)
        with mock.patch.object(control.os.path, "isfile", return_value=False):
            self.assertFalse(control.handle(operation)["ok"])
        with self.assertRaises(ValueError):
            control.read_message(io.BytesIO(control.HEADER.pack(b"UCTL", 1, 0, control.MAX + 1)))

    def test_renderer_proof_requires_llvmpipe_and_verified_pixels(self):
        request = {"version": 1, "id": 5, "type": "GRAPHICS_RENDERER_PROOF"}
        with (
            mock.patch.object(Path, "is_file", return_value=True),
            mock.patch.object(graphics.subprocess, "run") as process,
        ):
            process.return_value.stdout = '{"renderer":"softpipe","pixel_readback":true}'
            self.assertFalse(graphics.handle(request)["ok"])
            process.return_value.stdout = '{"renderer":"llvmpipe","pixel_readback":false}'
            self.assertFalse(graphics.handle(request)["ok"])
            process.return_value.stdout = '{"renderer":"llvmpipe","pixel_readback":true}'
            self.assertTrue(graphics.handle(request)["ok"])
            with self.assertRaises(ValueError):
                graphics.handle(dict(request, command="invalid"))

    def test_software_failure_cleans_runtime_state(self):
        with tempfile.TemporaryDirectory() as temporary:
            blocked = Path(temporary) / "not-a-directory"
            blocked.touch()
            with mock.patch.object(graphics, "CANDIDATES", (blocked,)), mock.patch.object(
                    graphics.os, "geteuid", return_value=0, create=True):
                self.assertFalse(graphics.handle({"version": 1, "id": 1, "type": "GRAPHICS_SOFTWARE_X11"})["ok"])
                self.assertFalse((blocked / graphics.NAME).exists())


if __name__ == "__main__":
    unittest.main()
