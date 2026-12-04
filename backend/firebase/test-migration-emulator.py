"""Migration integration test. Refuses non-loopback SDK access before importing the SDK."""
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys

endpoint = os.environ.get('FIRESTORE_EMULATOR_HOST', '')
if not endpoint.startswith(('127.0.0.1:', 'localhost:')):
    raise RuntimeError('FIRESTORE_EMULATOR_HOST must identify a loopback emulator')
from google.cloud import firestore

# Separate namespace from the rule suite's deliberately retained legacy reports.
# Both projects are loopback demo-only; no emulator data is cleared.
PROJECT = 'demo-uavf-migration'
client = firestore.Client(project=PROJECT)
script = Path(__file__).with_name('mirror-reports.py')
spec = importlib.util.spec_from_file_location('mirror', script)
mirror = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mirror)
from migration import canonical

data = {'schemaVersion': 2, 'consent': True, 'appVersion': 'legacy-test', 'androidRelease': '16',
        'status': 'NEEDS_WORK', 'checks': {'boot': 'fail'}, 'submittedAt': firestore.SERVER_TIMESTAMP}
direct = 'compatibility_devices/test-mfr/tablet/api36-ram12-cpu8/reporters/ownerA/tests/run'
legacy = 'compatibility_devices/test-mfr/models/tablet/configurations/api36-ram12-cpu8/reporters/ownerB/tests/run'
client.document(direct).create(data)
client.document(legacy).create(data)
original = client.document(direct).get().to_dict()
client.document('compatibility/test-mfr-tablet/tests/run').create(dict(
    original, manufacturer='test-mfr', model='tablet', configuration='api36-ram12-cpu8',
    run='run', sourcePath=direct, mirroredAt=firestore.SERVER_TIMESTAMP))


def run(*args):
    result = subprocess.run([sys.executable, str(script), '--project', PROJECT, '--target-v3', *args],
                            text=True, capture_output=True, check=True)
    return json.loads(result.stdout)


plan = run()
assert plan['dryRun'] and plan['created'] == 0 and plan['sourceCount'] == 2, plan
applied = run('--apply')
assert applied['created'] == 2 and applied['verified'] == 2 and applied['validationComplete'], applied
resume = run('--apply')
assert resume['created'] == 0 and resume['existing'] == 2 and resume['verified'] == 2, resume
assert plan['manifestSha256'] == applied['manifestSha256'] == resume['manifestSha256']
assert canonical(original) == canonical(client.document(direct).get().to_dict())
assert client.document(legacy).get().exists
assert client.document('compatibility/test-mfr-tablet/tests/run').get().exists
print('MIGRATION_EMULATOR PASS: dry-run, direct/legacy+mirror dedup, apply, hash/count validation, resume, sources retained')
