package com.hkfuertes.shairport

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Spannable
import android.text.SpannableString
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** The local lyrics picker, track lookup and time-based display for the TV screen. */
@Suppress("DEPRECATION") // Some Android 9 TV devices ship without a system document picker.
internal class LyricsPanel(private val activity: Activity) {
    private val panel: View = activity.findViewById(R.id.lyrics_panel)
    private val previous: TextView = activity.findViewById(R.id.lyrics_previous)
    private val current: TextView = activity.findViewById(R.id.lyrics_current)
    private val next: TextView = activity.findViewById(R.id.lyrics_next)
    private val library = LyricsLibrary(File(activity.filesDir, "lyrics"))
    private val onlineCache = LyricsLibrary(File(activity.cacheDir, "lrclib-v2"))
    private val preferences = Prefs.get(activity)
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            Prefs.LRCLIB_ENABLED -> {
                if (automatic()) currentQuery()?.let(LrclibClient::forget)
                refresh()
            }
            Prefs.LYRICS_OFFSET -> renderLine()
        }
    }
    private val io = Executors.newSingleThreadExecutor()
    private val network = Executors.newSingleThreadExecutor()
    private var fetch: Future<*>? = null
    private var displayedLine: LyricLine? = null
    private var wordStyles = emptyList<WordStyle>()
    private val main = Handler(Looper.getMainLooper())
    private var resumed = false
    private var closed = false
    private var query: Query? = null
    private var pendingTrack: LyricsTrack? = null
    private var saved: LyricsLibrary.Saved? = null
    private var fromOnline = false
    @Volatile private var request = 0

    private data class Query(val track: LyricsTrack, val durationMs: Long)

    val matchedDurationMs: Long? get() = saved?.lyrics?.durationMs

    private val tick = object : Runnable {
        override fun run() {
            if (!resumed) return
            if (saved != null) renderLine()
            main.postDelayed(this, if (wordStyles.isEmpty()) 100 else 40)
        }
    }

    init {
        activity.findViewById<View>(R.id.lyrics_import).setOnClickListener { showMenu() }
    }

    fun resume() {
        resumed = true
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        refresh()
        main.removeCallbacks(tick)
        main.post(tick)
    }

    fun pause() {
        resumed = false
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        request++
        fetch?.cancel(true)
        main.removeCallbacks(tick)
    }

    fun close() {
        closed = true
        pause()
        io.shutdown()
        network.shutdownNow()
    }

    fun update(track: EngineStatus.Track?) {
        val key = track?.let { LyricsTrack.from(it.title, it.artist, it.album) }
        val nextQuery = if (track == null || key == null) null else Query(key, track.durationMs.takeUnless { EngineStatus.radioTiming } ?: -1)
        if (nextQuery == query) return
        query = nextQuery
        refresh()
    }


    private fun automatic() = preferences.getBoolean(Prefs.LRCLIB_ENABLED, false)

    private fun currentQuery(): LrclibQuery? =
        query?.let { LrclibQuery.from(it.track, it.durationMs) }

    private fun refresh() {
        val id = ++request
        fetch?.cancel(true)
        showSaved(null)
        val target = query ?: return
        val lookup = if (automatic()) LrclibQuery.from(target.track, target.durationMs) else null
        io.execute {
            val local = library.find(target.track, target.durationMs)
            val cached = if (local == null && lookup != null) {
                onlineCache.findOnline(lookup) ?: lookup.withShortArtist()?.let(onlineCache::findOnline)
                    ?.also { ArtistNames.confirm(lookup.track.artist) }
            } else null
            main.post {
                if (closed || id != request) return@post
                when {
                    local != null -> showSaved(local)
                    lookup == null || !automatic() -> Unit
                    cached != null -> showSaved(cached, online = true)
                    resumed -> fetchOnline(id, lookup)
                }
            }
        }
    }

    private fun fetchOnline(id: Int, lookup: LrclibQuery) {
        fetch = network.submit {
            val stillActive = { id == request && automatic() }
            val match = LrclibClient.fetch(lookup, stillActive) ?: return@submit
            if (!stillActive() || Thread.currentThread().isInterrupted) return@submit
            val result = runCatching { onlineCache.saveOnline(match.query, match.text) }.getOrNull()
                ?: return@submit
            main.post {
                if (!closed && resumed && id == request && automatic()) showSaved(result, online = true)
            }
        }
    }

    private fun showSaved(result: LyricsLibrary.Saved?, online: Boolean = false) {
        saved = result
        fromOnline = online
        showLyrics()
    }

    private fun showLyrics() {
        panel.visibility = if (saved != null) View.VISIBLE else View.GONE
        main.removeCallbacks(tick)
        if (saved != null && resumed) tick.run()
    }

    private fun renderLine() {
        val lyrics = saved?.lyrics ?: return
        val position = EngineStatus.songPosition(SystemClock.elapsedRealtime())
            ?.elapsedMs?.plus(preferences.getInt(Prefs.LYRICS_OFFSET, 0))
        if (position == null && EngineStatus.radioTiming) {
            displayedLine = null
            wordStyles = emptyList()
            val excerpt = lyrics.lines.asSequence().filter { it.text.isNotBlank() }.take(2).toList()
            bind(previous, activity.getString(R.string.lyrics_radio_no_position))
            val text = excerpt.firstOrNull()?.text.orEmpty()
            if (current.text is Spannable) current.text = text else bind(current, text)
            bind(next, excerpt.getOrNull(1)?.text.orEmpty())
            return
        }
        val index = position?.let(lyrics::lineAt) ?: -1
        val line = lyrics.lines.getOrNull(index)
        bind(previous, lyrics.lines.getOrNull(index - 1)?.text.orEmpty())
        bind(next, if (position == null) "" else lyrics.lines.getOrNull(index + 1)?.text.orEmpty())
        if (position == null || line == null || line.words.size < 2) {
            displayedLine = null
            wordStyles = emptyList()
            val text = if (position == null) activity.getString(R.string.lyrics_waiting_position)
                else line?.text.orEmpty()
            if (current.text is Spannable) current.text = text else bind(current, text)
            return
        }
        if (line !== displayedLine) {
            displayedLine = line
            val styled = SpannableString(line.text)
            wordStyles = line.words.map { word ->
                WordStyle(word).also {
                    styled.setSpan(it, word.from, word.until, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            current.setText(styled, TextView.BufferType.SPANNABLE)
        }
        var changed = false
        wordStyles.forEachIndexed { indexInLine, style ->
            val end = style.word.endMs ?: wordStyles.getOrNull(indexInLine + 1)?.word?.atMs
                ?: lyrics.lines.getOrNull(index + 1)?.atMs ?: style.word.atMs + 500
            val color = when {
                position < style.word.atMs -> 0xFFA8B5CB.toInt()
                position >= end -> 0xFFFFFFFF.toInt()
                else -> 0xFF9FE8FF.toInt()
            }
            if (style.color != color) {
                style.color = color
                changed = true
            }
        }
        if (changed) current.invalidate()
    }

    private class WordStyle(val word: LyricWord) : CharacterStyle() {
        var color = 0xFFA8B5CB.toInt()
        override fun updateDrawState(paint: TextPaint) { paint.color = color }
    }

    private fun bind(view: TextView, text: String) {
        if (view.text.toString() != text) view.text = text
    }

    private fun showMenu() {
        val actions = mutableListOf<Pair<Int, () -> Unit>>(
            R.string.lyrics_import to ::selectSource,
            (if (automatic()) R.string.lyrics_online_disable else R.string.lyrics_online_enable) to ::toggleOnline,
        )
        actions += R.string.lyrics_offset_title to ::showOffset
        saved?.takeUnless { fromOnline }?.let { existing ->
            actions += R.string.lyrics_remove to { remove(existing) }
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.lyrics_menu)
            .setItems(actions.map { activity.getString(it.first) }.toTypedArray()) { _, index ->
                actions[index].second()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showOffset() {
        val value = preferences.getInt(Prefs.LYRICS_OFFSET, 0)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.lyrics_offset_title)
            .setMessage(activity.getString(R.string.lyrics_offset_value, value))
            .setNegativeButton(R.string.lyrics_offset_later, null)
            .setNeutralButton(R.string.lyrics_offset_reset, null)
            .setPositiveButton(R.string.lyrics_offset_earlier, null)
            .show()
        fun setOffset(newValue: Int) {
            val offset = newValue.coerceIn(-5_000, 5_000)
            preferences.edit().putInt(Prefs.LYRICS_OFFSET, offset).apply()
            dialog.setMessage(activity.getString(R.string.lyrics_offset_value, offset))
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            setOffset(preferences.getInt(Prefs.LYRICS_OFFSET, 0) - 250)
        }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { setOffset(0) }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            setOffset(preferences.getInt(Prefs.LYRICS_OFFSET, 0) + 250)
        }
    }

    private fun toggleOnline() {
        if (automatic()) {
            preferences.edit().putBoolean(Prefs.LRCLIB_ENABLED, false).apply()
            return
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.lyrics_online_enable)
            .setMessage(R.string.lyrics_online_explanation)
            .setPositiveButton(R.string.lyrics_online_confirm) { _, _ ->
                preferences.edit().putBoolean(Prefs.LRCLIB_ENABLED, true).apply()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun selectSource() {
        pendingTrack = query?.track
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            if (activity.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
            ) showDownloads()
            else activity.requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), PERMISSION_REQUEST)
        } else {
            chooseDocument()
        }
    }

    fun permissionResult(code: Int, grants: IntArray) {
        if (code != PERMISSION_REQUEST) return
        if (grants.firstOrNull() == PackageManager.PERMISSION_GRANTED) showDownloads()
        else message(R.string.lyrics_import_no_permission)
    }

    private fun showDownloads() {
        val assigned = pendingTrack
        io.execute {
            val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val files = listOf(File(downloads, "TV Audio"), File(downloads, "BRAVIA Audio"), downloads)
                .flatMap { it.listFiles().orEmpty().asIterable() }
                .filter { it.isFile && it.extension.equals("lrc", ignoreCase = true) }
                .sortedBy { it.name.lowercase() }
            main.post {
                if (closed) return@post
                val dialog = AlertDialog.Builder(activity)
                    .setTitle(R.string.lyrics_import)
                    .setNegativeButton(android.R.string.cancel, null)
                if (files.isEmpty()) dialog.setMessage(R.string.lyrics_import_empty)
                else dialog.setItems(files.map { it.name }.toTypedArray()) { _, index ->
                    import(assigned) { files[index].inputStream() }
                }
                dialog.show()
            }
        }
    }

    private fun remove(existing: LyricsLibrary.Saved) {
        io.execute {
            existing.remove()
            main.post { if (!closed) refresh() }
        }
    }

    private fun chooseDocument() {
        try {
            activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }, DOCUMENT_REQUEST)
        } catch (_: ActivityNotFoundException) {
            message(R.string.lyrics_no_picker)
        }
    }

    fun documentResult(code: Int, result: Int, data: Intent?) {
        if (code != DOCUMENT_REQUEST || result != Activity.RESULT_OK) return
        val uri = data?.data ?: return
        import(pendingTrack) {
            activity.contentResolver.openInputStream(uri) ?: throw IOException("Cannot read document")
        }
    }

    private fun import(assigned: LyricsTrack?, open: () -> InputStream) {
        io.execute {
            val result = try {
                open().use { library.import(it, assigned) }
                R.string.lyrics_import_done
            } catch (_: LyricsLibrary.MissingTrack) {
                R.string.lyrics_import_track_missing
            } catch (_: IOException) {
                R.string.lyrics_import_read_error
            } catch (_: IllegalArgumentException) {
                R.string.lyrics_import_invalid
            }
            main.post {
                if (!closed) {
                    message(result)
                    if (result == R.string.lyrics_import_done) refresh()
                }
            }
        }
    }

    private fun message(text: Int) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    private companion object {
        const val DOCUMENT_REQUEST = 41
        const val PERMISSION_REQUEST = 42
    }
}
