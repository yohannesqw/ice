package com.pro.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SliderTest {

    private fun roundTrip(config: SliderConfig, w: Float = 800f, h: Float = 400f) {
        for (t in listOf(0f, 0.1f, 0.25f, 0.42f, 0.5f, 0.73f, 0.9f, 1f)) {
            val p = SliderGeometryMath.pointAt(config, t, w, h, 24f)
            val back = SliderGeometryMath.inverse(config, p.x, p.y, w, h, 24f)
            assertEquals("geometry=${config.geometry} t=$t", t, back, 0.012f)
        }
    }

    @Test
    fun geometryRoundTrips() {
        roundTrip(SliderConfig(geometry = SliderGeometry.Straight))
        roundTrip(SliderConfig(geometry = SliderGeometry.Straight, lengthFraction = 0.6f))
        roundTrip(SliderConfig(geometry = SliderGeometry.Vertical))
        roundTrip(SliderConfig(geometry = SliderGeometry.Wave, waveAmplitude = 0.8f, waveFrequency = 3f))
        roundTrip(SliderConfig(geometry = SliderGeometry.Arc, arcDepth = 0.2f))
        roundTrip(SliderConfig(geometry = SliderGeometry.Arc, arcDepth = 1f))
        roundTrip(SliderConfig(geometry = SliderGeometry.Circular, startAngleDeg = 135f, sweepAngleDeg = 270f))
        roundTrip(SliderConfig(geometry = SliderGeometry.Circular, startAngleDeg = -90f, sweepAngleDeg = 350f))
        roundTrip(SliderConfig(geometry = SliderGeometry.Spiral, spiralTurns = 2.25f))
        roundTrip(SliderConfig(geometry = SliderGeometry.Spiral, spiralTurns = 4f, spiralSpacing = 0.1f))
        roundTrip(SliderConfig(geometry = SliderGeometry.Spiral, spiralTurns = 0.75f, spiralSpacing = 0.5f))
    }

    @Test
    fun inverseClampsOutsideTrack() {
        val straight = SliderConfig()
        assertEquals(0f, SliderGeometryMath.inverse(straight, -500f, 200f, 800f, 400f, 24f), 0.001f)
        assertEquals(1f, SliderGeometryMath.inverse(straight, 5000f, 200f, 800f, 400f, 24f), 0.001f)
        val vertical = SliderConfig(geometry = SliderGeometry.Vertical)
        // Top of a vertical slider is max, bottom is min.
        assertTrue(SliderGeometryMath.inverse(vertical, 400f, 0f, 800f, 400f, 24f) > 0.95f)
        assertTrue(SliderGeometryMath.inverse(vertical, 400f, 400f, 800f, 400f, 24f) < 0.05f)
    }

    @Test
    fun circularAngleMapping() {
        val config = SliderConfig(
            geometry = SliderGeometry.Circular, startAngleDeg = 0f, sweepAngleDeg = 180f
        )
        val start = SliderGeometryMath.pointAt(config, 0f, 400f, 400f, 20f)
        val mid = SliderGeometryMath.pointAt(config, 0.5f, 400f, 400f, 20f)
        val end = SliderGeometryMath.pointAt(config, 1f, 400f, 400f, 20f)
        assertTrue(start.x > 200f && abs(start.y - 200f) < 1f) // 3 o'clock
        assertTrue(abs(mid.x - 200f) < 1f && mid.y > 200f) // 6 o'clock (clockwise)
        assertTrue(end.x < 200f && abs(end.y - 200f) < 1f) // 9 o'clock
    }

    @Test
    fun spiralRadiusGrowsWithValue() {
        val config = SliderConfig(geometry = SliderGeometry.Spiral, spiralTurns = 3f)
        fun radius(t: Float): Float {
            val p = SliderGeometryMath.pointAt(config, t, 400f, 400f, 20f)
            return kotlin.math.hypot(p.x - 200f, p.y - 200f)
        }
        assertTrue(radius(0f) < radius(0.5f))
        assertTrue(radius(0.5f) < radius(1f))
    }

    @Test
    fun configSerializationRoundTrip() {
        val config = SliderConfig(
            geometry = SliderGeometry.Spiral,
            preset = SliderPreset.NeonSpectrum,
            thicknessDp = 11f,
            thumbShape = SliderThumbShape.Pill,
            thumbColorArgb = 0xFF3366CC.toInt(),
            spiralTurns = 3.5f,
            waveFrequency = 4f,
            squareEnds = true,
            haptics = false
        )
        assertEquals(config, SliderConfig.parse(config.serialize()))
        assertEquals(SliderConfig(), SliderConfig.parse(null))
        assertEquals(SliderConfig(), SliderConfig.parse("garbage;;=;;"))
        // Out-of-range values are clamped, not crashing.
        val clamped = SliderConfig.parse("thick=999;turns=99;len=0.01")
        assertTrue(clamped.thicknessDp <= 24f)
        assertTrue(clamped.spiralTurns <= 4f)
        assertTrue(clamped.lengthFraction >= 0.4f)
    }

    @Test
    fun scopeApplyAndReset() {
        val spiral = SliderConfig(geometry = SliderGeometry.Spiral)
        var state = SliderStudioState().withConfig(SliderScope.Playback, spiral)
        assertEquals(SliderGeometry.Straight, state.configFor(SliderScope.General).geometry)
        state = state.applyGlobally(SliderScope.Playback)
        assertEquals(SliderGeometry.Spiral, state.configFor(SliderScope.Equalizer).geometry)
        assertEquals(SliderGeometry.Spiral, state.configFor(SliderScope.General).geometry)
        val reset = state.copy(dynamic = DynamicColorSettings(intensity = 0.3f)).resetAll()
        assertEquals(SliderConfig(), reset.playback)
        assertEquals(0.3f, reset.dynamic.intensity, 0.001f) // dynamic settings survive reset
    }

    @Test
    fun paletteExtractionFromSyntheticPixels() {
        // 70% deep blue, 20% orange, 10% near-black.
        val pixels = IntArray(1000) { i ->
            when {
                i < 700 -> 0xFF0B3D91.toInt()
                i < 900 -> 0xFFFF7A1A.toInt()
                else -> 0xFF0A0A0C.toInt()
            }
        }
        val palette = extractPalette(pixels)
        assertNotNull(palette)
        palette!!
        // Dominant is the blue.
        assertTrue(blueOf(palette.dominant) > redOf(palette.dominant))
        // Accent is saturated (orange or blue), never gray.
        val (_, sat, _) = argbToHsv(palette.accent)
        assertTrue(sat > 0.4f)
        // Background is the darkest.
        assertTrue(relativeLuminance(palette.background) <= relativeLuminance(palette.dominant))
        assertNull(extractPalette(IntArray(0)))
        assertNull(extractPalette(IntArray(10) { 0 })) // fully transparent
    }

    @Test
    fun harmonyTransforms() {
        val palette = AlbumPalette(
            dominant = 0xFF2050C8.toInt(), secondary = 0xFF20C850.toInt(),
            accent = 0xFF2050C8.toInt(), background = 0xFF101018.toInt(),
            highlight = 0xFF88AAFF.toInt()
        )
        val complementary = applyHarmony(palette, ColorHarmony.Complementary)
        val hueDiff = abs(argbToHsv(complementary.accent).first - argbToHsv(palette.dominant).first)
        assertTrue(abs(hueDiff - 180f) < 12f)
        val mono = applyHarmony(palette, ColorHarmony.Monochrome)
        assertTrue(isGrayscaleArgb(mono.accent))
        assertTrue(isGrayscaleArgb(mono.highlight))
        assertEquals(palette, applyHarmony(palette, ColorHarmony.Natural))
    }

    @Test
    fun contrastAdjustmentBounds() {
        val darkBg = 0xFF0B1016.toInt()
        val tooDark = 0xFF14202E.toInt()
        val adjusted = ensureContrast(tooDark, darkBg, darkTheme = true)
        assertTrue(contrastRatio(adjusted, darkBg) >= 3f)
        val lightBg = 0xFFF4F6F8.toInt()
        val tooLight = 0xFFDDE8F0.toInt()
        val adjustedLight = ensureContrast(tooLight, lightBg, darkTheme = false)
        assertTrue(contrastRatio(adjustedLight, lightBg) >= 3f)
        // Already-readable colors pass through unchanged.
        val good = 0xFF57C4EE.toInt()
        assertEquals(good, ensureContrast(good, darkBg, darkTheme = true))
    }

    @Test
    fun blackWhiteForcesGrayscale() {
        val palette = AlbumPalette(
            dominant = 0xFFFF2200.toInt(), secondary = 0xFF00FF88.toInt(),
            accent = 0xFF2244FF.toInt(), background = 0xFF101018.toInt(),
            highlight = 0xFFFFFF00.toInt()
        )
        val resolved = resolveDynamicAccent(
            settings = DynamicColorSettings(enabled = true),
            palette = palette,
            themeAccent = 0xFF57C4EE.toInt(),
            themeBackground = 0xFF000000.toInt(),
            darkTheme = true,
            monochromeTheme = true
        )
        assertTrue(isGrayscaleArgb(resolved))
        // Manual accent also grayscaled under B&W.
        val manual = resolveDynamicAccent(
            settings = DynamicColorSettings(manualAccentArgb = 0xFFFF0000.toInt()),
            palette = null,
            themeAccent = 0xFF57C4EE.toInt(),
            themeBackground = 0xFFFFFFFF.toInt(),
            darkTheme = false,
            monochromeTheme = true
        )
        assertTrue(isGrayscaleArgb(manual))
    }

    @Test
    fun dynamicAccentFallbacksAndIntensity() {
        val themeAccent = 0xFF57C4EE.toInt()
        val bg = 0xFF0B1016.toInt()
        // Disabled + no manual → theme accent (contrast-adjusted).
        val off = resolveDynamicAccent(
            DynamicColorSettings(enabled = false), null, themeAccent, bg,
            darkTheme = true, monochromeTheme = false
        )
        assertEquals(ensureContrast(themeAccent, bg, true), off)
        // Intensity 0 → theme accent even with a palette.
        val palette = AlbumPalette(
            0xFFFF5500.toInt(), 0xFFFF5500.toInt(), 0xFFFF5500.toInt(),
            0xFF101018.toInt(), 0xFFFFAA00.toInt()
        )
        val zero = resolveDynamicAccent(
            DynamicColorSettings(enabled = true, intensity = 0f), palette,
            themeAccent, bg, darkTheme = true, monochromeTheme = false
        )
        assertEquals(off, zero)
        // Full intensity moves toward the palette accent (redder).
        val full = resolveDynamicAccent(
            DynamicColorSettings(enabled = true, intensity = 1f), palette,
            themeAccent, bg, darkTheme = true, monochromeTheme = false
        )
        assertTrue(redOf(full) > redOf(zero))
    }

    @Test
    fun paletteCacheEvictionAndKeys() {
        val cache = LruCache<String, Int>(3)
        cache.put("a", 1); cache.put("b", 2); cache.put("c", 3)
        assertEquals(2, cache.get("b")) // touch b
        cache.put("d", 4) // evicts a (least recently used)
        assertNull(cache.get("a"))
        assertEquals(3, cache.size())
        assertEquals(paletteCacheKey(7L, 1L, null), paletteCacheKey(7L, 99L, "other"))
        assertTrue(paletteCacheKey(0L, 5L, null) != paletteCacheKey(0L, 6L, null))
        // Palette serialization round-trip.
        val palette = AlbumPalette(1, 2, 3, 4, 5)
        assertEquals(palette, AlbumPalette.parse(palette.serialize()))
        assertNull(AlbumPalette.parse("1,2,3"))
    }

    @Test
    fun eqZeroCentering() {
        assertEquals(0.5f, EqMapping.zeroFraction(-15f, 15f), 0.001f)
        assertEquals(0f, EqMapping.dbForFraction(0.5f, -15f, 15f), 0.001f)
        assertEquals(-15f, EqMapping.dbForFraction(0f, -15f, 15f), 0.001f)
        assertEquals(15f, EqMapping.dbForFraction(1f, -15f, 15f), 0.001f)
        // Asymmetric range.
        assertEquals(0f, EqMapping.dbForFraction(EqMapping.zeroFraction(-12f, 6f), -12f, 6f), 0.01f)
    }

    @Test
    fun precisionDragSensitivity() {
        assertEquals(1f, precisionSensitivity(0f), 0.001f)
        assertEquals(1f, precisionSensitivity(24f), 0.001f)
        val mid = precisionSensitivity(120f)
        assertTrue(mid in 0.3f..0.8f)
        assertEquals(0.08f, precisionSensitivity(500f), 0.001f)
        // Monotonic decreasing.
        assertTrue(precisionSensitivity(60f) > precisionSensitivity(160f))
    }

    @Test
    fun waveformDeterministic() {
        val a = waveformBars(1234, 48)
        val b = waveformBars(1234, 48)
        assertTrue(a.contentEquals(b))
        assertTrue(a.all { it in 0.05f..1f })
        assertTrue(!a.contentEquals(waveformBars(999, 48)))
    }

    @Test
    fun dynamicSettingsRoundTrip() {
        val settings = DynamicColorSettings(
            enabled = false, scope = DynamicScope.Glass, locked = true,
            manualAccentArgb = 0xFF112233.toInt(), intensity = 0.4f,
            harmony = ColorHarmony.Analogous
        )
        assertEquals(settings, DynamicColorSettings.parse(settings.serialize()))
        assertEquals(DynamicColorSettings(), DynamicColorSettings.parse(null))
    }
}
