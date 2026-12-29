package com.pro.ice

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.Data
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking

/**
 * Bulk lyrics download (v2.14.1, Pro request): fetch lyrics for every
 * library track that lacks them, not only when a song plays.
 *
 * Reuses the existing LRCLIB engine ([LyricsRepository.ensureLyrics]):
 * exact signature first, then scored search; confident matches saved to
 * Room + permanent .lrc/.txt immediately per track (partial progress
 * survives), ambiguous matches counted for review and never auto-applied,
 * manual/edited/instrumental/cached tracks skipped, not-found tracks
 * cool down 30 days, identical title/artist tracks share one lookup,
 * sequential requests with a polite delay (LRCLIB-friendly).
 */
object BulkLyrics {
    private const val WORK_NAME = "ice-bulk-lyrics"
    private const val PREFS = "ice_bulk_lyrics"
    private const val NOTIFICATION_ID = 4711
    private const val CHANNEL_ID = "ice_lyrics_download"

    private val _progress = MutableStateFlow(BulkLyricsCore.Progress())
    val progress: StateFlow<BulkLyricsCore.Progress> = _progress

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isPaused(context: Context): Boolean = prefs(context).getBoolean("paused", false)
    private fun setPaused(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean("paused", v).apply()

    /** Song ids whose bulk match was ambiguous (review in lyrics view). */
    fun reviewIds(context: Context): List<Long> =
        prefs(context).getString("review_ids", "").orEmpty()
            .split(',').mapNotNull { it.toLongOrNull() }

    private fun addReviewId(context: Context, songId: Long) {
        val ids = (reviewIds(context) + songId).distinct().takeLast(500)
        prefs(context).edit().putString("review_ids", ids.joinToString(",")).apply()
    }

    fun lastSummary(context: Context): String =
        prefs(context).getString("summary", "") ?: ""

    /** Queue a bulk run. [force] = explicit tap: ignore not-found cooldown. */
    fun enqueue(context: Context, force: Boolean) {
        val app = context.applicationContext
        setPaused(app, false)
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(
                if (IcePrefs.lyricsWifiOnly(app)) NetworkType.UNMETERED
                else NetworkType.CONNECTED
            )
            .build()
        val request = OneTimeWorkRequestBuilder<BulkLyricsWorker>()
            .setConstraints(constraints)
            .setInputData(Data.Builder().putBoolean("force", force).build())
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(
            WORK_NAME,
            if (force) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            request
        )
        _progress.value = _progress.value.copy(
            running = true, paused = false,
            message = "Lyrics download queued…"
        )
    }

    /** Automatic run after library load (new tracks included). */
    fun enqueueAutoIfEnabled(context: Context) {
        val app = context.applicationContext
        if (IcePrefs.lyricsBulkAuto(app) && IcePrefs.lyricsAutoSearch(app) &&
            IcePrefs.lyricsAutoDownload(app)
        ) {
            enqueue(app, force = false)
        }
    }

    fun pause(context: Context) {
        setPaused(context.applicationContext, true)
        _progress.value = _progress.value.copy(paused = true)
    }

    fun resume(context: Context) = enqueue(context, force = false)

    fun cancel(context: Context) {
        val app = context.applicationContext
        setPaused(app, false)
        WorkManager.getInstance(app).cancelUniqueWork(WORK_NAME)
        _progress.value = _progress.value.copy(
            running = false, paused = false, message = "Lyrics download cancelled"
        )
        notify(app, _progress.value, finished = true)
    }

    internal suspend fun run(context: Context, force: Boolean) {
        val app = context.applicationContext
        val songs = MusicRepository.scan(app)
        val dao = IceDatabase.get(app).dao()
        val existing = dao.allLyrics()
            .filter { it.text.isNotBlank() || it.format == "instrumental" }
            .map { it.songId }.toSet()
        val failures = songs.mapNotNull { song ->
            IcePrefs.lyricsFailure(app, song.id)?.let { song.id to it }
        }.toMap()
        val selection = BulkLyricsCore.select(
            songs.map { BulkLyricsCore.Candidate(it.id, it.title, it.artist) },
            existing, failures, System.currentTimeMillis(), force
        )
        var progress = BulkLyricsCore.Progress(
            running = true, total = selection.queuedSongs,
            message = when {
                selection.queuedSongs == 0 ->
                    "All ${songs.size} songs already have lyrics" +
                        if (selection.skippedCooldown > 0) {
                            " (${selection.skippedCooldown} not found recently; " +
                                "tap Download all to retry)"
                        } else ""
                else -> ""
            }
        )
        publish(app, progress)
        if (selection.queuedSongs == 0) {
            finish(app, progress)
            return
        }
        val byId = songs.associateBy { it.id }
        for (group in selection.groups) {
            if (isPaused(app)) {
                progress = progress.copy(paused = true)
                publish(app, progress)
                return
            }
            val representative = byId[group.representative.songId] ?: continue
            val outcome = try {
                LyricsRepository.ensureLyrics(
                    app, LyricsQuery.from(representative),
                    force = force, persist = true, allowNetwork = true
                )
            } catch (_: Exception) {
                LyricsOutcome.Unavailable("error", "Lyrics search failed")
            }
            when (outcome) {
                is LyricsOutcome.Found -> {
                    // Persist permanently right away (not just async), and
                    // share the result with duplicate tracks.
                    for (songId in group.songIds) {
                        val song = byId[songId] ?: continue
                        val entity = outcome.entity.copy(
                            songId = songId, title = song.title, artist = song.artist
                        )
                        try {
                            dao.saveLyrics(entity)
                            PermanentMusicMetadataManager.preserveLyrics(
                                app, songId, song.title, song.artist,
                                song.album, song.durationMs, entity
                            )
                        } catch (_: Exception) {
                        }
                    }
                    progress = progress.copy(found = progress.found + group.songIds.size)
                }
                is LyricsOutcome.Ambiguous -> {
                    group.songIds.forEach { addReviewId(app, it) }
                    progress = progress.copy(review = progress.review + group.songIds.size)
                }
                is LyricsOutcome.Unavailable -> {
                    progress = if (outcome.kind == "not_found") {
                        progress.copy(notFound = progress.notFound + group.songIds.size)
                    } else {
                        progress.copy(failed = progress.failed + group.songIds.size)
                    }
                    // Offline / Wi-Fi-only / rate-limited: stop politely,
                    // remaining tracks retry on the next automatic run.
                    if (outcome.kind in setOf("offline", "wifi_only", "rate_limited")) {
                        progress = progress.copy(
                            done = progress.done + group.songIds.size,
                            message = outcome.message
                        )
                        publish(app, progress)
                        finish(app, progress)
                        return
                    }
                }
                LyricsOutcome.Disabled ->
                    progress = progress.copy(failed = progress.failed + group.songIds.size)
            }
            progress = progress.copy(done = progress.done + group.songIds.size)
            publish(app, progress)
            delay(350) // polite LRCLIB pacing, one request at a time
        }
        finish(app, progress)
    }

    private fun publish(context: Context, progress: BulkLyricsCore.Progress) {
        _progress.value = progress
        notify(context, progress, finished = false)
    }

    private fun finish(context: Context, progress: BulkLyricsCore.Progress) {
        val done = progress.copy(running = false, paused = false)
        _progress.value = done
        prefs(context).edit().putString("summary", done.summary()).apply()
        notify(context, done, finished = true)
    }

    private fun notify(
        context: Context,
        progress: BulkLyricsCore.Progress,
        finished: Boolean
    ) {
        try {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE)
                as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID, "Lyrics download",
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("ICE lyrics")
                .setContentText(progress.summary().ifBlank { "Downloading lyrics…" })
                .setOngoing(!finished && progress.running)
                .setOnlyAlertOnce(true)
            if (progress.running && progress.total > 0) {
                builder.setProgress(progress.total, progress.done, false)
            }
            manager.notify(NOTIFICATION_ID, builder.build())
        } catch (_: Exception) {
            // Notification permission may be denied; settings UI still shows progress.
        }
    }
}

class BulkLyricsWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {
    override fun doWork(): Result {
        return try {
            runBlocking {
                BulkLyrics.run(applicationContext, inputData.getBoolean("force", false))
            }
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
