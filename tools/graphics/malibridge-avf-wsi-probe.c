// SPDX-License-Identifier: Apache-2.0
// Standard Vulkan swapchain validation in a diskless AVF guest.
#define VK_NO_PROTOTYPES
#include <dlfcn.h>
#include <stdio.h>
#include <unistd.h>
#include <vulkan/vulkan.h>
#include "malibridge-avf-wsi-wire.h"

#define LOAD(get, object, name) \
    PFN_##name name = (PFN_##name)get(object, #name); \
    if (!name) { fprintf(stderr, "Missing Vulkan entry point: %s\n", #name); return 1; }
#define TRY(call) do { \
    VkResult result = (call); \
    if (result != VK_SUCCESS) { fprintf(stderr, "%s: %d\n", #call, result); return 1; } \
} while (0)

struct probe_swapchain {
    VkSwapchainKHR handle;
    VkExtent2D extent;
    VkImageView views[UAVF_WSI_IMAGE_COUNT];
    VkFramebuffer frames[UAVF_WSI_IMAGE_COUNT];
};

int main(void)
{
    void *icd = dlopen("/lib/libvulkan_droidbridge.so", RTLD_NOW | RTLD_LOCAL);
    if (!icd) { fprintf(stderr, "%s\n", dlerror()); return 1; }
    PFN_vkGetInstanceProcAddr get = (PFN_vkGetInstanceProcAddr)dlsym(icd, "vk_icdGetInstanceProcAddr");
    if (!get) return 1;
    LOAD(get, NULL, vkCreateInstance);
    const char *instance_extensions[] = {
        VK_KHR_SURFACE_EXTENSION_NAME, VK_EXT_HEADLESS_SURFACE_EXTENSION_NAME,
    };
    VkApplicationInfo app = {
        .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .pApplicationName = "U-AVF WSI",
        .apiVersion = VK_API_VERSION_1_1,
    };
    VkInstanceCreateInfo instance_info = {
        .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo = &app,
        .enabledExtensionCount = 2, .ppEnabledExtensionNames = instance_extensions,
    };
    VkInstance instance;
    TRY(vkCreateInstance(&instance_info, NULL, &instance));
    LOAD(get, instance, vkGetDeviceProcAddr); LOAD(get, instance, vkDestroyInstance);
    LOAD(get, instance, vkCreateHeadlessSurfaceEXT); LOAD(get, instance, vkDestroySurfaceKHR);
    LOAD(get, instance, vkEnumeratePhysicalDevices); LOAD(get, instance, vkGetPhysicalDeviceProperties);
    LOAD(get, instance, vkGetPhysicalDeviceQueueFamilyProperties);
    LOAD(get, instance, vkGetPhysicalDeviceSurfaceSupportKHR);
    LOAD(get, instance, vkGetPhysicalDeviceSurfaceCapabilitiesKHR);
    LOAD(get, instance, vkGetPhysicalDeviceSurfaceFormatsKHR); LOAD(get, instance, vkCreateDevice);
    uint32_t count = 1;
    VkPhysicalDevice physical;
    VkResult enumeration = vkEnumeratePhysicalDevices(instance, &count, &physical);
    if (!count || (enumeration != VK_SUCCESS && enumeration != VK_INCOMPLETE)) return 1;
    VkPhysicalDeviceProperties properties;
    vkGetPhysicalDeviceProperties(physical, &properties);
    printf("MALIBRIDGE_WSI_GPU=%s\n", properties.deviceName);
    if (properties.vendorID != 0x13b5 || properties.deviceType == VK_PHYSICAL_DEVICE_TYPE_CPU) return 1;
    VkHeadlessSurfaceCreateInfoEXT headless = {.sType = VK_STRUCTURE_TYPE_HEADLESS_SURFACE_CREATE_INFO_EXT};
    VkSurfaceKHR surface;
    TRY(vkCreateHeadlessSurfaceEXT(instance, &headless, NULL, &surface));
    VkSurfaceCapabilitiesKHR caps;
    TRY(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(physical, surface, &caps));
    VkSurfaceFormatKHR format;
    count = 1;
    TRY(vkGetPhysicalDeviceSurfaceFormatsKHR(physical, surface, &count, &format));
    if (count != 1 || format.format != VK_FORMAT_R8G8B8A8_UNORM ||
        caps.minImageCount != UAVF_WSI_IMAGE_COUNT || caps.maxImageCount != UAVF_WSI_IMAGE_COUNT)
        return 1;
    VkQueueFamilyProperties families[32];
    count = 32;
    vkGetPhysicalDeviceQueueFamilyProperties(physical, &count, families);
    uint32_t family = 0;
    while (family < count && !(families[family].queueFlags & VK_QUEUE_GRAPHICS_BIT)) ++family;
    if (family == count) return 1;
    VkBool32 supported;
    TRY(vkGetPhysicalDeviceSurfaceSupportKHR(physical, family, surface, &supported));
    if (!supported) return 1;
    float priority = 1.f;
    VkDeviceQueueCreateInfo queue_info = {
        .sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO, .queueFamilyIndex = family,
        .queueCount = 1, .pQueuePriorities = &priority,
    };
    const char *extension = VK_KHR_SWAPCHAIN_EXTENSION_NAME;
    VkDeviceCreateInfo device_info = {
        .sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO, .queueCreateInfoCount = 1,
        .pQueueCreateInfos = &queue_info, .enabledExtensionCount = 1, .ppEnabledExtensionNames = &extension,
    };
    VkDevice device;
    TRY(vkCreateDevice(physical, &device_info, NULL, &device));
#define DEVICE(name) LOAD(vkGetDeviceProcAddr, device, name)
    DEVICE(vkGetDeviceQueue); DEVICE(vkCreateSwapchainKHR); DEVICE(vkDestroySwapchainKHR);
    DEVICE(vkGetSwapchainImagesKHR); DEVICE(vkAcquireNextImageKHR); DEVICE(vkQueuePresentKHR);
    DEVICE(vkCreateImageView); DEVICE(vkDestroyImageView); DEVICE(vkCreateFramebuffer); DEVICE(vkDestroyFramebuffer);
    DEVICE(vkCreateRenderPass); DEVICE(vkDestroyRenderPass); DEVICE(vkCreateCommandPool); DEVICE(vkDestroyCommandPool);
    DEVICE(vkAllocateCommandBuffers); DEVICE(vkBeginCommandBuffer); DEVICE(vkEndCommandBuffer);
    DEVICE(vkCmdBeginRenderPass); DEVICE(vkCmdEndRenderPass); DEVICE(vkCmdClearAttachments);
    DEVICE(vkCreateSemaphore); DEVICE(vkDestroySemaphore); DEVICE(vkQueueSubmit); DEVICE(vkQueueWaitIdle); DEVICE(vkDestroyDevice);
    VkQueue queue;
    vkGetDeviceQueue(device, family, 0, &queue);
    VkExtent2D extent = {1920, 1200};
    VkSwapchainCreateInfoKHR swapchain_info = {
        .sType = VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR, .surface = surface,
        .minImageCount = UAVF_WSI_IMAGE_COUNT, .imageFormat = format.format,
        .imageColorSpace = format.colorSpace, .imageExtent = extent, .imageArrayLayers = 1,
        .imageUsage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT, .imageSharingMode = VK_SHARING_MODE_EXCLUSIVE,
        .preTransform = VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR, .compositeAlpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR,
        .presentMode = VK_PRESENT_MODE_FIFO_KHR, .clipped = VK_TRUE,
    };
    struct probe_swapchain chains[2] = {0};
    chains[0].extent = extent;
    TRY(vkCreateSwapchainKHR(device, &swapchain_info, NULL, &chains[0].handle));
    VkAttachmentDescription attachment = {
        .format = format.format, .samples = VK_SAMPLE_COUNT_1_BIT,
        .loadOp = VK_ATTACHMENT_LOAD_OP_CLEAR, .storeOp = VK_ATTACHMENT_STORE_OP_STORE,
        .stencilLoadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE, .stencilStoreOp = VK_ATTACHMENT_STORE_OP_DONT_CARE,
        .initialLayout = VK_IMAGE_LAYOUT_UNDEFINED, .finalLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
    };
    VkAttachmentReference reference = {0, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
    VkSubpassDescription subpass = {
        .pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS, .colorAttachmentCount = 1, .pColorAttachments = &reference,
    };
    VkRenderPassCreateInfo render_pass_info = {
        .sType = VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO, .attachmentCount = 1, .pAttachments = &attachment,
        .subpassCount = 1, .pSubpasses = &subpass,
    };
    VkRenderPass render_pass;
    TRY(vkCreateRenderPass(device, &render_pass_info, NULL, &render_pass));
    VkCommandPoolCreateInfo pool_info = {.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO, .queueFamilyIndex = family};
    VkCommandPool pool;
    TRY(vkCreateCommandPool(device, &pool_info, NULL, &pool));
    enum { FRAME_COUNT = 24 };
    VkCommandBuffer commands[FRAME_COUNT];
    VkSemaphore available[FRAME_COUNT], rendered[FRAME_COUNT];
    VkCommandBufferAllocateInfo allocate = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO, .commandPool = pool,
        .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY, .commandBufferCount = FRAME_COUNT,
    };
    TRY(vkAllocateCommandBuffers(device, &allocate, commands));
    for (unsigned frame = 0; frame < FRAME_COUNT; ++frame) {
        struct probe_swapchain *current = &chains[frame >= FRAME_COUNT / 2];
        if (!current->frames[0]) {
            VkImage images[UAVF_WSI_IMAGE_COUNT];
            count = UAVF_WSI_IMAGE_COUNT;
            TRY(vkGetSwapchainImagesKHR(device, current->handle, &count, images));
            if (count != UAVF_WSI_IMAGE_COUNT) return 1;
            for (uint32_t i = 0; i < count; ++i) {
                VkImageViewCreateInfo view = {
                    .sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO, .image = images[i], .viewType = VK_IMAGE_VIEW_TYPE_2D,
                    .format = format.format, .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
                };
                TRY(vkCreateImageView(device, &view, NULL, &current->views[i]));
                VkFramebufferCreateInfo framebuffer = {
                    .sType = VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO, .renderPass = render_pass,
                    .attachmentCount = 1, .pAttachments = &current->views[i], .layers = 1,
                    .width = current->extent.width, .height = current->extent.height,
                };
                TRY(vkCreateFramebuffer(device, &framebuffer, NULL, &current->frames[i]));
            }
        }
        VkSemaphoreCreateInfo semaphore = {.sType = VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
        TRY(vkCreateSemaphore(device, &semaphore, NULL, &available[frame]));
        TRY(vkCreateSemaphore(device, &semaphore, NULL, &rendered[frame]));
        uint32_t index;
        TRY(vkAcquireNextImageKHR(device, current->handle, 2000000000ull, available[frame], VK_NULL_HANDLE, &index));
        if (index >= count) return 1;
        if (frame == FRAME_COUNT / 2 - 1) {
            chains[1].extent = (VkExtent2D){1280, 800};
            swapchain_info.imageExtent = chains[1].extent;
            swapchain_info.oldSwapchain = current->handle;
            TRY(vkCreateSwapchainKHR(device, &swapchain_info, NULL, &chains[1].handle));
            printf("MALIBRIDGE_WSI_RESIZE=%ux%u->%ux%u\n", current->extent.width, current->extent.height,
                   chains[1].extent.width, chains[1].extent.height);
        }
        extent = current->extent;
        VkCommandBuffer command = commands[frame];
        VkCommandBufferBeginInfo begin = {
            .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO, .flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT,
        };
        TRY(vkBeginCommandBuffer(command, &begin));
        VkClearValue background = {.color = {.float32 = {0, 0, 0, 1}}};
        VkRenderPassBeginInfo pass = {
            .sType = VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO, .renderPass = render_pass,
            .framebuffer = current->frames[index], .renderArea = {{0, 0}, extent},
            .clearValueCount = 1, .pClearValues = &background,
        };
        vkCmdBeginRenderPass(command, &pass, VK_SUBPASS_CONTENTS_INLINE);
        VkClearAttachment color = {
            .aspectMask = VK_IMAGE_ASPECT_COLOR_BIT, .colorAttachment = 0,
            .clearValue.color.float32 = {frame % 2 == 0, frame % 2 != 0, 0, 1},
        };
        VkClearRect left = {.rect = {{0, 0}, {extent.width / 2, extent.height}}, .layerCount = 1};
        vkCmdClearAttachments(command, 1, &color, 1, &left);
        vkCmdEndRenderPass(command);
        TRY(vkEndCommandBuffer(command));
        VkPipelineStageFlags wait_stage = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        VkSubmitInfo submit = {
            .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .waitSemaphoreCount = 1, .pWaitSemaphores = &available[frame],
            .pWaitDstStageMask = &wait_stage, .commandBufferCount = 1, .pCommandBuffers = &command,
            .signalSemaphoreCount = 1, .pSignalSemaphores = &rendered[frame],
        };
        TRY(vkQueueSubmit(queue, 1, &submit, VK_NULL_HANDLE));
        VkResult per_swapchain = VK_ERROR_UNKNOWN;
        VkPresentInfoKHR present = {
            .sType = VK_STRUCTURE_TYPE_PRESENT_INFO_KHR, .waitSemaphoreCount = 1, .pWaitSemaphores = &rendered[frame],
            .swapchainCount = 1, .pSwapchains = &current->handle, .pImageIndices = &index, .pResults = &per_swapchain,
        };
        TRY(vkQueuePresentKHR(queue, &present));
        TRY(per_swapchain);
        if (frame == FRAME_COUNT / 2 - 1)
            puts("MALIBRIDGE_WSI_RETIRED_PRESENT=PASS");
        if (frame == FRAME_COUNT / 2) {
            TRY(vkQueueWaitIdle(queue));
            for (uint32_t i = 0; i < UAVF_WSI_IMAGE_COUNT; ++i) {
                vkDestroyFramebuffer(device, chains[0].frames[i], NULL);
                vkDestroyImageView(device, chains[0].views[i], NULL);
            }
            vkDestroySwapchainKHR(device, chains[0].handle, NULL);
        }
    }
    TRY(vkQueueWaitIdle(queue));
    vkDestroyCommandPool(device, pool, NULL);
    for (unsigned frame = 0; frame < FRAME_COUNT; ++frame) {
        vkDestroySemaphore(device, rendered[frame], NULL);
        vkDestroySemaphore(device, available[frame], NULL);
    }
    for (uint32_t i = 0; i < count; ++i) {
        vkDestroyFramebuffer(device, chains[1].frames[i], NULL);
        vkDestroyImageView(device, chains[1].views[i], NULL);
    }
    vkDestroyRenderPass(device, render_pass, NULL);
    printf("MALIBRIDGE_WSI_QUEUED=%u/%u\n", FRAME_COUNT, FRAME_COUNT);
    fflush(stdout);
    sleep(5);
    vkDestroySwapchainKHR(device, chains[1].handle, NULL);
    vkDestroyDevice(device, NULL);
    vkDestroySurfaceKHR(instance, surface, NULL);
    vkDestroyInstance(instance, NULL);
    puts("MALIBRIDGE_WSI_SHUTDOWN=PASS");
    return 0;
}
