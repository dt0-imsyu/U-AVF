# U-AVF 1.2.5 EDK2 baseline

A reproducible input set for the 1.2.5 firmware candidate. It is **not** proof
that this source reproduces the firmware shipped inside the released APK.

## Contents

| Path | Role |
| --- | --- |
| `baseline.json` | Base commit, patch name, untracked root and exclusions |
| `uavf-1.2-tracked.patch` | Exact diff of the 30 modified tracked files |
| `uavf-1.2-untracked/` | 12 source files added on top of the base commit |
| `hashes.json` | SHA-256 and size of every file above |

Excluded on purpose: `artifacts/*.fd` (prior local build output) and
`tab-input-gpu.png` (screenshot). Neither is a firmware input.

## Provenance

Captured 2026-11-26 from the working tree at
`C:\Users\denis\MainProjects\win11ontab\firmware-work\edk2`, which was dirty:

- base commit `fbe0805b2091393406952e84724188f8c1941837`;
- 30 modified tracked files (+1582/-361), including U-AVF PCI/FDT policy,
  PrePi memory parsing, VirtioGpu changes and BDS serial diagnostics;
- untracked diagnostic EFI applications under `ArmPkg/Application/` plus
  `ArmVirtPkg/ArmVirtKvmToolLinuxFirstGpu.fdf`.

A verified snapshot of that tree (patch plus every untracked file) is kept outside
the repository in `safe-checkpoints/edk2-dirty-tree-20261126`. Staging this
baseline reproduced the dirty working tree byte-for-byte for
`PlatformBootManagerLib.{c,inf}` (SHA-256 `5cbd90db…` and `e6b9cf68…`).

## Reproduce a workspace

```sh
python3 tools/firmware-compat125/stage.py \
  --base-revision fbe0805b2091393406952e84724188f8c1941837 \
  --destination /new/isolated/edk2
bash tools/firmware-compat125/build.sh /new/isolated/edk2
```

`stage.py` exports the commit from the git object store (never the working
copy), verifies every recorded input hash, applies the patch, copies the recorded
untracked sources, then applies the `firmware/compat125` overlay. Destination must
be new. `UAVF_EDK2_REPOSITORY` selects the repository if it is not
`../firmware-work/edk2` relative to the checkout.

## Limits

- The relationship between this source set and the FD shipped in release 1.2 is
  **not** established, so the candidate must not be described as reproducing it.
- Compiling an FD does not prove U-Boot handoff, real PCI resource assignment,
  GPU DMA, or boot on any specific Samsung/iQOO firmware.
- Reservation-map and multi-bank memory remain unsupported by design and fail
  closed rather than advertising holes as RAM.
