package com.pro.ice

import android.app.Activity
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * v2.13 features 3-5 UI: library filters, duplicate finder, and the
 * gapless + loudness settings section. Existing ICE glass and themes;
 * no shadows behind glass.
 */

private fun formatBytesAudio(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> String.format(Locale.US, "%.1f GB", bytes / 1e9)
    bytes >= 1_000_000 -> String.format(Locale.US, "%.1f MB", bytes / 1e6)
    bytes >= 1_000 -> String.format(Locale.US, "%.0f KB", bytes / 1e3)
    else -> "$bytes B"
}

private fun formatDurationAudio(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(totalSec / 60, totalSec % 60)
}

@Composable
private fun AudioToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChecked: (Boolean) -> Unit
) {
    val tokens = LocalIce.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 9.dp),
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
private fun AudioSectionCard(title: String, content: @Composable () -> Unit) {
    val tokens = LocalIce.current
    Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
        Text(
            title.uppercase(),
            style = IceType.caption.copy(
                letterSpacing = 1.6.sp, fontWeight = FontWeight.Bold
            ),
            color = tokens.textTertiary,
            modifier = Modifier.padding(start = 6.dp, bottom = 9.dp)
        )
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(tokens.radius(26.dp))
        ) {
            Column(Modifier.padding(18.dp)) { content() }
        }
    }
}

@Composable
private fun AudioScreenHeader(title: String, subtitle: String, onBack: () -> Unit) {
    val tokens = LocalIce.current
    Row(
        Modifier.fillMaxWidth()
            .padding(start = 14.dp, end = 20.dp, top = 12.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        GlassIconButton(IceIcons.ChevronLeft, "Back", onBack)
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, style = IceType.screenTitle, color = tokens.textPrimary)
            Text(subtitle, style = IceType.metadata, color = tokens.textSecondary)
        }
    }
}

// ---------------------------------------------------------------------------
// 3. Library filters screen
// ---------------------------------------------------------------------------

@Composable
fun LibraryFiltersScreen(
    onBack: () -> Unit,
    onLibraryChanged: () -> Unit,
    onStatus: (String) -> Unit
) {
    val context = LocalContext.current
    val tokens = LocalIce.current
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf(IcePrefs.libraryFilters(context)) }
    var allTracks by remember { mutableStateOf<List<FilterTrackInput>?>(null) }

    LaunchedEffect(Unit) {
        allTracks = withContext(Dispatchers.IO) {
            MusicRepository.scanUnfiltered(context).map { it.toFilterInput() }
        }
    }

    fun update(next: LibraryFilterSettings) {
        settings = next.sanitized()
        IcePrefs.setLibraryFilters(context, settings)
        onLibraryChanged()
        PlaybackService.instance?.refreshLibraryCache()
    }

    val tracks = allTracks
    val summary = tracks?.let { LibraryFilters.summarize(it, settings) }
    val folders = tracks?.let { LibraryFilters.folderCounts(it) } ?: emptyList()

    Column(
        Modifier.fillMaxSize().statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 28.dp)
    ) {
        AudioScreenHeader(
            "Library Filters",
            "Choose what ICE shows — files are never deleted",
            onBack
        )

        AudioSectionCard("Overview") {
            Text(
                when {
                    summary == null -> "Scanning your library…"
                    summary.hidden == 0 ->
                        "Showing all ${summary.total} tracks."
                    else ->
                        "Showing ${summary.shown} of ${summary.total} tracks · " +
                            "${summary.hidden} hidden by filters."
                },
                style = IceType.body, color = tokens.textSecondary
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "Filters apply everywhere: songs, albums, artists, search, " +
                    "playlists, smart playlists and new playback queues. " +
                    "Turning a filter off brings tracks back instantly.",
                style = IceType.metadata, color = tokens.textTertiary
            )
            if (settings != LibraryFilterSettings()) {
                Spacer(Modifier.height(12.dp))
                IceButton(
                    "Reset all filters",
                    {
                        update(LibraryFilterSettings())
                        onStatus("Library filters reset")
                    },
                    primary = false, icon = IceIcons.History
                )
            }
        }

        AudioSectionCard("Minimum duration") {
            Text(
                "Hide very short clips from the library.",
                style = IceType.metadata, color = tokens.textSecondary
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LibraryFilterSettings.MIN_DURATION_CHOICES.forEach { seconds ->
                    IceChip(
                        if (seconds == 0) "Off" else "${seconds}s",
                        selected = settings.minDurationSec == seconds,
                        onClick = { update(settings.copy(minDurationSec = seconds)) }
                    )
                }
            }
        }

        AudioSectionCard("Non-music audio") {
            AudioToggleRow(
                "Exclude ringtones & recordings",
                "Hide ringtones, notifications, alarms and voice/call " +
                    "recordings (MediaStore flags plus folder and title " +
                    "heuristics).",
                settings.excludeNonMusic
            ) { update(settings.copy(excludeNonMusic = it)) }
            if (tracks != null) {
                val nonMusic = tracks.count { LibraryFilters.isNonMusic(it) }
                Text(
                    "$nonMusic of ${tracks.size} tracks look like non-music audio.",
                    style = IceType.metadata, color = tokens.textTertiary
                )
            }
        }

        AudioSectionCard("Folders") {
            if (tracks == null) {
                Text(
                    "Loading folders…",
                    style = IceType.body, color = tokens.textSecondary
                )
            } else if (folders.isEmpty()) {
                Text(
                    "No audio folders found.",
                    style = IceType.body, color = tokens.textSecondary
                )
            } else {
                Text(
                    "Turn a folder off to hide its tracks everywhere. " +
                        "Counts are before other filters.",
                    style = IceType.metadata, color = tokens.textSecondary
                )
                Spacer(Modifier.height(6.dp))
                Column(
                    Modifier.heightIn(max = 520.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    folders.forEach { folder ->
                        val included = folder.key !in settings.excludedFolders
                        AudioToggleRow(
                            folder.folder,
                            "${folder.count} ${if (folder.count == 1) "track" else "tracks"}" +
                                if (included) "" else " · hidden",
                            included
                        ) { include ->
                            val next = if (include) {
                                settings.excludedFolders - folder.key
                            } else {
                                settings.excludedFolders + folder.key
                            }
                            update(settings.copy(excludedFolders = next))
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 4. Duplicate finder screen
// ---------------------------------------------------------------------------

private data class PendingMerge(
    val keeperId: Long,
    val copyIds: List<Long>,
    val merge: Boolean
)

@Composable
fun DuplicateFinderScreen(
    songs: List<Song>,
    favorites: Set<Long>,
    playlistSongs: List<PlaylistSongEntity>,
    playCounts: Map<Long, Int>,
    onBack: () -> Unit,
    onLibraryChanged: () -> Unit,
    onStatus: (String) -> Unit
) {
    val context = LocalContext.current
    val tokens = LocalIce.current
    val scope = rememberCoroutineScope()

    var scanning by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var progressTotal by remember { mutableIntStateOf(0) }
    var groups by remember { mutableStateOf<List<DuplicateGroup>?>(null) }
    // Per-group keeper choice and deletion selection (song ids).
    var keepers by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var selectedForDelete by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var mergeIntoKeeper by remember { mutableStateOf(true) }
    var confirmDelete by remember { mutableStateOf(false) }
    var pendingMerges by remember { mutableStateOf<List<PendingMerge>>(emptyList()) }

    val byId = remember(songs) { songs.associateBy { it.id } }

    suspend fun applyMerge(pending: PendingMerge) {
        if (!pending.merge) return
        withContext(Dispatchers.IO) {
            val dao = IceDatabase.get(context).dao()
            val copies = pending.copyIds.filter { it != pending.keeperId }
            // Favorite: keeper becomes favorite if any copy was.
            val favoriteIds = dao.favoriteIds().toSet()
            if (copies.any { it in favoriteIds } &&
                pending.keeperId !in favoriteIds
            ) {
                dao.addFavorite(FavoriteEntity(pending.keeperId))
            }
            // Playlists: keeper joins every playlist a copy was in.
            val entries = dao.playlistSongs()
            val keeperPlaylists = entries
                .filter { it.songId == pending.keeperId }
                .map { it.playlistId }.toSet()
            for (entry in entries.filter { it.songId in copies }) {
                if (entry.playlistId !in keeperPlaylists) {
                    dao.addPlaylistSong(
                        PlaylistSongEntity(
                            entry.playlistId,
                            pending.keeperId,
                            dao.maxPlaylistPosition(entry.playlistId) + 1
                        )
                    )
                }
            }
            // Clean up copy references so nothing points at deleted files.
            for (copyId in copies) {
                dao.removeFavorite(copyId)
                dao.deleteLoudness(copyId)
                dao.deletePartialHash(copyId)
            }
            for (entry in entries.filter { it.songId in copies }) {
                dao.removePlaylistSong(entry.playlistId, entry.songId)
            }
            IcePrefs.mergePlayCounts(context, pending.keeperId, copies)
        }
    }

    val deleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val pending = pendingMerges
        pendingMerges = emptyList()
        if (result.resultCode == Activity.RESULT_OK) {
            scope.launch {
                pending.forEach { applyMerge(it) }
                onStatus(
                    "Duplicates deleted" +
                        if (pending.any { it.merge }) {
                            " · favorites, playlists and play counts merged"
                        } else ""
                )
                groups = null
                selectedForDelete = emptySet()
                onLibraryChanged()
            }
        } else {
            onStatus("Deletion cancelled — files kept")
        }
    }

    fun scan() {
        scanning = true
        scope.launch {
            val playlistCounts = playlistSongs.groupingBy { it.songId }.eachCount()
            val candidates = withContext(Dispatchers.IO) {
                songs.map { song ->
                    DuplicateCandidate(
                        songId = song.id,
                        title = song.title,
                        artist = song.artist,
                        album = song.album,
                        durationMs = song.durationMs,
                        sizeBytes = song.sizeBytes,
                        mimeType = song.mimeType,
                        folder = song.folder,
                        hasArtwork = LibraryAudioEngine.hasLocalArtwork(context, song) ||
                            song.artworkUri != null,
                        favorite = song.id in favorites,
                        playlistCount = playlistCounts[song.id] ?: 0,
                        playCount = playCounts[song.id] ?: 0
                    )
                }
            }
            var found = Duplicates.findGroups(candidates)
            // Confirm with partial hashes (bounded, cached), only for
            // tracks that already grouped as possible duplicates.
            val toHash = found.flatMap { it.candidates }.distinctBy { it.songId }
            progressTotal = toHash.size
            progress = 0
            val hashes = HashMap<Long, String?>()
            for (candidate in toHash) {
                val song = byId[candidate.songId]
                hashes[candidate.songId] = song?.let {
                    LibraryAudioEngine.partialHash(context, it)
                }
                progress++
            }
            val hashedCandidates = candidates.map { candidate ->
                if (candidate.songId in hashes) {
                    candidate.copy(partialHash = hashes[candidate.songId])
                } else candidate
            }
            found = Duplicates.findGroups(hashedCandidates)
            groups = found
            keepers = found.associate { it.key to it.suggestedKeeperId }
            selectedForDelete = found.flatMap { group ->
                group.candidates
                    .filter { it.songId != group.suggestedKeeperId }
                    .map { it.songId }
            }.toSet()
            scanning = false
        }
    }

    fun deleteSelected() {
        val currentGroups = groups ?: return
        // Group selected copies by their keeper for merging.
        val plans = currentGroups.mapNotNull { group ->
            val keeperId = keepers[group.key] ?: group.suggestedKeeperId
            val copies = group.candidates
                .map { it.songId }
                .filter { it != keeperId && it in selectedForDelete }
            if (copies.isEmpty()) null else PendingMerge(keeperId, copies, mergeIntoKeeper)
        }
        val copyIds = plans.flatMap { it.copyIds }
        val uris = copyIds.mapNotNull { byId[it]?.uri }
        if (uris.isEmpty()) return
        if (Build.VERSION.SDK_INT >= 30) {
            // System consent dialog; nothing is deleted without it.
            // Merge is applied only after the user approves.
            try {
                val pending = MediaStore.createDeleteRequest(
                    context.contentResolver, uris
                )
                // One launcher result covers all groups; merges are
                // applied in the callback only after system consent.
                pendingMerges = plans
                deleteLauncher.launch(
                    IntentSenderRequest.Builder(pending.intentSender).build()
                )
            } catch (e: Exception) {
                onStatus("Could not request deletion: ${e.message}")
            }
        } else {
            // Pre-Android 11 there is no system consent dialog for other
            // apps' media; the in-app confirmation the user just gave is
            // the consent, and MediaStore may still refuse files ICE
            // does not own. Report honestly what actually happened.
            scope.launch {
                val deleted = withContext(Dispatchers.IO) {
                    uris.count { uri ->
                        try {
                            context.contentResolver.delete(uri, null, null) > 0
                        } catch (_: Exception) {
                            false
                        }
                    }
                }
                if (deleted > 0) {
                    plans.forEach { applyMerge(it) }
                    groups = null
                    selectedForDelete = emptySet()
                    onLibraryChanged()
                }
                onStatus(
                    if (deleted == uris.size) {
                        "Deleted $deleted duplicate files"
                    } else {
                        "Deleted $deleted of ${uris.size} files — Android " +
                            "refused the rest (files ICE does not own)"
                    }
                )
            }
        }
    }

    Column(
        Modifier.fillMaxSize().statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 28.dp)
    ) {
        AudioScreenHeader(
            "Duplicate Finder",
            "Same recording, multiple files — you choose what goes",
            onBack
        )

        AudioSectionCard("Scan") {
            Text(
                "Groups tracks with the same normalized title and artist " +
                    "and matching duration, then confirms with a partial " +
                    "content hash (first and last 64 KB, cached). ICE " +
                    "suggests the best copy to keep, but nothing is ever " +
                    "deleted automatically — deletion always needs your " +
                    "review and the system consent dialog.",
                style = IceType.body, color = tokens.textSecondary
            )
            Spacer(Modifier.height(14.dp))
            if (scanning) {
                LinearProgressIndicator(
                    progress = {
                        if (progressTotal == 0) 0f
                        else progress.toFloat() / progressTotal.toFloat()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    color = tokens.accent,
                    trackColor = tokens.surfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    if (progressTotal == 0) "Grouping ${songs.size} tracks…"
                    else "Hashing possible duplicates $progress/$progressTotal…",
                    style = IceType.metadata, color = tokens.textSecondary
                )
            } else {
                IceButton(
                    if (groups == null) "Find duplicates" else "Scan again",
                    { scan() }, icon = IceIcons.Copy
                )
            }
        }

        val currentGroups = groups
        if (currentGroups != null && !scanning) {
            if (currentGroups.isEmpty()) {
                AudioSectionCard("Result") {
                    Text(
                        "No duplicates found",
                        style = IceType.songTitle, color = tokens.textPrimary
                    )
                    Text(
                        "No two tracks share the same title, artist and duration.",
                        style = IceType.body, color = tokens.textSecondary
                    )
                }
            } else {
                val reclaimable = currentGroups.sumOf { group ->
                    val keeperId = keepers[group.key] ?: group.suggestedKeeperId
                    group.candidates
                        .filter { it.songId != keeperId && it.songId in selectedForDelete }
                        .sumOf { it.sizeBytes }
                }
                AudioSectionCard("Review (${currentGroups.size} groups)") {
                    Text(
                        "${selectedForDelete.size} copies selected · " +
                            "${formatBytesAudio(reclaimable)} would be freed.",
                        style = IceType.body, color = tokens.textSecondary
                    )
                    AudioToggleRow(
                        "Merge into keeper",
                        "Move favorites, playlist entries and play counts " +
                            "from deleted copies to the keeper.",
                        mergeIntoKeeper
                    ) { mergeIntoKeeper = it }
                    IceButton(
                        "Delete selected copies…",
                        { confirmDelete = true },
                        danger = true,
                        icon = IceIcons.Trash,
                        enabled = selectedForDelete.isNotEmpty()
                    )
                    if (Build.VERSION.SDK_INT < 30) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "On Android 10 and below there is no system " +
                                "consent dialog; ICE will ask you to confirm " +
                                "here and Android may refuse files ICE does " +
                                "not own.",
                            style = IceType.metadata, color = tokens.textTertiary
                        )
                    }
                }

                currentGroups.forEach { group ->
                    val keeperId = keepers[group.key] ?: group.suggestedKeeperId
                    AudioSectionCard("${group.title} — ${group.artist}") {
                        Text(
                            group.confidence.label,
                            style = IceType.metadata, color = tokens.accent
                        )
                        Text(
                            "Suggested keeper: ${group.keeperReasons.joinToString(", ")}",
                            style = IceType.metadata, color = tokens.textTertiary
                        )
                        Spacer(Modifier.height(8.dp))
                        group.candidates.forEach { candidate ->
                            val isKeeper = candidate.songId == keeperId
                            val selected = candidate.songId in selectedForDelete
                            Row(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(tokens.radius(16.dp)))
                                    .background(
                                        if (isKeeper) tokens.accent.copy(alpha = 0.10f)
                                        else tokens.glassFill
                                    )
                                    .border(
                                        1.dp,
                                        if (isKeeper) tokens.accent else tokens.hairline,
                                        RoundedCornerShape(tokens.radius(16.dp))
                                    )
                                    .clickable(role = Role.Button) {
                                        // Tap a copy to make it the keeper.
                                        keepers = keepers + (group.key to candidate.songId)
                                        selectedForDelete =
                                            (selectedForDelete - candidate.songId) +
                                                group.candidates
                                                    .map { it.songId }
                                                    .filter { it != candidate.songId }
                                    }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        when {
                                            isKeeper -> "Keep · ${candidate.folder}"
                                            selected -> "Delete · ${candidate.folder}"
                                            else -> "Keep both · ${candidate.folder}"
                                        },
                                        style = IceType.bodyMedium,
                                        color = tokens.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        buildString {
                                            append(formatDurationAudio(candidate.durationMs))
                                            append(" · ")
                                            append(formatBytesAudio(candidate.sizeBytes))
                                            if (candidate.isLossless) append(" · lossless")
                                            else if (candidate.approxBitrateKbps > 0) {
                                                append(" · ~${candidate.approxBitrateKbps} kbps")
                                            }
                                            if (candidate.favorite) append(" · favorite")
                                            if (candidate.playlistCount > 0) {
                                                append(" · ${candidate.playlistCount} playlist(s)")
                                            }
                                            if (candidate.playCount > 0) {
                                                append(" · ${candidate.playCount} plays")
                                            }
                                            if (candidate.hasArtwork) append(" · artwork")
                                        },
                                        style = IceType.metadata,
                                        color = tokens.textSecondary
                                    )
                                }
                                if (!isKeeper) {
                                    Switch(
                                        checked = selected,
                                        onCheckedChange = { checked ->
                                            selectedForDelete = if (checked) {
                                                selectedForDelete + candidate.songId
                                            } else {
                                                selectedForDelete - candidate.songId
                                            }
                                        },
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = tokens.onAccent,
                                            checkedTrackColor = tokens.danger,
                                            uncheckedThumbColor = tokens.textSecondary,
                                            uncheckedTrackColor = tokens.surfaceVariant
                                        )
                                    )
                                } else {
                                    Icon(
                                        IceIcons.Check,
                                        contentDescription = "Keeper",
                                        tint = tokens.accent,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                        Text(
                            "Tap a copy to make it the keeper instead.",
                            style = IceType.metadata, color = tokens.textTertiary
                        )
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        ConfirmSheet(
            title = "Delete ${selectedForDelete.size} duplicate copies?",
            message = "The keeper in each group stays. " +
                (if (mergeIntoKeeper) {
                    "Favorites, playlist entries and play counts merge " +
                        "into the keeper first. "
                } else "") +
                if (Build.VERSION.SDK_INT >= 30) {
                    "Android will show its own consent dialog before any " +
                        "file is deleted."
                } else {
                    "This deletes the actual audio files and cannot be undone."
                },
            confirmLabel = "Continue",
            onDismiss = { confirmDelete = false },
            onConfirm = {
                confirmDelete = false
                deleteSelected()
            }
        )
    }
}

// ---------------------------------------------------------------------------
// 5. Gapless + loudness settings section (inside Playback settings)
// ---------------------------------------------------------------------------

@Composable
fun GaplessLoudnessSection(
    songs: List<Song>,
    crossfadeSeconds: Int,
    onCrossfade: (Int) -> Unit,
    onStatus: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val tokens = LocalIce.current
    val scope = rememberCoroutineScope()
    var gapless by remember { mutableStateOf(IcePrefs.gapless(context)) }
    var mode by remember { mutableStateOf(IcePrefs.loudnessMode(context)) }
    var preamp by remember {
        mutableFloatStateOf(IcePrefs.loudnessPreampDb(context))
    }
    val loudnessState by PlaybackService.loudnessState.collectAsState()
    var coverage by remember { mutableIntStateOf(-1) }
    var analyzing by remember { mutableStateOf(false) }
    var analyzeProgress by remember { mutableStateOf("") }

    LaunchedEffect(songs.size, mode) {
        coverage = LibraryAudioEngine.loudnessCoverage(context, songs)
    }
    // Crossfade slider moved above: keep the gapless toggle in sync.
    LaunchedEffect(crossfadeSeconds) {
        gapless = IcePrefs.gapless(context)
    }

    AudioToggleRow(
        "Gapless playback",
        "Play album tracks back-to-back on the single player timeline " +
            "with no fade or seek. Turning this on turns crossfade off " +
            "(they cannot both apply). Exact sample accuracy depends on " +
            "each file's encoder-delay metadata.",
        gapless
    ) { enabled ->
        gapless = enabled
        IcePrefs.setGapless(context, enabled)
        if (enabled && crossfadeSeconds != 0) onCrossfade(0)
        PlaybackService.instance?.refreshLoudness()
    }

    Spacer(Modifier.height(8.dp))
    Text("Loudness (ReplayGain)", style = IceType.bodyMedium, color = tokens.textPrimary)
    Spacer(Modifier.height(4.dp))
    Text(
        "Track mode evens out every song; Album mode keeps an album's " +
            "internal dynamics using album gain when available. ICE reads " +
            "ReplayGain tags (ID3 / FLAC / Ogg) and measures tracks " +
            "without tags in the background. Measured values are an " +
            "RMS-based approximation, not a certified LUFS measurement. " +
            "Unknown tracks play at unity gain, and gain is capped so a " +
            "known peak cannot clip.",
        style = IceType.metadata, color = tokens.textSecondary
    )
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        LoudnessMode.entries.forEach { entry ->
            IceChip(entry.label, selected = mode == entry, onClick = {
                mode = entry
                IcePrefs.setLoudnessMode(context, entry)
                PlaybackService.instance?.refreshLoudness()
            })
        }
    }
    if (mode != LoudnessMode.OFF) {
        Spacer(Modifier.height(10.dp))
        LabeledSlider(
            label = "Preamp",
            valueText = String.format(Locale.US, "%+.1f dB", preamp),
            fraction = ((preamp - LoudnessMath.MIN_PREAMP_DB) /
                (LoudnessMath.MAX_PREAMP_DB - LoudnessMath.MIN_PREAMP_DB)).toFloat(),
            zeroFraction = 0.5f,
            defaultFraction = 0.5f,
            valueFormatter = { f ->
                val db = LoudnessMath.MIN_PREAMP_DB +
                    f * (LoudnessMath.MAX_PREAMP_DB - LoudnessMath.MIN_PREAMP_DB)
                String.format(Locale.US, "%+.1f dB", db)
            },
            onChange = { fraction ->
                preamp = (LoudnessMath.MIN_PREAMP_DB + fraction *
                    (LoudnessMath.MAX_PREAMP_DB - LoudnessMath.MIN_PREAMP_DB))
                    .toFloat()
                IcePrefs.setLoudnessPreampDb(context, preamp)
                PlaybackService.instance?.refreshLoudness()
            }
        )
        Text(
            when {
                loudnessState.songId < 0 -> "Current track: nothing playing"
                else -> buildString {
                    append("Current track: ")
                    append(loudnessState.title.ifBlank { "—" })
                    append(" · ")
                    append(loudnessState.source.label)
                    if (loudnessState.detail.isNotBlank()) {
                        append(" · ")
                        append(loudnessState.detail)
                    }
                    append(
                        String.format(
                            Locale.US, " · applied %+.1f dB", loudnessState.gainDb
                        )
                    )
                    loudnessState.measuredLufs?.let {
                        append(String.format(Locale.US, " · %.1f LUFS approx.", it))
                    }
                }
            },
            style = IceType.metadata, color = tokens.textSecondary
        )
        Spacer(Modifier.height(10.dp))
        if (coverage >= 0 && songs.isNotEmpty()) {
            Text(
                "$coverage of ${songs.size} tracks have loudness data " +
                    "(tag or measured).",
                style = IceType.metadata, color = tokens.textTertiary
            )
            Spacer(Modifier.height(8.dp))
        }
        if (analyzing) {
            Text(
                analyzeProgress.ifBlank { "Analyzing…" },
                style = IceType.metadata, color = tokens.textSecondary
            )
        } else {
            IceButton(
                "Analyze up to 50 tracks",
                {
                    analyzing = true
                    scope.launch {
                        try {
                            val (done, skipped) = LibraryAudioEngine.analyzeLibrary(
                                context, songs, limit = 50
                            ) { progress, total ->
                                analyzeProgress = "Analyzing $progress/$total tracks…"
                            }
                            coverage = LibraryAudioEngine
                                .loudnessCoverage(context, songs)
                            onStatus(
                                "Loudness analysis: $done tracks ready" +
                                    if (skipped > 0) {
                                        ", $skipped could not be analyzed"
                                    } else ""
                            )
                            PlaybackService.instance?.refreshLoudness()
                        } catch (_: Exception) {
                            onStatus("Loudness analysis stopped")
                        } finally {
                            analyzing = false
                            analyzeProgress = ""
                        }
                    }
                },
                primary = false, icon = IceIcons.Speaker
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "Decodes audio locally, one track at a time, and caches " +
                    "the result. Tracks with ReplayGain tags are read " +
                    "from tags instead of being measured.",
                style = IceType.metadata, color = tokens.textTertiary
            )
        }
    }
}
