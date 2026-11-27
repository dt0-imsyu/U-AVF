"""Execute build.sh's actual Python preflight on disposable fixture trees."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("build.sh").read_text()
PREFLIGHT = SCRIPT.split("<<'PY'\n", 1)[1].split("\nPY\n", 1)[0]


class PreflightTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.workspace = self.root / "workspace"
        self.area = self.root / "candidate"
        self.workspace.mkdir()
        self.area.mkdir()
        self.source = self.workspace / "module.c"
        self.source.write_bytes(b"candidate")
        manifest = json.dumps({"files": {"module.c": {
            "candidate_sha256": hashlib.sha256(b"candidate").hexdigest()}}}).encode()
        (self.area / "manifest.json").write_bytes(manifest)
        (self.workspace / "compat125-stage.json").write_text(json.dumps({
            "manifest_sha256": hashlib.sha256(manifest).hexdigest()}))
        tools = self.workspace / "BaseTools"
        (tools / "Conf").mkdir(parents=True)
        self.original_script = tools / "script.sh"
        self.original_script.write_bytes(b"#!/bin/sh\r\nexit 0\r\n")
        (self.workspace / "Conf").mkdir()
        for name in ("tools_def", "target", "build_rule"):
            (tools / "Conf" / (name + ".template")).write_bytes(name.encode())
            (self.workspace / "Conf" / (name + ".txt")).write_bytes(b"C:/old/windows/path.cmd")

    def tearDown(self):
        self.temp.cleanup()

    def run_preflight(self):
        return subprocess.run([sys.executable, "-B", "-c", PREFLIGHT,
                               str(self.workspace), str(self.area)],
                              text=True, capture_output=True)

    def test_actual_templates_and_separate_tools_copy(self):
        result = self.run_preflight()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.original_script.read_bytes(), b"#!/bin/sh\r\nexit 0\r\n")
        host = self.workspace / "compat125-hosttools"
        self.assertEqual((host / "script.sh").read_bytes(), b"#!/bin/sh\nexit 0\n")
        self.assertEqual(self.source.read_bytes(), b"candidate")
        ledger = json.loads((self.workspace / "compat125-conf.json").read_text())
        for name in ("tools_def", "target", "build_rule"):
            content = (self.workspace / "Conf" / (name + ".txt")).read_bytes()
            self.assertEqual(content, name.encode())
            self.assertEqual(ledger[name + ".txt"]["after_sha256"],
                             hashlib.sha256(content).hexdigest())

    def test_stale_manifest_refused(self):
        (self.area / "manifest.json").write_bytes(b"{}")
        result = self.run_preflight()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("staged manifest is stale", result.stderr)
        self.assertFalse((self.workspace / "compat125-hosttools").exists())

    def test_modified_module_refused(self):
        self.source.write_bytes(b"changed")
        result = self.run_preflight()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("staged candidate mismatch", result.stderr)

    def test_existing_build_refused(self):
        (self.workspace / "Build").mkdir()
        result = self.run_preflight()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Build exists", result.stderr)

    def test_existing_host_output_refused(self):
        (self.workspace / "compat125-hosttools").mkdir()
        result = self.run_preflight()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("host-tools output exists", result.stderr)


if __name__ == "__main__":
    unittest.main()
