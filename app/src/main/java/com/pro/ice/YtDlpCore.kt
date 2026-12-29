package com.pro.ice

import org.json.JSONObject
import java.util.Locale

/** Pure (Android-free) parsing for the yt-dlp integration. */
object YtDlpCore {
    const val PROVIDER_ID = "youtube"
    const val PROVIDER_NAME = "YouTube"

    private val videoId = Regex("[A-Za-z0-9_-]{11}")

    fun watchUrl(id: String): String = "https://www.youtube.com/watch?v=$id"

    fun thumbnailUrl(id: String): String = "https://i.ytimg.com/vi/$id/mqdefault.jpg"

    /** Parses `--flat-playlist --dump-single-json` search output, keeping its order. */
    fun parseSearch(json: String): List<OnlineTrack> {
        // Warnings may precede the JSON document; start at the first brace.
        val start = json.indexOf('{')
        if (start < 0) return emptyList()
        val entries = JSONObject(json.substring(start)).optJSONArray("entries") ?: return emptyList()
        return (0 until entries.length()).mapNotNull { i ->
            entries.optJSONObject(i)?.let(::toTrack)
        }.distinctBy { it.trackId }
    }


    /** Generic yt-dlp flat-playlist parser for non-YouTube extractors. */
    fun parseExtractorSearch(
        json: String,
        providerId: String,
        providerName: String
    ): List<OnlineTrack> {
        val start = json.indexOf('{')
        if (start < 0) return emptyList()
        val entries = runCatching { JSONObject(json.substring(start)).optJSONArray("entries") }
            .getOrNull() ?: return emptyList()
        return (0 until entries.length()).mapNotNull { index ->
            val item = entries.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val title = item.optString("title").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val url = item.optString("webpage_url").ifBlank {
                item.optString("original_url").ifBlank { item.optString("url") }
            }.takeIf { it.startsWith("http") } ?: return@mapNotNull null
            val artist = item.optString("uploader").ifBlank {
                item.optString("channel").ifBlank { "Unknown artist" }
            }
            OnlineTrack(
                providerId = providerId,
                providerName = providerName,
                trackId = id,
                title = title,
                artist = artist,
                album = "",
                durationMs = (item.optDouble("duration", 0.0).takeIf { it.isFinite() } ?: 0.0)
                    .times(1000).toLong(),
                artworkUrl = item.optString("thumbnail").takeIf { it.startsWith("https://") },
                previewUrl = null,
                downloadUrl = url,
                licenseName = "Source terms apply",
                licenseUrl = null,
                sourceUrl = url,
                genre = "",
                sizeBytes = 0L
            )
        }.distinctBy { it.trackId }
    }

    private fun toTrack(entry: JSONObject): OnlineTrack? {
        val id = entry.text("id")
        if (!videoId.matches(id)) return null // channels and playlists
        val rawTitle = entry.text("title")
        if (rawTitle.isEmpty() || rawTitle == "[Private video]" || rawTitle == "[Deleted video]") {
            return null
        }
        val live = entry.text("live_status")
        if (live == "is_live" || live == "is_upcoming") return null
        val channel = entry.text("channel").ifEmpty { entry.text("uploader") }
        val (artist, title) = splitArtistTitle(rawTitle, channel)
        return OnlineTrack(
            providerId = PROVIDER_ID,
            providerName = PROVIDER_NAME,
            trackId = id,
            title = title,
            artist = artist,
            album = PROVIDER_NAME,
            durationMs = (entry.optDouble("duration", 0.0).takeIf { !it.isNaN() } ?: 0.0)
                .times(1000).toLong(),
            artworkUrl = thumbnailUrl(id),
            previewUrl = null, // resolved on demand
            downloadUrl = watchUrl(id),
            licenseName = "YouTube",
            licenseUrl = null,
            sourceUrl = watchUrl(id),
            genre = "",
            sizeBytes = 0L
        )
    }

    private fun JSONObject.text(name: String): String =
        if (isNull(name)) "" else optString(name).trim()

    private val videoNoise = Regex(
        "\\s*[\\(\\[]\\s*(official\\s*)?(music\\s*|lyrics?\\s*)?" +
            "(video|audio|visuali[sz]er|lyrics?|mv)\\s*[\\)\\]]",
        RegexOption.IGNORE_CASE
    )

    /** "Artist - Song (Official Video)" -> Artist / Song; otherwise the channel name. */
    fun splitArtistTitle(rawTitle: String, channel: String): Pair<String, String> {
        val cleaned = rawTitle.replace(videoNoise, "").trim().ifEmpty { rawTitle.trim() }
        val owner = channel.removeSuffix(" - Topic").removeSuffix("VEVO").trim()
            .ifEmpty { "Unknown artist" }
        if (channel.endsWith(" - Topic")) return owner to cleaned
        val parts = cleaned.split(Regex("\\s+[-–—]\\s+"), limit = 2)
        return if (parts.size == 2 && parts.all { it.isNotBlank() }) {
            parts[0].trim() to parts[1].trim()
        } else owner to cleaned
    }

    private val sizeInLine = Regex("of\\s+~?\\s*([0-9]+(?:\\.[0-9]+)?)\\s*([KMG])iB")

    /** Total size from a "[download]  4.0% of 3.45MiB at ..." line, or 0. */
    fun totalBytes(line: String): Long {
        val match = sizeInLine.find(line) ?: return 0L
        val unit = when (match.groupValues[2].uppercase(Locale.ROOT)) {
            "K" -> 1024.0
            "M" -> 1024.0 * 1024
            else -> 1024.0 * 1024 * 1024
        }
        return (match.groupValues[1].toDouble() * unit).toLong()
    }

    /** ffmpeg tag arguments, quoted for yt-dlp's shlex splitting. */
    fun metadataArgs(title: String, artist: String, album: String): String =
        "Metadata+ffmpeg_o:" + listOf("title" to title, "artist" to artist, "album" to album)
            .joinToString(" ") { (key, value) -> "-metadata " + shellQuote("$key=$value") }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"
}
