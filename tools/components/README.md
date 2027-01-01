# OpenAVF Modular Component Pack Builder

`build_component_packs.py` packages heavy guest runtimes and drivers into versioned `.zip` archives, computes exact SHA-256 checksums and sizes, generates `components.json`, and optionally uploads them to a GitHub pre-release tag (`components-staging`) via `gh release`.

## Packs

| Component ID | Purpose | Shipped in APK? |
| --- | --- | --- |
| `diagnostics-pack` | Compact AVF probe for Ubuntu & Windows SMP/ACPI verification | Built-in (`v1.2.5`) + updatable |
| `ubuntu-runtime-pack` | UEFI/EDK2 loader, Ubuntu boot overlays, guest service scripts | Downloaded on demand |
| `windows-runtime-pack` | UEFI/EDK2, EFI shim, and WinPE setup runtime | Downloaded on demand |
| `windows-driver-pack` | Versioned Windows ARM64 driver archive (`31.0.179.6`) with rollback | Downloaded on demand |

## Usage

Build packs locally into `scratch/component_packs/`:

```bash
python tools/components/build_component_packs.py --base-apk scratch/releaseqa-base.apk
```

Build and publish to the `components-staging` pre-release on `dt0-imsyu/U-AVF`:

```bash
python tools/components/build_component_packs.py --base-apk scratch/releaseqa-base.apk --publish
```

Switch the release channel in `android-app/src/com/example/winavf/components/ComponentManager.java` by updating `RELEASE_TAG` (`components-staging` -> `v1.3.0`).
