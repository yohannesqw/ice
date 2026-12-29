package com.pro.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v2.13 feature 10: transliteration + MyMemory translation logic. */
class LyricsLanguageTest {

    // ---- Ethiopic -> Latin ----

    @Test fun amharicSamples() {
        assertEquals("selam", EthiopicTransliterator.toLatin("ሰላም"))
        assertEquals("fiqir", EthiopicTransliterator.toLatin("ፍቅር"))
        assertEquals("itiyop'iya", EthiopicTransliterator.toLatin("ኢትዮጵያ"))
        assertEquals("muziqa", EthiopicTransliterator.toLatin("ሙዚቃ"))
        assertEquals("amarinya", EthiopicTransliterator.toLatin("አማርኛ"))
        assertEquals("selam lealem", EthiopicTransliterator.toLatin("ሰላም ለዓለም"))
    }

    @Test fun sentenceWithPunctuation() {
        assertEquals(
            "selam, fiqir new.",
            EthiopicTransliterator.toLatin("ሰላም፣ ፍቅር ነው።")
        )
        assertEquals(
            "tinish gize.",
            EthiopicTransliterator.toLatin("ትንሽ ጊዜ።")
        )
        // Ethiopic wordspace becomes a space.
        assertEquals("selam lealem", EthiopicTransliterator.toLatin("ሰላም፡ለዓለም"))
    }

    @Test fun labializedForms() {
        assertEquals("qwa", EthiopicTransliterator.toLatin("ቋ"))
        assertEquals("kwa", EthiopicTransliterator.toLatin("ኳ"))
        assertEquals("gwa", EthiopicTransliterator.toLatin("ጓ"))
        assertEquals("hwa", EthiopicTransliterator.toLatin("ኋ"))
        assertEquals("lwa", EthiopicTransliterator.toLatin("ሏ"))
        assertEquals("qwe", EthiopicTransliterator.toLatin("ቈ"))
        assertEquals("qwi", EthiopicTransliterator.toLatin("ቊ"))
        // Sebatbeit supplement labialized.
        assertEquals("mwa", EthiopicTransliterator.toLatin("ᎀ"))
        assertEquals("fwi", EthiopicTransliterator.toLatin("ᎉ"))
    }

    @Test fun everyFidelSeriesTransliterates() {
        // Every syllable in the main block produces non-blank Latin and
        // no Ethiopic character leaks through.
        for (code in 0x1200..0x135A) {
            val c = code.toChar()
            if (!EthiopicTransliterator.isEthiopicSyllable(c)) continue
            val latin = EthiopicTransliterator.toLatin(c.toString())
            assertTrue("U+%04X -> blank".format(code), latin.isNotBlank())
            assertFalse(
                "U+%04X leaked Ethiopic: $latin".format(code),
                EthiopicTransliterator.containsEthiopic(latin)
            )
        }
        // Orders of one series are distinct except the documented
        // 1st/5th-order merge.
        val orders = listOf("ሰ", "ሱ", "ሲ", "ሳ", "ሴ", "ስ", "ሶ")
            .map { EthiopicTransliterator.toLatin(it) }
        assertEquals(listOf("se", "su", "si", "sa", "se", "si", "so"), orders)
    }

    @Test fun ejectivesAndDigraphs() {
        assertEquals("t'ena", EthiopicTransliterator.toLatin("ጤና"))
        assertEquals("shay", EthiopicTransliterator.toLatin("ሻይ"))
        assertEquals("ch'ereqa", EthiopicTransliterator.toLatin("ጨረቃ"))
        // ጸ is ts (ፀ would be ts').
        assertEquals("tselot", EthiopicTransliterator.toLatin("ጸሎት"))
        assertEquals("ts'elot", EthiopicTransliterator.toLatin("ፀሎት"))
    }

    @Test fun mixedTextPassesThrough() {
        assertEquals(
            "selam world 2026!",
            EthiopicTransliterator.toLatin("ሰላም world 2026!")
        )
        assertEquals("10", EthiopicTransliterator.toLatin("፲"))
        assertEquals("", EthiopicTransliterator.toLatin(""))
    }

    // ---- Latin -> Ethiopic (approximate) ----

    @Test fun latinToEthiopicSamples() {
        assertEquals("ሰላም", EthiopicTransliterator.toEthiopic("selam"))
        assertEquals("ሙዚቃ", EthiopicTransliterator.toEthiopic("muziqa"))
        assertEquals("ሻይ", EthiopicTransliterator.toEthiopic("shay"))
        assertEquals("ቋ", EthiopicTransliterator.toEthiopic("qwa"))
        assertEquals("ኢትዮጵያ", EthiopicTransliterator.toEthiopic("ityop'ya"))
        assertEquals("ሰላም ለዓለም".replace("ዓ", "አ"),
            EthiopicTransliterator.toEthiopic("selam lealem"))
    }

    @Test fun transliterateLinePicksDirection() {
        assertEquals("selam", EthiopicTransliterator.transliterateLine("ሰላም"))
        assertEquals("ሰላም", EthiopicTransliterator.transliterateLine("selam"))
        assertTrue(EthiopicTransliterator.isMostlyEthiopic("ሰላም ለዓለም"))
        assertFalse(EthiopicTransliterator.isMostlyEthiopic("hello world"))
    }

    // ---- MyMemory parsing ----

    @Test fun myMemorySuccessFixture() {
        val json = """
            {"responseData":{"translatedText":"Hello world","match":0.99},
             "quotaFinished":false,"mtLangSupported":null,
             "responseDetails":"","responseStatus":200,"responderId":null,
             "exception_code":null,
             "matches":[{"id":"1","segment":"ሰላም ለዓለም",
               "translation":"Hello world","quality":"99","match":0.99}]}
        """.trimIndent()
        val outcome = MyMemory.parseResponse(json)
        assertTrue(outcome is MyMemoryOutcome.Success)
        assertEquals("Hello world", (outcome as MyMemoryOutcome.Success).text)
        assertEquals(0.99, outcome.matchQuality, 0.001)
    }

    @Test fun myMemoryQuotaWarningFixtureIsNotATranslation() {
        // The anonymous shared-IP shape: HTTP 200, warning in the text.
        val json = """
            {"responseData":{"translatedText":"MYMEMORY WARNING: YOU USED ALL AVAILABLE FREE TRANSLATIONS FOR TODAY. NEXT AVAILABLE IN  11 HOURS 23 MINUTES 45 SECONDS VISIT HTTPS://MYMEMORY.TRANSLATED.NET/DOC/USAGELIMITS.PHP TO TRANSLATE MORE","match":0},
             "quotaFinished":true,"responseDetails":"","responseStatus":403}
        """.trimIndent()
        val outcome = MyMemory.parseResponse(json)
        assertTrue(outcome is MyMemoryOutcome.QuotaExceeded)
    }

    @Test fun myMemoryQuotaFinishedFlagAlone() {
        val json = """{"responseData":{"translatedText":"ሰላም","match":0},
            "quotaFinished":true,"responseStatus":200}"""
        assertTrue(MyMemory.parseResponse(json) is MyMemoryOutcome.QuotaExceeded)
    }

    @Test fun myMemoryErrorShapes() {
        val invalidPair = """{"responseData":{"translatedText":"'AM|XX' IS AN INVALID TARGET LANGUAGE","match":0},
            "quotaFinished":false,"responseDetails":"INVALID TARGET LANGUAGE","responseStatus":403}"""
        assertTrue(MyMemory.parseResponse(invalidPair) is MyMemoryOutcome.Failure)
        assertTrue(MyMemory.parseResponse("not json") is MyMemoryOutcome.Failure)
        assertTrue(
            MyMemory.parseResponse(
                """{"responseData":{"translatedText":"","match":0},"responseStatus":200}"""
            ) is MyMemoryOutcome.Failure
        )
        // String status form also parses.
        val ok = """{"responseData":{"translatedText":"ሰላም","match":1},"responseStatus":"200"}"""
        assertTrue(MyMemory.parseResponse(ok) is MyMemoryOutcome.Success)
    }

    @Test fun myMemoryUrlBuilding() {
        val plain = MyMemory.buildUrl("ሰላም ለዓለም", "am|en", "")
        assertTrue(plain.startsWith("https://api.mymemory.translated.net/get?q="))
        assertTrue(plain.contains("langpair=am%7Cen"))
        assertFalse(plain.contains("de="))
        val withEmail = MyMemory.buildUrl("hello", "en|am", "pro@example.com")
        assertTrue(withEmail.contains("de=pro%40example.com"))
        // Invalid email is never sent.
        assertFalse(MyMemory.buildUrl("hello", "en|am", "not-an-email").contains("de="))
        assertTrue(MyMemory.isValidEmail(""))
        assertTrue(MyMemory.isValidEmail("a@b.co"))
        assertFalse(MyMemory.isValidEmail("a@b"))
    }

    @Test fun langPairDirection() {
        assertEquals("am|en", MyMemory.langPairFor(listOf("ሰላም ለዓለም", "ፍቅር")))
        assertEquals("en|am", MyMemory.langPairFor(listOf("hello world", "love")))
        assertEquals("English", MyMemory.targetLanguageLabel("am|en"))
        assertEquals("Amharic", MyMemory.targetLanguageLabel("en|am"))
        assertEquals("en", MyMemory.targetLanguageCode("am|en"))
    }

    // ---- Request planning ----

    @Test fun batchPlanningRespectsLimits() {
        val lines = (1..30).map { "line number $it with some words" }
        val requests = MyMemory.planRequests(lines, lines.indices.toSet())
        assertTrue(requests.isNotEmpty())
        for (request in requests) {
            assertTrue(request.query.length <= MyMemory.MAX_QUERY_CHARS)
            assertTrue(request.lineIndices.size <= MyMemory.MAX_BATCH_LINES)
        }
        // Every line is covered exactly once, in order.
        assertEquals(
            lines.indices.toList(),
            requests.flatMap { it.lineIndices }
        )
        // Blank lines and already-done lines are never sent.
        val withBlanks = listOf("ሰላም", "", "ፍቅር", "ሙዚቃ")
        val partial = MyMemory.planRequests(withBlanks, setOf(0, 1, 3))
        assertEquals(listOf(0, 3), partial.flatMap { it.lineIndices })
    }

    @Test fun longLineSplitting() {
        val long = ("word ".repeat(300)).trim()
        val chunks = MyMemory.splitLongLine(long)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= MyMemory.MAX_QUERY_CHARS })
        assertEquals(long, chunks.joinToString(" "))
        val requests = MyMemory.planRequests(listOf(long), setOf(0))
        assertTrue(requests.all { it.isChunk })
        assertEquals(chunks.size, requests.size)
        assertEquals(chunks.size, requests.first().chunkCount)
    }

    // ---- Translation cache record ----

    @Test fun translationRecordRoundTripAndHashGuard() {
        val lines = listOf("ሰላም", "", "ፍቅር")
        val record = TranslationRecord.emptyFor(lines, "am|en")
        assertFalse(record.isComplete)
        assertEquals("", record.translatedLines[1])
        assertNull(record.translatedLines[0])
        val filled = record.copy(
            translatedLines = listOf("Hello", "", "Love"),
            updatedAt = 42
        )
        assertTrue(filled.isComplete)
        val parsed = TranslationRecord.fromJson(filled.toJson(), lines)
        assertEquals(filled.translatedLines, parsed?.translatedLines)
        assertEquals("am|en", parsed?.langPair)
        // Edited lyrics invalidate the cache instead of misaligning.
        assertNull(
            TranslationRecord.fromJson(
                filled.toJson(), listOf("ሰላም", "", "ሙዚቃ")
            )
        )
        assertNull(TranslationRecord.fromJson("junk", lines))
    }

    // ---- Permanent manifest integration ----

    @Test fun manifestTranslationAndTagBackupRoundTrip() {
        val entry = ManifestEntry(
            stableKey = "k1", title = "Song", artist = "Artist",
            genre = "Ethio-jazz", trackNumber = 3,
            translationFiles = mapOf("en" to "lyr_k1_tr_en.json"),
            tagBackupJson = """{"title":"Old"}"""
        )
        val manifest = MetadataManifest(entries = listOf(entry))
        val parsed = PermanentCore.manifestFromJson(
            PermanentCore.manifestToJson(manifest)
        )
        assertEquals(listOf(entry), parsed?.entries)
        assertEquals(
            "lyr_k1_tr_en.json",
            PermanentCore.translationFileName("k1", "EN")
        )
    }

    @Test fun legacyManifestHashStillAccepted() {
        // A manifest as written before the v2.13 entry fields: no new
        // keys, hash computed the old way. Upgrading must not reject it.
        val entry = ManifestEntry(
            stableKey = "k1", title = "Song", artist = "Artist",
            album = "Album", durationMs = 200_000, mediaStoreId = 42
        )
        val legacyHash = PermanentCore.entriesHashLegacy(listOf(entry))
        val json = """
            {"schemaVersion":2,"app":"ICE","appVersion":"2.12.0",
             "updatedAt":1,"entries":[
               {"stableKey":"k1","title":"Song","artist":"Artist",
                "album":"Album","durationMs":200000,"mediaStoreId":42}],
             "entriesHash":"$legacyHash"}
        """.trimIndent()
        val parsed = PermanentCore.manifestFromJson(json)
        assertEquals(1, parsed?.entries?.size)
        assertEquals("Song", parsed?.entries?.first()?.title)
        assertEquals(emptyMap<String, String>(),
            parsed?.entries?.first()?.translationFiles)
        // A tampered hash is still rejected.
        assertNull(
            PermanentCore.manifestFromJson(
                json.replace(legacyHash, "0".repeat(64))
            )
        )
    }

    @Test fun mergeUnionsTranslationsAndKeepsTagBackup() {
        val older = ManifestEntry(
            stableKey = "k1", updatedAt = 100,
            translationFiles = mapOf("en" to "lyr_k1_tr_en.json"),
            tagBackupJson = """{"title":"Old"}""", genre = "Jazz"
        )
        val newer = ManifestEntry(
            stableKey = "k1", updatedAt = 200,
            translationFiles = mapOf("am" to "lyr_k1_tr_am.json")
        )
        val merged = PermanentCore.mergeEntries(older, newer)
        assertEquals(
            mapOf("en" to "lyr_k1_tr_en.json", "am" to "lyr_k1_tr_am.json"),
            merged.translationFiles
        )
        assertEquals("""{"title":"Old"}""", merged.tagBackupJson)
        assertEquals("Jazz", merged.genre)
    }
}
