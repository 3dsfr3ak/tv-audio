package com.hkfuertes.shairport

import android.app.Activity
import android.net.Uri
import android.view.TextureView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Plays a silent, square Apple Music cover in the foreground artwork frame. */
internal class MotionArtwork(
    private val activity: Activity,
    private val view: TextureView,
) {
    private val io = Executors.newSingleThreadExecutor()
    private val catalog = LinkedHashMap<LyricsTrack, String>(16, 0.75f, true)
    private var fetch: Future<*>? = null
    private var track: LyricsTrack? = null
    private var player: ExoPlayer? = null

    init {
        view.isOpaque = false
        view.alpha = 0f
    }

    fun show(target: LyricsTrack?) {
        if (target == track) return
        track = target
        fetch?.cancel(true)
        release()
        if (target == null) return
        catalog[target]?.let {
            prepare(it)
            return
        }
        fetch = io.submit {
            val result = runCatching { MotionCatalog.find(target) }.getOrNull() ?: return@submit
            if (Thread.currentThread().isInterrupted) return@submit
            activity.runOnUiThread {
                if (track != target || activity.isDestroyed) return@runOnUiThread
                catalog[target] = result
                if (catalog.size > 24) catalog.remove(catalog.keys.first())
                prepare(result)
            }
        }
    }

    fun close() {
        show(null)
        io.shutdownNow()
    }

    private fun prepare(url: String) {
        release()
        try {
            val video = ExoPlayer.Builder(activity).build()
            player = video
            video.volume = 0f
            video.trackSelectionParameters = video.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
            video.repeatMode = Player.REPEAT_MODE_ONE
            video.setVideoTextureView(view)
            video.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    if (player === video) view.alpha = 1f
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (player === video) release()
                }
            })
            video.setMediaItem(MediaItem.fromUri(url))
            video.prepare()
            video.play()
        } catch (_: Exception) {
            release()
        }
    }

    private fun release() {
        view.alpha = 0f
        val video = player
        player = null
        video?.release()
    }
}

internal object MotionCatalog {
    private const val APPLE_PAGE_LIMIT = 2 * 1024 * 1024
    private val squareArtwork = Regex(
        """"(?:motionDetailSquare|motionSquareVideo1x1|backgroundMotion1x1)"\s*:\s*\{[^<]{0,1800}?"video"\s*:\s*"([^"]+\.m3u8[^"]*)"""",
    )

    /** Searches for the full artist first, then without a last " • …" segment (see [ArtistNames]). */
    fun find(track: LyricsTrack): String? {
        if (listOf(track.title, track.artist, track.album).any { it.length > 256 }) return null
        val full = search(track)
        val short = track.withShortArtist()
        if (short == null || full.known || !full.answered) return full.clip
        val fallback = search(short)
        if (fallback.known) ArtistNames.confirm(track.artist)
        return fallback.clip
    }

    /** [known]: the catalog has the song; [answered]: every country replied. */
    private class Result(val clip: String?, val known: Boolean, val answered: Boolean)

    private fun search(track: LyricsTrack): Result {
        val alternatives = mutableListOf<Collection>()
        var known = false
        var answered = true
        for (country in listOf("de", "us")) {
            val reply = runCatching { collections(track, country) }.getOrNull()
            if (reply == null) answered = false
            val matches = reply.orEmpty()
            if (matches.isNotEmpty()) known = true
            val exact = matches.filter { track.album.isNotEmpty() && it.album == track.album }
            exact.firstNotNullOfOrNull(::clip)?.let { return Result(it, known, answered) }
            alternatives += matches - exact.toSet()
        }
        // Compilations and playlists can label a recording with a different album.
        // Fall back to the catalog's releases of the same song and artist.
        val clip = alternatives.distinctBy(Collection::id).take(4).firstNotNullOfOrNull(::clip)
        return Result(clip, known, answered)
    }

    private data class Collection(val country: String, val id: Long, val album: String)

    private fun clip(collection: Collection): String? = runCatching {
        val page = get("https://music.apple.com/${collection.country}/album/${collection.id}", APPLE_PAGE_LIMIT)
            ?: return@runCatching null
        val master = squareUrl(page) ?: return@runCatching null
        val playlist = get(master.toString(), 64 * 1024) ?: return@runCatching null
        selectVariant(master, playlist)?.toString()
    }.getOrNull()

    private fun collections(track: LyricsTrack, country: String): List<Collection>? {
        val url = Uri.parse("https://itunes.apple.com/search").buildUpon()
            .appendQueryParameter("term", "${track.title} ${track.artist}")
            .appendQueryParameter("country", country)
            .appendQueryParameter("media", "music")
            .appendQueryParameter("entity", "song")
            .appendQueryParameter("limit", "25")
            .build()
        val response = get(url.toString(), 256 * 1024) ?: return null
        val rows = JSONObject(response).optJSONArray("results") ?: return emptyList()
        return buildList {
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val candidate = LyricsTrack.from(row.optString("trackName"), row.optString("artistName"),
                    row.optString("collectionName")) ?: continue
                val id = row.optLong("collectionId")
                if (id > 0L && candidate.withoutAlbum() == track.withoutAlbum()) {
                    add(Collection(country, id, candidate.album))
                }
            }
        }.distinctBy(Collection::id)
    }

    internal fun squareUrl(html: String): URI? =
        squareArtwork.findAll(html).firstNotNullOfOrNull {
            val raw = it.groupValues[1].replace("\\/", "/").replace("&amp;", "&")
            runCatching { URI(raw) }.getOrNull()?.takeIf(::isAppleVideo)
        }

    internal fun selectVariant(master: URI, body: String): URI? {
        val lines = body.lineSequence().map(String::trim).toList()
        if (lines.firstOrNull() != "#EXTM3U") return null
        val variants = lines.zipWithNext().mapNotNull { (info, url) ->
            if (!info.startsWith("#EXT-X-STREAM-INF:") || url.startsWith('#')) return@mapNotNull null
            val size = Regex("""RESOLUTION=(\d+)x(\d+)""").find(info) ?: return@mapNotNull null
            val width = size.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            val height = size.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            if (maxOf(width, height) !in 1..640 || !info.contains("avc1", ignoreCase = true)) return@mapNotNull null
            val uri = runCatching { master.resolve(url) }.getOrNull()?.takeIf(::isAppleVideo)
                ?: return@mapNotNull null
            maxOf(width, height) to uri
        }
        return variants.maxByOrNull { it.first }?.second
    }

    private fun isAppleVideo(uri: URI): Boolean =
        uri.scheme == "https" && uri.host == "mvod.itunes.apple.com" && uri.userInfo == null &&
            uri.port == -1 && uri.path.endsWith(".m3u8")

    private fun get(url: String, limit: Int): String? {
        val initial = URI(url)
        var current = initial
        repeat(3) {
            if (Thread.currentThread().isInterrupted) return null
            val http = current.toURL().openConnection() as HttpURLConnection
            try {
                http.connectTimeout = 2_500
                http.readTimeout = 4_000
                http.instanceFollowRedirects = false
                http.setRequestProperty("User-Agent", "Mozilla/5.0 (Android TV) TV Audio")
                when (http.responseCode) {
                    200 -> return http.inputStream.use { readUtf8(it, limit) }
                    301, 302, 307, 308 -> {
                        val target = current.resolve(http.getHeaderField("Location") ?: return null)
                        if (target.host != initial.host || target.scheme != "https" ||
                            target.userInfo != null || target.port != -1) return null
                        current = target
                    }
                    else -> return null
                }
            } finally {
                http.disconnect()
            }
        }
        return null
    }
}
