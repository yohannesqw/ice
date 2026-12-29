package com.pro.ice.soundsearch

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Android-side Sound Search layer: provider configuration, encrypted secret
 * storage, non-secret preferences, network recognition providers (ACRCloud
 * direct, user proxy, ShazamKit stub) and microphone capture.
 *
 * The pure-Kotlin core (signing, response parsing, WAV encoding, provider
 * selection) lives in the sibling core file; this file only adapts it to
 * Android platform APIs. No secret is ever logged anywhere in this file.
 */

// ---------------------------------------------------------------------------
// Configuration model
// ---------------------------------------------------------------------------

/**
 * Credentials for one ACRCloud project. Ambient (Nearby) and Humming are
 * separate ACRCloud project types with separate hosts/keys, so they are
 * stored separately and never substituted for each other.
 */
data class AcrProjectConfig(
    val host: String = "",
    val accessKey: String = "",
    val accessSecret: String = "",
) {
    val isConfigured: Boolean
        get() = host.isNotBlank() && accessKey.isNotBlank() && accessSecret.isNotBlank()
}

/** Full secret-bearing Sound Search configuration. Persist via [SecureConfigStore] only. */
data class SoundSearchConfig(
    val ambient: AcrProjectConfig = AcrProjectConfig(),
    val humming: AcrProjectConfig = AcrProjectConfig(),
    val proxyUrl: String = "",
    val proxyToken: String = "",
    val useProxy: Boolean = false,
) {
    /** The ACRCloud project that serves [mode]; ambient is never used for humming. */
    fun projectFor(mode: RecognitionMode): AcrProjectConfig =
        if (mode == RecognitionMode.Hum) humming else ambient

    /**
     * Providers usable for [mode] with this configuration: the proxy when it
     * is enabled and has a URL, ACRCloud when the project for [mode] is fully
     * configured. ShazamKit is never reported configured (see
     * [ShazamKitProvider.SETUP_TEXT]).
     */
    fun configuredProviders(mode: RecognitionMode): Set<ProviderId> {
        val providers = mutableSetOf<ProviderId>()
        if (projectFor(mode).isConfigured) providers += ProviderId.AcrCloud
        if (useProxy && proxyUrl.isNotBlank()) providers += ProviderId.Proxy
        return providers
    }
}

// ---------------------------------------------------------------------------
// Encrypted secret storage (Android Keystore AES-GCM)
// ---------------------------------------------------------------------------

/**
 * Persists [SoundSearchConfig] as JSON encrypted with an Android Keystore
 * AES-256-GCM key (alias `ice_soundsearch`), stored Base64 in the
 * `ice_soundsearch_secure` SharedPreferences. The stored blob is
 * `[ivLength: Byte][iv][ciphertext]`. Any decrypt/parse failure (key
 * invalidated, corrupted prefs, restored backup on another device) yields an
 * empty config rather than crashing; the user simply re-enters credentials.
 */
object SecureConfigStore {

    private const val PREFS_NAME = "ice_soundsearch_secure"
    private const val KEY_BLOB = "config_v1"
    private const val KEY_ALIAS = "ice_soundsearch"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128

    fun load(context: Context): SoundSearchConfig {
        val blob = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_BLOB, null) ?: return SoundSearchConfig()
        return try {
            val json = JSONObject(String(decrypt(Base64.decode(blob, Base64.NO_WRAP)), Charsets.UTF_8))
            SoundSearchConfig(
                ambient = AcrProjectConfig(
                    host = json.optString("ambientHost"),
                    accessKey = json.optString("ambientKey"),
                    accessSecret = json.optString("ambientSecret"),
                ),
                humming = AcrProjectConfig(
                    host = json.optString("hummingHost"),
                    accessKey = json.optString("hummingKey"),
                    accessSecret = json.optString("hummingSecret"),
                ),
                proxyUrl = json.optString("proxyUrl"),
                proxyToken = json.optString("proxyToken"),
                useProxy = json.optBoolean("useProxy", false),
            )
        } catch (e: Exception) {
            // Never log the blob or any secret; an unreadable config is an empty config.
            SoundSearchConfig()
        }
    }

    fun save(context: Context, config: SoundSearchConfig) {
        try {
            val json = JSONObject()
                .put("ambientHost", config.ambient.host)
                .put("ambientKey", config.ambient.accessKey)
                .put("ambientSecret", config.ambient.accessSecret)
                .put("hummingHost", config.humming.host)
                .put("hummingKey", config.humming.accessKey)
                .put("hummingSecret", config.humming.accessSecret)
                .put("proxyUrl", config.proxyUrl)
                .put("proxyToken", config.proxyToken)
                .put("useProxy", config.useProxy)
            val blob = Base64.encodeToString(
                encrypt(json.toString().toByteArray(Charsets.UTF_8)),
                Base64.NO_WRAP,
            )
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_BLOB, blob).apply()
        } catch (e: Exception) {
            // Encryption failure must not crash the settings UI or leak secrets
            // into a log; the previous stored config (if any) is left untouched.
        }
    }

    /** Removes the stored config and destroys the Keystore key so any copied blob is useless. */
    fun clear(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_BLOB).apply()
        try {
            KeyStore.getInstance("AndroidKeyStore").apply {
                load(null)
                if (containsAlias(KEY_ALIAS)) deleteEntry(KEY_ALIAS)
            }
        } catch (e: Exception) {
            // Best effort: the blob is already gone.
        }
    }

    private fun encrypt(plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)
        val out = ByteArrayOutputStream(1 + iv.size + ciphertext.size)
        out.write(iv.size)
        out.write(iv)
        out.write(ciphertext)
        return out.toByteArray()
    }

    private fun decrypt(blob: ByteArray): ByteArray {
        require(blob.isNotEmpty()) { "empty blob" }
        val ivLength = blob[0].toInt() and 0xFF
        require(ivLength in 1..64 && blob.size > 1 + ivLength) { "bad blob" }
        val iv = blob.copyOfRange(1, 1 + ivLength)
        val ciphertext = blob.copyOfRange(1 + ivLength, blob.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, existingKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    private fun existingKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
            ?: throw IllegalStateException("key missing")
    }

    private fun getOrCreateKey(): SecretKey {
        try {
            return existingKey()
        } catch (e: Exception) {
            // Fall through and create it.
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }
}

// ---------------------------------------------------------------------------
// Non-secret settings + provider status persistence
// ---------------------------------------------------------------------------

data class SoundSearchSettings(
    val defaultMode: RecognitionMode = RecognitionMode.Nearby,
    val preferredProvider: ProviderId = ProviderId.AcrCloud,
    val historyEnabled: Boolean = true,
    val autoSaveHistory: Boolean = true,
    val haptics: Boolean = true,
    val visualization: Boolean = true,
    val nearbySeconds: Int = 10,
    val humSeconds: Int = 12,
    val privacyAcknowledged: Boolean = false,
)

/**
 * Plain SharedPreferences (`ice_soundsearch`) for non-secret settings and the
 * last known [ProviderStatus] per provider slot. Status keys are slot names:
 * `"ambient"`, `"humming"` or `"proxy"`.
 */
object SoundSearchPrefs {

    private const val PREFS_NAME = "ice_soundsearch"
    private const val MIN_SECONDS = 3
    private const val MAX_SECONDS = 30

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(context: Context): SoundSearchSettings {
        val p = prefs(context)
        val defaults = SoundSearchSettings()
        return SoundSearchSettings(
            defaultMode = enumOr(p.getString("default_mode", null), defaults.defaultMode),
            preferredProvider = enumOr(p.getString("preferred_provider", null), defaults.preferredProvider),
            historyEnabled = p.getBoolean("history_enabled", defaults.historyEnabled),
            autoSaveHistory = p.getBoolean("auto_save_history", defaults.autoSaveHistory),
            haptics = p.getBoolean("haptics", defaults.haptics),
            visualization = p.getBoolean("visualization", defaults.visualization),
            nearbySeconds = p.getInt("nearby_seconds", defaults.nearbySeconds)
                .coerceIn(MIN_SECONDS, MAX_SECONDS),
            humSeconds = p.getInt("hum_seconds", defaults.humSeconds)
                .coerceIn(MIN_SECONDS, MAX_SECONDS),
            privacyAcknowledged = p.getBoolean("privacy_acknowledged", defaults.privacyAcknowledged),
        )
    }

    fun save(context: Context, settings: SoundSearchSettings) {
        prefs(context).edit()
            .putString("default_mode", settings.defaultMode.name)
            .putString("preferred_provider", settings.preferredProvider.name)
            .putBoolean("history_enabled", settings.historyEnabled)
            .putBoolean("auto_save_history", settings.autoSaveHistory)
            .putBoolean("haptics", settings.haptics)
            .putBoolean("visualization", settings.visualization)
            .putInt("nearby_seconds", settings.nearbySeconds.coerceIn(MIN_SECONDS, MAX_SECONDS))
            .putInt("hum_seconds", settings.humSeconds.coerceIn(MIN_SECONDS, MAX_SECONDS))
            .putBoolean("privacy_acknowledged", settings.privacyAcknowledged)
            .apply()
    }

    fun status(context: Context, key: String): ProviderStatus =
        enumOr(prefs(context).getString("status_$key", null), ProviderStatus.NotConfigured)

    fun setStatus(context: Context, key: String, status: ProviderStatus) {
        prefs(context).edit().putString("status_$key", status.name).apply()
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, fallback: T): T =
        if (name == null) fallback else runCatching { enumValueOf<T>(name) }.getOrDefault(fallback)
}

// ---------------------------------------------------------------------------
// Recognition providers
// ---------------------------------------------------------------------------

interface MusicRecognitionProvider {
    val id: ProviderId

    /** Identify a complete WAV file (PCM16 mono) in [mode]. Never throws for provider/network errors. */
    suspend fun identify(wav: ByteArray, mode: RecognitionMode): RecognitionResult

    /**
     * Verify credentials/connectivity for [mode]. NOTE: for the network
     * providers this sends one real identification request (1 s of silence),
     * so it consumes one request from the provider quota; the UI warns the
     * user before calling it.
     */
    suspend fun testConnection(mode: RecognitionMode): ProviderStatus
}

/** 1 s of 16 kHz silence, used only by connection tests. */
private fun silenceWav(): ByteArray = WavEncoder.encode(ShortArray(16_000), 16_000)

/**
 * Interprets a connection-test identification: Success / NoMatch / InvalidAudio
 * all prove the request was authenticated and accepted, so they mean Connected.
 * Anything else defers to [AcrCloudCore.statusFor] (auth, quota, unreachable).
 */
private fun statusFromTest(result: RecognitionResult): ProviderStatus = when (result) {
    is RecognitionResult.Success, is RecognitionResult.NoMatch -> ProviderStatus.Connected
    is RecognitionResult.Failure ->
        if (result.kind == RecognitionFailureKind.InvalidAudio) ProviderStatus.Connected
        else AcrCloudCore.statusFor(result)
}

/**
 * Direct ACRCloud identification (`POST https://{host}/v1/identify`,
 * multipart form, signature version 1). Uses the Ambient project for
 * [RecognitionMode.Nearby] and the Humming project for [RecognitionMode.Hum];
 * the two are never substituted.
 */
class AcrCloudProvider(
    private val config: () -> SoundSearchConfig,
) : MusicRecognitionProvider {

    override val id: ProviderId = ProviderId.AcrCloud

    override suspend fun identify(wav: ByteArray, mode: RecognitionMode): RecognitionResult {
        val project = config().projectFor(mode)
        if (!project.isConfigured) {
            return RecognitionResult.Failure(
                RecognitionFailureKind.NotConfigured,
                if (mode == RecognitionMode.Hum) {
                    "ACRCloud Humming project is not configured. Add its host, access key and secret in Sound Search settings."
                } else {
                    "ACRCloud Ambient project is not configured. Add its host, access key and secret in Sound Search settings."
                },
            )
        }
        val host = normalizeHost(project.host)
        if (host.isEmpty()) {
            return RecognitionResult.Failure(
                RecognitionFailureKind.NotConfigured,
                "The ACRCloud host is not a valid hostname.",
            )
        }
        val timestamp = System.currentTimeMillis() / 1000
        val signature = AcrCloudCore.signature(project.accessKey, project.accessSecret, timestamp)
        val form = MultipartForm()
            .addFile("sample", "sample.wav", "audio/wav", wav)
            .addField("sample_bytes", wav.size.toString())
            .addField("access_key", project.accessKey)
            .addField("data_type", "audio")
            .addField("signature_version", "1")
            .addField("signature", signature)
            .addField("timestamp", timestamp.toString())
        return postMultipart("https://$host/v1/identify", emptyMap(), form) { status, body ->
            parseAcrBody(status, body, mode)
        }
    }

    override suspend fun testConnection(mode: RecognitionMode): ProviderStatus {
        if (!config().projectFor(mode).isConfigured) return ProviderStatus.NotConfigured
        // Sends one signed identification of 1 s silence: consumes one request
        // from the project quota (UI warns first). Auth/quota errors surface in
        // the response status; a no-match or invalid-audio reply still proves
        // the credentials were accepted.
        return statusFromTest(identify(silenceWav(), mode))
    }

    private fun parseAcrBody(status: Int, body: String, mode: RecognitionMode): RecognitionResult {
        if (body.isNotBlank()) {
            try {
                // ACRCloud reports most errors in the JSON status block even on
                // HTTP 200, and some HTTP errors still carry that JSON: parse either way.
                return AcrCloudCore.parseResponse(body, mode)
            } catch (e: Exception) {
                // Fall through to HTTP-status mapping below.
            }
        }
        return httpFailure(status, "ACRCloud")
    }

    companion object {
        /** Accepts a bare host or a pasted URL; returns just `host[:port]`. */
        fun normalizeHost(raw: String): String {
            var host = raw.trim()
            host = host.removePrefix("https://").removePrefix("http://")
            host = host.substringBefore('/').substringBefore('?').substringBefore('#')
            host = host.substringAfter('@') // drop any pasted userinfo
            return host.trim().trimEnd('.')
        }
    }
}

/**
 * User-run recognition proxy: `POST {proxyUrl}` multipart with the WAV sample
 * and a `mode` field (`nearby` or `hum`), optional `Authorization: Bearer`
 * token. The proxy holds the real provider credentials server-side and replies
 * in the shape [AcrCloudCore.parseProxyResponse] understands.
 */
class ProxyProvider(
    private val config: () -> SoundSearchConfig,
) : MusicRecognitionProvider {

    override val id: ProviderId = ProviderId.Proxy

    override suspend fun identify(wav: ByteArray, mode: RecognitionMode): RecognitionResult {
        val cfg = config()
        val url = normalizeProxyUrl(cfg.proxyUrl)
            ?: return RecognitionResult.Failure(
                RecognitionFailureKind.NotConfigured,
                "The proxy URL is missing or not a valid http(s) URL.",
            )
        val form = MultipartForm()
            .addFile("sample", "sample.wav", "audio/wav", wav)
            .addField("sample_bytes", wav.size.toString())
            .addField("mode", if (mode == RecognitionMode.Hum) "hum" else "nearby")
        val headers = if (cfg.proxyToken.isNotBlank()) {
            mapOf("Authorization" to "Bearer ${cfg.proxyToken.trim()}")
        } else {
            emptyMap()
        }
        return postMultipart(url, headers, form) { status, body ->
            if (body.isNotBlank()) {
                try {
                    return@postMultipart AcrCloudCore.parseProxyResponse(body)
                } catch (e: Exception) {
                    // Fall through to HTTP-status mapping below.
                }
            }
            httpFailure(status, "The proxy")
        }
    }

    override suspend fun testConnection(mode: RecognitionMode): ProviderStatus {
        if (normalizeProxyUrl(config().proxyUrl) == null) return ProviderStatus.NotConfigured
        // Same one-request cost as the ACRCloud test (the proxy presumably
        // forwards to a metered provider); UI warns first.
        return statusFromTest(identify(silenceWav(), mode))
    }

    companion object {
        /** Trims, defaults a missing scheme to https, rejects non-http(s) URLs. */
        fun normalizeProxyUrl(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val withScheme = when {
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
                trimmed.startsWith("http://", ignoreCase = true) -> trimmed
                "://" in trimmed -> return null
                else -> "https://$trimmed"
            }
            return try {
                val parsed = URL(withScheme)
                if (parsed.host.isNullOrBlank()) null else withScheme
            } catch (e: Exception) {
                null
            }
        }
    }
}

/**
 * ShazamKit cannot ship inside ICE: Apple distributes it only as an AAR
 * downloaded from Apple, its licence bars redistribution, and it needs an
 * Apple Developer Program account, a media identifier and a `.p8` developer
 * token renewed at least every 180 days. This provider exists so the UI can
 * explain that honestly instead of pretending support.
 */
class ShazamKitProvider : MusicRecognitionProvider {

    override val id: ProviderId = ProviderId.ShazamKit

    override suspend fun identify(wav: ByteArray, mode: RecognitionMode): RecognitionResult =
        RecognitionResult.Failure(RecognitionFailureKind.NotConfigured, SETUP_TEXT)

    override suspend fun testConnection(mode: RecognitionMode): ProviderStatus =
        ProviderStatus.NotConfigured

    companion object {
        const val SETUP_TEXT: String =
            "ShazamKit can't be built into ICE: Apple distributes it only as an AAR you download " +
                "from Apple, and its licence bars redistributing it inside another app. Using it " +
                "also requires an Apple Developer Program account, a registered media identifier, " +
                "and a .p8 developer token that expires after at most 180 days. Use ACRCloud " +
                "(Ambient for Nearby, Humming for hum-to-search) or your own proxy instead."
    }
}

/**
 * Picks the provider for a mode via [ProviderSelection] and runs identification
 * with one safety net: if ACRCloud is unreachable (provider down / no internet)
 * and a proxy is also configured, the proxy is tried once. Auth and quota
 * failures are never masked by fallback, and the Ambient project is never used
 * for humming (the Humming project or the proxy serve that mode).
 */
class RecognitionProviderManager(
    private val config: () -> SoundSearchConfig,
    private val preferred: () -> ProviderId,
) {
    private val acrCloud = AcrCloudProvider(config)
    private val proxy = ProxyProvider(config)
    private val shazamKit = ShazamKitProvider()

    private fun provider(id: ProviderId): MusicRecognitionProvider = when (id) {
        ProviderId.AcrCloud -> acrCloud
        ProviderId.Proxy -> proxy
        ProviderId.ShazamKit -> shazamKit
    }

    /** Provider that would serve [mode] right now, or null if none is configured. */
    fun available(mode: RecognitionMode): ProviderId? =
        ProviderSelection.select(mode, preferred(), config().configuredProviders(mode))

    suspend fun identify(wav: ByteArray, mode: RecognitionMode): RecognitionResult {
        val selected = available(mode)
            ?: return RecognitionResult.Failure(
                RecognitionFailureKind.NotConfigured,
                if (mode == RecognitionMode.Hum) {
                    "No provider is configured for humming. Add your ACRCloud Humming project " +
                        "(a separate project type from Ambient) or enable a proxy in Sound Search settings."
                } else {
                    "No provider is configured for Nearby. Add your ACRCloud Ambient project " +
                        "or enable a proxy in Sound Search settings."
                },
            )
        val result = provider(selected).identify(wav, mode)
        val unreachable = result is RecognitionResult.Failure &&
            (result.kind == RecognitionFailureKind.ProviderDown ||
                result.kind == RecognitionFailureKind.NoInternet)
        if (selected == ProviderId.AcrCloud && unreachable &&
            ProviderId.Proxy in config().configuredProviders(mode)
        ) {
            return proxy.identify(wav, mode)
        }
        return result
    }

    /** Tests the provider that would serve [mode]; null id means none is configured. */
    suspend fun test(mode: RecognitionMode): Pair<ProviderId?, ProviderStatus> {
        val selected = available(mode) ?: return null to ProviderStatus.NotConfigured
        return selected to provider(selected).testConnection(mode)
    }
}

// ---------------------------------------------------------------------------
// HTTP plumbing (multipart POST with bounded retry)
// ---------------------------------------------------------------------------

private const val CONNECT_TIMEOUT_MS = 15_000
private const val READ_TIMEOUT_MS = 30_000
private const val MAX_RESPONSE_BYTES = 1_000_000

/** Maps a bare HTTP status (no parseable JSON body) to a recognition failure. */
private fun httpFailure(status: Int, who: String): RecognitionResult.Failure = when (status) {
    401, 403 -> RecognitionResult.Failure(
        RecognitionFailureKind.Auth,
        "$who rejected the credentials (HTTP $status). Check the access key and secret.",
    )
    429 -> RecognitionResult.Failure(
        RecognitionFailureKind.RateLimit,
        "$who is rate-limiting requests (HTTP 429). Wait a moment and try again.",
    )
    in 500..599 -> RecognitionResult.Failure(
        RecognitionFailureKind.ProviderDown,
        "$who is having server trouble (HTTP $status). Try again shortly.",
    )
    else -> RecognitionResult.Failure(
        RecognitionFailureKind.ProviderDown,
        "$who returned an unreadable response (HTTP $status).",
    )
}

/**
 * POSTs [form] to [url] on the IO dispatcher. At most 2 retries (800 ms, then
 * 1600 ms backoff), and only for transport [IOException]s or HTTP 5xx — never
 * for auth/quota/client errors, which retrying cannot fix. Note a retry after
 * a lost response may consume a second provider request; that is the accepted
 * trade-off for surviving flaky networks. [parse] receives the final HTTP
 * status and body (error bodies included) and produces the result.
 */
private suspend fun postMultipart(
    url: String,
    headers: Map<String, String>,
    form: MultipartForm,
    parse: (status: Int, body: String) -> RecognitionResult,
): RecognitionResult = withContext(Dispatchers.IO) {
    val body = form.build()
    var lastIoFailure: RecognitionResult.Failure? = null
    for (attempt in 0..2) {
        if (attempt > 0) delay(if (attempt == 1) 800L else 1600L)
        try {
            val (status, responseBody) = postOnce(url, headers, form.contentType, body)
            if (status in 500..599 && attempt < 2) continue
            return@withContext parse(status, responseBody)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            lastIoFailure = ioFailure(e)
            // Loop retries while attempts remain.
        }
    }
    lastIoFailure ?: RecognitionResult.Failure(
        RecognitionFailureKind.Unknown,
        "The recognition request failed unexpectedly.",
    )
}

private fun postOnce(
    url: String,
    headers: Map<String, String>,
    contentType: String,
    body: ByteArray,
): Pair<Int, String> {
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
        connection.requestMethod = "POST"
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = false
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", contentType)
        connection.setRequestProperty("User-Agent", "ICE-SoundSearch/1.0 (Android)")
        connection.setRequestProperty("Accept", "application/json")
        for ((name, value) in headers) connection.setRequestProperty(name, value)
        connection.setFixedLengthStreamingMode(body.size)
        connection.outputStream.use { it.write(body) }
        val status = connection.responseCode
        val stream = if (status in 200..299) connection.inputStream else connection.errorStream
        val responseBody = stream?.use { input ->
            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (buffer.size() < MAX_RESPONSE_BYTES) {
                val read = input.read(chunk)
                if (read < 0) break
                buffer.write(chunk, 0, read)
            }
            buffer.toString(Charsets.UTF_8.name())
        } ?: ""
        return status to responseBody
    } finally {
        connection.disconnect()
    }
}

private fun ioFailure(e: IOException): RecognitionResult.Failure = when (e) {
    is UnknownHostException -> RecognitionResult.Failure(
        RecognitionFailureKind.NoInternet,
        "Couldn't reach the recognition service. Check your internet connection.",
    )
    is SocketTimeoutException -> RecognitionResult.Failure(
        RecognitionFailureKind.ProviderDown,
        "The recognition service took too long to respond. Try again.",
    )
    is SSLException -> RecognitionResult.Failure(
        RecognitionFailureKind.ProviderDown,
        "Secure connection to the recognition service failed. Check the host/URL in settings.",
    )
    is ConnectException -> RecognitionResult.Failure(
        RecognitionFailureKind.NoInternet,
        "Couldn't connect to the recognition service. Check your internet connection.",
    )
    else -> RecognitionResult.Failure(
        RecognitionFailureKind.NoInternet,
        "Network error while contacting the recognition service. Check your connection and try again.",
    )
}

/** Minimal multipart/form-data builder; the whole body is assembled in memory (samples are small). */
private class MultipartForm {

    private val boundary = "----IceSoundSearch" + UUID.randomUUID().toString().replace("-", "")
    private val out = ByteArrayOutputStream()

    val contentType: String get() = "multipart/form-data; boundary=$boundary"

    fun addField(name: String, value: String): MultipartForm = apply {
        writeText("--$boundary\r\n")
        writeText("Content-Disposition: form-data; name=\"$name\"\r\n\r\n")
        writeText(value)
        writeText("\r\n")
    }

    fun addFile(name: String, filename: String, mimeType: String, bytes: ByteArray): MultipartForm = apply {
        writeText("--$boundary\r\n")
        writeText("Content-Disposition: form-data; name=\"$name\"; filename=\"$filename\"\r\n")
        writeText("Content-Type: $mimeType\r\n\r\n")
        out.write(bytes)
        writeText("\r\n")
    }

    fun build(): ByteArray {
        writeText("--$boundary--\r\n")
        return out.toByteArray()
    }

    private fun writeText(text: String) = out.write(text.toByteArray(Charsets.UTF_8))
}

// ---------------------------------------------------------------------------
// Microphone capture
// ---------------------------------------------------------------------------

/** True when the RECORD_AUDIO runtime permission is currently granted. */
fun hasMicPermission(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

class CaptureException(message: String) : Exception(message)

/**
 * Records mono PCM16 from the microphone for recognition. Tries 16 kHz first
 * (ideal for ACRCloud), then 44.1/22.05/8 kHz, with the VOICE_RECOGNITION
 * source falling back to MIC. The recorder is stopped and released in a
 * finally block the moment capture ends, is cancelled, or fails — the mic is
 * never held longer than the capture itself.
 */
class AudioCaptureManager {

    data class Capture(val pcm: ShortArray, val sampleRate: Int) {
        override fun equals(other: Any?): Boolean =
            other is Capture && sampleRate == other.sampleRate && pcm.contentEquals(other.pcm)

        override fun hashCode(): Int = 31 * pcm.contentHashCode() + sampleRate
    }

    @Volatile
    var cancelled: Boolean = false
        private set

    fun cancel() {
        cancelled = true
    }

    /**
     * Captures [durationSeconds] of audio. Returns null if [cancel] was called;
     * throws [CaptureException] if the mic is busy/unavailable or reading fails,
     * and propagates coroutine cancellation as [CancellationException].
     * [onAmplitude] (RMS level 0..1) and [onProgress] (0..1) are throttled to
     * roughly every 60 ms and invoked on the capture (IO) thread — post to the
     * UI thread or write Compose snapshot state from them.
     */
    suspend fun capture(
        durationSeconds: Int,
        onAmplitude: (Float) -> Unit,
        onProgress: (Float) -> Unit,
    ): Capture? = withContext(Dispatchers.IO) {
        cancelled = false
        val seconds = durationSeconds.coerceAtLeast(1)
        val recorder = openRecorder()
            ?: throw CaptureException(
                "Couldn't open the microphone. It may be in use by another app, " +
                    "or the microphone permission is missing.",
            )
        val (audioRecord, sampleRate) = recorder
        try {
            try {
                audioRecord.startRecording()
            } catch (e: SecurityException) {
                throw CaptureException("Microphone permission is not granted.")
            } catch (e: IllegalStateException) {
                throw CaptureException("Couldn't start recording; the microphone may be busy.")
            }
            if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw CaptureException("Couldn't start recording; the microphone may be busy.")
            }

            val totalSamples = sampleRate * seconds
            val pcm = ShortArray(totalSamples)
            val chunk = ShortArray(maxOf(1, sampleRate / 10)) // ~100 ms reads
            var offset = 0
            var lastCallbackNanos = 0L

            while (offset < totalSamples) {
                if (cancelled) return@withContext null
                currentCoroutineContext().ensureActive()

                val want = min(chunk.size, totalSamples - offset)
                val read = audioRecord.read(chunk, 0, want)
                when {
                    read > 0 -> {
                        chunk.copyInto(pcm, offset, 0, read)
                        offset += read
                        val now = System.nanoTime()
                        if (now - lastCallbackNanos >= CALLBACK_THROTTLE_NANOS || offset >= totalSamples) {
                            lastCallbackNanos = now
                            onAmplitude(rmsAmplitude(chunk, read))
                            onProgress(offset.toFloat() / totalSamples)
                        }
                    }
                    read == 0 -> {
                        // No data yet; brief pause instead of a busy spin.
                        delay(10)
                    }
                    else -> {
                        if (cancelled) return@withContext null
                        throw CaptureException(
                            "Microphone read failed (error $read). " +
                                "Another app may have taken the microphone.",
                        )
                    }
                }
            }
            if (cancelled) null else Capture(pcm, sampleRate)
        } finally {
            try {
                if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    audioRecord.stop()
                }
            } catch (e: IllegalStateException) {
                // Already stopped; release below is what matters.
            }
            audioRecord.release()
        }
    }

    /** First usable (recorder, sampleRate) pair, preferring 16 kHz and VOICE_RECOGNITION. */
    private fun openRecorder(): Pair<AudioRecord, Int>? {
        val sampleRates = intArrayOf(16_000, 44_100, 22_050, 8_000)
        val sources = intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        for (sampleRate in sampleRates) {
            val minBuffer = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuffer <= 0) continue
            // At least ~0.5 s of buffering so slow reads never drop audio.
            val bufferBytes = maxOf(minBuffer, sampleRate * 2)
            for (source in sources) {
                val recorder = try {
                    AudioRecord(
                        source,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufferBytes,
                    )
                } catch (e: Exception) {
                    null // Includes SecurityException when permission is missing.
                }
                if (recorder != null && recorder.state == AudioRecord.STATE_INITIALIZED) {
                    return recorder to sampleRate
                }
                recorder?.release()
            }
        }
        return null
    }

    private fun rmsAmplitude(samples: ShortArray, count: Int): Float {
        if (count <= 0) return 0f
        var sumSquares = 0.0
        for (i in 0 until count) {
            val normalized = samples[i] / 32768.0
            sumSquares += normalized * normalized
        }
        return sqrt(sumSquares / count).toFloat().coerceIn(0f, 1f)
    }

    private companion object {
        const val CALLBACK_THROTTLE_NANOS = 60_000_000L // ~60 ms
    }
}
