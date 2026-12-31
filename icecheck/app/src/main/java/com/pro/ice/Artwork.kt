package com.pro.ice

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Automatic album artwork discovery (v2.2).
 *
 * Priority: manual selection, downloaded cache, MediaStore album art,
 * local sidecar cover, embedded picture, then online providers
 * (iTunes Search API, then MusicBrainz + Cover Art Archive). Online
 * results must pass [ArtworkMatching.CONFIDENCE_THRESHOLD]; uncertain
 * matches are discarded rather than shown as genuine artwork. Downloads
 * are deduplicated per album, bounded to two concurrent requests, cached
 * on disk for offline reuse, and failures cool down instead of retrying
 * on every scroll or playback.
 */
/** Artwork bitmap plus where it came from in the priority system. */
data class ResolvedArtwork(val bitmap: Bitmap?, val source: ArtworkSourceKind)

object ArtworkEngine {

    private const val USER_AGENT = "ICE/2.3 (Android music player; artwork lookup)"
    private const val MAX_DOWNLOAD_BYTES = 10 * 1024 * 1024
    private const val NOT_FOUND_COOLDOWN_MS = 7L * 24 * 60 * 60 * 1000
    private const val ERROR_COOLDOWN_MS = 12L * 60 * 60 * 1000

    /** Bumped whenever cached artwork changes so composables reload. */
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloadGate = Semaphore(2)
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val embeddedMisses = ConcurrentHashMap.newKeySet<Long>()

    private val memory = object : LruCache<String, ResolvedArtwork>(32 * 1024) {
        override fun sizeOf(key: String, value: ResolvedArtwork): Int =
            ((value.bitmap?.byteCount ?: 0) / 1024).coerceAtLeast(1)
    }

    private fun memoryKey(song: Song, targetPx: Int) = "${song.id}@$targetPx"

    fun peek(song: Song, targetPx: Int): Bitmap? = memory.get(memoryKey(song, targetPx))?.bitmap

    private fun cacheDir(context: Context): File =
        File(context.filesDir, "artwork").apply { mkdirs() }

    private fun downloadedFile(context: Context, song: Song): File =
        File(cacheDir(context), "${ArtworkMatching.cacheKey(song.title, song.artist, song.album)}.jpg")

    private fun manualFile(context: Context, song: Song): File =
        File(cacheDir(context), "manual_${song.id}.jpg")

    fun hasManual(context: Context, song: Song): Boolean = manualFile(context, song).exists()

    /** Permanent metadata was restored into the private cache: reload art. */
    fun onArtworkRestored() {
        memory.evictAll()
        _version.value += 1
    }

    /** Store artwork bytes as the manual cover for a library song id. */
    fun saveManualArtwork(context: Context, songId: Long, bytes: ByteArray) {
        try {
            File(cacheDir(context), "manual_$songId.jpg").writeBytes(bytes)
            _version.value += 1
        } catch (_: Exception) {}
    }

    fun hasCached(context: Context, song: Song): Boolean =
        hasManual(context, song) || downloadedFile(context, song).exists()

    /**
     * Load the best available local artwork, kicking off a bounded online
     * lookup in the background when nothing local exists. Returns null
     * while discovery is pending or when no artwork can be found.
     */
    suspend fun load(context: Context, song: Song, targetPx: Int): Bitmap? =
        loadResolved(context, song, targetPx).bitmap

    /**
     * Centralized artwork resolution with source kind. Priority:
     * 1. individual manual artwork, 2. existing embedded/retrieved artwork
     * (downloaded cache, MediaStore, sidecar, embedded), 3. the user's
     * global default artwork, 4. empty transparent fallback (null bitmap).
     * The global image only fills genuine gaps: online discovery still runs
     * for missing artwork, and a discovered cover replaces the global image
     * because discovery evicts the memory cache and bumps [version].
     */
    suspend fun loadResolved(context: Context, song: Song, targetPx: Int): ResolvedArtwork {
        memory.get(memoryKey(song, targetPx))?.let { return it }
        val local = withContext(Dispatchers.IO) { loadLocalResolved(context, song, targetPx) }
        if (local != null) {
            memory.put(memoryKey(song, targetPx), local)
            return local
        }
        requestOnline(context, song, force = false)
        val global = withContext(Dispatchers.IO) {
            if (GlobalArtworkStore.isAvailable(context)) {
                GlobalArtworkStore.bitmap(context, targetPx)
            } else null
        }
        if (global != null) {
            memory.put(memoryKey(song, targetPx), ResolvedArtwork(global, ArtworkSourceKind.Global))
            return ResolvedArtwork(global, ArtworkSourceKind.Global)
        }
        return ResolvedArtwork(null, ArtworkSourceKind.Transparent)
    }

    /**
     * Called when the global default artwork changes or is removed: visible
     * artwork reloads from the new resolution without a library rescan,
     * notifications pick it up on the next queue build, and widgets refresh.
     * Individual artwork assignments are untouched.
     */
    fun onGlobalArtworkChanged(context: Context) {
        memory.evictAll()
        _version.value += 1
        try {
            IceWidgetUpdater.invalidateArtwork(context.applicationContext)
        } catch (_: Exception) {}
    }

    /**
     * Artwork URI for notification / lock screen / Android Auto metadata,
     * following the same priority for file-addressable sources: manual file,
     * downloaded file, MediaStore artwork, sidecar file, then the global
     * default file. Embedded-only artwork is served by MediaStore in
     * practice; when no URI exists the system shows no artwork.
     */
    fun notificationArtworkUri(context: Context, song: Song): Uri? {
        val manual = manualFile(context, song)
        if (manual.exists() && manual.length() > 0) return Uri.fromFile(manual)
        val downloaded = downloadedFile(context, song)
        if (downloaded.exists() && downloaded.length() > 0) return Uri.fromFile(downloaded)
        song.artworkUri?.let { return it }
        sidecarFile(song)?.let { return Uri.fromFile(it) }
        if (GlobalArtworkStore.isAvailable(context)) {
            return Uri.fromFile(GlobalArtworkStore.file(context))
        }
        return null
    }

    private fun loadLocal(context: Context, song: Song, targetPx: Int): Bitmap? =
        loadLocalResolved(context, song, targetPx)?.bitmap

    private fun loadLocalResolved(
        context: Context,
        song: Song,
        targetPx: Int
    ): ResolvedArtwork? {
        // 1. Explicit manual selection.
        decodeFile(manualFile(context, song), targetPx)?.let {
            return ResolvedArtwork(it, ArtworkSourceKind.Manual)
        }
        // 2. Previously downloaded artwork (only fetched after local misses,
        //    so it never replaces good embedded art).
        decodeFile(downloadedFile(context, song), targetPx)?.let {
            return ResolvedArtwork(it, ArtworkSourceKind.Retrieved)
        }
        // 3. MediaStore album art (derived from embedded artwork).
        mediaStoreArtwork(context, song, targetPx)?.let {
            return ResolvedArtwork(it, ArtworkSourceKind.Retrieved)
        }
        // 4. Local sidecar cover next to the audio file.
        sidecarArtwork(song, targetPx)?.let {
            return ResolvedArtwork(it, ArtworkSourceKind.Retrieved)
        }
        // 5. Embedded picture straight from the file.
        embeddedArtwork(context, song, targetPx)?.let {
            return ResolvedArtwork(it, ArtworkSourceKind.Retrieved)
        }
        return null
    }

    private fun mediaStoreArtwork(context: Context, song: Song, targetPx: Int): Bitmap? {
        val uri = song.artworkUri ?: return null
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.loadThumbnail(
                    uri, Size(targetPx.coerceAtLeast(96), targetPx.coerceAtLeast(96)), null
                )
            } else {
                context.contentResolver.openInputStream(uri)?.use { decodeStream(it.readBytes(), targetPx) }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun sidecarFile(song: Song): File? {
        val path = song.path ?: return null
        val folder = File(path).parentFile ?: return null
        val names = listOf("cover.jpg", "cover.png", "folder.jpg", "folder.png", "front.jpg", "album.jpg")
        return names.map { File(folder, it) }
            .firstOrNull { it.exists() && it.canRead() && it.length() > 0 }
    }

    private fun sidecarArtwork(song: Song, targetPx: Int): Bitmap? =
        sidecarFile(song)?.let { decodeFile(it, targetPx) }

    private fun embeddedArtwork(context: Context, song: Song, targetPx: Int): Bitmap? {
        if (song.id in embeddedMisses) return null
        var retriever: MediaMetadataRetriever? = null
        return try {
            retriever = MediaMetadataRetriever()
            retriever.setDataSource(context, song.uri)
            val bytes = retriever.embeddedPicture
            val bitmap = bytes?.let { decodeStream(it, targetPx) }
            if (bitmap == null) embeddedMisses += song.id
            bitmap
        } catch (_: Exception) {
            embeddedMisses += song.id
            null
        } finally {
            try { retriever?.release() } catch (_: Exception) {}
        }
    }

    // ------------------------------------------------------------------
    // Online discovery
    // ------------------------------------------------------------------

    /** Queue an online lookup if settings, network and cooldowns allow. */
    fun requestOnline(context: Context, song: Song, force: Boolean, checkLocalFirst: Boolean = false) {
        if (!force) {
            if (!IcePrefs.artworkDiscovery(context)) return
            if (!IcePrefs.artworkAutoDownload(context)) return
            if (IcePrefs.artworkWifiOnly(context) && !isWifi(context)) return
            if (inCooldown(context, song)) return
        }
        if (!isOnline(context)) return
        val key = ArtworkMatching.cacheKey(song.title, song.artist, song.album)
        if (!inFlight.add(key)) return
        val appContext = context.applicationContext
        scope.launch {
            try {
                downloadGate.withPermit {
                    // Bulk refresh skips albums that already have local art,
                    // so embedded covers are never needlessly re-downloaded.
                    val skip = checkLocalFirst && loadLocal(appContext, song, 96) != null
                    // Another track of the same album may have filled the cache.
                    if (!skip && (!downloadedFile(appContext, song).exists() || force)) {
                        discover(appContext, song)
                    }
                }
            } finally {
                inFlight.remove(key)
            }
        }
    }

    /** Explicit per-song refresh: bypasses cooldowns and auto-download gate. */
    suspend fun refreshSong(context: Context, song: Song): Boolean {
        if (!isOnline(context)) return false
        val key = ArtworkMatching.cacheKey(song.title, song.artist, song.album)
        if (!inFlight.add(key)) return false
        return try {
            withContext(Dispatchers.IO) {
                downloadGate.withPermit { discover(context.applicationContext, song) }
            }
        } finally {
            inFlight.remove(key)
        }
    }

    /** Queue discovery for every distinct album missing cached artwork. */
    fun refreshMissing(context: Context, songs: List<Song>): Int {
        val appContext = context.applicationContext
        val seen = HashSet<String>()
        var queued = 0
        for (song in songs) {
            val key = ArtworkMatching.cacheKey(song.title, song.artist, song.album)
            if (!seen.add(key)) continue
            if (hasCached(appContext, song)) continue
            // Skip albums MediaStore already serves; checked cheaply by URI
            // presence plus the worker's local re-check before downloading.
            requestOnline(appContext, song, force = true, checkLocalFirst = true)
            queued++
        }
        return queued
    }

    private data class Candidate(val imageUrl: String, val source: String, val confidence: Float)

    private interface ArtworkProvider {
        suspend fun search(context: Context, song: Song): Candidate?
    }

    private val providers: List<ArtworkProvider> = listOf(ITunesProvider, MusicBrainzProvider)

    private suspend fun discover(context: Context, song: Song): Boolean {
        var sawError = false
        for (provider in providers) {
            val candidate = try {
                provider.search(context, song)
            } catch (_: Exception) {
                sawError = true
                null
            } ?: continue
            if (candidate.confidence < ArtworkMatching.CONFIDENCE_THRESHOLD) continue
            val saved = try {
                downloadAndCache(context, song, candidate)
            } catch (_: Exception) {
                sawError = true
                false
            }
            if (saved) {
                clearFailure(context, song)
                memory.evictAll()
                _version.value += 1
                return true
            }
        }
        recordFailure(context, song, if (sawError) "error" else "notfound")
        return false
    }

    private fun maxDimension(context: Context): Int = when (IcePrefs.artworkQuality(context)) {
        "saver" -> 300
        "high" -> 1200
        else -> 600
    }

    private fun downloadAndCache(context: Context, song: Song, candidate: Candidate): Boolean {
        val bytes = httpGetBytes(candidate.imageUrl) ?: return false
        val bitmap = decodeStream(bytes, maxDimension(context)) ?: return false
        if (bitmap.width < 80 || bitmap.height < 80) return false
        val target = downloadedFile(context, song)
        val temp = File(target.parentFile, target.name + ".tmp")
        temp.outputStream().use { out ->
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)) return false
        }
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
        File(target.parentFile, target.nameWithoutExtension + ".meta").writeText(
            "source=${candidate.source}\nconfidence=${candidate.confidence}\n" +
                "artist=${song.artist}\nalbum=${song.album}\n"
        )
        // v2.12: also preserve permanently outside private storage.
        try {
            PermanentMusicMetadataManager.preserveArtworkAsync(
                context, song, target.readBytes(),
                candidate.source.lowercase(), manual = false
            )
        } catch (_: Exception) {}
        return true
    }

    // ------------------------------------------------------------------
    // Providers
    // ------------------------------------------------------------------

    private object ITunesProvider : ArtworkProvider {
        override suspend fun search(context: Context, song: Song): Candidate? {
            val albumKnown = !ArtworkMatching.isUnknown(song.album)
            val term = if (albumKnown) "${song.artist} ${song.album}" else "${song.artist} ${song.title}"
            val entity = if (albumKnown) "album" else "song"
            val url = "https://itunes.apple.com/search?term=${encode(term)}" +
                "&media=music&entity=$entity&limit=10"
            val json = httpGetText(url) ?: return null
            val results = JSONObject(json).optJSONArray("results") ?: return null
            val size = when (IcePrefs.artworkQuality(context)) {
                "saver" -> "300x300"
                "high" -> "1200x1200"
                else -> "600x600"
            }
            var best: Candidate? = null
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val artwork = item.optString("artworkUrl100").takeIf { it.isNotBlank() } ?: continue
                val confidence = ArtworkMatching.confidence(
                    songTitle = song.title,
                    songArtist = song.artist,
                    songAlbum = song.album,
                    candidateTitle = item.optString("trackName"),
                    candidateArtist = item.optString("artistName"),
                    candidateAlbum = item.optString("collectionName")
                )
                val imageUrl = artwork.replace("100x100", size)
                if (best == null || confidence > best.confidence) {
                    best = Candidate(imageUrl, "iTunes", confidence)
                }
            }
            return best
        }
    }

    private object MusicBrainzProvider : ArtworkProvider {
        private val rateMutex = Mutex()
        @Volatile private var lastRequestMs = 0L

        /** MusicBrainz asks for at most one request per second. */
        private suspend fun <T> rateLimited(block: () -> T): T = rateMutex.withLock {
            val wait = 1100L - (System.currentTimeMillis() - lastRequestMs)
            if (wait > 0) delay(wait)
            lastRequestMs = System.currentTimeMillis()
            block()
        }

        override suspend fun search(context: Context, song: Song): Candidate? {
            val albumKnown = !ArtworkMatching.isUnknown(song.album)
            val query = if (albumKnown) {
                "release:\"${lucene(song.album)}\" AND artist:\"${lucene(song.artist)}\""
            } else {
                "recording:\"${lucene(song.title)}\" AND artist:\"${lucene(song.artist)}\""
            }
            val kind = if (albumKnown) "release" else "recording"
            val url = "https://musicbrainz.org/ws/2/$kind/?query=${encode(query)}&fmt=json&limit=5"
            val json = rateLimited { httpGetText(url) } ?: return null
            val root = JSONObject(json)
            val items = root.optJSONArray(if (albumKnown) "releases" else "recordings") ?: return null
            val coverSize = when (IcePrefs.artworkQuality(context)) {
                "saver" -> "front-250"
                "high" -> "front-1200"
                else -> "front-500"
            }
            var best: Candidate? = null
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val artistCredit = item.optJSONArray("artist-credit")
                    ?.optJSONObject(0)?.optString("name").orEmpty()
                val release = if (albumKnown) item
                    else item.optJSONArray("releases")?.optJSONObject(0) ?: continue
                val mbid = release.optString("id").takeIf { it.isNotBlank() } ?: continue
                val confidence = ArtworkMatching.confidence(
                    songTitle = song.title,
                    songArtist = song.artist,
                    songAlbum = song.album,
                    candidateTitle = if (albumKnown) "" else item.optString("title"),
                    candidateArtist = artistCredit,
                    candidateAlbum = release.optString("title")
                )
                val imageUrl = "https://coverartarchive.org/release/$mbid/$coverSize"
                if (best == null || confidence > best.confidence) {
                    best = Candidate(imageUrl, "MusicBrainz + Cover Art Archive", confidence)
                }
            }
            // Cover Art Archive 404s when a release has no front cover; the
            // download step treats that as a miss for this provider.
            return best
        }

        private fun lucene(value: String): String = value.replace("\"", " ").trim()
    }

    // ------------------------------------------------------------------
    // Manual artwork, cache management
    // ------------------------------------------------------------------

    /**
     * Store a user-picked image as this song's manual cover, through the
     * same robust pipeline as global artwork (v2.10): single capped read,
     * format sniffing, ImageDecoder + BitmapFactory dual decode, SVG/TIFF
     * subset decoders, EXIF orientation, transparency preserved (PNG when
     * the image has real alpha, JPEG q90 otherwise; loaders sniff content,
     * so the historical .jpg file name is kept), atomic replace so a
     * failed import never destroys the previous manual cover.
     */
    suspend fun saveManual(context: Context, song: Song, uri: Uri): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val result = ArtworkImageDecoder.decodeUri(
                    context.applicationContext, uri, 1200
                )
                val bitmap = (result as? ArtworkDecodeResult.Success)?.bitmap
                    ?: return@withContext false
                val encoded = ArtworkImageDecoder.encodeForStorage(bitmap)
                if (!ArtworkImageDecoder.writeAtomically(
                        manualFile(context, song), encoded
                    )
                ) {
                    return@withContext false
                }
                memory.evictAll()
                _version.value += 1
                // v2.12: manual artwork is preserved permanently too.
                PermanentMusicMetadataManager.preserveArtworkAsync(
                    context.applicationContext, song, encoded, "manual", manual = true
                )
                true
            } catch (_: Exception) {
                false
            } catch (_: OutOfMemoryError) {
                false
            }
        }

    fun removeManual(context: Context, song: Song) {
        manualFile(context, song).delete()
        memory.evictAll()
        _version.value += 1
        PermanentMusicMetadataManager.launch {
            PermanentMusicMetadataManager.removeManualArtwork(
                context.applicationContext, song
            )
        }
    }

    /** Downloaded-artwork count and total bytes (manual selections excluded). */
    fun cacheStats(context: Context): Pair<Int, Long> {
        val files = cacheDir(context).listFiles()
            ?.filter {
                it.extension == "jpg" && !it.name.startsWith("manual_") &&
                    it.name != GlobalArtworkStore.FILE_NAME
            }
            ?: emptyList()
        return files.size to files.sumOf { it.length() }
    }

    /** Delete downloaded artwork and failure cooldowns; manual art is kept. */
    fun clearCache(context: Context): Int {
        var deleted = 0
        cacheDir(context).listFiles()?.forEach { file ->
            // Manual covers and the global default artwork are user
            // selections, not cache; clearing must never delete them.
            if (!file.name.startsWith("manual_") &&
                file.name != GlobalArtworkStore.FILE_NAME &&
                !file.name.startsWith(GlobalArtworkStore.FILE_NAME) &&
                file.delete()
            ) deleted++
        }
        failurePrefs(context).edit().clear().apply()
        embeddedMisses.clear()
        memory.evictAll()
        _version.value += 1
        return deleted
    }

    // ------------------------------------------------------------------
    // Failure cooldowns
    // ------------------------------------------------------------------

    private fun failurePrefs(context: Context) =
        context.getSharedPreferences("ice_artwork_failures", Context.MODE_PRIVATE)

    private fun failureKey(song: Song): String =
        ArtworkMatching.cacheKey(song.title, song.artist, song.album)

    private fun inCooldown(context: Context, song: Song): Boolean {
        val raw = failurePrefs(context).getString(failureKey(song), null) ?: return false
        val parts = raw.split(":", limit = 2)
        val timestamp = parts.getOrNull(0)?.toLongOrNull() ?: return false
        val window = if (parts.getOrNull(1) == "notfound") NOT_FOUND_COOLDOWN_MS else ERROR_COOLDOWN_MS
        return System.currentTimeMillis() - timestamp < window
    }

    private fun recordFailure(context: Context, song: Song, kind: String) {
        failurePrefs(context).edit()
            .putString(failureKey(song), "${System.currentTimeMillis()}:$kind")
            .apply()
    }

    private fun clearFailure(context: Context, song: Song) {
        failurePrefs(context).edit().remove(failureKey(song)).apply()
    }

    // ------------------------------------------------------------------
    // Network + decoding helpers
    // ------------------------------------------------------------------

    fun isOnline(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun isWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun httpGetText(url: String): String? =
        httpGetBytes(url)?.toString(Charsets.UTF_8)

    private fun httpGetBytes(url: String): ByteArray? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json, image/*")
            }
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_DOWNLOAD_BYTES) return null
                    output.write(buffer, 0, read)
                }
                output.toByteArray()
            }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun decodeFile(file: File, targetPx: Int): Bitmap? {
        if (!file.exists() || file.length() == 0L) return null
        return try {
            decodeStream(file.readBytes(), targetPx)
        } catch (_: Exception) {
            null
        }
    }

    /** Sampled decode so list thumbnails never hold full-size bitmaps. */
    private fun decodeStream(bytes: ByteArray, targetPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetPx &&
            bounds.outHeight / (sample * 2) >= targetPx
        ) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    /** Dominant + complementary colors sampled from artwork pixels. */
    fun palette(bitmap: Bitmap): Pair<android.graphics.Color, android.graphics.Color>? {
        return try {
            val scaled = Bitmap.createScaledBitmap(bitmap, 24, 24, true)
            var r = 0L; var g = 0L; var b = 0L; var count = 0
            var bestSat = -1f; var br = 0; var bg = 0; var bb = 0
            for (x in 0 until 24) for (y in 0 until 24) {
                val pixel = scaled.getPixel(x, y)
                val pr = android.graphics.Color.red(pixel)
                val pg = android.graphics.Color.green(pixel)
                val pb = android.graphics.Color.blue(pixel)
                val max = maxOf(pr, pg, pb); val min = minOf(pr, pg, pb)
                val sat = if (max == 0) 0f else (max - min).toFloat() / max
                if (sat > bestSat && max in 40..235) {
                    bestSat = sat; br = pr; bg = pg; bb = pb
                }
                r += pr; g += pg; b += pb; count++
            }
            if (count == 0) return null
            val dominant = if (bestSat > 0.25f) {
                android.graphics.Color.valueOf(br / 255f, bg / 255f, bb / 255f)
            } else {
                android.graphics.Color.valueOf(
                    (r / count) / 255f, (g / count) / 255f, (b / count) / 255f
                )
            }
            val hsv = FloatArray(3)
            android.graphics.Color.colorToHSV(dominant.toArgb(), hsv)
            hsv[0] = (hsv[0] + 150f) % 360f
            hsv[1] = (hsv[1] * 0.85f).coerceIn(0f, 1f)
            val complementary = android.graphics.Color.valueOf(
                android.graphics.Color.HSVToColor(hsv)
            )
            dominant to complementary
        } catch (_: Exception) {
            null
        }
    }
}
