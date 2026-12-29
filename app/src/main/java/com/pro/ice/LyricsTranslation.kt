package com.pro.ice

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/**
 * Lyrics translation via the MyMemory free API (v2.13 feature 10).
 *
 * Honesty rules:
 *  - Nothing is sent until the user has consented (the lyrics view
 *    explains that lyric text goes to MyMemory before first use).
 *  - The anonymous free quota is shared per IP and is often already
 *    exhausted; that state is reported as quota, never disguised as a
 *    translation. An optional user email raises the free quota.
 *  - Results are cached permanently per track + target language (see
 *    [PermanentMusicMetadataManager.preserveTranslation]) and work
 *    offline afterwards. Partial progress is cached too, so a
 *    quota-interrupted run resumes instead of re-spending quota.
 *  - The original lyrics are never modified.
 */
object LyricsTranslator {

    sealed interface Result {
        /** [record] may be partial when [message] explains why. */
        data class Done(val record: TranslationRecord, val message: String?) : Result
        data class Failed(val message: String, val partial: TranslationRecord?) : Result
    }

    /** Cached record for these exact lines, or null. Works offline. */
    suspend fun cached(
        context: Context,
        song: Song,
        lines: List<String>
    ): TranslationRecord? {
        val langPair = MyMemory.langPairFor(lines)
        val json = PermanentMusicMetadataManager.cachedTranslation(
            context, song, MyMemory.targetLanguageCode(langPair)
        ) ?: return null
        return TranslationRecord.fromJson(json, lines)
            ?.takeIf { it.langPair == langPair }
    }

    /**
     * Translate [lines], resuming from any cached partial record.
     * Caller must have obtained consent first; this also re-checks it.
     */
    suspend fun translate(
        context: Context,
        song: Song,
        lines: List<String>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Result {
        if (!IcePrefs.lyricsTranslationConsent(context)) {
            return Result.Failed(
                "Translation needs your permission first — lyric text is " +
                    "sent to MyMemory to translate it.",
                null
            )
        }
        val langPair = MyMemory.langPairFor(lines)
        val targetLang = MyMemory.targetLanguageCode(langPair)
        var record = cached(context, song, lines)
            ?: TranslationRecord.emptyFor(lines, langPair)
        if (record.isComplete) return Result.Done(record, null)

        val email = IcePrefs.lyricsTranslationEmail(context)
        val needed = record.translatedLines.indices
            .filter { record.translatedLines[it] == null }
            .toSet()
        val requests = MyMemory.planRequests(lines, needed)
        val total = needed.size
        var doneCount = 0
        // Chunk results for over-long lines, assembled when complete.
        val chunkResults = HashMap<Int, MutableMap<Int, String>>()
        var failureMessage: String? = null

        for (request in requests) {
            when (val outcome = fetch(request.query, langPair, email)) {
                is MyMemoryOutcome.Success -> {
                    if (request.isChunk) {
                        val lineIndex = request.lineIndices.first()
                        val parts = chunkResults.getOrPut(lineIndex) { HashMap() }
                        parts[request.chunkIndex] = outcome.text.trim()
                        if (parts.size == request.chunkCount) {
                            val joined = (0 until request.chunkCount)
                                .joinToString(" ") { parts[it].orEmpty() }
                            record = record.withLine(lineIndex, joined)
                            doneCount++
                        }
                    } else {
                        val translated = outcome.text.split("\n")
                        if (translated.size == request.lineIndices.size) {
                            request.lineIndices.forEachIndexed { i, lineIndex ->
                                record = record.withLine(
                                    lineIndex, translated[i].trim()
                                )
                            }
                            doneCount += request.lineIndices.size
                        } else {
                            // Batch line breaks were not preserved; redo
                            // those lines one by one rather than guessing
                            // which translation belongs to which line.
                            for (lineIndex in request.lineIndices) {
                                when (val single = fetch(lines[lineIndex], langPair, email)) {
                                    is MyMemoryOutcome.Success -> {
                                        record = record.withLine(
                                            lineIndex, single.text.trim()
                                        )
                                        doneCount++
                                    }
                                    is MyMemoryOutcome.QuotaExceeded -> {
                                        failureMessage = single.message
                                        break
                                    }
                                    is MyMemoryOutcome.Failure -> {
                                        failureMessage = single.message
                                        break
                                    }
                                }
                            }
                        }
                    }
                }
                is MyMemoryOutcome.QuotaExceeded -> failureMessage = outcome.message
                is MyMemoryOutcome.Failure -> failureMessage = outcome.message
            }
            onProgress(doneCount, total)
            // Persist progress after every request: quota is precious and
            // a partial cache lets the next attempt resume.
            record = record.copy(updatedAt = System.currentTimeMillis())
            PermanentMusicMetadataManager.preserveTranslation(
                context, song, targetLang, record.toJson()
            )
            if (failureMessage != null) break
        }

        return if (record.isComplete) {
            Result.Done(record, null)
        } else if (record.translatedCount > lines.count { it.isBlank() }) {
            Result.Done(
                record,
                failureMessage ?: "Translation is incomplete — " +
                    "${record.translatedCount} of ${lines.size} lines done. " +
                    "Tap Translate again to resume."
            )
        } else {
            Result.Failed(
                failureMessage ?: "Translation failed.",
                record.takeIf { it.translatedCount > 0 }
            )
        }
    }

    private fun TranslationRecord.withLine(index: Int, value: String): TranslationRecord =
        copy(
            translatedLines = translatedLines.toMutableList()
                .also { it[index] = value }
        )

    private suspend fun fetch(
        query: String,
        langPair: String,
        email: String
    ): MyMemoryOutcome = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(MyMemory.buildUrl(query, langPair, email))
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", "ICE (Android music player)")
                setRequestProperty("Accept", "application/json")
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (body.isBlank()) {
                MyMemoryOutcome.Failure(
                    "MyMemory returned no data (HTTP $code)."
                )
            } else {
                MyMemory.parseResponse(body, code)
            }
        } catch (_: UnknownHostException) {
            MyMemoryOutcome.Failure(
                "No internet connection. Cached translations still work offline."
            )
        } catch (_: SocketTimeoutException) {
            MyMemoryOutcome.Failure("Translation request timed out.")
        } catch (e: IOException) {
            MyMemoryOutcome.Failure(
                "Network error while translating: ${e.message ?: "unknown"}"
            )
        } finally {
            connection?.disconnect()
        }
    }
}
