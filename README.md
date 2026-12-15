# TV Audio

AirPlay audio receiver for Android TV 8.1 and later. This fork builds a 32-bit ARM APK and has been developed on Android TV 9. It supports classic AirPlay, AirPlay 2 audio with a PTP timing relay, album artwork, optional animated covers, synchronized lyrics, and remote playback controls.

## Setup

Install the APK with ADB and open **TV Audio**. Choose the receiver from the AirPlay picker on the sender. New installations advertise the TV's model name by default; the advertised name remains configurable. Existing installations retain their saved receiver name so an upgrade preserves discovery and any relay configuration.

TV Audio captures the sender's title, artist, and album information for the now-playing screen. Online lyrics and motion artwork are on by default; both can be switched off from their respective menus. Lyrics lookup uses LRCLIB. Motion artwork uses the Apple Music catalog. You can also import an LRC file from `Download` or `Download/TV Audio`.

## Optional video and classic AirPlay

Open the gear icon for **AirPlay-Video** and **AirPlay 1 (klassisch)**. Both start off. Classic mode replaces the AirPlay 2 audio endpoint while selected. For mirroring and direct video from compatible apps, install the separately built [TV Audio Video component](video/README.md).

## Multiroom

AirPlay 2 needs a synchronized PTP clock. This build can run NQPTP as the Android app user on unprivileged ports. See the [PTP relay configuration](relay/README.md) for both deployment models: a routed gateway that only translates the destination port, and an automatic one for a flat network that takes the receiver's address over with ARP spoofing. Once AirPlay 2 playback works on the TV, select the TV and another AirPlay 2 speaker together on the sender.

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
