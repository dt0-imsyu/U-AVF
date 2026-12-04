"""Fixtures for candidate payload comparison. Disposable ZIPs only."""
import hashlib
from pathlib import Path
import tempfile
import unittest
import zipfile

import importlib.util

SPEC = importlib.util.spec_from_file_location(
    'verify', Path(__file__).with_name('verify-compat125-candidate.py'))
module = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(module)

BASELINE = 'A2D177F49A91B8BA767445EBFC2DE8D905C848DC657593B8C0894FE0CABE6C63'


def build(path, entries):
    with zipfile.ZipFile(path, 'w') as archive:
        for name, data in entries.items():
            archive.writestr(name, data)
    return path


BASE_ENTRIES = {
    'AndroidManifest.xml': b'old-manifest',
    'classes.dex': b'old-dex',
    'resources.arsc': b'res',
    'META-INF/MANIFEST.MF': b'sig',
    'assets/u-boot-wrapper-v24.Image': b'wrapper',
    'lib/arm64-v8a/libwavf.so': b'elf',
    'assets/platform.img': b'platform',
}


class ComparisonTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.base = build(self.root / 'base.apk', BASE_ENTRIES)
        self.overlay = self.root / 'overlay'
        self.overlay.mkdir()
        (self.overlay / 'probe.bin').write_bytes(b'probe')

    def tearDown(self):
        self.temp.cleanup()

    def validate(self, base, overlay):
        import json
        manifest = json.loads((Path(overlay) / 'overlay-manifest.json').read_text())
        result = {}
        for entry in manifest['assets']:
            result[entry['path']] = Path(overlay) / entry['file']
        return result

    def write_manifest(self, **overrides):
        import json
        entry = {'path': 'assets/uavf-compat125-v1-boot.img', 'file': 'probe.bin',
                 'sha256': hashlib.sha256(b'probe').hexdigest().upper(), 'bytes': 5}
        entry.update(overrides)
        (self.overlay / 'overlay-manifest.json').write_text(json.dumps(
            {'baseline_apk_sha256': BASELINE, 'assets': [entry]}))

    def candidate(self, extra=None, drop=()):
        entries = dict(BASE_ENTRIES)
        entries['AndroidManifest.xml'] = b'new-manifest'
        entries['classes.dex'] = b'new-dex'
        entries['META-INF/MANIFEST.MF'] = b'newsig'
        entries['assets/uavf-compat125-v1-boot.img'] = b'probe'
        entries.update(extra or {})
        for name in drop:
            entries.pop(name)
        return build(self.root / 'candidate.apk', entries)

    def test_clean_candidate_passes(self):
        self.write_manifest()
        result = module.compare(self.base, self.candidate(), self.overlay, self.validate)
        self.assertEqual(result['status'], 'PASS', result['errors'])
        self.assertEqual(result['hardwareStatus'], 'NOT_TESTED')
        self.assertIn('assets/u-boot-wrapper-v24.Image',
                      [p['path'] for p in result['preservedPayloads']])

    def test_changed_baseline_payload_fails(self):
        self.write_manifest()
        candidate = self.candidate({'lib/arm64-v8a/libwavf.so': b'tampered'})
        result = module.compare(self.base, candidate, self.overlay, self.validate)
        self.assertEqual(result['status'], 'FAIL')
        self.assertTrue(any('libwavf.so' in e for e in result['errors']))

    def test_removed_baseline_payload_fails(self):
        self.write_manifest()
        candidate = self.candidate(drop=('assets/u-boot-wrapper-v24.Image',))
        result = module.compare(self.base, candidate, self.overlay, self.validate)
        self.assertEqual(result['status'], 'FAIL')
        self.assertTrue(any('Removed baseline payload' in e for e in result['errors']))

    def test_modified_overlay_asset_fails(self):
        self.write_manifest()
        # Candidate carries the honest bytes; the overlay file was altered after
        # the manifest was written, so the preserved-asset digest must disagree.
        (self.overlay / 'probe.bin').write_bytes(b'PROBE')
        result = module.compare(self.base, self.candidate(), self.overlay, self.validate)
        self.assertEqual(result['status'], 'FAIL')
        self.assertTrue(any('overlay asset' in e for e in result['errors']))

    def test_unexpected_added_payload_fails(self):
        self.write_manifest()
        candidate = self.candidate({'assets/other-secret.img': b'x'})
        result = module.compare(self.base, candidate, self.overlay, self.validate)
        self.assertEqual(result['status'], 'FAIL')
        self.assertTrue(any('Unexpected added component' in e for e in result['errors']))

    def test_packaged_test_fixture_fails(self):
        self.write_manifest()
        candidate = self.candidate({'assets/java-fixtures/android/util/Log.java': b'x'})
        result = module.compare(self.base, candidate, self.overlay, self.validate)
        self.assertEqual(result['status'], 'FAIL')
        self.assertTrue(any('Test fixture packaged' in e for e in result['errors']))

    def test_packaged_test_class_fails(self):
        self.write_manifest()
        candidate = self.candidate({'classes/com/example/winavf/VmLifecycleTest.class': b'x'})
        result = module.compare(self.base, candidate, self.overlay, self.validate)
        self.assertEqual(result['status'], 'FAIL')
        self.assertTrue(any('Test class packaged' in e for e in result['errors']))


if __name__ == '__main__':
    unittest.main()
