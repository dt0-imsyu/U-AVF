/* WCAM0001 contains one non-prefetchable DWORD and one prefetchable QWORD.
 * Update only the address fields of the validated, fixed AML template. */
#include <Library/Compat125.h>

static int cam_ranges(UINT8 *aml, UINTN length, const C125_CONFIG *config,
                      const C125_MAP *map)
{
  const C125_APERTURE *low = &map->Aperture[C125_MEM];
  const C125_APERTURE *high = &map->Aperture[C125_PMEM64];
  if (length != 298 || !same(aml, "SSDT", 4) || u32(aml+4) != length ||
      !same(aml+16, "WCAM0001", 8) || !checksum(aml, length) ||
      !same(aml+119, "\x87\x17\0\0\x0c\x01", 6) ||
      !same(aml+145, "\x8a\x2b\0\0\x0c\x07", 6) ||
      u32(aml+125) || u32(aml+137) || u64(aml+151) || u64(aml+175))
    return 0;

  /* Preserve the established bus, CAM base and identity translation contract. */
  if (!C125ConfigValid(config) || config->Kind != C125_CAM ||
      config->Base != 0x2e000000 || config->BusMin || config->BusMax ||
      map->Aperture[C125_IO].Size || map->Aperture[C125_PMEM].Size ||
      map->Aperture[C125_MEM64].Size || low->Cpu != low->Pci ||
      high->Cpu != high->Pci || !low->Size || !high->Size ||
      low->Size >= C125_4G || low->Cpu > C125_4G - low->Size ||
      high->Cpu < C125_4G || !C125Span(high->Cpu, high->Size) ||
      C125Overlap(low->Cpu, low->Size, config->Base, config->Size) ||
      C125Overlap(high->Cpu, high->Size, config->Base, config->Size))
    return 0;

  UINT32 low_end = (UINT32)(low->Cpu + low->Size - 1);
  UINT64 high_end = high->Cpu + high->Size - 1;
  copy(aml+129, &low->Cpu, 4);
  copy(aml+133, &low_end, 4);
  copy(aml+141, &low->Size, 4);
  copy(aml+159, &high->Cpu, 8);
  copy(aml+167, &high_end, 8);
  copy(aml+183, &high->Size, 8);
  fixsum(aml, (UINT32)length);
  return 1;
}
