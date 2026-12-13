package com.hkfuertes.shairport

internal data class LyricWord(val from: Int, val until: Int, val atMs: Long, val endMs: Long?)

internal data class LyricLine(
    val atMs: Long,
    val text: String,
    val words: List<LyricWord> = emptyList(),
)

internal data class Lrc(
    val title: String?,
    val artist: String?,
    val album: String?,
    val durationMs: Long?,
    val lines: List<LyricLine>,
) {
    fun lineAt(positionMs: Long): Int {
        val found = lines.binarySearchBy(positionMs, selector = LyricLine::atMs)
        return if (found >= 0) found else -found - 2
    }

    companion object {
        private val timestamp = Regex("""^\[(\d{1,4}):(\d{2})(?:[.:](\d{1,3}))?]""")
        private val wordTimestamp = Regex("""<(\d{1,4}):(\d{2})(?:[.:](\d{1,3}))?>""")
        private val tag = Regex("""^\[([a-z]+):([^]]*)]$""", RegexOption.IGNORE_CASE)

        fun parse(source: String): Lrc {
            val tags = mutableMapOf<String, String>()
            val lines = mutableListOf<LyricLine>()
            for (raw in source.removePrefix("\uFEFF").lineSequence()) {
                var text = raw.trim()
                val metadata = tag.matchEntire(text)
                if (metadata != null) {
                    tags[metadata.groupValues[1].lowercase()] = metadata.groupValues[2].trim()
                    continue
                }
                val starts = mutableListOf<Long>()
                while (true) {
                    val match = timestamp.find(text) ?: break
                    val atMs = timeMs(match) ?: break
                    starts += atMs
                    text = text.substring(match.range.last + 1).trimStart()
                }
                if (starts.isEmpty()) continue
                val line = parseLine(starts.first(), text)
                for (start in starts) lines += line.shift(start - line.atMs)
            }
            require(lines.any { it.text.isNotBlank() })
            val offset = tags["offset"]?.toLongOrNull()?.coerceIn(-3_600_000, 3_600_000) ?: 0L
            val timeline = lines.map { it.shift(-offset) }.groupBy(LyricLine::atMs)
                .map { (atMs, group) ->
                    val unique = group.sortedByDescending { it.words.size }
                        .filter { it.text.isNotBlank() }.distinctBy(LyricLine::text)
                    unique.singleOrNull() ?: LyricLine(atMs, unique.joinToString("\n") { it.text })
                }.sortedBy(LyricLine::atMs)
            val duration = tags["length"]?.let { timestamp.matchEntire("[$it]") }?.let(::timeMs)
            return Lrc(tags["ti"].nonBlank(), tags["ar"].nonBlank(), tags["al"].nonBlank(), duration, timeline)
        }

        private fun parseLine(start: Long, raw: String): LyricLine {
            val tags = wordTimestamp.findAll(raw).mapNotNull { tag -> timeMs(tag)?.let { tag to it } }.toList()
            if (tags.isEmpty()) return LyricLine(start, raw)
            val text = StringBuilder(raw.substring(0, tags.first().first.range.first))
            val words = tags.mapIndexedNotNull { index, (tag, startTime) ->
                val next = tags.getOrNull(index + 1)
                val token = raw.substring(tag.range.last + 1, next?.first?.range?.first ?: raw.length)
                val from = text.length
                text.append(token)
                if (token.isBlank()) null
                else LyricWord(from, text.length, startTime, next?.second?.takeIf { it > startTime })
            }
            return LyricLine(start, text.toString(), words)
        }

        private fun LyricLine.shift(delta: Long): LyricLine = copy(
            atMs = (atMs + delta).coerceAtLeast(0),
            words = words.map { word ->
                word.copy(
                    atMs = (word.atMs + delta).coerceAtLeast(0),
                    endMs = word.endMs?.let { (it + delta).coerceAtLeast(0) },
                )
            },
        )

        private fun String?.nonBlank(): String? = this?.takeIf(String::isNotBlank)

        private fun timeMs(match: MatchResult): Long? {
            val (minutes, seconds, fraction) = match.destructured
            if (seconds.toInt() >= 60) return null
            return (minutes.toLong() * 60 + seconds.toInt()) * 1_000 +
                fraction.padEnd(3, '0').toInt()
        }
    }
}
