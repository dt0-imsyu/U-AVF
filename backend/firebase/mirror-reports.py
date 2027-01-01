"""Mirror compatibility reports into a short path for the Firebase Console.

Source layout written by the app (long, and fixed by the shipped APK):

  compatibility_devices/{manufacturer}/{model}/{config}/reporters/{uid}/tests/{run}
  compatibility_devices/{manufacturer}/models/{model}/configurations/{config}/reporters/{uid}/tests/{run}

Target layout created here (short, read-only for clients):

  compatibility/{manufacturer}-{model}/tests/{run}

Firestore alternates collection and document, so a document id combining
manufacturer and model is the shortest shape that still groups by device.

The Admin SDK bypasses security rules, so mirroring works without changing the
client, the APK or the rules that accept reports.
"""

import argparse
import json
import os
import re
import sys

from google.cloud import firestore

TARGET_ROOT = 'compatibility'
SOURCE_ROOT = 'compatibility_devices'
V3_ROOT = 'manufacturers'

SLUG = re.compile(r'^[a-z0-9][a-z0-9._-]{0,127}$')


def valid_slug(value):
    return bool(value) and bool(SLUG.match(value))


def device_document_id(manufacturer, model):
    return '%s-%s' % (manufacturer, model)


def plain(value):
    """Recursively convert Firestore types into JSON-safe values."""
    if isinstance(value, dict):
        return {k: plain(v) for k, v in value.items()}
    if isinstance(value, list):
        return [plain(v) for v in value]
    if isinstance(value, tuple):
        return [plain(v) for v in value]
    return value


def report_collections(client):
    """Yield (manufacturer, model, config, tests_ref) for both source shapes.

    Walks the tree explicitly instead of using a collection-group query: a
    collection group on "tests" would also match the mirrored copies under
    compatibility/{device}/tests and would spend its read budget on them.
    """
    devices = client.collection(SOURCE_ROOT)
    for manufacturer_doc in devices.list_documents():
        manufacturer = manufacturer_doc.id
        if not valid_slug(manufacturer):
            continue
        for sub in manufacturer_doc.collections():
            name = sub.id
            if name == 'models':
                # legacy: .../{mfr}/models/{model}/configurations/{config}/reporters/{uid}/tests
                for model_doc in sub.list_documents():
                    model = model_doc.id
                    if not valid_slug(model):
                        continue
                    configs = model_doc.collection('configurations')
                    for config_doc in configs.list_documents():
                        config = config_doc.id
                        if not valid_slug(config):
                            continue
                        yield from reporter_tests(manufacturer, model, config, config_doc)
            elif name != 'tests':
                # direct: .../{mfr}/{model}/{config}/reporters/{uid}/tests
                model = name
                if not valid_slug(model):
                    continue
                for config_doc in sub.list_documents():
                    config = config_doc.id
                    if not valid_slug(config):
                        continue
                    yield from reporter_tests(manufacturer, model, config, config_doc)


def reporter_tests(manufacturer, model, config, config_doc):
    reporters = config_doc.collection('reporters')
    for reporter_doc in reporters.list_documents():
        yield manufacturer, model, config, reporter_doc.collection('tests')


def v3_manufacturer_devices(client):
    """Yield (manufacturer, model, device_doc) for v3/1.2.5/1.2.7 layouts under manufacturers/."""
    root = client.collection(V3_ROOT)
    for manufacturer_doc in root.list_documents():
        manufacturer = manufacturer_doc.id
        if not valid_slug(manufacturer):
            continue
        for sub in manufacturer_doc.collections():
            name = sub.id
            if name == 'models':
                # manufacturers/{mfr}/models/{model}/devices/{deviceId}
                for model_doc in sub.list_documents():
                    model = model_doc.id
                    if not valid_slug(model):
                        continue
                    for device_doc in model_doc.collection('devices').list_documents():
                        yield manufacturer, model, device_doc
            else:
                # manufacturers/{mfr}/{model}/{deviceId}
                model = name
                if not valid_slug(model):
                    continue
                for device_doc in sub.list_documents():
                    yield manufacturer, model, device_doc


def mirror_v3_manufacturers(client, dry_run=False, verbose=False):
    """Mirror v3/1.2.7 runs and runtime errors from manufacturers/ into compatibility/{mfr}-{model}/."""
    seen = copied = skipped = devices = errors_copied = 0
    for manufacturer, model, device_doc in v3_manufacturer_devices(client):
        devices += 1
        if verbose:
            print('v3 device %s/%s/%s' % (manufacturer, model, device_doc.id), file=sys.stderr)
        device_id = device_document_id(manufacturer, model)
        target_tests = client.collection(TARGET_ROOT).document(device_id).collection('tests')
        target_errors = client.collection(TARGET_ROOT).document(device_id).collection('errors')

        for run_snap in device_doc.collection('runs').stream():
            seen += 1
            data = run_snap.to_dict() or {}
            if not data:
                skipped += 1
                continue
            run_id = run_snap.id
            destination = target_tests.document(run_id)
            if not destination.get().exists:
                payload = plain(data)
                payload.update({
                    'manufacturer': manufacturer,
                    'model': model,
                    'configuration': data.get('configuration', ''),
                    'run': run_id,
                    'sourcePath': run_snap.reference.path,
                    'mirroredAt': firestore.SERVER_TIMESTAMP,
                })
                if dry_run:
                    print('would mirror v3 %s -> %s' % (run_snap.reference.path, destination.path))
                else:
                    destination.set(payload)
                copied += 1
            else:
                skipped += 1

            # Mirror errors nested under runs/{testId}/errors/{reportId}
            for err_snap in run_snap.reference.collection('errors').stream():
                err_data = err_snap.to_dict() or {}
                if not err_data:
                    continue
                err_dest = target_errors.document(err_snap.id)
                if err_dest.get().exists:
                    continue
                err_payload = plain(err_data)
                err_payload.update({
                    'manufacturer': manufacturer,
                    'model': model,
                    'runId': run_id,
                    'sourcePath': err_snap.reference.path,
                    'mirroredAt': firestore.SERVER_TIMESTAMP,
                })
                if dry_run:
                    print('would mirror v3 error %s -> %s' % (err_snap.reference.path, err_dest.path))
                else:
                    err_dest.set(err_payload)
                errors_copied += 1

        # Mirror standalone device errors under {deviceId}/errors/{reportId}
        for err_snap in device_doc.collection('errors').stream():
            err_data = err_snap.to_dict() or {}
            if not err_data:
                continue
            err_dest = target_errors.document(err_snap.id)
            if err_dest.get().exists:
                continue
            err_payload = plain(err_data)
            err_payload.update({
                'manufacturer': manufacturer,
                'model': model,
                'sourcePath': err_snap.reference.path,
                'mirroredAt': firestore.SERVER_TIMESTAMP,
            })
            if dry_run:
                print('would mirror v3 error %s -> %s' % (err_snap.reference.path, err_dest.path))
            else:
                err_dest.set(err_payload)
            errors_copied += 1

    return {
        'v3Devices': devices,
        'v3Inspected': seen,
        'v3Mirrored': copied,
        'v3ErrorsMirrored': errors_copied,
        'v3Skipped': skipped,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--project', default='u-avf-7481c')
    parser.add_argument('--dry-run', action='store_true',
                         help='report what would be written without writing')
    parser.add_argument('--target-v3', action='store_true',
                        help='migrate legacy sources and mirror-only history to the v3 path; dry-run by default')
    parser.add_argument('--apply', action='store_true',
                        help='explicitly create v3 documents (requires --target-v3; never deletes sources)')
    parser.add_argument('--verbose', action='store_true',
                        help='print every device group inspected')
    args = parser.parse_args()
    if args.apply and (not args.target_v3 or args.dry_run):
        parser.error('--apply requires --target-v3 and cannot be combined with --dry-run')

    client = firestore.Client(project=args.project)
    if args.target_v3:
        from migration import migrate
        print(json.dumps(migrate(client, migration_sources(client), apply=args.apply)))
        return 0

    seen = copied = skipped = groups = 0
    for manufacturer, model, config, tests in report_collections(client):
        groups += 1
        if args.verbose:
            print('group %s/%s/%s' % (manufacturer, model, config), file=sys.stderr)
        device_id = device_document_id(manufacturer, model)
        target = client.collection(TARGET_ROOT).document(device_id).collection('tests')

        for report in tests.stream():
            seen += 1
            data = report.to_dict() or {}
            if not data:
                skipped += 1
                continue

            run = report.id
            destination = target.document(run)
            if destination.get().exists:
                skipped += 1
                continue

            payload = plain(data)
            payload.update({
                'manufacturer': manufacturer,
                'model': model,
                'configuration': config,
                'run': run,
                'sourcePath': report.reference.path,
                'mirroredAt': firestore.SERVER_TIMESTAMP,
            })

            if args.dry_run:
                print('would mirror %s -> %s' % (report.reference.path, destination.path))
            else:
                destination.set(payload)
            copied += 1

    v3_stats = mirror_v3_manufacturers(client, dry_run=args.dry_run, verbose=args.verbose)
    summary = {
        'groups': groups,
        'inspected': seen,
        'mirrored': copied,
        'skipped': skipped,
        'dryRun': args.dry_run,
    }
    summary.update(v3_stats)
    print(json.dumps(summary))
    return 0


def migration_sources(client):
    """Reuse the existing explicit walker; never collection-group scan new reports."""
    for manufacturer, model, config, tests in report_collections(client):
        for report in tests.stream():
            yield report.reference.path, report.to_dict(), manufacturer, model, config
    for owner in client.collection('compatibility_reports').list_documents():
        for report in owner.collection('runs').stream():
            data = report.to_dict()
            yield report.reference.path, data, data.get('manufacturer', 'unknown'), data.get('model', 'unknown'), ''
    # Include orphaned mirrors too. Deduplication uses their validated original path.
    for device in client.collection(TARGET_ROOT).list_documents():
        for report in device.collection('tests').stream():
            data = report.to_dict()
            origin = data.get('sourcePath', '')
            manufacturer, model, config = (data.get(key, '') for key in ('manufacturer','model','configuration'))
            for key in ('manufacturer', 'model', 'configuration', 'run', 'sourcePath', 'mirroredAt'):
                data.pop(key, None)
            yield origin, data, manufacturer, model, config


if __name__ == '__main__':
    sys.exit(main())
