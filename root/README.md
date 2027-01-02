# AirPlay 2 without a host relay: local PTP redirect on the TV

TV Audio / Shairport Sync implements AirPlay 2 together with NQPTP, and NQPTP
listens on the unprivileged UDP ports **1319/1320** on these TVs, which keep
ports below 1024 from apps. An AirPlay 2
sender, however, sends its PTP packets unicast to the receiver on **319/320**.
Without a relay they never reach NQPTP.

Both approaches described here solve this **on the TV itself**: the TV obtains
root for the current boot session only (RAM-only, no flashing, no firmware
change) and installs local iptables rules:

```sh
/system/bin/iptables  -t nat -A PREROUTING -i wlan0 -p udp --dport 319 -j REDIRECT --to-ports 1319
/system/bin/iptables  -t nat -A PREROUTING -i wlan0 -p udp --dport 320 -j REDIRECT --to-ports 1320
/system/bin/ip6tables -t nat -A PREROUTING -i wlan0 -p udp --dport 319 -j REDIRECT --to-ports 1319
/system/bin/ip6tables -t nat -A PREROUTING -i wlan0 -p udp --dport 320 -j REDIRECT --to-ports 1320
```

Both families are installed idempotently (`-C || -A`); the MiTV trigger
verifies IPv4 **and** IPv6 in its marker, while the Bravia stub applies the
IPv6 rules best-effort. Note that the BRAVIA ATV3 kernel 4.9.125 is built
without `CONFIG_IP6_NF_NAT`, so only IPv4 rules can take effect there; IPv6
REDIRECT is active on the MiTV.

The sender's PTP packets now arrive directly at the TV and are handed to NQPTP
there. The relay on a gateway/Raspberry Pi (`../relay/`) is no longer needed;
the rules are idempotent (`-C || -A`).

| Device | Root path | Notes |
| --- | --- | --- |
| [Sony BRAVIA 4K GB ATV3](bravia/README.md) | CVE-2022-22706 (Mali `kbase` page-cache write) | SELinux stays `Enforcing`; root is only a short-lived `dumpstate` context |
| [Xiaomi MiTV-MSSP3](mitv/README.md) | GhostLock CVE-2026-43499 (futex PI UAF) | SELinux becomes `Permissive`; helper + trigger run as app processes |

Both variants are re-applied on every boot by a small app (`auto-root/` in each
subdirectory) via `BOOT_COMPLETED`; no host or external ADB is required. After
a reboot page-cache patches, kernel creds, SELinux state and iptables rules are
gone and the app sets everything up again.

## Security and repository hygiene

- **No keys in the repository:** neither ADB private keys nor signing keystores
  or built APKs are checked in (`.gitignore` in the subdirectories). The Bravia
  auto-root app needs your own ADB key authorized on the TV placed locally at
  `bravia/auto-root/assets/adbkey`; it is embedded into the APK and must not be
  committed.
- The exploits are **build-specific**: fingerprint, kernel version and offset
  tables must match exactly. Use only on your own devices with the listed
  builds.
- A lost race or a wrong kernel version can panic the kernel. The apps record
  their attempt state before the risky step and throttle retries so a fast
  reboot loop cannot form.
- The devices stay at stock settings; there is no Magisk/KernelSU and no `su`
  installation.

## Layout

- `bravia/` – CVE-2022-22706 tools, `stub2.hex` (constructor hijack) and the
  auto-root app for Android TV 9 (MT5891, kernel 4.9.125).
- `mitv/` – GhostLock port for Xiaomi MiTV-MSSP3 (machuca, PI.4663, kernel
  4.9.118+, MStar M7322), including the order-0 `mm_struct` adaptation,
  self-root and the auto-root app.

## Relation to the rest of the repository

This directory complements `../relay/`: `relay/` describes host relays
(gateway-based or L2/ARP), `root/` describes the local redirect on the TV
itself. The AirPlay 2 receiver app remains `../app/`; the TV must run the TV
Audio receiver (`local.bravia.airplay`, i.e. Shairport/NQPTP) or an equivalent
receiver exposing NQPTP on 1319/1320.
