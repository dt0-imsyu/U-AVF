# U-AVF 1.2.5 firmware candidate

Experimental EDK2 replacements, not a shipped or hardware-validated firmware.
The baseline APK remains unchanged:
`a2d177f49a91b8ba767445ebfc2de8d905c848dc657593b8c0894fe0cabe6c63`.
The external EDK2 tree's relationship to that APK is **not established**.
`manifest.json` pins individual replacement baselines, not the complete shipped
source, toolchain or APK provenance.

## Ownership and data flow

| Files | Role |
| --- | --- |
| `include/Compat125.h` | Freestanding C ranges, address and allocation policy |
| `include/Compat125Fdt.h` | Validated FDT client protocol adapter |
| `source/` | Complete EDK2 replacements, including identical policy headers |
| `patches/`, `manifest.json` | Exact baseline diffs and SHA-256 ledger |
| `tests/policy.c` | Portable fixtures compiling the production header |
| `tests/integration.c` | Native fixtures compiling the staged modules and platform FdtLib |
| `../../tools/firmware-compat125/` | Preparation, isolated staging, testing and candidate builds |

DT `ranges` are decoded as 3 child-address, 2 parent-address and 2 size cells.
Both CAM and ECAM hosts require a root-level 2/2 CPU `reg`, one explicit
`bus-range`, and a single unambiguous enabled host. Config addresses are relative
to the first bus in that range; CAM uses 64 KiB per bus, ECAM uses 1 MiB.
Invalid accesses return all ones (or a zero buffer count) without MMIO.

The producer, access library and root bridge independently use the same policy.
The producer disables enumeration before validation and publishes PCDs only on
success. Root bridge apertures keep PCI addresses and device-minus-host
translations; I/O PCD translation has the opposite sign.

`03000000` describes 64-bit-capable DT memory space, **not** an instruction to
move every address above 4 GiB. Low addresses remain in the low aperture.
Prefetchable and non-prefetchable windows remain disjoint. If no dedicated
prefetchable window exists, `EFI_PCI_HOST_BRIDGE_COMBINE_MEM_PMEM` lets PciBus
share one non-prefetchable allocator; no alias aperture is published.
The small offline BAR allocator follows this class selection and prefers high
space for 64-bit BARs. It is not EDK2's complete PCI resource allocator.

Ranges of the same class may merge only when both CPU and PCI intervals are
contiguous with the same translation. A hole, overlap, zero size, arithmetic
overflow, unsupported flags, or a translation that cannot preserve BAR
alignment rejects the host. Distinct representable classes may coexist.
Nested PCI host translation and multiple hosts are deliberately unsupported.

PrePi accepts one enabled, root-level, page-aligned contiguous memory tuple.
Multiple banks/tuples, nested banks, reservation-map entries and nonempty
`/reserved-memory` containers fail closed, rather than advertising holes as RAM.
An unsupported DT discovered through the Linux entry path stops before default
RAM can be used. This does **not** implement general reserved-memory support.

## Offline validation

From the repository root, on Linux/WSL with Python 3 and a native C compiler:

```sh
python3 tools/firmware-compat125/test.py --sanitize
python3 tools/firmware-compat125/test.py --edk2 /path/to/read-only/edk2 --sanitize
python3 tools/firmware-compat125/test-host-tools.py
python3 tools/firmware-compat125/test-build-preflight.py
```

`CC` selects the compiler. The runner checks the candidate manifest and mirrored
headers, then builds and runs C executables in a new temporary directory.
Integration fixtures use the external tree's real EDK2 protocol headers and
`EmbeddedPkg/Library/FdtLib` sources. Only its native endian/libc adapter,
firmware services, PCD storage, basic memory/string functions and MMIO are
substituted. The platform's `fdt_strtoul.c` is replaced by host libc `strtoul`.
Baseline libfdt signedness warnings are suppressed only for those library
objects, not the candidate modules.

Fixtures cover reduced Samsung/iQOO low-`03000000` shapes, CAM/ECAM strides and
nonzero buses, BAR class/alignment/exhaustion, positive translations, crossing
4 GiB, multiple ranges, malformed lengths/strings/cells, zeros, overflow,
overlap, configuration/MMIO collision, disabled enumeration, and memory banks
and reserved holes. The named device shapes are **synthetic regression inputs**,
not captured complete device DTs or a hardware compatibility claim.

## Isolated candidate build

```sh
python3 tools/firmware-compat125/prepare.py --baseline /path/to/read-only/edk2
python3 tools/firmware-compat125/stage.py \
  --baseline /path/to/read-only/edk2 --destination /new/isolated/edk2
bash tools/firmware-compat125/build.sh /new/isolated/edk2
```

`prepare.py` verifies recorded baselines before regenerating replacements/diffs.
Three replacements are maintained directly in `source/`: the memory parser,
host bridge and PCD producer. Do not replace those with external originals.
`stage.py` refuses existing/overlapping destinations and source symlinks, copies
without hardlinks or `Build`/`.git`, and records the complete copied-file
baseline plus the exact replacement whitelist. Candidate bytes and manifest
are frozen at preflight so concurrent edits cannot silently change the overlay.

For a slow external filesystem, `stage.py --cache /previous/unbuilt/staging-copy`
may supply the copy bytes for a **new** destination. It checks the original
baseline's replacement hashes, every cached non-overlay file and the complete
file set against the previous snapshot. Cached overlay files are replaced with
the current pinned candidate bytes. A cache containing `Build` is refused.

`build.sh` checks staged hashes against the current manifest and refuses an
existing `Build` or `compat125-hosttools` directory. It clears the **copied**
stale `Conf/BuildEnv.sh` and creates a separate `compat125-hosttools` output copy
of BaseTools. Only that tools copy has CRLF shell/shebang scripts normalized;
before/after hashes are recorded in `compat125-hosttools.json`. The original
staged BaseTools and `edksetup.sh` bytes remain unchanged. The setup script is
sourced through a CRLF filter, with its optional unset variables permitted.
The disposable `Conf/tools_def.txt`, `Conf/build_rule.txt` and `Conf/target.txt`
are regenerated from this baseline's own BaseTools templates; the copied
Windows configuration contains absolute `.cmd` paths unusable on Linux.
`compat125-conf.json` records their before/after hashes. External originals
are never changed.
The tools output is cleaned/rebuilt before use. AARCH64 RELEASE/GCC5
Windows-default and Linux-first FDF policies use distinct fresh directories.
It requires `aarch64-linux-gnu-*` and normal EDK2 host prerequisites.
Never use it on the external original tree.

If host build tools are absent, `host-tools.py` can download the versions in the
existing Ubuntu package index, verify their recorded SHA-256 and size, and
extract them into a new external directory without installing packages:

```sh
python3 tools/firmware-compat125/host-tools.py --output /new/external/host-tools
COMPAT125_HOST_TOOLS_ROOT=/new/external/host-tools \
  PATH=/new/external/host-tools/usr/bin:$PATH \
  bash tools/firmware-compat125/build.sh /new/isolated/edk2
```

This Linux-amd64 helper does not run `apt update`, `apt install`, maintainer
scripts or privileged commands. `host-tools.json` records downloaded versions
and hashes. It extracts make, NASM, ACPICA and UUID headers/libraries; it does not
replace the compiler or other system dependencies. The UUID include/library
paths and pinned C11/C++14 dialect apply only to host BaseTools, not the ARM64
firmware compiler.

Passing these tests or compiling an FD does not prove target firmware boot,
real PCI enumeration/resource assignment, GPU/virtio DMA, guest Windows/Linux
boot, reservation handling on unsupported maps, or compatibility with a
particular Samsung/iQOO firmware. No APK integration or device/disk operations
are part of this candidate workflow.

## Observed validation (2026-11-26)

- WSL, GCC 15.2.0, AddressSanitizer and UndefinedBehaviorSanitizer:
  **94 policy + 498 integration checks passed**. Manifest and mirrored-header
checks passed. Python AST parsing and `bash -n` passed.
- Host-tool extraction: 4 no-network fixtures passed. Actual `build.sh` preflight:
  5 disposable-tree fixtures passed, including template selection, copied Windows
  configuration replacement, source preservation and stale/reused workspace rejection.
- Baseline APK SHA-256 was independently rechecked and matches the hash above.
- Fresh staging completed at
  `/var/tmp/uavf-compat125-20261126-resume-final`, using the verified unbuilt
  `/var/tmp/uavf-compat125-20261126-resume` cache. Its exact delta is the
  11-file manifest whitelist. Neither is the original external source.
- The build first exposed CRLF setup scripts, then reached the isolated
  host-tools build after the line-ending workaround. It stopped at
  `make: command not found`; `/usr/bin/make` is absent in this WSL environment.
  **No FD was built, and neither Windows nor Linux-first firmware compilation
  is proven.** No packages were installed. The build script now reports missing
  prerequisites before creating its host-tools output.
- The failed attempt has `compat125-hosttools` output, so do not reuse it for a
  subsequent build. Create another new staging destination from the untouched
   unbuilt cache after installing prerequisites through the normal user-managed
   environment setup.

The subsequent parent integration extracted verified tools without system
installation and reran all 592 C checks successfully. A first build found the
GCC 15/C23 `strstr` const-qualification incompatibility in baseline EfiRom;
host C11 resolves that without changing firmware source. The next attempt found
missing UUID development headers/library, now included in the external tool
bundle. Host BaseTools then compiled and passed its 303 tests. The first ARM64
attempt exposed absolute Windows `Trim.cmd` paths in copied `Conf`; regenerating
only the disposable configuration from baseline templates removes that host
dependency. Full FD compilation remains a separate pending gate.
