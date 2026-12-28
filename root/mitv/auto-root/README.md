# MiTV Auto-Root App

`local.mitv.root` ("MiTV Root") starts a foreground service on
`BOOT_COMPLETED`, extracts the two ELF assets `reclaim64` (AArch64) and
`trigger32` (ARMv7) to `files/`, runs them with `GHOSTLOCK_SELF_ROOT=1`, and
then verifies `files/iptables_result.txt` (current boot ID + both REDIRECT
rules for IPv4 and IPv6). Details, build and retry behaviour are in
[`../README.md`](../README.md).

The actual binaries are not checked in (`.gitignore`): run
`../exploit/build.sh` first and copy `build/reclaim64` and `build/trigger32`
into `assets/`. Keep the signing keystore (`/work/mitv.jks`) outside the
repository.
