// SPDX-License-Identifier: Apache-2.0
// Bounded byte-stream adapter for MaliBridge over AVF.
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <pthread.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#ifndef UAVF_RELAY_EMBEDDED
#include <linux/vm_sockets.h>
#endif
#include <sys/stat.h>
#include <sys/un.h>
#include <unistd.h>

struct direction {
    int source;
    int destination;
    int error;
};

enum { AVF_LANES = 24 };

static int receive_bytes(int socket_fd, char *bytes, size_t capacity)
{
    int descriptors[32];
    union {
        struct cmsghdr alignment;
        char bytes[CMSG_SPACE(sizeof descriptors)];
    } ancillary;
    struct iovec buffer = { .iov_base = bytes, .iov_len = capacity };
    struct msghdr message = {
        .msg_iov = &buffer, .msg_iovlen = 1,
        .msg_control = ancillary.bytes, .msg_controllen = sizeof ancillary.bytes,
    };
    ssize_t received = recvmsg(socket_fd, &message, MSG_CMSG_CLOEXEC);
    if (received < 0)
        return -1;

    // Host/guest share protocol bytes only. Close any received local handles
    // before rejecting the operation so neither side mistakes them for VM handles.
    struct cmsghdr *header = CMSG_FIRSTHDR(&message);
    for (struct cmsghdr *item = header; item; item = CMSG_NXTHDR(&message, item)) {
        if (item->cmsg_level == SOL_SOCKET && item->cmsg_type == SCM_RIGHTS &&
                item->cmsg_len >= CMSG_LEN(0)) {
            size_t count = (item->cmsg_len - CMSG_LEN(0)) / sizeof(int);
            const unsigned char *payload = CMSG_DATA(item);
            for (size_t i = 0; i < count; i++) {
                int handle;
                memcpy(&handle, payload + i * sizeof handle, sizeof handle);
                close(handle);
            }
        }
    }
    if (header || (message.msg_flags & MSG_CTRUNC)) {
        errno = EOPNOTSUPP;
        return -1;
    }
    return (int)received;
}

static void *transfer(void *argument)
{
    struct direction *route = argument;
    char bytes[65536];
    for (;;) {
        int length = receive_bytes(route->source, bytes, sizeof bytes);
        if (length == 0) {
            shutdown(route->destination, SHUT_WR);
            return NULL;
        }
        if (length < 0) {
            if (errno == EINTR)
                continue;
            break;
        }
        int offset = 0;
        while (offset < length) {
            ssize_t sent = send(route->destination, bytes + offset, (size_t)(length - offset), MSG_NOSIGNAL);
            if (sent < 0 && errno == EINTR)
                continue;
            if (sent <= 0) {
                if (!sent)
                    errno = EPIPE;
                goto interrupted;
            }
            offset += (int)sent;
        }
    }
interrupted:
    route->error = errno;
    shutdown(route->source, SHUT_RDWR);
    shutdown(route->destination, SHUT_RDWR);
    return NULL;
}

static int relay(int vm, int server)
{
    struct direction inbound = { .source = vm, .destination = server };
    struct direction outbound = { .source = server, .destination = vm };
    pthread_t sender;
    int error = pthread_create(&sender, NULL, transfer, &inbound);
    if (error)
        return error;
    transfer(&outbound);
    pthread_join(sender, NULL);
    if (inbound.error == EOPNOTSUPP || outbound.error == EOPNOTSUPP)
        return EOPNOTSUPP;
    return inbound.error ? inbound.error : outbound.error;
}

#ifndef UAVF_RELAY_EMBEDDED
struct guest_listeners {
    int vm;
    int local;
    int tcp;
    char tcp_token[32];
    size_t tcp_token_len;
};

static int verify_tcp_token(int client_tcp, const char *expected, size_t len)
{
    if (!len) return 0;
    struct pollfd p = { .fd = client_tcp, .events = POLLIN };
    if (poll(&p, 1, 500) <= 0 || !(p.revents & POLLIN)) return -1;
    char got[32];
    size_t pos = 0;
    while (pos < len) {
        ssize_t r = recv(client_tcp, got + pos, len - pos, 0);
        if (r < 0 && errno == EINTR) continue;
        if (r <= 0) return -1;
        pos += (size_t)r;
    }
    unsigned char diff = 0;
    for (size_t i = 0; i < len; ++i) diff |= (unsigned char)(got[i] ^ expected[i]);
    return diff == 0 ? 0 : -1;
}

static int accept_connection(int listener, struct sockaddr *address, socklen_t *length)
{
    int fd;
    do {
        fd = accept4(listener, address, length, SOCK_CLOEXEC);
    } while (fd < 0 && errno == EINTR);
    return fd;
}

static int send_vsock_fd(int client_unix, int host_vsock)
{
    char tag = 'V';
    struct iovec iov = { .iov_base = &tag, .iov_len = 1 };
    union {
        struct cmsghdr alignment;
        char bytes[CMSG_SPACE(sizeof(int))];
    } ancillary;
    memset(&ancillary, 0, sizeof ancillary);
    struct msghdr msg = {
        .msg_iov = &iov, .msg_iovlen = 1,
        .msg_control = ancillary.bytes, .msg_controllen = CMSG_SPACE(sizeof(int)),
    };
    struct cmsghdr *cmsg = CMSG_FIRSTHDR(&msg);
    cmsg->cmsg_level = SOL_SOCKET;
    cmsg->cmsg_type = SCM_RIGHTS;
    cmsg->cmsg_len = CMSG_LEN(sizeof(int));
    memcpy(CMSG_DATA(cmsg), &host_vsock, sizeof(int));
    ssize_t sent;
    do {
        sent = sendmsg(client_unix, &msg, MSG_NOSIGNAL);
    } while (sent < 0 && errno == EINTR);
    return sent == 1 ? 0 : (errno ? errno : EPIPE);
}

static int try_passfd_handshake(int client_unix, int host_vsock)
{
    char magic[4] = {0};
    ssize_t peeked;
    do {
        peeked = recv(client_unix, magic, sizeof magic, MSG_PEEK);
    } while (peeked < 0 && errno == EINTR);
    if (peeked != 4 || memcmp(magic, "PFD1", 4) != 0)
        return 0;
    size_t consumed = 0;
    while (consumed < 4) {
        ssize_t r = recv(client_unix, magic + consumed, 4 - consumed, 0);
        if (r < 0 && errno == EINTR) continue;
        if (r <= 0) return -1;
        consumed += (size_t)r;
    }
    return send_vsock_fd(client_unix, host_vsock) == 0 ? 1 : -1;
}

static void *guest_lane(void *argument)
{
    const struct guest_listeners *listeners = argument;
    for (;;) {
        struct sockaddr_vm peer = {0};
        socklen_t size = sizeof peer;
        int host = accept_connection(listeners->vm, (struct sockaddr *)&peer, &size);
        if (host < 0) break;
        if (size != sizeof peer || peer.svm_family != AF_VSOCK || peer.svm_cid != VMADDR_CID_HOST) {
            close(host);
            continue;
        }
        int client = -1;
        int is_tcp = 0;
        if (listeners->tcp >= 0) {
            struct pollfd lp[2] = {
                { .fd = listeners->local, .events = POLLIN },
                { .fd = listeners->tcp, .events = POLLIN },
            };
            while (client < 0) {
                int pr = poll(lp, 2, -1);
                if (pr < 0) {
                    if (errno == EINTR) continue;
                    break;
                }
                if (lp[0].revents & POLLIN) {
                    client = accept_connection(listeners->local, NULL, NULL);
                    is_tcp = 0;
                } else if (lp[1].revents & POLLIN) {
                    client = accept_connection(listeners->tcp, NULL, NULL);
                    is_tcp = 1;
                    if (client >= 0) {
                        int one = 1;
                        setsockopt(client, IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);
                    }
                } else if ((lp[0].revents | lp[1].revents) & (POLLERR | POLLHUP | POLLNVAL)) {
                    break;
                }
            }
        } else {
            client = accept_connection(listeners->local, NULL, NULL);
        }
        if (client < 0) {
            close(host);
            break;
        }
        if (is_tcp) {
            if (verify_tcp_token(client, listeners->tcp_token, listeners->tcp_token_len) != 0) {
                close(client);
                close(host);
                continue;
            }
        } else {
            int handoff = try_passfd_handshake(client, host);
            if (handoff != 0) {
                // Either passed the raw AF_VSOCK fd directly to the guest ICD (1) or handshake failed (-1).
                close(client);
                close(host);
                continue;
            }
        }
        int result = relay(host, client);
        close(client);
        close(host);
        if (result)
            fprintf(stderr, "MaliBridge guest connection closed: %s\n", strerror(result));
    }
    return NULL;
}

static int relay_guest(const struct sockaddr_un *local_address, int world_socket)
{
    // Reuse the experimental Mavk command port. Only one selected backend
    // owns the port in a disposable VM.
    struct sockaddr_vm vm_address = {
        .svm_family = AF_VSOCK, .svm_cid = VMADDR_CID_ANY, .svm_port = 4057,
    };
    int unix_listener = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (unix_listener < 0)
        return errno;
    int vm_listener = socket(AF_VSOCK, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (vm_listener < 0) {
        int error = errno;
        close(unix_listener);
        return error;
    }
    mode_t previous_mask = umask(world_socket ? 0111 : 0077);
    int bound = bind(unix_listener, (const struct sockaddr *)local_address, sizeof *local_address);
    int error = bound < 0 ? errno : 0;
    umask(previous_mask);
    if (!error && world_socket && chmod(local_address->sun_path, 0666) < 0)
        error = errno;
    if (!error && (listen(unix_listener, AVF_LANES) < 0 ||
            bind(vm_listener, (struct sockaddr *)&vm_address, sizeof vm_address) < 0 ||
            listen(vm_listener, AVF_LANES) < 0))
        error = errno;
    int tcp_listener = -1;
    if (!error && world_socket) {
        tcp_listener = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0);
        if (tcp_listener >= 0) {
            int one = 1;
            setsockopt(tcp_listener, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one);
            struct sockaddr_in loopback = {
                .sin_family = AF_INET,
                .sin_port = htons(4058),
                .sin_addr.s_addr = htonl(INADDR_LOOPBACK),
            };
            if (bind(tcp_listener, (struct sockaddr *)&loopback, sizeof loopback) < 0 ||
                listen(tcp_listener, AVF_LANES) < 0) {
                close(tcp_listener);
                tcp_listener = -1;
            }
        }
    }
    if (!error) {
        struct guest_listeners listeners = {.vm = vm_listener, .local = unix_listener, .tcp = tcp_listener};
        const char *tok_path = getenv("UAVF_TCP_TOKEN_FILE");
        if (tok_path && tok_path[0]) {
            int tfd = open(tok_path, O_RDONLY | O_CLOEXEC);
            if (tfd >= 0) {
                ssize_t n = read(tfd, listeners.tcp_token, sizeof(listeners.tcp_token));
                close(tfd);
                if (n > 0) {
                    while (n > 0 && (listeners.tcp_token[n - 1] == '\n' || listeners.tcp_token[n - 1] == '\r')) --n;
                    listeners.tcp_token_len = (size_t)n;
                }
            }
        }
        pthread_t workers[AVF_LANES - 1];
        unsigned started = 0;
        for (; started < AVF_LANES - 1; ++started) {
            int status = pthread_create(&workers[started], NULL, guest_lane, &listeners);
            if (status) {
                fprintf(stderr, "MaliBridge guest lane provisioning: %s\n", strerror(status));
                break;
            }
        }
        guest_lane(&listeners);
        shutdown(vm_listener, SHUT_RDWR);
        shutdown(unix_listener, SHUT_RDWR);
        if (tcp_listener >= 0) shutdown(tcp_listener, SHUT_RDWR);
        for (unsigned i = 0; i < started; ++i) pthread_join(workers[i], NULL);
    }
    if (tcp_listener >= 0) close(tcp_listener);
    close(vm_listener);
    close(unix_listener);
    if (bound == 0)
        unlink(local_address->sun_path);
    return error;
}
#endif

int uavf_relay_run_fd(int vm_fd, const char *socket_path)
{
    struct sockaddr_un server_address = { .sun_family = AF_UNIX };
    if (!socket_path || !socket_path[0] || strlen(socket_path) >= sizeof server_address.sun_path ||
            fcntl(vm_fd, F_GETFD) == -1) {
        return EINVAL;
    }
    strcpy(server_address.sun_path, socket_path);
    int server = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (server < 0)
        return errno;
    if (connect(server, (struct sockaddr *)&server_address, sizeof server_address) < 0) {
        int error = errno;
        close(server);
        return error;
    }
    int error = relay(vm_fd, server);
    close(server);
    return error;
}

#ifndef UAVF_RELAY_EMBEDDED
int main(int argc, char **argv)
{
    char *end;
    struct sockaddr_un server_address = { .sun_family = AF_UNIX };
    if (argc != 3 || strlen(argv[2]) >= sizeof server_address.sun_path) {
        fprintf(stderr, "Usage: %s <inherited-vsock-fd|--guest|--guest-public> <private-Unix-socket>\n", argv[0]);
        return 2;
    }
    if (!argv[2][0]) {
        fputs("A private Unix socket path is required\n", stderr);
        return 2;
    }
    strcpy(server_address.sun_path, argv[2]);
    if (strcmp(argv[1], "--guest") == 0 || strcmp(argv[1], "--guest-public") == 0) {
        int error = relay_guest(&server_address, strcmp(argv[1], "--guest-public") == 0);
        if (error)
            fprintf(stderr, "MaliBridge guest relay: %s\n", strerror(error));
        return error ? 1 : 0;
    }
    errno = 0;
    long vm = strtol(argv[1], &end, 10);
    if (errno || end == argv[1] || *end || vm < 3 || vm > INT_MAX ||
            fcntl((int)vm, F_GETFD) == -1) {
        fputs("An open, inherited stream descriptor is required\n", stderr);
        return 2;
    }
    int error = uavf_relay_run_fd((int)vm, argv[2]);
    if (!error)
        return 0;
    fprintf(stderr, "MaliBridge AVF relay: %s\n", strerror(error));
    return 1;
}
#endif
