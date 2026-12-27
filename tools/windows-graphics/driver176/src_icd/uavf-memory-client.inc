// SPDX-License-Identifier: GPL-3.0-or-later
// Included in the pinned MaliBridge client/memory.c after allocation helpers.

extern int vkb_exec_download(vkb_call *, uint8_t *, uint32_t, int *);

static VkResult avf_send_span(vkb_device *dev, VkDeviceMemory mem_handle,
                              uint8_t *local, VkDeviceSize offset,
                              VkDeviceSize remaining, int upload,
                              VkDeviceSize atom, int use_async)
{
    VkDeviceSize chunk_limit = VKB_AVF_COPY_LIMIT;
    if (atom > 1 && chunk_limit > atom)
        chunk_limit -= (chunk_limit % atom);
    while (remaining) {
        uint32_t bytes = remaining > chunk_limit ? (uint32_t)chunk_limit : (uint32_t)remaining;
        vkb_call c;
        vkb_call_begin(&c, VKB_CMD_vkbAvfMemoryCopy, dev->obj.table);
        vkb_enc_u64(&c.e, dev->obj.remote);
        vkb_enc_u64(&c.e, (uint64_t)mem_handle);
        vkb_enc_u64(&c.e, offset);
        vkb_enc_u32(&c.e, bytes);
        vkb_enc_u8(&c.e, upload);
        if (upload) vkb_enc_bytes(&c.e, local + (size_t)offset, bytes);
        if (use_async) {
            if (!vkb_call_exec_async(&c)) return vkb_device_lost("vkbAvfMemoryCopy");
        } else {
            int direct = 0;
            int ok = !upload && bytes >= 65536
                   ? vkb_exec_download(&c, local + (size_t)offset, bytes, &direct)
                   : vkb_call_exec(&c);
            if (!ok) return vkb_device_lost("vkbAvfMemoryCopy");
            VkResult result = (VkResult)vkb_dec_u32(&c.d);
            if (result == VK_SUCCESS && !upload && !direct) vkb_dec_bytes(&c.d, local + (size_t)offset, bytes);
            if (c.d.err || c.d.pos != c.d.len) result = VK_ERROR_DEVICE_LOST;
            vkb_call_end(&c);
            if(!upload&&bytes>=1048576)x82_read(dev,mem_handle,offset,bytes,(unsigned)result,8);
            if (result != VK_SUCCESS) return vkb_note_lost("vkbAvfMemoryCopy", result);
        }
        remaining -= bytes;
        offset += bytes;
    }
    return VK_SUCCESS;
}

static VkResult avf_memory_range(VkDevice device, const VkMappedMemoryRange *range,
                                 vkb_memory *memory, int upload)
{
    vkb_device *dev = vkb_dev(device);
    if (!memory->ptr || range->offset >= memory->size)
        return VK_ERROR_MEMORY_MAP_FAILED;
    VkDeviceSize remaining = memory->size - range->offset;
    if (range->size != VK_WHOLE_SIZE) {
        if (range->size == 0 || range->size > remaining)
            return VK_ERROR_MEMORY_MAP_FAILED;
        remaining = range->size;
    }
    if (!memory->avf_map_size || range->offset < memory->avf_map_offset)
        return VK_ERROR_MEMORY_MAP_FAILED;
    VkDeviceSize relative = range->offset - memory->avf_map_offset;
    if (relative >= memory->avf_map_size || remaining > memory->avf_map_size - relative)
        return VK_ERROR_MEMORY_MAP_FAILED;
    VkDeviceSize atom = dev->pd ? dev->pd->props.limits.nonCoherentAtomSize : 0;
    if (!atom || (range->offset % atom) ||
            ((remaining % atom) && remaining != memory->size - range->offset))
        return VK_ERROR_MEMORY_MAP_FAILED;
    if (!upload && !memory->avf_gpu_writable) {
        static uint64_t skipped_inv;
        uint64_t n = __atomic_add_fetch(&skipped_inv, 1, __ATOMIC_RELAXED);
        if (n == 1 || n == 64 || n == 512)
            VKB_INFO("AVF invalidate skipped on pure-upload memory (%llu so far, %llu bytes)",
                     (unsigned long long)n, (unsigned long long)remaining);
        return VK_SUCCESS;
    }
    int use_async = upload && !getenv("VKBRIDGE_SYNC");
    uint8_t *local = (uint8_t *)memory->ptr;

    // Dirty-block diffing for large upload-only staging buffers (>= 256 KiB):
    // compares against a shadow of server memory in 16 KiB blocks and transmits
    // only changed contiguous spans, eliminating redundant full-pixmap uploads.
    if (upload && !memory->avf_gpu_writable && remaining >= (256u << 10) && memory->size <= (32u << 20)) {
        if (!memory->avf_shadow) {
            void *sh = mmap(NULL, (size_t)memory->size, PROT_READ | PROT_WRITE,
                            MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
            if (sh != MAP_FAILED) {
                memory->avf_shadow = sh;
                // First flush on a freshly allocated shadow must send the full range
                // to establish an exact baseline on the server.
                VkResult r = avf_send_span(dev, range->memory, local, range->offset,
                                           remaining, 1, atom, use_async);
                if (r == VK_SUCCESS)
                    memcpy((uint8_t *)memory->avf_shadow + (size_t)range->offset,
                           local + (size_t)range->offset, (size_t)remaining);
                return r;
            }
        } else {
            uint8_t *sh = (uint8_t *)memory->avf_shadow;
            VkDeviceSize blk = 16384;
            if (atom > blk) blk = atom;
            else if (atom > 1 && (blk % atom)) blk += atom - (blk % atom);
            VkDeviceSize end = range->offset + remaining;
            VkDeviceSize pos = range->offset;
            VkDeviceSize dirty_start = 0, dirty_end = 0;
            while (pos < end) {
                VkDeviceSize step = end - pos;
                if (step > blk) step = blk;
                if (memcmp(local + (size_t)pos, sh + (size_t)pos, (size_t)step) != 0) {
                    if (dirty_end == 0) dirty_start = pos;
                    dirty_end = pos + step;
                } else if (dirty_end > dirty_start) {
                    VkResult r = avf_send_span(dev, range->memory, local, dirty_start,
                                               dirty_end - dirty_start, 1, atom, use_async);
                    if (r != VK_SUCCESS) return r;
                    memcpy(sh + (size_t)dirty_start, local + (size_t)dirty_start,
                           (size_t)(dirty_end - dirty_start));
                    dirty_start = dirty_end = 0;
                }
                pos += step;
            }
            if (dirty_end > dirty_start) {
                VkResult r = avf_send_span(dev, range->memory, local, dirty_start,
                                           dirty_end - dirty_start, 1, atom, use_async);
                if (r != VK_SUCCESS) return r;
                memcpy(sh + (size_t)dirty_start, local + (size_t)dirty_start,
                       (size_t)(dirty_end - dirty_start));
            }
            return VK_SUCCESS;
        }
    }

    VkResult r = avf_send_span(dev, range->memory, local, range->offset,
                               remaining, upload, atom, use_async);
    if (r == VK_SUCCESS && memory->avf_shadow)
        memcpy((uint8_t *)memory->avf_shadow + (size_t)range->offset,
               local + (size_t)range->offset, (size_t)remaining);
    return r;
}
