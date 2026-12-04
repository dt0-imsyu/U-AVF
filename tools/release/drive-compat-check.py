"""Drive the compatibility check on the connected device without fragile taps.

The UI text is Cyrillic, so nodes are located by matching decoded UTF-8 text
rather than by hard-coded coordinates. Each step re-dumps the hierarchy.
"""
import re
import subprocess
import sys
import time
from pathlib import Path

ADB = Path.home() / "AppData/Local/Android/Sdk/platform-tools/adb.exe"
SERIAL = "R52Y9072A2R"
PACKAGE = "com.example.winavf"


def adb(*args, check=False):
    return subprocess.run([str(ADB), "-s", SERIAL, *args],
                          capture_output=True, text=True, encoding="utf-8",
                          errors="replace", check=check)


def dump():
    # `exec-out cat` returns an empty stream on this device, so the dump is
    # pulled to a temporary local file instead.
    adb("shell", "uiautomator", "dump", "/sdcard/ui-drive.xml")
    local = Path(__file__).resolve().parents[2] / "build-logs" / "ui-drive.xml"
    adb("pull", "/sdcard/ui-drive.xml", str(local))
    return local.read_text(encoding="utf-8", errors="replace") if local.exists() else ""


def nodes(xml):
    for match in re.finditer(r"<node[^>]*>", xml):
        tag = match.group(0)
        label = re.search(r'text="([^"]*)"', tag)
        bounds = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', tag)
        if not bounds:
            continue
        text = (label.group(1) if label else "").strip()
        x1, y1, x2, y2 = (int(bounds.group(i)) for i in range(1, 5))
        yield text, (x1 + x2) // 2, (y1 + y2) // 2, 'clickable="true"' in tag


def tap(text, exact=True, allow_partial=False):
    for _ in range(4):
        xml = dump()
        for label, x, y, clickable in nodes(xml):
            if not label:
                continue
            hit = (label == text) if exact else (text in label)
            if hit and (clickable or allow_partial):
                adb("shell", "input", "tap", str(x), str(y))
                time.sleep(1.5)
                return True
        time.sleep(1.0)
    return False


def main():
    adb("shell", "am", "force-stop", PACKAGE)
    time.sleep(1)
    adb("logcat", "-c")
    adb("shell", "am", "start", "-n", PACKAGE + "/.MainActivity")
    time.sleep(4)

    if not tap("Системы"):
        print("STEP=systems_tab FAILED")
        return 1
    print("STEP=systems_tab OK")

    # The check entry lives on the systems screen; its label mentions the check.
    for candidate in ("Проверка устройства", "Проверить устройство", "Проверка"):
        if tap(candidate):
            print("STEP=check_entry OK (" + candidate + ")")
            break
    else:
        print("STEP=check_entry FAILED")
        for label, x, y, clickable in nodes(dump()):
            if label and clickable:
                print("  candidate:", label, x, y)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
