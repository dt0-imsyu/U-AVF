/* SPDX-License-Identifier: BSD-2-Clause-Patent
 * Freestanding policy shared verbatim by EDK2 and the offline C tests.
 * All intervals are half-open. No allocations or unaligned native loads.
 */
#ifndef UAVF_COMPAT125_H
#define UAVF_COMPAT125_H
typedef unsigned long long C125_U64;
typedef unsigned int C125_U32;
typedef unsigned char C125_U8;
#define C125_MAX (~(C125_U64)0)
#define C125_4G ((C125_U64)0x100000000ULL)
#define C125_MAX_RANGES 32
enum { C125_IO, C125_MEM, C125_PMEM, C125_MEM64, C125_PMEM64, C125_CLASSES };
enum { C125_CAM = 1, C125_ECAM = 2 };
typedef struct {
  C125_U64 Pci, Cpu, Size;
  C125_U32 Flags;
} C125_RANGE;
typedef struct {
  C125_U64 Pci, Cpu, Size, Used;
} C125_APERTURE;
typedef struct {
  C125_APERTURE Aperture[C125_CLASSES];
} C125_MAP;
typedef struct {
  C125_U64 Base, Size;
  C125_U32 BusMin, BusMax, Kind;
} C125_CONFIG;

static inline C125_U32
C125Be32 (const void *Data)
{
  const C125_U8 *P = (const C125_U8 *)Data;
  return ((C125_U32)P[0] << 24) | ((C125_U32)P[1] << 16) |
         ((C125_U32)P[2] << 8) | P[3];
}

static inline C125_U64
C125Be64 (const void *Data)
{
  const C125_U8 *P = (const C125_U8 *)Data;
  return ((C125_U64)C125Be32 (P) << 32) | C125Be32 (P + 4);
}

static inline int
C125Span (C125_U64 Base, C125_U64 Size)
{
  /* Reject even an end at 2^64: firmware arithmetic must not wrap. */
  return Size != 0 && Base <= C125_MAX - Size;
}

static inline int
C125Overlap (C125_U64 A, C125_U64 N, C125_U64 B, C125_U64 M)
{
  return A < B + M && B < A + N;
}

static inline int
C125ConfigValid (const C125_CONFIG *C)
{
  C125_U64 Stride;
  if (C->Kind != C125_CAM && C->Kind != C125_ECAM) {
    return 0;
  }
  Stride = C->Kind == C125_CAM ? 0x10000 : 0x100000;
  return C->BusMin <= C->BusMax && C->BusMax <= 255 &&
         C125Span (C->Base, C->Size) && (C->Base & (Stride - 1)) == 0 &&
         C->Size >= (C->BusMax - C->BusMin + 1) * Stride;
}

static inline int
C125ConfigAddress (const C125_CONFIG *C, C125_U32 Bus, C125_U32 Device,
                   C125_U32 Function, C125_U32 Register, C125_U32 Width,
                   C125_U64 *Address)
{
  C125_U64 Offset;
  C125_U32 Shift = C->Kind == C125_CAM ? 8 : 12;
  if (!C125ConfigValid (C) || Bus < C->BusMin || Bus > C->BusMax ||
      Device > 31 || Function > 7 ||
      (Width != 1 && Width != 2 && Width != 4) ||
      (Register & (Width - 1)) != 0 ||
      Register > (1U << Shift) - Width) {
    return 0;
  }
  Offset = ((C125_U64)(Bus - C->BusMin) << (Shift + 8)) |
           ((C125_U64)Device << (Shift + 3)) |
           ((C125_U64)Function << Shift) | Register;
  if (Offset > C->Size - Width) {
    return 0;
  }
  *Address = C->Base + Offset;
  return 1;
}

static inline int
C125DecodeRanges (const void *Data, C125_U32 Length,
                  C125_RANGE *Ranges, C125_U32 *Count)
{
  const C125_U8 *P = (const C125_U8 *)Data;
  C125_U32 I;
  if (Data == 0 || Length == 0 || Length % 28 != 0 ||
      Length / 28 > C125_MAX_RANGES) {
    return 0;
  }
  *Count = Length / 28;
  for (I = 0; I < *Count; I++, P += 28) {
    Ranges[I].Flags = C125Be32 (P);
    Ranges[I].Pci = C125Be64 (P + 4);
    Ranges[I].Cpu = C125Be64 (P + 12);
    Ranges[I].Size = C125Be64 (P + 20);
  }
  return 1;
}

static inline int
C125Append (C125_APERTURE *A, C125_U64 Pci, C125_U64 Cpu, C125_U64 Size)
{
  if (A->Size == 0) {
    A->Pci = Pci;
    A->Cpu = Cpu;
    A->Size = Size;
    A->Used = 0;
    return 1;
  }
  /* The EDK2 root bridge has one aperture per class. Never span a hole. */
  if (A->Pci + A->Size == Pci && A->Cpu + A->Size == Cpu) {
    A->Size += Size;
    return 1;
  }
  return 0;
}

static inline int
C125Normalize (const C125_RANGE *Ranges, C125_U32 Count, C125_MAP *Map)
{
  C125_RANGE Sorted[C125_MAX_RANGES], T;
  C125_U32 I, J, Type, Class;
  C125_U64 Low, Alignment;
  C125_MAP Result = {0};
  if (Count == 0 || Count > C125_MAX_RANGES) {
    return 0;
  }
  for (I = 0; I < Count; I++) {
    Sorted[I] = Ranges[I];
    T = Ranges[I];
    Type = (T.Flags >> 24) & 3;
    /* No relocatable, aliased, BDF bits, or unknown flags. */
    if ((T.Flags & ~0x43000000U) != 0 || Type == 0 ||
        (Type == 1 && (T.Flags & 0x40000000U)) ||
        !C125Span (T.Pci, T.Size) || !C125Span (T.Cpu, T.Size) ||
        (Type == 2 && T.Pci + T.Size > C125_4G) ||
        (Type == 1 && T.Pci + T.Size > C125_4G)) {
      return 0;
    }
    /* EDK2 aligns CPU allocation before translating to PCI. Require the
     * translation to preserve every power-of-two BAR alignment <= window. */
    Alignment = 1;
    while (Alignment <= T.Size / 2) {
      Alignment <<= 1;
    }
    if (((T.Cpu - T.Pci) & (Alignment - 1)) != 0) {
      return 0;
    }
    for (J = 0; J < I; J++) {
      if (C125Overlap (T.Cpu, T.Size, Ranges[J].Cpu, Ranges[J].Size) ||
          ((Type == 1) == (((Ranges[J].Flags >> 24) & 3) == 1) &&
           C125Overlap (T.Pci, T.Size, Ranges[J].Pci, Ranges[J].Size))) {
        return 0;
      }
    }
  }
  for (I = 1; I < Count; I++) {
    T = Sorted[I];
    J = I;
    while (J > 0 && Sorted[J - 1].Pci > T.Pci) {
      Sorted[J] = Sorted[J - 1];
      J--;
    }
    Sorted[J] = T;
  }
  for (I = 0; I < Count; I++) {
    T = Sorted[I];
    Type = (T.Flags >> 24) & 3;
    if (Type == 1) {
      if (!C125Append (&Result.Aperture[C125_IO], T.Pci, T.Cpu, T.Size)) {
        return 0;
      }
      continue;
    }
    Class = (T.Flags & 0x40000000U) ? C125_PMEM : C125_MEM;
    Low = T.Pci < C125_4G ? C125_4G - T.Pci : 0;
    if (Low > T.Size) {
      Low = T.Size;
    }
    if (Low != 0 &&
        !C125Append (&Result.Aperture[Class], T.Pci, T.Cpu, Low)) {
      return 0;
    }
    if (T.Size > Low &&
        !C125Append (&Result.Aperture[Class + 2], T.Pci + Low,
                     T.Cpu + Low, T.Size - Low)) {
      return 0;
    }
  }
  /* Coalescing may increase the largest BAR alignment beyond that of each
   * input range. Validate the actual aperture consumed by the PCI driver. */
  for (I = 0; I < C125_CLASSES; I++) {
    C125_APERTURE *A = &Result.Aperture[I];
    Alignment = 1;
    while (Alignment <= A->Size / 2) {
      Alignment <<= 1;
    }
    if (((A->Cpu - A->Pci) & (Alignment - 1)) != 0) {
      return 0;
    }
  }
  /* I/O-only hosts do not provide memory BAR placement. */
  if (Result.Aperture[C125_MEM].Size == 0 &&
      Result.Aperture[C125_PMEM].Size == 0 &&
      Result.Aperture[C125_MEM64].Size == 0 &&
      Result.Aperture[C125_PMEM64].Size == 0) {
    return 0;
  }
  *Map = Result;
  return 1;
}

/* Offline allocator also serves firmware consumers needing a single BAR.
 * EDK2's PCI bus driver consumes the exact same normalized apertures. */
static inline int
C125AllocateBar (C125_MAP *Map, C125_U32 Prefetch, C125_U32 Bits,
                 C125_U64 Size, C125_U64 *Pci, C125_U64 *Cpu)
{
  C125_U32 Classes[2], I;
  C125_U64 Next, Delta;
  C125_APERTURE *A;
  if ((Bits != 32 && Bits != 64) || Size == 0 || (Size & (Size - 1))) {
    return 0;
  }
  if (Map->Aperture[C125_PMEM].Size == 0 &&
      Map->Aperture[C125_PMEM64].Size == 0) {
    Prefetch = 0;
  }
  /* Match PciHostBridgeDxe: prefer high space for 64-bit BARs. */
  Classes[1] = Prefetch ? C125_PMEM : C125_MEM;
  Classes[0] = Bits == 64 ? Classes[1] + 2 : Classes[1];
  for (I = 0; I < (Bits == 64 ? 2U : 1U); I++) {
    A = &Map->Aperture[Classes[I]];
    if (A->Size == 0 || A->Pci > C125_MAX - A->Used ||
        A->Pci + A->Used > C125_MAX - (Size - 1)) {
      continue;
    }
    Next = (A->Pci + A->Used + Size - 1) & ~(Size - 1);
    Delta = Next - A->Pci;
    if (Delta > A->Size || Size > A->Size - Delta) {
      continue;
    }
    *Pci = Next;
    *Cpu = A->Cpu + Delta;
    A->Used = Delta + Size;
    return 1;
  }
  return 0;
}
#endif
