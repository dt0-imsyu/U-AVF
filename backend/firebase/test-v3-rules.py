"""Local demo emulators only. Includes legacy ingestion regression."""
import copy
import re
import runpy
import subprocess
import tempfile
from pathlib import Path

base = runpy.run_path(str(Path(__file__).with_name('test-compatibility-rules.py')))
globals().update({key: base[key] for key in ('anonymous', 'expect', 'create', 'commit', 'request', 'FIRESTORE', 'DOCUMENTS')})


def app_diagnostic_stages():
    root = Path(__file__).resolve().parents[2]
    java = root / 'android-app/src/com/example/winavf/diagnostics/DiagnosticRun.java'
    declaration = re.search(r'enum Stage\s*\{([^}]+)\}', java.read_text(encoding='utf-8')).group(1)
    return dict.fromkeys((name.strip().lower() for name in declaration.split(',') if name.strip()), 'not_tested')


def constructor_failure_fields():
    root = Path(__file__).resolve().parents[2]
    java = root / 'android-app/src/com/example/winavf'
    with tempfile.TemporaryDirectory() as temporary:
        build = Path(temporary)
        owner = build / 'VirtualMachineConfig.java'
        owner.write_text("""
            package android.system.virtualmachine;
            public class VirtualMachineConfig {
                public static class Builder { public Builder() {} }
            }
        """, encoding='utf-8')
        probe = build / 'Emit.java'
        probe.write_text("""
            package com.example.winavf;
            public class Emit {
                public static void main(String[] args) throws Exception {
                    var owner = android.system.virtualmachine.VirtualMachineConfig.Builder.class;
                    try {
                        AvfCapabilities.construct(owner, new Class<?>[]{String.class}, "fixture");
                        throw new AssertionError("Constructor unexpectedly resolved");
                    } catch (AvfCapabilities.Failure failure) {
                        var report = new AvfAttemptFailure(
                            com.example.winavf.diagnostics.DiagnosticRun.Stage.VM_CONFIG,
                            "LINUX", false, failure);
                        report.fields().forEach((key, value) -> System.out.println(key + "=" + value));
                    }
                }
            }
        """, encoding='utf-8')
        subprocess.run(['javac', '-encoding', 'UTF-8', '-d', str(build), str(owner), str(probe),
                        str(java / 'AvfCapabilities.java'), str(java / 'AvfAttemptFailure.java'),
                        str(java / 'diagnostics/DiagnosticRun.java')], check=True)
        output = subprocess.check_output(['java', '-cp', str(build), 'com.example.winavf.Emit'], text=True)
        fields = dict(line.split('=', 1) for line in output.splitlines())
        assert fields['createAttempted'] == 'false' and fields['method'] == '<init>'
        assert fields['exception'] == 'java.lang.NoSuchMethodException'
        fields['createAttempted'] = False
        return fields


def main():
    owner, token = anonymous()
    _, other = anonymous()
    stamp = '2026-11-26_12-34-56_123'
    test = stamp + '_abcdef012345'
    path = '/compatibility_devices/samsung-tablet-0123456789abcdef/tests/' + test
    data = {
        'schemaVersion': 3, 'consent': True, 'owner': owner, 'testId': test, 'timestamp': stamp,
        'appVersion': 'U-AVF1.2.5', 'androidRelease': '16', 'status': 'NEEDS_WORK',
        'manufacturer': 'samsung', 'model': 'tablet', 'configuration': 'api36-ram12-cpu8',
        'checks': dict.fromkeys(('arm64','avf','permissions','platform','created','boot','memory','storage','vsock'), 'pass'),
        'device': {'androidApi': 36, 'ramGiB': 12, 'cpuCount': 8},
        'avf': {'guestMemoryMiB': 512}, 'buildFingerprintSha256': 'a' * 64,
        'stages': {'android_avf': 'pass', 'linux_kernel': 'timeout', 'windows_boot': 'not_tested'},
        'effectiveProfile': {'memoryMiB': 512, 'cpuCount': 2, 'protectedVm': False,
                             'recommendedBackend': 'AVF', 'recommendedRenderer': 'software',
                             'runtimeHash': 'b' * 64},
    }
    def write(changes=None):
        return [create(path, dict(data, **(changes or {})), True)]
    expect('V3_UNAUTHENTICATED', commit(write()), 403)
    expect('V3_WRONG_OWNER', commit(write(), other), 403)
    for label, change in (
        ('CONSENT', {'consent': False}), ('OWNER_TYPE', {'owner': 42}),
        ('VERSION_TYPE', {'schemaVersion': '3'}), ('HASH', {'buildFingerprintSha256': 'raw/fingerprint'}),
        ('EXTRA_PRIVATE', {'serial': 'private'}), ('TOKEN', {'token': 'private'}),
        ('APP_SIZE', {'appVersion': 'x' * 65}), ('TIMESTAMP', {'timestamp': 'bad'}),
        ('STAGE_TYPE', {'stages': {'boot': 1}}), ('STAGE_SIZE', {'stages': {'boot': 'x' * 10000}}),
        ('STAGE_PRIVATE', {'stages': {'logcat': 'pass'}}),
        ('PROFILE_SIZE', {'effectiveProfile': {'recommendedBackend': 'x' * 65}}),
        ('PROFILE_TYPE', {'effectiveProfile': {'memoryMiB': '512'}}),
        ('PROFILE_PRIVATE', {'effectiveProfile': {'fingerprint': 'raw'}}),
        ('PROFILE_HASH', {'effectiveProfile': {'runtimeHash': 'z' * 64}}),
        ('PLATFORM_PRIVATE', {'platform': {'serial': 'private'}}),
        ('PLATFORM_TYPE', {'platform': {'hostMemoryBytes': '12GB'}}),
        ('PLATFORM_SIZE', {'platform': {'socModel': 'x' * 129}}),
        ('FALSE_COMPATIBLE', {'status': 'COMPATIBLE'}),
    ):
        expect('V3_DENY_' + label, commit(write(change), token), 403)
    expect('V3_CREATE', commit(write(), token), 200)
    expect('V3_COLLISION', commit(write(), token), 403, 409)
    expect('V3_OWNER_GET', request(FIRESTORE + path, token), 200)
    expect('V3_OTHER_GET', request(FIRESTORE + path, other), 403)
    expect('V3_UNAUTH_GET', request(FIRESTORE + path), 403)
    expect('V3_LIST', request(FIRESTORE + path.rsplit('/', 1)[0], token), 403)
    update = write()[0]
    del update['currentDocument']
    expect('V3_UPDATE', commit([update], token), 403)
    update['update']['fields']['owner'] = {'stringValue': 'other'}
    expect('V3_OWNER_IMMUTABLE', commit([update], token), 403)
    expect('V3_DELETE', commit([{'delete': DOCUMENTS + path}], token), 403)
    # Same timestamp, independent suffix: both runs survive, no last-write-wins.
    second = stamp + '_abcdef012346'
    expect('V3_SAME_MILLISECOND', commit([create(path.replace(test, second), dict(data, testId=second), True)], token), 200)
    third = stamp + '_abcdef012347'
    expect('V3_PLATFORM', commit([create(path.replace(test, third), dict(data, testId=third,
        platform={'device': 'tablet', 'socManufacturer': 'mediatek', 'socModel': 'fixture',
                  'gpu': 'NOT_TESTED', 'hostMemoryBytes': 12 * 1024**3, 'hostCpuCount': 8}), True)], token), 200)

    grouped = f'/compatibility_devices/samsung/tablet/{owner}/tests/{test}'
    expect('V3_GROUPED_WRONG_PATH', commit([create(grouped.replace('/tablet/', '/other/'), data, True)], token), 403)
    expect('V3_GROUPED_WRONG_OWNER', commit([create(grouped, data, True)], other), 403)
    expect('V3_GROUPED_CREATE', commit([create(grouped, data, True)], token), 200)
    expect('V3_GROUPED_OWNER_GET', request(FIRESTORE + grouped, token), 200)
    expect('V3_GROUPED_OTHER_GET', request(FIRESTORE + grouped, other), 403)
    expect('V3_GROUPED_NO_LIST', request(FIRESTORE + grouped.rsplit('/', 1)[0], token), 403)

    incident = f'/runtime_incidents/samsung/models/tablet/devices/{owner}/reports/{test}'
    summary = dict(consent=True, owner=owner, reportId=test, guest='WINDOWS', operation='REBOOT',
                   kind='KD_MEMORY_REPLY', status='c0000005', appVersion='1.2.5', androidApi=36)
    def report(changes=None):
        return [create(incident, dict(summary, **(changes or {})), True)]
    expect('INCIDENT_NO_AUTH', commit(report()), 403)
    expect('INCIDENT_WRONG_OWNER', commit(report(), other), 403)
    expect('INCIDENT_NO_CONSENT', commit(report({'consent': False}), token), 403)
    expect('INCIDENT_REJECT_RAW_LOG', commit(report({'log': 'private'}), token), 403)
    expect('INCIDENT_CREATE', commit(report(), token), 200)
    expect('INCIDENT_NO_READ', request(FIRESTORE + incident, token), 403)
    expect('INCIDENT_NO_REPLACE', commit(report(), token), 403, 409)

    device = f'/manufacturers/samsung/models/tablet/devices/{owner[:12]}'
    run = device + '/runs/' + test
    error = device + '/errors/' + test
    expect('DEVICE_RUN_REJECT_FREE_TEXT', commit([create(run, dict(data, failureCodes='file /private'), True)], token), 403)
    failure = dict(data, stages=dict(data['stages'], vm_create='fail'), failureCodes='vm_create:INVOCATION',
        failureContext=dict(stage='vm_create', code='INVOCATION', exception='VirtualMachineException',
            apiOperation='android.system.virtualmachine.VirtualMachineManager.create', requestedMemoryMiB=4096))
    expect('DEVICE_RUN_REJECT_FAILURE_MESSAGE', commit([create(run, dict(failure,
        failureContext=dict(failure['failureContext'], message='/private/file')), True)], token), 403)
    expect('DEVICE_RUN_REJECT_UNOBSERVED_FAILURE', commit([create(run,
        dict(failure, stages=dict(data['stages'], vm_create='pass')), True)], token), 403)
    expect('DEVICE_RUN', commit([create(run, failure, True)], token), 200)
    expect('DEVICE_RUN_OWNER_GET', request(FIRESTORE + run, token), 200)
    expect('DEVICE_RUN_OTHER_GET', request(FIRESTORE + run, other), 403)
    expect('DEVICE_RUN_NO_LIST', request(FIRESTORE + device + '/runs', token), 403)
    expect('DEVICE_RUN_WRONG_PREFIX', commit([create(run.replace(owner[:12], '000000000000'), data, True)], token), 403)
    expect('DEVICE_RUN_WRONG_MODEL', commit([create(run.replace('/tablet/', '/other/'), data, True)], token), 403)
    compatible_run = run.replace(test, second)
    compatible = dict(data, testId=second, status='COMPATIBLE',
        stages=dict.fromkeys(('android_avf', 'vm_create', 'uefi', 'fdt', 'pci', 'virtio_block', 'gpt_esp',
            'efi_loader', 'linux_kernel', 'linux_userspace', 'cpu', 'memory', 'storage', 'vsock',
            'shutdown', 'restart', 'llvmpipe', 'audio_transport', 'input_transport', 'h264_transport', 'softpipe'), 'pass')
            | {'windows_boot': 'not_tested'})
    wrong = dict(compatible, stages=dict(compatible['stages'], fdt='fail'))
    expect('DEVICE_RUN_REJECT_UNPROVEN_AVF', commit([create(compatible_run, wrong, True)], token), 403)
    expect('DEVICE_RUN_ACCEPT_CORE_AVF_WITH_OPTIONAL_STAGES', commit([create(compatible_run, compatible, True)], token), 200)
    expect('DEVICE_ERROR_NO_CONSENT', commit([create(error, dict(summary, consent=False), True)], token), 403)
    expect('DEVICE_ERROR_WRONG_OWNER', commit([create(error, summary, True)], other), 403)
    expect('DEVICE_ERROR_WITH_LOG', commit([create(error, dict(summary, log='private'), True)], token), 403)
    expect('DEVICE_ERROR', commit([create(error, summary, True)], token), 200)
    expect('DEVICE_ERROR_NO_READ', request(FIRESTORE + error, token), 403)
    linked = run + '/errors/' + test
    missing = run.replace('/runs/', '/runs/missing-') + '/errors/' + test
    expect('LINKED_ERROR_MISSING_RUN', commit([create(missing, summary, True)], token), 403)
    expect('LINKED_ERROR_WRONG_OWNER', commit([create(linked, summary, True)], other), 403)
    expect('LINKED_ERROR_NO_CONSENT', commit([create(linked, dict(summary, consent=False), True)], token), 403)
    expect('LINKED_ERROR_CREATE', commit([create(linked, summary, True)], token), 200)
    expect('LINKED_ERROR_NO_READ', request(FIRESTORE + linked, token), 403)
    expect('LINKED_ERROR_NO_REPLACE', commit([create(linked, summary, True)], token), 403, 409)
    direct = f'/manufacturers/samsung/tablet/{owner[:12]}/runs/{test}'
    linked_direct = direct + '/errors/' + test
    avc_failure = dict(failure, stages=dict(app_diagnostic_stages(), h264_transport='fail', softpipe='pass'),
        failureCodes='h264_transport:AVC_DECODE_PROOF_FAILED',
        failureContext=dict(stage='h264_transport', code='AVC_DECODE_PROOF_FAILED'))
    expect('DIRECT_DEVICE_RUN', commit([create(direct, avc_failure, True)], token), 200)
    snapshot_hash = 'c' * 64
    snapshot_path = f'/avf_api_snapshots/{snapshot_hash}/installations/{owner}'
    inventory = dict(owner=owner, hash=snapshot_hash, jarSha256='d' * 64, moduleVersion='36/16',
                     inventory='AVF methods')
    snapshot_run = direct.replace(test, third)
    api_failure = dict(avc_failure, testId=third, avfSnapshotHash=snapshot_hash,
                       avfApiFailure={'class': 'android.system.virtualmachine.VirtualMachineConfig$Builder',
                                      'method': 'setConsoleInputDevice', 'signature': '(java.lang.String)',
                                      'overloads': '(int):void', 'exception': 'java.lang.NoSuchMethodException'})
    run_write = create(snapshot_run, api_failure, True)
    snapshot_write = create(snapshot_path, inventory, False)
    del snapshot_write["currentDocument"]
    expect('AVF_SNAPSHOT_MUST_EXIST', commit([run_write], token), 403)
    expect('AVF_SNAPSHOT_OTHER_OWNER', commit([snapshot_write], other), 403)
    expect('AVF_SNAPSHOT_NO_RAW_JAR', commit([create(snapshot_path, dict(inventory, jar='raw'), False)], token), 403)
    expect('AVF_SNAPSHOT_ATOMIC_REPORT', commit([snapshot_write, run_write], token), 200)
    expect('AVF_SNAPSHOT_IDEMPOTENT', commit([snapshot_write], token), 200)
    altered = copy.deepcopy(snapshot_write)
    altered['update']['fields']['inventory']['stringValue'] = 'altered'
    expect('AVF_SNAPSHOT_IMMUTABLE', commit([altered], token), 403)
    expect('AVF_SNAPSHOT_PRIVATE', request(FIRESTORE + snapshot_path, token), 403)
    missing_constructor = constructor_failure_fields()
    fourth = stamp + '_abcdef012348'
    fourth_run = direct.replace(test, fourth)
    before_create = dict(data, testId=fourth, status='INSUFFICIENT_DATA',
        stages=dict(app_diagnostic_stages(), android_avf='pass', vm_config='fail'),
        avfApiFailure=missing_constructor)
    false_attempt = dict(before_create, stages=dict(before_create['stages'], vm_create='fail'))
    expect('AVF_DENY_FALSE_CREATE_ATTEMPT', commit([create(fourth_run, false_attempt, True)], token), 403)
    expect('AVF_CONSTRUCTOR_WITHOUT_SNAPSHOT', commit([create(fourth_run, before_create, True)], token), 200)
    windows_failure = dict(summary, kind='AVF_RUNTIME', avfApiFailure=dict(missing_constructor, guest='WINDOWS'))
    windows_error = direct + '/errors/' + fourth
    windows_failure['reportId'] = fourth
    del windows_failure['status']
    expect('AVF_WINDOWS_CONSTRUCTOR_ERROR', commit([create(windows_error, windows_failure, True)], token), 200)

    expect('DIRECT_DEVICE_RUN_OWNER_GET', request(FIRESTORE + direct, token), 200)
    expect('DIRECT_DEVICE_RUN_OTHER_GET', request(FIRESTORE + direct, other), 403)
    expect('DIRECT_DEVICE_RUN_WRONG_MODEL', commit([create(direct.replace('/tablet/', '/other/'), failure, True)], token), 403)
    expect('DIRECT_LINKED_ERROR_WRONG_OWNER', commit([create(linked_direct, summary, True)], other), 403)
    expect('DIRECT_LINKED_ERROR_CREATE', commit([create(linked_direct, summary, True)], token), 200)
    expect('DIRECT_LINKED_ERROR_NO_READ', request(FIRESTORE + linked_direct, token), 403)
    live = dict(compatible, manufacturer='samsung', model='sm-x736b', appVersion='1.2.5-platform.94',
        androidRelease='17', configuration='api37-ram11-cpu8', failureCodes='',
        device={'androidApi': 37, 'ramGiB': 11, 'cpuCount': 8}, avf={'guestMemoryMiB': 3895},
        platform={'device': 'gts11', 'socManufacturer': 'Mediatek', 'socModel': 'MT6991',
                  'gpu': 'NOT_TESTED', 'hostMemoryBytes': 11793805312, 'hostCpuCount': 8},
        effectiveProfile={'memoryMiB': 4096, 'cpuCount': 1, 'protectedVm': False,
                          'recommendedBackend': 'headless', 'recommendedRenderer': 'none',
                          'recommendedTransport': 'console', 'recommendedTopology': 'CPU_TOPOLOGY_ONE_CPU',
                          'confidence': 'on-device-observations-only', 'buildHash': 'a' * 64, 'runtimeHash': 'b' * 64},
        stages=dict(app_diagnostic_stages()) | compatible['stages'] | {'uboot': 'pass'})
    live_path = f'/manufacturers/samsung/sm-x736b/{owner[:12]}/runs/{second}'
    expect('TABLET_SUCCESS_PAYLOAD', commit([create(live_path, live, True)], token), 200)
    failure_test = second[:-12] + 'f' * 12
    failure_path = live_path.replace(second, failure_test)
    live_failure = dict(live, testId=failure_test, status='NEEDS_WORK',
        stages=dict(live['stages'], h264_transport='fail'),
        effectiveProfile=dict(live['effectiveProfile'], network='nat', storage='enabled',
                              gpu='software', share='disabled'),
        failureCodes='h264_transport:AVC_DECODE_PROOF_FAILED',
        failureContext=dict(stage='h264_transport', code='AVC_DECODE_PROOF_FAILED',
                            exception='IOException',
                            apiOperation='android.system.virtualmachine.VirtualMachine.connectToVsockServer',
                            requestedMemoryMiB=4096))
    expect('TABLET_FAILURE_PAYLOAD', commit([create(failure_path, live_failure, True)], token), 200)
    base['main']()


if __name__ == '__main__':
    main()
