#!/usr/bin/env python3
# SPDX-License-Identifier: BSD-3-Clause
"""Correct cofunctional mode enumeration in a prepared U-AVF KMD tree."""

import argparse
from pathlib import Path
import textwrap


def replace(source, old, new):
    if source.count(old) != 1:
        raise ValueError(f"Unexpected VidPN source: {old[:100]}")
    return source.replace(old, new, 1)


def prepare(stage):
    root = stage / "viogpu/viogpu3d"
    path = root / "viogpu_vidpn.cpp"
    header_path = root / "viogpu_vidpn.h"
    source = path.read_text(encoding="utf-8")
    header = header_path.read_text(encoding="utf-8")

    header = replace(header, """    NTSTATUS AddSingleSourceMode(_In_ CONST DXGK_VIDPNSOURCEMODESET_INTERFACE *pVidPnSourceModeSetInterface,
                                 D3DKMDT_HVIDPNSOURCEMODESET hVidPnSourceModeSet,
                                 D3DDDI_VIDEO_PRESENT_SOURCE_ID SourceId);""",
        """    NTSTATUS AddSingleSourceMode(_In_ CONST DXGK_VIDPNSOURCEMODESET_INTERFACE *pVidPnSourceModeSetInterface,
                                 D3DKMDT_HVIDPNSOURCEMODESET hVidPnSourceModeSet,
                                 _In_opt_ CONST D3DKMDT_VIDPN_TARGET_MODE *pPinnedTarget,
                                 CONST D3DKMDT_VIDPN_PRESENT_PATH *pPath);""")

    start = source.index("NTSTATUS VioGpuVidPN::AddSingleSourceMode(")
    end = source.index("VOID VioGpuVidPN::BuildVideoSignalInfo(", start)
    add_source = source[start:end]
    add_source = replace(add_source, "D3DDDI_VIDEO_PRESENT_SOURCE_ID SourceId)",
        """_In_opt_ CONST D3DKMDT_VIDPN_TARGET_MODE *pPinnedTarget,
                                          CONST D3DKMDT_VIDPN_PRESENT_PATH *pPath)""")
    add_source = replace(add_source, "    UNREFERENCED_PARAMETER(SourceId);",
        """    const auto scaling = pPath->ContentTransformation.Scaling;
    const BOOLEAN centered = scaling == D3DKMDT_VPPS_CENTERED ||
                             scaling == D3DKMDT_VPPS_UNPINNED ||
                             scaling == D3DKMDT_VPPS_NOTSPECIFIED ||
                             scaling == D3DKMDT_VPPS_UNINITIALIZED;""")
    add_source = replace(add_source, "        PVIDEO_MODE_INFORMATION pModeInfo = &m_ModeInfo[idx];",
        """        PVIDEO_MODE_INFORMATION pModeInfo = &m_ModeInfo[idx];
        // A pinned target constrains the source. Identity requires equal
        // rasters; centered output may fit a smaller source without scaling.
        if (pPinnedTarget)
        {
            const auto &target = pPinnedTarget->VideoSignalInfo.ActiveSize;
            const BOOLEAN equal = pModeInfo->VisScreenWidth == target.cx &&
                                  pModeInfo->VisScreenHeight == target.cy;
            if (!equal && (!centered || pModeInfo->VisScreenWidth > target.cx ||
                           pModeInfo->VisScreenHeight > target.cy))
                continue;
        }""")
    source = source[:start] + add_source + source[end:]

    start = source.index("NTSTATUS VioGpuVidPN::EnumVidPnCofuncModality(")
    end = source.index("NTSTATUS VioGpuVidPN::SetVidPnSourceVisibility", start)
    enum = source[start:end]
    acquire = enum.index("            Status = pVidPnInterface->pfnAcquireTargetModeSet(")
    acquire_end = enum.index("            if (pVidPnPinnedTargetModeInfo == NULL)", acquire)
    target_read = textwrap.indent(textwrap.dedent(enum[acquire:acquire_end]), "        ")
    enum = enum[:acquire] + enum[acquire_end:]
    pivot = enum.index("        if (!((pEnumCofuncModality->EnumPivotType == D3DKMDT_EPT_VIDPNSOURCE)")
    enum = enum[:pivot] + target_read + enum[pivot:]
    enum = replace(enum, """                    Status = AddSingleSourceMode(pVidPnSourceModeSetInterface,
                                                 hVidPnSourceModeSet,
                                                 pVidPnPresentPath->VidPnSourceId);""",
        """                    Status = AddSingleSourceMode(pVidPnSourceModeSetInterface,
                                                 hVidPnSourceModeSet,
                                                 pVidPnPinnedTargetModeInfo,
                                                 pVidPnPresentPath);""")
    pinned = enum.index("            else\n            {\n                Status = pVidPnTargetModeSetInterface->pfnReleaseModeInfo(")
    release_end = enum.index("        if (pVidPnPinnedSourceModeInfo != NULL)", pinned)
    # Both target-pivot and non-pivot paths have now acquired the target set.
    # Release once even if the pivot prevented us from changing that set.
    enum = enum[:pinned] + """        }

        if (pVidPnPinnedTargetModeInfo != NULL)
        {
            Status = pVidPnTargetModeSetInterface->pfnReleaseModeInfo(hVidPnTargetModeSet, pVidPnPinnedTargetModeInfo);
            if (!NT_SUCCESS(Status))
                break;
            pVidPnPinnedTargetModeInfo = NULL;
        }
        if (hVidPnTargetModeSet != 0)
        {
            Status = pVidPnInterface->pfnReleaseTargetModeSet(pEnumCofuncModality->hConstrainingVidPn,
                                                               hVidPnTargetModeSet);
            if (!NT_SUCCESS(Status))
                break;
            hVidPnTargetModeSet = 0;
        }

""" + enum[release_end:]
    enum = replace(enum, """    VIOGPU_ASSERT_CHK(TempStatus == STATUS_NOT_FOUND || Status != STATUS_SUCCESS);

    DbgPrint(TRACE_LEVEL_VERBOSE, ("<--- %s\\n", __FUNCTION__));""",
        """    VIOGPU_ASSERT_CHK(TempStatus == STATUS_NOT_FOUND || Status != STATUS_SUCCESS);
    static LONG traceCount;
    if (InterlockedIncrement(&traceCount) <= 24 || !NT_SUCCESS(Status))
        DbgPrint(TRACE_LEVEL_FATAL, ("QA41 VidPN cofunction pivot=%u status=0x%08X\\n",
                                    pEnumCofuncModality->EnumPivotType, Status));

    DbgPrint(TRACE_LEVEL_VERBOSE, ("<--- %s\\n", __FUNCTION__));""")
    source = source[:start] + enum + source[end:]

    start = source.index("NTSTATUS VioGpuVidPN::AddSingleMonitorMode(")
    end = source.index("NTSTATUS VioGpuVidPN::EnumVidPnCofuncModality(", start)
    monitor = source[start:end]
    monitor = replace(monitor, """            Status = pRecommendMonitorModes->pMonitorSourceModeSetInterface->pfnReleaseModeInfo(pRecommendMonitorModes->hMonitorSourceModeSet,
                                                                                                pMonitorSourceMode);
            NT_ASSERT(NT_SUCCESS(Status));""",
        """            const NTSTATUS addStatus = Status;
            const NTSTATUS releaseStatus =
                pRecommendMonitorModes->pMonitorSourceModeSetInterface->pfnReleaseModeInfo(
                    pRecommendMonitorModes->hMonitorSourceModeSet, pMonitorSourceMode);
            if (addStatus != STATUS_GRAPHICS_MODE_ALREADY_IN_MODESET)
                return addStatus;
            if (!NT_SUCCESS(releaseStatus))
                return releaseStatus;
            Status = STATUS_SUCCESS;""")
    source = source[:start] + monitor + source[end:]
    header_path.write_text(header, encoding="utf-8")
    path.write_text(source, encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stage", type=Path)
    prepare(parser.parse_args().stage)
