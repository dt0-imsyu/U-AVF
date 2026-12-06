#!/usr/bin/env python3
"""Verify byte integrity, half-close and descriptor refusal on local stream sockets."""
import array
import socket
import subprocess
import sys
import tempfile
from pathlib import Path


def exercise(relay, sender=None):
    with tempfile.TemporaryDirectory() as temp, socket.socket(socket.AF_UNIX) as listener:
        path = str(Path(temp) / "mali.sock")
        listener.bind(path)
        listener.listen()
        listener.settimeout(3)
        vm, channel = socket.socketpair()
        with vm, channel:
            vm.settimeout(3)
            with subprocess.Popen([relay, str(channel.fileno()), path], stderr=subprocess.PIPE,
                                  pass_fds=(channel.fileno(),)) as process:
                channel.close()
                with listener.accept()[0] as server:
                    server.settimeout(3)
                    if sender is None:
                        request = b"VKB2" + bytes(range(256)) * 128
                        vm.sendall(request)
                        vm.shutdown(socket.SHUT_WR)
                        with server.makefile("rb") as reader:
                            assert reader.read() == request
                        server.sendall(b"VKB2-reply")
                        server.shutdown(socket.SHUT_WR)
                        with vm.makefile("rb") as reader:
                            assert reader.read() == b"VKB2-reply"
                    else:
                        source, destination = (vm, server) if sender == "vm" else (server, vm)
                        with open("/dev/null", "rb") as handle:
                            source.sendmsg([b"must-not-cross"], [(socket.SOL_SOCKET, socket.SCM_RIGHTS,
                                                                array.array("i", [handle.fileno()]))])
                        assert destination.recv(64) == b""
                _, error = process.communicate(timeout=3)
                if sender is None:
                    assert process.returncode == 0 and not error, error
                else:
                    assert process.returncode == 1 and b"not supported" in error, error


if __name__ == "__main__":
    for peer in (None, "vm", "server"):
        exercise(sys.argv[1], peer)
    print("MaliBridge AVF relay: byte integrity, half-close and FD rejection passed")
