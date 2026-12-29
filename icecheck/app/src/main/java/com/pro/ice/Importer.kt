package com.pro.ice

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale

// ---------------------------------------------------------------------------
// YouTube link integration & universal media importer (v2.4).
//
// Rights boundary: ordinary YouTube content is metadata + official playback
// only. ICE never scrapes YouTube, extracts streams, or makes unauthorized
// offline copies. Downloading is enabled only for direct authorized media
// URLs / cloud files the user supplies with an explicit rights attestation,
// user-selected local files, and the existing licensed Discover providers.
// Metadata comes from YouTube's official oEmbed endpoint, plus the official
// YouTube Data API v3 when the user supplies their own key in Settings.
// ---------------------------------------------------------------------------

data class YouTubeLink(val videoId: String?, val playlistId: String?) {
    val isPlaylistOnly: Boolean get() = videoId == null && playlistId != null
    val watchUrl: String
        get() = when {
            videoId != null && playlistId != null ->
                "https://www.youtube.com/watch?v=$videoId&list=$playlistId"
            videoId != null -> "https://www.youtube.com/watch?v=$videoId"
            else -> "https://www.youtube.com/playlist?list=$playlistId"
        }
}

data class YouTubeMeta(
    val videoId: String,
    val title: String,
    val channel: String,
    val thumbnailUrl: String?,
    val durationMs: Long = 0L
)

enum class MediaKind { Audio, Video, Unsupported }

data class ProbeResult(
    val url: String,
    val finalUrl: String,
    val kind: MediaKind,
    val mimeType: String,
    val sizeBytes: Long,
    val fileName: String,
    val sourceLabel: String,
    val note: String? = null
)

object ImporterLogic {
    private val urlRegex = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val videoIdRegex = Regex("""^[A-Za-z0-9_-]{6,20}$""")
    private val playlistIdRegex = Regex("""^[A-Za-z0-9_-]{10,64}$""")

    val audioExtensions = setOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "flac", "wav")
    val videoExtensions = setOf("mp4", "mkv", "webm", "mov", "m4v")

    /** First http(s) URL inside shared text, trailing punctuation trimmed. */
    fun extractUrl(text: String): String? {
        val match = urlRegex.find(text.trim()) ?: return null
        return match.value.trimEnd('.', ',', ')', ']', '}', '!', '?', ';', ':')
            .ifBlank { null }
    }

    fun parseYouTube(raw: String): YouTubeLink? {
        val urlText = extractUrl(raw) ?: raw.trim()
        val uri = try {
            java.net.URI(urlText)
        } catch (_: Exception) {
            return null
        }
        val host = (uri.host ?: return null).lowercase(Locale.ROOT)
            .removePrefix("www.").removePrefix("m.")
        val segments = (uri.path ?: "").split('/').filter { it.isNotBlank() }
        val params = parseQuery(uri.rawQuery)
        val playlistId = params["list"]?.takeIf { playlistIdRegex.matches(it) }
        val videoId: String? = when {
            host == "youtu.be" -> segments.firstOrNull()
            host == "youtube.com" || host == "music.youtube.com" ||
                host == "youtube-nocookie.com" -> when (segments.firstOrNull()) {
                "watch" -> params["v"]
                "shorts", "live", "embed", "v", "clip" -> segments.getOrNull(1)
                else -> null
            }
            else -> null
        }?.takeIf { videoIdRegex.matches(it) }
        if (videoId == null && playlistId == null) return null
        // A playlist URL on a non-YouTube host is not a YouTube link.
        if (host != "youtu.be" && host != "youtube.com" &&
            host != "music.youtube.com" && host != "youtube-nocookie.com"
        ) return null
        return YouTubeLink(videoId, playlistId)
    }

    fun isTelegramPostLink(raw: String): Boolean {
        val urlText = extractUrl(raw) ?: return false
        val host = try {
            java.net.URI(urlText).host?.lowercase(Locale.ROOT)
        } catch (_: Exception) {
            null
        } ?: return false
        return host == "t.me" || host == "telegram.me" || host == "telegram.dog"
    }

    /** Google Drive share link -> direct download URL (public files only). */
    fun driveDirectUrl(raw: String): String? {
        val urlText = extractUrl(raw) ?: return null
        val uri = try { java.net.URI(urlText) } catch (_: Exception) { return null }
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (host != "drive.google.com" && host != "docs.google.com") return null
        val segments = (uri.path ?: "").split('/').filter { it.isNotBlank() }
        val id = when {
            segments.size >= 3 && segments[0] == "file" && segments[1] == "d" -> segments[2]
            else -> parseQuery(uri.rawQuery)["id"]
        }?.takeIf { it.isNotBlank() } ?: return null
        return "https://drive.google.com/uc?export=download&id=$id"
    }

    /** Dropbox share link -> direct download (dl=1), preserving rlkey etc. */
    fun dropboxDirectUrl(raw: String): String? {
        val urlText = extractUrl(raw) ?: return null
        val uri = try { java.net.URI(urlText) } catch (_: Exception) { return null }
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (!host.endsWith("dropbox.com")) return null
        val params = parseQuery(uri.rawQuery).toMutableMap()
        params["dl"] = "1"
        val query = params.entries.joinToString("&") {
            "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
        }
        return "https://$host${uri.path ?: ""}?$query"
    }

    fun sourceLabelFor(url: String): String {
        val host = try {
            java.net.URI(url).host?.lowercase(Locale.ROOT).orEmpty()
        } catch (_: Exception) {
            ""
        }
        return when {
            host.contains("drive.google") || host.contains("docs.google") -> "Google Drive"
            host.contains("dropbox") -> "Dropbox"
            host.contains("telegram") || host.contains("t.me") -> "Telegram file"
            else -> "Direct link"
        }
    }

    /** The URL actually probed/downloaded after cloud-link transforms. */
    fun resolveDownloadUrl(raw: String): String =
        driveDirectUrl(raw) ?: dropboxDirectUrl(raw) ?: (extractUrl(raw) ?: raw.trim())

    fun classify(mimeType: String?, fileNameOrUrl: String): MediaKind {
        val mime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val ext = extensionOf(fileNameOrUrl)
        return when {
            mime.startsWith("audio/") -> MediaKind.Audio
            mime.startsWith("video/") -> MediaKind.Video
            mime == "application/ogg" -> MediaKind.Audio
            // Generic binary: trust a known media extension.
            (mime.isBlank() || mime == "application/octet-stream" ||
                mime == "binary/octet-stream") && ext in audioExtensions -> MediaKind.Audio
            (mime.isBlank() || mime == "application/octet-stream" ||
                mime == "binary/octet-stream") && ext in videoExtensions -> MediaKind.Video
            else -> MediaKind.Unsupported
        }
    }

    fun extensionOf(nameOrUrl: String): String {
        val clean = nameOrUrl.substringBefore('?').substringBefore('#')
            .substringAfterLast('/')
        return clean.substringAfterLast('.', "").lowercase(Locale.ROOT)
    }

    fun extensionForMime(mimeType: String): String = when (
        mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
    ) {
        "audio/mpeg" -> "mp3"
        "audio/mp4", "audio/x-m4a" -> "m4a"
        "audio/aac" -> "aac"
        "audio/ogg", "application/ogg" -> "ogg"
        "audio/opus" -> "opus"
        "audio/flac", "audio/x-flac" -> "flac"
        "audio/wav", "audio/x-wav" -> "wav"
        "video/mp4" -> "mp4"
        "video/x-matroska" -> "mkv"
        "video/webm" -> "webm"
        "video/quicktime" -> "mov"
        else -> ""
    }

    /** Filename from a Content-Disposition header, if present. */
    fun fileNameFromDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val star = Regex("""filename\*\s*=\s*UTF-8''([^;]+)""", RegexOption.IGNORE_CASE)
            .find(header)?.groupValues?.get(1)
        if (!star.isNullOrBlank()) {
            return try {
                URLDecoder.decode(star.trim().trim('"'), "UTF-8")
            } catch (_: Exception) {
                star.trim().trim('"')
            }.ifBlank { null }
        }
        val plain = Regex("""filename\s*=\s*"?([^";]+)"?""", RegexOption.IGNORE_CASE)
            .find(header)?.groupValues?.get(1)
        return plain?.trim()?.ifBlank { null }
    }

    fun fileNameFor(url: String, disposition: String?, mimeType: String): String {
        val fromHeader = fileNameFromDisposition(disposition)
        val fromUrl = try {
            val path = java.net.URI(url).path.orEmpty()
            URLDecoder.decode(path.substringAfterLast('/'), "UTF-8")
        } catch (_: Exception) {
            ""
        }
        var name = (fromHeader ?: fromUrl).trim()
        if (name.isBlank() || !name.contains('.')) {
            val ext = extensionForMime(mimeType)
            name = (name.ifBlank { "imported-media" }) + if (ext.isNotBlank()) ".$ext" else ""
        }
        return DiscoveryLogic.sanitizeFileName(name.substringBeforeLast('.')) +
            "." + extensionOf(name).ifBlank { extensionForMime(mimeType).ifBlank { "bin" } }
    }

    /** Stable duplicate key for a user-supplied URL. */
    fun urlKey(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(url.trim().toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    /** Downloading user-supplied content requires explicit attestation. */
    fun canDownload(attested: Boolean, kind: MediaKind): Boolean =
        attested && kind != MediaKind.Unsupported

    fun parseOEmbed(json: String, videoId: String): YouTubeMeta? {
        val obj = try { JSONObject(json) } catch (_: Exception) { return null }
        val title = obj.optString("title").ifBlank { return null }
        return YouTubeMeta(
            videoId = videoId,
            title = title,
            channel = obj.optString("author_name").ifBlank { "YouTube" },
            thumbnailUrl = obj.optString("thumbnail_url").ifBlank { null }
        )
    }

    /** ISO-8601 duration from the Data API, e.g. PT4M13S, PT1H2M3S, P1DT2H. */
    fun parseIso8601DurationMs(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val match = Regex(
            """^P(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?)?$"""
        ).find(raw.trim()) ?: return 0L
        val days = match.groupValues[1].toLongOrNull() ?: 0L
        val hours = match.groupValues[2].toLongOrNull() ?: 0L
        val minutes = match.groupValues[3].toLongOrNull() ?: 0L
        val seconds = match.groupValues[4].toDoubleOrNull() ?: 0.0
        return (((days * 24 + hours) * 60 + minutes) * 60) * 1000L +
            (seconds * 1000).toLong()
    }

    fun parseDataApiVideo(json: String, videoId: String): YouTubeMeta? {
        val items = try {
            JSONObject(json).optJSONArray("items")
        } catch (_: Exception) {
            null
        } ?: return null
        val item = items.optJSONObject(0) ?: return null
        val snippet = item.optJSONObject("snippet")
        val thumbs = snippet?.optJSONObject("thumbnails")
        val thumb = listOf("high", "medium", "default")
            .firstNotNullOfOrNull { thumbs?.optJSONObject(it)?.optString("url")?.ifBlank { null } }
        return YouTubeMeta(
            videoId = videoId,
            title = snippet?.optString("title")?.ifBlank { null } ?: return null,
            channel = snippet.optString("channelTitle").ifBlank { "YouTube" },
            thumbnailUrl = thumb,
            durationMs = parseIso8601DurationMs(
                item.optJSONObject("contentDetails")?.optString("duration")
            )
        )
    }

    fun parsePlaylistItems(json: String): List<YouTubeMeta> {
        val items = try {
            JSONObject(json).optJSONArray("items")
        } catch (_: Exception) {
            null
        } ?: return emptyList()
        val result = mutableListOf<YouTubeMeta>()
        for (i in 0 until items.length()) {
            val snippet = items.optJSONObject(i)?.optJSONObject("snippet") ?: continue
            val videoId = snippet.optJSONObject("resourceId")
                ?.optString("videoId")?.ifBlank { null } ?: continue
            val title = snippet.optString("title").ifBlank { null } ?: continue
            if (title == "Private video" || title == "Deleted video") continue
            val thumbs = snippet.optJSONObject("thumbnails")
            val thumb = listOf("high", "medium", "default")
                .firstNotNullOfOrNull {
                    thumbs?.optJSONObject(it)?.optString("url")?.ifBlank { null }
                }
            result += YouTubeMeta(
                videoId = videoId,
                title = title,
                channel = snippet.optString("videoOwnerChannelTitle")
                    .ifBlank { snippet.optString("channelTitle") }
                    .ifBlank { "YouTube" },
                thumbnailUrl = thumb
            )
        }
        return result
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        return rawQuery.split('&').mapNotNull { pair ->
            val parts = pair.split('=', limit = 2)
            if (parts.isEmpty() || parts[0].isBlank()) null else {
                val key = try {
                    URLDecoder.decode(parts[0], "UTF-8")
                } catch (_: Exception) {
                    parts[0]
                }
                val value = try {
                    URLDecoder.decode(parts.getOrElse(1) { "" }, "UTF-8")
                } catch (_: Exception) {
                    parts.getOrElse(1) { "" }
                }
                key to value
            }
        }.toMap()
    }
}

/** Pending share-intent payload handed from MainActivity to the importer UI. */
object ImportIntake {
    data class Pending(val text: String?, val streamUri: String?)

    private val _pending = MutableStateFlow<Pending?>(null)
    val pending: StateFlow<Pending?> = _pending

    fun offer(text: String?, streamUri: String?) {
        if (text.isNullOrBlank() && streamUri.isNullOrBlank()) return
        _pending.value = Pending(text, streamUri)
    }

    fun consume(): Pending? {
        val value = _pending.value
        _pending.value = null
        return value
    }
}

private fun httpConnection(url: String, method: String = "GET"): HttpURLConnection =
    (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = method
        connectTimeout = 15_000
        readTimeout = 20_000
        instanceFollowRedirects = true
        setRequestProperty("User-Agent", "ICE/2.4 (Android music player; media importer)")
    }

private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

/** Official oEmbed metadata; Data API enriches duration when a key exists. */
suspend fun fetchYouTubeMeta(
    context: Context,
    link: YouTubeLink
): Result<YouTubeMeta> = withContext(Dispatchers.IO) {
    val videoId = link.videoId
        ?: return@withContext Result.failure(IllegalStateException("Playlist link"))
    val apiKey = IcePrefs.youtubeApiKey(context)
    if (apiKey.isNotBlank()) {
        try {
            val url = "https://www.googleapis.com/youtube/v3/videos" +
                "?part=snippet,contentDetails&id=${enc(videoId)}&key=${enc(apiKey)}"
            val conn = httpConnection(url)
            try {
                if (conn.responseCode in 200..299) {
                    val meta = ImporterLogic.parseDataApiVideo(
                        conn.inputStream.bufferedReader().readText(), videoId
                    )
                    if (meta != null) return@withContext Result.success(meta)
                }
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            // Fall through to oEmbed; the key may be invalid or quota-limited.
        }
    }
    try {
        val watch = "https://www.youtube.com/watch?v=$videoId"
        val conn = httpConnection(
            "https://www.youtube.com/oembed?url=${enc(watch)}&format=json"
        )
        try {
            when (val code = conn.responseCode) {
                in 200..299 -> {
                    val meta = ImporterLogic.parseOEmbed(
                        conn.inputStream.bufferedReader().readText(), videoId
                    )
                    if (meta != null) Result.success(meta) else Result.failure(
                        IllegalStateException("YouTube returned no metadata for this video")
                    )
                }
                401, 403 -> Result.failure(
                    IllegalStateException(
                        "This video is private or embedding is disabled, so YouTube " +
                            "will not share its metadata. You can still open it in YouTube."
                    )
                )
                404 -> Result.failure(
                    IllegalStateException("Video not found. It may have been removed.")
                )
                else -> Result.failure(
                    IllegalStateException("YouTube metadata request failed (HTTP $code)")
                )
            }
        } finally {
            conn.disconnect()
        }
    } catch (e: Exception) {
        Result.failure(
            IllegalStateException("Could not reach YouTube. Check your connection.")
        )
    }
}

suspend fun fetchPlaylistItems(
    context: Context,
    playlistId: String
): Result<List<YouTubeMeta>> = withContext(Dispatchers.IO) {
    val apiKey = IcePrefs.youtubeApiKey(context)
    if (apiKey.isBlank()) {
        return@withContext Result.failure(
            IllegalStateException(
                "Add your YouTube Data API key in Settings to list playlist items."
            )
        )
    }
    try {
        val url = "https://www.googleapis.com/youtube/v3/playlistItems" +
            "?part=snippet&maxResults=25&playlistId=${enc(playlistId)}&key=${enc(apiKey)}"
        val conn = httpConnection(url)
        try {
            if (conn.responseCode in 200..299) {
                Result.success(
                    ImporterLogic.parsePlaylistItems(
                        conn.inputStream.bufferedReader().readText()
                    )
                )
            } else {
                Result.failure(
                    IllegalStateException(
                        "Playlist request failed (HTTP ${conn.responseCode}). " +
                            "Check your API key."
                    )
                )
            }
        } finally {
            conn.disconnect()
        }
    } catch (_: Exception) {
        Result.failure(IllegalStateException("Could not reach YouTube."))
    }
}

/** HEAD (fallback ranged GET) probe of a user-supplied direct media URL. */
suspend fun probeMediaUrl(rawUrl: String): Result<ProbeResult> =
    withContext(Dispatchers.IO) {
        val url = ImporterLogic.resolveDownloadUrl(rawUrl)
        val source = ImporterLogic.sourceLabelFor(rawUrl)
        try {
            var conn = httpConnection(url, "HEAD")
            var code = conn.responseCode
            if (code == 405 || code == 403 || code == 501) {
                conn.disconnect()
                conn = httpConnection(url, "GET").apply {
                    setRequestProperty("Range", "bytes=0-0")
                }
                code = conn.responseCode
            }
            try {
                if (code !in 200..299) {
                    return@withContext Result.failure(
                        IllegalStateException(
                            when {
                                source == "Google Drive" ->
                                    "Google Drive refused the file (HTTP $code). " +
                                        "It must be shared as \"Anyone with the link\"."
                                code == 401 || code == 403 ->
                                    "The server requires sign-in or permission (HTTP $code). " +
                                        "ICE can only import files you can access directly."
                                code == 404 -> "File not found (HTTP 404)."
                                else -> "Server returned HTTP $code."
                            }
                        )
                    )
                }
                val mime = conn.contentType.orEmpty()
                val disposition = conn.getHeaderField("Content-Disposition")
                val fileName = ImporterLogic.fileNameFor(
                    conn.url?.toString() ?: url, disposition, mime
                )
                val kind = ImporterLogic.classify(mime, fileName)
                var size = conn.contentLengthLong
                if (code == 206) {
                    val range = conn.getHeaderField("Content-Range")
                    val total = range?.substringAfterLast('/')?.toLongOrNull()
                    if (total != null && total > 0) size = total
                }
                val note = when {
                    kind == MediaKind.Unsupported && mime.contains("text/html") ->
                        "That link opens a web page, not a media file. Paste a direct " +
                            "audio/video file link, or import a file you saved."
                    kind == MediaKind.Unsupported ->
                        "Unsupported file type (${mime.ifBlank { "unknown" }}). ICE imports " +
                            "MP3, M4A, AAC, OGG, Opus, FLAC, WAV, MP4, MKV, WebM and MOV."
                    else -> null
                }
                Result.success(
                    ProbeResult(
                        url = url,
                        finalUrl = conn.url?.toString() ?: url,
                        kind = kind,
                        mimeType = mime.substringBefore(';').trim(),
                        sizeBytes = if (size > 0) size else 0L,
                        fileName = fileName,
                        sourceLabel = source,
                        note = note
                    )
                )
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            Result.failure(
                IllegalStateException(
                    "Could not reach that link. Check the URL and your connection."
                )
            )
        }
    }

// ---------------------------------------------------------------------------
// Importer UI
// ---------------------------------------------------------------------------

private sealed interface ImportResult {
    data class YouTube(
        val link: YouTubeLink,
        val meta: YouTubeMeta?,
        val playlistItems: List<YouTubeMeta>,
        val error: String?
    ) : ImportResult

    data class Probed(val probe: ProbeResult, val linkedMeta: YouTubeMeta?) : ImportResult
    data class Notice(val title: String, val body: String) : ImportResult
}

@Composable
private fun RemoteThumb(url: String?, modifier: Modifier) {
    val tokens = LocalIce.current
    val bitmap by produceState<Bitmap?>(initialValue = null, url) {
        value = if (url.isNullOrBlank()) null else withContext(Dispatchers.IO) {
            try {
                val bytes = httpConnection(url).inputStream.use { it.readBytes() }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } catch (_: Exception) {
                null
            }
        }
    }
    Box(
        modifier
            .clip(RoundedCornerShape(tokens.radius(14.dp)))
            .background(Brush.verticalGradient(listOf(tokens.surfaceVariant, tokens.surface)))
            .border(1.dp, tokens.hairline, RoundedCornerShape(tokens.radius(14.dp))),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Icon(
                IceIcons.Note, contentDescription = null,
                tint = tokens.textTertiary, modifier = Modifier.size(30.dp)
            )
        }
    }
}

@Composable
private fun SourceBadge(label: String) {
    val tokens = LocalIce.current
    Box(
        Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(tokens.accent.copy(alpha = 0.16f))
            .border(1.dp, tokens.accent.copy(alpha = 0.4f), RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(label, style = IceType.caption, color = tokens.accent)
    }
}

@Composable
private fun ImportTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    onSubmit: () -> Unit
) {
    val tokens = LocalIce.current
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(tokens.radius(18.dp)),
        strong = true
    ) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            if (value.isEmpty()) {
                Text(
                    placeholder, style = IceType.body, color = tokens.textTertiary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = IceType.body.copy(color = tokens.textPrimary),
                cursorBrush = SolidColor(tokens.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { onSubmit() }),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
fun ImportScreen(
    onBack: () -> Unit,
    initialText: String? = null,
    initialStreamUri: String? = null
) {
    val context = LocalContext.current
    val tokens = LocalIce.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var input by remember { mutableStateOf(initialText.orEmpty()) }
    var authorizedUrl by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<ImportResult?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var attested by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(IcePrefs.importHistory(context)) }
    var showDownloads by remember { mutableStateOf(false) }
    var localProgress by remember { mutableStateOf<String?>(null) }
    var linkedMeta by remember { mutableStateOf<YouTubeMeta?>(null) }

    val tasks by DownloadStore.tasks.collectAsState()
    val videoDownloads = tasks.filter {
        it.kind == "video" && it.status == DownloadStatus.Completed
    }

    fun analyze(raw: String, linkMeta: YouTubeMeta? = null) {
        val text = raw.trim()
        if (text.isEmpty()) {
            status = "Paste a YouTube link or a direct media file link first"
            return
        }
        loading = true
        attested = false
        scope.launch {
            val yt = ImporterLogic.parseYouTube(text)
            when {
                yt != null && linkMeta == null -> {
                    val metaResult = if (yt.videoId != null) {
                        fetchYouTubeMeta(context, yt)
                    } else null
                    val playlist = if (yt.playlistId != null) {
                        fetchPlaylistItems(context, yt.playlistId).getOrDefault(emptyList())
                    } else emptyList()
                    result = ImportResult.YouTube(
                        link = yt,
                        meta = metaResult?.getOrNull(),
                        playlistItems = playlist,
                        error = metaResult?.exceptionOrNull()?.message
                    )
                    IcePrefs.addImportHistory(context, yt.watchUrl)
                }
                ImporterLogic.isTelegramPostLink(text) -> {
                    result = ImportResult.Notice(
                        "Telegram post link",
                        "Telegram post links are not direct files, so ICE cannot fetch " +
                            "the media from the post. In Telegram, save the audio or " +
                            "video to your device (or share the file itself to ICE), " +
                            "then import it as a local file below. Direct Telegram " +
                            "file URLs that point to the media itself also work."
                    )
                }
                else -> {
                    val probe = probeMediaUrl(text)
                    probe.fold(
                        onSuccess = { result = ImportResult.Probed(it, linkMeta) },
                        onFailure = {
                            result = ImportResult.Notice(
                                "Could not import that link",
                                it.message ?: "The link could not be read."
                            )
                        }
                    )
                    if (probe.isSuccess) {
                        IcePrefs.addImportHistory(
                            context, ImporterLogic.extractUrl(text) ?: text
                        )
                    }
                }
            }
            history = IcePrefs.importHistory(context)
            loading = false
        }
    }

    fun importLocal(uri: Uri, meta: YouTubeMeta?) {
        loading = true
        localProgress = "Reading file…"
        scope.launch {
            val message = withContext(Dispatchers.IO) {
                try {
                    val name = queryDisplayName(context, uri) ?: "imported-media"
                    val mime = context.contentResolver.getType(uri).orEmpty()
                    val kind = ImporterLogic.classify(mime, name)
                    if (kind == MediaKind.Unsupported) {
                        return@withContext "Unsupported file type. Choose an audio or video file."
                    }
                    val retriever = MediaMetadataRetriever()
                    var title = meta?.title.orEmpty()
                    var artist = meta?.channel.orEmpty()
                    var album = ""
                    var artwork: ByteArray? = null
                    try {
                        retriever.setDataSource(context, uri)
                        if (title.isBlank()) {
                            title = retriever.extractMetadata(
                                MediaMetadataRetriever.METADATA_KEY_TITLE
                            ).orEmpty()
                        }
                        if (artist.isBlank()) {
                            artist = retriever.extractMetadata(
                                MediaMetadataRetriever.METADATA_KEY_ARTIST
                            ).orEmpty()
                        }
                        album = retriever.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_ALBUM
                        ).orEmpty()
                        artwork = retriever.embeddedPicture
                    } catch (_: Exception) {
                    } finally {
                        try { retriever.release() } catch (_: Exception) {}
                    }
                    if (title.isBlank()) title = name.substringBeforeLast('.')
                    val ext = ImporterLogic.extensionOf(name)
                        .ifBlank { ImporterLogic.extensionForMime(mime) }
                    val fileName = DiscoveryLogic.sanitizeFileName(
                        if (kind == MediaKind.Audio && artist.isNotBlank()) {
                            "$artist - $title"
                        } else title
                    ) + "." + ext.ifBlank { if (kind == MediaKind.Video) "mp4" else "mp3" }
                    DownloadManager.importLocalFile(
                        context = context,
                        uri = uri,
                        kind = if (kind == MediaKind.Video) "video" else "audio",
                        title = title,
                        artist = artist,
                        album = album,
                        artworkBytes = artwork,
                        sourceLabel = if (meta != null) {
                            "YouTube (authorized file)"
                        } else "Local file",
                        fileName = fileName
                    ) { copied, total ->
                        localProgress = if (total > 0) {
                            "Copying ${DiscoveryLogic.formatBytes(copied)} of " +
                                DiscoveryLogic.formatBytes(total)
                        } else {
                            "Copying ${DiscoveryLogic.formatBytes(copied)}"
                        }
                    }
                } catch (e: Exception) {
                    "Import failed: ${e.message ?: "could not read file"}"
                }
            }
            status = message
            localProgress = null
            loading = false
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) importLocal(uri, linkedMeta)
    }

    LaunchedEffect(initialText, initialStreamUri) {
        DownloadStore.init(context)
        when {
            !initialStreamUri.isNullOrBlank() ->
                importLocal(Uri.parse(initialStreamUri), null)
            !initialText.isNullOrBlank() -> analyze(initialText)
        }
    }

    if (showDownloads) {
        DownloadManagerScreen(onBack = { showDownloads = false })
        return
    }

    Column(
        Modifier.fillMaxSize().statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 30.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 16.dp, top = 12.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GlassIconButton(IceIcons.ChevronLeft, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Import", style = IceType.screenTitle, color = tokens.textPrimary)
                Text(
                    "YouTube links, authorized files & local media",
                    style = IceType.metadata, color = tokens.textSecondary
                )
            }
            GlassIconButton(IceIcons.Download, "Download manager", { showDownloads = true })
        }

        Column(Modifier.padding(horizontal = 18.dp)) {
            ImportTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = "Paste a YouTube link, direct MP3/MP4 link, " +
                    "Google Drive or Dropbox file link…",
                onSubmit = { analyze(input) }
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IceButton(
                    "Analyze", onClick = { analyze(input) },
                    modifier = Modifier.weight(1f), enabled = !loading
                )
                IceButton(
                    "Paste", primary = false,
                    onClick = {
                        val clip = clipboard.getText()?.text.orEmpty()
                        if (clip.isNotBlank()) {
                            input = clip
                            analyze(clip)
                        } else {
                            status = "Clipboard is empty"
                        }
                    }
                )
            }
            Spacer(Modifier.height(8.dp))
            IceButton(
                "Import local audio or video file",
                primary = false,
                icon = IceIcons.Folder,
                onClick = {
                    linkedMeta = (result as? ImportResult.YouTube)?.meta
                    filePicker.launch(arrayOf("audio/*", "video/*"))
                },
                modifier = Modifier.fillMaxWidth()
            )

            if (history.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                SectionHeader("Recent links", actionLabel = "Clear", onAction = {
                    IcePrefs.clearImportHistory(context)
                    history = emptyList()
                })
                Spacer(Modifier.height(6.dp))
                history.take(5).forEach { entry ->
                    Text(
                        entry, style = IceType.metadata, color = tokens.accent,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth()
                            .clickable(role = Role.Button) {
                                input = entry
                                analyze(entry)
                            }
                            .padding(vertical = 5.dp)
                    )
                }
            }

            if (loading) {
                Spacer(Modifier.height(22.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        color = tokens.accent, modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        localProgress ?: "Checking link…",
                        style = IceType.body, color = tokens.textSecondary
                    )
                }
            }
            if (status != null) {
                Spacer(Modifier.height(14.dp))
                Text(status ?: "", style = IceType.label, color = tokens.accent)
            }

            when (val current = result) {
                null -> {
                    Spacer(Modifier.height(20.dp))
                    Text(
                        "Share a link to ICE from YouTube or any app and it will open " +
                            "here. YouTube content plays officially in YouTube; " +
                            "downloading is available for files you own or are " +
                            "licensed to download, direct authorized links, and " +
                            "local files.",
                        style = IceType.body, color = tokens.textSecondary
                    )
                }
                is ImportResult.Notice -> {
                    Spacer(Modifier.height(18.dp))
                    GlassSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(tokens.radius(22.dp))
                    ) {
                        Column(Modifier.padding(18.dp)) {
                            Text(
                                current.title, style = IceType.songTitle,
                                color = tokens.textPrimary
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                current.body, style = IceType.body,
                                color = tokens.textSecondary
                            )
                        }
                    }
                }
                is ImportResult.YouTube -> {
                    Spacer(Modifier.height(18.dp))
                    YouTubeCard(
                        current = current,
                        authorizedUrl = authorizedUrl,
                        onAuthorizedUrl = { authorizedUrl = it },
                        onAnalyzeAuthorized = {
                            linkedMeta = current.meta
                            analyze(authorizedUrl, current.meta)
                        },
                        onPickLocal = {
                            linkedMeta = current.meta
                            filePicker.launch(arrayOf("audio/*", "video/*"))
                        },
                        onOpenVideo = { meta ->
                            input = "https://www.youtube.com/watch?v=${meta.videoId}"
                            analyze(input)
                        },
                        onStatus = { status = it }
                    )
                }
                is ImportResult.Probed -> {
                    Spacer(Modifier.height(18.dp))
                    ProbeCard(
                        probe = current.probe,
                        linkedMeta = current.linkedMeta,
                        attested = attested,
                        onAttested = { attested = it },
                        onImport = {
                            val probe = current.probe
                            val meta = current.linkedMeta
                            val kind = if (probe.kind == MediaKind.Video) {
                                "video"
                            } else "audio"
                            val ext = ImporterLogic.extensionOf(probe.fileName)
                            val title = meta?.title
                                ?: probe.fileName.substringBeforeLast('.')
                            val artist = meta?.channel.orEmpty()
                            val fileName = if (meta != null) {
                                DiscoveryLogic.sanitizeFileName(
                                    if (kind == "audio" && artist.isNotBlank()) {
                                        "$artist - $title"
                                    } else title
                                ) + "." + ext
                            } else probe.fileName
                            status = DownloadManager.enqueueImport(
                                context = context,
                                url = probe.url,
                                kind = kind,
                                title = title,
                                artist = artist,
                                album = "",
                                artworkUrl = meta?.thumbnailUrl,
                                sourceLabel = if (meta != null) {
                                    "YouTube (authorized file)"
                                } else probe.sourceLabel,
                                fileName = fileName,
                                sizeBytes = probe.sizeBytes,
                                attested = attested
                            )
                        }
                    )
                }
            }

            if (videoDownloads.isNotEmpty()) {
                Spacer(Modifier.height(26.dp))
                SectionHeader("Video downloads")
                Spacer(Modifier.height(4.dp))
                Text(
                    "Saved to Movies/ICE, kept separate from your music library.",
                    style = IceType.metadata, color = tokens.textSecondary
                )
                Spacer(Modifier.height(10.dp))
                videoDownloads.forEach { task ->
                    VideoDownloadRow(task) { status = it }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

@Composable
private fun YouTubeCard(
    current: ImportResult.YouTube,
    authorizedUrl: String,
    onAuthorizedUrl: (String) -> Unit,
    onAnalyzeAuthorized: () -> Unit,
    onPickLocal: () -> Unit,
    onOpenVideo: (YouTubeMeta) -> Unit,
    onStatus: (String) -> Unit
) {
    val context = LocalContext.current
    val tokens = LocalIce.current
    val clipboard = LocalClipboardManager.current
    val meta = current.meta
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(tokens.radius(24.dp)),
        strong = true
    ) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SourceBadge("YouTube")
                Spacer(Modifier.width(8.dp))
                Text(
                    current.link.videoId?.let { "Video ID $it" }
                        ?: "Playlist ${current.link.playlistId.orEmpty()}",
                    style = IceType.caption, color = tokens.textTertiary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(14.dp))
            if (meta != null) {
                RemoteThumb(
                    meta.thumbnailUrl,
                    Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                )
                Spacer(Modifier.height(14.dp))
                Text(meta.title, style = IceType.songTitle, color = tokens.textPrimary)
                Spacer(Modifier.height(3.dp))
                Text(
                    buildString {
                        append(meta.channel)
                        if (meta.durationMs > 0) {
                            append(" · ")
                            append(DiscoveryLogic.formatDuration(meta.durationMs))
                        }
                    },
                    style = IceType.metadata, color = tokens.textSecondary
                )
                if (meta.durationMs <= 0) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "Duration unavailable without a YouTube Data API key " +
                            "(Settings → Downloads).",
                        style = IceType.caption, color = tokens.textTertiary
                    )
                }
            } else {
                Text(
                    current.error ?: "Metadata unavailable for this link.",
                    style = IceType.body, color = tokens.textSecondary
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IceButton(
                    "Play in YouTube",
                    icon = IceIcons.Play,
                    onClick = { openExternal(context, current.link.watchUrl) },
                    modifier = Modifier.weight(1f)
                )
                IceButton(
                    "Copy link", primary = false, icon = IceIcons.Copy,
                    onClick = {
                        clipboard.setText(AnnotatedString(current.link.watchUrl))
                        onStatus("Link copied")
                    }
                )
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "Download from YouTube",
                style = IceType.bodyMedium, color = tokens.textPrimary
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "ICE does not extract audio or video from YouTube or create offline " +
                    "copies of ordinary YouTube content. If this is your own or " +
                    "licensed content, import the authorized file below and ICE " +
                    "will attach this title, channel and thumbnail.",
                style = IceType.metadata, color = tokens.textSecondary
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IceButton(
                    "Audio (MP3)", onClick = {}, enabled = false,
                    modifier = Modifier.weight(1f)
                )
                IceButton(
                    "Video (MP4)", onClick = {}, enabled = false,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(14.dp))
            ImportTextField(
                value = authorizedUrl,
                onValueChange = onAuthorizedUrl,
                placeholder = "Authorized direct download URL for this content…",
                onSubmit = onAnalyzeAuthorized
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IceButton(
                    "Import authorized file instead",
                    onClick = onAnalyzeAuthorized,
                    modifier = Modifier.weight(1f)
                )
                IceButton("Local file", primary = false, onClick = onPickLocal)
            }
            if (current.playlistItems.isNotEmpty()) {
                Spacer(Modifier.height(18.dp))
                Text(
                    "Playlist items",
                    style = IceType.bodyMedium, color = tokens.textPrimary
                )
                Spacer(Modifier.height(8.dp))
                current.playlistItems.forEach { item ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable(role = Role.Button) { onOpenVideo(item) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RemoteThumb(item.thumbnailUrl, Modifier.size(72.dp, 44.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                item.title, style = IceType.body,
                                color = tokens.textPrimary,
                                maxLines = 2, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                item.channel, style = IceType.metadata,
                                color = tokens.textSecondary, maxLines = 1
                            )
                        }
                        Icon(
                            IceIcons.ChevronRight, contentDescription = null,
                            tint = tokens.textTertiary, modifier = Modifier.size(18.dp)
                        )
                    }
                }
            } else if (current.link.playlistId != null) {
                Spacer(Modifier.height(12.dp))
                Text(
                    "Playlist ${current.link.playlistId}. Add your YouTube Data API " +
                        "key in Settings → Downloads to list its items here, or open " +
                        "it in YouTube.",
                    style = IceType.metadata, color = tokens.textSecondary
                )
            }
        }
    }
}

@Composable
private fun ProbeCard(
    probe: ProbeResult,
    linkedMeta: YouTubeMeta?,
    attested: Boolean,
    onAttested: (Boolean) -> Unit,
    onImport: () -> Unit
) {
    val tokens = LocalIce.current
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(tokens.radius(24.dp)),
        strong = true
    ) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SourceBadge(probe.sourceLabel)
                Spacer(Modifier.width(8.dp))
                SourceBadge(
                    when (probe.kind) {
                        MediaKind.Audio -> "Audio"
                        MediaKind.Video -> "Video"
                        MediaKind.Unsupported -> "Unsupported"
                    }
                )
            }
            Spacer(Modifier.height(14.dp))
            if (linkedMeta?.thumbnailUrl != null) {
                RemoteThumb(
                    linkedMeta.thumbnailUrl,
                    Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                )
                Spacer(Modifier.height(14.dp))
            }
            Text(
                linkedMeta?.title ?: probe.fileName,
                style = IceType.songTitle, color = tokens.textPrimary
            )
            Spacer(Modifier.height(4.dp))
            Text(
                buildString {
                    if (!linkedMeta?.channel.isNullOrBlank()) {
                        append(linkedMeta?.channel).append(" · ")
                    }
                    append(probe.fileName)
                    append(" · ")
                    append(
                        ImporterLogic.extensionOf(probe.fileName).uppercase(Locale.ROOT)
                    )
                    if (probe.mimeType.isNotBlank()) append(" (${probe.mimeType})")
                    if (probe.sizeBytes > 0) {
                        append(" · ").append(DiscoveryLogic.formatBytes(probe.sizeBytes))
                    } else {
                        append(" · size unknown")
                    }
                },
                style = IceType.metadata, color = tokens.textSecondary
            )
            if (probe.note != null) {
                Spacer(Modifier.height(8.dp))
                Text(probe.note, style = IceType.body, color = tokens.textSecondary)
            }
            if (probe.kind != MediaKind.Unsupported) {
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(role = Role.Checkbox) { onAttested(!attested) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = attested,
                        onCheckedChange = onAttested,
                        colors = CheckboxDefaults.colors(
                            checkedColor = tokens.accent,
                            checkmarkColor = tokens.onAccent,
                            uncheckedColor = tokens.textSecondary
                        )
                    )
                    Text(
                        "I own this content or have permission to download it",
                        style = IceType.body, color = tokens.textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(8.dp))
                IceButton(
                    if (probe.kind == MediaKind.Video) {
                        "Download video to Movies/ICE"
                    } else {
                        "Download audio to library"
                    },
                    icon = IceIcons.Download,
                    onClick = onImport,
                    enabled = ImporterLogic.canDownload(attested, probe.kind),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "Actual source format and size shown above; ICE does not " +
                        "convert or invent quality options. Progress, pause and " +
                        "retry live in the download manager.",
                    style = IceType.caption, color = tokens.textTertiary
                )
            }
        }
    }
}

@Composable
private fun VideoDownloadRow(task: DownloadTask, onStatus: (String) -> Unit) {
    val context = LocalContext.current
    val tokens = LocalIce.current
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(tokens.radius(20.dp))
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RemoteThumb(task.artworkUrl, Modifier.size(84.dp, 52.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        task.title, style = IceType.songTitle, color = tokens.textPrimary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        listOf(
                            task.sourceLabel.ifBlank { task.providerName },
                            DiscoveryLogic.formatBytes(task.totalBytes),
                            "Movies/ICE"
                        ).filter { it.isNotBlank() }.joinToString(" · "),
                        style = IceType.metadata, color = tokens.textSecondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IceChip("Play", selected = false, icon = IceIcons.Play, onClick = {
                    val uri = task.localUri?.let { Uri.parse(it) }
                    if (uri == null) {
                        onStatus("Video file location unavailable")
                    } else {
                        try {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(uri, "video/*")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                            )
                        } catch (_: Exception) {
                            onStatus("No video player found on this device")
                        }
                    }
                })
                IceChip("Share", selected = false, icon = IceIcons.Share, onClick = {
                    val uri = task.localUri?.let { Uri.parse(it) }
                    if (uri != null) {
                        try {
                            context.startActivity(
                                Intent.createChooser(
                                    Intent(Intent.ACTION_SEND).apply {
                                        type = "video/*"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    },
                                    "Share video"
                                )
                            )
                        } catch (_: Exception) {
                            onStatus("Sharing is unavailable")
                        }
                    }
                })
                IceChip("Delete", selected = false, icon = IceIcons.Trash, onClick = {
                    val deleted = DownloadManager.deleteImport(context, task)
                    onStatus(
                        if (deleted) "Video deleted"
                        else "Removed from ICE; file may remain in Movies/ICE"
                    )
                })
            }
        }
    }
}

private fun openExternal(context: Context, url: String) {
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (_: Exception) {}
}

private fun queryDisplayName(context: Context, uri: Uri): String? = try {
    context.contentResolver.query(
        uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
    )?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    } ?: uri.lastPathSegment
} catch (_: Exception) {
    uri.lastPathSegment
}
