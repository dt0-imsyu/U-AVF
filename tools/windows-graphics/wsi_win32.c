/* SPDX-License-Identifier: GPL-3.0-or-later
 * Win32 WSI backend for MaliBridge Windows ARM64 Vulkan ICD.
 *
 * Implements VK_KHR_win32_surface presentation into a Win32 HWND via GDI
 * StretchDIBits (for standalone windowed apps over the fallback/H.264 desktop).
 * When VKBRIDGE_AVF_WSI=1 (or when the host AHB direct output is active for
 * dwm.exe), wsi.c routes presentation directly to malibridge-avf-present-client.c
 * -> Android 3-AHB SurfaceControl instead of GDI readback.
 */
#include "wsi.h"

#ifdef _WIN32
#include <windows.h>

typedef struct vkb_win32_sc {
    HWND hwnd;
    HDC hdc;
    uint32_t width;
    uint32_t height;
    BITMAPINFO bmi;
} vkb_win32_sc;

VkResult vkb_win32_surface_extent(vkb_surface *s, VkExtent2D *e)
{
    RECT rc;
    if (!s || !s->win32_hwnd || !IsWindow((HWND)s->win32_hwnd))
        return VK_ERROR_SURFACE_LOST_KHR;
    if (!GetClientRect((HWND)s->win32_hwnd, &rc))
        return VK_ERROR_SURFACE_LOST_KHR;
    LONG w = rc.right - rc.left;
    LONG h = rc.bottom - rc.top;
    if (w < 1) w = 1;
    if (h < 1) h = 1;
    e->width = (uint32_t)w;
    e->height = (uint32_t)h;
    return VK_SUCCESS;
}

static VkResult win32_init(vkb_swapchain *sc)
{
    if (!sc->copy_present)
        return VK_ERROR_INCOMPATIBLE_DRIVER;
    if (!sc->surface || !sc->surface->win32_hwnd || !IsWindow((HWND)sc->surface->win32_hwnd))
        return VK_ERROR_SURFACE_LOST_KHR;

    vkb_win32_sc *b = calloc(1, sizeof(*b));
    if (!b) return VK_ERROR_OUT_OF_HOST_MEMORY;
    b->hwnd = (HWND)sc->surface->win32_hwnd;
    b->hdc = GetDC(b->hwnd);
    if (!b->hdc) {
        free(b);
        return VK_ERROR_SURFACE_LOST_KHR;
    }
    b->width = sc->info.imageExtent.width;
    b->height = sc->info.imageExtent.height;
    b->bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
    b->bmi.bmiHeader.biWidth = (LONG)b->width;
    b->bmi.bmiHeader.biHeight = -(LONG)b->height; /* top-down DIB */
    b->bmi.bmiHeader.biPlanes = 1;
    b->bmi.bmiHeader.biBitCount = 32;
    b->bmi.bmiHeader.biCompression = BI_RGB;
    sc->bdata = b;
    return VK_SUCCESS;
}

static VkResult win32_present(vkb_swapchain *sc, uint32_t index, const VkPresentRegionKHR *region)
{
    (void)index;
    (void)region;
    vkb_win32_sc *b = sc->bdata;
    if (!b || !IsWindow(b->hwnd))
        return VK_ERROR_SURFACE_LOST_KHR;
    if (!sc->staging_ptr)
        return VK_SUCCESS;

    /* Swap RGBA -> BGRA in-place only if surface format is R8G8B8A8; B8G8R8A8 is native for BI_RGB. */
    uint8_t *pixels = sc->staging_ptr;
    int is_rgba = (sc->info.imageFormat == VK_FORMAT_R8G8B8A8_UNORM ||
                   sc->info.imageFormat == VK_FORMAT_R8G8B8A8_SRGB);
    if (is_rgba) {
        size_t count = (size_t)b->width * b->height;
        for (size_t i = 0; i < count; i++) {
            uint8_t t = pixels[i * 4 + 0];
            pixels[i * 4 + 0] = pixels[i * 4 + 2];
            pixels[i * 4 + 2] = t;
        }
    }

    StretchDIBits(b->hdc,
                  0, 0, (int)b->width, (int)b->height,
                  0, 0, (int)b->width, (int)b->height,
                  pixels, &b->bmi, DIB_RGB_COLORS, SRCCOPY);
    GdiFlush();
    return VK_SUCCESS;
}

static VkResult win32_wait_free(vkb_swapchain *sc, uint64_t timeout_ns)
{
    (void)sc;
    (void)timeout_ns;
    return VK_SUCCESS;
}

static void win32_destroy(vkb_swapchain *sc)
{
    vkb_win32_sc *b = sc->bdata;
    if (!b) return;
    if (b->hdc && b->hwnd) ReleaseDC(b->hwnd, b->hdc);
    free(b);
    sc->bdata = NULL;
}

const vkb_wsi_backend vkb_wsi_win32_backend = {
    .init = win32_init,
    .present = win32_present,
    .wait_free = win32_wait_free,
    .destroy = win32_destroy,
};

/* Stubs for Linux-only WSI/dmabuf symbols referenced by shared client files. */
const vkb_wsi_backend vkb_wsi_wayland_backend = {0};
const vkb_wsi_backend vkb_wsi_x11_backend = {0};

int vkb_wl_ahb_wanted(vkb_swapchain *sc)
{
    (void)sc;
    return 0;
}

VkResult vkb_xcb_surface_extent(vkb_surface *s, VkExtent2D *e)
{
    return vkb_win32_surface_extent(s, e);
}

void vkb_dmabuf_sync_submit(void) {}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkGetMemoryFdKHR(VkDevice device, const VkMemoryGetFdInfoKHR *info, int *pFd)
{
    (void)device; (void)info;
    if (pFd) *pFd = -1;
    return VK_ERROR_FEATURE_NOT_PRESENT;
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkGetSemaphoreFdKHR(VkDevice device, const VkSemaphoreGetFdInfoKHR *info, int *pFd)
{
    (void)device; (void)info;
    if (pFd) *pFd = -1;
    return VK_ERROR_FEATURE_NOT_PRESENT;
}

/* ============================================================================
 * Honest HOST_COHERENT implementation for Windows ARM64 over AVF copy-memory
 *
 * Uses Windows VirtualAlloc(MEM_WRITE_WATCH) + GetWriteWatch(WRITE_WATCH_FLAG_RESET)
 * to track dirty 4 KiB pages written by CPU at O(dirty_pages) cost without
 * scanning clean pages, flushing them before every queue submit / present / unmap,
 * and invalidating GPU-writable allocations after every fence/semaphore/event/idle
 * completion.
 * ============================================================================ */

static VkResult win32_avf_copy_span(vkb_device *dev, VkDeviceMemory mem_handle,
                                    uint8_t *local, VkDeviceSize offset,
                                    VkDeviceSize remaining, int upload,
                                    VkDeviceSize atom)
{
    VkDeviceSize chunk_limit = VKB_AVF_COPY_LIMIT;
    if (atom > 1 && chunk_limit > atom)
        chunk_limit -= (chunk_limit % atom);
    while (remaining) {
        uint32_t bytes = remaining > chunk_limit ? (uint32_t)chunk_limit : (uint32_t)remaining;
        vkb_call c;
        vkb_call_begin(&c, VKB_CMD_vkbAvfMemoryCopy, dev->obj.table);
        vkb_enc_u64(&c.e, dev->obj.remote);
        vkb_enc_u64(&c.e, (uint64_t)mem_handle);
        vkb_enc_u64(&c.e, offset);
        vkb_enc_u32(&c.e, bytes);
        vkb_enc_u8(&c.e, (uint8_t)upload);
        if (upload) vkb_enc_bytes(&c.e, local + (size_t)offset, bytes);
        if (!vkb_call_exec(&c)) return vkb_device_lost("vkbAvfMemoryCopy");
        VkResult result = (VkResult)vkb_dec_u32(&c.d);
        if (result == VK_SUCCESS && !upload) vkb_dec_bytes(&c.d, local + (size_t)offset, bytes);
        if (c.d.err || c.d.pos != c.d.len) result = VK_ERROR_DEVICE_LOST;
        vkb_call_end(&c);
        if (result != VK_SUCCESS) return vkb_note_fail("vkbAvfMemoryCopy", result);
        remaining -= bytes;
        offset += bytes;
    }
    return VK_SUCCESS;
}

typedef struct vkb_coh_entry {
    vkb_device *dev;
    VkDeviceMemory handle;
    vkb_memory *mem;
} vkb_coh_entry;

static CRITICAL_SECTION g_coh_cs;
static INIT_ONCE g_coh_once = INIT_ONCE_STATIC_INIT;
static vkb_coh_entry *g_coh_list;
static uint32_t g_coh_count;
static uint32_t g_coh_cap;

static VkResult coherent_pull_mapping(vkb_device *dev, VkDeviceMemory handle, vkb_memory *m);

static BOOL CALLBACK coh_init_once(PINIT_ONCE once, PVOID param, PVOID *ctx)
{
    (void)once; (void)param; (void)ctx;
    InitializeCriticalSection(&g_coh_cs);
    return TRUE;
}

static void coh_lock(void)
{
    InitOnceExecuteOnce(&g_coh_once, coh_init_once, NULL, NULL);
    EnterCriticalSection(&g_coh_cs);
}

static void coh_unlock(void)
{
    LeaveCriticalSection(&g_coh_cs);
}

void *vkb_win32_avf_shadow_alloc(size_t size)
{
    return VirtualAlloc(NULL, size, MEM_RESERVE | MEM_COMMIT | MEM_WRITE_WATCH, PAGE_READWRITE);
}

VkResult vkb_avf_coherent_track(vkb_device *dev, VkDeviceMemory handle, vkb_memory *mem)
{
    coh_lock();
    if (dev->avf_coherent_failed) {
        coh_unlock();
        return VK_ERROR_DEVICE_LOST;
    }
    // Vulkan callers may map only after waiting for a GPU write. That
    // completed write could not have refreshed a mapping that did not exist.
    if (mem->avf_gpu_writable && coherent_pull_mapping(dev, handle, mem) != VK_SUCCESS) {
        dev->avf_coherent_failed = 1;
        coh_unlock();
        return VK_ERROR_DEVICE_LOST;
    }
    for (uint32_t i = 0; i < g_coh_count; i++) {
        if (g_coh_list[i].dev == dev && g_coh_list[i].handle == handle) {
            g_coh_list[i].mem = mem;
            coh_unlock();
            return VK_SUCCESS;
        }
    }
    if (g_coh_count == g_coh_cap) {
        uint32_t ncap = g_coh_cap ? g_coh_cap * 2 : 64;
        vkb_coh_entry *nl = realloc(g_coh_list, ncap * sizeof(*nl));
        if (!nl) {
            coh_unlock();
            return VK_ERROR_OUT_OF_HOST_MEMORY;
        }
        g_coh_list = nl;
        g_coh_cap = ncap;
    }
    g_coh_list[g_coh_count].dev = dev;
    g_coh_list[g_coh_count].handle = handle;
    g_coh_list[g_coh_count].mem = mem;
    g_coh_count++;
    coh_unlock();
    return VK_SUCCESS;
}

void vkb_avf_coherent_untrack(vkb_device *dev, VkDeviceMemory handle)
{
    coh_lock();
    for (uint32_t i = 0; i < g_coh_count; i++) {
        if (g_coh_list[i].dev == dev && g_coh_list[i].handle == handle) {
            g_coh_list[i] = g_coh_list[--g_coh_count];
            break;
        }
    }
    coh_unlock();
}

void vkb_avf_coherent_forget_device(vkb_device *dev)
{
    coh_lock();
    for (uint32_t i = 0; i < g_coh_count;) {
        if (g_coh_list[i].dev == dev)
            g_coh_list[i] = g_coh_list[--g_coh_count];
        else
            i++;
    }
    coh_unlock();
}

static int ptr_cmp(const void *a, const void *b)
{
    uintptr_t pa = *(const uintptr_t *)a;
    uintptr_t pb = *(const uintptr_t *)b;
    return (pa > pb) - (pa < pb);
}

static void coherent_mapped_span(const vkb_memory *m, VkDeviceSize atom,
                                 VkDeviceSize *first, VkDeviceSize *end)
{
    *first = m->avf_map_offset - m->avf_map_offset % atom;
    const VkDeviceSize last_byte = m->avf_map_offset + m->avf_map_size;
    const VkDeviceSize padding = (atom - last_byte % atom) % atom;
    const VkDeviceSize available = m->size - last_byte;
    *end = last_byte + (padding < available ? padding : available);
}

static VkResult coherent_pull_mapping(vkb_device *dev, VkDeviceMemory handle, vkb_memory *m)
{
    VkDeviceSize atom = dev->pd ? dev->pd->props.limits.nonCoherentAtomSize : 64;
    if (!atom) atom = 64;
    VkDeviceSize first, end;
    coherent_mapped_span(m, atom, &first, &end);
    uint8_t *shadow = (uint8_t *)m->ptr;
    VkResult result = win32_avf_copy_span(dev, handle, shadow, first, end - first, 0, atom);
    if (result != VK_SUCCESS)
        return result;
    return ResetWriteWatch(shadow + (size_t)first, (SIZE_T)(end - first))
        ? vkb_device_lost("ResetWriteWatch") : VK_SUCCESS;
}

static VkResult coherent_flush_mapping(vkb_device *dev, VkDeviceMemory handle, vkb_memory *m)
{
    if (!m->avf_map_size) return VK_SUCCESS;
    VkDeviceSize atom = dev->pd ? dev->pd->props.limits.nonCoherentAtomSize : 64;
    if (!atom) atom = 64;
    uint8_t *base = (uint8_t *)m->ptr;
    SYSTEM_INFO system;
    GetSystemInfo(&system);
    const VkDeviceSize page = system.dwPageSize;
    if (!page || page % atom) return vkb_device_lost("AVF coherent page alignment");
    VkDeviceSize mapped_first, end;
    coherent_mapped_span(m, atom, &mapped_first, &end);
    PVOID addrs[512];
    const VkDeviceSize window = page * ARRAYSIZE(addrs);
    for (VkDeviceSize start = m->avf_map_offset - m->avf_map_offset % page; start < end;) {
        const VkDeviceSize length = end - start < window ? end - start : window;
        ULONG_PTR count = ARRAYSIZE(addrs);
        DWORD gran = 0;
        if (GetWriteWatch(WRITE_WATCH_FLAG_RESET, base + (size_t)start, (SIZE_T)length,
                          addrs, &count, &gran) || gran != page)
            return vkb_device_lost("GetWriteWatch");
        start += length;
        if (!count) continue;
        if (count > 1) qsort(addrs, (size_t)count, sizeof(PVOID), ptr_cmp);
        for (ULONG_PTR i = 0; i < count;) {
            VkDeviceSize first = (uintptr_t)addrs[i++] - (uintptr_t)base;
            VkDeviceSize last = first + page;
            // A clean page between dirty pages may contain newer GPU data.
            while (i < count && (uintptr_t)addrs[i] - (uintptr_t)base == last) {
                last += page;
                i++;
            }
            if (first < mapped_first) first = mapped_first;
            if (last > end) last = end;
            if (win32_avf_copy_span(dev, handle, base, first, last - first, 1, atom) != VK_SUCCESS)
                return VK_ERROR_DEVICE_LOST;
        }
    }
    return VK_SUCCESS;
}

VkResult vkb_avf_coherent_flush_all(vkb_device *dev)
{
    VkResult result = VK_SUCCESS;
    coh_lock();
    if (dev->avf_coherent_failed) {
        coh_unlock();
        return VK_ERROR_DEVICE_LOST;
    }
    for (uint32_t i = 0; i < g_coh_count; i++) {
        if (g_coh_list[i].dev == dev) {
            result = coherent_flush_mapping(dev, g_coh_list[i].handle, g_coh_list[i].mem);
            if (result != VK_SUCCESS) break;
        }
    }
    if (result != VK_SUCCESS)
        dev->avf_coherent_failed = 1;
    coh_unlock();
    return result;
}

void vkb_avf_coherent_flush_one(vkb_device *dev, VkDeviceMemory handle, vkb_memory *m)
{
    coh_lock();
    if (!dev->avf_coherent_failed && coherent_flush_mapping(dev, handle, m) != VK_SUCCESS)
        dev->avf_coherent_failed = 1;
    coh_unlock();
}

VkResult vkb_avf_coherent_invalidate_all(vkb_device *dev)
{
    coh_lock();
    for (uint32_t i = 0; !dev->avf_coherent_failed && i < g_coh_count; i++) {
        vkb_coh_entry *e = &g_coh_list[i];
        if (e->dev != dev || !e->mem || !e->mem->avf_map_size || !e->mem->avf_gpu_writable)
            continue;
        vkb_memory *m = e->mem;
        // A completion can cover only part of the work already submitted.
        // Refresh the mapping again at the next completion even with no new submit.
        if (coherent_flush_mapping(dev, e->handle, m) != VK_SUCCESS ||
            coherent_pull_mapping(dev, e->handle, m) != VK_SUCCESS) {
            dev->avf_coherent_failed = 1;
        }
    }
    VkResult result = dev->avf_coherent_failed ? VK_ERROR_DEVICE_LOST : VK_SUCCESS;
    coh_unlock();
    return result;
}

/* ============================================================================
 * Cross-process KMT external memory (VK_KHR_external_memory_win32)
 * ============================================================================ */

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkGetMemoryWin32HandleKHR(
    VkDevice device, const VkMemoryGetWin32HandleInfoKHR *pGetWin32HandleInfo, HANDLE *pHandle)
{
    if (!pGetWin32HandleInfo || !pHandle) return VK_ERROR_INITIALIZATION_FAILED;
    *pHandle = NULL;
    // A bridge share ID cannot be duplicated or closed as a Windows NT handle.
    if (pGetWin32HandleInfo->handleType != VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_KMT_BIT)
        return VK_ERROR_INVALID_EXTERNAL_HANDLE;
    vkb_device *dev = vkb_dev(device);
    vkb_memory *m = vkb_map_get(&dev->memories, (uint64_t)pGetWin32HandleInfo->memory);
    if (!m) return VK_ERROR_INVALID_EXTERNAL_HANDLE;

    vkb_call c;
    vkb_call_begin(&c, VKB_CMD_vkbAvfMemoryCopy, dev->obj.table);
    vkb_enc_u64(&c.e, dev->obj.remote);
    vkb_enc_u64(&c.e, (uint64_t)pGetWin32HandleInfo->memory);
    vkb_enc_u64(&c.e, m->size);
    vkb_enc_u32(&c.e, 0);
    vkb_enc_u8(&c.e, 2); /* KMT Export */
    if (!vkb_call_exec(&c)) return vkb_device_lost("vkbAvfKmtExport");
    VkResult res = (VkResult)vkb_dec_u32(&c.d);
    uint32_t kmt_h = vkb_dec_u32(&c.d);
    uint32_t mem_bits = vkb_dec_u32(&c.d);
    (void)mem_bits;
    if (c.d.err || c.d.pos != c.d.len) res = VK_ERROR_DEVICE_LOST;
    vkb_call_end(&c);
    if (res == VK_SUCCESS && kmt_h) {
        *pHandle = (HANDLE)(uintptr_t)kmt_h;
        VKB_DBG("AVF_KMT_EVENT op=export share=0x%08x table=%u pid=%lu tick_ms=%llu",
                kmt_h, dev->obj.table, GetCurrentProcessId(), (unsigned long long)GetTickCount64());
        return VK_SUCCESS;
    }
    return res == VK_SUCCESS ? VK_ERROR_INVALID_EXTERNAL_HANDLE : res;
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkGetMemoryWin32HandlePropertiesKHR(
    VkDevice device, VkExternalMemoryHandleTypeFlagBits handleType, HANDLE handle,
    VkMemoryWin32HandlePropertiesKHR *pMemoryWin32HandleProperties)
{
    (void)device; (void)handleType; (void)handle;
    // This query is for non-opaque types. The Windows bridge exposes none.
    if (pMemoryWin32HandleProperties)
        pMemoryWin32HandleProperties->memoryTypeBits = 0;
    return VK_ERROR_INVALID_EXTERNAL_HANDLE;
}

VkResult vkb_win32_kmt_import(vkb_device *dev, uint32_t kmt_handle, VkDeviceSize alloc_size,
                              uint32_t server_type, VkImage ded_image, VkDeviceMemory *pMemory)
{
    vkb_call c;
    vkb_call_begin(&c, VKB_CMD_vkbAvfMemoryCopy, dev->obj.table);
    vkb_enc_u64(&c.e, dev->obj.remote);
    vkb_enc_u64(&c.e, (uint64_t)kmt_handle);
    vkb_enc_u64(&c.e, alloc_size);
    vkb_enc_u32(&c.e, server_type);
    vkb_enc_u8(&c.e, 3); /* KMT Import */
    if (ded_image) vkb_enc_u64(&c.e, (uint64_t)ded_image);
    if (!vkb_call_exec(&c)) return vkb_device_lost("vkbAvfKmtImport");
    VkResult res = (VkResult)vkb_dec_u32(&c.d);
    uint64_t remote_mem = vkb_dec_u64(&c.d);
    if (c.d.err || c.d.pos != c.d.len) res = VK_ERROR_DEVICE_LOST;
    vkb_call_end(&c);
    if (res == VK_SUCCESS && remote_mem) {
        *pMemory = (VkDeviceMemory)remote_mem;
        VKB_DBG("AVF_KMT_EVENT op=import share=0x%08x table=%u pid=%lu tick_ms=%llu",
                kmt_handle, dev->obj.table, GetCurrentProcessId(), (unsigned long long)GetTickCount64());
        return VK_SUCCESS;
    }
    return res == VK_SUCCESS ? VK_ERROR_INVALID_EXTERNAL_HANDLE : res;
}

// d3dkmthk.h is not provided by llvm-mingw. These are its 64-bit
// Create, Open, Acquire and Release keyed-mutex layouts.
typedef struct {
    uint64_t initial;
    UINT shared, local;
} win32_keyed_create;
typedef struct {
    UINT shared, local;
} win32_keyed_open;
typedef struct {
    UINT local;
    uint64_t key;
    LARGE_INTEGER *timeout;
    uint64_t fence;
} win32_keyed_acquire;
typedef struct {
    UINT local;
    uint64_t key, fence;
} win32_keyed_release;

_Static_assert(sizeof(win32_keyed_acquire) == 32, "D3DKMT keyed mutex acquire layout");
_Static_assert(sizeof(win32_keyed_release) == 24, "D3DKMT keyed mutex release layout");

static struct {
    LONG (WINAPI *create)(win32_keyed_create *);
    LONG (WINAPI *open)(win32_keyed_open *);
    LONG (WINAPI *acquire)(win32_keyed_acquire *);
    LONG (WINAPI *release)(win32_keyed_release *);
    LONG (WINAPI *destroy)(const UINT *);
} keyed_ops;
static INIT_ONCE keyed_once = INIT_ONCE_STATIC_INIT;

static BOOL CALLBACK win32_keyed_resolve(PINIT_ONCE once, PVOID param, PVOID *ctx)
{
    (void)once; (void)param; (void)ctx;
    HMODULE gdi = GetModuleHandleW(L"gdi32.dll");
    if (!gdi) gdi = LoadLibraryExW(L"gdi32.dll", NULL, LOAD_LIBRARY_SEARCH_SYSTEM32);
    if (!gdi) return FALSE;
    keyed_ops.create = (void *)GetProcAddress(gdi, "D3DKMTCreateKeyedMutex");
    keyed_ops.open = (void *)GetProcAddress(gdi, "D3DKMTOpenKeyedMutex");
    keyed_ops.acquire = (void *)GetProcAddress(gdi, "D3DKMTAcquireKeyedMutex");
    keyed_ops.release = (void *)GetProcAddress(gdi, "D3DKMTReleaseKeyedMutex");
    keyed_ops.destroy = (void *)GetProcAddress(gdi, "D3DKMTDestroyKeyedMutex");
    return keyed_ops.create && keyed_ops.open && keyed_ops.acquire && keyed_ops.release && keyed_ops.destroy;
}

void vkb_win32_keyed_destroy(vkb_memory *memory)
{
    if (memory->avf_keyed_local) keyed_ops.destroy(&memory->avf_keyed_local);
}

static VkResult win32_kmt_metadata(VkDevice device, uint64_t id, uint32_t size,
                                  const void *publish, void *read, uint32_t *keyed)
{
    if (!device || !id || !size || size > 128 || (!publish && !read))
        return VK_ERROR_INVALID_EXTERNAL_HANDLE;
    vkb_device *dev = vkb_dev(device);
    vkb_call c;
    vkb_call_begin(&c, VKB_CMD_vkbAvfMemoryCopy, dev->obj.table);
    vkb_enc_u64(&c.e, dev->obj.remote);
    vkb_enc_u64(&c.e, id);
    vkb_enc_u64(&c.e, publish ? *keyed : 0);
    vkb_enc_u32(&c.e, size);
    vkb_enc_u8(&c.e, publish ? 5 : 6);
    if (publish) vkb_enc_bytes(&c.e, publish, size);
    if (!vkb_call_exec(&c)) return vkb_device_lost("uavf shared texture metadata");
    VkResult result = (VkResult)vkb_dec_u32(&c.d);
    if (result == VK_SUCCESS && read) {
        *keyed = vkb_dec_u32(&c.d);
        vkb_dec_bytes(&c.d, read, size);
    }
    if (c.d.err || c.d.pos != c.d.len) result = VK_ERROR_DEVICE_LOST;
    vkb_call_end(&c);
    return result;
}

VKAPI_ATTR VkResult VKAPI_CALL uavfVkSetSharedTextureMetadata(
    VkDevice device, VkDeviceMemory memory, const void *metadata, uint32_t size, VkBool32 keyed)
{
    vkb_memory *m = vkb_map_get(&vkb_dev(device)->memories, (uint64_t)memory);
    if (!m || !metadata) return VK_ERROR_INVALID_EXTERNAL_HANDLE;
    if (keyed && m->avf_keyed_shared)
        return win32_kmt_metadata(device, (uint64_t)memory, size, metadata, NULL, &m->avf_keyed_shared);
    win32_keyed_create native = {0};
    if (keyed) {
        if (!InitOnceExecuteOnce(&keyed_once, win32_keyed_resolve, NULL, NULL))
            return VK_ERROR_FEATURE_NOT_PRESENT;
        if (keyed_ops.create(&native) || !native.local || !native.shared) {
            if (native.local) keyed_ops.destroy(&native.local);
            return VK_ERROR_FEATURE_NOT_PRESENT;
        }
    }
    VkResult result = win32_kmt_metadata(device, (uint64_t)memory, size, metadata, NULL, &native.shared);
    if (result == VK_SUCCESS) {
        m->avf_keyed_local = native.local;
        m->avf_keyed_shared = native.shared;
    } else if (native.local) {
        keyed_ops.destroy(&native.local);
    }
    return result;
}

VKAPI_ATTR VkResult VKAPI_CALL uavfVkGetSharedTextureMetadata(
    VkDevice device, HANDLE share, void *metadata, uint32_t size)
{
    const uintptr_t id = (uintptr_t)share;
    if (id < 0x40000001u || id > UINT32_MAX) return VK_ERROR_INVALID_EXTERNAL_HANDLE;
    uint32_t keyed;
    return win32_kmt_metadata(device, id, size, NULL, metadata, &keyed);
}

VKAPI_ATTR VkResult VKAPI_CALL uavfVkOpenSharedTextureMutex(
    VkDevice device, VkDeviceMemory memory, HANDLE share, uint32_t metadata_size)
{
    const uintptr_t id = (uintptr_t)share;
    vkb_memory *m = vkb_map_get(&vkb_dev(device)->memories, (uint64_t)memory);
    if (!m || m->avf_keyed_local || id < 0x40000001u || id > UINT32_MAX ||
            m->avf_import_share != id)
        return VK_ERROR_INVALID_EXTERNAL_HANDLE;
    uint8_t metadata[128];
    win32_keyed_open native = {0};
    VkResult result = win32_kmt_metadata(device, id, metadata_size, NULL, metadata, &native.shared);
    if (result != VK_SUCCESS) return result;
    if (!native.shared || !InitOnceExecuteOnce(&keyed_once, win32_keyed_resolve, NULL, NULL) ||
            keyed_ops.open(&native) || !native.local)
        return VK_ERROR_INVALID_EXTERNAL_HANDLE;
    m->avf_keyed_local = native.local;
    return VK_SUCCESS;
}

VKAPI_ATTR VkResult VKAPI_CALL uavfVkAcquireSharedTextureMutex(
    VkDevice device, VkDeviceMemory memory, uint64_t key, uint32_t timeout_ms)
{
    vkb_memory *m = vkb_map_get(&vkb_dev(device)->memories, (uint64_t)memory);
    if (!m || !m->avf_keyed_local) return VK_ERROR_INVALID_EXTERNAL_HANDLE;
    LARGE_INTEGER timeout = {.QuadPart = -(int64_t)timeout_ms * 10000};
    win32_keyed_acquire native = {m->avf_keyed_local, key,
                                  timeout_ms == INFINITE ? NULL : &timeout, 0};
    const LONG status = keyed_ops.acquire(&native);
    if (!status) {
        m->avf_keyed_fence = native.fence;
        return VK_SUCCESS;
    }
    if (status == WAIT_TIMEOUT) return VK_TIMEOUT;
    if (status == WAIT_ABANDONED_0) return VK_ERROR_DEVICE_LOST;
    return VK_ERROR_UNKNOWN;
}

VKAPI_ATTR VkResult VKAPI_CALL uavfVkReleaseSharedTextureMutex(
    VkDevice device, VkDeviceMemory memory, uint64_t key)
{
    vkb_memory *m = vkb_map_get(&vkb_dev(device)->memories, (uint64_t)memory);
    if (!m || !m->avf_keyed_local) return VK_ERROR_INVALID_EXTERNAL_HANDLE;
    win32_keyed_release native = {m->avf_keyed_local, key, m->avf_keyed_fence};
    return keyed_ops.release(&native) ? VK_ERROR_UNKNOWN : VK_SUCCESS;
}

#endif /* _WIN32 */
