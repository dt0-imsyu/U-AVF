"""Open the existing compatibility UI; never alter guest storage or app settings."""
import argparse
import subprocess
import xml.etree.ElementTree as ET
from pathlib import Path
import re


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--label", help="Exact text or content-desc of one visible clickable node")
    args = parser.parse_args()
    adb = Path.home() / "AppData/Local/Android/Sdk/platform-tools/adb.exe"
    output = Path(__file__).resolve().parents[3] / "build-logs/device-compat-ui"
    output.mkdir(exist_ok=True)

    def call(*command):
        return subprocess.run([str(adb), "-s", args.serial, *command],
                              check=True, capture_output=True)

    remote = "/sdcard/uavf-compat-navigation.xml"
    local = output / "current.xml"
    call("shell", "uiautomator", "dump", remote)
    call("pull", remote, str(local))
    root = ET.parse(local).getroot()
    lines = []
    targets = []
    for node in root.iter("node"):
        label = node.get("text") or node.get("content-desc") or ""
        if not label:
            continue
        bounds = node.get("bounds", "")
        clickable = node.get("clickable") == "true"
        lines.append(f"{'CLICK' if clickable else 'TEXT '} {bounds} {label}")
        if clickable and label == args.label:
            targets.append(bounds)
    (output / "current.txt").write_text("\n".join(lines), encoding="utf-8")
    if args.label:
        if len(targets) != 1:
            raise SystemExit(f"Expected one clickable match; found {len(targets)}. See {output}")
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", targets[0]))
        call("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
        print("CLICK_SENT")
    print(output / "current.txt")


if __name__ == "__main__":
    main()
