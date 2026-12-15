# TV Audio Video

The optional video component runs [AirPlayer](https://github.com/seancheung/airplayer) (GPL-3.0) with [UxPlay](https://github.com/FDH2/UxPlay). The build uses a pinned upstream revision and the accompanying integration patch. The component installs separately from TV Audio.

1. Install the TV Audio Video APK and the TV Audio APK, signed with the same debug key.
2. Open TV Audio and enable **Einstellungen → AirPlay-Video** from the gear icon.
3. On the iPhone choose the video endpoint — by default the TV model name with **Video** appended (for example `MiTV-MSSP3 Video`) — from Screen Mirroring or the AirPlay picker in a compatible video app. The name is configurable as `server_name` in the video component's settings. Direct playback uses HLS where the sender and app support it. DRM-protected video is outside this receiver's capabilities.
4. To stop accepting new video connections, turn the switch off. The receiver's power button also stops the video service.

The video endpoint uses TCP 7120. TV Audio continues to provide the separate audio endpoint. **AirPlay 1 (klassisch)** switches that audio endpoint to classic AirPlay and restarts the audio receiver. Both options start disabled.

Run `./video/build.sh /path/to/debug.keystore /path/to/tv-audio-video.apk` on a Linux host with Podman. Use the same keystore as the TV Audio build. The control receiver and video service require the shared signing certificate. The build produces a universal ARM APK (ARMv7 and ARM64) with native libraries aligned for 16 KB page sizes. TV Audio starts the signature-protected video service directly from its running foreground service, which Android 15 and later allow. As a fallback, grant the overlay permission so the control receiver can show a short overlay before starting the service: `adb shell appops set local.tv.audio.video SYSTEM_ALERT_WINDOW allow`.

An experiment with an Apple TV 4K profile, and why macOS still offers only mirroring, is written up in [ERWEITERTER-BILDSCHIRM.md](ERWEITERTER-BILDSCHIRM.md) (German).
