// SPDX-License-Identifier: LicenseRef-UAVF-1.0
/* One-time OpenSSH provisioning for the isolated Windows ARM64 QA guest. */
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <sddl.h>
#include <stdio.h>
#include <string.h>
#include <wchar.h>

static const wchar_t provision_service[] = L"UAVFQaSshProvision";
static SERVICE_STATUS_HANDLE provision_handle;

static DWORD run_openssh(const wchar_t *exe, wchar_t *command)
{
    STARTUPINFOW startup = { .cb = sizeof(startup) };
    PROCESS_INFORMATION process = {0};
    if (!CreateProcessW(exe, command, NULL, NULL, FALSE, CREATE_NO_WINDOW,
                        NULL, NULL, &startup, &process)) return GetLastError();
    CloseHandle(process.hThread);
    DWORD wait = WaitForSingleObject(process.hProcess, 25000);
    DWORD result = wait == WAIT_TIMEOUT ? ERROR_TIMEOUT : ERROR_GEN_FAILURE;
    if (wait == WAIT_OBJECT_0 && !GetExitCodeProcess(process.hProcess, &result)) result = GetLastError();
    CloseHandle(process.hProcess);
    return result;
}

static DWORD start_service(SC_HANDLE service)
{
    if (!StartServiceW(service, 0, NULL) && GetLastError() != ERROR_SERVICE_ALREADY_RUNNING)
        return GetLastError();
    ULONGLONG deadline = GetTickCount64() + 15000;
    for (;;) {
        SERVICE_STATUS status;
        if (!QueryServiceStatus(service, &status)) return GetLastError();
        if (status.dwCurrentState == SERVICE_RUNNING) return ERROR_SUCCESS;
        if (status.dwCurrentState != SERVICE_START_PENDING)
            return status.dwWin32ExitCode ? status.dwWin32ExitCode : ERROR_SERVICE_NOT_ACTIVE;
        if (GetTickCount64() >= deadline) return ERROR_TIMEOUT;
        Sleep(100);
    }
}

static BOOL service_matches(SC_HANDLE service, const wchar_t *image)
{
    union { QUERY_SERVICE_CONFIGW config; BYTE buffer[4096]; } info;
    DWORD needed;
    return QueryServiceConfigW(service, &info.config, sizeof(info.buffer), &needed) &&
           info.config.dwServiceType == SERVICE_WIN32_OWN_PROCESS &&
           !_wcsicmp(info.config.lpBinaryPathName, image) &&
           !_wcsicmp(info.config.lpServiceStartName, L"LocalSystem");
}

static DWORD prepare_ssh_files(const wchar_t *directory, const wchar_t *keygen)
{
    wchar_t data[MAX_PATH], public_key[MAX_PATH], authorized[MAX_PATH], host_key[MAX_PATH];
    wchar_t command[MAX_PATH * 2 + 32];
    DWORD count = GetEnvironmentVariableW(L"ProgramData", data, ARRAYSIZE(data));
    if (!count || count >= ARRAYSIZE(data) - 14) return ERROR_BAD_PATHNAME;
    wcscat(data, L"\\UAVF-QA-SSH");
    if (swprintf(public_key, ARRAYSIZE(public_key), L"%ls\\qa_authorized_keys", directory) < 0 ||
        swprintf(authorized, ARRAYSIZE(authorized), L"%ls\\authorized_keys", data) < 0 ||
        swprintf(host_key, ARRAYSIZE(host_key), L"%ls\\ssh_host_ed25519_key", data) < 0)
        return ERROR_BAD_PATHNAME;

    PSECURITY_DESCRIPTOR descriptor = NULL;
    if (!ConvertStringSecurityDescriptorToSecurityDescriptorW(
            L"O:SYG:SYD:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)", SDDL_REVISION_1, &descriptor, NULL))
        return GetLastError();
    SECURITY_ATTRIBUTES attributes = {sizeof(attributes), descriptor, FALSE};
    BOOL created = CreateDirectoryW(data, &attributes);
    DWORD result = created ? ERROR_SUCCESS : GetLastError();
    LocalFree(descriptor);
    if (result != ERROR_SUCCESS) return result;
    HANDLE input = CreateFileW(public_key, GENERIC_READ, FILE_SHARE_READ, NULL, OPEN_EXISTING, 0, NULL);
    if (input == INVALID_HANDLE_VALUE) return GetLastError();
    char key[1024];
    DWORD bytes = 0;
    BOOL read = ReadFile(input, key, sizeof(key), &bytes, NULL);
    result = read ? ERROR_SUCCESS : GetLastError();
    CloseHandle(input);
    if (result != ERROR_SUCCESS) return result;
    if (bytes <= 12 || bytes == sizeof(key) || memcmp(key, "ssh-ed25519 ", 12) || key[bytes - 1] != '\n' ||
        memchr(key, '\n', bytes - 1) || memchr(key, '\0', bytes)) return ERROR_INVALID_DATA;
    HANDLE output = CreateFileW(authorized, GENERIC_WRITE, 0, NULL, CREATE_NEW,
                                FILE_ATTRIBUTE_NORMAL | FILE_FLAG_WRITE_THROUGH, NULL);
    if (output == INVALID_HANDLE_VALUE) return GetLastError();
    DWORD written = 0;
    BOOL saved = WriteFile(output, key, bytes, &written, NULL);
    result = saved ? (written == bytes ? ERROR_SUCCESS : ERROR_WRITE_FAULT) : GetLastError();
    CloseHandle(output);
    if (result != ERROR_SUCCESS) return result;
    if (swprintf(command, ARRAYSIZE(command), L"\"%ls\" -q -t ed25519 -N \"\" -f \"%ls\"", keygen, host_key) < 0)
        return ERROR_BAD_PATHNAME;
    return run_openssh(keygen, command);
}

static DWORD provision_ssh(void)
{
    wchar_t directory[MAX_PATH], sshd[MAX_PATH], keygen[MAX_PATH], config[MAX_PATH];
    wchar_t image[MAX_PATH * 2 + 32], check[MAX_PATH * 2 + 36];
    DWORD size = GetModuleFileNameW(NULL, directory, ARRAYSIZE(directory));
    wchar_t *last = size && size < ARRAYSIZE(directory) ? wcsrchr(directory, L'\\') : NULL;
    if (!last) return ERROR_BAD_PATHNAME;
    *last = 0;
    if (swprintf(sshd, ARRAYSIZE(sshd), L"%ls\\sshd.exe", directory) < 0 ||
        swprintf(keygen, ARRAYSIZE(keygen), L"%ls\\ssh-keygen.exe", directory) < 0 ||
        swprintf(config, ARRAYSIZE(config), L"%ls\\uavf_sshd_config", directory) < 0 ||
        swprintf(image, ARRAYSIZE(image), L"\"%ls\" -f \"%ls\"", sshd, config) < 0 ||
        swprintf(check, ARRAYSIZE(check), L"\"%ls\" -t -f \"%ls\"", sshd, config) < 0)
        return ERROR_BAD_PATHNAME;

    SC_HANDLE manager = OpenSCManagerW(NULL, NULL, SC_MANAGER_CONNECT | SC_MANAGER_CREATE_SERVICE);
    if (!manager) return GetLastError();
    SC_HANDLE service = OpenServiceW(manager, L"sshd", SERVICE_QUERY_CONFIG | SERVICE_QUERY_STATUS | SERVICE_START);
    DWORD result;
    if (service) {
        result = service_matches(service, image) ? start_service(service) : ERROR_ALREADY_EXISTS;
    } else if ((result = GetLastError()) == ERROR_SERVICE_DOES_NOT_EXIST) {
        result = prepare_ssh_files(directory, keygen);
        if (result == ERROR_SUCCESS) result = run_openssh(sshd, check);
        if (result == ERROR_SUCCESS) {
            service = CreateServiceW(manager, L"sshd", L"U-AVF QA OpenSSH", SERVICE_START | SERVICE_QUERY_STATUS | SERVICE_CHANGE_CONFIG | DELETE,
                                     SERVICE_WIN32_OWN_PROCESS, SERVICE_AUTO_START, SERVICE_ERROR_NORMAL,
                                     image, NULL, NULL, NULL, NULL, NULL);
            if (!service) result = GetLastError();
        }
        if (service) {
            SERVICE_REQUIRED_PRIVILEGES_INFOW privileges = {
                L"SeAssignPrimaryTokenPrivilege\0SeTcbPrivilege\0SeBackupPrivilege\0SeRestorePrivilege\0SeImpersonatePrivilege\0"
            };
            result = ChangeServiceConfig2W(service, SERVICE_CONFIG_REQUIRED_PRIVILEGES_INFO, &privileges)
                ? start_service(service) : GetLastError();
            if (result != ERROR_SUCCESS) DeleteService(service);
        }
    }
    if (service) CloseServiceHandle(service);
    CloseServiceHandle(manager);
    return result;
}

static void WINAPI control(DWORD code)
{
    (void)code;
}

static void WINAPI service_main(DWORD argc, wchar_t **argv)
{
    (void)argc;
    (void)argv;
    provision_handle = RegisterServiceCtrlHandlerW(provision_service, control);
    if (!provision_handle) return;
    SERVICE_STATUS status = {.dwServiceType = SERVICE_WIN32_OWN_PROCESS, .dwCurrentState = SERVICE_RUNNING};
    SetServiceStatus(provision_handle, &status);
    DWORD result = provision_ssh();
    status.dwCurrentState = SERVICE_STOPPED;
    status.dwWin32ExitCode = result;
    SetServiceStatus(provision_handle, &status);
}

int wmain(void)
{
    const SERVICE_TABLE_ENTRYW table[] = {
        {(wchar_t *)provision_service, service_main}, {NULL, NULL}
    };
    return StartServiceCtrlDispatcherW(table) ? 0 : (int)GetLastError();
}
