package com.hkfuertes.shairport

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.preference.PreferenceManager
import android.provider.Settings
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.net.InetAddress
import java.net.SocketException

/** Setting keys and defaults, shared by the settings screen, the service and adb (SettingsReceiver). */
@Suppress("DEPRECATION") // framework PreferenceManager, like the classic settings screen
object Prefs {
    const val RECEIVER_ENABLED = "receiver_enabled"
    /** AirPlay 2 (multi-room) needs NQPTP; off means classic AirPlay. */
    const val AIRPLAY_2 = "airplay_2"
    const val CLASSIC_AIRPLAY = "classic_airplay"
    const val VIDEO_ENABLED = "video_enabled"
    /** Wake the panel when a session connects; without it a session cannot start in standby. */
    const val WAKE_ON_CONNECT = "wake_on_connect"
    /** Bring the receiver UI to the front as well when waking; off keeps the current screen. */
    const val WAKE_TO_FOREGROUND = "wake_to_foreground"
    const val DEFAULT_SERVER_NAME = "TV Audio"
    /** Default advertised name: the TV's model, so multiple receivers are distinguishable. */
    fun defaultServerName(model: String = Build.MODEL): String =
        model.trim().takeIf(String::isNotEmpty) ?: DEFAULT_SERVER_NAME
    const val SERVER_NAME = "server_name"
    const val MODEL = "model"
    const val START_AT_BOOT = "start_at_boot"
    const val PLAYBACK_MODE = "playback_mode"
    /** When false, AirPlay volume stays inside Shairport and leaves Android's music stream alone. */
    const val LINK_STREAM_VOLUME = "link_stream_volume"
    /** Fixed output/path delay compensation in seconds; negative advances playback. */
    const val AUDIO_BACKEND_LATENCY_OFFSET_IN_SECONDS = "audio_backend_latency_offset_in_seconds"
    const val DEFAULT_AUDIO_BACKEND_LATENCY_OFFSET_IN_SECONDS = "0"
    const val MAX_AUDIO_LATENCY_OFFSET_SECONDS = 1.0
    /**
     * NQPTP's two UDP ports: [NQPTP_PORTS_AUTO], "319" (319/320, where senders send) or "1319"
     * (1319/1320, which needs a redirect from 319/320).
     */
    const val NQPTP_PORT_BASE = "nqptp_port_base"
    const val NQPTP_PORTS_AUTO = "auto"
    private const val PTP_PORT_BASE = 319
    private const val REDIRECTED_PORT_BASE = 1319
    /** The sender's track as a media notification (NowPlaying.kt); no engine restart. */
    const val NOW_PLAYING = "now_playing"
    const val LYRICS_OFFSET = "lyrics_offset"
    const val MOTION_ARTWORK = "motion_artwork"
    const val LRCLIB_ENABLED = "lrclib_enabled"

    /** What classic AirPlay advertises: the model choice only applies to AirPlay 2. */
    const val GENERIC_MODEL = "ShairportSync"

    /** Typed as the settings screen stores them (EditTextPreference keeps Strings). */
    fun defaults(context: Context): Map<String, Any> = mapOf(
        RECEIVER_ENABLED to true,
        AIRPLAY_2 to true,
        CLASSIC_AIRPLAY to false,
        VIDEO_ENABLED to false,
        WAKE_ON_CONNECT to true,
        WAKE_TO_FOREGROUND to true,
        SERVER_NAME to defaultServerName(),
        MODEL to GENERIC_MODEL, // HomePod models can't be added to the Home app
        START_AT_BOOT to true,
        PLAYBACK_MODE to "stereo",
        LINK_STREAM_VOLUME to true,
        AUDIO_BACKEND_LATENCY_OFFSET_IN_SECONDS to DEFAULT_AUDIO_BACKEND_LATENCY_OFFSET_IN_SECONDS,
        NQPTP_PORT_BASE to NQPTP_PORTS_AUTO,
        NOW_PLAYING to false,
        MOTION_ARTWORK to true,
        LRCLIB_ENABLED to true,
    )

    fun useAirPlay2(preferences: SharedPreferences): Boolean =
        BuildConfig.AIRPLAY_2_ENABLED && preferences.getBoolean(AIRPLAY_2, true) &&
            !preferences.getBoolean(CLASSIC_AIRPLAY, false)

    /** Volume on STREAM_MUSIC, not in the PCM; the audio tap's app gets it as the volume to play at. */
    fun linkedVolume(preferences: SharedPreferences): Boolean = preferences.getBoolean(LINK_STREAM_VOLUME, true)

    /** Fixed output/path delay compensation in seconds, safe for Shairport's config. */
    fun latencyOffsetSeconds(preferences: SharedPreferences): Double =
        parseLatencyOffset(preferences.getString(AUDIO_BACKEND_LATENCY_OFFSET_IN_SECONDS, null)) ?: 0.0

    /** Parses seconds ("-0.03", also "-0,03"); null if not a finite number within the allowed range. */
    fun parseLatencyOffset(value: String?): Double? =
        value?.trim()?.replace(',', '.')?.toDoubleOrNull()?.takeIf {
            it.isFinite() && kotlin.math.abs(it) <= MAX_AUDIO_LATENCY_OFFSET_SECONDS
        }

    /** First of the two ports NQPTP uses with these settings on this device. */
    fun nqptpPortBase(preferences: SharedPreferences): Int =
        nqptpPortBase(preferences.getString(NQPTP_PORT_BASE, null), ::mayBindPtpPort)

    internal fun nqptpPortBase(setting: String?, mayBindPtpPort: () -> Boolean): Int = when (setting) {
        PTP_PORT_BASE.toString() -> PTP_PORT_BASE
        REDIRECTED_PORT_BASE.toString() -> REDIRECTED_PORT_BASE
        else -> if (mayBindPtpPort()) PTP_PORT_BASE else REDIRECTED_PORT_BASE
    }

    /**
     * Whether Android lets this app bind UDP 319 (net.ipv4.ip_unprivileged_port_start), found by
     * trying. A port in use counts as allowed: the kernel checks the permission first, and the
     * user may be our own NQPTP.
     */
    private fun mayBindPtpPort(): Boolean {
        val socket = try {
            Os.socket(OsConstants.AF_INET, OsConstants.SOCK_DGRAM, 0)
        } catch (error: ErrnoException) {
            return false
        }
        return try {
            Os.bind(socket, InetAddress.getByAddress(ByteArray(4)), PTP_PORT_BASE)
            true
        } catch (error: ErrnoException) {
            error.errno == OsConstants.EADDRINUSE
        } catch (error: SocketException) {
            false
        } finally {
            runCatching { Os.close(socket) }
        }
    }

    fun nqptpPortsLabel(portBase: Int): String = "$portBase/${portBase + 1}"

    /** Allowed values of list settings: anything else would break Shairport's configuration. */
    fun choices(context: Context): Map<String, List<String>> = mapOf(
        MODEL to context.resources.getStringArray(R.array.model_values).toList(),
        PLAYBACK_MODE to context.resources.getStringArray(R.array.playback_mode_values).toList(),
        NQPTP_PORT_BASE to context.resources.getStringArray(R.array.nqptp_port_values).toList(),
    )

    /** Human names of [choices], in the same order (what the settings screen shows). */
    fun labels(context: Context): Map<String, List<String>> = mapOf(
        MODEL to context.resources.getStringArray(R.array.model_entries).toList(),
        PLAYBACK_MODE to context.resources.getStringArray(R.array.playback_mode_entries).toList(),
        NQPTP_PORT_BASE to context.resources.getStringArray(R.array.nqptp_port_entries).toList(),
    )

    /** The app's preferences, with defaults stored for unset keys so every reader agrees. */
    fun get(context: Context): SharedPreferences {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        val missing = defaults(context).filterKeys { !preferences.contains(it) }
        if (missing.isNotEmpty()) {
            val editor = preferences.edit()
            missing.forEach { (key, value) ->
                if (value is Boolean) editor.putBoolean(key, value) else editor.putString(key, value as String)
            }
            editor.commit()
        }
        return preferences
    }

    /** Root refusal must not leave AirPlay 2 claiming it is enabled. */
    fun disableRootFeatures(preferences: SharedPreferences) {
        preferences.edit().putBoolean(AIRPLAY_2, false).commit()
    }

    /**
     * Shairport's `airplay_device_id` (48 bits, like a MAC): apps can't read the Wi-Fi MAC. Derived
     * from ANDROID_ID (stable per device, user and signing key), so senders keep recognising us.
     */
    fun deviceId(context: Context): String {
        val androidId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        val bits = androidId?.toULongOrNull(16)?.toLong() ?: androidId.hashCode().toLong()
        return "0x%012XL".format(macLike(bits))
    }

    /** Low 48 bits as a locally administered unicast address (like Android's random MACs). */
    fun macLike(bits: Long): Long = (bits and 0xFFFF_FFFF_FFFFL or (0x02L shl 40)) and (0x01L shl 40).inv()
}
