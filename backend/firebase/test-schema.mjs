import test from 'node:test';
import assert from 'node:assert/strict';
import { deviceId, projectRecords, sha256, validTestId } from './compatibility-schema.mjs';

test('device IDs are deterministic, bounded, separator-collision safe and match the Java/Python contract', async () => {
  const id = await deviceId('samsung', 'tablet', 'api36-ram12-cpu8');
  assert.match(id, /^samsung-tablet-[a-f0-9]{16}$/);
  assert.equal(id, `samsung-tablet-${(await sha256('samsung\ntablet')).slice(0, 16)}`);
  assert.equal(id, await deviceId('samsung', 'tablet', 'api37-ram16-cpu4'));
  assert.notEqual(await deviceId('a-b', 'c', 'api36-ram0-cpu1'), await deviceId('a', 'b-c', 'api36-ram0-cpu1'));
});
test('timestamp IDs require millisecond precision and a collision suffix, not UID/legacy UUID', () => {
  assert.ok(validTestId('2026-11-26_12-34-56_123_abcdef012345'));
  for (const bad of ['uid', 'abcdef012345', '2026-11-26_12-34-56_123', '2026-11-26_12-34-56_123_owner'])
    assert.equal(validTestId(bad), false);
});
test('dashboard preserves history, dedups migration/mirror origins, and does not expose private fields', async () => {
  const path = 'compatibility_devices/samsung/tablet/api36-ram12-cpu8/reporters/secret-owner/tests/run';
  const data = { schemaVersion: 2, submittedAt: '2026-11-25T00:00:00Z', status: 'NEEDS_WORK', owner: 'secret-owner' };
  const migrated = { ...data, schemaVersion: 3, migration: { originSha256: await sha256(path) },
    stages: { linux_kernel: 'pass', software_desktop: 'timeout' }, effectiveProfile: { recommendedRenderer: 'software' } };
  const rows = await projectRecords([
    { path, data }, { path: 'compatibility/device/tests/run', data: { ...data, sourcePath: path } },
    { path: 'compatibility_devices/device/tests/new', data: migrated },
    { path: path + '2', data: { ...data, submittedAt: '2026-11-26T00:00:00Z' } },
  ]);
  assert.equal(rows.length, 2);
  assert.equal(rows[0].timestamp, '2026-11-26T00:00:00Z');
  assert.equal(rows[1].stages.linux_kernel, 'pass');
  assert.equal(rows[1].stages.software_desktop, 'timeout');
  assert.equal(rows[1].stages.windows_boot, 'not_tested');
  assert.ok(!JSON.stringify(rows).includes('secret-owner'));
});
test('dashboard rejects malformed timestamp and accepts Firestore REST typed exports', async () => {
  await assert.rejects(projectRecords([{ path: 'a', data: { schemaVersion: 3 } }]));
  const rows = await projectRecords([{ name: 'projects/demo/databases/(default)/documents/compatibility_devices/d/tests/t',
    fields: { schemaVersion: { integerValue: '3' }, submittedAt: { timestampValue: '2026-11-26T00:00:00Z' } } }]);
  assert.equal(rows.length, 1);
  assert.equal(rows[0].status, 'INSUFFICIENT_DATA');
});
