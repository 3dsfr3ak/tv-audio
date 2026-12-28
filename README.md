# TV Audio

AirPlay audio receiver for Android 8.1 and later, including Android TV and tablets. This fork builds a universal ARM APK (ARMv7 and ARM64) and has been developed on Android TV 9. It supports classic AirPlay, AirPlay 2 audio with a PTP timing relay, album artwork, optional animated covers, synchronized lyrics, and remote playback controls.

## Setup

Install the APK with ADB and open **TV Audio**. Choose the receiver from the AirPlay picker on the sender. New installations advertise the TV's model name by default; the advertised name remains configurable. Existing installations retain their saved receiver name so an upgrade preserves discovery and any relay configuration.

TV Audio captures the sender's title, artist, and album information for the now-playing screen. Online lyrics and motion artwork are on by default; both can be switched off from their respective menus. Lyrics lookup uses LRCLIB. Motion artwork uses the Apple Music catalog. You can also import an LRC file from `Download` or `Download/TV Audio`.

## Audio latency compensation

`audio_backend_latency_offset_in_seconds` compensates a fixed per-device audio-path delay so a TV stays in sync with other AirPlay 2 receivers (negative values advance playback). It is available as **Audio-Versatz (Sekunden)** in the TV settings and through the `audio_backend_latency_offset_in_seconds` setting.

| Device | Audio output | Tuned value (seconds) |
| --- | --- | --- |
| Sony BRAVIA 4K GB ATV3 | HDMI ARC soundbar | -0.150 |
| Xiaomi MiTV-MSSP3 | TV speakers (no soundbar) | -0.100 |
| iPad (6th generation) | Bluetooth speaker | -0.250 |

## Optional video and classic AirPlay

Open the gear icon for **AirPlay-Video** and **AirPlay 1 (klassisch)**. Both start off. Classic mode replaces the AirPlay 2 audio endpoint while selected. For mirroring and direct video from compatible apps, install the separately built [TV Audio Video component](video/README.md).

## Multiroom

AirPlay 2 needs a synchronized PTP clock. This build can run NQPTP as the Android app user on unprivileged ports. See the [PTP relay configuration](relay/README.md) for both deployment models: a routed gateway that only translates the destination port, and an automatic one for a flat network that takes the receiver's address over with ARP spoofing. Once AirPlay 2 playback works on the TV, select the TV and another AirPlay 2 speaker together on the sender.

For setups where the TV itself can be rooted for the current boot session (RAM-only, no firmware change), [`root/`](root/README.md) documents local `iptables` REDIRECT rules on the receiver for the Sony BRAVIA ATV3 and the Xiaomi MiTV-MSSP3, removing the need for a separate relay host.

### NQPTP port

Senders always send PTP to UDP 319 and 320, but Android normally keeps ports below 1024 from apps. **Zeitsynchronisation (PTP-Ports)** in the settings, or `nqptp_port_base` through adb, chooses where NQPTP listens:

| Value | Ports | Use |
| --- | --- | --- |
| `auto` (default) | 319/320 if this device lets the app bind 319, else 1319/1320 | checked at every start |
| `319` | 319/320 | `net.ipv4.ip_unprivileged_port_start` is 319 or lower |
| `1319` | 1319/1320 | needs a redirect or relay from 319/320 |

```sh
adb shell am broadcast -n local.bravia.airplay/com.hkfuertes.shairport.SettingsReceiver -a local.bravia.airplay.CONFIGURE_SETTINGS --es key nqptp_port_base --es value auto
```

`GET_STATUS` reports the ports in use as `nqptp_ports`. No other app can use ports 319 and 320 while the receiver holds them.

## Build

On a Linux host with Podman and the Android signing key you intend to use, run:

```sh
podman build --network=host --target apk \
  --secret id=debug_keystore,src=./debug.keystore \
  -t tv-audio:local .
container=$(podman create tv-audio:local)
podman cp "$container:/work/app/build/outputs/apk/release/app-release.apk" ./tv-audio.apk
podman rm "$container"
```

The build runs the release unit tests and checks JNI compatibility. Keep the signing key outside Git and reuse it for upgrades. An existing installation can be updated with `adb install -r tv-audio.apk` when the signature matches.

## Upstream

TV Audio is based on [Shairport for Android](https://github.com/hkfuertes/shairport-android), which integrates [Shairport Sync](https://github.com/mikebrady/shairport-sync) and [NQPTP](https://github.com/mikebrady/nqptp).
