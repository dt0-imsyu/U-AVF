/* SPDX-License-Identifier: LicenseRef-UAVF-1.0
 * Multi-arch vulkan-1.dll ICD trampoline (ARM64 / ARM64EC / x86 WOW64)
 * Flat DIRID 13 DriverStore: loads arch-matching sibling MaliBridge ICD.
 */
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <vulkan/vulkan.h>

#if defined(_M_IX86) || defined(__i386__)
#define UAVF_ICD_DLL_W L"x86_vulkan_malibridge.dll"
#elif defined(_M_ARM64EC) || defined(_ARM64EC_)
#define UAVF_ICD_DLL_W L"ec_vulkan_malibridge.dll"
#else
#define UAVF_ICD_DLL_W L"vulkan_malibridge.dll"
#endif

static HMODULE g_self;
static HMODULE g_icd;
static PFN_vkGetInstanceProcAddr g_gipa;
static PFN_vkGetDeviceProcAddr g_gdpa;
static INIT_ONCE g_once = INIT_ONCE_STATIC_INIT;

BOOL WINAPI DllMain(HINSTANCE hInst, DWORD reason, LPVOID reserved)
{
    (void)reserved;
    if (reason == DLL_PROCESS_ATTACH) {
        g_self = hInst;
        DisableThreadLibraryCalls(hInst);
    }
    return TRUE;
}

static BOOL CALLBACK load_icd_once(PINIT_ONCE once, PVOID param, PVOID *ctx)
{
    (void)once; (void)param; (void)ctx;
    WCHAR path[MAX_PATH];
    DWORD n = GetModuleFileNameW(g_self, path, MAX_PATH);
    while (n && path[n - 1] != L'\\') n--;
    path[n] = 0;
    if (n + 40 < MAX_PATH) {
        wcscat(path, UAVF_ICD_DLL_W);
        g_icd = LoadLibraryExW(path, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);
    }
    if (!g_icd)
        g_icd = LoadLibraryW(UAVF_ICD_DLL_W);
    if (!g_icd)
        g_icd = LoadLibraryW(L"C:\\Program Files\\U-AVF\\Graphics\\vulkan_malibridge.dll");
    if (g_icd) {
        g_gipa = (PFN_vkGetInstanceProcAddr)(void *)GetProcAddress(g_icd, "vk_icdGetInstanceProcAddr");
        if (g_gipa)
            g_gdpa = (PFN_vkGetDeviceProcAddr)g_gipa(NULL, "vkGetDeviceProcAddr");
    }
    return TRUE;
}

static void ensure_icd(void)
{
    InitOnceExecuteOnce(&g_once, load_icd_once, NULL, NULL);
}

__declspec(dllexport) VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL
vkGetInstanceProcAddr(VkInstance instance, const char *pName)
{
    ensure_icd();
    if (!g_gipa) return NULL;
    return g_gipa(instance, pName);
}

__declspec(dllexport) VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL
vkGetDeviceProcAddr(VkDevice device, const char *pName)
{
    ensure_icd();
    if (g_gipa && !g_gdpa)
        g_gdpa = (PFN_vkGetDeviceProcAddr)g_gipa(NULL, "vkGetDeviceProcAddr");
    if (g_gdpa) return g_gdpa(device, pName);
    return g_gipa ? g_gipa(NULL, pName) : NULL;
}

__declspec(dllexport) VKAPI_ATTR VkResult VKAPI_CALL
vkCreateInstance(const VkInstanceCreateInfo *pCreateInfo, const VkAllocationCallbacks *pAllocator, VkInstance *pInstance)
{
    PFN_vkCreateInstance fn = (PFN_vkCreateInstance)vkGetInstanceProcAddr(NULL, "vkCreateInstance");
    return fn ? fn(pCreateInfo, pAllocator, pInstance) : VK_ERROR_INITIALIZATION_FAILED;
}

__declspec(dllexport) VKAPI_ATTR VkResult VKAPI_CALL
vkEnumerateInstanceExtensionProperties(const char *pLayerName, uint32_t *pPropertyCount, VkExtensionProperties *pProperties)
{
    PFN_vkEnumerateInstanceExtensionProperties fn = (PFN_vkEnumerateInstanceExtensionProperties)
        vkGetInstanceProcAddr(NULL, "vkEnumerateInstanceExtensionProperties");
    return fn ? fn(pLayerName, pPropertyCount, pProperties) : VK_ERROR_INITIALIZATION_FAILED;
}

__declspec(dllexport) VKAPI_ATTR VkResult VKAPI_CALL
vkEnumerateInstanceLayerProperties(uint32_t *pPropertyCount, VkLayerProperties *pProperties)
{
    if (!pPropertyCount) return VK_ERROR_INITIALIZATION_FAILED;
    *pPropertyCount = 0;
    return VK_SUCCESS;
}

__declspec(dllexport) VKAPI_ATTR VkResult VKAPI_CALL
vkEnumerateInstanceVersion(uint32_t *pApiVersion)
{
    PFN_vkEnumerateInstanceVersion fn = (PFN_vkEnumerateInstanceVersion)
        vkGetInstanceProcAddr(NULL, "vkEnumerateInstanceVersion");
    if (fn) return fn(pApiVersion);
    if (pApiVersion) *pApiVersion = VK_API_VERSION_1_3;
    return VK_SUCCESS;
}
