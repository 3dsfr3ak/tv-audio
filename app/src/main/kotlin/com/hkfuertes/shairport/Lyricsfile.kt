package com.hkfuertes.shairport

import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.util.Locale

/** Converts LRCLIB's word timing to the same enhanced LRC used for imported files. */
internal object Lyricsfile {
    private const val MAX_TIME_MS = 6 * 3_600_000L

    fun enhancedLrc(source: String): String? {
        val options = LoaderOptions().apply {
            maxAliasesForCollections = 0
            nestingDepthLimit = 12
            codePointLimit = 256 * 1024
            isAllowDuplicateKeys = false
        }
        val root = Yaml(SafeConstructor(options)).load<Any?>(source) as? Map<*, *> ?: return null
        val lines = root["lines"] as? List<*> ?: return null
        var hasWords = false
        val lrc = buildString {
            for (row in lines) {
                val line = row as? Map<*, *> ?: continue
                val start = time(line["start_ms"]) ?: continue
                val text = line.lyric()
                val words = line["words"] as? List<*>
                val timed = words?.let { enhance(text, it, time(line["end_ms"])) }
                if (timed != null) hasWords = true
                append('[').append(timestamp(start)).append(']')
                append(timed ?: text).append('\n')
            }
        }
        return lrc.takeIf { hasWords }
    }

    private fun enhance(line: String, tokens: List<*>, lineEnd: Long?): String? {
        val timed = StringBuilder()
        var cursor = 0
        var minimumStart = -1L
        for ((index, item) in tokens.withIndex()) {
            val word = item as? Map<*, *> ?: return null
            val start = time(word["start_ms"]) ?: return null
            val end = time(word["end_ms"]) ?: lineEnd?.takeIf { index == tokens.lastIndex }
            if (start < minimumStart || end != null && end <= start) return null
            val token = word.lyric()
            if (token.isBlank()) return null
            val at = line.indexOf(token, cursor)
            if (at < 0) return null
            timed.append(line, cursor, at).append('<').append(timestamp(start)).append('>').append(token)
            if (end != null) timed.append('<').append(timestamp(end)).append('>')
            cursor = at + token.length
            minimumStart = end ?: start
        }
        if (tokens.isEmpty()) return null
        return timed.append(line, cursor, line.length).toString()
    }

    private fun Map<*, *>.lyric(): String =
        (this["text"] as? String).orEmpty().replace('\n', ' ').replace('\r', ' ')

    private fun time(value: Any?): Long? =
        (value as? Number)?.toLong()?.takeIf { it in 0..MAX_TIME_MS }

    private fun timestamp(ms: Long): String =
        String.format(Locale.ROOT, "%02d:%02d.%03d", ms / 60_000, ms / 1_000 % 60, ms % 1_000)
}
