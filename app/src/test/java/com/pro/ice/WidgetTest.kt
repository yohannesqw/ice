package com.pro.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetTest {

    // ---- Lyrics line selection ----

    private val lines = listOf(
        LyricLine(1_000L, "first"),
        LyricLine(5_000L, "second"),
        LyricLine(9_000L, ""), // instrumental break
        LyricLine(13_000L, "fourth")
    )

    @Test
    fun lyricsWindowBeforeFirstLine() {
        val window = lyricsWindow(lines, positionMs = 0L)
        assertEquals(-1, window.index)
        assertNull(window.current)
        assertNull(window.previous)
        assertEquals("first", window.next)
    }

    @Test
    fun lyricsWindowBetweenLines() {
        val window = lyricsWindow(lines, positionMs = 6_500L)
        assertEquals(1, window.index)
        assertEquals("first", window.previous)
        assertEquals("second", window.current)
        // Next line is an instrumental break: blank text is not shown.
        assertNull(window.next)
    }

    @Test
    fun lyricsWindowAfterLastLine() {
        val window = lyricsWindow(lines, positionMs = 60_000L)
        assertEquals(3, window.index)
        assertEquals("fourth", window.current)
        assertNull(window.next)
    }

    @Test
    fun lyricsWindowHonorsOffset() {
        // +4s offset: at 1.5s playback the effective position is 5.5s.
        val window = lyricsWindow(lines, positionMs = 1_500L, offsetMs = 4_000L)
        assertEquals("second", window.current)
        // Negative offset delays lines.
        val delayed = lyricsWindow(lines, positionMs = 5_500L, offsetMs = -1_000L)
        assertEquals("first", delayed.current)
    }

    @Test
    fun lyricsWindowWithoutSyncedLinesIsEmpty() {
        val plain = listOf(LyricLine(null, "just text"), LyricLine(null, "more"))
        val window = lyricsWindow(plain, positionMs = 10_000L)
        assertEquals(-1, window.index)
        assertNull(window.current)
        assertTrue(lyricsWindow(emptyList(), 0L).current == null)
    }

    @Test
    fun sameLyricLineGate() {
        assertTrue(sameLyricLine(lines, 5_100L, 8_900L))
        assertFalse(sameLyricLine(lines, 4_900L, 5_100L))
        assertTrue(sameLyricLine(emptyList(), 0L, 99_000L))
    }

    // ---- Waveform ----

    @Test
    fun waveformIsDeterministicPerTrack() {
        val seed = trackSeed(42L, "Perfect", "Ed Sheeran")
        val a = waveformBars(seed, 48)
        val b = waveformBars(seed, 48)
        assertEquals(48, a.size)
        for (i in a.indices) assertEquals(a[i], b[i], 0.0001f)
        assertTrue(a.all { it in 0.12f..1f })
        val other = waveformBars(trackSeed(43L, "Other", "Someone"), 48)
        assertFalse(a.contentEquals(other))
    }

    @Test
    fun waveformProgressHighlight() {
        assertEquals(0, playedBarCount(48, 0L, 200_000L))
        assertEquals(24, playedBarCount(48, 100_000L, 200_000L))
        assertEquals(48, playedBarCount(48, 200_000L, 200_000L))
        assertEquals(0, playedBarCount(48, 100_000L, 0L))
        assertEquals(48, playedBarCount(48, 999_999L, 200_000L))
    }

    // ---- Config persistence ----

    @Test
    fun widgetConfigRoundTrips() {
        val config = WidgetConfig(
            background = WidgetBackground.ArtworkTint,
            transparency = 0.42f,
            cornerRadiusDp = 18,
            textScale = 1.25f,
            showArtwork = false,
            showControls = true,
            showProgress = false,
            accentArgb = 0xFF5B9DFF.toInt(),
            lyricsShowSurrounding = false,
            lyricsFontSp = 24,
            lyricsAlignment = "start",
            lyricsArtworkBackground = true,
            playlistId = -1L
        )
        assertEquals(config, WidgetConfig.parse(config.serialize()))
    }

    @Test
    fun widgetConfigParseToleratesGarbage() {
        assertEquals(WidgetConfig(), WidgetConfig.parse(null))
        assertEquals(WidgetConfig(), WidgetConfig.parse(""))
        val parsed = WidgetConfig.parse("bg=nope;tr=9;unknown=1;pl=77;broken")
        assertEquals(WidgetBackground.Glass, parsed.background)
        assertEquals(1f, parsed.transparency, 0.001f)
        assertEquals(77L, parsed.playlistId)
    }

    // ---- BLACK & WHITE grayscale derivation ----

    private fun bwTheme() = WidgetThemeColors(
        background = 0xFF1A1A1A.toInt(),
        surface = 0xFF2E2E2E.toInt(),
        surfaceVariant = 0xFF424242.toInt(),
        textPrimary = 0xFFF5F5F5.toInt(),
        textSecondary = 0xFFC2C2C2.toInt(),
        accent = 0xFFF5F5F5.toInt(),
        onAccent = 0xFF141414.toInt(),
        glassTint = 0xFF808080.toInt(),
        isDark = true,
        monochrome = true
    )

    @Test
    fun blackWhitePaletteIsStrictlyGrayscale() {
        // Even with a colored accent override and colored artwork tint,
        // every derived widget color must be neutral gray.
        val config = WidgetConfig(
            background = WidgetBackground.ArtworkTint,
            accentArgb = 0xFFFF0000.toInt()
        )
        val palette = deriveWidgetPalette(bwTheme(), config, artworkColor = 0xFF2244EE.toInt())
        val colors = listOf(
            palette.backgroundTop, palette.backgroundBottom,
            palette.borderTop, palette.borderBottom,
            palette.textPrimary, palette.textSecondary,
            palette.accent, palette.onAccent,
            palette.buttonBackground, palette.buttonIcon,
            palette.progressTrack, palette.progressFill
        )
        colors.forEach { color ->
            assertTrue(
                "color ${Integer.toHexString(color)} is not grayscale",
                isGrayscaleArgb(color)
            )
        }
    }

    @Test
    fun colorThemePaletteKeepsAccent() {
        val theme = bwTheme().copy(
            accent = 0xFF8FD8FF.toInt(),
            glassTint = 0xFF14507F.toInt(),
            monochrome = false
        )
        val palette = deriveWidgetPalette(theme, WidgetConfig())
        assertEquals(0xFF8FD8FF.toInt(), palette.accent)
        assertFalse(isGrayscaleArgb(palette.accent))
    }

    @Test
    fun transparentBackgroundIsFullyClear() {
        val palette = deriveWidgetPalette(
            bwTheme(), WidgetConfig(background = WidgetBackground.Transparent)
        )
        assertEquals(0, argbAlpha(palette.backgroundTop))
        assertEquals(0, argbAlpha(palette.backgroundBottom))
        assertEquals(0, argbAlpha(palette.borderTop))
    }

    // ---- Playlist collage ----

    @Test
    fun collagePrefersDistinctAlbums() {
        val songs = listOf(
            1L to "Divide", 2L to "Divide", 3L to "X",
            4L to "Multiply", 5L to "Equals", 6L to "Divide"
        )
        assertEquals(listOf(1L, 3L, 4L, 5L), collageSongIds(songs))
    }

    @Test
    fun collageFallsBackWhenFewAlbums() {
        val songs = listOf(1L to "A", 2L to "A", 3L to "A")
        assertEquals(listOf(1L, 2L, 3L), collageSongIds(songs))
        assertEquals(emptyList<Long>(), collageSongIds(emptyList()))
        assertEquals(listOf(9L), collageSongIds(listOf(9L to "Solo")))
    }

    // ---- Progress / timestamps ----

    @Test
    fun widgetTimeFormatting() {
        assertEquals("0:00", formatWidgetTime(0L))
        assertEquals("1:55", formatWidgetTime(115_000L))
        assertEquals("4:23", formatWidgetTime(263_000L))
        assertEquals("1:02:03", formatWidgetTime(3_723_000L))
        assertEquals("0:00", formatWidgetTime(-5_000L))
    }

    @Test
    fun progressFractionAndBucket() {
        assertEquals(0f, progressFraction(10_000L, 0L), 0.001f)
        assertEquals(0.5f, progressFraction(50_000L, 100_000L), 0.001f)
        assertEquals(1f, progressFraction(150_000L, 100_000L), 0.001f)
        assertEquals(50, progressBucket(50_000L, 100_000L))
        assertEquals(0, progressBucket(0L, 100_000L))
    }

    // ---- Lyrics-only widget (v2.10) ----

    @Test
    fun lyricsOnlyConfigRoundTrips() {
        val config = WidgetConfig(
            stylePreset = "spotify",
            lyricsOnlyLayout = LyricsOnlyLayout.Large.id,
            lyricsOnlyTextArgb = 0xFFEEEEEE.toInt(),
            lyricsOnlyActiveArgb = 0xFF1ED760.toInt(),
            lyricsOnlyPreviousArgb = 0xFF888888.toInt(),
            lyricsOnlyNextArgb = 0xFFAAAAAA.toInt(),
            lyricsOnlyFontScale = 1.4f,
            lyricsOnlyBold = false,
            lyricsOnlyAlignment = "end",
            lyricsOnlyLineSpacing = 1.5f,
            lyricsOnlyBackground = LyricsOnlyBackground.Solid.id,
            lyricsOnlyBackgroundArgb = 0xFF101418.toInt(),
            lyricsOnlyTransparency = 0.35f,
            lyricsOnlyCornerRadiusDp = 12,
            lyricsOnlyPaddingDp = 24,
            lyricsOnlyLineCount = 5
        )
        assertEquals(config, WidgetConfig.parse(config.serialize()))
    }

    @Test
    fun oldFormatConfigParsesWithLyricsOnlyDefaults() {
        // A v2.9 serialized config has no lo* keys at all.
        val old = "bg=solid;tr=0.2;cr=20;ts=1.1;art=1;ctl=1;prg=0;" +
            "acc=0;lsur=1;lfont=18;lalign=center;lart=1;cpre=blue;" +
            "ctint=0;chi=0.7;cref=0.7;ceg=0.7;cart=0;cred=0;pl=-1;style=spotify"
        val parsed = WidgetConfig.parse(old)
        val defaults = WidgetConfig()
        assertEquals(WidgetBackground.Solid, parsed.background)
        assertEquals("spotify", parsed.stylePreset)
        assertEquals(defaults.lyricsOnlyLayout, parsed.lyricsOnlyLayout)
        assertEquals(defaults.lyricsOnlyActiveArgb, parsed.lyricsOnlyActiveArgb)
        assertEquals(defaults.lyricsOnlyFontScale, parsed.lyricsOnlyFontScale, 0.001f)
        assertEquals(defaults.lyricsOnlyBold, parsed.lyricsOnlyBold)
        assertEquals(defaults.lyricsOnlyBackground, parsed.lyricsOnlyBackground)
        assertEquals(defaults.lyricsOnlyLineCount, parsed.lyricsOnlyLineCount)
        // Garbage lyrics-only values fall back / clamp instead of crashing.
        val garbage = WidgetConfig.parse(
            "lolayout=nope;lofont=99;loalign=sideways;lobg=nope;lolines=42;lopad=-3"
        )
        assertEquals(LyricsOnlyLayout.Focus.id, garbage.lyricsOnlyLayout)
        assertEquals(1.8f, garbage.lyricsOnlyFontScale, 0.001f)
        assertEquals("center", garbage.lyricsOnlyAlignment)
        assertEquals(LyricsOnlyBackground.Glass.id, garbage.lyricsOnlyBackground)
        assertEquals(5, garbage.lyricsOnlyLineCount)
        assertEquals(0, garbage.lyricsOnlyPaddingDp)
    }

    @Test
    fun lyricsOnlySelectionFocusAndMinimal() {
        val focus = WidgetConfig(lyricsOnlyLayout = "focus", lyricsOnlyLineCount = 3)
        val selection = lyricsOnlySelection(lines, 6_500L, 0L, focus)
        assertTrue(selection.hasLyrics)
        assertEquals(1, selection.index)
        assertEquals(
            listOf("first", "second"),
            selection.lines.map { it.text }
        )
        // Next line is the blank instrumental break: omitted, not faked.
        assertEquals(
            listOf(LyricsOnlyRole.Previous, LyricsOnlyRole.Current),
            selection.lines.map { it.role }
        )
        assertEquals(3, selection.slotCount)

        val minimal = WidgetConfig(
            lyricsOnlyLayout = "minimal", lyricsOnlyLineCount = 5
        )
        val single = lyricsOnlySelection(lines, 6_500L, 0L, minimal)
        assertEquals(1, single.slotCount)
        assertEquals(listOf("second"), single.lines.map { it.text })

        val five = WidgetConfig(lyricsOnlyLayout = "centered", lyricsOnlyLineCount = 5)
        val wide = lyricsOnlySelection(lines, 13_500L, 0L, five)
        assertEquals(listOf("second", "fourth"), wide.lines.map { it.text })
        assertEquals(listOf(-2, 0), wide.lines.map { it.offset })
    }

    @Test
    fun lyricsOnlySelectionEdgeCases() {
        val focus = WidgetConfig()
        // Before the first line: upcoming line in the Next role.
        val before = lyricsOnlySelection(lines, 0L, 0L, focus)
        assertEquals(-1, before.index)
        assertEquals(listOf("first"), before.lines.map { it.text })
        assertEquals(LyricsOnlyRole.Next, before.lines.single().role)
        assertEquals(1, before.lines.single().offset)
        // Instrumental break as the active line renders as a note.
        val breakSelection = lyricsOnlySelection(lines, 10_000L, 0L, focus)
        assertEquals(
            "♪",
            breakSelection.lines.first { it.offset == 0 }.text
        )
        // No timed lyrics: empty selection, renderer shows its fallback.
        val none = lyricsOnlySelection(
            listOf(LyricLine(null, "plain only")), 10_000L, 0L, focus
        )
        assertFalse(none.hasLyrics)
        assertTrue(none.lines.isEmpty())
        // Offset is honored like the crystal widget.
        val shifted = lyricsOnlySelection(lines, 1_500L, 4_000L, focus)
        assertEquals(
            "second",
            shifted.lines.first { it.offset == 0 }.text
        )
    }

    @Test
    fun lyricsOnlySizingAndAlignment() {
        assertEquals(
            20f,
            lyricsOnlyCurrentFontSp(WidgetConfig(lyricsOnlyLayout = "minimal")),
            0.001f
        )
        assertEquals(
            45f,
            lyricsOnlyCurrentFontSp(
                WidgetConfig(lyricsOnlyLayout = "large", lyricsOnlyFontScale = 1.5f)
            ),
            0.001f
        )
        // Centered side lines stay near-equal; Focus sides shrink.
        val centered = WidgetConfig(lyricsOnlyLayout = "centered")
        val focus = WidgetConfig(lyricsOnlyLayout = "focus")
        assertTrue(lyricsOnlySideFontSp(centered) > lyricsOnlySideFontSp(focus))
        // Centered always centers, whatever the stored alignment.
        assertEquals(
            "center",
            lyricsOnlyAlignment(
                WidgetConfig(lyricsOnlyLayout = "centered", lyricsOnlyAlignment = "start")
            )
        )
        assertEquals(
            "start",
            lyricsOnlyAlignment(
                WidgetConfig(lyricsOnlyLayout = "focus", lyricsOnlyAlignment = "start")
            )
        )
    }

    @Test
    fun lyricsOnlyColorsThemeSpotifyAndGrayscale() {
        val theme = bwTheme().copy(
            accent = 0xFF8FD8FF.toInt(),
            glassTint = 0xFF14507F.toInt(),
            monochrome = false
        )
        // Theme-follow: active uses the resolved lyric color.
        val themed = deriveLyricsOnlyColors(theme, WidgetConfig(), SPOTIFY_GREEN_ARGB)
        assertEquals(SPOTIFY_GREEN_ARGB, themed.active)
        assertEquals(theme.textPrimary, themed.text)
        assertEquals(theme.textSecondary, themed.previous)
        // Spotify preset: charcoal + green, custom active wins.
        val spotify = deriveLyricsOnlyColors(
            theme, WidgetConfig(stylePreset = "spotify"), 0
        )
        assertEquals(SPOTIFY_GREEN_ARGB, spotify.active)
        assertEquals(0xFFB3B3B3.toInt(), spotify.next)
        val custom = deriveLyricsOnlyColors(
            theme,
            WidgetConfig(
                stylePreset = "spotify",
                lyricsOnlyActiveArgb = 0xFFFF0000.toInt(),
                lyricsOnlyBackground = "transparent"
            ),
            0
        )
        assertEquals(0xFFFF0000.toInt(), custom.active)
        assertEquals(0, argbAlpha(custom.backgroundTop))
        assertEquals(0, argbAlpha(custom.borderTop))
        // BLACK & WHITE: every color strictly grayscale, customs included.
        val mono = deriveLyricsOnlyColors(
            bwTheme(),
            WidgetConfig(
                stylePreset = "spotify",
                lyricsOnlyTextArgb = 0xFFFF0000.toInt(),
                lyricsOnlyActiveArgb = 0xFF00FF00.toInt(),
                lyricsOnlyPreviousArgb = 0xFF0000FF.toInt(),
                lyricsOnlyBackgroundArgb = 0xFF123456.toInt()
            ),
            SPOTIFY_GREEN_ARGB
        )
        listOf(
            mono.backgroundTop, mono.backgroundBottom, mono.borderTop,
            mono.borderBottom, mono.text, mono.active, mono.previous, mono.next
        ).forEach { color ->
            assertTrue(
                "color ${Integer.toHexString(color)} is not grayscale",
                isGrayscaleArgb(color)
            )
        }
    }

    @Test
    fun lyricsOnlyDedupeKeyAndSnapshotRestore() {
        val config = WidgetConfig()
        val a = lyricsOnlySelection(lines, 5_100L, 0L, config)
        val b = lyricsOnlySelection(lines, 8_900L, 0L, config)
        // Same visible line (e.g. pause/resume) dedupes; new line does not.
        assertEquals(
            lyricsOnlyStateKey(7L, a, config),
            lyricsOnlyStateKey(7L, b, config)
        )
        val c = lyricsOnlySelection(lines, 13_100L, 0L, config)
        assertFalse(
            lyricsOnlyStateKey(7L, a, config) == lyricsOnlyStateKey(7L, c, config)
        )
        // Persisted snapshot restores the same visible lines.
        val restored = LyricsOnlySnapshot.fromSelection(7L, a).toSelection(config)
        assertEquals(a.lines, restored.lines)
        assertEquals(a.index, restored.index)
        assertTrue(restored.hasLyrics)
    }
}
