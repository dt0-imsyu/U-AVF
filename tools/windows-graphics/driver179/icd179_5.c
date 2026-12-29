#include "qa_origin.h"
/* SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 ASEbrahim and MaliBridge contributors
 *
 * Loader interface, instances, physical devices, devices and queues.
 */
#define _GNU_SOURCE
#include "vkb_client.h"
#include "etw79.h"

#ifdef _WIN32
#include "queue1390.h"
#endif

#include "gen/vkb_client_gen.h"
#include "wsi.h"

#include <stdio.h>
#include <strings.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#include "q1545.h"
extern VkBool32 VKAPI_CALL uavfVkCheckSampledTypes134(VkDevice,VkFormat,VkResult*);
extern VkBool32 VKAPI_CALL uavfVkCanSubmitPair1545(VkDevice,VkCommandBuffer,VkCommandBuffer);
extern int q1545prepare(vkb_queue*,VkCommandBuffer,VkCommandBuffer,q1545job*);
extern void q1545publish(q1545job*,VkCommandBuffer,VkCommandBuffer);
extern VkResult q1545_submit2_flush(vkb_device*,uintptr_t,q1545job*);
static VkResult VKAPI_CALL uavfVkOrderedSubmitPair1545(VkQueue,const VkSubmitInfo2*,VkCommandBuffer,VkCommandBuffer);


#ifdef _WIN32
typedef struct uavf_gpu_tel_shm_icd {
    volatile LONG version;
    volatile LONG reserved;
    volatile LONG64 busy_us_total;
    volatile LONG64 watermark_qpc;
    LONG64 qpc_freq;
} uavf_gpu_tel_shm_icd;

static uavf_gpu_tel_shm_icd *g_uavf_tel = NULL;
static volatile LONG g_uavf_tel_init = 0;
static volatile LONG64 g_uavf_last_sub_qpc = 0;
static volatile LONG g_uavf_sub_inflight = 0;

static uavf_gpu_tel_shm_icd *uavf_tel_get(void)
{
    if (g_uavf_tel_init == 2) return g_uavf_tel;
    if (InterlockedCompareExchange(&g_uavf_tel_init, 1, 0) == 0) {
        HANDLE hm = OpenFileMappingA(FILE_MAP_WRITE | FILE_MAP_READ, FALSE, "Global\\UavfGpuTelemetryV1");
        if (hm) {
            uavf_gpu_tel_shm_icd *p = (uavf_gpu_tel_shm_icd *)MapViewOfFile(hm, FILE_MAP_WRITE | FILE_MAP_READ, 0, 0, sizeof(*p));
            if (p && p->version == 1 && p->qpc_freq > 0) g_uavf_tel = p;
            else if (p) UnmapViewOfFile(p);
            CloseHandle(hm);
        }
        g_uavf_tel_init = 2;
    }
    return g_uavf_tel;
}

static void uavf_tel_on_submit(void)
{
    LARGE_INTEGER now;
    QueryPerformanceCounter(&now);
    InterlockedExchange64(&g_uavf_last_sub_qpc, now.QuadPart);
    InterlockedIncrement(&g_uavf_sub_inflight);
}

static void uavf_tel_on_complete(LONG64 wait_start_qpc)
{
    uavf_gpu_tel_shm_icd *t = uavf_tel_get();
    if (!t) return;
    LONG64 sub = InterlockedCompareExchange64(&g_uavf_last_sub_qpc, 0, 0);
    if (sub <= 0) return;
    LARGE_INTEGER end;
    QueryPerformanceCounter(&end);
    LONG64 start = (wait_start_qpc > sub) ? wait_start_qpc : sub;
    if (end.QuadPart <= start) return;
    /* Merge overlapping intervals across all processes using shared watermark_qpc */
    for (int spin = 0; spin < 8; spin++) {
        LONG64 wm = InterlockedCompareExchange64(&t->watermark_qpc, 0, 0);
        if (end.QuadPart <= wm) break;
        LONG64 eff_start = (start > wm) ? start : wm;
        if (InterlockedCompareExchange64(&t->watermark_qpc, end.QuadPart, wm) == wm) {
            LONG64 dt_qpc = end.QuadPart - eff_start;
            LONG64 us = (dt_qpc * 1000000LL) / t->qpc_freq;
            if (us > 80000LL) us = 80000LL;
            if (us > 0) InterlockedExchangeAdd64(&t->busy_us_total, us);
            break;
        }
    }
    if (InterlockedCompareExchange(&g_uavf_sub_inflight, 0, 0) > 0)
        InterlockedDecrement(&g_uavf_sub_inflight);
}
#endif

int vkb_poll_nobarrier(void);
/* ------------------------------------------------------------------ proc lookup */

static int proc_cmp(const void *a, const void *b)
{
    return strcmp(((const vkb_proc_desc *)a)->name, ((const vkb_proc_desc *)b)->name);
}

static vkb_proc_desc *sorted_procs;
static pthread_once_t procs_once = PTHREAD_ONCE_INIT;

static void procs_init(void)
{
    sorted_procs = malloc(vkb_client_proc_count * sizeof(vkb_proc_desc));
    memcpy(sorted_procs, vkb_client_procs, vkb_client_proc_count * sizeof(vkb_proc_desc));
    qsort(sorted_procs, vkb_client_proc_count, sizeof(vkb_proc_desc), proc_cmp);
}

static const vkb_proc_desc *find_proc(const char *name)
{
    pthread_once(&procs_once, procs_init);
    vkb_proc_desc key = {name, NULL, 0, NULL};
    return bsearch(&key, sorted_procs, vkb_client_proc_count, sizeof(vkb_proc_desc), proc_cmp);
}

int vkb_device_ext_enabled(const vkb_device *d, const char *name)
{
    for (uint32_t i = 0; i < d->enabled_ext_count; i++)
        if (!strcmp(d->enabled_exts[i], name)) return 1;
    return 0;
}

/* "A|B": any of the extensions that bring a command (the proc table's ext). */
static int any_listed(const char *list, int (*has)(const void *, const char *), const void *o)
{
    char one[VK_MAX_EXTENSION_NAME_SIZE];
    for (const char *p = list; *p;) {
        size_t n = strcspn(p, "|");
        snprintf(one, sizeof(one), "%.*s", (int)n, p);
        if (has(o, one)) return 1;
        p += n + (p[n] == '|');
    }
    return 0;
}

static int dev_has(const void *d, const char *name) { return vkb_device_ext_enabled(d, name); }

static int pd_has(const void *o, const char *name)
{
    const vkb_physdev *pd = o;
    for (uint32_t i = 0; i < pd->next; i++)
        if (!strcmp(pd->exts[i].extensionName, name)) return 1;
    return 0;
}

/* Physical-device commands of device extensions (generated entry points): vkGetInstanceProcAddr
 * gives them for every device, as the loader-ICD interface has it; on a device without one of
 * `list` (as the app sees it: hidden ones are not there) they say there is nothing instead of
 * asking the server, whose driver may not have them at all (DroidDeck#165). */
int vkb_physdev_has_ext(VkPhysicalDevice p, const char *list)
{
    vkb_physdev *pd = vkb_pd(p);
    if (!vkb_physdev_ready(pd)) return 0;
    return any_listed(list, pd_has, pd);
}

/* Core commands the server gives a device below their version. Zink (Mesa 26.2) binds vertex
 * buffers with vkCmdBindVertexBuffers2 on every device, also below Vulkan 1.3 and without
 * VK_EXT_extended_dynamic_state (strides NULL then); with no such command it calls a null pointer
 * at its first draw. Where the server emulates dynamic rendering (Mali's Vulkan 1.1 drivers, for
 * Zink) it has that one as vkCmdBindVertexBuffers when the driver lacks it (server_emu_dynrend.c). */
static int beyond_version(const vkb_device *dev, const char *name)
{
    return dev->pd && (dev->pd->info.emu & VKB_EMU_DYN_RENDER) && !strcmp(name, "vkCmdBindVertexBuffers2");
}

PFN_vkVoidFunction vkb_lookup_proc(const char *name, int level_max, vkb_device *dev, vkb_instance *inst)
{
    (void)inst;
    if (!name) return NULL;
    const vkb_proc_desc *p = find_proc(name);
    if (!p) return NULL;
    if (level_max == VKB_LEVEL_DEVICE) {
        if (p->level != VKB_LEVEL_DEVICE) return NULL;
        if (dev && p->ext && !any_listed(p->ext, dev_has, dev)) return NULL;
        /* Core commands newer than the device's Vulkan version do not exist for it. */
        if (dev && p->core && p->core > dev->api_version && !beyond_version(dev, name)) return NULL;
    }
    return p->fn;
}

/* ------------------------------------------------------------------ loader entry points */

VKB_EXPORT VKAPI_ATTR VkResult VKAPI_CALL vk_icdNegotiateLoaderICDInterfaceVersion(uint32_t *pVersion)
{
    if (*pVersion > 5) *pVersion = 5;
    return VK_SUCCESS;
}

VKB_EXPORT VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vk_icdGetInstanceProcAddr(VkInstance instance, const char *pName)
{
    if (!pName) return NULL;
    if (!instance) {
        const vkb_proc_desc *p = find_proc(pName);
        if (!p) return NULL;
        if (p->level == VKB_LEVEL_GLOBAL || !strcmp(pName, "vkGetInstanceProcAddr")) return p->fn;
        return NULL;
    }
    return vkb_lookup_proc(pName, VKB_LEVEL_DEVICE + 1, NULL, vkb_inst(instance));
}

VKB_EXPORT VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vk_icdGetPhysicalDeviceProcAddr(VkInstance instance, const char *pName)
{
    const vkb_proc_desc *p = find_proc(pName);
    if (!p || p->level != VKB_LEVEL_PHYSDEV) return NULL;
    (void)instance;
    return p->fn;
}

VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkb_ep_vkGetInstanceProcAddr(VkInstance instance, const char *pName)
{
    return vk_icdGetInstanceProcAddr(instance, pName);
}

VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL vkb_ep_vkGetDeviceProcAddr(VkDevice device, const char *pName)
{
#ifdef _WIN32
    if (pName && !strcmp(pName, "vkGetMemoryWin32HandleKHR")) return (PFN_vkVoidFunction)vkb_ep_vkGetMemoryWin32HandleKHR;
    if (pName && !strcmp(pName, "vkGetMemoryWin32HandlePropertiesKHR")) return (PFN_vkVoidFunction)vkb_ep_vkGetMemoryWin32HandlePropertiesKHR;
    if (device && pName && !strcmp(pName,"uavfVkCheckSampledTypes134")) return (PFN_vkVoidFunction)uavfVkCheckSampledTypes134;
    if (device && pName && !strcmp(pName,"uavfVkCanSubmitPair1545")) return (PFN_vkVoidFunction)uavfVkCanSubmitPair1545;
    if (device && pName && !strcmp(pName,"uavfVkOrderedSubmitPair1545")) return (PFN_vkVoidFunction)uavfVkOrderedSubmitPair1545;
    if (device && pName && !strcmp(pName, "uavfVkSetSharedTextureMetadata")) return (PFN_vkVoidFunction)uavfVkSetSharedTextureMetadata;
    if (device && pName && !strcmp(pName, "uavfVkGetSharedTextureMetadata")) return (PFN_vkVoidFunction)uavfVkGetSharedTextureMetadata;
    if (device && pName && !strcmp(pName, "uavfVkOpenSharedTextureMutex")) return (PFN_vkVoidFunction)uavfVkOpenSharedTextureMutex;
    if (device && pName && !strcmp(pName, "uavfVkAcquireSharedTextureMutex")) return (PFN_vkVoidFunction)uavfVkAcquireSharedTextureMutex;
    if (device && pName && !strcmp(pName, "uavfVkReleaseSharedTextureMutex")) return (PFN_vkVoidFunction)uavfVkReleaseSharedTextureMutex;
#endif
    return vkb_lookup_proc(pName, VKB_LEVEL_DEVICE, vkb_dev(device), NULL);
}

/* ------------------------------------------------------------------ wrapping server objects */

void *vkb_wrap(VkObjectType type, const void *parent, uint64_t remote)
{
    if (!remote) return NULL;
    switch (type) {
    case VK_OBJECT_TYPE_PHYSICAL_DEVICE: {
        vkb_instance *inst = (vkb_instance *)parent;
        pthread_mutex_lock(&inst->lock);
        vkb_physdev *pd = inst->pds;
        while (pd && pd->obj.remote != remote) pd = pd->list_next;
        if (!pd) {
            pd = calloc(1, sizeof(*pd));
            pd->obj.loader.loaderMagic = ICD_LOADER_MAGIC;
            pd->obj.type = type;
            pd->obj.remote = remote;
            pd->obj.table = inst->obj.table;
            pd->instance = inst;
            pthread_mutex_init(&pd->lock, NULL);
            pd->list_next = inst->pds;
            inst->pds = pd;
        }
        pthread_mutex_unlock(&inst->lock);
        return pd;
    }
    case VK_OBJECT_TYPE_QUEUE: {
        vkb_device *dev = (vkb_device *)parent;
        pthread_mutex_lock(&dev->lock);
        vkb_queue *q = dev->queues;
        while (q && q->obj.remote != remote) q = q->next;
        if (!q) {
            q = calloc(1, sizeof(*q));
            q->obj.loader.loaderMagic = ICD_LOADER_MAGIC;
            q->obj.type = type;
            q->obj.remote = remote;
            q->obj.table = dev->obj.table;
            q->device = dev;
            q->next = dev->queues;
            dev->queues = q;
        }
        pthread_mutex_unlock(&dev->lock);
        return q;
    }
    case VK_OBJECT_TYPE_COMMAND_BUFFER: {
        vkb_device *dev = (vkb_device *)parent;
        vkb_cmdbuf *cb = calloc(1, sizeof(*cb));
        cb->obj.loader.loaderMagic = ICD_LOADER_MAGIC;
        cb->obj.type = type;
        cb->obj.remote = remote;
        cb->obj.table = dev->obj.table;
        cb->device = dev;
        vkb_enc_init(&cb->stream);
        return cb;
    }
    default:
        VKB_ERR("internal: cannot wrap object type %d", type);
        return NULL;
    }
}

/* ------------------------------------------------------------------ instance */

static uint32_t server_instance_version(void)
{
    static uint32_t v;
    if (!v) {
        uint32_t sv = VK_API_VERSION_1_0;
        if (vkb_wire_vkEnumerateInstanceVersion(&sv) != VK_SUCCESS) return VK_API_VERSION_1_0;
        extern uint32_t vkb_max_api(void);
        v = sv < vkb_max_api() ? sv : vkb_max_api();
    }
    return v;
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkEnumerateInstanceVersion(uint32_t *pApiVersion)
{
    if (!vkb_connected()) {
        *pApiVersion = VK_API_VERSION_1_0;
        return VK_SUCCESS;
    }
    *pApiVersion = server_instance_version();
    return VK_SUCCESS;
}

static const char *const client_instance_exts[] = {
    #ifdef _WIN32
    "VK_KHR_surface", "VK_KHR_win32_surface",
#else
    "VK_KHR_surface", "VK_KHR_wayland_surface", "VK_KHR_xcb_surface", "VK_KHR_xlib_surface",
#endif
    "VK_EXT_headless_surface", "VK_KHR_get_surface_capabilities2", "VK_EXT_swapchain_colorspace",
    "VK_EXT_debug_utils",
};

static int bridged_ext(const char *name, int device)
{
    for (int i = 0; i < VKB_EXT_COUNT; i++)
        if (vkb_exts[i].device == device && !vkb_exts[i].client && !strcmp(vkb_exts[i].name, name)) return 1;
    return 0;
}

static VkResult fill_props(const VkExtensionProperties *list, uint32_t n, uint32_t *pCount, VkExtensionProperties *out)
{
    if (!out) {
        *pCount = n;
        return VK_SUCCESS;
    }
    uint32_t c = *pCount < n ? *pCount : n;
    memcpy(out, list, c * sizeof(*out));
    *pCount = c;
    return c < n ? VK_INCOMPLETE : VK_SUCCESS;
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkEnumerateInstanceExtensionProperties(const char *pLayerName, uint32_t *pPropertyCount,
                                                                              VkExtensionProperties *pProperties)
{
    if (pLayerName) return VK_ERROR_LAYER_NOT_PRESENT;
    static VkExtensionProperties *list;
    static uint32_t count;
    static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
    pthread_mutex_lock(&lock);
    if (!list) {
        if (!vkb_connected()) {
            /* No server: offer nothing, and vkCreateInstance will say the driver is incompatible. */
            pthread_mutex_unlock(&lock);
            *pPropertyCount = 0;
            return VK_SUCCESS;
        }
        uint32_t n = 0;
        vkb_wire_vkEnumerateInstanceExtensionProperties(NULL, &n, NULL);
        VkExtensionProperties *srv = calloc(n + 1, sizeof(*srv));
        vkb_wire_vkEnumerateInstanceExtensionProperties(NULL, &n, srv);
        size_t nc = sizeof(client_instance_exts) / sizeof(client_instance_exts[0]);
        list = calloc(n + nc, sizeof(*list));
        for (uint32_t i = 0; i < n; i++)
            if (bridged_ext(srv[i].extensionName, 0)) list[count++] = srv[i];
        for (size_t i = 0; i < nc; i++) {
            snprintf(list[count].extensionName, sizeof(list[count].extensionName), "%s", client_instance_exts[i]);
            list[count].specVersion = 1;
            if (!strcmp(client_instance_exts[i], "VK_KHR_surface")) list[count].specVersion = 25;
            if (!strcmp(client_instance_exts[i], "VK_KHR_win32_surface")) list[count].specVersion = 6;
            if (!strcmp(client_instance_exts[i], "VK_KHR_wayland_surface")) list[count].specVersion = 6;
            if (!strcmp(client_instance_exts[i], "VK_KHR_xcb_surface")) list[count].specVersion = 6;
            if (!strcmp(client_instance_exts[i], "VK_KHR_xlib_surface")) list[count].specVersion = 6;
            if (!strcmp(client_instance_exts[i], "VK_EXT_swapchain_colorspace")) list[count].specVersion = 4;
            if (!strcmp(client_instance_exts[i], "VK_EXT_debug_utils")) list[count].specVersion = 2;
            count++;
        }
        free(srv);
    }
    pthread_mutex_unlock(&lock);
    return fill_props(list, count, pPropertyCount, pProperties);
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkEnumerateInstanceLayerProperties(uint32_t *pPropertyCount, VkLayerProperties *pProperties)
{
    (void)pProperties;
    *pPropertyCount = 0;
    return VK_SUCCESS;
}

static int is_client_instance_ext(const char *n)
{
    for (size_t i = 0; i < sizeof(client_instance_exts) / sizeof(client_instance_exts[0]); i++)
        if (!strcmp(client_instance_exts[i], n)) return 1;
    return 0;
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkCreateInstance(const VkInstanceCreateInfo *pCreateInfo, const VkAllocationCallbacks *pAllocator,
                                                       VkInstance *pInstance)
{
    (void)pAllocator;
    if (!vkb_connected()) return VK_ERROR_INCOMPATIBLE_DRIVER;
    vkb_instance *inst = calloc(1, sizeof(*inst));
    if (!inst) return VK_ERROR_OUT_OF_HOST_MEMORY;
    inst->obj.loader.loaderMagic = ICD_LOADER_MAGIC;
    inst->obj.type = VK_OBJECT_TYPE_INSTANCE;
    pthread_mutex_init(&inst->lock, NULL);

    VkInstanceCreateInfo ci = *pCreateInfo;
    const char **exts = calloc(ci.enabledExtensionCount + 1, sizeof(char *));
    uint32_t n = 0;
    for (uint32_t i = 0; i < ci.enabledExtensionCount; i++) {
        const char *e = ci.ppEnabledExtensionNames[i];
        VKB_DBG("instance extension requested: %s", e);
        if (is_client_instance_ext(e)) {
            if (!strcmp(e, "VK_KHR_surface")) inst->ext_surface = 1;
            else if (!strcmp(e, "VK_KHR_win32_surface")) inst->ext_win32 = 1;
            else if (!strcmp(e, "VK_KHR_wayland_surface")) inst->ext_wayland = 1;
            else if (!strcmp(e, "VK_KHR_xcb_surface")) inst->ext_xcb = 1;
            else if (!strcmp(e, "VK_KHR_xlib_surface")) inst->ext_xlib = 1;
            else if (!strcmp(e, "VK_EXT_headless_surface")) inst->ext_headless = 1;
            else if (!strcmp(e, "VK_KHR_get_surface_capabilities2")) inst->ext_surface_caps2 = 1;
            else if (!strcmp(e, "VK_EXT_debug_utils")) inst->ext_debug_utils = 1;
            continue;
        }
        exts[n++] = e;
    }
    ci.enabledExtensionCount = n;
    ci.ppEnabledExtensionNames = exts;
    ci.enabledLayerCount = 0;
    ci.ppEnabledLayerNames = NULL;
    /* The app's version goes through as asked: the device's effective version is the lower of it
     * and the GPU's, which is what a driver does (and what apps compute for themselves). */
    vkb_dxvkcfg_engine(ci.pApplicationInfo); /* DXVK or not, for the config check (dxvkcfg.c) */
    inst->dxvk = ci.pApplicationInfo && ci.pApplicationInfo->pEngineName && !strncasecmp(ci.pApplicationInfo->pEngineName, "DXVK", 4);
    if (ci.pApplicationInfo) {
        inst->api_version = ci.pApplicationInfo->apiVersion ? ci.pApplicationInfo->apiVersion : VK_API_VERSION_1_0;
    } else {
        inst->api_version = VK_API_VERSION_1_0;
    }

    vkb_call c;
    vkb_call_begin(&c, VKB_CMD_vkCreateInstance, 0);
    vkb_enc_u8(&c.e, 1);
    vkb_enc_VkInstanceCreateInfo(&c.e, &ci);
    vkb_enc_u8(&c.e, 1);
    free(exts);
    if (!vkb_call_exec(&c)) {
        free(inst);
        return VK_ERROR_INITIALIZATION_FAILED;
    }
    VkResult r = (VkResult)vkb_dec_u32(&c.d);
    inst->obj.remote = vkb_dec_u64(&c.d);
    inst->obj.table = vkb_dec_u32(&c.d);
    vkb_call_end(&c);
    if (r != VK_SUCCESS) {
        free(inst);
        return r;
    }
    VKB_INFO("instance created (Vulkan %u.%u)", VK_API_VERSION_MAJOR(inst->api_version), VK_API_VERSION_MINOR(inst->api_version));
    *pInstance = (VkInstance)inst;
    return VK_SUCCESS;
}

VKAPI_ATTR void VKAPI_CALL vkb_ep_vkDestroyInstance(VkInstance instance, const VkAllocationCallbacks *pAllocator)
{
    (void)pAllocator;
    if (!instance) return;
    vkb_instance *inst = vkb_inst(instance);
    vkb_call c;
    vkb_call_begin(&c, VKB_CMD_vkDestroyInstance, inst->obj.table);
    vkb_enc_u64(&c.e, inst->obj.remote);
    if (vkb_call_exec(&c)) vkb_call_end(&c);
    vkb_physdev *pd = inst->pds;
    while (pd) {
        vkb_physdev *n = pd->list_next;
        free(pd->exts);
        pthread_mutex_destroy(&pd->lock);
        free(pd);
        pd = n;
    }
    pthread_mutex_destroy(&inst->lock);
    free(inst);
}

/* ------------------------------------------------------------------ physical devices */

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkEnumeratePhysicalDevices(VkInstance instance, uint32_t *pCount, VkPhysicalDevice *pDevices)
{
    VkResult r = vkb_wire_vkEnumeratePhysicalDevices(instance, pCount, pDevices);
    if (pDevices && (r == VK_SUCCESS || r == VK_INCOMPLETE)) {
        for (uint32_t i = 0; i < *pCount; i++) vkb_physdev_ready(vkb_pd(pDevices[i]));
    }
    return r;
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkEnumeratePhysicalDeviceGroups(VkInstance instance, uint32_t *pCount,
                                                                       VkPhysicalDeviceGroupProperties *pGroups)
{
    /* One group per device: what a single-GPU driver reports. */
    uint32_t n = 0;
    VkResult r = vkb_ep_vkEnumeratePhysicalDevices(instance, &n, NULL);
    if (r != VK_SUCCESS) return r;
    if (!pGroups) {
        *pCount = n;
        return VK_SUCCESS;
    }
    VkPhysicalDevice *pds = calloc(n ? n : 1, sizeof(*pds));
    r = vkb_ep_vkEnumeratePhysicalDevices(instance, &n, pds);
    uint32_t c = *pCount < n ? *pCount : n;
    for (uint32_t i = 0; i < c; i++) {
        pGroups[i].physicalDeviceCount = 1;
        memset(pGroups[i].physicalDevices, 0, sizeof(pGroups[i].physicalDevices));
        pGroups[i].physicalDevices[0] = pds[i];
        pGroups[i].subsetAllocation = VK_FALSE;
    }
    free(pds);
    *pCount = c;
    return c < n ? VK_INCOMPLETE : r;
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkEnumerateDeviceExtensionProperties(VkPhysicalDevice physicalDevice, const char *pLayerName,
                                                                            uint32_t *pPropertyCount, VkExtensionProperties *pProperties)
{
    if (pLayerName) return VK_ERROR_LAYER_NOT_PRESENT;
    vkb_physdev *pd = vkb_pd(physicalDevice);
    if (!vkb_physdev_ready(pd)) {
        *pPropertyCount = 0;
        return VK_SUCCESS;
    }
    return fill_props(pd->exts, pd->next, pPropertyCount, pProperties);
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkEnumerateDeviceLayerProperties(VkPhysicalDevice physicalDevice, uint32_t *pPropertyCount,
                                                                        VkLayerProperties *pProperties)
{
    (void)physicalDevice;
    (void)pProperties;
    *pPropertyCount = 0;
    return VK_SUCCESS;
}

/* ------------------------------------------------------------------ device */

static const char *const client_device_exts[] = {
    "VK_KHR_swapchain", "VK_KHR_incremental_present", "VK_KHR_swapchain_mutable_format",
    /* Mapping is the client's own (memory.c); offered only with shared memory (physdev.c). */
    "VK_KHR_map_memory2", "VK_EXT_map_memory_placed",
    /* Present ids and their waits are the swapchain's (wsi.c); offered unless VKBRIDGE_PRESENT_WAIT=0 (physdev.c). */
    "VK_KHR_present_id", "VK_KHR_present_wait", "VK_KHR_present_id2", "VK_KHR_present_wait2",
};

int vkb_is_client_device_ext(const char *n)
{
    for (size_t i = 0; i < sizeof(client_device_exts) / sizeof(client_device_exts[0]); i++)
        if (!strcmp(client_device_exts[i], n)) return 1;
    return 0;
}

const char *const *vkb_client_device_exts(uint32_t *n)
{
    *n = sizeof(client_device_exts) / sizeof(client_device_exts[0]);
    return client_device_exts;
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkCreateDevice(VkPhysicalDevice physicalDevice, const VkDeviceCreateInfo *pCreateInfo,
                                                     const VkAllocationCallbacks *pAllocator, VkDevice *pDevice)
{
    (void)pAllocator;
    vkb_physdev *pd = vkb_pd(physicalDevice);
    if (!vkb_physdev_ready(pd)) return VK_ERROR_INITIALIZATION_FAILED;
    vkb_device *dev = calloc(1, sizeof(*dev));
    if (!dev) return VK_ERROR_OUT_OF_HOST_MEMORY;
    dev->obj.loader.loaderMagic = ICD_LOADER_MAGIC;
    dev->obj.type = VK_OBJECT_TYPE_DEVICE;
    dev->pd = pd;
    dev->instance = pd->instance;
    pthread_mutex_init(&dev->lock, NULL);

    VkDeviceCreateInfo ci = *pCreateInfo;
    const char **server_exts = calloc(ci.enabledExtensionCount + 1, sizeof(char *));
    dev->enabled_exts = calloc(ci.enabledExtensionCount + 1, sizeof(char *));
    uint32_t n = 0;
    for (uint32_t i = 0; i < ci.enabledExtensionCount; i++) {
        const char *e = ci.ppEnabledExtensionNames[i];
        VKB_DBG("device extension requested: %s", e);
        dev->enabled_exts[dev->enabled_ext_count++] = strdup(e);
        if (!strcmp(e, "VK_KHR_swapchain")) dev->ext_swapchain = 1;
        if (!strcmp(e, "VK_KHR_present_id") || !strcmp(e, "VK_KHR_present_id2")) dev->present_ids = 1;
#ifdef _WIN32
        if (!strcmp(e, "VK_KHR_external_memory_win32") || !strcmp(e, "VK_KHR_external_semaphore_win32") || !strcmp(e, "VK_KHR_external_fence_win32")) continue;
#endif
        if (vkb_is_client_device_ext(e)) continue;
        server_exts[n++] = e;
    }
    ci.enabledExtensionCount = n;
    ci.ppEnabledExtensionNames = server_exts;
    ci.enabledLayerCount = 0;
    ci.ppEnabledLayerNames = NULL;

    vkb_call c;
    vkb_call_begin(&c, VKB_CMD_vkCreateDevice, pd->obj.table);
    vkb_enc_u64(&c.e, pd->obj.remote);
    vkb_enc_u8(&c.e, 1);
    vkb_enc_VkDeviceCreateInfo(&c.e, &ci);
    vkb_enc_u8(&c.e, 1);
    free(server_exts);
    VkResult r;
    if (!vkb_call_exec(&c)) {
        r = VK_ERROR_INITIALIZATION_FAILED;
    } else {
        r = (VkResult)vkb_dec_u32(&c.d);
        dev->obj.remote = vkb_dec_u64(&c.d);
        dev->obj.table = vkb_dec_u32(&c.d);
        vkb_call_end(&c);
    }
    if (r != VK_SUCCESS) {
        for (uint32_t i = 0; i < dev->enabled_ext_count; i++) free((void *)dev->enabled_exts[i]);
        free(dev->enabled_exts);
        free(dev);
        return r;
    }
    {
        extern uint32_t vkb_max_api(void);
        uint32_t v = pd->props.apiVersion < vkb_max_api() ? pd->props.apiVersion : vkb_max_api();
        dev->api_version = v < pd->instance->api_version ? v : pd->instance->api_version;
    }
    vkb_map_init(&dev->memories);
    vkb_map_init(&dev->templates);
    vkb_map_init(&dev->pools);
    vkb_map_init(&dev->unshared);
    vkb_map_init(&dev->shared_images);
    vkb_memory_init_device(dev);
    vkb_bufview_init_device(dev);
    vkb_query_init_device(dev);
    vkb_sm_init_device(dev);
#ifdef _WIN32
    q1390_device_birth(dev);
#endif
    VKB_INFO("device created on %s", pd->props.deviceName);
    *pDevice = (VkDevice)dev;
    return VK_SUCCESS;
}

VKAPI_ATTR void VKAPI_CALL vkb_ep_vkDestroyDevice(VkDevice device, const VkAllocationCallbacks *pAllocator)
{
    (void)pAllocator;
    if (!device) return;
    vkb_device *dev = vkb_dev(device);
    vkb_bufview_destroy_device(dev);
    vkb_query_destroy_device(dev);
#ifdef _WIN32
    q1390_device_death(dev);
#endif
    vkb_sm_destroy_device(dev);
#ifdef _WIN32
    vkb_avf_coherent_forget_device(dev);
#endif
    vkb_call c;
    vkb_call_begin(&c, VKB_CMD_vkDestroyDevice, dev->obj.table);
    vkb_enc_u64(&c.e, dev->obj.remote);
    if (vkb_call_exec(&c)) vkb_call_end(&c);
    vkb_queue *q = dev->queues;
    while (q) {
        vkb_queue *n = q->next;
        free(q);
        q = n;
    }
    /* Mapped memory the app never freed. */
    for (uint32_t i = 0; i < dev->memories.cap; i++) {
        if (dev->memories.keys[i] && dev->memories.keys[i] != ~(uint64_t)0) {
            vkb_memory *m = dev->memories.vals[i];
            extern void vkb_memory_unmap_free(vkb_memory * m);
            vkb_memory_unmap_free(m);
        }
    }
    for (uint32_t i = 0; i < dev->pools.cap; i++) {
        if (dev->pools.keys[i] && dev->pools.keys[i] != ~(uint64_t)0) {
            extern void vkb_cmdpool_free(vkb_cmdpool * p);
            vkb_cmdpool_free(dev->pools.vals[i]);
        }
    }
    for (uint32_t i = 0; i < dev->templates.cap; i++)
        if (dev->templates.keys[i] && dev->templates.keys[i] != ~(uint64_t)0) free(dev->templates.vals[i]);
    vkb_memory_destroy_device(dev);
    vkb_map_destroy(&dev->memories);
    vkb_map_destroy(&dev->templates);
    vkb_map_destroy(&dev->pools);
    vkb_map_destroy(&dev->unshared);
    vkb_map_destroy(&dev->shared_images);
    for (uint32_t i = 0; i < dev->enabled_ext_count; i++) free((void *)dev->enabled_exts[i]);
    free(dev->enabled_exts);
    pthread_mutex_destroy(&dev->lock);
    free(dev);
}

static void queue_set_info(VkQueue q, uint32_t family, uint32_t index)
{
    if (!q) return;
    vkb_queue *vq = (vkb_queue *)q;
    vq->family = family;
    vq->index = index;
}

VKAPI_ATTR void VKAPI_CALL vkb_ep_vkGetDeviceQueue(VkDevice device, uint32_t queueFamilyIndex, uint32_t queueIndex, VkQueue *pQueue)
{
    vkb_wire_vkGetDeviceQueue(device, queueFamilyIndex, queueIndex, pQueue);
    queue_set_info(*pQueue, queueFamilyIndex, queueIndex);
}

VKAPI_ATTR void VKAPI_CALL vkb_ep_vkGetDeviceQueue2(VkDevice device, const VkDeviceQueueInfo2 *pQueueInfo, VkQueue *pQueue)
{
    vkb_wire_vkGetDeviceQueue2(device, pQueueInfo, pQueue);
    queue_set_info(*pQueue, pQueueInfo->queueFamilyIndex, pQueueInfo->queueIndex);
}

/* ------------------------------------------------------------------ queues and sync */
#ifdef UAVF_QA_SUBMIT_PHASES
#include "qa46_submit_phase.h"
#endif

/* An error from a submit or a wait is logged the first time (vkb_first_error): it is what a game
 * stops on, often with nothing else in either log. */

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkQueueSubmit(VkQueue queue, uint32_t submitCount, const VkSubmitInfo *pSubmits, VkFence fence)
{
 SP79(11,0);
    vkb_dmabuf_sync_submit(); /* a sync-file export before this is not a dma-buf handover (dmabuf_sync.c) */
    if (vkb_qvis_on())
        for (uint32_t i = 0; i < submitCount; i++)
            for (uint32_t k = 0; k < pSubmits[i].commandBufferCount; k++) vkb_qvis_submit(pSubmits[i].pCommandBuffers[k]);
#ifdef _WIN32
#ifdef UAVF_QA_SUBMIT_PHASES
    uint64_t qa_entry_ms=GetTickCount64(); uint64_t qa_a=qa46_stamp();
#endif
    VkResult upload = vkb_avf_coherent_flush_all(((vkb_queue *)queue)->device);
#ifdef UAVF_QA_SUBMIT_PHASES
    uint64_t qa_b=qa46_stamp();
    if(upload!=VK_SUCCESS) qa46_phase(0,((vkb_queue *)queue)->obj.table,qa_entry_ms,qa_a,qa_b,qa_b,upload,1);
#endif
    if(upload!=VK_SUCCESS){q29("pre-wire %s coherent flush VkResult=%d",__func__,upload);return upload;}
#endif
#if defined(_WIN32) && defined(UAVF_QA_SUBMIT_PHASES)
    struct q1390_tx *proof=q1390_submit1_begin((vkb_queue*)queue,submitCount,pSubmits);
    extern void q81_arm(struct q1390_tx*,vkb_queue*,uint32_t,const VkSubmitInfo*,VkFence);
    q81_arm(proof,(vkb_queue*)queue,submitCount,pSubmits,fence);
    VkResult qa_r=vkb_sm_queue_submit(queue, submitCount, pSubmits, fence);
    extern void vkb_qcache_on_submit(void);
    if (qa_r == VK_SUCCESS) { vkb_qcache_on_submit(); if (submitCount) uavf_tel_on_submit(); }
    q1390_submit_return(proof,qa_r);
    qa46_phase(0,((vkb_queue *)queue)->obj.table,qa_entry_ms,qa_a,qa_b,qa46_stamp(),qa_r,0);
    return vkb_note_fail("vkQueueSubmit",qa_r);
#else
#ifdef _WIN32
    struct q1390_tx *proof=q1390_submit1_begin((vkb_queue*)queue,submitCount,pSubmits);
    VkResult native_r=vkb_sm_queue_submit(queue, submitCount, pSubmits, fence);
    q1390_submit_return(proof,native_r);
    return vkb_note_fail("vkQueueSubmit",native_r);
#else
    return vkb_note_fail("vkQueueSubmit", vkb_sm_queue_submit(queue, submitCount, pSubmits, fence));
#endif
#endif
}

static VkResult q1545submitBody(VkQueue queue,uint32_t submitCount,const VkSubmitInfo2*pSubmits,VkFence fence,q1545job*front,VkCommandBuffer first,VkCommandBuffer second)
{
 SP79(12,0);
    vkb_dmabuf_sync_submit(); /* a sync-file export before this is not a dma-buf handover (dmabuf_sync.c) */
    if (vkb_qvis_on())
        for (uint32_t i = 0; i < submitCount; i++)
            for (uint32_t k = 0; k < pSubmits[i].commandBufferInfoCount; k++) vkb_qvis_submit(pSubmits[i].pCommandBufferInfos[k].commandBuffer);
#ifdef _WIN32
#ifdef UAVF_QA_SUBMIT_PHASES
    uint64_t qa_entry_ms=GetTickCount64(); uint64_t qa_a=qa46_stamp();
#endif
    extern VkResult q1478_submit2_flush(vkb_device*,uintptr_t);
    VkResult upload = front ? q1545_submit2_flush(((vkb_queue*)queue)->device,(uintptr_t)queue,front)
                            : q1478_submit2_flush(((vkb_queue*)queue)->device,(uintptr_t)queue);
    if(front){
        q1545publish(front,first,second);
        if(upload==VK_SUCCESS&&(!front->checked||front->done!=2))return VK_ERROR_INITIALIZATION_FAILED;
    }
#ifdef UAVF_QA_SUBMIT_PHASES
    uint64_t qa_b=qa46_stamp();
    if(upload!=VK_SUCCESS) qa46_phase(1,((vkb_queue *)queue)->obj.table,qa_entry_ms,qa_a,qa_b,qa_b,upload,1);
#endif
    if(upload!=VK_SUCCESS){q29("pre-wire %s coherent flush VkResult=%d",__func__,upload);return upload;}
#endif
#if defined(_WIN32) && defined(UAVF_QA_SUBMIT_PHASES)
    struct q1390_tx *proof=q1390_submit2_begin((vkb_queue*)queue,submitCount,pSubmits);
    VkResult qa_r=vkb_sm_queue_submit2(queue, submitCount, pSubmits, fence);
    extern void vkb_qcache_on_submit(void);
    if (qa_r == VK_SUCCESS) { vkb_qcache_on_submit(); if (submitCount) uavf_tel_on_submit(); }
    q1390_submit_return(proof,qa_r);
    qa46_phase(1,((vkb_queue *)queue)->obj.table,qa_entry_ms,qa_a,qa_b,qa46_stamp(),qa_r,0);
    return vkb_note_fail("vkQueueSubmit2",qa_r);
#else
#ifdef _WIN32
    struct q1390_tx *proof=q1390_submit2_begin((vkb_queue*)queue,submitCount,pSubmits);
    VkResult native_r=vkb_sm_queue_submit2(queue, submitCount, pSubmits, fence);
    q1390_submit_return(proof,native_r);
    return vkb_note_fail("vkQueueSubmit2",native_r);
#else
    return vkb_note_fail("vkQueueSubmit2", vkb_sm_queue_submit2(queue, submitCount, pSubmits, fence));
#endif
#endif
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkQueueSubmit2(VkQueue queue, uint32_t submitCount, const VkSubmitInfo2 *pSubmits, VkFence fence)
{
    return q1545submitBody(queue,submitCount,pSubmits,fence,NULL,VK_NULL_HANDLE,VK_NULL_HANDLE);
}
static VkResult VKAPI_CALL uavfVkOrderedSubmitPair1545(VkQueue queue,const VkSubmitInfo2*info,VkCommandBuffer first,VkCommandBuffer second)
{
    if(!queue||!info||info->sType!=VK_STRUCTURE_TYPE_SUBMIT_INFO_2||!first||!second||first==second||
       info->commandBufferInfoCount!=2||!info->pCommandBufferInfos||
       info->pCommandBufferInfos[0].commandBuffer!=second||info->pCommandBufferInfos[1].commandBuffer!=first)
        return VK_ERROR_INITIALIZATION_FAILED;
    vkb_queue*q=(vkb_queue*)queue;
    if(vkb_cb(first)->device!=q->device||vkb_cb(second)->device!=q->device||
       !vkb_cb(first)->recording||!vkb_cb(second)->recording)return VK_ERROR_INITIALIZATION_FAILED;
    q1545job job={0};
    if(!q1545prepare(q,first,second,&job)){
        /* No bytes emitted and no recording consumed on this fallback. */
        VkResult r=vkb_ep_vkEndCommandBuffer(first);
        if(r!=VK_SUCCESS)return r;
        r=vkb_ep_vkEndCommandBuffer(second);
        if(r!=VK_SUCCESS)return r;
        return vkb_ep_vkQueueSubmit2(queue,1,info,VK_NULL_HANDLE);
    }
    return q1545submitBody(queue,1,info,VK_NULL_HANDLE,&job,first,second);
}


/* A wait that saw GPU work done ends the poll quiet windows (below): the app may now rely on what
 * that work set. */
VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkQueueWaitIdle(VkQueue queue)
{
    VkResult r = vkb_wire_vkQueueWaitIdle(queue);
    if (r == VK_SUCCESS) {
        vkb_quiet_over();
#ifdef _WIN32
        r = vkb_avf_coherent_invalidate_all(((vkb_queue *)queue)->device, "QueueWaitIdle");
#endif
    }
    return vkb_note_fail("vkQueueWaitIdle", r);
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkDeviceWaitIdle(VkDevice device)
{
    VkResult r = vkb_wire_vkDeviceWaitIdle(device);
    if (r == VK_SUCCESS) {
        vkb_quiet_over();
#ifdef _WIN32
        r = q1390_idle_publish(vkb_dev(device));
#endif
    }
    return vkb_note_fail("vkDeviceWaitIdle", r);
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkWaitForFences(VkDevice device, uint32_t fenceCount, const VkFence *pFences, VkBool32 waitAll,
                                                      uint64_t timeout)
{
#ifdef _WIN32
    LARGE_INTEGER tel_t0; QueryPerformanceCounter(&tel_t0);
#endif
    VkResult r = vkb_sm_wait_fences(vkb_dev(device), fenceCount, pFences, waitAll, timeout);
#ifdef _WIN32
    if (r == VK_SUCCESS && timeout > 0) uavf_tel_on_complete(tel_t0.QuadPart);
#endif
    if (r == VK_SUCCESS) {
        vkb_quiet_over();
#ifdef _WIN32
        r = vkb_avf_coherent_invalidate_all(vkb_dev(device), "WaitForFences");
#endif
    }
    return vkb_note_wait("vkWaitForFences", "vkWaitForFences (no timeout)", r, timeout);
}

/* Status polls without the barrier (VKBRIDGE_POLL_NOBARRIER=0 turns it off): every synchronous call
 * waits in the server until all the process's queued async work has run, ~1-2 ms a poll on the
 * G720 under Dark Souls III (its render thread's vkGetEventStatus and DXVK's
 * vkGetSemaphoreCounterValue, once a frame each). A poll needs none of it: an older answer is one
 * a slower GPU would give. Except right after the host itself reset a fence or set or reset an
 * event, which goes out without waiting: until that request has run, polls of that object keep the
 * barrier. Per object the seq of the last such request; one pushed out of its slot while still
 * pending holds back every poll until it has run (hostop_spilled). */
#define HOSTOP_SLOTS 4096
typedef struct hostop_slot {
    uint64_t key, seq;
} hostop_slot;
static hostop_slot hostop[HOSTOP_SLOTS];
static uint64_t hostop_spilled;
static pthread_mutex_t hostop_lock = PTHREAD_MUTEX_INITIALIZER;

static int poll_nobarrier(void)
{
    static int v = -1;
    if (v < 0) {
        const char *e = getenv("VKBRIDGE_POLL_NOBARRIER");
        v = !e || strcmp(e, "0");
    }
    return v;
}

int vkb_poll_nobarrier(void) { return poll_nobarrier(); }

static hostop_slot *hostop_find(uint64_t key)
{
    uint64_t k = key * 0x9e3779b97f4a7c15ull;
    return &hostop[(k ^ (k >> 31)) & (HOSTOP_SLOTS - 1)];
}

/* After a host-side reset or set of the object (key: handle * 2 + 1 for events; syncmirror.c's
 * vkResetFences / vkSetEvent / vkResetEvent). */
void vkb_hostop_note(uint64_t key)
{
    uint64_t seq = vkb_async_seq_last();
    if (!seq || !poll_nobarrier()) return;
    pthread_mutex_lock(&hostop_lock);
    hostop_slot *h = hostop_find(key);
    if (h->key != key && h->seq > hostop_spilled && !vkb_async_ran(h->seq)) hostop_spilled = h->seq;
    h->key = key;
    h->seq = seq;
    pthread_mutex_unlock(&hostop_lock);
}

/* 1: the poll may go without the barrier (marks this thread's next call). */
static int poll_free(uint64_t key)
{
    if (!poll_nobarrier()) return 0;
    pthread_mutex_lock(&hostop_lock);
    hostop_slot *h = hostop_find(key);
    uint64_t seq = h->key == key ? h->seq : 0;
    if (hostop_spilled > seq) seq = hostop_spilled;
    pthread_mutex_unlock(&hostop_lock);
    if (seq && !vkb_async_ran(seq)) return 0;
    vkb_call_poll_next();
    return 1;
}

#ifdef _WIN32
/* Nonblocking queue probe. Unlike the public synchronization entry it
 * does not invalidate every coherent mapping in the process. */
VKB_EXPORT VkResult VKAPI_CALL uavf_qa35_probe_fence_status(VkDevice device, VkFence fence)
{
    VkResult result;
    if (vkb_sm_fence_status(vkb_dev(device), fence, &result)) return result;
    poll_free((uint64_t)(uintptr_t)fence * 2);
    result = vkb_wire_vkGetFenceStatus(device, fence);
    if (result == VK_SUCCESS) uavf_tel_on_complete(0);
    return result;
}
#endif

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkGetFenceStatus(VkDevice device, VkFence fence)
{
    VkResult r;
    if (!vkb_sm_fence_status(vkb_dev(device), fence, &r)) { /* syncmirror.c */
        poll_free((uint64_t)(uintptr_t)fence * 2);
        r = vkb_wire_vkGetFenceStatus(device, fence);
    }
    if (r == VK_SUCCESS) {
        vkb_quiet_over();
#ifdef _WIN32
        r = vkb_avf_coherent_invalidate_all(vkb_dev(device), "GetFenceStatus");
#endif
    }
    return vkb_note_error("vkGetFenceStatus", r);
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkWaitSemaphores(VkDevice device, const VkSemaphoreWaitInfo *pWaitInfo, uint64_t timeout)
{
 SP79(13,0);
#ifdef _WIN32
    {
        extern int q1390_sem_already_published(vkb_device *, const VkSemaphoreWaitInfo *);
        extern int q1390_sem_signal_submitted(vkb_device *, const VkSemaphoreWaitInfo *);
        if (!getenv("VKBRIDGE_SYNC")) {
            if (q1390_sem_already_published(vkb_dev(device), pWaitInfo))
                return VK_SUCCESS;
            /* Signal already acknowledged on the server: bypass cross-thread async barrier
             * so dxvk-queue is not stalled behind dxvk-cs command recording of the next frame.
             * On Windows AVF (copy-memory), syncmirror is disabled so vkb_sm_wait_sems calls
             * vkb_wire_vkWaitSemaphores directly. */
            if (poll_nobarrier() && q1390_sem_signal_submitted(vkb_dev(device), pWaitInfo))
                vkb_call_poll_next();
        }
    }
#endif
#ifdef _WIN32
    LARGE_INTEGER tel_t0; QueryPerformanceCounter(&tel_t0);
#endif
    VkResult r = vkb_sm_wait_sems(vkb_dev(device), pWaitInfo, timeout);
#ifdef _WIN32
    if (r == VK_SUCCESS && timeout > 0) uavf_tel_on_complete(tel_t0.QuadPart);
#endif
    if (r == VK_SUCCESS) {
        vkb_quiet_over();
#ifdef _WIN32
        r = q1390_wait_publish(vkb_dev(device), pWaitInfo);
#endif
    }
#ifdef _WIN32
    else q1391_note_wait_outside_publish(vkb_dev(device));
#endif
    return vkb_note_wait("vkWaitSemaphores", "vkWaitSemaphores (no timeout)", r, timeout);
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkGetSemaphoreCounterValue(VkDevice device, VkSemaphore semaphore, uint64_t *pValue)
{
    VkResult r;
    if (vkb_sm_sem_value(vkb_dev(device), semaphore, pValue, &r)) return vkb_note_error("vkGetSemaphoreCounterValue", r);
#ifdef _WIN32
    {
        extern int q1390_sem_known_counter(vkb_device *, VkSemaphore, uint64_t *);
        if (!getenv("VKBRIDGE_SYNC") && q1390_sem_known_counter(vkb_dev(device), semaphore, pValue))
            return VK_SUCCESS;
    }
#endif
    /* vkSignalSemaphore waits for its reply: nothing of the host's can be pending */
    if (poll_nobarrier()) vkb_call_poll_next();
    return vkb_note_error("vkGetSemaphoreCounterValue", vkb_wire_vkGetSemaphoreCounterValue(device, semaphore, pValue));
}

/* DXVK polls each pending query until the GPU is done with it: ~15,000 round trips a second in
 * Deep Rock Galactic, most answered "not ready". After a not-ready answer, plain polls of the same
 * queries (no wait, no availability or partial values, which must be written) are answered here
 * for a millisecond; a result then arrives at most that much later. Per query range, per event:
 * one quiet window for all starved the ready ones while DXVK kept polling unsubmitted queries.
 * Occlusion and timestamp queries are answered from query.c's mirror first; this is the fallback.
 * A window may only make an answer late, never wrong: it ends at anything after which the app may
 * rely on the new state (a host vkSetEvent, a wait that saw GPU work done). Before,
 * an event polled reset was still answered reset for 1 ms after the app set it, or after it waited
 * for the work that set it. */
#define QUIET_SLOTS 4096
typedef struct quiet_slot {
    uint64_t key, until, gen;
} quiet_slot;
static quiet_slot query_quiet[QUIET_SLOTS], event_quiet[QUIET_SLOTS];
static pthread_mutex_t quiet_lock = PTHREAD_MUTEX_INITIALIZER;
/* Bumped by everything after which a stale "not ready" would be wrong rather than late: a host
 * vkSetEvent or vkSignalSemaphore, and a wait that saw the GPU's work done (the app may then rely
 * on what that work set). Windows started before it are over. A host vkResetEvent does not: a
 * reset cannot make a "reset" answer wrong. */
static uint64_t quiet_gen;

void vkb_quiet_over(void)
{
    __atomic_add_fetch(&quiet_gen, 1, __ATOMIC_ACQ_REL);
}

/* Taken before the server is asked: a set or a wait that ends between the question and the
 * answer also ends the window that answer starts. */
static uint64_t quiet_gen_now(void)
{
    return __atomic_load_n(&quiet_gen, __ATOMIC_ACQUIRE);
}

static uint64_t mono_ns(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ull + (uint64_t)ts.tv_nsec;
}

static quiet_slot *quiet_find(quiet_slot *tab, uint64_t key)
{
    uint64_t k = key * 0x9e3779b97f4a7c15ull;
    return &tab[(k ^ (k >> 31)) & (QUIET_SLOTS - 1)];
}

/* 1 when key is inside its quiet window. */
static int quiet_now(quiet_slot *tab, uint64_t key)
{
    pthread_mutex_lock(&quiet_lock);
    quiet_slot *q = quiet_find(tab, key);
    int quiet = q->key == key && q->gen == quiet_gen_now() && mono_ns() < q->until;
    pthread_mutex_unlock(&quiet_lock);
    return quiet;
}

static void quiet_start(quiet_slot *tab, uint64_t key, uint64_t gen)
{
    pthread_mutex_lock(&quiet_lock);
    quiet_slot *q = quiet_find(tab, key);
    q->key = key;
    q->until = mono_ns() + 1000000ull;
    q->gen = gen;
    pthread_mutex_unlock(&quiet_lock);
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkGetQueryPoolResults(VkDevice device, VkQueryPool queryPool, uint32_t firstQuery, uint32_t queryCount,
                                                         size_t dataSize, void *pData, VkDeviceSize stride, VkQueryResultFlags flags)
{
    const VkQueryResultFlags writes = VK_QUERY_RESULT_WAIT_BIT | VK_QUERY_RESULT_WITH_AVAILABILITY_BIT | VK_QUERY_RESULT_PARTIAL_BIT |
                                      VK_QUERY_RESULT_WITH_STATUS_BIT_KHR;
    VkResult mr;
    extern int vkb_qcache_get(VkDevice, VkQueryPool, uint32_t, uint32_t, size_t, void *, VkDeviceSize, VkQueryResultFlags, uint64_t, VkResult *);
    if (vkb_query_results(vkb_dev(device), queryPool, firstQuery, queryCount, dataSize, pData, stride, flags, &mr)) {
        vkb_qvis_after(vkb_dev(device), queryPool, firstQuery, queryCount, dataSize, pData, stride, flags, &mr); /* qvisible.c */
        return mr;
    }
    if (vkb_qcache_get(device, queryPool, firstQuery, queryCount, dataSize, pData, stride, flags, quiet_gen_now(), &mr)) {
        vkb_qvis_after(vkb_dev(device), queryPool, firstQuery, queryCount, dataSize, pData, stride, flags, &mr);
        return mr;
    }
    static int told;
    if (__atomic_fetch_add(&told, 1, __ATOMIC_RELAXED) < 20)
        VKB_WARN("query results from the server: %s (pool %llx, %u+%u, flags 0x%x)", vkb_query_why_wire(),
                 (unsigned long long)(uintptr_t)queryPool, firstQuery, queryCount, flags);
    int poll = !(flags & writes);
    uint64_t key = (uint64_t)queryPool ^ ((uint64_t)firstQuery << 40) ^ ((uint64_t)queryCount << 20);
    if (poll && quiet_now(query_quiet, key)) {
        VkResult qr = VK_NOT_READY;
        vkb_qvis_after(vkb_dev(device), queryPool, firstQuery, queryCount, dataSize, pData, stride, flags, &qr);
        return qr;
    }
    uint64_t gen = quiet_gen_now();
    extern int vkb_qcache_is_submitted(VkQueryPool, uint32_t, uint32_t);
    if (poll_nobarrier() && (!(flags & VK_QUERY_RESULT_WAIT_BIT) || vkb_qcache_is_submitted(queryPool, firstQuery, queryCount)))
        vkb_call_poll_next();
    VkResult r = vkb_wire_vkGetQueryPoolResults(device, queryPool, firstQuery, queryCount, dataSize, pData, stride, flags);
    r = vkb_qvis_imitate(queryPool, firstQuery, queryCount, r); /* host tests only */
    vkb_query_wire_answer(vkb_dev(device), queryPool, firstQuery, queryCount, r); /* a query stuck in the mirror (query.c) */
    if (poll && r == VK_NOT_READY) quiet_start(query_quiet, key, gen);
    vkb_qvis_after(vkb_dev(device), queryPool, firstQuery, queryCount, dataSize, pData, stride, flags, &r);
    return r;
}

/* The same for events: DXVK polled vkGetEventStatus ~1,200 times a second in Deep Rock Galactic. */
VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkGetEventStatus(VkDevice device, VkEvent event)
{
    VkResult r;
    if (vkb_sm_event_status(vkb_dev(device), event, &r)) return r; /* syncmirror.c */
    uint64_t key = (uint64_t)(uintptr_t)event;
    if (quiet_now(event_quiet, key)) return VK_EVENT_RESET;
    uint64_t gen = quiet_gen_now();
    poll_free(key * 2 + 1);
    r = vkb_wire_vkGetEventStatus(device, event);
    if (r == VK_EVENT_RESET) quiet_start(event_quiet, key, gen);
    return r;
}

/* The host's own set or reset ends the event's quiet window (a set seen at once) and keeps the
 * barrier on its polls until that request has run (syncmirror.c's vkSetEvent / vkResetEvent). */
void vkb_event_hostop(VkEvent event)
{
    uint64_t key = (uint64_t)(uintptr_t)event;
    pthread_mutex_lock(&quiet_lock);
    quiet_slot *q = quiet_find(event_quiet, key);
    if (q->key == key) q->until = 0;
    pthread_mutex_unlock(&quiet_lock);
    vkb_hostop_note(key * 2 + 1);
}

/* A successful import hands the fd to the implementation, which closes it. The server holds its
 * own copy, so the app's is closed here; without that, Xwayland (Zink importing a sync file every
 * frame) piled up 32k of them and froze the session at the fd limit (2026-10-11). */
VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkImportSemaphoreFdKHR(VkDevice device, const VkImportSemaphoreFdInfoKHR *pInfo)
{
#ifdef _WIN32
    if(pInfo)q1390_sem_external(vkb_dev(device),pInfo->semaphore);
#endif
    VkResult r = vkb_wire_vkImportSemaphoreFdKHR(device, pInfo);
    if (r == VK_SUCCESS) vkb_sm_sem_unknown(vkb_dev(device), pInfo->semaphore);
    if (r == VK_SUCCESS && pInfo->fd >= 0) close(pInfo->fd);
    return r;
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkImportFenceFdKHR(VkDevice device, const VkImportFenceFdInfoKHR *pInfo)
{
    VkResult r = vkb_wire_vkImportFenceFdKHR(device, pInfo);
    if (r == VK_SUCCESS) vkb_sm_fence_unknown(vkb_dev(device), pInfo->fence);
    if (r == VK_SUCCESS && pInfo->fd >= 0) close(pInfo->fd);
    return r;
}
