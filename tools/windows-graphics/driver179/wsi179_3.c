#include "sub54.h"
#include "qa_origin.h"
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
#include "render1390_live.h"
#include "ext.h"
#include "obs130.h"
#ifdef _WIN32
#include "queue1390.h"
#endif


#ifdef _WIN32
#include <windows.h>
#ifdef VKB_QA46_PULL_TELEMETRY
#include "qa46_pull_telemetry.h"
#include "domain47-log.inc"
#endif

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
    if(info)q1390_sem_external(vkb_dev(device),info->semaphore);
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

/* Diagnostic only: captures NEW dirty pages, not byte-level writes to
 * pages already dirty in the pre-RPC snapshot. Does not reset WriteWatch. */
enum { QA34_WATCH_MAX = 1025 };
struct qa34_watch { uint64_t bits[(QA34_WATCH_MAX + 63) / 64]; };
static bool qa34_watch_span(void *base, VkDeviceSize offset, uint32_t bytes,
                            struct qa34_watch *out, VkDeviceSize *aligned, DWORD *pg)
{
    SYSTEM_INFO si;
    GetSystemInfo(&si);
    *pg = si.dwPageSize;
    if (!*pg || !bytes) return false;
    *aligned = offset - offset % *pg;
    PVOID pages[QA34_WATCH_MAX];
    ULONG_PTR n = ARRAYSIZE(pages);
    ULONG gran = 0;
    uint8_t *first = (uint8_t *)base + (size_t)*aligned;
    SIZE_T span = (SIZE_T)(offset - *aligned + bytes);
    if ((span + *pg - 1) / *pg > QA34_WATCH_MAX ||
        GetWriteWatch(0, first, span, pages, &n, &gran) != 0 || gran != *pg)
        return false;
    for (ULONG_PTR i = 0; i < n; ++i) {
        uintptr_t p = (uintptr_t)pages[i], f = (uintptr_t)first;
        if (p >= f && (p - f) / *pg < QA34_WATCH_MAX) {
            ULONG_PTR k = (p - f) / *pg;
            out->bits[k / 64] |= UINT64_C(1) << (k % 64);
        }
    }
    return true;
}

/* QA35: preserve pages already dirty when the reply is ready. This does
 * not make otherwise unsynchronized CPU/GPU access atomic: CPU writers
 * can still race a clean-page copy. Never reset a page we chose to skip. */
static VkResult qa35_publish_reply(vkb_dec *dec, uint8_t *shadow, VkDeviceSize off,
                                   uint32_t size, unsigned *skipped, int journal)
{
    if (dec->err || dec->pos > dec->len || dec->len - dec->pos != size) {
        dec->err = 1;
        return VK_ERROR_DEVICE_LOST;
    }
    struct qa34_watch dirty = {0};
    VkDeviceSize lo = 0;
    DWORD page = 0;
    if (!qa34_watch_span(shadow, off, size, &dirty, &lo, &page))
        return vkb_device_lost("QA35 GetWriteWatch");
    const VkDeviceSize end = off + size;
    VkDeviceSize cur = off;
    while (cur < end) {
        const size_t idx = (size_t)((cur - lo) / page);
        const uint64_t bit = UINT64_C(1) << (idx % 64);
        VkDeviceSize next = lo + ((VkDeviceSize)idx + 1) * page;
        if (next > end) next = end;
        if (dirty.bits[idx / 64] & bit) {
            if(map130)map130->dirty++;
            ++*skipped;
            vkb_dec_bytes(dec, NULL, (size_t)(next - cur));
        } else {
            /* Coalesce adjacent clean pages. Never touch bytes outside reply. */
            while (next < end) {
                const size_t k = (size_t)((next - lo) / page);
                if (dirty.bits[k / 64] & (UINT64_C(1) << (k % 64))) break;
                next += page;
                if (next > end) next = end;
            }
            if(map130&&map130->baseline&&!dec->err&&dec->buf&&dec->pos<=dec->len&&next-cur<=dec->len-dec->pos)
                compare130(shadow+(size_t)cur,dec->buf+dec->pos,next-cur,cur,page);
            /* The mirror is never proof of current CPU memory. Only after
             * GetWriteWatch, and only on an equal clean run, leave the guest
             * span untouched, including any newer write watch. */
            if(journal&&dec->buf&&!memcmp(shadow+(size_t)cur,dec->buf+dec->pos,(size_t)(next-cur))){
                dec->pos+=(size_t)(next-cur);cur=next;continue;
            }
            vkb_dec_bytes(dec, shadow + (size_t)cur, (size_t)(next - cur));
            if (dec->err) return VK_ERROR_DEVICE_LOST;
            /* Round only the watch-reset start, not the payload copy. */
            const VkDeviceSize reset_start = lo + (VkDeviceSize)idx * page;
            if (ResetWriteWatch(shadow + (size_t)reset_start, (SIZE_T)(next - reset_start)))
                return vkb_device_lost("QA35 ResetWriteWatch clean span");
        }
        cur = next;
    }
    return dec->err ? VK_ERROR_DEVICE_LOST : VK_SUCCESS;
}


#include "q75.h"
extern int q75ready(vkb_call*);
#include "fold68.h"
#include "stat1499.h"
#include "page131.h"
#include "ledger133.h"
extern q133_lane *claim133(vkb_call*,j131_request*,q133_lease*);
extern int owned133(vkb_call*,q133_lane*);
static uint64_t ticks83(void){LARGE_INTEGER v;return QueryPerformanceCounter(&v)?(uint64_t)v.QuadPart:0;}
#include "shape83.h"
extern uint64_t checklane83(vkb_call*,void*);
extern void send83(void*);
static int dwm83(void){
 static int dw;
 if(!dw){WCHAR file[MAX_PATH];DWORD n=GetModuleFileNameW(NULL,file,MAX_PATH);
 dw=(n>8&&n<MAX_PATH&&file[n-8]==92&&!_wcsicmp(file+n-7,L"dwm.exe"))?1:-1;}
 return dw==1;
}
extern int s99ready(vkb_call*);
extern int q65ready(vkb_call*);
extern q65dict *q65dict_for(vkb_call*);
#include "etw79.h"
static VkResult win32_avf_copy_span_proof(vkb_device *dev, VkDeviceMemory mem_handle,
                                    uint8_t *local, VkDeviceSize offset,
                                    VkDeviceSize remaining, int upload,
                                    VkDeviceSize atom, vkb_memory *diag_mem, const char *why, bool *published, uint64_t map131)
{
    VkDeviceSize chunk_limit = VKB_AVF_COPY_LIMIT;
    if (atom > 1 && chunk_limit > atom)
        chunk_limit -= (chunk_limit % atom);
    const int pair68=upload&&remaining==4194304u&&why&&!strcmp(why,"Q68full")&&
                     (offset==0||offset==4194304u)&&chunk_limit==4194304u&&atom&&4096%atom==0;
    if(pair68)chunk_limit=2097152u;
    bool declined75=false;
    while (remaining) {
        uint32_t bytes = remaining > chunk_limit ? (uint32_t)chunk_limit : (uint32_t)remaining;
        vkb_call c;
        vkb_call_begin(&c, VKB_CMD_vkbAvfMemoryCopy, dev->obj.table);
        vkb_enc_u64(&c.e, dev->obj.remote);
        vkb_enc_u64(&c.e, (uint64_t)mem_handle);
        vkb_enc_u64(&c.e, offset);
        vkb_enc_u32(&c.e, bytes);
        const int enabled65=bytes>=512u*1024u&&q65bounds(offset,bytes)&&q65ready(&c);
        const bool exact_range = why && !strcmp(why,"VerifiedGpuWrittenRange");
        /* Prefer a per-map page history when staging buffers alternate.
         * Keep the existing full-screen group and older peer paths. */
        const bool grouped = exact_range && !offset && remaining == Q65_WINDOW && q75ready(&c);
        q65dict *dictionary=NULL;
        j131_request jkey={.dev=dev->obj.remote,.mem=(uint64_t)mem_handle,.off=offset,
                          .map=map131,.table=dev->obj.table,.n=bytes};
        q133_lease lease __attribute__((cleanup(q133_done)))={0};
        q133_lane*jstate=NULL;
        if(!upload&&!grouped&&published&&map131&&diag_mem&&diag_mem->ptr==local&&local&&
           diag_mem->avf_copy&&diag_mem->avf_gpu_writable&&diag_mem->avf_map_size&&
           atom&&4096%atom==0&&offset<=diag_mem->size&&bytes<=diag_mem->size-offset&&
           why&&(exact_range||!strcmp(why,"WaitSemaphores")))
            jstate=claim133(&c,&jkey,&lease);
        if(!jstate && exact_range && !upload && enabled65)
            dictionary=q65dict_for(&c);
        if(map130&&!upload&&!jstate)map130->flags|=(uint64_t)(lease.mode?lease.mode:1024u)<<40;
        uint64_t base65=q65base(dictionary,dev->obj.remote,(uint64_t)mem_handle);
        const size_t tag65=c.e.len;
        const int group75=dictionary&&!declined75&&diag_mem&&published&&offset==0&&remaining==Q65_WINDOW&&
          chunk_limit==Q65_MAX&&atom&&4096%atom==0&&q75ready(&c)&&!c.e.oom&&c.e.buf&&tag65==28;
        if(group75){bytes=Q65_WINDOW;memcpy(c.e.buf+24,&bytes,4);}
        uint8_t mode65=jstate?J131_MODE:group75?9:dictionary?8:(uint8_t)upload;
        vkb_enc_u8(&c.e,mode65);
        if(dictionary)vkb_enc_u64(&c.e,base65);
        if(jstate)vkb_enc_bytes(&c.e,&jkey,sizeof jkey);
        if(upload){
           vkb_enc_bytes(&c.e,local+(size_t)offset,bytes);
           if(enabled65&&!c.e.oom&&c.e.buf&&tag65==28&&c.e.len==tag65+1+bytes&&q65zero(c.e.buf+tag65+1,bytes)){
             c.e.buf[tag65]=mode65=7;c.e.len=tag65+1;
             if(pair68&&remaining==4194304u)
                (void)q68fold(c.e.buf,c.e.len,local+(size_t)offset+2097152u,offset,&bytes);
           }
        }
        PCtx *p83=scope83;
        if(p83&&upload&&mode65==1&&bytes>=524288){
          KEEP83({
           uint64_t start83=ticks83();
           p83->n++;
           if(p83->n==1&&!diag_mem&&!why&&!published&&bytes==remaining&&bytes<=1048576&&
              !c.e.oom&&!c.e.nfds&&c.e.buf&&c.e.len==29u+bytes&&tag65==28&&c.e.buf[28]==1&&
              p83->k.device==(uintptr_t)dev&&p83->k.handle==(uintptr_t)mem_handle&&
              atom&&!(4096%atom)){
             p83->k.lane=checklane83(&c,p83->lane);p83->k.off=offset;
             sample83(p83,c.e.buf+29,bytes,start83);
           }
          });
        }else p83=NULL;
        static LONG qa34_pulls;
        struct qa34_watch before = {0};
        VkDeviceSize lo = 0;
        DWORD page = 0;
        bool watch = !group75 && !upload && diag_mem && InterlockedIncrement(&qa34_pulls) <= 64;
        DWORD saved_error = GetLastError();
        bool valid_before = watch && qa34_watch_span(local, offset, bytes, &before, &lo, &page);
        if (watch) SetLastError(saved_error);
#ifdef VKB_QA46_PULL_TELEMETRY
        const uint64_t qbegin = qa46_pull_qpc();
#endif
        if (upload && !p83 && (mode65 == 1 || mode65 == 7) && !getenv("VKBRIDGE_SYNC")) {
            if (!vkb_call_exec_async(&c)) {
                q29("async copy fail off=%llu bytes=%u", (unsigned long long)offset, bytes);
                return vkb_device_lost("vkbAvfMemoryCopy");
            }
            remaining -= bytes;
            offset += bytes;
            continue;
        }
        Q79 download = { !upload && bytes>=65536 ? begin79() : 0, 0, 171, bytes, mode65, 0, 0, 0 };
        const int exec_ok = vkb_call_exec(&c);
        if (download.start && exec_ok) {
            download.reserved = (ULONG)c.d.len;
            end79(&download);
        }
#ifdef VKB_QA46_PULL_TELEMETRY
        const uint64_t qend = qa46_pull_qpc();
        if(qbegin&&qend>=qbegin&&exec_ok){
            static _Thread_local uint64_t start62,us62[2],kb62[2],n62[2];
            uint64_t now62=GetTickCount64();unsigned k62=!!upload;
            if(!start62)start62=now62;
            us62[k62]+=qend-qbegin;kb62[k62]+=bytes;n62[k62]++;
            if(now62-start62>=2000){
                LARGE_INTEGER fq;extern void q53_wait_log(const char*,...);
                if(QueryPerformanceFrequency(&fq)&&fq.QuadPart>0)
                 q53_wait_log("QA62_WIRE table=%u begin_ms=%llu end_ms=%llu read_k=%llu read_n=%llu read_ms=%llu up_k=%llu up_n=%llu up_ms=%llu",
                  dev->obj.table,start62,now62,kb62[0]>>10,n62[0],us62[0]*1000/fq.QuadPart,kb62[1]>>10,n62[1],us62[1]*1000/fq.QuadPart);
                start62=now62;us62[0]=us62[1]=kb62[0]=kb62[1]=n62[0]=n62[1]=0;
            }
        }
        const uint32_t qor = diag_mem ? __atomic_load_n(&diag_mem->qa34_origin, __ATOMIC_RELAXED) : 0;
        if (!upload && !exec_ok)
            qa46_pull_record(qbegin, qend, bytes, qor, why, 0);
#endif
        if (!exec_ok) { q29("copy RPC fail op=%u upload=%d off=%llu bytes=%u",VKB_CMD_vkbAvfMemoryCopy,upload,(unsigned long long)offset,bytes); return vkb_device_lost("vkbAvfMemoryCopy"); }
        VkResult result = (VkResult)vkb_dec_u32(&c.d);
        if(jstate&&(!owned133(&c,jstate)||c.d.err||!c.d.buf||c.d.pos!=4||c.d.nfds||c.d.len<4||
            (result!=VK_SUCCESS&&(c.d.len!=4||result>0)))){
            c.d.err=1;result=VK_ERROR_DEVICE_LOST;
        }
        if(group75&&result==VK_SUCCESS&&!c.d.err&&c.d.buf&&c.d.pos==4&&c.d.len==20&&
           q75retry(c.d.buf+4,16,base65)&&q65base(dictionary,dev->obj.remote,(uint64_t)mem_handle)==base65){
          /* Only the peer's explicit unchanged-sequence refusal permits one old-path restart. */
          c.d.pos=c.d.len;vkb_call_end(&c);declined75=true;
          extern void q53_wait_log(const char*,...);q53_wait_log("QA75_RETRY table=%u bytes=%u",dev->obj.table,bytes);
          continue;
        }
        if (result == VK_SUCCESS && !upload) {
            if(map130){map130->actual+=bytes;map130->wire+=c.d.len;map130->flags|=1ull<<(8+(mode65<=16?mode65:0));}
            unsigned skipped = 0;
            struct qa34_watch after = {0};
            VkDeviceSize after_lo = 0;
            DWORD after_page = 0;
            unsigned new_dirty = 0;
            bool valid = false;
            if (watch) {
                saved_error = GetLastError();
                valid = valid_before &&
                    qa34_watch_span(local, offset, bytes, &after, &after_lo, &after_page) &&
                    lo == after_lo && page == after_page;
                SetLastError(saved_error);
                if (valid) {
                    for (unsigned k = 0; k < QA34_WATCH_MAX; ++k) {
                        const uint64_t bit = UINT64_C(1) << (k % 64);
                        if ((after.bits[k/64] & bit) && !(before.bits[k/64] & bit))
                            ++new_dirty;
                    }
                }
            }
            if(jstate){
                const unsigned char*plain=q133_decode(&lease,&jkey,c.d.buf+4,c.d.len-4);
                if(map130)map130->flags|=(uint64_t)lease.mode<<40;
                if(!plain){c.d.err=1;result=VK_ERROR_DEVICE_LOST;}
                else{
                    vkb_dec raw=c.d;raw.buf=plain;raw.pos=0;raw.len=bytes;
                    result=qa35_publish_reply(&raw,local,offset,bytes,&skipped,1);
                    if(raw.err||raw.pos!=bytes)result=VK_ERROR_DEVICE_LOST;
                    c.d.pos=c.d.len;
                }
            }else if(group75){
                const uint8_t *decoded=!c.d.err&&c.d.buf&&c.d.pos==4&&c.d.len>=4?
                   q75decode(dictionary,dev->obj.remote,(uint64_t)mem_handle,base65,c.d.buf+4,c.d.len-4):NULL;
                if(!decoded){c.d.err=1;result=VK_ERROR_DEVICE_LOST;}
                else{
                  for(uint32_t pos=0;pos<Q65_WINDOW&&result==VK_SUCCESS;){
                    uint32_t piece=Q65_WINDOW-pos;if(piece>Q65_MAX)piece=Q65_MAX;
                    vkb_dec raw=c.d;raw.buf=decoded+pos;raw.pos=0;raw.len=piece;
                    result=qa35_publish_reply(&raw,local,pos,piece,&skipped,0);
                    if(raw.err||raw.pos!=piece)result=VK_ERROR_DEVICE_LOST;
                    pos+=piece;
                  }
                  c.d.pos=c.d.len;
                }
            }else if(dictionary){
                const uint8_t *decoded=(!c.d.err&&c.d.buf&&c.d.pos<=c.d.len)?
                    q65decode(dictionary,dev->obj.remote,(uint64_t)mem_handle,base65,offset,bytes,
                              c.d.buf+c.d.pos,c.d.len-c.d.pos):NULL;
                if(!decoded){
                    c.d.err=1;
                    result=VK_ERROR_DEVICE_LOST;
                }else{
                    vkb_dec raw=c.d;raw.buf=decoded;raw.pos=0;raw.len=bytes;
                    result=qa35_publish_reply(&raw,local,offset,bytes,&skipped,0);
                    if(raw.err||raw.pos!=bytes)result=VK_ERROR_DEVICE_LOST;
                    c.d.pos=c.d.len;
                }
            }else result=qa35_publish_reply(&c.d,local,offset,bytes,&skipped,0);
            if (published && (skipped || result != VK_SUCCESS)) *published = false;
            static LONG qa35_conflicts;
            if (watch || (skipped && InterlockedIncrement(&qa35_conflicts) <= 48)) {
                saved_error = GetLastError();
                const uint32_t origin = diag_mem ?
                    __atomic_load_n(&diag_mem->qa34_origin, __ATOMIC_RELAXED) : 0;
                q29("COH35 caller=%s off=%llu bytes=%u origin=0x%x valid=%u new_dirty=%u preserved_pages=%u result=%d",
                    why, (unsigned long long)offset, bytes, origin, (unsigned)valid,
                    new_dirty, skipped, (int)result);
                SetLastError(saved_error);
            }
        }
        if(result || c.d.err || c.d.pos!=c.d.len) q29("copy reply VkResult=%d upload=%d off=%llu bytes=%u err=%d pos=%zu len=%zu",result,upload,(unsigned long long)offset,bytes,c.d.err,(size_t)c.d.pos,(size_t)c.d.len); if (c.d.err || c.d.pos != c.d.len) result = VK_ERROR_DEVICE_LOST;
        if(result==VK_SUCCESS){
            static _Thread_local uint64_t beg65,sum65[6];
            const uint64_t now65=GetTickCount64();
            if((mode65==8&&bytes==4194304u)||group75){
              extern _Thread_local uint64_t q66pre,q66post;
              extern void q53_wait_log(const char*,...);
              uint64_t published66=qa46_pull_qpc();LARGE_INTEGER fq66;
              if(QueryPerformanceFrequency(&fq66))
               q53_wait_log("QA66_C table=%u off=%llu start=%llu pre=%llu post=%llu recv=%llu pub=%llu freq=%llu reply=%llu group=%d",
                 dev->obj.table,(unsigned long long)offset,qbegin,q66pre,q66post,qend,published66,(unsigned long long)fq66.QuadPart,(unsigned long long)c.d.len,group75);
            }
            unsigned k=upload?3:0;
            if(!beg65)beg65=now65;
            sum65[k]+=bytes;
            sum65[k+1]+=upload?(mode65==7?0:bytes):(c.d.len>=4?c.d.len-4:0);
            sum65[k+2]+=mode65>=7;
            if(now65-beg65>=2000){
              extern void q53_wait_log(const char*,...);
              q53_wait_log("QA65_IO begin_ms=%llu end_ms=%llu read=%llu wire_r=%llu delta=%llu up=%llu wire_u=%llu zero=%llu",
                         beg65,now65,sum65[0],sum65[1],sum65[2],sum65[3],sum65[4],sum65[5]);
              memset(sum65,0,sizeof sum65);beg65=now65;
            }
        }
        if(p83&&p83->staged&&p83->n==1){
         KEEP83({p83->ack=result==VK_SUCCESS&&!c.d.err&&c.d.len==4&&c.d.pos==4&&!c.d.nfds&&
                     p83->k.lane==checklane83(&c,p83->lane);});
        }
        vkb_call_end(&c);
#ifdef VKB_QA46_PULL_TELEMETRY
        if (!upload)
            qa46_pull_record(qbegin, qend, bytes, qor, why, result == VK_SUCCESS);
#endif
        if(!upload&&mode65==0&&bytes>=1048576)x82_read(dev,mem_handle,offset,bytes,(unsigned)result,!why?0:!strcmp(why,"WaitSemaphores")?1:!strcmp(why,"map")?2:!strcmp(why,"QueueWaitIdle")?3:!strcmp(why,"DeviceWaitIdle")?4:!strcmp(why,"WaitForFences")?5:!strcmp(why,"GetFenceStatus")?6:!strcmp(why,"VerifiedGpuWrittenRange")?7:9);
        if(!upload&&result==VK_SUCCESS){extern void q59_read(unsigned,int);q59_read(bytes,why&&!strcmp(why,"VerifiedGpuWrittenRange"));}
        if (result != VK_SUCCESS) return vkb_note_fail("vkbAvfMemoryCopy", result);
        remaining -= bytes;
        offset += bytes;
    }
    return VK_SUCCESS;
}


static VkResult win32_avf_copy_span(vkb_device *dev, VkDeviceMemory m, uint8_t *local,
                                    VkDeviceSize off, VkDeviceSize size, int upload,
                                    VkDeviceSize atom, vkb_memory *diag_mem, const char *why)
{
    return win32_avf_copy_span_proof(dev,m,local,off,size,upload,atom,diag_mem,why,NULL,0);
}

typedef struct vkb_coh_entry {
    vkb_device *dev;
    VkDeviceMemory handle;
    vkb_memory *mem;
    bool full_snapshot;
    uint64_t map83;
} vkb_coh_entry;

static CRITICAL_SECTION g_coh_cs;
static INIT_ONCE g_coh_once = INIT_ONCE_STATIC_INIT;
static vkb_coh_entry *g_coh_list;
static uint32_t g_coh_count;
static uint32_t g_coh_cap;

static VkResult coherent_pull_mapping(vkb_device *dev, VkDeviceMemory handle, vkb_memory *m, const char *why, bool *all, uint64_t mapid131);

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
#ifdef VKB_QA46_PULL_TELEMETRY
    qa46_pull_maybe_emit(); q47_emit();
#endif
        return VK_ERROR_DEVICE_LOST;
    }
    // Vulkan callers may map only after waiting for a GPU write. That
    // completed write could not have refreshed a mapping that did not exist.
    bool all=false;
    /* ZA: never read-touch fresh MEM_WRITE_WATCH pages to prove zero.
     * Virgin VirtualAlloc plus the checked never-published, no-dirty lease and exact server receipt. */
    int fresh=f107consume(dev,handle,mem);
    all=!!fresh;
    if (mem->avf_gpu_writable && !fresh && coherent_pull_mapping(dev, handle, mem, "map", &all,0) != VK_SUCCESS) {
        (q29("latch set func=%s",__func__),dev->avf_coherent_failed = 1);
        coh_unlock();
#ifdef VKB_QA46_PULL_TELEMETRY
    qa46_pull_maybe_emit(); q47_emit();
#endif
        return VK_ERROR_DEVICE_LOST;
    }
    for (uint32_t i = 0; i < g_coh_count; i++) {
        if (g_coh_list[i].dev == dev && g_coh_list[i].handle == handle) {
            g_coh_list[i].mem = mem;
            g_coh_list[i].full_snapshot = all;g_coh_list[i].map83=nextreg();
            coh_unlock();
#ifdef VKB_QA46_PULL_TELEMETRY
    qa46_pull_maybe_emit(); q47_emit();
#endif
            return VK_SUCCESS;
        }
    }
    if (g_coh_count == g_coh_cap) {
        uint32_t ncap = g_coh_cap ? g_coh_cap * 2 : 64;
        vkb_coh_entry *nl = realloc(g_coh_list, ncap * sizeof(*nl));
        if (!nl) {
            coh_unlock();
#ifdef VKB_QA46_PULL_TELEMETRY
    qa46_pull_maybe_emit(); q47_emit();
#endif
            return VK_ERROR_OUT_OF_HOST_MEMORY;
        }
        g_coh_list = nl;
        g_coh_cap = ncap;
    }
    g_coh_list[g_coh_count].dev = dev;
    g_coh_list[g_coh_count].handle = handle;
    g_coh_list[g_coh_count].mem = mem;
    g_coh_list[g_coh_count].full_snapshot = all;g_coh_list[g_coh_count].map83=nextreg();
    g_coh_count++;
    coh_unlock();
#ifdef VKB_QA46_PULL_TELEMETRY
    qa46_pull_maybe_emit(); q47_emit();
#endif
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

static VkResult coherent_pull_mapping(vkb_device *dev, VkDeviceMemory handle, vkb_memory *m, const char *why, bool *all, uint64_t mapid131)
{
    *all=true;
    VkDeviceSize atom = dev->pd ? dev->pd->props.limits.nonCoherentAtomSize : 64;
    if (!atom) atom = 64;
    VkDeviceSize first, end;
    coherent_mapped_span(m, atom, &first, &end);
    uint8_t *shadow = (uint8_t *)m->ptr;
    VkResult result = win32_avf_copy_span_proof(dev, handle, shadow, first, end - first, 0, atom, m, why, all,mapid131);
    if (result != VK_SUCCESS)
        return result;
    q47_line line;
    if(q47_snapshot(dev,handle,first,end-first,__atomic_load_n(&m->qa34_origin,__ATOMIC_RELAXED),why,&line))
        q47_stash(&line);
    /* Reset only copied clean spans in qa35_publish_reply. */
    return VK_SUCCESS;
}

#include "sg78.h"
extern int q78probe(void);
#include "etw79.h"
#ifdef QA79_CAPTURE
#define Q1555_CAPTURE 1
#endif
#include "client.inc"
static int flush78(q1478fifo *q,vkb_device *dev,VkDeviceMemory handle,uint8_t*base,uint64_t start,uint64_t limit,
                   void **addrs,size_t count){
 if(!addrs||count<2||count>Q78_SUM/Q78_STEP||start%Q78_WINDOW||!q78probe())return 0;
 q78list l={0};
 for(size_t i=0;i<count;i++){
  uintptr_t addr=(uintptr_t)addrs[i],lo=(uintptr_t)base;
  if(addr<lo||addr-lo<start||addr-lo-start>=Q78_WINDOW)return 0;
  uint32_t rel=(uint32_t)(addr-lo-start);
  if(l.count&&l.r[l.count-1].rel+l.r[l.count-1].size==rel)l.r[l.count-1].size+=Q78_STEP;
  else if(l.count<Q78_MAX)l.r[l.count++]=(q78range){rel,Q78_STEP};
  else return 0;
 }
 const uint32_t n=(uint32_t)count*Q78_STEP;
 if(!q78valid(&l,start,limit,n))return 0;
 if(q)return q1478append(q,handle,base,start,n,&l)?1:-1;
 vkb_call c;vkb_call_begin(&c,VKB_CMD_vkbAvfMemoryCopy,dev->obj.table);
 vkb_enc_u64(&c.e,dev->obj.remote);vkb_enc_u64(&c.e,(uint64_t)handle);
 vkb_enc_u64(&c.e,start);vkb_enc_u32(&c.e,n);vkb_enc_u8(&c.e,10);
 vkb_enc_bytes(&c.e,&l,4+8*l.count);
 for(uint32_t i=0;i<l.count;i++)vkb_enc_bytes(&c.e,base+start+l.r[i].rel,l.r[i].size);
 if(!getenv("VKBRIDGE_SYNC")) return vkb_call_exec_async(&c)?1:-1;
 if(!vkb_call_exec(&c))return -1;
 const int ok=!c.d.err&&!c.d.pos&&q78ack(c.d.buf,c.d.len,l.count);
 if(ok)c.d.pos=c.d.len;
 vkb_call_end(&c);
 return ok?1:-1;
}


static VkResult q1478mapping(q1478fifo*q,vkb_device *dev, VkDeviceMemory handle, vkb_memory *m)
{
    if (!m->avf_map_size) return VK_SUCCESS;
    VkDeviceSize atom = dev->pd ? dev->pd->props.limits.nonCoherentAtomSize : 64;
    if (!atom) atom = 64;
    uint8_t *base = (uint8_t *)m->ptr;
    SYSTEM_INFO system;
    GetSystemInfo(&system);
    const VkDeviceSize page = system.dwPageSize;
    if (!page || page%atom) q29("alignment page=%llu atom=%llu",page,atom); if (!page || page % atom) return vkb_device_lost("AVF coherent page alignment");
    VkDeviceSize mapped_first, end;
    coherent_mapped_span(m, atom, &mapped_first, &end);
    PVOID addrs[1024];
    for (VkDeviceSize start = m->avf_map_offset - m->avf_map_offset % page; start < end;) {
        const int pairable=page==4096&&m->avf_map_offset==0&&m->size>=Q65_WINDOW&&end>=Q65_WINDOW&&
                        (start==0||start==4194304u);
        const VkDeviceSize window=page*(pairable?1024u:512u);
        const VkDeviceSize old_edge=start+page*512u;
        const VkDeviceSize length=end-start<window?end-start:window;
        ULONG_PTR count=pairable?1024:512;
        DWORD gran = 0;
        UINT rc=GetWriteWatch(WRITE_WATCH_FLAG_RESET, base + (size_t)start, (SIZE_T)length,
                          addrs, &count, &gran); if(rc || gran!=page) q29("GetWriteWatch rc=%u win32=%lu off=%llu length=%llu gran=%lu page=%llu dirty=%llu",rc,GetLastError(),start,length,gran,page,(unsigned long long)count); if(rc || gran!=page)
            return vkb_device_lost("GetWriteWatch");
        start += length;
        if (!count) continue;
        if (count > 1) qsort(addrs, (size_t)count, sizeof(PVOID), ptr_cmp);
        if(!pairable&&page==Q78_STEP&&length==Q78_WINDOW&&start-length>=mapped_first&&start<=end){
            int r78=flush78(q,dev,handle,base,start-length,end,addrs,count);
            if(r78<0)return vkb_device_lost("AVF scatter flush");
            if(r78>0)continue;
        }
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
            const int full=pairable&&count==1024&&first+4194304u==last&&first==start-length&&last==start;
            if(!full&&first<old_edge&&last>old_edge){
                if(q1478span(q,dev,handle,base,first,old_edge-first,atom,NULL)!=VK_SUCCESS)
                    return VK_ERROR_DEVICE_LOST;
                first=old_edge;
            }
            if (q1478span(q,dev,handle,base,first,last-first,atom,full?"Q68full":NULL) != VK_SUCCESS)
                return VK_ERROR_DEVICE_LOST;
        }
    }
    return VK_SUCCESS;
}


#include "etw79.h"
static VkResult coherent_flush_mapping(vkb_device *dev,VkDeviceMemory h,vkb_memory *m){
 return q1478mapping(NULL,dev,h,m);
}
static VkResult q1478flush(vkb_device*dev,int submit2,uintptr_t queue83,q1545job*front)
{
 SP79(15,0);
    VkResult result = VK_SUCCESS;
    coh_lock();
    if (dev->avf_coherent_failed) {
        coh_unlock();
        return VK_ERROR_DEVICE_LOST;
    }
    /* When front==NULL and async uploads are enabled, use async win32_avf_copy_span (batched before sync vkQueueSubmit2). */
    q1478fifo fifo={.dev=dev,.lane=(submit2 && (front || getenv("VKBRIDGE_SYNC")))?q1478lane():NULL};
    q1478fifo*q=fifo.lane?&fifo:NULL;
    if(front){
        static uint64_t serial1545; /* process-wide coherent lock */
        if(!q||!q1545lane(q->lane)||serial1545==UINT64_MAX||front->checked||front->cookie){
            coh_unlock();return VK_ERROR_INITIALIZATION_FAILED;
        }
        front->cookie=++serial1545;q->front=front;
    }
    PCtx diag83={0};PCtx*prev83=scope83;scope83=NULL;int use83=0;
    KEEP83({
     static int armed83; if(!span79.start){armed83=1;clear83();lim=(__typeof__(lim)){0};}
     else if(armed83&&queue83&&q&&!lim.halt&&dwm83()&&!prev83&&GetTickCount64()>=180000){
       LARGE_INTEGER hz;if(QueryPerformanceFrequency(&hz)){
        diag83.hz=hz.QuadPart;diag83.k.device=(uintptr_t)dev;diag83.k.queue=queue83;
        diag83.lane=q->lane;use83=1;
       }
     }
    });
    if(q){
      q->stream=q1542lane(q->lane);
      for(unsigned k=0;k<Q1542_MAXCOUNT;k++)vkb_enc_init(q->req+k);
    }
    for (uint32_t i = 0; i < g_coh_count; i++) {
        if (g_coh_list[i].dev == dev) {
            if(use83){
             vkb_coh_entry*ce=g_coh_list+i;
             if(ce->mem&&ce->mem->ptr&&!ce->mem->avf_map_offset&&ce->mem->avf_map_size==ce->mem->size){
               diag83.k.gen=ce->map83;diag83.k.handle=(uintptr_t)ce->handle;
               diag83.end=ce->mem->size;scope83=&diag83;
             }
            }
            result = q1478mapping(q,dev, g_coh_list[i].handle, g_coh_list[i].mem);
            scope83=NULL;
            if (result != VK_SUCCESS) break;
        }
    }
    if(q){
        if(result==VK_SUCCESS&&!q1478drain(q))result=VK_ERROR_DEVICE_LOST;
        if(result!=VK_SUCCESS&&q->failure<0)result=q->failure;
        for(unsigned k=0;k<Q1542_MAXCOUNT;k++)vkb_enc_free(q->req+k);
    }
    if (result != VK_SUCCESS)
        (q29("latch set func=%s",__func__),dev->avf_coherent_failed = 1);
    scope83=prev83;
    int emit83=finish83(&diag83,use83&&result==VK_SUCCESS);
    coh_unlock();
    if(emit83)KEEP83({send83(&diag83.row);});
    return result;
}

VkResult vkb_avf_coherent_flush_all(vkb_device*d){return q1478flush(d,0,0,NULL);}
VkResult q1478_submit2_flush(vkb_device*d,uintptr_t q){return q1478flush(d,1,q,NULL);}
VkResult q1545_submit2_flush(vkb_device*d,uintptr_t q,q1545job*j){return q1478flush(d,1,q,j);}
void vkb_avf_coherent_flush_one(vkb_device *dev, VkDeviceMemory handle, vkb_memory *m)
{
    coh_lock();
    if (!dev->avf_coherent_failed && coherent_flush_mapping(dev, handle, m) != VK_SUCCESS)
        (q29("latch set func=%s",__func__),dev->avf_coherent_failed = 1);
    coh_unlock();
}

VkResult q1390_full_idle_reconcile_reason(vkb_device *dev, const char *why, bool *complete)
{
    *complete=true;
    coh_lock();
    for (uint32_t i = 0; !dev->avf_coherent_failed && i < g_coh_count; i++) {
        vkb_coh_entry *e = &g_coh_list[i];
        if (e->dev != dev || !e->mem || !e->mem->avf_map_size || !e->mem->avf_gpu_writable)
            continue;
        vkb_memory *m = e->mem;
        // A completion can cover only part of the work already submitted.
        // Refresh the mapping again at the next completion even with no new submit.
        bool all=false;
        ptr130 seen;ptr130*active=NULL;
        VkResult phase=coherent_flush_mapping(dev,e->handle,m);
        if(phase==VK_SUCCESS){
            if(watch130&&!map130&&why&&!strcmp(why,"WaitSemaphores")){
                seen=(ptr130){.map=e->map83,.bytes=m->avf_map_size,.reason=1};
                seen.shape=shape130(dev,e->handle,m,&seen.gen);
                seen.baseline=!!(e->full_snapshot&&seen.map&&(seen.shape&16u)&&m->size<=(64ull<<20));
                active=&seen;map130=active;
            }
            /* Under the submit and coherent-map locks, at the verified
             * completion frontier. Reconcile all unknown writers, including
             * externally shared image/alias records, never just one CB. */
            phase=coherent_pull_mapping(dev,e->handle,m,why,&all,e->map83);
            if(active)end130(active,all,phase);
        }
        if(phase!=VK_SUCCESS){
            (q29("latch set func=%s",__func__),dev->avf_coherent_failed = 1);
        }
        e->full_snapshot=all;
        if(!all)*complete=false;
    }
    VkResult result = dev->avf_coherent_failed ? VK_ERROR_DEVICE_LOST : VK_SUCCESS;
    coh_unlock();
#ifdef VKB_QA46_PULL_TELEMETRY
    qa46_pull_maybe_emit(); q47_emit();
#endif
    return result;
}



VkResult vkb_avf_coherent_invalidate_all(vkb_device *dev,const char *why)
{
    bool ignored;return q1390_full_idle_reconcile_reason(dev,why,&ignored);
}
VkResult q1390_full_idle_reconcile(vkb_device *dev,bool *complete)
{
    return q1390_full_idle_reconcile_reason(dev,"DeviceWaitIdle",complete);
}
#include "gpu_write_ledger.h"
extern int w61_memory_generation(vkb_device*,VkDeviceMemory,uint64_t*,uint64_t*);

/* QA1380 component seam, not enabled by a legacy wait. The caller owns the
 * ledger lock and generation proof. It must not issue new GPU writers while
 * this publication owns the lock; missing writer/alias/wait proof must decline.
 *
 * Return 1 = handled (+ VkResult), 0 = use old wait contract; -1 = publication
 * raced a dirty CPU alias and bytes cannot safely be claimed visible here.
 * A normal Vulkan success must not be returned automatically in the -1 case.
 * See q1380_plan_for for retained in-flight ranges and page-alias fallback.
 */
int vkb_qa1380_apply_verified(vkb_device *dev, VkDeviceMemory h, uint64_t generation,
                              q1380_state *ledger, const q1380_completion *proof,
                              bool proven_capture, bool snapshot, VkResult *r)
{
    if (!dev || !h || !ledger || !proof || !r) return 0;
    coh_lock();
    if (dev->avf_coherent_failed) {
        *r=VK_ERROR_DEVICE_LOST;coh_unlock();return 1;
    }
    vkb_memory *m=NULL;
    uint64_t map_id=0;
    for (uint32_t i=0;i<g_coh_count;i++)
        if (g_coh_list[i].dev==dev && g_coh_list[i].handle==h) {
            m=g_coh_list[i].mem;
            map_id=g_coh_list[i].map83;
            break;
        }
    if (!m || !m->ptr || !m->avf_copy || m->shared || m->placed || m->avf_import_share ||
        m->avf_keyed_local || m->avf_keyed_shared || m->avf_alloc_flags) {
        q54_fail=5;coh_unlock();return 0;
    }
    SYSTEM_INFO sys;GetSystemInfo(&sys);
    VkDeviceSize atom=dev->pd?dev->pd->props.limits.nonCoherentAtomSize:64;
    if (!atom) atom=64;
    q1380_plan plan=q1380_plan_for(ledger,proof,generation,m->size,m->avf_map_offset,m->avf_map_size,
                                     sys.dwPageSize,atom,proven_capture,snapshot);
    if (plan.mode==Q1380_STOCK) {q54_fail=plan.decline;coh_unlock();return 0;}

    for (size_t i=0;i<plan.count;i++) {
        q1380_span p=plan.spans[i];
        for(size_t j=0;j<ledger->count;j++){
            q1380_pending a=ledger->w[j];
            if(a.mem_generation==generation&&q1380_covered(a,proof)&&q1380_intersection(a.range,p))q60_src|=a.source;
        }
        for (uint64_t off=p.lo;off<p.hi;) {
            uint32_t bytes=p.hi-off>VKB_AVF_COPY_LIMIT?VKB_AVF_COPY_LIMIT:(uint32_t)(p.hi-off);
            struct qa34_watch dirty={0};
            VkDeviceSize base=0;DWORD page=0;
            if (!qa34_watch_span(m->ptr,off,bytes,&dirty,&base,&page)) {q54_fail=10;
                coh_unlock();return 0;
            }
            for (size_t j=0;j<ARRAYSIZE(dirty.bits);j++) {
                if (dirty.bits[j]) {q54_fail=11;coh_unlock();return 0;}
            }
            off+=bytes;
        }
    }
    /* No global CPU flush in precise read path: retain unrelated CPU dirties
     * for stock pre-submit upload, and let COH35 preserve any late aliases. */
    bool published=true;
    for (size_t i=0;i<plan.count;i++) {
        q1380_span p=plan.spans[i];
        for(size_t j=0;j<ledger->count;j++){
            q1380_pending a=ledger->w[j];
            if(a.mem_generation==generation&&q1380_covered(a,proof)&&q1380_intersection(a.range,p))q60_src|=a.source;
        }
        *r=win32_avf_copy_span_proof(dev,h,m->ptr,p.lo,p.hi-p.lo,0,atom,m,
                                    "VerifiedGpuWrittenRange",&published,map_id);
        if (*r!=VK_SUCCESS) {
            dev->avf_coherent_failed=1;coh_unlock();return 1;
        }
        if (!published) {q54_fail=12;coh_unlock();return -1;}
    }
    if (!q1380_commit(ledger,&plan,published)) {q54_fail=13;coh_unlock();return -1;}
    *r=VK_SUCCESS;coh_unlock();return 1;
}


/* Called under q1390 submit lock: no newly certified or opaque wire submit can
 * enter while phased GPU range publication is running. Existing pending writes
 * are still checked for overlap by the range planner. */
int q1390_publish_exact_all(vkb_device *dev,q1380_state *journal,const q1380_completion *proof,VkResult *r)
{
    int handled=1;
    coh_lock();
    uint64_t active_gens[256];
    uint32_t n_active=0;
    int gens_complete=1;
    for(uint32_t i=0;i<g_coh_count;i++){
        vkb_coh_entry *e=g_coh_list+i;
        vkb_memory*m=e->mem;
        if(e->dev!=dev||!m||!m->avf_map_size||!m->avf_gpu_writable)continue;
        uint64_t gen=0,size=0;
        if(!e->full_snapshot||!dev->pd||m->client_type>=dev->pd->client_mem.memoryTypeCount||
           !(dev->pd->client_mem.memoryTypes[m->client_type].propertyFlags&VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)||
           !w61_memory_generation(dev,e->handle,&gen,&size)||size!=m->size){
            q54_fail=!e->full_snapshot?2:(!dev->pd||m->client_type>=dev->pd->client_mem.memoryTypeCount||
              !(dev->pd->client_mem.memoryTypes[m->client_type].propertyFlags&VK_MEMORY_PROPERTY_HOST_COHERENT_BIT))?3:4;
            q54_extra=(unsigned)(m->size>>20);handled=0;break;
        }
        if(n_active<256)active_gens[n_active++]=gen; else gens_complete=0;
        handled=vkb_qa1380_apply_verified(dev,e->handle,gen,journal,proof,true,true,r);
        if(handled!=1||*r!=VK_SUCCESS){q54_extra=(unsigned)(m->size>>20);break;}
    }
    /* Retire completed known writes whose allocation is no longer in the live
     * mapped gpu-writable set (freed, unmapped, or upload-only). Without this,
     * journal->w[] leaks to Q1380_MAX_WRITES (256) and triggers 20-30s storms
     * of full-heap vkbAvfMemoryCopy readbacks. Re-mapping later enters with
     * full_snapshot=false and performs a full reconcile on first wait. */
    if(handled==1&&*r==VK_SUCCESS&&gens_complete&&!journal->overflow&&journal->count){
        size_t out=0;
        for(size_t j=0;j<journal->count;j++){
            q1380_pending w=journal->w[j];
            if(!w.unknown&&w.mem_generation&&q1380_covered(w,proof)){
                int in_coh=0;
                for(uint32_t k=0;k<n_active;k++)if(active_gens[k]==w.mem_generation){in_coh=1;break;}
                if(!in_coh)continue;
            }
            journal->w[out++]=w;
        }
        if(out!=journal->count){journal->count=out;q1380_changed(journal);}
    }
    coh_unlock();return handled;
}

/* ============================================================================
 * Cross-process KMT external memory (VK_KHR_external_memory_win32)
 * ============================================================================ */

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkGetMemoryWin32HandleKHR(
    VkDevice device, const VkMemoryGetWin32HandleInfoKHR *pGetWin32HandleInfo, HANDLE *pHandle)
{
    if(pGetWin32HandleInfo)f107block(vkb_dev(device),pGetWin32HandleInfo->memory);
    if (!pGetWin32HandleInfo || !pHandle) return VK_ERROR_INITIALIZATION_FAILED;
    *pHandle = NULL;
    // A bridge share ID cannot be duplicated or closed as a Windows NT handle.
    if (pGetWin32HandleInfo->handleType != VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_KMT_BIT)
        return VK_ERROR_INVALID_EXTERNAL_HANDLE;
    vkb_device *dev = vkb_dev(device);
    vkb_memory *m = vkb_map_get(&dev->memories, (uint64_t)pGetWin32HandleInfo->memory);
    if (!m) return VK_ERROR_INVALID_EXTERNAL_HANDLE;
    qr_runtime_mem_opaque(dev,pGetWin32HandleInfo->memory);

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
        x82_export(dev,pGetWin32HandleInfo->memory,kmt_h);
        *pHandle = (HANDLE)(uintptr_t)kmt_h;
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

#ifdef _WIN64
_Static_assert(sizeof(win32_keyed_acquire) == 32, "D3DKMT keyed mutex acquire layout");
#endif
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

