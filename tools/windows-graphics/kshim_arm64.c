/* SPDX-License-Identifier: BSD-3-Clause
 * ARM64 kernel link shim for clang/lld WDDM driver builds.
 */
#include <stdint.h>

uint64_t __security_cookie = 0x00002B992DDFA232ULL;

void __security_check_cookie(uint64_t cookie)
{
    (void)cookie;
}

void __report_gsfailure(uint64_t cookie)
{
    (void)cookie;
    __builtin_trap();
}

/* Unused x86 port I/O stubs referenced by VirtIO legacy transport code */
uint8_t  __inbyte(uint16_t p)  { (void)p; return 0; }
uint16_t __inword(uint16_t p)  { (void)p; return 0; }
uint32_t __indword(uint16_t p) { (void)p; return 0; }
void __outbyte(uint16_t p, uint8_t v)   { (void)p; (void)v; }
void __outword(uint16_t p, uint16_t v)  { (void)p; (void)v; }
void __outdword(uint16_t p, uint32_t v) { (void)p; (void)v; }
