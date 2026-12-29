package com.pro.ice

import android.app.Activity
import android.media.MediaExtractor
import android.net.Uri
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Calendar
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * v2.13 library tools UI: smart playlists + playlist import/export inside
 * the Playlists tab, and the Library Health screen (Settings entry).
 * Existing ICE glass and themes; no new design language, no shadows.
 */

// ---------------------------------------------------------------------------
// Track facts for smart playlists
// ---------------------------------------------------------------------------

suspend fun buildTrackFacts(
    context: android.content.Context,
    songs: List<Song>,
    favorites: Set<Long>,
    playCounts: Map<Long, Int>
): List<TrackFacts> = withContext(Dispatchers.IO) {
    val dao = IceDatabase.get(context).dao()
    val lyricsIds = try {
        dao.allLyrics().map { it.songId }.toSet()
    } catch (_: Exception) {
        emptySet()
    }
    val events = try {
        dao.listeningEvents()
    } catch (_: Exception) {
        emptyList()
    }
    val monthStart = Calendar.getInstance().apply {
        set(Calendar.DAY_OF_MONTH, 1)
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val lastPlayed = HashMap<Long, Long>()
    val monthPlays = HashMap<Long, Int>()
    val monthGroups = HashSet<Long>()
    for (event in events) {
        if (event.startedAtMs > (lastPlayed[event.songId] ?: 0L)) {
            lastPlayed[event.songId] = event.startedAtMs
        }
        if (event.startedAtMs >= monthStart && monthGroups.add(event.playGroupId)) {
            monthPlays[event.songId] = (monthPlays[event.songId] ?: 0) + 1
        }
    }
    val manifest = PermanentMusicMetadataManager.loadManifest(context)
    val artworkDir = File(context.filesDir, "artwork")
    songs.map { song ->
        val entry = PermanentMusicMetadataManager.entryFor(manifest, song)
        val hasArtwork = entry?.artworkFile?.isNotBlank() == true ||
            File(artworkDir, "manual_${song.id}.jpg").let { it.exists() && it.length() > 0 } ||
            File(
                artworkDir,
                "${ArtworkMatching.cacheKey(song.title, song.artist, song.album)}.jpg"
            ).let { it.exists() && it.length() > 0 } ||
            song.artworkUri != null
        val hasLyrics = song.id in lyricsIds ||
            entry?.let {
                it.lyricsSyncedFile.isNotBlank() || it.lyricsPlainFile.isNotBlank() ||
                    it.lyricsEditedFile.isNotBlank()
            } == true
        TrackFacts(
            songId = song.id, title = song.title, artist = song.artist,
            album = song.album, genre = song.genre, folder = song.folder,
            year = song.year, durationMs = song.durationMs,
            dateAddedSec = song.dateAdded,
            playCount = playCounts[song.id] ?: 0,
            playsThisMonth = monthPlays[song.id] ?: 0,
            lastPlayedMs = lastPlayed[song.id] ?: 0L,
            favorite = song.id in favorites,
            hasArtwork = hasArtwork, hasLyrics = hasLyrics
        )
    }
}

// ---------------------------------------------------------------------------
// Playlists tab tools: smart playlists, import, export all
// ---------------------------------------------------------------------------

private data class ImportPreview(
    val parsed: ParsedPlaylistFile,
    val result: PlaylistMatchResult
)

@Composable
fun PlaylistToolsSection(
    songs: List<Song>,
    favorites: Set<Long>,
    playCounts: Map<Long, Int>,
    onPlaySongs: (List<Song>, Boolean) -> Unit,
    onQueueSongs: (List<Song>) -> Unit,
    onLibraryChanged: () -> Unit,
    onStatus: (String) -> Unit
) {
    val context = LocalContext.current
    val tokens = LocalIce.current
    val scope = rememberCoroutineScope()

    var customDefs by remember { mutableStateOf(IcePrefs.smartPlaylists(context)) }
    var facts by remember { mutableStateOf<List<TrackFacts>>(emptyList()) }
    var openDef by remember { mutableStateOf<SmartPlaylistDef?>(null) }
    var editingDef by remember { mutableStateOf<SmartPlaylistDef?>(null) }
    var showBuilder by remember { mutableStateOf(false) }
    var importPreview by remember { mutableStateOf<ImportPreview?>(null) }
    var exportSnapshot by remember { mutableStateOf<Pair<String, String>?>(null) }

    LaunchedEffect(songs, favorites, playCounts) {
        facts = buildTrackFacts(context, songs, favorites, playCounts)
        customDefs = IcePrefs.smartPlaylists(context)
    }

    val byId = remember(songs) { songs.associateBy { it.id } }
    val now = System.currentTimeMillis()
    val allDefs = SmartPlaylists.presets() + customDefs
    val counts = remember(facts, customDefs) {
        allDefs.associate { def ->
            def.id to SmartPlaylists.evaluate(def, facts, now).size
        }
    }

    fun saveDefs(defs: List<SmartPlaylistDef>) {
        customDefs = defs
        IcePrefs.setSmartPlaylists(context, defs)
        PermanentMusicMetadataManager.scheduleLibrarySync(context, songs)
    }

    val importPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val parsed = withContext(Dispatchers.IO) {
                    try {
                        val name = displayNameForUri(context, uri)
                        val text = context.contentResolver.openInputStream(uri)
                            ?.use { it.readBytes() }
                            ?.toString(Charsets.UTF_8) ?: return@withContext null
                        PlaylistIO.parse(
                            text,
                            name.substringBeforeLast('.').ifBlank { "Imported playlist" }
                        )
                    } catch (_: Exception) {
                        null
                    }
                }
                if (parsed == null || parsed.entries.isEmpty()) {
                    onStatus("No playlist entries found in that file")
                } else {
                    val result = withContext(Dispatchers.IO) {
                        PlaylistIO.matchEntries(
                            parsed.entries,
                            songs.map {
                                LibraryTrackInfo(
                                    it.id, it.path, it.title, it.artist,
                                    it.album, it.durationMs
                                )
                            }
                        )
                    }
                    importPreview = ImportPreview(parsed, result)
                }
            }
        }
    }

    val exportAllPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val message = withContext(Dispatchers.IO) {
                    try {
                        val dao = IceDatabase.get(context).dao()
                        val entries = dao.playlistSongs().groupBy { it.playlistId }
                        val playlists = dao.playlists()
                        val out = ByteArrayOutputStream()
                        ZipOutputStream(out).use { zip ->
                            val used = HashSet<String>()
                            for (playlist in playlists) {
                                var fileName = playlist.name
                                    .replace(Regex("[^A-Za-z0-9 _-]"), "_").trim()
                                    .ifBlank { "playlist" }
                                var suffix = 2
                                while (!used.add(fileName.lowercase())) {
                                    fileName = "${playlist.name} (${suffix++})"
                                        .replace(Regex("[^A-Za-z0-9 _-]"), "_").trim()
                                }
                                val tracks = entries[playlist.id].orEmpty()
                                    .sortedBy { it.position }
                                    .mapNotNull { byId[it.songId] }
                                val m3u = PlaylistIO.writeM3u(
                                    playlist.name,
                                    tracks.map {
                                        PlaylistIO.ExportTrack(
                                            it.path, it.title, it.artist, it.durationMs
                                        )
                                    }
                                )
                                zip.putNextEntry(ZipEntry("$fileName.m3u8"))
                                zip.write(m3u.toByteArray(Charsets.UTF_8))
                                zip.closeEntry()
                            }
                        }
                        context.contentResolver.openOutputStream(uri, "wt")?.use {
                            it.write(out.toByteArray())
                        } ?: return@withContext "Export failed — nothing was written."
                        "Exported ${playlists.size} playlists as M3U8 files"
                    } catch (e: Exception) {
                        "Export failed: ${e.message}"
                    }
                }
                onStatus(message)
            }
        }
    }

    val snapshotPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("audio/x-mpegurl")
    ) { uri: Uri? ->
        val snapshot = exportSnapshot
        exportSnapshot = null
        if (uri != null && snapshot != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    try {
                        context.contentResolver.openOutputStream(uri, "wt")?.use {
                            it.write(snapshot.second.toByteArray(Charsets.UTF_8))
                        } != null
                    } catch (_: Exception) {
                        false
                    }
                }
                onStatus(
                    if (ok) "Exported \"${snapshot.first}\" as M3U8"
                    else "Export failed — nothing was written."
                )
            }
        }
    }

    GlassSurface(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        shape = RoundedCornerShape(tokens.radius(22.dp))
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Smart playlists", style = IceType.songTitle,
                        color = tokens.textPrimary
                    )
                    Text(
                        "Auto-updating from rules · tap to play, queue or export",
                        style = IceType.metadata, color = tokens.textSecondary
                    )
                }
                IceChip("New", selected = false, onClick = {
                    editingDef = null
                    showBuilder = true
                }, icon = IceIcons.Plus)
            }
            Spacer(Modifier.height(12.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(allDefs, key = { it.id }) { def ->
                    IceChip(
                        "${def.name} · ${counts[def.id] ?: 0}",
                        selected = false,
                        onClick = { openDef = def },
                        icon = IceIcons.Sparkle
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IceButton("Import playlist", {
                    importPicker.launch(
                        arrayOf(
                            "audio/x-mpegurl", "audio/mpegurl",
                            "application/vnd.apple.mpegurl", "audio/x-scpls",
                            "text/plain", "*/*"
                        )
                    )
                }, primary = false, icon = IceIcons.Download)
                IceButton("Export all", {
                    exportAllPicker.launch("ice-playlists.zip")
                }, primary = false, icon = IceIcons.Share)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Imports M3U, M3U8 and PLS. Tracks match by file path first, " +
                    "then by title and artist; anything unmatched is listed " +
                    "before the playlist is created.",
                style = IceType.metadata, color = tokens.textTertiary
            )
        }
    }

    openDef?.let { def ->
        val matched = SmartPlaylists.evaluate(def, facts, System.currentTimeMillis())
            .mapNotNull { byId[it.songId] }
        IceSheet(
            title = def.name,
            subtitle = "${matched.size} songs · " +
                if (def.rules.isEmpty()) "all tracks"
                else def.rules.joinToString(" · ") { it.describe() },
            onDismiss = { openDef = null }
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IceButton("Play", {
                    if (matched.isNotEmpty()) onPlaySongs(matched, false)
                    openDef = null
                }, icon = IceIcons.Play, enabled = matched.isNotEmpty())
                IceButton("Shuffle", {
                    if (matched.isNotEmpty()) onPlaySongs(matched, true)
                    openDef = null
                }, primary = false, icon = IceIcons.Shuffle, enabled = matched.isNotEmpty())
                IceButton("Queue", {
                    onQueueSongs(matched)
                    openDef = null
                }, primary = false, icon = IceIcons.Queue, enabled = matched.isNotEmpty())
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IceButton("Export M3U8", {
                    exportSnapshot = def.name to PlaylistIO.writeM3u(
                        def.name,
                        matched.map {
                            PlaylistIO.ExportTrack(it.path, it.title, it.artist, it.durationMs)
                        }
                    )
                    snapshotPicker.launch(
                        def.name.replace(Regex("[^A-Za-z0-9 _-]"), "_") + ".m3u8"
                    )
                }, primary = false, icon = IceIcons.Share, enabled = matched.isNotEmpty())
                if (!def.isPreset) {
                    IceButton("Edit rules", {
                        editingDef = def
                        openDef = null
                        showBuilder = true
                    }, primary = false, icon = IceIcons.Edit)
                    IceButton("Delete", {
                        saveDefs(customDefs.filter { it.id != def.id })
                        openDef = null
                        onStatus("Smart playlist deleted")
                    }, primary = false, danger = true, icon = IceIcons.Trash)
                }
            }
            Spacer(Modifier.height(14.dp))
            if (matched.isEmpty()) {
                Text(
                    "No tracks match these rules right now. The playlist " +
                        "updates itself as your library changes.",
                    style = IceType.body, color = tokens.textSecondary
                )
            } else {
                LazyColumn(
                    Modifier.heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    items(matched, key = { it.id }) { song ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(tokens.radius(14.dp)))
                                .clickable(role = Role.Button) {
                                    onPlaySongs(matched, false)
                                    openDef = null
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    song.title, style = IceType.bodyMedium,
                                    color = tokens.textPrimary, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${song.artist} · ${song.album}",
                                    style = IceType.metadata,
                                    color = tokens.textSecondary, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                formatDuration(song.durationMs),
                                style = IceType.metadata, color = tokens.textTertiary
                            )
                        }
                    }
                }
            }
        }
    }

    if (showBuilder) {
        SmartPlaylistBuilderSheet(
            initial = editingDef,
            onDismiss = { showBuilder = false },
            onSave = { def ->
                val existing = customDefs.firstOrNull { it.id == def.id }
                saveDefs(
                    if (existing == null) customDefs + def
                    else customDefs.map { if (it.id == def.id) def else it }
                )
                showBuilder = false
                onStatus("Smart playlist \"${def.name}\" saved")
            }
        )
    }

    importPreview?.let { preview ->
        var name by remember(preview) { mutableStateOf(preview.parsed.name) }
        IceSheet(
            title = "Import playlist",
            subtitle = "${preview.parsed.format.uppercase()} · " +
                "${preview.result.matchedSongIds.size} matched · " +
                "${preview.result.unmatched.size} unmatched" +
                if (preview.result.duplicatesSkipped > 0) {
                    " · ${preview.result.duplicatesSkipped} duplicates skipped"
                } else "",
            onDismiss = { importPreview = null }
        ) {
            IceTextField(name, { name = it }, "Playlist name")
            if (preview.result.unmatched.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    "Not in your library (skipped):",
                    style = IceType.bodyMedium, color = tokens.textPrimary
                )
                Spacer(Modifier.height(6.dp))
                LazyColumn(Modifier.heightIn(max = 180.dp)) {
                    items(preview.result.unmatched) { entry ->
                        Text(
                            "• ${entry.displayName()}",
                            style = IceType.metadata, color = tokens.textSecondary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(vertical = 2.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IceButton("Create playlist", {
                    val playlistName = name.trim().ifBlank { "Imported playlist" }
                    importPreview = null
                    scope.launch {
                        val message = withContext(Dispatchers.IO) {
                            try {
                                val dao = IceDatabase.get(context).dao()
                                val id = dao.createPlaylist(
                                    PlaylistEntity(name = playlistName)
                                )
                                preview.result.matchedSongIds
                                    .forEachIndexed { index, songId ->
                                        dao.addPlaylistSong(
                                            PlaylistSongEntity(id, songId, index)
                                        )
                                    }
                                "Imported \"$playlistName\" with " +
                                    "${preview.result.matchedSongIds.size} songs"
                            } catch (e: Exception) {
                                "Import failed: ${e.message}"
                            }
                        }
                        onStatus(message)
                        onLibraryChanged()
                    }
                }, icon = IceIcons.Check, enabled = preview.result.matchedSongIds.isNotEmpty())
                IceButton("Cancel", { importPreview = null }, primary = false)
            }
        }
    }
}

private fun displayNameForUri(context: android.content.Context, uri: Uri): String {
    return try {
        context.contentResolver.query(
            uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
            null, null, null
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) ?: "" else ""
        } ?: ""
    } catch (_: Exception) {
        ""
    }
}

// ---------------------------------------------------------------------------
// Smart playlist rule builder
// ---------------------------------------------------------------------------

@Composable
private fun SmartPlaylistBuilderSheet(
    initial: SmartPlaylistDef?,
    onDismiss: () -> Unit,
    onSave: (SmartPlaylistDef) -> Unit
) {
    val tokens = LocalIce.current
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var rules by remember {
        mutableStateOf(
            initial?.rules?.ifEmpty { null }
                ?: listOf(SmartRule(SmartField.ARTIST, SmartOperator.CONTAINS, ""))
        )
    }
    var sort by remember { mutableStateOf(initial?.sort ?: SmartSort.TITLE) }
    var limitText by remember {
        mutableStateOf(initial?.limit?.takeIf { it > 0 }?.toString() ?: "")
    }

    IceSheet(
        title = if (initial == null) "New smart playlist" else "Edit smart playlist",
        subtitle = "All rules must match (AND)",
        onDismiss = onDismiss
    ) {
        Column(
            Modifier.heightIn(max = 520.dp)
                .verticalScroll(rememberScrollState())
        ) {
            IceTextField(name, { name = it }, "Name")
            Spacer(Modifier.height(14.dp))
            rules.forEachIndexed { index, rule ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    RuleDropdown(
                        label = rule.field.label,
                        options = SmartField.entries.map { it.label },
                        onPick = { picked ->
                            val field = SmartField.entries[picked]
                            val operator = operatorsFor(field).first()
                            rules = rules.mapIndexed { i, r ->
                                if (i == index) SmartRule(field, operator, r.value) else r
                            }
                        },
                        modifier = Modifier.weight(1.2f)
                    )
                    RuleDropdown(
                        label = rule.operator.label,
                        options = operatorsFor(rule.field).map { it.label },
                        onPick = { picked ->
                            val operator = operatorsFor(rule.field)[picked]
                            rules = rules.mapIndexed { i, r ->
                                if (i == index) r.copy(operator = operator) else r
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                    if (rules.size > 1) {
                        GlassIconButton(
                            IceIcons.Close, "Remove rule",
                            { rules = rules.filterIndexed { i, _ -> i != index } },
                            size = 36.dp, iconSize = 16.dp, glass = false,
                            tint = tokens.textSecondary
                        )
                    }
                }
                if (!rule.field.boolean) {
                    Spacer(Modifier.height(6.dp))
                    IceTextField(
                        rule.value,
                        { value ->
                            rules = rules.mapIndexed { i, r ->
                                if (i == index) r.copy(value = value) else r
                            }
                        },
                        if (rule.field.numeric) "Value (number)" else "Value"
                    )
                }
                Spacer(Modifier.height(12.dp))
            }
            IceChip("Add rule", selected = false, onClick = {
                rules = rules + SmartRule(SmartField.GENRE, SmartOperator.CONTAINS, "")
            }, icon = IceIcons.Plus)
            Spacer(Modifier.height(16.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Sort by", style = IceType.caption,
                        color = tokens.textSecondary
                    )
                    Spacer(Modifier.height(6.dp))
                    RuleDropdown(
                        label = sort.label,
                        options = SmartSort.entries.map { it.label },
                        onPick = { sort = SmartSort.entries[it] },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Column(Modifier.weight(1f)) {
                    IceTextField(limitText, { limitText = it.filter { c -> c.isDigit() } }, "Limit (optional)")
                }
            }
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IceButton("Save", {
                    val now = System.currentTimeMillis()
                    onSave(
                        SmartPlaylistDef(
                            id = initial?.id ?: "smart-$now",
                            name = name.trim(),
                            rules = rules.filter {
                                it.field.boolean || it.value.isNotBlank()
                            },
                            sort = sort,
                            limit = limitText.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                            createdAt = initial?.createdAt?.takeIf { it > 0 } ?: now,
                            updatedAt = now
                        )
                    )
                }, icon = IceIcons.Check, enabled = name.isNotBlank())
                IceButton("Cancel", onDismiss, primary = false)
            }
        }
    }
}

@Composable
private fun RuleDropdown(
    label: String,
    options: List<String>,
    onPick: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalIce.current
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(tokens.radius(14.dp)))
                .background(tokens.glassFill)
                .border(
                    1.dp, tokens.hairline,
                    RoundedCornerShape(tokens.radius(14.dp))
                )
                .clickable(role = Role.Button) { open = true }
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                label, style = IceType.bodyMedium, color = tokens.textPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(
                IceIcons.ChevronDown, contentDescription = null,
                tint = tokens.textSecondary, modifier = Modifier.size(16.dp)
            )
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shadowElevation = 0.dp,
            modifier = Modifier
                .background(tokens.surface, RoundedCornerShape(tokens.radius(18.dp)))
                .border(1.dp, tokens.hairline, RoundedCornerShape(tokens.radius(18.dp)))
                .heightIn(max = 320.dp)
        ) {
            options.forEachIndexed { index, option ->
                DropdownMenuItem(
                    text = {
                        Text(option, style = IceType.bodyMedium, color = tokens.textPrimary)
                    },
                    onClick = { open = false; onPick(index) }
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Library health
// ---------------------------------------------------------------------------

/** Probe cap: corruption probing is bounded so huge libraries stay fast. */
private const val HEALTH_PROBE_LIMIT = 1000

suspend fun scanLibraryHealth(
    context: android.content.Context,
    songs: List<Song>,
    playlists: List<PlaylistEntity>,
    playlistSongs: List<PlaylistSongEntity>,
    onProgress: (Int, Int) -> Unit = { _, _ -> }
): List<HealthIssue> = withContext(Dispatchers.IO) {
    val probes = ArrayList<TrackProbeInput>()
    songs.forEachIndexed { index, song ->
        if (index % 25 == 0) onProgress(index, songs.size)
        val readable = try {
            val descriptor = context.contentResolver
                .openFileDescriptor(song.uri, "r")
            if (descriptor != null) {
                descriptor.use { it.statSize != 0L }
            } else {
                context.contentResolver.openInputStream(song.uri)?.use {
                    it.read() >= 0
                } ?: false
            }
        } catch (_: Exception) {
            false
        }
        var probeOk: Boolean? = null
        var probeError = ""
        if (readable && index < HEALTH_PROBE_LIMIT) {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(context, song.uri, null)
                var hasAudio = false
                for (track in 0 until extractor.trackCount) {
                    val mime = extractor.getTrackFormat(track)
                        .getString(android.media.MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("audio/")) hasAudio = true
                }
                probeOk = hasAudio
                if (!hasAudio) probeError = "no playable audio track"
            } catch (e: Exception) {
                probeOk = false
                probeError = e.message ?: "could not be probed"
            } finally {
                try { extractor.release() } catch (_: Exception) {}
            }
        }
        probes += TrackProbeInput(
            song.id, song.title, song.artist, readable, probeOk, probeError
        )
    }
    onProgress(songs.size, songs.size)

    val manifest = PermanentMusicMetadataManager.loadManifest(context)
    val libraryIds = songs.map { it.id }.toSet()
    val preservedByPlaylist = HashMap<Long, Map<Long, PreservedTrackRef>>()
    for (playlist in playlists) {
        val preserved = manifest.playlists.firstOrNull {
            it.createdAt == playlist.createdAt && playlist.createdAt > 0
        } ?: manifest.playlists.firstOrNull {
            ArtworkMatching.normalize(it.name) ==
                ArtworkMatching.normalize(playlist.name)
        }
        if (preserved != null) {
            preservedByPlaylist[playlist.id] =
                preserved.tracks.associateBy { it.mediaStoreId }
        }
    }
    val playlistInputs = playlistSongs.map { entry ->
        val ref = preservedByPlaylist[entry.playlistId]?.get(entry.songId)
        PlaylistEntryInput(
            playlistId = entry.playlistId,
            playlistName = playlists.firstOrNull { it.id == entry.playlistId }
                ?.name ?: "Playlist",
            songId = entry.songId,
            existsInLibrary = entry.songId in libraryIds,
            preservedTitle = ref?.title ?: "",
            preservedArtist = ref?.artist ?: "",
            preservedAlbum = ref?.album ?: "",
            preservedDurationMs = ref?.durationMs ?: 0
        )
    }

    val exactKeys = songs.map {
        PermanentCore.stableKey(it.title, it.artist, it.album, it.durationMs)
    }.toSet()
    val metadataInputs = manifest.entries.map { entry ->
        OrphanMetadataInput(
            stableKey = entry.stableKey, title = entry.title,
            artist = entry.artist, album = entry.album,
            durationMs = entry.durationMs,
            artworkFile = entry.artworkFile,
            lyricsFiles = listOf(
                entry.lyricsSyncedFile, entry.lyricsPlainFile,
                entry.lyricsEditedFile
            ).filter { it.isNotBlank() },
            matchedSongId = if (entry.stableKey in exactKeys ||
                entry.mediaStoreId in libraryIds
            ) entry.mediaStoreId.coerceAtLeast(1) else 0
        )
    }
    val referenced = HashSet<String>()
    for (entry in manifest.entries) {
        if (entry.artworkFile.isNotBlank()) referenced += entry.artworkFile
        listOf(
            entry.lyricsSyncedFile, entry.lyricsPlainFile, entry.lyricsEditedFile
        ).filter { it.isNotBlank() }.forEach { referenced += it }
    }
    if (manifest.globalArtworkFile.isNotBlank()) {
        referenced += manifest.globalArtworkFile
    }
    val permanentFiles =
        PermanentMusicMetadataManager.listPermanent(context, "artwork")
            .map { "artwork/$it" } +
            PermanentMusicMetadataManager.listPermanent(context, "lyrics")
                .map { "lyrics/$it" }

    LibraryHealth.classify(
        probes = probes,
        playlistEntries = playlistInputs,
        metadata = metadataInputs,
        referencedFiles = referenced,
        permanentFiles = permanentFiles,
        library = songs.map {
            LibraryTrackInfo(it.id, it.path, it.title, it.artist, it.album, it.durationMs)
        }
    )
}

@Composable
fun LibraryHealthScreen(
    songs: List<Song>,
    playlists: List<PlaylistEntity>,
    playlistSongs: List<PlaylistSongEntity>,
    onBack: () -> Unit,
    onLibraryChanged: () -> Unit,
    onStatus: (String) -> Unit
) {
    val context = LocalContext.current
    val tokens = LocalIce.current
    val scope = rememberCoroutineScope()

    var issues by remember { mutableStateOf<List<HealthIssue>?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var confirmAction by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }

    fun rescan() {
        scanning = true
        scope.launch {
            issues = scanLibraryHealth(context, songs, playlists, playlistSongs) { done, _ ->
                progress = done
            }
            scanning = false
        }
    }

    val deleteAudioLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            onStatus("Audio files deleted")
            onLibraryChanged()
            rescan()
        } else {
            onStatus("Deletion cancelled — files kept")
        }
    }

    fun afterCleanup(message: String) {
        onStatus(message)
        onLibraryChanged()
        rescan()
    }

    Column(
        Modifier.fillMaxSize().statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 28.dp)
    ) {
        Row(
            Modifier.fillMaxWidth()
                .padding(start = 14.dp, end = 20.dp, top = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GlassIconButton(IceIcons.ChevronLeft, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            Column {
                Text("Library Health", style = IceType.screenTitle, color = tokens.textPrimary)
                Text(
                    "Missing, corrupted, broken and orphaned items",
                    style = IceType.metadata, color = tokens.textSecondary
                )
            }
        }

        Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
            GlassSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(tokens.radius(26.dp))
            ) {
                Column(Modifier.padding(18.dp)) {
                    Text(
                        "Checks every library file is readable, probes up to " +
                            "$HEALTH_PROBE_LIMIT tracks for corruption, and looks " +
                            "for broken playlist entries and orphaned preserved " +
                            "artwork/lyrics. Nothing is removed without your " +
                            "confirmation, and audio files are only deleted " +
                            "through the system consent dialog.",
                        style = IceType.body, color = tokens.textSecondary
                    )
                    Spacer(Modifier.height(14.dp))
                    if (scanning) {
                        LinearProgressIndicator(
                            progress = {
                                if (songs.isEmpty()) 0f
                                else progress.toFloat() / songs.size.toFloat()
                            },
                            modifier = Modifier.fillMaxWidth(),
                            color = tokens.accent,
                            trackColor = tokens.surfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Scanning $progress/${songs.size} tracks…",
                            style = IceType.metadata, color = tokens.textSecondary
                        )
                    } else {
                        IceButton(
                            if (issues == null) "Scan library" else "Scan again",
                            { rescan() }, icon = IceIcons.Check
                        )
                    }
                    if (songs.size > HEALTH_PROBE_LIMIT) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Corruption probing is bounded to the first " +
                                "$HEALTH_PROBE_LIMIT tracks; readability is " +
                                "checked for all ${songs.size}.",
                            style = IceType.metadata, color = tokens.textTertiary
                        )
                    }
                }
            }
        }

        val currentIssues = issues
        if (currentIssues != null && !scanning) {
            if (currentIssues.isEmpty()) {
                Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                    GlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(tokens.radius(26.dp))
                    ) {
                        Column(Modifier.padding(18.dp)) {
                            Text(
                                "Everything looks healthy",
                                style = IceType.songTitle, color = tokens.textPrimary
                            )
                            Text(
                                "No missing or corrupted files, broken playlist " +
                                    "entries, or orphaned preserved metadata found.",
                                style = IceType.body, color = tokens.textSecondary
                            )
                        }
                    }
                }
            }
            for (kind in HealthIssueKind.entries) {
                val group = currentIssues.filter { it.kind == kind }
                if (group.isEmpty()) continue
                Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                    Text(
                        "${kind.label.uppercase()} (${group.size})",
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
                        Column(Modifier.padding(18.dp)) {
                            group.take(30).forEach { issue ->
                                Column(Modifier.padding(vertical = 5.dp)) {
                                    Text(
                                        issue.title, style = IceType.bodyMedium,
                                        color = tokens.textPrimary, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        issue.detail +
                                            if (issue.rematchSongId > 0) {
                                                " · can rematch to ${issue.rematchTitle}"
                                            } else "",
                                        style = IceType.metadata,
                                        color = tokens.textSecondary
                                    )
                                }
                            }
                            if (group.size > 30) {
                                Text(
                                    "…and ${group.size - 30} more",
                                    style = IceType.metadata, color = tokens.textTertiary
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                            HealthActions(
                                kind = kind,
                                group = group,
                                songs = songs,
                                onConfirm = { title, action ->
                                    confirmAction = title to action
                                },
                                onDone = { afterCleanup(it) },
                                onDeleteAudio = { uris ->
                                    if (Build.VERSION.SDK_INT >= 30) {
                                        try {
                                            val pending = MediaStore.createDeleteRequest(
                                                context.contentResolver, uris
                                            )
                                            deleteAudioLauncher.launch(
                                                IntentSenderRequest.Builder(
                                                    pending.intentSender
                                                ).build()
                                            )
                                        } catch (e: Exception) {
                                            onStatus("Could not request deletion: ${e.message}")
                                        }
                                    } else {
                                        scope.launch {
                                            val deleted = withContext(Dispatchers.IO) {
                                                uris.count { uri ->
                                                    try {
                                                        context.contentResolver
                                                            .delete(uri, null, null) > 0
                                                    } catch (_: Exception) {
                                                        false
                                                    }
                                                }
                                            }
                                            afterCleanup("Deleted $deleted audio files")
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    confirmAction?.let { (title, action) ->
        ConfirmSheet(
            title = title,
            message = "This only changes ICE's library index, playlists and " +
                "preserved metadata — audio files are not touched. " +
                "This cannot be undone.",
            confirmLabel = "Continue",
            onDismiss = { confirmAction = null },
            onConfirm = {
                confirmAction = null
                action()
            }
        )
    }
}

@Composable
private fun HealthActions(
    kind: HealthIssueKind,
    group: List<HealthIssue>,
    songs: List<Song>,
    onConfirm: (String, () -> Unit) -> Unit,
    onDone: (String) -> Unit,
    onDeleteAudio: (List<Uri>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val byId = remember(songs) { songs.associateBy { it.id } }

    when (kind) {
        HealthIssueKind.MISSING_FILE, HealthIssueKind.CORRUPT_FILE -> {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                IceButton("Remove from favorites & playlists", {
                    onConfirm("Remove ${group.size} tracks from ICE lists?") {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                val dao = IceDatabase.get(context).dao()
                                val ids = group.map { it.songId }.toSet()
                                val entries = dao.playlistSongs()
                                    .filter { it.songId in ids }
                                for (id in ids) dao.removeFavorite(id)
                                for (entry in entries) {
                                    dao.removePlaylistSong(entry.playlistId, entry.songId)
                                }
                                for (row in dao.metadataIndex()) {
                                    if (row.songId in ids) {
                                        dao.deleteMetadataIndexRow(row.stableKey)
                                    }
                                }
                            }
                            onDone("Removed from favorites, playlists and index")
                        }
                    }
                }, primary = false)
                IceButton("Delete audio files…", {
                    val uris = group.mapNotNull { byId[it.songId]?.uri }
                    if (uris.isNotEmpty()) onDeleteAudio(uris)
                }, primary = false, danger = true, icon = IceIcons.Trash)
                Text(
                    "Audio deletion asks for system consent and removes the " +
                        "actual files.",
                    style = IceType.metadata,
                    color = LocalIce.current.textTertiary
                )
            }
        }
        HealthIssueKind.BROKEN_PLAYLIST_ENTRY -> {
            val repairable = group.filter { it.rematchSongId > 0 }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (repairable.isNotEmpty()) {
                    IceButton("Repair ${repairable.size} by rematching", {
                        onConfirm("Repair playlist entries?") {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    val dao = IceDatabase.get(context).dao()
                                    for (issue in repairable) {
                                        dao.removePlaylistSong(
                                            issue.playlistId, issue.songId
                                        )
                                        val present = dao.playlistSongs()
                                            .any {
                                                it.playlistId == issue.playlistId &&
                                                    it.songId == issue.rematchSongId
                                            }
                                        if (!present) {
                                            dao.addPlaylistSong(
                                                PlaylistSongEntity(
                                                    issue.playlistId,
                                                    issue.rematchSongId,
                                                    dao.maxPlaylistPosition(
                                                        issue.playlistId
                                                    ) + 1
                                                )
                                            )
                                        }
                                    }
                                }
                                onDone("Repaired ${repairable.size} playlist entries")
                            }
                        }
                    }, primary = false)
                }
                IceButton("Remove broken entries", {
                    onConfirm("Remove ${group.size} broken entries?") {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                val dao = IceDatabase.get(context).dao()
                                for (issue in group) {
                                    dao.removePlaylistSong(issue.playlistId, issue.songId)
                                }
                            }
                            onDone("Broken playlist entries removed")
                        }
                    }
                }, primary = false, danger = true, icon = IceIcons.Trash)
            }
        }
        HealthIssueKind.ORPHAN_METADATA -> {
            val repairable = group.filter { it.rematchSongId > 0 }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (repairable.isNotEmpty()) {
                    IceButton("Repair ${repairable.size} by rematching", {
                        onConfirm("Rematch preserved metadata?") {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    PermanentMusicMetadataManager.updateManifest(context) { manifest ->
                                        manifest.copy(
                                            entries = manifest.entries.map { entry ->
                                                val issue = repairable.firstOrNull {
                                                    it.stableKey == entry.stableKey
                                                }
                                                val song = issue?.let { byId[it.rematchSongId] }
                                                if (issue == null || song == null) entry
                                                else entry.copy(
                                                    title = song.title,
                                                    artist = song.artist,
                                                    album = song.album,
                                                    durationMs = song.durationMs,
                                                    mediaStoreId = song.id,
                                                    updatedAt = System.currentTimeMillis()
                                                )
                                            }
                                        )
                                    }
                                }
                                onDone("Preserved metadata rematched")
                            }
                        }
                    }, primary = false)
                }
                IceButton("Delete orphan metadata", {
                    onConfirm("Delete ${group.size} orphan records?") {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                val keys = group.map { it.stableKey }.toSet()
                                val manifest = PermanentMusicMetadataManager
                                    .loadManifest(context)
                                for (entry in manifest.entries) {
                                    if (entry.stableKey !in keys) continue
                                    if (entry.artworkFile.isNotBlank()) {
                                        PermanentMusicMetadataManager.deletePermanent(
                                            context, "artwork/${entry.artworkFile}"
                                        )
                                    }
                                    listOf(
                                        entry.lyricsSyncedFile,
                                        entry.lyricsPlainFile,
                                        entry.lyricsEditedFile
                                    ).filter { it.isNotBlank() }.forEach { file ->
                                        PermanentMusicMetadataManager.deletePermanent(
                                            context, "lyrics/$file"
                                        )
                                    }
                                }
                                PermanentMusicMetadataManager.updateManifest(context) { m ->
                                    m.copy(entries = m.entries.filter {
                                        it.stableKey !in keys
                                    })
                                }
                                val dao = IceDatabase.get(context).dao()
                                for (key in keys) dao.deleteMetadataIndexRow(key)
                            }
                            onDone("Orphan preserved metadata deleted")
                        }
                    }
                }, primary = false, danger = true, icon = IceIcons.Trash)
            }
        }
        HealthIssueKind.ORPHAN_FILE -> {
            IceButton("Delete orphan files", {
                onConfirm("Delete ${group.size} orphan files?") {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            for (issue in group) {
                                PermanentMusicMetadataManager.deletePermanent(
                                    context, issue.fileName
                                )
                            }
                        }
                        onDone("Orphan preserved files deleted")
                    }
                }
            }, primary = false, danger = true, icon = IceIcons.Trash)
        }
    }
}
