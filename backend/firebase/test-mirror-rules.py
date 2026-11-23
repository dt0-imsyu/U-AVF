"""Verify the new mirror-path rules: clients must be denied everything there."""

import json
import os
import sys
import uuid
from urllib.error import HTTPError
from urllib.request import Request, urlopen

PROJECT = 'demo-uavf'
DOCUMENTS = f'projects/{PROJECT}/databases/(default)/documents'


def local(var, default):
    value = os.environ.get(var, default)
    if not value.startswith(('127.0.0.1:', 'localhost:')):
        raise ValueError(f'{var} must point to a loopback emulator')
    return 'http://' + value


AUTH = local('FIREBASE_AUTH_EMULATOR_HOST', '127.0.0.1:19099')
FIRESTORE = local('FIRESTORE_EMULATOR_HOST', '127.0.0.1:18085') + '/v1/' + DOCUMENTS


def request(url, token=None, data=None):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    body = None if data is None else json.dumps(data).encode()
    try:
        with urlopen(Request(url, data=body, headers=headers), timeout=15) as r:
            return r.status, json.load(r)
    except HTTPError as e:
        return e.code, json.load(e)


def expect(label, result, *allowed):
    code, data = result
    assert code in allowed, (label, code, data)
    print(label, code, flush=True)
    return data


account = expect('ANONYMOUS_AUTH', request(
    AUTH + '/identitytoolkit.googleapis.com/v1/accounts:signUp?key=demo',
    data={'returnSecureToken': True}), 200)
uid, token = account['localId'], account['idToken']

run = uuid.uuid4().hex
mirror = f'/compatibility/samsung-sm-x736b/tests/{run}'

write = {'update': {'name': DOCUMENTS + mirror,
                    'fields': {'manufacturer': {'stringValue': 'samsung'},
                               'model': {'stringValue': 'sm-x736b'},
                               'run': {'stringValue': run}}},
         'currentDocument': {'exists': False}}

expect('MIRROR_CLIENT_WRITE_DENIED', request(FIRESTORE + ':commit', token, {'writes': [write]}), 403)
expect('MIRROR_CLIENT_GET_DENIED', request(FIRESTORE + mirror, token), 403)
expect('MIRROR_CLIENT_LIST_DENIED',
       request(FIRESTORE + '/compatibility/samsung-sm-x736b/tests', token), 403)
expect('MIRROR_UNAUTH_GET_DENIED', request(FIRESTORE + mirror), 403)
expect('MIRROR_UNAUTH_WRITE_DENIED', request(FIRESTORE + ':commit', None, {'writes': [write]}), 403)
print('MIRROR_RULES=PASS', flush=True)
