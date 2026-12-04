"""Compile the diagnostic Linux init with the WSL aarch64 cross compiler.

The Windows Python runs this script; the compiler itself must run inside WSL
because pyfatfs and the GNU AArch64 toolchain are installed on different sides.
"""
import argparse
import importlib.util
import json
from pathlib import Path
import subprocess
import sys

SPEC = importlib.util.spec_from_file_location("compat125_builder", Path(__file__).with_name("build.py"))
builder = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(builder)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True, help="Fresh directory outside the repository")
    parser.add_argument("--compiler", default="aarch64-linux-gnu-gcc")
    parser.add_argument("--readelf", default="aarch64-linux-gnu-readelf")
    parser.add_argument("--wsl-distro", help="Use existing WSL Linux tools, e.g. Ubuntu; never installs tools")
    args = parser.parse_args()
    repo = Path(__file__).resolve().parents[2]
    output = args.output.resolve()
    if output == repo or repo in output.parents:
        parser.error("Output must be outside the repository")
    output.mkdir(parents=True, exist_ok=False)
    source = repo / "tools/linux-gnome/guest/uavf-avf-compat-init.c"
    binary = output / "init"
    prefix = ["wsl.exe", "-d", args.wsl_distro, "--exec"] if args.wsl_distro else []

    def translated(path):
        if not prefix:
            return str(path)
        return subprocess.check_output(prefix + ["wslpath", "-a", "-u", path.as_posix()], text=True).strip()

    command = prefix + [args.compiler, "-static", "-Os", "-Wall", "-Wextra", "-Werror",
                        "-Wl,--build-id=none", "-o", translated(binary), translated(source)]
    source_hash = builder.digest(source.read_bytes())
    result = subprocess.run(command, capture_output=True, text=True)
    (output / "compiler.log").write_text(result.stdout + result.stderr, encoding="utf-8")
    if result.returncode != 0:
        sys.stderr.write(result.stdout + result.stderr)
        raise SystemExit("Guest init compilation failed; see compiler.log")
    elf = builder.validate_init(binary.read_bytes())
    if builder.digest(source.read_bytes()) != source_hash:
        raise ValueError("Guest source changed during compilation")
    version = subprocess.check_output(prefix + [args.compiler, "--version"], text=True)
    headers = subprocess.check_output(prefix + [args.readelf, "-h", "-l", translated(binary)], text=True)
    (output / "readelf.txt").write_text(headers, encoding="utf-8")
    provenance = {
        "schema": 1, "command": command, "compiler_version": version,
        "source": str(source.relative_to(repo)), "source_sha256": source_hash,
        "binary_sha256": builder.digest(binary.read_bytes()), "elf": elf,
        "vm_launched": False, "hardware_validation": "NOT_TESTED",
    }
    (output / "build-provenance.json").write_text(json.dumps(provenance, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(provenance, indent=2))


if __name__ == "__main__":
    main()
