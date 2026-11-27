/* SPDX-License-Identifier: BSD-2-Clause-Patent */
#ifndef UAVF_COMPAT125_FDT_H
#define UAVF_COMPAT125_FDT_H
#include <Uefi.h>
#include <Library/Compat125.h>
#include <Protocol/FdtClient.h>

/* FDT_CLIENT_PROTOCOL does not expose arbitrary parent traversal. Its Reg
 * accessor does validate parent cell counts. Require the supported 2/2 host
 * and 3/2 child encoding rather than guessing from property lengths. */
STATIC EFI_STATUS
C125ReadHost (FDT_CLIENT_PROTOCOL *Fdt, C125_CONFIG *Config, C125_MAP *Map)
{
  CONST CHAR8 *Names[2] = {"pci-host-cam-generic", "pci-host-ecam-generic"};
  EFI_STATUS Status;
  INT32 Node, Found = -1, Next;
  UINT32 I, Length, Count;
  UINTN AddressCells, SizeCells;
  CONST VOID *Data;
  C125_RANGE Ranges[C125_MAX_RANGES];
  C125_CONFIG C = {0};
  C125_MAP M;

  for (I = 0; I < 2; I++) {
    Status = Fdt->FindCompatibleNode (Fdt, Names[I], &Node);
    if (Status == EFI_NOT_FOUND) {
      continue;
    }
    if (EFI_ERROR (Status) || Found >= 0) {
      return EFI_UNSUPPORTED;
    }
    /* Multiple hosts and ambiguous dual-compatible nodes fail closed. */
    Status = Fdt->FindNextCompatibleNode (Fdt, Names[I], Node, &Next);
    if (Status != EFI_NOT_FOUND) {
      return EFI_UNSUPPORTED;
    }
    Found = Node;
    C.Kind = I == 0 ? C125_CAM : C125_ECAM;
    Status = Fdt->FindCompatibleNodeReg (
                    Fdt, Names[I], &Data, &AddressCells, &SizeCells, &Length);
    if (EFI_ERROR (Status) || AddressCells != 2 || SizeCells != 2 || Length != 16) {
      return EFI_PROTOCOL_ERROR;
    }
    C.Base = C125Be64 (Data);
    C.Size = C125Be64 ((CONST UINT8 *)Data + 8);
  }
  if (Found < 0) {
    return EFI_NOT_FOUND;
  }
  Status = Fdt->GetNodeProperty (Fdt, Found, "#address-cells", &Data, &Length);
  if (EFI_ERROR (Status) || Length != 4 || C125Be32 (Data) != 3) {
    return EFI_PROTOCOL_ERROR;
  }
  Status = Fdt->GetNodeProperty (Fdt, Found, "#size-cells", &Data, &Length);
  if (EFI_ERROR (Status) || Length != 4 || C125Be32 (Data) != 2) {
    return EFI_PROTOCOL_ERROR;
  }
  Status = Fdt->GetNodeProperty (Fdt, Found, "bus-range", &Data, &Length);
  if (EFI_ERROR (Status) || Length != 8) {
    return EFI_PROTOCOL_ERROR;
  }
  C.BusMin = C125Be32 (Data);
  C.BusMax = C125Be32 ((CONST UINT8 *)Data + 4);
  if (!C125ConfigValid (&C)) {
    return EFI_PROTOCOL_ERROR;
  }
  Status = Fdt->GetNodeProperty (Fdt, Found, "ranges", &Data, &Length);
  if (EFI_ERROR (Status) ||
      !C125DecodeRanges (Data, Length, Ranges, &Count) ||
      !C125Normalize (Ranges, Count, &M)) {
    return EFI_PROTOCOL_ERROR;
  }
  for (I = 0; I < Count; I++) {
    if (C125Overlap (C.Base, C.Size, Ranges[I].Cpu, Ranges[I].Size)) {
      return EFI_PROTOCOL_ERROR;
    }
  }
  *Config = C;
  *Map = M;
  return EFI_SUCCESS;
}
#endif
