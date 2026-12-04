#!/usr/bin/env python3
"""Build one offline 1.2.5 candidate and record everything needed to audit it.

Refuses to overwrite any previous output. Verifies the immutable 1.2 baseline,
the additive overlay, the release signer, APK alignment and the final payload
diff before writing a record. Success here means "reproducible artifact",
never "hardware compatible".
"""
import argparse
import datetime as dt
import hashlib
import json
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]
BASELINE_SHA256 = 'A2D177F49A91B8BA767445EBFC2DE8D905C848DC657593B8C0894FE0CABE6C63'
SIGNER_SHA256 = 'e98e3adfb577d0134b25234c6c72497d40f8221174cfc0eba49f5ca95e1e8240'


def sha256(path):
    digest = hashlib.sha256()
    with Path(path).open('rb') as stream:
        for block in iter(lambda: stream.read(8 * 1024 * 1024), b''):
            digest.update(block)
    return digest.hexdigest().upper()


def locate_build_tools():
    sdk = Path(__import__('os').environ.get('LOCALAPPDATA', '')) / 'Android/Sdk'
    candidate = sdk / 'build-tools/36.0.0'
    if not candidate.is_dir():
        raise SystemExit('Build Tools 36.0.0 not found; set ANDROID_HOME')
    return candidate


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--base-apk', type=Path, required=True)
    parser.add_argument('--overlay', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--version-name', required=True)
    parser.add_argument('--version-code', type=int, required=True)
    parser.add_argument('--python', default=sys.executable)
    args = parser.parse_args()

    base = args.base_apk.resolve()
    overlay = args.overlay.resolve()
    output = args.output.resolve()
    if output.exists():
        raise SystemExit('Fresh output directory required; previous artifacts are immutable')
    if ROOT in output.parents:
        raise SystemExit('Candidate output must stay outside the source checkout')
    if sha256(base) != BASELINE_SHA256:
        raise SystemExit('Base APK is not the verified U-AVF 1.2 release')

    # Validate the overlay before spending build time; the release assembler
    # repeats this check against the packaged bytes.
    validate = subprocess.run([args.python, '-B', '-c',
                               'import importlib.util,sys;'
                               's=importlib.util.spec_from_file_location("c",sys.argv[1]);'
                               'm=importlib.util.module_from_spec(s);s.loader.exec_module(m);'
                               'v=m.validate(sys.argv[2],sys.argv[3]);'
                               'print("OVERLAY_ASSETS="+str(len(v)))',
                               str(ROOT / 'tools/release/compatibility-assets.py'),
                               str(base), str(overlay)], capture_output=True, text=True)
    if validate.returncode:
        sys.stderr.write(validate.stdout + validate.stderr)
        raise SystemExit('Overlay validation failed')
    print(validate.stdout.strip())

    build = subprocess.run([
        'powershell.exe', '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File',
        str(ROOT / 'android-app/build-release.ps1'),
        '-BaseApk', str(base), '-OutputDir', str(output),
        '-CompatibilityAssets', str(overlay),
        '-VersionName', args.version_name, '-VersionCode', str(args.version_code),
        '-Python', args.python], text=True)
    if build.returncode:
        raise SystemExit('Release build failed')

    apk = output / f'U-AVF-{args.version_name}-release.apk'
    if not apk.is_file():
        raise SystemExit('Expected candidate APK missing: ' + apk.name)
    tools = locate_build_tools()
    verify = subprocess.run([str(tools / 'apksigner.bat'), 'verify', '--print-certs', str(apk)],
                            capture_output=True, text=True)
    if verify.returncode or SIGNER_SHA256 not in verify.stdout:
        sys.stderr.write(verify.stdout + verify.stderr)
        raise SystemExit('Candidate signer does not match the release certificate')
    align = subprocess.run([str(tools / 'zipalign.exe'), '-c', '-P', '16', '4', str(apk)],
                           capture_output=True, text=True)
    if align.returncode:
        raise SystemExit('Candidate alignment check failed')
    badging = subprocess.run([str(tools / 'aapt2.exe'), 'dump', 'badging', str(apk)],
                             capture_output=True, text=True)
    if badging.returncode or "package: name='com.example.winavf'" not in badging.stdout:
        raise SystemExit('Candidate package identity changed')

    comparison = output / 'payload-comparison.json'
    diff = subprocess.run([args.python, '-B', str(ROOT / 'tools/release/verify-compat125-candidate.py'),
                           '--base', str(base), '--candidate', str(apk),
                           '--overlay', str(overlay), '--report', str(comparison)],
                          capture_output=True, text=True)
    print(diff.stdout.strip())
    if diff.returncode:
        sys.stderr.write(diff.stderr)
        raise SystemExit('Payload comparison failed')

    record = {
        'schema': 1,
        'createdAt': dt.datetime.now(dt.timezone.utc).isoformat(),
        'versionName': args.version_name,
        'versionCode': args.version_code,
        'package': 'com.example.winavf',
        'apk': str(apk),
        'apkBytes': apk.stat().st_size,
        'apkSha256': sha256(apk),
        'baselineApkSha256': BASELINE_SHA256,
        'signerCertificateSha256': SIGNER_SHA256,
        'overlayDirectory': str(overlay),
        'overlayManifestSha256': sha256(overlay / 'overlay-manifest.json'),
        'payloadComparison': json.loads(comparison.read_text(encoding='utf-8')),
        'signatureVerified': True,
        'alignmentVerified': True,
        'hardwareStatus': 'NOT_TESTED',
        'notes': 'Offline candidate. Compilation and payload checks are not device compatibility.'
    }
    with (output / 'candidate-record.json').open('x', encoding='utf-8') as file:
        json.dump(record, file, indent=2)
        file.write('\n')
    print('CANDIDATE=' + str(apk))
    print('CANDIDATE_SHA256=' + record['apkSha256'])
    print('HARDWARE_STATUS=NOT_TESTED')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
