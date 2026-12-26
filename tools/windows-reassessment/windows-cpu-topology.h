#ifndef WINDOWS_CPU_TOPOLOGY_H
#define WINDOWS_CPU_TOPOLOGY_H

/* Dynamic ARM64 CPU topology & cache publisher for Windows ACPI (ACPI 6.3).
 * 1) Reads /cpus/cpu@* (reg, capacity-dmips-mhz) from the live FDT blob.
 * 2) Populates MADT GICC.ProcessorPowerEfficiencyClass (offset 76) on
 *    heterogeneous SoCs (e.g. 4x A720 -> 0, 3x X4 -> 1, 1x X925 -> 2).
 * 3) Installs a valid PPTT (rev 2) when absent: 1 Physical Package wrapping
 *    all GICC leaf cores with shared L3 cache geometry read from CLIDR/CCSIDR.
 */

#define WCT_MAX_CPUS 64

typedef struct {
  UINT64 mpidr;
  UINT32 capacity;
  UINT8  has_cap;
} WCT_FDT_CPU;

typedef struct {
  UINT32 line_size;
  UINT32 num_sets;
  UINT32 assoc;
  UINT32 size_bytes;
  UINT8  valid;
} WCT_L3_INFO;

static UINT32 wct_be32(const UINT8 *p) {
  return ((UINT32)p[0] << 24) | ((UINT32)p[1] << 16) | ((UINT32)p[2] << 8) | (UINT32)p[3];
}
static UINT64 wct_be64(const UINT8 *p) {
  return ((UINT64)wct_be32(p) << 32) | (UINT64)wct_be32(p + 4);
}
static void wct_put16(UINT8 *p, UINT16 v) { p[0] = (UINT8)v; p[1] = (UINT8)(v >> 8); }
static void wct_put32(UINT8 *p, UINT32 v) {
  p[0] = (UINT8)v; p[1] = (UINT8)(v >> 8); p[2] = (UINT8)(v >> 16); p[3] = (UINT8)(v >> 24);
}
static int wct_streq(const char *a, const char *b) {
  while (*a && *b) { if (*a++ != *b++) return 0; }
  return *a == 0 && *b == 0;
}
static int wct_starts_with(const char *s, const char *pfx) {
  while (*pfx) { if (*s++ != *pfx++) return 0; }
  return 1;
}

static UINT32 wct_parse_fdt_cpus(const UINT8 *fdt, WCT_FDT_CPU *out_cpus, UINT32 max_cpus) {
  if (!fdt || wct_be32(fdt) != 0xD00DFEEDu) return 0;
  UINT32 totalsize = wct_be32(fdt + 4);
  UINT32 off_struct = wct_be32(fdt + 8);
  UINT32 off_strings = wct_be32(fdt + 12);
  UINT32 size_strings = wct_be32(fdt + 32);
  UINT32 size_struct = wct_be32(fdt + 36);
  if (totalsize < 40 || off_struct >= totalsize || off_strings >= totalsize) return 0;
  if (off_struct + size_struct > totalsize || off_strings + size_strings > totalsize) return 0;

  const UINT8 *p = fdt + off_struct;
  const UINT8 *end = p + size_struct;
  const char *strings = (const char *)(fdt + off_strings);

  int depth = 0;
  int in_cpus = 0;
  int in_cpu_node = 0;
  UINT32 cpus_addr_cells = 1;
  WCT_FDT_CPU cur = {0, 0, 0};
  int cur_has_reg = 0;
  UINT32 count = 0;

  while (p + 4 <= end) {
    UINT32 tok = wct_be32(p);
    p += 4;
    if (tok == 1u) { /* FDT_BEGIN_NODE */
      const char *name = (const char *)p;
      UINTN slen = 0;
      while (p + slen < end && name[slen] != 0) slen++;
      if (p + slen >= end) break;
      p += (slen + 4u) & ~3u;
      depth++;
      if (depth == 2 && wct_streq(name, "cpus")) {
        in_cpus = 1;
        cpus_addr_cells = 1;
      } else if (depth == 3 && in_cpus && (wct_streq(name, "cpu") || wct_starts_with(name, "cpu@"))) {
        in_cpu_node = 1;
        cur.mpidr = 0; cur.capacity = 0; cur.has_cap = 0;
        cur_has_reg = 0;
      }
    } else if (tok == 2u) { /* FDT_END_NODE */
      if (depth == 3 && in_cpu_node) {
        if (cur_has_reg && count < max_cpus) {
          out_cpus[count++] = cur;
        }
        in_cpu_node = 0;
      } else if (depth == 2 && in_cpus) {
        in_cpus = 0;
      }
      if (depth > 0) depth--;
    } else if (tok == 3u) { /* FDT_PROP */
      if (p + 8 > end) break;
      UINT32 plen = wct_be32(p);
      UINT32 nameoff = wct_be32(p + 4);
      p += 8;
      if (p + plen > end) break;
      const UINT8 *val = p;
      p += (plen + 3u) & ~3u;
      if (nameoff >= size_strings) continue;
      const char *pname = strings + nameoff;
      if (depth == 2 && in_cpus && wct_streq(pname, "#address-cells") && plen == 4) {
        cpus_addr_cells = wct_be32(val);
      } else if (depth == 3 && in_cpu_node) {
        if (wct_streq(pname, "reg")) {
          if (cpus_addr_cells == 2 && plen >= 8) {
            cur.mpidr = wct_be64(val) & 0xFF00FFFFFFULL;
            cur_has_reg = 1;
          } else if (plen >= 4) {
            cur.mpidr = (UINT64)wct_be32(val) & 0xFFFFFFULL;
            cur_has_reg = 1;
          }
        } else if (wct_streq(pname, "capacity-dmips-mhz") && plen == 4) {
          cur.capacity = wct_be32(val);
          cur.has_cap = 1;
        }
      }
    } else if (tok == 4u) { /* FDT_NOP */
      continue;
    } else if (tok == 9u) { /* FDT_END */
      break;
    } else {
      break;
    }
  }
  return count;
}

static int wct_apply_madt_efficiency(
    UINT8 *madt, UINT32 madt_len,
    const WCT_FDT_CPU *fdt_cpus, UINT32 fdt_count,
    UINT32 *out_uids, UINT32 max_uids, UINT32 *out_classes)
{
  if (!madt || madt_len < 44 || !same(madt, "APIC", 4) || !checksum(madt, madt_len)) return -1;

  /* Collect unique sorted capacities from FDT CPUs */
  UINT32 uniq[WCT_MAX_CPUS];
  UINT32 nuniq = 0;
  for (UINT32 i = 0; i < fdt_count; i++) {
    if (!fdt_cpus[i].has_cap || fdt_cpus[i].capacity == 0) continue;
    int seen = 0;
    for (UINT32 j = 0; j < nuniq; j++) {
      if (uniq[j] == fdt_cpus[i].capacity) { seen = 1; break; }
    }
    if (!seen && nuniq < WCT_MAX_CPUS) uniq[nuniq++] = fdt_cpus[i].capacity;
  }
  /* Simple insertion sort ascending: lowest capacity -> effClass 0, highest -> max */
  for (UINT32 i = 1; i < nuniq; i++) {
    UINT32 key = uniq[i];
    UINT32 j = i;
    while (j > 0 && uniq[j - 1] > key) { uniq[j] = uniq[j - 1]; j--; }
    uniq[j] = key;
  }
  if (out_classes) *out_classes = nuniq;

  UINT32 gicc_count = 0;
  int modified = 0;
  UINT32 off = 44;
  while (off + 2 <= madt_len) {
    UINT8 type = madt[off];
    UINT8 elen = madt[off + 1];
    if (elen < 2 || off + elen > madt_len) break;
    if (type == 0x0B && elen >= 76) {
      UINT32 uid = u32(madt + off + 8);
      UINT64 mpidr = u64(madt + off + 68) & 0xFF00FFFFFFULL;
      if (gicc_count < max_uids) out_uids[gicc_count] = uid;

      if (nuniq >= 2 && elen >= 77) {
        UINT32 cap = 0;
        int matched = 0;
        for (UINT32 k = 0; k < fdt_count; k++) {
          if (fdt_cpus[k].has_cap && fdt_cpus[k].mpidr == mpidr) {
            cap = fdt_cpus[k].capacity; matched = 1; break;
          }
        }
        if (!matched && gicc_count < fdt_count && fdt_cpus[gicc_count].has_cap) {
          cap = fdt_cpus[gicc_count].capacity; matched = 1;
        }
        if (matched) {
          UINT8 eff = 0;
          for (UINT32 c = 0; c < nuniq; c++) {
            if (uniq[c] == cap) { eff = (UINT8)c; break; }
          }
          if (madt[off + 76] != eff) {
            madt[off + 76] = eff;
            modified = 1;
          }
        }
      }
      gicc_count++;
    }
    off += elen;
  }
  if (modified) fixsum(madt, madt_len);
  return (int)gicc_count;
}

static UINT32 wct_build_pptt(
    UINT8 *buf, UINT32 cap,
    const UINT32 *uids, UINT32 ncpu,
    const WCT_L3_INFO *l3)
{
  if (ncpu == 0 || ncpu > WCT_MAX_CPUS) return 0;
  int has_l3 = (l3 && l3->valid && l3->size_bytes >= 262144u &&
                l3->line_size >= 16u && l3->line_size <= 256u) ? 1 : 0;
  UINT32 l3_off = 36u;
  UINT32 pkg_off = has_l3 ? (36u + 24u) : 36u;
  UINT32 pkg_len = has_l3 ? 24u : 20u;
  UINT32 total = pkg_off + pkg_len + ncpu * 20u;
  if (total > cap) return 0;

  for (UINT32 i = 0; i < total; i++) buf[i] = 0;
  /* ACPI Description Header (36 bytes) */
  copy(buf + 0, "PPTT", 4);
  wct_put32(buf + 4, total);
  buf[8] = 2; /* Revision 2 (ACPI 6.3) */
  copy(buf + 10, "UAVF  ", 6);
  copy(buf + 16, "UPPTT001", 8);
  wct_put32(buf + 24, 1);
  copy(buf + 28, "UAVF", 4);
  wct_put32(buf + 32, 1);

  /* Optional Shared L3 Cache Structure (Type 1, 24 bytes) */
  if (has_l3) {
    UINT8 *c = buf + l3_off;
    c[0] = 1;  /* Type: Cache Type Structure */
    c[1] = 24; /* Length */
    wct_put32(c + 4, 0x7Fu); /* All geometry fields valid */
    wct_put32(c + 8, 0u);    /* NextLevelOfCache = none */
    wct_put32(c + 12, l3->size_bytes);
    wct_put32(c + 16, l3->num_sets);
    c[20] = (l3->assoc > 255u) ? 255u : (UINT8)l3->assoc;
    c[21] = 0x0Au; /* Read+Write allocate (2) | Unified (2<<2) | Write-Back (0<<4) */
    wct_put16(c + 22, (UINT16)l3->line_size);
  }

  /* Physical Package Node (Type 0, 20 or 24 bytes) */
  UINT8 *pkg = buf + pkg_off;
  pkg[0] = 0;
  pkg[1] = (UINT8)pkg_len;
  wct_put32(pkg + 4, 0x01u); /* Physical Package = 1, Identical = 0 (hetero) */
  wct_put32(pkg + 8, 0u);    /* Parent = 0 (root) */
  wct_put32(pkg + 12, 0u);   /* AcpiProcessorId = unused */
  wct_put32(pkg + 16, has_l3 ? 1u : 0u);
  if (has_l3) wct_put32(pkg + 20, l3_off);

  /* Leaf Core Nodes (Type 0, 20 bytes each) */
  UINT32 cur_off = pkg_off + pkg_len;
  for (UINT32 i = 0; i < ncpu; i++) {
    UINT8 *node = buf + cur_off;
    node[0] = 0;
    node[1] = 20;
    wct_put32(node + 4, 0x0Au); /* ACPI Processor ID Valid (bit1) | Node is Leaf (bit3) */
    wct_put32(node + 8, pkg_off);
    wct_put32(node + 12, uids[i]);
    wct_put32(node + 16, 0u);   /* Private L1/L2 read natively from each core's CCSIDR_EL1 */
    cur_off += 20u;
  }

  fixsum(buf, total);
  return total;
}

#ifndef GAS_TEST
static void wct_probe_arm64_l3(WCT_L3_INFO *l3) {
  l3->valid = 0;
  UINT64 clidr = 0;
  __asm__ volatile("mrs %0, clidr_el1" : "=r"(clidr));
  /* Ctype3 is bits [8:6]: 4 = Unified cache */
  UINT32 ctype3 = (UINT32)((clidr >> 6) & 7u);
  if (ctype3 != 4u && ctype3 != 2u) return;

  UINT64 mmfr2 = 0;
  __asm__ volatile("mrs %0, id_aa64mmfr2_el1" : "=r"(mmfr2));
  UINT32 ccidx = (UINT32)((mmfr2 >> 20) & 0xFu);

  UINT64 csselr = (2ULL << 1) | 0ULL; /* Level 3 (index 2), Data/Unified */
  UINT64 ccsidr = 0;
  __asm__ volatile(
    "msr csselr_el1, %1\n"
    "isb\n"
    "mrs %0, ccsidr_el1\n"
    : "=r"(ccsidr) : "r"(csselr) : "memory");

  UINT32 line_size = 1u << ((UINT32)(ccsidr & 7u) + 4u);
  UINT32 assoc, num_sets;
  if (ccidx >= 1u) {
    assoc = (UINT32)((ccsidr >> 3) & 0x1FFFFFu) + 1u;
    num_sets = (UINT32)((ccsidr >> 32) & 0xFFFFFFu) + 1u;
  } else {
    assoc = (UINT32)((ccsidr >> 3) & 0x3FFu) + 1u;
    num_sets = (UINT32)((ccsidr >> 13) & 0x7FFFu) + 1u;
  }
  UINT64 total = (UINT64)line_size * (UINT64)assoc * (UINT64)num_sets;
  if (line_size >= 16u && line_size <= 256u && total >= 262144ULL && total <= 268435456ULL) {
    l3->line_size = line_size;
    l3->assoc = assoc;
    l3->num_sets = num_sets;
    l3->size_bytes = (UINT32)total;
    l3->valid = 1;
  }
}

static void install_cpu_topology(void) {
  EFI_GUID fdt_tbl_guid = {0xb1b621d5, 0xf19c, 0x41a5, {0x83, 0x0b, 0xd9, 0x15, 0x2c, 0x69, 0xaa, 0xe0}};
  UINT8 *rsdp = 0;
  const UINT8 *fdt = 0;
  for (UINTN i = 0; i < st->NumberOfTableEntries; i++) {
    if (same(&st->ConfigurationTable[i].VendorGuid, &acpi_guid, 16))
      rsdp = st->ConfigurationTable[i].VendorTable;
    if (same(&st->ConfigurationTable[i].VendorGuid, &fdt_tbl_guid, 16))
      fdt = st->ConfigurationTable[i].VendorTable;
  }
  if (!rsdp || !same(rsdp, "RSD PTR ", 8) || !checksum(rsdp, 20) || rsdp[15] < 2) return;
  UINT8 *xsdt = (UINT8 *)(UINTN)u64(rsdp + 24);
  if (!xsdt || !same(xsdt, "XSDT", 4)) return;
  UINT32 xlen = u32(xsdt + 4);
  if (xlen < 36 || xlen > 4096 || (xlen - 36) % 8 || !checksum(xsdt, xlen)) return;

  UINT8 *madt = 0;
  int has_pptt = 0;
  for (UINT32 j = 36; j < xlen; j += 8) {
    UINT8 *t = (UINT8 *)(UINTN)u64(xsdt + j);
    if (!t) continue;
    if (same(t, "APIC", 4)) madt = t;
    if (same(t, "PPTT", 4)) has_pptt = 1;
  }
  if (!madt) return;

  WCT_FDT_CPU fdt_cpus[WCT_MAX_CPUS];
  UINT32 fdt_count = wct_parse_fdt_cpus(fdt, fdt_cpus, WCT_MAX_CPUS);
  UINT32 uids[WCT_MAX_CPUS];
  UINT32 classes = 0;
  int ncpu = wct_apply_madt_efficiency(madt, u32(madt + 4), fdt_cpus, fdt_count, uids, WCT_MAX_CPUS, &classes);
  if (ncpu <= 0) return;

  out(classes >= 2 ? "WG:MADT_EFF=HETERO\r\n" : "WG:MADT_EFF=HOMO\r\n");

  if (!has_pptt) {
    EFI_GUID acpi_proto_guid = EFI_ACPI_TABLE_PROTOCOL_GUID;
    EFI_ACPI_TABLE_PROTOCOL *acpi = 0;
    if (!EFI_ERROR(st->BootServices->LocateProtocol(&acpi_proto_guid, 0, (void **)&acpi)) && acpi) {
      WCT_L3_INFO l3 = {0, 0, 0, 0, 0};
      wct_probe_arm64_l3(&l3);
      UINT8 pptt_buf[36 + 24 + 24 + WCT_MAX_CPUS * 20];
      UINT32 pptt_len = wct_build_pptt(pptt_buf, sizeof(pptt_buf), uids, (UINT32)ncpu, &l3);
      UINTN key = 0;
      if (pptt_len > 0 && !EFI_ERROR(acpi->InstallAcpiTable(acpi, pptt_buf, pptt_len, &key))) {
        out(l3.valid ? "WG:PPTT=INSTALLED_L3\r\n" : "WG:PPTT=INSTALLED_NOL3\r\n");
      } else {
        out("WG:PPTT=INSTALL_FAIL\r\n");
      }
    }
  }
}
#endif

#endif
