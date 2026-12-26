/* SPDX-License-Identifier: GPL-3.0-or-later
 * Windows ARM64 (llvm-mingw / UCRT) compatibility shim for MaliBridge client ICD.
 * Force-included via -include when compiling MaliBridge client sources for _WIN32.
 */
#ifndef VKB_WIN32_COMPAT_H
#define VKB_WIN32_COMPAT_H

#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#ifndef VK_USE_PLATFORM_WIN32_KHR
#define VK_USE_PLATFORM_WIN32_KHR 1
#endif

#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include <time.h>
#include <unistd.h>

/* Socket fd helpers: on Windows, MaliBridge passes SOCKET cast to intptr_t/int.
 * MinGW UCRT defines close() for CRT fds; MaliBridge uses vkb_sock_close(). */
static inline void vkb_win32_wsa_init(void)
{
    static volatile LONG done = 0;
    if (InterlockedCompareExchange(&done, 1, 0) == 0) {
        WSADATA wsa;
        WSAStartup(MAKEWORD(2, 2), &wsa);
    }
}

static inline int vkb_win32_close_sock(int s)
{
    return s >= 0 ? closesocket((SOCKET)(uintptr_t)s) : 0;
}

static inline void vkb_win32_get_comm(char *buf, size_t n)
{
    char path[MAX_PATH];
    DWORD len = GetModuleFileNameA(NULL, path, MAX_PATH);
    if (len == 0 || len >= MAX_PATH) {
        snprintf(buf, n, "win32");
        return;
    }
    const char *base = strrchr(path, '\\');
    base = base ? base + 1 : path;
    snprintf(buf, n, "%s", base);
}

static inline struct tm *vkb_win32_localtime_r(const time_t *t, struct tm *out)
{
    return localtime_s(out, t) == 0 ? out : NULL;
}
#ifndef localtime_r
#define localtime_r(t, out) vkb_win32_localtime_r((t), (out))
#endif

/* Minimal mmap/munmap shims backed by VirtualAlloc for avf_copy / staging buffers. */
#ifndef MAP_FAILED
#define MAP_FAILED ((void *)-1)
#endif
#ifndef PROT_NONE
#define PROT_NONE  0
#endif
#ifndef PROT_READ
#define PROT_READ  1
#endif
#ifndef PROT_WRITE
#define PROT_WRITE 2
#endif
#ifndef MAP_SHARED
#define MAP_SHARED    1
#endif
#ifndef MAP_PRIVATE
#define MAP_PRIVATE   2
#endif
#ifndef MAP_FIXED
#define MAP_FIXED     0x10
#endif
#ifndef MAP_ANONYMOUS
#define MAP_ANONYMOUS 0x20
#endif
#ifndef MAP_NORESERVE
#define MAP_NORESERVE 0x4000
#endif
#ifndef MREMAP_MAYMOVE
#define MREMAP_MAYMOVE 1
#endif
#ifndef MREMAP_FIXED
#define MREMAP_FIXED   2
#endif

static inline void *vkb_win32_mremap(void *old_addr, size_t old_sz, size_t new_sz, int flags, ...)
{
    (void)old_addr; (void)old_sz; (void)new_sz; (void)flags;
    return MAP_FAILED;
}
#ifndef mremap
#define mremap vkb_win32_mremap
#endif

static inline void *vkb_win32_mmap(void *addr, size_t len, int prot, int flags, int fd, int64_t off)
{
    (void)addr; (void)prot; (void)flags; (void)fd; (void)off;
    void *p = VirtualAlloc(NULL, len, MEM_COMMIT | MEM_RESERVE | MEM_WRITE_WATCH, PAGE_READWRITE);
    if (!p)
        p = VirtualAlloc(NULL, len, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
    return p ? p : MAP_FAILED;
}

static inline int vkb_win32_munmap(void *addr, size_t len)
{
    (void)len;
    if (!addr || addr == MAP_FAILED) return 0;
    return VirtualFree(addr, 0, MEM_RELEASE) ? 0 : -1;
}

#ifndef mmap
#define mmap vkb_win32_mmap
#endif
#ifndef munmap
#define munmap vkb_win32_munmap
#endif

/* prctl / syscall stubs */
#ifndef PR_GET_NAME
#define PR_GET_NAME 16
#endif
static inline int vkb_win32_prctl(int op, ...)
{
    (void)op;
    return -1;
}
#ifndef prctl
#define prctl vkb_win32_prctl
#endif

#ifndef SYS_gettid
#define SYS_gettid 186
#endif
static inline long vkb_win32_syscall(long num, ...)
{
    if (num == SYS_gettid) return (long)GetCurrentThreadId();
    return -1;
}
#ifndef syscall
#define syscall vkb_win32_syscall
#endif

#ifndef _SC_PAGESIZE
#define _SC_PAGESIZE 30
#endif
#ifndef _SC_PHYS_PAGES
#define _SC_PHYS_PAGES 85
#endif
#ifndef _SC_NPROCESSORS_ONLN
#define _SC_NPROCESSORS_ONLN 84
#endif
#ifndef _SC_CLK_TCK
#define _SC_CLK_TCK 2
#endif

static inline const char *vkb_win32_strcasestr(const char *hay, const char *needle)
{
    if (!*needle) return hay;
    size_t nlen = strlen(needle);
    for (; *hay; hay++) {
        if (_strnicmp(hay, needle, nlen) == 0) return hay;
    }
    return NULL;
}
#ifndef strcasestr
#define strcasestr vkb_win32_strcasestr
#endif

static inline long vkb_win32_sysconf(int name)
{
    if (name == _SC_PAGESIZE) {
        SYSTEM_INFO si;
        GetSystemInfo(&si);
        return (long)si.dwPageSize;
    }
    if (name == _SC_NPROCESSORS_ONLN) {
        SYSTEM_INFO si;
        GetSystemInfo(&si);
        return (long)si.dwNumberOfProcessors;
    }
    if (name == _SC_PHYS_PAGES) {
        MEMORYSTATUSEX ms;
        ms.dwLength = sizeof(ms);
        if (GlobalMemoryStatusEx(&ms)) {
            SYSTEM_INFO si;
            GetSystemInfo(&si);
            return (long)(ms.ullTotalPhys / (si.dwPageSize ? si.dwPageSize : 4096));
        }
    }
    return -1;
}
#ifndef sysconf
#define sysconf vkb_win32_sysconf
#endif

#ifndef MSG_NOSIGNAL
#define MSG_NOSIGNAL 0
#endif
#ifndef O_CLOEXEC
#define O_CLOEXEC 0
#endif
#ifndef SOCK_CLOEXEC
#define SOCK_CLOEXEC 0
#endif
#ifndef SOCK_SEQPACKET
#define SOCK_SEQPACKET 5
#endif
#ifndef F_DUPFD_CLOEXEC
#define F_DUPFD_CLOEXEC 1030
#endif

static inline int vkb_win32_socketpair(int domain, int type, int proto, int sv[2])
{
    (void)domain; (void)type; (void)proto; (void)sv;
    return -1;
}
#ifndef socketpair
#define socketpair vkb_win32_socketpair
#endif

static inline int vkb_win32_fcntl(int fd, int cmd, ...)
{
    (void)fd; (void)cmd;
    return -1;
}
#ifndef fcntl
#define fcntl vkb_win32_fcntl
#endif

#ifndef poll
#define poll(fds, nfds, timeout) WSAPoll((fds), (ULONG)(nfds), (timeout))
#endif

#endif /* _WIN32 */
#endif /* VKB_WIN32_COMPAT_H */
