#!/usr/bin/env python3
"""Extract build tools into a fresh external directory; never install packages."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import urllib.request


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    output = args.output.resolve()
    repo = Path(__file__).resolve().parents[2]
    if output.is_relative_to(repo) or output.exists():
        raise SystemExit("A fresh directory outside the checkout is required")
    packages = []
    for name in ("make", "nasm", "acpica-tools", "uuid-dev", "libuuid1"):
        # Use the existing distro package index; do not refresh or modify it.
        text = subprocess.check_output(["apt-cache", "show", name], text=True)
        entry = dict(line.split(": ", 1) for line in text.split("\n\n")[0].splitlines()
                     if ": " in line and not line.startswith(" "))
        if entry["Architecture"] != "amd64":
            raise SystemExit("This host-tool bootstrap requires Linux amd64")
        packages.append(entry)
    output.mkdir(parents=True, exist_ok=False)
    downloads = output / "downloads"
    downloads.mkdir()
    ledger = []
    for entry in packages:
        url = "https://archive.ubuntu.com/ubuntu/" + entry["Filename"]
        if not entry["Filename"].startswith("pool/"):
            raise SystemExit("Invalid package index path")
        package = downloads / Path(entry["Filename"]).name
        expected_size = int(entry["Size"])
        if not 0 < expected_size <= 8 * 1024 * 1024:
            raise SystemExit("Unexpected build-tool package size")
        with urllib.request.urlopen(url, timeout=60) as response:
            data = response.read(expected_size + 1)
        if len(data) != expected_size or hashlib.sha256(data).hexdigest() != entry["SHA256"]:
            raise SystemExit("Package size/hash mismatch: " + package.name)
        package.write_bytes(data)
        subprocess.run(["dpkg-deb", "--extract", str(package), str(output)], check=True)
        ledger.append({"package": entry["Package"], "version": entry["Version"],
                       "url": url, "sha256": entry["SHA256"], "bytes": expected_size})
    (output / "host-tools.json").write_text(json.dumps(ledger, indent=2) + "\n")
    print("EXTRACTED_ONLY_NO_SYSTEM_INSTALL=" + str(output))
    print("PREPEND_PATH=" + str(output / "usr/bin"))


if __name__ == "__main__":
    main()
