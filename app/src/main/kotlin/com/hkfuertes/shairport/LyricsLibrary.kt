package com.hkfuertes.shairport

import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

@ConsistentCopyVisibility
internal data class LyricsTrack private constructor(val title: String, val artist: String, val album: String) {
    fun withoutAlbum(): LyricsTrack = copy(album = "")

    /** The same track without the artist's last " • …" segment, null if there is none. */
    fun withShortArtist(): LyricsTrack? = ArtistNames.shortened(artist)?.let { copy(artist = it) }

    /** Keys of saved lyrics for this track, including those saved while a hint was still in the artist. */
    fun savedKeys(): List<LyricsTrack> =
        (listOfNotNull(this, withShortArtist()) + ArtistNames.knownHints.map { copy(artist = "$artist • $it") })
            .flatMap { listOf(it, it.withoutAlbum()) }.distinct()

    companion object {
        private val spaces = Regex("\\s+")

        fun from(title: String?, artist: String?, album: String?): LyricsTrack? {
            val name = normalize(title)
            val performer = normalize(artist)
            return if (name.isBlank() || performer.isBlank()) null
            else LyricsTrack(name, performer, normalize(album))
        }

        fun normalize(text: String?): String =
            Normalizer.normalize(text.orEmpty().trim().replace(spaces, " "), Normalizer.Form.NFC)
                .lowercase(Locale.ROOT)
    }
}

/** Imports a bounded UTF-8 copy into app-private storage, keyed by AirPlay's track metadata. */
internal class LyricsLibrary(private val directory: File) {
    data class Saved(val file: File, val lyrics: Lrc) {
        fun remove() = AtomicFile(file).delete()
    }

    class MissingTrack : IllegalArgumentException()

    fun import(input: InputStream, activeTrack: LyricsTrack?) {
        val text = readUtf8(input, MAX_FILE_BYTES)
        val lyrics = Lrc.parse(text)
        write(fileFor(importTarget(lyrics, activeTrack)), text)
    }

    fun findOnline(query: LrclibQuery): Saved? = readSaved(onlineFile(query))

    fun saveOnline(query: LrclibQuery, text: String): Saved {
        val lyrics = Lrc.parse(text)
        val file = onlineFile(query)
        write(file, text)
        directory.listFiles { entry -> entry.extension == "lrc" && entry != file }
            ?.sortedByDescending(File::lastModified)?.drop(127)?.forEach(File::delete)
        return Saved(file, lyrics)
    }

    private fun onlineFile(query: LrclibQuery): File =
        fileFor(query.track, query.durationSeconds?.toString() ?: "unknown")

    private fun write(destination: File, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_FILE_BYTES)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create lyrics folder")
        val file = AtomicFile(destination)
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (error: IOException) {
            file.failWrite(output)
            throw error
        }
    }

    fun find(track: LyricsTrack, durationMs: Long): Saved? =
        track.savedKeys().firstNotNullOfOrNull { key ->
            val found = readSaved(fileFor(key)) ?: return@firstNotNullOfOrNull null
            val length = found.lyrics.durationMs
            found.takeUnless { durationMs > 0 && length != null && abs(length - durationMs) > 3_000 }
        }

    private fun readSaved(file: File): Saved? = runCatching {
        Saved(file, AtomicFile(file).openRead().use { Lrc.parse(readUtf8(it, MAX_FILE_BYTES)) })
    }.getOrNull()

    private fun fileFor(track: LyricsTrack, suffix: String? = null): File {
        val identifier = listOfNotNull(track.title, track.artist, track.album, suffix).joinToString("\u0000")
        val digest = MessageDigest.getInstance("SHA-256").digest(identifier.toByteArray(Charsets.UTF_8))
        return File(directory, digest.joinToString("") { "%02x".format(it) } + ".lrc")
    }

    companion object {
        private const val MAX_FILE_BYTES = 256 * 1024

        /** The track a file belongs to: its own tags, completed by the playing track if they agree. */
        fun importTarget(lyrics: Lrc, activeTrack: LyricsTrack?): LyricsTrack {
            val active = listOfNotNull(activeTrack, activeTrack?.withShortArtist())
            val tagged = LyricsTrack.from(lyrics.title, lyrics.artist, lyrics.album)
            if (tagged == null) {
                val current = activeTrack ?: throw MissingTrack()
                val matching = LyricsTrack.from(lyrics.title ?: current.title, lyrics.artist ?: current.artist, current.album)
                return active.firstOrNull { it == matching } ?: throw MissingTrack()
            }
            if (tagged.album.isNotEmpty()) return tagged
            return active.firstOrNull { it.withoutAlbum() == tagged } ?: tagged
        }
    }
}

internal fun readUtf8(input: InputStream, limit: Int): String {
    val bytes = ByteArray(limit + 1)
    var size = 0
    while (size < bytes.size) {
        val count = input.read(bytes, size, bytes.size - size)
        if (count <= 0) break
        size += count
    }
    require(size <= limit)
    return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 0, size)).toString()
}
