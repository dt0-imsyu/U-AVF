// SPDX-License-Identifier: GPL-3.0-or-later
// Android presentation targets for the isolated AVF hardware probe.
#include "vkb_server.h"
#include "uavf_wsi_wire.h"
#include <stdlib.h>

/* ------------------------------------------------------------------ client-named async resource handles */
#define UAVF_RES_BUCKETS 8192

typedef struct uavf_res_ent {
    uint64_t id;
    uint64_t real_h;
    struct uavf_res_ent *next;
} uavf_res_ent;

typedef struct uavf_resmap {
    pthread_mutex_t lock;
    uavf_res_ent *buckets[UAVF_RES_BUCKETS];
} uavf_resmap;

static int uavf_res_global_named;

static unsigned uavf_res_bucket(uint64_t id)
{
    id *= 0x9e3779b97f4a7c15ULL;
    return (unsigned)(id >> 51) & (UAVF_RES_BUCKETS - 1);
}

static uavf_resmap *uavf_res_ensure(vkb_srv_table *t)
{
    if (!t) return NULL;
    uavf_resmap *m = __atomic_load_n(&t->uavf_resmap, __ATOMIC_ACQUIRE);
    if (m) return m;
    uavf_resmap *fresh = calloc(1, sizeof(*fresh));
    if (!fresh) return NULL;
    pthread_mutex_init(&fresh->lock, NULL);
    uavf_resmap *expected = NULL;
    if (!__atomic_compare_exchange_n(&t->uavf_resmap, &expected, fresh, 0, __ATOMIC_RELEASE, __ATOMIC_ACQUIRE)) {
        pthread_mutex_destroy(&fresh->lock);
        free(fresh);
        return expected;
    }
    return fresh;
}

int uavf_res_any_named(void)
{
    return __atomic_load_n(&uavf_res_global_named, __ATOMIC_RELAXED) != 0;
}

void uavf_res_put(vkb_srv_table *t, uint64_t id, uint64_t real_h)
{
    if (!uavf_res_is_tagged(id)) return;
    if (!real_h) VKB_WARN("async resource create failed (cid=0x%llx)", (unsigned long long)id);
    uavf_resmap *m = uavf_res_ensure(t);
    if (!m) return;
    uavf_res_ent *e = malloc(sizeof(*e));
    if (!e) return;
    e->id = id;
    e->real_h = real_h;
    unsigned b = uavf_res_bucket(id);
    pthread_mutex_lock(&m->lock);
    e->next = m->buckets[b];
    m->buckets[b] = e;
    pthread_mutex_unlock(&m->lock);
    __atomic_store_n(&uavf_res_global_named, 1, __ATOMIC_RELAXED);
}

uint64_t uavf_res_lookup(uint64_t h)
{
    if (!uavf_res_is_tagged(h)) return h;
    vkb_srv_table *t = vkb_srv_current_table();
    uavf_resmap *m = t ? __atomic_load_n(&t->uavf_resmap, __ATOMIC_ACQUIRE) : NULL;
    if (!m) return 0;
    unsigned b = uavf_res_bucket(h);
    uint64_t real_h = 0;
    pthread_mutex_lock(&m->lock);
    for (uavf_res_ent *e = m->buckets[b]; e; e = e->next) {
        if (e->id == h) {
            real_h = e->real_h;
            break;
        }
    }
    pthread_mutex_unlock(&m->lock);
    return real_h;
}

uint64_t uavf_res_take(vkb_srv_table *t, uint64_t id)
{
    if (!uavf_res_is_tagged(id)) return id;
    uavf_resmap *m = t ? __atomic_load_n(&t->uavf_resmap, __ATOMIC_ACQUIRE) : NULL;
    if (!m) return 0;
    unsigned b = uavf_res_bucket(id);
    uint64_t real_h = 0;
    pthread_mutex_lock(&m->lock);
    for (uavf_res_ent **pp = &m->buckets[b]; *pp; pp = &(*pp)->next) {
        uavf_res_ent *e = *pp;
        if (e->id != id) continue;
        *pp = e->next;
        real_h = e->real_h;
        free(e);
        break;
    }
    pthread_mutex_unlock(&m->lock);
    return real_h;
}

void uavf_res_destroy_table(vkb_srv_table *t)
{
    if (!t) return;
    uavf_resmap *m = __atomic_exchange_n(&t->uavf_resmap, NULL, __ATOMIC_ACQ_REL);
    if (!m) return;
    for (unsigned b = 0; b < UAVF_RES_BUCKETS; ++b) {
        for (uavf_res_ent *e = m->buckets[b], *nx; e; e = nx) {
            nx = e->next;
            free(e);
        }
    }
    pthread_mutex_destroy(&m->lock);
    free(m);
}

#ifdef __ANDROID__
#include "ahb_image.h"
#include <android/hardware_buffer.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <android/surface_control.h>
#include <jni.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/sync_file.h>
#include <poll.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

JNIEXPORT jint JNICALL Java_com_droiddeck_launcher_gpu_VkBridgeNative_nativeStart(
        JNIEnv *env, jclass cls, jstring jsocket, jstring jlog, jstring jcache);
int vkb_srv_serve_fd(int s);

enum { TARGET_COUNT = UAVF_WSI_IMAGE_COUNT, MAX_SWAPCHAINS = 8 };
struct present_metric_item {
    uint64_t frame;
    uint64_t epoch;
    uint64_t extent;
    uint64_t submit_ns;
    int64_t latch;
    int fence_fd;
};
struct release_ticket {
    atomic_uint refs;
    atomic_int delivered;
    int fd, gpu_fd;
    uint64_t surface_generation;
    struct present_metric_item submitted;
};
static void release_ticket_drop(struct release_ticket *ticket);
struct target_slot {
    MavkAhbImage import;
    VkImage render;
    VkDeviceMemory render_memory;
    AHardwareBuffer *buffer;
    VkSemaphore ready;
    VkCommandBuffer acquire, release;
    struct release_ticket *ticket;
    int acquired;
    int initialized;
};
struct vkb_avf_target {
    MavkAhbImageApi api;
    uint32_t width, height;
    uint64_t surface_generation;
    uint64_t creation_order;
    int retired;
    struct vkb_avf_target *next;
    PFN_vkGetSemaphoreFdKHR semaphore_fd;
    VkCommandPool commands;
    VkQueue queue;
    struct target_slot slots[TARGET_COUNT];
};
typedef void (*set_buffer_with_release)(ASurfaceTransaction *, ASurfaceControl *, AHardwareBuffer *,
                                       int, void *, ASurfaceTransaction_OnBufferRelease);
typedef void (*set_frame_rate_fn)(ASurfaceTransaction *, ASurfaceControl *, float, int8_t);
static pthread_once_t release_once = PTHREAD_ONCE_INIT;
static set_buffer_with_release set_buffer;
static set_frame_rate_fn set_frame_rate;

static void find_release_api(void)
{
    set_buffer = (set_buffer_with_release)dlsym(RTLD_DEFAULT, "ASurfaceTransaction_setBufferWithRelease");
    set_frame_rate = (set_frame_rate_fn)dlsym(RTLD_DEFAULT, "ASurfaceTransaction_setFrameRate");
}

static pthread_mutex_t surface_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t target_lock = PTHREAD_MUTEX_INITIALIZER;
static struct {
    ANativeWindow *window;
    ASurfaceControl *layer;
    struct vkb_avf_target *last_queued;
    uint64_t generation, frame_id;
} surface;
static atomic_int surface_target_refresh_hz = 60;
static int max_in_flight_frames(void)
{
    static int cached = -1;
    if (cached < 0) {
        const char *env = getenv("UAVF_MAX_IN_FLIGHT");
        int v = env && env[0] ? atoi(env) : 1;
        if (v < 1) v = 1;
        if (v > TARGET_COUNT) v = TARGET_COUNT;
        cached = v;
    }
    return cached;
}
// Serialized by target_lock. Allocation alone never transfers the display.
static uint64_t creation_counter;

static atomic_uint_fast64_t metrics_presented_extent;
static atomic_int metrics_fps;
static pthread_mutex_t fps_lock = PTHREAD_MUTEX_INITIALIZER;
static atomic_uint_fast64_t metrics_epoch;
static uint64_t metrics_last_confirmed_frame;
enum { FPS_RING_SIZE = 16 };
static uint64_t fps_dt_ring[FPS_RING_SIZE];
static unsigned fps_dt_count;
static unsigned fps_dt_pos;
static uint64_t fps_last_frame_ns;

static pthread_mutex_t relay_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t relay_cond = PTHREAD_COND_INITIALIZER;
static char relay_socket_path[256];
static int relay_state;

static pthread_mutex_t release_lock = PTHREAD_MUTEX_INITIALIZER;
// Transaction completion controls the acquire window. Buffer release fences
// independently determine when it is safe to reuse the backing allocation.
static uint64_t transaction_generation;
static unsigned pending_transactions;
static pthread_cond_t release_cond;
static pthread_once_t release_cond_once = PTHREAD_ONCE_INIT;

static void init_release_cond(void)
{
    pthread_condattr_t attr;
    pthread_condattr_init(&attr);
    pthread_condattr_setclock(&attr, CLOCK_MONOTONIC);
    pthread_cond_init(&release_cond, &attr);
    pthread_condattr_destroy(&attr);
}

enum { METRICS_RING_CAP = 64 };
static pthread_mutex_t metrics_q_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t metrics_q_cond = PTHREAD_COND_INITIALIZER;
static struct present_metric_item metrics_ring[METRICS_RING_CAP];
static unsigned metrics_q_head, metrics_q_tail;
static pthread_once_t metrics_thread_once = PTHREAD_ONCE_INIT;

static void record_confirmed_present(const struct present_metric_item *item, uint64_t timestamp)
{
    pthread_mutex_lock(&fps_lock);
    if (item->epoch == atomic_load(&metrics_epoch) && item->frame > metrics_last_confirmed_frame) {
        metrics_last_confirmed_frame = item->frame;
        atomic_store(&metrics_presented_extent, item->extent);
        if (fps_last_frame_ns && timestamp > fps_last_frame_ns) {
            uint64_t dt = timestamp - fps_last_frame_ns;
            if (dt > 250000000ULL) {
                fps_dt_count = 0;
                fps_dt_pos = 0;
                atomic_store(&metrics_fps, 0);
            } else if (dt >= 2000000ULL) {
                fps_dt_ring[fps_dt_pos++ % FPS_RING_SIZE] = dt;
                if (fps_dt_count < FPS_RING_SIZE) fps_dt_count++;
                uint64_t sum = 0;
                for (unsigned i = 0; i < fps_dt_count; ++i) sum += fps_dt_ring[i];
                atomic_store(&metrics_fps, (int)((fps_dt_count * 1000000000ULL + sum / 2) / sum));
            }
        }
        if (timestamp > fps_last_frame_ns) fps_last_frame_ns = timestamp;
    }
    pthread_mutex_unlock(&fps_lock);
}

static void reset_present_metrics(void)
{
    pthread_mutex_lock(&fps_lock);
    atomic_fetch_add(&metrics_epoch, 1);
    atomic_store(&metrics_presented_extent, 0);
    atomic_store(&metrics_fps, 0);
    metrics_last_confirmed_frame = 0;
    fps_dt_count = 0;
    fps_dt_pos = 0;
    fps_last_frame_ns = 0;
    pthread_mutex_unlock(&fps_lock);
}

static void *present_metrics_worker(void *arg)
{
    (void)arg;
    for (;;) {
        pthread_mutex_lock(&metrics_q_lock);
        while (metrics_q_head == metrics_q_tail)
            pthread_cond_wait(&metrics_q_cond, &metrics_q_lock);
        struct present_metric_item item = metrics_ring[metrics_q_head % METRICS_RING_CAP];
        metrics_q_head++;
        pthread_mutex_unlock(&metrics_q_lock);

        int fd = item.fence_fd;
        struct pollfd present = {.fd = fd, .events = POLLIN};
        int signaled = fd >= 0 && poll(&present, 1, 1000) == 1 && (present.revents & POLLIN);
        uint64_t timestamp = 0;
        struct sync_file_info info = {0};
        struct sync_fence_info fences[16];
        if (signaled && !ioctl(fd, SYNC_IOC_FILE_INFO, &info) && info.status > 0 &&
            info.num_fences && info.num_fences <= 16) {
            info.sync_fence_info = (uintptr_t)fences;
            if (!ioctl(fd, SYNC_IOC_FILE_INFO, &info)) {
                for (unsigned i = 0; i < info.num_fences; ++i)
                    if (fences[i].status > 0 && fences[i].timestamp_ns > timestamp)
                        timestamp = fences[i].timestamp_ns;
            }
        }
        if (fd >= 0) close(fd);
        if (timestamp) record_confirmed_present(&item, timestamp);
        __android_log_print(ANDROID_LOG_INFO, "UavfAvfPresent",
                            "SurfaceControl frame=%llu submit_ns=%llu latch=%lld fence_signaled=%d present_ns=%llu",
                            (unsigned long long)item.frame, (unsigned long long)item.submit_ns,
                            (long long)item.latch, signaled, (unsigned long long)timestamp);
    }
    return NULL;
}

static void start_metrics_worker(void)
{
    pthread_t th;
    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_DETACHED);
    pthread_create(&th, &attr, present_metrics_worker, NULL);
    pthread_attr_destroy(&attr);
}

static ASurfaceControl *create_layer(ANativeWindow *window)
{
    pthread_once(&release_once, find_release_api);
    ASurfaceControl *layer = ASurfaceControl_createFromWindow(window, "U-AVF MaliBridge");
    if (layer) {
        ASurfaceTransaction *tx = ASurfaceTransaction_create();
        ASurfaceTransaction_setEnableBackPressure(tx, layer, true);
        if (set_frame_rate) {
            int hz = atomic_load(&surface_target_refresh_hz);
            if (hz < 30 || hz > 120) hz = 60;
            set_frame_rate(tx, layer, (float)hz, 1 /* ANATIVEWINDOW_FRAME_RATE_COMPATIBILITY_FIXED_SOURCE */);
        }
        ASurfaceTransaction_apply(tx);
        ASurfaceTransaction_delete(tx);
    }
    return layer;
}

static void detach_layer(void)
{
    if (surface.layer) {
        ASurfaceTransaction *tx = ASurfaceTransaction_create();
        ASurfaceTransaction_reparent(tx, surface.layer, NULL);
        ASurfaceTransaction_apply(tx);
        ASurfaceTransaction_delete(tx);
        ASurfaceControl_release(surface.layer);
    }
    surface.layer = NULL;
    surface.last_queued = NULL;
    reset_present_metrics();
}

JNIEXPORT jboolean JNICALL
Java_com_droiddeck_launcher_gpu_VkBridgeNative_nativeSetAvfSurface(JNIEnv *env, jclass cls, jobject value)
{
    (void)cls;
    ANativeWindow *window = value ? ANativeWindow_fromSurface(env, value) : NULL;
    ASurfaceControl *layer = window ? create_layer(window) : NULL;
    if (value && !layer) {
        if (window) ANativeWindow_release(window);
        return JNI_FALSE;
    }
    pthread_mutex_lock(&surface_lock);
    detach_layer();
    if (surface.window) ANativeWindow_release(surface.window);
    surface.window = window;
    surface.layer = layer;
    ++surface.generation;
    pthread_once(&release_cond_once, init_release_cond);
    pthread_mutex_lock(&release_lock);
    transaction_generation = surface.generation;
    pending_transactions = 0;
    pthread_cond_broadcast(&release_cond);
    pthread_mutex_unlock(&release_lock);
    pthread_mutex_unlock(&surface_lock);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL Java_com_example_winavf_MavkDisplayService_setTargetRefreshHz(
        JNIEnv *env, jclass cls, jint hz)
{
    (void)env;
    (void)cls;
    if (hz >= 30 && hz <= 120)
        atomic_store(&surface_target_refresh_hz, (int)hz);
}

JNIEXPORT jstring JNICALL Java_com_example_winavf_MavkDisplayService_probeHostVulkan(
        JNIEnv *env, jclass cls)
{
    (void)cls;
    pthread_once(&release_once, find_release_api);
    int has_sc = set_buffer != NULL;
    char out[512];
    void *vk = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!vk) {
        snprintf(out, sizeof out, "UNSUPPORTED|reason=no_libvulkan|sc=%d", has_sc);
        return (*env)->NewStringUTF(env, out);
    }
    PFN_vkGetInstanceProcAddr gipa = (PFN_vkGetInstanceProcAddr)dlsym(vk, "vkGetInstanceProcAddr");
    PFN_vkCreateInstance create_inst = gipa ? (PFN_vkCreateInstance)gipa(VK_NULL_HANDLE, "vkCreateInstance") : NULL;
    if (!create_inst) {
        dlclose(vk);
        snprintf(out, sizeof out, "UNSUPPORTED|reason=no_vkCreateInstance|sc=%d", has_sc);
        return (*env)->NewStringUTF(env, out);
    }
    VkApplicationInfo ai = { .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .apiVersion = VK_API_VERSION_1_1 };
    VkInstanceCreateInfo ici = { .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo = &ai };
    VkInstance inst = VK_NULL_HANDLE;
    if (create_inst(&ici, NULL, &inst) != VK_SUCCESS || !inst) {
        dlclose(vk);
        snprintf(out, sizeof out, "UNSUPPORTED|reason=vkCreateInstance_failed|sc=%d", has_sc);
        return (*env)->NewStringUTF(env, out);
    }
    PFN_vkDestroyInstance destroy_inst = (PFN_vkDestroyInstance)gipa(inst, "vkDestroyInstance");
    PFN_vkEnumeratePhysicalDevices enum_pd = (PFN_vkEnumeratePhysicalDevices)gipa(inst, "vkEnumeratePhysicalDevices");
    PFN_vkGetPhysicalDeviceProperties get_props = (PFN_vkGetPhysicalDeviceProperties)gipa(inst, "vkGetPhysicalDeviceProperties");
    PFN_vkEnumerateDeviceExtensionProperties enum_ext = (PFN_vkEnumerateDeviceExtensionProperties)gipa(inst, "vkEnumerateDeviceExtensionProperties");
    uint32_t pd_n = 0;
    VkPhysicalDevice pd = VK_NULL_HANDLE;
    if (enum_pd && enum_pd(inst, &pd_n, NULL) == VK_SUCCESS && pd_n > 0) {
        pd_n = 1;
        enum_pd(inst, &pd_n, &pd);
    }
    if (!pd || !get_props || !enum_ext) {
        if (destroy_inst) destroy_inst(inst, NULL);
        dlclose(vk);
        snprintf(out, sizeof out, "UNSUPPORTED|reason=no_physical_device|sc=%d", has_sc);
        return (*env)->NewStringUTF(env, out);
    }
    VkPhysicalDeviceProperties props;
    get_props(pd, &props);
    uint32_t ext_n = 0;
    int has_ahb = 0, has_foreign = 0, has_syncfd = 0;
    if (enum_ext(pd, NULL, &ext_n, NULL) == VK_SUCCESS && ext_n > 0) {
        VkExtensionProperties *exts = calloc(ext_n, sizeof(*exts));
        if (exts && enum_ext(pd, NULL, &ext_n, exts) == VK_SUCCESS) {
            for (uint32_t i = 0; i < ext_n; ++i) {
                if (!strcmp(exts[i].extensionName, "VK_ANDROID_external_memory_android_hardware_buffer")) has_ahb = 1;
                else if (!strcmp(exts[i].extensionName, "VK_EXT_queue_family_foreign")) has_foreign = 1;
                else if (!strcmp(exts[i].extensionName, "VK_KHR_external_semaphore_fd")) has_syncfd = 1;
            }
        }
        free(exts);
    }
    int ok = has_sc && has_ahb && has_foreign && has_syncfd;
    snprintf(out, sizeof out, "%s|gpu=%s|vendor=0x%x|api=%u.%u.%u|driver=0x%x|ahb=%d|foreign=%d|syncfd=%d|sc=%d",
             ok ? "PASS" : "UNSUPPORTED",
             props.deviceName, props.vendorID,
             VK_API_VERSION_MAJOR(props.apiVersion),
             VK_API_VERSION_MINOR(props.apiVersion),
             VK_API_VERSION_PATCH(props.apiVersion),
             props.driverVersion, has_ahb, has_foreign, has_syncfd, has_sc);
    if (destroy_inst) destroy_inst(inst, NULL);
    dlclose(vk);
    return (*env)->NewStringUTF(env, out);
}

int vkb_avf_present_surface_ready(void)
{
    pthread_once(&release_once, find_release_api);
    pthread_mutex_lock(&surface_lock);
    int ready = surface.layer != NULL && set_buffer != NULL;
    pthread_mutex_unlock(&surface_lock);
    return ready;
}

static void present_complete(void *context, ASurfaceTransactionStats *stats)
{
    struct release_ticket *ticket = context;
    struct present_metric_item item = ticket->submitted;
    uint64_t generation = ticket->surface_generation;
    release_ticket_drop(ticket);
    int fd = ASurfaceTransactionStats_getPresentFenceFd(stats);
    int64_t latch = ASurfaceTransactionStats_getLatchTime(stats);
    pthread_once(&release_cond_once, init_release_cond);
    pthread_mutex_lock(&release_lock);
    // A completed transaction without a present fence still frees its credit.
    if (generation == transaction_generation && pending_transactions) {
        --pending_transactions;
        pthread_cond_broadcast(&release_cond);
    }
    pthread_mutex_unlock(&release_lock);
    pthread_once(&metrics_thread_once, start_metrics_worker);
    pthread_mutex_lock(&metrics_q_lock);
    if (metrics_q_tail - metrics_q_head < METRICS_RING_CAP) {
        item.latch = latch;
        item.fence_fd = fd;
        metrics_ring[metrics_q_tail % METRICS_RING_CAP] = item;
        metrics_q_tail++;
        pthread_cond_signal(&metrics_q_cond);
    } else if (fd >= 0) {
        close(fd);
    }
    pthread_mutex_unlock(&metrics_q_lock);
}

JNIEXPORT void JNICALL Java_com_example_winavf_MavkDisplayService_resetPresented(JNIEnv *env, jclass cls)
{
    (void)env;
    (void)cls;
    reset_present_metrics();
}

JNIEXPORT jboolean JNICALL Java_com_example_winavf_MavkDisplayService_hasPresented(JNIEnv *env, jclass cls)
{
    (void)env;
    (void)cls;
    return atomic_load(&metrics_presented_extent) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL Java_com_example_winavf_MavkDisplayService_getPresentedExtent(JNIEnv *env, jclass cls)
{
    (void)env;
    (void)cls;
    return (jlong)atomic_load(&metrics_presented_extent);
}

JNIEXPORT jlong JNICALL Java_com_example_winavf_MavkDisplayService_lastPresentNs(JNIEnv *env, jclass cls)
{
    (void)env;
    (void)cls;
    pthread_mutex_lock(&fps_lock);
    uint64_t timestamp = fps_last_frame_ns;
    pthread_mutex_unlock(&fps_lock);
    return (jlong)timestamp;
}

JNIEXPORT jint JNICALL Java_com_example_winavf_MavkDisplayService_getPresentedFps(JNIEnv *env, jclass cls)
{
    (void)env;
    (void)cls;
    struct timespec ts;
    uint64_t now_ns = 0;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) == 0)
        now_ns = (uint64_t)ts.tv_sec * 1000000000ULL + (uint64_t)ts.tv_nsec;
    pthread_mutex_lock(&fps_lock);
    int idle = !fps_last_frame_ns || (now_ns > fps_last_frame_ns && now_ns - fps_last_frame_ns > 500000000ULL);
    pthread_mutex_unlock(&fps_lock);
    return idle ? 0 : (jint)atomic_load(&metrics_fps);
}

JNIEXPORT jboolean JNICALL Java_com_example_winavf_MavkDisplayService_updateSurface(
        JNIEnv *env, jclass cls, jobject value)
{
    return Java_com_droiddeck_launcher_gpu_VkBridgeNative_nativeSetAvfSurface(env, cls, value);
}

struct first_lane_args {
    int fd;
    char sock[256];
};

static void *first_lane_worker(void *arg)
{
    struct first_lane_args *lane = arg;
    (void)vkb_srv_serve_fd(lane->fd);
    close(lane->fd);
    free(lane);
    return NULL;
}

JNIEXPORT void JNICALL Java_com_example_winavf_MavkDisplayService_stopNative(JNIEnv *env, jclass cls)
{
    (void)env;
    (void)cls;
    pthread_mutex_lock(&relay_lock);
    relay_state = -1;
    pthread_cond_broadcast(&relay_cond);
    pthread_mutex_unlock(&relay_lock);
}

JNIEXPORT jint JNICALL Java_com_example_winavf_MavkDisplayService_runNative(
        JNIEnv *env, jclass cls, jstring jbaseDir, jint channel, jobject jsurface)
{
    const char *dir = jbaseDir ? (*env)->GetStringUTFChars(env, jbaseDir, NULL) : NULL;
    if (!dir || !dir[0]) {
        if (dir) (*env)->ReleaseStringUTFChars(env, jbaseDir, dir);
        return 91;
    }
    char sock[256], inapp[264], logp[264], cache[264];
    int sn = snprintf(sock, sizeof sock, "%s/vkb.sock", dir);
    snprintf(inapp, sizeof inapp, "%s/inapp", dir);
    snprintf(logp, sizeof logp, "%s/vkb-server.log", dir);
    snprintf(cache, sizeof cache, "%s/cache", dir);
    mkdir(dir, 0700);
    mkdir(cache, 0700);
    int ifd = open(inapp, O_WRONLY | O_CREAT | O_CLOEXEC, 0600);
    if (ifd >= 0) close(ifd);
    (*env)->ReleaseStringUTFChars(env, jbaseDir, dir);

    if (sn < 0 || (size_t)sn >= 104) {
        pthread_mutex_lock(&relay_lock);
        relay_state = -1;
        pthread_cond_broadcast(&relay_cond);
        pthread_mutex_unlock(&relay_lock);
        return 92;
    }

    if (!Java_com_droiddeck_launcher_gpu_VkBridgeNative_nativeSetAvfSurface(env, cls, jsurface)) {
        pthread_mutex_lock(&relay_lock);
        relay_state = -1;
        pthread_cond_broadcast(&relay_cond);
        pthread_mutex_unlock(&relay_lock);
        return 93;
    }

    pthread_mutex_lock(&relay_lock);
    relay_state = 0;
    pthread_mutex_unlock(&relay_lock);

    // Enable parallel deferred pipeline compilation (no draws skipped) so first-time
    // GNOME Overview/Shell shader bursts compile across worker threads instead of stalling.
    // Scale compile worker count dynamically with host CPU cores.
    long ncpu = sysconf(_SC_NPROCESSORS_ONLN);
    long threads = ncpu > 0 ? ncpu / 2 : 4;
    if (threads < 2) threads = 2;
    if (threads > 6) threads = 6;
    char threads_str[16];
    snprintf(threads_str, sizeof threads_str, "%ld", threads);
    setenv("VKBRIDGE_ASYNC_COMPILE", "3", 0);
    setenv("VKBRIDGE_ASYNC_COMPILE_THREADS", threads_str, 0);
    setenv("VKBRIDGE_ASYNC_COMPILE_WAIT_MS", "1", 0);

    jstring jsock = (*env)->NewStringUTF(env, sock);
    jstring jlog = (*env)->NewStringUTF(env, logp);
    jstring jcache = (*env)->NewStringUTF(env, cache);
    jint started = (jsock && jlog && jcache)
            ? Java_com_droiddeck_launcher_gpu_VkBridgeNative_nativeStart(env, cls, jsock, jlog, jcache)
            : 0;
    if (jsock) (*env)->DeleteLocalRef(env, jsock);
    if (jlog) (*env)->DeleteLocalRef(env, jlog);
    if (jcache) (*env)->DeleteLocalRef(env, jcache);

    if (!started) {
        pthread_mutex_lock(&relay_lock);
        relay_state = -1;
        pthread_cond_broadcast(&relay_cond);
        pthread_mutex_unlock(&relay_lock);
        return 94;
    }

    pthread_mutex_lock(&relay_lock);
    snprintf(relay_socket_path, sizeof relay_socket_path, "%s", sock);
    relay_state = 1;
    pthread_cond_broadcast(&relay_cond);
    pthread_mutex_unlock(&relay_lock);

    int lane0_fd = channel >= 0 ? fcntl((int)channel, F_DUPFD_CLOEXEC, 0) : -1;
    if (lane0_fd >= 0) {
        struct first_lane_args *lane = malloc(sizeof *lane);
        if (lane) {
            lane->fd = lane0_fd;
            snprintf(lane->sock, sizeof lane->sock, "%s", sock);
            pthread_t t;
            if (pthread_create(&t, NULL, first_lane_worker, lane) == 0) {
                pthread_detach(t);
            } else {
                close(lane0_fd);
                free(lane);
            }
        } else {
            close(lane0_fd);
        }
    }

    pthread_mutex_lock(&relay_lock);
    while (relay_state == 1)
        pthread_cond_wait(&relay_cond, &relay_lock);
    pthread_mutex_unlock(&relay_lock);
    return 0;
}

JNIEXPORT jint JNICALL Java_com_example_winavf_MavkDisplayService_runRelayLane(
        JNIEnv *env, jclass cls, jint channel)
{
    (void)env;
    (void)cls;
    char sock[256] = {0};
    pthread_mutex_lock(&relay_lock);
    while (relay_state == 0)
        pthread_cond_wait(&relay_cond, &relay_lock);
    int state = relay_state;
    if (state == 1)
        snprintf(sock, sizeof sock, "%s", relay_socket_path);
    pthread_mutex_unlock(&relay_lock);
    if (state != 1) return ECANCELED;
    (void)sock;
    return vkb_srv_serve_fd((int)channel);
}

static void release_ticket_drop(struct release_ticket *ticket)
{
    if (!ticket || atomic_fetch_sub(&ticket->refs, 1) != 1) return;
    if (ticket->fd >= 0) close(ticket->fd);
    if (ticket->gpu_fd >= 0) close(ticket->gpu_fd);
    free(ticket);
}

static void buffer_released(void *context, int fence)
{
    struct release_ticket *ticket = context;
    ticket->fd = fence;
    atomic_store_explicit(&ticket->delivered, 1, memory_order_release);
    pthread_once(&release_cond_once, init_release_cond);
    pthread_mutex_lock(&release_lock);
    pthread_cond_broadcast(&release_cond);
    pthread_mutex_unlock(&release_lock);
    release_ticket_drop(ticket);
}

static int fence_ready(int fd)
{
    struct pollfd fence = {.fd = fd, .events = POLLIN};
    return fd < 0 || (poll(&fence, 1, 0) == 1 && (fence.revents & POLLIN));
}

static int slot_available(struct target_slot *slot)
{
    if (slot->acquired) return 0;
    if (!slot->ticket) return 1;
    if (!atomic_load_explicit(&slot->ticket->delivered, memory_order_acquire)) return 0;
    if (!fence_ready(slot->ticket->fd) || !fence_ready(slot->ticket->gpu_fd)) return 0;
    release_ticket_drop(slot->ticket);
    slot->ticket = NULL;
    return 1;
}

static void release_unpresented_slot(struct target_slot *slot, struct release_ticket *ticket, int gpu_fd)
{
    // A skipped transaction still has a producer write in flight.
    ticket->gpu_fd = gpu_fd;
    slot->acquired = 0;
    slot->ticket = ticket;
    atomic_store_explicit(&ticket->delivered, 1, memory_order_release);
    release_ticket_drop(ticket);
}

static void destroy_target(vkb_srv_table *table, struct vkb_avf_target *target)
{
    struct vkb_avf_target **link = &table->avf_target;
    while (*link && *link != target) link = &(*link)->next;
    if (!*link) return;
    *link = target->next;
    if (target->commands) table->real.vkDestroyCommandPool(table->device, target->commands, NULL);
    for (unsigned i = 0; i < TARGET_COUNT; ++i) {
        struct target_slot *slot = &target->slots[i];
        if (slot->ready) table->real.vkDestroySemaphore(table->device, slot->ready, NULL);
        if (slot->render) table->real.vkDestroyImage(table->device, slot->render, NULL);
        if (slot->render_memory) table->real.vkFreeMemory(table->device, slot->render_memory, NULL);
        mavk_ahb_image_destroy(&target->api, table->device, &slot->import);
        if (slot->buffer) AHardwareBuffer_release(slot->buffer);
        release_ticket_drop(slot->ticket);
    }
    free(target);
    if (!table->avf_target) __atomic_store_n(&table->avf_wsi_layouts, 0, __ATOMIC_RELEASE);
}

static VkResult retire_target(vkb_srv_table *table, struct vkb_avf_target *target);

void vkb_avf_present_destroy(vkb_srv_table *table)
{
    uavf_res_destroy_table(table);
    pthread_mutex_lock(&target_lock);
    while (table->avf_target) {
        struct vkb_avf_target *target = table->avf_target;
        if (retire_target(table, target) != VK_SUCCESS) {
            // SurfaceFlinger keeps its own buffer refs; this device won't reuse any target.
            destroy_target(table, target);
        }
    }
    pthread_mutex_unlock(&target_lock);
}

static VkImage visible_image(const struct target_slot *slot)
{
    return slot->render ? slot->render : slot->import.image;
}

static VkResult create_render_image(vkb_srv_table *table, const VkImageCreateInfo *info,
                                    struct target_slot *slot)
{
    VkDevice device = table->device;
    vkb_dispatch *d = &table->real;
    VkResult result = d->vkCreateImage(device, info, NULL, &slot->render);
    if (result != VK_SUCCESS) return result;
    VkMemoryRequirements requirements;
    d->vkGetImageMemoryRequirements(device, slot->render, &requirements);
    VkPhysicalDeviceMemoryProperties properties;
    table->parent->real.vkGetPhysicalDeviceMemoryProperties(table->physical, &properties);
    uint32_t type = 0;
    for (; type < properties.memoryTypeCount; ++type)
        if ((requirements.memoryTypeBits & (1u << type)) &&
                (properties.memoryTypes[type].propertyFlags & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT)) break;
    if (type == properties.memoryTypeCount) return VK_ERROR_OUT_OF_DEVICE_MEMORY;
    VkMemoryAllocateInfo allocation = {
        .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .allocationSize = requirements.size,
        .memoryTypeIndex = type,
    };
    result = d->vkAllocateMemory(device, &allocation, NULL, &slot->render_memory);
    if (result != VK_SUCCESS) return result;
    return d->vkBindImageMemory(device, slot->render, slot->render_memory, 0);
}

static VkResult create_target(vkb_srv_table *table, uint32_t width, uint32_t height,
                              VkFormat format, VkImageUsageFlags usage, VkSwapchainCreateFlagsKHR flags,
                              struct vkb_avf_target **created)
{
    if (width == 0 || height == 0 || width > UAVF_WSI_MAX_WIDTH || height > UAVF_WSI_MAX_HEIGHT)
        return VK_ERROR_INITIALIZATION_FAILED;
    if (format != VK_FORMAT_R8G8B8A8_UNORM && format != VK_FORMAT_B8G8R8A8_UNORM)
        return VK_ERROR_FORMAT_NOT_SUPPORTED;
    if (!usage || (usage & ~UAVF_WSI_RENDER_USAGE))
        return VK_ERROR_INITIALIZATION_FAILED;
    if (flags && flags != VK_SWAPCHAIN_CREATE_MUTABLE_FORMAT_BIT_KHR)
        return VK_ERROR_FEATURE_NOT_PRESENT;
    unsigned count = 0;
    for (struct vkb_avf_target *target = table->avf_target; target; target = target->next) {
        ++count;
    }
    if (count >= MAX_SWAPCHAINS) return VK_ERROR_OUT_OF_DEVICE_MEMORY;
    pthread_mutex_lock(&surface_lock);
    uint64_t generation = surface.layer ? surface.generation : 0;
    pthread_mutex_unlock(&surface_lock);
    if (!generation) return VK_ERROR_SURFACE_LOST_KHR;
    PFN_vkGetDeviceProcAddr gdpa = (PFN_vkGetDeviceProcAddr)vkb_gipa(table->instance, "vkGetDeviceProcAddr");
    PFN_vkGetAndroidHardwareBufferPropertiesANDROID properties = gdpa ?
        (PFN_vkGetAndroidHardwareBufferPropertiesANDROID)gdpa(table->device, "vkGetAndroidHardwareBufferPropertiesANDROID") : NULL;
    PFN_vkGetSemaphoreFdKHR get_fd = gdpa ?
        (PFN_vkGetSemaphoreFdKHR)gdpa(table->device, "vkGetSemaphoreFdKHR") : NULL;
    if (!properties || !get_fd || !table->parent) return VK_ERROR_EXTENSION_NOT_PRESENT;
    int copy = format != VK_FORMAT_R8G8B8A8_UNORM || usage != VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT || flags;
    if (copy) {
        VkFormatProperties src, dst;
        table->parent->real.vkGetPhysicalDeviceFormatProperties(table->physical, format, &src);
        table->parent->real.vkGetPhysicalDeviceFormatProperties(table->physical, VK_FORMAT_R8G8B8A8_UNORM, &dst);
        if (!(src.optimalTilingFeatures & VK_FORMAT_FEATURE_BLIT_SRC_BIT) ||
            !(dst.optimalTilingFeatures & VK_FORMAT_FEATURE_BLIT_DST_BIT)) return VK_ERROR_FORMAT_NOT_SUPPORTED;
    }
    PFN_vkGetPhysicalDeviceExternalSemaphoreProperties semaphore_caps =
        table->parent->real.vkGetPhysicalDeviceExternalSemaphoreProperties;
    if (!semaphore_caps) return VK_ERROR_EXTENSION_NOT_PRESENT;
    VkPhysicalDeviceExternalSemaphoreInfo query = {
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_SEMAPHORE_INFO,
        .handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT,
    };
    VkExternalSemaphoreProperties caps = {.sType = VK_STRUCTURE_TYPE_EXTERNAL_SEMAPHORE_PROPERTIES};
    semaphore_caps(table->physical, &query, &caps);
    if (!(caps.externalSemaphoreFeatures & VK_EXTERNAL_SEMAPHORE_FEATURE_EXPORTABLE_BIT))
        return VK_ERROR_EXTENSION_NOT_PRESENT;

    struct vkb_avf_target *target = calloc(1, sizeof(*target));
    if (!target) return VK_ERROR_OUT_OF_HOST_MEMORY;
    vkb_dispatch *d = &table->real;
    target->api = (MavkAhbImageApi){
        properties, table->parent->real.vkGetPhysicalDeviceImageFormatProperties2,
        table->parent->real.vkGetPhysicalDeviceMemoryProperties,
        d->vkCreateImage, d->vkDestroyImage, d->vkAllocateMemory, d->vkFreeMemory, d->vkBindImageMemory,
        table->parent->real.vkGetPhysicalDeviceMemoryProperties2,
    };
    const AHardwareBuffer_Desc wanted = {
        .width = width, .height = height, .layers = 1,
        .format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM,
        .usage = AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT | AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
                 AHARDWAREBUFFER_USAGE_COMPOSER_OVERLAY,
    };
    target->width = width;
    target->height = height;
    target->surface_generation = generation;
    target->creation_order = ++creation_counter;
    target->semaphore_fd = get_fd;
    target->next = table->avf_target;
    table->avf_target = target;
    d->vkGetDeviceQueue(table->device, table->avf_queue_family, 0, &target->queue);
    if (!target->queue) {
        destroy_target(table, target);
        return VK_ERROR_INITIALIZATION_FAILED;
    }
    VkExportSemaphoreCreateInfo export = {
        .sType = VK_STRUCTURE_TYPE_EXPORT_SEMAPHORE_CREATE_INFO,
        .handleTypes = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT,
    };
    VkSemaphoreCreateInfo semaphore = {
        .sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO, .pNext = &export,
    };
    VkFormat list_formats[2] = {
        format,
        format == VK_FORMAT_B8G8R8A8_UNORM ? VK_FORMAT_B8G8R8A8_SRGB : VK_FORMAT_R8G8B8A8_SRGB,
    };
    VkImageFormatListCreateInfo format_list = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_FORMAT_LIST_CREATE_INFO,
        .viewFormatCount = 2, .pViewFormats = list_formats,
    };
    VkImageCreateInfo render = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,
        .pNext = (flags & VK_SWAPCHAIN_CREATE_MUTABLE_FORMAT_BIT_KHR) ? &format_list : NULL,
        .flags = (flags & VK_SWAPCHAIN_CREATE_MUTABLE_FORMAT_BIT_KHR) ? VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT : 0,
        .imageType = VK_IMAGE_TYPE_2D, .format = format, .extent = {width, height, 1},
        .mipLevels = 1, .arrayLayers = 1, .samples = VK_SAMPLE_COUNT_1_BIT,
        .tiling = VK_IMAGE_TILING_OPTIMAL, .usage = usage | VK_IMAGE_USAGE_TRANSFER_SRC_BIT,
        .sharingMode = VK_SHARING_MODE_EXCLUSIVE, .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED,
    };
    VkResult result = VK_SUCCESS;
    for (unsigned i = 0; i < TARGET_COUNT; ++i) {
        struct target_slot *slot = &target->slots[i];
        if (AHardwareBuffer_allocate(&wanted, &slot->buffer)) {
            result = VK_ERROR_OUT_OF_DEVICE_MEMORY;
            break;
        }
        AHardwareBuffer_Desc desc;
        AHardwareBuffer_describe(slot->buffer, &desc);
        result = mavk_ahb_image_import_rgba8(&target->api, table->physical, table->device,
            slot->buffer, desc.width, desc.height, desc.layers, desc.format, desc.usage,
            copy ? VK_IMAGE_USAGE_TRANSFER_DST_BIT : VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT, &slot->import);
        if (result == VK_SUCCESS && copy) result = create_render_image(table, &render, slot);
        if (result == VK_SUCCESS)
            result = d->vkCreateSemaphore(table->device, &semaphore, NULL, &slot->ready);
        if (result != VK_SUCCESS) break;
    }
    if (result != VK_SUCCESS) destroy_target(table, target);
    else {
        *created = target;
        VKB_INFO("AVF swapchain created: %ux%u fmt=%d usage=0x%x flags=0x%x copy=%d",
                 width, height, format, usage, flags, copy);
    }
    return result;
}

static VkResult create_wsi_commands(vkb_srv_table *table, struct vkb_avf_target *target)
{
    VkCommandPoolCreateInfo pool = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO,
        .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT,
        .queueFamilyIndex = table->avf_queue_family,
    };
    vkb_dispatch *d = &table->real;
    VkResult result = d->vkCreateCommandPool(table->device, &pool, NULL, &target->commands);
    if (result != VK_SUCCESS) return result;
    VkCommandBufferAllocateInfo info = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO, .commandPool = target->commands,
        .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY, .commandBufferCount = TARGET_COUNT * 2,
    };
    VkCommandBuffer commands[TARGET_COUNT * 2];
    result = d->vkAllocateCommandBuffers(table->device, &info, commands);
    if (result != VK_SUCCESS) return result;
    for (unsigned i = 0; i < TARGET_COUNT; ++i) {
        target->slots[i].acquire = commands[i * 2];
        target->slots[i].release = commands[i * 2 + 1];
    }
    __atomic_store_n(&table->avf_wsi_layouts, 1, __ATOMIC_RELEASE);
    return VK_SUCCESS;
}

static VkResult record_ownership(vkb_srv_table *table, struct vkb_avf_target *target,
                                struct target_slot *slot, int acquire)
{
    vkb_dispatch *d = &table->real;
    VkCommandBuffer command = acquire ? slot->acquire : slot->release;
    VkCommandBufferBeginInfo begin = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO, .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT,
    };
    VkResult result = d->vkBeginCommandBuffer(command, &begin);
    if (result != VK_SUCCESS) return result;
    uint32_t family = table->avf_queue_family;
    if (!acquire && slot->render != VK_NULL_HANDLE) {
        VkImageMemoryBarrier pre[2] = {
            {
                .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .srcAccessMask = VK_ACCESS_MEMORY_WRITE_BIT,
                .dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
                .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                .newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = slot->render,
                .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
            },
            {
                .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .srcAccessMask = 0,
                .dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
                .oldLayout = VK_IMAGE_LAYOUT_GENERAL,
                .newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = slot->import.image,
                .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
            },
        };
        d->vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                                0, 0, NULL, 0, NULL, 2, pre);
        VkImageBlit region = {
            .srcSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1},
            .srcOffsets = {{0, 0, 0}, {(int32_t)target->width, (int32_t)target->height, 1}},
            .dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1},
            .dstOffsets = {{0, 0, 0}, {(int32_t)target->width, (int32_t)target->height, 1}},
        };
        d->vkCmdBlitImage(command, slot->render, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                          slot->import.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                          1, &region, VK_FILTER_NEAREST);
        VkImageMemoryBarrier post[2] = {
            {
                .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .srcAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
                .dstAccessMask = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT,
                .oldLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                .image = slot->render,
                .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
            },
            {
                .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                .srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
                .dstAccessMask = 0,
                .oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                .srcQueueFamilyIndex = family,
                .dstQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT,
                .image = slot->import.image,
                .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
            },
        };
        d->vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                                0, 0, NULL, 0, NULL, 2, post);
        return d->vkEndCommandBuffer(command);
    }
    VkImageMemoryBarrier barrier = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
        .srcAccessMask = acquire ? 0 : VK_ACCESS_MEMORY_WRITE_BIT,
        .dstAccessMask = acquire ? VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT : 0,
        .oldLayout = acquire && !slot->initialized ? VK_IMAGE_LAYOUT_UNDEFINED : VK_IMAGE_LAYOUT_GENERAL,
        .newLayout = VK_IMAGE_LAYOUT_GENERAL,
        .srcQueueFamilyIndex = acquire ? VK_QUEUE_FAMILY_FOREIGN_EXT : family,
        .dstQueueFamilyIndex = acquire ? family : VK_QUEUE_FAMILY_FOREIGN_EXT,
        .image = slot->import.image,
        .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
    };
    d->vkCmdPipelineBarrier(command,
        acquire ? VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT : VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
        acquire ? VK_PIPELINE_STAGE_ALL_COMMANDS_BIT : VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
        0, 0, NULL, 0, NULL, 1, &barrier);
    return d->vkEndCommandBuffer(command);
}

static uint64_t server_mono_ns(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ULL + (uint64_t)ts.tv_nsec;
}

static struct vkb_avf_target *lookup_target(vkb_srv_table *table, uint64_t token);

static VkResult acquire_target(vkb_srv_table *table, struct vkb_avf_target *target,
                               uint64_t token, uint32_t width, uint32_t height,
                               uint32_t wait_ms, VkSemaphore semaphore, VkFence fence, uint64_t *image)
{
    if (!target) {
        if (!vkb_avf_present_surface_ready()) return VK_ERROR_SURFACE_LOST_KHR;
        VkResult result = create_target(table, width, height, VK_FORMAT_R8G8B8A8_UNORM,
                                        VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT, 0, &target);
        if (result != VK_SUCCESS) return result;
    }
    uint64_t deadline = wait_ms ? server_mono_ns() + (uint64_t)wait_ms * 1000000ULL : 0;
    int max_in_flight = max_in_flight_frames();
    for (;;) {
        pthread_mutex_lock(&surface_lock);
        int has_layer = surface.layer != NULL;
        int current = has_layer && target->surface_generation == surface.generation;
        pthread_mutex_lock(&release_lock);
        int can_acquire = current && pending_transactions < (unsigned)max_in_flight;
        pthread_mutex_unlock(&release_lock);
        pthread_mutex_unlock(&surface_lock);
        if (target->retired || target->width != width || target->height != height)
            return VK_ERROR_OUT_OF_DATE_KHR;
        if (has_layer && !current)
            return VK_ERROR_OUT_OF_DATE_KHR;
        if (can_acquire) {
            for (unsigned i = 0; i < TARGET_COUNT; ++i) {
                struct target_slot *slot = &target->slots[i];
                if (!slot_available(slot)) continue;
                if (target->commands) {
                    VkResult result = record_ownership(table, target, slot, 1);
                    if (result != VK_SUCCESS) return result;
                    VkSubmitInfo submit = {
                        .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
                        .commandBufferCount = 1, .pCommandBuffers = &slot->acquire,
                        .signalSemaphoreCount = semaphore != VK_NULL_HANDLE, .pSignalSemaphores = &semaphore,
                    };
                    result = table->real.vkQueueSubmit(target->queue, 1, &submit, fence);
                    if (result != VK_SUCCESS) return result;
                    slot->initialized = 1;
                }
                slot->acquired = 1;
                *image = (uint64_t)visible_image(slot);
                return VK_SUCCESS;
            }
        }
        if (!deadline) return VK_NOT_READY;
        uint64_t now = server_mono_ns();
        if (now >= deadline) return VK_NOT_READY;
        // Collect any delivered but unsignaled fence fds (dup'd) to poll without holding target_lock.
        struct pollfd pfds[TARGET_COUNT * 2];
        nfds_t nfds = 0;
        if (can_acquire) {
            for (unsigned i = 0; i < TARGET_COUNT; ++i) {
                struct target_slot *slot = &target->slots[i];
                if (slot->acquired || !slot->ticket) continue;
                if (!atomic_load_explicit(&slot->ticket->delivered, memory_order_acquire)) continue;
                if (slot->ticket->fd >= 0 && !fence_ready(slot->ticket->fd)) {
                    int d = fcntl(slot->ticket->fd, F_DUPFD_CLOEXEC, 0);
                    if (d >= 0) pfds[nfds++] = (struct pollfd){.fd = d, .events = POLLIN};
                }
                if (slot->ticket->gpu_fd >= 0 && !fence_ready(slot->ticket->gpu_fd)) {
                    int d = fcntl(slot->ticket->gpu_fd, F_DUPFD_CLOEXEC, 0);
                    if (d >= 0) pfds[nfds++] = (struct pollfd){.fd = d, .events = POLLIN};
                }
            }
        }
        uint64_t rem_ns = deadline - now;
        int step_ms = (int)((rem_ns + 999999ULL) / 1000000ULL);
        if (step_ms > 10) step_ms = 10;
        pthread_mutex_unlock(&target_lock);
        if (nfds > 0) {
            poll(pfds, nfds, step_ms);
            for (nfds_t k = 0; k < nfds; ++k) close(pfds[k].fd);
        } else {
            pthread_once(&release_cond_once, init_release_cond);
            struct timespec ts;
            clock_gettime(CLOCK_MONOTONIC, &ts);
            uint64_t wake_ns = (uint64_t)ts.tv_sec * 1000000000ULL + (uint64_t)ts.tv_nsec +
                               (uint64_t)step_ms * 1000000ULL;
            ts.tv_sec = (time_t)(wake_ns / 1000000000ULL);
            ts.tv_nsec = (long)(wake_ns % 1000000000ULL);
            pthread_mutex_lock(&release_lock);
            pthread_cond_timedwait(&release_cond, &release_lock, &ts);
            pthread_mutex_unlock(&release_lock);
        }
        pthread_mutex_lock(&target_lock);
        if (lookup_target(table, token) != target) return VK_ERROR_OUT_OF_DATE_KHR;
    }
}

static VkResult export_ready(vkb_srv_table *table, struct vkb_avf_target *target,
                             struct target_slot *slot, uint32_t wait_count,
                             const VkSemaphore *waits, int *fd)
{
    if (target->commands) {
        VkResult result = record_ownership(table, target, slot, 0);
        if (result != VK_SUCCESS) return result;
    }
    VkPipelineStageFlags stages[UAVF_WSI_MAX_WAITS];
    for (uint32_t i = 0; i < wait_count; ++i) stages[i] = VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
    VkSubmitInfo submit = {
        .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
        .waitSemaphoreCount = wait_count, .pWaitSemaphores = waits, .pWaitDstStageMask = stages,
        .commandBufferCount = target->commands != VK_NULL_HANDLE, .pCommandBuffers = &slot->release,
        .signalSemaphoreCount = 1, .pSignalSemaphores = &slot->ready,
    };
    VkResult result = table->real.vkQueueSubmit(target->queue, 1, &submit, VK_NULL_HANDLE);
    if (result != VK_SUCCESS) return result;
    VkSemaphoreGetFdInfoKHR info = {
        .sType = VK_STRUCTURE_TYPE_SEMAPHORE_GET_FD_INFO_KHR, .semaphore = slot->ready,
        .handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT,
    };
    return target->semaphore_fd(table->device, &info, fd);
}

static VkResult present_target(vkb_srv_table *table, uint64_t image, uint64_t queue,
                               uint32_t wait_count, const VkSemaphore *waits)
{
    struct vkb_avf_target *target = table->avf_target;
    struct target_slot *slot = NULL;
    for (; target && !slot; target = target->next) {
        for (unsigned i = 0; i < TARGET_COUNT; ++i)
            if ((uint64_t)visible_image(&target->slots[i]) == image) slot = &target->slots[i];
        if (slot) break;
    }
    if (!slot || !slot->acquired) return VK_ERROR_INITIALIZATION_FAILED;
    if (target->commands && queue != (uintptr_t)target->queue) return VK_ERROR_INITIALIZATION_FAILED;
    struct release_ticket *ticket = calloc(1, sizeof(*ticket));
    if (!ticket) return VK_ERROR_OUT_OF_HOST_MEMORY;
    atomic_init(&ticket->refs, 2);
    atomic_init(&ticket->delivered, 0);
    ticket->fd = -1;
    ticket->gpu_fd = -1;
    int fd = -1;
    VkResult result = export_ready(table, target, slot, wait_count, waits, &fd);
    if (result != VK_SUCCESS) {
        free(ticket);
        if (fd >= 0) close(fd);
        return result;
    }
    // Skip tiny dummy probe drawables (e.g., Cogl's 1x1 GLX context window)
    // so they never overwrite the real desktop compositor layer.
    if (target->width < 64 || target->height < 64) {
        release_unpresented_slot(slot, ticket, fd);
        return VK_SUCCESS;
    }
    pthread_mutex_lock(&surface_lock);
    if (!surface.layer || target->surface_generation != surface.generation) {
        int paused = !surface.layer;
        pthread_mutex_unlock(&surface_lock);
        release_unpresented_slot(slot, ticket, fd);
        return paused ? VK_SUCCESS : VK_ERROR_OUT_OF_DATE_KHR;
    }
    // The last submitted target owns this layer until a newer one submits.
    // Late frames can also come from the same device after a mode change.
    if (surface.last_queued && target->creation_order < surface.last_queued->creation_order) {
        pthread_mutex_unlock(&surface_lock);
        release_unpresented_slot(slot, ticket, fd);
        return VK_SUCCESS;
    }
    ASurfaceTransaction *tx = ASurfaceTransaction_create();
    if (!tx) {
        pthread_mutex_unlock(&surface_lock);
        release_unpresented_slot(slot, ticket, fd);
        return VK_ERROR_OUT_OF_HOST_MEMORY;
    }
    // Keep the producer fence even when the compositor drops an unlatched buffer.
    if (fd >= 0 && (ticket->gpu_fd = fcntl(fd, F_DUPFD_CLOEXEC, 0)) < 0) {
        ASurfaceTransaction_delete(tx);
        pthread_mutex_unlock(&surface_lock);
        release_unpresented_slot(slot, ticket, fd);
        return VK_ERROR_TOO_MANY_OBJECTS;
    }
    slot->acquired = 0;
    slot->ticket = ticket;
    ARect src = {0, 0, (int32_t)target->width, (int32_t)target->height};
    ARect dst = {0, 0, ANativeWindow_getWidth(surface.window), ANativeWindow_getHeight(surface.window)};
    ASurfaceTransaction_setGeometry(tx, surface.layer, &src, &dst, 0);
    ASurfaceTransaction_setZOrder(tx, surface.layer, 1);
    ASurfaceTransaction_setVisibility(tx, surface.layer, ASURFACE_TRANSACTION_VISIBILITY_SHOW);
    ASurfaceTransaction_setBufferTransparency(tx, surface.layer, ASURFACE_TRANSACTION_TRANSPARENCY_OPAQUE);
    uint64_t fid = ++surface.frame_id;
    ticket->surface_generation = surface.generation;
    ticket->submitted = (struct present_metric_item){
        .frame = fid,
        .epoch = atomic_load(&metrics_epoch),
        .extent = ((uint64_t)target->width << 32) | (uint64_t)target->height,
        .submit_ns = server_mono_ns(),
    };
    atomic_fetch_add(&ticket->refs, 1); // Transaction completion and buffer release can arrive in either order.
    set_buffer(tx, surface.layer, slot->buffer, fd, ticket, buffer_released);
    surface.last_queued = target;
    pthread_mutex_lock(&release_lock);
    ++pending_transactions;
    pthread_mutex_unlock(&release_lock);
    ASurfaceTransaction_setOnComplete(tx, ticket, present_complete);
    ASurfaceTransaction_apply(tx);
    ASurfaceTransaction_delete(tx);
    pthread_mutex_unlock(&surface_lock);
    return VK_SUCCESS;
}

static VkResult retire_target(vkb_srv_table *table, struct vkb_avf_target *target)
{
    if (!target) return VK_SUCCESS;
    VkResult idle = target->commands ? table->real.vkDeviceWaitIdle(table->device) : VK_SUCCESS;
    // Detach before any device-loss return. Teardown can free target immediately.
    pthread_mutex_lock(&surface_lock);
    if (surface.last_queued == target) {
        detach_layer();
        if (surface.window) surface.layer = create_layer(surface.window);
    }
    pthread_mutex_unlock(&surface_lock);

    if (idle != VK_SUCCESS) return idle;
    if (target->commands) {
        for (unsigned i = 0; i < TARGET_COUNT; ++i) target->slots[i].acquired = 0;
    }
    for (unsigned attempt = 0; attempt < 3000; ++attempt) {
        unsigned released = 0;
        for (unsigned i = 0; i < TARGET_COUNT; ++i)
            released += slot_available(&target->slots[i]);
        if (released == TARGET_COUNT) {
            destroy_target(table, target);
            return VK_SUCCESS;
        }
        usleep(1000);
    }
    return VK_TIMEOUT;
}

static struct vkb_avf_target *lookup_target(vkb_srv_table *table, uint64_t token)
{
    // A stable VkImage identifies this pool to its owner while the swapchain is live.
    for (struct vkb_avf_target *target = table->avf_target; target; target = target->next)
        if ((uint64_t)visible_image(&target->slots[0]) == token || (!token && !target->commands))
            return target;
    return NULL;
}

#else
int vkb_avf_present_surface_ready(void) { return 0; }
void vkb_avf_present_destroy(vkb_srv_table *table) { uavf_res_destroy_table(table); }
#endif

VkImageLayout vkb_avf_wsi_layout(VkImageLayout layout)
{
    if (layout != VK_IMAGE_LAYOUT_PRESENT_SRC_KHR) return layout;
    vkb_srv_table *table = vkb_srv_current_table();
    return table && __atomic_load_n(&table->avf_wsi_layouts, __ATOMIC_ACQUIRE)
        ? VK_IMAGE_LAYOUT_GENERAL : layout;
}

void vkb_sv_vkbAvfSwapchainImagesV2(vkb_srv_call *c)
{
    VkDevice device = (VkDevice)(uintptr_t)vkb_dec_u64(&c->d);
    uint32_t operation = vkb_dec_u32(&c->d);
    uint32_t width = vkb_dec_u32(&c->d), height = vkb_dec_u32(&c->d);
    VkFormat format = (VkFormat)vkb_dec_u32(&c->d);
    VkImageUsageFlags usage = (VkImageUsageFlags)vkb_dec_u32(&c->d);
    VkSwapchainCreateFlagsKHR flags = (VkSwapchainCreateFlagsKHR)vkb_dec_u32(&c->d);
    uint64_t target = vkb_dec_u64(&c->d), queue = vkb_dec_u64(&c->d);
    VkSemaphore signal = (VkSemaphore)vkb_dec_u64(&c->d);
    VkFence fence = (VkFence)vkb_dec_u64(&c->d);
    uint32_t wait_count = vkb_dec_u32(&c->d);
    VkSemaphore waits[UAVF_WSI_MAX_WAITS];
    if (wait_count > UAVF_WSI_MAX_WAITS) {
        vkb_srv_bad_message(c);
        return;
    }
    for (uint32_t i = 0; i < wait_count; ++i) waits[i] = (VkSemaphore)vkb_dec_u64(&c->d);
    vkb_srv_table *table = c->table;
    if (c->d.err || !table || !table->is_device || device != table->device ||
            c->d.pos != c->d.len || c->d.nfds || operation > UAVF_WSI_RETIRE) {
        vkb_srv_bad_message(c);
        return;
    }
    VkResult result = VK_ERROR_EXTENSION_NOT_PRESENT;
    uint64_t images[UAVF_WSI_IMAGE_COUNT] = {0};
#ifdef __ANDROID__
    if (table->avf_ahb_enabled) {
        pthread_mutex_lock(&target_lock);
        struct vkb_avf_target *existing = lookup_target(table, target);
        switch (operation) {
        case UAVF_WSI_IMAGES: {
            if (target && (!existing || !existing->commands || existing->retired)) {
                result = VK_ERROR_OUT_OF_DATE_KHR;
                break;
            }
            if (existing) existing->retired = 1;
            struct vkb_avf_target *created = NULL;
            result = create_target(table, width, height, format, usage, flags, &created);
            if (result == VK_SUCCESS) {
                result = create_wsi_commands(table, created);
                if (result != VK_SUCCESS) destroy_target(table, created);
                else for (unsigned i = 0; i < TARGET_COUNT; ++i)
                    images[i] = (uint64_t)visible_image(&created->slots[i]);
            }
            break;
        }
        case UAVF_WSI_ACQUIRE:
            if ((target || signal || fence) && !existing) result = VK_ERROR_OUT_OF_DATE_KHR;
            else result = acquire_target(table, existing, target, width, height, (uint32_t)flags, signal, fence, &images[0]);
            break;
        case UAVF_WSI_PRESENT:
            result = present_target(table, target, queue, wait_count, waits);
            break;
        case UAVF_WSI_RETIRE:
            result = retire_target(table, existing);
            break;
        }
        pthread_mutex_unlock(&target_lock);
    }
#endif
    vkb_enc_u32(&c->r, (uint32_t)result);
    for (unsigned i = 0; i < UAVF_WSI_IMAGE_COUNT; ++i) vkb_enc_u64(&c->r, images[i]);
}
