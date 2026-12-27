/*
 * Copyright 2026 Turing Software LLC
 * SPDX-License-Identifier: MIT
 *
 * DXGI DDI handlers and base function table installer.
 *
 * MSDN: DXGI_DDI_BASE_FUNCTIONS / DXGI1_2_DDI_BASE_FUNCTIONS /
 * DXGI1_3_DDI_BASE_FUNCTIONS вЂ” function pointer signatures and the
 * IS_DXGI*_BASE_FUNCTIONS tier-detection macros live in d3d10umddi.h
 * and dxgiddi.h.
 */

#include "triton.h"
#include "triton_log.h"
#include "tritonDxgi.h"
#include "tritonPresent.h"
#include "npt_env.h"
#include "tritonPresentTiming.h"
#include "npt_shared_texture.h"   /* host format of a primary */

#include <dxgiddi.h>
#define QA79_IMPL
#include "etw79.h"


#include "tritonBlitShaders.h"
#include "qa145-samples.h"
#include "uavf-dxgi-blt-rotate-contract.h"
#include "uavf-dxgi-blt-rotate-ps.h"

_Static_assert(DXGI_DDI_MODE_ROTATION_UNSPECIFIED==0 &&
               DXGI_DDI_MODE_ROTATION_IDENTITY==1 &&
               DXGI_DDI_MODE_ROTATION_ROTATE90==2 &&
               DXGI_DDI_MODE_ROTATION_ROTATE180==3 &&
               DXGI_DDI_MODE_ROTATION_ROTATE270==4, "DXGI DDI rotation ABI");
struct uavf_blt_constants { FLOAT box[4]; UINT turn; UINT reserved[3]; };
_Static_assert(sizeof(struct uavf_blt_constants)==32, "PS CB ABI");

#ifdef VGPU_DXVK_INPROC
void vgpuQa46DdiBegin(unsigned present1);
void vgpuQa46DdiEnd(unsigned called, HRESULT hr);
ULONGLONG vgpuQa46Now(void);
void vgpuQa46WaitBeginEnd(ULONGLONG start_tick);
void vgpuFbPresent(PTRITON_DEVICE pD, PTRITON_RESOURCE src, const RECT *rects, UINT nrects); /* vgpu_triton_backend.c */
void vgpuFbPresentMode(PTRITON_DEVICE pD, PTRITON_RESOURCE src, const RECT *rects, UINT nrects, UINT rotation_hint, UINT dxgi61, struct qa145_times *timing);
void vgpuPollRetainedSlot1554(PTRITON_DEVICE pD);
void vgpuFbFrameBegin(PTRITON_DEVICE pD); /* vgpu_triton_backend.c */
D3DKMT_HANDLE vgpuBltSource(PTRITON_DEVICE pD, PTRITON_RESOURCE src, BOOL *pAsync);
BOOL vgpuBlobScanout(void);
void vgpuPresentStats(UINT flags, BOOL windowed, const LARGE_INTEGER *t0, const LARGE_INTEGER *t1);
void vgpuPresentTailStats(BOOL windowed, const LARGE_INTEGER *t1, const LARGE_INTEGER *t2, const LARGE_INTEGER *t3);
#endif

/* Lazily create the GPU-done fence (rationale: the present-fence block in
 * triton.h).  Caller holds presentLock.  Returns TRUE if fencing is
 * available; FALSE => unfenced (bare-Flush) present. */
static BOOL
tritonPresentEnsureFenceLocked(PTRITON_DEVICE pD)
{
   if (pD->presentFenceReady)    return TRUE;
   if (pD->presentFenceDisabled) return FALSE;
   pD->presentFenceDisabled = TRUE;   /* pessimistic; cleared only on full success */

   if (!pD->pDev1 || !pD->pCtx1) return FALSE;

   ID3D11Device5 *pDev5 = NULL;
   if (FAILED(ID3D11Device1_QueryInterface(pD->pDev1, &IID_ID3D11Device5,
                                           (void **)&pDev5)) || !pDev5) {
      TR_LOG("present-fence: no ID3D11Device5; unfenced present");
      return FALSE;
   }
   ID3D11DeviceContext4 *pCtx4 = NULL;
   if (FAILED(ID3D11DeviceContext1_QueryInterface(pD->pCtx1, &IID_ID3D11DeviceContext4,
                                                  (void **)&pCtx4)) || !pCtx4) {
      ID3D11Device5_Release(pDev5);
      TR_LOG("present-fence: no ID3D11DeviceContext4; unfenced present");
      return FALSE;
   }
   ID3D11Fence *pFence = NULL;
   HRESULT hr = ID3D11Device5_CreateFence(pDev5, 0, D3D11_FENCE_FLAG_NONE,
                                          &IID_ID3D11Fence, (void **)&pFence);
   ID3D11Device5_Release(pDev5);
   if (FAILED(hr) || !pFence) {
      ID3D11DeviceContext4_Release(pCtx4);
      TR_LOG("present-fence: CreateFence 0x%08lx; unfenced present", (unsigned long)hr);
      return FALSE;
   }
   pD->pCtx4                = pCtx4;
   pD->pPresentFence        = pFence;
   pD->presentFenceValue    = 0;
   pD->presentFenceDisabled = FALSE;
   pD->presentFenceReady    = TRUE;
   TR_LOG("present-fence: armed (async GPU-gated flips)");
   return TRUE;
}

#ifdef VGPU_DXVK_INPROC
/* vgpu_triton_backend.c (asynchronous blt presents); caller holds presentLock */
BOOL
vgpuPresentEnsureFence(PTRITON_DEVICE pD)
{
   return tritonPresentEnsureFenceLocked(pD);
}
#endif

/* Pop a reusable auto-reset event for one GPU-done wait (caller holds
 * presentLock).  Every concurrent waiter takes its own event, for the reason
 * given with the pool in triton.h.  The KMD signals it (via npt_event's
 * waiter) at GPU completion; WaitForSingleObject on it blocks the present
 * thread. */
static HANDLE
tritonPresentPopEvent(PTRITON_DEVICE pD)
{
   /* A still-armed event must not be reused before its registration fired:
    * the old registration would wake a NEWER frame's wait early (the
    * black-frame bug).  Retirement is not judged by
    * ID3D11Fence_GetCompletedValue: that reads a periodically-published
    * feedback copy that lags real completion, so the pop would create (and,
    * once the pool fills, leak) a fresh event almost every frame. */
   for (UINT i = 0; i < pD->presentEventPoolCount; i++) {
      HANDLE h = pD->presentEventPool[i];
      /* Reusable when no registration is outstanding (nothing can signal it
       * spuriously), or when the outstanding one has already fired -- the
       * WaitForSingleObject below both tests AND drains that signal. */
      if (!pD->presentEventPoolArmed[i] ||
          WaitForSingleObject(h, 0) == WAIT_OBJECT_0) {
         UINT last = --pD->presentEventPoolCount;
         pD->presentEventPool[i] = pD->presentEventPool[last];
         pD->presentEventPoolArmed[i] = pD->presentEventPoolArmed[last];
         return h;
      }
   }
   return CreateEventW(NULL, /*bManualReset*/ FALSE, /*bInitial*/ FALSE, NULL);
}

/* Discard a signal left on a pooled event by an earlier registration.
 * Events return to the pool with a SetEventOnCompletion registration still
 * outstanding (a wait normally exits on GetCompletedValue before the event
 * fires), and that registration signals the pooled handle later.  Draining
 * before every arm makes a subsequent wake mean this frame's completion
 * rather than a previous one's. */
static BOOL
tritonPresentDrainEvent(HANDLE hEvt)
{
   return hEvt && WaitForSingleObject(hEvt, 0) == WAIT_OBJECT_0;
}

/* Return an event after use (caller holds presentLock).  armed: a
 * SetEventOnCompletion registration is still outstanding on this event, so
 * on pool overflow it must be leaked rather than closed вЂ” the fence could
 * otherwise later signal a recycled handle value. */
static void
tritonPresentPushEvent(PTRITON_DEVICE pD, HANDLE hEvt, BOOL armed)
{
   if (!hEvt)
      return;
   if (pD->presentEventPoolCount < TRITON_PRESENT_EVENT_POOL) {
      pD->presentEventPoolArmed[pD->presentEventPoolCount] = armed;
      pD->presentEventPool[pD->presentEventPoolCount++] = hEvt;
   } else if (!armed) {
      CloseHandle(hEvt);
   } else {
      static LONG leakN;
      LONG n = InterlockedIncrement(&leakN);
      if (n == 1 || (n & 255) == 0)
         TR_LOG("present-fence: event pool overflow on armed event #%ld (leaking)", n);
   }
}

/* Take/drop presentLock where the caller tolerates it not existing yet: the
 * critical sections are created on the CreateDevice success path, and before
 * that there is no second thread on this device to serialise against. */
static void
tritonPresentLock(PTRITON_DEVICE pD)
{
   if (pD->presentLockInit)
      EnterCriticalSection(&pD->presentLock);
}

static void
tritonPresentUnlock(PTRITON_DEVICE pD)
{
   if (pD->presentLockInit)
      LeaveCriticalSection(&pD->presentLock);
}

/* ---- present stage timing (NPT_DEBUG=present_timing) ------------------
 *
 * The four D3D11 stages: the Signal+Flush ring submits, the fence arm (a
 * synchronous ring round-trip plus a D3DKMTEscape), the GPU-completion wait,
 * and the flip callback into dxgkrnl.  The clock and the enable are shared
 * with the D3D12 path in tritonPresentTiming.h.
 *
 * Microseconds are accumulated as integers with Interlocked adds because the
 * wait stage runs UNLOCKED and concurrent present threads (DWM has several)
 * would otherwise race a double.  Reporting is amortised over
 * TRITON_PT_REPORT presents so the OutputDebugString cost cannot itself
 * become the thing being measured. */
#define TRITON_PT_REPORT 120

static struct {
   LONG64 n, already, sig_us, arm_us, wait_us, cb_us, wait_max_us;
} g_pt;

static void
triton_pt_account(double sig, double arm, double wait, BOOL already)
{
   if (!NPT_DEBUG(PRESENT_TIMING))
      return;
   InterlockedAdd64(&g_pt.sig_us,  (LONG64)sig);
   InterlockedAdd64(&g_pt.arm_us,  (LONG64)arm);
   InterlockedAdd64(&g_pt.wait_us, (LONG64)wait);
   if (already)
      InterlockedIncrement64(&g_pt.already);
   triton_pt_max(&g_pt.wait_max_us, (LONG64)wait);
   LONG64 n = InterlockedIncrement64(&g_pt.n);
   if (n % TRITON_PT_REPORT == 0) {
      LONG64 sigT  = InterlockedExchange64(&g_pt.sig_us, 0);
      LONG64 armT  = InterlockedExchange64(&g_pt.arm_us, 0);
      LONG64 waitT = InterlockedExchange64(&g_pt.wait_us, 0);
      LONG64 cbT   = InterlockedExchange64(&g_pt.cb_us, 0);
      LONG64 alr   = InterlockedExchange64(&g_pt.already, 0);
      LONG64 wmax  = InterlockedExchange64(&g_pt.wait_max_us, 0);
      TR_LOG("PT n=%lld avg_us sig=%lld arm=%lld wait=%lld cb=%lld total=%lld "
             "wait_max=%lld nowait=%lld/%d",
             n, sigT / TRITON_PT_REPORT, armT / TRITON_PT_REPORT,
             waitT / TRITON_PT_REPORT, cbT / TRITON_PT_REPORT,
             (sigT + armT + waitT + cbT) / TRITON_PT_REPORT,
             wmax, alr, TRITON_PT_REPORT);
   }
}

/* Flush the frame; when `arm` is set, also signal the present fence and arm
 * the GPU-completion event (whose transport arm is what submits the KMD's
 * flip-gate token); when `wait` is additionally set, block until the GPU
 * retires the marker before returning.  The flush is unconditional: the DXGI
 * DDI requires a present to submit all partially built command buffers, and
 * this is the only place the present path submits them.
 *
 * arm=TRUE  wait=FALSE   scanout primaries (pPrimaryDesc resources).  Per
 *   the MMIO-flip contract, ordering render->scanout is enforced KMD-side:
 *   DxgkDdiPresent peeks the newest token as the flip's render dependency
 *   and VioGpuVidPN withholds the scanout -- and the vsync address report
 *   that would retire the flip -- until it retires.  The present thread
 *   never waits for its own frame, only for the run-ahead bound (see
 *   TRITON_PRESENT_MAX_AHEAD); frames-in-flight is otherwise DXGI's job
 *   (it blocks the APPLICATION once MaximumFrameLatency presents are
 *   outstanding), which is what lets CPU frame N+1 overlap GPU frame N.
 *
 * arm=TRUE  wait=TRUE    DWM-composited surfaces (everything without
 *   pPrimaryDesc).  The consumer is dwm.exe sampling a shared texture from
 *   another process; the frame-ready signal is pfnPresentCb itself and no
 *   scanout-side gate can order that handoff, so the producer must not
 *   report the frame until the GPU finished it.
 *
 * arm=FALSE              presentation blts: the pixels travel in the DMA
 *   buffer's transfer commands, not in a fenced GPU render.
 *
 * The fence protocol and immediate-context use run under presentLock; the
 * long GPU wait runs unlocked on the thread's own pooled event and fence
 * reference, so concurrent present threads overlap their waits. */

/* NPT_PRESENT_GATE_TRACE=<ms>: explicit init -- the NPT_DEBUG/NPT_PERF
 * macros read npt_env directly, and a process that has not initialised
 * the env yet would silently trace nothing. */
static int
tritonGateTraceMs(void)
{
   npt_env_init();
   return (int)npt_env.present_gate_trace_ms;
}

static HRESULT
uavfPresentWaitForGpu1554(PTRITON_DEVICE pD, BOOL probe, struct qa145_gate *q)
{
 SP79(2,0);
   ID3D11Fence *fence = NULL;
   UINT64 value = 0;
   HRESULT hr = E_FAIL;

   if (q) q->begin = qa145_qpc();
   tritonPresentLock(pD);
   if (q) q->locked = qa145_qpc();
   if (tritonPresentEnsureFenceLocked(pD)) {
      value = ++pD->presentFenceValue;
      const ULONGLONG qSignal = q ? qa145_qpc() : 0;
      hr = ID3D11DeviceContext4_Signal(pD->pCtx4, pD->pPresentFence, value);
      if (q) q->signal = qa145_ticks(qSignal, qa145_qpc());
      if (SUCCEEDED(hr)) {
         fence = pD->pPresentFence;
         ID3D11Fence_AddRef(fence);
         const ULONGLONG qFlush = q ? qa145_qpc() : 0;
         ID3D11DeviceContext1_Flush(pD->pCtx1);
         if (q) q->flush = qa145_ticks(qFlush, qa145_qpc());
      }
   }
   tritonPresentUnlock(pD);
   if (!fence)
      return hr;

   const ULONGLONG start = GetTickCount64();
#ifdef VGPU_DXVK_INPROC
   if (probe) {
      SP79(97,0);
      const ULONGLONG qProbe = q ? qa145_qpc() : 0;
      vgpuPollRetainedSlot1554(pD);
      if (q) q->probe = qa145_ticks(qProbe, qa145_qpc());
   }
#else
   (void)probe;
#endif
   UINT64 completed = 0;
   ULONGLONG elapsedMs = 0;
   HRESULT removedHr = S_OK;
   const char *reason = NULL;
   {
      const ULONGLONG qCounter = q ? qa145_qpc() : 0;
      completed = ID3D11Fence_GetCompletedValue(fence);
      if (q) {
         const ULONGLONG dt = qa145_ticks(qCounter, qa145_qpc());
         ++q->polls;
         q->counter += dt;
         if (dt > q->counter_max) q->counter_max = dt;
      }
      removedHr = ID3D11Device1_GetDeviceRemovedReason(pD->pDev1);
      hr = removedHr;
      if (FAILED(removedHr)) {
         reason = "device_removed";
      } else if (completed < value) {
         /* Bounded event wait (2000ms) instead of infinite NULL wait so DWM
          * can never deadlock on device loss or background surface pause,
          * while still avoiding the 0.5-1ms vkGetSemaphoreCounterValue storm. */
         static __thread HANDLE tlsFenceEvent = NULL;
         if (!tlsFenceEvent) {
            tlsFenceEvent = CreateEventW(NULL, TRUE, FALSE, NULL);
         }
         if (tlsFenceEvent) {
            ResetEvent(tlsFenceEvent);
            hr = ID3D11Fence_SetEventOnCompletion(fence, value, tlsFenceEvent);
            if (SUCCEEDED(hr)) {
               static int is_dwm_wait = -1;
               if (is_dwm_wait < 0) {
                  WCHAR ex[MAX_PATH];
                  DWORD n = GetModuleFileNameW(NULL, ex, MAX_PATH);
                  is_dwm_wait = (n >= 7 && !_wcsicmp(ex + n - 7, L"dwm.exe")) ? 1 : 0;
               }
               const DWORD maxWaitMs = is_dwm_wait ? 2500u : 30000u;
               DWORD waitedMs = 0;
               DWORD wr = WAIT_TIMEOUT;
               while (waitedMs < maxWaitMs) {
                  const DWORD step = (maxWaitMs - waitedMs > 2000u) ? 2000u : (maxWaitMs - waitedMs);
                  wr = WaitForSingleObject(tlsFenceEvent, step);
                  if (wr != WAIT_TIMEOUT) break;
                  waitedMs += step;
                  completed = ID3D11Fence_GetCompletedValue(fence);
                  if (completed >= value) { wr = WAIT_OBJECT_0; break; }
                  if (FAILED(ID3D11Device1_GetDeviceRemovedReason(pD->pDev1))) break;
               }
               if (wr == WAIT_OBJECT_0) {
                  completed = value;
               } else if (wr == WAIT_TIMEOUT) {
                  completed = ID3D11Fence_GetCompletedValue(fence);
                  if (completed < value) {
                     /* Do NOT return DXGI_ERROR_WAS_STILL_DRAWING from sync Present:
                      * d3d11.dll treats it as fatal and immediately calls D3D11: Removing Device! */
                     TR_LOG("uavf: GPU fence wait slow value=%llu completed=%llu waited_ms=%lu (continuing)",
                            value, completed, (unsigned long)waitedMs);
                     hr = S_OK;
                  }
               } else {
                  hr = E_FAIL;
                  reason = "wait_object_failed";
               }
            } else {
               reason = "set_event_failed";
            }
         } else {
            hr = E_OUTOFMEMORY;
            reason = "create_event_failed";
         }
         removedHr = ID3D11Device1_GetDeviceRemovedReason(pD->pDev1);
         if (FAILED(removedHr)) {
            hr = removedHr;
            reason = "device_removed";
         }
      }
      elapsedMs = GetTickCount64() - start;
   }
   ID3D11Fence_Release(fence);
   if (q) q->done = qa145_qpc();
   if (FAILED(hr)) {
      static LONG failures;
      const LONG n = InterlockedIncrement(&failures);
      if (n <= 8 || (n & 255) == 0)
         TR_LOG("uavf: GPU fence did not complete value=%llu completed=%llu elapsed_ms=%llu reason=%s removed_hr=0x%08lx",
                value, completed, elapsedMs, reason, (unsigned long)removedHr);
   } else if (value <= 4) {
      TR_LOG("uavf: GPU fence ok value=%llu elapsed_ms=%llu", value, elapsedMs);
   }
   return hr;
}

static HRESULT
uavfPresentWaitForGpu(PTRITON_DEVICE pD)
{
   return uavfPresentWaitForGpu1554(pD, FALSE, NULL);
}

/* Submit the flip/blit to dxgkrnl under kmCtxLock: DWM's present threads
 * all share pD->hKMContext, and only one thread may drive an HCONTEXT at a
 * time (see kmCtxLock in triton.h). */
static LONG qa28_primary_cb_returns;

static HRESULT
tritonPresentSubmitCb(PTRITON_DEVICE pD, DXGIDDICB_PRESENT *cb)
{
 SP79(3,0);
   if (!pD->presentLockInit)
      return pD->pfnPresentCb(pD->hRTDevice.handle, cb);
   const double t0 = TRITON_PT_NOW();
   EnterCriticalSection(&pD->kmCtxLock);
   HRESULT hr = pD->pfnPresentCb(pD->hRTDevice.handle, cb);
   LeaveCriticalSection(&pD->kmCtxLock);
   if (NPT_DEBUG(PRESENT_TIMING))
      InterlockedAdd64(&g_pt.cb_us, (LONG64)(TRITON_PT_NOW() - t0));
   return hr;
}

/* The D3D11 runtime queues the Destroy* DDI of every object the app
 * releases until the driver calls pfnPerformAmortizedProcessingCb, as a
 * driver does when it submits a command buffer; Triton submits at
 * present.  Without the call the queue drains only at an app Flush or the
 * runtime's own backlog limit, and RotateResourceIdentities recreates
 * every released view of a back buffer on each flip.  The callback
 * re-enters the Destroy* DDIs on this thread, so no Triton lock may be
 * held. */
static void
tritonPresentAmortize(PTRITON_DEVICE pD)
{
   if (pD->pUMCallbacks && pD->pUMCallbacks->pfnPerformAmortizedProcessingCb)
      pD->pUMCallbacks->pfnPerformAmortizedProcessingCb(pD->hRTCoreLayer);
}

#ifdef VGPU_DXVK_INPROC
static void
uavf173_log_present(int fn, PTRITON_RESOURCE src, PTRITON_RESOURCE dst, UINT flags)
{
   static volatile LONG cnt;
   LONG n = InterlockedIncrement(&cnt);
   if (n > 32) return;
   char exe[MAX_PATH] = "?";
   GetModuleFileNameA(NULL, exe, sizeof(exe));
   const char *base = strrchr(exe, '\\');
   char line[384];
   int len = _snprintf_s(line, sizeof(line), _TRUNCATE,
      "[%llu pid=%lu %s] P%d #%ld flags=0x%x(blt=%u,flip=%u) src=%ux%u fmt=%u sh=%d comp=%d km=0x%x dst=%d dRes=%d dSh=%d dKm=0x%x\r\n",
      (unsigned long long)GetTickCount64(), (unsigned long)GetCurrentProcessId(),
      base ? base + 1 : exe, fn, n, flags, (flags & 1u), ((flags >> 1) & 1u),
      src ? src->Width : 0, src ? src->Height : 0, src ? (UINT)src->Format : 0,
      src ? (int)src->IsShared : 0, (src && src->pPresentCompanion) ? 1 : 0,
      src ? (UINT)src->hKMAllocation : 0,
      dst ? 1 : 0, (dst && dst->pResource) ? 1 : 0,
      dst ? (int)dst->IsShared : 0, dst ? (UINT)dst->hKMAllocation : 0);
   if (len <= 0) return;
   HANDLE h = CreateFileA("C:\\Windows\\Temp\\uavf_present173.log", FILE_APPEND_DATA,
                          FILE_SHARE_READ | FILE_SHARE_WRITE, NULL, OPEN_ALWAYS,
                          FILE_ATTRIBUTE_NORMAL, NULL);
   if (h != INVALID_HANDLE_VALUE) {
      DWORD wr;
      WriteFile(h, line, (DWORD)len, &wr, NULL);
      CloseHandle(h);
   }
}
#endif

static HRESULT APIENTRY
tritonDxgiPresent(DXGI_DDI_ARG_PRESENT *pArgs)
{
 SP79(4,0);
   if (!pArgs) return E_INVALIDARG;

   /* The DXGI DDI uses UINT_PTR handles whose runtime value is the same
    * pDrvPrivate pointer the D3D11 DDI installs, cast to integer. */
   PTRITON_DEVICE   pD  = (PTRITON_DEVICE)(uintptr_t)pArgs->hDevice;
   PTRITON_RESOURCE src = (PTRITON_RESOURCE)(uintptr_t)pArgs->hSurfaceToPresent;
   PTRITON_RESOURCE dst = (PTRITON_RESOURCE)(uintptr_t)pArgs->hDstResource;

   if (!pD || !src) return E_INVALIDARG;
   /* Pin the device for the whole present (see presentInFlight in triton.h). */
#ifdef VGPU_DXVK_INPROC
   vgpuQa46DdiBegin(0);
   struct qa145_times f={0};
#endif
   InterlockedIncrement(&pD->presentInFlight);
   /* Windowed flip-model devices never created a primary, so the kernel
    * context may not exist yet; create it here or the present is lost. */
   if (!pD->hKMContext)
      tritonPresentEnsureKernelContext(pD);
   if (!pD->hKMContext || !pD->pfnPresentCb || !src->hKMAllocation) {
      /* Presents must not be dropped silently in steady state; a burst
       * here means a device lost its kernel context or an allocation-less
       * surface is being presented. */
      static LONG dropCount;
      LONG n = InterlockedIncrement(&dropCount);
      if (n == 1 || (n & 1023) == 0)
         TR_LOG("Present dropped #%ld (kmalloc=0x%x %ux%u)",
                n, src->hKMAllocation, src->Width, src->Height);
      InterlockedDecrement(&pD->presentInFlight);
#ifdef VGPU_DXVK_INPROC
      vgpuQa46DdiEnd(0, S_OK);
#endif
      return S_OK;
   }
   /* Nothing host-side flushes the producing context on present: the
    * scanout / DWM samples the dmabuf directly, so an unflushed frame
    * would sit in the host D3D command buffer indefinitely and the
    * consumer would composite stale or initial-zero contents.  Flush and
    * arm the GPU-completion fence; scanout primaries return without
    * waiting for the frame (the KMD gates the flip on the token this arm
    * submits), composited surfaces block until the GPU finishes (DWM's
    * sampling cannot be ordered any other way).  See
    * tritonPresentFlushAndGate. */
   /* vgpu: a primary's companion only matters for blob scanout; the framebuffer copy reads
    * pResource directly */
   if (src->pPresentCompanion && (!src->IsPresentable || vgpuBlobScanout())) {
      tritonPresentLock(pD);
      tritonResourceSyncPresentCompanion(pD, src);
      tritonPresentUnlock(pD);
   }
   D3DKMT_HANDLE vgpuSrc = 0;
#ifdef VGPU_DXVK_INPROC
   LARGE_INTEGER vgpuT0, vgpuT1;
   QueryPerformanceCounter(&vgpuT0);
#endif
#ifdef VGPU_DXVK_INPROC
   /* vgpu: a windowed blt present is copied out by vgpuBltSource, whose
    * staging Map already waits for the GPU (the copy is queued behind the
    * frame), so arming + waiting on the present fence here only adds the
    * fence-event latency (~25-35 ms per frame measured with Fusion). */
   BOOL vgpuBltDone = FALSE;
   if (!src->IsPresentable)
      uavf173_log_present(0, src, dst, pArgs->Flags.Value);
   if (!src->IsPresentable && pArgs->Flags.Blt) {
      if (dst) {
         BOOL vgpuAsync = FALSE;
         tritonPresentLock(pD);
         vgpuSrc = vgpuBltSource(pD, src, &vgpuAsync);
         tritonPresentUnlock(pD);
         vgpuBltDone = TRUE;
      }
      /* vgpuBltSource's Map(READ) already waited for GPU completion of the frame
       * and copy; skip the redundant 2nd fence Signal+Wait when vgpuSrc succeeded. */
      HRESULT completion = vgpuSrc
         ? ID3D11Device1_GetDeviceRemovedReason(pD->pDev1)
         : uavfPresentWaitForGpu(pD);
      if (FAILED(completion)) {
         InterlockedDecrement(&pD->presentInFlight);
#ifdef VGPU_DXVK_INPROC
         vgpuQa46DdiEnd(0, completion);
#endif
         return completion;
      }
   } else
#endif
   {
#ifdef VGPU_DXVK_INPROC
      if (src->IsPresentable) {
         static LONG primaries;
         if (InterlockedIncrement(&primaries) <= 24)
            TR_LOG("uavf: primary Present %ux%u fmt=%u kmalloc=0x%x flags=0x%x",
                   src->Width, src->Height, (UINT)src->Format, src->hKMAllocation, pArgs->Flags.Value);
         vgpuFbFrameBegin(pD);
         /* Async GPU-pipelined Direct AHB present: flush D3D11 immediate context
          * onto the shared Vulkan queue without stalling CPU on Frame N's GPU
          * completion. uavf_avf_direct_present paces on Frame N-3's slot fence
          * and SurfaceFlinger's release_cond so CPU/GPU overlap with 0 drops. */
         HRESULT removedHr = ID3D11Device1_GetDeviceRemovedReason(pD->pDev1);
         if (FAILED(removedHr)) {
            InterlockedDecrement(&pD->presentInFlight);
            vgpuQa46DdiEnd(0, removedHr);
            return removedHr;
         }
         tritonPresentLock(pD);
         ID3D11DeviceContext1_Flush(pD->pCtx1);
         tritonPresentUnlock(pD);
      } else
#endif
      {
#ifdef VGPU_DXVK_INPROC
         const ULONGLONG qaStart = vgpuQa46Now();
         struct qa145_gate *gate = qa145_prepare_gate(&f, src->IsPresentable);
#else
         struct qa145_gate *gate = NULL;
#endif
         HRESULT completion = uavfPresentWaitForGpu1554(pD, FALSE, gate);
#ifdef VGPU_DXVK_INPROC
         vgpuQa46WaitBeginEnd(qaStart);
#endif
         if (FAILED(completion)) {
            InterlockedDecrement(&pD->presentInFlight);
#ifdef VGPU_DXVK_INPROC
            vgpuQa46DdiEnd(0, completion);
#endif
            return completion;
         }
      }
   }
#ifdef VGPU_DXVK_INPROC
   QueryPerformanceCounter(&vgpuT1);
   vgpuPresentStats(pArgs->Flags.Value, !src->IsPresentable, &vgpuT0, &vgpuT1);
#endif
#ifdef VGPU_DXVK_INPROC
   {
      static LONG logged;
      if (!src->IsPresentable && InterlockedIncrement(&logged) <= 12)
         TR_LOG("vgpu: windowed present flags=0x%x src=%ux%u fmt=%u kmalloc=0x%x dst=%p dstRes=%p dstFmt=%u %ux%u",
                pArgs->Flags.Value, src->Width, src->Height, (UINT)src->Format, src->hKMAllocation, (void *)dst,
                dst ? (void *)dst->pResource : NULL, dst ? (UINT)dst->Format : 0,
                dst ? dst->Width : 0, dst ? dst->Height : 0);
   }
   /* vgpu: hand the finished frame to the KMD's 2D framebuffer (see
    * vgpuFbPresent): dma-buf scanout of the primary does not reach the host
    * display on every host. */
   LARGE_INTEGER vgpuT2, vgpuT3;
   QueryPerformanceCounter(&vgpuT2);
   if (src->IsPresentable) {
      tritonPresentLock(pD);
      vgpuFbPresentMode(pD, src, NULL, 0, DXGI_DDI_MODE_ROTATION_UNSPECIFIED,0,&f);
      tritonPresentUnlock(pD);
      qa145_report(&f,0,DXGI_DDI_MODE_ROTATION_UNSPECIFIED);
   } else {
      /* windowed: the KMD blts into DWM's (coherent) redirection surface with
       * a virgl copy, which cannot read Venus memory -- give it a coherent
       * source filled on the CPU instead */
      (void)vgpuBltDone; /* blt source handled before the gate */
   }
#endif

   /* DXGIDDICB_PRESENT (MSDN):
    *   hSrcAllocation  the rendered back buffer to present (a flip-primary
    *                   KM allocation in source-0).
    *   hDstAllocation  the blit destination, or 0 for a flip-style present.
    *   hContext        the device's kernel context that retires the present.
    *   pDXGIContext    runtime cookie threaded through unchanged. */
   DXGIDDICB_PRESENT cb;
   memset(&cb, 0, sizeof(cb));
   cb.hSrcAllocation = vgpuSrc ? vgpuSrc : src->hKMAllocation;
   cb.hDstAllocation = dst ? dst->hKMAllocation : 0;
#ifdef VGPU_DXVK_INPROC
   { static LONG n; if (pArgs->Flags.Blt && InterlockedIncrement(&n) <= 6) TR_LOG("vgpu: blt present src=0x%x (vgpu 0x%x) dst=0x%x", cb.hSrcAllocation, vgpuSrc, cb.hDstAllocation); }
#endif
   cb.pDXGIContext   = pArgs->pDXGIContext;
   cb.hContext       = pD->hKMContext;
#ifdef VGPU_DXVK_INPROC
   QueryPerformanceCounter(&vgpuT3);
#endif
   HRESULT hr = tritonPresentSubmitCb(pD, &cb);
   if (src->IsPresentable) {
      const LONG n = InterlockedIncrement(&qa28_primary_cb_returns);
      if (n <= 8)
         TR_LOG("QA28 primary Present callback #%ld src=%ux%u hr=0x%08lx",
                n, src->Width, src->Height, hr);
   }
   if (FAILED(hr)) {
      static LONG failures;
      const LONG n = InterlockedIncrement(&failures);
      if (n <= 8 || (n & 255) == 0)
         TR_LOG("uavf: present callback failed hr=0x%08lx src=0x%x dst=0x%x flags=0x%x",
                hr, cb.hSrcAllocation, cb.hDstAllocation, pArgs->Flags.Value);
   }
#ifdef VGPU_DXVK_INPROC
   {
      LARGE_INTEGER vgpuT4;
      QueryPerformanceCounter(&vgpuT4);
      vgpuPresentTailStats(!src->IsPresentable, &vgpuT2, &vgpuT3, &vgpuT4);
   }
#endif
   InterlockedDecrement(&pD->presentInFlight);
#ifdef VGPU_DXVK_INPROC
   vgpuQa46DdiEnd(1, hr);
#endif
   return hr;
}

static HRESULT APIENTRY
tritonDxgiGetGammaCaps(DXGI_DDI_ARG_GET_GAMMA_CONTROL_CAPS *pArgs)
{
   if (!pArgs || !pArgs->pGammaCapabilities) return E_INVALIDARG;
   /* Identity gamma: no scale/offset support and no control points, so the
    * runtime does not attempt gamma programming on this adapter. */
   DXGI_GAMMA_CONTROL_CAPABILITIES *c = pArgs->pGammaCapabilities;
   c->ScaleAndOffsetSupported = FALSE;
   c->MaxConvertedValue       = 1.0f;
   c->MinConvertedValue       = 0.0f;
   c->NumGammaControlPoints   = 0;
   return S_OK;
}

static HRESULT APIENTRY
tritonDxgiSetDisplayMode(DXGI_DDI_ARG_SETDISPLAYMODE *pArgs)
{
   if (!pArgs)
      return E_INVALIDARG;

   /* Hand the new primary to dxgkrnl.  Without this callback the
    * kernel never adopts the resource's allocation as the VidPn
    * source's primary, and every subsequent flip present completes
    * as a no-op without reaching the display miniport. */
   PTRITON_DEVICE   pD = (PTRITON_DEVICE)(uintptr_t)pArgs->hDevice;
   PTRITON_RESOURCE r  = (PTRITON_RESOURCE)(uintptr_t)pArgs->hResource;
   if (!pD || !r)
      return E_INVALIDARG;
   if (!r->hKMAllocation || !pD->KTCallbacks.pfnSetDisplayModeCb)
      return E_INVALIDARG;

   D3DDDICB_SETDISPLAYMODE cb;
   memset(&cb, 0, sizeof(cb));
   cb.hPrimaryAllocation = r->hKMAllocation;
   return pD->KTCallbacks.pfnSetDisplayModeCb(pD->hRTDevice.handle, &cb);
}

static HRESULT APIENTRY
tritonDxgiSetResourcePriority(DXGI_DDI_ARG_SETRESOURCEPRIORITY *pArgs)
{
   (void)pArgs;
   /* Priority is advisory; the KMD WDDM scheduler is free to ignore it. */
   return S_OK;
}

static HRESULT APIENTRY
tritonDxgiQueryResourceResidency(DXGI_DDI_ARG_QUERYRESOURCERESIDENCY *pArgs)
{
   if (!pArgs || !pArgs->pStatus) return E_INVALIDARG;
   /* All allocations report FULLY_RESIDENT: there is no eviction tracking on
    * the UMD side. */
   for (UINT i = 0; i < pArgs->Resources; i++)
      pArgs->pStatus[i] = DXGI_DDI_RESIDENCY_FULLY_RESIDENT;
   return S_OK;
}

static HRESULT APIENTRY
tritonDxgiRotateResourceIdentities(DXGI_DDI_ARG_ROTATE_RESOURCE_IDENTITIES *pArgs)
{
   if (!pArgs)
      return E_INVALIDARG;
   PTRITON_DEVICE pD = (PTRITON_DEVICE)(uintptr_t)pArgs->hDevice;
   const UINT n = pArgs->Resources;
   UINT i;
   if (!pD || n <= 1 || !pArgs->pResources)
      return S_OK;

   for (i = 0; i < n; ++i) {
      PTRITON_RESOURCE r = (PTRITON_RESOURCE)(uintptr_t)pArgs->pResources[i];
      if (!r || !r->pResource) {
         TR_LOG("RotateResourceIdentities: buffer %u has no backing; "
                "flip chain left unrotated", i);
         return S_OK;
      }
   }

   /* Record the rotation-set size for the present pacing depth (see
    * TRITON_PRESENT_MAX_AHEAD in triton.h) -- but only for PRESENTABLE
    * chains.  A device rotates several chains (the runtime also rotates
    * composited windowed chains, and DWM rotates one per output on its one
    * device); pacing governs only the KMD-gated scanout chain, which is
    * exactly the set whose members carry pPrimaryDesc.  Composited presents
    * take the full GPU wait and never consult this. */
   {
      PTRITON_RESOURCE r0 = (PTRITON_RESOURCE)(uintptr_t)pArgs->pResources[0];
      if (r0->IsPresentable && pD->lastFlipChainLength != n) {
         TR_LOG("RotateResourceIdentities: presentable flip chain length %u (%ux%u)",
                n, r0->Width, r0->Height);
         pD->lastFlipChainLength = n;
      }
   }

   /* Flip-model back buffers (windowed shared textures AND scanout
    * primaries) are DISTINCT host textures, each with its own blob-
    * backed KM allocation that consumers have imported.  Left-rotate
    * the backing tuples (resource[i] adopts resource[i+1]'s storage;
    * MSDN: "0 <= 1, 1 <= 2, etc."), keeping (host texture, present
    * companion, allocation, import rig) together so present tokens keep naming the storage
    * that was actually rendered. */
   {
      PTRITON_RESOURCE r0 = (PTRITON_RESOURCE)(uintptr_t)pArgs->pResources[0];
      ID3D11Resource *tmpRes    = r0->pResource;
      ID3D11Resource *tmpComp   = r0->pPresentCompanion;
      D3DKMT_HANDLE   tmpAlloc  = r0->hKMAllocation;
      HANDLE          tmpAllocR = r0->hKMAllocResource;
      BOOL            tmpShared = r0->IsShared;
      D3DKMT_HANDLE   tmpImpA   = r0->hImportAlloc;
      D3DKMT_HANDLE   tmpImpR   = r0->hImportResKmt;
      for (i = 0; i + 1 < n; ++i) {
         PTRITON_RESOURCE a = (PTRITON_RESOURCE)(uintptr_t)pArgs->pResources[i];
         PTRITON_RESOURCE b = (PTRITON_RESOURCE)(uintptr_t)pArgs->pResources[i + 1];
         a->pResource     = b->pResource;
         a->pPresentCompanion = b->pPresentCompanion;
         a->hKMAllocation = b->hKMAllocation;
         a->hKMAllocResource = b->hKMAllocResource;
         a->IsShared      = b->IsShared;
         a->hImportAlloc  = b->hImportAlloc;
         a->hImportResKmt = b->hImportResKmt;
      }
      {
         PTRITON_RESOURCE last =
            (PTRITON_RESOURCE)(uintptr_t)pArgs->pResources[n - 1];
         last->pResource     = tmpRes;
         last->pPresentCompanion = tmpComp;
         last->hKMAllocation = tmpAlloc;
         last->hKMAllocResource = tmpAllocR;
         last->IsShared      = tmpShared;
         last->hImportAlloc  = tmpImpA;
         last->hImportResKmt = tmpImpR;
      }
   }

   /* Host views wrapping these resources still target the pre-rotation
    * textures; rebuild them in place. */
   for (i = 0; i < n; ++i)
      tritonResourceRecreateViews(pD,
         (PTRITON_RESOURCE)(uintptr_t)pArgs->pResources[i]);

   /* Have the runtime replay current bindings through the DDI so the
    * host context picks up the recreated views ("the driver might be
    * required to reapply currently bound views" вЂ” MSDN). */
   {
      const D3D11DDI_CORELAYER_DEVICECALLBACKS *cb = pD->pUMCallbacks;
      if (cb) {
         if (cb->pfnStateVsSrvCb)
            cb->pfnStateVsSrvCb(pD->hRTCoreLayer, 0,
                                D3D11_COMMONSHADER_INPUT_RESOURCE_SLOT_COUNT);
         if (cb->pfnStateGsSrvCb)
            cb->pfnStateGsSrvCb(pD->hRTCoreLayer, 0,
                                D3D11_COMMONSHADER_INPUT_RESOURCE_SLOT_COUNT);
         if (cb->pfnStatePsSrvCb)
            cb->pfnStatePsSrvCb(pD->hRTCoreLayer, 0,
                                D3D11_COMMONSHADER_INPUT_RESOURCE_SLOT_COUNT);
         if (cb->pfnStateHsSrvCb)
            cb->pfnStateHsSrvCb(pD->hRTCoreLayer, 0,
                                D3D11_COMMONSHADER_INPUT_RESOURCE_SLOT_COUNT);
         if (cb->pfnStateDsSrvCb)
            cb->pfnStateDsSrvCb(pD->hRTCoreLayer, 0,
                                D3D11_COMMONSHADER_INPUT_RESOURCE_SLOT_COUNT);
         if (cb->pfnStateCsSrvCb)
            cb->pfnStateCsSrvCb(pD->hRTCoreLayer, 0,
                                D3D11_COMMONSHADER_INPUT_RESOURCE_SLOT_COUNT);
         if (cb->pfnStateCsUavCb)
            cb->pfnStateCsUavCb(pD->hRTCoreLayer, 0,
                                pD->uIfVersion >= D3D11_1_DDI_INTERFACE_VERSION
                                   ? D3D11_1_UAV_SLOT_COUNT
                                   : D3D11_PS_CS_UAV_REGISTER_COUNT);
         if (cb->pfnStateOmRenderTargetsCb)
            cb->pfnStateOmRenderTargetsCb(pD->hRTCoreLayer);
      }
   }
   return S_OK;
}

/* Lazily create the stretch/convert blit objects (see the pBlit* block in
 * triton.h).  Caller holds presentLock.  A failed init latches
 * blitInitFailed so it is attempted once; partially created objects are
 * released by DestroyDevice. */
static BOOL
tritonBlitEnsureLocked(PTRITON_DEVICE pD)
{
   if (pD->pBlitVS && pD->pBlitPS && pD->pBlitSampler && pD->pBlitCB)
      return TRUE;
   if (pD->blitInitFailed)
      return FALSE;
   pD->blitInitFailed = TRUE;

   HRESULT hr = ID3D11Device1_CreateVertexShader(pD->pDev1,
                                                 g_tritonBlitVS,
                                                 sizeof(g_tritonBlitVS),
                                                 NULL, &pD->pBlitVS);
   if (FAILED(hr) || !pD->pBlitVS) {
      TR_LOG("blit: CreateVertexShader failed 0x%08lx", hr);
      return FALSE;
   }
   hr = ID3D11Device1_CreatePixelShader(pD->pDev1,
                                        g_uavfBltRotatePS,
                                        sizeof(g_uavfBltRotatePS),
                                        NULL, &pD->pBlitPS);
   if (FAILED(hr) || !pD->pBlitPS) {
      TR_LOG("blit: CreatePixelShader failed 0x%08lx", hr);
      return FALSE;
   }
   D3D11_SAMPLER_DESC sd;
   memset(&sd, 0, sizeof(sd));
   sd.Filter   = D3D11_FILTER_MIN_MAG_MIP_LINEAR;
   sd.AddressU = D3D11_TEXTURE_ADDRESS_CLAMP;
   sd.AddressV = D3D11_TEXTURE_ADDRESS_CLAMP;
   sd.AddressW = D3D11_TEXTURE_ADDRESS_CLAMP;
   sd.MaxLOD   = D3D11_FLOAT32_MAX;
   hr = ID3D11Device1_CreateSamplerState(pD->pDev1, &sd, &pD->pBlitSampler);
   if (FAILED(hr) || !pD->pBlitSampler) {
      TR_LOG("blit: CreateSamplerState failed 0x%08lx", hr);
      return FALSE;
   }
   D3D11_BUFFER_DESC bd;
   memset(&bd, 0, sizeof(bd));
   bd.ByteWidth = sizeof(struct uavf_blt_constants);
   bd.Usage     = D3D11_USAGE_DEFAULT;
   bd.BindFlags = D3D11_BIND_CONSTANT_BUFFER;
   hr = ID3D11Device1_CreateBuffer(pD->pDev1, &bd, NULL, &pD->pBlitCB);
   if (FAILED(hr) || !pD->pBlitCB) {
      TR_LOG("blit: CreateBuffer(cb) failed 0x%08lx", hr);
      return FALSE;
   }
   pD->blitInitFailed = FALSE;
   TR_LOG("blit: stretch/convert pipeline created");
   return TRUE;
}

/* BltDXGI gamma rules (DXGI_DDI_BASE_FUNCTIONS): sRGB content copied to a
 * non-sRGB destination stays unchanged, and a float source written to an
 * integer destination gets gamma encoded.  The blit samples through an SRV
 * in the source's own format, which decodes sRGB to linear, so both cases
 * come down to writing through the destination's sRGB twin.  Returns
 * DXGI_FORMAT_UNKNOWN when the destination's own format is right. */
static DXGI_FORMAT
tritonBltEncodeFormat(DXGI_FORMAT srcHost, DXGI_FORMAT dstHost)
{
   BOOL decoded = FALSE, isFloat = FALSE;
   switch (srcHost) {
   case DXGI_FORMAT_R8G8B8A8_UNORM_SRGB:
   case DXGI_FORMAT_B8G8R8A8_UNORM_SRGB:
   case DXGI_FORMAT_B8G8R8X8_UNORM_SRGB:
      decoded = TRUE;
      break;
   case DXGI_FORMAT_R16G16B16A16_FLOAT:
   case DXGI_FORMAT_R32G32B32A32_FLOAT:
   case DXGI_FORMAT_R11G11B10_FLOAT:
      isFloat = TRUE;
      break;
   default:
      break;
   }
   if (!decoded && !isFloat)
      return DXGI_FORMAT_UNKNOWN;
   switch (dstHost) {
   case DXGI_FORMAT_R8G8B8A8_UNORM: return DXGI_FORMAT_R8G8B8A8_UNORM_SRGB;
   case DXGI_FORMAT_B8G8R8A8_UNORM: return DXGI_FORMAT_B8G8R8A8_UNORM_SRGB;
   case DXGI_FORMAT_B8G8R8X8_UNORM: return DXGI_FORMAT_B8G8R8X8_UNORM_SRGB;
   default:                         return DXGI_FORMAT_UNKNOWN;
   }
}

/* The format a resource's host texture was created with: primaries take the
 * shared-texture host format (sRGB stripped), see tritonCreateResource. */
static DXGI_FORMAT
tritonBltHostFormat(const TRITON_RESOURCE *r)
{
   return r->IsPresentable
      ? (DXGI_FORMAT)npt_shared_texture_host_format(r->Format) : r->Format;
}

/* GPU stretch/convert blit: draw the source box into the dst rect through a
 * fullscreen triangle.  CopySubresourceRegion cannot stretch, and the host
 * D3D stack silently copies ZEROS across format families -- the runtime's
 * blt-model exclusive-fullscreen present (R8G8B8A8 back buffer ->
 * B8G8R8A8 primary, Convert|Stretch) therefore left the primary
 * zero-filled and the display scanned out pure black.
 *
 * Pipeline state is driven directly on the shared immediate context under
 * presentLock; afterwards every touched binding is dirtied through the
 * runtime's pfnState*Cb callbacks so the runtime replays the app's state
 * through the ordinary DDI before its next draw (the same mechanism
 * RotateResourceIdentities uses above).  Predication is deliberately left
 * alone: there is no dirty callback for it, and a present-path blt under
 * active predication does not occur in practice. */
static HRESULT
tritonDxgiBltStretch(PTRITON_DEVICE pD,
                     PTRITON_RESOURCE dst, UINT DstSubresource,
                     UINT DstLeft, UINT DstTop, UINT DstRight, UINT DstBottom,
                     PTRITON_RESOURCE src, UINT SrcSubresource,
                     const D3D11_BOX *box, UINT turn)
{
   ID3D11ShaderResourceView *srv = NULL;
   ID3D11RenderTargetView   *rtv = NULL;
   HRESULT hr;

   const UINT srcMips  = src->MipLevels ? src->MipLevels : 1;
   const UINT srcMip   = SrcSubresource % srcMips;
   const UINT srcSlice = SrcSubresource / srcMips;
   const UINT dstMips  = dst->MipLevels ? dst->MipLevels : 1;
   const UINT dstMip   = DstSubresource % dstMips;
   const UINT dstSlice = DstSubresource / dstMips;

   /* Subresource 0 (every present blt): NULL view descs, so the views
    * inherit the host texture's real format -- primaries are created with
    * a host-normalised format that can differ from dst->Format. */
   if (SrcSubresource == 0) {
      hr = ID3D11Device1_CreateShaderResourceView(pD->pDev1, src->pResource,
                                                  NULL, &srv);
   } else {
      D3D11_SHADER_RESOURCE_VIEW_DESC sdc;
      memset(&sdc, 0, sizeof(sdc));
      sdc.Format = tritonBltHostFormat(src);
      if (src->ArraySize > 1) {
         sdc.ViewDimension = D3D11_SRV_DIMENSION_TEXTURE2DARRAY;
         sdc.Texture2DArray.MostDetailedMip  = srcMip;
         sdc.Texture2DArray.MipLevels        = 1;
         sdc.Texture2DArray.FirstArraySlice  = srcSlice;
         sdc.Texture2DArray.ArraySize        = 1;
      } else {
         sdc.ViewDimension = D3D11_SRV_DIMENSION_TEXTURE2D;
         sdc.Texture2D.MostDetailedMip = srcMip;
         sdc.Texture2D.MipLevels       = 1;
      }
      hr = ID3D11Device1_CreateShaderResourceView(pD->pDev1, src->pResource,
                                                  &sdc, &srv);
   }
   if (FAILED(hr) || !srv) {
      static LONG svN;
      LONG n = InterlockedIncrement(&svN);
      if (n == 1 || (n & 255) == 0)
         TR_LOG("blit: CreateShaderResourceView failed 0x%08lx #%ld (fmt=%d bind=0x%x)",
                hr, n, (int)src->Format, src->BindFlags);
      return FAILED(hr) ? hr : E_FAIL;
   }

   const DXGI_FORMAT dstHost = tritonBltHostFormat(dst);
   /* An sRGB view of a UNORM texture needs the mutable-format storage the
    * shared and presentable textures are created with. */
   const DXGI_FORMAT encodeFmt = (dst->IsShared || dst->IsPresentable)
      ? tritonBltEncodeFormat(tritonBltHostFormat(src), dstHost)
      : DXGI_FORMAT_UNKNOWN;
   if (DstSubresource == 0 && encodeFmt == DXGI_FORMAT_UNKNOWN) {
      hr = ID3D11Device1_CreateRenderTargetView(pD->pDev1, dst->pResource,
                                                NULL, &rtv);
   } else {
      D3D11_RENDER_TARGET_VIEW_DESC rdc;
      memset(&rdc, 0, sizeof(rdc));
      rdc.Format = encodeFmt != DXGI_FORMAT_UNKNOWN ? encodeFmt : dstHost;
      if (dst->ArraySize > 1) {
         rdc.ViewDimension = D3D11_RTV_DIMENSION_TEXTURE2DARRAY;
         rdc.Texture2DArray.MipSlice        = dstMip;
         rdc.Texture2DArray.FirstArraySlice = dstSlice;
         rdc.Texture2DArray.ArraySize       = 1;
      } else {
         rdc.ViewDimension = D3D11_RTV_DIMENSION_TEXTURE2D;
         rdc.Texture2D.MipSlice = dstMip;
      }
      hr = ID3D11Device1_CreateRenderTargetView(pD->pDev1, dst->pResource,
                                                &rdc, &rtv);
   }
   if (FAILED(hr) || !rtv) {
      static LONG rvN;
      LONG n = InterlockedIncrement(&rvN);
      if (n == 1 || (n & 255) == 0)
         TR_LOG("blit: CreateRenderTargetView failed 0x%08lx #%ld (fmt=%d bind=0x%x)",
                hr, n, (int)dst->Format, dst->BindFlags);
      ID3D11ShaderResourceView_Release(srv);
      return FAILED(hr) ? hr : E_FAIL;
   }

   /* Quad UV [0,1]^2 -> source box in normalised source-texture coords. */
   UINT sw = src->Width  >> srcMip;  if (!sw) sw = 1;
   UINT sh = src->Height >> srcMip;  if (!sh) sh = 1;
   const struct uavf_blt_constants consts = {
      { (FLOAT)(box->right-box->left)/(FLOAT)sw,
        (FLOAT)(box->bottom-box->top)/(FLOAT)sh,
        (FLOAT)box->left/(FLOAT)sw, (FLOAT)box->top/(FLOAT)sh },
      turn, {0,0,0}
   };

   tritonPresentLock(pD);
   if (!tritonBlitEnsureLocked(pD)) {
      tritonPresentUnlock(pD);
      ID3D11ShaderResourceView_Release(srv);
      ID3D11RenderTargetView_Release(rtv);
      return E_FAIL;
   }
   ID3D11DeviceContext1 *c = pD->pCtx1;
   ID3D11DeviceContext1_UpdateSubresource(c, (ID3D11Resource *)pD->pBlitCB,
                                          0, NULL, &consts, 0, 0);
   ID3D11DeviceContext1_OMSetRenderTargets(c, 1, &rtv, NULL);
   ID3D11DeviceContext1_OMSetBlendState(c, NULL, NULL, 0xFFFFFFFFu);
   ID3D11DeviceContext1_OMSetDepthStencilState(c, NULL, 0);
   ID3D11DeviceContext1_RSSetState(c, NULL);
   {
      D3D11_VIEWPORT vp;
      vp.TopLeftX = (FLOAT)DstLeft;
      vp.TopLeftY = (FLOAT)DstTop;
      vp.Width    = (FLOAT)(DstRight - DstLeft);
      vp.Height   = (FLOAT)(DstBottom - DstTop);
      vp.MinDepth = 0.0f;
      vp.MaxDepth = 1.0f;
      ID3D11DeviceContext1_RSSetViewports(c, 1, &vp);
   }
   ID3D11DeviceContext1_IASetInputLayout(c, NULL);
   ID3D11DeviceContext1_IASetPrimitiveTopology(c, D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
   ID3D11DeviceContext1_VSSetShader(c, pD->pBlitVS, NULL, 0);
   ID3D11DeviceContext1_PSSetShader(c, pD->pBlitPS, NULL, 0);
   ID3D11DeviceContext1_GSSetShader(c, NULL, NULL, 0);
   ID3D11DeviceContext1_HSSetShader(c, NULL, NULL, 0);
   ID3D11DeviceContext1_DSSetShader(c, NULL, NULL, 0);
   ID3D11DeviceContext1_PSSetShaderResources(c, 0, 1, &srv);
   ID3D11DeviceContext1_PSSetSamplers(c, 0, 1, &pD->pBlitSampler);
   ID3D11DeviceContext1_PSSetConstantBuffers(c, 0, 1, &pD->pBlitCB);
   ID3D11DeviceContext1_Draw(c, 3, 0);
   {
      /* Unbind our views before the runtime replays app state, so the
       * primary is never simultaneously bound as PS resource and render
       * target across the replay. */
      ID3D11ShaderResourceView *nullSrv = NULL;
      ID3D11RenderTargetView   *nullRtv = NULL;
      ID3D11DeviceContext1_PSSetShaderResources(c, 0, 1, &nullSrv);
      ID3D11DeviceContext1_OMSetRenderTargets(c, 1, &nullRtv, NULL);
   }
   tritonPresentUnlock(pD);

   ID3D11ShaderResourceView_Release(srv);
   ID3D11RenderTargetView_Release(rtv);

   /* Have the runtime replay the app's bindings for everything touched. */
   {
      const D3D11DDI_CORELAYER_DEVICECALLBACKS *cb = pD->pUMCallbacks;
      if (cb) {
         if (cb->pfnStateOmRenderTargetsCb)
            cb->pfnStateOmRenderTargetsCb(pD->hRTCoreLayer);
         if (cb->pfnStateOmBlendStateCb)
            cb->pfnStateOmBlendStateCb(pD->hRTCoreLayer);
         if (cb->pfnStateOmDepthStateCb)
            cb->pfnStateOmDepthStateCb(pD->hRTCoreLayer);
         if (cb->pfnStateRsRastStateCb)
            cb->pfnStateRsRastStateCb(pD->hRTCoreLayer);
         if (cb->pfnStateRsViewportsCb)
            cb->pfnStateRsViewportsCb(pD->hRTCoreLayer);
         if (cb->pfnStateIaInputLayoutCb)
            cb->pfnStateIaInputLayoutCb(pD->hRTCoreLayer);
         if (cb->pfnStateIaPrimitiveTopologyCb)
            cb->pfnStateIaPrimitiveTopologyCb(pD->hRTCoreLayer);
         if (cb->pfnStateVsShaderCb)
            cb->pfnStateVsShaderCb(pD->hRTCoreLayer);
         if (cb->pfnStatePsShaderCb)
            cb->pfnStatePsShaderCb(pD->hRTCoreLayer);
         if (cb->pfnStateGsShaderCb)
            cb->pfnStateGsShaderCb(pD->hRTCoreLayer);
         if (cb->pfnStateHsShaderCb)
            cb->pfnStateHsShaderCb(pD->hRTCoreLayer);
         if (cb->pfnStateDsShaderCb)
            cb->pfnStateDsShaderCb(pD->hRTCoreLayer);
         if (cb->pfnStatePsSrvCb)
            cb->pfnStatePsSrvCb(pD->hRTCoreLayer, 0, 1);
         if (cb->pfnStatePsSamplerCb)
            cb->pfnStatePsSamplerCb(pD->hRTCoreLayer, 0, 1);
         if (cb->pfnStatePsConstBufCb)
            cb->pfnStatePsConstBufCb(pD->hRTCoreLayer, 0, 1);
      }
   }
   return S_OK;
}

/* Shared body for Blt and Blt1.  Blt has no explicit source rectangle
 * (the whole source subresource is the implied src); Blt1 passes one. */
static HRESULT
tritonDxgiBltCommon(DXGI_DDI_HDEVICE hDevice,
                    DXGI_DDI_HRESOURCE hDst, UINT DstSubresource,
                    UINT DstLeft, UINT DstTop, UINT DstRight, UINT DstBottom,
                    DXGI_DDI_HRESOURCE hSrc, UINT SrcSubresource,
                    UINT SrcLeft, UINT SrcTop, UINT SrcRight, UINT SrcBottom,
                    DXGI_DDI_ARG_BLT_FLAGS Flags, DXGI_DDI_MODE_ROTATION Rotate)
{
   PTRITON_DEVICE   pD  = (PTRITON_DEVICE)(uintptr_t)hDevice;
   PTRITON_RESOURCE dst = (PTRITON_RESOURCE)(uintptr_t)hDst;
   PTRITON_RESOURCE src = (PTRITON_RESOURCE)(uintptr_t)hSrc;
   if (!pD || !pD->pCtx1 || !dst || !src || !dst->pResource || !src->pResource)
      return E_INVALIDARG;

   const UINT turn = uavf_dxgi_blt_turn((UINT)Rotate);
   if (turn == UINT32_MAX)
      return E_INVALIDARG;
   if (turn &&
       (Flags.Resolve || src->SampleDesc.Count>1 || dst->SampleDesc.Count>1 ||
        src->pResource==dst->pResource ||
        SrcSubresource!=0 || DstSubresource!=0 ||
        !uavf_dxgi_blt_quarter_box(turn, SrcLeft,SrcTop,SrcRight,SrcBottom,
            src->Width,src->Height,DstLeft,DstTop,DstRight,DstBottom,
            dst->Width,dst->Height)))
      return DXGI_ERROR_UNSUPPORTED; /* narrow single-sample, no scaling candidate */

   /* Pin the device for the whole blt (see presentInFlight in triton.h): this
    * runs on the DXGI DDI alongside the present threads, and drives the same
    * immediate context DestroyDevice releases. */
   InterlockedIncrement(&pD->presentInFlight);

   /* MSAA resolve blt. */
   if (Flags.Resolve) {
      tritonPresentLock(pD);
      ID3D11DeviceContext1_ResolveSubresource(pD->pCtx1,
                                              dst->pResource, DstSubresource,
                                              src->pResource, SrcSubresource,
                                              (DXGI_FORMAT)dst->Format);
      tritonPresentUnlock(pD);
      HRESULT result = Flags.Present ? uavfPresentWaitForGpu(pD) : S_OK;
      InterlockedDecrement(&pD->presentInFlight);
      return result;
   }

   const UINT dstW = (DstRight  > DstLeft) ? DstRight  - DstLeft : 0;
   const UINT dstH = (DstBottom > DstTop)  ? DstBottom - DstTop  : 0;

   D3D11_BOX box;
   box.left   = SrcLeft;
   box.top    = SrcTop;
   box.front  = 0;
   box.right  = SrcRight;
   box.bottom = SrcBottom;
   box.back   = 1;

   const UINT srcW = SrcRight > SrcLeft ? SrcRight - SrcLeft : 0;
   const UINT srcH = SrcBottom > SrcTop ? SrcBottom - SrcTop : 0;
   if (!srcW || !srcH || !dstW || !dstH) {
      InterlockedDecrement(&pD->presentInFlight);
      return E_INVALIDARG;
   }
   if (turn || Flags.Stretch || Flags.Convert || srcW != dstW || srcH != dstH ||
       tritonBltHostFormat(src) != tritonBltHostFormat(dst)) {
      HRESULT result = DXGI_ERROR_UNSUPPORTED;
      if (src->SampleDesc.Count <= 1 && dst->SampleDesc.Count <= 1)
         result = tritonDxgiBltStretch(pD, dst, DstSubresource,
                                      DstLeft, DstTop, DstRight, DstBottom,
                                      src, SrcSubresource, &box, turn);
      if (SUCCEEDED(result) && Flags.Present)
         result = uavfPresentWaitForGpu(pD);
      InterlockedDecrement(&pD->presentInFlight);
      return result;
   }

   tritonPresentLock(pD);
   ID3D11DeviceContext1_CopySubresourceRegion(pD->pCtx1,
                                              dst->pResource, DstSubresource,
                                              DstLeft, DstTop, 0,
                                              src->pResource, SrcSubresource,
                                              &box);
   tritonPresentUnlock(pD);
   /* A presentation blt is the present: nothing later submits it. */
   HRESULT result = Flags.Present ? uavfPresentWaitForGpu(pD) : S_OK;
   InterlockedDecrement(&pD->presentInFlight);
   return result;
}

static HRESULT APIENTRY
tritonDxgiBlt(DXGI_DDI_ARG_BLT *pArgs)
{
   if (!pArgs)
      return E_INVALIDARG;
   PTRITON_RESOURCE src = (PTRITON_RESOURCE)(uintptr_t)pArgs->hSrcResource;
   if (!src)
      return E_INVALIDARG;
   /* The implied source box is the whole source subresource, which for a
    * mip above 0 is that mip's extent. */
   const UINT srcMip = pArgs->SrcSubresource %
                       (src->MipLevels ? src->MipLevels : 1);
   const UINT srcW = src->Width  >> srcMip ? src->Width  >> srcMip : 1;
   const UINT srcH = src->Height >> srcMip ? src->Height >> srcMip : 1;
   HRESULT outcome=tritonDxgiBltCommon(pArgs->hDevice,
                              pArgs->hDstResource, pArgs->DstSubresource,
                              pArgs->DstLeft, pArgs->DstTop,
                              pArgs->DstRight, pArgs->DstBottom,
                              pArgs->hSrcResource, pArgs->SrcSubresource,
                              0, 0, srcW, srcH,
                              pArgs->Flags, pArgs->Rotate);
   qa145_blt_report(0,pArgs->Rotate,outcome);
   return outcome;
}

static HRESULT APIENTRY
tritonDxgiResolveSharedResource(DXGI_DDI_ARG_RESOLVESHAREDRESOURCE *args)
{
   if (!args)
      return E_INVALIDARG;
   PTRITON_DEVICE device = (PTRITON_DEVICE)(uintptr_t)args->hDevice;
   PTRITON_RESOURCE resource = (PTRITON_RESOURCE)(uintptr_t)args->hResource;
   if (!device || !device->pCtx1 || !resource || !resource->pResource)
      return E_INVALIDARG;

   // Importing the shared backing does not submit its producer's work.
   // The ACPI adapter has no host-queue notification for this handoff.
   InterlockedIncrement(&device->presentInFlight);
   HRESULT result = uavfPresentWaitForGpu(device);
   static LONG resolves;
   if (InterlockedIncrement(&resolves) <= 8)
      TR_LOG("uavf: resolve shared %ux%u fmt=%u hr=0x%08lx",
             resource->Width, resource->Height, (UINT)resource->Format, result);
   InterlockedDecrement(&device->presentInFlight);
   return result;
}

static HRESULT APIENTRY
tritonDxgiBlt1(DXGI_DDI_ARG_BLT1 *pArgs)
{
   if (!pArgs)
      return E_INVALIDARG;
   HRESULT outcome=tritonDxgiBltCommon(pArgs->hDevice,
                              pArgs->hDstResource, pArgs->DstSubresource,
                              pArgs->DstLeft, pArgs->DstTop,
                              pArgs->DstRight, pArgs->DstBottom,
                              pArgs->hSrcResource, pArgs->SrcSubresource,
                              pArgs->SrcLeft, pArgs->SrcTop,
                              pArgs->SrcRight, pArgs->SrcBottom,
                              pArgs->Flags, pArgs->Rotate);
   qa145_blt_report(1,pArgs->Rotate,outcome);
   return outcome;
}

static HRESULT APIENTRY
tritonDxgiOfferResources(DXGI_DDI_ARG_OFFERRESOURCES *pArgs)
{
   (void)pArgs;
   /* DXGI 1.2 budget-aware paging hint; advisory. */
   return S_OK;
}

static HRESULT APIENTRY
tritonDxgiReclaimResources(DXGI_DDI_ARG_RECLAIMRESOURCES *pArgs)
{
   if (!pArgs) return E_INVALIDARG;
   /* No resources are ever discarded, so every reclaim succeeds. */
   if (pArgs->pDiscarded)
      for (UINT i = 0; i < pArgs->Resources; i++)
         pArgs->pDiscarded[i] = FALSE;
   return S_OK;
}

/* DXGI 1.5 variants: the offer gains D3DDDI_OFFER_FLAGS (still advisory
 * here) and the reclaim reports a per-resource D3DDDI_RECLAIM_RESULT
 * instead of a BOOL. */
static HRESULT APIENTRY
tritonDxgiOfferResources1(DXGI_DDI_ARG_OFFERRESOURCES1 *pArgs)
{
   (void)pArgs;
   return S_OK;
}

static HRESULT APIENTRY
tritonDxgiReclaimResources1(DXGI_DDI_ARG_RECLAIMRESOURCES1 *pArgs)
{
   if (!pArgs) return E_INVALIDARG;
   /* No resources are ever discarded, so every reclaim finds the content
    * intact. */
   if (pArgs->pResults)
      for (UINT i = 0; i < pArgs->Resources; i++)
         pArgs->pResults[i] = D3DDDI_RECLAIM_RESULT_OK;
   return S_OK;
}

static HRESULT APIENTRY
tritonDxgiPresent1Mode(DXGI_DDI_ARG_PRESENT1 *pArgs, UINT rotation_hint, UINT dxgi61)
{
 SP79(1,0);
   if (!pArgs)
      return E_INVALIDARG;

   /* DXGI_DDI_ARG_PRESENT1 (MSDN):
    *   phSurfacesToPresent[0..SurfacesToPresent-1]  source surfaces (the
    *     first is always the primary plane; secondary planes are stereo).
    *   hDstResource                                  blit destination or 0. */
   PTRITON_DEVICE pD = (PTRITON_DEVICE)(uintptr_t)pArgs->hDevice;
   if (!pD || !pArgs->SurfacesToPresent || !pArgs->phSurfacesToPresent)
      return E_INVALIDARG;
   PTRITON_RESOURCE src =
      (PTRITON_RESOURCE)(uintptr_t)pArgs->phSurfacesToPresent[0].hSurface;
   PTRITON_RESOURCE dst = (PTRITON_RESOURCE)(uintptr_t)pArgs->hDstResource;
   if (!src) return E_INVALIDARG;
#ifdef VGPU_DXVK_INPROC
   vgpuQa46DdiBegin(1);
   struct qa145_times f={0};
#endif
   InterlockedIncrement(&pD->presentInFlight);   /* see tritonDxgiPresent */
   if (!pD->hKMContext)
      tritonPresentEnsureKernelContext(pD);
   if (!pD->hKMContext || !pD->pfnPresentCb || !src->hKMAllocation) {
      static LONG dropCount1;
      LONG n = InterlockedIncrement(&dropCount1);
      if (n == 1 || (n & 1023) == 0)
         TR_LOG("Present1 dropped #%ld (kmalloc=0x%x %ux%u)",
                n, src->hKMAllocation, src->Width, src->Height);
      InterlockedDecrement(&pD->presentInFlight);
#ifdef VGPU_DXVK_INPROC
      vgpuQa46DdiEnd(0, S_OK);
#endif
      return S_OK;
   }
   /* See tritonDxgiPresent: the frame must be submitted or it never reaches
    * the shared dmabuf.  Arm always -- the KMD's flip gate is keyed on the
    * token the arm submits; wait only for composited (non-primary)
    * surfaces. */
   /* vgpu: a primary's companion only matters for blob scanout; the framebuffer copy reads
    * pResource directly */
   if (src->pPresentCompanion && (!src->IsPresentable || vgpuBlobScanout())) {
      tritonPresentLock(pD);
      tritonResourceSyncPresentCompanion(pD, src);
      tritonPresentUnlock(pD);
   }
   D3DKMT_HANDLE vgpuSrc = 0;
#ifdef VGPU_DXVK_INPROC
   LARGE_INTEGER vgpuT0, vgpuT1;
   QueryPerformanceCounter(&vgpuT0);
#endif
#ifdef VGPU_DXVK_INPROC
   /* vgpu: a windowed blt present is copied out by vgpuBltSource, whose
    * staging Map already waits for the GPU (the copy is queued behind the
    * frame), so arming + waiting on the present fence here only adds the
    * fence-event latency (~25-35 ms per frame measured with Fusion). */
   BOOL vgpuBltDone = FALSE;
   if (!src->IsPresentable)
      uavf173_log_present(1, src, dst, pArgs->Flags.Value);
   if (!src->IsPresentable && pArgs->Flags.Blt) {
      if (dst) {
         BOOL vgpuAsync = FALSE;
         tritonPresentLock(pD);
         vgpuSrc = vgpuBltSource(pD, src, &vgpuAsync);
         tritonPresentUnlock(pD);
         vgpuBltDone = TRUE;
      }
      /* vgpuBltSource's Map(READ) already waited for GPU completion of the frame
       * and copy; skip the redundant 2nd fence Signal+Wait when vgpuSrc succeeded. */
      HRESULT completion = vgpuSrc
         ? ID3D11Device1_GetDeviceRemovedReason(pD->pDev1)
         : uavfPresentWaitForGpu(pD);
      if (FAILED(completion)) {
         InterlockedDecrement(&pD->presentInFlight);
#ifdef VGPU_DXVK_INPROC
         vgpuQa46DdiEnd(0, completion);
#endif
         return completion;
      }
   } else
#endif
   {
#ifdef VGPU_DXVK_INPROC
      if (src->IsPresentable) {
         static LONG primaries;
         if (InterlockedIncrement(&primaries) <= 24)
            TR_LOG("uavf: primary Present %ux%u fmt=%u kmalloc=0x%x flags=0x%x",
                   src->Width, src->Height, (UINT)src->Format, src->hKMAllocation, pArgs->Flags.Value);
         vgpuFbFrameBegin(pD);
         /* Async GPU-pipelined Direct AHB present: see tritonDxgiPresent. */
         HRESULT removedHr = ID3D11Device1_GetDeviceRemovedReason(pD->pDev1);
         if (FAILED(removedHr)) {
            InterlockedDecrement(&pD->presentInFlight);
            vgpuQa46DdiEnd(0, removedHr);
            return removedHr;
         }
         tritonPresentLock(pD);
         ID3D11DeviceContext1_Flush(pD->pCtx1);
         tritonPresentUnlock(pD);
      } else
#endif
      {
#ifdef VGPU_DXVK_INPROC
         const ULONGLONG qaStart = vgpuQa46Now();
         struct qa145_gate *gate = qa145_prepare_gate(&f, src->IsPresentable);
#else
         struct qa145_gate *gate = NULL;
#endif
         HRESULT completion = uavfPresentWaitForGpu1554(pD, src->IsPresentable, gate);
#ifdef VGPU_DXVK_INPROC
         vgpuQa46WaitBeginEnd(qaStart);
#endif
         if (FAILED(completion)) {
            InterlockedDecrement(&pD->presentInFlight);
#ifdef VGPU_DXVK_INPROC
            vgpuQa46DdiEnd(0, completion);
#endif
            return completion;
         }
      }
   }
#ifdef VGPU_DXVK_INPROC
   QueryPerformanceCounter(&vgpuT1);
   vgpuPresentStats(pArgs->Flags.Value, !src->IsPresentable, &vgpuT0, &vgpuT1);
#endif
#ifdef VGPU_DXVK_INPROC
   {
      static LONG logged;
      if (!src->IsPresentable && InterlockedIncrement(&logged) <= 12)
         TR_LOG("vgpu: windowed present flags=0x%x src=%ux%u fmt=%u kmalloc=0x%x dst=%p dstRes=%p dstFmt=%u %ux%u",
                pArgs->Flags.Value, src->Width, src->Height, (UINT)src->Format, src->hKMAllocation, (void *)dst,
                dst ? (void *)dst->pResource : NULL, dst ? (UINT)dst->Format : 0,
                dst ? dst->Width : 0, dst ? dst->Height : 0);
   }
   /* vgpu: hand the finished frame to the KMD's 2D framebuffer (see
    * vgpuFbPresent): dma-buf scanout of the primary does not reach the host
    * display on every host. */
   LARGE_INTEGER vgpuT2, vgpuT3;
   QueryPerformanceCounter(&vgpuT2);
   if (src->IsPresentable) {
      tritonPresentLock(pD);
      { SP79(5,0); vgpuFbPresentMode(pD, src, pArgs->pDirtyRects, pArgs->DirtyRects, rotation_hint, dxgi61,&f); }
      tritonPresentUnlock(pD);
      qa145_report(&f,dxgi61?2:1,rotation_hint);
   } else {
      /* windowed: the KMD blts into DWM's (coherent) redirection surface with
       * a virgl copy, which cannot read Venus memory -- give it a coherent
       * source filled on the CPU instead */
      (void)vgpuBltDone; /* blt source handled before the gate */
   }
#endif

   DXGIDDICB_PRESENT cb;
   memset(&cb, 0, sizeof(cb));
   cb.hSrcAllocation = vgpuSrc ? vgpuSrc : src->hKMAllocation;
   cb.hDstAllocation = dst ? dst->hKMAllocation : 0;
#ifdef VGPU_DXVK_INPROC
   { static LONG n; if (pArgs->Flags.Blt && InterlockedIncrement(&n) <= 6) TR_LOG("vgpu: blt present src=0x%x (vgpu 0x%x) dst=0x%x", cb.hSrcAllocation, vgpuSrc, cb.hDstAllocation); }
#endif
   cb.pDXGIContext   = pArgs->pDXGIContext;
   cb.hContext       = pD->hKMContext;
#ifdef VGPU_DXVK_INPROC
   QueryPerformanceCounter(&vgpuT3);
#endif
   HRESULT hr = tritonPresentSubmitCb(pD, &cb);
   if (src->IsPresentable) {
      const LONG n = InterlockedIncrement(&qa28_primary_cb_returns);
      if (n <= 8)
         TR_LOG("QA28 primary Present1 callback #%ld src=%ux%u hr=0x%08lx",
                n, src->Width, src->Height, hr);
   }
   if (FAILED(hr)) {
      static LONG failures;
      const LONG n = InterlockedIncrement(&failures);
      if (n <= 8 || (n & 255) == 0)
         TR_LOG("uavf: present callback failed hr=0x%08lx src=0x%x dst=0x%x flags=0x%x",
                hr, cb.hSrcAllocation, cb.hDstAllocation, pArgs->Flags.Value);
   }
#ifdef VGPU_DXVK_INPROC
   {
      LARGE_INTEGER vgpuT4;
      QueryPerformanceCounter(&vgpuT4);
      vgpuPresentTailStats(!src->IsPresentable, &vgpuT2, &vgpuT3, &vgpuT4);
   }
#endif
   tritonPresentAmortize(pD);
   InterlockedDecrement(&pD->presentInFlight);
#ifdef VGPU_DXVK_INPROC
   vgpuQa46DdiEnd(1, hr);
#endif
   return hr;
}

static HRESULT APIENTRY
tritonDxgiPresent1(DXGI_DDI_ARG_PRESENT1 *pArgs)
{
   return tritonDxgiPresent1Mode(pArgs, DXGI_DDI_MODE_ROTATION_UNSPECIFIED, 0);
}

static HRESULT APIENTRY
tritonDxgiPresent1_6_1(DXGI1_6_1_DDI_ARG_PRESENT *pArgs)
{
   // The WDDM runtime's hint describes this source frame relative to scanout.
   // Never infer it from an unrelated window, process, timer or tablet pose.
   UINT rotation = pArgs ? (UINT)pArgs->RotationHint : DXGI_DDI_MODE_ROTATION_UNSPECIFIED;
   if (rotation > DXGI_DDI_MODE_ROTATION_ROTATE270) rotation=DXGI_DDI_MODE_ROTATION_UNSPECIFIED;
   return tritonDxgiPresent1Mode((DXGI_DDI_ARG_PRESENT1 *)pArgs, rotation, 1);
}

static HRESULT APIENTRY
tritonDxgiCheckPresentDurationSupport(DXGI_DDI_ARG_CHECKPRESENTDURATIONSUPPORT *pArgs)
{
   if (!pArgs) return E_INVALIDARG;
   /* No custom present-duration support вЂ” runtime falls back to vblank. */
   pArgs->ClosestSmallerDuration = 0;
   pArgs->ClosestLargerDuration  = 0;
   return S_OK;
}

static HRESULT APIENTRY
tritonDxgiTrimResidencySet(DXGI_DDI_ARG_TRIMRESIDENCYSET *pArgs)
{
   (void)pArgs;
   /* The WDDM2 residency contract: the OS asks the driver to shrink its
    * device residency set under memory pressure.  The only residency this
    * driver holds is the per-allocation request made at create time
    * (tritonKmRequestResidency) so the OS's redirected blt-model
    * present may reference the allocation; evicting one would make its
    * window unpresentable, so there is nothing safely trimmable. */
   return S_OK;
}

static HRESULT APIENTRY
tritonDxgiCheckMultiplaneOverlayColorSpaceSupport(
   DXGI_DDI_ARG_CHECKMULTIPLANEOVERLAYCOLORSPACESUPPORT *pArgs)
{
   if (!pArgs) return E_INVALIDARG;
   /* MPO is unsupported (caps entries are NULL), so no colorspace is. */
   pArgs->Supported = FALSE;
   return S_OK;
}

/* ---------- Installer ---------- */

/* Cover the lowest-tier base function table fields (DXGI_DDI_BASE_FUNCTIONS).
 * Each later variant strictly extends this prefix layout, so a tier-1
 * fill is the foundation for tier-2 / tier-3 / tier-4 etc. */
static void
triton_fill_base(DXGI_DDI_BASE_FUNCTIONS *p)
{
   p->pfnPresent                = tritonDxgiPresent;
   p->pfnGetGammaCaps           = tritonDxgiGetGammaCaps;
   p->pfnSetDisplayMode         = tritonDxgiSetDisplayMode;
   p->pfnSetResourcePriority    = tritonDxgiSetResourcePriority;
   p->pfnQueryResourceResidency = tritonDxgiQueryResourceResidency;
   p->pfnRotateResourceIdentities = tritonDxgiRotateResourceIdentities;
   p->pfnBlt                    = tritonDxgiBlt;
}

static void
triton_fill_1_1(DXGI1_1_DDI_BASE_FUNCTIONS *p)
{
   triton_fill_base((DXGI_DDI_BASE_FUNCTIONS *)p);
   p->pfnResolveSharedResource = tritonDxgiResolveSharedResource;
}

static void
triton_fill_1_2(DXGI1_2_DDI_BASE_FUNCTIONS *p)
{
   triton_fill_1_1((DXGI1_1_DDI_BASE_FUNCTIONS *)p);
   p->pfnBlt1                            = tritonDxgiBlt1;
   p->pfnOfferResources                  = tritonDxgiOfferResources;
   p->pfnReclaimResources                = tritonDxgiReclaimResources;
   /* Multiplane-overlay entries stay NULL: MPO is unsupported, and a
    * NULL pfnGetMultiplaneOverlayCaps is how the runtime detects that.
    * DWM then presents through the ordinary flip path (pfnPresent1 +
    * pfnRotateResourceIdentities). */
   p->pfnGetMultiplaneOverlayCaps        = NULL;
   p->pfnGetMultiplaneOverlayFilterRange = NULL;
   p->pfnCheckMultiplaneOverlaySupport   = NULL;
   p->pfnPresentMultiplaneOverlay        = NULL;
}

/* The 1.3 table keeps the 1.2 slots through pfnReclaimResources in place;
 * its MPO block is one slot longer (all NULL here), then Present1 and
 * CheckPresentDurationSupport follow. */
_Static_assert(offsetof(DXGI1_3_DDI_BASE_FUNCTIONS, pfnReclaimResources) ==
               offsetof(DXGI1_2_DDI_BASE_FUNCTIONS, pfnReclaimResources),
               "DXGI 1.2/1.3 base tables diverge before the MPO block");
static void
triton_fill_1_3(DXGI1_3_DDI_BASE_FUNCTIONS *p)
{
   triton_fill_1_2((DXGI1_2_DDI_BASE_FUNCTIONS *)p);
   p->pfnReserved2                   = NULL;
   p->pfnPresent1                    = tritonDxgiPresent1;
   p->pfnCheckPresentDurationSupport = tritonDxgiCheckPresentDurationSupport;
}

/* The 1.4 table is the 1.3 prefix plus the WDDM2.0 entries. */
static void
triton_fill_1_4(DXGI1_4_DDI_BASE_FUNCTIONS *p)
{
   triton_fill_1_3((DXGI1_3_DDI_BASE_FUNCTIONS *)p);
   p->pfnTrimResidencySet = tritonDxgiTrimResidencySet;
   p->pfnCheckMultiplaneOverlayColorSpaceSupport =
      tritonDxgiCheckMultiplaneOverlayColorSpaceSupport;
   /* NULL like the other MPO entries; see triton_fill_1_2. */
   p->pfnPresentMultiplaneOverlay1 = NULL;
}

/* The 1.5 table (WDDM 2.1+, also handed to WDDM 2.2 pre-build-5 callers as
 * "1.6") is the 1.4 layout with the offer slot RETYPED to
 * pfnOfferResources1 (DXGI_DDI_ARG_OFFERRESOURCES1) and a trailing
 * pfnReclaimResources1 (D3DDDI_RECLAIM_RESULT out-array) appended.
 * Installing the 1.4 filler here would put an OFFERRESOURCES-typed handler
 * in an OFFERRESOURCES1 slot and leave pfnReclaimResources1 unwritten. */
static void
triton_fill_1_5(DXGI1_5_DDI_BASE_FUNCTIONS *p)
{
   triton_fill_1_4((DXGI1_4_DDI_BASE_FUNCTIONS *)p);
   p->pfnOfferResources1   = tritonDxgiOfferResources1;
   p->pfnReclaimResources1 = tritonDxgiReclaimResources1;
}

/* The 1.6.1 table (WDDM 2.2 build >= 5 -- always selected once
 * D3DWDDM2_2_DDI_SUPPORTED is advertised, since its BUILD_VERSION is 5) is
 * the 1.5 layout with pfnPresent1 and pfnPresentMultiplaneOverlay1 retyped
 * to the 1.6.1 arg structs. */
static void
triton_fill_1_6_1(DXGI1_6_1_DDI_BASE_FUNCTIONS *p)
{
   triton_fill_1_5((DXGI1_5_DDI_BASE_FUNCTIONS *)p);
   p->pfnPresent1                  = tritonDxgiPresent1_6_1;
   p->pfnPresentMultiplaneOverlay1 = NULL; /* MPO unsupported */
}

void
tritonInstallDXGIFuncs(PTRITON_DEVICE pD,
                       const D3D10DDIARG_CREATEDEVICE *pArgs)
{
   if (!pArgs || !pArgs->DXGIBaseDDI.pDXGIDDIBaseFunctions) {
      TR_LOG("InstallDXGIFuncs: no DXGI base table pointer (interface 0x%08x)",
             pArgs ? pArgs->Interface : 0);
      return;
   }

   /* Record the runtime's present callback. tritonDxgiPresent invokes it
    * (with the kernel context) to submit the flip/blit to dxgkrnl, which
    * drives the KMD's scanout. The base callbacks pointer is an IN field
    * the runtime asks us to retain (dxgiddi.h DXGI_DDI_BASE_ARGS). */
   if (pD && pArgs->DXGIBaseDDI.pDXGIBaseCallbacks)
      pD->pfnPresentCb = pArgs->DXGIBaseDDI.pDXGIBaseCallbacks->pfnPresentCb;

   /* Pick the tier matching the runtime-requested DDI interface.  The
    * SDK overlays the version-specific pointers as a union inside
    * DXGI_DDI_BASE_ARGS, so the chosen field aliases the same storage.
    * ORDER MATTERS: the IS_* macros are >= comparisons, so the highest
    * tier must be tested first (IS_DXGI1_4 is already true at WDDM 2.1+,
    * where the runtime actually supplies a 1.5 or 1.6.1 struct). */
   if (IS_DXGI1_6_1_BASE_FUNCTIONS(pArgs->Interface, pArgs->Version)) {
      triton_fill_1_6_1(pArgs->DXGIBaseDDI.pDXGIDDIBaseFunctions6_1);
      TR_LOG("InstallDXGIFuncs: tier DXGI1_6_1");
   } else if (IS_DXGI1_5_BASE_FUNCTIONS(pArgs->Interface, pArgs->Version)) {
      /* Also covers IS_DXGI1_6 (WDDM 2.2 build < 5), which reuses the
       * 1.5 struct via pDXGIDDIBaseFunctions6. */
      triton_fill_1_5(pArgs->DXGIBaseDDI.pDXGIDDIBaseFunctions6);
      TR_LOG("InstallDXGIFuncs: tier DXGI1_5");
   } else if (IS_DXGI1_4_BASE_FUNCTIONS(pArgs->Interface, pArgs->Version)) {
      triton_fill_1_4(pArgs->DXGIBaseDDI.pDXGIDDIBaseFunctions5);
      TR_LOG("InstallDXGIFuncs: tier DXGI1_4");
   } else if (IS_DXGI1_3_BASE_FUNCTIONS(pArgs->Interface, pArgs->Version)) {
      triton_fill_1_3(pArgs->DXGIBaseDDI.pDXGIDDIBaseFunctions4);
      TR_LOG("InstallDXGIFuncs: tier DXGI1_3");
   } else if (IS_DXGI1_2_BASE_FUNCTIONS(pArgs->Interface, pArgs->Version)) {
      triton_fill_1_2(pArgs->DXGIBaseDDI.pDXGIDDIBaseFunctions3);
      TR_LOG("InstallDXGIFuncs: tier DXGI1_2");
   } else {
      /* DXGI 1.0/1.1 callers get the base table; the 1.1-only
       * pfnResolveSharedResource is a no-op, so nothing is lost. */
      triton_fill_base(pArgs->DXGIBaseDDI.pDXGIDDIBaseFunctions);
      TR_LOG("InstallDXGIFuncs: tier DXGI1_0");
   }
}
