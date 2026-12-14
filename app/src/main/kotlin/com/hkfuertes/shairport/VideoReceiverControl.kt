package com.hkfuertes.shairport

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager

/** The separately installable video receiver is signed with the same key as TV Audio. */
internal object VideoReceiverControl {
    private const val PACKAGE = "local.tv.audio.video"
    private const val RECEIVER = "io.github.seancheung.airplayer.TvAudioControlReceiver"
    private const val PERMISSION = "local.tv.audio.video.permission.CONTROL"
    private const val ACTION = "local.tv.audio.video.CONTROL"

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
                .putExtra("enabled", enabled)
                .putExtra("wake", wake),
            PERMISSION,
        )
    }
}
