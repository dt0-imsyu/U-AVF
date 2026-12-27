/* SPDX-License-Identifier: LicenseRef-UAVF-1.0
 * Multi-arch vulkan-1.dll ICD trampoline (ARM64 / ARM64EC / x86 WOW64)
 * Flat DIRID 13 DriverStore: loads arch-matching sibling MaliBridge ICD.
 * Exports Vulkan 1.0 core loader entrypoints (including vkDestroyInstance for GravityMark).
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

__declspec(dllexport) VKAPI_ATTR void VKAPI_CALL
vkDestroyInstance(VkInstance instance, const VkAllocationCallbacks *pAllocator)
{
    PFN_vkDestroyInstance fn = (PFN_vkDestroyInstance)vkGetInstanceProcAddr(instance, "vkDestroyInstance");
    if (fn) fn(instance, pAllocator);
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

__declspec(dllexport) VKAPI_ATTR VkResult VKAPI_CALL
vkEnumeratePhysicalDevices(VkInstance instance, uint32_t *pPhysicalDeviceCount, VkPhysicalDevice *pPhysicalDevices)
{
    PFN_vkEnumeratePhysicalDevices fn = (PFN_vkEnumeratePhysicalDevices)vkGetInstanceProcAddr(instance, "vkEnumeratePhysicalDevices");
    return fn ? fn(instance, pPhysicalDeviceCount, pPhysicalDevices) : VK_ERROR_INITIALIZATION_FAILED;
}

__declspec(dllexport) VKAPI_ATTR void VKAPI_CALL
vkGetPhysicalDeviceProperties(VkPhysicalDevice physicalDevice, VkPhysicalDeviceProperties *pProperties)
{
    PFN_vkGetPhysicalDeviceProperties fn = (PFN_vkGetPhysicalDeviceProperties)vkGetInstanceProcAddr(NULL, "vkGetPhysicalDeviceProperties");
    if (fn) fn(physicalDevice, pProperties);
}

__declspec(dllexport) VKAPI_ATTR void VKAPI_CALL
vkGetPhysicalDeviceProperties2(VkPhysicalDevice physicalDevice, VkPhysicalDeviceProperties2 *pProperties)
{
    PFN_vkGetPhysicalDeviceProperties2 fn = (PFN_vkGetPhysicalDeviceProperties2)vkGetInstanceProcAddr(NULL, "vkGetPhysicalDeviceProperties2");
    if (fn) fn(physicalDevice, pProperties);
}

__declspec(dllexport) VKAPI_ATTR void VKAPI_CALL
vkGetPhysicalDeviceFeatures(VkPhysicalDevice physicalDevice, VkPhysicalDeviceFeatures *pFeatures)
{
    PFN_vkGetPhysicalDeviceFeatures fn = (PFN_vkGetPhysicalDeviceFeatures)vkGetInstanceProcAddr(NULL, "vkGetPhysicalDeviceFeatures");
    if (fn) fn(physicalDevice, pFeatures);
}

__declspec(dllexport) VKAPI_ATTR void VKAPI_CALL
vkGetPhysicalDeviceFeatures2(VkPhysicalDevice physicalDevice, VkPhysicalDeviceFeatures2 *pFeatures)
{
    PFN_vkGetPhysicalDeviceFeatures2 fn = (PFN_vkGetPhysicalDeviceFeatures2)vkGetInstanceProcAddr(NULL, "vkGetPhysicalDeviceFeatures2");
    if (fn) fn(physicalDevice, pFeatures);
}

__declspec(dllexport) VKAPI_ATTR void VKAPI_CALL
vkGetPhysicalDeviceQueueFamilyProperties(VkPhysicalDevice physicalDevice, uint32_t *pCount, VkQueueFamilyProperties *pProps)
{
    PFN_vkGetPhysicalDeviceQueueFamilyProperties fn = (PFN_vkGetPhysicalDeviceQueueFamilyProperties)
        vkGetInstanceProcAddr(NULL, "vkGetPhysicalDeviceQueueFamilyProperties");
    if (fn) fn(physicalDevice, pCount, pProps);
}

__declspec(dllexport) VKAPI_ATTR void VKAPI_CALL
vkGetPhysicalDeviceMemoryProperties(VkPhysicalDevice physicalDevice, VkPhysicalDeviceMemoryProperties *pMemoryProperties)
{
    PFN_vkGetPhysicalDeviceMemoryProperties fn = (PFN_vkGetPhysicalDeviceMemoryProperties)
        vkGetInstanceProcAddr(NULL, "vkGetPhysicalDeviceMemoryProperties");
    if (fn) fn(physicalDevice, pMemoryProperties);
}

__declspec(dllexport) VKAPI_ATTR VkResult VKAPI_CALL
vkEnumerateDeviceExtensionProperties(VkPhysicalDevice physicalDevice, const char *pLayerName, uint32_t *pCount, VkExtensionProperties *pProps)
{
    PFN_vkEnumerateDeviceExtensionProperties fn = (PFN_vkEnumerateDeviceExtensionProperties)
        vkGetInstanceProcAddr(NULL, "vkEnumerateDeviceExtensionProperties");
    return fn ? fn(physicalDevice, pLayerName, pCount, pProps) : VK_ERROR_INITIALIZATION_FAILED;
}

__declspec(dllexport) VKAPI_ATTR VkResult VKAPI_CALL
vkCreateDevice(VkPhysicalDevice physicalDevice, const VkDeviceCreateInfo *pCreateInfo, const VkAllocationCallbacks *pAllocator, VkDevice *pDevice)
{
    PFN_vkCreateDevice fn = (PFN_vkCreateDevice)vkGetInstanceProcAddr(NULL, "vkCreateDevice");
    return fn ? fn(physicalDevice, pCreateInfo, pAllocator, pDevice) : VK_ERROR_INITIALIZATION_FAILED;
}

__declspec(dllexport) VKAPI_ATTR void VKAPI_CALL
vkDestroyDevice(VkDevice device, const VkAllocationCallbacks *pAllocator)
{
    PFN_vkDestroyDevice fn = (PFN_vkDestroyDevice)vkGetDeviceProcAddr(device, "vkDestroyDevice");
    if (fn) fn(device, pAllocator);
}

__declspec(dllexport) VKAPI_ATTR void VKAPI_CALL
vkGetDeviceQueue(VkDevice device, uint32_t queueFamilyIndex, uint32_t queueIndex, VkQueue *pQueue)
{
    PFN_vkGetDeviceQueue fn = (PFN_vkGetDeviceQueue)vkGetDeviceProcAddr(device, "vkGetDeviceQueue");
    if (fn) fn(device, queueFamilyIndex, queueIndex, pQueue);
}
