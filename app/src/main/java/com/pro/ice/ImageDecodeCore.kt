package com.pro.ice

import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Robust artwork image decoding (v2.10) — pure logic, no Android types.
 *
 * Why this exists: the v2.8.3 chooser opened the picker URI three separate
 * times (bounds, sampled decode, EXIF) and relied on BitmapFactory alone.
 * On the Samsung Galaxy M16 (Android 16) that still reported "image format
 * could not be decoded" for valid images. Likely failure modes, all fixed
 * by the pipeline in ImageDecode.kt built on this core:
 *
 *  - BitmapFactory's HEIC/HEIF/10-bit support is vendor-dependent; Samsung
 *    HEIC (and HDR gain-map / wide-gamut JPEGs) often fail or mis-decode
 *    there while ImageDecoder (API 28+) handles them. We now try BOTH
 *    decoders over one in-memory copy of the bytes before failing.
 *  - Provider streams (Photo Picker, Samsung Gallery, cloud-backed media)
 *    are not reliably re-openable or seekable; a second/third open can
 *    return a truncated stream or throw. Bytes are read exactly once.
 *  - Animated GIF/WebP/HEIF sequences and 10-bit sources can produce
 *    HARDWARE / RGBA_F16 bitmaps that Bitmap.compress rejects; decoding
 *    forces a software allocator and normalizes to sRGB ARGB_8888.
 *  - SVG and TIFF are not decodable by either platform decoder at all;
 *    they get real (documented-subset) pure-Kotlin decoders here.
 *  - Every failure used to collapse into one generic message. Failures are
 *    now classified (unreadable / too large / unsupported format X /
 *    unsupported feature / corrupt / out of memory) with specific text.
 */

/** Hard cap on a picked source image, checked while streaming it in. */
const val MAX_IMAGE_SOURCE_BYTES: Long = 64L * 1024 * 1024

/** Image formats recognized from magic bytes, whether decodable or not. */
enum class ImageFormat(val label: String, val mimeType: String?, val decodable: Boolean) {
    JPEG("JPEG", "image/jpeg", true),
    PNG("PNG", "image/png", true),
    WEBP("WebP", "image/webp", true),
    GIF("GIF", "image/gif", true),
    BMP("BMP", "image/bmp", true),
    HEIC("HEIC", "image/heic", true),
    HEIF("HEIF", "image/heif", true),
    AVIF("AVIF", "image/avif", true),
    TIFF("TIFF", "image/tiff", true),
    SVG("SVG", "image/svg+xml", true),
    JPEG_XL("JPEG XL", "image/jxl", false),
    PSD("Photoshop PSD", "image/vnd.adobe.photoshop", false),
    ICO("ICO icon", "image/x-icon", false),
    UNKNOWN("unknown format", null, false)
}

/** Classification of an artwork decode failure, for specific user text. */
enum class ImageDecodeErrorKind {
    /** URI could not be opened/read (permission, provider gone, I/O). */
    UNREADABLE,

    /** Source exceeds [MAX_IMAGE_SOURCE_BYTES] or sane pixel limits. */
    TOO_LARGE,

    /** Recognized (or unrecognized) format ICE cannot decode at all. */
    UNSUPPORTED_FORMAT,

    /** Supported format using a feature outside the decoder subset. */
    UNSUPPORTED_FEATURE,

    /** Bytes claim a supported format but are truncated/damaged. */
    CORRUPT,

    /** Decoding ran out of memory even after extra downsampling. */
    OUT_OF_MEMORY
}

/** User-facing message for a classified decode failure. */
fun imageDecodeErrorMessage(
    kind: ImageDecodeErrorKind,
    format: ImageFormat = ImageFormat.UNKNOWN,
    detail: String? = null
): String = when (kind) {
    ImageDecodeErrorKind.UNREADABLE ->
        "That image could not be read — access may have expired or the " +
            "provider refused it. Pick the image again."
    ImageDecodeErrorKind.TOO_LARGE ->
        "That image is larger than 64 MB, the largest ICE can import. " +
            "Try a smaller copy."
    ImageDecodeErrorKind.UNSUPPORTED_FORMAT ->
        if (format == ImageFormat.UNKNOWN) {
            "That file is not a recognized image (JPEG, PNG, WebP, GIF, BMP, " +
                "HEIC, HEIF, AVIF, TIFF or SVG). Try a different file."
        } else {
            "${format.label} images cannot be decoded on this device. " +
                "Convert it to JPEG, PNG or WebP and try again."
        }
    ImageDecodeErrorKind.UNSUPPORTED_FEATURE ->
        detail ?: "That ${format.label} image uses a feature ICE cannot decode yet."
    ImageDecodeErrorKind.CORRUPT ->
        "That ${format.label} image appears to be damaged or incomplete " +
            "and could not be decoded. Try a different copy."
    ImageDecodeErrorKind.OUT_OF_MEMORY ->
        "That image is too large to process on this device. Try a smaller image."
}

/** Pure decode failure carrying its classification. */
class ImageDecodeException(
    val kind: ImageDecodeErrorKind,
    val format: ImageFormat = ImageFormat.UNKNOWN,
    val detail: String? = null
) : Exception(imageDecodeErrorMessage(kind, format, detail))

/**
 * Sniff the real format from magic bytes — never trust the provider MIME
 * type (Samsung Gallery and cloud providers report generic or wrong types,
 * and a ".jpg" can really be HEIC). Covers JPEG/PNG/WebP/GIF/BMP, the
 * ISO-BMFF family (HEIC/HEIF/AVIF via major + compatible ftyp brands),
 * TIFF/BigTIFF, SVG (XML text), plus a few recognized-but-unsupported
 * formats so the error can name them.
 */
fun sniffImageFormat(bytes: ByteArray): ImageFormat {
    fun startsWith(vararg prefix: Int): Boolean =
        bytes.size >= prefix.size &&
            prefix.indices.all { (bytes[it].toInt() and 0xFF) == prefix[it] }
    fun ascii(from: Int, text: String): Boolean =
        bytes.size >= from + text.length &&
            text.indices.all { bytes[from + it] == text[it].code.toByte() }

    return when {
        bytes.isEmpty() -> ImageFormat.UNKNOWN
        startsWith(0xFF, 0xD8, 0xFF) -> ImageFormat.JPEG
        startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> ImageFormat.PNG
        ascii(0, "GIF87a") || ascii(0, "GIF89a") -> ImageFormat.GIF
        ascii(0, "RIFF") && ascii(8, "WEBP") -> ImageFormat.WEBP
        // TIFF little/big endian, including BigTIFF (magic 43).
        startsWith(0x49, 0x49, 0x2A, 0x00) || startsWith(0x4D, 0x4D, 0x00, 0x2A) ||
            startsWith(0x49, 0x49, 0x2B, 0x00) || startsWith(0x4D, 0x4D, 0x00, 0x2B) ->
            ImageFormat.TIFF
        ascii(0, "8BPS") -> ImageFormat.PSD
        startsWith(0x00, 0x00, 0x01, 0x00) || startsWith(0x00, 0x00, 0x02, 0x00) ->
            ImageFormat.ICO
        startsWith(0xFF, 0x0A) -> ImageFormat.JPEG_XL
        ascii(4, "ftyp") -> sniffBmffBrand(bytes)
        ascii(0, "BM") && bytes.size >= 26 -> ImageFormat.BMP
        looksLikeSvg(bytes) -> ImageFormat.SVG
        else -> ImageFormat.UNKNOWN
    }
}

private fun sniffBmffBrand(bytes: ByteArray): ImageFormat {
    fun brandAt(offset: Int): String? =
        if (bytes.size >= offset + 4) {
            String(bytes, offset, 4, Charsets.US_ASCII)
        } else {
            null
        }
    val boxSize = if (bytes.size >= 4) {
        ((bytes[0].toInt() and 0xFF) shl 24) or ((bytes[1].toInt() and 0xFF) shl 16) or
            ((bytes[2].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)
    } else {
        0
    }
    val brands = mutableListOf<String>()
    brandAt(8)?.let { brands += it }
    // Compatible brands follow the minor version, inside the ftyp box.
    val limit = if (boxSize in 16..bytes.size) boxSize else min(bytes.size, 64)
    var offset = 16
    while (offset + 4 <= limit) {
        brandAt(offset)?.let { brands += it }
        offset += 4
    }
    return when {
        brands.any { it == "avif" || it == "avis" || it == "avci" } -> ImageFormat.AVIF
        brands.any {
            it == "heic" || it == "heix" || it == "hevc" || it == "heim" ||
                it == "heis" || it == "hevm" || it == "hevs"
        } -> ImageFormat.HEIC
        brands.any {
            it == "mif1" || it == "mif2" || it == "mif3" || it == "msf1" ||
                it == "miaf" || it == "MiHE" || it == "MiHB"
        } -> ImageFormat.HEIF
        brands.any { it == "jxl " || it == "jxll" } -> ImageFormat.JPEG_XL
        else -> ImageFormat.UNKNOWN
    }
}

/** SVG is XML text: optional BOM/prolog/doctype/comments, then an <svg> tag. */
fun looksLikeSvg(bytes: ByteArray): Boolean {
    val text = decodeSvgHead(bytes) ?: return false
    var rest = text.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
    // Skip XML prolog, processing instructions, comments and doctype.
    while (true) {
        rest = when {
            rest.startsWith("<?") -> {
                val end = rest.indexOf("?>")
                if (end < 0) return false
                rest.substring(end + 2).trimStart()
            }
            rest.startsWith("<!--") -> {
                val end = rest.indexOf("-->")
                if (end < 0) return false
                rest.substring(end + 3).trimStart()
            }
            rest.startsWith("<!DOCTYPE", ignoreCase = true) -> {
                val end = rest.indexOf('>')
                if (end < 0) return false
                rest.substring(end + 1).trimStart()
            }
            else -> break
        }
    }
    if (!rest.startsWith("<")) return false
    val tag = rest.drop(1).takeWhile { it.isLetterOrDigit() || it == ':' || it == '-' || it == '_' }
    val local = tag.substringAfterLast(':')
    if (!local.equals("svg", ignoreCase = true)) return false
    val after = rest.getOrNull(1 + tag.length)
    return after == null || after.isWhitespace() || after == '>' || after == '/'
}

private fun decodeSvgHead(bytes: ByteArray): String? {
    if (bytes.size < 4) return null
    return try {
        when {
            // UTF-16 LE / BE with BOM.
            (bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xFF) == 0xFE ->
                String(bytes, 0, min(bytes.size, 8192), Charsets.UTF_16LE)
            (bytes[0].toInt() and 0xFF) == 0xFE && (bytes[1].toInt() and 0xFF) == 0xFF ->
                String(bytes, 0, min(bytes.size, 8192), Charsets.UTF_16BE)
            else -> String(bytes, 0, min(bytes.size, 8192), Charsets.UTF_8)
        }
    } catch (_: Exception) {
        null
    }
}

/** Decode SVG bytes to text honoring UTF-8/UTF-16 BOMs (default UTF-8). */
fun decodeSvgText(bytes: ByteArray): String = when {
    bytes.size >= 2 &&
        (bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xFF) == 0xFE ->
        String(bytes, Charsets.UTF_16LE).trimStart('\uFEFF')
    bytes.size >= 2 &&
        (bytes[0].toInt() and 0xFF) == 0xFE && (bytes[1].toInt() and 0xFF) == 0xFF ->
        String(bytes, Charsets.UTF_16BE).trimStart('\uFEFF')
    else -> String(bytes, Charsets.UTF_8).trimStart('\uFEFF')
}

/**
 * Read a stream exactly once, enforcing [maxBytes] while reading so an
 * oversized or endless provider stream cannot exhaust memory first.
 * Throws [ImageDecodeException] TOO_LARGE / CORRUPT (empty).
 */
fun readBytesCapped(input: InputStream, maxBytes: Long = MAX_IMAGE_SOURCE_BYTES): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        if (read == 0) continue
        total += read
        if (total > maxBytes) {
            throw ImageDecodeException(ImageDecodeErrorKind.TOO_LARGE)
        }
        output.write(buffer, 0, read)
    }
    val bytes = output.toByteArray()
    if (bytes.isEmpty()) {
        throw ImageDecodeException(
            ImageDecodeErrorKind.CORRUPT,
            detail = "That file is empty (0 bytes), so there is no image to import."
        )
    }
    return bytes
}

/**
 * Power-of-two sample size for decoding a width×height source toward
 * [targetPx] (longest side). Unlike a both-sides rule, extreme panoramas
 * still sample down (20000×500 toward 1024 samples ×16, not ×1), and the
 * sampled pixel count is capped so a huge square cannot OOM the decode.
 */
fun imageDecodeSampleSize(width: Int, height: Int, targetPx: Int): Int {
    if (width <= 0 || height <= 0 || targetPx <= 0) return 1
    val longest = max(width, height)
    var sample = 1
    while (sample < 64 && longest / (sample * 2) >= targetPx) sample *= 2
    while (sample < 64 &&
        (width / sample).toLong() * (height / sample).toLong() > 16_777_216L
    ) {
        sample *= 2
    }
    return sample
}

/** Target size for a decode that must fit [targetPx] on its longest side. */
fun imageDecodeTargetSize(width: Int, height: Int, targetPx: Int): Pair<Int, Int> =
    downscaleTarget(width, height, targetPx)

/**
 * EXIF orientation correction as scale-then-rotate: apply the flips first,
 * then rotate clockwise by [rotationDegrees]. Covers all 8 orientations,
 * including transpose (5) and transverse (7) which the old code ignored.
 */
data class OrientationTransform(
    val rotationDegrees: Int,
    val flipHorizontal: Boolean,
    val flipVertical: Boolean
) {
    val isIdentity: Boolean
        get() = rotationDegrees == 0 && !flipHorizontal && !flipVertical

    /** True when width/height swap after correction (90°/270° family). */
    val swapsDimensions: Boolean get() = rotationDegrees % 180 != 0
}

fun exifOrientationTransform(orientation: Int): OrientationTransform = when (orientation) {
    2 -> OrientationTransform(0, flipHorizontal = true, flipVertical = false)
    3 -> OrientationTransform(180, flipHorizontal = false, flipVertical = false)
    4 -> OrientationTransform(0, flipHorizontal = false, flipVertical = true)
    // Transpose = flip vertical, then rotate 90° clockwise.
    5 -> OrientationTransform(90, flipHorizontal = false, flipVertical = true)
    6 -> OrientationTransform(90, flipHorizontal = false, flipVertical = false)
    // Transverse = flip horizontal, then rotate 90° clockwise.
    7 -> OrientationTransform(90, flipHorizontal = true, flipVertical = false)
    8 -> OrientationTransform(270, flipHorizontal = false, flipVertical = false)
    else -> OrientationTransform(0, flipHorizontal = false, flipVertical = false)
}

// ---------------------------------------------------------------------------
// SVG subset decoder (pure). Supported: path (M/L/H/V/C/S/Q/T/A/Z, absolute
// and relative, implicit repeats), rect/circle/ellipse/line/polyline/
// polygon, g/a/switch/use, transforms (translate/scale/rotate/skew/matrix),
// fill/stroke/opacity/fill-opacity/stroke-opacity/stroke-width/fill-rule,
// presentation attributes + inline style, named/hex/rgb()/hsl() colors,
// linearGradient fills (objectBoundingBox + userSpaceOnUse, gradient
// transform, href inheritance), viewBox + preserveAspectRatio="none".
// NOT supported (ignored, and named in the error if nothing renders):
// text, raster <image>, filters, masks, clip paths, patterns, radial
// gradients, CSS stylesheets/classes, animation, external references.
// ---------------------------------------------------------------------------

/** Affine matrix: x' = a·x + c·y + e, y' = b·x + d·y + f (SVG order). */
data class SvgMatrix(
    val a: Float, val b: Float, val c: Float,
    val d: Float, val e: Float, val f: Float
) {
    /** Composition: result applies [other] first, then this matrix. */
    operator fun times(other: SvgMatrix): SvgMatrix = SvgMatrix(
        a = a * other.a + c * other.b,
        b = b * other.a + d * other.b,
        c = a * other.c + c * other.d,
        d = b * other.c + d * other.d,
        e = a * other.e + c * other.f + e,
        f = b * other.e + d * other.f + f
    )

    fun mapX(x: Float, y: Float): Float = a * x + c * y + e
    fun mapY(x: Float, y: Float): Float = b * x + d * y + f

    companion object {
        val IDENTITY = SvgMatrix(1f, 0f, 0f, 1f, 0f, 0f)
        fun translate(tx: Float, ty: Float) = SvgMatrix(1f, 0f, 0f, 1f, tx, ty)
        fun scale(sx: Float, sy: Float) = SvgMatrix(sx, 0f, 0f, sy, 0f, 0f)
        fun rotate(degrees: Float): SvgMatrix {
            val rad = Math.toRadians(degrees.toDouble())
            val cos = kotlin.math.cos(rad).toFloat()
            val sin = kotlin.math.sin(rad).toFloat()
            // Clockwise in SVG's y-down coordinate system.
            return SvgMatrix(cos, sin, -sin, cos, 0f, 0f)
        }
    }
}

sealed interface SvgPaint {
    data object None : SvgPaint
    data class Solid(val argb: Int) : SvgPaint
    data class Gradient(val id: String, val fallbackArgb: Int? = null) : SvgPaint
}

data class SvgStyle(
    val fill: SvgPaint = SvgPaint.Solid(0xFF000000.toInt()),
    val stroke: SvgPaint = SvgPaint.None,
    val fillOpacity: Float = 1f,
    val strokeOpacity: Float = 1f,
    /** Accumulated element/group opacity, 0..1. */
    val opacity: Float = 1f,
    val strokeWidth: Float = 1f,
    val fillRuleEvenOdd: Boolean = false,
    val lineCap: String = "butt",
    val lineJoin: String = "miter",
    val currentColorArgb: Int = 0xFF000000.toInt()
)

sealed interface SvgPathCommand {
    data class MoveTo(val x: Float, val y: Float) : SvgPathCommand
    data class LineTo(val x: Float, val y: Float) : SvgPathCommand
    data class CubicTo(
        val x1: Float, val y1: Float, val x2: Float, val y2: Float,
        val x: Float, val y: Float
    ) : SvgPathCommand
    data class QuadTo(
        val x1: Float, val y1: Float, val x: Float, val y: Float
    ) : SvgPathCommand
    data class ArcTo(
        val rx: Float, val ry: Float, val rotationDegrees: Float,
        val largeArc: Boolean, val sweep: Boolean, val x: Float, val y: Float
    ) : SvgPathCommand
    data object Close : SvgPathCommand
}

sealed interface SvgElement {
    val style: SvgStyle
    val transform: SvgMatrix

    data class PathEl(
        val commands: List<SvgPathCommand>,
        override val style: SvgStyle,
        override val transform: SvgMatrix
    ) : SvgElement

    data class RectEl(
        val x: Float, val y: Float, val width: Float, val height: Float,
        val rx: Float, val ry: Float,
        override val style: SvgStyle,
        override val transform: SvgMatrix
    ) : SvgElement

    data class CircleEl(
        val cx: Float, val cy: Float, val r: Float,
        override val style: SvgStyle,
        override val transform: SvgMatrix
    ) : SvgElement

    data class EllipseEl(
        val cx: Float, val cy: Float, val rx: Float, val ry: Float,
        override val style: SvgStyle,
        override val transform: SvgMatrix
    ) : SvgElement

    data class LineEl(
        val x1: Float, val y1: Float, val x2: Float, val y2: Float,
        override val style: SvgStyle,
        override val transform: SvgMatrix
    ) : SvgElement

    data class PolyEl(
        val points: List<Pair<Float, Float>>,
        val closed: Boolean,
        override val style: SvgStyle,
        override val transform: SvgMatrix
    ) : SvgElement
}

data class SvgGradientStop(val offset: Float, val argb: Int)

data class SvgLinearGradient(
    val id: String,
    val x1: Float, val y1: Float, val x2: Float, val y2: Float,
    val userSpace: Boolean,
    val transform: SvgMatrix,
    val stops: List<SvgGradientStop>
)

data class SvgViewBox(val minX: Float, val minY: Float, val width: Float, val height: Float)

data class SvgDocument(
    val viewBox: SvgViewBox?,
    val width: Float?,
    val height: Float?,
    val stretchToFit: Boolean,
    val elements: List<SvgElement>,
    val gradients: Map<String, SvgLinearGradient>,
    /** Elements skipped as outside the supported subset (text, image...). */
    val unsupportedCount: Int
) {
    /** Intrinsic aspect ratio (width/height), defaulting to square. */
    val aspectRatio: Float
        get() {
            val w = viewBox?.width ?: width
            val h = viewBox?.height ?: height
            return if (w != null && h != null && w > 0f && h > 0f) w / h else 1f
        }
}

private val SVG_NAMED_COLORS: Map<String, Int> = mapOf(
    "black" to 0xFF000000.toInt(), "silver" to 0xFFC0C0C0.toInt(),
    "gray" to 0xFF808080.toInt(), "grey" to 0xFF808080.toInt(),
    "white" to 0xFFFFFFFF.toInt(), "maroon" to 0xFF800000.toInt(),
    "red" to 0xFFFF0000.toInt(), "purple" to 0xFF800080.toInt(),
    "fuchsia" to 0xFFFF00FF.toInt(), "magenta" to 0xFFFF00FF.toInt(),
    "green" to 0xFF008000.toInt(), "lime" to 0xFF00FF00.toInt(),
    "olive" to 0xFF808000.toInt(), "yellow" to 0xFFFFFF00.toInt(),
    "navy" to 0xFF000080.toInt(), "blue" to 0xFF0000FF.toInt(),
    "teal" to 0xFF008080.toInt(), "aqua" to 0xFF00FFFF.toInt(),
    "cyan" to 0xFF00FFFF.toInt(), "orange" to 0xFFFFA500.toInt(),
    "pink" to 0xFFFFC0CB.toInt(), "brown" to 0xFFA52A2A.toInt(),
    "gold" to 0xFFFFD700.toInt(), "beige" to 0xFFF5F5DC.toInt(),
    "ivory" to 0xFFFFFFF0.toInt(), "coral" to 0xFFFF7F50.toInt(),
    "salmon" to 0xFFFA8072.toInt(), "khaki" to 0xFFF0E68C.toInt(),
    "lavender" to 0xFFE6E6FA.toInt(), "turquoise" to 0xFF40E0D0.toInt(),
    "violet" to 0xFFEE82EE.toInt(), "indigo" to 0xFF4B0082.toInt(),
    "crimson" to 0xFFDC143C.toInt(), "transparent" to 0x00000000,
    "darkgray" to 0xFFA9A9A9.toInt(), "darkgrey" to 0xFFA9A9A9.toInt(),
    "lightgray" to 0xFFD3D3D3.toInt(), "lightgrey" to 0xFFD3D3D3.toInt(),
    "darkblue" to 0xFF00008B.toInt(), "darkgreen" to 0xFF006400.toInt(),
    "darkred" to 0xFF8B0000.toInt(), "skyblue" to 0xFF87CEEB.toInt(),
    "steelblue" to 0xFF4682B4.toInt(), "seagreen" to 0xFF2E8B57.toInt(),
    "slategray" to 0xFF708090.toInt(), "slategrey" to 0xFF708090.toInt(),
    "royalblue" to 0xFF4169E1.toInt(), "forestgreen" to 0xFF228B22.toInt(),
    "tomato" to 0xFFFF6347.toInt(), "orchid" to 0xFFDA70D6.toInt(),
    "plum" to 0xFFDDA0DD.toInt(), "tan" to 0xFFD2B48C.toInt(),
    "wheat" to 0xFFF5DEB3.toInt(), "snow" to 0xFFFFFAFA.toInt(),
    "azure" to 0xFFF0FFFF.toInt(), "mintcream" to 0xFFF5FFFA.toInt(),
    "hotpink" to 0xFFFF69B4.toInt(), "deeppink" to 0xFFFF1493.toInt(),
    "limegreen" to 0xFF32CD32.toInt(), "mediumblue" to 0xFF0000CD.toInt(),
    "midnightblue" to 0xFF191970.toInt(), "dimgray" to 0xFF696969.toInt(),
    "dimgrey" to 0xFF696969.toInt(), "firebrick" to 0xFFB22222.toInt(),
    "goldenrod" to 0xFFDAA520.toInt(), "chocolate" to 0xFFD2691E.toInt()
)

/** Parse a CSS/SVG color to packed ARGB, or null when unrecognized. */
fun parseSvgColorArgb(raw: String?): Int? {
    val value = raw?.trim()?.lowercase() ?: return null
    if (value.isEmpty() || value == "none" || value == "inherit") return null
    SVG_NAMED_COLORS[value]?.let { return it }
    if (value.startsWith("#")) {
        val hex = value.drop(1)
        if (!hex.all { it in '0'..'9' || it in 'a'..'f' }) return null
        return when (hex.length) {
            3 -> {
                val r = hex[0].digitToInt(16) * 17
                val g = hex[1].digitToInt(16) * 17
                val b = hex[2].digitToInt(16) * 17
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            4 -> {
                val r = hex[0].digitToInt(16) * 17
                val g = hex[1].digitToInt(16) * 17
                val b = hex[2].digitToInt(16) * 17
                val a = hex[3].digitToInt(16) * 17
                (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            6 -> (0xFF shl 24) or (hex.toIntOrNull(16) ?: return null)
            8 -> {
                // CSS #RRGGBBAA.
                val v = hex.toLongOrNull(16) ?: return null
                val r = ((v shr 24) and 0xFF).toInt()
                val g = ((v shr 16) and 0xFF).toInt()
                val b = ((v shr 8) and 0xFF).toInt()
                val a = (v and 0xFF).toInt()
                (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            else -> null
        }
    }
    val fn = Regex("""^(rgba?|hsla?)\((.*)\)$""").matchEntire(value) ?: return null
    val parts = fn.groupValues[2]
        .replace('/', ',')
        .split(',', ' ', '\t')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    fun channel(token: String): Int? =
        if (token.endsWith("%")) {
            token.dropLast(1).toFloatOrNull()?.let { (it * 255f / 100f).roundToInt() }
        } else {
            token.toFloatOrNull()?.roundToInt()
        }?.coerceIn(0, 255)
    fun alpha(token: String?): Int = when {
        token == null -> 255
        token.endsWith("%") ->
            ((token.dropLast(1).toFloatOrNull() ?: 100f) * 255f / 100f)
                .roundToInt().coerceIn(0, 255)
        else -> ((token.toFloatOrNull() ?: 1f) * 255f).roundToInt().coerceIn(0, 255)
    }
    return when (fn.groupValues[1]) {
        "rgb", "rgba" -> {
            if (parts.size < 3) return null
            val r = channel(parts[0]) ?: return null
            val g = channel(parts[1]) ?: return null
            val b = channel(parts[2]) ?: return null
            (alpha(parts.getOrNull(3)) shl 24) or (r shl 16) or (g shl 8) or b
        }
        else -> { // hsl / hsla
            if (parts.size < 3) return null
            val h = ((parts[0].removeSuffix("deg").toFloatOrNull() ?: return null) % 360f + 360f) % 360f
            val s = (parts[1].removeSuffix("%").toFloatOrNull() ?: return null) / 100f
            val l = (parts[2].removeSuffix("%").toFloatOrNull() ?: return null) / 100f
            val c = (1f - abs(2f * l - 1f)) * s.coerceIn(0f, 1f)
            val x = c * (1f - abs((h / 60f) % 2f - 1f))
            val m = l - c / 2f
            val (r1, g1, b1) = when {
                h < 60f -> Triple(c, x, 0f)
                h < 120f -> Triple(x, c, 0f)
                h < 180f -> Triple(0f, c, x)
                h < 240f -> Triple(0f, x, c)
                h < 300f -> Triple(x, 0f, c)
                else -> Triple(c, 0f, x)
            }
            val r = ((r1 + m) * 255f).roundToInt().coerceIn(0, 255)
            val g = ((g1 + m) * 255f).roundToInt().coerceIn(0, 255)
            val b = ((b1 + m) * 255f).roundToInt().coerceIn(0, 255)
            (alpha(parts.getOrNull(3)) shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}

/** Parse a fill/stroke paint: none, color, currentColor or url(#gradient). */
fun parseSvgPaint(raw: String?, currentColorArgb: Int): SvgPaint? {
    val value = raw?.trim() ?: return null
    if (value.isEmpty() || value.equals("inherit", ignoreCase = true)) return null
    if (value.equals("none", ignoreCase = true)) return SvgPaint.None
    if (value.equals("currentColor", ignoreCase = true)) {
        return SvgPaint.Solid(currentColorArgb)
    }
    val url = Regex("""url\(\s*['"]?#([^'")\s]+)['"]?\s*\)\s*(.*)""", RegexOption.IGNORE_CASE)
        .matchEntire(value)
    if (url != null) {
        val fallback = url.groupValues[2].trim()
            .takeIf { it.isNotEmpty() }
            ?.let { parseSvgColorArgb(it) }
        return SvgPaint.Gradient(url.groupValues[1], fallback)
    }
    return parseSvgColorArgb(value)?.let { SvgPaint.Solid(it) }
}

/** Parse an SVG length to user units; percentages return null. */
fun parseSvgLength(raw: String?): Float? {
    val value = raw?.trim()?.lowercase() ?: return null
    if (value.isEmpty() || value.endsWith("%")) return null
    val factors = listOf(
        "px" to 1f, "pt" to 96f / 72f, "pc" to 16f, "mm" to 96f / 25.4f,
        "cm" to 96f / 2.54f, "in" to 96f, "em" to 16f, "rem" to 16f
    )
    for ((suffix, factor) in factors) {
        if (value.endsWith(suffix)) {
            return value.dropLast(suffix.length).trim().toFloatOrNull()
                ?.times(factor)?.takeIf { it.isFinite() }
        }
    }
    return value.toFloatOrNull()?.takeIf { it.isFinite() }
}

/** Parse a plain number or percentage (returned as a 0..1 fraction). */
fun parseSvgNumberOrPercent(raw: String?): Float? {
    val value = raw?.trim() ?: return null
    val parsed = if (value.endsWith("%")) {
        value.dropLast(1).toFloatOrNull()?.div(100f)
    } else {
        value.toFloatOrNull()
    }
    return parsed?.takeIf { it.isFinite() }
}

/** All numbers in a coordinate list ("10,20 30-40" -> [10,20,30,-40]). */
fun parseSvgNumberList(raw: String?): List<Float> {
    if (raw.isNullOrBlank()) return emptyList()
    return Regex("""[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?""")
        .findAll(raw)
        .mapNotNull { it.value.toFloatOrNull()?.takeIf { value -> value.isFinite() } }
        .toList()
}

/** Parse a transform attribute list into one matrix. */
fun parseSvgTransform(raw: String?): SvgMatrix {
    if (raw.isNullOrBlank()) return SvgMatrix.IDENTITY
    var result = SvgMatrix.IDENTITY
    val pattern = Regex("""([a-zA-Z]+)\s*\(([^)]*)\)""")
    for (match in pattern.findAll(raw)) {
        val args = parseSvgNumberList(match.groupValues[2])
        fun arg(i: Int, default: Float = 0f) = args.getOrElse(i) { default }
        val matrix = when (match.groupValues[1].lowercase()) {
            "matrix" -> if (args.size >= 6) {
                SvgMatrix(arg(0), arg(1), arg(2), arg(3), arg(4), arg(5))
            } else {
                SvgMatrix.IDENTITY
            }
            "translate" -> SvgMatrix.translate(arg(0), arg(1))
            "scale" -> SvgMatrix.scale(arg(0, 1f), if (args.size > 1) arg(1) else arg(0, 1f))
            "rotate" -> if (args.size >= 3) {
                SvgMatrix.translate(arg(1), arg(2)) *
                    SvgMatrix.rotate(arg(0)) *
                    SvgMatrix.translate(-arg(1), -arg(2))
            } else {
                SvgMatrix.rotate(arg(0))
            }
            "skewx" -> SvgMatrix(
                1f, 0f,
                kotlin.math.tan(Math.toRadians(arg(0).toDouble())).toFloat(),
                1f, 0f, 0f
            )
            "skewy" -> SvgMatrix(
                1f,
                kotlin.math.tan(Math.toRadians(arg(0).toDouble())).toFloat(),
                0f, 1f, 0f, 0f
            )
            else -> SvgMatrix.IDENTITY
        }
        result *= matrix
    }
    return result
}

/**
 * Parse SVG path data into absolute commands. Relative commands, implicit
 * repeats (extra coordinate pairs after M become L), packed numbers
 * ("10-20", ".5.5") and packed arc flags ("A 5 5 0 0110 20") are handled.
 * Throws [ImageDecodeException] CORRUPT on malformed data.
 */
fun parseSvgPath(data: String): List<SvgPathCommand> {
    val scanner = SvgPathScanner(data)
    val commands = mutableListOf<SvgPathCommand>()
    var cx = 0f
    var cy = 0f
    var startX = 0f
    var startY = 0f
    var prevCubicCtrl: Pair<Float, Float>? = null
    var prevQuadCtrl: Pair<Float, Float>? = null
    var command: Char? = null

    fun corrupt(): Nothing = throw ImageDecodeException(
        ImageDecodeErrorKind.CORRUPT, ImageFormat.SVG,
        "That SVG file has malformed path data and could not be rendered."
    )

    while (true) {
        scanner.skipSeparators()
        if (scanner.atEnd()) break
        val next = scanner.peek()
        if (next.isLetter()) {
            command = scanner.next()
            if (command == 'Z' || command == 'z') {
                commands += SvgPathCommand.Close
                cx = startX
                cy = startY
                prevCubicCtrl = null
                prevQuadCtrl = null
                command = null
                continue
            }
        }
        val cmd = command ?: corrupt()
        if (cmd !in "MLHVCSQTAmlhvcsqta") corrupt()
        val relative = cmd.isLowerCase()
        // One argument group, then implicit repeats while numbers follow.
        var firstGroup = true
        do {
            val effective = if (!firstGroup && (cmd == 'M' || cmd == 'm')) {
                if (relative) 'l' else 'L'
            } else {
                cmd
            }
            fun num(): Float = scanner.readNumber() ?: corrupt()
            fun point(): Pair<Float, Float> {
                val x = num()
                val y = num()
                return if (relative) (cx + x) to (cy + y) else x to y
            }
            when (effective.uppercaseChar()) {
                'M' -> {
                    val (x, y) = point()
                    commands += SvgPathCommand.MoveTo(x, y)
                    cx = x; cy = y; startX = x; startY = y
                    prevCubicCtrl = null; prevQuadCtrl = null
                }
                'L' -> {
                    val (x, y) = point()
                    commands += SvgPathCommand.LineTo(x, y)
                    cx = x; cy = y
                    prevCubicCtrl = null; prevQuadCtrl = null
                }
                'H' -> {
                    val x = if (relative) cx + num() else num()
                    commands += SvgPathCommand.LineTo(x, cy)
                    cx = x
                    prevCubicCtrl = null; prevQuadCtrl = null
                }
                'V' -> {
                    val y = if (relative) cy + num() else num()
                    commands += SvgPathCommand.LineTo(cx, y)
                    cy = y
                    prevCubicCtrl = null; prevQuadCtrl = null
                }
                'C' -> {
                    val (x1, y1) = point()
                    val (x2, y2) = point()
                    val (x, y) = point()
                    commands += SvgPathCommand.CubicTo(x1, y1, x2, y2, x, y)
                    prevCubicCtrl = x2 to y2; prevQuadCtrl = null
                    cx = x; cy = y
                }
                'S' -> {
                    val (x1, y1) = prevCubicCtrl?.let {
                        (2f * cx - it.first) to (2f * cy - it.second)
                    } ?: (cx to cy)
                    val (x2, y2) = point()
                    val (x, y) = point()
                    commands += SvgPathCommand.CubicTo(x1, y1, x2, y2, x, y)
                    prevCubicCtrl = x2 to y2; prevQuadCtrl = null
                    cx = x; cy = y
                }
                'Q' -> {
                    val (x1, y1) = point()
                    val (x, y) = point()
                    commands += SvgPathCommand.QuadTo(x1, y1, x, y)
                    prevQuadCtrl = x1 to y1; prevCubicCtrl = null
                    cx = x; cy = y
                }
                'T' -> {
                    val (x1, y1) = prevQuadCtrl?.let {
                        (2f * cx - it.first) to (2f * cy - it.second)
                    } ?: (cx to cy)
                    val (x, y) = point()
                    commands += SvgPathCommand.QuadTo(x1, y1, x, y)
                    prevQuadCtrl = x1 to y1; prevCubicCtrl = null
                    cx = x; cy = y
                }
                'A' -> {
                    val rx = abs(num())
                    val ry = abs(num())
                    val rotation = num()
                    val largeArc = scanner.readFlag() ?: corrupt()
                    val sweep = scanner.readFlag() ?: corrupt()
                    val (x, y) = point()
                    commands += SvgPathCommand.ArcTo(rx, ry, rotation, largeArc, sweep, x, y)
                    prevCubicCtrl = null; prevQuadCtrl = null
                    cx = x; cy = y
                }
                else -> corrupt()
            }
            if (commands.size > 100_000) {
                throw ImageDecodeException(
                    ImageDecodeErrorKind.UNSUPPORTED_FEATURE, ImageFormat.SVG,
                    "That SVG is too complex to render as artwork (over 100,000 path commands)."
                )
            }
            firstGroup = false
        } while (scanner.hasNumberAhead())
    }
    return commands
}

private class SvgPathScanner(private val data: String) {
    private var index = 0

    fun atEnd(): Boolean = index >= data.length
    fun peek(): Char = data[index]
    fun next(): Char = data[index++]

    fun skipSeparators() {
        while (index < data.length &&
            (data[index].isWhitespace() || data[index] == ',')
        ) {
            index++
        }
    }

    fun hasNumberAhead(): Boolean {
        skipSeparators()
        if (atEnd()) return false
        val c = data[index]
        return c.isDigit() || c == '+' || c == '-' || c == '.'
    }

    fun readNumber(): Float? {
        skipSeparators()
        if (atEnd()) return null
        val start = index
        if (data[index] == '+' || data[index] == '-') index++
        var digits = 0
        while (index < data.length && data[index].isDigit()) {
            index++; digits++
        }
        if (index < data.length && data[index] == '.') {
            index++
            while (index < data.length && data[index].isDigit()) {
                index++; digits++
            }
        }
        if (digits == 0) {
            index = start
            return null
        }
        if (index < data.length && (data[index] == 'e' || data[index] == 'E')) {
            var look = index + 1
            if (look < data.length && (data[look] == '+' || data[look] == '-')) look++
            if (look < data.length && data[look].isDigit()) {
                index = look
                while (index < data.length && data[index].isDigit()) index++
            }
        }
        return data.substring(start, index).toFloatOrNull()
            ?.takeIf { it.isFinite() }
    }

    /** Arc flags are a single '0'/'1' and may be packed against numbers. */
    fun readFlag(): Boolean? {
        skipSeparators()
        if (atEnd()) return null
        return when (data[index]) {
            '0' -> { index++; false }
            '1' -> { index++; true }
            else -> null
        }
    }
}

/**
 * Convert an SVG elliptical arc (endpoint parameterization) to cubic
 * Bézier segments, per SVG spec F.6.5. Degenerate arcs become a line.
 */
fun svgArcToCubics(
    x1: Float, y1: Float,
    rxIn: Float, ryIn: Float, rotationDegrees: Float,
    largeArc: Boolean, sweep: Boolean,
    x2: Float, y2: Float
): List<SvgPathCommand.CubicTo> {
    var rx = abs(rxIn)
    var ry = abs(ryIn)
    if (rx == 0f || ry == 0f || (x1 == x2 && y1 == y2)) {
        return listOf(SvgPathCommand.CubicTo(x1, y1, x2, y2, x2, y2))
    }
    val phi = Math.toRadians(rotationDegrees.toDouble())
    val cosPhi = kotlin.math.cos(phi)
    val sinPhi = kotlin.math.sin(phi)
    val dx = (x1 - x2) / 2.0
    val dy = (y1 - y2) / 2.0
    val x1p = cosPhi * dx + sinPhi * dy
    val y1p = -sinPhi * dx + cosPhi * dy
    // Scale radii up if too small to reach both endpoints.
    val lambda = (x1p * x1p) / (rx * rx) + (y1p * y1p) / (ry * ry)
    if (lambda > 1.0) {
        val scale = kotlin.math.sqrt(lambda).toFloat()
        rx *= scale
        ry *= scale
    }
    val rxD = rx.toDouble()
    val ryD = ry.toDouble()
    val numerator = rxD * rxD * ryD * ryD -
        rxD * rxD * y1p * y1p - ryD * ryD * x1p * x1p
    val denominator = rxD * rxD * y1p * y1p + ryD * ryD * x1p * x1p
    var factor = if (denominator == 0.0) 0.0 else kotlin.math.sqrt(max(0.0, numerator / denominator))
    if (largeArc == sweep) factor = -factor
    val cxp = factor * rxD * y1p / ryD
    val cyp = -factor * ryD * x1p / rxD
    val cx = cosPhi * cxp - sinPhi * cyp + (x1 + x2) / 2.0
    val cy = sinPhi * cxp + cosPhi * cyp + (y1 + y2) / 2.0

    fun angle(ux: Double, uy: Double, vx: Double, vy: Double): Double {
        val dot = ux * vx + uy * vy
        val len = kotlin.math.sqrt((ux * ux + uy * uy) * (vx * vx + vy * vy))
        var result = kotlin.math.acos((dot / len).coerceIn(-1.0, 1.0))
        if (ux * vy - uy * vx < 0) result = -result
        return result
    }
    val startAngle = angle(1.0, 0.0, (x1p - cxp) / rxD, (y1p - cyp) / ryD)
    var deltaAngle = angle(
        (x1p - cxp) / rxD, (y1p - cyp) / ryD,
        (-x1p - cxp) / rxD, (-y1p - cyp) / ryD
    )
    if (!sweep && deltaAngle > 0) deltaAngle -= 2.0 * Math.PI
    if (sweep && deltaAngle < 0) deltaAngle += 2.0 * Math.PI

    fun pointAt(t: Double): Pair<Double, Double> {
        val ex = rxD * kotlin.math.cos(t)
        val ey = ryD * kotlin.math.sin(t)
        return (cx + cosPhi * ex - sinPhi * ey) to (cy + sinPhi * ex + cosPhi * ey)
    }
    fun derivativeAt(t: Double): Pair<Double, Double> {
        val ex = -rxD * kotlin.math.sin(t)
        val ey = ryD * kotlin.math.cos(t)
        return (cosPhi * ex - sinPhi * ey) to (sinPhi * ex + cosPhi * ey)
    }

    val segments = max(1, ceil(abs(deltaAngle) / (Math.PI / 2.0)).toInt())
    val step = deltaAngle / segments
    val kappa = 4.0 / 3.0 * kotlin.math.tan(step / 4.0)
    val result = mutableListOf<SvgPathCommand.CubicTo>()
    for (i in 0 until segments) {
        val t1 = startAngle + i * step
        val t2 = t1 + step
        val p1 = pointAt(t1)
        val p2 = pointAt(t2)
        val d1 = derivativeAt(t1)
        val d2 = derivativeAt(t2)
        result += SvgPathCommand.CubicTo(
            (p1.first + kappa * d1.first).toFloat(),
            (p1.second + kappa * d1.second).toFloat(),
            (p2.first - kappa * d2.first).toFloat(),
            (p2.second - kappa * d2.second).toFloat(),
            // Land exactly on the requested endpoint for the last segment.
            if (i == segments - 1) x2 else p2.first.toFloat(),
            if (i == segments - 1) y2 else p2.second.toFloat()
        )
    }
    return result
}

private data class SvgNode(
    val name: String,
    val attributes: Map<String, String>,
    val children: List<SvgNode>
) {
    val localName: String get() = name.substringAfterLast(':').lowercase()
    fun attr(name: String): String? =
        attributes[name] ?: attributes.entries
            .firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

private fun decodeXmlEntities(value: String): String {
    if (!value.contains('&')) return value
    val out = StringBuilder(value.length)
    var i = 0
    while (i < value.length) {
        val c = value[i]
        if (c != '&') {
            out.append(c)
            i++
            continue
        }
        val semi = value.indexOf(';', i)
        if (semi < 0 || semi - i > 10) {
            out.append(c)
            i++
            continue
        }
        val entity = value.substring(i + 1, semi)
        val decoded: String? = when (entity) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            else -> when {
                entity.startsWith("#x") || entity.startsWith("#X") ->
                    entity.drop(2).toIntOrNull(16)?.let { String(Character.toChars(it)) }
                entity.startsWith("#") ->
                    entity.drop(1).toIntOrNull()?.let { String(Character.toChars(it)) }
                else -> null
            }
        }
        if (decoded == null) {
            out.append(c)
            i++
        } else {
            out.append(decoded)
            i = semi + 1
        }
    }
    return out.toString()
}

/** Minimal tolerant XML tree parser (no external entities, bounded size). */
private fun parseSvgXmlTree(text: String): SvgNode? {
    var index = 0
    var nodeCount = 0
    val stack = mutableListOf<Pair<SvgNode, MutableList<SvgNode>>>()
    var root: SvgNode? = null

    fun attach(node: SvgNode) {
        if (stack.isEmpty()) {
            if (root == null) root = node
        } else {
            stack.last().second += node
        }
    }

    while (index < text.length) {
        val lt = text.indexOf('<', index)
        if (lt < 0) break
        index = lt
        when {
            text.startsWith("<!--", index) -> {
                val end = text.indexOf("-->", index + 4)
                index = if (end < 0) text.length else end + 3
            }
            text.startsWith("<![CDATA[", index) -> {
                val end = text.indexOf("]]>", index + 9)
                index = if (end < 0) text.length else end + 3
            }
            text.startsWith("<?", index) -> {
                val end = text.indexOf("?>", index + 2)
                index = if (end < 0) text.length else end + 2
            }
            text.startsWith("<!", index) -> {
                // DOCTYPE etc.; honor an internal [ ... ] subset.
                var i = index + 2
                var bracketDepth = 0
                while (i < text.length) {
                    when (text[i]) {
                        '[' -> bracketDepth++
                        ']' -> bracketDepth = max(0, bracketDepth - 1)
                        '>' -> if (bracketDepth == 0) break
                    }
                    i++
                }
                index = min(text.length, i + 1)
            }
            text.startsWith("</", index) -> {
                val end = text.indexOf('>', index + 2)
                if (end < 0) break
                val name = text.substring(index + 2, end).trim()
                // Pop to the matching open tag (tolerant of mis-nesting).
                var match = -1
                for (i in stack.indices.reversed()) {
                    if (stack[i].first.name == name) {
                        match = i
                        break
                    }
                }
                if (match >= 0) {
                    while (stack.size > match) {
                        val (node, children) = stack.removeAt(stack.lastIndex)
                        attach(node.copy(children = children.toList()))
                    }
                }
                index = end + 1
            }
            else -> {
                var i = index + 1
                val nameStart = i
                while (i < text.length &&
                    (text[i].isLetterOrDigit() || text[i] in ":_-. ")
                ) {
                    if (text[i] == ' ') break
                    i++
                }
                val name = text.substring(nameStart, i)
                if (name.isEmpty()) {
                    index++
                    continue
                }
                val attributes = LinkedHashMap<String, String>()
                var selfClosing = false
                var closed = false
                while (i < text.length && !closed) {
                    while (i < text.length && text[i].isWhitespace()) i++
                    if (i >= text.length) break
                    when {
                        text.startsWith("/>", i) -> {
                            selfClosing = true
                            closed = true
                            i += 2
                        }
                        text[i] == '>' -> {
                            closed = true
                            i++
                        }
                        else -> {
                            val attrStart = i
                            while (i < text.length &&
                                !text[i].isWhitespace() && text[i] != '=' &&
                                text[i] != '>' && text[i] != '/'
                            ) {
                                i++
                            }
                            val attrName = text.substring(attrStart, i)
                            while (i < text.length && text[i].isWhitespace()) i++
                            var attrValue = ""
                            if (i < text.length && text[i] == '=') {
                                i++
                                while (i < text.length && text[i].isWhitespace()) i++
                                if (i < text.length &&
                                    (text[i] == '"' || text[i] == '\'')
                                ) {
                                    val quote = text[i]
                                    val valueStart = ++i
                                    while (i < text.length && text[i] != quote) i++
                                    attrValue = text.substring(valueStart, min(i, text.length))
                                    if (i < text.length) i++
                                } else {
                                    val valueStart = i
                                    while (i < text.length &&
                                        !text[i].isWhitespace() && text[i] != '>'
                                    ) {
                                        i++
                                    }
                                    attrValue = text.substring(valueStart, i)
                                }
                            }
                            if (attrName.isNotEmpty()) {
                                attributes[attrName] = decodeXmlEntities(attrValue)
                            }
                        }
                    }
                }
                nodeCount++
                if (nodeCount > 20_000 || stack.size > 128) {
                    throw ImageDecodeException(
                        ImageDecodeErrorKind.UNSUPPORTED_FEATURE, ImageFormat.SVG,
                        "That SVG is too complex to render as artwork."
                    )
                }
                val node = SvgNode(name, attributes, emptyList())
                if (selfClosing) {
                    attach(node)
                } else {
                    stack += node to mutableListOf()
                }
                index = i
            }
        }
    }
    while (stack.isNotEmpty()) {
        val (node, children) = stack.removeAt(stack.lastIndex)
        attach(node.copy(children = children.toList()))
    }
    return root
}

private fun parseStyleDeclarations(styleAttr: String?): Map<String, String> {
    if (styleAttr.isNullOrBlank()) return emptyMap()
    val result = LinkedHashMap<String, String>()
    for (declaration in styleAttr.split(';')) {
        val colon = declaration.indexOf(':')
        if (colon <= 0) continue
        val property = declaration.substring(0, colon).trim().lowercase()
        val value = declaration.substring(colon + 1).trim()
            .removeSuffix("!important").trim()
        if (property.isNotEmpty() && value.isNotEmpty()) result[property] = value
    }
    return result
}

/** Style properties for a node: presentation attributes, style wins. */
private fun svgProperties(node: SvgNode): Map<String, String> {
    val props = LinkedHashMap<String, String>()
    for ((key, value) in node.attributes) {
        props[key.lowercase()] = value
    }
    props.putAll(parseStyleDeclarations(node.attr("style")))
    return props
}

private fun applySvgStyle(parent: SvgStyle, props: Map<String, String>): SvgStyle {
    var style = parent
    props["color"]?.let { raw ->
        parseSvgColorArgb(raw)?.let { style = style.copy(currentColorArgb = it) }
    }
    props["fill"]?.let { raw ->
        parseSvgPaint(raw, style.currentColorArgb)?.let { style = style.copy(fill = it) }
    }
    props["stroke"]?.let { raw ->
        parseSvgPaint(raw, style.currentColorArgb)?.let { style = style.copy(stroke = it) }
    }
    props["fill-opacity"]?.let { raw ->
        parseSvgNumberOrPercent(raw)?.let {
            style = style.copy(fillOpacity = it.coerceIn(0f, 1f))
        }
    }
    props["stroke-opacity"]?.let { raw ->
        parseSvgNumberOrPercent(raw)?.let {
            style = style.copy(strokeOpacity = it.coerceIn(0f, 1f))
        }
    }
    props["stroke-width"]?.let { raw ->
        (parseSvgLength(raw) ?: parseSvgNumberOrPercent(raw))?.let {
            style = style.copy(strokeWidth = max(0f, it))
        }
    }
    props["fill-rule"]?.let { raw ->
        style = style.copy(fillRuleEvenOdd = raw.trim().equals("evenodd", ignoreCase = true))
    }
    props["stroke-linecap"]?.let { raw ->
        style = style.copy(lineCap = raw.trim().lowercase())
    }
    props["stroke-linejoin"]?.let { raw ->
        style = style.copy(lineJoin = raw.trim().lowercase())
    }
    return style
}

/**
 * Parse an SVG document into the supported element subset.
 * Throws [ImageDecodeException] when the root is not <svg> or nothing in
 * the document is renderable by the subset (text/image/filter-only SVGs).
 */
fun parseSvgDocument(text: String): SvgDocument {
    val root = parseSvgXmlTree(text)
        ?: throw ImageDecodeException(
            ImageDecodeErrorKind.CORRUPT, ImageFormat.SVG,
            "That SVG file could not be parsed as XML."
        )
    if (root.localName != "svg") {
        throw ImageDecodeException(
            ImageDecodeErrorKind.UNSUPPORTED_FORMAT, ImageFormat.SVG,
            "That XML file is not an SVG image (no <svg> root element)."
        )
    }

    val nodesById = LinkedHashMap<String, SvgNode>()
    fun collect(node: SvgNode) {
        node.attr("id")?.takeIf { it.isNotBlank() }?.let { id ->
            if (!nodesById.containsKey(id)) nodesById[id] = node
        }
        node.children.forEach { collect(it) }
    }
    collect(root)

    val gradients = LinkedHashMap<String, SvgLinearGradient>()
    fun resolveGradient(id: String, seen: Set<String>): SvgLinearGradient? {
        gradients[id]?.let { return it }
        if (id in seen) return null
        val node = nodesById[id] ?: return null
        if (node.localName != "lineargradient") return null
        val href = (node.attr("href") ?: node.attr("xlink:href"))
            ?.trim()?.removePrefix("#")?.takeIf { it.isNotBlank() }
        val base = href?.let { resolveGradient(it, seen + id) }
        val props = svgProperties(node)
        fun coord(name: String, fallback: Float): Float =
            parseSvgNumberOrPercent(props[name]) ?: fallback
        val stops = node.children
            .filter { it.localName == "stop" }
            .map { stop ->
                val stopProps = svgProperties(stop)
                val offset = (parseSvgNumberOrPercent(stopProps["offset"]) ?: 0f)
                    .coerceIn(0f, 1f)
                val color = parseSvgColorArgb(stopProps["stop-color"])
                    ?: 0xFF000000.toInt()
                val opacity = (parseSvgNumberOrPercent(stopProps["stop-opacity"]) ?: 1f)
                    .coerceIn(0f, 1f)
                val alpha = (((color ushr 24) and 0xFF) * opacity).roundToInt()
                SvgGradientStop(offset, (alpha shl 24) or (color and 0x00FFFFFF))
            }
            .sortedBy { it.offset }
        val gradient = SvgLinearGradient(
            id = id,
            x1 = coord("x1", base?.x1 ?: 0f),
            y1 = coord("y1", base?.y1 ?: 0f),
            x2 = coord("x2", base?.x2 ?: 1f),
            y2 = coord("y2", base?.y2 ?: 0f),
            userSpace = props["gradientunits"]
                ?.equals("userSpaceOnUse", ignoreCase = true)
                ?: base?.userSpace ?: false,
            transform = if (props.containsKey("gradienttransform")) {
                parseSvgTransform(props["gradienttransform"])
            } else {
                base?.transform ?: SvgMatrix.IDENTITY
            },
            stops = stops.ifEmpty { base?.stops ?: emptyList() }
        )
        gradients[id] = gradient
        return gradient
    }
    for (id in nodesById.keys) resolveGradient(id, emptySet())

    val elements = mutableListOf<SvgElement>()
    var unsupported = 0

    fun walk(
        node: SvgNode,
        parentStyle: SvgStyle,
        parentMatrix: SvgMatrix,
        accumulatedOpacity: Float,
        useChain: Set<String>
    ) {
        val props = svgProperties(node)
        val display = props["display"]?.trim()?.lowercase()
        val visibility = props["visibility"]?.trim()?.lowercase()
        if (display == "none" || visibility == "hidden" || visibility == "collapse") return
        val style = applySvgStyle(parentStyle, props)
        val nodeOpacity = (parseSvgNumberOrPercent(props["opacity"]) ?: 1f)
            .coerceIn(0f, 1f)
        val opacity = accumulatedOpacity * nodeOpacity
        val matrix = parentMatrix * parseSvgTransform(node.attr("transform"))
        val leafStyle = style.copy(opacity = opacity)

        fun length(name: String, default: Float = 0f): Float =
            parseSvgLength(node.attr(name)) ?: default

        when (node.localName) {
            "svg", "g", "a", "switch", "symbol" -> {
                for (child in node.children) {
                    walk(child, style, matrix, opacity, useChain)
                }
            }
            "defs", "title", "desc", "metadata", "style", "script",
            "lineargradient", "radialgradient", "pattern", "clippath",
            "mask", "filter", "marker", "color-profile", "font" -> {
                if (node.localName in setOf("radialgradient", "pattern", "mask", "filter")) {
                    unsupported++
                }
            }
            "path" -> {
                val d = node.attr("d")
                if (d.isNullOrBlank()) return
                try {
                    val commands = parseSvgPath(d)
                    if (commands.isNotEmpty()) {
                        elements += SvgElement.PathEl(commands, leafStyle, matrix)
                    }
                } catch (_: ImageDecodeException) {
                    unsupported++
                }
            }
            "rect" -> {
                val width = length("width")
                val height = length("height")
                if (width <= 0f || height <= 0f) return
                var rx = parseSvgLength(node.attr("rx"))
                var ry = parseSvgLength(node.attr("ry"))
                if (rx == null && ry == null) {
                    rx = 0f; ry = 0f
                } else if (rx == null) {
                    rx = ry
                } else if (ry == null) {
                    ry = rx
                }
                elements += SvgElement.RectEl(
                    length("x"), length("y"), width, height,
                    min(rx ?: 0f, width / 2f), min(ry ?: 0f, height / 2f),
                    leafStyle, matrix
                )
            }
            "circle" -> {
                val r = length("r")
                if (r <= 0f) return
                elements += SvgElement.CircleEl(
                    length("cx"), length("cy"), r, leafStyle, matrix
                )
            }
            "ellipse" -> {
                val rx = length("rx")
                val ry = length("ry")
                if (rx <= 0f || ry <= 0f) return
                elements += SvgElement.EllipseEl(
                    length("cx"), length("cy"), rx, ry, leafStyle, matrix
                )
            }
            "line" -> elements += SvgElement.LineEl(
                length("x1"), length("y1"), length("x2"), length("y2"),
                leafStyle, matrix
            )
            "polyline", "polygon" -> {
                val numbers = parseSvgNumberList(node.attr("points"))
                val points = numbers.chunked(2)
                    .filter { it.size == 2 }
                    .map { it[0] to it[1] }
                if (points.size < 2) return
                elements += SvgElement.PolyEl(
                    points, node.localName == "polygon", leafStyle, matrix
                )
            }
            "use" -> {
                val href = (node.attr("href") ?: node.attr("xlink:href"))
                    ?.trim()?.removePrefix("#")?.takeIf { it.isNotBlank() }
                    ?: return
                if (href in useChain || useChain.size > 16) {
                    unsupported++
                    return
                }
                val target = nodesById[href] ?: run {
                    unsupported++
                    return
                }
                val useMatrix = matrix *
                    SvgMatrix.translate(length("x"), length("y"))
                // The referenced element inherits style through <use>;
                // its own presentation attributes still win in walk().
                walk(target, style, useMatrix, opacity, useChain + href)
            }
            "text", "tspan", "image", "foreignobject" -> unsupported++
            else -> {
                // Unknown container: still render supported descendants.
                for (child in node.children) {
                    walk(child, style, matrix, opacity, useChain)
                }
            }
        }
        if (elements.size > 10_000) {
            throw ImageDecodeException(
                ImageDecodeErrorKind.UNSUPPORTED_FEATURE, ImageFormat.SVG,
                "That SVG is too complex to render as artwork (over 10,000 shapes)."
            )
        }
    }
    walk(root, SvgStyle(), SvgMatrix.IDENTITY, 1f, emptySet())

    if (elements.isEmpty()) {
        throw ImageDecodeException(
            ImageDecodeErrorKind.UNSUPPORTED_FEATURE, ImageFormat.SVG,
            "That SVG contains no shapes ICE can render — text, embedded " +
                "images, filters, masks and patterns are not supported. " +
                "Convert it to PNG and try again."
        )
    }

    val viewBoxNumbers = parseSvgNumberList(root.attr("viewBox"))
    val viewBox = if (viewBoxNumbers.size >= 4 &&
        viewBoxNumbers[2] > 0f && viewBoxNumbers[3] > 0f
    ) {
        SvgViewBox(viewBoxNumbers[0], viewBoxNumbers[1], viewBoxNumbers[2], viewBoxNumbers[3])
    } else {
        null
    }
    return SvgDocument(
        viewBox = viewBox,
        width = parseSvgLength(root.attr("width")),
        height = parseSvgLength(root.attr("height")),
        stretchToFit = root.attr("preserveAspectRatio")
            ?.contains("none", ignoreCase = true) == true,
        elements = elements,
        gradients = gradients,
        unsupportedCount = unsupported
    )
}

// ---------------------------------------------------------------------------
// Baseline TIFF decoder (pure). Supported: classic TIFF (II/MM), strip
// layout, uncompressed + PackBits, gray (photometric 0/1), palette (3),
// RGB/RGBA (2), 1/2/4-bit gray & palette, 8/16/32-bit samples (downconverted
// to 8-bit), chunky + planar, horizontal predictor, EXIF orientation tag,
// first page of multi-page files. NOT supported (specific error): BigTIFF,
// tiled TIFF, LZW/JPEG/Deflate/CCITT compression, CMYK/Lab/YCbCr, float
// samples. Output can be nearest-neighbor downsampled during decode so a
// huge TIFF never materializes at full size.
// ---------------------------------------------------------------------------

class TiffImage(
    val width: Int,
    val height: Int,
    /** Packed ARGB pixels, row-major, [width]×[height]. */
    val pixels: IntArray,
    val hasAlpha: Boolean,
    /** TIFF orientation tag (274), 1 when absent. */
    val orientation: Int,
    val sourceWidth: Int,
    val sourceHeight: Int
)

/** Decode PackBits (TIFF compression 32773) into at most [expected] bytes. */
fun decodePackBits(
    bytes: ByteArray,
    offset: Int,
    length: Int,
    expected: Int
): ByteArray {
    val out = ByteArrayOutputStream(min(expected, 1 shl 20))
    var i = offset
    val end = min(bytes.size, offset + length)
    fun corrupt(): Nothing = throw ImageDecodeException(
        ImageDecodeErrorKind.CORRUPT, ImageFormat.TIFF,
        "That TIFF image has damaged PackBits data and could not be decoded."
    )
    while (i < end && out.size() < expected) {
        val header = bytes[i].toInt() // signed
        i++
        when {
            header in 0..127 -> {
                val count = header + 1
                if (i + count > end) corrupt()
                val writable = min(count, expected - out.size())
                out.write(bytes, i, writable)
                i += count
            }
            header in -127..-1 -> {
                if (i >= end) corrupt()
                val value = bytes[i]
                i++
                val count = min(1 - header, expected - out.size())
                repeat(count) { out.write(value.toInt()) }
            }
            else -> Unit // -128: no-op
        }
    }
    return out.toByteArray()
}

fun decodeTiff(bytes: ByteArray, maxDimension: Int = 0): TiffImage {
    fun corrupt(detail: String): Nothing = throw ImageDecodeException(
        ImageDecodeErrorKind.CORRUPT, ImageFormat.TIFF, detail
    )
    fun unsupported(detail: String): Nothing = throw ImageDecodeException(
        ImageDecodeErrorKind.UNSUPPORTED_FEATURE, ImageFormat.TIFF, detail
    )
    if (bytes.size < 8) corrupt("That TIFF file is truncated (under 8 bytes).")
    val littleEndian = when {
        bytes[0] == 'I'.code.toByte() && bytes[1] == 'I'.code.toByte() -> true
        bytes[0] == 'M'.code.toByte() && bytes[1] == 'M'.code.toByte() -> false
        else -> corrupt("That file does not start with a TIFF header.")
    }

    fun u16(offset: Int): Int {
        if (offset < 0 || offset + 2 > bytes.size) {
            corrupt("That TIFF file is truncated.")
        }
        val b0 = bytes[offset].toInt() and 0xFF
        val b1 = bytes[offset + 1].toInt() and 0xFF
        return if (littleEndian) b0 or (b1 shl 8) else (b0 shl 8) or b1
    }
    fun u32(offset: Int): Long {
        if (offset < 0 || offset + 4 > bytes.size) {
            corrupt("That TIFF file is truncated.")
        }
        var value = 0L
        if (littleEndian) {
            for (i in 3 downTo 0) {
                value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
            }
        } else {
            for (i in 0..3) {
                value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
            }
        }
        return value
    }

    when (val magic = u16(2)) {
        42 -> Unit
        43 -> unsupported(
            "BigTIFF images are not supported. Re-export as a classic TIFF, " +
                "PNG or JPEG."
        )
        else -> corrupt("That file has an invalid TIFF magic number ($magic).")
    }
    val ifdOffset = u32(4)
    if (ifdOffset <= 0 || ifdOffset + 2 > bytes.size) {
        corrupt("That TIFF file has no readable image directory.")
    }
    val entryCount = u16(ifdOffset.toInt())
    val typeSizes = mapOf(
        1 to 1, 2 to 1, 3 to 2, 4 to 4, 5 to 8, 6 to 1, 7 to 1, 8 to 2,
        9 to 4, 10 to 8, 11 to 4, 12 to 8, 16 to 8, 17 to 8, 18 to 8
    )
    val tags = HashMap<Int, LongArray>()
    for (entry in 0 until entryCount) {
        val at = ifdOffset.toInt() + 2 + entry * 12
        if (at + 12 > bytes.size) corrupt("That TIFF directory is truncated.")
        val tag = u16(at)
        val type = u16(at + 2)
        val count = u32(at + 4)
        val typeSize = typeSizes[type] ?: continue
        if (count > 1_000_000L) continue
        val totalBytes = count * typeSize
        val valueOffset = if (totalBytes <= 4) at + 8 else u32(at + 8).toInt()
        if (valueOffset < 0 || valueOffset + totalBytes > bytes.size) continue
        val values = LongArray(count.toInt())
        var readable = true
        for (i in values.indices) {
            val p = valueOffset + i * typeSize
            values[i] = when (type) {
                1, 2, 7 -> bytes[p].toLong() and 0xFF
                6 -> bytes[p].toLong()
                3 -> u16(p).toLong()
                8 -> u16(p).toShort().toLong()
                4 -> u32(p)
                9 -> u32(p).toInt().toLong()
                else -> {
                    readable = false
                    0L
                }
            }
        }
        if (readable) tags[tag] = values
    }

    fun tagValue(tag: Int, default: Long): Long =
        tags[tag]?.firstOrNull() ?: default

    val width = tagValue(256, 0).toInt()
    val height = tagValue(257, 0).toInt()
    if (width <= 0 || height <= 0) {
        corrupt("That TIFF image has no valid dimensions.")
    }
    if (width > 32_768 || height > 32_768 ||
        width.toLong() * height.toLong() > 67_108_864L
    ) {
        throw ImageDecodeException(
            ImageDecodeErrorKind.TOO_LARGE, ImageFormat.TIFF,
            "That TIFF image is ${width}×${height}, too large to import. " +
                "Try a smaller copy."
        )
    }
    if (tags.containsKey(322) || tags.containsKey(323)) {
        unsupported(
            "Tiled TIFF images are not supported. Re-export with strip " +
                "layout, or convert to PNG/JPEG."
        )
    }
    val compression = tagValue(259, 1).toInt()
    if (compression != 1 && compression != 32773) {
        val name = when (compression) {
            5 -> "LZW"
            6, 7 -> "JPEG"
            8, 32946 -> "Deflate/ZIP"
            2, 3, 4 -> "CCITT fax"
            32771 -> "CCITT"
            else -> "type $compression"
        }
        unsupported(
            "That TIFF uses $name compression, which ICE cannot decode. " +
                "Re-export it uncompressed or PackBits, or convert to PNG/JPEG."
        )
    }
    val photometric = tagValue(262, -1).toInt()
    if (photometric !in intArrayOf(0, 1, 2, 3)) {
        val name = when (photometric) {
            4 -> "transparency mask"
            5 -> "CMYK"
            6 -> "YCbCr"
            8 -> "CIE Lab"
            else -> "photometric type $photometric"
        }
        unsupported(
            "That TIFF uses $name color, which ICE cannot decode. " +
                "Convert it to RGB TIFF, PNG or JPEG."
        )
    }
    val samplesPerPixel = tagValue(277, 1).toInt()
    val validSamples = when (photometric) {
        2 -> samplesPerPixel in 3..4
        3 -> samplesPerPixel == 1
        else -> samplesPerPixel in 1..2
    }
    if (!validSamples) {
        unsupported(
            "That TIFF has $samplesPerPixel samples per pixel, which ICE " +
                "cannot decode. Convert it to RGB/gray TIFF, PNG or JPEG."
        )
    }
    val bitsPerSample = (tags[258]?.firstOrNull() ?: 1L).toInt()
    if (bitsPerSample !in intArrayOf(1, 2, 4, 8, 16, 32) ||
        (bitsPerSample < 8 && photometric == 2)
    ) {
        unsupported(
            "That TIFF has $bitsPerSample-bit samples, which ICE cannot " +
                "decode. Re-export as 8-bit TIFF, PNG or JPEG."
        )
    }
    if (tags[339]?.firstOrNull() == 3L) {
        unsupported(
            "That TIFF uses floating-point samples, which ICE cannot " +
                "decode. Re-export as 8-bit TIFF, PNG or JPEG."
        )
    }
    // Single-sample images (gray/palette) are identical either way.
    val planar = if (samplesPerPixel == 1) 1 else tagValue(284, 1).toInt()
    if (planar != 1 && planar != 2) {
        unsupported("That TIFF has an unsupported planar configuration ($planar).")
    }
    val predictor = tagValue(317, 1).toInt()
    if (predictor != 1 && predictor != 2) {
        unsupported(
            "That TIFF uses predictor $predictor, which ICE cannot decode."
        )
    }
    val fillOrder = tagValue(266, 1).toInt()
    val orientation = tagValue(274, 1).toInt()
    val extraSample = tags[338]?.firstOrNull()?.toInt() ?: 0
    val colorMap = tags[320]
    if (photometric == 3 && colorMap == null) {
        corrupt("That palette TIFF is missing its color map.")
    }

    val stripOffsets = tags[273]
        ?: corrupt("That TIFF image has no strip data.")
    val stripByteCounts = tags[279]
    var rowsPerStrip = tagValue(278, height.toLong()).toInt()
    if (rowsPerStrip <= 0) rowsPerStrip = height
    val stripsPerPlane = (height + rowsPerStrip - 1) / rowsPerStrip
    val expectedStrips = if (planar == 2) {
        stripsPerPlane * samplesPerPixel
    } else {
        stripsPerPlane
    }
    if (stripOffsets.size < expectedStrips) {
        corrupt("That TIFF image is missing strip data (truncated file).")
    }

    val sampleStep = if (maxDimension > 0) {
        max(1, ceil(max(width, height).toDouble() / maxDimension).toInt())
    } else {
        1
    }
    val outWidth = (width + sampleStep - 1) / sampleStep
    val outHeight = (height + sampleStep - 1) / sampleStep
    val pixels = IntArray(outWidth * outHeight)
    val hasAlpha = (photometric == 2 && samplesPerPixel == 4) ||
        (photometric != 2 && photometric != 3 && samplesPerPixel == 2)

    fun normalize(raw: Long): Int = when (bitsPerSample) {
        8 -> raw.toInt() and 0xFF
        16 -> ((raw ushr 8) and 0xFF).toInt()
        32 -> ((raw ushr 24) and 0xFF).toInt()
        else -> {
            val maxValue = (1 shl bitsPerSample) - 1
            (raw.toInt() * 255 / maxValue).coerceIn(0, 255)
        }
    }

    fun packPixel(samples: LongArray, at: Int): Int {
        var a = 255
        var r: Int
        var g: Int
        var b: Int
        when (photometric) {
            3 -> {
                val index = samples[at].toInt()
                val map = colorMap!!
                val entries = map.size / 3
                if (index < 0 || index >= entries) {
                    r = 0; g = 0; b = 0
                } else {
                    r = ((map[index] ushr 8) and 0xFF).toInt()
                    g = ((map[entries + index] ushr 8) and 0xFF).toInt()
                    b = ((map[2 * entries + index] ushr 8) and 0xFF).toInt()
                }
            }
            2 -> {
                r = normalize(samples[at])
                g = normalize(samples[at + 1])
                b = normalize(samples[at + 2])
                if (samplesPerPixel == 4) a = normalize(samples[at + 3])
            }
            else -> {
                var gray = normalize(samples[at])
                if (photometric == 0) gray = 255 - gray
                r = gray; g = gray; b = gray
                if (samplesPerPixel == 2) a = normalize(samples[at + 1])
            }
        }
        if (extraSample == 1 && a in 1..254) {
            // Associated (premultiplied) alpha: un-premultiply for display.
            r = min(255, r * 255 / a)
            g = min(255, g * 255 / a)
            b = min(255, b * 255 / a)
        }
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    val samplesPerRow = if (planar == 2) width else width * samplesPerPixel
    val rowBytes = (samplesPerRow.toLong() * bitsPerSample + 7) / 8

    for (strip in 0 until expectedStrips) {
        val plane = if (planar == 2) strip / stripsPerPlane else 0
        val stripInPlane = if (planar == 2) strip % stripsPerPlane else strip
        val firstRow = stripInPlane * rowsPerStrip
        val rowsInStrip = min(rowsPerStrip, height - firstRow)
        if (rowsInStrip <= 0) continue
        val offset = stripOffsets[strip]
        if (offset < 0 || offset >= bytes.size) {
            corrupt("That TIFF strip points outside the file (truncated).")
        }
        val expectedBytes = (rowBytes * rowsInStrip).toInt()
        val available = stripByteCounts?.getOrNull(strip)
            ?.coerceIn(0, (bytes.size - offset).toLong())?.toInt()
            ?: (bytes.size - offset.toInt())
        val stripData: ByteArray = if (compression == 32773) {
            decodePackBits(bytes, offset.toInt(), available, expectedBytes)
        } else {
            if (available < expectedBytes) {
                corrupt("That TIFF image data is truncated.")
            }
            bytes.copyOfRange(offset.toInt(), offset.toInt() + expectedBytes)
        }
        if (stripData.size < expectedBytes) {
            corrupt("That TIFF image data is truncated.")
        }

        for (row in 0 until rowsInStrip) {
            val y = firstRow + row
            val rowStart = (row * rowBytes).toInt()
            val samples = LongArray(samplesPerRow)
            readTiffRowSamples(
                stripData, rowStart, samples, bitsPerSample, littleEndian, fillOrder
            )
            if (predictor == 2) {
                val stride = if (planar == 2) 1 else samplesPerPixel
                val mask = if (bitsPerSample >= 32) 0xFFFFFFFFL
                else (1L shl bitsPerSample) - 1
                for (i in stride until samples.size) {
                    samples[i] = (samples[i] + samples[i - stride]) and mask
                }
            }
            if (y % sampleStep != 0) continue
            val outY = y / sampleStep
            if (planar == 2) {
                // Merge this plane into partially built pixels.
                for (x in 0 until width step sampleStep) {
                    val outX = x / sampleStep
                    val pixelIndex = outY * outWidth + outX
                    val value = normalize(samples[x])
                    val existing = pixels[pixelIndex]
                    pixels[pixelIndex] = when {
                        photometric == 2 && plane == 0 ->
                            (existing and 0xFF00FFFF.toInt()) or (value shl 16)
                        photometric == 2 && plane == 1 ->
                            (existing and 0xFFFF00FF.toInt()) or (value shl 8)
                        photometric == 2 && plane == 2 ->
                            (existing and 0xFFFFFF00.toInt()) or value
                        photometric == 2 && plane == 3 ->
                            (existing and 0x00FFFFFF) or (value shl 24)
                        plane == 0 -> {
                            var gray = value
                            if (photometric == 0) gray = 255 - gray
                            (existing and 0xFF000000.toInt()) or
                                (gray shl 16) or (gray shl 8) or gray
                        }
                        else ->
                            (existing and 0x00FFFFFF) or (value shl 24)
                    }
                }
                // Planar RGB starts transparent-black; fix alpha if none.
                if (!hasAlpha) {
                    for (x in 0 until width step sampleStep) {
                        val pixelIndex = outY * outWidth + x / sampleStep
                        pixels[pixelIndex] = pixels[pixelIndex] or 0xFF000000.toInt()
                    }
                }
            } else {
                for (x in 0 until width step sampleStep) {
                    pixels[outY * outWidth + x / sampleStep] =
                        packPixel(samples, x * samplesPerPixel)
                }
            }
        }
    }

    return TiffImage(
        width = outWidth,
        height = outHeight,
        pixels = pixels,
        hasAlpha = hasAlpha,
        orientation = orientation,
        sourceWidth = width,
        sourceHeight = height
    )
}

private fun readTiffRowSamples(
    data: ByteArray,
    start: Int,
    out: LongArray,
    bitsPerSample: Int,
    littleEndian: Boolean,
    fillOrder: Int
) {
    when (bitsPerSample) {
        8 -> for (i in out.indices) {
            out[i] = data[start + i].toLong() and 0xFF
        }
        16 -> for (i in out.indices) {
            val p = start + i * 2
            val b0 = data[p].toLong() and 0xFF
            val b1 = data[p + 1].toLong() and 0xFF
            out[i] = if (littleEndian) b0 or (b1 shl 8) else (b0 shl 8) or b1
        }
        32 -> for (i in out.indices) {
            val p = start + i * 4
            var value = 0L
            if (littleEndian) {
                for (k in 3 downTo 0) {
                    value = (value shl 8) or (data[p + k].toLong() and 0xFF)
                }
            } else {
                for (k in 0..3) {
                    value = (value shl 8) or (data[p + k].toLong() and 0xFF)
                }
            }
            out[i] = value
        }
        else -> {
            // Sub-byte samples packed into bytes, MSB-first unless
            // FillOrder=2 (LSB-first).
            val mask = (1 shl bitsPerSample) - 1
            for (i in out.indices) {
                val bitPosition = i * bitsPerSample
                val byteIndex = start + bitPosition / 8
                val bitInByte = bitPosition % 8
                val byte = data[byteIndex].toInt() and 0xFF
                out[i] = if (fillOrder == 2) {
                    ((byte ushr bitInByte) and mask).toLong()
                } else {
                    ((byte ushr (8 - bitsPerSample - bitInByte)) and mask).toLong()
                }
            }
        }
    }
}
