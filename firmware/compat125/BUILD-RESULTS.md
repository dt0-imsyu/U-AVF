# U-AVF 1.2.5 firmware: universal platform image

## Evidence correction (2026-11-26)

The claims below describe candidate code, not a qualified release.
The `1.2.5-fwE` device run created a 512 MiB, one-CPU VM but did not
observe the diagnostic kernel. Its 76-byte UART capture contains only the
wrapper entry message and early U-Boot characters. This does **not** locate
the failure inside EDK2 or prove that EDK2 received control.

The earlier successful 1.2 run requested different resources (4 GiB RAM).
A released-firmware control using the new runner is required before assigning
the failure to the firmware patches. The control APK is built separately;
it does not replace or modify installed guest disks.

This control has now run on Samsung SM-X736B:
`1.2.5-control` (version code 21), APK SHA-256
`F64CFBC3CA86E314154FEDA12860B5666CF81D2E02F6317064D63C30C51074B6`.
With the released FD and the new runner at 512 MiB / one CPU, VM creation
passed but the diagnostic kernel was not observed. The UART capture was again
76 bytes. Evidence: `build-logs/control21-report.txt` and
`build-logs/control21-console.txt` outside the checkout.
Thus the same failure occurs without the candidate FD.
The following 4 GiB control isolates the RAM difference.

The 4 GiB control has now completed its first boot on the same device:
`1.2.5-control4g` (version code 22), APK SHA-256
`AABABA626AD7256B50E18CA19BB2508D24CB16446599DA714980BB38A5DAA9D5`.
`control4g22-console.txt` contains the U-Boot handoff, `MEM_AUDIT`,
UEFI banner, `PCI:ROOT_BRIDGE_CREATED`, Linux stage markers and orderly poweroff.
`control4g22-report.txt` records `KERNEL_BOOTED=true`, `MEMORY_VERIFIED=true`,
`STORAGE_VERIFIED=true` and `VSOCK_VERIFIED=true`.
The overall run is **NEEDS_WORK**, not PASS: the host console reader did not
exit before the requested restart. No desktop or Windows boot was tested.

The candidate comparison also booted on the same device at 4 GiB / one CPU:
`1.2.5-fwF4g` (version code 23), APK SHA-256
`895BE7599FF5D02C24A4D836788D6B3413672F77F14A249C4D5CCD57053A4CD1`,
FD SHA-256
`AF8D4ED5059F909794B43BC95544F3AB66AE24266BF07C545B2C505CEAFBEE11`.
Evidence: `build-logs/fwF4g23-console.txt` (32,561 bytes) and
`build-logs/fwF4g23-report.txt`. The console contains U-Boot handoff, PrePi
memory discovery, the UEFI banner, PCI enumeration and Linux stage markers.
The report records successful kernel boot, memory, disposable disk witness
and vsock. Overall status remains **NEEDS_WORK** due to the same console-reader
restart failure as the released-FD control. This is evidence for the tested
Samsung configuration only, not Windows, iQOO or desktop qualification.

The working source subsequently adds a bound check for short FDT node names;
that small change passed ASan/UBSan tests but is not in the above tested FD.

With the host console-reader cancellation fix, version code 24
(`1.2.5-platform-stopfix`, APK SHA-256
`D778FAE4563F7BBC584AD9AEC7DEC90430B4090F8FC68C7F7EED0904FDAF51E2`)
completed the same candidate's full disposable-VM cycle:
`AVF_STATUS=COMPATIBLE`, kernel/memory/storage/vsock verified,
`SHUTDOWN=PASS` and `RESTART=PASS` with the persisted witness.
Evidence: `build-logs/stopfix24-report.txt` and `stopfix24-console.txt`
(33,161 bytes). This does not qualify any desktop or Windows workload.

`MEM_AUDIT` and other strings in an FD prove that logging code is packaged,
not that a device executed it. Similarly, valid FV checksums and complete
module inventories do not prove module initialization.

## Software X11 Live path (in progress)

The software X11 profile is a temporary Live session; installed media is still
rejected. On the Samsung tablet the corrected launch path reached
`DISPLAY_ATTACH_REQUESTED` without `LAUNCH_FAILED`, and the frame receiver
reported `FRAME_TRANSPORT_TO_ANDROID_PASS` with `firstFrame=DECODED_FOR_PRESENTATION`.

Three defects were found and fixed along the way, each of which had previously
aborted or degraded the session:

| Symptom | Cause | Fix |
| --- | --- | --- |
| `Guest software profile unavailable: UCTL ... timed out` | The launch path blocked 20 s in `configureGuestGraphics` and created a second `GuestControl`; the guest only reaches UCTL after U-Boot, EDK2 and Linux | Profile applied by the persistent `UbuntuGuestServices` worker after guest readiness |
| `Ubuntu produced no frame on the fallback display` | 35 s first-frame budget assumed a GPU guest; the CPU-only boot needs about 193 s | `SOFTWARE_RAW_READY_MS = 300_000` |
| `Software profile: OSError` | The guest helper wrote a GDM drop-in under `/run/systemd/system` and called `systemctl` while `ProtectSystem=full` | Publish only runtime state under `/run/uavf`, falling back to `/dev/shm/uavf` |
| `X11_ROOT_BLACK` then `CAPTURE_CHILD_TIMEOUT` | The isolated capture child inherited no X11 session, and Mutter draws into the XComposite overlay, not the root | Pass the discovered `DISPLAY`/`XAUTHORITY` environment and read the overlay drawable for CPU capture |

The first delivered frame on this tablet was still the boot/X-root surface, not
a GNOME desktop. Desktop rendering, input, application launch and stable
redraw remain **NOT_TESTED**.


The memory-parser changes remain experimental: accepting reservations without
reserving them in the UEFI memory map is not a demonstrated correctness fix.
Do not qualify this candidate for user disks until reservation ownership and
the actual boot failure have been verified.

One AARCH64 image is the release artifact for every supported Android device.
The two earlier variants existed only to compare GPU driver ordering and are no
longer release inputs.

## What the universal image is

The image is built from the unmodified `ArmVirtPkg/ArmVirtKvmTool.fdf`, which
already lists `OvmfPkg/VirtioGpuDxe/VirtioGpu.inf`. Keeping that driver does not
make a GPU mandatory:

- `VirtioGpuDriverBindingSupported` opens `gVirtioDeviceProtocolGuid` on the
  candidate handle and returns `EFI_UNSUPPORTED` when no virtio device is
  present.
- With a virtio-gpu device it additionally requires
  `VirtIo->SubSystemDeviceId == VIRTIO_SUBSYSTEM_GPU_DEVICE`.
- A host without virtio-gpu therefore boots with the serial and graphics console
  drivers only; no BDS step depends on `VirtioGpuDxe` producing a GOP.

No image in this directory keys behaviour to a device vendor or to a guest OS.

## Build

```
tools/firmware-compat125/stage.py --base-revision <commit> --destination <dir>
tools/firmware-compat125/build.sh <dir>
tools/firmware-compat125/verify-fd.py --workspace <dir>
```

`build.sh` also produces `Build/Compat125LinuxFirst`, an image with
`VirtioGpuDxe` removed. It exists only so a GPU-less boot can be compared
against the universal image under test. It is not shipped and
`verify-fd.py` treats it as optional.

## Firmware changes and their real scope

| Area | Change | Evidence level |
| --- | --- | --- |
| PCI config access | Address is derived from the DT host kind (CAM 64 KiB vs ECAM 1 MiB per function) instead of assuming ECAM stride | covered by integration fixtures |
| PCI invalid access | Every 8/16/32-bit and bitfield accessor validates before touching MMIO and returns all-ones otherwise | covered by integration fixtures |
| PCI ranges | `ranges` are decoded, validated and normalized into disjoint root-bridge apertures; overlaps, unaligned translation and missing 32-bit MMIO are rejected | covered by integration fixtures; real crosvm DT not captured |
| PCI root bridge | Full aperture incl. limit and translation is copied, `Bus.Translation` set explicitly | covered by integration fixtures |
| Memory discovery | `FdtParser.c` walks root `memory` nodes, skips disabled ones and picks the largest page-aligned bank | covered by integration fixtures |
| Memory discovery, regressions | Earlier revisions rejected any `/reserved-memory` node, any populated reservation map and any second bank, and `ModuleEntryPoint.S` branched to `_NeverReturn`; real crosvm input therefore hung before console output | fixed; `ModuleEntryPoint.S` is now identical to baseline |
| Serial | `PlatformBootManagerLib.inf` declares `SerialPortLib`; the platform still prints its UART stage markers | build + module declaration test |
| Diagnostics in RELEASE | `ArmVirt.dsc.inc` no longer defines `MDEPKG_NDEBUG`, so `DEBUG_ERROR` markers survive in the release image | string present in the built FD |

`PciExpressLib.c` also needed `<Uefi.h>` instead of `<Base.h>`; without it
`EFI_STATUS` and `gBS` are undeclared when the file is compiled on its own.

## What is not established

- No real AVF device tree has been captured. All FDT fixtures are synthesized.
  A DT that does not match the expected `pci-host-*-generic` shape with
  `#address-cells = 3`, `#size-cells = 2` is rejected by design; that is a
  refusal, not support.
- `PCI:MMIO32_EMPTY` (issue #5) is not demonstrated fixed on hardware. The code
  correctly reports the absence of a 32-bit window rather than inventing one.
- Windows ARM64 boot and Mavk behaviour are not tested with this image.
- Two clean builds are not byte-identical: the build timestamp and the staging
  path are embedded in the FD. `-ffile-prefix-map` removes the path from debug
  information; the timestamp difference remains and is tracked as a known
  limitation, not a release blocker.

## Artifacts of record

| Item | Value |
| --- | --- |
| Universal FD | 2 097 152 B, `A23FF3D24127B61AAC003D43F7692EA23480BD0BA5A9C1494919AE9A7B0C6DBB`, 67 FFS files |
| Comparison FD | 2 097 152 B, `FA50DB1C5B97D8E65D77B06102332616ba0097365fa6b4b560b19ce8ea9b1762`, 66 FFS files |
| Released 1.2 FD (reference) | 2 097 152 B, `2FC8B2D2781AC215CF7A14DE8219E51B4554CAF8AF163703FCC4DF18BA3F37A7` |

Both candidate images keep the released FD's flash layout: the `ARMd` Linux
image header at 0x38, the FV header at 0x8000, and the same FFS file order.
