"""Determine which coordinate space `input tap` uses on this rotated display."""
import re
import subprocess
import time
from pathlib import Path

ADB = Path.home() / "AppData/Local/Android/Sdk/platform-tools/adb.exe"
SERIAL = "R52Y9072A2R"
OUT = Path(__file__).resolve().parents[2] / "build-logs" / "ui-probe.xml"


def adb(*args):
    return subprocess.run([str(ADB), "-s", SERIAL, *args], capture_output=True,
                          text=True, encoding="utf-8", errors="replace")


def dump():
    adb("shell", "uiautomator", "dump", "/sdcard/ui-probe.xml")
    adb("pull", "/sdcard/ui-probe.xml", str(OUT))
    if not OUT.exists():
        return ""
    return OUT.read_text(encoding="utf-8", errors="replace")


def header(xml):
    for match in re.finditer(r'text="([^"]+)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        label = match.group(1).strip()
        y = int(match.group(3))
        # Top-of-screen title text identifies the visible screen.
        if y < 320 and len(label) > 2:
            return label
    return "?"


def click(label, xml):
    for match in re.finditer(r"<node[^>]*>", xml):
        tag = match.group(0)
        text = re.search(r'text="([^"]*)"', tag)
        bounds = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', tag)
        if not text or not bounds or text.group(1).strip() != label:
            continue
        if 'clickable="true"' not in tag:
            continue
        x1, y1, x2, y2 = (int(bounds.group(i)) for i in range(1, 5))
        return (x1 + x2) // 2, (y1 + y2) // 2, (x1, y1, x2, y2)
    return None


def main():
    adb("shell", "am", "force-stop", "com.example.winavf")
    time.sleep(1)
    adb("shell", "am", "start", "-n", "com.example.winavf/.MainActivity")
    time.sleep(4)
    xml = dump()
    print("initial screen:", header(xml))
    target = click("Настройки", xml)
    print("Настройки bounds:", target)
    if not target:
        return 1
    cx, cy, (x1, y1, x2, y2) = target

    print("--- attempt A: logical centre", cx, cy)
    adb("shell", "input", "tap", str(cx), str(cy))
    time.sleep(2)
    print("screen:", header(dump()))

    # Natural (unrotated) space candidate for rotation 90.
    nat_x, nat_y = cy, 1600 - cx if 1600 - cx >= 0 else cx
    print("--- attempt B: natural-ish", nat_x, nat_y)
    adb("shell", "input", "tap", str(nat_x), str(nat_y))
    time.sleep(2)
    print("screen:", header(dump()))

    print("--- attempt C: keyevent navigation")
    adb("shell", "input", "keyevent", "KEYCODE_TAB")
    time.sleep(1)
    print("screen:", header(dump()))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
