"""Extract the matching Windows classes for the local QA disk.

Run from android-app with the original QA154 stage4-update.jar and output path.
Pass that output as -PqaWindowsRuntime=<absolute path> to assembleQa.
"""
import argparse
import hashlib
from pathlib import Path
from zipfile import ZipFile

EXPECTED = "3b3eb81daf49d3f57ee0dd6798de948f9591fa4d27e909e8c0d561b0de3295a8"
OVERRIDES = {
    "WindowsSetupRuntime", "WindowsAvfOwner", "WindowsSetupDisk",
    "WindowsKdKernelResolver", "WindowsKdSmpBootstrap", "WindowsKdSession",
    "WindowsKdBootProfile", "ProductKdBridge",
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    if hashlib.sha256(args.source.read_bytes()).hexdigest() != EXPECTED:
        parser.error("Expected the QA154 ram5-qa stage4-update.jar")
    if not Path("src/com/example/winavf/MainActivity.java").is_file():
        parser.error("Run from android-app")
    if args.source.resolve() == args.output.resolve():
        parser.error("Choose a separate output JAR")
    with ZipFile(args.source) as source, ZipFile(args.output, "w") as output:
        for name in source.namelist():
            if not name.endswith(".class"):
                continue
            base = Path(name[:-6].split("$")[0])
            if base.name in {"R", "BundledPlatformAssets"}:
                continue
            if base.name in OVERRIDES or not (Path("src") / base.with_suffix(".java")).exists():
                output.writestr(name, source.read(name))


if __name__ == "__main__":
    main()
