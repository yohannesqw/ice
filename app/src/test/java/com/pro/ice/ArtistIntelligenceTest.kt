package com.pro.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v2.14 Artist Intelligence pure-logic tests.
 *
 * Wikidata/Wikipedia fixtures follow the live-verified response shapes
 * (Mulatu Astatke, Q382901, checked 2026-12-28). MusicBrainz fixtures
 * follow the documented WS/2 JSON shape; musicbrainz.org returned
 * "server busy" from the build environment, so no live capture exists.
 */
class ArtistIntelligenceTest {

    // ---- Splitting ----------------------------------------------------

    @Test fun splitFeatMarkers() {
        assertEquals(
            listOf("Mulatu Astatke", "The Heliocentrics"),
            ArtistCore.splitArtists("Mulatu Astatke feat. The Heliocentrics")
        )
        assertEquals(
            listOf("Aster Aweke", "Teddy Afro", "Gigi"),
            ArtistCore.splitArtists("Aster Aweke featuring Teddy Afro and Gigi")
        )
        assertEquals(
            listOf("Song Artist", "Guest One", "Guest Two", "Guest Three"),
            ArtistCore.splitArtists(
                "Song Artist (feat. Guest One, Guest Two & Guest Three)"
            )
        )
        assertEquals(
            listOf("A", "B"),
            ArtistCore.splitArtists("A ft B")
        )
    }

    @Test fun splitSemicolonAndSpacedSlashOnly() {
        assertEquals(listOf("A", "B"), ArtistCore.splitArtists("A; B"))
        assertEquals(listOf("A", "B"), ArtistCore.splitArtists("A / B"))
        assertEquals(listOf("AC/DC"), ArtistCore.splitArtists("AC/DC"))
    }

    @Test fun bandNamesAreNotSplit() {
        assertEquals(
            listOf("Simon & Garfunkel"),
            ArtistCore.splitArtists("Simon & Garfunkel")
        )
        assertEquals(
            listOf("Earth, Wind & Fire"),
            ArtistCore.splitArtists("Earth, Wind & Fire")
        )
        assertEquals(
            listOf("Crosby, Stills, Nash & Young"),
            ArtistCore.splitArtists("Crosby, Stills, Nash & Young")
        )
    }

    @Test fun unknownArtistsSplitToNothing() {
        assertTrue(ArtistCore.splitArtists("Unknown Artist").isEmpty())
        assertTrue(ArtistCore.splitArtists("<unknown>").isEmpty())
        assertTrue(ArtistCore.splitArtists("").isEmpty())
        assertTrue(ArtistCore.splitArtists("Various Artists").isEmpty())
    }

    // ---- Normalization / identity -------------------------------------

    @Test fun normalizeStripsDiacriticsTheAndPunctuation() {
        assertEquals("beyonce", ArtistCore.normalizeName("The Beyoncé"))
        assertEquals("beatles", ArtistCore.normalizeName("The Beatles!"))
        assertEquals("obrien", ArtistCore.normalizeName("O'Brien"))
        assertEquals(
            "simon and garfunkel",
            ArtistCore.normalizeName("Simon & Garfunkel")
        )
    }

    @Test fun normalizePreservesEthiopicAndArabic() {
        val ethiopic = ArtistCore.normalizeName("ሙላቱ አስታጥቄ")
        assertTrue(ethiopic.contains("ሙላቱ"))
        // Arabic vowel marks are stripped, letters preserved.
        assertEquals("محمد", ArtistCore.normalizeName("مُحَمَّد"))
        assertEquals("احمد", ArtistCore.normalizeName("أحمد"))
    }

    @Test fun transliterationMatchKeyBridgesScripts() {
        assertTrue(
            ArtistCore.matchKey("ሙላቱ አስታጥቄ").startsWith("mulatu")
        )
        val similarity = ArtistCore.nameSimilarity(
            "Mulatu Astatke", "ሙላቱ አስታጥቄ"
        )
        assertTrue("similarity was $similarity", similarity >= 0.8)
    }

    @Test fun artistIdIsStableAcrossVariants() {
        assertEquals(
            ArtistCore.artistIdFor("The Beatles"),
            ArtistCore.artistIdFor("beatles")
        )
        assertNotEquals(
            ArtistCore.artistIdFor("Aster Aweke"),
            ArtistCore.artistIdFor("Teddy Afro")
        )
        assertTrue(
            ArtistCore.artistIdFor("ሙላቱ አስታጥቄ").startsWith("mulatu-")
        )
    }

    // ---- Confidence ----------------------------------------------------

    @Test fun confidenceExactMatchAutoApplies() {
        val candidate = MbCandidate(
            id = "mbid-1", name = "Mulatu Astatke", score = 100,
            type = "Person", country = "ET",
            aliases = listOf("ሙላቱ አስታጥቄ")
        )
        val confidence = ArtistCore.confidence("Mulatu Astatke", candidate)
        assertTrue(confidence >= ArtistCore.AUTO_APPLY_THRESHOLD)
    }

    @Test fun confidenceEthiopicQueryMatchesLatinCandidate() {
        val candidate = MbCandidate(
            id = "mbid-1", name = "Mulatu Astatke", score = 90,
            aliases = listOf("ሙላቱ አስታጥቄ")
        )
        val confidence = ArtistCore.confidence("ሙላቱ አስታጥቄ", candidate)
        assertTrue("confidence was $confidence", confidence >= 0.72)
    }

    @Test fun confidenceWrongArtistStaysBelowReview() {
        val candidate = MbCandidate(
            id = "mbid-2", name = "Aster Aweke", score = 100
        )
        val confidence = ArtistCore.confidence("Mulatu Astatke", candidate)
        assertTrue(
            "confidence was $confidence",
            confidence < ArtistCore.REVIEW_THRESHOLD
        )
    }

    @Test fun confidenceGenreAlbumOverlapHelps() {
        val candidate = MbCandidate(
            id = "mbid-3", name = "Mulatu Astatke", score = 60,
            disambiguation = "Ethio-jazz musician, Ethio Jazz album"
        )
        val plain = ArtistCore.confidence("Mulatu Astatke", candidate)
        val boosted = ArtistCore.confidence(
            "Mulatu Astatke", candidate,
            localGenres = listOf("Ethio-jazz"),
            localAlbums = listOf("Ethio Jazz")
        )
        assertTrue(boosted > plain)
    }

    // ---- MusicBrainz fixtures (documented WS/2 shape) ------------------

    private val mbSearchJson = """
        {"created":"2026-12-28T00:00:00.000Z","count":2,"offset":0,
         "artists":[
          {"id":"11111111-1111-1111-1111-111111111111","type":"Person",
           "score":100,"name":"Mulatu Astatke","sort-name":"Astatke, Mulatu",
           "country":"ET","disambiguation":"Ethiopian musician",
           "aliases":[{"name":"ሙላቱ አስታጥቄ","sort-name":"ሙላቱ አስታጥቄ"}],
           "life-span":{"begin":"1943-12-19","ended":false}},
          {"id":"22222222-2222-2222-2222-222222222222","type":"Group",
           "score":42,"name":"Mulatu Astatke & The Heliocentrics",
           "sort-name":"Mulatu Astatke & The Heliocentrics"}
         ]}
    """.trimIndent()

    @Test fun parseMusicBrainzSearchFixture() {
        val candidates = ArtistCore.parseMusicBrainzSearch(mbSearchJson)
        assertEquals(2, candidates.size)
        assertEquals("Mulatu Astatke", candidates[0].name)
        assertEquals(100, candidates[0].score)
        assertEquals("ET", candidates[0].country)
        assertEquals(listOf("ሙላቱ አስታጥቄ"), candidates[0].aliases)
        assertEquals(1943, candidates[0].beginYear)
    }

    @Test fun parseMusicBrainzBusyErrorIsEmptyNotCrash() {
        val busy = """{"error":"The MusicBrainz web server is currently busy."}"""
        assertTrue(ArtistCore.parseMusicBrainzSearch(busy).isEmpty())
        assertTrue(ArtistCore.parseReleaseGroups(busy).isEmpty())
        val base = ArtistProfile(id = "x", displayName = "X")
        assertEquals(base, ArtistCore.parseMusicBrainzArtist(busy, base))
    }

    private val mbArtistJson = """
        {"id":"11111111-1111-1111-1111-111111111111","type":"Person",
         "name":"Mulatu Astatke","sort-name":"Astatke, Mulatu",
         "country":"ET",
         "area":{"name":"Ethiopia"},"begin-area":{"name":"Jimma"},
         "life-span":{"begin":"1943-12-19","ended":false},
         "aliases":[{"name":"ሙላቱ አስታጥቄ"}],
         "genres":[{"name":"ethio-jazz","count":5},{"name":"jazz","count":3}],
         "tags":[{"name":"ethio-jazz","count":5},{"name":"vibraphone","count":2}],
         "relations":[
          {"type":"official homepage","target-type":"url","direction":"forward",
           "url":{"resource":"https://example.com/mulatu"}},
          {"type":"wikidata","target-type":"url","direction":"forward",
           "url":{"resource":"https://www.wikidata.org/wiki/Q382901"}},
          {"type":"wikipedia","target-type":"url","direction":"forward",
           "url":{"resource":"https://en.wikipedia.org/wiki/Mulatu_Astatke"}},
          {"type":"social network","target-type":"url","direction":"forward",
           "url":{"resource":"https://www.instagram.com/mulatuastatke"}},
          {"type":"member of band","target-type":"artist","direction":"forward",
           "artist":{"id":"33333333-3333-3333-3333-333333333333",
                     "name":"The Heliocentrics"}}
         ]}
    """.trimIndent()

    @Test fun parseMusicBrainzArtistFixture() {
        val base = ArtistProfile(
            id = ArtistCore.artistIdFor("Mulatu Astatke"),
            displayName = "Mulatu Astatke"
        )
        val parsed = ArtistCore.parseMusicBrainzArtist(mbArtistJson, base)
        assertEquals("Astatke, Mulatu", parsed.sortName)
        assertEquals("Person", parsed.type)
        assertEquals("Ethiopia", parsed.country)
        assertEquals("Jimma", parsed.city)
        assertEquals("1943-12-19", parsed.birthDate)
        assertEquals("1943–present", parsed.activeYears)
        assertEquals(listOf("ethio-jazz", "jazz"), parsed.genres)
        assertEquals(listOf("vibraphone"), parsed.styles)
        assertEquals("https://example.com/mulatu", parsed.website)
        assertEquals("Q382901", parsed.wikidataId)
        assertEquals("Mulatu Astatke", parsed.wikipediaTitle)
        assertEquals("en", parsed.wikipediaLang)
        assertEquals(
            "https://www.instagram.com/mulatuastatke",
            parsed.socialLinks["Instagram"]
        )
        assertEquals(1, parsed.related.size)
        assertEquals("The Heliocentrics", parsed.related[0].name)
        assertEquals("Member of", parsed.related[0].relation)
        assertEquals(
            ArtistCore.artistIdFor("The Heliocentrics"),
            parsed.related[0].artistId
        )
        assertTrue(parsed.aliases.contains("ሙላቱ አስታጥቄ"))
    }

    private val mbReleaseGroupsJson = """
        {"release-group-count":3,"release-groups":[
          {"id":"rg-1","title":"Ethio Jazz","primary-type":"Album",
           "first-release-date":"1974"},
          {"id":"rg-2","title":"Mulatu Steps Ahead","primary-type":"Album",
           "secondary-types":[],"first-release-date":"2010-03-29"},
          {"id":"rg-3","title":"Yègellé Tezeta","primary-type":"Single",
           "first-release-date":"1969"}
         ]}
    """.trimIndent()

    @Test fun parseReleaseGroupsAndMatchLocal() {
        val releases = ArtistCore.parseReleaseGroups(mbReleaseGroupsJson)
        assertEquals(3, releases.size)
        assertEquals("Mulatu Steps Ahead", releases[0].title)
        assertEquals(2010, releases[0].year)
        val matched = ArtistCore.matchDiscography(
            releases, mapOf("Ethio Jazz (Deluxe Edition)" to 10)
        )
        val ethioJazz = matched.first { it.title == "Ethio Jazz" }
        assertEquals("Ethio Jazz (Deluxe Edition)", ethioJazz.localAlbum)
        assertEquals(10, ethioJazz.localTrackCount)
        assertEquals(
            0, matched.first { it.title == "Yègellé Tezeta" }.localTrackCount
        )
    }

    // ---- Wikidata / Wikipedia fixtures (live-verified shapes) ----------

    private val wikidataJson = """
        {"entities":{"Q382901":{
          "type":"item","id":"Q382901",
          "labels":{
            "am":{"language":"am","value":"ሙላቱ አስታጥቄ"},
            "en":{"language":"en","value":"Mulatu Astatke"}},
          "descriptions":{
            "en":{"language":"en","value":"Ethiopian musician"}},
          "aliases":{},
          "claims":{
            "P18":[{"mainsnak":{"snaktype":"value","property":"P18",
              "datavalue":{"value":"Mulatu Astatke Cosmopolite 2017 (221840).jpg",
                           "type":"string"}}}],
            "P569":[{"mainsnak":{"snaktype":"value","property":"P569",
              "datavalue":{"value":{"time":"+1943-12-19T00:00:00Z",
                "precision":11},"type":"time"}}}],
            "P27":[{"mainsnak":{"snaktype":"value","property":"P27",
              "datavalue":{"value":{"entity-type":"item","numeric-id":115,
                "id":"Q115"},"type":"wikibase-entityid"}}}],
            "P19":[{"mainsnak":{"snaktype":"value","property":"P19",
              "datavalue":{"value":{"entity-type":"item","numeric-id":385341,
                "id":"Q385341"},"type":"wikibase-entityid"}}}],
            "P136":[{"mainsnak":{"snaktype":"value","property":"P136",
              "datavalue":{"value":{"entity-type":"item","numeric-id":3591962,
                "id":"Q3591962"},"type":"wikibase-entityid"}}}],
            "P1303":[{"mainsnak":{"snaktype":"value","property":"P1303",
              "datavalue":{"value":{"entity-type":"item","numeric-id":206987,
                "id":"Q206987"},"type":"wikibase-entityid"}}}],
            "P434":[{"mainsnak":{"snaktype":"value","property":"P434",
              "datavalue":{"value":"11111111-1111-1111-1111-111111111111",
                           "type":"external-id"}}}]},
          "sitelinks":{
            "amwiki":{"site":"amwiki","title":"ሙላቱ አስታጥቄ"},
            "enwiki":{"site":"enwiki","title":"Mulatu Astatke"},
            "commonswiki":{"site":"commonswiki",
                           "title":"Category:Mulatu Astatke"}}
        }}}
    """.trimIndent()

    @Test fun parseWikidataEthiopianFixture() {
        val base = ArtistProfile(
            id = ArtistCore.artistIdFor("Mulatu Astatke"),
            displayName = "Mulatu Astatke"
        )
        val labels = mapOf(
            "Q115" to "Ethiopia",
            "Q385341" to "Jimma",
            "Q3591962" to "Ethio-jazz",
            "Q206987" to "Vibraphone"
        )
        val parsed = ArtistCore.parseWikidataEntity(
            wikidataJson, "Q382901", base, labels
        )
        assertEquals("Q382901", parsed.wikidataId)
        assertEquals("Ethiopia", parsed.country)
        assertEquals("Jimma", parsed.city)
        assertEquals("1943-12-19", parsed.birthDate)
        assertEquals(listOf("Ethio-jazz"), parsed.genres)
        assertEquals(listOf("Vibraphone"), parsed.instruments)
        assertEquals("Ethiopian musician", parsed.shortBio)
        assertEquals("Mulatu Astatke", parsed.wikipediaTitle)
        assertEquals("en", parsed.wikipediaLang)
        assertEquals(
            "commons:Mulatu Astatke Cosmopolite 2017 (221840).jpg",
            parsed.portraitFile
        )
        assertTrue(parsed.aliases.contains("ሙላቱ አስታጥቄ"))
        assertEquals(
            "11111111-1111-1111-1111-111111111111", parsed.musicBrainzId
        )
        assertTrue(
            ArtistCore.wikidataReferencedIds(wikidataJson, "Q382901")
                .containsAll(listOf("Q115", "Q3591962"))
        )
    }

    @Test fun wikidataNeverReplacesLocalPortrait() {
        val base = ArtistProfile(
            id = "x", displayName = "Mulatu Astatke",
            portraitFile = "artist-x.jpg"
        )
        val parsed = ArtistCore.parseWikidataEntity(
            wikidataJson, "Q382901", base
        )
        assertEquals("artist-x.jpg", parsed.portraitFile)
        // Without resolved labels, entity fields stay blank, not QIDs.
        assertEquals("", parsed.country)
        assertTrue(parsed.genres.isEmpty())
    }

    private val wikipediaJson = """
        {"type":"standard","title":"Mulatu Astatke",
         "wikibase_item":"Q382901",
         "thumbnail":{"source":"https://thumb.wikimedia.org/wikipedia/commons/thumb/e/ee/Mulatu.jpg/330px-Mulatu.jpg?utm_source=en.wikipedia.org","width":330,"height":222},
         "description":"Ethiopian multi-instrumentalist (born 1943)",
         "content_urls":{"desktop":{"page":"https://en.wikipedia.org/wiki/Mulatu_Astatke"}},
         "extract":"Mulatu Astatke is an Ethiopian musician and arranger considered the father of Ethio-jazz. He was born in Jimma."}
    """.trimIndent()

    @Test fun parseWikipediaSummaryFixture() {
        val base = ArtistProfile(id = "x", displayName = "Mulatu Astatke")
        val parsed = ArtistCore.parseWikipediaSummary(wikipediaJson, "en", base)
        assertTrue(parsed.biography.contains("father of Ethio-jazz"))
        assertEquals(
            "Ethiopian multi-instrumentalist (born 1943)", parsed.shortBio
        )
        assertEquals("Q382901", parsed.wikidataId)
        assertEquals(1, parsed.sources.size)
        assertEquals("CC BY-SA 4.0", parsed.sources[0].license)
        assertTrue(
            ArtistCore.wikipediaThumbnailUrl(wikipediaJson)
                .startsWith("https://thumb.wikimedia.org/")
        )
        assertFalse(
            ArtistCore.wikipediaThumbnailUrl(wikipediaJson).contains("?")
        )
    }

    @Test fun wikipediaDisambiguationIsIgnored() {
        val base = ArtistProfile(id = "x", displayName = "Mercury")
        val json = """{"type":"disambiguation","title":"Mercury","extract":"..."}"""
        assertEquals(base, ArtistCore.parseWikipediaSummary(json, "en", base))
    }

    // ---- JSON roundtrip / merge / status / search ----------------------

    @Test fun profileJsonRoundtrip() {
        val profile = ArtistProfile(
            id = "mulatu-astatke-abcd1234",
            displayName = "Mulatu Astatke",
            sortName = "Astatke, Mulatu",
            aliases = listOf("ሙላቱ አስታጥቄ"),
            type = "Person", country = "Ethiopia", city = "Jimma",
            birthDate = "1943-12-19", activeYears = "1943–present",
            genres = listOf("Ethio-jazz"), instruments = listOf("Vibraphone"),
            biography = "Bio text.", shortBio = "Short.",
            socialLinks = mapOf("Instagram" to "https://instagram.com/x"),
            notes = "My note",
            musicBrainzId = "mbid", wikidataId = "Q382901",
            wikipediaTitle = "Mulatu Astatke", wikipediaLang = "en",
            portraitFile = "artist-mulatu.jpg",
            galleryFiles = listOf("artist-mulatu-g1.jpg"),
            discography = listOf(
                ArtistRelease("Ethio Jazz", "Album", 1974, "rg-1", "Ethio Jazz", 10)
            ),
            related = listOf(RelatedArtist("The Heliocentrics", "Member of", "h-1")),
            sources = listOf(
                ArtistSource("MusicBrainz", "https://musicbrainz.org/artist/mbid",
                    "CC0 1.0", "MusicBrainz contributors", 123L)
            ),
            status = "downloaded",
            userEditedFields = setOf("biography", "notes"),
            localTrackCount = 42, localAlbumCount = 5,
            lastUpdatedAt = 1000, lastCheckedAt = 2000, version = 3
        )
        assertEquals(profile, ArtistCore.profileFromJson(
            ArtistCore.profileToJson(profile)
        ))
        assertNull(ArtistCore.profileFromJson("not json"))
        assertNull(ArtistCore.profileFromJson("""{"id":"x"}"""))
    }

    @Test fun mergeProtectsUserEditsAndManualStatus() {
        val existing = ArtistProfile(
            id = "x", displayName = "My Name",
            biography = "Hand-written bio",
            portraitFile = "artist-x.jpg",
            genres = listOf("Old genre"),
            status = "manual",
            userEditedFields = setOf("displayName", "biography", "portraitFile"),
            sources = listOf(ArtistSource("Manual", ""))
        )
        val incoming = ArtistProfile(
            id = "x", displayName = "Provider Name",
            biography = "Provider bio",
            portraitFile = "commons:New Photo.jpg",
            genres = listOf("Ethio-jazz"),
            country = "Ethiopia",
            status = "downloaded",
            sources = listOf(
                ArtistSource("MusicBrainz", "https://musicbrainz.org/artist/m")
            )
        )
        val merged = ArtistCore.mergeProfiles(existing, incoming)
        assertEquals("My Name", merged.displayName)
        assertEquals("Hand-written bio", merged.biography)
        assertEquals("artist-x.jpg", merged.portraitFile)
        assertEquals("manual", merged.status)
        assertEquals(listOf("Ethio-jazz"), merged.genres)
        assertEquals("Ethiopia", merged.country)
        assertEquals(2, merged.sources.size)
        assertTrue(merged.aliases.contains("Provider Name"))
    }

    @Test fun statusForCompleteness() {
        assertEquals(
            "not-downloaded",
            ArtistCore.statusFor(ArtistProfile(id = "x", displayName = "X"))
        )
        assertEquals(
            "partial",
            ArtistCore.statusFor(
                ArtistProfile(id = "x", displayName = "X", musicBrainzId = "m")
            )
        )
        assertEquals(
            "downloaded",
            ArtistCore.statusFor(
                ArtistProfile(
                    id = "x", displayName = "X", musicBrainzId = "m",
                    biography = "Bio", portraitFile = "artist-x.jpg",
                    genres = listOf("Jazz"),
                    discography = listOf(ArtistRelease("A", "Album"))
                )
            )
        )
        assertEquals(
            "review",
            ArtistCore.statusFor(
                ArtistProfile(
                    id = "x", displayName = "X", reviewCandidateJson = "{}"
                )
            )
        )
        assertEquals(
            "manual",
            ArtistCore.statusFor(
                ArtistProfile(id = "x", displayName = "X", status = "manual")
            )
        )
        // A commons marker alone is not a downloaded portrait.
        assertEquals(
            "partial",
            ArtistCore.statusFor(
                ArtistProfile(
                    id = "x", displayName = "X", wikidataId = "Q1",
                    portraitFile = "commons:Photo.jpg"
                )
            )
        )
    }

    @Test fun searchProfilesAcrossScriptsAndGenres() {
        val mulatu = ArtistProfile(
            id = "m", displayName = "Mulatu Astatke",
            aliases = listOf("ሙላቱ አስታጥቄ"),
            genres = listOf("Ethio-jazz"), localTrackCount = 30
        )
        val aster = ArtistProfile(
            id = "a", displayName = "Aster Aweke",
            genres = listOf("Ethio-pop"), localTrackCount = 50
        )
        val all = listOf(mulatu, aster)
        assertEquals(
            listOf("Aster Aweke", "Mulatu Astatke"),
            ArtistCore.searchProfiles(all, "").map { it.displayName }
        )
        assertEquals(
            listOf("Mulatu Astatke"),
            ArtistCore.searchProfiles(all, "ሙላቱ").map { it.displayName }
        )
        assertEquals(
            listOf("Mulatu Astatke"),
            ArtistCore.searchProfiles(all, "ethio-jazz").map { it.displayName }
        )
        assertTrue(ArtistCore.searchProfiles(all, "zzzz").isEmpty())
    }

    @Test fun rateLimiterMath() {
        assertEquals(0L, ArtistCore.nextAllowedMs(0, 5_000))
        assertEquals(600L, ArtistCore.nextAllowedMs(10_000, 10_500))
        assertEquals(0L, ArtistCore.nextAllowedMs(10_000, 11_100))
        assertEquals(0L, ArtistCore.nextAllowedMs(10_000, 20_000))
    }

    @Test fun reviewCandidateJsonRoundtrip() {
        val candidate = MbCandidate(
            id = "mbid", name = "Mulatu Astatke", score = 88,
            type = "Person", country = "ET",
            aliases = listOf("ሙላቱ አስታጥቄ"),
            disambiguation = "Ethiopian musician", beginYear = 1943
        )
        assertEquals(
            candidate,
            ArtistCore.candidateFromJson(
                ArtistCore.candidateToJson(candidate, 0.61)
            )
        )
        assertNull(ArtistCore.candidateFromJson(""))
    }

    @Test fun commonsImageUrlEncodesFilename() {
        val url = ArtistCore.commonsImageUrl(
            "Mulatu Astatke Cosmopolite 2017 (221840).jpg", 600
        )
        assertTrue(url.startsWith(
            "https://commons.wikimedia.org/wiki/Special:FilePath/"
        ))
        assertTrue(url.contains("width=600"))
        assertFalse(url.contains(" "))
    }
}
