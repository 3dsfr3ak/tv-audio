package com.hkfuertes.shairport

import android.net.Uri
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale

/** HTTPS lookups against LRCLIB's stable API. Only track metadata is sent. */
internal object LrclibClient {
    private const val BASE = "https://lrclib.net/api/"
    private const val MAX_RESPONSE_BYTES = 512 * 1024
    private const val REQUEST_SPACING_MS = 350L
    private const val MISS_TTL_MS = 15 * 60_000L
    private val misses = LinkedHashMap<LrclibQuery, Long>(16, 0.75f, true)
    private var nextRequestAt = 0L
    private var retryAt = 0L

    /**
     * A manual retry must reach the server again, so the cached miss is dropped first.
     * Without this, turning the lyrics off and on again stays inside the 15 minute window.
     */
    @Synchronized
    fun forget(query: LrclibQuery) {
        misses.remove(query)
        query.withShortArtist()?.let(misses::remove)
    }

    /** [query] is what to cache the text under. */
    class Match(val query: LrclibQuery, val text: String)

    /** Searches for the full artist first, then without a last " • …" segment (see [ArtistNames]). */
    @Synchronized
    fun fetch(query: LrclibQuery, stillActive: () -> Boolean): Match? {
        lookup(query, stillActive)?.let { return Match(query, it.second) }
        val short = query.withShortArtist() ?: return null
        // Without an answer to the full artist, a match would not prove that the rest is a hint.
        if ((misses[query] ?: 0L) <= SystemClock.elapsedRealtime()) return null
        val (candidate, text) = lookup(short, stillActive) ?: return null
        if (candidate.track.artist != short.track.artist) return Match(query, text)
        ArtistNames.confirm(query.track.artist)
        return Match(short, text)
    }

    private fun lookup(query: LrclibQuery, stillActive: () -> Boolean): Pair<LrclibCandidate, String>? {
        val now = SystemClock.elapsedRealtime()
        if (now < retryAt || (misses[query] ?: 0L) > now) return null

        val exact = if (query.durationSeconds != null && query.track.album.isNotEmpty()) {
            (request("get", query, stillActive) as? JSONObject)?.candidate()
        } else null
        if (exact != null && exact.isExactFor(query)) exact.timedText()?.let { return exact to it }

        val search = request("search", query, stillActive) as? JSONArray
        val candidates = buildList {
            exact?.let(::add)
            if (search != null) {
                for (i in 0 until search.length()) search.optJSONObject(i)?.candidate()?.let(::add)
            }
        }
        val match = candidates.mapNotNull { item -> item.scoreFor(query)?.let { item to it } }
            .sortedWith(compareByDescending<Pair<LrclibCandidate, Int>> { it.second }
                .thenByDescending { it.first.wordFile != null })
            .firstNotNullOfOrNull { (item, _) -> item.timedText()?.let { item to it } }
        if (match == null && search != null) {
            misses[query] = SystemClock.elapsedRealtime() + MISS_TTL_MS
            if (misses.size > 128) misses.remove(misses.keys.first())
        }
        return match
    }

    private fun request(operation: String, query: LrclibQuery, stillActive: () -> Boolean): Any? {
        val now = SystemClock.elapsedRealtime()
        if (now < retryAt || !stillActive() || Thread.currentThread().isInterrupted) return null
        val delay = nextRequestAt - now
        if (delay > 0) {
            try {
                Thread.sleep(delay)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
        }

        if (!stillActive()) return null

        val uri = Uri.parse("$BASE$operation").buildUpon()
            .appendQueryParameter("track_name", query.track.title)
            .appendQueryParameter("artist_name", query.track.artist)
        if (operation == "get") {
            uri.appendQueryParameter("album_name", query.track.album)
            uri.appendQueryParameter("duration", query.durationSeconds.toString())
        }

        return runCatching {
            val connection = URL(uri.toString()).openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5_000
                connection.readTimeout = 5_000
                connection.setRequestProperty("User-Agent", "TV Audio/${BuildConfig.VERSION_NAME}")
                connection.setRequestProperty("Accept", "application/json")
                val status = connection.responseCode
                if (status == 429 || status == HttpURLConnection.HTTP_UNAVAILABLE) {
                    val fallback = if (status == 429) 30_000L else 3_000L
                    retryAt = SystemClock.elapsedRealtime() +
                        retryDelay(connection.getHeaderField("Retry-After"), fallback)
                }
                val mime = connection.contentType?.substringBefore(';')?.trim()
                if (status == HttpURLConnection.HTTP_OK && mime.equals("application/json", ignoreCase = true)) {
                    connection.inputStream.use { JSONTokener(readUtf8(it, MAX_RESPONSE_BYTES)).nextValue() }
                } else {
                    null
                }
            } finally {
                connection.disconnect()
                nextRequestAt = SystemClock.elapsedRealtime() + REQUEST_SPACING_MS
            }
        }.getOrNull()
    }

    private fun retryDelay(header: String?, fallback: Long): Long {
        val value = header?.trim() ?: return fallback
        value.toLongOrNull()?.let { return it.coerceIn(1, 86_400) * 1_000 }
        val date = runCatching {
            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
                .apply { isLenient = false }.parse(value)
        }.getOrNull()
        return date?.let { (it.time - System.currentTimeMillis()).coerceIn(1_000, 86_400_000) } ?: fallback
    }

    private fun JSONObject.candidate(): LrclibCandidate? {
        if (optBoolean("instrumental")) return null
        val text = optString("syncedLyrics", "").takeUnless { isNull("syncedLyrics") }.orEmpty()
        val words = optString("lyricsfile", "").takeIf {
            optBoolean("hasWordSync") && it.isNotBlank() && it.length <= 256 * 1024
        }
        if (words == null && (text.isBlank() || text.length > 256 * 1024)) return null
        val track = LyricsTrack.from(optString("trackName", ""), optString("artistName", ""), optString("albumName", ""))
            ?: return null
        return LrclibCandidate(track, optDouble("duration").takeIf { it in 1.0..3_600.0 }, text, words)
    }

    private fun LrclibCandidate.timedText(): String? {
        val enhanced = wordFile?.let { runCatching { Lyricsfile.enhancedLrc(it) }.getOrNull() }
        return sequenceOf(enhanced, syncedLyrics).filterNotNull().firstNotNullOfOrNull { text ->
            val withLength = durationSeconds?.let { seconds ->
                val millis = (seconds * 1000).toLong()
                val length = String.format(Locale.ROOT, "%02d:%02d.%03d", millis / 60_000,
                    millis / 1000 % 60, millis % 1000)
                "$text\n[length:$length]"
            } ?: text
            withLength.takeIf { it.toByteArray(Charsets.UTF_8).size <= 256 * 1024 &&
                runCatching { Lrc.parse(it) }.isSuccess }
        }
    }
}
