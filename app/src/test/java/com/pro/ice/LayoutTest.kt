package com.pro.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutTest {

    private fun assertFits(fit: NowPlayingFit, availableHeight: Float, maxArtwork: Float) {
        assertFalse("expected no scroll fallback: $fit", fit.needsScroll)
        assertTrue(
            "total ${fit.totalHeightDp} exceeds available $availableHeight: $fit",
            fit.totalHeightDp <= availableHeight + 0.01f
        )
        assertTrue(
            "artwork ${fit.artworkDp} below minimum: $fit",
            fit.artworkDp >= 140f - 0.01f
        )
        assertTrue(
            "artwork ${fit.artworkDp} above maximum $maxArtwork: $fit",
            fit.artworkDp <= maxArtwork + 0.01f
        )
        assertTrue("slack must not be negative: $fit", fit.slackDp >= 0f)
    }

    @Test
    fun cinematicFitsShortStandardTall() {
        // 412dp-wide phone; available height after window insets.
        for (height in listOf(640f, 800f, 915f)) {
            val fit = computeNowPlayingFit(412f, height, FitLayout.Cinematic)
            assertFits(fit, height, maxArtwork = 360f)
            assertFalse(fit.landscapeColumns)
        }
    }

    @Test
    fun immersiveFitsShortStandardTall() {
        for (height in listOf(640f, 800f, 915f)) {
            val fit = computeNowPlayingFit(412f, height, FitLayout.Immersive)
            assertFits(fit, height, maxArtwork = 420f)
            assertFalse(fit.landscapeColumns)
        }
    }

    @Test
    fun artworkShrinksOnShortScreensAndGrowsOnTall() {
        val short = computeNowPlayingFit(412f, 640f, FitLayout.Cinematic)
        val standard = computeNowPlayingFit(412f, 800f, FitLayout.Cinematic)
        val tall = computeNowPlayingFit(412f, 915f, FitLayout.Cinematic)
        assertTrue(short.artworkDp < standard.artworkDp)
        // Standard/tall keep the width-based size; extra height becomes
        // wider spacing and slack instead of oversized artwork.
        assertEquals(standard.artworkDp, tall.artworkDp, 0.01f)
        assertTrue(tall.spacingScale > standard.spacingScale)
        assertTrue(tall.slackDp > 0f)
    }

    @Test
    fun landscapePhoneUsesTwoColumnsAndFits() {
        for (layout in FitLayout.entries) {
            val fit = computeNowPlayingFit(915f, 412f, layout)
            assertTrue("expected landscape columns: $fit", fit.landscapeColumns)
            assertFits(fit, 412f, maxArtwork = if (layout == FitLayout.Immersive) 420f else 360f)
            // Artwork + gap must leave room for the transport column.
            val controlColumn = 915f - 2f * fit.horizontalPaddingDp -
                fit.artworkDp - fit.columnGapDp
            assertTrue("control column too narrow: $controlColumn", controlColumn >= 320f)
        }
    }

    @Test
    fun fontScale13StillFitsStandardPhone() {
        for (layout in FitLayout.entries) {
            val fit = computeNowPlayingFit(
                412f, 800f, layout, fontScale = 1.3f
            )
            assertFits(fit, 800f, maxArtwork = if (layout == FitLayout.Immersive) 420f else 360f)
            // Larger text reserves more, so artwork/spacing give way.
            val normal = computeNowPlayingFit(412f, 800f, layout)
            assertTrue(fit.reservedHeightDp > normal.reservedHeightDp)
            assertTrue(
                fit.artworkDp < normal.artworkDp || fit.spacingScale < normal.spacingScale
            )
        }
    }

    @Test
    fun tallSliderGeometryIsReserved() {
        // Circular playback slider (168dp + spacing) instead of straight 44dp.
        val fit = computeNowPlayingFit(
            412f, 800f, FitLayout.Cinematic, progressHeightDp = 176f
        )
        assertFits(fit, 800f, maxArtwork = 360f)
        val straight = computeNowPlayingFit(412f, 800f, FitLayout.Cinematic)
        assertTrue(fit.artworkDp < straight.artworkDp)
    }

    @Test
    fun scrollFallbackOnlyWhenMinimumCannotFit() {
        // Very short portrait window: minimum artwork + reserves overflow.
        val tiny = computeNowPlayingFit(360f, 480f, FitLayout.Cinematic)
        assertTrue(tiny.needsScroll)
        assertTrue(tiny.totalHeightDp > 480f)
        assertEquals(140f, tiny.artworkDp, 0.01f)

        // Extreme font scale on a short screen also falls back.
        val extreme = computeNowPlayingFit(
            412f, 640f, FitLayout.Immersive, fontScale = 2f
        )
        assertTrue(extreme.needsScroll)

        // But a normal phone never needs it, in either layout.
        for (layout in FitLayout.entries) {
            assertFalse(computeNowPlayingFit(412f, 640f, layout).needsScroll)
            assertFalse(computeNowPlayingFit(915f, 412f, layout).needsScroll)
        }
    }

    @Test
    fun noGlowMeansNoFootprintInflation() {
        val glow = computeNowPlayingFit(412f, 640f, FitLayout.Cinematic)
        val plain = computeNowPlayingFit(
            412f, 640f, FitLayout.Cinematic, hasAmbientGlow = false
        )
        assertEquals(plain.artworkDp, plain.artworkFootprintDp, 0.01f)
        assertTrue(plain.artworkDp > glow.artworkDp)
        assertFits(plain, 640f, maxArtwork = 360f)
    }

    @Test
    fun playlistHeroPrefersCurrentThenFirstWithArtwork() {
        val ids = listOf(10L, 20L, 30L)
        // Currently playing track in the playlist wins.
        assertEquals(2, playlistHeroIndex(ids, currentSongId = 30L, artworkReadyIds = setOf(10L)))
        // Current track elsewhere: first track known to resolve artwork.
        assertEquals(1, playlistHeroIndex(ids, currentSongId = 99L, artworkReadyIds = setOf(20L, 30L)))
        // Nothing known yet: first track (priority resolution at render).
        assertEquals(0, playlistHeroIndex(ids, currentSongId = null, artworkReadyIds = emptySet()))
        assertEquals(-1, playlistHeroIndex(emptyList(), currentSongId = 10L, artworkReadyIds = emptySet()))
    }
}
