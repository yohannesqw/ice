package com.pro.ice

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** yt-dlp + ffmpeg bundled by youtubedl-android. */
object YtDlp {
    private const val UPDATE_INTERVAL_MS = 24 * 60 * 60 * 1000L
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var appContext: Context? = null
    private var ready = false
    @Volatile private var updateRunning = false

    fun attach(context: Context) {
        appContext = context.applicationContext
    }

    /**
     * Unpacks the runtime on first use, then keeps yt-dlp itself current
     * (at most once a day): old releases stop working when YouTube changes.
     */
    private suspend fun prepare(): Context = withContext(Dispatchers.IO) {
        val context = appContext ?: throw IllegalStateException("YouTube engine not attached")
        mutex.withLock {
            if (!ready) {
                YoutubeDL.getInstance().init(context)
                FFmpeg.getInstance().init(context)
                ready = true
            }
        }
        context
    }

    /** Runs a request; cancelling the coroutine kills the yt-dlp process. */
    private suspend fun run(
        request: YoutubeDLRequest,
        processId: String,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): String = suspendCancellableCoroutine { continuation ->
        val job = scope.launch {
            try {
                val response = YoutubeDL.getInstance().execute(request, processId) { percent, _, line ->
                    onProgress(percent, line)
                }
                if (continuation.isActive) continuation.resume(response.out)
            } catch (e: Exception) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
        }
        continuation.invokeOnCancellation {
            job.cancel()
            stop(processId)
        }
    }

    fun stop(processId: String) {
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
    }

    private fun request(url: String) = YoutubeDLRequest(url).apply {
        addOption("--no-warnings")
        addOption("--socket-timeout", "20")
    }

    /**
     * Updating yt-dlp can take several seconds and must never hold up the first
     * search. Run the daily update only after the first request has returned.
     */
    private fun scheduleUpdate(context: Context) {
        val prefs = context.getSharedPreferences("ytdlp", Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong("updated", 0L) <= UPDATE_INTERVAL_MS ||
            updateRunning
        ) return
        synchronized(this) {
            if (updateRunning) return
            updateRunning = true
        }
        scope.launch {
            try {
                runCatching {
                    YoutubeDL.getInstance()
                        .updateYoutubeDL(context, YoutubeDL.UpdateChannel.STABLE)
                    prefs.edit().putLong("updated", System.currentTimeMillis()).apply()
                }
            } finally {
                updateRunning = false
            }
        }
    }

    suspend fun search(query: String, limit: Int): List<OnlineTrack> {
        val context = prepare()
        val request = request("ytsearch${limit.coerceIn(1, 50)}:$query").apply {
            addOption("--flat-playlist")
            addOption("--dump-single-json")
        }
        val results = YtDlpCore.parseSearch(run(request, "search-" + UUID.randomUUID()))
        scheduleUpdate(context)
        return results
    }

    /** Search any yt-dlp-supported extractor (for example scsearch for SoundCloud). */
    suspend fun searchExtractor(
        expression: String,
        providerId: String,
        providerName: String,
        limit: Int = 25
    ): List<OnlineTrack> {
        val context = prepare()
        val request = request(expression).apply {
            addOption("--flat-playlist")
            addOption("--dump-single-json")
            addOption("--playlist-end", limit.coerceIn(1, 30).toString())
        }
        val results = YtDlpCore.parseExtractorSearch(
            run(request, "extractor-search-" + UUID.randomUUID()), providerId, providerName
        )
        scheduleUpdate(context)
        return results
    }

    /** Direct audio stream URL for the preview player. */
    suspend fun streamUrl(watchUrl: String): String {
        prepare()
        val request = request(watchUrl).apply {
            addOption("--no-playlist")
            addOption("-f", "bestaudio[ext=m4a]/bestaudio")
            addOption("--get-url")
        }
        return run(request, "preview-" + UUID.randomUUID())
            .lineSequence().map { it.trim() }.firstOrNull { it.startsWith("https://") }
            ?: throw IllegalStateException("No audio stream found")
    }

    fun workDir(context: Context, taskId: String): File =
        File(File(context.filesDir, "download_parts"), "yt_$taskId")

    /** Downloads the audio as a tagged .m4a. Partial data is kept for resume. */
    suspend fun downloadAudio(
        task: DownloadTask,
        onProgress: (percent: Float, totalBytes: Long) -> Unit
    ): File {
        val context = prepare()
        val dir = workDir(context, task.id).apply { mkdirs() }
        val request = request(task.url).apply {
            addOption("--no-playlist")
            addOption("--no-mtime")
            addOption("-f", "bestaudio[ext=m4a]/bestaudio")
            addOption("-x")
            addOption("--audio-format", "m4a")
            addOption("--embed-metadata")
            addOption("--postprocessor-args", YtDlpCore.metadataArgs(task.title, task.artist, task.album))
            addOption("-o", File(dir, "audio.%(ext)s").absolutePath)
        }
        run(request, task.id) { percent, line -> onProgress(percent, YtDlpCore.totalBytes(line)) }
        return File(dir, "audio.m4a").takeIf { it.length() > 0 }
            ?: throw IllegalStateException("yt-dlp produced no audio file")
    }
}

class YouTubeProvider : MusicProvider {
    override val id = YtDlpCore.PROVIDER_ID
    override val name = YtDlpCore.PROVIDER_NAME

    override suspend fun search(query: String, limit: Int): List<OnlineTrack> =
        if (query.isBlank()) emptyList() else YtDlp.search(query.trim(), limit)
}
