"""Merge the Compose QA APK with the backend payload assets/libs of a full APK.

The QA build only contains the Compose UI, its resources and small UI assets.
Everything the backend needs at runtime (Ubuntu/Windows images, kernels,
initrds, installer prefixes, native libraries) lives in the full base APK and
is copied here verbatim.
"""
import sys
import zipfile
from pathlib import Path

qa = Path(sys.argv[1])
base = Path(sys.argv[2])
out = Path(sys.argv[3])

if out.exists():
    out.unlink()

qa_names = set()
with zipfile.ZipFile(qa) as z:
    with zipfile.ZipFile(base) as b, zipfile.ZipFile(out, "w", compression=zipfile.ZIP_DEFLATED, allowZip64=True) as o:
        # 1) everything from the Compose build except signatures; keep its
        #    compression method and alignment-relevant flags.
        info_override = {}
        for info in z.infolist():
            if info.filename.startswith("META-INF/"):
                continue
            data = z.read(info.filename)
            qa_names.add(info.filename)
            ni = zipfile.ZipInfo(info.filename, date_time=info.date_time)
            ni.compress_type = info.compress_type
            ni.external_attr = info.external_attr
            ni.internal_attr = info.internal_attr
            ni.create_system = info.create_system
            o.writestr(ni, data)

        # 2) payload entries from the full APK: assets (VM images, installer
        #    prefixes, windows setup files, legal) and native libraries.
        copied_assets = 0
        copied_libs = 0
        skipped = 0
        for info in b.infolist():
            name = info.filename
            if not (name.startswith("assets/") or name.startswith("lib/")):
                continue
            if name in qa_names:
                skipped += 1
                continue
            data = b.read(name)
            ni = zipfile.ZipInfo(name, date_time=info.date_time)
            ni.compress_type = info.compress_type
            ni.external_attr = info.external_attr
            ni.internal_attr = info.internal_attr
            ni.create_system = info.create_system
            o.writestr(ni, data)
            qa_names.add(name)
            if name.startswith("assets/"):
                copied_assets += 1
            else:
                copied_libs += 1
        print("compose_entries=%d copied_assets=%d copied_libs=%d duplicate_skipped=%d" % (
            len([n for n in qa_names if not (n.startswith("assets/") and not n.startswith(("assets/product-ui/", "assets/legal-notices/"))) and not n.startswith("lib/")]),
            copied_assets, copied_libs, skipped))

size = out.stat().st_size
print("MERGED_APK=%s bytes=%d (%.1f MB)" % (out, size, size / (1024 * 1024)))
