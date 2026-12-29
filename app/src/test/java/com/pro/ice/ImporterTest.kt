package com.pro.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImporterTest {

    @Test
    fun parsesAllYouTubeForms() {
        val id = "dQw4w9WgXcQ"
        assertEquals(id, ImporterLogic.parseYouTube(
            "https://www.youtube.com/watch?v=$id")?.videoId)
        assertEquals(id, ImporterLogic.parseYouTube(
            "https://youtu.be/$id?t=42")?.videoId)
        assertEquals(id, ImporterLogic.parseYouTube(
            "https://www.youtube.com/shorts/$id")?.videoId)
        assertEquals(id, ImporterLogic.parseYouTube(
            "https://www.youtube.com/live/$id?si=abc")?.videoId)
        assertEquals(id, ImporterLogic.parseYouTube(
            "https://music.youtube.com/watch?v=$id&list=RD$id")?.videoId)
        assertEquals(id, ImporterLogic.parseYouTube(
            "https://m.youtube.com/watch?v=$id")?.videoId)
        assertEquals(id, ImporterLogic.parseYouTube(
            "https://www.youtube.com/embed/$id")?.videoId)
    }

    @Test
    fun parsesPlaylistsWithAndWithoutVideo() {
        val list = "PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf"
        val only = ImporterLogic.parseYouTube(
            "https://www.youtube.com/playlist?list=$list")
        assertNull(only?.videoId)
        assertEquals(list, only?.playlistId)
        assertTrue(only?.isPlaylistOnly == true)
        val both = ImporterLogic.parseYouTube(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=$list")
        assertEquals("dQw4w9WgXcQ", both?.videoId)
        assertEquals(list, both?.playlistId)
    }

    @Test
    fun extractsUrlFromSharedTextAndRejectsInvalid() {
        val shared = "Check this out! https://youtu.be/dQw4w9WgXcQ?si=xyz (great)"
        assertEquals(
            "https://youtu.be/dQw4w9WgXcQ?si=xyz",
            ImporterLogic.extractUrl(shared)
        )
        assertEquals("dQw4w9WgXcQ", ImporterLogic.parseYouTube(shared)?.videoId)
        assertNull(ImporterLogic.parseYouTube("https://example.com/watch?v=dQw4w9WgXcQ"))
        assertNull(ImporterLogic.parseYouTube("https://www.youtube.com/feed/subscriptions"))
        assertNull(ImporterLogic.parseYouTube("not a link"))
        assertNull(ImporterLogic.extractUrl("no links here"))
    }

    @Test
    fun parsesRealOEmbedFixture() {
        // Captured live from youtube.com/oembed on 2026-12-18.
        val json = """{"title":"Rick Astley - Never Gonna Give You Up (Official Video) (4K Remaster)","author_name":"Rick Astley","author_url":"https://www.youtube.com/@RickAstleyYT","type":"video","provider_name":"YouTube","thumbnail_url":"https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"}"""
        val meta = ImporterLogic.parseOEmbed(json, "dQw4w9WgXcQ")
        assertEquals("Rick Astley", meta?.channel)
        assertTrue(meta?.title?.startsWith("Rick Astley") == true)
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", meta?.thumbnailUrl
        )
        assertEquals(0L, meta?.durationMs)
        assertNull(ImporterLogic.parseOEmbed("{}", "x"))
        assertNull(ImporterLogic.parseOEmbed("not json", "x"))
    }

    @Test
    fun parsesDataApiVideoAndPlaylist() {
        val video = """{"items":[{"snippet":{"title":"Song","channelTitle":"Chan","thumbnails":{"high":{"url":"https://img/h.jpg"}}},"contentDetails":{"duration":"PT4M13S"}}]}"""
        val meta = ImporterLogic.parseDataApiVideo(video, "abc12345678")
        assertEquals("Song", meta?.title)
        assertEquals(253_000L, meta?.durationMs)
        assertEquals("https://img/h.jpg", meta?.thumbnailUrl)

        val playlist = """{"items":[
            {"snippet":{"title":"One","videoOwnerChannelTitle":"A","resourceId":{"videoId":"aaaaaaaaaaa"}}},
            {"snippet":{"title":"Private video","resourceId":{"videoId":"bbbbbbbbbbb"}}},
            {"snippet":{"title":"Two","channelTitle":"B","resourceId":{"videoId":"ccccccccccc"}}}
        ]}"""
        val items = ImporterLogic.parsePlaylistItems(playlist)
        assertEquals(2, items.size)
        assertEquals("A", items[0].channel)
        assertEquals("B", items[1].channel)
    }

    @Test
    fun iso8601Durations() {
        assertEquals(253_000L, ImporterLogic.parseIso8601DurationMs("PT4M13S"))
        assertEquals(3_723_000L, ImporterLogic.parseIso8601DurationMs("PT1H2M3S"))
        assertEquals(45_000L, ImporterLogic.parseIso8601DurationMs("PT45S"))
        assertEquals(93_600_000L, ImporterLogic.parseIso8601DurationMs("P1DT2H"))
        assertEquals(0L, ImporterLogic.parseIso8601DurationMs(null))
        assertEquals(0L, ImporterLogic.parseIso8601DurationMs("garbage"))
    }

    @Test
    fun classifiesMediaByMimeAndExtension() {
        assertEquals(MediaKind.Audio, ImporterLogic.classify("audio/mpeg", "x"))
        assertEquals(MediaKind.Audio, ImporterLogic.classify("audio/flac; codecs=flac", "x"))
        assertEquals(MediaKind.Video, ImporterLogic.classify("video/mp4", "x"))
        assertEquals(MediaKind.Video, ImporterLogic.classify("video/x-matroska", "x.mkv"))
        assertEquals(
            MediaKind.Audio,
            ImporterLogic.classify("application/octet-stream", "song.opus")
        )
        assertEquals(
            MediaKind.Video,
            ImporterLogic.classify("binary/octet-stream", "clip.webm")
        )
        assertEquals(
            MediaKind.Unsupported,
            ImporterLogic.classify("text/html; charset=UTF-8", "page.html")
        )
        assertEquals(
            MediaKind.Unsupported,
            ImporterLogic.classify("application/octet-stream", "archive.zip")
        )
        assertEquals(
            MediaKind.Unsupported,
            ImporterLogic.classify("application/pdf", "doc.pdf")
        )
    }

    @Test
    fun dispositionAndFileNames() {
        assertEquals(
            "My Song.mp3",
            ImporterLogic.fileNameFromDisposition(
                "attachment; filename=\"My Song.mp3\""
            )
        )
        assertEquals(
            "Café.mp3",
            ImporterLogic.fileNameFromDisposition(
                "attachment; filename*=UTF-8''Caf%C3%A9.mp3"
            )
        )
        assertNull(ImporterLogic.fileNameFromDisposition(null))
        assertEquals(
            "track.mp3",
            ImporterLogic.fileNameFor(
                "https://example.com/files/track.mp3?dl=1", null, "audio/mpeg"
            )
        )
        assertEquals(
            "download.mp4",
            ImporterLogic.fileNameFor(
                "https://example.com/download", null, "video/mp4"
            )
        )
    }

    @Test
    fun cloudLinkTransforms() {
        assertEquals(
            "https://drive.google.com/uc?export=download&id=ABC123xyz",
            ImporterLogic.driveDirectUrl(
                "https://drive.google.com/file/d/ABC123xyz/view?usp=sharing"
            )
        )
        assertEquals(
            "https://drive.google.com/uc?export=download&id=ABC123xyz",
            ImporterLogic.driveDirectUrl(
                "https://drive.google.com/open?id=ABC123xyz"
            )
        )
        assertNull(ImporterLogic.driveDirectUrl("https://example.com/file/d/ABC"))
        val dropbox = ImporterLogic.dropboxDirectUrl(
            "https://www.dropbox.com/scl/fi/abc/song.mp3?rlkey=xyz&dl=0"
        )
        assertTrue(dropbox?.contains("dl=1") == true)
        assertTrue(dropbox?.contains("rlkey=xyz") == true)
        assertNull(ImporterLogic.dropboxDirectUrl("https://example.com/song.mp3"))
        assertEquals("Google Drive", ImporterLogic.sourceLabelFor(
            "https://drive.google.com/file/d/ABC/view"))
        assertEquals("Dropbox", ImporterLogic.sourceLabelFor(
            "https://www.dropbox.com/s/abc/song.mp3"))
        assertEquals("Direct link", ImporterLogic.sourceLabelFor(
            "https://example.com/song.mp3"))
    }

    @Test
    fun telegramPostRecognition() {
        assertTrue(ImporterLogic.isTelegramPostLink("https://t.me/channel/123"))
        assertTrue(ImporterLogic.isTelegramPostLink(
            "listen https://telegram.me/channel/123"))
        assertFalse(ImporterLogic.isTelegramPostLink("https://example.com/t.me"))
    }

    @Test
    fun attestationGatingAndDuplicateKeys() {
        assertFalse(ImporterLogic.canDownload(false, MediaKind.Audio))
        assertFalse(ImporterLogic.canDownload(false, MediaKind.Video))
        assertTrue(ImporterLogic.canDownload(true, MediaKind.Audio))
        assertTrue(ImporterLogic.canDownload(true, MediaKind.Video))
        assertFalse(ImporterLogic.canDownload(true, MediaKind.Unsupported))
        val a = ImporterLogic.urlKey("https://example.com/song.mp3")
        val b = ImporterLogic.urlKey("https://example.com/song.mp3")
        val c = ImporterLogic.urlKey("https://example.com/other.mp3")
        assertEquals(a, b)
        assertTrue(a != c)
    }
}
