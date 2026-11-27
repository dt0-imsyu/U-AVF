/** SPDX-License-Identifier: BSD-2-Clause-Patent
 * U-AVF 1.2.5: normalize DT PCI ranges once into disjoint root apertures.
 */
#include <PiDxe.h>
#include <Library/DebugLib.h>
#include <Library/DxeServicesTableLib.h>
#include <Library/PcdLib.h>
#include <Library/PciHostBridgeLib.h>
#include <Library/PciHostBridgeUtilityLib.h>
#include <Library/UefiBootServicesTableLib.h>
#include <Library/Compat125Fdt.h>
#include <Protocol/PciHostBridgeResourceAllocation.h>

STATIC EFI_STATUS
MapGcdMmioSpace (UINT64 Base, UINT64 Size)
{
  EFI_STATUS Status;
  Status = gDS->AddMemorySpace (
                  EfiGcdMemoryTypeMemoryMappedIo, Base, Size, EFI_MEMORY_UC);
  if (!EFI_ERROR (Status)) {
    Status = gDS->SetMemorySpaceAttributes (Base, Size, EFI_MEMORY_UC);
  }
  return Status;
}

PCI_ROOT_BRIDGE *
EFIAPI
PciHostBridgeGetRootBridges (UINTN *Count)
{
  FDT_CLIENT_PROTOCOL *Fdt;
  EFI_STATUS Status;
  C125_CONFIG Config;
  C125_MAP Map;
  PCI_ROOT_BRIDGE_APERTURE Apertures[C125_CLASSES];
  UINTN I;
  UINT64 Attributes;
  UINT64 AllocationAttributes = 0;

  *Count = 0;
  Status = gBS->LocateProtocol (&gFdtClientProtocolGuid, NULL, (VOID **)&Fdt);
  if (EFI_ERROR (Status)) {
    return NULL;
  }
  Status = C125ReadHost (Fdt, &Config, &Map);
  if (EFI_ERROR (Status)) {
    DEBUG ((DEBUG_ERROR, "PCI125: host rejected: %r\n", Status));
    return NULL;
  }
  if (PcdGet64 (PcdPciExpressBaseAddress) != Config.Base) {
    DEBUG ((DEBUG_ERROR, "PCI125: producer/access base mismatch\n"));
    return NULL;
  }
  /* Stage markers: same names the shipped 1.2 firmware prints, so a UART log
   * can be compared line by line between the released and candidate images. */
  DEBUG ((DEBUG_ERROR, "PCI:ECAM=%lx,%lx\n", Config.Base, Config.Size));
  DEBUG ((DEBUG_ERROR, "PCI:BUS=%u,%u\n", Config.BusMin, Config.BusMax));
  for (I = 0; I < C125_CLASSES; I++) {
    if (Map.Aperture[I].Size != 0) {
      DEBUG ((DEBUG_ERROR, "PCI:RANGE[%u]=%lx,%lx,%lx,%lx\n", I,
              Map.Aperture[I].Pci, Map.Aperture[I].Cpu, Map.Aperture[I].Size,
              (UINT64)0));
    } else {
      DEBUG ((DEBUG_ERROR, "PCI:MMIO%d_EMPTY\n", I));
    }
  }
  Status = MapGcdMmioSpace (Config.Base, Config.Size);
  if (EFI_ERROR (Status)) {
    return NULL;
  }
  for (I = 0; I < C125_CLASSES; I++) {
    Apertures[I].Base = MAX_UINT64;
    Apertures[I].Limit = 0;
    Apertures[I].Translation = 0;
    if (Map.Aperture[I].Size != 0) {
      Apertures[I].Base = Map.Aperture[I].Pci;
      Apertures[I].Limit = Map.Aperture[I].Pci + Map.Aperture[I].Size - 1;
      /* UEFI uses device minus host, opposite the I/O access PCD. */
      Apertures[I].Translation = Map.Aperture[I].Pci - Map.Aperture[I].Cpu;
    }
  }
  if (Map.Aperture[C125_IO].Size != 0) {
    Status = MapGcdMmioSpace (
                    Map.Aperture[C125_IO].Cpu, Map.Aperture[C125_IO].Size);
    if (EFI_ERROR (Status)) {
      return NULL;
    }
  }
  if (Map.Aperture[C125_MEM64].Size != 0 ||
      Map.Aperture[C125_PMEM64].Size != 0) {
    AllocationAttributes |= EFI_PCI_HOST_BRIDGE_MEM64_DECODE;
  }
  /* A prefetchable BAR may safely use non-prefetchable space. Tell PciBus
   * to share the MEM allocator when DT provides no dedicated PMEM windows;
   * do not publish the same physical aperture twice. */
  if (Map.Aperture[C125_PMEM].Size == 0 &&
      Map.Aperture[C125_PMEM64].Size == 0) {
    AllocationAttributes |= EFI_PCI_HOST_BRIDGE_COMBINE_MEM_PMEM;
  }
  Attributes = EFI_PCI_ATTRIBUTE_ISA_IO_16 |
               EFI_PCI_ATTRIBUTE_ISA_MOTHERBOARD_IO |
               EFI_PCI_ATTRIBUTE_VGA_IO_16 |
               EFI_PCI_ATTRIBUTE_VGA_PALETTE_IO_16;
  return PciHostBridgeUtilityGetRootBridges (
           Count, Attributes, AllocationAttributes, TRUE,
           Config.Kind == C125_CAM, Config.BusMin, Config.BusMax,
           &Apertures[C125_IO], &Apertures[C125_MEM], &Apertures[C125_MEM64],
           &Apertures[C125_PMEM], &Apertures[C125_PMEM64]);
}

VOID EFIAPI
PciHostBridgeFreeRootBridges (PCI_ROOT_BRIDGE *Bridges, UINTN Count)
{
  PciHostBridgeUtilityFreeRootBridges (Bridges, Count);
}

VOID EFIAPI
PciHostBridgeResourceConflict (EFI_HANDLE HostBridgeHandle, VOID *Configuration)
{
  PciHostBridgeUtilityResourceConflict (Configuration);
}
