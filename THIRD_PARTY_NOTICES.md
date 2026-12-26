# Third-Party Notices

OpenAVF (formerly U-AVF) bundles or links several third-party open-source components across its Android app, guest firmware, and runtime payloads. Each component keeps its own license terms.

All remaining original OpenAVF source code in this repository is covered by the main project license in [`LICENSE`](LICENSE) (see [`LICENSE-UAVF.txt`](LICENSE-UAVF.txt), [`LICENSE_SCOPE.md`](LICENSE_SCOPE.md), and [`LICENSE-APACHE-2.0.txt`](LICENSE-APACHE-2.0.txt) for earlier Apache-2.0 modules).

## Bundled and Linked Components

| Component | License | Notice / Reference |
| --- | --- | --- |
| **EDK2 / OVMF** (ARM64 UEFI guest firmware) | BSD-2-Clause-Patent | [`android-app/assets/legal-notices/EDK2-License.txt`](android-app/assets/legal-notices/EDK2-License.txt) |
| **U-Boot** (ARM64 guest bootloader) | GPL-2.0-or-later | [`android-app/assets/legal-notices/U-Boot-GPL-2.0.txt`](android-app/assets/legal-notices/U-Boot-GPL-2.0.txt) |
| **VirtIO Windows Guest Drivers** (`viostor`, `viosock`) | BSD-3-Clause | [virtio-win/kvm-guest-drivers-windows](https://github.com/virtio-win/kvm-guest-drivers-windows/blob/master/LICENSE) |
| **Cisco OpenH264 2.5.1** (`openh264.dll`) | BSD-2-Clause + Cisco Binary License | [openh264.org/BINARY_LICENSE.txt](https://www.openh264.org/BINARY_LICENSE.txt) |
| **libudfread 1.2.0** (Windows ISO UDF reader) | LGPL-2.1-or-later | [`android-app/assets/legal-notices/libudfread-1.2.0-COPYING.txt`](android-app/assets/legal-notices/libudfread-1.2.0-COPYING.txt) |
| **wimlib 1.14.5** (WIM archive adapter) | GPL-3.0-or-later / LGPL-3.0-or-later | [`android-app/assets/legal-notices/wimlib-1.14.5-COPYING.txt`](android-app/assets/legal-notices/wimlib-1.14.5-COPYING.txt) |
| **FatFs R0.16** (ESP FAT32 filesystem helper) | FatFs License (BSD-style) | [`android-app/assets/legal-notices/FatFs-R0.16-LICENSE.txt`](android-app/assets/legal-notices/FatFs-R0.16-LICENSE.txt) |
| **Mesa, Zink, VirGL, gfxstream** (Linux GPU stack) | MIT / Apache-2.0 | [`android-app/assets/legal-notices/gfxstream-LICENSE.txt`](android-app/assets/legal-notices/gfxstream-LICENSE.txt) |
| **TigerVNC, x264, GStreamer, PulseAudio utils** | GPL-2.0 / LGPL-2.1 | `android-app/assets/legal-notices/*COPYRIGHT.txt` |
| **Lexend Deca** (UI typeface) | SIL Open Font License 1.1 | [`android-app/assets/legal-notices/LexendDeca-OFL.txt`](android-app/assets/legal-notices/LexendDeca-OFL.txt) |
| **Kotlin & AndroidX / Jetpack Compose** | Apache-2.0 | [apache.org/licenses/LICENSE-2.0](https://www.apache.org/licenses/LICENSE-2.0) |

For the detailed binary provenance and release-compliance tracker, see [`docs/release-preparation/THIRD_PARTY_COMPLIANCE.md`](docs/release-preparation/THIRD_PARTY_COMPLIANCE.md).

Guest operating systems (Windows 11 ARM64 and Ubuntu ARM64) are not redistributed by OpenAVF; users supply their own installation media under the respective vendor terms.
