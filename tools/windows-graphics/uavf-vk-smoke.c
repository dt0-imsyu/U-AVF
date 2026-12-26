/* SPDX-License-Identifier: LicenseRef-UAVF-1.0
 * Targeted Windows ARM64 Vulkan + HOST_COHERENT + KMT sharing smoke test over MaliBridge.
 */
#define WIN32_LEAN_AND_MEAN
#define VK_USE_PLATFORM_WIN32_KHR 1
#include <windows.h>
#include <vulkan/vulkan.h>
#include <stdio.h>
#include <stdint.h>
#include <string.h>

#define CHECK(cond, msg) do { if (!(cond)) { printf("FAIL: %s\n", msg); return 1; } } while (0)

static int check_kmt_lifetime(VkDevice first, VkDevice second, PFN_vkGetDeviceProcAddr gdpa)
{
    PFN_vkAllocateMemory allocate_first = (PFN_vkAllocateMemory)gdpa(first, "vkAllocateMemory");
    PFN_vkAllocateMemory allocate_second = (PFN_vkAllocateMemory)gdpa(second, "vkAllocateMemory");
    PFN_vkFreeMemory free_first = (PFN_vkFreeMemory)gdpa(first, "vkFreeMemory");
    PFN_vkFreeMemory free_second = (PFN_vkFreeMemory)gdpa(second, "vkFreeMemory");
    PFN_vkDeviceWaitIdle idle_first = (PFN_vkDeviceWaitIdle)gdpa(first, "vkDeviceWaitIdle");
    PFN_vkDeviceWaitIdle idle_second = (PFN_vkDeviceWaitIdle)gdpa(second, "vkDeviceWaitIdle");
    PFN_vkGetMemoryWin32HandleKHR export_handle =
        (PFN_vkGetMemoryWin32HandleKHR)gdpa(first, "vkGetMemoryWin32HandleKHR");
    CHECK(allocate_first && allocate_second && free_first && free_second && idle_first && idle_second &&
          export_handle, "KMT lifetime procedures");

    const VkExternalMemoryHandleTypeFlagBits kmt = VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_KMT_BIT;
    VkExportMemoryAllocateInfo external = {
        .sType = VK_STRUCTURE_TYPE_EXPORT_MEMORY_ALLOCATE_INFO, .handleTypes = kmt,
    };
    VkMemoryAllocateInfo allocation = {
        .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .pNext = &external,
        .allocationSize = 65536, .memoryTypeIndex = 0,
    };
    VkMemoryGetWin32HandleInfoKHR get = {
        .sType = VK_STRUCTURE_TYPE_MEMORY_GET_WIN32_HANDLE_INFO_KHR, .handleType = kmt,
    };
    VkImportMemoryWin32HandleInfoKHR incoming = {
        .sType = VK_STRUCTURE_TYPE_IMPORT_MEMORY_WIN32_HANDLE_INFO_KHR, .handleType = kmt,
    };
    VkMemoryAllocateInfo import = allocation;
    import.pNext = &incoming;
    VkDeviceMemory exported = VK_NULL_HANDLE, imported = VK_NULL_HANDLE, reopened = VK_NULL_HANDLE;
    HANDLE original = NULL, repeated = NULL;
    const char *failure = "allocate exporter";
    if (allocate_first(first, &allocation, NULL, &exported) != VK_SUCCESS) goto cleanup;
    get.memory = exported;
    failure = "repeated export did not reuse its KMT handle";
    if (export_handle(first, &get, &original) != VK_SUCCESS || !original ||
            export_handle(first, &get, &repeated) != VK_SUCCESS || repeated != original) goto cleanup;
    incoming.handle = original;
    failure = "import from a distinct Vulkan instance";
    if (allocate_second(second, &import, NULL, &imported) != VK_SUCCESS) goto cleanup;
    free_first(first, exported, NULL);
    exported = VK_NULL_HANDLE;
    failure = "synchronize exporter teardown";
    if (idle_first(first) != VK_SUCCESS) goto cleanup;
    failure = "live importing allocation did not retain the KMT handle";
    if (allocate_second(second, &import, NULL, &reopened) != VK_SUCCESS) goto cleanup;
    free_second(second, reopened, NULL);
    reopened = VK_NULL_HANDLE;
    free_second(second, imported, NULL);
    imported = VK_NULL_HANDLE;
    failure = "synchronize importer teardown";
    if (idle_second(second) != VK_SUCCESS) goto cleanup;
    failure = "retired KMT handle remained valid";
    if (allocate_second(second, &import, NULL, &reopened) != VK_ERROR_INVALID_EXTERNAL_HANDLE) goto cleanup;
    failure = NULL;

cleanup:
    if (reopened) free_second(second, reopened, NULL);
    if (imported) free_second(second, imported, NULL);
    if (exported) free_first(first, exported, NULL);
    if (failure) {
        printf("UAVF_KMT_LIFETIME=FAIL %s\n", failure);
        return 1;
    }
    return 0;
}

int main(int argc, char **argv)
{
    int lifetime_only = 0;
    const char *candidate = NULL;
    for (int i = 1; i < argc; i++) {
        if (!strcmp(argv[i], "--icd") && !candidate && i + 1 < argc && argv[i + 1][0] != '-') {
            candidate = argv[++i];
        } else if (!strcmp(argv[i], "--check-kmt-lifetime") && !lifetime_only) {
            lifetime_only = 1;
        } else {
            fprintf(stderr, "Usage: uavf-vk-smoke.exe [--icd <dll-path>] [--check-kmt-lifetime]\n");
            return 2;
        }
    }

    HMODULE mod;
    if (candidate) {
        char path[32768];
        DWORD length = GetFullPathNameA(candidate, ARRAYSIZE(path), path, NULL);
        CHECK(length && length < ARRAYSIZE(path), "resolve candidate ICD path");
        printf("ICD=%s\n", path);
        mod = LoadLibraryExA(path, NULL, LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR | LOAD_LIBRARY_SEARCH_SYSTEM32);
    } else {
        mod = LoadLibraryA("vulkan_malibridge.dll");
        if (!mod) mod = LoadLibraryA("C:\\Program Files\\U-AVF\\Graphics\\vulkan_malibridge.dll");
    }
    CHECK(mod != NULL, "LoadLibrary(vulkan_malibridge.dll)");

    PFN_vkGetInstanceProcAddr gipa = (PFN_vkGetInstanceProcAddr)(void *)GetProcAddress(mod, "vk_icdGetInstanceProcAddr");
    CHECK(gipa != NULL, "vk_icdGetInstanceProcAddr");

    PFN_vkCreateInstance pCreateInstance = (PFN_vkCreateInstance)gipa(NULL, "vkCreateInstance");
    CHECK(pCreateInstance != NULL, "vkCreateInstance");

    VkApplicationInfo app = {
        .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO,
        .pApplicationName = "uavf-vk-smoke",
        .apiVersion = VK_API_VERSION_1_3,
    };
    VkInstanceCreateInfo ici = {
        .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO,
        .pApplicationInfo = &app,
    };
    VkInstance inst = VK_NULL_HANDLE;
    VkResult r = pCreateInstance(&ici, NULL, &inst);
    CHECK(r == VK_SUCCESS && inst, "vkCreateInstance");

    PFN_vkEnumeratePhysicalDevices pEnumPD = (PFN_vkEnumeratePhysicalDevices)gipa(inst, "vkEnumeratePhysicalDevices");
    PFN_vkGetPhysicalDeviceProperties pGetPDProps = (PFN_vkGetPhysicalDeviceProperties)gipa(inst, "vkGetPhysicalDeviceProperties");
    PFN_vkGetPhysicalDeviceMemoryProperties pGetMemProps = (PFN_vkGetPhysicalDeviceMemoryProperties)gipa(inst, "vkGetPhysicalDeviceMemoryProperties");
    PFN_vkCreateDevice pCreateDevice = (PFN_vkCreateDevice)gipa(inst, "vkCreateDevice");
    PFN_vkGetDeviceProcAddr gdpa = (PFN_vkGetDeviceProcAddr)gipa(inst, "vkGetDeviceProcAddr");
    PFN_vkDestroyInstance pDestroyInstance = (PFN_vkDestroyInstance)gipa(inst, "vkDestroyInstance");

    uint32_t pdCount = 4;
    VkPhysicalDevice pds[4];
    r = pEnumPD(inst, &pdCount, pds);
    CHECK(r == VK_SUCCESS && pdCount >= 1, "vkEnumeratePhysicalDevices");

    VkPhysicalDeviceProperties props = {0};
    pGetPDProps(pds[0], &props);
    printf("GPU=%s api=%u.%u.%u vendor=0x%04x device=0x%04x\n",
           props.deviceName,
           VK_VERSION_MAJOR(props.apiVersion), VK_VERSION_MINOR(props.apiVersion), VK_VERSION_PATCH(props.apiVersion),
           props.vendorID, props.deviceID);

    PFN_vkGetPhysicalDeviceImageFormatProperties2 image_caps =
        (PFN_vkGetPhysicalDeviceImageFormatProperties2)gipa(inst, "vkGetPhysicalDeviceImageFormatProperties2");
    CHECK(image_caps, "external image format query procedure");
    VkPhysicalDeviceExternalImageFormatInfo external = {
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_IMAGE_FORMAT_INFO,
        .handleType = VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_KMT_BIT,
    };
    VkPhysicalDeviceImageFormatInfo2 image_info = {
        .sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_IMAGE_FORMAT_INFO_2,
        .pNext = &external,
        .format = VK_FORMAT_B8G8R8A8_UNORM,
        .type = VK_IMAGE_TYPE_2D,
        .tiling = VK_IMAGE_TILING_OPTIMAL,
        .usage = VK_IMAGE_USAGE_SAMPLED_BIT,
    };
    VkExternalImageFormatProperties external_caps = {
        .sType = VK_STRUCTURE_TYPE_EXTERNAL_IMAGE_FORMAT_PROPERTIES,
    };
    VkImageFormatProperties2 image_properties = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_FORMAT_PROPERTIES_2, .pNext = &external_caps,
    };
    CHECK(image_caps(pds[0], &image_info, &image_properties) == VK_SUCCESS, "KMT BGRA8 query");
    const VkExternalMemoryFeatureFlags share_features =
        VK_EXTERNAL_MEMORY_FEATURE_IMPORTABLE_BIT | VK_EXTERNAL_MEMORY_FEATURE_EXPORTABLE_BIT;
    CHECK((external_caps.externalMemoryProperties.externalMemoryFeatures & share_features) == share_features &&
          external_caps.externalMemoryProperties.compatibleHandleTypes == external.handleType,
          "KMT BGRA8 import/export does not advertise NT handles");
    external.handleType = VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT;
    CHECK(image_caps(pds[0], &image_info, &image_properties) == VK_ERROR_FORMAT_NOT_SUPPORTED,
          "unsupported NT image sharing");
    puts("WIN32_SHARED_IMAGE_CAPABILITIES=PASS");

    VkPhysicalDeviceMemoryProperties mp = {0};
    pGetMemProps(pds[0], &mp);
    uint32_t cohType = UINT32_MAX;
    for (uint32_t i = 0; i < mp.memoryTypeCount; i++) {
        VkMemoryPropertyFlags f = mp.memoryTypes[i].propertyFlags;
        if ((f & (VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)) ==
            (VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)) {
            cohType = i;
            break;
        }
    }
    CHECK(cohType != UINT32_MAX, "HOST_COHERENT memory type available");
    printf("COHERENT_MEM_TYPE=%u\n", cohType);

    float prio = 1.0f;
    VkDeviceQueueCreateInfo qci = {
        .sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO,
        .queueFamilyIndex = 0,
        .queueCount = 1,
        .pQueuePriorities = &prio,
    };
    const char *exts[] = { VK_KHR_EXTERNAL_MEMORY_WIN32_EXTENSION_NAME };
    VkDeviceCreateInfo dci = {
        .sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO,
        .queueCreateInfoCount = 1,
        .pQueueCreateInfos = &qci,
        .enabledExtensionCount = 1,
        .ppEnabledExtensionNames = exts,
    };
    VkDevice dev = VK_NULL_HANDLE;
    r = pCreateDevice(pds[0], &dci, NULL, &dev);
    CHECK(r == VK_SUCCESS && dev, "vkCreateDevice(VK_KHR_external_memory_win32)");

    PFN_vkGetDeviceQueue pGetQ = (PFN_vkGetDeviceQueue)gdpa(dev, "vkGetDeviceQueue");
    PFN_vkCreateBuffer pCreateBuf = (PFN_vkCreateBuffer)gdpa(dev, "vkCreateBuffer");
    PFN_vkGetBufferMemoryRequirements pGetBufReq = (PFN_vkGetBufferMemoryRequirements)gdpa(dev, "vkGetBufferMemoryRequirements");
    PFN_vkAllocateMemory pAlloc = (PFN_vkAllocateMemory)gdpa(dev, "vkAllocateMemory");
    PFN_vkBindBufferMemory pBindBuf = (PFN_vkBindBufferMemory)gdpa(dev, "vkBindBufferMemory");
    PFN_vkMapMemory pMap = (PFN_vkMapMemory)gdpa(dev, "vkMapMemory");
    PFN_vkUnmapMemory pUnmap = (PFN_vkUnmapMemory)gdpa(dev, "vkUnmapMemory");
    PFN_vkCreateCommandPool pCreatePool = (PFN_vkCreateCommandPool)gdpa(dev, "vkCreateCommandPool");
    PFN_vkAllocateCommandBuffers pAllocCmd = (PFN_vkAllocateCommandBuffers)gdpa(dev, "vkAllocateCommandBuffers");
    PFN_vkBeginCommandBuffer pBegin = (PFN_vkBeginCommandBuffer)gdpa(dev, "vkBeginCommandBuffer");
    PFN_vkCmdCopyBuffer pCopyBuf = (PFN_vkCmdCopyBuffer)gdpa(dev, "vkCmdCopyBuffer");
    PFN_vkEndCommandBuffer pEnd = (PFN_vkEndCommandBuffer)gdpa(dev, "vkEndCommandBuffer");
    PFN_vkCreateFence pCreateFence = (PFN_vkCreateFence)gdpa(dev, "vkCreateFence");
    PFN_vkQueueSubmit pSubmit = (PFN_vkQueueSubmit)gdpa(dev, "vkQueueSubmit");
    PFN_vkWaitForFences pWait = (PFN_vkWaitForFences)gdpa(dev, "vkWaitForFences");
    PFN_vkGetMemoryWin32HandleKHR pGetWin32H = (PFN_vkGetMemoryWin32HandleKHR)gdpa(dev, "vkGetMemoryWin32HandleKHR");
    PFN_vkDestroyDevice pDestroyDev = (PFN_vkDestroyDevice)gdpa(dev, "vkDestroyDevice");

    if (lifetime_only) {
        CHECK(pDestroyDev && pDestroyInstance, "KMT lifetime teardown procedures");
        VkInstance other_instance = VK_NULL_HANDLE;
        CHECK(pCreateInstance(&ici, NULL, &other_instance) == VK_SUCCESS && other_instance, "create importing VkInstance");
        PFN_vkEnumeratePhysicalDevices list_other = (PFN_vkEnumeratePhysicalDevices)gipa(other_instance, "vkEnumeratePhysicalDevices");
        PFN_vkCreateDevice create_other = (PFN_vkCreateDevice)gipa(other_instance, "vkCreateDevice");
        CHECK(list_other && create_other, "importing instance procedures");
        VkPhysicalDevice other_physical = VK_NULL_HANDLE;
        uint32_t count = 1;
        r = list_other(other_instance, &count, &other_physical);
        CHECK((r == VK_SUCCESS || r == VK_INCOMPLETE) && count && other_physical, "enumerate importing VkPhysicalDevice");
        VkDevice other = VK_NULL_HANDLE;
        CHECK(create_other(other_physical, &dci, NULL, &other) == VK_SUCCESS && other, "create importing VkDevice");
        const unsigned cycles = 64;
        unsigned finished = 0;
        while (finished < cycles && !check_kmt_lifetime(dev, other, gdpa)) {
            ++finished;
        }
        int result = finished == cycles ? 0 : 1;
        if (result == 0)
            printf("UAVF_KMT_LIFETIME=PASS cycles=%u\n", finished);
        else
            printf("UAVF_KMT_COMPLETED_CYCLES=%u\n", finished);
        PFN_vkDestroyDevice destroy_other = (PFN_vkDestroyDevice)gdpa(other, "vkDestroyDevice");
        CHECK(destroy_other, "importing device teardown procedure");
        destroy_other(other, NULL);
        pDestroyInstance(other_instance, NULL);
        pDestroyDev(dev, NULL);
        pDestroyInstance(inst, NULL);
        return result;
    }

    /* 1. Test honest HOST_COHERENT: write src WITHOUT vkFlushMappedMemoryRanges, GPU copy src->dst,
     * wait fence, read dst WITHOUT vkInvalidateMappedMemoryRanges! */
    VkBufferCreateInfo bci = {
        .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO,
        .size = 4096,
        .usage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT,
        .sharingMode = VK_SHARING_MODE_EXCLUSIVE,
    };
    VkBuffer srcBuf = VK_NULL_HANDLE, dstBuf = VK_NULL_HANDLE;
    CHECK(pCreateBuf(dev, &bci, NULL, &srcBuf) == VK_SUCCESS, "create srcBuf");
    CHECK(pCreateBuf(dev, &bci, NULL, &dstBuf) == VK_SUCCESS, "create dstBuf");

    VkMemoryRequirements req = {0};
    pGetBufReq(dev, srcBuf, &req);
    VkMemoryAllocateInfo mai = {
        .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
        .allocationSize = req.size < 4096 ? 4096 : req.size,
        .memoryTypeIndex = cohType,
    };
    VkDeviceMemory srcMem = VK_NULL_HANDLE, dstMem = VK_NULL_HANDLE;
    CHECK(pAlloc(dev, &mai, NULL, &srcMem) == VK_SUCCESS, "alloc srcMem");
    CHECK(pAlloc(dev, &mai, NULL, &dstMem) == VK_SUCCESS, "alloc dstMem");
    CHECK(pBindBuf(dev, srcBuf, srcMem, 0) == VK_SUCCESS, "bind srcBuf");
    CHECK(pBindBuf(dev, dstBuf, dstMem, 0) == VK_SUCCESS, "bind dstBuf");

    uint32_t *srcPtr = NULL, *dstPtr = NULL;
    CHECK(pMap(dev, srcMem, 0, VK_WHOLE_SIZE, 0, (void **)&srcPtr) == VK_SUCCESS, "map srcMem");
    CHECK(pMap(dev, dstMem, 0, VK_WHOLE_SIZE, 0, (void **)&dstPtr) == VK_SUCCESS, "map dstMem");
    for (uint32_t i = 0; i < 64; i++) {
        srcPtr[i] = 0xCAFE0000u | i;
        dstPtr[i] = 0;
    }

    VkQueue q = VK_NULL_HANDLE;
    pGetQ(dev, 0, 0, &q);
    VkCommandPool pool = VK_NULL_HANDLE;
    VkCommandPoolCreateInfo pci = { .sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO, .queueFamilyIndex = 0 };
    CHECK(pCreatePool(dev, &pci, NULL, &pool) == VK_SUCCESS, "createPool");
    VkCommandBuffer cmd = VK_NULL_HANDLE;
    VkCommandBufferAllocateInfo cai = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,
        .commandPool = pool, .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY, .commandBufferCount = 1,
    };
    CHECK(pAllocCmd(dev, &cai, &cmd) == VK_SUCCESS, "allocCmd");
    VkCommandBufferBeginInfo bi = { .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO };
    CHECK(pBegin(cmd, &bi) == VK_SUCCESS, "beginCmd");
    VkBufferCopy region = { 0, 0, 256 };
    pCopyBuf(cmd, srcBuf, dstBuf, 1, &region);
    CHECK(pEnd(cmd) == VK_SUCCESS, "endCmd");

    VkFence fence = VK_NULL_HANDLE;
    VkFenceCreateInfo fci = { .sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO };
    CHECK(pCreateFence(dev, &fci, NULL, &fence) == VK_SUCCESS, "createFence");
    VkSubmitInfo si = { .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .commandBufferCount = 1, .pCommandBuffers = &cmd };
    CHECK(pSubmit(q, 1, &si, fence) == VK_SUCCESS, "vkQueueSubmit");
    CHECK(pWait(dev, 1, &fence, VK_TRUE, 5000000000ULL) == VK_SUCCESS, "vkWaitForFences");

    uint32_t matched = 0;
    for (uint32_t i = 0; i < 64; i++) {
        if (dstPtr[i] == (0xCAFE0000u | i)) matched++;
    }
    printf("COHERENT_COPY=%u/64\n", matched);
    CHECK(matched == 64, "HOST_COHERENT GPU copy mismatch");
    pUnmap(dev, srcMem);
    pUnmap(dev, dstMem);

    /* 2. Test KMT Export & Import */
    CHECK(pGetWin32H != NULL, "vkGetMemoryWin32HandleKHR proc");
    VkExportMemoryAllocateInfo emai = {
        .sType = VK_STRUCTURE_TYPE_EXPORT_MEMORY_ALLOCATE_INFO,
        .handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_KMT_BIT,
    };
    VkMemoryAllocateInfo emi = {
        .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
        .pNext = &emai,
        .allocationSize = 65536,
        .memoryTypeIndex = 0,
    };
    VkDeviceMemory expMem = VK_NULL_HANDLE;
    r = pAlloc(dev, &emi, NULL, &expMem);
    if (r == VK_SUCCESS && expMem) {
        HANDLE kmt = NULL;
        VkMemoryGetWin32HandleInfoKHR ghi = {
            .sType = VK_STRUCTURE_TYPE_MEMORY_GET_WIN32_HANDLE_INFO_KHR,
            .memory = expMem,
            .handleType = VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_KMT_BIT,
        };
        r = pGetWin32H(dev, &ghi, &kmt);
        printf("KMT_EXPORT=res:%d handle:0x%p\n", (int)r, kmt);
        if (r == VK_SUCCESS && kmt) {
            VkImportMemoryWin32HandleInfoKHR imi = {
                .sType = VK_STRUCTURE_TYPE_IMPORT_MEMORY_WIN32_HANDLE_INFO_KHR,
                .handleType = VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_KMT_BIT,
                .handle = kmt,
            };
            VkMemoryAllocateInfo imai = {
                .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
                .pNext = &imi,
                .allocationSize = 65536,
                .memoryTypeIndex = 0,
            };
            VkDeviceMemory impMem = VK_NULL_HANDLE;
            r = pAlloc(dev, &imai, NULL, &impMem);
            printf("KMT_IMPORT=res:%d mem:0x%llx\n", (int)r, (unsigned long long)impMem);
            CHECK(r == VK_SUCCESS && impMem, "KMT import failed");
        }
    } else {
        printf("KMT_EXPORT_ALLOC_RES=%d\n", (int)r);
    }

    pDestroyDev(dev, NULL);
    pDestroyInstance(inst, NULL);
    printf("UAVF_VK_SMOKE=PASS\n");
    return 0;
}
