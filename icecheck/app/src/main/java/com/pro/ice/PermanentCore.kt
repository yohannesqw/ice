package com.pro.ice

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Pure logic for the Permanent Artwork / Lyrics / Metadata Preservation
 * system (v2.12). No Android dependencies: stable track identity, the
 * versioned external manifest format, artwork quality scoring and upgrade
 * decisions, provider confidence, lyrics priority and recovery matching.
 * Everything here is unit-tested on the bare JVM classpath.
 */

/** One track's preserved metadata as stored in the external manifest. */
data class ManifestEntry(
    val stableKey: String,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val albumArtist: String = "",
    val year: Int = 0,
    val durationMs: Long = 0,
    val sizeBytes: Long = 0,
    val mediaStoreId: Long = 0,
    /** File name inside the artwork folder, "" when none. */
    val artworkFile: String = "",
    val artworkHash: String = "",
    /** manual | manual-album | embedded | itunes | musicbrainz | deezer | imported */
    val artworkSource: String = "",
    val artworkWidth: Int = 0,
    val artworkHeight: Int = 0,
    val artworkManual: Boolean = false,
    val artworkVersion: Int = 0,
    /** File names inside the lyrics folder. */
    val lyricsSyncedFile: String = "",
    val lyricsPlainFile: String = "",
    val lyricsEditedFile: String = "",
    val lyricsSource: String = "",
    val lyricsEdited: Boolean = false,
    val lyricsOffsetMs: Long = 0,
    val lyricsLanguage: String = "",
    val lyricsRetrievedAt: Long = 0,
    val updatedAt: Long = 0,
    val lastVerifiedAt: Long = 0,
    val lastArtworkCheckAt: Long = 0,
    // ---- v2.13 tag editor + lyrics translation ----
    val genre: String = "",
    val trackNumber: Int = 0,
    /** Target language code -> translation record file in lyrics/. */
    val translationFiles: Map<String, String> = emptyMap(),
    /** JSON of the tags as they were before ICE last rewrote the file. */
    val tagBackupJson: String = ""
)

/** A track referenced by stable identity (v2.13 library preservation). */
data class PreservedTrackRef(
    val stableKey: String,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0,
    val mediaStoreId: Long = 0,
    val path: String = "",
    val addedAt: Long = 0,
    /** Play count when this ref is a play-count record, else 0. */
    val count: Int = 0
)

data class PreservedPlaylist(
    /** Stable across reinstall: derived from creation time at first sync. */
    val id: String,
    val name: String,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val tracks: List<PreservedTrackRef> = emptyList()
)

/** One Wrapped listening segment, keyed by stable track identity. */
data class PreservedListeningEvent(
    val stableKey: String,
    val songId: Long = 0,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val genre: String = "",
    val startedAtMs: Long = 0,
    val listenedMs: Long = 0,
    val trackDurationMs: Long = 0,
    val sessionId: Long = 0,
    val playGroupId: Long = 0
) {
    fun identity(): String =
        "$startedAtMs|$stableKey|$sessionId|$playGroupId|$listenedMs"
}

data class PreservedRecognition(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val artworkUrl: String = "",
    val mode: String = "",
    val provider: String = "",
    val timestampMs: Long = 0,
    val confidence: Double = -1.0,
    val externalIdsJson: String = "",
    val linksJson: String = "",
    val localTrackId: Long = 0,
    val localStableKey: String = ""
) {
    fun identity(): String =
        "$timestampMs|${ArtworkMatching.normalize(title)}|" +
            "${ArtworkMatching.normalize(artist)}|$mode"
}

data class MetadataManifest(
    val schemaVersion: Int = PermanentCore.MANIFEST_SCHEMA,
    val appVersion: String = "",
    val updatedAt: Long = 0,
    val entries: List<ManifestEntry> = emptyList(),
    /** Global default artwork file name in the artwork folder, "" when none. */
    val globalArtworkFile: String = "",
    val globalArtworkHash: String = "",
    val globalArtworkConfig: String = "",
    // ---- v2.13 (schema 2) library preservation; absent in schema 1 ----
    val favorites: List<PreservedTrackRef> = emptyList(),
    val playlists: List<PreservedPlaylist> = emptyList(),
    val listeningEvents: List<PreservedListeningEvent> = emptyList(),
    val recognitionHistory: List<PreservedRecognition> = emptyList(),
    /** Important settings, typed-encoded ("s:"/"b:"/"i:"/"l:"/"f:" + value).
     *  Secrets (API keys) are never written here. */
    val settings: Map<String, String> = emptyMap(),
    val playCounts: List<PreservedTrackRef> = emptyList(),
    val history: List<PreservedTrackRef> = emptyList(),
    val smartPlaylists: List<SmartPlaylistDef> = emptyList()
)

object PermanentCore {
    /** Schema 2 (v2.13) adds library preservation sections. Schema 1
     *  manifests (v2.12) remain readable; missing sections default empty. */
    const val MANIFEST_SCHEMA = 2
    const val MANIFEST_NAME = "manifest.json"

    /** Confidence at/above which artwork may be applied automatically. */
    const val AUTO_APPLY_CONFIDENCE = 0.72f
    /** Confidence at/above which a candidate is worth human review. */
    const val REVIEW_CONFIDENCE = 0.45f

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

    /**
     * Stable identity that survives rename, folder moves, MediaStore id
     * changes and reinstall: normalized title|artist|album plus a coarse
     * duration bucket (5 s) so re-encodes of the same recording still match
     * while different recordings of one title usually do not.
     */
    fun stableKey(title: String, artist: String, album: String, durationMs: Long): String {
        val bucket = if (durationMs > 0) (durationMs / 5000L) else -1L
        val basis = listOf(
            ArtworkMatching.normalize(title),
            ArtworkMatching.normalize(artist),
            ArtworkMatching.normalize(album),
            bucket.toString()
        ).joinToString("|")
        return sha256Hex(basis).take(32)
    }

    fun albumKey(artist: String, album: String): String =
        sha256Hex("album|${ArtworkMatching.normalize(artist)}|${ArtworkMatching.normalize(album)}")
            .take(32)

    /** Artwork file name is content-addressed: identical covers dedupe. */
    fun artworkFileName(hash: String, extension: String): String {
        val ext = extension.lowercase().removePrefix(".")
            .takeIf { it in setOf("jpg", "jpeg", "png", "webp") } ?: "jpg"
        return "art_${hash.take(32)}.$ext"
    }

    fun translationFileName(stableKey: String, language: String): String =
        "lyr_${stableKey}_tr_${language.lowercase()}.json"

    fun lyricsFileName(stableKey: String, kind: String): String = when (kind) {
        "edited" -> "lyr_${stableKey}_edited.lrc"
        "plain" -> "lyr_${stableKey}.txt"
        else -> "lyr_${stableKey}.lrc"
    }

    // ------------------------------------------------------------------
    // Manifest serialization (versioned, tolerant parsing)
    // ------------------------------------------------------------------

    /** Canonical integrity hash over entries (JSON key order is unstable). */
    fun entriesHash(entries: List<ManifestEntry>): String =
        entriesHashInternal(entries, includeV213Fields = true)

    /**
     * Hash as computed before the v2.13 entry fields existed. Manifests
     * written by v2.12/early v2.13 carry this hash; the parser accepts
     * either so an upgrade never rejects (and rebuilds over) a valid
     * permanent manifest.
     */
    internal fun entriesHashLegacy(entries: List<ManifestEntry>): String =
        entriesHashInternal(entries, includeV213Fields = false)

    private fun entriesHashInternal(
        entries: List<ManifestEntry>,
        includeV213Fields: Boolean
    ): String {
        val canonical = entries.sortedBy { it.stableKey }.joinToString("\n") { e ->
            val base = listOf(
                e.stableKey, e.title, e.artist, e.album, e.albumArtist,
                e.year.toString(), e.durationMs.toString(), e.sizeBytes.toString(),
                e.mediaStoreId.toString(), e.artworkFile, e.artworkHash,
                e.artworkSource, e.artworkWidth.toString(), e.artworkHeight.toString(),
                e.artworkManual.toString(), e.artworkVersion.toString(),
                e.lyricsSyncedFile, e.lyricsPlainFile, e.lyricsEditedFile,
                e.lyricsSource, e.lyricsEdited.toString(), e.lyricsOffsetMs.toString(),
                e.lyricsLanguage, e.lyricsRetrievedAt.toString(), e.updatedAt.toString(),
                e.lastVerifiedAt.toString(), e.lastArtworkCheckAt.toString()
            )
            val all = if (includeV213Fields) {
                base + listOf(
                    e.genre, e.trackNumber.toString(),
                    e.translationFiles.toSortedMap().entries
                        .joinToString(",") { "${it.key}=${it.value}" },
                    e.tagBackupJson
                )
            } else base
            all.joinToString("|")
        }
        return sha256Hex(canonical)
    }

    fun manifestToJson(manifest: MetadataManifest): String {
        val root = JSONObject()
        root.put("schemaVersion", manifest.schemaVersion)
        root.put("app", "ICE")
        root.put("appVersion", manifest.appVersion)
        root.put("updatedAt", manifest.updatedAt)
        root.put("globalArtworkFile", manifest.globalArtworkFile)
        root.put("globalArtworkHash", manifest.globalArtworkHash)
        root.put("globalArtworkConfig", manifest.globalArtworkConfig)
        val array = JSONArray()
        for (e in manifest.entries) {
            val o = JSONObject()
            o.put("stableKey", e.stableKey)
            o.put("title", e.title); o.put("artist", e.artist)
            o.put("album", e.album); o.put("albumArtist", e.albumArtist)
            o.put("year", e.year); o.put("durationMs", e.durationMs)
            o.put("sizeBytes", e.sizeBytes); o.put("mediaStoreId", e.mediaStoreId)
            o.put("artworkFile", e.artworkFile); o.put("artworkHash", e.artworkHash)
            o.put("artworkSource", e.artworkSource)
            o.put("artworkWidth", e.artworkWidth); o.put("artworkHeight", e.artworkHeight)
            o.put("artworkManual", e.artworkManual); o.put("artworkVersion", e.artworkVersion)
            o.put("lyricsSyncedFile", e.lyricsSyncedFile)
            o.put("lyricsPlainFile", e.lyricsPlainFile)
            o.put("lyricsEditedFile", e.lyricsEditedFile)
            o.put("lyricsSource", e.lyricsSource); o.put("lyricsEdited", e.lyricsEdited)
            o.put("lyricsOffsetMs", e.lyricsOffsetMs)
            o.put("lyricsLanguage", e.lyricsLanguage)
            o.put("lyricsRetrievedAt", e.lyricsRetrievedAt)
            o.put("updatedAt", e.updatedAt); o.put("lastVerifiedAt", e.lastVerifiedAt)
            o.put("lastArtworkCheckAt", e.lastArtworkCheckAt)
            o.put("genre", e.genre); o.put("trackNumber", e.trackNumber)
            o.put("translationFiles", JSONObject().also { t ->
                for ((lang, file) in e.translationFiles) t.put(lang, file)
            })
            o.put("tagBackupJson", e.tagBackupJson)
            array.put(o)
        }
        root.put("entries", array)
        // Integrity: hash of the canonical entries payload, verified on read.
        root.put("entriesHash", entriesHash(manifest.entries))
        // ---- Schema 2 library sections ----
        root.put("favorites", JSONArray().also { a ->
            manifest.favorites.forEach { a.put(refToJson(it)) }
        })
        root.put("playlists", JSONArray().also { a ->
            for (playlist in manifest.playlists) {
                val o = JSONObject()
                o.put("id", playlist.id); o.put("name", playlist.name)
                o.put("createdAt", playlist.createdAt)
                o.put("updatedAt", playlist.updatedAt)
                o.put("tracks", JSONArray().also { t ->
                    playlist.tracks.forEach { t.put(refToJson(it)) }
                })
                a.put(o)
            }
        })
        root.put("listeningEvents", JSONArray().also { a ->
            for (e in manifest.listeningEvents) {
                val o = JSONObject()
                o.put("stableKey", e.stableKey); o.put("songId", e.songId)
                o.put("title", e.title); o.put("artist", e.artist)
                o.put("album", e.album); o.put("genre", e.genre)
                o.put("startedAtMs", e.startedAtMs)
                o.put("listenedMs", e.listenedMs)
                o.put("trackDurationMs", e.trackDurationMs)
                o.put("sessionId", e.sessionId)
                o.put("playGroupId", e.playGroupId)
                a.put(o)
            }
        })
        root.put("recognitionHistory", JSONArray().also { a ->
            for (r in manifest.recognitionHistory) {
                val o = JSONObject()
                o.put("title", r.title); o.put("artist", r.artist)
                o.put("album", r.album); o.put("artworkUrl", r.artworkUrl)
                o.put("mode", r.mode); o.put("provider", r.provider)
                o.put("timestampMs", r.timestampMs)
                o.put("confidence", r.confidence)
                o.put("externalIdsJson", r.externalIdsJson)
                o.put("linksJson", r.linksJson)
                o.put("localTrackId", r.localTrackId)
                o.put("localStableKey", r.localStableKey)
                a.put(o)
            }
        })
        root.put("settings", JSONObject().also { o ->
            for ((key, value) in manifest.settings) o.put(key, value)
        })
        root.put("playCounts", JSONArray().also { a ->
            manifest.playCounts.forEach { a.put(refToJson(it)) }
        })
        root.put("history", JSONArray().also { a ->
            manifest.history.forEach { a.put(refToJson(it)) }
        })
        root.put("smartPlaylists", JSONArray().also { a ->
            manifest.smartPlaylists.filter { !it.isPreset }
                .forEach { a.put(SmartPlaylists.defToJson(it)) }
        })
        root.put("libraryHash", libraryHash(manifest))
        return root.toString(2)
    }

    private fun refToJson(ref: PreservedTrackRef): JSONObject {
        val o = JSONObject()
        o.put("stableKey", ref.stableKey); o.put("title", ref.title)
        o.put("artist", ref.artist); o.put("album", ref.album)
        o.put("durationMs", ref.durationMs)
        o.put("mediaStoreId", ref.mediaStoreId)
        o.put("path", ref.path); o.put("addedAt", ref.addedAt)
        o.put("count", ref.count)
        return o
    }

    private fun refFromJson(o: JSONObject): PreservedTrackRef? {
        val key = o.optString("stableKey")
        if (key.isBlank()) return null
        return PreservedTrackRef(
            stableKey = key, title = o.optString("title"),
            artist = o.optString("artist"), album = o.optString("album"),
            durationMs = o.optLong("durationMs"),
            mediaStoreId = o.optLong("mediaStoreId"),
            path = o.optString("path"), addedAt = o.optLong("addedAt"),
            count = o.optInt("count")
        )
    }

    private fun refsFromJson(array: JSONArray?): List<PreservedTrackRef> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull {
            array.optJSONObject(it)?.let { o -> refFromJson(o) }
        }
    }

    /** Canonical integrity hash over the schema-2 library sections. */
    fun libraryHash(manifest: MetadataManifest): String {
        fun refLine(r: PreservedTrackRef) = listOf(
            r.stableKey, r.title, r.artist, r.album, r.durationMs.toString(),
            r.mediaStoreId.toString(), r.path, r.addedAt.toString(),
            r.count.toString()
        ).joinToString("|")
        val canonical = buildString {
            append("fav\n")
            manifest.favorites.forEach { append(refLine(it)).append('\n') }
            append("playlists\n")
            for (p in manifest.playlists) {
                append(p.id).append('|').append(p.name).append('|')
                    .append(p.createdAt).append('|').append(p.updatedAt).append('\n')
                p.tracks.forEach { append("  ").append(refLine(it)).append('\n') }
            }
            append("events\n")
            manifest.listeningEvents.forEach {
                append(it.identity()).append('|').append(it.title).append('|')
                    .append(it.artist).append('\n')
            }
            append("recognition\n")
            manifest.recognitionHistory.forEach {
                append(it.identity()).append('|').append(it.album).append('\n')
            }
            append("settings\n")
            manifest.settings.toSortedMap().forEach { (k, v) ->
                append(k).append('=').append(v).append('\n')
            }
            append("counts\n")
            manifest.playCounts.forEach { append(refLine(it)).append('\n') }
            append("history\n")
            manifest.history.forEach { append(refLine(it)).append('\n') }
            append("smart\n")
            manifest.smartPlaylists.forEach { def ->
                append(def.id).append('|').append(def.name).append('|')
                    .append(def.sort.name).append('|').append(def.limit).append('|')
                    .append(def.createdAt).append('|').append(def.updatedAt)
                def.rules.forEach { rule ->
                    append('|').append(rule.field.name).append(':')
                        .append(rule.operator.name).append(':').append(rule.value)
                }
                append('\n')
            }
        }
        return sha256Hex(canonical)
    }

    /** Null when the text is not a readable manifest of a known schema. */
    fun manifestFromJson(text: String): MetadataManifest? {
        return try {
            val root = JSONObject(text)
            val schema = root.optInt("schemaVersion", -1)
            if (schema < 1 || schema > MANIFEST_SCHEMA) return null
            val array = root.optJSONArray("entries") ?: JSONArray()
            val entries = ArrayList<ManifestEntry>()
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                val key = o.optString("stableKey")
                if (key.isBlank()) continue
                entries += ManifestEntry(
                    stableKey = key,
                    title = o.optString("title"), artist = o.optString("artist"),
                    album = o.optString("album"), albumArtist = o.optString("albumArtist"),
                    year = o.optInt("year"), durationMs = o.optLong("durationMs"),
                    sizeBytes = o.optLong("sizeBytes"), mediaStoreId = o.optLong("mediaStoreId"),
                    artworkFile = o.optString("artworkFile"),
                    artworkHash = o.optString("artworkHash"),
                    artworkSource = o.optString("artworkSource"),
                    artworkWidth = o.optInt("artworkWidth"),
                    artworkHeight = o.optInt("artworkHeight"),
                    artworkManual = o.optBoolean("artworkManual"),
                    artworkVersion = o.optInt("artworkVersion"),
                    lyricsSyncedFile = o.optString("lyricsSyncedFile"),
                    lyricsPlainFile = o.optString("lyricsPlainFile"),
                    lyricsEditedFile = o.optString("lyricsEditedFile"),
                    lyricsSource = o.optString("lyricsSource"),
                    lyricsEdited = o.optBoolean("lyricsEdited"),
                    lyricsOffsetMs = o.optLong("lyricsOffsetMs"),
                    lyricsLanguage = o.optString("lyricsLanguage"),
                    lyricsRetrievedAt = o.optLong("lyricsRetrievedAt"),
                    updatedAt = o.optLong("updatedAt"),
                    lastVerifiedAt = o.optLong("lastVerifiedAt"),
                    lastArtworkCheckAt = o.optLong("lastArtworkCheckAt"),
                    genre = o.optString("genre"),
                    trackNumber = o.optInt("trackNumber"),
                    translationFiles = o.optJSONObject("translationFiles")
                        ?.let { t ->
                            val map = LinkedHashMap<String, String>()
                            val keys = t.keys()
                            while (keys.hasNext()) {
                                val lang = keys.next()
                                val file = t.optString(lang)
                                if (file.isNotBlank()) map[lang] = file
                            }
                            map
                        } ?: emptyMap(),
                    tagBackupJson = o.optString("tagBackupJson")
                )
            }
            val expectedHash = root.optString("entriesHash")
            if (expectedHash.isNotBlank() && expectedHash != entriesHash(entries) &&
                expectedHash != entriesHashLegacy(entries)
            ) {
                return null // corrupted or tampered; caller rebuilds from files
            }
            // Schema 2 sections; absent (schema 1) -> empty defaults.
            val playlists = ArrayList<PreservedPlaylist>()
            val playlistArray = root.optJSONArray("playlists")
            if (playlistArray != null) {
                for (i in 0 until playlistArray.length()) {
                    val o = playlistArray.optJSONObject(i) ?: continue
                    val name = o.optString("name")
                    if (name.isBlank()) continue
                    playlists += PreservedPlaylist(
                        id = o.optString("id").ifBlank { "pl-${o.optLong("createdAt")}" },
                        name = name,
                        createdAt = o.optLong("createdAt"),
                        updatedAt = o.optLong("updatedAt"),
                        tracks = refsFromJson(o.optJSONArray("tracks"))
                    )
                }
            }
            val events = ArrayList<PreservedListeningEvent>()
            val eventArray = root.optJSONArray("listeningEvents")
            if (eventArray != null) {
                for (i in 0 until eventArray.length()) {
                    val o = eventArray.optJSONObject(i) ?: continue
                    events += PreservedListeningEvent(
                        stableKey = o.optString("stableKey"),
                        songId = o.optLong("songId"),
                        title = o.optString("title"), artist = o.optString("artist"),
                        album = o.optString("album"), genre = o.optString("genre"),
                        startedAtMs = o.optLong("startedAtMs"),
                        listenedMs = o.optLong("listenedMs"),
                        trackDurationMs = o.optLong("trackDurationMs"),
                        sessionId = o.optLong("sessionId"),
                        playGroupId = o.optLong("playGroupId")
                    )
                }
            }
            val recognition = ArrayList<PreservedRecognition>()
            val recognitionArray = root.optJSONArray("recognitionHistory")
            if (recognitionArray != null) {
                for (i in 0 until recognitionArray.length()) {
                    val o = recognitionArray.optJSONObject(i) ?: continue
                    recognition += PreservedRecognition(
                        title = o.optString("title"), artist = o.optString("artist"),
                        album = o.optString("album"),
                        artworkUrl = o.optString("artworkUrl"),
                        mode = o.optString("mode"), provider = o.optString("provider"),
                        timestampMs = o.optLong("timestampMs"),
                        confidence = o.optDouble("confidence", -1.0),
                        externalIdsJson = o.optString("externalIdsJson"),
                        linksJson = o.optString("linksJson"),
                        localTrackId = o.optLong("localTrackId"),
                        localStableKey = o.optString("localStableKey")
                    )
                }
            }
            val settings = LinkedHashMap<String, String>()
            root.optJSONObject("settings")?.let { o ->
                val keys = o.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    settings[key] = o.optString(key)
                }
            }
            val smart = ArrayList<SmartPlaylistDef>()
            val smartArray = root.optJSONArray("smartPlaylists")
            if (smartArray != null) {
                for (i in 0 until smartArray.length()) {
                    smartArray.optJSONObject(i)
                        ?.let { SmartPlaylists.defFromJson(it) }
                        ?.let { smart += it }
                }
            }
            val manifest = MetadataManifest(
                schemaVersion = schema,
                appVersion = root.optString("appVersion"),
                updatedAt = root.optLong("updatedAt"),
                entries = entries,
                globalArtworkFile = root.optString("globalArtworkFile"),
                globalArtworkHash = root.optString("globalArtworkHash"),
                globalArtworkConfig = root.optString("globalArtworkConfig"),
                favorites = refsFromJson(root.optJSONArray("favorites")),
                playlists = playlists,
                listeningEvents = events,
                recognitionHistory = recognition,
                settings = settings,
                playCounts = refsFromJson(root.optJSONArray("playCounts")),
                history = refsFromJson(root.optJSONArray("history")),
                smartPlaylists = smart
            )
            val expectedLibraryHash = root.optString("libraryHash")
            if (expectedLibraryHash.isNotBlank() &&
                expectedLibraryHash != libraryHash(manifest)
            ) {
                return null // corrupted library sections; caller rebuilds
            }
            manifest
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Merge two entries for the same track, preferring manual artwork and
     * user-edited lyrics, then the newer record. Used by migration, import
     * and manifest rebuild so a stale copy can never downgrade user data.
     */
    fun mergeEntries(a: ManifestEntry, b: ManifestEntry): ManifestEntry {
        require(a.stableKey == b.stableKey)
        val newer = if (b.updatedAt >= a.updatedAt) b else a
        val older = if (newer === a) b else a
        val artwork = when {
            a.artworkManual && a.artworkFile.isNotBlank() -> a
            b.artworkManual && b.artworkFile.isNotBlank() -> b
            newer.artworkFile.isNotBlank() -> newer
            else -> older
        }
        val lyricsEdited = when {
            a.lyricsEditedFile.isNotBlank() -> a
            b.lyricsEditedFile.isNotBlank() -> b
            else -> newer
        }
        return newer.copy(
            title = newer.title.ifBlank { older.title },
            artist = newer.artist.ifBlank { older.artist },
            album = newer.album.ifBlank { older.album },
            albumArtist = newer.albumArtist.ifBlank { older.albumArtist },
            year = if (newer.year > 0) newer.year else older.year,
            durationMs = if (newer.durationMs > 0) newer.durationMs else older.durationMs,
            sizeBytes = if (newer.sizeBytes > 0) newer.sizeBytes else older.sizeBytes,
            mediaStoreId = if (newer.mediaStoreId > 0) newer.mediaStoreId else older.mediaStoreId,
            artworkFile = artwork.artworkFile, artworkHash = artwork.artworkHash,
            artworkSource = artwork.artworkSource,
            artworkWidth = artwork.artworkWidth, artworkHeight = artwork.artworkHeight,
            artworkManual = artwork.artworkManual,
            artworkVersion = maxOf(a.artworkVersion, b.artworkVersion),
            lyricsSyncedFile = newer.lyricsSyncedFile.ifBlank { older.lyricsSyncedFile },
            lyricsPlainFile = newer.lyricsPlainFile.ifBlank { older.lyricsPlainFile },
            lyricsEditedFile = lyricsEdited.lyricsEditedFile,
            lyricsSource = newer.lyricsSource.ifBlank { older.lyricsSource },
            lyricsEdited = a.lyricsEdited || b.lyricsEdited,
            lyricsOffsetMs = if (lyricsEdited.lyricsEditedFile.isNotBlank()) {
                lyricsEdited.lyricsOffsetMs
            } else newer.lyricsOffsetMs,
            lyricsLanguage = newer.lyricsLanguage.ifBlank { older.lyricsLanguage },
            lyricsRetrievedAt = maxOf(a.lyricsRetrievedAt, b.lyricsRetrievedAt),
            lastVerifiedAt = maxOf(a.lastVerifiedAt, b.lastVerifiedAt),
            lastArtworkCheckAt = maxOf(a.lastArtworkCheckAt, b.lastArtworkCheckAt),
            genre = newer.genre.ifBlank { older.genre },
            trackNumber = if (newer.trackNumber > 0) {
                newer.trackNumber
            } else older.trackNumber,
            // Translations union by language; the newer record wins a tie.
            translationFiles = older.translationFiles + newer.translationFiles,
            tagBackupJson = newer.tagBackupJson.ifBlank { older.tagBackupJson }
        )
    }

    fun mergeManifests(base: MetadataManifest, incoming: MetadataManifest): MetadataManifest {
        val byKey = LinkedHashMap<String, ManifestEntry>()
        for (e in base.entries) byKey[e.stableKey] = e
        for (e in incoming.entries) {
            val existing = byKey[e.stableKey]
            byKey[e.stableKey] = if (existing == null) e else mergeEntries(existing, e)
        }
        val global = when {
            incoming.globalArtworkFile.isNotBlank() &&
                incoming.updatedAt >= base.updatedAt -> incoming
            base.globalArtworkFile.isNotBlank() -> base
            else -> incoming
        }
        return MetadataManifest(
            appVersion = incoming.appVersion.ifBlank { base.appVersion },
            updatedAt = maxOf(base.updatedAt, incoming.updatedAt),
            entries = byKey.values.toList(),
            globalArtworkFile = global.globalArtworkFile,
            globalArtworkHash = global.globalArtworkHash,
            globalArtworkConfig = global.globalArtworkConfig,
            favorites = mergeRefs(base.favorites, incoming.favorites),
            playlists = mergePlaylists(base.playlists, incoming.playlists),
            listeningEvents = mergeEvents(base.listeningEvents, incoming.listeningEvents),
            recognitionHistory = mergeRecognition(
                base.recognitionHistory, incoming.recognitionHistory
            ),
            settings = mergeSettings(base, incoming),
            playCounts = mergeRefs(base.playCounts, incoming.playCounts),
            history = mergeRefs(base.history, incoming.history),
            smartPlaylists = mergeSmart(base.smartPlaylists, incoming.smartPlaylists)
        )
    }

    /**
     * Union of track refs by stable key. Merge never deletes: a ref present
     * on either side survives; counts and addedAt keep the larger value so
     * a stale copy cannot downgrade user data.
     */
    fun mergeRefs(
        base: List<PreservedTrackRef>,
        incoming: List<PreservedTrackRef>
    ): List<PreservedTrackRef> {
        val byKey = LinkedHashMap<String, PreservedTrackRef>()
        for (ref in base) byKey[ref.stableKey] = ref
        for (ref in incoming) {
            val existing = byKey[ref.stableKey]
            byKey[ref.stableKey] = if (existing == null) ref else existing.copy(
                title = existing.title.ifBlank { ref.title },
                artist = existing.artist.ifBlank { ref.artist },
                album = existing.album.ifBlank { ref.album },
                durationMs = maxOf(existing.durationMs, ref.durationMs),
                mediaStoreId = if (existing.mediaStoreId > 0) {
                    existing.mediaStoreId
                } else ref.mediaStoreId,
                path = existing.path.ifBlank { ref.path },
                addedAt = maxOf(existing.addedAt, ref.addedAt),
                count = maxOf(existing.count, ref.count)
            )
        }
        return byKey.values.toList()
    }

    /** Playlists merge by stable id, else by normalized name. Tracks union
     *  in order (base order first, then incoming-only tracks appended);
     *  the newer name wins. Nothing is ever removed by a merge. */
    fun mergePlaylists(
        base: List<PreservedPlaylist>,
        incoming: List<PreservedPlaylist>
    ): List<PreservedPlaylist> {
        val result = base.toMutableList()
        for (playlist in incoming) {
            val index = result.indexOfFirst { it.id == playlist.id }
                .takeIf { it >= 0 }
                ?: result.indexOfFirst {
                    ArtworkMatching.normalize(it.name) ==
                        ArtworkMatching.normalize(playlist.name)
                }
            if (index < 0) {
                result += playlist
            } else {
                val existing = result[index]
                val seen = existing.tracks.map { it.stableKey }.toMutableSet()
                val mergedTracks = existing.tracks +
                    playlist.tracks.filter { seen.add(it.stableKey) }
                val newer = if (playlist.updatedAt >= existing.updatedAt) {
                    playlist
                } else existing
                result[index] = existing.copy(
                    name = newer.name,
                    createdAt = listOf(existing.createdAt, playlist.createdAt)
                        .filter { it > 0 }.minOrNull() ?: 0,
                    updatedAt = maxOf(existing.updatedAt, playlist.updatedAt),
                    tracks = mergedTracks
                )
            }
        }
        return result
    }

    fun mergeEvents(
        base: List<PreservedListeningEvent>,
        incoming: List<PreservedListeningEvent>
    ): List<PreservedListeningEvent> {
        val byIdentity = LinkedHashMap<String, PreservedListeningEvent>()
        for (event in base) byIdentity[event.identity()] = event
        for (event in incoming) byIdentity.putIfAbsent(event.identity(), event)
        return byIdentity.values.sortedBy { it.startedAtMs }
    }

    fun mergeRecognition(
        base: List<PreservedRecognition>,
        incoming: List<PreservedRecognition>
    ): List<PreservedRecognition> {
        val byIdentity = LinkedHashMap<String, PreservedRecognition>()
        for (entry in base) byIdentity[entry.identity()] = entry
        for (entry in incoming) byIdentity.putIfAbsent(entry.identity(), entry)
        return byIdentity.values.sortedByDescending { it.timestampMs }
    }

    /** Settings merge: keys only on one side survive; on conflict the
     *  newer manifest wins, so an old backup cannot silently downgrade. */
    fun mergeSettings(
        base: MetadataManifest,
        incoming: MetadataManifest
    ): Map<String, String> {
        val merged = LinkedHashMap(base.settings)
        for ((key, value) in incoming.settings) {
            if (key !in merged || incoming.updatedAt >= base.updatedAt) {
                merged[key] = value
            }
        }
        return merged
    }

    fun mergeSmart(
        base: List<SmartPlaylistDef>,
        incoming: List<SmartPlaylistDef>
    ): List<SmartPlaylistDef> {
        val byId = LinkedHashMap<String, SmartPlaylistDef>()
        for (def in base) byId[def.id] = def
        for (def in incoming) {
            val existing = byId[def.id]
            if (existing == null || def.updatedAt >= existing.updatedAt) {
                byId[def.id] = def
            }
        }
        return byId.values.toList()
    }

    // ------------------------------------------------------------------
    // Recovery matching: MediaStore id -> stable key -> fuzzy metadata
    // ------------------------------------------------------------------

    data class TrackFingerprint(
        val mediaStoreId: Long,
        val title: String,
        val artist: String,
        val album: String,
        val durationMs: Long,
        val sizeBytes: Long = 0
    )

    enum class MatchLayer { MEDIASTORE_ID, STABLE_KEY, FUZZY, NONE }

    fun matchEntry(
        track: TrackFingerprint,
        entries: List<ManifestEntry>
    ): Pair<ManifestEntry?, MatchLayer> {
        if (track.mediaStoreId > 0) {
            entries.firstOrNull { it.mediaStoreId == track.mediaStoreId }
                ?.let { return it to MatchLayer.MEDIASTORE_ID }
        }
        val key = stableKey(track.title, track.artist, track.album, track.durationMs)
        entries.firstOrNull { it.stableKey == key }
            ?.let { return it to MatchLayer.STABLE_KEY }
        // Fuzzy: strong title+artist agreement and near-equal duration.
        // Album may differ (single vs album release); duration guards identity.
        var best: ManifestEntry? = null
        var bestScore = 0f
        for (e in entries) {
            val titleScore = ArtworkMatching.similarity(track.title, e.title)
            val artistScore = ArtworkMatching.similarity(track.artist, e.artist)
            if (titleScore < 0.85f || artistScore < 0.7f) continue
            val durationOk = track.durationMs <= 0 || e.durationMs <= 0 ||
                kotlin.math.abs(track.durationMs - e.durationMs) <= 3000L
            if (!durationOk) continue
            val score = 0.6f * titleScore + 0.4f * artistScore
            if (score > bestScore) { bestScore = score; best = e }
        }
        return if (best != null) best to MatchLayer.FUZZY else null to MatchLayer.NONE
    }

    // ------------------------------------------------------------------
    // Artwork quality + upgrade decision
    // ------------------------------------------------------------------

    /** 0 = unusable, 1 = thumbnail, 2 = album, 3 = high quality. */
    fun qualityTier(width: Int, height: Int): Int {
        val side = minOf(width, height)
        return when {
            side < 80 -> 0
            side < 500 -> 1
            side < 1000 -> 2
            else -> 3
        }
    }

    /**
     * Quality score 0..1: resolution dominates, near-square aspect is
     * preferred for album covers, extreme aspect ratios are penalized.
     */
    fun qualityScore(width: Int, height: Int): Float {
        if (width <= 0 || height <= 0) return 0f
        val side = minOf(width, height).toFloat()
        val resolution = (side / 1500f).coerceIn(0f, 1f)
        val aspect = minOf(width, height).toFloat() / maxOf(width, height).toFloat()
        val aspectScore = when {
            aspect >= 0.9f -> 1f
            aspect >= 0.75f -> 0.85f
            aspect >= 0.6f -> 0.6f
            else -> 0.35f
        }
        return (0.8f * resolution + 0.2f * aspectScore).coerceIn(0f, 1f)
    }

    enum class UpgradeDecision { APPLY_FILL, APPLY_UPGRADE, REVIEW, KEEP_MANUAL, KEEP_NOT_BETTER, REJECT_LOW_CONFIDENCE }

    /**
     * Decide whether a provider candidate may replace current artwork.
     * Manual artwork is untouchable; uncertain matches go to review;
     * upgrades must be meaningfully better (tier crossing or >=1.5x pixels).
     */
    fun upgradeDecision(
        currentWidth: Int,
        currentHeight: Int,
        currentManual: Boolean,
        hasCurrent: Boolean,
        candidateWidth: Int,
        candidateHeight: Int,
        confidence: Float,
        mode: String // fill | improve | both | review
    ): UpgradeDecision {
        if (currentManual && hasCurrent) return UpgradeDecision.KEEP_MANUAL
        if (confidence < REVIEW_CONFIDENCE) return UpgradeDecision.REJECT_LOW_CONFIDENCE
        if (confidence < AUTO_APPLY_CONFIDENCE) return UpgradeDecision.REVIEW
        if (mode == "review") return UpgradeDecision.REVIEW
        if (!hasCurrent) {
            return if (mode == "improve") UpgradeDecision.REVIEW else UpgradeDecision.APPLY_FILL
        }
        if (mode == "fill") return UpgradeDecision.KEEP_NOT_BETTER
        val currentPixels = currentWidth.toLong() * currentHeight.toLong()
        val candidatePixels = candidateWidth.toLong() * candidateHeight.toLong()
        val tierGain = qualityTier(candidateWidth, candidateHeight) >
            qualityTier(currentWidth, currentHeight)
        val pixelGain = currentPixels > 0 &&
            candidatePixels >= (currentPixels * 3) / 2
        val qualityGain = qualityScore(candidateWidth, candidateHeight) -
            qualityScore(currentWidth, currentHeight) >= 0.15f
        return if ((tierGain || pixelGain) && qualityGain) {
            UpgradeDecision.APPLY_UPGRADE
        } else {
            UpgradeDecision.KEEP_NOT_BETTER
        }
    }

    /**
     * Provider confidence including release year and identifiers.
     * Wrong artist is a hard gate: a same-named album by someone else can
     * never pass, however well the title matches.
     */
    fun candidateConfidence(
        songTitle: String,
        songArtist: String,
        songAlbum: String,
        songYear: Int,
        candidateTitle: String,
        candidateArtist: String,
        candidateAlbum: String,
        candidateYear: Int,
        hasIdentifier: Boolean = false
    ): Float {
        var score = ArtworkMatching.confidence(
            songTitle, songArtist, songAlbum,
            candidateTitle, candidateArtist, candidateAlbum
        )
        if (songYear > 0 && candidateYear > 0) {
            score += when (kotlin.math.abs(songYear - candidateYear)) {
                0 -> 0.04f
                1 -> 0.02f
                in 2..5 -> -0.03f
                else -> -0.08f
            }
        }
        if (hasIdentifier) score += 0.03f
        // Re-apply the wrong-artist hard gate after bonuses.
        if (!ArtworkMatching.isUnknown(songArtist) && candidateArtist.isNotBlank() &&
            ArtworkMatching.similarity(songArtist, candidateArtist) < 0.45f
        ) {
            score = minOf(score, 0.4f)
        }
        return score.coerceIn(0f, 1f)
    }

    // ------------------------------------------------------------------
    // Lyrics priority
    // ------------------------------------------------------------------

    enum class LyricsKind { EDITED, SYNCED, PLAIN, NONE }

    /** User-edited always wins; synced preferred over plain when requested. */
    fun chooseLyrics(
        hasEdited: Boolean,
        hasSynced: Boolean,
        hasPlain: Boolean,
        preferSynced: Boolean
    ): LyricsKind = when {
        hasEdited -> LyricsKind.EDITED
        preferSynced && hasSynced -> LyricsKind.SYNCED
        hasPlain -> LyricsKind.PLAIN
        hasSynced -> LyricsKind.SYNCED
        else -> LyricsKind.NONE
    }

    /** Provider lyrics may only be stored when no user edit exists. */
    fun mayStoreProviderLyrics(existingEdited: Boolean): Boolean = !existingEdited

    // ------------------------------------------------------------------
    // Provider response parsing (pure; fixtures in tests)
    // ------------------------------------------------------------------

    data class ArtworkCandidate(
        val imageUrl: String,
        val source: String,
        val title: String,
        val artist: String,
        val album: String,
        val year: Int,
        val confidence: Float,
        val identifier: String = ""
    )

    /** Deezer public search: /search/album and /search/track shapes. */
    fun parseDeezer(
        json: String,
        songTitle: String,
        songArtist: String,
        songAlbum: String,
        songYear: Int
    ): List<ArtworkCandidate> {
        return try {
            val data = JSONObject(json).optJSONArray("data") ?: return emptyList()
            val out = ArrayList<ArtworkCandidate>()
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val albumObj = item.optJSONObject("album")
                val cover = listOf(
                    item.optString("cover_xl"), albumObj?.optString("cover_xl").orEmpty(),
                    item.optString("cover_big"), albumObj?.optString("cover_big").orEmpty()
                ).firstOrNull { it.isNotBlank() } ?: continue
                val artist = item.optJSONObject("artist")?.optString("name").orEmpty()
                val albumTitle = albumObj?.optString("title")
                    ?: item.optString("title")
                val trackTitle = if (albumObj != null) item.optString("title") else ""
                val confidence = candidateConfidence(
                    songTitle, songArtist, songAlbum, songYear,
                    trackTitle, artist, albumTitle, 0
                )
                out += ArtworkCandidate(
                    imageUrl = cover, source = "Deezer",
                    title = trackTitle, artist = artist, album = albumTitle,
                    year = 0, confidence = confidence,
                    identifier = item.optLong("id").takeIf { it > 0 }?.toString().orEmpty()
                )
            }
            out.sortedByDescending { it.confidence }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** iTunes Search response -> candidates at the requested artwork size. */
    fun parseITunes(
        json: String,
        songTitle: String,
        songArtist: String,
        songAlbum: String,
        songYear: Int,
        size: String
    ): List<ArtworkCandidate> {
        return try {
            val results = JSONObject(json).optJSONArray("results") ?: return emptyList()
            val out = ArrayList<ArtworkCandidate>()
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val artwork = item.optString("artworkUrl100")
                    .takeIf { it.isNotBlank() } ?: continue
                val year = item.optString("releaseDate").take(4).toIntOrNull() ?: 0
                val confidence = candidateConfidence(
                    songTitle, songArtist, songAlbum, songYear,
                    item.optString("trackName"), item.optString("artistName"),
                    item.optString("collectionName"), year
                )
                out += ArtworkCandidate(
                    imageUrl = artwork.replace("100x100", size),
                    source = "iTunes",
                    title = item.optString("trackName"),
                    artist = item.optString("artistName"),
                    album = item.optString("collectionName"),
                    year = year, confidence = confidence,
                    identifier = item.optLong("collectionId")
                        .takeIf { it > 0 }?.toString().orEmpty()
                )
            }
            out.sortedByDescending { it.confidence }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
