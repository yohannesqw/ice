package com.pro.ice

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Slider Studio runtime context provided by MainActivity: persisted
 * per-scope configs, the resolved dynamic album accent, and motion prefs.
 */
data class SliderStudioContext(
    val state: SliderStudioState,
    val onStateChange: (SliderStudioState) -> Unit,
    /** Dynamic/manual accent already contrast- and theme-adjusted. */
    val dynamicAccent: Color,
    val dynamicSecondary: Color,
    val reduceMotion: Boolean
)

val LocalSliderStudio = staticCompositionLocalOf<SliderStudioContext?> { null }

/**
 * The one reusable ICE slider (v2.7). Canvas-drawn track geometry
 * (straight/arc/circular/spiral/wave/vertical) × appearance preset,
 * genuinely interactive for every shape: tap-to-seek, drag with
 * precision falloff away from the track, floating value, haptics,
 * double-tap reset, accessibility progress semantics.
 */
@Composable
fun IceConfigSlider(
    fraction: Float,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accent: Color? = null,
    onDrag: ((Float) -> Unit)? = null,
    scope: SliderScope = SliderScope.General,
    /** Plain = fixed default config (Studio's own controls, widget config). */
    plain: Boolean = false,
    configOverride: SliderConfig? = null,
    valueFormatter: ((Float) -> String)? = null,
    /** Double-tap resets here when non-null. */
    defaultFraction: Float? = null,
    /** Draws a zero tick (EQ bands, lyric offset). */
    zeroFraction: Float? = null,
    description: String = "Slider",
    waveformSeed: Int = 0
) {
    val tokens = LocalIce.current
    val studio = LocalSliderStudio.current
    val config = configOverride
        ?: if (plain || studio == null) SliderConfig() else studio.state.configFor(scope)
    val reduceMotion = studio?.reduceMotion ?: tokens.glass.reduceAnimations
    val activeColor = accent ?: studio?.dynamicAccent ?: tokens.accent
    val secondaryColor = studio?.dynamicSecondary ?: tokens.accentSecondary
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current

    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(fraction) }
    var widthPx by remember { mutableFloatStateOf(1f) }
    var heightPx by remember { mutableFloatStateOf(1f) }
    val shown = if (dragging) dragFraction else fraction.coerceIn(0f, 1f)
    val transitionMs = if (reduceMotion || dragging) 0
    else (420 - config.transitionSpeed * 340).roundToInt().coerceIn(60, 420)
    val animated by animateFloatAsState(
        targetValue = shown,
        animationSpec = if (transitionMs == 0) snap() else tween(transitionMs),
        label = "iceSliderValue"
    )
    val display = if (dragging) shown else animated
    val format = valueFormatter ?: { f: Float -> "${(f * 100).roundToInt()}%" }
    val padPx = with(density) { max(config.thumbSizeDp, 22f).dp.toPx() / 2f + 6.dp.toPx() }
    val heightDp = sliderHeightDp(config).dp + config.spacingDp.dp

    fun hapticTick() {
        if (config.haptics) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    Box(
        modifier
            .fillMaxWidth()
            .height(heightDp)
            .padding(vertical = (config.spacingDp / 2f).dp)
            .onSizeChanged {
                widthPx = it.width.toFloat().coerceAtLeast(1f)
                heightPx = it.height.toFloat().coerceAtLeast(1f)
            }
            .semantics {
                contentDescription = "$description, ${format(shown)}"
                progressBarRangeInfo = ProgressBarRangeInfo(shown, 0f..1f)
                setProgress { target ->
                    if (enabled) {
                        onSeek(target.coerceIn(0f, 1f))
                        true
                    } else false
                }
            }
            .pointerInput(enabled, config) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onTap = { offset ->
                        val t = SliderGeometryMath.inverse(
                            config, offset.x, offset.y, widthPx, heightPx, padPx
                        )
                        hapticTick()
                        onSeek(t)
                    },
                    onDoubleTap = {
                        if (defaultFraction != null) {
                            hapticTick()
                            onSeek(defaultFraction.coerceIn(0f, 1f))
                        }
                    }
                )
            }
            .pointerInput(enabled, config) {
                if (!enabled) return@pointerInput
                var lastRaw = 0f
                var lastStep = -1
                detectDragGestures(
                    onDragStart = { offset ->
                        dragging = true
                        lastRaw = SliderGeometryMath.inverse(
                            config, offset.x, offset.y, widthPx, heightPx, padPx
                        )
                        dragFraction = lastRaw
                        lastStep = (dragFraction * 20).roundToInt()
                        onDrag?.invoke(dragFraction)
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val raw = SliderGeometryMath.inverse(
                            config, change.position.x, change.position.y,
                            widthPx, heightPx, padPx
                        )
                        // Precision: pulling away from the track slows adjustment.
                        val distance = SliderGeometryMath.distanceToTrack(
                            config, change.position.x, change.position.y,
                            widthPx, heightPx, padPx
                        )
                        val sensitivity = precisionSensitivity(distance)
                        val next = (dragFraction + (raw - lastRaw) * sensitivity)
                            .coerceIn(0f, 1f)
                        lastRaw = raw
                        dragFraction = next
                        val step = (next * 20).roundToInt()
                        val crossedZero = zeroFraction != null &&
                            abs(next - zeroFraction) < 0.004f
                        if (step != lastStep || crossedZero) {
                            lastStep = step
                            hapticTick()
                        }
                        onDrag?.invoke(dragFraction)
                    },
                    onDragEnd = {
                        dragging = false
                        onSeek(dragFraction)
                    },
                    onDragCancel = { dragging = false }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxWidth().height(heightDp)) {
            val w = size.width
            val h = size.height
            val pad = padPx
            // Preset traits (independent of geometry).
            val thicknessScale = when (config.preset) {
                SliderPreset.SpotifyMinimal -> 0.55f
                SliderPreset.PixelExpressive -> 1.25f
                SliderPreset.PureMinimal -> 0.7f
                else -> 1f
            }
            val baseThickness = config.thicknessDp.dp.toPx() * thicknessScale
            val activeThickness = baseThickness * config.activeThicknessScale *
                if (dragging) 1.18f else 1f
            val inactiveThickness = baseThickness * config.inactiveThicknessScale
            val cap = if (config.squareEnds) StrokeCap.Square else StrokeCap.Round
            val mono = tokens.monochrome || config.preset == SliderPreset.PureMinimal
            val active = if (mono) tokens.textPrimary else activeColor
            val secondary = if (mono) tokens.textSecondary else secondaryColor
            val inactive = when (config.preset) {
                SliderPreset.LiquidGlass -> Color.White.copy(alpha = if (tokens.isDark) 0.20f else 0.55f)
                SliderPreset.PureMinimal -> tokens.textPrimary.copy(alpha = 0.18f)
                else -> tokens.textPrimary.copy(alpha = if (tokens.isDark) 0.16f else 0.20f)
            }

            fun trackPath(upTo: Float): Path {
                val steps = if (config.geometry == SliderGeometry.Spiral) 240 else 140
                val path = Path()
                val n = max(2, (steps * upTo).roundToInt())
                for (i in 0..n) {
                    val t = upTo * i / n
                    val p = SliderGeometryMath.pointAt(config, t, w, h, pad)
                    if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
                }
                return path
            }

            // Optional deterministic waveform behind a straight track.
            if (config.waveformBackground && config.geometry == SliderGeometry.Straight) {
                val bars = waveformBars(waveformSeed, 56)
                val span = (w - pad * 2) * config.lengthFraction
                val startX = w / 2f - span / 2f
                val barW = span / bars.size
                bars.forEachIndexed { index, level ->
                    val x = startX + barW * (index + 0.5f)
                    val barH = (h * 0.72f * level).coerceAtLeast(3f)
                    val played = index.toFloat() / bars.size <= display
                    drawLine(
                        color = (if (played) active else inactive).copy(alpha = 0.35f),
                        start = Offset(x, h / 2f - barH / 2f),
                        end = Offset(x, h / 2f + barH / 2f),
                        strokeWidth = max(2f, barW * 0.55f),
                        cap = StrokeCap.Round
                    )
                }
            }

            val fullPath = trackPath(1f)
            val activePath = trackPath(display.coerceAtLeast(0.0001f))

            // Glow under the active section.
            val glowAlpha = when (config.preset) {
                SliderPreset.NeonSpectrum -> 0.45f
                SliderPreset.LiquidGlass -> 0.28f
                else -> 0.16f
            } * config.glow
            if (glowAlpha > 0.01f && display > 0f) {
                drawPath(
                    activePath, active.copy(alpha = glowAlpha),
                    style = Stroke(width = activeThickness * 2.6f, cap = cap)
                )
            }
            // Inactive track.
            drawPath(fullPath, inactive, style = Stroke(width = inactiveThickness, cap = cap))
            if (config.preset == SliderPreset.LiquidGlass) {
                // Inner highlight along the glass track.
                drawPath(
                    fullPath, Color.White.copy(alpha = 0.16f),
                    style = Stroke(width = inactiveThickness * 0.42f, cap = cap)
                )
            }
            // Active track. Solid color mode overrides decorative gradient
            // fills (including Neon Spectrum) with a single accent color.
            if (display > 0f) {
                val brush = if (tokens.colorMode == ColorRenderMode.Solid) {
                    Brush.linearGradient(listOf(active, active))
                } else when (config.preset) {
                    SliderPreset.NeonSpectrum -> Brush.linearGradient(
                        listOf(active, secondary, active),
                        start = Offset.Zero, end = Offset(w, h)
                    )
                    SliderPreset.PureMinimal -> Brush.linearGradient(listOf(active, active))
                    else -> Brush.linearGradient(
                        listOf(active, secondary),
                        start = Offset.Zero, end = Offset(w, h)
                    )
                }
                drawPath(activePath, brush, style = Stroke(width = activeThickness, cap = cap))
            }

            // Studio Analog tick markings.
            if (config.preset == SliderPreset.StudioAnalog) {
                for (i in 0..10) {
                    val t = i / 10f
                    val p = SliderGeometryMath.pointAt(config, t, w, h, pad)
                    val len = if (i % 5 == 0) 9.dp.toPx() else 5.dp.toPx()
                    drawLine(
                        tokens.textSecondary.copy(alpha = 0.65f),
                        Offset(p.x, p.y + activeThickness / 2f + 3.dp.toPx()),
                        Offset(p.x, p.y + activeThickness / 2f + 3.dp.toPx() + len),
                        strokeWidth = 1.4f, cap = StrokeCap.Round
                    )
                }
            }
            // Zero tick (EQ / offset).
            if (zeroFraction != null) {
                val p = SliderGeometryMath.pointAt(config, zeroFraction, w, h, pad)
                drawLine(
                    tokens.textPrimary.copy(alpha = 0.85f),
                    Offset(p.x, p.y - 9.dp.toPx()), Offset(p.x, p.y + 9.dp.toPx()),
                    strokeWidth = 2f, cap = StrokeCap.Round
                )
            }

            // Thumb.
            val thumbPoint = SliderGeometryMath.pointAt(config, display, w, h, pad)
            val thumbCenter = Offset(thumbPoint.x, thumbPoint.y)
            val thumbScale = when (config.preset) {
                SliderPreset.SpotifyMinimal -> 0.72f
                SliderPreset.PixelExpressive -> 1.15f
                else -> 1f
            } * if (dragging) 1.18f else 1f
            val thumbR = config.thumbSizeDp.dp.toPx() / 2f * thumbScale
            val thumbColor = when {
                config.thumbColorArgb != 0 -> Color(config.thumbColorArgb)
                mono -> tokens.textPrimary
                else -> active
            }.copy(alpha = config.thumbAlpha * if (enabled) 1f else 0.45f)
            if (config.glow > 0.02f) {
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(active.copy(alpha = 0.38f * config.glow), Color.Transparent),
                        center = thumbCenter, radius = thumbR * 2.4f
                    ),
                    radius = thumbR * 2.4f, center = thumbCenter
                )
            }
            if (config.shadow > 0.02f) {
                drawCircle(
                    Color.Black.copy(alpha = 0.30f * config.shadow),
                    radius = thumbR,
                    center = thumbCenter + Offset(0f, thumbR * 0.28f)
                )
            }
            val shape = if (config.preset == SliderPreset.PixelExpressive &&
                config.thumbShape == SliderThumbShape.Glass
            ) SliderThumbShape.Pill else config.thumbShape
            when (shape) {
                SliderThumbShape.Circle, SliderThumbShape.Glass -> {
                    if ((shape == SliderThumbShape.Glass || config.preset == SliderPreset.LiquidGlass) &&
                        tokens.colorMode != ColorRenderMode.Solid
                    ) {
                        drawCircle(
                            brush = Brush.radialGradient(
                                listOf(Color.White, thumbColor, secondary),
                                center = thumbCenter - Offset(thumbR * 0.35f, thumbR * 0.35f),
                                radius = thumbR * 1.7f
                            ),
                            radius = thumbR, center = thumbCenter
                        )
                        drawCircle(
                            Color.White.copy(alpha = 0.85f), radius = thumbR,
                            center = thumbCenter, style = Stroke(width = 1.2.dp.toPx())
                        )
                    } else {
                        drawCircle(thumbColor, radius = thumbR, center = thumbCenter)
                    }
                }
                SliderThumbShape.Pill -> {
                    val pillW = thumbR * 3.1f
                    val pillH = thumbR * 1.55f
                    drawRoundRect(
                        brush = Brush.linearGradient(
                            listOf(Color.White.copy(alpha = 0.9f), thumbColor),
                            start = thumbCenter - Offset(pillW / 2f, pillH / 2f),
                            end = thumbCenter + Offset(pillW / 2f, pillH / 2f)
                        ),
                        topLeft = thumbCenter - Offset(pillW / 2f, pillH / 2f),
                        size = Size(pillW, pillH),
                        cornerRadius = CornerRadius(pillH / 2f, pillH / 2f)
                    )
                }
                SliderThumbShape.RoundedSquare -> {
                    val side = thumbR * 1.8f
                    drawRoundRect(
                        thumbColor,
                        topLeft = thumbCenter - Offset(side / 2f, side / 2f),
                        size = Size(side, side),
                        cornerRadius = CornerRadius(
                            config.cornerRadiusDp.dp.toPx().coerceAtMost(side / 2f),
                            config.cornerRadiusDp.dp.toPx().coerceAtMost(side / 2f)
                        )
                    )
                }
                SliderThumbShape.Dot -> {
                    drawCircle(thumbColor, radius = thumbR * 0.45f, center = thumbCenter)
                    drawCircle(
                        thumbColor.copy(alpha = 0.35f), radius = thumbR * 0.8f,
                        center = thumbCenter, style = Stroke(width = 1.4.dp.toPx())
                    )
                }
            }
            if (config.thumbReflection && shape != SliderThumbShape.Dot) {
                drawCircle(
                    Color.White.copy(alpha = 0.55f),
                    radius = thumbR * 0.30f,
                    center = thumbCenter - Offset(thumbR * 0.34f, thumbR * 0.40f)
                )
            }
        }

        // Center value for radial geometries.
        if (config.centerValue &&
            (config.geometry == SliderGeometry.Circular || config.geometry == SliderGeometry.Spiral)
        ) {
            Text(
                format(display),
                style = IceType.label,
                color = tokens.textPrimary
            )
        }

        // Floating value indicator while dragging.
        if (dragging && config.floatingValue) {
            val point = SliderGeometryMath.pointAt(config, display, widthPx, heightPx, padPx)
            val labelWidthPx = with(density) { 64.dp.toPx() }
            val x = (point.x - labelWidthPx / 2f)
                .coerceIn(0f, max(0f, widthPx - labelWidthPx))
            val y = (point.y - with(density) { 52.dp.toPx() }).coerceAtLeast(0f)
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                    .clip(RoundedCornerShape(999.dp))
                    .background(tokens.surface.copy(alpha = 0.92f))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(format(display), style = IceType.caption, color = tokens.textPrimary)
            }
        }
    }
}

/** Accent ARGB helper for widget snapshot publishing. */
fun Color.toArgbInt(): Int = toArgb()
