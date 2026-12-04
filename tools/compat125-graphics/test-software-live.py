#!/usr/bin/env python3
"""Host-only builder policy tests. No VM, ISO, or installed media access."""
import importlib.util
import argparse
import json
from pathlib import Path
import re
import sys
import unittest

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("software_builder", HERE / "build-software-live.py")
builder = importlib.util.module_from_spec(spec)
spec.loader.exec_module(builder)
CANDIDATE = None


class SoftwareLive(unittest.TestCase):
    def test_allowlist_rejects_unrelated_boot_or_xorg_mutation(self):
        for path in ("init", "etc/X11/xorg.conf", "autoinstall.yaml", "usr/local/sbin/uavf-install-runtime.sh"):
            with self.subTest(path=path), self.assertRaises(ValueError):
                builder.audit_delta({path: b"released"}, {path: b"changed"}, {})

    def test_no_release_entry_can_be_removed(self):
        with self.assertRaises(ValueError):
            builder.audit_delta({builder.HOOK: b"released"}, {}, {})

    def test_additions_require_payload_readback(self):
        name = "usr/local/sbin/uavf-capture-supervisor.py"
        self.assertEqual(builder.audit_delta({}, {name: b"worker"}, {name: b"worker"}), [name])
        with self.assertRaises(ValueError):
            builder.audit_delta({}, {name: b"wrong"}, {name: b"worker"})

    def test_release_hook_only_fixed_root_and_run_copy(self):
        anchor = b'  chmod 0755 "$rootfs/usr/local/sbin/uavf-control.py"\n'
        original = b"#!/bin/sh\n" + anchor + b"echo retained\n"
        patched = builder.patch_hook(original)
        self.assertTrue(patched.startswith(b"#!/bin/sh\n" + anchor))
        self.assertIn(b"echo retained\n", patched)
        self.assertIn(b'"$rootfs/usr/local/sbin/$name"', patched)
        self.assertIn(b'"/run/$name"', patched)
        for forbidden in (b"SWcursor", b"/etc/X11", b"autoinstall", b"mkfs", b"/dev/vda"):
            self.assertNotIn(forbidden, patched)
        with self.assertRaises(ValueError):
            builder.patch_hook(b"unknown release hook")

    def test_cursor_probe_is_scoped_to_virtio_modesetting(self):
        hook = builder.configure_software_cursor(b"#!/bin/sh\n")
        self.assertIn(b'MatchDriver "virtio_gpu"', hook)
        self.assertIn(b'Option "SWcursor" "true"', hook)
        self.assertIn(b'91-uavf-software-cursor.conf', hook)
        self.assertNotIn(b"/dev/vda", hook)

    def test_xvnc_uses_unprivileged_live_session(self):
        hook = builder.configure_software_xvnc(b"#!/bin/sh\n")
        runner = (builder.GUEST / "uavf-software-xvnc.sh").read_text(encoding="utf-8")
        self.assertIn(b"User=ubuntu", hook)
        self.assertIn(b"RuntimeDirectoryMode=0700", hook)
        self.assertIn(b"/run/uavf-xvnc-enabled", hook)
        self.assertNotIn(b"/dev/vda", hook)
        self.assertIn("-localhost", runner)
        self.assertIn("-rendernode ''", runner)
        self.assertIn('-auth "$XAUTHORITY"', runner)
        self.assertIn("uavf_run_software_gnome", runner)
        renderer = (builder.GUEST / "uavf-llvmpipe-env.sh").read_text(encoding="utf-8")
        self.assertIn("gnome-session --session=ubuntu", renderer)

    def test_try_live_skips_installer_without_affecting_installer_media(self):
        command = b"ExecStart=/bin/sh /usr/local/sbin/uavf-software-xvnc.sh"
        self.assertIn(command + b" --try-only\n", builder.configure_software_xvnc(b"", try_only=True))
        self.assertIn(command + b"\n", builder.configure_software_xvnc(b""))
        runner = (builder.GUEST / "uavf-software-xvnc.sh").read_text(encoding="utf-8")
        self.assertIn('if [ "${1:-}" = "--try-only" ]; then', runner)
        self.assertIn("ConditionPathExists=!/run/uavf-xvnc-enabled", runner)

    def test_gdm_lets_mesa_select_the_software_driver(self):
        hook = builder.patch_hook(b'  chmod 0755 "$rootfs/usr/local/sbin/uavf-control.py"\n')
        self.assertIn(b"Environment=LIBGL_ALWAYS_SOFTWARE=1", hook)
        self.assertIn(b"UnsetEnvironment=GALLIUM_DRIVER", hook)
        self.assertNotIn(b"Environment=GALLIUM_DRIVER=", hook)

    def test_software_profile_avoids_protected_paths_and_gdm_restart(self):
        """The control unit runs with ProtectSystem=full; only /run is writable.

        The Live image already uses GDM on X11, so restarting it was both
        unnecessary and the reason every request failed with OSError.
        """
        source = (builder.GUEST / "uavf-graphics-profile.py").read_text()
        code = "\n".join(line for line in source.splitlines() if not line.lstrip().startswith("#"))
        # Reading unit state is fine; mutating protected paths or services is not.
        for forbidden in ("/run/systemd/system", "/etc/X11", "daemon-reload",
                          '"restart"', "systemctl restart"):
            self.assertNotIn(forbidden, code)
        self.assertIn("/dev/shm/uavf", code)
        self.assertIn("software-x11", code)
        bridge = (builder.GUEST / "winavf-frame-bridge.py").read_text()
        self.assertIn("/dev/shm/uavf", bridge)

    def test_isolated_capture_receives_the_x11_session_environment(self):
        """XAUTHORITY lives in the child process, not in the parent dict."""
        bridge = (builder.GUEST / "winavf-frame-bridge.py").read_text()
        self.assertIn('capture_supervisor("raw", env=child_env)', bridge)
        self.assertIn('child_env["UAVF_CAPTURE_COMPOSITE_OVERLAY"] = "1"', bridge)

    def test_diagnostics_run_in_the_resident_bridge_not_the_socket_unit(self):
        """uavf-control@ is Accept=yes: its process exits right after the reply."""
        helper = (builder.GUEST / "uavf-graphics-profile.py").read_text()
        self.assertNotIn("def diagnose(", helper)
        bridge = (builder.GUEST / "winavf-frame-bridge.py").read_text()
        self.assertIn("def graphics_diagnostics(", bridge)
        self.assertIn("UAVF_DIAG ", bridge)
        for probe in ("xdpyinfo", "xwininfo", "journalctl", "GALLIUM_DRIVER", "llvmpipe_dri"):
            self.assertIn(probe, bridge)

    def test_graphics_diagnostics_are_bounded_and_off_the_reply_path(self):
        """A 3 s UCTL exchange must not wait for journalctl or xdpyinfo."""
        source = (builder.GUEST / "uavf-graphics-profile.py").read_text()
        # Profile selection must remain fast. The separate explicit renderer
        # proof has its own bounded subprocess budget.
        select = source.split("def select_software(", 1)[1].split("def verify_software_renderer(", 1)[0]
        for blocking in ("journalctl", "xdpyinfo", "xwininfo", "subprocess"):
            self.assertNotIn(blocking, select)

    def test_capture_recovery_never_tears_down_the_display_bridge(self):
        """A CPU-only session can need minutes before its first drawable."""
        supervisor = (builder.GUEST / "uavf-capture-supervisor.py").read_text()
        self.assertNotIn('raise RuntimeError("CAPTURE_RECOVERY_EXHAUSTED', supervisor)
        self.assertIn("CAPTURE_RECOVERY_WAITING", supervisor)

    def test_all_packaged_python_sources_compile(self):
        for name in ("uavf-control.py", "uavf-graphics-profile.py", "uavf-renderer-proof.py", "uavf-capture-supervisor.py",
                     "winavf-frame-bridge.py", "uavf-encoded-display.py"):
            compile((builder.GUEST / name).read_bytes(), name, "exec")

    def test_installed_software_preflight_precedes_media_and_recovery(self):
        source = (builder.ROOT / "android-app/src/com/example/winavf/UbuntuLaunchFlow.java").read_text()
        resume = source.split("void resumeOrRepair()", 1)[1].split("void startPersistent(", 1)[0]
        self.assertLess(resume.index("GraphicsProfile.requireInstalledSupport"),
                        resume.index("workspace.inspectInstalledForResume"))
        prepared = source.split("private void startPreparedWorkspace(", 1)[1].split("void startLive(", 1)[0]
        self.assertLess(prepared.index("GraphicsProfile.requireInstalledSupport"),
                        prepared.index("workspace.prepare("))
        # The guest profile is applied by the persistent control worker after boot,
        # so the launch path must never block on it or attach the display after it.
        self.assertNotIn("configureGuestGraphics(vm)", prepared)
        self.assertIn("scheduleGuestGraphics(vm)", prepared)
        self.assertLess(prepared.index("scheduleGuestGraphics(vm)"),
                        prepared.index("host.attachDisplay(vm)"))
        live = source.split("private void startPreparedLive(", 1)[1].split("private Object configuration(", 1)[0]
        self.assertNotIn("configureGuestGraphics(vm)", live)
        self.assertLess(live.index("scheduleGuestGraphics(vm)"), live.index("host.attachDisplay(vm)"))
        services = (builder.ROOT / "android-app/src/com/example/winavf/UbuntuGuestServices.java").read_text()
        self.assertIn('exchange("GRAPHICS_SOFTWARE_X11")', services)
        self.assertIn("selectSoftwareProfile(vm)", services)

    def test_candidate_overlay_and_java_literal(self):
        if CANDIDATE is None:
            self.skipTest("Pass --candidate-dir for built artifact validation")
        manifest = json.loads((CANDIDATE / "overlay-manifest.json").read_text())
        self.assertEqual(manifest["baseline_apk_sha256"], builder.RELEASE_SHA)
        software = [entry for entry in manifest["assets"] if entry["path"] == "assets/" + builder.ASSET]
        self.assertEqual(len(software), 1)
        entry = software[0]
        self.assertEqual(entry["path"], "assets/" + builder.ASSET)
        self.assertEqual(entry["file"], builder.ASSET)
        data = (CANDIDATE / entry["file"]).read_bytes()
        self.assertEqual(len(data), entry["bytes"])
        self.assertEqual(entry["bytes"], 134217728)
        self.assertEqual(builder.sha(data), entry["sha256"])
        source = (builder.ROOT / "android-app/src/com/example/winavf/storage/UbuntuLiveMedia.java").read_text()
        match = re.search(r'"' + re.escape(builder.ASSET) + r'", "([0-9A-F]{64})"', source)
        self.assertIsNotNone(match)
        report = json.loads((CANDIDATE / "graphics-build-report.json").read_text())
        if not (report.get("software_cursor") or report.get("software_xvnc")):
            self.assertEqual(match.group(1), entry["sha256"])
        self.assertFalse(report["desktop_verified"])
        self.assertFalse(report["hardware_tested"])
        self.assertFalse(report["iso_or_user_disks_opened"])
        changed = set(report["changed_initrd_entries"])
        if report["baseline_asset"] == builder.ASSET:
            if report.get("software_xvnc"):
                allowed = builder.WHITELIST | {"usr/local/sbin/uavf-software-xvnc.sh",
                                               "usr/local/sbin/uavf-llvmpipe-env.sh",
                                               "usr/local/sbin/winavf-Xtigervnc"}
                self.assertIn("usr/local/sbin/uavf-software-xvnc.sh", changed)
            else:
                allowed = builder.WHITELIST if report.get("software_cursor") else builder.WHITELIST - {builder.HOOK}
            self.assertLessEqual(changed, allowed)
            if report.get("software_cursor"):
                self.assertIn(builder.HOOK, changed)
            self.assertIn("usr/local/sbin/winavf-frame-bridge.py", changed)
            self.assertIn("usr/local/sbin/uavf-capture-supervisor.py", changed)
            self.assertIn("/EFI/EDK2/QEMU_EFI.fd", report["unchanged_esp_files"])
        else:
            self.assertEqual(changed, builder.WHITELIST)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--candidate-dir", type=Path)
    args, remaining = parser.parse_known_args()
    CANDIDATE = args.candidate_dir
    unittest.main(argv=[sys.argv[0]] + remaining)
