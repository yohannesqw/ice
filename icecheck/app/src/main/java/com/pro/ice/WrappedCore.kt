package com.pro.ice

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.max

/**
 * Pure ICE Wrapped logic: listening-event model, transparent counting
 * rules and statistics aggregation. No Android dependencies so it can be
 * unit-tested on the JVM with synthetic event fixtures.
 *
 * Counting rules (also shown in the app):
 * - A "meaningful play" is a single continuous play of a track (pauses and
 *   resumes included, grouped by [ListeningEvent.playGroupId]) where the
 *   total actually-listened time reaches 30 seconds or half the track,
 *   whichever is smaller. Accidental taps and quick skips do not count as
 *   plays, but their real listening seconds still count toward total time.
 * - A listening session is a run of listening separated from the next run
 *   by more than 30 minutes without playback.
 * - Statistics only ever use recorded events; nothing is invented for
 *   periods before recording started.
 */

/** One flushed segment of actual playback. Segments of the same continuous
 *  play share [playGroupId]; segments of one session share [sessionId]. */
data class ListeningEvent(
    val songId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val genre: String,
    val startedAtMs: Long,
    val listenedMs: Long,
    val trackDurationMs: Long,
    val sessionId: Long,
    val playGroupId: Long
)

/** A continuous play of one track, segments merged. */
data class PlayInstance(
    val songId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val genre: String,
    val startedAtMs: Long,
    val listenedMs: Long,
    val trackDurationMs: Long,
    val sessionId: Long
) {
    /** Transparent meaningful-play rule (see file header). */
    val meaningful: Boolean
        get() {
            val threshold = if (trackDurationMs > 0) {
                minOf(MEANINGFUL_MIN_MS, trackDurationMs / 2)
            } else MEANINGFUL_MIN_MS
            return listenedMs >= threshold
        }

    companion object {
        const val MEANINGFUL_MIN_MS: Long = 30_000L
    }
}

const val SESSION_GAP_MS: Long = 30L * 60L * 1000L

/** Merge segments into continuous plays, oldest first. */
fun mergePlayInstances(events: List<ListeningEvent>): List<PlayInstance> =
    events.groupBy { it.playGroupId }.values.map { segments ->
        val first = segments.minByOrNull { it.startedAtMs }!!
        PlayInstance(
            songId = first.songId,
            title = first.title,
            artist = first.artist,
            album = first.album,
            genre = first.genre,
            startedAtMs = first.startedAtMs,
            listenedMs = segments.sumOf { it.listenedMs.coerceAtLeast(0L) },
            trackDurationMs = segments.maxOf { it.trackDurationMs },
            sessionId = first.sessionId
        )
    }.sortedBy { it.startedAtMs }

/** Session id for a new segment given the previous segment end time. */
fun sessionIdFor(previousEndMs: Long, previousSessionId: Long, nowMs: Long): Long =
    if (previousSessionId > 0 && nowMs - previousEndMs in 0..SESSION_GAP_MS) {
        previousSessionId
    } else {
        nowMs
    }

// ---------------------------------------------------------------------------
// Periods
// ---------------------------------------------------------------------------

data class WrappedPeriod(
    val label: String,
    val startMs: Long,
    /** Exclusive end. */
    val endMs: Long
) {
    fun contains(ms: Long): Boolean = ms in startMs until endMs
}

private fun calendarAt(ms: Long, zone: TimeZone): Calendar =
    Calendar.getInstance(zone).apply { timeInMillis = ms }

fun annualPeriod(year: Int, zone: TimeZone = TimeZone.getDefault()): WrappedPeriod {
    val start = Calendar.getInstance(zone).apply {
        clear(); set(year, Calendar.JANUARY, 1)
    }
    val end = (start.clone() as Calendar).apply { add(Calendar.YEAR, 1) }
    return WrappedPeriod(year.toString(), start.timeInMillis, end.timeInMillis)
}

fun monthlyPeriod(year: Int, monthZeroBased: Int, zone: TimeZone = TimeZone.getDefault()): WrappedPeriod {
    val start = Calendar.getInstance(zone).apply {
        clear(); set(year, monthZeroBased, 1)
    }
    val end = (start.clone() as Calendar).apply { add(Calendar.MONTH, 1) }
    val names = arrayOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December"
    )
    return WrappedPeriod(
        "${names[monthZeroBased.coerceIn(0, 11)]} $year",
        start.timeInMillis, end.timeInMillis
    )
}

fun quarterlyPeriod(year: Int, quarterZeroBased: Int, zone: TimeZone = TimeZone.getDefault()): WrappedPeriod {
    val q = quarterZeroBased.coerceIn(0, 3)
    val start = Calendar.getInstance(zone).apply {
        clear(); set(year, q * 3, 1)
    }
    val end = (start.clone() as Calendar).apply { add(Calendar.MONTH, 3) }
    return WrappedPeriod("Q${q + 1} $year", start.timeInMillis, end.timeInMillis)
}

fun customPeriod(startMs: Long, endMsExclusive: Long): WrappedPeriod {
    val start = minOf(startMs, endMsExclusive)
    val end = maxOf(startMs, endMsExclusive)
    return WrappedPeriod("Custom range", start, max(end, start + 1))
}

fun allTimePeriod(earliestMs: Long, nowMs: Long): WrappedPeriod =
    WrappedPeriod("All time", earliestMs, nowMs + 1)

// ---------------------------------------------------------------------------
// Aggregation
// ---------------------------------------------------------------------------

data class WrappedRankEntry(
    val name: String,
    val subtitle: String,
    val plays: Int,
    val listenedMs: Long,
    /** Representative song id for artwork, -1 if none. */
    val songId: Long = -1L
)

data class MonthBucket(val label: String, val year: Int, val monthZeroBased: Int, val listenedMs: Long)

data class WrappedStats(
    val period: WrappedPeriod,
    val hasData: Boolean,
    val totalListenedMs: Long,
    val meaningfulPlays: Int,
    val uniqueTracks: Int,
    val uniqueArtists: Int,
    val uniqueAlbums: Int,
    val sessions: Int,
    val topTracks: List<WrappedRankEntry>,
    val topArtists: List<WrappedRankEntry>,
    val topAlbums: List<WrappedRankEntry>,
    val topGenres: List<WrappedRankEntry>,
    val mostActiveMonth: MonthBucket?,
    /** 0 = Sunday .. 6 = Saturday, -1 when no data. */
    val mostActiveDayOfWeek: Int,
    /** "Morning" | "Afternoon" | "Evening" | "Night" | null */
    val favoritePeriodOfDay: String?,
    val longestSessionMs: Long,
    val monthlyTrend: List<MonthBucket>,
    val newArtists: List<String>,
    val newAlbums: List<String>,
    val growingArtists: List<WrappedRankEntry>,
    val personalityTitle: String,
    val personalityReason: String,
    val earliestHistoryMs: Long?,
    val partialPeriod: Boolean
)

private fun rankBy(
    plays: List<PlayInstance>,
    key: (PlayInstance) -> String,
    subtitle: (PlayInstance) -> String,
    limit: Int = 5
): List<WrappedRankEntry> =
    plays.groupBy(key).entries
        .filter { it.key.isNotBlank() }
        .map { (name, group) ->
            WrappedRankEntry(
                name = name,
                subtitle = subtitle(group.first()),
                plays = group.size,
                listenedMs = group.sumOf { it.listenedMs },
                songId = group.maxByOrNull { it.listenedMs }?.songId ?: -1L
            )
        }
        .sortedWith(
            compareByDescending<WrappedRankEntry> { it.plays }
                .thenByDescending { it.listenedMs }
                .thenBy { it.name.lowercase() }
        )
        .take(limit)

/**
 * Aggregate [allEvents] (full recorded history, for discovery comparisons)
 * into statistics for [period]. Pure and deterministic.
 */
fun aggregateWrapped(
    allEvents: List<ListeningEvent>,
    period: WrappedPeriod,
    zone: TimeZone = TimeZone.getDefault()
): WrappedStats {
    val earliest = allEvents.minOfOrNull { it.startedAtMs }
    val periodEvents = allEvents.filter { period.contains(it.startedAtMs) }
    val allPlays = mergePlayInstances(allEvents)
    val plays = mergePlayInstances(periodEvents)
    val meaningful = plays.filter { it.meaningful }

    val totalMs = periodEvents.sumOf { it.listenedMs.coerceAtLeast(0L) }
    val sessions = periodEvents.map { it.sessionId }.distinct().size
    val longestSession = periodEvents.groupBy { it.sessionId }.values
        .maxOfOrNull { group -> group.sumOf { it.listenedMs.coerceAtLeast(0L) } } ?: 0L

    // Monthly buckets across the period (capped at 24 for display sanity).
    val monthNames = arrayOf(
        "Jan", "Feb", "Mar", "Apr", "May", "Jun",
        "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"
    )
    val byMonth = periodEvents.groupBy { event ->
        val cal = calendarAt(event.startedAtMs, zone)
        cal.get(Calendar.YEAR) to cal.get(Calendar.MONTH)
    }
    val monthlyTrend = byMonth.entries
        .map { (ym, group) ->
            MonthBucket(
                label = "${monthNames[ym.second]} ${ym.first}",
                year = ym.first,
                monthZeroBased = ym.second,
                listenedMs = group.sumOf { it.listenedMs.coerceAtLeast(0L) }
            )
        }
        .sortedWith(compareBy({ it.year }, { it.monthZeroBased }))
        .takeLast(24)
    val mostActiveMonth = monthlyTrend.maxByOrNull { it.listenedMs }

    val byDay = periodEvents.groupBy {
        calendarAt(it.startedAtMs, zone).get(Calendar.DAY_OF_WEEK) - 1
    }.mapValues { (_, group) -> group.sumOf { it.listenedMs.coerceAtLeast(0L) } }
    val mostActiveDay = byDay.maxByOrNull { it.value }?.key ?: -1

    fun periodOfDay(hour: Int): String = when (hour) {
        in 5..11 -> "Morning"
        in 12..16 -> "Afternoon"
        in 17..21 -> "Evening"
        else -> "Night"
    }
    val byPeriodOfDay = periodEvents.groupBy {
        periodOfDay(calendarAt(it.startedAtMs, zone).get(Calendar.HOUR_OF_DAY))
    }.mapValues { (_, group) -> group.sumOf { it.listenedMs.coerceAtLeast(0L) } }
    val favoritePeriod = byPeriodOfDay.maxByOrNull { it.value }?.key

    // Discovery: first meaningful play inside the period, none before it.
    val beforePeriod = allPlays.filter { it.meaningful && it.startedAtMs < period.startMs }
    val knownArtists = beforePeriod.map { it.artist.lowercase() }.toSet()
    val knownAlbums = beforePeriod.map { "${it.artist.lowercase()}|${it.album.lowercase()}" }.toSet()
    val newArtists = meaningful
        .filter { it.artist.isNotBlank() && it.artist.lowercase() !in knownArtists }
        .groupBy { it.artist }
        .entries.sortedByDescending { it.value.sumOf { p -> p.listenedMs } }
        .map { it.key }
    val newAlbums = meaningful
        .filter {
            it.album.isNotBlank() &&
                "${it.artist.lowercase()}|${it.album.lowercase()}" !in knownAlbums
        }
        .groupBy { it.album }
        .entries.sortedByDescending { it.value.sumOf { p -> p.listenedMs } }
        .map { it.key }

    // Growing artists: more meaningful plays than in the previous
    // equal-length period immediately before this one.
    val periodLength = (period.endMs - period.startMs).coerceAtLeast(1L)
    val previousPlays = allPlays.filter {
        it.meaningful && it.startedAtMs >= period.startMs - periodLength &&
            it.startedAtMs < period.startMs
    }
    val previousByArtist = previousPlays.groupingBy { it.artist }.eachCount()
    val growing = meaningful.groupBy { it.artist }.entries
        .filter { it.key.isNotBlank() }
        .map { (artist, group) ->
            val before = previousByArtist[artist] ?: 0
            Triple(artist, group, group.size - before)
        }
        .filter { it.third > 0 && (previousByArtist[it.first] ?: 0) > 0 }
        .sortedByDescending { it.third }
        .take(5)
        .map { (artist, group, growth) ->
            WrappedRankEntry(
                name = artist,
                subtitle = "+$growth plays vs previous period",
                plays = group.size,
                listenedMs = group.sumOf { it.listenedMs },
                songId = group.maxByOrNull { it.listenedMs }?.songId ?: -1L
            )
        }

    val (personalityTitle, personalityReason) = listeningPersonality(
        meaningful = meaningful,
        totalMs = totalMs,
        sessions = sessions,
        newArtistCount = newArtists.size,
        favoritePeriod = favoritePeriod,
        longestSessionMs = longestSession
    )

    return WrappedStats(
        period = period,
        hasData = periodEvents.isNotEmpty(),
        totalListenedMs = totalMs,
        meaningfulPlays = meaningful.size,
        uniqueTracks = meaningful.map { it.songId }.distinct().size,
        uniqueArtists = meaningful.map { it.artist.lowercase() }.filter { it.isNotBlank() }.distinct().size,
        uniqueAlbums = meaningful.map { "${it.artist.lowercase()}|${it.album.lowercase()}" }.distinct().size,
        sessions = sessions,
        topTracks = rankBy(meaningful, { it.title }, { it.artist }),
        topArtists = rankBy(meaningful, { it.artist }, { "${it.album}" }),
        topAlbums = rankBy(meaningful, { it.album }, { it.artist }),
        topGenres = rankBy(
            meaningful.filter { it.genre.isNotBlank() && !it.genre.equals("Unknown genre", true) },
            { it.genre }, { "" }
        ),
        mostActiveMonth = mostActiveMonth,
        mostActiveDayOfWeek = mostActiveDay,
        favoritePeriodOfDay = favoritePeriod,
        longestSessionMs = longestSession,
        monthlyTrend = monthlyTrend,
        newArtists = newArtists.take(10),
        newAlbums = newAlbums.take(10),
        growingArtists = growing,
        personalityTitle = personalityTitle,
        personalityReason = personalityReason,
        earliestHistoryMs = earliest,
        partialPeriod = earliest != null && earliest > period.startMs
    )
}

/**
 * Transparent rule-based listening personality. Every rule is stated in the
 * reason text; this is a fun summary of habits, not a scientific claim.
 */
fun listeningPersonality(
    meaningful: List<PlayInstance>,
    totalMs: Long,
    sessions: Int,
    newArtistCount: Int,
    favoritePeriod: String?,
    longestSessionMs: Long
): Pair<String, String> {
    if (meaningful.isEmpty()) {
        return "The Quiet Starter" to
            "Not enough recorded listening yet — your personality card fills in as ICE records real plays."
    }
    val uniqueArtists = meaningful.map { it.artist.lowercase() }.distinct().size
    val repeatRatio = meaningful.size.toFloat() / max(1, meaningful.map { it.songId }.distinct().size)
    val discoveryRatio = if (uniqueArtists == 0) 0f else newArtistCount.toFloat() / uniqueArtists
    val avgSessionMs = if (sessions == 0) 0L else totalMs / sessions
    return when {
        discoveryRatio >= 0.5f && newArtistCount >= 5 ->
            "The Explorer" to
                "Over half the artists you played in this period were new to your ICE history ($newArtistCount new artists)."
        repeatRatio >= 3f ->
            "The Devoted Repeater" to
                "You return to your favorites: about ${"%.1f".format(repeatRatio)} meaningful plays per unique track."
        longestSessionMs >= 2L * 60 * 60 * 1000 ->
            "The Marathon Listener" to
                "Your longest single session ran ${formatDurationWords(longestSessionMs)} without a 30-minute break."
        favoritePeriod == "Night" ->
            "The Night Owl" to
                "Most of your listening time in this period happened at night (10pm–5am)."
        favoritePeriod == "Morning" ->
            "The Early Riser" to
                "Most of your listening time in this period happened in the morning (5am–12pm)."
        avgSessionMs in 1 until 15L * 60 * 1000 && sessions >= 10 ->
            "The Snack-Sized Listener" to
                "Short and frequent: $sessions sessions averaging under 15 minutes each."
        uniqueArtists >= 25 ->
            "The Wide-Angle Listener" to
                "You spread listening across $uniqueArtists different artists in this period."
        else ->
            "The Steady Curator" to
                "Balanced habits: ${meaningful.size} meaningful plays across $uniqueArtists artists and $sessions sessions."
    }
}

/** "3h 24m", "42m", "35s" style durations. */
fun formatDurationWords(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return when {
        hours > 0 -> "${hours}h ${minutes}m"
        minutes > 0 -> "${minutes}m"
        else -> "${seconds}s"
    }
}

fun dayOfWeekName(index: Int): String = when (index) {
    0 -> "Sunday"; 1 -> "Monday"; 2 -> "Tuesday"; 3 -> "Wednesday"
    4 -> "Thursday"; 5 -> "Friday"; 6 -> "Saturday"
    else -> "—"
}
