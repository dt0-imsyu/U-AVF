"""Compare an offline compatibility candidate to the immutable released payloads."""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import zipfile


def digest(package, name):
    sha = hashlib.sha256()
    with package.open(name) as source:
        for block in iter(lambda: source.read(8 * 1024 * 1024), b''):
            sha.update(block)
    return sha.hexdigest().upper()


def compare(base, candidate, overlay, validate=None):
    if validate is None:
        spec = importlib.util.spec_from_file_location(
            'compatibility_assets', Path(__file__).with_name('compatibility-assets.py'))
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        expected = module.validate(base, overlay)
        digest_of = lambda path: module.sha(Path(path))
    else:
        expected = validate(base, overlay)
        digest_of = lambda path: hashlib.sha256(
            Path(path).read_bytes()).hexdigest().upper()
    result = {'baselineSha256': digest_of(base),
              'candidateSha256': digest_of(candidate), 'preservedPayloads': [],
              'added': [], 'changed': [], 'removed': []}
    errors = []
    with zipfile.ZipFile(base) as original, zipfile.ZipFile(candidate) as built:
        old, new = set(original.namelist()), set(built.namelist())
        if len(new) != len(built.infolist()):
            errors.append('Duplicate candidate ZIP names')
        for name in sorted(old | new):
            if name.endswith('/'):
                continue
            # UI, legal notices, application bytecode, Android resources and ZIP
            # signatures are rebuilt by the existing release assembler.
            application = (name in ('AndroidManifest.xml', 'resources.arsc', 'classes.dex')
                           or name.startswith(('res/', 'META-INF/', 'assets/product-ui/', 'assets/legal/')))
            if name not in old:
                result['added'].append(name)
                if name not in expected and not application:
                    errors.append('Unexpected added component: ' + name)
            elif name not in new:
                result['removed'].append(name)
                if not application:
                    errors.append('Removed baseline payload: ' + name)
            else:
                before, after = digest(original, name), digest(built, name)
                if before != after:
                    result['changed'].append(name)
                    if not application:
                        errors.append('Changed baseline payload: ' + name)
                elif name.startswith(('assets/', 'lib/')) and not application:
                    result['preservedPayloads'].append({'path': name, 'sha256': before})
        for name, source in expected.items():
            if name not in new or digest(built, name) != digest_of(source):
                errors.append('Missing or modified overlay asset: ' + name)
        # Host-only test fixtures and test classes must never ship in a release APK.
        forbidden = ('assets/java-fixtures/', 'assets/test-fixtures/')
        for name in sorted(new - old):
            if name.startswith(forbidden) or name.endswith(('Test.class', 'Test.java')):
                errors.append('Test fixture packaged in candidate: ' + name)
        for name in sorted(new):
            if name.endswith('Test.class') or ('/tests/' in name and name.startswith('classes')):
                errors.append('Test class packaged in candidate: ' + name)
    result['errors'] = errors
    result['status'] = 'FAIL' if errors else 'PASS'
    result['hardwareStatus'] = 'NOT_TESTED'
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--base', type=Path, required=True)
    parser.add_argument('--candidate', type=Path, required=True)
    parser.add_argument('--overlay', type=Path, required=True)
    parser.add_argument('--report', type=Path, required=True)
    args = parser.parse_args()
    result = compare(args.base, args.candidate, args.overlay)
    # Never replace an earlier verification record.
    with args.report.open('x', encoding='utf-8') as report:
        json.dump(result, report, indent=2)
        report.write('\n')
    print('CANDIDATE_PAYLOAD_COMPARISON=' + result['status'])
    print('PRESERVED_PAYLOADS=' + str(len(result['preservedPayloads'])))
    print('HARDWARE_STATUS=NOT_TESTED')
    for error in result['errors']:
        print(error)
    return bool(result['errors'])


if __name__ == '__main__':
    raise SystemExit(main())
