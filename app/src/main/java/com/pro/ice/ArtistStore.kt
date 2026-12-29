package com.pro.ice

import android.content.Context
import android.net.Uri
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * ICE Artist Intelligence (v2.14) — storage, providers and background work.
 *
 * Profiles live permanently at artists/<id>/profile.json (plus
 * biography.txt / sources.json / discography.json / related.json) in the
 * v2.12 permanent metadata storage, with portraits at
 * artwork/artist-<id>.jpg, so they survive uninstall/reinstall. The Room
 * artist tables are a rebuildable index of those files.
 *
 * Providers (all legitimate, key-free, attribution recorded per profile):
 * MusicBrainz (CC0, rate-limited to one request per 1.1 s, descriptive
 * User-Agent), Wikidata (CC0) and Wikipedia (CC BY-SA 4.0), portraits
 * from Wikimedia Commons. Uncertain MusicBrainz matches are never
 * auto-applied: they land in "review" status for the user to confirm.
 * User-edited fields and manual portraits are never overwritten.
 */

object ArtistPrefs {
    private fun prefs(context: Context) =
        context.getSharedPreferences("ice", Context.MODE_PRIVATE)

    fun autoDownload(context: Context): Boolean =
        prefs(context).getBoolean("artist_auto_download", true)
    fun setAutoDownload(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean("artist_auto_download", v).apply()

    fun autoPhotos(context: Context): Boolean =
        prefs(context).getBoolean("artist_auto_photos", true)
    fun setAutoPhotos(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean("artist_auto_photos", v).apply()

    fun downloadBio(context: Context): Boolean =
        prefs(context).getBoolean("artist_download_bio", true)
    fun setDownloadBio(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean("artist_download_bio", v).apply()

    fun downloadDiscography(context: Context): Boolean =
        prefs(context).getBoolean("artist_download_discography", true)
    fun setDownloadDiscography(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean("artist_download_discography", v).apply()

    fun wifiOnly(context: Context): Boolean =
        prefs(context).getBoolean("artist_wifi_only", false)
    fun setWifiOnly(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean("artist_wifi_only", v).apply()

    /** Portrait download width in px (Commons thumbnail width). */
    fun imageQuality(context: Context): Int =
        prefs(context).getInt("artist_image_quality", 600).coerceIn(200, 1200)
    fun setImageQuality(context: Context, v: Int) =
        prefs(context).edit()
            .putInt("artist_image_quality", v.coerceIn(200, 1200)).apply()

    /** manual | wifi | periodic | new */
    fun updateMode(context: Context): String {
        val mode = prefs(context).getString("artist_update_mode", "new") ?: "new"
        return if (mode in setOf("manual", "wifi", "periodic", "new")) mode else "new"
    }
    fun setUpdateMode(context: Context, v: String) =
        prefs(context).edit().putString(
            "artist_update_mode",
            if (v in setOf("manual", "wifi", "periodic", "new")) v else "new"
        ).apply()
}

object ArtistIntelligence {

    private val _profiles = MutableStateFlow<List<ArtistProfile>>(emptyList())
    val profiles: StateFlow<List<ArtistProfile>> = _profiles
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy
    private val _message = MutableStateFlow("")
    val message: StateFlow<String> = _message

    private val storeMutex = Mutex()
    private val musicBrainzMutex = Mutex()
    @Volatile private var lastMusicBrainzMs = 0L
    @Volatile private var lastWikimediaMs = 0L

    private const val USER_AGENT =
        "ICE/2.14 (Android music player; artist intelligence; " +
            "https://musicbrainz.org/doc/MusicBrainz_API/Rate_Limiting)"
    private const val STALE_MS = 30L * 24 * 3600 * 1000
    private const val INDEX_PATH = "artists/index.json"
    private val profileFiles = listOf(
        "profile.json", "biography.txt", "sources.json",
        "discography.json", "related.json"
    )

    private class FetchException(message: String) : Exception(message)

    // ------------------------------------------------------------------
    // Permanent storage + Room index
    // ------------------------------------------------------------------

    private data class ArtistIndex(
        val ids: List<String>,
        val mergedInto: Map<String, String>
    )

    private fun readIndex(context: Context): ArtistIndex {
        val text = PermanentMusicMetadataManager
            .readPermanent(context, INDEX_PATH)?.toString(Charsets.UTF_8)
            ?: return ArtistIndex(emptyList(), emptyMap())
        return try {
            val obj = JSONObject(text)
            val ids = obj.optJSONArray("ids")?.let { arr ->
                (0 until arr.length()).map { arr.optString(it) }
                    .filter { it.isNotEmpty() }
            } ?: emptyList()
            val merged = LinkedHashMap<String, String>()
            obj.optJSONObject("mergedInto")?.let { map ->
                for (key in map.keys()) {
                    map.optString(key).takeIf { it.isNotEmpty() }
                        ?.let { merged[key] = it }
                }
            }
            ArtistIndex(ids, merged)
        } catch (_: Exception) {
            ArtistIndex(emptyList(), emptyMap())
        }
    }

    private fun writeIndex(context: Context, index: ArtistIndex) {
        val obj = JSONObject()
            .put("format", "ice-artist-index")
            .put("ids", JSONArray(index.ids.distinct()))
            .put("mergedInto", JSONObject(index.mergedInto))
        PermanentMusicMetadataManager.writePermanent(
            context, INDEX_PATH, obj.toString(2).toByteArray(Charsets.UTF_8)
        )
    }

    private fun sortedProfiles(list: List<ArtistProfile>): List<ArtistProfile> =
        list.sortedWith(
            compareByDescending<ArtistProfile> { it.localTrackCount }
                .thenBy { it.displayName.lowercase() }
        )

    /** Load every permanent profile and rebuild the Room index from it. */
    suspend fun loadAll(context: Context): List<ArtistProfile> =
        withContext(Dispatchers.IO) {
            storeMutex.withLock { loadAllLocked(context.applicationContext) }
        }

    private suspend fun loadAllLocked(context: Context): List<ArtistProfile> {
        val index = readIndex(context)
        val ids = LinkedHashSet(index.ids)
        // SAF folders list subdirectories; MediaStore lists file names,
        // so only dot-free entries can be artist ids.
        for (name in PermanentMusicMetadataManager
            .listPermanent(context, "artists")) {
            if ('.' !in name && name.isNotBlank()) ids += name
        }
        try {
            ids += IceDatabase.get(context).dao().artistIds()
        } catch (_: Exception) {
        }
        val loaded = LinkedHashMap<String, ArtistProfile>()
        for (id in ids) {
            if (id in index.mergedInto) continue
            val text = PermanentMusicMetadataManager
                .readPermanent(context, "artists/$id/profile.json")
                ?.toString(Charsets.UTF_8) ?: continue
            val profile = ArtistCore.profileFromJson(text) ?: continue
            loaded[profile.id] = profile
        }
        // Room fallback: profiles whose permanent file is unreadable
        // still surface from the index copy instead of vanishing.
        try {
            for (row in IceDatabase.get(context).dao().artists()) {
                if (row.id !in loaded && row.id !in index.mergedInto &&
                    row.profileJson.isNotBlank()
                ) {
                    ArtistCore.profileFromJson(row.profileJson)
                        ?.let { loaded[it.id] = it }
                }
            }
        } catch (_: Exception) {
        }
        val result = sortedProfiles(loaded.values.toList())
        _profiles.value = result
        rebuildRoomIndex(context, result)
        return result
    }

    private suspend fun rebuildRoomIndex(
        context: Context,
        profiles: List<ArtistProfile>
    ) {
        try {
            val dao = IceDatabase.get(context).dao()
            dao.clearArtists()
            dao.clearArtistAliases()
            dao.clearArtistBiographies()
            dao.clearArtistPortraits()
            dao.clearArtistDiscography()
            dao.clearArtistRelationships()
            dao.clearArtistSources()
            // Version history is append-only; a rebuild must not erase it.
            for (profile in profiles) upsertRoomIndex(context, profile, false)
        } catch (_: Exception) {
            // The permanent files remain the source of truth.
        }
    }

    private suspend fun upsertRoomIndex(
        context: Context,
        profile: ArtistProfile,
        recordVersion: Boolean
    ) {
        val dao = IceDatabase.get(context).dao()
        dao.upsertArtist(
            ArtistEntity(
                id = profile.id,
                displayName = profile.displayName,
                sortName = profile.sortName,
                type = profile.type,
                country = profile.country,
                city = profile.city,
                status = profile.status,
                musicBrainzId = profile.musicBrainzId,
                wikidataId = profile.wikidataId,
                wikipediaTitle = profile.wikipediaTitle,
                wikipediaLang = profile.wikipediaLang,
                portraitFile = profile.portraitFile,
                localTrackCount = profile.localTrackCount,
                localAlbumCount = profile.localAlbumCount,
                lastUpdatedAt = profile.lastUpdatedAt,
                lastCheckedAt = profile.lastCheckedAt,
                version = profile.version,
                profileJson = ArtistCore.profileToJson(profile)
            )
        )
        dao.deleteArtistAliases(profile.id)
        if (profile.aliases.isNotEmpty()) {
            dao.insertArtistAliases(profile.aliases.map { alias ->
                ArtistAliasEntity(
                    profile.id, alias, ArtistCore.normalizeName(alias)
                )
            })
        }
        dao.upsertArtistBiography(
            ArtistBiographyEntity(
                artistId = profile.id,
                biography = profile.biography,
                shortBio = profile.shortBio,
                language = profile.wikipediaLang,
                source = profile.sources
                    .firstOrNull { it.provider.startsWith("Wikipedia") }
                    ?.provider ?: ""
            )
        )
        dao.deleteArtistPortraits(profile.id)
        val portraits = ArrayList<ArtistPortraitEntity>()
        if (profile.portraitFile.isNotEmpty()) {
            portraits += ArtistPortraitEntity(
                profile.id, profile.portraitFile, true, "Wikimedia Commons"
            )
        }
        profile.galleryFiles.forEach { file ->
            portraits += ArtistPortraitEntity(
                profile.id, file, false, "Wikimedia Commons"
            )
        }
        if (portraits.isNotEmpty()) dao.insertArtistPortraits(portraits)
        dao.deleteArtistDiscography(profile.id)
        if (profile.discography.isNotEmpty()) {
            dao.insertArtistDiscography(profile.discography.map { release ->
                ArtistDiscographyEntity(
                    artistId = profile.id, title = release.title,
                    type = release.type, year = release.year,
                    mbid = release.mbid, localAlbum = release.localAlbum,
                    localTrackCount = release.localTrackCount
                )
            })
        }
        dao.deleteArtistRelationships(profile.id)
        if (profile.related.isNotEmpty()) {
            dao.insertArtistRelationships(profile.related.map { rel ->
                ArtistRelationshipEntity(
                    artistId = profile.id, relatedName = rel.name,
                    relation = rel.relation, relatedArtistId = rel.artistId
                )
            })
        }
        dao.deleteArtistSources(profile.id)
        if (profile.sources.isNotEmpty()) {
            dao.insertArtistSources(profile.sources.map { source ->
                ArtistSourceEntity(
                    artistId = profile.id, provider = source.provider,
                    url = source.url, license = source.license,
                    attribution = source.attribution,
                    retrievedAt = source.retrievedAt
                )
            })
        }
        if (recordVersion) {
            dao.insertArtistProfileVersion(
                ArtistProfileVersionEntity(
                    artistId = profile.id, version = profile.version,
                    status = profile.status,
                    updatedAt = maxOf(
                        profile.lastUpdatedAt, profile.lastCheckedAt
                    ),
                    summary = profile.sources.joinToString(", ") { it.provider }
                )
            )
        }
    }

    /** Persist one profile permanently and refresh its Room index rows. */
    suspend fun save(context: Context, profile: ArtistProfile) {
        withContext(Dispatchers.IO) {
            storeMutex.withLock { saveLocked(context.applicationContext, profile) }
        }
    }

    private suspend fun saveLocked(context: Context, profile: ArtistProfile) {
        val dir = "artists/${profile.id}"
        val manager = PermanentMusicMetadataManager
        manager.writePermanent(
            context, "$dir/profile.json",
            ArtistCore.profileToJson(profile).toByteArray(Charsets.UTF_8)
        )
        manager.writePermanent(
            context, "$dir/biography.txt",
            profile.biography.ifEmpty { profile.shortBio }
                .toByteArray(Charsets.UTF_8)
        )
        manager.writePermanent(
            context, "$dir/sources.json",
            JSONArray().apply {
                profile.sources.forEach { put(ArtistCore.sourceToJson(it)) }
            }.toString(2).toByteArray(Charsets.UTF_8)
        )
        manager.writePermanent(
            context, "$dir/discography.json",
            JSONArray().apply {
                profile.discography.forEach { put(ArtistCore.releaseToJson(it)) }
            }.toString(2).toByteArray(Charsets.UTF_8)
        )
        manager.writePermanent(
            context, "$dir/related.json",
            JSONArray().apply {
                profile.related.forEach { put(ArtistCore.relatedToJson(it)) }
            }.toString(2).toByteArray(Charsets.UTF_8)
        )
        val index = readIndex(context)
        if (profile.id !in index.ids || profile.id in index.mergedInto) {
            writeIndex(
                context,
                ArtistIndex(
                    (index.ids + profile.id).distinct(),
                    index.mergedInto - profile.id
                )
            )
        }
        try {
            upsertRoomIndex(context, profile, true)
        } catch (_: Exception) {
        }
        _profiles.value = sortedProfiles(
            _profiles.value.filter { it.id != profile.id } + profile
        )
    }

    // ------------------------------------------------------------------
    // Library sync
    // ------------------------------------------------------------------

    /**
     * Create/refresh a profile record for every artist in the library
     * (featured artists included; Song carries a single artist field, so
     * there is no separate album-artist to read). Existing downloaded
     * data and user edits are preserved; only local counts, new stubs
     * and newly-seen name variants change. Missing profiles are queued
     * for background download when auto-download is on.
     */
    suspend fun syncFromLibrary(context: Context, songs: List<Song>) {
        val app = context.applicationContext
        withContext(Dispatchers.IO) {
            storeMutex.withLock {
                val existing = loadAllLocked(app)
                val index = readIndex(app)
                val byId = existing.associateBy { it.id }.toMutableMap()
                val byName = HashMap<String, ArtistProfile>()
                for (profile in existing) {
                    byName[ArtistCore.normalizeName(profile.displayName)] = profile
                    for (alias in profile.aliases) {
                        byName.putIfAbsent(ArtistCore.normalizeName(alias), profile)
                    }
                }
                // name variant -> (tracks, albums, casings)
                data class LocalArtist(
                    var tracks: Int = 0,
                    val albums: MutableSet<String> = HashSet(),
                    val casings: MutableMap<String, Int> = HashMap()
                )
                val local = LinkedHashMap<String, LocalArtist>()
                for (song in songs) {
                    for (name in ArtistCore.splitArtists(song.artist)) {
                        val key = ArtistCore.normalizeName(name)
                        val entry = local.getOrPut(key) { LocalArtist() }
                        entry.tracks++
                        if (song.album.isNotBlank()) entry.albums += song.album
                        entry.casings[name] = (entry.casings[name] ?: 0) + 1
                    }
                }
                var missing = 0
                for ((key, entry) in local) {
                    val display = entry.casings.maxByOrNull { it.value }?.key ?: key
                    val id = ArtistCore.artistIdFor(display)
                    val keepId = index.mergedInto[id]
                    val current = byName[key] ?: byId[keepId ?: id]
                    if (current == null) {
                        val stub = ArtistProfile(
                            id = id,
                            displayName = display,
                            localTrackCount = entry.tracks,
                            localAlbumCount = entry.albums.size,
                            status = "not-downloaded"
                        )
                        saveLocked(app, stub)
                        byId[stub.id] = stub
                        byName[key] = stub
                        missing++
                    } else {
                        var updated = current.copy(
                            localTrackCount = entry.tracks,
                            localAlbumCount = entry.albums.size
                        )
                        if (key != ArtistCore.normalizeName(current.displayName) &&
                            current.aliases.none {
                                ArtistCore.normalizeName(it) == key
                            }
                        ) {
                            updated = updated.copy(
                                aliases = updated.aliases + display
                            )
                        }
                        if (updated != current) saveLocked(app, updated)
                        byId[updated.id] = updated
                        if (updated.status == "not-downloaded" ||
                            updated.status == "partial"
                        ) missing++
                    }
                }
                if (missing > 0 && ArtistPrefs.autoDownload(app) &&
                    ArtistPrefs.updateMode(app) != "manual"
                ) {
                    enqueue(app)
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // HTTP helpers (rate-limited, descriptive UA, honest errors)
    // ------------------------------------------------------------------

    private fun httpGetText(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", "application/json")
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream
                else connection.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code == 503 || (body.contains("\"error\"") &&
                    body.contains("busy", ignoreCase = true))
            ) {
                throw FetchException("MusicBrainz is busy; will retry later")
            }
            if (code !in 200..299) {
                throw FetchException("Request failed (HTTP $code)")
            }
            return body
        } finally {
            connection.disconnect()
        }
    }

    private fun httpGetBytes(url: String, maxBytes: Int): ByteArray? {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 25_000
            connection.setRequestProperty("User-Agent", USER_AGENT)
            if (connection.responseCode !in 200..299) return null
            val out = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(16_384)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > maxBytes) return null
                }
            }
            return out.toByteArray()
        } catch (_: Exception) {
            return null
        } finally {
            connection.disconnect()
        }
    }

    /** MusicBrainz: global one-request-per-1.1 s gate, held across the
     *  request so request starts are always spaced. */
    private suspend fun musicBrainzGet(url: String): String =
        musicBrainzMutex.withLock {
            val wait = ArtistCore.nextAllowedMs(
                lastMusicBrainzMs, System.currentTimeMillis(),
                ArtistCore.MUSICBRAINZ_MIN_GAP_MS
            )
            if (wait > 0) delay(wait)
            lastMusicBrainzMs = System.currentTimeMillis()
            try {
                httpGetText(url)
            } catch (e: FetchException) {
                if (e.message?.contains("busy") == true) {
                    delay(2_500)
                    lastMusicBrainzMs = System.currentTimeMillis()
                    httpGetText(url)
                } else throw e
            }
        }

    /** Wikimedia APIs: light politeness gap between calls. */
    private suspend fun wikimediaGet(url: String): String {
        val wait = ArtistCore.nextAllowedMs(
            lastWikimediaMs, System.currentTimeMillis(), 250
        )
        if (wait > 0) delay(wait)
        lastWikimediaMs = System.currentTimeMillis()
        return httpGetText(url)
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8")

    private fun isImage(bytes: ByteArray): Boolean =
        bytes.size > 12 && (
            (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) ||
                (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()) ||
                (String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                    String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP")
            )

    // ------------------------------------------------------------------
    // Provider refresh
    // ------------------------------------------------------------------

    /**
     * Download/refresh one profile from MusicBrainz + Wikidata +
     * Wikipedia + Commons. Uncertain MusicBrainz matches stop at
     * "review" status with the candidate stored; nothing uncertain is
     * applied. Fresh profiles checked within 30 days are left alone
     * unless [force]. Network failures leave the profile untouched and
     * explain themselves in [message].
     */
    suspend fun refresh(
        context: Context,
        profile: ArtistProfile,
        localSongs: List<Song>,
        force: Boolean = false
    ): ArtistProfile {
        _busy.value = true
        try {
            return refreshInternal(context.applicationContext, profile, localSongs, force)
        } finally {
            _busy.value = false
        }
    }

    private suspend fun refreshInternal(
        context: Context,
        profile: ArtistProfile,
        localSongs: List<Song>,
        force: Boolean
    ): ArtistProfile = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!force && profile.lastCheckedAt > 0 &&
            now - profile.lastCheckedAt < STALE_MS &&
            profile.status in setOf("downloaded", "manual")
        ) {
            return@withContext profile
        }
        _message.value = "Looking up ${profile.displayName}…"
        val names = (listOf(profile.displayName) + profile.aliases)
            .map { ArtistCore.normalizeName(it) }.toSet()
        val mine = localSongs.filter { song ->
            ArtistCore.splitArtists(song.artist).any {
                ArtistCore.normalizeName(it) in names
            }
        }
        val localGenres = mine.map { it.genre }
            .filter { it.isNotBlank() && !it.equals("unknown", true) }
            .distinct()
        val localAlbums = mine.filter { it.album.isNotBlank() }
            .groupingBy { it.album }.eachCount()

        try {
            var incoming = profile
            val sources = ArrayList(profile.sources)

            // ---- MusicBrainz identity (confidence-gated) ----
            var mbid = profile.musicBrainzId
            if (mbid.isEmpty()) {
                val candidates = searchMusicBrainz(profile)
                val scored = candidates.map { candidate ->
                    candidate to ArtistCore.confidence(
                        profile.displayName, candidate, localGenres,
                        localAlbums.keys.toList()
                    )
                }.sortedByDescending { it.second }
                val best = scored.firstOrNull()
                when {
                    best != null && best.second >= ArtistCore.AUTO_APPLY_THRESHOLD ->
                        mbid = best.first.id
                    best != null && best.second >= ArtistCore.REVIEW_THRESHOLD -> {
                        val review = profile.copy(
                            status = "review",
                            reviewCandidateJson = ArtistCore.candidateToJson(
                                best.first, best.second
                            ),
                            lastCheckedAt = now
                        )
                        save(context, review)
                        _message.value =
                            "Possible match for ${profile.displayName} needs review"
                        return@withContext review
                    }
                    else -> {
                        // No confident MusicBrainz match. An exact-label
                        // Wikidata hit is still safe to use on its own;
                        // otherwise record the check and stop honestly.
                        val qid = profile.wikidataId.ifEmpty {
                            searchWikidataExact(profile.displayName)
                        }
                        if (qid.isEmpty()) {
                            val checked = profile.copy(
                                lastCheckedAt = now,
                                status = ArtistCore.statusFor(
                                    profile.copy(status = "")
                                )
                            )
                            save(context, checked)
                            _message.value =
                                "No confident match found for ${profile.displayName}"
                            return@withContext checked
                        }
                        incoming = incoming.copy(wikidataId = qid)
                    }
                }
            }

            // ---- MusicBrainz artist + discography ----
            if (mbid.isNotEmpty()) {
                val artistJson = musicBrainzGet(
                    "https://musicbrainz.org/ws/2/artist/$mbid" +
                        "?inc=aliases+genres+tags+url-rels+artist-rels&fmt=json"
                )
                incoming = ArtistCore.parseMusicBrainzArtist(artistJson, incoming)
                sources += ArtistSource(
                    provider = "MusicBrainz",
                    url = "https://musicbrainz.org/artist/$mbid",
                    license = "CC0 1.0",
                    attribution = "MusicBrainz contributors",
                    retrievedAt = now
                )
                if (ArtistPrefs.downloadDiscography(context)) {
                    val releasesJson = musicBrainzGet(
                        "https://musicbrainz.org/ws/2/release-group/" +
                            "?artist=$mbid&type=album|ep|single" +
                            "&limit=100&fmt=json"
                    )
                    val releases = ArtistCore.matchDiscography(
                        ArtistCore.parseReleaseGroups(releasesJson), localAlbums
                    )
                    if (releases.isNotEmpty()) {
                        incoming = incoming.copy(discography = releases)
                    }
                }
            }

            // ---- Wikidata ----
            var commonsCategory = ""
            var wikipediaThumbnail = ""
            val qid = incoming.wikidataId.ifEmpty {
                searchWikidataExact(incoming.displayName)
            }
            if (qid.isNotEmpty()) {
                val entityJson = wikimediaGet(
                    "https://www.wikidata.org/w/api.php?action=wbgetentities" +
                        "&ids=${encode(qid)}" +
                        "&props=labels|aliases|descriptions|claims|sitelinks" +
                        "&languages=en|am&format=json"
                )
                val referenced = ArtistCore.wikidataReferencedIds(entityJson, qid)
                val labels = if (referenced.isEmpty()) emptyMap() else {
                    val labelsJson = wikimediaGet(
                        "https://www.wikidata.org/w/api.php" +
                            "?action=wbgetentities" +
                            "&ids=${encode(referenced.joinToString("|"))}" +
                            "&props=labels&languages=en&format=json"
                    )
                    parseWikidataLabels(labelsJson)
                }
                incoming = ArtistCore.parseWikidataEntity(
                    entityJson, qid, incoming, labels
                )
                commonsCategory =
                    ArtistCore.wikidataCommonsCategory(entityJson, qid)
                sources += ArtistSource(
                    provider = "Wikidata",
                    url = "https://www.wikidata.org/wiki/$qid",
                    license = "CC0 1.0",
                    attribution = "Wikidata contributors",
                    retrievedAt = now
                )
            }

            // ---- Wikipedia biography ----
            if (ArtistPrefs.downloadBio(context) &&
                incoming.wikipediaTitle.isNotEmpty()
            ) {
                val lang = incoming.wikipediaLang.ifEmpty { "en" }
                val title = incoming.wikipediaTitle.replace(' ', '_')
                try {
                    val summaryJson = wikimediaGet(
                        "https://$lang.wikipedia.org/api/rest_v1/page/summary/" +
                            encode(title).replace("+", "%20")
                    )
                    incoming = ArtistCore.parseWikipediaSummary(
                        summaryJson, lang, incoming
                    )
                    wikipediaThumbnail =
                        ArtistCore.wikipediaThumbnailUrl(summaryJson)
                } catch (_: FetchException) {
                    // Biography is best-effort; identity data still counts.
                }
            }

            // ---- Portrait + gallery (Commons) ----
            if (ArtistPrefs.autoPhotos(context) &&
                "portraitFile" !in profile.userEditedFields
            ) {
                incoming = downloadPortrait(
                    context, profile, incoming, wikipediaThumbnail, now
                )
                if (commonsCategory.isNotEmpty()) {
                    incoming = downloadGallery(
                        context, incoming, commonsCategory, now
                    )
                }
            }

            incoming = incoming.copy(
                sources = (incoming.sources + sources)
                    .distinctBy { it.provider.lowercase() + "|" + it.url }
                    .map { source ->
                        if (source.retrievedAt == 0L) {
                            source.copy(retrievedAt = now)
                        } else source
                    },
                reviewCandidateJson = "",
                lastCheckedAt = now
            )
            var merged = ArtistCore.mergeProfiles(profile, incoming)
            val changed = contentKey(merged) != contentKey(profile)
            merged = merged.copy(
                lastCheckedAt = now,
                lastUpdatedAt = if (changed) now else profile.lastUpdatedAt,
                version = if (changed) profile.version + 1 else profile.version
            )
            merged = merged.copy(
                status = if (profile.status == "manual") "manual"
                    else ArtistCore.statusFor(merged.copy(status = ""))
            )
            save(context, merged)
            _message.value = if (changed) {
                "Artist profile updated: ${merged.displayName}"
            } else {
                "Artist profile already up to date: ${merged.displayName}"
            }
            merged
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _message.value = e.message
                ?: "Artist lookup failed for ${profile.displayName}"
            profile
        }
    }

    private fun contentKey(profile: ArtistProfile): String =
        ArtistCore.profileToJson(
            profile.copy(
                status = "", lastCheckedAt = 0, lastUpdatedAt = 0, version = 0
            )
        )

    private suspend fun searchMusicBrainz(
        profile: ArtistProfile
    ): List<MbCandidate> {
        val queries = ArrayList<String>()
        queries += profile.displayName
        // Ethiopic display names often match MusicBrainz aliases, but the
        // transliteration is worth a second try when nothing comes back.
        if (EthiopicTransliterator.containsEthiopic(profile.displayName)) {
            queries += EthiopicTransliterator.toLatin(profile.displayName)
        }
        for (query in queries) {
            val json = musicBrainzGet(
                "https://musicbrainz.org/ws/2/artist/?query=" +
                    encode("artist:\"$query\"") + "&fmt=json&limit=10"
            )
            val candidates = ArtistCore.parseMusicBrainzSearch(json)
            if (candidates.isNotEmpty()) return candidates
        }
        return emptyList()
    }

    /** Wikidata QID whose label/alias exactly matches [name], or "". */
    private suspend fun searchWikidataExact(name: String): String {
        return try {
            val json = wikimediaGet(
                "https://www.wikidata.org/w/api.php?action=wbsearchentities" +
                    "&search=${encode(name)}&language=en&type=item" +
                    "&limit=10&format=json"
            )
            val results = JSONObject(json).optJSONArray("search")
                ?: return ""
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val label = item.optString("label")
                val aliases = item.optJSONArray("aliases")?.let { arr ->
                    (0 until arr.length()).map { arr.optString(it) }
                } ?: emptyList()
                if (ArtistCore.nameSimilarity(name, label) >= 0.95 ||
                    aliases.any { ArtistCore.nameSimilarity(name, it) >= 0.95 }
                ) {
                    return item.optString("id")
                }
            }
            ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun parseWikidataLabels(json: String): Map<String, String> {
        val labels = HashMap<String, String>()
        try {
            val entities = JSONObject(json).optJSONObject("entities")
                ?: return labels
            for (qid in entities.keys()) {
                val label = entities.optJSONObject(qid)
                    ?.optJSONObject("labels")?.optJSONObject("en")
                    ?.optString("value") ?: ""
                if (label.isNotEmpty()) labels[qid] = label
            }
        } catch (_: Exception) {
        }
        return labels
    }

    private fun downloadPortrait(
        context: Context,
        existing: ArtistProfile,
        incoming: ArtistProfile,
        wikipediaThumbnail: String,
        now: Long
    ): ArtistProfile {
        val hasLocal = existing.portraitFile.isNotEmpty() &&
            !existing.portraitFile.startsWith("commons:")
        // An existing local portrait is never replaced automatically.
        if (hasLocal) return incoming.copy(portraitFile = existing.portraitFile)
        val quality = ArtistPrefs.imageQuality(context)
        val commonsFile = incoming.portraitFile
            .takeIf { it.startsWith("commons:") }
            ?.removePrefix("commons:") ?: ""
        val urls = ArrayList<String>()
        if (commonsFile.isNotEmpty()) {
            urls += ArtistCore.commonsImageUrl(commonsFile, quality)
        }
        if (wikipediaThumbnail.isNotEmpty()) urls += wikipediaThumbnail
        for (url in urls) {
            val bytes = httpGetBytes(url, 8 * 1024 * 1024) ?: continue
            if (!isImage(bytes)) continue
            val fileName = "artist-${incoming.id}.jpg"
            val written = PermanentMusicMetadataManager.writePermanent(
                context, "artwork/$fileName", bytes
            )
            if (!written) continue
            val source = ArtistSource(
                provider = "Wikimedia Commons",
                url = if (commonsFile.isNotEmpty()) {
                    "https://commons.wikimedia.org/wiki/File:" +
                        commonsFile.replace(' ', '_')
                } else url,
                license = "See Commons file page",
                attribution = commonsFile.ifEmpty { "Wikipedia thumbnail" },
                retrievedAt = now
            )
            return incoming.copy(
                portraitFile = fileName,
                sources = incoming.sources + source
            )
        }
        return incoming
    }

    /** Up to four extra Commons category images as a small gallery. */
    private suspend fun downloadGallery(
        context: Context,
        incoming: ArtistProfile,
        category: String,
        now: Long
    ): ArtistProfile {
        if (incoming.galleryFiles.size >= 4) return incoming
        val files = try {
            val json = wikimediaGet(
                "https://commons.wikimedia.org/w/api.php?action=query" +
                    "&list=categorymembers" +
                    "&cmtitle=${encode("Category:$category")}" +
                    "&cmtype=file&cmlimit=30&format=json"
            )
            val members = JSONObject(json).optJSONObject("query")
                ?.optJSONArray("categorymembers")
            val names = ArrayList<String>()
            if (members != null) {
                for (i in 0 until members.length()) {
                    val title = members.optJSONObject(i)
                        ?.optString("title") ?: continue
                    val name = title.removePrefix("File:")
                    val ext = name.substringAfterLast('.', "").lowercase()
                    if (ext in setOf("jpg", "jpeg", "png", "webp")) names += name
                }
            }
            names
        } catch (_: Exception) {
            return incoming
        }
        val portraitName = incoming.sources
            .firstOrNull { it.provider == "Wikimedia Commons" }?.attribution
        val quality = ArtistPrefs.imageQuality(context)
        val gallery = ArrayList(incoming.galleryFiles)
        var slot = gallery.size + 1
        for (name in files) {
            if (gallery.size >= 4) break
            if (name == portraitName) continue
            val bytes = httpGetBytes(
                ArtistCore.commonsImageUrl(name, quality), 8 * 1024 * 1024
            ) ?: continue
            if (!isImage(bytes)) continue
            val fileName = "artist-${incoming.id}-g$slot.jpg"
            if (PermanentMusicMetadataManager.writePermanent(
                    context, "artwork/$fileName", bytes
                )
            ) {
                gallery += fileName
                slot++
            }
        }
        return if (gallery == incoming.galleryFiles) incoming
            else incoming.copy(
                galleryFiles = gallery,
                sources = incoming.sources + ArtistSource(
                    provider = "Wikimedia Commons (gallery)",
                    url = "https://commons.wikimedia.org/wiki/Category:" +
                        category.replace(' ', '_'),
                    license = "See Commons file pages",
                    attribution = "Category:$category",
                    retrievedAt = now
                )
            )
    }

    // ------------------------------------------------------------------
    // Batch refresh / background work
    // ------------------------------------------------------------------

    /**
     * Refresh missing (and, depending on update mode, stale) profiles,
     * most local tracks first, at most [limit] per run. Manual mode
     * only flags stale downloaded profiles as update-available.
     */
    suspend fun refreshMissing(
        context: Context,
        songs: List<Song>,
        limit: Int = 50
    ) {
        val app = context.applicationContext
        if (_profiles.value.isEmpty()) syncFromLibrary(app, songs)
        val mode = ArtistPrefs.updateMode(app)
        val now = System.currentTimeMillis()
        val candidates = _profiles.value.filter { profile ->
            when {
                profile.status in setOf("not-downloaded", "partial") -> true
                profile.status == "downloaded" &&
                    mode in setOf("wifi", "periodic", "manual") &&
                    now - profile.lastCheckedAt >= STALE_MS -> true
                else -> false
            }
        }.sortedByDescending { it.localTrackCount }.take(limit)
        if (candidates.isEmpty()) {
            _message.value = "All artist profiles are up to date"
            return
        }
        _busy.value = true
        try {
            candidates.forEachIndexed { index, profile ->
                if (mode == "manual" && profile.status == "downloaded") {
                    save(app, profile.copy(status = "update-available"))
                } else {
                    _message.value =
                        "Downloading artist profiles ${index + 1}/${candidates.size}: " +
                            profile.displayName
                    refreshInternal(app, profile, songs, force = false)
                }
            }
            _message.value = "Artist profiles updated"
        } finally {
            _busy.value = false
        }
    }

    /** Queue background profile downloads (unique WorkManager work,
     *  Wi-Fi constraint per prefs/update mode). Periodic mode also
     *  schedules a weekly check. */
    fun enqueue(context: Context) {
        val app = context.applicationContext
        val unmetered = ArtistPrefs.wifiOnly(app) ||
            ArtistPrefs.updateMode(app) == "wifi"
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(
                if (unmetered) NetworkType.UNMETERED else NetworkType.CONNECTED
            )
            .build()
        val request = OneTimeWorkRequestBuilder<ArtistProfileWorker>()
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(
            "ice-artist-intelligence", ExistingWorkPolicy.KEEP, request
        )
        if (ArtistPrefs.updateMode(app) == "periodic") {
            val periodic = PeriodicWorkRequestBuilder<ArtistProfileWorker>(
                7, TimeUnit.DAYS
            ).setConstraints(constraints).build()
            WorkManager.getInstance(app).enqueueUniquePeriodicWork(
                "ice-artist-intelligence-periodic",
                ExistingPeriodicWorkPolicy.KEEP, periodic
            )
        }
    }

    // ------------------------------------------------------------------
    // Review / merge / split
    // ------------------------------------------------------------------

    /** Accept the stored review candidate and finish the download. */
    suspend fun applyReviewCandidate(
        context: Context,
        profile: ArtistProfile,
        songs: List<Song>
    ): ArtistProfile {
        val candidate = ArtistCore.candidateFromJson(profile.reviewCandidateJson)
            ?: return profile
        val confirmed = profile.copy(
            musicBrainzId = candidate.id,
            reviewCandidateJson = "",
            status = "partial",
            aliases = (profile.aliases + candidate.name + candidate.aliases)
                .filter {
                    ArtistCore.normalizeName(it) !=
                        ArtistCore.normalizeName(profile.displayName)
                }
                .distinctBy { ArtistCore.normalizeName(it) }
        )
        save(context, confirmed)
        return refresh(context, confirmed, songs, force = true)
    }

    /** Reject the stored review candidate; the profile stays as-is. */
    suspend fun dismissReview(context: Context, profile: ArtistProfile) {
        val dismissed = profile.copy(
            reviewCandidateJson = "",
            lastCheckedAt = System.currentTimeMillis()
        )
        save(
            context,
            dismissed.copy(
                status = if (profile.status == "manual") "manual"
                    else ArtistCore.statusFor(dismissed.copy(status = ""))
            )
        )
        _message.value = "Match dismissed for ${profile.displayName}"
    }

    /**
     * Merge [dropId] into [keepId]: keep's identity and user edits win,
     * aliases/discography/related/sources union, local counts add up,
     * and the dropped profile is tombstoned so library sync routes its
     * tracks to the keeper instead of recreating it.
     */
    suspend fun mergeProfiles(
        context: Context,
        keepId: String,
        dropId: String
    ): ArtistProfile? {
        if (keepId == dropId) return null
        val app = context.applicationContext
        return withContext(Dispatchers.IO) {
            storeMutex.withLock {
                val all = if (_profiles.value.isEmpty()) loadAllLocked(app)
                    else _profiles.value
                val keep = all.firstOrNull { it.id == keepId }
                    ?: return@withLock null
                val drop = all.firstOrNull { it.id == dropId }
                    ?: return@withLock null
                var merged = ArtistCore.mergeProfiles(keep, drop)
                val discography = (keep.discography + drop.discography)
                    .distinctBy {
                        ArtistCore.normalizeName(it.title) + "|" + it.type
                    }
                val related = (keep.related + drop.related)
                    .distinctBy {
                        ArtistCore.normalizeName(it.name) + "|" + it.relation
                    }
                merged = merged.copy(
                    aliases = (merged.aliases + drop.displayName)
                        .filter {
                            ArtistCore.normalizeName(it) !=
                                ArtistCore.normalizeName(keep.displayName)
                        }
                        .distinctBy { ArtistCore.normalizeName(it) },
                    discography = discography,
                    related = related,
                    galleryFiles = (keep.galleryFiles + drop.galleryFiles)
                        .distinct(),
                    localTrackCount = keep.localTrackCount + drop.localTrackCount,
                    localAlbumCount = keep.localAlbumCount + drop.localAlbumCount,
                    status = if (keep.status == "manual") "manual"
                        else ArtistCore.statusFor(merged.copy(status = ""))
                )
                saveLocked(app, merged)
                // Remove the dropped profile's permanent files + index
                // rows and tombstone its id.
                for (file in profileFiles) {
                    PermanentMusicMetadataManager.deletePermanent(
                        app, "artists/$dropId/$file"
                    )
                }
                try {
                    val dao = IceDatabase.get(app).dao()
                    dao.deleteArtist(dropId)
                    dao.deleteArtistAliases(dropId)
                    dao.deleteArtistBiography(dropId)
                    dao.deleteArtistPortraits(dropId)
                    dao.deleteArtistDiscography(dropId)
                    dao.deleteArtistRelationships(dropId)
                    dao.deleteArtistSources(dropId)
                    dao.deleteArtistProfileVersions(dropId)
                } catch (_: Exception) {
                }
                val index = readIndex(app)
                writeIndex(
                    app,
                    ArtistIndex(
                        index.ids.filter { it != dropId },
                        index.mergedInto + (dropId to keepId)
                    )
                )
                _profiles.value = sortedProfiles(
                    _profiles.value.filter { it.id != dropId }
                )
                _message.value =
                    "Merged ${drop.displayName} into ${keep.displayName}"
                merged
            }
        }
    }

    /**
     * Split a separate artist out of [profile]: creates a fresh profile
     * for [newName] (ready to download) and leaves the original intact.
     * Returns null for a blank/identical name; returns the existing
     * profile when that artist already has one.
     */
    suspend fun splitProfile(
        context: Context,
        profile: ArtistProfile,
        newName: String
    ): ArtistProfile? {
        val name = newName.trim()
        if (name.isEmpty() ||
            ArtistCore.normalizeName(name) ==
            ArtistCore.normalizeName(profile.displayName)
        ) return null
        val app = context.applicationContext
        return withContext(Dispatchers.IO) {
            storeMutex.withLock {
                val all = if (_profiles.value.isEmpty()) loadAllLocked(app)
                    else _profiles.value
                val id = ArtistCore.artistIdFor(name)
                all.firstOrNull { it.id == id }?.let { return@withLock it }
                val created = ArtistProfile(
                    id = id,
                    displayName = name,
                    status = "not-downloaded"
                )
                saveLocked(app, created)
                _message.value = "Created separate profile for $name"
                created
            }
        }
    }

    // ------------------------------------------------------------------
    // Portraits / storage / export / import
    // ------------------------------------------------------------------

    /** Permanent portrait bytes, or null when none is downloaded yet.
     *  Reads storage: call off the main thread. */
    fun portraitBytes(context: Context, profile: ArtistProfile): ByteArray? {
        val file = profile.portraitFile
        if (file.isEmpty() || file.startsWith("commons:")) return null
        val name = file.substringAfterLast('/')
        return PermanentMusicMetadataManager.readPermanent(
            context.applicationContext, "artwork/$name"
        )
    }

    /** Approximate permanent bytes used by profiles + artist artwork. */
    suspend fun storageBytes(context: Context): Long =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val manager = PermanentMusicMetadataManager
            var total = manager.readPermanent(app, INDEX_PATH)?.size?.toLong() ?: 0L
            val profiles = if (_profiles.value.isEmpty()) loadAll(app)
                else _profiles.value
            for (profile in profiles) {
                for (file in profileFiles) {
                    total += manager.readPermanent(
                        app, "artists/${profile.id}/$file"
                    )?.size?.toLong() ?: 0L
                }
                val images = listOf(profile.portraitFile) + profile.galleryFiles
                for (image in images) {
                    if (image.isNotEmpty() && !image.startsWith("commons:")) {
                        total += manager.readPermanent(
                            app, "artwork/${image.substringAfterLast('/')}"
                        )?.size?.toLong() ?: 0L
                    }
                }
            }
            total
        }

    /** Delete only the disposable online thumbnail cache; permanent
     *  profiles and portraits are never touched. */
    suspend fun clearOnlineCache(context: Context) {
        withContext(Dispatchers.IO) {
            val cache = File(context.applicationContext.cacheDir, "artist-thumbs")
            if (cache.exists()) cache.deleteRecursively()
            _message.value = "Artist thumbnail cache cleared"
        }
    }

    /** Export all profiles + portraits as a zip to [uri]. */
    suspend fun exportProfiles(context: Context, uri: Uri): Boolean =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            try {
                val profiles = if (_profiles.value.isEmpty()) loadAll(app)
                    else _profiles.value
                val manager = PermanentMusicMetadataManager
                app.contentResolver.openOutputStream(uri, "wt")?.use { stream ->
                    ZipOutputStream(stream).use { zip ->
                        fun add(path: String, bytes: ByteArray) {
                            zip.putNextEntry(ZipEntry(path))
                            zip.write(bytes)
                            zip.closeEntry()
                        }
                        manager.readPermanent(app, INDEX_PATH)
                            ?.let { add(INDEX_PATH, it) }
                        for (profile in profiles) {
                            for (file in profileFiles) {
                                manager.readPermanent(
                                    app, "artists/${profile.id}/$file"
                                )?.let { add("artists/${profile.id}/$file", it) }
                            }
                            val images = listOf(profile.portraitFile) +
                                profile.galleryFiles
                            for (image in images) {
                                if (image.isEmpty() ||
                                    image.startsWith("commons:")
                                ) continue
                                val name = image.substringAfterLast('/')
                                manager.readPermanent(app, "artwork/$name")
                                    ?.let { add("artwork/$name", it) }
                            }
                        }
                    }
                } ?: return@withContext false
                _message.value = "Exported ${profiles.size} artist profiles"
                true
            } catch (_: Exception) {
                _message.value = "Artist profile export failed"
                false
            }
        }

    /**
     * Import a profile zip (zip-slip guarded). Existing user edits win
     * over imported data; existing local portraits are kept. Returns
     * how many profiles were imported.
     */
    suspend fun importProfiles(context: Context, uri: Uri): Int =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            var imported = 0
            try {
                val bytes = app.contentResolver.openInputStream(uri)
                    ?.use { it.readBytes() } ?: return@withContext 0
                val manager = PermanentMusicMetadataManager
                val existing = loadAll(app).associateBy { it.id }
                val incomingProfiles = ArrayList<ArtistProfile>()
                ZipInputStream(bytes.inputStream()).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        val name = entry.name.replace('\\', '/')
                        val parts = name.split('/')
                        val safeProfile = parts.size == 3 &&
                            parts[0] == "artists" && parts[1].isNotEmpty() &&
                            parts[2] == "profile.json" && ".." !in parts
                        val safeArtwork = parts.size == 2 &&
                            parts[0] == "artwork" &&
                            parts[1].startsWith("artist-") && ".." !in parts
                        if (!entry.isDirectory && (safeProfile || safeArtwork)) {
                            val data = zip.readBytes()
                            if (safeProfile) {
                                ArtistCore.profileFromJson(
                                    data.toString(Charsets.UTF_8)
                                )?.let { incomingProfiles += it }
                            } else if (manager.readPermanent(app, name) == null) {
                                // Never replace an existing local portrait.
                                manager.writePermanent(app, name, data)
                            }
                        }
                        entry = zip.nextEntry
                    }
                }
                for (incoming in incomingProfiles) {
                    val current = existing[incoming.id]
                    val merged = if (current == null) incoming
                        else ArtistCore.mergeProfiles(current, incoming)
                    save(app, merged)
                    imported++
                }
                _message.value = "Imported $imported artist profiles"
            } catch (_: Exception) {
                _message.value = "Artist profile import failed"
            }
            imported
        }
}

/**
 * WorkManager entry point: reloads the library, syncs artist records,
 * then downloads missing profiles (most tracks first). Uses the plain
 * Worker + runBlocking pattern of ArtworkScanWorker because
 * work-runtime-ktx (CoroutineWorker) is not in the offline mirror and
 * v2.14 adds no new dependencies.
 */
class ArtistProfileWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {
    override fun doWork(): Result {
        return try {
            runBlocking {
                val songs = MusicRepository.scan(applicationContext)
                ArtistIntelligence.syncFromLibrary(applicationContext, songs)
                if (ArtistPrefs.updateMode(applicationContext) != "manual") {
                    ArtistIntelligence.refreshMissing(
                        applicationContext, songs, limit = 50
                    )
                }
            }
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
