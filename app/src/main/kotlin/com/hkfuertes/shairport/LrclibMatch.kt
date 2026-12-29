package com.hkfuertes.shairport

import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class LrclibQuery(val track: LyricsTrack, val durationSeconds: Int?) {
    fun withShortArtist(): LrclibQuery? = track.withShortArtist()?.let { copy(track = it) }

    companion object {
        fun from(track: LyricsTrack, durationMs: Long): LrclibQuery? {
            if (listOf(track.title, track.artist, track.album).any { it.length > 256 }) return null
            val duration = (durationMs / 1_000.0).roundToInt().takeIf { it in 1..3_600 }
            return LrclibQuery(track, duration)
        }
    }
}

internal data class LrclibCandidate(
    val track: LyricsTrack,
    val durationSeconds: Double?,
    val syncedLyrics: String,
    val wordFile: String? = null,
) {
    fun isExactFor(query: LrclibQuery): Boolean {
        val durationDifference = durationDifference(query) ?: return false
        return track == query.track && durationDifference <= 2.0
    }

    /** Prefer the requested recording while still choosing among plausible variants. */
    fun scoreFor(query: LrclibQuery): Int? {
        val title = similarity(query.track.title, track.title)
        val artist = similarity(query.track.artist, track.artist)
        if (title < 50 || artist < 33) return null

        val album = if (query.track.album.isNotEmpty() && query.track.album == track.album) 140 else 0
        val duration = durationDifference(query)?.let { (180 - it * 12).toInt().coerceAtLeast(0) } ?: 0
        return title * 10 + artist * 8 + album + duration
    }

    private fun durationDifference(query: LrclibQuery): Double? {
        val requested = query.durationSeconds ?: return null
        return durationSeconds?.let { abs(requested - it) }
    }

    private companion object {
        val marks = Regex("\\p{M}+")
        val wordBoundary = Regex("[^\\p{L}\\p{N}]+")

        fun words(text: String): List<String> =
            Normalizer.normalize(text, Normalizer.Form.NFD).replace(marks, "")
                .split(wordBoundary).filter(String::isNotEmpty)

        fun similarity(left: String, right: String): Int {
            val a = words(left)
            val b = words(right)
            if (a.isEmpty() || b.isEmpty()) return 0
            if (a == b) return 100
            val x = a.toSet()
            val y = b.toSet()
            return 200 * x.intersect(y).size / (x.size + y.size)
        }
    }
}
