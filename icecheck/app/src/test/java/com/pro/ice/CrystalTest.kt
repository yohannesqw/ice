package com.pro.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrystalTest {

    private fun blueDominant(color: Int): Boolean =
        argbBlue(color) > argbRed(color) && argbBlue(color) > argbGreen(color)

    @Test
    fun blueCrystalIsBlueDominant() {
        val palette = deriveCrystalPalette(WidgetConfig())
        assertTrue(blueDominant(palette.deep))
        assertTrue(blueDominant(palette.mid))
        assertTrue(blueDominant(palette.electric))
        assertTrue(blueDominant(palette.cyan))
        assertEquals(1f, palette.alphaFactor, 0.001f)
    }

    @Test
    fun darkCrystalIsNearBlack() {
        val palette = deriveCrystalPalette(
            WidgetConfig(crystalPreset = CrystalPreset.DarkCrystal.id)
        )
        assertTrue(relativeLuminance(palette.deep) < 0.01f)
        assertTrue(relativeLuminance(palette.mid) < 0.03f)
        assertTrue(relativeLuminance(palette.electric) < 0.06f)
    }

    @Test
    fun clearCrystalIsNeutralAndMoreTransparent() {
        val palette = deriveCrystalPalette(
            WidgetConfig(crystalPreset = CrystalPreset.ClearCrystal.id)
        )
        // Neutral: channels close together, no strong blue cast.
        val spread = maxOf(
            argbRed(palette.mid), argbGreen(palette.mid), argbBlue(palette.mid)
        ) - minOf(
            argbRed(palette.mid), argbGreen(palette.mid), argbBlue(palette.mid)
        )
        assertTrue(spread <= 40)
        assertTrue(palette.alphaFactor < 1f)
    }

    @Test
    fun artworkAmbientUsesArtworkColorButStaysDark() {
        val red = 0xFFD92626.toInt()
        val palette = deriveCrystalPalette(
            WidgetConfig(crystalPreset = CrystalPreset.ArtworkAmbient.id),
            artworkColor = red
        )
        // Red artwork shifts the body away from pure blue...
        assertTrue(argbRed(palette.electric) > argbRed(0xFF0B6FE0.toInt()))
        // ...but luminance stays capped for white text.
        assertTrue(relativeLuminance(palette.representative) < 0.08f)
    }

    @Test
    fun customTintRecolorsBody() {
        val green = wheelTintArgb(130f)
        val palette = deriveCrystalPalette(WidgetConfig(crystalTintArgb = green))
        assertTrue(argbGreen(palette.electric) > argbGreen(0xFF0B6FE0.toInt()))
    }

    @Test
    fun blackWhiteForcesStrictGrayscale() {
        val palette = deriveCrystalPalette(
            WidgetConfig(
                crystalPreset = CrystalPreset.ArtworkAmbient.id,
                crystalTintArgb = wheelTintArgb(280f),
                crystalArtworkAccent = true
            ),
            artworkColor = 0xFFFF8800.toInt(),
            monochrome = true
        )
        val colors = listOf(
            palette.deep, palette.mid, palette.electric, palette.cyan,
            palette.lightPool, palette.rimBright, palette.rimSilver,
            palette.rimShadow, palette.iridescentA, palette.iridescentB,
            palette.accent, palette.textSecondary, palette.textTertiary,
            palette.representative
        )
        assertTrue(colors.all { isGrayscaleArgb(it) })
    }

    @Test
    fun whiteLyricTextContrastAtLeast45ForAllPresets() {
        for (preset in CrystalPreset.entries) {
            val palette = deriveCrystalPalette(
                WidgetConfig(crystalPreset = preset.id),
                artworkColor = 0xFFEEEEEE.toInt() // worst-case bright artwork
            )
            val ratio = contrastRatio(palette.textPrimary, palette.representative)
            assertTrue("${preset.label} contrast $ratio", ratio >= 4.5f)
        }
        // Even a bright custom tint is luminance-capped.
        val tinted = deriveCrystalPalette(
            WidgetConfig(crystalTintArgb = wheelTintArgb(55f))
        )
        assertTrue(contrastRatio(tinted.textPrimary, tinted.representative) >= 4.5f)
    }

    @Test
    fun layoutSelectionThresholds() {
        assertEquals(LyricsWidgetSize.Compact, lyricsWidgetSize(320, 90))
        assertEquals(LyricsWidgetSize.Compact, lyricsWidgetSize(200, 160))
        assertEquals(LyricsWidgetSize.Medium, lyricsWidgetSize(320, 180))
        assertEquals(LyricsWidgetSize.Medium, lyricsWidgetSize(280, 260))
        assertEquals(LyricsWidgetSize.Large, lyricsWidgetSize(320, 260))
        assertEquals(LyricsWidgetSize.Large, lyricsWidgetSize(420, 320))
    }

    @Test
    fun cacheKeySensitivity() {
        val base = WidgetConfig()
        val key = crystalCacheKey(660, 380, base, 7L, 0, false, 0)
        assertEquals(key, crystalCacheKey(660, 380, base, 7L, 0, false, 3))
        assertNotEquals(key, crystalCacheKey(720, 380, base, 7L, 0, false, 0))
        assertNotEquals(key, crystalCacheKey(660, 380, base, 8L, 0, false, 0))
        assertNotEquals(key, crystalCacheKey(660, 380, base, 7L, 0, true, 0))
        assertNotEquals(key, crystalCacheKey(660, 380, base, 7L, 0, false, 1))
        assertNotEquals(
            key,
            crystalCacheKey(
                660, 380,
                base.copy(crystalPreset = CrystalPreset.DarkCrystal.id),
                7L, 0, false, 0
            )
        )
        assertNotEquals(
            key,
            crystalCacheKey(
                660, 380, base.copy(crystalEdgeGlow = 0.2f), 7L, 0, false, 0
            )
        )
        assertNotEquals(
            key,
            crystalCacheKey(
                660, 380, base.copy(transparency = 0.5f), 7L, 0, false, 0
            )
        )
        assertNotEquals(
            key,
            crystalCacheKey(
                660, 380, base.copy(lyricsArtworkBackground = false),
                7L, 0, false, 0
            )
        )
    }

    @Test
    fun hueWheelMath() {
        assertEquals(0f, hueFromWheelOffset(0f, -10f), 0.01f)   // top = red
        assertEquals(90f, hueFromWheelOffset(10f, 0f), 0.01f)   // right
        assertEquals(180f, hueFromWheelOffset(0f, 10f), 0.01f)  // bottom
        assertEquals(270f, hueFromWheelOffset(-10f, 0f), 0.01f) // left
        val red = hsvToArgb(0f, 1f, 1f)
        assertEquals(255, argbRed(red)); assertEquals(0, argbGreen(red))
        val blue = hsvToArgb(240f, 1f, 1f)
        assertEquals(255, argbBlue(blue)); assertEquals(0, argbRed(blue))
        assertEquals(hsvToArgb(10f, 1f, 1f), hsvToArgb(370f, 1f, 1f))
    }

    @Test
    fun configCrystalFieldsRoundTrip() {
        val config = WidgetConfig(
            crystalPreset = CrystalPreset.DarkCrystal.id,
            crystalTintArgb = wheelTintArgb(200f),
            crystalHighlight = 0.25f,
            crystalReflection = 0.9f,
            crystalEdgeGlow = 0.1f,
            crystalArtworkAccent = true,
            crystalReduceAnimations = true
        )
        assertEquals(config, WidgetConfig.parse(config.serialize()))
        // Old v2.5 configs parse with Blue Crystal defaults.
        val legacy = WidgetConfig.parse("bg=glass;tr=0.15;lart=0")
        assertEquals(CrystalPreset.BlueCrystal.id, legacy.crystalPreset)
        assertEquals(false, legacy.lyricsArtworkBackground)
    }

    @Test
    fun savedPresetSerializationRoundTrip() {
        val config = WidgetConfig(
            crystalPreset = CrystalPreset.ClearCrystal.id,
            crystalTintArgb = wheelTintArgb(300f),
            transparency = 0.4f,
            crystalHighlight = 0.3f,
            crystalReflection = 0.8f,
            crystalEdgeGlow = 0.55f,
            crystalArtworkAccent = true,
            crystalReduceAnimations = true
        )
        val saved = CrystalSavedPreset.fromConfig("Midnight | crystal", config)
        assertEquals("Midnight   crystal", saved.name)
        val restored = parseCrystalPresets(serializeCrystalPresets(listOf(saved)))
        assertEquals(listOf(saved), restored)
        val applied = restored[0].applyTo(WidgetConfig())
        assertEquals(config.crystalPreset, applied.crystalPreset)
        assertEquals(config.crystalTintArgb, applied.crystalTintArgb)
        assertEquals(config.transparency, applied.transparency, 0.001f)
        assertEquals(true, applied.crystalReduceAnimations)
        assertTrue(parseCrystalPresets("garbage\n\n").isEmpty())
        assertTrue(parseCrystalPresets(null).isEmpty())
    }
}
