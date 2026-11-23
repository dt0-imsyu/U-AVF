"""Seed reports through the Admin SDK (rules are bypassed), then mirror them.

The REST seeding used before failed with 403 because security rules deny
unauthenticated writes. The real app writes with an Auth token; the GitHub
Action writes with Admin credentials. This test uses Admin credentials for both
halves so it exercises the mirror logic, not the rules.
"""

import os
import subprocess
import sys
import uuid

from google.cloud import firestore

PROJECT = 'demo-uavf'
ROOT = r'C:\Users\denis\MainProjects\win11ontab\Non-root-Windows-VM'

client = firestore.Client(project=PROJECT)

checks = dict.fromkeys(('arm64', 'avf', 'permissions', 'platform', 'created',
                        'boot', 'memory', 'storage', 'vsock'), 'pass')
report = {
    'schemaVersion': 2, 'consent': True, 'appVersion': '1.2-test',
    'androidRelease': '16', 'status': 'COMPATIBLE', 'slot': '0',
    'checks': checks,
    'device': {'androidApi': 36, 'ramGiB': 11, 'cpuCount': 8},
    'avf': {'guestMemoryMiB': 384},
    'submittedAt': firestore.SERVER_TIMESTAMP,
}

run_a = uuid.uuid4().hex
run_b = uuid.uuid4().hex

# exact long path from the reported console URL
client.document(f'compatibility_devices/samsung/sm-x736b/api36-ram11-cpu8'
                f'/reporters/uidA/tests/{run_a}').set(report)
# the legacy layout older APKs still use
client.document(f'compatibility_devices/google/models/pixel-tablet'
                f'/configurations/api36-ram16-cpu8/reporters/uidB/tests/{run_b}').set(report)
print('seeded 2 reports', flush=True)

script = os.path.join(ROOT, 'backend', 'firebase', 'mirror-reports.py')


def run(*extra):
    r = subprocess.run([sys.executable, script, '--project', PROJECT, *extra],
                       capture_output=True, text=True, encoding='utf-8', env=dict(os.environ))
    return (r.stdout or '') + (r.stderr or '')


print('--- dry run ---')
print(run('--dry-run').strip()[:500])
print('--- real run ---')
print(run().strip()[:500])
print('--- second run (must be idempotent) ---')
print(run().strip()[:500])

print('\n=== short documents ===')
ok = 0
for path, want in [
    (f'compatibility/samsung-sm-x736b/tests/{run_a}',
     ('samsung', 'sm-x736b', run_a, 'api36-ram11-cpu8')),
    (f'compatibility/google-pixel-tablet/tests/{run_b}',
     ('google', 'pixel-tablet', run_b, 'api36-ram16-cpu8')),
]:
    snap = client.document(path).get()
    if not snap.exists:
        print('  MISSING', path)
        continue
    d = snap.to_dict()
    got = (d.get('manufacturer'), d.get('model'), d.get('run'), d.get('configuration'))
    good = got == want
    ok += 1 if good else 0
    print('  %-4s %s' % ('PASS' if good else 'FAIL', path))
    if not good:
        print('       want %r' % (want,))
        print('       got  %r' % (got,))
    print('       sourcePath kept:', 'sourcePath' in d)
    print('       mirroredAt set :', 'mirroredAt' in d)
    print('       checks copied  :', d.get('checks') == checks)
    print('       device copied  :', d.get('device') == report['device'])

print('\n  correct: %d/2' % ok)
print('MIRROR_SCRIPT=%s' % ('PASS' if ok == 2 else 'FAIL'))
