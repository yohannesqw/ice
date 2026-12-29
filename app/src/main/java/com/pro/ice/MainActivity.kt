package com.pro.ice

import com.pro.ice.soundsearch.SoundSearchScreen

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toArgb
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Widget deep-link intake (lyrics / queue / playlist / now playing). */
object WidgetIntake {
    data class Pending(val target: String, val id: Long)

    private val _pending =
        kotlinx.coroutines.flow.MutableStateFlow<Pending?>(null)
    val pending: kotlinx.coroutines.flow.StateFlow<Pending?> = _pending

    fun offer(target: String?, id: Long) {
        if (target.isNullOrBlank()) return
        _pending.value = Pending(target, id)
    }

    fun consume(): Pending? {
        val value = _pending.value
        _pending.value = null
        return value
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleShareIntent(intent)
        handleWidgetIntent(intent)
        setContent { IceRoot(this) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
        handleWidgetIntent(intent)
    }

    private fun handleWidgetIntent(intent: Intent?) {
        val target = intent?.getStringExtra(WidgetActions.EXTRA_OPEN) ?: return
        WidgetIntake.offer(target, intent.getLongExtra(WidgetActions.EXTRA_OPEN_ID, 0L))
        intent.removeExtra(WidgetActions.EXTRA_OPEN)
    }

    /** Share-sheet intake: text links and shared media files go to Import. */
    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val stream = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                }
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                    ?: intent.getStringExtra(Intent.EXTRA_SUBJECT)
                ImportIntake.offer(text, stream?.toString())
            }
            Intent.ACTION_PROCESS_TEXT -> {
                val text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)
                    ?.toString()
                ImportIntake.offer(text, null)
            }
        }
    }
}

private fun audioPermission(): String =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
    else Manifest.permission.READ_EXTERNAL_STORAGE

private fun hasAudioPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, audioPermission()) == PackageManager.PERMISSION_GRANTED

/** Detail routes pushed above the four main destinations. */
private sealed interface Route {
    data class Group(val category: LibraryCategory, val name: String) : Route
    data class PlaylistDetail(val id: Long) : Route
    data object Settings : Route
    data object Wrapped : Route
    data object SoundSearch : Route
    data object Preservation : Route
    data object LibraryHealth : Route
    data object LibraryFilters : Route
    data object Duplicates : Route
    data class ArtistProfile(val artistId: String) : Route
    data object ArtistSettings : Route
    data object ArtistsBrowse : Route
    data class Import(val text: String?, val streamUri: String?) : Route
}

@Composable
private fun IceRoot(activity: ComponentActivity) {
    val context = LocalContext.current
    var appearance by remember {
        mutableStateOf(
            AppearanceState(
                themeId = IceThemeId.fromId(IcePrefs.themeId(context)),
                accentOverride = IcePrefs.accentColor(context)
                    .takeIf { it != 0L }?.let { Color(it) },
                glassIntensity = IcePrefs.glassIntensity(context),
                cornerScale = IcePrefs.cornerScale(context),
                dynamicColor = IcePrefs.dynamicColor(context),
                bwVariant = BlackWhiteVariant.fromId(IcePrefs.bwVariant(context)),
                glass = GlassConfig(
                    blurIntensity = IcePrefs.glassBlur(context),
                    animationIntensity = IcePrefs.glassAnimation(context),
                    performance = GlassPerformance.fromId(IcePrefs.glassPerformance(context)),
                    reduceAnimations = IcePrefs.reduceAnimations(context)
                ),
                npLayout = NowPlayingLayout.fromId(IcePrefs.nowPlayingLayout(context)),
                npDynamicBackground = IcePrefs.npDynamicBackground(context),
                npAnimatedArtwork = IcePrefs.npAnimatedArtwork(context),
                npAmbientColor = IcePrefs.npAmbientColor(context),
                npTransitions = IcePrefs.npTransitions(context),
                colorMode = IcePrefs.colorMode(context)
                    .takeIf { it.isNotBlank() }?.let { ColorRenderMode.fromId(it) },
                appliedPaletteId = IcePrefs.appliedPaletteId(context)
            )
        )
    }
    val systemDark = rememberSystemDark()
    val tokens = remember(appearance, systemDark) {
        resolveTokens(
            appearance.themeId, systemDark, appearance.accentOverride,
            appearance.glassIntensity, appearance.cornerScale, appearance.glass,
            appearance.bwVariant,
            colorMode = appearance.colorMode,
            customPalette = IcePrefs.customPalettes(context)
                .firstOrNull { it.id == appearance.appliedPaletteId }
        )
    }
    IceTheme(tokens) {
        IceApp(
            activity = activity,
            appearance = appearance,
            systemDark = systemDark,
            onAppearance = { updated ->
                appearance = updated
                IcePrefs.setThemeId(context, updated.themeId.id)
                IcePrefs.setBwVariant(context, updated.bwVariant.id)
                IcePrefs.setAccentColor(
                    context,
                    updated.accentOverride?.toArgb()?.toLong()?.and(0xFFFFFFFFL) ?: 0L
                )
                IcePrefs.setGlassIntensity(context, updated.glassIntensity)
                IcePrefs.setCornerScale(context, updated.cornerScale)
                IcePrefs.setDynamicColor(context, updated.dynamicColor)
                IcePrefs.setGlassBlur(context, updated.glass.blurIntensity)
                IcePrefs.setGlassAnimation(context, updated.glass.animationIntensity)
                IcePrefs.setGlassPerformance(context, updated.glass.performance.id)
                IcePrefs.setReduceAnimations(context, updated.glass.reduceAnimations)
                IcePrefs.setNowPlayingLayout(context, updated.npLayout.id)
                IcePrefs.setNpDynamicBackground(context, updated.npDynamicBackground)
                IcePrefs.setNpAnimatedArtwork(context, updated.npAnimatedArtwork)
                IcePrefs.setNpAmbientColor(context, updated.npAmbientColor)
                IcePrefs.setNpTransitions(context, updated.npTransitions)
                IcePrefs.setColorMode(context, updated.colorMode?.id ?: "")
                IcePrefs.setAppliedPaletteId(context, updated.appliedPaletteId)
                // Widgets follow the theme, including BLACK & WHITE.
                IceWidgetUpdater.update(context)
                // v2.13: preserve important settings in permanent storage.
                PermanentMusicMetadataManager.scheduleLibrarySync(context)
            }
        )
    }
}

@Composable
private fun IceApp(
    activity: ComponentActivity,
    appearance: AppearanceState,
    systemDark: Boolean,
    onAppearance: (AppearanceState) -> Unit
) {
    val context = LocalContext.current
    val tokens = LocalIce.current
    val scope = rememberCoroutineScope()
    val dao = remember { IceDatabase.get(context).dao() }

    var songs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var preservationChecked by remember { mutableStateOf(false) }
    // Auto-sync of library sections waits until one-time recovery ran, so a
    // fresh install can never overwrite preserved data before restoring it.
    var librarySyncReady by remember { mutableStateOf(false) }
    var favorites by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var playlists by remember { mutableStateOf<List<PlaylistEntity>>(emptyList()) }
    var playlistSongs by remember { mutableStateOf<List<PlaylistSongEntity>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    var permissionGranted by remember { mutableStateOf(hasAudioPermission(context)) }
    var status by remember { mutableStateOf<String?>(null) }
    var historyIds by remember { mutableStateOf(IcePrefs.historyIds(context)) }
    var playCounts by remember { mutableStateOf(IcePrefs.playCounts(context)) }
    var recentSearches by remember { mutableStateOf(IcePrefs.recentSearches(context)) }

    var destination by remember { mutableStateOf(Destination.Home) }
    var discoverQuery by remember { mutableStateOf("") }
    var libraryCategory by remember { mutableStateOf(LibraryCategory.Songs) }
    var route by remember { mutableStateOf<Route?>(null) }
    // v2.14 Artist Intelligence: profiles live in the core store; the
    // return route lets Back from a profile land where it was opened
    // (group page, browse list, settings review queue, related artist).
    val artistProfiles by ArtistIntelligence.profiles.collectAsState()
    val artistBusy by ArtistIntelligence.busy.collectAsState()
    val artistMessage by ArtistIntelligence.message.collectAsState()
    var artistReturnRoute by remember { mutableStateOf<Route?>(null) }
    var sortMode by remember {
        mutableStateOf(
            SortMode.entries.firstOrNull { it.name == IcePrefs.sortMode(context) } ?: SortMode.Title
        )
    }
    var albumGrid by remember { mutableStateOf(IcePrefs.albumGrid(context)) }
    var crossfade by remember { mutableIntStateOf(IcePrefs.crossfadeSeconds(context)) }

    var controller by remember { mutableStateOf<MediaController?>(null) }
    var currentSongId by remember { mutableStateOf<Long?>(null) }
    var currentTitle by remember { mutableStateOf("") }
    var currentArtist by remember { mutableStateOf("") }
    var currentAlbum by remember { mutableStateOf("") }
    var isPlaying by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var shuffle by remember { mutableStateOf(IcePrefs.shuffle(context)) }
    var repeatMode by remember { mutableIntStateOf(IcePrefs.repeatMode(context)) }
    var queue by remember { mutableStateOf<List<QueueEntry>>(emptyList()) }
    var queueIndex by remember { mutableIntStateOf(-1) }
    var speed by remember { mutableFloatStateOf(IcePrefs.playbackSpeed(context)) }

    var expanded by remember { mutableStateOf(false) }
    val pendingImport by ImportIntake.pending.collectAsState()
    LaunchedEffect(artistMessage) {
        if (artistMessage.isNotBlank()) status = artistMessage
    }
    LaunchedEffect(pendingImport) {
        val pending = pendingImport ?: return@LaunchedEffect
        ImportIntake.consume()
        expanded = false
        route = Route.Import(pending.text, pending.streamUri)
    }
    var showQueue by remember { mutableStateOf(false) }
    var showEq by remember { mutableStateOf(false) }
    var showSleep by remember { mutableStateOf(false) }
    var showSpeed by remember { mutableStateOf(false) }
    var lyricsSong by remember { mutableStateOf<Song?>(null) }
    var editSong by remember { mutableStateOf<Song?>(null) }
    var detailsSong by remember { mutableStateOf<Song?>(null) }
    var playlistPickerSongs by remember { mutableStateOf<List<Song>?>(null) }
    var createPlaylistPending by remember { mutableStateOf<List<Song>?>(null) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var renamePlaylist by remember { mutableStateOf<PlaylistEntity?>(null) }
    var deletePlaylist by remember { mutableStateOf<PlaylistEntity?>(null) }
    var saveQueueAsPlaylist by remember { mutableStateOf(false) }

    suspend fun loadLibrary() {
        if (!hasAudioPermission(context)) {
            permissionGranted = false
            return
        }
        permissionGranted = true
        scanning = true
        try {
            val loaded = withContext(Dispatchers.IO) {
                val raw = MusicRepository.scan(context)
                LoadedLibrary(
                    MusicRepository.applyOverrides(raw, dao.metadataOverrides()),
                    dao.favoriteIds().toSet(),
                    dao.playlists(),
                    dao.playlistSongs()
                )
            }
            songs = loaded.songs
            favorites = loaded.favorites
            // v2.14: keep artist profiles in step with the library.
            // Guarded and off-main; a profile failure never blocks music.
            scope.launch(Dispatchers.IO) {
                try {
                    ArtistIntelligence.loadAll(context)
                    ArtistIntelligence.syncFromLibrary(context, loaded.songs)
                } catch (_: Exception) {
                }
            }
            playlists = loaded.playlists
            playlistSongs = loaded.playlistSongs
            // v2.12: migrate private artwork/lyrics to permanent storage,
            // then recover anything preserved by a previous installation.
            if (!preservationChecked) {
                preservationChecked = true
                scope.launch(Dispatchers.IO) {
                    try {
                        // v2.14.1: move ICE images out of the Gallery
                        // (Pictures/ICE/Metadata -> Download/ICE/Metadata)
                        // before recovery reads permanent storage.
                        val gallery = PermanentMusicMetadataManager
                            .migrateGalleryImages(context)
                        if (gallery.moved > 0) status = gallery.message
                        if (!PermanentPrefs.migrated(context)) {
                            val report = PermanentMusicMetadataManager
                                .migratePrivateStorage(context, loaded.songs)
                            if (report.artworkCopied > 0 || report.lyricsCopied > 0) {
                                status = "Preserved ${report.artworkCopied} artwork and " +
                                    "${report.lyricsCopied} lyrics in shared storage"
                            }
                        }
                        // v2.13: restore favorites/playlists/Wrapped/
                        // recognition/settings once per install (additive),
                        // then migrate/sync the current state into schema 2.
                        run {
                            val firstLibraryRestore =
                                !PermanentPrefs.libraryRestored(context)
                            val recovery = PermanentMusicMetadataManager
                                .recover(
                                    context, loaded.songs,
                                    restoreLibrarySections = firstLibraryRestore
                                )
                            PermanentPrefs.setLibraryRestored(context)
                            if (recovery.found &&
                                (recovery.artworkRestored > 0 ||
                                    recovery.lyricsRestored > 0 ||
                                    recovery.library.favoritesRestored > 0 ||
                                    recovery.library.playlistsRestored > 0 ||
                                    recovery.library.eventsRestored > 0)
                            ) {
                                status = recovery.message
                                loadLibrary()
                            }
                        }
                        PermanentMusicMetadataManager.syncLibrary(
                            context, loaded.songs
                        )
                        librarySyncReady = true
                        PermanentMusicMetadataManager.autoBackup(context)
                    } catch (_: Exception) {
                    }
                }
            }
            // v2.14.1: bulk-download missing lyrics for the whole
            // library in the background (unique work, settings-gated).
            try { BulkLyrics.enqueueAutoIfEnabled(context) } catch (_: Exception) {}
            historyIds = IcePrefs.historyIds(context)
            playCounts = IcePrefs.playCounts(context)
            PlaybackService.instance?.refreshLibraryCache()
        } catch (_: Exception) {
            status = "Could not scan your music library"
        } finally {
            scanning = false
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        permissionGranted = results[audioPermission()] == true || hasAudioPermission(context)
        if (permissionGranted) scope.launch { loadLibrary() }
    }

    fun requestPermissions() {
        val permissions = mutableListOf(audioPermission())
        if (Build.VERSION.SDK_INT >= 33) permissions += Manifest.permission.POST_NOTIFICATIONS
        permissionLauncher.launch(permissions.toTypedArray())
    }

    LaunchedEffect(Unit) {
        if (hasAudioPermission(context)) loadLibrary() else requestPermissions()
    }

    DisposableEffect(Unit) {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            try {
                controller = future.get()
            } catch (_: Exception) {
                status = "Player service could not start"
            }
        }, MoreExecutors.directExecutor())
        onDispose {
            try {
                if (future.isDone) future.get().release()
            } catch (_: Exception) {}
            controller = null
        }
    }

    LaunchedEffect(controller, songs) {
        val c = controller ?: return@LaunchedEffect
        val data: Uri? = activity.intent?.data
        if (data != null) {
            val title = withContext(Dispatchers.IO) { displayName(context, data) }
            val item = MediaItem.Builder()
                .setMediaId("external:$data")
                .setUri(data)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(title)
                        .setArtist("Local file")
                        .setIsPlayable(true)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                        .build()
                )
                .build()
            c.setMediaItem(item)
            c.prepare()
            c.play()
            activity.intent.data = null
        }
        val byId = songs.associateBy { it.id }
        while (true) {
            val newId = c.currentMediaItem?.mediaId
                ?.removePrefix("song:")?.toLongOrNull()
            if (newId != currentSongId) {
                currentSongId = newId
            historyIds = IcePrefs.historyIds(context)
                playCounts = IcePrefs.playCounts(context)
            }
            currentTitle = c.currentMediaItem?.mediaMetadata?.title?.toString().orEmpty()
            currentArtist = c.currentMediaItem?.mediaMetadata?.artist?.toString().orEmpty()
            currentAlbum = c.currentMediaItem?.mediaMetadata?.albumTitle?.toString().orEmpty()
            isPlaying = c.isPlaying
            positionMs = c.currentPosition.coerceAtLeast(0L)
            durationMs = c.duration.takeIf { it > 0 } ?: 0L
            shuffle = c.shuffleModeEnabled
            repeatMode = c.repeatMode
            queueIndex = c.currentMediaItemIndex
            val newQueue = (0 until c.mediaItemCount).map { i ->
                val item = c.getMediaItemAt(i)
                val id = item.mediaId.removePrefix("song:").toLongOrNull()
                QueueEntry(
                    item.mediaId,
                    item.mediaMetadata.title?.toString() ?: "Unknown title",
                    item.mediaMetadata.artist?.toString() ?: "Unknown artist",
                    id?.let { byId[it] }
                )
            }
            if (newQueue != queue) queue = newQueue
            delay(400L)
        }
    }

    LaunchedEffect(status) {
        if (status != null) {
            delay(2600L)
            status = null
        }
    }

    // Refresh the library when a download finishes so it appears offline.
    val completedDownloads by DownloadStore.completedVersion.collectAsState()
    LaunchedEffect(completedDownloads) {
        if (completedDownloads > 0 && hasAudioPermission(context)) {
            delay(1500L)
            loadLibrary()
            status = "Download added to library"
        }
    }

    fun playSongs(list: List<Song>, index: Int, enableShuffle: Boolean = false) {
        val c = controller
        if (c == null) {
            status = "Player is still connecting"
            return
        }
        if (list.isEmpty()) return
        val safeIndex = index.coerceIn(0, list.lastIndex)
        c.shuffleModeEnabled = enableShuffle
        c.setMediaItems(list.map { it.toMediaItem(ArtworkEngine.notificationArtworkUri(context, it)) }, safeIndex, 0L)
        c.prepare()
        c.play()
        IcePrefs.saveQueue(context, list.map { it.id }, safeIndex)
    }

    fun onSongClick(list: List<Song>, song: Song) {
        if (song.id == currentSongId && controller != null && controller!!.mediaItemCount > 0) {
            if (isPlaying) controller?.pause() else controller?.play()
        } else {
            playSongs(list, list.indexOf(song).coerceAtLeast(0))
        }
    }

    // v2.13: debounced permanent sync whenever library state changes.
    LaunchedEffect(favorites, playlists, playlistSongs, librarySyncReady) {
        if (librarySyncReady && songs.isNotEmpty()) {
            PermanentMusicMetadataManager.scheduleLibrarySync(context, songs)
        }
    }

    fun toggleFavorite(song: Song) {
        val nowFavorite = song.id !in favorites
        favorites = if (nowFavorite) favorites + song.id else favorites - song.id
        scope.launch(Dispatchers.IO) {
            try {
                if (nowFavorite) dao.addFavorite(FavoriteEntity(song.id))
                else dao.removeFavorite(song.id)
            } catch (_: Exception) {}
        }
        status = if (nowFavorite) "Added to favorites" else "Removed from favorites"
        if (song.id == currentSongId) {
            IceWidgetUpdater.noteFavorite(context, nowFavorite)
        }
        IceWidgetUpdater.update(context)
        IceWidgetUpdater.loadPlaylistDataAsync(context)
    }

    fun addSongsToPlaylist(playlist: PlaylistEntity, toAdd: List<Song>) {
        val existing = playlistSongs.filter { it.playlistId == playlist.id }.map { it.songId }.toSet()
        val fresh = toAdd.filter { it.id !in existing }
        if (fresh.isEmpty()) {
            status = "Already in ${playlist.name}"
            return
        }
        scope.launch {
            try {
                val added = withContext(Dispatchers.IO) {
                    var position = dao.maxPlaylistPosition(playlist.id) + 1
                    fresh.map { song ->
                        val entry = PlaylistSongEntity(playlist.id, song.id, position++)
                        dao.addPlaylistSong(entry)
                        entry
                    }
                }
                playlistSongs = playlistSongs + added
                status = if (added.size == 1) "Added to ${playlist.name}"
                else "${added.size} songs added to ${playlist.name}"
            } catch (_: Exception) {
                status = "Could not add to playlist"
            }
        }
    }

    fun shareSong(song: Song) {
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = song.mimeType.ifBlank { "audio/*" }
                putExtra(Intent.EXTRA_STREAM, song.uri)
                putExtra(Intent.EXTRA_TITLE, "${song.title} — ${song.artist}")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Share song"))
        } catch (_: Exception) {
            status = "Sharing is not available for this file"
        }
    }

    val currentSong = remember(songs, currentSongId) {
        songs.firstOrNull { it.id == currentSongId }
    }

    // ---- Slider Studio + dynamic album colors (v2.7) ----
    var sliderStudio by remember { mutableStateOf(IcePrefs.sliderStudioState(context)) }
    val paletteMemory = remember { LruCache<String, AlbumPalette>(24) }
    var albumPalette by remember { mutableStateOf<AlbumPalette?>(null) }
    // Re-resolve palette when artwork changes (discovery, manual cover, or
    // global default artwork change/removal).
    val artworkVersion by ArtworkEngine.version.collectAsState()
    LaunchedEffect(
        currentSong?.id, sliderStudio.dynamic.enabled, sliderStudio.dynamic.locked,
        artworkVersion
    ) {
        val dynamic = sliderStudio.dynamic
        if (dynamic.locked) {
            albumPalette = IcePrefs.lockedPalette(context) ?: albumPalette
            return@LaunchedEffect
        }
        val song = currentSong
        if (!dynamic.enabled || song == null) {
            if (!dynamic.enabled) albumPalette = null
            return@LaunchedEffect
        }
        // Resolve through the centralized priority system first so a track
        // showing the global default artwork uses the global palette key,
        // never overwriting its own album palette.
        val resolved = ArtworkEngine.loadResolved(context, song, 128)
        val bitmap = resolved.bitmap
        if (bitmap == null) {
            albumPalette = null
            return@LaunchedEffect
        }
        val key = paletteKeyForSource(
            source = resolved.source,
            albumKey = paletteCacheKey(song.albumId, song.id, song.artworkUri?.toString()),
            globalVersion = GlobalArtworkStore.config(context).version
        )
        val cached = paletteMemory.get(key) ?: IcePrefs.cachedPalette(context, key)
        if (cached != null) {
            paletteMemory.put(key, cached)
            albumPalette = cached
            return@LaunchedEffect
        }
        val extracted = withContext(Dispatchers.Default) {
            val scaled = android.graphics.Bitmap.createScaledBitmap(bitmap, 48, 48, true)
            val pixels = IntArray(48 * 48)
            scaled.getPixels(pixels, 0, 48, 0, 0, 48, 48)
            extractPalette(pixels)
        }
        if (extracted != null) {
            paletteMemory.put(key, extracted)
            IcePrefs.cachePalette(context, key, extracted)
            albumPalette = extracted
        } else {
            albumPalette = null
        }
    }
    // Locking captures the palette showing at lock time.
    LaunchedEffect(sliderStudio.dynamic.locked) {
        if (sliderStudio.dynamic.locked) {
            albumPalette?.let { IcePrefs.setLockedPalette(context, it) }
        }
    }
    val dynamicAccentTarget = Color(
        resolveDynamicAccent(
            settings = sliderStudio.dynamic,
            palette = albumPalette,
            themeAccent = tokens.accent.toArgb(),
            themeBackground = tokens.background.toArgb(),
            darkTheme = tokens.isDark,
            monochromeTheme = tokens.monochrome
        )
    )
    val dynamicSecondaryTarget = if (sliderStudio.dynamic.enabled && albumPalette != null &&
        sliderStudio.dynamic.manualAccentArgb == 0
    ) {
        val harmonized = applyHarmony(albumPalette!!, sliderStudio.dynamic.harmony)
        var secondary = blendArgb(
            tokens.accentSecondary.toArgb(), harmonized.highlight,
            sliderStudio.dynamic.intensity
        )
        secondary = ensureContrast(secondary, tokens.background.toArgb(), tokens.isDark)
        if (tokens.monochrome) secondary = grayscaleArgb(secondary)
        Color(secondary)
    } else tokens.accentSecondary
    val colorTransitionMs = if (tokens.glass.reduceAnimations) 0
    else (700 - sliderStudio.playback.transitionSpeed * 550).toInt().coerceIn(80, 700)
    val dynamicAccent by animateColorAsState(
        dynamicAccentTarget, tween(colorTransitionMs), label = "dynamicAccent"
    )
    val dynamicSecondary by animateColorAsState(
        dynamicSecondaryTarget, tween(colorTransitionMs), label = "dynamicSecondary"
    )
    // Publish for widget accents (progress/accent where supported).
    LaunchedEffect(dynamicAccent) {
        IcePrefs.setDynamicAccentArgb(context, dynamicAccent.toArgb())
    }
    val effectiveTokens = when {
        !sliderStudio.dynamic.enabled && sliderStudio.dynamic.manualAccentArgb == 0 -> tokens
        sliderStudio.dynamic.scope == DynamicScope.Interface -> tokens.copy(
            accent = dynamicAccent, accentSecondary = dynamicSecondary,
            glassTint = dynamicSecondary
        )
        sliderStudio.dynamic.scope == DynamicScope.Glass -> tokens.copy(
            glassTint = dynamicSecondary
        )
        else -> tokens
    }
    val sliderStudioContext = SliderStudioContext(
        state = sliderStudio,
        onStateChange = { updated ->
            sliderStudio = updated
            IcePrefs.setSliderStudioState(context, updated)
        },
        dynamicAccent = dynamicAccent,
        dynamicSecondary = dynamicSecondary,
        reduceMotion = tokens.glass.reduceAnimations
    )

    // Home-screen widget deep links.
    val pendingWidget by WidgetIntake.pending.collectAsState()
    LaunchedEffect(pendingWidget, currentSong, songs) {
        val pending = pendingWidget ?: return@LaunchedEffect
        when (pending.target) {
            WidgetActions.OPEN_LYRICS -> {
                val song = currentSong
                if (song != null) {
                    WidgetIntake.consume()
                    lyricsSong = song
                } else if (songs.isNotEmpty()) {
                    // Nothing playing: open Now Playing so lyrics are one tap away.
                    WidgetIntake.consume()
                    expanded = true
                }
            }
            WidgetActions.OPEN_QUEUE -> {
                WidgetIntake.consume()
                expanded = true
                showQueue = true
            }
            WidgetActions.OPEN_PLAYLIST -> {
                WidgetIntake.consume()
                expanded = false
                route = if (pending.id > 0) Route.PlaylistDetail(pending.id) else null
                if (pending.id <= 0) destination = Destination.Playlists
            }
            WidgetActions.OPEN_FAVORITES -> {
                WidgetIntake.consume()
                expanded = false
                route = null
                destination = Destination.Library
                libraryCategory = LibraryCategory.Favorites
            }
            else -> {
                WidgetIntake.consume()
                expanded = true
            }
        }
    }

    // v2.14: resolve an artist name (or profile id) to its profile when
    // one exists; otherwise fall back to the existing artist group page.
    fun findArtistProfile(nameOrId: String): ArtistProfile? {
        // Read the flow value directly so a just-finished sync is visible
        // even before recomposition collects it.
        val profilesNow = ArtistIntelligence.profiles.value
        profilesNow.firstOrNull { it.id == nameOrId }?.let { return it }
        val candidates = ArtistCore.splitArtists(nameOrId)
            .ifEmpty { listOf(nameOrId.trim()) }
        for (candidate in candidates) {
            val id = ArtistCore.artistIdFor(candidate)
            profilesNow.firstOrNull { it.id == id }?.let { return it }
            profilesNow.firstOrNull {
                it.displayName.equals(candidate, true) ||
                    it.aliases.any { alias -> alias.equals(candidate, true) }
            }?.let { return it }
        }
        return null
    }

    fun openArtist(nameOrId: String, returnTo: Route? = null) {
        val profile = findArtistProfile(nameOrId)
        artistReturnRoute = returnTo
        route = if (profile != null) {
            Route.ArtistProfile(profile.id)
        } else {
            Route.Group(LibraryCategory.Artists, nameOrId)
        }
    }

    val actions = SongActions(
        onPlayNext = { song ->
            val c = controller
            if (c == null || c.mediaItemCount == 0) playSongs(listOf(song), 0)
            else {
                c.addMediaItem(c.currentMediaItemIndex + 1, song.toMediaItem(ArtworkEngine.notificationArtworkUri(context, song)))
                status = "Playing next: ${song.title}"
            }
        },
        onAddToQueue = { song ->
            val c = controller
            if (c == null || c.mediaItemCount == 0) playSongs(listOf(song), 0)
            else {
                c.addMediaItem(song.toMediaItem(ArtworkEngine.notificationArtworkUri(context, song)))
                status = "Added to queue"
            }
        },
        onAddToPlaylist = { playlistPickerSongs = listOf(it) },
        onToggleFavorite = { toggleFavorite(it) },
        onLyrics = { lyricsSong = it },
        onEdit = { editSong = it },
        onDetails = { detailsSong = it },
        onShare = { shareSong(it) },
        onViewAlbum = { route = Route.Group(LibraryCategory.Albums, it.album) },
        onViewArtist = { openArtist(it.artist) }
    )

    val batch = BatchActions(
        onPlayNext = { selected ->
            val c = controller
            if (c == null || c.mediaItemCount == 0) playSongs(selected, 0)
            else {
                c.addMediaItems(c.currentMediaItemIndex + 1, selected.map { it.toMediaItem(ArtworkEngine.notificationArtworkUri(context, it)) })
                status = "${selected.size} songs playing next"
            }
        },
        onAddToQueue = { selected ->
            val c = controller
            if (c == null || c.mediaItemCount == 0) playSongs(selected, 0)
            else {
                c.addMediaItems(selected.map { it.toMediaItem(ArtworkEngine.notificationArtworkUri(context, it)) })
                status = "${selected.size} songs added to queue"
            }
        },
        onAddToPlaylist = { playlistPickerSongs = it },
        onFavorite = { selected ->
            val fresh = selected.filter { it.id !in favorites }
            favorites = favorites + fresh.map { it.id }
            scope.launch(Dispatchers.IO) {
                fresh.forEach { runCatching { dao.addFavorite(FavoriteEntity(it.id)) } }
            }
            status = "${fresh.size} songs added to favorites"
        }
    )

    BackHandler(enabled = expanded || route != null) {
        when {
            expanded -> expanded = false
            route is Route.ArtistProfile -> route = artistReturnRoute
            route != null -> route = null
        }
    }

    CompositionLocalProvider(
        LocalSliderStudio provides sliderStudioContext,
        LocalIce provides effectiveTokens
    ) {
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(
                listOf(tokens.background, tokens.backgroundElevated, tokens.background)
            )
        )
    ) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                when {
                    route is Route.Import -> {
                        val import = route as Route.Import
                        ImportScreen(
                            onBack = { route = null },
                            initialText = import.text,
                            initialStreamUri = import.streamUri
                        )
                    }
                    !permissionGranted -> PermissionScreen(onGrant = { requestPermissions() })
                    scanning && songs.isEmpty() -> LoadingScreen()
                    songs.isEmpty() -> Column(Modifier.fillMaxSize()) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 52.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IceWordmark(Modifier.weight(1f))
                            GlassIconButton(IceIcons.Settings, "Settings", { route = Route.Settings })
                        }
                        EmptyState(
                            IceIcons.Note, "No local music found",
                            "Add audio files to this device, then rescan. ICE works completely offline.",
                            actionLabel = "Rescan library",
                            onAction = { scope.launch { loadLibrary() } }
                        )
                    }
                    route is Route.Settings -> SettingsScreen(
                        appearance = appearance,
                        systemDark = systemDark,
                        onTheme = { theme ->
                            onAppearance(
                                appearance.copy(
                                    themeId = theme,
                                    colorMode = if (theme == IceThemeId.Spotify) {
                                        ColorRenderMode.Solid
                                    } else appearance.colorMode
                                )
                            )
                        },
                        onAccent = { onAppearance(appearance.copy(accentOverride = it)) },
                        onGlass = { onAppearance(appearance.copy(glassIntensity = it)) },
                        onCorner = { onAppearance(appearance.copy(cornerScale = it)) },
                        onDynamicColor = { onAppearance(appearance.copy(dynamicColor = it)) },
                        crossfadeSeconds = crossfade,
                        onCrossfade = {
                            crossfade = it
                            IcePrefs.setCrossfadeSeconds(context, it)
                        },
                        sortMode = sortMode,
                        onSortMode = {
                            sortMode = it
                            IcePrefs.setSortMode(context, it.name)
                        },
                        albumGrid = albumGrid,
                        onAlbumGrid = {
                            albumGrid = it
                            IcePrefs.setAlbumGrid(context, it)
                        },
                        songCount = songs.size,
                        albumCount = songs.map { it.album }.distinct().size,
                        artistCount = songs.map { it.artist }.distinct().size,
                        onBack = { route = null },
                        onRescan = {
                            scope.launch { loadLibrary() }
                            status = "Rescanning library"
                        },
                        onEqualizer = { showEq = true },
                        onSleepTimer = { showSleep = true },
                        onAppearance = onAppearance,
                        songs = songs,
                        onOpenWrapped = { route = Route.Wrapped },
                        onOpenSoundSearch = { route = Route.SoundSearch },
                        onOpenPreservation = { route = Route.Preservation },
                        onOpenLibraryHealth = { route = Route.LibraryHealth },
                        onOpenLibraryFilters = { route = Route.LibraryFilters },
                        onOpenDuplicates = { route = Route.Duplicates },
                        onOpenArtistIntelligence = { route = Route.ArtistSettings },
                        onStatus = { status = it }
                    )
                    route is Route.Preservation -> PreservationScreen(
                        songs = songs,
                        onBack = { route = Route.Settings },
                        onLibraryChanged = { scope.launch { loadLibrary() } }
                    )
                    route is Route.LibraryHealth -> LibraryHealthScreen(
                        songs = songs,
                        playlists = playlists,
                        playlistSongs = playlistSongs,
                        onBack = { route = Route.Settings },
                        onLibraryChanged = { scope.launch { loadLibrary() } },
                        onStatus = { status = it }
                    )
                    route is Route.LibraryFilters -> LibraryFiltersScreen(
                        onBack = { route = Route.Settings },
                        onLibraryChanged = { scope.launch { loadLibrary() } },
                        onStatus = { status = it }
                    )
                    route is Route.Duplicates -> DuplicateFinderScreen(
                        songs = songs,
                        favorites = favorites,
                        playlistSongs = playlistSongs,
                        playCounts = playCounts,
                        onBack = { route = Route.Settings },
                        onLibraryChanged = { scope.launch { loadLibrary() } },
                        onStatus = { status = it }
                    )
                    route is Route.ArtistSettings -> ArtistIntelligenceSettingsScreen(
                        songs = songs,
                        onBack = { route = Route.Settings },
                        onOpenArtist = { artistId ->
                            artistReturnRoute = Route.ArtistSettings
                            route = Route.ArtistProfile(artistId)
                        }
                    )
                    route is Route.ArtistsBrowse -> ArtistsBrowseScreen(
                        profiles = artistProfiles,
                        songs = songs,
                        onBack = { route = null },
                        onOpenArtist = { artistId ->
                            artistReturnRoute = Route.ArtistsBrowse
                            route = Route.ArtistProfile(artistId)
                        }
                    )
                    route is Route.ArtistProfile -> {
                        val artistId = (route as Route.ArtistProfile).artistId
                        val profile = artistProfiles.firstOrNull { it.id == artistId }
                        if (profile == null) {
                            Column(Modifier.fillMaxSize()) {
                                Row(
                                    Modifier.fillMaxWidth()
                                        .padding(start = 14.dp, top = 52.dp)
                                ) {
                                    GlassIconButton(
                                        IceIcons.ChevronLeft, "Back",
                                        { route = artistReturnRoute }
                                    )
                                }
                                EmptyState(
                                    IceIcons.Artist, "Artist profile unavailable",
                                    "This profile is not in the library yet. " +
                                        "Scan from Settings → Artist Intelligence."
                                )
                            }
                        } else {
                            val artistSongs = remember(songs, profile.id, profile.displayName, profile.aliases) {
                                songs.filter { song ->
                                    ArtistCore.splitArtists(song.artist).any { part ->
                                        part.equals(profile.displayName, true) ||
                                            ArtistCore.artistIdFor(part) == profile.id ||
                                            profile.aliases.any {
                                                it.equals(part, true)
                                            }
                                    }
                                }.sortedWith(
                                    compareBy<Song> { it.album.lowercase() }
                                        .thenBy { it.track }
                                        .thenBy { it.title.lowercase() }
                                )
                            }
                            ArtistProfileScreen(
                                profile = profile,
                                songs = artistSongs,
                                allProfiles = artistProfiles,
                                onBack = { route = artistReturnRoute },
                                onPlaySong = { song -> onSongClick(artistSongs, song) },
                                onPlayAll = { playSongs(artistSongs, 0) },
                                onPlaySongs = { list -> playSongs(list, 0) },
                                onOpenArtist = { key ->
                                    openArtist(
                                        key,
                                        returnTo = Route.ArtistProfile(profile.id)
                                    )
                                },
                                onRefresh = {
                                    scope.launch {
                                        try {
                                            ArtistIntelligence.refresh(
                                                context, profile, artistSongs,
                                                force = true
                                            )
                                        } catch (_: Exception) {
                                            status = "Artist refresh could not finish"
                                        }
                                    }
                                },
                                onSaveEdited = { edited ->
                                    scope.launch {
                                        try {
                                            ArtistIntelligence.save(context, edited)
                                            status = "Artist profile saved"
                                        } catch (_: Exception) {
                                            status = "Artist profile could not be saved"
                                        }
                                    }
                                },
                                onMerge = { otherId ->
                                    scope.launch {
                                        try {
                                            ArtistIntelligence.mergeProfiles(
                                                context, profile.id, otherId
                                            )
                                            status = "Profiles merged into " +
                                                profile.displayName
                                        } catch (_: Exception) {
                                            status = "Profiles could not be merged"
                                        }
                                    }
                                },
                                onSplit = { newName ->
                                    scope.launch {
                                        try {
                                            ArtistIntelligence.splitProfile(
                                                context, profile, newName
                                            )
                                            status = "Split profile created for $newName"
                                        } catch (_: Exception) {
                                            status = "Profile could not be split"
                                        }
                                    }
                                },
                                onApplyReview = {
                                    scope.launch {
                                        try {
                                            ArtistIntelligence.applyReviewCandidate(
                                                context, profile, artistSongs
                                            )
                                        } catch (_: Exception) {
                                            status = "Match could not be applied"
                                        }
                                    }
                                },
                                onDismissReview = {
                                    scope.launch {
                                        try {
                                            ArtistIntelligence.dismissReview(
                                                context, profile
                                            )
                                        } catch (_: Exception) {
                                            status = "Review could not be dismissed"
                                        }
                                    }
                                },
                                actions = actions,
                                favorites = favorites,
                                currentSongId = currentSongId,
                                isPlaying = isPlaying,
                                playCounts = playCounts,
                                busy = artistBusy
                            )
                        }
                    }
                    route is Route.Wrapped -> WrappedScreen(
                        songs = songs,
                        onBack = { route = null }
                    )
                    route is Route.SoundSearch -> SoundSearchScreen(
                        songs = songs,
                        favorites = favorites,
                        onBack = { route = null },
                        onPlayLocal = { song -> playSongs(listOf(song), 0) },
                        onToggleFavorite = { toggleFavorite(it) },
                        onSearchDiscover = { query ->
                            discoverQuery = query
                            route = null
                            destination = Destination.Discover
                        },
                        onPausePlayback = {
                            val was = isPlaying
                            if (was) controller?.pause()
                            was
                        },
                        onResumePlayback = { controller?.play() },
                        onStatus = { status = it }
                    )
                    route is Route.Group -> {
                        val group = route as Route.Group
                        val groupSongs = remember(songs, group, sortMode) {
                            val filtered = when (group.category) {
                                LibraryCategory.Albums -> songs.filter { it.album == group.name }
                                    .sortedWith(compareBy<Song> { it.track }.thenBy { it.title.lowercase() })
                                LibraryCategory.Artists -> songs.filter { it.artist == group.name }
                                    .sortedWith(compareBy<Song> { it.album.lowercase() }.thenBy { it.track })
                                LibraryCategory.Folders -> songs.filter { it.folder == group.name }
                                LibraryCategory.Genres -> songs.filter { it.genre == group.name }
                                else -> songs
                            }
                            if (group.category == LibraryCategory.Folders ||
                                group.category == LibraryCategory.Genres
                            ) sortSongs(filtered, sortMode) else filtered
                        }
                        Column(Modifier.fillMaxSize()) {
                            CollectionHeader(
                                title = group.name,
                                subtitle = when (group.category) {
                                    LibraryCategory.Albums -> {
                                        val first = groupSongs.firstOrNull()
                                        listOfNotNull(
                                            first?.artist,
                                            first?.year?.takeIf { it > 0 }?.toString(),
                                            "${groupSongs.size} tracks"
                                        ).joinToString(" · ")
                                    }
                                    LibraryCategory.Artists ->
                                        "${groupSongs.size} songs · ${groupSongs.map { it.album }.distinct().size} albums"
                                    else -> "${groupSongs.size} songs"
                                },
                                artwork = {
                                    if (group.category == LibraryCategory.Artists) {
                                        Box(Modifier.size(92.dp).clip(CircleShape)) {
                                            Artwork(groupSongs.firstOrNull(), 92.dp, corner = 999.dp, showBorder = false)
                                        }
                                    } else {
                                        Artwork(groupSongs.firstOrNull(), 92.dp, corner = 20.dp)
                                    }
                                },
                                onBack = { route = null }
                            )
                            if (group.category == LibraryCategory.Artists) {
                                Row(
                                    Modifier.fillMaxWidth()
                                        .padding(horizontal = 18.dp, vertical = 6.dp)
                                ) {
                                    IceButton(
                                        "View artist profile",
                                        {
                                            val existing =
                                                findArtistProfile(group.name)
                                            if (existing != null) {
                                                artistReturnRoute = group
                                                route = Route.ArtistProfile(
                                                    existing.id
                                                )
                                            } else {
                                                // Profiles sync with the
                                                // library; create on demand.
                                                scope.launch {
                                                    try {
                                                        ArtistIntelligence
                                                            .syncFromLibrary(
                                                                context, songs
                                                            )
                                                    } catch (_: Exception) {
                                                    }
                                                    val created =
                                                        findArtistProfile(
                                                            group.name
                                                        )
                                                    if (created != null) {
                                                        artistReturnRoute = group
                                                        route = Route.ArtistProfile(
                                                            created.id
                                                        )
                                                    } else {
                                                        status =
                                                            "No artist profile " +
                                                                "for ${group.name} yet"
                                                    }
                                                }
                                            }
                                        },
                                        icon = IceIcons.Artist,
                                        primary = false
                                    )
                                }
                            }
                            SongListContent(
                                songs = groupSongs,
                                favorites = favorites,
                                currentSongId = currentSongId,
                                isPlaying = isPlaying,
                                actions = actions,
                                batch = batch,
                                onSongClick = ::onSongClick
                            )
                        }
                    }
                    route is Route.PlaylistDetail -> {
                        val playlistId = (route as Route.PlaylistDetail).id
                        val playlist = playlists.firstOrNull { it.id == playlistId }
                        val byId = songs.associateBy { it.id }
                        val entries = playlistSongs.filter { it.playlistId == playlistId }
                            .sortedBy { it.position }
                        val list = entries.mapNotNull { byId[it.songId] }
                        if (playlist == null) {
                            LaunchedEffect(Unit) { route = null }
                        } else {
                            Column(Modifier.fillMaxSize()) {
                                PlaylistHeader(
                                    title = playlist.name,
                                    songs = list,
                                    currentSongId = currentSongId,
                                    onBack = { route = null },
                                    trailing = {
                                        Row {
                                            GlassIconButton(IceIcons.Edit, "Rename playlist", { renamePlaylist = playlist })
                                            Spacer(Modifier.width(9.dp))
                                            GlassIconButton(IceIcons.Copy, "Duplicate playlist", {
                                                scope.launch {
                                                    val newId = withContext(Dispatchers.IO) {
                                                        val id = dao.createPlaylist(
                                                            PlaylistEntity(name = "${playlist.name} copy")
                                                        )
                                                        entries.forEachIndexed { index, entry ->
                                                            dao.addPlaylistSong(
                                                                PlaylistSongEntity(id, entry.songId, index)
                                                            )
                                                        }
                                                        id
                                                    }
                                                    playlists = (playlists + PlaylistEntity(newId, "${playlist.name} copy"))
                                                        .sortedBy { it.name.lowercase() }
                                                    playlistSongs = playlistSongs + entries.mapIndexed { index, entry ->
                                                        PlaylistSongEntity(newId, entry.songId, index)
                                                    }
                                                    status = "Playlist duplicated"
                                                }
                                            })
                                            Spacer(Modifier.width(9.dp))
                                            GlassIconButton(
                                                IceIcons.Trash, "Delete playlist",
                                                { deletePlaylist = playlist },
                                                tint = tokens.danger
                                            )
                                        }
                                    }
                                )
                                SongListContent(
                                    songs = list,
                                    favorites = favorites,
                                    currentSongId = currentSongId,
                                    isPlaying = isPlaying,
                                    actions = actions.copy(
                                        onRemoveFromPlaylist = { song ->
                                            scope.launch {
                                                withContext(Dispatchers.IO) {
                                                    dao.removePlaylistSong(playlistId, song.id)
                                                }
                                                playlistSongs = playlistSongs.filterNot {
                                                    it.playlistId == playlistId && it.songId == song.id
                                                }
                                                status = "Removed from playlist"
                                            }
                                        }
                                    ),
                                    batch = batch,
                                    onSongClick = ::onSongClick,
                                    emptyTitle = "This playlist is empty",
                                    emptyMessage = "Add songs from any song menu, then arrange them here.",
                                    reorder = { from, to ->
                                        if (to in list.indices) {
                                            val reordered = list.toMutableList().apply {
                                                add(to, removeAt(from))
                                            }
                                            val newEntries = reordered.mapIndexed { index, song ->
                                                PlaylistSongEntity(playlistId, song.id, index)
                                            }
                                            playlistSongs = playlistSongs.filterNot {
                                                it.playlistId == playlistId
                                            } + newEntries
                                            scope.launch(Dispatchers.IO) {
                                                newEntries.forEach {
                                                    dao.updatePlaylistPosition(it.playlistId, it.songId, it.position)
                                                }
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }
                    else -> when (destination) {
                        Destination.Home -> HomeScreen(
                            songs = songs,
                            favorites = favorites,
                            playlists = playlists,
                            playlistSongs = playlistSongs,
                            historyIds = historyIds,
                            playCounts = playCounts,
                            currentSongId = currentSongId,
                            isPlaying = isPlaying,
                            actions = actions,
                            onPlayList = { list, index, shuffleOn -> playSongs(list, index, shuffleOn) },
                            onSongClick = ::onSongClick,
                            onOpenAlbum = { route = Route.Group(LibraryCategory.Albums, it) },
                            onOpenArtist = { openArtist(it) },
                            onOpenPlaylist = { route = Route.PlaylistDetail(it) },
                            onSearch = { destination = Destination.Search },
                            onSettings = { route = Route.Settings },
                            onSeeLibrary = {
                                libraryCategory = it
                                destination = Destination.Library
                            },
                            onSeePlaylists = { destination = Destination.Playlists },
                            onOpenWrapped = { route = Route.Wrapped },
                            onOpenSoundSearch = { route = Route.SoundSearch }
                        )
                        Destination.Library -> LibraryScreen(
                            songs = songs,
                            favorites = favorites,
                            category = libraryCategory,
                            onCategory = { libraryCategory = it },
                            sortMode = sortMode,
                            onSortMode = {
                                sortMode = it
                                IcePrefs.setSortMode(context, it.name)
                            },
                            albumGrid = albumGrid,
                            onAlbumGrid = {
                                albumGrid = it
                                IcePrefs.setAlbumGrid(context, it)
                            },
                            currentSongId = currentSongId,
                            isPlaying = isPlaying,
                            actions = actions,
                            batch = batch,
                            onSongClick = ::onSongClick,
                            onOpenGroup = { category, name -> route = Route.Group(category, name) },
                            onSettings = { route = Route.Settings },
                            onOpenArtistProfiles = { route = Route.ArtistsBrowse }
                        )
                        Destination.Search -> SearchScreen(
                            songs = songs,
                            favorites = favorites,
                            recentSearches = recentSearches,
                            currentSongId = currentSongId,
                            isPlaying = isPlaying,
                            actions = actions,
                            batch = batch,
                            onSongClick = ::onSongClick,
                            onOpenAlbum = { route = Route.Group(LibraryCategory.Albums, it) },
                            onOpenArtist = { openArtist(it) },
                            onCommitSearch = {
                                IcePrefs.addRecentSearch(context, it)
                                recentSearches = IcePrefs.recentSearches(context)
                            },
                            onClearRecents = {
                                IcePrefs.clearRecentSearches(context)
                                recentSearches = emptyList()
                            },
                            onSettings = { route = Route.Settings },
                            onOpenSoundSearch = { route = Route.SoundSearch }
                        )
                        Destination.Video -> VideoLibraryScreen()
                        Destination.Discover -> DiscoverScreen(
                            initialQuery = discoverQuery,
                            onSettings = { route = Route.Settings },
                            onPreviewStart = { if (isPlaying) controller?.pause() },
                            onImport = { route = Route.Import(null, null) }
                        )
                        Destination.Playlists -> PlaylistsScreen(
                            playlists = playlists,
                            playlistSongs = playlistSongs,
                            songs = songs,
                            onOpen = { route = Route.PlaylistDetail(it) },
                            onCreate = {
                                createPlaylistPending = null
                                showCreatePlaylist = true
                            },
                            onRename = { renamePlaylist = it },
                            onDuplicate = { playlist ->
                                val entries = playlistSongs.filter { it.playlistId == playlist.id }
                                    .sortedBy { it.position }
                                scope.launch {
                                    val newId = withContext(Dispatchers.IO) {
                                        val id = dao.createPlaylist(
                                            PlaylistEntity(name = "${playlist.name} copy")
                                        )
                                        entries.forEachIndexed { index, entry ->
                                            dao.addPlaylistSong(PlaylistSongEntity(id, entry.songId, index))
                                        }
                                        id
                                    }
                                    playlists = (playlists + PlaylistEntity(newId, "${playlist.name} copy"))
                                        .sortedBy { it.name.lowercase() }
                                    playlistSongs = playlistSongs + entries.mapIndexed { index, entry ->
                                        PlaylistSongEntity(newId, entry.songId, index)
                                    }
                                    status = "Playlist duplicated"
                                }
                            },
                            onDelete = { deletePlaylist = it },
                            onSettings = { route = Route.Settings },
                            favorites = favorites,
                            playCounts = playCounts,
                            onPlaySongs = { list, shuffle ->
                                playSongs(list, 0, shuffle)
                            },
                            onQueueSongs = { list ->
                                val c = controller
                                if (c == null || list.isEmpty()) {
                                    status = "Player is still connecting"
                                } else {
                                    c.addMediaItems(list.map { song ->
                                        song.toMediaItem(
                                            ArtworkEngine.notificationArtworkUri(context, song)
                                        )
                                    })
                                    status = "${list.size} songs added to queue"
                                }
                            },
                            onLibraryChanged = { scope.launch { loadLibrary() } },
                            onStatus = { status = it }
                        )
                    }
                }
            }

            if (status != null) {
                GlassSurface(
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                        .padding(horizontal = 18.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(999.dp),
                    strong = true
                ) {
                    Text(
                        status ?: "",
                        style = IceType.label,
                        color = tokens.accent,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp)
                    )
                }
            }

            if (currentTitle.isNotEmpty() && !expanded) {
                Spacer(Modifier.height(8.dp))
                MiniPlayer(
                    title = currentTitle,
                    artist = currentArtist,
                    song = currentSong,
                    isPlaying = isPlaying,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    onExpand = { expanded = true },
                    onPlayPause = { if (isPlaying) controller?.pause() else controller?.play() },
                    onNext = { controller?.seekToNextMediaItem() }
                )
            }
            Spacer(Modifier.height(10.dp))
            FloatingNavBar(
                destination = destination,
                onDestination = {
                    destination = it
                    route = null
                }
            )
            Spacer(Modifier.navigationBarsPadding().height(10.dp))
        }

        AnimatedVisibility(
            visible = expanded && currentTitle.isNotEmpty(),
            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { it }) + fadeOut()
        ) {
            NowPlayingScreen(
                title = currentTitle,
                artist = currentArtist,
                album = currentAlbum,
                song = currentSong,
                isPlaying = isPlaying,
                positionMs = positionMs,
                durationMs = durationMs,
                shuffle = shuffle,
                repeatMode = repeatMode,
                isFavorite = currentSongId != null && currentSongId in favorites,
                appearance = appearance,
                onClose = { expanded = false },
                onPlayPause = { if (isPlaying) controller?.pause() else controller?.play() },
                onNext = { controller?.seekToNextMediaItem() },
                onPrevious = { controller?.seekToPreviousMediaItem() },
                onSeek = { controller?.seekTo(it) },
                onToggleShuffle = {
                    val c = controller ?: return@NowPlayingScreen
                    c.shuffleModeEnabled = !c.shuffleModeEnabled
                },
                onCycleRepeat = {
                    val c = controller ?: return@NowPlayingScreen
                    c.repeatMode = when (c.repeatMode) {
                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    }
                },
                onToggleFavorite = { currentSong?.let { toggleFavorite(it) } },
                onQueue = { showQueue = true },
                onLyrics = { lyricsSong = currentSong },
                onEqualizer = { showEq = true },
                onSleep = { showSleep = true },
                onShare = { currentSong?.let { shareSong(it) } },
                onSpeed = { showSpeed = true },
                onViewArtist = {
                    if (currentArtist.isNotBlank()) {
                        expanded = false
                        openArtist(currentArtist)
                    }
                }
            )
        }
    }

    if (showQueue) {
        QueueSheet(
            queue = queue,
            currentIndex = queueIndex,
            onDismiss = { showQueue = false },
            onPlayIndex = { index ->
                controller?.seekTo(index, 0L)
                controller?.play()
            },
            onMove = { from, to ->
                if (to in queue.indices) controller?.moveMediaItem(from, to)
            },
            onRemove = { index -> controller?.removeMediaItem(index) },
            onClearUpcoming = {
                val c = controller
                if (c != null) {
                    for (i in c.mediaItemCount - 1 downTo c.currentMediaItemIndex + 1) {
                        c.removeMediaItem(i)
                    }
                    status = "Upcoming queue cleared"
                }
            },
            onShuffleQueue = {
                val c = controller
                if (c != null && c.mediaItemCount > 1) {
                    val upcoming = (c.currentMediaItemIndex + 1 until c.mediaItemCount)
                        .map { c.getMediaItemAt(it) }.shuffled()
                    for (i in c.mediaItemCount - 1 downTo c.currentMediaItemIndex + 1) {
                        c.removeMediaItem(i)
                    }
                    c.addMediaItems(upcoming)
                    status = "Queue shuffled"
                }
            },
            onSaveAsPlaylist = {
                showQueue = false
                saveQueueAsPlaylist = true
            }
        )
    }

    if (saveQueueAsPlaylist) {
        TextInputSheet(
            title = "Save queue as playlist",
            label = "Playlist name",
            confirmLabel = "Save playlist",
            onDismiss = { saveQueueAsPlaylist = false },
            onConfirm = { name ->
                val queueSongs = queue.mapNotNull { it.song }.distinctBy { it.id }
                saveQueueAsPlaylist = false
                scope.launch {
                    try {
                        val id = withContext(Dispatchers.IO) {
                            val newId = dao.createPlaylist(PlaylistEntity(name = name))
                            queueSongs.forEachIndexed { index, song ->
                                dao.addPlaylistSong(PlaylistSongEntity(newId, song.id, index))
                            }
                            newId
                        }
                        playlists = (playlists + PlaylistEntity(id, name))
                            .sortedBy { it.name.lowercase() }
                        playlistSongs = playlistSongs + queueSongs.mapIndexed { index, song ->
                            PlaylistSongEntity(id, song.id, index)
                        }
                        status = "Queue saved as $name"
                    } catch (_: Exception) {
                        status = "Could not save playlist"
                    }
                }
            }
        )
    }

    if (showEq) EqualizerSheet(onDismiss = { showEq = false })

    if (showSleep) {
        SleepTimerSheet(
            remainingMs = (IcePrefs.sleepTimerEnd(context) - System.currentTimeMillis())
                .coerceAtLeast(0L),
            hasCurrentTrack = currentTitle.isNotEmpty() && durationMs > positionMs,
            onDismiss = { showSleep = false },
            onPick = { minutes ->
                PlaybackService.instance?.setSleepTimer(minutes)
                    ?: IcePrefs.setSleepTimerEnd(
                        context,
                        if (minutes <= 0) 0L else System.currentTimeMillis() + minutes * 60_000L
                    )
                showSleep = false
                status = if (minutes <= 0) "Sleep timer off" else "Sleep timer: $minutes min"
            },
            onEndOfTrack = {
                val remaining = (durationMs - positionMs).coerceAtLeast(1000L)
                IcePrefs.setSleepTimerEnd(context, System.currentTimeMillis() + remaining)
                showSleep = false
                status = "Stopping at end of track"
            }
        )
    }

    if (showSpeed) {
        SpeedSheet(
            speed = speed,
            onDismiss = { showSpeed = false },
            onPick = {
                speed = it
                IcePrefs.setPlaybackSpeed(context, it)
                controller?.setPlaybackSpeed(it)
            }
        )
    }

    lyricsSong?.let { song ->
        LyricsSheet(
            song = song,
            positionMs = if (song.id == currentSongId) positionMs else 0L,
            isCurrent = song.id == currentSongId,
            dynamicColor = appearance.dynamicColor,
            onDismiss = { lyricsSong = null },
            onSeek = { controller?.seekTo(it) }
        )
    }

    editSong?.let { song ->
        TagEditorSheet(
            song = song,
            onDismiss = { editSong = null },
            onWritten = { updated, message ->
                // File tags are now the truth; keep the ICE override in
                // sync so a library rescan cannot resurrect old values.
                scope.launch {
                    withContext(Dispatchers.IO) {
                        dao.saveMetadataOverride(
                            MetadataOverrideEntity(
                                updated.id, updated.title,
                                updated.artist, updated.album
                            )
                        )
                    }
                    songs = songs.map { if (it.id == updated.id) updated else it }
                    editSong = null
                    status = message
                }
            },
            onSaveIceOnly = { title, artist, album ->
                scope.launch {
                    withContext(Dispatchers.IO) {
                        dao.saveMetadataOverride(MetadataOverrideEntity(song.id, title, artist, album))
                        MusicRepository.updateMediaStoreMetadata(context, song, title, artist, album)
                    }
                    songs = songs.map {
                        if (it.id == song.id) it.copy(title = title, artist = artist, album = album) else it
                    }
                    editSong = null
                    status = "Metadata saved in ICE only"
                }
            }
        )
    }

    detailsSong?.let { song ->
        DetailsSheet(
            song = song,
            onDismiss = { detailsSong = null },
            onEditTags = {
                detailsSong = null
                editSong = song
            }
        )
    }

    playlistPickerSongs?.let { toAdd ->
        PlaylistPickerSheet(
            playlists = playlists,
            onDismiss = { playlistPickerSongs = null },
            onPick = { playlist ->
                playlistPickerSongs = null
                addSongsToPlaylist(playlist, toAdd)
            },
            onCreate = {
                playlistPickerSongs = null
                createPlaylistPending = toAdd
                showCreatePlaylist = true
            }
        )
    }

    if (showCreatePlaylist) {
        TextInputSheet(
            title = "New playlist",
            label = "Playlist name",
            confirmLabel = "Create playlist",
            onDismiss = {
                showCreatePlaylist = false
                createPlaylistPending = null
            },
            onConfirm = { name ->
                scope.launch {
                    try {
                        val id = withContext(Dispatchers.IO) {
                            dao.createPlaylist(PlaylistEntity(name = name))
                        }
                        val playlist = PlaylistEntity(id = id, name = name)
                        playlists = (playlists + playlist).sortedBy { it.name.lowercase() }
                        showCreatePlaylist = false
                        val pending = createPlaylistPending
                        createPlaylistPending = null
                        if (!pending.isNullOrEmpty()) addSongsToPlaylist(playlist, pending)
                        else status = "Playlist created"
                    } catch (_: Exception) {
                        status = "Could not create playlist"
                    }
                }
            }
        )
    }

    renamePlaylist?.let { playlist ->
        TextInputSheet(
            title = "Rename playlist",
            label = "Playlist name",
            initial = playlist.name,
            confirmLabel = "Rename",
            onDismiss = { renamePlaylist = null },
            onConfirm = { name ->
                scope.launch {
                    withContext(Dispatchers.IO) { dao.renamePlaylist(playlist.id, name) }
                    playlists = playlists.map {
                        if (it.id == playlist.id) it.copy(name = name) else it
                    }.sortedBy { it.name.lowercase() }
                    renamePlaylist = null
                    status = "Playlist renamed"
                }
            }
        )
    }

    deletePlaylist?.let { playlist ->
        ConfirmSheet(
            title = "Delete playlist?",
            message = "\"${playlist.name}\" will be deleted. The songs themselves stay in your library.",
            confirmLabel = "Delete",
            onDismiss = { deletePlaylist = null },
            onConfirm = {
                scope.launch {
                    withContext(Dispatchers.IO) {
                        dao.clearPlaylistSongs(playlist.id)
                        dao.deletePlaylist(playlist.id)
                    }
                    playlists = playlists.filter { it.id != playlist.id }
                    playlistSongs = playlistSongs.filter { it.playlistId != playlist.id }
                    if ((route as? Route.PlaylistDetail)?.id == playlist.id) route = null
                    deletePlaylist = null
                    status = "Playlist deleted"
                }
            }
        )
    }
    }
}

@Composable
private fun FloatingNavBar(
    destination: Destination,
    onDestination: (Destination) -> Unit
) {
    val tokens = LocalIce.current
    GlassSurface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        shape = RoundedCornerShape(tokens.radius(28.dp)),
        strong = true
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            Destination.entries.forEach { item ->
                val selected = destination == item
                val icon = when (item) {
                    Destination.Home -> IceIcons.Home
                    Destination.Library -> IceIcons.Library
                    Destination.Search -> IceIcons.Search
                    Destination.Discover -> IceIcons.Discover
                    Destination.Video -> IceIcons.Library
                    Destination.Playlists -> IceIcons.Playlists
                }
                Column(
                    Modifier.weight(1f)
                        .clip(RoundedCornerShape(tokens.radius(20.dp)))
                        .background(if (selected) tokens.accent.copy(alpha = 0.14f) else Color.Transparent)
                        .clickable(role = Role.Tab) { onDestination(item) }
                        .padding(vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        icon,
                        contentDescription = item.label,
                        tint = if (selected) tokens.accent else tokens.textSecondary,
                        modifier = Modifier.size(23.dp)
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        item.label,
                        style = IceType.caption.copy(
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        ),
                        color = if (selected) tokens.accent else tokens.textSecondary
                    )
                }
            }
        }
    }
}

private data class LoadedLibrary(
    val songs: List<Song>,
    val favorites: Set<Long>,
    val playlists: List<PlaylistEntity>,
    val playlistSongs: List<PlaylistSongEntity>
)

private fun displayName(context: Context, uri: Uri): String {
    try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0)
                    if (!name.isNullOrBlank()) {
                        return name.substringBeforeLast('.', name)
                    }
                }
            }
    } catch (_: Exception) {}
    return uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')
        ?.ifBlank { null } ?: "Local file"
}
