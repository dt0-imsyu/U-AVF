#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <stdio.h>
#include <stdlib.h>
#include <stdint.h>

typedef struct {
    DWORD pid;
    char data[4096 - sizeof(DWORD)];
} DbwinBuf;

int main(int argc, char **argv) {
    if (argc < 3) return 2;
    const char *out_path = argv[1];
    DWORD target_pid = (DWORD)strtoul(argv[2], NULL, 10);
    DWORD max_ms = (argc >= 4) ? (DWORD)strtoul(argv[3], NULL, 10) : 95000;

    HANDLE hMap = CreateFileMappingA(INVALID_HANDLE_VALUE, NULL, PAGE_READWRITE, 0, 4096, "DBWIN_BUFFER");
    HANDLE hReady = CreateEventA(NULL, FALSE, FALSE, "DBWIN_BUFFER_READY");
    HANDLE hData = CreateEventA(NULL, FALSE, FALSE, "DBWIN_DATA_READY");
    if (!hMap || !hReady || !hData) return 1;
    DbwinBuf *buf = (DbwinBuf *)MapViewOfFile(hMap, FILE_MAP_READ, 0, 0, 4096);
    if (!buf) return 1;

    FILE *fp = fopen(out_path, "w");
    DWORD t0 = GetTickCount();
    SetEvent(hReady);
    while (GetTickCount() - t0 < max_ms) {
        DWORD wr = WaitForSingleObject(hData, 500);
        if (wr == WAIT_OBJECT_0) {
            if (target_pid == 0 || buf->pid == target_pid) {
                fprintf(fp, "[%lu pid=%lu] %.*s\n", GetTickCount() - t0, buf->pid, (int)sizeof(buf->data), buf->data);
                fflush(fp);
            }
            SetEvent(hReady);
        }
        if (target_pid != 0) {
            HANDLE hp = OpenProcess(SYNCHRONIZE, FALSE, target_pid);
            if (!hp) break;
            DWORD ex = WaitForSingleObject(hp, 0);
            CloseHandle(hp);
            if (ex == WAIT_OBJECT_0) break;
        }
    }
    fclose(fp);
    UnmapViewOfFile(buf);
    CloseHandle(hMap); CloseHandle(hReady); CloseHandle(hData);
    return 0;
}
