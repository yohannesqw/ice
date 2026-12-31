package com.pro.ice.soundsearch

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pro.ice.Artwork
import com.pro.ice.EmptyState
import com.pro.ice.GlassIconButton
import com.pro.ice.GlassSurface
import com.pro.ice.IceButton
import com.pro.ice.IceChip
import com.pro.ice.IceDatabase
import com.pro.ice.IceIcons
import com.pro.ice.IceTextField
import com.pro.ice.IceType
import com.pro.ice.LocalIce
import com.pro.ice.RecognitionHistoryEntity
import com.pro.ice.SectionHeader
import com.pro.ice.Song
import com.pro.ice.formatDuration
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

// ---------------------------------------------------------------------------
// ICE Sound Search UI (v2.11)
//
// Nearby-music and hum/sing recognition against a provider the user
// configures themselves (ACRCloud ambient + humming projects, or a proxy).
// Nothing here fakes a result: without configured credentials the screen
// says so and routes to Settings. Audio is captured only after an explicit
// start, sent over HTTPS to the configured provider, and never saved.
// ---------------------------------------------------------------------------

/** Internal navigation states for the Sound Search screen. */
private sealed interface SsState {
    data object Home : SsState
    data class Listening(val mode: RecognitionMode) : SsState
    data class Processing(val mode: RecognitionMode) : SsState
    data class Result(
        val candidates: List<RecognitionCandidate>,
        val mode: RecognitionMode,
        val note: String? = null,
        val fromHistory: Boolean = false
    ) : SsState
    data object History : SsState
    data object Settings : SsState
    data class Error(
        val message: String,
        val mode: RecognitionMode,
        val kindName: String? = null,
        val isNoMatch: Boolean = false
    ) : SsState
}

/** Prefs keys for persisted provider statuses. */
private const val STATUS_AMBIENT = "ambient"
private const val STATUS_HUMMING = "humming"
private const val STATUS_PROXY = "proxy"

/** Minimum usable recording length per mode, in seconds. */
private fun minSecondsFor(mode: RecognitionMode): Double =
    if (mode == RecognitionMode.Hum) 8.0 else 4.0

private fun modeLabel(mode: RecognitionMode): String =
    if (mode == RecognitionMode.Hum) "Hum or sing" else "Nearby"

private fun modeStoredValue(mode: RecognitionMode): String =
    if (mode == RecognitionMode.Hum) "hum" else "nearby"

private fun modeFromStored(value: String): RecognitionMode =
    if (value.equals("hum", ignoreCase = true) ||
        value.equals("humming", ignoreCase = true)
    ) RecognitionMode.Hum else RecognitionMode.Nearby

private fun providerLabel(provider: ProviderId): String = when (provider) {
    ProviderId.AcrCloud -> "ACRCloud"
    ProviderId.ShazamKit -> "ShazamKit"
    ProviderId.Proxy -> "Proxy"
}

private fun statusLabel(status: ProviderStatus): String = when (status) {
    ProviderStatus.NotConfigured -> "Not configured"
    ProviderStatus.ConfiguredUnverified -> "Configured — not tested yet"
    ProviderStatus.Connected -> "Connected"
    ProviderStatus.AuthError -> "Authentication error"
    ProviderStatus.QuotaExhausted -> "Quota exhausted"
    ProviderStatus.Unavailable -> "Unavailable"
}

/**
 * ICE Sound Search screen. [onPausePlayback] returns whether playback was
 * actually playing (and pauses it); [onResumePlayback] is then called when
 * listening finishes, is cancelled, or fails.
 */
@Composable
fun SoundSearchScreen(
    songs: List<Song>,
    favorites: Set<Long>,
    onBack: () -> Unit,
    onPlayLocal: (Song) -> Unit,
    onToggleFavorite: (Song) -> Unit,
    onSearchDiscover: (String) -> Unit,
    onPausePlayback: () -> Boolean,
    onResumePlayback: () -> Unit,
    onStatus: (String) -> Unit
) {
    val context = LocalContext.current
    val tokens = LocalIce.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val dao = remember { IceDatabase.get(context).dao() }

    var settings by remember { mutableStateOf(SoundSearchPrefs.load(context)) }
    var config by remember { mutableStateOf(SecureConfigStore.load(context)) }
    val manager = remember {
        RecognitionProviderManager(
            config = { config },
            preferred = { settings.preferredProvider }
        )
    }
    val captureManager = remember { AudioCaptureManager() }

    var state by remember { mutableStateOf<SsState>(SsState.Home) }
    var history by remember { mutableStateOf<List<RecognitionHistoryEntity>>(emptyList()) }
    var ambientStatus by remember {
        mutableStateOf(SoundSearchPrefs.status(context, STATUS_AMBIENT))
    }
    var hummingStatus by remember {
        mutableStateOf(SoundSearchPrefs.status(context, STATUS_HUMMING))
    }
    var proxyStatus by remember {
        mutableStateOf(SoundSearchPrefs.status(context, STATUS_PROXY))
    }

    // Live listening session bookkeeping.
    val amplitudes = remember { mutableStateListOf<Float>() }
    var progress by remember { mutableFloatStateOf(0f) }
    var captureJob by remember { mutableStateOf<Job?>(null) }
    var sessionId by remember { mutableIntStateOf(0) }
    var wasPlaying by remember { mutableStateOf(false) }
    var processingNote by remember { mutableStateOf<String?>(null) }
    var pendingMode by remember { mutableStateOf<RecognitionMode?>(null) }
    var showPrivacyDialog by remember { mutableStateOf(false) }

    fun refreshHistory() {
        scope.launch {
            history = withContext(Dispatchers.IO) {
                runCatching { dao.recognitionHistory() }.getOrDefault(emptyList())
            }
        }
    }
    LaunchedEffect(Unit) { refreshHistory() }

    fun updateSettings(updated: SoundSearchSettings) {
        settings = updated
        SoundSearchPrefs.save(context, updated)
    }

    fun resumeIfNeeded() {
        if (wasPlaying) {
            wasPlaying = false
            onResumePlayback()
        }
    }

    fun saveDiscovery(
        candidate: RecognitionCandidate,
        mode: RecognitionMode,
        local: Song?,
        announce: Boolean
    ) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    dao.insertRecognition(
                        RecognitionHistoryEntity(
                            title = candidate.title,
                            artist = candidate.artist,
                            album = candidate.album,
                            artworkUrl = candidate.artworkUrl,
                            mode = modeStoredValue(mode),
                            provider = candidate.provider,
                            timestampMs = System.currentTimeMillis(),
                            confidence = candidate.confidence,
                            externalIdsJson = JSONObject(candidate.externalIds).toString(),
                            linksJson = JSONObject(candidate.links).toString(),
                            localTrackId = local?.id
                        )
                    )
                }.isSuccess
            }
            if (ok) {
                // v2.13: keep recognition history in permanent storage too.
                com.pro.ice.PermanentMusicMetadataManager
                    .scheduleLibrarySync(context)
                refreshHistory()
                if (announce) onStatus("Discovery saved to history")
            } else if (announce) {
                onStatus("Could not save this discovery")
            }
        }
    }

    fun bestLocalMatch(candidate: RecognitionCandidate): Song? {
        var best: Song? = null
        var bestScore = 0.0
        for (song in songs) {
            val score = LibraryMatcher.matchScore(
                candidate.title, candidate.artist, song.title, song.artist
            )
            if (score > bestScore) {
                bestScore = score
                best = song
            }
        }
        return if (bestScore >= 0.72) best else null
    }

    fun beginListening(mode: RecognitionMode) {
        val mySession = ++sessionId
        amplitudes.clear()
        progress = 0f
        processingNote = null
        wasPlaying = onPausePlayback()
        state = SsState.Listening(mode)
        val durationSeconds =
            if (mode == RecognitionMode.Hum) settings.humSeconds else settings.nearbySeconds
        captureJob = scope.launch {
            try {
                val capture = captureManager.capture(
                    durationSeconds,
                    { amplitude ->
                        amplitudes.add(amplitude.toFloat().coerceIn(0f, 1f))
                        while (amplitudes.size > 56) amplitudes.removeAt(0)
                    },
                    { fraction -> progress = fraction.toFloat().coerceIn(0f, 1f) }
                )
                if (mySession != sessionId) return@launch
                if (capture == null) {
                    resumeIfNeeded()
                    state = SsState.Error(
                        "No audio was captured. Check the microphone and try again.",
                        mode
                    )
                    return@launch
                }
                val validation = withContext(Dispatchers.Default) {
                    AudioValidator.validate(
                        capture.pcm, capture.sampleRate, minSecondsFor(mode)
                    )
                }
                if (mySession != sessionId) return@launch
                when (validation.quality) {
                    AudioQuality.Silence, AudioQuality.TooShort -> {
                        resumeIfNeeded()
                        state = SsState.Error(validation.message, mode)
                        return@launch
                    }
                    AudioQuality.TooQuiet, AudioQuality.Clipping, AudioQuality.Noisy ->
                        processingNote = validation.message
                    AudioQuality.Ok -> processingNote = null
                }
                state = SsState.Processing(mode)
                val wav = withContext(Dispatchers.Default) {
                    WavEncoder.encode(
                        AudioValidator.normalizeIfQuiet(capture.pcm),
                        capture.sampleRate
                    )
                }
                val result = withContext(Dispatchers.IO) { manager.identify(wav, mode) }
                if (mySession != sessionId) return@launch
                resumeIfNeeded()
                when (result) {
                    is RecognitionResult.Success -> {
                        if (result.candidates.isEmpty()) {
                            state = SsState.Error(
                                "No match found. Try again closer to the music.",
                                mode, isNoMatch = true
                            )
                        } else {
                            if (settings.haptics) {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                            val top = result.candidates.first()
                            state = SsState.Result(
                                candidates = result.candidates,
                                mode = mode,
                                note = processingNote
                            )
                            if (settings.historyEnabled && settings.autoSaveHistory) {
                                saveDiscovery(top, mode, bestLocalMatch(top), announce = false)
                            }
                        }
                    }
                    is RecognitionResult.NoMatch ->
                        state = SsState.Error(result.message, mode, isNoMatch = true)
                    is RecognitionResult.Failure ->
                        state = SsState.Error(
                            result.message, mode, kindName = result.kind.name
                        )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: CaptureException) {
                if (mySession != sessionId) return@launch
                resumeIfNeeded()
                state = SsState.Error(
                    e.message ?: "Microphone capture failed. Please try again.", mode
                )
            } catch (e: Exception) {
                if (mySession != sessionId) return@launch
                resumeIfNeeded()
                state = SsState.Error(
                    e.message ?: "Recognition failed. Please try again.", mode
                )
            }
        }
    }

    fun cancelListening() {
        sessionId++
        captureManager.cancel()
        captureJob?.cancel()
        captureJob = null
        resumeIfNeeded()
        state = SsState.Home
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val mode = pendingMode ?: settings.defaultMode
        pendingMode = null
        if (granted) {
            beginListening(mode)
        } else {
            state = SsState.Error(
                "Microphone permission is needed for Sound Search. " +
                    "ICE only records while you are actively listening for a song — " +
                    "never in the background. Grant access and try again.",
                mode,
                kindName = "Permission"
            )
        }
    }

    fun startMode(mode: RecognitionMode) {
        if (manager.available(mode) == null) {
            onStatus(
                "Sound Search is not configured for ${modeLabel(mode)} yet. " +
                    "Add your provider credentials to continue."
            )
            state = SsState.Settings
            return
        }
        if (!settings.privacyAcknowledged) {
            pendingMode = mode
            showPrivacyDialog = true
            return
        }
        if (!hasMicPermission(context)) {
            pendingMode = mode
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        beginListening(mode)
    }

    fun openHistoryEntry(entry: RecognitionHistoryEntity) {
        val candidate = RecognitionCandidate(
            title = entry.title,
            artist = entry.artist,
            album = entry.album,
            releaseDate = null,
            artworkUrl = entry.artworkUrl,
            confidence = entry.confidence,
            provider = entry.provider,
            externalIds = parseStringMap(entry.externalIdsJson),
            links = parseStringMap(entry.linksJson),
            durationMs = null
        )
        state = SsState.Result(
            candidates = listOf(candidate),
            mode = modeFromStored(entry.mode),
            fromHistory = true
        )
    }

    BackHandler(enabled = state !is SsState.Home) {
        when (state) {
            is SsState.Listening, is SsState.Processing -> cancelListening()
            else -> state = SsState.Home
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(tokens.background)
    ) {
        when (val current = state) {
            SsState.Home -> HomeContent(
                settings = settings,
                providerAvailable = manager.available(settings.defaultMode) != null,
                recent = history.take(5),
                songs = songs,
                onBack = onBack,
                onOpenSettings = { state = SsState.Settings },
                onStartMode = ::startMode,
                onOpenHistory = { state = SsState.History },
                onOpenEntry = ::openHistoryEntry
            )
            is SsState.Listening -> ListeningContent(
                mode = current.mode,
                durationSeconds = if (current.mode == RecognitionMode.Hum) {
                    settings.humSeconds
                } else {
                    settings.nearbySeconds
                },
                amplitudes = amplitudes,
                progress = progress,
                visualization = settings.visualization,
                onCancel = ::cancelListening
            )
            is SsState.Processing -> ProcessingContent(
                mode = current.mode,
                note = processingNote,
                onCancel = ::cancelListening
            )
            is SsState.Result -> ResultContent(
                candidates = current.candidates,
                mode = current.mode,
                note = current.note,
                fromHistory = current.fromHistory,
                autoSaved = settings.historyEnabled && settings.autoSaveHistory &&
                    !current.fromHistory,
                historyEnabled = settings.historyEnabled,
                songs = songs,
                favorites = favorites,
                bestLocalMatch = ::bestLocalMatch,
                onBack = { state = SsState.Home },
                onPlayLocal = onPlayLocal,
                onToggleFavorite = onToggleFavorite,
                onSearchDiscover = onSearchDiscover,
                onSave = { candidate, local ->
                    saveDiscovery(candidate, current.mode, local, announce = true)
                },
                onTryAgain = { startMode(current.mode) },
                onStatus = onStatus
            )
            SsState.History -> HistoryContent(
                history = history,
                songs = songs,
                onBack = { state = SsState.Home },
                onOpenEntry = ::openHistoryEntry,
                onDelete = { entry ->
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            runCatching { dao.deleteRecognition(entry.id) }
                        }
                        refreshHistory()
                    }
                },
                onClearAll = {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            runCatching { dao.clearRecognitionHistory() }
                        }
                        refreshHistory()
                        onStatus("Recognition history cleared")
                    }
                }
            )
            SsState.Settings -> SettingsContent(
                settings = settings,
                config = config,
                ambientStatus = ambientStatus,
                hummingStatus = hummingStatus,
                proxyStatus = proxyStatus,
                onBack = { state = SsState.Home },
                onUpdateSettings = ::updateSettings,
                onSaveCredentials = { newConfig ->
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            SecureConfigStore.save(context, newConfig)
                        }
                        config = newConfig
                        val ambient = if (newConfig.ambient.isConfigured) {
                            ProviderStatus.ConfiguredUnverified
                        } else ProviderStatus.NotConfigured
                        val humming = if (newConfig.humming.isConfigured) {
                            ProviderStatus.ConfiguredUnverified
                        } else ProviderStatus.NotConfigured
                        val proxy = if (newConfig.useProxy &&
                            newConfig.proxyUrl.isNotBlank()
                        ) {
                            ProviderStatus.ConfiguredUnverified
                        } else ProviderStatus.NotConfigured
                        SoundSearchPrefs.setStatus(context, STATUS_AMBIENT, ambient)
                        SoundSearchPrefs.setStatus(context, STATUS_HUMMING, humming)
                        SoundSearchPrefs.setStatus(context, STATUS_PROXY, proxy)
                        ambientStatus = ambient
                        hummingStatus = humming
                        proxyStatus = proxy
                        onStatus("Sound Search credentials saved")
                    }
                },
                onTest = { mode, onDone ->
                    scope.launch {
                        val (provider, status) = withContext(Dispatchers.IO) {
                            manager.test(mode)
                        }
                        val key = if (mode == RecognitionMode.Hum) {
                            STATUS_HUMMING
                        } else STATUS_AMBIENT
                        SoundSearchPrefs.setStatus(context, key, status)
                        if (mode == RecognitionMode.Hum) {
                            hummingStatus = status
                        } else {
                            ambientStatus = status
                        }
                        onDone(provider, status)
                    }
                },
                onClearHistory = {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            runCatching { dao.clearRecognitionHistory() }
                        }
                        refreshHistory()
                        onStatus("Recognition history cleared")
                    }
                },
                onClearCredentials = {
                    scope.launch {
                        val cleared = withContext(Dispatchers.IO) {
                            SecureConfigStore.clear(context)
                            SecureConfigStore.load(context)
                        }
                        config = cleared
                        SoundSearchPrefs.setStatus(
                            context, STATUS_AMBIENT, ProviderStatus.NotConfigured
                        )
                        SoundSearchPrefs.setStatus(
                            context, STATUS_HUMMING, ProviderStatus.NotConfigured
                        )
                        SoundSearchPrefs.setStatus(
                            context, STATUS_PROXY, ProviderStatus.NotConfigured
                        )
                        ambientStatus = ProviderStatus.NotConfigured
                        hummingStatus = ProviderStatus.NotConfigured
                        proxyStatus = ProviderStatus.NotConfigured
                        onStatus("Sound Search credentials cleared")
                    }
                },
                onStatus = onStatus
            )
            is SsState.Error -> ErrorContent(
                message = current.message,
                mode = current.mode,
                kindName = current.kindName,
                isNoMatch = current.isNoMatch,
                onRetry = { startMode(current.mode) },
                onOpenSettings = { state = SsState.Settings },
                onBack = { state = SsState.Home }
            )
        }
    }

    if (showPrivacyDialog) {
        val mode = pendingMode ?: settings.defaultMode
        AlertDialog(
            onDismissRequest = {
                showPrivacyDialog = false
                pendingMode = null
            },
            containerColor = tokens.surface,
            title = {
                Text(
                    "Before you listen",
                    style = IceType.sectionTitle,
                    color = tokens.textPrimary
                )
            },
            text = {
                Text(
                    "ICE will record a short sample with your microphone and send it " +
                        "over HTTPS to the recognition provider you configured, only to " +
                        "identify the song. The recording is temporary — it is not saved " +
                        "on your device, and ICE never listens in the background.",
                    style = IceType.body,
                    color = tokens.textSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showPrivacyDialog = false
                    pendingMode = null
                    updateSettings(settings.copy(privacyAcknowledged = true))
                    if (!hasMicPermission(context)) {
                        pendingMode = mode
                        permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else {
                        beginListening(mode)
                    }
                }) {
                    Text("Continue", style = IceType.button, color = tokens.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showPrivacyDialog = false
                    pendingMode = null
                }) {
                    Text("Not now", style = IceType.button, color = tokens.textSecondary)
                }
            }
        )
    }
}

// ---------------------------------------------------------------------------
// Shared pieces
// ---------------------------------------------------------------------------

@Composable
private fun SsHeader(
    title: String,
    onBack: () -> Unit,
    trailing: (@Composable () -> Unit)? = null
) {
    val tokens = LocalIce.current
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        GlassIconButton(IceIcons.ChevronLeft, "Back", onBack)
        Spacer(Modifier.width(14.dp))
        Text(
            title,
            style = IceType.screenTitle,
            color = tokens.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (trailing != null) trailing()
    }
}

/** In-memory artwork cache so history rows do not refetch on recompose. */
private object RemoteArtworkCache {
    private val cache = LinkedHashMap<String, Bitmap>(32, 0.75f, true)

    @Synchronized
    fun get(url: String): Bitmap? = cache[url]

    @Synchronized
    fun put(url: String, bitmap: Bitmap) {
        cache[url] = bitmap
        while (cache.size > 32) {
            val eldest = cache.keys.firstOrNull() ?: break
            cache.remove(eldest)
        }
    }
}

private fun loadRemoteBitmap(url: String): Bitmap? {
    RemoteArtworkCache.get(url)?.let { return it }
    var connection: HttpURLConnection? = null
    return try {
        connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "ICE Sound Search")
        }
        if (connection.responseCode !in 200..299) return null
        val decoded = connection.inputStream.use { BitmapFactory.decodeStream(it) }
            ?: return null
        val bitmap = if (decoded.width > 1024 || decoded.height > 1024) {
            val scale = 1024f / maxOf(decoded.width, decoded.height)
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).roundToInt().coerceAtLeast(1),
                (decoded.height * scale).roundToInt().coerceAtLeast(1),
                true
            )
        } else decoded
        RemoteArtworkCache.put(url, bitmap)
        bitmap
    } catch (e: Exception) {
        null
    } finally {
        connection?.disconnect()
    }
}

/**
 * Remote provider artwork, loaded off the main thread. Falls back to the
 * matched local track's artwork, then to a transparent glass tile with a
 * note icon — never to invented initials or a fake cover.
 */
@Composable
private fun RemoteArtwork(
    url: String?,
    localSong: Song?,
    size: Dp,
    corner: Dp = 16.dp
) {
    val tokens = LocalIce.current
    val bitmap by produceState<Bitmap?>(initialValue = null, url) {
        value = if (url.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) { loadRemoteBitmap(url) }
        }
    }
    val shape = RoundedCornerShape(tokens.radius(corner))
    when {
        bitmap != null -> Image(
            bitmap = bitmap!!.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(size)
                .clip(shape)
                .border(
                    1.dp,
                    Brush.verticalGradient(
                        listOf(tokens.glassBorderTop, tokens.hairline, tokens.glassBorderBottom)
                    ),
                    shape
                )
        )
        localSong != null -> Artwork(song = localSong, size = size, corner = corner)
        else -> GlassSurface(shape = shape) {
            Box(Modifier.size(size), contentAlignment = Alignment.Center) {
                Icon(
                    IceIcons.Note,
                    contentDescription = null,
                    tint = tokens.textTertiary,
                    modifier = Modifier.size(size * 0.42f)
                )
            }
        }
    }
}

private fun parseStringMap(json: String): Map<String, String> = try {
    val obj = JSONObject(json)
    val result = LinkedHashMap<String, String>()
    val keys = obj.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        val value = obj.optString(key)
        if (value.isNotBlank()) result[key] = value
    }
    result
} catch (e: Exception) {
    emptyMap()
}

private fun formatHistoryDate(timestampMs: Long): String =
    SimpleDateFormat("d MMM yyyy · HH:mm", Locale.US).format(Date(timestampMs))

@Composable
private fun HistoryRow(
    entry: RecognitionHistoryEntity,
    songs: List<Song>,
    onClick: () -> Unit,
    onDelete: (() -> Unit)? = null
) {
    val tokens = LocalIce.current
    val local = remember(entry.localTrackId, songs) {
        songs.firstOrNull { it.id == entry.localTrackId }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(tokens.radius(18.dp)))
            .clickable(role = Role.Button) { onClick() }
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RemoteArtwork(url = entry.artworkUrl, localSong = local, size = 52.dp, corner = 13.dp)
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(
                entry.title,
                style = IceType.songTitle,
                color = tokens.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                entry.artist,
                style = IceType.metadata,
                color = tokens.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                "${modeLabel(modeFromStored(entry.mode))} · ${formatHistoryDate(entry.timestampMs)}",
                style = IceType.caption,
                color = tokens.textTertiary,
                maxLines = 1
            )
        }
        if (onDelete != null) {
            GlassIconButton(
                IceIcons.Trash, "Delete discovery", onDelete,
                size = 40.dp, iconSize = 18.dp, tint = tokens.danger
            )
        } else {
            Icon(
                IceIcons.ChevronRight,
                contentDescription = null,
                tint = tokens.textTertiary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Home
// ---------------------------------------------------------------------------

@Composable
private fun HomeContent(
    settings: SoundSearchSettings,
    providerAvailable: Boolean,
    recent: List<RecognitionHistoryEntity>,
    songs: List<Song>,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onStartMode: (RecognitionMode) -> Unit,
    onOpenHistory: () -> Unit,
    onOpenEntry: (RecognitionHistoryEntity) -> Unit
) {
    val tokens = LocalIce.current
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 18.dp)
    ) {
        SsHeader("ICE Sound Search", onBack) {
            GlassIconButton(IceIcons.Settings, "Sound Search settings", onOpenSettings)
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "Identify music playing around you, or hum a melody you can't name.",
            style = IceType.body,
            color = tokens.textSecondary
        )
        Spacer(Modifier.height(20.dp))

        if (!providerAvailable) {
            GlassSurface(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            IceIcons.Info,
                            contentDescription = null,
                            tint = tokens.accent,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Configuration required",
                            style = IceType.songTitle,
                            color = tokens.textPrimary
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Sound Search needs a recognition provider before it can " +
                            "identify anything. Add your own ACRCloud credentials " +
                            "(or a proxy) in settings — ICE never sends audio anywhere " +
                            "you have not configured.",
                        style = IceType.body,
                        color = tokens.textSecondary
                    )
                    Spacer(Modifier.height(14.dp))
                    IceButton(
                        "Open Sound Search settings",
                        onOpenSettings,
                        icon = IceIcons.Settings
                    )
                }
            }
            Spacer(Modifier.height(18.dp))
        }

        ModeCard(
            title = "Nearby music",
            description = "Hold your phone near the music and ICE will identify it.",
            detail = "Listens for ${settings.nearbySeconds} seconds",
            onClick = { onStartMode(RecognitionMode.Nearby) }
        )
        Spacer(Modifier.height(14.dp))
        ModeCard(
            title = "Hum or sing",
            description = "Hum, sing or whistle the melody and ICE will look for matches.",
            detail = "Listens for ${settings.humSeconds} seconds",
            onClick = { onStartMode(RecognitionMode.Hum) }
        )
        Spacer(Modifier.height(26.dp))

        SectionHeader(
            "Recent discoveries",
            actionLabel = if (recent.isNotEmpty()) "View history" else null,
            onAction = if (recent.isNotEmpty()) onOpenHistory else null
        )
        Spacer(Modifier.height(8.dp))
        if (recent.isEmpty()) {
            Text(
                "Nothing identified yet. Your discoveries will appear here.",
                style = IceType.body,
                color = tokens.textSecondary
            )
            Spacer(Modifier.height(12.dp))
            IceButton(
                "View history", onOpenHistory,
                icon = IceIcons.History, primary = false
            )
        } else {
            recent.forEach { entry ->
                HistoryRow(entry, songs, onClick = { onOpenEntry(entry) })
            }
        }
        Spacer(Modifier.height(26.dp))
        Row(verticalAlignment = Alignment.Top) {
            Icon(
                IceIcons.Info,
                contentDescription = null,
                tint = tokens.textTertiary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "Privacy: the microphone only runs while you are actively listening. " +
                    "The short sample is sent over HTTPS to the provider you configured " +
                    "and is not saved on your device.",
                style = IceType.metadata,
                color = tokens.textTertiary
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ModeCard(
    title: String,
    description: String,
    detail: String,
    onClick: () -> Unit
) {
    val tokens = LocalIce.current
    GlassSurface(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { onClick() }
    ) {
        Row(
            Modifier.padding(18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GlassSurface(shape = CircleShape) {
                Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                    Icon(
                        IceIcons.Mic,
                        contentDescription = null,
                        tint = tokens.accent,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = IceType.sectionTitle, color = tokens.textPrimary)
                Spacer(Modifier.height(3.dp))
                Text(description, style = IceType.body, color = tokens.textSecondary)
                Spacer(Modifier.height(5.dp))
                Text(detail, style = IceType.caption, color = tokens.textTertiary)
            }
            Icon(
                IceIcons.ChevronRight,
                contentDescription = null,
                tint = tokens.textTertiary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Listening / Processing / Error
// ---------------------------------------------------------------------------

@Composable
private fun ListeningContent(
    mode: RecognitionMode,
    durationSeconds: Int,
    amplitudes: List<Float>,
    progress: Float,
    visualization: Boolean,
    onCancel: () -> Unit
) {
    val tokens = LocalIce.current
    val latest = amplitudes.lastOrNull() ?: 0f
    val micScale = if (visualization && !tokens.glass.reduceAnimations) {
        1f + latest * 0.18f
    } else 1f
    val remaining = ceil(durationSeconds * (1f - progress)).toInt().coerceAtLeast(0)

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        SsHeader(
            if (mode == RecognitionMode.Hum) "Listening to you" else "Listening nearby",
            onCancel
        )
        Spacer(Modifier.height(36.dp))
        GlassSurface(
            shape = CircleShape,
            modifier = Modifier.graphicsLayer {
                scaleX = micScale
                scaleY = micScale
            }
        ) {
            Box(Modifier.size(104.dp), contentAlignment = Alignment.Center) {
                Icon(
                    IceIcons.Mic,
                    contentDescription = null,
                    tint = tokens.accent,
                    modifier = Modifier.size(46.dp)
                )
            }
        }
        Spacer(Modifier.height(22.dp))
        Text(
            if (mode == RecognitionMode.Hum) {
                "Hum, sing or whistle the melody…"
            } else {
                "Listening to the music around you…"
            },
            style = IceType.sectionTitle,
            color = tokens.textPrimary,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))
        Text(
            if (mode == RecognitionMode.Hum) {
                "Keep going for at least ${minSecondsFor(mode).toInt()} seconds. " +
                    "A clear, steady melody in a quiet place works best — " +
                    "the chorus is usually the easiest part to match."
            } else {
                "Keep your phone near the music for at least " +
                    "${minSecondsFor(mode).toInt()} seconds, and reduce other noise if you can."
            },
            style = IceType.body,
            color = tokens.textSecondary,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(28.dp))

        if (visualization) {
            val barColor = tokens.accent
            val quietColor = tokens.surfaceVariant
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .height(96.dp)
            ) {
                val slots = 56
                val gap = 3.dp.toPx()
                val barWidth = (size.width - gap * (slots - 1)) / slots
                for (i in 0 until slots) {
                    val value = amplitudes.getOrNull(i) ?: 0f
                    val barHeight = (0.06f + value.coerceIn(0f, 1f) * 0.94f) * size.height
                    drawRoundRect(
                        color = if (value > 0.02f) barColor else quietColor,
                        topLeft = Offset(
                            i * (barWidth + gap),
                            (size.height - barHeight) / 2f
                        ),
                        size = Size(barWidth, barHeight),
                        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }

        // Progress track (no shadow; token colors only).
        Box(
            Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(tokens.surfaceVariant)
        ) {
            Box(
                Modifier
                    .fillMaxWidth(progress.coerceIn(0f, 1f))
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(tokens.accent)
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "$remaining s remaining",
            style = IceType.caption,
            color = tokens.textTertiary
        )
        Spacer(Modifier.height(32.dp))
        IceButton("Cancel", onCancel, icon = IceIcons.Close, primary = false)
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ProcessingContent(
    mode: RecognitionMode,
    note: String?,
    onCancel: () -> Unit
) {
    val tokens = LocalIce.current
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        SsHeader("Identifying", onCancel)
        Spacer(Modifier.height(72.dp))
        CircularProgressIndicator(color = tokens.accent, modifier = Modifier.size(44.dp))
        Spacer(Modifier.height(24.dp))
        Text(
            if (mode == RecognitionMode.Hum) {
                "Matching your melody…"
            } else {
                "Identifying the song…"
            },
            style = IceType.sectionTitle,
            color = tokens.textPrimary,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Sending the sample securely to your configured provider.",
            style = IceType.body,
            color = tokens.textSecondary,
            textAlign = TextAlign.Center
        )
        if (!note.isNullOrBlank()) {
            Spacer(Modifier.height(14.dp))
            Text(
                note,
                style = IceType.metadata,
                color = tokens.textTertiary,
                textAlign = TextAlign.Center
            )
        }
        Spacer(Modifier.height(36.dp))
        IceButton("Cancel", onCancel, icon = IceIcons.Close, primary = false)
    }
}

@Composable
private fun ErrorContent(
    message: String,
    mode: RecognitionMode,
    kindName: String?,
    isNoMatch: Boolean,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit
) {
    val tokens = LocalIce.current
    val needsSettings = kindName != null && (
        kindName.contains("auth", ignoreCase = true) ||
            kindName.contains("notconfigured", ignoreCase = true) ||
            kindName.contains("quota", ignoreCase = true)
        )
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        SsHeader(if (isNoMatch) "No match" else "Sound Search", onBack)
        EmptyState(
            icon = if (isNoMatch) IceIcons.Search else IceIcons.Info,
            title = if (isNoMatch) "No match found" else "Something went wrong",
            message = message
        )
        IceButton(
            if (kindName == "Permission") "Grant microphone access" else "Try again",
            onRetry,
            icon = IceIcons.Mic,
            modifier = Modifier.fillMaxWidth()
        )
        if (needsSettings) {
            Spacer(Modifier.height(12.dp))
            IceButton(
                "Open Sound Search settings",
                onOpenSettings,
                icon = IceIcons.Settings,
                primary = false,
                modifier = Modifier.fillMaxWidth()
            )
        }
        Spacer(Modifier.height(12.dp))
        IceButton(
            "Back to Sound Search",
            onBack,
            primary = false,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))
        Text(
            "Mode: ${modeLabel(mode)}",
            style = IceType.caption,
            color = tokens.textTertiary
        )
    }
}

// ---------------------------------------------------------------------------
// Result
// ---------------------------------------------------------------------------

private fun candidateKey(candidate: RecognitionCandidate): String =
    "${candidate.provider}|${candidate.title}|${candidate.artist}"

private fun linkLabel(key: String): String = when (key.lowercase(Locale.US)) {
    "spotify" -> "Spotify"
    "apple", "applemusic", "apple_music", "itunes" -> "Apple Music"
    "youtube" -> "YouTube"
    "youtubemusic", "youtube_music" -> "YouTube Music"
    "deezer" -> "Deezer"
    "tidal" -> "TIDAL"
    "amazon", "amazonmusic", "amazon_music" -> "Amazon Music"
    "soundcloud" -> "SoundCloud"
    "shazam" -> "Shazam"
    "acrcloud" -> "ACRCloud"
    else -> key.replaceFirstChar {
        if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString()
    }
}

@Composable
private fun ResultContent(
    candidates: List<RecognitionCandidate>,
    mode: RecognitionMode,
    note: String?,
    fromHistory: Boolean,
    autoSaved: Boolean,
    historyEnabled: Boolean,
    songs: List<Song>,
    favorites: Set<Long>,
    bestLocalMatch: (RecognitionCandidate) -> Song?,
    onBack: () -> Unit,
    onPlayLocal: (Song) -> Unit,
    onToggleFavorite: (Song) -> Unit,
    onSearchDiscover: (String) -> Unit,
    onSave: (RecognitionCandidate, Song?) -> Unit,
    onTryAgain: () -> Unit,
    onStatus: (String) -> Unit
) {
    val tokens = LocalIce.current
    val context = LocalContext.current
    var selectedIndex by remember(candidates) { mutableIntStateOf(0) }
    val selected = candidates.getOrNull(selectedIndex) ?: candidates.firstOrNull()
    // Keys already persisted for this result, so a discovery is never saved twice.
    val savedKeys = remember(candidates) {
        mutableStateListOf<String>().apply {
            if (autoSaved) candidates.firstOrNull()?.let { add(candidateKey(it)) }
            if (fromHistory) candidates.forEach { add(candidateKey(it)) }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 18.dp)
    ) {
        SsHeader(if (fromHistory) "Discovery" else "Match found", onBack)
        Spacer(Modifier.height(16.dp))

        if (!note.isNullOrBlank()) {
            Text(
                note,
                style = IceType.metadata,
                color = tokens.textTertiary
            )
            Spacer(Modifier.height(12.dp))
        }

        if (selected == null) {
            EmptyState(
                IceIcons.Search, "No match found",
                "The provider returned no candidates for this sample."
            )
            IceButton("Try again", onTryAgain, icon = IceIcons.Mic,
                modifier = Modifier.fillMaxWidth())
            return@Column
        }

        if (candidates.size > 1) {
            Text(
                if (mode == RecognitionMode.Hum) {
                    "${candidates.size} possible matches — pick the right one"
                } else {
                    "${candidates.size} matches"
                },
                style = IceType.caption,
                color = tokens.textSecondary
            )
            Spacer(Modifier.height(10.dp))
            candidates.forEachIndexed { index, candidate ->
                val isSelected = index == selectedIndex
                GlassSurface(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { selectedIndex = index },
                    strong = isSelected
                ) {
                    Row(
                        Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RemoteArtwork(
                            url = candidate.artworkUrl,
                            localSong = null,
                            size = 48.dp,
                            corner = 12.dp
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                candidate.title,
                                style = IceType.songTitle,
                                color = tokens.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                candidate.artist,
                                style = IceType.metadata,
                                color = tokens.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        candidate.confidence?.let { confidence ->
                            Text(
                                formatConfidence(confidence),
                                style = IceType.caption,
                                color = if (isSelected) tokens.accent else tokens.textTertiary
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        if (isSelected) {
                            Icon(
                                IceIcons.Check,
                                contentDescription = "Selected",
                                tint = tokens.accent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            Spacer(Modifier.height(8.dp))
        }

        val local = remember(selected, songs) { bestLocalMatch(selected) }

        // Selected candidate detail.
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            RemoteArtwork(
                url = selected.artworkUrl,
                localSong = local,
                size = 196.dp,
                corner = 24.dp
            )
            Spacer(Modifier.height(20.dp))
            Text(
                selected.title,
                style = IceType.display,
                color = tokens.textPrimary,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(5.dp))
            Text(
                selected.artist,
                style = IceType.sectionTitle,
                color = tokens.textSecondary,
                textAlign = TextAlign.Center
            )
            val album = selected.album
            if (!album.isNullOrBlank()) {
                Spacer(Modifier.height(5.dp))
                Text(
                    album,
                    style = IceType.body,
                    color = tokens.textTertiary,
                    textAlign = TextAlign.Center
                )
            }
            val metaParts = mutableListOf<String>()
            selected.releaseDate?.takeIf { it.isNotBlank() }?.let { metaParts.add(it) }
            selected.durationMs?.takeIf { it > 0 }?.let {
                metaParts.add(formatDuration(it))
            }
            metaParts.add("via ${selected.provider}")
            selected.confidence?.let {
                metaParts.add("Confidence ${formatConfidence(it)}")
            }
            Spacer(Modifier.height(8.dp))
            Text(
                metaParts.joinToString(" · "),
                style = IceType.caption,
                color = tokens.textTertiary,
                textAlign = TextAlign.Center
            )
            if (selected.externalIds.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    selected.externalIds.entries.joinToString(" · ") {
                        "${it.key.uppercase(Locale.US)} ${it.value}"
                    },
                    style = IceType.caption,
                    color = tokens.textTertiary,
                    textAlign = TextAlign.Center
                )
            }
        }

        if (selected.links.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            SectionHeader("Listen elsewhere")
            Spacer(Modifier.height(10.dp))
            // Simple wrapping rows of link chips.
            val entries = selected.links.entries.toList()
            var index = 0
            while (index < entries.size) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(3) {
                        if (index < entries.size) {
                            val (key, url) = entries[index]
                            IceChip(linkLabel(key), false, {
                                try {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                    )
                                } catch (e: ActivityNotFoundException) {
                                    onStatus("No app available to open this link")
                                } catch (e: Exception) {
                                    onStatus("Could not open this link")
                                }
                            })
                            index++
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }

        Spacer(Modifier.height(18.dp))
        if (local != null) {
            GlassSurface(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Artwork(song = local, size = 48.dp, corner = 12.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "In your library",
                            style = IceType.caption,
                            color = tokens.accent
                        )
                        Text(
                            local.title,
                            style = IceType.songTitle,
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            local.artist,
                            style = IceType.metadata,
                            color = tokens.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            IceButton(
                "Play in ICE",
                { onPlayLocal(local) },
                icon = IceIcons.Play,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            val isFavorite = favorites.contains(local.id)
            IceButton(
                if (isFavorite) "Remove from favorites" else "Add to favorites",
                { onToggleFavorite(local) },
                icon = if (isFavorite) IceIcons.HeartFilled else IceIcons.Heart,
                primary = false,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
        } else {
            Text(
                "Not in your library yet.",
                style = IceType.body,
                color = tokens.textSecondary
            )
            Spacer(Modifier.height(12.dp))
        }

        IceButton(
            "Search in Discover",
            { onSearchDiscover("${selected.title} ${selected.artist}") },
            icon = IceIcons.Discover,
            primary = local == null,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))

        val alreadySaved = savedKeys.contains(candidateKey(selected))
        when {
            fromHistory -> Text(
                "Saved in your recognition history.",
                style = IceType.metadata,
                color = tokens.textTertiary
            )
            !historyEnabled -> Text(
                "Recognition history is off, so this discovery was not saved. " +
                    "Turn it on in Sound Search settings to keep discoveries.",
                style = IceType.metadata,
                color = tokens.textTertiary
            )
            alreadySaved -> Text(
                if (autoSaved) {
                    "Saved to your recognition history automatically."
                } else {
                    "Saved to your recognition history."
                },
                style = IceType.metadata,
                color = tokens.textTertiary
            )
            else -> IceButton(
                "Save discovery",
                {
                    savedKeys.add(candidateKey(selected))
                    onSave(selected, local)
                },
                icon = IceIcons.History,
                primary = false,
                modifier = Modifier.fillMaxWidth()
            )
        }
        Spacer(Modifier.height(10.dp))
        IceButton(
            "Try again",
            onTryAgain,
            icon = IceIcons.Mic,
            primary = false,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(20.dp))
        Text(
            "Recognition identifies a song — it does not grant download rights. " +
                "Use Discover to find authorized sources, or the links above to " +
                "listen on the provider's service.",
            style = IceType.metadata,
            color = tokens.textTertiary
        )
        Spacer(Modifier.height(24.dp))
    }
}

private fun formatConfidence(confidence: Double): String {
    val percent = if (confidence <= 1.0) confidence * 100.0 else confidence
    return String.format(Locale.US, "%.0f%%", percent.coerceIn(0.0, 100.0))
}

// ---------------------------------------------------------------------------
// History
// ---------------------------------------------------------------------------

@Composable
private fun HistoryContent(
    history: List<RecognitionHistoryEntity>,
    songs: List<Song>,
    onBack: () -> Unit,
    onOpenEntry: (RecognitionHistoryEntity) -> Unit,
    onDelete: (RecognitionHistoryEntity) -> Unit,
    onClearAll: () -> Unit
) {
    val tokens = LocalIce.current
    var query by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    val filtered = remember(history, query) {
        val q = query.trim()
        if (q.isEmpty()) history else history.filter {
            it.title.contains(q, ignoreCase = true) ||
                it.artist.contains(q, ignoreCase = true) ||
                it.album.contains(q, ignoreCase = true)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 18.dp)
    ) {
        SsHeader("Recognition history", onBack) {
            if (history.isNotEmpty()) {
                GlassIconButton(
                    IceIcons.Trash, "Clear all history",
                    { confirmClear = true },
                    tint = tokens.danger
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        if (history.isEmpty()) {
            EmptyState(
                IceIcons.History,
                "No discoveries yet",
                "Songs you identify with Sound Search will be kept here."
            )
        } else {
            IceTextField(
                value = query,
                onValueChange = { query = it },
                label = "Search title, artist or album"
            )
            Spacer(Modifier.height(14.dp))
            if (filtered.isEmpty()) {
                EmptyState(
                    IceIcons.Search,
                    "No matches",
                    "No discoveries match \"$query\"."
                )
            } else {
                filtered.forEach { entry ->
                    HistoryRow(
                        entry, songs,
                        onClick = { onOpenEntry(entry) },
                        onDelete = { onDelete(entry) }
                    )
                }
                Spacer(Modifier.height(18.dp))
                IceButton(
                    "Clear all history",
                    { confirmClear = true },
                    icon = IceIcons.Trash,
                    primary = false,
                    danger = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = tokens.surface,
            title = {
                Text(
                    "Clear recognition history?",
                    style = IceType.sectionTitle,
                    color = tokens.textPrimary
                )
            },
            text = {
                Text(
                    "All saved discoveries will be removed from this device. " +
                        "This cannot be undone.",
                    style = IceType.body,
                    color = tokens.textSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    onClearAll()
                }) {
                    Text("Clear all", style = IceType.button, color = tokens.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text("Cancel", style = IceType.button, color = tokens.textSecondary)
                }
            }
        )
    }
}

// ---------------------------------------------------------------------------
// Settings
// ---------------------------------------------------------------------------

@Composable
private fun SecretTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String
) {
    val tokens = LocalIce.current
    var visible by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                style = IceType.caption,
                color = tokens.textSecondary,
                modifier = Modifier.weight(1f)
            )
            Text(
                if (visible) "Hide" else "Show",
                style = IceType.caption,
                color = tokens.accent,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(role = Role.Button) { visible = !visible }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
        Spacer(Modifier.height(7.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(tokens.radius(16.dp)))
                .background(tokens.glassFill)
                .border(
                    1.dp,
                    Brush.verticalGradient(
                        listOf(tokens.glassBorderTop, tokens.glassBorderBottom)
                    ),
                    RoundedCornerShape(tokens.radius(16.dp))
                )
                .padding(horizontal = 15.dp, vertical = 13.dp)
        ) {
            if (value.isEmpty()) {
                Text(label, style = IceType.body, color = tokens.textTertiary)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = IceType.body.copy(color = tokens.textPrimary),
                cursorBrush = SolidColor(tokens.accent),
                visualTransformation = if (visible) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChecked: (Boolean) -> Unit
) {
    val tokens = LocalIce.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = IceType.bodyMedium, color = tokens.textPrimary)
            Text(subtitle, style = IceType.metadata, color = tokens.textSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChecked,
            colors = SwitchDefaults.colors(
                checkedThumbColor = tokens.onAccent,
                checkedTrackColor = tokens.accent,
                uncheckedThumbColor = tokens.textSecondary,
                uncheckedTrackColor = tokens.surfaceVariant
            )
        )
    }
}

@Composable
private fun ProviderStatusRow(
    title: String,
    status: ProviderStatus,
    configuredNote: String
) {
    val tokens = LocalIce.current
    val statusColor = when (status) {
        ProviderStatus.Connected -> tokens.accent
        ProviderStatus.AuthError, ProviderStatus.QuotaExhausted -> tokens.danger
        ProviderStatus.ConfiguredUnverified -> tokens.textPrimary
        ProviderStatus.NotConfigured, ProviderStatus.Unavailable -> tokens.textTertiary
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = IceType.bodyMedium, color = tokens.textPrimary)
            Text(configuredNote, style = IceType.metadata, color = tokens.textSecondary)
        }
        Text(statusLabel(status), style = IceType.caption, color = statusColor)
    }
}

@Composable
private fun SettingsContent(
    settings: SoundSearchSettings,
    config: SoundSearchConfig,
    ambientStatus: ProviderStatus,
    hummingStatus: ProviderStatus,
    proxyStatus: ProviderStatus,
    onBack: () -> Unit,
    onUpdateSettings: (SoundSearchSettings) -> Unit,
    onSaveCredentials: (SoundSearchConfig) -> Unit,
    onTest: (RecognitionMode, (ProviderId?, ProviderStatus) -> Unit) -> Unit,
    onClearHistory: () -> Unit,
    onClearCredentials: () -> Unit,
    onStatus: (String) -> Unit
) {
    val tokens = LocalIce.current

    var ambientHost by remember { mutableStateOf(config.ambient.host) }
    var ambientKey by remember { mutableStateOf(config.ambient.accessKey) }
    var ambientSecret by remember { mutableStateOf(config.ambient.accessSecret) }
    var hummingHost by remember { mutableStateOf(config.humming.host) }
    var hummingKey by remember { mutableStateOf(config.humming.accessKey) }
    var hummingSecret by remember { mutableStateOf(config.humming.accessSecret) }
    var proxyUrl by remember { mutableStateOf(config.proxyUrl) }
    var proxyToken by remember { mutableStateOf(config.proxyToken) }
    var useProxy by remember { mutableStateOf(config.useProxy) }

    var testingMode by remember { mutableStateOf<RecognitionMode?>(null) }
    var testMessage by remember { mutableStateOf<String?>(null) }
    var confirmClearHistory by remember { mutableStateOf(false) }
    var confirmClearCredentials by remember { mutableStateOf(false) }

    val credentialsDirty =
        ambientHost != config.ambient.host ||
            ambientKey != config.ambient.accessKey ||
            ambientSecret != config.ambient.accessSecret ||
            hummingHost != config.humming.host ||
            hummingKey != config.humming.accessKey ||
            hummingSecret != config.humming.accessSecret ||
            proxyUrl != config.proxyUrl ||
            proxyToken != config.proxyToken ||
            useProxy != config.useProxy

    fun runTest(mode: RecognitionMode) {
        if (credentialsDirty) {
            onStatus("Save your credentials first, then test the connection")
            return
        }
        testingMode = mode
        testMessage = null
        onTest(mode) { provider, status ->
            testingMode = null
            testMessage = "${modeLabel(mode)}: " +
                (provider?.let { "${providerLabel(it)} — " } ?: "") +
                statusLabel(status)
            onStatus(
                when (status) {
                    ProviderStatus.Connected ->
                        "${modeLabel(mode)} connection works"
                    ProviderStatus.NotConfigured ->
                        "${modeLabel(mode)} is not configured yet"
                    else -> "${modeLabel(mode)} test: ${statusLabel(status)}"
                }
            )
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 18.dp)
    ) {
        SsHeader("Sound Search settings", onBack)
        Spacer(Modifier.height(22.dp))

        // ---- Provider status ----
        SectionHeader("Provider status")
        Spacer(Modifier.height(6.dp))
        GlassSurface(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                ProviderStatusRow(
                    "Nearby music (ambient)",
                    ambientStatus,
                    if (config.configuredProviders(RecognitionMode.Nearby).isEmpty()) {
                        "No provider configured"
                    } else {
                        "Configured: " + config.configuredProviders(RecognitionMode.Nearby)
                            .joinToString(", ") { providerLabel(it) }
                    }
                )
                ProviderStatusRow(
                    "Hum or sing (humming)",
                    hummingStatus,
                    if (config.configuredProviders(RecognitionMode.Hum).isEmpty()) {
                        "No provider configured"
                    } else {
                        "Configured: " + config.configuredProviders(RecognitionMode.Hum)
                            .joinToString(", ") { providerLabel(it) }
                    }
                )
                ProviderStatusRow(
                    "Proxy",
                    proxyStatus,
                    if (config.useProxy && config.proxyUrl.isNotBlank()) {
                        "Proxy enabled"
                    } else {
                        "Proxy not enabled"
                    }
                )
                ProviderStatusRow(
                    "ShazamKit",
                    ProviderStatus.Unavailable,
                    "Not available in this Android build"
                )
            }
        }
        Spacer(Modifier.height(26.dp))

        // ---- ACRCloud setup ----
        SectionHeader("ACRCloud setup")
        Spacer(Modifier.height(8.dp))
        Text(
            "1. Create a free ACRCloud account at acrcloud.com.\n" +
                "2. For Nearby music, create an \"Audio & Video Recognition\" project " +
                "and attach the Music bucket.\n" +
                "3. For Hum or sing, create a separate \"Query by Humming\" project — " +
                "ambient credentials cannot recognize humming.\n" +
                "4. Copy each project's host, access key and access secret into the " +
                "fields below.\n" +
                "Full guides: docs.acrcloud.com\n\n" +
                "Your credentials are stored encrypted on this device only. " +
                "They are never built into the app or sent anywhere except ACRCloud.",
            style = IceType.body,
            color = tokens.textSecondary
        )
        Spacer(Modifier.height(18.dp))

        Text(
            "Nearby music project (ambient)",
            style = IceType.songTitle,
            color = tokens.textPrimary
        )
        Spacer(Modifier.height(12.dp))
        IceTextField(ambientHost, { ambientHost = it }, "Ambient host")
        Spacer(Modifier.height(12.dp))
        SecretTextField(ambientKey, { ambientKey = it }, "Ambient access key")
        Spacer(Modifier.height(12.dp))
        SecretTextField(ambientSecret, { ambientSecret = it }, "Ambient access secret")
        Spacer(Modifier.height(22.dp))

        Text(
            "Hum or sing project (humming)",
            style = IceType.songTitle,
            color = tokens.textPrimary
        )
        Spacer(Modifier.height(12.dp))
        IceTextField(hummingHost, { hummingHost = it }, "Humming host")
        Spacer(Modifier.height(12.dp))
        SecretTextField(hummingKey, { hummingKey = it }, "Humming access key")
        Spacer(Modifier.height(12.dp))
        SecretTextField(hummingSecret, { hummingSecret = it }, "Humming access secret")
        Spacer(Modifier.height(26.dp))

        // ---- Proxy ----
        SectionHeader("Proxy (advanced)")
        Spacer(Modifier.height(6.dp))
        SettingsToggleRow(
            "Use proxy",
            "Route recognition through your own server instead of ACRCloud directly",
            useProxy
        ) { useProxy = it }
        if (useProxy) {
            Spacer(Modifier.height(8.dp))
            IceTextField(proxyUrl, { proxyUrl = it }, "Proxy URL (HTTPS)")
            Spacer(Modifier.height(12.dp))
            SecretTextField(proxyToken, { proxyToken = it }, "Proxy token")
            Spacer(Modifier.height(10.dp))
            Text(
                "Contract: ICE sends POST multipart with fields \"sample\" (WAV audio) " +
                    "and \"mode\" (nearby or hum), with header " +
                    "\"Authorization: Bearer <token>\". Your server replies with " +
                    "normalized JSON: either \"candidates\" (title, artist, album, " +
                    "releaseDate, artworkUrl, confidence, externalIds, links, " +
                    "durationMs) or \"error\" with a message.",
                style = IceType.metadata,
                color = tokens.textTertiary
            )
        }
        Spacer(Modifier.height(22.dp))

        IceButton(
            "Save credentials",
            {
                onSaveCredentials(
                    SoundSearchConfig(
                        ambient = AcrProjectConfig(
                            host = ambientHost.trim(),
                            accessKey = ambientKey.trim(),
                            accessSecret = ambientSecret.trim()
                        ),
                        humming = AcrProjectConfig(
                            host = hummingHost.trim(),
                            accessKey = hummingKey.trim(),
                            accessSecret = hummingSecret.trim()
                        ),
                        proxyUrl = proxyUrl.trim(),
                        proxyToken = proxyToken.trim(),
                        useProxy = useProxy
                    )
                )
            },
            icon = IceIcons.Check,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(22.dp))

        // ---- Test connection ----
        SectionHeader("Test connection")
        Spacer(Modifier.height(8.dp))
        Text(
            "A test sends a short sample to the provider and uses one ACRCloud " +
                "recognition request from your quota.",
            style = IceType.body,
            color = tokens.textSecondary
        )
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            IceButton(
                if (testingMode == RecognitionMode.Nearby) "Testing…" else "Test Nearby",
                { runTest(RecognitionMode.Nearby) },
                primary = false,
                enabled = testingMode == null,
                modifier = Modifier.weight(1f)
            )
            IceButton(
                if (testingMode == RecognitionMode.Hum) "Testing…" else "Test Hum",
                { runTest(RecognitionMode.Hum) },
                primary = false,
                enabled = testingMode == null,
                modifier = Modifier.weight(1f)
            )
        }
        if (testingMode != null) {
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    color = tokens.accent,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    "Contacting provider…",
                    style = IceType.metadata,
                    color = tokens.textSecondary
                )
            }
        }
        testMessage?.let { message ->
            Spacer(Modifier.height(12.dp))
            Text(message, style = IceType.bodyMedium, color = tokens.textPrimary)
        }
        Spacer(Modifier.height(26.dp))

        // ---- ShazamKit ----
        SectionHeader("ShazamKit")
        Spacer(Modifier.height(8.dp))
        Text(
            ShazamKitProvider.SETUP_TEXT,
            style = IceType.body,
            color = tokens.textSecondary
        )
        Spacer(Modifier.height(26.dp))

        // ---- Preferences ----
        SectionHeader("Preferences")
        Spacer(Modifier.height(12.dp))
        Text("Default mode", style = IceType.bodyMedium, color = tokens.textPrimary)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IceChip(
                "Nearby",
                settings.defaultMode == RecognitionMode.Nearby,
                { onUpdateSettings(settings.copy(defaultMode = RecognitionMode.Nearby)) },
                IceIcons.Mic
            )
            IceChip(
                "Hum or sing",
                settings.defaultMode == RecognitionMode.Hum,
                { onUpdateSettings(settings.copy(defaultMode = RecognitionMode.Hum)) },
                IceIcons.Note
            )
        }
        Spacer(Modifier.height(18.dp))
        Text("Preferred provider", style = IceType.bodyMedium, color = tokens.textPrimary)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProviderId.entries.forEach { provider ->
                IceChip(
                    providerLabel(provider),
                    settings.preferredProvider == provider,
                    { onUpdateSettings(settings.copy(preferredProvider = provider)) }
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        SettingsToggleRow(
            "Recognition history",
            "Keep identified songs in your discovery history",
            settings.historyEnabled
        ) { onUpdateSettings(settings.copy(historyEnabled = it)) }
        SettingsToggleRow(
            "Auto-save discoveries",
            "Save matches automatically instead of asking each time",
            settings.autoSaveHistory
        ) { onUpdateSettings(settings.copy(autoSaveHistory = it)) }
        SettingsToggleRow(
            "Haptics",
            "Vibrate briefly when a match is found",
            settings.haptics
        ) { onUpdateSettings(settings.copy(haptics = it)) }
        SettingsToggleRow(
            "Listening visualization",
            "Show the live waveform while recording",
            settings.visualization
        ) { onUpdateSettings(settings.copy(visualization = it)) }
        Spacer(Modifier.height(14.dp))

        DurationSliderRow(
            label = "Nearby listening time",
            seconds = settings.nearbySeconds,
            range = 6f..12f,
            steps = 5
        ) { onUpdateSettings(settings.copy(nearbySeconds = it)) }
        Spacer(Modifier.height(10.dp))
        DurationSliderRow(
            label = "Hum listening time",
            seconds = settings.humSeconds,
            range = 10f..15f,
            steps = 4
        ) { onUpdateSettings(settings.copy(humSeconds = it)) }
        Spacer(Modifier.height(26.dp))

        // ---- Privacy & data ----
        SectionHeader("Privacy & data")
        Spacer(Modifier.height(8.dp))
        Text(
            "The microphone only runs while you are actively listening for a song. " +
                "The short sample is sent over HTTPS to the provider you configured " +
                "and is not saved on your device. Recognition history stays on this " +
                "device, and your provider credentials are stored encrypted.",
            style = IceType.body,
            color = tokens.textSecondary
        )
        Spacer(Modifier.height(18.dp))
        IceButton(
            "Clear recognition history",
            { confirmClearHistory = true },
            icon = IceIcons.Trash,
            primary = false,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))
        IceButton(
            "Clear credentials",
            { confirmClearCredentials = true },
            icon = IceIcons.Trash,
            primary = false,
            danger = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(28.dp))
    }

    if (confirmClearHistory) {
        ConfirmDialog(
            title = "Clear recognition history?",
            message = "All saved discoveries will be removed from this device. " +
                "This cannot be undone.",
            confirmLabel = "Clear all",
            onConfirm = {
                confirmClearHistory = false
                onClearHistory()
            },
            onDismiss = { confirmClearHistory = false }
        )
    }
    if (confirmClearCredentials) {
        ConfirmDialog(
            title = "Clear credentials?",
            message = "Your ACRCloud and proxy credentials will be removed from " +
                "this device. Sound Search will need to be configured again.",
            confirmLabel = "Clear credentials",
            onConfirm = {
                confirmClearCredentials = false
                ambientHost = ""
                ambientKey = ""
                ambientSecret = ""
                hummingHost = ""
                hummingKey = ""
                hummingSecret = ""
                proxyUrl = ""
                proxyToken = ""
                useProxy = false
                onClearCredentials()
            },
            onDismiss = { confirmClearCredentials = false }
        )
    }
}

@Composable
private fun DurationSliderRow(
    label: String,
    seconds: Int,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onChange: (Int) -> Unit
) {
    val tokens = LocalIce.current
    var draft by remember(seconds) { mutableFloatStateOf(seconds.toFloat()) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                style = IceType.bodyMedium,
                color = tokens.textPrimary,
                modifier = Modifier.weight(1f)
            )
            Text(
                "${draft.roundToInt()} s",
                style = IceType.caption,
                color = tokens.textSecondary
            )
        }
        Slider(
            value = draft,
            onValueChange = { draft = it },
            onValueChangeFinished = { onChange(draft.roundToInt()) },
            valueRange = range,
            steps = steps,
            colors = SliderDefaults.colors(
                thumbColor = tokens.accent,
                activeTrackColor = tokens.accent,
                inactiveTrackColor = tokens.surfaceVariant,
                activeTickColor = tokens.onAccent,
                inactiveTickColor = tokens.textTertiary
            )
        )
    }
}

@Composable
private fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalIce.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = tokens.surface,
        title = {
            Text(title, style = IceType.sectionTitle, color = tokens.textPrimary)
        },
        text = {
            Text(message, style = IceType.body, color = tokens.textSecondary)
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(confirmLabel, style = IceType.button, color = tokens.danger)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", style = IceType.button, color = tokens.textSecondary)
            }
        }
    )
}
