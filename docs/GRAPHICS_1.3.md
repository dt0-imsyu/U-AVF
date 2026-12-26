# U-AVF 1.3 graphics plan

The first target is an opt-in Ubuntu Live session on the same EDK2 and compatible AVF launch path as the 1.2.x releases. The stock ISO stays unchanged. Keep llvmpipe, softpipe and the encoded display available for recovery. Use December as a target for the Linux candidate. Windows desktop acceleration has its own acceptance test.

## Existing paths

| Path | Evidence and limits |
| --- | --- |
| Mavk on Linux | The retained gfxstream encoder, Android decoder and AHB presenter have run GNOME X11 and KDE X11 on Mali-G925. Four GNOME single-window drags measured 58.72–60.45 visible updates/s. KDE measured roughly 29–30/s in a short drag. Overview traces still show stalls from synchronous RPCs, resource creation and readback. These tests used earlier builds. |
| Mavk on Windows | The ARM64 ICD has completed bounded compute and graphics/readback tests over vsock. Win32 WSI, DXVK application compatibility and DWM acceleration need separate validation. |
| VirGL and stock gfxstream | Retain existing supported AVF routes. The earlier Venus and host-memory probes are recorded in the [Venus audit](VULKAN_VENUS_SIGILL_AUDIT_2026-10-03.md). Reopen them when a new stock AVF interface changes the available transport or memory model. |
| MaliBridge | Upstream builds a guest client, its own wire protocol and server, and a separate compatibility layer. Compare guest-side Vulkan call behavior with Mavk using one bounded workload. A handshake or API adapter is needed before calls can cross between the protocols. Pin the upstream revision and review its license and notice before taking code. [Upstream project](https://github.com/ASEbrahim/MaliBridge) |

## Component boundaries

- The guest exposes a Vulkan ICD. Linux uses Mesa Zink for OpenGL and OS-specific WSI for presentation. Windows uses its own loader adapter. A MaliBridge guest experiment attaches at the Vulkan dispatch boundary and forwards only functions covered by the Mavk contract. Put platform-specific work outside the shared resource and submission paths. [Mesa Zink](https://docs.mesa3d.org/drivers/zink.html)
- Reuse the existing Mavk AVF stream and Android decoder. Negotiate protocol and features before exposing a device. Each client owns its handle namespace, memory and in-flight work. Track ordered operations and completion before reclaiming resources. Batch independent work after traces show the round trips that stall the producer.
- Android owns the Mali Vulkan devices, presentable images and AHB pool. Present through SurfaceControl. Return status, sync results and explicit readbacks to the guest. AHB reuse waits for GPU completion and compositor release. Client or Surface loss must leave other clients alive.
- Keep Windows app rendering and desktop output independently selectable. Test a native ARM64 Vulkan app first, then the selected DXVK build with a D3D workload and image verification. Keep IddCx or the existing framebuffer/H.264 path for desktop output while investigating WDDM render and present support. IddCx receives desktop images to process. GPU-backed DWM requires evidence from its own adapter and composition path. [Microsoft IddCx overview](https://learn.microsoft.com/en-us/windows-hardware/drivers/display/indirect-display-driver-model-overview) · [DXVK](https://github.com/doitsujin/dxvk)

## Device milestones

1. **Ubuntu Live.** Build an isolated APK with the retained guest/host Mavk pair and the shared EDK2. Boot the official ISO. Check vendor and device identity, known draw/readback, a changing presented frame, vsock byte counts, input and clean shutdown. Run a software fallback launch with the same ISO. Verify presentation through background/resume.
2. **Linux desktop.** Run an ordinary OpenGL app beside GNOME through two concurrent clients. Check windows, input, session teardown and GPU fallback. Record visible frame intervals, first-frame latency and traffic in the same 1920×1200 drag and Overview workloads. Repeat on KDE X11. Compare the MaliBridge guest adapter against the retained encoder before changing the default.
3. **Linux beyond X11.** Verify an independent display/GBM and buffer-sharing contract before enabling Wayland. Check a native Wayland client and compositor separately. Keep ICD, WSI and session packaging independent. The terminal path requires only console/input, and a new ARM64 ISO needs its own boot and guest integration check.
4. **Windows applications and desktop.** Verify Vulkan → Mali draw/readback on ARM64, then a DXVK workload with real presentation. Exercise IddCx and the independent framebuffer path without changing the app rendering selection. Evaluate a render-only WDDM adapter and DWM composition on a disposable Windows VM when the application gate passes.

## First integration check

The Mavk Live prefix in 1.2.5 carried older EDK2 firmware. The 1.3 assembler
now stages the WinPE firmware into an explicitly supplied Mavk prefix,
updates its manifest hash, and verifies it alongside the other packaged
media. The retained fixture changed only the firmware extent. The input
prefix, existing fallback payloads and VM disks were preserved.

A fresh Tab S11 run of the existing diskless Mavk harness reported the
Mali-G925, AHB allocation and a 1920×1200 pool. The guest reached GNOME
Shell and its XCB swapchain. The bridge exited with code 25 before a
successful completion record. The main U-AVF Live test remains open.

## Live boot on Tab S11

The first integrated Mavk launch requested an explicit VirGL GPU from AVF.
On SM-X736B, the system crosvm aborted in its GPU worker with
`invalid rutabaga build parameters` before the guest booted. Explicit
Mavk mode now requests the default AVF display without setting
`GpuConfig`. The Mali renderer remains in the U-AVF process and uses
the existing Mavk channel and Android AHB presenter.

The signed `1.3-mavk-live.qa2` test booted the stock Ubuntu 24.04.5
ISO into GNOME X11. The native report identifies Mali-G925 and shows 946
decoder commands in 759 batches. Only the 1×1 startup pool was created.
The host confirmed zero displayed frames before the app's 180-second
deadline. The separate software Live run on the same ISO showed the GNOME
desktop and powered down through the session controls.

The next A/B reuses both Live32 components from the verified
`49F75870…` APK. The guest prefix and Android decoder both differ from
qa2. The assembler updates only the firmware extent of the reference
prefix and verifies the resulting ESP against the approved common EDK2.
The development worktree includes the AVF compatibility changes from
the published 1.2.6 hotfix.

## MaliBridge integration boundary

Use [MaliBridge v0.5.7](https://github.com/ASEbrahim/MaliBridge/tree/3648c829468d49ff83490aa967ace7d19fc68a8f)
as the reference for the first adapter comparison. Both that release and
the inspected main revision `1109416b6600` use a Unix-domain socket and
transfer host-visible allocations with
`SCM_RIGHTS`. Those file descriptors belong to the same kernel on both
ends. An AVF guest cannot import the Android descriptors through vsock.
Keep the Vulkan dispatch boundary as the integration point. A guest
adapter needs explicit memory and sync semantics over Mavk, while Android
continues to own AHB presentation. The inspected upstream sources are
GPL-3.0-or-later. No upstream code was incorporated in this iteration.

## MaliBridge hybrid direction

Use the MaliBridge ICD and Android Vulkan server as the rendering backend.
Reuse the app-owned AVF command channel from Mavk. Forward the upstream
VKB2 wire format through that channel and keep Android AHB allocation and
ownership in the renderer process. DXVK targets the Vulkan ICD. Windows
DWM acceleration remains a separate WDDM integration.

The v0.5.7 Android ARM64 server and JNI library built from the pinned
upstream revision. Its native self-test passed on SM-X736B and identified
Mali-G925. It selected dma-heap-backed mapped memory. That allocation
works on Android; its file descriptor cannot be passed to the guest.

`tools/graphics/malibridge-avf-relay.c` forwards a connected command
descriptor to the server's private AF_UNIX socket. In the guest it listens
on the existing Mavk port (4057) and pairs up to four independent ICD
streams with app-owned vsock streams. It rejects ancillary descriptors
explicitly. Linux tests cover exact bytes in both directions,
half-close and descriptor rejection. It also compiles for Android ARM64.
The remaining transport work is an AVF session adapter, guest-local mappings with
explicit publish/readback, host-owned completion, and host-side present
against Android-held buffers. Test one checked draw before enabling WSI
or any DXVK workload.

The qa3 comparison with the matched Live32 pair still reached only the
1×1 bootstrap pool under the current AVF display mode. The app timed out
without a completed desktop frame and the disposable session was stopped.

## MaliBridge on the Tab S11 AVF channel

A diskless ARM64 guest connected over port 4057 to the app-owned relay on
SM-X736B. The pinned server accepted the VKB2 handshake, returned Vulkan
1.4.0 for `vkEnumerateInstanceVersion`, and identified the host GPU as
Mali-G925. The guest then powered down and the relay exited successfully.
The ARM64 MaliBridge ICD then created a graphics pipeline on Mali-G925,
submitted a draw and waited for a Vulkan fence. The GPU reported zero
samples for the empty control query and a nonzero result for the draw.
Query and sync mirrors were disabled for this test because those upstream
optimizations transfer shared-memory file descriptors. The probe reads
the server's Vulkan result through VKB2. The device was destroyed and
the VM powered off after the test.

### Explicit mapped memory

`tools/graphics/prepare-malibridge-avf-memory.py` stages an experimental
client and server pair from MaliBridge v0.5.7. The client creates guest
mappings. Explicit flush and invalidate operations send bounded ranges
through VKB2. The server checks the device, allocation, bounds and atom
alignment before accessing its Vulkan mapping. Regenerating the protocol
gives the pair a distinct handshake hash.

The client tracks the active mapped range, including nonzero offsets and
remaps, while retaining its backing allocation until `vkFreeMemory`.
On SM-X736B, a diskless ARM64 guest uploaded 1,114,112 bytes at offset
65,536, unmapped the source, ran a Mali buffer copy, waited for a fence
and read back matching bytes through partial mappings. A separate
run of the upstream pixel probe drew a green left half over a black
128×96 BGRA target. All 12,288 pixels matched after GPU copy and guest
invalidation. The VM shut down at the end of both runs.

The opt-in probe exposes noncoherent guest mappings and requires
explicit flush and invalidate. General Vulkan applications require a
conforming coherent memory type as well.

The SM-X736B AVF API snapshot includes `addSharedPath`. AOSP's
[framework](https://android.googlesource.com/platform/packages/modules/Virtualization/+/main/libs/framework-virtualization/src/android/system/virtualmachine/VirtualMachineConfig.java)
and [virtmgr](https://android.googlesource.com/platform/packages/modules/Virtualization/+/main/android/virtmgr/src/crosvm.rs)
pass a user/group mapping to virtiofs, which has
[DAX disabled by default](https://crosvm.dev/doc/devices/virtio/fs/struct.Config.html).
The framework submits an empty list of custom memory backing files.
Neither path currently provides U-AVF with a verified pair of shared CPU
mappings usable for coherent Vulkan memory.

### Mesa OpenGL through the Vulkan loader

On SM-X736B, Mesa 25.0.0-devel with the existing Mavk Mesa patches
opened a surfaceless EGL OpenGL 3.3 core context through the Vulkan
loader and MaliBridge. It uploaded vertex data, compiled two shaders,
drew on the Mali-G925 and read back exact green and red RGBA samples.
The device and the diskless VM shut down after the test.

The mapped allocation path forwards GPU device-address flags and memory
priority to Vulkan. It still rejects external allocations for the AVF
copy mode. Use the four-lane test owner with `MaliBridgeConnectionPool`.
MaliBridge opens per-thread connections, and a one-lane owner stalled when
Zink started threaded pipeline work.

`tools/graphics/malibridge-avf-zink-draw.c` links against the existing
guest Mesa EGL and GL libraries. Stage it as `/zink-draw`, the launch
script as `/vkb-draw`, and the ICD manifest as `/malibridge.json` in the
probe initramfs. Include `/avf-memory-mode` and the patched Mesa build
with explicit image staging readback. Without that readback, the same
probe returned zeroes from the guest shadow after GPU completion.

### Android presentation

The test build imports an Android-owned RGBA8 AHB with the existing
Mavk image importer. The guest gets a Vulkan image handle, renders
directly into the imported image and returns ownership to the foreign
queue family. The host waits for GPU completion before presenting
the AHB through SurfaceControl. The image stays on Android and the
guest sends Vulkan commands and the presentation request.

On SM-X736B, SurfaceControl reported a completed transaction with a
signaled present fence. A tablet screenshot showed the expected
green left half and black right half from the 512×384 Vulkan target.
The guest powered down normally.

### Reusable presentation buffers

The upgraded probe renders alternating colors directly into three
1920×1200 AHBs. The host exports Vulkan completion as a sync fd and
passes it to SurfaceControl. An AHB returns to the pool after its
GPU completion fence and compositor release fence have both signaled.
The final teardown detaches the layer and retires all AHBs before
destroying the Vulkan device.

On SM-X736B, the final run completed 90 of 90 distinct presentations
at 118.64 updates/s. The median interval was 8.33 ms and the 95th
percentile was 8.34 ms, measured from signaled presentation fences
by `tools/graphics/check-malibridge-present.py`. The server destroyed
the Vulkan device and the guest powered down. This is a short
Vulkan presentation workload. Desktop WSI, coherent mapped memory,
and the performance of Zink and DXVK remain open.

### Concurrent command streams

The app's `MaliBridgeConnectionPool` replaces a closed lane while
the AVF session is active. Each lane carries the original VKB2 byte
stream and has independent shutdown and error handling.

On SM-X736B, the server accepted four distinct guest processes before
any of their Vulkan devices shut down. Each process rendered and checked
1,114,112 bytes after a GPU buffer copy. A fifth process then reused the
pool and passed both checks. This verifies concurrent command traffic
and reconnection in the isolated AVF probe. Concurrent presentation
from several clients needs the guest window-system integration.

### Vulkan swapchain

The opt-in AVF surface attaches an explicitly selected
`VK_EXT_headless_surface` to the Android output. It uses standard
`VK_KHR_swapchain` calls and exposes three RGBA8 color targets
with FIFO presentation. The host implements the acquire ownership
transfer, signals the application's acquire semaphore or fence,
consumes the present wait semaphores and releases the target to Android.
Present layouts are translated at the host Vulkan boundary.

On SM-X736B the guest acquired and presented 24 alternating-color
1920×1200 images through `vkQueuePresentKHR`. SurfaceControl reported
24 distinct signaled presentation timestamps at 110.40 updates/s.
A screenshot showed the expected green left half and black right
half of the final frame. Swapchain and Vulkan device teardown completed
and the test VM powered down.

This endpoint serves one output and one graphics queue per probe.
The X11 and Wayland backends still need a compositor-facing integration.
Coherent mapped memory remains open.

### Swapchain replacement

The host keeps each swapchain's AHB pool until its own GPU and compositor
fences have completed. The previous swapchain can present an image it
acquired before replacement. Retiring the previous pool leaves the
new pool's SurfaceControl buffer in place.

On SM-X736B, the guest replaced a 1920×1200 swapchain with a 1280×800
swapchain. It presented an acquired image from the retired swapchain,
then began presenting from the replacement and destroyed the old pool.
SurfaceControl confirmed all 24 frames. The Vulkan device shut down
after releasing six imported AHBs.

### Dedicated X11 output

`VKBRIDGE_AVF_X11_OUTPUT=1` routes XCB and Xlib Vulkan surfaces from the
selected process to the existing Android AHB output. The guest X server
provides window geometry. The ICD returns `VK_ERROR_OUT_OF_DATE_KHR` at
acquire after that geometry changes. The host still owns the output and
each swapchain's pool. Applications on this route use the same RGBA8,
color-attachment and FIFO constraints as the headless AVF surface.

On SM-X736B, the existing standard Vulkan/XCB consumer created an Xvfb
window at 1920×1200 and rendered its own moving triangle on Mali-G925.
The Android screenshot showed the triangle. SurfaceControl confirmed
60 distinct presentations at 110.62 updates/s, with p50 of 8.33 ms
and p95 of 16.67 ms. The guest exited successfully and powered down.
The XCB path sends commands over the bridge and presents the resulting
AHB on Android. Ordinary composition inside the X server and the
Zink window swapchain still need integration.

To reproduce, use the existing `Mavk/icd/test/xcb-present.cpp` binary
as `/vulkan-xcb`, the X11 launch script as `/vkb-draw`, and include the
`/avf-x11-mode` and `/avf-wsi-mode` markers. The diskless probe also needs
Xvfb, `xkbcomp` and their guest runtime files. Use a test owner with an
attached Android surface.

## Windowed Zink OpenGL and Full Ubuntu 24.04.5 GNOME Desktop over MaliBridge + AHB

Windowed OpenGL via Mesa Zink/Kopper over X11/GLX and the full Ubuntu 24.04.5
Desktop GNOME (`mutter 46.2`) session are now verified on SM-X736B (Galaxy Tab
S11, Mali-G925-Immortalis MC12):

1. **Windowed Zink OpenGL (`zink-x11-draw` on `Xvfb :98 +extension GLX`)**:
   - Resolved four integration blockers: gated `+extension GLX` and DRI driver
     paths in the probe, switched to the patched `libGL.so.1` with
     `MAVK_GLX_SWAP_EVENT=DISABLED_HOST_OWNED_PRESENT`, fixed server teardown
     order so `vkb_avf_present_destroy(t)` runs before
     `vkb_pools_device_destroy(t)`, and expanded the AVF relay pool from 4 to
     24 lanes (`AVF_LANES = 24`) to cover Zink's concurrent worker threads.
   - Confirmed 60/60 frames at `1920x1200`: `submit_fps=93.413`,
     `gl_error=0x0`, `SurfaceControl` `confirmed_frame_ids=60/60`,
     `present_fps=96.98`, `p50_ms=8.34`, `p95_ms=16.68`, followed by
     `glxinfo -B` reporting `zink Vulkan 1.3(Mali-G925-Immortalis MC12 (ARM_PROPRIETARY))`.

2. **Full Ubuntu 24.04.5 Desktop GNOME + Mutter over MaliBridge + 3-AHB SurfaceControl (`qa8`)**:
   - Scoped direct Android AHB X11 output with `VKBRIDGE_AVF_X11_OUTPUT_COMM=gnome-shell`
     (via `/proc/self/cmdline`) so only the compositor owns the Android
     `ASurfaceControl` layer while child X11/GTK4 applications share the same
     24-lane MaliBridge relay (`/run/uavf/vkb.sock`, `0666`) through `VKB_SURF_XCB`.
   - Added `MavkDisplayService` JNI entry points (`runNative`, `runRelayLane`,
     `updateSurface`, `stopNative`, `hasPresented`, `getPresentedExtent`,
     `getPresentedFps`, `resetPresented`) directly into `libvkbridge_jni.so`
     with embedded host relay (`UAVF_RELAY_EMBEDDED`) and wired 23 replenished
     relay lanes in `MavkDisplayRuntime` via `MaliBridgeConnectionPool`.
   - Allowed up to `MAX_SWAPCHAINS = 8` concurrent AVF targets per device in
     `malibridge-avf-present-server.c` (skipping `< 64x64` dummy drawables like
     Cogl's 1x1 GLX probe window from overwriting the desktop layer), and
     relaxed `vkb_avf_wsi_create` / `vkQueuePresentKHR` `pNext` handling for
     Mutter's `glXSwapBuffersWithDamage`.
   - Pinned guest `Xorg` in `stage-live-runtime.sh` to `/dev/dri/card0`
     (`simpledrm`, `AccelMethod "none"`, `SWcursor "true"`, `PageFlip "false"`)
     to avoid `virtio_gpu` kernel `dma_fence_default_wait` hangs when
     `crosvm --android-display-service` has no bound display surface.
   - Verified on SM-X736B (`U-AVF-1.3.0-mali-gnome.qa8-release.apk`,
     SHA256 `15D325D54FD53B9D692E7DDA2B84FBAE4E71F7C67AF8CEE5F90CDB66F7A56D18`):
     - `PRESENTED_EXTENT=1920x1200`, `1,778+` confirmed `SurfaceControl`
       presents (`fence_signaled=1`), `52-54 FPS` active rendering and
       `19-65 FPS` interactive Overview/window animations.
     - Verified live GNOME Shell Overview, UIN1 touch/keyboard input, window
       dragging, portrait/landscape Surface resize (`UPDATE_SURFACE`) and
       swapchain recovery, and multiple concurrent Mali-G925 Vulkan clients
       (`gnome-shell`, `nautilus`, `gnome-calculator`, `gnome-terminal`, Ubuntu
       installer) over a 5+ minute session with flat memory (`live 115M`,
       `rss 256M`, `fds 247`) and 34 active Vulkan pipelines.

3. **U-AVF 1.3 Preview 1 Candidate — Latency, Buffer Reuse, Snap ICD, and Compatibility (`qa9`–`qa17`)**:
   - **Direct zero-hop vsock + single-syscall wire**: `vkb_srv_serve_fd()` on
     Android, auto-negotiated `"PFD1"` `SCM_RIGHTS` vsock fd handoff in guest
     `vkb-relay` (`VKBRIDGE_AVF_PASS_FD=1`), `iov[2]` `vkb_recv_msg()`, and
     `1 MiB` socket buffers.
   - **Bounded display queue & input-to-photon latency**:
     - Bounded SurfaceFlinger in-flight frames (`UAVF_MAX_IN_FLIGHT=1` default)
       over the 3-AHB pool with `present_complete` wakeups, eliminating 2–3 frame
       queue buildup while keeping strict GPU + compositor fence release safety.
     - Removed `synchronized` contention in `FrameSurfaceView` touch dispatch,
       removed per-event `INPUT_EVENT` stderr flushing in `winavf-frame-bridge.py`,
       and added monotonic `UavfInputTrace` / `UavfAvfPresent` stage tracing.
     - Verified on SM-X736B (`qa17`, `n=286` frames): `submit->latch p50=3.49ms`,
       `latch->display p50=7.84ms`, `submit->display p50=11.36ms (p95=16.73ms)`,
       `touch->display min=13.7ms (p50=48.7ms)`.
   - **Cold animations, async resources, and staging optimization**:
     - Enabled `VKBRIDGE_ASYNC_COMPILE=3` (deferred parallel compile, 0 skipped
       draws) with dynamic CPU-scaled worker threads (`clamp(ncpu/2, 2..6)`),
       dynamic `ASurfaceTransaction_setFrameRate` from Android display refresh,
       and persistent `.vkpc` pipeline caches (`59 KB` loaded across boots).
     - Added client-named async resource creation (`VkBuffer`, `VkImage`,
       `VkImageView`, `VkSampler`, `VkFramebuffer`) with `uavf_resmap` and
       error logging, cutting cold Show Apps sync RPC bursts by `~8.8x`.
     - Added adaptive client-side `avf_copy` memory recycle pool
       (`clamp(RAM/64, 32..128 MiB)`, 24 slots, matching `alloc_flags`) and
       16 KiB shadow-compared dirty-block diff upload for large staging buffers
       (`>= 256 KiB`), lifting desktop rubberband selection from `26.2 FPS`
       (`+26 allocs / 228 MB`) to `60.0 FPS (p50=16.7ms, p95=16.8ms, max=25.0ms)`
       and App Center scrolling up to `58.2 FPS`.
   - **Ubuntu & Snap compatibility without weakening confinement**:
     - Propagated MaliBridge/Zink env to D-Bus/systemd user activation in
       `gnome-shell-mavk` (fixing `nautilus` / Files and enabling hardware
       Vulkan/Zink for D-Bus-activated native GTK4 services).
     - Diagnosed ARMv9 `llvmpipe` LLVM 20 `SIGILL` (`MIDR_EL1=0x410fd811`
       without `HWCAP_SVE` in KVM/AVF) and added a universal boot-time guard
       (`/etc/environment.d/80-uavf-software-fallback.conf` -> `softpipe` when
       `aarch64` lacks `sve`) for non-Zink software fallback paths.
     - Integrated MaliBridge with Snap via official `snapd` `opengl` interface
       paths (`/var/lib/snapd/lib/gl/libvulkan_droidbridge.so` +
       `/var/lib/snapd/lib/vulkan/icd.d/mavk_icd.json`) and per-boot 128-bit
       token-authenticated loopback TCP (`127.0.0.1:4058`), keeping AppArmor
       confinement intact and preserving `mesa-2404` EGL rendering for Flutter
       Snaps (`ubuntu-desktop-bootstrap`, `snap-store`) and Firefox.
     - Seamless Android background/resume Surface restoration (`UPDATE_SURFACE`
       detach/reattach without killing the guest compositor) and `Stage.MAVK`
       integration in `CompatibilityChecks.Section.GRAPHICS`.
   - **Verification (`qa17`, SHA256 `7A9926CFD2D934535A8337A80F713EA05445AD54402BF1B4DDAD183ACB367E46`)**:
     - `run-java-tests.py`: `PASSED=25 SKIPPED=5 FAILED=0`.
     - Tab S11 hardware run: Welcome installer, Ubuntu App Center (`snap-store`),
       Files (`nautilus`), LibreOffice Writer, Firefox, Calculator, Document
       Scanner, desktop rubberband selection (`60.0 FPS`), Overview (`60.0 FPS`),
       and Home/Resume Surface recovery all verified with zero crashes.

4. **U-AVF 1.3 Preview 1 Release Checkpoint (`1.3.0-preview1`, `versionCode=143`)**:
   - **Vulkan/DXVK Conformance Verification (`uavf_vk_conformance_test` on SM-X736B)**:
     - Verified directly against `libvulkan_droidbridge.so` on Mali-G925-Immortalis MC12 (`api=1.3.278`, `nonCoherentAtom=64`, 4 memory types `0x3, 0xb, 0x11, 0x21` — honest non-coherent memory; `HOST_COHERENT` is not falsely advertised).
     - All 7 core DXVK Vulkan extensions confirmed present (`total=136`): `VK_KHR_dynamic_rendering`, `VK_EXT_extended_dynamic_state`, `VK_KHR_timeline_semaphore`, `VK_KHR_push_descriptor`, `VK_KHR_descriptor_update_template`, `VK_KHR_synchronization2`, `VK_KHR_buffer_device_address`.
     - `TEST_MEMORY_POOL_DIFF=PASS`, `TEST_ASYNC_RESOURCES=PASS`, `TEST_TIMELINE_SEMAPHORE=PASS`, `TEST_MULTICLIENT_AND_RECOVERY=PASS`, `ALL_VULKAN_CONFORMANCE_TESTS=PASS`.
   - **Firebase Compatibility Diagnostics (`Stage.MAVK`)**:
     - Verified live on SM-X736B (`com.example.winavf` `1.3.0-preview1`): `Графика: Пройдено 4/4` (all 7 sections green) with `MAVK=PASS code=MAVK_HOST_VULKAN_AHB_READY detail=gpu=Mali-G925-Immortalis MC12|vendor=0x13b5|api=1.3.278|driver=0xc401000|ahb=1|foreign=1|syncfd=1|sc=1`.
   - **Installed Ubuntu 24.04.5 End-to-End MaliBridge Integration (`v5` addon)**:
     - Installed Ubuntu 24.04.5 onto persistent virtual disk (`vda3`) using the production installer (`MAVK_INSTALLED_ADDON=READY`, `AUDIO_STAGE=installed`, `CLIPBOARD_STAGE_INSTALLED_PORT_4054`).
     - Added `/usr/share/gdm/greeter/applications/org.gnome.Shell.desktop` and `uavf-malibridge-relay.service` (`ConditionPathExists=/run/uavf/mavk-selected`), moved `91-uavf-simpledrm.conf` management to `uavf-mavk-mode.service` `ExecStartPost` (avoiding `uavf-control@.service` `ProtectSystem=strict` `OSError`).
     - Fixed GDM-to-user compositor handoff in `malibridge-avf-present-server.c` (`create_target()` transfers `output_owner` cleanly to the user's `gnome-shell` instead of returning `VK_ERROR_NATIVE_WINDOW_IN_USE_KHR` while GDM keeps its greeter alive on VT1).
     - Fixed post-login UIN1 input handoff in `winavf-frame-bridge.py` (`allow_greeter=True` default + `display_alive()` socket/poll liveness check so `:0 -> :1` switch never invokes `XCloseDisplay` on a closed greeter Xorg / libX11 `_XIOError`).
     - Mapped `UbuntuLaunchFlow` `BASELINE` to `MAVK` (when Mavk requested) or `PLATFORM_2D` (for installer / H.264 / Fallback), avoiding Android 17 `crosvm` `virglrenderer` `SIGABRT` while keeping explicit `Mode.VIRGL` intact.
     - Verified on SM-X736B (`U-AVF-1.3.0-preview1-release.apk`, `versionCode=143`, SHA256 `B2C56FB1EAF5FEAE822C1A15D35F06A9D2CFF59AC1640C576EE223881C705798`, `JAVA_TESTS=PASS 25/25`):
       - **GDM Login Screen** on hardware MaliBridge (`64 FPS`, touch & keyboard input).
       - **User Desktop** seamless SurfaceControl handoff (`Transferring output ownership`, 0 `Guest input write failed`, touch system menu + keyboard shortcuts working on `:1`).
       - **Lock Screen & Unlock** on MaliBridge (`41 FPS` lock transition, password unlock back to desktop).
       - **Applications**: Files (`nautilus` GTK4, `44 FPS`), Terminal (`48 FPS`), Welcome wizard across 5 concurrent MaliBridge clients.
       - **Persistence, Caches & Clean Shutdown**: persistent disk files (`~/uavf-persist-test.txt`) preserved across reboots, `.vkpc` pipeline cache saved (`53 KB` in `1.6 ms`), zero memory leaks at teardown (`live 0M/0`), clean ACPI `STOP_REASON_SHUTDOWN`.
       - **Fallback Mode Switching**: verified booting installed Ubuntu in `Резервный` (`PLATFORM_2D`) mode (GDM, desktop, Terminal, input, clean shutdown) and switching cleanly back to `Mavk`.

### Next Priorities
- Begin Windows ARM64 / DXVK system hardware acceleration on top of the shared MaliBridge AVF backend (including honest `HOST_COHERENT` memory semantics for DXVK if required by D3D11/D3D12 workloads).

## Windows WDDM QA

The existing driver package identified itself as `1.3.0.8`. The recorded
LogonUI AHB output and Vulkan transfer tests establish guest-to-Mali
execution. DWM composition across sign-in, lock and restart remains a
separate acceptance gate.

One saved WER report shows `dwmcore.dll` 10.0.26100.9278 at offset
`0x1909ac` with `STATUS_FATAL_MEMORY_EXHAUSTION` (`0xc00001ad`). The stack
and the failure path in the current build still need a fresh dump.
The `blt source: unsupported fmt=65` message comes from the upstream
windowed Blt path. `65` is `DXGI_FORMAT_A8_UNORM`, an alpha-only byte
format. The existing coherent source allocator and row copy use four
bytes per pixel. Handling A8 requires preserving the source and destination
format semantics through the Blt path.

Build `1.3.0.9` checks the Vulkan frame-slot fence and command recording
results before reusing resources. It replaces an out-of-date swapchain
while retaining the old pool token and holding the submission lock.
The direct AHB path gates on the presentable resource and supported
primary formats. These changes require a Windows guest regression.

QA driver `1.3.0.10` gives each Triton device its own AHB pool and frame
slots. Each copy retains its source texture until the slot fence completes.
The driver checks the actual DXVK image layout, extent, sample count, format
and transfer usage. The copy preserves encoded sRGB bytes. Device teardown
drains the Vulkan work before releasing the pool and source textures. The
ARM64 build and catalog signature passed locally. Guest validation is pending.

The regular Windows relay has no diagnostic listener. `-QaDiagnostics`
builds a host-CID-only port 4056 listener for `PING`, `UMD_LOG` and
`CRASHES`, with four workers and bounded request and response sizes.
The Android receiver is available in debuggable builds to callers with
`android.permission.DUMP`. The UMD file log records process, thread and
uptime and caps storage. `enable-qa-crash-dumps.ps1` enables at most three
minidumps per process for DWM and LogonUI in the Windows QA guest, using
the corresponding local profile directories. Keep dumps in the QA workflow.

For an existing QA guest, use `install-uavfgpu.ps1 -UpdateInstalledQaAdapter`
from the read-only driver staging disk. This upgrade mode requires a present
`ACPI\UAV0001` device and stages the signed package using PnPUtil. Boot and test
signing setup belongs to the initial installation of the experimental adapter.

On Tab S11, the existing QA guest reached the desktop with the old driver.
H.264 decoded the 1920×1200 desktop while an opaque AHB layer covered its center.
The same layer left only fragments of the lock screen visible. SurfaceControl
reported signaled fences, so those acknowledgements cannot establish that the
AHB buffer contains the completed desktop composition. Windows defaults to
H.264 with the MaliBridge surface kept attached and hidden. The installed
WDDM driver still needs the MaliBridge Vulkan transport. A debuggable QA build can enable
the experimental path at session attach with the app-private marker
`files/enable-windows-ahb-qa`.

Triton's `tritonDxgi.c` calls `vgpuFbPresent` on `IsPresentable`, which
comes from resource creation flags. The KMD separately tracks and retains
the current VidPN primary. The direct AHB hook currently has no link to
that selection. A format or size match alone cannot establish that a buffer
belongs to the desktop or the current display generation.
The ACPI implementation of `CtrlQueue::QueueBuffer` also returns
`VIRTIO_GPU_RESP_OK_NODATA` for unhandled control commands, including the
upstream VirtIO scanout/flush commands. Those local replies do not carry
an actual scanout operation to MaliBridge. Reuse the KMD's primary selection
when defining a real scanout handoff, and verify completion through the bridge.

The H.264 receiver also accepts the installed guest's initial 1024×768 video
mode. When direct AHB is explicitly enabled, H.264 reconnects can replace the
input/video connection independently of an active AHB surface.

The presenter records extent and submission time on each AHB transaction.
Readiness and FPS use the signaled present fence and its timestamp. Late
completions from a retired surface cannot replace the current geometry.
The Windows viewport tracks geometry changes after the first AHB frame.
The ARM64 JNI library and Android Java sources built locally. A regression
exercise covered late completions, resize, duplicate timestamps and reset.

Tab S11 with QA code 160 booted the same installed Windows disk using H.264
alone. The initial 1024×768 stream decoded and produced render callbacks.
The connecting overlay stayed up because readiness required a minimum
number of non-black pixels. Windows now accepts a render callback for an
access unit from the current stream and surface. The boot overlay no longer
depends on the colors in that frame. The `1.3.0.10` package was attached
read-only during the run. The pre-existing guest relay answered `PING`.

On Tab S11, QA code 162 connected both the hidden MaliBridge surface and
the H.264 viewer on the same installed disk. H.264 resumed at 1920×1200 and
the connecting overlay closed. Guest input exposed the password prompt and
the Windows power menu. The login background was still black on H.264 with
the old guest driver. The new `1.3.0.10` driver remains staged for installation
after an authorized Windows sign-in.

Repeated KMT exports now reuse the allocation's share ID. Each tracked Vulkan
allocation importing the share holds a reference. Freeing memory or destroying
its device drops that reference. The last reference closes the host descriptor
and invalidates the share ID. Imports compare physical device UUIDs so the
same GPU can share across Vulkan instances. An ARM64 JNI build and a local
8,192-allocation stress check passed. The impact on DWM still needs a guest run.

`uavf-vk-smoke.exe --check-kmt-lifetime` checks the Windows ICD against the
running bridge. It exports the same allocation twice, imports from a second
Vulkan instance, then tests reopening with one live import and rejection after
the final free. The ARM64 probe is staged separately from the mounted QA disk.
Run `uavf-vk-smoke.exe --icd <candidate-dll>` in the Windows QA guest to load
a new ICD into the probe process. Each run checks the candidate against the
live bridge while the installed Windows graphics stack stays loaded.

The QA GPU trace forwards UMD log chunks and new DWM/LogonUI Application
Error events over vsock 4056. The ADB endpoint accepts only the shell UID and
opens one read-only subscription. Run
`python tools/windows-graphics/read-qa-gpu-trace.py --serial <adb-serial>` to
record JSON Lines. Each stream includes Windows QPC, uptime, and UTC plus
Android monotonic clocks. The host receipt timestamp includes transport
delay. UMD byte offsets identify overlapping log tails after reconnect.
The collector emits the bridge share ID and Windows uptime for UMD exports.
Use the same ID to locate the matching `AVF_KMT_EVENT` in Windows ICD
debug logs and Android `vkbridge` debug logs for that VM session.

QA native builds accept `-Pdb` for the KMD, UMD, and ICD. Keep each PDB with
the binary from the same build. Package the QA relay with
`package-uavfgpu-driver.ps1 -QaCrashDumps` to enable bounded local WER
minidumps for DWM and LogonUI at service startup. The package keeps the
signed miniport and requires an explicit driver date, version, and QA
publisher. The relay preserves existing per-process WER settings.
To collect its dumps over vsock 4056, run
`python tools/windows-graphics/collect-qa-gpu-dumps.py --serial <adb-serial> --output <private-directory>`.
The collector keeps distinct dumps by content hash. Pass `--symbols` to
analyze new dumps with CDB and `--images` to load matching guest binaries.
Keep the output private because a minidump can contain guest data.
After restoring the relay without the capture flag, run
`disable-qa-crash-dumps.ps1` in the guest to remove matching QA policies and
retain the dumps.
Use `python tools/windows-graphics/collect-qa-gpu-etw.py --serial <adb-serial> --output <private-path.etl>`
to record 15 seconds of GPU and desktop composition events over vsock 4056.
The QA relay starts a named WPR memory session with 20 MiB of configured
buffers for scheduling, DWM and DxgKrnl. It reports the Windows QPC when
recording begins. The collector saves the ETL after the complete transfer.
Run `analyze-qa-gpu-etw.ps1 -Path <trace.etl>` to match DxgKrnl queue
events and list synchronization waits seen during the capture window.
The guest helper `record-qa-gpu-etw.ps1` runs the Windows built-in profiles
for local captures.

`uavf-d3d11-surface-probe.exe <candidate-dxvk_d3d11.dll>` uses a separate
producer and consumer process. It checks a shader draw with alpha blending,
then verifies shared texture contents, keyed mutex handoff, D3D11 fence
completion and the copied rectangle in GPU readback. The installed
compositor remains unchanged during this probe.

The upstream `VIOGPU_SUBMIT_PRESENT_FENCE` path relies on a real host queue
completion. The current ACPI `CtrlQueue::QueueBuffer` calls its completion
callback locally, before any corresponding Mali work. The UMD's Vulkan fence
and the WDDM queue acknowledgement therefore describe different events. The
ACPI path needs a completion signal associated with the actual rendered
allocation before its flip acknowledgement can establish GPU completion.
- Full EGL/Zink inside Snap confinement (requires Linux DRM/DRI3 work; deferred to 1.4).
