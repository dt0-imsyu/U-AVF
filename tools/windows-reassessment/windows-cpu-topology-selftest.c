#include <stdio.h>
#include <string.h>
#include <stdint.h>
#undef NULL
#include <Uefi.h>

#define GAS_TEST 1
static UINT32 u32(const UINT8 *p) { return p[0]|((UINT32)p[1]<<8)|((UINT32)p[2]<<16)|((UINT32)p[3]<<24); }
static UINT64 u64(const UINT8 *p) { return u32(p)|((UINT64)u32(p+4)<<32); }
static int same(const void *a,const void *b,UINTN n) { const UINT8 *x=a,*y=b; while(n--) if(*x++!=*y++) return 0; return 1; }
static void copy(void *a,const void *b,UINTN n) { UINT8 *x=a; const UINT8 *y=b; while(n--) *x++=*y++; }
static int checksum(UINT8 *p,UINT32 n) { UINT8 s=0; while(n--) s+=*p++; return s==0; }
static void fixsum(UINT8 *p,UINT32 n) { p[9]=0; UINT8 s=0; for(UINT32 i=0;i<n;i++)s+=p[i];p[9]=(UINT8)-s; }

#include "windows-cpu-topology.h"

static void put_be32(UINT8 *p, UINT32 v) {
  p[0]=(UINT8)(v>>24); p[1]=(UINT8)(v>>16); p[2]=(UINT8)(v>>8); p[3]=(UINT8)v;
}

int main(void) {
  /* Build a synthetic FDT with /cpus/cpu@0..7 matching MT6991 (4x502, 3x880, 1x1024) */
  UINT8 fdt[4096];
  memset(fdt, 0, sizeof(fdt));
  const char strings[] = "#address-cells\0reg\0capacity-dmips-mhz\0";
  const UINT32 off_ac = 0, off_reg = 15, off_cap = 19;
  UINT32 str_len = sizeof(strings);

  UINT8 *s = fdt + 40;
  /* Root node "" */
  put_be32(s, 1); s += 4; s[0] = 0; s += 4;
  /* /cpus */
  put_be32(s, 1); s += 4; memcpy(s, "cpus", 5); s += 8;
  /* #address-cells = 1 */
  put_be32(s, 3); put_be32(s+4, 4); put_be32(s+8, off_ac); put_be32(s+12, 1); s += 16;

  UINT32 caps[8] = {502, 502, 502, 502, 880, 880, 880, 1024};
  for (UINT32 i = 0; i < 8; i++) {
    char nm[16];
    snprintf(nm, sizeof(nm), "cpu@%u", i);
    put_be32(s, 1); s += 4;
    size_t l = strlen(nm) + 1;
    memcpy(s, nm, l);
    s += (l + 3u) & ~3u;
    /* reg = i */
    put_be32(s, 3); put_be32(s+4, 4); put_be32(s+8, off_reg); put_be32(s+12, i); s += 16;
    /* capacity-dmips-mhz */
    put_be32(s, 3); put_be32(s+4, 4); put_be32(s+8, off_cap); put_be32(s+12, caps[i]); s += 16;
    /* FDT_END_NODE */
    put_be32(s, 2); s += 4;
  }
  put_be32(s, 2); s += 4; /* end /cpus */
  put_be32(s, 2); s += 4; /* end / */
  put_be32(s, 9); s += 4; /* FDT_END */

  UINT32 struct_size = (UINT32)(s - (fdt + 40));
  UINT32 off_strings = 40 + struct_size;
  memcpy(fdt + off_strings, strings, str_len);
  UINT32 total = off_strings + str_len;

  put_be32(fdt + 0, 0xD00DFEEDu);
  put_be32(fdt + 4, total);
  put_be32(fdt + 8, 40);
  put_be32(fdt + 12, off_strings);
  put_be32(fdt + 32, str_len);
  put_be32(fdt + 36, struct_size);

  WCT_FDT_CPU cpus[WCT_MAX_CPUS];
  UINT32 n = wct_parse_fdt_cpus(fdt, cpus, WCT_MAX_CPUS);
  if (n != 8) { fprintf(stderr, "FAIL: expected 8 FDT cpus, got %u\n", n); return 1; }
  for (UINT32 i = 0; i < 8; i++) {
    if (cpus[i].mpidr != i || cpus[i].capacity != caps[i] || !cpus[i].has_cap) {
      fprintf(stderr, "FAIL: cpu %u mismatch\n", i); return 2;
    }
  }

  /* Build synthetic MADT with 8 GICC (len=82) */
  UINT8 madt[44 + 8 * 82];
  memset(madt, 0, sizeof(madt));
  memcpy(madt, "APIC", 4);
  wct_put32(madt + 4, sizeof(madt));
  madt[8] = 5;
  for (UINT32 i = 0; i < 8; i++) {
    UINT8 *g = madt + 44 + i * 82;
    g[0] = 0x0B; g[1] = 82;
    wct_put32(g + 8, i);  /* uid */
    wct_put32(g + 12, 1); /* enabled */
    wct_put32(g + 68, i); /* mpidr low */
  }
  fixsum(madt, sizeof(madt));

  UINT32 uids[WCT_MAX_CPUS], classes = 0;
  int nc = wct_apply_madt_efficiency(madt, sizeof(madt), cpus, n, uids, WCT_MAX_CPUS, &classes);
  if (nc != 8 || classes != 3 || !checksum(madt, sizeof(madt))) {
    fprintf(stderr, "FAIL: madt apply nc=%d classes=%u\n", nc, classes); return 3;
  }
  UINT8 expect_eff[8] = {0, 0, 0, 0, 1, 1, 1, 2};
  for (UINT32 i = 0; i < 8; i++) {
    UINT8 got = madt[44 + i * 82 + 76];
    if (got != expect_eff[i]) {
      fprintf(stderr, "FAIL: cpu %u eff=%u expected=%u\n", i, got, expect_eff[i]); return 4;
    }
  }

  /* Build PPTT with 12 MB shared L3 */
  WCT_L3_INFO l3 = {64, 12288, 16, 12 * 1024 * 1024, 1};
  UINT8 pptt[512];
  UINT32 plen = wct_build_pptt(pptt, sizeof(pptt), uids, 8, &l3);
  if (plen != 36 + 24 + 24 + 8 * 20 || !checksum(pptt, plen)) {
    fprintf(stderr, "FAIL: pptt len=%u\n", plen); return 5;
  }
  if (u32(pptt + 36 + 12) != 12 * 1024 * 1024) { fprintf(stderr, "FAIL: l3 size\n"); return 6; }
  if (u32(pptt + 60 + 4) != 1 || u32(pptt + 60 + 20) != 36) { fprintf(stderr, "FAIL: pkg node\n"); return 7; }
  for (UINT32 i = 0; i < 8; i++) {
    UINT8 *leaf = pptt + 84 + i * 20;
    if (u32(leaf + 4) != 0x0A || u32(leaf + 8) != 60 || u32(leaf + 12) != i) {
      fprintf(stderr, "FAIL: leaf %u\n", i); return 8;
    }
  }

  printf("WINDOWS_CPU_TOPOLOGY_SELFTEST=PASS\n");
  return 0;
}
