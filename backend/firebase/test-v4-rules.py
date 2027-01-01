"""Local demo emulators only. Verifies v4 diagnostic_reports and avf_snapshots Firestore rules."""
import runpy
from pathlib import Path

base = runpy.run_path(str(Path(__file__).with_name('test-compatibility-rules.py')))
globals().update({key: base[key] for key in ('anonymous', 'expect', 'create', 'commit', 'request', 'FIRESTORE', 'DOCUMENTS')})


def create_v4(path, data):
    write = create(path, data, False)
    write['updateTransforms'] = [{'fieldPath': 'createdAt', 'setToServerValue': 'REQUEST_TIME'}]
    return write


def main():
    owner, token = anonymous()
    _, other = anonymous()
    stamp = '2027-01-01_14-30-00_123'
    doc_id = stamp + '_abcdef012345'

    # --- 1. diagnostic_reports/{reportId} ---
    report_path = '/diagnostic_reports/' + doc_id
    report_data = {
        'schemaVersion': 4,
        'consent': True,
        'owner': owner,
        'reportId': doc_id,
        'appVersion': '1.3.0',
        'versionCode': 200,
        'guestOs': 'ubuntu',
        'graphicsProfile': 'llvmpipe',
        'vcpuCount': 4,
        'vmRamMb': 4096,
        'multicore': True,
        'stage': 'ubuntu_white_screen',
        'errorCode': 'UBUNTU_X11_CAPTURE_UNAVAILABLE',
        'errorSignature': 'ubuntu:ubuntu_white_screen:ubuntu_x11_capture_unavailable:llvmpipe',
        'deviceModel': 'SM-X736B',
        'manufacturer': 'samsung',
        'soc': 'MediaTek MT6991',
        'gpuRenderer': 'Mali-G925',
        'androidApi': 36,
        'totalRamGb': 12,
        'exitReason': 'none',
        'logTail': '[vm_events]\nGDM started\n[guest_console]\nCAPTURE_SESSION_UNAVAILABLE',
        'logBytes': 72,
        'logTruncated': False,
    }

    def write_report(changes=None):
        return [create_v4(report_path, dict(report_data, **(changes or {})))]

    expect('V4_REPORT_UNAUTH', commit(write_report()), 403)
    expect('V4_REPORT_WRONG_OWNER', commit(write_report(), other), 403)
    for label, change in (
        ('NO_CONSENT', {'consent': False}),
        ('BAD_SCHEMA', {'schemaVersion': 3}),
        ('BAD_GUEST', {'guestOs': 'macos'}),
        ('BAD_STAGE', {'stage': 'unknown_stage'}),
        ('BAD_GFX', {'graphicsProfile': 'opengl_raw'}),
        ('BAD_CODE', {'errorCode': 'bad code with spaces'}),
        ('BAD_SIG', {'errorSignature': 'UPPERCASE BAD'}),
        ('EXTRA_FIELD', {'secretToken': 'leak'}),
        ('OVERSIZED_LOG', {'logTail': 'x' * 65537}),
        ('OVERSIZED_LOG_BYTES', {'logBytes': 65537}),
        ('BAD_VCPU', {'vcpuCount': 256}),
        ('BAD_VERSION_CODE', {'versionCode': 0}),
    ):
        expect('V4_REPORT_DENY_' + label, commit(write_report(change), token), 403)

    expect('V4_REPORT_CREATE', commit(write_report(), token), 200)
    expect('V4_REPORT_NO_OVERWRITE', commit(write_report(), token), 403, 409)
    expect('V4_REPORT_OWNER_GET', request(FIRESTORE + report_path, token), 200)
    expect('V4_REPORT_OTHER_GET', request(FIRESTORE + report_path, other), 403)
    expect('V4_REPORT_UNAUTH_GET', request(FIRESTORE + report_path), 403)
    expect('V4_REPORT_NO_LIST', request(FIRESTORE + '/diagnostic_reports', token), 403)
    expect('V4_REPORT_NO_DELETE', commit([{'delete': DOCUMENTS + report_path}], token), 403)

    # --- 2. avf_snapshots/{snapshotId} ---
    snap_path = '/avf_snapshots/' + doc_id
    snap_data = {
        'schemaVersion': 4,
        'consent': True,
        'owner': owner,
        'snapshotId': doc_id,
        'appVersion': '1.3.0',
        'versionCode': 200,
        'guestOs': 'none',
        'graphicsProfile': 'mavk',
        'vcpuCount': 8,
        'vmRamMb': 4096,
        'avfPassed': True,
        'status': 'COMPATIBLE',
        'stage': 'all_passed',
        'errorCode': 'OK',
        'errorSignature': 'none:all_passed:ok',
        'deviceModel': 'SM-X736B',
        'manufacturer': 'samsung',
        'soc': 'MediaTek MT6991',
        'gpuRenderer': 'Mali-G925',
        'androidApi': 36,
        'totalRamGb': 12,
        'avfModuleVersion': '360000000/16',
        'avfSnapshotHash': 'a' * 64,
        'ubuntuVerdict': 'ready_multicore',
        'windowsVerdict': 'likely_ready',
        'gpuAccelVerdict': 'malibridge_ready',
        'softRenderVerdict': 'llvmpipe_ready',
        'multicoreReady': True,
        'logTail': '[avf_stages]\nandroid_avf=PASS',
        'logBytes': 29,
        'logTruncated': False,
    }

    def write_snap(changes=None):
        return [create_v4(snap_path, dict(snap_data, **(changes or {})))]

    expect('V4_SNAP_UNAUTH', commit(write_snap()), 403)
    expect('V4_SNAP_WRONG_OWNER', commit(write_snap(), other), 403)
    for label, change in (
        ('NO_CONSENT', {'consent': False}),
        ('BAD_STATUS', {'status': 'MAYBE'}),
        ('BAD_HASH', {'avfSnapshotHash': 'not-a-sha256'}),
        ('OVERSIZED_LOG', {'logTail': 'x' * 16385}),
        ('EXTRA_FIELD', {'rawJar': 'nope'}),
    ):
        expect('V4_SNAP_DENY_' + label, commit(write_snap(change), token), 403)

    expect('V4_SNAP_CREATE', commit(write_snap(), token), 200)
    expect('V4_SNAP_OWNER_GET', request(FIRESTORE + snap_path, token), 200)
    expect('V4_SNAP_OTHER_GET', request(FIRESTORE + snap_path, other), 403)
    expect('V4_SNAP_NO_LIST', request(FIRESTORE + '/avf_snapshots', token), 403)
    expect('V4_SNAP_NO_DELETE', commit([{'delete': DOCUMENTS + snap_path}], token), 403)
    print('V4_RULES_SUITE=PASS')


if __name__ == '__main__':
    main()
