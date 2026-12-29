package com.hkfuertes.shairport

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.format.DateUtils
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future

class MainActivity : Activity() {
    private lateinit var preferences: SharedPreferences
    private lateinit var brand: TextView
    private lateinit var content: LinearLayout
    private lateinit var status: TextView
    private lateinit var details: TextView
    private lateinit var artworkColumn: View
    private lateinit var placeholder: View
    private lateinit var backdrop: ImageView
    private lateinit var cover: ImageView
    private lateinit var controls: View
    private lateinit var toggle: ImageButton
    private lateinit var timeline: View
    private lateinit var progress: ProgressBar
    private lateinit var elapsed: TextView
    private lateinit var remaining: TextView
    private val main = Handler(Looper.getMainLooper())
    private var timelineActive = false
    private var shownElapsed = -1L
    private var shownRemaining = -1L
    private var shownEstimated = false
    private var lastTickLog = 0L
    private var lastRenderLog = 0L
    private val progressTick = object : Runnable {
        override fun run() {
            if (!timelineActive) return
            if (foreground) renderProgress() else if (BuildConfig.DIAGNOSTIC_LOGS) logTick("in background")
            // Keep ticking: a paused activity must not kill the timeline for good.
            main.postDelayed(this, 200)
        }
    }

    private fun logTick(why: String) {
        if (!BuildConfig.DIAGNOSTIC_LOGS) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastTickLog > 3_000) {
            lastTickLog = now
            android.util.Log.i("TvAudioTimeline", "progress tick: $why")
        }
    }
    private lateinit var lyrics: LyricsPanel
    private lateinit var motionArtwork: MotionArtwork
    private var foreground = false
    private val coverDecoder = Executors.newSingleThreadExecutor()
    private var coverRequest: Future<*>? = null
    private var artworkUri: String? = null

    private val engineListener: () -> Unit = { runOnUiThread(::render) }
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Started by the receiver when a session arrives: show the panel and wake the screen.
        setTurnScreenOn(true)
        setShowWhenLocked(true)
        preferences = Prefs.get(this)
        setContentView(R.layout.tv_receiver)
        lyrics = LyricsPanel(this)
        motionArtwork = MotionArtwork(this, findViewById<TextureView>(R.id.motion_artwork))
        findViewById<View>(R.id.cover_settings).setOnClickListener { showCoverSettings() }
        findViewById<View>(R.id.receiver_settings).setOnClickListener { showReceiverSettings() }
        brand = findViewById(R.id.receiver_brand)
        content = findViewById(R.id.playback_content)
        artworkColumn = findViewById(R.id.artwork_column)
        placeholder = findViewById(R.id.artwork_placeholder)
        backdrop = findViewById(R.id.artwork_backdrop)
        status = findViewById(R.id.receiver_status)
        details = findViewById(R.id.track_details)
        cover = findViewById(R.id.album_cover)
        controls = findViewById(R.id.playback_controls)
        timeline = findViewById(R.id.playback_timeline)
        progress = findViewById(R.id.playback_progress)
        elapsed = findViewById(R.id.playback_elapsed)
        remaining = findViewById(R.id.playback_remaining)
        toggle = findViewById(R.id.receiver_toggle)
        toggle.setOnClickListener {
            val enable = !receiverEnabled()
            preferences.edit().putBoolean(Prefs.RECEIVER_ENABLED, enable).apply()
            if (enable) ReceiverService.start(this)
        }
        wireButton(R.id.playback_previous, NowPlaying.PREVIOUS)
        wireButton(R.id.playback_toggle, NowPlaying.PLAY_PAUSE)
        wireButton(R.id.playback_next, NowPlaying.NEXT)
        toggle.requestFocus()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }
        if (receiverEnabled()) ReceiverService.start(this)
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        EngineStatus.addListener(engineListener)
        lyrics.resume()
        render()
    }

    override fun onPause() {
        foreground = false
        updateTimeline(false)
        motionArtwork.show(null)
        lyrics.pause()
        EngineStatus.removeListener(engineListener)
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        super.onPause()
    }

    override fun onDestroy() {
        lyrics.close()
        motionArtwork.close()
        coverDecoder.shutdownNow()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        lyrics.permissionResult(code, grants)
    }

    @Deprecated("The TV supports the legacy Activity result API.")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        lyrics.documentResult(code, result, data)
    }

    private fun receiverEnabled() = preferences.getBoolean(Prefs.RECEIVER_ENABLED, true)

    private fun wireButton(viewId: Int, command: Int) {
        findViewById<View>(viewId).setOnClickListener {
            if (receiverEnabled() && EngineStatus.track.remoteAvailable) {
                val intent = Intent(this, ReceiverService::class.java)
                    .setAction(NowPlaying.ACTION_REMOTE)
                    .putExtra(NowPlaying.EXTRA_COMMAND, command)
                startService(intent)
            }
        }
    }

    private fun render() {
        if (isDestroyed) return
        val enabled = receiverEnabled()
        val name = preferences.getString(Prefs.SERVER_NAME, null)?.takeIf(String::isNotBlank)
            ?: Prefs.defaultServerName()
        val source = EngineStatus.source
        val track = EngineStatus.track
        val streaming = enabled && (source != null || track.playbackActive)
        brand.visibility = if (streaming) View.GONE else View.VISIBLE
        artworkColumn.visibility = if (streaming) View.VISIBLE else View.GONE
        content.gravity = if (streaming) Gravity.START else Gravity.CENTER_HORIZONTAL
        status.gravity = if (streaming) Gravity.START else Gravity.CENTER
        status.textSize = if (streaming) 42f else 22f
        status.text = when {
            !enabled -> getString(R.string.tv_status_off)
            streaming && !track.title.isNullOrBlank() -> track.title
            source != null -> getString(R.string.tv_status_playing, source)
            streaming -> getString(R.string.tv_status_playing_unknown)
            EngineStatus.advertising -> getString(R.string.tv_status_ready, name)
            else -> getString(R.string.tv_status_waiting)
        }
        val trackDetails = listOfNotNull(ArtistNames.display(track.artist), track.album)
            .filter(String::isNotBlank).joinToString(" · ")
        details.text = trackDetails
        details.visibility = if (streaming && trackDetails.isNotEmpty()) View.VISIBLE else View.GONE
        val showControls = enabled && track.remoteAvailable
        if (!showControls && controls.hasFocus()) toggle.requestFocus()
        controls.visibility = if (showControls) View.VISIBLE else View.GONE
        toggle.contentDescription = getString(if (enabled) R.string.tv_stop else R.string.tv_start)
        toggle.imageAlpha = if (enabled) 255 else 140
        lyrics.update(track.takeIf { streaming })
        updateTimeline(foreground && streaming && track.playbackActive)
        showArtwork(track.artworkUri.takeIf { streaming })
        val motionTrack = if (streaming && foreground && preferences.getBoolean(Prefs.MOTION_ARTWORK, false)) {
            LyricsTrack.from(track.title, track.artist, track.album)
        } else null
        motionArtwork.show(motionTrack)
    }

    private fun updateTimeline(active: Boolean) {
        timelineActive = active
        main.removeCallbacks(progressTick)
        if (active) {
            main.post(progressTick)
            renderProgress()
        } else {
            timeline.visibility = View.GONE
        }
    }

    private fun renderProgress() {
        val senderDuration = EngineStatus.track.durationMs
        val position = EngineStatus.songPosition(SystemClock.elapsedRealtime())
        val duration = if (EngineStatus.radioTiming) lyrics.matchedDurationMs
            else senderDuration.takeIf { it > 0 } ?: lyrics.matchedDurationMs
        val now = SystemClock.elapsedRealtime()
        if (BuildConfig.DIAGNOSTIC_LOGS && now - lastRenderLog > 3_000) {
            lastRenderLog = now
            android.util.Log.i(
                "TvAudioTimeline",
                "render pos=${position?.elapsedMs} dur=$duration sender=$senderDuration " +
                    "est=${position?.estimated} radio=${EngineStatus.radioTiming}",
            )
        }
        if (duration == null || duration <= 0 ||
            position == null || position.elapsedMs - 2_000 > duration
        ) {
            timeline.visibility = View.GONE
            return
        }
        val bounded = position.elapsedMs.coerceAtMost(duration)
        progress.progress = (bounded.toDouble() / duration * progress.max).toInt()
        val elapsedSeconds = bounded / 1000
        val leftMs = duration - bounded
        val remainingSeconds = if (leftMs == 0L) 0L else (leftMs - 1) / 1000 + 1
        val estimated = position.estimated || senderDuration <= 0
        if (shownElapsed != elapsedSeconds || shownEstimated != estimated) {
            val time = DateUtils.formatElapsedTime(elapsedSeconds)
            elapsed.text = if (estimated) getString(R.string.tv_estimated_time, time) else time
            elapsed.contentDescription = getString(
                if (estimated) R.string.tv_estimated_elapsed_description else R.string.tv_elapsed_description, time,
            )
            shownElapsed = elapsedSeconds
        }
        if (shownRemaining != remainingSeconds || shownEstimated != estimated) {
            val time = DateUtils.formatElapsedTime(remainingSeconds)
            remaining.text = getString(R.string.tv_remaining_time, time)
            remaining.contentDescription = getString(
                if (estimated) R.string.tv_estimated_remaining_description else R.string.tv_remaining_description, time,
            )
            shownRemaining = remainingSeconds
        }
        shownEstimated = estimated
        timeline.visibility = View.VISIBLE
    }

    private fun showReceiverSettings() {
        val options = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val horizontal = (24 * resources.displayMetrics.density).toInt()
            setPadding(horizontal, 0, horizontal, 0)
        }
        fun addSwitch(label: Int, key: String, onChange: (Boolean) -> Boolean) {
            val control = Switch(this).apply {
                minHeight = (48 * resources.displayMetrics.density).toInt()
                isFocusable = true
                setText(label)
                isChecked = preferences.getBoolean(key, false)
                setOnClickListener {
                    if (onChange(isChecked)) preferences.edit().putBoolean(key, isChecked).apply()
                    else isChecked = preferences.getBoolean(key, false)
                }
            }
            options.addView(control)
        }
        addSwitch(R.string.tv_video_enable, Prefs.VIDEO_ENABLED) { enabled ->
            if (!enabled) true
            else if (VideoReceiverControl.available(this)) {
                Toast.makeText(this, R.string.tv_video_target, Toast.LENGTH_LONG).show()
                true
            } else {
                Toast.makeText(this, R.string.tv_video_component_missing, Toast.LENGTH_LONG).show()
                false
            }
        }
        addSwitch(R.string.tv_classic_airplay, Prefs.CLASSIC_AIRPLAY) { true }
        addSwitch(R.string.tv_wake_on_connect, Prefs.WAKE_ON_CONNECT) { true }
        addSwitch(R.string.tv_wake_to_foreground, Prefs.WAKE_TO_FOREGROUND) { true }
        val density = resources.displayMetrics.density
        val latencyLabel = TextView(this).apply {
            text = getString(R.string.tv_latency_offset)
            textSize = 16f
            setPadding(0, (16 * density).toInt(), 0, 0)
        }
        val latencyHint = TextView(this).apply {
            text = getString(R.string.tv_latency_offset_hint)
            alpha = 0.7f
        }
        val latency = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or
                InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(String.format(Locale.US, "%.3f", Prefs.latencyOffsetSeconds(preferences)))
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams((160 * density).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        options.addView(latencyLabel)
        options.addView(latencyHint)
        options.addView(latency)
        addPtpPorts(options)
        AlertDialog.Builder(this)
            .setTitle(R.string.tv_settings)
            .setView(ScrollView(this).apply { addView(options) })
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val text = latency.text.toString().trim()
                val seconds = if (text.isEmpty()) 0.0 else Prefs.parseLatencyOffset(text)
                if (seconds == null) {
                    Toast.makeText(this, R.string.tv_latency_offset_invalid, Toast.LENGTH_LONG).show()
                } else {
                    preferences.edit()
                        .putString(Prefs.AUDIO_BACKEND_LATENCY_OFFSET_IN_SECONDS, seconds.toString())
                        .apply()
                }
            }
            .show()
    }

    /** "Auto (319/320)" with the ports in use, and an info button that explains them. */
    private fun addPtpPorts(options: LinearLayout) {
        val density = resources.displayMetrics.density
        val values = Prefs.choices(this).getValue(Prefs.NQPTP_PORT_BASE)
        val labels = Prefs.labels(this).getValue(Prefs.NQPTP_PORT_BASE)
        fun selected() = values.indexOf(preferences.getString(Prefs.NQPTP_PORT_BASE, null)).coerceAtLeast(0)
        fun summary(): String {
            val label = labels[selected()]
            return if (values[selected()] != Prefs.NQPTP_PORTS_AUTO) label
                else getString(R.string.tv_ptp_ports_auto, label, Prefs.nqptpPortsLabel(Prefs.nqptpPortBase(preferences)))
        }
        val label = TextView(this).apply {
            text = getString(R.string.tv_ptp_ports)
            textSize = 16f
            setPadding(0, (16 * density).toInt(), 0, 0)
        }
        val choice = Button(this).apply {
            text = summary()
            isAllCaps = false
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(R.string.tv_ptp_ports)
                    .setSingleChoiceItems(labels.toTypedArray(), selected()) { dialog, index ->
                        preferences.edit().putString(Prefs.NQPTP_PORT_BASE, values[index]).apply()
                        text = summary()
                        dialog.dismiss()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
        val info = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "\u24D8"
            isAllCaps = false // else the capital circled, an I
            textSize = 20f
            contentDescription = getString(R.string.tv_ptp_ports_info)
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(R.string.tv_ptp_ports)
                    .setMessage(R.string.tv_ptp_ports_explanation)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }
        options.addView(label)
        options.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(choice)
            addView(info, LinearLayout.LayoutParams((56 * density).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT))
        })
    }

    private fun showCoverSettings() {
        val enabled = preferences.getBoolean(Prefs.MOTION_ARTWORK, false)
        val action = if (enabled) R.string.cover_motion_disable else R.string.cover_motion_enable
        AlertDialog.Builder(this)
            .setTitle(R.string.cover_settings)
            .setMessage(R.string.cover_motion_explanation)
            .setPositiveButton(action) { _, _ ->
                preferences.edit().putBoolean(Prefs.MOTION_ARTWORK, !enabled).apply()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showArtwork(uri: String?) {
        if (artworkUri == uri) return
        artworkUri = uri
        coverRequest?.cancel(false)
        cover.setImageDrawable(null)
        backdrop.setImageDrawable(null)
        placeholder.visibility = View.VISIBLE
        cover.visibility = View.GONE
        if (uri == null) return

        coverRequest = coverDecoder.submit {
            val bitmap = runCatching { decodeArtwork(uri) }.getOrNull()
            // The tiny image is enlarged by the background view to diffuse its colours on Android 9.
            val ambient = bitmap?.let { Bitmap.createScaledBitmap(it, 9, 9, true) }
            runOnUiThread {
                if (!isDestroyed && artworkUri == uri && bitmap != null) {
                    cover.setImageBitmap(bitmap)
                    backdrop.setImageBitmap(ambient)
                    placeholder.visibility = View.GONE
                    cover.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun decodeArtwork(uri: String): Bitmap? {
        val path = Uri.parse(uri).takeIf { it.scheme == "file" }?.path ?: return null
        val image = File(path).canonicalFile
        if (image.parentFile != File(cacheDir, "coverart").canonicalFile) return null

        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(image.path, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        val limit = resources.getDimensionPixelSize(R.dimen.tv_artwork_size)
        var sampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / sampleSize > limit * 2) {
            sampleSize *= 2
        }
        options.inSampleSize = sampleSize
        options.inJustDecodeBounds = false
        return BitmapFactory.decodeFile(image.path, options)
    }
}
