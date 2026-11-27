"""No-network fixtures for the non-installing host-tool bootstrap."""
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location(
    "host_tools", Path(__file__).with_name("host-tools.py"))
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class HostToolsTest(unittest.TestCase):
    def run_bootstrap(self, output, payload=b"fixture", arch="amd64"):
        expected = b"fixture"

        def metadata(command, **kwargs):
            name = command[-1]
            return (f"Package: {name}\nArchitecture: {arch}\nVersion: fixture\n"
                    f"Filename: pool/test/{name}.deb\nSize: {len(expected)}\n"
                    f"SHA256: {hashlib.sha256(expected).hexdigest()}\n\n")

        with patch.object(sys, "argv", ["host-tools.py", "--output", str(output)]), \
                patch.object(module.subprocess, "check_output", side_effect=metadata), \
                patch.object(module.urllib.request, "urlopen",
                             side_effect=lambda *a, **k: io.BytesIO(payload)), \
                patch.object(module.subprocess, "run") as extract:
            module.main()
            return extract.call_args_list

    def test_extract_only_and_ledger(self):
        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp) / "tools"
            calls = self.run_bootstrap(output)
            self.assertEqual(len(calls), 5)
            for call in calls:
                self.assertEqual(call.args[0][:2], ["dpkg-deb", "--extract"])
                self.assertEqual(call.args[0][-1], str(output))
                self.assertTrue(call.kwargs["check"])
            ledger = json.loads((output / "host-tools.json").read_text())
            self.assertEqual([r["package"] for r in ledger],
                             ["make", "nasm", "acpica-tools", "uuid-dev", "libuuid1"])

    def test_bad_hash_never_extracts(self):
        with tempfile.TemporaryDirectory() as temp:
            with self.assertRaisesRegex(SystemExit, "hash mismatch"):
                self.run_bootstrap(Path(temp) / "tools", payload=b"damaged")

    def test_existing_directory_refused(self):
        with tempfile.TemporaryDirectory() as temp:
            with self.assertRaisesRegex(SystemExit, "fresh directory"):
                self.run_bootstrap(Path(temp))

    def test_wrong_architecture_refused(self):
        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp) / "tools"
            with self.assertRaisesRegex(SystemExit, "amd64"):
                self.run_bootstrap(output, arch="arm64")
            self.assertFalse(output.exists())


if __name__ == "__main__":
    unittest.main()
