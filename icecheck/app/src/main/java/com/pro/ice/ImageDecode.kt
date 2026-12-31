package com.pro.ice

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Artwork image decoding pipeline (v2.10). All functions are blocking and
 * must be called off the main thread (callers use Dispatchers.IO).
 *
 * Pipeline: read the picked URI exactly once into memory (64 MB cap,
 * enforced while streaming) -> sniff the real format from magic bytes ->
 * decode:
 *  - SVG: pure-Kotlin subset rasterizer (see ImageDecodeCore).
 *  - TIFF: pure-Kotlin baseline decoder (see ImageDecodeCore).
 *  - Everything else: ImageDecoder (API 28+, software allocator, target
 *    size, sRGB, partial-image tolerant, first frame of animated images,
 *    EXIF orientation applied by the platform) with BitmapFactory
 *    byte-array fallback, and vice versa — both paths are attempted before
 *    a failure is reported. This is what fixes Samsung HEIC / 10-bit /
 *    HDR gain-map JPEGs that BitmapFactory alone rejects, and provider
 *    streams that cannot be re-opened for bounds/decode/EXIF passes.
 * Decoded bitmaps are normalized to sRGB ARGB_8888 (never HARDWARE or
 * RGBA_F16, which Bitmap.compress rejects) and fitted to the target size.
 * Failures are classified with specific user-facing messages.
 */
sealed interface ArtworkDecodeResult {
    data class Success(
        val bitmap: Bitmap,
        val format: ImageFormat,
        val sourceWidth: Int,
        val sourceHeight: Int
    ) : ArtworkDecodeResult

    data class Failure(
        val kind: ImageDecodeErrorKind,
        val message: String,
        val format: ImageFormat
    ) : ArtworkDecodeResult
}

object ArtworkImageDecoder {

    /**
     * Read [uri] once, capped at [maxBytes]. Throws [ImageDecodeException]
     * classified UNREADABLE (permission/provider/I/O) or TOO_LARGE.
     */
    fun readUriBytes(
        context: Context,
        uri: Uri,
        maxBytes: Long = MAX_IMAGE_SOURCE_BYTES
    ): ByteArray {
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw ImageDecodeException(ImageDecodeErrorKind.UNREADABLE)
            return input.use { readBytesCapped(it, maxBytes) }
        } catch (e: ImageDecodeException) {
            throw e
        } catch (e: SecurityException) {
            throw ImageDecodeException(
                ImageDecodeErrorKind.UNREADABLE,
                detail = "Permission to read that image was denied. Pick it again."
            )
        } catch (e: FileNotFoundException) {
            throw ImageDecodeException(
                ImageDecodeErrorKind.UNREADABLE,
                detail = "That image could not be found anymore. Pick it again."
            )
        } catch (e: IOException) {
            throw ImageDecodeException(ImageDecodeErrorKind.UNREADABLE)
        } catch (e: Exception) {
            throw ImageDecodeException(ImageDecodeErrorKind.UNREADABLE)
        }
    }

    /** Read + decode a picked URI. Never throws for decode problems. */
    fun decodeUri(context: Context, uri: Uri, targetPx: Int): ArtworkDecodeResult {
        val bytes = try {
            readUriBytes(context.applicationContext, uri)
        } catch (e: ImageDecodeException) {
            return ArtworkDecodeResult.Failure(
                e.kind, e.detail ?: e.message ?: imageDecodeErrorMessage(e.kind), e.format
            )
        } catch (_: OutOfMemoryError) {
            return ArtworkDecodeResult.Failure(
                ImageDecodeErrorKind.OUT_OF_MEMORY,
                imageDecodeErrorMessage(ImageDecodeErrorKind.OUT_OF_MEMORY),
                ImageFormat.UNKNOWN
            )
        }
        return decodeBytes(bytes, targetPx)
    }

    /** Decode already-read bytes, fitted to [targetPx] on the longest side. */
    fun decodeBytes(
        bytes: ByteArray,
        targetPx: Int,
        applyExifOrientation: Boolean = true
    ): ArtworkDecodeResult {
        val target = targetPx.coerceIn(1, 4096)
        val format = sniffImageFormat(bytes)
        return try {
            when (format) {
                ImageFormat.SVG -> {
                    val (bitmap, srcW, srcH) = rasterizeSvg(bytes, target)
                    ArtworkDecodeResult.Success(bitmap, format, srcW, srcH)
                }
                ImageFormat.TIFF -> {
                    // Decode at up to 2x target, then smooth-scale down.
                    val tiff = decodeTiff(bytes, maxDimension = target * 2)
                    var bitmap = Bitmap.createBitmap(
                        tiff.pixels, tiff.width, tiff.height, Bitmap.Config.ARGB_8888
                    )
                    if (applyExifOrientation) {
                        bitmap = applyOrientation(bitmap, tiff.orientation)
                    }
                    ArtworkDecodeResult.Success(
                        downscaleToFit(bitmap, target), format,
                        tiff.sourceWidth, tiff.sourceHeight
                    )
                }
                ImageFormat.JPEG_XL, ImageFormat.PSD, ImageFormat.ICO ->
                    ArtworkDecodeResult.Failure(
                        ImageDecodeErrorKind.UNSUPPORTED_FORMAT,
                        imageDecodeErrorMessage(
                            ImageDecodeErrorKind.UNSUPPORTED_FORMAT, format
                        ),
                        format
                    )
                else -> decodeWithPlatform(bytes, format, target, applyExifOrientation)
            }
        } catch (e: ImageDecodeException) {
            ArtworkDecodeResult.Failure(
                e.kind,
                e.detail ?: e.message ?: imageDecodeErrorMessage(e.kind, e.format),
                e.format
            )
        } catch (_: OutOfMemoryError) {
            ArtworkDecodeResult.Failure(
                ImageDecodeErrorKind.OUT_OF_MEMORY,
                imageDecodeErrorMessage(ImageDecodeErrorKind.OUT_OF_MEMORY, format),
                format
            )
        } catch (_: Exception) {
            ArtworkDecodeResult.Failure(
                ImageDecodeErrorKind.CORRUPT,
                imageDecodeErrorMessage(ImageDecodeErrorKind.CORRUPT, format),
                format
            )
        }
    }

    // ------------------------------------------------------------------
    // Platform decoders (both attempted)
    // ------------------------------------------------------------------

    private class Attempt(
        val bitmap: Bitmap?,
        val exifApplied: Boolean,
        val sourceWidth: Int,
        val sourceHeight: Int,
        val outOfMemory: Boolean
    )

    private fun decodeWithPlatform(
        bytes: ByteArray,
        format: ImageFormat,
        target: Int,
        applyExifOrientation: Boolean
    ): ArtworkDecodeResult {
        var sawOutOfMemory = false
        // Both platform decoders are attempted before failing. Order by
        // format strength: ImageDecoder first for HEIC/HEIF/AVIF/unknown
        // (BitmapFactory support there is vendor-dependent and can return
        // a wrong bitmap instead of failing), BitmapFactory first for the
        // classic formats it handles everywhere. On API 26-27 only
        // BitmapFactory exists.
        val imageDecoderFirst = format == ImageFormat.HEIC ||
            format == ImageFormat.HEIF || format == ImageFormat.AVIF ||
            format == ImageFormat.UNKNOWN
        val attempts = mutableListOf<() -> Attempt>()
        if (Build.VERSION.SDK_INT >= 28 && imageDecoderFirst) {
            attempts += { decodeWithImageDecoder(bytes, target) }
        }
        attempts += { decodeWithBitmapFactory(bytes, target) }
        if (Build.VERSION.SDK_INT >= 28 && !imageDecoderFirst) {
            attempts += { decodeWithImageDecoder(bytes, target) }
        }
        for (attempt in attempts) {
            val outcome = attempt()
            if (outcome.outOfMemory) sawOutOfMemory = true
            val decoded = outcome.bitmap ?: continue
            var bitmap = normalizeBitmap(decoded)
            if (applyExifOrientation && !outcome.exifApplied) {
                bitmap = applyExifFromBytes(bytes, bitmap)
            }
            bitmap = downscaleToFit(bitmap, target)
            return ArtworkDecodeResult.Success(
                bitmap, format,
                outcome.sourceWidth.takeIf { it > 0 } ?: bitmap.width,
                outcome.sourceHeight.takeIf { it > 0 } ?: bitmap.height
            )
        }
        return when {
            sawOutOfMemory -> ArtworkDecodeResult.Failure(
                ImageDecodeErrorKind.OUT_OF_MEMORY,
                imageDecodeErrorMessage(ImageDecodeErrorKind.OUT_OF_MEMORY, format),
                format
            )
            format == ImageFormat.HEIC || format == ImageFormat.HEIF ||
                format == ImageFormat.AVIF -> ArtworkDecodeResult.Failure(
                ImageDecodeErrorKind.UNSUPPORTED_FORMAT,
                "This device could not decode that ${format.label} image. " +
                    "Convert it to JPEG or PNG (for example by sharing/saving " +
                    "a copy) and try again.",
                format
            )
            format == ImageFormat.UNKNOWN -> ArtworkDecodeResult.Failure(
                ImageDecodeErrorKind.UNSUPPORTED_FORMAT,
                imageDecodeErrorMessage(
                    ImageDecodeErrorKind.UNSUPPORTED_FORMAT, format
                ),
                format
            )
            else -> ArtworkDecodeResult.Failure(
                ImageDecodeErrorKind.CORRUPT,
                imageDecodeErrorMessage(ImageDecodeErrorKind.CORRUPT, format),
                format
            )
        }
    }

    private fun decodeWithImageDecoder(bytes: ByteArray, target: Int): Attempt {
        var sourceWidth = 0
        var sourceHeight = 0
        return try {
            val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                sourceWidth = info.size.width
                sourceHeight = info.size.height
                // Software bitmaps: compress-able, palette-readable, and
                // safe for 10-bit/HDR sources that would otherwise come
                // back as HARDWARE or RGBA_F16.
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setMutableRequired(false)
                // Truncated provider data: keep the partial image instead
                // of failing the whole decode.
                decoder.setOnPartialImageListener { true }
                val (targetW, targetH) = downscaleTarget(
                    info.size.width, info.size.height, target
                )
                if (targetW != info.size.width || targetH != info.size.height) {
                    decoder.setTargetSize(targetW, targetH)
                }
                try {
                    decoder.setTargetColorSpace(
                        ColorSpace.get(ColorSpace.Named.SRGB)
                    )
                } catch (_: Throwable) {
                    // Older API levels without the call: normalizeBitmap
                    // still converts the result to sRGB afterwards.
                }
            }
            // decodeBitmap returns a static first frame for animated
            // GIF/WebP/HEIF sequences and applies EXIF orientation.
            Attempt(bitmap, exifApplied = true, sourceWidth, sourceHeight, false)
        } catch (_: OutOfMemoryError) {
            Attempt(null, true, sourceWidth, sourceHeight, true)
        } catch (_: Exception) {
            Attempt(null, true, sourceWidth, sourceHeight, false)
        }
    }

    private fun decodeWithBitmapFactory(bytes: ByteArray, target: Int): Attempt {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        } catch (_: Exception) {
            return Attempt(null, false, 0, 0, false)
        } catch (_: OutOfMemoryError) {
            return Attempt(null, false, 0, 0, true)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return Attempt(null, false, 0, 0, false)
        }
        var sample = imageDecodeSampleSize(bounds.outWidth, bounds.outHeight, target)
        var sawOutOfMemory = false
        // Retry ladder: sampled -> (OOM: sample harder) / (null but source
        // is modest: unsampled, some vendor codecs reject sampled HEIC).
        val tried = mutableSetOf<Int>()
        while (true) {
            if (!tried.add(sample)) break
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
            }
            val bitmap = try {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            } catch (_: OutOfMemoryError) {
                sawOutOfMemory = true
                if (sample < 64) {
                    sample *= 2
                    continue
                }
                null
            } catch (_: Exception) {
                null
            }
            if (bitmap != null) {
                return Attempt(
                    bitmap, exifApplied = false,
                    bounds.outWidth, bounds.outHeight, false
                )
            }
            val sourcePixels = bounds.outWidth.toLong() * bounds.outHeight.toLong()
            if (sample > 1 && sourcePixels <= 16_777_216L) {
                sample = 1
                continue
            }
            break
        }
        return Attempt(null, false, bounds.outWidth, bounds.outHeight, sawOutOfMemory)
    }

    // ------------------------------------------------------------------
    // Bitmap normalization / orientation / storage encoding
    // ------------------------------------------------------------------

    /** Convert HARDWARE / wide-gamut / float bitmaps to sRGB ARGB_8888. */
    fun normalizeBitmap(bitmap: Bitmap): Bitmap {
        val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
        if (bitmap.config == Bitmap.Config.ARGB_8888 &&
            (bitmap.colorSpace == null || bitmap.colorSpace == srgb)
        ) {
            return bitmap
        }
        val converted = Bitmap.createBitmap(
            bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888, true, srgb
        )
        Canvas(converted).drawBitmap(bitmap, 0f, 0f, null)
        return converted
    }

    fun downscaleToFit(bitmap: Bitmap, targetPx: Int): Bitmap {
        val (targetW, targetH) = downscaleTarget(bitmap.width, bitmap.height, targetPx)
        if (targetW == bitmap.width && targetH == bitmap.height) return bitmap
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }

    /** Apply an EXIF/TIFF orientation value (1-8) to [bitmap]. */
    fun applyOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val transform = exifOrientationTransform(orientation)
        if (transform.isIdentity) return bitmap
        val matrix = Matrix()
        matrix.postScale(
            if (transform.flipHorizontal) -1f else 1f,
            if (transform.flipVertical) -1f else 1f
        )
        if (transform.rotationDegrees != 0) {
            matrix.postRotate(transform.rotationDegrees.toFloat())
        }
        return try {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } catch (_: Exception) {
            bitmap
        } catch (_: OutOfMemoryError) {
            bitmap
        }
    }

    /** EXIF orientation from the already-read bytes; fully guarded. */
    private fun applyExifFromBytes(bytes: ByteArray, bitmap: Bitmap): Bitmap {
        val orientation = try {
            ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
            )
        } catch (_: Exception) {
            return bitmap
        } catch (_: OutOfMemoryError) {
            return bitmap
        }
        return applyOrientation(bitmap, orientation)
    }

    /** True when any pixel is not fully opaque (alpha must be preserved). */
    fun hasVisibleAlpha(bitmap: Bitmap): Boolean {
        if (!bitmap.hasAlpha()) return false
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            for (pixel in row) {
                if ((pixel ushr 24) < 0xFF) return true
            }
        }
        return false
    }

    /**
     * Encode for app storage: PNG when transparency is real, otherwise
     * JPEG quality 90. Throws [ImageDecodeException] on encode failure.
     */
    fun encodeForStorage(bitmap: Bitmap): ByteArray {
        val normalized = normalizeBitmap(bitmap)
        val output = ByteArrayOutputStream()
        val format = if (hasVisibleAlpha(normalized)) {
            Bitmap.CompressFormat.PNG
        } else {
            Bitmap.CompressFormat.JPEG
        }
        if (!normalized.compress(format, 90, output)) {
            throw ImageDecodeException(
                ImageDecodeErrorKind.CORRUPT,
                detail = "That image decoded but could not be saved. Try another image."
            )
        }
        return output.toByteArray()
    }

    /**
     * Replace [target] with [bytes] atomically: write a temp file in the
     * same directory, fsync, rename over the target. On any failure the
     * previous file is left untouched and false is returned.
     */
    fun writeAtomically(target: File, bytes: ByteArray): Boolean {
        val directory = target.parentFile ?: return false
        val temp = File(directory, target.name + ".tmp")
        return try {
            FileOutputStream(temp).use { out ->
                out.write(bytes)
                out.flush()
                try {
                    out.fd.sync()
                } catch (_: Exception) {
                    // fsync is best-effort on some filesystems.
                }
            }
            if (temp.renameTo(target)) {
                true
            } else {
                temp.delete()
                false
            }
        } catch (_: Exception) {
            try {
                temp.delete()
            } catch (_: Exception) {
            }
            false
        }
    }
}

// ---------------------------------------------------------------------------
// SVG rasterizer (Android Canvas over the pure parsed document)
// ---------------------------------------------------------------------------

private fun SvgMatrix.toAndroidMatrix(): Matrix = Matrix().apply {
    setValues(floatArrayOf(a, c, e, b, d, f, 0f, 0f, 1f))
}

private fun rasterizeSvg(bytes: ByteArray, targetPx: Int): Triple<Bitmap, Int, Int> {
    val document = parseSvgDocument(decodeSvgText(bytes))
    val aspect = document.aspectRatio
    val outWidth: Int
    val outHeight: Int
    if (aspect >= 1f) {
        outWidth = targetPx
        outHeight = max(1, (targetPx / aspect).roundToInt())
    } else {
        outHeight = targetPx
        outWidth = max(1, (targetPx * aspect).roundToInt())
    }
    val bitmap = Bitmap.createBitmap(
        outWidth, outHeight, Bitmap.Config.ARGB_8888
    )
    val canvas = Canvas(bitmap)

    // Map SVG user units to output pixels.
    val viewMatrix = Matrix()
    val viewBox = document.viewBox
    if (viewBox != null) {
        val scaleX = outWidth / viewBox.width
        val scaleY = outHeight / viewBox.height
        if (document.stretchToFit) {
            viewMatrix.postTranslate(-viewBox.minX, -viewBox.minY)
            viewMatrix.postScale(scaleX, scaleY)
        } else {
            val scale = minOf(scaleX, scaleY)
            val offsetX = (outWidth - viewBox.width * scale) / 2f
            val offsetY = (outHeight - viewBox.height * scale) / 2f
            viewMatrix.postTranslate(-viewBox.minX, -viewBox.minY)
            viewMatrix.postScale(scale, scale)
            viewMatrix.postTranslate(offsetX, offsetY)
        }
    } else {
        val intrinsicW = document.width ?: outWidth.toFloat()
        val intrinsicH = document.height ?: outHeight.toFloat()
        if (intrinsicW > 0f && intrinsicH > 0f) {
            viewMatrix.postScale(outWidth / intrinsicW, outHeight / intrinsicH)
        }
    }

    for (element in document.elements) {
        val path = svgElementPath(element) ?: continue
        canvas.save()
        canvas.concat(viewMatrix)
        canvas.concat(element.transform.toAndroidMatrix())
        val bounds = RectF()
        path.computeBounds(bounds, true)
        val style = element.style
        // Fill first, then stroke (SVG painting order).
        if (style.fill != SvgPaint.None) {
            val paint = svgPaint(
                style.fill, style.opacity * style.fillOpacity,
                bounds, document
            )
            if (paint != null) {
                paint.style = Paint.Style.FILL
                canvas.drawPath(path, paint)
            }
        }
        if (style.stroke != SvgPaint.None && style.strokeWidth > 0f) {
            val paint = svgPaint(
                style.stroke, style.opacity * style.strokeOpacity,
                bounds, document
            )
            if (paint != null) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = style.strokeWidth
                paint.strokeCap = when (style.lineCap) {
                    "round" -> Paint.Cap.ROUND
                    "square" -> Paint.Cap.SQUARE
                    else -> Paint.Cap.BUTT
                }
                paint.strokeJoin = when (style.lineJoin) {
                    "round" -> Paint.Join.ROUND
                    "bevel" -> Paint.Join.BEVEL
                    else -> Paint.Join.MITER
                }
                canvas.drawPath(path, paint)
            }
        }
        canvas.restore()
    }

    val sourceWidth = (viewBox?.width ?: document.width ?: outWidth.toFloat())
        .roundToInt().coerceAtLeast(1)
    val sourceHeight = (viewBox?.height ?: document.height ?: outHeight.toFloat())
        .roundToInt().coerceAtLeast(1)
    return Triple(bitmap, sourceWidth, sourceHeight)
}

private fun svgElementPath(element: SvgElement): Path? {
    val path = Path()
    if (element.style.fillRuleEvenOdd) {
        path.fillType = Path.FillType.EVEN_ODD
    }
    when (element) {
        is SvgElement.PathEl -> {
            var cx = 0f
            var cy = 0f
            for (command in element.commands) {
                when (command) {
                    is SvgPathCommand.MoveTo -> {
                        path.moveTo(command.x, command.y)
                        cx = command.x; cy = command.y
                    }
                    is SvgPathCommand.LineTo -> {
                        path.lineTo(command.x, command.y)
                        cx = command.x; cy = command.y
                    }
                    is SvgPathCommand.CubicTo -> {
                        path.cubicTo(
                            command.x1, command.y1, command.x2, command.y2,
                            command.x, command.y
                        )
                        cx = command.x; cy = command.y
                    }
                    is SvgPathCommand.QuadTo -> {
                        path.quadTo(command.x1, command.y1, command.x, command.y)
                        cx = command.x; cy = command.y
                    }
                    is SvgPathCommand.ArcTo -> {
                        for (cubic in svgArcToCubics(
                            cx, cy, command.rx, command.ry,
                            command.rotationDegrees, command.largeArc,
                            command.sweep, command.x, command.y
                        )) {
                            path.cubicTo(
                                cubic.x1, cubic.y1, cubic.x2, cubic.y2,
                                cubic.x, cubic.y
                            )
                        }
                        cx = command.x; cy = command.y
                    }
                    SvgPathCommand.Close -> path.close()
                }
            }
        }
        is SvgElement.RectEl -> {
            val rect = RectF(
                element.x, element.y,
                element.x + element.width, element.y + element.height
            )
            if (element.rx > 0f || element.ry > 0f) {
                path.addRoundRect(rect, element.rx, element.ry, Path.Direction.CW)
            } else {
                path.addRect(rect, Path.Direction.CW)
            }
        }
        is SvgElement.CircleEl ->
            path.addCircle(element.cx, element.cy, element.r, Path.Direction.CW)
        is SvgElement.EllipseEl -> path.addOval(
            RectF(
                element.cx - element.rx, element.cy - element.ry,
                element.cx + element.rx, element.cy + element.ry
            ),
            Path.Direction.CW
        )
        is SvgElement.LineEl -> {
            path.moveTo(element.x1, element.y1)
            path.lineTo(element.x2, element.y2)
        }
        is SvgElement.PolyEl -> {
            element.points.forEachIndexed { index, point ->
                if (index == 0) {
                    path.moveTo(point.first, point.second)
                } else {
                    path.lineTo(point.first, point.second)
                }
            }
            if (element.closed) path.close()
        }
    }
    return if (path.isEmpty) null else path
}

private fun svgPaint(
    paint: SvgPaint,
    alpha: Float,
    bounds: RectF,
    document: SvgDocument
): Paint? {
    val result = Paint(Paint.ANTI_ALIAS_FLAG)
    result.alpha = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
    when (paint) {
        SvgPaint.None -> return null
        is SvgPaint.Solid -> result.color = paint.argb
        is SvgPaint.Gradient -> {
            val gradient = document.gradients[paint.id]
            if (gradient == null || gradient.stops.isEmpty()) {
                val fallback = paint.fallbackArgb ?: return null
                result.color = fallback
                return result
            }
            val stops = if (gradient.stops.size == 1) {
                listOf(gradient.stops[0], gradient.stops[0].copy(offset = 1f))
            } else {
                gradient.stops
            }
            val colors = stops.map { it.argb }.toIntArray()
            val positions = stops.map { it.offset }.toFloatArray()
            val shader: LinearGradient
            if (gradient.userSpace) {
                shader = LinearGradient(
                    gradient.x1, gradient.y1, gradient.x2, gradient.y2,
                    colors, positions, Shader.TileMode.CLAMP
                )
                if (gradient.transform != SvgMatrix.IDENTITY) {
                    shader.setLocalMatrix(gradient.transform.toAndroidMatrix())
                }
            } else {
                if (bounds.width() <= 0f || bounds.height() <= 0f) {
                    result.color = stops.first().argb
                    return result
                }
                shader = LinearGradient(
                    bounds.left + gradient.x1 * bounds.width(),
                    bounds.top + gradient.y1 * bounds.height(),
                    bounds.left + gradient.x2 * bounds.width(),
                    bounds.top + gradient.y2 * bounds.height(),
                    colors, positions, Shader.TileMode.CLAMP
                )
                if (gradient.transform != SvgMatrix.IDENTITY) {
                    // gradientTransform is expressed in bounding-box space.
                    val local = SvgMatrix.translate(bounds.left, bounds.top) *
                        SvgMatrix.scale(bounds.width(), bounds.height()) *
                        gradient.transform *
                        SvgMatrix.scale(1f / bounds.width(), 1f / bounds.height()) *
                        SvgMatrix.translate(-bounds.left, -bounds.top)
                    shader.setLocalMatrix(local.toAndroidMatrix())
                }
            }
            result.shader = shader
        }
    }
    // Paint.alpha was set before color/shader; re-apply so setting color
    // (which carries its own alpha) does not lose element opacity. For
    // solid colors the two alphas multiply.
    if (paint is SvgPaint.Solid) {
        val colorAlpha = (paint.argb ushr 24) and 0xFF
        result.alpha = (colorAlpha * alpha.coerceIn(0f, 1f)).roundToInt()
    } else {
        result.alpha = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
    }
    return result
}
