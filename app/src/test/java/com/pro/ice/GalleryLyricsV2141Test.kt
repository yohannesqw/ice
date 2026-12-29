package com.pro.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v2.14.1: gallery-hidden storage + bulk lyrics selection. */
class GalleryLyricsV2141Test {

    @Test fun artworkNeverLivesInPictures() {
        val path = GalleryStorageCore.relativePathFor("artwork/abc.jpg")
        assertEquals("Download/ICE/Metadata/artwork", path)
        assertFalse(GalleryStorageCore.isGalleryVisiblePath(path))
        assertFalse(
            GalleryStorageCore.isGalleryVisiblePath(
                GalleryStorageCore.relativePathFor("artists/x/profile.json")
            )
        )
        assertEquals(
            "Download/ICE/Metadata",
            GalleryStorageCore.relativePathFor("manifest.json")
        )
        assertEquals(
            "Download/ICE/Metadata/lyrics",
            GalleryStorageCore.relativePathFor("lyrics/a.lrc")
        )
    }

    @Test fun onlyIceLegacyFolderIsMigratable() {
        assertTrue(
            GalleryStorageCore.isLegacyIceGalleryPath(
                "Pictures/ICE/Metadata/artwork"
            )
        )
        assertFalse(
            GalleryStorageCore.isLegacyIceGalleryPath("Pictures/Camera")
        )
        assertFalse(
            GalleryStorageCore.isLegacyIceGalleryPath("Pictures/ICE Wrapped")
        )
        assertTrue(GalleryStorageCore.isGalleryVisiblePath("DCIM/Camera"))
    }

    @Test fun migrationPlanSkipsIdenticalHiddenCopies() {
        val plan = GalleryStorageCore.migrationPlan(
            legacy = listOf("a.jpg" to "h1", "b.jpg" to "h2", "c.jpg" to "h3"),
            hidden = mapOf("a.jpg" to "h1", "b.jpg" to "different")
        )
        assertEquals(listOf(false, true, true), plan.map { it.copyNeeded })
    }

    private fun candidate(id: Long, title: String, artist: String) =
        BulkLyricsCore.Candidate(id, title, artist)

    @Test fun bulkSelectsOnlyMissingAndDedupes() {
        val songs = listOf(
            candidate(1, "Song A", "Artist"),
            candidate(2, "Song A (Remaster)", "Artist"),
            candidate(3, "Song B", "Artist"),
            candidate(4, "Song C", "Artist")
        )
        val selection = BulkLyricsCore.select(
            songs, existingIds = setOf(4), failures = emptyMap(),
            nowMs = 1_000_000L, force = false
        )
        assertEquals(1, selection.skippedExisting)
        assertEquals(3, selection.queuedSongs)
        // Remaster suffix cleans to the same dedupe key as the original.
        assertTrue(selection.groups.any { it.songIds == listOf(1L, 2L) })
    }

    @Test fun bulkNotFoundCooldownAndForce() {
        val now = 100L * 24 * 60 * 60 * 1000
        val songs = listOf(candidate(1, "A", "X"), candidate(2, "B", "X"))
        val failures = mapOf(
            1L to (now - 1000L to "not_found"),
            2L to (now - BulkLyricsCore.NOT_FOUND_COOLDOWN_MS - 1 to "not_found")
        )
        val auto = BulkLyricsCore.select(songs, emptySet(), failures, now, false)
        assertEquals(1, auto.skippedCooldown)
        assertEquals(1, auto.queuedSongs)
        val forced = BulkLyricsCore.select(songs, emptySet(), failures, now, true)
        assertEquals(0, forced.skippedCooldown)
        assertEquals(2, forced.queuedSongs)
    }

    @Test fun bulkProgressMathAndSummary() {
        val progress = BulkLyricsCore.Progress(
            running = true, total = 10, done = 4, found = 3, review = 1
        )
        assertEquals(0.4f, progress.fraction, 0.001f)
        assertTrue(progress.summary().contains("4 of 10"))
        assertTrue(progress.summary().contains("1 need review"))
        val done = BulkLyricsCore.Progress(
            total = 10, done = 10, found = 7, notFound = 2, failed = 1
        )
        assertTrue(done.summary().contains("7 downloaded"))
        assertEquals(0f, BulkLyricsCore.Progress().fraction, 0.001f)
    }

    @Test fun queuePersistenceRoundTripLarge() {
        val ids = (1L..500L).toList()
        assertEquals(ids, QueueCore.deserialize(QueueCore.serialize(ids)))
        assertEquals(emptyList<Long>(), QueueCore.deserialize(""))
        assertEquals(emptyList<Long>(), QueueCore.deserialize(null))
    }

    @Test fun queueAdvancePreservesCountAndOrder() {
        val ids = (1L..500L).toList()
        var index = 0
        repeat(50) { index = QueueCore.advance(ids, index, repeatAll = false) }
        assertEquals(50, index)
        assertEquals(500, ids.size)
        assertEquals(51L, ids[index])
        // End of queue without repeat stays; with repeat wraps (legitimate).
        assertEquals(499, QueueCore.advance(ids, 499, repeatAll = false))
        assertEquals(0, QueueCore.advance(ids, 499, repeatAll = true))
    }

    @Test fun queueSnapshotNeverShrinksSavedQueue() {
        val saved = (1L..500L).toList()
        // Single external track snapshot must not replace the full queue.
        val kept = QueueCore.snapshotToSave(saved, listOf(42L), 0)
        assertEquals(saved, kept?.first)
        assertEquals(41, kept?.second)
        // Same-size live queue persists normally.
        val live = QueueCore.snapshotToSave(saved, saved, 10)
        assertEquals(saved to 10, live)
        // Explicit smaller queue whose track is not in saved persists.
        val fresh = QueueCore.snapshotToSave(saved, listOf(900L, 901L), 1)
        assertEquals(listOf(900L, 901L) to 1, fresh)
    }

    @Test fun queueRestoreIndexMapsThroughMissingTracks() {
        val saved = listOf(10L, 11L, 12L, 13L)
        // Saved index pointed at 12; 11 was deleted from the library.
        assertEquals(
            1,
            QueueCore.restoreIndex(saved, 2, setOf(10L, 12L, 13L))
        )
        assertEquals(0, QueueCore.restoreIndex(saved, 2, emptySet()))
    }
}
