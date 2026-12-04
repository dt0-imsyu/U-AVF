# U-AVF 1.2.5 integration status

This document records the original offline candidate and subsequent device
results. Candidate APKs are local test builds.

## Release package

- Asset: `U-AVF-1.2.5-release.apk`, version name `1.2.5`, version code `108`.
- SHA-256: `20533365C7907E7BF8D54249F034A02146CC8656F582CB0B38EC8953771A3C9D`.
- Android application ID: `com.example.winavf`. The APK verifies with the
  same release certificate as 1.2.
- The owner reported successful app testing on build 107. Build 108 keeps
  its DEX and guest payloads and includes the updated privacy notice.
  The local Java suite passed 25 tests with five skipped for missing fixtures.

## Candidate 107

Signed APK SHA-256 `776BEB84B49B26FBB1AD527244B6439F533D69D8805706B0E251CD9FAFA3D124`.
Installed over code 104 on SM-X736B without resetting application data.
The app opened Settings, accepted theme selections, and opened the
six-language dropdown. Eight host checks verified classification of
common disk-space errors and nearby non-storage failures. A real upload
was not attempted for these local storage conditions.

The device reported 35,384,528 KiB free before the update and
57,283,848 KiB after launch. The ISO staging cleanup did not emit a
deletion record, so the difference is not attributed to that change.
APK inspection found `LICENSE`, `LICENSE-APACHE-2.0.txt`,
`LICENSE-UAVF.txt`, `LICENSE_SCOPE.md`, `PRIVACY.md`, and
`THIRD_PARTY_NOTICES.txt` under `assets/legal/`. Build 107 predates the
privacy notice change that documents local handling of disk-space errors.
On a fresh Ubuntu workspace, code 107 published a new 38,462,816,256-byte
disk, passed its GPT audit, and booted the official ISO. The device showed
the Ubuntu installer language screen, and guest logs reported llvmpipe and
successful protected-media and root-geometry checks. Completion of the
interactive installer, installed login/input, restart and Windows cold boot
remain open.

## Windows startup regression

Code 103 recorded the last pre-kernel module at `0x80835000` with
an image size of `0x2ce000`. The stop was inside that address range at
RVA `0x7a0c`. Code 104 reproduced the stop and identified the module as
`winresume.efi`. Setup now disables Fast Startup in the verified offline
control sets for new installations. An existing hibernation image requires
a separate recovery. Cold boot after shutdown remains a device test gate.

Signed code 105 packages the provisioning change (APK SHA-256
`05B1A0B1D43E9F4EFDC9574871BA845C00A4D693BE51A755D99E7953795F7397`).
The packaged `BASE.CMD` matches the source after CRLF normalization.
No other packaged asset or native library changed from code 104.
Shared EDK2, native symbol and UDF verification passed. Code 105 has
not been installed on the tablet.

The existing Ubuntu workspace on code 104 reached the visible GDM greeter
after a new launch on SM-X736B. This verifies installed boot and display
output through the login screen. Input and desktop login were not exercised
in this run. The Windows installer uses a fixed workspace disk path, so a
second installation cannot be staged alongside the existing disk through
the release wizard.

The independently signed and installed `releaseqa` package uses its own
disk path under a separate Android app ID. The Tab S11 passed all 26
initial compatibility checks in this package with sharing declined. The
picker opened the existing 26H2 en-US ARM64 ISO and setup preparation
reported the packaged A38 firmware. The production app remains on code 104.
The isolated Windows VM verified the A38 ESP and reported eight online CPUs.
WinPE displayed the automatic installer applying the 26H2 image at 3%.
Post-install provisioning and cold boot were pending at that observation.

Setup subsequently verified the installed boot path and restarted the VM.
On the following reboot, the first H.264 frames arrived about 97 seconds
after launch. The display reconnected again about 165 seconds after launch
and showed the Windows first-boot script, followed by the native OOBE
`Just a moment…` screen. Desktop and shutdown-to-cold-boot checks remain open.

Code 102 reports the original stop on SM-X736B as KD state `0x3030`,
exception `0x80000003`, CPU 0, PC `0x8083ca0c`. No accepted winload module
notification or kernel initialization preceded the stop. The PC is outside
the page offset of the EFI callback. Code 102 classifies the stop correctly
and aborts the boot. Its owning module and cause remain unverified.

The existing Windows workspace retains ESP firmware `28291414…F3EE8CD`.
Two starts on code 98 failed before display attachment. Code 100 identified
the failing check as the physical allocation supplied to the EFI runtime
callback. The firmware allocator and Android verifier agree on an aligned
eight-page reservation between 2 GiB and 4 GiB. The failure report does not
include the register values, so it cannot distinguish an invalid reservation
from an unrelated boot stop. The next diagnostic build records the physical
address, instruction address, virtual address and whether the kernel was
armed. The Windows disk and firmware remain untouched.

## Candidate 99

Signed APK SHA-256: `a9e28dc7cd5a7085970afe753df6e8149cf48ced53f5e87f50366d4cffa00f92`.
Assembly verified the shared A38 firmware and packaged the refreshed Ubuntu
installer. The new guest display code shares the selected X11 session between
capture and input. The installer also stages the helper required by its Live
clipboard service. This candidate requires device validation. Updating the
Android APK alone does not replace the display code inside an installed guest.

## Candidate 98 Ubuntu Setup

The signed build was installed in place on SM-X736B. Candidate 97 had both
requested the installer before GNOME was ready and allowed the Ubuntu
graphical session to start it. On the same unfinished workspace, candidate 98
delegated startup to the guest graphical session and sent no fullscreen
shortcuts. Ubuntu Setup reached the visible language screen with llvmpipe.
The guest remained at the interactive setup stage. Installation completion
and the first boot were subsequently observed on the tablet. The installed
guest reached the GDM account screen and continued sending H.264 frames, but
clicking the account did not open the password field. The guest logged
`INPUT_ERROR=INPUT_DISPLAY_UNAVAILABLE`. The guest source now passes the same
selected X11 session to capture and input. The fix must be deployed into the
installed guest runtime and verified with a real login and restart.

## Candidate 96 release gates

| Gate | Evidence and remaining work |
| --- | --- |
| Signed package and update | APK SHA-256 `be8132cf7c7bd0169ccce209fdeedc59c01e797e809d84d8ca234c4ecf653b6b`. The in-place update on SM-X736B retained both workspace entries. |
| Shared EDK2 | Assembly verified A38 across all four bundled media. The Linux host integration test covers the iPA2575 low MMIO aperture. The current firmware and AVF configuration still need a real API 36 run on another device. |
| Ubuntu | Direct APK inspection confirmed the llvmpipe and softpipe scripts in both software boot media. On SM-X736B, code 96 booted the official 24.04.5 Live ISO to GNOME and logged `UAVF_SOFTWARE_RENDERER=llvmpipe`. Android showed the GNOME calendar after pointer input, with no installer window. Verify shutdown, keyboard and touch separately, then complete a clean installation, login, input, display recovery and restart on the final APK. |
| Windows | Code 85 reached the desktop on SM-X736B after recovery of the existing workspace. That workspace has an older ESP. Verify Setup, the installed desktop, restart and display recovery on a separate test disk created with the final bundled A38 firmware. |
| Diagnostics and Firebase | SM-X736B completed all seven sections on code 94 and its opt-in report was confirmed in production under the direct manufacturer/model path. Full success and failure payloads passed the rules emulator. The code 96 update still needs an end-to-end hardware regression. |
| Offline suites | Twelve suites passed for the candidate. The separate software overlay comparison lacked a candidate directory. Direct APK inspection supplemented the software builder's host tests and did not run a guest. |
| Release materials | The six legal and privacy files are present in the signed APK. Diagnostic source archives are prepared. The remaining Windows component provenance and redistribution checks are tracked in [THIRD_PARTY_COMPLIANCE.md](THIRD_PARTY_COMPLIANCE.md). Publication requires approval. |

The next package retains an explicit Ubuntu display choice after guest readiness
and across restarts. The host regression covers reopening the preferences with
the fallback selected. The change is pending packaging and device verification.
The Live launch report now labels the requested profile separately from its
boot media. During the code 96 test, the request used a legacy VirGL profile
name while the actual boot media was `SOFTWARE_X11`. The guest serial log
recorded the renderer. The test ran on Android build `X736BXXSACZK3` (API 37)
with a temporary disk.

## iPA2575 Android 16 review

- The [P5 commit](https://github.com/villager1314/U-AVF-iPA2575-port/commit/0109c67)
  rewrites a low FDT PCI range tagged MMIO64. The shared EDK2 already normalizes
  this shape. The native regression feeds the original tag, `0x2c000000` base,
  and 32 MiB size into the real FDT producer and PCI root bridge modules. CAM
  and ECAM fixtures both expose `0x2c000000` through `0x2dffffff` as MMIO32.
- `setOsName` was optional. The Windows adapter now keeps the platform defaults
  when `inputDevices` is absent from public reflection. A present field with
  the wrong type still fails. The compatibility export includes Windows AVF
  interface discovery and the probe's captured UART output is retained.
- The packaged WinPE scripts use an expandable `%SystemRoot%` broker path
  and consume `INSTALL.OK` before partition creation. Android clears any old
  approval before writing the next one. A separate FAT32 fixture verified
  that the native routine rejects a duplicate, clears it, then reapproves.
  The [fork report](https://github.com/villager1314/U-AVF-iPA2575-port/commit/68b7cc9)
  paired its ImagePath fix with NTFS repair. The two effects on 4055 have yet
  to be isolated in a device test.
- Production reports for 1.2/14 record failed VM creation on SM-X730 and
  SM-X930, with subsequent checks untested. The Pixel 10 Pro report passed
  those checks. These are older reports and give no 1.2.5 device verdict.

## Candidate 92 on Galaxy Tab S11

- Signed APK: `D:/uavf125-platform-code92/U-AVF-1.2.5-platform.92-release.apk`.
  SHA-256 `c0d3c8ab466611391a5b56f7cc2b0931e6b1f12f5d09271527ef2e98b9f225f8`.
  APK assembly verified the shared A38 firmware and retained the candidate 91
  diagnostic payload. The device update preserved the two workspace entries.
- Ubuntu workspace Resources and Display opened on the tablet. The release
  checklist still requires same-build desktop, installation and restart tests.
- Firestore rules were deployed and read back from `u-avf-7481c`. The local
  emulator accepted the direct manufacturer/model path and append-only errors
  linked to an owned run. No test reports went to production.

## Candidate 91 on Galaxy Tab S11

- Signed APK: `D:/uavf125-platform-code91/U-AVF-1.2.5-platform.91-release.apk`.
  SHA-256 `15db143931d86864c0cfacd108603b56d56b7433cd44fb88c6135f4b301f9215`.
  The shared A38 EDK2 check passed. Both saved workspaces were still listed
  after the in-place update.
- All seven visible sections passed in one disposable VM run with report
  sharing off. U-Boot showed its autoboot prompt and EDK2 handoff. llvmpipe
  and softpipe rendered and verified reference pixels separately. Android
  MediaCodec (`c2.mtk.avc.decoder`) verified pixels in two H.264 frames sent
  by the guest through vsock. The machine shut down cleanly after the restart
  check. Evidence is in `compatibility-hardware.txt`, `compatibility-console.txt`
  and `diagnostics-cards.png` next to the APK.
- The H.264 result covers encoding, transport and Android decoding. Live and
  installed desktop capture, production display recovery and boot on other
  devices require their own evidence. The Firestore emulator accepted the
  two new results with the existing ownership and consent checks.

## Candidate 90 on Galaxy Tab S11

- Signed APK: `D:/uavf125-platform-code90/U-AVF-1.2.5-platform.90-release.apk`.
  SHA-256 `112e1bf148e74a672378845ac439968c8d5f357ddea67e62d8e11fd509cec6d4`.
  Assembly verified the same A38 EDK2 across all four bundled media. The
  APK was installed in place and both existing workspaces remained listed.
- The disposable probe passed on SM-X736B with one vCPU and 4 GiB requested
  RAM. UEFI, FDT, PCI/MMIO, virtio block, GPT/ESP, EFI loader, memory, disk
  readback, bidirectional vsock, orderly shutdown and restart all passed.
  llvmpipe drew and verified both reference triangles, Android AudioTrack
  consumed the transferred test PCM, and the guest verified pointer and
  keyboard events. The test used no workspace disk or Ubuntu ISO.
- The U-Boot banner check was unobserved, and the test does not yet cover
  VirGL, H.264 or an Android-visible Linux desktop frame. PCM playback and
  packet receipt are separate from the Ubuntu PipeWire and X11 event paths.
- In the preceding Windows regression attempt on code 89, the existing
  workspace used its older ESP (282914…8CD) and did not present a first frame
  before the test was stopped through U-AVF after about four minutes. Its
  disk was preserved. That run does not qualify installed Windows boot with
  the bundled A38 firmware.

## Candidate 89 on Galaxy Tab S11

- Candidate 88 was rejected before VM creation because the manifest put
  the immediate source APK fingerprint in the release lineage field. Build
  and verification now distinguish those fields.
- Candidate 89 created and booted the disposable probe with the shared
  A38 EDK2 and no Ubuntu ISO. On SM-X736B, ARM64 llvmpipe reported LLVM
  20.1.2 and correctly rendered both reference triangles. The Android
  report recorded `LLVMPIPE_PIXEL_READBACK`.
- The same run exposed regressions in the probe. FDT EOF was tested at the
  wrong offset, GPT fields were read as big-endian, and the guest's fixed
  command order closed the socket after graphics before media and shutdown.
  The corrected native code passed the Linux host regression against the
  actual probe GPT and graphics → media → shutdown exchange. The Android
  verdict now also requires evidence from platform checks and the VM
  lifecycle before marking AVF compatible. The signed device retest is
  candidate 90.

## Candidate 87 integration

- Signed local artifact: `D:/uavf125-platform-code87/U-AVF-1.2.5-platform.87-release.apk`.
  SHA-256 `ba58cd87e9a01f7214d2f66f7d359f4d1e535140e98512403cdae064b4107689`.
  Signature, alignment, native entry points and the four-media shared EDK2
  gate passed. Live changed only the startup-mode argument and desktop runner
  inside its initrd. Its kernel, EFI loader and GPT were preserved.
- Compatibility diagnostics show seven expandable sections. The disposable
  VM reports observations as they arrive. Graphics, audio and input still
  need dedicated guest tests. The diagnostics leave those results unverified.
  The signed build 87 was installed in place on SM-X736B. Expanded section
  progress was observed during a fresh opt-out run. The exported report
  confirmed one vCPU with 4 GiB requested RAM, UEFI, FDT, PCI, guest memory,
  disk readback, vsock, shutdown and second boot.
- Temporary Ubuntu Live reached GNOME without opening the installation
  window. The existing Ubuntu and Windows workspaces were preserved.
- Slow-start actions wait four minutes for regular Windows, eight for
  Windows after installation, and six for Ubuntu. Selecting Wait snoozes the
  actions for a full minute. The explicit stop control remains available.
- Compatibility runs and manually submitted runtime incidents share the
  Firestore manufacturer/model/short installation ID hierarchy. The local
  Auth/Firestore emulator accepted owner writes and denied wrong-owner,
  no-consent and raw-log writes. Production rules have not been deployed.
- Before updating from code 86, the existing Windows workspace reached the
  1920×1200 lock screen. Enter exposed the password prompt and the guest shut
  down from its power menu. The latest disposable compatibility report also
  confirmed UEFI, FDT, PCI, one CPU, RAM, disk, vsock, shutdown and second boot.

### Changes after the candidate

- The expanded indicator is a stroked, centered chevron. The diagnostics list
  uses more compact cards and shows the previous test date only for saved
  results.
- The disposable Linux init accepts the real UIN1 pointer and key event
  records and returns their verification. It sends a known waveform using the
  Ubuntu audio bridge's PCM header. Android checks the samples and waits for
  AudioTrack playback to advance. The ARM64 init and Android app compile.
  A local socket test accepted the correct events, rejected a modified key
  event and verified all PCM samples. Device packaging and verification are
  pending. This tests transport and Android playback independently from X11
  event injection and the PipeWire monitor.
- A bounded guest renderer proof now draws two colours in EGL/OpenGL and
  verifies the pixels by readback. The guest control operation applies the same
  conservative LLVM CPU settings as the software desktop and requires both
  llvmpipe and matching pixels. The renderer script passed on x86-64 WSL.
  Packaging into the first-run probe and ARM64 device verification remain
  open, as do the VirGL, H.264 and guest desktop input/audio bridge checks.

## Candidate 86 on Galaxy Tab S11

- The signed APK contains one EDK2 binary (SHA-256
  `a38a19af954ee660095ab886c6a0698881bb213c1b25f6a768101f3c0e8ca13b`)
  in the Windows boot runtime, Ubuntu software Live and installer media,
  and compatibility probe. Previously prepared workspaces retain their ESP.
- Ubuntu 24.04.5 Live reached GNOME. Touch closed the installer window and
  keyboard input opened a terminal. The GNOME Shell process had
  `GALLIUM_DRIVER=llvmpipe` and mapped `libLLVM.so.20.1`. The live guest
  shut down through its normal poweroff path.
- The Live installer window was still opened automatically. The ISO starts
  `ubuntu-desktop-installer.service` from its graphical user session. A Live
  runtime-only unit condition is staged in source for the next candidate.
  The software installer uses the same desktop runner without that condition.
- The existing Ubuntu workspace retained its earlier ESP and reached GDM.
  H.264 accepted connections but its capture worker reported
  `CAPTURE_SESSION_UNAVAILABLE`. Android retried 26 times before switching
  to raw RFB, which displayed the login screen after about five minutes.
  Source now reserves the longer startup window for reaching the port and
  bounds retries after the guest accepts an H.264 connection. The H.264
  login path and the retry change still need integrated device verification.
- Grouped compatibility reports and opt-in runtime incidents passed the
  Auth and Firestore emulator tests. Production rules and reporting are
  still pending. Results on SM-X736B apply to Android AVF API 37. API 36
  and other manufacturers still need physical validation.

## Integrated candidate 64

- The code 63 device checkpoint reached an installed Ubuntu GNOME desktop
  after applying the conservative LLVM CPU profile. The user confirmed the
  desktop was usable. Version 64 packs the verified policy into the installer.
- Compatibility diagnostics, Ubuntu, and Windows share the AVF configuration
  adapter. A successful diagnostic can persist the RAM and CPU topology
  observed by the probe. Ubuntu uses that topology at the same RAM when
  `MATCH_HOST` is absent. Vendor builder failures still need device repros.
- The updated Ubuntu installer and Windows Setup bundle use EDK2 SHA-256
  `af8d4ed5059f909794b43bc95544f3ab66ae24266bf07c545b2c505ceafbee11`.
  Use the corresponding `-CompatibilityUbuntuInstaller` and
  `-WindowsIsoBootRuntime` parameters together. Existing installed Windows
  disks retain the firmware already staged in their ESP.
- Mavk is disabled in the release runtime and its selectors are hidden.
  A clean Ubuntu install and repeat boot, Windows Setup and repeat boot,
  device-specific AVF fallbacks, and end-to-end reporting remain verification
  gates for the integrated candidate.
- The signed rc.64 APK was installed over code 63 on SM-X736B. The existing
  Ubuntu workspace remained listed. The compatibility guest passed UEFI,
  4 GiB/one-CPU boot, memory and storage readback, vsock, orderly shutdown
  and a second boot with a retained disk witness. Graphics and Windows are
  outside the scope of that result.
- The Firestore and Auth emulator suite passed on `demo-uavf`. It covered
  consent, owner boundaries, duplicates, malformed fields, and legacy
  migration with source records retained. A production write remains
  unverified.
- With the rc.64 Windows bundle, the Android wizard accepted the 26H2 ISO
  and prepared a separate test disk using the common firmware. AVF started
  the read-only WinPE preview as CID 2115. No kernel handshake or frame
  arrived before the six-minute deadline. AVF reported the VM stopped after
  the timeout. Installation did not start. The staged firmware hash alone
  does not establish which boot stage the Windows guest reached.
- The same prepared disk also timed out in guided mode with write access
  (CID 2116). Code 65 exported the retained UART evidence without another
  guest launch. Its 19,402-byte serial log contained the wrapper handoff,
  EDK2 banner, and firmware boot-menu prompt. No kernel handshake or first
  frame was observed. The failure interval is after firmware BDS entry and
  before observed Windows kernel communication. The recorded firmware
  baseline source already contains the DBG2/console UART alignment change.

## Device results through build 48

- Galaxy Tab S11 with Android AVF API 37 booted the minimal Linux diagnostic
  with fw-F and passed the memory, storage, vsock, stop and restart checks.
- Ubuntu Live with fw-F reached Xvnc and delivered frames to Android. Builds 38
  and 39 displayed the GNOME session error on the tablet. Build 39 reached the
  GNOME launch marker using the PAM user bus, so changing the bus alone did not
  resolve the failure.
- Build 40 reached the same launch marker. systemd rejected the diagnostic
  service output setting, leaving the GNOME error unavailable in UART.
- Build 41 captured the user journal in UART. `org.gnome.Shell@x11.service`
  exited with `status=4/ILL` at guest time 58.3 seconds and systemd started
  another Shell process. A later UART capture shows five such exits. The local
  Apport details identify GNOME Shell `46.0-0ubuntu6~24.04.14` on arm64 and
  show a `[PAC]` annotation with a `fork_` frame whose name is clipped in the
  UI. The annotation does not establish the faulting opcode, library, or
  cause. The preceding logind and GL helper warnings do not establish it either.
- Build 42 reproduced the Shell failure. The bounded Apport collector ran to
  completion and reported `GNOME_CRASH_STACK=UNAVAILABLE` at guest time 209.2
  seconds. The artifact does not distinguish a missing report from a report
  that lacks a generated stack. A repeat of the same collector is insufficient
  to localize the fault.
- Build 43 used Mesa softpipe and showed the GNOME app grid on the Galaxy Tab
  S11. The user reported fewer than 5 FPS. There is no instrumented FPS
  measurement for that interaction. Treat it as evidence of desktop startup.
- Build 44 used LLVMpipe with a guest-feature-only LLVM CPU description and a
  separate shader cache. The tablet showed the GNOME desktop and opened Files
  from the dock. Keyboard navigation opened Documents. An injected slash did
  not reach Files in an earlier test. No SIGILL appeared in this capture.
  The same Live VM still displayed Files at guest time 152 seconds and opened
  the Ubuntu Desktop installer to the language-selection page. No install
  operation was started. Controlled performance, longer stability, and the
  installed Ubuntu profile remain open.
- Build 46 created a dedicated Ubuntu test disk with the same fw-F used in
  Live. crosvm aborted in VirGL initialization before UEFI ran.
- Build 47 omitted AVF GpuConfig, reached UEFI and booted the installer kernel.
  The GDM/Xorg sharing route accepted an RFB connection but produced no frame.
- Build 48 updated the installer partition through the verified ESP transaction
  with a backup. It reused the same firmware and booted Ubuntu Setup on
  Xvnc/LLVMpipe. The installer reported protected-media and GPT verification.
  Language and keyboard pages accepted input. The latest observed screen is
  account creation. Installation completion and authenticated installed boot
  still require hardware evidence.
- A separate installer candidate bundles the released Mavk add-on alongside
  LLVMpipe and softpipe. The archive's 23 file digests, unchanged GPT and
  boot files, and source-exact Xvnc payload passed offline checks. The
  candidate has not been packaged into an APK or run on a device.
- Ubuntu installation in software mode, Windows on fw-F, and API 36 hardware
  validation remain open. The original offline results below refer to build 15.

## Original candidate verdict

**Ready for hardware testing.** Not ready for release: device boot, real
desktop frames, Windows/Mavk regressions and a firmware provenance decision
against the shipped 1.2 payload are still open.

## Implemented and verified offline

| Area | Implementation | Offline evidence |
| --- | --- | --- |
| AVF API | Reflection discovery, typed failures, optional `setOsName` only when absent, preflight before Windows preparation | `AvfCapabilitiesTest` |
| VM lifecycle | Owner retained on error/unknown, late stop accepted once, stale callback filtering, service polling, storage-mutation exclusion | `VmLifecycleTest`, `VmStopConfirmationTest`, `RuntimeTransitionTest` |
| Diagnostic probe | Disposable 128 MiB image, nonce/witness, bounded 512 MiB then 1 GiB single-CPU attempts, ordered stage chain, optional separate direct-kernel path, honest cleanup | `AvfCompatibilityProbe125Test`, `tools/compat125-runtime/test_builder.py` (13) |
| Guest markers | Explicit stage/failure markers; prerequisite ordering enforced; failures map to typed codes | policy fixtures + probe tests |
| Graphics policy | Explicit backend/renderer/transport separation; software-X11 Live-only; installed mode rejected before disk work | `UbuntuGpuPolicyTest`, `tools/compat125-graphics/test-software-live.py` (7) |
| Capture | Isolated child, bounded restarts with distinct reasons, no unbounded buffering | `tools/linux-gnome/test-capture-recovery.py` (7) |
| Persistent media | No ordinary-startup ESP upgrade; explicit repair with verified backup, durable intent, readback, recovery | `VerifiedRegionUpdateTest` |
| Reports | Schema 3, per-stage evidence, tested timestamp, effective profile, model-level grouping | `CompatibilityReportSchemaTest`, `DiagnosticEvidenceTest` |
| Firebase | Create-only, owner-scoped, append-only, bounded fields, collision-safe, legacy preserved, dry-run/apply/resume migration | 6 migration + 4 schema + loopback emulator suite |
| Firmware | Reproducible baseline (commit + patch + untracked + submodules), 12-file overlay, SerialPortLib fix, `<Uefi.h>` fix | 94 policy + 498 integration + 4 host-tool + 5 preflight; both FDs built |
| Packaging | Baseline-pinned additive overlay, signer/alignment/payload verification, test-fixture exclusion | `test-verify-compat125-candidate.py` (7), candidate record |

## Artifacts

| Artifact | Value |
| --- | --- |
| Test APK | `build-logs/uavf125-candidate-20261126-10/U-AVF-1.2.5-compat125-release.apk` |
| APK SHA-256 | `427672C2E1E2D864548BB3232F239185760DB30120CE3A9795643772D375F0CB` |
| Package | `com.example.winavf`, version code 15 |
| Signer | `e98e3adfb577d0134b25234c6c72497d40f8221174cfc0eba49f5ca95e1e8240` (matches 1.2) |
| Payload diff | 47 preserved, 6 additive, 0 removed |
| Windows-default FD | 2097152 B, `968938217F0178028324094EE5D16F7F72C8F9983035B693DD9A540D7310A7F8` |
| Linux-first FD | 2097152 B, `A3D19CF6F88E575458C62CF40C12661F4A016A476CB5842012186EABD395CCC3` |

The FDs are separate firmware candidates. They are **not** packaged into the APK:
the diagnostic and software-Live assets retain the released firmware until a
provenance decision and separate authorization.

## Bugs found and fixed during integration

1. `PlatformBootManagerLib.inf` omitted `SerialPortLib` while the U-AVF
   `PlatformBm.c` calls `SerialPortWrite()`; BdsDxe failed to link.
2. `PciExpressLib.c` included `<Base.h>`, which lacks `EFI_STATUS`/`gBS`;
   changed to `<Uefi.h>`. The shared test translation unit had hidden it, so a
   standalone compile test was added.
3. Host BaseTools: GCC 15 defaults to C23, rejecting baseline EfiRom; UUID
   headers were absent; copied Windows `Conf` contained absolute `.cmd` paths.
   Fixed with a pinned dialect, an external tool bundle and a disposable `Conf`.
4. Test harness: WSL path conversion, `node.exe` naming, and `pyfatfs` being
   available only to Windows Python. A missing dependency is now `NOT_TESTED`.
5. Probe stage ordering: `CPU`/`LINUX_USERSPACE` previously could be recorded
   before kernel identity; now prerequisite-gated.
6. Previewed firmware export broke on submodules and on `Path`-vs-string sort
   ordering; both fixed and digest-verified.

## Tests

| Suite | Result |
| --- | --- |
| `run-java-tests.py` | 25 PASS, 5 SKIP, 0 FAIL (166 files) |
| `tools/compat125-runtime/test_builder.py` | 13 PASS |
| `tools/compat125-graphics/test-software-live.py` | 7 PASS |
| `tools/linux-gnome/test-capture-recovery.py` | 7 PASS |
| `tools/firmware-compat125/test.py --sanitize` | 94 + 498 PASS |
| `tools/firmware-compat125/test-host-tools.py` | 4 PASS |
| `tools/firmware-compat125/test-build-preflight.py` | 5 PASS |
| `tools/release/test-compatibility-assets.py` | 7 PASS |
| `tools/release/test-platform-integrity.py` | 6 PASS |
| `tools/release/test-verify-compat125-candidate.py` | 7 PASS |
| `backend/firebase/test-migration.py` | 6 PASS |
| `node --test backend/firebase/test-schema.mjs` | 4 PASS |
| Loopback Firebase emulator suite | PASS (rules, ownership, append-only, collision, legacy, migration) |

Skipped Java tests need external fixtures: WinPE ESP, installed-ESP recovery,
native LZ4, disk growth, Windows KD capture.

## Not tested

- Samsung Galaxy Tab S11 and iQOO Pad5 Pro boot: **NOT_TESTED** (no device access).
- Real visible software desktop frames and frame rate: **NOT_TESTED**.
- Minimum sufficient RAM on hardware: **NOT_TESTED**; only 512 MiB/1 GiB are requested.
- Windows guest boot and Mavk regression: **NOT_TESTED**.
- Firmware equivalence to the FD shipped in 1.2: **NOT ESTABLISHED**.
- Production Firebase deployment and migration: **NOT PERFORMED**.

## Open blockers

1. The external EDK2 tree is dirty; the recorded baseline is reproducible but
   cannot yet be claimed to reproduce the shipped 1.2 firmware.
2. Byte-for-byte firmware reproducibility depends on pinned date/path flags;
   the determinism check is the acceptance gate.
3. Software desktop needs real frames on a device before any success claim.
