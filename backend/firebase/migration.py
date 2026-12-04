"""Offline-testable, append-only v3 migration. Called by mirror-reports.py."""
import datetime as dt
import hashlib
import json
import re

CHECKS = ('arm64', 'avf', 'permissions', 'platform', 'created', 'boot', 'memory', 'storage', 'vsock')
STATES = {'pass', 'fail', 'not_tested'}
MODES = {'unknown', 'disabled', 'enabled', 'unsupported', 'unavailable',
         'software', 'virgl', 'venus', 'nat', 'shared', 'private'}


def plain(value):
    if isinstance(value, dt.datetime):
        if value.tzinfo is None:
            raise ValueError('Timestamp must have a timezone')
        if hasattr(value, 'rfc3339'):
            return value.rfc3339()
        return value.astimezone(dt.timezone.utc).isoformat(timespec='microseconds')
    if isinstance(value, dict):
        return {key: plain(item) for key, item in value.items()}
    if isinstance(value, (tuple, list)):
        return [plain(item) for item in value]
    if value is None or type(value) in (str, int, bool):
        return value
    raise ValueError('Unsupported source value')


def canonical(data):
    return json.dumps(plain(data), sort_keys=True, separators=(',', ':'), ensure_ascii=True)


def digest(data):
    return hashlib.sha256(canonical(data).encode()).hexdigest()


def slug(value, limit):
    result = re.sub('[^a-z0-9]+', '-', str(value).lower()).strip('-')
    return (result or 'unknown')[:limit]


def device_id(manufacturer, model, configuration):
    identity = '\n'.join((manufacturer, model))
    suffix = hashlib.sha256(identity.encode()).hexdigest()[:16]
    return (manufacturer + '-' + model)[:80] + '-' + suffix


def source_owner(path):
    # Recognize only historical report paths, never an arbitrary stored sourcePath.
    patterns = (
        r'compatibility_devices/[^/]+/[^/]+/[^/]+/reporters/([^/]+)/tests/[^/]+',
        r'compatibility_devices/[^/]+/models/[^/]+/configurations/[^/]+/reporters/([^/]+)/tests/[^/]+',
        r'compatibility_reports/([^/]+)/runs/[^/]+',
    )
    for pattern in patterns:
        match = re.fullmatch(pattern, path)
        if match:
            return match.group(1)
    raise ValueError('Unrecognized legacy origin')


def normalize(path, data, manufacturer, model, configuration):
    owner = source_owner(path)
    timestamp = data.get('submittedAt')
    if not isinstance(timestamp, dt.datetime) or timestamp.tzinfo is None:
        raise ValueError('Missing original UTC-capable timestamp; refusing invented history')
    if data.get('consent') is not True or data.get('schemaVersion') not in (1, 2):
        raise ValueError('Not a consented legacy report')
    utc = timestamp.astimezone(dt.timezone.utc)
    label = utc.strftime('%Y-%m-%d_%H-%M-%S_') + f'{utc.microsecond // 1000:03d}'
    origin = hashlib.sha256(path.encode()).hexdigest()
    test = label + '_' + origin[:12]
    manufacturer, model = slug(manufacturer, 48), slug(model, 64)
    if not re.fullmatch(r'api[0-9]{2,3}-ram[0-9]{1,3}-cpu[0-9]{1,3}', configuration):
        configuration = f"api{max(36, min(999, int(data.get('androidApi', 36))))}-ram0-cpu1"
    source_checks = data.get('checks', data.get('results', {}))
    checks = {key: source_checks.get(key, 'not_tested') for key in CHECKS}
    if data['schemaVersion'] == 1:
        checks['boot'] = data.get('runtime', {}).get('boot', 'not_tested')
        checks['vsock'] = data.get('runtime', {}).get('vsock', 'not_tested')
    checks = {key: value if value in STATES else 'not_tested' for key, value in checks.items()}
    status = data.get('status', 'INSUFFICIENT_DATA')
    if status not in {'COMPATIBLE', 'NEEDS_WORK', 'INCOMPATIBLE', 'INSUFFICIENT_DATA'}:
        status = 'INSUFFICIENT_DATA'
    if status == 'COMPATIBLE' and set(checks.values()) != {'pass'}:
        status = 'INSUFFICIENT_DATA'
    api, ram, cpu = map(int, re.fullmatch(r'api(\d+)-ram(\d+)-cpu(\d+)', configuration).groups())
    payload = {
        'schemaVersion': 3, 'consent': True, 'submittedAt': timestamp, 'owner': owner,
        'testId': test, 'timestamp': label, 'appVersion': str(data.get('appVersion', 'legacy'))[:64],
        'androidRelease': str(data.get('androidRelease', ''))[:32], 'status': status,
        'manufacturer': manufacturer, 'model': model, 'configuration': configuration,
        'device': {'androidApi': api, 'ramGiB': ram, 'cpuCount': cpu},
        'avf': {'guestMemoryMiB': max(0, min(1048576, int(data.get('avf', {}).get('guestMemoryMiB', 0))))},
        'checks': checks, 'stages': {}, 'effectiveProfile': {},
        # Legacy sources never recorded a hash; absence is explicit, not a fabricated fingerprint.
        'buildFingerprintSha256': hashlib.sha256(b'').hexdigest(),
        'migration': {'originSha256': origin, 'sourcePayloadSha256': digest(data),
                      'sourceSchemaVersion': data['schemaVersion'], 'fingerprintAvailable': False},
    }
    return f'compatibility_devices/{device_id(manufacturer, model, configuration)}/tests/{test}', payload


def migrate(client, sources, apply=False):
    """Plan/readback all records before writes; create-only, deterministic and resumable."""
    plans, origins = {}, {}
    for path, data, manufacturer, model, config in sources:
        target, payload = normalize(path, data, manufacturer, model, config)
        source_hash = digest(data)
        if path in origins:
            if origins[path] != source_hash:
                raise ValueError('Conflicting source and mirror content; no writes performed')
            continue
        origins[path] = source_hash
        if target in plans:
            raise ValueError('Destination collision; no writes performed')
        existing = client.document(target).get()
        if existing.exists and canonical(existing.to_dict()) != canonical(payload):
            raise ValueError('Destination content mismatch; refusing overwrite')
        plans[target] = (payload, existing.exists)
    written = verified = 0
    for target, (payload, exists) in plans.items():
        if apply and not exists:
            # Never set/update/delete. A concurrent identical create can be resumed by rerunning.
            client.document(target).create(payload)
            written += 1
        if apply or exists:
            snapshot = client.document(target).get()
            if not snapshot.exists or canonical(snapshot.to_dict()) != canonical(payload):
                raise ValueError('Destination count/hash validation failed; sources untouched')
            verified += 1
    manifest = sorted((target, digest(payload)) for target, (payload, _) in plans.items())
    return {'dryRun': not apply, 'sourceCount': len(origins), 'targetCount': len(plans),
            'existing': sum(int(exists) for _, exists in plans.values()), 'created': written,
            'verified': verified, 'manifestSha256': digest(manifest),
            'validationComplete': verified == len(plans)}
