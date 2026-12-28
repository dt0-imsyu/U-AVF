"""Build an unsigned 720p VidPN candidate only after reproducing the 178.4 KMD.

Arguments are the QA 120 Hz viogpu_vidpn.cpp, the archived build148/kmd
directory (stage and compiler/linker response files), and a fresh output path.
The driver179.1 package intentionally continues to use the signed 178.4 KMD.
"""

import argparse
from hashlib import sha256
import json
from pathlib import Path
import subprocess


CONTROL = "5edeb905fb66a9a740b4adb0590462055bc2d3ea7dc8ab1f16386a28706a6d17"
ANCHOR = """        UpdateModes(uavf_qa_native::NativeHeight, uavf_qa_native::NativeWidth, count);
#endif
    return count;"""
MODE = """#if defined(UAVF_ACPI_BUS) && defined(UAVF_QA_NATIVE_PREF_1920X1200)
    // The virtual display can supply just the native raster without an EDID.
    // Keep 720p in the fixed mode list so resizing the custom slot cannot erase it.
    if (m_pAdapter->m_u32NumScanouts == 1 && static_cast<UINT>(count) < RTL_NUMBER_OF(gpu_disp_modes))
        UpdateModes(1280, 720, count);
#endif
"""


def add_720p(source):
    if source.count(ANCHOR) != 1 or MODE in source:
        raise ValueError("Expected the unmodified portrait-capable VidPN source")
    pos = source.index("    return count;", source.index(ANCHOR))
    return source[:pos] + MODE + source[pos:]


def build(source, archive, output):
    flags = json.loads(
        (archive / "compile-vidpn.argv.json").read_text(encoding="utf-8-sig")
    )
    link = json.loads(
        (archive / "candidate-link.argv.json").read_text(encoding="utf-8-sig")
    )
    if not flags[-2].endswith("viogpu_vidpn.cpp") or not flags[-1].startswith("/Fo"):
        raise ValueError("Unexpected compiler arguments")
    if sum(arg.startswith("/out:") for arg in link) != 1:
        raise ValueError("Expected one driver output")
    output.mkdir(parents=True, exist_ok=False)
    objects = {}
    # Recover the original rotation objects even if the host temp cache is gone.
    for obj in (
        "viogpu_command",
        "control-device",
        "viogpu_allocation",
        "viogpu_adapter",
    ):
        stem = "viogpu_device" if obj == "control-device" else obj
        cpp = archive / "stage/viogpu/viogpu3d" / (stem + ".cpp")
        target = output / (obj + ".obj")
        # Only the VidPN translation unit was originally built with /WX.
        common = [arg for arg in flags[:-2] if arg != "/WX"]
        subprocess.run([*common, str(cpp), "/Fo" + str(target)], cwd=output, check=True)
        objects[target.name] = str(target)

    def compile_driver(cpp, name):
        obj = output / (name + ".obj")
        subprocess.run(
            [*flags[:-2], str(cpp), "/Fo" + str(obj)], cwd=output, check=True
        )
        objects["viogpu_vidpn.obj"] = str(obj)
        driver = output / (name + ".sys")
        command = [
            "/out:" + str(driver)
            if arg.startswith("/out:")
            else objects.get(Path(arg).name, arg)
            for arg in link
        ]
        subprocess.run(command, cwd=output, check=True)
        digest = sha256(driver.read_bytes()).hexdigest()
        print(name, digest)
        return digest

    if compile_driver(source, "control") != CONTROL:
        raise RuntimeError("178.4 unsigned control mismatch")
    candidate = output / "viogpu_vidpn.cpp"
    candidate.write_text(
        add_720p(source.read_text(encoding="utf-8")), encoding="utf-8", newline="\n"
    )
    if compile_driver(candidate, "vidpn720") == CONTROL:
        raise RuntimeError("720p code was not compiled")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("source", "archive", "output"):
        parser.add_argument(key, type=Path)
    args = parser.parse_args()
    build(args.source.resolve(), args.archive.resolve(), args.output.resolve())
