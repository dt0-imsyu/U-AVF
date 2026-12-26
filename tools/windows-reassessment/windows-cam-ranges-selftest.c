#define GAS_TEST 1
#define GAS8 1
#define NO_RAW_DIAG 1
#include "uart-gas-shim.c"
#include "windows-cam-ranges.h"
#include <stdio.h>

#define CHECK(test) do { if (!(test)) { printf("Failed: %s\n", #test); return 1; } } while (0)

int main(int argc, char **argv)
{
  UINT8 original[298], aml[298];
  CHECK(argc == 2);
  FILE *input = fopen(argv[1], "rb");
  CHECK(input && fread(original, 1, sizeof original, input) == sizeof original);
  CHECK(fgetc(input) == EOF);
  fclose(input);
  copy(aml, original, sizeof aml);
  C125_CONFIG config = {0x2e000000, 0x1000000, 0, 0, C125_CAM};
  C125_MAP map = {0};
  C125_RANGE ranges[] = {
    {0x2c000000, 0x2c000000, 0x2000000, 0x02000000},
    {0x180800000, 0x180800000, 0xfe7f800000, 0x43000000}
  };
  CHECK(C125Normalize(ranges, 2, &map));
  CHECK(cam_ranges(aml, sizeof aml, &config, &map));
  CHECK(same(original, aml, sizeof aml));

  /* Actual high aperture from CID 2224, with a larger RAM configuration. */
  ranges[1].Cpu = ranges[1].Pci = 0x1c0000000;
  ranges[1].Size = 0xfe40000000;
  CHECK(C125Normalize(ranges, 2, &map));
  CHECK(cam_ranges(aml, sizeof aml, &config, &map));
  CHECK(checksum(aml, sizeof aml));
  CHECK(u64(aml+159) == 0x1c0000000 && u64(aml+167) == 0xffffffffff);
  CHECK(u64(aml+183) == 0xfe40000000);
  for (UINTN i = 0; i < sizeof aml; ++i)
    if (i != 9 && (i < 159 || i >= 167) && (i < 183 || i >= 191))
      CHECK(aml[i] == original[i]);

  config.Kind = C125_ECAM;
  CHECK(!cam_ranges(aml, sizeof aml, &config, &map));
  config.Kind = C125_CAM;
  CHECK(!cam_ranges(aml, sizeof aml - 1, &config, &map));
  map.Aperture[C125_MEM].Cpu++;
  CHECK(!cam_ranges(aml, sizeof aml, &config, &map));
  map.Aperture[C125_MEM].Cpu--;
  aml[145] ^= 1;
  fixsum(aml, sizeof aml);
  CHECK(!cam_ranges(aml, sizeof aml, &config, &map));
  puts("CAM_RANGES_SELFTEST=PASS");
  return 0;
}
