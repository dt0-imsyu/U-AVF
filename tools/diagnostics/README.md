# OpenAVF Diagnostics Version Report

`fetch_version_report.py` aggregates Firestore `diagnostic_reports` and `avf_snapshots`
(plus optional legacy v3 `manufacturers/.../runs`) into a single developer and AI-agent
triage bundle under `scratch/diag_reports/<version>/`.

## Prerequisites

- Python 3.10+
- For Admin SDK access (recommended): `pip install google-cloud-firestore`
- Service Account JSON downloaded from Firebase Console → Project settings → Service accounts →
  **Generate new private key**. Store the JSON **outside** this repository (all
  `*service-account*.json`, `*firebase-adminsdk*.json`, and `scratch/` paths are gitignored).

## Usage

```powershell
$env:GOOGLE_APPLICATION_CREDENTIALS = "C:\path\to\u-avf-7481c-service-account.json"

# Full report for version 1.3.0 over the last 30 days
python tools/diagnostics/fetch_version_report.py --version 1.3.0 --days 30

# Filter Ubuntu issues only over the last 14 days
python tools/diagnostics/fetch_version_report.py --version 1.3.0 --os ubuntu --days 14

# Offline test with a mock JSON fixture
python tools/diagnostics/fetch_version_report.py --version 1.3.0 --days 0 --mock-input path/to/mock.json
```

Alternatively, without `google-cloud-firestore`, pass an OAuth2 access token via
`FIREBASE_ACCESS_TOKEN` to use the Firestore REST API directly.

## Generated Artifacts

Under `scratch/diag_reports/<version>/`:

- `SUMMARY.md` — concise Markdown overview: version counts, TOP clusters grouped by
  `(guestOs, stage, errorSignature)` with affected devices/SoCs/API levels, `avf_snapshots`
  device compatibility matrix, and inline excerpts pointing to sample logs.
- `summary.json` — machine-readable JSON with the same metrics and clusters.
- `clusters/<rank>_<signature>/sample_<1..3>.log` — up to 3 representative raw log tails
  per cluster (prioritizing distinct device models/SoCs).

## Deploying Firestore Rules & Composite Indexes

Composite indexes for `diagnostic_reports` and `avf_snapshots` live in the repository root
[`firestore.indexes.json`](../../firestore.indexes.json) and are wired into
[`backend/firebase/firebase.json`](../../backend/firebase/firebase.json).

Apply rules and indexes to project `u-avf-7481c` (Firebase Spark free tier):

```powershell
firebase login
firebase deploy --only firestore:indexes --config backend/firebase/firebase.json --project u-avf-7481c
firebase deploy --only firestore:rules   --config backend/firebase/firebase.json --project u-avf-7481c
```
