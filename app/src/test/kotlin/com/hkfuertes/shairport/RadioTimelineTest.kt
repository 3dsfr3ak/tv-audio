package com.hkfuertes.shairport

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioTimelineTest {
    private val first = EngineStatus.Track(title = "First", playbackActive = true, durationMs = 180_000)

    @After
    fun reset() = EngineStatus.playing(false)

    @Test
    fun rejectsStationPositionUntilAnInStreamTrackChange() {
        EngineStatus.updateTrack(first, null, 1_200_000, true, 10_000)
        assertTrue(EngineStatus.radioTiming)
        assertNull(EngineStatus.songPosition(12_000))

        val next = first.copy(title = "Second")
        EngineStatus.updateTrack(next, null, 1_250_000, true, 20_000)
        assertEquals(SongPosition(2_000, estimated = true), EngineStatus.songPosition(22_000))
        EngineStatus.updateTrack(next, null, 1_253_000, false, 23_000)
        assertEquals(SongPosition(3_000, estimated = true), EngineStatus.songPosition(40_000))
        EngineStatus.updateTrack(next, null, 1_253_000, true, 41_000)
        assertEquals(SongPosition(4_000, estimated = true), EngineStatus.songPosition(42_000))
        EngineStatus.playing(false)
        assertNull(EngineStatus.songPosition(42_100))
    }

    @Test
    fun givesReceiverPlayoutPriorityAndStillUsesAValidSenderPosition() {
        EngineStatus.updateTrack(first, null, 8_000, true, 9_000)
        assertEquals(SongPosition(8_000), EngineStatus.songPosition(9_000))
        EngineStatus.updateTrack(first, LyricsTiming(8_250, 9_100), 8_500, true, 9_100)
        assertEquals(SongPosition(8_350), EngineStatus.songPosition(9_200))
        assertFalse(EngineStatus.radioTiming)
    }
}
