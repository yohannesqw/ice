package com.pro.ice

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

data class QueueEntry(val mediaId: String, val title: String, val artist: String, val song: Song?)

// ---------------------------------------------------------------------------
// Text field
// ---------------------------------------------------------------------------

@Composable
fun IceTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 12
) {
    val tokens = LocalIce.current
    Column(modifier.fillMaxWidth()) {
        Text(label, style = IceType.caption, color = tokens.textSecondary)
        Spacer(Modifier.height(7.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(tokens.radius(16.dp)))
                .background(tokens.glassFill)
                .border(
                    1.dp,
                    Brush.verticalGradient(listOf(tokens.glassBorderTop, tokens.glassBorderBottom)),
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
                singleLine = singleLine,
                minLines = minLines,
                maxLines = maxLines,
                textStyle = IceType.body.copy(color = tokens.textPrimary),
                cursorBrush = SolidColor(tokens.accent),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Queue
// ---------------------------------------------------------------------------

@Composable
fun QueueSheet(
    queue: List<QueueEntry>,
    currentIndex: Int,
    onDismiss: () -> Unit,
    onPlayIndex: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onRemove: (Int) -> Unit,
    onClearUpcoming: () -> Unit,
    onShuffleQueue: () -> Unit,
    onSaveAsPlaylist: () -> Unit
) {
    val tokens = LocalIce.current
    IceSheet(
        title = "Queue",
        subtitle = if (queue.isEmpty()) null else "${queue.size} songs · tap to play",
        onDismiss = onDismiss
    ) {
        if (queue.isEmpty()) {
            EmptyState(
                IceIcons.Queue, "Queue is empty",
                "Play a song and everything lined up next will appear here."
            )
            return@IceSheet
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { IceChip("Shuffle queue", false, onShuffleQueue, IceIcons.Shuffle) }
            item { IceChip("Save as playlist", false, onSaveAsPlaylist, IceIcons.Playlists) }
            item { IceChip("Clear upcoming", false, onClearUpcoming, IceIcons.Trash) }
        }
        Spacer(Modifier.height(14.dp))
        val listState = rememberLazyListState()
        LaunchedEffect(Unit) {
            if (currentIndex > 2) listState.scrollToItem(currentIndex - 1)
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.heightIn(max = 440.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            itemsIndexed(queue, key = { index, item -> "$index-${item.mediaId}" }) { index, item ->
                val current = index == currentIndex
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(tokens.radius(16.dp)))
                        .background(if (current) tokens.accent.copy(alpha = 0.12f) else Color.Transparent)
                        .clickable { onPlayIndex(index) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (item.song != null) {
                        Artwork(item.song, 44.dp, corner = 10.dp)
                    } else {
                        Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(tokens.radius(10.dp)))
                                .background(tokens.surfaceVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(IceIcons.Note, contentDescription = null, tint = tokens.textTertiary, modifier = Modifier.size(20.dp))
                        }
                    }
                    Spacer(Modifier.width(11.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            item.title,
                            style = IceType.songTitle.copy(fontSize = 14.sp),
                            color = if (current) tokens.accent else tokens.textPrimary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            if (current) "Now playing · ${item.artist}" else item.artist,
                            style = IceType.metadata.copy(fontSize = 12.sp),
                            color = tokens.textSecondary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    GlassIconButton(
                        IceIcons.ArrowUp, "Move up", { onMove(index, index - 1) },
                        size = 36.dp, iconSize = 17.dp, glass = false,
                        tint = if (index > 0) tokens.textSecondary else tokens.textTertiary.copy(alpha = 0.4f)
                    )
                    GlassIconButton(
                        IceIcons.ArrowDown, "Move down", { onMove(index, index + 1) },
                        size = 36.dp, iconSize = 17.dp, glass = false,
                        tint = if (index < queue.lastIndex) tokens.textSecondary else tokens.textTertiary.copy(alpha = 0.4f)
                    )
                    GlassIconButton(
                        IceIcons.Close, "Remove from queue", { onRemove(index) },
                        size = 36.dp, iconSize = 17.dp, glass = false, tint = tokens.danger
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Equalizer
// ---------------------------------------------------------------------------

@Composable
fun EqualizerSheet(onDismiss: () -> Unit) {
    val tokens = LocalIce.current
    val context = LocalContext.current
    val service = PlaybackService.instance
    var bands by remember { mutableStateOf<List<EqBand>>(emptyList()) }
    var presets by remember { mutableStateOf<List<String>>(emptyList()) }
    var enabled by remember { mutableStateOf(IcePrefs.eqEnabled(context)) }
    var bass by remember { mutableFloatStateOf(IcePrefs.bassStrength(context).toFloat()) }
    var virtualizer by remember { mutableFloatStateOf(IcePrefs.virtualizerStrength(context).toFloat()) }
    var virtualizerSupported by remember { mutableStateOf(false) }
    var checked by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(refreshTick) {
        // Effects attach to the player's audio session; give it a moment.
        repeat(6) {
            val svc = PlaybackService.instance
            if (svc != null && svc.ensureEffects()) {
                bands = svc.equalizerBands()
                presets = svc.equalizerPresets()
                virtualizerSupported = svc.virtualizerSupported()
                if (bands.isNotEmpty()) return@LaunchedEffect
            }
            delay(350L)
        }
        checked = true
    }
    LaunchedEffect(bands) { if (bands.isNotEmpty()) checked = true }

    IceSheet(title = "Equalizer", subtitle = "System audio effects", onDismiss = onDismiss) {
        if (bands.isEmpty()) {
            if (!checked) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = tokens.accent, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(12.dp))
                    Text("Connecting to audio effects…", style = IceType.body, color = tokens.textSecondary)
                }
            } else {
                EmptyState(
                    IceIcons.Equalizer, "Equalizer unavailable",
                    "Start playing a song first — effects attach to the active audio session. Some devices do not expose system effects at all."
                )
            }
            return@IceSheet
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Effects", style = IceType.bodyMedium, color = tokens.textPrimary)
                Text(
                    if (enabled) "Equalizer, bass and virtualizer are active" else "All effects are bypassed",
                    style = IceType.metadata, color = tokens.textSecondary
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = {
                    enabled = it
                    service?.setEqualizerEnabled(it)
                },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = tokens.onAccent,
                    checkedTrackColor = tokens.accent,
                    uncheckedThumbColor = tokens.textSecondary,
                    uncheckedTrackColor = tokens.surfaceVariant
                )
            )
        }
        if (presets.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text("Presets", style = IceType.label, color = tokens.textSecondary)
            Spacer(Modifier.height(9.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(presets.indices.toList()) { index ->
                    IceChip(presets[index], selected = false, onClick = {
                        service?.useEqualizerPreset(index)
                        refreshTick++
                    })
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        var showGraph by remember { mutableStateOf(IcePrefs.eqGraph(context)) }
        SettingsToggleRowEq(showGraph) {
            showGraph = it
            IcePrefs.setEqGraph(context, it)
        }
        if (showGraph) {
            EqResponseGraph(bands.map { it.levelMb.toFloat() }, bands.firstOrNull()?.minMb?.toFloat() ?: -1500f, bands.firstOrNull()?.maxMb?.toFloat() ?: 1500f, refreshTick)
            Spacer(Modifier.height(10.dp))
        }
        bands.forEach { band ->
            val range = (band.maxMb - band.minMb).toFloat().coerceAtLeast(1f)
            var level by remember(band.index, refreshTick) { mutableFloatStateOf(band.levelMb.toFloat()) }
            val label = when {
                band.centerHz >= 1000 -> "${band.centerHz / 1000} kHz"
                else -> "${band.centerHz} Hz"
            }
            LabeledSlider(
                label = label,
                valueText = String.format(java.util.Locale.US, "%+.1f dB", level / 100f),
                fraction = (level - band.minMb) / range,
                scope = SliderScope.Equalizer,
                zeroFraction = EqMapping.zeroFraction(band.minMb / 100f, band.maxMb / 100f),
                defaultFraction = EqMapping.zeroFraction(band.minMb / 100f, band.maxMb / 100f),
                valueFormatter = { f ->
                    String.format(java.util.Locale.US, "%+.1f dB", EqMapping.dbForFraction(f, band.minMb / 100f, band.maxMb / 100f))
                },
                onChange = { fraction ->
                    level = band.minMb + fraction * range
                    service?.setBandLevel(band.index, level.roundToInt().toShort())
                }
            )
        }
        Spacer(Modifier.height(6.dp))
        LabeledSlider(
            label = "Bass boost",
            valueText = "${(bass / 10f).roundToInt()}%",
            fraction = bass / 1000f,
            scope = SliderScope.Equalizer,
            defaultFraction = 0.25f,
            valueFormatter = { f -> "${(f * 100).roundToInt()}%" },
            onChange = {
                bass = it * 1000f
                service?.setBassStrength(bass.roundToInt().toShort())
            }
        )
        if (virtualizerSupported) {
            LabeledSlider(
                label = "Virtualizer",
                valueText = "${(virtualizer / 10f).roundToInt()}%",
                fraction = virtualizer / 1000f,
                scope = SliderScope.Equalizer,
                defaultFraction = 0f,
                valueFormatter = { f -> "${(f * 100).roundToInt()}%" },
                onChange = {
                    virtualizer = it * 1000f
                    service?.setVirtualizerStrength(virtualizer.roundToInt().toShort())
                }
            )
        }
        Spacer(Modifier.height(10.dp))
        IceButton("Reset effects", onClick = {
            service?.resetEqualizer()
            bass = 0f
            virtualizer = 0f
            refreshTick++
        }, primary = false, icon = IceIcons.Repeat)
    }
}

// ---------------------------------------------------------------------------
// Sleep timer & speed
// ---------------------------------------------------------------------------

@Composable
fun SleepTimerSheet(
    remainingMs: Long,
    hasCurrentTrack: Boolean,
    onDismiss: () -> Unit,
    onPick: (Int) -> Unit,
    onEndOfTrack: () -> Unit
) {
    val tokens = LocalIce.current
    var custom by remember { mutableFloatStateOf(20f) }
    IceSheet(title = "Sleep timer", onDismiss = onDismiss) {
        if (remainingMs > 0) {
            Text(
                "Playback stops in ${formatDuration(remainingMs)}.",
                style = IceType.bodyMedium, color = tokens.accent,
                modifier = Modifier.padding(bottom = 14.dp)
            )
        }
        listOf(5, 10, 15, 30, 45, 60).chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                row.forEach { minutes ->
                    Box(Modifier.weight(1f)) {
                        IceChip("$minutes min", selected = false, onClick = { onPick(minutes) })
                    }
                }
            }
            Spacer(Modifier.height(9.dp))
        }
        Spacer(Modifier.height(8.dp))
        LabeledSlider(
            label = "Custom duration",
            valueText = "${custom.roundToInt()} min",
            fraction = (custom - 1f) / 119f,
            scope = SliderScope.Playback,
            defaultFraction = 19f / 119f,
            valueFormatter = { f -> "${(1f + f * 119f).roundToInt()} min" },
            onChange = { custom = 1f + it * 119f }
        )
        Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            IceButton("Start ${custom.roundToInt()} min", onClick = { onPick(custom.roundToInt()) }, icon = IceIcons.Sleep)
            if (hasCurrentTrack) {
                IceButton("End of track", onClick = onEndOfTrack, primary = false)
            }
        }
        Spacer(Modifier.height(12.dp))
        IceChip("Turn off timer", selected = remainingMs == 0L, onClick = { onPick(0) })
    }
}

@Composable
fun SpeedSheet(
    speed: Float,
    onDismiss: () -> Unit,
    onPick: (Float) -> Unit
) {
    var value by remember { mutableFloatStateOf(speed) }
    IceSheet(title = "Playback speed", onDismiss = onDismiss) {
        LabeledSlider(
            label = "Speed",
            valueText = String.format(java.util.Locale.US, "%.2f×", value),
            fraction = (value - 0.5f) / 1.5f,
            scope = SliderScope.Playback,
            defaultFraction = 0.5f / 1.5f,
            valueFormatter = { f -> String.format(java.util.Locale.US, "%.2f×", 0.5f + f * 1.5f) },
            onChange = {
                value = 0.5f + it * 1.5f
                onPick(value)
            }
        )
        Spacer(Modifier.height(8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(listOf(0.75f, 1f, 1.25f, 1.5f, 2f)) { preset ->
                IceChip(
                    String.format(java.util.Locale.US, "%.2f×", preset),
                    selected = kotlin.math.abs(value - preset) < 0.01f,
                    onClick = { value = preset; onPick(preset) }
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Lyrics (v2.1 automated discovery)
// ---------------------------------------------------------------------------

@Composable
fun LyricsSheet(
    song: Song,
    positionMs: Long,
    isCurrent: Boolean,
    dynamicColor: Boolean,
    onDismiss: () -> Unit,
    onSeek: (Long) -> Unit
) {
    val tokens = LocalIce.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val query = remember(song.id) { LyricsQuery.from(song) }
    var entity by remember(song.id) { mutableStateOf<LyricsEntity?>(null) }
    var loading by remember(song.id) { mutableStateOf(true) }
    var searching by remember(song.id) { mutableStateOf(false) }
    var message by remember(song.id) { mutableStateOf<String?>(null) }
    var candidates by remember(song.id) { mutableStateOf<List<LyricsCandidate>>(emptyList()) }
    var showCandidates by remember(song.id) { mutableStateOf(false) }
    var editing by remember(song.id) { mutableStateOf(false) }
    var editText by remember(song.id) { mutableStateOf("") }
    var textScale by remember { mutableFloatStateOf(IcePrefs.lyricsTextScale(context)) }
    var displayMode by remember { mutableStateOf(IcePrefs.lyricsDisplayMode(context)) }
    var translationConsent by remember {
        mutableStateOf(IcePrefs.lyricsTranslationConsent(context))
    }
    var translationEmail by remember {
        mutableStateOf(IcePrefs.lyricsTranslationEmail(context))
    }
    var translationRecord by remember(song.id) {
        mutableStateOf<TranslationRecord?>(null)
    }
    var translating by remember(song.id) { mutableStateOf(false) }
    var translationMessage by remember(song.id) { mutableStateOf<String?>(null) }
    var showEmailField by remember(song.id) { mutableStateOf(false) }
    var alignment by remember { mutableStateOf(IcePrefs.lyricsAlignment(context)) }
    var offsetMs by remember(song.id) { mutableLongStateOf(0L) }
    val ambient = rememberDominantColor(song, dynamicColor)
    val globalOffset = remember { IcePrefs.lyricsGlobalOffsetMs(context) }

    fun applyOutcome(outcome: LyricsOutcome) {
        when (outcome) {
            is LyricsOutcome.Found -> {
                entity = outcome.entity
                offsetMs = outcome.entity.offsetMs
                message = null
                candidates = emptyList()
                showCandidates = false
            }
            is LyricsOutcome.Ambiguous -> {
                candidates = outcome.candidates
                showCandidates = true
                message = "Several possible matches — choose the right one."
            }
            is LyricsOutcome.Unavailable -> message = outcome.message
            LyricsOutcome.Disabled -> message = "Automatic lyrics search is off."
        }
    }

    fun search(force: Boolean) {
        if (searching) return
        if (force && entity?.format == "manual") {
            message = "These are your manual lyrics and are never overwritten. Delete them first to search again."
            return
        }
        searching = true
        message = null
        scope.launch {
            val outcome = LyricsRepository.ensureLyrics(
                context, query, force = force,
                persist = IcePrefs.lyricsAutoDownload(context) || force,
                allowNetwork = true
            )
            applyOutcome(outcome)
            searching = false
            loading = false
        }
    }

    LaunchedEffect(song.id) {
        val cached = LyricsRepository.cached(context, song.id)
        if (cached != null) {
            entity = cached
            offsetMs = cached.offsetMs
            loading = false
        } else if (IcePrefs.lyricsAutoSearch(context)) {
            search(force = false)
        } else {
            loading = false
            message = "Automatic lyrics search is off. Search now or add lyrics manually."
        }
    }

    IceSheet(title = song.title, subtitle = "${song.artist} · Lyrics", onDismiss = onDismiss) {
        when {
            editing -> {
                IceTextField(
                    value = editText,
                    onValueChange = { editText = it },
                    label = "Lyrics (plain text or synced .lrc)",
                    singleLine = false,
                    minLines = 9,
                    maxLines = 14
                )
                Spacer(Modifier.height(9.dp))
                Text(
                    "Manual lyrics are never overwritten by automatic search. Synced lines like [01:23.45] Lyric text highlight during playback.",
                    style = IceType.metadata, color = tokens.textSecondary
                )
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    IceButton("Save lyrics", onClick = {
                        scope.launch {
                            entity = LyricsRepository.saveManual(context, query, editText)
                            offsetMs = 0L
                            editing = false
                            message = null
                        }
                    }, icon = IceIcons.Check)
                    IceButton("Cancel", onClick = { editing = false }, primary = false)
                }
            }
            showCandidates && candidates.isNotEmpty() -> {
                Text(
                    message ?: "Choose a version",
                    style = IceType.body, color = tokens.textSecondary
                )
                Spacer(Modifier.height(12.dp))
                LazyColumn(
                    modifier = Modifier.heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    items(candidates) { candidate ->
                        GlassSurface(
                            modifier = Modifier.fillMaxWidth()
                                .clickable(role = Role.Button) {
                                    scope.launch {
                                        entity = LyricsRepository.saveCandidate(context, query, candidate)
                                        offsetMs = 0L
                                        showCandidates = false
                                        candidates = emptyList()
                                        message = null
                                    }
                                },
                            shape = RoundedCornerShape(tokens.radius(18.dp)),
                            strong = false
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                Text(candidate.title, style = IceType.songTitle, color = tokens.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${candidate.artist} · ${candidate.album}",
                                    style = IceType.metadata, color = tokens.textSecondary,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(5.dp))
                                Text(
                                    buildString {
                                        append(
                                            when {
                                                candidate.instrumental -> "Instrumental"
                                                candidate.hasSynced -> "Synced lyrics"
                                                else -> "Plain lyrics"
                                            }
                                        )
                                        if (candidate.durationSec > 0) {
                                            append(" · ${formatDuration((candidate.durationSec * 1000).toLong())}")
                                        }
                                        append(" · via LRCLIB")
                                    },
                                    style = IceType.caption, color = tokens.accent
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    if (entity != null) {
                        IceChip("Back to lyrics", false, { showCandidates = false })
                    }
                    IceChip("Add manually", false, {
                        editText = entity?.text ?: ""
                        editing = true
                    }, IceIcons.Edit)
                }
            }
            loading || searching -> {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 34.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(color = tokens.accent, modifier = Modifier.size(34.dp))
                    Spacer(Modifier.height(16.dp))
                    Text(
                        if (searching) "Searching for lyrics…" else "Loading lyrics…",
                        style = IceType.bodyMedium, color = tokens.textPrimary
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        "Matching title, artist, album and duration via LRCLIB",
                        style = IceType.metadata, color = tokens.textSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            }
            entity == null -> {
                EmptyState(
                    icon = IceIcons.Lyrics,
                    title = "No lyrics yet",
                    message = message ?: "ICE could not find lyrics for this song. Check the title and artist metadata, or add lyrics manually.",
                    actionLabel = "Search again",
                    onAction = { search(force = true) }
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center
                ) {
                    IceChip("Add manually", false, { editText = ""; editing = true }, IceIcons.Edit)
                }
            }
            else -> {
                val current = entity!!
                // Source badge + actions
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        IceChip(
                            label = when {
                                current.format == "instrumental" -> "Instrumental"
                                current.format == "manual" -> if (current.synced) "Manual · Synced" else "Manual"
                                current.source == "local" -> "Local .lrc"
                                current.synced -> "LRCLIB · Synced"
                                else -> "LRCLIB · Plain"
                            },
                            selected = true, onClick = {}
                        )
                    }
                    item {
                        IceChip("Refresh", false, { search(force = true) }, IceIcons.History)
                    }
                    item {
                        IceChip("Other versions", false, {
                            if (!searching) {
                                searching = true
                                scope.launch {
                                    try {
                                        candidates = LyricsRepository.searchCandidates(context, query)
                                        if (candidates.isEmpty()) {
                                            message = "No other versions found."
                                        } else {
                                            showCandidates = true
                                            message = "Choose a version to replace the current lyrics."
                                        }
                                    } catch (e: LyricsProviderException) {
                                        message = e.message
                                    }
                                    searching = false
                                }
                            }
                        }, IceIcons.Search)
                    }
                    item {
                        IceChip("Edit", false, { editText = current.text; editing = true }, IceIcons.Edit)
                    }
                    item {
                        IceChip("Delete", false, {
                            scope.launch {
                                LyricsRepository.deleteForSong(context, song.id)
                                entity = null
                                message = "Lyrics deleted. Search again or add them manually."
                            }
                        }, IceIcons.Trash)
                    }
                }
                if (message != null) {
                    Spacer(Modifier.height(9.dp))
                    Text(message!!, style = IceType.metadata, color = tokens.textSecondary)
                }
                Spacer(Modifier.height(12.dp))
                // Original / Transliteration / Translation (v2.13). The
                // original line always stays primary; the other text is
                // a secondary line under it.
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        IceChip("Original", displayMode == "original", {
                            displayMode = "original"
                            IcePrefs.setLyricsDisplayMode(context, displayMode)
                        })
                    }
                    item {
                        IceChip("Transliteration", displayMode == "transliteration", {
                            displayMode = "transliteration"
                            IcePrefs.setLyricsDisplayMode(context, displayMode)
                        })
                    }
                    item {
                        IceChip("Translation", displayMode == "translation", {
                            displayMode = "translation"
                            IcePrefs.setLyricsDisplayMode(context, displayMode)
                        })
                    }
                }
                Spacer(Modifier.height(14.dp))

                if (current.format == "instrumental") {
                    EmptyState(
                        icon = IceIcons.Note,
                        title = "Instrumental",
                        message = "This track is marked instrumental by the lyrics provider, so there are no lyrics to display."
                    )
                } else {
                    val lines = remember(current.text) { parseLyrics(current.text) }
                    val synced = lines.isSynced()
                    val activeIndex = if (isCurrent && synced) {
                        activeLyricIndex(lines, positionMs, offsetMs + globalOffset)
                    } else -1
                    val listState = rememberLazyListState()
                    LaunchedEffect(activeIndex) {
                        if (activeIndex >= 0) {
                            listState.animateScrollToItem((activeIndex - 2).coerceAtLeast(0))
                        }
                    }
                    // ---- Transliteration / translation (v2.13) ----
                    val lineTexts = remember(current.text) { lines.map { it.text } }
                    val langPair = remember(current.text) {
                        MyMemory.langPairFor(lineTexts)
                    }
                    val ethiopicLyrics = remember(current.text) {
                        EthiopicTransliterator.containsEthiopic(current.text)
                    }
                    fun startTranslation() {
                        if (translating || !translationConsent) return
                        translating = true
                        translationMessage = null
                        scope.launch {
                            when (val result = LyricsTranslator.translate(
                                context, song, lineTexts
                            ) { done, total ->
                                translationMessage =
                                    "Translating via MyMemory… $done of $total lines"
                            }) {
                                is LyricsTranslator.Result.Done -> {
                                    translationRecord = result.record
                                    translationMessage = result.message
                                }
                                is LyricsTranslator.Result.Failed -> {
                                    if (result.partial != null) {
                                        translationRecord = result.partial
                                    }
                                    translationMessage = result.message
                                }
                            }
                            translating = false
                        }
                    }
                    LaunchedEffect(displayMode, current.text, translationConsent) {
                        if (displayMode == "translation") {
                            val cached = LyricsTranslator.cached(
                                context, song, lineTexts
                            )
                            translationRecord = cached
                            if (translationConsent &&
                                cached?.isComplete != true
                            ) {
                                startTranslation()
                            }
                        }
                    }
                    if (displayMode == "transliteration") {
                        Text(
                            if (ethiopicLyrics) {
                                "Ethiopic to Latin transliteration, fully " +
                                    "offline. Original lines stay on top."
                            } else {
                                "Latin to Ethiopic transliteration " +
                                    "(approximate), fully offline. " +
                                    "Original lines stay on top."
                            },
                            style = IceType.metadata,
                            color = tokens.textSecondary
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                    if (displayMode == "translation" && !translationConsent) {
                        GlassSurface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(tokens.radius(18.dp)),
                            strong = false
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                Text(
                                    "Translate with MyMemory?",
                                    style = IceType.bodyMedium,
                                    color = tokens.textPrimary
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "To translate, the lyric lines of this " +
                                        "song are sent to MyMemory " +
                                        "(api.mymemory.translated.net), a free " +
                                        "translation service. Nothing else is " +
                                        "sent. Translations are cached in ICE " +
                                        "permanent storage and then work " +
                                        "offline; your original lyrics are " +
                                        "never changed.",
                                    style = IceType.metadata,
                                    color = tokens.textSecondary
                                )
                                Spacer(Modifier.height(12.dp))
                                IceTextField(
                                    translationEmail,
                                    { translationEmail = it },
                                    "Email (optional, raises MyMemory free quota)"
                                )
                                Spacer(Modifier.height(12.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    IceButton("Allow translation", onClick = {
                                        if (MyMemory.isValidEmail(translationEmail)) {
                                            IcePrefs.setLyricsTranslationEmail(
                                                context, translationEmail
                                            )
                                            translationConsent = true
                                            IcePrefs.setLyricsTranslationConsent(
                                                context, true
                                            )
                                        } else {
                                            translationMessage =
                                                "That email does not look valid. " +
                                                    "Fix it or leave it empty."
                                        }
                                    }, icon = IceIcons.Check)
                                    IceButton("Not now", onClick = {
                                        displayMode = "original"
                                        IcePrefs.setLyricsDisplayMode(
                                            context, displayMode
                                        )
                                    }, primary = false)
                                }
                                if (translationMessage != null) {
                                    Spacer(Modifier.height(9.dp))
                                    Text(
                                        translationMessage!!,
                                        style = IceType.metadata,
                                        color = tokens.accent
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    if (displayMode == "translation" && translationConsent) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "Translation to " +
                                    MyMemory.targetLanguageLabel(langPair) +
                                    " via MyMemory" +
                                    if (translationRecord?.isComplete == true) {
                                        " · cached, works offline"
                                    } else "",
                                style = IceType.metadata,
                                color = tokens.textSecondary,
                                modifier = Modifier.weight(1f)
                            )
                            if (translating) {
                                CircularProgressIndicator(
                                    color = tokens.accent,
                                    modifier = Modifier.size(18.dp)
                                )
                            } else if (translationRecord?.isComplete != true) {
                                IceChip(
                                    if (translationRecord == null) {
                                        "Translate"
                                    } else "Resume",
                                    false, { startTranslation() }
                                )
                            }
                            IceChip("Email", showEmailField, {
                                showEmailField = !showEmailField
                            })
                        }
                        if (translationMessage != null) {
                            Spacer(Modifier.height(7.dp))
                            Text(
                                translationMessage!!,
                                style = IceType.metadata,
                                color = tokens.accent
                            )
                        }
                        if (showEmailField) {
                            Spacer(Modifier.height(10.dp))
                            IceTextField(
                                translationEmail,
                                { translationEmail = it },
                                "Email for MyMemory quota (optional)"
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                IceButton("Save email", onClick = {
                                    if (MyMemory.isValidEmail(translationEmail)) {
                                        IcePrefs.setLyricsTranslationEmail(
                                            context, translationEmail
                                        )
                                        showEmailField = false
                                        translationMessage =
                                            "Email saved. It is sent only to " +
                                                "MyMemory with translation requests."
                                    } else {
                                        translationMessage =
                                            "That email does not look valid."
                                    }
                                }, icon = IceIcons.Check)
                                IceButton("Turn off translation", onClick = {
                                    translationConsent = false
                                    IcePrefs.setLyricsTranslationConsent(
                                        context, false
                                    )
                                    showEmailField = false
                                }, primary = false)
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(tokens.radius(20.dp)))
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        (ambient ?: tokens.accent).copy(alpha = if (tokens.isDark) 0.16f else 0.12f),
                                        Color.Transparent
                                    )
                                )
                            )
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.heightIn(max = 380.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            itemsIndexed(lines) { index, line ->
                                val active = index == activeIndex
                                val lyricStyle = remember { IcePrefs.lyricStyle(context) }
                                val transitionMs = if (tokens.glass.reduceAnimations) 0
                                else (650 - lyricStyle.transitionSpeed * 550).toInt().coerceIn(60, 650)
                                val activeColor = Color(
                                    resolveActiveLyricArgb(
                                        lyricStyle, tokens.accent.toArgb(),
                                        tokens.monochrome, tokens.textPrimary.toArgb()
                                    )
                                )
                                val previousColor = Color(
                                    resolveLyricSideArgb(
                                        lyricStyle.previousArgb,
                                        tokens.textTertiary.toArgb(), tokens.monochrome
                                    )
                                )
                                val upcomingColor = Color(
                                    resolveLyricSideArgb(
                                        lyricStyle.upcomingArgb,
                                        tokens.textPrimary.toArgb(), tokens.monochrome
                                    )
                                )
                                val intensity = lyricStyle.highlightIntensity
                                val color by animateColorAsState(
                                    targetValue = when {
                                        active -> activeColor
                                        synced && index < activeIndex ->
                                            previousColor.copy(alpha = 0.45f + 0.35f * (1f - intensity))
                                        else -> upcomingColor.copy(alpha = 0.65f + 0.35f * (1f - intensity))
                                    },
                                    animationSpec = tween(transitionMs),
                                    label = "lyricColor"
                                )
                                val scale by animateFloatAsState(
                                    targetValue = if (active && lyricStyle.scaleEmphasis &&
                                        !tokens.glass.reduceAnimations
                                    ) 1f + 0.05f * intensity else 1f,
                                    animationSpec = tween(transitionMs),
                                    label = "lyricScale"
                                )
                                val activeWeight = when (lyricStyle.activeWeight) {
                                    "medium" -> FontWeight.Medium
                                    "semibold" -> FontWeight.SemiBold
                                    "extrabold" -> FontWeight.ExtraBold
                                    else -> FontWeight.Bold
                                }
                                val karaokeWord = if (active && lyricStyle.karaoke &&
                                    line.words.isNotEmpty()
                                ) {
                                    activeWordIndex(line, positionMs, offsetMs + globalOffset)
                                } else -1
                                val displayText = if (line.text.isBlank()) {
                                    androidx.compose.ui.text.AnnotatedString("· · ·")
                                } else if (karaokeWord >= 0) {
                                    buildAnnotatedString {
                                        line.words.forEachIndexed { wi, word ->
                                            withStyle(
                                                SpanStyle(
                                                    color = if (wi <= karaokeWord) activeColor
                                                    else upcomingColor.copy(alpha = 0.55f),
                                                    fontWeight = if (wi == karaokeWord) activeWeight
                                                    else FontWeight.Medium
                                                )
                                            ) { append(word.text) }
                                        }
                                    }
                                } else {
                                    androidx.compose.ui.text.AnnotatedString(line.text)
                                }
                                Column(Modifier.fillMaxWidth()) {
                                    Text(
                                        displayText,
                                        style = IceType.body.copy(
                                            fontSize = (if (active) 20f else 17f).sp * textScale,
                                            lineHeight = (if (active) 27f else 24f).sp * textScale,
                                            fontWeight = if (active) activeWeight else FontWeight.Medium
                                        ),
                                        color = if (line.text.isBlank()) tokens.textTertiary else color,
                                        textAlign = if (alignment == "center") TextAlign.Center else TextAlign.Start,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .graphicsLayer { scaleX = scale; scaleY = scale }
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable(enabled = line.timeMs != null && isCurrent) {
                                                line.timeMs?.let { onSeek((it - offsetMs - globalOffset).coerceAtLeast(0L)) }
                                            }
                                            .padding(vertical = 3.dp, horizontal = 4.dp)
                                    )
                                    // Secondary transliteration/translation
                                    // line; the original stays primary.
                                    val secondary = when (displayMode) {
                                        "transliteration" -> if (line.text.isBlank()) {
                                            null
                                        } else {
                                            EthiopicTransliterator
                                                .transliterateLine(line.text)
                                        }
                                        "translation" -> translationRecord
                                            ?.translatedLines?.getOrNull(index)
                                        else -> null
                                    }
                                    if (!secondary.isNullOrBlank() &&
                                        secondary != line.text
                                    ) {
                                        Text(
                                            secondary,
                                            style = IceType.body.copy(
                                                fontSize = 13.5f.sp * textScale,
                                                lineHeight = 18f.sp * textScale,
                                                fontWeight = FontWeight.Normal
                                            ),
                                            color = if (active) {
                                                tokens.accent.copy(alpha = 0.9f)
                                            } else {
                                                tokens.textSecondary.copy(alpha = 0.8f)
                                            },
                                            textAlign = if (alignment == "center") {
                                                TextAlign.Center
                                            } else TextAlign.Start,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (!synced) {
                        Spacer(Modifier.height(9.dp))
                        Text(
                            "Plain lyrics — no timestamps available, so lines are not highlighted.",
                            style = IceType.metadata, color = tokens.textSecondary
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassIconButton(IceIcons.Minus, "Smaller text", {
                        textScale = (textScale - 0.1f).coerceAtLeast(0.8f)
                        IcePrefs.setLyricsTextScale(context, textScale)
                    }, size = 40.dp, iconSize = 16.dp, tint = tokens.textSecondary)
                    Text("Text", style = IceType.caption, color = tokens.textSecondary)
                    GlassIconButton(IceIcons.Plus, "Larger text", {
                        textScale = (textScale + 0.1f).coerceAtMost(1.6f)
                        IcePrefs.setLyricsTextScale(context, textScale)
                    }, size = 40.dp, iconSize = 16.dp, tint = tokens.textSecondary)
                    Spacer(Modifier.weight(1f))
                    IceChip(if (alignment == "center") "Centered" else "Left", false, {
                        alignment = if (alignment == "center") "start" else "center"
                        IcePrefs.setLyricsAlignment(context, alignment)
                    })
                }
                if (current.synced) {
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassIconButton(IceIcons.Minus, "Lyrics earlier", {
                            offsetMs = (offsetMs - 500L).coerceAtLeast(-15_000L)
                            scope.launch { LyricsRepository.setOffset(context, song.id, offsetMs) }
                        }, size = 40.dp, iconSize = 16.dp, tint = tokens.textSecondary)
                        Text(
                            "Sync offset ${if (offsetMs >= 0) "+" else ""}${String.format(java.util.Locale.US, "%.1f", offsetMs / 1000f)}s",
                            style = IceType.caption, color = tokens.textSecondary
                        )
                        GlassIconButton(IceIcons.Plus, "Lyrics later", {
                            offsetMs = (offsetMs + 500L).coerceAtMost(15_000L)
                            scope.launch { LyricsRepository.setOffset(context, song.id, offsetMs) }
                        }, size = 40.dp, iconSize = 16.dp, tint = tokens.textSecondary)
                        if (offsetMs != 0L) {
                            IceChip("Reset", false, {
                                offsetMs = 0L
                                scope.launch { LyricsRepository.setOffset(context, song.id, 0L) }
                            })
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Metadata / details / playlists / confirm
// ---------------------------------------------------------------------------

@Composable
fun DetailsSheet(song: Song, onDismiss: () -> Unit, onEditTags: (() -> Unit)? = null) {
    val tokens = LocalIce.current
    IceSheet(title = "Details", subtitle = song.title, onDismiss = onDismiss) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Artwork(song, 72.dp, corner = 16.dp)
            Spacer(Modifier.width(15.dp))
            Column(Modifier.weight(1f)) {
                Text(song.title, style = IceType.songTitle, color = tokens.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("${song.artist} · ${song.album}", style = IceType.metadata, color = tokens.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(18.dp))
        @Composable
        fun row(label: String, value: String) {
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Text(label, style = IceType.metadata, color = tokens.textTertiary, modifier = Modifier.width(110.dp))
                Text(value, style = IceType.bodyMedium, color = tokens.textPrimary, modifier = Modifier.weight(1f))
            }
        }
        row("Duration", formatDuration(song.durationMs))
        row("Album", song.album)
        row("Artist", song.artist)
        if (song.year > 0) row("Year", song.year.toString())
        if (song.track > 0) row("Track", song.track.toString())
        row("Genre", song.genre)
        row("Folder", song.folder)
        row("Format", song.mimeType.ifBlank { "Unknown" })
        row("Size", formatBytes(song.sizeBytes))
        song.path?.let { row("Path", it) }
        if (onEditTags != null) {
            Spacer(Modifier.height(16.dp))
            IceButton("Edit tags", onClick = onEditTags, icon = IceIcons.Edit)
        }
    }
}

@Composable
fun PlaylistPickerSheet(
    playlists: List<PlaylistEntity>,
    onDismiss: () -> Unit,
    onPick: (PlaylistEntity) -> Unit,
    onCreate: () -> Unit
) {
    val tokens = LocalIce.current
    IceSheet(title = "Add to playlist", onDismiss = onDismiss) {
        if (playlists.isEmpty()) {
            Text(
                "No playlists yet. Create your first one and this song will be added to it.",
                style = IceType.body, color = tokens.textSecondary
            )
            Spacer(Modifier.height(16.dp))
        } else {
            LazyColumn(Modifier.heightIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                items(playlists, key = { it.id }) { playlist ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(tokens.radius(16.dp)))
                            .clickable { onPick(playlist) }
                            .padding(horizontal = 12.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(IceIcons.Playlists, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(21.dp))
                        Spacer(Modifier.width(13.dp))
                        Text(playlist.name, style = IceType.bodyMedium, color = tokens.textPrimary, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(IceIcons.Plus, contentDescription = null, tint = tokens.textTertiary, modifier = Modifier.size(18.dp))
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }
        IceButton("New playlist", onClick = onCreate, icon = IceIcons.Plus)
    }
}

@Composable
fun TextInputSheet(
    title: String,
    label: String,
    initial: String = "",
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var value by remember { mutableStateOf(initial) }
    IceSheet(title = title, onDismiss = onDismiss) {
        IceTextField(value, { value = it }, label)
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            IceButton(confirmLabel, onClick = { onConfirm(value.trim()) }, icon = IceIcons.Check, enabled = value.isNotBlank())
            IceButton("Cancel", onClick = onDismiss, primary = false)
        }
    }
}

@Composable
fun ConfirmSheet(
    title: String,
    message: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val tokens = LocalIce.current
    IceSheet(title = title, onDismiss = onDismiss) {
        Text(message, style = IceType.body, color = tokens.textSecondary)
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            IceButton(confirmLabel, onClick = onConfirm, danger = true, icon = IceIcons.Trash)
            IceButton("Cancel", onClick = onDismiss, primary = false)
        }
    }
}

/** Toggle row local to the EQ sheet (Settings' row is private to Screens). */
@Composable
private fun SettingsToggleRowEq(checked: Boolean, onChecked: (Boolean) -> Unit) {
    val tokens = LocalIce.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Frequency response graph", style = IceType.bodyMedium, color = tokens.textPrimary)
            Text("Curve through the current band gains", style = IceType.metadata, color = tokens.textSecondary)
        }
        Switch(
            checked = checked, onCheckedChange = onChecked,
            colors = SwitchDefaults.colors(
                checkedThumbColor = tokens.onAccent, checkedTrackColor = tokens.accent,
                uncheckedThumbColor = tokens.textSecondary, uncheckedTrackColor = tokens.surfaceVariant
            )
        )
    }
    Spacer(Modifier.height(8.dp))
}

/** Smooth curve through EQ band gains with a zero line (v2.7). */
@Composable
private fun EqResponseGraph(levelsMb: List<Float>, minMb: Float, maxMb: Float, refreshTick: Int) {
    val tokens = LocalIce.current
    val studio = LocalSliderStudio.current
    val accent = studio?.dynamicAccent ?: tokens.accent
    androidx.compose.foundation.Canvas(
        Modifier.fillMaxWidth().height(84.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(tokens.surfaceVariant.copy(alpha = 0.35f))
    ) {
        if (levelsMb.size < 2) return@Canvas
        val range = (maxMb - minMb).coerceAtLeast(1f)
        fun yFor(level: Float) = size.height * (1f - (level - minMb) / range)
        // Zero line.
        drawLine(
            tokens.textSecondary.copy(alpha = 0.5f),
            androidx.compose.ui.geometry.Offset(0f, yFor(0f)),
            androidx.compose.ui.geometry.Offset(size.width, yFor(0f)),
            strokeWidth = 1.2f
        )
        val path = androidx.compose.ui.graphics.Path()
        levelsMb.forEachIndexed { index, level ->
            val x = size.width * index / (levelsMb.size - 1)
            val y = yFor(level)
            if (index == 0) path.moveTo(x, y) else {
                val prevX = size.width * (index - 1) / (levelsMb.size - 1)
                val prevY = yFor(levelsMb[index - 1])
                path.cubicTo((prevX + x) / 2f, prevY, (prevX + x) / 2f, y, x, y)
            }
        }
        drawPath(
            path, accent,
            style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = 3f, cap = androidx.compose.ui.graphics.StrokeCap.Round
            )
        )
        levelsMb.forEachIndexed { index, level ->
            drawCircle(
                accent, radius = 4f,
                center = androidx.compose.ui.geometry.Offset(
                    size.width * index / (levelsMb.size - 1), yFor(level)
                )
            )
        }
    }
}
