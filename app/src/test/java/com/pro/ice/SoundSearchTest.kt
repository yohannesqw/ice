package com.pro.ice

import com.pro.ice.soundsearch.AcrCloudCore
import com.pro.ice.soundsearch.AudioQuality
import com.pro.ice.soundsearch.AudioValidator
import com.pro.ice.soundsearch.LibraryMatcher
import com.pro.ice.soundsearch.ProviderId
import com.pro.ice.soundsearch.ProviderSelection
import com.pro.ice.soundsearch.ProviderStatus
import com.pro.ice.soundsearch.RecognitionCandidate
import com.pro.ice.soundsearch.RecognitionFailureKind
import com.pro.ice.soundsearch.RecognitionMode
import com.pro.ice.soundsearch.RecognitionResult
import com.pro.ice.soundsearch.WavEncoder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundSearchTest {

    // Shaped like a real ACRCloud /v1/identify music response.
    private val musicFixture = """
        {"status":{"msg":"Success","code":0,"version":"1.0"},
         "metadata":{"music":[
           {"title":"Midnight City Lights",
            "artists":[{"name":"Amina Tesfaye"},{"name":"Kaleb R."}],
            "album":{"name":"Northern Sky","cover":"https://img.example/northern.jpg"},
            "release_date":"2023-05-12",
            "score":98,
            "duration_ms":214000,
            "external_ids":{"isrc":"ETABC2300012","upc":"012345678905"},
            "external_metadata":{
              "spotify":{"track":{"id":"4uLU6hMCjMI75M1A2tKUQC"}},
              "youtube":{"vid":"dQw4w9WgXcQ"},
              "deezer":{"track":{"id":"3135556"}}}}],
          "timestamp_utc":"2026-12-26 10:00:00"}}
    """.trimIndent()

    private val hummingFixture = """
        {"status":{"msg":"Success","code":0},
         "metadata":{"humming":[
           {"title":"First Guess","artists":[{"name":"Artist One"}],
            "album":{"name":"Album One"},"score":72,"duration_ms":180000},
           {"title":"Second Guess","artists":[{"name":"Artist Two"}],
            "album":{"name":"Album Two"},"humming_score":55},
           {"title":"Third Guess","artists":[{"name":"Artist Three"}],"score":41}]}}
    """.trimIndent()

    private fun sine(seconds: Double, sampleRate: Int, amplitude: Int, freqHz: Double = 440.0): ShortArray {
        val count = (seconds * sampleRate).roundToInt()
        return ShortArray(count) { i ->
            (amplitude * sin(2 * PI * freqHz * i / sampleRate)).roundToInt()
                .coerceIn(-32768, 32767).toShort()
        }
    }

    // ---- ACRCloud signing ----

    @Test
    fun signatureMatchesKnownVector() {
        // Expected value computed independently (Python hmac/hashlib):
        // base64(HMAC-SHA1("testsecret",
        //   "POST\n/v1/identify\ntestkey\naudio\n1\n1700000000"))
        assertEquals(
            "d9SrXTXWNeH1N0Axic0hvCXJlms=",
            AcrCloudCore.signature("testkey", "testsecret", 1700000000L),
        )
    }

    @Test
    fun signatureChangesWithSecretAndTimestamp() {
        val base = AcrCloudCore.signature("testkey", "testsecret", 1700000000L)
        assertNotEquals(base, AcrCloudCore.signature("testkey", "othersecret", 1700000000L))
        assertNotEquals(base, AcrCloudCore.signature("testkey", "testsecret", 1700000001L))
        assertEquals(base, AcrCloudCore.signature("testkey", "testsecret", 1700000000L))
    }

    // ---- ACRCloud response parsing ----

    @Test
    fun parsesMusicFixture() {
        val result = AcrCloudCore.parseResponse(musicFixture, RecognitionMode.Nearby)
        val success = result as RecognitionResult.Success
        assertEquals(1, success.candidates.size)
        val c = success.candidates[0]
        assertEquals("Midnight City Lights", c.title)
        assertEquals("Amina Tesfaye, Kaleb R.", c.artist)
        assertEquals("Northern Sky", c.album)
        assertEquals("2023-05-12", c.releaseDate)
        assertEquals("https://img.example/northern.jpg", c.artworkUrl)
        assertEquals(98.0, c.confidence!!, 0.001)
        assertEquals("ACRCloud", c.provider)
        assertEquals(214000L, c.durationMs)
        assertEquals("ETABC2300012", c.externalIds["isrc"])
        assertEquals("012345678905", c.externalIds["upc"])
        assertEquals("4uLU6hMCjMI75M1A2tKUQC", c.externalIds["spotify"])
        assertEquals("dQw4w9WgXcQ", c.externalIds["youtube"])
        assertEquals("3135556", c.externalIds["deezer"])
        assertEquals("https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC", c.links["spotify"])
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", c.links["youtube"])
        assertEquals("https://www.deezer.com/track/3135556", c.links["deezer"])
    }

    @Test
    fun parsesHummingFixtureWithMultipleCandidates() {
        val result = AcrCloudCore.parseResponse(hummingFixture, RecognitionMode.Hum)
        val success = result as RecognitionResult.Success
        assertEquals(3, success.candidates.size)
        assertEquals("First Guess", success.candidates[0].title)
        assertEquals(72.0, success.candidates[0].confidence!!, 0.001)
        // humming_score is used when score is absent.
        assertEquals(55.0, success.candidates[1].confidence!!, 0.001)
        assertEquals("Artist Three", success.candidates[2].artist)
        assertEquals("", success.candidates[2].album)
    }

    @Test
    fun modesNeverReadEachOthersArray() {
        // Hum must not fall back to music[], Nearby must not read humming[].
        assertTrue(
            AcrCloudCore.parseResponse(musicFixture, RecognitionMode.Hum)
                is RecognitionResult.NoMatch
        )
        assertTrue(
            AcrCloudCore.parseResponse(hummingFixture, RecognitionMode.Nearby)
                is RecognitionResult.NoMatch
        )
    }

    @Test
    fun code1001IsNoMatch() {
        val json = """{"status":{"msg":"No result","code":1001}}"""
        val result = AcrCloudCore.parseResponse(json, RecognitionMode.Nearby)
        assertEquals(RecognitionResult.NoMatch("No result"), result)
    }

    @Test
    fun authErrorClassifiedFromMessage() {
        val json = """{"status":{"msg":"Invalid signature","code":3014}}"""
        val result = AcrCloudCore.parseResponse(json, RecognitionMode.Nearby)
        val failure = result as RecognitionResult.Failure
        assertEquals(RecognitionFailureKind.Auth, failure.kind)
    }

    @Test
    fun quotaAndRateLimitClassifiedSeparately() {
        val quota = AcrCloudCore.parseResponse(
            """{"status":{"msg":"Daily limit exceeded","code":3003}}""",
            RecognitionMode.Nearby,
        ) as RecognitionResult.Failure
        assertEquals(RecognitionFailureKind.Quota, quota.kind)

        // "rate limit" contains "limit" but must classify as RateLimit.
        val rate = AcrCloudCore.parseResponse(
            """{"status":{"msg":"Rate limit exceeded, too many requests","code":3015}}""",
            RecognitionMode.Nearby,
        ) as RecognitionResult.Failure
        assertEquals(RecognitionFailureKind.RateLimit, rate.kind)
    }

    @Test
    fun invalidAudioClassifiedFromCode2004AndMessage() {
        val byCode = AcrCloudCore.parseResponse(
            """{"status":{"msg":"Unable to generate fingerprint","code":2004}}""",
            RecognitionMode.Hum,
        ) as RecognitionResult.Failure
        assertEquals(RecognitionFailureKind.InvalidAudio, byCode.kind)

        val byMessage = AcrCloudCore.parseResponse(
            """{"status":{"msg":"Audio decode error","code":2000}}""",
            RecognitionMode.Nearby,
        ) as RecognitionResult.Failure
        assertEquals(RecognitionFailureKind.InvalidAudio, byMessage.kind)
    }

    @Test
    fun malformedJsonIsUnknownFailure() {
        val result = AcrCloudCore.parseResponse("not json", RecognitionMode.Nearby)
        val failure = result as RecognitionResult.Failure
        assertEquals(RecognitionFailureKind.Unknown, failure.kind)
    }

    @Test
    fun statusForMapsOutcomes() {
        assertEquals(
            ProviderStatus.Connected,
            AcrCloudCore.statusFor(RecognitionResult.Success(emptyList())),
        )
        assertEquals(
            ProviderStatus.Connected,
            AcrCloudCore.statusFor(RecognitionResult.NoMatch("none")),
        )
        assertEquals(
            ProviderStatus.AuthError,
            AcrCloudCore.statusFor(
                RecognitionResult.Failure(RecognitionFailureKind.Auth, "bad key")
            ),
        )
        assertEquals(
            ProviderStatus.QuotaExhausted,
            AcrCloudCore.statusFor(
                RecognitionResult.Failure(RecognitionFailureKind.Quota, "used up")
            ),
        )
        assertEquals(
            ProviderStatus.Unavailable,
            AcrCloudCore.statusFor(
                RecognitionResult.Failure(RecognitionFailureKind.ProviderDown, "down")
            ),
        )
    }

    // ---- Proxy contract ----

    @Test
    fun parsesProxyCandidates() {
        val json = """
            {"candidates":[
              {"title":"Proxy Song","artist":"Proxy Artist","album":"Proxy Album",
               "releaseDate":"2024-01-01","artworkUrl":"https://img.example/p.jpg",
               "confidence":87.5,"provider":"Proxy",
               "externalIds":{"isrc":"XX123"},"links":{"spotify":"https://open.spotify.com/track/x"},
               "durationMs":200000},
              {"title":"Bare Song","artist":"Someone"}]}
        """.trimIndent()
        val success = AcrCloudCore.parseProxyResponse(json) as RecognitionResult.Success
        assertEquals(2, success.candidates.size)
        val c = success.candidates[0]
        assertEquals("Proxy Song", c.title)
        assertEquals(87.5, c.confidence!!, 0.001)
        assertEquals("XX123", c.externalIds["isrc"])
        assertEquals("https://open.spotify.com/track/x", c.links["spotify"])
        assertEquals(200000L, c.durationMs)
        val bare = success.candidates[1]
        assertEquals("", bare.album)
        assertNull(bare.confidence)
        assertNull(bare.artworkUrl)
        assertTrue(bare.externalIds.isEmpty())
    }

    @Test
    fun parsesProxyErrors() {
        val auth = AcrCloudCore.parseProxyResponse(
            """{"error":{"kind":"auth","message":"bad token"}}"""
        ) as RecognitionResult.Failure
        assertEquals(RecognitionFailureKind.Auth, auth.kind)
        assertEquals("bad token", auth.message)

        val quota = AcrCloudCore.parseProxyResponse(
            """{"error":{"kind":"quota","message":""}}"""
        ) as RecognitionResult.Failure
        assertEquals(RecognitionFailureKind.Quota, quota.kind)
        assertTrue(quota.message.isNotBlank())

        val rate = AcrCloudCore.parseProxyResponse(
            """{"error":{"kind":"rate_limit","message":"slow down"}}"""
        ) as RecognitionResult.Failure
        assertEquals(RecognitionFailureKind.RateLimit, rate.kind)

        val noMatch = AcrCloudCore.parseProxyResponse(
            """{"error":{"kind":"no_match","message":"nothing found"}}"""
        )
        assertEquals(RecognitionResult.NoMatch("nothing found"), noMatch)

        val empty = AcrCloudCore.parseProxyResponse("""{"candidates":[]}""")
        assertTrue(empty is RecognitionResult.NoMatch)
    }

    // ---- WAV encoding ----

    @Test
    fun wavHeaderFieldsAreCorrect() {
        val pcm = shortArrayOf(0, 1000, -1000, 32767, -32768)
        val wav = WavEncoder.encode(pcm, 16000)
        assertEquals(44 + pcm.size * 2, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals(36 + pcm.size * 2, intLE(wav, 4))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals(16, intLE(wav, 16))
        assertEquals(1, shortLE(wav, 20)) // PCM
        assertEquals(1, shortLE(wav, 22)) // mono
        assertEquals(16000, intLE(wav, 24))
        assertEquals(32000, intLE(wav, 28)) // byte rate
        assertEquals(2, shortLE(wav, 32)) // block align
        assertEquals(16, shortLE(wav, 34)) // bits per sample
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        assertEquals(pcm.size * 2, intLE(wav, 40))
        // Samples round-trip little-endian, including extremes.
        for (i in pcm.indices) {
            assertEquals(pcm[i].toInt(), shortLE(wav, 44 + i * 2))
        }
    }

    private fun intLE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun shortLE(bytes: ByteArray, offset: Int): Int {
        val v = (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
        return if (v >= 32768) v - 65536 else v
    }

    // ---- Audio validation ----

    @Test
    fun validatorAcceptsCleanAudio() {
        val pcm = sine(seconds = 3.0, sampleRate = 16000, amplitude = 12000)
        val result = AudioValidator.validate(pcm, 16000, minSeconds = 2.0)
        assertEquals(AudioQuality.Ok, result.quality)
        assertTrue(result.rms > 0.2)
        assertTrue(result.peak in 0.3..0.4)
    }

    @Test
    fun validatorDetectsSilenceTooShortQuietAndClipping() {
        val silence = AudioValidator.validate(ShortArray(48000), 16000, 2.0)
        assertEquals(AudioQuality.Silence, silence.quality)
        assertEquals(0.0, silence.peak, 0.0001)

        val short = AudioValidator.validate(sine(0.5, 16000, 12000), 16000, 2.0)
        assertEquals(AudioQuality.TooShort, short.quality)

        val quiet = AudioValidator.validate(sine(3.0, 16000, 300), 16000, 2.0)
        assertEquals(AudioQuality.TooQuiet, quiet.quality)

        val clipped = ShortArray(48000) { i -> if (i % 2 == 0) 32767 else -32767 }
        val clipping = AudioValidator.validate(clipped, 16000, 2.0)
        assertEquals(AudioQuality.Clipping, clipping.quality)
        assertTrue(clipping.peak > 0.99)
    }

    @Test
    fun validatorDetectsBroadbandNoise() {
        // Deterministic pseudo-random uniform noise (LCG), loud enough
        // to pass the quiet check but with no tonal structure.
        var state = 123456789L
        val noise = ShortArray(48000) {
            state = (state * 6364136223846793005L + 1442695040888963407L)
            (((state ushr 33) % 16001) - 8000).toShort()
        }
        val result = AudioValidator.validate(noise, 16000, 2.0)
        assertEquals(AudioQuality.Noisy, result.quality)
    }

    @Test
    fun normalizeBoostsQuietAudioWithGainCap() {
        // Peak ~0.15: needed gain (~5.8x) is under the 8x cap, so the
        // result should land near the 0.89 target peak.
        val quiet = sine(1.0, 16000, 5000)
        val boosted = AudioValidator.normalizeIfQuiet(quiet)
        val boostedPeak = boosted.maxOf { abs(it.toInt()) }
        assertTrue("peak $boostedPeak should approach target", boostedPeak > 25000)
        assertTrue(boostedPeak <= 32767)

        // Very faint audio: gain is capped at 8x, not boosted to target.
        val faint = sine(1.0, 16000, 100)
        val capped = AudioValidator.normalizeIfQuiet(faint)
        val cappedPeak = capped.maxOf { abs(it.toInt()) }
        assertTrue("peak $cappedPeak should be capped near 800", cappedPeak in 700..850)

        // Loud and silent audio pass through unchanged.
        val loud = sine(1.0, 16000, 20000)
        assertTrue(loud.contentEquals(AudioValidator.normalizeIfQuiet(loud)))
        val silence = ShortArray(1000)
        assertTrue(silence.contentEquals(AudioValidator.normalizeIfQuiet(silence)))
    }

    @Test
    fun amplitudeBucketsReflectPeaks() {
        val pcm = ShortArray(1000) { i -> if (i < 500) 16384 else 0 }
        val buckets = AudioValidator.amplitudeBuckets(pcm, 4)
        assertEquals(4, buckets.size)
        assertEquals(0.5f, buckets[0], 0.01f)
        assertEquals(0.5f, buckets[1], 0.01f)
        assertEquals(0f, buckets[2], 0.01f)
        assertEquals(0f, buckets[3], 0.01f)
        assertEquals(0, AudioValidator.amplitudeBuckets(pcm, 0).size)
        assertTrue(AudioValidator.amplitudeBuckets(ShortArray(0), 3).all { it == 0f })
    }

    // ---- Provider selection ----

    @Test
    fun humNeverSelectsShazamKit() {
        assertNull(
            ProviderSelection.select(
                RecognitionMode.Hum, ProviderId.ShazamKit, setOf(ProviderId.ShazamKit)
            )
        )
        assertEquals(
            ProviderId.AcrCloud,
            ProviderSelection.select(
                RecognitionMode.Hum, ProviderId.ShazamKit,
                setOf(ProviderId.ShazamKit, ProviderId.AcrCloud),
            ),
        )
        assertEquals(
            ProviderId.Proxy,
            ProviderSelection.select(
                RecognitionMode.Hum, ProviderId.ShazamKit,
                setOf(ProviderId.ShazamKit, ProviderId.Proxy),
            ),
        )
        assertEquals(
            ProviderId.Proxy,
            ProviderSelection.select(
                RecognitionMode.Hum, ProviderId.Proxy,
                setOf(ProviderId.AcrCloud, ProviderId.Proxy),
            ),
        )
    }

    @Test
    fun nearbyHonorsPreferenceThenFallbackOrder() {
        val all = setOf(ProviderId.AcrCloud, ProviderId.Proxy, ProviderId.ShazamKit)
        assertEquals(
            ProviderId.ShazamKit,
            ProviderSelection.select(RecognitionMode.Nearby, ProviderId.ShazamKit, all),
        )
        assertEquals(
            ProviderId.AcrCloud,
            ProviderSelection.select(
                RecognitionMode.Nearby, ProviderId.ShazamKit,
                setOf(ProviderId.AcrCloud, ProviderId.Proxy),
            ),
        )
        assertEquals(
            ProviderId.Proxy,
            ProviderSelection.select(
                RecognitionMode.Nearby, ProviderId.AcrCloud, setOf(ProviderId.Proxy)
            ),
        )
        assertNull(
            ProviderSelection.select(RecognitionMode.Nearby, ProviderId.AcrCloud, emptySet())
        )
    }

    // ---- Library matching ----

    @Test
    fun normalizeStripsFeatRemasterAndPunctuation() {
        assertEquals(
            "midnight city lights",
            LibraryMatcher.normalizeForMatch("Midnight City Lights (feat. Kaleb R.)"),
        )
        assertEquals(
            "midnight city lights",
            LibraryMatcher.normalizeForMatch("Midnight City Lights - Remastered 2011"),
        )
        assertEquals(
            "midnight city lights",
            LibraryMatcher.normalizeForMatch("Midnight City Lights [2011 Remaster]"),
        )
        assertEquals("weeknd", LibraryMatcher.normalizeForMatch("The Weeknd"))
        assertEquals(
            "dont stop",
            LibraryMatcher.normalizeForMatch("Don't Stop!"),
        )
    }

    @Test
    fun matchScoreExactBeatsPartialBeatsUnrelated() {
        val exact = LibraryMatcher.matchScore(
            "Midnight City Lights", "Amina Tesfaye",
            "Midnight City Lights (Remastered)", "Amina Tesfaye feat. Kaleb R.",
        )
        assertEquals(1.0, exact, 0.001)

        val partial = LibraryMatcher.matchScore(
            "Midnight City", "Amina Tesfaye",
            "Midnight City Lights", "Amina Tesfaye",
        )
        assertTrue(partial in 0.5..0.99)

        val unrelated = LibraryMatcher.matchScore(
            "Completely Different", "Nobody Known",
            "Midnight City Lights", "Amina Tesfaye",
        )
        assertTrue(unrelated < partial)
        assertTrue(unrelated < 0.4)
    }

    @Test
    fun bestMatchIndexPicksBestOrNone() {
        val candidates = listOf(
            RecognitionCandidate("Other Song", "Other Artist"),
            RecognitionCandidate("Midnight City Lights", "Amina Tesfaye"),
        )
        assertEquals(
            1,
            LibraryMatcher.bestMatchIndex(candidates, "Midnight City Lights", "Amina Tesfaye"),
        )
        assertEquals(
            -1,
            LibraryMatcher.bestMatchIndex(candidates, "Nothing Like This", "Unknown Person"),
        )
    }
}
