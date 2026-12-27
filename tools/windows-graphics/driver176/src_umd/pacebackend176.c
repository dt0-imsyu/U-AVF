/*
 * vgpu D3D10/11 UMD backend for Triton's DDI layer (osy/virtio-win-mesa
 * src/virtio/neptune/triton, MIT).
 *
 * Triton translates the WDDM D3D10/11 DDI onto an in-process ID3D11Device.
 * Upstream that device is Neptune (D3D11 remoted to a modified host); here it
 * is DXVK (dxvk_d3d11.dll + dxvk_dxgi.dll, D3D11 -> Vulkan) running on the
 * Venus Vulkan ICD of the same adapter, so the host stays stock QEMU.
 *
 * This file provides the handful of Neptune symbols the Triton D3D10/11 files
 * link against, including cross-process sharing (tritonSharedBridge*).
 */

#include <stdbool.h>
#include <stdint.h>
#include <string.h>

#include "triton.h"
#include "qa145-samples.h" /* windows, winternl, d3dkmthk, d3d10umddi, d3d11_3/4, dxgiddi */
#include "triton_log.h"
#include "qa46_ring_policy.h"
static inline void q62log(const char*);
#define QA62_TR(fmt,...) do { char row62[500]; if(_snprintf_s(row62,sizeof row62,_TRUNCATE,"QA62 " fmt "\r\n",__VA_ARGS__)>0)q62log(row62); }while(0)
#include "qa62_ring_metrics.h"
#include "tritonSharedBridge.h"
#include "npt_env.h"
#include "npt_shared_texture.h"
#include "virtio-gpu/virgl_hw.h"
#include "vgpu_blt.h"
#include <vulkan/vulkan.h>

static inline void q62log(const char *line)
{
    
    HANDLE h = CreateFileA("C:\\Windows\\Temp\\uavf_umd.log", FILE_APPEND_DATA | FILE_READ_ATTRIBUTES,
                           FILE_SHARE_READ | FILE_SHARE_WRITE, NULL, OPEN_ALWAYS,
                           FILE_FLAG_OPEN_REPARSE_POINT, NULL);
    if (h == INVALID_HANDLE_VALUE) return;
    BY_HANDLE_FILE_INFORMATION info;
    if (GetFileType(h) == FILE_TYPE_DISK && GetFileInformationByHandle(h, &info) &&
        !(info.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT)) &&
        !info.nFileSizeHigh && info.nFileSizeLow < 16u * 1024u * 1024u - 600) {
        char record[600];
        int size = _snprintf_s(record, sizeof(record), _TRUNCATE, "[%llu pid=%lu tid=%lu] %s",
                              (unsigned long long)GetTickCount64(), (unsigned long)GetCurrentProcessId(),
                              (unsigned long)GetCurrentThreadId(), line);
        DWORD written;
        if (size > 0) WriteFile(h, record, (DWORD)size, &written, NULL);
    }
    CloseHandle(h);
}

static volatile LONG q62cnt[8],q62last;
static void q62present(unsigned slot,UINT w,UINT h,LONG ms){
 LONG now=(LONG)GetTickCount64();
 InterlockedIncrement(q62cnt+slot);
 if(slot==2||slot==3){
  if(w==1920&&h==1200)InterlockedIncrement(q62cnt+slot+2);
  InterlockedExchangeAdd(q62cnt+slot+4,ms);
 }
 LONG last=InterlockedCompareExchange(&q62last,0,0);
 if((DWORD)now-(DWORD)last>=1500&&InterlockedCompareExchange(&q62last,now,last)==last){
  char line[320];
  int n=_snprintf_s(line,sizeof line,_TRUNCATE,
   "QA62_CONSUMER accepted=%ld fallback=%ld fb=%ld blt=%ld native_fb=%ld native_blt=%ld fb_ms=%ld blt_ms=%ld\r\n",
   q62cnt[0],q62cnt[1],q62cnt[2],q62cnt[3],q62cnt[4],q62cnt[5],q62cnt[6],q62cnt[7]);
  if(n>0)q62log(line);
 }

}

static HMODULE g_self;

BOOL WINAPI DllMain(HINSTANCE hInst, DWORD fdwReason, LPVOID lpvReserved)
{
   (void)lpvReserved;
   if (fdwReason == DLL_PROCESS_ATTACH) {
      g_self = hInst;
      DisableThreadLibraryCalls(hInst);
      TR_LOG("vgpu UMD (Triton DDI + DXVK) DLL_PROCESS_ATTACH");
   }
   return TRUE;
}

/* ---- env / host workarounds ---------------------------------------------- */

struct npt_env npt_env;

void
npt_env_init(void)
{
}

/* DXVK on Venus needs none of Neptune's per-host-backend shader rewrites. */
uint32_t
npt_host_workaround_flags(void)
{
   return 0;
}

/* ---- device factory ------------------------------------------------------ */

typedef HRESULT(WINAPI *PFN_D3D11_CREATE_DEVICE_DXVK)(
   IDXGIAdapter *, D3D_DRIVER_TYPE, HMODULE, UINT, const D3D_FEATURE_LEVEL *,
   UINT, UINT, ID3D11Device **, D3D_FEATURE_LEVEL *, ID3D11DeviceContext **);

/* Flat DIRID 13 multi-arch DriverStore layout (zero subfolders, 100% Run-From-DriverStore):
 *  - ARM64 (from ARM64X %13%\):   dxvk_d3d11.dll, dxvk_dxgi.dll, vulkan-1.dll, vulkan_malibridge.dll
 *  - ARM64EC (from ARM64X %13%\): ec_dxvk_d3d11.dll, ec_dxvk_dxgi.dll, ec_vulkan-1.dll, ec_vulkan_malibridge.dll
 *  - x86 WOW64 (%13%\):           x86_dxvk_d3d11.dll, x86_dxvk_dxgi.dll, x86_vulkan-1.dll, x86_vulkan_malibridge.dll */
#if defined(_M_IX86) || defined(__i386__)
#define VGPU_DXVK_D3D11   L"x86_dxvk_d3d11.dll"
#define VGPU_VULKAN_1     L"x86_vulkan-1.dll"
#define VGPU_VULKAN_ICD   L"x86_vulkan_malibridge.dll"
#define VGPU_VULKAN_1_A   "x86_vulkan-1.dll"
#define VGPU_VULKAN_ICD_A "x86_vulkan_malibridge.dll"
#elif defined(_ARM64EC_) || defined(_M_ARM64EC)
#define VGPU_DXVK_D3D11   L"ec_dxvk_d3d11.dll"
#define VGPU_VULKAN_1     L"ec_vulkan-1.dll"
#define VGPU_VULKAN_ICD   L"ec_vulkan_malibridge.dll"
#define VGPU_VULKAN_1_A   "ec_vulkan-1.dll"
#define VGPU_VULKAN_ICD_A "ec_vulkan_malibridge.dll"
#else
#define VGPU_DXVK_D3D11   L"dxvk_d3d11.dll"
#define VGPU_VULKAN_1     L"vulkan-1.dll"
#define VGPU_VULKAN_ICD   L"vulkan_malibridge.dll"
#define VGPU_VULKAN_1_A   "vulkan-1.dll"
#define VGPU_VULKAN_ICD_A "vulkan_malibridge.dll"
#endif

static PFN_D3D11_CREATE_DEVICE_DXVK
vgpu_dxvk_create_device(void)
{
   static PFN_D3D11_CREATE_DEVICE_DXVK pfn;
   static INIT_ONCE once = INIT_ONCE_STATIC_INIT;
   BOOL pending;

   if (!InitOnceBeginInitialize(&once, 0, &pending, NULL))
      return NULL;
   if (pending) {
      /* dxvk_d3d11.dll and its import dxvk_dxgi.dll sit next to this UMD in
       * the DriverStore; LOAD_WITH_ALTERED_SEARCH_PATH resolves the import
       * from that directory, never from System32. */
      WCHAR path[MAX_PATH];
      DWORD n = GetModuleFileNameW(g_self, path, MAX_PATH);
      while (n && path[n - 1] != L'\\')
         n--;
      path[n] = 0;
      if (n + 48 < MAX_PATH) {
         WCHAR pre[MAX_PATH];
         wcscpy(pre, path); wcscat(pre, VGPU_VULKAN_ICD);
         (void)LoadLibraryExW(pre, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);
         wcscpy(pre, path); wcscat(pre, VGPU_VULKAN_1);
         (void)LoadLibraryExW(pre, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);
         wcscat(path, VGPU_DXVK_D3D11);
         HMODULE dxvk = LoadLibraryExW(path, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);
         if (dxvk)
            pfn = (PFN_D3D11_CREATE_DEVICE_DXVK)(void *)GetProcAddress(dxvk, "D3D11CreateDevice");
         else
            TR_LOG("vgpu: loading %ls failed (%lu)", VGPU_DXVK_D3D11, GetLastError());
      }
      InitOnceComplete(&once, 0, NULL);
   }
   return pfn;
}

HRESULT
npt_d3d11_create_device_internal(IDXGIAdapter *pAdapter,
                                 D3D_DRIVER_TYPE DriverType,
                                 HMODULE Software,
                                 UINT Flags,
                                 const D3D_FEATURE_LEVEL *pFeatureLevels,
                                 UINT FeatureLevels,
                                 UINT SDKVersion,
                                 ID3D11Device **ppDevice,
                                 D3D_FEATURE_LEVEL *pFeatureLevel,
                                 ID3D11DeviceContext **ppImmediateContext)
{
   (void)pAdapter;
   (void)DriverType;
   (void)Software;

   PFN_D3D11_CREATE_DEVICE_DXVK create = vgpu_dxvk_create_device();
   if (!create)
      return E_FAIL;

   /* DXVK picks its own (only) Vulkan adapter: the Venus device of this GPU.
    * The runtime-side debug layer belongs to the app's d3d11.dll, not here. */
   Flags &= ~D3D11_CREATE_DEVICE_DEBUG;
   HRESULT hr = create(NULL, D3D_DRIVER_TYPE_HARDWARE, NULL, Flags, pFeatureLevels,
                       FeatureLevels, SDKVersion, ppDevice, pFeatureLevel,
                       ppImmediateContext);
   if (FAILED(hr))
      TR_LOG("vgpu: DXVK D3D11CreateDevice failed 0x%08lx", hr);
   return hr;
}

/* D3D12: vkd3d-proton's d3d12core, loaded in-process like DXVK, creates the
 * ID3D12Device that Triton's D3D12 DDI layer drives.  Its Agility-SDK entry
 * point D3D12GetInterface hands out the device factory. */
#if defined(_M_IX86) || defined(__i386__)
#define VGPU_VKD3D_CORE L"vkd3d32_d3d12core.dll"
#define VGPU_DXVK_DXGI L"x86_dxvk_dxgi.dll"
#elif defined(_ARM64EC_) || defined(_M_ARM64EC)
#define VGPU_VKD3D_CORE L"ec_vkd3d_d3d12core.dll"
#define VGPU_DXVK_DXGI L"ec_dxvk_dxgi.dll"
#else
#define VGPU_VKD3D_CORE L"vkd3d_d3d12core.dll"
#define VGPU_DXVK_DXGI L"dxvk_dxgi.dll"
#endif

/* ID3D12DeviceFactory (Agility SDK; not in the MinGW headers) */
typedef struct vgpu_d3d12_device_factory vgpu_d3d12_device_factory;
typedef struct {
   HRESULT(STDMETHODCALLTYPE *QueryInterface)(vgpu_d3d12_device_factory *, REFIID, void **);
   ULONG(STDMETHODCALLTYPE *AddRef)(vgpu_d3d12_device_factory *);
   ULONG(STDMETHODCALLTYPE *Release)(vgpu_d3d12_device_factory *);
   HRESULT(STDMETHODCALLTYPE *InitializeFromGlobalState)(vgpu_d3d12_device_factory *);
   HRESULT(STDMETHODCALLTYPE *ApplyToGlobalState)(vgpu_d3d12_device_factory *);
   HRESULT(STDMETHODCALLTYPE *SetFlags)(vgpu_d3d12_device_factory *, UINT);
   UINT(STDMETHODCALLTYPE *GetFlags)(vgpu_d3d12_device_factory *);
   HRESULT(STDMETHODCALLTYPE *GetConfigurationInterface)(vgpu_d3d12_device_factory *, REFCLSID, REFIID, void **);
   HRESULT(STDMETHODCALLTYPE *EnableExperimentalFeatures)(vgpu_d3d12_device_factory *, UINT, const IID *, void *, UINT *);
   HRESULT(STDMETHODCALLTYPE *CreateDevice)(vgpu_d3d12_device_factory *, IUnknown *, D3D_FEATURE_LEVEL, REFIID, void **);
} vgpu_d3d12_device_factory_vtbl;
struct vgpu_d3d12_device_factory {
   const vgpu_d3d12_device_factory_vtbl *lpVtbl;
};
static const GUID vgpu_CLSID_D3D12DeviceFactory = { 0x114863bf, 0xc386, 0x4aee, { 0xb3, 0x9d, 0x8f, 0x0b, 0xbb, 0x06, 0x29, 0x55 } };
static const GUID vgpu_IID_ID3D12DeviceFactory = { 0x61f307d3, 0xd34e, 0x4e7c, { 0x83, 0x74, 0x3b, 0xa4, 0xde, 0x23, 0xcc, 0xcb } };

typedef HRESULT(WINAPI *PFN_D3D12_GET_INTERFACE_VGPU)(REFCLSID, REFIID, void **);
typedef HRESULT(WINAPI *PFN_CREATE_DXGI_FACTORY1_VGPU)(REFIID, void **);

static HMODULE
vgpu_load_sibling(const WCHAR *name)
{
   WCHAR path[MAX_PATH];
   DWORD n = GetModuleFileNameW(g_self, path, MAX_PATH);
   while (n && path[n - 1] != L'\\')
      n--;
   path[n] = 0;
   if (n + wcslen(name) + 1 >= MAX_PATH)
      return NULL;
   wcscat(path, name);
   HMODULE mod = LoadLibraryExW(path, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);
   if (!mod)
      TR_LOG("vgpu: loading %ls failed (%lu)", name, GetLastError());
   return mod;
}

HRESULT
npt_d3d12_create_device_internal(IUnknown *pAdapter, D3D_FEATURE_LEVEL MinimumFeatureLevel,
                                 REFIID riid, void **ppDevice)
{
   static PFN_D3D12_GET_INTERFACE_VGPU get_interface;
   static PFN_CREATE_DXGI_FACTORY1_VGPU create_factory;
   static INIT_ONCE once = INIT_ONCE_STATIC_INIT;
   BOOL pending;

   if (!ppDevice)
      return E_POINTER;
   *ppDevice = NULL;
   if (!InitOnceBeginInitialize(&once, 0, &pending, NULL))
      return E_FAIL;
   if (pending) {
      HMODULE core = vgpu_load_sibling(VGPU_VKD3D_CORE);
      if (core)
         get_interface = (PFN_D3D12_GET_INTERFACE_VGPU)(void *)GetProcAddress(core, "D3D12GetInterface");
      HMODULE dxgi = vgpu_load_sibling(VGPU_DXVK_DXGI);
      if (dxgi)
         create_factory = (PFN_CREATE_DXGI_FACTORY1_VGPU)(void *)GetProcAddress(dxgi, "CreateDXGIFactory1");
      InitOnceComplete(&once, 0, NULL);
   }
   if (!get_interface)
      return E_FAIL;

   /* Hand vkd3d-proton DXVK's adapter for the Venus device: without one it
    * would enumerate through the system DXGI, from inside the runtime's own
    * device creation. */
   IDXGIAdapter *adapter = NULL;
   if (!pAdapter && create_factory) {
      IDXGIFactory1 *factory = NULL;
      if (SUCCEEDED(create_factory(&IID_IDXGIFactory1, (void **)&factory))) {
         IDXGIFactory1_EnumAdapters(factory, 0, &adapter);
         IDXGIFactory1_Release(factory);
      }
   }

   vgpu_d3d12_device_factory *factory = NULL;
   HRESULT hr = get_interface(&vgpu_CLSID_D3D12DeviceFactory, &vgpu_IID_ID3D12DeviceFactory, (void **)&factory);
   if (SUCCEEDED(hr)) {
      hr = factory->lpVtbl->CreateDevice(factory, pAdapter ? pAdapter : (IUnknown *)adapter,
                                         MinimumFeatureLevel, riid, ppDevice);
      factory->lpVtbl->Release(factory);
   }
   if (adapter)
      IDXGIAdapter_Release(adapter);
   if (FAILED(hr))
      TR_LOG("vgpu: vkd3d-proton D3D12 device creation failed 0x%08lx", hr);
   return hr;
}

/* ---- adapter probe ------------------------------------------------------- */

void
tritonSharedBridgeAdapterProbe(struct triton_adapter_probe *out)
{
   /* Only loaded for our adapter (INF UserModeDriverName); its KMD is the
    * WDDM2 viogpu3d.  The "host" is the in-process DXVK / vkd3d-proton pair:
    * vkd3d-proton is a D3D12 backend that consumes DXIL (SM 6.x) through
    * dxil-spirv. */
   *out = (struct triton_adapter_probe){
      .viogpu = true,
      .wddm2 = true,
      .host_ok = true,
      .caps_flags = 0,
   };
}

/* ---- cross-process sharing --------------------------------------------- */

/* Shared textures are DXVK MISC_SHARED textures: DXVK allocates exportable
 * memory and Venus backs it with a shareable blob allocation (its own D3DKMT
 * device), whose global D3DKMT handle IDXGIResource::GetSharedHandle returns.
 * The runtime-side KM allocation Triton creates (pfnAllocateCb) adopts that
 * blob's res_id (VIOGPU_SHARED_IMPORT_CTX) and carries the global handle in
 * the opaque modifier field; an opening process (DWM) re-creates the texture
 * from the handle with DXVK's own import path. */

static const GUID vgpu_IID_IDXGIResource =
   { 0x035f3ab4, 0x482e, 0x4e50, { 0xb4, 0x1f, 0x8a, 0x7f, 0x8b, 0xd8, 0x96, 0x0b } };
static const GUID vgpu_IID_IDXGIVkInteropDevice1 =
   { 0xe2ef5fa5, 0xdc21, 0x4af7, { 0x90, 0xc4, 0xf6, 0x7e, 0xf6, 0xa0, 0x93, 0x24 } };

/* IDXGIVkInteropDevice1 (DXVK dxgi_interfaces.h + vgpu patch), C vtable */
typedef struct vgpu_interop vgpu_interop;
struct vgpu_interop_vtbl {
   HRESULT(STDMETHODCALLTYPE *QueryInterface)(vgpu_interop *, REFIID, void **);
   ULONG(STDMETHODCALLTYPE *AddRef)(vgpu_interop *);
   ULONG(STDMETHODCALLTYPE *Release)(vgpu_interop *);
   void *GetVulkanHandles;
   void *GetSubmissionQueue;
   void *TransitionSurfaceLayout;
   void *FlushRenderingCommands;
   void *LockSubmissionQueue;
   void *ReleaseSubmissionQueue;
   void *GetSubmissionQueue1;
   void *CreateTexture2DFromVkImage;
   HRESULT(STDMETHODCALLTYPE *CreateTexture2DFromSharedHandle)(vgpu_interop *,
                                                              const D3D11_TEXTURE2D_DESC1 *,
                                                              HANDLE, ID3D11Texture2D **);
};
struct vgpu_interop {
   const struct vgpu_interop_vtbl *lpVtbl;
};

/* IDXGIVkInteropSurface (DXVK dxgi_interfaces.h), C vtable */
static const GUID vgpu_IID_IDXGIVkInteropSurface =
   { 0x5546cf8c, 0x77e7, 0x4341, { 0xb0, 0x5d, 0x8d, 0x4d, 0x50, 0x00, 0xe7, 0x7d } };
typedef struct vgpu_interop_surface vgpu_interop_surface;
struct vgpu_interop_surface_vtbl {
   HRESULT(STDMETHODCALLTYPE *QueryInterface)(vgpu_interop_surface *, REFIID, void **);
   ULONG(STDMETHODCALLTYPE *AddRef)(vgpu_interop_surface *);
   ULONG(STDMETHODCALLTYPE *Release)(vgpu_interop_surface *);
   HRESULT(STDMETHODCALLTYPE *GetDevice)(vgpu_interop_surface *, vgpu_interop **);
   HRESULT(STDMETHODCALLTYPE *GetVulkanImageInfo)(vgpu_interop_surface *, VkImage *,
                                                 VkImageLayout *, VkImageCreateInfo *);
};
struct vgpu_interop_surface {
   const struct vgpu_interop_surface_vtbl *lpVtbl;
};

/* Optimal tiling has no CPU row pitch. Use the real Vulkan image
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
      HMODULE loader = GetModuleHandleA(VGPU_VULKAN_1_A);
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

/* A private D3DKMT device on our adapter, used to resolve a global share
 * handle to the KMD's res_id (RES_INFO). */
static struct {
   INIT_ONCE once;
   D3DKMT_HANDLE adapter, device;
   PFND3DKMT_QUERYRESOURCEINFO queryResourceInfo;
   PFND3DKMT_OPENRESOURCE openResource;
   PFND3DKMT_DESTROYALLOCATION destroyAllocation;
   PFND3DKMT_ESCAPE escape;
} vgpu_kmt = { INIT_ONCE_STATIC_INIT };

static BOOL CALLBACK
vgpu_kmt_init(PINIT_ONCE once, PVOID param, PVOID *ctx)
{
   (void)once;
   (void)param;
   (void)ctx;
   HMODULE gdi = GetModuleHandleA("gdi32.dll");
   if (!gdi)
      gdi = LoadLibraryA("gdi32.dll");
   PFND3DKMT_ENUMADAPTERS2 enumAdapters2 = (void *)GetProcAddress(gdi, "D3DKMTEnumAdapters2");
   PFND3DKMT_QUERYADAPTERINFO queryAdapterInfo = (void *)GetProcAddress(gdi, "D3DKMTQueryAdapterInfo");
   PFND3DKMT_CREATEDEVICE createDevice = (void *)GetProcAddress(gdi, "D3DKMTCreateDevice");
   PFND3DKMT_CLOSEADAPTER closeAdapter = (void *)GetProcAddress(gdi, "D3DKMTCloseAdapter");
   vgpu_kmt.queryResourceInfo = (void *)GetProcAddress(gdi, "D3DKMTQueryResourceInfo");
   vgpu_kmt.openResource = (void *)GetProcAddress(gdi, "D3DKMTOpenResource");
   vgpu_kmt.destroyAllocation = (void *)GetProcAddress(gdi, "D3DKMTDestroyAllocation");
   vgpu_kmt.escape = (void *)GetProcAddress(gdi, "D3DKMTEscape");
   if (!enumAdapters2 || !queryAdapterInfo || !createDevice || !vgpu_kmt.queryResourceInfo ||
       !vgpu_kmt.openResource || !vgpu_kmt.destroyAllocation || !vgpu_kmt.escape)
      return TRUE;

   D3DKMT_ADAPTERINFO infos[16];
   D3DKMT_ENUMADAPTERS2 e = { .NumAdapters = 16, .pAdapters = infos };
   if (!NT_SUCCESS(enumAdapters2(&e)))
      return TRUE;
   for (ULONG i = 0; i < e.NumAdapters; i++) {
      VIOGPU_ADAPTERINFO ai = { 0 };
      D3DKMT_QUERYADAPTERINFO q = {
         .hAdapter = infos[i].hAdapter,
         .Type = KMTQAITYPE_UMDRIVERPRIVATE,
         .pPrivateDriverData = &ai,
         .PrivateDriverDataSize = sizeof(ai),
      };
      if (!vgpu_kmt.adapter && NT_SUCCESS(queryAdapterInfo(&q)) && ai.IamVioGPU == VIOGPU_IAM) {
         D3DKMT_CREATEDEVICE cd = { .hAdapter = infos[i].hAdapter };
         if (NT_SUCCESS(createDevice(&cd))) {
            vgpu_kmt.adapter = infos[i].hAdapter;
            vgpu_kmt.device = cd.hDevice;
            continue;
         }
      }
      D3DKMT_CLOSEADAPTER c = { .hAdapter = infos[i].hAdapter };
      if (closeAdapter)
         closeAdapter(&c);
   }
   if (!vgpu_kmt.device)
      TR_LOG("vgpu: no viogpu D3DKMT adapter for share-handle lookups");
   return TRUE;
}

/* global share handle -> KMD res_id and size, via a transient open */
static bool
vgpu_kmt_res_info(D3DKMT_HANDLE global, uint32_t *res_id, uint64_t *size)
{
   InitOnceExecuteOnce(&vgpu_kmt.once, vgpu_kmt_init, NULL, NULL);
   if (!vgpu_kmt.device)
      return false;

   D3DKMT_QUERYRESOURCEINFO q = { .hDevice = vgpu_kmt.device, .hGlobalShare = global };
   NTSTATUS st = vgpu_kmt.queryResourceInfo(&q);
   if (!NT_SUCCESS(st) || q.NumAllocations < 1 || q.NumAllocations > 4) {
      TR_LOG("vgpu: D3DKMTQueryResourceInfo(0x%x) failed 0x%lx n=%u", global, st,
             q.NumAllocations);
      return false;
   }

   uint8_t drvdata[4][512];
   D3DDDI_OPENALLOCATIONINFO oai[4];
   memset(oai, 0, sizeof(oai));
   for (UINT i = 0; i < q.NumAllocations; i++) {
      oai[i].pPrivateDriverData = drvdata[i];
      oai[i].PrivateDriverDataSize = sizeof(drvdata[i]);
   }
   uint8_t rt[1024], res[1024];
   if (q.PrivateRuntimeDataSize > sizeof(rt) || q.ResourcePrivateDriverDataSize > sizeof(res) ||
       q.TotalPrivateDriverDataSize > sizeof(drvdata)) {
      TR_LOG("vgpu: share handle 0x%x private data too large", global);
      return false;
   }
   D3DKMT_OPENRESOURCE o = {
      .hDevice = vgpu_kmt.device,
      .hGlobalShare = global,
      .NumAllocations = q.NumAllocations,
      .pOpenAllocationInfo = oai,
      .pPrivateRuntimeData = rt,
      .PrivateRuntimeDataSize = q.PrivateRuntimeDataSize,
      .pResourcePrivateDriverData = res,
      .ResourcePrivateDriverDataSize = q.ResourcePrivateDriverDataSize,
      .pTotalPrivateDriverDataBuffer = drvdata,
      .TotalPrivateDriverDataBufferSize = q.TotalPrivateDriverDataSize,
   };
   st = vgpu_kmt.openResource(&o);
   if (!NT_SUCCESS(st)) {
      TR_LOG("vgpu: D3DKMTOpenResource(0x%x) failed 0x%lx", global, st);
      return false;
   }

   VIOGPU_ESCAPE esc;
   memset(&esc, 0, sizeof(esc));
   esc.Type = VIOGPU_RES_INFO;
   esc.DataLength = sizeof(esc.ResourceInfo);
   esc.ResourceInfo.ResHandle = oai[0].hAllocation;
   /* the creator's (Venus) lookup cookie from the create-time private data:
    * handle-based RES_INFO can resolve to a different allocation */
   if (oai[0].PrivateDriverDataSize >= sizeof(VIOGPU_CREATE_ALLOCATION_EXCHANGE_EX))
      esc.ResourceInfo.LookupCookie =
         ((const VIOGPU_CREATE_ALLOCATION_EXCHANGE_EX *)oai[0].pPrivateDriverData)->LookupCookie;
   D3DKMT_ESCAPE e = {
      .hAdapter = vgpu_kmt.adapter,
      .hDevice = vgpu_kmt.device,
      .pPrivateDriverData = &esc,
      .PrivateDriverDataSize = sizeof(esc),
   };
   st = vgpu_kmt.escape(&e);
   bool ok = NT_SUCCESS(st) && esc.ResourceInfo.IsCreated && esc.ResourceInfo.Id;
   if (ok) {
      *res_id = esc.ResourceInfo.Id;
      *size = esc.ResourceInfo.Size;
   } else {
      TR_LOG("vgpu: RES_INFO for share 0x%x failed 0x%lx created=%d id=%u", global, st,
             esc.ResourceInfo.IsCreated, esc.ResourceInfo.Id);
   }

   D3DKMT_DESTROYALLOCATION d = { .hDevice = vgpu_kmt.device, .hResource = o.hResource };
   vgpu_kmt.destroyAllocation(&d);
   return ok;
}

typedef HANDLE(WINAPI *PFN_VKD3D_RESOURCE_KMT_VGPU)(IUnknown *);

/* KMT handle of a vkd3d-proton shared resource (exported by our vkd3d build);
 * NULL for anything else.  The resource must be an ID3D12Resource: only call
 * it on objects that are not DXVK textures. */
static HANDLE
vgpu_vkd3d_resource_kmt(IUnknown *res)
{
   static const GUID iid_d3d12_resource = { 0x696442be, 0xa72e, 0x4059, { 0xbc, 0x79, 0x5b, 0x5c, 0x98, 0x04, 0x0f, 0xad } };
   HMODULE core = GetModuleHandleW(VGPU_VKD3D_CORE);
   PFN_VKD3D_RESOURCE_KMT_VGPU fn =
      core ? (PFN_VKD3D_RESOURCE_KMT_VGPU)(void *)GetProcAddress(core, "vkd3d_vgpu_resource_kmt") : NULL;
   IUnknown *d3d12 = NULL;
   if (!fn || FAILED(res->lpVtbl->QueryInterface(res, &iid_d3d12_resource, (void **)&d3d12)))
      return NULL;
   HANDLE h = fn(d3d12);
   d3d12->lpVtbl->Release(d3d12);
   return h;
}

bool
tritonSharedBridgeExportBlob(void *pResourceWrapper, struct triton_shared_texture_desc *desc)
{
   IUnknown *tex = pResourceWrapper;
   IDXGIResource *dxgi = NULL;
   HANDLE share = NULL;
   HRESULT hr = E_NOINTERFACE;
   bool d3d12 = false;
   if (SUCCEEDED(tex->lpVtbl->QueryInterface(tex, &vgpu_IID_IDXGIResource, (void **)&dxgi))) {
      hr = IDXGIResource_GetSharedHandle(dxgi, &share);
      IDXGIResource_Release(dxgi);
   } else {
      /* a vkd3d-proton ID3D12Resource on a shared heap: our vkd3d build
       * exports its memory's KMT handle */
      share = vgpu_vkd3d_resource_kmt(tex);
      hr = share ? S_OK : E_FAIL;
      d3d12 = true;
   }
   if (FAILED(hr) || !share || share == INVALID_HANDLE_VALUE) {
      TR_LOG("vgpu: export: no shared handle (hr=0x%08lx%s)", hr, d3d12 ? ", D3D12" : "");
      return false;
   }

   /* MaliBridge exports a global host-side KMT handle (0x40000001+) directly from
    * vkGetMemoryWin32HandleKHR backed by a host dma-buf fd on the Android GPU.
    * No VirtIO-GPU PCI KMD RES_INFO escape is needed. */
   uint32_t res_id = (uint32_t)(uintptr_t)share;
   uint64_t size = 0;
   if (res_id < 0x40000000u) {
      if (!vgpu_kmt_res_info((D3DKMT_HANDLE)(uintptr_t)share, &res_id, &size))
         return false;
   }

   desc->blob_id = res_id;
   desc->create_ctx_id = VIOGPU_SHARED_IMPORT_CTX;
   desc->modifier = (uint64_t)(uintptr_t)share;
   uint64_t pitch = 0, offset = 0;
   if (!d3d12 && !uavf_shared_image_info(tex, &size, &pitch, &offset))
      return false;
   if (!size)
      return false;
   desc->allocation_size = size;
   desc->plane_count = 1;
   desc->texture_layout = 0;
   desc->planes[0].offset = offset;
   desc->planes[0].pitch = pitch;
   TR_LOG("vgpu: export res_id=%u share=0x%x size=%llu pitch=%llu", res_id,
          (unsigned)(uintptr_t)share, (unsigned long long)size, (unsigned long long)pitch);
   return true;
}

bool
tritonSharedBridgeImportRes(void *pDeviceWrapper, uint32_t res_id, uint64_t size,
                            uint32_t *out_alloc, uint32_t *out_res_kmt)
{
   /* Venus attaches the memory to its own context when it imports the share
    * handle (CreateTexture2DFromSharedHandle); nothing to hold here. */
   (void)pDeviceWrapper;
   (void)res_id;
   (void)size;
   *out_alloc = 0;
   *out_res_kmt = 0;
   return true;
}

void
tritonSharedBridgeReleaseImportRes(void *pDeviceWrapper, uint32_t alloc, uint32_t res_kmt)
{
   (void)pDeviceWrapper;
   (void)alloc;
   (void)res_kmt;
}

void *
tritonSharedBridgeOpenRes(void *pDeviceWrapper, uint32_t res_id,
                          const struct triton_shared_texture_desc *desc)
{
   IUnknown *dev = pDeviceWrapper;
   if (desc->create_ctx_id != VIOGPU_SHARED_IMPORT_CTX || !desc->modifier) {
      TR_LOG("vgpu: open res_id=%u: not a vgpu export (ctx=0x%x)", res_id, desc->create_ctx_id);
      return NULL;
   }

   vgpu_interop *interop = NULL;
   if (FAILED(dev->lpVtbl->QueryInterface(dev, &vgpu_IID_IDXGIVkInteropDevice1,
                                          (void **)&interop))) {
      TR_LOG("vgpu: open: no DXVK interop interface");
      return NULL;
   }

   D3D11_TEXTURE2D_DESC1 d;
   memset(&d, 0, sizeof(d));
   d.Width = desc->width;
   d.Height = desc->height;
   d.MipLevels = desc->mip_levels ? desc->mip_levels : 1;
   d.ArraySize = desc->array_size ? desc->array_size : 1;
   d.Format = (DXGI_FORMAT)desc->format;
   d.SampleDesc.Count = desc->sample_count ? desc->sample_count : 1;
   d.Usage = (D3D11_USAGE)desc->usage;
   d.BindFlags = desc->bind_flags;
   d.CPUAccessFlags = desc->cpu_access_flags;
   d.MiscFlags = desc->misc_flags;
   d.TextureLayout = D3D11_TEXTURE_LAYOUT_UNDEFINED;

   ID3D11Texture2D *tex = NULL;
   HRESULT hr = interop->lpVtbl->CreateTexture2DFromSharedHandle(
      interop, &d, (HANDLE)(uintptr_t)desc->modifier, &tex);
   if (FAILED(hr) || !tex) {
      /* Short retry for exporter->DWM registration race. */
      Sleep(4);
      hr = interop->lpVtbl->CreateTexture2DFromSharedHandle(
         interop, &d, (HANDLE)(uintptr_t)desc->modifier, &tex);
   }
   if (FAILED(hr) || !tex) {
      /* Normalized flags fallback (e.g. WinUI/XAML misc/bind flag combinations). */
      D3D11_TEXTURE2D_DESC1 df = d;
      df.Usage = D3D11_USAGE_DEFAULT;
      df.CPUAccessFlags = 0;
      df.BindFlags = D3D11_BIND_SHADER_RESOURCE | D3D11_BIND_RENDER_TARGET;
      df.MiscFlags = D3D11_RESOURCE_MISC_SHARED;
      hr = interop->lpVtbl->CreateTexture2DFromSharedHandle(
         interop, &df, (HANDLE)(uintptr_t)desc->modifier, &tex);
   }
   interop->lpVtbl->Release(interop);
   if (FAILED(hr) || !tex) {
      TR_LOG("vgpu: open res_id=%u share=0x%llx %ux%u fmt=%u failed 0x%08lx", res_id,
             (unsigned long long)desc->modifier, desc->width, desc->height, desc->format, hr);
      return NULL;
   }
   return tex;
}

/* ---- framebuffer present ------------------------------------------------- */

/* Serialize the process-wide framebuffer staging object across devices. */
static SRWLOCK uavf_fb_lock = SRWLOCK_INIT;
static struct {
   PTRITON_DEVICE dev;
   ID3D11Texture2D *staging;
   UINT width, height;
   DXGI_FORMAT format;
   bool need_full;
} vgpu_fb;

/* HKLM\SOFTWARE\vgpu  Scanout (REG_SZ): "blob" leaves scanout primaries to the KMD's blob
 * scanout (SET_SCANOUT_BLOB of the shared dma-buf, no CPU copy); anything else or missing uses
 * the 2D framebuffer copy below, which works on every host.  Read once per process. */
static bool
vgpu_blob_scanout(void)
{
   static int mode = -1;
   if (mode < 0) {
      char v[16] = "";
      DWORD n = sizeof(v);
      mode = RegGetValueA(HKEY_LOCAL_MACHINE, "SOFTWARE\\vgpu", "Scanout", RRF_RT_REG_SZ | RRF_SUBKEY_WOW6464KEY, NULL, v, &n) ==
                   ERROR_SUCCESS &&
                !_stricmp(v, "blob");
      TR_LOG("vgpu: scanout mode %s", mode ? "blob (GPU)" : "framebuffer copy");
   }
   return mode;
}

/* For tritonResource.c / tritonDxgi.c: whether scanout primaries must hold the frame themselves. */
BOOL
vgpuBlobScanout(void)
{
   return vgpu_blob_scanout();
}

static UINT vgpu_stats_every(void);

/* Every vgpu_stats_every() presents: average share of the frame that was updated and the time
 * spent waiting for the readback (Map) and in the KMD escape. */
static void
vgpu_fb_stats(UINT64 area, UINT64 full, const LARGE_INTEGER t[3])
{
   static LARGE_INTEGER freq;
   static double map_us, esc_us;
   static UINT64 sum_area, sum_full;
   static UINT n;
   if (!freq.QuadPart)
      QueryPerformanceFrequency(&freq);
   const double us = 1e6 / (double)freq.QuadPart;
   map_us += (double)(t[1].QuadPart - t[0].QuadPart) * us;
   esc_us += (double)(t[2].QuadPart - t[1].QuadPart) * us;
   sum_area += area;
   sum_full += full;
   if (++n == vgpu_stats_every()) {
      TR_LOG("vgpu: fb stats n=%u updated=%u%% avg us: copy+map=%u escape=%u", n,
             (UINT)(sum_area * 100 / (sum_full ? sum_full : 1)), (UINT)(map_us / n), (UINT)(esc_us / n));
      map_us = esc_us = 0;
      sum_area = sum_full = 0;
      n = 0;
   }
}

/* HKLM\SOFTWARE\vgpu TearCheck (REG_DWORD) = 1: classify every frame handed to the KMD
 * (the exact pixels that go to the host) for the src/umd/tearcheck test programs, which alternate
 * solid red and blue frames: a frame showing both colours mixed two app frames.  Counts are logged
 * every 300 frames with the presenting process.  Read once per process; off by default. */
static DWORD
vgpu_reg_dword(const char *name, DWORD def)
{
   DWORD v = def, n = sizeof(v);
   if (RegGetValueA(HKEY_LOCAL_MACHINE, "SOFTWARE\\vgpu", name, RRF_RT_REG_DWORD | RRF_SUBKEY_WOW6464KEY, NULL, &v,
                    &n) != ERROR_SUCCESS)
      v = def;
   return v;
}

static bool
vgpu_tearcheck_enabled(void)
{
   static int enabled = -1;
   if (enabled < 0)
      enabled = vgpu_reg_dword("TearCheck", 0) != 0;
   return enabled;
}

/* TearCheckDump (REG_DWORD, polled every 60 frames): when it changes to a new non-zero N, the next
 * N handed-over frames are written as C:\\vgpu\\hand\\<process>-<frame>.bmp, for inspecting exactly
 * what went to the host.  Set it while the scene of interest runs. */
static void
vgpu_tearcheck_dump(const uint8_t *px, UINT pitch, LONG w, LONG h, DXGI_FORMAT fmt, LONG frame)
{
   static DWORD seen, left;
   if (frame % 60 == 0) {
      const DWORD v = vgpu_reg_dword("TearCheckDump", 0);
      if (v && v != seen) {
         left = v;
         CreateDirectoryA("C:\\vgpu\\hand", NULL);
      }
      seen = v;
   }
   if (!left)
      return;
   left--;
   char exe[MAX_PATH] = "?", name[MAX_PATH];
   GetModuleFileNameA(NULL, exe, sizeof(exe));
   const char *base = strrchr(exe, '\\');
   snprintf(name, sizeof(name), "C:\\vgpu\\hand\\%s-%05ld.bmp", base ? base + 1 : exe, frame);
   HANDLE f = CreateFileA(name, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);
   if (f == INVALID_HANDLE_VALUE)
      return;
   BITMAPFILEHEADER fh = { 0x4d42, 0, 0, 0, sizeof(BITMAPFILEHEADER) + sizeof(BITMAPINFOHEADER) };
   BITMAPINFOHEADER ih = { sizeof(ih), w, -h, 1, 32, BI_RGB };
   fh.bfSize = fh.bfOffBits + (DWORD)(w * h * 4);
   DWORD wr;
   WriteFile(f, &fh, sizeof(fh), &wr, NULL);
   WriteFile(f, &ih, sizeof(ih), &wr, NULL);
   const bool bgra = fmt == DXGI_FORMAT_B8G8R8A8_UNORM || fmt == DXGI_FORMAT_B8G8R8X8_UNORM ||
                     fmt == DXGI_FORMAT_B8G8R8A8_UNORM_SRGB;
   uint8_t *row = (uint8_t *)malloc((size_t)w * 4);
   for (LONG y = 0; y < h && row; y++) {
      const uint8_t *src = px + (SIZE_T)y * pitch;
      memcpy(row, src, (size_t)w * 4);
      if (!bgra)
         for (LONG x = 0; x < w; x++) {
            uint8_t t = row[x * 4];
            row[x * 4] = row[x * 4 + 2];
            row[x * 4 + 2] = t;
         }
      WriteFile(f, row, (DWORD)(w * 4), &wr, NULL);
   }
   free(row);
   CloseHandle(f);
}

static void
vgpu_tearcheck(const uint8_t *px, UINT pitch, LONG w, LONG h, DXGI_FORMAT fmt)
{
   static LONG frames, red_frames, blue_frames, mixed, other;
   const bool bgra = fmt == DXGI_FORMAT_B8G8R8A8_UNORM || fmt == DXGI_FORMAT_B8G8R8X8_UNORM ||
                     fmt == DXGI_FORMAT_B8G8R8A8_UNORM_SRGB;
   UINT red = 0, blue = 0, n = 0;
   for (LONG y = h / 64; y < h; y += max(h / 32, 1L))
      for (LONG x = w / 128; x < w; x += max(w / 64, 1L)) {
         const uint8_t *p = px + (SIZE_T)y * pitch + (SIZE_T)x * 4;
         const uint8_t r = bgra ? p[2] : p[0], g = p[1], b = bgra ? p[0] : p[2];
         if (r > 180 && g < 80 && b < 80)
            red++;
         else if (b > 180 && g < 80 && r < 80)
            blue++;
         n++;
      }
   frames++;
   vgpu_tearcheck_dump(px, pitch, w, h, fmt, frames);
   if (red > n / 50 && blue > n / 50)
      mixed++;
   else if (red > n / 50)
      red_frames++;
   else if (blue > n / 50)
      blue_frames++;
   else
      other++;
   if (frames % 300 == 0) {
      char exe[MAX_PATH] = "?";
      GetModuleFileNameA(NULL, exe, sizeof(exe));
      const char *base = strrchr(exe, '\\');
      TR_LOG("vgpu: tearcheck %s frames=%ld red=%ld blue=%ld MIXED=%ld other=%ld (box %ldx%ld)", base ? base + 1 : exe,
             frames, red_frames, blue_frames, mixed, other, w, h);
   }
}

static void
vgpu_fb_reset(void)
{
   if (vgpu_fb.staging)
      ID3D11Texture2D_Release(vgpu_fb.staging);
   memset(&vgpu_fb, 0, sizeof(vgpu_fb));
}

/* Called from DestroyDevice before the device's state is torn down. */
static void uavf_ahb_device_destroy(PTRITON_DEVICE device);

void
vgpuFbDeviceDestroy(PTRITON_DEVICE pD)
{
   uavf_ahb_device_destroy(pD);
   AcquireSRWLockExclusive(&uavf_fb_lock);
   if (vgpu_fb.dev == pD)
      vgpu_fb_reset();
   ReleaseSRWLockExclusive(&uavf_fb_lock);
}

void
vgpuFbFrameBegin(PTRITON_DEVICE pD)
{
   (void)pD; /* The synchronous readback has no deferred Blt protocol. */
}

/* Copies the changed part of the frame (the bounding box of the DXGI dirty rects, or the whole
 * frame) into the KMD framebuffer: only that box is read back, copied and uploaded to the host. */
/* ---- U-AVF MaliBridge direct GPU-to-GPU AHB SurfaceControl present ---- */
typedef VkResult (*PFN_uavf_avf_wsi_create_raw)(VkDevice, uint32_t, uint32_t, VkFormat, VkImageUsageFlags, VkImage, VkImage *);
typedef VkResult (*PFN_uavf_avf_wsi_acquire_raw)(VkDevice, uint32_t, uint32_t, VkImage, uint32_t, VkSemaphore, VkFence, VkImage *);
typedef VkResult (*PFN_uavf_avf_wsi_present_raw)(VkDevice, VkImage, VkQueue, VkSemaphore);
typedef VkResult (*PFN_uavf_avf_wsi_present_mode)(VkDevice, VkImage, VkQueue, VkSemaphore, uint32_t);
#include "workspace-frame-geometry.h"
typedef VkResult (*PFN_uavf_avf_wsi_retire_raw)(VkDevice, VkImage);

static INIT_ONCE uavf_ahb_cs_once = INIT_ONCE_STATIC_INIT;
static CRITICAL_SECTION uavf_ahb_cs;
static BOOL CALLBACK uavf_ahb_cs_init(PINIT_ONCE o, PVOID p, PVOID *c)
{
   (void)o; (void)p; (void)c;
   InitializeCriticalSection(&uavf_ahb_cs);
   return TRUE;
}

typedef VkResult (VKAPI_PTR *PFN_qa35_poll_fence)(VkDevice, VkFence);
struct uavf_probe35_slot {
   VkBuffer buf;
   VkDeviceMemory mem;
   uint32_t key, src_key;
   LONG call;
   UINT probe_width, probe_height;
   ID3D11Texture2D *d3d_stage;
   HRESULT d3d_hr;
   bool pending;
};

struct qa1554slot {
   bool valid;
   uint32_t index, frame;
   PTRITON_DEVICE owner;
   VkDevice dev;
   ID3D11Resource *source;
   VkFence fence;
   VkCommandBuffer cmd;
   VkImage generation;
   VkResult result;
};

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
   struct qa1554slot cached1554;
   uint32_t qfam;
   uint32_t width, height;
   VkFormat vk_fmt;
   bool swapchain_ok;
   PFN_uavf_avf_wsi_create_raw wsi_create;
   PFN_uavf_avf_wsi_acquire_raw wsi_acquire;
   PFN_uavf_avf_wsi_present_raw wsi_present;
   PFN_uavf_avf_wsi_present_mode wsi_present_mode;
   uint32_t geometry_epoch, geometry_turn, geometry_width, geometry_height;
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
   PFN_qa35_poll_fence probe_poll;
   PFN_vkCreateBuffer probe_create;
   PFN_vkDestroyBuffer probe_destroy;
   PFN_vkGetBufferMemoryRequirements probe_requirements;
   PFN_vkAllocateMemory probe_alloc;
   PFN_vkFreeMemory probe_free;
   PFN_vkBindBufferMemory probe_bind;
   PFN_vkMapMemory probe_map;
   PFN_vkUnmapMemory probe_unmap;
   PFN_vkCmdCopyImageToBuffer probe_copy;
   PFN_vkGetPhysicalDeviceMemoryProperties probe_props;
   VkPhysicalDevice probe_pd;
   struct uavf_probe35_slot probe[3];
   unsigned probe_count;
   bool init_tried;
   bool ready;
};

static struct uavf_ahb_state *uavf_ahb_devices;
/* Positive physical completion of an already occupied, private command slot
 * can be observed while the separate D3D producer is still running.
 * Caller holds state->lock. No image acquisition, reset, resource Release,
 * source access, callback, or interop transition occurs in this phase. */
static bool qa1554_same(struct uavf_ahb_state *s, uint32_t i) {
   return s->cached1554.valid && s->cached1554.frame == s->frame_slot &&
      i==s->frame_slot%3u && s->cached1554.index==i &&
      s->cached1554.owner==s->owner && s->cached1554.dev==s->vkdev &&
      s->cached1554.source==s->source[i] && s->cached1554.fence==s->fence[i] &&
      s->cached1554.cmd==s->cmd[i] && s->cached1554.generation==s->images[0] &&
      s->ready && s->swapchain_ok && s->source[i] && s->fence[i] && s->cmd[i] &&
      s->owner && s->images[0] && s->probe_poll && s->vkdev;
}
static void qa1554_check(struct uavf_ahb_state *s) {
   uint32_t i=s->frame_slot%3u;
   if (qa1554_same(s,i)) return;
   s->cached1554.valid=false;
   if (!s->ready || !s->swapchain_ok || !s->probe_poll || !s->owner || !s->vkdev ||
       !s->source[i] || !s->fence[i] || !s->cmd[i] || !s->images[0]) return;
   VkResult v=s->probe_poll(s->vkdev,s->fence[i]);
   if (qa46_slot_complete(v)==QA46_PACE) return;
   /* A failed poll is delivered as a real failure at the normal slot gate.
    * No transient result is turned into a positive receipt. */
   s->cached1554=(struct qa1554slot){.valid=true,.index=i,.frame=s->frame_slot,
      .owner=s->owner,.dev=s->vkdev,.source=s->source[i],.fence=s->fence[i],
      .cmd=s->cmd[i],.generation=s->images[0],.result=v};
}
static VkResult qa1554_take(struct uavf_ahb_state *s,uint32_t i,VkDevice d) {
   bool match=d==s->vkdev && qa1554_same(s,i);
   s->cached1554.valid=false;
   if (match) return s->cached1554.result;
   return s->probe_poll(d,s->fence[i]);
}
void vgpuPollRetainedSlot1554(PTRITON_DEVICE pD) {
   if (!pD || !InitOnceExecuteOnce(&uavf_ahb_cs_once,uavf_ahb_cs_init,NULL,NULL)) return;
   if (!TryEnterCriticalSection(&uavf_ahb_cs)) return;
   struct uavf_ahb_state *s=uavf_ahb_devices;
   while(s && s->owner!=pD) s=s->next;
   if (!s || !TryEnterCriticalSection(&s->lock)) {
      LeaveCriticalSection(&uavf_ahb_cs);return;
   }
   LeaveCriticalSection(&uavf_ahb_cs);
   qa1554_check(s);
   LeaveCriticalSection(&s->lock);
}



static bool qa35_probe_prepare(struct uavf_ahb_state *s, unsigned i)
{
   struct uavf_probe35_slot *p = &s->probe[i];
   if (p->pending || !s->probe_poll || !s->probe_create || !s->probe_destroy ||
       !s->probe_requirements || !s->probe_alloc || !s->probe_free ||
       !s->probe_bind || !s->probe_map || !s->probe_unmap || !s->probe_copy ||
       !s->probe_props || !s->probe_pd)
      return false;
   if (p->buf) return true;
   const VkBufferCreateInfo bi = {
      .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = 32,
      .usage = VK_BUFFER_USAGE_TRANSFER_DST_BIT, .sharingMode = VK_SHARING_MODE_EXCLUSIVE,
   };
   VkResult hr = s->probe_create(s->vkdev, &bi, NULL, &p->buf);
   if (hr != VK_SUCCESS) return false;
   VkMemoryRequirements rq;
   VkPhysicalDeviceMemoryProperties mp;
   s->probe_requirements(s->vkdev, p->buf, &rq);
   s->probe_props(s->probe_pd, &mp);
   unsigned t = 0;
   for (; t < mp.memoryTypeCount; ++t) {
      VkMemoryPropertyFlags f = mp.memoryTypes[t].propertyFlags;
      if ((rq.memoryTypeBits & (1u << t)) &&
          (f & (VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)) ==
               (VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT))
         break;
   }
   if (t < mp.memoryTypeCount) {
      VkMemoryAllocateInfo ai = {
         .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .allocationSize = rq.size, .memoryTypeIndex = t,
      };
      hr = s->probe_alloc(s->vkdev, &ai, NULL, &p->mem);
      if (hr == VK_SUCCESS) {
         hr = s->probe_bind(s->vkdev, p->buf, p->mem, 0);
         if (hr == VK_SUCCESS) return true;
         s->probe_free(s->vkdev, p->mem, NULL);
         p->mem = VK_NULL_HANDLE;
      }
   }
   s->probe_destroy(s->vkdev, p->buf, NULL);
   p->buf = VK_NULL_HANDLE;
   return false;
}

/* Copy four sparse pixels; never log their values, only RGB-nonzero counts
 * and equality between the same points in source and destination. */
static void qa35_probe_record(struct uavf_ahb_state *s, unsigned i, VkImage im,
                             VkImageLayout layout, uint32_t w, uint32_t h, bool after)
{
   const uint32_t xs[4] = {w / 4, w / 2, w * 3 / 4, w / 2};
   const uint32_t ys[4] = {h / 4, h / 2, h / 4, h * 3 / 4};
   VkBufferImageCopy regions[4] = {0};
   for (unsigned k = 0; k < 4; ++k) {
      regions[k].bufferOffset = (after ? 16 : 0) + 4 * k;
      regions[k].imageSubresource = (VkImageSubresourceLayers){VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
      regions[k].imageOffset = (VkOffset3D){(int32_t)xs[k], (int32_t)ys[k], 0};
      regions[k].imageExtent = (VkExtent3D){1, 1, 1};
   }
   s->probe_copy(s->cmd[i], im, layout, s->probe[i].buf, 4, regions);
}

/* The four D3D11 copies are queued before the interop flush. Map only
 * after the Vulkan probe fence and outside the external submission lock.
 * Only aggregate RGB counts are ever logged. */
static HRESULT
qa38_stage_source(PTRITON_DEVICE dev, ID3D11Resource *src,
                  const D3D11_TEXTURE2D_DESC *desc, ID3D11Texture2D **out)
{
   D3D11_TEXTURE2D_DESC sd = *desc;
   sd.Width = 4;
   sd.Height = sd.MipLevels = sd.ArraySize = 1;
   sd.Usage = D3D11_USAGE_STAGING;
   sd.BindFlags = sd.MiscFlags = 0;
   sd.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
   HRESULT hr = ID3D11Device1_CreateTexture2D(dev->pDev1, &sd, NULL, out);
   if (FAILED(hr))
      return hr;
   const UINT w = desc->Width, h = desc->Height;
   const UINT xs[4] = {w / 4, w / 2, w * 3 / 4, w / 2};
   const UINT ys[4] = {h / 4, h / 2, h / 4, h * 3 / 4};
   for (UINT k = 0; k < 4; ++k) {
      const D3D11_BOX box = {xs[k], ys[k], 0, xs[k] + 1, ys[k] + 1, 1};
      ID3D11DeviceContext1_CopySubresourceRegion(dev->pCtx1,
          (ID3D11Resource *)*out, 0, k, 0, 0, src, 0, &box);
   }
   return S_OK;
}

static void qa35_probe_collect(struct uavf_ahb_state *s, unsigned i)
{
   struct uavf_probe35_slot *p = &s->probe[i];
   if (!p->pending) return;
   VkResult hr = s->probe_poll(s->vkdev, s->fence[i]);
   if (hr == VK_NOT_READY || hr == VK_TIMEOUT) return; /* no extra fence wait */
   uint32_t d3d[4] = {0};
   HRESULT d3d_hr = p->d3d_hr;
   bool d3d_ready = false;
   if (p->d3d_stage) {
      if (hr == VK_SUCCESS) {
         D3D11_MAPPED_SUBRESOURCE map = {0};
         d3d_hr = ID3D11DeviceContext1_Map(s->owner->pCtx1,
            (ID3D11Resource *)p->d3d_stage, 0, D3D11_MAP_READ,
            D3D11_MAP_FLAG_DO_NOT_WAIT, &map);
         if (d3d_hr == DXGI_ERROR_WAS_STILL_DRAWING)
            return;
         if (SUCCEEDED(d3d_hr)) {
            if (map.pData && map.RowPitch >= sizeof(d3d)) {
               memcpy(d3d, map.pData, sizeof(d3d));
               d3d_ready = true;
            } else {
               d3d_hr = E_FAIL;
            }
            ID3D11DeviceContext1_Unmap(s->owner->pCtx1, (ID3D11Resource *)p->d3d_stage, 0);
         }
      } else {
         d3d_hr = E_ABORT;
      }
      ID3D11Texture2D_Release(p->d3d_stage);
      p->d3d_stage = NULL;
   }
   p->pending = false;
   void *mem = NULL;
   if (hr == VK_SUCCESS) hr = s->probe_map(s->vkdev, p->mem, 0, 32, 0, &mem);
   if (hr != VK_SUCCESS || !mem) {
      TR_LOG("AHB35 key=%08x slot=%u probe_error=%d", p->key, i, (int)hr);
       TR_LOG("AHB38 call=%ld key=%08x src_key=%08x d3d_hr=0x%08lx vk_probe_error=%d",
          p->call, p->key, p->src_key, (unsigned long)d3d_hr, (int)hr);
      return;
   }
   uint32_t points[8];
   memcpy(points, mem, sizeof(points));
   s->probe_unmap(s->vkdev, p->mem);
   unsigned a = 0, b = 0, equal = 0;
   for (unsigned k = 0; k < 4; ++k) {
      a += !!(points[k] & 0xffffffu);
      b += !!(points[k + 4] & 0xffffffu);
      equal += (points[k] & 0xffffffu) == (points[k+4] & 0xffffffu);
   }
   TR_LOG("AHB35 key=%08x slot=%u count=4 src_rgb_nonzero=%u copy_rgb_nonzero=%u rgb_equal=%u",
          p->key, i, a, b, equal);
   int d3d_count = -1, d3d_vs_vk = -1;
   if (d3d_ready) {
      d3d_count = d3d_vs_vk = 0;
      for (unsigned k = 0; k < 4; ++k) {
         d3d_count += !!(d3d[k] & 0xffffffu);
         d3d_vs_vk += (d3d[k] & 0xffffffu) == (points[k] & 0xffffffu);
      }
   }
   TR_LOG("AHB42 %ux%u call=%ld key=%08x src_key=%08x slot=%u d3d_hr=0x%08lx d3d_rgb_nonzero=%d vk_src_rgb_nonzero=%u vk_dst_rgb_nonzero=%u d3d_vk_equal=%d",
          p->probe_width, p->probe_height, p->call, p->key, p->src_key, i, (unsigned long)d3d_hr, d3d_count, a, b, d3d_vs_vk);
}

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
   state->cached1554.valid=false;
   if (state->pool) {
      vgpu_interop *interop = state->interop;
      ((void(STDMETHODCALLTYPE *)(vgpu_interop *))interop->lpVtbl->LockSubmissionQueue)(interop);
      VkResult idle = state->wait_idle(state->vkdev);
      if (state->swapchain_ok && idle == VK_SUCCESS)
         state->wsi_retire(state->vkdev, state->images[0]);
      if (idle == VK_SUCCESS || idle == VK_ERROR_DEVICE_LOST) {
         for (unsigned i = 0; i < 3; i++) {
            if (state->probe[i].buf) state->probe_destroy(state->vkdev, state->probe[i].buf, NULL);
            if (state->probe[i].mem) state->probe_free(state->vkdev, state->probe[i].mem, NULL);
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
   for (unsigned i = 0; i < 3; i++) {
       if (state->probe[i].d3d_stage) ID3D11Texture2D_Release(state->probe[i].d3d_stage);
      if (state->source[i]) state->source[i]->lpVtbl->Release(state->source[i]);
   }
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

static uint32_t ahb_diag34_key(uint64_t token)
{
    token = (token ^ (token >> 33)) * UINT64_C(0xff51afd7ed558ccd);
    token = (token ^ (token >> 33)) * UINT64_C(0xc4ceb9fe1a85ec53);
    return (uint32_t)(token ^ (token >> 33));
}

struct uavf_ahb_diag34 {
   const char *phase;
   unsigned width, height, dxgi_fmt, vk_fmt, src_layout;
   int slot, image, acquire_initial, acquire_final, submit_rc, present_rc, wait_rc;
   unsigned recreate, key;
};

static bool
uavf_avf_direct_present(PTRITON_DEVICE pD, PTRITON_RESOURCE src, struct uavf_ahb_diag34 *diag, LONG call, UINT rotation_hint, UINT dxgi61, struct qa145_times *timing)
{
   diag->phase = "not_presentable";
   if (!src || !src->pResource || !src->IsPresentable)
      return false;
   diag->phase = "query_texture";

   ID3D11Texture2D *tex = NULL;
   if (FAILED(src->pResource->lpVtbl->QueryInterface(src->pResource, &IID_ID3D11Texture2D,
            (void **)&tex)) || !tex)
      return false;
   D3D11_TEXTURE2D_DESC d;
   ID3D11Texture2D_GetDesc(tex, &d);
   ID3D11Texture2D_Release(tex);
   diag->width = d.Width; diag->height = d.Height; diag->dxgi_fmt = d.Format;
   diag->phase = "texture_desc";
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
    ID3D11Texture2D *d3d_stage = NULL;
    HRESULT d3d_hr = E_NOTIMPL;
    HRESULT dev_hr = surf->lpVtbl->GetDevice(surf, &interop);
    if (FAILED(dev_hr) || !interop) {
       if (interop) interop->lpVtbl->Release(interop);
       surf->lpVtbl->Release(surf);
       return false;
    }
    static LONG qa42_native_calls;
    const bool native = d.Width == 1920 && d.Height == 1200;
    const bool probe_frame = native ? InterlockedIncrement(&qa42_native_calls) <= 4 : call <= 4;
    if (probe_frame)
       d3d_hr = qa38_stage_source(pD, src->pResource, &d, &d3d_stage);

    /* Snapshot the image after DXVK has submitted pending immediate-CS
     * work. This still requires queue ordering and proper barriers. */
    const ULONGLONG qaFlush = qa46_qpc();
    ((void(STDMETHODCALLTYPE *)(vgpu_interop *))interop->lpVtbl->FlushRenderingCommands)(interop);
    w46.interop_flush += qa46_elapsed(qaFlush);
   HRESULT image_hr = surf->lpVtbl->GetVulkanImageInfo(surf, &src_img, &src_layout, &src_info);
   diag->phase = "source_info"; diag->src_layout = src_layout; diag->vk_fmt = src_info.format;
   VkFormat srgb = vk_fmt == VK_FORMAT_B8G8R8A8_UNORM ? VK_FORMAT_B8G8R8A8_SRGB : VK_FORMAT_R8G8B8A8_SRGB;
   /* Preserve the output's encoded bytes. Blitting from sRGB to UNORM can apply
    * a color conversion here, before Android interprets the desktop as sRGB. */
   if (SUCCEEDED(image_hr) && src_img && (src_info.format == vk_fmt || src_info.format == srgb) &&
       src_layout != VK_IMAGE_LAYOUT_UNDEFINED && src_layout != VK_IMAGE_LAYOUT_PREINITIALIZED &&
       src_info.imageType == VK_IMAGE_TYPE_2D && src_info.samples == VK_SAMPLE_COUNT_1_BIT &&
       src_info.extent.width == d.Width && src_info.extent.height == d.Height &&
       src_info.arrayLayers == 1 && (src_info.usage & VK_IMAGE_USAGE_TRANSFER_SRC_BIT)) {
      diag->phase = "prepare_device";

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
         if(timing)timing->registry=qa46_qpc();
         EnterCriticalSection(&uavf_ahb_cs);
         if(timing)timing->registry_acq=qa46_qpc();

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
         if(timing)timing->state_acq=qa46_qpc();
         LeaveCriticalSection(&uavf_ahb_cs);
         if (!state->init_tried) {
            state->init_tried = true;
            state->vkdev = vkdev;
            state->qfam = qfam;
            HMODULE mb = GetModuleHandleA(VGPU_VULKAN_ICD_A);
            if (mb) {
               state->wsi_create  = (PFN_uavf_avf_wsi_create_raw)(void *)GetProcAddress(mb, "uavf_avf_wsi_create_raw");
               state->wsi_acquire = (PFN_uavf_avf_wsi_acquire_raw)(void *)GetProcAddress(mb, "uavf_avf_wsi_acquire_raw");
               state->wsi_present = (PFN_uavf_avf_wsi_present_raw)(void *)GetProcAddress(mb, "uavf_avf_wsi_present_raw");
               state->wsi_present_mode = (PFN_uavf_avf_wsi_present_mode)(void *)GetProcAddress(mb, "uavf_avf_wsi_present_mode");
               state->wsi_retire  = (PFN_uavf_avf_wsi_retire_raw)(void *)GetProcAddress(mb, "uavf_avf_wsi_retire_raw");
               state->probe_poll = (PFN_qa35_poll_fence)(void *)GetProcAddress(mb, "uavf_qa35_probe_fence_status");
            }
            HMODULE vk = GetModuleHandleA(VGPU_VULKAN_1_A);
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
               if (state->probe_poll) {
                  state->probe_create = (PFN_vkCreateBuffer)gdpa(vkdev, "vkCreateBuffer");
                  state->probe_destroy = (PFN_vkDestroyBuffer)gdpa(vkdev, "vkDestroyBuffer");
                  state->probe_requirements = (PFN_vkGetBufferMemoryRequirements)gdpa(vkdev, "vkGetBufferMemoryRequirements");
                  state->probe_alloc = (PFN_vkAllocateMemory)gdpa(vkdev, "vkAllocateMemory");
                  state->probe_free = (PFN_vkFreeMemory)gdpa(vkdev, "vkFreeMemory");
                  state->probe_bind = (PFN_vkBindBufferMemory)gdpa(vkdev, "vkBindBufferMemory");
                  state->probe_map = (PFN_vkMapMemory)gdpa(vkdev, "vkMapMemory");
                  state->probe_unmap = (PFN_vkUnmapMemory)gdpa(vkdev, "vkUnmapMemory");
                  state->probe_copy = (PFN_vkCmdCopyImageToBuffer)gdpa(vkdev, "vkCmdCopyImageToBuffer");
                  state->probe_props = (PFN_vkGetPhysicalDeviceMemoryProperties)gipa(inst, "vkGetPhysicalDeviceMemoryProperties");
                  state->probe_pd = pd;
               }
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
            diag->slot = (int)fi; diag->phase = "wait_slot";
            /* The command slot is private. Its fence does not grant Android
             * buffer ownership: the server acquire independently gates that.
             * A virgin slot has no pending GPU work, and only positive
             * completion permits releasing a retained producer or resetting
             * its command buffer. No global coherent pull for this probe. */
            const enum qa46_slot_action action =
               qa46_slot_choose(state->source[fi] != NULL, state->probe_poll != NULL);
            const ULONGLONG qSlot = action == QA46_USE ? 0 : qa46_qpc();
            if(timing)timing->slot=qSlot;
            VkResult wr = VK_SUCCESS;
            if (action == QA46_POLL) {
               wr = qa1554_take(state,fi,vkdev);
               /* Pipelined N-3 slot wait: if the oldest slot (3 frames ago) has
                * not retired yet, wait on its fence instead of dropping this frame
                * (slot_busy_skip). Prevents Welcome-spinner / menu end-frame freezes
                * while keeping full CPU/GPU overlap on the 3-slot ring. */
               if (qa46_slot_complete(wr) == QA46_PACE)
                  wr = state->wait_fences(vkdev, 1, &state->fence[fi], VK_TRUE, 2000000000ULL);
            } else if (action == QA46_LEGACY_WAIT)
               wr = state->wait_fences(vkdev, 1, &state->fence[fi], VK_TRUE, 1000000000ULL);
            w46.slot_wait += qa46_elapsed(qSlot);
               if(timing)timing->slot_done=qa46_qpc();
            diag->wait_rc = (int)wr;
            if (action == QA46_POLL && (qa46_slot_complete(wr) == QA46_PACE || wr == VK_TIMEOUT)) {
               diag->phase = "slot_busy_skip";
               ++w46.slot_busy;
               ok = true; /* Keep old source, cmd, semaphore and ring position. */
               goto release_ahb_lock;
            }
            if (wr != VK_SUCCESS) {
               TR_LOG("uavf: direct AHB slot %u fence wait failed %d", fi, (int)wr);
               goto release_ahb_lock;
            }
            for (unsigned j = 0; j < 3; ++j) qa35_probe_collect(state, j);
            if (state->source[fi]) {
               state->source[fi]->lpVtbl->Release(state->source[fi]);
               state->source[fi] = NULL;
            }
            /* Retiring the old pool can wait for the submission queue as well. */
            const ULONGLONG qaLock = qa46_qpc();
            if(timing)timing->queue=qaLock;
            ((void(STDMETHODCALLTYPE *)(vgpu_interop *))interop->lpVtbl->LockSubmissionQueue)(interop);
            w46.interop_lock += qa46_elapsed(qaLock);
            if(timing)timing->queue_acq=qa46_qpc();
            diag->phase = "swapchain";
            if (uavf_ahb_ensure_swapchain(state, vkdev, d.Width, d.Height, vk_fmt, false)) {

               VkImage dst_img = VK_NULL_HANDLE;
               const ULONGLONG qAcquire = qa46_qpc();
               if(timing)timing->acquire=qAcquire;
               VkResult ar = state->wsi_acquire(vkdev, d.Width, d.Height,
                  state->images[0], 500, state->acq_sem[fi], VK_NULL_HANDLE, &dst_img);
               diag->phase = "acquire"; diag->acquire_initial = (int)ar;
               if (ar == VK_ERROR_OUT_OF_DATE_KHR) {
                  state->cached1554.valid=false;
                  diag->recreate = 1;
                  if (uavf_ahb_ensure_swapchain(state, vkdev, d.Width, d.Height, vk_fmt, true)) {
                     ar = state->wsi_acquire(vkdev, d.Width, d.Height,
                        state->images[0], 500, state->acq_sem[fi], VK_NULL_HANDLE, &dst_img);
                  }
               }

               w46.acquire += qa46_elapsed(qAcquire);
               if(timing)timing->acquire_done=qa46_qpc();
               diag->acquire_final = (int)ar;
               if (ar == VK_SUCCESS && dst_img) {
                  diag->phase = "record"; diag->key = ahb_diag34_key((uint64_t)(uintptr_t)dst_img);
                  int img_idx = -1;
                  for (int si = 0; si < 3; si++) {
                     if (state->images[si] == dst_img) { img_idx = si; break; }
                  }
                  diag->image = img_idx;
                  if (img_idx < 0) {
                     ar = VK_ERROR_UNKNOWN;
                     goto fail_acquired_image;
                  }
                  bool reused = state->initialized[img_idx];
                  /* Pool uses RESET_COMMAND_BUFFER_BIT. Vulkan Begin resets a
                   * non-pending private CB implicitly; the preceding positive
                   * slot-fence gate guarantees not pending on reuse. ICD Begin
                   * resets local stream/query/mirror state; remote Begin is
                   * replayed by End. Do not send a redundant Reset RPC. */
                  const ULONGLONG qaEncode = qa46_qpc();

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

                  /* This QA swapchain uses transfer-dst and thus the Android
                   * server's copy path, whose render image has TRANSFER_SRC. */
                  bool probe = probe_frame && state->probe_count < 8 && qa35_probe_prepare(state, fi);
                  if (probe)
                     qa35_probe_record(state, fi, src_img, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                                       d.Width, d.Height, false);
                  VkImageCopy copy = {
                     .srcSubresource = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1 },
                     .dstSubresource = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1 },
                     .extent = { d.Width, d.Height, 1 },
                  };
                  state->cmd_copy(state->cmd[fi],
                     src_img, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                     dst_img, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                     1, &copy);

                  if (probe) {
                     VkImageMemoryBarrier sample = {
                        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
                        .srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT, .dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
                        .oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        .newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                        .image = dst_img, .subresourceRange = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 },
                     };
                     state->cmd_barrier(state->cmd[fi], VK_PIPELINE_STAGE_TRANSFER_BIT,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, NULL, 0, NULL, 1, &sample);
                     qa35_probe_record(state, fi, dst_img, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                                       d.Width, d.Height, true);
                     VkBufferMemoryBarrier host = {
                        .sType = VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER,
                        .srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT, .dstAccessMask = VK_ACCESS_HOST_READ_BIT,
                        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
                        .buffer = state->probe[fi].buf, .size = 32,
                     };
                     state->cmd_barrier(state->cmd[fi], VK_PIPELINE_STAGE_TRANSFER_BIT,
                         VK_PIPELINE_STAGE_HOST_BIT, 0, 0, NULL, 1, &host, 0, NULL);
                  }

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
                        .srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT | (probe ? VK_ACCESS_TRANSFER_READ_BIT : 0),
                        .dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
                        .oldLayout = probe ? VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL : VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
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
                  w46.encode += qa46_elapsed(qaEncode);
                  if (ar == VK_SUCCESS) ++w46.implicit_begin;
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
                  state->cached1554.valid=false;
                  ar = state->reset_fences(vkdev, 1, &state->fence[fi]);
                  if (ar != VK_SUCCESS) goto fail_acquired_image;
                  diag->phase = "submit";
                  const ULONGLONG qSubmit = qa46_qpc();
                  if(timing)timing->submit=qSubmit;
                  ar = state->queue_submit(queue, 1, &si, state->fence[fi]);
                  w46.submit += qa46_elapsed(qSubmit);
                  if(timing)timing->submitted=qa46_qpc();
                  diag->submit_rc = (int)ar;
                  if (ar != VK_SUCCESS) goto fail_acquired_image;
                  if (probe) {
                     ++state->probe_count;
                     state->probe[fi].key = diag->key;
                      state->probe[fi].src_key = ahb_diag34_key((uint64_t)(uintptr_t)src_img);
                      state->probe[fi].call = call;
                      state->probe[fi].probe_width = d.Width;
                      state->probe[fi].probe_height = d.Height;
                      state->probe[fi].d3d_stage = d3d_stage;
                      state->probe[fi].d3d_hr = d3d_hr;
                      d3d_stage = NULL;
                     state->probe[fi].pending = true;
                  }
                  /* DXVK does not track the use of this texture by our raw Vulkan submission. */
                  state->source[fi] = src->pResource;
                  state->source[fi]->lpVtbl->AddRef(state->source[fi]);

                  state->initialized[img_idx] = true;
                  diag->phase = "present_rpc";
                  const ULONGLONG qPresent = qa46_qpc();
                  if(timing)timing->wsi=qPresent;
                  uint32_t mode_flags = 0;
                  if(state->wsi_present_mode && rotation_hint >= DXGI_DDI_MODE_ROTATION_IDENTITY &&
                     rotation_hint <= DXGI_DDI_MODE_ROTATION_ROTATE270){
                     const uint32_t turn=rotation_hint-DXGI_DDI_MODE_ROTATION_IDENTITY;
                     if(!state->geometry_epoch || state->geometry_turn != turn ||
                        state->geometry_width != state->width || state->geometry_height != state->height){
                         state->geometry_epoch=(state->geometry_epoch%UAVF_SCANOUT_EPOCH_MASK)+1;
                         state->geometry_turn=turn;
                         state->geometry_width=state->width;state->geometry_height=state->height;
                     }
                     mode_flags=uavf_present_frame_flags(state->geometry_epoch,turn);
                     ar=state->wsi_present_mode(vkdev,dst_img,queue,state->done_sem[fi],mode_flags);
                  }else{
                     ar=state->wsi_present(vkdev,dst_img,queue,state->done_sem[fi]);
                  }
                  w46.present_rpc += qa46_elapsed(qPresent);
                  if(timing)timing->wsi_done=qa46_qpc();
                  diag->present_rc = (int)ar;
                  /* QA-only transition metadata. No addresses, handles or pixels.
                   * "copy" describes the submitted rectangle, not visibility of its contents. */
                  const uint32_t lane=rotation_hint|(dxgi61 ? 0x100u : 0);
                  static uint32_t last_lane=UINT32_MAX,last_w,last_h,last_flags;
                  static unsigned lane_logs;
                  if (lane_logs < 24 && (lane!=last_lane || d.Width!=last_w ||
                      d.Height!=last_h || mode_flags!=last_flags)) {
                     ++lane_logs; last_lane=lane; last_w=d.Width;last_h=d.Height;
                     last_flags=mode_flags;
                     TR_LOG("QA139_SCANOUT call=%ld callback=%s hint=%u source=%ux%u copy=0,0,%u,%u flags=%08x result=%d",
                            call,dxgi61?"present61":"legacy",rotation_hint,d.Width,d.Height,
                            d.Width,d.Height,(unsigned)mode_flags,(int)ar);
                  }
                  if (ar != VK_SUCCESS && ar != VK_SUBOPTIMAL_KHR) goto fail_acquired_image;
                  state->frame_slot++;
                  diag->phase = "server_accepted";
                  ok = true;
                  goto release_queue;

fail_acquired_image:
                  state->cached1554.valid=false;
                  /* An acquired image or signaled binary semaphore might still belong to this frame. */
                  TR_LOG("uavf: direct AHB frame aborted slot=%u result=%d", fi, (int)ar);
                  state->ready = false;
                  if (state->wsi_retire)
                     state->wsi_retire(vkdev, state->images[0]);
                  state->swapchain_ok = false;
               } else if (ar == VK_NOT_READY || ar == VK_TIMEOUT) {
                  diag->phase = ar == VK_TIMEOUT ? "timeout_skip" : "not_ready_skip";
                  ok = true; /* frame paced by SurfaceFlinger or app backgrounded; do not fall back to CPU readback */
               } else {
                  static LONG acq_logged = 0;
                  if (InterlockedIncrement(&acq_logged) <= 8)
                     TR_LOG("uavf: direct AHB acquire failed ar=%d img=%p", (int)ar, (void *)dst_img);
               }
            }
release_queue:
            ((void(STDMETHODCALLTYPE *)(vgpu_interop *))interop->lpVtbl->ReleaseSubmissionQueue)(interop);
            qa35_probe_collect(state, fi);
         }
release_ahb_lock:
         LeaveCriticalSection(&state->lock);
      }
release_interop:
       ;
   }
   if (d3d_stage) ID3D11Texture2D_Release(d3d_stage);
   interop->lpVtbl->Release(interop);
   surf->lpVtbl->Release(surf);
   return ok;
}

static void
uavf_copy_framebuffer(PTRITON_DEVICE pD, PTRITON_RESOURCE src, const RECT *rects, UINT nrects)
{
   static LONG qa28_fb_calls;
   const LONG call = InterlockedIncrement(&qa28_fb_calls);
   const bool trace = call <= 8;
   if (trace)
      TR_LOG("QA28 fb begin #%ld src=%ux%u", call, src->Width, src->Height);
   if (!src->pResource || !pD->pDev1 || !pD->pCtx1 || vgpu_blob_scanout()) {
      if (trace) TR_LOG("QA28 fb end #%ld escape=not_called reason=precondition", call);
      return;
   }

   ID3D11Texture2D *tex = (ID3D11Texture2D *)src->pResource;
   D3D11_TEXTURE2D_DESC d;
   ID3D11Texture2D_GetDesc(tex, &d);
   if (d.SampleDesc.Count != 1 ||
       (d.Format != DXGI_FORMAT_B8G8R8A8_UNORM && d.Format != DXGI_FORMAT_B8G8R8A8_UNORM_SRGB &&
        d.Format != DXGI_FORMAT_B8G8R8X8_UNORM && d.Format != DXGI_FORMAT_B8G8R8X8_UNORM_SRGB))
   {
      if (trace) TR_LOG("QA28 fb end #%ld escape=not_called reason=format fmt=%u samples=%u",
                        call, (UINT)d.Format, d.SampleDesc.Count);
      return; /* The classic framebuffer consumes BGR byte order. */
   }

   if (vgpu_fb.dev != pD || vgpu_fb.width != d.Width || vgpu_fb.height != d.Height ||
       vgpu_fb.format != d.Format) {
      vgpu_fb_reset();
      D3D11_TEXTURE2D_DESC sd = d;
      sd.MipLevels = 1;
      sd.ArraySize = 1;
      sd.Usage = D3D11_USAGE_STAGING;
      sd.BindFlags = 0;
      sd.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
      sd.MiscFlags = 0;
      HRESULT hr = ID3D11Device1_CreateTexture2D(pD->pDev1, &sd, NULL, &vgpu_fb.staging);
      if (FAILED(hr)) {
         TR_LOG("vgpu: fb present: staging %ux%u fmt=%u failed 0x%08lx", d.Width, d.Height,
                d.Format, hr);
         vgpu_fb.staging = NULL;
         if (trace) TR_LOG("QA28 fb end #%ld escape=not_called staging_hr=0x%08lx", call, hr);
         return;
      }
      vgpu_fb.dev = pD;
      vgpu_fb.width = d.Width;
      vgpu_fb.height = d.Height;
      vgpu_fb.format = d.Format;
      vgpu_fb.need_full = true;
   }

   /* bounding box of the dirty rects, clipped to the frame; whole frame when unknown */
   LONG x0 = 0, y0 = 0, x1 = (LONG)d.Width, y1 = (LONG)d.Height;
   if (rects && nrects && !vgpu_fb.need_full) {
      x0 = (LONG)d.Width, y0 = (LONG)d.Height, x1 = 0, y1 = 0;
      for (UINT i = 0; i < nrects; i++) {
         x0 = min(x0, max(rects[i].left, 0L));
         y0 = min(y0, max(rects[i].top, 0L));
         x1 = max(x1, min(rects[i].right, (LONG)d.Width));
         y1 = max(y1, min(rects[i].bottom, (LONG)d.Height));
      }
      if (x1 <= x0 || y1 <= y0) {
         if (trace) TR_LOG("QA28 fb end #%ld escape=not_called reason=no_dirty_pixels", call);
         return; /* nothing visible changed */
      }
   }

   LARGE_INTEGER t[3];
   QueryPerformanceCounter(&t[0]);
   ULONGLONG q62start=GetTickCount64();
   D3D11_BOX box = { (UINT)x0, (UINT)y0, 0, (UINT)x1, (UINT)y1, 1 };
   ID3D11DeviceContext1_CopySubresourceRegion(pD->pCtx1, (ID3D11Resource *)vgpu_fb.staging, 0,
                                              (UINT)x0, (UINT)y0, 0, src->pResource, 0, &box);
   D3D11_MAPPED_SUBRESOURCE m;
   HRESULT hr = ID3D11DeviceContext1_Map(pD->pCtx1, (ID3D11Resource *)vgpu_fb.staging, 0,
                                         D3D11_MAP_READ, 0, &m);
   if (FAILED(hr)) {
      TR_LOG("vgpu: fb present: map failed 0x%08lx", hr);
      if (trace) TR_LOG("QA28 fb end #%ld escape=not_called map_hr=0x%08lx", call, hr);
      return;
   }

   QueryPerformanceCounter(&t[1]);
   q62present(2,x1-x0,y1-y0,(LONG)(GetTickCount64()-q62start));
   if (!m.pData || (SIZE_T)m.RowPitch < (SIZE_T)x1 * 4) {
      ID3D11DeviceContext1_Unmap(pD->pCtx1, (ID3D11Resource *)vgpu_fb.staging, 0);
      vgpu_fb.need_full = true;
      if (trace) TR_LOG("QA28 fb end #%ld escape=not_called reason=bad_map", call);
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
   if (vgpu_tearcheck_enabled())
      vgpu_tearcheck((const uint8_t *)m.pData + (SIZE_T)y0 * m.RowPitch + (SIZE_T)x0 * 4, m.RowPitch, x1 - x0,
                     y1 - y0, d.Format);

   VIOGPU_ESCAPE esc;
   memset(&esc, 0, sizeof(esc));
   esc.Type = VIOGPU_FB_PRESENT;
   esc.DataLength = sizeof(esc.FbPresent);
   esc.FbPresent.Pixels = VioGpuUmPtr((const uint8_t *)m.pData + (SIZE_T)y0 * m.RowPitch + (SIZE_T)x0 * 4);
   esc.FbPresent.Width = (ULONG)(x1 - x0);
   esc.FbPresent.Height = (ULONG)(y1 - y0);
   esc.FbPresent.Pitch = m.RowPitch;
   esc.FbPresent.Format = d.Format;
   esc.FbPresent.DstX = (ULONG)x0;
   esc.FbPresent.DstY = (ULONG)y0;
   hr = tritonKmEscape(&pD->Km, &esc);
   if (trace)
      TR_LOG("QA28 fb end #%ld frame=%ux%u copy=%ux%u escape_hr=0x%08lx need_full=%u",
             call, d.Width, d.Height, esc.FbPresent.Width, esc.FbPresent.Height,
             hr, (UINT)esc.FbPresent.NeedFull);
   ID3D11DeviceContext1_Unmap(pD->pCtx1, (ID3D11Resource *)vgpu_fb.staging, 0);
   QueryPerformanceCounter(&t[2]);
   vgpu_fb.need_full = FAILED(hr) || esc.FbPresent.NeedFull;
   vgpu_fb_stats((UINT64)(x1 - x0) * (UINT64)(y1 - y0), (UINT64)d.Width * d.Height, t);

   static LONG failures;
   if (FAILED(hr) && InterlockedIncrement(&failures) <= 3)
      TR_LOG("vgpu: fb present escape failed 0x%08lx (%ux%u)", hr, d.Width, d.Height);
}

void
vgpuFbPresentMode(PTRITON_DEVICE pD, PTRITON_RESOURCE src, const RECT *rects, UINT nrects, UINT rotation_hint, UINT dxgi61, struct qa145_times *timing)
{
   if (!src->pResource || !pD->pDev1 || !pD->pCtx1 || vgpu_blob_scanout())
      return;
   static LONG diag34_calls, diag34_nonpresent;
   const LONG call = InterlockedIncrement(&diag34_calls);
   struct uavf_ahb_diag34 diag = {
      .phase = "entry", .slot = -1, .image = -1, .wait_rc = INT32_MIN,
      .acquire_initial = INT32_MIN, .acquire_final = INT32_MIN,
      .submit_rc = INT32_MIN, .present_rc = INT32_MIN,
   };
   if (src->IsPresentable) ++w46.eligible;
   if(timing)timing->entry=qa46_qpc();
   const bool direct = uavf_avf_direct_present(pD, src, &diag, call, rotation_hint, dxgi61,timing);
   if(timing){
       timing->acquire_rc=diag.acquire_final;timing->submit_rc=diag.submit_rc;
       timing->wsi_rc=diag.present_rc;timing->direct=direct;
   }
   const bool accepted = diag.present_rc == VK_SUCCESS || diag.present_rc == VK_SUBOPTIMAL_KHR;
   if(accepted||!direct)q62present(accepted?0:1,diag.width,diag.height,0);
   if (accepted) ++w46.accepted;
   if (diag.acquire_final == VK_NOT_READY) ++w46.paced;
   if (!direct) ++w46.fallback;
   if (call <= 12 || ((!accepted || diag.recreate)
                      && InterlockedIncrement(&diag34_nonpresent) <= 48))
      TR_LOG("W34: call=%ld phase=%s key=%08x %ux%u dxgi=%u vk=%u layout=%u slot=%d image=%d recreate=%u wait=%d acq0=%d acq1=%d submit=%d present=%d direct=%u fb_copy=%u",
             (long)call, diag.phase, diag.key, diag.width, diag.height, diag.dxgi_fmt, diag.vk_fmt,
             diag.src_layout, diag.slot, diag.image, diag.recreate, diag.wait_rc,
             diag.acquire_initial, diag.acquire_final, diag.submit_rc, diag.present_rc,
             (unsigned)direct, (unsigned)!direct);
   if (direct)
      return;
   AcquireSRWLockExclusive(&uavf_fb_lock);
   uavf_copy_framebuffer(pD, src, rects, nrects);
   ReleaseSRWLockExclusive(&uavf_fb_lock);
}

void vgpuFbPresent(PTRITON_DEVICE pD, PTRITON_RESOURCE src, const RECT *rects, UINT nrects)
{
   vgpuFbPresentMode(pD,src,rects,nrects,DXGI_DDI_MODE_ROTATION_UNSPECIFIED,0,NULL);
}

/* ---- blt-model windowed presents ---------------------------------------- */

/* A blt-model present reaches DWM through the KMD: GenerateBltPresent copies
 * the source allocation into DWM's redirection surface (a guest-memory
 * "coherent" virgl 3D resource) with a virgl copy on the host.  That copy
 * cannot read Venus memory, so present from a coherent virgl 3D allocation
 * instead, filled on the CPU from the finished frame: the KMD then emits
 * TRANSFER_TO_HOST + copy, the path ordinary windows already use.
 * Called under tritonPresentLock. */

void
vgpuBltSourceRelease(PTRITON_DEVICE pD, PTRITON_RESOURCE r)
{
   if (r->pVgpuStaging) {
      ID3D11Texture2D_Release(r->pVgpuStaging);
      r->pVgpuStaging = NULL;
   }
   if (r->pVgpuStagingPrev) {
      ID3D11Texture2D_Release(r->pVgpuStagingPrev);
      r->pVgpuStagingPrev = NULL;
   }
   r->vgpuPrevValid = FALSE;
   r->vgpuFastRun = 0;
   r->vgpuLastBltQpc = 0;
   for (UINT i = 0; i < VGPU_BLT_SOURCE_RING; i++) {
      if (r->hVgpuCoherent[i] && pD && pD->KTCallbacks.pfnDeallocateCb) {
         D3DDDICB_DEALLOCATE da;
         memset(&da, 0, sizeof(da));
         da.NumAllocations = 1;
         da.HandleList = &r->hVgpuCoherent[i];
         pD->KTCallbacks.pfnDeallocateCb(pD->hRTDevice.handle, &da);
      }
      r->hVgpuCoherent[i] = 0;
   }
   r->vgpuCoherentNext = 0;
   r->vgpuCoherentW = r->vgpuCoherentH = 0;
}

static bool
vgpu_is_rgba8(DXGI_FORMAT f)
{
   return f == DXGI_FORMAT_R8G8B8A8_UNORM || f == DXGI_FORMAT_R8G8B8A8_UNORM_SRGB ||
          f == DXGI_FORMAT_R8G8B8A8_TYPELESS;
}

static bool
vgpu_is_bgra8(DXGI_FORMAT f)
{
   return f == DXGI_FORMAT_B8G8R8A8_UNORM || f == DXGI_FORMAT_B8G8R8A8_UNORM_SRGB ||
          f == DXGI_FORMAT_B8G8R8A8_TYPELESS || f == DXGI_FORMAT_B8G8R8X8_UNORM ||
          f == DXGI_FORMAT_B8G8R8X8_UNORM_SRGB || f == DXGI_FORMAT_B8G8R8X8_TYPELESS;
}

/* VGPU_STATS_EVERY=<n> overrides the 600-frame interval of both statistics. */
static UINT
vgpu_stats_every(void)
{
   static UINT every;
   if (!every) {
      const char *e = getenv("VGPU_STATS_EVERY");
      every = (e && atoi(e) > 1) ? (UINT)atoi(e) : 600;
   }
   return every;
}

/* Time spent after the GPU gate: the framebuffer copy (scanout presents) and
 * the runtime's present callback, where dxgkrnl throttles the caller; logged
 * every 300 presents of each kind. */
void
vgpuPresentTailStats(BOOL windowed, const LARGE_INTEGER *t1, const LARGE_INTEGER *t2, const LARGE_INTEGER *t3)
{
   static LARGE_INTEGER freq;
   static double fb[2], cb[2], cbmax[2];
   static UINT n[2];
   const int k = windowed ? 1 : 0;
   if (!freq.QuadPart)
      QueryPerformanceFrequency(&freq);
   const double us = 1e6 / (double)freq.QuadPart;
   const double c = (double)(t3->QuadPart - t2->QuadPart) * us;
   fb[k] += (double)(t2->QuadPart - t1->QuadPart) * us;
   cb[k] += c;
   if (c > cbmax[k])
      cbmax[k] = c;
   if (++n[k] == 300) {
      TR_LOG("vgpu: %s present tail n=300 avg us: fb=%u cb=%u (max %u)", windowed ? "windowed" : "scanout",
             (UINT)(fb[k] / 300), (UINT)(cb[k] / 300), (UINT)cbmax[k]);
      fb[k] = cb[k] = cbmax[k] = 0;
      n[k] = 0;
   }
}

/* Per-process present statistics, logged every 600 windowed presents: count by
 * DXGI present flags, average FlushAndGate (GPU wait) time and the gap between
 * presents. */
void
vgpuPresentStats(UINT flags, BOOL windowed, const LARGE_INTEGER *t0, const LARGE_INTEGER *t1)
{
   static LARGE_INTEGER freq, last;
   static double gate, gap;
   static UINT n, blt, flip, other;
   if (!windowed) {
      /* scanout presents (DWM): own counters, logged every 300 */
      static LARGE_INTEGER plast;
      static double pgate, pgap;
      static UINT pn;
      if (!freq.QuadPart)
         QueryPerformanceFrequency(&freq);
      const double pus = 1e6 / (double)freq.QuadPart;
      pgate += (double)(t1->QuadPart - t0->QuadPart) * pus;
      if (plast.QuadPart)
         pgap += (double)(t0->QuadPart - plast.QuadPart) * pus;
      plast = *t1;
      if (++pn == 300) {
         TR_LOG("vgpu: scanout present stats n=%u avg us: gate=%u gap=%u (%.1f fps)", pn, (UINT)(pgate / pn),
                (UINT)(pgap / (pn - 1)), 1e6 * (pn - 1) / (pgap ? pgap : 1));
         pgate = pgap = 0;
         pn = 0;
      }
      return;
   }
   if (!freq.QuadPart)
      QueryPerformanceFrequency(&freq);
   const double us = 1e6 / (double)freq.QuadPart;
   gate += (double)(t1->QuadPart - t0->QuadPart) * us;
   if (last.QuadPart)
      gap += (double)(t0->QuadPart - last.QuadPart) * us;
   last = *t1;
   if (flags & 0x1)
      blt++;
   else if (flags & 0x2)
      flip++;
   else
      other++;
   if (++n == vgpu_stats_every()) {
      TR_LOG("vgpu: present stats n=%u blt=%u flip=%u other=%u avg us: gate=%u gap=%u", n, blt, flip, other,
             (UINT)(gate / n), (UINT)(gap / (n - 1)));
      gate = gap = 0;
      n = blt = flip = other = 0;
   }
}

/* VGPU_BLT_STATS: per-process averages of the blt-source stages, every 600 frames.
 * wait = GPU copy + Map (stall), lock = pfnLockCb, copy = CPU row copy,
 * unlock = Unlock + Unmap, gap = time between successive blt presents. */
static void
vgpu_blt_stats(UINT w, UINT h, const LARGE_INTEGER bt[5])
{
   static LARGE_INTEGER freq, last;
   static double acc[5];
   static UINT n;
   if (!freq.QuadPart)
      QueryPerformanceFrequency(&freq);
   const double ms = 1000.0 / (double)freq.QuadPart;
   for (int i = 0; i < 4; i++)
      acc[i] += (double)(bt[i + 1].QuadPart - bt[i].QuadPart) * ms;
   if (last.QuadPart)
      acc[4] += (double)(bt[0].QuadPart - last.QuadPart) * ms;
   last = bt[4];
   if (++n == vgpu_stats_every()) {
      /* integer microseconds: TR_LOG has no floating-point formatting */
      TR_LOG("vgpu: blt stats %ux%u avg us: wait=%u lock=%u copy=%u unlock=%u gap=%u",
             w, h, (UINT)(acc[0] * 1000 / n), (UINT)(acc[1] * 1000 / n), (UINT)(acc[2] * 1000 / n),
             (UINT)(acc[3] * 1000 / n), (UINT)(acc[4] * 1000 / (n - 1)));
      memset(acc, 0, sizeof(acc));
      n = 0;
   }
}

ULONGLONG
vgpuMintAllocCookie(void)
{
   static volatile LONG counter;
   return ((ULONGLONG)GetCurrentProcessId() << 32) | 0x80000000u |
          ((UINT)InterlockedIncrement(&counter) & 0x7fffffffu);
}

/* One coherent virgl 3D allocation for blt sources (see vgpuBltSource); 0 on failure. */
static D3DKMT_HANDLE
vgpu_blt_coherent_alloc(PTRITON_DEVICE pD, UINT width, UINT height, UINT format, UINT pixel_bytes)
{
   if (!pD->KTCallbacks.pfnMapGpuVirtualAddressCb || !pD->KTCallbacks.pfnDeallocateCb)
      return 0;

   /* The trailing lookup cookie makes the KMD's DxgkDdiOpenAllocation
    * resolve THIS allocation; without one it falls back to the KMT handle
    * map, where a stale entry with the same handle value (another
    * process's allocation) wins and the blt reads the wrong surface.
    * Bit 31 keeps these apart from Venus' per-process cookie counter. */
   VIOGPU_CREATE_ALLOCATION_EXCHANGE_EX axe;
   memset(&axe, 0, sizeof(axe));
   axe.LookupCookie = vgpuMintAllocCookie();
   VIOGPU_CREATE_ALLOCATION_EXCHANGE *ax = &axe.Base;
   vgpuInitBltAllocation(ax, width, height);
   ax->Options3D.format = format;
   ax->Size = (ULONGLONG)width * height * pixel_bytes;

   D3DDDI_ALLOCATIONINFO2 ai;
   memset(&ai, 0, sizeof(ai));
   ai.pPrivateDriverData = &axe;
   ai.PrivateDriverDataSize = sizeof(axe);
   D3DDDICB_ALLOCATE cb;
   memset(&cb, 0, sizeof(cb));
   cb.NumAllocations = 1;
   cb.pAllocationInfo2 = &ai;
   HRESULT hr = pD->KTCallbacks.pfnAllocateCb(pD->hRTDevice.handle, &cb);
   if (FAILED(hr) || !ai.hAllocation) {
      static LONG n;
      if (InterlockedIncrement(&n) <= 3)
         TR_LOG("vgpu: blt source: coherent %ux%u allocation failed 0x%08lx", width, height, hr);
      return 0;
   }
   hr = tritonKmRequestResidency(&pD->Km, ai.hAllocation);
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

D3DKMT_HANDLE
vgpuBltSource(PTRITON_DEVICE pD, PTRITON_RESOURCE src, BOOL *pAsync)
{
   *pAsync = FALSE;
   /* the companion holds the resolved / single-subresource copy of the frame */
   ID3D11Resource *copy_src = src->pPresentCompanion ? src->pPresentCompanion : src->pResource;
   if (!copy_src || !pD->pDev1 || !pD->pCtx1 || !pD->KTCallbacks.pfnAllocateCb ||
       !pD->KTCallbacks.pfnLockCb || !pD->KTCallbacks.pfnUnlockCb)
      return 0;

   D3D11_TEXTURE2D_DESC d;
   ID3D11Texture2D_GetDesc((ID3D11Texture2D *)copy_src, &d);
   const bool alpha_only = d.Format == DXGI_FORMAT_A8_UNORM;
   const UINT pixel_bytes = alpha_only ? 1 : 4;
   const UINT format = npt_shared_texture_virgl_copy_format(d.Format);
   if (d.SampleDesc.Count != 1 || !format ||
       (!alpha_only && !vgpu_is_rgba8(d.Format) && !vgpu_is_bgra8(d.Format))) {
      static LONG n;
      if (InterlockedIncrement(&n) <= 3)
         TR_LOG("vgpu: blt source: unsupported fmt=%u samples=%u", (UINT)d.Format, d.SampleDesc.Count);
      return 0;
   }

   if (src->vgpuCoherentW != d.Width || src->vgpuCoherentH != d.Height || !src->hVgpuCoherent[0]) {
      vgpuBltSourceRelease(pD, src);

      for (UINT k = 0; k < VGPU_BLT_SOURCE_RING; k++) {
         src->hVgpuCoherent[k] = vgpu_blt_coherent_alloc(pD, d.Width, d.Height, format, pixel_bytes);
         if (!src->hVgpuCoherent[k]) {
            vgpuBltSourceRelease(pD, src);
            return 0;
         }
      }
      D3D11_TEXTURE2D_DESC sd = d;
      sd.MipLevels = 1;
      sd.ArraySize = 1;
      sd.Usage = D3D11_USAGE_STAGING;
      sd.BindFlags = 0;
      sd.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
      sd.MiscFlags = 0;
      if (FAILED(ID3D11Device1_CreateTexture2D(pD->pDev1, &sd, NULL, &src->pVgpuStaging))) {
         vgpuBltSourceRelease(pD, src);
         return 0;
      }
      src->vgpuCoherentW = d.Width;
      src->vgpuCoherentH = d.Height;
   }

   LARGE_INTEGER bt[5];
   QueryPerformanceCounter(&bt[0]);
   ULONGLONG q62start=GetTickCount64();
   ID3D11Texture2D *readback = src->pVgpuStaging;
   ID3D11DeviceContext1_CopySubresourceRegion(pD->pCtx1, (ID3D11Resource *)readback, 0, 0, 0, 0,
                                              copy_src, 0, NULL);
   D3D11_MAPPED_SUBRESOURCE m;
   if (FAILED(ID3D11DeviceContext1_Map(pD->pCtx1, (ID3D11Resource *)readback, 0,
                                       D3D11_MAP_READ, 0, &m)))
      return 0;
   const SIZE_T row = (SIZE_T)d.Width * pixel_bytes;
   if (!m.pData || m.RowPitch < row) {
      ID3D11DeviceContext1_Unmap(pD->pCtx1, (ID3D11Resource *)readback, 0);
      return 0;
   }
   QueryPerformanceCounter(&bt[1]);
   q62present(3,d.Width,d.Height,(LONG)(GetTickCount64()-q62start));

   /* next ring slot: the previous presents' slots may still be waiting in the KMD for DWM's
    * next frame boundary */
   const D3DKMT_HANDLE coherent = src->hVgpuCoherent[src->vgpuCoherentNext];
   src->vgpuCoherentNext = (src->vgpuCoherentNext + 1) % VGPU_BLT_SOURCE_RING;
   D3DDDICB_LOCK lock;
   memset(&lock, 0, sizeof(lock));
   lock.hAllocation = coherent;
   lock.Flags.WriteOnly = 1;
   HRESULT hr = pD->KTCallbacks.pfnLockCb(pD->hRTDevice.handle, &lock);
   QueryPerformanceCounter(&bt[2]);
   bt[3] = bt[2];
   D3DKMT_HANDLE ret = 0;
   if (FAILED(hr) || !lock.pData) {
      static LONG n;
      if (InterlockedIncrement(&n) <= 5)
         TR_LOG("vgpu: blt source: Lock(0x%x) failed 0x%08lx", coherent, hr);
   }
   if (SUCCEEDED(hr) && lock.pData) {
      if (!alpha_only && vgpu_tearcheck_enabled())
         vgpu_tearcheck((const uint8_t *)m.pData, m.RowPitch, (LONG)d.Width, (LONG)d.Height, d.Format);
      // Allocation format and row width match the bytes exposed by DXVK.
      for (UINT y = 0; y < d.Height; y++) {
         const uint8_t *s = (const uint8_t *)m.pData + (SIZE_T)y * m.RowPitch;
         uint8_t *t = (uint8_t *)lock.pData + (SIZE_T)y * row;
         memcpy(t, s, row);
      }
      {
         static LONG n;
         if (!alpha_only && d.Width >= 2000 && InterlockedIncrement(&n) <= 6) {
            const uint32_t *c = (const uint32_t *)((const uint8_t *)m.pData +
                                                   (SIZE_T)(d.Height / 2) * m.RowPitch) + d.Width / 2;
            const uint32_t *c0 = (const uint32_t *)m.pData;
            TR_LOG("vgpu: blt source %ux%u fmt=%u center=0x%08x corner=0x%08x alloc=0x%x",
                   d.Width, d.Height, (UINT)d.Format, *c, *c0, coherent);
         }
      }
      QueryPerformanceCounter(&bt[3]);
      D3DDDICB_UNLOCK unlock;
      memset(&unlock, 0, sizeof(unlock));
      unlock.NumAllocations = 1;
      unlock.phAllocations = &coherent;
      hr = pD->KTCallbacks.pfnUnlockCb(pD->hRTDevice.handle, &unlock);
      if (SUCCEEDED(hr))
         ret = coherent;
      else
         TR_LOG("uavf: blt source unlock failed 0x%08lx", hr);
   } else {
      static LONG n;
      if (InterlockedIncrement(&n) <= 3)
         TR_LOG("vgpu: blt source: lock failed 0x%08lx", hr);
   }
   ID3D11DeviceContext1_Unmap(pD->pCtx1, (ID3D11Resource *)readback, 0);
   QueryPerformanceCounter(&bt[4]);
   vgpu_blt_stats(d.Width, d.Height, bt);
   return ret;
}

/* ---- format tables (from npt_shared_texture.c) --------------------------- */

uint32_t
npt_shared_texture_host_format(uint32_t dxgi_format)
{
   switch (dxgi_format) {
   case DXGI_FORMAT_R8G8B8A8_UNORM_SRGB:
   case DXGI_FORMAT_R8G8B8A8_TYPELESS:
      return DXGI_FORMAT_R8G8B8A8_UNORM;
   case DXGI_FORMAT_B8G8R8A8_UNORM_SRGB:
   case DXGI_FORMAT_B8G8R8A8_TYPELESS:
      return DXGI_FORMAT_B8G8R8A8_UNORM;
   default:
      return dxgi_format;
   }
}

uint32_t
npt_shared_texture_virgl_format(uint32_t dxgi_format)
{
   switch (dxgi_format) {
   case DXGI_FORMAT_A8_UNORM: return VIRGL_FORMAT_A8_UNORM;
   case DXGI_FORMAT_B8G8R8A8_UNORM: return VIRGL_FORMAT_B8G8R8A8_UNORM;
   case DXGI_FORMAT_B8G8R8X8_UNORM: return VIRGL_FORMAT_B8G8R8X8_UNORM;
   case DXGI_FORMAT_R8G8B8A8_UNORM: return VIRGL_FORMAT_R8G8B8A8_UNORM;
   default:
      TR_LOG("uavf: no scanout encoding for DXGI format %u", dxgi_format);
      return VIRGL_FORMAT_NONE;
   }
}

uint32_t
npt_shared_texture_virgl_copy_format(uint32_t dxgi_format)
{
   switch (dxgi_format) {
   case DXGI_FORMAT_A8_UNORM: return VIRGL_FORMAT_A8_UNORM;
   case DXGI_FORMAT_B8G8R8A8_UNORM:
   case DXGI_FORMAT_B8G8R8A8_UNORM_SRGB:
   case DXGI_FORMAT_B8G8R8A8_TYPELESS:
      return VIRGL_FORMAT_B8G8R8A8_UNORM;
   case DXGI_FORMAT_B8G8R8X8_UNORM:
   case DXGI_FORMAT_B8G8R8X8_UNORM_SRGB:
   case DXGI_FORMAT_B8G8R8X8_TYPELESS:
      return VIRGL_FORMAT_B8G8R8X8_UNORM;
   case DXGI_FORMAT_R8G8B8A8_UNORM:
   case DXGI_FORMAT_R8G8B8A8_UNORM_SRGB:
   case DXGI_FORMAT_R8G8B8A8_TYPELESS:
      return VIRGL_FORMAT_R8G8B8A8_UNORM;
   case DXGI_FORMAT_R10G10B10A2_UNORM:
   case DXGI_FORMAT_R10G10B10A2_TYPELESS:
      return VIRGL_FORMAT_R10G10B10A2_UNORM;
   case DXGI_FORMAT_R16G16B16A16_FLOAT:
   case DXGI_FORMAT_R16G16B16A16_TYPELESS:
      return VIRGL_FORMAT_R16G16B16A16_FLOAT;
   case DXGI_FORMAT_B5G6R5_UNORM:   return VIRGL_FORMAT_B5G6R5_UNORM;
   case DXGI_FORMAT_B5G5R5A1_UNORM: return VIRGL_FORMAT_B5G5R5A1_UNORM;
   case DXGI_FORMAT_B4G4R4A4_UNORM: return VIRGL_FORMAT_B4G4R4A4_UNORM;
   default:                         return 0;
   }
}

