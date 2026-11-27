#!/usr/bin/env bash
# Run only in the disposable workspace produced by stage.py.
set -euo pipefail
workspace="$(realpath "${1:?isolated EDK2 workspace required}")"
test -f "$workspace/compat125-stage.json" || { echo "not a staged workspace" >&2; exit 2; }
missing=0
for tool in python3 make gcc g++ aarch64-linux-gnu-gcc; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "missing build prerequisite: $tool" >&2
    missing=1
  fi
done
test "$missing" = 0 || exit 127
area="$(realpath "$(dirname "$0")/../../firmware/compat125")"
python3 - "$workspace" "$area" <<'PY'
import hashlib, json, pathlib, shutil, sys
workspace, area = map(pathlib.Path, sys.argv[1:])
data = (area / "manifest.json").read_bytes()
ledger = json.loads((workspace / "compat125-stage.json").read_bytes())
if ledger["manifest_sha256"] != hashlib.sha256(data).hexdigest():
    raise SystemExit("staged manifest is stale; create a fresh workspace")
if (workspace / "Build").exists():
    raise SystemExit("Build exists; create a fresh workspace, do not reuse output")
host = workspace / "compat125-hosttools"
if host.exists():
    raise SystemExit("host-tools output exists; create a fresh workspace")
for name, entry in json.loads(data)["files"].items():
    if hashlib.sha256((workspace / name).read_bytes()).hexdigest() != entry["candidate_sha256"]:
        raise SystemExit(f"staged candidate mismatch: {name}")
# Windows checkouts can have CRLF shell scripts. Keep the staged source bytes
# intact: normalize only a separate build-output copy of the host tools.
shutil.copytree(workspace / "BaseTools", host)
changes = {}
for path in host.rglob("*"):
    if not path.is_file():
        continue
    data = path.read_bytes()
    if path.name == "BuildEnv" or path.suffix == ".sh" or data.startswith(b"#!"):
        normalized = data.replace(b"\r\n", b"\n")
        if normalized != data:
            path.write_bytes(normalized)
            changes[path.relative_to(host).as_posix()] = {
                "before_sha256": hashlib.sha256(data).hexdigest(),
                "after_sha256": hashlib.sha256(normalized).hexdigest()}
        if data.startswith(b"#!"):
            path.chmod(path.stat().st_mode | 0o100)
(workspace / "compat125-hosttools.json").write_text(json.dumps(changes, indent=2) + "\n")
# Conf from the external Windows workspace contains absolute .cmd paths.
# Recreate only the disposable copy from this baseline's own EDK2 templates.
# Keep a separate ledger: these are host build inputs, not firmware replacements.
configuration = {}
for name in ("tools_def.txt", "build_rule.txt", "target.txt"):
    target = workspace / "Conf" / name
    before = target.read_bytes() if target.exists() else b""
    after = (host / "Conf" / (pathlib.Path(name).stem + ".template")).read_bytes()
    target.write_bytes(after)
    configuration[name] = {"before_sha256": hashlib.sha256(before).hexdigest(),
                           "after_sha256": hashlib.sha256(after).hexdigest()}
(workspace / "compat125-conf.json").write_text(json.dumps(configuration, indent=2) + "\n")
PY
cd "$workspace"
export WORKSPACE="$workspace" EDK_TOOLS_PATH="$workspace/compat125-hosttools"
export GCC5_AARCH64_PREFIX=aarch64-linux-gnu-
# Reproducibility: embeds must not carry the workspace path or wall-clock time.
# The disposable Conf is generated from the baseline template, so the flags are
# appended to the GCC5 AARCH64 define in that generated copy only.
export SOURCE_DATE_EPOCH="${SOURCE_DATE_EPOCH:-1704067200}"
python3 - "$workspace" "$EDK_TOOLS_PATH" <<'PY'
import pathlib, sys
workspace, tools = sys.argv[1:]
path = pathlib.Path(workspace) / "Conf/tools_def.txt"
text = path.read_text()
needle = "DEFINE GCC5_AARCH64_CC_FLAGS         = DEF(GCC49_AARCH64_CC_FLAGS)"
assert needle in text, "tools_def template changed"
extra = f" -ffile-prefix-map={workspace}=. -ffile-prefix-map={tools}=."
path.write_text(text.replace(needle, needle + extra))
PY
unset PACKAGES_PATH
# Delete no user data. This file exists only in the copied workspace and embeds
# the old baseline's absolute tool paths; overwrite the COPY with an empty file.
printf '# isolated compat125 environment\n' > Conf/BuildEnv.sh
set +u  # EDK2's setup scripts intentionally inspect unset optional variables.
source <(tr -d '\r' < edksetup.sh) BaseTools
set -u
# The baseline can contain compiled BaseTools; clean only this disposable copy.
make -C "$EDK_TOOLS_PATH" clean
# Pin the host-tools language dialect. GCC 15 defaults to C23, whose
# const-preserving strstr conflicts with this baseline's pre-C23 EfiRom code.
# This is not a firmware compiler override or warning suppression.
host_args=()
if test -n "${COMPAT125_HOST_TOOLS_ROOT:-}"; then
  host_root="$(realpath "$COMPAT125_HOST_TOOLS_ROOT")"
  test -f "$host_root/host-tools.json" && test -f "$host_root/usr/include/uuid/uuid.h" \
    || { echo "invalid extracted host-tools root" >&2; exit 2; }
  [[ "$host_root" != *[[:space:]]* ]] || { echo "host-tools path must not contain whitespace" >&2; exit 2; }
  # Scope host headers/libraries to BaseTools; never leak them into cross compilation.
  host_args+=("EXTRA_OPTFLAGS=-I$host_root/usr/include"
              "EXTRA_LDFLAGS=-L$host_root/usr/lib/x86_64-linux-gnu")
fi
make -C "$EDK_TOOLS_PATH" -j4 CC="gcc -std=gnu11" CXX="g++ -std=gnu++14" "${host_args[@]}"
# The release artifact is ONE universal AARCH64 image built from the stock
# kvmtool FDF. That FDF includes VirtioGpuDxe, but the driver binds only when a
# virtio-gpu device is present, so a host without a GPU boots normally and a
# host with one gets accelerated output. No device- or OS-specific variants.
# A GPU-less Linux-first image is built only for A/B comparison in testing.
build -a AARCH64 -t GCC5 -b RELEASE -n 4 \
  -p ArmVirtPkg/ArmVirtKvmTool.dsc \
  -D EDK2_OUT_DIR=Build/Compat125Windows
build -a AARCH64 -t GCC5 -b RELEASE -n 4 \
  -p ArmVirtPkg/ArmVirtKvmTool.dsc \
  -f ArmVirtPkg/ArmVirtKvmToolLinuxFirstGpu.fdf \
  -D EDK2_OUT_DIR=Build/Compat125LinuxFirst
# Diagnostic build: RELEASE strips DEBUG() output, so a boot that stops inside
# PrePi is silent. The DEBUG image prints the same MEM_AUDIT/PCI markers the
# released 1.2 firmware prints and is never packaged.
if test -n "${COMPAT125_DEBUG_BUILD:-}"; then
  build -a AARCH64 -t GCC5 -b DEBUG -n 4 \
    -p ArmVirtPkg/ArmVirtKvmTool.dsc \
    -D EDK2_OUT_DIR=Build/Compat125Debug
fi
sha256sum Build/Compat125{Windows,LinuxFirst}/RELEASE_GCC5/FV/KVMTOOL_EFI.fd
if test -n "${COMPAT125_DEBUG_BUILD:-}"; then
  sha256sum Build/Compat125Debug/DEBUG_GCC5/FV/KVMTOOL_EFI.fd
fi
