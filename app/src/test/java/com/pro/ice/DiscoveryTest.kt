package com.pro.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryTest {

    @Test
    fun activeProvidersExcludeRetiredCatalogs() {
        val ids = MusicDiscoveryRepository.providers.map { it.id }.toSet()
        assertTrue("youtube" in ids)
        assertTrue("soundcloud" in ids)
        assertTrue("audius" in ids)
        assertFalse("jamendo" in ids)
        assertFalse("archive" in ids)
        assertFalse("ccmixter" in ids)
    }

    @Test
    fun extractorSearchParserKeepsSourceIdentity() {
        val json = """{"entries":[
            {"id":"track-123","title":"Artist - Song","uploader":"Artist",
             "webpage_url":"https://soundcloud.com/artist/song","duration":180,
             "thumbnail":"https://example.com/art.jpg"}
        ]}"""
        val tracks = YtDlpCore.parseExtractorSearch(json, "soundcloud", "SoundCloud")
        assertEquals(1, tracks.size)
        assertEquals("soundcloud", tracks.single().providerId)
        assertEquals("track-123", tracks.single().trackId)
        assertEquals(180_000L, tracks.single().durationMs)
        assertFalse(tracks.single().downloadable)
    }

    @Test
    fun licenseGating() {
        assertTrue(DiscoveryLogic.isDownloadableLicense("Attribution (4.0)", "https://creativecommons.org/licenses/by/4.0/"))
        assertTrue(DiscoveryLogic.isDownloadableLicense("CC0 Public Domain", "https://creativecommons.org/publicdomain/zero/1.0/"))
        assertFalse(DiscoveryLogic.isDownloadableLicense("All Rights Reserved", null))
        assertFalse(DiscoveryLogic.isDownloadableLicense("", null))
        assertFalse(DiscoveryLogic.isDownloadableLicense("Unknown", "https://example.com/license"))
    }

    @Test
    fun resumeLogic() {
        assertEquals(
            DiscoveryLogic.ResumeAction.Append,
            DiscoveryLogic.resumeAction(existingBytes = 1000, responseCode = 206)
        )
        assertEquals(
            DiscoveryLogic.ResumeAction.Restart,
            DiscoveryLogic.resumeAction(existingBytes = 1000, responseCode = 200)
        )
        assertEquals(
            DiscoveryLogic.ResumeAction.Fail,
            DiscoveryLogic.resumeAction(existingBytes = 1000, responseCode = 404)
        )
    }

    @Test
    fun downloadTaskRoundTripAndInterruptedState() {
        val task = DownloadTask(
            id = "abc", trackKey = "youtube:1", providerName = "YouTube",
            title = "T", artist = "A", album = "Al", url = "https://x/y.mp3",
            artworkUrl = null, licenseName = "CC BY",
            status = DownloadStatus.Downloading,
            downloadedBytes = 500, totalBytes = 1000, fileName = "A - T.mp3"
        )
        val restored = DownloadTask.fromJson(task.toJson())!!
        // Process death mid-download restores as queued for resume.
        assertEquals(DownloadStatus.Queued, restored.status)
        assertEquals(500L, restored.downloadedBytes)
        assertEquals(0.5f, restored.progress, 0.001f)
    }

    @Test
    fun duplicateDetection() {
        val track = OnlineTrack(
            providerId = "youtube", providerName = "YouTube", trackId = "abc",
            title = "Song", artist = "Artist", album = "", durationMs = 1000,
            artworkUrl = null, previewUrl = null, downloadUrl = "https://youtube.com/watch?v=abc",
            licenseName = "YouTube", licenseUrl = null, sourceUrl = null, genre = "", sizeBytes = 0
        )
        assertTrue(DiscoveryLogic.isDuplicate(listOf(track.key), track))
        assertFalse(DiscoveryLogic.isDuplicate(listOf("youtube:other"), track))
    }

    @Test
    fun blackWhitePalettesAreStrictlyGrayscale() {
        for (variant in BlackWhiteVariant.entries) {
            val tokens = blackWhiteTokens(variant)
            assertTrue(tokens.monochrome)
            val colors = listOf(
                tokens.background, tokens.backgroundElevated, tokens.surface,
                tokens.surfaceVariant, tokens.textPrimary, tokens.textSecondary,
                tokens.textTertiary, tokens.accent, tokens.onAccent,
                tokens.accentSecondary, tokens.danger, tokens.glassTint,
                tokens.glassFill, tokens.glassFillStrong, tokens.glassBorderTop,
                tokens.glassBorderBottom, tokens.hairline, tokens.scrim
            )
            for (color in colors) {
                assertEquals(
                    "variant=$variant color=$color",
                    color.red, color.green, 0.001f
                )
                assertEquals(color.green, color.blue, 0.001f)
            }
        }
        // Artwork-derived colors desaturate under BLACK & WHITE.
        val gray = androidx.compose.ui.graphics.Color(0xFF1B7FD4).toGrayscale()
        assertEquals(gray.red, gray.green, 0.001f)
        assertEquals(gray.green, gray.blue, 0.001f)
    }
}
