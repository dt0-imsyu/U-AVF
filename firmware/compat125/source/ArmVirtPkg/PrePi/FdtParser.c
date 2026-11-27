/* SPDX-License-Identifier: BSD-2-Clause-Patent
 *
 * Locate the guest RAM bank described by the platform device tree.
 *
 * Android's crosvm emits /memory@<addr> nodes, a populated memory
 * reservation map and sometimes a /reserved-memory node. None of those
 * redefine which addresses are RAM, so they must not be treated as
 * unsupported input: a parser that rejects them leaves PrePi without a
 * SystemMemory PCD and the firmware never reaches DXE. The original parser
 * read only /memory, which misses the unit-addressed form, so this version
 * walks every root-level memory node instead.
 *
 * PrePi describes RAM with one contiguous base/size pair. When the device
 * tree lists several banks, the largest page-aligned bank is used; the
 * platform cannot represent discontiguous RAM. Reserved regions are ignored
 * here because this stage has no mechanism to punch holes in the single
 * SystemMemory window; the released firmware behaved the same way.
 */
#include <Uefi.h>
#include <Library/BaseMemoryLib.h>
#include <libfdt.h>

STATIC
BOOLEAN
ReadBanks (
  IN  CONST UINT32  *Reg,
  IN  INT32         Length,
  IN  INT32         AddressCells,
  IN  INT32         SizeCells,
  OUT UINT64        *BestBase,
  OUT UINT64        *BestSize
  )
{
  INT32  TupleCells;
  INT32  Tuples;
  INT32  Tuple;
  INT32  Index;
  UINT64 Base;
  UINT64 Size;

  TupleCells = AddressCells + SizeCells;
  if ((Reg == NULL) || (TupleCells <= 0) ||
      (Length <= 0) || ((Length % (TupleCells * (INT32)sizeof (UINT32))) != 0))
  {
    return FALSE;
  }

  Tuples = Length / (TupleCells * (INT32)sizeof (UINT32));
  for (Tuple = 0; Tuple < Tuples; Tuple++) {
    CONST UINT32  *Cell = Reg + Tuple * TupleCells;

    Base = 0;
    for (Index = 0; Index < AddressCells; Index++) {
      Base = (Base << 32) | fdt32_to_cpu (Cell[Index]);
    }

    Size = 0;
    for (Index = 0; Index < SizeCells; Index++) {
      Size = (Size << 32) | fdt32_to_cpu (Cell[AddressCells + Index]);
    }

    // An unaligned base cannot be rounded without claiming non-RAM pages.
    if ((Base & 0xFFF) != 0) {
      continue;
    }

    Size &= ~(UINT64)0xFFF;
    if ((Size == 0) || (Base > MAX_UINT64 - Size)) {
      continue;
    }

    if (Size > *BestSize) {
      *BestBase = Base;
      *BestSize = Size;
    }
  }

  return *BestSize != 0;
}

BOOLEAN
FindMemnode (
  VOID    *DeviceTreeBlob,
  OUT UINT64  *SystemMemoryBase,
  OUT UINT64  *SystemMemorySize
  )
{
  INT32         Node;
  INT32         AddressCells;
  INT32         SizeCells;
  INT32         Length;
  CONST CHAR8   *Type;
  CONST CHAR8   *Status;
  CONST UINT32  *Reg;
  UINT64        BestBase;
  UINT64        BestSize;

  if (fdt_check_header (DeviceTreeBlob) != 0) {
    return FALSE;
  }

  // Both 1 and 2 cells describe absolute addresses in this platform. Anything
  // else would need a bus translation that PrePi does not implement.
  AddressCells = fdt_address_cells (DeviceTreeBlob, 0);
  SizeCells    = fdt_size_cells (DeviceTreeBlob, 0);
  if ((AddressCells < 1) || (AddressCells > 2) ||
      (SizeCells < 1) || (SizeCells > 2))
  {
    return FALSE;
  }

  BestBase = 0;
  BestSize = 0;

  for (Node = fdt_next_node (DeviceTreeBlob, 0, NULL);
       Node >= 0;
       Node = fdt_next_node (DeviceTreeBlob, Node, NULL))
  {
    CONST CHAR8 *Name;

    // A memory node is identified either by device_type = "memory" (the
    // documented form) or by a unit name of "memory" / "memory@<addr>".
    // crosvm has shipped both, so matching only device_type can miss RAM.
    Type = fdt_getprop (DeviceTreeBlob, Node, "device_type", &Length);
    if ((Type != NULL) && (Length == 7) && (CompareMem (Type, "memory", 7) == 0)) {
      // matched by device_type
    } else {
      Name = fdt_get_name (DeviceTreeBlob, Node, &Length);
      if ((Name == NULL) || (Length < 6) || (CompareMem (Name, "memory", 6) != 0) ||
          ((Name[6] != '\0') && (Name[6] != '@')))
      {
        continue;
      }
    }

    // A disabled node is not RAM. An absent status means enabled.
    Status = fdt_getprop (DeviceTreeBlob, Node, "status", &Length);
    if ((Status != NULL) &&
        !((Length == 5) && (CompareMem (Status, "okay", 5) == 0)) &&
        !((Length == 3) && (CompareMem (Status, "ok", 3) == 0)))
    {
      continue;
    }

    // Only root-level banks carry absolute addresses; a nested memory node is
    // bus relative and would need parent ranges translation.
    if (fdt_parent_offset (DeviceTreeBlob, Node) != 0) {
      continue;
    }

    Reg = fdt_getprop (DeviceTreeBlob, Node, "reg", &Length);
    ReadBanks (Reg, Length, AddressCells, SizeCells, &BestBase, &BestSize);
  }

  if (BestSize == 0) {
    return FALSE;
  }

  *SystemMemoryBase = BestBase;
  *SystemMemorySize = BestSize;
  return TRUE;
}

VOID
CopyFdt (
  IN    VOID  *FdtDest,
  IN    VOID  *FdtSource
  )
{
  fdt_pack (FdtSource);
  CopyMem (FdtDest, FdtSource, fdt_totalsize (FdtSource));
}
