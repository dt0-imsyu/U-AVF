/* Linux host regression for the real GPT parser and diagnostic step order. */
#define main uavf_guest_main
#include "../linux-gnome/guest/uavf-avf-compat-init.c"
#undef main

static int test_exact_file(void)
{
    char name[] = "/tmp/uavf-probe-read.XXXXXX";
    int fd = mkstemp(name);
    if (fd < 0)
        return 0;
    const char sample[] = "FDT";
    int ok = write_fully(fd, sample, sizeof(sample), 0);
    close(fd);
    char readback[sizeof(sample)];
    ok = ok && read_exact_file(name, readback, sizeof(readback))
         && memcmp(sample, readback, sizeof(sample)) == 0
         && !read_exact_file(name, readback, sizeof(readback) - 1);
    unlink(name);
    return ok;
}

static int test_graphics_media_and_stop(void)
{
    int peers[2];
    if (socketpair(AF_UNIX, SOCK_STREAM, 0, peers) != 0)
        return 0;
    pid_t server = fork();
    if (server < 0)
        return 0;
    if (server == 0) {
        close(peers[0]);
        _exit(serve_probe_steps(peers[1]) ? 0 : 1);
    }
    close(peers[1]);
    int client = peers[0];
    uint32_t renderer_status = 0;
    uint32_t avc_length = 1;
    char graphics[] = "UACGFX01", softpipe[] = "UACGFX02", media[] = "UACIO001";
    char avc[] = "UACAVC01", stop[] = "UACSTOP2";
    uint8_t events[][16] = {
        {'U','I','N','1',1,0,0,0,29,0,0,0,17,0,0,0},
        {'U','I','N','1',3,1,0,0,'a',0,0,0,0,0,0,0},
        {'U','I','N','1',3,0,0,0,'a',0,0,0,0,0,0,0}
    };
    char ack[4], pcm_header[16];
    int16_t samples[960][2];
    int ok = transfer(client, graphics, 8, 1)
        && transfer(client, &renderer_status, sizeof(renderer_status), 0)
        && renderer_status == 1 /* the host does not provide the guest chroot */
        && transfer(client, softpipe, 8, 1)
        && transfer(client, &renderer_status, sizeof(renderer_status), 0)
        && renderer_status == 1
        && transfer(client, media, 8, 1)
        && transfer(client, events, sizeof(events), 1)
        && transfer(client, ack, sizeof(ack), 0)
        && memcmp(ack, "UACK", 4) == 0
        && transfer(client, pcm_header, sizeof(pcm_header), 0)
        && memcmp(pcm_header, "UAVF", 4) == 0
        && transfer(client, samples, sizeof(samples), 0)
        && samples[0][0] == -1536 && samples[0][1] == 1536
        && transfer(client, avc, 8, 1)
        && transfer(client, &avc_length, sizeof(avc_length), 0)
        && avc_length == 0 /* an encoder failure must not close the control connection */
        && transfer(client, stop, 8, 1);
    close(client);
    int status;
    return waitpid(server, &status, 0) == server && WIFEXITED(status)
           && WEXITSTATUS(status) == 0 && ok;
}

int main(int argc, char **argv)
{
    if (argc != 2) {
        fprintf(stderr, "usage: test-guest-probe <diagnostic boot image>\n");
        return 2;
    }
    int fd = open(argv[1], O_RDONLY | O_CLOEXEC);
    struct stat image;
    if (fd < 0 || fstat(fd, &image) != 0)
        return 2;
    int ok = test_exact_file() && probe_gpt_esp(fd, (uint64_t)image.st_size)
             && test_graphics_media_and_stop();
    close(fd);
    if (!ok)
        return 1;
    puts("GUEST_PROBE_REGRESSION=PASS");
    return 0;
}
