package com.pro.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v2.10: Wrapped cards must fit completely with no internal scrolling,
 * at short/standard/tall sizes and with long names, and the screen
 * chrome must leave a usable pager. All checks run against the pure
 * estimator that mirrors the composition.
 */
class WrappedLayoutTest {

    // Card sizes: tiny (landscape-ish), short, standard phone pager,
    // export design size, tall.
    private val cardSizes = listOf(
        216f to 270f,
        272f to 340f,
        300f to 375f,
        324f to 405f,
        360f to 450f,
        380f to 475f
    )

    private val rankedWithArtwork = WrappedCardContent(
        hasArtwork = true, rankCount = 5,
        headlineChars = 24, bodyChars = 42
    )
    private val rankedLongNames = WrappedCardContent(
        hasArtwork = true, rankCount = 5,
        headlineChars = 85, bodyChars = 70
    )
    private val rankedNoArtwork = WrappedCardContent(
        hasArtwork = false, rankCount = 5,
        headlineChars = 12, bodyChars = 22
    )
    private val heroArtwork = WrappedCardContent(
        hasArtwork = true, headlineChars = 30, bodyChars = 55
    )
    private val heroChart = WrappedCardContent(
        hasArtwork = false, hasChart = true,
        headlineChars = 18, bodyChars = 110
    )
    private val heroLongBody = WrappedCardContent(
        hasArtwork = false, headlineChars = 16, bodyChars = 240
    )
    private val heroStats = WrappedCardContent(
        hasArtwork = false, statCount = 4, headlineChars = 9, bodyChars = 0
    )
    private val summary = WrappedCardContent(
        hasArtwork = true, statCount = 4, headlineChars = 20,
        bodyChars = 60, bodyExplicitLines = 2
    )
    private val allContents = listOf(
        rankedWithArtwork, rankedLongNames, rankedNoArtwork,
        heroArtwork, heroChart, heroLongBody, heroStats, summary
    )

    @Test
    fun everyCardFitsWithoutScrollingAtEverySize() {
        for ((w, h) in cardSizes) {
            for (content in allContents) {
                val layout = wrappedCardLayout(w, h, content)
                val needed = estimateWrappedCardHeightDp(layout, content, w)
                assertTrue(
                    "card ${w}x$h content=$content needs $needed",
                    needed <= h - 1f
                )
            }
        }
    }

    @Test
    fun cardsFitWithLargeFontScale() {
        for ((w, h) in cardSizes.drop(1)) {
            for (content in allContents) {
                val layout = wrappedCardLayout(w, h, content, fontScale = 1.3f)
                val needed = estimateWrappedCardHeightDp(layout, content, w, fontScale = 1.3f)
                assertTrue(
                    "fontScale card ${w}x$h content=$content needs $needed",
                    needed <= h - 1f
                )
            }
        }
    }

    @Test
    fun bodyIsNotEllipsizedAtStandardSize() {
        // No hidden stats: at the standard pager size the body gets every
        // line it needs, for every card shape.
        val (w, h) = 324f to 405f
        for (content in allContents) {
            val layout = wrappedCardLayout(w, h, content)
            val neededLines = wrappedBodyLinesNeeded(layout, content, w)
            assertTrue(
                "body capped for $content: ${layout.bodyMaxLines} < $neededLines",
                layout.bodyMaxLines >= neededLines
            )
        }
    }

    @Test
    fun rankRowsAreNeverDropped() {
        // All five ranked entries keep a real row height even on the
        // smallest card; only subtitles give way.
        val layout = wrappedCardLayout(216f, 270f, rankedWithArtwork)
        assertTrue(layout.rankRowDp >= 26f)
        assertFalse(layout.showRankSubtitle)
        val standard = wrappedCardLayout(324f, 405f, rankedWithArtwork)
        assertTrue(standard.showRankSubtitle)
        assertTrue(standard.rankRowDp > layout.rankRowDp)
    }

    @Test
    fun shortCardsScaleDownTallCardsScaleUp() {
        val short = wrappedCardLayout(272f, 340f, heroArtwork)
        val standard = wrappedCardLayout(324f, 405f, heroArtwork)
        val tall = wrappedCardLayout(380f, 475f, heroArtwork)
        assertTrue(short.scale < standard.scale)
        assertTrue(standard.scale <= tall.scale)
        assertTrue(short.artworkDp < standard.artworkDp)
        assertTrue(short.headlineSp < tall.headlineSp)
        assertTrue(short.paddingDp <= standard.paddingDp)
    }

    @Test
    fun longHeadlinesStepDownAndCapLines() {
        val shortName = wrappedCardLayout(324f, 405f, heroArtwork.copy(headlineChars = 10))
        val longName = wrappedCardLayout(324f, 405f, heroArtwork.copy(headlineChars = 90))
        assertTrue(longName.headlineSp < shortName.headlineSp)
        assertEquals(3, longName.headlineMaxLines)
        val ranked = wrappedCardLayout(324f, 405f, rankedLongNames)
        assertEquals(2, ranked.headlineMaxLines)
        assertTrue(ranked.headlineSp < shortName.headlineSp)
    }

    @Test
    fun cardSizeKeepsExportAspect() {
        // Height-bound and width-bound pages both yield 0.8 aspect, the
        // same aspect the 1080x1350 export renders.
        // Caller passes page width minus the 36dp horizontal margins.
        val (w1, h1) = wrappedCardSizeDp(360f - 36f, 480f)
        assertEquals(324f, w1, 0.01f)
        assertEquals(405f, h1, 0.01f)
        val (w2, h2) = wrappedCardSizeDp(324f, 480f)
        assertEquals(WRAPPED_CARD_ASPECT, w2 / h2, 0.001f)
        assertEquals(405f, h2, 0.01f)
        val (w3, h3) = wrappedCardSizeDp(700f, 300f)
        assertEquals(300f, h3, 0.01f)
        assertEquals(WRAPPED_CARD_ASPECT, w3 / h3, 0.001f)
        assertEquals(
            WRAPPED_CARD_ASPECT,
            WRAPPED_EXPORT_WIDTH_DP / WRAPPED_EXPORT_HEIGHT_DP,
            0.001f
        )
        assertEquals(1080f, WRAPPED_EXPORT_WIDTH_DP * WRAPPED_EXPORT_DENSITY, 0.01f)
        assertEquals(1350f, WRAPPED_EXPORT_HEIGHT_DP * WRAPPED_EXPORT_DENSITY, 0.01f)
    }

    @Test
    fun chartShrinksOnShortCardsButStaysVisible() {
        val short = wrappedCardLayout(272f, 340f, heroChart)
        val tall = wrappedCardLayout(360f, 450f, heroChart)
        assertTrue(short.chartHeightDp >= 44f)
        assertTrue(short.chartHeightDp < tall.chartHeightDp)
    }

    @Test
    fun screenChromeLeavesUsablePager() {
        // Standard phone, monthly sub-pickers (2 rows), partial note.
        val standard = wrappedScreenLayout(780f)
        val chrome = estimateWrappedChromeHeightDp(standard, 2, true, false)
        assertTrue("chrome $chrome", 780f - chrome >= 370f)
        // Short phone.
        val shortLayout = wrappedScreenLayout(640f)
        val shortChrome = estimateWrappedChromeHeightDp(shortLayout, 2, true, true)
        assertTrue("short chrome $shortChrome", 640f - shortChrome >= 250f)
        // Landscape: compact chrome, controls still fit.
        val landscape = wrappedScreenLayout(360f)
        assertTrue(landscape.compact)
        assertEquals(0, landscape.countingRulesMaxLines)
        assertFalse(landscape.showSubtitle)
        val landscapeChrome = estimateWrappedChromeHeightDp(landscape, 1, false, false)
        assertTrue("landscape chrome $landscapeChrome", 360f - landscapeChrome >= 110f)
    }

    @Test
    fun screenLayoutTiers() {
        assertFalse(wrappedScreenLayout(800f).compact)
        assertTrue(wrappedScreenLayout(800f).showSubtitle)
        assertEquals(2, wrappedScreenLayout(700f).countingRulesMaxLines)
        assertTrue(wrappedScreenLayout(560f).compact)
        assertTrue(
            wrappedScreenLayout(800f).sectionGapDp >
                wrappedScreenLayout(400f).sectionGapDp
        )
    }
}
