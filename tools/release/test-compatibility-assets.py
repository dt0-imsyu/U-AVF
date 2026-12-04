import hashlib
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

spec = importlib.util.spec_from_file_location('overlay', Path(__file__).with_name('compatibility-assets.py'))
overlay = importlib.util.module_from_spec(spec)
spec.loader.exec_module(overlay)


class OverlayTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix='uavf125-overlay-test-')
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.base = self.root / 'base.apk'
        with zipfile.ZipFile(self.base, 'w') as z:
            z.writestr('assets/baseline.img', b'unchanged')
        self.expected = overlay.BASELINE_SHA256
        self.addCleanup(setattr, overlay, 'BASELINE_SHA256', self.expected)
        overlay.BASELINE_SHA256 = overlay.sha(self.base)
        self.candidate = self.root / 'candidate'
        self.candidate.mkdir()
        self.payload = self.candidate / 'uavf-compat125-fixture.img'
        self.payload.write_bytes(b'fixture')
        self.manifest = {'baseline_apk_sha256': overlay.BASELINE_SHA256, 'assets': [
            {'path': 'assets/uavf-compat125-fixture.img', 'file': self.payload.name,
             'bytes': 7, 'sha256': hashlib.sha256(b'fixture').hexdigest()}]}

    def validate(self):
        (self.candidate / 'overlay-manifest.json').write_text(json.dumps(self.manifest), encoding='utf-8')
        return overlay.validate(self.base, self.candidate)

    def test_additive(self):
        self.assertEqual(len(self.validate()), 1)

    def test_tamper(self):
        self.payload.write_bytes(b'tampered')
        with self.assertRaises(ValueError): self.validate()

    def test_duplicate(self):
        self.manifest['assets'] *= 2
        with self.assertRaises(ValueError): self.validate()

    def test_escape(self):
        self.manifest['assets'][0]['file'] = '../base.apk'
        with self.assertRaises(ValueError): self.validate()

    def test_baseline_overwrite(self):
        self.manifest['assets'][0]['path'] = 'assets/baseline.img'
        with self.assertRaises(ValueError): self.validate()

    def test_wrong_base(self):
        self.manifest['baseline_apk_sha256'] = '0' * 64
        with self.assertRaises(ValueError): self.validate()

    def test_wrong_hash(self):
        self.manifest['assets'][0]['sha256'] = '0' * 64
        with self.assertRaises(ValueError): self.validate()


if __name__ == '__main__':
    unittest.main()
