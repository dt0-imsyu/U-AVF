/** @file
  Minimal firmware-only post-EBS execution probe for the AVF platform.

  This deliberately runs instead of Windows. After ExitBootServices() it uses
  no Boot Services: direct 16550 UART, private static RAM, CNTVCT_EL0, and
  UEFI Runtime ResetSystem only.

  SPDX-License-Identifier: BSD-2-Clause-Patent
**/

#include <Uefi.h>

#include <Library/ArmLib.h>
#include <Library/BaseLib.h>
#include <Library/MemoryAllocationLib.h>
#include <Library/SerialPortLib.h>
#include <Library/UefiBootServicesTableLib.h>
#include <Library/UefiRuntimeServicesTableLib.h>

STATIC volatile UINT64  mProbeRam[2];

STATIC VOID
Raw (IN CHAR8 Byte)
{
  SerialPortWrite ((UINT8 *)&Byte, 1);
}

STATIC VOID
RawText (IN CONST CHAR8 *Text)
{
  while (*Text != '\0') Raw (*Text++);
}

STATIC EFI_STATUS
GetFinalMemoryMap (OUT UINTN *MapKey, OUT EFI_MEMORY_DESCRIPTOR **Map)
{
  EFI_STATUS Status;
  UINTN MapSize;
  UINTN DescriptorSize;
  UINT32 DescriptorVersion;

  *Map = NULL;
  MapSize = 0;
  Status = gBS->GetMemoryMap (&MapSize, NULL, MapKey, &DescriptorSize, &DescriptorVersion);
  if (Status != EFI_BUFFER_TOO_SMALL) return Status;
  MapSize += 2 * DescriptorSize;
  *Map = AllocatePool (MapSize);
  if (*Map == NULL) return EFI_OUT_OF_RESOURCES;
  return gBS->GetMemoryMap (&MapSize, *Map, MapKey, &DescriptorSize, &DescriptorVersion);
}

EFI_STATUS
EFIAPI
UefiMain (IN EFI_HANDLE ImageHandle, IN EFI_SYSTEM_TABLE *SystemTable)
{
  EFI_STATUS Status;
  EFI_MEMORY_DESCRIPTOR *Map;
  UINTN MapKey;
  UINTN Attempt;
  UINT64 Before;
  UINT64 After;
  volatile UINTN Spin;

  RawText ("P0\n");
  for (Attempt = 0; Attempt < 3; ++Attempt) {
    Map = NULL;
    Status = GetFinalMemoryMap (&MapKey, &Map);
    if (EFI_ERROR (Status)) { RawText ("PM\n"); return Status; }
    Status = gBS->ExitBootServices (ImageHandle, MapKey);
    if (!EFI_ERROR (Status)) break;
    FreePool (Map);
    if (Status != EFI_INVALID_PARAMETER) { RawText ("PE\n"); return Status; }
  }
  if (EFI_ERROR (Status)) { RawText ("PE\n"); return Status; }

  // No Boot Services calls below this line.
  RawText ("P1\n");
  RawText ("P2\n");
  mProbeRam[0] = 0x1122334455667788ULL;
  mProbeRam[1] = 0x8877665544332211ULL;
  ArmDataSynchronizationBarrier ();
  if ((mProbeRam[0] != 0x1122334455667788ULL) ||
      (mProbeRam[1] != 0x8877665544332211ULL)) {
    RawText ("PX\n");
    CpuDeadLoop ();
  }
  RawText ("P3\n");

  Before = ArmReadCntvCt ();
  for (Spin = 0; Spin < 1000000; ++Spin) ArmInstructionSynchronizationBarrier ();
  After = ArmReadCntvCt ();
  if (After <= Before) { RawText ("PT\n"); CpuDeadLoop (); }
  RawText ("P4\n");

  RawText ("PR\n");
  gRT->ResetSystem (EfiResetCold, EFI_SUCCESS, 0, NULL);
  RawText ("PX\n");
  CpuDeadLoop ();
  return EFI_DEVICE_ERROR;
}
