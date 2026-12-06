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
        default:
            break;
        }
        VKB_WARN("unsupported AVF memory allocation parameter sType=%d", entry->sType);
        return 0;
    }
    return 1;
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
            !table->parent || c->d.nfds || !bytes || bytes > VKB_AVF_COPY_LIMIT || upload > 1 ||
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
