package com.pro.ice

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure color logic for the v2.9 visual identity system: HSV/RGB/HEX
 * conversion, contrast math, complementary palette generation, lyric color
 * resolution and custom-theme serialization. No Android dependencies so it
 * can be unit-tested on the JVM. Colors are ARGB ints (0xAARRGGBB).
 */

/** How ordinary UI controls render their accent coloring. */
enum class ColorRenderMode(val id: String, val label: String, val description: String) {
    Solid("solid", "Solid colors", "Single-color buttons, sliders and active states"),
    Gradient("gradient", "Gradient colors", "The existing gradient control appearance");

    companion object {
        fun fromId(id: String?): ColorRenderMode =
            entries.firstOrNull { it.id == id } ?: Gradient
    }
}

/** Spotify-inspired green used as the default active lyric color. */
const val SPOTIFY_GREEN_ARGB: Int = 0xFF1ED760.toInt()

// ---------------------------------------------------------------------------
// HSV <-> RGB <-> HEX
// ---------------------------------------------------------------------------

fun rgbArgb(red: Int, green: Int, blue: Int, alpha: Int = 255): Int =
    ((alpha.coerceIn(0, 255)) shl 24) or
        ((red.coerceIn(0, 255)) shl 16) or
        ((green.coerceIn(0, 255)) shl 8) or
        blue.coerceIn(0, 255)

fun alphaOf(argb: Int): Int = (argb ushr 24) and 0xFF

/** "#1ED760" style, alpha ignored. */
fun argbToHex(argb: Int): String =
    "#%02X%02X%02X".format(redOf(argb), greenOf(argb), blueOf(argb))

/**
 * Parse "#RGB", "#RRGGBB", "#AARRGGBB" (with or without '#').
 * Returns null for anything invalid.
 */
fun parseHexColor(raw: String): Int? {
    val hex = raw.trim().removePrefix("#").trim()
    if (hex.isEmpty() || hex.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) {
        return null
    }
    return when (hex.length) {
        3 -> {
            val r = hex[0].digitToInt(16) * 17
            val g = hex[1].digitToInt(16) * 17
            val b = hex[2].digitToInt(16) * 17
            rgbArgb(r, g, b)
        }
        6 -> hex.toLongOrNull(16)?.let { rgbArgb(((it shr 16) and 0xFF).toInt(), ((it shr 8) and 0xFF).toInt(), (it and 0xFF).toInt()) }
        8 -> hex.toLongOrNull(16)?.let {
            rgbArgb(
                ((it shr 16) and 0xFF).toInt(), ((it shr 8) and 0xFF).toInt(),
                (it and 0xFF).toInt(), ((it shr 24) and 0xFF).toInt()
            )
        }
        else -> null
    }
}

// ---------------------------------------------------------------------------
// Contrast + palette generation
// ---------------------------------------------------------------------------

fun grayscaleArgbOf(argb: Int): Int {
    val y = (0.299f * redOf(argb) + 0.587f * greenOf(argb) + 0.114f * blueOf(argb))
        .roundToInt().coerceIn(0, 255)
    return rgbArgb(y, y, y, alphaOf(argb))
}

/** Blend two ARGB colors; t=0 -> a, t=1 -> b. */
fun blendArgbColors(a: Int, b: Int, t: Float): Int {
    val f = t.coerceIn(0f, 1f)
    fun mix(x: Int, y: Int) = (x + (y - x) * f).roundToInt().coerceIn(0, 255)
    return rgbArgb(
        mix(redOf(a), redOf(b)), mix(greenOf(a), greenOf(b)),
        mix(blueOf(a), blueOf(b)), mix(alphaOf(a), alphaOf(b))
    )
}

/**
 * Adjust [color] brightness (keeping hue/saturation) until it reaches
 * [minRatio] contrast against [background], moving away from the
 * background's luminance. Returns the closest passing color found.
 */
fun ensureContrastArgb(color: Int, background: Int, minRatio: Float = 4.5f): Int {
    if (contrastRatio(color, background) >= minRatio) return color
    val (h, s, v) = argbToHsv(color)
    val lighten = relativeLuminance(background) < 0.35
    var best = color
    var bestRatio = contrastRatio(color, background)
    for (step in 1..40) {
        val nv = if (lighten) v + (1f - v) * step / 40f else v * (1f - step / 40f)
        val candidate = hsvToArgb(h, s, nv)
        val ratio = contrastRatio(candidate, background)
        if (ratio > bestRatio) { best = candidate; bestRatio = ratio }
        if (ratio >= minRatio) return candidate
    }
    // Fall back to black/white whichever contrasts more.
    val black = rgbArgb(0, 0, 0)
    val white = rgbArgb(255, 255, 255)
    return if (contrastRatio(white, background) >= contrastRatio(black, background)) white else black
}

/** Complementary color (hue + 180) at similar saturation/value. */
fun complementaryArgb(argb: Int): Int {
    val (h, s, v) = argbToHsv(argb)
    return hsvToArgb(h + 180f, s, v)
}

/** Analogous secondary (hue + 32), slightly softer. */
fun analogousArgb(argb: Int): Int {
    val (h, s, v) = argbToHsv(argb)
    return hsvToArgb(h + 32f, (s * 0.85f).coerceIn(0f, 1f), v)
}

/** Readable foreground (near-black or white) on top of [argb]. */
fun onColorArgb(argb: Int): Int =
    if (relativeLuminance(argb) > 0.32) rgbArgb(0x0B, 0x14, 0x1C) else rgbArgb(255, 255, 255)

// ---------------------------------------------------------------------------
// Lyric color settings
// ---------------------------------------------------------------------------

enum class LyricColorMode(val id: String, val label: String) {
    ThemeDefault("theme", "Theme Default"),
    SpotifyGreen("spotify_green", "Spotify Green"),
    Custom("custom", "Custom Color");

    companion object {
        fun fromId(id: String?): LyricColorMode =
            entries.firstOrNull { it.id == id } ?: SpotifyGreen
    }
}

/**
 * Persisted lyric appearance. Colors are ARGB; 0 = derive from theme.
 * Defaults: Spotify Green active line, subdued gray previous, white/muted
 * upcoming (theme text colors), gentle scale on, karaoke on when the data
 * carries word timestamps.
 */
data class LyricStyleSettings(
    val mode: LyricColorMode = LyricColorMode.SpotifyGreen,
    val customActiveArgb: Int = SPOTIFY_GREEN_ARGB,
    val previousArgb: Int = 0,
    val upcomingArgb: Int = 0,
    /** 0..1 — how strongly the active line stands out (alpha/scale mix). */
    val highlightIntensity: Float = 0.8f,
    /** "medium" | "semibold" | "bold" | "extrabold" */
    val activeWeight: String = "bold",
    /** 0..1 — color/opacity transition speed. */
    val transitionSpeed: Float = 0.6f,
    val scaleEmphasis: Boolean = true,
    val karaoke: Boolean = true
) {
    fun serialize(): String = listOf(
        "mode=${mode.id}",
        "active=$customActiveArgb",
        "prev=$previousArgb",
        "up=$upcomingArgb",
        "hi=${highlightIntensity.coerceIn(0f, 1f)}",
        "w=$activeWeight",
        "ts=${transitionSpeed.coerceIn(0f, 1f)}",
        "scale=${if (scaleEmphasis) 1 else 0}",
        "kar=${if (karaoke) 1 else 0}"
    ).joinToString(";")

    companion object {
        fun parse(raw: String?): LyricStyleSettings {
            if (raw.isNullOrBlank()) return LyricStyleSettings()
            val map = raw.split(";").mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) null else part.substring(0, idx) to part.substring(idx + 1)
            }.toMap()
            val d = LyricStyleSettings()
            return LyricStyleSettings(
                mode = LyricColorMode.fromId(map["mode"]),
                customActiveArgb = map["active"]?.toIntOrNull() ?: d.customActiveArgb,
                previousArgb = map["prev"]?.toIntOrNull() ?: 0,
                upcomingArgb = map["up"]?.toIntOrNull() ?: 0,
                highlightIntensity = map["hi"]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: d.highlightIntensity,
                activeWeight = map["w"]?.takeIf { it in setOf("medium", "semibold", "bold", "extrabold") } ?: d.activeWeight,
                transitionSpeed = map["ts"]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: d.transitionSpeed,
                scaleEmphasis = map["scale"]?.let { it == "1" } ?: d.scaleEmphasis,
                karaoke = map["kar"]?.let { it == "1" } ?: d.karaoke
            )
        }
    }
}

/**
 * Resolve the active lyric color. Strictly grayscale themes always stay
 * grayscale regardless of mode/custom color.
 */
fun resolveActiveLyricArgb(
    settings: LyricStyleSettings,
    themeAccentArgb: Int,
    monochromeTheme: Boolean,
    themeTextPrimaryArgb: Int
): Int {
    val resolved = when (settings.mode) {
        LyricColorMode.ThemeDefault -> themeAccentArgb
        LyricColorMode.SpotifyGreen -> SPOTIFY_GREEN_ARGB
        LyricColorMode.Custom -> settings.customActiveArgb
    }
    return if (monochromeTheme) {
        // Keep the theme's own text/accent (already grayscale); never tint.
        if (settings.mode == LyricColorMode.ThemeDefault) themeAccentArgb
        else grayscaleArgbOf(resolved).let {
            // Ensure it still reads as "active" against the background by
            // preferring the primary text color when the gray is too dim.
            if (contrastRatio(it, themeTextPrimaryArgb) < 1.6f &&
                relativeLuminance(it) < relativeLuminance(themeTextPrimaryArgb)
            ) themeTextPrimaryArgb else it
        }
    } else resolved
}

/** Previous/upcoming lyric colors: explicit setting or theme-derived. */
fun resolveLyricSideArgb(explicitArgb: Int, themeFallbackArgb: Int, monochromeTheme: Boolean): Int {
    val base = if (explicitArgb != 0) explicitArgb else themeFallbackArgb
    return if (monochromeTheme) grayscaleArgbOf(base) else base
}

// ---------------------------------------------------------------------------
// Custom themes / palettes
// ---------------------------------------------------------------------------

/**
 * A user-saved custom palette. Generated from a chosen accent with
 * complementary/analogous support colors and contrast-guarded text, on a
 * dark or light base depending on [dark].
 */
data class CustomPalette(
    val id: String,
    val name: String,
    val accentArgb: Int,
    val secondaryArgb: Int,
    val backgroundArgb: Int,
    val surfaceArgb: Int,
    val surfaceVariantArgb: Int,
    val textPrimaryArgb: Int,
    val textSecondaryArgb: Int,
    val dark: Boolean = true
) {
    fun serialize(): String = listOf(
        id,
        name.replace("|", " ").replace("\n", " "),
        accentArgb.toString(),
        secondaryArgb.toString(),
        backgroundArgb.toString(),
        surfaceArgb.toString(),
        surfaceVariantArgb.toString(),
        textPrimaryArgb.toString(),
        textSecondaryArgb.toString(),
        if (dark) "1" else "0"
    ).joinToString("|")

    companion object {
        fun parse(line: String): CustomPalette? {
            val p = line.split("|")
            if (p.size < 10) return null
            fun intAt(i: Int): Int? = p[i].toIntOrNull()
            return CustomPalette(
                id = p[0].ifBlank { return null },
                name = p[1].ifBlank { "Custom" },
                accentArgb = intAt(2) ?: return null,
                secondaryArgb = intAt(3) ?: return null,
                backgroundArgb = intAt(4) ?: return null,
                surfaceArgb = intAt(5) ?: return null,
                surfaceVariantArgb = intAt(6) ?: return null,
                textPrimaryArgb = intAt(7) ?: return null,
                textSecondaryArgb = intAt(8) ?: return null,
                dark = p[9] != "0"
            )
        }

        /** Build a full palette from one accent color. */
        fun generate(id: String, name: String, accentArgb: Int, dark: Boolean = true): CustomPalette {
            val (h, s, _) = argbToHsv(accentArgb)
            val secondary = analogousArgb(accentArgb)
            return if (dark) {
                val background = hsvToArgb(h, min(s, 0.45f), 0.05f)
                val surface = hsvToArgb(h, min(s, 0.40f), 0.10f)
                val variant = hsvToArgb(h, min(s, 0.35f), 0.16f)
                val textPrimary = ensureContrastArgb(rgbArgb(0xF2, 0xF7, 0xFB), background, 7f)
                val textSecondary = ensureContrastArgb(
                    blendArgbColors(textPrimary, background, 0.35f), background, 4.5f
                )
                CustomPalette(
                    id, name,
                    ensureContrastArgb(accentArgb, background, 3f),
                    ensureContrastArgb(secondary, background, 3f),
                    background, surface, variant, textPrimary, textSecondary, true
                )
            } else {
                val background = hsvToArgb(h, min(s, 0.18f), 0.98f)
                val surface = rgbArgb(255, 255, 255)
                val variant = hsvToArgb(h, min(s, 0.25f), 0.90f)
                val textPrimary = ensureContrastArgb(rgbArgb(0x10, 0x16, 0x1D), background, 7f)
                val textSecondary = ensureContrastArgb(
                    blendArgbColors(textPrimary, background, 0.35f), background, 4.5f
                )
                CustomPalette(
                    id, name,
                    ensureContrastArgb(accentArgb, background, 3f),
                    ensureContrastArgb(secondary, background, 3f),
                    background, surface, variant, textPrimary, textSecondary, false
                )
            }
        }
    }
}

fun serializeCustomPalettes(palettes: List<CustomPalette>): String =
    palettes.joinToString("\n") { it.serialize() }

fun parseCustomPalettes(raw: String?): List<CustomPalette> =
    raw?.lines()?.mapNotNull { CustomPalette.parse(it.trim()) } ?: emptyList()

/** Recent/saved color lists: comma-separated ARGB ints, most recent first. */
fun parseColorList(raw: String?): List<Int> =
    raw?.split(",")?.mapNotNull { it.trim().toIntOrNull() }?.distinct() ?: emptyList()

fun serializeColorList(colors: List<Int>): String = colors.distinct().joinToString(",")

/** Push a color to the front of a recent list, capped. */
fun pushRecentColor(existing: List<Int>, argb: Int, cap: Int = 12): List<Int> =
    (listOf(argb) + existing.filter { it != argb }).take(cap)
