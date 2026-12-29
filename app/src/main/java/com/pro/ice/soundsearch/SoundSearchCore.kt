package com.pro.ice.soundsearch

import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-JVM core for ICE Sound Search: provider result types, ACRCloud
 * signing/response parsing, the normalized proxy contract, WAV encoding,
 * pre-flight audio validation, provider selection and library matching.
 *
 * No Android APIs are used here (org.json, javax.crypto and
 * java.util.Base64 only; the latter needs API 26+, which is ICE's minSdk),
 * so everything is unit-testable on the host JVM. Networking, recording
 * and credential storage live in the Android layer that calls this.
 */

enum class RecognitionMode { Nearby, Hum }

enum class ProviderId { AcrCloud, ShazamKit, Proxy }

enum class ProviderStatus {
    NotConfigured, ConfiguredUnverified, Connected, AuthError, QuotaExhausted, Unavailable
}

enum class RecognitionFailureKind {
    NoInternet, Auth, Quota, RateLimit, InvalidAudio, ProviderDown, NotConfigured, Unknown
}

data class RecognitionCandidate(
    val title: String,
    val artist: String,
    val album: String = "",
    val releaseDate: String? = null,
    val artworkUrl: String? = null,
    /** Provider score as reported (ACRCloud reports 0–100); null if absent. */
    val confidence: Double? = null,
    val provider: String = "ACRCloud",
    val externalIds: Map<String, String> = emptyMap(),
    val links: Map<String, String> = emptyMap(),
    val durationMs: Long? = null,
)

sealed interface RecognitionResult {
    data class Success(val candidates: List<RecognitionCandidate>) : RecognitionResult
    data class NoMatch(val message: String) : RecognitionResult
    data class Failure(val kind: RecognitionFailureKind, val message: String) : RecognitionResult
}

object AcrCloudCore {

    /**
     * ACRCloud request signature: Base64(HMAC-SHA1(secret,
     * "POST\n/v1/identify\n{accessKey}\naudio\n1\n{timestampSeconds}")).
     */
    fun signature(accessKey: String, accessSecret: String, timestampSeconds: Long): String {
        val stringToSign = "POST\n/v1/identify\n$accessKey\naudio\n1\n$timestampSeconds"
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(accessSecret.toByteArray(Charsets.UTF_8), "HmacSHA1"))
        val digest = mac.doFinal(stringToSign.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(digest)
    }

    /**
     * Parses an ACRCloud /v1/identify response.
     *
     * [RecognitionMode.Nearby] reads metadata.music[] only and
     * [RecognitionMode.Hum] reads metadata.humming[] only — the two are
     * never mixed, so a humming query can never surface an ambient-music
     * result (or vice versa).
     */
    fun parseResponse(json: String, mode: RecognitionMode): RecognitionResult {
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            return RecognitionResult.Failure(
                RecognitionFailureKind.Unknown, "Could not read the recognition response."
            )
        }
        val status = root.optJSONObject("status")
        val code = status?.optInt("code", -1) ?: -1
        val msg = status?.optString("msg", "")?.trim().orEmpty()

        if (code == 1001) {
            return RecognitionResult.NoMatch(msg.ifBlank { "No match found." })
        }
        if (code != 0) {
            val kind = classify(code, msg)
            return RecognitionResult.Failure(kind, msg.ifBlank { defaultMessage(kind) })
        }

        val metadata = root.optJSONObject("metadata")
        val key = if (mode == RecognitionMode.Hum) "humming" else "music"
        val items = metadata?.optJSONArray(key)
        if (items == null || items.length() == 0) {
            return RecognitionResult.NoMatch("No match found.")
        }
        val candidates = ArrayList<RecognitionCandidate>(items.length())
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            parseCandidate(item)?.let { candidates.add(it) }
        }
        return if (candidates.isEmpty()) {
            RecognitionResult.NoMatch("No match found.")
        } else {
            RecognitionResult.Success(candidates)
        }
    }

    /** Provider health implied by a recognition attempt's outcome. */
    fun statusFor(result: RecognitionResult): ProviderStatus = when (result) {
        is RecognitionResult.Success, is RecognitionResult.NoMatch -> ProviderStatus.Connected
        is RecognitionResult.Failure -> when (result.kind) {
            RecognitionFailureKind.Auth -> ProviderStatus.AuthError
            RecognitionFailureKind.Quota -> ProviderStatus.QuotaExhausted
            else -> ProviderStatus.Unavailable
        }
    }

    /**
     * Parses the normalized proxy contract:
     *   {"candidates":[{title, artist, album, releaseDate, artworkUrl,
     *     confidence, provider, externalIds:{}, links:{}, durationMs}]}
     * or
     *   {"error":{"kind":"auth|quota|rate_limit|invalid_audio|
     *     provider_down|no_match","message":"..."}}
     * An empty candidate list is a NoMatch.
     */
    fun parseProxyResponse(json: String): RecognitionResult {
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            return RecognitionResult.Failure(
                RecognitionFailureKind.Unknown, "Could not read the recognition response."
            )
        }
        root.optJSONObject("error")?.let { error ->
            val message = error.optString("message", "").trim()
            return when (error.optString("kind", "").trim().lowercase()) {
                "no_match", "nomatch", "no-match" ->
                    RecognitionResult.NoMatch(message.ifBlank { "No match found." })
                "auth" -> failure(RecognitionFailureKind.Auth, message)
                "quota" -> failure(RecognitionFailureKind.Quota, message)
                "rate_limit", "ratelimit", "rate-limit" ->
                    failure(RecognitionFailureKind.RateLimit, message)
                "invalid_audio", "invalidaudio" ->
                    failure(RecognitionFailureKind.InvalidAudio, message)
                "provider_down", "providerdown", "unavailable" ->
                    failure(RecognitionFailureKind.ProviderDown, message)
                "no_internet", "nointernet", "offline" ->
                    failure(RecognitionFailureKind.NoInternet, message)
                "not_configured", "notconfigured" ->
                    failure(RecognitionFailureKind.NotConfigured, message)
                else -> failure(RecognitionFailureKind.Unknown, message)
            }
        }
        val items = root.optJSONArray("candidates")
            ?: return RecognitionResult.Failure(
                RecognitionFailureKind.Unknown, "Could not read the recognition response."
            )
        val candidates = ArrayList<RecognitionCandidate>(items.length())
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val title = item.optString("title", "").trim()
            if (title.isBlank()) continue
            candidates.add(
                RecognitionCandidate(
                    title = title,
                    artist = item.optString("artist", "").trim(),
                    album = item.optString("album", "").trim(),
                    releaseDate = item.optString("releaseDate", "").trim().ifBlank { null },
                    artworkUrl = item.optString("artworkUrl", "").trim().ifBlank { null },
                    confidence = if (item.has("confidence") && !item.isNull("confidence")) {
                        item.optDouble("confidence")
                    } else null,
                    provider = item.optString("provider", "").trim().ifBlank { "Proxy" },
                    externalIds = stringMap(item.optJSONObject("externalIds")),
                    links = stringMap(item.optJSONObject("links")),
                    durationMs = if (item.has("durationMs") && !item.isNull("durationMs")) {
                        item.optLong("durationMs")
                    } else null,
                )
            )
        }
        return if (candidates.isEmpty()) {
            RecognitionResult.NoMatch("No match found.")
        } else {
            RecognitionResult.Success(candidates)
        }
    }

    private fun failure(kind: RecognitionFailureKind, message: String) =
        RecognitionResult.Failure(kind, message.ifBlank { defaultMessage(kind) })

    private fun defaultMessage(kind: RecognitionFailureKind): String = when (kind) {
        RecognitionFailureKind.NoInternet -> "No internet connection."
        RecognitionFailureKind.Auth -> "The recognition provider rejected the credentials."
        RecognitionFailureKind.Quota -> "The recognition quota has been used up."
        RecognitionFailureKind.RateLimit -> "Too many requests — wait a moment and try again."
        RecognitionFailureKind.InvalidAudio -> "That audio could not be analyzed. Try again closer to the music."
        RecognitionFailureKind.ProviderDown -> "The recognition service is unavailable right now."
        RecognitionFailureKind.NotConfigured -> "No recognition provider is set up yet."
        RecognitionFailureKind.Unknown -> "Recognition failed. Try again."
    }

    /**
     * Classifies a non-zero ACRCloud status by message keywords first
     * (rate-limit before quota, since "rate limit" contains "limit"),
     * then by well-known codes: 2004 fingerprint failure, 3001 invalid
     * access key, 3003 limit exceeded, 3014 invalid signature,
     * 3015 QPS limit.
     */
    private fun classify(code: Int, msg: String): RecognitionFailureKind {
        val m = msg.lowercase()
        return when {
            "rate limit" in m || "too many" in m || "qps" in m -> RecognitionFailureKind.RateLimit
            "quota" in m || "limit" in m -> RecognitionFailureKind.Quota
            "signature" in m || "access" in m || "auth" in m || "invalid key" in m ||
                "unauthorized" in m || "credential" in m -> RecognitionFailureKind.Auth
            "decode" in m || "fingerprint" in m || "invalid audio" in m ||
                "invalid sample" in m -> RecognitionFailureKind.InvalidAudio
            code == 2004 -> RecognitionFailureKind.InvalidAudio
            code == 3001 || code == 3014 -> RecognitionFailureKind.Auth
            code == 3003 -> RecognitionFailureKind.Quota
            code == 3015 -> RecognitionFailureKind.RateLimit
            "unavailable" in m || "internal" in m || "server" in m ||
                "timeout" in m || "maintenance" in m || code >= 5000 ->
                RecognitionFailureKind.ProviderDown
            else -> RecognitionFailureKind.Unknown
        }
    }

    private fun parseCandidate(item: JSONObject): RecognitionCandidate? {
        val title = item.optString("title", "").trim()
        if (title.isBlank()) return null

        val artist = when (val artists = item.opt("artists")) {
            is JSONArray -> (0 until artists.length()).mapNotNull { i ->
                when (val entry = artists.opt(i)) {
                    is JSONObject -> entry.optString("name", "").trim().ifBlank { null }
                    is String -> entry.trim().ifBlank { null }
                    else -> null
                }
            }.joinToString(", ")
            is String -> artists.trim()
            else -> item.optString("artist", "").trim()
        }

        val albumObj = item.optJSONObject("album")
        val album = albumObj?.optString("name", "")?.trim()
            ?: item.optString("album", "").trim()

        val confidence = when {
            item.has("score") && !item.isNull("score") -> item.optDouble("score")
            item.has("humming_score") && !item.isNull("humming_score") ->
                item.optDouble("humming_score")
            else -> null
        }

        val externalIds = LinkedHashMap<String, String>()
        val links = LinkedHashMap<String, String>()

        // external_ids: isrc / upc (and, defensively, flat service ids).
        item.optJSONObject("external_ids")?.let { ids ->
            for (key in listOf("isrc", "upc")) {
                ids.optString(key, "").trim().ifBlank { null }?.let { externalIds[key] = it }
            }
            ids.optString("spotify", "").trim().ifBlank { null }
                ?.let { externalIds["spotify"] = it }
            ids.optString("youtube", "").trim().ifBlank { null }
                ?.let { externalIds["youtube"] = it }
            ids.optString("deezer", "").trim().ifBlank { null }
                ?.let { externalIds["deezer"] = it }
        }

        // external_metadata: per-service nested ids.
        val meta = item.optJSONObject("external_metadata")
        if (meta != null) {
            meta.optJSONObject("spotify")?.optJSONObject("track")
                ?.optString("id", "")?.trim()?.ifBlank { null }
                ?.let { externalIds["spotify"] = it }
            meta.optJSONObject("youtube")?.optString("vid", "")?.trim()?.ifBlank { null }
                ?.let { externalIds["youtube"] = it }
            meta.optJSONObject("deezer")?.optJSONObject("track")
                ?.optString("id", "")?.trim()?.ifBlank { null }
                ?.let { externalIds["deezer"] = it }
            // Apple Music appears under a few spellings; take a URL if one
            // is given, otherwise an id we can build a song link from.
            val apple = meta.optJSONObject("apple_music")
                ?: meta.optJSONObject("applemusic")
                ?: meta.optJSONObject("itunes")
            if (apple != null) {
                val url = apple.optString("url", "").trim()
                val id = apple.optJSONObject("track")?.optString("id", "")?.trim()
                    ?: apple.optString("id", "").trim()
                if (id.isNotBlank()) externalIds["apple_music"] = id
                if (url.isNotBlank()) links["apple_music"] = url
                else if (id.isNotBlank()) links["apple_music"] = "https://music.apple.com/us/song/$id"
            }
        }

        externalIds["spotify"]?.let { links["spotify"] = "https://open.spotify.com/track/$it" }
        externalIds["youtube"]?.let { links["youtube"] = "https://www.youtube.com/watch?v=$it" }
        externalIds["deezer"]?.let { links["deezer"] = "https://www.deezer.com/track/$it" }

        return RecognitionCandidate(
            title = title,
            artist = artist,
            album = album,
            releaseDate = item.optString("release_date", "").trim().ifBlank { null },
            artworkUrl = artworkUrl(item, albumObj),
            confidence = confidence,
            provider = "ACRCloud",
            externalIds = externalIds,
            links = links,
            durationMs = if (item.has("duration_ms") && !item.isNull("duration_ms")) {
                item.optLong("duration_ms")
            } else null,
        )
    }

    /** Defensive artwork lookup across the field spellings ACRCloud uses. */
    private fun artworkUrl(item: JSONObject, albumObj: JSONObject?): String? {
        val direct = listOf(
            albumObj?.optString("cover", ""),
            albumObj?.optString("image_url", ""),
            albumObj?.optString("cover_url", ""),
            item.optString("cover", ""),
            item.optString("image_url", ""),
            item.optString("cover_url", ""),
            item.optString("artwork_url", ""),
        )
        for (value in direct) {
            val trimmed = value?.trim().orEmpty()
            if (trimmed.isNotBlank()) return trimmed
        }
        // album.images may be an array of URL strings or {url} objects,
        // or a single object with a url field.
        when (val images = albumObj?.opt("images")) {
            is JSONArray -> for (i in 0 until images.length()) {
                when (val entry = images.opt(i)) {
                    is String -> if (entry.isNotBlank()) return entry.trim()
                    is JSONObject -> entry.optString("url", "").trim()
                        .ifBlank { null }?.let { return it }
                }
            }
            is JSONObject -> images.optString("url", "").trim()
                .ifBlank { null }?.let { return it }
            is String -> if (images.isNotBlank()) return images.trim()
        }
        return null
    }

    private fun stringMap(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val map = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next() as? String ?: continue
            if (obj.isNull(key)) continue
            val value = obj.opt(key)?.toString()?.trim().orEmpty()
            if (value.isNotBlank()) map[key] = value
        }
        return map
    }
}

/** Encodes mono PCM16 samples as a canonical 44-byte-header WAV file. */
object WavEncoder {

    fun encode(pcm: ShortArray, sampleRate: Int): ByteArray {
        val dataBytes = pcm.size * 2
        val out = ByteArray(44 + dataBytes)
        fun putAscii(offset: Int, text: String) {
            for (i in text.indices) out[offset + i] = text[i].code.toByte()
        }
        fun putIntLE(offset: Int, value: Int) {
            out[offset] = (value and 0xFF).toByte()
            out[offset + 1] = ((value shr 8) and 0xFF).toByte()
            out[offset + 2] = ((value shr 16) and 0xFF).toByte()
            out[offset + 3] = ((value shr 24) and 0xFF).toByte()
        }
        fun putShortLE(offset: Int, value: Int) {
            out[offset] = (value and 0xFF).toByte()
            out[offset + 1] = ((value shr 8) and 0xFF).toByte()
        }
        putAscii(0, "RIFF")
        putIntLE(4, 36 + dataBytes)
        putAscii(8, "WAVE")
        putAscii(12, "fmt ")
        putIntLE(16, 16) // fmt chunk size
        putShortLE(20, 1) // PCM
        putShortLE(22, 1) // mono
        putIntLE(24, sampleRate)
        putIntLE(28, sampleRate * 2) // byte rate: sr * channels * bytes/sample
        putShortLE(32, 2) // block align
        putShortLE(34, 16) // bits per sample
        putAscii(36, "data")
        putIntLE(40, dataBytes)
        var offset = 44
        for (sample in pcm) {
            val v = sample.toInt()
            out[offset] = (v and 0xFF).toByte()
            out[offset + 1] = ((v shr 8) and 0xFF).toByte()
            offset += 2
        }
        return out
    }
}

enum class AudioQuality { Ok, TooShort, Silence, TooQuiet, Clipping, Noisy }

data class AudioValidation(
    val quality: AudioQuality,
    /** RMS level, normalized to 0.0–1.0. */
    val rms: Double,
    /** Peak level, normalized to 0.0–1.0. */
    val peak: Double,
    val message: String,
)

object AudioValidator {

    private const val FULL_SCALE = 32768.0
    private const val SILENCE_PEAK = 0.002
    private const val QUIET_RMS = 0.008
    private const val QUIET_PEAK = 0.05
    private const val CLIP_LEVEL = 32760
    private const val CLIP_FRACTION = 0.0005
    private const val MAX_GAIN = 8.0
    private const val TARGET_PEAK = 0.89

    /**
     * Pre-flight check so hopeless recordings never burn a provider
     * request. Order: length, silence, clipping, quiet, noise, ok.
     * Noise is a heuristic (high zero-crossing rate with near-zero
     * lag-1 autocorrelation = broadband hiss rather than tonal music).
     */
    fun validate(pcm: ShortArray, sampleRate: Int, minSeconds: Double): AudioValidation {
        var sumSquares = 0.0
        var peakAbs = 0
        var clipped = 0
        var crossings = 0
        var lagProduct = 0.0
        for (i in pcm.indices) {
            val v = pcm[i].toInt()
            val a = abs(v)
            if (a > peakAbs) peakAbs = a
            if (a >= CLIP_LEVEL) clipped++
            sumSquares += v.toDouble() * v
            if (i > 0) {
                val prev = pcm[i - 1].toInt()
                if ((prev < 0 && v >= 0) || (prev >= 0 && v < 0)) crossings++
                lagProduct += prev.toDouble() * v
            }
        }
        val rms = if (pcm.isEmpty()) 0.0 else sqrt(sumSquares / pcm.size) / FULL_SCALE
        val peak = peakAbs / FULL_SCALE
        val seconds = if (sampleRate > 0) pcm.size.toDouble() / sampleRate else 0.0

        val quality: AudioQuality
        val message: String
        when {
            seconds < minSeconds -> {
                quality = AudioQuality.TooShort
                message = "Recording is too short — keep listening a little longer."
            }
            peak < SILENCE_PEAK -> {
                quality = AudioQuality.Silence
                message = "No sound was picked up. Check the microphone and try again."
            }
            pcm.isNotEmpty() && clipped.toDouble() / pcm.size > CLIP_FRACTION -> {
                quality = AudioQuality.Clipping
                message = "That was very loud and distorted — move a little further from the speaker."
            }
            rms < QUIET_RMS || peak < QUIET_PEAK -> {
                quality = AudioQuality.TooQuiet
                message = "That was very quiet — move closer to the music and try again."
            }
            isNoisy(pcm.size, crossings, lagProduct, sumSquares, rms) -> {
                quality = AudioQuality.Noisy
                message = "There's a lot of background noise — try somewhere quieter or closer to the music."
            }
            else -> {
                quality = AudioQuality.Ok
                message = "Audio looks good."
            }
        }
        return AudioValidation(quality, rms, peak, message)
    }

    private fun isNoisy(
        samples: Int,
        crossings: Int,
        lagProduct: Double,
        sumSquares: Double,
        rms: Double,
    ): Boolean {
        if (samples < 2 || rms < 0.02 || sumSquares <= 0.0) return false
        val crossingRate = crossings.toDouble() / (samples - 1)
        val autocorrelation = lagProduct / sumSquares
        return crossingRate > 0.25 && autocorrelation < 0.2
    }

    /**
     * Gentle peak normalization for quiet-but-present audio: gain is
     * capped at [MAX_GAIN] so hiss is not amplified into a fingerprint,
     * already-loud or silent audio is returned unchanged (as a copy).
     * Scaling samples preserves pitch.
     */
    fun normalizeIfQuiet(pcm: ShortArray): ShortArray {
        var peakAbs = 0
        for (sample in pcm) {
            val a = abs(sample.toInt())
            if (a > peakAbs) peakAbs = a
        }
        if (peakAbs == 0) return pcm.copyOf()
        val peak = peakAbs / FULL_SCALE
        if (peak >= 0.5) return pcm.copyOf()
        val gain = min(TARGET_PEAK / peak, MAX_GAIN)
        if (gain <= 1.05) return pcm.copyOf()
        return ShortArray(pcm.size) { i ->
            (pcm[i] * gain).roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }

    /** Per-bucket peak amplitude (0.0–1.0) for waveform rendering. */
    fun amplitudeBuckets(pcm: ShortArray, buckets: Int): FloatArray {
        if (buckets <= 0) return FloatArray(0)
        val out = FloatArray(buckets)
        if (pcm.isEmpty()) return out
        for (bucket in 0 until buckets) {
            val start = (bucket.toLong() * pcm.size / buckets).toInt()
            val end = max(start + 1, ((bucket + 1).toLong() * pcm.size / buckets).toInt())
                .coerceAtMost(pcm.size)
            var peakAbs = 0
            for (i in start until end) {
                val a = abs(pcm[i].toInt())
                if (a > peakAbs) peakAbs = a
            }
            out[bucket] = (peakAbs / FULL_SCALE).toFloat()
        }
        return out
    }
}

object ProviderSelection {

    /**
     * Picks the provider to use, or null when none is configured.
     * Hum recognition is ACRCloud/Proxy only — ShazamKit cannot identify
     * humming, so it is never selected for [RecognitionMode.Hum] even
     * when preferred. Nearby honors the preference, then falls back in
     * ACRCloud → Proxy → ShazamKit order.
     */
    fun select(
        mode: RecognitionMode,
        preferred: ProviderId,
        configured: Set<ProviderId>,
    ): ProviderId? {
        if (configured.isEmpty()) return null
        val order = if (mode == RecognitionMode.Hum) {
            listOf(ProviderId.AcrCloud, ProviderId.Proxy)
        } else {
            listOf(ProviderId.AcrCloud, ProviderId.Proxy, ProviderId.ShazamKit)
        }
        if (preferred in order && preferred in configured) return preferred
        return order.firstOrNull { it in configured }
    }
}

object LibraryMatcher {

    private val bracketNoise = listOf(
        "remaster", "feat", "featuring", "radio edit", "single version",
        "album version", "explicit", "clean", "mono", "stereo", "deluxe", "bonus",
    )

    /**
     * Normalizes a title/artist for matching: lowercase, drops
     * feat./remaster-style bracketed suffixes and trailing
     * "feat. …" / " - remastered …" tails, strips punctuation,
     * collapses whitespace and removes a leading "the".
     */
    fun normalizeForMatch(s: String): String {
        var text = s.lowercase()
        // Drop bracketed segments that are release noise, keep the rest.
        text = Regex("""\(([^)]*)\)|\[([^\]]*)\]""").replace(text) { match ->
            val inner = match.groupValues[1].ifBlank { match.groupValues[2] }
            if (bracketNoise.any { it in inner }) " " else " $inner "
        }
        // Trailing tails: "song feat. x", "song - remastered 2011".
        for (marker in listOf(" feat.", " feat ", " featuring ", " ft.", " ft ")) {
            val idx = text.indexOf(marker)
            if (idx > 0) text = text.substring(0, idx)
        }
        val dash = text.indexOf(" - ")
        if (dash > 0) {
            val tail = text.substring(dash + 3)
            if (bracketNoise.any { it in tail }) text = text.substring(0, dash)
        }
        text = text.replace("&", " and ")
        text = text.replace("'", "").replace("\u2019", "")
        text = text.replace(Regex("""[^a-z0-9\s]"""), " ")
        text = text.replace(Regex("""\s+"""), " ").trim()
        if (text.startsWith("the ")) text = text.substring(4)
        return text
    }

    /**
     * 0.0–1.0 match score between a recognition candidate and a local
     * library track: title weighted 0.65, artist 0.35. When either
     * artist is blank the title similarity alone decides.
     */
    fun matchScore(
        candidateTitle: String,
        candidateArtist: String,
        localTitle: String,
        localArtist: String,
    ): Double {
        val titleSim = similarity(normalizeForMatch(candidateTitle), normalizeForMatch(localTitle))
        val candArtist = normalizeForMatch(candidateArtist)
        val locArtist = normalizeForMatch(localArtist)
        if (candArtist.isBlank() || locArtist.isBlank()) return titleSim
        return 0.65 * titleSim + 0.35 * similarity(candArtist, locArtist)
    }

    /**
     * Index of the best-matching candidate for a local track, or -1
     * when nothing reaches [threshold].
     */
    fun bestMatchIndex(
        candidates: List<RecognitionCandidate>,
        localTitle: String,
        localArtist: String,
        threshold: Double = 0.6,
    ): Int {
        var bestIndex = -1
        var bestScore = threshold
        candidates.forEachIndexed { index, candidate ->
            val score = matchScore(candidate.title, candidate.artist, localTitle, localArtist)
            if (score >= bestScore) {
                bestScore = score
                bestIndex = index
            }
        }
        return bestIndex
    }

    private fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        var best = 0.0
        if (min(a.length, b.length) >= 3 && (a.contains(b) || b.contains(a))) {
            best = max(best, 0.9)
        }
        val aTokens = a.split(' ').toSet()
        val bTokens = b.split(' ').toSet()
        val union = aTokens union bTokens
        if (union.isNotEmpty()) {
            best = max(best, (aTokens intersect bTokens).size.toDouble() / union.size)
        }
        val distance = levenshtein(a, b)
        best = max(best, 1.0 - distance.toDouble() / max(a.length, b.length))
        return best.coerceIn(0.0, 1.0)
    }

    private fun levenshtein(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val current = IntArray(b.length + 1)
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = min(
                    min(current[j - 1] + 1, previous[j] + 1),
                    previous[j - 1] + cost,
                )
            }
            previous = current
        }
        return previous[b.length]
    }
}
