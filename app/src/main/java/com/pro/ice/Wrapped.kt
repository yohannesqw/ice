package com.pro.ice

import android.app.DatePickerDialog
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

/**
 * ICE Wrapped (v2.9): real listening-event recording, statistics and a
 * story-based recap. Everything is local; history is never uploaded.
 *
 * Recording model: while a track is actually playing, a segment clock
 * runs. Segments flush to Room on pause, track change, stop, and at most
 * once a minute during long plays (throttled — no flow invalidation or
 * widget rebuilds are triggered). Segments of one continuous play share a
 * playGroupId so pause/resume and session restore never double-count.
 * Listened time is wall-clock playing time.
 */
object ListeningRecorder {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    private data class Segment(
        val songId: Long,
        val title: String,
        val artist: String,
        val album: String,
        val genre: String,
        val trackDurationMs: Long,
        val playGroupId: Long,
        var segmentStartedAtMs: Long,
        var playingSinceMs: Long?
    )

    private var current: Segment? = null
    private var lastFlushMs: Long = 0L

    private fun prefs(context: Context) =
        context.getSharedPreferences("ice_wrapped", Context.MODE_PRIVATE)

    private fun sessionFor(context: Context, nowMs: Long): Long {
        val p = prefs(context)
        val lastEnd = p.getLong("last_end_ms", 0L)
        val lastSession = p.getLong("last_session_id", 0L)
        val session = sessionIdFor(lastEnd, lastSession, nowMs)
        p.edit().putLong("last_session_id", session).apply()
        return session
    }

    private fun markActivity(context: Context, nowMs: Long) {
        prefs(context).edit().putLong("last_end_ms", nowMs).apply()
    }

    /** Called on every media-item transition from PlaybackService. */
    fun onTrackChanged(
        context: Context,
        songId: Long?,
        title: String,
        artist: String,
        album: String,
        genre: String,
        trackDurationMs: Long,
        isPlaying: Boolean
    ) {
        val appContext = context.applicationContext
        synchronized(lock) {
            flushLocked(appContext)
            current = if (songId == null) null else Segment(
                songId = songId,
                title = title,
                artist = artist,
                album = album,
                genre = genre,
                trackDurationMs = trackDurationMs,
                playGroupId = System.currentTimeMillis(),
                segmentStartedAtMs = System.currentTimeMillis(),
                playingSinceMs = if (isPlaying) System.currentTimeMillis() else null
            )
        }
    }

    /** Called when play/pause state changes. */
    fun onPlayingChanged(context: Context, isPlaying: Boolean) {
        val appContext = context.applicationContext
        synchronized(lock) {
            val segment = current ?: return
            if (isPlaying) {
                if (segment.playingSinceMs == null) {
                    segment.playingSinceMs = System.currentTimeMillis()
                    segment.segmentStartedAtMs = System.currentTimeMillis()
                }
            } else {
                flushLocked(appContext)
                segment.playingSinceMs = null
            }
        }
    }

    /** Periodic throttled flush during long plays (service ticker). */
    fun tick(context: Context) {
        val now = System.currentTimeMillis()
        if (now - lastFlushMs < 60_000L) return
        val appContext = context.applicationContext
        synchronized(lock) {
            val segment = current ?: return
            if (segment.playingSinceMs != null) {
                flushLocked(appContext)
                segment.segmentStartedAtMs = now
                segment.playingSinceMs = now
            }
        }
    }

    fun flush(context: Context) {
        synchronized(lock) { flushLocked(context.applicationContext) }
    }

    private fun flushLocked(context: Context) {
        val segment = current ?: return
        val since = segment.playingSinceMs ?: return
        val now = System.currentTimeMillis()
        val listenedMs = (now - since).coerceAtLeast(0L)
        segment.playingSinceMs = null
        lastFlushMs = now
        if (listenedMs < 1000L) return
        if (!IcePrefs.analyticsEnabled(context)) return
        if (segment.songId in IcePrefs.analyticsExcludedSongIds(context)) return
        val sessionId = sessionFor(context, segment.segmentStartedAtMs)
        markActivity(context, now)
        val entity = ListeningEventEntity(
            songId = segment.songId,
            title = segment.title,
            artist = segment.artist,
            album = segment.album,
            genre = segment.genre,
            startedAtMs = segment.segmentStartedAtMs,
            listenedMs = listenedMs,
            trackDurationMs = segment.trackDurationMs,
            sessionId = sessionId,
            playGroupId = segment.playGroupId
        )
        scope.launch {
            try {
                IceDatabase.get(context).dao().insertListeningEvent(entity)
                // v2.13: keep Wrapped events in permanent storage too.
                PermanentMusicMetadataManager.scheduleLibrarySync(context)
            } catch (_: Exception) {
                // Analytics must never affect playback.
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Wrapped screen
// ---------------------------------------------------------------------------

private enum class WrappedPeriodKind(val label: String) {
    Annual("Annual"), Monthly("Monthly"), Quarterly("Quarterly"),
    Custom("Custom"), AllTime("All time")
}

private data class WrappedCard(
    val kicker: String,
    val headline: String,
    val body: String,
    val songId: Long = -1L,
    val rankList: List<WrappedRankEntry> = emptyList(),
    val monthlyTrend: List<MonthBucket> = emptyList(),
    /** Two-column stat cells (value to label); replaces [body] on the
     *  card unless [bodyBelowStats] is set. [body] is always kept as the
     *  plain-text form for the fallback export renderer. */
    val stats: List<Pair<String, String>> = emptyList(),
    val bodyBelowStats: Boolean = false
)

@Composable
fun WrappedScreen(songs: List<Song>, onBack: () -> Unit) {
    val tokens = LocalIce.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var reloadKey by remember { mutableIntStateOf(0) }
    val events by produceState<List<ListeningEvent>?>(initialValue = null, reloadKey) {
        value = withContext(Dispatchers.IO) {
            try {
                IceDatabase.get(context).dao().listeningEvents().map { it.toEvent() }
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
    var kind by remember { mutableStateOf(WrappedPeriodKind.Annual) }
    val nowCal = remember { Calendar.getInstance() }
    var year by remember { mutableIntStateOf(nowCal.get(Calendar.YEAR)) }
    var month by remember { mutableIntStateOf(nowCal.get(Calendar.MONTH)) }
    var quarter by remember { mutableIntStateOf(nowCal.get(Calendar.MONTH) / 3) }
    var customStart by remember { mutableLongStateOf(System.currentTimeMillis() - 30L * 24 * 3600 * 1000) }
    var customEnd by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var status by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf(false) }

    val earliest = events?.minOfOrNull { it.startedAtMs }
    val period = when (kind) {
        WrappedPeriodKind.Annual -> annualPeriod(year)
        WrappedPeriodKind.Monthly -> monthlyPeriod(year, month)
        WrappedPeriodKind.Quarterly -> quarterlyPeriod(year, quarter)
        WrappedPeriodKind.Custom -> customPeriod(customStart, customEnd + 24L * 3600 * 1000)
        WrappedPeriodKind.AllTime -> allTimePeriod(
            earliest ?: System.currentTimeMillis(), System.currentTimeMillis()
        )
    }
    val stats by produceState<WrappedStats?>(initialValue = null, events, period) {
        val loaded = events ?: return@produceState
        value = withContext(Dispatchers.Default) { aggregateWrapped(loaded, period) }
    }
    val byId = remember(songs) { songs.associateBy { it.id } }
    val cards = remember(stats) { stats?.let { wrappedCards(it) } ?: emptyList() }
    val pagerState = rememberPagerState(pageCount = { cards.size.coerceAtLeast(1) })
    // Identity of the statistics behind the cards, for the export cache.
    val statsVersion = remember(stats, period) {
        stats?.let {
            "${period.startMs}:${period.endMs}:${it.totalListenedMs}:" +
                "${it.meaningfulPlays}:${it.sessions}:${events?.size ?: 0}"
        } ?: "none"
    }

    // Chrome adapts to the available height (see WrappedLayoutCore) so
    // header, period chips, pager and share/save always fit together;
    // the pager takes whatever height remains and every card is sized
    // from it at one consistent aspect.
    BoxWithConstraints(Modifier.fillMaxSize().background(tokens.background)) {
        val screenLayout = wrappedScreenLayout(maxHeight.value)
        Column(
            Modifier.fillMaxSize().statusBarsPadding()
                .padding(bottom = screenLayout.bottomPadDp.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(
                    start = 14.dp, end = 20.dp,
                    top = screenLayout.headerTopPadDp.dp, bottom = 6.dp
                ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GlassIconButton(IceIcons.ChevronLeft, "Back", onBack)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "ICE Wrapped",
                        style = IceType.screenTitle.copy(fontSize = screenLayout.titleSp.sp),
                        color = tokens.textPrimary, maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (screenLayout.showSubtitle) {
                        Text(
                            when {
                                events == null -> "Loading your listening history…"
                                earliest == null ->
                                    "No recorded listening yet — Wrapped starts recording from now."
                                else -> "Real recorded history since " +
                                    SimpleDateFormat("d MMM yyyy", Locale.getDefault())
                                        .format(Date(earliest))
                            },
                            style = IceType.metadata, color = tokens.textSecondary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            LazyRow(
                Modifier.padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(WrappedPeriodKind.entries) { entry ->
                    IceChip(entry.label, selected = kind == entry, onClick = { kind = entry })
                }
            }
            Spacer(Modifier.height(screenLayout.smallGapDp.dp))
            // Period sub-pickers
            val earliestYear = earliest?.let {
                Calendar.getInstance().apply { timeInMillis = it }.get(Calendar.YEAR)
            } ?: nowCal.get(Calendar.YEAR)
            when (kind) {
                WrappedPeriodKind.Annual, WrappedPeriodKind.Monthly, WrappedPeriodKind.Quarterly -> {
                    LazyRow(
                        Modifier.padding(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items((earliestYear..nowCal.get(Calendar.YEAR)).toList().reversed()) { y ->
                            IceChip(y.toString(), selected = year == y, onClick = { year = y })
                        }
                    }
                    if (kind == WrappedPeriodKind.Monthly) {
                        Spacer(Modifier.height(screenLayout.smallGapDp.dp))
                        LazyRow(
                            Modifier.padding(horizontal = 18.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items((0..11).toList()) { m ->
                                val label = SimpleDateFormat("MMM", Locale.getDefault())
                                    .format(Calendar.getInstance().apply { set(Calendar.MONTH, m) }.time)
                                IceChip(label, selected = month == m, onClick = { month = m })
                            }
                        }
                    }
                    if (kind == WrappedPeriodKind.Quarterly) {
                        Spacer(Modifier.height(screenLayout.smallGapDp.dp))
                        Row(
                            Modifier.padding(horizontal = 18.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            (0..3).forEach { q ->
                                IceChip("Q${q + 1}", selected = quarter == q, onClick = { quarter = q })
                            }
                        }
                    }
                }
                WrappedPeriodKind.Custom -> {
                    Row(
                        Modifier.padding(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        IceChip(
                            "From " + SimpleDateFormat("d MMM yyyy", Locale.getDefault())
                                .format(Date(customStart)),
                            selected = false,
                            onClick = {
                                pickDate(context, customStart) { customStart = it }
                            }
                        )
                        IceChip(
                            "To " + SimpleDateFormat("d MMM yyyy", Locale.getDefault())
                                .format(Date(customEnd)),
                            selected = false,
                            onClick = { pickDate(context, customEnd) { customEnd = it } }
                        )
                    }
                }
                WrappedPeriodKind.AllTime -> {}
            }
            Spacer(Modifier.height(screenLayout.sectionGapDp.dp))

            val currentStats = stats
            when {
                events == null || currentStats == null -> {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Text("Crunching your real listening…", color = tokens.textSecondary)
                    }
                }
                !currentStats.hasData -> {
                    Column(
                        Modifier.fillMaxWidth().weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            "Nothing recorded for ${period.label} yet",
                            style = IceType.sectionTitle, color = tokens.textPrimary,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (earliest == null) {
                                "ICE Wrapped records listening from v2.9 onward. Play some " +
                                    "music and your recap will build itself from real plays — " +
                                    "nothing is invented for the past."
                            } else {
                                "Your recorded history starts " +
                                    SimpleDateFormat("d MMM yyyy", Locale.getDefault())
                                        .format(Date(earliest)) +
                                    ". Periods before that have no data, so ICE shows " +
                                    "this honestly instead of inventing statistics."
                            },
                            style = IceType.body, color = tokens.textSecondary,
                            textAlign = TextAlign.Center
                        )
                    }
                }
                else -> {
                    // Story progress segments
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        cards.indices.forEach { index ->
                            Box(
                                Modifier.weight(1f).height(4.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(
                                        if (index <= pagerState.currentPage) tokens.accent
                                        else tokens.surfaceVariant
                                    )
                            )
                        }
                    }
                    Spacer(Modifier.height(screenLayout.sectionGapDp.dp))
                    // One consistent card size for every page, derived
                    // from the pager area at the export aspect. Cards
                    // fit completely inside it — no internal scrolling,
                    // swipe is the only card gesture.
                    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                        val (cardWidthDp, cardHeightDp) = wrappedCardSizeDp(
                            maxWidth.value - 36f, maxHeight.value
                        )
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.fillMaxSize()
                        ) { page ->
                            val card = cards[page]
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                WrappedCardView(
                                    card, byId[card.songId], period.label,
                                    Modifier.size(cardWidthDp.dp, cardHeightDp.dp)
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(screenLayout.sectionGapDp.dp))
                    fun exportCurrentCard(save: Boolean) {
                        val card = cards.getOrNull(pagerState.currentPage) ?: return
                        if (exporting) return
                        exporting = true
                        scope.launch {
                            try {
                                val bitmap = renderWrappedCardBitmap(
                                    context, card, byId[card.songId], period.label,
                                    tokens, statsVersion
                                )
                                if (save) {
                                    status = if (saveBitmapToGallery(context, bitmap)) {
                                        "Saved to Pictures/ICE Wrapped"
                                    } else "Could not save the card"
                                } else {
                                    shareBitmap(context, bitmap, "ICE Wrapped — ${card.kicker}")
                                }
                            } finally {
                                exporting = false
                            }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IceButton(
                            "Share card", onClick = { exportCurrentCard(save = false) },
                            modifier = Modifier.weight(1f), icon = IceIcons.Share,
                            enabled = !exporting
                        )
                        IceButton(
                            "Save card", onClick = { exportCurrentCard(save = true) },
                            modifier = Modifier.weight(1f), primary = false,
                            enabled = !exporting
                        )
                    }
                    if (currentStats.partialPeriod && earliest != null) {
                        Spacer(Modifier.height(screenLayout.smallGapDp.dp))
                        Text(
                            "Partial period: recording began " +
                                SimpleDateFormat("d MMM yyyy", Locale.getDefault())
                                    .format(Date(earliest)) + ".",
                            style = IceType.metadata, color = tokens.textSecondary,
                            modifier = Modifier.padding(horizontal = 18.dp),
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            if (status != null) {
                Spacer(Modifier.height(screenLayout.smallGapDp.dp))
                Text(
                    status!!, style = IceType.metadata, color = tokens.accent,
                    modifier = Modifier.padding(horizontal = 18.dp),
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            if (screenLayout.countingRulesMaxLines > 0) {
                Spacer(Modifier.height(screenLayout.smallGapDp.dp))
                Text(
                    "Counting rules: a play counts when you listen at least 30 seconds " +
                        "or half the track (whichever is smaller). Sessions split after " +
                        "30 minutes without playback. All statistics stay on this device.",
                    style = IceType.caption, color = tokens.textTertiary,
                    modifier = Modifier.padding(horizontal = 18.dp),
                    maxLines = screenLayout.countingRulesMaxLines,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private fun pickDate(context: Context, initialMs: Long, onPicked: (Long) -> Unit) {
    val cal = Calendar.getInstance().apply { timeInMillis = initialMs }
    DatePickerDialog(
        context,
        { _, y, m, d ->
            onPicked(
                Calendar.getInstance().apply {
                    clear(); set(y, m, d)
                }.timeInMillis
            )
        },
        cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)
    ).show()
}

private fun wrappedCards(stats: WrappedStats): List<WrappedCard> {
    val cards = mutableListOf<WrappedCard>()
    cards += WrappedCard(
        kicker = "Your listening",
        headline = formatDurationWords(stats.totalListenedMs),
        body = "${stats.meaningfulPlays} meaningful plays · ${stats.uniqueArtists} artists · " +
            "${stats.uniqueAlbums} albums · ${stats.sessions} sessions",
        stats = listOf(
            "${stats.meaningfulPlays}" to "Meaningful plays",
            "${stats.uniqueArtists}" to "Artists",
            "${stats.uniqueAlbums}" to "Albums",
            "${stats.sessions}" to "Sessions"
        )
    )
    stats.topTracks.firstOrNull()?.let { top ->
        cards += WrappedCard(
            kicker = "Top track",
            headline = top.name,
            body = "${top.subtitle} · ${top.plays} plays · ${formatDurationWords(top.listenedMs)}",
            songId = top.songId,
            rankList = stats.topTracks
        )
    }
    stats.topArtists.firstOrNull()?.let { top ->
        cards += WrappedCard(
            kicker = "Top artist",
            headline = top.name,
            body = "${top.plays} plays · ${formatDurationWords(top.listenedMs)}",
            songId = top.songId,
            rankList = stats.topArtists
        )
    }
    stats.topAlbums.firstOrNull()?.let { top ->
        cards += WrappedCard(
            kicker = "Top album",
            headline = top.name,
            body = "${top.subtitle} · ${top.plays} plays · ${formatDurationWords(top.listenedMs)}",
            songId = top.songId,
            rankList = stats.topAlbums
        )
    }
    if (stats.topGenres.isNotEmpty()) {
        cards += WrappedCard(
            kicker = "Top genres",
            headline = stats.topGenres.first().name,
            body = "From your track metadata",
            rankList = stats.topGenres
        )
    }
    cards += WrappedCard(
        kicker = "Listening habits",
        headline = stats.favoritePeriodOfDay?.let { "$it listener" } ?: "Your rhythm",
        body = buildString {
            stats.mostActiveMonth?.let {
                append("Most active month: ${it.label} (${formatDurationWords(it.listenedMs)}). ")
            }
            if (stats.mostActiveDayOfWeek >= 0) {
                append("Favorite day: ${dayOfWeekName(stats.mostActiveDayOfWeek)}. ")
            }
            append("Longest session: ${formatDurationWords(stats.longestSessionMs)}.")
        },
        monthlyTrend = stats.monthlyTrend
    )
    if (stats.newArtists.isNotEmpty() || stats.newAlbums.isNotEmpty()) {
        cards += WrappedCard(
            kicker = "Discovery",
            headline = "${stats.newArtists.size} new artists",
            body = buildString {
                if (stats.newArtists.isNotEmpty()) {
                    append("First played: ${stats.newArtists.take(5).joinToString(", ")}. ")
                }
                if (stats.newAlbums.isNotEmpty()) {
                    append("New albums: ${stats.newAlbums.take(3).joinToString(", ")}.")
                }
                if (stats.growingArtists.isNotEmpty()) {
                    append(" Growing: ${stats.growingArtists.first().name} " +
                        "(${stats.growingArtists.first().subtitle}).")
                }
            }
        )
    }
    cards += WrappedCard(
        kicker = "Listening personality",
        headline = stats.personalityTitle,
        body = stats.personalityReason +
            " A fun rule-based summary of your habits, not a scientific claim."
    )
    cards += WrappedCard(
        kicker = "Summary",
        headline = "${formatDurationWords(stats.totalListenedMs)} of music",
        body = buildString {
            append("${stats.meaningfulPlays} plays · ${stats.uniqueTracks} tracks · ")
            append("${stats.uniqueArtists} artists · ${stats.sessions} sessions")
            stats.topArtists.firstOrNull()?.let { append("\nTop artist: ${it.name}") }
            stats.topTracks.firstOrNull()?.let { append("\nTop track: ${it.name}") }
        },
        songId = stats.topArtists.firstOrNull()?.songId ?: -1L,
        stats = listOf(
            "${stats.meaningfulPlays}" to "Plays",
            "${stats.uniqueTracks}" to "Tracks",
            "${stats.uniqueArtists}" to "Artists",
            "${stats.sessions}" to "Sessions"
        ),
        bodyBelowStats = true
    )
    return cards
}

/** Body text actually rendered on the card. With stat cells the counts
 *  live in the grid; a summary card keeps its "Top artist/track" lines
 *  below the grid (the first body line repeats the grid counts). */
private val WrappedCard.displayBody: String
    get() = when {
        stats.isEmpty() -> body
        bodyBelowStats -> body.lines().drop(1).joinToString("\n")
        else -> ""
    }

private fun WrappedCard.layoutContent(hasArtwork: Boolean): WrappedCardContent {
    val shownBody = displayBody
    return WrappedCardContent(
        hasArtwork = hasArtwork,
        rankCount = rankList.size,
        hasChart = monthlyTrend.size > 1,
        statCount = stats.size,
        headlineChars = headline.length,
        bodyChars = shownBody.length,
        bodyExplicitLines = if (shownBody.isEmpty()) 0
        else shownBody.count { it == '\n' } + 1
    )
}

/**
 * One Wrapped card, sized entirely by [wrappedCardLayout] for the space
 * it is given: typography, artwork, chart and rank rows scale together
 * so the complete card fits with no internal scrolling at any pager
 * size. The same composable is rendered offscreen for export (with
 * [exportArtwork] preloaded), so the shared image matches the card.
 */
@Composable
private fun WrappedCardView(
    card: WrappedCard,
    song: Song?,
    periodLabel: String,
    modifier: Modifier = Modifier,
    exportArtwork: ResolvedArtwork? = null
) {
    val tokens = LocalIce.current
    val accent = if (tokens.monochrome) tokens.textPrimary else Color(SPOTIFY_GREEN_ARGB)
    BoxWithConstraints(modifier) {
        val fontScale = LocalDensity.current.fontScale
        val content = remember(card, song) { card.layoutContent(song != null) }
        val layout = remember(maxWidth, maxHeight, content, fontScale) {
            wrappedCardLayout(maxWidth.value, maxHeight.value, content, fontScale)
        }
        GlassSurface(
            modifier = Modifier.fillMaxSize(),
            shape = RoundedCornerShape(layout.cornerDp.dp),
            strong = true
        ) {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        listOf(accent.copy(alpha = 0.16f), Color.Transparent)
                    )
                )
            ) {
                Column(
                    Modifier.fillMaxSize().padding(layout.paddingDp.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        "ICE WRAPPED · ${periodLabel.uppercase()}",
                        style = IceType.caption.copy(
                            fontSize = layout.eyebrowSp.sp,
                            fontWeight = FontWeight.ExtraBold
                        ),
                        color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(layout.gapAfterEyebrowDp.dp))
                    if (layout.ranked) {
                        RankedCardContent(card, song, layout, accent, exportArtwork)
                    } else {
                        HeroCardContent(card, song, layout, accent, exportArtwork)
                    }
                }
            }
        }
    }
}

@Composable
private fun RankedCardContent(
    card: WrappedCard,
    song: Song?,
    layout: WrappedCardLayout,
    accent: Color,
    exportArtwork: ResolvedArtwork?
) {
    val tokens = LocalIce.current
    // Header: artwork thumb beside kicker/headline/body, so the five
    // rank rows below always fit without scrolling. Without artwork
    // (genres) the header centers instead.
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (song != null) {
            WrappedArtwork(song, exportArtwork, layout.artworkDp, layout.artworkCornerDp)
            Spacer(Modifier.width(layout.gapAfterArtworkDp.dp))
        }
        Column(
            Modifier.weight(1f),
            horizontalAlignment = if (song != null) {
                Alignment.Start
            } else {
                Alignment.CenterHorizontally
            }
        ) {
            Text(
                card.kicker.uppercase(),
                style = IceType.label.copy(fontSize = layout.kickerSp.sp),
                color = tokens.textSecondary, maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(layout.gapAfterKickerDp.dp))
            Text(
                card.headline,
                style = IceType.display.copy(
                    fontSize = layout.headlineSp.sp,
                    lineHeight = layout.headlineLineHeightSp.sp
                ),
                color = tokens.textPrimary,
                textAlign = if (song != null) TextAlign.Start else TextAlign.Center,
                maxLines = layout.headlineMaxLines,
                overflow = TextOverflow.Ellipsis
            )
            if (card.displayBody.isNotEmpty()) {
                Spacer(Modifier.height(layout.gapAfterHeadlineDp.dp))
                Text(
                    card.displayBody,
                    style = IceType.body.copy(
                        fontSize = layout.bodySp.sp,
                        lineHeight = layout.bodyLineHeightSp.sp
                    ),
                    color = tokens.textSecondary,
                    textAlign = if (song != null) TextAlign.Start else TextAlign.Center,
                    maxLines = layout.bodyMaxLines.coerceAtLeast(1),
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
    Spacer(Modifier.height(layout.gapBeforeListDp.dp))
    card.rankList.forEachIndexed { index, entry ->
        if (index > 0) {
            Box(
                Modifier.fillMaxWidth().height(1.dp)
                    .background(tokens.hairline.copy(alpha = 0.5f))
            )
        }
        Row(
            Modifier.fillMaxWidth().height(layout.rankRowDp.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "${index + 1}",
                style = IceType.bodyMedium.copy(
                    fontSize = layout.rankNameSp.sp,
                    fontWeight = FontWeight.ExtraBold
                ),
                color = accent,
                modifier = Modifier.width((28f * layout.scale).coerceAtLeast(22f).dp)
            )
            Column(Modifier.weight(1f)) {
                Text(
                    entry.name,
                    style = IceType.songTitle.copy(fontSize = layout.rankNameSp.sp),
                    color = tokens.textPrimary, maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (layout.showRankSubtitle && entry.subtitle.isNotBlank()) {
                    Text(
                        entry.subtitle,
                        style = IceType.metadata.copy(fontSize = layout.rankSubtitleSp.sp),
                        color = tokens.textSecondary, maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                "${entry.plays} plays",
                style = IceType.caption.copy(fontSize = layout.rankPlaysSp.sp),
                color = tokens.textSecondary, maxLines = 1
            )
        }
    }
}

@Composable
private fun HeroCardContent(
    card: WrappedCard,
    song: Song?,
    layout: WrappedCardLayout,
    accent: Color,
    exportArtwork: ResolvedArtwork?
) {
    val tokens = LocalIce.current
    Text(
        card.kicker.uppercase(),
        style = IceType.label.copy(fontSize = layout.kickerSp.sp),
        color = tokens.textSecondary, maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
    Spacer(Modifier.height(layout.gapAfterKickerDp.dp))
    if (song != null) {
        WrappedArtwork(song, exportArtwork, layout.artworkDp, layout.artworkCornerDp)
        Spacer(Modifier.height(layout.gapAfterArtworkDp.dp))
    }
    Text(
        card.headline,
        style = IceType.display.copy(
            fontSize = layout.headlineSp.sp,
            lineHeight = layout.headlineLineHeightSp.sp
        ),
        color = tokens.textPrimary,
        textAlign = TextAlign.Center,
        maxLines = layout.headlineMaxLines,
        overflow = TextOverflow.Ellipsis
    )
    if (card.stats.isNotEmpty()) {
        Spacer(Modifier.height(layout.gapAfterHeadlineDp.dp))
        // Two-column stat grid: every count visible, no prose to wrap.
        card.stats.chunked(2).forEachIndexed { rowIndex, rowStats ->
            if (rowIndex > 0) Spacer(Modifier.height(layout.statGapDp.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(layout.statGapDp.dp)
            ) {
                rowStats.forEach { (value, label) ->
                    val cellShape = RoundedCornerShape((16f * layout.scale).dp)
                    Column(
                        Modifier.weight(1f).height(layout.statCellDp.dp)
                            .clip(cellShape)
                            .background(tokens.surfaceVariant.copy(alpha = 0.38f))
                            .border(1.dp, tokens.hairline.copy(alpha = 0.6f), cellShape)
                            .padding(horizontal = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            value,
                            style = IceType.display.copy(fontSize = layout.statValueSp.sp),
                            color = accent, maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            label.uppercase(),
                            style = IceType.caption.copy(fontSize = layout.statLabelSp.sp),
                            color = tokens.textSecondary, maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (rowStats.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
    if (card.displayBody.isNotEmpty()) {
        Spacer(Modifier.height(layout.gapAfterHeadlineDp.dp))
        Text(
            card.displayBody,
            style = IceType.body.copy(
                fontSize = layout.bodySp.sp,
                lineHeight = layout.bodyLineHeightSp.sp
            ),
            color = tokens.textSecondary,
            textAlign = TextAlign.Center,
            maxLines = layout.bodyMaxLines.coerceAtLeast(1),
            overflow = TextOverflow.Ellipsis
        )
    }
    if (card.monthlyTrend.size > 1) {
        Spacer(Modifier.height(layout.gapBeforeListDp.dp))
        MonthlyTrendChart(card.monthlyTrend, accent, layout.chartHeightDp.dp, layout.bodySp)
    }
}

/**
 * Card artwork. On screen this is the normal async [Artwork]; for export
 * the bitmap is preloaded and drawn statically (no crossfade, no
 * produceState), replicating Artwork's crop/fit/global-default rules so
 * the exported image shows exactly what the card shows.
 */
@Composable
private fun WrappedArtwork(
    song: Song,
    exportArtwork: ResolvedArtwork?,
    sizeDp: Float,
    cornerDp: Float
) {
    if (exportArtwork == null) {
        Artwork(song, sizeDp.dp, corner = cornerDp.dp)
        return
    }
    val tokens = LocalIce.current
    val context = LocalContext.current
    val globalConfig = remember(context) { GlobalArtworkStore.config(context) }
    val bitmap = exportArtwork.bitmap
    val isGlobal = exportArtwork.source == ArtworkSourceKind.Global
    val effectiveCorner = if (isGlobal && globalConfig.cornerRadiusDp >= 0f) {
        globalConfig.cornerRadiusDp.dp
    } else {
        tokens.radius(cornerDp.dp)
    }
    val shape = RoundedCornerShape(effectiveCorner)
    Box(
        Modifier.size(sizeDp.dp)
            .clip(shape)
            .then(
                if (bitmap != null) Modifier.border(
                    1.dp,
                    Brush.verticalGradient(
                        listOf(tokens.glassBorderTop, tokens.hairline, tokens.glassBorderBottom)
                    ),
                    shape
                ) else Modifier
            ),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            val scale = if (isGlobal) {
                when (globalConfig.mode) {
                    GlobalArtworkDisplayMode.Fit -> ContentScale.Fit
                    GlobalArtworkDisplayMode.Fill,
                    GlobalArtworkDisplayMode.CenterCrop -> ContentScale.Crop
                }
            } else ContentScale.Crop
            val alignment = if (isGlobal &&
                globalConfig.mode == GlobalArtworkDisplayMode.Fill
            ) Alignment.TopCenter else Alignment.Center
            Box(
                Modifier.fillMaxSize()
                    .then(
                        if (isGlobal &&
                            globalConfig.mode == GlobalArtworkDisplayMode.Fit
                        ) Modifier.background(tokens.surfaceVariant) else Modifier
                    ),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "${song.album} artwork",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = scale,
                    alignment = alignment
                )
            }
        }
        // Null bitmap: empty transparent fallback, exactly as on screen.
    }
}

@Composable
private fun MonthlyTrendChart(
    trend: List<MonthBucket>,
    accent: Color,
    chartHeight: androidx.compose.ui.unit.Dp = 110.dp,
    labelSp: Float = 12f
) {
    val tokens = LocalIce.current
    val maxMs = trend.maxOf { it.listenedMs }.coerceAtLeast(1L)
    Column(Modifier.fillMaxWidth()) {
        Canvas(Modifier.fillMaxWidth().height(chartHeight)) {
            val barWidth = size.width / (trend.size * 1.6f)
            val gap = (size.width - barWidth * trend.size) / (trend.size + 1)
            trend.forEachIndexed { index, bucket ->
                val heightFraction = bucket.listenedMs.toFloat() / maxMs
                val barHeight = (size.height * heightFraction).coerceAtLeast(4f)
                val x = gap + index * (barWidth + gap)
                drawRoundRect(
                    color = accent,
                    topLeft = Offset(x, size.height - barHeight),
                    size = androidx.compose.ui.geometry.Size(barWidth, barHeight),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(barWidth / 2f)
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val labelStyle = IceType.caption.copy(fontSize = labelSp.sp)
            Text(trend.first().label, style = labelStyle, color = tokens.textTertiary, maxLines = 1)
            Text(trend.last().label, style = labelStyle, color = tokens.textTertiary, maxLines = 1)
        }
    }
}

// ---------------------------------------------------------------------------
// Card rendering / sharing / export
// ---------------------------------------------------------------------------

/**
 * Exported-card bitmaps, keyed by card identity + period + statistics
 * version + theme fingerprint + artwork version, so sharing and then
 * saving the same card (or re-sharing it) does not re-render. ~5.8 MB
 * per 1080x1350 bitmap; the cache holds about four.
 */
private val wrappedExportCache = object : LruCache<String, Bitmap>(24 * 1024) {
    override fun sizeOf(key: String, value: Bitmap): Int =
        (value.byteCount / 1024).coerceAtLeast(1)
}

private fun wrappedExportKey(
    card: WrappedCard,
    periodLabel: String,
    tokens: IceTokens,
    statsVersion: String,
    artworkVersion: Int,
    fontScale: Float
): String = listOf(
    card.kicker, card.headline, card.body, card.songId.toString(),
    card.rankList.hashCode().toString(),
    card.monthlyTrend.hashCode().toString(),
    card.stats.hashCode().toString(),
    periodLabel, statsVersion,
    tokens.background.toArgb().toString(),
    tokens.surface.toArgb().toString(),
    tokens.accent.toArgb().toString(),
    tokens.textPrimary.toArgb().toString(),
    tokens.textSecondary.toArgb().toString(),
    tokens.monochrome.toString(), tokens.colorMode.name,
    tokens.cornerScale.toString(), tokens.glassIntensity.toString(),
    artworkVersion.toString(), fontScale.toString()
).joinToString("|")

/**
 * Render a card for sharing/saving as the SAME [WrappedCardView]
 * composable shown in the pager, offscreen at 1080x1350 (360x450dp at
 * density 3, the card aspect), so gradients, typography, corners,
 * dynamic theme colors and artwork match the on-screen card. Works for
 * any card, visible or not: artwork is preloaded through the normal
 * resolution priority and drawn statically. Only if offscreen Compose
 * rendering fails outright does this fall back to the legacy Canvas
 * renderer, and fallback bitmaps are not cached so a later export can
 * retry the faithful path.
 */
private suspend fun renderWrappedCardBitmap(
    context: Context,
    card: WrappedCard,
    song: Song?,
    periodLabel: String,
    tokens: IceTokens,
    statsVersion: String
): Bitmap {
    val fontScale = context.resources.configuration.fontScale
    val key = wrappedExportKey(
        card, periodLabel, tokens, statsVersion,
        ArtworkEngine.version.value, fontScale
    )
    wrappedExportCache.get(key)?.let { return it }
    val artwork = song?.let {
        try {
            ArtworkEngine.loadResolved(context, it, 1024)
        } catch (_: Exception) {
            ResolvedArtwork(null, ArtworkSourceKind.Transparent)
        }
    }
    val bitmap = try {
        renderWrappedCardOffscreen(context, card, song, periodLabel, tokens, artwork, fontScale)
    } catch (_: Exception) {
        return renderWrappedCardBitmapFallback(
            context, card, song, periodLabel,
            tokens.background.toArgb(), tokens.accent.toArgb(),
            tokens.textPrimary.toArgb(), tokens.textSecondary.toArgb()
        )
    }
    wrappedExportCache.put(key, bitmap)
    return bitmap
}

private fun findComponentActivity(context: Context): ComponentActivity? {
    var current: Context? = context
    while (current != null) {
        if (current is ComponentActivity) return current
        current = (current as? ContextWrapper)?.baseContext
    }
    return null
}

/**
 * Compose [WrappedCardView] in a [ComposeView] attached (invisibly) to
 * the activity decor view, then measure/layout/draw it to a bitmap.
 * Attaching is what gives the composition its window recomposer and
 * lifecycle; the view is transparent and translated far offscreen, is
 * drawn synchronously after two frames, and is always disposed and
 * detached afterwards. Density is pinned to 3.0 with the user's font
 * scale so the export is exactly 1080x1350 with on-screen proportions.
 */
private suspend fun renderWrappedCardOffscreen(
    context: Context,
    card: WrappedCard,
    song: Song?,
    periodLabel: String,
    tokens: IceTokens,
    artwork: ResolvedArtwork?,
    fontScale: Float
): Bitmap = withContext(Dispatchers.Main) {
    val activity = findComponentActivity(context)
        ?: throw IllegalStateException("No ComponentActivity for offscreen Wrapped export")
    val decor = activity.window?.decorView as? ViewGroup
        ?: throw IllegalStateException("No decor view for offscreen Wrapped export")
    val widthPx = (WRAPPED_EXPORT_WIDTH_DP * WRAPPED_EXPORT_DENSITY).toInt()
    val heightPx = (WRAPPED_EXPORT_HEIGHT_DP * WRAPPED_EXPORT_DENSITY).toInt()
    var composed = false
    val composeView = ComposeView(activity).apply {
        alpha = 0f
        translationX = -20_000f
        setViewTreeLifecycleOwner(activity)
        setViewTreeSavedStateRegistryOwner(activity)
        setViewTreeViewModelStoreOwner(activity)
        setContent {
            IceTheme(tokens) {
                CompositionLocalProvider(
                    LocalDensity provides Density(WRAPPED_EXPORT_DENSITY, fontScale)
                ) {
                    Box(
                        Modifier
                            .size(WRAPPED_EXPORT_WIDTH_DP.dp, WRAPPED_EXPORT_HEIGHT_DP.dp)
                            .background(tokens.background)
                    ) {
                        WrappedCardView(
                            card, song, periodLabel,
                            Modifier.fillMaxSize(),
                            exportArtwork = artwork
                                ?: ResolvedArtwork(null, ArtworkSourceKind.Transparent)
                        )
                        SideEffect { composed = true }
                    }
                }
            }
        }
    }
    try {
        decor.addView(composeView, ViewGroup.LayoutParams(widthPx, heightPx))
        // Let the composition apply and effects settle before drawing.
        val settled = withTimeoutOrNull(3_000L) {
            repeat(2) { awaitNextFrame() }
            true
        }
        if (settled == null || !composed) {
            throw IllegalStateException("Offscreen Wrapped composition did not settle")
        }
        composeView.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY)
        )
        composeView.layout(0, 0, widthPx, heightPx)
        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bitmap)
        canvas.drawColor(tokens.background.toArgb())
        composeView.draw(canvas)
        bitmap
    } finally {
        try {
            composeView.disposeComposition()
        } catch (_: Exception) {
        }
        (composeView.parent as? ViewGroup)?.removeView(composeView)
    }
}

private suspend fun awaitNextFrame() {
    suspendCancellableCoroutine { continuation ->
        Choreographer.getInstance().postFrameCallback {
            if (continuation.isActive) continuation.resume(Unit)
        }
    }
}

/**
 * Legacy hand-drawn Canvas renderer. Last-resort fallback only, used if
 * offscreen Compose rendering throws; it approximates the card and does
 * not match its layout, which is why it is no longer the export path.
 */
private suspend fun renderWrappedCardBitmapFallback(
    context: Context,
    card: WrappedCard,
    song: Song?,
    periodLabel: String,
    backgroundArgb: Int,
    accentArgb: Int,
    textArgb: Int,
    secondaryArgb: Int
): Bitmap {
    val width = 1080
    val height = 1350
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)
    canvas.drawColor(backgroundArgb)
    val accent = if (isGrayscaleArgb(backgroundArgb) && isGrayscaleArgb(accentArgb)) {
        accentArgb
    } else SPOTIFY_GREEN_ARGB
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    // Accent band
    paint.color = accent
    canvas.drawRect(0f, 0f, width.toFloat(), 26f, paint)
    var y = 150f
    fun drawCentered(text: String, size: Float, color: Int, bold: Boolean, maxWidth: Float = width - 160f) {
        paint.color = color
        paint.textSize = size
        paint.typeface = if (bold) {
            android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        } else android.graphics.Typeface.DEFAULT
        paint.textAlign = Paint.Align.CENTER
        // Simple word wrap
        val words = text.split(" ")
        var line = ""
        val lines = mutableListOf<String>()
        for (word in words) {
            val candidate = if (line.isEmpty()) word else "$line $word"
            if (paint.measureText(candidate) > maxWidth && line.isNotEmpty()) {
                lines += line; line = word
            } else line = candidate
        }
        if (line.isNotEmpty()) lines += line
        for (l in lines.take(6)) {
            canvas.drawText(l, width / 2f, y, paint)
            y += size * 1.25f
        }
    }
    drawCentered("ICE WRAPPED · ${periodLabel.uppercase()}", 40f, accent, true)
    y += 20f
    drawCentered(card.kicker.uppercase(), 44f, secondaryArgb, false)
    y += 40f
    if (song != null) {
        val artwork = try {
            ArtworkEngine.loadResolved(context, song, 1024).bitmap
        } catch (_: Exception) {
            null
        }
        if (artwork != null) {
            val size = 420f
            val left = (width - size) / 2f
            val dest = RectF(left, y, left + size, y + size)
            canvas.save()
            val path = android.graphics.Path().apply {
                addRoundRect(dest, 48f, 48f, android.graphics.Path.Direction.CW)
            }
            canvas.clipPath(path)
            canvas.drawBitmap(artwork, null, dest, paint)
            canvas.restore()
            y += size + 70f
        }
    }
    drawCentered(card.headline, 92f, textArgb, true)
    y += 30f
    drawCentered(card.body, 46f, secondaryArgb, false)
    if (card.rankList.size > 1) {
        y += 40f
        card.rankList.take(5).forEachIndexed { index, entry ->
            drawCentered("${index + 1}. ${entry.name} — ${entry.plays} plays", 44f, textArgb, false)
        }
    }
    y = height - 90f
    drawCentered("Made with ICE · real listening, on-device", 36f, secondaryArgb, false)
    return bitmap
}

private fun shareBitmap(context: Context, bitmap: Bitmap, title: String) {
    try {
        val dir = File(context.cacheDir, "wrapped").apply { mkdirs() }
        val file = File(dir, "ice-wrapped-${System.currentTimeMillis()}.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, title))
    } catch (_: Exception) {
        // Sharing must never crash the recap.
    }
}

private fun saveBitmapToGallery(context: Context, bitmap: Bitmap): Boolean {
    return try {
        val name = "ICE-Wrapped-${System.currentTimeMillis()}.png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/ICE Wrapped"
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = context.contentResolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ) ?: return false
        context.contentResolver.openOutputStream(uri)?.use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        } ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
        }
        true
    } catch (_: Exception) {
        false
    }
}

// ---------------------------------------------------------------------------
// Settings -> Music Statistics
// ---------------------------------------------------------------------------

@Composable
fun WrappedSettingsSection(songs: List<Song>, onOpenWrapped: () -> Unit) {
    val tokens = LocalIce.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var analytics by remember { mutableStateOf(IcePrefs.analyticsEnabled(context)) }
    var excluded by remember { mutableStateOf(IcePrefs.analyticsExcludedSongIds(context)) }
    var showExclude by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var eventCount by remember { mutableIntStateOf(-1) }
    var earliest by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            try {
                val dao = IceDatabase.get(context).dao()
                eventCount = dao.listeningEventCount()
                earliest = dao.earliestListeningEventMs()
            } catch (_: Exception) {
            }
        }
    }

    Text(
        "ICE Wrapped is built only from listening recorded on this device. " +
            "History is never uploaded. A play counts at 30 seconds or half " +
            "the track; sessions split after 30 minutes without playback.",
        style = IceType.metadata, color = tokens.textSecondary
    )
    Spacer(Modifier.height(8.dp))
    Text(
        when {
            eventCount < 0 -> "Checking recorded history…"
            eventCount == 0 -> "No listening recorded yet — recording starts now."
            else -> "$eventCount listening segments recorded" +
                (earliest?.let {
                    " since " + SimpleDateFormat("d MMM yyyy", Locale.getDefault())
                        .format(Date(it))
                } ?: "")
        },
        style = IceType.metadata, color = tokens.textSecondary
    )
    Spacer(Modifier.height(12.dp))
    IceButton("Open ICE Wrapped", onClick = onOpenWrapped, icon = IceIcons.Sparkle)
    Spacer(Modifier.height(10.dp))
    Row(
        Modifier.fillMaxWidth().padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text("Listening analytics", style = IceType.bodyMedium, color = tokens.textPrimary)
            Text(
                "Record plays locally for Wrapped statistics",
                style = IceType.metadata, color = tokens.textSecondary
            )
        }
        androidx.compose.material3.Switch(
            checked = analytics,
            onCheckedChange = {
                analytics = it
                IcePrefs.setAnalyticsEnabled(context, it)
                if (!it) ListeningRecorder.flush(context)
            }
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IceChip(
            "Exclude songs (${excluded.size})", selected = false,
            onClick = { showExclude = true }
        )
        IceChip("Export statistics", selected = false, onClick = {
            scope.launch { exportStatistics(context) }
        })
    }
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IceChip("Clear statistics", selected = false, onClick = { confirmClear = true })
    }
    if (confirmClear) {
        Spacer(Modifier.height(10.dp))
        Text(
            "Delete all recorded listening statistics? This cannot be undone. " +
                "Your library, favorites and playlists are not affected.",
            style = IceType.body, color = tokens.textPrimary
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            IceButton("Delete statistics", onClick = {
                scope.launch {
                    withContext(Dispatchers.IO) {
                        try {
                            IceDatabase.get(context).dao().clearListeningEvents()
                        } catch (_: Exception) {
                        }
                    }
                    eventCount = 0
                    earliest = null
                    confirmClear = false
                    status = "Listening statistics deleted"
                }
            }, danger = true)
            IceButton("Cancel", onClick = { confirmClear = false }, primary = false)
        }
    }
    if (status != null) {
        Spacer(Modifier.height(8.dp))
        Text(status!!, style = IceType.metadata, color = tokens.accent)
    }

    if (showExclude) {
        ExcludeSongsSheet(
            songs = songs,
            excluded = excluded,
            onDismiss = { showExclude = false },
            onToggle = { songId ->
                excluded = if (songId in excluded) excluded - songId else excluded + songId
                IcePrefs.setAnalyticsExcludedSongIds(context, excluded)
                if (songId in excluded) {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            try {
                                IceDatabase.get(context).dao()
                                    .deleteListeningEventsForSong(songId)
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
            }
        )
    }
}

@Composable
private fun ExcludeSongsSheet(
    songs: List<Song>,
    excluded: Set<Long>,
    onDismiss: () -> Unit,
    onToggle: (Long) -> Unit
) {
    val tokens = LocalIce.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(songs, query) {
        if (query.isBlank()) songs.take(60)
        else songs.filter {
            it.title.contains(query, true) || it.artist.contains(query, true)
        }.take(60)
    }
    IceSheet(
        title = "Exclude from statistics",
        subtitle = "Excluded songs are never recorded, and past segments are deleted",
        onDismiss = onDismiss
    ) {
        IceTextField(query, { query = it }, "Search songs")
        Spacer(Modifier.height(12.dp))
        LazyColumn(Modifier.height(380.dp)) {
            items(filtered, key = { it.id }) { song ->
                val isExcluded = song.id in excluded
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(role = Role.Button) { onToggle(song.id) }
                        .padding(vertical = 9.dp, horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Artwork(song, 44.dp, corner = 10.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            song.title, style = IceType.songTitle,
                            color = tokens.textPrimary, maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            song.artist, style = IceType.metadata,
                            color = tokens.textSecondary, maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IceChip(
                        if (isExcluded) "Excluded" else "Included",
                        selected = isExcluded,
                        onClick = { onToggle(song.id) }
                    )
                }
            }
        }
    }
}

private suspend fun exportStatistics(context: Context) {
    try {
        val events = withContext(Dispatchers.IO) {
            IceDatabase.get(context).dao().listeningEvents().map { it.toEvent() }
        }
        val json = JSONObject().apply {
            put("exportedAt", System.currentTimeMillis())
            put("countingRules", "Meaningful play: >=30s or >=50% of track. Session gap: 30 minutes.")
            put("events", JSONArray().apply {
                events.forEach { event ->
                    put(JSONObject().apply {
                        put("songId", event.songId)
                        put("title", event.title)
                        put("artist", event.artist)
                        put("album", event.album)
                        put("genre", event.genre)
                        put("startedAtMs", event.startedAtMs)
                        put("listenedMs", event.listenedMs)
                        put("trackDurationMs", event.trackDurationMs)
                        put("sessionId", event.sessionId)
                        put("playGroupId", event.playGroupId)
                    })
                }
            })
        }
        val csv = buildString {
            appendLine("songId,title,artist,album,genre,startedAtMs,listenedMs,trackDurationMs,sessionId,playGroupId")
            events.forEach { e ->
                fun esc(v: String) = "\"" + v.replace("\"", "\"\"") + "\""
                appendLine(
                    "${e.songId},${esc(e.title)},${esc(e.artist)},${esc(e.album)}," +
                        "${esc(e.genre)},${e.startedAtMs},${e.listenedMs}," +
                        "${e.trackDurationMs},${e.sessionId},${e.playGroupId}"
                )
            }
        }
        val dir = File(context.cacheDir, "wrapped").apply { mkdirs() }
        val jsonFile = File(dir, "ice-wrapped-statistics.json")
        val csvFile = File(dir, "ice-wrapped-statistics.csv")
        withContext(Dispatchers.IO) {
            jsonFile.writeText(json.toString(2))
            csvFile.writeText(csv)
        }
        val uris = arrayListOf(
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", jsonFile),
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", csvFile)
        )
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            putExtra(Intent.EXTRA_SUBJECT, "ICE Wrapped statistics export")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Export ICE statistics"))
    } catch (_: Exception) {
        // Export failure must not crash settings.
    }
}
