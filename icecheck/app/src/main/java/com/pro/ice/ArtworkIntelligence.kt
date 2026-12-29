package com.pro.ice

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.work.Constraints
import androidx.work.Worker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * ICE Artwork Intelligence (v2.12): batch discovery of missing artwork and
 * verified upgrades of low-quality artwork. Providers: iTunes Search,
 * Deezer public search (curl-verified 2026-12-28, cover_xl 1000px) and
 * MusicBrainz + Cover Art Archive. Confidence gates every automatic apply;
 * uncertain candidates go to a persistent review queue, never auto-applied.
 * Manual artwork is never replaced. Previous artwork is kept until the
 * replacement is downloaded, validated and permanently stored.
 */
object ArtworkIntelligence {

    data class ScanState(
        val running: Boolean = false,
        val paused: Boolean = false,
        val total: Int = 0,
        val scanned: Int = 0,
        val missing: Int = 0,
        val filled: Int = 0,
        val upgraded: Int = 0,
        val failed: Int = 0,
        val reviewQueued: Int = 0,
        val message: String = ""
    )

    data class ReviewItem(
        val stableKey: String,
        val songId: Long,
        val title: String,
        val artist: String,
        val album: String,
        val imageUrl: String,
        val source: String,
        val confidence: Float
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(ScanState())
    val state: StateFlow<ScanState> = _state
    private val _review = MutableStateFlow<List<ReviewItem>>(emptyList())
    val review: StateFlow<List<ReviewItem>> = _review
    @Volatile private var scanJob: Job? = null
    @Volatile private var pauseRequested = false
    private val musicBrainzMutex = Mutex()
    @Volatile private var lastMusicBrainzMs = 0L
    private val resultCache = HashMap<String, List<PermanentCore.ArtworkCandidate>>()

    private const val USER_AGENT = "ICE/2.12 (Android music player; artwork lookup)"
    private const val RESCAN_COOLDOWN_MS = 7L * 24 * 3600 * 1000

    fun startScan(context: Context, songs: List<Song>) {
        if (_state.value.running) return
        val app = context.applicationContext
        pauseRequested = false
        scanJob = scope.launch {
            try {
                runScan(app, songs)
            } catch (_: CancellationException) {
                _state.value = _state.value.copy(
                    running = false, paused = false, message = "Scan cancelled"
                )
            }
        }
    }

    fun pauseScan() {
        pauseRequested = true
        _state.value = _state.value.copy(paused = true, message = "Pausing after current tracks…")
    }

    fun resumeScan(context: Context, songs: List<Song>) {
        pauseRequested = false
        if (!_state.value.running) startScan(context, songs)
        else _state.value = _state.value.copy(paused = false, message = "Scanning…")
    }

    fun cancelScan() {
        scanJob?.cancel()
        scanJob = null
    }

    /** Persistent background scan via WorkManager (unique work). The worker
     *  reloads the library itself, so it survives process death. */
    fun enqueueBackgroundScan(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(
                if (PermanentPrefs.wifiOnly(context)) NetworkType.UNMETERED
                else NetworkType.CONNECTED
            )
            .build()
        val request = OneTimeWorkRequestBuilder<ArtworkScanWorker>()
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork("ice-artwork-scan", ExistingWorkPolicy.KEEP, request)
    }

    fun cancelBackgroundScan(context: Context) {
        WorkManager.getInstance(context.applicationContext)
            .cancelUniqueWork("ice-artwork-scan")
        cancelScan()
    }

    private data class CurrentArt(
        val width: Int, val height: Int, val manual: Boolean, val has: Boolean
    )

    private fun currentArtwork(context: Context, song: Song, entry: ManifestEntry?): CurrentArt {
        if (entry != null && entry.artworkFile.isNotBlank()) {
            return CurrentArt(
                entry.artworkWidth, entry.artworkHeight, entry.artworkManual, true
            )
        }
        val dir = File(context.filesDir, "artwork")
        val manual = File(dir, "manual_${song.id}.jpg")
        if (manual.exists() && manual.length() > 0) {
            val (w, h) = boundsOf(manual)
            return CurrentArt(w, h, true, w > 0)
        }
        val downloaded = File(
            dir, "${ArtworkMatching.cacheKey(song.title, song.artist, song.album)}.jpg"
        )
        if (downloaded.exists() && downloaded.length() > 0) {
            val (w, h) = boundsOf(downloaded)
            return CurrentArt(w, h, false, w > 0)
        }
        // MediaStore/embedded artwork counts as existing; size unknown here,
        // treated as album tier so only a clearly better cover upgrades it.
        if (song.artworkUri != null) return CurrentArt(500, 500, false, true)
        return CurrentArt(0, 0, false, false)
    }

    private fun boundsOf(file: File): Pair<Int, Int> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        return options.outWidth to options.outHeight
    }

    suspend fun runScan(context: Context, songs: List<Song>) {
        val mode = PermanentPrefs.mode(context)
        if (PermanentPrefs.wifiOnly(context) && !ArtworkEngine.isWifi(context)) {
            _state.value = ScanState(message = "Wi-Fi only is on and no Wi-Fi is connected")
            return
        }
        if (!ArtworkEngine.isOnline(context)) {
            _state.value = ScanState(message = "Offline — artwork scan needs a connection")
            return
        }
        loadReview(context)
        // One representative track per album; artwork is album-level.
        val representatives = songs.groupBy {
            ArtworkMatching.cacheKey(it.title, it.artist, it.album)
        }.values.map { it.first() }
        _state.value = ScanState(
            running = true, total = representatives.size, message = "Scanning library…"
        )
        val manifest = PermanentMusicMetadataManager.loadManifest(context, forceReload = true)
        val gate = Semaphore(3) // bounded concurrency
        coroutineScope {
            representatives.map { song ->
                async(Dispatchers.IO) {
                    gate.withPermit {
                        while (pauseRequested) delay(400)
                        scanOne(context, song, manifest, mode)
                    }
                }
            }.awaitAll()
        }
        _state.value = _state.value.copy(
            running = false, paused = false,
            message = "Done: ${_state.value.filled} filled, ${_state.value.upgraded} upgraded, " +
                "${_state.value.reviewQueued} awaiting review, ${_state.value.failed} no match"
        )
        PermanentMusicMetadataManager.autoBackup(context)
    }

    private suspend fun scanOne(
        context: Context,
        song: Song,
        manifest: MetadataManifest,
        mode: String
    ) {
        val entry = PermanentMusicMetadataManager.entryFor(manifest, song)
        val current = currentArtwork(context, song, entry)
        synchronized(_state) {
            _state.value = _state.value.copy(
                scanned = _state.value.scanned + 1,
                missing = _state.value.missing + if (!current.has) 1 else 0
            )
        }
        if (current.manual) return // protected, always
        val needsFill = !current.has && mode != "improve"
        val target = PermanentPrefs.qualityTarget(context)
        val needsUpgrade = current.has && mode != "fill" &&
            minOf(current.width, current.height) < target
        if (!needsFill && !needsUpgrade && mode != "review") return
        // Skip unchanged tracks checked recently (unless still missing art
        // and the user explicitly rescans after the cooldown).
        val lastCheck = entry?.lastArtworkCheckAt ?: 0L
        if (current.has && System.currentTimeMillis() - lastCheck < RESCAN_COOLDOWN_MS &&
            lastCheck > 0
        ) return
        if (!PermanentPrefs.autoRetrieve(context) && needsFill) return
        if (!PermanentPrefs.autoUpgrade(context) && needsUpgrade) return

        val candidates = searchProviders(context, song)
        val best = candidates.firstOrNull()
        stampChecked(context, song, entry)
        if (best == null) {
            synchronized(_state) {
                _state.value = _state.value.copy(failed = _state.value.failed + 1)
            }
            return
        }
        // Download first so the upgrade decision uses real dimensions;
        // the old cover stays in place until the new one is stored.
        val bytes = httpGetBytes(best.imageUrl)
        val bounds = bytes?.let {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(it, 0, it.size, o)
            o
        }
        if (bytes == null || bounds == null || bounds.outWidth < 80) {
            synchronized(_state) {
                _state.value = _state.value.copy(failed = _state.value.failed + 1)
            }
            return
        }
        val decision = PermanentCore.upgradeDecision(
            currentWidth = current.width, currentHeight = current.height,
            currentManual = current.manual, hasCurrent = current.has,
            candidateWidth = bounds.outWidth, candidateHeight = bounds.outHeight,
            confidence = best.confidence, mode = mode
        )
        when (decision) {
            PermanentCore.UpgradeDecision.APPLY_FILL,
            PermanentCore.UpgradeDecision.APPLY_UPGRADE -> {
                val stored = storeCandidate(context, song, bytes, best)
                synchronized(_state) {
                    _state.value = if (stored) {
                        if (decision == PermanentCore.UpgradeDecision.APPLY_FILL) {
                            _state.value.copy(filled = _state.value.filled + 1)
                        } else {
                            _state.value.copy(upgraded = _state.value.upgraded + 1)
                        }
                    } else {
                        _state.value.copy(failed = _state.value.failed + 1)
                    }
                }
            }
            PermanentCore.UpgradeDecision.REVIEW -> {
                queueReview(context, song, best)
                synchronized(_state) {
                    _state.value = _state.value.copy(
                        reviewQueued = _state.value.reviewQueued + 1
                    )
                }
            }
            else -> synchronized(_state) {
                _state.value = _state.value.copy(failed = _state.value.failed + 1)
            }
        }
    }

    private suspend fun stampChecked(context: Context, song: Song, entry: ManifestEntry?) {
        val key = entry?.stableKey ?: PermanentCore.stableKey(
            song.title, song.artist, song.album, song.durationMs
        )
        PermanentMusicMetadataManager.updateManifest(context) { manifest ->
            val existing = manifest.entries.firstOrNull { it.stableKey == key }
            val stamped = (existing ?: ManifestEntry(
                stableKey = key, title = song.title, artist = song.artist,
                album = song.album, durationMs = song.durationMs,
                mediaStoreId = song.id
            )).copy(lastArtworkCheckAt = System.currentTimeMillis())
            manifest.copy(
                entries = manifest.entries.filter { it.stableKey != key } + stamped
            )
        }
    }

    /** Store a verified candidate permanently + refresh the private cache. */
    suspend fun storeCandidate(
        context: Context,
        song: Song,
        bytes: ByteArray,
        candidate: PermanentCore.ArtworkCandidate
    ): Boolean {
        val optimized = optimize(bytes, PermanentPrefs.qualityTarget(context).coerceAtLeast(1000))
            ?: return false
        val ok = PermanentMusicMetadataManager.preserveArtwork(
            context, song, optimized, candidate.source.lowercase(), manual = false
        )
        if (ok) {
            try {
                val dir = File(context.filesDir, "artwork").apply { mkdirs() }
                File(
                    dir,
                    "${ArtworkMatching.cacheKey(song.title, song.artist, song.album)}.jpg"
                ).writeBytes(optimized)
                // A non-manual cover may sit in the legacy manual slot
                // (Discover downloads); clear it so the upgrade shows.
                val entry = PermanentMusicMetadataManager.entryFor(
                    PermanentMusicMetadataManager.loadManifest(context), song
                )
                if (entry?.artworkManual != true) {
                    File(dir, "manual_${song.id}.jpg").delete()
                }
                ArtworkEngine.onArtworkRestored()
            } catch (_: Exception) {
            }
        }
        return ok
    }

    private fun optimize(bytes: ByteArray, maxSide: Int): ByteArray? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) {
                sample *= 2
            }
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                ?: return null
            val out = ByteArrayOutputStream()
            val format = if (bitmap.hasAlpha()) Bitmap.CompressFormat.PNG
                else Bitmap.CompressFormat.JPEG
            if (!bitmap.compress(format, 90, out)) return null
            out.toByteArray()
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    // ------------------------------------------------------------------
    // Providers
    // ------------------------------------------------------------------

    suspend fun searchProviders(
        context: Context,
        song: Song
    ): List<PermanentCore.ArtworkCandidate> {
        val cacheKey = ArtworkMatching.cacheKey(song.title, song.artist, song.album)
        synchronized(resultCache) { resultCache[cacheKey]?.let { return it } }
        val all = ArrayList<PermanentCore.ArtworkCandidate>()
        // iTunes + Deezer first (fast), MusicBrainz last (1 req/s limit).
        itunesCandidates(context, song)?.let { all += it }
        deezerCandidates(song)?.let { all += it }
        if (all.none { it.confidence >= PermanentCore.AUTO_APPLY_CONFIDENCE }) {
            musicBrainzCandidates(context, song)?.let { all += it }
        }
        val sorted = all.sortedByDescending { it.confidence }
        synchronized(resultCache) { resultCache[cacheKey] = sorted }
        return sorted
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8")

    private suspend fun itunesCandidates(
        context: Context,
        song: Song
    ): List<PermanentCore.ArtworkCandidate>? = withContext(Dispatchers.IO) {
        val albumKnown = !ArtworkMatching.isUnknown(song.album)
        val term = if (albumKnown) "${song.artist} ${song.album}"
            else "${song.artist} ${song.title}"
        val entity = if (albumKnown) "album" else "song"
        val size = when {
            PermanentPrefs.qualityTarget(context) >= 1500 -> "1500x1500"
            PermanentPrefs.qualityTarget(context) >= 1000 -> "1200x1200"
            else -> "600x600"
        }
        val json = httpGetText(
            "https://itunes.apple.com/search?term=${encode(term)}" +
                "&media=music&entity=$entity&limit=10"
        ) ?: return@withContext null
        PermanentCore.parseITunes(
            json, song.title, song.artist, song.album, song.year, size
        )
    }

    private suspend fun deezerCandidates(
        song: Song
    ): List<PermanentCore.ArtworkCandidate>? = withContext(Dispatchers.IO) {
        val albumKnown = !ArtworkMatching.isUnknown(song.album)
        val query = if (albumKnown) {
            "artist:\"${song.artist}\" album:\"${song.album}\""
        } else {
            "artist:\"${song.artist}\" track:\"${song.title}\""
        }
        val kind = if (albumKnown) "album" else "track"
        val json = httpGetText(
            "https://api.deezer.com/search/$kind?q=${encode(query)}&limit=10"
        ) ?: return@withContext null
        PermanentCore.parseDeezer(json, song.title, song.artist, song.album, song.year)
    }

    private suspend fun musicBrainzCandidates(
        context: Context,
        song: Song
    ): List<PermanentCore.ArtworkCandidate>? = withContext(Dispatchers.IO) {
        val albumKnown = !ArtworkMatching.isUnknown(song.album)
        val query = if (albumKnown) {
            "release:\"${song.album.replace("\"", " ")}\" AND " +
                "artist:\"${song.artist.replace("\"", " ")}\""
        } else {
            "recording:\"${song.title.replace("\"", " ")}\" AND " +
                "artist:\"${song.artist.replace("\"", " ")}\""
        }
        val kind = if (albumKnown) "release" else "recording"
        val json = musicBrainzMutex.withLock {
            val wait = 1100L - (System.currentTimeMillis() - lastMusicBrainzMs)
            if (wait > 0) delay(wait)
            lastMusicBrainzMs = System.currentTimeMillis()
            httpGetText(
                "https://musicbrainz.org/ws/2/$kind/?query=${encode(query)}&fmt=json&limit=5"
            )
        } ?: return@withContext null
        try {
            val root = JSONObject(json)
            val items = root.optJSONArray(if (albumKnown) "releases" else "recordings")
                ?: return@withContext emptyList()
            val coverSize = if (PermanentPrefs.qualityTarget(context) >= 1000) {
                "front-1200"
            } else "front-500"
            val out = ArrayList<PermanentCore.ArtworkCandidate>()
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val artistCredit = item.optJSONArray("artist-credit")
                    ?.optJSONObject(0)?.optString("name").orEmpty()
                val release = if (albumKnown) item
                    else item.optJSONArray("releases")?.optJSONObject(0) ?: continue
                val mbid = release.optString("id").takeIf { it.isNotBlank() } ?: continue
                val year = release.optString("date").take(4).toIntOrNull() ?: 0
                val confidence = PermanentCore.candidateConfidence(
                    song.title, song.artist, song.album, song.year,
                    if (albumKnown) "" else item.optString("title"),
                    artistCredit, release.optString("title"), year,
                    hasIdentifier = true
                )
                out += PermanentCore.ArtworkCandidate(
                    imageUrl = "https://coverartarchive.org/release/$mbid/$coverSize",
                    source = "MusicBrainz + Cover Art Archive",
                    title = if (albumKnown) "" else item.optString("title"),
                    artist = artistCredit, album = release.optString("title"),
                    year = year, confidence = confidence, identifier = mbid
                )
            }
            out.sortedByDescending { it.confidence }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun httpGetText(url: String): String? =
        httpGetBytes(url)?.toString(Charsets.UTF_8)

    fun httpGetBytes(url: String): ByteArray? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12000
                readTimeout = 20000
                setRequestProperty("User-Agent", USER_AGENT)
                instanceFollowRedirects = true
            }
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(32 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > 12 * 1024 * 1024) return null
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    // ------------------------------------------------------------------
    // Review queue (persisted in permanent indexes/)
    // ------------------------------------------------------------------

    suspend fun loadReview(context: Context) = withContext(Dispatchers.IO) {
        val text = PermanentMusicMetadataManager.readPermanent(context, "indexes/review.json")
            ?.toString(Charsets.UTF_8)
        _review.value = try {
            val array = JSONArray(text ?: "[]")
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                ReviewItem(
                    stableKey = o.optString("stableKey"),
                    songId = o.optLong("songId"),
                    title = o.optString("title"), artist = o.optString("artist"),
                    album = o.optString("album"), imageUrl = o.optString("imageUrl"),
                    source = o.optString("source"),
                    confidence = o.optDouble("confidence").toFloat()
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun saveReview(context: Context) = withContext(Dispatchers.IO) {
        val array = JSONArray()
        for (item in _review.value) {
            array.put(
                JSONObject()
                    .put("stableKey", item.stableKey).put("songId", item.songId)
                    .put("title", item.title).put("artist", item.artist)
                    .put("album", item.album).put("imageUrl", item.imageUrl)
                    .put("source", item.source).put("confidence", item.confidence.toDouble())
            )
        }
        PermanentMusicMetadataManager.writePermanent(
            context, "indexes/review.json", array.toString().toByteArray(Charsets.UTF_8)
        )
    }

    private suspend fun queueReview(
        context: Context,
        song: Song,
        candidate: PermanentCore.ArtworkCandidate
    ) {
        val key = PermanentCore.stableKey(song.title, song.artist, song.album, song.durationMs)
        val item = ReviewItem(
            stableKey = key, songId = song.id, title = song.title,
            artist = song.artist, album = song.album,
            imageUrl = candidate.imageUrl, source = candidate.source,
            confidence = candidate.confidence
        )
        _review.value = _review.value.filter { it.stableKey != key } + item
        saveReview(context)
    }

    suspend fun approveReview(context: Context, item: ReviewItem, song: Song): Boolean {
        val bytes = withContext(Dispatchers.IO) { httpGetBytes(item.imageUrl) }
            ?: return false
        val candidate = PermanentCore.ArtworkCandidate(
            imageUrl = item.imageUrl, source = item.source, title = item.title,
            artist = item.artist, album = item.album, year = 0,
            confidence = item.confidence
        )
        val ok = storeCandidate(context, song, bytes, candidate)
        if (ok) dismissReview(context, item)
        return ok
    }

    suspend fun dismissReview(context: Context, item: ReviewItem) {
        _review.value = _review.value.filter { it.stableKey != item.stableKey }
        saveReview(context)
    }

    /** Library-wide artwork statistics for the Intelligence screen. */
    suspend fun libraryStats(context: Context, songs: List<Song>): IntArray =
        withContext(Dispatchers.IO) {
            val manifest = PermanentMusicMetadataManager.loadManifest(context)
            var withArt = 0; var without = 0; var manual = 0
            val albums = songs.groupBy {
                ArtworkMatching.cacheKey(it.title, it.artist, it.album)
            }.values.map { it.first() }
            for (song in albums) {
                val entry = PermanentMusicMetadataManager.entryFor(manifest, song)
                val current = currentArtwork(context, song, entry)
                if (current.manual) manual++
                if (current.has) withArt++ else without++
            }
            intArrayOf(albums.size, withArt, without, manual)
        }
}

/** WorkManager entry point: reloads the library, then runs the same scan. */
class ArtworkScanWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {
    override fun doWork(): Result {
        return try {
            kotlinx.coroutines.runBlocking {
            val songs = MusicRepository.scan(applicationContext)
            PermanentMusicMetadataManager.migratePrivateStorage(applicationContext, songs)
            ArtworkIntelligence.runScan(applicationContext, songs)
            }
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
