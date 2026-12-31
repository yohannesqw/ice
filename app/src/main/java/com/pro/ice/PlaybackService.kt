package com.pro.ice

import android.app.PendingIntent
import android.content.Intent
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class EqBand(
    val index: Short,
    val centerHz: Int,
    val levelMb: Short,
    val minMb: Short,
    val maxMb: Short
)

/** What loudness is applied to the current track, and where it came from. */
data class LoudnessUiState(
    val songId: Long = -1L,
    val title: String = "",
    val source: LoudnessSource = LoudnessSource.NONE,
    val gainDb: Double = 0.0,
    val detail: String = "",
    val measuredLufs: Double? = null
)

class PlaybackService : MediaLibraryService() {
    private var mediaSession: MediaLibrarySession? = null
    private lateinit var player: ExoPlayer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var lastRecordedId: Long? = null
    private var lastRecordedAt: Long = 0L
    private var crossfadeJob: Job? = null
    // v2.13 loudness: volume factor (attenuation) + enhancer boost.
    private var loudnessEnhancer: LoudnessEnhancer? = null
    @Volatile private var loudnessVolumeFactor: Float = 1f
    @Volatile private var loudnessEnhancerMb: Int = 0
    @Volatile private var fadeFactor: Float = 1f
    @Volatile private var currentLoudnessSongId: Long = -1L
    private var crossfadingFromIndex: Int = -1
    private var suppressCrossfadeCancel: Boolean = false
    @Volatile private var cachedSongs: List<Song> = emptyList()

    @Volatile private var favoriteIdsCache: Set<Long> = emptySet()

    private val ticker = object : Runnable {
        override fun run() {
            checkSleepTimer()
            checkCrossfade()
            try {
                LyricsDisplay.tick(this@PlaybackService, player.currentPosition, player.isPlaying)
            } catch (_: Exception) {}
            try {
                // ICE Wrapped: throttled segment flush (at most 1/min).
                ListeningRecorder.tick(this@PlaybackService)
            } catch (_: Exception) {}
            try {
                // Throttled inside the updater: only placed widgets, only
                // when the visible progress/lyric value changed.
                IceWidgetUpdater.onPositionTick(
                    this@PlaybackService,
                    player.currentPosition,
                    player.duration.coerceAtLeast(0L),
                    player.isPlaying
                )
            } catch (_: Exception) {}
            handler.postDelayed(this, 250L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.setPlaybackSpeed(IcePrefs.playbackSpeed(this))
        player.shuffleModeEnabled = IcePrefs.shuffle(this)
        player.repeatMode = IcePrefs.repeatMode(this)
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (!suppressCrossfadeCancel) {
                    crossfadeJob?.cancel()
                    applyVolume(1f)
                    crossfadingFromIndex = -1
                }
                // v2.13: resolve ReplayGain / measured loudness for the
                // new track (unity until known; unknown stays unity).
                resolveLoudnessFor(mediaItem)
                publishNowPlaying()
                saveQueueSnapshot()
                // Automated lyrics discovery + notification/overlay sync.
                try {
                    val id = mediaItem?.mediaId?.removePrefix("song:")?.toLongOrNull()
                    val song = id?.let { sid -> cachedSongs.firstOrNull { it.id == sid } }
                    val query = when {
                        song != null -> LyricsQuery.from(song)
                        id != null && mediaItem != null -> LyricsQuery(
                            songId = id,
                            title = mediaItem.mediaMetadata.title?.toString() ?: "",
                            artist = mediaItem.mediaMetadata.artist?.toString() ?: "",
                            album = mediaItem.mediaMetadata.albumTitle?.toString() ?: "",
                            durationMs = player.duration.coerceAtLeast(0L)
                        )
                        else -> null
                    }
                    LyricsDisplay.onTrackChanged(this@PlaybackService, query)
                } catch (_: Exception) {}
                val songId = mediaItem?.mediaId?.removePrefix("song:")?.toLongOrNull()
                // ICE Wrapped listening-event recording (local only).
                try {
                    val song = songId?.let { sid -> cachedSongs.firstOrNull { it.id == sid } }
                    ListeningRecorder.onTrackChanged(
                        context = this@PlaybackService,
                        songId = songId,
                        title = song?.title
                            ?: mediaItem?.mediaMetadata?.title?.toString() ?: "",
                        artist = song?.artist
                            ?: mediaItem?.mediaMetadata?.artist?.toString() ?: "",
                        album = song?.album
                            ?: mediaItem?.mediaMetadata?.albumTitle?.toString() ?: "",
                        genre = song?.genre ?: "",
                        trackDurationMs = song?.durationMs
                            ?: player.duration.coerceAtLeast(0L),
                        isPlaying = player.isPlaying
                    )
                } catch (_: Exception) {}
                val now = System.currentTimeMillis()
                if (songId != null && player.playWhenReady &&
                    (songId != lastRecordedId || now - lastRecordedAt > 30_000L)
                ) {
                    lastRecordedId = songId
                    lastRecordedAt = now
                    IcePrefs.recordPlay(this@PlaybackService, songId)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                publishNowPlaying()
                try {
                    ListeningRecorder.onPlayingChanged(this@PlaybackService, isPlaying)
                } catch (_: Exception) {}
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                IcePrefs.setShuffle(this@PlaybackService, shuffleModeEnabled)
                publishNowPlaying()
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                IcePrefs.setRepeatMode(this@PlaybackService, repeatMode)
                publishNowPlaying()
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                releaseEffects()
                ensureEffects()
                ensureLoudnessEnhancer()
            }
        })

        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        mediaSession = MediaLibrarySession.Builder(this, player, LibraryCallback())
            .setSessionActivity(sessionActivity)
            .build()

        try {
            val provider = DefaultMediaNotificationProvider.Builder(this)
                .setChannelId("ice_playback")
                .setChannelName(R.string.app_name)
                .setNotificationId(1001)
                .build()
            provider.setSmallIcon(R.drawable.ic_notification)
            setMediaNotificationProvider(provider)
        } catch (_: Exception) {
            // Media3 falls back to its default notification provider.
        }

        handler.post(ticker)
        scope.launch(Dispatchers.IO) {
            cachedSongs = scanWithOverrides()
            favoriteIdsCache = try {
                IceDatabase.get(this@PlaybackService).dao().favoriteIds().toSet()
            } catch (_: Exception) {
                emptySet()
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!player.isPlaying) {
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        try { ListeningRecorder.flush(this) } catch (_: Exception) {}
        try { LyricsDisplay.hideAll(this) } catch (_: Exception) {}
        crossfadeJob?.cancel()
        releaseEffects()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        if (instance === this) instance = null
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun scanWithOverrides(): List<Song> {
        val raw = MusicRepository.scan(this)
        val overrides = try {
            IceDatabase.get(this).dao().metadataOverrides()
        } catch (_: Exception) {
            emptyList()
        }
        return MusicRepository.applyOverrides(raw, overrides)
    }

    private fun songsBlocking(): List<Song> {
        if (cachedSongs.isEmpty()) {
            cachedSongs = MusicRepository.scan(this)
        }
        return cachedSongs
    }

    private fun publishNowPlaying() {
        val item = player.currentMediaItem
        val metadata = item?.mediaMetadata
        val songId = item?.mediaId?.removePrefix("song:")?.toLongOrNull() ?: -1L
        val song = cachedSongs.firstOrNull { it.id == songId }
        val snapshot = WidgetSnapshot(
            songId = songId,
            title = metadata?.title?.toString() ?: song?.title ?: "Nothing playing",
            artist = metadata?.artist?.toString() ?: song?.artist ?: "Tap play to resume",
            album = metadata?.albumTitle?.toString() ?: song?.album ?: "",
            playing = player.isPlaying,
            positionMs = player.currentPosition.coerceAtLeast(0L),
            durationMs = player.duration.coerceAtLeast(0L)
                .takeIf { it > 0 } ?: song?.durationMs ?: 0L,
            artworkUri = (metadata?.artworkUri ?: song?.artworkUri)?.toString(),
            path = song?.path,
            favorite = songId in favoriteIdsCache,
            shuffle = player.shuffleModeEnabled,
            repeatMode = player.repeatMode,
            updatedAt = System.currentTimeMillis()
        )
        IceWidgetUpdater.onPlaybackChanged(this, snapshot, song)
        // Keep the favorite flag accurate without blocking playback.
        if (songId >= 0) {
            scope.launch(Dispatchers.IO) {
                val favorites = try {
                    IceDatabase.get(this@PlaybackService).dao().favoriteIds().toSet()
                } catch (_: Exception) {
                    emptySet()
                }
                if (favorites != favoriteIdsCache) {
                    favoriteIdsCache = favorites
                    withContext(Dispatchers.Main) {
                        IceWidgetUpdater.noteFavorite(
                            this@PlaybackService, songId in favorites
                        )
                        IceWidgetUpdater.update(this@PlaybackService)
                    }
                }
            }
        }
    }

    private fun saveQueueSnapshot() {
        val ids = mutableListOf<Long>()
        for (i in 0 until player.mediaItemCount) {
            val id = player.getMediaItemAt(i).mediaId.removePrefix("song:").toLongOrNull()
            if (id != null) ids += id
        }
        // v2.14.1: never let a transition snapshot shrink the saved
        // queue (single external track / preview list replacing the
        // full library queue caused restore to replay a tiny queue).
        QueueCore.snapshotToSave(
            IcePrefs.queueIds(this), ids,
            player.currentMediaItemIndex.coerceAtLeast(0)
        )?.let { (saveIds, saveIndex) -> IcePrefs.saveQueue(this, saveIds, saveIndex) }
    }

    fun setSleepTimer(minutes: Int) {
        val end = if (minutes <= 0) 0L else System.currentTimeMillis() + minutes * 60_000L
        IcePrefs.setSleepTimerEnd(this, end)
    }

    fun sleepTimerRemainingMs(): Long =
        (IcePrefs.sleepTimerEnd(this) - System.currentTimeMillis()).coerceAtLeast(0L)

    private fun checkSleepTimer() {
        val end = IcePrefs.sleepTimerEnd(this)
        if (end > 0 && System.currentTimeMillis() >= end) {
            IcePrefs.setSleepTimerEnd(this, 0L)
            player.pause()
            publishNowPlaying()
        }
    }

    private fun checkCrossfade() {
        // Gapless and crossfade are mutually exclusive: with gapless on,
        // the single ExoPlayer timeline plays through untouched.
        if (IcePrefs.gapless(this)) return
        val seconds = IcePrefs.crossfadeSeconds(this)
        if (seconds <= 0 || !player.isPlaying || crossfadeJob?.isActive == true) return
        if (player.repeatMode == Player.REPEAT_MODE_ONE) return
        val duration = player.duration
        if (duration <= 0) return
        val remaining = duration - player.currentPosition
        if (remaining !in 300..(seconds * 1000L)) return
        if (player.nextMediaItemIndex == C.INDEX_UNSET) return
        val fromIndex = player.currentMediaItemIndex
        if (crossfadingFromIndex == fromIndex) return
        crossfadingFromIndex = fromIndex
        val fadeMs = remaining.coerceIn(300L, 12_000L)
        crossfadeJob = scope.launch {
            val steps = 24
            for (step in 1..steps) {
                if (!player.isPlaying) break
                applyVolume(1f - (step.toFloat() / steps))
                delay(fadeMs / steps)
            }
            suppressCrossfadeCancel = true
            player.seekToNextMediaItem()
            player.play()
            for (step in 1..steps) {
                applyVolume(step.toFloat() / steps)
                delay((fadeMs / 2) / steps)
            }
            applyVolume(1f)
            suppressCrossfadeCancel = false
            crossfadingFromIndex = -1
        }
    }

    fun ensureEffects(): Boolean {
        if (!::player.isInitialized) return false
        val sessionId = player.audioSessionId
        if (sessionId == 0) return false
        try {
            val fxEnabled = IcePrefs.eqEnabled(this)
            if (equalizer == null) {
                equalizer = Equalizer(0, sessionId).apply { enabled = fxEnabled }
            }
            if (bassBoost == null) {
                bassBoost = BassBoost(0, sessionId).apply {
                    enabled = fxEnabled
                    setStrength(IcePrefs.bassStrength(this@PlaybackService).toShort())
                }
            }
            if (virtualizer == null) {
                try {
                    virtualizer = Virtualizer(0, sessionId).apply {
                        enabled = fxEnabled && IcePrefs.virtualizerStrength(this@PlaybackService) > 0
                        setStrength(IcePrefs.virtualizerStrength(this@PlaybackService).toShort())
                    }
                } catch (_: Exception) {
                    virtualizer = null
                }
            }
            return true
        } catch (_: Exception) {
            return false
        }
    }

    private fun releaseEffects() {
        try { loudnessEnhancer?.release() } catch (_: Exception) {}
        loudnessEnhancer = null
        try { equalizer?.release() } catch (_: Exception) {}
        try { bassBoost?.release() } catch (_: Exception) {}
        try { virtualizer?.release() } catch (_: Exception) {}
        equalizer = null
        bassBoost = null
        virtualizer = null
    }

    fun equalizerEnabled(): Boolean = equalizer?.enabled ?: IcePrefs.eqEnabled(this)

    fun setEqualizerEnabled(enabled: Boolean) {
        IcePrefs.setEqEnabled(this, enabled)
        ensureEffects()
        try {
            equalizer?.enabled = enabled
            bassBoost?.enabled = enabled
            virtualizer?.enabled = enabled && IcePrefs.virtualizerStrength(this) > 0
        } catch (_: Exception) {}
    }

    /** Device-provided equalizer preset names; empty when unsupported. */
    fun equalizerPresets(): List<String> {
        if (!ensureEffects()) return emptyList()
        val eq = equalizer ?: return emptyList()
        return try {
            (0 until eq.numberOfPresets).map { eq.getPresetName(it.toShort()) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun useEqualizerPreset(index: Int) {
        ensureEffects()
        try {
            equalizer?.usePreset(index.toShort())
        } catch (_: Exception) {}
    }

    fun resetEqualizer() {
        ensureEffects()
        try {
            val eq = equalizer ?: return
            for (i in 0 until eq.numberOfBands) eq.setBandLevel(i.toShort(), 0)
        } catch (_: Exception) {}
        setBassStrength(0)
        setVirtualizerStrength(0)
    }

    fun bassStrength(): Short = try {
        bassBoost?.roundedStrength ?: IcePrefs.bassStrength(this).toShort()
    } catch (_: Exception) {
        IcePrefs.bassStrength(this).toShort()
    }

    fun virtualizerSupported(): Boolean {
        ensureEffects()
        return virtualizer != null
    }

    fun virtualizerStrength(): Short = try {
        virtualizer?.roundedStrength ?: IcePrefs.virtualizerStrength(this).toShort()
    } catch (_: Exception) {
        IcePrefs.virtualizerStrength(this).toShort()
    }

    fun setVirtualizerStrength(strength: Short) {
        IcePrefs.setVirtualizerStrength(this, strength.toInt())
        ensureEffects()
        try {
            virtualizer?.setStrength(strength.coerceIn(0, 1000))
            virtualizer?.enabled = IcePrefs.eqEnabled(this) && strength > 0
        } catch (_: Exception) {}
    }

    fun equalizerBands(): List<EqBand> {
        if (!ensureEffects()) return emptyList()
        val eq = equalizer ?: return emptyList()
        return try {
            val range = eq.bandLevelRange
            (0 until eq.numberOfBands).map { i ->
                val band = i.toShort()
                EqBand(
                    index = band,
                    centerHz = eq.getCenterFreq(band) / 1000,
                    levelMb = eq.getBandLevel(band),
                    minMb = range[0],
                    maxMb = range[1]
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun setBandLevel(band: Short, levelMb: Short) {
        ensureEffects()
        try {
            equalizer?.setBandLevel(band, levelMb)
        } catch (_: Exception) {}
    }

    fun setBassStrength(strength: Short) {
        IcePrefs.setBassStrength(this, strength.toInt())
        ensureEffects()
        try {
            bassBoost?.setStrength(strength.coerceIn(0, 1000))
        } catch (_: Exception) {}
    }

    // ------------------------------------------------------------------
    // v2.13 gapless + loudness
    //
    // Playback is a single ExoPlayer whose timeline holds the whole
    // queue (setMediaItems from the UI / onAddMediaItems here), so with
    // crossfade off transitions are the player's own gapless path: no
    // seek, no fade, no second player. Exact sample accuracy still
    // depends on each file's encoder-delay metadata.
    // ------------------------------------------------------------------

    /** Apply fade factor (crossfade) on top of the loudness volume. */
    private fun applyVolume(factor: Float) {
        fadeFactor = factor
        if (!::player.isInitialized) return
        player.volume = (loudnessVolumeFactor * factor).coerceIn(0f, 1f)
    }

    private fun applyLoudnessGain(totalGainDb: Double) {
        val applied = LoudnessMath.appliedGain(totalGainDb)
        loudnessVolumeFactor = applied.volumeFactor
        loudnessEnhancerMb = applied.enhancerMillibels
        // Preserve any in-progress crossfade position.
        applyVolume(fadeFactor)
        ensureLoudnessEnhancer()
    }

    private fun ensureLoudnessEnhancer() {
        if (!::player.isInitialized) return
        val sessionId = player.audioSessionId
        if (sessionId == 0) return
        try {
            if (loudnessEnhancer == null) {
                loudnessEnhancer = LoudnessEnhancer(sessionId)
            }
            // Positive gain only; attenuation goes through player volume.
            // If the device rejects the boost, playback stays at the
            // volume factor — the boost is never faked.
            loudnessEnhancer?.setTargetGain(loudnessEnhancerMb)
            loudnessEnhancer?.enabled = loudnessEnhancerMb > 0
        } catch (_: Exception) {
            try { loudnessEnhancer?.release() } catch (_: Exception) {}
            loudnessEnhancer = null
        }
    }

    private fun resolveLoudnessFor(mediaItem: MediaItem?) {
        val songId = mediaItem?.mediaId?.removePrefix("song:")?.toLongOrNull()
        currentLoudnessSongId = songId ?: -1L
        val mode = IcePrefs.loudnessMode(this)
        if (mode == LoudnessMode.OFF || songId == null) {
            applyLoudnessGain(0.0)
            _loudnessState.value = LoudnessUiState(
                songId = songId ?: -1L,
                title = mediaItem?.mediaMetadata?.title?.toString() ?: "",
                source = LoudnessSource.NONE,
                gainDb = 0.0,
                detail = if (mode == LoudnessMode.OFF) "Loudness off"
                else "No loudness data"
            )
            return
        }
        // Unity until the value is known: never blast an unanalyzed track
        // with the previous track's boost.
        applyLoudnessGain(0.0)
        scope.launch(Dispatchers.IO) {
            val song = cachedSongs.firstOrNull { it.id == songId }
                ?: scanWithOverrides().also { cachedSongs = it }
                    .firstOrNull { it.id == songId }
                ?: return@launch
            val albumSongs = cachedSongs.filter {
                it.album == song.album && it.artist == song.artist
            }
            val info = try {
                LibraryAudioEngine.resolveLoudness(
                    this@PlaybackService, song, mode, albumSongs,
                    analyzeIfMissing = true
                )
            } catch (_: Exception) {
                LoudnessInfo()
            }
            // Mode may have changed while resolving; respect the latest.
            val currentMode = IcePrefs.loudnessMode(this@PlaybackService)
            val totalDb = if (currentMode == LoudnessMode.OFF) 0.0
            else LoudnessMath.totalGainDb(
                info, IcePrefs.loudnessPreampDb(this@PlaybackService).toDouble()
            )
            withContext(Dispatchers.Main) {
                if (currentLoudnessSongId != songId) return@withContext
                applyLoudnessGain(totalDb)
                _loudnessState.value = LoudnessUiState(
                    songId = songId,
                    title = song.title,
                    source = info.source,
                    gainDb = totalDb,
                    detail = info.detail,
                    measuredLufs = info.measuredLufs
                )
            }
        }
    }

    /** Re-apply loudness after a settings change (mode/preamp/gapless). */
    fun refreshLoudness() {
        if (!::player.isInitialized) return
        if (IcePrefs.gapless(this)) {
            crossfadeJob?.cancel()
            crossfadingFromIndex = -1
            applyVolume(1f)
        }
        resolveLoudnessFor(player.currentMediaItem)
    }

    fun refreshLibraryCache() {
        scope.launch(Dispatchers.IO) { cachedSongs = scanWithOverrides() }
    }

    private fun browsableItem(id: String, title: String, subtitle: String, mediaType: Int): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(mediaType)
                    .build()
            )
            .build()

    private inner class LibraryCallback : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(
                LibraryResult.ofItem(
                    browsableItem("root", "ICE", "Offline music", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
                    params
                )
            )

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val songs = songsBlocking()
            val items: List<MediaItem> = when {
                parentId == "root" -> listOf(
                    browsableItem("songs", "Songs", "${songs.size} songs", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
                    browsableItem("albums", "Albums", "${songs.map { it.album }.distinct().size} albums", MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS),
                    browsableItem("artists", "Artists", "${songs.map { it.artist }.distinct().size} artists", MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS),
                    browsableItem("favorites", "Favorites", "Your favorite songs", MediaMetadata.MEDIA_TYPE_PLAYLIST)
                )
                parentId == "songs" -> songs.map { it.toMediaItem(ArtworkEngine.notificationArtworkUri(this@PlaybackService, it)) }
                parentId == "albums" -> songs.groupBy { it.album }.entries
                    .sortedBy { it.key.lowercase() }
                    .map { (album, list) ->
                        browsableItem("album:$album", album, list.firstOrNull()?.artist ?: "", MediaMetadata.MEDIA_TYPE_ALBUM)
                    }
                parentId == "artists" -> songs.groupBy { it.artist }.entries
                    .sortedBy { it.key.lowercase() }
                    .map { (artist, list) ->
                        browsableItem("artist:$artist", artist, "${list.size} songs", MediaMetadata.MEDIA_TYPE_ARTIST)
                    }
                parentId == "favorites" -> {
                    val favoriteIds = try {
                        kotlinx.coroutines.runBlocking { IceDatabase.get(this@PlaybackService).dao().favoriteIds() }.toSet()
                    } catch (_: Exception) {
                        emptySet()
                    }
                    songs.filter { it.id in favoriteIds }.map { it.toMediaItem(ArtworkEngine.notificationArtworkUri(this@PlaybackService, it)) }
                }
                parentId.startsWith("album:") -> {
                    val album = parentId.removePrefix("album:")
                    songs.filter { it.album == album }
                        .sortedWith(compareBy<Song> { it.track }.thenBy { it.title.lowercase() })
                        .map { it.toMediaItem(ArtworkEngine.notificationArtworkUri(this@PlaybackService, it)) }
                }
                parentId.startsWith("artist:") -> {
                    val artist = parentId.removePrefix("artist:")
                    songs.filter { it.artist == artist }
                        .sortedWith(compareBy<Song> { it.album.lowercase() }.thenBy { it.track })
                        .map { it.toMediaItem(ArtworkEngine.notificationArtworkUri(this@PlaybackService, it)) }
                }
                else -> emptyList()
            }
            val paged = if (pageSize > 0) {
                items.drop(page * pageSize).take(pageSize)
            } else items
            return Futures.immediateFuture(
                LibraryResult.ofItemList(ImmutableList.copyOf(paged), params)
            )
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val item = resolveItem(mediaId)
            return Futures.immediateFuture(
                if (item != null) LibraryResult.ofItem(item, null)
                else LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
            )
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<Void>> {
            val count = searchSongs(query).size
            session.notifySearchResultChanged(browser, query, count, params)
            return Futures.immediateFuture(LibraryResult.ofVoid())
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val results = searchSongs(query).map { it.toMediaItem(ArtworkEngine.notificationArtworkUri(this@PlaybackService, it)) }
            val paged = if (pageSize > 0) results.drop(page * pageSize).take(pageSize) else results
            return Futures.immediateFuture(
                LibraryResult.ofItemList(ImmutableList.copyOf(paged), params)
            )
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<MutableList<MediaItem>> {
            val resolved = mutableListOf<MediaItem>()
            for (item in mediaItems) {
                when {
                    item.localConfiguration?.uri != null -> resolved += item
                    item.mediaId.startsWith("album:") -> {
                        val album = item.mediaId.removePrefix("album:")
                        resolved += songsBlocking().filter { it.album == album }.map { it.toMediaItem(ArtworkEngine.notificationArtworkUri(this@PlaybackService, it)) }
                    }
                    item.mediaId.startsWith("artist:") -> {
                        val artist = item.mediaId.removePrefix("artist:")
                        resolved += songsBlocking().filter { it.artist == artist }.map { it.toMediaItem(ArtworkEngine.notificationArtworkUri(this@PlaybackService, it)) }
                    }
                    else -> resolveItem(item.mediaId)?.let { resolved += it }
                }
            }
            return Futures.immediateFuture(resolved)
        }

        private fun searchSongs(query: String): List<Song> {
            val q = query.trim().lowercase()
            if (q.isEmpty()) return emptyList()
            return songsBlocking().filter {
                it.title.lowercase().contains(q) ||
                    it.artist.lowercase().contains(q) ||
                    it.album.lowercase().contains(q)
            }
        }

        private fun resolveItem(mediaId: String): MediaItem? {
            if (!mediaId.startsWith("song:")) return null
            val id = mediaId.removePrefix("song:").toLongOrNull() ?: return null
            return songsBlocking().firstOrNull { it.id == id }?.let { it.toMediaItem(ArtworkEngine.notificationArtworkUri(this@PlaybackService, it)) }
        }
    }

    companion object {
        @Volatile var instance: PlaybackService? = null
            private set

        private val _loudnessState = MutableStateFlow(LoudnessUiState())

        /** Current track loudness source/gain for the settings UI. */
        val loudnessState: StateFlow<LoudnessUiState> = _loudnessState
    }
}
