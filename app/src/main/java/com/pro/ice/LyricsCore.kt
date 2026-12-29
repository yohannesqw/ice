package com.pro.ice

/**
 * Pure lyrics logic: LRC parsing, metadata cleanup and match scoring.
 * No Android dependencies so it can be unit-tested on the JVM.
 */

/** One word with its own timestamp (enhanced/karaoke LRC). */
data class LyricWord(val timeMs: Long, val text: String)

data class LyricLine(
    val timeMs: Long?,
    val text: String,
    /** Word-level timestamps when the source provides them (enhanced LRC
     *  `<mm:ss.xx>word` tags). Empty for ordinary line-synced lyrics —
     *  karaoke highlighting is only offered when this is non-empty. */
    val words: List<LyricWord> = emptyList()
)

/**
 * Robust LRC parser.
 * - [mm:ss.xx], [mm:ss.xxx], [mm:ss], [hh:mm:ss.xx]
 * - multiple timestamps on one line -> one entry per timestamp
 * - [offset:+/-ms] tag applied to every line
 * - metadata tags ([ti:], [ar:], [al:], [by:], [length:], ...) ignored
 * - unsorted lines are sorted; timed lines keep empty text as instrumental
 *   breaks; plain (untimed) text is preserved in order.
 */
fun parseLyrics(raw: String): List<LyricLine> {
    if (raw.isBlank()) return emptyList()
    val timeRegex = Regex("""\[(\d+):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    val hourRegex = Regex("""\[(\d+):(\d{1,2}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    val offsetRegex = Regex("""(?i)\[offset:\s*([+-]?\d+)\s*]""")
    val metaRegex = Regex("""(?i)\[(ti|ar|al|by|length|re|ve|au|id|la):[^\]]*]""")

    val offsetMs = offsetRegex.find(raw)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    val timed = mutableListOf<LyricLine>()
    val plain = mutableListOf<LyricLine>()

    for (rawLine in raw.lines()) {
        var line = rawLine.replace(offsetRegex, "").replace(metaRegex, "")
        val times = mutableListOf<Long>()
        hourRegex.findAll(line).forEach { m ->
            val h = m.groupValues[1].toLongOrNull() ?: 0L
            val min = m.groupValues[2].toLongOrNull() ?: 0L
            val sec = m.groupValues[3].toLongOrNull() ?: 0L
            val frac = m.groupValues[4].padEnd(3, '0').take(3).toLongOrNull() ?: 0L
            times += h * 3_600_000L + min * 60_000L + sec * 1000L + frac
        }
        line = line.replace(hourRegex, "")
        timeRegex.findAll(line).forEach { m ->
            val min = m.groupValues[1].toLongOrNull() ?: 0L
            val sec = m.groupValues[2].toLongOrNull() ?: 0L
            val frac = m.groupValues[3].padEnd(3, '0').take(3).toLongOrNull() ?: 0L
            times += min * 60_000L + sec * 1000L + frac
        }
        line = line.replace(timeRegex, "").trim()
        // Enhanced LRC word tags: <mm:ss.xx>word <mm:ss.xx>word ...
        val words = mutableListOf<LyricWord>()
        if (line.contains('<')) {
            val wordRegex = Regex("""<(\d+):(\d{1,2})(?:[.:](\d{1,3}))?>([^<]*)""")
            wordRegex.findAll(line).forEach { m ->
                val min = m.groupValues[1].toLongOrNull() ?: 0L
                val sec = m.groupValues[2].toLongOrNull() ?: 0L
                val frac = m.groupValues[3].padEnd(3, '0').take(3).toLongOrNull() ?: 0L
                val wordText = m.groupValues[4]
                if (wordText.isNotEmpty()) {
                    words += LyricWord(
                        (min * 60_000L + sec * 1000L + frac + offsetMs).coerceAtLeast(0L),
                        wordText
                    )
                }
            }
            line = if (words.isNotEmpty()) {
                words.joinToString("") { it.text }.trim()
            } else {
                // Not word tags; strip any stray angle-bracket tags.
                line.replace(Regex("""<[^>]*>"""), "").trim()
            }
        }
        if (times.isEmpty()) {
            if (line.isNotEmpty()) plain += LyricLine(null, line, words)
        } else {
            // Keep empty timed lines: they mark instrumental breaks.
            times.forEach { t -> timed += LyricLine((t + offsetMs).coerceAtLeast(0L), line, words) }
        }
    }
    return if (timed.isNotEmpty()) timed.sortedBy { it.timeMs } else plain
}

fun List<LyricLine>.isSynced(): Boolean = any { it.timeMs != null }

/** Index of the active synced line for a playback position, or -1. */
fun activeLyricIndex(lines: List<LyricLine>, positionMs: Long, offsetMs: Long = 0L): Int {
    val effective = positionMs + offsetMs
    var lo = 0
    var hi = lines.size - 1
    var result = -1
    while (lo <= hi) {
        val mid = (lo + hi) / 2
        val t = lines[mid].timeMs
        if (t == null) { lo = mid + 1; continue }
        if (t <= effective) { result = mid; lo = mid + 1 } else hi = mid - 1
    }
    return result
}

// ---------------------------------------------------------------------------
// Metadata cleanup + matching
// ---------------------------------------------------------------------------

private val noisePatterns = listOf(
    Regex("""(?i)\s*[\(\[][^\)\]]*(remaster|remix|live|radio edit|explicit|clean|deluxe|bonus|version|edit|mono|stereo|acoustic|instrumental|karaoke|sped up|slowed)[^\)\]]*[\)\]]"""),
    Regex("""(?i)\s*-\s*(remaster(ed)?|live|radio edit|single version|album version).*$"""),
    Regex("""(?i)\s*[\(\[]\s*(feat\.?|ft\.?|featuring)\s+[^\)\]]*[\)\]]"""),
    Regex("""(?i)\s+(feat\.?|ft\.?|featuring)\s+.+$""")
)

/** Strip common release-noise so provider search can match the core title. */
fun cleanTitle(title: String): String {
    var result = title.trim()
    noisePatterns.forEach { result = it.replace(result, "") }
    return result.trim().trim('-', '·', '|').trim().ifBlank { title.trim() }
}

/** Primary artist only (drops feat./with/& collaborators for search fallback). */
fun primaryArtist(artist: String): String {
    var result = artist.trim()
    result = Regex("""(?i)\s+(feat\.?|ft\.?|featuring|with)\s+.+$""").replace(result, "")
    result = result.split(",", ";").firstOrNull()?.trim().orEmpty()
    return result.ifBlank { artist.trim() }
}

fun normalizeForMatch(value: String): String =
    value.lowercase()
        .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()

private fun levenshtein(a: String, b: String): Int {
    if (a == b) return 0
    if (a.isEmpty()) return b.length
    if (b.isEmpty()) return a.length
    var prev = IntArray(b.length + 1) { it }
    var curr = IntArray(b.length + 1)
    for (i in 1..a.length) {
        curr[0] = i
        for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            curr[j] = minOf(prev[j] + 1, curr[j - 1] + 1, prev[j - 1] + cost)
        }
        val tmp = prev; prev = curr; curr = tmp
    }
    return prev[b.length]
}

/** 0..1 similarity combining exact/contains, token overlap and edit distance. */
fun textSimilarity(aRaw: String, bRaw: String): Double {
    val a = normalizeForMatch(cleanTitle(aRaw))
    val b = normalizeForMatch(cleanTitle(bRaw))
    if (a.isEmpty() || b.isEmpty()) return 0.0
    if (a == b) return 1.0
    if (a.contains(b) || b.contains(a)) return 0.9
    val aTokens = a.split(" ").toSet()
    val bTokens = b.split(" ").toSet()
    val jaccard = aTokens.intersect(bTokens).size.toDouble() /
        aTokens.union(bTokens).size.coerceAtLeast(1)
    val editRatio = 1.0 - levenshtein(a, b).toDouble() / maxOf(a.length, b.length)
    return maxOf(jaccard, editRatio)
}

data class LyricsCandidate(
    val providerId: Long,
    val provider: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationSec: Double,
    val instrumental: Boolean,
    val plainLyrics: String?,
    val syncedLyrics: String?,
    val score: Double = 0.0
) {
    val hasSynced: Boolean get() = !syncedLyrics.isNullOrBlank()
    val hasPlain: Boolean get() = !plainLyrics.isNullOrBlank()
    val usable: Boolean get() = instrumental || hasSynced || hasPlain
}

/** Score a candidate against the local track. Roughly 0..113. */
fun scoreCandidate(
    candidate: LyricsCandidate,
    title: String,
    artist: String,
    album: String,
    durationMs: Long,
    preferSynced: Boolean
): Double {
    val titleSim = textSimilarity(candidate.title, title)
    val artistSim = textSimilarity(candidate.artist, artist)
    val albumSim = if (album.isBlank() || candidate.album.isBlank()) 0.5
        else textSimilarity(candidate.album, album)
    val durationScore = if (durationMs <= 0 || candidate.durationSec <= 0) 7.0 else {
        val diff = kotlin.math.abs(candidate.durationSec - durationMs / 1000.0)
        when {
            diff <= 2 -> 15.0
            diff <= 5 -> 12.0
            diff <= 10 -> 8.0
            diff <= 20 -> 4.0
            else -> 0.0
        }
    }
    val syncedBonus = if (preferSynced && candidate.hasSynced) 8.0 else 0.0
    return titleSim * 50 + artistSim * 35 + albumSim * 5 + durationScore + syncedBonus
}

/**
 * Decide whether the best candidate can be accepted automatically.
 * Ambiguous results are exposed to the user instead of guessed.
 */
fun isConfidentMatch(sorted: List<LyricsCandidate>, title: String, artist: String): Boolean {
    val best = sorted.firstOrNull() ?: return false
    if (!best.usable) return false
    if (textSimilarity(best.title, title) < 0.8) return false
    if (textSimilarity(best.artist, artist) < 0.55) return false
    if (best.score < 78.0) return false
    val second = sorted.getOrNull(1)
    if (second != null && second.usable && best.score < 92.0 && best.score - second.score < 4.0) {
        return false
    }
    return true
}

/** True when any line carries word-level timestamps (karaoke-capable). */
fun List<LyricLine>.hasWordTiming(): Boolean = any { it.words.isNotEmpty() }

/** Index of the active word within [line] at [positionMs], or -1. */
fun activeWordIndex(line: LyricLine, positionMs: Long, offsetMs: Long = 0L): Int {
    if (line.words.isEmpty()) return -1
    val effective = positionMs + offsetMs
    var result = -1
    for ((index, word) in line.words.withIndex()) {
        if (word.timeMs <= effective) result = index else break
    }
    return result
}
