package com.pro.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YtDlpTest {
    @Test
    fun parsesSearchInOrderAndSkipsNonVideos() {
        val tracks = YtDlpCore.parseSearch(
            """WARNING: noise
            {"entries":[
              {"id":"dQw4w9WgXcQ","title":"Rick Astley - Never Gonna Give You Up (Official Video)","channel":"Rick Astley","duration":213.0},
              {"id":"UCuAXFkgsw1L7xaCfnd5JJOw","title":"A channel"},
              {"id":"aaaaaaaaaaa","title":"Live now","live_status":"is_live"},
              {"id":"bbbbbbbbbbb","title":"Tizita","channel":null,"uploader":"Mahmoud - Topic","duration":null}
            ]}"""
        )
        assertEquals(listOf("dQw4w9WgXcQ", "bbbbbbbbbbb"), tracks.map { it.trackId })
        assertEquals("Rick Astley", tracks[0].artist)
        assertEquals("Never Gonna Give You Up", tracks[0].title)
        assertEquals(213_000L, tracks[0].durationMs)
        assertEquals("Mahmoud", tracks[1].artist)
        assertEquals(0L, tracks[1].durationMs)
        assertTrue(tracks.all { it.downloadable })
    }

    @Test
    fun readsDownloadSize() {
        assertEquals(3_617_587L, YtDlpCore.totalBytes("[download]  45.2% of    3.45MiB at 1.2MiB/s"))
        assertEquals(2048L, YtDlpCore.totalBytes("[download] 1% of ~2.00KiB"))
        assertEquals(0L, YtDlpCore.totalBytes("[ExtractAudio] Destination: a.m4a"))
    }

    @Test
    fun quotesMetadata() {
        assertEquals(
            "Metadata+ffmpeg_o:-metadata 'title=Don'\"'\"'t' -metadata 'artist=A B' -metadata 'album=YouTube'",
            YtDlpCore.metadataArgs("Don't", "A B", "YouTube")
        )
    }
}
