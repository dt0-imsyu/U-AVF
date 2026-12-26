// SPDX-License-Identifier: GPL-3.0-or-later
#define _POSIX_C_SOURCE 200809L
#include "vkb_client.h"
#include "wsi.h"
#include "uavf_wsi_wire.h"
#include <time.h>

// The probe uses these entry points outside the exposed Vulkan ICD dispatch.
// The Vulkan application continues to create framebuffer and pipeline objects.
static VkResult swapchain_call_ex(VkDevice device, uint32_t op, VkExtent2D extent, VkImage image,
                                  VkQueue queue, VkSemaphore signal, VkFence fence,
                                  uint32_t wait_count, const VkSemaphore *waits, VkImage *images,
                                  const VkSwapchainCreateInfoKHR *config, uint32_t extra_flags,
                                  int async_flush)
{
    if (wait_count > UAVF_WSI_MAX_WAITS) return VK_ERROR_FEATURE_NOT_PRESENT;
    vkb_device *dev = vkb_dev(device);
    vkb_call c;
    vkb_call_begin(&c, VKB_CMD_vkbAvfSwapchainImagesV2, dev->obj.table);
    vkb_enc_u64(&c.e, dev->obj.remote);
    vkb_enc_u32(&c.e, op);
    vkb_enc_u32(&c.e, extent.width);
    vkb_enc_u32(&c.e, extent.height);
    vkb_enc_u32(&c.e, config ? config->imageFormat : 0);
    vkb_enc_u32(&c.e, config ? config->imageUsage : 0);
    vkb_enc_u32(&c.e, config ? config->flags : extra_flags);
    vkb_enc_u64(&c.e, (uint64_t)image);
    vkb_enc_u64(&c.e, queue ? ((vkb_queue *)queue)->obj.remote : 0);
    vkb_enc_u64(&c.e, (uint64_t)signal);
    vkb_enc_u64(&c.e, (uint64_t)fence);
    vkb_enc_u32(&c.e, wait_count);
    for (uint32_t i = 0; i < wait_count; ++i) vkb_enc_u64(&c.e, (uint64_t)waits[i]);
    if (async_flush && vkb_async_results()) {
        if (!vkb_call_exec_async(&c)) return vkb_device_lost("vkbAvfSwapchain");
        vkb_async_flush_now();
        return VK_SUCCESS;
    }
    if (!vkb_call_exec(&c)) return vkb_device_lost("vkbAvfSwapchain");
    VkResult result = (VkResult)vkb_dec_u32(&c.d);
    VkImage handles[UAVF_WSI_IMAGE_COUNT];
    for (unsigned i = 0; i < UAVF_WSI_IMAGE_COUNT; ++i)
        handles[i] = (VkImage)vkb_dec_u64(&c.d);
    if (c.d.err || c.d.pos != c.d.len) result = VK_ERROR_DEVICE_LOST;
    vkb_call_end(&c);
    if (result == VK_SUCCESS && images) {
        unsigned count = op == UAVF_WSI_IMAGES ? UAVF_WSI_IMAGE_COUNT : 1;
        for (unsigned i = 0; i < count; ++i) images[i] = handles[i];
    }
    return vkb_note_lost("vkbAvfSwapchain", result);
}

static VkResult swapchain_call(VkDevice device, uint32_t op, VkExtent2D extent, VkImage image,
                               VkQueue queue, VkSemaphore signal, VkFence fence,
                               uint32_t wait_count, const VkSemaphore *waits, VkImage *images,
                               const VkSwapchainCreateInfoKHR *config)
{
    return swapchain_call_ex(device, op, extent, image, queue, signal, fence,
                             wait_count, waits, images, config, 0, 0);
}

VKB_EXPORT VkResult uavf_avf_present(VkDevice device, uint32_t width, uint32_t height, VkImage *image)
{
    if (width && !image) return VK_ERROR_INITIALIZATION_FAILED;
    uint32_t op = width ? UAVF_WSI_ACQUIRE : image ? UAVF_WSI_PRESENT : UAVF_WSI_RETIRE;
    return swapchain_call(device, op, (VkExtent2D){width, height},
                          !width && image ? *image : VK_NULL_HANDLE, VK_NULL_HANDLE,
                          VK_NULL_HANDLE, VK_NULL_HANDLE, 0, NULL, width ? image : NULL, NULL);
}

VKB_EXPORT VkResult uavf_avf_wsi_create_raw(VkDevice device, uint32_t width, uint32_t height,
                                            VkFormat format, VkImageUsageFlags usage,
                                            VkImage old_token, VkImage *images_out)
{
    if (!device || !width || !height || !images_out) return VK_ERROR_INITIALIZATION_FAILED;
    VkSwapchainCreateInfoKHR cfg = {0};
    cfg.imageFormat = format;
    cfg.imageUsage = usage;
    cfg.flags = 0;
    return swapchain_call(device, UAVF_WSI_IMAGES, (VkExtent2D){width, height}, old_token,
                          VK_NULL_HANDLE, VK_NULL_HANDLE, VK_NULL_HANDLE, 0, NULL, images_out, &cfg);
}

VKB_EXPORT VkResult uavf_avf_wsi_acquire_raw(VkDevice device, uint32_t width, uint32_t height,
                                             VkImage token, uint32_t wait_ms,
                                             VkSemaphore signal_sem, VkFence fence, VkImage *image_out)
{
    if (!device || !width || !height || !image_out) return VK_ERROR_INITIALIZATION_FAILED;
    return swapchain_call_ex(device, UAVF_WSI_ACQUIRE, (VkExtent2D){width, height}, token,
                             VK_NULL_HANDLE, signal_sem, fence, 0, NULL, image_out, NULL, wait_ms, 0);
}

VKB_EXPORT VkResult uavf_avf_wsi_present_raw(VkDevice device, VkImage image, VkQueue queue,
                                             VkSemaphore wait_sem)
{
    if (!device || !image) return VK_ERROR_INITIALIZATION_FAILED;
    uint32_t wc = wait_sem != VK_NULL_HANDLE ? 1u : 0u;
    const VkSemaphore *wp = wc ? &wait_sem : NULL;
    return swapchain_call_ex(device, UAVF_WSI_PRESENT, (VkExtent2D){0, 0}, image,
                             queue, VK_NULL_HANDLE, VK_NULL_HANDLE, wc, wp, NULL, NULL, 0, 0);
}

VKB_EXPORT VkResult uavf_avf_wsi_retire_raw(VkDevice device, VkImage token)
{
    if (!device) return VK_ERROR_INITIALIZATION_FAILED;
    return swapchain_call(device, UAVF_WSI_RETIRE, (VkExtent2D){0, 0}, token,
                          VK_NULL_HANDLE, VK_NULL_HANDLE, VK_NULL_HANDLE, 0, NULL, NULL, NULL);
}

int vkb_avf_is_surface(const vkb_surface *surface)
{
    return surface->kind == VKB_SURF_AVF || surface->kind == VKB_SURF_AVF_XCB;
}

static VkResult avf_window_extent(vkb_swapchain *sc)
{
    if (sc->surface->kind != VKB_SURF_AVF_XCB) return VK_SUCCESS;
    VkExtent2D extent;
    VkResult result = vkb_xcb_surface_extent(sc->surface, &extent);
    if (result != VK_SUCCESS) return result;
    if (extent.width != sc->info.imageExtent.width || extent.height != sc->info.imageExtent.height)
        return VK_ERROR_OUT_OF_DATE_KHR;
    return VK_SUCCESS;
}

VkResult vkb_avf_wsi_create(vkb_swapchain *sc, const VkSwapchainCreateInfoKHR *info)
{
    VkExtent2D extent = sc->info.imageExtent;
    int valid_mode = info->presentMode == VK_PRESENT_MODE_FIFO_KHR ||
                     info->presentMode == VK_PRESENT_MODE_MAILBOX_KHR ||
                     info->presentMode == VK_PRESENT_MODE_IMMEDIATE_KHR;
    int valid_alpha = info->compositeAlpha == VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR ||
                      info->compositeAlpha == VK_COMPOSITE_ALPHA_PRE_MULTIPLIED_BIT_KHR ||
                      info->compositeAlpha == VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR;
    if (!extent.width || !extent.height || extent.width > UAVF_WSI_MAX_WIDTH ||
        extent.height > UAVF_WSI_MAX_HEIGHT ||
        (info->imageFormat != VK_FORMAT_R8G8B8A8_UNORM && info->imageFormat != VK_FORMAT_B8G8R8A8_UNORM) ||
        !info->imageUsage || (info->imageUsage & ~UAVF_WSI_RENDER_USAGE) || info->imageArrayLayers != 1 ||
        !valid_mode || info->imageSharingMode != VK_SHARING_MODE_EXCLUSIVE ||
        info->imageColorSpace != VK_COLOR_SPACE_SRGB_NONLINEAR_KHR ||
        !valid_alpha || info->minImageCount != UAVF_WSI_IMAGE_COUNT || !sc->images) {
        VKB_WARN("vkb_avf_wsi_create rejected: extent=%ux%u fmt=%d usage=0x%x mode=%d alpha=0x%x count=%u flags=0x%x",
                 extent.width, extent.height, info->imageFormat, info->imageUsage,
                 info->presentMode, info->compositeAlpha, info->minImageCount, info->flags);
        return VK_ERROR_INITIALIZATION_FAILED;
    }
    if (info->flags & ~VK_SWAPCHAIN_CREATE_MUTABLE_FORMAT_BIT_KHR) {
        VKB_WARN("vkb_avf_wsi_create unsupported flags=0x%x", info->flags);
        return VK_ERROR_FEATURE_NOT_PRESENT;
    }
    if (info->flags == VK_SWAPCHAIN_CREATE_MUTABLE_FORMAT_BIT_KHR) {
        const VkImageFormatListCreateInfo *list = NULL;
        for (const VkBaseInStructure *ext = info->pNext; ext; ext = ext->pNext) {
            if (ext->sType == VK_STRUCTURE_TYPE_IMAGE_FORMAT_LIST_CREATE_INFO) {
                list = (const VkImageFormatListCreateInfo *)ext;
                break;
            }
        }
        VkFormat srgb = info->imageFormat == VK_FORMAT_B8G8R8A8_UNORM ?
            VK_FORMAT_B8G8R8A8_SRGB : VK_FORMAT_R8G8B8A8_SRGB;
        if (!list || list->viewFormatCount != 2 || !list->pViewFormats ||
            !((list->pViewFormats[0] == info->imageFormat && list->pViewFormats[1] == srgb) ||
              (list->pViewFormats[1] == info->imageFormat && list->pViewFormats[0] == srgb))) {
            VKB_WARN("vkb_avf_wsi_create rejected mutable format list (list=%p count=%u)",
                     (const void *)list, list ? list->viewFormatCount : 0u);
            return VK_ERROR_FORMAT_NOT_SUPPORTED;
        }
    }
    VkResult result = avf_window_extent(sc);
    if (result != VK_SUCCESS) {
        VKB_WARN("vkb_avf_wsi_create extent check failed: %d", result);
        return result;
    }
    VkImage images[UAVF_WSI_IMAGE_COUNT];
    vkb_swapchain *old = (vkb_swapchain *)(uintptr_t)sc->info.oldSwapchain;
    VkImage previous = old ? old->images[0].image : VK_NULL_HANDLE;
    result = swapchain_call((VkDevice)sc->dev, UAVF_WSI_IMAGES, extent, previous,
        VK_NULL_HANDLE, VK_NULL_HANDLE, VK_NULL_HANDLE, 0, NULL, images, info);
    if (result == VK_SUCCESS)
        for (uint32_t i = 0; i < sc->count; ++i) sc->images[i].image = images[i];
    else
        VKB_WARN("vkb_avf_wsi_create server returned %d", result);
    return result;
}

static uint64_t monotonic_ns(void)
{
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (uint64_t)now.tv_sec * 1000000000u + (uint64_t)now.tv_nsec;
}

VkResult vkb_avf_wsi_acquire(vkb_swapchain *sc, uint64_t timeout, VkSemaphore semaphore,
                             VkFence fence, uint32_t *index)
{
    uint64_t start = monotonic_ns();
    VkResult extent = avf_window_extent(sc);
    if (extent != VK_SUCCESS) return extent;
    if (fence) vkb_sm_fence_unknown(sc->dev, fence);
    for (;;) {
        uint32_t wait_ms = 0;
        if (timeout) {
            uint64_t elapsed = monotonic_ns() - start;
            if (elapsed >= timeout) return VK_TIMEOUT;
            uint64_t rem_ms = (timeout - elapsed + 999999ULL) / 1000000ULL;
            wait_ms = rem_ms > 50u ? 50u : (uint32_t)rem_ms;
        }
        VkImage image = VK_NULL_HANDLE;
        VkResult result = swapchain_call_ex((VkDevice)sc->dev, UAVF_WSI_ACQUIRE, sc->info.imageExtent,
            sc->images[0].image, VK_NULL_HANDLE, semaphore, fence, 0, NULL, &image, NULL, wait_ms, 0);
        if (result != VK_NOT_READY) {
            if (result != VK_SUCCESS) return result;
            for (uint32_t i = 0; i < sc->count; ++i) {
                if (sc->images[i].image != image) continue;
                if (sc->images[i].acquired) return VK_ERROR_DEVICE_LOST;
                sc->images[i].acquired = 1;
                *index = i;
                return VK_SUCCESS;
            }
            return VK_ERROR_DEVICE_LOST;
        }
        if (!timeout) return VK_NOT_READY;
        uint64_t elapsed = monotonic_ns() - start;
        if (elapsed >= timeout) return VK_TIMEOUT;
        VkResult check = avf_window_extent(sc);
        if (check != VK_SUCCESS) return check;
    }
}

VkResult vkb_avf_wsi_present(vkb_swapchain *sc, VkQueue queue, uint32_t index,
                             uint32_t wait_count, const VkSemaphore *waits)
{
    if (index >= sc->count || !sc->images[index].acquired)
        return VK_ERROR_OUT_OF_DATE_KHR;
    VkResult result = swapchain_call_ex((VkDevice)sc->dev, UAVF_WSI_PRESENT, (VkExtent2D){0},
        sc->images[index].image, queue, VK_NULL_HANDLE, VK_NULL_HANDLE, wait_count, waits, NULL, NULL, 0, 1);
    if (result == VK_SUCCESS) sc->images[index].acquired = 0;
    return result;
}

void vkb_avf_wsi_destroy(vkb_swapchain *sc)
{
    VkResult result = swapchain_call((VkDevice)sc->dev, UAVF_WSI_RETIRE, (VkExtent2D){0}, sc->images[0].image,
        VK_NULL_HANDLE, VK_NULL_HANDLE, VK_NULL_HANDLE, 0, NULL, NULL, NULL);
    if (result != VK_SUCCESS) VKB_WARN("AVF swapchain retirement returned %d", result);
}
