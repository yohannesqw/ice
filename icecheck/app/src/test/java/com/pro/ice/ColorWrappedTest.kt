package com.pro.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs

/** v2.9: color system, lyric colors, themes, ICE Wrapped aggregation. */
class ColorWrappedTest {

    // -- Color conversions --------------------------------------------------

    @Test
    fun hexParsingAndFormatting() {
        assertEquals(SPOTIFY_GREEN_ARGB, parseHexColor("#1ED760"))
        assertEquals(SPOTIFY_GREEN_ARGB, parseHexColor("1ed760"))
        assertEquals(0xFF112233.toInt(), parseHexColor("#123"))
        assertEquals(0x801ED760.toInt(), parseHexColor("#801ED760"))
        assertNull(parseHexColor("#12"))
        assertNull(parseHexColor("#GGGGGG"))
        assertNull(parseHexColor(""))
        assertEquals("#1ED760", argbToHex(SPOTIFY_GREEN_ARGB))
    }

    @Test
    fun hsvRoundTrip() {
        val argb = hsvToArgb(140f, 0.8f, 0.85f)
        val (h, s, v) = argbToHsv(argb)
        assertTrue(abs(h - 140f) < 2f)
        assertTrue(abs(s - 0.8f) < 0.02f)
        assertTrue(abs(v - 0.85f) < 0.02f)
        // Spotify green is a vivid green hue.
        val (gh, gs, gv) = argbToHsv(SPOTIFY_GREEN_ARGB)
        assertTrue(gh in 130f..150f)
        assertTrue(gs > 0.7f && gv > 0.7f)
    }

    @Test
    fun contrastMath() {
        val black = rgbArgb(0, 0, 0)
        val white = rgbArgb(255, 255, 255)
        assertTrue(contrastRatio(black, white) > 20f)
        assertTrue(contrastRatio(white, white) < 1.1f)
        val fixed = ensureContrastArgb(rgbArgb(0x33, 0x33, 0x33), black, 4.5f)
        assertTrue(contrastRatio(fixed, black) >= 4.5f)
    }

    @Test
    fun complementaryAndAnalogous() {
        val green = SPOTIFY_GREEN_ARGB
        val comp = complementaryArgb(green)
        val (h1, _, _) = argbToHsv(green)
        val (h2, _, _) = argbToHsv(comp)
        val diff = abs(((h2 - h1) % 360f + 360f) % 360f - 180f)
        assertTrue(diff < 3f)
        assertTrue(analogousArgb(green) != green)
    }

    // -- Lyric colors --------------------------------------------------------

    @Test
    fun lyricColorResolution() {
        val accent = rgbArgb(0x8F, 0xD8, 0xFF)
        val text = rgbArgb(0xFF, 0xFF, 0xFF)
        // Default mode is Spotify Green.
        assertEquals(
            SPOTIFY_GREEN_ARGB,
            resolveActiveLyricArgb(LyricStyleSettings(), accent, false, text)
        )
        // Theme default follows the accent.
        assertEquals(
            accent,
            resolveActiveLyricArgb(
                LyricStyleSettings(mode = LyricColorMode.ThemeDefault), accent, false, text
            )
        )
        // Custom color wins in custom mode.
        val custom = rgbArgb(0xFF, 0x00, 0xAA)
        assertEquals(
            custom,
            resolveActiveLyricArgb(
                LyricStyleSettings(mode = LyricColorMode.Custom, customActiveArgb = custom),
                accent, false, text
            )
        )
        // Grayscale themes never tint, whatever the mode.
        val mono = resolveActiveLyricArgb(LyricStyleSettings(), accent, true, text)
        assertTrue(isGrayscaleArgb(mono))
        val monoCustom = resolveActiveLyricArgb(
            LyricStyleSettings(mode = LyricColorMode.Custom, customActiveArgb = custom),
            accent, true, text
        )
        assertTrue(isGrayscaleArgb(monoCustom))
        // Side colors: explicit vs fallback, grayscale forced.
        assertEquals(custom, resolveLyricSideArgb(custom, accent, false))
        assertEquals(accent, resolveLyricSideArgb(0, accent, false))
        assertTrue(isGrayscaleArgb(resolveLyricSideArgb(custom, accent, true)))
    }

    @Test
    fun lyricStyleSerializationRoundTrip() {
        val style = LyricStyleSettings(
            mode = LyricColorMode.Custom,
            customActiveArgb = 0xFF112233.toInt(),
            previousArgb = 0xFF445566.toInt(),
            highlightIntensity = 0.4f,
            activeWeight = "extrabold",
            transitionSpeed = 0.9f,
            scaleEmphasis = false,
            karaoke = false
        )
        assertEquals(style, LyricStyleSettings.parse(style.serialize()))
        assertEquals(LyricStyleSettings(), LyricStyleSettings.parse(null))
        assertEquals(LyricStyleSettings(), LyricStyleSettings.parse("garbage"))
    }

    @Test
    fun karaokeWordTiming() {
        val lines = parseLyrics(
            "[00:10.00]<00:10.00>Hello <00:10.50>brave <00:11.00>world\n" +
                "[00:12.00]Plain line"
        )
        assertEquals(2, lines.size)
        assertTrue(lines.hasWordTiming())
        assertEquals("Hello brave world", lines[0].text)
        assertEquals(3, lines[0].words.size)
        assertEquals(0, activeWordIndex(lines[0], 10_200))
        assertEquals(1, activeWordIndex(lines[0], 10_700))
        assertEquals(2, activeWordIndex(lines[0], 11_500))
        assertEquals(-1, activeWordIndex(lines[1], 12_500))
        // Ordinary synced lyrics have no word timing.
        assertFalse(parseLyrics("[00:01.00]Hello").hasWordTiming())
    }

    // -- Custom themes --------------------------------------------------------

    @Test
    fun customPaletteGenerationAndSerialization() {
        val palette = CustomPalette.generate("id1", "My Green", SPOTIFY_GREEN_ARGB, dark = true)
        assertTrue(contrastRatio(palette.textPrimaryArgb, palette.backgroundArgb) >= 4.5f)
        assertTrue(contrastRatio(palette.accentArgb, palette.backgroundArgb) >= 3f)
        val light = CustomPalette.generate("id2", "Light", SPOTIFY_GREEN_ARGB, dark = false)
        assertTrue(contrastRatio(light.textPrimaryArgb, light.backgroundArgb) >= 4.5f)
        val roundTrip = parseCustomPalettes(serializeCustomPalettes(listOf(palette, light)))
        assertEquals(listOf(palette, light), roundTrip)
        assertTrue(parseCustomPalettes("broken|line").isEmpty())
        assertEquals(
            listOf(1, 2, 3),
            pushRecentColor(listOf(2, 3, 1), 1, cap = 3)
        )
    }

    // -- Wrapped ---------------------------------------------------------------

    private val utc: TimeZone = TimeZone.getTimeZone("UTC")

    private fun at(year: Int, month: Int, day: Int, hour: Int = 12): Long =
        Calendar.getInstance(utc).apply {
            clear(); set(year, month, day, hour, 0, 0)
        }.timeInMillis

    private fun event(
        songId: Long,
        title: String = "Song $songId",
        artist: String = "Artist $songId",
        album: String = "Album $songId",
        genre: String = "Pop",
        startedAt: Long,
        listenedMs: Long,
        durationMs: Long = 200_000L,
        sessionId: Long = startedAt,
        playGroupId: Long = startedAt + songId
    ) = ListeningEvent(
        songId, title, artist, album, genre,
        startedAt, listenedMs, durationMs, sessionId, playGroupId
    )

    @Test
    fun meaningfulPlayCountingRules() {
        // 29s of a 200s track: not meaningful. 30s: meaningful.
        val short = event(1, startedAt = at(2026, 0, 5), listenedMs = 29_000)
        val enough = event(2, startedAt = at(2026, 0, 5, 13), listenedMs = 30_000)
        // Half of a 40s track (20s) is meaningful even under 30s.
        val halfShort = event(
            3, startedAt = at(2026, 0, 5, 14), listenedMs = 20_000, durationMs = 40_000
        )
        // Pause/resume segments of one play merge, no double count.
        val group = at(2026, 0, 5, 15)
        val seg1 = event(
            4, startedAt = group, listenedMs = 18_000, playGroupId = group, sessionId = group
        )
        val seg2 = event(
            4, startedAt = group + 600_000, listenedMs = 18_000,
            playGroupId = group, sessionId = group
        )
        val plays = mergePlayInstances(listOf(short, enough, halfShort, seg1, seg2))
        assertEquals(4, plays.size)
        assertEquals(3, plays.count { it.meaningful })
        assertEquals(36_000L, plays.first { it.songId == 4L }.listenedMs)
    }

    @Test
    fun sessionGapRule() {
        val start = at(2026, 0, 5, 10)
        assertEquals(start, sessionIdFor(start, start, start + 20 * 60_000L))
        assertEquals(
            start + 31 * 60_000L,
            sessionIdFor(start, start, start + 31 * 60_000L)
        )
        assertEquals(999L, sessionIdFor(0L, 0L, 999L))
    }

    @Test
    fun wrappedAggregation() {
        val jan = at(2026, 0, 10, 9)
        val feb = at(2026, 1, 10, 21)
        val events = listOf(
            event(1, "Alpha", "Singer A", "First", "Pop", jan, 180_000, sessionId = jan),
            event(1, "Alpha", "Singer A", "First", "Pop", jan + 3600_000, 180_000, sessionId = jan),
            event(2, "Beta", "Singer B", "Second", "Rock", feb, 120_000, sessionId = feb),
            // Accidental tap: counts toward time, not plays.
            event(3, "Gamma", "Singer C", "Third", "Jazz", feb + 3600_000, 3_000, sessionId = feb)
        )
        val stats = aggregateWrapped(events, annualPeriod(2026, utc), utc)
        assertTrue(stats.hasData)
        assertEquals(483_000L, stats.totalListenedMs)
        assertEquals(3, stats.meaningfulPlays)
        assertEquals(2, stats.uniqueArtists)
        assertEquals(2, stats.sessions)
        assertEquals("Alpha", stats.topTracks.first().name)
        assertEquals(2, stats.topTracks.first().plays)
        assertEquals("Singer A", stats.topArtists.first().name)
        assertEquals("Pop", stats.topGenres.first().name)
        assertEquals(360_000L, stats.longestSessionMs)
        assertEquals(2, stats.monthlyTrend.size)
        assertNotNull(stats.mostActiveMonth)
        assertEquals(0, stats.mostActiveMonth!!.monthZeroBased)
        // Discovery: both artists first played in-period (no earlier history).
        assertEquals(setOf("Singer A", "Singer B"), stats.newArtists.toSet())
        assertTrue(stats.partialPeriod) // recording began Jan 10, after period start
        assertEquals(jan, stats.earliestHistoryMs)
    }

    @Test
    fun wrappedPeriodsAndPartialHistory() {
        val march = at(2026, 2, 15, 20)
        val events = listOf(
            event(1, startedAt = march, listenedMs = 200_000, sessionId = march)
        )
        // Annual period starts before recording: partial.
        val annual = aggregateWrapped(events, annualPeriod(2026, utc), utc)
        assertTrue(annual.partialPeriod)
        // A period with no data is honest.
        val empty = aggregateWrapped(events, annualPeriod(2025, utc), utc)
        assertFalse(empty.hasData)
        assertEquals(0, empty.meaningfulPlays)
        // Monthly / quarterly / custom / all-time containment.
        assertTrue(aggregateWrapped(events, monthlyPeriod(2026, 2, utc), utc).hasData)
        assertFalse(aggregateWrapped(events, monthlyPeriod(2026, 3, utc), utc).hasData)
        assertTrue(aggregateWrapped(events, quarterlyPeriod(2026, 0, utc), utc).hasData)
        assertTrue(
            aggregateWrapped(
                events, customPeriod(march - 1000, march + 1000), utc
            ).hasData
        )
        assertTrue(
            aggregateWrapped(events, allTimePeriod(march, march + 1000), utc).hasData
        )
        // Empty history.
        val none = aggregateWrapped(emptyList(), annualPeriod(2026, utc), utc)
        assertFalse(none.hasData)
        assertNull(none.earliestHistoryMs)
        assertEquals("The Quiet Starter", none.personalityTitle)
    }

    @Test
    fun personalityRulesAreTransparent() {
        val night = (1..6).map { i ->
            event(
                i.toLong(), artist = "Artist $i",
                startedAt = at(2026, 0, i, 23), listenedMs = 200_000,
                sessionId = at(2026, 0, i, 23)
            )
        }
        val stats = aggregateWrapped(night, annualPeriod(2026, utc), utc)
        assertEquals("Night", stats.favoritePeriodOfDay)
        assertTrue(stats.personalityReason.isNotBlank())
        assertEquals("3h 24m", formatDurationWords(3 * 3600_000L + 24 * 60_000L))
        assertEquals("42m", formatDurationWords(42 * 60_000L))
        assertEquals("35s", formatDurationWords(35_000L))
    }
}

/** Theme token contrast + solid/gradient selection (v2.9 themes). */
class ThemeContrastTest {

    private fun argbOfColor(color: androidx.compose.ui.graphics.Color): Int =
        (color.value shr 32).toInt()

    @Test
    fun newThemesPresentAndReadable() {
        val labels = IceThemeId.entries.map { it.label }
        listOf(
            "Spotify", "Midnight Blue", "Emerald", "Violet", "Amber",
            "Crimson", "Rose", "Ocean", "Monochrome", "Pure Black", "Pure White"
        ).forEach { label ->
            assertTrue("missing theme $label", label in labels)
        }
        assertEquals(labels.size, labels.distinct().size)
        val newThemes = listOf(
            IceThemeId.Spotify, IceThemeId.MidnightBlue, IceThemeId.Emerald,
            IceThemeId.Violet, IceThemeId.Amber, IceThemeId.Crimson,
            IceThemeId.Rose, IceThemeId.Ocean, IceThemeId.Monochrome,
            IceThemeId.PureBlack, IceThemeId.PureWhite
        )
        for (theme in newThemes) {
            val tokens = previewTokens(theme, systemDark = true)
            val bg = argbOfColor(tokens.background)
            val surface = argbOfColor(tokens.surface)
            val text = argbOfColor(tokens.textPrimary)
            val secondary = argbOfColor(tokens.textSecondary)
            assertTrue(
                "$theme text/background contrast",
                contrastRatio(text, bg) >= 4.5f
            )
            assertTrue(
                "$theme text/surface contrast",
                contrastRatio(text, surface) >= 4.5f
            )
            assertTrue(
                "$theme secondary/background contrast",
                contrastRatio(secondary, bg) >= 3f
            )
        }
    }

    @Test
    fun spotifyThemeIsSolidGreenAndGrayscaleThemesStayGray() {
        val spotify = resolveTokens(
            IceThemeId.Spotify, true, null, 0.65f, 1f
        )
        assertEquals(ColorRenderMode.Solid, spotify.colorMode)
        assertEquals(SPOTIFY_GREEN_ARGB, argbOfColor(spotify.accent))
        // Explicit user mode overrides the theme default.
        val gradientSpotify = resolveTokens(
            IceThemeId.Spotify, true, null, 0.65f, 1f,
            colorMode = ColorRenderMode.Gradient
        )
        assertEquals(ColorRenderMode.Gradient, gradientSpotify.colorMode)
        // Existing themes keep the gradient default for existing users.
        val midnight = resolveTokens(IceThemeId.Midnight, true, null, 0.65f, 1f)
        assertEquals(ColorRenderMode.Gradient, midnight.colorMode)
        // Grayscale themes: every token neutral, accent override ignored.
        for (theme in listOf(
            IceThemeId.Monochrome, IceThemeId.PureBlack, IceThemeId.BlackWhite
        )) {
            val tokens = resolveTokens(
                theme, true,
                androidx.compose.ui.graphics.Color(SPOTIFY_GREEN_ARGB),
                0.65f, 1f
            )
            assertTrue(tokens.monochrome)
            assertTrue(isGrayscaleArgb(argbOfColor(tokens.accent)))
            assertTrue(isGrayscaleArgb(argbOfColor(tokens.background)))
            assertTrue(isGrayscaleArgb(argbOfColor(tokens.textPrimary)))
        }
    }

    @Test
    fun widgetSpotifyPresetAndConfigRoundTrip() {
        val config = WidgetConfig(stylePreset = "spotify")
        assertEquals("spotify", WidgetConfig.parse(config.serialize()).stylePreset)
        assertEquals("default", WidgetConfig.parse(WidgetConfig().serialize()).stylePreset)
        val theme = WidgetThemeColors(
            background = 0xFF05070B.toInt(), surface = 0xFF11161F.toInt(),
            surfaceVariant = 0xFF1A212E.toInt(), textPrimary = 0xFFF2F7FB.toInt(),
            textSecondary = 0xFFA7B8C6.toInt(), accent = 0xFF8FD8FF.toInt(),
            onAccent = 0xFF06222F.toInt(), glassTint = 0xFF4FA8D8.toInt(),
            isDark = true, monochrome = false
        )
        val palette = deriveWidgetPalette(theme, config)
        assertEquals(SPOTIFY_GREEN_ARGB, palette.accent)
        assertEquals(SPOTIFY_GREEN_ARGB, palette.progressFill)
        assertEquals(0xFFFFFFFF.toInt(), palette.textPrimary)
        // Monochrome theme forces grayscale even with the Spotify preset.
        val monoPalette = deriveWidgetPalette(theme.copy(monochrome = true), config)
        assertTrue(isGrayscaleArgb(monoPalette.accent))
    }
}
