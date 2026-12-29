package com.hkfuertes.shairport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistNamesTest {
    @Test
    fun removesKnownHintsAtOnce() {
        assertEquals("Hoobastank", ArtistNames.display("Hoobastank • Video verfügbar"))
        assertEquals("Hoobastank", ArtistNames.display("Hoobastank • Video available"))
        assertEquals("Hoobastank", ArtistNames.withoutKnownHint("Hoobastank\u00A0•\u00A0VIDEO VERFU\u0308GBAR"))
        assertEquals("First • Second", ArtistNames.display("First • Second • Video verfügbar"))
    }

    @Test
    fun removesAnUnknownHintOnlyAfterACatalogConfirmedIt() {
        val sent = "Hoobastank • Videó elérhető"
        assertEquals(sent, ArtistNames.display(sent))
        val query = LrclibQuery(track(sent), 232)
        val short = requireNotNull(query.withShortArtist())
        assertEquals("hoobastank", short.track.artist)
        assertEquals(232, short.durationSeconds)
        val found = LrclibCandidate(track("Hoobastank"), 232.0, "[00:01.00]Test")
        assertTrue(found.isExactFor(short))

        var refreshed = 0
        ArtistNames.onConfirmed = { refreshed++ }
        try {
            repeat(2) { ArtistNames.confirm(query.track.artist) }
        } finally {
            ArtistNames.onConfirmed = null
        }
        assertEquals(1, refreshed)
        assertEquals("Hoobastank", ArtistNames.display(sent))
        assertEquals("Someone • Videó elérhető", ArtistNames.display("Someone • Videó elérhető"))
    }

    @Test
    fun keepsRealNamesWithABullet() {
        for (name in listOf("First • Second", "A•B", "• Name", "Name •", "Name • ")) {
            assertEquals(name, ArtistNames.display(name))
        }
        for (name in listOf("A•B", "• Name", "Name •", "Name • ")) assertNull(ArtistNames.shortened(name))
        // The full name comes first, so a catalog that knows it is never asked for the short one.
        assertEquals("first • second", track("First • Second").savedKeys().first().artist)
    }

    @Test
    fun leavesOtherArtistsAlone() {
        assertEquals("Hoobastank", ArtistNames.display("Hoobastank"))
        assertEquals("Video available", ArtistNames.display("Video available"))
        assertNull(ArtistNames.display(null))
        assertNull(track("Hoobastank").withShortArtist())
    }

    @Test
    fun findsLyricsSavedWithOrWithoutTheHint() {
        assertTrue(track("Hoobastank • Video verfügbar") in track("Hoobastank").savedKeys())
        assertTrue(track("Hoobastank") in track("Hoobastank • Videó elérhető").savedKeys())
        assertTrue(track("Hoobastank").withoutAlbum() in track("Hoobastank • Videó elérhető").savedKeys())
    }

    @Test
    fun importedFilesStillBelongToThePlayingTrack() {
        val playing = track("Hoobastank • Videó elérhető")
        fun target(tags: String) = LyricsLibrary.importTarget(Lrc.parse("$tags\n[00:01.00]Test"), playing)
        assertEquals(playing, target(""))
        assertEquals(track("Hoobastank"), target("[ar:Hoobastank]"))
        assertEquals(track("Hoobastank"), target("[ti:The Reason]\n[ar:Hoobastank]"))
        assertThrows(LyricsLibrary.MissingTrack::class.java) { target("[ar:Someone]") }
    }

    private fun track(artist: String) =
        requireNotNull(LyricsTrack.from("The Reason", artist, "The Reason (20th Anniversary)"))
}
