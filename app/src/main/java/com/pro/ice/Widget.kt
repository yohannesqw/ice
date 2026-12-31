package com.pro.ice

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * ICE home-screen widget system (v2.5), extending the original RemoteViews
 * widget. The original [IceWidgetProvider] is now the Medium player so
 * already-placed widgets keep working; Compact, Large, Glass Lyrics,
 * Album Artwork, Playlist, Minimal and Progress Waveform providers share
 * the same renderer, theme palette and action handling.
 *
 * Updates are push-driven (updatePeriodMillis = 0): the playback service
 * publishes state changes, and a throttled ticker refreshes progress,
 * timestamps, the active lyric line and the waveform only while playing
 * and only when the visible value actually changed.
 */

/** Persisted last-played state used to render widgets after a restart. */
data class WidgetSnapshot(
    val songId: Long = -1L,
    val title: String = "Nothing playing",
    val artist: String = "Tap play to resume",
    val album: String = "",
    val playing: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val artworkUri: String? = null,
    val path: String? = null,
    val favorite: Boolean = false,
    val shuffle: Boolean = false,
    val repeatMode: Int = 0,
    val updatedAt: Long = 0L
)

object WidgetActions {
    const val PLAY_PAUSE = "com.pro.ice.WIDGET_PLAY_PAUSE"
    const val NEXT = "com.pro.ice.WIDGET_NEXT"
    const val PREVIOUS = "com.pro.ice.WIDGET_PREVIOUS"
    const val FAVORITE = "com.pro.ice.WIDGET_FAVORITE"
    const val SHUFFLE = "com.pro.ice.WIDGET_SHUFFLE"
    const val REPEAT = "com.pro.ice.WIDGET_REPEAT"
    const val PLAY_PLAYLIST = "com.pro.ice.WIDGET_PLAY_PLAYLIST"
    const val EXTRA_PLAYLIST_ID = "ice_playlist_id"
    const val EXTRA_SHUFFLE = "ice_shuffle"
    /** Deep-link target extra read by MainActivity. */
    const val EXTRA_OPEN = "ice_open"
    const val EXTRA_OPEN_ID = "ice_open_id"
    const val OPEN_NOW_PLAYING = "now_playing"
    const val OPEN_LYRICS = "lyrics"
    const val OPEN_QUEUE = "queue"
    const val OPEN_PLAYLIST = "playlist"
    const val OPEN_FAVORITES = "favorites"
}

fun widgetProviderClass(kind: WidgetKind): Class<out AppWidgetProvider> = when (kind) {
    WidgetKind.Compact -> IceCompactWidgetProvider::class.java
    WidgetKind.Medium -> IceWidgetProvider::class.java
    WidgetKind.Large -> IceLargeWidgetProvider::class.java
    WidgetKind.Lyrics -> IceLyricsWidgetProvider::class.java
    WidgetKind.Artwork -> IceArtworkWidgetProvider::class.java
    WidgetKind.Playlist -> IcePlaylistWidgetProvider::class.java
    WidgetKind.Minimal -> IceMinimalWidgetProvider::class.java
    WidgetKind.Visualizer -> IceVisualizerWidgetProvider::class.java
    WidgetKind.LyricsOnly -> IceLyricsOnlyWidgetProvider::class.java
}

fun widgetKindForProvider(className: String): WidgetKind =
    WidgetKind.entries.firstOrNull { widgetProviderClass(it).name == className }
        ?: WidgetKind.Medium

fun widgetLayoutRes(kind: WidgetKind): Int = when (kind) {
    WidgetKind.Compact -> R.layout.widget_compact
    WidgetKind.Medium -> R.layout.widget_ice
    WidgetKind.Large -> R.layout.widget_large
    WidgetKind.Lyrics -> R.layout.widget_lyrics
    WidgetKind.Artwork -> R.layout.widget_artwork
    WidgetKind.Playlist -> R.layout.widget_playlist
    WidgetKind.Minimal -> R.layout.widget_minimal
    WidgetKind.Visualizer -> R.layout.widget_visualizer
    // Lyrics-only picks its layout from config; Focus is the default.
    WidgetKind.LyricsOnly -> R.layout.widget_lyrics_only_focus
}

/** Current ICE theme as plain ARGB ints for widget rendering. */
fun widgetThemeColors(context: Context): WidgetThemeColors {
    val systemDark =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    val accentOverride = IcePrefs.accentColor(context)
        .takeIf { it != 0L }
        ?.let { androidx.compose.ui.graphics.Color(it) }
    val tokens = resolveTokens(
        IceThemeId.fromId(IcePrefs.themeId(context)),
        systemDark,
        accentOverride,
        IcePrefs.glassIntensity(context),
        IcePrefs.cornerScale(context),
        bwVariant = BlackWhiteVariant.fromId(IcePrefs.bwVariant(context)),
        colorMode = IcePrefs.colorMode(context)
            .takeIf { it.isNotBlank() }?.let { ColorRenderMode.fromId(it) },
        customPalette = IcePrefs.customPalettes(context)
            .firstOrNull { it.id == IcePrefs.appliedPaletteId(context) }
    )
    return WidgetThemeColors(
        background = tokens.background.toArgb(),
        surface = tokens.surface.toArgb(),
        surfaceVariant = tokens.surfaceVariant.toArgb(),
        textPrimary = tokens.textPrimary.toArgb(),
        textSecondary = tokens.textSecondary.toArgb(),
        // Dynamic album accent (v2.7) where widget rendering supports it;
        // BLACK & WHITE stays strictly grayscale, crystal lyrics unaffected.
        accent = run {
            val dynamic = IcePrefs.sliderStudioState(context).dynamic
            val published = IcePrefs.dynamicAccentArgb(context)
            if (!tokens.monochrome && published != 0 &&
                (dynamic.enabled || dynamic.manualAccentArgb != 0)
            ) published else tokens.accent.toArgb()
        },
        onAccent = tokens.onAccent.toArgb(),
        glassTint = tokens.glassTint.toArgb(),
        isDark = tokens.isDark,
        monochrome = tokens.monochrome
    )
}

// ---------------------------------------------------------------------------
// Providers
// ---------------------------------------------------------------------------

abstract class IceWidgetProviderBase(private val kind: WidgetKind) : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        IceWidgetUpdater.invalidatePlacedCache()
        for (id in appWidgetIds) {
            appWidgetManager.updateAppWidget(id, IceWidgetUpdater.render(context, kind, id))
        }
        // Artwork / lyrics / playlist data may need an async refresh after
        // a restart; the render above already shows the persisted snapshot.
        IceWidgetUpdater.refreshAsyncData(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        for (id in appWidgetIds) IcePrefs.removeWidgetConfig(context, id)
        IceWidgetUpdater.noteWidgetsDeleted(appWidgetIds)
        IceWidgetUpdater.invalidatePlacedCache()
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle
    ) {
        appWidgetManager.updateAppWidget(
            appWidgetId, IceWidgetUpdater.render(context, kind, appWidgetId)
        )
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (WidgetActionHandler.isWidgetAction(intent.action)) {
            val pending = goAsync()
            WidgetActionHandler.handle(context, intent) { pending.finish() }
        } else {
            super.onReceive(context, intent)
        }
    }
}

/** Medium player — the original ICE widget provider, kept compatible. */
class IceWidgetProvider : IceWidgetProviderBase(WidgetKind.Medium)
class IceCompactWidgetProvider : IceWidgetProviderBase(WidgetKind.Compact)
class IceLargeWidgetProvider : IceWidgetProviderBase(WidgetKind.Large)
class IceLyricsWidgetProvider : IceWidgetProviderBase(WidgetKind.Lyrics)
class IceArtworkWidgetProvider : IceWidgetProviderBase(WidgetKind.Artwork)
class IcePlaylistWidgetProvider : IceWidgetProviderBase(WidgetKind.Playlist)
class IceMinimalWidgetProvider : IceWidgetProviderBase(WidgetKind.Minimal)
class IceVisualizerWidgetProvider : IceWidgetProviderBase(WidgetKind.Visualizer)
/** Lyrics only: current line plus optional surrounding lines, nothing else. */
class IceLyricsOnlyWidgetProvider : IceWidgetProviderBase(WidgetKind.LyricsOnly)

// ---------------------------------------------------------------------------
// Action handling (works with the app process dead: the media controller
// binds to / starts the playback service, which then goes foreground when
// playback starts, exactly like the original widget).
// ---------------------------------------------------------------------------

object WidgetActionHandler {
    private val actions = setOf(
        WidgetActions.PLAY_PAUSE, WidgetActions.NEXT, WidgetActions.PREVIOUS,
        WidgetActions.FAVORITE, WidgetActions.SHUFFLE, WidgetActions.REPEAT,
        WidgetActions.PLAY_PLAYLIST
    )

    fun isWidgetAction(action: String?): Boolean = action in actions

    fun handle(context: Context, intent: Intent, done: () -> Unit) {
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (intent.action) {
                    WidgetActions.FAVORITE -> toggleFavorite(appContext)
                    WidgetActions.PLAY_PLAYLIST -> playPlaylist(
                        appContext,
                        intent.getLongExtra(WidgetActions.EXTRA_PLAYLIST_ID, 0L),
                        intent.getBooleanExtra(WidgetActions.EXTRA_SHUFFLE, false)
                    )
                    else -> transport(appContext, intent.action)
                }
            } catch (_: Exception) {
                // Widget taps must never crash the launcher callback.
            } finally {
                IceWidgetUpdater.update(appContext)
                done()
            }
        }
    }

    private suspend fun withController(
        context: Context,
        block: (MediaController) -> Unit
    ) {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val controller = withContext(Dispatchers.IO) {
            MediaController.Builder(context, token).buildAsync().get()
        }
        try {
            withContext(Dispatchers.Main) { block(controller) }
        } finally {
            controller.release()
        }
    }

    private suspend fun transport(context: Context, action: String?) {
        withController(context) { controller ->
            when (action) {
                WidgetActions.NEXT ->
                    if (controller.mediaItemCount > 0) controller.seekToNextMediaItem()
                WidgetActions.PREVIOUS ->
                    if (controller.mediaItemCount > 0) controller.seekToPreviousMediaItem()
                WidgetActions.SHUFFLE -> {
                    controller.shuffleModeEnabled = !controller.shuffleModeEnabled
                    IceWidgetUpdater.noteShuffleRepeat(
                        context, controller.shuffleModeEnabled, controller.repeatMode
                    )
                }
                WidgetActions.REPEAT -> {
                    controller.repeatMode = when (controller.repeatMode) {
                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    }
                    IceWidgetUpdater.noteShuffleRepeat(
                        context, controller.shuffleModeEnabled, controller.repeatMode
                    )
                }
                else -> {
                    if (controller.isPlaying) {
                        controller.pause()
                    } else if (controller.mediaItemCount > 0) {
                        controller.play()
                    } else {
                        restoreQueueAndPlay(context, controller)
                    }
                }
            }
        }
    }

    private fun restoreQueueAndPlay(context: Context, controller: MediaController) {
        val songs = MusicRepository.scan(context)
        if (songs.isEmpty()) return
        val byId = songs.associateBy { it.id }
        val savedIds = IcePrefs.queueIds(context)
        val queue = savedIds.mapNotNull { byId[it] }.ifEmpty { songs }
        val index = if (savedIds.isEmpty()) 0 else QueueCore.restoreIndex(
            savedIds, IcePrefs.queueIndex(context), byId.keys
        ).coerceIn(0, queue.lastIndex)
        controller.setMediaItems(queue.map { it.toMediaItem(ArtworkEngine.notificationArtworkUri(context, it)) }, index, 0L)
        controller.prepare()
        controller.play()
    }

    private suspend fun toggleFavorite(context: Context) {
        val songId = IceWidgetUpdater.currentSnapshot(context).songId
        if (songId < 0) return
        val dao = IceDatabase.get(context).dao()
        val isFavorite = songId in dao.favoriteIds().toSet()
        if (isFavorite) dao.removeFavorite(songId) else dao.addFavorite(FavoriteEntity(songId))
        IceWidgetUpdater.noteFavorite(context, !isFavorite)
    }

    private suspend fun playPlaylist(context: Context, playlistId: Long, shuffle: Boolean) {
        if (playlistId == 0L) return
        val songs = MusicRepository.scan(context)
        if (songs.isEmpty()) return
        val dao = IceDatabase.get(context).dao()
        val overrides = try { dao.metadataOverrides() } catch (_: Exception) { emptyList() }
        val library = MusicRepository.applyOverrides(songs, overrides)
        val byId = library.associateBy { it.id }
        val queue: List<Song> = if (playlistId < 0) {
            val favoriteIds = dao.favoriteIds().toSet()
            library.filter { it.id in favoriteIds }
        } else {
            dao.playlistSongs()
                .filter { it.playlistId == playlistId }
                .sortedBy { it.position }
                .mapNotNull { byId[it.songId] }
        }
        if (queue.isEmpty()) return
        withController(context) { controller ->
            controller.shuffleModeEnabled = shuffle
            controller.setMediaItems(queue.map { it.toMediaItem(ArtworkEngine.notificationArtworkUri(context, it)) }, 0, 0L)
            controller.prepare()
            controller.play()
        }
    }
}

// ---------------------------------------------------------------------------
// Updater + renderer
// ---------------------------------------------------------------------------

private data class PlaylistWidgetData(
    val name: String,
    val count: Int,
    val exists: Boolean,
    val collage: Bitmap?
)

object IceWidgetUpdater {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var liveSnapshot: WidgetSnapshot? = null
    @Volatile private var artwork: Bitmap? = null
    @Volatile private var artworkSongId: Long = Long.MIN_VALUE
    @Volatile private var artworkColor: Int = 0
    @Volatile private var lyricsLines: List<LyricLine> = emptyList()
    @Volatile private var lyricsOffsetMs: Long = 0L
    @Volatile private var lyricsSongId: Long = Long.MIN_VALUE
    @Volatile private var lyricsLoadedAt: Long = 0L
    @Volatile private var playlistData: Map<Long, PlaylistWidgetData> = emptyMap()

    @Volatile private var placedCache: Map<WidgetKind, IntArray> = emptyMap()
    @Volatile private var placedCacheAt: Long = 0L

    // Ticker change gates.
    @Volatile private var lastSecond: Long = -1L
    @Volatile private var lastProgressBucket: Int = -1
    @Volatile private var lastLyricIndex: Int = Int.MIN_VALUE
    @Volatile private var lastWaveBucket: Int = -1

    /**
     * Liquid Crystal reflection phase (0..2). Advances only on lyric-line
     * or song changes — never on a timer — and each phase is a cached
     * texture, so the subtle movement costs no continuous rendering.
     */
    @Volatile private var crystalPhase: Int = 0

    private val backgroundCache = mutableMapOf<String, Bitmap>()
    private val buttonCache = mutableMapOf<String, Bitmap>()

    // Audit (v2.10): full-update dedupe. The last rendered state key per
    // widget instance; update() skips instances whose visible state is
    // unchanged, so bursts (track change + artwork + lyrics loads, theme
    // re-apply, pause/resume for lyrics-only) don't re-push identical
    // RemoteViews. Version counters bump when async data lands so a
    // same-looking key never hides fresh artwork/lyrics/collage content.
    private val lastRenderKeys = mutableMapOf<String, String>()
    @Volatile private var artworkVersion: Int = 0
    @Volatile private var lyricsVersion: Int = 0
    @Volatile private var playlistVersion: Int = 0

    // Lyrics-only dedupe + persisted-snapshot write gate.
    private val lastLyricsOnlyKeys = mutableMapOf<Int, String>()
    @Volatile private var lastPersistedLyricsOnlyKey: String = ""

    // Async load guards: a slow load for a skipped track must not
    // overwrite the current track's artwork/lyrics, and playlist data
    // loads must not pile up (render() can request one per instance).
    @Volatile private var artworkRequestSongId: Long = Long.MIN_VALUE
    @Volatile private var lyricsRequestSongId: Long = Long.MIN_VALUE
    @Volatile private var playlistLoadInFlight: Boolean = false
    @Volatile private var playlistLoadPending: Boolean = false

    // Processed-bitmap caches (audit): artwork rounding/desaturation,
    // scrim, empty artwork and the playing indicator were re-rendered on
    // every widget push.
    private val processedArtworkCache = mutableMapOf<String, Bitmap>()
    @Volatile private var cachedScrim: Bitmap? = null
    @Volatile private var cachedTransparentArtwork: Bitmap? = null
    private val indicatorCache = mutableMapOf<Int, Bitmap>()

    fun invalidatePlacedCache() {
        placedCacheAt = 0L
    }

    fun noteWidgetsDeleted(appWidgetIds: IntArray) {
        synchronized(lastRenderKeys) {
            lastRenderKeys.keys.removeAll { key ->
                appWidgetIds.any { key.endsWith("/$it") }
            }
        }
        synchronized(lastLyricsOnlyKeys) {
            for (id in appWidgetIds) lastLyricsOnlyKeys.remove(id)
        }
    }

    fun placedIds(context: Context, kind: WidgetKind): IntArray {
        val now = System.currentTimeMillis()
        if (now - placedCacheAt > 10_000L) {
            val manager = AppWidgetManager.getInstance(context)
            placedCache = WidgetKind.entries.associateWith { k ->
                try {
                    manager.getAppWidgetIds(ComponentName(context, widgetProviderClass(k)))
                } catch (_: Exception) {
                    IntArray(0)
                }
            }
            placedCacheAt = now
        }
        return placedCache[kind] ?: IntArray(0)
    }

    fun hasAnyWidgets(context: Context): Boolean =
        WidgetKind.entries.any { placedIds(context, it).isNotEmpty() }

    fun currentSnapshot(context: Context): WidgetSnapshot =
        liveSnapshot ?: IcePrefs.widgetSnapshot(context)

    /**
     * Snapshot for rendering. A persisted snapshot (no live playback in
     * this process — e.g. after a reboot) must not claim to be playing:
     * the service publishes a live snapshot as soon as it runs.
     */
    private fun displaySnapshot(context: Context): WidgetSnapshot =
        liveSnapshot ?: IcePrefs.widgetSnapshot(context).copy(playing = false)

    /** Effective config: lyrics-only widgets fall back to their own
     *  Settings defaults, everything else to the general defaults. */
    private fun configFor(context: Context, kind: WidgetKind, appWidgetId: Int): WidgetConfig =
        if (kind == WidgetKind.LyricsOnly) {
            IcePrefs.lyricsOnlyWidgetConfig(context, appWidgetId)
        } else {
            IcePrefs.widgetConfig(context, appWidgetId)
        }

    /**
     * Full refresh of every placed widget. Instances whose visible state
     * is unchanged since the last render are skipped (see
     * [lastRenderKeys]); pass [force] only where the launcher itself
     * asked for a fresh RemoteViews.
     */
    fun update(context: Context, force: Boolean = false) {
        val appContext = context.applicationContext
        if (!hasAnyWidgets(appContext)) return
        val manager = AppWidgetManager.getInstance(appContext)
        for (kind in WidgetKind.entries) {
            for (id in placedIds(appContext, kind)) {
                try {
                    if (!force && renderKey(appContext, kind, id) ==
                        synchronized(lastRenderKeys) { lastRenderKeys["$kind/$id"] }
                    ) {
                        continue
                    }
                    manager.updateAppWidget(id, render(appContext, kind, id))
                } catch (_: Exception) {}
            }
        }
    }

    /**
     * Everything that can change what a widget shows, as one comparable
     * string: config, theme, snapshot (progress as bucket/second, not
     * raw position), async-data versions and the lyric state.
     */
    private fun renderKey(context: Context, kind: WidgetKind, appWidgetId: Int): String {
        val config = configFor(context, kind, appWidgetId)
        val theme = widgetThemeColors(context)
        val snapshot = displaySnapshot(context)
        val (widthDp, heightDp) = widgetSizeDp(context, kind, appWidgetId)
        return buildString {
            append(kind.id).append('|').append(config.serialize())
            append('|').append(theme.background).append(',').append(theme.surface)
                .append(',').append(theme.surfaceVariant).append(',')
                .append(theme.textPrimary).append(',').append(theme.textSecondary)
                .append(',').append(theme.accent).append(',').append(theme.onAccent)
                .append(',').append(theme.glassTint).append(',').append(theme.isDark)
                .append(',').append(theme.monochrome)
            append('|').append(widthDp).append('x').append(heightDp)
            append('|').append(snapshot.songId).append(',').append(snapshot.title)
                .append(',').append(snapshot.artist).append(',').append(snapshot.album)
                .append(',').append(snapshot.favorite).append(',')
                .append(snapshot.shuffle).append(',').append(snapshot.repeatMode)
                .append(',').append(snapshot.durationMs)
            // Play state is invisible on lyrics-only and playlist widgets.
            if (kind != WidgetKind.LyricsOnly && kind != WidgetKind.Playlist) {
                append(',').append(snapshot.playing)
            }
            when (kind) {
                WidgetKind.Medium, WidgetKind.Artwork, WidgetKind.Lyrics ->
                    append("|p=").append(
                        progressBucket(snapshot.positionMs, snapshot.durationMs)
                    )
                WidgetKind.Large, WidgetKind.Visualizer ->
                    append("|p=").append(
                        progressBucket(snapshot.positionMs, snapshot.durationMs)
                    ).append(",s=").append(snapshot.positionMs / 1000L)
                else -> Unit
            }
            if (kind != WidgetKind.LyricsOnly) {
                append("|art=").append(artworkSongId).append(',')
                    .append(artwork != null).append(',').append(artworkColor)
                    .append(',').append(artworkVersion)
            }
            if (kind == WidgetKind.Lyrics || kind == WidgetKind.LyricsOnly) {
                append("|lyr=").append(lyricsSongId).append(',')
                    .append(lyricsVersion).append(',')
                    .append(IcePrefs.lyricStyle(context).serialize()).append(',')
                    .append(
                        lyricsWindow(lyricsLines, snapshot.positionMs, lyricsOffsetMs).index
                    )
                if (kind == WidgetKind.Lyrics) append(',').append(crystalPhase)
            }
            if (kind == WidgetKind.Playlist) {
                val data = playlistData[config.playlistId]
                append("|pl=").append(playlistVersion).append(',')
                    .append(data?.name).append(',').append(data?.count)
                    .append(',').append(data?.exists).append(',')
                    .append(data?.collage != null)
            }
        }
    }

    /**
     * Called by the playback service on track / play-state / shuffle /
     * repeat changes. Persists the snapshot, kicks off artwork + lyrics
     * loading for a new track, and refreshes all widgets.
     */
    fun onPlaybackChanged(context: Context, snapshot: WidgetSnapshot, song: Song?) {
        val appContext = context.applicationContext
        val previousSongId = liveSnapshot?.songId
        liveSnapshot = snapshot
        IcePrefs.saveWidgetSnapshot(appContext, snapshot)
        IcePrefs.setNowPlaying(appContext, snapshot.title, snapshot.artist, snapshot.playing)
        lastSecond = -1L
        lastProgressBucket = -1
        lastLyricIndex = Int.MIN_VALUE
        lastWaveBucket = -1
        if (!hasAnyWidgets(appContext)) return
        if (snapshot.songId != previousSongId) {
            crystalPhase = (crystalPhase + 1) % 3
        }
        if (snapshot.songId != previousSongId || artworkSongId != snapshot.songId) {
            loadArtworkAsync(appContext, snapshot, song)
        }
        if (snapshot.songId != lyricsSongId) {
            loadLyricsAsync(appContext, snapshot, song)
        }
        update(appContext)
    }

    fun noteFavorite(context: Context, favorite: Boolean) {
        val current = currentSnapshot(context).copy(favorite = favorite)
        liveSnapshot = current
        IcePrefs.saveWidgetSnapshot(context, current)
    }

    fun noteShuffleRepeat(context: Context, shuffle: Boolean, repeatMode: Int) {
        val current = currentSnapshot(context).copy(shuffle = shuffle, repeatMode = repeatMode)
        liveSnapshot = current
        IcePrefs.saveWidgetSnapshot(context, current)
    }

    /**
     * Throttled progress tick from the playback service (called ~4x/sec).
     * Partial-updates only the widgets whose visible value changed:
     * timestamps once per second, progress/waveform per bucket, lyrics
     * when the active line changes. No-op when nothing relevant is placed.
     */
    fun onPositionTick(context: Context, positionMs: Long, durationMs: Long, playing: Boolean) {
        // Runs while paused too (audit): a seek while paused must move
        // progress/lyrics. Every push below is gated on a visible change,
        // so a paused widget at a fixed position costs nothing.
        val appContext = context.applicationContext
        val snapshot = liveSnapshot ?: return
        if (snapshot.durationMs != durationMs || snapshot.positionMs != positionMs ||
            snapshot.playing != playing
        ) {
            liveSnapshot = snapshot.copy(
                positionMs = positionMs,
                durationMs = if (durationMs > 0) durationMs else snapshot.durationMs,
                playing = playing
            )
        }
        val second = positionMs / 1000L
        val bucket = progressBucket(positionMs, durationMs)
        val secondChanged = second != lastSecond
        val bucketChanged = bucket != lastProgressBucket
        val waveBucket = progressBucket(positionMs, durationMs, buckets = 48)
        val waveChanged = waveBucket != lastWaveBucket

        val lyricsIds = placedIds(appContext, WidgetKind.Lyrics)
        val lyricsOnlyIds = placedIds(appContext, WidgetKind.LyricsOnly)
        var lyricChanged = false
        if (lyricsIds.isNotEmpty() || lyricsOnlyIds.isNotEmpty()) {
            val index = lyricsWindow(lyricsLines, positionMs, lyricsOffsetMs).index
            lyricChanged = index != lastLyricIndex
            if (lyricChanged) {
                lastLyricIndex = index
                crystalPhase = (crystalPhase + 1) % 3
            }
            // Lyrics may have been discovered after the track started.
            if (lyricsLines.isEmpty() &&
                System.currentTimeMillis() - lyricsLoadedAt > 20_000L
            ) {
                lyricsLoadedAt = System.currentTimeMillis()
                loadLyricsAsync(appContext, currentSnapshot(appContext), null)
            }
        }
        if (!secondChanged && !bucketChanged && !lyricChanged && !waveChanged) return
        lastSecond = second
        lastProgressBucket = bucket
        lastWaveBucket = waveBucket

        val manager = AppWidgetManager.getInstance(appContext)
        fun partial(
            kind: WidgetKind,
            build: (Int, WidgetConfig, WidgetPalette) -> RemoteViews
        ) {
            for (id in placedIds(appContext, kind)) {
                try {
                    val config = configFor(appContext, kind, id)
                    val palette = deriveWidgetPalette(
                        widgetThemeColors(appContext), config, artworkColor
                    )
                    manager.partiallyUpdateAppWidget(id, build(id, config, palette))
                } catch (_: Exception) {}
            }
        }
        if (bucketChanged) {
            for (kind in listOf(WidgetKind.Medium, WidgetKind.Artwork)) {
                partial(kind) { _, _, palette ->
                    RemoteViews(appContext.packageName, widgetLayoutRes(kind)).apply {
                        setImageViewBitmap(
                            R.id.w_progress,
                            progressBitmap(palette, positionMs, durationMs)
                        )
                    }
                }
            }
            partial(WidgetKind.Large) { _, _, palette ->
                RemoteViews(appContext.packageName, R.layout.widget_large).apply {
                    setImageViewBitmap(
                        R.id.w_progress, progressBitmap(palette, positionMs, durationMs)
                    )
                }
            }
        }
        if (secondChanged) {
            // Timestamp text only; no bitmap re-render per second.
            for (kind in listOf(WidgetKind.Large, WidgetKind.Visualizer)) {
                partial(kind) { _, _, _ ->
                    RemoteViews(appContext.packageName, widgetLayoutRes(kind)).apply {
                        setTextViewText(R.id.w_elapsed, formatWidgetTime(positionMs))
                        setTextViewText(R.id.w_total, formatWidgetTime(durationMs))
                    }
                }
            }
        }
        if (waveChanged) {
            partial(WidgetKind.Visualizer) { _, _, palette ->
                RemoteViews(appContext.packageName, R.layout.widget_visualizer).apply {
                    setImageViewBitmap(
                        R.id.w_wave,
                        waveformBitmap(appContext, palette, currentSnapshot(appContext), positionMs, durationMs)
                    )
                }
            }
        }
        if (bucketChanged || secondChanged) {
            // Crystal lyrics progress (medium/large layouts only).
            partial(WidgetKind.Lyrics) { id, config, _ ->
                val (wDp, hDp) = widgetSizeDp(appContext, WidgetKind.Lyrics, id)
                val size = lyricsWidgetSize(wDp, hDp)
                RemoteViews(appContext.packageName, lyricsLayoutRes(size)).apply {
                    if (size != LyricsWidgetSize.Compact && config.showProgress) {
                        if (bucketChanged) {
                            val crystal = deriveCrystalPalette(
                                config, artworkColor,
                                widgetThemeColors(appContext).monochrome
                            )
                            setImageViewBitmap(
                                R.id.w_progress,
                                progressBitmap(
                                    withAlpha(crystal.textPrimary, 64), crystal.accent,
                                    positionMs, durationMs
                                )
                            )
                        }
                        if (secondChanged && size == LyricsWidgetSize.Large) {
                            setTextViewText(R.id.w_elapsed, formatWidgetTime(positionMs))
                            setTextViewText(R.id.w_total, formatWidgetTime(durationMs))
                        }
                    }
                }
            }
        }
        if (lyricChanged) {
            partial(WidgetKind.Lyrics) { id, config, _ ->
                val (wDp, hDp) = widgetSizeDp(appContext, WidgetKind.Lyrics, id)
                val size = lyricsWidgetSize(wDp, hDp)
                val theme = widgetThemeColors(appContext)
                val crystal = deriveCrystalPalette(config, artworkColor, theme.monochrome)
                RemoteViews(appContext.packageName, lyricsLayoutRes(size)).apply {
                    // Advance the liquid reflection through cached phases
                    // (skipped when the user reduced animations). The
                    // texture itself is never regenerated per line.
                    if (!config.crystalReduceAnimations) {
                        setImageViewBitmap(
                            R.id.w_bg,
                            crystalBackgroundBitmap(appContext, config, crystal, theme, wDp, hDp)
                        )
                    }
                    applyLyricsText(
                        appContext, this, config, crystal, currentSnapshot(appContext), size
                    )
                }
            }
            // Lyrics-only: push the new line(s), deduped per instance so
            // pause/resume/seek within one line never re-pushes.
            for (id in lyricsOnlyIds) {
                try {
                    val config = configFor(appContext, WidgetKind.LyricsOnly, id)
                    val selection = lyricsOnlySelection(
                        lyricsLines, positionMs, lyricsOffsetMs, config
                    )
                    val key = lyricsOnlyStateKey(snapshot.songId, selection, config)
                    val duplicate = synchronized(lastLyricsOnlyKeys) {
                        if (lastLyricsOnlyKeys[id] == key) true
                        else {
                            lastLyricsOnlyKeys[id] = key
                            false
                        }
                    }
                    if (!duplicate) {
                        manager.partiallyUpdateAppWidget(
                            id,
                            renderLyricsOnly(
                                appContext, config, widgetThemeColors(appContext),
                                displaySnapshot(appContext), id
                            )
                        )
                    }
                } catch (_: Exception) {}
            }
        }
    }

    /**
     * Global default artwork changed/removed (v2.8): force artwork and
     * playlist collages to re-resolve through the centralized priority
     * system even though the current song did not change.
     */
    fun invalidateArtwork(context: Context) {
        val appContext = context.applicationContext
        artworkSongId = Long.MIN_VALUE
        artwork = null
        artworkColor = 0
        if (!hasAnyWidgets(appContext)) return
        refreshAsyncData(appContext)
        update(appContext)
    }

    /** Async artwork/lyrics/playlist refresh after placement or restart. */
    fun refreshAsyncData(context: Context) {
        val appContext = context.applicationContext
        val snapshot = currentSnapshot(appContext)
        if (artworkSongId != snapshot.songId) loadArtworkAsync(appContext, snapshot, null)
        if (lyricsSongId != snapshot.songId) loadLyricsAsync(appContext, snapshot, null)
        if (placedIds(appContext, WidgetKind.Playlist).isNotEmpty()) {
            loadPlaylistDataAsync(appContext)
        }
    }

    private fun loadArtworkAsync(context: Context, snapshot: WidgetSnapshot, song: Song?) {
        val songId = snapshot.songId
        artworkRequestSongId = songId
        scope.launch {
            val bitmap: Bitmap? = try {
                when {
                    song != null -> ArtworkEngine.load(context, song, 384)
                    songId >= 0 -> {
                        val found = MusicRepository.scan(context)
                            .firstOrNull { it.id == songId }
                        if (found != null) ArtworkEngine.load(context, found, 384)
                        else snapshot.artworkUri?.let { decodeArtworkUri(context, it, 384) }
                    }
                    else -> snapshot.artworkUri?.let { decodeArtworkUri(context, it, 384) }
                }
            } catch (_: Exception) {
                null
            }
            // A newer track superseded this load while it was decoding.
            if (artworkRequestSongId != songId) return@launch
            artwork = bitmap
            artworkSongId = songId
            artworkColor = bitmap?.let { dominantColor(it) } ?: 0
            artworkVersion++
            withContext(Dispatchers.Main) { update(context) }
        }
    }

    private fun loadLyricsAsync(context: Context, snapshot: WidgetSnapshot, song: Song?) {
        val songId = snapshot.songId
        lyricsRequestSongId = songId
        lyricsSongId = songId
        lyricsLoadedAt = System.currentTimeMillis()
        if (songId < 0) {
            lyricsLines = emptyList()
            lyricsOffsetMs = 0L
            return
        }
        scope.launch {
            var lines: List<LyricLine> = emptyList()
            var offset = IcePrefs.lyricsGlobalOffsetMs(context)
            try {
                val entity = LyricsRepository.cached(context, songId)
                if (entity != null && entity.text.isNotBlank()) {
                    lines = parseLyrics(entity.text)
                    offset += entity.offsetMs
                }
                if (lines.none { it.timeMs != null }) {
                    val query = song?.let { LyricsQuery.from(it) } ?: LyricsQuery(
                        songId = songId,
                        title = snapshot.title,
                        artist = snapshot.artist,
                        album = snapshot.album,
                        durationMs = snapshot.durationMs,
                        path = snapshot.path
                    )
                    val local = LocalLyricsProvider().findExact(query)
                    val text = local?.syncedLyrics ?: local?.plainLyrics
                    if (!text.isNullOrBlank()) lines = parseLyrics(text)
                }
            } catch (_: Exception) {}
            if (lyricsRequestSongId != songId) return@launch
            // Only keep timed lines; plain lyrics cannot be synchronized
            // and the widget must not simulate sync.
            lyricsLines = lines.filter { it.timeMs != null }
            lyricsOffsetMs = offset
            lyricsVersion++
            lastLyricIndex = Int.MIN_VALUE
            withContext(Dispatchers.Main) { update(context) }
        }
    }

    fun loadPlaylistDataAsync(context: Context) {
        val appContext = context.applicationContext
        // Coalesce bursts (every playlist instance render can request a
        // load); a request during a load schedules exactly one rerun so
        // changes made mid-load are not lost.
        synchronized(this) {
            if (playlistLoadInFlight) {
                playlistLoadPending = true
                return
            }
            playlistLoadInFlight = true
        }
        scope.launch {
            try {
                val dao = IceDatabase.get(appContext).dao()
                val playlists = dao.playlists()
                val playlistSongs = dao.playlistSongs()
                val favoriteIds = dao.favoriteIds().toSet()
                val songs = MusicRepository.scan(appContext)
                val byId = songs.associateBy { it.id }
                val mono = widgetThemeColors(appContext).monochrome
                val result = mutableMapOf<Long, PlaylistWidgetData>()
                suspend fun buildData(
                    name: String,
                    members: List<Song>
                ): PlaylistWidgetData {
                    val collageIds = collageSongIds(
                        members.map { it.id to it.album }
                    )
                    val covers = collageIds.mapNotNull { id ->
                        byId[id]?.let { ArtworkEngine.load(appContext, it, 192) }
                    }
                    return PlaylistWidgetData(
                        name = name,
                        count = members.size,
                        exists = true,
                        collage = collageBitmap(covers, mono)
                    )
                }
                result[-1L] = buildData(
                    "Favorites", songs.filter { it.id in favoriteIds }
                )
                for (playlist in playlists) {
                    val members = playlistSongs
                        .filter { it.playlistId == playlist.id }
                        .sortedBy { it.position }
                        .mapNotNull { byId[it.songId] }
                    result[playlist.id] = buildData(playlist.name, members)
                }
                playlistData = result
                playlistVersion++
                withContext(Dispatchers.Main) { update(appContext) }
            } catch (_: Exception) {
            } finally {
                val rerun = synchronized(IceWidgetUpdater) {
                    playlistLoadInFlight = false
                    val pending = playlistLoadPending
                    playlistLoadPending = false
                    pending
                }
                if (rerun) loadPlaylistDataAsync(appContext)
            }
        }
    }

    // ------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------

    fun render(context: Context, kind: WidgetKind, appWidgetId: Int): RemoteViews {
        val config = configFor(context, kind, appWidgetId)
        val theme = widgetThemeColors(context)
        val palette = deriveWidgetPalette(theme, config, artworkColor)
        val snapshot = displaySnapshot(context)
        val (widthDp, heightDp) = widgetSizeDp(context, kind, appWidgetId)
        // Record the state being pushed so update() can dedupe the next
        // identical refresh (including one right after onUpdate).
        synchronized(lastRenderKeys) {
            lastRenderKeys["$kind/$appWidgetId"] = renderKey(context, kind, appWidgetId)
        }
        if (kind == WidgetKind.LyricsOnly) {
            return renderLyricsOnly(context, config, theme, snapshot, appWidgetId)
        }
        if (kind == WidgetKind.Lyrics) {
            // Dedicated Liquid Crystal material + size-adaptive layout.
            val size = lyricsWidgetSize(widthDp, heightDp)
            val crystal = deriveCrystalPalette(config, artworkColor, theme.monochrome)
            val views = RemoteViews(context.packageName, lyricsLayoutRes(size))
            views.setImageViewBitmap(
                R.id.w_bg,
                crystalBackgroundBitmap(context, config, crystal, theme, widthDp, heightDp)
            )
            renderLyrics(
                context, views, config, crystal, theme, snapshot, size, appWidgetId
            )
            return views
        }
        val views = RemoteViews(context.packageName, widgetLayoutRes(kind))
        views.setImageViewBitmap(
            R.id.w_bg,
            backgroundBitmap(context, palette, config, widthDp, heightDp)
        )
        when (kind) {
            WidgetKind.Playlist -> renderPlaylist(context, views, config, palette, theme)
            else -> renderPlayer(context, views, kind, config, palette, theme, snapshot)
        }
        return views
    }

    private fun lyricsOnlyLayoutRes(config: WidgetConfig): Int =
        when (LyricsOnlyLayout.fromId(config.lyricsOnlyLayout)) {
            LyricsOnlyLayout.Minimal -> if (config.lyricsOnlyBold) {
                R.layout.widget_lyrics_only_minimal
            } else {
                R.layout.widget_lyrics_only_minimal_regular
            }
            LyricsOnlyLayout.Focus -> if (config.lyricsOnlyBold) {
                R.layout.widget_lyrics_only_focus
            } else {
                R.layout.widget_lyrics_only_focus_regular
            }
            LyricsOnlyLayout.Centered -> if (config.lyricsOnlyBold) {
                R.layout.widget_lyrics_only_centered
            } else {
                R.layout.widget_lyrics_only_centered_regular
            }
            LyricsOnlyLayout.Large -> if (config.lyricsOnlyBold) {
                R.layout.widget_lyrics_only_large
            } else {
                R.layout.widget_lyrics_only_large_regular
            }
        }

    private val lyricsOnlySlotIds = intArrayOf(
        R.id.w_lo_line_0, R.id.w_lo_line_1, R.id.w_lo_line_2,
        R.id.w_lo_line_3, R.id.w_lo_line_4
    )

    /**
     * Lyrics-only widget: lyric lines and nothing else — no title,
     * artist, artwork, controls, progress or branding. Tap opens the
     * in-app lyrics view via the existing deep link.
     */
    private fun renderLyricsOnly(
        context: Context,
        config: WidgetConfig,
        theme: WidgetThemeColors,
        snapshot: WidgetSnapshot,
        appWidgetId: Int
    ): RemoteViews {
        val (widthDp, heightDp) = widgetSizeDp(context, WidgetKind.LyricsOnly, appWidgetId)
        // Active line follows the lyric-style color (Spotify Green by
        // default) unless the widget config overrides it; B&W stays gray.
        val monoTheme = theme.monochrome ||
            IceThemeId.fromId(IcePrefs.themeId(context)) in
            setOf(IceThemeId.BlackWhite, IceThemeId.Monochrome, IceThemeId.PureBlack)
        val lyricActive = resolveActiveLyricArgb(
            IcePrefs.lyricStyle(context), theme.accent, monoTheme, theme.textPrimary
        )
        val colors = deriveLyricsOnlyColors(theme, config, lyricActive)
        val views = RemoteViews(context.packageName, lyricsOnlyLayoutRes(config))
        // Reuse the cached glass background renderer (no shadows).
        val bgPalette = WidgetPalette(
            backgroundTop = colors.backgroundTop,
            backgroundBottom = colors.backgroundBottom,
            borderTop = colors.borderTop,
            borderBottom = colors.borderBottom,
            textPrimary = colors.text,
            textSecondary = colors.previous,
            accent = colors.active,
            onAccent = colors.text,
            buttonBackground = colors.backgroundBottom,
            buttonIcon = colors.text,
            progressTrack = colors.previous,
            progressFill = colors.active
        )
        views.setImageViewBitmap(
            R.id.w_bg,
            backgroundBitmap(
                context, bgPalette,
                config.copy(cornerRadiusDp = config.lyricsOnlyCornerRadiusDp),
                widthDp, heightDp
            )
        )

        val selection = lyricsOnlySelection(
            lyricsLines, snapshot.positionMs, lyricsOffsetMs, config
        )
        val effective = when {
            selection.hasLyrics -> {
                persistLyricsOnlySnapshot(context, snapshot.songId, selection)
                selection
            }
            // After reboot/process death the persisted line shows at once;
            // refreshAsyncData replaces it with the real selection.
            snapshot.songId >= 0 -> {
                val persisted = IcePrefs.lyricsOnlySnapshot(context)
                if (persisted.songId == snapshot.songId) {
                    persisted.toSelection(config).takeIf { it.hasLyrics } ?: selection
                } else {
                    selection
                }
            }
            else -> selection
        }
        synchronized(lastLyricsOnlyKeys) {
            lastLyricsOnlyKeys[appWidgetId] =
                lyricsOnlyStateKey(snapshot.songId, effective, config)
        }

        val density = context.resources.displayMetrics.density
        val paddingPx = (config.lyricsOnlyPaddingDp.coerceIn(0, 40) * density).roundToInt()
        views.setViewPadding(R.id.w_lyrics_area, paddingPx, paddingPx, paddingPx, paddingPx)

        val gravity = when (lyricsOnlyAlignment(config)) {
            "start" -> Gravity.START or Gravity.CENTER_VERTICAL
            "end" -> Gravity.END or Gravity.CENTER_VERTICAL
            else -> Gravity.CENTER
        }
        val currentSp = lyricsOnlyCurrentFontSp(config)
        val sideSp = lyricsOnlySideFontSp(config)
        // RemoteViews cannot call the two-arg setLineSpacing; equivalent
        // breathing room comes from per-line vertical padding.
        val spacingPx = ((currentSp * (config.lyricsOnlyLineSpacing - 1f) / 2f)
            .coerceAtLeast(0f) * density).roundToInt()

        val byOffset = effective.lines.associateBy { it.offset }
        val before = (effective.slotCount - 1) / 2
        val after = effective.slotCount - 1 - before
        for (slot in lyricsOnlySlotIds.indices) {
            val offset = slot - 2
            val viewId = lyricsOnlySlotIds[slot]
            if (offset !in -before..after) {
                views.setViewVisibility(viewId, View.GONE)
                continue
            }
            val line = byOffset[offset]
            // Missing lines inside the window stay INVISIBLE so the
            // current line does not jump at track start/end.
            views.setViewVisibility(
                viewId, if (line != null) View.VISIBLE else View.INVISIBLE
            )
            views.setTextViewText(viewId, line?.text ?: "")
            views.setTextColor(
                viewId,
                when (line?.role) {
                    LyricsOnlyRole.Current -> colors.active
                    LyricsOnlyRole.Previous -> colors.previous
                    LyricsOnlyRole.Next -> colors.next
                    null -> colors.text
                }
            )
            views.setTextViewTextSize(
                viewId, TypedValue.COMPLEX_UNIT_SP,
                if (offset == 0) currentSp else sideSp
            )
            views.setInt(viewId, "setGravity", gravity)
            views.setViewPadding(viewId, 0, spacingPx, 0, spacingPx)
        }
        if (!effective.hasLyrics) {
            // Single honest fallback line in the current slot.
            val fallback = if (snapshot.songId >= 0) {
                "No synced lyrics for this song"
            } else {
                "Play a song to see lyrics"
            }
            views.setViewVisibility(R.id.w_lo_line_2, View.VISIBLE)
            views.setTextViewText(R.id.w_lo_line_2, fallback)
            views.setTextColor(R.id.w_lo_line_2, colors.text)
            views.setTextViewTextSize(
                R.id.w_lo_line_2, TypedValue.COMPLEX_UNIT_SP, sideSp.coerceAtLeast(14f)
            )
            views.setInt(R.id.w_lo_line_2, "setGravity", gravity)
        }

        val openLyrics = openIntent(context, WidgetActions.OPEN_LYRICS, 0L, 27)
        views.setOnClickPendingIntent(R.id.w_root, openLyrics)
        views.setOnClickPendingIntent(R.id.w_bg, openLyrics)
        views.setOnClickPendingIntent(R.id.w_lyrics_area, openLyrics)
        for (viewId in lyricsOnlySlotIds) {
            views.setOnClickPendingIntent(viewId, openLyrics)
        }
        return views
    }

    private fun persistLyricsOnlySnapshot(
        context: Context,
        songId: Long,
        selection: LyricsOnlySelection
    ) {
        if (songId < 0) return
        val snapshot = LyricsOnlySnapshot.fromSelection(songId, selection)
        val key = "$songId|${snapshot.index}|${snapshot.previous}|" +
            "${snapshot.current}|${snapshot.next}"
        if (key == lastPersistedLyricsOnlyKey) return
        lastPersistedLyricsOnlyKey = key
        IcePrefs.saveLyricsOnlySnapshot(context, snapshot)
    }

    private fun renderPlayer(
        context: Context,
        views: RemoteViews,
        kind: WidgetKind,
        config: WidgetConfig,
        palette: WidgetPalette,
        theme: WidgetThemeColors,
        snapshot: WidgetSnapshot
    ) {
        val textScale = config.textScale
        views.setTextViewText(R.id.w_title, snapshot.title)
        views.setTextViewText(R.id.w_artist, snapshot.artist)
        views.setTextColor(R.id.w_title, palette.textPrimary)
        views.setTextColor(R.id.w_artist, palette.textSecondary)
        val titleSp = when (kind) {
            WidgetKind.Large -> 18f
            WidgetKind.Minimal -> 14.5f
            WidgetKind.Compact, WidgetKind.Visualizer -> 15f
            else -> 16f
        }
        views.setTextViewTextSize(R.id.w_title, TypedValue.COMPLEX_UNIT_SP, titleSp * textScale)
        views.setTextViewTextSize(
            R.id.w_artist, TypedValue.COMPLEX_UNIT_SP, 13f * textScale
        )
        if (kind == WidgetKind.Large) {
            views.setTextViewText(R.id.w_album, snapshot.album)
            views.setTextColor(R.id.w_album, palette.textSecondary)
            views.setTextViewTextSize(
                R.id.w_album, TypedValue.COMPLEX_UNIT_SP, 12.5f * textScale
            )
            views.setTextColor(R.id.w_elapsed, palette.textSecondary)
            views.setTextColor(R.id.w_total, palette.textSecondary)
            views.setTextViewText(R.id.w_elapsed, formatWidgetTime(snapshot.positionMs))
            views.setTextViewText(R.id.w_total, formatWidgetTime(snapshot.durationMs))
        }
        if (kind == WidgetKind.Visualizer) {
            views.setTextColor(R.id.w_elapsed, palette.textSecondary)
            views.setTextColor(R.id.w_total, palette.textSecondary)
            views.setTextViewText(R.id.w_elapsed, formatWidgetTime(snapshot.positionMs))
            views.setTextViewText(R.id.w_total, formatWidgetTime(snapshot.durationMs))
            views.setImageViewBitmap(
                R.id.w_wave,
                waveformBitmap(context, palette, snapshot, snapshot.positionMs, snapshot.durationMs)
            )
        }

        // Artwork
        val artVisible = config.showArtwork
        views.setViewVisibility(R.id.w_art, if (artVisible) View.VISIBLE else View.GONE)
        if (artVisible) {
            views.setImageViewBitmap(
                R.id.w_art,
                artworkBitmap(palette, theme, snapshot, cornerDp = when (kind) {
                    // Full-bleed artwork must match the background corner
                    // radius or its square corners cover the rounded glass.
                    WidgetKind.Artwork -> config.cornerRadiusDp
                    WidgetKind.Minimal, WidgetKind.Visualizer -> 12
                    else -> 16
                })
            )
        }
        if (kind == WidgetKind.Artwork) {
            views.setImageViewBitmap(R.id.w_scrim, scrimBitmap())
            // Text sits on the scrim: always light, grayscale-safe.
            views.setTextColor(R.id.w_title, 0xFFFFFFFF.toInt())
            views.setTextColor(R.id.w_artist, 0xFFD8D8D8.toInt())
        }

        // Progress
        if (kind == WidgetKind.Medium || kind == WidgetKind.Large ||
            kind == WidgetKind.Artwork
        ) {
            views.setViewVisibility(
                R.id.w_progress, if (config.showProgress) View.VISIBLE else View.GONE
            )
            if (config.showProgress) {
                views.setImageViewBitmap(
                    R.id.w_progress,
                    progressBitmap(palette, snapshot.positionMs, snapshot.durationMs)
                )
            }
        }

        // Controls
        val controlsVisible = config.showControls
        if (kind == WidgetKind.Compact || kind == WidgetKind.Medium ||
            kind == WidgetKind.Large
        ) {
            views.setViewVisibility(
                R.id.w_controls, if (controlsVisible) View.VISIBLE else View.GONE
            )
        }
        views.setViewVisibility(R.id.w_play, if (controlsVisible) View.VISIBLE else View.GONE)
        views.setImageViewBitmap(
            R.id.w_play,
            buttonBitmap(
                context,
                if (snapshot.playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
                palette.onAccent, palette.accent, primary = true
            )
        )
        views.setOnClickPendingIntent(
            R.id.w_play, actionIntent(context, WidgetActions.PLAY_PAUSE, 11)
        )
        if (kind == WidgetKind.Compact || kind == WidgetKind.Medium ||
            kind == WidgetKind.Large
        ) {
            views.setImageViewBitmap(
                R.id.w_prev,
                buttonBitmap(
                    context, R.drawable.ic_widget_previous,
                    palette.buttonIcon, palette.buttonBackground
                )
            )
            views.setImageViewBitmap(
                R.id.w_next,
                buttonBitmap(
                    context, R.drawable.ic_widget_next,
                    palette.buttonIcon, palette.buttonBackground
                )
            )
            views.setOnClickPendingIntent(
                R.id.w_prev, actionIntent(context, WidgetActions.PREVIOUS, 12)
            )
            views.setOnClickPendingIntent(
                R.id.w_next, actionIntent(context, WidgetActions.NEXT, 13)
            )
        }
        if (kind == WidgetKind.Medium || kind == WidgetKind.Large) {
            views.setImageViewBitmap(
                R.id.w_fav,
                buttonBitmap(
                    context,
                    if (snapshot.favorite) R.drawable.ic_widget_favorite
                    else R.drawable.ic_widget_favorite_border,
                    if (snapshot.favorite) palette.accent else palette.buttonIcon,
                    palette.buttonBackground
                )
            )
            views.setOnClickPendingIntent(
                R.id.w_fav, actionIntent(context, WidgetActions.FAVORITE, 14)
            )
        }
        if (kind == WidgetKind.Large) {
            views.setImageViewBitmap(
                R.id.w_shuffle,
                buttonBitmap(
                    context, R.drawable.ic_widget_shuffle,
                    if (snapshot.shuffle) palette.accent else palette.buttonIcon,
                    palette.buttonBackground
                )
            )
            views.setImageViewBitmap(
                R.id.w_repeat,
                buttonBitmap(
                    context,
                    if (snapshot.repeatMode == Player.REPEAT_MODE_ONE)
                        R.drawable.ic_widget_repeat_one else R.drawable.ic_widget_repeat,
                    if (snapshot.repeatMode != Player.REPEAT_MODE_OFF) palette.accent
                    else palette.buttonIcon,
                    palette.buttonBackground
                )
            )
            views.setImageViewBitmap(
                R.id.w_lyrics_btn,
                buttonBitmap(
                    context, R.drawable.ic_widget_lyrics,
                    palette.buttonIcon, palette.buttonBackground
                )
            )
            views.setImageViewBitmap(
                R.id.w_queue_btn,
                buttonBitmap(
                    context, R.drawable.ic_widget_queue,
                    palette.buttonIcon, palette.buttonBackground
                )
            )
            views.setOnClickPendingIntent(
                R.id.w_shuffle, actionIntent(context, WidgetActions.SHUFFLE, 15)
            )
            views.setOnClickPendingIntent(
                R.id.w_repeat, actionIntent(context, WidgetActions.REPEAT, 16)
            )
            views.setOnClickPendingIntent(
                R.id.w_lyrics_btn,
                openIntent(context, WidgetActions.OPEN_LYRICS, 0L, 17)
            )
            views.setOnClickPendingIntent(
                R.id.w_queue_btn,
                openIntent(context, WidgetActions.OPEN_QUEUE, 0L, 18)
            )
        }
        val open = openIntent(context, WidgetActions.OPEN_NOW_PLAYING, 0L, 19)
        views.setOnClickPendingIntent(R.id.w_root, open)
        views.setOnClickPendingIntent(R.id.w_title, open)
        views.setOnClickPendingIntent(R.id.w_artist, open)
        views.setOnClickPendingIntent(R.id.w_art, open)
        views.setOnClickPendingIntent(R.id.w_bg, open)
    }

    private fun lyricsLayoutRes(size: LyricsWidgetSize): Int = when (size) {
        LyricsWidgetSize.Compact -> R.layout.widget_lyrics_compact
        LyricsWidgetSize.Medium -> R.layout.widget_lyrics
        LyricsWidgetSize.Large -> R.layout.widget_lyrics_large
    }

    /** Cached Liquid Crystal texture for the lyrics widget background. */
    private fun crystalBackgroundBitmap(
        context: Context,
        config: WidgetConfig,
        crystal: CrystalPalette,
        theme: WidgetThemeColors,
        widthDp: Int,
        heightDp: Int
    ): Bitmap {
        val density = context.resources.displayMetrics.density
        val snapshot = currentSnapshot(context)
        val art = if (config.lyricsArtworkBackground &&
            artworkSongId == snapshot.songId
        ) {
            artwork?.let { if (theme.monochrome) desaturate(it) else it }
        } else {
            null
        }
        return CrystalGlassRenderer.render(
            widthPx = (widthDp * density).roundToInt().coerceAtLeast(160),
            heightPx = (heightDp * density).roundToInt().coerceAtLeast(110),
            config = config,
            palette = crystal,
            phase = if (config.crystalReduceAnimations) 0 else crystalPhase,
            artwork = art,
            artworkKey = if (art != null) snapshot.songId else -1L,
            artworkColor = artworkColor,
            monochrome = theme.monochrome,
            cornerRadiusPx = config.cornerRadiusDp * density
        )
    }

    private fun renderLyrics(
        context: Context,
        views: RemoteViews,
        config: WidgetConfig,
        crystal: CrystalPalette,
        theme: WidgetThemeColors,
        snapshot: WidgetSnapshot,
        size: LyricsWidgetSize,
        appWidgetId: Int
    ) {
        val glassButton = withAlpha(0xFFFFFFFF.toInt(), 42)
        views.setTextViewText(R.id.w_title, snapshot.title)
        views.setTextViewText(R.id.w_artist, snapshot.artist)
        views.setTextColor(R.id.w_title, crystal.textPrimary)
        views.setTextColor(R.id.w_artist, crystal.textSecondary)
        val titleSp = when (size) {
            LyricsWidgetSize.Compact -> 13f
            LyricsWidgetSize.Medium -> 14f
            LyricsWidgetSize.Large -> 17f
        }
        views.setTextViewTextSize(
            R.id.w_title, TypedValue.COMPLEX_UNIT_SP, titleSp * config.textScale
        )
        views.setTextViewTextSize(
            R.id.w_artist, TypedValue.COMPLEX_UNIT_SP,
            (titleSp - 1.5f) * config.textScale
        )
        views.setOnClickPendingIntent(
            R.id.w_title, openIntent(context, WidgetActions.OPEN_NOW_PLAYING, 0L, 23)
        )
        views.setOnClickPendingIntent(
            R.id.w_artist, openIntent(context, WidgetActions.OPEN_NOW_PLAYING, 0L, 23)
        )

        if (size != LyricsWidgetSize.Compact) {
            views.setViewVisibility(
                R.id.w_art, if (config.showArtwork) View.VISIBLE else View.GONE
            )
            if (config.showArtwork) {
                // Crystal
                // artwork keeps its real colors except under B&W.
                val palette = deriveWidgetPalette(theme, config, artworkColor)
                views.setImageViewBitmap(
                    R.id.w_art,
                    artworkBitmap(
                        palette, theme, snapshot,
                        cornerDp = if (size == LyricsWidgetSize.Large) 14 else 10
                    )
                )
                views.setOnClickPendingIntent(
                    R.id.w_art,
                    openIntent(context, WidgetActions.OPEN_NOW_PLAYING, 0L, 23)
                )
            }
            // Subtle playing indicator dot.
            views.setImageViewBitmap(
                R.id.w_indicator,
                indicatorBitmap(
                    if (snapshot.playing) crystal.accent
                    else withAlpha(crystal.textSecondary, 120)
                )
            )
            views.setImageViewBitmap(
                R.id.w_options,
                buttonBitmap(
                    context, R.drawable.ic_widget_more,
                    crystal.textPrimary, glassButton
                )
            )
            views.setOnClickPendingIntent(
                R.id.w_options, widgetConfigIntent(context, appWidgetId)
            )
            views.setViewVisibility(
                R.id.w_progress,
                if (config.showProgress) View.VISIBLE else View.GONE
            )
            if (config.showProgress) {
                views.setImageViewBitmap(
                    R.id.w_progress,
                    progressBitmap(
                        withAlpha(crystal.textPrimary, 64), crystal.accent,
                        snapshot.positionMs, snapshot.durationMs
                    )
                )
            }
            views.setViewVisibility(
                R.id.w_controls,
                if (config.showControls) View.VISIBLE else View.GONE
            )
            views.setImageViewBitmap(
                R.id.w_prev,
                buttonBitmap(
                    context, R.drawable.ic_widget_previous,
                    crystal.textPrimary, glassButton
                )
            )
            views.setImageViewBitmap(
                R.id.w_next,
                buttonBitmap(
                    context, R.drawable.ic_widget_next,
                    crystal.textPrimary, glassButton
                )
            )
            views.setOnClickPendingIntent(
                R.id.w_prev, actionIntent(context, WidgetActions.PREVIOUS, 24)
            )
            views.setOnClickPendingIntent(
                R.id.w_next, actionIntent(context, WidgetActions.NEXT, 25)
            )
        }
        if (size == LyricsWidgetSize.Large) {
            views.setTextColor(R.id.w_elapsed, crystal.textSecondary)
            views.setTextColor(R.id.w_total, crystal.textSecondary)
            views.setTextViewText(R.id.w_elapsed, formatWidgetTime(snapshot.positionMs))
            views.setTextViewText(R.id.w_total, formatWidgetTime(snapshot.durationMs))
            views.setImageViewBitmap(
                R.id.w_fav,
                buttonBitmap(
                    context,
                    if (snapshot.favorite) R.drawable.ic_widget_favorite
                    else R.drawable.ic_widget_favorite_border,
                    if (snapshot.favorite) crystal.accent else crystal.textPrimary,
                    glassButton
                )
            )
            views.setOnClickPendingIntent(
                R.id.w_fav, actionIntent(context, WidgetActions.FAVORITE, 26)
            )
        }

        views.setViewVisibility(
            R.id.w_play, if (config.showControls) View.VISIBLE else View.GONE
        )
        views.setImageViewBitmap(
            R.id.w_play,
            buttonBitmap(
                context,
                if (snapshot.playing) R.drawable.ic_widget_pause
                else R.drawable.ic_widget_play,
                crystal.textPrimary,
                withAlpha(0xFFFFFFFF.toInt(), 74),
                primary = true
            )
        )
        views.setOnClickPendingIntent(
            R.id.w_play, actionIntent(context, WidgetActions.PLAY_PAUSE, 21)
        )
        applyLyricsText(context, views, config, crystal, snapshot, size)
        val openLyrics = openIntent(context, WidgetActions.OPEN_LYRICS, 0L, 22)
        views.setOnClickPendingIntent(R.id.w_root, openLyrics)
        views.setOnClickPendingIntent(R.id.w_lyrics_area, openLyrics)
        views.setOnClickPendingIntent(R.id.w_lyric_cur, openLyrics)
        views.setOnClickPendingIntent(R.id.w_bg, openLyrics)
    }

    private fun applyLyricsText(
        context: Context,
        views: RemoteViews,
        config: WidgetConfig,
        crystal: CrystalPalette,
        snapshot: WidgetSnapshot,
        size: LyricsWidgetSize
    ) {
        val gravity = if (config.lyricsAlignment == "start") {
            Gravity.START or Gravity.CENTER_VERTICAL
        } else {
            Gravity.CENTER
        }
        val window = lyricsWindow(lyricsLines, snapshot.positionMs, lyricsOffsetMs)
        val hasLyrics = lyricsLines.isNotEmpty()
        val currentText = when {
            !hasLyrics && snapshot.songId >= 0 -> "No synced lyrics for this song"
            !hasLyrics -> "Play a song to see lyrics"
            window.current != null -> window.current
            else -> "♪"
        }
        val font = when (size) {
            LyricsWidgetSize.Compact ->
                min(config.lyricsFontSp.toFloat(), 16f)
            LyricsWidgetSize.Medium -> config.lyricsFontSp.toFloat() + 1f
            LyricsWidgetSize.Large -> config.lyricsFontSp.toFloat() + 5f
        }
        views.setTextViewText(R.id.w_lyric_cur, currentText)
        // Active lyric line follows the lyric color settings (Spotify
        // Green by default); the crystal material itself stays deep blue.
        // Strictly grayscale themes keep it grayscale.
        val activeLyricColor = if (hasLyrics) {
            val monoTheme = IceThemeId.fromId(IcePrefs.themeId(context)) in
                setOf(IceThemeId.BlackWhite, IceThemeId.Monochrome, IceThemeId.PureBlack)
            resolveActiveLyricArgb(
                IcePrefs.lyricStyle(context),
                crystal.accent, monoTheme, crystal.textPrimary
            )
        } else crystal.textPrimary
        views.setTextColor(R.id.w_lyric_cur, activeLyricColor)
        views.setTextViewTextSize(R.id.w_lyric_cur, TypedValue.COMPLEX_UNIT_SP, font)
        views.setInt(R.id.w_lyric_cur, "setGravity", gravity)
        if (size != LyricsWidgetSize.Compact) {
            val surrounding = config.lyricsShowSurrounding && hasLyrics
            views.setViewVisibility(
                R.id.w_lyric_prev,
                if (surrounding && window.previous != null) View.VISIBLE else View.GONE
            )
            views.setViewVisibility(
                R.id.w_lyric_next,
                if (surrounding && window.next != null) View.VISIBLE else View.GONE
            )
            views.setTextViewText(R.id.w_lyric_prev, window.previous ?: "")
            views.setTextViewText(R.id.w_lyric_next, window.next ?: "")
            views.setTextColor(R.id.w_lyric_prev, crystal.textTertiary)
            views.setTextColor(R.id.w_lyric_next, crystal.textTertiary)
            val sideFont = (font * 0.74f).coerceAtLeast(11f)
            views.setTextViewTextSize(
                R.id.w_lyric_prev, TypedValue.COMPLEX_UNIT_SP, sideFont
            )
            views.setTextViewTextSize(
                R.id.w_lyric_next, TypedValue.COMPLEX_UNIT_SP, sideFont
            )
            views.setInt(R.id.w_lyric_prev, "setGravity", gravity)
            views.setInt(R.id.w_lyric_next, "setGravity", gravity)
        }
    }

    private fun indicatorBitmap(color: Int): Bitmap {
        synchronized(indicatorCache) {
            indicatorCache[color]?.let { return it }
        }
        val sizePx = 48
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawCircle(
            sizePx / 2f, sizePx / 2f, sizePx * 0.34f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = withAlpha(color, 90) }
        )
        canvas.drawCircle(
            sizePx / 2f, sizePx / 2f, sizePx * 0.20f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        )
        synchronized(indicatorCache) {
            if (indicatorCache.size >= 8) indicatorCache.clear()
            indicatorCache[color] = bitmap
        }
        return bitmap
    }

    private fun widgetConfigIntent(context: Context, appWidgetId: Int): PendingIntent {
        val intent = Intent(context, WidgetConfigActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            data = Uri.parse("ice://widget/config/$appWidgetId")
        }
        return PendingIntent.getActivity(
            context, 40_000 + appWidgetId, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun renderPlaylist(
        context: Context,
        views: RemoteViews,
        config: WidgetConfig,
        palette: WidgetPalette,
        theme: WidgetThemeColors
    ) {
        val playlistId = config.playlistId
        val data = playlistData[playlistId]
        val configured = playlistId != 0L
        val title = when {
            !configured -> "Choose a playlist"
            data == null -> if (playlistId < 0) "Favorites" else "Playlist"
            !data.exists -> "Playlist unavailable"
            else -> data.name
        }
        val subtitle = when {
            !configured -> "Long-press widget to configure"
            data == null -> "Loading…"
            data.count == 0 -> "No songs yet"
            data.count == 1 -> "1 song"
            else -> "${data.count} songs"
        }
        views.setTextViewText(R.id.w_title, title)
        views.setTextViewText(R.id.w_artist, subtitle)
        views.setTextColor(R.id.w_title, palette.textPrimary)
        views.setTextColor(R.id.w_artist, palette.textSecondary)
        views.setTextViewTextSize(
            R.id.w_title, TypedValue.COMPLEX_UNIT_SP, 17f * config.textScale
        )
        views.setTextViewTextSize(
            R.id.w_artist, TypedValue.COMPLEX_UNIT_SP, 12.5f * config.textScale
        )
        views.setViewVisibility(
            R.id.w_art, if (config.showArtwork) View.VISIBLE else View.GONE
        )
        if (config.showArtwork) {
            views.setImageViewBitmap(
                R.id.w_art,
                data?.collage ?: transparentArtworkBitmap()
            )
        }
        views.setViewVisibility(
            R.id.w_controls, if (config.showControls) View.VISIBLE else View.GONE
        )
        views.setImageViewBitmap(
            R.id.w_play,
            buttonBitmap(
                context, R.drawable.ic_widget_play,
                palette.onAccent, palette.accent, primary = true
            )
        )
        views.setImageViewBitmap(
            R.id.w_shuffle,
            buttonBitmap(
                context, R.drawable.ic_widget_shuffle,
                palette.buttonIcon, palette.buttonBackground
            )
        )
        views.setOnClickPendingIntent(
            R.id.w_play, playlistIntent(context, playlistId, shuffle = false, requestCode = 31)
        )
        views.setOnClickPendingIntent(
            R.id.w_shuffle, playlistIntent(context, playlistId, shuffle = true, requestCode = 32)
        )
        val open = if (playlistId < 0) {
            openIntent(context, WidgetActions.OPEN_FAVORITES, 0L, 33)
        } else {
            openIntent(context, WidgetActions.OPEN_PLAYLIST, playlistId, 33)
        }
        views.setOnClickPendingIntent(R.id.w_root, open)
        views.setOnClickPendingIntent(R.id.w_title, open)
        views.setOnClickPendingIntent(R.id.w_artist, open)
        views.setOnClickPendingIntent(R.id.w_art, open)
        views.setOnClickPendingIntent(R.id.w_bg, open)
        if (data == null && configured) loadPlaylistDataAsync(context)
    }

    // ------------------------------------------------------------------
    // Pending intents
    // ------------------------------------------------------------------

    private fun actionIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, IceWidgetProvider::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            context, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun playlistIntent(
        context: Context,
        playlistId: Long,
        shuffle: Boolean,
        requestCode: Int
    ): PendingIntent {
        val intent = Intent(context, IceWidgetProvider::class.java).apply {
            action = WidgetActions.PLAY_PLAYLIST
            putExtra(WidgetActions.EXTRA_PLAYLIST_ID, playlistId)
            putExtra(WidgetActions.EXTRA_SHUFFLE, shuffle)
            // Distinct data URI so different playlist widgets do not share
            // one PendingIntent and overwrite each other's extras.
            data = Uri.parse("ice://widget/playlist/$playlistId/${if (shuffle) 1 else 0}")
        }
        return PendingIntent.getBroadcast(
            context, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun openIntent(
        context: Context,
        target: String,
        id: Long,
        requestCode: Int
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(WidgetActions.EXTRA_OPEN, target)
            putExtra(WidgetActions.EXTRA_OPEN_ID, id)
            data = Uri.parse("ice://widget/open/$target/$id")
        }
        return PendingIntent.getActivity(
            context, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun widgetSizeDp(
        context: Context,
        kind: WidgetKind,
        appWidgetId: Int
    ): Pair<Int, Int> {
        val options = try {
            AppWidgetManager.getInstance(context).getAppWidgetOptions(appWidgetId)
        } catch (_: Exception) {
            null
        }
        val defaultW = when (kind) {
            WidgetKind.Compact, WidgetKind.Minimal -> 220
            WidgetKind.Artwork -> 160
            else -> 320
        }
        val defaultH = when (kind) {
            WidgetKind.Compact, WidgetKind.Minimal -> 80
            WidgetKind.Large -> 260
            WidgetKind.Artwork -> 200
            else -> 160
        }
        val w = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
            ?.takeIf { it > 0 } ?: defaultW
        val h = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
            ?.takeIf { it > 0 } ?: defaultH
        return w to h
    }

    // ------------------------------------------------------------------
    // Bitmap rendering (original glass material)
    // ------------------------------------------------------------------

    private fun backgroundBitmap(
        context: Context,
        palette: WidgetPalette,
        config: WidgetConfig,
        widthDp: Int,
        heightDp: Int
    ): Bitmap {
        val density = context.resources.displayMetrics.density
        val widthPx = (widthDp * density).roundToInt().coerceIn(120, 900)
        val heightPx = (heightDp * density).roundToInt().coerceIn(80, 700)
        val key = "bg|${palette.backgroundTop}|${palette.backgroundBottom}|" +
            "${palette.borderTop}|${palette.borderBottom}|${config.cornerRadiusDp}|" +
            "${widthPx}x$heightPx"
        synchronized(backgroundCache) {
            backgroundCache[key]?.let { return it }
        }
        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val radius = config.cornerRadiusDp * density
        val rect = RectF(1f, 1f, widthPx - 1f, heightPx - 1f)
        val path = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, heightPx.toFloat(),
                palette.backgroundTop, palette.backgroundBottom, Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(path, fill)
        // Reflective border: bright top edge fading to a darker bottom edge,
        // matching the original ICE glass border tokens.
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.4f * density
            shader = LinearGradient(
                0f, 0f, 0f, heightPx.toFloat(),
                palette.borderTop, palette.borderBottom, Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(path, border)
        synchronized(backgroundCache) {
            while (backgroundCache.size >= 24) {
                backgroundCache.remove(backgroundCache.keys.first())
            }
            backgroundCache[key] = bitmap
        }
        return bitmap
    }

    private fun buttonBitmap(
        context: Context,
        iconRes: Int,
        iconColor: Int,
        backgroundColor: Int,
        primary: Boolean = false
    ): Bitmap {
        val sizePx = 168
        val key = "btn|$iconRes|$iconColor|$backgroundColor|$primary"
        synchronized(buttonCache) {
            buttonCache[key]?.let { return it }
        }
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = backgroundColor }
        canvas.drawCircle(sizePx / 2f, sizePx / 2f, sizePx / 2f - 2f, circle)
        if (!primary) {
            val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f
                color = withAlpha(iconColor, 48)
            }
            canvas.drawCircle(sizePx / 2f, sizePx / 2f, sizePx / 2f - 3f, ring)
        }
        val drawable = ContextCompat.getDrawable(context, iconRes)?.mutate()
        if (drawable != null) {
            drawable.setTint(iconColor)
            val inset = (sizePx * 0.27f).roundToInt()
            drawable.setBounds(inset, inset, sizePx - inset, sizePx - inset)
            drawable.draw(canvas)
        }
        synchronized(buttonCache) {
            while (buttonCache.size >= 48) {
                buttonCache.remove(buttonCache.keys.first())
            }
            buttonCache[key] = bitmap
        }
        return bitmap
    }

    private fun artworkBitmap(
        palette: WidgetPalette,
        theme: WidgetThemeColors,
        snapshot: WidgetSnapshot,
        cornerDp: Int
    ): Bitmap {
        val source = artwork
        if (source == null || artworkSongId != snapshot.songId) {
            return transparentArtworkBitmap()
        }
        // Keyed by source identity so a re-decoded cover for the same
        // song (manual/global artwork change) never serves stale pixels.
        val key = "${snapshot.songId}|${System.identityHashCode(source)}|" +
            "${theme.monochrome}|$cornerDp"
        synchronized(processedArtworkCache) {
            processedArtworkCache[key]?.let { return it }
        }
        val processed = if (theme.monochrome) desaturate(source) else source
        val rounded = roundedSquare(processed, 320, cornerDp * 3)
        synchronized(processedArtworkCache) {
            while (processedArtworkCache.size >= 12) {
                processedArtworkCache.remove(processedArtworkCache.keys.first())
            }
            processedArtworkCache[key] = rounded
        }
        return rounded
    }

    /** Empty transparent artwork: no generated cover, letter or fill. */
    private fun transparentArtworkBitmap(): Bitmap =
        cachedTransparentArtwork
            ?: Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
                .also { cachedTransparentArtwork = it }

    private fun collageBitmap(covers: List<Bitmap>, monochrome: Boolean): Bitmap? {
        if (covers.isEmpty()) return null
        val size = 384
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val processed = covers.map { if (monochrome) desaturate(it) else it }
        when (processed.size) {
            1 -> drawCover(canvas, processed[0], RectF(0f, 0f, size.toFloat(), size.toFloat()))
            2 -> {
                drawCover(canvas, processed[0], RectF(0f, 0f, size / 2f, size.toFloat()))
                drawCover(canvas, processed[1], RectF(size / 2f, 0f, size.toFloat(), size.toFloat()))
            }
            else -> {
                val half = size / 2f
                val cells = listOf(
                    RectF(0f, 0f, half, half),
                    RectF(half, 0f, size.toFloat(), half),
                    RectF(0f, half, half, size.toFloat()),
                    RectF(half, half, size.toFloat(), size.toFloat())
                )
                for (i in 0 until 4) {
                    drawCover(canvas, processed[i % processed.size], cells[i])
                }
            }
        }
        return roundedSquare(bitmap, size, 48)
    }

    private fun drawCover(canvas: Canvas, source: Bitmap, dest: RectF) {
        val scale = maxOf(dest.width() / source.width, dest.height() / source.height)
        val srcW = (dest.width() / scale).roundToInt().coerceIn(1, source.width)
        val srcH = (dest.height() / scale).roundToInt().coerceIn(1, source.height)
        val left = (source.width - srcW) / 2
        val top = (source.height - srcH) / 2
        canvas.drawBitmap(
            source,
            Rect(left, top, left + srcW, top + srcH),
            dest,
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        )
    }

    private fun roundedSquare(source: Bitmap, sizePx: Int, cornerPx: Int): Bitmap {
        val output = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = RectF(0f, 0f, sizePx.toFloat(), sizePx.toFloat())
        val path = Path().apply {
            addRoundRect(
                rect, cornerPx.toFloat(), cornerPx.toFloat(), Path.Direction.CW
            )
        }
        canvas.clipPath(path)
        drawCover(canvas, source, rect)
        return output
    }

    private fun desaturate(source: Bitmap): Bitmap {
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint().apply {
            colorFilter = ColorMatrixColorFilter(
                ColorMatrix().apply { setSaturation(0f) }
            )
        }
        canvas.drawBitmap(source, 0f, 0f, paint)
        return output
    }

    private fun scrimBitmap(): Bitmap {
        cachedScrim?.let { return it }
        val width = 480
        val height = 360
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint().apply {
            shader = LinearGradient(
                0f, height * 0.35f, 0f, height.toFloat(),
                0x00000000, 0xB3000000.toInt(), Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        cachedScrim = bitmap
        return bitmap
    }

    private fun progressBitmap(
        palette: WidgetPalette,
        positionMs: Long,
        durationMs: Long
    ): Bitmap = progressBitmap(
        palette.progressTrack, palette.progressFill, positionMs, durationMs
    )

    private fun progressBitmap(
        trackColor: Int,
        fillColor: Int,
        positionMs: Long,
        durationMs: Long
    ): Bitmap {
        val width = 720
        val height = 18
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val radius = height / 2f
        val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = trackColor }
        canvas.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), radius, radius, track)
        val fraction = progressFraction(positionMs, durationMs)
        if (fraction > 0f) {
            val fillWidth = (width * fraction).coerceAtLeast(height.toFloat())
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fillColor }
            canvas.drawRoundRect(
                RectF(0f, 0f, fillWidth, height.toFloat()), radius, radius, fill
            )
        }
        return bitmap
    }

    private fun waveformBitmap(
        context: Context,
        palette: WidgetPalette,
        snapshot: WidgetSnapshot,
        positionMs: Long,
        durationMs: Long
    ): Bitmap {
        val width = 760
        val height = 240
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val bars = waveformBars(
            trackSeed(snapshot.songId, snapshot.title, snapshot.artist), count = 48
        )
        val played = playedBarCount(bars.size, positionMs, durationMs)
        val slot = width.toFloat() / bars.size
        val barWidth = slot * 0.58f
        val playedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.accent }
        val restPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(palette.textSecondary, 130)
        }
        for (i in bars.indices) {
            val barHeight = (bars[i] * (height - 16)).coerceAtLeast(10f)
            val left = i * slot + (slot - barWidth) / 2f
            val top = (height - barHeight) / 2f
            canvas.drawRoundRect(
                RectF(left, top, left + barWidth, top + barHeight),
                barWidth / 2f, barWidth / 2f,
                if (i < played) playedPaint else restPaint
            )
        }
        return bitmap
    }

    private fun dominantColor(bitmap: Bitmap): Int {
        return try {
            val scaled = Bitmap.createScaledBitmap(bitmap, 24, 24, true)
            var r = 0L; var g = 0L; var b = 0L; var count = 0L
            for (x in 0 until scaled.width) {
                for (y in 0 until scaled.height) {
                    val pixel = scaled.getPixel(x, y)
                    r += argbRed(pixel); g += argbGreen(pixel); b += argbBlue(pixel)
                    count++
                }
            }
            if (count == 0L) 0 else argbOf(
                255, (r / count).toInt(), (g / count).toInt(), (b / count).toInt()
            )
        } catch (_: Exception) {
            0
        }
    }

    private fun decodeArtworkUri(context: Context, uriString: String, targetPx: Int): Bitmap? {
        return try {
            val uri = Uri.parse(uriString)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.loadThumbnail(
                    uri, Size(targetPx, targetPx), null
                )
            } else {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    val bytes = input.readBytes()
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    var sample = 1
                    while (min(bounds.outWidth, bounds.outHeight) / (sample * 2) >= targetPx) {
                        sample *= 2
                    }
                    BitmapFactory.decodeByteArray(
                        bytes, 0, bytes.size,
                        BitmapFactory.Options().apply { inSampleSize = sample }
                    )
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}
