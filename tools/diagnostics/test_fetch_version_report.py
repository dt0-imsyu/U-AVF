#!/usr/bin/env python3
"""Unit tests for tools/diagnostics/fetch_version_report.py and firestore.indexes.json."""

from __future__ import annotations

import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "tools" / "diagnostics" / "fetch_version_report.py"
INDEXES = REPO_ROOT / "firestore.indexes.json"


MOCK_DATASET = {
    "diagnostic_reports": [
        {
            "reportId": "2027-01-01_10-00-00_001_aaaa00000001",
            "createdAt": "2027-01-01T10:00:00Z",
            "appVersion": "1.3.0",
            "versionCode": 200,
            "guestOs": "ubuntu",
            "graphicsProfile": "llvmpipe",
            "vcpuCount": 4,
            "vmRamMb": 4096,
            "stage": "ubuntu_white_screen",
            "errorCode": "UBUNTU_X11_CAPTURE_UNAVAILABLE",
            "errorSignature": "ubuntu:ubuntu_white_screen:ubuntu_x11_capture_unavailable:llvmpipe",
            "deviceModel": "SM-X736B",
            "manufacturer": "samsung",
            "soc": "MediaTek MT6991",
            "gpuRenderer": "Mali-G925",
            "androidApi": 36,
            "totalRamGb": 12,
            "exitReason": "none",
            "logTail": "[vm_events]\nVirtual machine created -> GDM started\n[guest_console]\nCAPTURE_SESSION_UNAVAILABLE\nwhite screen detected on :0",
        },
        {
            "reportId": "2027-01-01_10-15-00_002_aaaa00000002",
            "createdAt": "2027-01-01T10:15:00Z",
            "appVersion": "1.3.0",
            "versionCode": 200,
            "guestOs": "ubuntu",
            "graphicsProfile": "llvmpipe",
            "vcpuCount": 4,
            "vmRamMb": 4096,
            "stage": "ubuntu_white_screen",
            "errorCode": "UBUNTU_X11_CAPTURE_UNAVAILABLE",
            "errorSignature": "ubuntu:ubuntu_white_screen:ubuntu_x11_capture_unavailable:llvmpipe",
            "deviceModel": "Pixel 9 Pro",
            "manufacturer": "google",
            "soc": "Google Tensor G4",
            "gpuRenderer": "Mali-G715",
            "androidApi": 36,
            "totalRamGb": 16,
            "exitReason": "none",
            "logTail": "[guest_console]\nStarted gdm.service\nCAPTURE_SESSION_UNAVAILABLE on Xorg :0",
        },
        {
            "reportId": "2027-01-01_10-30-00_003_aaaa00000003",
            "createdAt": "2027-01-01T10:30:00Z",
            "appVersion": "1.3.0",
            "versionCode": 200,
            "guestOs": "ubuntu",
            "graphicsProfile": "llvmpipe",
            "vcpuCount": 8,
            "vmRamMb": 4096,
            "stage": "multicore_boot",
            "errorCode": "MULTICORE_KERNEL_STALL",
            "errorSignature": "ubuntu:multicore_boot:multicore_kernel_stall:vcpu8",
            "deviceModel": "24129PN74G",
            "manufacturer": "xiaomi",
            "soc": "MediaTek MT6991",
            "gpuRenderer": "Mali-G925",
            "androidApi": 36,
            "totalRamGb": 12,
            "exitReason": "none",
            "logTail": "[guest_console]\nrcu_sched self-detected stall on CPU 4\nwatchdog: BUG: soft lockup - CPU#4 stuck for 26s",
        },
        {
            "reportId": "2027-01-01_10-45-00_004_aaaa00000004",
            "createdAt": "2027-01-01T10:45:00Z",
            "appVersion": "1.3.0",
            "versionCode": 200,
            "guestOs": "windows",
            "graphicsProfile": "mavk",
            "vcpuCount": 8,
            "vmRamMb": 4096,
            "stage": "lmkd_kill",
            "errorCode": "LMKD_MAVK_KILL",
            "errorSignature": "windows:lmkd_kill:lmkd_mavk_kill",
            "deviceModel": "SM-X736B",
            "manufacturer": "samsung",
            "soc": "MediaTek MT6991",
            "gpuRenderer": "Mali-G925",
            "androidApi": 36,
            "totalRamGb": 12,
            "exitReason": "REASON_LOW_MEMORY|proc=:mavk|pss=4120MB|rss=4380MB",
            "logTail": "[exit_reasons]\nREASON_LOW_MEMORY|proc=:mavk|status=9|pss=4120MB|rss=4380MB\n[mavk]\nMAVK_EXIT=137",
        },
        {
            "reportId": "2027-01-01_11-00-00_005_aaaa00000005",
            "createdAt": "2027-01-01T11:00:00Z",
            "appVersion": "1.2.5",
            "versionCode": 190,
            "guestOs": "windows",
            "graphicsProfile": "h264",
            "vcpuCount": 8,
            "vmRamMb": 4096,
            "stage": "windows_boot",
            "errorCode": "KD_STATUS_C0000005",
            "errorSignature": "windows:windows_boot:kd_status_c0000005",
            "deviceModel": "SM-X736B",
            "manufacturer": "samsung",
            "soc": "MediaTek MT6991",
            "gpuRenderer": "Mali-G925",
            "androidApi": 36,
            "totalRamGb": 12,
            "exitReason": "none",
            "logTail": "old version should be filtered out",
        },
    ],
    "avf_snapshots": [
        {
            "snapshotId": "2027-01-01_09-00-00_001_bbbb00000001",
            "createdAt": "2027-01-01T09:00:00Z",
            "appVersion": "1.3.0",
            "versionCode": 200,
            "guestOs": "none",
            "graphicsProfile": "mavk",
            "vcpuCount": 8,
            "vmRamMb": 4096,
            "avfPassed": True,
            "status": "COMPATIBLE",
            "stage": "all_passed",
            "errorCode": "OK",
            "errorSignature": "none:all_passed:ok",
            "deviceModel": "SM-X736B",
            "manufacturer": "samsung",
            "soc": "MediaTek MT6991",
            "gpuRenderer": "Mali-G925",
            "androidApi": 36,
            "totalRamGb": 12,
            "avfModuleVersion": "360000000/16",
            "avfSnapshotHash": "a" * 64,
            "logTail": "[avf_stages]\nandroid_avf=PASS\nvm_create=PASS\nlinux_kernel=PASS",
        },
        {
            "snapshotId": "2027-01-01_09-10-00_002_bbbb00000002",
            "createdAt": "2027-01-01T09:10:00Z",
            "appVersion": "1.3.0",
            "versionCode": 200,
            "guestOs": "none",
            "graphicsProfile": "virgl",
            "vcpuCount": 8,
            "vmRamMb": 4096,
            "avfPassed": False,
            "status": "NEEDS_WORK",
            "stage": "multicore_boot",
            "errorCode": "CPU_TOPOLOGY_TIMEOUT",
            "errorSignature": "none:multicore_boot:cpu_topology_timeout:vcpu8",
            "deviceModel": "24129PN74G",
            "manufacturer": "xiaomi",
            "soc": "MediaTek MT6991",
            "gpuRenderer": "Mali-G925",
            "androidApi": 36,
            "totalRamGb": 12,
            "avfModuleVersion": "360000000/16",
            "avfSnapshotHash": "b" * 64,
            "logTail": "[avf_stages]\ncpu=TIMEOUT code=CPU_TOPOLOGY_TIMEOUT",
        },
    ],
}


class FetchVersionReportTest(unittest.TestCase):
    def test_firestore_indexes_json_contains_required_indexes(self) -> None:
        data = json.loads(INDEXES.read_text(encoding="utf-8"))
        indexes = data["indexes"]

        def has_index(group: str, fields: list[tuple[str, str]]) -> bool:
            for idx in indexes:
                if idx["collectionGroup"] != group:
                    continue
                got = [(f["fieldPath"], f["order"]) for f in idx["fields"]]
                if got == fields:
                    return True
            return False

        for group in ("diagnostic_reports", "avf_snapshots"):
            self.assertTrue(
                has_index(group, [("appVersion", "ASCENDING"), ("createdAt", "DESCENDING")]),
                f"Missing (appVersion, createdAt) index for {group}",
            )
            self.assertTrue(
                has_index(
                    group,
                    [
                        ("appVersion", "ASCENDING"),
                        ("guestOs", "ASCENDING"),
                        ("stage", "ASCENDING"),
                        ("createdAt", "DESCENDING"),
                    ],
                ),
                f"Missing (appVersion, guestOs, stage, createdAt) index for {group}",
            )
            self.assertTrue(
                has_index(
                    group,
                    [
                        ("appVersion", "ASCENDING"),
                        ("errorSignature", "ASCENDING"),
                        ("createdAt", "DESCENDING"),
                    ],
                ),
                f"Missing (appVersion, errorSignature, createdAt) index for {group}",
            )

    def test_generates_summary_and_cluster_logs(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            mock_file = tmp_path / "mock.json"
            mock_file.write_text(json.dumps(MOCK_DATASET), encoding="utf-8")
            out_root = tmp_path / "reports"

            res = subprocess.run(
                [
                    sys.executable,
                    str(SCRIPT),
                    "--version",
                    "1.3.0",
                    "--days",
                    "0",
                    "--mock-input",
                    str(mock_file),
                    "--output-root",
                    str(out_root),
                ],
                check=True,
                capture_output=True,
                text=True,
            )
            meta = json.loads(res.stdout)
            self.assertEqual(meta["diagnosticReports"], 4)
            self.assertEqual(meta["avfSnapshots"], 2)
            self.assertEqual(meta["clusters"], 3)

            version_dir = out_root / "1.3.0"
            summary_md = (version_dir / "SUMMARY.md").read_text(encoding="utf-8")
            summary_json = json.loads((version_dir / "summary.json").read_text(encoding="utf-8"))

            # Top cluster must be Ubuntu white screen with 2 cases across 2 distinct devices
            top = summary_json["topClusters"][0]
            self.assertEqual(top["stage"], "ubuntu_white_screen")
            self.assertEqual(top["count"], 2)
            self.assertEqual(top["uniqueDevices"], 2)
            self.assertEqual(len(top["sampleLogs"]), 2)
            for rel_log in top["sampleLogs"]:
                self.assertTrue((version_dir / rel_log).is_file())

            self.assertIn("ubuntu_white_screen", summary_md)
            self.assertIn("multicore_boot", summary_md)
            self.assertIn("lmkd_kill", summary_md)
            self.assertIn("SM-X736B", summary_md)
            self.assertIn("AVF Snapshots Summary", summary_md)
            self.assertNotIn("old version should be filtered out", summary_md)

    def test_os_filter(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            mock_file = tmp_path / "mock.json"
            mock_file.write_text(json.dumps(MOCK_DATASET), encoding="utf-8")
            out_root = tmp_path / "reports"

            res = subprocess.run(
                [
                    sys.executable,
                    str(SCRIPT),
                    "--version",
                    "1.3.0",
                    "--os",
                    "windows",
                    "--days",
                    "0",
                    "--mock-input",
                    str(mock_file),
                    "--output-root",
                    str(out_root),
                ],
                check=True,
                capture_output=True,
                text=True,
            )
            meta = json.loads(res.stdout)
            self.assertEqual(meta["diagnosticReports"], 1)
            self.assertEqual(meta["clusters"], 1)


if __name__ == "__main__":
    unittest.main()
