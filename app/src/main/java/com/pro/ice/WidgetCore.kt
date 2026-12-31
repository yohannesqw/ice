package com.pro.ice

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure home-screen widget logic: per-widget configuration, theme palette
 * derivation, progress waveform generation, playlist collage selection and
 * lyrics windowing. No Android dependencies so it is unit-testable on the
 * JVM. Colors are ARGB ints (0xAARRGGBB).
 */

enum class WidgetKind(val id: String, val label: String) {
    Compact("compact", "Compact player"),
    Medium("medium", "Player"),
    Large("large", "Large player"),
    Lyrics("lyrics", "Crystal Lyrics"),
    Artwork("artwork", "Album artwork"),
    Playlist("playlist", "Playlist"),
    Minimal("minimal", "Minimal"),
    Visualizer("visualizer", "Progress waveform"),
    LyricsOnly("lyrics_only", "Lyrics only");

    companion object {
        fun fromId(id: String?): WidgetKind = entries.firstOrNull { it.id == id } ?: Medium
    }
}

enum class WidgetBackground(val id: String, val label: String) {
    Glass("glass", "Glass"),
    Solid("solid", "Solid"),
    ArtworkTint("artwork", "Artwork tint"),
    Transparent("transparent", "Transparent");

    companion object {
        fun fromId(id: String?): WidgetBackground =
            entries.firstOrNull { it.id == id } ?: Glass
    }
}

/** Layouts for the lyrics-only widget (v2.10): lyric lines and nothing else. */
enum class LyricsOnlyLayout(val id: String, val label: String) {
    /** Current line only. */
    Minimal("minimal", "Minimal"),
    /** Previous / current / next, side lines smaller and dimmer. */
    Focus("focus", "Focus"),
    /** Lines centered, side lines nearly as large as the current line. */
    Centered("centered", "Centered"),
    /** Big type for reading across the room. */
    Large("large", "Large");

    companion object {
        fun fromId(id: String?): LyricsOnlyLayout =
            entries.firstOrNull { it.id == id } ?: Focus
    }
}

enum class LyricsOnlyBackground(val id: String, val label: String) {
    Transparent("transparent", "Transparent"),
    Solid("solid", "Solid"),
    Glass("glass", "Glass");

    companion object {
        fun fromId(id: String?): LyricsOnlyBackground =
            entries.firstOrNull { it.id == id } ?: Glass
    }
}

/**
 * Persisted per-widget options. Serialized as a compact `key=value;` string
 * in SharedPreferences keyed by appWidgetId; unknown keys are ignored so
 * older/newer versions can share the store safely.
 */
data class WidgetConfig(
    val background: WidgetBackground = WidgetBackground.Glass,
    /** 0 = fully opaque background, 1 = fully transparent. */
    val transparency: Float = 0.15f,
    val cornerRadiusDp: Int = 26,
    /** Multiplier on base text sizes. */
    val textScale: Float = 1f,
    val showArtwork: Boolean = true,
    val showControls: Boolean = true,
    val showProgress: Boolean = true,
    /** 0 = follow theme accent; otherwise an ARGB color. */
    val accentArgb: Int = 0,
    // Lyrics widget
    val lyricsShowSurrounding: Boolean = true,
    val lyricsFontSp: Int = 18,
    /** "center" or "start". */
    val lyricsAlignment: String = "center",
    val lyricsArtworkBackground: Boolean = true,
    // Liquid Crystal lyrics material (v2.6, lyrics widget only)
    /** CrystalPreset id; Blue Crystal is the signature default. */
    val crystalPreset: String = "blue",
    /** 0 = preset tint; otherwise a hue-wheel ARGB tint. */
    val crystalTintArgb: Int = 0,
    /** 0..1 specular highlight intensity. */
    val crystalHighlight: Float = 0.7f,
    /** 0..1 liquid reflection brightness. */
    val crystalReflection: Float = 0.7f,
    /** 0..1 reflective edge glow. */
    val crystalEdgeGlow: Float = 0.7f,
    val crystalArtworkAccent: Boolean = false,
    /** Freeze the reflection phase instead of advancing it on line changes. */
    val crystalReduceAnimations: Boolean = false,
    // Playlist widget: -1 = Favorites, 0 = unconfigured, >0 = playlist id.
    val playlistId: Long = 0L,
    /** "default" follows the ICE theme; "spotify" is the charcoal/green
     *  Spotify-inspired preset (v2.9). Existing presets are untouched. */
    val stylePreset: String = "default",
    // Lyrics-only widget (v2.10). Appended fields: older serialized
    // configs simply lack these keys and parse with the defaults below.
    /** LyricsOnlyLayout id. */
    val lyricsOnlyLayout: String = LyricsOnlyLayout.Focus.id,
    /** Base text ARGB; 0 = follow theme. */
    val lyricsOnlyTextArgb: Int = 0,
    /** Active-line ARGB; 0 = base text / lyric-style color. */
    val lyricsOnlyActiveArgb: Int = 0,
    /** Previous-line ARGB; 0 = base text / theme secondary. */
    val lyricsOnlyPreviousArgb: Int = 0,
    /** Next-line ARGB; 0 = base text / theme secondary. */
    val lyricsOnlyNextArgb: Int = 0,
    /** Multiplier on the layout's base lyric size. */
    val lyricsOnlyFontScale: Float = 1f,
    /** Bold current line. */
    val lyricsOnlyBold: Boolean = true,
    /** "start", "center" or "end" (Centered layout always centers). */
    val lyricsOnlyAlignment: String = "center",
    /** Line-spacing multiplier, 0.9..1.8. */
    val lyricsOnlyLineSpacing: Float = 1.15f,
    /** LyricsOnlyBackground id. */
    val lyricsOnlyBackground: String = LyricsOnlyBackground.Glass.id,
    /** Background ARGB; 0 = theme surface / Spotify charcoal. */
    val lyricsOnlyBackgroundArgb: Int = 0,
    /** 0 = fully opaque background, 1 = fully transparent. */
    val lyricsOnlyTransparency: Float = 0.15f,
    val lyricsOnlyCornerRadiusDp: Int = 26,
    val lyricsOnlyPaddingDp: Int = 16,
    /** Visible lines 1..5 (Minimal layout always shows one). */
    val lyricsOnlyLineCount: Int = 3
) {
    fun serialize(): String = listOf(
        "bg=${background.id}",
        "tr=${transparency.coerceIn(0f, 1f)}",
        "cr=${cornerRadiusDp.coerceIn(0, 48)}",
        "ts=${textScale.coerceIn(0.7f, 1.6f)}",
        "art=${if (showArtwork) 1 else 0}",
        "ctl=${if (showControls) 1 else 0}",
        "prg=${if (showProgress) 1 else 0}",
        "acc=$accentArgb",
        "lsur=${if (lyricsShowSurrounding) 1 else 0}",
        "lfont=${lyricsFontSp.coerceIn(12, 32)}",
        "lalign=$lyricsAlignment",
        "lart=${if (lyricsArtworkBackground) 1 else 0}",
        "cpre=$crystalPreset",
        "ctint=$crystalTintArgb",
        "chi=${crystalHighlight.coerceIn(0f, 1f)}",
        "cref=${crystalReflection.coerceIn(0f, 1f)}",
        "ceg=${crystalEdgeGlow.coerceIn(0f, 1f)}",
        "cart=${if (crystalArtworkAccent) 1 else 0}",
        "cred=${if (crystalReduceAnimations) 1 else 0}",
        "pl=$playlistId",
        "style=$stylePreset",
        "lolayout=${LyricsOnlyLayout.fromId(lyricsOnlyLayout).id}",
        "lotext=$lyricsOnlyTextArgb",
        "loactive=$lyricsOnlyActiveArgb",
        "loprev=$lyricsOnlyPreviousArgb",
        "lonext=$lyricsOnlyNextArgb",
        "lofont=${lyricsOnlyFontScale.coerceIn(0.7f, 1.8f)}",
        "lobold=${if (lyricsOnlyBold) 1 else 0}",
        "loalign=${if (lyricsOnlyAlignment in setOf("start", "end")) lyricsOnlyAlignment else "center"}",
        "lospacing=${lyricsOnlyLineSpacing.coerceIn(0.9f, 1.8f)}",
        "lobg=${LyricsOnlyBackground.fromId(lyricsOnlyBackground).id}",
        "lobgargb=$lyricsOnlyBackgroundArgb",
        "lotr=${lyricsOnlyTransparency.coerceIn(0f, 1f)}",
        "locr=${lyricsOnlyCornerRadiusDp.coerceIn(0, 48)}",
        "lopad=${lyricsOnlyPaddingDp.coerceIn(0, 40)}",
        "lolines=${lyricsOnlyLineCount.coerceIn(1, 5)}"
    ).joinToString(";")

    companion object {
        fun parse(raw: String?): WidgetConfig {
            if (raw.isNullOrBlank()) return WidgetConfig()
            val map = raw.split(";").mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) null else part.substring(0, idx) to part.substring(idx + 1)
            }.toMap()
            val defaults = WidgetConfig()
            return WidgetConfig(
                background = WidgetBackground.fromId(map["bg"]),
                transparency = map["tr"]?.toFloatOrNull()?.coerceIn(0f, 1f)
                    ?: defaults.transparency,
                cornerRadiusDp = map["cr"]?.toIntOrNull()?.coerceIn(0, 48)
                    ?: defaults.cornerRadiusDp,
                textScale = map["ts"]?.toFloatOrNull()?.coerceIn(0.7f, 1.6f)
                    ?: defaults.textScale,
                showArtwork = map["art"]?.let { it == "1" } ?: defaults.showArtwork,
                showControls = map["ctl"]?.let { it == "1" } ?: defaults.showControls,
                showProgress = map["prg"]?.let { it == "1" } ?: defaults.showProgress,
                accentArgb = map["acc"]?.toIntOrNull() ?: 0,
                lyricsShowSurrounding = map["lsur"]?.let { it == "1" }
                    ?: defaults.lyricsShowSurrounding,
                lyricsFontSp = map["lfont"]?.toIntOrNull()?.coerceIn(12, 32)
                    ?: defaults.lyricsFontSp,
                lyricsAlignment = if (map["lalign"] == "start") "start" else "center",
                lyricsArtworkBackground = map["lart"]?.let { it == "1" }
                    ?: defaults.lyricsArtworkBackground,
                crystalPreset = CrystalPreset.fromId(map["cpre"]).id,
                crystalTintArgb = map["ctint"]?.toIntOrNull() ?: 0,
                crystalHighlight = map["chi"]?.toFloatOrNull()?.coerceIn(0f, 1f)
                    ?: defaults.crystalHighlight,
                crystalReflection = map["cref"]?.toFloatOrNull()?.coerceIn(0f, 1f)
                    ?: defaults.crystalReflection,
                crystalEdgeGlow = map["ceg"]?.toFloatOrNull()?.coerceIn(0f, 1f)
                    ?: defaults.crystalEdgeGlow,
                crystalArtworkAccent = map["cart"]?.let { it == "1" }
                    ?: defaults.crystalArtworkAccent,
                crystalReduceAnimations = map["cred"]?.let { it == "1" }
                    ?: defaults.crystalReduceAnimations,
                playlistId = map["pl"]?.toLongOrNull() ?: 0L,
                stylePreset = if (map["style"] == "spotify") "spotify" else "default",
                lyricsOnlyLayout = LyricsOnlyLayout.fromId(map["lolayout"]).id,
                lyricsOnlyTextArgb = map["lotext"]?.toIntOrNull() ?: 0,
                lyricsOnlyActiveArgb = map["loactive"]?.toIntOrNull() ?: 0,
                lyricsOnlyPreviousArgb = map["loprev"]?.toIntOrNull() ?: 0,
                lyricsOnlyNextArgb = map["lonext"]?.toIntOrNull() ?: 0,
                lyricsOnlyFontScale = map["lofont"]?.toFloatOrNull()
                    ?.coerceIn(0.7f, 1.8f) ?: defaults.lyricsOnlyFontScale,
                lyricsOnlyBold = map["lobold"]?.let { it == "1" }
                    ?: defaults.lyricsOnlyBold,
                lyricsOnlyAlignment =
                    map["loalign"]?.takeIf { it in setOf("start", "center", "end") }
                        ?: defaults.lyricsOnlyAlignment,
                lyricsOnlyLineSpacing = map["lospacing"]?.toFloatOrNull()
                    ?.coerceIn(0.9f, 1.8f) ?: defaults.lyricsOnlyLineSpacing,
                lyricsOnlyBackground = LyricsOnlyBackground.fromId(map["lobg"]).id,
                lyricsOnlyBackgroundArgb = map["lobgargb"]?.toIntOrNull() ?: 0,
                lyricsOnlyTransparency = map["lotr"]?.toFloatOrNull()
                    ?.coerceIn(0f, 1f) ?: defaults.lyricsOnlyTransparency,
                lyricsOnlyCornerRadiusDp = map["locr"]?.toIntOrNull()
                    ?.coerceIn(0, 48) ?: defaults.lyricsOnlyCornerRadiusDp,
                lyricsOnlyPaddingDp = map["lopad"]?.toIntOrNull()
                    ?.coerceIn(0, 40) ?: defaults.lyricsOnlyPaddingDp,
                lyricsOnlyLineCount = map["lolines"]?.toIntOrNull()
                    ?.coerceIn(1, 5) ?: defaults.lyricsOnlyLineCount
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Palette derivation
// ---------------------------------------------------------------------------

/** Theme colors handed to the widget palette deriver as ARGB ints. */
data class WidgetThemeColors(
    val background: Int,
    val surface: Int,
    val surfaceVariant: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val accent: Int,
    val onAccent: Int,
    val glassTint: Int,
    val isDark: Boolean,
    val monochrome: Boolean
)

data class WidgetPalette(
    /** Background gradient stops, top to bottom (original glass falloff). */
    val backgroundTop: Int,
    val backgroundBottom: Int,
    val borderTop: Int,
    val borderBottom: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val accent: Int,
    val onAccent: Int,
    val buttonBackground: Int,
    val buttonIcon: Int,
    val progressTrack: Int,
    val progressFill: Int
)

fun argbAlpha(color: Int): Int = (color ushr 24) and 0xFF
fun argbRed(color: Int): Int = (color ushr 16) and 0xFF
fun argbGreen(color: Int): Int = (color ushr 8) and 0xFF
fun argbBlue(color: Int): Int = color and 0xFF
fun argbOf(a: Int, r: Int, g: Int, b: Int): Int =
    ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

fun withAlpha(color: Int, alpha: Int): Int =
    argbOf(alpha.coerceIn(0, 255), argbRed(color), argbGreen(color), argbBlue(color))

/** Blend [fg] over [bg] by [fraction] of fg (0 = bg, 1 = fg). */
fun blendArgb(bg: Int, fg: Int, fraction: Float): Int {
    val f = fraction.coerceIn(0f, 1f)
    fun channel(b: Int, g: Int) = (b + (g - b) * f).roundToInt().coerceIn(0, 255)
    return argbOf(
        channel(argbAlpha(bg), argbAlpha(fg)),
        channel(argbRed(bg), argbRed(fg)),
        channel(argbGreen(bg), argbGreen(fg)),
        channel(argbBlue(bg), argbBlue(fg))
    )
}

/** Desaturate to neutral gray, preserving alpha. R == G == B afterwards. */
fun grayscaleArgb(color: Int): Int {
    val y = (0.299f * argbRed(color) + 0.587f * argbGreen(color) +
        0.114f * argbBlue(color)).roundToInt().coerceIn(0, 255)
    return argbOf(argbAlpha(color), y, y, y)
}

fun isGrayscaleArgb(color: Int): Boolean =
    argbRed(color) == argbGreen(color) && argbGreen(color) == argbBlue(color)

/**
 * Derive widget colors from the current ICE theme + per-widget config,
 * reproducing the original glass tokens: translucent surface fill with a
 * vertical light falloff and a reflective top border. Under the BLACK &
 * WHITE theme every derived color is forced to neutral grayscale,
 * including any artwork tint or accent override.
 *
 * @param artworkColor dominant artwork color (ARGB) or 0 when unknown.
 */
fun deriveWidgetPalette(
    theme: WidgetThemeColors,
    config: WidgetConfig,
    artworkColor: Int = 0
): WidgetPalette {
    val mono = theme.monochrome
    fun fix(color: Int): Int = if (mono) grayscaleArgb(color) else color

    val accent = fix(
        when {
            mono -> theme.accent
            config.accentArgb != 0 -> config.accentArgb
            else -> theme.accent
        }
    )
    val onAccent = fix(
        if (config.accentArgb != 0 && !mono) {
            val lum = (0.299f * argbRed(accent) + 0.587f * argbGreen(accent) +
                0.114f * argbBlue(accent)) / 255f
            if (lum > 0.55f) 0xFF0B141C.toInt() else 0xFFFFFFFF.toInt()
        } else theme.onAccent
    )

    val opacity = (1f - config.transparency.coerceIn(0f, 1f))
    val baseAlpha = (opacity * 255f).roundToInt()
    val tintSource = when {
        config.background == WidgetBackground.ArtworkTint && artworkColor != 0 ->
            fix(artworkColor)
        else -> fix(theme.glassTint)
    }
    val (top, bottom) = when (config.background) {
        WidgetBackground.Transparent -> 0x00000000 to 0x00000000
        WidgetBackground.Solid -> {
            val solid = withAlpha(fix(theme.surface), baseAlpha)
            solid to solid
        }
        WidgetBackground.ArtworkTint -> {
            val mixedTop = blendArgb(fix(theme.surface), tintSource, 0.45f)
            val mixedBottom = blendArgb(fix(theme.background), tintSource, 0.30f)
            withAlpha(mixedTop, (baseAlpha * 0.92f).roundToInt()) to
                withAlpha(mixedBottom, baseAlpha)
        }
        WidgetBackground.Glass -> {
            // Original glass: surface-derived translucent fill, lighter at
            // the top where light catches it, deeper toward the bottom.
            val glassTop = blendArgb(fix(theme.surface), fix(theme.textPrimary), 0.10f)
            val glassBottom = blendArgb(fix(theme.background), fix(theme.surface), 0.55f)
            withAlpha(glassTop, (baseAlpha * 0.88f).roundToInt()) to
                withAlpha(glassBottom, baseAlpha)
        }
    }
    val borderAlpha = if (config.background == WidgetBackground.Transparent) 0
        else (opacity * if (theme.isDark) 90 else 150).roundToInt()
    val borderTop = withAlpha(
        if (theme.isDark) 0xFFFFFFFF.toInt() else 0xFFFFFFFF.toInt(), borderAlpha
    )
    val borderBottom = withAlpha(
        0xFF000000.toInt(),
        if (config.background == WidgetBackground.Transparent) 0
        else (opacity * if (theme.isDark) 110 else 40).roundToInt()
    )
    val buttonBackground = withAlpha(
        blendArgb(fix(theme.surfaceVariant), fix(theme.textPrimary), 0.06f),
        (opacity * 235f).roundToInt().coerceAtLeast(120)
    )
    if (config.stylePreset == "spotify" && !mono) {
        // Spotify-inspired preset: charcoal solid surface, vivid green
        // accent, white/gray type. Solid colors, minimal gradient.
        val charcoal = withAlpha(0xFF181818.toInt(), baseAlpha)
        val charcoalDeep = withAlpha(0xFF121212.toInt(), baseAlpha)
        return WidgetPalette(
            backgroundTop = charcoal,
            backgroundBottom = charcoalDeep,
            borderTop = withAlpha(0xFFFFFFFF.toInt(), 36),
            borderBottom = withAlpha(0xFF000000.toInt(), 90),
            textPrimary = 0xFFFFFFFF.toInt(),
            textSecondary = 0xFFB3B3B3.toInt(),
            accent = SPOTIFY_GREEN_ARGB,
            onAccent = 0xFF000000.toInt(),
            buttonBackground = withAlpha(0xFF2A2A2A.toInt(), (opacity * 235f).roundToInt().coerceAtLeast(120)),
            buttonIcon = 0xFFFFFFFF.toInt(),
            progressTrack = withAlpha(0xFFFFFFFF.toInt(), 56),
            progressFill = SPOTIFY_GREEN_ARGB
        )
    }
    return WidgetPalette(
        backgroundTop = fix(top),
        backgroundBottom = fix(bottom),
        borderTop = fix(borderTop),
        borderBottom = fix(borderBottom),
        textPrimary = fix(theme.textPrimary),
        textSecondary = fix(theme.textSecondary),
        accent = accent,
        onAccent = onAccent,
        buttonBackground = fix(buttonBackground),
        buttonIcon = fix(theme.textPrimary),
        progressTrack = withAlpha(fix(theme.textPrimary), 56),
        progressFill = accent
    )
}

// ---------------------------------------------------------------------------
// Progress / timestamps
// ---------------------------------------------------------------------------

fun formatWidgetTime(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

/** 0..1 playback fraction; 0 when duration is unknown. */
fun progressFraction(positionMs: Long, durationMs: Long): Float =
    if (durationMs <= 0L) 0f
    else (positionMs.coerceIn(0L, durationMs).toFloat() / durationMs.toFloat())

/** Coarse progress bucket so widget updates only fire on visible change. */
fun progressBucket(positionMs: Long, durationMs: Long, buckets: Int = 100): Int =
    (progressFraction(positionMs, durationMs) * buckets).roundToInt()

// ---------------------------------------------------------------------------
// Progress waveform (honest, deterministic — not a live spectrum)
// ---------------------------------------------------------------------------

/**
 * Deterministic pseudo-waveform for a track, seeded by its identity so the
 * same song always renders the same shape. This is a progress
 * representation only; ICE does not claim real-time spectrum analysis.
 * Values are bar heights in 0.12..1.
 */
fun waveformBars(seed: Long, count: Int = 48): FloatArray {
    val bars = FloatArray(count.coerceAtLeast(1))
    var state = seed xor 0x5DEECE66DL
    fun next(): Float {
        // SplitMix64-style step for stable cross-process determinism.
        state += 0x9E3779B97F4A7C15uL.toLong()
        var z = state
        z = (z xor (z ushr 30)) * 0xBF58476D1CE4E5B9uL.toLong()
        z = (z xor (z ushr 27)) * 0x94D049BB133111EBuL.toLong()
        z = z xor (z ushr 31)
        return ((z ushr 40) and 0xFFFFFF).toFloat() / 0x1000000.toFloat()
    }
    var level = 0.45f
    for (i in bars.indices) {
        val target = 0.25f + next() * 0.75f
        level += (target - level) * 0.45f
        val envelope = 0.75f + 0.25f * sin(i.toFloat() / bars.size * Math.PI).toFloat()
        bars[i] = (level * envelope).coerceIn(0.12f, 1f)
    }
    return bars
}

/** How many waveform bars fall inside the played portion. */
fun playedBarCount(barCount: Int, positionMs: Long, durationMs: Long): Int =
    (progressFraction(positionMs, durationMs) * barCount).roundToInt()
        .coerceIn(0, barCount)

// ---------------------------------------------------------------------------
// Playlist collage
// ---------------------------------------------------------------------------

/**
 * Choose up to four distinct covers for a playlist collage, preferring
 * distinct albums so the collage does not repeat the same artwork.
 * Input is (songId, albumKey) pairs in playlist order.
 */
fun collageSongIds(songs: List<Pair<Long, String>>, max: Int = 4): List<Long> {
    if (songs.isEmpty() || max <= 0) return emptyList()
    val chosen = mutableListOf<Long>()
    val seenAlbums = mutableSetOf<String>()
    for ((id, album) in songs) {
        if (chosen.size >= max) break
        val key = album.trim().lowercase()
        if (key.isNotEmpty() && !seenAlbums.add(key)) continue
        if (id !in chosen) chosen += id
    }
    if (chosen.size < max) {
        for ((id, _) in songs) {
            if (chosen.size >= max) break
            if (id !in chosen) chosen += id
        }
    }
    // A 2- or 3-cover collage looks unbalanced; the renderer handles 1, 2
    // and 4 gracefully, so only trim the awkward 3 case when more exist.
    return chosen
}

// ---------------------------------------------------------------------------
// Lyrics window
// ---------------------------------------------------------------------------

data class LyricsWindow(
    val previous: String?,
    val current: String?,
    val next: String?,
    /** Index of the current line, -1 before the first line / no lyrics. */
    val index: Int
)

/**
 * Previous/current/next synced lyric lines for a playback position.
 * Returns an all-null window when there are no timed lines, so the widget
 * can show its fallback instead of simulating lyrics.
 */
fun lyricsWindow(
    lines: List<LyricLine>,
    positionMs: Long,
    offsetMs: Long = 0L
): LyricsWindow {
    val timed = lines.filter { it.timeMs != null }
    if (timed.isEmpty()) return LyricsWindow(null, null, null, -1)
    val index = activeLyricIndex(timed, positionMs, offsetMs)
    fun textAt(i: Int): String? =
        timed.getOrNull(i)?.text?.takeIf { it.isNotBlank() }
    return when {
        index < 0 -> LyricsWindow(null, null, textAt(0), -1)
        else -> LyricsWindow(
            previous = textAt(index - 1),
            current = textAt(index),
            next = textAt(index + 1),
            index = index
        )
    }
}

/** True when two positions fall on the same lyric line (update gate). */
fun sameLyricLine(
    lines: List<LyricLine>,
    firstMs: Long,
    secondMs: Long,
    offsetMs: Long = 0L
): Boolean {
    val timed = lines.filter { it.timeMs != null }
    if (timed.isEmpty()) return true
    return activeLyricIndex(timed, firstMs, offsetMs) ==
        activeLyricIndex(timed, secondMs, offsetMs)
}

/** Stable seed for a track identity (waveform + generated artwork). */
fun trackSeed(songId: Long, title: String, artist: String): Long {
    var hash = songId * 31L + 17L
    for (ch in title) hash = hash * 31L + ch.code
    for (ch in artist) hash = hash * 31L + ch.code
    return abs(hash)
}

// ---------------------------------------------------------------------------
// Lyrics-only widget (v2.10): line selection, sizing and colors. Pure so
// the RemoteViews renderer, the Compose preview and unit tests all agree.
// ---------------------------------------------------------------------------

enum class LyricsOnlyRole { Previous, Current, Next }

/** One visible line; [offset] is relative to the active line (-2..+2). */
data class LyricsOnlyLine(
    val text: String,
    val role: LyricsOnlyRole,
    val offset: Int
)

data class LyricsOnlySelection(
    val lines: List<LyricsOnlyLine>,
    /** Index of the active timed line, -1 before the first / no lyrics. */
    val index: Int,
    /** True when timed lyrics exist for the track at all. */
    val hasLyrics: Boolean,
    /** How many line slots the layout reserves (keeps the current line
     *  vertically stable at track start/end). */
    val slotCount: Int
)

/** Lines actually shown: Minimal is always one, others honor 1..5. */
fun lyricsOnlySlotCount(config: WidgetConfig): Int =
    if (LyricsOnlyLayout.fromId(config.lyricsOnlyLayout) == LyricsOnlyLayout.Minimal) 1
    else config.lyricsOnlyLineCount.coerceIn(1, 5)

/**
 * Select the visible lyric lines for a position. Blank side lines
 * (instrumental breaks) are omitted; a blank active line renders as "♪"
 * so the widget never looks broken mid-song. Before the first line the
 * upcoming lines are shown in the Next role. No timed lyrics yields an
 * empty selection — the renderer shows its fallback, never fake sync.
 */
fun lyricsOnlySelection(
    lines: List<LyricLine>,
    positionMs: Long,
    offsetMs: Long,
    config: WidgetConfig
): LyricsOnlySelection {
    val slotCount = lyricsOnlySlotCount(config)
    val timed = lines.filter { it.timeMs != null }
    if (timed.isEmpty()) {
        return LyricsOnlySelection(emptyList(), index = -1, hasLyrics = false, slotCount)
    }
    val index = activeLyricIndex(timed, positionMs, offsetMs)
    val before = (slotCount - 1) / 2
    val after = slotCount - 1 - before
    val visible = mutableListOf<LyricsOnlyLine>()
    // Offsets are relative to the active line; before the first line the
    // "active" position is virtual index -1, so upcoming lines keep
    // positive offsets and land in their usual slots.
    for (offset in -before..after) {
        val lineIndex = index + offset
        val text = timed.getOrNull(lineIndex)?.text?.trim().orEmpty()
        when {
            offset == 0 && index >= 0 -> visible += LyricsOnlyLine(
                text = text.ifBlank { "♪" },
                role = LyricsOnlyRole.Current,
                offset = 0
            )
            text.isBlank() -> Unit // omit blank side lines
            else -> visible += LyricsOnlyLine(
                text = text,
                role = if (offset < 0) LyricsOnlyRole.Previous else LyricsOnlyRole.Next,
                offset = offset
            )
        }
    }
    return LyricsOnlySelection(visible, index, hasLyrics = true, slotCount)
}

/** Current-line size in sp for a layout + user font scale. */
fun lyricsOnlyCurrentFontSp(config: WidgetConfig): Float {
    val base = when (LyricsOnlyLayout.fromId(config.lyricsOnlyLayout)) {
        LyricsOnlyLayout.Minimal -> 20f
        LyricsOnlyLayout.Focus -> 19f
        LyricsOnlyLayout.Centered -> 22f
        LyricsOnlyLayout.Large -> 30f
    }
    return base * config.lyricsOnlyFontScale.coerceIn(0.7f, 1.8f)
}

/** Side-line size: Focus/Large dim by size, Centered stays near-equal. */
fun lyricsOnlySideFontSp(config: WidgetConfig): Float {
    val ratio = when (LyricsOnlyLayout.fromId(config.lyricsOnlyLayout)) {
        LyricsOnlyLayout.Centered -> 0.88f
        LyricsOnlyLayout.Minimal -> 1f
        else -> 0.72f
    }
    return (lyricsOnlyCurrentFontSp(config) * ratio).coerceAtLeast(11f)
}

/** Effective alignment: the Centered layout always centers. */
fun lyricsOnlyAlignment(config: WidgetConfig): String =
    if (LyricsOnlyLayout.fromId(config.lyricsOnlyLayout) == LyricsOnlyLayout.Centered) {
        "center"
    } else {
        config.lyricsOnlyAlignment.takeIf { it in setOf("start", "center", "end") }
            ?: "center"
    }

/**
 * Dedupe key for one lyrics-only widget state. Play/pause is deliberately
 * excluded: nothing on this widget shows playback state, so pause/resume
 * on the same line must not trigger a RemoteViews push.
 */
fun lyricsOnlyStateKey(
    songId: Long,
    selection: LyricsOnlySelection,
    config: WidgetConfig
): String = buildString {
    append(songId).append('|').append(selection.index).append('|')
        .append(selection.hasLyrics).append('|').append(selection.slotCount)
    for (line in selection.lines) {
        append('|').append(line.offset).append(':').append(line.text)
    }
    append('|').append(config.serialize())
}

/** Last shown lyrics-only lines, persisted so a reboot / process death
 *  restores the line immediately instead of flashing the fallback while
 *  lyrics reload. Only honored when [songId] still matches. */
data class LyricsOnlySnapshot(
    val songId: Long = -1L,
    val previous: String? = null,
    val current: String? = null,
    val next: String? = null,
    val index: Int = -1
) {
    fun toSelection(config: WidgetConfig): LyricsOnlySelection {
        val slotCount = lyricsOnlySlotCount(config)
        val lines = mutableListOf<LyricsOnlyLine>()
        if (slotCount >= 3) {
            previous?.takeIf { it.isNotBlank() }?.let {
                lines += LyricsOnlyLine(it, LyricsOnlyRole.Previous, -1)
            }
        }
        current?.takeIf { it.isNotBlank() }?.let {
            lines += LyricsOnlyLine(it, LyricsOnlyRole.Current, 0)
        }
        if (slotCount >= 2) {
            next?.takeIf { it.isNotBlank() }?.let {
                lines += LyricsOnlyLine(it, LyricsOnlyRole.Next, 1)
            }
        }
        return LyricsOnlySelection(
            lines = if (slotCount == 1) lines.filter { it.offset == 0 } else lines,
            index = index,
            hasLyrics = current != null || previous != null || next != null,
            slotCount = slotCount
        )
    }

    companion object {
        fun fromSelection(songId: Long, selection: LyricsOnlySelection): LyricsOnlySnapshot =
            LyricsOnlySnapshot(
                songId = songId,
                previous = selection.lines.firstOrNull { it.offset == -1 }?.text,
                current = selection.lines.firstOrNull { it.offset == 0 }?.text,
                next = selection.lines.firstOrNull { it.offset == 1 }?.text,
                index = selection.index
            )
    }
}

data class LyricsOnlyColors(
    val backgroundTop: Int,
    val backgroundBottom: Int,
    val borderTop: Int,
    val borderBottom: Int,
    val text: Int,
    val active: Int,
    val previous: Int,
    val next: Int
)

/**
 * Resolve lyrics-only colors. 0-valued config colors follow the theme
 * (active falls back to [lyricActiveArgb], the resolved lyric-style
 * color, so Spotify Green carries over by default). The Spotify style
 * preset gives charcoal + green; BLACK & WHITE forces every color to
 * strict grayscale, custom colors included. No shadows anywhere.
 */
fun deriveLyricsOnlyColors(
    theme: WidgetThemeColors,
    config: WidgetConfig,
    lyricActiveArgb: Int = 0
): LyricsOnlyColors {
    val mono = theme.monochrome
    fun fix(color: Int): Int = if (mono) grayscaleArgb(color) else color
    val spotify = config.stylePreset == "spotify" && !mono

    val text = fix(
        when {
            config.lyricsOnlyTextArgb != 0 -> config.lyricsOnlyTextArgb
            spotify -> 0xFFFFFFFF.toInt()
            else -> theme.textPrimary
        }
    )
    val active = fix(
        when {
            config.lyricsOnlyActiveArgb != 0 -> config.lyricsOnlyActiveArgb
            config.lyricsOnlyTextArgb != 0 -> config.lyricsOnlyTextArgb
            spotify -> SPOTIFY_GREEN_ARGB
            lyricActiveArgb != 0 -> lyricActiveArgb
            else -> theme.accent
        }
    )
    val sideFallback = when {
        config.lyricsOnlyTextArgb != 0 -> config.lyricsOnlyTextArgb
        spotify -> 0xFFB3B3B3.toInt()
        else -> theme.textSecondary
    }
    val previous = fix(
        if (config.lyricsOnlyPreviousArgb != 0) config.lyricsOnlyPreviousArgb
        else sideFallback
    )
    val next = fix(
        if (config.lyricsOnlyNextArgb != 0) config.lyricsOnlyNextArgb else sideFallback
    )

    val opacity = 1f - config.lyricsOnlyTransparency.coerceIn(0f, 1f)
    val baseAlpha = (opacity * 255f).roundToInt()
    val bgBase = when {
        config.lyricsOnlyBackgroundArgb != 0 -> fix(config.lyricsOnlyBackgroundArgb)
        spotify -> 0xFF181818.toInt()
        else -> fix(theme.surface)
    }
    val mode = LyricsOnlyBackground.fromId(config.lyricsOnlyBackground)
    val (top, bottom) = when (mode) {
        LyricsOnlyBackground.Transparent -> 0x00000000 to 0x00000000
        LyricsOnlyBackground.Solid -> {
            val solid = withAlpha(bgBase, baseAlpha)
            solid to solid
        }
        LyricsOnlyBackground.Glass -> {
            // Original ICE glass falloff, tinted by the chosen base color.
            val glassTop = blendArgb(bgBase, fix(theme.textPrimary), 0.10f)
            val glassBottom = blendArgb(
                if (config.lyricsOnlyBackgroundArgb != 0 || spotify) bgBase
                else fix(theme.background),
                bgBase, 0.55f
            )
            withAlpha(glassTop, (baseAlpha * 0.88f).roundToInt()) to
                withAlpha(glassBottom, baseAlpha)
        }
    }
    val borderAlpha = if (mode == LyricsOnlyBackground.Transparent) 0
        else (opacity * if (theme.isDark) 90 else 150).roundToInt()
    return LyricsOnlyColors(
        backgroundTop = fix(top),
        backgroundBottom = fix(bottom),
        borderTop = fix(withAlpha(0xFFFFFFFF.toInt(), borderAlpha)),
        borderBottom = fix(
            withAlpha(
                0xFF000000.toInt(),
                if (mode == LyricsOnlyBackground.Transparent) 0
                else (opacity * if (theme.isDark) 110 else 40).roundToInt()
            )
        ),
        text = text,
        active = active,
        previous = previous,
        next = next
    )
}
