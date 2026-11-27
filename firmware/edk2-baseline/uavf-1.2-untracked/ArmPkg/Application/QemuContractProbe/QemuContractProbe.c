/** @file
  Diskless, pre-ExitBootServices QEMU contract collector.

  This application is intentionally not a WinAVF firmware change.  It runs
  under the separately installed QEMU EDK2 firmware, emits only static
  platform facts to the UEFI console/serial backend, then requests shutdown.

  SPDX-License-Identifier: BSD-2-Clause-Patent
**/

#include <Uefi.h>

#include <IndustryStandard/Acpi60.h>
#include <Library/BaseMemoryLib.h>
#include <Library/DebugLib.h>
#include <Library/MemoryAllocationLib.h>
#include <Library/UefiBootServicesTableLib.h>
#include <Library/UefiRuntimeServicesTableLib.h>
#include <AArch64/AArch64.h>

STATIC CONST EFI_GUID mAcpi20TableGuid = {
  0x8868e871, 0xe4f1, 0x11d3, { 0xbc, 0x22, 0x00, 0x80, 0xc7, 0x3c, 0x88, 0x81 }
};

STATIC
VOID
OutAscii (
  IN CONST CHAR8  *Text
  )
{
  // The EDK2 DEBUG serial is present under QEMU -display none; ConOut is not.
  DEBUG ((DEBUG_INFO, "%a", Text));
}

STATIC
VOID
OutHex64 (
  IN UINT64  Value
  )
{
  DEBUG ((DEBUG_INFO, "%016lx", Value));
}

STATIC
UINT64
ReadIdAa64Pfr0 (
  VOID
  )
{
  UINT64  Value;
  __asm__ __volatile__ ("mrs %0, id_aa64pfr0_el1" : "=r" (Value));
  return Value;
}

STATIC
UINT64
ReadIdAa64Mmfr0 (
  VOID
  )
{
  UINT64  Value;
  __asm__ __volatile__ ("mrs %0, id_aa64mmfr0_el1" : "=r" (Value));
  return Value;
}

STATIC
UINT64
ReadIdAa64Mmfr1 (
  VOID
  )
{
  UINT64  Value;
  __asm__ __volatile__ ("mrs %0, id_aa64mmfr1_el1" : "=r" (Value));
  return Value;
}

STATIC
UINT64
ReadIdAa64Isar0 (
  VOID
  )
{
  UINT64  Value;
  __asm__ __volatile__ ("mrs %0, id_aa64isar0_el1" : "=r" (Value));
  return Value;
}

STATIC
UINT64
ReadIdAa64Isar1 (
  VOID
  )
{
  UINT64  Value;
  __asm__ __volatile__ ("mrs %0, id_aa64isar1_el1" : "=r" (Value));
  return Value;
}

STATIC
UINT64
ReadMidr (
  VOID
  )
{
  UINT64  Value;
  __asm__ __volatile__ ("mrs %0, midr_el1" : "=r" (Value));
  return Value;
}

STATIC
UINT64
ReadCurrentEl (
  VOID
  )
{
  UINT64  Value;
  __asm__ __volatile__ ("mrs %0, CurrentEL" : "=r" (Value));
  return Value;
}

STATIC
UINT64
ReadCntFrq (
  VOID
  )
{
  UINT64  Value;
  __asm__ __volatile__ ("mrs %0, CNTFRQ_EL0" : "=r" (Value));
  return Value;
}

STATIC
VOID
OutReg (
  IN CONST CHAR8  *Name,
  IN UINT64       Value
  )
{
  OutAscii (Name);
  OutAscii ("=");
  OutHex64 (Value);
  OutAscii ("\n");
}

STATIC
VOID
OutSig (
  IN UINT32  Signature
  )
{
  DEBUG ((DEBUG_INFO, "%c%c%c%c",
    (CHAR8)(Signature & 0xFFU),
    (CHAR8)((Signature >> 8) & 0xFFU),
    (CHAR8)((Signature >> 16) & 0xFFU),
    (CHAR8)((Signature >> 24) & 0xFFU)));
}

STATIC
VOID
OutByte (
  IN UINT8  Value
  )
{
  DEBUG ((DEBUG_INFO, "%02x", Value));
}

STATIC
BOOLEAN
IsContractTable (
  IN UINT32  Signature
  )
{
  return (BOOLEAN)(
    (Signature == SIGNATURE_32 ('F', 'A', 'C', 'P')) ||
    (Signature == SIGNATURE_32 ('A', 'P', 'I', 'C')) ||
    (Signature == SIGNATURE_32 ('G', 'T', 'D', 'T')) ||
    (Signature == SIGNATURE_32 ('S', 'P', 'C', 'R')) ||
    (Signature == SIGNATURE_32 ('D', 'B', 'G', '2')) ||
    (Signature == SIGNATURE_32 ('P', 'P', 'T', 'T')) ||
    (Signature == SIGNATURE_32 ('I', 'O', 'R', 'T')) ||
    (Signature == SIGNATURE_32 ('M', 'C', 'F', 'G'))
    );
}

STATIC
VOID
DumpContractTable (
  IN EFI_ACPI_DESCRIPTION_HEADER  *Header
  )
{
  UINTN  Offset;
  UINTN  Length;

  if (!IsContractTable (Header->Signature)) {
    return;
  }

  // ACPI tables are firmware-owned, bounded by their own 32-bit length. The
  // limit guards a malformed reference without omitting any expected QEMU
  // platform table in this small diskless collector.
  Length = Header->Length;
  if ((Length < sizeof (*Header)) || (Length > 0x10000U)) {
    OutAscii ("ACPI_TABLE_BAD=\n");
    return;
  }

  OutAscii ("ACPI_TABLE=");
  OutSig (Header->Signature);
  OutAscii (" LEN=");
  OutHex64 (Length);
  OutAscii (" REV=");
  OutHex64 (Header->Revision);
  OutAscii ("\n");

  for (Offset = 0; Offset < Length; Offset += 16) {
    UINTN  Byte;

    OutAscii ("ACPI_HEX=");
    OutSig (Header->Signature);
    OutAscii (":");
    OutHex64 (Offset);
    OutAscii (":");
    for (Byte = 0; (Byte < 16) && ((Offset + Byte) < Length); Byte++) {
      OutByte (*((UINT8 *)Header + Offset + Byte));
    }
    OutAscii ("\n");
  }
}

STATIC
VOID
DumpAcpi (
  VOID
  )
{
  UINTN                                            Index;
  EFI_ACPI_6_0_ROOT_SYSTEM_DESCRIPTION_POINTER     *Rsdp;
  EFI_ACPI_DESCRIPTION_HEADER                      *Xsdt;
  EFI_ACPI_DESCRIPTION_HEADER                      *Header;
  UINTN                                            Count;

  Rsdp = NULL;
  for (Index = 0; Index < gST->NumberOfTableEntries; Index++) {
    if (CompareGuid (&gST->ConfigurationTable[Index].VendorGuid, &mAcpi20TableGuid)) {
      Rsdp = (EFI_ACPI_6_0_ROOT_SYSTEM_DESCRIPTION_POINTER *)gST->ConfigurationTable[Index].VendorTable;
      break;
    }
  }

  if ((Rsdp == NULL) || (Rsdp->XsdtAddress == 0)) {
    OutAscii ("ACPI=NONE\n");
    return;
  }

  Xsdt = (EFI_ACPI_DESCRIPTION_HEADER *)(UINTN)Rsdp->XsdtAddress;
  OutAscii ("RSDP=");
  OutHex64 ((UINTN)Rsdp);
  OutAscii (" XSDT=");
  OutHex64 (Rsdp->XsdtAddress);
  OutAscii (" LEN=");
  OutHex64 (Xsdt->Length);
  OutAscii ("\nXSDT=");

  Count = (Xsdt->Length - sizeof (EFI_ACPI_DESCRIPTION_HEADER)) / sizeof (UINT64);
  for (Index = 0; Index < Count; Index++) {
    // XSDT entries start at byte offset 36, not at an UINT64-aligned C field.
    Header = (EFI_ACPI_DESCRIPTION_HEADER *)(UINTN)(*(UINT64 *)((UINT8 *)Xsdt + sizeof (*Xsdt) + (Index * sizeof (UINT64))));
    OutSig (Header->Signature);
    OutAscii (",");
    DumpContractTable (Header);
  }
  OutAscii ("\n");
}

STATIC
VOID
DumpMemoryMap (
  VOID
  )
{
  EFI_STATUS               Status;
  UINTN                    MapSize;
  UINTN                    MapKey;
  UINTN                    DescriptorSize;
  UINT32                   DescriptorVersion;
  EFI_MEMORY_DESCRIPTOR    *Map;
  EFI_MEMORY_DESCRIPTOR    *Descriptor;
  UINTN                    Index;
  UINT64                   MaxEnd;
  UINTN                    RuntimeCount;

  Map = NULL;
  MapSize = 0;
  Status = gBS->GetMemoryMap (&MapSize, Map, &MapKey, &DescriptorSize, &DescriptorVersion);
  if (Status != EFI_BUFFER_TOO_SMALL) {
    OutAscii ("MMAP=ERROR\n");
    return;
  }

  MapSize += 2 * DescriptorSize;
  Map = AllocatePool (MapSize);
  if (Map == NULL) {
    OutAscii ("MMAP=OOM\n");
    return;
  }

  Status = gBS->GetMemoryMap (&MapSize, Map, &MapKey, &DescriptorSize, &DescriptorVersion);
  if (EFI_ERROR (Status)) {
    OutAscii ("MMAP=ERROR\n");
    FreePool (Map);
    return;
  }

  MaxEnd = 0;
  RuntimeCount = 0;
  OutAscii ("MMAP_COUNT=");
  OutHex64 (MapSize / DescriptorSize);
  OutAscii (" DSZ=");
  OutHex64 (DescriptorSize);
  OutAscii ("\n");

  for (Index = 0; Index < MapSize / DescriptorSize; Index++) {
    Descriptor = (EFI_MEMORY_DESCRIPTOR *)((UINT8 *)Map + (Index * DescriptorSize));
    OutAscii ("MMAP_DESC=");
    OutHex64 (Index);
    OutAscii (" TYPE=");
    OutHex64 (Descriptor->Type);
    OutAscii (" START=");
    OutHex64 (Descriptor->PhysicalStart);
    OutAscii (" PAGES=");
    OutHex64 (Descriptor->NumberOfPages);
    OutAscii (" ATTR=");
    OutHex64 (Descriptor->Attribute);
    OutAscii ("\n");
    if (Descriptor->PhysicalStart + EFI_PAGES_TO_SIZE (Descriptor->NumberOfPages) > MaxEnd) {
      MaxEnd = Descriptor->PhysicalStart + EFI_PAGES_TO_SIZE (Descriptor->NumberOfPages);
    }
    if ((Descriptor->Attribute & EFI_MEMORY_RUNTIME) != 0) {
      RuntimeCount++;
    }
  }

  OutAscii ("MMAP_MAX_END=");
  OutHex64 (MaxEnd);
  OutAscii (" RUNTIME=");
  OutHex64 (RuntimeCount);
  OutAscii ("\n");

  FreePool (Map);
}

EFI_STATUS
EFIAPI
UefiMain (
  IN EFI_HANDLE        ImageHandle,
  IN EFI_SYSTEM_TABLE  *SystemTable
  )
{
  OutAscii ("QCP1\n");
  OutReg ("EL", ReadCurrentEl ());
  OutReg ("MIDR", ReadMidr ());
  OutReg ("PFR0", ReadIdAa64Pfr0 ());
  OutReg ("MMFR0", ReadIdAa64Mmfr0 ());
  OutReg ("MMFR1", ReadIdAa64Mmfr1 ());
  OutReg ("ISAR0", ReadIdAa64Isar0 ());
  OutReg ("ISAR1", ReadIdAa64Isar1 ());
  OutReg ("CNTFRQ", ReadCntFrq ());
  DumpAcpi ();
  DumpMemoryMap ();
  OutAscii ("QCP_DONE\n");
  gRT->ResetSystem (EfiResetShutdown, EFI_SUCCESS, 0, NULL);
  return EFI_SUCCESS;
}
