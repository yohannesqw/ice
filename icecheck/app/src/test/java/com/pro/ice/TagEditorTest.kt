package com.pro.ice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream

/** v2.13 feature 14: ID3v2.3/2.4 + FLAC tag writing, synthetic files. */
class TagEditorTest {

    // ---- Synthetic MP3 builders ----

    private fun textFrame(major: Int, id: String, value: String): ByteArray {
        val payload = if (major == 4) {
            byteArrayOf(3) + value.toByteArray(Charsets.UTF_8)
        } else {
            byteArrayOf(0) + value.toByteArray(Charsets.ISO_8859_1)
        }
        return frame(major, id, payload)
    }

    private fun frame(major: Int, id: String, payload: ByteArray, flags: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(id.toByteArray(Charsets.US_ASCII))
        if (major == 4) {
            out.write((payload.size shr 21) and 0x7F)
            out.write((payload.size shr 14) and 0x7F)
            out.write((payload.size shr 7) and 0x7F)
            out.write(payload.size and 0x7F)
        } else {
            out.write((payload.size shr 24) and 0xFF)
            out.write((payload.size shr 16) and 0xFF)
            out.write((payload.size shr 8) and 0xFF)
            out.write(payload.size and 0xFF)
        }
        out.write((flags shr 8) and 0xFF)
        out.write(flags and 0xFF)
        out.write(payload)
        return out.toByteArray()
    }

    private val fakeAudio: ByteArray =
        byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00) +
            ByteArray(512) { (it * 31 % 251).toByte() }

    private val apicPayload: ByteArray =
        byteArrayOf(0) + "image/jpeg".toByteArray(Charsets.ISO_8859_1) +
            byteArrayOf(0, 3, 0) +
            byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) +
            ByteArray(64) { it.toByte() }

    private fun txxx(major: Int, key: String, value: String): ByteArray {
        val payload = if (major == 4) {
            byteArrayOf(3) + key.toByteArray(Charsets.UTF_8) + byteArrayOf(0) +
                value.toByteArray(Charsets.UTF_8)
        } else {
            byteArrayOf(0) + key.toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0) +
                value.toByteArray(Charsets.ISO_8859_1)
        }
        return frame(major, "TXXX", payload)
    }

    private fun syntheticMp3(major: Int): ByteArray {
        val frames = ByteArrayOutputStream()
        frames.write(textFrame(major, "TIT2", "Old Title"))
        frames.write(textFrame(major, "TPE1", "Old Artist"))
        frames.write(textFrame(major, "TALB", "Old Album"))
        frames.write(textFrame(major, "TPE2", "Old Album Artist"))
        frames.write(textFrame(major, if (major == 4) "TDRC" else "TYER", "1998"))
        frames.write(textFrame(major, "TRCK", "3/12"))
        frames.write(textFrame(major, "TCON", "(17)"))
        frames.write(frame(major, "APIC", apicPayload))
        frames.write(txxx(major, "REPLAYGAIN_TRACK_GAIN", "-6.50 dB"))
        frames.write(txxx(major, "REPLAYGAIN_TRACK_PEAK", "0.987"))
        frames.write(frame(major, "XABC", byteArrayOf(1, 2, 3, 4, 5), flags = 0x1234))
        frames.write(frame(major, "COMM", byteArrayOf(0) + "eng".toByteArray() +
            byteArrayOf(0) + "a comment".toByteArray()))
        val body = frames.toByteArray()
        val paddedSize = body.size + 256
        val out = ByteArrayOutputStream()
        out.write("ID3".toByteArray(Charsets.US_ASCII))
        out.write(major); out.write(0); out.write(0)
        out.write((paddedSize shr 21) and 0x7F)
        out.write((paddedSize shr 14) and 0x7F)
        out.write((paddedSize shr 7) and 0x7F)
        out.write(paddedSize and 0x7F)
        out.write(body)
        repeat(256) { out.write(0) }
        out.write(fakeAudio)
        // ID3v1 trailer must survive as part of the payload.
        out.write("TAG".toByteArray(Charsets.US_ASCII))
        out.write(ByteArray(125))
        return out.toByteArray()
    }

    private fun assertMp3RoundTrip(major: Int) {
        val original = syntheticMp3(major)
        val parsed = TagEditorCore.parse(original)
        assertEquals(
            if (major == 3) TagFormat.MP3_ID3V23 else TagFormat.MP3_ID3V24,
            parsed.format
        )
        assertEquals("Old Title", parsed.tags.title)
        assertEquals("Old Album Artist", parsed.tags.albumArtist)
        assertEquals(1998, parsed.tags.year)
        assertEquals(3, parsed.tags.trackNumber)
        assertEquals(12, parsed.tags.trackTotal)
        assertEquals("Rock", parsed.tags.genre) // (17) decoded

        val edited = AudioTags(
            title = "ሰላም New Title",
            artist = "New Artist",
            album = "New Album",
            albumArtist = "New Album Artist",
            year = 2026,
            trackNumber = 5,
            trackTotal = 12,
            genre = "Ethio-jazz"
        )
        val rewritten = TagEditorCore.writeTags(original, edited)
        assertNull(TagEditorCore.verify(original, rewritten, edited))
        val reparsed = TagEditorCore.parse(rewritten)
        assertEquals(edited, reparsed.tags)

        // Audio payload (frames + ID3v1 trailer) byte-identical.
        assertArrayEquals(
            original.copyOfRange(parsed.audioStart, original.size),
            rewritten.copyOfRange(reparsed.audioStart, rewritten.size)
        )
        // APIC, ReplayGain TXXX, unknown frame and COMM survive verbatim.
        assertTrue(containsSubarray(rewritten, apicPayload))
        assertTrue(containsSubarray(rewritten, "REPLAYGAIN_TRACK_GAIN".toByteArray()))
        assertTrue(containsSubarray(rewritten, "-6.50 dB".toByteArray()))
        assertTrue(containsSubarray(rewritten, byteArrayOf(1, 2, 3, 4, 5)))
        assertTrue(containsSubarray(rewritten, "a comment".toByteArray()))
        // ReplayGain still parses through the loudness parser.
        val rg = ReplayGainParser.parseHead(rewritten)
        assertEquals(-6.5, rg?.trackGainDb ?: 0.0, 0.001)
    }

    @Test fun mp3Id3v23RoundTrip() = assertMp3RoundTrip(3)

    @Test fun mp3Id3v24RoundTrip() = assertMp3RoundTrip(4)

    @Test fun mp3UnchangedFieldFramesPreserved() {
        val original = syntheticMp3(3)
        val parsed = TagEditorCore.parse(original)
        // Change only the title; genre frame "(17)" must stay as-is
        // (not be rewritten as "Rock"), track "3/12" likewise.
        val edited = parsed.tags.copy(title = "Only Title Changed")
        val rewritten = TagEditorCore.writeTags(original, edited)
        assertTrue(containsSubarray(rewritten, "(17)".toByteArray()))
        assertTrue(containsSubarray(rewritten, "3/12".toByteArray()))
        assertEquals(edited, TagEditorCore.parse(rewritten).tags)
    }

    @Test fun mp3ClearingFieldRemovesFrame() {
        val original = syntheticMp3(4)
        val edited = TagEditorCore.parse(original).tags.copy(genre = "", year = 0)
        val rewritten = TagEditorCore.writeTags(original, edited)
        val reparsed = TagEditorCore.parse(rewritten).tags
        assertEquals("", reparsed.genre)
        assertEquals(0, reparsed.year)
        assertFalse(containsSubarray(rewritten, "TDRC".toByteArray()))
    }

    @Test fun untaggedMp3GetsId3v23() {
        val parsed = TagEditorCore.parse(fakeAudio)
        assertEquals(TagFormat.MP3_UNTAGGED, parsed.format)
        val tags = AudioTags(title = "T", artist = "A", album = "Al", year = 2020)
        val rewritten = TagEditorCore.writeTags(fakeAudio, tags)
        assertEquals(TagFormat.MP3_ID3V23, TagEditorCore.parse(rewritten).format)
        assertEquals(tags, TagEditorCore.parse(rewritten).tags)
        assertNull(TagEditorCore.verify(fakeAudio, rewritten, tags))
    }

    @Test fun corruptMp3Rejected() {
        val truncated = syntheticMp3(3).copyOf(40)
        try {
            TagEditorCore.parse(truncated)
            fail("truncated tag must throw")
        } catch (e: TagException) {
            assertTrue(e.message!!.contains("Truncated") ||
                e.message!!.contains("truncated") ||
                e.message!!.contains("available"))
        }
        // Frame size past the tag.
        val bad = syntheticMp3(3)
        bad[10 + 4] = 0x7F // TIT2 size huge
        try {
            TagEditorCore.writeTags(bad, AudioTags(title = "X"))
            fail("corrupt frame must throw")
        } catch (e: TagException) {
            // expected: file is never rewritten
        }
    }

    // ---- Synthetic FLAC ----

    private fun flacBlock(type: Int, data: ByteArray, last: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((if (last) 0x80 else 0) or type)
        out.write((data.size shr 16) and 0xFF)
        out.write((data.size shr 8) and 0xFF)
        out.write(data.size and 0xFF)
        out.write(data)
        return out.toByteArray()
    }

    private fun vorbisComment(vendor: String, entries: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        fun le(value: Int) {
            out.write(value and 0xFF); out.write((value shr 8) and 0xFF)
            out.write((value shr 16) and 0xFF); out.write((value shr 24) and 0xFF)
        }
        val vendorBytes = vendor.toByteArray(Charsets.UTF_8)
        le(vendorBytes.size); out.write(vendorBytes)
        le(entries.size)
        for (entry in entries) {
            val bytes = entry.toByteArray(Charsets.UTF_8)
            le(bytes.size); out.write(bytes)
        }
        return out.toByteArray()
    }

    private val streamInfo = ByteArray(34) { (it * 7 % 256).toByte() }
    private val pictureData = ByteArray(80) { (255 - it).toByte() }
    private val flacAudio = ByteArray(1024) { (it * 13 % 241).toByte() }

    private fun syntheticFlac(withComment: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        out.write(flacBlock(0, streamInfo, last = false))
        if (withComment) {
            out.write(flacBlock(4, vorbisComment(
                "reference libFLAC 1.4",
                listOf(
                    "TITLE=Old Title",
                    "ARTIST=Old Artist",
                    "ALBUM=Old Album",
                    "ALBUMARTIST=Old Album Artist",
                    "DATE=1998-05-01",
                    "TRACKNUMBER=3",
                    "TRACKTOTAL=12",
                    "GENRE=Jazz",
                    "REPLAYGAIN_TRACK_GAIN=-4.25 dB",
                    "CUSTOM_UNKNOWN=keep me"
                )
            ), last = false))
        }
        out.write(flacBlock(6, pictureData, last = false))
        out.write(flacBlock(1, ByteArray(128), last = true)) // padding
        out.write(flacAudio)
        return out.toByteArray()
    }

    @Test fun flacRoundTripPreservesEverythingElse() {
        val original = syntheticFlac()
        val parsed = TagEditorCore.parse(original)
        assertEquals(TagFormat.FLAC, parsed.format)
        assertEquals("Old Title", parsed.tags.title)
        assertEquals(1998, parsed.tags.year)
        assertEquals(3, parsed.tags.trackNumber)
        assertEquals(12, parsed.tags.trackTotal)

        val edited = AudioTags(
            title = "ሙዚቃ New", artist = "New Artist", album = "New Album",
            albumArtist = "New Album Artist", year = 2026,
            trackNumber = 7, trackTotal = 12, genre = "Ethio-jazz"
        )
        val rewritten = TagEditorCore.writeTags(original, edited)
        assertNull(TagEditorCore.verify(original, rewritten, edited))
        val reparsed = TagEditorCore.parse(rewritten)
        assertEquals(edited, reparsed.tags)
        // Audio frames byte-identical.
        assertArrayEquals(
            flacAudio,
            rewritten.copyOfRange(reparsed.audioStart, rewritten.size)
        )
        // STREAMINFO, PICTURE, vendor, ReplayGain and unknown entries kept.
        assertTrue(containsSubarray(rewritten, streamInfo))
        assertTrue(containsSubarray(rewritten, pictureData))
        assertTrue(containsSubarray(rewritten, "reference libFLAC 1.4".toByteArray()))
        assertTrue(containsSubarray(rewritten, "REPLAYGAIN_TRACK_GAIN=-4.25 dB".toByteArray()))
        assertTrue(containsSubarray(rewritten, "CUSTOM_UNKNOWN=keep me".toByteArray()))
        val rg = ReplayGainParser.parseHead(rewritten)
        assertEquals(-4.25, rg?.trackGainDb ?: 0.0, 0.001)
    }

    @Test fun flacWithoutCommentGetsOneInserted() {
        val original = syntheticFlac(withComment = false)
        val tags = AudioTags(title = "T", artist = "A", year = 2021, trackNumber = 1)
        val rewritten = TagEditorCore.writeTags(original, tags)
        assertEquals(tags, TagEditorCore.parse(rewritten).tags)
        assertNull(TagEditorCore.verify(original, rewritten, tags))
        assertTrue(containsSubarray(rewritten, pictureData))
    }

    @Test fun flacClearingAndUnchangedKeys() {
        val original = syntheticFlac()
        val edited = TagEditorCore.parse(original).tags.copy(genre = "")
        val rewritten = TagEditorCore.writeTags(original, edited)
        assertEquals("", TagEditorCore.parse(rewritten).tags.genre)
        assertFalse(containsSubarray(rewritten, "GENRE=".toByteArray()))
        // Unchanged DATE keeps its full original value.
        assertTrue(containsSubarray(rewritten, "DATE=1998-05-01".toByteArray()))
    }

    @Test fun corruptFlacRejected() {
        val truncated = syntheticFlac().copyOf(30)
        try {
            TagEditorCore.writeTags(truncated, AudioTags(title = "X"))
            fail("truncated FLAC must throw")
        } catch (e: TagException) {
            // expected
        }
    }

    // ---- Read-only formats ----

    @Test fun readOnlyFormatsDetectedAndRefused() {
        val m4a = ByteArray(64).also {
            "ftypM4A ".toByteArray(Charsets.US_ASCII).copyInto(it, 4)
        }
        assertEquals(TagFormat.M4A, TagEditorCore.detectFormat(m4a))
        val ogg = "OggS".toByteArray(Charsets.US_ASCII) + ByteArray(64)
        assertEquals(TagFormat.OGG, TagEditorCore.detectFormat(ogg))
        val wav = "RIFF".toByteArray(Charsets.US_ASCII) + ByteArray(4) +
            "WAVE".toByteArray(Charsets.US_ASCII) + ByteArray(32)
        assertEquals(TagFormat.WAV, TagEditorCore.detectFormat(wav))
        val id3v22 = "ID3".toByteArray(Charsets.US_ASCII) +
            byteArrayOf(2, 0, 0, 0, 0, 0, 0) + fakeAudio
        assertEquals(TagFormat.ID3V22, TagEditorCore.detectFormat(id3v22))

        for (bytes in listOf(m4a, ogg, wav, id3v22)) {
            val format = TagEditorCore.detectFormat(bytes)
            assertFalse(format.writable)
            assertTrue(TagEditorCore.readOnlyMessage(format).isNotBlank())
            try {
                TagEditorCore.writeTags(bytes, AudioTags(title = "X"))
                fail("$format must refuse writing")
            } catch (e: TagException) {
                assertTrue(e.message!!.contains("read-only") ||
                    e.message!!.contains("does not rewrite"))
            }
        }
    }

    @Test fun tagHelpers() {
        assertEquals(3 to 12, TagEditorCore.parseTrack("3/12"))
        assertEquals(3 to 0, TagEditorCore.parseTrack("3"))
        assertEquals(0 to 0, TagEditorCore.parseTrack("junk"))
        assertEquals("3/12", TagEditorCore.formatTrack(
            AudioTags(trackNumber = 3, trackTotal = 12)))
        assertEquals(1998, TagEditorCore.parseYear("1998-05-01"))
        assertEquals(0, TagEditorCore.parseYear("unknown"))
        assertEquals("Rock", TagEditorCore.decodeGenre("(17)"))
        assertEquals("Remix", TagEditorCore.decodeGenre("(RX)"))
        assertEquals("Jazz", TagEditorCore.decodeGenre("Jazz"))
        val tags = AudioTags(title = "ሰላም", year = 2026, trackNumber = 2)
        assertEquals(tags, AudioTags.fromJson(tags.toJson()))
    }

    private fun containsSubarray(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }
}
