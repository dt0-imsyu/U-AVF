#!/usr/bin/env python3
# SPDX-License-Identifier: Zlib
"""Adapt DXVK render passes, sharing, fences and queue cleanup for the U-AVF ICD."""

import argparse
from pathlib import Path


def edit(source: str, old: str, new: str) -> str:
    if source.count(old) != 1:
        raise SystemExit(f"Unexpected DXVK source: {old.splitlines()[0]}")
    return source.replace(old, new, 1)


def mali_render_passes(src: Path) -> dict[Path, str]:
    device = src / "dxvk/dxvk_device.cpp"
    source = device.read_text(encoding="utf-8")
    before = "    applyTristate(tilerMode, m_options.tilerMode);"
    after = """    // Heaven 4.0 on r49p1 hits GROUP_ERROR_FATAL 0x3c1 with DXVK's
    // tiler policy. Prefer primary recording and the normal flush policy.
    // Keep tessellation enabled and respect explicit dxvk.tilerMode settings.
    if (m_adapter->matchesDriver(VK_DRIVER_ID_ARM_PROPRIETARY, Version(49, 1, 0), Version(49, 2, 0))
     && std::string_view(m_properties.core.properties.deviceName).rfind("Mali-G925", 0) == 0
     && env::getExeName() == "Heaven.exe")
      tilerMode = false;

""" + before
    if source.count(after) == 1:
        return {}
    source = edit(source, '#include "dxvk_device.h"',
                  '#include "dxvk_device.h"\n#include "../util/util_env.h"\n#include <string_view>')
    return {device: edit(source, before, after)}


def queue_cleanup(src: Path) -> dict[Path, str]:
    files = {}
    # The LogonUI crash stack reached std::terminate from the command-list
    # destructor on the submit thread. Discarded pools do not need to be reset.
    # Successful submissions can still recycle their pools after completion.
    cmdlist = src / "dxvk/dxvk_cmdlist.cpp"
    source = edit(cmdlist.read_text(encoding="utf-8"),
                  """  void DxvkCommandPool::reset() {
    auto vk = m_device->vkd();

    if (m_nextPrimary || m_nextSecondary) {
      if (vk->vkResetCommandPool(vk->device(), m_commandPool, 0))
        throw DxvkError("DxvkCommandPool: Failed to reset command pool");

      m_nextPrimary = 0;
      m_nextSecondary = 0;
    }
  }""",
                  """  VkResult DxvkCommandPool::reset() {
    if (!m_nextPrimary && !m_nextSecondary)
      return VK_SUCCESS;

    auto vk = m_device->vkd();
    VkResult status = vk->vkResetCommandPool(vk->device(), m_commandPool, 0);
    if (status == VK_SUCCESS) {
      m_nextPrimary = 0;
      m_nextSecondary = 0;
    }
    return status;
  }""")
    source = edit(source, """  DxvkCommandList::~DxvkCommandList() {
    this->reset();
  }""", """  DxvkCommandList::~DxvkCommandList() {
    this->releaseResources(false);
  }""")
    source = edit(source, "  void DxvkCommandList::reset() {",
                  "  void DxvkCommandList::releaseResources(bool recycleDescriptors) {")
    source = edit(source, """    for (const auto& descriptorPools : m_descriptorPools)
      descriptorPools.second->recycleDescriptorPool(descriptorPools.first);""",
                           """    if (recycleDescriptors) {
      for (const auto& descriptorPools : m_descriptorPools)
        descriptorPools.second->recycleDescriptorPool(descriptorPools.first);
    }""")
    files[cmdlist] = edit(source, """    // Reset actual command buffers and pools
    m_graphicsPool->reset();
    m_transferPool->reset();
  }""", """  }


  VkResult DxvkCommandList::reset() {
    VkResult status = m_graphicsPool->reset();
    if (status == VK_SUCCESS && m_graphicsPool.ptr() != m_transferPool.ptr())
      status = m_transferPool->reset();

    // A failed list will be destroyed and will release its resources there.
    if (status == VK_SUCCESS)
      this->releaseResources(true);

    return status;
  }""")

    cmdlist_header = src / "dxvk/dxvk_cmdlist.h"
    source = edit(cmdlist_header.read_text(encoding="utf-8"),
                  "     * \\brief Resets command pool and all command buffers\n     */\n    void reset();",
                  "     * \\brief Resets command pool and all command buffers\n     */\n    VkResult reset();")
    source = edit(source, "    void reset();\n    \n    void updateDescriptorSets(",
                  "    VkResult reset();\n\n    void updateDescriptorSets(")
    files[cmdlist_header] = edit(source, "  private:\n    \n    DxvkDevice*               m_device;",
                                 "  private:\n\n    void releaseResources(bool recycleDescriptors);\n\n"
                                 "    DxvkDevice*               m_device;")

    queue = src / "dxvk/dxvk_queue.cpp"
    source = edit(queue.read_text(encoding="utf-8"), '#include "dxvk_queue.h"',
                  '#include "dxvk_queue.h"\n#include "uavf-dxvk-queue-log.h"')
    source = edit(source, """          entry.timelines = m_timelines;
        } else if (entry.present.presenter != nullptr) {""", """          entry.timelines = m_timelines;
          uavfLogQueueError("submit-list", entry.result, entry.timelines.graphics, entry.timelines.transfer);
        } else if (entry.present.presenter != nullptr) {""")
    source = edit(source, """          entry.result = entry.present.presenter->presentImage(
            entry.present.frameId, entry.latency.tracker);

          if (entry.latency.tracker) {""", """          entry.result = entry.present.presenter->presentImage(
            entry.present.frameId, entry.latency.tracker);
          if (entry.result == VK_ERROR_DEVICE_LOST)
            uavfLogQueueError("present", entry.result, m_timelines.graphics, m_timelines.transfer);
          if (entry.latency.tracker) {""")
    source = edit(source, """          status = vk->vkWaitSemaphores(vk->device(), &waitInfo, ~0ull);
""", """          status = vk->vkWaitSemaphores(vk->device(), &waitInfo, ~0ull);
          uavfLogQueueError("wait-timeline", status, entry.timelines.graphics, entry.timelines.transfer);
""")
    files[queue] = edit(source, """      if (entry.submit.cmdList != nullptr) {
        entry.submit.cmdList->reset();
        m_device->recycleCommandList(entry.submit.cmdList);
      }""", """      if (entry.submit.cmdList != nullptr && m_lastError != VK_ERROR_DEVICE_LOST) {
        VkResult status = entry.submit.cmdList->reset();
        if (status == VK_SUCCESS) {
          m_device->recycleCommandList(entry.submit.cmdList);
        } else {
          uavfLogQueueError("reset-pool", status, entry.timelines.graphics, entry.timelines.transfer);
          Logger::err(str::format("DxvkSubmissionQueue: Command pool reset failed: ", status));
          if (status == VK_ERROR_DEVICE_LOST)
            m_lastError = status;
        }
      }""")
    files[queue.with_name("uavf-dxvk-queue-log.h")] = Path(__file__).with_name(
        "uavf-dxvk-queue-log.h"
    ).read_text(encoding="utf-8")
    return files


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, help="Dedicated DXVK build checkout")
    parser.add_argument("--mali-only", action="store_true",
                        help="Apply only the r49p1 render-pass fix to an existing QA DXVK checkout")
    args = parser.parse_args()
    src = args.source / "src"
    files = mali_render_passes(src)
    if args.mali_only:
        for path, source in files.items():
            path.write_text(source, encoding="utf-8")
        return
    folder = src / "d3d11"

    texture = folder / "d3d11_texture.cpp"
    source = edit(texture.read_text(encoding="utf-8"), """    HANDLE hSharedHandle;

    if (m_desc.MiscFlags & D3D11_RESOURCE_MISC_SHARED_NTHANDLE)
      hSharedHandle = m_image->sharedHandle();
    else
      hSharedHandle = openKmtHandle( m_image->sharedHandle() );

    DxvkSharedTextureMetadata metadata;""", """    DxvkSharedTextureMetadata metadata = {};""")
    source = edit(source, """    if (hSharedHandle == INVALID_HANDLE_VALUE || !setSharedMetadata(hSharedHandle, &metadata, sizeof(metadata))) {""", """#ifdef _WIN32
    if (!(m_desc.MiscFlags & D3D11_RESOURCE_MISC_SHARED_NTHANDLE)) {
      auto device = m_device->GetDXVKDevice();
      using Publish = VkResult (VKAPI_PTR *)(VkDevice, VkDeviceMemory, const void*, uint32_t, VkBool32);
      auto publish = reinterpret_cast<Publish>(device->vkd()->sym("uavfVkSetSharedTextureMetadata"));
      if (publish) {
        static_assert(sizeof(DxvkSharedTextureMetadata) <= 128);
        if (m_image->sharedHandle() == INVALID_HANDLE_VALUE ||
            publish(device->handle(), m_image->getMemoryInfo().memory, &metadata, sizeof(metadata),
              (m_desc.MiscFlags & D3D11_RESOURCE_MISC_SHARED_KEYEDMUTEX) != 0) != VK_SUCCESS)
          throw DxvkError("D3D11: Failed to publish U-AVF shared texture metadata");
        return;
      }
    }
#endif
    HANDLE hSharedHandle = m_desc.MiscFlags & D3D11_RESOURCE_MISC_SHARED_NTHANDLE
      ? m_image->sharedHandle() : openKmtHandle(m_image->sharedHandle());
    if (hSharedHandle == INVALID_HANDLE_VALUE || !setSharedMetadata(hSharedHandle, &metadata, sizeof(metadata))) {""")
    files[texture] = edit(source, """    if (imageInfo.sharing.mode == DxvkSharedHandleMode::Export)
      ExportImageInfo();""", """#ifdef _WIN32
    if (imageInfo.sharing.mode == DxvkSharedHandleMode::Import &&
        (m_desc.MiscFlags & D3D11_RESOURCE_MISC_SHARED_KEYEDMUTEX) &&
        !(m_desc.MiscFlags & D3D11_RESOURCE_MISC_SHARED_NTHANDLE)) {
      auto device = m_device->GetDXVKDevice();
      using OpenMutex = VkResult (VKAPI_PTR *)(VkDevice, VkDeviceMemory, HANDLE, uint32_t);
      auto openMutex = reinterpret_cast<OpenMutex>(device->vkd()->sym("uavfVkOpenSharedTextureMutex"));
      if (openMutex && openMutex(device->handle(), m_image->getMemoryInfo().memory, hSharedHandle,
                                 sizeof(DxvkSharedTextureMetadata)) != VK_SUCCESS)
        throw DxvkError("D3D11: Failed to open U-AVF shared texture mutex");
    }
#endif
    if (imageInfo.sharing.mode == DxvkSharedHandleMode::Export)
      ExportImageInfo();""")

    device = folder / "d3d11_device.cpp"
    source = edit(device.read_text(encoding="utf-8"), """    HANDLE ntHandle = IsKmtHandle ? openKmtHandle(hResource) : hResource;

    if (ntHandle == INVALID_HANDLE_VALUE) {
      Logger::warn(str::format("D3D11Device::OpenSharedResourceGeneric: Handle not found: ", hResource));
      return E_INVALIDARG;
    }

    DxvkSharedTextureMetadata metadata;
    bool ret = getSharedMetadata(ntHandle, &metadata, sizeof(metadata), NULL);

    if (IsKmtHandle)
      ::CloseHandle(ntHandle);""", """    DxvkSharedTextureMetadata metadata = {};
    using ReadMetadata = VkResult (VKAPI_PTR *)(VkDevice, HANDLE, void*, uint32_t);
    auto readMetadata = IsKmtHandle ? reinterpret_cast<ReadMetadata>(
      m_dxvkDevice->vkd()->sym("uavfVkGetSharedTextureMetadata")) : nullptr;
    bool ret;
    if (readMetadata) {
      ret = readMetadata(m_dxvkDevice->handle(), hResource, &metadata, sizeof(metadata)) == VK_SUCCESS;
    } else {
      HANDLE ntHandle = IsKmtHandle ? openKmtHandle(hResource) : hResource;
      if (ntHandle == INVALID_HANDLE_VALUE) {
        Logger::warn(str::format("D3D11Device::OpenSharedResourceGeneric: Handle not found: ", hResource));
        return E_INVALIDARG;
      }
      ret = getSharedMetadata(ntHandle, &metadata, sizeof(metadata), nullptr);
      if (IsKmtHandle)
        ::CloseHandle(ntHandle);
    }""")
    files[device] = edit(source, """      texture->QueryInterface(ReturnedInterface, ppResource);
      return S_OK;""", """      return texture->QueryInterface(ReturnedInterface, ppResource);""")

    resource = folder / "d3d11_resource.cpp"
    source = edit(resource.read_text(encoding="utf-8"), """    if (!m_supported) {
      if (!m_warned) {""", """#ifdef _WIN32
    {
      auto device = m_device->GetDXVKDevice();
      using Acquire = VkResult (VKAPI_PTR *)(VkDevice, VkDeviceMemory, uint64_t, uint32_t);
      auto acquire = reinterpret_cast<Acquire>(device->vkd()->sym("uavfVkAcquireSharedTextureMutex"));
      if (acquire) {
        auto texture = GetCommonTexture(m_resource);
        if (!texture)
          return DXGI_ERROR_INVALID_CALL;
        VkResult result = acquire(device->handle(), texture->GetImage()->getMemoryInfo().memory,
                                  Key, dwMilliseconds);
        switch (result) {
          case VK_SUCCESS: return S_OK;
          case VK_TIMEOUT: return WAIT_TIMEOUT;
          case VK_ERROR_DEVICE_LOST: return WAIT_ABANDONED;
          default: return DXGI_ERROR_INVALID_CALL;
        }
      }
    }
#endif
    if (!m_supported) {
      if (!m_warned) {""")
    source = edit(source, """    if (!m_supported)
      return S_OK;

    D3D11CommonTexture* texture""", """    using Release = VkResult (VKAPI_PTR *)(VkDevice, VkDeviceMemory, uint64_t);
    Release uavfRelease = nullptr;
#ifdef _WIN32
    uavfRelease = reinterpret_cast<Release>(
      m_device->GetDXVKDevice()->vkd()->sym("uavfVkReleaseSharedTextureMutex"));
#endif
    if (!m_supported && !uavfRelease)
      return S_OK;

    D3D11CommonTexture* texture""")
    source = edit(source, """      context->WaitForResource(*texture->GetImage(), DxvkCsThread::SynchronizeAll, D3D11_MAP_READ_WRITE, 0);
    }

    VkResult vr = dxvkDevice->vkd()->wine_vkReleaseKeyedMutex(""", """      if (!context->WaitForResource(*texture->GetImage(), DxvkCsThread::SynchronizeAll, D3D11_MAP_READ_WRITE, 0))
        return DXGI_ERROR_INVALID_CALL;
    }

    if (uavfRelease && FAILED(m_device->GetDeviceRemovedReason()))
      return DXGI_ERROR_DEVICE_REMOVED;
    if (uavfRelease)
      return uavfRelease(dxvkDevice->handle(), texture->GetImage()->getMemoryInfo().memory, Key) == VK_SUCCESS
        ? S_OK : DXGI_ERROR_INVALID_CALL;
    VkResult vr = dxvkDevice->vkd()->wine_vkReleaseKeyedMutex(""")
    files[resource] = source

    fence = folder.parent / "dxvk/dxvk_fence.cpp"
    source = edit(fence.read_text(encoding="utf-8"), """      if (externalFeatures & VK_EXTERNAL_SEMAPHORE_FEATURE_EXPORTABLE_BIT)
        typeInfo.pNext = &exportInfo;
      else
        Logger::warn(str::format("Exporting semaphores of type ", info.sharedType, " not supported by device"));""", """      const bool exportable = (externalFeatures & VK_EXTERNAL_SEMAPHORE_FEATURE_EXPORTABLE_BIT) &&
        (info.sharedHandle == INVALID_HANDLE_VALUE ||
         (externalProperties.exportFromImportedHandleTypes & info.sharedType));
      if (exportable)
        typeInfo.pNext = &exportInfo;
      else if (info.sharedHandle == INVALID_HANDLE_VALUE)
        throw DxvkError("Device cannot export the requested shared timeline semaphore");
      else
        m_info.sharedType = VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_FLAG_BITS_MAX_ENUM;

      // An independent semaphore can never receive the producer's signal.
      if (info.sharedHandle != INVALID_HANDLE_VALUE &&
          !(externalFeatures & VK_EXTERNAL_SEMAPHORE_FEATURE_IMPORTABLE_BIT))
        throw DxvkError("Device cannot import the requested shared timeline semaphore");""")
    files[fence] = edit(source, """    if (info.sharedHandle != INVALID_HANDLE_VALUE) {
      if (externalFeatures & VK_EXTERNAL_SEMAPHORE_FEATURE_IMPORTABLE_BIT) {
        VkImportSemaphoreWin32HandleInfoKHR importInfo = { VK_STRUCTURE_TYPE_IMPORT_SEMAPHORE_WIN32_HANDLE_INFO_KHR };
        importInfo.semaphore = m_semaphore;
        importInfo.handleType = info.sharedType;
        importInfo.handle = info.sharedHandle;

        vr = m_vkd->vkImportSemaphoreWin32HandleKHR(m_vkd->device(), &importInfo);
        if (vr != VK_SUCCESS)
          throw DxvkError("Failed to import timeline semaphore");
      } else {
        Logger::warn(str::format("Importing semaphores of type ", info.sharedType, " not supported by device"));
      }
    }""", """    if (info.sharedHandle != INVALID_HANDLE_VALUE) {
      VkImportSemaphoreWin32HandleInfoKHR importInfo = { VK_STRUCTURE_TYPE_IMPORT_SEMAPHORE_WIN32_HANDLE_INFO_KHR };
      importInfo.semaphore = m_semaphore;
      importInfo.handleType = info.sharedType;
      importInfo.handle = info.sharedHandle;

      vr = m_vkd->vkImportSemaphoreWin32HandleKHR(m_vkd->device(), &importInfo);
      if (vr != VK_SUCCESS) {
        m_vkd->vkDestroySemaphore(m_vkd->device(), m_semaphore, nullptr);
        throw DxvkError(str::format("Failed to import timeline semaphore: ", vr));
      }
    }""")

    files.update(queue_cleanup(src))

    for path, source in files.items():
        path.write_text(source, encoding="utf-8")


if __name__ == "__main__":
    main()
