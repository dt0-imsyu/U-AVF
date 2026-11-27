/** @file
  Minimal UEFI-to-Linux EFI-stub handoff probe for the AVF platform.

  This is deliberately a disposable media launcher, not a firmware change.
  It emits only raw serial stages before using normal Boot Services to load
  Debian's ARM64 Image as an EFI executable.  The loaded Image receives a
  standard EFI-stub command line including the initrd path and early console.

  SPDX-License-Identifier: BSD-2-Clause-Patent
**/

#include <Uefi.h>

#include <Library/BaseLib.h>
#include <Library/DevicePathLib.h>
#include <Library/MemoryAllocationLib.h>
#include <Library/SerialPortLib.h>
#include <Library/UefiBootServicesTableLib.h>
#include <Protocol/LoadedImage.h>

#define LINUX_IMAGE_PATH  L"\\DEBIAN-INSTALLER\\ARM64\\LINUX"
#define LINUX_OPTIONS \
  L"initrd=\\DEBIAN-INSTALLER\\ARM64\\INITRD.GZ acpi=force " \
  L"console=ttyS0,115200n8 earlycon=uart8250,mmio,0x3f8 " \
  L"ignore_loglevel loglevel=7 ---"

STATIC
VOID
RawText (
  IN CONST CHAR8  *Text
  )
{
  while (*Text != '\0') {
    SerialPortWrite ((UINT8 *)Text, 1);
    Text++;
  }
}

EFI_STATUS
EFIAPI
UefiMain (
  IN EFI_HANDLE        ImageHandle,
  IN EFI_SYSTEM_TABLE  *SystemTable
  )
{
  EFI_STATUS                 Status;
  EFI_LOADED_IMAGE_PROTOCOL  *Self;
  EFI_LOADED_IMAGE_PROTOCOL  *Linux;
  EFI_DEVICE_PATH_PROTOCOL   *Path;
  EFI_HANDLE                 LinuxHandle;
  CHAR16                     *Options;

  RawText ("L0\n");
  Status = gBS->HandleProtocol (
                  ImageHandle,
                  &gEfiLoadedImageProtocolGuid,
                  (VOID **)&Self
                  );
  if (EFI_ERROR (Status) || (Self == NULL) || (Self->DeviceHandle == NULL)) {
    RawText ("LH\n");
    return EFI_NOT_FOUND;
  }

  Path = FileDevicePath (Self->DeviceHandle, LINUX_IMAGE_PATH);
  if (Path == NULL) {
    RawText ("LP\n");
    return EFI_OUT_OF_RESOURCES;
  }

  LinuxHandle = NULL;
  Status = gBS->LoadImage (FALSE, ImageHandle, Path, NULL, 0, &LinuxHandle);
  FreePool (Path);
  if (EFI_ERROR (Status) || (LinuxHandle == NULL)) {
    RawText ("LL\n");
    return Status;
  }
  RawText ("L1\n");

  Linux = NULL;
  Status = gBS->HandleProtocol (
                  LinuxHandle,
                  &gEfiLoadedImageProtocolGuid,
                  (VOID **)&Linux
                  );
  if (EFI_ERROR (Status) || (Linux == NULL)) {
    RawText ("LI\n");
    return EFI_NOT_FOUND;
  }

  Options = AllocateCopyPool (StrSize (LINUX_OPTIONS), LINUX_OPTIONS);
  if (Options == NULL) {
    RawText ("LO\n");
    return EFI_OUT_OF_RESOURCES;
  }
  Linux->LoadOptions     = Options;
  Linux->LoadOptionsSize = (UINT32)StrSize (LINUX_OPTIONS);
  RawText ("L2\n");

  // A successful Linux EFI stub does not return: it exits Boot Services and
  // transfers into the native ARM64 kernel image.
  RawText ("L3\n");
  Status = gBS->StartImage (LinuxHandle, NULL, NULL);
  RawText ("LX\n");
  return Status;
}
