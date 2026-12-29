package com.pro.ice

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Tag editor sheet (v2.13 feature 14), reached from the song menu
 * ("Edit metadata") and from Details. MP3 (ID3v2.3/2.4) and FLAC tags
 * are written into the file itself; other formats are honestly
 * read-only, with the pre-existing ICE-only metadata override kept as
 * the fallback so nothing that worked before stops working.
 */
@Composable
fun TagEditorSheet(
    song: Song,
    onDismiss: () -> Unit,
    /** File tags were written; library state should follow [Song]. */
    onWritten: (Song, String) -> Unit,
    /** ICE-only title/artist/album override (read-only formats). */
    onSaveIceOnly: (String, String, String) -> Unit
) {
    val tokens = LocalIce.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var loaded by remember(song.id) { mutableStateOf<TagEditorEngine.LoadedTags?>(null) }
    var title by remember(song.id) { mutableStateOf(song.title) }
    var artist by remember(song.id) { mutableStateOf(song.artist) }
    var album by remember(song.id) { mutableStateOf(song.album) }
    var albumArtist by remember(song.id) { mutableStateOf("") }
    var year by remember(song.id) {
        mutableStateOf(if (song.year > 0) song.year.toString() else "")
    }
    var track by remember(song.id) {
        mutableStateOf(if (song.track > 0) song.track.toString() else "")
    }
    var trackTotal by remember(song.id) { mutableStateOf("") }
    var genre by remember(song.id) { mutableStateOf(song.genre) }
    var saving by remember(song.id) { mutableStateOf(false) }
    var message by remember(song.id) { mutableStateOf<String?>(null) }
    var pendingTags by remember(song.id) { mutableStateOf<AudioTags?>(null) }

    LaunchedEffect(song.id) {
        val result = TagEditorEngine.loadTags(context, song)
        loaded = result
        if (result.error == null && result.format.writable) {
            // File tags are the truth being edited; fall back to library
            // values only where the file has nothing.
            title = result.tags.title.ifBlank { song.title }
            artist = result.tags.artist.ifBlank { song.artist }
            album = result.tags.album.ifBlank { song.album }
            albumArtist = result.tags.albumArtist
            year = when {
                result.tags.year > 0 -> result.tags.year.toString()
                song.year > 0 -> song.year.toString()
                else -> ""
            }
            track = when {
                result.tags.trackNumber > 0 -> result.tags.trackNumber.toString()
                song.track > 0 -> song.track.toString()
                else -> ""
            }
            trackTotal = if (result.tags.trackTotal > 0) {
                result.tags.trackTotal.toString()
            } else ""
            genre = result.tags.genre.ifBlank { song.genre }
        }
    }

    fun currentTags() = AudioTags(
        title = title.trim(),
        artist = artist.trim(),
        album = album.trim(),
        albumArtist = albumArtist.trim(),
        year = year.trim().toIntOrNull() ?: 0,
        trackNumber = track.trim().toIntOrNull() ?: 0,
        trackTotal = trackTotal.trim().toIntOrNull() ?: 0,
        genre = genre.trim()
    )

    var retryWrite by remember(song.id) {
        mutableStateOf<(AudioTags) -> Unit>({})
    }
    val consentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val tags = pendingTags
        pendingTags = null
        if (result.resultCode == Activity.RESULT_OK && tags != null) {
            retryWrite(tags)
        } else {
            message = "Approval was not granted, so the file was not modified."
        }
    }

    fun attemptWrite(tags: AudioTags, consentGranted: Boolean) {
        if (saving) return
        saving = true
        message = null
        scope.launch {
            when (val result = TagEditorEngine.writeTags(
                context, song, tags, consentGranted
            )) {
                is TagEditorEngine.WriteResult.Success -> {
                    saving = false
                    onWritten(result.updatedSong, result.message)
                }
                is TagEditorEngine.WriteResult.NeedsConsent -> {
                    // Keep the edit; the launcher callback retries it.
                    pendingTags = tags
                    saving = false
                    message = result.message
                    consentLauncher.launch(
                        IntentSenderRequest.Builder(result.intentSender).build()
                    )
                }
                is TagEditorEngine.WriteResult.Failed -> {
                    saving = false
                    message = result.message
                }
            }
        }
    }

    SideEffect { retryWrite = { tags -> attemptWrite(tags, consentGranted = true) } }

    IceSheet(title = "Edit tags", subtitle = song.title, onDismiss = onDismiss) {
        Column(
            Modifier
                .heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Artwork(song, 56.dp, corner = 14.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            loaded == null -> "Reading file tags…"
                            loaded!!.error != null -> "Tags unavailable"
                            loaded!!.format.writable ->
                                "${loaded!!.format.label} · written into the file"
                            else -> "${loaded!!.format.label} · read-only in ICE"
                        },
                        style = IceType.bodyMedium, color = tokens.textPrimary
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        when {
                            loaded?.error != null -> loaded!!.error!!
                            loaded?.format?.writable == true ->
                                "Embedded artwork, ReplayGain and unknown tags " +
                                    "are preserved. Original tags are backed up " +
                                    "to permanent storage first. Pause playback " +
                                    "of this song before saving."
                            loaded != null ->
                                TagEditorCore.readOnlyMessage(loaded!!.format)
                            else -> "Checking the file format…"
                        },
                        style = IceType.metadata, color = tokens.textSecondary
                    )
                }
                if (loaded == null || saving) {
                    CircularProgressIndicator(
                        color = tokens.accent, modifier = Modifier.size(22.dp)
                    )
                }
            }
            Spacer(Modifier.height(18.dp))
            IceTextField(title, { title = it }, "Title")
            Spacer(Modifier.height(12.dp))
            IceTextField(artist, { artist = it }, "Artist")
            Spacer(Modifier.height(12.dp))
            IceTextField(album, { album = it }, "Album")
            Spacer(Modifier.height(12.dp))
            IceTextField(albumArtist, { albumArtist = it }, "Album artist")
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    IceTextField(year, { year = it.filter { c -> c.isDigit() }.take(4) }, "Year")
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    IceTextField(track, { track = it.filter { c -> c.isDigit() }.take(4) }, "Track")
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    IceTextField(
                        trackTotal,
                        { trackTotal = it.filter { c -> c.isDigit() }.take(4) },
                        "of total"
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            IceTextField(genre, { genre = it }, "Genre")
            if (message != null) {
                Spacer(Modifier.height(14.dp))
                Text(message!!, style = IceType.metadata, color = tokens.accent)
            }
            Spacer(Modifier.height(20.dp))
            val writable = loaded?.format?.writable == true && loaded?.error == null
            Row {
                if (writable) {
                    IceButton(
                        if (saving) "Writing…" else "Write tags to file",
                        onClick = { attemptWrite(currentTags(), consentGranted = false) },
                        icon = IceIcons.Check,
                        enabled = !saving && title.isNotBlank()
                    )
                    Spacer(Modifier.width(10.dp))
                    IceButton(
                        "ICE only",
                        onClick = {
                            onSaveIceOnly(title.trim(), artist.trim(), album.trim())
                        },
                        primary = false,
                        enabled = !saving && title.isNotBlank()
                    )
                } else {
                    IceButton(
                        "Save in ICE only",
                        onClick = {
                            onSaveIceOnly(title.trim(), artist.trim(), album.trim())
                        },
                        icon = IceIcons.Check,
                        enabled = loaded != null && title.isNotBlank()
                    )
                    Spacer(Modifier.width(10.dp))
                    IceButton("Cancel", onClick = onDismiss, primary = false)
                }
            }
            if (writable) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "\"ICE only\" keeps the old behavior: title/artist/album " +
                        "change inside ICE without touching the file.",
                    style = IceType.caption, color = tokens.textTertiary
                )
            }
        }
    }
}
