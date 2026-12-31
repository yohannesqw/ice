package com.pro.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v2.12 permanent metadata preservation: pure-logic tests. */
class PermanentMetadataTest {

    private fun entry(
        key: String = "k1",
        manual: Boolean = false,
        edited: Boolean = false,
        updatedAt: Long = 100
    ) = ManifestEntry(
        stableKey = key, title = "Song", artist = "Artist", album = "Album",
        durationMs = 200_000, mediaStoreId = 42,
        artworkFile = "art_abc.jpg", artworkHash = "abc",
        artworkSource = if (manual) "manual" else "itunes",
        artworkWidth = 600, artworkHeight = 600, artworkManual = manual,
        lyricsSyncedFile = "lyr_k1.lrc",
        lyricsEditedFile = if (edited) "lyr_k1_edited.lrc" else "",
        lyricsEdited = edited, lyricsOffsetMs = 250, updatedAt = updatedAt
    )

    @Test fun stableKeyIgnoresCasePunctuationAndFeatNoise() {
        val a = PermanentCore.stableKey("Song (feat. X)", "The Artist!", "Album", 200_000)
        val b = PermanentCore.stableKey("song", "artist", "album", 201_000)
        assertEquals(a, b)
    }

    @Test fun stableKeyDiffersForDifferentSongs() {
        assertNotEquals(
            PermanentCore.stableKey("One", "Artist", "Album", 200_000),
            PermanentCore.stableKey("Two", "Artist", "Album", 200_000)
        )
    }

    @Test fun manifestRoundTrip() {
        val manifest = MetadataManifest(
            appVersion = "2.12.0", updatedAt = 123,
            entries = listOf(entry(manual = true, edited = true)),
            globalArtworkFile = "global_x.jpg", globalArtworkHash = "x",
            globalArtworkConfig = "cfg"
        )
        val parsed = PermanentCore.manifestFromJson(PermanentCore.manifestToJson(manifest))
        assertEquals(manifest.entries, parsed?.entries)
        assertEquals("global_x.jpg", parsed?.globalArtworkFile)
        assertEquals("cfg", parsed?.globalArtworkConfig)
    }

    @Test fun corruptManifestRejected() {
        assertNull(PermanentCore.manifestFromJson("not json"))
        assertNull(PermanentCore.manifestFromJson("""{"schemaVersion":99,"entries":[]}"""))
        val good = PermanentCore.manifestToJson(
            MetadataManifest(entries = listOf(entry()))
        )
        val tampered = good.replace("\"Song\"", "\"Other\"")
        assertNull(PermanentCore.manifestFromJson(tampered))
    }

    @Test fun mergeNeverDowngradesManualArtworkOrEditedLyrics() {
        val manual = entry(manual = true, edited = true, updatedAt = 100)
        val newerAuto = entry(manual = false, edited = false, updatedAt = 999)
            .copy(artworkFile = "art_new.jpg", artworkHash = "new")
        val merged = PermanentCore.mergeEntries(manual, newerAuto)
        assertTrue(merged.artworkManual)
        assertEquals("art_abc.jpg", merged.artworkFile)
        assertTrue(merged.lyricsEdited)
        assertEquals("lyr_k1_edited.lrc", merged.lyricsEditedFile)
    }

    @Test fun matchingLayers() {
        val entries = listOf(entry())
        val byId = PermanentCore.matchEntry(
            PermanentCore.TrackFingerprint(42, "Renamed", "Who", "What", 1), entries
        )
        assertEquals(PermanentCore.MatchLayer.MEDIASTORE_ID, byId.second)
        val key = PermanentCore.stableKey("Song", "Artist", "Album", 200_000)
        val byKey = PermanentCore.matchEntry(
            PermanentCore.TrackFingerprint(7, "Song", "Artist", "Album", 200_000),
            listOf(entry(key = key).copy(mediaStoreId = 0))
        )
        assertEquals(PermanentCore.MatchLayer.STABLE_KEY, byKey.second)
        val fuzzy = PermanentCore.matchEntry(
            PermanentCore.TrackFingerprint(7, "Song", "Artist", "Single", 201_500),
            listOf(entry(key = "other").copy(mediaStoreId = 0))
        )
        assertEquals(PermanentCore.MatchLayer.FUZZY, fuzzy.second)
        val none = PermanentCore.matchEntry(
            PermanentCore.TrackFingerprint(7, "Different", "Someone", "Else", 90_000),
            entries
        )
        assertEquals(PermanentCore.MatchLayer.NONE, none.second)
        assertNull(none.first)
    }

    @Test fun qualityTiersAndScore() {
        assertEquals(0, PermanentCore.qualityTier(50, 50))
        assertEquals(1, PermanentCore.qualityTier(300, 300))
        assertEquals(2, PermanentCore.qualityTier(600, 600))
        assertEquals(3, PermanentCore.qualityTier(1200, 1200))
        assertTrue(
            PermanentCore.qualityScore(1200, 1200) >
                PermanentCore.qualityScore(300, 300)
        )
        assertTrue(
            PermanentCore.qualityScore(1000, 1000) >
                PermanentCore.qualityScore(1000, 400)
        )
        assertEquals(0f, PermanentCore.qualityScore(0, 0))
    }

    @Test fun upgradeDecisionProtectsManual() {
        assertEquals(
            PermanentCore.UpgradeDecision.KEEP_MANUAL,
            PermanentCore.upgradeDecision(200, 200, true, true, 1500, 1500, 0.99f, "both")
        )
    }

    @Test fun upgradeDecisionFillAndUpgrade() {
        assertEquals(
            PermanentCore.UpgradeDecision.APPLY_FILL,
            PermanentCore.upgradeDecision(0, 0, false, false, 1000, 1000, 0.9f, "both")
        )
        assertEquals(
            PermanentCore.UpgradeDecision.APPLY_UPGRADE,
            PermanentCore.upgradeDecision(250, 250, false, true, 1000, 1000, 0.9f, "both")
        )
        // Marginal gain is not worth replacing.
        assertEquals(
            PermanentCore.UpgradeDecision.KEEP_NOT_BETTER,
            PermanentCore.upgradeDecision(600, 600, false, true, 650, 650, 0.9f, "both")
        )
        // Fill-only mode never upgrades.
        assertEquals(
            PermanentCore.UpgradeDecision.KEEP_NOT_BETTER,
            PermanentCore.upgradeDecision(250, 250, false, true, 1000, 1000, 0.9f, "fill")
        )
    }

    @Test fun upgradeDecisionReviewAndReject() {
        assertEquals(
            PermanentCore.UpgradeDecision.REVIEW,
            PermanentCore.upgradeDecision(0, 0, false, false, 1000, 1000, 0.55f, "both")
        )
        assertEquals(
            PermanentCore.UpgradeDecision.REJECT_LOW_CONFIDENCE,
            PermanentCore.upgradeDecision(0, 0, false, false, 1000, 1000, 0.3f, "both")
        )
        assertEquals(
            PermanentCore.UpgradeDecision.REVIEW,
            PermanentCore.upgradeDecision(0, 0, false, false, 1000, 1000, 0.95f, "review")
        )
    }

    @Test fun wrongArtistNeverPasses() {
        val confidence = PermanentCore.candidateConfidence(
            "Discovery", "Daft Punk", "Discovery", 2001,
            "Discovery", "Totally Different Band", "Discovery", 2001,
            hasIdentifier = true
        )
        assertTrue(confidence < PermanentCore.REVIEW_CONFIDENCE)
    }

    @Test fun rightArtistAlbumPasses() {
        val confidence = PermanentCore.candidateConfidence(
            "One More Time", "Daft Punk", "Discovery", 2001,
            "One More Time", "Daft Punk", "Discovery", 2001
        )
        assertTrue(confidence >= PermanentCore.AUTO_APPLY_CONFIDENCE)
    }

    @Test fun lyricsPriorityEditedWins() {
        assertEquals(
            PermanentCore.LyricsKind.EDITED,
            PermanentCore.chooseLyrics(true, true, true, preferSynced = true)
        )
        assertEquals(
            PermanentCore.LyricsKind.SYNCED,
            PermanentCore.chooseLyrics(false, true, true, preferSynced = true)
        )
        assertEquals(
            PermanentCore.LyricsKind.PLAIN,
            PermanentCore.chooseLyrics(false, true, true, preferSynced = false)
        )
        assertEquals(
            PermanentCore.LyricsKind.NONE,
            PermanentCore.chooseLyrics(false, false, false, preferSynced = true)
        )
        assertFalse(PermanentCore.mayStoreProviderLyrics(existingEdited = true))
        assertTrue(PermanentCore.mayStoreProviderLyrics(existingEdited = false))
    }

    @Test fun artworkFileNameDedupesByHash() {
        val hash = PermanentCore.sha256Hex(byteArrayOf(1, 2, 3))
        assertEquals(
            PermanentCore.artworkFileName(hash, "jpg"),
            PermanentCore.artworkFileName(hash, ".jpg")
        )
        assertNotEquals(
            PermanentCore.artworkFileName(hash, "jpg"),
            PermanentCore.artworkFileName(PermanentCore.sha256Hex(byteArrayOf(4)), "jpg")
        )
    }

    @Test fun deezerFixtureParses() {
        // Captured shape from api.deezer.com/search/album (2026-12-28).
        val json = """{"data":[{"id":302127,"title":"Discovery",
            "cover_big":"https://cdn-images.dzcdn.net/images/cover/5718/500x500.jpg",
            "cover_xl":"https://cdn-images.dzcdn.net/images/cover/5718/1000x1000.jpg",
            "artist":{"id":27,"name":"Daft Punk"}}]}"""
        val candidates = PermanentCore.parseDeezer(
            json, "One More Time", "Daft Punk", "Discovery", 2001
        )
        assertEquals(1, candidates.size)
        assertTrue(candidates[0].imageUrl.contains("1000x1000"))
        assertTrue(candidates[0].confidence >= PermanentCore.AUTO_APPLY_CONFIDENCE)
    }

    @Test fun deezerWrongArtistRejected() {
        val json = """{"data":[{"id":1,"title":"Discovery",
            "cover_xl":"https://example.invalid/1000x1000.jpg",
            "artist":{"id":2,"name":"Someone Else"}}]}"""
        val candidates = PermanentCore.parseDeezer(
            json, "One More Time", "Daft Punk", "Discovery", 2001
        )
        assertTrue(candidates[0].confidence < PermanentCore.REVIEW_CONFIDENCE)
    }

    @Test fun itunesFixtureParses() {
        val json = """{"results":[{"trackName":"One More Time","artistName":"Daft Punk",
            "collectionName":"Discovery","collectionId":123,
            "releaseDate":"2001-03-07T08:00:00Z",
            "artworkUrl100":"https://is1-ssl.mzstatic.com/image/thumb/x/100x100bb.jpg"}]}"""
        val candidates = PermanentCore.parseITunes(
            json, "One More Time", "Daft Punk", "Discovery", 2001, "1200x1200"
        )
        assertEquals(1, candidates.size)
        assertTrue(candidates[0].imageUrl.contains("1200x1200"))
        assertEquals(2001, candidates[0].year)
        assertTrue(candidates[0].confidence >= PermanentCore.AUTO_APPLY_CONFIDENCE)
    }

    @Test fun migrationMappingPreservesFlags() {
        // The migration maps private manual_<id>.jpg -> manual entry and
        // Room manual lyrics -> edited entry; merge must keep both flags
        // when a later provider record for the same track arrives.
        val migrated = entry(manual = true, edited = true, updatedAt = 50)
        val provider = entry(manual = false, edited = false, updatedAt = 5000)
        val merged = PermanentCore.mergeManifests(
            MetadataManifest(entries = listOf(migrated)),
            MetadataManifest(entries = listOf(provider))
        )
        assertEquals(1, merged.entries.size)
        assertTrue(merged.entries[0].artworkManual)
        assertTrue(merged.entries[0].lyricsEdited)
    }
}
