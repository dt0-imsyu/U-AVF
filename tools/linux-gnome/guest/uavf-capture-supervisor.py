#!/usr/bin/env python3
"""Keep native capture crashes/hangs outside the vsock/input/encoder owner."""
import importlib.util
import contextlib
import os
from pathlib import Path
import queue
import runpy
import struct
import subprocess
import sys
import threading
import time

HEADER = struct.Struct("<IQ")
MAX_FRAME = 4096 * 4096 * 4 + 8
OUTPUT = sys.stdout.buffer


class CaptureProcess:
    def __init__(self, mode, env=None, timeout=8, max_restarts=3, command=None):
        self.command = command or [sys.executable, str(Path(__file__).resolve()), "--worker", mode]
        self.env = env
        self.timeout = timeout
        self.max_restarts = max_restarts
        self.restarts = 0
        self.child = None

    def _start(self):
        self.messages = queue.Queue(maxsize=2)
        self.cancel = threading.Event()
        self.child = subprocess.Popen(self.command, env=self.env, stdin=subprocess.PIPE,
                                      stdout=subprocess.PIPE, stderr=None, close_fds=True)
        child, messages, cancel = self.child, self.messages, self.cancel

        def read():
            def exact(size):
                result = bytearray()
                while len(result) < size:
                    part = child.stdout.read(size - len(result))
                    if not part:
                        raise EOFError("CAPTURE_CHILD_EOF")
                    result.extend(part)
                return bytes(result)

            try:
                while not cancel.is_set():
                    size, stamp = HEADER.unpack(exact(HEADER.size))
                    if not 0 < size <= MAX_FRAME:
                        raise ValueError("CAPTURE_CHILD_SIZE_INVALID")
                    message = (exact(size), stamp)
                    while not cancel.is_set():
                        try:
                            messages.put(message, timeout=.1)
                            break
                        except queue.Full:
                            continue
            except Exception as error:
                while not cancel.is_set():
                    try:
                        messages.put(error, timeout=.1)
                        break
                    except queue.Full:
                        continue
        self.reader = threading.Thread(target=read, daemon=True, name="capture-child-reader")
        self.reader.start()

    def next_frame(self, request=False, *, wait_for_recovery=True):
        while True:
            try:
                if self.child is None:
                    self._start()
                if request:
                    self.child.stdin.write(b"F")
                    self.child.stdin.flush()
                try:
                    result = self.messages.get(timeout=self.timeout)
                except queue.Empty:
                    raise TimeoutError("CAPTURE_CHILD_TIMEOUT")
                if isinstance(result, Exception):
                    raise result
                return result
            except (OSError, ValueError, TimeoutError, EOFError) as error:
                self.close()
                if not wait_for_recovery:
                    raise
                if self.restarts >= self.max_restarts:
                    # The graphical session may simply not have drawn yet; a
                    # CPU-only GNOME on llvmpipe needs minutes. Reset the budget
                    # and keep waiting instead of tearing down the vsock bridge,
                    # which would leave the host without any display for the
                    # rest of the session.
                    self.restarts = 0
                    print("CAPTURE_RECOVERY_WAITING reason=%s" % error,
                          file=sys.stderr, flush=True)
                    time.sleep(2)
                    continue
                self.restarts += 1
                print("CAPTURE_RECOVERY restart=%d reason=%s" % (self.restarts, error),
                      file=sys.stderr, flush=True)

    def close(self):
        child, self.child = self.child, None
        if child is None:
            return
        self.cancel.set()
        if child.poll() is None:
            child.kill()
        child.wait(timeout=2)
        # The reader owns stdout until the killed child closes it.
        self.reader.join(2)
        child.stdin.close()
        if not self.reader.is_alive():
            child.stdout.close()


def emit(data, stamp):
    if not 0 < len(data) <= MAX_FRAME:
        raise ValueError("CAPTURE_OUTPUT_SIZE_INVALID")
    OUTPUT.write(HEADER.pack(len(data), stamp) + data)
    OUTPUT.flush()


def worker(mode):
    here = Path(__file__).resolve().parent
    if mode == "encoded":
        size = tuple(map(int, os.environ["UAVF_CAPTURE_SIZE"].split("x")))
        with contextlib.redirect_stdout(sys.stderr):
            runpy.run_path(str(here / "uavf-encoded-capture.py"), init_globals={
                "frame_consumer": emit, "stream_stop_event": threading.Event(),
                "expected_stream_size": size, "damage_sync": True,
                "async_readback": True, "persistent_stream": True})
    elif mode in ("raw", "raw-session"):
        spec = importlib.util.spec_from_file_location("frame_bridge", here / "winavf-frame-bridge.py")
        bridge = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(bridge)
        while sys.stdin.buffer.read(1):
            # The encoded service already discovered the GDM session and
            # dropped privileges to its owner before starting this worker.
            env = os.environ if mode == "raw-session" else bridge.find_display(allow_greeter=True)
            if env is None:
                raise RuntimeError("CAPTURE_SESSION_UNAVAILABLE")
            width, height, pixels = bridge.capture_x11(env)
            if not 0 < width <= 4096 or not 0 < height <= 4096 or len(pixels) != width * height * 4:
                raise ValueError("CAPTURE_RAW_SIZE_INVALID")
            emit(struct.pack("<II", width, height) + pixels, time.monotonic_ns())
    else:
        raise ValueError("CAPTURE_MODE_INVALID")


if __name__ == "__main__":
    if len(sys.argv) != 3 or sys.argv[1] != "--worker":
        raise SystemExit("worker invocation required")
    worker(sys.argv[2])
