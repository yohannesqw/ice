package com.pro.ice

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import java.io.File
import java.security.MessageDigest

/**
 * Global Custom Default Artwork storage (v2.8, decoder rebuilt in v2.10).
 *
 * The selected image is read once, decoded through [ArtworkImageDecoder]
 * (ImageDecoder + BitmapFactory dual path, plus SVG/TIFF subset decoders),
 * downscaled to at most 1024 px and copied into app internal storage
 * (files/artwork/global_default.img), so it survives restarts and deletion
 * of the source photo. Transparency is preserved (PNG when the image has
 * real alpha, JPEG q90 otherwise). Configuration lives in prefs via
 * [IcePrefs]. Resolution/priority lives in [ArtworkEngine].
 *
 * All decode entry points are blocking; callers must use Dispatchers.IO
 * (GlobalArtworkSettings preview/apply already do).
 */
object GlobalArtworkStore {

    const val FILE_NAME = "global_default.img"
    private const val MAX_DIMENSION_PX = 1024

    private val bitmapCache = object : LruCache<String, Bitmap>(16 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.byteCount / 1024).coerceAtLeast(1)
    }

    /** Cached availability probe: (version, length, mtime) -> decodable. */
    @Volatile private var availabilityProbe: Triple<Long, Long, Boolean>? = null

    fun config(context: Context): GlobalArtworkConfig =
        GlobalArtworkConfig.parse(IcePrefs.globalArtworkConfig(context))

    private fun artworkDir(context: Context): File =
        File(context.filesDir, "artwork").apply { mkdirs() }

    fun file(context: Context): File = File(artworkDir(context), FILE_NAME)

    /**
     * True only when a global image is configured AND the stored copy still
     * exists and decodes. A missing/corrupt file reports false so resolution
     * falls through to the generated placeholder instead of crashing.
     */
    fun isAvailable(context: Context): Boolean {
        val cfg = config(context)
        if (!cfg.isConfigured) return false
        val f = file(context)
        if (!f.exists() || f.length() == 0L) return false
        val probeKey = Triple(cfg.version, f.length(), f.lastModified())
        availabilityProbe?.let { (version, length, ok) ->
            if (version == probeKey.first && length == probeKey.second) return ok
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, bounds)
        val ok = bounds.outWidth > 0 && bounds.outHeight > 0
        availabilityProbe = Triple(cfg.version, f.length(), ok)
        return ok
    }

    /** Configured in prefs but the stored copy is gone/unreadable. */
    fun isUnavailable(context: Context): Boolean =
        config(context).isConfigured && !isAvailable(context)

    /** Sampled decode of the stored global image, cached per version+size. */
    fun bitmap(context: Context, targetPx: Int): Bitmap? {
        val cfg = config(context)
        if (!cfg.isConfigured) return null
        val key = globalBitmapCacheKey(cfg.version, targetPx)
        bitmapCache.get(key)?.let { return it }
        val f = file(context)
        if (!f.exists() || f.length() == 0L ||
            f.length() > MAX_IMAGE_SOURCE_BYTES
        ) {
            return null
        }
        val bytes = try {
            f.readBytes()
        } catch (_: Exception) {
            return null
        } catch (_: OutOfMemoryError) {
            return null
        }
        // Stored copies are already oriented and at most 1024 px.
        val result = ArtworkImageDecoder.decodeBytes(
            bytes, targetPx, applyExifOrientation = false
        )
        val decoded = (result as? ArtworkDecodeResult.Success)?.bitmap ?: return null
        bitmapCache.put(key, decoded)
        return decoded
    }

    /**
     * Decode a not-yet-applied picker selection for preview, with the
     * specific failure (unreadable / too large / unsupported format /
     * corrupt) instead of a generic message. Blocking; call on IO.
     */
    fun previewResult(
        context: Context,
        uri: Uri,
        targetPx: Int = 512
    ): ArtworkDecodeResult =
        ArtworkImageDecoder.decodeUri(context.applicationContext, uri, targetPx)

    /** Sampled preview decode of a not-yet-applied picker selection. */
    fun previewBitmap(context: Context, uri: Uri, targetPx: Int = 512): Bitmap? =
        (previewResult(context, uri, targetPx) as? ArtworkDecodeResult.Success)?.bitmap

    /**
     * Validate, downscale and store [uri] as the global default artwork.
     * Returns null on success or a specific user-facing error message; on
     * failure the previous global artwork (if any) is kept untouched.
     * Blocking; call on IO.
     */
    fun applyImage(context: Context, uri: Uri): String? {
        val appContext = context.applicationContext
        val decoded = when (
            val result = ArtworkImageDecoder.decodeUri(
                appContext, uri, MAX_DIMENSION_PX
            )
        ) {
            is ArtworkDecodeResult.Success -> result.bitmap
            is ArtworkDecodeResult.Failure -> return result.message
        }
        val bytes = try {
            ArtworkImageDecoder.encodeForStorage(decoded)
        } catch (e: ImageDecodeException) {
            return e.detail ?: "That image could not be saved. Try another image."
        } catch (_: OutOfMemoryError) {
            return imageDecodeErrorMessage(ImageDecodeErrorKind.OUT_OF_MEMORY)
        }
        val target = file(appContext)
        if (!ArtworkImageDecoder.writeAtomically(target, bytes)) {
            return "That image could not be saved inside ICE. " +
                "Your previous global artwork was kept."
        }
        val version = contentVersion(bytes)
        val previous = config(appContext)
        IcePrefs.setGlobalArtworkConfig(
            appContext,
            previous.copy(fileName = FILE_NAME, version = version).serialize()
        )
        availabilityProbe = null
        bitmapCache.evictAll()
        ArtworkEngine.onGlobalArtworkChanged(appContext)
        // v2.12: preserve the global default outside private storage.
        PermanentMusicMetadataManager.launch {
            PermanentMusicMetadataManager.preserveGlobalArtwork(
                appContext, bytes, IcePrefs.globalArtworkConfig(appContext).orEmpty()
            )
        }
        return null
    }

    /** Remove the global image. [resetOptions] also resets mode/corner. */
    fun remove(context: Context, resetOptions: Boolean) {
        val appContext = context.applicationContext
        try { file(appContext).delete() } catch (_: Exception) {}
        val previous = config(appContext)
        val updated = if (resetOptions) {
            GlobalArtworkConfig.DEFAULT
        } else {
            previous.copy(fileName = null, version = 0L)
        }
        IcePrefs.setGlobalArtworkConfig(appContext, updated.serialize())
        availabilityProbe = null
        bitmapCache.evictAll()
        ArtworkEngine.onGlobalArtworkChanged(appContext)
    }

    /** Update display mode / corner radius without touching the image. */
    fun updateDisplay(
        context: Context,
        mode: GlobalArtworkDisplayMode,
        cornerRadiusDp: Float
    ) {
        val appContext = context.applicationContext
        val updated = config(appContext).copy(
            mode = mode,
            cornerRadiusDp = if (cornerRadiusDp < 0f) -1f else clampCornerRadius(cornerRadiusDp)
        )
        IcePrefs.setGlobalArtworkConfig(appContext, updated.serialize())
        ArtworkEngine.onGlobalArtworkChanged(appContext)
    }

    private fun contentVersion(bytes: ByteArray): Long {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        var value = 0L
        for (i in 0 until 8) {
            value = (value shl 8) or (digest[i].toLong() and 0xFF)
        }
        // Version 0 means "not configured"; never emit it.
        return if (value == 0L) 1L else value
    }
}
