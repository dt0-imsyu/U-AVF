// SPDX-License-Identifier: Apache-2.0
// Attachment-free GPU draw. Verify rasterization through an occlusion query,
// which MaliBridge returns inline without sharing Android memory descriptors.
#define VK_NO_PROTOTYPES
#define _POSIX_C_SOURCE 200809L
#include <vulkan/vulkan.h>
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include "smoke_spv.h" // Shader fixture from the pinned MaliBridge checkout.

#define LOAD(get, owner, name) \
    PFN_##name name = (PFN_##name)get(owner, #name); \
    if (!name) { fprintf(stderr, "Missing Vulkan entry point: %s\n", #name); return 1; }
#define TRY(call) do { \
    VkResult result = (call); \
    if (result != VK_SUCCESS) { fprintf(stderr, "%s: %d\n", #call, result); return 1; } \
} while (0)

static int check_mapped_copy(PFN_vkGetDeviceProcAddr proc, VkPhysicalDevice physical,
                             PFN_vkGetPhysicalDeviceMemoryProperties get_memory, VkDevice device,
                             VkQueue queue, VkCommandBuffer commands, VkFence fence,
                             VkDeviceSize atom)
{
    LOAD(proc, device, vkCreateBuffer); LOAD(proc, device, vkGetBufferMemoryRequirements);
    LOAD(proc, device, vkAllocateMemory); LOAD(proc, device, vkBindBufferMemory);
    LOAD(proc, device, vkMapMemory); LOAD(proc, device, vkUnmapMemory);
    LOAD(proc, device, vkFlushMappedMemoryRanges); LOAD(proc, device, vkInvalidateMappedMemoryRanges);
    LOAD(proc, device, vkBeginCommandBuffer); LOAD(proc, device, vkCmdCopyBuffer);
    LOAD(proc, device, vkCmdPipelineBarrier); LOAD(proc, device, vkEndCommandBuffer);
    LOAD(proc, device, vkResetFences); LOAD(proc, device, vkQueueSubmit); LOAD(proc, device, vkWaitForFences);
    LOAD(proc, device, vkDestroyBuffer); LOAD(proc, device, vkFreeMemory);

    const VkDeviceSize bytes = (1u << 20) + 65536;
    const VkDeviceSize offset = 65536;
    if (!atom || bytes % atom || offset % atom) {
        fprintf(stderr, "Unsupported atom size for partial-map test: %llu\n", (unsigned long long)atom);
        return 1;
    }
    VkBuffer buffer[2];
    VkDeviceMemory memory[2];
    void *mapped[2];
    VkMappedMemoryRange ranges[2];
    VkPhysicalDeviceMemoryProperties properties;
    get_memory(physical, &properties);
    for (unsigned i = 0; i < 2; ++i) {
        VkBufferCreateInfo info = {
            .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = offset + bytes,
            .usage = i == 0 ? VK_BUFFER_USAGE_TRANSFER_SRC_BIT : VK_BUFFER_USAGE_TRANSFER_DST_BIT,
        };
        TRY(vkCreateBuffer(device, &info, NULL, &buffer[i]));
        VkMemoryRequirements requirements;
        vkGetBufferMemoryRequirements(device, buffer[i], &requirements);
        uint32_t type = 0;
        for (; type < properties.memoryTypeCount; ++type) {
            VkMemoryPropertyFlags flags = properties.memoryTypes[type].propertyFlags;
            if ((requirements.memoryTypeBits & (1u << type)) &&
                (flags & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT) &&
                !(flags & VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)) break;
        }
        if (type == properties.memoryTypeCount) {
            fputs("No noncoherent host-visible transfer memory\n", stderr);
            return 1;
        }
        VkMemoryAllocateInfo allocation = {
            .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .allocationSize = requirements.size,
            .memoryTypeIndex = type,
        };
        TRY(vkAllocateMemory(device, &allocation, NULL, &memory[i]));
        TRY(vkBindBufferMemory(device, buffer[i], memory[i], 0));
        ranges[i] = (VkMappedMemoryRange){
            .sType = VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE, .memory = memory[i],
            .offset = offset, .size = bytes,
        };
    }
    TRY(vkMapMemory(device, memory[0], offset, bytes, 0, &mapped[0]));
    uint32_t *source = mapped[0];
    for (size_t i = 0; i < bytes / sizeof *source; ++i)
        source[i] = 0x0d12ab51u ^ ((uint32_t)i * 0x9e3779b9u);
    TRY(vkFlushMappedMemoryRanges(device, 1, &ranges[0]));
    vkUnmapMemory(device, memory[0]);

    VkCommandBufferBeginInfo begin = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    TRY(vkBeginCommandBuffer(commands, &begin));
    VkBufferCopy copy = {.srcOffset = offset, .dstOffset = offset, .size = bytes};
    vkCmdCopyBuffer(commands, buffer[0], buffer[1], 1, &copy);
    VkMemoryBarrier host_read = {
        .sType = VK_STRUCTURE_TYPE_MEMORY_BARRIER,
        .srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT, .dstAccessMask = VK_ACCESS_HOST_READ_BIT,
    };
    vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT,
                         0, 1, &host_read, 0, NULL, 0, NULL);
    TRY(vkEndCommandBuffer(commands));
    VkSubmitInfo submit = {
        .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .commandBufferCount = 1, .pCommandBuffers = &commands,
    };
    TRY(vkResetFences(device, 1, &fence));
    TRY(vkQueueSubmit(queue, 1, &submit, fence));
    TRY(vkWaitForFences(device, 1, &fence, VK_TRUE, 10000000000ull));
    TRY(vkMapMemory(device, memory[0], offset, VK_WHOLE_SIZE, 0, &mapped[0]));
    TRY(vkMapMemory(device, memory[1], offset, bytes, 0, &mapped[1]));
    TRY(vkInvalidateMappedMemoryRanges(device, 1, &ranges[0]));
    TRY(vkInvalidateMappedMemoryRanges(device, 1, &ranges[1]));
    int same = memcmp(mapped[0], mapped[1], (size_t)bytes) == 0;

    for (unsigned i = 0; i < 2; ++i) {
        vkUnmapMemory(device, memory[i]);
        vkDestroyBuffer(device, buffer[i], NULL);
        vkFreeMemory(device, memory[i], NULL);
    }
    printf("MALIBRIDGE_AVF_MAPPED_COPY=%s bytes=%llu offset=%llu remap=1\n", same ? "PASS" : "FAIL",
           (unsigned long long)bytes, (unsigned long long)offset);
    return !same;
}

int main(void)
{
    void *icd = dlopen("/lib/libvulkan_droidbridge.so", RTLD_NOW | RTLD_LOCAL);
    PFN_vkGetInstanceProcAddr instance_proc = icd ?
        (PFN_vkGetInstanceProcAddr)dlsym(icd, "vk_icdGetInstanceProcAddr") : NULL;
    if (!instance_proc) { fprintf(stderr, "MaliBridge ICD load: %s\n", dlerror()); return 1; }
    LOAD(instance_proc, NULL, vkCreateInstance);
    VkApplicationInfo app = {
        .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .pApplicationName = "U-AVF draw",
        .apiVersion = VK_API_VERSION_1_1,
    };
    VkInstanceCreateInfo instance_info = {
        .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo = &app,
    };
    VkInstance instance;
    TRY(vkCreateInstance(&instance_info, NULL, &instance));
    LOAD(instance_proc, instance, vkDestroyInstance);
    LOAD(instance_proc, instance, vkEnumeratePhysicalDevices);
    LOAD(instance_proc, instance, vkGetPhysicalDeviceProperties);
    LOAD(instance_proc, instance, vkGetPhysicalDeviceMemoryProperties);
    LOAD(instance_proc, instance, vkGetPhysicalDeviceQueueFamilyProperties);
    LOAD(instance_proc, instance, vkCreateDevice);
    LOAD(instance_proc, instance, vkGetDeviceProcAddr);
    uint32_t count = 1;
    VkPhysicalDevice physical;
    VkResult enumeration = vkEnumeratePhysicalDevices(instance, &count, &physical);
    if (!count || (enumeration != VK_SUCCESS && enumeration != VK_INCOMPLETE)) return 1;
    VkPhysicalDeviceProperties props;
    vkGetPhysicalDeviceProperties(physical, &props);
    printf("MALIBRIDGE_AVF_GPU=%s vendor=0x%x\n", props.deviceName, props.vendorID);
    if (props.deviceType == VK_PHYSICAL_DEVICE_TYPE_CPU || !strstr(props.deviceName, "Mali")) return 1;
    VkQueueFamilyProperties families[32];
    count = 32;
    vkGetPhysicalDeviceQueueFamilyProperties(physical, &count, families);
    uint32_t family = 0;
    while (family < count && !(families[family].queueFlags & VK_QUEUE_GRAPHICS_BIT)) ++family;
    if (family == count) return 1;
    float priority = 1.f;
    VkDeviceQueueCreateInfo queue_info = {
        .sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO, .queueFamilyIndex = family,
        .queueCount = 1, .pQueuePriorities = &priority,
    };
    VkDeviceCreateInfo device_info = {
        .sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO, .queueCreateInfoCount = 1,
        .pQueueCreateInfos = &queue_info,
    };
    VkDevice device;
    TRY(vkCreateDevice(physical, &device_info, NULL, &device));
#define DEVICE(name) LOAD(vkGetDeviceProcAddr, device, name)
    DEVICE(vkGetDeviceQueue); DEVICE(vkCreateQueryPool); DEVICE(vkCreateRenderPass);
    DEVICE(vkCreateFramebuffer); DEVICE(vkCreateShaderModule); DEVICE(vkCreatePipelineLayout);
    DEVICE(vkCreateGraphicsPipelines); DEVICE(vkCreateCommandPool); DEVICE(vkAllocateCommandBuffers);
    DEVICE(vkBeginCommandBuffer); DEVICE(vkCmdResetQueryPool); DEVICE(vkCmdBeginRenderPass);
    DEVICE(vkCmdBindPipeline); DEVICE(vkCmdBeginQuery); DEVICE(vkCmdDraw); DEVICE(vkCmdEndQuery);
    DEVICE(vkCmdEndRenderPass); DEVICE(vkEndCommandBuffer); DEVICE(vkCreateFence);
    DEVICE(vkQueueSubmit); DEVICE(vkWaitForFences); DEVICE(vkGetQueryPoolResults);
    DEVICE(vkDestroyFence); DEVICE(vkDestroyCommandPool); DEVICE(vkDestroyPipeline);
    DEVICE(vkDestroyPipelineLayout); DEVICE(vkDestroyShaderModule); DEVICE(vkDestroyFramebuffer);
    DEVICE(vkDestroyRenderPass); DEVICE(vkDestroyQueryPool); DEVICE(vkDestroyDevice);
    VkQueue queue;
    vkGetDeviceQueue(device, family, 0, &queue);
    VkSubpassDescription subpass = {.pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS};
    VkRenderPassCreateInfo pass_info = {
        .sType = VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO, .subpassCount = 1, .pSubpasses = &subpass,
    };
    VkRenderPass pass;
    TRY(vkCreateRenderPass(device, &pass_info, NULL, &pass));
    VkFramebufferCreateInfo frame_info = {
        .sType = VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO, .renderPass = pass,
        .width = 32, .height = 32, .layers = 1,
    };
    VkFramebuffer frame;
    TRY(vkCreateFramebuffer(device, &frame_info, NULL, &frame));
    VkShaderModuleCreateInfo shader_info = {
        .sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO,
        .codeSize = sizeof spv_smoke_vert, .pCode = spv_smoke_vert,
    };
    VkShaderModule shader;
    TRY(vkCreateShaderModule(device, &shader_info, NULL, &shader));
    VkPipelineLayoutCreateInfo layout_info = {.sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
    VkPipelineLayout layout;
    TRY(vkCreatePipelineLayout(device, &layout_info, NULL, &layout));
    VkPipelineShaderStageCreateInfo stage = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,
        .stage = VK_SHADER_STAGE_VERTEX_BIT, .module = shader, .pName = "main",
    };
    VkPipelineVertexInputStateCreateInfo vertex = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO,
    };
    VkPipelineInputAssemblyStateCreateInfo assembly = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO,
        .topology = VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
    };
    VkViewport viewport = {.width = 32, .height = 32, .maxDepth = 1};
    VkRect2D rect = {.extent = {32, 32}};
    VkPipelineViewportStateCreateInfo viewport_state = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO,
        .viewportCount = 1, .pViewports = &viewport, .scissorCount = 1, .pScissors = &rect,
    };
    VkPipelineRasterizationStateCreateInfo raster = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO, .lineWidth = 1,
    };
    VkPipelineMultisampleStateCreateInfo multisample = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO,
        .rasterizationSamples = VK_SAMPLE_COUNT_1_BIT,
    };
    VkPipelineColorBlendStateCreateInfo blend = {
        .sType = VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO,
    };
    VkGraphicsPipelineCreateInfo pipeline_info = {
        .sType = VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO, .stageCount = 1, .pStages = &stage,
        .pVertexInputState = &vertex, .pInputAssemblyState = &assembly, .pViewportState = &viewport_state,
        .pRasterizationState = &raster, .pMultisampleState = &multisample, .pColorBlendState = &blend,
        .layout = layout, .renderPass = pass, .basePipelineIndex = -1,
    };
    VkPipeline pipeline;
    TRY(vkCreateGraphicsPipelines(device, VK_NULL_HANDLE, 1, &pipeline_info, NULL, &pipeline));
    VkQueryPoolCreateInfo query_info = {
        .sType = VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO, .queryType = VK_QUERY_TYPE_OCCLUSION,
        .queryCount = 2,
    };
    VkQueryPool queries;
    TRY(vkCreateQueryPool(device, &query_info, NULL, &queries));
    VkCommandPoolCreateInfo pool_info = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO, .queueFamilyIndex = family,
        .flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT,
    };
    VkCommandPool pool;
    TRY(vkCreateCommandPool(device, &pool_info, NULL, &pool));
    VkCommandBufferAllocateInfo allocation = {
        .sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO, .commandPool = pool,
        .level = VK_COMMAND_BUFFER_LEVEL_PRIMARY, .commandBufferCount = 1,
    };
    VkCommandBuffer commands;
    TRY(vkAllocateCommandBuffers(device, &allocation, &commands));
    VkCommandBufferBeginInfo begin = {.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    TRY(vkBeginCommandBuffer(commands, &begin));
    vkCmdResetQueryPool(commands, queries, 0, 2);
    VkRenderPassBeginInfo pass_begin = {
        .sType = VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO, .renderPass = pass,
        .framebuffer = frame, .renderArea = rect,
    };
    vkCmdBeginRenderPass(commands, &pass_begin, VK_SUBPASS_CONTENTS_INLINE);
    vkCmdBindPipeline(commands, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
    vkCmdBeginQuery(commands, queries, 0, 0);
    vkCmdEndQuery(commands, queries, 0);
    vkCmdBeginQuery(commands, queries, 1, 0);
    vkCmdDraw(commands, 3, 1, 0, 0);
    vkCmdEndQuery(commands, queries, 1);
    vkCmdEndRenderPass(commands);
    TRY(vkEndCommandBuffer(commands));
    VkFenceCreateInfo fence_info = {.sType = VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
    VkFence fence;
    TRY(vkCreateFence(device, &fence_info, NULL, &fence));
    VkSubmitInfo submit = {
        .sType = VK_STRUCTURE_TYPE_SUBMIT_INFO, .commandBufferCount = 1, .pCommandBuffers = &commands,
    };
    TRY(vkQueueSubmit(queue, 1, &submit, fence));
    TRY(vkWaitForFences(device, 1, &fence, VK_TRUE, 10000000000ull));
    uint64_t samples[2] = {UINT64_MAX, 0};
    TRY(vkGetQueryPoolResults(device, queries, 0, 2, sizeof samples, samples, sizeof samples[0],
                              VK_QUERY_RESULT_64_BIT));
    int pass_draw = samples[0] == 0 && samples[1] > 0;
    printf("MALIBRIDGE_AVF_DRAW=%s control=%llu drawn=%llu\n", pass_draw ? "PASS" : "FAIL",
           (unsigned long long)samples[0], (unsigned long long)samples[1]);
    int memory_failed = 0;
    if (getenv("VKBRIDGE_AVF_MEMORY"))
        memory_failed = check_mapped_copy(vkGetDeviceProcAddr, physical,
                                          vkGetPhysicalDeviceMemoryProperties, device, queue, commands, fence,
                                          props.limits.nonCoherentAtomSize);
    if (getenv("VKBRIDGE_AVF_CONCURRENCY_PROBE")) {
        struct timespec overlap = {.tv_nsec = 400000000};
        nanosleep(&overlap, NULL);
    }
    vkDestroyFence(device, fence, NULL);
    vkDestroyCommandPool(device, pool, NULL);
    vkDestroyQueryPool(device, queries, NULL);
    vkDestroyPipeline(device, pipeline, NULL);
    vkDestroyPipelineLayout(device, layout, NULL);
    vkDestroyShaderModule(device, shader, NULL);
    vkDestroyFramebuffer(device, frame, NULL);
    vkDestroyRenderPass(device, pass, NULL);
    vkDestroyDevice(device, NULL);
    vkDestroyInstance(instance, NULL);
    return !pass_draw || memory_failed;
}
