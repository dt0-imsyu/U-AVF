#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Apply minimal _WIN32 ARM64 client ICD patches to an AVF-staged MaliBridge tree."""

import shutil
import sys
from pathlib import Path


def replace(root: Path, rel: str, old: str, new: str) -> None:
    p = root / rel
    text = p.read_text(encoding="utf-8")
    if old not in text:
        raise SystemExit(f"Target not found in {rel}:\n{old[:200]}")
    if text.count(old) != 1:
        raise SystemExit(f"Target not unique ({text.count(old)}x) in {rel}:\n{old[:200]}")
    p.write_text(text.replace(old, new, 1), encoding="utf-8")


def main() -> None:
    if len(sys.argv) != 2:
        raise SystemExit("Usage: prepare-malibridge-windows.py <staged-avf-malibridge-dir>")
    root = Path(sys.argv[1])
    here = Path(__file__).resolve().parent

    shutil.copy2(here / "vkb_win32_compat.h", root / "client/vkb_win32_compat.h")
    shutil.copy2(here / "wsi_win32.c", root / "client/wsi_win32.c")

    # 1. client/vkb_client.h
    replace(root, "client/vkb_client.h",
"""#define VK_USE_PLATFORM_WAYLAND_KHR 1
#define VK_USE_PLATFORM_XCB_KHR 1
#define VK_USE_PLATFORM_XLIB_KHR 1""",
"""#ifdef _WIN32
#define VK_USE_PLATFORM_WIN32_KHR 1
#else
#define VK_USE_PLATFORM_WAYLAND_KHR 1
#define VK_USE_PLATFORM_XCB_KHR 1
#define VK_USE_PLATFORM_XLIB_KHR 1
#endif""")
    replace(root, "client/vkb_client.h",
            '#define VKB_EXPORT __attribute__((visibility("default")))',
            '#ifdef _WIN32\n#define VKB_EXPORT __declspec(dllexport)\n#else\n#define VKB_EXPORT __attribute__((visibility("default")))\n#endif')
    replace(root, "client/vkb_client.h",
            "uint8_t ext_surface, ext_wayland, ext_xcb, ext_xlib, ext_headless, ext_surface_caps2, ext_debug_utils;",
            "uint8_t ext_surface, ext_wayland, ext_xcb, ext_xlib, ext_win32, ext_headless, ext_surface_caps2, ext_debug_utils;")
    # On Windows, AVF copy memory is ALWAYS active by default (including in Session 0 / dwm.exe)
    # unless explicitly disabled via VKBRIDGE_AVF_MEMORY=0.
    replace(root, "client/vkb_client.h",
"""static inline int vkb_avf_copy_enabled(void)
{
    const char *setting = getenv("VKBRIDGE_AVF_MEMORY");
    return setting && setting[0] == '1' && !setting[1];
}""",
"""static inline int vkb_avf_copy_enabled(void)
{
    const char *setting = getenv("VKBRIDGE_AVF_MEMORY");
#ifdef _WIN32
    return !(setting && setting[0] == '0' && !setting[1]);
#else
    return setting && setting[0] == '1' && !setting[1];
#endif
}
#ifdef _WIN32
struct vkb_device;
struct vkb_memory;
VkResult vkb_avf_coherent_track(struct vkb_device *dev, VkDeviceMemory handle, struct vkb_memory *mem);
void vkb_avf_coherent_untrack(struct vkb_device *dev, VkDeviceMemory handle);
void vkb_avf_coherent_forget_device(struct vkb_device *dev);
void vkb_avf_coherent_flush_one(struct vkb_device *dev, VkDeviceMemory handle, struct vkb_memory *mem);
VkResult vkb_avf_coherent_flush_all(struct vkb_device *dev);
VkResult vkb_avf_coherent_invalidate_all(struct vkb_device *dev);
void *vkb_win32_avf_shadow_alloc(size_t size);
VKAPI_ATTR VkResult VKAPI_CALL uavfVkSetSharedTextureMetadata(VkDevice device, VkDeviceMemory memory, const void *metadata, uint32_t size, VkBool32 keyed);
VKAPI_ATTR VkResult VKAPI_CALL uavfVkGetSharedTextureMetadata(VkDevice device, HANDLE share, void *metadata, uint32_t size);
VKAPI_ATTR VkResult VKAPI_CALL uavfVkOpenSharedTextureMutex(VkDevice device, VkDeviceMemory memory, HANDLE share, uint32_t metadata_size);
VKAPI_ATTR VkResult VKAPI_CALL uavfVkAcquireSharedTextureMutex(VkDevice device, VkDeviceMemory memory, uint64_t key, uint32_t timeout_ms);
VKAPI_ATTR VkResult VKAPI_CALL uavfVkReleaseSharedTextureMutex(VkDevice device, VkDeviceMemory memory, uint64_t key);
void vkb_win32_keyed_destroy(struct vkb_memory *memory);
VkResult vkb_win32_kmt_import(struct vkb_device *dev, uint32_t kmt_handle, VkDeviceSize alloc_size,
                              uint32_t server_type, VkImage ded_image, VkDeviceMemory *pMemory);
VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkGetMemoryWin32HandleKHR(
    VkDevice device, const VkMemoryGetWin32HandleInfoKHR *pGetWin32HandleInfo, HANDLE *pHandle);
VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkGetMemoryWin32HandlePropertiesKHR(
    VkDevice device, VkExternalMemoryHandleTypeFlagBits handleType, HANDLE handle,
    VkMemoryWin32HandlePropertiesKHR *pMemoryWin32HandleProperties);
#endif""")

    # 2. common/vkb_wire.c: Winsock2 send/recv path
    replace(root, "common/vkb_wire.c",
"""#include <sys/socket.h>
#include <sys/uio.h>
#include <unistd.h>""",
"""#ifndef _WIN32
#include <sys/socket.h>
#include <sys/uio.h>
#include <unistd.h>
#endif""")

    wire_p = root / "common/vkb_wire.c"
    wire_txt = wire_p.read_text(encoding="utf-8")
    send_marker = "int vkb_send_msg(int sock, const vkb_msg_hdr *h, const void *payload, const int *fds, int nfds)"
    idx = wire_txt.find(send_marker)
    if idx < 0:
        raise SystemExit("vkb_send_msg not found in common/vkb_wire.c")
    win_wire = """#ifdef _WIN32
static int win32_send_full(int sock, const void *buf, size_t n)
{
    const char *p = (const char *)buf;
    size_t sent = 0;
    while (sent < n) {
        int chunk = (n - sent) > 0x7fffffff ? 0x7fffffff : (int)(n - sent);
        int r = send((SOCKET)(uintptr_t)sock, p + sent, chunk, 0);
        if (r <= 0) return -1;
        sent += (size_t)r;
    }
    return 0;
}

static int win32_read_full(int sock, void *buf, size_t n)
{
    char *p = (char *)buf;
    size_t got = 0;
    while (got < n) {
        int chunk = (n - got) > 0x7fffffff ? 0x7fffffff : (int)(n - got);
        int r = recv((SOCKET)(uintptr_t)sock, p + got, chunk, 0);
        if (r <= 0) return -1;
        got += (size_t)r;
    }
    return 0;
}

int vkb_send_msg(int sock, const vkb_msg_hdr *h, const void *payload, const int *fds, int nfds)
{
    (void)fds;
    if (nfds > 0) return -1;
    if (win32_send_full(sock, h, sizeof(*h)) < 0) return -1;
    if (h->size && win32_send_full(sock, payload, h->size) < 0) return -1;
    return 0;
}

int vkb_recv_msg(int sock, vkb_msg_hdr *h, uint8_t **payload, size_t *cap, int *fds, int *nfds)
{
    (void)fds;
    *nfds = 0;
    if (win32_read_full(sock, h, sizeof(*h)) < 0) return -1;
    if (h->magic != VKB_MAGIC) {
        VKB_ERR("transport: bad message magic 0x%08x", h->magic);
        return -1;
    }
    if (h->size) {
        if (h->size > *cap) {
            size_t nc = *cap ? *cap : 65536;
            while (nc < h->size) nc *= 2;
            uint8_t *nb = realloc(*payload, nc);
            if (!nb) return -1;
            *payload = nb;
            *cap = nc;
        }
        if (win32_read_full(sock, *payload, h->size) < 0) return -1;
    }
    return 0;
}
#else
"""
    wire_p.write_text(wire_txt[:idx] + win_wire + wire_txt[idx:] + "\n#endif /* _WIN32 */\n", encoding="utf-8")

    # 3. client/conn.c: guard POSIX headers, use Winsock2 TCP + token on _WIN32
    conn_p = root / "client/conn.c"
    conn_txt = conn_p.read_text(encoding="utf-8")
    for hdr in ("#include <sys/prctl.h>", "#include <sys/socket.h>", "#include <sys/syscall.h>",
                "#include <sys/un.h>", "#include <arpa/inet.h>", "#include <netinet/in.h>",
                "#include <netinet/tcp.h>"):
        conn_txt = conn_txt.replace(hdr, f"#ifndef _WIN32\n{hdr}\n#endif")
    conn_txt = conn_txt.replace('fopen(f, "ae")', 'fopen(f, "a")')
    conn_txt = conn_txt.replace('fopen("/proc/self/comm", "re")', 'fopen("/proc/self/comm", "r")')
    conn_txt = conn_txt.replace(
        "    if (c->sock >= 0) close(c->sock);",
        "    if (c->sock >= 0) {\n#ifdef _WIN32\n        vkb_win32_close_sock(c->sock);\n#else\n        close(c->sock);\n#endif\n    }"
    )
    conn_txt = conn_txt.replace(
        "    pthread_atfork(NULL, NULL, atfork_child);",
        "#ifndef _WIN32\n    pthread_atfork(NULL, NULL, atfork_child);\n#endif"
    )
    conn_txt = conn_txt.replace(
        "    int fd = open(\"/dev/urandom\", O_RDONLY | O_CLOEXEC);",
        "#ifdef _WIN32\n    int fd = -1;\n#else\n    int fd = open(\"/dev/urandom\", O_RDONLY | O_CLOEXEC);\n#endif"
    )
    conn_txt = conn_txt.replace(
        "        int fd = cmd ? open(\"/proc/self/cmdline\", O_RDONLY | O_CLOEXEC) : -1;",
        "#ifdef _WIN32\n        int fd = -1;\n#else\n        int fd = cmd ? open(\"/proc/self/cmdline\", O_RDONLY | O_CLOEXEC) : -1;\n#endif"
    )
    conn_txt = conn_txt.replace(
        "        const char *sc = memmem(arg, len, \"shadercache/\", 12);",
        "        const char *sc = strstr(arg, \"shadercache/\");"
    )
    conn_txt = conn_txt.replace(
        "ssize_t r = send(sock, b, n, MSG_NOSIGNAL);",
        "#ifdef _WIN32\n        ssize_t r = send((SOCKET)(uintptr_t)sock, (const char *)b, (int)(n > 0x7fffffff ? 0x7fffffff : n), 0);\n#else\n        ssize_t r = send(sock, b, n, MSG_NOSIGNAL);\n#endif"
    )
    # Default to synchronous wire ordering on _WIN32 (avoids aq_flusher lane exhaustion,
    # dropped async batches like "async request 72 never arrived", and vkWaitSemaphores deadlocks).
    old_async = """int vkb_async_results(void)
{
    static int v = -1;
    if (v < 0) v = getenv("VKBRIDGE_SYNC") == NULL;
    return v;
}"""
    new_async = """int vkb_async_results(void)
{
#ifdef _WIN32
    static int v = -1;
    if (v < 0) {
        const char *e = getenv("VKBRIDGE_ASYNC");
        v = (e && e[0] == '1' && !e[1]) ? 1 : 0;
    }
    return v;
#else
    static int v = -1;
    if (v < 0) v = getenv("VKBRIDGE_SYNC") == NULL;
    return v;
#endif
}"""
    if old_async not in conn_txt:
        raise SystemExit("Could not find vkb_async_results in client/conn.c")
    conn_txt = conn_txt.replace(old_async, new_async, 1)
    # Replace log_msg /proc/self/comm fallback on _WIN32
    conn_txt = conn_txt.replace(
"""    FILE *cf = fopen("/proc/self/comm", "r");
    if (cf) {
        if (fgets(comm, sizeof(comm), cf)) comm[strcspn(comm, "\\n")] = 0;
        fclose(cf);
    }""",
"""#ifdef _WIN32
    vkb_win32_get_comm(comm, sizeof(comm));
#else
    FILE *cf = fopen("/proc/self/comm", "r");
    if (cf) {
        if (fgets(comm, sizeof(comm), cf)) comm[strcspn(comm, "\\n")] = 0;
        fclose(cf);
    }
#endif"""
    )
    # Replace socket connect block inside do_connect(vkb_conn *c) on _WIN32
    dc_start = "    const char *path = socket_path();\n    int s = -1;\n    int is_tcp = 0;"
    dc_end = "    if (c->sock >= 0)"
    i0 = conn_txt.find(dc_start)
    if i0 < 0:
        raise SystemExit("Could not find do_connect body in client/conn.c")
    # Find end of the `if (!is_tcp) { ... }` block right before hello
    pfd_end_marker = "    c->sock = s;"
    i1 = conn_txt.find(pfd_end_marker, i0)
    if i1 < 0:
        raise SystemExit("Could not find 'c->sock = s;' in client/conn.c")
    orig_body = conn_txt[i0:i1]
    win_body = f"""#ifdef _WIN32
    vkb_win32_wsa_init();
    const char *spec = getenv(VKB_DEFAULT_SOCKET_ENV);
    char host[64] = "127.0.0.1";
    int port = 4058;
    if (spec && !strncmp(spec, "tcp:", 4)) {{
        const char *hp = spec + 4;
        const char *colon = strrchr(hp, ':');
        if (colon && colon > hp && (size_t)(colon - hp) < sizeof(host)) {{
            memcpy(host, hp, (size_t)(colon - hp));
            host[colon - hp] = 0;
            port = atoi(colon + 1);
        }}
    }}
    SOCKET ws = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (ws == INVALID_SOCKET) return -1;
    int one = 1, bsz = 1 << 20;
    setsockopt(ws, IPPROTO_TCP, TCP_NODELAY, (const char *)&one, sizeof(one));
    setsockopt(ws, SOL_SOCKET, SO_SNDBUF, (const char *)&bsz, sizeof(bsz));
    setsockopt(ws, SOL_SOCKET, SO_RCVBUF, (const char *)&bsz, sizeof(bsz));
    struct sockaddr_in sin;
    memset(&sin, 0, sizeof(sin));
    sin.sin_family = AF_INET;
    sin.sin_port = htons((uint16_t)port);
    if (inet_pton(AF_INET, host, &sin.sin_addr) != 1 ||
        connect(ws, (const struct sockaddr *)&sin, sizeof(sin)) != 0) {{
        VKB_ONCE(VKB_LOG_ERROR, "cannot reach the Vulkan bridge server at tcp:%s:%d (WSA=%d)", host, port, WSAGetLastError());
        closesocket(ws);
        return -1;
    }}
    const char *tfile = getenv("VKBRIDGE_AVF_TOKEN_FILE");
    if (!tfile || !*tfile) tfile = "C:\\\\ProgramData\\\\U-AVF\\\\vkb-token";
    if (strcmp(tfile, "none") != 0) {{
        FILE *tf = fopen(tfile, "rb");
        if (tf) {{
            char hex[64] = {{0}};
            size_t hn = fread(hex, 1, sizeof(hex) - 1, tf);
            fclose(tf);
            if (hn >= 32) {{
                uint8_t tok[16];
                for (int ti = 0; ti < 16; ti++) {{
                    unsigned v = 0;
                    sscanf(hex + ti * 2, "%02x", &v);
                    tok[ti] = (uint8_t)v;
                }}
                if (send(ws, (const char *)tok, 16, 0) != 16) {{
                    closesocket(ws);
                    return -1;
                }}
            }}
        }}
    }}
    int s = (int)(intptr_t)ws;
#else
{orig_body}#endif
"""
    conn_txt = conn_txt[:i0] + win_body + conn_txt[i1:]
    # Stub vkb_memfd on _WIN32 (AVF uses avf_copy memory mode, never memfd)
    mfd_start = "int vkb_memfd(const char *name, size_t size)"
    mfd_end = "/* ------------------------------------------------------------------ hash map */"
    mi0 = conn_txt.find(mfd_start)
    mi1 = conn_txt.find(mfd_end, mi0)
    if mi0 >= 0 and mi1 > mi0:
        conn_txt = conn_txt[:mi0] + "#ifdef _WIN32\nint vkb_memfd(const char *name, size_t size) { (void)name; (void)size; return -1; }\n#else\n" + conn_txt[mi0:mi1] + "#endif\n\n" + conn_txt[mi1:]
    conn_p.write_text(conn_txt, encoding="utf-8")

    # 4. client/dmabuf_sync.c: stub on _WIN32
    dma_p = root / "client/dmabuf_sync.c"
    dma_txt = dma_p.read_text(encoding="utf-8")
    dma_p.write_text(
        "#ifdef _WIN32\n#include \"vkb_client.h\"\n"
        "int vkb_dmabuf_sync(int fd, uint64_t flags) { (void)fd; (void)flags; return 0; }\n"
        "int vkb_dmabuf_wait_read(int fd, uint64_t timeout_ns) { (void)fd; (void)timeout_ns; return 0; }\n"
        "#else\n" + dma_txt + "\n#endif\n",
        encoding="utf-8"
    )

    # 5. client/hitch.c & client/memory.c: guard Linux headers
    for rel, hdr in (("client/hitch.c", "#include <sys/prctl.h>"),
                     ("client/memory.c", "#include <sys/mman.h>")):
        replace(root, rel, hdr, f"#ifndef _WIN32\n{hdr}\n#endif")

    # 6. client/wsi.h & client/wsi.c: add VKB_SURF_WIN32 / VKB_SURF_AVF_WIN32
    replace(root, "client/wsi.h",
            "VKB_SURF_AVF, VKB_SURF_AVF_XCB",
            "VKB_SURF_AVF, VKB_SURF_AVF_XCB, VKB_SURF_WIN32, VKB_SURF_AVF_WIN32")
    replace(root, "client/wsi.h",
            "    uint32_t xcb_window;",
            "    uint32_t xcb_window;\n    void *win32_hwnd;")
    replace(root, "client/wsi.h",
            "/* Wayland */",
            "/* Win32 */\n#ifdef _WIN32\nextern const vkb_wsi_backend vkb_wsi_win32_backend;\n"
            "VkResult vkb_win32_surface_extent(vkb_surface *s, VkExtent2D *e);\n#endif\n/* Wayland */")

    wsi_p = root / "client/wsi.c"
    wsi_txt = wsi_p.read_text(encoding="utf-8")
    for hdr in ("#include <poll.h>", "#include <sys/mman.h>", "#include <sys/socket.h>"):
        wsi_txt = wsi_txt.replace(hdr, f"#ifndef _WIN32\n{hdr}\n#endif")
    wsi_txt = wsi_txt.replace(
        "    case VKB_SURF_WAYLAND: return vkb_wl_surface_extent(s, e);\n    case VKB_SURF_AVF_XCB:\n    case VKB_SURF_XCB: return vkb_xcb_surface_extent(s, e);",
        "#ifdef _WIN32\n    case VKB_SURF_AVF_WIN32:\n    case VKB_SURF_WIN32: return vkb_win32_surface_extent(s, e);\n#else\n    case VKB_SURF_WAYLAND: return vkb_wl_surface_extent(s, e);\n    case VKB_SURF_AVF_XCB:\n    case VKB_SURF_XCB: return vkb_xcb_surface_extent(s, e);\n#endif"
    )
    wsi_txt = wsi_txt.replace(
        "    case VKB_SURF_AVF_XCB:\n    case VKB_SURF_AVF:",
        "    case VKB_SURF_AVF_WIN32:\n    case VKB_SURF_AVF_XCB:\n    case VKB_SURF_AVF:"
    )
    wsi_txt = wsi_txt.replace(
        "    case VKB_SURF_WAYLAND:\n        sc->backend = &vkb_wsi_wayland_backend;\n        break;\n    case VKB_SURF_XCB:\n        sc->backend = &vkb_wsi_xcb_backend;\n        break;",
        "#ifdef _WIN32\n    case VKB_SURF_WIN32:\n        sc->backend = &vkb_wsi_win32_backend;\n        break;\n#else\n    case VKB_SURF_WAYLAND:\n        sc->backend = &vkb_wsi_wayland_backend;\n        break;\n    case VKB_SURF_XCB:\n        sc->backend = &vkb_wsi_xcb_backend;\n        break;\n#endif"
    )
    # Guard Wayland/XCB/Xlib entry points on _WIN32 and add Win32 surface entry points
    wsi_txt = wsi_txt.replace(
        "VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkCreateWaylandSurfaceKHR(",
        "#ifndef _WIN32\nVKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkCreateWaylandSurfaceKHR("
    )
    wsi_txt = wsi_txt.replace(
        "VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkCreateHeadlessSurfaceEXT(",
        """#else
static enum vkb_surface_kind win32_surface_kind(void)
{
    const char *output = getenv("VKBRIDGE_AVF_WIN32_OUTPUT");
    if (!output || strcmp(output, "1") != 0) return VKB_SURF_WIN32;
    const char *comm = getenv("VKBRIDGE_AVF_WIN32_OUTPUT_COMM");
    if (!comm || !comm[0]) return VKB_SURF_AVF_WIN32;
    char cur[64] = {0};
    vkb_win32_get_comm(cur, sizeof(cur));
    return _stricmp(cur, comm) == 0 ? VKB_SURF_AVF_WIN32 : VKB_SURF_WIN32;
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkCreateWin32SurfaceKHR(VkInstance instance, const VkWin32SurfaceCreateInfoKHR *pCreateInfo,
                                                              const VkAllocationCallbacks *pAllocator, VkSurfaceKHR *pSurface)
{
    (void)instance;
    (void)pAllocator;
    vkb_surface *s;
    VkResult r = new_surface(win32_surface_kind(), pSurface, &s);
    if (r == VK_SUCCESS) s->win32_hwnd = pCreateInfo ? (void *)pCreateInfo->hwnd : NULL;
    return r;
}

VKAPI_ATTR VkBool32 VKAPI_CALL vkb_ep_vkGetPhysicalDeviceWin32PresentationSupportKHR(VkPhysicalDevice physicalDevice, uint32_t queueFamilyIndex)
{
    (void)physicalDevice;
    (void)queueFamilyIndex;
    return VK_TRUE;
}
#endif

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkCreateHeadlessSurfaceEXT("""
    )
    wsi_txt = wsi_txt.replace(
        "VKAPI_ATTR VkBool32 VKAPI_CALL vkb_ep_vkGetPhysicalDeviceWaylandPresentationSupportKHR(",
        "#ifndef _WIN32\nVKAPI_ATTR VkBool32 VKAPI_CALL vkb_ep_vkGetPhysicalDeviceWaylandPresentationSupportKHR("
    )
    wsi_txt = wsi_txt.replace(
        "VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkGetPhysicalDeviceSurfaceSupportKHR(",
        "#endif\n\nVKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkGetPhysicalDeviceSurfaceSupportKHR("
    )
    # Guard wl_ahb_wanted call in wsi.c on _WIN32
    wsi_txt = wsi_txt.replace(
        "vkb_wl_ahb_wanted(sc)",
        "(0 /* win32 */)"
    ) if False else wsi_txt
    wsi_txt = wsi_txt.replace(
        "if (s->kind == VKB_SURF_WAYLAND && vkb_wl_ahb_wanted(sc))",
        "#ifndef _WIN32\n    if (s->kind == VKB_SURF_WAYLAND && vkb_wl_ahb_wanted(sc))\n#else\n    if (0)\n#endif"
    )
    wsi_p.write_text(wsi_txt, encoding="utf-8")

    # 7. client/malibridge-avf-present-client.c: recognize VKB_SURF_AVF_WIN32
    avf_p = root / "client/malibridge-avf-present-client.c"
    if avf_p.is_file():
        avf_txt = avf_p.read_text(encoding="utf-8")
        avf_txt = avf_txt.replace(
            "surface->kind == VKB_SURF_AVF_XCB",
            "(surface->kind == VKB_SURF_AVF_XCB || surface->kind == VKB_SURF_AVF_WIN32)"
        )
        avf_p.write_text(avf_txt, encoding="utf-8")

    # 8. client/icd.c: expose VK_KHR_win32_surface as client-side instance ext & filter VK_KHR_external_memory_win32 on _WIN32
    icd_p = root / "client/icd.c"
    icd_txt = icd_p.read_text(encoding="utf-8")
    icd_txt = icd_txt.replace(
        '"VK_KHR_surface", "VK_KHR_wayland_surface", "VK_KHR_xcb_surface", "VK_KHR_xlib_surface",',
        '#ifdef _WIN32\n    "VK_KHR_surface", "VK_KHR_win32_surface",\n#else\n    "VK_KHR_surface", "VK_KHR_wayland_surface", "VK_KHR_xcb_surface", "VK_KHR_xlib_surface",\n#endif'
    )
    icd_txt = icd_txt.replace(
        'if (!strcmp(client_instance_exts[i], "VK_KHR_wayland_surface")) list[count].specVersion = 6;',
        'if (!strcmp(client_instance_exts[i], "VK_KHR_win32_surface")) list[count].specVersion = 6;\n            if (!strcmp(client_instance_exts[i], "VK_KHR_wayland_surface")) list[count].specVersion = 6;'
    )
    icd_txt = icd_txt.replace(
        'else if (!strcmp(e, "VK_KHR_wayland_surface")) inst->ext_wayland = 1;',
        'else if (!strcmp(e, "VK_KHR_win32_surface")) inst->ext_win32 = 1;\n            else if (!strcmp(e, "VK_KHR_wayland_surface")) inst->ext_wayland = 1;'
    )
    icd_txt = icd_txt.replace(
        '        if (vkb_is_client_device_ext(e)) continue;',
        '#ifdef _WIN32\n        if (!strcmp(e, "VK_KHR_external_memory_win32") || !strcmp(e, "VK_KHR_external_semaphore_win32") || !strcmp(e, "VK_KHR_external_fence_win32")) continue;\n#endif\n        if (vkb_is_client_device_ext(e)) continue;'
    )
    icd_txt = icd_txt.replace(
        '    {VK_KHR_WAYLAND_SURFACE_EXTENSION_NAME, VK_KHR_WAYLAND_SURFACE_SPEC_VERSION},',
        '#ifdef _WIN32\n    {VK_KHR_WIN32_SURFACE_EXTENSION_NAME, VK_KHR_WIN32_SURFACE_SPEC_VERSION},\n#else\n    {VK_KHR_WAYLAND_SURFACE_EXTENSION_NAME, VK_KHR_WAYLAND_SURFACE_SPEC_VERSION},'
    )
    icd_txt = icd_txt.replace(
        '    {VK_KHR_XLIB_SURFACE_EXTENSION_NAME, VK_KHR_XLIB_SURFACE_SPEC_VERSION},',
        '    {VK_KHR_XLIB_SURFACE_EXTENSION_NAME, VK_KHR_XLIB_SURFACE_SPEC_VERSION},\n#endif'
    )
    icd_txt = icd_txt.replace(
        '        else if (!strcmp(e, VK_KHR_WAYLAND_SURFACE_EXTENSION_NAME)) inst->ext_wayland = 1;',
        '#ifdef _WIN32\n        else if (!strcmp(e, VK_KHR_WIN32_SURFACE_EXTENSION_NAME)) inst->ext_win32 = 1;\n#else\n        else if (!strcmp(e, VK_KHR_WAYLAND_SURFACE_EXTENSION_NAME)) inst->ext_wayland = 1;'
    )
    icd_txt = icd_txt.replace(
        '        else if (!strcmp(e, VK_KHR_XLIB_SURFACE_EXTENSION_NAME)) inst->ext_xlib = 1;',
        '        else if (!strcmp(e, VK_KHR_XLIB_SURFACE_EXTENSION_NAME)) inst->ext_xlib = 1;\n#endif'
    )
    # Hook vkCreateWin32SurfaceKHR / vkGetPhysicalDeviceWin32PresentationSupportKHR / KMT handles
    icd_txt = icd_txt.replace(
        '    if (!pName) return NULL;\n    const vkb_proc_desc *p = find_proc(pName);',
        """    if (!pName) return NULL;
#ifdef _WIN32
    extern VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkCreateWin32SurfaceKHR(VkInstance, const VkWin32SurfaceCreateInfoKHR *, const VkAllocationCallbacks *, VkSurfaceKHR *);
    extern VKAPI_ATTR VkBool32 VKAPI_CALL vkb_ep_vkGetPhysicalDeviceWin32PresentationSupportKHR(VkPhysicalDevice, uint32_t);
    if (!strcmp(pName, "vkCreateWin32SurfaceKHR")) return (PFN_vkVoidFunction)vkb_ep_vkCreateWin32SurfaceKHR;
    if (!strcmp(pName, "vkGetPhysicalDeviceWin32PresentationSupportKHR")) return (PFN_vkVoidFunction)vkb_ep_vkGetPhysicalDeviceWin32PresentationSupportKHR;
    if (!strcmp(pName, "vkGetMemoryWin32HandleKHR")) return (PFN_vkVoidFunction)vkb_ep_vkGetMemoryWin32HandleKHR;
    if (!strcmp(pName, "vkGetMemoryWin32HandlePropertiesKHR")) return (PFN_vkVoidFunction)vkb_ep_vkGetMemoryWin32HandlePropertiesKHR;
#endif
    const vkb_proc_desc *p = find_proc(pName);"""
    )
    # Hook vkGetMemoryWin32HandleKHR / vkGetMemoryWin32HandlePropertiesKHR in vkGetDeviceProcAddr
    icd_txt = icd_txt.replace(
        'VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkb_ep_vkGetDeviceProcAddr(VkDevice device, const char *pName)\n{',
        """VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkb_ep_vkGetDeviceProcAddr(VkDevice device, const char *pName)
{
#ifdef _WIN32
    if (pName && !strcmp(pName, "vkGetMemoryWin32HandleKHR")) return (PFN_vkVoidFunction)vkb_ep_vkGetMemoryWin32HandleKHR;
    if (pName && !strcmp(pName, "vkGetMemoryWin32HandlePropertiesKHR")) return (PFN_vkVoidFunction)vkb_ep_vkGetMemoryWin32HandlePropertiesKHR;
    if (device && pName && !strcmp(pName, "uavfVkSetSharedTextureMetadata")) return (PFN_vkVoidFunction)uavfVkSetSharedTextureMetadata;
    if (device && pName && !strcmp(pName, "uavfVkGetSharedTextureMetadata")) return (PFN_vkVoidFunction)uavfVkGetSharedTextureMetadata;
    if (device && pName && !strcmp(pName, "uavfVkOpenSharedTextureMutex")) return (PFN_vkVoidFunction)uavfVkOpenSharedTextureMutex;
    if (device && pName && !strcmp(pName, "uavfVkAcquireSharedTextureMutex")) return (PFN_vkVoidFunction)uavfVkAcquireSharedTextureMutex;
    if (device && pName && !strcmp(pName, "uavfVkReleaseSharedTextureMutex")) return (PFN_vkVoidFunction)uavfVkReleaseSharedTextureMutex;
#endif"""
    )
    # Honest HOST_COHERENT flush on queue submits & invalidate on sync completions
    icd_txt = icd_txt.replace(
        '    return vkb_note_fail("vkQueueSubmit", vkb_sm_queue_submit(queue, submitCount, pSubmits, fence));',
        '#ifdef _WIN32\n    VkResult upload = vkb_avf_coherent_flush_all(((vkb_queue *)queue)->device);\n    if (upload != VK_SUCCESS) return upload;\n#endif\n    return vkb_note_fail("vkQueueSubmit", vkb_sm_queue_submit(queue, submitCount, pSubmits, fence));'
    )
    icd_txt = icd_txt.replace(
        '    return vkb_note_fail("vkQueueSubmit2", vkb_sm_queue_submit2(queue, submitCount, pSubmits, fence));',
        '#ifdef _WIN32\n    VkResult upload = vkb_avf_coherent_flush_all(((vkb_queue *)queue)->device);\n    if (upload != VK_SUCCESS) return upload;\n#endif\n    return vkb_note_fail("vkQueueSubmit2", vkb_sm_queue_submit2(queue, submitCount, pSubmits, fence));'
    )
    icd_txt = icd_txt.replace(
        '    VkResult r = vkb_wire_vkQueueWaitIdle(queue);\n    if (r == VK_SUCCESS) vkb_quiet_over();',
        '    VkResult r = vkb_wire_vkQueueWaitIdle(queue);\n    if (r == VK_SUCCESS) {\n        vkb_quiet_over();\n#ifdef _WIN32\n        vkb_avf_coherent_invalidate_all(((vkb_queue *)queue)->device);\n#endif\n    }'
    )
    icd_txt = icd_txt.replace(
        '    VkResult r = vkb_wire_vkDeviceWaitIdle(device);\n    if (r == VK_SUCCESS) vkb_quiet_over();',
        '    VkResult r = vkb_wire_vkDeviceWaitIdle(device);\n    if (r == VK_SUCCESS) {\n        vkb_quiet_over();\n#ifdef _WIN32\n        vkb_avf_coherent_invalidate_all(vkb_dev(device));\n#endif\n    }'
    )
    icd_txt = icd_txt.replace(
        '    VkResult r = vkb_sm_wait_fences(vkb_dev(device), fenceCount, pFences, waitAll, timeout);\n    if (r == VK_SUCCESS) vkb_quiet_over();',
        '    VkResult r = vkb_sm_wait_fences(vkb_dev(device), fenceCount, pFences, waitAll, timeout);\n    if (r == VK_SUCCESS) {\n        vkb_quiet_over();\n#ifdef _WIN32\n        vkb_avf_coherent_invalidate_all(vkb_dev(device));\n#endif\n    }'
    )
    icd_txt = icd_txt.replace(
        '    if (r == VK_SUCCESS) vkb_quiet_over();\n    return vkb_note_error("vkGetFenceStatus", r);',
        '    if (r == VK_SUCCESS) {\n        vkb_quiet_over();\n#ifdef _WIN32\n        vkb_avf_coherent_invalidate_all(vkb_dev(device));\n#endif\n    }\n    return vkb_note_error("vkGetFenceStatus", r);'
    )
    icd_txt = icd_txt.replace(
        '    VkResult r = vkb_sm_wait_sems(vkb_dev(device), pWaitInfo, timeout);\n    if (r == VK_SUCCESS) vkb_quiet_over();',
        '    VkResult r = vkb_sm_wait_sems(vkb_dev(device), pWaitInfo, timeout);\n    if (r == VK_SUCCESS) {\n        vkb_quiet_over();\n#ifdef _WIN32\n        vkb_avf_coherent_invalidate_all(vkb_dev(device));\n#endif\n    }'
    )
    # Counter queries are observations, not host waits. A successful query
    # can report an older value while the requested GPU work is still pending.
    destroy_device = "    vkb_call c;\n    vkb_call_begin(&c, VKB_CMD_vkDestroyDevice, dev->obj.table);"
    if icd_txt.count(destroy_device) != 1:
        raise SystemExit("Unexpected MaliBridge device teardown")
    icd_txt = icd_txt.replace(
        destroy_device,
        "#ifdef _WIN32\n    vkb_avf_coherent_forget_device(dev);\n#endif\n" + destroy_device,
        1,
    )
    if icd_txt.count("        vkb_avf_coherent_invalidate_all(") != 5:
        raise SystemExit("Unexpected number of MaliBridge coherent readback calls")
    icd_txt = icd_txt.replace("        vkb_avf_coherent_invalidate_all(",
                              "        r = vkb_avf_coherent_invalidate_all(")
    icd_p.write_text(icd_txt, encoding="utf-8")
    client_header = root / "client/vkb_client.h"
    client_txt = client_header.read_text(encoding="utf-8")
    device_fields = "    struct vkb_queue *queues;\n    pthread_mutex_t lock;"
    if client_txt.count(device_fields) != 1:
        raise SystemExit("Unexpected MaliBridge device fields")
    client_txt = client_txt.replace(
        device_fields,
        device_fields + "\n#ifdef _WIN32\n    int avf_coherent_failed;\n#endif",
        1,
    )
    memory_layout = "typedef struct vkb_memory {"
    if client_txt.count(memory_layout) != 1:
        raise SystemExit("Unexpected MaliBridge memory fields")
    client_header.write_text(client_txt.replace(memory_layout, memory_layout + """
#ifdef _WIN32
    UINT avf_keyed_local, avf_keyed_shared, avf_import_share;
    uint64_t avf_keyed_fence;
#endif""", 1), encoding="utf-8")

    # 9. common/gen/vkb_gen_client.c: guard Wayland/XCB/Xlib entries on _WIN32
    gen_p = root / "common/gen/vkb_gen_client.c"
    gen_txt = gen_p.read_text(encoding="utf-8")
    for sym in ("vkCreateWaylandSurfaceKHR", "vkCreateXcbSurfaceKHR", "vkCreateXlibSurfaceKHR",
                "vkGetPhysicalDeviceWaylandPresentationSupportKHR",
                "vkGetPhysicalDeviceXcbPresentationSupportKHR",
                "vkGetPhysicalDeviceXlibPresentationSupportKHR"):
        gen_txt = gen_txt.replace(f'"{sym}"', f'"_disabled_{sym}"')
    # Replace function pointers to disabled symbols with NULL on _WIN32
    for sym in ("vkb_ep_vkCreateWaylandSurfaceKHR", "vkb_ep_vkCreateXcbSurfaceKHR",
                "vkb_ep_vkCreateXlibSurfaceKHR",
                "vkb_ep_vkGetPhysicalDeviceWaylandPresentationSupportKHR",
                "vkb_ep_vkGetPhysicalDeviceXcbPresentationSupportKHR",
                "vkb_ep_vkGetPhysicalDeviceXlibPresentationSupportKHR"):
        gen_txt = gen_txt.replace(f"(PFN_vkVoidFunction){sym}", "NULL")
    gen_p.write_text(gen_txt, encoding="utf-8")

    # 10. client/physdev.c: keep HOST_COHERENT_BIT (honest MEM_WRITE_WATCH semantics) & expose VK_KHR_external_memory_win32
    pd_p = root / "client/physdev.c"
    pd_txt = pd_p.read_text(encoding="utf-8")
    pd_txt = pd_txt.replace(
        "            c->memoryTypes[i].propertyFlags &= ~VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;",
        "#ifndef _WIN32\n            c->memoryTypes[i].propertyFlags &= ~VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;\n#endif"
    )
    pd_txt = pd_txt.replace(
        "        pd->next = kept;\n    }",
        """        pd->next = kept;
#ifdef _WIN32
        VkExtensionProperties *ne = realloc(pd->exts, (size_t)(pd->next + 1) * sizeof(*ne));
        if (ne) {
            pd->exts = ne;
            memset(&pd->exts[pd->next], 0, sizeof(pd->exts[pd->next]));
            strncpy(pd->exts[pd->next].extensionName, VK_KHR_EXTERNAL_MEMORY_WIN32_EXTENSION_NAME, VK_MAX_EXTENSION_NAME_SIZE - 1);
            pd->exts[pd->next].specVersion = 1;
            pd->next++;
        }
#endif
    }"""
    )
    pd_p.write_text(pd_txt, encoding="utf-8")

    # 11. client/memory.c: KMT import in vkAllocateMemory + coherent track/untrack/flush
    mem_p = root / "client/memory.c"
    mem_txt = mem_p.read_text(encoding="utf-8")
    unmap_free = "void vkb_memory_unmap_free(vkb_memory *m)\n{"
    if mem_txt.count(unmap_free) != 1:
        raise SystemExit("Unexpected MaliBridge memory teardown")
    mem_txt = mem_txt.replace(unmap_free, unmap_free + """
#ifdef _WIN32
    vkb_win32_keyed_destroy(m);
#endif""", 1)
    copy_shadow = """        ptr = mmap(NULL, (size_t)ai.allocationSize, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (ptr == MAP_FAILED) return VK_ERROR_OUT_OF_HOST_MEMORY;"""
    if mem_txt.count(copy_shadow) != 1:
        raise SystemExit("Unexpected MaliBridge AVF copy shadow allocation")
    mem_txt = mem_txt.replace(copy_shadow, """#ifdef _WIN32
        ptr = vkb_win32_avf_shadow_alloc((size_t)ai.allocationSize);
        if (!ptr) return VK_ERROR_OUT_OF_HOST_MEMORY;
#else
""" + copy_shadow + """
#endif""", 1)
    mem_txt = mem_txt.replace(
        "    VkMemoryAllocateInfo ai = *pAllocateInfo;\n    ai.memoryTypeIndex = pd->type_map[ct].server_type;",
        """    VkMemoryAllocateInfo ai = *pAllocateInfo;
    ai.memoryTypeIndex = pd->type_map[ct].server_type;
#ifdef _WIN32
    {
        const VkImportMemoryWin32HandleInfoKHR *imp = NULL;
        VkImage ded_img = VK_NULL_HANDLE;
        for (const VkBaseInStructure *b = pAllocateInfo->pNext; b; b = b->pNext) {
            if (b->sType == VK_STRUCTURE_TYPE_IMPORT_MEMORY_WIN32_HANDLE_INFO_KHR)
                imp = (const VkImportMemoryWin32HandleInfoKHR *)b;
            else if (b->sType == VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO)
                ded_img = ((const VkMemoryDedicatedAllocateInfo *)b)->image;
            else if (b->sType == VK_STRUCTURE_TYPE_EXPORT_MEMORY_ALLOCATE_INFO &&
                     (((const VkExportMemoryAllocateInfo *)b)->handleTypes &
                      VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT))
                return VK_ERROR_INVALID_EXTERNAL_HANDLE;
        }
        if (imp) {
            const uintptr_t share = (uintptr_t)imp->handle;
            if (imp->name || share < 0x40000001u || share > UINT32_MAX ||
                imp->handleType != VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_KMT_BIT)
                return VK_ERROR_INVALID_EXTERNAL_HANDLE;
            vkb_memory *im = calloc(1, sizeof(*im));
            if (!im) return VK_ERROR_OUT_OF_HOST_MEMORY;
            VkDeviceMemory imported = VK_NULL_HANDLE;
            VkResult ir = vkb_win32_kmt_import(vkb_dev(device), (uint32_t)share,
                                               ai.allocationSize, ai.memoryTypeIndex, ded_img, &imported);
            if (ir == VK_SUCCESS) {
                im->client_type = ct;
                im->size = ai.allocationSize;
                im->avf_import_share = (uint32_t)share;
                vkb_map_put(&vkb_dev(device)->memories, (uint64_t)imported, im);
                *pMemory = imported;
            } else {
                free(im);
            }
            return ir;
        }
    }
#endif"""
    )
    mem_txt = mem_txt.replace(
        "        m->avf_map_offset = offset;\n        m->avf_map_size = size == VK_WHOLE_SIZE ? m->size - offset : size;\n    }",
        """        m->avf_map_offset = offset;
        m->avf_map_size = size == VK_WHOLE_SIZE ? m->size - offset : size;
#ifdef _WIN32
        VkResult tracked = vkb_avf_coherent_track(vkb_dev(device), memory, m);
        if (tracked != VK_SUCCESS) {
            m->avf_map_size = 0;
            *ppData = NULL;
            return tracked;
        }
#endif
    }"""
    )
    mem_txt = mem_txt.replace(
        "    vkb_memory *m = vkb_map_get(&vkb_dev(device)->memories, (uint64_t)memory);\n    if (m && m->avf_copy) m->avf_map_size = 0;",
        "    vkb_memory *m = vkb_map_get(&vkb_dev(device)->memories, (uint64_t)memory);\n#ifdef _WIN32\n    if (m && m->avf_copy) {\n        vkb_avf_coherent_flush_one(vkb_dev(device), memory, m);\n        vkb_avf_coherent_untrack(vkb_dev(device), memory);\n        m->avf_map_size = 0;\n    }\n#else\n    if (m && m->avf_copy) m->avf_map_size = 0;\n#endif",
        1
    )
    mem_txt = mem_txt.replace(
        "    vkb_memory *m = vkb_map_get(&vkb_dev(device)->memories, (uint64_t)pInfo->memory);\n    if (m && m->avf_copy) m->avf_map_size = 0;",
        "    vkb_memory *m = vkb_map_get(&vkb_dev(device)->memories, (uint64_t)pInfo->memory);\n#ifdef _WIN32\n    if (m && m->avf_copy) {\n        vkb_avf_coherent_flush_one(vkb_dev(device), pInfo->memory, m);\n        vkb_avf_coherent_untrack(vkb_dev(device), pInfo->memory);\n        m->avf_map_size = 0;\n    }\n#else\n    if (m && m->avf_copy) m->avf_map_size = 0;\n#endif",
        1
    )
    mem_txt = mem_txt.replace(
        "    vkb_memory *m = vkb_map_remove(&dev->memories, (uint64_t)memory);",
        "#ifdef _WIN32\n    vkb_avf_coherent_untrack(dev, memory);\n#endif\n    vkb_memory *m = vkb_map_remove(&dev->memories, (uint64_t)memory);"
    )
    mem_p.write_text(mem_txt, encoding="utf-8")

    for object_type in ("Buffer", "Image"):
        prefix = f"VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkCreate{object_type}("
        signature = (f"{prefix}VkDevice device, const Vk{object_type}CreateInfo *pCreateInfo,\n"
                     f"{' ' * len(prefix)}const VkAllocationCallbacks *pAllocator, Vk{object_type} *p{object_type})\n"
                     "{\n    vkb_device *dev = vkb_dev(device);")
        info = f"VkExternalMemory{object_type}CreateInfo"
        stype = f"VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_{object_type.upper()}_CREATE_INFO"
        replace(root, "client/memory.c", signature, signature + f"""
#ifdef _WIN32
    for (const VkBaseInStructure *b = pCreateInfo->pNext; b; b = b->pNext) {{
        if (b->sType == {stype} &&
            (((const {info} *)b)->handleTypes & VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT))
            return VK_ERROR_VALIDATION_FAILED;
    }}
#endif""")

    # 12. common/gen/vkb_gen_structs.c: translate OPAQUE_WIN32_KMT_BIT <-> DMA_BUF_BIT_EXT on _WIN32
    gs_p = root / "common/gen/vkb_gen_structs.c"
    gs_txt = gs_p.read_text(encoding="utf-8")
    kmt_helper = """#if defined(_WIN32) && defined(VKB_CLIENT)
static inline VkExternalMemoryHandleTypeFlags uavf_win32_to_host_ext(VkExternalMemoryHandleTypeFlags f)
{
    if (f & VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_KMT_BIT) {
        f &= ~VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_KMT_BIT;
        f |= VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT;
    }
    return f;
}
static inline VkExternalMemoryHandleTypeFlags uavf_host_to_win32_ext(VkExternalMemoryHandleTypeFlags f)
{
    if (f & (VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT | VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT)) {
        f &= ~(VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT | VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT);
        f |= VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_KMT_BIT;
    }
    return f;
}
#endif
"""
    gs_txt = gs_txt.replace('#include "vkb_gen.h"', '#include "vkb_gen.h"\n' + kmt_helper, 1)
    for stype, field in (
        ("VkExportMemoryAllocateInfo", "handleTypes"),
        ("VkExternalMemoryBufferCreateInfo", "handleTypes"),
        ("VkExternalMemoryImageCreateInfo", "handleTypes"),
        ("VkPhysicalDeviceExternalBufferInfo", "handleType"),
        ("VkPhysicalDeviceExternalImageFormatInfo", "handleType"),
    ):
        old_fn = (
            f"void vkb_enc_{stype}(vkb_enc *e, const {stype} *s)\n"
            f"{{\n"
            f"    size_t raw = vkb_enc_raw(e, s, sizeof(*s));\n"
            f"    vkb_encfix_{stype}(e, s, raw);\n"
            f"}}"
        )
        new_fn = (
            f"void vkb_enc_{stype}(vkb_enc *e, const {stype} *s)\n"
            f"{{\n"
            f"#if defined(_WIN32) && defined(VKB_CLIENT)\n"
            f"    {stype} copy = *s;\n"
            f"    copy.{field} = uavf_win32_to_host_ext(copy.{field});\n"
            f"    s = &copy;\n"
            f"#endif\n"
            f"    size_t raw = vkb_enc_raw(e, s, sizeof(*s));\n"
            f"    vkb_encfix_{stype}(e, s, raw);\n"
            f"}}"
        )
        if old_fn not in gs_txt:
            raise SystemExit(f"Could not patch vkb_enc_{stype}")
        gs_txt = gs_txt.replace(old_fn, new_fn, 1)
    for stype in ("VkExternalBufferProperties", "VkExternalImageFormatProperties"):
        old_fn = (
            f"void vkb_dec_{stype}(vkb_dec *d, {stype} *s)\n"
            f"{{\n"
            f"    vkb_dec_raw_into(d, s, sizeof(*s));\n"
            f"    vkb_decfix_{stype}(d, s);\n"
            f"}}"
        )
        new_fn = (
            f"void vkb_dec_{stype}(vkb_dec *d, {stype} *s)\n"
            f"{{\n"
            f"    vkb_dec_raw_into(d, s, sizeof(*s));\n"
            f"    vkb_decfix_{stype}(d, s);\n"
            f"#if defined(_WIN32) && defined(VKB_CLIENT)\n"
            f"    if (!d->err) {{\n"
            f"        s->externalMemoryProperties.exportFromImportedHandleTypes = uavf_host_to_win32_ext(s->externalMemoryProperties.exportFromImportedHandleTypes);\n"
            f"        s->externalMemoryProperties.compatibleHandleTypes = uavf_host_to_win32_ext(s->externalMemoryProperties.compatibleHandleTypes);\n"
            f"    }}\n"
            f"#endif\n"
            f"}}"
        )
        if old_fn not in gs_txt:
            raise SystemExit(f"Could not patch vkb_dec_{stype}")
        gs_txt = gs_txt.replace(old_fn, new_fn, 1)
    gs_p.write_text(gs_txt, encoding="utf-8")

    # 13. client/physdev.c: report opaque KMT sharing without claiming NT ownership
    phys_p = root / "client/physdev.c"
    phys_txt = phys_p.read_text(encoding="utf-8")
    phys_anchor = "    vkb_emu_planar_ext_usage(pd, info.format, info.tiling, info.usage, &info.flags);\n    VkResult r = vkb_wire_vkGetPhysicalDeviceImageFormatProperties2(physicalDevice, &info, pProps);"
    phys_replacement = """    vkb_emu_planar_ext_usage(pd, info.format, info.tiling, info.usage, &info.flags);
#ifdef _WIN32
    {
        const VkPhysicalDeviceExternalImageFormatInfo *win_ei = NULL;
        for (const VkBaseInStructure *b = pInfo->pNext; b; b = b->pNext) {
            if (b->sType == VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_IMAGE_FORMAT_INFO)
                win_ei = (const VkPhysicalDeviceExternalImageFormatInfo *)b;
        }
        if (win_ei && win_ei->handleType == VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT) {
            memset(&pProps->imageFormatProperties, 0, sizeof(pProps->imageFormatProperties));
            return VK_ERROR_FORMAT_NOT_SUPPORTED;
        }
        if (win_ei && win_ei->handleType == VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_KMT_BIT) {
            VkPhysicalDeviceImageFormatInfo2 plain = info;
            plain.pNext = NULL;
            VkImageFormatListCreateInfo fl;
            for (const VkBaseInStructure *b = pInfo->pNext; b; b = b->pNext) {
                if (b->sType == VK_STRUCTURE_TYPE_IMAGE_FORMAT_LIST_CREATE_INFO) {
                    fl = *(const VkImageFormatListCreateInfo *)b;
                    fl.pNext = NULL;
                    plain.pNext = &fl;
                }
            }
            VkImageFormatProperties2 lp = {VK_STRUCTURE_TYPE_IMAGE_FORMAT_PROPERTIES_2};
            VkResult lr = vkb_wire_vkGetPhysicalDeviceImageFormatProperties2(physicalDevice, &plain, &lp);
            if (lr == VK_SUCCESS) {
                pProps->imageFormatProperties = lp.imageFormatProperties;
                for (VkBaseOutStructure *b = pProps->pNext; b; b = b->pNext) {
                    if (b->sType == VK_STRUCTURE_TYPE_EXTERNAL_IMAGE_FORMAT_PROPERTIES) {
                        VkExternalMemoryProperties *wxp = &((VkExternalImageFormatProperties *)b)->externalMemoryProperties;
                        wxp->externalMemoryFeatures = VK_EXTERNAL_MEMORY_FEATURE_EXPORTABLE_BIT | VK_EXTERNAL_MEMORY_FEATURE_IMPORTABLE_BIT;
                        wxp->exportFromImportedHandleTypes = win_ei->handleType;
                        wxp->compatibleHandleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_KMT_BIT;
                    }
                }
            }
            return lr;
        }
    }
#endif
    VkResult r = vkb_wire_vkGetPhysicalDeviceImageFormatProperties2(physicalDevice, &info, pProps);"""
    if phys_anchor not in phys_txt:
        raise SystemExit("Could not patch image_format_properties2 in client/physdev.c")
    phys_txt = phys_txt.replace(phys_anchor, phys_replacement, 1)
    phys_p.write_text(phys_txt, encoding="utf-8")
    buffer_caps = "    vkb_wire_vkGetPhysicalDeviceExternalBufferProperties(physicalDevice, pInfo, pProps);"
    replace(root, "client/physdev.c", buffer_caps, """#ifdef _WIN32
    if (pInfo->handleType == VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT) {
        memset(&pProps->externalMemoryProperties, 0, sizeof(pProps->externalMemoryProperties));
        return;
    }
#endif
""" + buffer_caps)

    # 14. client/wsi.c: flush coherent memory before vkQueuePresentKHR
    wsi_txt2 = wsi_p.read_text(encoding="utf-8")
    wsi_txt2 = wsi_txt2.replace(
        "VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkQueuePresentKHR(VkQueue queue, const VkPresentInfoKHR *pPresentInfo)\n{",
        "VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkQueuePresentKHR(VkQueue queue, const VkPresentInfoKHR *pPresentInfo)\n{\n#ifdef _WIN32\n    VkResult upload = vkb_avf_coherent_flush_all(((vkb_queue *)queue)->device);\n    if (upload != VK_SUCCESS) return upload;\n#endif"
    )
    wsi_p.write_text(wsi_txt2, encoding="utf-8")

    print("PREPARE_MALIBRIDGE_WINDOWS=PASS")


if __name__ == "__main__":
    main()
