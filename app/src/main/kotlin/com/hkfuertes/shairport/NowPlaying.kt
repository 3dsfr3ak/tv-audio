package com.hkfuertes.shairport

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent

/** Owns the system media session and the optional now-playing notification. Main thread only. */
class NowPlaying(private val context: Context, private val remote: (Int) -> Unit) {
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var session: MediaSession? = null
    private var last: Bundle = Bundle.EMPTY
    private val progress = Progress()
    private var artworkPath: String? = null
    private var artwork: Bitmap? = null

    /** The notification is optional. Playback controls use the session independently. */
    var enabled = false
        set(value) {
            field = value
            show()
        }

    init {
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.now_playing_channel_name), NotificationManager.IMPORTANCE_LOW)
                .apply { lockscreenVisibility = Notification.VISIBILITY_PUBLIC },
        )
    }

    /** From Engine.nowPlaying, through EngineService.MSG_NOW_PLAYING; [Bundle.EMPTY]: no engine. */
    fun update(data: Bundle) {
        last = data
        progress.update(data.getLong(KEY_POSITION, -1), data.getInt(KEY_STATE) == PlaybackState.STATE_PLAYING, SystemClock.elapsedRealtime())
        show()
    }

    /** Shows the same track again after [ArtistNames] has learned more. */
    fun refresh() = show()

    fun release() {
        notifications.cancel(NOTIFICATION_ID)
        session?.release()
        session = null
        artworkPath = null
        artwork = null
    }

    private fun show() {
        val state = last.getInt(KEY_STATE) // Shairport's play_status_type: PlaybackState's numbers
        val title = last.getString(MediaMetadata.METADATA_KEY_TITLE)
        val artist = ArtistNames.display(last.getString(MediaMetadata.METADATA_KEY_ARTIST))
        val remote = last.getBoolean(KEY_REMOTE)
        val showNotification = enabled && title != null
        if (state < PlaybackState.STATE_PAUSED || (!remote && !showNotification)) return release()
        val path = if (showNotification) last.getString(MediaMetadata.METADATA_KEY_ART_URI)?.removePrefix("file://") else null
        if (path != artworkPath) {
            artworkPath = path
            artwork = path?.let(BitmapFactory::decodeFile)
        }
        val playing = state == PlaybackState.STATE_PLAYING
        val session = session ?: createSession().also { session = it }
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, last.getString(MediaMetadata.METADATA_KEY_ALBUM))
                .putBitmap(MediaMetadata.METADATA_KEY_ART, artwork)
                .apply { last.getLong(MediaMetadata.METADATA_KEY_DURATION).takeIf { it > 0 }?.let { putLong(MediaMetadata.METADATA_KEY_DURATION, it) } }
                .build(),
        )
        session.setPlaybackState(
            PlaybackState.Builder()
                .setState(state, progress.position, if (playing) 1f else 0f, progress.at)
                .setActions(if (remote) ACTIONS else 0)
                .build(),
        )
        session.isActive = true
        if (!showNotification) {
            notifications.cancel(NOTIFICATION_ID)
            return
        }
        val style = Notification.MediaStyle().setMediaSession(session.sessionToken)
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setStyle(style)
            .setSmallIcon(R.drawable.ic_airplay_audio)
            .setLargeIcon(artwork)
            .setContentTitle(title)
            .setContentText(artist)
            .setContentIntent(
                PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
            )
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(playing)
            .setShowWhen(false)
        if (remote) {
            builder.addAction(action(android.R.drawable.ic_media_previous, R.string.now_playing_previous, PREVIOUS))
                .addAction(
                    if (playing) action(android.R.drawable.ic_media_pause, R.string.now_playing_pause, PAUSE)
                    else action(android.R.drawable.ic_media_play, R.string.now_playing_play, PLAY),
                )
                .addAction(action(android.R.drawable.ic_media_next, R.string.now_playing_next, NEXT))
            style.setShowActionsInCompactView(0, 1, 2)
        }
        notifications.notify(NOTIFICATION_ID, builder.build())
    }

    @Suppress("DEPRECATION") // Explicit flags and typed key retrieval for Android 9.
    private fun createSession() = MediaSession(context, TAG).apply {
        setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
        setMediaButtonReceiver(null)
        setCallback(object : MediaSession.Callback() {
            override fun onPlay() = sendRemote(PLAY)
            override fun onPause() = sendRemote(PAUSE)
            override fun onStop() = sendRemote(STOP)
            override fun onSkipToNext() = sendRemote(NEXT)
            override fun onSkipToPrevious() = sendRemote(PREVIOUS)
            override fun onFastForward() = sendRemote(NEXT)
            override fun onRewind() = sendRemote(PREVIOUS)

            override fun onMediaButtonEvent(intent: Intent): Boolean {
                if (!last.getBoolean(KEY_REMOTE)) return false
                val event = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
                    ?: return super.onMediaButtonEvent(intent)
                val command = when (event.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> PLAY_PAUSE
                    KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> NEXT
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_REWIND -> PREVIOUS
                    else -> return super.onMediaButtonEvent(intent)
                }
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) sendRemote(command)
                return true
            }
        })
    }

    private fun sendRemote(command: Int) {
        if (last.getBoolean(KEY_REMOTE)) remote(command)
    }

    /** A button: ReceiverService hands [command] to the engine (Engine.remote). */
    private fun action(icon: Int, title: Int, command: Int) = Notification.Action.Builder(
        Icon.createWithResource("android", icon),
        context.getString(title),
        PendingIntent.getService(
            context,
            command,
            Intent(context, ReceiverService::class.java).setAction(ACTION_REMOTE).putExtra(EXTRA_COMMAND, command),
            PendingIntent.FLAG_IMMUTABLE,
        ),
    ).build()

    /**
     * Where the track is: the position the sender last reported (-1: unknown), carried on while
     * playing. [at]: when, on SystemClock.elapsedRealtime(), as PlaybackState wants it.
     */
    class Progress {
        private var reported = -1L
        private var playing = false
        var position = -1L
            private set
        var at = 0L
            private set

        fun update(reported: Long, playing: Boolean, now: Long) {
            position = when {
                reported != this.reported -> reported // a new track, a seek, or AirPlay 2's pause
                position >= 0 && this.playing -> position + (now - at)
                else -> position
            }
            this.reported = reported
            this.playing = playing
            at = now
        }
    }

    companion object {
        /** Bundle keys besides MediaMetadata's: Shairport's play_status_type, the sender's position and availability of remote control. */
        const val KEY_STATE = "state"
        const val KEY_POSITION = "position"
        const val KEY_REMOTE = "remote"
        const val KEY_LYRICS_FRAME = "lyrics_frame"
        const val KEY_LYRICS_AT = "lyrics_at"
        /** ReceiverService intent from the TV screen or notification, with [EXTRA_COMMAND]. */
        const val ACTION_REMOTE = "com.hkfuertes.shairport.REMOTE"
        const val EXTRA_COMMAND = "command"
        /** Shairport's simple_command_t (remote/remote.h). */
        const val PLAY = 0
        const val PAUSE = 1
        const val PLAY_PAUSE = 2
        const val STOP = 3
        const val NEXT = 4
        const val PREVIOUS = 5
        private const val ACTIONS = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_STOP or PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND
        private const val CHANNEL_ID = "now_playing"
        private const val NOTIFICATION_ID = 2
        private const val TAG = "Shairport"
    }
}
