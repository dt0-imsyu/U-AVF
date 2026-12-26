/* SPDX-License-Identifier: LicenseRef-UAVF-1.0
 *
 * Windows ARM64 MaliBridge multi-lane AVF vsock <-> loopback TCP relay.
 *
 * Bridges local authenticated TCP connections (127.0.0.1:4058) from any
 * Windows session (Session 0, Winlogon, UAC Secure Desktop, User Desktop)
 * to the Android host's 24-lane MaliBridgeConnectionPool on vsock port 4057.
 *
 * Uses direct nonblocking accept/send/recv on viosocklib.dll to avoid the
 * virtio-win Viosock Winsock select() readiness bug.
 */
#define WIN32_LEAN_AND_MEAN
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <bcrypt.h>
#ifdef UAVF_QA_DIAGNOSTICS
#define INITGUID
#include <devpkey.h>
#undef INITGUID
#include <newdev.h>
#include <aclapi.h>
#include <dismapi.h>
#include <wincrypt.h>
#include <mscat.h>
#include <regstr.h>
#include <sddl.h>
#include <setupapi.h>
#include <softpub.h>
#include <winevt.h>
#include <wintrust.h>
#include <winioctl.h>
#ifndef DIIRFLAG_INSTALL_AS_SET
#define DIIRFLAG_INSTALL_AS_SET 0x00000040
#endif
#endif
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define UAVF_VSOCK_PORT      4057u
#define UAVF_DIAG_VSOCK_PORT 4056u
#define UAVF_TCP_PORT        4058u
#define UAVF_HOST_CID        2u
#define UAVF_MAX_IDLE_LANES  24
#define UAVF_TOKEN_BYTES     16
#define UAVF_BUF_SIZE        (256 * 1024)
#define UAVF_SOCK_BUF        (1024 * 1024)
#define UAVF_SERVICE_NAME    "UAVFMaliBridgeRelay"

#pragma pack(push, 1)
typedef struct {
    ADDRESS_FAMILY family;
    USHORT reserved;
    UINT port;
    UINT cid;
} viosock_addr;
#pragma pack(pop)

static volatile LONG g_stop = 0;
static uint8_t g_token[UAVF_TOKEN_BYTES];
static int g_use_token = 1;
static char g_token_path[MAX_PATH] = "C:\\ProgramData\\U-AVF\\vkb-token";
static uint16_t g_tcp_port = UAVF_TCP_PORT;
static uint32_t g_vsock_port = UAVF_VSOCK_PORT;

/* Idle pool of pre-accepted host vsock lanes */
static CRITICAL_SECTION g_pool_lock;
static CONDITION_VARIABLE g_pool_cv;
struct viosock_lane {
    SOCKET sock;
    ULONGLONG accepted_ms;
};
static struct viosock_lane g_idle_lanes[UAVF_MAX_IDLE_LANES];
static int g_idle_count = 0;

static SERVICE_STATUS_HANDLE g_svc_handle = NULL;
static SERVICE_STATUS g_svc_status;

static void log_msg(const char *fmt, ...)
{
    va_list ap;
    va_start(ap, fmt);
    fprintf(stderr, "[uavf-vkb-relay] ");
    vfprintf(stderr, fmt, ap);
    fprintf(stderr, "\n");
    fflush(stderr);
    va_end(ap);
}

static int set_nonblocking(SOCKET s, int nb)
{
    u_long mode = nb ? 1u : 0u;
    return ioctlsocket(s, FIONBIO, &mode);
}

static void tune_tcp_socket(SOCKET s)
{
    int one = 1;
    int buf = UAVF_SOCK_BUF;
    setsockopt(s, IPPROTO_TCP, TCP_NODELAY, (const char *)&one, sizeof(one));
    setsockopt(s, SOL_SOCKET, SO_SNDBUF, (const char *)&buf, sizeof(buf));
    setsockopt(s, SOL_SOCKET, SO_RCVBUF, (const char *)&buf, sizeof(buf));
}

static int generate_token_file(void)
{
    if (!g_use_token) return 0;
    if (BCryptGenRandom(NULL, g_token, UAVF_TOKEN_BYTES, BCRYPT_USE_SYSTEM_PREFERRED_RNG) != 0) {
        /* Fallback to tick + pid entropy if BCrypt fails in minimal WinPE */
        ULONGLONG t = GetTickCount64();
        DWORD pid = GetCurrentProcessId();
        for (int i = 0; i < UAVF_TOKEN_BYTES; i++)
            g_token[i] = (uint8_t)((t >> ((i & 7) * 8)) ^ (pid * 2654435761u >> ((i & 3) * 8)) ^ (i * 73));
    }
    /* Ensure parent directory exists */
    char dir[MAX_PATH];
    strncpy(dir, g_token_path, sizeof(dir) - 1);
    dir[sizeof(dir) - 1] = 0;
    char *slash = strrchr(dir, '\\');
    if (slash) {
        *slash = 0;
        CreateDirectoryA(dir, NULL);
    }
    char hex[UAVF_TOKEN_BYTES * 2 + 2];
    for (int i = 0; i < UAVF_TOKEN_BYTES; i++)
        snprintf(hex + i * 2, 3, "%02x", g_token[i]);
    hex[UAVF_TOKEN_BYTES * 2] = '\n';
    hex[UAVF_TOKEN_BYTES * 2 + 1] = 0;

    FILE *f = fopen(g_token_path, "wb");
    if (!f) {
        log_msg("failed to write token file %s (err=%lu)", g_token_path, GetLastError());
        return -1;
    }
    fwrite(hex, 1, UAVF_TOKEN_BYTES * 2 + 1, f);
    fclose(f);
    return 0;
}

static DWORD query_viosock_af(void)
{
    HANDLE d = CreateFileW(L"\\??\\Viosock", GENERIC_READ, FILE_SHARE_READ,
                           NULL, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, NULL);
    if (d == INVALID_HANDLE_VALUE) {
        log_msg("CreateFile(\\??\\Viosock) failed err=%lu", GetLastError());
        return 0;
    }
    DWORD af = 0, n = 0;
    BOOL ok = DeviceIoControl(d, 0x0801300C, NULL, 0, &af, sizeof(af), &n, NULL);
    CloseHandle(d);
    if (!ok || n != 4 || !af || af > 0xFFFF) {
        log_msg("Viosock AF IOCTL failed ok=%d n=%lu af=%lu", (int)ok, n, af);
        return 0;
    }
    return af;
}

static DWORD WINAPI vsock_accept_thread(LPVOID param)
{
    DWORD af = (DWORD)(uintptr_t)param;
    SOCKET listener = socket((int)af, SOCK_STREAM, 0);
    if (listener == INVALID_SOCKET) {
        log_msg("vsock socket(af=%lu) failed WSA=%d", af, WSAGetLastError());
        return 1;
    }
    viosock_addr addr;
    memset(&addr, 0, sizeof(addr));
    addr.family = (ADDRESS_FAMILY)af;
    addr.port = g_vsock_port;
    addr.cid = UINT32_MAX;
    if (bind(listener, (const struct sockaddr *)&addr, sizeof(addr)) != 0 ||
        listen(listener, 32) != 0) {
        log_msg("vsock bind/listen(%u) failed WSA=%d", g_vsock_port, WSAGetLastError());
        closesocket(listener);
        return 1;
    }
    set_nonblocking(listener, 1);
    log_msg("vsock listener ready on port %u (af=%lu)", g_vsock_port, af);

    while (!InterlockedCompareExchange(&g_stop, 0, 0)) {
        EnterCriticalSection(&g_pool_lock);
        while (g_idle_count >= UAVF_MAX_IDLE_LANES && !InterlockedCompareExchange(&g_stop, 0, 0))
            SleepConditionVariableCS(&g_pool_cv, &g_pool_lock, 50);
        LeaveCriticalSection(&g_pool_lock);
        if (InterlockedCompareExchange(&g_stop, 0, 0)) break;

        viosock_addr remote;
        int rlen = sizeof(remote);
        SOCKET peer = accept(listener, (struct sockaddr *)&remote, &rlen);
        if (peer == INVALID_SOCKET) {
            int err = WSAGetLastError();
            if (err == WSAEWOULDBLOCK) {
                Sleep(1);
                continue;
            }
            log_msg("vsock accept error WSA=%d", err);
            Sleep(20);
            continue;
        }
        if (rlen != (int)sizeof(remote) || remote.family != (ADDRESS_FAMILY)af ||
            remote.cid != UAVF_HOST_CID) {
            log_msg("rejected non-host vsock peer cid=%u", remote.cid);
            closesocket(peer);
            continue;
        }
        set_nonblocking(peer, 1);
        EnterCriticalSection(&g_pool_lock);
        if (g_idle_count < UAVF_MAX_IDLE_LANES) {
            g_idle_lanes[g_idle_count++] = (struct viosock_lane){peer, GetTickCount64()};
            WakeConditionVariable(&g_pool_cv);
        } else {
            closesocket(peer);
        }
        LeaveCriticalSection(&g_pool_lock);
    }

    closesocket(listener);
    return 0;
}

struct qa37_lane_check {
    unsigned dropped;
    int last_error;
    ULONGLONG age_ms, last_drop_age_ms;
};

static int qa37_disconnected(int error)
{
    return error == WSAESHUTDOWN || error == WSAECONNRESET ||
           error == WSAECONNABORTED || error == WSAENOTCONN || error == WSAENOTSOCK;
}

static int qa37_can_replace(int result, int error, unsigned attempts, int exchanged, int offset)
{
    /* An unsuccessful first send has not delivered the retained TCP prefix.
     * Once anything crossed either way, we cannot move or replay the session. */
    return result == SOCKET_ERROR && qa37_disconnected(error) &&
           attempts < 2 && !exchanged && offset == 0;
}

static SOCKET acquire_vsock_lane(DWORD timeout_ms, struct qa37_lane_check *check)
{
    ULONGLONG deadline = GetTickCount64() + timeout_ms;
    for (;;) {
        struct viosock_lane lane = {INVALID_SOCKET, 0};
        EnterCriticalSection(&g_pool_lock);
        while (g_idle_count == 0 && !InterlockedCompareExchange(&g_stop, 0, 0)) {
            ULONGLONG now = GetTickCount64();
            if (now >= deadline) break;
            DWORD wait = (DWORD)(deadline - now);
            if (wait > 50) wait = 50;
            SleepConditionVariableCS(&g_pool_cv, &g_pool_lock, wait);
        }
        if (g_idle_count > 0 && GetTickCount64() < deadline &&
            !InterlockedCompareExchange(&g_stop, 0, 0)) {
            lane = g_idle_lanes[--g_idle_count];
            WakeConditionVariable(&g_pool_cv);
        }
        LeaveCriticalSection(&g_pool_lock);
        if (lane.sock == INVALID_SOCKET) return INVALID_SOCKET;

        viosock_addr peer = {0};
        int len = sizeof(peer);
        const int rc = getpeername(lane.sock, (struct sockaddr *)&peer, &len);
        const int err = rc == SOCKET_ERROR ? WSAGetLastError() : 0;
        const ULONGLONG age = GetTickCount64() - lane.accepted_ms;
        /* No select/MSG_PEEK: the virtio provider has readiness limitations.
         * Unknown query errors keep the former behavior; the first send
         * still has a bounded failover. Never consume bytes to test a lane. */
        if ((rc == SOCKET_ERROR && qa37_disconnected(err)) ||
            (rc == 0 && len == (int)sizeof(peer) && peer.cid != UAVF_HOST_CID)) {
            check->dropped++;
            check->last_error = err ? err : WSAEACCES;
            check->last_drop_age_ms = age;
            closesocket(lane.sock);
            continue;
        }
        check->age_ms = age;
        return lane.sock;
    }
}

static int recv_exact_blocking(SOCKET s, uint8_t *buf, int len, DWORD timeout_ms)
{
    DWORD tv = timeout_ms;
    setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, (const char *)&tv, sizeof(tv));
    int off = 0;
    while (off < len) {
        int n = recv(s, (char *)buf + off, len - off, 0);
        if (n <= 0) return -1;
        off += n;
    }
    tv = 0;
    setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, (const char *)&tv, sizeof(tv));
    return 0;
}


#ifdef UAVF_QA_DIAGNOSTICS
static void qa32_relay_record(const char *arm, const char *op, const char *why, int rc, int wsa,
                              unsigned lane_id, unsigned tcp_peer, viosock_addr local, viosock_addr peer,
                              unsigned t2v_pending, unsigned v2t_pending,
                              unsigned long long tr, unsigned long long vw,
                              unsigned long long vr, unsigned long long tw,
                              unsigned long long idle_ms)
{
    WCHAR path[MAX_PATH];
    DWORD count = GetWindowsDirectoryW(path, MAX_PATH);
    static const WCHAR suffix[] = L"\\Temp\\uavf_umd.log";
    if (!count || count > MAX_PATH - ARRAYSIZE(suffix)) return;
    memcpy(path + count, suffix, sizeof(suffix));
    HANDLE file = CreateFileW(path, FILE_APPEND_DATA | FILE_READ_ATTRIBUTES,
       FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, NULL, OPEN_EXISTING,
       FILE_FLAG_OPEN_REPARSE_POINT, NULL);
    if (file == INVALID_HANDLE_VALUE) return;
    BY_HANDLE_FILE_INFORMATION info;
    if (GetFileType(file) == FILE_TYPE_DISK && GetFileInformationByHandle(file, &info) &&
        !(info.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT)) &&
        !info.nFileSizeHigh && info.nFileSizeLow < 8u * 1024u * 1024u) {
        char line[640];
        int n = snprintf(line, sizeof(line),
            "[%llu pid=%lu tid=%lu] RELAY33: bridge=%u tcp_peer=%u vs_local_cid=%u vs_local_port=%u vs_peer_cid=%u vs_peer_port=%u arm=%s op=%s reason=%s rc=%d wsa=%d t2v_pending=%u v2t_pending=%u tcp_read=%llu vsock_written=%llu vsock_read=%llu tcp_written=%llu idle_ms=%llu\r\n",
            (unsigned long long)GetTickCount64(), GetCurrentProcessId(), GetCurrentThreadId(),
            lane_id, tcp_peer, local.cid, local.port, peer.cid, peer.port,
            arm, op, why, rc, wsa, t2v_pending, v2t_pending, tr, vw, vr, tw, idle_ms);
        DWORD out;
        if (n > 0 && (size_t)n < sizeof(line)) WriteFile(file, line, (DWORD)n, &out, NULL);
    }
    CloseHandle(file);
}
#endif

static DWORD WINAPI bridge_client_thread(LPVOID param)
{
    SOCKET tcp = (SOCKET)(uintptr_t)param;
    tune_tcp_socket(tcp);

    if (g_use_token) {
        uint8_t tok[UAVF_TOKEN_BYTES];
        if (recv_exact_blocking(tcp, tok, UAVF_TOKEN_BYTES, 5000) != 0 ||
            memcmp(tok, g_token, UAVF_TOKEN_BYTES) != 0) {
            closesocket(tcp);
            return 0;
        }
    }

    struct qa37_lane_check lane_check = {0};
    SOCKET vsock = acquire_vsock_lane(5000, &lane_check);
    if (vsock == INVALID_SOCKET) {
#ifdef UAVF_QA_DIAGNOSTICS
        qa32_relay_record("vsock", "acquire", "qa37_no_lane", (int)lane_check.dropped,
            lane_check.last_error, 0, 0, (viosock_addr){0}, (viosock_addr){0},
            0, 0, 0, 0, 0, 0, lane_check.last_drop_age_ms);
#endif
        log_msg("no idle vsock lane available within 5s");
        closesocket(tcp);
        return 0;
    }

    set_nonblocking(tcp, 1);
    uint8_t *t2v = (uint8_t *)malloc(UAVF_BUF_SIZE);
    uint8_t *v2t = (uint8_t *)malloc(UAVF_BUF_SIZE);
    if (!t2v || !v2t) {
        free(t2v);
        free(v2t);
        closesocket(vsock);
        closesocket(tcp);
        return 0;
    }

    int t2v_len = 0, t2v_off = 0;
    int v2t_len = 0, v2t_off = 0;
    int idle_spins = 0;
    int exchanged = 0;
    unsigned replacements = 0;
    ULONGLONG replacement_deadline = 0;
    /* The legacy viosock TX driver returns raw STATUS_BUFFER_TOO_SMALL when
     * no peer credit is available, before enqueuing any bytes. Keep this
     * exact unsent suffix and continue pumping the opposite direction. */
    ULONGLONG credit_wait_since = 0, credit_retry_at = 0;
    const unsigned long viosock_no_credit = 0xC0000023UL;
    const ULONGLONG max_credit_wait_ms = 10000;

#ifdef UAVF_QA_DIAGNOSTICS
    const char *exit_arm = "service", *exit_op = "stop", *exit_reason = "g_stop";
    int exit_rc = 0, exit_wsa = 0;
    unsigned long long tr=0, vw=0, vr=0, tw=0;
    static volatile LONG qa32_next;
    const unsigned bridge_id = (unsigned)InterlockedIncrement(&qa32_next);
    struct sockaddr_in tp = {0};
    viosock_addr vl = {0}, vp = {0};
    int tl=sizeof(tp), ll=sizeof(vl), pl=sizeof(vp);
    unsigned peer_port = getpeername(tcp, (struct sockaddr *)&tp, &tl) == 0 ? ntohs(tp.sin_port) : 0;
    if (getsockname(vsock,(struct sockaddr *)&vl,&ll) != 0) memset(&vl,0,sizeof(vl));
    if (getpeername(vsock,(struct sockaddr *)&vp,&pl) != 0) memset(&vp,0,sizeof(vp));
    if (lane_check.dropped)
        qa32_relay_record("vsock", "acquire", "qa37_drop_disconnected", (int)lane_check.dropped,
            lane_check.last_error, bridge_id, peer_port, vl, vp,
            0, 0, 0, 0, 0, 0, lane_check.last_drop_age_ms);
#define Q32_EXIT(arm,op,reason,rc,err) do { exit_arm=arm; exit_op=op; exit_reason=reason; exit_rc=rc; exit_wsa=err; } while(0)
#define Q32_COUNT(k,n) do { k+=(unsigned)(n); } while(0)
#else
#define Q32_EXIT(arm,op,reason,rc,err) ((void)0)
#define Q32_COUNT(k,n) ((void)0)
#endif

    while (!InterlockedCompareExchange(&g_stop, 0, 0)) {
        int progressed = 0;

        /* TCP -> buffer */
        if (t2v_len == 0) {
            int n = recv(tcp, (char *)t2v, UAVF_BUF_SIZE, 0);
            const int q32_error = n == SOCKET_ERROR ? WSAGetLastError() : 0;
            if (n > 0) {
                Q32_COUNT(tr,n);
                t2v_len = n;
                t2v_off = 0;
                progressed = 1;
            } else if (n == 0) {
                Q32_EXIT("tcp","recv","eof",n,0);
                break;
            } else if (q32_error != WSAEWOULDBLOCK) {
                Q32_EXIT("tcp","recv","socket_error",n,q32_error);
                break;
            }
        }

        /* buffer -> vsock */
        if (t2v_len > t2v_off && (!credit_retry_at || GetTickCount64() >= credit_retry_at)) {
            int n = send(vsock, (char *)t2v + t2v_off, t2v_len - t2v_off, 0);
            const int q32_error = n == SOCKET_ERROR ? WSAGetLastError() : 0;
            if (n > 0) {
                Q32_COUNT(vw,n);
                exchanged = 1;
                t2v_off += n;
#ifdef UAVF_QA_DIAGNOSTICS
                if (credit_wait_since) {
                    static volatile LONG logged_credit_recoveries;
                    if (InterlockedIncrement(&logged_credit_recoveries) <= 64)
                        qa32_relay_record("vsock","send","credit_recovered",n,0,
                            bridge_id,peer_port,vl,vp,(unsigned)(t2v_len-t2v_off),
                            (unsigned)(v2t_len-v2t_off),tr,vw,vr,tw,lane_check.age_ms);
                }
#endif
                credit_wait_since = credit_retry_at = 0;
                if (t2v_off == t2v_len) t2v_len = t2v_off = 0;
                progressed = 1;
            } else if (n == SOCKET_ERROR && ((unsigned long)q32_error == viosock_no_credit ||
                                            (credit_wait_since && q32_error == WSAEWOULDBLOCK))) {
                const ULONGLONG now = GetTickCount64();
                if (!credit_wait_since) credit_wait_since = now;
                if (now - credit_wait_since >= max_credit_wait_ms) {
                    Q32_EXIT("vsock","send","credit_wait_timeout",n,q32_error);
                    break;
                }
                credit_retry_at = now + 1;
            } else if (qa37_can_replace(n, q32_error, replacements, exchanged, t2v_off)) {
                ULONGLONG now = GetTickCount64();
                if (!replacement_deadline) replacement_deadline = now + 1500;
                if (now >= replacement_deadline) {
                    Q32_EXIT("vsock","send","qa37_replace_deadline",n,q32_error);
                    break;
                }
#ifdef UAVF_QA_DIAGNOSTICS
                qa32_relay_record("vsock","send","qa37_replace_before_first_byte",n,q32_error,
                    bridge_id,peer_port,vl,vp,(unsigned)(t2v_len-t2v_off),0,tr,vw,vr,tw,lane_check.age_ms);
#endif
                ++replacements;
                closesocket(vsock);
                lane_check = (struct qa37_lane_check){0};
                vsock = acquire_vsock_lane((DWORD)(replacement_deadline-now), &lane_check);
                if (vsock == INVALID_SOCKET) {
                    Q32_EXIT("vsock","acquire","qa37_no_replacement",n,q32_error);
                    break;
                }
#ifdef UAVF_QA_DIAGNOSTICS
                memset(&vl,0,sizeof(vl));
                memset(&vp,0,sizeof(vp));
                ll=sizeof(vl); pl=sizeof(vp);
                if (getsockname(vsock,(struct sockaddr *)&vl,&ll) != 0) memset(&vl,0,sizeof(vl));
                if (getpeername(vsock,(struct sockaddr *)&vp,&pl) != 0) memset(&vp,0,sizeof(vp));
                if (lane_check.dropped)
                    qa32_relay_record("vsock","acquire","qa37_drop_disconnected",(int)lane_check.dropped,
                        lane_check.last_error,bridge_id,peer_port,vl,vp,
                        (unsigned)(t2v_len-t2v_off),0,tr,vw,vr,tw,lane_check.last_drop_age_ms);
                qa32_relay_record("vsock","acquire","qa37_replacement_assigned",(int)replacements,0,
                    bridge_id,peer_port,vl,vp,(unsigned)(t2v_len-t2v_off),0,tr,vw,vr,tw,lane_check.age_ms);
#endif
                credit_wait_since = credit_retry_at = 0;
                idle_spins = 0;
                continue;
            } else if (n == 0 || q32_error != WSAEWOULDBLOCK) {
                Q32_EXIT("vsock","send",n == 0 ? "zero_write" : "socket_error",n,q32_error);
                break;
            }
        }

        /* vsock -> buffer */
        if (v2t_len == 0) {
            int n = recv(vsock, (char *)v2t, UAVF_BUF_SIZE, 0);
            const int q32_error = n == SOCKET_ERROR ? WSAGetLastError() : 0;
            if (n > 0) {
                Q32_COUNT(vr,n);
                exchanged = 1;
                v2t_len = n;
                v2t_off = 0;
                progressed = 1;
            } else if (n == 0) {
                Q32_EXIT("vsock","recv","eof",n,0);
                break;
            } else if (q32_error != WSAEWOULDBLOCK) {
                Q32_EXIT("vsock","recv","socket_error",n,q32_error);
                break;
            }
        }

        /* buffer -> TCP */
        if (v2t_len > v2t_off) {
            int n = send(tcp, (char *)v2t + v2t_off, v2t_len - v2t_off, 0);
            const int q32_error = n == SOCKET_ERROR ? WSAGetLastError() : 0;
            if (n > 0) {
                Q32_COUNT(tw,n);
                v2t_off += n;
                if (v2t_off == v2t_len) v2t_len = v2t_off = 0;
                progressed = 1;
            } else if (n == 0 || q32_error != WSAEWOULDBLOCK) {
                Q32_EXIT("tcp","send",n == 0 ? "zero_write" : "socket_error",n,q32_error);
                break;
            }
        }

        if (progressed) {
            idle_spins = 0;
        } else if (++idle_spins < 64) {
            SwitchToThread();
        } else {
            Sleep(1);
        }
    }

#ifdef UAVF_QA_DIAGNOSTICS
    qa32_relay_record(exit_arm,exit_op,exit_reason,exit_rc,exit_wsa,
                      bridge_id,peer_port,vl,vp,(unsigned)(t2v_len-t2v_off),
                      (unsigned)(v2t_len-v2t_off),tr,vw,vr,tw,lane_check.age_ms);
#endif
#undef Q32_COUNT
#undef Q32_EXIT
    free(t2v);
    free(v2t);
    if (vsock != INVALID_SOCKET) closesocket(vsock);
    closesocket(tcp);
    return 0;
}

#ifdef UAVF_QA_DIAGNOSTICS
enum { DIAG_WORKERS = 4, DIAG_DEADLINE_MS = 8000, DIAG_LOG_LIMIT = 65536 };
static volatile LONG g_maintenance_busy;
static volatile LONG g_trace_busy;
static volatile LONG g_dump_busy;
static volatile LONG g_etw_busy;
static int g_enable_gpu_dumps;
static int g_recovery_mode;

static int diag_send(SOCKET peer, const char *bytes, int size, ULONGLONG deadline)
{
    while (size > 0 && GetTickCount64() < deadline && !InterlockedCompareExchange(&g_stop, 0, 0)) {
        int sent = send(peer, bytes, size, 0);
        if (sent > 0) { bytes += sent; size -= sent; continue; }
        if (sent == 0 || WSAGetLastError() != WSAEWOULDBLOCK) return 0;
        Sleep(5);
    }
    return size == 0;
}

static HANDLE diag_open_umd_log(void)
{
    wchar_t path[MAX_PATH];
    UINT length = GetWindowsDirectoryW(path, MAX_PATH);
    const wchar_t suffix[] = L"\\Temp\\uavf_umd.log";
    if (!length || length + ARRAYSIZE(suffix) > MAX_PATH) return INVALID_HANDLE_VALUE;
    memcpy(path + length, suffix, sizeof(suffix));
    HANDLE file = CreateFileW(path, GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                             NULL, OPEN_EXISTING, FILE_FLAG_OPEN_REPARSE_POINT, NULL);
    if (file == INVALID_HANDLE_VALUE) return file;
    BY_HANDLE_FILE_INFORMATION info;
    if (GetFileType(file) != FILE_TYPE_DISK || !GetFileInformationByHandle(file, &info) ||
            (info.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT))) {
        CloseHandle(file);
        return INVALID_HANDLE_VALUE;
    }
    return file;
}

static int diag_log(SOCKET peer, ULONGLONG deadline)
{
    HANDLE file = diag_open_umd_log();
    if (file == INVALID_HANDLE_VALUE) return 0;
    LARGE_INTEGER size, start;
    int ok = GetFileSizeEx(file, &size);
    if (ok) {
        start.QuadPart = size.QuadPart > DIAG_LOG_LIMIT ? size.QuadPart - DIAG_LOG_LIMIT : 0;
        ok = SetFilePointerEx(file, start, NULL, FILE_BEGIN) != 0;
        for (LONGLONG left = size.QuadPart - start.QuadPart; ok && left > 0;) {
            char data[2048];
            DWORD count = 0;
            DWORD wanted = left < (LONGLONG)sizeof(data) ? (DWORD)left : sizeof(data);
            ok = ReadFile(file, data, wanted, &count, NULL) && count &&
                 diag_send(peer, data, (int)count, deadline);
            left -= count;
        }
    }
    CloseHandle(file);
    return ok;
}

static int trace_record(SOCKET peer, const char *kind, const char *payload, int bytes, ULONGLONG deadline)
{
    char header[48];
    int length = snprintf(header, sizeof(header), "%s %d\n", kind, bytes);
    return length > 0 && length < (int)sizeof(header) &&
           diag_send(peer, header, length, deadline) &&
           diag_send(peer, payload, bytes, deadline);
}

#define QA_DUMP_LIMIT (32u * 1024u * 1024u)
static const wchar_t qa_dump_suffix[] = L"\\UAVF-GpuCrashDumps";

static HANDLE qa_open_dump_directory(const wchar_t *path)
{
    HANDLE directory = CreateFileW(path, FILE_READ_ATTRIBUTES | READ_CONTROL, FILE_SHARE_READ | FILE_SHARE_WRITE,
                                  NULL, OPEN_EXISTING,
                                  FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT, NULL);
    if (directory == INVALID_HANDLE_VALUE) return directory;
    BY_HANDLE_FILE_INFORMATION info;
    if (GetFileInformationByHandle(directory, &info) &&
            (info.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT)) ==
            FILE_ATTRIBUTE_DIRECTORY) return directory;
    CloseHandle(directory);
    SetLastError(ERROR_ACCESS_DENIED);
    return INVALID_HANDLE_VALUE;
}

static BOOL qa_dump_acl_matches(PACL actual, PACL expected)
{
    if (actual->AceCount != expected->AceCount) return FALSE;
    for (DWORD i = 0; i < expected->AceCount; ++i) {
        void *actual_ace, *expected_ace;
        if (!GetAce(actual, i, &actual_ace) || !GetAce(expected, i, &expected_ace)) return FALSE;
        ACE_HEADER *ace = actual_ace, *reference = expected_ace;
        if (ace->AceSize != reference->AceSize || memcmp(ace, reference, ace->AceSize)) return FALSE;
    }
    return TRUE;
}

static DWORD qa_get_dump_directory(const wchar_t *path, BOOL dwm, BOOL create, HANDLE *directory)
{
    // Protect the path at creation time so an interactive user cannot substitute
    // a dump file or redirect Windows Error Reporting through a reparse point.
    const wchar_t *sddl = dwm
        ? L"O:SYD:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;0x1301bf;;;S-1-5-90-0)"
        : L"O:SYD:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)";
    PSECURITY_DESCRIPTOR descriptor;
    if (!ConvertStringSecurityDescriptorToSecurityDescriptorW(sddl, SDDL_REVISION_1, &descriptor, NULL))
        return GetLastError();
    DWORD result = ERROR_SUCCESS;
    SECURITY_ATTRIBUTES security = {sizeof(security), descriptor, FALSE};
    if (create && !CreateDirectoryW(path, &security)) {
        result = GetLastError();
        if (result == ERROR_ALREADY_EXISTS) result = ERROR_SUCCESS;
    }
    HANDLE folder = result == ERROR_SUCCESS ? qa_open_dump_directory(path) : INVALID_HANDLE_VALUE;
    if (result == ERROR_SUCCESS && folder == INVALID_HANDLE_VALUE) result = GetLastError();
    if (folder != INVALID_HANDLE_VALUE) {
        PSECURITY_DESCRIPTOR actual = NULL;
        PSID owner, expected_owner;
        PACL dacl, expected_dacl;
        BOOL present, ignored;
        SECURITY_DESCRIPTOR_CONTROL control;
        DWORD revision;
        result = GetSecurityInfo(folder, SE_FILE_OBJECT, OWNER_SECURITY_INFORMATION | DACL_SECURITY_INFORMATION,
                                 &owner, NULL, &dacl, NULL, &actual);
        if (result == ERROR_SUCCESS && (!GetSecurityDescriptorControl(actual, &control, &revision) ||
                !(control & SE_DACL_PROTECTED) || !owner || !dacl ||
                !GetSecurityDescriptorOwner(descriptor, &expected_owner, &ignored) ||
                !GetSecurityDescriptorDacl(descriptor, &present, &expected_dacl, &ignored) ||
                !EqualSid(owner, expected_owner) || !qa_dump_acl_matches(dacl, expected_dacl)))
            result = ERROR_ACCESS_DENIED;
        if (actual) LocalFree(actual);
    }
    LocalFree(descriptor);
    if (result == ERROR_SUCCESS) *directory = folder;
    else if (folder != INVALID_HANDLE_VALUE) CloseHandle(folder);
    return result;
}

static HANDLE qa_dump_program_data(wchar_t path[MAX_PATH])
{
    DWORD length = GetEnvironmentVariableW(L"ProgramData", path, MAX_PATH);
    if (length < 3 || length + ARRAYSIZE(qa_dump_suffix) + 24 >= MAX_PATH ||
            path[1] != L':' || path[2] != L'\\' || wcschr(path, L'%'))
        return INVALID_HANDLE_VALUE;
    HANDLE root = qa_open_dump_directory(path);
    if (root != INVALID_HANDLE_VALUE) wcscat(path, qa_dump_suffix);
    return root;
}

static DWORD qa_set_dump_policy(const wchar_t *process, const wchar_t *path)
{
    HKEY local_dumps, settings;
    DWORD disposition;
    DWORD result = RegCreateKeyExW(HKEY_LOCAL_MACHINE,
        L"SOFTWARE\\Microsoft\\Windows\\Windows Error Reporting\\LocalDumps",
        0, NULL, 0, KEY_CREATE_SUB_KEY | KEY_WOW64_64KEY, NULL, &local_dumps, NULL);
    if (result != ERROR_SUCCESS) return result;
    result = RegCreateKeyExW(local_dumps, process, 0, NULL, 0, KEY_SET_VALUE, NULL, &settings, &disposition);
    if (result == ERROR_SUCCESS) {
        if (disposition == REG_CREATED_NEW_KEY) {
            const DWORD dump_count = 3, dump_type = 0, flags = 0x488;
            result = RegSetValueExW(settings, L"DumpFolder", 0, REG_EXPAND_SZ, (const BYTE *)path,
                                    (DWORD)((wcslen(path) + 1) * sizeof(*path)));
            if (result == ERROR_SUCCESS)
                result = RegSetValueExW(settings, L"DumpCount", 0, REG_DWORD, (const BYTE *)&dump_count, sizeof(dump_count));
            if (result == ERROR_SUCCESS)
                result = RegSetValueExW(settings, L"DumpType", 0, REG_DWORD, (const BYTE *)&dump_type, sizeof(dump_type));
            if (result == ERROR_SUCCESS)
                result = RegSetValueExW(settings, L"CustomDumpFlags", 0, REG_DWORD, (const BYTE *)&flags, sizeof(flags));
            RegCloseKey(settings);
            if (result != ERROR_SUCCESS) RegDeleteKeyW(local_dumps, process);
        } else {
            RegCloseKey(settings);
            result = ERROR_ALREADY_EXISTS;
        }
    }
    RegCloseKey(local_dumps);
    return result;
}

static void qa_enable_dump_policy(void)
{
    wchar_t path[MAX_PATH];
    HANDLE program_data = qa_dump_program_data(path);
    if (program_data == INVALID_HANDLE_VALUE) {
        log_msg("QA WER could not open ProgramData");
        return;
    }
    HANDLE root;
    DWORD result = qa_get_dump_directory(path, FALSE, TRUE, &root);
    if (result == ERROR_SUCCESS) {
        size_t len = wcslen(path);
        const wchar_t *const processes[] = {L"dwm.exe", L"LogonUI.exe"};
        for (unsigned i = 0; i < ARRAYSIZE(processes); ++i) {
            swprintf(path + len, MAX_PATH - len, L"\\%ls", processes[i]);
            HANDLE leaf;
            result = qa_get_dump_directory(path, i == 0, TRUE, &leaf);
            if (result == ERROR_SUCCESS) {
                result = qa_set_dump_policy(processes[i], path);
                CloseHandle(leaf);
            }
            log_msg("QA WER configuration process=%ls win32=%lu", processes[i], result);
        }
        CloseHandle(root);
    } else {
        log_msg("QA WER dump directory win32=%lu", result);
    }
    CloseHandle(program_data);
}

static DWORD qa_dump_pid(const wchar_t *name, const wchar_t *process)
{
    size_t length = wcslen(process);
    if (_wcsnicmp(name, process, length) || name[length] != L'.') return 0;
    const wchar_t *digit = name + length + 1;
    uint64_t pid = 0;
    for (; *digit >= L'0' && *digit <= L'9'; ++digit) {
        pid = pid * 10 + (unsigned)(*digit - L'0');
        if (pid > UINT32_MAX) return 0;
    }
    return !_wcsicmp(digit, L".dmp") ? (DWORD)pid : 0;
}

static int qa_send_latest_dump(SOCKET peer, wchar_t *path, const wchar_t *process,
                               const char *kind, ULONGLONG deadline)
{
    size_t folder_length = wcslen(path);
    if (folder_length + wcslen(process) + 24 >= MAX_PATH) return 0;
    swprintf(path + folder_length, MAX_PATH - folder_length, L"\\%ls", process);
    HANDLE directory;
    if (qa_get_dump_directory(path, !wcscmp(process, L"dwm.exe"), FALSE, &directory) != ERROR_SUCCESS) {
        path[folder_length] = L'\0';
        return diag_send(peer, "MISSING\n", 8, deadline);
    }

    size_t name_offset = wcslen(path) + 1;
    wcscat(path, L"\\*");
    WIN32_FIND_DATAW found;
    HANDLE search = FindFirstFileW(path, &found);
    HANDLE latest = INVALID_HANDLE_VALUE;
    DWORD pid = 0, size = 0;
    FILETIME written = {0};
    if (search != INVALID_HANDLE_VALUE) {
        do {
            if (GetTickCount64() >= deadline) break;
            DWORD candidate = qa_dump_pid(found.cFileName, process);
            if (!candidate || name_offset + wcslen(found.cFileName) >= MAX_PATH ||
                    CompareFileTime(&found.ftLastWriteTime, &written) < 0) continue;
            wcscpy(path + name_offset, found.cFileName);
            HANDLE file = CreateFileW(path, GENERIC_READ, FILE_SHARE_READ, NULL, OPEN_EXISTING,
                                      FILE_FLAG_OPEN_REPARSE_POINT, NULL);
            if (file == INVALID_HANDLE_VALUE) continue;
            BY_HANDLE_FILE_INFORMATION info;
            DWORD bytes;
            char magic[4];
            if (GetFileType(file) == FILE_TYPE_DISK && GetFileInformationByHandle(file, &info) &&
                    !(info.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT)) &&
                    info.nNumberOfLinks == 1 && !info.nFileSizeHigh &&
                    info.nFileSizeLow >= 32 && info.nFileSizeLow <= QA_DUMP_LIMIT &&
                    CompareFileTime(&info.ftLastWriteTime, &written) >= 0 &&
                    ReadFile(file, magic, sizeof(magic), &bytes, NULL) && bytes == sizeof(magic) &&
                    !memcmp(magic, "MDMP", sizeof(magic))) {
                if (latest != INVALID_HANDLE_VALUE) CloseHandle(latest);
                latest = file;
                pid = candidate;
                size = info.nFileSizeLow;
                written = info.ftLastWriteTime;
            } else {
                CloseHandle(file);
            }
        } while (FindNextFileW(search, &found));
        FindClose(search);
    }
    int ok;
    if (latest == INVALID_HANDLE_VALUE) {
        ok = diag_send(peer, "MISSING\n", 8, deadline);
    } else {
        char header[64];
        int length = snprintf(header, sizeof(header), "%s %lu %lu\n", kind, pid, size);
        ok = length > 0 && length < (int)sizeof(header) &&
             diag_send(peer, header, length, deadline) && diag_send(peer, "MDMP", 4, deadline);
        for (DWORD left = size - 4; ok && left;) {
            char data[8192];
            DWORD bytes;
            ok = ReadFile(latest, data, min(left, (DWORD)sizeof(data)), &bytes, NULL) &&
                 bytes && diag_send(peer, data, (int)bytes, deadline);
            if (ok) left -= bytes;
        }
        CloseHandle(latest);
    }
    CloseHandle(directory);
    path[folder_length] = L'\0';
    return ok;
}

static void diag_gpu_dumps(SOCKET peer)
{
    if (InterlockedCompareExchange(&g_dump_busy, 1, 0)) return;
    const ULONGLONG deadline = GetTickCount64() + 20000;
    wchar_t path[MAX_PATH];
    HANDLE root = qa_dump_program_data(path), dumps = INVALID_HANDLE_VALUE;
    if (root != INVALID_HANDLE_VALUE) qa_get_dump_directory(path, FALSE, FALSE, &dumps);
    static const char hello[] = "UAVF_GPU_DUMPS 1\n";
    if (diag_send(peer, hello, sizeof(hello) - 1, deadline)) {
        int ok = dumps == INVALID_HANDLE_VALUE
               ? diag_send(peer, "MISSING\nMISSING\n", 16, deadline)
               : qa_send_latest_dump(peer, path, L"dwm.exe", "DWM", deadline) &&
                 qa_send_latest_dump(peer, path, L"LogonUI.exe", "LOGONUI", deadline);
        if (ok) diag_send(peer, "END\n", 4, deadline);
    }
    if (dumps != INVALID_HANDLE_VALUE) CloseHandle(dumps);
    if (root != INVALID_HANDLE_VALUE) CloseHandle(root);
    InterlockedExchange(&g_dump_busy, 0);
}

enum {
    QA_ETW_MS = 15000,
    QA_EARLY_ETW_MS = 60000,
    QA_ETW_LIMIT = 64 * 1024 * 1024,
    QA_ETW_TRANSFER_MS = 60000,
    QA_ETW_REPLAY_MS = 90000,
    QA_EARLY_ETW_REPLAY_MS = 600000
};

static int g_qa_early_trace;
static volatile LONG g_early_trace_state;
static volatile LONG g_power_done;
static volatile LONG g_power_monitor_result;
static volatile LONG g_power_standby_result;
static volatile LONG g_early_trace_result;
static volatile LONG64 g_early_trace_start;
static volatile LONG64 g_early_trace_end;

// Only the recorder worker holding g_etw_busy accesses this slot. The file
// handle is delete-on-close, so a stopped relay leaves no replay file behind.
static struct {
    HANDLE file;
    ULONGLONG expires;
    char clock[96];
    int clock_size;
} g_etw_replay = { .file = INVALID_HANDLE_VALUE };

static void qa_expire_etl(ULONGLONG now)
{
    if (g_etw_replay.file != INVALID_HANDLE_VALUE && now >= g_etw_replay.expires) {
        CloseHandle(g_etw_replay.file);
        g_etw_replay.file = INVALID_HANDLE_VALUE;
    }
}

// Default WPR profiles size their buffers from machine memory. Keep this
// session finite in small guests by recording only composition and scheduling.
static const char qa_etw_profile[] =
    "<WindowsPerformanceRecorder Version=\"1.0\"><Profiles>"
    "<SystemCollector Id=\"Kernel\" Name=\"UAVF Kernel\">"
    "<BufferSize Value=\"256\"/><Buffers Value=\"48\"/></SystemCollector>"
    "<EventCollector Id=\"Graphics\" Name=\"UAVF Graphics\">"
    "<BufferSize Value=\"128\"/><Buffers Value=\"64\"/></EventCollector>"
    "<SystemProvider Id=\"Schedule\"><Keywords>"
    "<Keyword Value=\"ProcessThread\"/><Keyword Value=\"Loader\"/>"
    "<Keyword Value=\"CSwitch\"/><Keyword Value=\"ReadyThread\"/>"
    "</Keywords><Stacks><Stack Value=\"CSwitch\"/></Stacks></SystemProvider>"
    "<EventProvider Id=\"Dxg\" Name=\"802ec45a-1e99-4b83-9920-87c98277ba9d\" Level=\"5\">"
    "<Keywords><Keyword Value=\"0x277\"/></Keywords></EventProvider>"
    "<EventProvider Id=\"Dwm\" Name=\"9e9bba3c-2e38-40cb-99f4-9e8281425164\" Level=\"5\">"
    "<Keywords><Keyword Value=\"0x1ffff\"/></Keywords></EventProvider>"
    "<Profile Id=\"UavfGpu.Verbose.Memory\" Name=\"UavfGpu\" Description=\"U-AVF QA graphics and scheduling\""
    " LoggingMode=\"Memory\" DetailLevel=\"Verbose\"><Collectors>"
    "<SystemCollectorId Value=\"Kernel\"><SystemProviderId Value=\"Schedule\"/></SystemCollectorId>"
    "<EventCollectorId Value=\"Graphics\"><EventProviders>"
    "<EventProviderId Value=\"Dxg\"/><EventProviderId Value=\"Dwm\"/>"
    "</EventProviders></EventCollectorId></Collectors></Profile></Profiles></WindowsPerformanceRecorder>";

// Capture process/image lifecycle and graphics events across first composition.
// No high-frequency CSwitch stacks here: retain the early window in memory.
static const char qa_early_etw_profile[] =
    "<WindowsPerformanceRecorder Version=\"1.0\"><Profiles>"
    "<SystemCollector Id=\"Kernel\" Name=\"UAVF Early Kernel\">"
    "<BufferSize Value=\"128\"/><Buffers Value=\"64\"/></SystemCollector>"
    "<EventCollector Id=\"Graphics\" Name=\"UAVF Early Graphics\">"
    "<BufferSize Value=\"256\"/><Buffers Value=\"128\"/></EventCollector>"
    "<SystemProvider Id=\"Lifecycle\"><Keywords>"
    "<Keyword Value=\"ProcessThread\"/><Keyword Value=\"Loader\"/>"
    "</Keywords></SystemProvider>"
    "<EventProvider Id=\"Dxg\" Name=\"802ec45a-1e99-4b83-9920-87c98277ba9d\" Level=\"5\">"
    "<Keywords><Keyword Value=\"0x277\"/></Keywords></EventProvider>"
    "<EventProvider Id=\"Dwm\" Name=\"9e9bba3c-2e38-40cb-99f4-9e8281425164\" Level=\"5\">"
    "<Keywords><Keyword Value=\"0x1ffff\"/></Keywords></EventProvider>"
    "<Profile Id=\"UavfGpu.Verbose.Memory\" Name=\"UavfGpu\" Description=\"U-AVF QA early graphics lifecycle\""
    " LoggingMode=\"Memory\" DetailLevel=\"Verbose\"><Collectors>"
    "<SystemCollectorId Value=\"Kernel\"><SystemProviderId Value=\"Lifecycle\"/></SystemCollectorId>"
    "<EventCollectorId Value=\"Graphics\"><EventProviders>"
    "<EventProviderId Value=\"Dxg\"/><EventProviderId Value=\"Dwm\"/>"
    "</EventProviders></EventCollectorId></Collectors></Profile></Profiles></WindowsPerformanceRecorder>";

static DWORD qa_run_local_process(const wchar_t *exe, wchar_t *command, DWORD timeout)
{
    STARTUPINFOW startup = { .cb = sizeof(startup) };
    PROCESS_INFORMATION child = {0};
    if (!CreateProcessW(exe, command, NULL, NULL, FALSE, CREATE_NO_WINDOW, NULL, NULL, &startup, &child))
        return GetLastError();
    CloseHandle(child.hThread);
    DWORD wait = WaitForSingleObject(child.hProcess, timeout);
    DWORD result = ERROR_SUCCESS;
    if (wait == WAIT_OBJECT_0) {
        if (!GetExitCodeProcess(child.hProcess, &result)) result = GetLastError();
    } else {
        result = wait == WAIT_TIMEOUT ? ERROR_TIMEOUT : GetLastError();
        // This handle belongs to the fixed local command we just created.
        TerminateProcess(child.hProcess, result);
        WaitForSingleObject(child.hProcess, 1000);
    }
    CloseHandle(child.hProcess);
    return result;
}

static DWORD qa_send_etl(SOCKET peer, HANDLE file, ULONGLONG deadline)
{
    BY_HANDLE_FILE_INFORMATION info;
    DWORD result = ERROR_INVALID_DATA;
    if (GetFileType(file) == FILE_TYPE_DISK && GetFileInformationByHandle(file, &info) &&
            !(info.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT)) &&
            info.nNumberOfLinks == 1 && !info.nFileSizeHigh &&
            info.nFileSizeLow >= 64 && info.nFileSizeLow <= QA_ETW_LIMIT &&
            SetFilePointerEx(file, (LARGE_INTEGER){0}, NULL, FILE_BEGIN)) {
        char header[48];
        int length = snprintf(header, sizeof(header), "ETL %lu\n", info.nFileSizeLow);
        int ok = length > 0 && length < (int)sizeof(header) && diag_send(peer, header, length, deadline);
        for (DWORD left = info.nFileSizeLow; ok && left;) {
            char data[8192];
            DWORD bytes;
            ok = ReadFile(file, data, min(left, (DWORD)sizeof(data)), &bytes, NULL) &&
                 bytes && diag_send(peer, data, (int)bytes, deadline);
            if (ok) left -= bytes;
        }
        result = ok && diag_send(peer, "END\n", 4, deadline) ? ERROR_SUCCESS : ERROR_BROKEN_PIPE;
    }
    return result;
}

static DWORD qa_record_gpu_etw(SOCKET peer, const wchar_t *folder, BOOL early)
{
    wchar_t exe[MAX_PATH], path[MAX_PATH], profile[MAX_PATH], command[3 * MAX_PATH];
    UINT size = GetSystemDirectoryW(exe, ARRAYSIZE(exe));
    static const wchar_t suffix[] = L"\\wpr.exe";
    if (!size || size + ARRAYSIZE(suffix) > ARRAYSIZE(exe)) return ERROR_BAD_PATHNAME;
    memcpy(exe + size, suffix, sizeof(suffix));

    uint64_t nonce;
    if (BCryptGenRandom(NULL, (PUCHAR)&nonce, sizeof(nonce), BCRYPT_USE_SYSTEM_PREFERRED_RNG) < 0)
        return ERROR_GEN_FAILURE;
    wchar_t session[32];
    swprintf(session, ARRAYSIZE(session), L"UAVF-%016llx", (unsigned long long)nonce);
    if (swprintf(path, ARRAYSIZE(path), L"%ls\\%ls.etl", folder, session) < 0 ||
            swprintf(profile, ARRAYSIZE(profile), L"%ls\\%ls.wprp", folder, session) < 0)
        return ERROR_BAD_PATHNAME;
    HANDLE config = CreateFileW(profile, GENERIC_WRITE, 0, NULL, CREATE_NEW, FILE_ATTRIBUTE_TEMPORARY, NULL);
    if (config == INVALID_HANDLE_VALUE) return GetLastError();
    DWORD written = 0;
    const char *profile_text = early ? qa_early_etw_profile : qa_etw_profile;
    DWORD profile_size = (DWORD)strlen(profile_text);
    BOOL initialized = WriteFile(config, profile_text, profile_size, &written, NULL);
    DWORD result = initialized && written == profile_size ? ERROR_SUCCESS
                 : initialized ? ERROR_WRITE_FAULT : GetLastError();
    CloseHandle(config);
    if (result != ERROR_SUCCESS) {
        DeleteFileW(profile);
        return result;
    }

    // Record in memory. Only this request's uniquely named session is ever stopped or cancelled.
    swprintf(command, ARRAYSIZE(command),
             L"\"%ls\" -start \"%ls!UavfGpu\" -instancename %ls", exe, profile, session);
    result = qa_run_local_process(exe, command, 10000);
    if (result == ERROR_SUCCESS) {
        LARGE_INTEGER qpc, frequency;
        char header[96];
        int length = 0;
        DWORD duration = early ? QA_EARLY_ETW_MS : QA_ETW_MS;
        if (QueryPerformanceFrequency(&frequency) && QueryPerformanceCounter(&qpc))
            length = snprintf(header, sizeof(header), "CAPTURING %lu %llu %llu\n", duration,
                              (unsigned long long)qpc.QuadPart, (unsigned long long)frequency.QuadPart);
        if (length <= 0 || length >= (int)sizeof(header)) {
            result = ERROR_INVALID_DATA;
        } else {
            BOOL connected = !early && diag_send(peer, header, length, GetTickCount64() + 1000);
            ULONGLONG until = GetTickCount64() + duration;
            if (early) InterlockedExchange64(&g_early_trace_start, (LONG64)(until - duration));
            while (GetTickCount64() < until && !InterlockedCompareExchange(&g_stop, 0, 0)) {
                if (connected) {
                    char byte;
                    int received = recv(peer, &byte, 1, 0);
                    connected = received == SOCKET_ERROR && WSAGetLastError() == WSAEWOULDBLOCK;
                }
                Sleep(100);
            }
            if (InterlockedCompareExchange(&g_stop, 0, 0)) result = ERROR_CANCELLED;
            if (early) InterlockedExchange64(&g_early_trace_end, (LONG64)GetTickCount64());
        }
        if (result == ERROR_SUCCESS) {
            swprintf(command, ARRAYSIZE(command), L"\"%ls\" -stop \"%ls\" -skipPdbGen -instancename %ls",
                     exe, path, session);
            result = qa_run_local_process(exe, command, 25000);
            if (result == ERROR_SUCCESS) {
                HANDLE file = CreateFileW(path, GENERIC_READ | DELETE, 0, NULL, OPEN_EXISTING,
                    FILE_FLAG_OPEN_REPARSE_POINT | FILE_FLAG_SEQUENTIAL_SCAN | FILE_FLAG_DELETE_ON_CLOSE, NULL);
                if (file == INVALID_HANDLE_VALUE) {
                    result = GetLastError();
                    DeleteFileW(path);
                } else {
                    result = early ? ERROR_SUCCESS : qa_send_etl(peer, file, GetTickCount64() + QA_ETW_TRANSFER_MS);
                    if (early || result == ERROR_BROKEN_PIPE) {
                        g_etw_replay.file = file;
                        g_etw_replay.expires = GetTickCount64() +
                            (early ? QA_EARLY_ETW_REPLAY_MS : QA_ETW_REPLAY_MS);
                        memcpy(g_etw_replay.clock, header, length);
                        g_etw_replay.clock_size = length;
                    } else {
                        CloseHandle(file);
                    }
                }
                DeleteFileW(profile);
                return result;
            }
        }
    }
    swprintf(command, ARRAYSIZE(command), L"\"%ls\" -cancel -instancename %ls", exe, session);
    qa_run_local_process(exe, command, 8000);
    DeleteFileW(path);
    DeleteFileW(profile);
    return result;
}

static void diag_gpu_etw(SOCKET peer)
{
    static const char hello[] = "UAVF_GPU_ETW 2\n";
    if (!diag_send(peer, hello, sizeof(hello) - 1, GetTickCount64() + 1000)) return;
    DWORD result = ERROR_ACCESS_DENIED;
    if (g_svc_handle && g_enable_gpu_dumps) {
        result = ERROR_BUSY;
        if (!InterlockedCompareExchange(&g_etw_busy, 1, 0)) {
            qa_expire_etl(GetTickCount64());
            if (g_etw_replay.file != INVALID_HANDLE_VALUE) {
                ULONGLONG deadline = GetTickCount64() + QA_ETW_TRANSFER_MS;
                result = diag_send(peer, g_etw_replay.clock, g_etw_replay.clock_size, deadline)
                       ? qa_send_etl(peer, g_etw_replay.file, deadline) : ERROR_BROKEN_PIPE;
                if (result != ERROR_BROKEN_PIPE) {
                    CloseHandle(g_etw_replay.file);
                    g_etw_replay.file = INVALID_HANDLE_VALUE;
                }
            } else {
                wchar_t path[MAX_PATH];
                HANDLE root = qa_dump_program_data(path), directory = INVALID_HANDLE_VALUE;
                result = root != INVALID_HANDLE_VALUE ? qa_get_dump_directory(path, FALSE, FALSE, &directory)
                                                      : ERROR_PATH_NOT_FOUND;
                if (result == ERROR_SUCCESS) {
                    result = qa_record_gpu_etw(peer, path, FALSE);
                    CloseHandle(directory);
                }
                if (root != INVALID_HANDLE_VALUE) CloseHandle(root);
            }
            InterlockedExchange(&g_etw_busy, 0);
        }
    }
    if (result != ERROR_SUCCESS && result != ERROR_BROKEN_PIPE) {
        char error[40];
        int length = snprintf(error, sizeof(error), "ERROR %08lx\n", result);
        if (length > 0 && length < (int)sizeof(error))
            diag_send(peer, error, length, GetTickCount64() + 1000);
    }
}

static DWORD WINAPI qa_early_trace_worker(LPVOID unused)
{
    (void)unused;
    // The live upgrade is staged on an established boot. Pre-arm only on a
    // cold service start, before the first composition when timing permits.
    if (GetTickCount64() >= 180000) return 0;
    if (InterlockedCompareExchange(&g_etw_busy, 1, 0)) return 0;
    InterlockedExchange(&g_early_trace_state, 1);
    wchar_t path[MAX_PATH];
    HANDLE root = qa_dump_program_data(path), directory = INVALID_HANDLE_VALUE;
    DWORD result = root != INVALID_HANDLE_VALUE ? qa_get_dump_directory(path, FALSE, FALSE, &directory)
                                                : ERROR_PATH_NOT_FOUND;
    if (result == ERROR_SUCCESS) {
        result = qa_record_gpu_etw(INVALID_SOCKET, path, TRUE);
        CloseHandle(directory);
    }
    if (root != INVALID_HANDLE_VALUE) CloseHandle(root);
    InterlockedExchange(&g_early_trace_result, result);
    InterlockedExchange(&g_early_trace_state, result == ERROR_SUCCESS ? 2 : 3);
    InterlockedExchange(&g_etw_busy, 0);
    return 0;
}

static DWORD WINAPI qa_disable_idle_worker(LPVOID unused)
{
    (void)unused;
    wchar_t exe[MAX_PATH], command[MAX_PATH + 96];
    static const wchar_t suffix[] = L"\\powercfg.exe";
    UINT length = GetSystemDirectoryW(exe, ARRAYSIZE(exe));
    DWORD monitor = ERROR_BAD_PATHNAME, standby = ERROR_BAD_PATHNAME;
    if (length && length + ARRAYSIZE(suffix) <= ARRAYSIZE(exe)) {
        memcpy(exe + length, suffix, sizeof(suffix));
        swprintf(command, ARRAYSIZE(command), L"\"%ls\" -change -monitor-timeout-ac 0", exe);
        monitor = qa_run_local_process(exe, command, 10000);
        swprintf(command, ARRAYSIZE(command), L"\"%ls\" -change -standby-timeout-ac 0", exe);
        standby = qa_run_local_process(exe, command, 10000);
    }
    InterlockedExchange(&g_power_monitor_result, monitor);
    InterlockedExchange(&g_power_standby_result, standby);
    InterlockedExchange(&g_power_done, 1);
    return 0;
}

static int trace_clock(SOCKET peer, ULONGLONG deadline)
{
    LARGE_INTEGER qpc, frequency;
    FILETIME time;
    if (!QueryPerformanceFrequency(&frequency) || !QueryPerformanceCounter(&qpc))
        return 0;
    GetSystemTimePreciseAsFileTime(&time);
    uint64_t filetime = ((uint64_t)time.dwHighDateTime << 32) | time.dwLowDateTime;
    char fields[128];
    int length = snprintf(fields, sizeof(fields), "%llu %llu %llu %llu",
                          (unsigned long long)qpc.QuadPart, (unsigned long long)frequency.QuadPart,
                          (unsigned long long)GetTickCount64(), (unsigned long long)filetime);
    return length > 0 && length < (int)sizeof(fields) &&
           trace_record(peer, "CLOCK", fields, length, deadline);
}

static const wchar_t gpu_crash_origin_query[] =
    L"*[System[Provider[@Name='Application Error'] and EventID=1000]] and "
    L"*[EventData[Data[@Name='AppName']='dwm.exe' or Data[@Name='AppName']='LogonUI.exe' "
    L"or Data[@Name='AppName']='logonui.exe']]";

static int trace_crash_origins(SOCKET peer, EVT_HANDLE subscription, ULONGLONG deadline)
{
    for (unsigned i = 0; i < 8; ++i) {
        EVT_HANDLE event = NULL;
        DWORD count;
        if (!EvtNext(subscription, 1, &event, 0, 0, &count)) {
            const DWORD error = GetLastError();
            return error == ERROR_NO_MORE_ITEMS || error == ERROR_TIMEOUT ||
                   trace_record(peer, "CRASH_DROP", "", 0, deadline);
        }
        wchar_t xml[2048];
        DWORD used, properties;
        char utf8[4096];
        int bytes = 0;
        if (EvtRender(NULL, event, EvtRenderEventXml, sizeof(xml), xml, &used, &properties))
            bytes = WideCharToMultiByte(CP_UTF8, 0, xml, -1, utf8, sizeof(utf8), NULL, NULL);
        EvtClose(event);
        if (bytes > 0) {
            if (!trace_record(peer, "CRASH", utf8, bytes - 1, deadline)) return 0;
        } else if (!trace_record(peer, "CRASH_DROP", "", 0, deadline)) {
            return 0;
        }
    }
    return 1;
}

static int diag_gpu_trace(SOCKET peer)
{
    // Keep other diagnostic workers available for shutdown and recovery.
    if (InterlockedCompareExchange(&g_trace_busy, 1, 0)) return 0;
    const ULONGLONG end = GetTickCount64() + 30000;
    static const char hello[] = "UAVF_GPU_TRACE 1\n";
    int ok = diag_send(peer, hello, sizeof(hello) - 1, end);
    HANDLE file = INVALID_HANDLE_VALUE;
    HANDLE changes = CreateEventW(NULL, FALSE, FALSE, NULL);
    EVT_HANDLE crashes = changes ? EvtSubscribe(NULL, changes, L"Application", gpu_crash_origin_query,
                                               NULL, NULL, NULL, EvtSubscribeToFutureEvents) : NULL;
    if (ok && !crashes) ok = trace_record(peer, "CRASH_DROP", "", 0, end);
    ULONGLONG next_clock = 0;
    unsigned remaining = 2u * 1024u * 1024u;
    while (ok && remaining && GetTickCount64() < end && !InterlockedCompareExchange(&g_stop, 0, 0)) {
        const ULONGLONG now = GetTickCount64();
        const ULONGLONG send_deadline = min(end, now + 500);
        if (now >= next_clock) {
            ok = trace_clock(peer, send_deadline);
            if (ok && crashes) ok = trace_crash_origins(peer, crashes, send_deadline);
            next_clock = now + 1000;
            if (!ok) break;
            if (file == INVALID_HANDLE_VALUE) {
                file = diag_open_umd_log();
                if (file != INVALID_HANDLE_VALUE) {
                    LARGE_INTEGER size, start;
                    if (!GetFileSizeEx(file, &size)) { ok = 0; break; }
                    start.QuadPart = size.QuadPart > DIAG_LOG_LIMIT ? size.QuadPart - DIAG_LOG_LIMIT : 0;
                    if (!SetFilePointerEx(file, start, NULL, FILE_BEGIN)) { ok = 0; break; }
                    char offset[32];
                    int length = snprintf(offset, sizeof(offset), "%llu", (unsigned long long)start.QuadPart);
                    if (length <= 0 || length >= (int)sizeof(offset) ||
                            !trace_record(peer, "UMD_OFFSET", offset, length, send_deadline)) {
                        ok = 0;
                        break;
                    }
                }
            }
        }
        DWORD bytes = 0;
        if (file != INVALID_HANDLE_VALUE) {
            char data[4096];
            DWORD wanted = min(remaining, (unsigned)sizeof(data));
            ok = ReadFile(file, data, wanted, &bytes, NULL);
            if (ok && bytes) {
                ok = trace_record(peer, "UMD", data, (int)bytes, send_deadline);
                remaining -= bytes;
            }
        }
        if (!bytes && ok) Sleep(150);
    }
    if (file != INVALID_HANDLE_VALUE) CloseHandle(file);
    if (crashes) EvtClose(crashes);
    if (changes) CloseHandle(changes);
    if (ok && !InterlockedCompareExchange(&g_stop, 0, 0))
        ok = trace_record(peer, "END", "", 0, GetTickCount64() + 500);
    InterlockedExchange(&g_trace_busy, 0);
    return ok;
}

static int diag_crashes(SOCKET peer, ULONGLONG deadline)
{
    const wchar_t filter[] = L"*[System[(EventID=1000 or EventID=1001)]] and "
        L"*[EventData[Data='dwm.exe' or Data='LogonUI.exe' or Data='logonui.exe']]";
    EVT_HANDLE query = EvtQuery(NULL, L"Application", filter, EvtQueryChannelPath | EvtQueryReverseDirection);
    if (!query) return 0;
    int ok = 1;
    for (unsigned i = 0; i < 12 && ok && GetTickCount64() < deadline; ++i) {
        EVT_HANDLE event = NULL;
        DWORD count;
        if (!EvtNext(query, 1, &event, 200, 0, &count)) {
            ok = GetLastError() == ERROR_NO_MORE_ITEMS;
            break;
        }
        wchar_t xml[4096];
        DWORD used, properties;
        if (EvtRender(NULL, event, EvtRenderEventXml, sizeof(xml), xml, &used, &properties)) {
            char utf8[sizeof(xml) * 2];
            int bytes = WideCharToMultiByte(CP_UTF8, 0, xml, -1, utf8, sizeof(utf8), NULL, NULL);
            ok = bytes > 0 && diag_send(peer, utf8, bytes - 1, deadline) &&
                 diag_send(peer, "\n", 1, deadline);
        } else if (GetLastError() == ERROR_INSUFFICIENT_BUFFER) {
            static const char skipped[] = "Event XML exceeds limit\n";
            ok = diag_send(peer, skipped, sizeof(skipped) - 1, deadline);
        } else {
            ok = 0;
        }
        EvtClose(event);
    }
    EvtClose(query);
    return ok;
}

static const BYTE qa_signer_sha256[] = {
        0x36, 0x3b, 0x81, 0x91, 0x1e, 0xe8, 0xaa, 0x40,
        0xff, 0x24, 0xf5, 0x83, 0x7b, 0xa9, 0x57, 0x00,
        0xef, 0x64, 0x0a, 0x3f, 0xa9, 0xc0, 0x0e, 0xc6,
        0x60, 0xa9, 0x25, 0x23, 0xc2, 0x74, 0xec, 0x34,
};

#include "uavf-qa-driver-install.h"
#include "uavf-qa-primary-display.h"

static int qa_catalog_trusted(const wchar_t *catalog)
{
    WINTRUST_FILE_INFO file = { .cbStruct = sizeof(file), .pcwszFilePath = catalog };
    WINTRUST_DATA trust = {
        .cbStruct = sizeof(trust),
        .dwUIChoice = WTD_UI_NONE,
        .dwUnionChoice = WTD_CHOICE_FILE,
        .pFile = &file,
        .dwStateAction = WTD_STATEACTION_VERIFY,
        .dwProvFlags = WTD_CACHE_ONLY_URL_RETRIEVAL,
    };
    GUID policy = WINTRUST_ACTION_GENERIC_VERIFY_V2;
    int trusted = 0;
    if (WinVerifyTrust(INVALID_HANDLE_VALUE, &policy, &trust) == ERROR_SUCCESS) {
        CRYPT_PROVIDER_DATA *provider = WTHelperProvDataFromStateData(trust.hWVTStateData);
        CRYPT_PROVIDER_SGNR *signer = provider ? WTHelperGetProvSignerFromChain(provider, 0, FALSE, 0) : NULL;
        CRYPT_PROVIDER_CERT *certificate = signer ? WTHelperGetProvCertFromChain(signer, 0) : NULL;
        BYTE digest[sizeof(qa_signer_sha256)];
        DWORD length = sizeof(digest);
        trusted = certificate && CertGetCertificateContextProperty(certificate->pCert, CERT_SHA256_HASH_PROP_ID,
                                                                   digest, &length) &&
                  length == sizeof(digest) && !memcmp(digest, qa_signer_sha256, sizeof(digest));
    }
    trust.dwStateAction = WTD_STATEACTION_CLOSE;
    WinVerifyTrust(INVALID_HANDLE_VALUE, &policy, &trust);
    return trusted;
}

static DWORD qa_find_driver_media(wchar_t root[4])
{
    wchar_t source = 0;
    DWORD drives = GetLogicalDrives();
    for (unsigned index = 2; index < 26; ++index) {
        if (!(drives & (1u << index))) continue;
        root[0] = L'A' + index;
        wchar_t volume[32], fs[16];
        if (!GetVolumeInformationW(root, volume, 32, NULL, NULL, NULL, fs, 16) ||
            _wcsicmp(volume, L"UAVFGPU") || _wcsicmp(fs, L"FAT32")) continue;
        if (source) return ERROR_DUP_NAME;
        source = root[0];
    }
    if (!source) return ERROR_NOT_FOUND;

    wchar_t inf[] = L"C:\\uavfgpu.inf";
    inf[0] = source;
    wchar_t declared_catalog[32];
    GetPrivateProfileStringW(L"Version", L"CatalogFile", L"", declared_catalog, 32, inf);
    if (_wcsicmp(declared_catalog, L"uavfgpu.cat")) return ERROR_INVALID_DATA;
    wchar_t pattern[] = L"C:\\*";
    pattern[0] = root[0] = source;
    WIN32_FIND_DATAW entry;
    HANDLE listing = FindFirstFileW(pattern, &entry);
    if (listing == INVALID_HANDLE_VALUE) return GetLastError();
    DWORD result = ERROR_SUCCESS;
    do {
        if (!wcscmp(entry.cFileName, L".") || !wcscmp(entry.cFileName, L"..")) continue;
        const wchar_t *extension = wcsrchr(entry.cFileName, L'.');
        if ((entry.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT)) ||
            (extension && !_wcsicmp(extension, L".inf") && _wcsicmp(entry.cFileName, L"uavfgpu.inf"))) {
            result = ERROR_INVALID_DATA;
            break;
        }
    } while (FindNextFileW(listing, &entry));
    if (result == ERROR_SUCCESS && GetLastError() != ERROR_NO_MORE_FILES) result = GetLastError();
    FindClose(listing);
    return result;
}

static DWORD qa_driver_media(wchar_t root[4])
{
    DWORD result = qa_find_driver_media(root);
    if (result != ERROR_SUCCESS) return result;
    wchar_t catalog[] = L"C:\\uavfgpu.cat";
    catalog[0] = root[0];
    return qa_catalog_trusted(catalog) ? ERROR_SUCCESS : ERROR_INVALID_IMAGE_HASH;
}

static DWORD qa_install_driver(BOOL *reboot)
{
    wchar_t root[] = L"C:\\";
    DWORD result = qa_driver_media(root);
    if (result != ERROR_SUCCESS) return result;

    /* Do not unbind a live graphics miniport. Windows selects the staged
     * driver at the next boot, and STATUS reports the active binding. */
    HMODULE newdev = LoadLibraryExW(L"newdev.dll", NULL, LOAD_LIBRARY_SEARCH_SYSTEM32);
    if (!newdev) return GetLastError();
    typedef BOOL (WINAPI *InstallDriver)(HWND, LPCWSTR, DWORD, PBOOL);
    InstallDriver install = (InstallDriver)(void *)GetProcAddress(newdev, "DiInstallDriverW");
    if (!install) result = GetLastError();
    else if (!install(NULL, root, DIIRFLAG_INSTALL_AS_SET, reboot)) result = GetLastError();
    FreeLibrary(newdev);
    return result;
}

static DWORD qa_check_ntfs_read_only(wchar_t drive)
{
    wchar_t exe[MAX_PATH], command[MAX_PATH + 24];
    UINT length = GetSystemDirectoryW(exe, ARRAYSIZE(exe));
    static const wchar_t suffix[] = L"\\chkdsk.exe";
    if (!length || length + ARRAYSIZE(suffix) > ARRAYSIZE(exe)) return ERROR_BAD_PATHNAME;
    memcpy(exe + length, suffix, sizeof(suffix));
    if (swprintf(command, ARRAYSIZE(command), L"\"%ls\" %lc:", exe, drive) < 0) return ERROR_BAD_PATHNAME;
    STARTUPINFOW startup = { .cb = sizeof(startup) };
    PROCESS_INFORMATION process = {0};
    if (!CreateProcessW(exe, command, NULL, NULL, FALSE, CREATE_NO_WINDOW, NULL, NULL, &startup, &process))
        return GetLastError();
    CloseHandle(process.hThread);
    DWORD wait = WaitForSingleObject(process.hProcess, 120000), exit_code = 0;
    DWORD result = wait == WAIT_OBJECT_0 ? ERROR_SUCCESS : wait == WAIT_TIMEOUT ? ERROR_TIMEOUT : GetLastError();
    if (result == ERROR_SUCCESS && !GetExitCodeProcess(process.hProcess, &exit_code)) result = GetLastError();
    CloseHandle(process.hProcess);
    log_msg("WinPE read-only chkdsk win32=%lu result=%lu", result, exit_code);
    return result != ERROR_SUCCESS ? result : exit_code ? ERROR_DISK_CORRUPT : ERROR_SUCCESS;
}

static DWORD qa_find_offline_target(wchar_t *drive)
{
    wchar_t target[] = L"C:\\", found = 0;
    DWORD drives = GetLogicalDrives();
    for (unsigned index = 2; index < 26; ++index) {
        target[0] = L'A' + index;
        if (target[0] == L'X' || !(drives & (1u << index))) continue;
        wchar_t label[32], fs[16];
        if (!GetVolumeInformationW(target, label, 32, NULL, NULL, NULL, fs, 16) ||
            _wcsicmp(label, L"UAVFWindows") || _wcsicmp(fs, L"NTFS")) continue;
        wchar_t system[] = L"C:\\Windows\\System32\\Config\\SYSTEM";
        system[0] = target[0];
        DWORD attributes = GetFileAttributesW(system);
        if (attributes == INVALID_FILE_ATTRIBUTES ||
            attributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT)) continue;
        if (found) return ERROR_DUP_NAME;
        found = target[0];
    }
    if (!found) return ERROR_NOT_FOUND;

    wchar_t volume[] = L"\\\\.\\C:";
    volume[4] = found;
    HANDLE disk = CreateFileW(volume, GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE, NULL, OPEN_EXISTING, 0, NULL);
    if (disk == INVALID_HANDLE_VALUE) return GetLastError();
    DWORD dirty = 0, returned = 0;
    BOOL known = DeviceIoControl(disk, FSCTL_IS_VOLUME_DIRTY, NULL, 0, &dirty, sizeof(dirty), &returned, NULL);
    DWORD check = known ? ERROR_SUCCESS : GetLastError();
    CloseHandle(disk);
    if (check == ERROR_INVALID_FUNCTION || check == ERROR_NOT_SUPPORTED || check == ERROR_INVALID_PARAMETER) {
        log_msg("WinPE NTFS dirty query unavailable win32=%lu", check);
        check = qa_check_ntfs_read_only(found);
        if (check != ERROR_SUCCESS) return check;
    } else {
        if (check != ERROR_SUCCESS) return check;
        if (returned != sizeof(dirty) || dirty & VOLUME_IS_DIRTY) return ERROR_DIR_NOT_EMPTY;
    }
    *drive = found;
    return ERROR_SUCCESS;
}

static DWORD qa_service_offline_driver(const wchar_t source[4], DWORD timeout)
{
    wchar_t found = 0;
    DWORD result = qa_find_offline_target(&found);
    if (result != ERROR_SUCCESS) {
        log_msg("offline target check failed win32=%lu", result);
        return result;
    }

    wchar_t dism[MAX_PATH], command[MAX_PATH + 128];
    UINT length = GetSystemDirectoryW(dism, MAX_PATH);
    static const wchar_t suffix[] = L"\\dism.exe";
    if (!length || length + ARRAYSIZE(suffix) > MAX_PATH) return ERROR_BAD_PATHNAME;
    memcpy(dism + length, suffix, sizeof(suffix));
    if (swprintf(command, ARRAYSIZE(command),
                 L"\"%ls\" /English /Image:%lc:\\ /Add-Driver /Driver:%lc:\\uavfgpu.inf",
                 dism, found, source[0]) < 0) return ERROR_BAD_PATHNAME;

    STARTUPINFOW startup = { .cb = sizeof(startup) };
    PROCESS_INFORMATION process = {0};
    BOOL capture = timeout == INFINITE && GetFileType(GetStdHandle(STD_ERROR_HANDLE)) == FILE_TYPE_DISK;
    if (capture) {
        startup.dwFlags = STARTF_USESTDHANDLES;
        startup.hStdInput = GetStdHandle(STD_INPUT_HANDLE);
        startup.hStdOutput = GetStdHandle(STD_OUTPUT_HANDLE);
        startup.hStdError = GetStdHandle(STD_ERROR_HANDLE);
    }
    if (!CreateProcessW(dism, command, NULL, NULL, capture, CREATE_NO_WINDOW, NULL, NULL, &startup, &process))
        return GetLastError();
    CloseHandle(process.hThread);
    DWORD wait = WaitForSingleObject(process.hProcess, timeout);
    if (wait == WAIT_OBJECT_0) {
        if (!GetExitCodeProcess(process.hProcess, &result)) result = GetLastError();
    } else {
        result = wait == WAIT_TIMEOUT ? ERROR_TIMEOUT : GetLastError();
    }
    CloseHandle(process.hProcess);
    return result;
}

static DWORD qa_verify_recovery_catalog(wchar_t drive)
{
    wchar_t path[] = L"C:\\uavfgpu-test.cer";
    path[0] = drive;
    HANDLE file = CreateFileW(path, GENERIC_READ, FILE_SHARE_READ, NULL, OPEN_EXISTING, 0, NULL);
    if (file == INVALID_HANDLE_VALUE) return GetLastError();
    BYTE data[4096], digest[sizeof(qa_signer_sha256)];
    DWORD bytes = 0, hash_size = sizeof(digest);
    BOOL read = ReadFile(file, data, sizeof(data), &bytes, NULL);
    DWORD status = read ? ERROR_SUCCESS : GetLastError();
    CloseHandle(file);
    if (status != ERROR_SUCCESS) return status;
    if (!bytes || bytes == sizeof(data)) return ERROR_INVALID_DATA;
    if (!CryptHashCertificate2(BCRYPT_SHA256_ALGORITHM, 0, NULL, data, bytes, digest, &hash_size)) {
        status = GetLastError();
        log_msg("WinPE QA publisher hash failed win32=%lu", status);
        return status;
    }
    if (hash_size != sizeof(digest) || memcmp(digest, qa_signer_sha256, hash_size)) {
        log_msg("WinPE QA publisher pin mismatch");
        return ERROR_INVALID_IMAGE_HASH;
    }

    PCCERT_CONTEXT publisher = CertCreateCertificateContext(X509_ASN_ENCODING, data, bytes);
    if (!publisher) return GetLastError();
    HCRYPTMSG message = NULL;
    wchar_t catalog[] = L"C:\\uavfgpu.cat";
    catalog[0] = drive;
    const CMSG_CTRL_VERIFY_SIGNATURE_EX_PARA signer = {
        .cbSize = sizeof(signer),
        .dwSignerIndex = 0,
        .dwSignerType = CMSG_VERIFY_SIGNER_CERT,
        .pvSigner = (void *)publisher,
    };
    /* This check authorizes the exact QA signer without writing to a system
     * store. DISM still applies Windows driver-signature policy. */
    status = ERROR_INVALID_IMAGE_HASH;
    SYSTEMTIME now;
    GetSystemTime(&now);
    log_msg("WinPE UTC %04u-%02u-%02u; publisher date check=%ld",
            now.wYear, now.wMonth, now.wDay, CertVerifyTimeValidity(NULL, publisher->pCertInfo));
    if (CryptQueryObject(CERT_QUERY_OBJECT_FILE, catalog, CERT_QUERY_CONTENT_FLAG_PKCS7_SIGNED,
                         CERT_QUERY_FORMAT_FLAG_BINARY, 0, NULL, NULL, NULL, NULL, &message, NULL)) {
        if (CryptMsgControl(message, 0, CMSG_CTRL_VERIFY_SIGNATURE_EX, &signer)) status = ERROR_SUCCESS;
        else status = GetLastError();
        CryptMsgClose(message);
    } else {
        status = GetLastError();
        log_msg("WinPE QA catalog parse failed win32=%lu", status);
    }
    CertFreeCertificateContext(publisher);
    return status;
}

typedef enum {
    QA_STAGE_DRIVER, QA_ACTIVATE_DRIVER, QA_ROLLBACK_DRIVER,
    QA_REENUMERATE_DRIVER, QA_STAGE_FRAME_AUDIT, QA_RESTORE_FRAME_AUDIT,
    QA_REENUMERATE_SIGNED_DRIVER
} QaRecoveryAction;

static DWORD qa_validate_recovery_approval(wchar_t source[4], QaRecoveryAction *action)
{
    /* This opt-in exists only on PC-prepared, read-only QA staging media. */
    static const char stage[] = "UAVF-QA-STAGE 1.3.0.11\n";
    static const char activate[] = "UAVF-QA-ACTIVATE 1.3.0.11\n";
    static const char rollback[] = "UAVF-QA-ROLLBACK 1.3.0.10\n";
    static const char reenumerate[] = "UAVF-QA-REENUMERATE 1.3.0.12\n";
    static const char frame_audit[] = "UAVF-QA-FRAME-AUDIT 1.3.0.13\n";
    static const char restore_audit[] = "UAVF-QA-RESTORE-ENCODER 1.3.0.13\n";
    static const char signed_driver[] = "UAVF-QA-REENUMERATE-SIGNED\n";
    wchar_t found = 0;
    DWORD drives = GetLogicalDrives();
    for (unsigned index = 2; index < 26; ++index) {
        if (!(drives & (1u << index))) continue;
        wchar_t root[] = L"C:\\";
        root[0] = L'A' + index;
        wchar_t label[32], fs[16];
        DWORD flags = 0;
        if (!GetVolumeInformationW(root, label, ARRAYSIZE(label), NULL, NULL, &flags, fs, ARRAYSIZE(fs)) ||
            _wcsicmp(label, L"UAVFGPU") || _wcsicmp(fs, L"FAT32")) continue;
        wchar_t marker[] = L"C:\\QA1311.OK";
        marker[0] = root[0];
        HANDLE file = CreateFileW(marker, GENERIC_READ, FILE_SHARE_READ, NULL, OPEN_EXISTING,
                                  FILE_FLAG_OPEN_REPARSE_POINT, NULL);
        QaRecoveryAction marker_action = QA_STAGE_DRIVER;
        if (file == INVALID_HANDLE_VALUE && GetLastError() == ERROR_FILE_NOT_FOUND) {
            wchar_t next_marker[] = L"C:\\QA1312.OK";
            next_marker[0] = root[0];
            file = CreateFileW(next_marker, GENERIC_READ, FILE_SHARE_READ, NULL, OPEN_EXISTING,
                               FILE_FLAG_OPEN_REPARSE_POINT, NULL);
            marker_action = QA_REENUMERATE_DRIVER;
        }
        if (file == INVALID_HANDLE_VALUE && GetLastError() == ERROR_FILE_NOT_FOUND) {
            wchar_t audit_marker[] = L"C:\\QA1313.OK";
            audit_marker[0] = root[0];
            file = CreateFileW(audit_marker, GENERIC_READ, FILE_SHARE_READ, NULL, OPEN_EXISTING,
                               FILE_FLAG_OPEN_REPARSE_POINT, NULL);
            marker_action = QA_STAGE_FRAME_AUDIT;
        }
        if (file == INVALID_HANDLE_VALUE && GetLastError() == ERROR_FILE_NOT_FOUND) {
            wchar_t signed_marker[] = L"C:\\QA-WDDM.OK";
            signed_marker[0] = root[0];
            file = CreateFileW(signed_marker, GENERIC_READ, FILE_SHARE_READ, NULL, OPEN_EXISTING,
                               FILE_FLAG_OPEN_REPARSE_POINT, NULL);
            marker_action = QA_REENUMERATE_SIGNED_DRIVER;
        }
        if (file == INVALID_HANDLE_VALUE) continue;
        char contents[sizeof(reenumerate) + sizeof(frame_audit)];
        DWORD length = 0;
        BOOL read = ReadFile(file, contents, sizeof(contents), &length, NULL);
        CloseHandle(file);
        if (!read || !(flags & FILE_READ_ONLY_VOLUME)) return ERROR_INVALID_DATA;
        if (marker_action == QA_REENUMERATE_SIGNED_DRIVER) {
            if (length != sizeof(signed_driver) - 1 || memcmp(contents, signed_driver, length)) return ERROR_INVALID_DATA;
            *action = marker_action;
        } else if (marker_action == QA_STAGE_FRAME_AUDIT) {
            if (length == sizeof(frame_audit) - 1 && !memcmp(contents, frame_audit, length))
                *action = marker_action;
            else if (length == sizeof(restore_audit) - 1 && !memcmp(contents, restore_audit, length))
                *action = QA_RESTORE_FRAME_AUDIT;
            else return ERROR_INVALID_DATA;
        } else if (marker_action == QA_REENUMERATE_DRIVER) {
            if (length != sizeof(reenumerate) - 1 || memcmp(contents, reenumerate, length)) return ERROR_INVALID_DATA;
            *action = QA_REENUMERATE_DRIVER;
        } else if (length == sizeof(stage) - 1 && !memcmp(contents, stage, length)) *action = QA_STAGE_DRIVER;
        else if (length == sizeof(activate) - 1 && !memcmp(contents, activate, length)) *action = QA_ACTIVATE_DRIVER;
        else if (length == sizeof(rollback) - 1 && !memcmp(contents, rollback, length)) *action = QA_ROLLBACK_DRIVER;
        else return ERROR_INVALID_DATA;
        if (found) return ERROR_DUP_NAME;
        found = root[0];
    }
    if (!found) return ERROR_NO_MORE_ITEMS;

    wchar_t inf[] = L"C:\\uavfgpu.inf", version[64];
    inf[0] = found;
    GetPrivateProfileStringW(L"Version", L"DriverVer", L"", version, ARRAYSIZE(version), inf);
    const wchar_t *expected_version = (*action == QA_STAGE_FRAME_AUDIT || *action == QA_RESTORE_FRAME_AUDIT) ? L"12/07/2026,1.3.0.13" :
        *action == QA_REENUMERATE_DRIVER ? L"12/07/2026,1.3.0.12" :
        *action == QA_ROLLBACK_DRIVER ? L"12/07/2026,1.3.0.10" : L"12/07/2026,1.3.0.11";
    if (*action == QA_REENUMERATE_SIGNED_DRIVER) {
        wchar_t type[48], catalog[MAX_PATH], target[80];
        GetPrivateProfileStringW(L"Version", L"ClassGuid", L"", type, ARRAYSIZE(type), inf);
        GetPrivateProfileStringW(L"Version", L"CatalogFile", L"", catalog, ARRAYSIZE(catalog), inf);
        GetPrivateProfileStringW(L"UAVF.NTARM64.10.0...16299", L"%UavfGpu.DeviceDesc%", L"",
                                 target, ARRAYSIZE(target), inf);
        if (_wcsicmp(type, L"{4d36e968-e325-11ce-bfc1-08002be10318}") || _wcsicmp(catalog, L"uavfgpu.cat") ||
            _wcsicmp(target, L"UavfGpu_Inst, ACPI\\UAV0001"))
            return ERROR_INVALID_DATA;
        const wchar_t *revision = wcschr(version, L',');
        static const wchar_t abi[] = L",1.3.0.";
        if (!revision || wcsncmp(revision, abi, ARRAYSIZE(abi) - 1)) return ERROR_INVALID_DATA;
        revision += ARRAYSIZE(abi) - 1;
        size_t digits = wcsspn(revision, L"0123456789");
        if (!digits || digits > 5 || revision[digits]) return ERROR_INVALID_DATA;
        unsigned long number = wcstoul(revision, NULL, 10);
        if (number < 14 || number > 65535) return ERROR_INVALID_DATA;
    } else if (wcscmp(version, expected_version)) {
        return ERROR_INVALID_DATA;
    }
    DWORD result = qa_find_driver_media(source);
    if (result != ERROR_SUCCESS) return result;
    if (source[0] != found) return ERROR_INVALID_DATA;
    result = qa_verify_recovery_catalog(found);
    log_msg("WinPE QA catalog signature win32=%lu", result);
    return result;
}

static DWORD qa_read_pinned_encoder(const wchar_t *path, BYTE *data, DWORD size, const BYTE expected[32])
{
    HANDLE file = CreateFileW(path, GENERIC_READ, FILE_SHARE_READ, NULL, OPEN_EXISTING,
                              FILE_FLAG_OPEN_REPARSE_POINT, NULL);
    if (file == INVALID_HANDLE_VALUE) return GetLastError();
    BY_HANDLE_FILE_INFORMATION info;
    DWORD result = ERROR_INVALID_DATA, received = 0;
    BYTE digest[32];
    DWORD digest_size = sizeof(digest);
    if (GetFileType(file) == FILE_TYPE_DISK && GetFileInformationByHandle(file, &info) &&
        !(info.dwFileAttributes & (FILE_ATTRIBUTE_REPARSE_POINT | FILE_ATTRIBUTE_DIRECTORY)) &&
        !info.nFileSizeHigh && info.nFileSizeLow == size &&
        ReadFile(file, data, size, &received, NULL) && received == size &&
        CryptHashCertificate2(BCRYPT_SHA256_ALGORITHM, 0, NULL, data, size, digest, &digest_size) &&
        digest_size == sizeof(digest) && !memcmp(digest, expected, sizeof(digest)))
        result = ERROR_SUCCESS;
    CloseHandle(file);
    return result;
}

static DWORD qa_update_frame_audit(wchar_t media, BOOL restore)
{
    static const BYTE original_hash[32] = {
        0x9e,0xc8,0x01,0x8f,0xe3,0xbe,0xc5,0xea,0x04,0x38,0x2f,0x99,0xd3,0xad,0x59,0xd9,
        0xaf,0x3f,0x69,0xd5,0x2b,0x74,0xbc,0x0b,0x75,0xb5,0x3b,0x8f,0xd5,0x80,0x4c,0xa1
    };
    static const BYTE initial_audit_hash[32] = {
        0xb1,0xdb,0x61,0x73,0xd3,0xca,0xd6,0xfe,0x42,0x82,0xc4,0x4d,0xf0,0x70,0x7d,0xa3,
        0x99,0x14,0x84,0xce,0xd5,0x4c,0x8a,0x83,0x48,0xda,0xd1,0xe3,0xf5,0x59,0x10,0x1a
    };
    static const BYTE audit_hash[32] = {
        0xba,0xe4,0x7d,0x32,0x1e,0xef,0xa2,0x7e,0x40,0xe3,0x57,0x69,0xbb,0x91,0xd9,0xb3,
        0x32,0x68,0x02,0xa1,0xef,0xec,0x99,0x8d,0x9d,0x1e,0x7c,0xac,0xf9,0x35,0xa5,0x34
    };
    enum { original_size = 79872, initial_audit_size = 54784, audit_size = 28672 };
    wchar_t drive = 0;
    DWORD result = qa_find_offline_target(&drive);
    if (result != ERROR_SUCCESS) return result;
    wchar_t source[] = L"C:\\uavf-frame-audit.exe";
    wchar_t target[] = L"C:\\Windows\\System32\\winpe-encode.exe";
    wchar_t backup[] = L"C:\\Windows\\System32\\winpe-encode-uavf-pre-audit.bak";
    wchar_t temporary[] = L"C:\\Windows\\System32\\winpe-encode-uavf-audit.tmp";
    source[0] = media;
    target[0] = backup[0] = temporary[0] = drive;
    BOOL have_backup = GetFileAttributesW(backup) != INVALID_FILE_ATTRIBUTES;
    if (restore && !have_backup) return ERROR_FILE_NOT_FOUND;
    BYTE *bytes = malloc(original_size);
    if (!bytes) return ERROR_OUTOFMEMORY;
    result = qa_read_pinned_encoder(have_backup ? backup : target, bytes, original_size, original_hash);
    if (result == ERROR_SUCCESS && have_backup) {
        result = qa_read_pinned_encoder(target, bytes, original_size, original_hash);
        if (result != ERROR_SUCCESS)
            result = qa_read_pinned_encoder(target, bytes, initial_audit_size, initial_audit_hash);
        if (result != ERROR_SUCCESS)
            result = qa_read_pinned_encoder(target, bytes, audit_size, audit_hash);
    }
    const DWORD size = restore ? original_size : audit_size;
    if (result == ERROR_SUCCESS)
        result = qa_read_pinned_encoder(restore ? backup : source, bytes, size, restore ? original_hash : audit_hash);
    if (result == ERROR_SUCCESS) {
        HANDLE file = CreateFileW(temporary, GENERIC_WRITE, 0, NULL, CREATE_NEW, FILE_ATTRIBUTE_NORMAL, NULL);
        if (file == INVALID_HANDLE_VALUE) result = GetLastError();
        else {
            DWORD written = 0;
            if (!WriteFile(file, bytes, size, &written, NULL) || written != size || !FlushFileBuffers(file))
                result = ERROR_WRITE_FAULT;
            CloseHandle(file);
            // Keep a bit-exact backup before atomically replacing the owned QA encoder.
            if (result == ERROR_SUCCESS && !have_backup && !CopyFileW(target, backup, TRUE)) result = GetLastError();
            if (result == ERROR_SUCCESS && !MoveFileExW(temporary, target, MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH))
                result = GetLastError();
            if (result != ERROR_SUCCESS) DeleteFileW(temporary);
        }
    }
    free(bytes);
    return result;
}

static const wchar_t *qa_path_filename(const wchar_t *path)
{
    if (!path) return L"";
    const wchar_t *last = wcsrchr(path, L'\\');
    return last ? last + 1 : path;
}

static int qa_is_exact_wddm_package(const DismDriverPackage *package)
{
    const wchar_t *published = package->PublishedName;
    if (package->InBox || package->BootCritical || !published || _wcsnicmp(published, L"oem", 3) ||
        _wcsicmp(qa_path_filename(package->OriginalFileName), L"uavfgpu.inf") ||
        _wcsicmp(qa_path_filename(package->CatalogFile), L"uavfgpu.cat") ||
        !package->ClassGuid || _wcsicmp(package->ClassGuid, L"{4d36e968-e325-11ce-bfc1-08002be10318}") ||
        package->MajorVersion != 1 || package->MinorVersion != 3 || package->Build != 0) return 0;
    const wchar_t *suffix = published + 3;
    size_t digits = wcsspn(suffix, L"0123456789");
    return digits && !_wcsicmp(suffix + digits, L".inf");
}

static HRESULT qa_remove_other_wddm_package(QaRecoveryAction action)
{
    wchar_t drive = 0;
    DWORD checked = qa_find_offline_target(&drive);
    if (checked != ERROR_SUCCESS) return HRESULT_FROM_WIN32(checked);
    HMODULE module = LoadLibraryExW(L"DismApi.dll", NULL, LOAD_LIBRARY_SEARCH_SYSTEM32);
    if (!module) return HRESULT_FROM_WIN32(GetLastError());
    __typeof__(&DismInitialize) initialize = (void *)GetProcAddress(module, "DismInitialize");
    __typeof__(&DismOpenSession) open = (void *)GetProcAddress(module, "DismOpenSession");
    __typeof__(&DismGetDrivers) list = (void *)GetProcAddress(module, "DismGetDrivers");
    __typeof__(&DismRemoveDriver) remove = (void *)GetProcAddress(module, "DismRemoveDriver");
    __typeof__(&DismDelete) release = (void *)GetProcAddress(module, "DismDelete");
    __typeof__(&DismCloseSession) close = (void *)GetProcAddress(module, "DismCloseSession");
    __typeof__(&DismShutdown) shutdown_dism = (void *)GetProcAddress(module, "DismShutdown");
    HRESULT result = HRESULT_FROM_WIN32(ERROR_PROC_NOT_FOUND);
    if (!initialize || !open || !list || !remove || !release || !close || !shutdown_dism) goto done;
    result = initialize(DismLogErrorsWarningsInfo, NULL, NULL);
    if (FAILED(result)) goto done;
    wchar_t image[] = L"C:\\";
    image[0] = drive;
    DismSession session = 0;
    result = open(image, NULL, NULL, &session);
    if (SUCCEEDED(result)) {
        DismDriverPackage *packages = NULL;
        UINT count = 0;
        result = list(session, FALSE, &packages, &count);
        if (SUCCEEDED(result)) {
            UINT desired = action == QA_ACTIVATE_DRIVER ? 11 : 10;
            UINT retired = action == QA_ACTIVATE_DRIVER ? 10 : 11;
            UINT desired_count = 0, retired_count = 0;
            const wchar_t *retire = NULL;
            for (UINT index = 0; index < count; ++index) {
                const DismDriverPackage *package = &packages[index];
                if (!qa_is_exact_wddm_package(package)) continue;
                log_msg("offline WDDM inventory: %ls revision=%u signature=%d",
                        package->PublishedName, package->Revision, package->DriverSignature);
                if (package->Revision == desired && package->DriverSignature == DismDriverSignatureSigned)
                    ++desired_count;
                if (package->Revision == retired) {
                    retire = package->PublishedName;
                    ++retired_count;
                }
            }
            if (desired_count != 1 || retired_count > 1) result = HRESULT_FROM_WIN32(ERROR_INVALID_DATA);
            else if (retired_count == 1) {
                log_msg("retiring verified non-boot-critical QA WDDM package %ls", retire);
                result = remove(session, retire);
            }
        }
        if (packages) release(packages);
        HRESULT closed = close(session);
        if (SUCCEEDED(result) && FAILED(closed)) result = closed;
    }
    HRESULT stopped = shutdown_dism();
    if (SUCCEEDED(result) && FAILED(stopped)) result = stopped;
done:
    FreeLibrary(module);
    return result;
}

static DWORD qa_mark_wddm_for_reinstall(HKEY hive)
{
    DWORD control = 0, length = sizeof(control);
    LSTATUS status = RegGetValueW(hive, L"Select", L"Default", RRF_RT_REG_DWORD, NULL, &control, &length);
    if (status != ERROR_SUCCESS) return status;
    if (!control || control > 999) return ERROR_INVALID_DATA;
    wchar_t path[96];
    swprintf(path, ARRAYSIZE(path), L"ControlSet%03lu\\Enum\\ACPI\\UAV0001\\0", control);
    HKEY device;
    status = RegOpenKeyExW(hive, path, 0, KEY_QUERY_VALUE | KEY_SET_VALUE, &device);
    if (status != ERROR_SUCCESS) return status;

    wchar_t service[32], ids[256];
    length = sizeof(service);
    status = RegGetValueW(device, NULL, L"Service", RRF_RT_REG_SZ, NULL, service, &length);
    if (status == ERROR_SUCCESS && _wcsicmp(service, L"uavfgpu")) status = ERROR_INVALID_DATA;
    if (status == ERROR_SUCCESS) {
        length = sizeof(ids);
        status = RegGetValueW(device, NULL, L"HardwareID", RRF_RT_REG_MULTI_SZ, NULL, ids, &length);
        if (status == ERROR_SUCCESS) {
            const wchar_t *id = ids;
            while (*id && _wcsicmp(id, L"ACPI\\UAV0001")) id += wcslen(id) + 1;
            if (!*id) status = ERROR_INVALID_DATA;
        }
    }
    if (status == ERROR_SUCCESS) {
        DWORD flags = 0;
        length = sizeof(flags);
        status = RegGetValueW(device, NULL, L"ConfigFlags", RRF_RT_REG_DWORD, NULL, &flags, &length);
        if (status == ERROR_SUCCESS) {
            DWORD next = flags | CONFIGFLAG_REINSTALL;
            status = RegSetValueExW(device, L"ConfigFlags", 0, REG_DWORD, (BYTE *)&next, sizeof(next));
            if (status == ERROR_SUCCESS) status = RegFlushKey(device);
            log_msg("offline ACPI UAV0001 ConfigFlags: 0x%08lx -> 0x%08lx result=%ld", flags, next, status);
        }
    }
    RegCloseKey(device);
    return status;
}

static DWORD qa_request_offline_wddm_reinstall(void)
{
    wchar_t drive = 0;
    DWORD status = qa_find_offline_target(&drive);
    if (status != ERROR_SUCCESS) return status;
    wchar_t path[] = L"C:\\Windows\\System32\\Config\\SYSTEM";
    path[0] = drive;
    static const wchar_t mount[] = L"UAVFQaOfflineSystem";
    HKEY hive = NULL;
    status = RegOpenKeyExW(HKEY_LOCAL_MACHINE, mount, 0, KEY_QUERY_VALUE, &hive);
    if (status == ERROR_SUCCESS) {
        RegCloseKey(hive);
        return ERROR_ALREADY_EXISTS;
    }
    if (status != ERROR_FILE_NOT_FOUND) return status;
    HANDLE token;
    if (!OpenProcessToken(GetCurrentProcess(), TOKEN_ADJUST_PRIVILEGES | TOKEN_QUERY, &token)) return GetLastError();
    struct { DWORD count; LUID_AND_ATTRIBUTES privileges[2]; } requested = { .count = 2 }, previous;
    if (!LookupPrivilegeValueW(NULL, L"SeBackupPrivilege", &requested.privileges[0].Luid) ||
        !LookupPrivilegeValueW(NULL, L"SeRestorePrivilege", &requested.privileges[1].Luid)) {
        status = GetLastError();
        CloseHandle(token);
        return status;
    }
    for (unsigned index = 0; index < requested.count; ++index) requested.privileges[index].Attributes = SE_PRIVILEGE_ENABLED;
    DWORD returned = 0;
    SetLastError(ERROR_SUCCESS);
    BOOL adjusted = AdjustTokenPrivileges(token, FALSE, (PTOKEN_PRIVILEGES)&requested, sizeof(previous),
                                          (PTOKEN_PRIVILEGES)&previous, &returned);
    status = GetLastError();
    if (adjusted && status == ERROR_SUCCESS) {
        status = RegLoadKeyW(HKEY_LOCAL_MACHINE, mount, path);
        if (status == ERROR_SUCCESS) {
            status = RegOpenKeyExW(HKEY_LOCAL_MACHINE, mount, 0, KEY_READ | KEY_WRITE, &hive);
            if (status == ERROR_SUCCESS) {
                status = qa_mark_wddm_for_reinstall(hive);
                RegCloseKey(hive);
            }
            LSTATUS unloaded = RegUnLoadKeyW(HKEY_LOCAL_MACHINE, mount);
            if (status == ERROR_SUCCESS && unloaded != ERROR_SUCCESS) status = unloaded;
        }
    }
    if (adjusted && returned) AdjustTokenPrivileges(token, FALSE, (PTOKEN_PRIVILEGES)&previous, 0, NULL, NULL);
    CloseHandle(token);
    return status;
}

static int diag_install_driver(SOCKET peer)
{
    BOOL reboot = FALSE;
    DWORD result = ERROR_BUSY;
    if (!g_svc_handle && !g_recovery_mode) result = ERROR_ACCESS_DENIED;
    else if (InterlockedCompareExchange(&g_maintenance_busy, 1, 0) == 0) {
        if (g_recovery_mode) {
            wchar_t source[] = L"C:\\";
            result = qa_driver_media(source);
            if (result == ERROR_SUCCESS) result = qa_service_offline_driver(source, 85000);
        } else {
            result = qa_install_driver(&reboot);
        }
        /* A slow servicing process can still be active after the caller's
         * deadline. Do not let another request start a competing update. */
        if (result != ERROR_TIMEOUT) InterlockedExchange(&g_maintenance_busy, 0);
    }
    char message[96];
    const int staged = result == ERROR_SUCCESS || result == ERROR_SUCCESS_REBOOT_REQUIRED;
    int length = snprintf(message, sizeof(message), "STAGE_DRIVER win32=%lu reboot_required=%d\n",
                          result, staged || !!reboot);
    return length > 0 && length < (int)sizeof(message) &&
           diag_send(peer, message, length, GetTickCount64() + DIAG_DEADLINE_MS) &&
           staged;
}

static DWORD qa_shutdown(BOOL restart)
{
    if (!g_svc_handle && !(g_recovery_mode && restart)) return ERROR_ACCESS_DENIED;
    if (InterlockedCompareExchange(&g_maintenance_busy, 1, 0) != 0) return ERROR_BUSY;
    HANDLE token;
    DWORD result = ERROR_SUCCESS;
    if (!OpenProcessToken(GetCurrentProcess(), TOKEN_ADJUST_PRIVILEGES | TOKEN_QUERY, &token)) {
        result = GetLastError();
    } else {
        TOKEN_PRIVILEGES privilege = { .PrivilegeCount = 1 };
        if (!LookupPrivilegeValueW(NULL, L"SeShutdownPrivilege", &privilege.Privileges[0].Luid)) {
            result = GetLastError();
        } else {
            privilege.Privileges[0].Attributes = SE_PRIVILEGE_ENABLED;
            TOKEN_PRIVILEGES previous;
            DWORD size;
            if (!AdjustTokenPrivileges(token, FALSE, &privilege, sizeof(previous), &previous, &size) ||
                GetLastError() == ERROR_NOT_ALL_ASSIGNED) {
                result = GetLastError();
            } else {
                if (!InitiateSystemShutdownExW(NULL, L"U-AVF QA maintenance", 5, FALSE, restart,
                                               SHTDN_REASON_MAJOR_APPLICATION | SHTDN_REASON_FLAG_PLANNED))
                    result = GetLastError();
                AdjustTokenPrivileges(token, FALSE, &previous, 0, NULL, NULL);
            }
        }
        CloseHandle(token);
    }
    if (result != ERROR_SUCCESS) InterlockedExchange(&g_maintenance_busy, 0);
    return result;
}

static DWORD qa_service_state(SC_HANDLE manager, const wchar_t *name)
{
    SC_HANDLE service = OpenServiceW(manager, name, SERVICE_QUERY_STATUS);
    if (!service) return 0;
    SERVICE_STATUS status;
    BOOL queried = QueryServiceStatus(service, &status);
    CloseServiceHandle(service);
    return queried ? status.dwCurrentState : 0;
}

static void qa_driver_property(HDEVINFO devices, SP_DEVINFO_DATA *device,
                               const DEVPROPKEY *key, wchar_t value[64])
{
    DEVPROPTYPE type;
    if (!SetupDiGetDevicePropertyW(devices, device, key, &type, (PBYTE)value, 64 * sizeof(*value), NULL, 0) ||
        type != DEVPROP_TYPE_STRING) wcscpy(value, L"unavailable");
}

static int diag_status(SOCKET peer, ULONGLONG deadline)
{
    wchar_t version[64] = L"unavailable", inf[64] = L"unavailable";
    HDEVINFO devices = SetupDiGetClassDevsW(NULL, L"ACPI", NULL, DIGCF_PRESENT | DIGCF_ALLCLASSES);
    if (devices != INVALID_HANDLE_VALUE) {
        SP_DEVINFO_DATA device = { .cbSize = sizeof(device) };
        for (DWORD i = 0; SetupDiEnumDeviceInfo(devices, i, &device); ++i) {
            wchar_t instance[128];
            if (!SetupDiGetDeviceInstanceIdW(devices, &device, instance, 128, NULL) ||
                _wcsnicmp(instance, L"ACPI\\UAV0001\\", 13)) continue;
            qa_driver_property(devices, &device, &DEVPKEY_Device_DriverVersion, version);
            qa_driver_property(devices, &device, &DEVPKEY_Device_DriverInfPath, inf);
            break;
        }
        SetupDiDestroyDeviceInfoList(devices);
    }
    SC_HANDLE manager = OpenSCManagerW(NULL, NULL, SC_MANAGER_CONNECT);
    DWORD relay = manager ? qa_service_state(manager, L"UAVFMaliBridgeRelay") : 0;
    DWORD display = manager ? qa_service_state(manager, L"UAVFWindowsDisplay") : 0;
    if (manager) CloseServiceHandle(manager);
    ULONGLONG boot_guard=0;
    DWORD guard_size=sizeof(boot_guard), guard_type=0;
    const LSTATUS guard_status=RegGetValueW(HKEY_LOCAL_MACHINE,
            L"SYSTEM\\CurrentControlSet\\Services\\uavfgpu", L"VgpuBootGuard",
            RRF_RT_REG_DWORD | RRF_RT_REG_QWORD, &guard_type, &boot_guard, &guard_size);
    char message[384];
    int length = snprintf(message, sizeof(message),
                          "driver_version=%ls inf=%ls relay=%lu display=%lu\n"
                          "relay_diag_build=41 relay_pid=%lu VgpuBootGuard_status=%ld type=%lu value=0x%llx\n",
                          version, inf, relay, display, GetCurrentProcessId(),
                          guard_status, guard_type, (unsigned long long)boot_guard);
    if (length <= 0 || length >= (int)sizeof(message) || !diag_send(peer, message, length, deadline))
        return 0;
    if (g_qa_early_trace) {
        length = snprintf(message, sizeof(message),
            "early_etw_state=%ld result=%08lx start_uptime_ms=%llu end_uptime_ms=%llu current_uptime_ms=%llu\n"
            "qa_power_done=%ld monitor_error=%08lx standby_error=%08lx\n",
            InterlockedCompareExchange(&g_early_trace_state, 0, 0),
            (DWORD)InterlockedCompareExchange(&g_early_trace_result, 0, 0),
            (unsigned long long)InterlockedCompareExchange64(&g_early_trace_start, 0, 0),
            (unsigned long long)InterlockedCompareExchange64(&g_early_trace_end, 0, 0),
            (unsigned long long)GetTickCount64(),
            InterlockedCompareExchange(&g_power_done, 0, 0),
            (DWORD)InterlockedCompareExchange(&g_power_monitor_result, 0, 0),
            (DWORD)InterlockedCompareExchange(&g_power_standby_result, 0, 0));
        if (length <= 0 || length >= (int)sizeof(message) || !diag_send(peer, message, length, deadline))
            return 0;
    }
    return qa_primary_status(peer, deadline);
}

typedef struct {
    SOCKET source;
    SOCKET destination;
    char buffer[16384];
    int pending;
    int offset;
    int eof;
} QaSshDirection;

static int qa_ssh_pump(QaSshDirection *direction)
{
    if (direction->eof) return 0;
    if (!direction->pending) {
        int received = recv(direction->source, direction->buffer, sizeof(direction->buffer), 0);
        if (received < 0) return WSAGetLastError() == WSAEWOULDBLOCK ? 0 : -1;
        if (received == 0) {
            shutdown(direction->destination, SD_SEND);
            direction->eof = 1;
            return 1;
        }
        direction->pending = received;
    }
    int sent = send(direction->destination, direction->buffer + direction->offset, direction->pending, 0);
    if (sent < 0) return WSAGetLastError() == WSAEWOULDBLOCK ? 0 : -1;
    if (!sent) return -1;
    direction->pending -= sent;
    direction->offset = direction->pending ? direction->offset + sent : 0;
    return 1;
}

static void qa_ssh_forward(SOCKET peer)
{
    SOCKET server = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (server == INVALID_SOCKET) return;
    SOCKADDR_IN loopback = {0};
    loopback.sin_family = AF_INET;
    loopback.sin_port = htons(40222);
    loopback.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    if (connect(server, (const SOCKADDR *)&loopback, sizeof(loopback)) == 0 && !set_nonblocking(server, 1)) {
        QaSshDirection to_server = {.source = peer, .destination = server};
        QaSshDirection to_host = {.source = server, .destination = peer};
        ULONGLONG expires = GetTickCount64() + 2 * 60 * 60 * 1000ULL;
        ULONGLONG idle = GetTickCount64() + 10 * 60 * 1000ULL;
        while (!(to_server.eof && to_host.eof) && !InterlockedCompareExchange(&g_stop, 0, 0)) {
            ULONGLONG now = GetTickCount64();
            if (now >= expires || now >= idle) break;
            int sent = qa_ssh_pump(&to_server);
            int received = qa_ssh_pump(&to_host);
            if (sent < 0 || received < 0) break;
            if (sent || received) idle = now + 10 * 60 * 1000ULL;
            else Sleep(2);
        }
    }
    closesocket(server);
}

static DWORD WINAPI diag_client(LPVOID context)
{
    SOCKET peer = (SOCKET)(uintptr_t)context;
    set_nonblocking(peer, 1);
    ULONGLONG deadline = GetTickCount64() + DIAG_DEADLINE_MS;
    char line[32];
    size_t pos = 0;
    int complete = 0;
    while (pos + 1 < sizeof(line) && GetTickCount64() < deadline &&
            !InterlockedCompareExchange(&g_stop, 0, 0)) {
        char ch;
        int n = recv(peer, &ch, 1, 0);
        if (n == 1) {
            if (ch == '\n') { complete = 1; break; }
            if ((ch < 'A' || ch > 'Z') && ch != '_') break;
            line[pos++] = ch;
        } else if (n < 0 && WSAGetLastError() == WSAEWOULDBLOCK) {
            Sleep(5);
        } else {
            break;
        }
    }
    line[pos] = '\0';
    if (complete && !g_recovery_mode && !strcmp(line, "SSH")) {
        qa_ssh_forward(peer);
        closesocket(peer);
        return 0;
    }
    if (complete && !g_recovery_mode && !strcmp(line, "GPU_TRACE")) {
        diag_gpu_trace(peer);
        closesocket(peer);
        return 0;
    }
    if (complete && !g_recovery_mode && !strcmp(line, "GPU_DUMPS")) {
        diag_gpu_dumps(peer);
        closesocket(peer);
        return 0;
    }
    if (complete && !g_recovery_mode && !strcmp(line, "GPU_ETW")) {
        diag_gpu_etw(peer);
        closesocket(peer);
        return 0;
    }
    if (complete && !g_recovery_mode && !strcmp(line, "QA_INSTALL_SIGNED_DRIVER")) {
        qa_live_driver_request(peer);
        closesocket(peer);
        return 0;
    }
    int ok = 0;
    if (complete && !strcmp(line, "PING")) ok = diag_send(peer, "PONG\n", 5, deadline);
    if (complete && !strcmp(line, "UMD_LOG")) ok = diag_log(peer, deadline);
    if (complete && !strcmp(line, "CRASHES")) ok = diag_crashes(peer, deadline);
    if (complete && !strcmp(line, "STATUS")) ok = diag_status(peer, deadline);
    if (complete && !strcmp(line, "INSTALL_DRIVER")) {
        ok = diag_install_driver(peer);
        deadline = GetTickCount64() + DIAG_DEADLINE_MS;
    }
    if (complete && (!strcmp(line, "SHUTDOWN") || !strcmp(line, "RESTART"))) {
        DWORD result = qa_shutdown(!strcmp(line, "RESTART"));
        char message[64];
        int length = snprintf(message, sizeof(message), "%s win32=%lu\n", line, result);
        ok = length > 0 && length < (int)sizeof(message) &&
             diag_send(peer, message, length, deadline) && result == ERROR_SUCCESS;
    }
    diag_send(peer, ok ? "\nOK\n" : "\nERR\n", ok ? 4 : 5, deadline);
    closesocket(peer);
    return 0;
}

static DWORD WINAPI vsock_diag_thread(LPVOID param)
{
    DWORD af = (DWORD)(uintptr_t)param;
    SOCKET listener = socket((int)af, SOCK_STREAM, 0);
    if (listener == INVALID_SOCKET) {
        log_msg("diagnostic socket failed WSA=%d", WSAGetLastError());
        return 1;
    }
    viosock_addr addr = {.family = (ADDRESS_FAMILY)af, .port = UAVF_DIAG_VSOCK_PORT, .cid = UINT32_MAX};
    if (bind(listener, (const struct sockaddr *)&addr, sizeof(addr)) || listen(listener, DIAG_WORKERS)) {
        log_msg("diagnostic bind/listen failed WSA=%d", WSAGetLastError());
        closesocket(listener);
        return 1;
    }
    set_nonblocking(listener, 1);
    log_msg("diagnostic listener ready port=%u", UAVF_DIAG_VSOCK_PORT);
    HANDLE workers[DIAG_WORKERS] = {0};
    ULONGLONG next_cleanup = 0;
    while (!InterlockedCompareExchange(&g_stop, 0, 0)) {
        ULONGLONG now = GetTickCount64();
        if (now >= next_cleanup) {
            next_cleanup = now + 1000;
            if (!InterlockedCompareExchange(&g_etw_busy, 1, 0)) {
                qa_expire_etl(now);
                InterlockedExchange(&g_etw_busy, 0);
            }
        }
        viosock_addr remote;
        int length = sizeof(remote);
        SOCKET peer = accept(listener, (struct sockaddr *)&remote, &length);
        if (peer == INVALID_SOCKET) { Sleep(10); continue; }
        if (length != sizeof(remote) || remote.family != (ADDRESS_FAMILY)af || remote.cid != UAVF_HOST_CID) {
            closesocket(peer);
            continue;
        }
        unsigned slot = 0;
        for (; slot < DIAG_WORKERS; ++slot) {
            if (!workers[slot]) break;
            if (WaitForSingleObject(workers[slot], 0) == WAIT_OBJECT_0) {
                CloseHandle(workers[slot]);
                workers[slot] = NULL;
                break;
            }
        }
        if (slot == DIAG_WORKERS || !(workers[slot] = CreateThread(NULL, 0, diag_client,
                                                               (LPVOID)(uintptr_t)peer, 0, NULL)))
            closesocket(peer);
    }
    closesocket(listener);
    ULONGLONG deadline = GetTickCount64() + 2000;
    for (unsigned slot = 0; slot < DIAG_WORKERS; ++slot) {
        if (!workers[slot]) continue;
        ULONGLONG now = GetTickCount64();
        WaitForSingleObject(workers[slot], now < deadline ? (DWORD)(deadline - now) : 0);
        CloseHandle(workers[slot]);
    }
    return 0;
}

static DWORD qa_sync_recovery_clock(void)
{
    HANDLE file = CreateFileW(L"X:\\Windows\\System32\\UAVF-RECOVERY.UTC", GENERIC_READ,
                              FILE_SHARE_READ, NULL, OPEN_EXISTING, 0, NULL);
    if (file == INVALID_HANDLE_VALUE) return GetLastError();
    char text[14];
    DWORD bytes = 0;
    BOOL read = ReadFile(file, text, sizeof(text), &bytes, NULL);
    DWORD status = read ? ERROR_SUCCESS : GetLastError();
    CloseHandle(file);
    if (status != ERROR_SUCCESS) return status;
    if (bytes != 13) return ERROR_INVALID_DATA;
    ULONGLONG milliseconds = 0;
    for (unsigned index = 0; index < bytes; ++index) {
        if (text[index] < '0' || text[index] > '9') return ERROR_INVALID_DATA;
        milliseconds = milliseconds * 10 + (unsigned)(text[index] - '0');
    }
    ULARGE_INTEGER stamp = { .QuadPart = milliseconds * 10000ULL + 116444736000000000ULL };
    FILETIME filetime = { .dwLowDateTime = stamp.LowPart, .dwHighDateTime = stamp.HighPart };
    SYSTEMTIME utc;
    if (!FileTimeToSystemTime(&filetime, &utc) || utc.wYear < 2024 || utc.wYear > 2100)
        return ERROR_INVALID_DATA;
    if (!SetSystemTime(&utc)) return GetLastError();
    GetSystemTime(&utc);
    log_msg("WinPE UTC synchronized to Android: %04u-%02u-%02u", utc.wYear, utc.wMonth, utc.wDay);
    return ERROR_SUCCESS;
}

static int run_recovery_service(void)
{
    wchar_t root[MAX_PATH];
    if (GetWindowsDirectoryW(root, ARRAYSIZE(root)) != 10 || _wcsicmp(root, L"X:\\Windows") ||
        GetFileAttributesW(L"X:\\Windows\\System32\\UAVF-RECOVERY.TAG") == INVALID_FILE_ATTRIBUTES) {
        log_msg("recovery launch requires the marked WinPE system drive");
        return 1;
    }
    wchar_t source[] = L"C:\\";
    QaRecoveryAction action = QA_STAGE_DRIVER;
    DWORD approved = qa_validate_recovery_approval(source, &action);
    if (approved != ERROR_NO_MORE_ITEMS) {
        log_msg("one-time offline WDDM approval win32=%lu", approved);
        if (approved != ERROR_SUCCESS) return (int)approved;
        DWORD clock = qa_sync_recovery_clock();
        if (clock != ERROR_SUCCESS) {
            log_msg("WinPE UTC synchronization failed win32=%lu", clock);
            return (int)clock;
        }
        if (action == QA_RESTORE_FRAME_AUDIT) {
            DWORD restored = qa_update_frame_audit(source[0], TRUE);
            log_msg("offline QA encoder restore win32=%lu", restored);
            return (int)restored;
        }
        /* Keep the WinPE shell alive until servicing actually exits. Returning
         * on a deadline could reboot the guest while DISM writes the hive. */
        DWORD result = qa_service_offline_driver(source, INFINITE);
        log_msg("one-time offline WDDM staging win32=%lu", result);
        if ((result == ERROR_SUCCESS || result == ERROR_SUCCESS_REBOOT_REQUIRED) && action != QA_STAGE_DRIVER) {
            if (action == QA_STAGE_FRAME_AUDIT) {
                DWORD capture = qa_update_frame_audit(source[0], FALSE);
                log_msg("offline QA encoder frame audit win32=%lu", capture);
                if (capture != ERROR_SUCCESS) return (int)capture;
            } else if (action != QA_REENUMERATE_DRIVER && action != QA_REENUMERATE_SIGNED_DRIVER) {
                HRESULT activation = qa_remove_other_wddm_package(action);
                log_msg("offline WDDM activation servicing hresult=0x%08lx", (unsigned long)activation);
                if (FAILED(activation)) return (int)activation;
            }
            DWORD pnp = qa_request_offline_wddm_reinstall();
            log_msg("offline QA PnP reinstall flag win32=%lu", pnp);
            if (pnp != ERROR_SUCCESS) return (int)pnp;
        }
        return (int)result;
    }
    HMODULE provider = LoadLibraryExW(L"viosocklib.dll", NULL, LOAD_LIBRARY_SEARCH_SYSTEM32);
    if (!provider) {
        log_msg("recovery viosocklib.dll load failed win32=%lu", GetLastError());
        return 2;
    }
    WSADATA wsa;
    int startup = WSAStartup(MAKEWORD(2, 2), &wsa);
    if (startup) {
        log_msg("recovery WSAStartup failed WSA=%d", startup);
        FreeLibrary(provider);
        return 3;
    }
    DWORD af = query_viosock_af();
    SOCKET probe = af ? socket((int)af, SOCK_STREAM, 0) : INVALID_SOCKET;
    if (af && probe == INVALID_SOCKET) {
        typedef BOOL (*InstallProtocol)(void);
        InstallProtocol install = (InstallProtocol)(void *)GetProcAddress(provider, "InstallProtocol");
        if (!install || !install()) {
            log_msg("recovery viosock protocol registration failed win32=%lu", GetLastError());
            af = 0;
        } else {
            WSACleanup();
            startup = WSAStartup(MAKEWORD(2, 2), &wsa);
            if (startup) {
                log_msg("recovery WSAStartup after protocol registration failed WSA=%d", startup);
                FreeLibrary(provider);
                return 3;
            }
        }
    }
    if (probe != INVALID_SOCKET) closesocket(probe);
    int result = 4;
    if (af) {
        g_recovery_mode = 1;
        result = (int)vsock_diag_thread((LPVOID)(uintptr_t)af);
    }
    WSACleanup();
    FreeLibrary(provider);
    return result;
}
#endif

static int run_relay(void)
{
    WSADATA wsa;
    if (WSAStartup(MAKEWORD(2, 2), &wsa) != 0) {
        log_msg("WSAStartup failed");
        return 1;
    }

    HMODULE wsp = LoadLibraryExW(L"viosocklib.dll", NULL, LOAD_LIBRARY_SEARCH_SYSTEM32);
    if (!wsp) {
        log_msg("viosocklib.dll not found in System32 (err=%lu)", GetLastError());
        WSACleanup();
        return 1;
    }

    DWORD af = query_viosock_af();
    if (!af) {
        FreeLibrary(wsp);
        WSACleanup();
        return 1;
    }

    if (generate_token_file() != 0) {
        FreeLibrary(wsp);
        WSACleanup();
        return 1;
    }

    InitializeCriticalSection(&g_pool_lock);
    InitializeConditionVariable(&g_pool_cv);

    HANDLE vthread = CreateThread(NULL, 0, vsock_accept_thread, (LPVOID)(uintptr_t)af, 0, NULL);
    if (!vthread) {
        log_msg("failed to start vsock accept thread");
        FreeLibrary(wsp);
        WSACleanup();
        return 1;
    }
#ifdef UAVF_QA_DIAGNOSTICS
    HANDLE dthread = CreateThread(NULL, 0, vsock_diag_thread, (LPVOID)(uintptr_t)af, 0, NULL);
#else
    HANDLE dthread = NULL;
#endif

    SOCKET tcp_srv = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (tcp_srv == INVALID_SOCKET) {
        log_msg("tcp socket failed WSA=%d", WSAGetLastError());
        InterlockedExchange(&g_stop, 1);
        WaitForSingleObject(vthread, 3000);
        CloseHandle(vthread);
        FreeLibrary(wsp);
        WSACleanup();
        return 1;
    }
    int one = 1;
    setsockopt(tcp_srv, SOL_SOCKET, SO_REUSEADDR, (const char *)&one, sizeof(one));
    struct sockaddr_in sin;
    memset(&sin, 0, sizeof(sin));
    sin.sin_family = AF_INET;
    sin.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    sin.sin_port = htons(g_tcp_port);
    if (bind(tcp_srv, (const struct sockaddr *)&sin, sizeof(sin)) != 0 ||
        listen(tcp_srv, 32) != 0) {
        log_msg("tcp bind/listen 127.0.0.1:%u failed WSA=%d", g_tcp_port, WSAGetLastError());
        closesocket(tcp_srv);
        InterlockedExchange(&g_stop, 1);
        WaitForSingleObject(vthread, 3000);
        CloseHandle(vthread);
        FreeLibrary(wsp);
        WSACleanup();
        return 1;
    }
    set_nonblocking(tcp_srv, 1);
    log_msg("UAVF_VKB_RELAY_READY tcp=127.0.0.1:%u vsock=%u token=%s",
            g_tcp_port, g_vsock_port, g_use_token ? g_token_path : "none");

    while (!InterlockedCompareExchange(&g_stop, 0, 0)) {
        SOCKET client = accept(tcp_srv, NULL, NULL);
        if (client == INVALID_SOCKET) {
            if (WSAGetLastError() == WSAEWOULDBLOCK) {
                Sleep(2);
                continue;
            }
            Sleep(20);
            continue;
        }
        HANDLE ct = CreateThread(NULL, 0, bridge_client_thread, (LPVOID)(uintptr_t)client, 0, NULL);
        if (ct) CloseHandle(ct);
        else closesocket(client);
    }

    closesocket(tcp_srv);
    WakeAllConditionVariable(&g_pool_cv);
    WaitForSingleObject(vthread, 3000);
    CloseHandle(vthread);
    if (dthread) {
        WaitForSingleObject(dthread, 3000);
        CloseHandle(dthread);
    }

    EnterCriticalSection(&g_pool_lock);
    for (int i = 0; i < g_idle_count; i++) closesocket(g_idle_lanes[i].sock);
    g_idle_count = 0;
    LeaveCriticalSection(&g_pool_lock);
    DeleteCriticalSection(&g_pool_lock);

    FreeLibrary(wsp);
    WSACleanup();
    return 0;
}

static void WINAPI svc_ctrl_handler(DWORD ctrl)
{
    if (ctrl == SERVICE_CONTROL_STOP || ctrl == SERVICE_CONTROL_SHUTDOWN) {
        g_svc_status.dwCurrentState = SERVICE_STOP_PENDING;
        SetServiceStatus(g_svc_handle, &g_svc_status);
        InterlockedExchange(&g_stop, 1);
    }
}

static void WINAPI svc_main(DWORD argc, LPSTR *argv)
{
    (void)argc;
    (void)argv;
    g_svc_handle = RegisterServiceCtrlHandlerA(UAVF_SERVICE_NAME, svc_ctrl_handler);
    if (!g_svc_handle) return;
    memset(&g_svc_status, 0, sizeof(g_svc_status));
    g_svc_status.dwServiceType = SERVICE_WIN32_OWN_PROCESS;
    g_svc_status.dwControlsAccepted = SERVICE_ACCEPT_STOP | SERVICE_ACCEPT_SHUTDOWN;
    g_svc_status.dwCurrentState = SERVICE_RUNNING;
    SetServiceStatus(g_svc_handle, &g_svc_status);
#ifdef UAVF_QA_DIAGNOSTICS
    if (g_enable_gpu_dumps) qa_enable_dump_policy();
    if (g_enable_gpu_dumps && g_qa_early_trace) {
        HANDLE worker = CreateThread(NULL, 0, qa_early_trace_worker, NULL, 0, NULL);
        if (worker) CloseHandle(worker);
        else {
            InterlockedExchange(&g_early_trace_result, GetLastError());
            InterlockedExchange(&g_early_trace_state, 3);
        }
        worker = CreateThread(NULL, 0, qa_disable_idle_worker, NULL, 0, NULL);
        if (worker) CloseHandle(worker);
        else log_msg("QA power policy worker failed win32=%lu", GetLastError());
    }
    if (g_qa_primary_trial) {
        HANDLE worker = CreateThread(NULL, 0, qa_primary_start, NULL, 0, NULL);
        if (worker) CloseHandle(worker);
        else log_msg("QA primary display worker failed win32=%lu", GetLastError());
    }
#endif
    run_relay();
    g_svc_status.dwCurrentState = SERVICE_STOPPED;
    SetServiceStatus(g_svc_handle, &g_svc_status);
}

int main(int argc, char **argv)
{
#ifdef UAVF_QA_DIAGNOSTICS
    if (argc == 2 && !strcmp(argv[1], "--recovery-service")) return run_recovery_service();
    if (argc == 2 && !strcmp(argv[1], "--qa-display-agent")) return qa_primary_agent();
#endif
    int force_console = 0;
    for (int i = 1; i < argc; i++) {
        if (!strcmp(argv[i], "--console")) force_console = 1;
        else if (!strcmp(argv[i], "--service")) force_console = 0;
#ifdef UAVF_QA_DIAGNOSTICS
        else if (!strcmp(argv[i], "--gpu-crash-dumps")) g_enable_gpu_dumps = 1;
        else if (!strcmp(argv[i], "--qa-display-primary")) g_qa_primary_trial = 1;
        else if (!strcmp(argv[i], "--qa-early-trace")) g_qa_early_trace = 1;
#endif
        else if (!strcmp(argv[i], "--no-token")) g_use_token = 0;
        else if (!strcmp(argv[i], "--token-file") && i + 1 < argc)
            strncpy(g_token_path, argv[++i], sizeof(g_token_path) - 1);
        else if (!strcmp(argv[i], "--tcp-port") && i + 1 < argc)
            g_tcp_port = (uint16_t)atoi(argv[++i]);
        else if (!strcmp(argv[i], "--vsock-port") && i + 1 < argc)
            g_vsock_port = (uint32_t)atoi(argv[++i]);
    }
    if (!force_console) {
        SERVICE_TABLE_ENTRYA table[] = {
            { (LPSTR)UAVF_SERVICE_NAME, svc_main },
            { NULL, NULL }
        };
        if (StartServiceCtrlDispatcherA(table)) return 0;
    }
    return run_relay();
}
