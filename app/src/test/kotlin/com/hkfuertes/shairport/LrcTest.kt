package com.hkfuertes.shairport

import org.junit.Assert.assertEquals
import org.junit.Test

class LrcTest {
    @Test
    fun parsesRepeatedTimestampsAndUsesLineAtPlaybackPosition() {
        val lyrics = Lrc.parse("\uFEFF" + """
            [ti:Night Signal]
            [ar:Test Artist]
            [al:Test Album]
            [length:03:31.125]
            [00:01.50][00:03.5]<00:01.50>First line
            [offset:+500]
            [00:02.120]Second line
            [00:04]
        """.trimIndent())

        assertEquals("Night Signal", lyrics.title)
        assertEquals("Test Artist", lyrics.artist)
        assertEquals("Test Album", lyrics.album)
        assertEquals(211_125L, lyrics.durationMs)
        assertEquals(listOf(1_000L, 1_620L, 3_000L, 3_500L), lyrics.lines.map(LyricLine::atMs))
        assertEquals(-1, lyrics.lineAt(999))
        assertEquals("First line", lyrics.lines[lyrics.lineAt(1_000)].text)
        assertEquals("Second line", lyrics.lines[lyrics.lineAt(2_999)].text)
        assertEquals("First line", lyrics.lines[lyrics.lineAt(3_000)].text)
        assertEquals("", lyrics.lines[lyrics.lineAt(4_000)].text)
    }

    @Test
    fun keepsWordTimingsAndShiftsThemWithRepeatedLinesAndOffset() {
        val lyrics = Lrc.parse("""
            [offset:100]
            [00:01.000][00:03.000]<00:01.100>Hel<00:01.300>lo <00:01.700>again<00:02.500>
        """.trimIndent())

        assertEquals("Hello again", lyrics.lines[0].text)
        assertEquals(listOf(1_000L, 1_200L, 1_600L), lyrics.lines[0].words.map { it.atMs })
        assertEquals(listOf(3_000L, 3_200L, 3_600L), lyrics.lines[1].words.map { it.atMs })
        assertEquals(LyricWord(6, 11, 3_600L, 4_400L), lyrics.lines[1].words.last())
    }

    @Test
    fun convertsLrclibWordTimesAndPreservesTheGapBetweenWords() {
        val lrc = Lyricsfile.enhancedLrc("""
            version: '1.0'
            lines:
              - text: Bright sky
                start_ms: 1000
                words:
                  - {text: Bright, start_ms: 1000, end_ms: 1200}
                  - {text: sky, start_ms: 1400, end_ms: 1800}
              - text: Another line
                start_ms: 2000
                end_ms: 2600
                words:
                  - {text: Another, start_ms: 2000}
                  - {text: line, start_ms: 2300}
        """.trimIndent())!!
        val lines = Lrc.parse(lrc).lines
        assertEquals("Bright sky", lines[0].text)
        assertEquals(listOf(LyricWord(0, 6, 1000, 1200), LyricWord(7, 10, 1400, 1800)), lines[0].words)
        assertEquals("Another line", lines[1].text)
        assertEquals(listOf(2300L, 2600L), lines[1].words.map { it.endMs })
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUntimedFiles() {
        Lrc.parse("[ti:An ordinary text file]\nThis has no timestamps.")
    }

    @Test
    fun timingUsesReceiverPlayoutAndStopsAdvancingWithoutFrames() {
        val timing = LyricsTiming(frameMs = 2_000, audibleAtMs = 10_000)
        assertEquals(1_850L, timing.positionAt(9_850))
        assertEquals(2_175L, timing.positionAt(10_175))
        assertEquals(2_375L, timing.positionAt(13_000))
    }
}
