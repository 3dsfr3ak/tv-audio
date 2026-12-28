/*
 * mali_probe - read-only reconnaissance of /dev/mali0 on Sony Bravia ATV3
 * (MT5891, kernel 4.9.125, Mali Midgard r28p0 / UK 11.13).
 *
 * Opens /dev/mali0, asks the kernel driver for its UK version, creates a
 * kbase context, allocates one 0xF-flags region and maps it. Does NOT touch
 * any file page cache or submit jobs.
 */
#define _GNU_SOURCE
#define _FILE_OFFSET_BITS 64
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <unistd.h>

#define KBASE_UK 0x80
#define PAGE 0x1000

struct kbase_version_check { uint16_t major, minor; };
struct kbase_set_flags     { uint32_t create_flags; };
union kbase_alloc {
    struct { uint64_t va_pages, commit_pages, extension, flags; } in;
    struct { uint64_t flags, gpu_va; } out;
};

#define IOCTL_VERSION     _IOWR(KBASE_UK,  0, struct kbase_version_check)
#define IOCTL_SET_FLAGS   _IOW (KBASE_UK,  1, struct kbase_set_flags)
#define IOCTL_MEM_ALLOC   _IOWR(KBASE_UK,  5, union kbase_alloc)

int main(void)
{
    int fd = open("/dev/mali0", O_RDWR | O_CLOEXEC);
    if (fd < 0) { perror("open /dev/mali0"); return 1; }

    struct kbase_version_check vc = { 0, 0 };
    errno = 0;
    int rc = ioctl(fd, IOCTL_VERSION, &vc);
    printf("VERSION_CHECK ioctl=0x%08x rc=%d errno=%d -> major=%u minor=%u\n",
           (unsigned)IOCTL_VERSION, rc, errno, vc.major, vc.minor);

    /* second handshake with the reported values, as userspace would do */
    struct kbase_version_check vc2 = { vc.major, vc.minor };
    errno = 0;
    rc = ioctl(fd, IOCTL_VERSION, &vc2);
    printf("VERSION_CHECK(2) rc=%d errno=%d -> major=%u minor=%u\n",
           rc, errno, vc2.major, vc2.minor);

    struct kbase_set_flags sf = { 0 };
    errno = 0;
    rc = ioctl(fd, IOCTL_SET_FLAGS, &sf);
    printf("SET_FLAGS ioctl=0x%08x rc=%d errno=%d (%s)\n",
           (unsigned)IOCTL_SET_FLAGS, rc, errno, strerror(errno));
    if (rc) return 1;

    void *tracking = mmap(NULL, PAGE, PROT_READ, MAP_SHARED, fd, (off_t)(3ULL << 12));
    printf("tracking mmap=%p errno=%d\n", tracking, errno);
    if (tracking == MAP_FAILED) return 1;

    union kbase_alloc a;
    memset(&a, 0, sizeof a);
    a.in.va_pages = 1;
    a.in.commit_pages = 1;
    a.in.flags = 0xF;
    errno = 0;
    rc = ioctl(fd, IOCTL_MEM_ALLOC, &a);
    printf("MEM_ALLOC ioctl=0x%08x rc=%d errno=%d (%s) gpu_va=0x%llx out.flags=0x%llx\n",
           (unsigned)IOCTL_MEM_ALLOC, rc, errno, strerror(errno),
           (unsigned long long)a.out.gpu_va, (unsigned long long)a.out.flags);
    if (rc) return 1;

    void *m = mmap(NULL, PAGE, PROT_READ | PROT_WRITE, MAP_SHARED, fd, (off_t)a.out.gpu_va);
    printf("region mmap=%p errno=%d\n", m, errno);
    if (m == MAP_FAILED) return 1;
    printf("PROBE OK\n");
    return 0;
}
