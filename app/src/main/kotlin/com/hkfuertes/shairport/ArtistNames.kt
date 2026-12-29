package com.hkfuertes.shairport

import java.util.Collections

/**
 * Spotify appends a translated hint to the artist of songs that have a video, for example
 * "Hoobastank • Video verfügbar". A bullet can also be part of a real name, so only known hints are
 * removed at once. Any other last segment stays until a catalog knows the title under the shorter
 * artist, but not under the full one.
 */
internal object ArtistNames {
    private const val BULLET = '•'

    /** Only the German wording has been seen in practice; the others are likely translations. */
    val knownHints = listOf(
        "video verfügbar",
        "video available",
        "vidéo disponible",
        "vídeo disponible",
        "video disponible",
        "video disponibile",
        "vídeo disponível",
        "video beschikbaar",
    )

    private val confirmed: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())

    /** Tells the media session about a confirmation; the screen follows [EngineStatus]. */
    @Volatile var onConfirmed: (() -> Unit)? = null

    /** The artist without the last " • …" segment, null if there is none. */
    fun shortened(artist: String): String? {
        val bullet = artist.lastIndexOf(BULLET)
        if (bullet <= 0 || bullet == artist.lastIndex) return null
        if (!artist[bullet - 1].isSpace() || !artist[bullet + 1].isSpace()) return null
        val name = artist.substring(0, bullet).trimEnd { it.isSpace() }
        return name.takeIf { it.isNotBlank() && artist.substring(bullet + 1).any { char -> !char.isSpace() } }
    }

    /** Removes a known hint and leaves every other artist as it is. */
    fun withoutKnownHint(artist: String?): String? {
        if (artist == null) return null
        val name = shortened(artist) ?: return artist
        val hint = LyricsTrack.normalize(artist.substringAfterLast(BULLET).trim { it.isSpace() })
        return if (hint in knownHints) name else artist
    }

    /** What to show: without a known hint or one that a catalog has confirmed. */
    fun display(artist: String?): String? {
        val name = withoutKnownHint(artist) ?: return null
        return if (LyricsTrack.normalize(name) in confirmed) shortened(name) ?: name else name
    }

    /** A catalog has the title under [shortened] of this artist, but not under the full one. */
    fun confirm(artist: String) {
        synchronized(confirmed) {
            if (!confirmed.add(LyricsTrack.normalize(artist))) return
            if (confirmed.size > 128) confirmed.remove(confirmed.first())
        }
        EngineStatus.artistConfirmed()
        onConfirmed?.invoke()
    }

    private fun Char.isSpace() = isWhitespace() || this == '\u00A0'
}
