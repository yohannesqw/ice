package com.pro.ice

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

/**
 * Automated lyrics discovery.
 *
 * Provider architecture: [LyricsProvider] implementations fetch candidates;
 * [LyricsRepository] owns caching, scoring, negative-cache cooldowns and
 * persistence. The only online provider is LRCLIB (https://lrclib.net),
 * a free community lyrics API used within its terms: descriptive
 * User-Agent, cache-first, deduplicated requests, cooldowns after
 * failures, 429 backoff. No scraping of other services.
 */

data class LyricsQuery(
    val songId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val path: String? = null
) {
    companion object {
        fun from(song: Song) = LyricsQuery(song.id, song.title, song.artist, song.album, song.durationMs, song.path)
    }
}

class LyricsProviderException(val kind: String, message: String) : IOException(message)

interface LyricsProvider {
    val id: String
    val displayName: String
    /** Exact-signature lookup; null when the provider has no exact match. */
    suspend fun findExact(query: LyricsQuery): LyricsCandidate?
    /** Broader search returning scored-able candidates. */
    suspend fun search(query: LyricsQuery): List<LyricsCandidate>
}

/** Local .lrc sidecar files beside the audio file. */
class LocalLyricsProvider : LyricsProvider {
    override val id = "local"
    override val displayName = "Local file"
    override suspend fun findExact(query: LyricsQuery): LyricsCandidate? {
        val path = query.path ?: return null
        val base = path.substringBeforeLast('.', path)
        val file = java.io.File("$base.lrc")
        val text = try {
            if (file.exists() && file.canRead()) file.readText().take(200_000) else null
        } catch (_: Exception) { null } ?: return null
        val synced = parseLyrics(text).isSynced()
        return LyricsCandidate(
            providerId = 0, provider = id, title = query.title, artist = query.artist,
            album = query.album, durationSec = query.durationMs / 1000.0,
            instrumental = false,
            plainLyrics = if (synced) null else text,
            syncedLyrics = if (synced) text else null
        )
    }
    override suspend fun search(query: LyricsQuery): List<LyricsCandidate> =
        listOfNotNull(findExact(query))
}

/** LRCLIB free API. No key required. https://lrclib.net/docs */
class LrcLibProvider : LyricsProvider {
    override val id = "lrclib"
    override val displayName = "LRCLIB"

    override suspend fun findExact(query: LyricsQuery): LyricsCandidate? {
        val params = linkedMapOf(
            "track_name" to query.title,
            "artist_name" to query.artist,
            "album_name" to query.album,
            "duration" to (query.durationMs / 1000).toString()
        )
        val body = get("/api/get", params, allow404 = true) ?: return null
        return parseCandidate(JSONObject(body))
    }

    override suspend fun search(query: LyricsQuery): List<LyricsCandidate> {
        val results = LinkedHashMap<Long, LyricsCandidate>()
        val attempts = listOf(
            mapOf("track_name" to query.title, "artist_name" to query.artist, "album_name" to query.album),
            mapOf("track_name" to cleanTitle(query.title), "artist_name" to primaryArtist(query.artist)),
            mapOf("q" to "${cleanTitle(query.title)} ${primaryArtist(query.artist)}")
        )
        var lastError: Exception? = null
        for ((index, params) in attempts.withIndex()) {
            try {
                val body = get("/api/search", params, allow404 = true) ?: continue
                val array = JSONArray(body)
                for (i in 0 until array.length()) {
                    val candidate = parseCandidate(array.optJSONObject(i) ?: continue) ?: continue
                    if (candidate.usable) results.putIfAbsent(candidate.providerId, candidate)
                }
                // First attempt is the most precise; only widen when it found nothing usable.
                if (index == 0 && results.isNotEmpty()) break
                if (results.size >= 20) break
            } catch (e: LyricsProviderException) {
                if (e.kind == "rate_limited") throw e
                lastError = e
            }
        }
        if (results.isEmpty() && lastError != null) throw lastError
        return results.values.toList()
    }

    private fun parseCandidate(json: JSONObject): LyricsCandidate? {
        fun str(key: String): String? =
            if (json.isNull(key)) null else json.optString(key).takeIf { it.isNotBlank() }
        val candidate = LyricsCandidate(
            providerId = json.optLong("id"),
            provider = id,
            title = str("trackName") ?: str("name") ?: return null,
            artist = str("artistName") ?: "",
            album = str("albumName") ?: "",
            durationSec = json.optDouble("duration", 0.0),
            instrumental = json.optBoolean("instrumental", false),
            plainLyrics = str("plainLyrics"),
            syncedLyrics = str("syncedLyrics")
        )
        return candidate.takeIf { it.usable }
    }

    private suspend fun get(path: String, params: Map<String, String>, allow404: Boolean): String? =
        withContext(Dispatchers.IO) {
            val queryString = params.entries
                .filter { it.value.isNotBlank() }
                .joinToString("&") {
                    "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
                }
            val url = URL("https://lrclib.net$path?$queryString")
            var connection: HttpURLConnection? = null
            try {
                connection = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    setRequestProperty("User-Agent", "ICE v2.1 (Android music player)")
                    setRequestProperty("Accept", "application/json")
                }
                when (val code = connection.responseCode) {
                    200 -> connection.inputStream.bufferedReader().use { it.readText() }
                    404 -> if (allow404) null
                        else throw LyricsProviderException("not_found", "No lyrics found")
                    429 -> throw LyricsProviderException(
                        "rate_limited",
                        "Lyrics provider rate limit reached. ICE will retry later."
                    )
                    in 500..599 -> throw LyricsProviderException(
                        "provider_down", "Lyrics provider is unavailable (HTTP $code)"
                    )
                    else -> throw LyricsProviderException(
                        "provider_error", "Lyrics request failed (HTTP $code)"
                    )
                }
            } catch (e: LyricsProviderException) {
                throw e
            } catch (e: UnknownHostException) {
                throw LyricsProviderException("offline", "No internet connection")
            } catch (e: SocketTimeoutException) {
                throw LyricsProviderException("timeout", "Lyrics request timed out")
            } catch (e: IOException) {
                throw LyricsProviderException("network", "Network error while fetching lyrics")
            } finally {
                connection?.disconnect()
            }
        }
}

sealed interface LyricsOutcome {
    data class Found(val entity: LyricsEntity, val fromCache: Boolean) : LyricsOutcome
    /** Matches exist but none is confident enough to pick automatically. */
    data class Ambiguous(val candidates: List<LyricsCandidate>) : LyricsOutcome
    data class Unavailable(val kind: String, val message: String) : LyricsOutcome
    data object Disabled : LyricsOutcome
}

object LyricsRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = ConcurrentHashMap<Long, Deferred<LyricsOutcome>>()
    private val lrcLib = LrcLibProvider()
    private val local = LocalLyricsProvider()

    private const val NOT_FOUND_COOLDOWN_MS = 7L * 24 * 60 * 60 * 1000
    private const val ERROR_COOLDOWN_MS = 60L * 60 * 1000

    fun isOnline(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun isWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    /**
     * Cache-first lyrics resolution. Concurrent calls for the same song share
     * one in-flight search. [force] bypasses cache and failure cooldowns
     * (explicit user refresh). [persist] false = display-only fetch.
     */
    suspend fun ensureLyrics(
        context: Context,
        query: LyricsQuery,
        force: Boolean = false,
        persist: Boolean = true,
        allowNetwork: Boolean = true
    ): LyricsOutcome {
        val appContext = context.applicationContext
        if (!force) {
            cached(appContext, query.songId)?.let { return LyricsOutcome.Found(it, fromCache = true) }
        }
        val deferred = inFlight.computeIfAbsent(query.songId) {
            scope.async {
                try {
                    resolve(appContext, query, force, persist, allowNetwork)
                } finally {
                    inFlight.remove(query.songId)
                }
            }
        }
        return try {
            deferred.await()
        } catch (e: Exception) {
            LyricsOutcome.Unavailable("error", "Lyrics search failed")
        }
    }

    suspend fun cached(context: Context, songId: Long): LyricsEntity? = try {
        IceDatabase.get(context).dao().lyrics(songId)
    } catch (_: Exception) { null }

    private suspend fun resolve(
        context: Context,
        query: LyricsQuery,
        force: Boolean,
        persist: Boolean,
        allowNetwork: Boolean
    ): LyricsOutcome {
        val dao = IceDatabase.get(context).dao()
        val existing = try { dao.lyrics(query.songId) } catch (_: Exception) { null }
        // Manual lyrics are never overwritten by automatic discovery.
        if (existing != null && existing.format == "manual") {
            return LyricsOutcome.Found(existing, fromCache = true)
        }
        if (existing != null && !force) return LyricsOutcome.Found(existing, fromCache = true)

        // v2.12: permanent lyrics survive uninstall; restore before network.
        if (!force) {
            val recovered = try {
                PermanentMusicMetadataManager.recoveredLyrics(
                    context, query.songId, query.title, query.artist, query.album,
                    query.durationMs, IcePrefs.lyricsPreferSynced(context)
                )
            } catch (_: Exception) { null }
            if (recovered != null) {
                if (persist) dao.saveLyrics(recovered)
                return LyricsOutcome.Found(recovered, fromCache = true)
            }
        }

        val preferLocal = IcePrefs.lyricsProviderPref(context) == "local"
        if (preferLocal) {
            local.findExact(query)?.let { candidate ->
                val entity = candidate.toEntity(query, IcePrefs.lyricsPreferSynced(context))
                if (persist) {
                    dao.saveLyrics(entity)
                    PermanentMusicMetadataManager.preserveLyricsAsync(
                        context, query.songId, query.title, query.artist,
                        query.album, query.durationMs, entity
                    )
                }
                return LyricsOutcome.Found(entity, fromCache = false)
            }
        }

        if (!allowNetwork) {
            return LyricsOutcome.Unavailable("disabled", "Automatic lyrics search is off")
        }
        if (!isOnline(context)) {
            return LyricsOutcome.Unavailable("offline", "You're offline. Cached lyrics remain available.")
        }
        if (IcePrefs.lyricsWifiOnly(context) && !isWifi(context)) {
            return LyricsOutcome.Unavailable(
                "wifi_only",
                "Lyrics search is set to Wi-Fi only. Connect to Wi-Fi or change this in Settings."
            )
        }
        if (!force) {
            IcePrefs.lyricsFailure(context, query.songId)?.let { (timestamp, kind) ->
                val cooldown = if (kind == "not_found") NOT_FOUND_COOLDOWN_MS else ERROR_COOLDOWN_MS
                if (System.currentTimeMillis() - timestamp < cooldown) {
                    return LyricsOutcome.Unavailable(
                        kind,
                        if (kind == "not_found") "No lyrics found for this song"
                        else "Lyrics search recently failed; ICE will retry later"
                    )
                }
            }
        }

        return try {
            val preferSynced = IcePrefs.lyricsPreferSynced(context)
            // 1) Exact signature match.
            val exact = try { lrcLib.findExact(query) } catch (e: LyricsProviderException) {
                if (e.kind == "rate_limited" || e.kind == "offline") throw e else null
            }
            if (exact != null && exact.usable) {
                val entity = exact.toEntity(query, preferSynced)
                if (persist) {
                    dao.saveLyrics(entity)
                    PermanentMusicMetadataManager.preserveLyricsAsync(
                        context, query.songId, query.title, query.artist,
                        query.album, query.durationMs, entity
                    )
                }
                IcePrefs.clearLyricsFailure(context, query.songId)
                return LyricsOutcome.Found(entity, fromCache = false)
            }
            // 2) Scored search.
            val candidates = lrcLib.search(query)
                .map {
                    it.copy(score = scoreCandidate(it, query.title, query.artist, query.album, query.durationMs, preferSynced))
                }
                .sortedByDescending { it.score }
            when {
                candidates.isEmpty() -> {
                    // Local sidecar as last resort in automatic mode.
                    local.findExact(query)?.let { candidate ->
                        val entity = candidate.toEntity(query, preferSynced)
                        if (persist) {
                    dao.saveLyrics(entity)
                    PermanentMusicMetadataManager.preserveLyricsAsync(
                        context, query.songId, query.title, query.artist,
                        query.album, query.durationMs, entity
                    )
                }
                        return LyricsOutcome.Found(entity, fromCache = false)
                    }
                    IcePrefs.setLyricsFailure(context, query.songId, "not_found")
                    LyricsOutcome.Unavailable("not_found", "No lyrics found for this song")
                }
                isConfidentMatch(candidates, query.title, query.artist) -> {
                    val entity = candidates.first().toEntity(query, preferSynced)
                    if (persist) {
                    dao.saveLyrics(entity)
                    PermanentMusicMetadataManager.preserveLyricsAsync(
                        context, query.songId, query.title, query.artist,
                        query.album, query.durationMs, entity
                    )
                }
                    IcePrefs.clearLyricsFailure(context, query.songId)
                    LyricsOutcome.Found(entity, fromCache = false)
                }
                else -> LyricsOutcome.Ambiguous(candidates.take(10))
            }
        } catch (e: LyricsProviderException) {
            IcePrefs.setLyricsFailure(context, query.songId, e.kind)
            LyricsOutcome.Unavailable(e.kind, e.message ?: "Lyrics search failed")
        } catch (e: Exception) {
            IcePrefs.setLyricsFailure(context, query.songId, "error")
            LyricsOutcome.Unavailable("error", "Lyrics search failed")
        }
    }

    /** Explicit candidate selection from the picker; always persisted. */
    suspend fun saveCandidate(context: Context, query: LyricsQuery, candidate: LyricsCandidate): LyricsEntity {
        val entity = candidate.toEntity(query, IcePrefs.lyricsPreferSynced(context))
        IceDatabase.get(context).dao().saveLyrics(entity)
        PermanentMusicMetadataManager.preserveLyricsAsync(
            context, query.songId, query.title, query.artist, query.album,
            query.durationMs, entity
        )
        IcePrefs.clearLyricsFailure(context, query.songId)
        return entity
    }

    /** Search only (for "find other versions"); does not touch the cache. */
    suspend fun searchCandidates(context: Context, query: LyricsQuery): List<LyricsCandidate> {
        if (!isOnline(context)) {
            throw LyricsProviderException("offline", "You're offline")
        }
        if (IcePrefs.lyricsWifiOnly(context) && !isWifi(context)) {
            throw LyricsProviderException("wifi_only", "Lyrics search is set to Wi-Fi only")
        }
        val preferSynced = IcePrefs.lyricsPreferSynced(context)
        return lrcLib.search(query)
            .map { it.copy(score = scoreCandidate(it, query.title, query.artist, query.album, query.durationMs, preferSynced)) }
            .sortedByDescending { it.score }
            .take(10)
    }

    suspend fun saveManual(context: Context, query: LyricsQuery, text: String): LyricsEntity {
        val synced = parseLyrics(text).isSynced()
        val entity = LyricsEntity(
            songId = query.songId, text = text, title = query.title, artist = query.artist,
            format = "manual", synced = synced, source = "manual",
            retrievedAt = System.currentTimeMillis()
        )
        IceDatabase.get(context).dao().saveLyrics(entity)
        PermanentMusicMetadataManager.preserveLyricsAsync(
            context, query.songId, query.title, query.artist, query.album,
            query.durationMs, entity
        )
        IcePrefs.clearLyricsFailure(context, query.songId)
        return entity
    }

    suspend fun setOffset(context: Context, songId: Long, offsetMs: Long) {
        val dao = IceDatabase.get(context).dao()
        val existing = dao.lyrics(songId) ?: return
        val updated = existing.copy(offsetMs = offsetMs.coerceIn(-15_000L, 15_000L))
        dao.saveLyrics(updated)
        PermanentMusicMetadataManager.preserveLyricsAsync(
            context, songId, existing.title, existing.artist, "", 0L, updated
        )
    }

    suspend fun deleteForSong(context: Context, songId: Long) {
        IceDatabase.get(context).dao().deleteLyrics(songId)
        IcePrefs.clearLyricsFailure(context, songId)
    }

    suspend fun clearCache(context: Context) {
        IceDatabase.get(context).dao().clearAllLyrics()
        IcePrefs.clearAllLyricsFailures(context)
    }

    suspend fun cacheCount(context: Context): Int = try {
        IceDatabase.get(context).dao().lyricsCount()
    } catch (_: Exception) { 0 }

    private fun LyricsCandidate.toEntity(query: LyricsQuery, preferSynced: Boolean): LyricsEntity {
        if (instrumental) {
            return LyricsEntity(
                songId = query.songId, text = "", title = title, artist = artist,
                format = "instrumental", synced = false, source = provider,
                providerId = providerId, retrievedAt = System.currentTimeMillis()
            )
        }
        val useSynced = when {
            preferSynced && hasSynced -> true
            !preferSynced && hasPlain -> false
            hasSynced -> true
            else -> false
        }
        val text = (if (useSynced) syncedLyrics else plainLyrics).orEmpty()
        // Validate synced text really parses as synced; otherwise store as plain.
        val reallySynced = useSynced && parseLyrics(text).isSynced()
        return LyricsEntity(
            songId = query.songId, text = text, title = title, artist = artist,
            format = if (reallySynced) "synced" else "plain",
            synced = reallySynced, source = provider, providerId = providerId,
            retrievedAt = System.currentTimeMillis()
        )
    }
}
