// SPDX-License-Identifier: LicenseRef-UAVF-1.0
// Included only in the QA relay, after the pinned publisher and QA I/O helpers.

static const wchar_t *const qa_live_driver_files[] = {
    L"uavfgpu.inf", L"uavfgpu.cat", L"uavfgpu.sys", L"uavfgpu_umd.dll",
    L"dxvk_d3d11.dll", L"dxvk_dxgi.dll", L"vulkan-1.dll",
    L"vulkan_malibridge.dll", L"uavf_malibridge_icd.json", L"uavf-vkb-relay.exe"
};

enum {
    QA_LIVE_PACKAGE_LIMIT = 64 * 1024 * 1024,
    QA_LIVE_OUTPUT_LIMIT = 128 * 1024,
    QA_LIVE_UPLOAD_MS = 60000,
    QA_LIVE_INSTALL_MS = 120000
};

static void qa_live_driver_path(wchar_t path[MAX_PATH], const wchar_t *folder, const wchar_t *name)
{
    // The staging directory leaves space for every name in the fixed list.
    swprintf(path, MAX_PATH, L"%ls\\%ls", folder, name);
}

static DWORD qa_live_receive(SOCKET peer, void *buffer, DWORD size, ULONGLONG deadline)
{
    char *data = buffer;
    while (size) {
        if (InterlockedCompareExchange(&g_stop, 0, 0)) return ERROR_CANCELLED;
        if (GetTickCount64() >= deadline) return ERROR_TIMEOUT;
        int count = recv(peer, data, (int)size, 0);
        if (!count) return ERROR_BROKEN_PIPE;
        if (count == SOCKET_ERROR) {
            int error = WSAGetLastError();
            if (error != WSAEWOULDBLOCK) return error;
            Sleep(5);
            continue;
        }
        data += count;
        size -= count;
    }
    return ERROR_SUCCESS;
}

static DWORD qa_live_upload(SOCKET peer, const wchar_t *folder, ULONGLONG deadline)
{
    DWORD remaining = QA_LIVE_PACKAGE_LIMIT;
    for (unsigned i = 0; i < ARRAYSIZE(qa_live_driver_files); ++i) {
        BYTE size_bytes[4];
        DWORD result = qa_live_receive(peer, size_bytes, sizeof(size_bytes), deadline);
        if (result != ERROR_SUCCESS) return result;
        DWORD size = size_bytes[0] | ((DWORD)size_bytes[1] << 8) |
                     ((DWORD)size_bytes[2] << 16) | ((DWORD)size_bytes[3] << 24);
        if (!size || size > remaining) return ERROR_INVALID_DATA;
        remaining -= size;

        wchar_t path[MAX_PATH];
        qa_live_driver_path(path, folder, qa_live_driver_files[i]);
        HANDLE file = CreateFileW(path, GENERIC_WRITE, 0, NULL, CREATE_NEW, FILE_ATTRIBUTE_NORMAL, NULL);
        if (file == INVALID_HANDLE_VALUE) return GetLastError();
        while (size && result == ERROR_SUCCESS) {
            char data[16384];
            DWORD count = min(size, (DWORD)sizeof(data)), written = 0;
            result = qa_live_receive(peer, data, count, deadline);
            if (result == ERROR_SUCCESS) {
                if (!WriteFile(file, data, count, &written, NULL)) result = GetLastError();
                else if (written != count) result = ERROR_WRITE_FAULT;
            }
            size -= count;
        }
        CloseHandle(file);
        if (result != ERROR_SUCCESS) return result;
    }
    char end[4];
    DWORD result = qa_live_receive(peer, end, sizeof(end), deadline);
    if (result == ERROR_SUCCESS && memcmp(end, "END\n", sizeof(end))) result = ERROR_INVALID_DATA;
    return result;
}

static BOOL qa_live_catalog_signature(const wchar_t *catalog)
{
    HCERTSTORE certificates = NULL;
    HCRYPTMSG message = NULL;
    if (!CryptQueryObject(CERT_QUERY_OBJECT_FILE, catalog, CERT_QUERY_CONTENT_FLAG_PKCS7_SIGNED,
                           CERT_QUERY_FORMAT_FLAG_BINARY, 0, NULL, NULL, NULL, &certificates, &message, NULL))
        return FALSE;
    BOOL approved = FALSE;
    PCCERT_CONTEXT certificate = NULL;
    while ((certificate = CertEnumCertificatesInStore(certificates, certificate))) {
        BYTE digest[sizeof(qa_signer_sha256)];
        DWORD length = sizeof(digest);
        if (!CertGetCertificateContextProperty(certificate, CERT_SHA256_HASH_PROP_ID, digest, &length) ||
            length != sizeof(digest) || memcmp(digest, qa_signer_sha256, sizeof(digest))) continue;
        // Match the WinPE signer check. Windows still applies its own policy at install time.
        CMSG_CTRL_VERIFY_SIGNATURE_EX_PARA signer = {
            .cbSize = sizeof(signer), .dwSignerIndex = 0,
            .dwSignerType = CMSG_VERIFY_SIGNER_CERT, .pvSigner = (void *)certificate,
        };
        approved = CryptMsgControl(message, 0, CMSG_CTRL_VERIFY_SIGNATURE_EX, &signer);
        CertFreeCertificateContext(certificate);
        break;
    }
    CryptMsgClose(message);
    CertCloseStore(certificates, 0);
    return approved;
}

static BOOL qa_live_catalog_contains(HANDLE catalog, HCATADMIN admin, const wchar_t *path)
{
    HANDLE file = CreateFileW(path, GENERIC_READ, FILE_SHARE_READ, NULL, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, NULL);
    if (file == INVALID_HANDLE_VALUE) return FALSE;
    BYTE digest[32];
    DWORD length = sizeof(digest);
    BOOL hashed = CryptCATAdminCalcHashFromFileHandle2(admin, file, &length, digest, 0);
    CloseHandle(file);
    if (!hashed || length != sizeof(digest)) return FALSE;

    CRYPTCATMEMBER *member = NULL;
    while ((member = CryptCATEnumerateMember(catalog, member))) {
        const SIP_INDIRECT_DATA *data = member->pIndirectData;
        if (data && data->DigestAlgorithm.pszObjId &&
            !strcmp(data->DigestAlgorithm.pszObjId, szOID_NIST_sha256) &&
            data->Digest.cbData == length && !memcmp(data->Digest.pbData, digest, length)) return TRUE;
    }
    return FALSE;
}

static DWORD qa_live_verify(const wchar_t *folder)
{
    wchar_t path[MAX_PATH];
    qa_live_driver_path(path, folder, L"uavfgpu.cat");
    if (!qa_live_catalog_signature(path)) return ERROR_INVALID_IMAGE_HASH;
    HANDLE catalog = CryptCATOpen(path, CRYPTCAT_OPEN_EXISTING, 0, 0, 0);
    if (catalog == INVALID_HANDLE_VALUE) return GetLastError();
    HCATADMIN admin;
    DWORD result = ERROR_SUCCESS;
    if (!CryptCATAdminAcquireContext2(&admin, NULL, BCRYPT_SHA256_ALGORITHM, NULL, 0)) {
        result = GetLastError();
    } else {
        for (unsigned i = 0; i < ARRAYSIZE(qa_live_driver_files); ++i) {
            if (i == 1) continue; // The catalog's own signature covers this file.
            qa_live_driver_path(path, folder, qa_live_driver_files[i]);
            if (!qa_live_catalog_contains(catalog, admin, path)) {
                result = ERROR_INVALID_IMAGE_HASH;
                break;
            }
        }
        CryptCATAdminReleaseContext(admin, 0);
    }
    CryptCATClose(catalog);
    if (result != ERROR_SUCCESS) return result;

    qa_live_driver_path(path, folder, L"uavfgpu.inf");
    wchar_t value[40];
    GetPrivateProfileStringW(L"Version", L"CatalogFile", L"", value, ARRAYSIZE(value), path);
    if (_wcsicmp(value, L"uavfgpu.cat")) return ERROR_INVALID_DATA;
    GetPrivateProfileStringW(L"Version", L"Class", L"", value, ARRAYSIZE(value), path);
    if (_wcsicmp(value, L"Display")) return ERROR_INVALID_DATA;
    HINF inf = SetupOpenInfFileW(path, L"Display", INF_STYLE_WIN4, NULL);
    if (inf == INVALID_HANDLE_VALUE) return GetLastError();
    INFCONTEXT model;
    BOOL match = SetupFindFirstLineW(inf, L"UAVF.NTARM64.10.0...16299", NULL, &model) &&
                 SetupGetStringFieldW(&model, 2, value, ARRAYSIZE(value), NULL) &&
                 !_wcsicmp(value, L"ACPI\\UAV0001");
    SetupCloseInfFile(inf);
    return match ? ERROR_SUCCESS : ERROR_INVALID_DATA;
}

static void qa_live_reply(SOCKET peer, DWORD result, BOOL exited, HANDLE output)
{
    LARGE_INTEGER size = {0};
    if (output != INVALID_HANDLE_VALUE &&
        (!GetFileSizeEx(output, &size) || !SetFilePointerEx(output, (LARGE_INTEGER){0}, NULL, FILE_BEGIN)))
        size.QuadPart = 0;
    DWORD left = (DWORD)min(size.QuadPart, (LONGLONG)QA_LIVE_OUTPUT_LIMIT);
    char header[120];
    int length = snprintf(header, sizeof(header), "RESULT %lu %d %d %u %lu %d\n",
        result, !!exited, exited && result == ERROR_SUCCESS_REBOOT_REQUIRED,
        GetOEMCP(), left, size.QuadPart > QA_LIVE_OUTPUT_LIMIT);
    const ULONGLONG deadline = GetTickCount64() + DIAG_DEADLINE_MS;
    if (!diag_send(peer, header, length, deadline)) return;
    while (left) {
        char data[4096];
        DWORD count;
        if (!ReadFile(output, data, min(left, (DWORD)sizeof(data)), &count, NULL) ||
            !count || !diag_send(peer, data, count, deadline)) return;
        left -= count;
    }
    diag_send(peer, "END\n", 4, deadline);
}

static void qa_live_run_pnputil(SOCKET peer, const wchar_t *folder)
{
    wchar_t exe[MAX_PATH], inf[MAX_PATH], path[MAX_PATH], command[2 * MAX_PATH + 40];
    static const wchar_t suffix[] = L"\\pnputil.exe";
    UINT length = GetSystemDirectoryW(exe, ARRAYSIZE(exe));
    if (!length || length + ARRAYSIZE(suffix) > ARRAYSIZE(exe)) {
        qa_live_reply(peer, ERROR_BAD_PATHNAME, FALSE, INVALID_HANDLE_VALUE);
        return;
    }
    memcpy(exe + length, suffix, sizeof(suffix));
    qa_live_driver_path(inf, folder, L"uavfgpu.inf");
    qa_live_driver_path(path, folder, L"pnputil.log");
    swprintf(command, ARRAYSIZE(command), L"\"%ls\" /add-driver \"%ls\" /install", exe, inf);

    SECURITY_ATTRIBUTES inheritance = {sizeof(inheritance), NULL, TRUE};
    HANDLE output = CreateFileW(path, GENERIC_READ | GENERIC_WRITE, FILE_SHARE_READ,
                                &inheritance, CREATE_NEW, FILE_ATTRIBUTE_TEMPORARY, NULL);
    if (output == INVALID_HANDLE_VALUE) {
        qa_live_reply(peer, GetLastError(), FALSE, INVALID_HANDLE_VALUE);
        return;
    }
    HANDLE input = CreateFileW(L"NUL", GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE,
                               &inheritance, OPEN_EXISTING, 0, NULL);
    if (input == INVALID_HANDLE_VALUE) {
        qa_live_reply(peer, GetLastError(), FALSE, INVALID_HANDLE_VALUE);
    } else {
        STARTUPINFOW startup = {.cb = sizeof(startup), .dwFlags = STARTF_USESTDHANDLES,
                               .hStdInput = input, .hStdOutput = output, .hStdError = output};
        PROCESS_INFORMATION child = {0};
        if (!CreateProcessW(exe, command, NULL, NULL, TRUE, CREATE_NO_WINDOW, NULL, folder, &startup, &child)) {
            qa_live_reply(peer, GetLastError(), FALSE, INVALID_HANDLE_VALUE);
        } else {
            CloseHandle(child.hThread);
            DWORD wait = WaitForSingleObject(child.hProcess, QA_LIVE_INSTALL_MS);
            DWORD code;
            if (wait == WAIT_OBJECT_0 && GetExitCodeProcess(child.hProcess, &code)) {
                qa_live_reply(peer, code, TRUE, output);
            } else {
                qa_live_reply(peer, wait == WAIT_TIMEOUT ? ERROR_TIMEOUT : GetLastError(), FALSE, INVALID_HANDLE_VALUE);
                // Keep the verified files and maintenance lock while Windows may still use them.
                WaitForSingleObject(child.hProcess, INFINITE);
            }
            CloseHandle(child.hProcess);
        }
        CloseHandle(input);
    }
    CloseHandle(output);
    DeleteFileW(path);
}

static void qa_live_driver_request(SOCKET peer)
{
    if (!g_svc_handle || InterlockedCompareExchange(&g_maintenance_busy, 1, 0)) {
        qa_live_reply(peer, g_svc_handle ? ERROR_BUSY : ERROR_ACCESS_DENIED, FALSE, INVALID_HANDLE_VALUE);
        return;
    }
    wchar_t folder[MAX_PATH], path[MAX_PATH];
    HANDLE root = qa_dump_program_data(folder), parent = INVALID_HANDLE_VALUE, child = INVALID_HANDLE_VALUE;
    DWORD result = root == INVALID_HANDLE_VALUE ? ERROR_PATH_NOT_FOUND :
                   qa_get_dump_directory(folder, FALSE, TRUE, &parent);
    uint64_t nonce;
    if (result == ERROR_SUCCESS) {
        if (BCryptGenRandom(NULL, (PUCHAR)&nonce, sizeof(nonce), BCRYPT_USE_SYSTEM_PREFERRED_RNG) < 0) {
            result = ERROR_GEN_FAILURE;
        } else if (wcslen(folder) + 66 >= ARRAYSIZE(folder)) {
            result = ERROR_BAD_PATHNAME;
        } else {
            size_t offset = wcslen(folder);
            swprintf(folder + offset, ARRAYSIZE(folder) - offset, L"\\driver-%016llx", (unsigned long long)nonce);
            result = qa_get_dump_directory(folder, FALSE, TRUE, &child);
        }
    }
    if (result == ERROR_SUCCESS) {
        static const char ready[] = "UAVF_QA_DRIVER 1\n";
        ULONGLONG deadline = GetTickCount64() + QA_LIVE_UPLOAD_MS;
        result = diag_send(peer, ready, sizeof(ready) - 1, deadline)
               ? qa_live_upload(peer, folder, deadline) : ERROR_BROKEN_PIPE;
        if (result == ERROR_SUCCESS) result = qa_live_verify(folder);
        if (result == ERROR_SUCCESS) qa_live_run_pnputil(peer, folder);
        for (unsigned i = 0; i < ARRAYSIZE(qa_live_driver_files); ++i) {
            qa_live_driver_path(path, folder, qa_live_driver_files[i]);
            DeleteFileW(path);
        }
        CloseHandle(child);
        RemoveDirectoryW(folder);
    }
    if (result != ERROR_SUCCESS) qa_live_reply(peer, result, FALSE, INVALID_HANDLE_VALUE);
    if (parent != INVALID_HANDLE_VALUE) CloseHandle(parent);
    if (root != INVALID_HANDLE_VALUE) CloseHandle(root);
    InterlockedExchange(&g_maintenance_busy, 0);
}
