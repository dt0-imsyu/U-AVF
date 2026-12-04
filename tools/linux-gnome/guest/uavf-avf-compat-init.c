/* First-party U-AVF guest probe. No OS installation or network access. */
#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <grp.h>
#include <linux/fs.h>
#include <linux/vm_sockets.h>
#include <stdint.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/mount.h>
#include <sys/reboot.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/sysinfo.h>
#include <sys/utsname.h>
#include <sys/wait.h>
#include <unistd.h>

enum { PORT = 4069, NONCE_BYTES = 32, BLOCK_BYTES = 128 * 1024 * 1024 };
/* The builder reserves the gap after the ESP and before the backup GPT. */
enum { CHALLENGE_OFFSET = 127 * 1024 * 1024, WITNESS_OFFSET = CHALLENGE_OFFSET + 4096 };
enum { MEMORY_OK = 1, DISK_OK = 2 };
enum { FDT_MAX_BYTES = 4 * 1024 * 1024, FDT_MAX_DEPTH = 16, GPT_MAX_TABLE = 64 * 1024 };
enum { MEMORY_BYTES = 64 * 1024 * 1024, MIN_GUEST_RAM = 96 * 1024 * 1024 };

struct report {
    uint8_t magic[4];
    uint32_t flags;
    uint64_t ram_bytes;
    uint8_t nonce[NONCE_BYTES];
};
_Static_assert(sizeof(struct report) == 48, "Unexpected wire layout");

static void fail(const char *stage, const char *code, const char *detail)
{
    dprintf(1, "UAVF_COMPAT_FAIL stage=%s code=%s detail=%s\n", stage, code, detail);
}

static int read_fully(int fd, void *buffer, size_t count, off_t offset)
{
    uint8_t *cursor = buffer;
    while (count) {
        ssize_t bytes = pread(fd, cursor, count, offset);
        if (bytes < 0 && errno == EINTR)
            continue;
        if (bytes <= 0)
            return 0;
        cursor += bytes;
        offset += bytes;
        count -= (size_t)bytes;
    }
    return 1;
}

static int write_fully(int fd, const void *buffer, size_t count, off_t offset)
{
    const uint8_t *cursor = buffer;
    while (count) {
        ssize_t bytes = pwrite(fd, cursor, count, offset);
        if (bytes < 0 && errno == EINTR)
            continue;
        if (bytes <= 0)
            return 0;
        cursor += bytes;
        offset += bytes;
        count -= (size_t)bytes;
    }
    return 1;
}

static int read_exact_file(const char *path, void *buffer, size_t size)
{
    int fd = open(path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0)
        return 0;
    int ok = read_fully(fd, buffer, size, 0);
    if (ok) {
        uint8_t extra;
        ssize_t trailing;
        do {
            trailing = pread(fd, &extra, 1, (off_t)size);
        } while (trailing < 0 && errno == EINTR);
        ok = trailing == 0;
    }
    close(fd);
    return ok;
}

static uint32_t read_be32(const uint8_t *pointer)
{
    return ((uint32_t)pointer[0] << 24) | ((uint32_t)pointer[1] << 16)
        | ((uint32_t)pointer[2] << 8) | (uint32_t)pointer[3];
}

static uint32_t read_le32(const uint8_t *pointer)
{
    return (uint32_t)pointer[0] | ((uint32_t)pointer[1] << 8)
        | ((uint32_t)pointer[2] << 16) | ((uint32_t)pointer[3] << 24);
}

static uint64_t read_le64(const uint8_t *pointer)
{
    return read_le32(pointer) | ((uint64_t)read_le32(pointer + 4) << 32);
}

static uint32_t crc32(const uint8_t *data, size_t length)
{
    uint32_t crc = 0xffffffffu;
    for (size_t index = 0; index < length; ++index) {
        crc ^= data[index];
        for (int bit = 0; bit < 8; ++bit)
            crc = (crc >> 1) ^ (0xedb88320u & (uint32_t)-(int32_t)(crc & 1));
    }
    return ~crc;
}

/* ---- FDT: locate the PCI host bridge window declared by the firmware. ---- */

struct fdt_view {
    const uint8_t *data;
    size_t size;
    uint32_t off_struct, size_struct, off_strings, size_strings, version;
};

struct mmio_window {
    uint64_t base, size;
    int found;
};

/* 1 = usable tree, 0 = absent, -1 = malformed header, -2 = unreadable. */
static int fdt_open(struct fdt_view *view, const char *path)
{
    struct stat info;
    if (stat(path, &info) != 0 || !S_ISREG(info.st_mode) || info.st_size < 40)
        return 0;
    if ((uint64_t)info.st_size > FDT_MAX_BYTES)
        return -1;
    uint8_t *data = malloc((size_t)info.st_size);
    if (data == NULL)
        return -2;
    if (!read_exact_file(path, data, (size_t)info.st_size)) {
        free(data);
        return -2;
    }
    if (read_be32(data) != 0xd00dfeedu) {
        free(data);
        return -1;
    }
    view->data = data;
    view->size = (size_t)info.st_size;
    view->version = read_be32(data + 20);
    uint32_t total = read_be32(data + 4);
    view->off_struct = read_be32(data + 8);
    view->off_strings = read_be32(data + 12);
    view->size_strings = read_be32(data + 32);
    view->size_struct = read_be32(data + 36);
    if (total < 40 || total > view->size || view->version < 16 || read_be32(data + 24) > 17
            || (view->off_struct & 3u) != 0 || (view->off_struct > total)
            || (view->size_struct > total - view->off_struct)
            || (view->off_strings > total) || (view->size_strings > total - view->off_strings)
            || view->size_struct < 8) {
        free(data);
        return -1;
    }
    return 1;
}

static int name_in_list(const uint8_t *value, uint32_t length, const char *wanted)
{
    uint32_t cursor = 0;
    while (cursor < length) {
        const char *entry = (const char *)(value + cursor);
        size_t available = (size_t)(length - cursor);
        const char *end = memchr(entry, 0, available);
        if (end == NULL)
            return 0;
        if (strcmp(entry, wanted) == 0)
            return 1;
        cursor += (uint32_t)(end - entry) + 1;
    }
    return 0;
}

/* 1 = window accepted, 0 = absent, negative = specific rejection. */
static int window_from_reg(const uint8_t *reg, uint32_t length, uint32_t address_cells,
                           uint32_t size_cells, struct mmio_window *window)
{
    if (address_cells < 1 || address_cells > 2 || size_cells < 1 || size_cells > 2)
        return -2;
    uint32_t tuple = (address_cells + size_cells) * 4;
    if (length < tuple)
        return -2;
    uint64_t base = 0, size = 0;
    for (uint32_t index = 0; index < address_cells; ++index)
        base = (base << 32) | read_be32(reg + index * 4);
    for (uint32_t index = 0; index < size_cells; ++index)
        size = (size << 32) | read_be32(reg + address_cells * 4 + index * 4);
    if ((base & 0xfffu) != 0 || (size & 0xfffu) != 0)
        return -3;
    if (size < 0x1000u)
        return -4;
    if (base == 0 || base > UINT64_MAX - size)
        return -5;
    window->base = base;
    window->size = size;
    window->found = 1;
    return 1;
}

/* 1 = window found, 0 = tree valid but no host bridge, negative = malformed tree. */
static int fdt_scan(const struct fdt_view *view, struct mmio_window *window)
{
    const uint8_t *structure = view->data + view->off_struct;
    const uint8_t *strings = view->data + view->off_strings;
    uint32_t cursor = 0, depth = 0;
    uint32_t address_cells[FDT_MAX_DEPTH] = {0}, size_cells[FDT_MAX_DEPTH] = {0};
    int is_pci[FDT_MAX_DEPTH] = {0};
    const uint8_t *reg[FDT_MAX_DEPTH] = {0};
    uint32_t reg_length[FDT_MAX_DEPTH] = {0};
    int ended = 0;
    address_cells[0] = size_cells[0] = 2;

    while (cursor + 4 <= view->size_struct) {
        uint32_t token = read_be32(structure + cursor);
        cursor += 4;
        if (token == 1) {
            while (cursor < view->size_struct && structure[cursor] != 0)
                ++cursor;
            if (cursor >= view->size_struct || depth + 1 >= FDT_MAX_DEPTH)
                return -1;
            cursor = (cursor + 4) & ~3u;
            ++depth;
            address_cells[depth] = address_cells[depth - 1];
            size_cells[depth] = size_cells[depth - 1];
            is_pci[depth] = 0;
            reg[depth] = NULL;
            reg_length[depth] = 0;
        } else if (token == 3) {
            if (cursor + 8 > view->size_struct || depth == 0)
                return -1;
            uint32_t length = read_be32(structure + cursor);
            uint32_t name_offset = read_be32(structure + cursor + 4);
            cursor += 8;
            if (length > view->size_struct - cursor || name_offset >= view->size_strings)
                return -1;
            const char *name = (const char *)(strings + name_offset);
            if (memchr(name, 0, view->size_strings - name_offset) == NULL)
                return -1;
            const uint8_t *value = structure + cursor;
            if (strcmp(name, "#address-cells") == 0 && length == 4)
                address_cells[depth] = read_be32(value);
            else if (strcmp(name, "#size-cells") == 0 && length == 4)
                size_cells[depth] = read_be32(value);
            else if (strcmp(name, "compatible") == 0
                    && (name_in_list(value, length, "pci-host-ecam-generic")
                        || name_in_list(value, length, "pci-host-cam-generic")))
                is_pci[depth] = 1;
            else if (strcmp(name, "reg") == 0) {
                reg[depth] = value;
                reg_length[depth] = length;
            }
            cursor = (cursor + length + 3) & ~3u;
        } else if (token == 4) {
            continue;
        } else if (token == 2) {
            if (depth == 0)
                return -1;
            if (is_pci[depth] && reg[depth] != NULL && !window->found) {
                int result = window_from_reg(reg[depth], reg_length[depth],
                                             address_cells[depth - 1], size_cells[depth - 1], window);
                if (result < 0)
                    return result;
            }
            --depth;
        } else if (token == 9) {
            if (depth != 0)
                return -1;
            ended = 1;
            break;
        } else {
            return -1;
        }
    }
    if (!ended)
        return -1;
    return window->found ? 1 : 0;
}

static void probe_fdt(struct mmio_window *window)
{
    struct fdt_view view = {0};
    int opened = fdt_open(&view, "/sys/firmware/fdt");
    if (opened <= 0) {
        fail("FDT", opened == 0 ? "FDT_NOT_EXPORTED" : "FDT_UNREADABLE",
             opened == 0 ? "no /sys/firmware/fdt" : "fdt file could not be read whole");
        return;
    }
    int scanned = fdt_scan(&view, window);
    if (scanned < 0) {
        fail("FDT", scanned == -1 ? "FDT_MALFORMED" : "FDT_PCI_REG_INVALID",
             scanned == -1 ? "structure or header offsets invalid" : "pci reg/address-cells invalid");
        free((void *)view.data);
        return;
    }
    dprintf(1, "UAVF_COMPAT_STAGE FDT PASS bytes=%u version=%u hosts=%s\n",
            (unsigned)view.size, (unsigned)view.version, window->found ? "pci" : "none");
    free((void *)view.data);
}

/* ---- PCI: host bridge window plus enumerated virtio devices. ---- */

struct pci_summary {
    unsigned devices, bridges, virtio;
};

static int attribute_number(int directory, const char *relative, unsigned long *value)
{
    char path[320];
    int length = snprintf(path, sizeof(path), "%s", relative);
    if (length < 0 || (size_t)length >= sizeof(path))
        return 0;
    int fd = openat(directory, path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0)
        return 0;
    char buffer[33];
    ssize_t bytes = read(fd, buffer, sizeof(buffer) - 1);
    close(fd);
    if (bytes <= 0)
        return 0;
    buffer[bytes] = 0;
    char *end = NULL;
    errno = 0;
    unsigned long parsed = strtoul(buffer, &end, 0);
    if (errno != 0 || end == buffer)
        return 0;
    *value = parsed;
    return 1;
}

/* 1 = scanned, 0 = sysfs unavailable, -1 = unreadable attribute. */
static int probe_pci(struct pci_summary *summary)
{
    DIR *pci = opendir("/sys/bus/pci/devices");
    if (pci == NULL)
        return 0;
    int directory = dirfd(pci);
    struct dirent *entry;
    while ((entry = readdir(pci)) != NULL) {
        if (entry->d_name[0] == '.')
            continue;
        char relative[320];
        unsigned long class = 0, vendor = 0;
        int name_length = snprintf(relative, sizeof(relative), "%s/class", entry->d_name);
        if (name_length < 0 || (size_t)name_length >= sizeof(relative)) {
            closedir(pci);
            return -1;
        }
        if (!attribute_number(directory, relative, &class)) {
            closedir(pci);
            return -1;
        }
        name_length = snprintf(relative, sizeof(relative), "%s/vendor", entry->d_name);
        if (name_length < 0 || (size_t)name_length >= sizeof(relative)) {
            closedir(pci);
            return -1;
        }
        if (!attribute_number(directory, relative, &vendor)) {
            closedir(pci);
            return -1;
        }
        ++summary->devices;
        if ((class >> 16) == 0x06)
            ++summary->bridges;
        if (vendor == 0x1af4)
            ++summary->virtio;
    }
    closedir(pci);
    return 1;
}

static void probe_pci_stage(const struct mmio_window *window)
{
    struct pci_summary summary = {0};
    int scanned = probe_pci(&summary);
    if (scanned <= 0) {
        fail("PCI", scanned == 0 ? "PCI_SCAN_UNAVAILABLE" : "PCI_ATTRIBUTE_UNREADABLE",
             scanned == 0 ? "no /sys/bus/pci/devices" : "class/vendor attribute unreadable");
        return;
    }
    if (!window->found) {
        fail("PCI", "PCI_MMIO_WINDOW_ABSENT", "no pci-host compatible node with valid reg");
        return;
    }
    if (summary.devices == 0) {
        fail("PCI", "PCI_DEVICE_ABSENT", "sysfs pci bus enumerated zero devices");
        return;
    }
    if (summary.virtio == 0) {
        fail("PCI", "PCI_VIRTIO_ABSENT", "no vendor 1af4 device on the pci bus");
        return;
    }
    dprintf(1, "UAVF_COMPAT_STAGE PCI PASS devices=%u bridges=%u virtio=%u mmio=0x%llx size=0x%llx\n",
            summary.devices, summary.bridges, summary.virtio,
            (unsigned long long)window->base, (unsigned long long)window->size);
}

/* ---- Virtio block: driver binding and declared device size. ---- */

static int probe_virtio_block(void)
{
    char driver[256];
    ssize_t length = readlink("/sys/class/block/vda/device/driver", driver, sizeof(driver) - 1);
    if (length <= 0) {
        fail("VIRTIO_BLOCK", access("/sys/class/block/vda", F_OK) == 0
             ? "VIRTIO_BLOCK_DRIVER_UNKNOWN" : "VIRTIO_BLOCK_ABSENT",
             "vda driver link could not be resolved");
        return 0;
    }
    driver[length] = 0;
    if (strstr(driver, "virtio_blk") == NULL) {
        fail("VIRTIO_BLOCK", "VIRTIO_BLOCK_WRONG_DRIVER", "vda is not bound to virtio_blk");
        return 0;
    }
    int fd = open("/dev/vda", O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) {
        fail("VIRTIO_BLOCK", "VIRTIO_BLOCK_NODE_ABSENT", "vda has no device node");
        return 0;
    }
    uint64_t bytes = 0;
    int sized = ioctl(fd, BLKGETSIZE64, &bytes) == 0;
    close(fd);
    if (!sized) {
        fail("VIRTIO_BLOCK", "VIRTIO_BLOCK_IOCTL_FAILED", "BLKGETSIZE64 failed");
        return 0;
    }
    if (bytes != BLOCK_BYTES) {
        fail("VIRTIO_BLOCK", "VIRTIO_BLOCK_SIZE_MISMATCH", "device size is not the probe image");
        return 0;
    }
    dprintf(1, "UAVF_COMPAT_STAGE VIRTIO_BLOCK PASS driver=virtio_blk bytes=%llu\n",
            (unsigned long long)bytes);
    return 1;
}

/* ---- GPT and ESP: bounded table read with CRC and partition bounds. ---- */

static const uint8_t esp_type[16] = {
    0x28, 0x73, 0x2a, 0xc1, 0x1f, 0xf8, 0xd2, 0x11,
    0xba, 0x4b, 0x00, 0xa0, 0xc9, 0x3e, 0xc9, 0x3b
};

static int probe_gpt_esp(int fd, uint64_t disk_bytes)
{
    uint8_t header[512];
    if (!read_fully(fd, header, sizeof(header), 512)) {
        fail("GPT_ESP", "GPT_HEADER_UNREADABLE", "LBA1 read failed");
        return 0;
    }
    if (memcmp(header, "EFI PART", 8) != 0) {
        fail("GPT_ESP", "GPT_SIGNATURE_ABSENT", "LBA1 is not a GPT header");
        return 0;
    }
    uint32_t header_size = read_le32(header + 12);
    if (header_size < 92 || header_size > sizeof(header)) {
        fail("GPT_ESP", "GPT_HEADER_INVALID", "header size outside the GPT sector");
        return 0;
    }
    uint32_t stored_crc = read_le32(header + 16);
    uint8_t copy[512];
    memcpy(copy, header, sizeof(copy));
    memset(copy + 16, 0, 4);
    if (crc32(copy, header_size) != stored_crc) {
        fail("GPT_ESP", "GPT_HEADER_CRC_MISMATCH", "primary header crc32 differs");
        return 0;
    }
    uint64_t table_lba = read_le64(header + 72);
    uint32_t count = read_le32(header + 80), entry_size = read_le32(header + 84);
    uint32_t table_crc = read_le32(header + 88);
    if (count == 0 || count > 128 || entry_size < 128 || entry_size > 1024
            || (uint64_t)count * entry_size > GPT_MAX_TABLE
            || table_lba > disk_bytes / 512
            || (uint64_t)count * entry_size > disk_bytes - table_lba * 512) {
        fail("GPT_ESP", "GPT_GEOMETRY_INVALID", "entry table outside the disk or unsupported");
        return 0;
    }
    static uint8_t table[GPT_MAX_TABLE];
    uint32_t table_bytes = count * entry_size;
    if (!read_fully(fd, table, table_bytes, (off_t)(table_lba * 512))) {
        fail("GPT_ESP", "GPT_ENTRY_TABLE_UNREADABLE", "entry table read failed");
        return 0;
    }
    if (crc32(table, table_bytes) != table_crc) {
        fail("GPT_ESP", "GPT_ENTRY_CRC_MISMATCH", "entry table crc32 differs");
        return 0;
    }
    for (uint32_t index = 0; index < count; ++index) {
        const uint8_t *entry = table + (size_t)index * entry_size;
        if (entry[0] == 0)
            continue;
        if (memcmp(entry, esp_type, sizeof(esp_type)) != 0)
            continue;
        uint64_t first = read_le64(entry + 32), last = read_le64(entry + 40);
        if (first == 0 || last < first || last >= disk_bytes / 512) {
            fail("GPT_ESP", "ESP_PARTITION_OUT_OF_DISK", "ESP extent lies outside the disk");
            return 0;
        }
        uint8_t sector[512];
        if (!read_fully(fd, sector, sizeof(sector), (off_t)(first * 512))) {
            fail("GPT_ESP", "ESP_SECTOR_UNREADABLE", "ESP first sector read failed");
            return 0;
        }
        if (sector[510] != 0x55 || sector[511] != 0xaa
                || (uint16_t)(sector[11] | (sector[12] << 8)) != 512) {
            fail("GPT_ESP", "ESP_FAT_SIGNATURE_MISSING", "ESP sector lacks FAT boot signature");
            return 0;
        }
        dprintf(1, "UAVF_COMPAT_STAGE GPT_ESP PASS entry=%u lba=%llu type=esp fat=512\n",
                index, (unsigned long long)first);
        return 1;
    }
    fail("GPT_ESP", "ESP_ENTRY_ABSENT", "no ESP type GUID in the primary table");
    return 0;
}

static int probe_efi_loader(void)
{
    struct stat info;
    if (stat("/sys/firmware/efi", &info) != 0 || !S_ISDIR(info.st_mode))
        return 0;
    dprintf(1, "UAVF_COMPAT_STAGE EFI_LOADER PASS source=efi-runtime-sysfs\n");
    return 1;
}

static int probe_cpu(void)
{
    long cpus = sysconf(_SC_NPROCESSORS_ONLN);
    if (cpus <= 0) {
        fail("CPU", "CPU_COUNT_UNAVAILABLE", "sysconf online processors failed");
        return 0;
    }
    dprintf(1, "UAVF_COMPAT_CPU online=%ld\n", cpus);
    if (cpus != 1) {
        fail("CPU", "CPU_COUNT_MISMATCH", "guest sees more than the requested single CPU");
        return 0;
    }
    return 1;
}

/* 1 = exercised, 0 = rejected; the code names the first rejection. */
static int exercise_memory(unsigned *code)
{
    long page = sysconf(_SC_PAGESIZE);
    dprintf(1, "UAVF_COMPAT_PAGE_SIZE bytes=%ld\n", page);
    if (page < 4096 || page > 65536 || (page & (page - 1)) != 0) {
        *code = 2;
        return 0;
    }
    struct sysinfo memory;
    if (sysinfo(&memory) != 0) {
        *code = 3;
        return 0;
    }
    uint64_t ram = (uint64_t)memory.totalram * memory.mem_unit;
    if (ram < MIN_GUEST_RAM) {
        *code = 4;
        return 0;
    }
    volatile uint8_t *data = mmap(NULL, MEMORY_BYTES, PROT_READ | PROT_WRITE,
                                  MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (data == MAP_FAILED) {
        *code = 5;
        return 0;
    }
    if (((uintptr_t)data & ((uintptr_t)page - 1)) != 0) {
        munmap((void *)data, MEMORY_BYTES);
        *code = 6;
        return 0;
    }
    size_t pages = MEMORY_BYTES / (size_t)page;
    for (size_t index = 0; index < pages; ++index)
        data[index * (size_t)page] = (uint8_t)(index * 37 + 1);
    int ok = 1;
    for (size_t index = 0; index < pages; ++index)
        ok &= data[index * (size_t)page] == (uint8_t)(index * 37 + 1);
    munmap((void *)data, MEMORY_BYTES);
    if (!ok) {
        *code = 7;
        return 0;
    }
    return 1;
}

/* A witness equal to nonce^0xa5 can only come from a previous boot of this disk. */
static void probe_persistence(int fd, const uint8_t challenge[NONCE_BYTES])
{
    uint8_t witness[NONCE_BYTES];
    if (fd < 0 || !read_fully(fd, witness, sizeof(witness), WITNESS_OFFSET))
        return;
    for (size_t index = 0; index < sizeof(witness); ++index)
        if (witness[index] != (uint8_t)(challenge[index] ^ 0xa5))
            return;
    dprintf(1, "UAVF_COMPAT_PERSISTENCE witness=PASS offset=%d\n", WITNESS_OFFSET);
}

/* Ordered local observations. Every PASS names the fact it observed. */
static void observations(int disk, uint64_t disk_bytes, struct mmio_window *window)
{
    struct utsname kernel;
    if (uname(&kernel) == 0)
        dprintf(1, "UAVF_COMPAT_STAGE LINUX_KERNEL PASS uname=%s\n", kernel.release);
    else
        fail("LINUX_KERNEL", "KERNEL_IDENTITY_UNAVAILABLE", "uname failed");

    probe_fdt(window);
    probe_pci_stage(window);
    probe_virtio_block();
    if (disk < 0)
        fail("GPT_ESP", "GPT_DISK_UNAVAILABLE", "no block device to inspect");
    else
        probe_gpt_esp(disk, disk_bytes);
    probe_efi_loader();
    probe_cpu();
}

static int transfer(int fd, void *buffer, size_t count, int sending)
{
    uint8_t *cursor = buffer;
    while (count) {
        ssize_t bytes = sending ? send(fd, cursor, count, MSG_NOSIGNAL)
                                : recv(fd, cursor, count, 0);
        if (bytes < 0 && errno == EINTR)
            continue;
        if (bytes <= 0)
            return 0;
        cursor += bytes;
        count -= (size_t)bytes;
    }
    return 1;
}

static int exercise_media_transport(int client)
{
    /* Production UIN1 records, sent over the authenticated diagnostic socket. */
    uint8_t expected[][16] = {
        {'U','I','N','1',1,0,0,0,29,0,0,0,17,0,0,0},
        {'U','I','N','1',3,1,0,0,'a',0,0,0,0,0,0,0},
        {'U','I','N','1',3,0,0,0,'a',0,0,0,0,0,0,0}
    };
    uint8_t records[sizeof(expected)];
    if (!transfer(client, records, sizeof(records), 0))
        return 0;
    char input_ack[] = "UACK";
    if (memcmp(records, expected, sizeof(expected)) != 0)
        input_ack[1] = 'E';
    if (!transfer(client, input_ack, 4, 1))
        return 0;

    /* Production UAVF header and deterministic stereo PCM at 48 kHz. */
    uint8_t header[16] = {'U','A','V','F',1,0,2,0,0x80,0xbb,0,0,1,0,0,0};
    int16_t samples[960][2];
    for (size_t frame = 0; frame < 960; ++frame) {
        samples[frame][0] = (int16_t)(((int)(frame % 96) - 48) * 32);
        samples[frame][1] = (int16_t)-samples[frame][0];
    }
    return transfer(client, header, sizeof(header), 1)
           && transfer(client, samples, sizeof(samples), 1);
}

static int stage_renderer_cpuinfo(void)
{
    FILE *source = fopen("/proc/cpuinfo", "re");
    if (!source)
        return 0;
    char *line = NULL;
    size_t capacity = 0;
    int ok = 0;
    while (getline(&line, &capacity, source) >= 0) {
        if (strncmp(line, "Features", 8) != 0 || !strchr(line, ':'))
            continue;
        /* Keep only the guest's advertised ISA features, as in the Live desktop. */
        int fd = open("/renderer-runtime/llvm.cpuinfo",
                      O_WRONLY | O_CREAT | O_TRUNC | O_NOFOLLOW | O_CLOEXEC, 0444);
        if (fd >= 0) {
            ok = dprintf(fd, "processor : 0\n%sCPU architecture : 8\n", line) >= 0;
            close(fd);
        }
        break;
    }
    free(line);
    fclose(source);
    return ok;
}

static int enter_renderer_runtime(void)
{
    return chroot("/renderer-runtime") == 0 && chdir("/") == 0
        && setgroups(0, NULL) == 0 && setgid(65534) == 0 && setuid(65534) == 0;
}

static uint32_t exercise_renderer(int softpipe)
{
    if (access("/renderer-runtime/usr/bin/python3.12", X_OK) != 0)
        return 1;
    if (!softpipe && !stage_renderer_cpuinfo())
        return 2;
    pid_t pid = fork();
    if (pid < 0)
        return 3;
    if (pid == 0) {
        if (!enter_renderer_runtime())
            _exit(3);
        const char *path = "/usr/bin/python3.12";
        char *const argv[] = {(char *)path, "-I", "-S", "/uavf-renderer-proof.py",
                              softpipe ? "--require-softpipe" : "--require-llvmpipe", NULL};
        char *const env[] = {"LC_ALL=C", "LIBGL_ALWAYS_SOFTWARE=1",
                             softpipe ? "GALLIUM_DRIVER=softpipe" : "GALLIUM_DRIVER=llvmpipe",
                             "LLVM_CPUINFO=/llvm.cpuinfo", "MESA_SHADER_CACHE_DISABLE=true", NULL};
        signal(SIGALRM, SIG_DFL);
        alarm(10);
        execve(path, argv, env);
        _exit(3);
    }
    int status;
    while (waitpid(pid, &status, 0) < 0) {
        if (errno != EINTR)
            return 3;
    }
    if (WIFEXITED(status))
        return WEXITSTATUS(status) == 0 ? 0 : WEXITSTATUS(status) == 3 ? 3 : 4;
    if (WIFSIGNALED(status))
        return 0x100U + (uint32_t)WTERMSIG(status);
    return 3;
}

static int exercise_avc_transport(int client)
{
    const char path[] = "/uavf-h264-proof";
    int output = (int)syscall(SYS_memfd_create, "uavf-avc-proof", MFD_CLOEXEC);
    uint32_t length = 0;
    uint8_t payload[4096];
    if (output >= 0) {
        pid_t pid = fork();
        if (pid == 0) {
            char *const argv[] = {(char *)path, NULL};
            char *const env[] = {"LC_ALL=C", NULL};
            if (!enter_renderer_runtime() || dup2(output, STDOUT_FILENO) < 0)
                _exit(1);
            signal(SIGALRM, SIG_DFL);
            alarm(5);
            execve(path, argv, env);
            _exit(1);
        }
        int status;
        pid_t finished = -1;
        if (pid > 0) {
            do {
                finished = waitpid(pid, &status, 0);
            } while (finished < 0 && errno == EINTR);
        }
        off_t bytes = lseek(output, 0, SEEK_END);
        if (finished > 0 && WIFEXITED(status) && WEXITSTATUS(status) == 0
                && bytes > 0 && bytes <= (off_t)sizeof(payload)
                && read_fully(output, payload, (size_t)bytes, 0))
            length = (uint32_t)bytes;
        close(output);
    }
    return transfer(client, &length, sizeof(length), 1)
        && (!length || transfer(client, payload, length, 1));
}

/* A proved guest connection may run each check once, then request poweroff. */
static int serve_probe_steps(int client)
{
    int rendered = 0, fallback = 0, media = 0, avc = 0;
    for (int step = 0; step < 5; ++step) {
        char command[8];
        if (!transfer(client, command, sizeof(command), 0))
            return 0;
        if (memcmp(command, "UACSTOP2", sizeof(command)) == 0)
            return 1;
        if (!rendered && memcmp(command, "UACGFX01", sizeof(command)) == 0) {
            rendered = 1;
            uint32_t status = exercise_renderer(0);
            if (!transfer(client, &status, sizeof(status), 1))
                return 0;
        } else if (!fallback && memcmp(command, "UACGFX02", sizeof(command)) == 0) {
            fallback = 1;
            uint32_t status = exercise_renderer(1);
            if (!transfer(client, &status, sizeof(status), 1))
                return 0;
        } else if (!media && memcmp(command, "UACIO001", sizeof(command)) == 0) {
            media = 1;
            if (!exercise_media_transport(client))
                return 0;
        } else if (!avc && memcmp(command, "UACAVC01", sizeof(command)) == 0) {
            avc = 1;
            if (!exercise_avc_transport(client))
                return 0;
        } else {
            return 0;
        }
    }
    return 0;
}

static int load_vsock_modules(void)
{
    static const char *const modules[] = {
        "/modules/vsock.ko",
        "/modules/vmw_vsock_virtio_transport_common.ko",
        "/modules/vmw_vsock_virtio_transport.ko"
    };
    for (size_t i = 0; i < sizeof(modules) / sizeof(modules[0]); ++i) {
        int fd = open(modules[i], O_RDONLY | O_CLOEXEC);
        int result = fd < 0 ? -1 : syscall(SYS_finit_module, fd, "", 0);
        int error = errno;
        if (fd >= 0)
            close(fd);
        if (result < 0 && error != EEXIST) {
            dprintf(1, "UAVF_COMPAT_MODULE_ERROR path=%s errno=%d\n", modules[i], error);
            fail("VSOCK", "VSOCK_MODULE_LOAD_FAILED", "finit_module rejected a vsock module");
            return 0;
        }
    }
    return 1;
}

static int storage_proof(int fd, uint64_t disk_bytes, const uint8_t challenge[NONCE_BYTES])
{
    if (disk_bytes != BLOCK_BYTES) {
        fail("STORAGE", "STORAGE_SIZE_MISMATCH", "block device is not the probe image");
        return 0;
    }
    uint8_t actual[NONCE_BYTES], expected[NONCE_BYTES];
    if (!read_fully(fd, actual, sizeof(actual), CHALLENGE_OFFSET)) {
        fail("STORAGE", "STORAGE_READ_FAILED", "challenge read failed");
        return 0;
    }
    if (memcmp(actual, challenge, sizeof(actual)) != 0) {
        fail("STORAGE", "STORAGE_CHALLENGE_CHANGED", "challenge changed during the run");
        return 0;
    }
    for (size_t index = 0; index < sizeof(expected); ++index)
        expected[index] = challenge[index] ^ 0xa5;
    if (!write_fully(fd, expected, sizeof(expected), WITNESS_OFFSET)) {
        fail("STORAGE", "STORAGE_WRITE_FAILED", "witness write failed");
        return 0;
    }
    if (fdatasync(fd) != 0) {
        fail("STORAGE", "STORAGE_SYNC_FAILED", "fdatasync failed");
        return 0;
    }
    if (!read_fully(fd, actual, sizeof(actual), WITNESS_OFFSET)) {
        fail("STORAGE", "STORAGE_READBACK_FAILED", "witness readback failed");
        return 0;
    }
    if (memcmp(actual, expected, sizeof(actual)) != 0) {
        fail("STORAGE", "STORAGE_READBACK_MISMATCH", "witness readback differs");
        return 0;
    }
    dprintf(1, "UAVF_COMPAT_DISK proof=PASS offset=%d bytes=%d\n",
            WITNESS_OFFSET, NONCE_BYTES);
    return 1;
}

int main(void)
{
    mount("devtmpfs", "/dev", "devtmpfs", 0, NULL);
    mount("proc", "/proc", "proc", 0, NULL);
    mount("sysfs", "/sys", "sysfs", 0, NULL);
    int console = open("/dev/console", O_WRONLY | O_CLOEXEC);
    if (console >= 0) {
        dup2(console, STDOUT_FILENO);
        dup2(console, STDERR_FILENO);
        if (console > STDERR_FILENO)
            close(console);
    }
    dprintf(STDOUT_FILENO, "UAVF_COMPAT_KERNEL_BOOTED\n");

    struct report result = {.magic = {'U', 'A', 'C', '1'}};
    struct mmio_window window = {0};
    uint8_t challenge[NONCE_BYTES] = {0};
    int disk = open("/dev/vda", O_RDWR | O_CLOEXEC | O_NOFOLLOW);
    uint64_t disk_bytes = 0;
    if (disk < 0) {
        fail("STORAGE", "STORAGE_OPEN_FAILED", "no /dev/vda for the probe image");
    } else if (ioctl(disk, BLKGETSIZE64, &disk_bytes) != 0) {
        fail("STORAGE", "STORAGE_SIZE_UNAVAILABLE", "BLKGETSIZE64 failed");
    } else if (!read_fully(disk, challenge, sizeof(challenge), CHALLENGE_OFFSET)) {
        fail("STORAGE", "STORAGE_READ_FAILED", "challenge read failed before observation");
    }
    observations(disk >= 0 ? disk : -1, disk_bytes, &window);
    int memory_ok = 0;
    unsigned memory_code = 0;
    if (exercise_memory(&memory_code)) {
        memory_ok = 1;
        result.flags |= MEMORY_OK;
    } else {
        switch (memory_code) {
        case 2: fail("MEMORY", "MEMORY_PAGE_SIZE_INVALID", "guest page size is not 4-64 KiB power of two"); break;
        case 3: fail("MEMORY", "MEMORY_SYSINFO_UNAVAILABLE", "sysinfo failed"); break;
        case 4: fail("MEMORY", "MEMORY_INSUFFICIENT", "guest total RAM below 96 MiB"); break;
        case 5: fail("MEMORY", "MEMORY_ALLOCATION_FAILED", "64 MiB anonymous mapping failed"); break;
        case 6: fail("MEMORY", "MEMORY_ALIGNMENT_INVALID", "mapping is not page aligned"); break;
        default: fail("MEMORY", "MEMORY_PATTERN_MISMATCH", "page pattern did not read back"); break;
        }
    }
    struct sysinfo memory;
    if (sysinfo(&memory) == 0)
        result.ram_bytes = (uint64_t)memory.totalram * memory.mem_unit;
    dprintf(1, "UAVF_COMPAT_MEMORY flags=%u bytes=%llu\n",
            result.flags, (unsigned long long)result.ram_bytes);
    int known_challenge = 1;
    int nonzero = 0, all_ones = 1;
    for (size_t index = 0; index < NONCE_BYTES; ++index) {
        nonzero |= challenge[index] != 0;
        all_ones &= challenge[index] == 0xff;
    }
    if (!nonzero || all_ones) {
        known_challenge = 0;
        fail("STORAGE", "STORAGE_CHALLENGE_ABSENT", "host nonce is absent from the image");
    }
    int storage_ok = 0;
    if (disk >= 0 && known_challenge) {
        /* Read the pre-boot witness first: this boot then overwrites it. */
        probe_persistence(disk, challenge);
        storage_ok = storage_proof(disk, disk_bytes, challenge);
    }
    if (storage_ok)
        result.flags |= DISK_OK;
    if (disk >= 0)
        close(disk);

    dprintf(1, "UAVF_COMPAT_STAGE LINUX_USERSPACE PASS init=compat125-v1 pid=1\n");

    if (!load_vsock_modules()) {
        for (;;)
            pause();
    }
    const struct sockaddr_vm address = {
        .svm_family = AF_VSOCK, .svm_port = PORT, .svm_cid = VMADDR_CID_ANY
    };
    int listener = socket(AF_VSOCK, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (listener < 0 || bind(listener, (const void *)&address, sizeof(address)) != 0
            || listen(listener, 1) != 0) {
        dprintf(STDOUT_FILENO, "UAVF_COMPAT_VSOCK_ERROR=%d\n", errno);
        fail("VSOCK", "VSOCK_LISTEN_FAILED", "af_vsock bind or listen failed");
        for (;;)
            pause();
    }
    if (access("/renderer-runtime/usr/bin/python3.12", X_OK) == 0)
        dprintf(STDOUT_FILENO, "UAVF_COMPAT_RENDERER_V1\nUAVF_COMPAT_SOFTPIPE_V1\n");
    if (access("/renderer-runtime/uavf-h264-proof", X_OK) == 0)
        dprintf(STDOUT_FILENO, "UAVF_COMPAT_AVC_V1\n");
    dprintf(STDOUT_FILENO, "UAVF_COMPAT_IO_V1\nUAVF_COMPAT_VSOCK_READY\n");
    for (;;) {
        struct sockaddr_vm peer = {0};
        socklen_t size = sizeof(peer);
        int client = accept4(listener, (void *)&peer, &size, SOCK_CLOEXEC);
        if (client < 0)
            continue;
        const struct timeval timeout = {.tv_sec = 5};
        setsockopt(client, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout));
        setsockopt(client, SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof(timeout));
        uint8_t received[NONCE_BYTES];
        if (peer.svm_cid != VMADDR_CID_HOST
                || !transfer(client, received, sizeof(received), 0)) {
            close(client);
            continue;
        }
        if (memcmp(received, challenge, sizeof(received)) != 0) {
            fail("VSOCK", "VSOCK_NONCE_MISMATCH", "host nonce differs from the imaged challenge");
            close(client);
            continue;
        }
        memcpy(result.nonce, received, sizeof(result.nonce));
        /* Flags describe this boot's completed proofs; nothing is re-inferred here. */
        result.flags = (memory_ok ? MEMORY_OK : 0) | (storage_ok ? DISK_OK : 0);
        if (transfer(client, &result, sizeof(result), 1) && serve_probe_steps(client)) {
            dprintf(1, "UAVF_COMPAT_ORDERLY_POWEROFF\n");
            sync();
            reboot(RB_POWER_OFF);
            dprintf(1, "UAVF_COMPAT_POWEROFF_ERROR errno=%d\n", errno);
            fail("SHUTDOWN", "SHUTDOWN_POWEROFF_FAILED", "reboot returned without powering off");
        }
        close(client);
    }
}
