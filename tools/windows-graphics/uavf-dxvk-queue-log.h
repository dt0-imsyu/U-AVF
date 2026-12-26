// SPDX-License-Identifier: Zlib
#pragma once

#include <cstdint>

#ifdef _WIN32
#include <windows.h>
#include <atomic>
#include <cstdio>
#include <cstring>
#endif

namespace dxvk {

inline void uavfLogQueueError(const char* operation, VkResult result, uint64_t graphics, uint64_t transfer) {
#ifdef _WIN32
  if (result == VK_SUCCESS)
    return;

  static std::atomic<unsigned> remaining{16};
  auto budget = remaining.load(std::memory_order_relaxed);
  do {
    if (!budget)
      return;
  } while (!remaining.compare_exchange_weak(budget, budget - 1, std::memory_order_relaxed));

  // Use the existing UMD trace so the 4056 reader can correlate the original
  // Vulkan status with the D3D11 fence and guest uptime without another endpoint.
  wchar_t path[MAX_PATH];
  const wchar_t suffix[] = L"\\Temp\\uavf_umd.log";
  const auto length = GetWindowsDirectoryW(path, MAX_PATH);
  if (!length || length > MAX_PATH - ARRAYSIZE(suffix))
    return;
  std::memcpy(path + length, suffix, sizeof(suffix));

  HANDLE file = CreateFileW(path, FILE_APPEND_DATA | FILE_READ_ATTRIBUTES,
    FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, nullptr,
    OPEN_EXISTING, FILE_FLAG_OPEN_REPARSE_POINT, nullptr);
  if (file == INVALID_HANDLE_VALUE)
    return;

  BY_HANDLE_FILE_INFORMATION info;
  if (GetFileType(file) == FILE_TYPE_DISK && GetFileInformationByHandle(file, &info)
      && !(info.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT))
      && !info.nFileSizeHigh && info.nFileSizeLow < 8u * 1024u * 1024u) {
    char line[224];
    int size = std::snprintf(line, sizeof(line),
      "[%llu pid=%lu tid=%lu] DXVK: %s VkResult=%d graphics=%llu transfer=%llu\r\n",
      static_cast<unsigned long long>(GetTickCount64()), GetCurrentProcessId(), GetCurrentThreadId(),
      operation, static_cast<int>(result), static_cast<unsigned long long>(graphics),
      static_cast<unsigned long long>(transfer));
    DWORD written;
    if (size > 0 && static_cast<size_t>(size) < sizeof(line))
      WriteFile(file, line, static_cast<DWORD>(size), &written, nullptr);
  }
  CloseHandle(file);
#else
  (void)operation;
  (void)result;
  (void)graphics;
  (void)transfer;
#endif
}

}
