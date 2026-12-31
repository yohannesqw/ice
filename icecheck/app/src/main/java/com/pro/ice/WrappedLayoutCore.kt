package com.pro.ice

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Pure sizing for ICE Wrapped cards and screen chrome (v2.10).
 *
 * No Android or Compose dependencies: every value is a plain Float in dp
 * (sizes/gaps) or sp (font sizes), so the fit guarantees can be unit
 * tested on the JVM. [WrappedCardView] renders exactly the numbers this
 * file computes, and [estimateWrappedCardHeightDp] mirrors that
 * composition line for line, which is what lets the card fit completely
 * with no internal scrolling at any pager size.
 *
 * Design reference size is a 360x450dp card (aspect 0.8, exported at
 * 1080x1350px). Smaller cards scale typography, artwork, chart and list
 * rows down together; sparse hero cards scale up a little to fill tall
 * cards instead of floating in empty space.
 */

/** Card width / height. Matches the 1080x1350 export bitmap. */
const val WRAPPED_CARD_ASPECT: Float = 0.8f

/** Export design size in dp; rendered at density 3.0 -> 1080x1350px. */
const val WRAPPED_EXPORT_WIDTH_DP: Float = 360f
const val WRAPPED_EXPORT_HEIGHT_DP: Float = 450f
const val WRAPPED_EXPORT_DENSITY: Float = 3f

/** What a card contains, in layout terms only (no statistics logic). */
data class WrappedCardContent(
    val hasArtwork: Boolean,
    /** Ranked rows shown under the header; 0 or 1 means hero layout. */
    val rankCount: Int = 0,
    val hasChart: Boolean = false,
    /** Two-column stat cells. Body text below them is counted via
     *  [bodyChars] only when the card actually renders it there. */
    val statCount: Int = 0,
    val headlineChars: Int = 0,
    val bodyChars: Int = 0,
    /** Explicit newline-separated body lines (summary card). */
    val bodyExplicitLines: Int = 1
) {
    val ranked: Boolean get() = rankCount > 1
}

/** Fully resolved card metrics for one available size. */
data class WrappedCardLayout(
    val scale: Float,
    val ranked: Boolean,
    val paddingDp: Float,
    val cornerDp: Float,
    val eyebrowSp: Float,
    val kickerSp: Float,
    val artworkDp: Float,
    val artworkCornerDp: Float,
    val headlineSp: Float,
    val headlineMaxLines: Int,
    val bodySp: Float,
    val bodyMaxLines: Int,
    val gapAfterEyebrowDp: Float,
    val gapAfterKickerDp: Float,
    val gapAfterArtworkDp: Float,
    val gapAfterHeadlineDp: Float,
    val gapBeforeListDp: Float,
    val rankRowDp: Float,
    val rankNameSp: Float,
    val rankSubtitleSp: Float,
    val rankPlaysSp: Float,
    val showRankSubtitle: Boolean,
    val chartHeightDp: Float,
    val statCellDp: Float,
    val statValueSp: Float,
    val statLabelSp: Float,
    val statGapDp: Float
) {
    val headlineLineHeightSp: Float get() = headlineSp * 1.16f
    val bodyLineHeightSp: Float get() = bodySp * 1.38f
}

/**
 * Consistent card size for a pager page: always [WRAPPED_CARD_ASPECT],
 * as large as the page allows. Every page gets the same size, and the
 * export renders the same aspect at high resolution.
 */
fun wrappedCardSizeDp(availableWidthDp: Float, availableHeightDp: Float): Pair<Float, Float> {
    val w = max(availableWidthDp, 1f)
    val h = max(availableHeightDp, 1f)
    val width = min(w, h * WRAPPED_CARD_ASPECT)
    return width to width / WRAPPED_CARD_ASPECT
}

/** Long headlines step down in size before they ever need to ellipsize. */
fun wrappedHeadlineLengthFactor(chars: Int): Float = when {
    chars <= 16 -> 1f
    chars <= 28 -> 0.9f
    chars <= 45 -> 0.8f
    chars <= 70 -> 0.72f
    else -> 0.65f
}

private fun linesFor(chars: Int, textWidthDp: Float, fontSp: Float, fontScale: Float, charWidthFactor: Float): Int {
    if (chars <= 0) return 0
    val charWidth = max(fontSp * fontScale * charWidthFactor, 1f)
    val charsPerLine = max(textWidthDp / charWidth, 4f)
    return max(1, ceil(chars / charsPerLine).toInt())
}

private fun layoutAtScale(
    scale: Float,
    widthDp: Float,
    content: WrappedCardContent,
    squeeze: Boolean
): WrappedCardLayout {
    val ranked = content.ranked
    val headlineBase = if (ranked) 25f else 34f
    val showSubtitle = ranked && !squeeze && scale >= 0.72f
    val artwork = when {
        !content.hasArtwork -> 0f
        ranked -> min(68f * scale, widthDp * 0.22f)
        else -> min(150f * scale, widthDp * 0.52f)
    } * if (squeeze) 0.65f else 1f
    return WrappedCardLayout(
        scale = scale,
        ranked = ranked,
        paddingDp = if (squeeze) max(10f, 20f * scale) else max(14f, 24f * scale),
        cornerDp = 30f * scale.coerceIn(0.7f, 1.1f),
        eyebrowSp = max(9f, 11f * scale),
        kickerSp = max(10f, 12.5f * scale),
        artworkDp = artwork,
        artworkCornerDp = if (ranked) 14f * scale else 24f * scale,
        headlineSp = max(15f, headlineBase * scale * wrappedHeadlineLengthFactor(content.headlineChars)),
        headlineMaxLines = if (ranked) 2 else 3,
        bodySp = max(11f, 14f * scale),
        // Provisional; wrappedCardLayout replaces this with the exact
        // number of lines the body needs at the chosen scale.
        bodyMaxLines = 8,
        gapAfterEyebrowDp = 8f * scale,
        gapAfterKickerDp = (if (ranked) 4f else 14f) * scale,
        gapAfterArtworkDp = (if (ranked) 12f else 18f) * scale,
        gapAfterHeadlineDp = (if (ranked) 5f else 12f) * scale,
        gapBeforeListDp = (if (ranked) 14f else 18f) * scale,
        rankRowDp = if (showSubtitle) max(32f, 42f * scale) else max(26f, 32f * scale),
        rankNameSp = max(12f, 14.5f * scale),
        rankSubtitleSp = max(10f, 11.5f * scale),
        rankPlaysSp = max(10f, 11.5f * scale),
        showRankSubtitle = showSubtitle,
        chartHeightDp = if (squeeze) 46f else (110f * scale).coerceIn(48f, 118f),
        statCellDp = if (squeeze) max(38f, 50f * scale) else max(46f, 60f * scale),
        statValueSp = max(16f, 20f * scale),
        statLabelSp = max(10f, 11f * scale),
        statGapDp = 10f * scale
    )
}

/** Body lines the content actually needs at this layout (before capping). */
fun wrappedBodyLinesNeeded(
    layout: WrappedCardLayout,
    content: WrappedCardContent,
    widthDp: Float,
    fontScale: Float = 1f
): Int {
    if (content.bodyChars <= 0) return 0
    val textWidth = headerTextWidthDp(layout, content, widthDp)
    val wrapped = linesFor(content.bodyChars, textWidth, layout.bodySp, fontScale, 0.52f)
    return max(wrapped, content.bodyExplicitLines)
}

private fun headerTextWidthDp(
    layout: WrappedCardLayout,
    content: WrappedCardContent,
    widthDp: Float
): Float {
    val inner = widthDp - layout.paddingDp * 2f
    return if (layout.ranked && content.hasArtwork) {
        inner - layout.artworkDp - layout.gapAfterArtworkDp
    } else {
        inner
    }
}

/**
 * Height the composed card needs, mirroring WrappedCardView exactly:
 * padding, eyebrow, then either the ranked header + rank rows or the
 * hero stack (kicker, artwork, headline, body/stats, chart).
 */
fun estimateWrappedCardHeightDp(
    layout: WrappedCardLayout,
    content: WrappedCardContent,
    widthDp: Float,
    fontScale: Float = 1f
): Float {
    val fs = fontScale.coerceIn(0.8f, 1.6f)
    val textWidth = headerTextWidthDp(layout, content, widthDp)
    val headlineLines = min(
        layout.headlineMaxLines,
        max(1, linesFor(content.headlineChars, textWidth, layout.headlineSp, fs, 0.56f))
    )
    val bodyLines = min(
        layout.bodyMaxLines,
        wrappedBodyLinesNeeded(layout, content, widthDp, fs)
    )
    val eyebrow = layout.eyebrowSp * 1.3f * fs + layout.gapAfterEyebrowDp
    val kicker = layout.kickerSp * 1.3f * fs + layout.gapAfterKickerDp
    val headline = headlineLines * layout.headlineLineHeightSp * fs
    val body = if (bodyLines > 0) {
        layout.gapAfterHeadlineDp + bodyLines * layout.bodyLineHeightSp * fs
    } else {
        0f
    }
    val middle = if (layout.ranked) {
        val headerText = kicker + headline + body
        val header = max(headerText, if (content.hasArtwork) layout.artworkDp else 0f)
        val rows = content.rankCount * layout.rankRowDp +
            max(0, content.rankCount - 1) * 1f // hairline dividers
        header + layout.gapBeforeListDp + rows
    } else {
        val artwork = if (content.hasArtwork) {
            layout.artworkDp + layout.gapAfterArtworkDp
        } else {
            0f
        }
        val stats = if (content.statCount > 0) {
            val rows = ceil(content.statCount / 2f).toInt()
            layout.gapAfterHeadlineDp + rows * layout.statCellDp +
                max(0, rows - 1) * layout.statGapDp
        } else {
            0f
        }
        val chart = if (content.hasChart) {
            // Chart canvas + gap + first/last month labels.
            layout.gapBeforeListDp + layout.chartHeightDp + 6f +
                layout.bodySp * 1.3f * fs
        } else {
            0f
        }
        kicker + artwork + headline + body + stats + chart
    }
    return layout.paddingDp * 2f + eyebrow + middle
}

/**
 * Resolve the layout for a card of [widthDp] x [heightDp]. Scales down
 * until the estimate fits (then squeezes artwork/subtitles/chart, then
 * caps body lines as a last resort); sparse hero cards scale up toward
 * filling the card. Deterministic and side-effect free.
 */
fun wrappedCardLayout(
    widthDp: Float,
    heightDp: Float,
    content: WrappedCardContent,
    fontScale: Float = 1f
): WrappedCardLayout {
    val fs = fontScale.coerceIn(0.8f, 1.6f)
    val w = max(widthDp, 120f)
    val h = max(heightDp, 120f)
    var scale = min(w / WRAPPED_EXPORT_WIDTH_DP, h / WRAPPED_EXPORT_HEIGHT_DP)
        .coerceIn(0.5f, 1.05f)
    var squeeze = false

    fun build(): WrappedCardLayout {
        val base = layoutAtScale(scale, w, content, squeeze)
        val needed = wrappedBodyLinesNeeded(base, content, w, fs)
        return base.copy(bodyMaxLines = needed.coerceIn(0, 8))
    }

    var layout = build()
    // Shrink until it fits.
    while (estimateWrappedCardHeightDp(layout, content, w, fs) > h - 2f && scale > 0.5f) {
        scale = max(0.5f, scale - 0.03f)
        layout = build()
    }
    if (estimateWrappedCardHeightDp(layout, content, w, fs) > h - 2f && !squeeze) {
        squeeze = true
        layout = build()
    }
    // Last resort on very short cards: cap body lines (ellipsis) rather
    // than clip rank rows or the chart. Ranked bodies are one short
    // metadata line, so this only ever bites long hero bodies.
    while (estimateWrappedCardHeightDp(layout, content, w, fs) > h - 2f &&
        layout.bodyMaxLines > 2
    ) {
        layout = layout.copy(bodyMaxLines = layout.bodyMaxLines - 1)
    }
    // Grow toward filling the height when there is real slack (sparse
    // hero cards, ranked cards on short-but-wide pagers). Candidates
    // must keep an 8dp safety margin under the card height.
    run {
        val fillTarget = if (content.ranked) 0.92f else 0.88f
        while (scale < 1.12f &&
            estimateWrappedCardHeightDp(layout, content, w, fs) < h * fillTarget
        ) {
            val nextScale = min(1.12f, scale + 0.03f)
            val candidate = layoutAtScale(nextScale, w, content, squeeze).let { base ->
                base.copy(
                    bodyMaxLines = wrappedBodyLinesNeeded(base, content, w, fs)
                        .coerceIn(0, 8)
                )
            }
            if (estimateWrappedCardHeightDp(candidate, content, w, fs) > h - 8f) break
            scale = nextScale
            layout = candidate
        }
    }
    return layout
}

// ---------------------------------------------------------------------------
// Screen chrome (header, period chips, progress, share/save, footnotes)
// ---------------------------------------------------------------------------

data class WrappedScreenLayout(
    val compact: Boolean,
    val titleSp: Float,
    val showSubtitle: Boolean,
    val headerTopPadDp: Float,
    val sectionGapDp: Float,
    val smallGapDp: Float,
    val countingRulesMaxLines: Int,
    val bottomPadDp: Float
)

fun wrappedScreenLayout(heightDp: Float): WrappedScreenLayout = when {
    heightDp >= 760f -> WrappedScreenLayout(
        compact = false, titleSp = 24f, showSubtitle = true,
        headerTopPadDp = 8f, sectionGapDp = 10f, smallGapDp = 7f,
        countingRulesMaxLines = 3, bottomPadDp = 12f
    )
    heightDp >= 620f -> WrappedScreenLayout(
        compact = false, titleSp = 22f, showSubtitle = true,
        headerTopPadDp = 8f, sectionGapDp = 8f, smallGapDp = 6f,
        countingRulesMaxLines = 2, bottomPadDp = 10f
    )
    heightDp >= 480f -> WrappedScreenLayout(
        compact = true, titleSp = 20f, showSubtitle = false,
        headerTopPadDp = 6f, sectionGapDp = 6f, smallGapDp = 5f,
        countingRulesMaxLines = 2, bottomPadDp = 8f
    )
    else -> WrappedScreenLayout(
        // Landscape / split-screen: keep controls reachable, drop the
        // subtitle and counting-rules footnote, card takes the rest.
        compact = true, titleSp = 19f, showSubtitle = false,
        headerTopPadDp = 4f, sectionGapDp = 5f, smallGapDp = 4f,
        countingRulesMaxLines = 0, bottomPadDp = 6f
    )
}

/**
 * Estimated fixed chrome height (everything except the pager), mirroring
 * WrappedScreen: status-bar inset allowance, header, period chip row,
 * optional sub-picker rows, story progress, share/save row, optional
 * partial-period note and status line, counting-rules footnote.
 * IceChip is 38dp and IceButton 48dp in Components.kt.
 */
fun estimateWrappedChromeHeightDp(
    layout: WrappedScreenLayout,
    subPickerRows: Int,
    hasPartialNote: Boolean,
    hasStatus: Boolean
): Float {
    val statusBarAllowance = 28f
    val header = layout.headerTopPadDp +
        max(48f, layout.titleSp * 1.25f + if (layout.showSubtitle) 18f else 0f) + 6f
    val chips = 38f + layout.smallGapDp
    val subPickers = subPickerRows * 38f +
        if (subPickerRows > 0) layout.sectionGapDp + (subPickerRows - 1) * layout.smallGapDp else layout.sectionGapDp
    val progress = 4f + layout.sectionGapDp
    val actions = layout.sectionGapDp + 48f
    val partial = if (hasPartialNote) layout.smallGapDp + 17f else 0f
    val status = if (hasStatus) layout.smallGapDp + 17f else 0f
    val rules = if (layout.countingRulesMaxLines > 0) {
        layout.smallGapDp + layout.countingRulesMaxLines * 16f
    } else {
        0f
    }
    return statusBarAllowance + header + chips + subPickers + progress +
        actions + partial + status + rules + layout.bottomPadDp
}
