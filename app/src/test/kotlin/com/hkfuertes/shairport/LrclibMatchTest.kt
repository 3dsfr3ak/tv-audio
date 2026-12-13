package com.hkfuertes.shairport

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LrclibMatchTest {
    @Test
    fun choosesClosestRecordingWhenThereIsNoExactMatch() {
        val query = LrclibQuery(key("Night Signal", "Test Artist", "Studio Album"), 216)
        val short = candidate("Night Signal", "Test Artist", "Studio Album", 183.0)
        val close = candidate("Night Signal", "Test Artist", "Compilation", 215.0)
        assertFalse(close.isExactFor(query))
        assertTrue(close.scoreFor(query)!! > short.scoreFor(query)!!)
    }

    @Test
    fun permitsDifferentVersionsWhenArtistAndTitleStillMatch() {
        val query = LrclibQuery(key("Night Signal - Live", "Test Artist", ""), null)
        assertTrue(candidate("Night Signal", "Test Artist", "Studio Album", 217.0).scoreFor(query) != null)
        assertNull(candidate("Unrelated Song", "Test Artist", "Studio Album", 217.0).scoreFor(query))
    }

    @Test
    fun givesPreferredAlbumPriorityWhenDurationsAreClose() {
        val query = LrclibQuery(key("Night Signal", "Test Artist", "Studio Album"), 216)
        val original = candidate("Night Signal", "Test Artist", "Studio Album", 217.0)
        val compilation = candidate("Night Signal", "Test Artist", "Compilation", 216.0)
        assertTrue(original.isExactFor(query))
        assertTrue(original.scoreFor(query)!! > compilation.scoreFor(query)!!)
    }

    private fun candidate(title: String, artist: String, album: String, duration: Double) =
        LrclibCandidate(key(title, artist, album), duration, "[00:01.00]Test")

    private fun key(title: String, artist: String, album: String) =
        requireNotNull(LyricsTrack.from(title, artist, album))
}
