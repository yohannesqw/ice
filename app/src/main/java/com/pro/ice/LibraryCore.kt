package com.pro.ice

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder

/**
 * Pure logic for v2.13 library features: smart playlists, M3U/M3U8/PLS
 * playlist import/export matching, and library-health classification.
 * No Android dependencies; unit-tested on the bare JVM classpath.
 */

// ---------------------------------------------------------------------------
// Smart playlists
// ---------------------------------------------------------------------------

enum class SmartField(val label: String, val numeric: Boolean, val boolean: Boolean = false) {
    TITLE("Title", false),
    ARTIST("Artist", false),
    ALBUM("Album", false),
    GENRE("Genre", false),
    FOLDER("Folder", false),
    YEAR("Year", true),
    DURATION_SEC("Duration (sec)", true),
    PLAY_COUNT("Play count", true),
    PLAYS_THIS_MONTH("Plays this month", true),
    DATE_ADDED_DAYS_AGO("Added days ago", true),
    LAST_PLAYED_DAYS_AGO("Last played days ago", true),
    FAVORITE("Favorite", false, true),
    HAS_ARTWORK("Has artwork", false, true),
    HAS_LYRICS("Has lyrics", false, true)
}

enum class SmartOperator(val label: String) {
    CONTAINS("contains"),
    NOT_CONTAINS("does not contain"),
    EQUALS("is"),
    NOT_EQUALS("is not"),
    GREATER("greater than"),
    GREATER_EQUAL("at least"),
    LESS("less than"),
    LESS_EQUAL("at most"),
    IS_TRUE("is yes"),
    IS_FALSE("is no")
}

fun operatorsFor(field: SmartField): List<SmartOperator> = when {
    field.boolean -> listOf(SmartOperator.IS_TRUE, SmartOperator.IS_FALSE)
    field.numeric -> listOf(
        SmartOperator.EQUALS, SmartOperator.NOT_EQUALS, SmartOperator.GREATER,
        SmartOperator.GREATER_EQUAL, SmartOperator.LESS, SmartOperator.LESS_EQUAL
    )
    else -> listOf(
        SmartOperator.CONTAINS, SmartOperator.NOT_CONTAINS,
        SmartOperator.EQUALS, SmartOperator.NOT_EQUALS
    )
}

data class SmartRule(
    val field: SmartField,
    val operator: SmartOperator,
    val value: String = ""
) {
    fun describe(): String = when (operator) {
        SmartOperator.IS_TRUE, SmartOperator.IS_FALSE ->
            "${field.label} ${operator.label}"
        else -> "${field.label} ${operator.label} $value"
    }
}

enum class SmartSort(val label: String) {
    TITLE("Title"),
    RECENTLY_ADDED("Recently added"),
    MOST_PLAYED("Most played"),
    RECENTLY_PLAYED("Recently played"),
    TOP_THIS_MONTH("Top this month"),
    LONGEST("Longest"),
    SHORTEST("Shortest"),
    YEAR_NEWEST("Newest year")
}

data class SmartPlaylistDef(
    val id: String,
    val name: String,
    val rules: List<SmartRule> = emptyList(),
    val sort: SmartSort = SmartSort.TITLE,
    val limit: Int = 0,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    /** Non-blank for built-in presets; presets are never persisted as custom. */
    val presetId: String = ""
) {
    val isPreset: Boolean get() = presetId.isNotBlank()
}

/** Everything a smart rule can look at for one library track. */
data class TrackFacts(
    val songId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val genre: String = "",
    val folder: String = "",
    val year: Int = 0,
    val durationMs: Long = 0,
    /** MediaStore DATE_ADDED, seconds since epoch. */
    val dateAddedSec: Long = 0,
    val playCount: Int = 0,
    val playsThisMonth: Int = 0,
    val lastPlayedMs: Long = 0,
    val favorite: Boolean = false,
    val hasArtwork: Boolean = false,
    val hasLyrics: Boolean = false
)

object SmartPlaylists {

    fun presets(): List<SmartPlaylistDef> = listOf(
        SmartPlaylistDef(
            id = "preset:recently-added", presetId = "recently-added",
            name = "Recently Added",
            rules = listOf(SmartRule(SmartField.DATE_ADDED_DAYS_AGO, SmartOperator.LESS_EQUAL, "30")),
            sort = SmartSort.RECENTLY_ADDED, limit = 100
        ),
        SmartPlaylistDef(
            id = "preset:most-played", presetId = "most-played",
            name = "Most Played",
            rules = listOf(SmartRule(SmartField.PLAY_COUNT, SmartOperator.GREATER, "0")),
            sort = SmartSort.MOST_PLAYED, limit = 100
        ),
        SmartPlaylistDef(
            id = "preset:never-played", presetId = "never-played",
            name = "Never Played",
            rules = listOf(SmartRule(SmartField.PLAY_COUNT, SmartOperator.EQUALS, "0")),
            sort = SmartSort.TITLE, limit = 200
        ),
        SmartPlaylistDef(
            id = "preset:favorites", presetId = "favorites",
            name = "Favorites",
            rules = listOf(SmartRule(SmartField.FAVORITE, SmartOperator.IS_TRUE)),
            sort = SmartSort.TITLE
        ),
        SmartPlaylistDef(
            id = "preset:missing-artwork", presetId = "missing-artwork",
            name = "Missing Artwork",
            rules = listOf(SmartRule(SmartField.HAS_ARTWORK, SmartOperator.IS_FALSE)),
            sort = SmartSort.TITLE, limit = 200
        ),
        SmartPlaylistDef(
            id = "preset:missing-lyrics", presetId = "missing-lyrics",
            name = "Missing Lyrics",
            rules = listOf(SmartRule(SmartField.HAS_LYRICS, SmartOperator.IS_FALSE)),
            sort = SmartSort.TITLE, limit = 200
        ),
        SmartPlaylistDef(
            id = "preset:recently-played", presetId = "recently-played",
            name = "Recently Played",
            rules = listOf(SmartRule(SmartField.LAST_PLAYED_DAYS_AGO, SmartOperator.LESS_EQUAL, "30")),
            sort = SmartSort.RECENTLY_PLAYED, limit = 100
        ),
        SmartPlaylistDef(
            id = "preset:top-this-month", presetId = "top-this-month",
            name = "Top This Month",
            rules = listOf(SmartRule(SmartField.PLAYS_THIS_MONTH, SmartOperator.GREATER, "0")),
            sort = SmartSort.TOP_THIS_MONTH, limit = 50
        )
    )

    private fun daysAgo(timestampMs: Long, nowMs: Long): Double? {
        if (timestampMs <= 0) return null
        return (nowMs - timestampMs).coerceAtLeast(0L) / 86_400_000.0
    }

    private fun numericValue(field: SmartField, facts: TrackFacts, nowMs: Long): Double? =
        when (field) {
            SmartField.YEAR -> facts.year.toDouble()
            SmartField.DURATION_SEC -> facts.durationMs / 1000.0
            SmartField.PLAY_COUNT -> facts.playCount.toDouble()
            SmartField.PLAYS_THIS_MONTH -> facts.playsThisMonth.toDouble()
            SmartField.DATE_ADDED_DAYS_AGO -> daysAgo(facts.dateAddedSec * 1000L, nowMs)
            SmartField.LAST_PLAYED_DAYS_AGO -> daysAgo(facts.lastPlayedMs, nowMs)
            else -> null
        }

    private fun textValue(field: SmartField, facts: TrackFacts): String = when (field) {
        SmartField.TITLE -> facts.title
        SmartField.ARTIST -> facts.artist
        SmartField.ALBUM -> facts.album
        SmartField.GENRE -> facts.genre
        SmartField.FOLDER -> facts.folder
        else -> ""
    }

    private fun booleanValue(field: SmartField, facts: TrackFacts): Boolean = when (field) {
        SmartField.FAVORITE -> facts.favorite
        SmartField.HAS_ARTWORK -> facts.hasArtwork
        SmartField.HAS_LYRICS -> facts.hasLyrics
        else -> false
    }

    fun matches(rule: SmartRule, facts: TrackFacts, nowMs: Long): Boolean {
        if (rule.field.boolean) {
            val actual = booleanValue(rule.field, facts)
            return when (rule.operator) {
                SmartOperator.IS_TRUE -> actual
                SmartOperator.IS_FALSE -> !actual
                else -> false
            }
        }
        if (rule.field.numeric) {
            val actual = numericValue(rule.field, facts, nowMs) ?: return false
            val expected = rule.value.trim().toDoubleOrNull() ?: return false
            return when (rule.operator) {
                SmartOperator.EQUALS -> actual == expected
                SmartOperator.NOT_EQUALS -> actual != expected
                SmartOperator.GREATER -> actual > expected
                SmartOperator.GREATER_EQUAL -> actual >= expected
                SmartOperator.LESS -> actual < expected
                SmartOperator.LESS_EQUAL -> actual <= expected
                else -> false
            }
        }
        val actual = ArtworkMatching.normalize(textValue(rule.field, facts))
        val expected = ArtworkMatching.normalize(rule.value)
        if (expected.isEmpty()) return false
        return when (rule.operator) {
            SmartOperator.CONTAINS -> actual.contains(expected)
            SmartOperator.NOT_CONTAINS -> !actual.contains(expected)
            SmartOperator.EQUALS -> actual == expected
            SmartOperator.NOT_EQUALS -> actual != expected
            else -> false
        }
    }

    /** AND of all rules, then sort, then limit. A rule-less def matches all. */
    fun evaluate(
        def: SmartPlaylistDef,
        facts: List<TrackFacts>,
        nowMs: Long
    ): List<TrackFacts> {
        val filtered = facts.filter { track ->
            def.rules.all { matches(it, track, nowMs) }
        }
        val sorted = when (def.sort) {
            SmartSort.TITLE -> filtered.sortedWith(
                compareBy<TrackFacts> { it.title.lowercase() }
                    .thenBy { it.artist.lowercase() }
            )
            SmartSort.RECENTLY_ADDED -> filtered.sortedByDescending { it.dateAddedSec }
            SmartSort.MOST_PLAYED -> filtered.sortedWith(
                compareByDescending<TrackFacts> { it.playCount }
                    .thenBy { it.title.lowercase() }
            )
            SmartSort.RECENTLY_PLAYED -> filtered.sortedByDescending { it.lastPlayedMs }
            SmartSort.TOP_THIS_MONTH -> filtered.sortedWith(
                compareByDescending<TrackFacts> { it.playsThisMonth }
                    .thenByDescending { it.playCount }
                    .thenBy { it.title.lowercase() }
            )
            SmartSort.LONGEST -> filtered.sortedByDescending { it.durationMs }
            SmartSort.SHORTEST -> filtered.sortedBy { it.durationMs }
            SmartSort.YEAR_NEWEST -> filtered.sortedByDescending { it.year }
        }
        return if (def.limit > 0) sorted.take(def.limit) else sorted
    }

    // -- JSON persistence (prefs + permanent manifest) ----------------------

    fun defToJson(def: SmartPlaylistDef): JSONObject {
        val o = JSONObject()
        o.put("id", def.id); o.put("name", def.name)
        o.put("sort", def.sort.name); o.put("limit", def.limit)
        o.put("createdAt", def.createdAt); o.put("updatedAt", def.updatedAt)
        val rules = JSONArray()
        for (rule in def.rules) {
            val r = JSONObject()
            r.put("field", rule.field.name)
            r.put("operator", rule.operator.name)
            r.put("value", rule.value)
            rules.put(r)
        }
        o.put("rules", rules)
        return o
    }

    fun defFromJson(o: JSONObject): SmartPlaylistDef? {
        val id = o.optString("id")
        val name = o.optString("name")
        if (id.isBlank() || name.isBlank()) return null
        val rules = ArrayList<SmartRule>()
        val array = o.optJSONArray("rules") ?: JSONArray()
        for (i in 0 until array.length()) {
            val r = array.optJSONObject(i) ?: continue
            val field = SmartField.entries.firstOrNull { it.name == r.optString("field") }
                ?: continue
            val operator = SmartOperator.entries
                .firstOrNull { it.name == r.optString("operator") } ?: continue
            rules += SmartRule(field, operator, r.optString("value"))
        }
        return SmartPlaylistDef(
            id = id, name = name, rules = rules,
            sort = SmartSort.entries.firstOrNull { it.name == o.optString("sort") }
                ?: SmartSort.TITLE,
            limit = o.optInt("limit").coerceAtLeast(0),
            createdAt = o.optLong("createdAt"),
            updatedAt = o.optLong("updatedAt")
        )
    }

    fun encodeDefs(defs: List<SmartPlaylistDef>): String {
        val array = JSONArray()
        defs.filter { !it.isPreset }.forEach { array.put(defToJson(it)) }
        return array.toString()
    }

    fun decodeDefs(text: String?): List<SmartPlaylistDef> {
        if (text.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(text)
            (0 until array.length()).mapNotNull { defFromJson(array.optJSONObject(it) ?: JSONObject()) }
        } catch (_: Exception) {
            emptyList()
        }
    }
}

// ---------------------------------------------------------------------------
// Playlist file import / export (M3U, M3U8, PLS)
// ---------------------------------------------------------------------------

data class PlaylistFileEntry(
    val path: String,
    val title: String = "",
    val artist: String = "",
    val durationSec: Long = -1
) {
    fun displayName(): String = when {
        artist.isNotBlank() && title.isNotBlank() -> "$artist - $title"
        title.isNotBlank() -> title
        else -> path.substringAfterLast('/').substringAfterLast('\\')
    }
}

data class ParsedPlaylistFile(
    val name: String,
    val entries: List<PlaylistFileEntry>,
    val format: String // m3u | pls
)

/** One library track as the playlist matcher sees it. */
data class LibraryTrackInfo(
    val songId: Long,
    val path: String?,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long
) {
    val stableKey: String
        get() = PermanentCore.stableKey(title, artist, album, durationMs)
}

data class PlaylistMatchResult(
    /** Matched library song ids, playlist order, duplicates removed. */
    val matchedSongIds: List<Long>,
    val unmatched: List<PlaylistFileEntry>,
    val duplicatesSkipped: Int
)

object PlaylistIO {

    fun parse(text: String, fallbackName: String): ParsedPlaylistFile {
        val trimmed = text.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        return if (trimmed.startsWith("[playlist]", ignoreCase = true) ||
            Regex("(?im)^\\s*File\\d+\\s*=").containsMatchIn(text)
        ) {
            parsePls(text, fallbackName)
        } else {
            parseM3u(text, fallbackName)
        }
    }

    fun parseM3u(text: String, fallbackName: String): ParsedPlaylistFile {
        var name = fallbackName
        val entries = ArrayList<PlaylistFileEntry>()
        var pendingTitle = ""
        var pendingArtist = ""
        var pendingDuration = -1L
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim().trimStart('\uFEFF')
            if (line.isEmpty()) continue
            when {
                line.startsWith("#PLAYLIST:", ignoreCase = true) -> {
                    val value = line.substringAfter(':').trim()
                    if (value.isNotBlank()) name = value
                }
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    val rest = line.substringAfter(':')
                    val comma = rest.indexOf(',')
                    val durationText = if (comma >= 0) rest.substring(0, comma) else rest
                    pendingDuration = durationText.trim()
                        .substringBefore(' ').toDoubleOrNull()?.toLong() ?: -1L
                    val label = if (comma >= 0) rest.substring(comma + 1).trim() else ""
                    val dash = label.indexOf(" - ")
                    if (dash > 0) {
                        pendingArtist = label.substring(0, dash).trim()
                        pendingTitle = label.substring(dash + 3).trim()
                    } else {
                        pendingArtist = ""
                        pendingTitle = label
                    }
                }
                line.startsWith("#") -> Unit // other directives are ignored
                else -> {
                    entries += PlaylistFileEntry(
                        path = line,
                        title = pendingTitle,
                        artist = pendingArtist,
                        durationSec = pendingDuration
                    )
                    pendingTitle = ""; pendingArtist = ""; pendingDuration = -1L
                }
            }
        }
        return ParsedPlaylistFile(name.ifBlank { "Imported playlist" }, entries, "m3u")
    }

    fun parsePls(text: String, fallbackName: String): ParsedPlaylistFile {
        val files = HashMap<Int, String>()
        val titles = HashMap<Int, String>()
        val lengths = HashMap<Int, Long>()
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            val key = line.substring(0, eq).trim().lowercase()
            val value = line.substring(eq + 1).trim()
            val match = Regex("(file|title|length)(\\d+)").matchEntire(key) ?: continue
            val index = match.groupValues[2].toIntOrNull() ?: continue
            when (match.groupValues[1]) {
                "file" -> files[index] = value
                "title" -> titles[index] = value
                "length" -> lengths[index] = value.toLongOrNull() ?: -1L
            }
        }
        val entries = files.keys.sorted().map { index ->
            val label = titles[index].orEmpty()
            val dash = label.indexOf(" - ")
            PlaylistFileEntry(
                path = files.getValue(index),
                title = if (dash > 0) label.substring(dash + 3).trim() else label,
                artist = if (dash > 0) label.substring(0, dash).trim() else "",
                durationSec = lengths[index] ?: -1L
            )
        }
        return ParsedPlaylistFile(
            fallbackName.ifBlank { "Imported playlist" }, entries, "pls"
        )
    }

    data class ExportTrack(
        val path: String?,
        val title: String,
        val artist: String,
        val durationMs: Long
    )

    fun writeM3u(name: String, tracks: List<ExportTrack>): String {
        val out = StringBuilder()
        out.append("#EXTM3U\n")
        out.append("#PLAYLIST:").append(name.replace('\n', ' ')).append('\n')
        for (track in tracks) {
            val seconds = if (track.durationMs > 0) track.durationMs / 1000 else -1
            val label = listOf(track.artist, track.title)
                .filter { it.isNotBlank() }.joinToString(" - ")
                .replace('\n', ' ')
            out.append("#EXTINF:").append(seconds).append(',').append(label).append('\n')
            // Prefer the real file path so other players can resolve it;
            // fall back to the file-name-like label when no path is known.
            out.append(track.path?.takeIf { it.isNotBlank() } ?: "$label.mp3").append('\n')
        }
        return out.toString()
    }

    /** Normalize a playlist/library path for comparison across devices. */
    fun normalizePath(raw: String): String {
        var path = raw.trim().trim('"')
        if (path.startsWith("file://", ignoreCase = true)) {
            path = path.removePrefix("file://").removePrefix("FILE://")
            // file:///storage/... -> /storage/... ; file://host/path -> /path
            if (!path.startsWith("/")) {
                val slash = path.indexOf('/')
                path = if (slash >= 0) path.substring(slash) else path
            }
        }
        path = try {
            URLDecoder.decode(path.replace("+", "%2B"), "UTF-8")
        } catch (_: Exception) {
            path
        }
        path = path.replace('\\', '/')
        // Collapse ./ and ../ segments lexically.
        val absolute = path.startsWith("/")
        val parts = ArrayList<String>()
        for (part in path.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts += part
            }
        }
        return (if (absolute) "/" else "") + parts.joinToString("/")
    }

    private fun fileNameOf(path: String): String =
        normalizePath(path).substringAfterLast('/').lowercase()

    private fun titleFromFileName(path: String): String {
        val name = fileNameOf(path).substringBeforeLast('.')
        // Drop leading track numbers: "01 - Song", "01. Song", "01_Song".
        return name.replace(Regex("^\\d{1,3}[\\s._-]+"), "").trim()
    }

    /**
     * Match playlist entries to the library: exact/suffix path first, then
     * stable metadata (normalized artist + title, duration-tolerant), then a
     * unique title. Unmatched entries are reported, never silently dropped.
     */
    fun matchEntries(
        entries: List<PlaylistFileEntry>,
        library: List<LibraryTrackInfo>
    ): PlaylistMatchResult {
        val byPath = HashMap<String, LibraryTrackInfo>()
        val byFileName = HashMap<String, MutableList<LibraryTrackInfo>>()
        val byArtistTitle = HashMap<String, MutableList<LibraryTrackInfo>>()
        val byTitle = HashMap<String, MutableList<LibraryTrackInfo>>()
        for (track in library) {
            track.path?.takeIf { it.isNotBlank() }?.let { path ->
                byPath[normalizePath(path).lowercase()] = track
                byFileName.getOrPut(fileNameOf(path)) { ArrayList() } += track
            }
            val titleKey = ArtworkMatching.normalize(track.title)
            if (titleKey.isNotEmpty()) {
                byTitle.getOrPut(titleKey) { ArrayList() } += track
                val artistKey = ArtworkMatching.normalize(track.artist)
                if (artistKey.isNotEmpty()) {
                    byArtistTitle.getOrPut("$artistKey|$titleKey") { ArrayList() } += track
                }
            }
        }

        fun durationOk(entry: PlaylistFileEntry, track: LibraryTrackInfo): Boolean =
            entry.durationSec <= 0 || track.durationMs <= 0 ||
                kotlin.math.abs(entry.durationSec * 1000 - track.durationMs) <= 4000L

        fun pick(candidates: List<LibraryTrackInfo>?, entry: PlaylistFileEntry):
            LibraryTrackInfo? {
            if (candidates.isNullOrEmpty()) return null
            if (candidates.size == 1) return candidates[0]
            val durationMatches = candidates.filter { durationOk(entry, it) }
            return if (durationMatches.size == 1) durationMatches[0] else null
        }

        val matched = ArrayList<Long>()
        val seen = HashSet<Long>()
        val unmatched = ArrayList<PlaylistFileEntry>()
        var duplicates = 0
        for (entry in entries) {
            val normalized = normalizePath(entry.path)
            var track: LibraryTrackInfo? = byPath[normalized.lowercase()]
            if (track == null) {
                // Relative path / moved folder: suffix match on path tail.
                val tail = normalized.lowercase().trimStart('/')
                if (tail.contains('/')) {
                    val suffixMatches = library.filter { candidate ->
                        val candidatePath = candidate.path?.let {
                            normalizePath(it).lowercase()
                        } ?: return@filter false
                        candidatePath == tail || candidatePath.endsWith("/$tail")
                    }
                    track = pick(suffixMatches, entry)
                }
            }
            if (track == null) {
                track = pick(byFileName[fileNameOf(entry.path)], entry)
            }
            if (track == null && entry.title.isNotBlank()) {
                val titleKey = ArtworkMatching.normalize(entry.title)
                val artistKey = ArtworkMatching.normalize(entry.artist)
                if (artistKey.isNotEmpty()) {
                    val candidates = byArtistTitle["$artistKey|$titleKey"]
                        ?.filter { durationOk(entry, it) }
                    track = pick(candidates, entry)
                }
                if (track == null) {
                    val candidates = byTitle[titleKey]?.filter { durationOk(entry, it) }
                    track = pick(candidates, entry)
                }
            }
            if (track == null) {
                // Last resort: title embedded in the file name.
                val fileTitle = ArtworkMatching.normalize(titleFromFileName(entry.path))
                if (fileTitle.isNotEmpty()) {
                    val candidates = byTitle[fileTitle]?.filter { durationOk(entry, it) }
                    track = pick(candidates, entry)
                }
            }
            when {
                track == null -> unmatched += entry
                !seen.add(track.songId) -> duplicates++
                else -> matched += track.songId
            }
        }
        return PlaylistMatchResult(matched, unmatched, duplicates)
    }
}

// ---------------------------------------------------------------------------
// Library health
// ---------------------------------------------------------------------------

enum class HealthIssueKind(val label: String) {
    MISSING_FILE("Missing / unreadable file"),
    CORRUPT_FILE("Corrupted / unplayable file"),
    BROKEN_PLAYLIST_ENTRY("Broken playlist entry"),
    ORPHAN_METADATA("Orphan preserved metadata"),
    ORPHAN_FILE("Orphan preserved file")
}

data class HealthIssue(
    val kind: HealthIssueKind,
    val title: String,
    val detail: String,
    val songId: Long = 0,
    val playlistId: Long = 0,
    val playlistName: String = "",
    val stableKey: String = "",
    val fileName: String = "",
    /** Library song this orphan/broken entry can be rematched to, 0 = none. */
    val rematchSongId: Long = 0,
    val rematchTitle: String = ""
)

data class TrackProbeInput(
    val songId: Long,
    val title: String,
    val artist: String,
    val readable: Boolean,
    /** Null when the probe was not run (bounded scan). */
    val probeOk: Boolean?,
    val probeError: String = ""
)

data class PlaylistEntryInput(
    val playlistId: Long,
    val playlistName: String,
    val songId: Long,
    val existsInLibrary: Boolean,
    /** Preserved metadata for the missing track, when known. */
    val preservedTitle: String = "",
    val preservedArtist: String = "",
    val preservedAlbum: String = "",
    val preservedDurationMs: Long = 0
)

data class OrphanMetadataInput(
    val stableKey: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val artworkFile: String = "",
    val lyricsFiles: List<String> = emptyList(),
    val matchedSongId: Long = 0
)

object LibraryHealth {

    /**
     * Best rematch for preserved metadata among current library tracks:
     * stable key first, then strong title+artist with near-equal duration.
     */
    fun rematch(
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
        library: List<LibraryTrackInfo>
    ): LibraryTrackInfo? {
        if (title.isBlank()) return null
        val key = PermanentCore.stableKey(title, artist, album, durationMs)
        library.firstOrNull { it.stableKey == key }?.let { return it }
        var best: LibraryTrackInfo? = null
        var bestScore = 0f
        for (track in library) {
            val titleScore = ArtworkMatching.similarity(title, track.title)
            val artistScore = ArtworkMatching.similarity(artist, track.artist)
            if (titleScore < 0.85f || artistScore < 0.7f) continue
            val durationOk = durationMs <= 0 || track.durationMs <= 0 ||
                kotlin.math.abs(durationMs - track.durationMs) <= 3000L
            if (!durationOk) continue
            val score = 0.6f * titleScore + 0.4f * artistScore
            if (score > bestScore) { bestScore = score; best = track }
        }
        return best
    }

    fun classify(
        probes: List<TrackProbeInput>,
        playlistEntries: List<PlaylistEntryInput>,
        metadata: List<OrphanMetadataInput>,
        referencedFiles: Set<String>,
        permanentFiles: List<String>,
        library: List<LibraryTrackInfo>
    ): List<HealthIssue> {
        val issues = ArrayList<HealthIssue>()
        for (probe in probes) {
            when {
                !probe.readable -> issues += HealthIssue(
                    kind = HealthIssueKind.MISSING_FILE,
                    title = probe.title,
                    detail = "${probe.artist} · file cannot be opened",
                    songId = probe.songId
                )
                probe.probeOk == false -> issues += HealthIssue(
                    kind = HealthIssueKind.CORRUPT_FILE,
                    title = probe.title,
                    detail = "${probe.artist} · " +
                        probe.probeError.ifBlank { "no playable audio track" },
                    songId = probe.songId
                )
            }
        }
        for (entry in playlistEntries) {
            if (entry.existsInLibrary) continue
            val rematch = rematch(
                entry.preservedTitle, entry.preservedArtist,
                entry.preservedAlbum, entry.preservedDurationMs, library
            )
            issues += HealthIssue(
                kind = HealthIssueKind.BROKEN_PLAYLIST_ENTRY,
                title = entry.preservedTitle.ifBlank { "Unknown track" },
                detail = "In playlist \"${entry.playlistName}\"" +
                    if (entry.preservedArtist.isNotBlank()) " · ${entry.preservedArtist}" else "",
                songId = entry.songId,
                playlistId = entry.playlistId,
                playlistName = entry.playlistName,
                rematchSongId = rematch?.songId ?: 0,
                rematchTitle = rematch?.let { "${it.title} — ${it.artist}" } ?: ""
            )
        }
        for (entry in metadata) {
            if (entry.matchedSongId > 0) continue
            if (entry.artworkFile.isBlank() && entry.lyricsFiles.isEmpty()) continue
            val rematch = rematch(
                entry.title, entry.artist, entry.album, entry.durationMs, library
            )
            val parts = ArrayList<String>()
            if (entry.artworkFile.isNotBlank()) parts += "artwork"
            if (entry.lyricsFiles.isNotEmpty()) parts += "lyrics"
            issues += HealthIssue(
                kind = HealthIssueKind.ORPHAN_METADATA,
                title = entry.title.ifBlank { "Unknown track" },
                detail = "${entry.artist} · preserved ${parts.joinToString(" + ")} " +
                    "with no matching library track",
                stableKey = entry.stableKey,
                rematchSongId = rematch?.songId ?: 0,
                rematchTitle = rematch?.let { "${it.title} — ${it.artist}" } ?: ""
            )
        }
        for (file in permanentFiles) {
            val name = file.substringAfterLast('/')
            if (name.isBlank() || name in referencedFiles) continue
            issues += HealthIssue(
                kind = HealthIssueKind.ORPHAN_FILE,
                title = name,
                detail = "Preserved file not referenced by the manifest",
                fileName = file
            )
        }
        return issues
    }
}
