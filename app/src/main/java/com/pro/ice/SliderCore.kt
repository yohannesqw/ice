package com.pro.ice

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure slider-studio logic (v2.7): track geometry math, configuration,
 * dynamic album palette extraction and color transforms. No Android or
 * Compose dependencies so everything here is JVM unit-testable.
 * Colors are ARGB ints.
 */

enum class SliderGeometry(val id: String, val label: String) {
    Straight("straight", "Straight"),
    Arc("arc", "Curved / Arc"),
    Circular("circular", "Circular / Radial"),
    Spiral("spiral", "Spiral"),
    Wave("wave", "Wave"),
    Vertical("vertical", "Vertical");

    companion object {
        fun fromId(id: String?): SliderGeometry = entries.firstOrNull { it.id == id } ?: Straight
    }
}

enum class SliderPreset(val id: String, val label: String) {
    PixelExpressive("pixel", "Pixel Expressive"),
    SpotifyMinimal("spotify", "Spotify Minimal"),
    LiquidGlass("glass", "Liquid Glass"),
    NeonSpectrum("neon", "Neon Spectrum"),
    PureMinimal("minimal", "Pure Minimal"),
    StudioAnalog("analog", "Studio Analog");

    companion object {
        fun fromId(id: String?): SliderPreset = entries.firstOrNull { it.id == id } ?: LiquidGlass
    }
}

enum class SliderThumbShape(val id: String, val label: String) {
    Circle("circle", "Circular"),
    Pill("pill", "Pill"),
    RoundedSquare("square", "Rounded square"),
    Glass("glass", "Glass"),
    Dot("dot", "Minimal dot");

    companion object {
        fun fromId(id: String?): SliderThumbShape = entries.firstOrNull { it.id == id } ?: Glass
    }
}

enum class SliderScope(val id: String, val label: String) {
    Playback("playback", "Playback"),
    Equalizer("equalizer", "Equalizer"),
    General("general", "General");

    companion object {
        fun fromId(id: String?): SliderScope = entries.firstOrNull { it.id == id } ?: General
    }
}

enum class ThicknessPreset(val label: String, val dp: Float) {
    UltraThin("Ultra-thin", 2f),
    Thin("Thin", 3.5f),
    Medium("Medium", 5f),
    Thick("Thick", 8f),
    ExtraThick("Extra thick", 12f)
}

/**
 * Centralized slider configuration. Geometry and appearance are fully
 * independent: any preset renders on any geometry.
 */
data class SliderConfig(
    val geometry: SliderGeometry = SliderGeometry.Straight,
    val preset: SliderPreset = SliderPreset.LiquidGlass,
    /** Base track thickness in dp (custom value; presets just set this). */
    val thicknessDp: Float = 5f,
    /** Multipliers for the active / inactive sections. */
    val activeThicknessScale: Float = 1f,
    val inactiveThicknessScale: Float = 1f,
    /** Fraction of the available length the track spans (0.4..1). */
    val lengthFraction: Float = 1f,
    val cornerRadiusDp: Float = 999f,
    val squareEnds: Boolean = false,
    val thumbShape: SliderThumbShape = SliderThumbShape.Glass,
    val thumbSizeDp: Float = 16f,
    val thumbAlpha: Float = 1f,
    /** 0 = follow accent/dynamic color. */
    val thumbColorArgb: Int = 0,
    val thumbReflection: Boolean = true,
    /** 0..1 outer glow strength. */
    val glow: Float = 0.35f,
    /** 0..1 thumb shadow strength. */
    val shadow: Float = 0.5f,
    // Geometry parameters ("custom" path customization)
    /** Arc: 0 = nearly straight, 1 = deep semicircle. */
    val arcDepth: Float = 0.55f,
    /** Circular/arc start angle in degrees (0 = 3 o'clock, clockwise). */
    val startAngleDeg: Float = 135f,
    /** Circular sweep in degrees. */
    val sweepAngleDeg: Float = 270f,
    val spiralTurns: Float = 2.25f,
    /** Spiral: inner radius as fraction of outer radius. */
    val spiralSpacing: Float = 0.22f,
    /** Wave amplitude as fraction of half-height. */
    val waveAmplitude: Float = 0.55f,
    val waveFrequency: Float = 2f,
    val centerValue: Boolean = true,
    // Interaction
    val floatingValue: Boolean = true,
    val haptics: Boolean = true,
    /** 0..1 palette/value transition speed. */
    val transitionSpeed: Float = 0.6f,
    /** Deterministic waveform behind a straight playback track. */
    val waveformBackground: Boolean = false,
    /** Extra spacing around the slider in dp. */
    val spacingDp: Float = 0f
) {
    fun serialize(): String = listOf(
        "geo=${geometry.id}", "preset=${preset.id}", "thick=$thicknessDp",
        "act=$activeThicknessScale", "inact=$inactiveThicknessScale",
        "len=$lengthFraction", "corner=$cornerRadiusDp", "square=${if (squareEnds) 1 else 0}",
        "thumb=${thumbShape.id}", "thumbSize=$thumbSizeDp", "thumbAlpha=$thumbAlpha",
        "thumbColor=$thumbColorArgb", "reflect=${if (thumbReflection) 1 else 0}",
        "glow=$glow", "shadow=$shadow", "arc=$arcDepth", "start=$startAngleDeg",
        "sweep=$sweepAngleDeg", "turns=$spiralTurns", "spacing=$spiralSpacing",
        "amp=$waveAmplitude", "freq=$waveFrequency", "center=${if (centerValue) 1 else 0}",
        "float=${if (floatingValue) 1 else 0}", "haptic=${if (haptics) 1 else 0}",
        "trans=$transitionSpeed", "waveBg=${if (waveformBackground) 1 else 0}",
        "pad=$spacingDp"
    ).joinToString(";")

    companion object {
        fun parse(raw: String?): SliderConfig {
            if (raw.isNullOrBlank()) return SliderConfig()
            val map = raw.split(';').mapNotNull {
                val parts = it.split('=', limit = 2)
                if (parts.size == 2) parts[0] to parts[1] else null
            }.toMap()
            fun f(key: String, fallback: Float) = map[key]?.toFloatOrNull() ?: fallback
            fun b(key: String, fallback: Boolean) = map[key]?.let { it == "1" } ?: fallback
            val d = SliderConfig()
            return SliderConfig(
                geometry = SliderGeometry.fromId(map["geo"]),
                preset = SliderPreset.fromId(map["preset"]),
                thicknessDp = f("thick", d.thicknessDp).coerceIn(1f, 24f),
                activeThicknessScale = f("act", d.activeThicknessScale).coerceIn(0.4f, 2.5f),
                inactiveThicknessScale = f("inact", d.inactiveThicknessScale).coerceIn(0.4f, 2.5f),
                lengthFraction = f("len", d.lengthFraction).coerceIn(0.4f, 1f),
                cornerRadiusDp = f("corner", d.cornerRadiusDp).coerceIn(0f, 999f),
                squareEnds = b("square", d.squareEnds),
                thumbShape = SliderThumbShape.fromId(map["thumb"]),
                thumbSizeDp = f("thumbSize", d.thumbSizeDp).coerceIn(6f, 40f),
                thumbAlpha = f("thumbAlpha", d.thumbAlpha).coerceIn(0.15f, 1f),
                thumbColorArgb = map["thumbColor"]?.toIntOrNull() ?: 0,
                thumbReflection = b("reflect", d.thumbReflection),
                glow = f("glow", d.glow).coerceIn(0f, 1f),
                shadow = f("shadow", d.shadow).coerceIn(0f, 1f),
                arcDepth = f("arc", d.arcDepth).coerceIn(0f, 1f),
                startAngleDeg = f("start", d.startAngleDeg),
                sweepAngleDeg = f("sweep", d.sweepAngleDeg).coerceIn(30f, 350f),
                spiralTurns = f("turns", d.spiralTurns).coerceIn(0.75f, 4f),
                spiralSpacing = f("spacing", d.spiralSpacing).coerceIn(0.05f, 0.6f),
                waveAmplitude = f("amp", d.waveAmplitude).coerceIn(0f, 1f),
                waveFrequency = f("freq", d.waveFrequency).coerceIn(0.5f, 5f),
                centerValue = b("center", d.centerValue),
                floatingValue = b("float", d.floatingValue),
                haptics = b("haptic", d.haptics),
                transitionSpeed = f("trans", d.transitionSpeed).coerceIn(0f, 1f),
                waveformBackground = b("waveBg", d.waveformBackground),
                spacingDp = f("pad", d.spacingDp).coerceIn(0f, 24f)
            )
        }
    }
}

/** Preferred canvas height (dp) for a geometry in list/settings contexts. */
fun sliderHeightDp(config: SliderConfig, compact: Boolean = false): Float = when (config.geometry) {
    SliderGeometry.Straight -> 44f
    SliderGeometry.Vertical -> if (compact) 120f else 170f
    SliderGeometry.Arc -> if (compact) 72f else 96f
    SliderGeometry.Wave -> if (compact) 64f else 84f
    SliderGeometry.Circular -> if (compact) 120f else 168f
    SliderGeometry.Spiral -> if (compact) 128f else 176f
}

/**
 * Track geometry math. Coordinates are pixels inside a width×height box;
 * a padding inset keeps the thumb inside. pointAt maps normalized value
 * t (0..1) to the path; inverse maps a touch point back to t.
 */
object SliderGeometryMath {
    data class Pt(val x: Float, val y: Float)

    fun pointAt(config: SliderConfig, t: Float, width: Float, height: Float, pad: Float): Pt {
        val v = t.coerceIn(0f, 1f)
        val w = max(1f, width - pad * 2)
        val h = max(1f, height - pad * 2)
        val cx = width / 2f
        val cy = height / 2f
        return when (config.geometry) {
            SliderGeometry.Straight -> {
                val span = w * config.lengthFraction
                Pt(cx - span / 2f + span * v, cy)
            }
            SliderGeometry.Vertical -> {
                val span = h * config.lengthFraction
                // Value increases upward.
                Pt(cx, cy + span / 2f - span * v)
            }
            SliderGeometry.Wave -> {
                val span = w * config.lengthFraction
                val x = cx - span / 2f + span * v
                val amp = h / 2f * config.waveAmplitude
                val y = cy + sin(v * config.waveFrequency * 2f * PI.toFloat()) * amp
                Pt(x, y)
            }
            SliderGeometry.Arc -> {
                // Arc bulging upward; depth controls sweep from shallow to semicircle+.
                val sweep = (40f + config.arcDepth * 150f) // 40..190 degrees
                val start = 180f + (180f - sweep) / 2f // symmetric about top (270)
                val radius = min(w, h * 2f) / 2f
                val centerY = cy + radius * 0.45f
                val angle = Math.toRadians((start + sweep * v).toDouble())
                Pt(cx + (radius * cos(angle)).toFloat(), centerY + (radius * sin(angle)).toFloat())
            }
            SliderGeometry.Circular -> {
                val radius = min(w, h) / 2f
                val angle = Math.toRadians((config.startAngleDeg + config.sweepAngleDeg * v).toDouble())
                Pt(cx + (radius * cos(angle)).toFloat(), cy + (radius * sin(angle)).toFloat())
            }
            SliderGeometry.Spiral -> {
                val outer = min(w, h) / 2f
                val inner = outer * config.spiralSpacing
                val radius = inner + (outer - inner) * v
                val angle = Math.toRadians(
                    (config.startAngleDeg + config.spiralTurns * 360f * v).toDouble()
                )
                Pt(cx + (radius * cos(angle)).toFloat(), cy + (radius * sin(angle)).toFloat())
            }
        }
    }

    /**
     * Inverse mapping. Straight/vertical/wave-x are analytic; the rest use
     * a dense sample search plus local refinement, which is accurate to
     * well under 1% of the range for every supported parameter set.
     */
    fun inverse(config: SliderConfig, x: Float, y: Float, width: Float, height: Float, pad: Float): Float {
        val w = max(1f, width - pad * 2)
        val h = max(1f, height - pad * 2)
        val cx = width / 2f
        val cy = height / 2f
        when (config.geometry) {
            SliderGeometry.Straight -> {
                val span = w * config.lengthFraction
                return ((x - (cx - span / 2f)) / span).coerceIn(0f, 1f)
            }
            SliderGeometry.Vertical -> {
                val span = h * config.lengthFraction
                return ((cy + span / 2f - y) / span).coerceIn(0f, 1f)
            }
            SliderGeometry.Wave -> {
                // x is monotonic along the wave, so invert on x exactly.
                val span = w * config.lengthFraction
                return ((x - (cx - span / 2f)) / span).coerceIn(0f, 1f)
            }
            else -> Unit
        }
        // Sampled nearest point + ternary-style refinement around the best.
        var bestT = 0f
        var bestDist = Float.MAX_VALUE
        val samples = 360
        for (i in 0..samples) {
            val t = i.toFloat() / samples
            val p = pointAt(config, t, width, height, pad)
            val d = hypot(p.x - x, p.y - y)
            if (d < bestDist) {
                bestDist = d
                bestT = t
            }
        }
        var lo = max(0f, bestT - 1f / samples)
        var hi = min(1f, bestT + 1f / samples)
        repeat(24) {
            val m1 = lo + (hi - lo) / 3f
            val m2 = hi - (hi - lo) / 3f
            val p1 = pointAt(config, m1, width, height, pad)
            val p2 = pointAt(config, m2, width, height, pad)
            if (hypot(p1.x - x, p1.y - y) < hypot(p2.x - x, p2.y - y)) hi = m2 else lo = m1
        }
        return ((lo + hi) / 2f).coerceIn(0f, 1f)
    }

    /** Distance from a point to the track (for precision-drag falloff). */
    fun distanceToTrack(config: SliderConfig, x: Float, y: Float, width: Float, height: Float, pad: Float): Float {
        val t = inverse(config, x, y, width, height, pad)
        val p = pointAt(config, t, width, height, pad)
        return hypot(p.x - x, p.y - y)
    }
}

/**
 * Precision dragging: the farther the finger moves away from the track
 * (perpendicular), the finer the adjustment. At the track sensitivity is
 * 1; at [fullDistancePx] away it bottoms out at [minSensitivity].
 */
fun precisionSensitivity(distancePx: Float, fullDistancePx: Float = 220f, minSensitivity: Float = 0.08f): Float {
    if (distancePx <= 24f) return 1f
    val f = ((distancePx - 24f) / (fullDistancePx - 24f)).coerceIn(0f, 1f)
    return 1f - f * (1f - minSensitivity)
}

/** Zero-centered EQ mapping helpers (fraction 0..1 ↔ dB). */
object EqMapping {
    fun fractionForDb(db: Float, minDb: Float, maxDb: Float): Float =
        ((db - minDb) / (maxDb - minDb).coerceAtLeast(0.001f)).coerceIn(0f, 1f)

    fun dbForFraction(fraction: Float, minDb: Float, maxDb: Float): Float =
        minDb + fraction.coerceIn(0f, 1f) * (maxDb - minDb)

    fun zeroFraction(minDb: Float, maxDb: Float): Float = fractionForDb(0f, minDb, maxDb)
}

// ---------------------------------------------------------------------------
// Dynamic album colors
// ---------------------------------------------------------------------------

enum class DynamicScope(val id: String, val label: String) {
    SlidersOnly("sliders", "Sliders only"),
    Interface("interface", "Throughout interface"),
    Glass("glass", "Glass effects");

    companion object {
        fun fromId(id: String?): DynamicScope = entries.firstOrNull { it.id == id } ?: SlidersOnly
    }
}

enum class ColorHarmony(val id: String, val label: String) {
    Natural("natural", "Natural"),
    Complementary("complementary", "Complementary"),
    Analogous("analogous", "Analogous"),
    Monochrome("mono", "Monochrome");

    companion object {
        fun fromId(id: String?): ColorHarmony = entries.firstOrNull { it.id == id } ?: Natural
    }
}

data class AlbumPalette(
    val dominant: Int,
    val secondary: Int,
    val accent: Int,
    val background: Int,
    val highlight: Int
) {
    fun serialize(): String = listOf(dominant, secondary, accent, background, highlight)
        .joinToString(",")

    companion object {
        fun parse(raw: String?): AlbumPalette? {
            val parts = raw?.split(',')?.mapNotNull { it.toIntOrNull() } ?: return null
            if (parts.size != 5) return null
            return AlbumPalette(parts[0], parts[1], parts[2], parts[3], parts[4])
        }
    }
}

data class DynamicColorSettings(
    val enabled: Boolean = true,
    val scope: DynamicScope = DynamicScope.SlidersOnly,
    val locked: Boolean = false,
    /** 0 = no manual accent. */
    val manualAccentArgb: Int = 0,
    /** 0..1 how strongly artwork colors replace theme colors. */
    val intensity: Float = 0.85f,
    val harmony: ColorHarmony = ColorHarmony.Natural
) {
    fun serialize(): String = listOf(
        "on=${if (enabled) 1 else 0}", "scope=${scope.id}",
        "lock=${if (locked) 1 else 0}", "manual=$manualAccentArgb",
        "intensity=$intensity", "harmony=${harmony.id}"
    ).joinToString(";")

    companion object {
        fun parse(raw: String?): DynamicColorSettings {
            if (raw.isNullOrBlank()) return DynamicColorSettings()
            val map = raw.split(';').mapNotNull {
                val p = it.split('=', limit = 2)
                if (p.size == 2) p[0] to p[1] else null
            }.toMap()
            val d = DynamicColorSettings()
            return DynamicColorSettings(
                enabled = map["on"]?.let { it == "1" } ?: d.enabled,
                scope = DynamicScope.fromId(map["scope"]),
                locked = map["lock"] == "1",
                manualAccentArgb = map["manual"]?.toIntOrNull() ?: 0,
                intensity = (map["intensity"]?.toFloatOrNull() ?: d.intensity).coerceIn(0f, 1f),
                harmony = ColorHarmony.fromId(map["harmony"])
            )
        }
    }
}

/** Whole Slider Studio state: one config per scope + dynamic colors. */
data class SliderStudioState(
    val playback: SliderConfig = SliderConfig(),
    val equalizer: SliderConfig = SliderConfig(),
    val general: SliderConfig = SliderConfig(),
    val dynamic: DynamicColorSettings = DynamicColorSettings()
) {
    fun configFor(scope: SliderScope): SliderConfig = when (scope) {
        SliderScope.Playback -> playback
        SliderScope.Equalizer -> equalizer
        SliderScope.General -> general
    }

    fun withConfig(scope: SliderScope, config: SliderConfig): SliderStudioState = when (scope) {
        SliderScope.Playback -> copy(playback = config)
        SliderScope.Equalizer -> copy(equalizer = config)
        SliderScope.General -> copy(general = config)
    }

    /** Apply one scope's config to every scope. */
    fun applyGlobally(from: SliderScope): SliderStudioState {
        val config = configFor(from)
        return copy(playback = config, equalizer = config, general = config)
    }

    fun resetAll(): SliderStudioState = SliderStudioState(dynamic = dynamic)
}

/** Small LRU cache with explicit eviction (palette cache). */
class LruCache<K, V>(private val maxEntries: Int) {
    private val map = LinkedHashMap<K, V>(16, 0.75f, true)

    @Synchronized
    fun get(key: K): V? = map[key]

    @Synchronized
    fun put(key: K, value: V) {
        map[key] = value
        while (map.size > maxEntries) {
            val eldest = map.keys.firstOrNull() ?: break
            map.remove(eldest)
        }
    }

    @Synchronized
    fun size(): Int = map.size

    @Synchronized
    fun clear() = map.clear()
}

/** Stable cache key for an artwork identity. */
fun paletteCacheKey(albumId: Long, songId: Long, artworkUri: String?): String {
    val base = when {
        albumId > 0 -> "album:$albumId"
        !artworkUri.isNullOrBlank() -> "uri:$artworkUri"
        else -> "song:$songId"
    }
    return base + ":" + base.hashCode().toString(16)
}

// --- ARGB helpers (pure) ---

fun argb(a: Int, r: Int, g: Int, b: Int): Int =
    ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

fun redOf(c: Int) = (c shr 16) and 0xFF
fun greenOf(c: Int) = (c shr 8) and 0xFF
fun blueOf(c: Int) = c and 0xFF





/**
 * Adjust [color] toward white (dark theme) or black (light theme) until it
 * reaches [minContrast] against [background], so dynamic accents stay
 * readable. Bounded: never loops forever, returns best effort.
 */
fun ensureContrast(color: Int, background: Int, darkTheme: Boolean, minContrast: Float = 3f): Int {
    var result = color or (0xFF shl 24)
    if (contrastRatio(result, background) >= minContrast) return result
    val target = if (darkTheme) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
    var step = 0.08f
    while (step <= 1f) {
        result = blendArgb(color, target, step)
        if (contrastRatio(result, background) >= minContrast) return result
        step += 0.08f
    }
    return result
}

/** HSV of an ARGB color: hue 0..360, saturation/value 0..1. */
fun argbToHsv(c: Int): Triple<Float, Float, Float> {
    val r = redOf(c) / 255f
    val g = greenOf(c) / 255f
    val b = blueOf(c) / 255f
    val maxC = max(r, max(g, b))
    val minC = min(r, min(g, b))
    val delta = maxC - minC
    val hue = when {
        delta == 0f -> 0f
        maxC == r -> 60f * (((g - b) / delta) % 6f)
        maxC == g -> 60f * ((b - r) / delta + 2f)
        else -> 60f * ((r - g) / delta + 4f)
    }
    val sat = if (maxC == 0f) 0f else delta / maxC
    return Triple(((hue % 360f) + 360f) % 360f, sat, maxC)
}

fun rotateHue(c: Int, degrees: Float): Int {
    val (h, s, v) = argbToHsv(c)
    return hsvToArgb(h + degrees, s, v)
}

/** Apply a harmony rule to a palette's accent/highlight. */
fun applyHarmony(palette: AlbumPalette, harmony: ColorHarmony): AlbumPalette = when (harmony) {
    ColorHarmony.Natural -> palette
    ColorHarmony.Complementary -> palette.copy(
        accent = rotateHue(palette.dominant, 180f),
        highlight = rotateHue(palette.dominant, 180f)
    )
    ColorHarmony.Analogous -> palette.copy(
        secondary = rotateHue(palette.dominant, 30f),
        accent = rotateHue(palette.dominant, -30f),
        highlight = rotateHue(palette.dominant, 45f)
    )
    ColorHarmony.Monochrome -> palette.copy(
        secondary = grayscaleArgb(palette.secondary),
        accent = grayscaleArgb(palette.accent),
        highlight = grayscaleArgb(palette.highlight)
    )
}

/**
 * Extract a palette from raw pixels via a quantized histogram (4 bits per
 * channel). Dominant = most frequent bucket; accent = most saturated
 * frequent bucket; secondary = frequent bucket far from dominant;
 * background = darkest frequent bucket; highlight = complementary hue of
 * dominant at readable brightness. Returns null for empty input.
 */
fun extractPalette(pixels: IntArray): AlbumPalette? {
    if (pixels.isEmpty()) return null
    val counts = HashMap<Int, Int>()
    val sums = HashMap<Int, LongArray>()
    var sampled = 0
    val step = max(1, pixels.size / 4096)
    var i = 0
    while (i < pixels.size) {
        val c = pixels[i]
        if ((c ushr 24) > 16) {
            val key = ((redOf(c) shr 4) shl 8) or ((greenOf(c) shr 4) shl 4) or (blueOf(c) shr 4)
            counts[key] = (counts[key] ?: 0) + 1
            val sum = sums.getOrPut(key) { LongArray(3) }
            sum[0] += redOf(c); sum[1] += greenOf(c); sum[2] += blueOf(c)
            sampled++
        }
        i += step
    }
    if (sampled == 0) return null
    fun average(key: Int): Int {
        val sum = sums[key] ?: return 0xFF000000.toInt()
        val n = max(1, counts[key] ?: 1)
        return argb(255, (sum[0] / n).toInt(), (sum[1] / n).toInt(), (sum[2] / n).toInt())
    }
    val sorted = counts.entries.sortedByDescending { it.value }
    val dominant = average(sorted.first().key)
    // Accent: saturated and reasonably frequent.
    val accentEntry = sorted.take(24).maxByOrNull { entry ->
        val color = average(entry.key)
        val (_, sat, value) = argbToHsv(color)
        val freq = entry.value.toFloat() / sampled
        sat * 0.75f + min(freq * 4f, 1f) * 0.25f + if (value in 0.25f..0.95f) 0.1f else 0f
    }
    val accent = accentEntry?.let { average(it.key) } ?: dominant
    // Secondary: frequent but hue-distant from dominant.
    val dominantHue = argbToHsv(dominant).first
    val secondaryEntry = sorted.take(24).maxByOrNull { entry ->
        val color = average(entry.key)
        val hueDiff = abs(argbToHsv(color).first - dominantHue)
        val circular = min(hueDiff, 360f - hueDiff) / 180f
        (entry.value.toFloat() / sampled) * 0.6f + circular * 0.4f
    }
    val secondary = secondaryEntry?.let { average(it.key) } ?: accent
    // Background: darkest frequent bucket.
    val background = sorted.take(16).map { average(it.key) }
        .minByOrNull { relativeLuminance(it) } ?: dominant
    val (dh, ds, dv) = argbToHsv(dominant)
    val highlight = hsvToArgb(dh + 180f, max(ds, 0.45f), max(dv, 0.65f))
    return AlbumPalette(dominant, secondary, accent, background, highlight)
}

/**
 * Resolve the effective accent for sliders/UI from dynamic settings, an
 * extracted palette (nullable), and the theme accent. Handles manual
 * override, intensity blending, harmony, contrast and B&W grayscale.
 */
fun resolveDynamicAccent(
    settings: DynamicColorSettings,
    palette: AlbumPalette?,
    themeAccent: Int,
    themeBackground: Int,
    darkTheme: Boolean,
    monochromeTheme: Boolean
): Int {
    var result = when {
        settings.manualAccentArgb != 0 -> settings.manualAccentArgb
        !settings.enabled || palette == null -> themeAccent
        else -> {
            val harmonized = applyHarmony(palette, settings.harmony)
            blendArgb(themeAccent, harmonized.accent, settings.intensity)
        }
    }
    result = ensureContrast(result, themeBackground, darkTheme)
    if (monochromeTheme) result = grayscaleArgb(result)
    return result
}

/** Deterministic waveform bar heights (0..1) seeded by track identity. */
fun waveformBars(seed: Int, count: Int = 48): FloatArray {
    var state = seed * 1103515245 + 12345
    fun next(): Float {
        state = state * 1103515245 + 12345
        return ((state ushr 16) and 0x7FFF) / 32767f
    }
    val bars = FloatArray(count)
    var level = 0.5f
    for (i in 0 until count) {
        level = (level * 0.62f + next() * 0.38f).coerceIn(0.12f, 1f)
        val envelope = 0.55f + 0.45f * sin(i.toFloat() / max(1, count - 1) * PI.toFloat())
        bars[i] = (level * envelope).coerceIn(0.08f, 1f)
    }
    return bars
}

fun sqrtSafe(v: Float): Float = sqrt(max(0f, v))
