// SPDX-License-Identifier: Apache-2.0
// Diskless AVF probe for the pinned MaliBridge v0.5.7 wire protocol.
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <signal.h>
#include <sys/reboot.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/sysmacros.h>
#include <sys/wait.h>
#include <linux/vm_sockets.h>
#include <unistd.h>

static void load_vsock_modules(void)
{
    static const char *const modules[] = {
        "/vsock.ko",
        "/common.ko",
        "/transport.ko",
    };
    for (size_t i = 0; i < sizeof modules / sizeof modules[0]; i++) {
        int fd = open(modules[i], O_RDONLY | O_CLOEXEC);
        if (fd < 0) {
            fprintf(stderr, "MODULE_OPEN_FAIL %s: %s\n", modules[i], strerror(errno));
            continue;
        }
        int rc = (int)syscall(SYS_finit_module, fd, "", 0);
        int err = errno;
        close(fd);
        if (rc < 0 && err != EEXIST)
            fprintf(stderr, "MODULE_LOAD_FAIL %s: %s\n", modules[i], strerror(err));
    }
}

struct header {
    uint32_t magic, size, command, table, descriptors, flags;
    uint64_t sequence, barrier;
};
_Static_assert(sizeof(struct header) == 40, "VKB2 header layout");

static int transfer(int fd, void *buffer, size_t length, int writing)
{
    char *bytes = buffer;
    while (length) {
        ssize_t done = writing ? write(fd, bytes, length) : read(fd, bytes, length);
        if (done <= 0)
            return -1;
        bytes += done;
        length -= (size_t)done;
    }
    return 0;
}

static int call(int fd, uint32_t op, void *input, uint32_t size, void *output, uint32_t expected)
{
    struct header message = { .magic = 0x32424b56, .size = size, .command = op };
    return transfer(fd, &message, sizeof message, 1) || transfer(fd, input, size, 1) ||
           transfer(fd, &message, sizeof message, 0) || message.magic != 0x32424b56 ||
           message.command || message.descriptors || message.size != expected ||
           transfer(fd, output, expected, 0);
}

static int query(int fd)
{
    const uint64_t protocol = UINT64_C(0x339e552905c4871c);
    const char name[] = "uavf-avf-probe";
    uint8_t hello[25 + sizeof name - 1] = {0};
    uint32_t pid = (uint32_t)getpid(), name_size = sizeof name - 1;
    memcpy(hello, &protocol, 8);
    memcpy(hello + 8, &protocol, 8);
    memcpy(hello + 16, &pid, 4);
    hello[20] = 1;
    memcpy(hello + 21, &name_size, 4);
    memcpy(hello + 25, name, name_size);
    uint8_t accepted[12];
    if (call(fd, 0, hello, sizeof hello, accepted, sizeof accepted) ||
            memcmp(accepted, &protocol, 8) || accepted[8] != 1)
        return -1;
    // VKB2 aligns the raw output value to eight bytes after the presence flag.
    uint8_t request[5] = {1}, response[12];
    if (call(fd, 207, request, sizeof request, response, sizeof response))
        return -1;
    int32_t result;
    uint32_t api;
    memcpy(&result, response, 4);
    memcpy(&api, response + 8, 4);
    if (result || !response[4] || (api >> 22) < 1)
        return -1;
    printf("MALIBRIDGE_AVF_VULKAN=PASS version=%u.%u.%u\n", api >> 22, (api >> 12) & 1023, api & 4095);
    return 0;
}

static pid_t start_draw(const char *endpoint, int concurrent)
{
    pid_t test = fork();
    if (test != 0) return test;
    alarm(40);
    if (access("/avf-memory-mode", F_OK) == 0 && setenv("VKBRIDGE_AVF_MEMORY", "1", 1) < 0)
        _exit(127);
    if (access("/avf-wsi-mode", F_OK) == 0 && setenv("VKBRIDGE_AVF_WSI", "1", 1) < 0)
        _exit(127);
    if (concurrent && setenv("VKBRIDGE_AVF_CONCURRENCY_PROBE", "1", 1) < 0)
        _exit(127);
    // AVF cannot import the descriptors used by upstream's local mirrors.
    if (setenv("VKBRIDGE_SOCKET", endpoint, 1) == 0 &&
        setenv("VKBRIDGE_SYNC_MIRROR", "0", 1) == 0 &&
        setenv("VKBRIDGE_QUERY_MIRROR", "0", 1) == 0)
        execl("/vkb-draw", "vkb-draw", (char *)NULL);
    perror("Start guest draw");
    _exit(127);
}

static int draw_passed(pid_t test)
{
    int status;
    pid_t result;
    if (test < 1) return 0;
    do {
        result = waitpid(test, &status, 0);
    } while (result < 0 && errno == EINTR);
    return result == test && WIFEXITED(status) && WEXITSTATUS(status) == 0;
}

static pid_t start_x11(void)
{
    if ((mkdir("/tmp", 01777) < 0 && errno != EEXIST) || chmod("/tmp", 01777) < 0 ||
            (mkdir("/dev", 0755) < 0 && errno != EEXIST) ||
            (mknod("/dev/null", S_IFCHR | 0666, makedev(1, 3)) < 0 && errno != EEXIST) ||
            chmod("/dev/null", 0666) < 0) {
        perror("MaliBridge X11 filesystem setup");
        return -1;
    }
    int ready[2];
    if (pipe(ready) < 0) return -1;
    pid_t server = fork();
    if (!server) {
        close(ready[0]);
        char output[16];
        snprintf(output, sizeof output, "%d", ready[1]);
        if (setgid(1000) == 0 && setuid(1000) == 0) {
            const char *glx_flag = access("/avf-glx-mode", F_OK) == 0 ? "+extension" : "-extension";
            setenv("LIBGL_DRIVERS_PATH", "/lib/dri", 1);
            execl("/usr/bin/Xvfb", "Xvfb", ":98", "-screen", "0", "1920x1200x24",
                  "-ac", "-nolisten", "tcp", "-noreset", "-fp", "built-ins",
                  glx_flag, "GLX", "-displayfd", output, (char *)NULL);
        }
        perror("Start Xvfb");
        _exit(127);
    }
    close(ready[1]);
    struct pollfd pipe_ready = {.fd = ready[0], .events = POLLIN};
    char display[8] = {0};
    int started = server > 0 && poll(&pipe_ready, 1, 5000) > 0 &&
                  read(ready[0], display, sizeof display - 1) > 0 && !strcmp(display, "98\n");
    close(ready[0]);
    if (!started) {
        if (server > 0) {
            kill(server, SIGTERM);
            waitpid(server, NULL, 0);
        }
        return -1;
    }
    return server;
}

static int draw(void)
{
    const char *endpoint = "/vkb.sock";
    pid_t relay = fork();
    if (relay == 0) {
        execl("/vkb-relay", "vkb-relay", "--guest", endpoint, (char *)NULL);
        perror("Start guest relay");
        _exit(127);
    }
    if (relay < 0) return -1;
    struct stat socket_info;
    int ready = 0;
    for (int attempt = 0; attempt < 100; ++attempt) {
        if (stat(endpoint, &socket_info) == 0 && S_ISSOCK(socket_info.st_mode)) {
            ready = 1;
            break;
        }
        usleep(10000);
    }
    int passed = 0;
    if (ready && access("/avf-concurrent-mode", F_OK) == 0) {
        pid_t tests[4];
        for (unsigned i = 0; i < 4; ++i) tests[i] = start_draw(endpoint, 1);
        unsigned passed_count = 0;
        for (unsigned i = 0; i < 4; ++i) passed_count += draw_passed(tests[i]);
        int replacement = draw_passed(start_draw(endpoint, 0));
        printf("MALIBRIDGE_AVF_CONCURRENT=%u/4 replacement=%d\n", passed_count, replacement);
        passed = passed_count == 4 && replacement;
    } else if (ready) {
        passed = draw_passed(start_draw(endpoint, 0));
    }
    kill(relay, SIGTERM);
    waitpid(relay, NULL, 0);
    return passed ? 0 : -1;
}

static void version_probe(void)
{
    struct sockaddr_vm address = {
        .svm_family = AF_VSOCK, .svm_cid = VMADDR_CID_ANY, .svm_port = 4057,
    };
    int listener = socket(AF_VSOCK, SOCK_STREAM, 0);
    if (listener < 0 || bind(listener, (struct sockaddr *)&address, sizeof address) || listen(listener, 1)) {
        perror("MALIBRIDGE_AVF_LISTEN");
    } else {
        puts("MALIBRIDGE_AVF_LISTEN=READY");
        fflush(stdout);
        struct sockaddr_vm peer;
        socklen_t size = sizeof peer;
        int fd = accept(listener, (struct sockaddr *)&peer, &size);
        if (fd < 0 || peer.svm_cid != VMADDR_CID_HOST || query(fd))
            puts("MALIBRIDGE_AVF_VULKAN=FAIL");
        if (fd >= 0)
            close(fd);
        close(listener);
    }
}

int main(void)
{
    load_vsock_modules();
    if (access("/vkb-draw", X_OK) == 0) {
        int x11 = access("/avf-x11-mode", F_OK) == 0;
        pid_t server = x11 ? start_x11() : -1;
        if (x11 && server < 0) puts("MALIBRIDGE_AVF_X11=FAIL");
        else if (draw()) puts("MALIBRIDGE_AVF_DRAW_PROCESS=FAIL");
        if (server > 0) {
            kill(server, SIGTERM);
            waitpid(server, NULL, 0);
        }
    } else {
        version_probe();
    }
    fflush(stdout);
    reboot(RB_POWER_OFF);
    for (;;)
        pause();
}
