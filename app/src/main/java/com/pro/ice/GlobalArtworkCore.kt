package com.pro.ice

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Global Custom Default Artwork (v2.8) — pure logic.
 *
 * One user-selected image fills in wherever a song/album genuinely has no
 * artwork of its own. Priority is strict: individual manual artwork, then
 * existing embedded/retrieved artwork, then the global default, then the
 * empty transparent fallback. The global image never replaces valid artwork.
 */

/** Where a resolved artwork bitmap came from. */
enum class ArtworkSourceKind { Manual, Retrieved, Global, Transparent }

/**
 * Resolve the artwork source from what is available. [hasRetrieved] covers
 * downloaded, MediaStore, sidecar and embedded artwork. [hasGlobal] must
 * already reflect that the stored global file exists and decodes; a missing
 * or corrupt global file resolves to [ArtworkSourceKind.Transparent] (empty).
 */
fun resolveArtworkSource(
    hasManual: Boolean,
    hasRetrieved: Boolean,
    hasGlobal: Boolean
): ArtworkSourceKind = when {
    hasManual -> ArtworkSourceKind.Manual
    hasRetrieved -> ArtworkSourceKind.Retrieved
    hasGlobal -> ArtworkSourceKind.Global
    else -> ArtworkSourceKind.Transparent
}

/**
 * How the global image is fitted into an artwork frame. None of these
 * distort the image:
 * - [Fill]: crop to fill the frame, anchored to the top (keeps faces/heads).
 * - [Fit]: whole image visible, letterboxed on the glass background.
 * - [CenterCrop]: crop to fill the frame, centered.
 */
enum class GlobalArtworkDisplayMode(val label: String, val description: String) {
    Fill("Fill", "Fills the frame, cropped from the top"),
    Fit("Fit", "Whole image visible, letterboxed"),
    CenterCrop("Center Crop", "Fills the frame, cropped from the center");

    companion object {
        fun parse(raw: String?): GlobalArtworkDisplayMode =
            entries.firstOrNull { it.name == raw } ?: CenterCrop
    }
}

/** Source-pixel rectangle kept when fitting an image into a frame. */
data class CropRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/**
 * Crop rectangle (in source pixels) for [mode] fitting a srcW×srcH image
 * into a dstW×dstH frame without distortion. Fit keeps the whole image;
 * Fill and CenterCrop keep the largest sub-rectangle with the frame's
 * aspect ratio, anchored top or center respectively.
 */
fun globalArtworkCropRect(
    srcW: Int,
    srcH: Int,
    dstW: Int,
    dstH: Int,
    mode: GlobalArtworkDisplayMode
): CropRect {
    val sw = max(1, srcW).toFloat()
    val sh = max(1, srcH).toFloat()
    if (mode == GlobalArtworkDisplayMode.Fit || dstW <= 0 || dstH <= 0) {
        return CropRect(0f, 0f, sw, sh)
    }
    val dstAspect = dstW.toFloat() / dstH.toFloat()
    val srcAspect = sw / sh
    return if (srcAspect > dstAspect) {
        // Source is wider: crop left/right, keep full height.
        val keepW = sh * dstAspect
        val left = (sw - keepW) / 2f
        CropRect(left, 0f, left + keepW, sh)
    } else {
        // Source is taller: crop top/bottom, keep full width.
        val keepH = sw / dstAspect
        val top = if (mode == GlobalArtworkDisplayMode.Fill) 0f else (sh - keepH) / 2f
        CropRect(0f, top, sw, top + keepH)
    }
}

/** Target size when downscaling so the longest side is at most [maxPx]. */
fun downscaleTarget(width: Int, height: Int, maxPx: Int): Pair<Int, Int> {
    if (width <= 0 || height <= 0 || maxPx <= 0) return max(1, width) to max(1, height)
    val longest = max(width, height)
    if (longest <= maxPx) return width to height
    val scale = maxPx.toFloat() / longest.toFloat()
    return max(1, (width * scale).roundToInt()) to max(1, (height * scale).roundToInt())
}

/** Power-of-two sample size so sampled decode stays at/above [targetPx]. */
fun artworkSampleSize(width: Int, height: Int, targetPx: Int): Int {
    if (width <= 0 || height <= 0 || targetPx <= 0) return 1
    var sample = 1
    while (width / (sample * 2) >= targetPx && height / (sample * 2) >= targetPx) {
        sample *= 2
    }
    return sample
}

/** Persisted global artwork configuration (prefs; image file in app storage). */
data class GlobalArtworkConfig(
    /** File name inside files/artwork, or null when not configured. */
    val fileName: String? = null,
    /** Content hash/version; changes whenever the image is replaced. */
    val version: Long = 0L,
    val mode: GlobalArtworkDisplayMode = GlobalArtworkDisplayMode.CenterCrop,
    /** Corner radius in dp; -1 follows the ICE design default. */
    val cornerRadiusDp: Float = -1f
) {
    val isConfigured: Boolean get() = !fileName.isNullOrBlank() && version != 0L

    fun serialize(): String = listOf(
        "v1",
        fileName ?: "",
        version.toString(),
        mode.name,
        cornerRadiusDp.toString()
    ).joinToString("|")

    companion object {
        val DEFAULT = GlobalArtworkConfig()

        fun parse(raw: String?): GlobalArtworkConfig {
            if (raw.isNullOrBlank()) return DEFAULT
            val parts = raw.split("|")
            if (parts.size < 5 || parts[0] != "v1") return DEFAULT
            return GlobalArtworkConfig(
                fileName = parts[1].takeIf { it.isNotBlank() },
                version = parts[2].toLongOrNull() ?: 0L,
                mode = GlobalArtworkDisplayMode.parse(parts[3]),
                cornerRadiusDp = (parts[4].toFloatOrNull() ?: -1f).coerceIn(-1f, 64f)
            )
        }
    }
}

/**
 * Palette cache key for a track. Global-fallback tracks share one key based
 * on the global image version, completely separate from per-album keys, so a
 * global image can never overwrite a song's own artwork palette and changing
 * the global image only invalidates the global palette.
 */
fun globalPaletteCacheKey(globalVersion: Long): String = "global-artwork:$globalVersion"

fun paletteKeyForSource(
    source: ArtworkSourceKind,
    albumKey: String,
    globalVersion: Long
): String = when (source) {
    ArtworkSourceKind.Global -> globalPaletteCacheKey(globalVersion)
    else -> albumKey
}

/** Memory-cache key for a decoded global bitmap at a target size. */
fun globalBitmapCacheKey(version: Long, targetPx: Int): String =
    "global@$version/$targetPx"

/**
 * Normalize a MIME type for comparison: lowercase, trimmed, parameters
 * ("; charset=...") stripped. Null/blank stays null.
 */
fun normalizeArtworkMime(mimeType: String?): String? =
    mimeType?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

/**
 * Whether a MIME type is one Android's image decoder can normally handle.
 *
 * This is advisory only — the chooser's real validation is decoding the
 * image (see GlobalArtworkStore), because providers and decoders report
 * missing/generic types for perfectly valid images, and modern phone
 * photos are often HEIC/HEIF rather than JPEG. Unknown, missing or generic
 * types therefore do NOT count as unsupported; only a type that is clearly
 * not a decodable image does.
 */
fun isSupportedGlobalArtworkMime(mimeType: String?): Boolean {
    val mime = normalizeArtworkMime(mimeType) ?: return true
    return when (mime) {
        // Generic/unknown: let the decoder decide.
        "application/octet-stream", "binary/octet-stream", "*/*", "image/*" -> true
        "image/jpeg", "image/jpg", "image/png", "image/webp",
        "image/gif", "image/bmp", "image/x-ms-bmp", "image/x-bmp",
        "image/heic", "image/heif", "image/heic-sequence", "image/heif-sequence",
        "image/avif", "image/tiff", "image/svg+xml" -> true
        else -> false
    }
}

/**
 * Sniff an image format from magic bytes, returning its MIME type or null
 * when unrecognized. Delegates to [sniffImageFormat] (ImageDecodeCore),
 * which covers JPEG/PNG/WebP/GIF/BMP, the ISO-BMFF family (HEIC/HEIF/AVIF
 * via ftyp brands), TIFF and SVG. Used for diagnostics/tests; acceptance
 * itself is decided by actually decoding.
 */
fun sniffArtworkFormat(bytes: ByteArray): String? =
    sniffImageFormat(bytes).takeIf { it.decodable }?.mimeType

/** Clamp helper kept pure for tests. */
fun clampCornerRadius(dp: Float): Float = min(64f, max(0f, dp))
