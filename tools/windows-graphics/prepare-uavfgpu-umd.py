#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Adapt vgpu_triton_backend.c for U-AVF MaliBridge (KMT handles + direct AHB SurfaceControl present)."""

import sys
from pathlib import Path


def prepare_dxgi(src: str) -> str:
    start = src.index("static void\ntritonPresentFlushAndGate(")
    end = src.index("/* Submit the flip/blit to dxgkrnl", start)
    # The ACPI adapter has no VirtIO GPU completion ring. Complete the
    # in-process DXVK fence before handing the allocation to Dxgkrnl or DWM.
    src = src[:start] + """static HRESULT
uavfPresentWaitForGpu(PTRITON_DEVICE pD)
{
   ID3D11Fence *fence = NULL;
   UINT64 value = 0;
   HRESULT hr = E_FAIL;

   tritonPresentLock(pD);
   if (tritonPresentEnsureFenceLocked(pD)) {
      value = ++pD->presentFenceValue;
      hr = ID3D11DeviceContext4_Signal(pD->pCtx4, pD->pPresentFence, value);
      if (SUCCEEDED(hr)) {
         fence = pD->pPresentFence;
         ID3D11Fence_AddRef(fence);
         ID3D11DeviceContext1_Flush(pD->pCtx1);
      }
   }
   tritonPresentUnlock(pD);
   if (!fence)
      return hr;

   const ULONGLONG start = GetTickCount64();
   const ULONGLONG deadlineMs = value <= 2 ? 5000 : 2000;
   HANDLE timer = NULL;
   UINT64 completed;
   ULONGLONG elapsedMs;
   HRESULT removedHr;
   const char *reason = NULL;
   for (;;) {
      completed = ID3D11Fence_GetCompletedValue(fence);
      removedHr = ID3D11Device1_GetDeviceRemovedReason(pD->pDev1);
      elapsedMs = GetTickCount64() - start;
      hr = removedHr;
      if (FAILED(removedHr)) {
         reason = "device_removed";
         break;
      }
      if (completed >= value)
         break;
      if (elapsedMs >= deadlineMs) {
         hr = DXGI_ERROR_DEVICE_HUNG;
         reason = "timeout";
         break;
      }
      if (!timer)
         timer = CreateWaitableTimerExW(NULL, NULL,
            CREATE_WAITABLE_TIMER_HIGH_RESOLUTION, TIMER_MODIFY_STATE | SYNCHRONIZE);
      LARGE_INTEGER due;
      due.QuadPart = -10000;
      if (!timer || !SetWaitableTimer(timer, &due, 0, NULL, NULL, FALSE))
         Sleep(1);
      else
         WaitForSingleObject(timer, 2);
   }
   if (timer)
      CloseHandle(timer);
   ID3D11Fence_Release(fence);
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

""" + src[end:]
    for call, count in (
        ("tritonPresentFlushAndGate(pD, vgpuAsync /* arm */, FALSE /* wait */);", 2),
        ("tritonPresentFlushAndGate(pD, TRUE /* arm */, !src->IsPresentable /* wait */);", 2),
    ):
        if src.count(call) != count:
            raise SystemExit("Unexpected Triton Present call sites")
        src = src.replace(call, """{
         HRESULT completion = uavfPresentWaitForGpu(pD);
         if (FAILED(completion)) {
            InterlockedDecrement(&pD->presentInFlight);
            return completion;
         }
      }""")
    # Propagate failed conversions and waits. CopySubresourceRegion cannot
    # convert A8 to RGBA, stretch pixels or resolve multisampled textures.
    start = src.index("   /* Stretching and cross-format blts")
    end = src.index("   tritonPresentLock(pD);", start)
    src = src[:start] + """   const UINT srcW = SrcRight > SrcLeft ? SrcRight - SrcLeft : 0;
   const UINT srcH = SrcBottom > SrcTop ? SrcBottom - SrcTop : 0;
   if (!srcW || !srcH || !dstW || !dstH) {
      InterlockedDecrement(&pD->presentInFlight);
      return E_INVALIDARG;
   }
   if (Flags.Stretch || Flags.Convert || srcW != dstW || srcH != dstH ||
       tritonBltHostFormat(src) != tritonBltHostFormat(dst)) {
      HRESULT result = DXGI_ERROR_UNSUPPORTED;
      if (src->SampleDesc.Count <= 1 && dst->SampleDesc.Count <= 1)
         result = tritonDxgiBltStretch(pD, dst, DstSubresource,
                                      DstLeft, DstTop, DstRight, DstBottom,
                                      src, SrcSubresource, &box);
      if (SUCCEEDED(result) && Flags.Present)
         result = uavfPresentWaitForGpu(pD);
      InterlockedDecrement(&pD->presentInFlight);
      return result;
   }

""" + src[end:]
    for indent in ("      ", "   "):
        old = (f"{indent}if (Flags.Present)\n"
               f"{indent}   tritonPresentFlushAndGate(pD, FALSE /* arm */, FALSE /* wait */);\n"
               f"{indent}InterlockedDecrement(&pD->presentInFlight);\n"
               f"{indent}return S_OK;")
        if old not in src:
            raise SystemExit("Unexpected Triton Blt completion")
        src = src.replace(old, f"{indent}HRESULT result = Flags.Present ? uavfPresentWaitForGpu(pD) : S_OK;\n"
                          f"{indent}InterlockedDecrement(&pD->presentInFlight);\n"
                          f"{indent}return result;", 1)
    if "tritonPresentFlushAndGate(pD," in src:
        raise SystemExit("Ungated Triton Present remains")
    start = src.index("static HRESULT APIENTRY\ntritonDxgiResolveSharedResource(")
    end = src.index("\nstatic HRESULT APIENTRY", start + 1)
    src = src[:start] + """static HRESULT APIENTRY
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
""" + src[end:]
    # The original trace printed the destination before the callback was filled in.
    source = '   cb.hSrcAllocation = vgpuSrc ? vgpuSrc : src->hKMAllocation;'
    destination = '   cb.hDstAllocation = dst ? dst->hKMAllocation : 0;'
    if src.count(source) != 2 or src.count(destination) != 2:
        raise SystemExit("Unexpected Triton Present callback allocations")
    src = src.replace(destination + "\n", "").replace(source, source + "\n" + destination)
    submit = '   HRESULT hr = tritonPresentSubmitCb(pD, &cb);'
    if src.count(submit) != 2:
        raise SystemExit("Unexpected Triton Present callback submission")
    src = src.replace(submit, submit + """
   if (FAILED(hr)) {
      static LONG failures;
      const LONG n = InterlockedIncrement(&failures);
      if (n <= 8 || (n & 255) == 0)
         TR_LOG("uavf: present callback failed hr=0x%08lx src=0x%x dst=0x%x flags=0x%x",
                hr, cb.hSrcAllocation, cb.hDstAllocation, pArgs->Flags.Value);
   }""")
    primary = '      if (src->IsPresentable)\n         vgpuFbFrameBegin(pD);'
    if src.count(primary) != 2:
        raise SystemExit("Unexpected Triton primary classification")
    src = src.replace(primary, """      if (src->IsPresentable) {
         static LONG primaries;
         if (InterlockedIncrement(&primaries) <= 24)
            TR_LOG("uavf: primary Present %ux%u fmt=%u kmalloc=0x%x flags=0x%x",
                   src->Width, src->Height, (UINT)src->Format, src->hKMAllocation, pArgs->Flags.Value);
         vgpuFbFrameBegin(pD);
      }""")
    return src


def require_paging_fence(src: str) -> str:
    old = """   if (!km->PagingFenceVa)
      return S_OK;"""
    comment = """ * monotonic fence value with a yield and a loud timeout.  Without a paging
 * fence there is nothing to wait on; the caller proceeds as before. */"""
    if src.count(old) != 1 or src.count(comment) != 1:
        raise SystemExit("Unexpected Triton paging fence fallback")
    src = src.replace(comment, """ * monotonic fence value with a yield and a bounded timeout. A queued
 * allocation cannot be used when the runtime supplies no paging fence. */""", 1)
    return src.replace(old, """   if (!km->PagingFenceVa || !value) {
      TR_LOG("km: queued paging operation did not provide a usable fence");
      return E_FAIL;
   }""", 1)


def gate_coherent_blt_allocation(src: str) -> str:
    start = src.index("static D3DKMT_HANDLE\nvgpu_blt_coherent_alloc(")
    end = src.index("\nD3DKMT_HANDLE\nvgpuBltSource(", start)
    allocation = src[start:end]
    signature = "vgpu_blt_coherent_alloc(PTRITON_DEVICE pD, UINT width, UINT height)\n{"
    if allocation.count(signature) != 1:
        raise SystemExit("Unexpected Triton coherent allocation entry point")
    allocation = allocation.replace(signature, signature + """
   if (!pD->KTCallbacks.pfnMapGpuVirtualAddressCb || !pD->KTCallbacks.pfnDeallocateCb)
      return 0;
""", 1)
    allocation = allocation.replace("UINT width, UINT height)\n{", "UINT width, UINT height, UINT format, UINT pixel_bytes)\n{", 1)
    allocation = allocation.replace("   vgpuInitBltAllocation(ax, width, height);", """   vgpuInitBltAllocation(ax, width, height);
   ax->Options3D.format = format;
   ax->Size = (ULONGLONG)width * height * pixel_bytes;""", 1)
    paging = allocation.index("   tritonKmRequestResidency(&pD->Km, ai.hAllocation);")
    allocation = allocation[:paging] + """   hr = tritonKmRequestResidency(&pD->Km, ai.hAllocation);
   if (SUCCEEDED(hr) && !pD->Km.hPagingQueue)
      hr = E_FAIL;
   if (SUCCEEDED(hr)) {
      D3DDDI_MAPGPUVIRTUALADDRESS map = {0};
      map.hPagingQueue = pD->Km.hPagingQueue;
      map.hAllocation = ai.hAllocation;
      map.SizeInPages = (ax->Size + 4095) / 4096;
      map.Protection.Write = 1;
      hr = pD->KTCallbacks.pfnMapGpuVirtualAddressCb(pD->hRTDevice.handle, &map);
      hr = tritonKmWaitPaging(&pD->Km, hr, map.PagingFenceValue);
      if (SUCCEEDED(hr) && !map.VirtualAddress)
         hr = E_FAIL;
   }
   if (SUCCEEDED(hr))
      return ai.hAllocation;

   /* Deallocate through VidMm, which owns the mapping and residency reference. */
   D3DDDICB_DEALLOCATE release = {0};
   release.NumAllocations = 1;
   release.HandleList = &ai.hAllocation;
   HRESULT cleanup = pD->KTCallbacks.pfnDeallocateCb(pD->hRTDevice.handle, &release);
   TR_LOG("vgpu: blt source: paging prep failed 0x%08lx, deallocate 0x%08lx",
          (unsigned long)hr, (unsigned long)cleanup);
   return 0;
}
"""
    return src[:start] + allocation + src[end:]


def prepare_framebuffer_readback(src: str) -> str:
    # The upstream worker read cached Map pointers after Unmap. MaliBridge may
    # discard that shadow at Unmap, and a fence timeout cannot make its bytes valid.
    start = src.index("/* Frames of the display primaries reach the host display")
    end = src.index("/* HKLM\\SOFTWARE\\vgpu  Scanout", start)
    src = src[:start] + """/* Serialize the process-wide framebuffer staging object across devices. */
static SRWLOCK uavf_fb_lock = SRWLOCK_INIT;
static struct {
   PTRITON_DEVICE dev;
   ID3D11Texture2D *staging;
   UINT width, height;
   DXGI_FORMAT format;
   bool need_full;
} vgpu_fb;

""" + src[end:]
    start = src.index("/* HKLM\\SOFTWARE\\vgpu FbAsync")
    end = src.index("/* HKLM\\SOFTWARE\\vgpu TearCheck", start)
    src = src[:start] + src[end:]
    start = src.index("static DWORD WINAPI\nvgpu_fb_worker(")
    end = src.index("/* Called from DestroyDevice", start)
    src = src[:start] + """static void
vgpu_fb_reset(void)
{
   if (vgpu_fb.staging)
      ID3D11Texture2D_Release(vgpu_fb.staging);
   memset(&vgpu_fb, 0, sizeof(vgpu_fb));
}

""" + src[end:]
    start = src.index("/* Ring textures (persistently mapped:")
    end = src.index("/* Copies the changed part of the frame", start)
    src = src[:start] + """void
vgpuFbFrameBegin(PTRITON_DEVICE pD)
{
   (void)pD; /* The synchronous readback has no deferred Blt protocol. */
}

""" + src[end:]
    destroy = "   if (vgpu_fb.dev == pD)\n      vgpu_fb_reset();"
    if src.count(destroy) != 1:
        raise SystemExit("Unexpected Triton framebuffer teardown")
    src = src.replace(destroy, "   AcquireSRWLockExclusive(&uavf_fb_lock);\n" + destroy +
                      "\n   ReleaseSRWLockExclusive(&uavf_fb_lock);", 1)
    start = src.index("void\nvgpuFbPresent(PTRITON_DEVICE")
    end = src.index("/* ---- blt-model windowed presents", start)
    present = src[start:end]
    present = present.replace("void\nvgpuFbPresent(", "static void\nuavf_copy_framebuffer(", 1)
    direct = "   if (uavf_avf_direct_present(pD, src))\n      return;\n"
    if present.count(direct) != 1:
        raise SystemExit("Unexpected Triton framebuffer presentation hook")
    present = present.replace(direct, "", 1)
    start_async = present.index("      vgpu_fb.async =")
    end_async = present.index("   /* bounding box", start_async)
    present = present[:start_async] + "   }\n\n" + present[end_async:]
    old = "   if (vgpu_fb.async && vgpu_fb_async_present(pD, src, x0, y0, x1, y1))\n      return;\n\n"
    if present.count(old) != 1:
        raise SystemExit("Unexpected Triton async framebuffer dispatch")
    present = present.replace(old, "", 1)
    old = "   if (d.SampleDesc.Count != 1)\n      return;"
    if present.count(old) != 1:
        raise SystemExit("Unexpected Triton framebuffer format admission")
    present = present.replace(old, """   if (d.SampleDesc.Count != 1 ||
       (d.Format != DXGI_FORMAT_B8G8R8A8_UNORM && d.Format != DXGI_FORMAT_B8G8R8A8_UNORM_SRGB &&
        d.Format != DXGI_FORMAT_B8G8R8X8_UNORM && d.Format != DXGI_FORMAT_B8G8R8X8_UNORM_SRGB))
      return; /* The classic framebuffer consumes BGR byte order. */""", 1)
    sample = "   QueryPerformanceCounter(&t[1]);\n"
    if present.count(sample) != 1:
        raise SystemExit("Unexpected Triton framebuffer sample point")
    present = present.replace(sample, sample + """   if (!m.pData || (SIZE_T)m.RowPitch < (SIZE_T)x1 * 4) {
      ID3D11DeviceContext1_Unmap(pD->pCtx1, (ID3D11Resource *)vgpu_fb.staging, 0);
      vgpu_fb.need_full = true;
      return;
   }
   // Coarse coverage of the mapped primary region, before the capture service.
   static DWORD last_sample;
   DWORD now = GetTickCount();
   if (!last_sample || now - last_sample >= 1000) {
      UINT nonblack = 0;
      for (LONG y = 0; y < 8; y++) {
         const SIZE_T row = (SIZE_T)(y0 + (2 * y + 1) * (y1 - y0) / 16) * m.RowPitch;
         for (LONG x = 0; x < 8; x++) {
            const SIZE_T col = (SIZE_T)(x0 + (2 * x + 1) * (x1 - x0) / 16) * 4;
            const uint8_t *p = (const uint8_t *)m.pData + row + col;
            nonblack += (p[0] | p[1] | p[2]) != 0;
         }
      }
      TR_LOG("uavf: primary CPU readback %ux%u fmt=%u region=%ld,%ld-%ld,%ld nonblack=%u/64",
             d.Width, d.Height, (UINT)d.Format, x0, y0, x1, y1, nonblack);
      last_sample = now;
   }
""", 1)
    return src[:start] + present + """void
vgpuFbPresent(PTRITON_DEVICE pD, PTRITON_RESOURCE src, const RECT *rects, UINT nrects)
{
   if (!src->pResource || !pD->pDev1 || !pD->pCtx1 || vgpu_blob_scanout())
      return;
   if (uavf_avf_direct_present(pD, src))
      return;
   AcquireSRWLockExclusive(&uavf_fb_lock);
   uavf_copy_framebuffer(pD, src, rects, nrects);
   ReleaseSRWLockExclusive(&uavf_fb_lock);
}

""" + src[end:]


def main() -> None:
    if len(sys.argv) == 4 and sys.argv[1] in ("--dxgi", "--km"):
        src = Path(sys.argv[2]).read_text(encoding="utf-8")
        prepare = prepare_dxgi if sys.argv[1] == "--dxgi" else require_paging_fence
        Path(sys.argv[3]).write_text(prepare(src), encoding="utf-8", newline="\n")
        return
    if len(sys.argv) != 3:
        raise SystemExit("Usage: prepare-uavfgpu-umd.py <vgpu_triton_backend.c> <out_uavf_triton_backend.c>")
    src = Path(sys.argv[1]).read_text(encoding="utf-8")
    src = src.replace('#include "npt_env.h"', '#include "npt_env.h"\n#include "npt_shared_texture.h"', 1)

    # 0. Do not advertise D3D12/DXIL when vkd3d_d3d12core.dll is not packaged
    old_probe = """      .caps_flags = TRITON_HOSTCAP_D3D12 | TRITON_HOSTCAP_DXIL,"""
    new_probe = """      .caps_flags = 0,"""
    if old_probe not in src:
        raise SystemExit("Could not find caps_flags in vgpu_triton_backend.c")
    src = src.replace(old_probe, new_probe, 1)

    # 1. Direct MaliBridge KMT handle export (no VirtIO-GPU PCI RES_INFO escape needed)
    old_export = """   uint32_t res_id = 0;
   uint64_t size = 0;
   if (!vgpu_kmt_res_info((D3DKMT_HANDLE)(uintptr_t)share, &res_id, &size))
      return false;

   desc->blob_id = res_id;"""
    new_export = """   /* MaliBridge exports a global host-side KMT handle (0x40000001+) directly from
    * vkGetMemoryWin32HandleKHR backed by a host dma-buf fd on the Android GPU.
    * No VirtIO-GPU PCI KMD RES_INFO escape is needed. */
   uint32_t res_id = (uint32_t)(uintptr_t)share;
   uint64_t size = 0;
   if (res_id < 0x40000000u) {
      if (!vgpu_kmt_res_info((D3DKMT_HANDLE)(uintptr_t)share, &res_id, &size))
         return false;
   }

   desc->blob_id = res_id;"""
    if old_export not in src:
        raise SystemExit("Could not find export block in vgpu_triton_backend.c")
    src = src.replace(old_export, new_export, 1)
    start = src.index("/* Row pitch / offset of a shared texture")
    end = src.index("/* A private D3DKMT device", start)
    src = src[:start] + """/* Optimal tiling has no CPU row pitch. Use the real Vulkan image
 * requirements for KMT metadata, including compressed and alpha-only images. */
static bool
uavf_shared_image_info(IUnknown *tex, uint64_t *size, uint64_t *pitch, uint64_t *offset)
{
   vgpu_interop_surface *surface = NULL;
   if (FAILED(tex->lpVtbl->QueryInterface(tex, &vgpu_IID_IDXGIVkInteropSurface,
                                         (void **)&surface)))
      return false;
   VkImage image = VK_NULL_HANDLE;
   VkImageCreateInfo info = { .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO };
   vgpu_interop *device = NULL;
   if (SUCCEEDED(surface->lpVtbl->GetVulkanImageInfo(surface, &image, NULL, &info)) &&
       image && SUCCEEDED(surface->lpVtbl->GetDevice(surface, &device)) && device) {
      VkInstance instance;
      VkPhysicalDevice physical;
      VkDevice logical;
      ((void(STDMETHODCALLTYPE *)(vgpu_interop *, VkInstance *, VkPhysicalDevice *, VkDevice *))
         device->lpVtbl->GetVulkanHandles)(device, &instance, &physical, &logical);
      HMODULE loader = GetModuleHandleA("vulkan-1.dll");
      PFN_vkGetInstanceProcAddr gipa = loader ?
         (PFN_vkGetInstanceProcAddr)(void *)GetProcAddress(loader, "vkGetInstanceProcAddr") : NULL;
      PFN_vkGetDeviceProcAddr gdpa = gipa ?
         (PFN_vkGetDeviceProcAddr)gipa(instance, "vkGetDeviceProcAddr") : NULL;
      if (gdpa && logical) {
         PFN_vkGetImageMemoryRequirements get_requirements =
            (PFN_vkGetImageMemoryRequirements)gdpa(logical, "vkGetImageMemoryRequirements");
         VkMemoryRequirements requirements = { 0 };
         if (get_requirements)
            get_requirements(logical, image, &requirements);
         if (!*size)
            *size = requirements.size;

         if (info.tiling == VK_IMAGE_TILING_LINEAR ||
             info.tiling == VK_IMAGE_TILING_DRM_FORMAT_MODIFIER_EXT) {
            PFN_vkGetImageSubresourceLayout get_layout =
               (PFN_vkGetImageSubresourceLayout)gdpa(logical, "vkGetImageSubresourceLayout");
            VkImageSubresource subresource = {
               info.tiling == VK_IMAGE_TILING_LINEAR ? VK_IMAGE_ASPECT_COLOR_BIT :
                                                      VK_IMAGE_ASPECT_MEMORY_PLANE_0_BIT_EXT,
               0, 0
            };
            VkSubresourceLayout layout = { 0 };
            if (get_layout)
               get_layout(logical, image, &subresource, &layout);
            *pitch = layout.rowPitch;
            *offset = layout.offset;
         }
      }
      device->lpVtbl->Release(device);
   }
   surface->lpVtbl->Release(surface);
   return *size != 0;
}

""" + src[end:]
    start = src.index("   desc->allocation_size = size;")
    end = src.index("   desc->planes[0].offset = offset;", start)
    src = src[:start] + """   uint64_t pitch = 0, offset = 0;
   if (!d3d12 && !uavf_shared_image_info(tex, &size, &pitch, &offset))
      return false;
   if (!size)
      return false;
   desc->allocation_size = size;
   desc->plane_count = 1;
   desc->texture_layout = 0;
""" + src[end:]

    # 2. Direct GPU-to-GPU AHB SurfaceControl presentation and device teardown.
    old_destroy = """void
vgpuFbDeviceDestroy(PTRITON_DEVICE pD)
{"""
    new_destroy = """static void uavf_ahb_device_destroy(PTRITON_DEVICE device);

void
vgpuFbDeviceDestroy(PTRITON_DEVICE pD)
{
   uavf_ahb_device_destroy(pD);"""
    if old_destroy not in src:
        raise SystemExit("Could not find vgpuFbDeviceDestroy in vgpu_triton_backend.c")
    src = src.replace(old_destroy, new_destroy, 1)

    old_present = """void
vgpuFbPresent(PTRITON_DEVICE pD, PTRITON_RESOURCE src, const RECT *rects, UINT nrects)
{
   if (!src->pResource || !pD->pDev1 || !pD->pCtx1 || vgpu_blob_scanout())
      return;"""

    direct_present_helper = """/* ---- U-AVF MaliBridge direct GPU-to-GPU AHB SurfaceControl present ---- */
typedef VkResult (*PFN_uavf_avf_wsi_create_raw)(VkDevice, uint32_t, uint32_t, VkFormat, VkImageUsageFlags, VkImage, VkImage *);
typedef VkResult (*PFN_uavf_avf_wsi_acquire_raw)(VkDevice, uint32_t, uint32_t, VkImage, uint32_t, VkSemaphore, VkFence, VkImage *);
typedef VkResult (*PFN_uavf_avf_wsi_present_raw)(VkDevice, VkImage, VkQueue, VkSemaphore);
typedef VkResult (*PFN_uavf_avf_wsi_retire_raw)(VkDevice, VkImage);

static INIT_ONCE uavf_ahb_cs_once = INIT_ONCE_STATIC_INIT;
static CRITICAL_SECTION uavf_ahb_cs;
static BOOL CALLBACK uavf_ahb_cs_init(PINIT_ONCE o, PVOID p, PVOID *c)
{
   (void)o; (void)p; (void)c;
   InitializeCriticalSection(&uavf_ahb_cs);
   return TRUE;
}

struct uavf_ahb_state {
   struct uavf_ahb_state *next;
   PTRITON_DEVICE owner;
   CRITICAL_SECTION lock;
   VkDevice vkdev;
   vgpu_interop *interop;
   ID3D11Resource *source[3];
   VkCommandPool pool;
   VkCommandBuffer cmd[3];
   VkFence fence[3];
   VkSemaphore acq_sem[3];
   VkSemaphore done_sem[3];
   VkImage images[3];
   bool initialized[3];
   uint32_t frame_slot;
   uint32_t qfam;
   uint32_t width, height;
   VkFormat vk_fmt;
   bool swapchain_ok;
   PFN_uavf_avf_wsi_create_raw wsi_create;
   PFN_uavf_avf_wsi_acquire_raw wsi_acquire;
   PFN_uavf_avf_wsi_present_raw wsi_present;
   PFN_uavf_avf_wsi_retire_raw wsi_retire;
   PFN_vkCreateCommandPool create_pool;
   PFN_vkAllocateCommandBuffers alloc_cmd;
   PFN_vkResetCommandBuffer reset_cmd;
   PFN_vkBeginCommandBuffer begin_cmd;
   PFN_vkEndCommandBuffer end_cmd;
   PFN_vkCmdPipelineBarrier cmd_barrier;
   PFN_vkCmdCopyImage cmd_copy;
   PFN_vkQueueSubmit queue_submit;
   PFN_vkCreateFence create_fence;
   PFN_vkWaitForFences wait_fences;
   PFN_vkResetFences reset_fences;
   PFN_vkCreateSemaphore create_sem;
   PFN_vkDestroyCommandPool destroy_pool;
   PFN_vkDestroyFence destroy_fence;
   PFN_vkDestroySemaphore destroy_sem;
   PFN_vkDeviceWaitIdle wait_idle;
   bool init_tried;
   bool ready;
};

static struct uavf_ahb_state *uavf_ahb_devices;

static void
uavf_ahb_device_destroy(PTRITON_DEVICE device)
{
   InitOnceExecuteOnce(&uavf_ahb_cs_once, uavf_ahb_cs_init, NULL, NULL);
   EnterCriticalSection(&uavf_ahb_cs);
   struct uavf_ahb_state **link = &uavf_ahb_devices;
   while (*link && (*link)->owner != device)
      link = &(*link)->next;
   struct uavf_ahb_state *state = *link;
   if (state)
      *link = state->next;
   LeaveCriticalSection(&uavf_ahb_cs);
   if (!state)
      return;

   EnterCriticalSection(&state->lock);
   if (state->pool) {
      vgpu_interop *interop = state->interop;
      ((void(STDMETHODCALLTYPE *)(vgpu_interop *))interop->lpVtbl->LockSubmissionQueue)(interop);
      VkResult idle = state->wait_idle(state->vkdev);
      if (state->swapchain_ok && idle == VK_SUCCESS)
         state->wsi_retire(state->vkdev, state->images[0]);
      if (idle == VK_SUCCESS || idle == VK_ERROR_DEVICE_LOST) {
         for (unsigned i = 0; i < 3; i++) {
            if (state->fence[i]) state->destroy_fence(state->vkdev, state->fence[i], NULL);
            if (state->acq_sem[i]) state->destroy_sem(state->vkdev, state->acq_sem[i], NULL);
            if (state->done_sem[i]) state->destroy_sem(state->vkdev, state->done_sem[i], NULL);
         }
         state->destroy_pool(state->vkdev, state->pool, NULL);
      }
      ((void(STDMETHODCALLTYPE *)(vgpu_interop *))interop->lpVtbl->ReleaseSubmissionQueue)(interop);
      if (idle != VK_SUCCESS && idle != VK_ERROR_DEVICE_LOST) {
         /* Completion is unknown. Releasing external Vulkan resources here risks a use-after-free. */
         TR_LOG("uavf: direct AHB device drain failed (%d); retaining outstanding resources", (int)idle);
         LeaveCriticalSection(&state->lock);
         return;
      }
   }
   for (unsigned i = 0; i < 3; i++)
      if (state->source[i]) state->source[i]->lpVtbl->Release(state->source[i]);
   state->interop->lpVtbl->Release(state->interop);
   LeaveCriticalSection(&state->lock);
   DeleteCriticalSection(&state->lock);
   free(state);
}

static bool
uavf_ahb_ensure_swapchain(struct uavf_ahb_state *state, VkDevice vkdev,
                          uint32_t w, uint32_t h, VkFormat fmt, bool replace)
{
   if (!replace && state->swapchain_ok &&
       state->width == w && state->height == h && state->vk_fmt == fmt)
      return true;

   VkImage old_token = state->swapchain_ok ? state->images[0] : VK_NULL_HANDLE;
   VkImage new_imgs[3] = { 0, 0, 0 };
   VkImageUsageFlags usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
   VkResult cr = state->wsi_create(vkdev, w, h, fmt, usage, old_token, new_imgs);
   if (old_token && state->wsi_retire)
      state->wsi_retire(vkdev, old_token);
   if (cr != VK_SUCCESS || !new_imgs[0]) {
      TR_LOG("uavf: direct AHB wsi_create(%ux%u fmt=%d) failed cr=%d", w, h, (int)fmt, (int)cr);
      state->swapchain_ok = false;
      memset(state->images, 0, sizeof(state->images));
      return false;
   }
   for (int i = 0; i < 3; i++) {
      state->images[i] = new_imgs[i];
      state->initialized[i] = false;
   }
   state->width = w;
   state->height = h;
   state->vk_fmt = fmt;
   state->swapchain_ok = true;
   TR_LOG("uavf: direct AHB WSI swapchain created (%ux%u fmt=%d usage=0x%x)", w, h, (int)fmt, (unsigned)usage);
   return true;
}

static bool
uavf_avf_direct_present(PTRITON_DEVICE pD, PTRITON_RESOURCE src)
{
   if (!src || !src->pResource || !src->IsPresentable)
      return false;

   ID3D11Texture2D *tex = NULL;
   if (FAILED(src->pResource->lpVtbl->QueryInterface(src->pResource, &IID_ID3D11Texture2D,
            (void **)&tex)) || !tex)
      return false;
   D3D11_TEXTURE2D_DESC d;
   ID3D11Texture2D_GetDesc(tex, &d);
   ID3D11Texture2D_Release(tex);
   if (d.SampleDesc.Count != 1 || !d.Width || !d.Height)
      return false;
   VkFormat vk_fmt;
   switch (d.Format) {
   case DXGI_FORMAT_B8G8R8A8_UNORM:
   case DXGI_FORMAT_B8G8R8X8_UNORM:
   case DXGI_FORMAT_B8G8R8A8_UNORM_SRGB:
      vk_fmt = VK_FORMAT_B8G8R8A8_UNORM;
      break;
   case DXGI_FORMAT_R8G8B8A8_UNORM:
   case DXGI_FORMAT_R8G8B8A8_UNORM_SRGB:
      vk_fmt = VK_FORMAT_R8G8B8A8_UNORM;
      break;
   default:
      TR_LOG("uavf: primary AHB present unsupported DXGI format %u", (unsigned)d.Format);
      return false;
   }

   vgpu_interop_surface *surf = NULL;
   if (FAILED(src->pResource->lpVtbl->QueryInterface(src->pResource, &vgpu_IID_IDXGIVkInteropSurface, (void **)&surf)) || !surf)
      return false;

   VkImage src_img = VK_NULL_HANDLE;
   VkImageLayout src_layout = VK_IMAGE_LAYOUT_UNDEFINED;
   VkImageCreateInfo src_info = { .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO };
   vgpu_interop *interop = NULL;
   bool ok = false;

   HRESULT image_hr = surf->lpVtbl->GetVulkanImageInfo(surf, &src_img, &src_layout, &src_info);
   VkFormat srgb = vk_fmt == VK_FORMAT_B8G8R8A8_UNORM ? VK_FORMAT_B8G8R8A8_SRGB : VK_FORMAT_R8G8B8A8_SRGB;
   /* Preserve the output's encoded bytes. Blitting from sRGB to UNORM can apply
    * a color conversion here, before Android interprets the desktop as sRGB. */
   if (SUCCEEDED(image_hr) && src_img && (src_info.format == vk_fmt || src_info.format == srgb) &&
       src_layout != VK_IMAGE_LAYOUT_UNDEFINED && src_layout != VK_IMAGE_LAYOUT_PREINITIALIZED &&
       src_info.imageType == VK_IMAGE_TYPE_2D && src_info.samples == VK_SAMPLE_COUNT_1_BIT &&
       src_info.extent.width == d.Width && src_info.extent.height == d.Height &&
       src_info.arrayLayers == 1 && (src_info.usage & VK_IMAGE_USAGE_TRANSFER_SRC_BIT) &&
       SUCCEEDED(surf->lpVtbl->GetDevice(surf, &interop)) && interop) {
      /* Flush pending DXVK D3D11 rendering commands into Vulkan queue */
      ((void(STDMETHODCALLTYPE *)(vgpu_interop *))interop->lpVtbl->FlushRenderingCommands)(interop);

      VkInstance inst = VK_NULL_HANDLE;
      VkPhysicalDevice pd = VK_NULL_HANDLE;
      VkDevice vkdev = VK_NULL_HANDLE;
      ((void(STDMETHODCALLTYPE *)(vgpu_interop *, VkInstance *, VkPhysicalDevice *, VkDevice *))
         interop->lpVtbl->GetVulkanHandles)(interop, &inst, &pd, &vkdev);

      VkQueue queue = VK_NULL_HANDLE;
      uint32_t qfam = 0;
      ((void(STDMETHODCALLTYPE *)(vgpu_interop *, VkQueue *, uint32_t *))
         interop->lpVtbl->GetSubmissionQueue)(interop, &queue, &qfam);

      if (vkdev && queue) {
         InitOnceExecuteOnce(&uavf_ahb_cs_once, uavf_ahb_cs_init, NULL, NULL);
         EnterCriticalSection(&uavf_ahb_cs);

         struct uavf_ahb_state *state = uavf_ahb_devices;
         while (state && state->owner != pD)
            state = state->next;
         if (!state) {
            state = calloc(1, sizeof(*state));
            if (!state) {
               LeaveCriticalSection(&uavf_ahb_cs);
               goto release_interop;
            }
            state->owner = pD;
            InitializeCriticalSection(&state->lock);
            state->interop = interop;
            interop->lpVtbl->AddRef(interop);
            state->next = uavf_ahb_devices;
            uavf_ahb_devices = state;
         }
         EnterCriticalSection(&state->lock);
         LeaveCriticalSection(&uavf_ahb_cs);
         if (!state->init_tried) {
            state->init_tried = true;
            state->vkdev = vkdev;
            state->qfam = qfam;
            HMODULE mb = GetModuleHandleA("vulkan_malibridge.dll");
            if (mb) {
               state->wsi_create  = (PFN_uavf_avf_wsi_create_raw)(void *)GetProcAddress(mb, "uavf_avf_wsi_create_raw");
               state->wsi_acquire = (PFN_uavf_avf_wsi_acquire_raw)(void *)GetProcAddress(mb, "uavf_avf_wsi_acquire_raw");
               state->wsi_present = (PFN_uavf_avf_wsi_present_raw)(void *)GetProcAddress(mb, "uavf_avf_wsi_present_raw");
               state->wsi_retire  = (PFN_uavf_avf_wsi_retire_raw)(void *)GetProcAddress(mb, "uavf_avf_wsi_retire_raw");
            }
            HMODULE vk = GetModuleHandleA("vulkan-1.dll");
            PFN_vkGetInstanceProcAddr gipa = vk ? (PFN_vkGetInstanceProcAddr)(void *)GetProcAddress(vk, "vkGetInstanceProcAddr") : NULL;
            PFN_vkGetDeviceProcAddr gdpa = gipa ? (PFN_vkGetDeviceProcAddr)gipa(inst, "vkGetDeviceProcAddr") : NULL;
            if (state->wsi_create && state->wsi_acquire && state->wsi_present && gdpa) {
               state->create_pool  = (PFN_vkCreateCommandPool)gdpa(vkdev, "vkCreateCommandPool");
               state->alloc_cmd    = (PFN_vkAllocateCommandBuffers)gdpa(vkdev, "vkAllocateCommandBuffers");
               state->reset_cmd    = (PFN_vkResetCommandBuffer)gdpa(vkdev, "vkResetCommandBuffer");
               state->begin_cmd    = (PFN_vkBeginCommandBuffer)gdpa(vkdev, "vkBeginCommandBuffer");
               state->end_cmd      = (PFN_vkEndCommandBuffer)gdpa(vkdev, "vkEndCommandBuffer");
               state->cmd_barrier  = (PFN_vkCmdPipelineBarrier)gdpa(vkdev, "vkCmdPipelineBarrier");
               state->cmd_copy     = (PFN_vkCmdCopyImage)gdpa(vkdev, "vkCmdCopyImage");
               state->queue_submit = (PFN_vkQueueSubmit)gdpa(vkdev, "vkQueueSubmit");
               state->create_fence = (PFN_vkCreateFence)gdpa(vkdev, "vkCreateFence");
               state->wait_fences  = (PFN_vkWaitForFences)gdpa(vkdev, "vkWaitForFences");
               state->reset_fences = (PFN_vkResetFences)gdpa(vkdev, "vkResetFences");
               state->create_sem   = (PFN_vkCreateSemaphore)gdpa(vkdev, "vkCreateSemaphore");
               state->destroy_pool  = (PFN_vkDestroyCommandPool)gdpa(vkdev, "vkDestroyCommandPool");
               state->destroy_fence = (PFN_vkDestroyFence)gdpa(vkdev, "vkDestroyFence");
               state->destroy_sem   = (PFN_vkDestroySemaphore)gdpa(vkdev, "vkDestroySemaphore");
               state->wait_idle     = (PFN_vkDeviceWaitIdle)gdpa(vkdev, "vkDeviceWaitIdle");
               if (state->create_pool && state->alloc_cmd && state->cmd_copy &&
                   state->queue_submit && state->create_fence && state->create_sem &&
                   state->wait_fences && state->reset_fences && state->reset_cmd &&
                   state->begin_cmd && state->end_cmd && state->cmd_barrier &&
                   state->destroy_pool && state->destroy_fence && state->destroy_sem &&
                   state->wait_idle && state->wsi_retire) {
                  VkCommandPoolCreateInfo pci = {
                     .sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO,
                     .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT,
                     .queueFamilyIndex = qfam,
                  };
                  if (state->create_pool(vkdev, &pci, NULL, &state->pool) == VK_SUCCESS) {
                     VkCommandBufferAllocateInfo cai = {
                        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,
                        .commandPool = state->pool,
                        .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY,
                        .commandBufferCount = 3,
                     };
                     VkFenceCreateInfo fci = {
                        .sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO,
                        .flags = VK_FENCE_CREATE_SIGNALED_BIT,
                     };
                     VkSemaphoreCreateInfo sci = {
                        .sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO,
                     };
                     bool all_ok = state->alloc_cmd(vkdev, &cai, state->cmd) == VK_SUCCESS;
                     for (int i = 0; i < 3 && all_ok; i++) {
                        all_ok = state->create_fence(vkdev, &fci, NULL, &state->fence[i]) == VK_SUCCESS &&
                                 state->create_sem(vkdev, &sci, NULL, &state->acq_sem[i]) == VK_SUCCESS &&
                                 state->create_sem(vkdev, &sci, NULL, &state->done_sem[i]) == VK_SUCCESS;
                     }
                     if (all_ok) {
                        state->ready = true;
                        TR_LOG("uavf: direct AHB WSI present initialized (%ux%u fmt=%u)", d.Width, d.Height, (unsigned)d.Format);
                     }
                  }
               }
            }
         }

         if (state->ready && state->vkdev == vkdev && state->qfam == qfam) {
            uint32_t fi = state->frame_slot % 3u;
            VkResult wr = state->wait_fences(vkdev, 1, &state->fence[fi], VK_TRUE, 1000000000ULL);
            if (wr != VK_SUCCESS) {
               TR_LOG("uavf: direct AHB slot %u fence wait failed %d", fi, (int)wr);
               goto release_ahb_lock;
            }
            if (state->source[fi]) {
               state->source[fi]->lpVtbl->Release(state->source[fi]);
               state->source[fi] = NULL;
            }
            /* Retiring the old pool can wait for the submission queue as well. */
            ((void(STDMETHODCALLTYPE *)(vgpu_interop *))interop->lpVtbl->LockSubmissionQueue)(interop);
            if (uavf_ahb_ensure_swapchain(state, vkdev, d.Width, d.Height, vk_fmt, false)) {

               VkImage dst_img = VK_NULL_HANDLE;
               VkResult ar = state->wsi_acquire(vkdev, d.Width, d.Height,
                  state->images[0], 16, state->acq_sem[fi], VK_NULL_HANDLE, &dst_img);
               if (ar == VK_ERROR_OUT_OF_DATE_KHR) {
                  if (uavf_ahb_ensure_swapchain(state, vkdev, d.Width, d.Height, vk_fmt, true)) {
                     ar = state->wsi_acquire(vkdev, d.Width, d.Height,
                        state->images[0], 16, state->acq_sem[fi], VK_NULL_HANDLE, &dst_img);
                  }
               }

               if (ar == VK_SUCCESS && dst_img) {
                  int img_idx = -1;
                  for (int si = 0; si < 3; si++) {
                     if (state->images[si] == dst_img) { img_idx = si; break; }
                  }
                  if (img_idx < 0) {
                     ar = VK_ERROR_UNKNOWN;
                     goto fail_acquired_image;
                  }
                  bool reused = state->initialized[img_idx];
                  ar = state->reset_cmd(state->cmd[fi], 0);
                  if (ar != VK_SUCCESS) goto fail_acquired_image;

                  VkCommandBufferBeginInfo bi = {
                     .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO,
                     .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT,
                  };
                  ar = state->begin_cmd(state->cmd[fi], &bi);
                  if (ar != VK_SUCCESS) goto fail_acquired_image;

                  VkImageMemoryBarrier pre[2] = {
                     {
                        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                        .srcAccessMask = VK_ACCESS_MEMORY_WRITE_BIT,
                        .dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
                        .oldLayout = src_layout,
                        .newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                        .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                        .image = src_img,
                        .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                     },
                     {
                        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                        .srcAccessMask = 0,
                        .dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
                        .oldLayout = reused ? VK_IMAGE_LAYOUT_GENERAL : VK_IMAGE_LAYOUT_UNDEFINED,
                        .newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                        .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                        .image = dst_img,
                        .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                     },
                  };
                  state->cmd_barrier(state->cmd[fi],
                     VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                     0, 0, NULL, 0, NULL, 2, pre);

                  VkImageCopy copy = {
                     .srcSubresource = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1 },
                     .dstSubresource = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1 },
                     .extent = { d.Width, d.Height, 1 },
                  };
                  state->cmd_copy(state->cmd[fi],
                     src_img, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                     dst_img, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                     1, &copy);

                  VkImageMemoryBarrier post[2] = {
                     {
                        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                        .srcAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
                        .dstAccessMask = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT,
                        .oldLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        .newLayout = src_layout,
                        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                        .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                        .image = src_img,
                        .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                     },
                     {
                        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                        .srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
                        .dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
                        .oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        .newLayout = VK_IMAGE_LAYOUT_GENERAL,
                        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                        .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                        .image = dst_img,
                        .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                     },
                  };
                  state->cmd_barrier(state->cmd[fi],
                     VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                     0, 0, NULL, 0, NULL, 2, post);

                  ar = state->end_cmd(state->cmd[fi]);
                  if (ar != VK_SUCCESS) goto fail_acquired_image;

                  VkPipelineStageFlags wait_stage = VK_PIPELINE_STAGE_TRANSFER_BIT;
                  VkSubmitInfo si = {
                     .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO,
                     .waitSemaphoreCount = 1,
                     .pWaitSemaphores = &state->acq_sem[fi],
                     .pWaitDstStageMask = &wait_stage,
                     .commandBufferCount = 1,
                     .pCommandBuffers = &state->cmd[fi],
                     .signalSemaphoreCount = 1,
                     .pSignalSemaphores = &state->done_sem[fi],
                  };
                  ar = state->reset_fences(vkdev, 1, &state->fence[fi]);
                  if (ar != VK_SUCCESS) goto fail_acquired_image;
                  ar = state->queue_submit(queue, 1, &si, state->fence[fi]);
                  if (ar != VK_SUCCESS) goto fail_acquired_image;
                  /* DXVK does not track the use of this texture by our raw Vulkan submission. */
                  state->source[fi] = src->pResource;
                  state->source[fi]->lpVtbl->AddRef(state->source[fi]);

                  state->initialized[img_idx] = true;
                  ar = state->wsi_present(vkdev, dst_img, queue, state->done_sem[fi]);
                  if (ar != VK_SUCCESS && ar != VK_SUBOPTIMAL_KHR) goto fail_acquired_image;
                  state->frame_slot++;
                  ok = true;
                  goto release_queue;

fail_acquired_image:
                  /* An acquired image or signaled binary semaphore might still belong to this frame. */
                  TR_LOG("uavf: direct AHB frame aborted slot=%u result=%d", fi, (int)ar);
                  state->ready = false;
                  if (state->wsi_retire)
                     state->wsi_retire(vkdev, state->images[0]);
                  state->swapchain_ok = false;
               } else if (ar == VK_NOT_READY) {
                  ok = true; /* frame paced by SurfaceFlinger; do not fall back to CPU readback */
               } else {
                  static LONG acq_logged = 0;
                  if (InterlockedIncrement(&acq_logged) <= 8)
                     TR_LOG("uavf: direct AHB acquire failed ar=%d img=%p", (int)ar, (void *)dst_img);
               }
            }
release_queue:
            ((void(STDMETHODCALLTYPE *)(vgpu_interop *))interop->lpVtbl->ReleaseSubmissionQueue)(interop);
         }
release_ahb_lock:
         LeaveCriticalSection(&state->lock);
      }
release_interop:
      interop->lpVtbl->Release(interop);
   }
   surf->lpVtbl->Release(surf);
   return ok;
}

void
vgpuFbPresent(PTRITON_DEVICE pD, PTRITON_RESOURCE src, const RECT *rects, UINT nrects)
{
   if (!src->pResource || !pD->pDev1 || !pD->pCtx1 || vgpu_blob_scanout())
      return;
   if (uavf_avf_direct_present(pD, src))
      return;"""

    if old_present not in src:
        raise SystemExit("Could not find vgpuFbPresent in vgpu_triton_backend.c")
    src = src.replace(old_present, direct_present_helper, 1)
    src = prepare_framebuffer_readback(src)

    # Submit the current surface with its own damage rectangles and keep the
    # final frame of an animation visible even when no further Present arrives.
    start = src.index("/* Pipelined synchronous blt presents")
    end = src.index("ULONGLONG\nvgpuMintAllocCookie(void)", start)
    src = src[:start] + src[end:]
    start = src.index("\nvgpuBltSource(PTRITON_DEVICE")
    prefix, blt = src[:start], src[start:]
    old_staging = """      if (FAILED(ID3D11Device1_CreateTexture2D(pD->pDev1, &sd, NULL, &src->pVgpuStaging)) ||
          FAILED(ID3D11Device1_CreateTexture2D(pD->pDev1, &sd, NULL, &src->pVgpuStagingPrev))) {"""
    if blt.count(old_staging) != 1:
        raise SystemExit("Unexpected Triton windowed staging allocation")
    blt = blt.replace(old_staging,
        "      if (FAILED(ID3D11Device1_CreateTexture2D(pD->pDev1, &sd, NULL, &src->pVgpuStaging))) {", 1)
    start = blt.index("   /* Pipelining: after a run of presents")
    end = blt.index("   D3D11_MAPPED_SUBRESOURCE m;", start)
    blt = blt[:start] + """   ID3D11Texture2D *readback = src->pVgpuStaging;
   ID3D11DeviceContext1_CopySubresourceRegion(pD->pCtx1, (ID3D11Resource *)readback, 0, 0, 0, 0,
                                              copy_src, 0, NULL);
""" + blt[end:]
    unlock = """      pD->KTCallbacks.pfnUnlockCb(pD->hRTDevice.handle, &unlock);
      ret = coherent;"""
    if blt.count(unlock) != 1:
        raise SystemExit("Unexpected Triton windowed staging unlock")
    blt = blt.replace(unlock, """      hr = pD->KTCallbacks.pfnUnlockCb(pD->hRTDevice.handle, &unlock);
      if (SUCCEEDED(hr))
         ret = coherent;
      else
         TR_LOG("uavf: blt source unlock failed 0x%08lx", hr);""", 1)
    old = """   const bool swizzle = vgpu_is_rgba8(d.Format);
   if (d.SampleDesc.Count != 1 || (!swizzle && !vgpu_is_bgra8(d.Format))) {"""
    if blt.count(old) != 1:
        raise SystemExit("Unexpected Triton windowed Blt format check")
    blt = blt.replace(old, """   const bool alpha_only = d.Format == DXGI_FORMAT_A8_UNORM;
   const UINT pixel_bytes = alpha_only ? 1 : 4;
   const UINT format = npt_shared_texture_virgl_copy_format(d.Format);
   if (d.SampleDesc.Count != 1 || !format ||
       (!alpha_only && !vgpu_is_rgba8(d.Format) && !vgpu_is_bgra8(d.Format))) {""", 1)
    alloc_call = "vgpu_blt_coherent_alloc(pD, d.Width, d.Height)"
    if blt.count(alloc_call) != 1:
        raise SystemExit("Unexpected Triton windowed coherent allocation")
    blt = blt.replace(alloc_call, "vgpu_blt_coherent_alloc(pD, d.Width, d.Height, format, pixel_bytes)", 1)
    old = """      if (vgpu_tearcheck_enabled())
         vgpu_tearcheck"""
    if blt.count(old) != 1:
        raise SystemExit("Unexpected Triton windowed Blt tear check")
    blt = blt.replace(old, """      if (!alpha_only && vgpu_tearcheck_enabled())
         vgpu_tearcheck""", 1)
    start = blt.index("      const UINT row = d.Width * 4;")
    end = blt.index("      {\n         static LONG n;", start)
    blt = blt[:start] + """      // Allocation format and row width match the bytes exposed by DXVK.
      for (UINT y = 0; y < d.Height; y++) {
         const uint8_t *s = (const uint8_t *)m.pData + (SIZE_T)y * m.RowPitch;
         uint8_t *t = (uint8_t *)lock.pData + (SIZE_T)y * row;
         memcpy(t, s, row);
      }
""" + blt[end:]
    before_lock = "   QueryPerformanceCounter(&bt[1]);"
    if blt.count(before_lock) != 1:
        raise SystemExit("Unexpected Triton windowed Blt map timing")
    blt = blt.replace(before_lock, """   const SIZE_T row = (SIZE_T)d.Width * pixel_bytes;
   if (!m.pData || m.RowPitch < row) {
      ID3D11DeviceContext1_Unmap(pD->pCtx1, (ID3D11Resource *)readback, 0);
      return 0;
   }
""" + before_lock, 1)
    if blt.count("if (d.Width >= 2000 &&") != 1:
        raise SystemExit("Unexpected Triton windowed Blt pixel log")
    blt = blt.replace("if (d.Width >= 2000 &&", "if (!alpha_only && d.Width >= 2000 &&", 1)
    src = prefix + blt

    start = src.index("\nnpt_shared_texture_virgl_format(")
    prefix, formats = src[:start], src[start:]
    old = """   default:
      TR_LOG("vgpu: shared texture: unmapped DXGI format %u, assuming BGRA8", dxgi_format);
      return VIRGL_FORMAT_B8G8R8A8_UNORM;"""
    if formats.count(old) != 1 or formats.count("switch (dxgi_format) {") != 2:
        raise SystemExit("Unexpected Triton shared format table")
    formats = formats.replace(old, """   default:
      TR_LOG("uavf: no scanout encoding for DXGI format %u", dxgi_format);
      return VIRGL_FORMAT_NONE;""", 1)
    formats = formats.replace("switch (dxgi_format) {",
                              "switch (dxgi_format) {\n"
                              "   case DXGI_FORMAT_A8_UNORM: return VIRGL_FORMAT_A8_UNORM;")
    src = prefix + formats

    Path(sys.argv[2]).write_text(gate_coherent_blt_allocation(src), encoding="utf-8", newline="\n")
    print("PREPARE_UAVFGPU_UMD=PASS")


if __name__ == "__main__":
    main()
