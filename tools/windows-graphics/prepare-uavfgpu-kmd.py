#!/usr/bin/env python3
# SPDX-License-Identifier: BSD-3-Clause
"""Stage viogpu3d (BSD-3) and patch it with UAVF_ACPI_BUS software-bus support for ACPI\\UAV0001."""

import shutil
import sys
from pathlib import Path


def patch_func_head(path: Path, sig: str, body: str) -> None:
    txt = path.read_text(encoding="utf-8")
    idx = txt.find(sig)
    if idx < 0:
        raise SystemExit(f"Signature not found in {path.name}: {sig}")
    brace = txt.find("{", idx)
    if brace < 0:
        raise SystemExit(f"Opening brace not found for {sig}")
    txt = txt[: brace + 1] + "\n" + body + "\n" + txt[brace + 1 :]
    path.write_text(txt, encoding="utf-8")


def replace_once(path: Path, old: str, new: str) -> None:
    source = path.read_text(encoding="utf-8")
    if source.count(old) != 1:
        raise SystemExit(f"Unexpected upstream {path.name}: {old.splitlines()[0]}")
    path.write_text(source.replace(old, new, 1), encoding="utf-8")


def prepare_acpi_blt(root: Path) -> None:
    device = root / "viogpu_device.cpp"
    allocation = root / "viogpu_allocation.cpp"
    command = root / "viogpu_command.cpp"
    replace_once(root.parent / "common/virgl_hw.h", "// Resource bind flags for kernel allocations",
                 "// Mesa virgl protocol format for one byte of alpha.\n#define VIRGL_FORMAT_A8_UNORM 10\n\n"
                 "// Resource bind flags for kernel allocations")
    patch_func_head(device, "NTSTATUS VioGpuDevice::GenerateBltPresent(", """#ifdef UAVF_ACPI_BUS
    // The ACPI adapter has no VirGL control queue. Copy guest-backed linear
    // surfaces in the scheduled packet, including a guest-backed primary.
    {
        VioGpuAllocation *source = srcDev->GetAllocation();
        VioGpuAllocation *destination = dstDev->GetAllocation();
        if (!source || !destination)
            return STATUS_INVALID_HANDLE;
        if (!source->CanCpuBltTo(destination) || pPresent->Flags.SrcColorKey ||
            pPresent->Flags.DstColorKey || pPresent->Flags.LinearToSrgb ||
            pPresent->Flags.Rotate)
            return STATUS_GRAPHICS_CANNOTCOLORCONVERT;
        const RECT &srcRect = pPresent->SrcRect;
        const RECT &dstRect = pPresent->DstRect;
        const LONGLONG dx = (LONGLONG)srcRect.left - dstRect.left;
        const LONGLONG dy = (LONGLONG)srcRect.top - dstRect.top;
        if ((LONGLONG)srcRect.right - dstRect.right != dx ||
            (LONGLONG)srcRect.bottom - dstRect.bottom != dy ||
            dx < -MAXLONG || dx > MAXLONG || dy < -MAXLONG || dy > MAXLONG ||
            dstRect.right <= dstRect.left || dstRect.bottom <= dstRect.top)
            return STATUS_INVALID_PARAMETER;

        const UINT offset = pPresent->MultipassOffset;
        if (offset > pPresent->SubRectCnt || (pPresent->SubRectCnt && !pPresent->pDstSubRects))
            return STATUS_INVALID_PARAMETER;
        if (offset == pPresent->SubRectCnt)
            return STATUS_SUCCESS;
        constexpr UINT fixedBytes = sizeof(VIOGPU_COMMAND_HDR) + FIELD_OFFSET(VIOGPU_BLT_CPU_COPY_CMD, rects);
        static_assert(fixedBytes + VIOGPU_BLT_CPU_COPY_MAX_RECTS * sizeof(RECT) <= VIOGPU_DMA_PRIV_BODY_MAX);
        const UINT bytes = min(pPresent->DmaSize, (UINT)VIOGPU_DMA_PRIV_BODY_MAX);
        if (bytes < fixedBytes + sizeof(RECT))
            return STATUS_GRAPHICS_INSUFFICIENT_DMA_BUFFER;
        VIOGPU_BLT_CPU_COPY_CMD copy = {};
        copy.dx = (INT)dx;
        copy.dy = (INT)dy;
        copy.count = min(pPresent->SubRectCnt - offset,
                         min((UINT)VIOGPU_BLT_CPU_COPY_MAX_RECTS, (bytes - fixedBytes) / (UINT)sizeof(RECT)));
        RtlCopyMemory(copy.rects, pPresent->pDstSubRects + offset, sizeof(RECT) * copy.count);
        const UINT bodySize = FIELD_OFFSET(VIOGPU_BLT_CPU_COPY_CMD, rects) + sizeof(RECT) * copy.count;
        VIOGPU_COMMAND_HDR packet = {};
        packet.type = VIOGPU_CMD_BLT_CPU_COPY;
        packet.size = bodySize;
        UCHAR *buffer = (UCHAR *)pPresent->pDmaBuffer;
        RtlCopyMemory(buffer, &packet, sizeof(packet));
        RtlCopyMemory(buffer + sizeof(packet), &copy, bodySize);
        pPresent->pDmaBuffer = buffer + sizeof(packet) + bodySize;
        pPresent->MultipassOffset = offset + copy.count;
        return pPresent->MultipassOffset < pPresent->SubRectCnt ?
               STATUS_GRAPHICS_INSUFFICIENT_DMA_BUFFER : STATUS_SUCCESS;
    }
#endif""")
    replace_once(allocation, "BOOLEAN VioGpuAllocation::CanCpuBltTo(VioGpuAllocation *dst)", """static UINT LinearBltPixelBytes(ULONG format)
{
#ifdef UAVF_ACPI_BUS
    if (format == VIRGL_FORMAT_A8_UNORM)
        return 1;
#endif
    return IsLinear32BppVirtioFormat(format) ? 4 : 0;
}

BOOLEAN VioGpuAllocation::CanCpuBltTo(VioGpuAllocation *dst)""")
    replace_once(allocation, """    if (dst == NULL || dst == this || m_IsBlob || dst->m_IsBlob || !IsLinear32BppVirtioFormat(m_3dOptions.format) ||
        !IsLinear32BppVirtioFormat(dst->m_3dOptions.format))
    {
        return FALSE;
    }""", """    const UINT pixelBytes = LinearBltPixelBytes(m_3dOptions.format);
    if (dst == NULL || dst == this || m_IsBlob || dst->m_IsBlob || !pixelBytes ||
        pixelBytes != LinearBltPixelBytes(dst->m_3dOptions.format))
        return FALSE;
#ifdef UAVF_ACPI_BUS
    // A byte copy preserves alpha and channel order only for identical formats.
    if (!IsCoherent() || !dst->IsCoherent() || m_3dOptions.format != dst->m_3dOptions.format)
        return FALSE;
#endif""")
    replace_once(allocation, """    return sw > 0 && sh > 0 && dw > 0 && dh > 0 && (ULONGLONG)sw * 4 * sh <= m_Size &&
           (ULONGLONG)dw * 4 * dh <= dst->m_Size;""", """    return sw > 0 && sh > 0 && dw > 0 && dh > 0 && (ULONGLONG)sw * pixelBytes * sh <= m_Size &&
           (ULONGLONG)dw * pixelBytes * dh <= dst->m_Size;""")
    replace_once(allocation, "    const SIZE_T sstride = (SIZE_T)sw * 4, dstride = (SIZE_T)dw * 4;", """    const UINT pixelBytes = LinearBltPixelBytes(m_3dOptions.format);
    const SIZE_T sstride = (SIZE_T)sw * pixelBytes, dstride = (SIZE_T)dw * pixelBytes;""")
    replace_once(allocation, "        const SIZE_T row = (SIZE_T)(x1 - x0) * 4;",
                 "        const SIZE_T row = (SIZE_T)(x1 - x0) * pixelBytes;")
    replace_once(allocation, """            RtlCopyMemory(d + (SIZE_T)y * dstride + (SIZE_T)x0 * 4,
                          s + (SIZE_T)(y + dy) * sstride + (SIZE_T)(x0 + dx) * 4, row);""", """            RtlCopyMemory(d + (SIZE_T)y * dstride + (SIZE_T)x0 * pixelBytes,
                          s + (SIZE_T)(y + dy) * sstride + (SIZE_T)(x0 + dx) * pixelBytes, row);""")
    replace_once(allocation, """        LONG x0 = max(rects[i].left, max(0L, (LONG)-dx));
        LONG y0 = max(rects[i].top, max(0L, (LONG)-dy));
        LONG x1 = min(rects[i].right, min(dw, sw - (LONG)dx));
        LONG y1 = min(rects[i].bottom, min(dh, sh - (LONG)dy));""", """        const LONGLONG x0 = max((LONGLONG)rects[i].left, max(0LL, -(LONGLONG)dx));
        const LONGLONG y0 = max((LONGLONG)rects[i].top, max(0LL, -(LONGLONG)dy));
        const LONGLONG x1 = min((LONGLONG)rects[i].right, min((LONGLONG)dw, (LONGLONG)sw - dx));
        const LONGLONG y1 = min((LONGLONG)rects[i].bottom, min((LONGLONG)dh, (LONGLONG)sh - dy));""")
    replace_once(allocation, """        x0 = max(x0, 0L);
        y0 = max(y0, 0L);
""", "")
    replace_once(device, """    if (pPresent->Flags.Blt)
    {
        // The blt-present src""", """    if (pPresent->Flags.Blt)
    {
#ifdef UAVF_ACPI_BUS
        if (!src || !dst || !pPresent->pDmaBuffer ||
            !pPresent->pDmaBufferPrivateData ||
            pPresent->DmaBufferPrivateDataSize < sizeof(VIOGPU_DMA_PRIVATE))
        {
            m_pAdapter->commander.Unstamp(cmd);
            cmd->FreeUnrun();
            return STATUS_INVALID_PARAMETER;
        }
        char *start = (char *)pPresent->pDmaBuffer;
        NTSTATUS status = GenerateBltPresent(pPresent, src, dst);
        if (start != pPresent->pDmaBuffer)
        {
            cmd->SetKmdAuthored();
            cmd->MirrorBody(pPresent->pDmaBufferPrivateData, pPresent->DmaBufferPrivateDataSize,
                            start, (char *)pPresent->pDmaBuffer - start);
        }
        else
        {
            m_pAdapter->commander.Unstamp(cmd);
            cmd->FreeUnrun();
        }
        return status;
#endif
        // The blt-present src""")
    replace_once(command, """                    if (src == NULL || dst == NULL)
                    {
                        break;
                    }
                    // Park the packet""", """#ifdef UAVF_ACPI_BUS
                    if (src && dst && src->CpuBltTo(dst, body.rects, body.count, body.dx, body.dy))
                    {
                        m_pAdapter->vidpn.RearmFlipIfScanout(dst);
                    }
                    else
                    {
                        // The scheduled copy did not execute. Report its own
                        // fence as faulted so the epilogue cannot complete it.
                        if (InterlockedExchange(&m_notified, 1) == 0)
                        {
                            DXGKARGCB_NOTIFY_INTERRUPT_DATA fault = {};
                            fault.InterruptType = DXGK_INTERRUPT_DMA_FAULTED;
                            fault.DmaFaulted.FaultedFenceId = m_FenceId;
                            fault.DmaFaulted.Status = STATUS_GRAPHICS_GPU_EXCEPTION_ON_DEVICE;
                            fault.DmaFaulted.NodeOrdinal = m_NodeOrdinal;
                            fault.DmaFaulted.EngineOrdinal = m_EngineOrdinal;
                            m_pAdapter->NotifyInterrupt(&fault, TRUE);
                        }
                        goto end;
                    }
                    break;
#endif
                    if (src == NULL || dst == NULL)
                    {
                        break;
                    }
                    // Park the packet""")


def main() -> None:
    if len(sys.argv) != 3:
        raise SystemExit("Usage: prepare-uavfgpu-kmd.py <vgpu3d-dir> <stage-dir>")
    vgpu3d = Path(sys.argv[1])
    stage = Path(sys.argv[2])
    if stage.exists():
        shutil.rmtree(stage)
    shutil.copytree(vgpu3d / "src/kmd3d/viogpu", stage / "viogpu")
    shutil.copytree(vgpu3d / "src/kmd3d/VirtIO", stage / "VirtIO")
    shutil.copytree(vgpu3d / "build/stubs", stage / "stubs")

    adapter_cpp = stage / "viogpu/viogpu3d/viogpu_adapter.cpp"
    queue_cpp = stage / "viogpu/common/viogpu_queue.cpp"
    driver_cpp = stage / "viogpu/viogpu3d/driver.cpp"
    prepare_acpi_blt(driver_cpp.parent)

    # The ACPI adapter owns no boot framebuffer BAR. Leave the ACPI
    # enumerator's shared PnP dispatch alone on add and remove.
    driver = driver_cpp.read_text(encoding="utf-8")
    for line in (
        "    VioGpuInstallDisplayFixup(pPhysicalDeviceObject);",
        "        VioGpuRemoveDisplayFixup(pAdapter->GetPhysicalDevice());",
    ):
        if driver.count(line) != 1:
            raise SystemExit("Unexpected upstream display resource fixup")
        driver = driver.replace(line, f"#ifndef UAVF_ACPI_BUS\n{line}\n#endif", 1)
    driver_cpp.write_text(driver, encoding="utf-8")

    # 0. CheckHardware: no PCI config space on ACPI\UAV0001
    patch_func_head(adapter_cpp, "BOOLEAN VioGpuAdapter::CheckHardware()", """#ifdef UAVF_ACPI_BUS
    PAGED_CODE();
    return TRUE;
#endif""")

    # 1. GetPCIInfo: no PCI bus on ACPI\UAV0001
    patch_func_head(adapter_cpp, "NTSTATUS VioGpuAdapter::GetPCIInfo(void)", """#ifdef UAVF_ACPI_BUS
    PAGED_CODE();
    return STATUS_SUCCESS;
#endif""")

    # 2. HWInit: software-backed virtual display + WDDM 2.2 feature bits on ACPI\UAV0001
    patch_func_head(adapter_cpp, "NTSTATUS VioGpuAdapter::HWInit(PCM_RESOURCE_LIST pResList)", """#ifdef UAVF_ACPI_BUS
    PAGED_CODE();
    UNREFERENCED_PARAMETER(pResList);
    m_u64HostFeatures = (1ULL << VIRTIO_GPU_F_VIRGL) |
                        (1ULL << VIRTIO_GPU_F_RESOURCE_BLOB) |
                        (1ULL << VIRTIO_GPU_F_CONTEXT_INIT) |
                        (1ULL << VIRTIO_F_VERSION_1);
    m_u64GuestFeatures = m_u64HostFeatures;
    m_u32NumScanouts = 1;
    m_u32NumCapsets = 2;
    m_supportedCapsetIDs = (1ULL << VIRTIO_GPU_CAPSET_VIRGL2) | (1ULL << VIRTIO_GPU_CAPSET_VENUS);
    if (!frameSegment.Init(16 * 1024 * 1024, NULL)) return STATUS_INSUFFICIENT_RESOURCES;
    if (!m_GpuBuf.Init(256)) return STATUS_INSUFFICIENT_RESOURCES;
    ctrlQueue.SetGpuBuf(&m_GpuBuf);
    m_CursorQueue.SetGpuBuf(&m_GpuBuf);
    if (!resourceIdr.Init(1)) return STATUS_INSUFFICIENT_RESOURCES;
    if (!ctxIdr.Init(1)) return STATUS_INSUFFICIENT_RESOURCES;
    SetHardwareInit(TRUE);
    return STATUS_SUCCESS;
#endif""")

    # PnP remove and powerdown both enter VioGpuAdapterClose. The ACPI
    # queue completes synchronously and has no virtqueue or ISR to reset.
    patch_func_head(adapter_cpp, "void VioGpuAdapter::VioGpuAdapterClose()", """#ifdef UAVF_ACPI_BUS
    PAGED_CODE();
    if (IsHardwareInit())
    {
        SetHardwareInit(FALSE);
        vidpn.Powerdown();
        BltFlush(FALSE, TRUE);
        DropCursor();
    }
    return;
#endif""")

    # 3. HWClose: the software queue and backing pools are owned by the adapter.
    patch_func_head(adapter_cpp, "NTSTATUS VioGpuAdapter::HWClose(void)", """#ifdef UAVF_ACPI_BUS
    PAGED_CODE();
    SetHardwareInit(FALSE);
    return STATUS_SUCCESS;
#endif""")

    # 3b. ResetDevice: no PCI virtio reset on ACPI\UAV0001
    patch_func_head(adapter_cpp, "VOID VioGpuAdapter::ResetDevice(VOID)", """#ifdef UAVF_ACPI_BUS
    return;
#endif""")

    # 4. InterruptRoutine / DpcRoutine: no hardware IRQ on ACPI\UAV0001
    patch_func_head(adapter_cpp, "BOOLEAN VioGpuAdapter::InterruptRoutine(_In_ ULONG MessageNumber)", """#ifdef UAVF_ACPI_BUS
    UNREFERENCED_PARAMETER(MessageNumber);
    return FALSE;
#endif""")

    # 5. CtrlQueue::QueueBuffer: complete commands cleanly in software
    patch_func_head(queue_cpp, "UINT CtrlQueue::QueueBuffer(PGPU_VBUFFER buf, BOOLEAN kick)", """#ifdef UAVF_ACPI_BUS
    UNREFERENCED_PARAMETER(kick);
    if (buf && buf->buf && buf->resp_buf && buf->resp_size >= (int)sizeof(GPU_CTRL_HDR))
    {
        PGPU_CTRL_HDR req = (PGPU_CTRL_HDR)buf->buf;
        PGPU_CTRL_HDR resp = (PGPU_CTRL_HDR)buf->resp_buf;
        RtlZeroMemory(buf->resp_buf, buf->resp_size);
        resp->fence_id = req->fence_id;
        resp->ctx_id = req->ctx_id;
        switch (req->type)
        {
            case VIRTIO_GPU_CMD_GET_DISPLAY_INFO:
                resp->type = VIRTIO_GPU_RESP_OK_DISPLAY_INFO;
                if (buf->resp_size >= (int)sizeof(GPU_RESP_DISP_INFO))
                {
                    PGPU_RESP_DISP_INFO di = (PGPU_RESP_DISP_INFO)buf->resp_buf;
                    di->pmodes[0].enabled = 1;
                    di->pmodes[0].r.x = 0;
                    di->pmodes[0].r.y = 0;
                    di->pmodes[0].r.width = 1920;
                    di->pmodes[0].r.height = 1200;
                }
                break;
            case VIRTIO_GPU_CMD_GET_EDID:
                resp->type = VIRTIO_GPU_RESP_OK_EDID;
                break;
            case VIRTIO_GPU_CMD_GET_CAPSET_INFO:
                resp->type = VIRTIO_GPU_RESP_OK_CAPSET_INFO;
                if (buf->resp_size >= (int)sizeof(GPU_RESP_CAPSET_INFO))
                {
                    PGPU_RESP_CAPSET_INFO ci = (PGPU_RESP_CAPSET_INFO)buf->resp_buf;
                    ULONG idx = *(const ULONG *)((const UCHAR *)buf->buf + sizeof(GPU_CTRL_HDR));
                    ci->capset_id = (idx == 0) ? VIRTIO_GPU_CAPSET_VIRGL2 : VIRTIO_GPU_CAPSET_VENUS;
                    ci->capset_max_version = (idx == 0) ? 2 : 0;
                    ci->capset_max_size = 4096;
                }
                break;
            default:
                resp->type = VIRTIO_GPU_RESP_OK_NODATA;
                break;
        }
    }
    if (buf && buf->complete_cb && InterlockedExchange(&buf->complete_fired, 1) == 0)
    {
        buf->complete_cb(buf->complete_ctx, buf->buf, buf->resp_buf);
    }
    if (buf && buf->auto_release)
    {
        ReleaseBuffer(buf);
    }
    return 0;
#endif""")

    # 6. CrsrQueue::QueueCursor: complete cursor commands cleanly in software
    patch_func_head(queue_cpp, "UINT CrsrQueue::QueueCursor(PGPU_VBUFFER buf)", """#ifdef UAVF_ACPI_BUS
    if (buf && buf->complete_cb && InterlockedExchange(&buf->complete_fired, 1) == 0)
    {
        buf->complete_cb(buf->complete_ctx, buf->buf, buf->resp_buf);
    }
    if (buf && buf->auto_release)
    {
        ReleaseBuffer(buf);
    }
    return 0;
#endif""")

    # 7. Clang/WDK ARM64 C++17 compatibility in linked_list.h, handle.h, and [[msvc::forceinline]]
    for p in (stage / "viogpu").rglob("*"):
        if p.is_file() and p.suffix in (".h", ".cpp"):
            t = p.read_text(encoding="utf-8", errors="replace")
            nt = t.replace("[[msvc::forceinline]]", "").replace(
                "offsetof(Entry, base)", "__builtin_offsetof(Entry, base)"
            ).replace(
                "return static_cast<T *>(base);",
                "return (T *)static_cast<HandleBase<MAGIC, T> *>(base);"
            ).replace(
                "VioGpuDbgBreak();",
                "((void)0);"
            )
            if nt != t:
                p.write_text(nt, encoding="utf-8")

    print("PREPARE_UAVFGPU_KMD=PASS")


if __name__ == "__main__":
    main()
