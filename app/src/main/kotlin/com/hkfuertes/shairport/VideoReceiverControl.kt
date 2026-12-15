package com.hkfuertes.shairport

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.util.Log

/** The separately installable video receiver is signed with the same key as TV Audio. */
internal object VideoReceiverControl {
    private const val PACKAGE = "local.tv.audio.video"
    private const val RECEIVER = "io.github.seancheung.airplayer.TvAudioControlReceiver"
    private const val SERVICE = "io.github.seancheung.airplayer.service.AirPlayService"
    private const val START_SERVER = "io.github.seancheung.airplayer.START_SERVER"
    private const val PERMISSION = "local.tv.audio.video.permission.CONTROL"
    private const val ACTION = "local.tv.audio.video.CONTROL"
    private const val TAG = "Shairport"

    fun available(context: Context): Boolean =
        context.packageManager.checkSignatures(context.packageName, PACKAGE) == PackageManager.SIGNATURE_MATCH &&
            context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun sync(context: Context, preferences: SharedPreferences) {
        if (!available(context)) return
        val enabled = preferences.getBoolean(Prefs.RECEIVER_ENABLED, true) &&
            preferences.getBoolean(Prefs.VIDEO_ENABLED, false)
        val wake = preferences.getBoolean(Prefs.WAKE_ON_CONNECT, true)
        context.sendBroadcast(
            Intent(ACTION).setClassName(PACKAGE, RECEIVER)
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES) // fresh install/update or force-stop
                .putExtra("enabled", enabled)
                .putExtra("wake", wake),
            PERMISSION,
        )
        if (enabled) {
            // Android 15+ may reject a foreground service start from the video app's receiver.
            // Starting its exported service from here inherits this app's foreground state instead.
            runCatching {
                context.startForegroundService(
                    Intent(START_SERVER).setClassName(PACKAGE, SERVICE)
                        .putExtra("tv_audio_enabled", true)
                        .putExtra("tv_audio_wake", wake),
                )
            }.onFailure { Log.w(TAG, "Direct video service start failed", it) }
        }
    }
}
