# Xiaomi MiTV-MSSP3 (machuca): GhostLock port + local PTP redirect

RAM-only root for the **Xiaomi MiTV-MSSP3** (`machuca`) on the exact PI.4663
build, used to redirect the AirPlay 2 PTP packets locally via `iptables` from
UDP 319/320 to the NQPTP ports 1319/1320. No flashing, no firmware change, no
host relay; after a reboot everything is gone and the auto-root app
(`auto-root/`) sets it up again on the next boot.

## Target device (must match exactly)

| Field | Value |
| --- | --- |
| Device | Xiaomi MiTV-MSSP3 (`machuca`), MStar M7322, 4× Cortex-A53 |
| Build | `Xiaomi/machuca/machuca:9/PI/4663:user/release-keys` |
| Kernel | `Linux version 4.9.118+ (jenkins@c3-mitv-bsp-build04.bj) #2 SMP PREEMPT Wed Sep 2 04:30:18 CST 2020` |
| Kernel base | `0xffffff8008080000`, no KASLR, 4 KiB pages, `VA_BITS=39`, PAN on, no KPTI |
| Userspace | 32-bit only (`ro.product.cpu.abilist=armeabi-v7a,armeabi`), 64-bit syscall ABI present in the kernel |
| Receiver | TV Audio (`local.bravia.airplay`) + `libnqptp.so` listening on 1319/1320 |

The exploit is **build-specific**: the kernel image, symbols and structure
offsets were reconstructed from the matching boot image (`boot_PI4663.img`). Do
not use it on another build or device.

## Vulnerability: GhostLock (CVE-2026-43499)

In the error/deadlock rollback of the futex PI requeue
(`rt_mutex_start_proxy_lock`), `remove_waiter()` updates the wrong task's
`pi_blocked_on`: it clears `current->pi_blocked_on = NULL` instead of
`waiter->task->pi_blocked_on = NULL`. During `FUTEX_CMP_REQUEUE_PI` with a
deadlock (the waiter holds `f_pi_chain`, the owner blocks on it),
`remove_waiter()` runs in the requeuer thread while the `rt_mutex_waiter` lives
on the waiter thread's kernel stack. The waiter's `pi_blocked_on` keeps pointing
at that stale stack waiter. After a signal return (`rt_sigreturn`) the same
kernel stack frame is reused; a crafted VFP signal frame writes forged waiter
data there. A subsequent `sched_setattr(waiter_tid, nice)` starts
`rt_mutex_adjust_prio_chain`, which turns the forged waiter into `rb_erase()`
writes: `ashmem_misc.fops` is redirected to a fake `file_operations` table in
the reclaimed `mm_struct` slab page. The resulting `/dev/ashmem` fd exposes
`configfs_read_file`/`configfs_write_file` and therefore arbitrary kernel
read/write.

The code in `exploit/` is based on the validated GhostLock port for NVIDIA
Shield 9.2.4 (arm64, 4.9.141) and adapted for the MiTV.

## MiTV-specific adaptations (what is different here)

### 1. The `mm_struct` slab is order 0, not order 2

Every KernelSnitch leak on the MiTV sat on the `0x340` grid inside a **4 KiB
page** (offsets `0x000/0x340/0x680/0x9c0`, 4 objects per page), not on a
16 KiB order-2 page like on the Shield. The whole payload (fake `fops`,
`rt_mutex`, `task_struct` fields) therefore had to fit into a **single 4 KiB
page**:

```
FOPS_OFF=0x000  (up to 0xd8)   LOCK_OFF=0x100   W0_OFF=0x140
FAKE_TASK_OFF=0x200 (up to +0x6c8)   SCRATCH_OFF=0xa00
```

### 2. Order-0 reclaim (`src/util.c`: `prepare_kernel_page_order0`)

- The 64-bit helper pins itself to CPU 0, calls `prctl(PR_SET_DUMPABLE,1)`
  (otherwise `/proc/<pid>/mem` fails with `EACCES`), forks holder children
  around a dedicated leak child that measures the KernelSnitch collisions in
  its own `mm`. The leak child is pinned via `/proc/<pid>/mem` and exits.
- After the leak (`leaked & ~0xfff`) all holder `memfd`s are closed, the leak
  `memfd` last: SLUB discards the empty order-0 slab page synchronously onto
  the per-CPU PCP list. A reserve of drainer `memfd`s forces
  `unfreeze_partials()` of the `mm_struct` cache (cpu_partial=13) before/after
  so the target page is guaranteed to be freed.
- Spray: Unix stream messages of **0x1e80 bytes** = 0xe80-byte linear SKB head
  + a **0x1000-byte order-0 frag page** (the payload). 512 sends with identical
  content; the first send after the free takes the most recently freed PCP
  page.
- KernelSnitch is not usable in the 32-bit trigger (see 3.); it runs in the
  64-bit helper (`reclaim64`), which writes the base page address to a file and
  keeps the payload page pinned through its open sockets.

### 3. 32-bit compat stack + VFP sigreturn stamp

The trigger runs as a 32-bit static binary (`trigger32`):
`compat_sys_futex` (0x80) → `do_futex` (0x130) → `futex_wait_requeue_pi`
(0x190) places the `rt_mutex_waiter` at **`S-0x278`**.
`compat_sys_sigreturn` → `compat_restore_sigframe` →
`compat_restore_vfp_context` copies the 32 VFP registers to `S-0x290`; the
waiter begins at offset `0x18` = **D3**. `D3..D12` carry the ten waiter qwords
(`tree_entry`, `pi_tree_entry`, `task`, `lock`, `prio`, `deadline`). Before
`tgkill`, D3..D12 are loaded; the signal frame transports them through the
handler and the restorer writes them back onto the kernel stack.

Executing `mrrc p15,1,c14` (CNTVCT) at 32-bit EL0 raises `SIGILL` on this
kernel, so a 32-bit KernelSnitch is not possible; hence the split into a 64-bit
helper and a 32-bit trigger. (`build.sh` also builds a `ghost32` for
debugging.)

- Stamped waiter: `prio=130` (the task priority is 120 because of the PI chain,
  so `rt_mutex_adjust_prio` does not early-out), `lock=fake_lock`.
- `rb_erase` in chain step [7]/[11] writes `fake_fops` into
  `ashmem_misc.fops` (both aliases: image and direct map).
- The app environment inherits a blocked signal mask from Android/ART
  (`SIGUSR1` etc.); the trigger resets it with
  `sigprocmask(SIG_SETMASK, empty)`. Otherwise the waiter stays blocked in
  `futex_wait_requeue_pi`.

### 4. Configfs primitive and self-root

- `fake_fops`: `read=configfs_read_file`, `write=configfs_write_file`,
  `ioctl/ioctl_compat=ashmem_ioctl/ashmem_ioctl_compat`,
  `mmap/open/release` = original ashmem handlers. While `/dev/ashmem` is open,
  `file->private_data` is the `ashmem_area`; its name field is overwritten via
  the `ASHMEM_SET_NAME` ioctl with a forged `struct configfs_buffer`.
  `pread64`/`pwrite64` on the fd then become arbitrary kernel read/write
  (`configfs_read_once`, `configfs_write_once`,
  `configfs_write_bounded_zero_tail`).
- Self-root: the app starts `trigger32` as `untrusted_app` (uid 10080). The
  trigger finds its own task, writes the eight IDs (uid/gid/suid/sgid/euid/
  egid/fsuid/fsgid = 0), `securebits` and the five capability words (full caps,
  76 bytes) into `cred`, and sets `selinux_enforcing=0`. It then executes
  `/system/bin/sh -c` as uid 0, which adds the two `iptables` and the two
  `ip6tables` REDIRECT rules and writes `iptables_result.txt` containing
  `boot_id`, an `ipv4:` section (`iptables -t nat -S PREROUTING`) and an
  `ipv6:` section (`ip6tables -t nat -S PREROUTING`). Afterwards
  `ashmem_misc.fops` is restored to `ashmem_fops`.
- **`selinux_enforcing` pitfall:** on this build `enforcing`
  (`0xffffff8009182984`) is followed directly by an 8-byte `kmem_cache`
  pointer (bytes `+4..+7 = 00 8f 00 00`). A normal write with `count=5` would
  zero byte `+5` (0x8f) and corrupt the pointer (panic in
  `selinux_file_alloc_security`). The write therefore uses `count=4` with only
  3 valid source bytes: `copy_from_user` copies 3 bytes and zero-pads the
  fourth; `fill_write_buffer` stores the zero at `+4`, where a `0x00` already
  sits. Bytes `+5..+7` are never touched (`configfs_write_u32_spare_zero` in
  `src/util.c`).
- No SID change: writing the SELinux SID (kernel SID 1) directly into
  `cred->security` turned out to be unreliable on this build (the process died
  on the next syscall); the proven path is uid 0 + caps + `enforcing=0`.

## Building the exploit

Requirements: Android NDK r29 (`ANDROID_NDK`, default `/opt/android-ndk`). The
64-bit and 32-bit static binaries are not checked in:

```sh
cd root/mitv/exploit
ANDROID_NDK=/opt/android-ndk ./build.sh
# produces build/reclaim64 (64-bit helper), build/trigger32, build/ghost32
```

`src/` and `targets/mitv-machuca-pi4663/target.h` contain the offsets for the
PI.4663 build (including `INIT_TASK`, `ASHMEM_MISC_FOPS`, `SELINUX_ENFORCING`,
`RT_MUTEX_*`, `TASK_PI_BLOCKED_ON_OFF=0x6c0`, `FAKE_TASK_*`).

## Automatic on every boot: `auto-root/`

`auto-root/` is the **`local.mitv.root` ("MiTV Root")** app. It is pure Java
and bundles the two ELF binaries as assets (built from `../exploit/build/` and
copied to `auto-root/assets/`; they are in `.gitignore`).

On `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED`:

1. `BootReceiver` → `SetupService` (foreground service, notification).
2. `Setup.run()` checks whether `files/iptables_result.txt` already contains
   the current boot ID and both REDIRECT rules (nothing to do then).
3. Otherwise: extract assets to `files/`, `chmod 755`, start `reclaim64` with
   `gl_base.txt`, wait for the base page (up to 40 s), then start `trigger32`
   with `GHOSTLOCK_FIXED_BASE=1`, `GHOSTLOCK_PAGE_BASE=…`,
   `GHOSTLOCK_ADBD_ROOT_CONFIGFS=1`, `GHOSTLOCK_SELF_ROOT=1`,
   `GHOSTLOCK_MAIN_MAX_ATTEMPTS=1`, `GHOSTLOCK_RESULT_FILE=files/iptables_result.txt`.
   After success (or a 75 s timeout) the helper is killed.
4. Verify the result (boot ID + both rules in both the `ipv4:` and `ipv6:`
   sections of `iptables_result.txt`) and store it in SharedPreferences
   (`mitv_root`). On failure: 5 min cooldown, at most 3
   automatic attempts, then manual via the "Jetzt einrichten" button in the
   app.
5. `last_boot`/`last_ms`/`last_ok`/`fails` are written before the risky step so
   a panic cannot form a fast boot loop.

The app runs in the `untrusted_app` domain (seccomp filter active). On the
MiTV the following was verified there: `fork`/`clone`, `sched_setattr`, `futex`,
`socketpair`/`sendmsg`, `mmap` (96 MB), `mprotect`, 4096 threads with 64 KiB
stacks, `prctl(PR_SET_DUMPABLE,1)` + `/proc/<pid>/mem`, and `execve` of files in
the app data directory. The app needs **no** ADB key and no host.

### Build and install

```sh
cd root/mitv/exploit && ./build.sh
cp build/reclaim64 build/trigger32 ../auto-root/assets/

# build the app in the SDK container (javac/d8/aapt2/apksigner available):
podman run --rm -v "$PWD/root/mitv/auto-root:/work:z" -w /work \
  localhost:fotorahmen-sdk:35 bash build.sh
# -> /work/mitv-root.apk; signing keystore /work/mitv.jks (keep outside git)

adb install -r root/mitv/auto-root/mitv-root.apk
adb shell am start -n local.mitv.root/.MainActivity   # launch once (clear "stopped")
```

After that a reboot is enough: the app sets everything up in ~10 s after
`BOOT_COMPLETED`. The "Jetzt einrichten" button forces an attempt (bypassing the
cooldown).

### Resulting state per boot

- `nat/PREROUTING` on `wlan0` for both `iptables` and `ip6tables`:
  `-p udp --dport 319 -j REDIRECT --to-ports 1319` and `320→1320`. The result
  file contains `ipv4:` and `ipv6:` sections and the app requires both.
- SELinux is `Permissive` until the next reboot (set by the trigger); `adbd`
  stays uid 2000, only the short-lived trigger process is root.
- After a reboot everything is reset and the app sets it up again.

## Limitations and risks

- Only for the exact `machuca` PI.4663 build with this kernel. A wrong
  kernel/build or a lost race can panic the kernel.
- The order-0 reclaim can occasionally fail cleanly (`pre_fops != want`, no
  panic); the app retries according to the cooldown rule.
- SELinux is permissive after a successful setup until reboot (side effect of
  the root path). No Magisk/KernelSU/`su`, no permanent system change.
- KernelSnitch needs a 64-bit address space (64 GiB `mmap`), hence the separate
  64-bit helper; the 32-bit trigger cannot leak on its own.

## Credits / license

`exploit/` is licensed under Apache-2.0 (`exploit/LICENSE`). The port is based
on GhostLock research by NebuSec/CyberMeowfia
(<https://github.com/NebuSec/CyberMeowfia>), the OPPO PCKM00 reference port by
yijiacloud (<https://github.com/yijiacloud/GhostLock-OPPO-PCKM00>), and the
validated NVIDIA Shield TV Pro 9.2.4 port; KernelSnitch is embedded under its
upstream terms. The MiTV adaptations (order-0 `mm_struct`
reclaim, compact payload, 32-bit compat sigreturn stamp, self-root/configfs and
the auto-root app) are part of this directory.
