#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Stage the experimental mapped-memory transport in a fresh MaliBridge v0.5.7 tree."""

import argparse
import re
import shutil
import subprocess
import sys
from pathlib import Path


def patch_avf_wsi(replace) -> None:
    replace("client/wsi.h", "VKB_SURF_XCB, VKB_SURF_HEADLESS",
            "VKB_SURF_XCB, VKB_SURF_HEADLESS, VKB_SURF_AVF, VKB_SURF_AVF_XCB")
    replace("client/wsi.h", "typedef struct vkb_swapchain vkb_swapchain;", """typedef struct vkb_swapchain vkb_swapchain;
int vkb_avf_is_surface(const vkb_surface *surface);
VkResult vkb_avf_wsi_create(vkb_swapchain *sc, const VkSwapchainCreateInfoKHR *info);
VkResult vkb_avf_wsi_acquire(vkb_swapchain *sc, uint64_t timeout, VkSemaphore semaphore,
                             VkFence fence, uint32_t *index);
VkResult vkb_avf_wsi_present(vkb_swapchain *sc, VkQueue queue, uint32_t index,
                             uint32_t wait_count, const VkSemaphore *waits);
void vkb_avf_wsi_destroy(vkb_swapchain *sc);""")
    wsi = "client/wsi.c"
    replace(wsi, '#include "wsi.h"', '#include "wsi.h"\n#include "uavf_wsi_wire.h"')
    replace(wsi, "VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkCreateXcbSurfaceKHR(", """static enum vkb_surface_kind x11_surface_kind(void)
{
    const char *output = getenv("VKBRIDGE_AVF_X11_OUTPUT");
    if (!output || strcmp(output, "1")) return VKB_SURF_XCB;
    const char *comm = getenv("VKBRIDGE_AVF_X11_OUTPUT_COMM");
    if (!comm || !comm[0]) return VKB_SURF_AVF_XCB;
    FILE *f = fopen("/proc/self/cmdline", "r");
    if (!f) return VKB_SURF_XCB;
    char cmd[256] = {0};
    size_t n = fread(cmd, 1, sizeof cmd - 1, f);
    fclose(f);
    if (!n) return VKB_SURF_XCB;
    cmd[n] = 0;
    const char *base = strrchr(cmd, '/');
    base = base ? base + 1 : cmd;
    return strcmp(base, comm) == 0 ? VKB_SURF_AVF_XCB : VKB_SURF_XCB;
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkCreateXcbSurfaceKHR(""")
    for connection in ("pCreateInfo->connection", "conn"):
        binding = f"\n    if (r == VK_SUCCESS) {{\n        s->xcb_conn = {connection};"
        replace(wsi, "new_surface(VKB_SURF_XCB, pSurface, &s);" + binding,
                "new_surface(x11_surface_kind(), pSurface, &s);" + binding)
    replace(wsi, "    case VKB_SURF_XCB: return vkb_xcb_surface_extent(s, e);", """    case VKB_SURF_AVF_XCB:
    case VKB_SURF_XCB: return vkb_xcb_surface_extent(s, e);""")
    replace(wsi, "    return new_surface(VKB_SURF_HEADLESS, pSurface, &s);", """    const char *avf = getenv("VKBRIDGE_AVF_WSI");
    return new_surface(avf && !strcmp(avf, "1") ? VKB_SURF_AVF : VKB_SURF_HEADLESS, pSurface, &s);""")
    replace(wsi, "    c->supportedUsageFlags = supported_usage(physicalDevice);", """    c->supportedUsageFlags = supported_usage(physicalDevice);
    if (vkb_avf_is_surface(s)) {
        c->minImageCount = c->maxImageCount = UAVF_WSI_IMAGE_COUNT;
        if (s->kind == VKB_SURF_AVF_XCB) {
            if (c->currentExtent.width > UAVF_WSI_MAX_WIDTH || c->currentExtent.height > UAVF_WSI_MAX_HEIGHT)
                return VK_ERROR_SURFACE_LOST_KHR;
        } else {
            c->maxImageExtent = (VkExtent2D){UAVF_WSI_MAX_WIDTH, UAVF_WSI_MAX_HEIGHT};
        }
        c->supportedCompositeAlpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
        c->supportedUsageFlags = UAVF_WSI_RENDER_USAGE;
    }""")
    replace(wsi, """    (void)surface;
    if (!pFormats) {""", """    if (vkb_avf_is_surface(surf(surface))) {
        const VkFormat available[] = {VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_B8G8R8A8_UNORM};
        uint32_t total = surf(surface)->kind == VKB_SURF_AVF_XCB ? 2 : 1;
        if (!pFormats) { *pCount = total; return VK_SUCCESS; }
        uint32_t written = *pCount < total ? *pCount : total;
        for (uint32_t i = 0; i < written; ++i)
            pFormats[i] = (VkSurfaceFormatKHR){available[i], VK_COLOR_SPACE_SRGB_NONLINEAR_KHR};
        *pCount = written;
        return written == total ? VK_SUCCESS : VK_INCOMPLETE;
    }
    if (!pFormats) {""")
    replace(wsi, """    (void)pInfo;
    if (!pFormats) {""", """    if (vkb_avf_is_surface(surf(pInfo->surface))) {
        VkSurfaceFormatKHR formats[2];
        VkResult result = vkb_ep_vkGetPhysicalDeviceSurfaceFormatsKHR(physicalDevice, pInfo->surface,
                                                                      pCount, pFormats ? formats : NULL);
        if (pFormats && result >= 0)
            for (uint32_t i = 0; i < *pCount; ++i) pFormats[i].surfaceFormat = formats[i];
        return result;
    }
    if (!pFormats) {""")
    replace(wsi, """    (void)surface;
    uint32_t total = 3;""", """    uint32_t total = vkb_avf_is_surface(surf(surface)) ? 1 : 3;""")
    replace(wsi, "    for (uint32_t i = 0; i < sc->count; i++) destroy_image(sc, &sc->images[i]);",
            """    if (!vkb_avf_is_surface(sc->surface))
        for (uint32_t i = 0; i < sc->count; i++) destroy_image(sc, &sc->images[i]);""")
    replace(wsi, "    if (pCreateInfo->oldSwapchain) {",
            """    if (vkb_avf_is_surface(s) && pCreateInfo->imageSharingMode != VK_SHARING_MODE_EXCLUSIVE)
        return VK_ERROR_INITIALIZATION_FAILED;
    if (pCreateInfo->oldSwapchain) {""")
    replace(wsi, "    case VKB_SURF_WAYLAND:\n        sc->backend = &vkb_wsi_wayland_backend;",
            """    case VKB_SURF_AVF_XCB:
    case VKB_SURF_AVF:
        r = vkb_avf_wsi_create(sc, pCreateInfo);
        break;
    case VKB_SURF_WAYLAND:
        sc->backend = &vkb_wsi_wayland_backend;""")
    replace(wsi, "    late_stop(sc); /* a late copy present", """    if (vkb_avf_is_surface(sc->surface)) {
        vkb_avf_wsi_destroy(sc);
        swapchain_free(sc);
        return;
    }
    late_stop(sc); /* a late copy present""")
    replace(wsi, "    if (sc->status != VK_SUCCESS) return sc->status;\n    uint64_t deadline",
            """    if (sc->status != VK_SUCCESS) return sc->status;
    if (vkb_avf_is_surface(sc->surface)) return vkb_avf_wsi_acquire(sc, timeout, semaphore, fence, pImageIndex);
    uint64_t deadline""")
    replace(wsi, "        if (r >= 0 && sc->backend->present_async",
            """        if (vkb_avf_is_surface(sc->surface)) {
            if (r == VK_SUCCESS && pPresentInfo->swapchainCount != 1)
                r = VK_ERROR_FEATURE_NOT_PRESENT;
            if (r == VK_SUCCESS) r = vkb_avf_wsi_present(sc, queue, index, nwait, pPresentInfo->pWaitSemaphores);
            goto done;
        }
        if (r >= 0 && sc->backend->present_async""")


def patch_avf_layouts(output: Path) -> None:
    path = output / "common/gen/vkb_gen_structs.c"
    source = path.read_text(encoding="utf-8")
    declaration = "#ifndef VKB_CLIENT\nVkImageLayout vkb_avf_wsi_layout(VkImageLayout);\n#endif\n"
    source = source.replace('#include "vkb_gen.h"', '#include "vkb_gen.h"\n' + declaration, 1)
    for name, fields in (
        ("VkImageMemoryBarrier", ("oldLayout", "newLayout")),
        ("VkImageMemoryBarrier2", ("oldLayout", "newLayout")),
        ("VkAttachmentDescription2", ("initialLayout", "finalLayout")),
        ("VkRenderingAttachmentInfo", ("imageLayout", "resolveImageLayout")),
    ):
        pattern = rf"(void vkb_dec_{name}\([^\n]+\)\n{{[\s\S]+?)(\n}})"
        mapping = "\n#ifndef VKB_CLIENT\n" + "".join(
            f"    if (!d->err) s->{field} = vkb_avf_wsi_layout(s->{field});\n" for field in fields
        ) + "#endif"
        source, changed = re.subn(pattern, lambda match: match[1] + mapping + match[2], source)
        if changed != 1:
            raise SystemExit(f"No unique layout decoder for {name}")
    anchor = "    vkb_decfix_VkRenderPassCreateInfo(d, s);"
    source = source.replace(anchor, anchor + """
#ifndef VKB_CLIENT
    if (!d->err && s->pAttachments) {
        VkAttachmentDescription *copy = vkb_dec_alloc(d, (size_t)s->attachmentCount * sizeof(*copy));
        if (!copy) { d->err = 1; return; }
        memcpy(copy, s->pAttachments, (size_t)s->attachmentCount * sizeof(*copy));
        for (uint32_t i = 0; i < s->attachmentCount; ++i) {
            copy[i].initialLayout = vkb_avf_wsi_layout(copy[i].initialLayout);
            copy[i].finalLayout = vkb_avf_wsi_layout(copy[i].finalLayout);
        }
        s->pAttachments = copy;
    }
#endif""", 1)
    path.write_text(source, encoding="utf-8", newline="\n")


def prepare_pixel_probe(output: Path, presentation: bool = False) -> Path:
    source = (output / "tests/smoke.c").read_text(encoding="utf-8")
    begin = source.index("    test_memory();\n")
    end = source.index("    vkDestroyDevice(dev, NULL);", begin)
    source = source[:begin] + "    test_draw(0);\n\n" + source[end:]
    source = source.replace('dlopen("libvulkan.so.1", RTLD_NOW)',
                            'dlopen("/lib/libvulkan_droidbridge.so", RTLD_NOW)')
    source = source.replace('dlsym(lib, "vkGetInstanceProcAddr")',
                            'dlsym(lib, "vk_icdGetInstanceProcAddr")')
    if presentation:
        source = source.replace("static int has_mdi;", """static int has_mdi;
static VkResult (*present)(VkDevice, uint32_t, uint32_t, VkImage *);""")
        start = source.index("    const uint32_t w = 128, h = 96;\n")
        stop = source.index("    VkImageViewCreateInfo vci", start)
        source = source[:start] + """    const uint32_t w = 1920, h = 1200;
    VkFormat fmt = VK_FORMAT_R8G8B8A8_UNORM;
    VkImage img = VK_NULL_HANDLE;
    VkResult result = present(dev, w, h, &img);
    if (result != VK_SUCCESS) {
        char error[80];
        snprintf(error, sizeof(error), "AHB import: %d", result);
        check(0, name, error);
        return;
    }
""" + source[stop:]
        start = source.index("static void test_draw(int indirect)")
        split = source.index("static void test_timeline", start)
        draw = source[start:split]
        draw = draw.replace("VK_IMAGE_LAYOUT_UNDEFINED,\n                                   VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL",
                            "VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,\n                                   VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL")
        acquire = """    VkImageMemoryBarrier ownership = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
        .dstAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
        .oldLayout = VK_IMAGE_LAYOUT_UNDEFINED, .newLayout = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
        .srcQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT, .dstQueueFamilyIndex = qfam,
        .image = img, .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1},
    };
    vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
                         0, 0, NULL, 0, NULL, 1, &ownership);
"""
        draw = draw.replace("""    VkImageView view;
    vkCreateImageView(dev, &vci, NULL, &view);""", "")
        draw = draw.replace("""    VkFramebufferCreateInfo fci = {VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO, NULL, 0, rp, 1, &view, w, h, 1};
    VkFramebuffer fb;
    vkCreateFramebuffer(dev, &fci, NULL, &fb);""", "")
        draw = draw.replace("    VkCommandBuffer cb = begin();\n", """    struct {
        VkImage image;
        VkImageView view;
        VkFramebuffer framebuffer;
    } slots[3] = {0};
    VkImage first = img;
    unsigned frames = 0;
    for (unsigned frame = 0; frame < 90; ++frame) {
        if (frame) {
            for (unsigned retry = 0; retry < 3000; ++retry) {
                result = present(dev, w, h, &img);
                if (result != VK_NOT_READY) break;
                struct timespec delay = {.tv_nsec = 1000000};
                nanosleep(&delay, NULL);
            }
            if (result != VK_SUCCESS) break;
        }
        unsigned slot = 0;
        while (slot < 3 && slots[slot].image && slots[slot].image != img) ++slot;
        if (slot == 3) break;
        int reused = slots[slot].image != VK_NULL_HANDLE;
        if (!reused) {
            vci.image = img;
            result = vkCreateImageView(dev, &vci, NULL, &slots[slot].view);
            if (result != VK_SUCCESS) break;
            VkFramebufferCreateInfo fci = {VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO, NULL, 0, rp,
                                           1, &slots[slot].view, w, h, 1};
            result = vkCreateFramebuffer(dev, &fci, NULL, &slots[slot].framebuffer);
            if (result != VK_SUCCESS) break;
            slots[slot].image = img;
        }
        VkFramebuffer fb = slots[slot].framebuffer;
        VkCommandBuffer cb = begin();
""" + acquire.replace(".oldLayout = VK_IMAGE_LAYOUT_UNDEFINED,",
                      ".oldLayout = reused ? VK_IMAGE_LAYOUT_GENERAL : VK_IMAGE_LAYOUT_UNDEFINED,"))
        draw = draw.replace("float color[4] = {0.0f, 1.0f, 0.0f, 1.0f};",
                            "float color[4] = {frame % 2 == 0, frame % 2 != 0, 0.0f, 1.0f};")
        draw = draw[:draw.index("    if (indirect == 1) {")] + """    vkCmdDraw(cb, 3, 1, 0, 0);
    vkCmdEndRenderPass(cb);
    ownership.srcAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
    ownership.dstAccessMask = 0;
    ownership.oldLayout = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
    ownership.newLayout = VK_IMAGE_LAYOUT_GENERAL;
    ownership.srcQueueFamilyIndex = qfam;
    ownership.dstQueueFamilyIndex = VK_QUEUE_FAMILY_FOREIGN_EXT;
    vkCmdPipelineBarrier(cb, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                         0, 0, NULL, 0, NULL, 1, &ownership);
        result = vkEndCommandBuffer(cb);
        if (result != VK_SUCCESS) break;
        VkSubmitInfo submission = {VK_STRUCTURE_TYPE_SUBMIT_INFO, NULL, 0, NULL, NULL, 1, &cb};
        result = vkQueueSubmit(queue, 1, &submission, VK_NULL_HANDLE);
        if (result != VK_SUCCESS) break;
        result = present(dev, 0, 0, &img);
        if (result != VK_SUCCESS) break;
        ++frames;
    }
    VkResult idle = vkQueueWaitIdle(queue);
    destroy_pool(dev, pool, NULL);
    for (unsigned i = 0; i < 3; ++i) {
        if (slots[i].framebuffer) destroy_framebuffer(dev, slots[i].framebuffer, NULL);
        if (slots[i].view) destroy_view(dev, slots[i].view, NULL);
    }
    destroy_pipeline(dev, pipe, NULL);
    destroy_shader(dev, st[0].module, NULL);
    destroy_shader(dev, st[1].module, NULL);
    destroy_layout(dev, pl, NULL);
    destroy_pass(dev, rp, NULL);
    char status[100];
    snprintf(status, sizeof(status), "AHB queued %u/90, last result %d, idle %d, first image %p",
             frames, result, idle, (void *)first);
    check(frames == 90 && idle == VK_SUCCESS, name, status);
    if (frames) sleep(5);
    result = present(dev, 0, 0, NULL);
    check(result == VK_SUCCESS, "retire AHB", result == VK_SUCCESS ? "all release fences signaled" : "retire failed");
}

"""
        source = source[:start] + draw + source[split:]
        source = source.replace("#include <time.h>", "#include <time.h>\n#include <unistd.h>")
        source = source.replace("static int has_mdi;", """static int has_mdi;
static PFN_vkDestroyFramebuffer destroy_framebuffer;
static PFN_vkDestroyImageView destroy_view;
static PFN_vkDestroyCommandPool destroy_pool;
static PFN_vkDestroyPipeline destroy_pipeline;
static PFN_vkDestroyShaderModule destroy_shader;
static PFN_vkDestroyPipelineLayout destroy_layout;
static PFN_vkDestroyRenderPass destroy_pass;""")
        source = source.replace("    test_draw(0);", """    destroy_framebuffer = (PFN_vkDestroyFramebuffer)vkGetDeviceProcAddr(dev, "vkDestroyFramebuffer");
    destroy_view = (PFN_vkDestroyImageView)vkGetDeviceProcAddr(dev, "vkDestroyImageView");
    destroy_pool = (PFN_vkDestroyCommandPool)vkGetDeviceProcAddr(dev, "vkDestroyCommandPool");
    destroy_pipeline = (PFN_vkDestroyPipeline)vkGetDeviceProcAddr(dev, "vkDestroyPipeline");
    destroy_shader = (PFN_vkDestroyShaderModule)vkGetDeviceProcAddr(dev, "vkDestroyShaderModule");
    destroy_layout = (PFN_vkDestroyPipelineLayout)vkGetDeviceProcAddr(dev, "vkDestroyPipelineLayout");
    destroy_pass = (PFN_vkDestroyRenderPass)vkGetDeviceProcAddr(dev, "vkDestroyRenderPass");
    if (!destroy_framebuffer || !destroy_view || !destroy_pool || !destroy_pipeline ||
        !destroy_shader || !destroy_layout || !destroy_pass) return 2;
    test_draw(0);""")
        source = source.replace('    gipa = (PFN_vkGetInstanceProcAddr)dlsym(lib, "vk_icdGetInstanceProcAddr");',
                                """    present = dlsym(lib, "uavf_avf_present");
    if (!present) return 2;
    gipa = (PFN_vkGetInstanceProcAddr)dlsym(lib, "vk_icdGetInstanceProcAddr");""")
    path = output / "tests/uavf-avf-pixel-probe.c"
    path.write_text(source, encoding="utf-8", newline="\n")
    return path


def stage(source: Path, output: Path, ahb_import: Path | None = None) -> None:
    protocol = source / "common/gen/vkb_gen.h"
    if "#define VKB_PROTOCOL_HASH 0x339e552905c4871cULL" not in protocol.read_text(encoding="utf-8"):
        raise SystemExit("Expected the Vulkan protocol from MaliBridge v0.5.7")
    shutil.copytree(source, output, ignore=shutil.ignore_patterns(".git", "__pycache__"))

    def replace(path: str, before: str, after: str) -> None:
        target = output / path
        text = target.read_text(encoding="utf-8")
        if text.count(before) != 1:
            raise SystemExit(f"Unexpected MaliBridge source in {path}")
        target.write_text(text.replace(before, after), encoding="utf-8", newline="\n")

    replace("codegen/gen_vkbridge.py", "'vkbHitch', 'vkbLatency']", "'vkbHitch', 'vkbLatency', 'vkbAvfMemoryCopy']")
    replace("codegen/gen_vkbridge.py", "def is_pod(t):", """UAVF_RES_TYPES = {'VkBuffer', 'VkImage', 'VkImageView', 'VkSampler', 'VkFramebuffer'}
UAVF_ASYNC_CREATES = {
    'vkCreateBuffer': ('0xB101000000000000ULL', 'pBuffer', 'uavf_buf_ci_async_ok(pCreateInfo)'),
    'vkCreateImage': ('0xB102000000000000ULL', 'pImage', 'uavf_img_ci_async_ok(pCreateInfo)'),
    'vkCreateImageView': ('0xB103000000000000ULL', 'pView', '1'),
    'vkCreateSampler': ('0xB104000000000000ULL', 'pSampler', '1'),
    'vkCreateFramebuffer': ('0xB105000000000000ULL', 'pFramebuffer', '1'),
}
UAVF_DESTROYS = {
    'vkDestroyBuffer': 'buffer',
    'vkDestroyImage': 'image',
    'vkDestroyImageView': 'imageView',
    'vkDestroySampler': 'sampler',
    'vkDestroyFramebuffer': 'framebuffer',
}
res_cache = {}
def has_res(t):
    t = reg.canon(t)
    if t in res_cache:
        return res_cache[t]
    if t not in reg.structs or reg.types[t][0] == 'union':
        return False
    res_cache[t] = False
    found = False
    for m in reg.struct_members[t]:
        if m.ptr:
            continue
        mt = reg.canon(m.type)
        if mt in UAVF_RES_TYPES or (is_struct(mt) and has_res(mt)):
            found = True
    res_cache[t] = found
    return found

def is_pod(t):""")
    replace("codegen/gen_vkbridge.py", """    elif is_struct(t) and not is_pod(t):
        w(f'{ctype} *a_ = ({ctype} *)vkb_dec_alloc(d, (size_t)n_ * sizeof({ctype}));')
        w(f'for (uint32_t i_ = 0; a_ && i_ < n_; i_++) vkb_dec_{t}(d, &a_[i_]);')
        w(f'{dst} = a_;')
    else:
        w(f'{dst} = ({"const " if m.const else ""}{ctype} *)vkb_dec_raw_view(d, (size_t)n_ * sizeof({ctype}));')""", """    elif is_struct(t) and not is_pod(t):
        w(f'{ctype} *a_ = ({ctype} *)vkb_dec_alloc(d, (size_t)n_ * sizeof({ctype}));')
        w(f'for (uint32_t i_ = 0; a_ && i_ < n_; i_++) vkb_dec_{t}(d, &a_[i_]);')
        w(f'{dst} = a_;')
    elif t in UAVF_RES_TYPES:
        w('#ifndef VKB_CLIENT')
        w(f'const {ctype} *raw_ = (const {ctype} *)vkb_dec_raw_view(d, (size_t)n_ * sizeof({ctype}));')
        w(f'{ctype} *a_ = ({ctype} *)raw_;')
        w('int need_ = 0;')
        w('for (uint32_t i_ = 0; raw_ && i_ < n_; i_++) if (uavf_res_is_tagged((uint64_t)raw_[i_])) { need_ = 1; break; }')
        w('if (need_) {')
        w(f'a_ = ({ctype} *)vkb_dec_alloc(d, (size_t)n_ * sizeof({ctype}));')
        w(f'for (uint32_t i_ = 0; a_ && i_ < n_; i_++) a_[i_] = ({ctype})uavf_res_lookup((uint64_t)raw_[i_]);')
        w('}')
        w(f'{dst} = a_;')
        w('#else')
        w(f'{dst} = ({"const " if m.const else ""}{ctype} *)vkb_dec_raw_view(d, (size_t)n_ * sizeof({ctype}));')
        w('#endif')
    elif is_struct(t) and is_pod(t) and has_res(t):
        w('#ifndef VKB_CLIENT')
        w(f'const {ctype} *raw_ = (const {ctype} *)vkb_dec_raw_view(d, (size_t)n_ * sizeof({ctype}));')
        w(f'{ctype} *a_ = raw_ && uavf_res_any_named() ? ({ctype} *)vkb_dec_alloc(d, (size_t)n_ * sizeof({ctype})) : ({ctype} *)raw_;')
        w(f'if (raw_ && a_ && a_ != raw_) {{ memcpy(a_, raw_, (size_t)n_ * sizeof({ctype})); for (uint32_t i_ = 0; i_ < n_; i_++) uavf_fix_{t}(&a_[i_]); }}')
        w(f'{dst} = a_;')
        w('#else')
        w(f'{dst} = ({"const " if m.const else ""}{ctype} *)vkb_dec_raw_view(d, (size_t)n_ * sizeof({ctype}));')
        w('#endif')
    else:
        w(f'{dst} = ({"const " if m.const else ""}{ctype} *)vkb_dec_raw_view(d, (size_t)n_ * sizeof({ctype}));')""")
    replace("codegen/gen_vkbridge.py", "proto = W()", """proto = W()
proto('#ifndef VKB_CLIENT')
for s in STRUCTS:
    if has_res(s):
        proto(f'void uavf_fix_{s}({s} *s);')
proto('#endif')
sw('#ifndef VKB_CLIENT')
for s in STRUCTS:
    if not has_res(s):
        continue
    sw(f'void uavf_fix_{s}({s} *s)')
    sw('{')
    for m in reg.struct_members[s]:
        if m.ptr:
            continue
        mt = reg.canon(m.type)
        if mt in UAVF_RES_TYPES:
            if m.fixed:
                sw(f'for (size_t i_ = 0; i_ < sizeof(s->{m.name}) / sizeof(s->{m.name}[0]); i_++) s->{m.name}[i_] = ({m.type})uavf_res_lookup((uint64_t)s->{m.name}[i_]);')
            else:
                sw(f's->{m.name} = ({m.type})uavf_res_lookup((uint64_t)s->{m.name});')
        elif is_struct(mt) and has_res(mt):
            if m.fixed:
                sw(f'for (size_t i_ = 0; i_ < sizeof(s->{m.name}) / sizeof(s->{m.name}[0]); i_++) uavf_fix_{mt}(&s->{m.name}[i_]);')
            else:
                sw(f'uavf_fix_{mt}(&s->{m.name});')
    sw('}')
sw('#endif')""")
    replace("codegen/gen_vkbridge.py", "    sw(f'vkb_decfix_{s}(d, s);')", """    sw(f'vkb_decfix_{s}(d, s);')
    if has_res(s):
        sw('#ifndef VKB_CLIENT')
        sw(f'if (!d->err) uavf_fix_{s}(s);')
        sw('#endif')""")
    replace("codegen/gen_vkbridge.py", "    outs = []\n    for p in params:", """    outs = []
    if c in UAVF_ASYNC_CREATES:
        u_tag, u_out, u_cond = UAVF_ASYNC_CREATES[c]
        u_type = next(pp.type for pp in params if pp.name == u_out)
        cw(f'int uavf_async_ = vkb_avf_copy_enabled() && vkb_async_results() && {u_out} && ({u_cond});')
        cw(f'if ({u_out}) {{')
        cw('if (uavf_async_) {')
        cw('static uint64_t uavf_seq_;')
        cw(f'*{u_out} = ({u_type})({u_tag} | __atomic_add_fetch(&uavf_seq_, 1, __ATOMIC_RELAXED));')
        cw('} else {')
        cw(f'*{u_out} = VK_NULL_HANDLE;')
        cw('}')
        cw('}')
    for p in params:""")
    replace("codegen/gen_vkbridge.py", """    else:
        cw('if (!vkb_call_exec(&call_)) {')""", """    else:
        if c in UAVF_ASYNC_CREATES:
            cw(f'if (uavf_async_) return vkb_call_exec_async(&call_) ? VK_SUCCESS : vkb_device_lost("{c}");')
        cw('if (!vkb_call_exec(&call_)) {')""")
    replace("codegen/gen_vkbridge.py", """                if is_pod(t):
                    vw(f'vkb_dec_raw_into(d, &{p.name}, sizeof({p.name}));')
                else:
                    vw(f'vkb_dec_{t}(d, &{p.name});')
            else:
                vw(f'{p.type} {p.name};')
                vw(f'vkb_dec_bytes(d, &{p.name}, sizeof({p.name}));')""", """                if is_pod(t):
                    vw(f'vkb_dec_raw_into(d, &{p.name}, sizeof({p.name}));')
                    if has_res(t):
                        vw(f'if (!d->err) uavf_fix_{t}(&{p.name});')
                else:
                    vw(f'vkb_dec_{t}(d, &{p.name});')
            else:
                vw(f'{p.type} {p.name};')
                vw(f'vkb_dec_bytes(d, &{p.name}, sizeof({p.name}));')
                if t in UAVF_RES_TYPES:
                    if UAVF_DESTROYS.get(c) == p.name:
                        vw(f'{p.name} = ({p.type})uavf_res_take(c->table, (uint64_t){p.name});')
                    else:
                        vw(f'{p.name} = ({p.type})uavf_res_lookup((uint64_t){p.name});')""")
    replace("codegen/gen_vkbridge.py", """    if ret != 'void':
        vw(f'{ret} r_ = {fn}({", ".join(call_args)});')
        if c in SERVER_NOTE_AFTER:
            vw(SERVER_NOTE_AFTER[c])""", """    if ret != 'void':
        if c in UAVF_ASYNC_CREATES:
            _, u_out, _ = UAVF_ASYNC_CREATES[c]
            vw(f'uint64_t uavf_cid_ = {u_out} ? (uint64_t)*{u_out} : 0;')
            vw(f'if (uavf_res_is_tagged(uavf_cid_)) *{u_out} = VK_NULL_HANDLE;')
        vw(f'{ret} r_ = {fn}({", ".join(call_args)});')
        if c in SERVER_NOTE_AFTER:
            vw(SERVER_NOTE_AFTER[c])
        if c in UAVF_ASYNC_CREATES:
            _, u_out, _ = UAVF_ASYNC_CREATES[c]
            vw(f'if (uavf_res_is_tagged(uavf_cid_)) uavf_res_put(c->table, uavf_cid_, r_ == VK_SUCCESS && {u_out} ? (uint64_t)*{u_out} : 0);')""")
    replace("common/vkb_wire.h", "void vkb_close_fd(int fd);", """void vkb_close_fd(int fd);
#define UAVF_RES_TAG_BASE 0xB100000000000000ULL
#define UAVF_RES_TAG_MASK 0xFF00000000000000ULL
static inline int uavf_res_is_tagged(uint64_t h)
{
    return (h & UAVF_RES_TAG_MASK) == UAVF_RES_TAG_BASE;
}
#ifndef VKB_CLIENT
struct vkb_srv_table;
int uavf_res_any_named(void);
uint64_t uavf_res_lookup(uint64_t h);
void uavf_res_put(struct vkb_srv_table *t, uint64_t id, uint64_t real_h);
uint64_t uavf_res_take(struct vkb_srv_table *t, uint64_t id);
void uavf_res_destroy_table(struct vkb_srv_table *t);
#endif""")
    replace("server/server_dsmap.c", "                buf[j].buffer = (VkBuffer)(uintptr_t)vkb_dec_u64(d);",
            "                buf[j].buffer = (VkBuffer)uavf_res_lookup(vkb_dec_u64(d));")
    replace("server/server_dsmap.c", "                img[j].sampler = has_sampler ? (VkSampler)(uintptr_t)vkb_dec_u64(d) : VK_NULL_HANDLE;",
            "                img[j].sampler = has_sampler ? (VkSampler)uavf_res_lookup(vkb_dec_u64(d)) : VK_NULL_HANDLE;")
    replace("server/server_dsmap.c", "                    img[j].imageView = (VkImageView)(uintptr_t)vkb_dec_u64(d);",
            "                    img[j].imageView = (VkImageView)uavf_res_lookup(vkb_dec_u64(d));")
    replace("server/server_bvmap.c", """    for (uint32_t i = 0; t && i < t->count; i++) {
        const VkDescriptorUpdateTemplateEntry *e = &t->entries[i];
        for (uint32_t j = 0; j < e->descriptorCount; j++) fix(m, where, (VkBufferView *)((uint8_t *)data + e->offset + (size_t)j * e->stride));
    }""", """    for (uint32_t i = 0; t && i < t->count; i++) {
        const VkDescriptorUpdateTemplateEntry *e = &t->entries[i];
        VkDescriptorType ty = e->descriptorType;
        for (uint32_t j = 0; j < e->descriptorCount; j++) {
            uint8_t *ptr = (uint8_t *)data + e->offset + (size_t)j * e->stride;
            if (texel_type(ty)) {
                fix(m, where, (VkBufferView *)ptr);
            } else if (vkb_desc_has_buffer(ty)) {
                VkDescriptorBufferInfo *bi = (VkDescriptorBufferInfo *)ptr;
                bi->buffer = (VkBuffer)uavf_res_lookup((uint64_t)bi->buffer);
            } else if (vkb_desc_has_image(ty)) {
                VkDescriptorImageInfo *ii = (VkDescriptorImageInfo *)ptr;
                if (ty == VK_DESCRIPTOR_TYPE_SAMPLER || ty == VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    ii->sampler = (VkSampler)uavf_res_lookup((uint64_t)ii->sampler);
                if (ty != VK_DESCRIPTOR_TYPE_SAMPLER)
                    ii->imageView = (VkImageView)uavf_res_lookup((uint64_t)ii->imageView);
            }
        }
    }""")
    replace("server/server_bvmap.c", "    if (any_named(m)) fix_template_data(m, \"vkUpdateDescriptorSetWithTemplate\", tmpl, data);",
            "    if (any_named(m) || uavf_res_any_named()) fix_template_data(m, \"vkUpdateDescriptorSetWithTemplate\", tmpl, data);")
    replace("server/server_bvmap.c", "    if (any_named(m)) fix_template_data(m, \"vkCmdPushDescriptorSetWithTemplate\", tmpl, data);",
            "    if (any_named(m) || uavf_res_any_named()) fix_template_data(m, \"vkCmdPushDescriptorSetWithTemplate\", tmpl, data);")
    replace("server/server_bvmap.c", """    for (uint32_t i = 0; i < ci->descriptorUpdateEntryCount; i++) k += texel_type(ci->pDescriptorUpdateEntries[i].descriptorType);""",
            """    for (uint32_t i = 0; i < ci->descriptorUpdateEntryCount; i++) {
        VkDescriptorType ty = ci->pDescriptorUpdateEntries[i].descriptorType;
        k += texel_type(ty) || vkb_desc_has_buffer(ty) || vkb_desc_has_image(ty);
    }""")
    replace("server/server_bvmap.c", """    for (uint32_t i = 0; i < ci->descriptorUpdateEntryCount; i++)
        if (texel_type(ci->pDescriptorUpdateEntries[i].descriptorType)) t->entries[t->count++] = ci->pDescriptorUpdateEntries[i];""",
            """    for (uint32_t i = 0; i < ci->descriptorUpdateEntryCount; i++) {
        VkDescriptorType ty = ci->pDescriptorUpdateEntries[i].descriptorType;
        if (texel_type(ty) || vkb_desc_has_buffer(ty) || vkb_desc_has_image(ty)) t->entries[t->count++] = ci->pDescriptorUpdateEntries[i];
    }""")
    replace("common/vkb_proto.h", "#define VKB_ALLOC_PLAIN 0u", """#define VKB_ALLOC_PLAIN 0u
#define VKB_ALLOC_AVF_COPY 3u
#define VKB_AVF_COPY_LIMIT (4u * 1024u * 1024u)""")
    replace("client/vkb_client.h", "int vkb_call_exec_async(vkb_call *c);",
            "int vkb_call_exec_async(vkb_call *c);\nvoid vkb_async_flush_now(void);")
    replace("client/vkb_client.h", "typedef struct vkb_memory {", """static inline int uavf_buf_ci_async_ok(const VkBufferCreateInfo *ci)
{
    return ci && !ci->pNext && !(ci->flags & VK_BUFFER_CREATE_SPARSE_BINDING_BIT);
}

static inline int uavf_img_ci_async_ok(const VkImageCreateInfo *ci)
{
    if (!ci || ci->tiling != VK_IMAGE_TILING_OPTIMAL ||
        (ci->flags & (VK_IMAGE_CREATE_SPARSE_BINDING_BIT | VK_IMAGE_CREATE_DISJOINT_BIT)))
        return 0;
    for (const VkBaseInStructure *b = ci->pNext; b; b = b->pNext) {
        if (b->sType == VK_STRUCTURE_TYPE_IMAGE_FORMAT_LIST_CREATE_INFO) continue;
        return 0;
    }
    return 1;
}

static inline int vkb_avf_copy_enabled(void)
{
    const char *setting = getenv("VKBRIDGE_AVF_MEMORY");
    return setting && setting[0] == '1' && !setting[1];
}

typedef struct vkb_memory {
    int avf_copy;
    int avf_gpu_writable;
    int avf_dedicated;
    VkMemoryAllocateFlags avf_alloc_flags;
    void *avf_shadow;
    VkDeviceSize avf_map_offset;
    VkDeviceSize avf_map_size;""")
    replace("client/conn.c", "#include <sys/un.h>", "#include <sys/un.h>\n#include <arpa/inet.h>\n#include <netinet/in.h>\n#include <netinet/tcp.h>")
    replace("client/conn.c", """    const char *path = socket_path();
    struct sockaddr_un a;
    memset(&a, 0, sizeof(a));
    a.sun_family = AF_UNIX;
    if (strlen(path) >= sizeof(a.sun_path)) {
        VKB_ERR("socket path too long: %s", path);
        return -1;
    }
    strcpy(a.sun_path, path);
    int s = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (s < 0) return -1;
    if (connect(s, (struct sockaddr *)&a, sizeof(a)) < 0) {
        VKB_ONCE(VKB_LOG_ERROR, "cannot reach the Vulkan bridge server at %s: %s", path, strerror(errno));
        close(s);
        return -1;
    }""", """    const char *path = socket_path();
    int s = -1;
    int is_tcp = 0;
    if (!strncmp(path, "tcp:", 4)) {
        is_tcp = 1;
        const char *hp = path + 4;
        const char *colon = strrchr(hp, ':');
        if (!colon || colon == hp) return -1;
        char host[64];
        size_t hlen = (size_t)(colon - hp);
        if (hlen >= sizeof(host)) return -1;
        memcpy(host, hp, hlen);
        host[hlen] = 0;
        int port = atoi(colon + 1);
        if (port <= 0 || port > 65535) return -1;
        struct sockaddr_in sin;
        memset(&sin, 0, sizeof(sin));
        sin.sin_family = AF_INET;
        sin.sin_port = htons((uint16_t)port);
        if (inet_pton(AF_INET, host, &sin.sin_addr) != 1) return -1;
        s = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0);
        if (s < 0) return -1;
        int one = 1;
        setsockopt(s, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one));
        int bsz = 1 << 20;
        setsockopt(s, SOL_SOCKET, SO_SNDBUF, &bsz, sizeof(bsz));
        setsockopt(s, SOL_SOCKET, SO_RCVBUF, &bsz, sizeof(bsz));
        if (connect(s, (struct sockaddr *)&sin, sizeof(sin)) < 0) {
            VKB_ONCE(VKB_LOG_ERROR, "cannot reach the Vulkan bridge server at %s: %s", path, strerror(errno));
            close(s);
            return -1;
        }
        const char *tok_path = getenv("VKBRIDGE_AVF_TOKEN_FILE");
        if (tok_path && tok_path[0]) {
            int tfd = open(tok_path, O_RDONLY | O_CLOEXEC);
            if (tfd >= 0) {
                char tok[32];
                ssize_t tn = read(tfd, tok, sizeof(tok));
                close(tfd);
                while (tn > 0 && (tok[tn - 1] == '\\n' || tok[tn - 1] == '\\r')) --tn;
                if (tn > 0 && write_all(s, tok, (size_t)tn) != 0) {
                    close(s);
                    return -1;
                }
            }
        }
    } else {
        struct sockaddr_un a;
        memset(&a, 0, sizeof(a));
        a.sun_family = AF_UNIX;
        if (strlen(path) >= sizeof(a.sun_path)) {
            VKB_ERR("socket path too long: %s", path);
            return -1;
        }
        strcpy(a.sun_path, path);
        s = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
        if (s < 0) return -1;
        if (connect(s, (struct sockaddr *)&a, sizeof(a)) < 0) {
            VKB_ONCE(VKB_LOG_ERROR, "cannot reach the Vulkan bridge server at %s: %s", path, strerror(errno));
            close(s);
            return -1;
        }
    }""")
    replace("client/conn.c", "    c->sock = s;\n    /* Hello: protocol check", """    if (!is_tcp) {
        const char *pfd = getenv("VKBRIDGE_AVF_PASS_FD");
        if (pfd && pfd[0] == '1' && !pfd[1]) {
            static const char magic[4] = {'P', 'F', 'D', '1'};
            if (write_all(s, magic, 4) == 0) {
                char tag = 0;
                struct iovec iov = {&tag, 1};
                union {
                    struct cmsghdr align;
                    char buf[CMSG_SPACE(sizeof(int))];
                } cm;
                struct msghdr msg;
                memset(&msg, 0, sizeof(msg));
                msg.msg_iov = &iov;
                msg.msg_iovlen = 1;
                msg.msg_control = cm.buf;
                msg.msg_controllen = sizeof(cm.buf);
                ssize_t rr;
                do { rr = recvmsg(s, &msg, MSG_CMSG_CLOEXEC); } while (rr < 0 && errno == EINTR);
                int passed = -1;
                if (rr == 1 && tag == 'V') {
                    for (struct cmsghdr *cmh = CMSG_FIRSTHDR(&msg); cmh; cmh = CMSG_NXTHDR(&msg, cmh)) {
                        if (cmh->cmsg_level == SOL_SOCKET && cmh->cmsg_type == SCM_RIGHTS &&
                            cmh->cmsg_len >= CMSG_LEN(sizeof(int))) {
                            memcpy(&passed, CMSG_DATA(cmh), sizeof(int));
                            break;
                        }
                    }
                }
                if (passed >= 0) {
                    close(s);
                    s = passed;
                    int bsz = 1 << 20;
                    setsockopt(s, SOL_SOCKET, SO_SNDBUF, &bsz, sizeof(bsz));
                    setsockopt(s, SOL_SOCKET, SO_RCVBUF, &bsz, sizeof(bsz));
                } else {
                    VKB_ERR("AVF pass-fd handshake failed on %s", path);
                    close(s);
                    return -1;
                }
            } else {
                close(s);
                return -1;
            }
        }
    }
    c->sock = s;
    /* Hello: protocol check""")
    replace("client/conn.c", "    vkb_enc_init(&c->enc);\n    if (do_connect(c) < 0) {", """    vkb_enc_init(&c->enc);
    c->in = malloc(65536);
    if (c->in) c->incap = 65536;
    if (do_connect(c) < 0) {""")
    replace("client/conn.c", "int vkb_call_exec_async(vkb_call *c)", """void vkb_async_flush_now(void)
{
    vkb_conn *conn = get_conn();
    if (!conn || conn->dead) return;
    pthread_mutex_lock(&aq_lock);
    if (aq_flush_locked(conn) < 0) {
        VKB_ERR("lost the bridge server (%s)", strerror(errno));
        conn->dead = 1;
    }
    pthread_mutex_unlock(&aq_lock);
}

int vkb_call_exec_async(vkb_call *c)""")
    replace("common/vkb_wire.c", """    struct iovec iov = {h, sizeof(*h)};
    struct msghdr msg;
    memset(&msg, 0, sizeof(msg));
    msg.msg_iov = &iov;
    msg.msg_iovlen = 1;
    msg.msg_control = cm.buf;
    msg.msg_controllen = sizeof(cm.buf);
    *nfds = 0;
    ssize_t r;
    do {
        r = recvmsg(sock, &msg, MSG_CMSG_CLOEXEC);
    } while (r < 0 && errno == EINTR);
    if (r <= 0) return -1;
    for (struct cmsghdr *c = CMSG_FIRSTHDR(&msg); c; c = CMSG_NXTHDR(&msg, c)) {
        if (c->cmsg_level == SOL_SOCKET && c->cmsg_type == SCM_RIGHTS) {
            int n = (int)((c->cmsg_len - CMSG_LEN(0)) / sizeof(int));
            for (int i = 0; i < n; i++) {
                int fd;
                memcpy(&fd, CMSG_DATA(c) + i * sizeof(int), sizeof(int));
                if (*nfds < VKB_MAX_FDS) fds[(*nfds)++] = fd;
                else close(fd);
            }
        }
    }
    if ((size_t)r < sizeof(*h) && read_full(sock, (uint8_t *)h + r, sizeof(*h) - (size_t)r) < 0) goto fail;
    if (h->magic != VKB_MAGIC) {
        VKB_ERR("transport: bad message magic 0x%08x", h->magic);
        goto fail;
    }
    if (h->size) {
        if (h->size > *cap) {
            size_t nc = *cap ? *cap : 65536;
            while (nc < h->size) nc *= 2;
            uint8_t *nb = realloc(*payload, nc);
            if (!nb) goto fail;
            *payload = nb;
            *cap = nc;
        }
        if (read_full(sock, *payload, h->size) < 0) goto fail;
    }""", """    struct iovec iov[2];
    iov[0].iov_base = h;
    iov[0].iov_len = sizeof(*h);
    int iovcnt = 1;
    if (*payload && *cap > 0) {
        iov[1].iov_base = *payload;
        iov[1].iov_len = *cap;
        iovcnt = 2;
    }
    struct msghdr msg;
    memset(&msg, 0, sizeof(msg));
    msg.msg_iov = iov;
    msg.msg_iovlen = iovcnt;
    msg.msg_control = cm.buf;
    msg.msg_controllen = sizeof(cm.buf);
    *nfds = 0;
    ssize_t r;
    do {
        r = recvmsg(sock, &msg, MSG_CMSG_CLOEXEC);
    } while (r < 0 && errno == EINTR);
    if (r <= 0) return -1;
    for (struct cmsghdr *c = CMSG_FIRSTHDR(&msg); c; c = CMSG_NXTHDR(&msg, c)) {
        if (c->cmsg_level == SOL_SOCKET && c->cmsg_type == SCM_RIGHTS) {
            int n = (int)((c->cmsg_len - CMSG_LEN(0)) / sizeof(int));
            for (int i = 0; i < n; i++) {
                int fd;
                memcpy(&fd, CMSG_DATA(c) + i * sizeof(int), sizeof(int));
                if (*nfds < VKB_MAX_FDS) fds[(*nfds)++] = fd;
                else close(fd);
            }
        }
    }
    size_t got_payload = 0;
    if ((size_t)r < sizeof(*h)) {
        if (read_full(sock, (uint8_t *)h + r, sizeof(*h) - (size_t)r) < 0) goto fail;
    } else {
        got_payload = (size_t)r - sizeof(*h);
    }
    if (h->magic != VKB_MAGIC) {
        VKB_ERR("transport: bad message magic 0x%08x", h->magic);
        goto fail;
    }
    if (h->size) {
        if (h->size > *cap) {
            size_t nc = *cap ? *cap : 65536;
            while (nc < h->size) nc *= 2;
            uint8_t *nb = realloc(*payload, nc);
            if (!nb) goto fail;
            *payload = nb;
            *cap = nc;
        }
        if (got_payload < h->size && read_full(sock, *payload + got_payload, h->size - got_payload) < 0) goto fail;
    }""")
    replace("client/memory.c", """    VkSampleCountFlagBits samples;
    VkImageUsageFlags usage;
    struct irq_entry *next;
} irq_entry;""", """    VkSampleCountFlagBits samples;
    VkImageUsageFlags usage;
    uint32_t view_fmt_count;
    VkFormat view_fmts[4];
    struct irq_entry *next;
} irq_entry;""")
    replace("client/memory.c", """static void rq_image_created(vkb_device *dev, const VkImageCreateInfo *ci, VkFormat app_format, VkImage image)
{
    vkb_rq_cache *c = dev->buf_reqs;
    if (!c || ci->pNext || ci->sharingMode != VK_SHARING_MODE_EXCLUSIVE || ci->tiling != VK_IMAGE_TILING_OPTIMAL || vkb_is_bc(app_format) ||
        vkb_is_bc(ci->format) || (ci->flags & (VK_IMAGE_CREATE_SPARSE_BINDING_BIT | VK_IMAGE_CREATE_DISJOINT_BIT)))
        return;
    uint64_t h = (uint64_t)ci->format * 0x9e3779b97f4a7c15ull ^ (uint64_t)ci->extent.width << 8 ^ (uint64_t)ci->extent.height << 24 ^
                 (uint64_t)ci->extent.depth << 40 ^ (uint64_t)ci->mipLevels << 48 ^ (uint64_t)ci->arrayLayers << 54 ^ (uint64_t)ci->usage << 4 ^
                 (uint64_t)ci->flags << 33 ^ (uint64_t)ci->samples << 60 ^ (uint64_t)ci->imageType << 62;
    h ^= h >> 31;
    h *= 0xbf58476d1ce4e5b9ull;
    h ^= h >> 29;
    pthread_mutex_lock(&c->lock);
    irq_entry **head = &c->ibuckets[h & (RQ_HB - 1)], *e = *head;
    while (e && !(e->flags == ci->flags && e->type == ci->imageType && e->format == ci->format && e->extent.width == ci->extent.width &&
                  e->extent.height == ci->extent.height && e->extent.depth == ci->extent.depth && e->mips == ci->mipLevels &&
                  e->layers == ci->arrayLayers && e->samples == ci->samples && e->usage == ci->usage))
        e = e->next;
    if (!e && c->icount < RQ_MAX && (e = calloc(1, sizeof(*e)))) {
        e->flags = ci->flags;
        e->type = ci->imageType;
        e->format = ci->format;
        e->extent = ci->extent;
        e->mips = ci->mipLevels;
        e->layers = ci->arrayLayers;
        e->samples = ci->samples;
        e->usage = ci->usage;
        e->next = *head;
        *head = e;
        c->icount++;
    }""", """static int rq_image_pnext_ok(const void *pNext, uint32_t *out_count, VkFormat out_fmts[4])
{
    *out_count = 0;
    for (const VkBaseInStructure *b = pNext; b; b = b->pNext) {
        if (b->sType == VK_STRUCTURE_TYPE_IMAGE_FORMAT_LIST_CREATE_INFO && *out_count == 0) {
            const VkImageFormatListCreateInfo *fl = (const VkImageFormatListCreateInfo *)b;
            if (fl->viewFormatCount > 4) return 0;
            *out_count = fl->viewFormatCount;
            for (uint32_t i = 0; i < fl->viewFormatCount; i++) out_fmts[i] = fl->pViewFormats[i];
            continue;
        }
        return 0;
    }
    return 1;
}

static void rq_image_created(vkb_device *dev, const VkImageCreateInfo *ci, VkFormat app_format, VkImage image)
{
    vkb_rq_cache *c = dev->buf_reqs;
    uint32_t vf_count = 0;
    VkFormat vf_fmts[4] = {0};
    if (!c || !rq_image_pnext_ok(ci->pNext, &vf_count, vf_fmts) || ci->sharingMode != VK_SHARING_MODE_EXCLUSIVE ||
        ci->tiling != VK_IMAGE_TILING_OPTIMAL || vkb_is_bc(app_format) ||
        vkb_is_bc(ci->format) || (ci->flags & (VK_IMAGE_CREATE_SPARSE_BINDING_BIT | VK_IMAGE_CREATE_DISJOINT_BIT)))
        return;
    uint64_t h = (uint64_t)ci->format * 0x9e3779b97f4a7c15ull ^ (uint64_t)ci->extent.width << 8 ^ (uint64_t)ci->extent.height << 24 ^
                 (uint64_t)ci->extent.depth << 40 ^ (uint64_t)ci->mipLevels << 48 ^ (uint64_t)ci->arrayLayers << 54 ^ (uint64_t)ci->usage << 4 ^
                 (uint64_t)ci->flags << 33 ^ (uint64_t)ci->samples << 60 ^ (uint64_t)ci->imageType << 62 ^ ((uint64_t)vf_count << 17);
    for (uint32_t i = 0; i < vf_count; i++) h ^= (uint64_t)vf_fmts[i] * (0x517cc1b727220a95ull + i);
    h ^= h >> 31;
    h *= 0xbf58476d1ce4e5b9ull;
    h ^= h >> 29;
    pthread_mutex_lock(&c->lock);
    irq_entry **head = &c->ibuckets[h & (RQ_HB - 1)], *e = *head;
    while (e && !(e->flags == ci->flags && e->type == ci->imageType && e->format == ci->format && e->extent.width == ci->extent.width &&
                  e->extent.height == ci->extent.height && e->extent.depth == ci->extent.depth && e->mips == ci->mipLevels &&
                  e->layers == ci->arrayLayers && e->samples == ci->samples && e->usage == ci->usage &&
                  e->view_fmt_count == vf_count && memcmp(e->view_fmts, vf_fmts, sizeof(vf_fmts)) == 0))
        e = e->next;
    if (!e && c->icount < RQ_MAX && (e = calloc(1, sizeof(*e)))) {
        e->flags = ci->flags;
        e->type = ci->imageType;
        e->format = ci->format;
        e->extent = ci->extent;
        e->mips = ci->mipLevels;
        e->layers = ci->arrayLayers;
        e->samples = ci->samples;
        e->usage = ci->usage;
        e->view_fmt_count = vf_count;
        memcpy(e->view_fmts, vf_fmts, sizeof(vf_fmts));
        e->next = *head;
        *head = e;
        c->icount++;
    }""")
    replace("server/vkb_server.h", "typedef struct vkb_srv_mem {", """typedef struct vkb_srv_mem {
    uint32_t avf_kmt_handle;
    uint8_t avf_kmt_exported;
    int avf_copy;""")
    replace("server/vkb_server.h", "typedef struct vkb_srv_table {", """typedef struct vkb_srv_table {
    VkDeviceSize avf_non_coherent_atom;
    struct uavf_resmap *uavf_resmap;""")

    replace("client/physdev.c", """    unsigned slot = fmt_slot(physicalDevice, format, 2);
    pthread_mutex_lock(&fmt_lock);
    fmt_entry *e = &fmt_cache[slot];
    if (e->pd == physicalDevice && e->format == format && e->with3 == 2) {
        *pFormatProperties = e->props;
        pthread_mutex_unlock(&fmt_lock);
        return;
    }
    pthread_mutex_unlock(&fmt_lock);""", """    unsigned slot = fmt_slot(physicalDevice, format, 2);
    pthread_mutex_lock(&fmt_lock);
    fmt_entry *e = &fmt_cache[slot];
    if (e->pd == physicalDevice && e->format == format && e->with3 == 2) {
        *pFormatProperties = e->props;
        pthread_mutex_unlock(&fmt_lock);
        return;
    }
    for (int alt = 0; alt <= 1; alt++) {
        fmt_entry *ae = &fmt_cache[fmt_slot(physicalDevice, format, alt)];
        if (ae->pd == physicalDevice && ae->format == format && ae->with3 == alt) {
            *pFormatProperties = ae->props;
            pthread_mutex_unlock(&fmt_lock);
            return;
        }
    }
    pthread_mutex_unlock(&fmt_lock);""")
    replace("client/physdev.c", "    memset(c, 0, sizeof(*c));", """    if (vkb_avf_copy_enabled()) {
        *c = *s;
        pd->readback_type = -1;
        for (uint32_t i = 0; i < s->memoryTypeCount; ++i) {
            pd->type_map[i].server_type = i;
            c->memoryTypes[i].propertyFlags &= ~VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
        }
        for (uint32_t i = 0; i < s->memoryHeapCount; ++i) pd->heap_map[i] = i;
        return;
    }
    memset(c, 0, sizeof(*c));""")
    replace("client/physdev.c", "    free(srv);\n    VKB_INFO(\"%s: %u extensions offered", """    if (vkb_avf_copy_enabled()) {
        uint32_t kept = 0;
        for (uint32_t i = 0; i < pd->next; ++i) {
            const char *name = pd->exts[i].extensionName;
            if (strstr(name, "_external_memory_") || strstr(name, "_external_fence_") ||
                strstr(name, "_external_semaphore_") || !strcmp(name, "VK_EXT_map_memory_placed") ||
                !strcmp(name, "VK_EXT_physical_device_drm"))
                continue;
            pd->exts[kept++] = pd->exts[i];
        }
        pd->next = kept;
    }
    free(srv);
    VKB_INFO("%s: %u extensions offered""")

    mem = "client/memory.c"
    replace(mem, "    return dev->pd->info.strategy != VKB_MEM_NONE &&",
            "    return !vkb_avf_copy_enabled() && dev->pd->info.strategy != VKB_MEM_NONE &&")
    replace(mem, "    if (m->ptr) munmap(m->ptr, (size_t)m->size);",
            "    if (m->avf_shadow) munmap(m->avf_shadow, (size_t)m->size);\n    if (m->ptr) munmap(m->ptr, (size_t)m->size);")
    replace(mem, "    if (!shared || pd->info.strategy == VKB_MEM_HOSTPTR) cached = 0;", """    int avf_copy = vkb_avf_copy_enabled() && ct < pd->client_mem.memoryTypeCount &&
                   (pd->client_mem.memoryTypes[ct].propertyFlags & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT);
    if (avf_copy) shared = 0;
    if (!shared || pd->info.strategy == VKB_MEM_HOSTPTR) cached = 0;
    int avf_poolable = avf_copy && ai.allocationSize >= 65536 && ai.allocationSize <= (32u << 20);
    VkMemoryAllocateFlags avf_alloc_flags = 0;
    for (const VkBaseInStructure *b = ai.pNext; b && avf_poolable; b = b->pNext) {
        if (b->sType == VK_STRUCTURE_TYPE_MEMORY_PRIORITY_ALLOCATE_INFO_EXT) continue;
        if (b->sType == VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_FLAGS_INFO) {
            VkMemoryAllocateFlags fl = ((const VkMemoryAllocateFlagsInfo *)b)->flags;
            if (!(fl & ~VK_MEMORY_ALLOCATE_DEVICE_ADDRESS_BIT)) {
                avf_alloc_flags = fl;
                continue;
            }
        }
        avf_poolable = 0;
    }
    if (avf_poolable && dev->buf_reqs) {
        vkb_rq_cache *rc = dev->buf_reqs;
        pthread_mutex_lock(&rc->lock);
        for (uint32_t pi = 0; pi < rc->avf_pool_n; pi++) {
            if (rc->avf_pool[pi].ct == ct && rc->avf_pool[pi].size == ai.allocationSize &&
                rc->avf_pool[pi].alloc_flags == avf_alloc_flags) {
                VkDeviceMemory reused = rc->avf_pool[pi].mem;
                void *rptr = rc->avf_pool[pi].ptr;
                void *rsh = rc->avf_pool[pi].shadow;
                int rgw = rc->avf_pool[pi].gpu_writable;
                rc->avf_pool_bytes -= rc->avf_pool[pi].size;
                rc->avf_pool[pi] = rc->avf_pool[--rc->avf_pool_n];
                pthread_mutex_unlock(&rc->lock);
                vkb_memory *rm = calloc(1, sizeof(*rm));
                if (!rm) {
                    if (rsh) munmap(rsh, (size_t)ai.allocationSize);
                    munmap(rptr, (size_t)ai.allocationSize);
                    return VK_ERROR_OUT_OF_HOST_MEMORY;
                }
                rm->client_type = ct;
                rm->size = ai.allocationSize;
                rm->ptr = rptr;
                rm->avf_shadow = rsh;
                rm->avf_copy = 1;
                rm->avf_alloc_flags = avf_alloc_flags;
                rm->avf_gpu_writable = rgw;
                vkb_map_put(&dev->memories, (uint64_t)reused, rm);
                *pMemory = reused;
                return VK_SUCCESS;
            }
        }
        pthread_mutex_unlock(&rc->lock);
    }""")
    replace(mem, "    vkb_call c;\n    vkb_call_begin(&c, VKB_CMD_vkAllocateMemory, dev->obj.table);", """    if (avf_copy) {
        if (!ai.allocationSize || ai.allocationSize > SIZE_MAX) return VK_ERROR_OUT_OF_HOST_MEMORY;
        ptr = mmap(NULL, (size_t)ai.allocationSize, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (ptr == MAP_FAILED) return VK_ERROR_OUT_OF_HOST_MEMORY;
    }
    vkb_call c;
    vkb_call_begin(&c, VKB_CMD_vkAllocateMemory, dev->obj.table);""")
    replace(mem, "    vkb_enc_u32(&c.e, cached ? VKB_ALLOC_SHARED_CACHED : shared ? VKB_ALLOC_SHARED : VKB_ALLOC_PLAIN);",
            """    uint32_t mode = avf_copy ? VKB_ALLOC_AVF_COPY : cached ? VKB_ALLOC_SHARED_CACHED :
                    shared ? VKB_ALLOC_SHARED : VKB_ALLOC_PLAIN;
    vkb_enc_u32(&c.e, mode);""")
    replace(mem, """    vkb_map ded_keep;             /* VkBuffer/VkImage the app made for external memory -> (void*)1 */
    uint64_t ded_cleared;         /* answers changed (one log line at the first) */
} vkb_rq_cache;""", """    vkb_map ded_keep;             /* VkBuffer/VkImage the app made for external memory -> (void*)1 */
    vkb_map gpu_write_bufs;       /* VkBuffer with GPU-write usage -> (void*)1 */
    uint64_t ded_cleared;         /* answers changed (one log line at the first) */
    struct {
        VkDeviceMemory mem;
        uint32_t ct;
        VkDeviceSize size;
        VkMemoryAllocateFlags alloc_flags;
        void *ptr;
        void *shadow;
        int gpu_writable;
    } avf_pool[24];
    uint32_t avf_pool_n;
    VkDeviceSize avf_pool_bytes;
    VkDeviceSize avf_pool_limit;
} vkb_rq_cache;""")
    replace(mem, "        vkb_map_init(&c->ded_keep);",
            "        vkb_map_init(&c->ded_keep);\n        vkb_map_init(&c->gpu_write_bufs);")
    replace(mem, "    vkb_map_destroy(&c->ded_keep);",
            "    for (uint32_t pi = 0; pi < c->avf_pool_n; pi++) {\n"
            "        if (c->avf_pool[pi].shadow) munmap(c->avf_pool[pi].shadow, (size_t)c->avf_pool[pi].size);\n"
            "        if (c->avf_pool[pi].ptr) munmap(c->avf_pool[pi].ptr, (size_t)c->avf_pool[pi].size);\n"
            "    }\n"
            "    vkb_map_destroy(&c->ded_keep);\n    vkb_map_destroy(&c->gpu_write_bufs);")
    replace(mem, "        ded_track(dev, (uint64_t)*pBuffer, pCreateInfo->pNext, 0);",
            """        ded_track(dev, (uint64_t)*pBuffer, pCreateInfo->pNext, 0);
        if (dev->buf_reqs) {
            const VkBufferUsageFlags gpu_w =
                VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_STORAGE_TEXEL_BUFFER_BIT |
                VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT |
                VK_BUFFER_USAGE_TRANSFORM_FEEDBACK_BUFFER_BIT_EXT |
                VK_BUFFER_USAGE_TRANSFORM_FEEDBACK_COUNTER_BUFFER_BIT_EXT |
                VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR;
            if ((pCreateInfo->usage & gpu_w) || pCreateInfo->pNext)
                vkb_map_put(&dev->buf_reqs->gpu_write_bufs, (uint64_t)*pBuffer, (void *)1);
        }""")
    replace(mem, "    if (vkb_dev(device)->buf_reqs) vkb_map_remove(&vkb_dev(device)->buf_reqs->buffers, (uint64_t)buffer);",
            "    if (vkb_dev(device)->buf_reqs) {\n"
            "        vkb_map_remove(&vkb_dev(device)->buf_reqs->buffers, (uint64_t)buffer);\n"
            "        vkb_map_remove(&vkb_dev(device)->buf_reqs->gpu_write_bufs, (uint64_t)buffer);\n"
            "    }")
    replace(mem, """VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkBindBufferMemory(VkDevice device, VkBuffer buffer, VkDeviceMemory memory, VkDeviceSize offset)
{
    return vkb_wire_vkBindBufferMemory(device, buffer, memory, offset);
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkBindBufferMemory2(VkDevice device, uint32_t n, const VkBindBufferMemoryInfo *p)
{
    return vkb_wire_vkBindBufferMemory2(device, n, p);
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkBindImageMemory(VkDevice device, VkImage image, VkDeviceMemory memory, VkDeviceSize offset)
{
    return vkb_wire_vkBindImageMemory(device, image, memory, offset);
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkBindImageMemory2(VkDevice device, uint32_t n, const VkBindImageMemoryInfo *p)
{
    return vkb_wire_vkBindImageMemory2(device, n, p);
}""", """static void avf_mark_mem_gpu_writable(vkb_device *dev, VkDeviceMemory memory)
{
    vkb_memory *m = vkb_map_get(&dev->memories, (uint64_t)memory);
    if (m) m->avf_gpu_writable = 1;
}

static void avf_note_buf_bind(vkb_device *dev, VkBuffer buffer, VkDeviceMemory memory)
{
    if (!dev->buf_reqs || vkb_map_get(&dev->buf_reqs->gpu_write_bufs, (uint64_t)buffer))
        avf_mark_mem_gpu_writable(dev, memory);
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkBindBufferMemory(VkDevice device, VkBuffer buffer, VkDeviceMemory memory, VkDeviceSize offset)
{
    avf_note_buf_bind(vkb_dev(device), buffer, memory);
    return vkb_wire_vkBindBufferMemory(device, buffer, memory, offset);
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkBindBufferMemory2(VkDevice device, uint32_t n, const VkBindBufferMemoryInfo *p)
{
    vkb_device *dev = vkb_dev(device);
    for (uint32_t i = 0; i < n; i++) avf_note_buf_bind(dev, p[i].buffer, p[i].memory);
    return vkb_wire_vkBindBufferMemory2(device, n, p);
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkBindImageMemory(VkDevice device, VkImage image, VkDeviceMemory memory, VkDeviceSize offset)
{
    avf_mark_mem_gpu_writable(vkb_dev(device), memory);
    return vkb_wire_vkBindImageMemory(device, image, memory, offset);
}

VKAPI_ATTR VkResult VKAPI_CALL vkb_ep_vkBindImageMemory2(VkDevice device, uint32_t n, const VkBindImageMemoryInfo *p)
{
    vkb_device *dev = vkb_dev(device);
    for (uint32_t i = 0; i < n; i++) avf_mark_mem_gpu_writable(dev, p[i].memory);
    return vkb_wire_vkBindImageMemory2(device, n, p);
}""")
    replace(mem, "    m->shared = shared;", """    m->shared = shared;
    m->avf_copy = avf_copy;
    m->avf_dedicated = !avf_poolable;
    m->avf_alloc_flags = avf_alloc_flags;""")
    replace(mem, """    vkb_memory *m = vkb_map_remove(&dev->memories, (uint64_t)memory);
    vkb_call c;
    vkb_call_begin(&c, VKB_CMD_vkFreeMemory, dev->obj.table);""", """    vkb_memory *m = vkb_map_remove(&dev->memories, (uint64_t)memory);
    if (m && m->avf_copy && !m->avf_dedicated && m->ptr && m->size >= 65536 && m->size <= (32u << 20) && dev->buf_reqs) {
        vkb_rq_cache *rc = dev->buf_reqs;
        pthread_mutex_lock(&rc->lock);
        if (!rc->avf_pool_limit) {
            long pages = sysconf(_SC_PHYS_PAGES);
            long psize = sysconf(_SC_PAGESIZE);
            VkDeviceSize lim = (pages > 0 && psize > 0) ? ((VkDeviceSize)pages * (VkDeviceSize)psize) / 64u : (64u << 20);
            if (lim < (32u << 20)) lim = (32u << 20);
            if (lim > (128u << 20)) lim = (128u << 20);
            rc->avf_pool_limit = lim;
        }
        if (rc->avf_pool_n < 24 && rc->avf_pool_bytes + m->size <= rc->avf_pool_limit) {
            uint32_t pi = rc->avf_pool_n++;
            rc->avf_pool[pi].mem = memory;
            rc->avf_pool[pi].ct = m->client_type;
            rc->avf_pool[pi].size = m->size;
            rc->avf_pool[pi].alloc_flags = m->avf_alloc_flags;
            rc->avf_pool[pi].ptr = m->ptr;
            rc->avf_pool[pi].shadow = m->avf_shadow;
            rc->avf_pool[pi].gpu_writable = m->avf_gpu_writable;
            rc->avf_pool_bytes += m->size;
            pthread_mutex_unlock(&rc->lock);
            free(m);
            return;
        }
        pthread_mutex_unlock(&rc->lock);
    }
    vkb_call c;
    vkb_call_begin(&c, VKB_CMD_vkFreeMemory, dev->obj.table);""")
    replace(mem, "static VkResult ranges_call(", '#include "uavf-memory-client.inc"\n\nstatic VkResult ranges_call(')
    replace(mem, "    *ppData = (uint8_t *)m->ptr + offset;", """    if (m->avf_copy) {
        if (flags || m->avf_map_size || offset >= m->size ||
                !size || (size != VK_WHOLE_SIZE && size > m->size - offset)) {
            *ppData = NULL;
            return VK_ERROR_MEMORY_MAP_FAILED;
        }
        m->avf_map_offset = offset;
        m->avf_map_size = size == VK_WHOLE_SIZE ? m->size - offset : size;
    }
    *ppData = (uint8_t *)m->ptr + offset;""")
    replace(mem, "    if (m && m->placed) unplace(m, 0);", """    if (m && m->avf_copy) m->avf_map_size = 0;
    if (m && m->placed) unplace(m, 0);""")
    replace(mem, "    if (!m || !m->ptr || !pl || !pl->pPlacedAddress || pInfo->offset) {",
            "    if (!m || !m->ptr || m->avf_copy || !pl || !pl->pPlacedAddress || pInfo->offset) {")
    replace(mem, "    if (m && m->placed) unplace(m, (pInfo->flags & VK_MEMORY_UNMAP_RESERVE_BIT_EXT) != 0);",
            "    if (m && m->avf_copy) m->avf_map_size = 0;\n"
            "    if (m && m->placed) unplace(m, (pInfo->flags & VK_MEMORY_UNMAP_RESERVE_BIT_EXT) != 0);")
    replace(mem, """    vkb_call_begin(&c, cmd, dev->obj.table);
    vkb_enc_u64(&c.e, dev->obj.remote);
    vkb_enc_u32(&c.e, n);
    for (uint32_t i = 0; i < n; i++) vkb_enc_VkMappedMemoryRange""", """    if (vkb_avf_copy_enabled()) {
        for (uint32_t i = 0; i < n; ++i) {
            vkb_memory *m = vkb_map_get(&dev->memories, (uint64_t)r[i].memory);
            if (!m || !m->avf_copy) return VK_ERROR_MEMORY_MAP_FAILED;
            VkResult result = avf_memory_range(device, &r[i], m, cmd == VKB_CMD_vkFlushMappedMemoryRanges);
            if (result != VK_SUCCESS) return result;
        }
        return VK_SUCCESS;
    }
    vkb_call_begin(&c, cmd, dev->obj.table);
    vkb_enc_u64(&c.e, dev->obj.remote);
    vkb_enc_u32(&c.e, n);
    for (uint32_t i = 0; i < n; i++) vkb_enc_VkMappedMemoryRange""")

    mem = "server/server_memory.c"
    replace(mem, "static void mem_release_backing(vkb_srv_mem *m)\n{",
            """static void uavf_kmt_release(uint32_t handle);

static void mem_release_backing(vkb_srv_mem *m)
{
    if (m->avf_kmt_handle) uavf_kmt_release(m->avf_kmt_handle);""")
    replace(mem, "    VkResult r;\n    vkb_srv_mem *m = NULL;\n    int out_fd = -1;", """    if (mode == VKB_ALLOC_AVF_COPY) {
        VkPhysicalDeviceMemoryProperties properties;
        if (!t->parent) {
            if (client_fd >= 0) close(client_fd);
            vkb_srv_bad_message(c);
            return;
        }
        t->parent->real.vkGetPhysicalDeviceMemoryProperties(t->physical, &properties);
        if (client_fd >= 0 || c->d.nfds || ai.memoryTypeIndex >= properties.memoryTypeCount ||
            !(properties.memoryTypes[ai.memoryTypeIndex].propertyFlags & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT)) {
            if (client_fd >= 0) close(client_fd);
            vkb_srv_bad_message(c);
            return;
        }
        if (!avf_memory_allocation_chain(ai.pNext)) {
            vkb_srv_bad_message(c);
            return;
        }
    }
    VkResult r;
    vkb_srv_mem *m = NULL;
    int out_fd = -1;""")
    replace(mem, "        m->stat_ded = ded;\n        vkb_mem_track(t, m);",
            "        m->stat_ded = ded;\n        m->avf_copy = mode == VKB_ALLOC_AVF_COPY;\n        vkb_mem_track(t, m);")
    replace(mem, "void vkb_sv_vkAllocateMemory(vkb_srv_call *c)",
            '#include "uavf-memory-server.inc"\n\nvoid vkb_sv_vkAllocateMemory(vkb_srv_call *c)')
    fixtures = Path(__file__).resolve().parent
    for side in ("client", "server"):
        shutil.copyfile(fixtures / f"malibridge-avf-memory-{side}.inc", output / side / f"uavf-memory-{side}.inc")
    if ahb_import:
        replace("codegen/gen_vkbridge.py", "'vkbAvfMemoryCopy']", "'vkbAvfMemoryCopy', 'vkbAvfSwapchainImagesV2']")
        replace("server/vkb_server.h", "    VkDeviceSize avf_non_coherent_atom;", """    VkDeviceSize avf_non_coherent_atom;
    struct vkb_avf_target *avf_target;
    int avf_ahb_enabled;
    int avf_wsi_layouts;
    uint32_t avf_queue_family;""")
        replace("server/vkb_server.h", "void vkb_mem_free_all(vkb_srv_table *dev);",
                """void vkb_mem_free_all(vkb_srv_table *dev);
int vkb_avf_present_surface_ready(void);
void vkb_avf_present_destroy(vkb_srv_table *table);
int vkb_srv_serve_fd(int s);""")
        replace("server/server_conn.c", "    vkb_pools_device_destroy(t);",
                "    vkb_avf_present_destroy(t);\n    vkb_pools_device_destroy(t);")
        replace("server/server_conn.c", "void vkb_srv_serve(int lfd)", """int vkb_srv_serve_fd(int s)
{
    int dup_fd = fcntl(s, F_DUPFD_CLOEXEC, 0);
    if (dup_fd < 0) return errno;
    int buf_sz = 1 << 20;
    setsockopt(dup_fd, SOL_SOCKET, SO_SNDBUF, &buf_sz, sizeof(buf_sz));
    setsockopt(dup_fd, SOL_SOCKET, SO_RCVBUF, &buf_sz, sizeof(buf_sz));
    vkb_srv_conn *conn = calloc(1, sizeof(*conn));
    if (!conn) {
        close(dup_fd);
        return ENOMEM;
    }
    conn->sock = dup_fd;
    pthread_t th;
    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setstacksize(&attr, 4u << 20);
    int err = pthread_create(&th, &attr, conn_main, conn);
    pthread_attr_destroy(&attr);
    if (err != 0) {
        close(dup_fd);
        free(conn);
        return err;
    }
    pthread_join(th, NULL);
    return 0;
}

void vkb_srv_serve(int lfd)""")
        replace("server/server_instance.c", "    vkb_pools_device_destroy(t);",
                "    vkb_avf_present_destroy(t);\n    vkb_pools_device_destroy(t);")
        replace("server/server_instance.c", "    ci->ppEnabledExtensionNames = exts;", """    int avf_ahb = 0;
    if (ci->queueCreateInfoCount && vkb_avf_present_surface_ready() &&
        has_ext(avail, avail_n, "VK_ANDROID_external_memory_android_hardware_buffer") &&
        has_ext(avail, avail_n, "VK_EXT_queue_family_foreign") &&
        has_ext(avail, avail_n, "VK_KHR_external_semaphore_fd")) {
        avf_ahb = 1;
        if (!list_has(exts, n, "VK_ANDROID_external_memory_android_hardware_buffer"))
            exts[n++] = "VK_ANDROID_external_memory_android_hardware_buffer";
        if (!list_has(exts, n, "VK_EXT_queue_family_foreign"))
            exts[n++] = "VK_EXT_queue_family_foreign";
        if (!list_has(exts, n, "VK_KHR_external_semaphore_fd"))
            exts[n++] = "VK_KHR_external_semaphore_fd";
        ci->enabledExtensionCount = n;
    }
    ci->ppEnabledExtensionNames = exts;""")
        replace("server/server_instance.c", "        t->device = dev;",
                """        t->device = dev;
        t->avf_ahb_enabled = avf_ahb;
        if (avf_ahb) t->avf_queue_family = ci->pQueueCreateInfos[0].queueFamilyIndex;""")
        replace("CMakeLists.txt", "target_link_libraries(vkbridge_jni PRIVATE vkb_server_common)",
                """target_link_libraries(vkbridge_jni PRIVATE vkb_server_common)
if(ANDROID)
    target_link_libraries(vkbridge_server PRIVATE android log)
    target_link_libraries(vkbridge_jni PRIVATE android log)
endif()""")
        for side in ("client", "server"):
            shutil.copyfile(fixtures / f"malibridge-avf-present-{side}.c", output / side / "uavf_avf_present.c")
        relay_src = (fixtures / "malibridge-avf-relay.c").read_text(encoding="utf-8")
        (output / "server" / "uavf_avf_relay.c").write_text("#define UAVF_RELAY_EMBEDDED 1\n" + relay_src, encoding="utf-8")
        for name in ("ahb_image.h", "ahb_image.c"):
            shutil.copyfile(ahb_import / name, output / "server" / name)
        shutil.copyfile(fixtures / "malibridge-avf-wsi-wire.h", output / "common/uavf_wsi_wire.h")
        patch_avf_wsi(replace)
    subprocess.run([sys.executable, str(output / "codegen/gen_vkbridge.py")], check=True, cwd=output)
    if ahb_import:
        patch_avf_layouts(output)
    prepare_pixel_probe(output, presentation=ahb_import is not None)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--ahb-import", type=Path, help="Directory containing Mavk's AHB image importer")
    args = parser.parse_args()
    stage(args.source.resolve(), args.output.resolve(), args.ahb_import)
