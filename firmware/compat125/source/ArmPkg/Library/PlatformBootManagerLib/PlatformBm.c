/** @file
  Implementation for PlatformBootManagerLib library class interfaces.

  Copyright (C) 2015-2016, Red Hat, Inc.
  Copyright (c) 2014 - 2023, Arm Ltd. All rights reserved.<BR>
  Copyright (c) 2004 - 2018, Intel Corporation. All rights reserved.<BR>
  Copyright (c) 2016, Linaro Ltd. All rights reserved.<BR>
  Copyright (c) 2021, Semihalf All rights reserved.<BR>

  SPDX-License-Identifier: BSD-2-Clause-Patent

**/

#include <IndustryStandard/Pci22.h>
#include <IndustryStandard/Acpi63.h>
#include <IndustryStandard/DebugPort2Table.h>
#include <IndustryStandard/SerialPortConsoleRedirectionTable.h>
#include <Library/BootLogoLib.h>
#include <Library/CapsuleLib.h>
#include <Library/DevicePathLib.h>
#include <Library/HobLib.h>
#include <Library/SerialPortLib.h>
#include <Library/PcdLib.h>
#include <Library/UefiBootManagerLib.h>
#include <Library/UefiBootServicesTableLib.h>
#include <Library/UefiLib.h>
#include <Library/UefiRuntimeServicesTableLib.h>
#include <Protocol/BootManagerPolicy.h>
#include <Protocol/BlockIo.h>
#include <Protocol/DevicePath.h>
#include <Protocol/EsrtManagement.h>
#include <Protocol/GraphicsOutput.h>
#include <Protocol/LoadedImage.h>
#include <Protocol/NonDiscoverableDevice.h>
#include <Protocol/PciIo.h>
#include <Protocol/PciRootBridgeIo.h>
#include <Protocol/PlatformBootManager.h>
#include <Protocol/SimpleFileSystem.h>
#include <Guid/BootDiscoveryPolicy.h>
#include <Guid/Acpi.h>
#include <Guid/EventGroup.h>
#include <Guid/NonDiscoverableDevice.h>
#include <Guid/TtyTerm.h>
#include <Guid/SerialPortLibVendor.h>

#include "PlatformBm.h"

#define AVF_FRAME_WIDTH   320
#define AVF_FRAME_HEIGHT  200

STATIC
UINT32
AvfFrameCrc32 (
  IN CONST UINT8  *Data,
  IN UINTN         Size
  )
{
  UINT32  Crc;
  UINTN   Index;
  UINTN   Bit;

  Crc = 0xFFFFFFFFU;
  for (Index = 0; Index < Size; ++Index) {
    Crc ^= Data[Index];
    for (Bit = 0; Bit < 8; ++Bit) {
      Crc = (Crc >> 1) ^ (0xEDB88320U & (-(INT32)(Crc & 1U)));
    }
  }
  return ~Crc;
}

STATIC
VOID
AvfFramePutLe16 (OUT UINT8 *Target, IN UINT16 Value)
{
  Target[0] = (UINT8)Value;
  Target[1] = (UINT8)(Value >> 8);
}

STATIC
VOID
AvfFramePutLe32 (OUT UINT8 *Target, IN UINT32 Value)
{
  Target[0] = (UINT8)Value;
  Target[1] = (UINT8)(Value >> 8);
  Target[2] = (UINT8)(Value >> 16);
  Target[3] = (UINT8)(Value >> 24);
}

STATIC
EFI_STATUS
AvfEmitGopKeyframe (
  IN EFI_GRAPHICS_OUTPUT_PROTOCOL  *GraphicsOutput,
  IN UINT32                        Sequence,
  IN UINTN                         SourceX,
  IN UINTN                         SourceY
  )
{
  EFI_GRAPHICS_OUTPUT_BLT_PIXEL  *Pixels;
  UINT8                          Header[28];
  UINTN                          PixelCount;
  UINTN                          Index;
  EFI_STATUS                     Status;

  if (GraphicsOutput == NULL || GraphicsOutput->Mode == NULL ||
      GraphicsOutput->Mode->Info == NULL ||
      GraphicsOutput->Mode->Info->HorizontalResolution < (SourceX + AVF_FRAME_WIDTH) ||
      GraphicsOutput->Mode->Info->VerticalResolution < (SourceY + AVF_FRAME_HEIGHT)) {
    return EFI_UNSUPPORTED;
  }
  PixelCount = AVF_FRAME_WIDTH * AVF_FRAME_HEIGHT;
  Pixels = AllocatePool (PixelCount * sizeof (*Pixels));
  if (Pixels == NULL) return EFI_OUT_OF_RESOURCES;
  Status = GraphicsOutput->Blt (GraphicsOutput, Pixels, EfiBltVideoToBltBuffer,
                                SourceX, SourceY, 0, 0, AVF_FRAME_WIDTH, AVF_FRAME_HEIGHT, 0);
  if (EFI_ERROR (Status)) {
    FreePool (Pixels);
    return Status;
  }
  SetMem (Header, sizeof (Header), 0);
  AvfFramePutLe32 (Header + 0, 0x46564157U);
  Header[4] = 1;
  Header[5] = 1;
  AvfFramePutLe16 (Header + 8, AVF_FRAME_WIDTH);
  AvfFramePutLe16 (Header + 10, AVF_FRAME_HEIGHT);
  AvfFramePutLe32 (Header + 12, Sequence);
  AvfFramePutLe32 (Header + 16, (UINT32)(PixelCount * 4));
  for (Index = 0; Index < PixelCount; ++Index) Pixels[Index].Reserved = 0xFF;
  AvfFramePutLe32 (Header + 20, AvfFrameCrc32 ((CONST UINT8 *)Pixels, PixelCount * 4));
  SerialPortWrite (Header, sizeof (Header));
  SerialPortWrite ((UINT8 *)Pixels, PixelCount * 4);
  FreePool (Pixels);
  return EFI_SUCCESS;
}

// Emit one deliberately non-black frame after the normal capture, then put the
// original pixels back immediately.  This isolates capture timing without
// changing the GOP mode or leaving diagnostic pixels on the firmware display.
STATIC
EFI_STATUS
AvfEmitGopDiagnosticKeyframe (IN EFI_GRAPHICS_OUTPUT_PROTOCOL *GraphicsOutput)
{
  EFI_GRAPHICS_OUTPUT_BLT_PIXEL  *Original;
  EFI_GRAPHICS_OUTPUT_BLT_PIXEL  *Pixels;
  UINT8                          Header[28];
  UINTN                          PixelCount;
  UINTN                          Index;
  UINTN                          X;
  UINTN                          Y;
  EFI_STATUS                     Status;
  EFI_STATUS                     RestoreStatus;

  if ((GraphicsOutput == NULL) || (GraphicsOutput->Mode == NULL) ||
      (GraphicsOutput->Mode->Info == NULL) ||
      (GraphicsOutput->Mode->Info->HorizontalResolution < AVF_FRAME_WIDTH) ||
      (GraphicsOutput->Mode->Info->VerticalResolution < AVF_FRAME_HEIGHT)) {
    return EFI_UNSUPPORTED;
  }

  PixelCount = AVF_FRAME_WIDTH * AVF_FRAME_HEIGHT;
  Original   = AllocatePool (PixelCount * sizeof (*Original));
  Pixels     = AllocatePool (PixelCount * sizeof (*Pixels));
  if ((Original == NULL) || (Pixels == NULL)) {
    if (Original != NULL) {
      FreePool (Original);
    }
    if (Pixels != NULL) {
      FreePool (Pixels);
    }
    return EFI_OUT_OF_RESOURCES;
  }

  Status = GraphicsOutput->Blt (
                             GraphicsOutput,
                             Original,
                             EfiBltVideoToBltBuffer,
                             0, 0, 0, 0,
                             AVF_FRAME_WIDTH,
                             AVF_FRAME_HEIGHT,
                             0
                             );
  if (!EFI_ERROR (Status)) {
    for (Index = 0; Index < PixelCount; ++Index) {
      X = Index % AVF_FRAME_WIDTH;
      Y = Index / AVF_FRAME_WIDTH;
      Pixels[Index].Blue     = (UINT8)((X * 255U) / (AVF_FRAME_WIDTH - 1));
      Pixels[Index].Green    = (UINT8)((Y * 255U) / (AVF_FRAME_HEIGHT - 1));
      Pixels[Index].Red      = 0x80;
      Pixels[Index].Reserved = 0xFF;
    }

    Status = GraphicsOutput->Blt (
                               GraphicsOutput,
                               Pixels,
                               EfiBltBufferToVideo,
                               0, 0, 0, 0,
                               AVF_FRAME_WIDTH,
                               AVF_FRAME_HEIGHT,
                               0
                               );
  }

  if (!EFI_ERROR (Status)) {
    SetMem (Header, sizeof (Header), 0);
    AvfFramePutLe32 (Header + 0, 0x46564157U);
    Header[4] = 1;
    Header[5] = 1;
    AvfFramePutLe16 (Header + 8, AVF_FRAME_WIDTH);
    AvfFramePutLe16 (Header + 10, AVF_FRAME_HEIGHT);
    AvfFramePutLe32 (Header + 12, 2);
    AvfFramePutLe32 (Header + 16, (UINT32)(PixelCount * 4));
    AvfFramePutLe32 (Header + 20, AvfFrameCrc32 ((CONST UINT8 *)Pixels, PixelCount * 4));
    SerialPortWrite (Header, sizeof (Header));
    SerialPortWrite ((UINT8 *)Pixels, PixelCount * 4);
  }

  RestoreStatus = EFI_SUCCESS;
  if (!EFI_ERROR (Status)) {
    RestoreStatus = GraphicsOutput->Blt (
                                     GraphicsOutput,
                                     Original,
                                     EfiBltBufferToVideo,
                                     0, 0, 0, 0,
                                     AVF_FRAME_WIDTH,
                                     AVF_FRAME_HEIGHT,
                                     0
                                     );
  }
  FreePool (Pixels);
  FreePool (Original);
  return EFI_ERROR (Status) ? Status : RestoreStatus;
}

STATIC
BOOLEAN
AcpiChecksumOk (IN VOID *Data, IN UINTN Size) {
  UINT8 Sum = 0; UINT8 *Ptr = Data;
  while (Size-- != 0) { Sum = (UINT8)(Sum + *Ptr++); }
  return Sum == 0;
}

STATIC EFI_EXIT_BOOT_SERVICES  mAuditOriginalExitBootServices;
STATIC EFI_IMAGE_LOAD          mAuditOriginalLoadImage;
STATIC EFI_IMAGE_START         mAuditOriginalStartImage;

STATIC EFI_GUID  mAvfPostEbsP1ProbeFileGuid = {
  0x9a7b310c, 0x17dd, 0x4792, { 0x89, 0x41, 0x6e, 0x7f, 0x55, 0x1d, 0x8c, 0x82 }
};

STATIC
VOID
PlatformBootFvBootOption (
  IN  CONST EFI_GUID  *FileGuid,
  IN  CHAR16          *Description
  );

STATIC
VOID
RawEbsByte (
  IN UINT8  Byte
  )
{
  SerialPortWrite (&Byte, 1);
}

//
// r10: compact pre-EBS capture of the *installed* ACPI serial contract.
// This is deliberately raw UART only: it runs before BOOTAA64.EFI starts and
// does not depend on DEBUG(), the text console, or any Windows component.
//
STATIC
VOID
RawAcpiText (
  IN CONST CHAR8  *Text
  )
{
  SerialPortWrite ((UINT8 *)Text, AsciiStrLen (Text));
}

STATIC
VOID
RawAcpiHex (
  IN UINT64  Value,
  IN UINTN   Digits
  )
{
  STATIC CONST CHAR8  Hex[] = "0123456789ABCDEF";
  CHAR8               Buffer[16];
  UINTN               Index;

  for (Index = 0; Index < Digits; ++Index) {
    Buffer[Digits - 1 - Index] = Hex[Value & 0xF];
    Value >>= 4;
  }

  SerialPortWrite ((UINT8 *)Buffer, Digits);
}

STATIC
VOID
RawAcpiName (
  IN CONST CHAR8  *Name,
  IN UINTN        Length
  )
{
  UINTN  Index;
  UINT8  Byte;

  // A corrupt table must not turn this diagnostic into arbitrary raw output.
  if (Length > 16) {
    Length = 16;
  }

  for (Index = 0; Index < Length; ++Index) {
    Byte = (UINT8)Name[Index];
    RawEbsByte (((Byte >= 0x20) && (Byte <= 0x7E)) ? Byte : '?');
  }
}

STATIC
VOID
DumpInstalledAcpiSerialContract (
  VOID
  )
{
  EFI_ACPI_SERIAL_PORT_CONSOLE_REDIRECTION_TABLE  *Spcr;
  EFI_ACPI_DEBUG_PORT_2_DESCRIPTION_TABLE         *Dbg2;
  EFI_ACPI_DBG2_DEBUG_DEVICE_INFORMATION_STRUCT   *Info;
  EFI_ACPI_6_3_GENERIC_ADDRESS_STRUCTURE           *Gas;
  EFI_ACPI_6_3_ROOT_SYSTEM_DESCRIPTION_POINTER     *Rsdp;
  EFI_ACPI_DESCRIPTION_HEADER                      *Xsdt;
  EFI_ACPI_DESCRIPTION_HEADER                      *Table;
  UINTN                                            Offset;
  UINTN                                            InfoOffset;
  UINTN                                            GasOffset;
  UINTN                                            NameOffset;
  BOOLEAN                                          XsdtHasSpcr;
  BOOLEAN                                          XsdtHasDbg2;

  RawAcpiText ("A0\n");

  Spcr = (VOID *)EfiLocateFirstAcpiTable (
                    EFI_ACPI_6_3_SERIAL_PORT_CONSOLE_REDIRECTION_TABLE_SIGNATURE
                    );
  if ((Spcr == NULL) ||
      (Spcr->Header.Length < sizeof (EFI_ACPI_SERIAL_PORT_CONSOLE_REDIRECTION_TABLE)))
  {
    RawAcpiText ("SP=NA\n");
  } else {
    RawAcpiText ("SP=");
    RawAcpiHex (Spcr->BaseAddress.AddressSpaceId, 2);
    RawAcpiText (",");
    RawAcpiHex (Spcr->BaseAddress.RegisterBitWidth, 2);
    RawAcpiText (",");
    RawAcpiHex (Spcr->BaseAddress.RegisterBitOffset, 2);
    RawAcpiText (",");
    RawAcpiHex (Spcr->BaseAddress.AccessSize, 2);
    RawAcpiText (",");
    RawAcpiHex (Spcr->BaseAddress.Address, 16);
    RawAcpiText (",");
    RawAcpiHex (Spcr->InterruptType, 2);
    RawAcpiText (",");
    RawAcpiHex (Spcr->GlobalSystemInterrupt, 8);
    RawAcpiText (",");
    RawAcpiHex (Spcr->BaudRate, 2);
    RawAcpiText ("\n");
  }

  Dbg2 = (VOID *)EfiLocateFirstAcpiTable (
                    EFI_ACPI_6_3_DEBUG_PORT_2_TABLE_SIGNATURE
                    );
  if ((Dbg2 == NULL) ||
      (Dbg2->Header.Length < sizeof (EFI_ACPI_DEBUG_PORT_2_DESCRIPTION_TABLE)) ||
      (Dbg2->NumberDbgDeviceInfo == 0))
  {
    RawAcpiText ("DG=NA\n");
  } else {
    InfoOffset = Dbg2->OffsetDbgDeviceInfo;
    if ((InfoOffset > Dbg2->Header.Length) ||
        (Dbg2->Header.Length - InfoOffset < sizeof (*Info)))
    {
      RawAcpiText ("DG=BAD\n");
    } else {
      Info = (VOID *)((UINT8 *)Dbg2 + InfoOffset);
      GasOffset = InfoOffset + Info->BaseAddressRegisterOffset;
      NameOffset = InfoOffset + Info->NameSpaceStringOffset;
      if ((Info->Length < sizeof (*Info)) ||
          (InfoOffset + Info->Length > Dbg2->Header.Length) ||
          (GasOffset > Dbg2->Header.Length) ||
          (Dbg2->Header.Length - GasOffset < sizeof (*Gas)) ||
          (NameOffset > Dbg2->Header.Length) ||
          (Info->NameSpaceStringLength > Dbg2->Header.Length - NameOffset))
      {
        RawAcpiText ("DG=BAD\n");
      } else {
        Gas = (VOID *)((UINT8 *)Dbg2 + GasOffset);
        RawAcpiText ("DG=");
        RawAcpiHex (Info->PortType, 4);
        RawAcpiText (",");
        RawAcpiHex (Info->PortSubtype, 4);
        RawAcpiText (",");
        RawAcpiHex (Gas->AddressSpaceId, 2);
        RawAcpiText (",");
        RawAcpiHex (Gas->RegisterBitWidth, 2);
        RawAcpiText (",");
        RawAcpiHex (Gas->RegisterBitOffset, 2);
        RawAcpiText (",");
        RawAcpiHex (Gas->AccessSize, 2);
        RawAcpiText (",");
        RawAcpiHex (Gas->Address, 16);
        RawAcpiText (",N=");
        RawAcpiName ((CONST CHAR8 *)Dbg2 + NameOffset, Info->NameSpaceStringLength);
        RawAcpiText ("\n");
      }
    }
  }

  Rsdp = NULL;
  for (Offset = 0; Offset < gST->NumberOfTableEntries; ++Offset) {
    if (CompareGuid (&gST->ConfigurationTable[Offset].VendorGuid, &gEfiAcpi20TableGuid)) {
      Rsdp = gST->ConfigurationTable[Offset].VendorTable;
      break;
    }
  }

  XsdtHasSpcr = FALSE;
  XsdtHasDbg2 = FALSE;
  if ((Rsdp != NULL) && (Rsdp->XsdtAddress != 0)) {
    Xsdt = (VOID *)(UINTN)Rsdp->XsdtAddress;
    if (Xsdt->Length >= sizeof (*Xsdt)) {
      for (Offset = sizeof (*Xsdt);
           Offset + sizeof (UINT64) <= Xsdt->Length;
           Offset += sizeof (UINT64))
      {
        Table = (VOID *)(UINTN)*(UINT64 *)((UINT8 *)Xsdt + Offset);
        if (Table->Signature == EFI_ACPI_6_3_SERIAL_PORT_CONSOLE_REDIRECTION_TABLE_SIGNATURE) {
          XsdtHasSpcr = TRUE;
        } else if (Table->Signature == EFI_ACPI_6_3_DEBUG_PORT_2_TABLE_SIGNATURE) {
          XsdtHasDbg2 = TRUE;
        }
      }
      RawAcpiText ("XR=");
      RawAcpiHex (Rsdp->Revision, 2);
      RawAcpiText (",");
      RawAcpiHex (XsdtHasSpcr, 1);
      RawAcpiText (",");
      RawAcpiHex (XsdtHasDbg2, 1);
      RawAcpiText ("\n");
      return;
    }
  }

  RawAcpiText ("XR=NA\n");
}

STATIC
EFI_STATUS
EFIAPI
AuditLoadImage (
  IN BOOLEAN                    BootPolicy,
  IN EFI_HANDLE                 ParentImageHandle,
  IN EFI_DEVICE_PATH_PROTOCOL   *DevicePath OPTIONAL,
  IN VOID                       *SourceBuffer OPTIONAL,
  IN UINTN                      SourceSize,
  OUT EFI_HANDLE                *ImageHandle
  )
{
  EFI_STATUS                 Status;
  EFI_LOADED_IMAGE_PROTOCOL  *Loaded;

  DEBUG ((DEBUG_ERROR, "IMAGE_AUDIT load enter parent=%p path=%p buffer=%p size=%lx\n", ParentImageHandle, DevicePath, SourceBuffer, SourceSize));
  Status = mAuditOriginalLoadImage (BootPolicy, ParentImageHandle, DevicePath, SourceBuffer, SourceSize, ImageHandle);
  Loaded = NULL;
  if (!EFI_ERROR (Status) && (ImageHandle != NULL)) {
    gBS->HandleProtocol (*ImageHandle, &gEfiLoadedImageProtocolGuid, (VOID **)&Loaded);
  }
  DEBUG ((DEBUG_ERROR, "IMAGE_AUDIT load exit status=%r handle=%p base=%p size=%lx\n", Status, (ImageHandle == NULL) ? NULL : *ImageHandle, (Loaded == NULL) ? NULL : Loaded->ImageBase, (Loaded == NULL) ? 0 : Loaded->ImageSize));
  return Status;
}

STATIC
EFI_STATUS
EFIAPI
AuditStartImage (
  IN EFI_HANDLE  ImageHandle,
  OUT UINTN       *ExitDataSize OPTIONAL,
  OUT CHAR16      **ExitData OPTIONAL
  )
{
  EFI_STATUS  Status;

  DEBUG ((DEBUG_ERROR, "IMAGE_AUDIT start enter handle=%p\n", ImageHandle));
  Status = mAuditOriginalStartImage (ImageHandle, ExitDataSize, ExitData);
  DEBUG ((DEBUG_ERROR, "IMAGE_AUDIT start exit handle=%p status=%r\n", ImageHandle, Status));
  return Status;
}

STATIC
EFI_STATUS
EFIAPI
AuditExitBootServices (
  IN EFI_HANDLE  ImageHandle,
  IN UINTN       MapKey
  )
{
  EFI_STATUS  Status;

  RawEbsByte ('B');
  Status = mAuditOriginalExitBootServices (ImageHandle, MapKey);
  if (!EFI_ERROR (Status)) {
    RawEbsByte ('S');
  } else if (Status == EFI_INVALID_PARAMETER) {
    RawEbsByte ('I');
  } else {
    RawEbsByte ('F');
  }
  return Status;
}

STATIC
VOID
InstallImageAuditHooks (VOID)
{
  if (mAuditOriginalExitBootServices != NULL) return;
  mAuditOriginalExitBootServices = gBS->ExitBootServices;
  mAuditOriginalLoadImage        = gBS->LoadImage;
  mAuditOriginalStartImage       = gBS->StartImage;
  gBS->ExitBootServices = AuditExitBootServices;
  gBS->LoadImage        = AuditLoadImage;
  gBS->StartImage       = AuditStartImage;
  gBS->Hdr.CRC32 = 0;
  gBS->Hdr.CRC32 = CalculateCrc32 (gBS, gBS->Hdr.HeaderSize);
  DEBUG ((DEBUG_ERROR, "IMAGE_AUDIT hooks installed crc=%08x\n", gBS->Hdr.CRC32));
}

STATIC
VOID
DumpWindowsAcpiContract (VOID) {
  EFI_ACPI_6_3_FIXED_ACPI_DESCRIPTION_TABLE *Fadt;
  EFI_ACPI_COMMON_HEADER *Madt;
  EFI_ACPI_COMMON_HEADER *Gtdt;
  EFI_ACPI_6_3_ROOT_SYSTEM_DESCRIPTION_POINTER *Rsdp = NULL;
  EFI_ACPI_DESCRIPTION_HEADER *Xsdt;
  UINTN I, Offset, GiccIndex;
  UINT8 MemoryMapBuffer[4096];
  UINTN MemoryMapSize;
  UINTN MapKey;
  UINTN DescriptorSize;
  UINT32 DescriptorVersion;
  EFI_STATUS Status;
  EFI_MEMORY_DESCRIPTOR *Descriptor;
  UINT64 Target[2] = { 0x10000000, 0x00102000 };

  DumpInstalledAcpiSerialContract ();
  Fadt = (VOID *)EfiLocateFirstAcpiTable (EFI_ACPI_6_3_FIXED_ACPI_DESCRIPTION_TABLE_SIGNATURE);
  Madt = EfiLocateFirstAcpiTable (EFI_ACPI_6_3_MULTIPLE_APIC_DESCRIPTION_TABLE_SIGNATURE);
  Gtdt = EfiLocateFirstAcpiTable (EFI_ACPI_6_3_GENERIC_TIMER_DESCRIPTION_TABLE_SIGNATURE);
  DEBUG ((DEBUG_ERROR, "ACPI_AUDIT FADT=%p flags=%08x armboot=%04x sum=%d\n", Fadt, Fadt ? Fadt->Flags : 0, Fadt ? Fadt->ArmBootArch : 0, Fadt ? AcpiChecksumOk (Fadt, Fadt->Header.Length) : 0));
  DEBUG ((DEBUG_ERROR, "MEM_AUDIT pcd_dram base=%lx size=%lx fd=%lx\n", PcdGet64 (PcdSystemMemoryBase), PcdGet64 (PcdSystemMemorySize), PcdGet64 (PcdFdBaseAddress)));
  MemoryMapSize = sizeof (MemoryMapBuffer);
  Status = gBS->GetMemoryMap (&MemoryMapSize, (EFI_MEMORY_DESCRIPTOR *)MemoryMapBuffer, &MapKey, &DescriptorSize, &DescriptorVersion);
  DEBUG ((DEBUG_ERROR, "MEM_AUDIT map status=%r size=%lx key=%lx dsz=%lx dver=%u\n", Status, MemoryMapSize, MapKey, DescriptorSize, DescriptorVersion));
  if (!EFI_ERROR (Status)) {
    for (Offset = 0; Offset + DescriptorSize <= MemoryMapSize; Offset += DescriptorSize) {
      Descriptor = (EFI_MEMORY_DESCRIPTOR *)(MemoryMapBuffer + Offset);
      DEBUG ((DEBUG_ERROR, "MEM_AUDIT desc[%u] type=%u base=%lx pages=%lx attr=%lx\n", Offset / DescriptorSize, Descriptor->Type, Descriptor->PhysicalStart, Descriptor->NumberOfPages, Descriptor->Attribute));
    }
    for (I = 0; I < ARRAY_SIZE (Target); I++) {
      for (Offset = 0; Offset + DescriptorSize <= MemoryMapSize; Offset += DescriptorSize) {
        Descriptor = (EFI_MEMORY_DESCRIPTOR *)(MemoryMapBuffer + Offset);
        if (Target[I] >= Descriptor->PhysicalStart && Target[I] < Descriptor->PhysicalStart + LShiftU64 (Descriptor->NumberOfPages, EFI_PAGE_SHIFT)) {
          DEBUG ((DEBUG_ERROR, "MEM_AUDIT target=%lx type=%u base=%lx pages=%lx attr=%lx\n", Target[I], Descriptor->Type, Descriptor->PhysicalStart, Descriptor->NumberOfPages, Descriptor->Attribute));
          break;
        }
      }
      if (Offset + DescriptorSize > MemoryMapSize) DEBUG ((DEBUG_ERROR, "MEM_AUDIT target=%lx absent\n", Target[I]));
    }
  }
  DEBUG ((DEBUG_ERROR, "ACPI_AUDIT MADT=%p len=%u sum=%d GTDT=%p len=%u sum=%d\n", Madt, Madt ? Madt->Length : 0, Madt ? AcpiChecksumOk (Madt, Madt->Length) : 0, Gtdt, Gtdt ? Gtdt->Length : 0, Gtdt ? AcpiChecksumOk (Gtdt, Gtdt->Length) : 0));
  for (I = 0; I < gST->NumberOfTableEntries; I++) if (CompareGuid (&gST->ConfigurationTable[I].VendorGuid, &gEfiAcpi20TableGuid)) Rsdp = gST->ConfigurationTable[I].VendorTable;
  if (Rsdp != NULL) {
    Xsdt = (VOID *)(UINTN)Rsdp->XsdtAddress;
    DEBUG ((DEBUG_ERROR, "ACPI_AUDIT RSDP=%p rev=%u sum=%d extsum=%d XSDT=%p len=%u sum=%d\n", Rsdp, Rsdp->Revision, AcpiChecksumOk (Rsdp, 20), AcpiChecksumOk (Rsdp, Rsdp->Length), Xsdt, Xsdt->Length, AcpiChecksumOk (Xsdt, Xsdt->Length)));
    for (Offset = sizeof (*Xsdt); Offset + sizeof (UINT64) <= Xsdt->Length; Offset += sizeof (UINT64)) { EFI_ACPI_DESCRIPTION_HEADER *T = (VOID *)(UINTN)*(UINT64 *)((UINT8 *)Xsdt + Offset); DEBUG ((DEBUG_ERROR, "ACPI_AUDIT XSDT[%u]=%p sig=%08x sum=%d\n", (Offset - sizeof (*Xsdt))/8, T, T->Signature, AcpiChecksumOk (T, T->Length))); }
  }
  GiccIndex = 0;
  if (Madt != NULL) for (Offset = sizeof (EFI_ACPI_6_3_MULTIPLE_APIC_DESCRIPTION_TABLE_HEADER); Offset + 2 <= Madt->Length; Offset += ((UINT8 *)Madt)[Offset + 1]) { UINT8 *E = (UINT8 *)Madt + Offset; if (E[1] < 2) break; if (E[0] == EFI_ACPI_6_3_GIC) { EFI_ACPI_6_3_GIC_STRUCTURE *G = (VOID *)E; DEBUG ((DEBUG_ERROR, "ACPI_AUDIT GICC[%u] uid=%u mpidr=%lx flags=%08x gicr=%lx\n", GiccIndex++, G->AcpiProcessorUid, G->MPIDR, G->Flags, G->GICRBaseAddress)); } else if (E[0] == EFI_ACPI_6_3_GICD) { EFI_ACPI_6_3_GIC_DISTRIBUTOR_STRUCTURE *D = (VOID *)E; DEBUG ((DEBUG_ERROR, "ACPI_AUDIT GICD base=%lx ver=%u\n", D->PhysicalBaseAddress, D->GicVersion)); } else if (E[0] == EFI_ACPI_6_3_GICR) { EFI_ACPI_6_3_GICR_STRUCTURE *R = (VOID *)E; DEBUG ((DEBUG_ERROR, "ACPI_AUDIT GICR base=%lx range=%x\n", R->DiscoveryRangeBaseAddress, R->DiscoveryRangeLength)); } }
  if (Gtdt != NULL) { EFI_ACPI_6_3_GENERIC_TIMER_DESCRIPTION_TABLE *T = (VOID *)Gtdt; DEBUG ((DEBUG_ERROR, "ACPI_AUDIT GTDT secure=%u/%08x ns=%u/%08x virt=%u/%08x hyp=%u/%08x\n", T->SecurePL1TimerGSIV, T->SecurePL1TimerFlags, T->NonSecurePL1TimerGSIV, T->NonSecurePL1TimerFlags, T->VirtualTimerGSIV, T->VirtualTimerFlags, T->NonSecurePL2TimerGSIV, T->NonSecurePL2TimerFlags)); }
}

#define DP_NODE_LEN(Type)  { (UINT8)sizeof (Type), (UINT8)(sizeof (Type) >> 8) }

#pragma pack (1)
typedef struct {
  VENDOR_DEVICE_PATH            SerialDxe;
  UART_DEVICE_PATH              Uart;
  VENDOR_DEFINED_DEVICE_PATH    TermType;
  EFI_DEVICE_PATH_PROTOCOL      End;
} PLATFORM_SERIAL_CONSOLE;
#pragma pack ()

STATIC PLATFORM_SERIAL_CONSOLE  mSerialConsole = {
  //
  // VENDOR_DEVICE_PATH SerialDxe
  //
  {
    { HARDWARE_DEVICE_PATH,  HW_VENDOR_DP, DP_NODE_LEN (VENDOR_DEVICE_PATH) },
    EDKII_SERIAL_PORT_LIB_VENDOR_GUID
  },

  //
  // UART_DEVICE_PATH Uart
  //
  {
    { MESSAGING_DEVICE_PATH, MSG_UART_DP,  DP_NODE_LEN (UART_DEVICE_PATH)   },
    0,                                      // Reserved
    FixedPcdGet64 (PcdUartDefaultBaudRate), // BaudRate
    FixedPcdGet8 (PcdUartDefaultDataBits),  // DataBits
    FixedPcdGet8 (PcdUartDefaultParity),    // Parity
    FixedPcdGet8 (PcdUartDefaultStopBits)   // StopBits
  },

  //
  // VENDOR_DEFINED_DEVICE_PATH TermType
  //
  {
    {
      MESSAGING_DEVICE_PATH, MSG_VENDOR_DP,
      DP_NODE_LEN (VENDOR_DEFINED_DEVICE_PATH)
    }
    //
    // Guid to be filled in dynamically
    //
  },

  //
  // EFI_DEVICE_PATH_PROTOCOL End
  //
  {
    END_DEVICE_PATH_TYPE, END_ENTIRE_DEVICE_PATH_SUBTYPE,
    DP_NODE_LEN (EFI_DEVICE_PATH_PROTOCOL)
  }
};

#pragma pack (1)
typedef struct {
  USB_CLASS_DEVICE_PATH       Keyboard;
  EFI_DEVICE_PATH_PROTOCOL    End;
} PLATFORM_USB_KEYBOARD;
#pragma pack ()

STATIC PLATFORM_USB_KEYBOARD  mUsbKeyboard = {
  //
  // USB_CLASS_DEVICE_PATH Keyboard
  //
  {
    {
      MESSAGING_DEVICE_PATH, MSG_USB_CLASS_DP,
      DP_NODE_LEN (USB_CLASS_DEVICE_PATH)
    },
    0xFFFF, // VendorId: any
    0xFFFF, // ProductId: any
    3,      // DeviceClass: HID
    1,      // DeviceSubClass: boot
    1       // DeviceProtocol: keyboard
  },

  //
  // EFI_DEVICE_PATH_PROTOCOL End
  //
  {
    END_DEVICE_PATH_TYPE, END_ENTIRE_DEVICE_PATH_SUBTYPE,
    DP_NODE_LEN (EFI_DEVICE_PATH_PROTOCOL)
  }
};

//
// The AVF test VM deliberately has no writable UEFI variable store.  This is
// a one-shot development path, not a replacement for normal BDS policy: find
// the first filesystem which really contains the standard removable-media
// loader and start it with a complete device path.
//
STATIC
EFI_STATUS
AvfConnectBootMediaChildren (
  VOID
  )
{
  EFI_STATUS  Status;
  EFI_HANDLE  *Handles;
  UINTN       HandleCount;
  UINTN       Index;

  Handles = NULL;
  Status = gBS->LocateHandleBuffer (
                  ByProtocol,
                  &gEfiBlockIoProtocolGuid,
                  NULL,
                  &HandleCount,
                  &Handles
                  );
  Print (L"AVF_BDS_BLOCK_SCAN status=%r count=%u\n", Status, HandleCount);
  if (EFI_ERROR (Status)) {
    return Status;
  }

  for (Index = 0; Index < HandleCount; ++Index) {
    Status = gBS->ConnectController (Handles[Index], NULL, NULL, FALSE);
    Print (L"AVF_BDS_CONNECT_BLOCK[%u]=%r\n", Index, Status);
  }

  FreePool (Handles);
  return EFI_SUCCESS;
}

STATIC
EFI_STATUS
AvfConnectVirtioBlockControllers (
  VOID
  )
{
  EFI_STATUS           Status;
  EFI_HANDLE           *Handles;
  UINTN                HandleCount;
  UINTN                Index;
  EFI_PCI_IO_PROTOCOL  *PciIo;
  UINT32               Id;

  Handles = NULL;
  Status = gBS->LocateHandleBuffer (
                  ByProtocol,
                  &gEfiPciIoProtocolGuid,
                  NULL,
                  &HandleCount,
                  &Handles
                  );
  Print (L"AVF_BDS_PCI_SCAN status=%r count=%u\n", Status, HandleCount);
  if (EFI_ERROR (Status)) {
    return Status;
  }

  for (Index = 0; Index < HandleCount; ++Index) {
    Status = gBS->HandleProtocol (
                    Handles[Index],
                    &gEfiPciIoProtocolGuid,
                    (VOID **)&PciIo
                    );
    if (EFI_ERROR (Status)) {
      continue;
    }
    Status = PciIo->Pci.Read (PciIo, EfiPciIoWidthUint32, 0, 1, &Id);
    if (!EFI_ERROR (Status) && Id == 0x10421AF4) {
      Status = gBS->ConnectController (Handles[Index], NULL, NULL, FALSE);
      Print (L"AVF_BDS_CONNECT_VBLK[%u]=%r\n", Index, Status);
      break;
    }
  }

  FreePool (Handles);
  return EFI_SUCCESS;
}

STATIC
EFI_STATUS
AvfBootRemovableMedia (
  VOID
  )
{
  EFI_STATUS                        Status;
  EFI_HANDLE                        *Handles;
  UINTN                             HandleCount;
  UINTN                             Index;
  EFI_SIMPLE_FILE_SYSTEM_PROTOCOL   *SimpleFs;
  EFI_FILE_PROTOCOL                 *Root;
  EFI_FILE_PROTOCOL                 *File;
  EFI_DEVICE_PATH_PROTOCOL          *Path;
  EFI_BOOT_MANAGER_LOAD_OPTION      Option;

  Handles = NULL;
  Status = gBS->LocateHandleBuffer (
                  ByProtocol,
                  &gEfiSimpleFileSystemProtocolGuid,
                  NULL,
                  &HandleCount,
                  &Handles
                  );
  Print (L"AVF_BDS_FS_SCAN status=%r count=%u\n", Status, HandleCount);
  if (EFI_ERROR (Status)) {
    return Status;
  }

  for (Index = 0; Index < HandleCount; ++Index) {
    Status = gBS->HandleProtocol (
                    Handles[Index],
                    &gEfiSimpleFileSystemProtocolGuid,
                    (VOID **)&SimpleFs
                    );
    if (EFI_ERROR (Status)) {
      continue;
    }

    Status = SimpleFs->OpenVolume (SimpleFs, &Root);
    if (EFI_ERROR (Status)) {
      Print (L"AVF_BDS_FS[%u]_OPEN_VOLUME=%r\n", Index, Status);
      continue;
    }
    Status = Root->Open (
                     Root,
                     &File,
                     EFI_REMOVABLE_MEDIA_FILE_NAME,
                     EFI_FILE_MODE_READ,
                     0
                     );
    Root->Close (Root);
    if (EFI_ERROR (Status)) {
      Print (L"AVF_BDS_FS[%u]_NO_BOOTAA64=%r\n", Index, Status);
      continue;
    }
    File->Close (File);

    Path = FileDevicePath (Handles[Index], EFI_REMOVABLE_MEDIA_FILE_NAME);
    if (Path == NULL) {
      Status = EFI_OUT_OF_RESOURCES;
      break;
    }
    Status = EfiBootManagerInitializeLoadOption (
               &Option,
               LoadOptionNumberUnassigned,
               LoadOptionTypeBoot,
               LOAD_OPTION_ACTIVE,
               L"AVF one-shot Windows boot",
               Path,
               NULL,
               0
               );
    FreePool (Path);
    if (!EFI_ERROR (Status)) {
      DumpWindowsAcpiContract ();
      InstallImageAuditHooks ();
      Print (L"AVF_BDS_START_IMAGE \\EFI\\BOOT\\BOOTAA64.EFI fs=%u\n", Index);
      EfiBootManagerBoot (&Option);
      Print (L"AVF_BDS_START_IMAGE_RETURN status=%r\n", Option.Status);
      Status = Option.Status;
      EfiBootManagerFreeLoadOption (&Option);
    }
    break;
  }

  FreePool (Handles);
  return Status;
}

/**
  Poll the existing serial SimpleTextIn provider for a short product-facing
  input window.  The AVF no-varstore path directly starts removable media, so
  it otherwise bypasses the generic BDS hotkey wait loop.  ESC has one visible
  result only: a captured GOP confirmation frame.  The normal one-shot boot
  then continues unchanged.
**/
STATIC
BOOLEAN
AvfWaitForSerialEscape (
  IN EFI_GRAPHICS_OUTPUT_PROTOCOL  *GraphicsOutput
  )
{
  EFI_GRAPHICS_OUTPUT_BLT_PIXEL_UNION  Black;
  EFI_GRAPHICS_OUTPUT_BLT_PIXEL_UNION  White;
  EFI_INPUT_KEY                        Key;
  EFI_STATUS                           Status;
  UINTN                                Tick;

  // Console output can reach the host after a bounded transport delay. Keep
  // this diagnostic-only window open long enough for its opening marker to
  // trigger the one-byte host-to-guest reply on the same ttyS0 endpoint.
  Print (L"AVF_UEFI_INPUT_WINDOW seconds=30\\n");
  for (Tick = 0; Tick < 300; ++Tick) {
    Status = gST->ConIn->ReadKeyStroke (gST->ConIn, &Key);
    if (!EFI_ERROR (Status) && Key.ScanCode == SCAN_ESC) {
      Print (L"AVF_UEFI_ESC_RECEIVED\\n");
      if (GraphicsOutput != NULL) {
        Black.Raw = 0x00000000;
        White.Raw = 0x00FFFFFF;
        Status = BootLogoUpdateProgress (
                   White.Pixel,
                   Black.Pixel,
                   L"Input received",
                   White.Pixel,
                   100,
                   0
                   );
        Print (L"AVF_UEFI_ESC_DRAW status=%r\\n", Status);
        Status = AvfEmitGopKeyframe (
                   GraphicsOutput,
                   6,
                   (GraphicsOutput->Mode->Info->HorizontalResolution - AVF_FRAME_WIDTH) / 2,
                   GraphicsOutput->Mode->Info->VerticalResolution - AVF_FRAME_HEIGHT
                   );
        Print (L"AVF_UEFI_ESC_FRAME status=%r\\n", Status);
      }
      gBS->Stall (1500000);
      return TRUE;
    }
    gBS->Stall (100000);
  }

  Print (L"AVF_UEFI_INPUT_TIMEOUT\\n");
  return FALSE;
}

STATIC
VOID
AvfRunPostEbsP1Probe (
  VOID
  )
{
  // This diagnostic replaces the Windows handoff for one disposable run.
  // Its EBS call is still observed through the proven B/S wrapper.
  Print (L"AVF_POST_EBS_P1_START\n");
  InstallImageAuditHooks ();
  PlatformBootFvBootOption (
    &mAvfPostEbsP1ProbeFileGuid,
    L"AVF post-EBS P1 GIC/timer probe"
    );

  // A clean probe calls ResetSystem. Never fall through to Windows if it
  // instead returns before a successful reset.
  Print (L"AVF_POST_EBS_P1_RETURN\n");
  CpuDeadLoop ();
}

/**
  Check if the handle satisfies a particular condition.

  @param[in] Handle      The handle to check.
  @param[in] ReportText  A caller-allocated string passed in for reporting
                         purposes. It must never be NULL.

  @retval TRUE   The condition is satisfied.
  @retval FALSE  Otherwise. This includes the case when the condition could not
                 be fully evaluated due to an error.
**/
typedef
BOOLEAN
(EFIAPI *FILTER_FUNCTION)(
  IN EFI_HANDLE   Handle,
  IN CONST CHAR16 *ReportText
  );

/**
  Process a handle.

  @param[in] Handle      The handle to process.
  @param[in] ReportText  A caller-allocated string passed in for reporting
                         purposes. It must never be NULL.
**/
typedef
VOID
(EFIAPI *CALLBACK_FUNCTION)(
  IN EFI_HANDLE   Handle,
  IN CONST CHAR16 *ReportText
  );

/**
  Locate all handles that carry the specified protocol, filter them with a
  callback function, and pass each handle that passes the filter to another
  callback.

  @param[in] ProtocolGuid  The protocol to look for.

  @param[in] Filter        The filter function to pass each handle to. If this
                           parameter is NULL, then all handles are processed.

  @param[in] Process       The callback function to pass each handle to that
                           clears the filter.
**/
STATIC
VOID
FilterAndProcess (
  IN EFI_GUID           *ProtocolGuid,
  IN FILTER_FUNCTION    Filter         OPTIONAL,
  IN CALLBACK_FUNCTION  Process
  )
{
  EFI_STATUS  Status;
  EFI_HANDLE  *Handles;
  UINTN       NoHandles;
  UINTN       Idx;

  Status = gBS->LocateHandleBuffer (
                  ByProtocol,
                  ProtocolGuid,
                  NULL /* SearchKey */,
                  &NoHandles,
                  &Handles
                  );
  if (EFI_ERROR (Status)) {
    //
    // This is not an error, just an informative condition.
    //
    DEBUG ((
      DEBUG_VERBOSE,
      "%a: %g: %r\n",
      __func__,
      ProtocolGuid,
      Status
      ));
    return;
  }

  ASSERT (NoHandles > 0);
  for (Idx = 0; Idx < NoHandles; ++Idx) {
    CHAR16         *DevicePathText;
    STATIC CHAR16  Fallback[] = L"<device path unavailable>";

    //
    // The ConvertDevicePathToText() function handles NULL input transparently.
    //
    DevicePathText = ConvertDevicePathToText (
                       DevicePathFromHandle (Handles[Idx]),
                       FALSE, // DisplayOnly
                       FALSE  // AllowShortcuts
                       );
    if (DevicePathText == NULL) {
      DevicePathText = Fallback;
    }

    if ((Filter == NULL) || Filter (Handles[Idx], DevicePathText)) {
      Process (Handles[Idx], DevicePathText);
    }

    if (DevicePathText != Fallback) {
      FreePool (DevicePathText);
    }
  }

  gBS->FreePool (Handles);
}

/**
  This FILTER_FUNCTION checks if a handle corresponds to a PCI display device.
**/
STATIC
BOOLEAN
EFIAPI
IsPciDisplay (
  IN EFI_HANDLE    Handle,
  IN CONST CHAR16  *ReportText
  )
{
  EFI_STATUS           Status;
  EFI_PCI_IO_PROTOCOL  *PciIo;
  PCI_TYPE00           Pci;

  Status = gBS->HandleProtocol (
                  Handle,
                  &gEfiPciIoProtocolGuid,
                  (VOID **)&PciIo
                  );
  if (EFI_ERROR (Status)) {
    //
    // This is not an error worth reporting.
    //
    return FALSE;
  }

  Status = PciIo->Pci.Read (
                        PciIo,
                        EfiPciIoWidthUint32,
                        0 /* Offset */,
                        sizeof Pci / sizeof (UINT32),
                        &Pci
                        );
  if (EFI_ERROR (Status)) {
    DEBUG ((DEBUG_ERROR, "%a: %s: %r\n", __func__, ReportText, Status));
    return FALSE;
  }

  return IS_PCI_DISPLAY (&Pci);
}

/**
  This FILTER_FUNCTION checks if a handle corresponds to a non-discoverable
  USB host controller.
**/
STATIC
BOOLEAN
EFIAPI
IsUsbHost (
  IN EFI_HANDLE    Handle,
  IN CONST CHAR16  *ReportText
  )
{
  NON_DISCOVERABLE_DEVICE  *Device;
  EFI_STATUS               Status;

  Status = gBS->HandleProtocol (
                  Handle,
                  &gEdkiiNonDiscoverableDeviceProtocolGuid,
                  (VOID **)&Device
                  );
  if (EFI_ERROR (Status)) {
    return FALSE;
  }

  if (CompareGuid (Device->Type, &gEdkiiNonDiscoverableUhciDeviceGuid) ||
      CompareGuid (Device->Type, &gEdkiiNonDiscoverableEhciDeviceGuid) ||
      CompareGuid (Device->Type, &gEdkiiNonDiscoverableXhciDeviceGuid))
  {
    return TRUE;
  }

  return FALSE;
}

/**
  This CALLBACK_FUNCTION attempts to connect a handle non-recursively, asking
  the matching driver to produce all first-level child handles.
**/
STATIC
VOID
EFIAPI
Connect (
  IN EFI_HANDLE    Handle,
  IN CONST CHAR16  *ReportText
  )
{
  EFI_STATUS  Status;

  Status = gBS->ConnectController (
                  Handle, // ControllerHandle
                  NULL,   // DriverImageHandle
                  NULL,   // RemainingDevicePath -- produce all children
                  FALSE   // Recursive
                  );
  DEBUG ((
    EFI_ERROR (Status) ? DEBUG_ERROR : DEBUG_VERBOSE,
    "%a: %s: %r\n",
    __func__,
    ReportText,
    Status
    ));
}

/**
  This CALLBACK_FUNCTION retrieves the EFI_DEVICE_PATH_PROTOCOL from the
  handle, and adds it to ConOut and ErrOut.
**/
STATIC
VOID
EFIAPI
AddOutput (
  IN EFI_HANDLE    Handle,
  IN CONST CHAR16  *ReportText
  )
{
  EFI_STATUS                Status;
  EFI_DEVICE_PATH_PROTOCOL  *DevicePath;

  DevicePath = DevicePathFromHandle (Handle);
  if (DevicePath == NULL) {
    DEBUG ((
      DEBUG_ERROR,
      "%a: %s: handle %p: device path not found\n",
      __func__,
      ReportText,
      Handle
      ));
    return;
  }

  Status = EfiBootManagerUpdateConsoleVariable (ConOut, DevicePath, NULL);
  if (EFI_ERROR (Status)) {
    DEBUG ((
      DEBUG_ERROR,
      "%a: %s: adding to ConOut: %r\n",
      __func__,
      ReportText,
      Status
      ));
    return;
  }

  Status = EfiBootManagerUpdateConsoleVariable (ErrOut, DevicePath, NULL);
  if (EFI_ERROR (Status)) {
    DEBUG ((
      DEBUG_ERROR,
      "%a: %s: adding to ErrOut: %r\n",
      __func__,
      ReportText,
      Status
      ));
    return;
  }

  DEBUG ((
    DEBUG_VERBOSE,
    "%a: %s: added to ConOut and ErrOut\n",
    __func__,
    ReportText
    ));
}

STATIC
VOID
PlatformRegisterFvBootOption (
  CONST EFI_GUID  *FileGuid,
  CHAR16          *Description,
  UINT32          Attributes,
  EFI_INPUT_KEY   *Key
  )
{
  EFI_STATUS                         Status;
  INTN                               OptionIndex;
  EFI_BOOT_MANAGER_LOAD_OPTION       NewOption;
  EFI_BOOT_MANAGER_LOAD_OPTION       *BootOptions;
  UINTN                              BootOptionCount;
  MEDIA_FW_VOL_FILEPATH_DEVICE_PATH  FileNode;
  EFI_LOADED_IMAGE_PROTOCOL          *LoadedImage;
  EFI_DEVICE_PATH_PROTOCOL           *DevicePath;

  Status = gBS->HandleProtocol (
                  gImageHandle,
                  &gEfiLoadedImageProtocolGuid,
                  (VOID **)&LoadedImage
                  );
  ASSERT_EFI_ERROR (Status);

  EfiInitializeFwVolDevicepathNode (&FileNode, FileGuid);
  DevicePath = DevicePathFromHandle (LoadedImage->DeviceHandle);
  ASSERT (DevicePath != NULL);
  DevicePath = AppendDevicePathNode (
                 DevicePath,
                 (EFI_DEVICE_PATH_PROTOCOL *)&FileNode
                 );
  ASSERT (DevicePath != NULL);

  Status = EfiBootManagerInitializeLoadOption (
             &NewOption,
             LoadOptionNumberUnassigned,
             LoadOptionTypeBoot,
             Attributes,
             Description,
             DevicePath,
             NULL,
             0
             );
  ASSERT_EFI_ERROR (Status);
  FreePool (DevicePath);

  BootOptions = EfiBootManagerGetLoadOptions (
                  &BootOptionCount,
                  LoadOptionTypeBoot
                  );

  OptionIndex = EfiBootManagerFindLoadOption (
                  &NewOption,
                  BootOptions,
                  BootOptionCount
                  );

  if (OptionIndex == -1) {
    Status = EfiBootManagerAddLoadOptionVariable (&NewOption, MAX_UINTN);
    ASSERT_EFI_ERROR (Status);
    Status = EfiBootManagerAddKeyOptionVariable (
               NULL,
               (UINT16)NewOption.OptionNumber,
               0,
               Key,
               NULL
               );
    ASSERT (Status == EFI_SUCCESS || Status == EFI_ALREADY_STARTED);
  }

  EfiBootManagerFreeLoadOption (&NewOption);
  EfiBootManagerFreeLoadOptions (BootOptions, BootOptionCount);
}

/** Boot a Fv Boot Option.

  This function is useful for booting the UEFI Shell as it is loaded
  as a non active boot option.

  @param[in] FileGuid      The File GUID.
  @param[in] Description   String describing the Boot Option.

**/
STATIC
VOID
PlatformBootFvBootOption (
  IN  CONST EFI_GUID  *FileGuid,
  IN  CHAR16          *Description
  )
{
  EFI_STATUS                         Status;
  EFI_BOOT_MANAGER_LOAD_OPTION       NewOption;
  MEDIA_FW_VOL_FILEPATH_DEVICE_PATH  FileNode;
  EFI_LOADED_IMAGE_PROTOCOL          *LoadedImage;
  EFI_DEVICE_PATH_PROTOCOL           *DevicePath;

  Status = gBS->HandleProtocol (
                  gImageHandle,
                  &gEfiLoadedImageProtocolGuid,
                  (VOID **)&LoadedImage
                  );
  ASSERT_EFI_ERROR (Status);

  //
  // The UEFI Shell was registered in PlatformRegisterFvBootOption ()
  // previously, thus it must still be available in this FV.
  //
  EfiInitializeFwVolDevicepathNode (&FileNode, FileGuid);
  DevicePath = DevicePathFromHandle (LoadedImage->DeviceHandle);
  ASSERT (DevicePath != NULL);
  DevicePath = AppendDevicePathNode (
                 DevicePath,
                 (EFI_DEVICE_PATH_PROTOCOL *)&FileNode
                 );
  ASSERT (DevicePath != NULL);

  Status = EfiBootManagerInitializeLoadOption (
             &NewOption,
             LoadOptionNumberUnassigned,
             LoadOptionTypeBoot,
             LOAD_OPTION_ACTIVE,
             Description,
             DevicePath,
             NULL,
             0
             );
  ASSERT_EFI_ERROR (Status);
  FreePool (DevicePath);

  EfiBootManagerBoot (&NewOption);
}

STATIC
VOID
GetPlatformOptions (
  VOID
  )
{
  EFI_STATUS                      Status;
  EFI_BOOT_MANAGER_LOAD_OPTION    *CurrentBootOptions;
  EFI_BOOT_MANAGER_LOAD_OPTION    *BootOptions;
  EFI_INPUT_KEY                   *BootKeys;
  PLATFORM_BOOT_MANAGER_PROTOCOL  *PlatformBootManager;
  UINTN                           CurrentBootOptionCount;
  UINTN                           Index;
  UINTN                           BootCount;

  Status = gBS->LocateProtocol (
                  &gPlatformBootManagerProtocolGuid,
                  NULL,
                  (VOID **)&PlatformBootManager
                  );
  if (EFI_ERROR (Status)) {
    return;
  }

  Status = PlatformBootManager->GetPlatformBootOptionsAndKeys (
                                  &BootCount,
                                  &BootOptions,
                                  &BootKeys
                                  );
  if (EFI_ERROR (Status)) {
    return;
  }

  //
  // Fetch the existent boot options. If there are none, CurrentBootCount
  // will be zeroed.
  //
  CurrentBootOptions = EfiBootManagerGetLoadOptions (
                         &CurrentBootOptionCount,
                         LoadOptionTypeBoot
                         );
  //
  // Process the platform boot options.
  //
  for (Index = 0; Index < BootCount; Index++) {
    INTN   Match;
    UINTN  BootOptionNumber;

    //
    // If there are any preexistent boot options, and the subject platform boot
    // option is already among them, then don't try to add it. Just get its
    // assigned boot option number so we can associate a hotkey with it. Note
    // that EfiBootManagerFindLoadOption() deals fine with (CurrentBootOptions
    // == NULL) if (CurrentBootCount == 0).
    //
    Match = EfiBootManagerFindLoadOption (
              &BootOptions[Index],
              CurrentBootOptions,
              CurrentBootOptionCount
              );
    if (Match >= 0) {
      BootOptionNumber = CurrentBootOptions[Match].OptionNumber;
    } else {
      //
      // Add the platform boot options as a new one, at the end of the boot
      // order. Note that if the platform provided this boot option with an
      // unassigned option number, then the below function call will assign a
      // number.
      //
      Status = EfiBootManagerAddLoadOptionVariable (
                 &BootOptions[Index],
                 MAX_UINTN
                 );
      if (EFI_ERROR (Status)) {
        DEBUG ((
          DEBUG_ERROR,
          "%a: failed to register \"%s\": %r\n",
          __func__,
          BootOptions[Index].Description,
          Status
          ));
        continue;
      }

      BootOptionNumber = BootOptions[Index].OptionNumber;
    }

    //
    // Register a hotkey with the boot option, if requested.
    //
    if (BootKeys[Index].UnicodeChar == L'\0') {
      continue;
    }

    Status = EfiBootManagerAddKeyOptionVariable (
               NULL,
               BootOptionNumber,
               0,
               &BootKeys[Index],
               NULL
               );
    if (EFI_ERROR (Status)) {
      DEBUG ((
        DEBUG_ERROR,
        "%a: failed to register hotkey for \"%s\": %r\n",
        __func__,
        BootOptions[Index].Description,
        Status
        ));
    }
  }

  EfiBootManagerFreeLoadOptions (CurrentBootOptions, CurrentBootOptionCount);
  EfiBootManagerFreeLoadOptions (BootOptions, BootCount);
  FreePool (BootKeys);
}

STATIC
VOID
PlatformRegisterOptionsAndKeys (
  VOID
  )
{
  EFI_STATUS                    Status;
  EFI_INPUT_KEY                 Enter;
  EFI_INPUT_KEY                 F2;
  EFI_INPUT_KEY                 Esc;
  EFI_BOOT_MANAGER_LOAD_OPTION  BootOption;

  GetPlatformOptions ();

  //
  // Register ENTER as CONTINUE key
  //
  Enter.ScanCode    = SCAN_NULL;
  Enter.UnicodeChar = CHAR_CARRIAGE_RETURN;
  Status            = EfiBootManagerRegisterContinueKeyOption (0, &Enter, NULL);
  ASSERT_EFI_ERROR (Status);

  //
  // Map F2 and ESC to Boot Manager Menu
  //
  F2.ScanCode     = SCAN_F2;
  F2.UnicodeChar  = CHAR_NULL;
  Esc.ScanCode    = SCAN_ESC;
  Esc.UnicodeChar = CHAR_NULL;
  Status          = EfiBootManagerGetBootManagerMenu (&BootOption);
  ASSERT_EFI_ERROR (Status);
  Status = EfiBootManagerAddKeyOptionVariable (
             NULL,
             (UINT16)BootOption.OptionNumber,
             0,
             &F2,
             NULL
             );
  ASSERT (Status == EFI_SUCCESS || Status == EFI_ALREADY_STARTED);
  Status = EfiBootManagerAddKeyOptionVariable (
             NULL,
             (UINT16)BootOption.OptionNumber,
             0,
             &Esc,
             NULL
             );
  ASSERT (Status == EFI_SUCCESS || Status == EFI_ALREADY_STARTED);
}

//
// BDS Platform Functions
//

/**
  Do the platform init, can be customized by OEM/IBV
  Possible things that can be done in PlatformBootManagerBeforeConsole:
  > Update console variable: 1. include hot-plug devices;
  >                          2. Clear ConIn and add SOL for AMT
  > Register new Driver#### or Boot####
  > Register new Key####: e.g.: F12
  > Signal ReadyToLock event
  > Authentication action: 1. connect Auth devices;
  >                        2. Identify auto logon user.
**/
VOID
EFIAPI
PlatformBootManagerBeforeConsole (
  VOID
  )
{
  //
  // Signal EndOfDxe PI Event
  //
  EfiEventGroupSignal (&gEfiEndOfDxeEventGroupGuid);

  //
  // Dispatch deferred images after EndOfDxe event.
  //
  EfiBootManagerDispatchDeferredImages ();

  //
  // Locate the PCI root bridges and make the PCI bus driver connect each,
  // non-recursively. This will produce a number of child handles with PciIo on
  // them.
  //
  FilterAndProcess (&gEfiPciRootBridgeIoProtocolGuid, NULL, Connect);

  //
  // Find all display class PCI devices (using the handles from the previous
  // step), and connect them non-recursively. This should produce a number of
  // child handles with GOPs on them.
  //
  FilterAndProcess (&gEfiPciIoProtocolGuid, IsPciDisplay, Connect);

  //
  // Now add the device path of all handles with GOP on them to ConOut and
  // ErrOut.
  //
  FilterAndProcess (&gEfiGraphicsOutputProtocolGuid, NULL, AddOutput);

  //
  // The core BDS code connects short-form USB device paths by explicitly
  // looking for handles with PCI I/O installed, and checking the PCI class
  // code whether it matches the one for a USB host controller. This means
  // non-discoverable USB host controllers need to have the non-discoverable
  // PCI driver attached first.
  //
  FilterAndProcess (&gEdkiiNonDiscoverableDeviceProtocolGuid, IsUsbHost, Connect);

  //
  // Add the hardcoded short-form USB keyboard device path to ConIn.
  //
  EfiBootManagerUpdateConsoleVariable (
    ConIn,
    (EFI_DEVICE_PATH_PROTOCOL *)&mUsbKeyboard,
    NULL
    );

  //
  // Add the hardcoded serial console device path to ConIn, ConOut, ErrOut.
  //
  STATIC_ASSERT (
    FixedPcdGet8 (PcdDefaultTerminalType) == 4,
    "PcdDefaultTerminalType must be TTYTERM"
    );
  STATIC_ASSERT (
    FixedPcdGet8 (PcdUartDefaultParity) != 0,
    "PcdUartDefaultParity must be set to an actual value, not 'default'"
    );
  STATIC_ASSERT (
    FixedPcdGet8 (PcdUartDefaultStopBits) != 0,
    "PcdUartDefaultStopBits must be set to an actual value, not 'default'"
    );

  CopyGuid (&mSerialConsole.TermType.Guid, &gEfiTtyTermGuid);

  EfiBootManagerUpdateConsoleVariable (
    ConIn,
    (EFI_DEVICE_PATH_PROTOCOL *)&mSerialConsole,
    NULL
    );
  EfiBootManagerUpdateConsoleVariable (
    ConOut,
    (EFI_DEVICE_PATH_PROTOCOL *)&mSerialConsole,
    NULL
    );
  EfiBootManagerUpdateConsoleVariable (
    ErrOut,
    (EFI_DEVICE_PATH_PROTOCOL *)&mSerialConsole,
    NULL
    );

  //
  // Register platform-specific boot options and keyboard shortcuts.
  //
  PlatformRegisterOptionsAndKeys ();
}

STATIC
VOID
HandleCapsules (
  VOID
  )
{
  ESRT_MANAGEMENT_PROTOCOL  *EsrtManagement;
  EFI_PEI_HOB_POINTERS      HobPointer;
  EFI_CAPSULE_HEADER        *CapsuleHeader;
  BOOLEAN                   NeedReset;
  EFI_STATUS                Status;

  DEBUG ((DEBUG_INFO, "%a: processing capsules ...\n", __func__));

  Status = gBS->LocateProtocol (
                  &gEsrtManagementProtocolGuid,
                  NULL,
                  (VOID **)&EsrtManagement
                  );
  if (!EFI_ERROR (Status)) {
    EsrtManagement->SyncEsrtFmp ();
  }

  //
  // Find all capsule images from hob
  //
  HobPointer.Raw = GetHobList ();
  NeedReset      = FALSE;
  while ((HobPointer.Raw = GetNextHob (
                             EFI_HOB_TYPE_UEFI_CAPSULE,
                             HobPointer.Raw
                             )) != NULL)
  {
    CapsuleHeader = (VOID *)(UINTN)HobPointer.Capsule->BaseAddress;

    Status = ProcessCapsuleImage (CapsuleHeader);
    if (EFI_ERROR (Status)) {
      DEBUG ((
        DEBUG_ERROR,
        "%a: failed to process capsule %p - %r\n",
        __func__,
        CapsuleHeader,
        Status
        ));
      return;
    }

    NeedReset      = TRUE;
    HobPointer.Raw = GET_NEXT_HOB (HobPointer);
  }

  if (NeedReset) {
    DEBUG ((
      DEBUG_WARN,
      "%a: capsule update successful, resetting ...\n",
      __func__
      ));

    gRT->ResetSystem (EfiResetCold, EFI_SUCCESS, 0, NULL);
    CpuDeadLoop ();
  }
}

#define VERSION_STRING_PREFIX  L"Tianocore/EDK2 firmware version "

/**
  This functions checks the value of BootDiscoverPolicy variable and
  connect devices of class specified by that variable. Then it refreshes
  Boot order for newly discovered boot device.

  @retval  EFI_SUCCESS  Devices connected successfully or connection
                        not required.
  @retval  others       Return values from GetVariable(), LocateProtocol()
                        and ConnectDeviceClass().
**/
STATIC
EFI_STATUS
BootDiscoveryPolicyHandler (
  VOID
  )
{
  EFI_STATUS                        Status;
  UINT32                            DiscoveryPolicy;
  UINT32                            DiscoveryPolicyOld;
  UINTN                             Size;
  EFI_BOOT_MANAGER_POLICY_PROTOCOL  *BMPolicy;
  EFI_GUID                          *Class;

  Size   = sizeof (DiscoveryPolicy);
  Status = gRT->GetVariable (
                  BOOT_DISCOVERY_POLICY_VAR,
                  &gBootDiscoveryPolicyMgrFormsetGuid,
                  NULL,
                  &Size,
                  &DiscoveryPolicy
                  );
  if (Status == EFI_NOT_FOUND) {
    DiscoveryPolicy = PcdGet32 (PcdBootDiscoveryPolicy);
    Status          = PcdSet32S (PcdBootDiscoveryPolicy, DiscoveryPolicy);
    if (Status == EFI_NOT_FOUND) {
      return EFI_SUCCESS;
    } else if (EFI_ERROR (Status)) {
      return Status;
    }
  } else if (EFI_ERROR (Status)) {
    return Status;
  }

  if (DiscoveryPolicy == BDP_CONNECT_MINIMAL) {
    return EFI_SUCCESS;
  }

  switch (DiscoveryPolicy) {
    case BDP_CONNECT_NET:
      Class = &gEfiBootManagerPolicyNetworkGuid;
      break;
    case BDP_CONNECT_ALL:
      Class = &gEfiBootManagerPolicyConnectAllGuid;
      break;
    default:
      DEBUG ((
        DEBUG_INFO,
        "%a - Unexpected DiscoveryPolicy (0x%x). Run Minimal Discovery Policy\n",
        __func__,
        DiscoveryPolicy
        ));
      return EFI_SUCCESS;
  }

  Status = gBS->LocateProtocol (
                  &gEfiBootManagerPolicyProtocolGuid,
                  NULL,
                  (VOID **)&BMPolicy
                  );
  if (EFI_ERROR (Status)) {
    DEBUG ((
      DEBUG_INFO,
      "%a - Failed to locate gEfiBootManagerPolicyProtocolGuid."
      "Driver connect will be skipped.\n",
      __func__
      ));
    return Status;
  }

  Status = BMPolicy->ConnectDeviceClass (BMPolicy, Class);
  if (EFI_ERROR (Status)) {
    DEBUG ((DEBUG_ERROR, "%a - ConnectDeviceClass returns - %r\n", __func__, Status));
    return Status;
  }

  //
  // Refresh Boot Options if Boot Discovery Policy has been changed
  //
  Size   = sizeof (DiscoveryPolicyOld);
  Status = gRT->GetVariable (
                  BOOT_DISCOVERY_POLICY_OLD_VAR,
                  &gBootDiscoveryPolicyMgrFormsetGuid,
                  NULL,
                  &Size,
                  &DiscoveryPolicyOld
                  );
  if ((Status == EFI_NOT_FOUND) || (DiscoveryPolicyOld != DiscoveryPolicy)) {
    EfiBootManagerRefreshAllBootOption ();

    Status = gRT->SetVariable (
                    BOOT_DISCOVERY_POLICY_OLD_VAR,
                    &gBootDiscoveryPolicyMgrFormsetGuid,
                    EFI_VARIABLE_NON_VOLATILE | EFI_VARIABLE_BOOTSERVICE_ACCESS,
                    sizeof (DiscoveryPolicyOld),
                    &DiscoveryPolicy
                    );
  }

  return EFI_SUCCESS;
}

/**
  Do the platform specific action after the console is ready
  Possible things that can be done in PlatformBootManagerAfterConsole:
  > Console post action:
    > Dynamically switch output mode from 100x31 to 80x25 for certain scenario
    > Signal console ready platform customized event
  > Run diagnostics like memory testing
  > Connect certain devices
  > Dispatch additional option roms
  > Special boot: e.g.: USB boot, enter UI
**/
VOID
EFIAPI
PlatformBootManagerAfterConsole (
  VOID
  )
{
  EFI_STATUS                    Status;
  EFI_GRAPHICS_OUTPUT_PROTOCOL  *GraphicsOutput;
  UINTN                         FirmwareVerLength;
  UINTN                         PosX;
  UINTN                         PosY;
  UINTN                         ProgressIndex;
  EFI_INPUT_KEY                 Key;
  EFI_GRAPHICS_OUTPUT_BLT_PIXEL_UNION  Black;
  EFI_GRAPHICS_OUTPUT_BLT_PIXEL_UNION  White;
  STATIC CONST UINTN            AvfProgressValues[] = { 0, 50, 100 };

  FirmwareVerLength = StrLen (PcdGetPtr (PcdFirmwareVersionString));

  //
  // Show the splash screen.
  //
  Status = BootLogoEnableLogo ();
  if (EFI_ERROR (Status)) {
    if (FirmwareVerLength > 0) {
      Print (
        VERSION_STRING_PREFIX L"%s\n",
        PcdGetPtr (PcdFirmwareVersionString)
        );
    }

    Print (L"Press ESCAPE for boot options ");
  } else if (FirmwareVerLength > 0) {
    Status = gBS->HandleProtocol (
                    gST->ConsoleOutHandle,
                    &gEfiGraphicsOutputProtocolGuid,
                    (VOID **)&GraphicsOutput
                    );
    if (!EFI_ERROR (Status)) {
      PosX = (GraphicsOutput->Mode->Info->HorizontalResolution -
              (StrLen (VERSION_STRING_PREFIX) + FirmwareVerLength) *
              EFI_GLYPH_WIDTH) / 2;
      PosY = 0;

      PrintXY (
        PosX,
        PosY,
        NULL,
        NULL,
        VERSION_STRING_PREFIX L"%s",
        PcdGetPtr (PcdFirmwareVersionString)
      );
    }
  }

  Status = gBS->HandleProtocol (
                  gST->ConsoleOutHandle,
                  &gEfiGraphicsOutputProtocolGuid,
                  (VOID **)&GraphicsOutput
                  );
  // Serial GOP samples are for diagnostic firmware builds only.
  if (FALSE && !EFI_ERROR (Status)) {
    Status = AvfEmitGopKeyframe (GraphicsOutput, 1, 0, 0);
    Print (L"AVF_GOP_FRAME status=%r size=%ux%u\n", Status, AVF_FRAME_WIDTH, AVF_FRAME_HEIGHT);
    Status = AvfEmitGopDiagnosticKeyframe (GraphicsOutput);
    Print (L"AVF_GOP_DIAG_FRAME status=%r size=%ux%u\n", Status, AVF_FRAME_WIDTH, AVF_FRAME_HEIGHT);

    // KvmTool has a zero BDS timeout, so do not invoke the timer callback.
    // Draw standard BDS progress updates directly. Capture the bottom center:
    // BootLogoUpdateProgress() places its bar at 48/50 of screen height.
    Black.Raw = 0x00000000;
    White.Raw = 0x00FFFFFF;
    for (ProgressIndex = 0; ProgressIndex < ARRAY_SIZE (AvfProgressValues); ++ProgressIndex) {
      Status = BootLogoUpdateProgress (
                 White.Pixel,
                 Black.Pixel,
                 L"Press ESCAPE for boot options",
                 White.Pixel,
                 AvfProgressValues[ProgressIndex],
                 0
                 );
      Print (L"AVF_BDS_PROGRESS_DRAW[%u] status=%r\n", AvfProgressValues[ProgressIndex], Status);
      Status = AvfEmitGopKeyframe (
                 GraphicsOutput,
                 (UINT32)(3 + ProgressIndex),
                 (GraphicsOutput->Mode->Info->HorizontalResolution - AVF_FRAME_WIDTH) / 2,
                 GraphicsOutput->Mode->Info->VerticalResolution - AVF_FRAME_HEIGHT
                 );
      Print (L"AVF_GOP_BDS_BOTTOM_FRAME seq=%u status=%r size=%ux%u\n", 3 + ProgressIndex, Status, AVF_FRAME_WIDTH, AVF_FRAME_HEIGHT);
      gBS->Stall (250000);
    }
  } else {
    Print (L"AVF_GOP_FRAME status=%r\n", Status);
  }

  //
  // The AVF image has no variable store and the generic global connection
  // blocks after the PCI rescan.  Try the already-enumerated filesystem
  // handles first, before entering that policy.
  //
  AvfConnectVirtioBlockControllers ();
  AvfConnectBootMediaChildren ();
  if (FALSE) {
    AvfWaitForSerialEscape (GraphicsOutput);
  }
  // Keep the older synthetic post-EBS probe linked, but never execute it in
  // this pre-EBS input-only firmware build.
  if (FALSE) {
    AvfRunPostEbsP1Probe ();
  }
  AvfBootRemovableMedia ();
  // Keep the normal policy helper linked for the stock path; it is deliberately
  // not executed by this no-variable-store AVF test configuration.
  if (FALSE) {
    BootDiscoveryPolicyHandler ();
  }

  //
  // On ARM, there is currently no reason to use the phased capsule
  // update approach where some capsules are dispatched before EndOfDxe
  // and some are dispatched after. So just handle all capsules here,
  // when the console is up and we can actually give the user some
  // feedback about what is going on.
  //
  HandleCapsules ();

  //
  // Register UEFI Shell
  //
  Key.ScanCode    = SCAN_NULL;
  Key.UnicodeChar = L's';
  PlatformRegisterFvBootOption (&gUefiShellFileGuid, L"UEFI Shell", 0, &Key);

}

/**
  This function is called each second during the boot manager waits the
  timeout.

  @param TimeoutRemain  The remaining timeout.
**/
VOID
EFIAPI
PlatformBootManagerWaitCallback (
  UINT16  TimeoutRemain
  )
{
  EFI_GRAPHICS_OUTPUT_BLT_PIXEL_UNION  Black;
  EFI_GRAPHICS_OUTPUT_BLT_PIXEL_UNION  White;
  UINT16                               Timeout;
  EFI_STATUS                           Status;

  Timeout = PcdGet16 (PcdPlatformBootTimeOut);

  Black.Raw = 0x00000000;
  White.Raw = 0x00FFFFFF;

  Status = BootLogoUpdateProgress (
             White.Pixel,
             Black.Pixel,
             L"Press ESCAPE for boot options",
             White.Pixel,
             (Timeout - TimeoutRemain) * 100 / Timeout,
             0
             );
  if (EFI_ERROR (Status)) {
    Print (L".");
  }
}

/**
  The function is called when no boot option could be launched,
  including platform recovery options and options pointing to applications
  built into firmware volumes.

  If this function returns, BDS attempts to enter an infinite loop.
**/
VOID
EFIAPI
PlatformBootManagerUnableToBoot (
  VOID
  )
{
  EFI_STATUS                    Status;
  EFI_BOOT_MANAGER_LOAD_OPTION  BootManagerMenu;
  EFI_BOOT_MANAGER_LOAD_OPTION  *BootOptions;
  UINTN                         OldBootOptionCount;
  UINTN                         NewBootOptionCount;

  //
  // Record the total number of boot configured boot options
  //
  BootOptions = EfiBootManagerGetLoadOptions (
                  &OldBootOptionCount,
                  LoadOptionTypeBoot
                  );
  EfiBootManagerFreeLoadOptions (BootOptions, OldBootOptionCount);

  //
  // Connect all devices, and regenerate all boot options
  //
  EfiBootManagerConnectAll ();
  EfiBootManagerRefreshAllBootOption ();

  AvfBootRemovableMedia ();

  //
  // Boot the 'UEFI Shell'. If the Pcd is not set, the UEFI Shell is not
  // an active boot option and must be manually selected through UiApp
  // (at least during the fist boot).
  //
  if (FixedPcdGetBool (PcdUefiShellDefaultBootEnable)) {
    PlatformBootFvBootOption (
      &gUefiShellFileGuid,
      L"UEFI Shell (default)"
      );
  }

  //
  // Record the updated number of boot configured boot options
  //
  BootOptions = EfiBootManagerGetLoadOptions (
                  &NewBootOptionCount,
                  LoadOptionTypeBoot
                  );
  EfiBootManagerFreeLoadOptions (BootOptions, NewBootOptionCount);

  //
  // If the number of configured boot options has changed, reboot
  // the system so the new boot options will be taken into account
  // while executing the ordinary BDS bootflow sequence.
  // *Unless* persistent varstore is being emulated, since we would
  // then end up in an endless reboot loop.
  //
  if (!PcdGetBool (PcdEmuVariableNvModeEnable)) {
    if (NewBootOptionCount != OldBootOptionCount) {
      DEBUG ((
        DEBUG_WARN,
        "%a: rebooting after refreshing all boot options\n",
        __func__
        ));
      gRT->ResetSystem (EfiResetCold, EFI_SUCCESS, 0, NULL);
    }
  }

  Status = EfiBootManagerGetBootManagerMenu (&BootManagerMenu);
  if (EFI_ERROR (Status)) {
    return;
  }

  for ( ; ;) {
    EfiBootManagerBoot (&BootManagerMenu);
  }
}
