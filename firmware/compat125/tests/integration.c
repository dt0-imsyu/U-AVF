/* SPDX-License-Identifier: BSD-2-Clause-Patent
 * Native fixtures compile the actual staged modules against EDK2 headers.
 * Only firmware services, MMIO, PCD storage and basic memory/string primitives
 * are mocked. libfdt parses real flattened blobs built by these fixtures.
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#undef NULL
#include <PiDxe.h>
#include <Library/BaseMemoryLib.h>
#include <Library/BaseLib.h>
#include <libfdt.h>

static unsigned Checks, MmioCalls;
static UINTN LastMmio;
static UINT64 ExpressBase, IoTranslation;
static BOOLEAN DisableEnumeration;
#define _PCD_GET_MODE_64_PcdPciExpressBaseAddress ExpressBase
#define _PCD_SET_MODE_64_S_PcdPciExpressBaseAddress(v) (ExpressBase = (v), EFI_SUCCESS)
#define _PCD_SET_MODE_64_S_PcdPciIoTranslation(v) (IoTranslation = (v), EFI_SUCCESS)
#define _PCD_SET_MODE_BOOL_S_PcdPciDisableBusEnumeration(v) \
  (DisableEnumeration = (v), EFI_SUCCESS)
#define CHECK(x) do { Checks++; if (!(x)) { \
  fprintf(stderr, "%s:%d: %s\n", __FILE__, __LINE__, #x); exit(1); \
} } while (0)

INTN EFIAPI AsciiStrCmp(CONST CHAR8 *a, CONST CHAR8 *b) { return strcmp(a, b); }
INTN EFIAPI CompareMem(CONST VOID *a, CONST VOID *b, UINTN n) { return memcmp(a, b, n); }
VOID *EFIAPI CopyMem(VOID *a, CONST VOID *b, UINTN n) { return memcpy(a, b, n); }
UINT8 EFIAPI MmioRead8(UINTN a) { MmioCalls++; LastMmio = a; return 0x12; }
UINT16 EFIAPI MmioRead16(UINTN a) { MmioCalls++; LastMmio = a; return 0x1234; }
UINT32 EFIAPI MmioRead32(UINTN a) { MmioCalls++; LastMmio = a; return 0x12345678; }
UINT8 EFIAPI MmioWrite8(UINTN a, UINT8 v) { MmioCalls++; LastMmio = a; return v; }
UINT16 EFIAPI MmioWrite16(UINTN a, UINT16 v) { MmioCalls++; LastMmio = a; return v; }
UINT32 EFIAPI MmioWrite32(UINTN a, UINT32 v) { MmioCalls++; LastMmio = a; return v; }
UINT16 EFIAPI ReadUnaligned16(CONST UINT16 *p) { UINT16 v; memcpy(&v, p, 2); return v; }
UINT32 EFIAPI ReadUnaligned32(CONST UINT32 *p) { UINT32 v; memcpy(&v, p, 4); return v; }
UINT16 EFIAPI WriteUnaligned16(UINT16 *p, UINT16 v) { memcpy(p, &v, 2); return v; }
UINT32 EFIAPI WriteUnaligned32(UINT32 *p, UINT32 v) { memcpy(p, &v, 4); return v; }

#include "../source/EmbeddedPkg/Drivers/FdtClientDxe/FdtClientDxe.c"
#include "../source/ArmVirtPkg/PrePi/FdtParser.c"
#include "../source/OvmfPkg/Library/BaseCachingPciExpressLib/PciExpressLib.c"
#include "../source/OvmfPkg/Fdt/FdtPciPcdProducerLib/FdtPciPcdProducerLib.c"
#include "../source/ArmVirtPkg/Library/ArmVirtPciHostBridgeUtilityLib/ArmVirtPciHostBridgeUtilityLib.c"
#include "../source/OvmfPkg/Fdt/FdtPciHostBridgeLib/FdtPciHostBridgeLib.c"

EFI_GUID gFdtClientProtocolGuid = FDT_CLIENT_PROTOCOL_GUID;
static EFI_BOOT_SERVICES Boot;
EFI_BOOT_SERVICES *gBS = &Boot;
static EFI_DXE_SERVICES Dxe;
EFI_DXE_SERVICES *gDS = &Dxe;
static EFI_STATUS LocateResult;

static EFI_STATUS EFIAPI Locate(EFI_GUID *guid, VOID *registration, VOID **interface)
{
  (void)guid; (void)registration;
  *interface = &mFdtClientProtocol;
  return LocateResult;
}

static EFI_STATUS EFIAPI AddSpace(EFI_GCD_MEMORY_TYPE type, EFI_PHYSICAL_ADDRESS base,
                                  UINT64 size, UINT64 capabilities)
{
  (void)type; (void)base; (void)size; (void)capabilities;
  return EFI_SUCCESS;
}

static EFI_STATUS EFIAPI SetSpace(EFI_PHYSICAL_ADDRESS base, UINT64 size, UINT64 attributes)
{
  (void)base; (void)size; (void)attributes;
  return EFI_SUCCESS;
}

static uint64_t Blob[8192];

static void NewTree(void)
{
  CHECK(fdt_create_empty_tree(Blob, sizeof(Blob)) == 0);
  CHECK(fdt_setprop_u32(Blob, 0, "#address-cells", 2) == 0);
  CHECK(fdt_setprop_u32(Blob, 0, "#size-cells", 2) == 0);
  mDeviceTreeBase = Blob;
}

static int Memory(int parent, const char *name, uint64_t base, uint64_t size)
{
  fdt64_t reg[2] = {cpu_to_fdt64(base), cpu_to_fdt64(size)};
  int node = fdt_add_subnode(Blob, parent, name);
  CHECK(node >= 0);
  CHECK(fdt_setprop_string(Blob, node, "device_type", "memory") == 0);
  CHECK(fdt_setprop(Blob, node, "reg", reg, sizeof(reg)) == 0);
  return node;
}

static void ExpectMemory(int ok, UINT64 base, UINT64 size)
{
  UINT64 b = 0xdead0000, s = 0xbeef0000;
  int actual = FindMemnode(Blob, &b, &s);
  if (actual != ok || b != (ok ? base : 0xdead0000) || s != (ok ? size : 0xbeef0000)) {
    fprintf(stderr, "  fixture mismatch: actual=%d base=0x%llx size=0x%llx "
            "expected ok=%d base=0x%llx size=0x%llx\n", actual,
            (unsigned long long)b, (unsigned long long)s, ok,
            (unsigned long long)base, (unsigned long long)size);
  }
  CHECK(actual == ok);
  CHECK(b == (ok ? base : 0xdead0000));
  CHECK(s == (ok ? size : 0xbeef0000));
}

static void MemoryFixtures(void)
{
  int node, reserved;
  fdt64_t many[4] = {cpu_to_fdt64(0x40000000), cpu_to_fdt64(0x1000000),
                    cpu_to_fdt64(0x50000000), cpu_to_fdt64(0x1000000)};
  fdt32_t narrow[2] = {cpu_to_fdt32(0x40000000), cpu_to_fdt32(0x20000000)};
  NewTree(); Memory(0, "memory@40000000", 0x40000000, 0x20000000);
  Memory(0, "memory@80000000", 0x80000000, 0x1000000);
  /* PrePi has one base/size pair, so the largest root bank is used. */
  ExpectMemory(1, 0x40000000, 0x20000000);
  NewTree(); node = Memory(0, "memory", 0x40000000, 0x20000000);
  CHECK(fdt_setprop(Blob, node, "reg", many, sizeof(many)) == 0);
  /* Several tuples in one reg are separate banks, not one spanning hole. */
  ExpectMemory(1, 0x40000000, 0x1000000);
  NewTree(); Memory(0, "memory", 0x40000000, 0x20000000);
  reserved = fdt_add_subnode(Blob, 0, "reserved-memory");
  CHECK(reserved >= 0);
  node = fdt_add_subnode(Blob, reserved, "hole@48000000");
  CHECK(node >= 0);
  CHECK(fdt_setprop(Blob, node, "reg", many, 16) == 0);
  ExpectMemory(1, 0x40000000, 0x20000000);
  CHECK(fdt_delprop(Blob, node, "reg") == 0);
  CHECK(fdt_setprop_u64(Blob, node, "size", 0x100000) == 0);
  /* A reserved region is still RAM; PrePi cannot punch a hole in one bank. */
  ExpectMemory(1, 0x40000000, 0x20000000);
  NewTree(); Memory(0, "memory", 0x40000000, 0x20000000);
  reserved = fdt_add_subnode(Blob, 0, "reserved-memory");
  CHECK(reserved >= 0);
  ExpectMemory(1, 0x40000000, 0x20000000); /* empty reservation container */
  NewTree(); Memory(0, "memory", 0x40000000, 0x20000000);
  CHECK(fdt_add_mem_rsv(Blob, 0x48000000, 0x100000) == 0);
  /* A populated reservation map must not hide the memory node. */
  ExpectMemory(1, 0x40000000, 0x20000000);
  NewTree(); Memory(0, "memory", 0x40000000, 0x20000000);
  ((struct fdt_header *)Blob)->off_mem_rsvmap = cpu_to_fdt32(0xfffffff8);
  /* RAM discovery does not read the reservation map, so a bad offset in it
   * cannot hide the memory node. */
  ExpectMemory(1, 0x40000000, 0x20000000);
  NewTree(); node = Memory(0, "memory", 0x40000000, 0x20000000);
  CHECK(fdt_setprop_string(Blob, node, "status", "disabled") == 0);
  ExpectMemory(0, 0, 0);
  CHECK(fdt_setprop_string(Blob, node, "status", "okay") == 0);
  ExpectMemory(1, 0x40000000, 0x20000000);
  CHECK(fdt_setprop(Blob, node, "reg", many, 15) == 0);
  ExpectMemory(0, 0, 0);
  NewTree(); Memory(0, "memory", 0x40000000, 0);
  ExpectMemory(0, 0, 0);
  NewTree(); Memory(0, "memory", UINT64_MAX - 0xfff, 0x1000);
  /* Base + size overflows, so the bank cannot be addressed. */
  ExpectMemory(0, 0, 0);
  NewTree(); Memory(0, "memory", 0x40000001, 0x100000);
  /* Unaligned base is skipped rather than rounded into neighbouring RAM. */
  ExpectMemory(0, 0, 0);
  NewTree(); node = fdt_add_subnode(Blob, 0, "bus");
  CHECK(node >= 0);
  Memory(node, "memory@40000000", 0x40000000, 0x20000000);
  ExpectMemory(0, 0, 0); /* nested bank needs ranges translation */
  NewTree(); node = Memory(0, "memory@80000000", 0x80000000, 0x20000000);
  CHECK(fdt_delprop(Blob, node, "device_type") == 0);
  ExpectMemory(1, 0x80000000, 0x20000000); /* unit-name fallback */
  node = fdt_add_subnode(Blob, 0, "m");
  CHECK(node >= 0);
  ExpectMemory(1, 0x80000000, 0x20000000); /* short names are not memory */
  NewTree(); node = Memory(0, "memory", 0, 0x1000000);
  CHECK(fdt_setprop_u32(Blob, 0, "#address-cells", 1) == 0);
  CHECK(fdt_setprop_u32(Blob, 0, "#size-cells", 1) == 0);
  node = fdt_path_offset(Blob, "/memory");
  CHECK(fdt_setprop(Blob, node, "reg", narrow, sizeof(narrow)) == 0);
  ExpectMemory(1, 0x40000000, 0x20000000);
  CHECK(fdt_setprop_u32(Blob, 0, "#address-cells", 3) == 0);
  ExpectMemory(0, 0, 0);
  NewTree(); Memory(0, "memory", 0, 0x1000000);
  ((struct fdt_header *)Blob)->magic = 0;
  ExpectMemory(0, 0, 0);
  puts("PASS actual PrePi memory parser: banks, holes, reservation map, malformed input");
}

static int HostAt(int parent, int ecam, unsigned bus)
{
  fdt64_t reg[2] = {cpu_to_fdt64(0x10000000),
                    cpu_to_fdt64(ecam ? 0x200000 : 0x20000)};
  fdt32_t buses[2] = {cpu_to_fdt32(bus), cpu_to_fdt32(bus + 1)};
  fdt32_t ranges[7] = {cpu_to_fdt32(0x03000000), 0, cpu_to_fdt32(0xc0000000),
                      0, cpu_to_fdt32(0xc0000000), 0, cpu_to_fdt32(0x20000000)};
  int node = fdt_add_subnode(Blob, parent, "pci@10000000");
  CHECK(node >= 0);
  CHECK(fdt_setprop_string(Blob, node, "compatible",
        ecam ? "pci-host-ecam-generic" : "pci-host-cam-generic") == 0);
  CHECK(fdt_setprop_u32(Blob, node, "#address-cells", 3) == 0);
  CHECK(fdt_setprop_u32(Blob, node, "#size-cells", 2) == 0);
  CHECK(fdt_setprop(Blob, node, "reg", reg, sizeof(reg)) == 0);
  CHECK(fdt_setprop(Blob, node, "bus-range", buses, sizeof(buses)) == 0);
  CHECK(fdt_setprop(Blob, node, "ranges", ranges, sizeof(ranges)) == 0);
  return node;
}

static int Host(int ecam, unsigned bus) { return HostAt(0, ecam, bus); }

static void ExpectHostFailure(void)
{
  C125_CONFIG config = {0}, sentinel = config;
  C125_MAP map = {0}, original = map;
  UINTN count = 123;
  CHECK(EFI_ERROR(C125ReadHost(&mFdtClientProtocol, &config, &map)));
  CHECK(memcmp(&config, &sentinel, sizeof(config)) == 0);
  CHECK(memcmp(&map, &original, sizeof(map)) == 0);
  CHECK(EFI_ERROR(FdtPciPcdProducerLibConstructor()));
  CHECK(DisableEnumeration && ExpressBase == 0);
  CHECK(EFI_ERROR(PciExpressLibInitialize()));
  MmioCalls = 0;
  CHECK(PciExpressRead32(0) == MAX_UINT32);
  CHECK(PciExpressWrite32(0, 1) == MAX_UINT32);
  CHECK(MmioCalls == 0);
  CHECK(PciHostBridgeGetRootBridges(&count) == NULL && count == 0);
}

static void PciFixtures(void)
{
  int node, second;
  unsigned ecam;
  C125_CONFIG config;
  C125_MAP map;
  UINTN count;
  PCI_ROOT_BRIDGE *root;
  fdt32_t ranges[14] = {cpu_to_fdt32(0x02000000), 0, cpu_to_fdt32(0x40000000),
    0, cpu_to_fdt32(0x80000000), 0, cpu_to_fdt32(0x1000000),
    cpu_to_fdt32(0x42000000), 0, cpu_to_fdt32(0x50000000),
    0, cpu_to_fdt32(0x90000000), 0, cpu_to_fdt32(0x1000000)};
  char buffer[32];
  for (ecam = 0; ecam < 2; ecam++) {
    NewTree(); Host(ecam, 5);
    CHECK(C125ReadHost(&mFdtClientProtocol, &config, &map) == EFI_SUCCESS);
    CHECK(config.Kind == (ecam ? C125_ECAM : C125_CAM));
    CHECK(map.Aperture[C125_MEM].Size == 0x20000000);
    CHECK(map.Aperture[C125_MEM64].Size == 0);
    CHECK(FdtPciPcdProducerLibConstructor() == EFI_SUCCESS);
    CHECK(!DisableEnumeration && ExpressBase == 0x10000000);
    CHECK(PciExpressLibInitialize() == EFI_SUCCESS);
    MmioCalls = 0;
    CHECK(PciExpressRead32((6U << 20) | (31U << 15) | (7U << 12) | 252) == 0x12345678);
    CHECK(LastMmio == ExpressBase + (ecam ? 0x1ff0fc : 0x1fffc));
    CHECK(MmioCalls == 1);
    CHECK(PciExpressRead32(4U << 20) == MAX_UINT32);
    CHECK(PciExpressRead16((5U << 20) | 3) == MAX_UINT16);
    CHECK(PciExpressRead32(7U << 20) == MAX_UINT32);
    CHECK(PciExpressRead8((5U << 20) | (1U << 28)) == MAX_UINT8);
    CHECK(MmioCalls == 1);
    CHECK(PciExpressWrite32((5U << 20) | 4, 0x55) == 0x55);
    CHECK(LastMmio == ExpressBase + 4 && MmioCalls == 2);
    if (!ecam) {
      CHECK(PciExpressRead8((5U << 20) | 256) == MAX_UINT8);
      CHECK(PciExpressReadBuffer((5U << 20) | 252, 8, buffer) == 0);
      CHECK(PciExpressWriteBuffer((5U << 20) | 252, 8, buffer) == 0);
      CHECK(MmioCalls == 2);
    } else {
      CHECK(PciExpressRead32((5U << 20) | 4092) == 0x12345678);
      CHECK(LastMmio == ExpressBase + 4092);
      CHECK(PciExpressReadBuffer((5U << 20) | 4092, 8, buffer) == 0);
    }
    root = PciHostBridgeGetRootBridges(&count);
    CHECK(root != NULL && count == 1);
    CHECK(root->Bus.Base == 5 && root->Bus.Limit == 6);
    CHECK(root->NoExtendedConfigSpace == !ecam);
    CHECK(root->Mem.Base == 0xc0000000 && root->Mem.Limit == 0xdfffffff);
    CHECK(root->MemAbove4G.Base == MAX_UINT64 && root->MemAbove4G.Limit == 0);
    CHECK((root->AllocationAttributes & EFI_PCI_HOST_BRIDGE_COMBINE_MEM_PMEM) != 0);
  }
  NewTree(); node = Host(0, 0);
  CHECK(fdt_setprop(Blob, node, "ranges", ranges, sizeof(ranges)) == 0);
  CHECK(FdtPciPcdProducerLibConstructor() == EFI_SUCCESS);
  root = PciHostBridgeGetRootBridges(&count);
  CHECK(root != NULL && root->Mem.Base == 0x40000000 && root->PMem.Base == 0x50000000);
  CHECK((root->AllocationAttributes & EFI_PCI_HOST_BRIDGE_COMBINE_MEM_PMEM) == 0);
  CHECK(root->Mem.Translation == (UINT64)0 - 0x40000000);
  CHECK(root->PMem.Translation == (UINT64)0 - 0x40000000);
  CHECK(root->Mem.Base - root->Mem.Translation == 0x80000000);
  /* I/O and memory can have different translations. PCD and aperture use
   * opposite signs; utility code must retain both without aliases. */
  NewTree(); node = Host(0, 0);
  ranges[0] = cpu_to_fdt32(0x01000000);
  ranges[2] = 0; ranges[4] = cpu_to_fdt32(0x30000000);
  ranges[6] = cpu_to_fdt32(0x10000);
  CHECK(fdt_setprop(Blob, node, "ranges", ranges, sizeof(ranges)) == 0);
  CHECK(FdtPciPcdProducerLibConstructor() == EFI_SUCCESS);
  CHECK(IoTranslation == 0x30000000);
  root = PciHostBridgeGetRootBridges(&count);
  CHECK(root != NULL && root->Io.Base == 0 && root->Io.Limit == 0xffff);
  CHECK(root->Io.Translation == (UINT64)0 - 0x30000000);
  CHECK(root->PMem.Translation == (UINT64)0 - 0x40000000);
  /* 64-bit prefetchable range stays in its own high aperture. */
  ranges[7] = cpu_to_fdt32(0x43000000);
  ranges[8] = cpu_to_fdt32(1); ranges[9] = 0;
  ranges[10] = cpu_to_fdt32(2); ranges[11] = 0;
  CHECK(fdt_setprop(Blob, node, "ranges", ranges, sizeof(ranges)) == 0);
  CHECK(FdtPciPcdProducerLibConstructor() == EFI_SUCCESS);
  root = PciHostBridgeGetRootBridges(&count);
  CHECK(root != NULL && root->PMemAbove4G.Base == 0x100000000ULL);
  CHECK(root->PMem.Base == MAX_UINT64 && root->PMem.Limit == 0);
  CHECK(root->PMemAbove4G.Translation == (UINT64)0 - 0x100000000ULL);
  CHECK((root->AllocationAttributes & EFI_PCI_HOST_BRIDGE_MEM64_DECODE) != 0);
  ranges[0] = cpu_to_fdt32(0x02000000); ranges[2] = cpu_to_fdt32(0x40000000);
  ranges[4] = cpu_to_fdt32(0x80000000); ranges[6] = cpu_to_fdt32(0x1000000);
  /* Repeated publication must not retain previous aperture fields. */
  NewTree(); Host(0, 0);
  CHECK(FdtPciPcdProducerLibConstructor() == EFI_SUCCESS);
  root = PciHostBridgeGetRootBridges(&count);
  CHECK(root != NULL && root->PMem.Base == MAX_UINT64 && root->Mem.Translation == 0);
  NewTree(); node = Host(0, 0);
  CHECK(fdt_setprop(Blob, node, "ranges", ranges, 27) == 0);
  ExpectHostFailure();
  NewTree(); node = Host(0, 0);
  CHECK(fdt_setprop_u32(Blob, node, "#address-cells", 2) == 0);
  ExpectHostFailure();
  NewTree(); node = Host(0, 0);
  CHECK(fdt_delprop(Blob, node, "bus-range") == 0);
  ExpectHostFailure();
  NewTree(); node = Host(0, 255); /* end bus 256 */
  ExpectHostFailure();
  NewTree(); node = fdt_add_subnode(Blob, 0, "bus");
  CHECK(node >= 0);
  HostAt(node, 0, 0);
  ExpectHostFailure(); /* nested CPU address translation not implemented */
  NewTree(); node = Host(0, 0);
  CHECK(fdt_setprop(Blob, node, "compatible", "pci-host-cam-generic", 20 - 1) == 0);
  ExpectHostFailure(); /* unterminated compatible string */
  NewTree(); node = Host(0, 0);
  CHECK(fdt_setprop(Blob, node, "compatible", "pci-host-cam-generic\0x",
        sizeof("pci-host-cam-generic\0x") - 1) == 0);
  ExpectHostFailure(); /* valid prefix must not hide an unterminated tail */
  NewTree(); Host(0, 0);
  second = fdt_add_subnode(Blob, 0, "pci@20000000");
  CHECK(second >= 0);
  CHECK(fdt_setprop_string(Blob, second, "compatible", "pci-host-cam-generic") == 0);
  ExpectHostFailure();
  NewTree(); node = Host(0, 0);
  CHECK(fdt_setprop(Blob, node, "compatible",
        "pci-host-cam-generic\0pci-host-ecam-generic",
        sizeof("pci-host-cam-generic\0pci-host-ecam-generic")) == 0);
  ExpectHostFailure();
  NewTree(); node = Host(0, 0);
  ranges[2] = cpu_to_fdt32(0x10000000); ranges[4] = cpu_to_fdt32(0x10000000);
  CHECK(fdt_setprop(Blob, node, "ranges", ranges, 28) == 0);
  ExpectHostFailure(); /* config overlaps CPU MMIO */
  NewTree(); Host(0, 0);
  LocateResult = EFI_NOT_FOUND;
  CHECK(EFI_ERROR(FdtPciPcdProducerLibConstructor()));
  CHECK(DisableEnumeration && ExpressBase == 0);
  CHECK(EFI_ERROR(PciExpressLibInitialize()));
  LocateResult = EFI_SUCCESS;
  puts("PASS actual PCI FDT client, producer, access library and root bridge modules");
}

static void Ipa2575LowMmioFixture(void)
{
  C125_CONFIG config;
  C125_MAP map;
  UINTN count;
  PCI_ROOT_BRIDGE *root;
  unsigned ecam;
  const fdt64_t reg[] = {cpu_to_fdt64(0x2e000000), cpu_to_fdt64(0x01000000)};
  const fdt32_t buses[] = {0, 0};
  const fdt32_t ranges[] = {cpu_to_fdt32(0x03000000), 0, cpu_to_fdt32(0x2c000000),
                            0, cpu_to_fdt32(0x2c000000), 0, cpu_to_fdt32(0x02000000)};
  for (ecam = 0; ecam < 2; ++ecam) {
    NewTree();
    int node = Host(ecam, 0);
    CHECK(fdt_setprop(Blob, node, "reg", reg, sizeof(reg)) == 0);
    CHECK(fdt_setprop(Blob, node, "bus-range", buses, sizeof(buses)) == 0);
    CHECK(fdt_setprop(Blob, node, "ranges", ranges, sizeof(ranges)) == 0);
    CHECK(C125ReadHost(&mFdtClientProtocol, &config, &map) == EFI_SUCCESS);
    CHECK(config.Kind == (ecam ? C125_ECAM : C125_CAM));
    CHECK(map.Aperture[C125_MEM].Size == 0x02000000 && map.Aperture[C125_MEM64].Size == 0);
    CHECK(FdtPciPcdProducerLibConstructor() == EFI_SUCCESS && ExpressBase == 0x2e000000);
    root = PciHostBridgeGetRootBridges(&count);
    CHECK(root != NULL && count == 1 && root->Bus.Base == 0 && root->Bus.Limit == 0);
    CHECK(root->Mem.Base == 0x2c000000 && root->Mem.Limit == 0x2dffffff && root->Mem.Translation == 0);
    CHECK(root->MemAbove4G.Base == MAX_UINT64 && root->MemAbove4G.Limit == 0);
    PciHostBridgeFreeRootBridges(root, count);
  }
  puts("PASS iPA2575 low MMIO64 range is usable as MMIO32");
}

int main(void)
{
  Boot.LocateProtocol = Locate;
  Dxe.AddMemorySpace = AddSpace;
  Dxe.SetMemorySpaceAttributes = SetSpace;
  MemoryFixtures();
  PciFixtures();
  Ipa2575LowMmioFixture();
  printf("PASS integration: %u checks\n", Checks);
  return 0;
}
