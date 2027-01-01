#!/usr/bin/env python3
"""Aggregate OpenAVF Firebase diagnostics & AVF snapshots into a version report.

Reads `diagnostic_reports` and `avf_snapshots` (plus optional legacy v3
`manufacturers/.../runs`) from Firestore via Admin SDK (`google-cloud-firestore`)
or Firestore REST API, or from a local `--mock-input` JSON fixture for tests.

Outputs under `<output-root>/<version>/`:
  - `SUMMARY.md`  (human & AI-agent triage report)
  - `summary.json` (structured aggregation)
  - `clusters/<cluster_slug>/sample_<N>.log` (2-3 representative raw logs per cluster)
"""

from __future__ import annotations

import argparse
import collections
import datetime as dt
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any

DEFAULT_PROJECT = "u-avf-7481c"
DEFAULT_OUTPUT_ROOT = Path("scratch/diag_reports")


def parse_timestamp(value: Any) -> dt.datetime | None:
    if value is None:
        return None
    if isinstance(value, dt.datetime):
        return value if value.tzinfo else value.replace(tzinfo=dt.timezone.utc)
    if isinstance(value, (int, float)):
        return dt.datetime.fromtimestamp(value, tz=dt.timezone.utc)
    if isinstance(value, str):
        text = value.strip()
        if not text:
            return None
        if text.endswith("Z"):
            text = text[:-1] + "+00:00"
        try:
            parsed = dt.datetime.fromisoformat(text)
            return parsed if parsed.tzinfo else parsed.replace(tzinfo=dt.timezone.utc)
        except ValueError:
            pass
        # Fallback for testId timestamp prefix: 2026-12-01_14-30-00_123
        m = re.match(r"^(\d{4}-\d{2}-\d{2})_(\d{2})-(\d{2})-(\d{2})", text)
        if m:
            try:
                return dt.datetime.fromisoformat(
                    f"{m.group(1)}T{m.group(2)}:{m.group(3)}:{m.group(4)}+00:00"
                )
            except ValueError:
                return None
    return None


def decode_firestore_value(v: dict[str, Any]) -> Any:
    if "stringValue" in v:
        return v["stringValue"]
    if "integerValue" in v:
        return int(v["integerValue"])
    if "doubleValue" in v:
        return float(v["doubleValue"])
    if "booleanValue" in v:
        return bool(v["booleanValue"])
    if "timestampValue" in v:
        return v["timestampValue"]
    if "nullValue" in v:
        return None
    if "mapValue" in v:
        fields = v["mapValue"].get("fields", {})
        return {k: decode_firestore_value(val) for k, val in fields.items()}
    if "arrayValue" in v:
        values = v["arrayValue"].get("values", [])
        return [decode_firestore_value(item) for item in values]
    return v


def decode_rest_document(doc: dict[str, Any]) -> dict[str, Any]:
    fields = doc.get("fields", {})
    out = {k: decode_firestore_value(v) for k, v in fields.items()}
    name = doc.get("name", "")
    if name:
        out.setdefault("_docId", name.rsplit("/", 1)[-1])
        out.setdefault("_path", name)
    return out


def load_firebase_cli_token(refresh_if_expired: bool = True) -> str:
    """Read cached OAuth access token from `firebase login` configstore if present."""
    candidates = [
        Path.home() / ".config" / "configstore" / "firebase-tools.json",
    ]
    appdata = os.environ.get("APPDATA")
    if appdata:
        candidates.append(Path(appdata) / "configstore" / "firebase-tools.json")
    for path in candidates:
        if not path.is_file():
            continue
        try:
            cfg = json.loads(path.read_text(encoding="utf-8"))
            tokens = cfg.get("tokens", {})
            tok = tokens.get("access_token", "")
            expires_at = tokens.get("expires_at", 0)
            now_ms = dt.datetime.now(tz=dt.timezone.utc).timestamp() * 1000
            if refresh_if_expired and expires_at and now_ms >= (expires_at - 60_000):
                import shutil, subprocess
                fb = shutil.which("firebase.cmd") or shutil.which("firebase")
                if fb:
                    subprocess.run([fb, "projects:list"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=25)
                    return load_firebase_cli_token(refresh_if_expired=False)
            if isinstance(tok, str) and tok.strip():
                return tok.strip()
        except Exception:
            continue
    return ""


def fetch_collection_group_via_rest(
    project: str, collection_id: str, token: str, limit: int = 2000
) -> list[dict[str, Any]]:
    """Run a Firestore REST structuredQuery across a collectionGroup (e.g. runs, errors)."""
    url = f"https://firestore.googleapis.com/v1/projects/{project}/databases/(default)/documents:runQuery"
    body = json.dumps({
        "structuredQuery": {
            "from": [{"collectionId": collection_id, "allDescendants": True}],
            "limit": limit,
        }
    }).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=body,
        method="POST",
        headers={
            "Authorization": f"Bearer {token}",
            "Content-Type": "application/json",
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=45) as resp:
            rows = json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as err:
        detail = err.read().decode("utf-8", "ignore")[:240]
        print(f"WARN: REST collectionGroup {collection_id} HTTP {err.code}: {detail}", file=sys.stderr)
        return []
    docs: list[dict[str, Any]] = []
    for row in rows:
        doc = row.get("document")
        if doc:
            docs.append(decode_rest_document(doc))
    return docs


def parse_manufacturer_from_path(path: str) -> tuple[str, str]:
    """Extract (manufacturer, model) from a manufacturers/... Firestore path."""
    m = re.search(r"/documents/manufacturers/([^/]+)/(?:models/)?([^/]+)/", "/" + path.lstrip("/"))
    if m:
        return m.group(1), m.group(2)
    return "unknown", "unknown"


def fetch_via_rest(project: str, collection: str, token: str, page_size: int = 300) -> list[dict[str, Any]]:
    base = f"https://firestore.googleapis.com/v1/projects/{project}/databases/(default)/documents/{collection}"
    docs: list[dict[str, Any]] = []
    page_token = ""
    while True:
        params = {"pageSize": str(page_size)}
        if page_token:
            params["pageToken"] = page_token
        url = f"{base}?{urllib.parse.urlencode(params)}"
        req = urllib.request.Request(url, headers={"Authorization": f"Bearer {token}"})
        try:
            with urllib.request.urlopen(req, timeout=30) as resp:
                payload = json.loads(resp.read().decode("utf-8"))
        except urllib.error.HTTPError as err:
            if err.code == 404:
                return docs
            raise RuntimeError(f"Firestore REST HTTP {err.code} on {collection}: {err.read().decode('utf-8', 'ignore')[:240]}") from err
        for raw in payload.get("documents", []):
            docs.append(decode_rest_document(raw))
        page_token = payload.get("nextPageToken", "")
        if not page_token:
            break
    return docs


def normalize_doc(doc: dict[str, Any], kind: str) -> dict[str, Any]:
    """Ensure consistent keys across v4 documents and optional legacy v3 documents."""
    out = dict(doc)
    created = parse_timestamp(
        out.get("createdAt") or out.get("submittedAt") or out.get("timestamp") or out.get("reportId") or out.get("snapshotId")
    )
    out["_createdAt"] = created
    out["createdAtIso"] = created.isoformat() if created else "unknown"
    out["appVersion"] = str(out.get("appVersion") or "unknown")
    out["appVersionBase"] = out["appVersion"].split("/", 1)[0].strip() or "unknown"
    out["versionCode"] = int(out.get("versionCode") or 0)
    guest = str(out.get("guestOs") or out.get("guest") or "none").lower()
    if "win" in guest:
        guest = "windows"
    elif "ubuntu" in guest or "linux" in guest:
        guest = "ubuntu"
    elif guest not in ("windows", "ubuntu", "none"):
        guest = "none"
    out["guestOs"] = guest
    out["graphicsProfile"] = str(out.get("graphicsProfile") or out.get("effectiveProfile", {}).get("recommendedRenderer") or "unknown").lower()
    out["vcpuCount"] = int(out.get("vcpuCount") or out.get("effectiveProfile", {}).get("cpuCount") or 0)
    out["vmRamMb"] = int(out.get("vmRamMb") or out.get("effectiveProfile", {}).get("memoryMiB") or out.get("avf", {}).get("guestMemoryMiB") or 0)
    out["deviceModel"] = str(out.get("deviceModel") or out.get("model") or "unknown")
    out["manufacturer"] = str(out.get("manufacturer") or "unknown")
    platform = out.get("platform") if isinstance(out.get("platform"), dict) else {}
    soc_default = f"{platform.get('socManufacturer', '')} {platform.get('socModel', '')}".strip() or "unknown"
    out["soc"] = str(out.get("soc") or soc_default)
    out["gpuRenderer"] = str(out.get("gpuRenderer") or platform.get("gpu") or "unknown")
    device_map = out.get("device") if isinstance(out.get("device"), dict) else {}
    out["androidApi"] = int(out.get("androidApi") or device_map.get("androidApi") or 0)
    out["totalRamGb"] = int(out.get("totalRamGb") or device_map.get("ramGiB") or 0)

    if kind == "snapshot":
        status = str(out.get("status") or ("COMPATIBLE" if out.get("avfPassed") else "INSUFFICIENT_DATA")).upper()
        out["status"] = status
        out["avfPassed"] = bool(out.get("avfPassed") if "avfPassed" in out else status == "COMPATIBLE")
        fc = out.get("failureContext") if isinstance(out.get("failureContext"), dict) else {}
        out["stage"] = str(out.get("stage") or fc.get("stage") or ("all_passed" if out["avfPassed"] else "avf_init"))
        out["errorCode"] = str(out.get("errorCode") or fc.get("code") or ("OK" if out["avfPassed"] else "UNKNOWN"))
        out["errorSignature"] = str(
            out.get("errorSignature") or f"{out['guestOs']}:{out['stage']}:{out['errorCode'].lower()}"
        )
        out["avfModuleVersion"] = str(out.get("avfModuleVersion") or "unavailable")
        out["ubuntuVerdict"] = str(out.get("ubuntuVerdict") or ("ready_single_cpu" if out["avfPassed"] else "not_tested"))
        out["windowsVerdict"] = str(out.get("windowsVerdict") or "not_tested")
        out["gpuAccelVerdict"] = str(out.get("gpuAccelVerdict") or "not_tested")
        out["softRenderVerdict"] = str(out.get("softRenderVerdict") or "not_tested")
        out["gpuVendor"] = str(out.get("gpuVendor") or "unknown")
        out["gpuDriverVersion"] = str(out.get("gpuDriverVersion") or "")
        out["gpuFailStage"] = str(out.get("gpuFailStage") or "not_tested")
        out["windowsSmpCpus"] = int(out.get("windowsSmpCpus") or 0)
        out["windowsAcpiTables"] = str(out.get("windowsAcpiTables") or "")
        out["multicoreReady"] = bool(out.get("multicoreReady", out["vcpuCount"] > 1 and out["avfPassed"]))
        out["logTail"] = str(out.get("logTail") or out.get("failureCodes") or "")
        out["docId"] = str(out.get("snapshotId") or out.get("testId") or out.get("_docId") or "unknown")
    else:
        raw_kind = str(out.get("kind") or "").upper()
        raw_op = str(out.get("operation") or "").upper()
        inferred_stage = str(out.get("stage") or "")
        if not inferred_stage:
            if raw_kind == "KD_MEMORY_REPLY":
                inferred_stage = "windows_boot"
            elif raw_kind == "DISPLAY_CONNECTION" or raw_op == "DISPLAY_RECONNECT":
                inferred_stage = "display_connect"
            elif raw_kind == "AVF_RUNTIME":
                inferred_stage = "avf_init"
            elif raw_op in ("SHUTDOWN", "REBOOT"):
                inferred_stage = "shutdown_hang"
            elif raw_kind == "GUEST_RUNTIME":
                inferred_stage = "windows_boot" if out["guestOs"] == "windows" else "guest_boot"
            else:
                inferred_stage = "runtime_crash"
        out["stage"] = inferred_stage
        raw_status = str(out.get("status") or "").strip()
        default_code = f"KD_STATUS_{raw_status.upper()}" if (raw_kind == "KD_MEMORY_REPLY" and raw_status) else (raw_kind or "UNKNOWN")
        out["errorCode"] = str(out.get("errorCode") or default_code)
        out["errorSignature"] = str(
            out.get("errorSignature") or f"{out['guestOs']}:{out['stage']}:{out['errorCode'].lower()}"
        )
        out["exitReason"] = str(out.get("exitReason") or "none")
        raw_tail = str(out.get("logTail") or "")
        if not raw_tail and (raw_kind or raw_op):
            parts = [f"v3_incident appVersion={out['appVersion']} guest={out['guestOs']}"]
            if raw_op:
                parts.append(f"operation={raw_op}")
            if raw_kind:
                parts.append(f"kind={raw_kind}")
            if raw_status:
                parts.append(f"status=0x{raw_status}")
            raw_tail = " ".join(parts)
        out["logTail"] = raw_tail
        out["docId"] = str(out.get("reportId") or out.get("_docId") or "unknown")
    return out


def fetch_from_firestore(
    project: str,
    version: str | None,
    guest_os: str | None,
    since: dt.datetime | None,
    credentials_path: str | None,
    include_legacy_v3: bool,
) -> tuple[list[dict[str, Any]], list[dict[str, Any]]]:
    if credentials_path:
        os.environ["GOOGLE_APPLICATION_CREDENTIALS"] = credentials_path

    bearer = os.environ.get("FIREBASE_ACCESS_TOKEN", "").strip()
    has_creds = bool(os.environ.get("GOOGLE_APPLICATION_CREDENTIALS"))
    if not has_creds and not bearer:
        bearer = load_firebase_cli_token()

    if not has_creds and bearer:
        reports = [normalize_doc(d, "report") for d in fetch_via_rest(project, "diagnostic_reports", bearer)]
        snapshots = [normalize_doc(d, "snapshot") for d in fetch_via_rest(project, "avf_snapshots", bearer)]
        if include_legacy_v3:
            seen_snap_ids = {s["docId"] for s in snapshots}
            seen_snap_stamps = {
                (s["manufacturer"].lower(), s["deviceModel"].lower(), s["docId"][:23])
                for s in snapshots if len(s["docId"]) >= 23
            }
            for raw in fetch_collection_group_via_rest(project, "runs", bearer):
                path = raw.get("_path", "")
                if "/documents/manufacturers/" not in path:
                    continue
                mfr, mdl = parse_manufacturer_from_path(path)
                raw.setdefault("manufacturer", mfr)
                raw.setdefault("model", mdl)
                doc = normalize_doc(raw, "snapshot")
                stamp_key = (doc["manufacturer"].lower(), doc["deviceModel"].lower(), doc["docId"][:23])
                if doc["docId"] not in seen_snap_ids and stamp_key not in seen_snap_stamps:
                    snapshots.append(doc)
                    seen_snap_ids.add(doc["docId"])
                    seen_snap_stamps.add(stamp_key)
            seen_rep_ids = {r["docId"] for r in reports}
            for raw in fetch_collection_group_via_rest(project, "errors", bearer):
                path = raw.get("_path", "")
                if "/documents/manufacturers/" not in path:
                    continue
                mfr, mdl = parse_manufacturer_from_path(path)
                raw.setdefault("manufacturer", mfr)
                raw.setdefault("model", mdl)
                doc = normalize_doc(raw, "report")
                if doc["docId"] not in seen_rep_ids:
                    reports.append(doc)
                    seen_rep_ids.add(doc["docId"])
        return reports, snapshots

    try:
        from google.cloud import firestore  # type: ignore
    except ImportError as exc:
        raise RuntimeError(
            "google-cloud-firestore is not installed. Run `pip install google-cloud-firestore` "
            "or set FIREBASE_ACCESS_TOKEN for REST access, or use --mock-input for local testing."
        ) from exc

    client = firestore.Client(project=project)

    def query_collection(name: str, kind: str) -> list[dict[str, Any]]:
        ref: Any = client.collection(name)
        if version:
            ref = ref.where("appVersion", "==", version)
        if guest_os and kind == "report":
            ref = ref.where("guestOs", "==", guest_os)
        if since is not None:
            ref = ref.where("createdAt", ">=", since)
        try:
            stream = list(ref.order_by("createdAt", direction=firestore.Query.DESCENDING).stream())
        except Exception:
            # Fallback if composite index is not deployed yet: scan filtered/all and filter in Python.
            stream = list(client.collection(name).stream())
        results = []
        for snap in stream:
            data = snap.to_dict() or {}
            data["_docId"] = snap.id
            data["_path"] = snap.reference.path
            results.append(normalize_doc(data, kind))
        return results

    reports = query_collection("diagnostic_reports", "report")
    snapshots = query_collection("avf_snapshots", "snapshot")

    if include_legacy_v3:
        # Also collect legacy v3/1.2.7 runs and runtime errors under manufacturers/...
        seen_snap_ids = {s["docId"] for s in snapshots}
        seen_snap_stamps = {
            (s["manufacturer"].lower(), s["deviceModel"].lower(), s["docId"][:23])
            for s in snapshots if len(s["docId"]) >= 23
        }
        try:
            for snap in client.collection_group("runs").stream():
                path = snap.reference.path
                if not path.startswith("manufacturers/"):
                    continue
                data = snap.to_dict() or {}
                if data.get("schemaVersion") != 3:
                    continue
                doc_id = str(data.get("testId") or snap.id)
                if doc_id in seen_snap_ids:
                    continue
                mfr, mdl = parse_manufacturer_from_path("/documents/" + path)
                data.setdefault("manufacturer", mfr)
                data.setdefault("model", mdl)
                data["_docId"] = doc_id
                data["_path"] = path
                norm = normalize_doc(data, "snapshot")
                stamp_key = (norm["manufacturer"].lower(), norm["deviceModel"].lower(), norm["docId"][:23])
                if stamp_key in seen_snap_stamps:
                    continue
                snapshots.append(norm)
                seen_snap_ids.add(doc_id)
                seen_snap_stamps.add(stamp_key)
        except Exception as err:
            print(f"WARN: skipped legacy v3 runs scan: {err}", file=sys.stderr)

        seen_rep_ids = {r["docId"] for r in reports}
        try:
            for snap in client.collection_group("errors").stream():
                path = snap.reference.path
                if not path.startswith("manufacturers/"):
                    continue
                data = snap.to_dict() or {}
                doc_id = str(data.get("reportId") or snap.id)
                if doc_id in seen_rep_ids:
                    continue
                mfr, mdl = parse_manufacturer_from_path("/documents/" + path)
                data.setdefault("manufacturer", mfr)
                data.setdefault("model", mdl)
                data["_docId"] = doc_id
                data["_path"] = path
                reports.append(normalize_doc(data, "report"))
                seen_rep_ids.add(doc_id)
        except Exception as err:
            print(f"WARN: skipped legacy v3 errors scan: {err}", file=sys.stderr)

    return reports, snapshots


def filter_records(
    records: list[dict[str, Any]],
    version: str | None,
    guest_os: str | None,
    since: dt.datetime | None,
) -> list[dict[str, Any]]:
    filtered = []
    ver_base = version.split("/", 1)[0].strip() if version else None
    for r in records:
        if version and r["appVersion"] != version and r.get("appVersionBase") != ver_base:
            continue
        if guest_os and r["guestOs"] != guest_os:
            continue
        if since is not None and r["_createdAt"] is not None and r["_createdAt"] < since:
            continue
        filtered.append(r)
    filtered.sort(key=lambda item: item["createdAtIso"], reverse=True)
    return filtered


def slugify(text: str) -> str:
    cleaned = re.sub(r"[^a-zA-Z0-9._-]+", "_", text).strip("_")
    return cleaned[:96] or "cluster"


def device_key(doc: dict[str, Any]) -> str:
    mfr = doc["manufacturer"].strip().lower()
    mdl = doc["deviceModel"].strip().upper()
    soc = doc["soc"].strip()
    return f"{mfr} {mdl} ({soc}, API {doc['androidApi']})"


def pick_representative_samples(items: list[dict[str, Any]], limit: int) -> list[dict[str, Any]]:
    """Select up to `limit` samples prioritizing distinct devices and non-empty logs."""
    ordered = sorted(items, key=lambda d: (bool(d.get("logTail")), d.get("createdAtIso", "")), reverse=True)
    picked: list[dict[str, Any]] = []
    seen_devices: set[str] = set()
    for item in ordered:
        dk = device_key(item)
        if dk not in seen_devices:
            picked.append(item)
            seen_devices.add(dk)
            if len(picked) >= limit:
                return picked
    for item in ordered:
        if item not in picked:
            picked.append(item)
            if len(picked) >= limit:
                break
    return picked


def build_summary(
    version_label: str,
    guest_os_filter: str | None,
    days: int,
    reports: list[dict[str, Any]],
    snapshots: list[dict[str, Any]],
    out_dir: Path,
    max_samples: int = 3,
) -> tuple[dict[str, Any], str]:
    out_dir.mkdir(parents=True, exist_ok=True)
    clusters_dir = out_dir / "clusters"
    clusters_dir.mkdir(parents=True, exist_ok=True)

    all_docs = reports + snapshots
    unique_devices = sorted({device_key(d) for d in all_docs})
    os_counts = collections.Counter(r["guestOs"] for r in reports)
    stage_counts = collections.Counter(r["stage"] for r in reports)

    # Group failures by (guestOs, stage, errorSignature)
    grouped: dict[tuple[str, str, str], list[dict[str, Any]]] = collections.defaultdict(list)
    for r in reports:
        grouped[(r["guestOs"], r["stage"], r["errorSignature"])].append(r)

    clusters: list[dict[str, Any]] = []
    for rank, ((os_name, stage, sig), items) in enumerate(
        sorted(grouped.items(), key=lambda kv: (-len(kv[1]), kv[0])), start=1
    ):
        slug = f"{rank:02d}_{slugify(sig)}"
        cdir = clusters_dir / slug
        cdir.mkdir(parents=True, exist_ok=True)
        samples = pick_representative_samples(items, max_samples)
        sample_files: list[str] = []
        sample_excerpts: list[dict[str, str]] = []
        for idx, sample in enumerate(samples, start=1):
            rel = f"clusters/{slug}/sample_{idx}.log"
            log_path = out_dir / rel
            header = (
                f"# Report ID: {sample['docId']}\n"
                f"# Created At: {sample['createdAtIso']}\n"
                f"# App Version: {sample['appVersion']} (versionCode={sample['versionCode']})\n"
                f"# Guest OS: {sample['guestOs']} | Graphics: {sample['graphicsProfile']} | "
                f"vCPU: {sample['vcpuCount']} | VM RAM: {sample['vmRamMb']} MB\n"
                f"# Stage: {sample['stage']} | Error Code: {sample['errorCode']} | Signature: {sample['errorSignature']}\n"
                f"# Device: {sample['manufacturer']} {sample['deviceModel']} | SoC: {sample['soc']} | "
                f"GPU: {sample['gpuRenderer']} | Android API: {sample['androidApi']} | RAM: {sample['totalRamGb']} GB\n"
                f"# Exit Reason: {sample.get('exitReason', 'none')}\n"
                f"{'=' * 72}\n"
            )
            body = sample.get("logTail") or "(no raw log tail attached)"
            log_path.write_text(header + body + "\n", encoding="utf-8")
            sample_files.append(rel)
            excerpt_lines = [ln for ln in body.splitlines() if ln.strip()][-8:]
            sample_excerpts.append({
                "file": rel,
                "device": device_key(sample),
                "excerpt": "\n".join(excerpt_lines),
            })

        affected_devices = collections.Counter(device_key(i) for i in items)
        gfx_counts = collections.Counter(i["graphicsProfile"] for i in items)
        vcpu_counts = collections.Counter(i["vcpuCount"] for i in items)
        exit_reasons = collections.Counter(
            i["exitReason"] for i in items if i.get("exitReason") and i["exitReason"] != "none"
        )
        codes = collections.Counter(i["errorCode"] for i in items)

        clusters.append({
            "rank": rank,
            "guestOs": os_name,
            "stage": stage,
            "errorSignature": sig,
            "errorCodes": dict(codes),
            "count": len(items),
            "uniqueDevices": len(affected_devices),
            "multicoreCount": sum(1 for i in items if i["vcpuCount"] > 1),
            "graphicsProfiles": dict(gfx_counts),
            "vcpuDistribution": {str(k): v for k, v in sorted(vcpu_counts.items())},
            "exitReasons": dict(exit_reasons),
            "devices": [{"device": d, "count": c} for d, c in affected_devices.most_common(15)],
            "sampleLogs": sample_files,
            "sampleExcerpts": sample_excerpts,
        })

    # AVF Snapshots aggregation
    snap_passed = sum(1 for s in snapshots if s["avfPassed"])
    snap_failed = len(snapshots) - snap_passed
    snap_by_device: dict[str, dict[str, Any]] = {}
    snap_fail_stages = collections.Counter()
    snap_multicore_fail = 0
    snap_gfx_fail = 0
    for s in snapshots:
        dk = device_key(s)
        entry = snap_by_device.setdefault(dk, {
            "device": dk,
            "gpuRenderer": s["gpuRenderer"],
            "gpuVendor": s.get("gpuVendor", "unknown"),
            "gpuDriverVersion": s.get("gpuDriverVersion", ""),
            "gpuFailStage": s.get("gpuFailStage", "not_tested"),
            "windowsSmpCpus": s.get("windowsSmpCpus", 0),
            "windowsAcpiTables": s.get("windowsAcpiTables", ""),
            "total": 0,
            "passed": 0,
            "failed": 0,
            "ubuntuVerdict": s["ubuntuVerdict"],
            "windowsVerdict": s["windowsVerdict"],
            "gpuAccelVerdict": s["gpuAccelVerdict"],
            "multicoreReady": s["multicoreReady"],
            "failStages": collections.Counter(),
            "graphicsProfiles": collections.Counter(),
        })
        if entry["gpuRenderer"] in ("unknown", "NOT_TESTED") and s["gpuRenderer"] not in ("unknown", "NOT_TESTED"):
            entry["gpuRenderer"] = s["gpuRenderer"]
        if entry["gpuVendor"] == "unknown" and s.get("gpuVendor", "unknown") != "unknown":
            entry["gpuVendor"] = s["gpuVendor"]
        if not entry["gpuDriverVersion"] and s.get("gpuDriverVersion"):
            entry["gpuDriverVersion"] = s["gpuDriverVersion"]
        if entry["gpuFailStage"] in ("not_tested", "") and s.get("gpuFailStage", "not_tested") != "not_tested":
            entry["gpuFailStage"] = s["gpuFailStage"]
        if s.get("windowsSmpCpus", 0) > entry["windowsSmpCpus"]:
            entry["windowsSmpCpus"] = s["windowsSmpCpus"]
        if not entry["windowsAcpiTables"] and s.get("windowsAcpiTables") not in ("", "none"):
            entry["windowsAcpiTables"] = s["windowsAcpiTables"]
        if entry["ubuntuVerdict"] == "not_tested" and s["ubuntuVerdict"] != "not_tested":
            entry["ubuntuVerdict"] = s["ubuntuVerdict"]
        if s["windowsVerdict"] == "ready_smp_acpi" or (entry["windowsVerdict"] == "not_tested" and s["windowsVerdict"] != "not_tested"):
            entry["windowsVerdict"] = s["windowsVerdict"]
        if entry["gpuAccelVerdict"] == "not_tested" and s["gpuAccelVerdict"] != "not_tested":
            entry["gpuAccelVerdict"] = s["gpuAccelVerdict"]
        entry["multicoreReady"] = entry["multicoreReady"] or s["multicoreReady"]
        entry["total"] += 1
        entry["graphicsProfiles"][s["graphicsProfile"]] += 1
        if s["avfPassed"]:
            entry["passed"] += 1
        else:
            entry["failed"] += 1
            entry["failStages"][s["stage"]] += 1
            snap_fail_stages[s["stage"]] += 1
            if s["stage"] == "multicore_boot" or s["vcpuCount"] > 1:
                snap_multicore_fail += 1
            if s["stage"] in ("gpu_fault", "mavk_crash", "display_ready", "ubuntu_white_screen"):
                snap_gfx_fail += 1

    avf_devices_list = []
    for entry in sorted(snap_by_device.values(), key=lambda e: (-e["failed"], -e["total"], e["device"])):
        avf_devices_list.append({
            "device": entry["device"],
            "gpuRenderer": entry["gpuRenderer"],
            "gpuVendor": entry["gpuVendor"],
            "gpuDriverVersion": entry["gpuDriverVersion"],
            "gpuFailStage": entry["gpuFailStage"],
            "windowsSmpCpus": entry["windowsSmpCpus"],
            "windowsAcpiTables": entry["windowsAcpiTables"],
            "total": entry["total"],
            "passed": entry["passed"],
            "failed": entry["failed"],
            "ubuntuVerdict": entry["ubuntuVerdict"],
            "windowsVerdict": entry["windowsVerdict"],
            "gpuAccelVerdict": entry["gpuAccelVerdict"],
            "multicoreReady": entry["multicoreReady"],
            "failStages": dict(entry["failStages"]),
            "graphicsProfiles": dict(entry["graphicsProfiles"]),
        })

    summary_data = {
        "generatedAtUtc": dt.datetime.now(tz=dt.timezone.utc).isoformat(),
        "version": version_label,
        "guestOsFilter": guest_os_filter or "all",
        "days": days,
        "totals": {
            "uniqueDevices": len(unique_devices),
            "avfSnapshots": len(snapshots),
            "avfPassed": snap_passed,
            "avfFailed": snap_failed,
            "diagnosticReports": len(reports),
            "byGuestOs": dict(os_counts),
            "byStage": dict(stage_counts),
        },
        "topClusters": clusters,
        "avfSummary": {
            "total": len(snapshots),
            "passed": snap_passed,
            "failed": snap_failed,
            "failStages": dict(snap_fail_stages),
            "multicoreFailures": snap_multicore_fail,
            "graphicsFailures": snap_gfx_fail,
            "devices": avf_devices_list,
        },
    }

    md = render_markdown(summary_data)
    (out_dir / "summary.json").write_text(
        json.dumps(summary_data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8"
    )
    (out_dir / "SUMMARY.md").write_text(md, encoding="utf-8")
    return summary_data, md


def render_markdown(data: dict[str, Any]) -> str:
    t = data["totals"]
    avf = data["avfSummary"]
    lines: list[str] = [
        f"# OpenAVF Diagnostic Summary — Version `{data['version']}`",
        "",
        f"- **Generated (UTC):** `{data['generatedAtUtc']}`",
        f"- **Filters:** `version={data['version']}`, `os={data['guestOsFilter']}`, `days={data['days']}`",
        "",
        "## 1. Overview",
        "",
        "| Metric | Value |",
        "| --- | ---: |",
        f"| Unique devices | {t['uniqueDevices']} |",
        f"| Diagnostic failure reports (`diagnostic_reports`) | {t['diagnosticReports']} |",
        f"| AVF compatibility snapshots (`avf_snapshots`) | {t['avfSnapshots']} (pass: {t['avfPassed']}, fail: {t['avfFailed']}) |",
        f"| Failures by OS | {', '.join(f'`{k}`: {v}' for k, v in sorted(t['byGuestOs'].items())) or 'none'} |",
        f"| Failures by stage | {', '.join(f'`{k}`: {v}' for k, v in sorted(t['byStage'].items(), key=lambda kv: -kv[1])) or 'none'} |",
        "",
        "## 2. TOP Issue Clusters `(guestOs, stage, errorSignature)`",
        "",
    ]

    if not data["topClusters"]:
        lines.append("_No diagnostic failure reports matched the current filter._")
        lines.append("")
    else:
        lines.extend([
            "| # | Guest OS | Stage | Error Signature | Cases | Devices | Multicore | Sample Logs |",
            "| ---: | --- | --- | --- | ---: | ---: | ---: | --- |",
        ])
        for c in data["topClusters"]:
            sample_links = ", ".join(f"`{p}`" for p in c["sampleLogs"])
            lines.append(
                f"| {c['rank']} | `{c['guestOs']}` | `{c['stage']}` | `{c['errorSignature']}` | "
                f"{c['count']} | {c['uniqueDevices']} | {c['multicoreCount']} | {sample_links} |"
            )
        lines.append("")

        for c in data["topClusters"]:
            lines.extend([
                f"### Cluster #{c['rank']}: `{c['errorSignature']}` ({c['count']} cases, {c['uniqueDevices']} devices)",
                "",
                f"- **Guest OS:** `{c['guestOs']}` | **Stage:** `{c['stage']}` | **Error codes:** `{json.dumps(c['errorCodes'])}`",
                f"- **Graphics profiles:** `{json.dumps(c['graphicsProfiles'])}` | **vCPU distribution:** `{json.dumps(c['vcpuDistribution'])}`",
            ])
            if c["exitReasons"]:
                lines.append(f"- **Process exit reasons:** `{json.dumps(c['exitReasons'], ensure_ascii=False)}`")
            dev_summary = ", ".join(f"{d['device']} ({d['count']})" for d in c["devices"][:8])
            lines.append(f"- **Affected devices:** {dev_summary}")
            lines.append("- **Representative logs:**")
            for ex in c["sampleExcerpts"]:
                lines.append(f"  - `{ex['file']}` — {ex['device']}")
                lines.append("    ```text")
                for ln in ex["excerpt"].splitlines():
                    lines.append(f"    {ln}")
                lines.append("    ```")
            lines.append("")

    lines.extend([
        "## 3. AVF Snapshots Summary (`avf_snapshots`)",
        "",
        f"- **Pass / Fail:** `{avf['passed']}` passed / `{avf['failed']}` failed (total `{avf['total']}`)",
        f"- **Multicore-related failures:** `{avf['multicoreFailures']}` | **Graphics/Mavk failures:** `{avf['graphicsFailures']}`",
        f"- **Failing stages:** `{json.dumps(avf['failStages'])}`",
        "",
    ])
    if avf["devices"]:
        lines.extend([
            "| Device / SoC / API | GPU (Vendor / Driver) | Ubuntu | Windows (SMP/ACPI) | GPU Accel (Fail Stage) | Pass/Fail | Fail Stages |",
            "| --- | --- | --- | --- | --- | ---: | --- |",
        ])
        for d in avf["devices"]:
            fs = ", ".join(f"{k}:{v}" for k, v in d["failStages"].items()) or "-"
            gpu_info = d["gpuRenderer"]
            if d.get("gpuVendor", "unknown") != "unknown":
                gpu_info += f" ({d['gpuVendor']}" + (f", {d['gpuDriverVersion']}" if d.get("gpuDriverVersion") else "") + ")"
            win_info = f"`{d.get('windowsVerdict', 'not_tested')}`"
            if d.get("windowsSmpCpus", 0) > 0:
                win_info += f" ({d['windowsSmpCpus']}vCPU" + (f", {d['windowsAcpiTables']}" if d.get("windowsAcpiTables") else "") + ")"
            gpu_verdict = f"`{d.get('gpuAccelVerdict', 'not_tested')}`"
            if d.get("gpuFailStage") not in (None, "", "none", "not_tested"):
                gpu_verdict += f" ({d['gpuFailStage']})"
            lines.append(
                f"| {d['device']} | {gpu_info} | `{d.get('ubuntuVerdict', 'not_tested')}` | "
                f"{win_info} | {gpu_verdict} | {d['passed']}/{d['failed']} | `{fs}` |"
            )
        lines.append("")
    else:
        lines.append("_No `avf_snapshots` matched the current filter._")
        lines.append("")

    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", default=None, help="Filter by exact appVersion (e.g. 1.3.0)")
    parser.add_argument("--os", dest="guest_os", choices=["windows", "ubuntu", "none"], default=None,
                        help="Filter by guestOs")
    parser.add_argument("--days", type=int, default=30, help="Look back N days (0 disables time window)")
    parser.add_argument("--project", default=DEFAULT_PROJECT, help="Firebase project ID")
    parser.add_argument("--credentials", default=None, help="Path to Service Account JSON (never commit!)")
    parser.add_argument("--output-root", type=Path, default=DEFAULT_OUTPUT_ROOT,
                        help="Output root directory (default: scratch/diag_reports)")
    parser.add_argument("--mock-input", type=Path, default=None,
                        help="Local JSON fixture with {diagnostic_reports:[], avf_snapshots:[]} for offline testing")
    parser.add_argument("--no-legacy-v3", action="store_true",
                        help="Skip scanning legacy manufacturers/.../runs v3 collection group")
    parser.add_argument("--max-samples", type=int, default=3,
                        help="Representative raw logs saved per cluster (default: 3)")
    parser.add_argument("--split-by-version", action="store_true",
                        help="Also generate per-version subdirectories for every appVersion found (e.g. 1.2.7, 1.3.0)")
    args = parser.parse_args(argv)

    since = (
        dt.datetime.now(tz=dt.timezone.utc) - dt.timedelta(days=args.days)
        if args.days and args.days > 0
        else None
    )

    if args.mock_input:
        payload = json.loads(args.mock_input.read_text(encoding="utf-8"))
        raw_reports = [normalize_doc(d, "report") for d in payload.get("diagnostic_reports", [])]
        raw_snapshots = [normalize_doc(d, "snapshot") for d in payload.get("avf_snapshots", [])]
    else:
        raw_reports, raw_snapshots = fetch_from_firestore(
            project=args.project,
            version=args.version,
            guest_os=args.guest_os,
            since=since,
            credentials_path=args.credentials,
            include_legacy_v3=not args.no_legacy_v3,
        )

    reports = filter_records(raw_reports, args.version, args.guest_os, since)
    # Snapshots are filtered by version & days (and OS only if explicitly non-empty match or None)
    snapshots = filter_records(raw_snapshots, args.version, None, since)

    version_label = args.version or "all"
    out_dir = args.output_root / slugify(version_label)
    summary, _ = build_summary(
        version_label=version_label,
        guest_os_filter=args.guest_os,
        days=args.days,
        reports=reports,
        snapshots=snapshots,
        out_dir=out_dir,
        max_samples=max(1, min(10, args.max_samples)),
    )
    per_versions: list[str] = []
    if args.split_by_version and not args.version:
        versions = sorted({d["appVersionBase"] for d in (reports + snapshots) if d.get("appVersionBase") and d["appVersionBase"] != "unknown"})
        for ver in versions:
            v_reports = [r for r in reports if r.get("appVersionBase") == ver]
            v_snaps = [s for s in snapshots if s.get("appVersionBase") == ver]
            build_summary(
                version_label=ver,
                guest_os_filter=args.guest_os,
                days=args.days,
                reports=v_reports,
                snapshots=v_snaps,
                out_dir=args.output_root / slugify(ver),
                max_samples=max(1, min(10, args.max_samples)),
            )
            per_versions.append(ver)
    print(json.dumps({
        "summaryMarkdown": str(out_dir / "SUMMARY.md"),
        "summaryJson": str(out_dir / "summary.json"),
        "diagnosticReports": summary["totals"]["diagnosticReports"],
        "avfSnapshots": summary["totals"]["avfSnapshots"],
        "clusters": len(summary["topClusters"]),
        "versions": per_versions,
    }))
    return 0


if __name__ == "__main__":
    sys.exit(main())
