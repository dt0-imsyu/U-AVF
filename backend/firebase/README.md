# Compatibility reports (u-avf-7481c)

Opt-in compatibility ingest. Firestore location: europe-central2. No paid services
or billing upgrade are needed.

## U-AVF 1.2.5 / schemaVersion 3

The new client creates one immutable document:

```text
manufacturers/{manufacturer}/{model}/{shortDeviceId}/runs/{YYYY-MM-DD_HH-mm-ss_SSS}_{12 hex characters}
```

Manufacturer and model are normalized slugs. The device path uses the first
12 characters of the Firebase anonymous installation identifier. Each report
is authorized against the complete anonymous UID. Configuration and OTA identity are
stored in each test. Test IDs use UTC, millisecond precision and a random
suffix. The client persists the ID and destination format before sending, so
retries after a lost response address the same document. Existing reports and
staged retries retain their original paths, including the earlier hierarchy
with `models` and `devices` collections.
`testedAt` supplied by the caller determines the readable ID; otherwise the
client uses the current UTC time. `submittedAt` is always a server timestamp.

| Field | Contract |
| --- | --- |
| `schemaVersion`, `consent`, `owner` | `3`, `true`, authenticated anonymous UID |
| `testId`, `timestamp` | Full document ID and its UTC timestamp prefix |
| `manufacturer`, `model`, `configuration` | Normalized hardware group; same configuration format as v2 |
| `appVersion`, `androidRelease` | At most 64 and 32 characters |
| `checks`, `status`, `device`, `avf` | Existing bounded v2 outcomes and resource measurements |
| `buildFingerprintSha256` | SHA-256 only; never a raw Android build fingerprint |
| `stages` | Allowlisted lowercase diagnostic stage names → `pass`, `fail`, `unsupported`, `not_tested`, `timeout`, `blocked`, `not_selected` |
| `effectiveProfile` | Optional bounded numbers, booleans, mode/recommendation strings and SHA-256 hashes |
| `failureCodes` | Optional stage/code pairs from the probe. No raw exception messages or logs. |
| `failureContext` | First observed failing stage and code, with the exception class, AVF operation and requested VM RAM when available. |

`CompatibilityUpload.send(Context, boolean, String, Group, JSONObject)` remains
the client entry point. The `JSONObject` uses Firestore REST field wrappers.
Optional `stages` and `effectiveProfile` use `mapValue.fields`; `testedAt` is an
ISO-8601 `stringValue`. An overload accepts the same arguments plus a plain JSON
details object containing `stages` and `effectiveProfile`. Stage detail text,
raw logs, tokens, serial numbers and raw fingerprints are not accepted. Callers
must still check the saved opt-in choice; `consent=false` does no authentication
or network I/O.

Profile keys are `memoryMiB` (0..1048576), `cpuCount` (0..999), `protectedVm`
(boolean), `network`, `storage`, `gpu`, `share` (enumerated modes),
`recommendedBackend`, `recommendedRenderer`, `recommendedTransport`,
`recommendedTopology`, `confidence` (1..64 restricted characters), and
`buildHash`/`runtimeHash` (64 lowercase hex characters). No arbitrary nested JSON
is accepted. These remain untrusted client claims.

Rules allow authenticated owner-only create and owner-only single-document get
for delivery confirmation. Lists, updates (including owner changes), deletes,
other-owner reads and unknown fields are denied. This path does **not** reuse
the v2 32-slot quota: fresh anonymous identities already bypass that quota.
App Check and server-side rate limiting remain release-hardening work.
The rules for this hierarchy are active in `u-avf-7481c`. The 2026-12-03
update accepts digits in diagnostic stage names used by error fields. The
Android client derives its stage list from `DiagnosticRun.Stage`, and the
emulator tests submit every stage from that enum.

### Append-only migration

The existing `mirror-reports.py` from commit `6bd05a8` now also supports
`--target-v3`; its legacy mirror mode and scheduled workflow are unchanged.
The v3 mode reuses the explicit legacy tree walker, includes v1 and mirror-only
history, and never scans new v3 reports as migration sources. It uses Admin SDK
credentials supplied outside the repository. **Do not run these production
commands without separate operator authorization.**

```powershell
# Read-only plan by default; no writes:
python backend/firebase/mirror-reports.py --project PROJECT --target-v3
# Explicitly authorized create-only apply:
python backend/firebase/mirror-reports.py --project PROJECT --target-v3 --apply
```

All records are planned and checked before the first create. A deterministic
origin-path hash deduplicates a source and its mirror and supplies the ID suffix;
the UID itself is never included in the new ID or a copied source-path field.
Original `submittedAt` values (including SDK nanosecond precision) are retained.
Sources without a valid original timestamp or consent are rejected, not assigned
invented timestamps. Original report fields are projected into the safe schema;
unknown private fields are not copied.

Admin-only `migration` metadata records origin/source-payload SHA-256 hashes,
source schema version and the absence of a historical fingerprint. Migrated
reports use SHA-256 of the empty string as the unavailable fingerprint sentinel;
`migration.fingerprintAvailable=false` distinguishes this from an observed hash.
The client rules do not permit clients to supply migration metadata.

The JSON summary includes source/target counts, existing/created/verified counts
and a deterministic sorted target-content manifest SHA-256. Apply reads every
destination back and compares canonical contents. Any mismatch or conflicting
mirror content stops the operation without overwriting a document. After an
interruption, rerun the same command: matching destinations are verified and
skipped. Concurrent destination creation may stop an apply; rerunning is safe.
No source, mirror, receipt or slot is updated or deleted. A dry-run with pending
copies has `validationComplete=false`; only apply (or an already-complete target)
can verify the complete target count/hash. No production migration was performed.

### Local verification and dashboard

The runtime error card offers **Report and exit** when the VM is stopped.
After that explicit action, the app submits the guest, operation, classified
failure, app and Android versions, and an anonymous Firebase installation ID.
KD failures can include a numeric status code. Raw logs remain local.
Incidents are immutable. The app adds them under the latest acknowledged run
as `runs/{testId}/errors/{reportId}`. If the installation has no acknowledged
run, it uses `errors/{reportId}` under the device. The local rules suite rejects
links to missing runs or runs owned by another installation, along with reads,
overwrites, requests without consent and unlisted fields.

```powershell
python backend/firebase/test-migration.py
node --test backend/firebase/test-schema.mjs
npx.cmd --yes firebase-tools@14.23.0 emulators:exec --only auth,firestore --project demo-uavf --config backend/firebase/firebase.json "python backend/firebase/test-v3-rules.py"
npx.cmd --yes firebase-tools@14.23.0 emulators:exec --only firestore --project demo-uavf --config backend/firebase/firebase.json "python backend/firebase/test-migration-emulator.py"
```

The rule test includes the shipped v1/v2 acceptance/denial regression suite.
All emulator tests use a loopback demo project; the migration integration test
refuses a non-loopback `FIRESTORE_EMULATOR_HOST`. SDK tests require
`google-cloud-firestore`; no production credentials are needed for emulators.
The pure Java identifier test is
`android-app/tests/com/example/winavf/CompatibilityReportSchemaTest.java`.

`dashboard.html` is a local, read-only JSON export viewer, not a hosted Firebase
dashboard. Serve `backend/firebase` on a loopback HTTP server and open the page.
Import an array of `{path, data}` plain documents or REST `{name, fields}`
documents. It shows all timestamps newest-first, stage evidence and effective
recommendations, deduplicates mirrored/migrated origins, omits owner/source-path
fields and treats missing stages as `not_tested`. It has no cloud SDK, login,
cloud reads, or write operation; its CSP denies network connections. Exporting
production data is a separate operator action, not performed by the viewer.

## Historical U-AVF 1.2 schema (legacy clients retained)

- `compatibility_devices/{manufacturer}/{model}/{configuration}/reporters/{uid}/tests/{run}`
  stores each completed AVF result under its hardware group. Configuration is
  `api<N>-ram<N>-cpu<N>`, using the Android API, rounded RAM in GiB and app-visible
  processor count. Firestore alternates collections and documents, so each model
  is a collection directly under its manufacturer's document. The old
  `models/{model}/configurations/{configuration}` route remains for earlier APKs.
- `compatibility_reporters/{uid}/receipts/{run}` and
  `compatibility_reporters/{uid}/slots/{0..31}` track delivery and enforce the quota.
  A run is a random ID persisted with the local result. A single commit creates
  the report, receipt and slot, and rules require all three to agree. The
  reporter can read its own receipt or slot by ID to recover after a lost response.
- A report contains app/Android versions, check outcomes, status, consent,
  schema version, slot and server timestamp. The `device` section contains
  Android API level, rounded-up RAM in GiB and app-visible CPU count. The
  `avf` section contains the probe's reported guest memory in whole MiB
  (zero when unavailable). Earlier v2 clients can still omit both sections.
  Ubuntu, Windows and Mavk results remain separate local diagnostics.
  Report bodies are write-only to clients.
- The first-run dialog saves the sharing choice and starts the local check.
  Later checks use the saved switch on the compatibility screen.
  The report uses the completed run's
  ID. Refresh credentials stay encrypted in Android Keystore. No retry queue.

Run the Auth and Firestore emulator tests from the repository root:

```powershell
npx --yes firebase-tools@14.23.0 emulators:exec --only auth,firestore --project demo-uavf --config backend/firebase/firebase.json 'python backend/firebase/test-compatibility-rules.py'
```

The emulator accepted the grouped commit and legacy v1 write. It rejected
partial writes, replay across configurations, occupied slots, writes without
consent, another account's access and a claimed compatible result with an
unverified check. The emulators use a loopback demo project.

The then-current production rules were deployed on 2026-11-15. This historical
readback does not establish deployment of the staged v3 rules. Two legacy v2 reports were moved to the direct model
path. The report payloads and original submission timestamps matched after
the move. The previous path still accepts older APKs. The emulator covered
the new path, receipt lookup, consent, duplicate rejection and legacy writes.
The deployed v1 paths and permissions were preserved.

## Mirrored short path

Reading a run in the console used to take eight clicks:
`compatibility_devices/{manufacturer}/{model}/{configuration}/reporters/{uid}/tests/{run}`.
The path is fixed by the shipped APK, so it cannot be shortened from the rules.

`.github/workflows/mirror-reports.yml` copies each report into:

```
compatibility/{manufacturer}-{model}/tests/{run}
```

Three levels instead of eight. The workflow runs every 15 minutes and keeps a
read-only copy; the long path stays authoritative and every source report keeps
its `sourcePath`. Clients are denied all access to the mirror collection; only
the Admin SDK writes it.

Set it up once:

1. Firebase Console → Project settings → Service accounts → **Generate new
   private key**.
2. GitHub repository → Settings → Secrets and variables → Actions → **New
   repository secret**, name `FIREBASE_SERVICE_ACCOUNT`, paste the whole JSON.
3. Run the workflow manually once with `dry_run` enabled to check the output.

Because the repository is public, the standard runner is free and no payment
method is needed. Scheduled runs may be delayed under load, and GitHub disables
scheduled workflows after 60 days without repository activity.

Local check against the emulators:

```powershell
npx --yes firebase-tools@14.23.0 emulators:exec --only firestore --project demo-uavf --config backend/firebase/firebase.json 'python backend/firebase/test-mirror-script.py'
npx --yes firebase-tools@14.23.0 emulators:exec --only auth,firestore --project demo-uavf --config backend/firebase/firebase.json 'python backend/firebase/test-mirror-rules.py'
```

## Historical v1 reports

- `compatibility_reports/{anonymousUid}/runs/{0..31}`: immutable opt-in reports.
- Existing records and old clients keep their path and rules.
- Administrators can inspect the history in Firebase Console.
- Server timestamp and exact bounded field/schema validation.
- ABI/API, permissions, storage and checksum probe outcomes are separate from
  boot/vsock/actual-renderer evidence. Missing evidence remains `not_tested`.
- Never upload serial/logcat, hardware serial numbers, credentials, file names/paths,
  clipboard, screenshots or guest contents.
- Disabled consent means no authentication or upload. Permission changes must
  take effect before a new upload. This is not Firebase Analytics.

Anonymous Auth is pseudonymous, not absolute anonymity. The service sees network
metadata. 32 reports per UID is a bound, not a defence against new UID creation.
Known hardening limits: App Check / signed APK validation and automatic retention
are not implemented. Privacy notice describes the actual optional cloud flow.
Client reports are untrusted claims,
not authoritative device certifications or a remotely controlled launch policy.

Keep admin/service-account credentials OUT of the APK and repository. The client
uses a Firebase public client API key plus its own short-lived Auth token.

Live release validation2026-10-04: anonymous sign-in and one marked synthetic
report accepted. Unauthenticated create, reads, update/delete, another-owner
create, consent=false, extra fields, oversized values and run32 all rejected
with403. Two test identities removed; one synthetic report retained. This does
not certify protection against bulk creation of fresh anonymous identities.
