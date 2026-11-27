/** @file
  Disposable UEFI-to-Ubuntu Desktop EFI-stub handoff launcher.

  It lives on the disposable Linux media, not in the KVMTOOL firmware image.
  The raw serial stages deliberately make the UEFI -> Linux boundary explicit.

  SPDX-License-Identifier: BSD-2-Clause-Patent
**/

#include <Uefi.h>

#include <Library/BaseLib.h>
#include <Library/DevicePathLib.h>
#include <Library/MemoryAllocationLib.h>
#include <Library/SerialPortLib.h>
#include <Library/UefiBootServicesTableLib.h>
#include <Protocol/LoadedImage.h>
#include <Protocol/SimpleFileSystem.h>

#define LINUX_IMAGE_PATH  L"\\CASPER\\VMLINUZ"
#define INSTALLED_GRUB_PATH L"\\EFI\\ubuntu\\grubaa64.efi"
#define INSTALLED_READY_PATH L"\\EFI\\UAVF\\installed.ready"
#define LINUX_OPTIONS \
  L"boot=casper initrd=\\CASPER\\INITRD acpi=off arm64.nosve " \
  L"console=ttyS0,115200n8 earlycon=uart8250,mmio,0x3f8 " \
  L"ignore_loglevel loglevel=7 systemd.journald.forward_to_console=1 ---"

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
  EFI_SIMPLE_FILE_SYSTEM_PROTOCOL *Fs;
  EFI_FILE_PROTOCOL          *Root;
  EFI_FILE_PROTOCOL          *Ready;
  BOOLEAN                    InstalledReady;

  RawText ("U0\n");
  Status = gBS->HandleProtocol (
                  ImageHandle,
                  &gEfiLoadedImageProtocolGuid,
                  (VOID **)&Self
                  );
  if (EFI_ERROR (Status) || (Self == NULL) || (Self->DeviceHandle == NULL)) {
    RawText ("UH\n");
    return EFI_NOT_FOUND;
  }

  // Boot the installed system only after the Live post-install hook has
  // staged the runtime, verified GRUB and written this ESP marker. Merely
  // finding a partially installed GRUB is not sufficient.
  InstalledReady = FALSE;
  Fs = NULL;
  Root = NULL;
  Ready = NULL;
  Status = gBS->HandleProtocol (Self->DeviceHandle,
                  &gEfiSimpleFileSystemProtocolGuid, (VOID **)&Fs);
  if (!EFI_ERROR (Status) && (Fs != NULL)) {
    Status = Fs->OpenVolume (Fs, &Root);
    if (!EFI_ERROR (Status) && (Root != NULL)) {
      Status = Root->Open (Root, &Ready, INSTALLED_READY_PATH,
                      EFI_FILE_MODE_READ, 0);
      if (!EFI_ERROR (Status) && (Ready != NULL)) {
        InstalledReady = TRUE;
        Ready->Close (Ready);
      }
      Root->Close (Root);
    }
  }
  if (InstalledReady) {
    Path = FileDevicePath (Self->DeviceHandle, INSTALLED_GRUB_PATH);
  } else {
    Path = NULL;
    RawText ("UN\n");
  }
  if (Path != NULL) {
    LinuxHandle = NULL;
    Status = gBS->LoadImage (FALSE, ImageHandle, Path, NULL, 0, &LinuxHandle);
    FreePool (Path);
    if (!EFI_ERROR (Status) && (LinuxHandle != NULL)) {
      RawText ("UG\n");
      Status = gBS->StartImage (LinuxHandle, NULL, NULL);
      RawText ("UR\n");
    } else { RawText ("UE\n"); }
  }

  Path = FileDevicePath (Self->DeviceHandle, LINUX_IMAGE_PATH);
  if (Path == NULL) {
    RawText ("UP\n");
    return EFI_OUT_OF_RESOURCES;
  }

  LinuxHandle = NULL;
  Status = gBS->LoadImage (FALSE, ImageHandle, Path, NULL, 0, &LinuxHandle);
  FreePool (Path);
  if (EFI_ERROR (Status) || (LinuxHandle == NULL)) {
    RawText ("UL\n");
    return Status;
  }
  RawText ("U1\n");

  Linux = NULL;
  Status = gBS->HandleProtocol (
                  LinuxHandle,
                  &gEfiLoadedImageProtocolGuid,
                  (VOID **)&Linux
                  );
  if (EFI_ERROR (Status) || (Linux == NULL)) {
    RawText ("UI\n");
    return EFI_NOT_FOUND;
  }

  Linux->LoadOptions     = LINUX_OPTIONS;
  Linux->LoadOptionsSize = (UINT32)StrSize (LINUX_OPTIONS);
  RawText ("U2\n");

  // A successful Linux EFI stub exits Boot Services and does not return.
  RawText ("U3\n");
  Status = gBS->StartImage (LinuxHandle, NULL, NULL);
  RawText ("UX\n");
  return Status;
}
