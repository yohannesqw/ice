package com.pro.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryTest {

    // Trimmed from a real ccMixter API response captured 2026-12-18
    // (GET https://ccmixter.org/api/query?f=json&limit=2&search=piano).
    private val ccMixterFixture = """
        [{"upload_id":71589,"upload_name":"Slow Piano - Watered Down Swiss Miss",
          "user_name":"matthew_c_wright","user_real_name":"matthew_c_wright",
          "license_url":"https://creativecommons.org/licenses/by/4.0/",
          "license_name":"Attribution (4.0)",
          "file_page_url":"https://ccmixter.org/files/matthew_c_wright/71589",
          "upload_extra":{"usertags":"instrumental,piano"},
          "files":[{"file_name":"matthew_c_wright_-_Slow_Piano.mp3",
            "file_format_info":{"ps":"2:23","mime_type":"audio/mpeg"},
            "download_url":"https://ccmixter.org/content/matthew_c_wright/matthew_c_wright_-_Slow_Piano.mp3",
            "file_rawsize":12377155}]}]
    """.trimIndent()

    // Trimmed from a real Internet Archive advancedsearch response captured
    // 2026-12-18 (title:(jazz) AND mediatype:audio AND licenseurl CC).
    private val archiveFixture = """
        {"response":{"numFound":4112,"docs":[
          {"creator":"Robert Bullington & Douglas Miller",
           "identifier":"JazzDiscoveries_February_2011",
           "licenseurl":"http://creativecommons.org/licenses/by-nc-nd/3.0/",
           "title":"Jazz Discoveries of Hoagy Carmichael"},
          {"identifier":"no-license-item","title":"Unlicensed","creator":"Someone"}
        ]}}
    """.trimIndent()

    @Test
    fun ccMixterParsesRealResponse() {
        val tracks = CcMixterProvider.parse(ccMixterFixture)
        assertEquals(1, tracks.size)
        val track = tracks.single()
        assertEquals("ccmixter", track.providerId)
        assertEquals("71589", track.trackId)
        assertEquals("matthew_c_wright", track.artist)
        assertEquals(143_000L, track.durationMs)
        assertEquals(12_377_155L, track.sizeBytes)
        assertTrue(track.downloadable)
    }

    @Test
    fun archiveDocsRequireLicense() {
        val docs = InternetArchiveProvider.parseSearchDocs(archiveFixture)
        assertEquals(1, docs.size)
        assertEquals("JazzDiscoveries_February_2011", docs.single().optString("identifier"))
        assertEquals(
            "CC BY-NC-ND",
            DiscoveryLogic.licenseLabel("http://creativecommons.org/licenses/by-nc-nd/3.0/", "")
        )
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
            id = "abc", trackKey = "ccmixter:1", providerName = "ccMixter",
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
        val track = CcMixterProvider.parse(ccMixterFixture).single()
        assertTrue(DiscoveryLogic.isDuplicate(listOf(track.key), track))
        assertFalse(DiscoveryLogic.isDuplicate(listOf("archive:other"), track))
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
