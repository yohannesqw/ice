package com.pro.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v2.13: manifest schema 2, playlist IO, smart playlists, library health. */
class LibraryV213Test {

    private fun ref(key: String, title: String = "Song $key", count: Int = 0) =
        PreservedTrackRef(
            stableKey = key, title = title, artist = "Artist", album = "Album",
            durationMs = 200_000, mediaStoreId = 7, path = "/Music/$title.mp3",
            addedAt = 100, count = count
        )

    private fun libraryManifest() = MetadataManifest(
        appVersion = "2.13.0", updatedAt = 500,
        entries = listOf(
            ManifestEntry(
                stableKey = "k1", title = "One", artist = "Artist",
                album = "Album", durationMs = 200_000, artworkFile = "art_x.jpg",
                artworkHash = "x", updatedAt = 100
            )
        ),
        favorites = listOf(ref("k1", "One")),
        playlists = listOf(
            PreservedPlaylist(
                id = "pl-1000", name = "Drive", createdAt = 1000, updatedAt = 2000,
                tracks = listOf(ref("k1", "One"), ref("k2", "Two"))
            )
        ),
        listeningEvents = listOf(
            PreservedListeningEvent(
                stableKey = "k1", songId = 7, title = "One", artist = "Artist",
                album = "Album", genre = "Rock", startedAtMs = 10_000,
                listenedMs = 180_000, trackDurationMs = 200_000,
                sessionId = 3, playGroupId = 4
            )
        ),
        recognitionHistory = listOf(
            PreservedRecognition(
                title = "Heard", artist = "Someone", album = "Record",
                mode = "nearby", provider = "acrcloud", timestampMs = 20_000,
                confidence = 0.9, externalIdsJson = "{}", linksJson = "{}"
            )
        ),
        settings = mapOf("theme_id" to "s:midnight", "crossfade" to "i:4"),
        playCounts = listOf(ref("k1", "One", count = 12)),
        history = listOf(ref("k2", "Two")),
        smartPlaylists = listOf(
            SmartPlaylistDef(
                id = "smart-1", name = "Rock favorites",
                rules = listOf(
                    SmartRule(SmartField.GENRE, SmartOperator.CONTAINS, "rock"),
                    SmartRule(SmartField.FAVORITE, SmartOperator.IS_TRUE)
                ),
                sort = SmartSort.MOST_PLAYED, limit = 25,
                createdAt = 100, updatedAt = 200
            )
        )
    )

    @Test fun manifestV2RoundTrip() {
        val manifest = libraryManifest()
        val parsed = PermanentCore.manifestFromJson(
            PermanentCore.manifestToJson(manifest)
        )
        assertNotNull(parsed)
        assertEquals(2, parsed!!.schemaVersion)
        assertEquals(manifest.entries, parsed.entries)
        assertEquals(manifest.favorites, parsed.favorites)
        assertEquals(manifest.playlists, parsed.playlists)
        assertEquals(manifest.listeningEvents, parsed.listeningEvents)
        assertEquals(manifest.recognitionHistory, parsed.recognitionHistory)
        assertEquals(manifest.settings, parsed.settings)
        assertEquals(manifest.playCounts, parsed.playCounts)
        assertEquals(manifest.history, parsed.history)
        assertEquals(manifest.smartPlaylists, parsed.smartPlaylists)
    }

    @Test fun schema1ManifestStillReadable() {
        // A v2.12 manifest: schema 1, no library sections, entries hash only.
        val entry = ManifestEntry(
            stableKey = "k1", title = "One", artist = "Artist", album = "Album",
            durationMs = 200_000, artworkFile = "art_x.jpg", artworkHash = "x",
            updatedAt = 100
        )
        val json = """
            {"schemaVersion":1,"app":"ICE","appVersion":"2.12.0","updatedAt":123,
             "globalArtworkFile":"","globalArtworkHash":"","globalArtworkConfig":"",
             "entries":[{"stableKey":"k1","title":"One","artist":"Artist",
               "album":"Album","albumArtist":"","year":0,"durationMs":200000,
               "sizeBytes":0,"mediaStoreId":0,"artworkFile":"art_x.jpg",
               "artworkHash":"x","artworkSource":"","artworkWidth":0,
               "artworkHeight":0,"artworkManual":false,"artworkVersion":0,
               "lyricsSyncedFile":"","lyricsPlainFile":"","lyricsEditedFile":"",
               "lyricsSource":"","lyricsEdited":false,"lyricsOffsetMs":0,
               "lyricsLanguage":"","lyricsRetrievedAt":0,"updatedAt":100,
               "lastVerifiedAt":0,"lastArtworkCheckAt":0}],
             "entriesHash":"${PermanentCore.entriesHash(listOf(entry))}"}
        """.trimIndent()
        val parsed = PermanentCore.manifestFromJson(json)
        assertNotNull(parsed)
        assertEquals(1, parsed!!.schemaVersion)
        assertEquals(listOf(entry), parsed.entries)
        assertTrue(parsed.favorites.isEmpty())
        assertTrue(parsed.playlists.isEmpty())
        assertTrue(parsed.settings.isEmpty())
    }

    @Test fun tamperedLibrarySectionRejected() {
        val json = PermanentCore.manifestToJson(libraryManifest())
        val tampered = json.replace("\"Drive\"", "\"Hacked\"")
        assertNull(PermanentCore.manifestFromJson(tampered))
    }

    @Test fun mergeNeverDeletesLibraryData() {
        val base = libraryManifest()
        val incoming = MetadataManifest(
            updatedAt = 400, // older: must not downgrade settings or names
            favorites = listOf(ref("k9", "Nine")),
            playlists = listOf(
                PreservedPlaylist(
                    id = "pl-1000", name = "Old name", createdAt = 1000,
                    updatedAt = 1500, tracks = listOf(ref("k3", "Three"))
                ),
                PreservedPlaylist(
                    id = "pl-3000", name = "Chill", createdAt = 3000,
                    updatedAt = 3000, tracks = listOf(ref("k2", "Two"))
                )
            ),
            listeningEvents = listOf(
                base.listeningEvents[0], // duplicate identity
                base.listeningEvents[0].copy(startedAtMs = 99_000, playGroupId = 9)
            ),
            settings = mapOf("theme_id" to "s:spotify", "sort_mode" to "s:Artist"),
            playCounts = listOf(ref("k1", "One", count = 3)) // lower: keep 12
        )
        val merged = PermanentCore.mergeManifests(base, incoming)
        assertEquals(setOf("k1", "k9"), merged.favorites.map { it.stableKey }.toSet())
        assertEquals(2, merged.playlists.size)
        val drive = merged.playlists.first { it.id == "pl-1000" }
        assertEquals("Drive", drive.name)
        assertEquals(
            listOf("k1", "k2", "k3"), drive.tracks.map { it.stableKey }
        )
        assertEquals(2, merged.listeningEvents.size)
        assertEquals("s:midnight", merged.settings["theme_id"])
        assertEquals("s:Artist", merged.settings["sort_mode"])
        assertEquals(12, merged.playCounts.first { it.stableKey == "k1" }.count)
        assertEquals(1, merged.recognitionHistory.size)
        assertEquals(1, merged.smartPlaylists.size)
    }

    @Test fun newerSettingsWinMerge() {
        val base = libraryManifest().copy(updatedAt = 100)
        val incoming = MetadataManifest(
            updatedAt = 900, settings = mapOf("theme_id" to "s:spotify")
        )
        val merged = PermanentCore.mergeManifests(base, incoming)
        assertEquals("s:spotify", merged.settings["theme_id"])
        assertEquals("i:4", merged.settings["crossfade"])
    }

    // -- Playlist IO --------------------------------------------------------

    private val library = listOf(
        LibraryTrackInfo(1, "/storage/emulated/0/Music/Artist/One.mp3", "One", "Artist", "Album", 200_000),
        LibraryTrackInfo(2, "/storage/emulated/0/Music/Artist/Two.flac", "Two", "Artist", "Album", 180_000),
        LibraryTrackInfo(3, "/storage/emulated/0/Download/Three.mp3", "Three", "Other", "Record", 150_000)
    )

    @Test fun m3uParseExtinfAndPlaylistName() {
        val parsed = PlaylistIO.parseM3u(
            """
            #EXTM3U
            #PLAYLIST:Road Trip
            #EXTINF:200,Artist - One
            /storage/emulated/0/Music/Artist/One.mp3
            #EXTINF:-1,Two
            Artist/Two.flac
            """.trimIndent(),
            "fallback"
        )
        assertEquals("Road Trip", parsed.name)
        assertEquals(2, parsed.entries.size)
        assertEquals("Artist", parsed.entries[0].artist)
        assertEquals("One", parsed.entries[0].title)
        assertEquals(200L, parsed.entries[0].durationSec)
        assertEquals("Two", parsed.entries[1].title)
    }

    @Test fun m3uWriteThenParseRoundTrip() {
        val text = PlaylistIO.writeM3u(
            "Drive",
            listOf(
                PlaylistIO.ExportTrack("/Music/One.mp3", "One", "Artist", 200_000),
                PlaylistIO.ExportTrack(null, "Two", "Artist", 180_000)
            )
        )
        val parsed = PlaylistIO.parseM3u(text, "x")
        assertEquals("Drive", parsed.name)
        assertEquals(2, parsed.entries.size)
        assertEquals("/Music/One.mp3", parsed.entries[0].path)
        assertEquals("Two", parsed.entries[1].title)
    }

    @Test fun plsParse() {
        val parsed = PlaylistIO.parse(
            """
            [playlist]
            File1=/Music/One.mp3
            Title1=Artist - One
            Length1=200
            File2=Two.flac
            Title2=Artist - Two
            Length2=180
            NumberOfEntries=2
            Version=2
            """.trimIndent(),
            "My PLS"
        )
        assertEquals("pls", parsed.format)
        assertEquals("My PLS", parsed.name)
        assertEquals(2, parsed.entries.size)
        assertEquals("One", parsed.entries[0].title)
        assertEquals(180L, parsed.entries[1].durationSec)
    }

    @Test fun matchByPathRelativeAndMetadata() {
        val entries = listOf(
            // Absolute path, different mount prefix handled by suffix.
            PlaylistFileEntry("/sdcard/Music/Artist/One.mp3"),
            // Relative path.
            PlaylistFileEntry("Artist/Two.flac"),
            // No usable path: EXTINF metadata.
            PlaylistFileEntry("gone/whatever.mp3", title = "Three", artist = "Other", durationSec = 150),
            // Duplicate of the first.
            PlaylistFileEntry("/storage/emulated/0/Music/Artist/One.mp3"),
            // Truly missing.
            PlaylistFileEntry("/Music/Ghost.mp3", title = "Ghost", artist = "Nobody")
        )
        val result = PlaylistIO.matchEntries(entries, library)
        assertEquals(listOf(1L, 2L, 3L), result.matchedSongIds)
        assertEquals(1, result.duplicatesSkipped)
        assertEquals(1, result.unmatched.size)
        assertEquals("Ghost", result.unmatched[0].title)
    }

    @Test fun matchByFileNameTitleWhenNoExtinf() {
        val result = PlaylistIO.matchEntries(
            listOf(PlaylistFileEntry("../Music/03 - Three.mp3")),
            library
        )
        assertEquals(listOf(3L), result.matchedSongIds)
    }

    @Test fun normalizePathHandlesFileUrlsAndBackslashes() {
        assertEquals(
            "/storage/emulated/0/Music/A B.mp3",
            PlaylistIO.normalizePath("file:///storage/emulated/0/Music/A%20B.mp3")
        )
        assertEquals(
            "Music/Artist/One.mp3",
            PlaylistIO.normalizePath("Music\\Artist\\.\\One.mp3")
        )
        assertEquals(
            "Artist/One.mp3",
            PlaylistIO.normalizePath("Music/../Artist/One.mp3")
        )
    }

    // -- Smart playlists ----------------------------------------------------

    private val now = 1_700_000_000_000L
    private fun facts(
        id: Long, title: String, genre: String = "Rock", playCount: Int = 0,
        favorite: Boolean = false, hasArtwork: Boolean = true,
        hasLyrics: Boolean = true, dateAddedDaysAgo: Long = 100,
        lastPlayedDaysAgo: Long = -1, playsThisMonth: Int = 0, year: Int = 2020
    ) = TrackFacts(
        songId = id, title = title, artist = "Artist", album = "Album",
        genre = genre, year = year, durationMs = 200_000,
        dateAddedSec = (now - dateAddedDaysAgo * 86_400_000L) / 1000,
        playCount = playCount, playsThisMonth = playsThisMonth,
        lastPlayedMs = if (lastPlayedDaysAgo < 0) 0
            else now - lastPlayedDaysAgo * 86_400_000L,
        favorite = favorite, hasArtwork = hasArtwork, hasLyrics = hasLyrics
    )

    private val catalog = listOf(
        facts(1, "Alpha", playCount = 10, favorite = true, dateAddedDaysAgo = 2,
            lastPlayedDaysAgo = 1, playsThisMonth = 4),
        facts(2, "Beta", genre = "Jazz", playCount = 0, hasArtwork = false),
        facts(3, "Gamma", playCount = 3, hasLyrics = false, dateAddedDaysAgo = 5,
            lastPlayedDaysAgo = 40, playsThisMonth = 1),
        facts(4, "Delta", genre = "Jazz", playCount = 10, favorite = true,
            playsThisMonth = 4)
    )

    @Test fun smartRulesAndTogether() {
        val def = SmartPlaylistDef(
            id = "s1", name = "Rock favorites",
            rules = listOf(
                SmartRule(SmartField.GENRE, SmartOperator.CONTAINS, "rock"),
                SmartRule(SmartField.FAVORITE, SmartOperator.IS_TRUE),
                SmartRule(SmartField.PLAY_COUNT, SmartOperator.GREATER_EQUAL, "5")
            )
        )
        val result = SmartPlaylists.evaluate(def, catalog, now)
        assertEquals(listOf(1L), result.map { it.songId })
    }

    @Test fun smartPresets() {
        val presets = SmartPlaylists.presets().associateBy { it.presetId }
        fun ids(preset: String) = SmartPlaylists
            .evaluate(presets.getValue(preset), catalog, now)
            .map { it.songId }
        assertEquals(listOf(1L, 3L), ids("recently-added"))
        assertEquals(listOf(1L, 4L, 3L), ids("most-played"))
        assertEquals(listOf(2L), ids("never-played"))
        assertEquals(listOf(1L, 4L), ids("favorites"))
        assertEquals(listOf(2L), ids("missing-artwork"))
        assertEquals(listOf(3L), ids("missing-lyrics"))
        assertEquals(listOf(1L), ids("recently-played"))
        assertEquals(listOf(1L, 4L, 3L), ids("top-this-month"))
    }

    @Test fun smartSortAndLimit() {
        val def = SmartPlaylistDef(
            id = "s2", name = "Top 2",
            rules = listOf(SmartRule(SmartField.PLAY_COUNT, SmartOperator.GREATER, "0")),
            sort = SmartSort.MOST_PLAYED, limit = 2
        )
        val result = SmartPlaylists.evaluate(def, catalog, now)
        assertEquals(listOf(1L, 4L), result.map { it.songId })
    }

    @Test fun smartDefJsonRoundTripAndBadRulesDropped() {
        val def = SmartPlaylistDef(
            id = "s3", name = "Custom",
            rules = listOf(
                SmartRule(SmartField.ARTIST, SmartOperator.NOT_CONTAINS, "x"),
                SmartRule(SmartField.YEAR, SmartOperator.GREATER_EQUAL, "2010")
            ),
            sort = SmartSort.YEAR_NEWEST, limit = 10, createdAt = 1, updatedAt = 2
        )
        val decoded = SmartPlaylists.decodeDefs(SmartPlaylists.encodeDefs(listOf(def)))
        assertEquals(listOf(def), decoded)
        assertTrue(SmartPlaylists.decodeDefs("not json").isEmpty())
        assertTrue(SmartPlaylists.decodeDefs(null).isEmpty())
    }

    @Test fun numericRuleWithBadValueMatchesNothing() {
        val rule = SmartRule(SmartField.PLAY_COUNT, SmartOperator.GREATER, "abc")
        assertFalse(SmartPlaylists.matches(rule, catalog[0], now))
    }

    // -- Library health -----------------------------------------------------

    @Test fun healthClassification() {
        val issues = LibraryHealth.classify(
            probes = listOf(
                TrackProbeInput(1, "One", "Artist", readable = true, probeOk = true),
                TrackProbeInput(2, "Two", "Artist", readable = false, probeOk = null),
                TrackProbeInput(3, "Three", "Other", readable = true, probeOk = false,
                    probeError = "no audio track")
            ),
            playlistEntries = listOf(
                PlaylistEntryInput(9, "Drive", 1, existsInLibrary = true),
                PlaylistEntryInput(
                    9, "Drive", 42, existsInLibrary = false,
                    preservedTitle = "One", preservedArtist = "Artist",
                    preservedAlbum = "Album", preservedDurationMs = 200_000
                )
            ),
            metadata = listOf(
                OrphanMetadataInput("k1", "One", "Artist", "Album", 200_000,
                    artworkFile = "art_x.jpg", matchedSongId = 1),
                OrphanMetadataInput("k2", "Two", "Artist", "Album", 180_000,
                    artworkFile = "art_y.jpg", matchedSongId = 0),
                OrphanMetadataInput("k3", "Ghost", "Nobody", "", 0,
                    lyricsFiles = listOf("lyr_k3.lrc"), matchedSongId = 0)
            ),
            referencedFiles = setOf("art_x.jpg", "art_y.jpg", "lyr_k3.lrc"),
            permanentFiles = listOf("artwork/art_x.jpg", "lyrics/lyr_orphan.lrc"),
            library = library
        )
        val byKind = issues.groupBy { it.kind }
        assertEquals(1, byKind[HealthIssueKind.MISSING_FILE]?.size)
        assertEquals(2L, byKind[HealthIssueKind.MISSING_FILE]!![0].songId)
        assertEquals(1, byKind[HealthIssueKind.CORRUPT_FILE]?.size)
        assertEquals(1, byKind[HealthIssueKind.BROKEN_PLAYLIST_ENTRY]?.size)
        // Broken entry for "One" rematches to library song 1.
        assertEquals(1L, byKind[HealthIssueKind.BROKEN_PLAYLIST_ENTRY]!![0].rematchSongId)
        assertEquals(2, byKind[HealthIssueKind.ORPHAN_METADATA]?.size)
        val orphanTwo = byKind[HealthIssueKind.ORPHAN_METADATA]!!
            .first { it.stableKey == "k2" }
        assertEquals(2L, orphanTwo.rematchSongId)
        assertEquals(1, byKind[HealthIssueKind.ORPHAN_FILE]?.size)
        assertEquals("lyrics/lyr_orphan.lrc", byKind[HealthIssueKind.ORPHAN_FILE]!![0].fileName)
    }

    @Test fun healthRematchRejectsDifferentSong() {
        assertNull(
            LibraryHealth.rematch("Completely Different", "Stranger", "", 0, library)
        )
        assertNotNull(LibraryHealth.rematch("One", "Artist", "Album", 200_000, library))
    }
}
