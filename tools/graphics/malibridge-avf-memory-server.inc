// SPDX-License-Identifier: GPL-3.0-or-later
// Included in the pinned MaliBridge server/server_memory.c before allocation.

static int avf_memory_allocation_chain(const void *chain)
{
    for (const VkBaseInStructure *entry = chain; entry; entry = entry->pNext) {
        switch (entry->sType) {
        case VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO:
            continue;
        case VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_FLAGS_INFO: {
            const VkMemoryAllocateFlagsInfo *flags = (const void *)entry;
            // The address remains a GPU address. Device-group and replay modes need separate support.
            if (!(flags->flags & ~VK_MEMORY_ALLOCATE_DEVICE_ADDRESS_BIT)) continue;
            break;
        }
        case VK_STRUCTURE_TYPE_MEMORY_PRIORITY_ALLOCATE_INFO_EXT: {
            const VkMemoryPriorityAllocateInfoEXT *info = (const void *)entry;
            if (info->priority >= 0.0f && info->priority <= 1.0f) continue;
            break;
        }
        case VK_STRUCTURE_TYPE_EXPORT_MEMORY_ALLOCATE_INFO: {
            const VkExportMemoryAllocateInfo *exp = (const void *)entry;
            VkExternalMemoryHandleTypeFlags allowed =
                VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT |
                VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT |
                VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_KMT_BIT |
                VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT;
            if (exp->handleTypes && !(exp->handleTypes & ~allowed)) continue;
            break;
        }
        default:
            break;
        }
        VKB_WARN("unsupported AVF memory allocation parameter sType=%d", entry->sType);
        return 0;
    }
    return 1;
}

/* The KMT handle identifies shared memory within this bridge instance. Exactly
 * one reference belongs to each tracked Vulkan allocation sharing the backing. */
#define UAVF_KMT_MAX_ENTRIES 4096
#define UAVF_KMT_MAX_METADATA 128
typedef struct uavf_kmt_entry {
    uint32_t handle;
    int fd;
    uint32_t handle_type; /* DMA_BUF_BIT_EXT or OPAQUE_FD_BIT */
    uint32_t mem_type_bits;
    uint64_t size;
    uint32_t refs;
    uint8_t device_uuid[VK_UUID_SIZE];
    uint32_t metadata_size;
    uint32_t keyed_mutex;
    uint8_t metadata[UAVF_KMT_MAX_METADATA];
} uavf_kmt_entry;

static pthread_mutex_t uavf_kmt_lock = PTHREAD_MUTEX_INITIALIZER;
static uavf_kmt_entry uavf_kmt_table[UAVF_KMT_MAX_ENTRIES];
static uint32_t uavf_kmt_next_handle = 0x40000001u;
static uint64_t uavf_kmt_changes;

/* Called under uavf_kmt_lock. Report the backing retained by the KMT table,
 * one descriptor per entry. Imported Vulkan allocations hold references but
 * do not each contribute another copy of the backing bytes. */
static void uavf_kmt_sample_locked(void)
{
    if (++uavf_kmt_changes != 1 && (uavf_kmt_changes & 255u) != 0) return;

    uint32_t entries = 0;
    uint64_t refs = 0;
    uint64_t backing_bytes = 0;
    for (uint32_t i = 0; i < UAVF_KMT_MAX_ENTRIES; ++i) {
        const uavf_kmt_entry *entry = &uavf_kmt_table[i];
        if (!entry->handle) continue;
        ++entries;
        refs += entry->refs;
        backing_bytes += entry->size;
    }
    VKB_INFO("AVF_KMT changes=%llu live_handles=%u retained_fds=%u allocation_refs=%llu backing_bytes=%llu",
             (unsigned long long)uavf_kmt_changes, entries, entries,
             (unsigned long long)refs, (unsigned long long)backing_bytes);
}

static uint32_t uavf_kmt_register(int fd, uint32_t handle_type, uint32_t mem_type_bits,
                                  uint64_t size, const uint8_t device_uuid[VK_UUID_SIZE])
{
    pthread_mutex_lock(&uavf_kmt_lock);
    for (uint32_t i = 0; i < UAVF_KMT_MAX_ENTRIES; i++) {
        if (!uavf_kmt_table[i].handle && uavf_kmt_next_handle) {
            uint32_t h = uavf_kmt_next_handle++;
            uavf_kmt_table[i].handle = h;
            uavf_kmt_table[i].fd = fd;
            uavf_kmt_table[i].handle_type = handle_type;
            uavf_kmt_table[i].mem_type_bits = mem_type_bits;
            uavf_kmt_table[i].size = size;
            uavf_kmt_table[i].refs = 1;
            memcpy(uavf_kmt_table[i].device_uuid, device_uuid, VK_UUID_SIZE);
            uavf_kmt_sample_locked();
            pthread_mutex_unlock(&uavf_kmt_lock);
            return h;
        }
    }
    pthread_mutex_unlock(&uavf_kmt_lock);
    return 0;
}

static uint32_t uavf_kmt_memory_type_bits(uint32_t handle)
{
    if (!handle) return 0;
    uint32_t bits = 0;
    pthread_mutex_lock(&uavf_kmt_lock);
    for (uint32_t i = 0; i < UAVF_KMT_MAX_ENTRIES; i++) {
        if (uavf_kmt_table[i].handle == handle) {
            bits = uavf_kmt_table[i].mem_type_bits;
            break;
        }
    }
    pthread_mutex_unlock(&uavf_kmt_lock);
    return bits;
}

static VkResult uavf_kmt_texture_metadata(uint32_t handle, const uint8_t uuid[VK_UUID_SIZE],
                                         const uint8_t *publish, uint32_t size, uint8_t *read,
                                         uint32_t *keyed_mutex)
{
    if (!handle || !size || size > UAVF_KMT_MAX_METADATA)
        return VK_ERROR_INVALID_EXTERNAL_HANDLE;
    VkResult result = VK_ERROR_INVALID_EXTERNAL_HANDLE;
    pthread_mutex_lock(&uavf_kmt_lock);
    for (uint32_t i = 0; i < UAVF_KMT_MAX_ENTRIES; i++) {
        uavf_kmt_entry *entry = &uavf_kmt_table[i];
        if (entry->handle != handle || memcmp(entry->device_uuid, uuid, VK_UUID_SIZE))
            continue;
        if (publish) {
            if (!entry->metadata_size) {
                memcpy(entry->metadata, publish, size);
                entry->metadata_size = size;
                entry->keyed_mutex = *keyed_mutex;
            }
            if (entry->metadata_size == size && entry->keyed_mutex == *keyed_mutex &&
                    !memcmp(entry->metadata, publish, size))
                result = VK_SUCCESS;
        } else if (entry->metadata_size == size) {
            memcpy(read, entry->metadata, size);
            *keyed_mutex = entry->keyed_mutex;
            result = VK_SUCCESS;
        }
        break;
    }
    pthread_mutex_unlock(&uavf_kmt_lock);
    return result;
}

static int uavf_kmt_import_compatible(uint32_t handle_type, uint32_t mem_type_bits,
                                     uint64_t exported_size, uint32_t requested_type,
                                     uint64_t requested_size)
{
    if (requested_type >= VK_MAX_MEMORY_TYPES ||
            !(mem_type_bits & (1u << requested_type)) ||
            !requested_size || requested_size > exported_size)
        return 0;

    /* Vulkan opaque FDs preserve the original allocation parameters. */
    return handle_type != VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT ||
           requested_size == exported_size;
}

static int uavf_kmt_acquire(uint32_t handle, const uint8_t device_uuid[VK_UUID_SIZE],
                           uint32_t *out_type, uint32_t *out_mem_bits, uint64_t *out_size)
{
    if (!handle) return -1;
    int dup_fd = -1;
    pthread_mutex_lock(&uavf_kmt_lock);
    for (uint32_t i = 0; i < UAVF_KMT_MAX_ENTRIES; i++) {
        uavf_kmt_entry *entry = &uavf_kmt_table[i];
        if (entry->handle == handle && entry->refs < UINT32_MAX &&
                !memcmp(entry->device_uuid, device_uuid, VK_UUID_SIZE)) {
            dup_fd = fcntl(entry->fd, F_DUPFD_CLOEXEC, 0);
            if (dup_fd >= 0) {
                entry->refs++;
                *out_type = entry->handle_type;
                *out_mem_bits = entry->mem_type_bits;
                *out_size = entry->size;
                uavf_kmt_sample_locked();
            }
            break;
        }
    }
    pthread_mutex_unlock(&uavf_kmt_lock);
    return dup_fd;
}

static void uavf_kmt_release(uint32_t handle)
{
    if (!handle) return;
    pthread_mutex_lock(&uavf_kmt_lock);
    for (uint32_t i = 0; i < UAVF_KMT_MAX_ENTRIES; i++) {
        if (uavf_kmt_table[i].handle == handle) {
            uint32_t remaining = uavf_kmt_table[i].refs - 1;
            if (uavf_kmt_table[i].refs > 1) {
                uavf_kmt_table[i].refs--;
            } else {
                if (uavf_kmt_table[i].fd >= 0) close(uavf_kmt_table[i].fd);
                memset(&uavf_kmt_table[i], 0, sizeof(uavf_kmt_table[i]));
            }
            uavf_kmt_sample_locked();
            VKB_DBG("AVF_KMT_EVENT op=release share=0x%08x refs=%u", handle, remaining);
            break;
        }
    }
    pthread_mutex_unlock(&uavf_kmt_lock);
}

void vkb_sv_vkbAvfMemoryCopy(vkb_srv_call *c)
{
    VkDevice device = (VkDevice)(uintptr_t)vkb_dec_u64(&c->d);
    VkDeviceMemory handle = (VkDeviceMemory)vkb_dec_u64(&c->d);
    uint64_t offset = vkb_dec_u64(&c->d);
    uint32_t bytes = vkb_dec_u32(&c->d);
    uint8_t upload = vkb_dec_u8(&c->d);
    vkb_srv_table *table = c->table;
    if (c->d.err || !table || !table->is_device || device != table->device ||
            !table->parent || c->d.nfds) {
        vkb_srv_bad_message(c);
        return;
    }

    /* upload == 2: KMT Export (handle = VkDeviceMemory) -> (VkResult, u32 kmt_handle, u32 mem_type_bits) */
    if (upload == 2) {
        if (c->d.pos != c->d.len) { vkb_srv_bad_message(c); return; }
        uint32_t kmt_h = 0, mem_bits = 0;
        VkResult res = VK_ERROR_INVALID_EXTERNAL_HANDLE;
        pthread_mutex_lock(&table->lock);
        vkb_srv_mem *em = table->mems[mem_hash(handle)];
        while (em && em->mem != handle) em = em->next;
        if (!em || !table->pd) goto export_done;
        if (em->avf_kmt_handle) {
            kmt_h = em->avf_kmt_handle;
            mem_bits = uavf_kmt_memory_type_bits(kmt_h);
            res = VK_SUCCESS;
            goto export_done;
        }

        int fd = -1;
        uint32_t htype = VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT;
        res = VK_ERROR_FEATURE_NOT_PRESENT;
        /* First check MaliBridge's own emulated dma-heap export_fd1 (used on Mali GPUs
         * whose Vulkan driver supports dma-buf import but not native vkGetMemoryFdKHR export). */
        if (em->export_fd1 > 0) {
            fd = fcntl(em->export_fd1 - 1, F_DUPFD_CLOEXEC, 0);
            if (fd >= 0) res = VK_SUCCESS;
        }

        PFN_vkGetMemoryFdKHR pfn_get_fd = table->real.vkGetMemoryFdKHR;
        PFN_vkGetMemoryFdPropertiesKHR pfn_get_props = table->real.vkGetMemoryFdPropertiesKHR;
        if (fd < 0 && pfn_get_fd) {
            VkMemoryGetFdInfoKHR gi = {
                .sType = VK_STRUCTURE_TYPE_MEMORY_GET_FD_INFO_KHR,
                .memory = handle,
                .handleType = htype,
            };
            res = pfn_get_fd(device, &gi, &fd);
            if (res != VK_SUCCESS || fd < 0) {
                htype = VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT;
                gi.handleType = htype;
                res = pfn_get_fd(device, &gi, &fd);
            }
        }
        mem_bits = em->type < VK_MAX_MEMORY_TYPES ? 1u << em->type : 0;
        if (res == VK_SUCCESS && fd >= 0) {
            if (pfn_get_props && htype == VK_EXTERNAL_MEMORY_HANDLE_TYPE_DMA_BUF_BIT_EXT) {
                VkMemoryFdPropertiesKHR fp = { .sType = VK_STRUCTURE_TYPE_MEMORY_FD_PROPERTIES_KHR };
                if (pfn_get_props(device, htype, fd, &fp) == VK_SUCCESS && fp.memoryTypeBits)
                    mem_bits = fp.memoryTypeBits;
            }
            kmt_h = uavf_kmt_register(fd, htype, mem_bits, em->size, table->pd->uuid);
            if (!kmt_h) {
                close(fd);
                res = VK_ERROR_OUT_OF_HOST_MEMORY;
            } else {
                em->avf_kmt_handle = kmt_h;
                em->avf_kmt_exported = 1;
            }
        }
export_done:
        pthread_mutex_unlock(&table->lock);
        if (res == VK_SUCCESS && kmt_h)
            VKB_DBG("AVF_KMT_EVENT op=export share=0x%08x", kmt_h);
        vkb_enc_u32(&c->r, (uint32_t)res);
        vkb_enc_u32(&c->r, kmt_h);
        vkb_enc_u32(&c->r, mem_bits);
        return;
    }

    /* upload == 3: KMT Import (handle = kmt_handle, offset = alloc_size, bytes = mem_type_index,
     * optional payload u64 dedicated_image) -> (VkResult, u64 remote_mem) */
    if (upload == 3) {
        uint64_t ded_image = 0;
        if (c->d.len - c->d.pos == 8) ded_image = vkb_dec_u64(&c->d);
        else if (c->d.len != c->d.pos) { vkb_srv_bad_message(c); return; }
        if (!table->pd || bytes >= VK_MAX_MEMORY_TYPES || (uint64_t)handle > UINT32_MAX || !handle) {
            vkb_enc_u32(&c->r, (uint32_t)VK_ERROR_INVALID_EXTERNAL_HANDLE);
            vkb_enc_u64(&c->r, 0);
            return;
        }
        uint32_t kmt_h = (uint32_t)(uint64_t)handle;
        uint32_t htype = 0, mem_bits = 0;
        uint64_t exp_size = 0;
        int dup_fd = uavf_kmt_acquire(kmt_h, table->pd->uuid, &htype, &mem_bits, &exp_size);
        if (dup_fd < 0) {
            vkb_enc_u32(&c->r, (uint32_t)VK_ERROR_INVALID_EXTERNAL_HANDLE);
            vkb_enc_u64(&c->r, 0);
            return;
        }
        if (!uavf_kmt_import_compatible(htype, mem_bits, exp_size, bytes, offset)) {
            close(dup_fd);
            uavf_kmt_release(kmt_h);
            vkb_enc_u32(&c->r, (uint32_t)VK_ERROR_INVALID_EXTERNAL_HANDLE);
            vkb_enc_u64(&c->r, 0);
            return;
        }
        VkMemoryDedicatedAllocateInfo dai = {
            .sType = VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO,
            .image = ded_image ? (VkImage)uavf_res_lookup(ded_image) : VK_NULL_HANDLE,
        };
        VkImportMemoryFdInfoKHR imf = {
            .sType = VK_STRUCTURE_TYPE_IMPORT_MEMORY_FD_INFO_KHR,
            .pNext = dai.image ? (const void *)&dai : NULL,
            .handleType = htype,
            .fd = dup_fd,
        };
        VkMemoryAllocateInfo ai = {
            .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
            .pNext = &imf,
            .allocationSize = offset,
            .memoryTypeIndex = bytes,
        };
        VkDeviceMemory imported = VK_NULL_HANDLE;
        vkb_srv_mem *sm = calloc(1, sizeof(*sm));
        VkResult res = sm ? table->real.vkAllocateMemory(device, &ai, NULL, &imported)
                          : VK_ERROR_OUT_OF_HOST_MEMORY;
        if (res != VK_SUCCESS) {
            close(dup_fd);
            uavf_kmt_release(kmt_h);
            free(sm);
            imported = VK_NULL_HANDLE;
        } else {
            sm->mem = imported;
            sm->size = ai.allocationSize;
            sm->type = bytes;
            sm->avf_kmt_handle = kmt_h;
            vkb_mem_track(table, sm);
            VKB_DBG("AVF_KMT_EVENT op=import share=0x%08x bytes=%llu",
                    kmt_h, (unsigned long long)ai.allocationSize);
        }
        vkb_enc_u32(&c->r, (uint32_t)res);
        vkb_enc_u64(&c->r, (uint64_t)imported);
        return;
    }

    /* A wire handle cannot release another device's allocation reference. */
    if (upload == 4) {
        if (c->d.pos != c->d.len) { vkb_srv_bad_message(c); return; }
        vkb_enc_u32(&c->r, (uint32_t)VK_ERROR_INVALID_EXTERNAL_HANDLE);
        return;
    }

    // The exporter publishes immutable texture metadata against its live
    // Vulkan allocation. Readers use the existing bridge share identifier.
    if (upload == 5 || upload == 6) {
        const int publish = upload == 5;
        if ((publish ? offset > UINT32_MAX : offset != 0) || !bytes || bytes > UAVF_KMT_MAX_METADATA ||
                c->d.len - c->d.pos != (publish ? bytes : 0)) {
            vkb_srv_bad_message(c);
            return;
        }
        uint8_t metadata[UAVF_KMT_MAX_METADATA];
        uint32_t keyed_mutex = (uint32_t)offset;
        VkResult res = VK_ERROR_INVALID_EXTERNAL_HANDLE;
        if (publish) vkb_dec_bytes(&c->d, metadata, bytes);
        if (table->pd && publish) {
            pthread_mutex_lock(&table->lock);
            vkb_srv_mem *owner = table->mems[mem_hash(handle)];
            while (owner && owner->mem != handle) owner = owner->next;
            if (owner && owner->avf_kmt_exported)
                res = uavf_kmt_texture_metadata(owner->avf_kmt_handle, table->pd->uuid,
                                               metadata, bytes, NULL, &keyed_mutex);
            pthread_mutex_unlock(&table->lock);
        } else if (table->pd && (uint64_t)handle <= UINT32_MAX && !publish) {
            res = uavf_kmt_texture_metadata((uint32_t)(uint64_t)handle, table->pd->uuid,
                                           NULL, bytes, metadata, &keyed_mutex);
        }
        vkb_enc_u32(&c->r, (uint32_t)res);
        if (!publish && res == VK_SUCCESS) {
            vkb_enc_u32(&c->r, keyed_mutex);
            vkb_enc_bytes(&c->r, metadata, bytes);
        }
        return;
    }

    if (!bytes || bytes > VKB_AVF_COPY_LIMIT || upload > 1 ||
            c->d.len - c->d.pos != (upload ? bytes : 0)) {
        vkb_srv_bad_message(c);
        return;
    }

    VkDeviceSize atom = __atomic_load_n(&table->avf_non_coherent_atom, __ATOMIC_RELAXED);
    if (!atom) {
        VkPhysicalDeviceProperties properties;
        table->parent->real.vkGetPhysicalDeviceProperties(table->physical, &properties);
        atom = properties.limits.nonCoherentAtomSize;
        __atomic_store_n(&table->avf_non_coherent_atom, atom, __ATOMIC_RELAXED);
    }
    VkResult result = VK_ERROR_MEMORY_MAP_FAILED;
    pthread_mutex_lock(&table->lock);
    vkb_srv_mem *memory = table->mems[mem_hash(handle)];
    while (memory && memory->mem != handle) memory = memory->next;
    if (!memory || !memory->avf_copy || !atom || offset >= memory->size ||
            bytes > memory->size - offset || offset % atom ||
            (bytes % atom && bytes != memory->size - offset))
        goto reply;

    result = VK_SUCCESS;
    if (!memory->mapped)
        result = table->real.vkMapMemory(device, handle, 0, VK_WHOLE_SIZE, 0, &memory->mapped);
    if (result != VK_SUCCESS) goto reply;
    VkMappedMemoryRange range = {
        .sType = VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE,
        .memory = handle, .offset = offset, .size = bytes,
    };
    uint8_t *mapped = (uint8_t *)memory->mapped + (size_t)offset;
    if (upload) {
        vkb_dec_bytes(&c->d, mapped, bytes);
        result = table->real.vkFlushMappedMemoryRanges(device, 1, &range);
    } else {
        result = table->real.vkInvalidateMappedMemoryRanges(device, 1, &range);
        vkb_enc_u32(&c->r, (uint32_t)result);
        if (result == VK_SUCCESS) vkb_enc_bytes(&c->r, mapped, bytes);
        pthread_mutex_unlock(&table->lock);
        return;
    }
reply:
    pthread_mutex_unlock(&table->lock);
    vkb_enc_u32(&c->r, (uint32_t)result);
}
