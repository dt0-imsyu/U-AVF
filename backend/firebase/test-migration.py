"""Pure migration tests. No SDK, credentials, network or production project."""
import copy
import datetime as dt
import unittest
from migration import canonical, migrate, normalize

PATH = 'compatibility_devices/samsung/tablet/api36-ram12-cpu8/reporters/owner/tests/oldrun'
DATA = {'schemaVersion': 2, 'consent': True, 'submittedAt': dt.datetime(2026, 1, 2, 3, 4, 5, 123456, dt.timezone.utc),
        'appVersion': '1.2', 'androidRelease': '16', 'status': 'NEEDS_WORK', 'checks': {'boot': 'fail'}}


def source(path=PATH, data=None):
    return path, copy.deepcopy(DATA if data is None else data), 'samsung', 'tablet', 'api36-ram12-cpu8'


class Client:
    def __init__(self):
        self.records = {}
        self.writes = 0
    def document(self, path):
        client = self
        class Ref:
            def get(self):
                class Snapshot:
                    exists = path in client.records
                    def to_dict(self):
                        return copy.deepcopy(client.records.get(path))
                return Snapshot()
            def create(self, data):
                assert path not in client.records
                client.records[path] = copy.deepcopy(data)
                client.writes += 1
        return Ref()


class MigrationTests(unittest.TestCase):
    def test_default_dry_run_and_explicit_apply_resume(self):
        client = Client()
        plan = migrate(client, [source(), source()])
        self.assertEqual(client.writes, 0)
        self.assertEqual(plan['sourceCount'], 1)
        result = migrate(client, [source()], apply=True)
        self.assertEqual(result['created'], 1)
        self.assertTrue(result['validationComplete'])
        self.assertEqual(result['manifestSha256'], plan['manifestSha256'])
        rerun = migrate(client, [source()], apply=True)
        self.assertEqual(rerun['created'], 0)
        self.assertEqual(client.writes, 1)

    def test_timestamp_owner_history_hash_and_no_private_copy(self):
        data = dict(DATA, serial='private', fingerprint='private', token='private')
        path, payload = normalize(*source(data=data))
        self.assertIn('/tests/2026-01-02_03-04-05_123_', path)
        self.assertNotIn('owner', path)
        self.assertEqual(payload['owner'], 'owner')
        self.assertEqual(payload['submittedAt'], DATA['submittedAt'])
        self.assertNotIn('private', canonical(payload))
        self.assertEqual(len(payload['migration']['sourcePayloadSha256']), 64)

    def test_distinct_origin_same_timestamp(self):
        a, _ = normalize(*source())
        b, _ = normalize(*source(path=PATH.replace('oldrun', 'otherrun')))
        self.assertNotEqual(a, b)

    def test_conflicting_origin_or_target_stops_without_writes(self):
        client = Client()
        with self.assertRaises(ValueError):
            migrate(client, [source(), source(data=dict(DATA, status='INCOMPATIBLE'))], apply=True)
        self.assertEqual(client.writes, 0)
        path, _ = normalize(*source())
        client.records[path] = {'tampered': True}
        with self.assertRaises(ValueError):
            migrate(client, [source()], apply=True)
        self.assertEqual(client.writes, 0)

    def test_missing_timestamp_consent_and_unknown_origin_rejected(self):
        for entry in [source(data=dict(DATA, submittedAt=None)), source(data=dict(DATA, consent=False)),
                      source(path='arbitrary/path')]:
            with self.assertRaises(ValueError):
                normalize(*entry)

    def test_v1_and_legacy_long_path(self):
        for path in ['compatibility_reports/owner/runs/0',
                     'compatibility_devices/samsung/models/tablet/configurations/api36-ram12-cpu8/reporters/owner/tests/run']:
            _, payload = normalize(*source(path=path, data=dict(DATA, schemaVersion=1, runtime={'boot': 'pass'})))
            self.assertEqual(payload['checks']['boot'], 'pass')


if __name__ == '__main__':
    unittest.main()
