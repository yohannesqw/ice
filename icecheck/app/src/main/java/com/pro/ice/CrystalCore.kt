package com.pro.ice

import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure logic for the Deep Blue Liquid Crystal lyrics-widget material:
 * preset palette derivation, contrast math, layout selection, cache keys,
 * hue-wheel math and saved-preset serialization. No Android dependencies
 * so it is unit-testable on the JVM. Colors are ARGB ints.
 *
 * The crystal material is a dedicated style for the lyrics widget only,
 * explicitly requested by Pro; it does not replace the original ICE
 * glass anywhere else.
 */

enum class CrystalPreset(val id: String, val label: String) {
    BlueCrystal("blue", "Blue Crystal"),
    ArtworkAmbient("artwork", "Artwork Ambient"),
    DarkCrystal("dark", "Dark Crystal"),
    ClearCrystal("clear", "Clear Crystal");

    companion object {
        fun fromId(id: String?): CrystalPreset =
            entries.firstOrNull { it.id == id } ?: BlueCrystal
    }
}

enum class LyricsWidgetSize { Compact, Medium, Large }

/**
 * Layout class from the widget's actual size in dp (from
 * AppWidgetManager options). Compact is a short strip, Large needs room
 * for spacious lyrics plus controls/timestamps/favorite.
 */
fun lyricsWidgetSize(widthDp: Int, heightDp: Int): LyricsWidgetSize = when {
    heightDp < 140 || (widthDp < 250 && heightDp < 180) -> LyricsWidgetSize.Compact
    widthDp >= 300 && heightDp >= 230 -> LyricsWidgetSize.Large
    else -> LyricsWidgetSize.Medium
}

/** Derived crystal colors for one preset + customization combination. */
data class CrystalPalette(
    val deep: Int,
    val mid: Int,
    val electric: Int,
    val cyan: Int,
    val lightPool: Int,
    val rimBright: Int,
    val rimSilver: Int,
    val rimShadow: Int,
    val iridescentA: Int,
    val iridescentB: Int,
    val accent: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val textTertiary: Int,
    /** Representative blended body color behind the lyrics (contrast). */
    val representative: Int,
    /** 0..1 multiplier on body alpha (Clear Crystal is more transparent). */
    val alphaFactor: Float
)

private fun darken(color: Int, fraction: Float): Int =
    blendArgb(color, 0xFF000000.toInt(), fraction)

private fun lighten(color: Int, fraction: Float): Int =
    blendArgb(color, 0xFFFFFFFF.toInt(), fraction)

/** Scale a color down until its relative luminance is at most [maxLum]. */
private fun capLuminance(color: Int, maxLum: Float): Int {
    var result = color
    var guard = 0
    while (relativeLuminance(result) > maxLum && guard < 24) {
        result = darken(result, 0.12f)
        guard++
    }
    return result
}

/**
 * Derive the crystal palette. [artworkColor] is the dominant artwork
 * color (0 when unknown); [monochrome] forces strict grayscale for the
 * BLACK & WHITE theme, including tint and artwork accents.
 */
fun deriveCrystalPalette(
    config: WidgetConfig,
    artworkColor: Int = 0,
    monochrome: Boolean = false
): CrystalPalette {
    val preset = CrystalPreset.fromId(config.crystalPreset)
    var deep: Int
    var mid: Int
    var electric: Int
    var cyan: Int
    var alphaFactor = 1f
    when (preset) {
        CrystalPreset.BlueCrystal -> {
            deep = 0xFF03153F.toInt()      // deep navy
            mid = 0xFF063B9E.toInt()       // sapphire
            electric = 0xFF0B6FE0.toInt()  // electric blue
            cyan = 0xFF35D3FF.toInt()      // cyan highlight
        }
        CrystalPreset.ArtworkAmbient -> {
            val seed = if (artworkColor != 0) artworkColor else 0xFF0B6FE0.toInt()
            // Keep the crystal structure, tinted by the artwork and
            // darkened enough for white lyric text.
            electric = capLuminance(blendArgb(seed, 0xFF0B6FE0.toInt(), 0.35f), 0.16f)
            mid = capLuminance(blendArgb(seed, 0xFF063B9E.toInt(), 0.45f), 0.08f)
            deep = capLuminance(blendArgb(seed, 0xFF03153F.toInt(), 0.60f), 0.03f)
            cyan = lighten(blendArgb(seed, 0xFF35D3FF.toInt(), 0.55f), 0.15f)
        }
        CrystalPreset.DarkCrystal -> {
            deep = 0xFF010409.toInt()
            mid = 0xFF07101F.toInt()
            electric = 0xFF10233F.toInt()
            cyan = 0xFF6FB7D9.toInt()
        }
        CrystalPreset.ClearCrystal -> {
            deep = 0xFF141B24.toInt()
            mid = 0xFF2A3644.toInt()
            electric = 0xFF46586B.toInt()
            cyan = 0xFFD9E6F2.toInt()
            alphaFactor = 0.55f
        }
    }
    // Custom tint from the hue wheel recolors the glass body without
    // destroying the layered material.
    if (config.crystalTintArgb != 0) {
        val tint = config.crystalTintArgb
        electric = capLuminance(blendArgb(electric, tint, 0.55f), 0.16f)
        mid = capLuminance(blendArgb(mid, tint, 0.40f), 0.08f)
        deep = capLuminance(blendArgb(deep, tint, 0.25f), 0.03f)
        cyan = lighten(blendArgb(cyan, tint, 0.35f), 0.10f)
    }
    val accent = when {
        config.crystalArtworkAccent && artworkColor != 0 ->
            lighten(capLuminance(artworkColor, 0.35f), 0.10f)
        config.crystalTintArgb != 0 -> lighten(config.crystalTintArgb, 0.15f)
        else -> cyan
    }
    val representative = darken(blendArgb(deep, mid, 0.5f), 0.30f)
    val palette = CrystalPalette(
        deep = deep,
        mid = mid,
        electric = electric,
        cyan = cyan,
        lightPool = lighten(cyan, 0.45f),
        rimBright = lighten(cyan, 0.65f),
        rimSilver = blendArgb(0xFFDCEEFF.toInt(), cyan, 0.35f),
        rimShadow = darken(deep, 0.45f),
        iridescentA = blendArgb(cyan, 0xFF8B5CFF.toInt(), 0.45f),
        iridescentB = blendArgb(cyan, 0xFFFF5CA8.toInt(), 0.30f),
        accent = accent,
        textPrimary = 0xFFFFFFFF.toInt(),
        textSecondary = 0xFFC7E6FF.toInt(),
        textTertiary = 0xFF9FC6E8.toInt(),
        representative = representative,
        alphaFactor = alphaFactor
    )
    if (!monochrome) return palette
    return palette.copy(
        deep = grayscaleArgb(palette.deep),
        mid = grayscaleArgb(palette.mid),
        electric = grayscaleArgb(palette.electric),
        cyan = grayscaleArgb(palette.cyan),
        lightPool = grayscaleArgb(palette.lightPool),
        rimBright = grayscaleArgb(palette.rimBright),
        rimSilver = grayscaleArgb(palette.rimSilver),
        rimShadow = grayscaleArgb(palette.rimShadow),
        iridescentA = grayscaleArgb(palette.iridescentA),
        iridescentB = grayscaleArgb(palette.iridescentB),
        accent = grayscaleArgb(palette.accent),
        textSecondary = grayscaleArgb(palette.textSecondary),
        textTertiary = grayscaleArgb(palette.textTertiary),
        representative = grayscaleArgb(palette.representative)
    )
}

// ---------------------------------------------------------------------------
// Contrast (WCAG relative luminance)
// ---------------------------------------------------------------------------

fun relativeLuminance(color: Int): Float {
    fun channel(value: Int): Float {
        val s = value / 255f
        return if (s <= 0.03928f) s / 12.92f
        else ((s + 0.055f) / 1.055f).pow(2.4f)
    }
    return 0.2126f * channel(argbRed(color)) +
        0.7152f * channel(argbGreen(color)) +
        0.0722f * channel(argbBlue(color))
}

fun contrastRatio(foreground: Int, background: Int): Float {
    val l1 = relativeLuminance(foreground)
    val l2 = relativeLuminance(background)
    val lighter = max(l1, l2)
    val darker = min(l1, l2)
    return (lighter + 0.05f) / (darker + 0.05f)
}

// ---------------------------------------------------------------------------
// Hue wheel
// ---------------------------------------------------------------------------

/** HSV (hue 0..360, saturation/value 0..1) to opaque ARGB. */
fun hsvToArgb(hue: Float, saturation: Float, value: Float): Int {
    val h = ((hue % 360f) + 360f) % 360f
    val s = saturation.coerceIn(0f, 1f)
    val v = value.coerceIn(0f, 1f)
    val c = v * s
    val x = c * (1f - kotlin.math.abs((h / 60f) % 2f - 1f))
    val m = v - c
    val (r, g, b) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return argbOf(
        255,
        ((r + m) * 255f).roundToInt(),
        ((g + m) * 255f).roundToInt(),
        ((b + m) * 255f).roundToInt()
    )
}

/**
 * Hue for a point on the circular picker, where the top of the wheel is
 * hue 0 (red) and hue increases clockwise, matching a sweep gradient
 * drawn from -90 degrees.
 */
fun hueFromWheelOffset(dx: Float, dy: Float): Float {
    if (dx == 0f && dy == 0f) return 0f
    val degrees = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat() + 90f
    return ((degrees % 360f) + 360f) % 360f
}

/** Tint color chosen on the wheel: vivid but glass-friendly. */
fun wheelTintArgb(hue: Float): Int = hsvToArgb(hue, 0.82f, 0.92f)

// ---------------------------------------------------------------------------
// Texture cache key
// ---------------------------------------------------------------------------

/**
 * Identity of one rendered crystal texture. Every visual input is in the
 * key so a cached bitmap is only reused when it would render identically;
 * lyric-line updates never change the key except for the reflection
 * phase, which cycles through a small cached set.
 */
fun crystalCacheKey(
    widthPx: Int,
    heightPx: Int,
    config: WidgetConfig,
    artworkKey: Long,
    artworkColor: Int,
    monochrome: Boolean,
    phase: Int
): String = listOf(
    "crystal",
    "${widthPx}x$heightPx",
    config.crystalPreset,
    "tint=${config.crystalTintArgb}",
    "tr=${config.transparency}",
    "hi=${config.crystalHighlight}",
    "re=${config.crystalReflection}",
    "eg=${config.crystalEdgeGlow}",
    "cr=${config.cornerRadiusDp}",
    "artbg=${if (config.lyricsArtworkBackground) 1 else 0}",
    "artacc=${if (config.crystalArtworkAccent) 1 else 0}",
    "art=$artworkKey",
    "artc=$artworkColor",
    "mono=${if (monochrome) 1 else 0}",
    "phase=${phase.mod(3)}"
).joinToString("|")

// ---------------------------------------------------------------------------
// Saved custom presets
// ---------------------------------------------------------------------------

data class CrystalSavedPreset(
    val name: String,
    val preset: String,
    val tintArgb: Int,
    val transparency: Float,
    val highlight: Float,
    val reflection: Float,
    val edgeGlow: Float,
    val artworkAccent: Boolean,
    val reduceAnimations: Boolean
) {
    fun applyTo(config: WidgetConfig): WidgetConfig = config.copy(
        crystalPreset = preset,
        crystalTintArgb = tintArgb,
        transparency = transparency,
        crystalHighlight = highlight,
        crystalReflection = reflection,
        crystalEdgeGlow = edgeGlow,
        crystalArtworkAccent = artworkAccent,
        crystalReduceAnimations = reduceAnimations
    )

    fun serialize(): String = listOf(
        sanitizeCrystalPresetName(name),
        preset,
        tintArgb.toString(),
        transparency.toString(),
        highlight.toString(),
        reflection.toString(),
        edgeGlow.toString(),
        if (artworkAccent) "1" else "0",
        if (reduceAnimations) "1" else "0"
    ).joinToString("|")

    companion object {
        fun fromConfig(name: String, config: WidgetConfig): CrystalSavedPreset =
            CrystalSavedPreset(
                name = sanitizeCrystalPresetName(name),
                preset = config.crystalPreset,
                tintArgb = config.crystalTintArgb,
                transparency = config.transparency,
                highlight = config.crystalHighlight,
                reflection = config.crystalReflection,
                edgeGlow = config.crystalEdgeGlow,
                artworkAccent = config.crystalArtworkAccent,
                reduceAnimations = config.crystalReduceAnimations
            )

        fun parse(raw: String): CrystalSavedPreset? {
            val parts = raw.split("|")
            if (parts.size != 9) return null
            return CrystalSavedPreset(
                name = sanitizeCrystalPresetName(parts[0]),
                preset = CrystalPreset.fromId(parts[1]).id,
                tintArgb = parts[2].toIntOrNull() ?: 0,
                transparency = parts[3].toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.15f,
                highlight = parts[4].toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.7f,
                reflection = parts[5].toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.7f,
                edgeGlow = parts[6].toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.7f,
                artworkAccent = parts[7] == "1",
                reduceAnimations = parts[8] == "1"
            )
        }
    }
}

fun sanitizeCrystalPresetName(name: String): String =
    name.replace('|', ' ').replace(';', ' ').replace('\n', ' ')
        .trim().take(40).ifBlank { "My crystal" }

fun serializeCrystalPresets(presets: List<CrystalSavedPreset>): String =
    presets.take(24).joinToString("\n") { it.serialize() }

fun parseCrystalPresets(raw: String?): List<CrystalSavedPreset> =
    raw?.lines()?.mapNotNull { CrystalSavedPreset.parse(it.trim()) } ?: emptyList()
