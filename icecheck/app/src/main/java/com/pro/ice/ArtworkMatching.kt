package com.pro.ice

import java.security.MessageDigest
import java.text.Normalizer

/**
 * Pure artwork-matching logic (no Android dependencies, unit-testable):
 * metadata normalization, similarity scoring, confidence gating, cache keys
 * and deterministic generated-fallback seeds.
 */
object ArtworkMatching {

    private val noiseWords = setOf(
        "feat", "ft", "featuring", "remaster", "remastered", "deluxe",
        "edition", "version", "explicit", "clean", "single", "ep",
        "official", "audio", "video", "lyrics", "hd", "hq"
    )

    private val unknownValues = setOf(
        "", "unknown", "unknown artist", "unknown album", "unknown title",
        "<unknown>", "various artists", "va"
    )

    fun isUnknown(value: String): Boolean = value.trim().lowercase() in unknownValues

    /** Lowercase, strip diacritics/punctuation/bracketed noise, collapse spaces. */
    fun normalize(value: String): String {
        var text = Normalizer.normalize(value, Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .lowercase()
        // Drop bracketed noise: (feat. X), [Remastered], (Deluxe Edition).
        // Keep bracketed text that carries the real title, e.g. "÷ (Divide)".
        text = Regex("[\\(\\[]([^)\\]]*)[\\)\\]]").replace(text) { match ->
            val inner = match.groupValues[1]
            val innerTokens = inner.replace(Regex("[^a-z0-9]+"), " ").trim()
                .split(" ").filter { it.isNotBlank() }
            if (innerTokens.isEmpty() || innerTokens.any { it in noiseWords }) " "
            else " $inner "
        }
        // Drop trailing " - remaster / feat ..." style suffixes.
        text = text.replace(Regex("\\s+-\\s+.*$"), " ")
        text = text.replace(Regex("[^a-z0-9]+"), " ").trim()
        val tokens = text.split(" ").filter { it.isNotBlank() && it !in noiseWords }
        // "the" is kept: it distinguishes some artist names in scoring below,
        // but a leading article should not dominate, so drop it when leading.
        val trimmed = if (tokens.size > 1 && tokens.first() == "the") tokens.drop(1) else tokens
        return trimmed.joinToString(" ")
    }

    /** 0..1 similarity combining token overlap and edit distance. */
    fun similarity(a: String, b: String): Float {
        val na = normalize(a)
        val nb = normalize(b)
        if (na.isEmpty() || nb.isEmpty()) return 0f
        if (na == nb) return 1f
        val tokensA = na.split(" ").toSet()
        val tokensB = nb.split(" ").toSet()
        val jaccard = tokensA.intersect(tokensB).size.toFloat() /
            tokensA.union(tokensB).size.coerceAtLeast(1)
        val containment = when {
            na.contains(nb) || nb.contains(na) -> 0.9f
            else -> 0f
        }
        val edit = levenshteinRatio(na, nb)
        return maxOf(jaccard, containment, edit).coerceIn(0f, 1f)
    }

    fun levenshteinRatio(a: String, b: String): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        val maxLen = maxOf(a.length, b.length)
        if (maxLen == 0) return 1f
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(
                    previous[j] + 1,
                    current[j - 1] + 1,
                    previous[j - 1] + cost
                )
            }
            val swap = previous; previous = current; current = swap
        }
        return 1f - previous[b.length].toFloat() / maxLen
    }

    /**
     * Confidence that a provider candidate is the right artwork for a song.
     * Album + artist matches dominate; title alone is never enough, so an
     * unrelated song with a similar title cannot pass the threshold.
     */
    fun confidence(
        songTitle: String,
        songArtist: String,
        songAlbum: String,
        candidateTitle: String,
        candidateArtist: String,
        candidateAlbum: String
    ): Float {
        val artistScore = if (isUnknown(songArtist) || candidateArtist.isBlank()) 0.4f
            else similarity(songArtist, candidateArtist)
        val albumKnown = !isUnknown(songAlbum)
        val albumScore = when {
            !albumKnown -> 0f
            candidateAlbum.isBlank() -> 0.3f
            else -> similarity(songAlbum, candidateAlbum)
        }
        val titleScore = similarity(songTitle, candidateTitle)
        val score = if (albumKnown) {
            0.45f * albumScore + 0.35f * artistScore + 0.20f * titleScore
        } else {
            0.55f * titleScore + 0.45f * artistScore
        }
        // Hard gates: wrong artist or wrong album cannot be rescued by title.
        if (!isUnknown(songArtist) && candidateArtist.isNotBlank() && artistScore < 0.45f) {
            return minOf(score, 0.4f)
        }
        if (albumKnown && candidateAlbum.isNotBlank() && albumScore < 0.4f) {
            return minOf(score, 0.45f)
        }
        return score.coerceIn(0f, 1f)
    }

    /** Minimum confidence accepted as genuine artwork. */
    const val CONFIDENCE_THRESHOLD = 0.72f

    /**
     * Cache key shared by every track of the same album (artist + album),
     * falling back to title + artist when the album is unknown.
     */
    fun cacheKey(title: String, artist: String, album: String): String {
        val basis = if (!isUnknown(album)) {
            "album|${normalize(artist)}|${normalize(album)}"
        } else {
            "track|${normalize(artist)}|${normalize(title)}"
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(basis.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    /** Deterministic seed for the generated fallback artwork. */
    fun fallbackSeed(artist: String, album: String, title: String): Int {
        val basis = normalize("$artist $album $title")
        var hash = 0x811c9dc5.toInt()
        for (char in basis) {
            hash = hash xor char.code
            hash *= 0x01000193
        }
        return hash and 0x7fffffff
    }

    /** Initials shown on generated fallback artwork, e.g. "ES" for Ed Sheeran. */
    fun initials(artist: String, album: String): String {
        val source = when {
            !isUnknown(artist) -> artist
            !isUnknown(album) -> album
            else -> "ICE"
        }
        val words = source.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        return when {
            words.isEmpty() -> "ICE"
            words.size == 1 -> if (words[0].length <= 3) words[0].uppercase() else words[0].take(2).uppercase()
            else -> (words[0].take(1) + words[1].take(1)).uppercase()
        }
    }
}
