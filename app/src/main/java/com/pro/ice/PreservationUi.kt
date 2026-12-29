package com.pro.ice

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings -> Artwork & Lyrics Preservation + Artwork Intelligence (v2.12).
 * Existing ICE glass and themes; no new design language.
 */
@Composable
fun PreservationScreen(
    songs: List<Song>,
    onBack: () -> Unit,
    onLibraryChanged: () -> Unit = {}
) {
    val context = LocalContext.current
    val tokens = LocalIce.current
    val scope = rememberCoroutineScope()
    val scan by ArtworkIntelligence.state.collectAsState()
    val review by ArtworkIntelligence.review.collectAsState()
    val status by PermanentMusicMetadataManager.status.collectAsState()

    var message by remember {
        mutableStateOf(PermanentPrefs.lastRecoveryMessage(context))
    }
    var mode by remember { mutableStateOf(PermanentPrefs.mode(context)) }
    var autoRetrieve by remember { mutableStateOf(PermanentPrefs.autoRetrieve(context)) }
    var autoUpgrade by remember { mutableStateOf(PermanentPrefs.autoUpgrade(context)) }
    var wifiOnly by remember { mutableStateOf(PermanentPrefs.wifiOnly(context)) }
    var autoBackup by remember { mutableStateOf(PermanentPrefs.autoBackup(context)) }
    var quality by remember { mutableStateOf(PermanentPrefs.qualityTarget(context)) }
    var safLabel by remember {
        mutableStateOf(
            if (PermanentPrefs.safTreeUri(context).isBlank()) {
                "Shared storage (default)"
            } else "Chosen folder"
        )
    }
    var stats by remember { mutableStateOf<IntArray?>(null) }
    var busy by remember { mutableStateOf(false) }
    var importPreview by remember {
        mutableStateOf<Pair<ByteArray, PermanentMusicMetadataManager.BundlePreview>?>(null)
    }

    LaunchedEffect(songs.size) {
        PermanentMusicMetadataManager.refreshStatus(context)
        ArtworkIntelligence.loadReview(context)
        stats = ArtworkIntelligence.libraryStats(context, songs)
    }

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                PermanentPrefs.setSafTreeUri(context, uri.toString())
                safLabel = "Chosen folder"
                message = "Permanent folder set. ICE will store Metadata/artwork, " +
                    "Metadata/lyrics and manifest.json there. After a reinstall, " +
                    "choose the same folder once to restore access."
                scope.launch {
                    val report = PermanentMusicMetadataManager.migratePrivateStorage(
                        context, songs
                    )
                    message = "Migrated ${report.artworkCopied} artwork and " +
                        "${report.lyricsCopied} lyrics into the chosen folder."
                    PermanentMusicMetadataManager.refreshStatus(context)
                }
            } catch (e: Exception) {
                message = "Could not keep access to that folder: ${e.message}"
            }
        }
    }

    val exportPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri: Uri? ->
        if (uri != null) {
            busy = true
            scope.launch {
                PermanentMusicMetadataManager.syncLibrary(context, songs)
                val bytes = PermanentMusicMetadataManager.exportBundle(context)
                message = if (bytes == null) {
                    "Export failed — nothing was written."
                } else {
                    withContext(Dispatchers.IO) {
                        try {
                            context.contentResolver.openOutputStream(uri, "wt")?.use {
                                it.write(bytes)
                            }
                            "Library backup exported (${bytes.size / 1024} KB): " +
                                "manifest, artwork, lyrics, favorites, playlists, " +
                                "Wrapped, discoveries and settings."
                        } catch (e: Exception) {
                            "Export failed: ${e.message}"
                        }
                    }
                }
                busy = false
            }
        }
    }

    val importPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            busy = true
            scope.launch {
                val bytes = withContext(Dispatchers.IO) {
                    try {
                        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    } catch (_: Exception) {
                        null
                    }
                }
                if (bytes == null) {
                    message = "Could not read that file."
                } else {
                    val preview = PermanentMusicMetadataManager.previewBundle(bytes)
                    if (preview == null) {
                        message = "That file is not an ICE library backup " +
                            "(no valid manifest)."
                    } else {
                        importPreview = bytes to preview
                    }
                }
                busy = false
            }
        }
    }

    Column(
        Modifier.fillMaxSize().statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 28.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 20.dp, top = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GlassIconButton(IceIcons.ChevronLeft, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            Column {
                Text("Preservation", style = IceType.screenTitle, color = tokens.textPrimary)
                Text(
                    "Artwork, lyrics & library · Artwork Intelligence",
                    style = IceType.metadata, color = tokens.textSecondary
                )
            }
        }

        PreservationSection("Permanent storage") {
            Text(
                "Artwork, lyrics, favorites, playlists, Wrapped history, Sound " +
                    "Search discoveries and important settings now live outside ICE's " +
                    "private storage, so they survive updates, uninstall/reinstall, " +
                    "cache clearing and database recreation — as long as the shared " +
                    "files themselves are not deleted. Library changes sync " +
                    "automatically; API keys are never preserved.",
                style = IceType.body, color = tokens.textSecondary
            )
            Spacer(Modifier.height(10.dp))
            Text("Location: $safLabel", style = IceType.bodyMedium, color = tokens.textPrimary)
            Text(
                PermanentMusicMetadataManager.locationLabel(context),
                style = IceType.metadata, color = tokens.textSecondary
            )
            val galleryMessage = PermanentPrefs.galleryMigrationMessage(context)
            if (galleryMessage.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(galleryMessage, style = IceType.metadata, color = tokens.textSecondary)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "${status.entries} preserved track records · ${status.artworkFiles} artwork · " +
                    "${status.lyricsFiles} lyrics · ${status.favorites} favorites · " +
                    "${status.playlists} playlists · ${status.listeningEvents} Wrapped events · " +
                    "${status.recognition} discoveries · ${status.storageBytes / 1024} KB stored",
                style = IceType.metadata, color = tokens.textSecondary
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IceButton("Choose folder", { folderPicker.launch(null) }, primary = false)
                if (PermanentPrefs.safTreeUri(context).isNotBlank()) {
                    IceButton("Use shared storage", {
                        PermanentPrefs.setSafTreeUri(context, "")
                        safLabel = "Shared storage (default)"
                        message = "Back to shared storage. Files in the chosen folder remain."
                    }, primary = false)
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Recommended: pick Music/ICE. ICE creates Metadata/artwork, " +
                    "Metadata/lyrics, Metadata/backups and manifest.json inside it.",
                style = IceType.metadata, color = tokens.textTertiary
            )
        }

        PreservationSection("Backup & recovery") {
            if (message.isNotBlank()) {
                Text(message, style = IceType.body, color = tokens.textSecondary)
                Spacer(Modifier.height(10.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IceButton("Restore metadata", {
                    busy = true
                    scope.launch {
                        val report = PermanentMusicMetadataManager.recover(context, songs)
                        message = report.message
                        onLibraryChanged()
                        stats = ArtworkIntelligence.libraryStats(context, songs)
                        busy = false
                    }
                }, enabled = !busy)
                IceButton("Verify integrity", {
                    busy = true
                    scope.launch {
                        message = PermanentMusicMetadataManager.verifyIntegrity(context).summary()
                        busy = false
                    }
                }, primary = false, enabled = !busy)
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IceButton(
                    "Export backup",
                    { exportPicker.launch("ice-library-backup.zip") },
                    primary = false, enabled = !busy
                )
                IceButton(
                    "Import backup",
                    { importPicker.launch(arrayOf("application/zip", "application/octet-stream")) },
                    primary = false, enabled = !busy
                )
            }
            Spacer(Modifier.height(10.dp))
            PreservationToggle(
                "Automatic metadata backup",
                "Daily manifest backup in Metadata/backups (newest 5 kept)",
                autoBackup
            ) {
                autoBackup = it
                PermanentPrefs.setAutoBackup(context, it)
            }
            IceButton("Back up now", {
                scope.launch {
                    val ok = PermanentMusicMetadataManager.autoBackup(context, force = true)
                    message = if (ok) "Manifest backup written to Metadata/backups."
                        else "Backup could not be written."
                }
            }, primary = false)
        }

        PreservationSection("Artwork Intelligence") {
            stats?.let { s ->
                Text(
                    "${s[0]} albums · ${s[1]} with artwork · ${s[2]} without · " +
                        "${s[3]} manually assigned (protected)",
                    style = IceType.metadata, color = tokens.textSecondary
                )
                Spacer(Modifier.height(10.dp))
            }
            Text("Enhancement mode", style = IceType.bodyMedium, color = tokens.textPrimary)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    "fill" to "Fill missing",
                    "improve" to "Improve",
                    "both" to "Both",
                    "review" to "Review all"
                ).forEach { (id, label) ->
                    IceChip(label, selected = mode == id, onClick = {
                        mode = id
                        PermanentPrefs.setMode(context, id)
                    })
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Manually assigned artwork is never replaced automatically. " +
                    "Uncertain matches wait for your review below.",
                style = IceType.metadata, color = tokens.textTertiary
            )
            PreservationToggle(
                "Automatically retrieve missing artwork",
                "iTunes, Deezer and MusicBrainz / Cover Art Archive",
                autoRetrieve
            ) {
                autoRetrieve = it
                PermanentPrefs.setAutoRetrieve(context, it)
            }
            PreservationToggle(
                "Automatically upgrade low-quality artwork",
                "Only verified, meaningfully better covers",
                autoUpgrade
            ) {
                autoUpgrade = it
                PermanentPrefs.setAutoUpgrade(context, it)
            }
            PreservationToggle(
                "Wi-Fi only",
                "Artwork retrieval and background scans wait for Wi-Fi",
                wifiOnly
            ) {
                wifiOnly = it
                PermanentPrefs.setWifiOnly(context, it)
            }
            Spacer(Modifier.height(6.dp))
            Text("Artwork quality target", style = IceType.bodyMedium, color = tokens.textPrimary)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(500 to "500 px", 1000 to "1000 px", 1500 to "1500 px").forEach { (px, label) ->
                    IceChip(label, selected = quality == px, onClick = {
                        quality = px
                        PermanentPrefs.setQualityTarget(context, px)
                    })
                }
            }
            Spacer(Modifier.height(14.dp))
            if (scan.running) {
                LinearProgressIndicator(
                    progress = {
                        if (scan.total == 0) 0f
                        else scan.scanned.toFloat() / scan.total.toFloat()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    color = tokens.accent,
                    trackColor = tokens.surfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "${scan.scanned}/${scan.total} albums · ${scan.missing} missing · " +
                        "${scan.filled} filled · ${scan.upgraded} upgraded · " +
                        "${scan.failed} no match · ${scan.reviewQueued} for review",
                    style = IceType.metadata, color = tokens.textSecondary
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (scan.paused) {
                        IceButton("Resume", {
                            ArtworkIntelligence.resumeScan(context, songs)
                        })
                    } else {
                        IceButton("Pause", { ArtworkIntelligence.pauseScan() }, primary = false)
                    }
                    IceButton("Cancel", {
                        ArtworkIntelligence.cancelBackgroundScan(context)
                    }, primary = false)
                }
            } else {
                if (scan.message.isNotBlank()) {
                    Text(scan.message, style = IceType.metadata, color = tokens.textSecondary)
                    Spacer(Modifier.height(10.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    IceButton("Scan library", {
                        ArtworkIntelligence.startScan(context, songs)
                    })
                    IceButton("Background scan", {
                        ArtworkIntelligence.enqueueBackgroundScan(context)
                        message = "Background artwork scan queued (WorkManager). " +
                            "It runs when the network allows and survives closing ICE."
                    }, primary = false)
                }
            }
        }

        importPreview?.let { (bytes, preview) ->
            IceSheet(
                title = "Import library backup?",
                subtitle = "Merges with your current library — nothing is deleted",
                onDismiss = { importPreview = null }
            ) {
                Text(
                    preview.summary(),
                    style = IceType.body, color = tokens.textSecondary
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Favorites, playlists, Wrapped events and discoveries merge " +
                        "additively and rematch to tracks in your library. " +
                        "Settings from the backup replace current settings.",
                    style = IceType.metadata, color = tokens.textTertiary
                )
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    IceButton("Import & merge", {
                        importPreview = null
                        busy = true
                        scope.launch {
                            message = PermanentMusicMetadataManager
                                .importBundle(context, bytes, songs)
                            PermanentMusicMetadataManager.refreshStatus(context)
                            onLibraryChanged()
                            busy = false
                        }
                    }, icon = IceIcons.Check)
                    IceButton("Cancel", { importPreview = null }, primary = false)
                }
            }
        }

        if (review.isNotEmpty()) {
            PreservationSection("Review matches (${review.size})") {
                Text(
                    "These covers were not certain enough to apply automatically.",
                    style = IceType.metadata, color = tokens.textSecondary
                )
                Spacer(Modifier.height(10.dp))
                review.forEach { item ->
                    Column(Modifier.padding(vertical = 8.dp)) {
                        Text(
                            "${item.title} — ${item.artist}",
                            style = IceType.bodyMedium, color = tokens.textPrimary
                        )
                        Text(
                            "${item.album} · ${item.source} · " +
                                "${(item.confidence * 100).toInt()}% match",
                            style = IceType.metadata, color = tokens.textSecondary
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            IceButton("Use this cover", {
                                val song = songs.firstOrNull { it.id == item.songId }
                                    ?: songs.firstOrNull {
                                        PermanentCore.stableKey(
                                            it.title, it.artist, it.album, it.durationMs
                                        ) == item.stableKey
                                    }
                                if (song == null) {
                                    message = "That track is no longer in the library."
                                } else {
                                    scope.launch {
                                        val ok = ArtworkIntelligence.approveReview(
                                            context, item, song
                                        )
                                        message = if (ok) "Cover applied and preserved."
                                            else "Could not download that cover."
                                        stats = ArtworkIntelligence.libraryStats(context, songs)
                                    }
                                }
                            })
                            IceButton("Dismiss", {
                                scope.launch {
                                    ArtworkIntelligence.dismissReview(context, item)
                                }
                            }, primary = false)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreservationSection(title: String, content: @Composable () -> Unit) {
    val tokens = LocalIce.current
    Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
        Text(
            title.uppercase(),
            style = IceType.caption.copy(
                letterSpacing = 1.6.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
            ),
            color = tokens.textTertiary,
            modifier = Modifier.padding(start = 6.dp, bottom = 9.dp)
        )
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(tokens.radius(26.dp)),
            strong = false
        ) {
            Column(Modifier.padding(18.dp)) { content() }
        }
    }
}

@Composable
private fun PreservationToggle(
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
