package com.pro.ice

import kotlin.math.max
import kotlin.math.min

/**
 * Pure layout math for the Cinematic / Immersive Now Playing layouts
 * (v2.10). No Compose/Android types: all values are dp as [Float], so the
 * fit guarantee is unit-testable on the JVM.
 *
 * The artwork is the only flexible element. Everything else is reserved
 * up front at its worst-case height:
 *  - header: 10dp top padding + max(48dp buttons, two caption lines)
 *  - metadata: two title lines (30sp line height) + 4dp + artist line,
 *    at least the 50dp favorite button
 *  - seek: the *actual* configured slider height (Slider Studio geometry
 *    ranges 44dp straight to 176dp spiral, plus spacing) + timer row
 *  - transport: 76dp primary button (all targets stay >= 48dp)
 *  - bottom actions: glass row padding + icon + label
 *  - Immersive only: vertical padding of the glass control panel
 *
 * Spacing gaps scale between [MIN_SPACING_SCALE] and [MAX_SPACING_SCALE]
 * of their design values. Gaps shrink first; only then does the artwork
 * shrink below its width-based size. If even minimum gaps plus minimum
 * artwork cannot fit (very short window, extreme font scale, tall slider
 * geometry on a short screen), [NowPlayingFit.needsScroll] is true and
 * the caller falls back to a scrolling column at minimum artwork size.
 * On normal phones (short 640dp through tall 915dp available height)
 * the total never exceeds the available height, so no scroll is needed.
 *
 * Short landscape windows (phone rotated, height < 620dp) switch to two
 * columns: artwork left, metadata/seek/transport/actions right, header
 * on top. A single column cannot fit those reserves in ~412dp.
 */
enum class FitLayout { Cinematic, Immersive }

data class NowPlayingFit(
    /** Artwork edge length to render. */
    val artworkDp: Float,
    /** Layout height the artwork block occupies. The ambient glow behind
     *  the artwork is 1.08x the artwork and drives the measured height. */
    val artworkFootprintDp: Float,
    val horizontalPaddingDp: Float,
    val afterHeaderDp: Float,
    val afterArtworkDp: Float,
    val metadataToSeekDp: Float,
    val seekToTransportDp: Float,
    /** Gap between transport (or the Immersive panel) and bottom actions. */
    val beforeActionsDp: Float,
    val bottomDp: Float,
    /** Gap between artwork and control column in landscape; 0 portrait. */
    val columnGapDp: Float,
    /** Total vertical padding inside the Immersive glass panel (0 Cinematic). */
    val panelVerticalPaddingDp: Float,
    val landscapeColumns: Boolean,
    /** True only when minimum artwork + minimum gaps still overflow. */
    val needsScroll: Boolean,
    /** Total content height; <= available height unless [needsScroll]. */
    val totalHeightDp: Float,
    /** Unused height the caller may distribute with flexible spacers. */
    val slackDp: Float,
    /** Fixed reserves (header+metadata+seek+transport+actions+panel). */
    val reservedHeightDp: Float,
    val spacingScale: Float
)

private const val MIN_SPACING_SCALE = 0.45f
private const val MAX_SPACING_SCALE = 1.35f
private const val MIN_ARTWORK_DP = 140f
private const val GLOW_FACTOR = 1.08f
private const val LANDSCAPE_MAX_HEIGHT_DP = 620f
/** Minimum width the transport row (50+58+76+58+50 + gaps) needs. */
private const val MIN_CONTROL_COLUMN_DP = 320f

fun computeNowPlayingFit(
    availableWidthDp: Float,
    availableHeightDp: Float,
    layout: FitLayout,
    fontScale: Float = 1f,
    /** Actual Slider Studio playback-slider height incl. spacing. */
    progressHeightDp: Float = 44f,
    /** True when the ambient glow is drawn behind the artwork. */
    hasAmbientGlow: Boolean = true,
    landscape: Boolean = availableWidthDp > availableHeightDp
): NowPlayingFit {
    val width = max(availableWidthDp, 1f)
    val height = max(availableHeightDp, 1f)
    val fs = fontScale.coerceIn(0.5f, 3f)
    val glow = if (hasAmbientGlow) GLOW_FACTOR else 1f
    val immersive = layout == FitLayout.Immersive
    val landscapeColumns = landscape && width > height && height < LANDSCAPE_MAX_HEIGHT_DP

    val horizontalPadding = if (immersive) 16f else 22f
    val panelPadding = when {
        !immersive -> 0f
        landscapeColumns -> 20f // tighter panel so phone landscape fits
        else -> 32f
    }

    // --- Fixed reserves (worst case, font-scale aware) ---
    val header = 10f + max(48f, 30f * fs)
    val metadata = max(50f, 82f * fs + 4f)
    val seek = max(progressHeightDp, 0f) + 17f * fs
    val transport = 76f
    // Action labels wrap to a second line at very large font scales.
    val actions = 60f + 16f * fs + if (fs > 1.45f) 16f * fs else 0f
    val reserved = header + metadata + seek + transport + actions + panelPadding

    // --- Design gaps ---
    val baseAfterHeader = if (immersive) 14f else 24f
    val baseAfterArtwork = if (immersive) 20f else 24f
    val baseMetadataToSeek = if (immersive) 10f else 14f
    val baseSeekToTransport = if (immersive) 8f else 12f
    val baseBeforeActions = if (immersive) 16f else 20f
    val baseBottom = 16f

    // --- Width-based artwork size (preserves each layout's look) ---
    val contentWidth = max(width - 2f * horizontalPadding, 1f)
    val maxArtwork = if (immersive) 420f else 360f
    val widthCap = if (immersive) {
        min(contentWidth, maxArtwork)
    } else {
        min(contentWidth - 20f, maxArtwork)
    }.coerceAtLeast(1f)
    val minArtwork = min(MIN_ARTWORK_DP, widthCap)

    if (landscapeColumns) {
        val afterHeader = 10f
        val bottom = 10f
        val columnGap = 20f
        val contentHeight = height - header - afterHeader - bottom
        val rightFixed = metadata + seek + transport + actions + panelPadding
        val rightBaseGaps = baseMetadataToSeek + baseSeekToTransport + baseBeforeActions
        val rightMinGaps = rightBaseGaps * MIN_SPACING_SCALE

        var needsScroll = false
        val scale: Float = when {
            rightFixed + rightBaseGaps <= contentHeight ->
                min(1.15f, (contentHeight - rightFixed) / rightBaseGaps)
            // Landscape gaps may squeeze slightly below the portrait
            // minimum (0.35x) before giving up: the right column has no
            // artwork to shrink, and 0.3dp must not force scrolling.
            rightFixed + rightBaseGaps * 0.35f <= contentHeight ->
                (contentHeight - rightFixed) / rightBaseGaps
            else -> {
                needsScroll = true
                MIN_SPACING_SCALE
            }
        }
        val artworkCapByWidth = widthCap.coerceAtMost(
            max(contentWidth - columnGap - MIN_CONTROL_COLUMN_DP, minArtwork)
        )
        val artwork = min(artworkCapByWidth, max(contentHeight, 0f) / glow)
            .coerceIn(minArtwork, maxArtwork)
        val footprint = artwork * glow
        val rightTotal = rightFixed + rightBaseGaps * scale
        val total = header + afterHeader + max(footprint, rightTotal) + bottom
        if (total > height) needsScroll = true
        return NowPlayingFit(
            artworkDp = artwork,
            artworkFootprintDp = footprint,
            horizontalPaddingDp = horizontalPadding,
            afterHeaderDp = afterHeader,
            afterArtworkDp = 0f,
            metadataToSeekDp = baseMetadataToSeek * scale,
            seekToTransportDp = baseSeekToTransport * scale,
            beforeActionsDp = baseBeforeActions * scale,
            bottomDp = bottom,
            columnGapDp = columnGap,
            panelVerticalPaddingDp = panelPadding,
            landscapeColumns = true,
            needsScroll = needsScroll,
            totalHeightDp = total,
            slackDp = max(height - total, 0f),
            reservedHeightDp = reserved,
            spacingScale = scale
        )
    }

    // --- Portrait (or tall landscape): single column ---
    val baseGaps = baseAfterHeader + baseAfterArtwork + baseMetadataToSeek +
        baseSeekToTransport + baseBeforeActions + baseBottom
    val minGaps = baseGaps * MIN_SPACING_SCALE
    val preferredFootprint = widthCap * glow

    var needsScroll = false
    val artwork: Float
    val scale: Float
    when {
        reserved + preferredFootprint + baseGaps <= height -> {
            artwork = widthCap
            scale = min(
                MAX_SPACING_SCALE,
                (height - reserved - preferredFootprint) / baseGaps
            )
        }
        reserved + preferredFootprint + minGaps <= height -> {
            artwork = widthCap
            scale = (height - reserved - preferredFootprint) / baseGaps
        }
        else -> {
            scale = MIN_SPACING_SCALE
            val fitting = (height - reserved - minGaps) / glow
            if (fitting < minArtwork) {
                artwork = minArtwork
                needsScroll = true
            } else {
                artwork = fitting
            }
        }
    }
    val footprint = artwork * glow
    val total = reserved + footprint + baseGaps * scale
    return NowPlayingFit(
        artworkDp = artwork,
        artworkFootprintDp = footprint,
        horizontalPaddingDp = horizontalPadding,
        afterHeaderDp = baseAfterHeader * scale,
        afterArtworkDp = baseAfterArtwork * scale,
        metadataToSeekDp = baseMetadataToSeek * scale,
        seekToTransportDp = baseSeekToTransport * scale,
        beforeActionsDp = baseBeforeActions * scale,
        bottomDp = baseBottom * scale,
        columnGapDp = 0f,
        panelVerticalPaddingDp = panelPadding,
        landscapeColumns = false,
        needsScroll = needsScroll,
        totalHeightDp = total,
        slackDp = max(height - total, 0f),
        reservedHeightDp = reserved,
        spacingScale = scale
    )
}

/**
 * Which track supplies a playlist header's artwork/gradient: the
 * currently playing track when it is in the playlist, otherwise the
 * first track known to resolve artwork, otherwise the first track
 * (whose artwork still resolves through the manual > retrieved >
 * global > transparent priority when rendered). -1 for an empty list.
 */
fun playlistHeroIndex(
    songIds: List<Long>,
    currentSongId: Long?,
    artworkReadyIds: Set<Long>
): Int {
    if (songIds.isEmpty()) return -1
    if (currentSongId != null) {
        val current = songIds.indexOf(currentSongId)
        if (current >= 0) return current
    }
    val ready = songIds.indexOfFirst { it in artworkReadyIds }
    return if (ready >= 0) ready else 0
}
