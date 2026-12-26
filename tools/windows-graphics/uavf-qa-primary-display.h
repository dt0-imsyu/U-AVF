// SPDX-License-Identifier: LicenseRef-UAVF-1.0
// One reversible topology trial for the signed, explicitly opted-in QA package.
#include "../windows-reassessment/idd-desktop-policy.h"

static const wchar_t qa_primary_report_name[] = L"\\qa-primary-trial-5.txt";
static const ULONGLONG qa_primary_boot_window_ms = 180000;
static int g_qa_primary_trial;

typedef struct {
    UINT32 paths_count, modes_count;
    DISPLAYCONFIG_PATH_INFO paths[IDD_DESKTOP_MAX_PATHS];
    DISPLAYCONFIG_MODE_INFO modes[IDD_DESKTOP_MAX_MODES];
} QaDisplayTopology;

static HANDLE qa_primary_report(DWORD access, DWORD disposition)
{
    wchar_t path[MAX_PATH];
    HANDLE root = qa_dump_program_data(path), folder = INVALID_HANDLE_VALUE;
    HANDLE file = INVALID_HANDLE_VALUE;
    if (root != INVALID_HANDLE_VALUE &&
        qa_get_dump_directory(path, FALSE, TRUE, &folder) == ERROR_SUCCESS) {
        wcscat(path, qa_primary_report_name);
        file = CreateFileW(path, access, FILE_SHARE_READ | FILE_SHARE_WRITE, NULL, disposition,
                           FILE_FLAG_OPEN_REPARSE_POINT, NULL);
        CloseHandle(folder);
    }
    if (root != INVALID_HANDLE_VALUE) CloseHandle(root);
    return file;
}

static void qa_primary_note(HANDLE report, const char *stage, LONG result)
{
    char line[144];
    DWORD written;
    int size = snprintf(line, sizeof(line), "topology stage=%s win32=%ld uptime_ms=%llu\n",
                        stage, result, (unsigned long long)GetTickCount64());
    if (size > 0 && size < (int)sizeof(line))
        WriteFile(report, line, (DWORD)size, &written, NULL);
}

static LONG qa_query_topology(UINT32 flags, QaDisplayTopology *state)
{
    for (unsigned retry = 0; retry < 3; ++retry) {
        LONG status = GetDisplayConfigBufferSizes(flags, &state->paths_count, &state->modes_count);
        if (status != ERROR_SUCCESS) return status;
        if (state->paths_count > ARRAYSIZE(state->paths) || state->modes_count > ARRAYSIZE(state->modes))
            return ERROR_INSUFFICIENT_BUFFER;
        status = QueryDisplayConfig(flags, &state->paths_count, state->paths,
                                    &state->modes_count, state->modes, NULL);
        if (status != ERROR_INSUFFICIENT_BUFFER) return status;
    }
    return ERROR_INSUFFICIENT_BUFFER;
}

static BOOL qa_mali_display(const wchar_t *id)
{
    const wchar_t *end = L"ACPI\\VEN_UAV&DEV_0001";
    size_t length = wcslen(end);
    return (!_wcsnicmp(id, end, length) && (!id[length] || id[length] == L'\\')) ||
           !_wcsicmp(id, L"ACPI\\UAV0001");
}

static LONG qa_display_adapter(const DISPLAYCONFIG_PATH_INFO *path, DISPLAY_DEVICEW *display)
{
    DISPLAYCONFIG_SOURCE_DEVICE_NAME name = {0};
    name.header.type = DISPLAYCONFIG_DEVICE_INFO_GET_SOURCE_NAME;
    name.header.size = sizeof(name);
    name.header.adapterId = path->sourceInfo.adapterId;
    name.header.id = path->sourceInfo.id;
    LONG status = DisplayConfigGetDeviceInfo(&name.header);
    if (status != ERROR_SUCCESS) return status;
    for (DWORD i = 0; i < 32; ++i) {
        display->cb = sizeof(*display);
        if (!EnumDisplayDevicesW(NULL, i, display, 0)) break;
        if (!_wcsicmp(display->DeviceName, name.viewGdiDeviceName)) return ERROR_SUCCESS;
    }
    return ERROR_NOT_FOUND;
}

static LONG qa_select_mali(const QaDisplayTopology *topology, DISPLAYCONFIG_PATH_INFO *selected)
{
    unsigned candidates = 0;
    for (UINT32 i = 0; i < topology->paths_count; ++i) {
        const DISPLAYCONFIG_PATH_INFO *path = &topology->paths[i];
        DISPLAY_DEVICEW display = {0};
        if (path->targetInfo.targetAvailable &&
            qa_display_adapter(path, &display) == ERROR_SUCCESS && qa_mali_display(display.DeviceID)) {
            *selected = *path;
            ++candidates;
        }
    }
    if (candidates == 0) return ERROR_NOT_FOUND;
    return candidates == 1 ? ERROR_SUCCESS : ERROR_DUP_NAME;
}

static LONG qa_confirm_mali_primary(HANDLE report, UINT32 width, UINT32 height)
{
    QaDisplayTopology actual;
    LONG result = qa_query_topology(QDC_ONLY_ACTIVE_PATHS, &actual);
    if (result != ERROR_SUCCESS) return result;
    if (actual.paths_count != 1 ||
        !idd_desktop_snapshot_valid(actual.paths_count, actual.paths, actual.modes_count, actual.modes))
        return ERROR_BAD_CONFIGURATION;
    DISPLAY_DEVICEW display = {0};
    result = qa_display_adapter(actual.paths, &display);
    if (result != ERROR_SUCCESS) return result;
    const DISPLAYCONFIG_SOURCE_MODE *mode = &actual.modes[actual.paths[0].sourceInfo.modeInfoIdx].sourceMode;
    char line[200];
    DWORD written;
    int length = snprintf(line, sizeof(line), "topology active=%u device=%ls id=%ls flags=0x%lx mode=%ux%u x=%ld y=%ld\n",
                          actual.paths_count, display.DeviceName, display.DeviceID, display.StateFlags,
                          mode->width, mode->height, mode->position.x, mode->position.y);
    if (length > 0 && length < (int)sizeof(line)) WriteFile(report, line, length, &written, NULL);
    const DWORD required = DISPLAY_DEVICE_PRIMARY_DEVICE | DISPLAY_DEVICE_ATTACHED_TO_DESKTOP;
    return qa_mali_display(display.DeviceID) && (display.StateFlags & required) == required &&
           mode->position.x == 0 && mode->position.y == 0 && mode->width == width && mode->height == height
           ? ERROR_SUCCESS : ERROR_BAD_CONFIGURATION;
}

static LONG qa_primary_input_desktop(HDESK *attached)
{
    // Attach only this console worker's thread. Leave the visible desktop alone.
    HDESK desktop = OpenInputDesktop(0, FALSE, DESKTOP_READOBJECTS | DESKTOP_WRITEOBJECTS);
    if (!desktop) return GetLastError();
    if (!SetThreadDesktop(desktop)) {
        LONG error = GetLastError();
        CloseDesktop(desktop);
        return error;
    }
    if (*attached) CloseDesktop(*attached);
    *attached = desktop;
    return ERROR_SUCCESS;
}

static LONG qa_primary_change(HANDLE report, HDESK *attached)
{
    QaDisplayTopology before, candidates;
    DISPLAYCONFIG_PATH_INFO selected;
    LONG result = ERROR_NOT_FOUND;
    const ULONGLONG deadline = GetTickCount64() + 25000;
    do {
        result = qa_primary_input_desktop(attached);
        if (result == ERROR_SUCCESS) result = qa_query_topology(QDC_ONLY_ACTIVE_PATHS, &before);
        if (result == ERROR_SUCCESS &&
            idd_desktop_snapshot_valid(before.paths_count, before.paths, before.modes_count, before.modes)) {
            result = qa_select_mali(&before, &selected);
            if (result == ERROR_NOT_FOUND) {
                result = qa_query_topology(QDC_ALL_PATHS, &candidates);
                if (result == ERROR_SUCCESS) result = qa_select_mali(&candidates, &selected);
            }
        } else if (result == ERROR_SUCCESS) {
            result = ERROR_BAD_CONFIGURATION;
        }
        if (result == ERROR_SUCCESS || result == ERROR_DUP_NAME) break;
        Sleep(500);
    } while (GetTickCount64() < deadline);
    qa_primary_note(report, "enumerate", result);
    if (result != ERROR_SUCCESS) return result;

    // This experiment may detach only the Basic Display path on the QA guest.
    UINT32 active_mali = UINT32_MAX;
    for (UINT32 i = 0; i < before.paths_count; ++i) {
        DISPLAY_DEVICEW display = {0};
        result = qa_display_adapter(&before.paths[i], &display);
        if (result != ERROR_SUCCESS ||
            (!qa_mali_display(display.DeviceID) && _wcsicmp(display.DeviceID, L"ROOT\\BasicDisplay"))) {
            qa_primary_note(report, "unexpected_baseline", result ? result : ERROR_BAD_CONFIGURATION);
            return result ? result : ERROR_BAD_CONFIGURATION;
        }
        const DISPLAYCONFIG_PATH_INFO *path = &before.paths[i];
        const DISPLAYCONFIG_SOURCE_MODE *source = &before.modes[path->sourceInfo.modeInfoIdx].sourceMode;
        const DISPLAYCONFIG_VIDEO_SIGNAL_INFO *signal =
            &before.modes[path->targetInfo.modeInfoIdx].targetMode.targetVideoSignalInfo;
        if (qa_mali_display(display.DeviceID)) active_mali = i;
        char line[360];
        DWORD written;
        int length = snprintf(line, sizeof(line),
                              "topology before device=%ls id=%ls flags=0x%lx source=%ux%u target=%ux%u vsync=%u/%u x=%ld y=%ld luid=%08lx:%08lx source_id=%u target_id=%u\n",
                              display.DeviceName, display.DeviceID, display.StateFlags, source->width, source->height,
                              signal->activeSize.cx, signal->activeSize.cy, signal->vSyncFreq.Numerator,
                              signal->vSyncFreq.Denominator, source->position.x, source->position.y,
                              (ULONG)path->sourceInfo.adapterId.HighPart, path->sourceInfo.adapterId.LowPart,
                              path->sourceInfo.id, path->targetInfo.id);
        if (length > 0 && length < (int)sizeof(line)) WriteFile(report, line, length, &written, NULL);
        if (qa_mali_display(display.DeviceID)) {
            BOOL native_available = FALSE;
            for (DWORD index = 0; index < 256; ++index) {
                DEVMODEW candidate = {.dmSize = sizeof(candidate)};
                if (!EnumDisplaySettingsExW(display.DeviceName, index, &candidate, 0)) break;
                if (candidate.dmPelsWidth == 1920 && candidate.dmPelsHeight == 1200 &&
                    candidate.dmBitsPerPel == 32) {
                    native_available = TRUE;
                    break;
                }
            }
            qa_primary_note(report, "enum_1920x1200_32bpp", native_available ? ERROR_SUCCESS : ERROR_NOT_FOUND);
        }
    }
    DISPLAYCONFIG_MODE_INFO modes[2] = {0};
    UINT32 count = 1;
    UINT32 expected_width = 1920, expected_height = 1200;
    idd_desktop_candidate(&selected, &modes[0]);
    // The KMD advertises the host's refresh rate. Let CCD match that target to the requested source.
    selected.targetInfo.refreshRate.Numerator = 0;
    selected.targetInfo.refreshRate.Denominator = 0;
    selected.targetInfo.scanLineOrdering = DISPLAYCONFIG_SCANLINE_ORDERING_UNSPECIFIED;
    const UINT32 apply = SDC_USE_SUPPLIED_DISPLAY_CONFIG | SDC_APPLY;
    const UINT32 validate = SDC_USE_SUPPLIED_DISPLAY_CONFIG | SDC_VALIDATE;
    if (before.paths_count == 1 && active_mali == 0) {
        const DISPLAYCONFIG_SOURCE_MODE *current =
            &before.modes[before.paths[0].sourceInfo.modeInfoIdx].sourceMode;
        if (current->width == 1920 && current->height == 1200 &&
            current->position.x == 0 && current->position.y == 0) {
            result = qa_confirm_mali_primary(report, 1920, 1200);
            qa_primary_note(report, "already_native", result);
            if (result == ERROR_SUCCESS) return result;
        }
    }
    UINT32 flags = SDC_ALLOW_CHANGES;
    result = SetDisplayConfig(1, &selected, count, modes, validate | flags);
    qa_primary_note(report, "validate_1920x1200", result);
    if (result != ERROR_SUCCESS) {
        // Distinguish rejection of the requested mode from failure to validate the existing path.
        LONG baseline = SetDisplayConfig(before.paths_count, before.paths, before.modes_count, before.modes, validate);
        qa_primary_note(report, "validate_baseline", baseline);
        // If the snapshot confirmed two active adapters, isolate topology from
        // resolution by retaining Mali's exact already-active timing. Never
        // detach the only path or fabricate a fallback target.
        if (before.paths_count < 2 || active_mali == UINT32_MAX) return result;
        selected = before.paths[active_mali];
        modes[0] = before.modes[selected.sourceInfo.modeInfoIdx];
        modes[1] = before.modes[selected.targetInfo.modeInfoIdx];
        selected.sourceInfo.modeInfoIdx = 0;
        selected.targetInfo.modeInfoIdx = 1;
        modes[0].sourceMode.position.x = 0;
        modes[0].sourceMode.position.y = 0;
        expected_width = modes[0].sourceMode.width;
        expected_height = modes[0].sourceMode.height;
        count = 2;
        flags = 0;
        result = SetDisplayConfig(1, &selected, count, modes, validate);
        qa_primary_note(report, "validate_mali_current_mode", result);
        if (result != ERROR_SUCCESS) return result;
    }

    // Never save the trial to the persistent CCD database. A cold boot is a fallback.
    result = SetDisplayConfig(1, &selected, count, modes, apply | flags);
    qa_primary_note(report, "apply", result);
    if (result == ERROR_SUCCESS) {
        result = qa_confirm_mali_primary(report, expected_width, expected_height);
        qa_primary_note(report, "verify_primary", result);
        if (result == ERROR_SUCCESS) Sleep(240000);
    }
    qa_primary_input_desktop(attached);
    LONG restore = SetDisplayConfig(before.paths_count, before.paths, before.modes_count, before.modes, apply);
    qa_primary_note(report, "restore", restore);
    return restore ? restore : result;
}

static BOOL qa_local_system(HANDLE token)
{
    BYTE buffer[256];
    DWORD used;
    return GetTokenInformation(token, TokenUser, buffer, sizeof(buffer), &used) &&
           IsWellKnownSid(((TOKEN_USER *)buffer)->User.Sid, WinLocalSystemSid);
}

static int qa_primary_agent(void)
{
    DWORD session;
    HANDLE token;
    if (!ProcessIdToSessionId(GetCurrentProcessId(), &session) || !session ||
        session != WTSGetActiveConsoleSessionId() || !OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token))
        return ERROR_ACCESS_DENIED;
    BOOL system = qa_local_system(token);
    CloseHandle(token);
    if (!system) return ERROR_ACCESS_DENIED;
    HANDLE report = qa_primary_report(FILE_APPEND_DATA, OPEN_EXISTING);
    if (report == INVALID_HANDLE_VALUE) return ERROR_FILE_NOT_FOUND;
    qa_primary_note(report, "console_agent", ERROR_SUCCESS);
    HDESK attached = NULL;
    LONG result = qa_primary_change(report, &attached);
    CloseHandle(report);
    return result;
}

static DWORD qa_primary_spawn(DWORD session)
{
    HANDLE token, primary = NULL;
    if (!OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY | TOKEN_DUPLICATE | TOKEN_ADJUST_PRIVILEGES, &token))
        return GetLastError();
    DWORD result = ERROR_ACCESS_DENIED;
    if (qa_local_system(token)) {
        TOKEN_PRIVILEGES change = {.PrivilegeCount = 1}, previous = {0};
        change.Privileges[0].Attributes = SE_PRIVILEGE_ENABLED;
        DWORD used;
        BOOL adjusted = LookupPrivilegeValueW(NULL, L"SeTcbPrivilege", &change.Privileges[0].Luid) &&
                        AdjustTokenPrivileges(token, FALSE, &change, sizeof(previous), &previous, &used);
        if (adjusted && GetLastError() == ERROR_SUCCESS &&
            DuplicateTokenEx(token, MAXIMUM_ALLOWED, NULL, SecurityImpersonation, TokenPrimary, &primary) &&
            SetTokenInformation(primary, TokenSessionId, &session, sizeof(session))) {
            wchar_t exe[MAX_PATH], command[MAX_PATH + 40];
            DWORD size = GetModuleFileNameW(NULL, exe, ARRAYSIZE(exe));
            if (!size || size >= ARRAYSIZE(exe)) {
                result = ERROR_BAD_PATHNAME;
            } else {
                swprintf(command, ARRAYSIZE(command), L"\"%ls\" --qa-display-agent", exe);
                STARTUPINFOW startup = {.cb = sizeof(startup), .lpDesktop = L"winsta0\\default"};
                PROCESS_INFORMATION child = {0};
                if (CreateProcessAsUserW(primary, exe, command, NULL, NULL, FALSE, CREATE_NO_WINDOW,
                                         NULL, NULL, &startup, &child)) {
                    CloseHandle(child.hThread);
                    CloseHandle(child.hProcess);
                    result = ERROR_SUCCESS;
                } else {
                    result = GetLastError();
                }
            }
        } else {
            result = GetLastError();
        }
        if (adjusted && previous.PrivilegeCount)
            AdjustTokenPrivileges(token, FALSE, &previous, 0, NULL, NULL);
    }
    if (primary) CloseHandle(primary);
    CloseHandle(token);
    return result;
}

static DWORD WINAPI qa_primary_start(LPVOID unused)
{
    (void)unused;
    // Stage this QA package live, but never mix the topology change with a
    // live PnP update on an existing desktop.
    if (GetTickCount64() >= qa_primary_boot_window_ms) return 0;
    // .40 observed the native mode at 54 s, before Windows rebuilt the
    // display topology and DWM began presenting the smaller source.
    while (GetTickCount64() < 120000 && !InterlockedCompareExchange(&g_stop, 0, 0))
        Sleep(250);
    if (InterlockedCompareExchange(&g_stop, 0, 0)) return 0;
    DWORD session = 0;
    const ULONGLONG deadline = GetTickCount64() + 25000;
    while (!InterlockedCompareExchange(&g_stop, 0, 0) && GetTickCount64() < deadline) {
        session = WTSGetActiveConsoleSessionId();
        if (session && session != MAXDWORD) break;
        Sleep(500);
    }
    if (!session || session == MAXDWORD || InterlockedCompareExchange(&g_stop, 0, 0)) return 0;
    // CREATE_NEW limits this version-specific experiment to a single trial on this guest.
    HANDLE report = qa_primary_report(FILE_APPEND_DATA, CREATE_NEW);
    if (report != INVALID_HANDLE_VALUE) {
        qa_primary_note(report, "spawn_console_agent", qa_primary_spawn(session));
        CloseHandle(report);
    }
    return 0;
}

static int qa_primary_status(SOCKET peer, ULONGLONG deadline)
{
    if (!g_qa_primary_trial) return 1;
    HANDLE file = qa_primary_report(GENERIC_READ, OPEN_EXISTING);
    if (file == INVALID_HANDLE_VALUE) {
        static const char pending[] = "topology stage=waiting_for_cold_boot\n";
        return diag_send(peer, pending, sizeof(pending) - 1, deadline);
    }
    char report[2048];
    DWORD bytes = 0;
    BOOL ok = ReadFile(file, report, sizeof(report), &bytes, NULL);
    CloseHandle(file);
    return ok && diag_send(peer, report, (int)bytes, deadline);
}
