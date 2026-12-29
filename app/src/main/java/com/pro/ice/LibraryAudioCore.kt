package com.pro.ice

import java.security.MessageDigest
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Pure logic for v2.13 features 3-5: library filters, duplicate finding,
 * gapless/crossfade interaction, ReplayGain tag parsing, loudness gain math
 * and measured-loudness calculation. No Android dependencies; unit-tested
 * on the bare JVM classpath.
 */

// ---------------------------------------------------------------------------
// 3. Library filters
// ---------------------------------------------------------------------------

data class LibraryFilterSettings(
    /** Normalized folder keys the user excluded. Empty = all folders shown. */
    val excludedFolders: Set<String> = emptySet(),
    /** One of 0 / 15 / 30 / 60 seconds. */
    val minDurationSec: Int = 0,
    /** Hide ringtones / notifications / alarms / voice recordings. */
    val excludeNonMusic: Boolean = true
) {
    fun sanitized(): LibraryFilterSettings = copy(
        excludedFolders = excludedFolders.map { normalizeFolderKey(it) }
            .filter { it.isNotBlank() }.toSet(),
        minDurationSec = if (minDurationSec in MIN_DURATION_CHOICES) minDurationSec else 0
    )

    companion object {
        val MIN_DURATION_CHOICES = listOf(0, 15, 30, 60)
    }
}

/** Folder identity: relative path when known, else the folder name. */
fun normalizeFolderKey(raw: String): String =
    raw.trim().replace('\\', '/').trim('/').lowercase()

/** Everything the filter needs about one scanned track. */
data class FilterTrackInput(
    val songId: Long,
    val title: String,
    val folder: String,
    val durationMs: Long,
    val path: String? = null,
    val isMusic: Boolean = true,
    val isRingtone: Boolean = false,
    val isNotification: Boolean = false,
    val isAlarm: Boolean = false
) {
    val folderKey: String get() = normalizeFolderKey(folder)
}

object LibraryFilters {

    private val nonMusicFolderSegments = setOf(
        "ringtones", "ringtone", "notifications", "notification",
        "alarms", "alarm", "voice recordings", "voicerecordings",
        "call recordings", "callrecordings", "recordings",
        "voice notes", "voicenotes", "whatsapp voice notes",
        "whatsapp audio", "sounds", "ui sounds", "system sounds"
    )

    private val voiceTitlePatterns = listOf(
        Regex("""^rec[ _-]?\d{4,}"""),
        Regex("""^voice[ _-]?(recording|note|memo)"""),
        Regex("""^call[ _-]?recording"""),
        Regex("""^recording[ _-]?\d"""),
        Regex("""^audio[ _-]?recording"""),
        Regex("""^memo[ _-]?\d""")
    )

    /**
     * Heuristic non-music classification. MediaStore flags win when set;
     * folder segments and recording-style titles catch voice/call
     * recordings that some OEMs flag as music. Deliberately conservative:
     * a normal song in a "Music" folder is never classified non-music by
     * title alone unless it matches a recording pattern above.
     */
    fun isNonMusic(track: FilterTrackInput): Boolean {
        if (track.isRingtone || track.isNotification || track.isAlarm) return true
        if (!track.isMusic) return true
        val segments = (track.folder + "/" + (track.path ?: ""))
            .replace('\\', '/').lowercase().split('/')
            .map { it.trim() }.filter { it.isNotBlank() }
        if (segments.any { it in nonMusicFolderSegments }) return true
        val title = track.title.trim().lowercase()
        if (voiceTitlePatterns.any { it.containsMatchIn(title) }) return true
        return false
    }

    fun accepts(track: FilterTrackInput, settings: LibraryFilterSettings): Boolean {
        val s = settings.sanitized()
        if (track.folderKey in s.excludedFolders) return false
        if (s.minDurationSec > 0 && track.durationMs < s.minDurationSec * 1000L) return false
        if (s.excludeNonMusic && isNonMusic(track)) return false
        return true
    }

    fun <T> apply(
        items: List<T>,
        settings: LibraryFilterSettings,
        input: (T) -> FilterTrackInput
    ): List<T> = items.filter { accepts(input(it), settings) }

    data class FolderCount(val folder: String, val key: String, val count: Int)

    /** Actual library folders with track counts, largest first. */
    fun folderCounts(tracks: List<FilterTrackInput>): List<FolderCount> =
        tracks.groupBy { it.folderKey }
            .map { (key, list) ->
                FolderCount(
                    folder = list.first().folder.ifBlank { "Music" },
                    key = key,
                    count = list.size
                )
            }
            .sortedWith(compareByDescending<FolderCount> { it.count }
                .thenBy { it.folder.lowercase() })

    data class FilterSummary(val total: Int, val shown: Int) {
        val hidden: Int get() = total - shown
    }

    fun summarize(
        tracks: List<FilterTrackInput>,
        settings: LibraryFilterSettings
    ): FilterSummary = FilterSummary(
        total = tracks.size,
        shown = tracks.count { accepts(it, settings) }
    )
}

// ---------------------------------------------------------------------------
// 4. Duplicate finder
// ---------------------------------------------------------------------------

data class DuplicateCandidate(
    val songId: Long,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0,
    val sizeBytes: Long = 0,
    val mimeType: String = "",
    val folder: String = "",
    val hasArtwork: Boolean = false,
    val favorite: Boolean = false,
    val playlistCount: Int = 0,
    val playCount: Int = 0,
    /** Partial-content hash when computed; null = not yet / unreadable. */
    val partialHash: String? = null
) {
    /** Approximate bitrate from size/duration; 0 when unknown. */
    val approxBitrateKbps: Int
        get() = if (durationMs > 0 && sizeBytes > 0) {
            ((sizeBytes * 8.0) / (durationMs / 1000.0) / 1000.0).toInt()
        } else 0

    val isLossless: Boolean
        get() = mimeType.lowercase().let {
            it.contains("flac") || it.contains("wav") || it.contains("alac") ||
                it.contains("x-ape") || it.contains("aiff")
        }
}

enum class DuplicateConfidence(val label: String) {
    IDENTICAL_FILE("Identical file (same size and content hash)"),
    SAME_RECORDING("Same title, artist and duration"),
    UNCONFIRMED("Possible duplicate — content could not be read")
}

data class DuplicateGroup(
    val key: String,
    val title: String,
    val artist: String,
    val candidates: List<DuplicateCandidate>,
    val suggestedKeeperId: Long,
    val keeperReasons: List<String>,
    val confidence: DuplicateConfidence
) {
    /** Bytes freed if every non-keeper copy is deleted. */
    val reclaimableBytes: Long
        get() = candidates.filter { it.songId != suggestedKeeperId }
            .sumOf { it.sizeBytes }
}

object Duplicates {

    /** Duration tolerance for "same recording": ±2s or ±1.5%, whichever larger. */
    fun durationsMatch(aMs: Long, bMs: Long): Boolean {
        if (aMs <= 0 || bMs <= 0) return false
        val tolerance = max(2_000L, (max(aMs, bMs) * 0.015).toLong())
        return abs(aMs - bMs) <= tolerance
    }

    /**
     * Normalize for matching: lowercase, strip diacritics/punctuation,
     * drop bracketed qualifiers, feat. credits, leading track numbers and
     * file-copy suffixes like "(1)" / "copy".
     */
    fun normalizeText(raw: String): String {
        var s = Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("""\p{Mn}+"""), "")
        s = s.replace(Regex("""[\(\[][^\)\]]*[\)\]]"""), " ")
        s = s.replace(Regex("""\b(feat|ft|featuring)\b.*$"""), " ")
        s = s.replace(Regex("""^\s*\d{1,3}\s*[-._]\s*"""), " ")
        s = s.replace(Regex("""\s+copy(\s+\d+)?$"""), " ")
        s = s.replace(Regex("""[^a-z0-9]+"""), " ")
        return s.trim().replace(Regex("""\s+"""), " ")
    }

    fun normalizeArtist(raw: String): String {
        val n = normalizeText(raw)
        return if (n == "unknown artist" || n == "unknown") "" else n
    }

    fun groupKey(title: String, artist: String): String =
        normalizeText(title) + "|" + normalizeArtist(artist)

    /**
     * Group candidates into duplicate sets. Same normalized title+artist
     * and matching duration; size/hash only affect confidence, so a
     * 128 kbps and a 320 kbps copy of one recording still group together.
     * Tracks with an empty normalized title never group.
     */
    fun findGroups(candidates: List<DuplicateCandidate>): List<DuplicateGroup> {
        val byKey = candidates
            .filter { normalizeText(it.title).isNotBlank() }
            .groupBy { groupKey(it.title, it.artist) }
        val groups = mutableListOf<DuplicateGroup>()
        for ((key, list) in byKey) {
            if (list.size < 2) continue
            // Cluster by duration so a live version minutes longer than the
            // studio cut does not merge into the same group.
            val sorted = list.sortedBy { it.durationMs }
            val clusters = mutableListOf<MutableList<DuplicateCandidate>>()
            for (candidate in sorted) {
                val cluster = clusters.firstOrNull { existing ->
                    existing.any { durationsMatch(it.durationMs, candidate.durationMs) }
                }
                if (cluster != null) cluster += candidate
                else clusters += mutableListOf(candidate)
            }
            for (cluster in clusters) {
                if (cluster.size < 2) continue
                val keeper = suggestKeeper(cluster)
                groups += DuplicateGroup(
                    key = key + "|" + cluster.minOf { it.durationMs },
                    title = keeper.title,
                    artist = keeper.artist,
                    candidates = cluster.sortedWith(
                        compareByDescending<DuplicateCandidate> { it.songId == keeper.songId }
                            .thenByDescending { score(it) }
                    ),
                    suggestedKeeperId = keeper.songId,
                    keeperReasons = keeperReasons(keeper, cluster),
                    confidence = confidenceOf(cluster)
                )
            }
        }
        return groups.sortedByDescending { it.reclaimableBytes }
    }

    fun confidenceOf(cluster: List<DuplicateCandidate>): DuplicateConfidence {
        val hashes = cluster.mapNotNull { it.partialHash }
        val identicalPair = cluster.any { a ->
            a.partialHash != null && cluster.any { b ->
                b.songId != a.songId && b.partialHash == a.partialHash &&
                    b.sizeBytes == a.sizeBytes && a.sizeBytes > 0
            }
        }
        return when {
            identicalPair -> DuplicateConfidence.IDENTICAL_FILE
            hashes.isNotEmpty() -> DuplicateConfidence.SAME_RECORDING
            else -> DuplicateConfidence.UNCONFIRMED
        }
    }

    /**
     * Keep-best score: lossless and higher bitrate first, then the copy
     * the user actually uses (favorite, playlists, plays), then artwork
     * and size. Deterministic tie-break on song id.
     */
    fun score(candidate: DuplicateCandidate): Double {
        var s = 0.0
        if (candidate.isLossless) s += 100_000.0
        s += min(candidate.approxBitrateKbps, 1500).toDouble() * 10.0
        if (candidate.favorite) s += 5_000.0
        s += candidate.playlistCount * 1_500.0
        s += min(candidate.playCount, 200) * 10.0
        if (candidate.hasArtwork) s += 800.0
        s += min(candidate.sizeBytes / 1_000_000.0, 100.0)
        return s
    }

    fun suggestKeeper(cluster: List<DuplicateCandidate>): DuplicateCandidate =
        cluster.maxWithOrNull(
            compareBy<DuplicateCandidate> { score(it) }.thenBy { -it.songId }
        ) ?: cluster.first()

    fun keeperReasons(
        keeper: DuplicateCandidate,
        cluster: List<DuplicateCandidate>
    ): List<String> {
        val reasons = mutableListOf<String>()
        if (keeper.isLossless && cluster.any { !it.isLossless }) {
            reasons += "lossless format"
        } else if (keeper.approxBitrateKbps > 0 &&
            keeper.approxBitrateKbps >= cluster.maxOf { it.approxBitrateKbps } &&
            cluster.map { it.approxBitrateKbps }.distinct().size > 1
        ) {
            reasons += "highest bitrate (~${keeper.approxBitrateKbps} kbps)"
        }
        if (keeper.favorite && cluster.any { !it.favorite }) reasons += "favorited"
        if (keeper.playlistCount > 0 &&
            keeper.playlistCount >= cluster.maxOf { it.playlistCount }
        ) {
            reasons += "in ${keeper.playlistCount} playlist(s)"
        }
        if (keeper.playCount > 0 && keeper.playCount >= cluster.maxOf { it.playCount }) {
            reasons += "most played (${keeper.playCount})"
        }
        if (keeper.hasArtwork && cluster.any { !it.hasArtwork }) reasons += "has artwork"
        if (reasons.isEmpty()) reasons += "largest / best-quality copy"
        return reasons
    }

    /**
     * Partial-content hash: SHA-256 over file size + first 64 KB + last
     * 64 KB (the whole file when it fits in both windows). Pure so the
     * Android reader and tests share the exact construction.
     */
    const val PARTIAL_WINDOW_BYTES = 64 * 1024

    fun partialHash(sizeBytes: Long, head: ByteArray, tail: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(sizeBytes.toString().toByteArray(Charsets.UTF_8))
        digest.update(0)
        digest.update(head)
        digest.update(0)
        digest.update(tail)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

// ---------------------------------------------------------------------------
// 5a. Gapless vs crossfade
// ---------------------------------------------------------------------------

object GaplessLogic {
    /**
     * Gapless and crossfade are mutually exclusive: crossfade deliberately
     * overlaps/fades tracks, gapless plays the single timeline untouched.
     * Enabling one turns the other off; the last user action wins.
     */
    data class State(val gapless: Boolean, val crossfadeSeconds: Int)

    fun setGapless(state: State, enabled: Boolean): State =
        if (enabled) State(gapless = true, crossfadeSeconds = 0)
        else state.copy(gapless = false)

    fun setCrossfade(state: State, seconds: Int): State {
        val clamped = seconds.coerceIn(0, 12)
        return if (clamped > 0) State(gapless = false, crossfadeSeconds = clamped)
        else state.copy(crossfadeSeconds = 0)
    }

    /** Crossfade may only run when gapless is off. */
    fun crossfadeActive(state: State): Boolean =
        !state.gapless && state.crossfadeSeconds > 0
}

// ---------------------------------------------------------------------------
// 5b. ReplayGain tags + gain math
// ---------------------------------------------------------------------------

data class ReplayGainTags(
    val trackGainDb: Double? = null,
    val albumGainDb: Double? = null,
    val trackPeak: Double? = null,
    val albumPeak: Double? = null
) {
    val hasAnyGain: Boolean get() = trackGainDb != null || albumGainDb != null
}

enum class LoudnessMode(val id: String, val label: String) {
    OFF("off", "Off"),
    TRACK("track", "Track"),
    ALBUM("album", "Album");

    companion object {
        fun fromId(id: String?): LoudnessMode =
            entries.firstOrNull { it.id == id } ?: OFF
    }
}

enum class LoudnessSource(val label: String) {
    TAG("ReplayGain tag"),
    MEASURED("Measured by ICE (approx.)"),
    NONE("No loudness data")
}

data class LoudnessInfo(
    val source: LoudnessSource = LoudnessSource.NONE,
    /** Gain before preamp/clipping, dB. Null = unknown (unity). */
    val gainDb: Double? = null,
    /** Linear peak 0..~1.5 when known, for clipping prevention. */
    val peak: Double? = null,
    /** Measured integrated loudness when source == MEASURED. */
    val measuredLufs: Double? = null,
    val detail: String = ""
)

object LoudnessMath {
    /** ReplayGain 2.0 reference: measured tracks aim at -18 LUFS. */
    const val TARGET_LUFS = -18.0
    const val MIN_GAIN_DB = -24.0
    const val MAX_GAIN_DB = 12.0
    const val MIN_PREAMP_DB = -12.0
    const val MAX_PREAMP_DB = 12.0

    fun measuredGainDb(measuredLufs: Double): Double = TARGET_LUFS - measuredLufs

    /**
     * Total applied gain: loudness gain + user preamp, capped so the
     * known peak cannot clip (gain <= -20*log10(peak)) and clamped to a
     * sane range. Unknown loudness is unity (0 dB) regardless of preamp,
     * so an unanalyzed track is never boosted blindly.
     */
    fun totalGainDb(info: LoudnessInfo, preampDb: Double): Double {
        val base = info.gainDb ?: return 0.0
        var total = base + preampDb.coerceIn(MIN_PREAMP_DB, MAX_PREAMP_DB)
        val peak = info.peak
        if (peak != null && peak > 0.0) {
            val maxBeforeClip = -20.0 * log10(peak)
            total = min(total, maxBeforeClip)
        }
        return total.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
    }

    /**
     * Split a gain into ExoPlayer volume (0..1, attenuation only) and a
     * positive LoudnessEnhancer boost in millibels. When the enhancer is
     * unavailable the boost part is simply not applied (never faked).
     */
    data class AppliedGain(val volumeFactor: Float, val enhancerMillibels: Int)

    fun appliedGain(totalGainDb: Double): AppliedGain {
        val linear = 10.0.pow(totalGainDb / 20.0)
        return AppliedGain(
            volumeFactor = min(1.0, linear).toFloat().coerceIn(0f, 1f),
            enhancerMillibels = if (totalGainDb > 0) {
                (totalGainDb * 100).toInt()
            } else 0
        )
    }

    /** Energy-average loudness of an album's measured tracks. */
    fun albumLufs(trackLufs: List<Double>): Double? {
        if (trackLufs.isEmpty()) return null
        val meanEnergy = trackLufs.sumOf { 10.0.pow(it / 10.0) } / trackLufs.size
        return 10.0 * log10(meanEnergy)
    }

    /**
     * Pick the effective loudness for a mode. Album mode prefers the
     * album tag / album measurement and falls back to the track value;
     * the returned detail says which was used. Off = unity, no source.
     */
    fun resolve(
        mode: LoudnessMode,
        tags: ReplayGainTags?,
        measuredTrackLufs: Double?,
        measuredTrackPeak: Double?,
        measuredAlbumLufs: Double? = null
    ): LoudnessInfo {
        if (mode == LoudnessMode.OFF) return LoudnessInfo(detail = "Loudness off")
        if (tags != null && tags.hasAnyGain) {
            return if (mode == LoudnessMode.ALBUM && tags.albumGainDb != null) {
                LoudnessInfo(
                    source = LoudnessSource.TAG,
                    gainDb = tags.albumGainDb,
                    peak = tags.albumPeak ?: tags.trackPeak,
                    detail = "Album gain tag"
                )
            } else {
                LoudnessInfo(
                    source = LoudnessSource.TAG,
                    gainDb = tags.trackGainDb ?: tags.albumGainDb,
                    peak = tags.trackPeak ?: tags.albumPeak,
                    detail = if (mode == LoudnessMode.ALBUM) {
                        "Track gain tag (no album tag)"
                    } else "Track gain tag"
                )
            }
        }
        if (measuredTrackLufs != null) {
            val useAlbum = mode == LoudnessMode.ALBUM && measuredAlbumLufs != null
            val lufs = if (useAlbum) measuredAlbumLufs!! else measuredTrackLufs
            return LoudnessInfo(
                source = LoudnessSource.MEASURED,
                gainDb = measuredGainDb(lufs),
                peak = measuredTrackPeak,
                measuredLufs = lufs,
                detail = if (useAlbum) {
                    "Measured album loudness (approx.)"
                } else "Measured track loudness (approx.)"
            )
        }
        return LoudnessInfo(detail = "Not analyzed yet — playing at unity gain")
    }
}

object ReplayGainParser {

    private val numberPattern = Regex("""[-+]?\d+(?:\.\d+)?""")

    fun parseGainValue(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val match = numberPattern.find(raw.trim()) ?: return null
        return match.value.toDoubleOrNull()?.takeIf { it in -60.0..60.0 }
    }

    fun parsePeakValue(raw: String?): Double? {
        if (raw.isNullOrBlank()) return null
        val match = numberPattern.find(raw.trim()) ?: return null
        return match.value.toDoubleOrNull()?.takeIf { it > 0.0 && it <= 4.0 }
    }

    private fun tagsFromMap(map: Map<String, String>): ReplayGainTags? {
        fun get(vararg keys: String): String? =
            keys.firstNotNullOfOrNull { map[it] }
        val tags = ReplayGainTags(
            trackGainDb = parseGainValue(
                get("replaygain_track_gain", "replaygain track gain")
            ),
            albumGainDb = parseGainValue(
                get("replaygain_album_gain", "replaygain album gain")
            ),
            trackPeak = parsePeakValue(get("replaygain_track_peak")),
            albumPeak = parsePeakValue(get("replaygain_album_peak"))
        )
        return if (tags.hasAnyGain || tags.trackPeak != null ||
            tags.albumPeak != null
        ) tags else null
    }

    /**
     * Parse ReplayGain from a bounded file head. Supports ID3v2.3/2.4
     * TXXX frames (MP3), FLAC Vorbis comments, and Ogg Vorbis/Opus
     * comment packets. Returns null when no RG data is present in the
     * bytes given — never invents values.
     */
    fun parseHead(head: ByteArray): ReplayGainTags? {
        if (head.size < 4) return null
        return when {
            head.startsWithAscii("ID3") -> parseId3(head)
            head.startsWithAscii("fLaC") -> parseFlac(head)
            head.startsWithAscii("OggS") -> parseOgg(head)
            else -> null
        }
    }

    private fun ByteArray.startsWithAscii(s: String): Boolean {
        if (size < s.length) return false
        return s.indices.all { this[it] == s[it].code.toByte() }
    }

    // ---- ID3v2 ----

    private fun parseId3(head: ByteArray): ReplayGainTags? {
        if (head.size < 10) return null
        val major = head[3].toInt() and 0xFF
        if (major != 3 && major != 4) return null
        val tagSize = synchsafe(head, 6) ?: return null
        val end = min(head.size, 10 + tagSize)
        var pos = 10
        // Extended header (v2.3 flag 0x40 / v2.4 flag 0x40): skip it.
        val flags = head[5].toInt() and 0xFF
        if (flags and 0x40 != 0 && pos + 4 <= end) {
            val extSize = if (major == 4) synchsafe(head, pos) ?: 0
            else beInt(head, pos) + 4
            pos += extSize
        }
        val map = HashMap<String, String>()
        while (pos + 10 <= end) {
            val frameId = String(head, pos, 4, Charsets.US_ASCII)
            if (!frameId.all { it in 'A'..'Z' || it in '0'..'9' }) break
            val frameSize = if (major == 4) synchsafe(head, pos + 4) ?: break
            else beInt(head, pos + 4)
            if (frameSize <= 0 || pos + 10 + frameSize > head.size + 0) {
                // Frame extends past the bounded head: stop, keep what we have.
                if (pos + 10 + frameSize > end && frameId != "TXXX") break
                if (frameSize <= 0) break
            }
            val frameEnd = min(end, pos + 10 + frameSize)
            if (frameId == "TXXX" && frameEnd > pos + 11) {
                parseTxxx(head, pos + 10, frameEnd)?.let { (k, v) ->
                    map.putIfAbsent(k.lowercase(), v)
                }
            }
            pos += 10 + frameSize
        }
        return tagsFromMap(map)
    }

    private fun parseTxxx(head: ByteArray, start: Int, end: Int): Pair<String, String>? {
        if (start >= end) return null
        val encoding = head[start].toInt() and 0xFF
        val bodyStart = start + 1
        return when (encoding) {
            0, 3 -> {
                val charset = if (encoding == 3) Charsets.UTF_8
                else Charsets.ISO_8859_1
                val nul = (bodyStart until end).firstOrNull { head[it] == 0.toByte() }
                    ?: return null
                val key = String(head, bodyStart, nul - bodyStart, charset)
                val value = String(head, nul + 1, end - nul - 1, charset)
                    .trim('\u0000', ' ')
                key to value
            }
            1, 2 -> {
                // UTF-16 with BOM (1) or big-endian (2); double-null split.
                var nul = -1
                var i = bodyStart
                while (i + 1 < end) {
                    if (head[i] == 0.toByte() && head[i + 1] == 0.toByte() &&
                        (i - bodyStart) % 2 == 0
                    ) {
                        nul = i; break
                    }
                    i += 2
                }
                if (nul < 0) return null
                val charset = if (encoding == 1) Charsets.UTF_16
                else Charsets.UTF_16BE
                val key = String(head, bodyStart, nul - bodyStart, charset)
                val valueStart = nul + 2
                if (valueStart > end) return key to ""
                val value = String(head, valueStart, end - valueStart, charset)
                    .trim('\u0000', ' ')
                key to value
            }
            else -> null
        }
    }

    private fun synchsafe(bytes: ByteArray, offset: Int): Int? {
        if (offset + 4 > bytes.size) return null
        var value = 0
        for (i in 0 until 4) {
            val b = bytes[offset + i].toInt() and 0xFF
            if (b and 0x80 != 0) return null
            value = (value shl 7) or b
        }
        return value
    }

    private fun beInt(bytes: ByteArray, offset: Int): Int {
        if (offset + 4 > bytes.size) return -1
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }

    // ---- Vorbis comments (shared by FLAC and Ogg) ----

    private fun parseVorbisComment(
        bytes: ByteArray,
        start: Int,
        end: Int
    ): Map<String, String>? {
        var pos = start
        fun leInt(): Int? {
            if (pos + 4 > end) return null
            val v = (bytes[pos].toInt() and 0xFF) or
                ((bytes[pos + 1].toInt() and 0xFF) shl 8) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4
            return v
        }
        val vendorLength = leInt() ?: return null
        if (vendorLength < 0 || pos + vendorLength > end) return null
        pos += vendorLength
        val count = leInt() ?: return null
        if (count < 0 || count > 10_000) return null
        val map = HashMap<String, String>()
        repeat(count) {
            val length = leInt() ?: return map
            if (length < 0 || pos + length > end) return map
            val entry = String(bytes, pos, length, Charsets.UTF_8)
            pos += length
            val eq = entry.indexOf('=')
            if (eq > 0) {
                map.putIfAbsent(
                    entry.substring(0, eq).trim().lowercase(),
                    entry.substring(eq + 1).trim()
                )
            }
        }
        return map
    }

    private fun parseFlac(head: ByteArray): ReplayGainTags? {
        var pos = 4
        while (pos + 4 <= head.size) {
            val header = head[pos].toInt() and 0xFF
            val isLast = header and 0x80 != 0
            val type = header and 0x7F
            val length = ((head[pos + 1].toInt() and 0xFF) shl 16) or
                ((head[pos + 2].toInt() and 0xFF) shl 8) or
                (head[pos + 3].toInt() and 0xFF)
            val blockStart = pos + 4
            val blockEnd = min(head.size, blockStart + length)
            if (type == 4) {
                val map = parseVorbisComment(head, blockStart, blockEnd)
                    ?: return null
                return tagsFromMap(map)
            }
            if (isLast || blockStart + length > head.size) break
            pos = blockStart + length
        }
        return null
    }

    private fun parseOgg(head: ByteArray): ReplayGainTags? {
        // Reassemble packets from pages inside the bounded head.
        val packets = mutableListOf<ByteArray>()
        var current = java.io.ByteArrayOutputStream()
        var pos = 0
        while (pos + 27 <= head.size) {
            if (!head.regionMatchesAscii(pos, "OggS")) break
            val segmentCount = head[pos + 26].toInt() and 0xFF
            val tableStart = pos + 27
            if (tableStart + segmentCount > head.size) break
            var dataPos = tableStart + segmentCount
            var complete = true
            for (i in 0 until segmentCount) {
                val segmentLength = head[tableStart + i].toInt() and 0xFF
                if (dataPos + segmentLength > head.size) {
                    complete = false
                    break
                }
                current.write(head, dataPos, segmentLength)
                dataPos += segmentLength
                if (segmentLength < 255) {
                    packets += current.toByteArray()
                    current = java.io.ByteArrayOutputStream()
                }
            }
            if (!complete) break
            pos = dataPos
            if (packets.size > 8) break
        }
        for (packet in packets) {
            val commentStart = when {
                packet.startsWithAscii("\u0003vorbis") -> 7
                packet.startsWithAscii("OpusTags") -> 8
                else -> continue
            }
            val map = parseVorbisComment(packet, commentStart, packet.size)
                ?: continue
            return tagsFromMap(map)
        }
        return null
    }

    private fun ByteArray.regionMatchesAscii(offset: Int, s: String): Boolean {
        if (offset + s.length > size) return false
        return s.indices.all { this[offset + it] == s[it].code.toByte() }
    }
}

// ---------------------------------------------------------------------------
// 5c. Measured loudness from decoded PCM (approximation)
// ---------------------------------------------------------------------------

data class MeasuredLoudness(
    /** RMS-based integrated loudness approximation, LUFS-like. */
    val integratedLufs: Double,
    /** Sample peak with parabolic inter-sample estimate, linear. */
    val truePeak: Double,
    val analyzedMs: Long
)

/**
 * Streaming loudness accumulator over interleaved float PCM in [-1, 1].
 * Simplified BS.1770-style gating over 400 ms blocks WITHOUT K-weighting:
 * an honest RMS-based approximation, labelled as such in the UI. Memory
 * is bounded by the block count (duration cap enforced by the caller).
 */
class PcmLoudnessAccumulator(
    private val sampleRate: Int,
    private val channels: Int
) {
    private val blockFrames = max(1, sampleRate * 400 / 1000)
    private var blockSumSquares = DoubleArray(max(1, channels))
    private var blockFrameCount = 0
    private val blockEnergies = mutableListOf<Double>()
    private var totalFrames = 0L
    private var peak = 0.0
    private val previousSamples = DoubleArray(max(1, channels)) { Double.NaN }
    private val previousPrevious = DoubleArray(max(1, channels)) { Double.NaN }

    fun addInterleaved(samples: FloatArray, count: Int = samples.size) {
        val ch = max(1, channels)
        var i = 0
        while (i + ch <= count) {
            for (c in 0 until ch) {
                val sample = samples[i + c].toDouble().coerceIn(-1.5, 1.5)
                blockSumSquares[c] += sample * sample
                updatePeak(c, sample)
            }
            i += ch
            blockFrameCount++
            totalFrames++
            if (blockFrameCount >= blockFrames) flushBlock()
        }
    }

    fun addInterleavedShorts(samples: ShortArray, count: Int = samples.size) {
        val floats = FloatArray(count) { samples[it] / 32768f }
        addInterleaved(floats, count)
    }

    private fun updatePeak(channel: Int, sample: Double) {
        val magnitude = abs(sample)
        if (magnitude > peak) peak = magnitude
        // Parabolic inter-sample peak estimate from three consecutive
        // samples: vertex of the fitted parabola, when it is a peak.
        val prev = previousSamples[channel]
        val prevPrev = previousPrevious[channel]
        if (!prev.isNaN() && !prevPrev.isNaN()) {
            val denom = prevPrev - 2 * prev + sample
            if (denom != 0.0) {
                val delta = 0.5 * (prevPrev - sample) / denom
                if (delta in -1.0..1.0) {
                    val vertex = prev - 0.25 * (prevPrev - sample) * delta
                    if (abs(vertex) > peak) peak = abs(vertex)
                }
            }
        }
        previousPrevious[channel] = prev
        previousSamples[channel] = sample
    }

    private fun flushBlock() {
        if (blockFrameCount == 0) return
        // Sum of per-channel mean squares (BS.1770 channel summation).
        val energy = blockSumSquares.sumOf { it / blockFrameCount }
        blockEnergies += energy
        blockSumSquares = DoubleArray(max(1, channels))
        blockFrameCount = 0
    }

    fun finish(): MeasuredLoudness? {
        flushBlock()
        if (totalFrames == 0L || blockEnergies.isEmpty()) return null
        fun loudnessOf(energies: List<Double>): Double? {
            if (energies.isEmpty()) return null
            val mean = energies.average()
            if (mean <= 0.0) return null
            return -0.691 + 10.0 * log10(mean)
        }
        // Absolute gate at -70 LUFS, then relative gate 10 LU below the
        // ungated (absolute-gated) result, as in BS.1770 integrated.
        val absoluteGated = blockEnergies.filter { energy ->
            energy > 0 && -0.691 + 10.0 * log10(energy) > -70.0
        }
        val ungated = loudnessOf(absoluteGated) ?: return null
        val relativeGated = absoluteGated.filter { energy ->
            -0.691 + 10.0 * log10(energy) > ungated - 10.0
        }
        val integrated = loudnessOf(relativeGated) ?: ungated
        return MeasuredLoudness(
            integratedLufs = integrated,
            truePeak = peak,
            analyzedMs = if (sampleRate > 0) totalFrames * 1000 / sampleRate else 0
        )
    }
}

/** RMS level helper (dBFS) used by tests and diagnostics. */
fun rmsDbfs(samples: FloatArray): Double {
    if (samples.isEmpty()) return Double.NEGATIVE_INFINITY
    val meanSquare = samples.sumOf { (it * it).toDouble() } / samples.size
    return if (meanSquare <= 0) Double.NEGATIVE_INFINITY
    else 20.0 * log10(sqrt(meanSquare))
}
