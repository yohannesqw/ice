package com.pro.ice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.StatFs
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------
// Unified online music discovery. Active providers: YouTube and SoundCloud
// through yt-dlp, plus Audius through its public API. Providers are isolated
// so one outage cannot block other results. Legacy catalogs are not active.
// ---------------------------------------------------------------------------

// ---------------------------------------------------------------------------

data class OnlineTrack(
    val providerId: String,
    val providerName: String,
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val artworkUrl: String?,
    val previewUrl: String?,
    val downloadUrl: String?,
    val licenseName: String,
    val licenseUrl: String?,
    val sourceUrl: String?,
    val genre: String,
    val sizeBytes: Long
) {
    val key: String get() = "$providerId:$trackId"
    val downloadable: Boolean
        get() = !downloadUrl.isNullOrBlank() && (
            providerId == YtDlpCore.PROVIDER_ID ||
                (providerId == "audius" && licenseName == "Audius downloadable") ||
                DiscoveryLogic.isDownloadableLicense(licenseName, licenseUrl)
            )
}

interface MusicProvider {
    val id: String
    val name: String
    suspend fun search(query: String, limit: Int = 25): List<OnlineTrack>
}

object DiscoveryLogic {
    /** Only explicit CC / public-domain licenses permit downloading. */
    fun isDownloadableLicense(licenseName: String, licenseUrl: String?): Boolean {
        val text = (licenseName + " " + (licenseUrl ?: "")).lowercase(Locale.ROOT)
        if (text.contains("all rights reserved")) return false
        return text.contains("creativecommons") ||
            text.contains("public domain") ||
            text.contains("publicdomain") ||
            text.contains("cc0") ||
            text.contains("attribution")
    }

    fun licenseLabel(licenseUrl: String?, fallback: String): String {
        val url = licenseUrl?.lowercase(Locale.ROOT) ?: return fallback
        return when {
            url.contains("publicdomain/zero") || url.contains("/cc0") -> "CC0 Public Domain"
            url.contains("publicdomain/mark") -> "Public Domain"
            url.contains("by-nc-nd") -> "CC BY-NC-ND"
            url.contains("by-nc-sa") -> "CC BY-NC-SA"
            url.contains("by-nc") -> "CC BY-NC"
            url.contains("by-nd") -> "CC BY-ND"
            url.contains("by-sa") -> "CC BY-SA"
            url.contains("by") -> "CC BY"
            else -> fallback
        }
    }

    fun parseDurationMs(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val trimmed = raw.trim()
        trimmed.toDoubleOrNull()?.let { return (it * 1000).toLong() }
        val parts = trimmed.split(":").mapNotNull { it.toDoubleOrNull() }
        if (parts.isEmpty()) return 0L
        var seconds = 0.0
        for (part in parts) seconds = seconds * 60 + part
        return (seconds * 1000).toLong()
    }

    fun sanitizeFileName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "track" }.take(120)

    fun extensionFor(url: String, fallback: String = "mp3"): String {
        val clean = url.substringBefore('?').substringBefore('#')
        val ext = clean.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return if (ext in setOf(
                "mp3", "ogg", "oga", "flac", "m4a", "wav", "opus", "aac",
                "mp4", "mkv", "webm", "mov", "m4v"
            )) ext else fallback
    }

    fun mimeForExtension(ext: String): String = when (ext.lowercase(Locale.ROOT)) {
        "ogg", "oga", "opus" -> "audio/ogg"
        "flac" -> "audio/flac"
        "m4a" -> "audio/mp4"
        "wav" -> "audio/wav"
        "aac" -> "audio/aac"
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        else -> "audio/mpeg"
    }

    /** Resume decision for an HTTP response to a Range request. */
    enum class ResumeAction { Append, Restart, Fail }
    fun resumeAction(existingBytes: Long, responseCode: Int): ResumeAction = when {
        responseCode == 206 -> ResumeAction.Append
        responseCode == 200 -> ResumeAction.Restart // server ignored Range
        responseCode == 416 && existingBytes > 0 -> ResumeAction.Fail
        responseCode in 200..299 -> ResumeAction.Restart
        else -> ResumeAction.Fail
    }

    fun isDuplicate(existingKeys: Collection<String>, track: OnlineTrack): Boolean =
        track.key in existingKeys

    fun formatBytes(bytes: Long): String = when {
        bytes <= 0 -> "0 B"
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024))
        else -> String.format(Locale.ROOT, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
    }

    fun formatDuration(ms: Long): String {
        if (ms <= 0) return "--:--"
        val total = ms / 1000
        return String.format(Locale.ROOT, "%d:%02d", total / 60, total % 60)
    }
}

private fun httpGetText(url: String): String {
    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 20_000
        setRequestProperty("User-Agent", "ICE/2.4 (Android music player; music discovery)")
        setRequestProperty("Accept", "application/json")
    }
    try {
        val code = conn.responseCode
        if (code !in 200..299) throw IllegalStateException("HTTP $code")
        return conn.inputStream.bufferedReader().use { it.readText() }
    } finally {
        conn.disconnect()
    }
}

private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")


/** SoundCloud search is performed through yt-dlp's supported extractor. */
class SoundCloudProvider : MusicProvider {
    override val id = "soundcloud"
    override val name = "SoundCloud"
    override suspend fun search(query: String, limit: Int): List<OnlineTrack> =
        if (query.isBlank()) emptyList() else YtDlp.searchExtractor("scsearch${limit.coerceIn(1, 30)}:$query", id, name)
}

/** Audius public discovery API. Streaming is available; downloads are exposed only
 * when the API explicitly marks a track downloadable. */
class AudiusProvider : MusicProvider {
    override val id = "audius"
    override val name = "Audius"

    override suspend fun search(query: String, limit: Int): List<OnlineTrack> =
        withContext(Dispatchers.IO) {
            if (query.isBlank()) return@withContext emptyList()
            val url = "https://api.audius.co/v1/tracks/search?query=${enc(query)}" +
                "&limit=${limit.coerceIn(1, 30)}&app_name=ICE"
            val data = JSONObject(httpGetText(url)).optJSONArray("data") ?: JSONArray()
            (0 until data.length()).mapNotNull { i ->
                val item = data.optJSONObject(i) ?: return@mapNotNull null
                val id = item.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val title = item.optString("title").ifBlank { return@mapNotNull null }
                val artist = item.optJSONObject("user")?.optString("name").orEmpty()
                    .ifBlank { "Unknown artist" }
                val artwork = item.optJSONObject("artwork")?.optString("480x480")
                    ?.takeIf { it.startsWith("https://") }
                val page = "https://audius.co/${item.optJSONObject("user")?.optString("handle").orEmpty()}/$id"
                val stream = "https://api.audius.co/v1/tracks/$id/stream?app_name=ICE"
                val downloadable = item.optBoolean("downloadable", false)
                OnlineTrack(
                    providerId = this.id, providerName = name, trackId = id,
                    title = title, artist = artist, album = "Audius",
                    durationMs = item.optLong("duration", 0L) * 1000L,
                    artworkUrl = artwork, previewUrl = stream,
                    downloadUrl = if (downloadable) "https://api.audius.co/v1/tracks/$id/download?app_name=ICE" else null,
                    licenseName = if (downloadable) "Audius downloadable" else "Streaming only",
                    licenseUrl = null, sourceUrl = page, genre = item.optString("genre"),
                    sizeBytes = 0L
                )
            }
        }
}

data class DiscoveryResult(
    val tracks: List<OnlineTrack>,
    val providerErrors: List<String>
)

object MusicDiscoveryRepository {
    val providers: List<MusicProvider> = listOf(
        YouTubeProvider(), SoundCloudProvider(), AudiusProvider()
    )

    suspend fun search(query: String, limitPerProvider: Int = 25): DiscoveryResult =
        coroutineScope {
            val deferred = providers.map { provider ->
                async {
                    try {
                        provider.search(query, limitPerProvider) to null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        emptyList<OnlineTrack>() to "${provider.name}: ${e.message?.trim()?.lines()?.lastOrNull() ?: "unavailable"}"
                    }
                }
            }
            val results = deferred.map { it.await() }
            val tracks = results.flatMap { it.first }
                .distinctBy { it.key }
                // Preserve provider relevance order while preferring YouTube results.
                .sortedWith(
                    compareBy<OnlineTrack> { it.providerId != YtDlpCore.PROVIDER_ID }
                        .thenByDescending { it.downloadable }
                        .thenBy {
                            if (it.providerId == YtDlpCore.PROVIDER_ID) ""
                            else it.title.lowercase(Locale.ROOT)
                        }
                )
            DiscoveryResult(tracks, results.mapNotNull { it.second })
        }
}

// ---------------------------------------------------------------------------
// Download manager: persistent tasks, foreground service, Range resume.
// ---------------------------------------------------------------------------

enum class DownloadStatus { Queued, Downloading, Paused, Completed, Failed, Cancelled }

data class DownloadTask(
    val id: String,
    val trackKey: String,
    val providerName: String,
    val title: String,
    val artist: String,
    val album: String,
    val url: String,
    val artworkUrl: String?,
    val licenseName: String,
    val status: DownloadStatus = DownloadStatus.Queued,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBps: Long = 0L,
    val error: String? = null,
    val localUri: String? = null,
    val fileName: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long = 0L,
    /** "audio" (music library) or "video" (Movies/ICE, separate section). */
    val kind: String = "audio",
    /** Human source badge, e.g. "YouTube (authorized file)", "Direct link". */
    val sourceLabel: String = "",
    /** True when the user attested rights for a user-supplied URL/file. */
    val attested: Boolean = false
) {
    val progress: Float
        get() = if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("trackKey", trackKey); put("providerName", providerName)
        put("title", title); put("artist", artist); put("album", album); put("url", url)
        put("artworkUrl", artworkUrl ?: ""); put("licenseName", licenseName)
        put("status", status.name); put("downloadedBytes", downloadedBytes)
        put("totalBytes", totalBytes); put("error", error ?: "")
        put("localUri", localUri ?: ""); put("fileName", fileName)
        put("createdAt", createdAt); put("completedAt", completedAt)
        put("kind", kind); put("sourceLabel", sourceLabel); put("attested", attested)
    }

    companion object {
        fun fromJson(json: JSONObject): DownloadTask? {
            val id = json.optString("id").ifBlank { return null }
            var status = runCatching {
                DownloadStatus.valueOf(json.optString("status"))
            }.getOrDefault(DownloadStatus.Failed)
            // A task left "Downloading" by process death resumes as queued.
            if (status == DownloadStatus.Downloading) status = DownloadStatus.Queued
            return DownloadTask(
                id = id,
                trackKey = json.optString("trackKey"),
                providerName = json.optString("providerName"),
                title = json.optString("title"),
                artist = json.optString("artist"),
                album = json.optString("album"),
                url = json.optString("url"),
                artworkUrl = json.optString("artworkUrl").ifBlank { null },
                licenseName = json.optString("licenseName"),
                status = status,
                downloadedBytes = json.optLong("downloadedBytes"),
                totalBytes = json.optLong("totalBytes"),
                error = json.optString("error").ifBlank { null },
                localUri = json.optString("localUri").ifBlank { null },
                fileName = json.optString("fileName"),
                createdAt = json.optLong("createdAt"),
                completedAt = json.optLong("completedAt"),
                kind = json.optString("kind").ifBlank { "audio" },
                sourceLabel = json.optString("sourceLabel"),
                attested = json.optBoolean("attested")
            )
        }
    }
}

object DownloadStore {
    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks
    private val _completedVersion = MutableStateFlow(0)
    val completedVersion: StateFlow<Int> = _completedVersion
    @Volatile private var loaded = false

    @Synchronized
    fun init(context: Context) {
        if (loaded) return
        loaded = true
        val file = File(context.filesDir, "downloads.json")
        _tasks.value = try {
            if (!file.exists()) emptyList() else {
                val array = JSONArray(file.readText())
                (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let(DownloadTask::fromJson) }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun update(context: Context, transform: (List<DownloadTask>) -> List<DownloadTask>) {
        init(context)
        _tasks.value = transform(_tasks.value)
        save(context)
    }

    @Synchronized
    private fun save(context: Context) {
        try {
            val array = JSONArray()
            _tasks.value.forEach { array.put(it.toJson()) }
            File(context.filesDir, "downloads.json").writeText(array.toString())
        } catch (_: Exception) {}
    }

    fun task(id: String): DownloadTask? = _tasks.value.firstOrNull { it.id == id }

    fun bumpCompleted() { _completedVersion.value += 1 }
}

object DownloadManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableMapOf<String, Job>()
    private val lock = Any()

    fun enqueue(context: Context, track: OnlineTrack): String {
        DownloadStore.init(context)
        if (!track.downloadable || track.downloadUrl.isNullOrBlank()) {
            return "This track is not licensed for download"
        }
        val existing = DownloadStore.tasks.value.firstOrNull {
            it.trackKey == track.key && it.status != DownloadStatus.Cancelled &&
                it.status != DownloadStatus.Failed
        }
        if (existing != null) {
            return if (existing.status == DownloadStatus.Completed) {
                "Already in your library"
            } else {
                "Already in the download queue"
            }
        }
        val ext = if (track.providerId == YtDlpCore.PROVIDER_ID) "m4a"
        else DiscoveryLogic.extensionFor(track.downloadUrl)
        val fileName = DiscoveryLogic.sanitizeFileName("${track.artist} - ${track.title}") + "." + ext
        val task = DownloadTask(
            id = track.key.hashCode().toUInt().toString(16) + "_" + System.currentTimeMillis(),
            trackKey = track.key,
            providerName = track.providerName,
            title = track.title,
            artist = track.artist,
            album = track.album,
            url = track.downloadUrl,
            artworkUrl = track.artworkUrl,
            licenseName = track.licenseName,
            totalBytes = track.sizeBytes,
            fileName = fileName
        )
        DownloadStore.update(context) { listOf(task) + it }
        startService(context)
        schedule(context)
        return "Download queued"
    }

    /**
     * Queue a user-supplied authorized media URL (universal importer).
     * Caller must have collected the rights attestation; without it this
     * refuses. [kind] is "audio" or "video".
     */
    fun enqueueImport(
        context: Context,
        url: String,
        kind: String,
        title: String,
        artist: String,
        album: String,
        artworkUrl: String?,
        sourceLabel: String,
        fileName: String,
        sizeBytes: Long,
        attested: Boolean
    ): String {
        DownloadStore.init(context)
        if (!attested) return "Please confirm you own this content or have permission to download it"
        if (kind != "audio" && kind != "video") return "Unsupported media type"
        val key = "import:" + ImporterLogic.urlKey(url)
        val existing = DownloadStore.tasks.value.firstOrNull {
            it.trackKey == key && it.status != DownloadStatus.Cancelled &&
                it.status != DownloadStatus.Failed
        }
        if (existing != null) {
            return if (existing.status == DownloadStatus.Completed) {
                "Already imported"
            } else {
                "Already in the download queue"
            }
        }
        val task = DownloadTask(
            id = key.hashCode().toUInt().toString(16) + "_" + System.currentTimeMillis(),
            trackKey = key,
            providerName = sourceLabel,
            title = title.ifBlank { fileName.substringBeforeLast('.') },
            artist = artist,
            album = album,
            url = url,
            artworkUrl = artworkUrl,
            licenseName = "User-attested rights",
            totalBytes = sizeBytes,
            fileName = fileName,
            kind = kind,
            sourceLabel = sourceLabel,
            attested = true
        )
        DownloadStore.update(context) { listOf(task) + it }
        startService(context)
        schedule(context)
        return if (kind == "video") "Video import queued" else "Import queued"
    }

    /**
     * Import a user-selected local file: stream-copy with progress into a
     * partial file, hash for duplicate detection, then publish like a
     * download. Runs on the caller's (IO) dispatcher.
     */
    suspend fun importLocalFile(
        context: Context,
        uri: Uri,
        kind: String,
        title: String,
        artist: String,
        album: String,
        artworkBytes: ByteArray?,
        sourceLabel: String,
        fileName: String,
        onProgress: (Long, Long) -> Unit
    ): String {
        DownloadStore.init(context)
        val total = try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        } catch (_: Exception) { -1L }
        val id = "local_" + System.currentTimeMillis()
        val partial = partialFile(context, id)
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        var copied = 0L
        val input = context.contentResolver.openInputStream(uri)
            ?: return "Could not open the selected file"
        input.use { stream ->
            partial.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    copied += read
                    onProgress(copied, total)
                }
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        val key = "local:$hash"
        val duplicate = DownloadStore.tasks.value.any {
            it.trackKey == key && it.status == DownloadStatus.Completed
        }
        if (duplicate) {
            partial.delete()
            return "This file is already imported"
        }
        val task = DownloadTask(
            id = id,
            trackKey = key,
            providerName = sourceLabel,
            title = title.ifBlank { fileName.substringBeforeLast('.') },
            artist = artist,
            album = album,
            url = "",
            artworkUrl = null,
            licenseName = "User-selected file",
            status = DownloadStatus.Completed,
            downloadedBytes = copied,
            totalBytes = copied,
            fileName = fileName,
            completedAt = System.currentTimeMillis(),
            kind = kind,
            sourceLabel = sourceLabel,
            attested = true
        )
        val published = try {
            publish(context, task, partial)
        } catch (e: Exception) {
            partial.delete()
            return "Import failed: ${e.message ?: "could not save file"}"
        }
        partial.delete()
        DownloadStore.update(context) { listOf(task.copy(localUri = published)) + it }
        if (kind == "audio" && artworkBytes != null && artworkBytes.size >= 1024) {
            var attached = false
            repeat(5) {
                if (!attached) {
                    val songId = findLibrarySongId(context, task)
                    if (songId != null) {
                        ArtworkEngine.saveManualArtwork(context, songId, artworkBytes)
                        preserveDownloadedArtwork(context, task, songId, artworkBytes)
                        attached = true
                    } else {
                        Thread.sleep(1000)
                    }
                }
            }
        }
        if (kind == "audio") DownloadStore.bumpCompleted()
        return if (kind == "video") "Video imported to Movies/ICE" else "Imported into your library"
    }

    /** Remove a completed import record and, for content URIs, the file. */
    fun deleteImport(context: Context, task: DownloadTask): Boolean {
        var deleted = false
        val uriString = task.localUri
        if (!uriString.isNullOrBlank()) {
            try {
                val uri = Uri.parse(uriString)
                deleted = if (uri.scheme == "content") {
                    context.contentResolver.delete(uri, null, null) > 0
                } else {
                    uri.path?.let { File(it).delete() } ?: false
                }
            } catch (_: Exception) {}
        }
        DownloadStore.update(context) { tasks -> tasks.filter { it.id != task.id } }
        if (task.kind == "audio") DownloadStore.bumpCompleted()
        return deleted
    }

    fun pause(context: Context, id: String) {
        synchronized(lock) { jobs.remove(id)?.cancel() }
        YtDlp.stop(id)
        DownloadStore.update(context) { tasks ->
            tasks.map {
                if (it.id == id && it.status == DownloadStatus.Downloading) {
                    it.copy(status = DownloadStatus.Paused, speedBps = 0)
                } else it
            }
        }
        schedule(context)
    }

    fun resume(context: Context, id: String) {
        DownloadStore.update(context) { tasks ->
            tasks.map {
                if (it.id == id && it.status in setOf(
                        DownloadStatus.Paused, DownloadStatus.Failed, DownloadStatus.Cancelled
                    )
                ) it.copy(status = DownloadStatus.Queued, error = null) else it
            }
        }
        startService(context)
        schedule(context)
    }

    fun cancel(context: Context, id: String) {
        synchronized(lock) { jobs.remove(id)?.cancel() }
        YtDlp.stop(id)
        partialFile(context, id).delete()
        YtDlp.workDir(context, id).deleteRecursively()
        DownloadStore.update(context) { tasks ->
            tasks.map {
                if (it.id == id && it.status != DownloadStatus.Completed) {
                    it.copy(status = DownloadStatus.Cancelled, speedBps = 0, downloadedBytes = 0)
                } else it
            }
        }
        schedule(context)
    }

    fun clearHistory(context: Context) {
        DownloadStore.update(context) { tasks ->
            tasks.filter {
                it.status == DownloadStatus.Queued || it.status == DownloadStatus.Downloading ||
                    it.status == DownloadStatus.Paused
            }
        }
    }

    fun activeCount(): Int = synchronized(lock) { jobs.values.count { it.isActive } }

    fun schedule(context: Context) {
        DownloadStore.init(context)
        val limit = IcePrefs.downloadLimit(context)
        while (activeCount() < limit) {
            val next = DownloadStore.tasks.value
                .filter { it.status == DownloadStatus.Queued }
                .minByOrNull { it.createdAt } ?: break
            if (IcePrefs.downloadWifiOnly(context) && !isOnWifi(context)) {
                DownloadStore.update(context) { tasks ->
                    tasks.map {
                        if (it.id == next.id) it.copy(error = "Waiting for Wi-Fi") else it
                    }
                }
                break
            }
            val job = scope.launch { download(context.applicationContext, next.id) }
            synchronized(lock) { jobs[next.id] = job }
            DownloadStore.update(context) { tasks ->
                tasks.map {
                    if (it.id == next.id) it.copy(status = DownloadStatus.Downloading, error = null) else it
                }
            }
        }
        DownloadService.refreshNotification(context)
    }

    fun isOnWifi(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    fun partialFile(context: Context, id: String): File =
        File(File(context.filesDir, "download_parts").apply { mkdirs() }, "$id.part")

    private suspend fun download(context: Context, id: String) {
        val task = DownloadStore.task(id) ?: return
        if (task.trackKey.startsWith(YtDlpCore.PROVIDER_ID + ":")) {
            downloadWithYtDlp(context, task)
            return
        }
        val partial = partialFile(context, id)
        try {
            var existing = if (partial.exists()) partial.length() else 0L
            val conn = (URL(task.url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "ICE/2.4 (Android music player; download)")
                if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
            }
            try {
                val code = conn.responseCode
                when (DiscoveryLogic.resumeAction(existing, code)) {
                    DiscoveryLogic.ResumeAction.Fail ->
                        throw IllegalStateException("Server returned HTTP $code")
                    DiscoveryLogic.ResumeAction.Restart -> existing = 0L
                    DiscoveryLogic.ResumeAction.Append -> Unit
                }
                val contentLength = conn.contentLengthLong
                val total = when {
                    code == 206 && contentLength > 0 -> existing + contentLength
                    contentLength > 0 -> contentLength
                    else -> task.totalBytes
                }
                var downloaded = existing
                var lastReport = System.currentTimeMillis()
                var lastBytes = downloaded
                java.io.FileOutputStream(partial, existing > 0).use { out ->
                    conn.inputStream.use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            if (!kotlin.coroutines.coroutineContext.isActive) {
                                throw CancellationException()
                            }
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastReport >= 600) {
                                val speed = ((downloaded - lastBytes) * 1000) /
                                    (now - lastReport).coerceAtLeast(1)
                                lastReport = now
                                lastBytes = downloaded
                                DownloadStore.update(context) { tasks ->
                                    tasks.map {
                                        if (it.id == id) it.copy(
                                            downloadedBytes = downloaded,
                                            totalBytes = total,
                                            speedBps = speed
                                        ) else it
                                    }
                                }
                                DownloadService.refreshNotification(context)
                            }
                        }
                    }
                }
                val current = DownloadStore.task(id) ?: return
                val published = publish(context, current, partial)
                partial.delete()
                DownloadStore.update(context) { tasks ->
                    tasks.map {
                        if (it.id == id) it.copy(
                            status = DownloadStatus.Completed,
                            downloadedBytes = downloaded,
                            totalBytes = if (total > 0) total else downloaded,
                            speedBps = 0,
                            localUri = published,
                            completedAt = System.currentTimeMillis(),
                            error = null
                        ) else it
                    }
                }
                if (current.kind == "audio" && IcePrefs.downloadAutoAdd(context)) {
                    attachArtwork(context, current)
                    DownloadStore.bumpCompleted()
                }
                DownloadService.notifyCompleted(context, current)
            } finally {
                conn.disconnect()
            }
        } catch (e: CancellationException) {
            // Pause/cancel already updated the task state.
        } catch (e: Exception) {
            DownloadStore.update(context) { tasks ->
                tasks.map {
                    if (it.id == id && it.status == DownloadStatus.Downloading) {
                        it.copy(
                            status = DownloadStatus.Failed,
                            speedBps = 0,
                            error = e.message ?: "Download failed"
                        )
                    } else it
                }
            }
        } finally {
            synchronized(lock) { jobs.remove(id) }
            schedule(context)
            DownloadService.refreshNotification(context)
        }
    }

    /** YouTube tracks: yt-dlp fetches and converts, then the usual publish path. */
    private suspend fun downloadWithYtDlp(context: Context, task: DownloadTask) {
        val id = task.id
        try {
            var lastReport = 0L
            var lastBytes = 0L
            var total = 0L
            val file = YtDlp.downloadAudio(task) { percent, size ->
                if (size > 0) total = size
                val now = System.currentTimeMillis()
                if (total > 0 && percent >= 0 && now - lastReport >= 600) {
                    val done = (total * (percent / 100.0)).toLong()
                    val speed = if (lastReport == 0L) 0L
                    else ((done - lastBytes) * 1000 / (now - lastReport)).coerceAtLeast(0)
                    lastReport = now
                    lastBytes = done
                    DownloadStore.update(context) { tasks ->
                        tasks.map {
                            if (it.id == id && it.status == DownloadStatus.Downloading) it.copy(
                                downloadedBytes = done, totalBytes = total, speedBps = speed
                            ) else it
                        }
                    }
                    DownloadService.refreshNotification(context)
                }
            }
            val current = DownloadStore.task(id) ?: return
            if (current.status != DownloadStatus.Downloading) return
            val size = file.length()
            val published = publish(context, current, file)
            YtDlp.workDir(context, id).deleteRecursively()
            DownloadStore.update(context) { tasks ->
                tasks.map {
                    if (it.id == id) it.copy(
                        status = DownloadStatus.Completed, downloadedBytes = size,
                        totalBytes = size, speedBps = 0, localUri = published,
                        completedAt = System.currentTimeMillis(), error = null
                    ) else it
                }
            }
            if (IcePrefs.downloadAutoAdd(context)) {
                attachArtwork(context, current)
                DownloadStore.bumpCompleted()
            }
            DownloadService.notifyCompleted(context, current)
        } catch (_: CancellationException) {
            // Pause/cancel already updated the task state.
        } catch (e: Exception) {
            // A process killed by pause/cancel is not a failure.
            if (kotlin.coroutines.coroutineContext.isActive) {
                DownloadStore.update(context) { tasks ->
                    tasks.map {
                        if (it.id == id && it.status == DownloadStatus.Downloading) it.copy(
                            status = DownloadStatus.Failed, speedBps = 0,
                            error = e.message?.trim()?.lines()?.lastOrNull() ?: "Download failed"
                        ) else it
                    }
                }
            }
        } finally {
            synchronized(lock) { jobs.remove(id) }
            schedule(context)
            DownloadService.refreshNotification(context)
        }
    }

    /** Copy the finished file to its destination; returns a URI/path string. */
    private fun publish(context: Context, task: DownloadTask, partial: File): String {
        if (task.kind == "video") return publishVideo(context, task, partial)
        val ext = task.fileName.substringAfterLast('.', "mp3")
        val mime = DiscoveryLogic.mimeForExtension(ext)
        val location = IcePrefs.downloadLocation(context)
        if (location == "public" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, task.fileName)
                put(MediaStore.Audio.Media.MIME_TYPE, mime)
                put(MediaStore.Audio.Media.TITLE, task.title)
                put(MediaStore.Audio.Media.ARTIST, task.artist)
                put(MediaStore.Audio.Media.ALBUM, task.album)
                put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/ICE")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), values
            ) ?: throw IllegalStateException("Could not create library entry")
            context.contentResolver.openOutputStream(uri)?.use { out ->
                partial.inputStream().use { it.copyTo(out) }
            } ?: throw IllegalStateException("Could not write audio file")
            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
            return uri.toString()
        }
        val dir = if (location == "public") {
            File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "ICE"
            )
        } else {
            File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir, "ICE")
        }
        dir.mkdirs()
        var target = File(dir, task.fileName)
        var suffix = 1
        while (target.exists()) {
            target = File(dir, task.fileName.substringBeforeLast('.') + " ($suffix)." + ext)
            suffix++
        }
        partial.inputStream().use { input ->
            target.outputStream().use { input.copyTo(it) }
        }
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mime), null)
        return Uri.fromFile(target).toString()
    }

    /** Videos go to Movies/ICE via MediaStore.Video; never the music library. */
    private fun publishVideo(context: Context, task: DownloadTask, partial: File): String {
        val ext = task.fileName.substringAfterLast('.', "mp4")
        val mime = DiscoveryLogic.mimeForExtension(ext)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, task.fileName)
                put(MediaStore.Video.Media.MIME_TYPE, mime)
                put(MediaStore.Video.Media.TITLE, task.title)
                put(
                    MediaStore.Video.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_MOVIES + "/ICE"
                )
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), values
            ) ?: throw IllegalStateException("Could not create video entry")
            context.contentResolver.openOutputStream(uri)?.use { out ->
                partial.inputStream().use { it.copyTo(out) }
            } ?: throw IllegalStateException("Could not write video file")
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
            return uri.toString()
        }
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "ICE"
        )
        dir.mkdirs()
        var target = File(dir, task.fileName)
        var suffix = 1
        while (target.exists()) {
            target = File(dir, task.fileName.substringBeforeLast('.') + " ($suffix)." + ext)
            suffix++
        }
        partial.inputStream().use { input ->
            target.outputStream().use { input.copyTo(it) }
        }
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mime), null)
        return Uri.fromFile(target).toString()
    }

    /** Save provider artwork as the downloaded song's cover when findable. */
    private fun attachArtwork(context: Context, task: DownloadTask) {
        val artworkUrl = task.artworkUrl ?: return
        try {
            val bytes = (URL(artworkUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", "ICE/2.3 (Android music player)")
            }.inputStream.use { it.readBytes() }
            if (bytes.size < 1024) return
            // Find the freshly scanned library entry by title + artist.
            repeat(5) {
                val songId = findLibrarySongId(context, task)
                if (songId != null) {
                    ArtworkEngine.saveManualArtwork(context, songId, bytes)
                    preserveDownloadedArtwork(context, task, songId, bytes)
                    return
                }
                Thread.sleep(1200)
            }
        } catch (_: Exception) {}
    }


    /** v2.12: preserve a downloaded/imported cover permanently as well. */
    private fun preserveDownloadedArtwork(
        context: Context, task: DownloadTask, songId: Long, bytes: ByteArray
    ) {
        val song = Song(
            id = songId, title = task.title, artist = task.artist, album = task.album,
            albumId = 0, durationMs = 0, uri = Uri.EMPTY, artworkUri = null,
            folder = "ICE", genre = "", track = 0, year = 0, sizeBytes = 0,
            mimeType = "", path = null, dateAdded = 0
        )
        PermanentMusicMetadataManager.preserveArtworkAsync(
            context, song, bytes, "downloaded", manual = false
        )
    }

    private fun findLibrarySongId(context: Context, task: DownloadTask): Long? {
        return try {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Media._ID),
                "${MediaStore.Audio.Media.TITLE} = ? AND ${MediaStore.Audio.Media.ARTIST} = ?",
                arrayOf(task.title, task.artist),
                "${MediaStore.Audio.Media.DATE_ADDED} DESC"
            )?.use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }
        } catch (_: Exception) {
            null
        }
    }

    fun startService(context: Context) {
        try {
            ContextCompat.startForegroundService(
                context, Intent(context, DownloadService::class.java)
            )
        } catch (_: Exception) {}
    }

    fun storageInfo(context: Context): Pair<Long, Long> {
        val downloadsBytes = DownloadStore.tasks.value
            .filter { it.status == DownloadStatus.Completed }
            .sumOf { it.totalBytes.coerceAtLeast(it.downloadedBytes) }
        val free = try {
            StatFs(context.filesDir.absolutePath).availableBytes
        } catch (_: Exception) {
            0L
        }
        return downloadsBytes to free
    }
}

class DownloadService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        DownloadStore.init(this)
        val notification = buildNotification(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        DownloadManager.schedule(this)
        if (DownloadStore.tasks.value.none {
                it.status == DownloadStatus.Queued || it.status == DownloadStatus.Downloading
            }
        ) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_STICKY
    }

    // Android 15+ (targetSdk 35+) caps dataSync foreground services
    // (6h per 24h) and calls onTimeout instead of killing the app.
    // Downloads are short and resumable from DownloadStore, so stop
    // cleanly; queued tasks resume next time the service starts.
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    companion object {
        private const val CHANNEL_ID = "ice_downloads"
        private const val NOTIFICATION_ID = 4201

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.getSystemService(NotificationManager::class.java)
                if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                    manager.createNotificationChannel(
                        NotificationChannel(
                            CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW
                        ).apply { description = "Music download progress" }
                    )
                }
            }
        }

        fun buildNotification(context: Context): Notification {
            ensureChannel(context)
            val active = DownloadStore.tasks.value.filter {
                it.status == DownloadStatus.Downloading || it.status == DownloadStatus.Queued
            }
            val current = active.firstOrNull { it.status == DownloadStatus.Downloading }
                ?: active.firstOrNull()
            val openApp = PendingIntent.getActivity(
                context, 7,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(
                    if (current != null) "Downloading ${current.title}" else "ICE downloads"
                )
                .setContentText(
                    when {
                        current == null -> "No active downloads"
                        current.totalBytes > 0 ->
                            "${(current.progress * 100).roundToInt()}% · " +
                                "${DiscoveryLogic.formatBytes(current.downloadedBytes)} of " +
                                DiscoveryLogic.formatBytes(current.totalBytes)
                        else -> DiscoveryLogic.formatBytes(current.downloadedBytes)
                    }
                )
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openApp)
            if (current != null && current.totalBytes > 0) {
                builder.setProgress(100, (current.progress * 100).roundToInt(), false)
            } else if (current != null) {
                builder.setProgress(0, 0, true)
            }
            return builder.build()
        }

        fun refreshNotification(context: Context) {
            if (!IcePrefs.downloadNotifications(context)) return
            val active = DownloadStore.tasks.value.any {
                it.status == DownloadStatus.Queued || it.status == DownloadStatus.Downloading
            }
            if (!active) return
            ensureChannel(context)
            try {
                context.getSystemService(NotificationManager::class.java)
                    .notify(NOTIFICATION_ID, buildNotification(context))
            } catch (_: Exception) {}
        }

        fun notifyCompleted(context: Context, task: DownloadTask) {
            if (!IcePrefs.downloadNotifications(context)) return
            ensureChannel(context)
            val openApp = PendingIntent.getActivity(
                context, 8,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Download complete")
                .setContentText(
                    if (task.kind == "video") "${task.title} saved to Movies/ICE"
                    else "${task.title} · ${task.artist} added to your library"
                )
                .setAutoCancel(true)
                .setContentIntent(openApp)
                .build()
            try {
                context.getSystemService(NotificationManager::class.java)
                    .notify(4300 + (task.id.hashCode() and 0x3FF), notification)
            } catch (_: Exception) {}
        }
    }
}

// ---------------------------------------------------------------------------
// Discovery + download manager UI
// ---------------------------------------------------------------------------

private val DiscoveryGenres = listOf(
    "Jazz", "Classical", "Electronic", "Rock", "Hip-Hop", "Ambient",
    "Folk", "Blues", "Piano", "Chillout", "Soundtrack", "World"
)

private enum class DiscoveryTab(val label: String) {
    ForYou("For You"), All("All"), Songs("Songs"), Artists("Artists"), Albums("Albums")
}

@Composable
private fun OnlineArtwork(track: OnlineTrack, size: androidx.compose.ui.unit.Dp) {
    val tokens = LocalIce.current
    val bitmap by produceState<Bitmap?>(initialValue = null, track.artworkUrl) {
        value = if (track.artworkUrl.isNullOrBlank()) null else withContext(Dispatchers.IO) {
            try {
                val bytes = (URL(track.artworkUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    setRequestProperty("User-Agent", "ICE/2.3 (Android music player)")
                }.inputStream.use { it.readBytes() }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } catch (_: Exception) {
                null
            }
        }
    }
    Box(
        Modifier.size(size)
            .clip(RoundedCornerShape(tokens.radius(12.dp)))
            .background(
                Brush.verticalGradient(
                    listOf(tokens.surfaceVariant, tokens.surface)
                )
            )
            .border(1.dp, tokens.hairline, RoundedCornerShape(tokens.radius(12.dp))),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Icon(
                IceIcons.Note, contentDescription = null,
                tint = tokens.textTertiary, modifier = Modifier.size(size * 0.45f)
            )
        }
    }
}

@Composable
fun DiscoverScreen(
    initialQuery: String = "",
    onSettings: () -> Unit,
    onPreviewStart: () -> Unit,
    onImport: () -> Unit = {}
) {
    val context = LocalContext.current
    val tokens = LocalIce.current
    val scope = rememberCoroutineScope()
    var query by remember(initialQuery) { mutableStateOf(initialQuery) }
    var tab by remember { mutableStateOf(DiscoveryTab.ForYou) }
    var loading by remember { mutableStateOf(false) }
    var tracks by remember { mutableStateOf<List<OnlineTrack>>(emptyList()) }
    var personalizedTracks by remember { mutableStateOf<List<OnlineTrack>>(emptyList()) }
    var globalTracks by remember { mutableStateOf<List<OnlineTrack>>(emptyList()) }
    var tasteArtists by remember { mutableStateOf<List<String>>(emptyList()) }
    var errors by remember { mutableStateOf<List<String>>(emptyList()) }
    var searched by remember { mutableStateOf(false) }
    var recents by remember { mutableStateOf(IcePrefs.discoverySearches(context)) }
    var status by remember { mutableStateOf<String?>(null) }
    var showDownloads by remember { mutableStateOf(false) }
    val tasks by DownloadStore.tasks.collectAsState()
    val activeDownloads = tasks.count {
        it.status == DownloadStatus.Queued || it.status == DownloadStatus.Downloading
    }

    // Dedicated preview player; never touches the main queue.
    val previewPlayer = remember {
        ExoPlayer.Builder(context).build()
    }
    var previewKey by remember { mutableStateOf<String?>(null) }
    var previewPlaying by remember { mutableStateOf(false) }
    var searchJob by remember { mutableStateOf<Job?>(null) }
    var resolveJob by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(previewPlayer) {
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                previewPlaying = isPlaying
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == androidx.media3.common.Player.STATE_ENDED) {
                    previewPlaying = false
                    previewKey = null
                }
            }
        }
        previewPlayer.addListener(listener)
        onDispose {
            previewPlayer.removeListener(listener)
            previewPlayer.release()
        }
    }

    fun loadForYou() {
        loading = true
        searched = true
        tab = DiscoveryTab.ForYou
        searchJob?.cancel()
        searchJob = scope.launch {
            val artists = withContext(Dispatchers.IO) {
                runCatching {
                    IceDatabase.get(context).dao().listeningEvents()
                        .takeLast(250)
                        .groupBy { it.artist.trim() }
                        .filterKeys { it.isNotBlank() && !it.equals("unknown artist", true) }
                        .entries.sortedByDescending { entry ->
                            entry.value.sumOf { it.listenedMs.coerceAtLeast(0L) }
                        }.take(3).map { it.key }
                }.getOrDefault(emptyList())
            }
            tasteArtists = artists
            val globalJob = scope.async { MusicDiscoveryRepository.search("global trending music", 24) }
            val personalJobs = artists.take(2).map { artist ->
                scope.async { MusicDiscoveryRepository.search(artist, 12) }
            }
            val globalResult = runCatching { globalJob.await() }.getOrNull()
            val personalResults = personalJobs.mapNotNull { job -> runCatching { job.await() }.getOrNull() }
            globalTracks = globalResult?.tracks.orEmpty()
            personalizedTracks = personalResults.flatMap { it.tracks }
                .distinctBy { it.key }
                .sortedWith(compareByDescending<OnlineTrack> { track ->
                    artists.indexOfFirst { it.equals(track.artist, true) }.let { if (it < 0) 99 else it }
                })
            tracks = (personalizedTracks + globalTracks).distinctBy { it.key }
            errors = (listOfNotNull(globalResult) + personalResults).flatMap { it.providerErrors }.distinct()
            loading = false
        }
    }

    fun runSearch(raw: String) {
        val typed = raw.trim()
        val q = typed.ifBlank { recents.firstOrNull() ?: "global trending music" }
        query = typed
        tab = DiscoveryTab.All
        loading = true
        searched = true
        if (typed.isNotEmpty()) {
            IcePrefs.addDiscoverySearch(context, q)
            recents = IcePrefs.discoverySearches(context)
        }
        searchJob?.cancel()
        searchJob = scope.launch {
            val result = MusicDiscoveryRepository.search(q)
            tracks = result.tracks
            errors = result.providerErrors
            loading = false
        }
    }

    LaunchedEffect(initialQuery) {
        DownloadStore.init(context)
        if (initialQuery.isNotBlank()) runSearch(initialQuery) else loadForYou()
    }
    LaunchedEffect(status) {
        if (status != null) {
            delay(2600)
            status = null
        }
    }

    if (showDownloads) {
        DownloadManagerScreen(onBack = { showDownloads = false })
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding()
                .padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("Discover", style = IceType.screenTitle, color = tokens.textPrimary)
                Text(
                    "For You · Worldwide discovery",
                    style = IceType.metadata, color = tokens.textSecondary
                )
            }
            Box {
                GlassIconButton(IceIcons.Download, "Download manager", { showDownloads = true })
                if (activeDownloads > 0) {
                    Box(
                        Modifier.align(Alignment.TopEnd).size(18.dp)
                            .clip(CircleShape).background(tokens.accent),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            activeDownloads.toString(),
                            style = IceType.caption.copy(fontSize = 10.sp),
                            color = tokens.onAccent
                        )
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            GlassIconButton(IceIcons.Plus, "Import link or file", onImport)
            Spacer(Modifier.width(8.dp))
            GlassIconButton(IceIcons.Settings, "Settings", onSettings)
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IceChip("Import YouTube link / file", selected = false, icon = IceIcons.Plus, onClick = onImport)
        }

        // Search field
        GlassSurface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
            shape = RoundedCornerShape(tokens.radius(999.dp)),
            strong = true
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    IceIcons.Search, contentDescription = null,
                    tint = tokens.textSecondary, modifier = Modifier.size(19.dp)
                )
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(
                            "Search songs, artists, albums, genres",
                            style = IceType.body, color = tokens.textTertiary, maxLines = 1
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = IceType.body.copy(color = tokens.textPrimary),
                        cursorBrush = SolidColor(tokens.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { runSearch(query) }),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (query.isNotEmpty()) {
                    Icon(
                        IceIcons.Close, contentDescription = "Clear search",
                        tint = tokens.textSecondary,
                        modifier = Modifier.size(18.dp)
                            .clickable(role = Role.Button) { query = "" }
                    )
                }
            }
        }

        // Suggestions / recents
        val suggestions = remember(query, recents, tracks) {
            val q = query.trim().lowercase(Locale.ROOT)
            val fromRecents = recents.filter { q.isEmpty() || it.lowercase(Locale.ROOT).contains(q) }
            val fromResults = if (q.isEmpty()) emptyList() else {
                (tracks.map { it.artist } + tracks.map { it.title })
                    .distinct()
                    .filter { it.lowercase(Locale.ROOT).contains(q) && !it.equals(query, true) }
                    .take(4)
            }
            (fromResults + fromRecents).distinct().take(6)
        }
        if (suggestions.isNotEmpty()) {
            LazyRow(
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(suggestions) { suggestion ->
                    IceChip(suggestion, selected = false, onClick = { runSearch(suggestion) })
                }
                if (recents.isNotEmpty()) {
                    item {
                        IceChip("Clear history", selected = false, onClick = {
                            IcePrefs.clearDiscoverySearches(context)
                            recents = emptyList()
                        })
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        // Genre browsing
        LazyRow(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(DiscoveryGenres) { genre ->
                IceChip(genre, selected = query.equals(genre, true), onClick = { runSearch(genre) })
            }
        }
        Spacer(Modifier.height(10.dp))

        Row(
            Modifier.padding(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            DiscoveryTab.entries.forEach { item ->
                IceChip(item.label, selected = tab == item, onClick = {
                    if (item == DiscoveryTab.ForYou) loadForYou() else tab = item
                })
            }
        }
        Spacer(Modifier.height(6.dp))

        if (status != null) {
            Text(
                status ?: "",
                style = IceType.label, color = tokens.accent,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
            )
        }
        if (errors.isNotEmpty() && tracks.isNotEmpty()) {
            Text(
                "Some sources unavailable: ${errors.joinToString("; ")}",
                style = IceType.caption, color = tokens.textTertiary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp)
            )
        }

        when {
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = tokens.accent)
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "Searching…",
                        style = IceType.body, color = tokens.textSecondary
                    )
                }
            }
            tracks.isEmpty() -> EmptyState(
                IceIcons.Discover,
                if (errors.isNotEmpty()) "Sources unavailable" else "No results",
                if (errors.isNotEmpty()) {
                    "Could not reach the music providers. Check your connection and try again. " +
                        errors.joinToString("; ")
                } else {
                    "Explore worldwide music. Tap a genre above or refresh to load global discoveries."
                },
                actionLabel = "Retry",
                onAction = { runSearch(query) }
            )
            tab == DiscoveryTab.ForYou -> {
                LazyColumn(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 14.dp, end = 14.dp, top = 6.dp, bottom = 30.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    item {
                        GlassSurface(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 5.dp),
                            shape = RoundedCornerShape(20.dp), strong = true
                        ) {
                            Column(Modifier.fillMaxWidth().padding(15.dp)) {
                                Text("YOUR GLOBAL MIX", color = tokens.accent, style = IceType.caption)
                                Text("A blend of your taste and worldwide discoveries", color = tokens.textPrimary,
                                    style = IceType.songTitle)
                                Text(
                                    if (tasteArtists.isEmpty()) "Building your feed from global discoveries. Play more music to personalize it."
                                    else "Inspired by ${tasteArtists.take(2).joinToString(" · ")}",
                                    color = tokens.textSecondary, style = IceType.metadata
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
                                    IceChip("Refresh feed", selected = false, onClick = { loadForYou() })
                                    IceChip("Global trending", selected = false, onClick = { runSearch("global trending music") })
                                }
                            }
                        }
                    }
                    if (personalizedTracks.isNotEmpty()) {
                        item {
                            Text("PICKED FROM YOUR TASTE", color = tokens.textTertiary, style = IceType.caption,
                                modifier = Modifier.padding(start = 8.dp, top = 10.dp, bottom = 2.dp))
                        }
                        items(personalizedTracks.take(12), key = { "personal:${it.key}" }) { track ->
                            val task = tasks.firstOrNull { it.trackKey == track.key && it.status !in setOf(DownloadStatus.Cancelled, DownloadStatus.Failed) }
                            OnlineTrackRow(track, task, previewKey == track.key, previewPlaying && previewKey == track.key,
                                onPreview = {
                                    if (previewKey == track.key) {
                                        if (previewPlayer.isPlaying) previewPlayer.pause() else previewPlayer.play()
                                    } else if (!track.previewUrl.isNullOrBlank()) {
                                        onPreviewStart(); previewKey = track.key
                                        previewPlayer.setMediaItem(MediaItem.fromUri(track.previewUrl!!)); previewPlayer.prepare(); previewPlayer.play()
                                    } else if (track.providerId == YtDlpCore.PROVIDER_ID && track.downloadUrl != null) {
                                        onPreviewStart(); previewKey = track.key; status = "Resolving preview…"
                                        resolveJob?.cancel(); resolveJob = scope.launch {
                                            runCatching { YtDlp.streamUrl(track.downloadUrl) }.onSuccess { stream ->
                                                previewPlayer.setMediaItem(MediaItem.fromUri(stream)); previewPlayer.prepare(); previewPlayer.play()
                                            }.onFailure { previewKey = null; status = "Preview unavailable" }
                                        }
                                    } else status = "Preview not available"
                                },
                                onDownload = { status = DownloadManager.enqueue(context, track) },
                                onOpenDownloads = { showDownloads = true })
                        }
                    }
                    item {
                        Text("WORLDWIDE TRENDING", color = tokens.textTertiary, style = IceType.caption,
                            modifier = Modifier.padding(start = 8.dp, top = 12.dp, bottom = 2.dp))
                    }
                    items(globalTracks.take(24), key = { "global:${it.key}" }) { track ->
                        val task = tasks.firstOrNull { it.trackKey == track.key && it.status !in setOf(DownloadStatus.Cancelled, DownloadStatus.Failed) }
                        OnlineTrackRow(track, task, previewKey == track.key, previewPlaying && previewKey == track.key,
                            onPreview = {
                                val url = track.previewUrl
                                if (previewKey == track.key) {
                                    if (previewPlayer.isPlaying) previewPlayer.pause() else previewPlayer.play()
                                } else if (url != null) {
                                    onPreviewStart(); previewPlayer.setMediaItem(MediaItem.fromUri(url)); previewPlayer.prepare(); previewPlayer.play(); previewKey = track.key
                                } else if (track.providerId == YtDlpCore.PROVIDER_ID && track.downloadUrl != null) {
                                    onPreviewStart(); previewKey = track.key; status = "Resolving preview…"
                                    resolveJob?.cancel(); resolveJob = scope.launch {
                                        runCatching { YtDlp.streamUrl(track.downloadUrl) }.onSuccess { stream ->
                                            previewPlayer.setMediaItem(MediaItem.fromUri(stream)); previewPlayer.prepare(); previewPlayer.play()
                                        }.onFailure { previewKey = null; status = "Preview unavailable" }
                                    }
                                } else status = "Preview not available"
                            },
                            onDownload = { status = DownloadManager.enqueue(context, track) },
                            onOpenDownloads = { showDownloads = true })
                    }
                }
            }
            tab == DiscoveryTab.Artists -> {
                val artists = tracks.groupBy { it.artist }
                    .entries.sortedByDescending { it.value.size }
                LazyColumn(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 18.dp, end = 18.dp, top = 6.dp, bottom = 28.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(artists, key = { it.key }) { (artist, artistTracks) ->
                        GroupRow(
                            title = artist,
                            subtitle = "${artistTracks.size} tracks · " +
                                artistTracks.map { it.providerName }.distinct().joinToString(", "),
                            onClick = { runSearch(artist) }
                        )
                    }
                }
            }
            tab == DiscoveryTab.Albums -> {
                val albums = tracks.groupBy { it.album to it.artist }
                    .entries.sortedByDescending { it.value.size }
                LazyColumn(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 18.dp, end = 18.dp, top = 6.dp, bottom = 28.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(albums, key = { it.key.first + it.key.second }) { (key, albumTracks) ->
                        GroupRow(
                            title = key.first,
                            subtitle = "${key.second} · ${albumTracks.size} tracks",
                            onClick = { runSearch(key.first) }
                        )
                    }
                }
            }
            else -> {
                LazyColumn(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 14.dp, end = 14.dp, top = 6.dp, bottom = 28.dp
                    )
                ) {
                    if (tab == DiscoveryTab.All) {
                        item {
                            Text(
                                "${tracks.size} tracks · " +
                                    "${tracks.map { it.artist }.distinct().size} artists · " +
                                    "${tracks.map { it.album }.distinct().size} albums",
                                style = IceType.caption, color = tokens.textTertiary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                            )
                        }
                    }
                    items(tracks, key = { it.key }) { track ->
                        val task = tasks.firstOrNull {
                            it.trackKey == track.key &&
                                it.status != DownloadStatus.Cancelled &&
                                it.status != DownloadStatus.Failed
                        }
                        OnlineTrackRow(
                            track = track,
                            task = task,
                            isPreviewing = previewKey == track.key,
                            previewPlaying = previewPlaying && previewKey == track.key,
                            onPreview = {
                                fun start(url: String) {
                                    previewPlayer.setMediaItem(MediaItem.fromUri(url))
                                    previewPlayer.prepare()
                                    previewPlayer.play()
                                }
                                val url = track.previewUrl
                                val youtube = track.providerId == YtDlpCore.PROVIDER_ID
                                if (url.isNullOrBlank() && !youtube) {
                                    status = "Preview not available for this track"
                                } else if (previewKey == track.key) {
                                    if (previewPlayer.isPlaying) previewPlayer.pause()
                                    else previewPlayer.play()
                                } else {
                                    onPreviewStart()
                                    resolveJob?.cancel()
                                    previewPlayer.stop()
                                    previewKey = track.key
                                    if (url != null) start(url) else {
                                        status = "Loading preview…"
                                        resolveJob = scope.launch {
                                            try {
                                                start(YtDlp.streamUrl(track.downloadUrl!!))
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (_: Exception) {
                                                status = "Preview failed for this track"
                                                previewKey = null
                                            }
                                        }
                                    }
                                }
                            },
                            onDownload = {
                                status = DownloadManager.enqueue(context, track)
                            },
                            onOpenDownloads = { showDownloads = true }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupRow(title: String, subtitle: String, onClick: () -> Unit) {
    val tokens = LocalIce.current
    GlassSurface(
        modifier = Modifier.fillMaxWidth()
            .clickable(role = Role.Button) { onClick() },
        shape = RoundedCornerShape(tokens.radius(18.dp))
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    title, style = IceType.songTitle, color = tokens.textPrimary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Text(
                    subtitle, style = IceType.metadata, color = tokens.textSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                IceIcons.ChevronRight, contentDescription = null,
                tint = tokens.textTertiary, modifier = Modifier.size(19.dp)
            )
        }
    }
}

@Composable
private fun OnlineTrackRow(
    track: OnlineTrack,
    task: DownloadTask?,
    isPreviewing: Boolean,
    previewPlaying: Boolean,
    onPreview: () -> Unit,
    onDownload: () -> Unit,
    onOpenDownloads: () -> Unit
) {
    val tokens = LocalIce.current
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(tokens.radius(18.dp)))
            .background(
                if (isPreviewing) tokens.accent.copy(alpha = 0.08f) else Color.Transparent
            )
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OnlineArtwork(track, 52.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                track.title, style = IceType.songTitle, color = tokens.textPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Text(
                "${track.artist} · ${track.album}",
                style = IceType.metadata, color = tokens.textSecondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Text(
                "${DiscoveryLogic.formatDuration(track.durationMs)} · ${track.providerName} · " +
                    track.licenseName +
                    if (track.sizeBytes > 0) " · ${DiscoveryLogic.formatBytes(track.sizeBytes)}" else "",
                style = IceType.caption, color = tokens.textTertiary,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (task != null && task.status == DownloadStatus.Downloading) {
                Spacer(Modifier.height(5.dp))
                LinearProgressIndicator(
                    progress = { task.progress },
                    color = tokens.accent,
                    trackColor = tokens.surfaceVariant,
                    modifier = Modifier.fillMaxWidth().height(3.dp)
                        .clip(RoundedCornerShape(999.dp))
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        GlassIconButton(
            icon = if (previewPlaying) IceIcons.Pause else IceIcons.Play,
            description = if (previewPlaying) "Pause preview" else "Preview ${track.title}",
            onClick = onPreview,
            size = 42.dp, iconSize = 19.dp,
            active = isPreviewing
        )
        Spacer(Modifier.width(6.dp))
        when {
            !track.downloadable -> Text(
                "No download",
                style = IceType.caption, color = tokens.textTertiary
            )
            task == null -> GlassIconButton(
                icon = IceIcons.Download,
                description = "Download ${track.title}",
                onClick = onDownload,
                size = 42.dp, iconSize = 19.dp
            )
            task.status == DownloadStatus.Completed -> GlassIconButton(
                icon = IceIcons.Check,
                description = "Downloaded",
                onClick = onOpenDownloads,
                size = 42.dp, iconSize = 19.dp, active = true
            )
            else -> GlassIconButton(
                icon = IceIcons.Download,
                description = "Download ${task.status.name.lowercase(Locale.ROOT)}",
                onClick = onOpenDownloads,
                size = 42.dp, iconSize = 19.dp, active = true
            )
        }
    }
}

@Composable
fun DownloadManagerScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val tokens = LocalIce.current
    val tasks by DownloadStore.tasks.collectAsState()
    LaunchedEffect(Unit) { DownloadStore.init(context) }
    val (downloadsBytes, freeBytes) = remember(tasks) { DownloadManager.storageInfo(context) }
    val active = tasks.filter {
        it.status == DownloadStatus.Queued || it.status == DownloadStatus.Downloading ||
            it.status == DownloadStatus.Paused
    }
    val completed = tasks.filter { it.status == DownloadStatus.Completed }
    val failed = tasks.filter {
        it.status == DownloadStatus.Failed || it.status == DownloadStatus.Cancelled
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding()
                .padding(start = 14.dp, end = 20.dp, top = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GlassIconButton(IceIcons.ChevronLeft, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Downloads", style = IceType.screenTitle, color = tokens.textPrimary)
                Text(
                    "${DiscoveryLogic.formatBytes(downloadsBytes)} downloaded · " +
                        "${DiscoveryLogic.formatBytes(freeBytes)} free",
                    style = IceType.metadata, color = tokens.textSecondary
                )
            }
        }
        if (tasks.isEmpty()) {
            EmptyState(
                IceIcons.Download,
                "No downloads yet",
                "Tracks you download from Discover will appear here with progress, pause and retry controls."
            )
            return@Column
        }
        LazyColumn(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 18.dp, end = 18.dp, top = 8.dp, bottom = 28.dp
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (active.isNotEmpty()) {
                item { DownloadSectionHeader("In progress") }
                items(active, key = { it.id }) { task -> DownloadTaskRow(task) }
            }
            if (completed.isNotEmpty()) {
                item { DownloadSectionHeader("Completed") }
                items(completed, key = { it.id }) { task -> DownloadTaskRow(task) }
            }
            if (failed.isNotEmpty()) {
                item { DownloadSectionHeader("Failed & cancelled") }
                items(failed, key = { it.id }) { task -> DownloadTaskRow(task) }
            }
            if (completed.isNotEmpty() || failed.isNotEmpty()) {
                item {
                    Spacer(Modifier.height(8.dp))
                    IceButton(
                        "Clear completed history",
                        onClick = { DownloadManager.clearHistory(context) },
                        primary = false,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadSectionHeader(title: String) {
    val tokens = LocalIce.current
    Text(
        title.uppercase(),
        style = IceType.caption.copy(
            letterSpacing = 1.6.sp,
            fontWeight = FontWeight.Bold
        ),
        color = tokens.textTertiary,
        modifier = Modifier.padding(start = 6.dp, top = 10.dp, bottom = 2.dp)
    )
}

@Composable
private fun DownloadTaskRow(task: DownloadTask) {
    val context = LocalContext.current
    val tokens = LocalIce.current
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(tokens.radius(20.dp))
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        task.title, style = IceType.songTitle, color = tokens.textPrimary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        listOf(
                            task.artist,
                            task.sourceLabel.ifBlank { task.providerName },
                            if (task.kind == "video") "Video" else "Audio",
                            task.licenseName
                        ).filter { it.isNotBlank() }.joinToString(" · "),
                        style = IceType.metadata, color = tokens.textSecondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    when (task.status) {
                        DownloadStatus.Downloading -> "${(task.progress * 100).roundToInt()}%"
                        else -> task.status.name
                    },
                    style = IceType.label,
                    color = if (task.status == DownloadStatus.Failed) tokens.danger else tokens.accent
                )
            }
            if (task.status == DownloadStatus.Downloading ||
                task.status == DownloadStatus.Paused || task.status == DownloadStatus.Queued
            ) {
                Spacer(Modifier.height(9.dp))
                LinearProgressIndicator(
                    progress = { task.progress },
                    color = tokens.accent,
                    trackColor = tokens.surfaceVariant,
                    modifier = Modifier.fillMaxWidth().height(4.dp)
                        .clip(RoundedCornerShape(999.dp))
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    buildString {
                        append(DiscoveryLogic.formatBytes(task.downloadedBytes))
                        if (task.totalBytes > 0) {
                            append(" of ").append(DiscoveryLogic.formatBytes(task.totalBytes))
                        }
                        if (task.speedBps > 0) {
                            append(" · ").append(DiscoveryLogic.formatBytes(task.speedBps)).append("/s")
                        }
                        if (!task.error.isNullOrBlank()) append(" · ").append(task.error)
                    },
                    style = IceType.caption, color = tokens.textTertiary
                )
            }
            if (!task.error.isNullOrBlank() && task.status == DownloadStatus.Failed) {
                Spacer(Modifier.height(5.dp))
                Text(task.error, style = IceType.caption, color = tokens.danger)
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (task.status) {
                    DownloadStatus.Downloading -> {
                        IceChip("Pause", selected = false, onClick = {
                            DownloadManager.pause(context, task.id)
                        })
                        IceChip("Cancel", selected = false, onClick = {
                            DownloadManager.cancel(context, task.id)
                        })
                    }
                    DownloadStatus.Paused, DownloadStatus.Queued -> {
                        if (task.status == DownloadStatus.Paused) {
                            IceChip("Resume", selected = false, onClick = {
                                DownloadManager.resume(context, task.id)
                            })
                        }
                        IceChip("Cancel", selected = false, onClick = {
                            DownloadManager.cancel(context, task.id)
                        })
                    }
                    DownloadStatus.Failed, DownloadStatus.Cancelled -> {
                        IceChip("Retry", selected = false, onClick = {
                            DownloadManager.resume(context, task.id)
                        })
                    }
                    DownloadStatus.Completed -> {
                        Text(
                            (if (task.kind == "video") "In Movies/ICE · "
                            else "In library · ") +
                                DiscoveryLogic.formatBytes(task.totalBytes),
                            style = IceType.caption, color = tokens.textTertiary
                        )
                    }
                }
            }
        }
    }
}
