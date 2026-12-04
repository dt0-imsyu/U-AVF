"""Start the compatibility check and wait for the guest console to grow.

The probe writes the guest UART stream to
/sdcard/Android/data/<pkg>/files/uavf-avf-compatibility-console.txt.
This script triggers the check through the UI, then polls that file until it
stops growing, so the caller can inspect real observed output.
"""
import re
import subprocess
import sys
import time
from pathlib import Path

ADB = Path.home() / "AppData/Local/Android/Sdk/platform-tools/adb.exe"
SERIAL = "R52Y9072A2R"
PKG = "com.example.winavf"
FILES = f"/sdcard/Android/data/{PKG}/files"
CONSOLE = f"{FILES}/uavf-avf-compatibility-console.txt"
REPORT = f"{FILES}/uavf-avf-compatibility.txt"
LOCAL = Path(__file__).resolve().parents[2] / "build-logs"


def adb(*args):
    return subprocess.run([str(ADB), "-s", SERIAL, *args], capture_output=True,
                          text=True, encoding="utf-8", errors="replace")


def dump_ui():
    adb("shell", "uiautomator", "dump", "/sdcard/ui-run.xml")
    local = LOCAL / "ui-run.xml"
    adb("pull", "/sdcard/ui-run.xml", str(local))
    return local.read_text(encoding="utf-8", errors="replace") if local.exists() else ""


def click(label):
    xml = dump_ui()
    for match in re.finditer(r"<node[^>]*>", xml):
        tag = match.group(0)
        text = re.search(r'text="([^"]*)"', tag)
        bounds = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', tag)
        if not text or not bounds:
            continue
        if text.group(1).strip() != label or 'clickable="true"' not in tag:
            continue
        x = (int(bounds.group(1)) + int(bounds.group(3))) // 2
        y = (int(bounds.group(2)) + int(bounds.group(4))) // 2
        adb("shell", "input", "tap", str(x), str(y))
        return True
    return False


def console_size():
    out = adb("shell", "wc", "-c", CONSOLE)
    match = re.search(r"\d+", out.stdout or "")
    return int(match.group(0)) if match else -1


def main():
    adb("shell", "am", "force-stop", PKG)
    time.sleep(1)
    adb("logcat", "-c")
    adb("shell", "am", "start", "-n", PKG + "/.MainActivity")
    time.sleep(4)

    if not click("Системы"):
        print("STEP=systems FAILED")
        return 1
    time.sleep(2)
    # The check entry point on the systems screen.
    for label in ("Начать проверку", "Проверить ещё раз", "Проверить устройство"):
        if click(label):
            print("STEP=start OK (" + label + ")")
            break
    else:
        print("STEP=start FAILED; clickable labels:")
        xml = dump_ui()
        for match in re.finditer(r"<node[^>]*>", xml):
            tag = match.group(0)
            text = re.search(r'text="([^"]*)"', tag)
            if text and text.group(1).strip() and 'clickable="true"' in tag:
                print("   ", text.group(1).strip())
        return 1

    # The probe boots a VM and can take minutes; watch the console file.
    last = -1
    stable = 0
    for _ in range(150):            # up to ~10 minutes
        time.sleep(4)
        size = console_size()
        if size == last and size > 0:
            stable += 1
            if stable >= 6:
                break
        else:
            stable = 0
        last = size
        if size > 0 and stable == 0:
            print(f"console growing: {size} bytes")

    out = adb("shell", "cat", CONSOLE)
    text = out.stdout or ""
    (LOCAL / "console-run.txt").write_text(text, encoding="utf-8", errors="replace")
    print(f"CONSOLE_BYTES={len(text)}")
    for marker in ("MEM_AUDIT", "PCI:", "PSCI_AUDIT", "AVF_GIC_FDT", "UEFI firmware"):
        print(f"  {marker:16s} {'PRESENT' if marker in text else 'absent'}")

    rep = adb("shell", "cat", REPORT)
    (LOCAL / "report-run.txt").write_text(rep.stdout or "", encoding="utf-8",
                                          errors="replace")
    print("REPORT_BYTES=" + str(len(rep.stdout or "")))
    return 0


if __name__ == "__main__":
    sys.exit(main())
