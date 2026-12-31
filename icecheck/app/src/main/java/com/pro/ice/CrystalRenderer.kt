package com.pro.ice

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Procedural Deep Blue Liquid Crystal material for the lyrics widget.
 *
 * Android home-screen widgets (RemoteViews) cannot sample or refract the
 * launcher wallpaper, blur the backdrop, or animate continuously, so the
 * material is rendered once into a cached bitmap: layered translucent
 * sapphire body, curved warped refraction bands, a variable-brightness
 * iridescent rim that follows the rounded geometry, liquid wave
 * reflections, specular pools and inner-shadow depth. Lyric-line updates
 * only swap text (and, unless animations are reduced, advance through
 * three cached reflection phases) — the texture is never regenerated
 * per line.
 */
object CrystalGlassRenderer {

    private const val MAX_WIDTH_PX = 720
    private const val MAX_HEIGHT_PX = 560
    private const val MAX_CACHED = 12

    private val cache = object : LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>): Boolean =
            size > MAX_CACHED
    }

    /**
     * Render (or fetch from cache) the crystal background at the widget's
     * pixel size, capped so the RemoteViews transaction stays small.
     * [artwork] is composited beneath the glass as a soft environmental
     * layer when non-null; [phase] 0..2 shifts the liquid reflections.
     */
    fun render(
        widthPx: Int,
        heightPx: Int,
        config: WidgetConfig,
        palette: CrystalPalette,
        phase: Int,
        artwork: Bitmap?,
        artworkKey: Long,
        artworkColor: Int,
        monochrome: Boolean,
        cornerRadiusPx: Float
    ): Bitmap {
        val scale = min(
            1f,
            min(
                MAX_WIDTH_PX.toFloat() / widthPx.coerceAtLeast(1),
                MAX_HEIGHT_PX.toFloat() / heightPx.coerceAtLeast(1)
            )
        )
        val w = (widthPx * scale).roundToInt().coerceIn(160, MAX_WIDTH_PX)
        val h = (heightPx * scale).roundToInt().coerceIn(110, MAX_HEIGHT_PX)
        val key = crystalCacheKey(
            w, h, config, artworkKey, artworkColor, monochrome, phase
        ) + "|r=${cornerRadiusPx.roundToInt()}"
        synchronized(cache) {
            cache[key]?.let { return it }
        }
        val bitmap = draw(w, h, config, palette, phase.mod(3), artwork, cornerRadiusPx * scale)
        synchronized(cache) { cache[key] = bitmap }
        return bitmap
    }

    private fun alpha(color: Int, a: Float): Int =
        withAlpha(color, (a.coerceIn(0f, 1f) * 255f).roundToInt())

    private fun draw(
        w: Int,
        h: Int,
        config: WidgetConfig,
        palette: CrystalPalette,
        phase: Int,
        artwork: Bitmap?,
        cornerRadiusPx: Float
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val margin = min(w, h) * 0.035f
        val body = RectF(margin, margin, w - margin, h - margin)
        val radius = cornerRadiusPx.coerceIn(8f, min(w, h) * 0.32f)
        val bodyPath = Path().apply {
            addRoundRect(body, radius, radius, Path.Direction.CW)
        }
        val bodyAlpha = (1f - config.transparency.coerceIn(0f, 1f)) * palette.alphaFactor
        val highlight = config.crystalHighlight.coerceIn(0f, 1f)
        val reflection = config.crystalReflection.coerceIn(0f, 1f)
        val edgeGlow = config.crystalEdgeGlow.coerceIn(0f, 1f)
        val phaseShift = (phase - 1) * 0.045f // reflection drift per phase

        canvas.save()
        canvas.clipPath(bodyPath)

        // Environmental artwork beneath the glass: hard-downscaled for a
        // soft-focus approximation, kept secondary under the blue body.
        if (artwork != null) {
            val tiny = Bitmap.createScaledBitmap(artwork, 28, 28, true)
            val srcSide = min(tiny.width, tiny.height)
            val src = Rect(
                (tiny.width - srcSide) / 2, (tiny.height - srcSide) / 2,
                (tiny.width + srcSide) / 2, (tiny.height + srcSide) / 2
            )
            canvas.drawBitmap(
                tiny, src, body,
                Paint(Paint.FILTER_BITMAP_FLAG).apply {
                    this.alpha = (150 * bodyAlpha).roundToInt().coerceIn(0, 255)
                }
            )
        }

        // Sapphire body: diagonal multi-stop falloff, navy to electric.
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                body.left, body.top, body.right, body.bottom,
                intArrayOf(
                    alpha(palette.electric, 0.88f * bodyAlpha),
                    alpha(palette.mid, 0.92f * bodyAlpha),
                    alpha(palette.deep, 0.96f * bodyAlpha),
                    alpha(palette.mid, 0.90f * bodyAlpha)
                ),
                floatArrayOf(0f, 0.38f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(body, bodyPaint)

        // Cyan light pool, top-left.
        val poolRadius = maxOf(w, h) * 0.85f
        canvas.drawRect(
            body,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    body.left + w * (0.16f + phaseShift), body.top + h * 0.05f,
                    poolRadius,
                    intArrayOf(
                        alpha(palette.lightPool, (0.28f + 0.30f * highlight) * bodyAlpha),
                        alpha(palette.cyan, 0.10f * bodyAlpha),
                        0x00000000
                    ),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        )
        // Deep navy depth, bottom-right.
        canvas.drawRect(
            body,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    body.right - w * 0.05f, body.bottom + h * 0.10f,
                    poolRadius,
                    intArrayOf(
                        alpha(palette.rimShadow, 0.55f * bodyAlpha),
                        0x00000000
                    ),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        )
        // Vertical light falloff: bright top edge fading down.
        canvas.drawRect(
            body,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, body.top, 0f, body.bottom,
                    intArrayOf(
                        alpha(0xFFFFFFFF.toInt(), 0.14f * bodyAlpha),
                        0x00000000,
                        alpha(0xFF000000.toInt(), 0.22f * bodyAlpha)
                    ),
                    floatArrayOf(0f, 0.35f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        )

        drawRefractionBands(canvas, body, palette, reflection, bodyAlpha, phaseShift)
        drawLiquidWaves(canvas, body, palette, reflection, bodyAlpha, phaseShift)
        drawSpecularStreak(canvas, body, palette, highlight, bodyAlpha, phaseShift)

        // Readability darkening behind the lyrics area.
        canvas.drawRect(
            body,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, body.top + body.height() * 0.22f,
                    0f, body.top + body.height() * 0.86f,
                    intArrayOf(
                        0x00000000,
                        alpha(0xFF000000.toInt(), 0.30f * bodyAlpha),
                        alpha(0xFF000000.toInt(), 0.38f * bodyAlpha),
                        0x00000000
                    ),
                    floatArrayOf(0f, 0.35f, 0.75f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        )

        // Inner shadow vignette: repeated inset strokes, darker at edges.
        for (i in 0 until 5) {
            val inset = i * min(w, h) * 0.012f
            val rect = RectF(
                body.left + inset, body.top + inset,
                body.right - inset, body.bottom - inset
            )
            val path = Path().apply {
                addRoundRect(
                    rect, (radius - inset).coerceAtLeast(4f),
                    (radius - inset).coerceAtLeast(4f), Path.Direction.CW
                )
            }
            canvas.drawPath(
                path,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = min(w, h) * 0.02f
                    color = alpha(palette.rimShadow, (0.16f - i * 0.028f) * bodyAlpha)
                }
            )
        }
        canvas.restore()

        drawRim(canvas, body, radius, palette, edgeGlow, bodyAlpha, phase)
        return bitmap
    }

    /**
     * Curved warped highlight bands: bezier strokes with gradient alpha,
     * optically busier near the edges and calmer in the center — the
     * refraction illusion.
     */
    private fun drawRefractionBands(
        canvas: Canvas,
        body: RectF,
        palette: CrystalPalette,
        reflection: Float,
        bodyAlpha: Float,
        phaseShift: Float
    ) {
        val w = body.width()
        val h = body.height()
        data class Band(
            val yStart: Float, val bend: Float, val widthFrac: Float,
            val color: Int, val strength: Float
        )
        val bands = listOf(
            Band(0.06f, 0.20f, 0.045f, palette.rimBright, 0.50f),
            Band(0.16f, 0.26f, 0.028f, palette.cyan, 0.42f),
            Band(0.34f, -0.14f, 0.020f, palette.rimSilver, 0.26f),
            Band(0.62f, 0.16f, 0.024f, palette.cyan, 0.30f),
            Band(0.84f, -0.20f, 0.040f, palette.iridescentA, 0.34f),
            Band(0.94f, -0.12f, 0.030f, palette.rimBright, 0.40f)
        )
        for (band in bands) {
            val y0 = body.top + h * (band.yStart + phaseShift * 0.6f)
            val path = Path().apply {
                moveTo(body.left - w * 0.05f, y0 + h * band.bend * 0.4f)
                cubicTo(
                    body.left + w * 0.30f, y0 - h * band.bend,
                    body.left + w * 0.68f, y0 + h * band.bend,
                    body.right + w * 0.05f, y0 - h * band.bend * 0.5f
                )
            }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeWidth = (h * band.widthFrac).coerceAtLeast(2f)
                shader = LinearGradient(
                    body.left, 0f, body.right, 0f,
                    intArrayOf(
                        alpha(band.color, band.strength * reflection * bodyAlpha),
                        alpha(band.color, band.strength * 0.25f * reflection * bodyAlpha),
                        alpha(band.color, band.strength * 0.85f * reflection * bodyAlpha)
                    ),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawPath(path, paint)
        }
        // Corner optical arcs: thicker/brighter near curved corners.
        val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        for (i in 0 until 3) {
            val inset = min(w, h) * (0.03f + i * 0.035f)
            val rect = RectF(
                body.left + inset, body.top + inset,
                body.right - inset, body.bottom - inset
            )
            cornerPaint.strokeWidth = (min(w, h) * (0.016f - i * 0.004f)).coerceAtLeast(1.5f)
            cornerPaint.color = alpha(
                if (i == 1) palette.iridescentA else palette.rimBright,
                (0.34f - i * 0.09f) * reflection * bodyAlpha
            )
            // Top-left corner sweep and bottom-right counter-sweep.
            canvas.drawArc(rect, 150f, 105f, false, cornerPaint)
            cornerPaint.color = alpha(
                palette.cyan, (0.26f - i * 0.07f) * reflection * bodyAlpha
            )
            canvas.drawArc(rect, -30f, 105f, false, cornerPaint)
        }
    }

    /** Elegant filled wave reflections, restrained and glossy. */
    private fun drawLiquidWaves(
        canvas: Canvas,
        body: RectF,
        palette: CrystalPalette,
        reflection: Float,
        bodyAlpha: Float,
        phaseShift: Float
    ) {
        val w = body.width()
        val h = body.height()
        fun wave(yFrac: Float, amp: Float, color: Int, strength: Float, flip: Boolean) {
            val y = body.top + h * (yFrac + phaseShift)
            val dir = if (flip) -1f else 1f
            val path = Path().apply {
                moveTo(body.left, y)
                cubicTo(
                    body.left + w * 0.28f, y - h * amp * dir,
                    body.left + w * 0.55f, y + h * amp * dir,
                    body.right, y - h * amp * 0.4f * dir
                )
                lineTo(body.right, y + h * amp * 1.6f)
                cubicTo(
                    body.left + w * 0.55f, y + h * amp * 2.1f,
                    body.left + w * 0.28f, y + h * amp * 0.9f,
                    body.left, y + h * amp * 1.6f
                )
                close()
            }
            canvas.drawPath(
                path,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(
                        body.left, y - h * amp, body.right, y + h * amp * 2f,
                        intArrayOf(
                            alpha(color, strength * reflection * bodyAlpha),
                            alpha(color, strength * 0.15f * reflection * bodyAlpha)
                        ),
                        null, Shader.TileMode.CLAMP
                    )
                }
            )
        }
        wave(0.10f, 0.055f, palette.lightPool, 0.30f, flip = false)
        wave(0.46f, 0.040f, palette.cyan, 0.16f, flip = true)
        wave(0.78f, 0.060f, palette.iridescentB, 0.14f, flip = false)
    }

    /** Diagonal studio-light specular streak. */
    private fun drawSpecularStreak(
        canvas: Canvas,
        body: RectF,
        palette: CrystalPalette,
        highlight: Float,
        bodyAlpha: Float,
        phaseShift: Float
    ) {
        val w = body.width()
        val h = body.height()
        val cx = body.left + w * (0.30f + phaseShift * 1.6f)
        canvas.save()
        canvas.rotate(24f, cx, body.centerY())
        val streak = RectF(cx - w * 0.10f, body.top - h * 0.4f, cx + w * 0.10f, body.bottom + h * 0.4f)
        canvas.drawRect(
            streak,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    streak.left, 0f, streak.right, 0f,
                    intArrayOf(
                        0x00000000,
                        alpha(0xFFFFFFFF.toInt(), 0.20f * highlight * bodyAlpha),
                        alpha(palette.lightPool, 0.10f * highlight * bodyAlpha),
                        0x00000000
                    ),
                    floatArrayOf(0f, 0.45f, 0.65f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        )
        canvas.restore()
        // Corner specular pool, top-left.
        canvas.drawCircle(
            body.left + w * 0.10f, body.top + h * 0.10f, min(w, h) * 0.16f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    body.left + w * 0.10f, body.top + h * 0.10f, min(w, h) * 0.16f,
                    intArrayOf(
                        alpha(0xFFFFFFFF.toInt(), 0.38f * highlight * bodyAlpha),
                        0x00000000
                    ),
                    null, Shader.TileMode.CLAMP
                )
            }
        )
    }

    /**
     * Reflective rim following the rounded geometry: path segments with
     * varying color, alpha and thickness — bright cyan-white at the
     * top-left, silver-blue sides, restrained iridescent transitions,
     * dark blue shadow at the bottom-right. Never a uniform border.
     */
    private fun drawRim(
        canvas: Canvas,
        body: RectF,
        radius: Float,
        palette: CrystalPalette,
        edgeGlow: Float,
        bodyAlpha: Float,
        phase: Int
    ) {
        val rimRect = RectF(
            body.left + 1f, body.top + 1f, body.right - 1f, body.bottom - 1f
        )
        val rimPath = Path().apply {
            addRoundRect(rimRect, radius, radius, Path.Direction.CW)
        }
        val measure = PathMeasure(rimPath, false)
        val length = measure.length
        if (length <= 0f) return
        // Segment table around the perimeter (path starts at top-center
        // going clockwise for addRoundRect): fraction range, color,
        // alpha, width scale.
        data class Seg(val from: Float, val to: Float, val color: Int, val a: Float, val wScale: Float)
        val shift = phase * 0.012f
        val segments = listOf(
            Seg(0.00f, 0.10f, palette.rimSilver, 0.55f, 1.0f),
            Seg(0.10f, 0.22f, palette.cyan, 0.45f, 0.8f),
            Seg(0.22f, 0.30f, palette.iridescentA, 0.38f, 0.7f),
            Seg(0.30f, 0.45f, palette.rimShadow, 0.65f, 1.1f),
            Seg(0.45f, 0.58f, palette.iridescentB, 0.30f, 0.7f),
            Seg(0.58f, 0.70f, palette.cyan, 0.50f, 0.9f),
            Seg(0.70f, 0.82f, palette.rimBright, 0.85f, 1.5f),
            Seg(0.82f, 0.92f, 0xFFFFFFFF.toInt(), 0.95f, 1.8f),
            Seg(0.92f, 1.00f, palette.rimBright, 0.75f, 1.3f)
        )
        val baseWidth = (min(body.width(), body.height()) * 0.008f).coerceIn(1.6f, 4.5f)
        for (seg in segments) {
            val segment = Path()
            val start = ((seg.from + shift) % 1f) * length
            val end = ((seg.to + shift) % 1f) * length
            val ok = if (end > start) {
                measure.getSegment(start, end, segment, true)
            } else {
                val first = Path()
                val second = Path()
                val a = measure.getSegment(start, length, first, true)
                val b = measure.getSegment(0f, end, second, true)
                segment.addPath(first)
                segment.addPath(second)
                a || b
            }
            if (!ok) continue
            canvas.drawPath(
                segment,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                    strokeWidth = baseWidth * seg.wScale * (0.5f + edgeGlow)
                    color = alpha(seg.color, seg.a * (0.35f + 0.65f * edgeGlow) * bodyAlpha)
                }
            )
        }
        // Thin luminous inner border.
        val innerInset = min(body.width(), body.height()) * 0.022f
        val innerRect = RectF(
            body.left + innerInset, body.top + innerInset,
            body.right - innerInset, body.bottom - innerInset
        )
        val innerPath = Path().apply {
            addRoundRect(
                innerRect, (radius - innerInset).coerceAtLeast(4f),
                (radius - innerInset).coerceAtLeast(4f), Path.Direction.CW
            )
        }
        canvas.drawPath(
            innerPath,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.2f
                color = alpha(palette.rimBright, 0.30f * edgeGlow * bodyAlpha)
            }
        )
    }
}
