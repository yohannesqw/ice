package com.pro.ice

/**
 * Pure logic for v2.14.1: gallery-hidden permanent storage paths and
 * bulk-lyrics queue selection. No Android dependencies (unit-tested).
 */
object GalleryStorageCore {
    /** Where a logical permanent file lives in shared storage. Images
     *  included: Download tree, never Pictures, so the Gallery and other
     *  photo apps never index ICE covers/portraits. */
    fun relativePathFor(logicalPath: String): String {
        val dir = logicalPath.substringBeforeLast('/', "")
        return when {
            logicalPath.startsWith("artwork/") -> "Download/ICE/Metadata/artwork"
            dir.isBlank() -> "Download/ICE/Metadata"
            else -> "Download/ICE/Metadata/$dir"
        }
    }

    fun isGalleryVisiblePath(relativePath: String): Boolean {
        val p = relativePath.trim('/').lowercase()
        return p.startsWith("pictures/") || p.startsWith("dcim/")
    }

    /** Only ICE's own pre-v2.14.1 metadata folder may be migrated/deleted. */
    fun isLegacyIceGalleryPath(relativePath: String): Boolean =
        relativePath.trim('/').lowercase().startsWith("pictures/ice/metadata")

    data class MigrationAction(val name: String, val copyNeeded: Boolean)

    /** Plan: copy each legacy image unless an identical hidden copy
     *  (same name + hash) already exists; delete legacy only after the
     *  hidden copy is verified by the caller. */
    fun migrationPlan(
        legacy: List<Pair<String, String>>, // name to sha256
        hidden: Map<String, String> // name to sha256
    ): List<MigrationAction> = legacy.map { (name, hash) ->
        MigrationAction(name, copyNeeded = hidden[name] != hash)
    }
}

object BulkLyricsCore {
    const val NOT_FOUND_COOLDOWN_MS = 30L * 24 * 60 * 60 * 1000
    const val ERROR_COOLDOWN_MS = 60L * 60 * 1000

    data class Candidate(val songId: Long, val title: String, val artist: String)

    data class Group(val representative: Candidate, val songIds: List<Long>)

    data class Selection(
        val groups: List<Group>,
        val totalMissing: Int,
        val skippedCooldown: Int,
        val skippedExisting: Int
    ) {
        val queuedSongs: Int get() = groups.sumOf { it.songIds.size }
    }

    fun dedupeKey(title: String, artist: String): String =
        normalizeForMatch(cleanTitle(title)) + "|" +
            normalizeForMatch(primaryArtist(artist))

    /**
     * Select tracks that still need lyrics.
     * [existingIds] covers cached, manual/edited and instrumental-marked
     * rows (never re-fetched or overwritten). Not-found tracks cool down
     * for 30 days unless [force] (explicit "download all" tap).
     * Identical title/artist tracks share one provider lookup.
     */
    fun select(
        songs: List<Candidate>,
        existingIds: Set<Long>,
        failures: Map<Long, Pair<Long, String>>,
        nowMs: Long,
        force: Boolean
    ): Selection {
        var skippedExisting = 0
        var skippedCooldown = 0
        val missing = ArrayList<Candidate>()
        for (song in songs) {
            if (song.songId in existingIds) { skippedExisting++; continue }
            val failure = failures[song.songId]
            if (failure != null && !force) {
                val cooldown = if (failure.second == "not_found") {
                    NOT_FOUND_COOLDOWN_MS
                } else ERROR_COOLDOWN_MS
                if (nowMs - failure.first < cooldown) { skippedCooldown++; continue }
            }
            missing += song
        }
        val byKey = LinkedHashMap<String, MutableList<Candidate>>()
        for (song in missing) {
            byKey.getOrPut(dedupeKey(song.title, song.artist)) { ArrayList() } += song
        }
        val groups = byKey.values.map { list ->
            Group(list.first(), list.map { it.songId })
        }
        return Selection(groups, missing.size, skippedCooldown, skippedExisting)
    }

    data class Progress(
        val running: Boolean = false,
        val paused: Boolean = false,
        val total: Int = 0,
        val done: Int = 0,
        val found: Int = 0,
        val notFound: Int = 0,
        val review: Int = 0,
        val failed: Int = 0,
        val message: String = ""
    ) {
        val fraction: Float
            get() = if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)
        fun summary(): String = when {
            running && paused -> "Paused at $done of $total · $found found"
            running -> "Downloading lyrics… $done of $total · $found found" +
                if (review > 0) " · $review need review" else ""
            total > 0 -> "Lyrics: $found downloaded, $notFound not found" +
                (if (review > 0) ", $review need review" else "") +
                if (failed > 0) ", $failed failed" else ""
            else -> message
        }
    }
}
