package com.pro.ice

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * Pure logic for lyrics transliteration + translation (v2.13 feature 10).
 * No Android dependencies so it can be unit-tested on the JVM.
 *
 * Transliteration is a rule table, fully offline:
 *  - Ethiopic -> Latin covers every fidel series in the main Ethiopic
 *    block (including the labialized ቋ/ኳ/ጓ… forms, the Sebatbeit
 *    supplement labialized forms, Ethiopic punctuation and numerals).
 *    It is a readable romanization, not a scholarly one: the 1st and 5th
 *    orders both render "e" (ሰ = se, ሴ = se), ejectives keep an apostrophe
 *    (ጠ = t'e, ጰ = p'e), and the 6th order renders consonant + "i"
 *    except word-finally, where the vowel drops (ሰላም = selam,
 *    ፍቅር = fiqir). Homophone series (ሀ/ሐ/ኀ, ሰ/ሠ, አ/ዐ, ጸ/ፀ) merge, as
 *    they do in modern Amharic pronunciation.
 *  - Latin -> Ethiopic is best-effort and labelled approximate in the UI:
 *    romanization is ambiguous (e = 1st or 5th order, epenthetic "i"
 *    cannot be told from a real 3rd order), so it cannot always recover
 *    the original spelling.
 */

// ---------------------------------------------------------------------------
// Ethiopic -> Latin
// ---------------------------------------------------------------------------

object EthiopicTransliterator {

    /** Vowel suffix per order (1..8) for ordinary consonant series. */
    private val vowels = listOf("e", "u", "i", "a", "e", "i", "o", "wa")

    /** Vowel-carrier series (አ glottal, ዐ pharyngeal): 1st order is "a". */
    private val carrierVowels = listOf("a", "u", "i", "a", "e", "i", "o", "wa")

    /**
     * Regular 8-form series: first code point -> consonant romanization.
     * Forms are consecutive: 1st..7th orders then the -wa form.
     */
    private val series: List<Pair<Int, String>> = listOf(
        0x1200 to "h",   // ሀ
        0x1208 to "l",   // ለ
        0x1210 to "h",   // ሐ
        0x1218 to "m",   // መ
        0x1220 to "s",   // ሠ
        0x1228 to "r",   // ረ
        0x1230 to "s",   // ሰ
        0x1238 to "sh",  // ሸ
        0x1240 to "q",   // ቀ
        0x1250 to "q",   // ቐ
        0x1260 to "b",   // በ
        0x1268 to "v",   // ቨ
        0x1270 to "t",   // ተ
        0x1278 to "ch",  // ቸ
        0x1280 to "h",   // ኀ
        0x1290 to "n",   // ነ
        0x1298 to "ny",  // ኘ
        0x12A8 to "k",   // ከ
        0x12B8 to "h",   // ኸ
        0x12C8 to "w",   // ወ
        0x12D8 to "z",   // ዘ
        0x12E0 to "zh",  // ዠ
        0x12E8 to "y",   // የ
        0x12F0 to "d",   // ደ
        0x12F8 to "d",   // ዸ
        0x1300 to "j",   // ጀ
        0x1308 to "g",   // ገ
        0x1318 to "g",   // ጘ
        0x1320 to "t'",  // ጠ
        0x1328 to "ch'", // ጨ
        0x1330 to "p'",  // ጰ
        0x1338 to "ts",  // ጸ
        0x1340 to "ts'", // ፀ
        0x1348 to "f",   // ፈ
        0x1350 to "p"    // ፐ
    )

    /** Vowel-carrier series (no consonant): አ and ዐ. */
    private val carriers: List<Int> = listOf(0x12A0, 0x12D0)

    /**
     * Labialized series: five forms at offsets 0, 2, 3, 4, 5
     * (e.g. ቈ ቊ ቋ ቌ ቍ = qwe qwi qwa qwe qw). The 6th-order-like last
     * form renders consonant + "w" + epenthetic "i" (word-final drop
     * applies, like the ordinary 6th order).
     */
    private val labialized: List<Pair<Int, String>> = listOf(
        0x1248 to "qw",  // ቈ
        0x1258 to "qw",  // ቘ
        0x1288 to "hw",  // ኈ
        0x12B0 to "kw",  // ኰ
        0x12C0 to "hw",  // ዀ
        0x1310 to "gw"   // ጐ
    )

    /** Sebatbeit supplement labialized forms: four consecutive forms
     *  (mwa mwi mwee mwe …) at 0x1380. */
    private val supplement: List<Pair<Int, String>> = listOf(
        0x1380 to "mw", 0x1384 to "bw", 0x1388 to "fw", 0x138C to "pw"
    )

    private val punctuation: Map<Char, String> = mapOf(
        '፠' to "§",   // section mark
        '፡' to " ",   // wordspace
        '።' to ".",   // full stop
        '፣' to ",",   // comma
        '፤' to ";",   // semicolon
        '፥' to ":",   // colon
        '፦' to ":",   // preface colon
        '፧' to "?",   // question mark
        '፨' to "\n"   // paragraph separator
    )

    /** Ethiopic numerals ፩-፼ as digit strings (not positional values). */
    private val numerals: Map<Char, String> = mapOf(
        '፩' to "1", '፪' to "2", '፫' to "3", '፬' to "4", '፭' to "5",
        '፮' to "6", '፯' to "7", '፰' to "8", '፱' to "9", '፲' to "10",
        '፳' to "20", '፴' to "30", '፵' to "40", '፶' to "50", '፷' to "60",
        '፸' to "70", '፹' to "80", '፺' to "90", '፻' to "100", '፼' to "10000"
    )

    /** One parsed syllable: consonant + order (1..8), or null. */
    private data class Syllable(val consonant: String, val order: Int)

    private fun syllableOf(c: Char): Syllable? {
        val code = c.code
        for ((start, consonant) in series) {
            if (code in start..start + 7) return Syllable(consonant, code - start + 1)
        }
        for (start in carriers) {
            if (code in start..start + 7) return Syllable("", code - start + 1)
        }
        for ((start, consonant) in labialized) {
            when (code - start) {
                0 -> return Syllable(consonant, 1)
                2 -> return Syllable(consonant, 3)
                3 -> return Syllable(consonant, 4)
                4 -> return Syllable(consonant, 5)
                5 -> return Syllable(consonant, 6)
            }
        }
        for ((start, consonant) in supplement) {
            when (code - start) {
                0 -> return Syllable(consonant, 4) // mwa
                1 -> return Syllable(consonant, 3) // mwi
                2 -> return Syllable(consonant, 5) // mwee -> mwe
                3 -> return Syllable(consonant, 1) // mwe
            }
        }
        // Palatalized single forms ፘ ፙ ፚ (rya mya fya).
        when (code) {
            0x1358 -> return Syllable("ry", 4)
            0x1359 -> return Syllable("my", 4)
            0x135A -> return Syllable("fy", 4)
        }
        return null
    }

    fun isEthiopicSyllable(c: Char): Boolean = syllableOf(c) != null

    fun containsEthiopic(text: String): Boolean = text.any { isEthiopicSyllable(it) }

    /**
     * Transliterate Ethiopic text to Latin. Non-Ethiopic characters pass
     * through unchanged, so mixed lines keep their Latin words, digits
     * and punctuation.
     */
    fun toLatin(text: String): String {
        val out = StringBuilder(text.length * 2)
        for (i in text.indices) {
            val c = text[i]
            val syllable = syllableOf(c)
            if (syllable == null) {
                out.append(punctuation[c] ?: numerals[c] ?: c.toString())
                continue
            }
            val vowelTable = if (syllable.consonant.isEmpty()) carrierVowels else vowels
            var vowel = vowelTable[syllable.order - 1]
            if (syllable.order == 6 && syllable.consonant.isNotEmpty()) {
                // 6th order: epenthetic "i" inside a word, dropped
                // word-finally (ሰላም selam, ፍቅር fiqir). A lone syllable
                // keeps it so it does not vanish into a bare consonant.
                val prevIsSyllable = i > 0 && isEthiopicSyllable(text[i - 1])
                val nextIsSyllable = i + 1 < text.length &&
                    isEthiopicSyllable(text[i + 1])
                if (!nextIsSyllable && prevIsSyllable) vowel = ""
            }
            out.append(syllable.consonant).append(vowel)
        }
        // Wordspace/punctuation mapping can leave double spaces.
        return out.toString().replace(Regex(" {2,}"), " ")
    }

    // -------------------------------------------------------------------
    // Latin -> Ethiopic (best effort, approximate)
    // -------------------------------------------------------------------

    /** Consonant token -> series start code point (preferred series). */
    private val latinConsonants: Map<String, Int> = mapOf(
        "sh" to 0x1238, "ch'" to 0x1328, "ch" to 0x1278,
        "ts'" to 0x1340, "ts" to 0x1338, "zh" to 0x12E0,
        "ny" to 0x1298, "t'" to 0x1320, "p'" to 0x1330,
        "h" to 0x1200, "l" to 0x1208, "m" to 0x1218, "s" to 0x1230,
        "r" to 0x1228, "q" to 0x1240, "b" to 0x1260, "v" to 0x1268,
        "t" to 0x1270, "n" to 0x1290, "k" to 0x12A8, "w" to 0x12C8,
        "z" to 0x12D8, "y" to 0x12E8, "d" to 0x12F0, "j" to 0x1300,
        "g" to 0x1308, "f" to 0x1348, "p" to 0x1350,
        "x" to 0x1238, // Ethiopian Latin convention: x = ሸ sound
        "c" to 0x1278  // Ethiopian Latin convention: c = ቸ sound
    )

    /** Labialized series starts for consonant + w + vowel. */
    private val latinLabialized: Map<String, Int> = mapOf(
        "q" to 0x1248, "h" to 0x1288, "k" to 0x12B0, "g" to 0x1310
    )

    private fun orderForVowel(vowel: Char): Int = when (vowel) {
        'e' -> 1; 'u' -> 2; 'i' -> 3; 'a' -> 4; 'o' -> 7; else -> 1
    }

    /**
     * Best-effort Latin -> Ethiopic. Ambiguities are resolved toward the
     * most common Amharic spelling; the result is approximate and the UI
     * labels it as such. Unknown characters pass through.
     */
    fun toEthiopic(text: String): String {
        val lower = text.lowercase()
        val out = StringBuilder(text.length)
        var i = 0
        while (i < lower.length) {
            val c = lower[i]
            if (c in "aeiou") {
                // Vowel carrier አ series: a=አ (1st), e=ኤ (5th).
                val order = when (c) {
                    'a' -> 1; 'e' -> 5; else -> orderForVowel(c)
                }
                out.append((0x12A0 + order - 1).toChar())
                i++
                continue
            }
            // Longest consonant token first (ch', ts', sh, ch, …).
            var token: String? = null
            for (length in 3 downTo 1) {
                if (i + length <= lower.length) {
                    val candidate = lower.substring(i, i + length)
                    if (candidate in latinConsonants) { token = candidate; break }
                }
            }
            if (token == null) {
                out.append(text[i])
                i++
                continue
            }
            val seriesStart = latinConsonants.getValue(token)
            val after = i + token.length
            val next = lower.getOrNull(after)
            // Labialized: consonant + w + vowel (qwa, kwa, gwa, hwa).
            val labStart = latinLabialized[token]
            if (labStart != null && next == 'w') {
                val vowel = lower.getOrNull(after + 1)
                if (vowel != null && vowel in "aeiou") {
                    val offset = when (vowel) {
                        'e' -> 0; 'i' -> 2; 'a' -> 3; 'o' -> 3; else -> 0
                    }
                    out.append((labStart + offset).toChar())
                    i = after + 2
                    continue
                }
            }
            if (next != null && next in "aeiou") {
                out.append((seriesStart + orderForVowel(next) - 1).toChar())
                i = after + 1
            } else {
                // Coda consonant -> 6th order.
                out.append((seriesStart + 5).toChar())
                i = after
            }
        }
        return out.toString()
    }

    /** Transliterate a line in whichever direction applies. */
    fun transliterateLine(text: String): String =
        if (containsEthiopic(text)) toLatin(text) else toEthiopic(text)

    /** True when [text] is mostly Ethiopic (translation direction). */
    fun isMostlyEthiopic(text: String): Boolean {
        var ethiopic = 0
        var latin = 0
        for (c in text) {
            when {
                isEthiopicSyllable(c) -> ethiopic++
                c in 'a'..'z' || c in 'A'..'Z' -> latin++
            }
        }
        return ethiopic > 0 && ethiopic >= latin
    }
}

// ---------------------------------------------------------------------------
// MyMemory translation (free API) — pure parsing / request planning
// ---------------------------------------------------------------------------

/** Outcome of one MyMemory request, parsed honestly. */
sealed interface MyMemoryOutcome {
    data class Success(val text: String, val matchQuality: Double) : MyMemoryOutcome
    /** Free quota exhausted (anonymous shared-IP or daily limit). */
    data class QuotaExceeded(val message: String) : MyMemoryOutcome
    data class Failure(val message: String) : MyMemoryOutcome
}

object MyMemory {
    const val ENDPOINT = "https://api.mymemory.translated.net/get"

    /** MyMemory rejects queries over 500 chars; stay safely below. */
    const val MAX_QUERY_CHARS = 450

    /** Lines per batched request (also bounded by [MAX_QUERY_CHARS]). */
    const val MAX_BATCH_LINES = 8

    private val quotaMarkers = listOf(
        "MYMEMORY WARNING",
        "YOU USED ALL AVAILABLE FREE TRANSLATIONS",
        "QUOTA",
        "LIMIT EXCEEDED"
    )

    fun isValidEmail(email: String): Boolean =
        email.isBlank() || Regex("""^[^@\s]+@[^@\s]+\.[^@\s]+$""").matches(email.trim())

    /**
     * Build the request URL. [email] is optional: per MyMemory's docs,
     * passing a valid email in `de` raises the free daily quota. It is
     * only ever sent to MyMemory, never stored in the permanent manifest.
     */
    fun buildUrl(query: String, langPair: String, email: String): String {
        val base = "$ENDPOINT?q=${URLEncoder.encode(query, "UTF-8")}" +
            "&langpair=${URLEncoder.encode(langPair, "UTF-8")}"
        val trimmed = email.trim()
        return if (trimmed.isNotEmpty() && isValidEmail(trimmed)) {
            "$base&de=${URLEncoder.encode(trimmed, "UTF-8")}"
        } else base
    }

    /** Language pair for lyric text: Amharic->English or the reverse. */
    fun langPairFor(lines: List<String>): String =
        if (EthiopicTransliterator.isMostlyEthiopic(lines.joinToString(" "))) {
            "am|en"
        } else {
            "en|am"
        }

    fun targetLanguageLabel(langPair: String): String =
        if (langPair == "am|en") "English" else "Amharic"

    fun targetLanguageCode(langPair: String): String =
        if (langPair == "am|en") "en" else "am"

    /**
     * Parse one MyMemory JSON response. The quota-exhausted shape is the
     * trap: HTTP 200 with the warning inside translatedText. That text
     * must never be shown or cached as a translation.
     */
    fun parseResponse(json: String, httpStatus: Int = 200): MyMemoryOutcome {
        val root = try {
            JSONObject(json)
        } catch (_: Exception) {
            return MyMemoryOutcome.Failure(
                "MyMemory returned an unreadable response (HTTP $httpStatus)."
            )
        }
        val responseData = root.optJSONObject("responseData")
        val translated = responseData?.optString("translatedText").orEmpty()
        val details = root.optString("responseDetails")
        val status = root.opt("responseStatus")?.toString()?.toIntOrNull() ?: httpStatus
        val quotaFinished = root.optBoolean("quotaFinished", false)
        val combined = "$translated $details".uppercase()
        if (quotaFinished || quotaMarkers.any { it in combined }) {
            return MyMemoryOutcome.QuotaExceeded(
                "MyMemory free translation quota is exhausted for today. " +
                    "Adding your email raises the free limit; cached " +
                    "translations still work offline."
            )
        }
        if (status != 200 || httpStatus != 200) {
            val reason = details.ifBlank { translated }.trim()
            return MyMemoryOutcome.Failure(
                "Translation failed (MyMemory status $status)" +
                    if (reason.isNotBlank()) ": $reason" else "."
            )
        }
        if (translated.isBlank()) {
            return MyMemoryOutcome.Failure("MyMemory returned an empty translation.")
        }
        val match = responseData?.optDouble("match", -1.0) ?: -1.0
        return MyMemoryOutcome.Success(translated, match)
    }

    /**
     * Plan requests for [lines] (indices of lines still needing
     * translation). Blank lines never leave the device. Consecutive
     * lines are batched with newline separators up to the length limit;
     * a single over-long line is split into sentence/word chunks, each
     * its own request, rejoined with spaces by the caller.
     */
    data class Request(
        /** Line indices this request covers (1 for a chunk request). */
        val lineIndices: List<Int>,
        val query: String,
        /** True when [query] is one chunk of an over-long single line. */
        val isChunk: Boolean = false,
        val chunkIndex: Int = 0,
        val chunkCount: Int = 1
    )

    fun planRequests(lines: List<String>, needed: Set<Int>): List<Request> {
        val requests = ArrayList<Request>()
        var batchIndices = ArrayList<Int>()
        var batchLength = 0
        fun flushBatch() {
            if (batchIndices.isEmpty()) return
            requests += Request(
                lineIndices = batchIndices.toList(),
                query = batchIndices.joinToString("\n") { lines[it] }
            )
            batchIndices = ArrayList()
            batchLength = 0
        }
        for (index in needed.sorted()) {
            val line = lines[index]
            if (line.isBlank()) continue
            if (line.length > MAX_QUERY_CHARS) {
                flushBatch()
                val chunks = splitLongLine(line)
                chunks.forEachIndexed { chunkIndex, chunk ->
                    requests += Request(
                        lineIndices = listOf(index),
                        query = chunk,
                        isChunk = true,
                        chunkIndex = chunkIndex,
                        chunkCount = chunks.size
                    )
                }
                continue
            }
            val added = line.length + if (batchIndices.isEmpty()) 0 else 1
            if (batchIndices.isNotEmpty() &&
                (batchLength + added > MAX_QUERY_CHARS ||
                    batchIndices.size >= MAX_BATCH_LINES)
            ) {
                flushBatch()
            }
            batchIndices += index
            batchLength += line.length + if (batchIndices.size > 1) 1 else 0
        }
        flushBatch()
        return requests
    }

    /** Split an over-long line at sentence ends, then spaces, then hard. */
    fun splitLongLine(line: String): List<String> {
        if (line.length <= MAX_QUERY_CHARS) return listOf(line)
        val chunks = ArrayList<String>()
        var rest = line.trim()
        while (rest.length > MAX_QUERY_CHARS) {
            val window = rest.take(MAX_QUERY_CHARS)
            val sentenceCut = maxOf(
                window.lastIndexOf(". "), window.lastIndexOf("! "),
                window.lastIndexOf("? "), window.lastIndexOf("።")
            )
            val cut = when {
                sentenceCut > MAX_QUERY_CHARS / 3 -> sentenceCut + 1
                window.lastIndexOf(' ') > 0 -> window.lastIndexOf(' ')
                else -> MAX_QUERY_CHARS
            }
            chunks += rest.take(cut).trim()
            rest = rest.drop(cut).trim()
        }
        if (rest.isNotEmpty()) chunks += rest
        return chunks.filter { it.isNotBlank() }
    }
}

// ---------------------------------------------------------------------------
// Cached translation record (permanent store, per track + language)
// ---------------------------------------------------------------------------

/**
 * A cached translation aligned line-by-line with the original lyrics.
 * [translatedLines] entries are null where translation has not (yet)
 * succeeded, so a quota-interrupted run can resume instead of restarting.
 * [sourceHash] ties the cache to the exact original text: if the user
 * edits the lyrics, the stale translation is ignored, never shown
 * against different lines. The original lyrics are never modified.
 */
data class TranslationRecord(
    val langPair: String,
    val sourceHash: String,
    val translatedLines: List<String?>,
    val provider: String = "MyMemory",
    val updatedAt: Long = 0
) {
    val isComplete: Boolean get() = translatedLines.all { it != null }
    val translatedCount: Int get() = translatedLines.count { it != null }

    fun toJson(): String {
        val root = JSONObject()
        root.put("langPair", langPair)
        root.put("sourceHash", sourceHash)
        root.put("provider", provider)
        root.put("updatedAt", updatedAt)
        val array = JSONArray()
        for (line in translatedLines) {
            if (line == null) array.put(JSONObject.NULL) else array.put(line)
        }
        root.put("lines", array)
        return root.toString()
    }

    companion object {
        fun sourceHash(lines: List<String>): String =
            MessageDigest.getInstance("SHA-256")
                .digest(lines.joinToString("\n").toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        fun emptyFor(lines: List<String>, langPair: String): TranslationRecord =
            TranslationRecord(
                langPair = langPair,
                sourceHash = sourceHash(lines),
                translatedLines = lines.map { if (it.isBlank()) "" else null }
            )

        /** Null when unreadable or when it belongs to different lyrics. */
        fun fromJson(json: String, currentLines: List<String>): TranslationRecord? {
            return try {
                val root = JSONObject(json)
                val hash = root.optString("sourceHash")
                if (hash != sourceHash(currentLines)) return null
                val array = root.optJSONArray("lines") ?: return null
                if (array.length() != currentLines.size) return null
                val lines = (0 until array.length()).map { i ->
                    if (array.isNull(i)) null else array.optString(i)
                }
                TranslationRecord(
                    langPair = root.optString("langPair"),
                    sourceHash = hash,
                    translatedLines = lines,
                    provider = root.optString("provider", "MyMemory"),
                    updatedAt = root.optLong("updatedAt")
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}
