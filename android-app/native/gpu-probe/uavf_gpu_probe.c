// SPDX-License-Identifier: LicenseRef-UAVF-1.0
// Honest 4-stage Android Vulkan + AHardwareBuffer GPU acceleration probe.
// Works across ARM Mali/Immortalis, Qualcomm Adreno, ImgTec PowerVR, Samsung Xclipse, and others.

#define VK_USE_PLATFORM_ANDROID_KHR 1

#include <android/hardware_buffer.h>
#include <android/log.h>
#include <ctype.h>
#include <dlfcn.h>
#include <jni.h>
#include <poll.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <vulkan/vulkan.h>

#define LOG_TAG "UAVF-GpuProbe"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

static int contains_icase(const char* haystack, const char* needle) {
    if (!haystack || !needle || !*needle) return 0;
    size_t nlen = strlen(needle);
    for (const char* p = haystack; *p; p++) {
        size_t i = 0;
        while (i < nlen && p[i] && tolower((unsigned char)p[i]) == tolower((unsigned char)needle[i])) {
            i++;
        }
        if (i == nlen) return 1;
    }
    return 0;
}

static const char* classify_vendor(uint32_t vendor_id, const char* device_name) {
    if (vendor_id == 0x13B5 || contains_icase(device_name, "mali") || contains_icase(device_name, "immortalis")) {
        return "mali";
    }
    if (vendor_id == 0x5143 || contains_icase(device_name, "adreno")) {
        return "adreno";
    }
    if (vendor_id == 0x1010 || contains_icase(device_name, "powervr")) {
        return "powervr";
    }
    if (vendor_id == 0x144D || vendor_id == 0x1002 || contains_icase(device_name, "xclipse") || contains_icase(device_name, "radeon")) {
        return "xclipse";
    }
    return "other";
}

static void sanitize_field(const char* src, char* dst, size_t cap) {
    if (!dst || cap == 0) return;
    if (!src) {
        dst[0] = '\0';
        return;
    }
    size_t j = 0;
    for (size_t i = 0; src[i] && j + 1 < cap; i++) {
        char c = src[i];
        if (c == '|' || c == '\n' || c == '\r' || c == '=') c = ' ';
        dst[j++] = c;
    }
    dst[j] = '\0';
}

static int has_extension(const VkExtensionProperties* exts, uint32_t count, const char* name) {
    for (uint32_t i = 0; i < count; i++) {
        if (strcmp(exts[i].extensionName, name) == 0) return 1;
    }
    return 0;
}

static void append_csv(char* buf, size_t cap, const char* item) {
    size_t len = strlen(buf);
    if (len > 0 && len + 1 < cap) {
        buf[len++] = ',';
        buf[len] = '\0';
    }
    snprintf(buf + len, cap - len, "%s", item);
}

JNIEXPORT jstring JNICALL
Java_com_example_winavf_GpuAccelerationProbe_nativeRunProbe(JNIEnv* env, jclass clazz) {
    (void)clazz;
    char out[2048];
    char gpu_name[128] = "unknown";
    char vendor[24] = "unknown";
    char api_str[32] = "0.0.0";
    char drv_str[48] = "0x0";
    char missing_core[256] = "";
    char missing_opt[128] = "";
    char s3_detail[160] = "not_run";
    const char* s1 = "FAIL";
    const char* s2 = "NOT_TESTED";
    const char* s3 = "NOT_TESTED";
    const char* verdict = "unsupported";
    const char* fail_stage = "stage1_gpu";
    uint32_t vendor_id = 0;
    int has_swapchain = 0;

    void* vk_lib = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!vk_lib) {
        snprintf(out, sizeof(out),
                 "verdict=unsupported|fail_stage=stage1_gpu|s1=FAIL|s2=NOT_TESTED|s3=NOT_TESTED|"
                 "vendor=unknown|vendor_id=0x0|gpu=unknown|vk=0.0.0|driver=0x0|detail=libvulkan_unavailable");
        return (*env)->NewStringUTF(env, out);
    }

    PFN_vkGetInstanceProcAddr get_inst_proc =
            (PFN_vkGetInstanceProcAddr)dlsym(vk_lib, "vkGetInstanceProcAddr");
    PFN_vkCreateInstance create_instance =
            get_inst_proc ? (PFN_vkCreateInstance)get_inst_proc(VK_NULL_HANDLE, "vkCreateInstance") : NULL;
    PFN_vkEnumerateInstanceVersion enum_inst_ver =
            get_inst_proc ? (PFN_vkEnumerateInstanceVersion)get_inst_proc(VK_NULL_HANDLE, "vkEnumerateInstanceVersion") : NULL;

    if (!get_inst_proc || !create_instance) {
        dlclose(vk_lib);
        snprintf(out, sizeof(out),
                 "verdict=unsupported|fail_stage=stage1_gpu|s1=FAIL|s2=NOT_TESTED|s3=NOT_TESTED|"
                 "vendor=unknown|vendor_id=0x0|gpu=unknown|vk=0.0.0|driver=0x0|detail=vkGetInstanceProcAddr_missing");
        return (*env)->NewStringUTF(env, out);
    }

    uint32_t loader_ver = VK_API_VERSION_1_0;
    if (enum_inst_ver) {
        enum_inst_ver(&loader_ver);
    }
    uint32_t req_api = (loader_ver >= VK_API_VERSION_1_3) ? VK_API_VERSION_1_3
                      : (loader_ver >= VK_API_VERSION_1_1) ? VK_API_VERSION_1_1
                      : VK_API_VERSION_1_0;

    VkApplicationInfo app_info = {0};
    app_info.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    app_info.pApplicationName = "OpenAVF-GpuProbe";
    app_info.applicationVersion = VK_MAKE_VERSION(1, 3, 0);
    app_info.apiVersion = req_api;

    VkInstanceCreateInfo inst_ci = {0};
    inst_ci.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    inst_ci.pApplicationInfo = &app_info;

    VkInstance instance = VK_NULL_HANDLE;
    VkResult res = create_instance(&inst_ci, NULL, &instance);
    if (res != VK_SUCCESS || instance == VK_NULL_HANDLE) {
        dlclose(vk_lib);
        snprintf(out, sizeof(out),
                 "verdict=unsupported|fail_stage=stage1_gpu|s1=FAIL|s2=NOT_TESTED|s3=NOT_TESTED|"
                 "vendor=unknown|vendor_id=0x0|gpu=unknown|vk=0.0.0|driver=0x0|detail=vkCreateInstance_err_%d",
                 (int)res);
        return (*env)->NewStringUTF(env, out);
    }

    PFN_vkDestroyInstance destroy_instance = (PFN_vkDestroyInstance)get_inst_proc(instance, "vkDestroyInstance");
    PFN_vkEnumeratePhysicalDevices enum_phys = (PFN_vkEnumeratePhysicalDevices)get_inst_proc(instance, "vkEnumeratePhysicalDevices");
    PFN_vkGetPhysicalDeviceProperties get_props = (PFN_vkGetPhysicalDeviceProperties)get_inst_proc(instance, "vkGetPhysicalDeviceProperties");
    PFN_vkEnumerateDeviceExtensionProperties enum_dev_ext = (PFN_vkEnumerateDeviceExtensionProperties)get_inst_proc(instance, "vkEnumerateDeviceExtensionProperties");
    PFN_vkGetPhysicalDeviceQueueFamilyProperties get_qprops = (PFN_vkGetPhysicalDeviceQueueFamilyProperties)get_inst_proc(instance, "vkGetPhysicalDeviceQueueFamilyProperties");
    PFN_vkGetPhysicalDeviceMemoryProperties get_mem_props = (PFN_vkGetPhysicalDeviceMemoryProperties)get_inst_proc(instance, "vkGetPhysicalDeviceMemoryProperties");
    PFN_vkGetPhysicalDeviceExternalSemaphoreProperties get_ext_sem_props =
            (PFN_vkGetPhysicalDeviceExternalSemaphoreProperties)get_inst_proc(instance, "vkGetPhysicalDeviceExternalSemaphoreProperties");
    PFN_vkCreateDevice create_device = (PFN_vkCreateDevice)get_inst_proc(instance, "vkCreateDevice");
    PFN_vkGetDeviceProcAddr get_dev_proc = (PFN_vkGetDeviceProcAddr)get_inst_proc(instance, "vkGetDeviceProcAddr");

    uint32_t dev_count = 0;
    if (!enum_phys || !get_props || enum_phys(instance, &dev_count, NULL) != VK_SUCCESS || dev_count == 0) {
        if (destroy_instance) destroy_instance(instance, NULL);
        dlclose(vk_lib);
        snprintf(out, sizeof(out),
                 "verdict=unsupported|fail_stage=stage1_gpu|s1=FAIL|s2=NOT_TESTED|s3=NOT_TESTED|"
                 "vendor=unknown|vendor_id=0x0|gpu=unknown|vk=0.0.0|driver=0x0|detail=no_vulkan_gpu");
        return (*env)->NewStringUTF(env, out);
    }

    VkPhysicalDevice* phys_list = (VkPhysicalDevice*)calloc(dev_count, sizeof(VkPhysicalDevice));
    if (!phys_list || enum_phys(instance, &dev_count, phys_list) != VK_SUCCESS) {
        free(phys_list);
        if (destroy_instance) destroy_instance(instance, NULL);
        dlclose(vk_lib);
        snprintf(out, sizeof(out),
                 "verdict=unsupported|fail_stage=stage1_gpu|s1=FAIL|s2=NOT_TESTED|s3=NOT_TESTED|"
                 "vendor=unknown|vendor_id=0x0|gpu=unknown|vk=0.0.0|driver=0x0|detail=enum_devices_failed");
        return (*env)->NewStringUTF(env, out);
    }

    VkPhysicalDevice phys = phys_list[0];
    VkPhysicalDeviceProperties props;
    get_props(phys, &props);
    for (uint32_t i = 0; i < dev_count; i++) {
        VkPhysicalDeviceProperties cand;
        get_props(phys_list[i], &cand);
        if (cand.deviceType == VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU ||
            cand.deviceType == VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU) {
            phys = phys_list[i];
            props = cand;
            break;
        }
    }
    free(phys_list);

    vendor_id = props.vendorID;
    sanitize_field(props.deviceName, gpu_name, sizeof(gpu_name));
    snprintf(vendor, sizeof(vendor), "%s", classify_vendor(vendor_id, gpu_name));
    snprintf(api_str, sizeof(api_str), "%u.%u.%u",
             VK_VERSION_MAJOR(props.apiVersion),
             VK_VERSION_MINOR(props.apiVersion),
             VK_VERSION_PATCH(props.apiVersion));
    snprintf(drv_str, sizeof(drv_str), "0x%x", props.driverVersion);

    if (props.apiVersion < VK_API_VERSION_1_1) {
        s1 = "FAIL";
        fail_stage = "stage1_gpu";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "vulkan_below_1_1");
        goto finish;
    }
    s1 = "PASS";

    // ---------------- Stage 2: Vulkan Bridge Contract ----------------
    uint32_t ext_count = 0;
    VkExtensionProperties* exts = NULL;
    if (!enum_dev_ext || enum_dev_ext(phys, NULL, &ext_count, NULL) != VK_SUCCESS || ext_count == 0) {
        s2 = "FAIL";
        fail_stage = "stage2_vulkan_contract";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "enum_extensions_failed");
        goto finish;
    }
    exts = (VkExtensionProperties*)calloc(ext_count, sizeof(VkExtensionProperties));
    if (!exts || enum_dev_ext(phys, NULL, &ext_count, exts) != VK_SUCCESS) {
        free(exts);
        s2 = "FAIL";
        fail_stage = "stage2_vulkan_contract";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "read_extensions_failed");
        goto finish;
    }

    int has_ahb = has_extension(exts, ext_count, VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME);
    int has_sem_fd = has_extension(exts, ext_count, VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME);
    int has_foreign = has_extension(exts, ext_count, VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME);
    int has_timeline = (props.apiVersion >= VK_API_VERSION_1_2) || has_extension(exts, ext_count, VK_KHR_TIMELINE_SEMAPHORE_EXTENSION_NAME);
    int has_dyn_render = (props.apiVersion >= VK_API_VERSION_1_3) || has_extension(exts, ext_count, VK_KHR_DYNAMIC_RENDERING_EXTENSION_NAME);
    has_swapchain = has_extension(exts, ext_count, VK_KHR_SWAPCHAIN_EXTENSION_NAME);

    int has_sync_fd = 0;
    if (has_sem_fd && get_ext_sem_props) {
        VkPhysicalDeviceExternalSemaphoreInfo sem_info = {0};
        sem_info.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_SEMAPHORE_INFO;
        sem_info.handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT;
        VkExternalSemaphoreProperties sem_props = {0};
        sem_props.sType = VK_STRUCTURE_TYPE_EXTERNAL_SEMAPHORE_PROPERTIES;
        get_ext_sem_props(phys, &sem_info, &sem_props);
        has_sync_fd = (sem_props.externalSemaphoreFeatures & VK_EXTERNAL_SEMAPHORE_FEATURE_EXPORTABLE_BIT) != 0;
    }

    if (!has_ahb) append_csv(missing_core, sizeof(missing_core), "ahb_ext");
    if (!has_sem_fd) append_csv(missing_core, sizeof(missing_core), "ext_sem_fd");
    if (!has_sync_fd) append_csv(missing_core, sizeof(missing_core), "sync_fd_export");
    if (!has_foreign) append_csv(missing_core, sizeof(missing_core), "queue_family_foreign");
    if (!has_timeline) append_csv(missing_opt, sizeof(missing_opt), "timeline_semaphore");
    if (!has_dyn_render) append_csv(missing_opt, sizeof(missing_opt), "dynamic_rendering");

    if (missing_core[0] != '\0') {
        s2 = "FAIL";
        fail_stage = "stage2_vulkan_contract";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "missing=%s", missing_core);
        free(exts);
        goto finish;
    }
    s2 = (missing_opt[0] == '\0') ? "PASS" : "WARN";

    // ---------------- Stage 3: Real AHB + Vulkan Clear + sync_fd + Readback ----------------
    uint32_t q_count = 0;
    if (!get_qprops || !create_device || !get_dev_proc || !get_mem_props) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "device_procs_missing");
        free(exts);
        goto finish;
    }
    get_qprops(phys, &q_count, NULL);
    VkQueueFamilyProperties* qprops = q_count ? (VkQueueFamilyProperties*)calloc(q_count, sizeof(VkQueueFamilyProperties)) : NULL;
    uint32_t gfx_family = UINT32_MAX;
    if (qprops) {
        get_qprops(phys, &q_count, qprops);
        for (uint32_t i = 0; i < q_count; i++) {
            if ((qprops[i].queueFlags & VK_QUEUE_GRAPHICS_BIT) != 0) {
                gfx_family = i;
                break;
            }
        }
        free(qprops);
    }
    if (gfx_family == UINT32_MAX) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "no_graphics_queue");
        free(exts);
        goto finish;
    }

    const char* req_exts[8];
    uint32_t req_ext_count = 0;
    req_exts[req_ext_count++] = VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME;
    req_exts[req_ext_count++] = VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME;
    req_exts[req_ext_count++] = VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME;
    if (has_extension(exts, ext_count, VK_KHR_SAMPLER_YCBCR_CONVERSION_EXTENSION_NAME))
        req_exts[req_ext_count++] = VK_KHR_SAMPLER_YCBCR_CONVERSION_EXTENSION_NAME;
    if (has_extension(exts, ext_count, VK_KHR_EXTERNAL_MEMORY_EXTENSION_NAME))
        req_exts[req_ext_count++] = VK_KHR_EXTERNAL_MEMORY_EXTENSION_NAME;
    if (has_extension(exts, ext_count, VK_KHR_DEDICATED_ALLOCATION_EXTENSION_NAME))
        req_exts[req_ext_count++] = VK_KHR_DEDICATED_ALLOCATION_EXTENSION_NAME;
    if (has_extension(exts, ext_count, VK_KHR_GET_MEMORY_REQUIREMENTS_2_EXTENSION_NAME))
        req_exts[req_ext_count++] = VK_KHR_GET_MEMORY_REQUIREMENTS_2_EXTENSION_NAME;
    if (has_extension(exts, ext_count, VK_KHR_BIND_MEMORY_2_EXTENSION_NAME))
        req_exts[req_ext_count++] = VK_KHR_BIND_MEMORY_2_EXTENSION_NAME;
    free(exts);
    exts = NULL;

    float q_prio = 1.0f;
    VkDeviceQueueCreateInfo q_ci = {0};
    q_ci.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;
    q_ci.queueFamilyIndex = gfx_family;
    q_ci.queueCount = 1;
    q_ci.pQueuePriorities = &q_prio;

    VkDeviceCreateInfo dev_ci = {0};
    dev_ci.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;
    dev_ci.queueCreateInfoCount = 1;
    dev_ci.pQueueCreateInfos = &q_ci;
    dev_ci.enabledExtensionCount = req_ext_count;
    dev_ci.ppEnabledExtensionNames = req_exts;

    VkDevice device = VK_NULL_HANDLE;
    res = create_device(phys, &dev_ci, NULL, &device);
    if (res != VK_SUCCESS || device == VK_NULL_HANDLE) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "vkCreateDevice_err_%d", (int)res);
        goto finish;
    }

    PFN_vkDestroyDevice destroy_device = (PFN_vkDestroyDevice)get_dev_proc(device, "vkDestroyDevice");
    PFN_vkGetDeviceQueue get_queue = (PFN_vkGetDeviceQueue)get_dev_proc(device, "vkGetDeviceQueue");
    PFN_vkGetAndroidHardwareBufferPropertiesANDROID get_ahb_props =
            (PFN_vkGetAndroidHardwareBufferPropertiesANDROID)get_dev_proc(device, "vkGetAndroidHardwareBufferPropertiesANDROID");
    PFN_vkCreateImage create_image = (PFN_vkCreateImage)get_dev_proc(device, "vkCreateImage");
    PFN_vkDestroyImage destroy_image = (PFN_vkDestroyImage)get_dev_proc(device, "vkDestroyImage");
    PFN_vkAllocateMemory alloc_mem = (PFN_vkAllocateMemory)get_dev_proc(device, "vkAllocateMemory");
    PFN_vkFreeMemory free_mem = (PFN_vkFreeMemory)get_dev_proc(device, "vkFreeMemory");
    PFN_vkBindImageMemory bind_image_mem = (PFN_vkBindImageMemory)get_dev_proc(device, "vkBindImageMemory");
    PFN_vkCreateCommandPool create_cmd_pool = (PFN_vkCreateCommandPool)get_dev_proc(device, "vkCreateCommandPool");
    PFN_vkDestroyCommandPool destroy_cmd_pool = (PFN_vkDestroyCommandPool)get_dev_proc(device, "vkDestroyCommandPool");
    PFN_vkAllocateCommandBuffers alloc_cmd = (PFN_vkAllocateCommandBuffers)get_dev_proc(device, "vkAllocateCommandBuffers");
    PFN_vkBeginCommandBuffer begin_cmd = (PFN_vkBeginCommandBuffer)get_dev_proc(device, "vkBeginCommandBuffer");
    PFN_vkEndCommandBuffer end_cmd = (PFN_vkEndCommandBuffer)get_dev_proc(device, "vkEndCommandBuffer");
    PFN_vkCmdPipelineBarrier cmd_barrier = (PFN_vkCmdPipelineBarrier)get_dev_proc(device, "vkCmdPipelineBarrier");
    PFN_vkCmdClearColorImage cmd_clear = (PFN_vkCmdClearColorImage)get_dev_proc(device, "vkCmdClearColorImage");
    PFN_vkCreateSemaphore create_sem = (PFN_vkCreateSemaphore)get_dev_proc(device, "vkCreateSemaphore");
    PFN_vkDestroySemaphore destroy_sem = (PFN_vkDestroySemaphore)get_dev_proc(device, "vkDestroySemaphore");
    PFN_vkGetSemaphoreFdKHR get_sem_fd = (PFN_vkGetSemaphoreFdKHR)get_dev_proc(device, "vkGetSemaphoreFdKHR");
    PFN_vkCreateFence create_fence = (PFN_vkCreateFence)get_dev_proc(device, "vkCreateFence");
    PFN_vkDestroyFence destroy_fence = (PFN_vkDestroyFence)get_dev_proc(device, "vkDestroyFence");
    PFN_vkWaitForFences wait_fences = (PFN_vkWaitForFences)get_dev_proc(device, "vkWaitForFences");
    PFN_vkQueueSubmit queue_submit = (PFN_vkQueueSubmit)get_dev_proc(device, "vkQueueSubmit");
    PFN_vkDeviceWaitIdle dev_wait_idle = (PFN_vkDeviceWaitIdle)get_dev_proc(device, "vkDeviceWaitIdle");

    AHardwareBuffer* ahb = NULL;
    VkImage image = VK_NULL_HANDLE;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    VkCommandPool cmd_pool = VK_NULL_HANDLE;
    VkCommandBuffer cmd_buf = VK_NULL_HANDLE;
    VkSemaphore semaphore = VK_NULL_HANDLE;
    VkFence fence = VK_NULL_HANDLE;
    int sync_fd = -1;

    if (!get_ahb_props || !create_image || !alloc_mem || !bind_image_mem ||
        !create_cmd_pool || !alloc_cmd || !begin_cmd || !end_cmd || !cmd_barrier ||
        !cmd_clear || !create_sem || !get_sem_fd || !create_fence || !wait_fences || !queue_submit) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "ahb_vk_entry_missing");
        goto cleanup_device;
    }

    AHardwareBuffer_Desc desc = {0};
    desc.width = 64;
    desc.height = 64;
    desc.layers = 1;
    desc.format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;
    desc.usage = AHARDWAREBUFFER_USAGE_GPU_FRAMEBUFFER |
                 AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
                 AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN |
                 AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN;

    if (AHardwareBuffer_allocate(&desc, &ahb) != 0 || !ahb) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "ahb_alloc_failed");
        goto cleanup_device;
    }

    // Zero-fill AHB from CPU first so pixel readback proves real GPU write.
    AHardwareBuffer_describe(ahb, &desc);
    void* init_ptr = NULL;
    if (AHardwareBuffer_lock(ahb, AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN, -1, NULL, &init_ptr) == 0 && init_ptr) {
        memset(init_ptr, 0, (size_t)desc.stride * (size_t)desc.height * 4u);
        AHardwareBuffer_unlock(ahb, NULL);
    }

    VkAndroidHardwareBufferPropertiesANDROID ahb_props = {0};
    ahb_props.sType = VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID;
    res = get_ahb_props(device, ahb, &ahb_props);
    if (res != VK_SUCCESS || ahb_props.allocationSize == 0 || ahb_props.memoryTypeBits == 0) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "ahb_props_err_%d", (int)res);
        goto cleanup_device;
    }

    VkPhysicalDeviceMemoryProperties mem_props = {0};
    get_mem_props(phys, &mem_props);
    uint32_t mem_type_idx = UINT32_MAX;
    for (uint32_t i = 0; i < mem_props.memoryTypeCount; i++) {
        if ((ahb_props.memoryTypeBits & (1u << i)) != 0) {
            mem_type_idx = i;
            break;
        }
    }
    if (mem_type_idx == UINT32_MAX) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "ahb_mem_type_missing");
        goto cleanup_device;
    }

    VkExternalMemoryImageCreateInfo ext_img_ci = {0};
    ext_img_ci.sType = VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO;
    ext_img_ci.handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID;

    VkImageCreateInfo img_ci = {0};
    img_ci.sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO;
    img_ci.pNext = &ext_img_ci;
    img_ci.imageType = VK_IMAGE_TYPE_2D;
    img_ci.format = VK_FORMAT_R8G8B8A8_UNORM;
    img_ci.extent.width = 64;
    img_ci.extent.height = 64;
    img_ci.extent.depth = 1;
    img_ci.mipLevels = 1;
    img_ci.arrayLayers = 1;
    img_ci.samples = VK_SAMPLE_COUNT_1_BIT;
    img_ci.tiling = VK_IMAGE_TILING_OPTIMAL;
    img_ci.usage = VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
    img_ci.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
    img_ci.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;

    res = create_image(device, &img_ci, NULL, &image);
    if (res != VK_SUCCESS) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "ahb_create_image_err_%d", (int)res);
        goto cleanup_device;
    }

    VkImportAndroidHardwareBufferInfoANDROID import_info = {0};
    import_info.sType = VK_STRUCTURE_TYPE_IMPORT_ANDROID_HARDWARE_BUFFER_INFO_ANDROID;
    import_info.buffer = ahb;

    VkMemoryDedicatedAllocateInfo ded_info = {0};
    ded_info.sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO;
    ded_info.pNext = &import_info;
    ded_info.image = image;

    VkMemoryAllocateInfo alloc_info = {0};
    alloc_info.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
    alloc_info.pNext = &ded_info;
    alloc_info.allocationSize = ahb_props.allocationSize;
    alloc_info.memoryTypeIndex = mem_type_idx;

    res = alloc_mem(device, &alloc_info, NULL, &memory);
    if (res != VK_SUCCESS) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "ahb_import_mem_err_%d", (int)res);
        goto cleanup_device;
    }

    res = bind_image_mem(device, image, memory, 0);
    if (res != VK_SUCCESS) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "ahb_bind_mem_err_%d", (int)res);
        goto cleanup_device;
    }

    VkCommandPoolCreateInfo pool_ci = {0};
    pool_ci.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
    pool_ci.queueFamilyIndex = gfx_family;
    res = create_cmd_pool(device, &pool_ci, NULL, &cmd_pool);
    if (res != VK_SUCCESS) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "cmd_pool_err_%d", (int)res);
        goto cleanup_device;
    }

    VkCommandBufferAllocateInfo cb_ai = {0};
    cb_ai.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
    cb_ai.commandPool = cmd_pool;
    cb_ai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    cb_ai.commandBufferCount = 1;
    res = alloc_cmd(device, &cb_ai, &cmd_buf);
    if (res != VK_SUCCESS) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "cmd_alloc_err_%d", (int)res);
        goto cleanup_device;
    }

    VkCommandBufferBeginInfo begin_info = {0};
    begin_info.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    begin_info.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    begin_cmd(cmd_buf, &begin_info);

    VkImageSubresourceRange range = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    VkImageMemoryBarrier to_clear = {0};
    to_clear.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    to_clear.oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    to_clear.newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
    to_clear.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    to_clear.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    to_clear.image = image;
    to_clear.subresourceRange = range;
    to_clear.srcAccessMask = 0;
    to_clear.dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
    cmd_barrier(cmd_buf, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                0, 0, NULL, 0, NULL, 1, &to_clear);

    VkClearColorValue clear_val;
    clear_val.float32[0] = 64.0f / 255.0f;
    clear_val.float32[1] = 128.0f / 255.0f;
    clear_val.float32[2] = 191.0f / 255.0f;
    clear_val.float32[3] = 1.0f;
    cmd_clear(cmd_buf, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, &clear_val, 1, &range);

    VkImageMemoryBarrier to_foreign = {0};
    to_foreign.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    to_foreign.oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
    to_foreign.newLayout = VK_IMAGE_LAYOUT_GENERAL;
    to_foreign.srcQueueFamilyIndex = gfx_family;
    to_foreign.dstQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT;
    to_foreign.image = image;
    to_foreign.subresourceRange = range;
    to_foreign.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
    to_foreign.dstAccessMask = 0;
    cmd_barrier(cmd_buf, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                0, 0, NULL, 0, NULL, 1, &to_foreign);

    res = end_cmd(cmd_buf);
    if (res != VK_SUCCESS) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "cmd_end_err_%d", (int)res);
        goto cleanup_device;
    }

    VkExportSemaphoreCreateInfo exp_sem = {0};
    exp_sem.sType = VK_STRUCTURE_TYPE_EXPORT_SEMAPHORE_CREATE_INFO;
    exp_sem.handleTypes = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT;

    VkSemaphoreCreateInfo sem_ci = {0};
    sem_ci.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO;
    sem_ci.pNext = &exp_sem;
    res = create_sem(device, &sem_ci, NULL, &semaphore);
    if (res != VK_SUCCESS) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "create_sync_sem_err_%d", (int)res);
        goto cleanup_device;
    }

    VkFenceCreateInfo fence_ci = {0};
    fence_ci.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO;
    res = create_fence(device, &fence_ci, NULL, &fence);
    if (res != VK_SUCCESS) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "create_fence_err_%d", (int)res);
        goto cleanup_device;
    }

    VkQueue queue = VK_NULL_HANDLE;
    get_queue(device, gfx_family, 0, &queue);

    VkSubmitInfo submit = {0};
    submit.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    submit.commandBufferCount = 1;
    submit.pCommandBuffers = &cmd_buf;
    submit.signalSemaphoreCount = 1;
    submit.pSignalSemaphores = &semaphore;

    res = queue_submit(queue, 1, &submit, fence);
    if (res != VK_SUCCESS) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "queue_submit_err_%d", (int)res);
        goto cleanup_device;
    }

    VkSemaphoreGetFdInfoKHR get_fd_info = {0};
    get_fd_info.sType = VK_STRUCTURE_TYPE_SEMAPHORE_GET_FD_INFO_KHR;
    get_fd_info.semaphore = semaphore;
    get_fd_info.handleType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_SYNC_FD_BIT;
    res = get_sem_fd(device, &get_fd_info, &sync_fd);
    if (res != VK_SUCCESS) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "sync_fd_export_err_%d", (int)res);
        goto cleanup_device;
    }

    if (sync_fd >= 0) {
        struct pollfd pfd;
        pfd.fd = sync_fd;
        pfd.events = POLLIN;
        pfd.revents = 0;
        int pr = poll(&pfd, 1, 3000);
        if (pr <= 0 || (pfd.revents & POLLERR) != 0) {
            s3 = "FAIL";
            fail_stage = "stage3_ahb_path";
            verdict = "unsupported";
            snprintf(s3_detail, sizeof(s3_detail), "sync_fd_poll_err_%d", pr);
            goto cleanup_device;
        }
    }

    res = wait_fences(device, 1, &fence, VK_TRUE, 3000000000ULL);
    if (res != VK_SUCCESS) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "fence_wait_err_%d", (int)res);
        goto cleanup_device;
    }

    void* read_ptr = NULL;
    int lock_rc = AHardwareBuffer_lock(ahb, AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN, -1, NULL, &read_ptr);
    if (lock_rc != 0 || !read_ptr) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "ahb_lock_read_err_%d", lock_rc);
        goto cleanup_device;
    }

    const uint8_t* px = (const uint8_t*)read_ptr + ((size_t)32 * (size_t)desc.stride + 32u) * 4u;
    int r = px[0], g = px[1], b = px[2], a = px[3];
    AHardwareBuffer_unlock(ahb, NULL);

    int ok_px = (abs(r - 64) <= 3) && (abs(g - 128) <= 3) && (abs(b - 191) <= 3) && (abs(a - 255) <= 3);
    if (!ok_px) {
        s3 = "FAIL";
        fail_stage = "stage3_ahb_path";
        verdict = "unsupported";
        snprintf(s3_detail, sizeof(s3_detail), "readback_mismatch_%d_%d_%d_%d", r, g, b, a);
        goto cleanup_device;
    }

    s3 = "PASS";
    snprintf(s3_detail, sizeof(s3_detail), "ahb_clear_syncfd_ok_rgba_%d_%d_%d_%d", r, g, b, a);

    // ---------------- Stage 4: Honest Vendor-Aware Verdict ----------------
    if (strcmp(s2, "WARN") == 0) {
        verdict = "limited";
        fail_stage = "stage2_optional_ext";
    } else if (strcmp(vendor, "mali") == 0) {
        verdict = "ready";
        fail_stage = "none";
    } else {
        verdict = "experimental";
        fail_stage = "none";
    }

cleanup_device:
    if (sync_fd >= 0) close(sync_fd);
    if (dev_wait_idle) dev_wait_idle(device);
    if (fence && destroy_fence) destroy_fence(device, fence, NULL);
    if (semaphore && destroy_sem) destroy_sem(device, semaphore, NULL);
    if (cmd_pool && destroy_cmd_pool) destroy_cmd_pool(device, cmd_pool, NULL);
    if (image && destroy_image) destroy_image(device, image, NULL);
    if (memory && free_mem) free_mem(device, memory, NULL);
    if (ahb) AHardwareBuffer_release(ahb);
    if (destroy_device) destroy_device(device, NULL);

finish:
    if (destroy_instance) destroy_instance(instance, NULL);
    dlclose(vk_lib);

    snprintf(out, sizeof(out),
             "verdict=%s|fail_stage=%s|s1=%s|s2=%s|s3=%s|vendor=%s|vendor_id=0x%x|gpu=%s|vk=%s|driver=%s|"
             "ahb=%d|syncfd=%d|foreign=%d|timeline=%d|dynrender=%d|swapchain=%d|missing_core=%s|missing_opt=%s|detail=%s",
             verdict, fail_stage, s1, s2, s3, vendor, vendor_id, gpu_name, api_str, drv_str,
             (strcmp(s2, "PASS") == 0 || strcmp(s2, "WARN") == 0) ? 1 : 0,
             (strcmp(s2, "PASS") == 0 || strcmp(s2, "WARN") == 0) ? 1 : 0,
             (strcmp(s2, "PASS") == 0 || strcmp(s2, "WARN") == 0) ? 1 : 0,
             (missing_opt[0] == '\0' || !strstr(missing_opt, "timeline")) ? 1 : 0,
             (missing_opt[0] == '\0' || !strstr(missing_opt, "dynamic")) ? 1 : 0,
             has_swapchain,
             missing_core[0] ? missing_core : "none",
             missing_opt[0] ? missing_opt : "none",
             s3_detail);
    LOGI("GPU probe result: %s", out);
    return (*env)->NewStringUTF(env, out);
}
