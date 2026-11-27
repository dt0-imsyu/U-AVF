/* SPDX-License-Identifier: BSD-2-Clause-Patent */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "../include/Compat125.h"

static unsigned Checks;
#define CHECK(x) do { Checks++; if (!(x)) { \
  fprintf(stderr, "%s:%d: %s\n", __FILE__, __LINE__, #x); exit(1); \
} } while (0)

static void Be32(unsigned char *p, C125_U32 n)
{
  p[0] = (unsigned char)(n >> 24); p[1] = (unsigned char)(n >> 16);
  p[2] = (unsigned char)(n >> 8); p[3] = (unsigned char)n;
}

static void Be64(unsigned char *p, C125_U64 n)
{
  Be32(p, (C125_U32)(n >> 32)); Be32(p + 4, (C125_U32)n);
}

static void Config(void)
{
  C125_CONFIG c = {0x10000000, 0x20000, 5, 6, C125_CAM};
  C125_U64 address = 0xdeadbeef;
  CHECK(C125ConfigAddress(&c, 5, 0, 0, 0, 4, &address));
  CHECK(address == c.Base);
  CHECK(C125ConfigAddress(&c, 6, 31, 7, 252, 4, &address));
  CHECK(address == c.Base + 0x1fffc);
  CHECK(!C125ConfigAddress(&c, 4, 0, 0, 0, 4, &address));
  CHECK(!C125ConfigAddress(&c, 7, 0, 0, 0, 4, &address));
  CHECK(!C125ConfigAddress(&c, 5, 32, 0, 0, 4, &address));
  CHECK(!C125ConfigAddress(&c, 5, 0, 8, 0, 4, &address));
  CHECK(!C125ConfigAddress(&c, 5, 0, 0, 256, 4, &address));
  CHECK(!C125ConfigAddress(&c, 5, 0, 0, 3, 2, &address));
  CHECK(!C125ConfigAddress(&c, 5, 0, 0, 0, 8, &address));
  CHECK(address == c.Base + 0x1fffc); /* failed accesses leave output intact */
  c.Kind = C125_ECAM; c.Size = 0x200000;
  CHECK(C125ConfigAddress(&c, 6, 31, 7, 4092, 4, &address));
  CHECK(address == c.Base + 0x1ffffc);
  CHECK(!C125ConfigAddress(&c, 5, 0, 0, 4096, 1, &address));
  c.Size--;
  CHECK(!C125ConfigValid(&c));
  c.Size++; c.Base++;
  CHECK(!C125ConfigValid(&c));
  c.Base = C125_MAX - 0xfffff;
  CHECK(!C125ConfigValid(&c));
  c.Base = 0; c.BusMax = 256;
  CHECK(!C125ConfigValid(&c));
  c.BusMax = 4;
  CHECK(!C125ConfigValid(&c));
  c.BusMax = 6; c.Kind = 0;
  CHECK(!C125ConfigValid(&c));
}

static void LowAperture(const char *name, C125_U64 base, C125_U64 size)
{
  /* Reduced Samsung/iQOO regression shape, NOT a full captured device DT:
   * DT 64-bit memory-space flag 03000000 with PCI addresses below 4G. */
  unsigned char bytes[29] = {0};
  C125_RANGE range[C125_MAX_RANGES];
  C125_MAP map;
  C125_U32 count = 0;
  C125_U64 pci, cpu;
  Be32(bytes + 1, 0x03000000);
  Be64(bytes + 5, base); Be64(bytes + 13, base); Be64(bytes + 21, size);
  CHECK(C125DecodeRanges(bytes + 1, 28, range, &count));
  CHECK(count == 1 && range[0].Flags == 0x03000000);
  CHECK(C125Normalize(range, count, &map));
  CHECK(map.Aperture[C125_MEM].Pci == base);
  CHECK(map.Aperture[C125_MEM].Size == size);
  CHECK(map.Aperture[C125_MEM64].Size == 0);
  CHECK(C125AllocateBar(&map, 0, 32, 0x1000, &pci, &cpu));
  CHECK(pci == base && cpu == base);
  CHECK(C125AllocateBar(&map, 0, 64, 0x4000, &pci, &cpu));
  CHECK(pci == base + 0x4000 && cpu == pci);
  CHECK(C125AllocateBar(&map, 1, 32, 0x1000, &pci, &cpu));
  CHECK(pci == base + 0x8000 && cpu == pci); /* same allocator, no alias */
  printf("PASS %s low 03000000 aperture\n", name);
}

static void Ranges(void)
{
  C125_RANGE r[4] = {
    {0x40000000, 0x80000000, 0x1000000, 0x02000000},
    {0x50000000, 0x90000000, 0x1000000, 0x42000000},
    {0x100000000ULL, 0x200000000ULL, 0x1000000, 0x03000000},
    {0x110000000ULL, 0x210000000ULL, 0x1000000, 0x43000000}
  };
  C125_RANGE t[2];
  C125_MAP map, sentinel;
  C125_U64 pci = 0, cpu = 0;
  C125_U32 n;
  unsigned char bytes[28] = {0};
  CHECK(C125Normalize(r, 4, &map));
  CHECK(C125AllocateBar(&map, 0, 32, 0x2000, &pci, &cpu));
  CHECK(pci == r[0].Pci && cpu == r[0].Cpu);
  CHECK(C125AllocateBar(&map, 1, 32, 0x4000, &pci, &cpu));
  CHECK(pci == r[1].Pci && cpu == r[1].Cpu);
  CHECK(C125AllocateBar(&map, 0, 64, 0x1000000, &pci, &cpu));
  CHECK(pci == r[2].Pci && cpu == r[2].Cpu);
  CHECK(C125AllocateBar(&map, 1, 64, 0x1000000, &pci, &cpu));
  CHECK(pci == r[3].Pci && cpu == r[3].Cpu);
  CHECK(C125AllocateBar(&map, 1, 64, 0x1000, &pci, &cpu));
  CHECK(pci < C125_4G && cpu == pci + 0x40000000);
  CHECK(!C125AllocateBar(&map, 0, 16, 0x1000, &pci, &cpu));
  CHECK(!C125AllocateBar(&map, 0, 32, 0, &pci, &cpu));
  CHECK(!C125AllocateBar(&map, 0, 32, 3, &pci, &cpu));
  CHECK(!C125AllocateBar(&map, 0, 32, 0x2000000, &pci, &cpu));
  t[0] = (C125_RANGE){0xff000000, 0x1ff000000ULL, 0x2000000, 0x03000000};
  CHECK(C125Normalize(t, 1, &map));
  CHECK(map.Aperture[C125_MEM].Size == 0x1000000);
  CHECK(map.Aperture[C125_MEM64].Size == 0x1000000);
  t[0] = (C125_RANGE){0x41000000, 0x81000000, 0x1000000, 0x02000000};
  t[1] = r[0]; /* out-of-order contiguous ranges merge */
  CHECK(C125Normalize(t, 2, &map));
  CHECK(map.Aperture[C125_MEM].Size == 0x2000000);
  t[0].Pci += 0x1000000; t[0].Cpu += 0x1000000;
  memset(&map, 0xa5, sizeof(map)); sentinel = map;
  CHECK(!C125Normalize(t, 2, &map)); /* disjoint same-class hole */
  CHECK(memcmp(&map, &sentinel, sizeof(map)) == 0);
  t[0] = r[0]; t[1] = r[1]; t[1].Cpu = t[0].Cpu;
  CHECK(!C125Normalize(t, 2, &map)); /* CPU overlap across classes */
  t[1] = r[1]; t[1].Pci = t[0].Pci;
  CHECK(!C125Normalize(t, 2, &map)); /* PCI overlap across classes */
  t[0] = r[0]; t[0].Size = 0;
  CHECK(!C125Normalize(t, 1, &map));
  t[0] = r[0]; t[0].Cpu = C125_MAX - 0xfff;
  CHECK(!C125Normalize(t, 1, &map));
  t[0] = r[0]; t[0].Pci = C125_MAX - 0xfff;
  CHECK(!C125Normalize(t, 1, &map));
  t[0] = r[0]; t[0].Flags |= 1;
  CHECK(!C125Normalize(t, 1, &map));
  t[0].Flags = 0;
  CHECK(!C125Normalize(t, 1, &map));
  t[0].Flags = 0x41000000;
  CHECK(!C125Normalize(t, 1, &map));
  t[0] = r[0]; t[0].Cpu += 0x1000;
  CHECK(!C125Normalize(t, 1, &map)); /* translation breaks BAR alignment */
  t[0] = (C125_RANGE){0x40000000, 0x40100000, 0x100000, 0x02000000};
  t[1] = (C125_RANGE){0x40100000, 0x40200000, 0x100000, 0x02000000};
  CHECK(!C125Normalize(t, 2, &map)); /* merged 2M alignment, 1M translation */
  t[0] = (C125_RANGE){0, 0x30000000, 0x10000, 0x01000000};
  CHECK(!C125Normalize(t, 1, &map)); /* I/O-only host */
  t[1] = r[0];
  CHECK(C125Normalize(t, 2, &map)); /* distinct PCI I/O and memory spaces */
  CHECK(map.Aperture[C125_IO].Cpu == 0x30000000);
  t[0] = (C125_RANGE){0x40000000, 0x20000000, 0x1000000, 0x02000000};
  CHECK(C125Normalize(t, 1, &map));
  CHECK(C125AllocateBar(&map, 0, 32, 0x1000, &pci, &cpu));
  CHECK(pci == 0x40000000 && cpu == 0x20000000); /* negative CPU-minus-PCI */
  CHECK(!C125Normalize(t, 0, &map));
  CHECK(!C125Normalize(t, C125_MAX_RANGES + 1, &map));
  CHECK(!C125DecodeRanges(NULL, 28, t, &n));
  CHECK(!C125DecodeRanges(bytes, 0, t, &n));
  CHECK(!C125DecodeRanges(bytes, 27, t, &n));
  CHECK(!C125DecodeRanges(bytes, 28 * (C125_MAX_RANGES + 1), t, &n));
  CHECK(C125DecodeRanges(bytes, 28, t, &n));
  CHECK(!C125Normalize(t, n, &map));
  CHECK(!C125Span(0, 0));
  CHECK(!C125Span(C125_MAX, 1));
  CHECK(C125Span(C125_MAX - 1, 1));
}

static void DeviceClasses(void)
{
  /* Two distinct crosvm shapes must both work, and they are not the same case:
   *
   *  - 0x02000000 is 32-bit memory space. PCI and CPU addresses are below
   *    4 GiB, so the window places 32-bit BARs directly.
   *  - 0x03000000 is 64-bit memory space. It may sit entirely below 4 GiB
   *    (the low 64-bit regression case) or span above it; the lower
   *    part still has to serve 32-bit BARs and the upper part 64-bit BARs.
   *
   * A parser that accepts one shape says nothing about the other.
   */
  C125_RANGE r[2];
  C125_MAP map;
  C125_U64 pci, cpu;

  /* (1) Pure 32-bit window, as advertised by the captured Samsung DT. */
  r[0] = (C125_RANGE){0x2C000000, 0x2C000000, 0x2000000, 0x02000000};
  CHECK(C125Normalize(r, 1, &map));
  CHECK(map.Aperture[C125_MEM].Size == 0x2000000);
  CHECK(map.Aperture[C125_MEM64].Size == 0);
  CHECK(map.Aperture[C125_PMEM].Size == 0);
  /* A 32-bit BAR is placeable; a 64-bit BAR that still fits the low window is
   * placed there too, which is correct because EDK2 allows a 64-bit BAR below
   * 4 GiB. It must never be handed an address >= 4 GiB from a 32-bit window. */
  CHECK(C125AllocateBar(&map, 0, 32, 0x100000, &pci, &cpu));
  CHECK(pci == 0x2C000000 && cpu == 0x2C000000);
  CHECK(C125AllocateBar(&map, 0, 64, 0x100000, &pci, &cpu));
  CHECK(pci == 0x2C100000 && pci < C125_4G);

  /* (2) 64-bit window entirely below 4 GiB: all of it serves 32-bit BARs. */
  r[0] = (C125_RANGE){0x10000000, 0x10000000, 0x10000000, 0x03000000};
  CHECK(C125Normalize(r, 1, &map));
  CHECK(map.Aperture[C125_MEM].Size == 0x10000000);
  CHECK(map.Aperture[C125_MEM64].Size == 0);
  CHECK(C125AllocateBar(&map, 0, 32, 0x1000, &pci, &cpu));
  CHECK(pci == 0x10000000);

  /* (3) 64-bit window that crosses 4 GiB: split, both halves usable. */
  r[0] = (C125_RANGE){0xF0000000ULL, 0xF0000000ULL, 0x20000000ULL, 0x03000000};
  CHECK(C125Normalize(r, 1, &map));
  CHECK(map.Aperture[C125_MEM].Pci == 0xF0000000ULL);
  CHECK(map.Aperture[C125_MEM].Size == 0x10000000ULL);       /* up to 4 GiB */
  CHECK(map.Aperture[C125_MEM64].Pci == 0x100000000ULL);
  CHECK(map.Aperture[C125_MEM64].Size == 0x10000000ULL);
  CHECK(C125AllocateBar(&map, 0, 32, 0x1000, &pci, &cpu));
  CHECK(pci == 0xF0000000ULL && pci < C125_4G);
  CHECK(C125AllocateBar(&map, 0, 64, 0x1000, &pci, &cpu));
  CHECK(pci == 0x100000000ULL && cpu == 0x100000000ULL);
  /* A 64-bit BAR must land in high space when one exists, must not overlap the
   * BAR already placed there, and must stay inside the aperture. */
  {
    C125_U64 firstPci = 0x100000000ULL;
    CHECK(C125AllocateBar(&map, 0, 64, 0x8000000, &pci, &cpu));
    CHECK(pci >= firstPci + 0x1000);                 /* no overlap */
    CHECK(pci + 0x8000000 <= map.Aperture[C125_MEM64].Pci +
                                 map.Aperture[C125_MEM64].Size);
    CHECK(cpu == pci + (map.Aperture[C125_MEM64].Cpu - map.Aperture[C125_MEM64].Pci));
  }

  /* (4) 64-bit window wholly above 4 GiB: no 32-bit space at all. This is the
   * PCI:MMIO32_EMPTY shape. Placement of 64-bit BARs must still succeed and
   * 32-bit placement must fail without inventing an address. */
  r[0] = (C125_RANGE){0x100000000ULL, 0x100000000ULL, 0x10000000ULL, 0x03000000};
  CHECK(C125Normalize(r, 1, &map));
  CHECK(map.Aperture[C125_MEM].Size == 0);
  CHECK(map.Aperture[C125_MEM64].Size == 0x10000000ULL);
  CHECK(!C125AllocateBar(&map, 0, 32, 0x1000, &pci, &cpu));
  CHECK(C125AllocateBar(&map, 0, 64, 0x1000, &pci, &cpu));
  CHECK(pci == 0x100000000ULL);

  /* (5) Windows-shaped host: 32-bit MMIO plus a 64-bit window above 4 GiB. */
  r[0] = (C125_RANGE){0x2C000000, 0x2C000000, 0x2000000, 0x02000000};
  r[1] = (C125_RANGE){0x180800000ULL, 0x180800000ULL, 0xFE7F800000ULL, 0x43000000};
  CHECK(C125Normalize(r, 2, &map));
  CHECK(map.Aperture[C125_MEM].Size == 0x2000000);
  CHECK(map.Aperture[C125_PMEM64].Size > 0);
  CHECK(C125AllocateBar(&map, 0, 32, 0x1000, &pci, &cpu));
  CHECK(pci == 0x2C000000);
  CHECK(C125AllocateBar(&map, 1, 64, 0x1000, &pci, &cpu));
  CHECK(pci >= C125_4G);

  printf("PASS device classes: 32-bit, 64-bit low, 64-bit crossing, 64-bit high\n");
}

int main(void)
{
  Config();
  LowAperture("Samsung-shaped", 0x10000000, 0x10000000);
  LowAperture("iQOO-shaped", 0xc0000000, 0x20000000);
  Ranges();
  DeviceClasses();
  printf("PASS policy: %u checks\n", Checks);
  return 0;
}
