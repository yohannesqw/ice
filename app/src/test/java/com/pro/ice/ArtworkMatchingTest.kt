package com.pro.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkMatchingTest {

    @Test
    fun normalizeStripsNoise() {
        assertEquals("perfect", ArtworkMatching.normalize("Perfect (feat. Someone)"))
        assertEquals("divide", ArtworkMatching.normalize("÷ (Divide)"))
        assertEquals("divide", ArtworkMatching.normalize("Divide (Deluxe Edition)"))
        assertEquals("beyonce", ArtworkMatching.normalize("Beyoncé"))
        assertEquals("beatles", ArtworkMatching.normalize("The Beatles"))
        assertEquals("song", ArtworkMatching.normalize("Song - Remastered 2011"))
    }

    @Test
    fun exactAlbumMatchPassesThreshold() {
        val score = ArtworkMatching.confidence(
            songTitle = "Perfect", songArtist = "Ed Sheeran", songAlbum = "Divide",
            candidateTitle = "", candidateArtist = "Ed Sheeran", candidateAlbum = "÷ (Divide)"
        )
        assertTrue("score=$score", score >= ArtworkMatching.CONFIDENCE_THRESHOLD)
    }

    @Test
    fun sameTitleDifferentArtistIsRejected() {
        val score = ArtworkMatching.confidence(
            songTitle = "Perfect", songArtist = "Ed Sheeran", songAlbum = "Divide",
            candidateTitle = "Perfect", candidateArtist = "One Direction",
            candidateAlbum = "Made in the A.M."
        )
        assertTrue("score=$score", score < ArtworkMatching.CONFIDENCE_THRESHOLD)
    }

    @Test
    fun wrongAlbumSameArtistIsRejected() {
        val score = ArtworkMatching.confidence(
            songTitle = "Perfect", songArtist = "Ed Sheeran", songAlbum = "Divide",
            candidateTitle = "Perfect", candidateArtist = "Ed Sheeran",
            candidateAlbum = "Multiply"
        )
        assertTrue("score=$score", score < ArtworkMatching.CONFIDENCE_THRESHOLD)
    }

    @Test
    fun unknownAlbumUsesTitleAndArtist() {
        val good = ArtworkMatching.confidence(
            songTitle = "Perfect", songArtist = "Ed Sheeran", songAlbum = "Unknown album",
            candidateTitle = "Perfect", candidateArtist = "Ed Sheeran", candidateAlbum = "Divide"
        )
        val bad = ArtworkMatching.confidence(
            songTitle = "Perfect", songArtist = "Ed Sheeran", songAlbum = "Unknown album",
            candidateTitle = "Perfect", candidateArtist = "Pink", candidateAlbum = "The Truth About Love"
        )
        assertTrue("good=$good", good >= ArtworkMatching.CONFIDENCE_THRESHOLD)
        assertTrue("bad=$bad", bad < ArtworkMatching.CONFIDENCE_THRESHOLD)
    }

    @Test
    fun cacheKeySharedAcrossAlbumTracks() {
        val a = ArtworkMatching.cacheKey("Perfect", "Ed Sheeran", "Divide")
        val b = ArtworkMatching.cacheKey("Shape of You", "Ed Sheeran", "Divide")
        val c = ArtworkMatching.cacheKey("Perfect", "Ed Sheeran", "Multiply")
        assertEquals(a, b)
        assertNotEquals(a, c)
        assertEquals(32, a.length)
    }

    @Test
    fun cacheKeyFallsBackToTrackWhenAlbumUnknown() {
        val a = ArtworkMatching.cacheKey("Perfect", "Ed Sheeran", "Unknown album")
        val b = ArtworkMatching.cacheKey("Shape of You", "Ed Sheeran", "Unknown album")
        assertNotEquals(a, b)
    }

    @Test
    fun fallbackSeedAndInitialsAreDeterministic() {
        val first = ArtworkMatching.fallbackSeed("Ed Sheeran", "Divide", "Perfect")
        val second = ArtworkMatching.fallbackSeed("Ed Sheeran", "Divide", "Perfect")
        val other = ArtworkMatching.fallbackSeed("Adele", "25", "Hello")
        assertEquals(first, second)
        assertNotEquals(first, other)
        assertEquals("ES", ArtworkMatching.initials("Ed Sheeran", "Divide"))
        assertEquals("AD", ArtworkMatching.initials("Adele", "25"))
        assertEquals("ICE", ArtworkMatching.initials("Unknown artist", "Unknown album"))
    }
}
