package com.pro.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.sin

/** v2.13 features 3-5 pure logic: filters, duplicates, RG, gain, loudness. */
class LibraryAudioV213Test {

    // ---- Library filters ----

    private fun track(
        id: Long = 1,
        title: String = "Song",
        folder: String = "Music",
        durationMs: Long = 200_000,
        path: String? = null,
        isMusic: Boolean = true,
        isRingtone: Boolean = false,
        isNotification: Boolean = false,
        isAlarm: Boolean = false
    ) = FilterTrackInput(
        id, title, folder, durationMs, path,
        isMusic, isRingtone, isNotification, isAlarm
    )

    @Test
    fun filterDefaultsKeepMusicHideNonMusic() {
        val settings = LibraryFilterSettings()
        assertTrue(LibraryFilters.accepts(track(), settings))
        assertFalse(LibraryFilters.accepts(track(isRingtone = true), settings))
        assertFalse(LibraryFilters.accepts(track(isNotification = true), settings))
        assertFalse(LibraryFilters.accepts(track(isAlarm = true), settings))
        assertFalse(LibraryFilters.accepts(track(isMusic = false), settings))
    }

    @Test
    fun filterNonMusicHeuristics() {
        val settings = LibraryFilterSettings()
        assertFalse(
            LibraryFilters.accepts(
                track(folder = "Recordings", title = "Meeting"), settings
            )
        )
        assertFalse(
            LibraryFilters.accepts(
                track(folder = "Music", title = "Voice recording 12"), settings
            )
        )
        assertFalse(
            LibraryFilters.accepts(
                track(folder = "WhatsApp/Media/WhatsApp Voice Notes"), settings
            )
        )
        assertFalse(
            LibraryFilters.accepts(track(title = "REC_20261228_101500"), settings)
        )
        // A normal song whose title merely contains "recording" mid-title
        // in a music folder stays.
        assertTrue(
            LibraryFilters.accepts(
                track(title = "Live Recording Sessions"), settings
            )
        )
    }

    @Test
    fun filterToggleOffRevealsNonMusic() {
        val settings = LibraryFilterSettings(excludeNonMusic = false)
        assertTrue(LibraryFilters.accepts(track(isRingtone = true), settings))
        assertTrue(
            LibraryFilters.accepts(track(folder = "Recordings"), settings)
        )
    }

    @Test
    fun filterExcludedFoldersAndCounts() {
        val tracks = listOf(
            track(1, folder = "Music/ICE"),
            track(2, folder = "Music/ICE"),
            track(3, folder = "Download"),
            track(4, folder = "Download")
        )
        val folders = LibraryFilters.folderCounts(tracks)
        assertEquals(2, folders.size)
        assertEquals(2, folders.first { it.key == "music/ice" }.count)
        val settings = LibraryFilterSettings(excludedFolders = setOf("Download/"))
        val summary = LibraryFilters.summarize(tracks, settings)
        assertEquals(4, summary.total)
        assertEquals(2, summary.shown)
        assertEquals(2, summary.hidden)
        // Reversible: clearing exclusions shows everything again.
        assertEquals(
            4,
            LibraryFilters.summarize(tracks, LibraryFilterSettings()).shown
        )
    }

    @Test
    fun filterMinDurationChoices() {
        val short = track(durationMs = 20_000)
        assertTrue(
            LibraryFilters.accepts(short, LibraryFilterSettings(minDurationSec = 15))
        )
        assertFalse(
            LibraryFilters.accepts(short, LibraryFilterSettings(minDurationSec = 30))
        )
        assertFalse(
            LibraryFilters.accepts(short, LibraryFilterSettings(minDurationSec = 60))
        )
        // Invalid values sanitize back to Off.
        assertEquals(
            0, LibraryFilterSettings(minDurationSec = 45).sanitized().minDurationSec
        )
    }

    // ---- Duplicates ----

    private fun candidate(
        id: Long,
        title: String = "Blue Sky",
        artist: String = "The Band",
        durationMs: Long = 210_000,
        sizeBytes: Long = 8_000_000,
        mimeType: String = "audio/mpeg",
        hasArtwork: Boolean = false,
        favorite: Boolean = false,
        playlistCount: Int = 0,
        playCount: Int = 0,
        partialHash: String? = null
    ) = DuplicateCandidate(
        songId = id, title = title, artist = artist, durationMs = durationMs,
        sizeBytes = sizeBytes, mimeType = mimeType, hasArtwork = hasArtwork,
        favorite = favorite, playlistCount = playlistCount,
        playCount = playCount, partialHash = partialHash
    )

    @Test
    fun duplicateNormalization() {
        assertEquals("blue sky", Duplicates.normalizeText("01 - Blue Sky (Remastered)"))
        assertEquals("blue sky", Duplicates.normalizeText("Blue Sky (1)"))
        assertEquals("blue sky", Duplicates.normalizeText("Blue Sky copy"))
        assertEquals("cafe del mar", Duplicates.normalizeText("Café del Mar"))
        assertEquals(
            "blue sky",
            Duplicates.normalizeText("Blue Sky feat. Someone")
        )
        assertEquals("", Duplicates.normalizeArtist("Unknown artist"))
    }

    @Test
    fun duplicateGroupingByTitleArtistDuration() {
        val groups = Duplicates.findGroups(
            listOf(
                candidate(1),
                candidate(2, title = "blue sky!", durationMs = 211_000),
                // Same title, different artist: not a duplicate.
                candidate(3, artist = "Other"),
                // Same title/artist but minutes longer (live): separate.
                candidate(4, durationMs = 400_000),
                candidate(5, title = "Different", durationMs = 210_000)
            )
        )
        assertEquals(1, groups.size)
        assertEquals(setOf(1L, 2L), groups[0].candidates.map { it.songId }.toSet())
    }

    @Test
    fun duplicateKeepBestPrefersQualityAndUse() {
        val low = candidate(1, sizeBytes = 3_000_000) // ~114 kbps
        val high = candidate(
            2, sizeBytes = 10_000_000, hasArtwork = true // ~381 kbps
        )
        val groups = Duplicates.findGroups(listOf(low, high))
        assertEquals(2L, groups[0].suggestedKeeperId)
        assertTrue(groups[0].keeperReasons.any { it.contains("bitrate") })

        val lossless = candidate(
            3, sizeBytes = 30_000_000, mimeType = "audio/flac"
        )
        val favoriteMp3 = candidate(
            4, sizeBytes = 10_000_000, favorite = true, playlistCount = 3
        )
        assertEquals(
            3L,
            Duplicates.findGroups(listOf(lossless, favoriteMp3))[0]
                .suggestedKeeperId
        )

        // Same quality: the favorited / playlist copy wins.
        val plain = candidate(5)
        val loved = candidate(6, favorite = true, playlistCount = 2, playCount = 40)
        val lovedGroup = Duplicates.findGroups(listOf(plain, loved))[0]
        assertEquals(6L, lovedGroup.suggestedKeeperId)
        assertTrue(lovedGroup.keeperReasons.any { it.contains("favorited") })
    }

    @Test
    fun duplicateConfidenceFromHashAndSize() {
        val a = candidate(1, partialHash = "abc")
        val b = candidate(2, partialHash = "abc")
        assertEquals(
            DuplicateConfidence.IDENTICAL_FILE,
            Duplicates.findGroups(listOf(a, b))[0].confidence
        )
        val c = candidate(3, sizeBytes = 4_000_000, partialHash = "xyz")
        assertEquals(
            DuplicateConfidence.SAME_RECORDING,
            Duplicates.findGroups(listOf(a, c))[0].confidence
        )
        assertEquals(
            DuplicateConfidence.UNCONFIRMED,
            Duplicates.findGroups(listOf(candidate(4), candidate(5)))[0].confidence
        )
    }

    @Test
    fun partialHashConstruction() {
        val head = ByteArray(100) { it.toByte() }
        val tail = ByteArray(100) { (it + 1).toByte() }
        val hash = Duplicates.partialHash(1_000_000, head, tail)
        assertEquals(64, hash.length)
        assertEquals(hash, Duplicates.partialHash(1_000_000, head, tail))
        // Size participates: same windows, different size -> different hash.
        assertFalse(hash == Duplicates.partialHash(2_000_000, head, tail))
        assertFalse(hash == Duplicates.partialHash(1_000_000, tail, head))
    }

    // ---- Gapless vs crossfade ----

    @Test
    fun gaplessCrossfadeMutualExclusion() {
        var state = GaplessLogic.State(gapless = true, crossfadeSeconds = 0)
        state = GaplessLogic.setCrossfade(state, 6)
        assertFalse(state.gapless)
        assertEquals(6, state.crossfadeSeconds)
        assertTrue(GaplessLogic.crossfadeActive(state))
        state = GaplessLogic.setGapless(state, true)
        assertTrue(state.gapless)
        assertEquals(0, state.crossfadeSeconds)
        assertFalse(GaplessLogic.crossfadeActive(state))
        // Turning crossfade off does not force gapless on.
        state = GaplessLogic.setGapless(state, false)
        state = GaplessLogic.setCrossfade(state, 0)
        assertFalse(state.gapless)
        assertEquals(0, state.crossfadeSeconds)
    }

    // ---- ReplayGain parsing ----

    private fun txxxFrame(description: String, value: String, v24: Boolean): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(3) // UTF-8
        body.write(description.toByteArray(Charsets.UTF_8))
        body.write(0)
        body.write(value.toByteArray(Charsets.UTF_8))
        val payload = body.toByteArray()
        val frame = ByteArrayOutputStream()
        frame.write("TXXX".toByteArray(Charsets.US_ASCII))
        if (v24) {
            frame.write((payload.size shr 21) and 0x7F)
            frame.write((payload.size shr 14) and 0x7F)
            frame.write((payload.size shr 7) and 0x7F)
            frame.write(payload.size and 0x7F)
        } else {
            frame.write((payload.size shr 24) and 0xFF)
            frame.write((payload.size shr 16) and 0xFF)
            frame.write((payload.size shr 8) and 0xFF)
            frame.write(payload.size and 0xFF)
        }
        frame.write(0); frame.write(0)
        frame.write(payload)
        return frame.toByteArray()
    }

    private fun id3File(major: Int, frames: List<ByteArray>): ByteArray {
        val body = ByteArrayOutputStream()
        frames.forEach { body.write(it) }
        val payload = body.toByteArray()
        val out = ByteArrayOutputStream()
        out.write("ID3".toByteArray(Charsets.US_ASCII))
        out.write(major); out.write(0); out.write(0)
        out.write((payload.size shr 21) and 0x7F)
        out.write((payload.size shr 14) and 0x7F)
        out.write((payload.size shr 7) and 0x7F)
        out.write(payload.size and 0x7F)
        out.write(payload)
        out.write(ByteArray(64)) // fake audio
        return out.toByteArray()
    }

    @Test
    fun replayGainId3v23AndV24() {
        for (major in listOf(3, 4)) {
            val file = id3File(
                major,
                listOf(
                    txxxFrame("replaygain_track_gain", "-6.54 dB", major == 4),
                    txxxFrame("replaygain_album_gain", "-4.10 dB", major == 4),
                    txxxFrame("replaygain_track_peak", "0.987654", major == 4),
                    txxxFrame("replaygain_album_peak", "0.999", major == 4)
                )
            )
            val tags = ReplayGainParser.parseHead(file)
            assertNotNull("ID3v2.$major", tags)
            assertEquals(-6.54, tags!!.trackGainDb!!, 0.001)
            assertEquals(-4.10, tags.albumGainDb!!, 0.001)
            assertEquals(0.987654, tags.trackPeak!!, 0.0001)
            assertEquals(0.999, tags.albumPeak!!, 0.0001)
        }
    }

    @Test
    fun replayGainId3Utf16Txxx() {
        val body = ByteArrayOutputStream()
        body.write(1) // UTF-16 with BOM
        body.write("replaygain_track_gain".toByteArray(Charsets.UTF_16))
        body.write(0); body.write(0)
        body.write("+3.25 dB".toByteArray(Charsets.UTF_16))
        val payload = body.toByteArray()
        val frame = ByteArrayOutputStream()
        frame.write("TXXX".toByteArray(Charsets.US_ASCII))
        frame.write((payload.size shr 24) and 0xFF)
        frame.write((payload.size shr 16) and 0xFF)
        frame.write((payload.size shr 8) and 0xFF)
        frame.write(payload.size and 0xFF)
        frame.write(0); frame.write(0)
        frame.write(payload)
        val tags = ReplayGainParser.parseHead(id3File(3, listOf(frame.toByteArray())))
        assertNotNull(tags)
        assertEquals(3.25, tags!!.trackGainDb!!, 0.001)
    }

    private fun vorbisComment(entries: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        fun leInt(v: Int) {
            out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
            out.write((v shr 16) and 0xFF); out.write((v shr 24) and 0xFF)
        }
        val vendor = "ICE test".toByteArray(Charsets.UTF_8)
        leInt(vendor.size); out.write(vendor)
        leInt(entries.size)
        for (entry in entries) {
            val bytes = entry.toByteArray(Charsets.UTF_8)
            leInt(bytes.size); out.write(bytes)
        }
        out.write(1) // framing bit
        return out.toByteArray()
    }

    @Test
    fun replayGainFlacVorbisComment() {
        val comment = vorbisComment(
            listOf(
                "TITLE=Blue Sky",
                "REPLAYGAIN_TRACK_GAIN=-8.20 dB",
                "REPLAYGAIN_ALBUM_GAIN=-7.00 dB",
                "REPLAYGAIN_TRACK_PEAK=0.89125094"
            )
        )
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        // STREAMINFO block (type 0, 34 bytes), not last.
        out.write(0)
        out.write(0); out.write(0); out.write(34)
        out.write(ByteArray(34))
        // Vorbis comment block (type 4), last.
        out.write(0x80 or 4)
        out.write((comment.size shr 16) and 0xFF)
        out.write((comment.size shr 8) and 0xFF)
        out.write(comment.size and 0xFF)
        out.write(comment)
        val tags = ReplayGainParser.parseHead(out.toByteArray())
        assertNotNull(tags)
        assertEquals(-8.20, tags!!.trackGainDb!!, 0.001)
        assertEquals(-7.00, tags.albumGainDb!!, 0.001)
        assertEquals(0.89125094, tags.trackPeak!!, 0.0001)
    }

    private fun oggPage(sequence: Int, packet: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("OggS".toByteArray(Charsets.US_ASCII))
        out.write(0) // version
        out.write(if (sequence == 0) 2 else 0) // BOS flag
        repeat(8) { out.write(0) } // granule
        repeat(4) { out.write(1) } // serial
        out.write(sequence); repeat(3) { out.write(0) } // sequence LE
        repeat(4) { out.write(0) } // CRC (parser ignores)
        val segments = mutableListOf<Int>()
        var remaining = packet.size
        while (remaining >= 255) {
            segments += 255; remaining -= 255
        }
        segments += remaining
        out.write(segments.size)
        segments.forEach { out.write(it) }
        out.write(packet)
        return out.toByteArray()
    }

    @Test
    fun replayGainOggVorbisAndOpus() {
        val comment = vorbisComment(
            listOf("replaygain_track_gain=+2.50 dB", "replaygain_track_peak=0.5")
        )
        val vorbisId = byteArrayOf(1) + "vorbis".toByteArray(Charsets.US_ASCII) +
            ByteArray(23)
        val vorbisCommentPacket = byteArrayOf(3) +
            "vorbis".toByteArray(Charsets.US_ASCII) + comment
        val ogg = oggPage(0, vorbisId) + oggPage(1, vorbisCommentPacket)
        val tags = ReplayGainParser.parseHead(ogg)
        assertNotNull(tags)
        assertEquals(2.50, tags!!.trackGainDb!!, 0.001)
        assertEquals(0.5, tags.trackPeak!!, 0.001)

        val opusHead = "OpusHead".toByteArray(Charsets.US_ASCII) + ByteArray(11)
        val opusTags = "OpusTags".toByteArray(Charsets.US_ASCII) + comment
        val opus = oggPage(0, opusHead) + oggPage(1, opusTags)
        assertEquals(2.50, ReplayGainParser.parseHead(opus)!!.trackGainDb!!, 0.001)
    }

    @Test
    fun replayGainAbsentOrGarbageIsNull() {
        assertNull(ReplayGainParser.parseHead(ByteArray(0)))
        assertNull(ReplayGainParser.parseHead("not audio at all".toByteArray()))
        val noRg = id3File(3, listOf(txxxFrame("comment", "hello", false)))
        assertNull(ReplayGainParser.parseHead(noRg))
        assertNull(ReplayGainParser.parseGainValue("loud"))
        assertNull(ReplayGainParser.parsePeakValue("0"))
        assertEquals(-3.0, ReplayGainParser.parseGainValue("-3 dB")!!, 0.001)
    }

    // ---- Gain math ----

    @Test
    fun gainMathClippingAndUnity() {
        val info = LoudnessInfo(
            source = LoudnessSource.TAG, gainDb = 6.0, peak = 0.5
        )
        // Peak 0.5 allows at most +6.02 dB; preamp +6 would clip.
        assertEquals(6.02, LoudnessMath.totalGainDb(info, 6.0), 0.01)
        assertEquals(6.0, LoudnessMath.totalGainDb(info, 0.0), 0.001)
        // Peak at full scale: no positive gain at all.
        val hot = LoudnessInfo(source = LoudnessSource.TAG, gainDb = 4.0, peak = 1.0)
        assertEquals(0.0, LoudnessMath.totalGainDb(hot, 0.0), 0.001)
        // Unknown loudness is unity even with preamp.
        assertEquals(0.0, LoudnessMath.totalGainDb(LoudnessInfo(), 12.0), 0.001)
        // Attenuation passes through with preamp.
        val quiet = LoudnessInfo(source = LoudnessSource.TAG, gainDb = -9.0, peak = 0.99)
        assertEquals(-12.0, LoudnessMath.totalGainDb(quiet, -3.0), 0.001)
    }

    @Test
    fun gainAppliedSplit() {
        val boost = LoudnessMath.appliedGain(6.0)
        assertEquals(1f, boost.volumeFactor, 0.001f)
        assertEquals(600, boost.enhancerMillibels)
        val cut = LoudnessMath.appliedGain(-6.0)
        assertEquals(0.501f, cut.volumeFactor, 0.002f)
        assertEquals(0, cut.enhancerMillibels)
        val unity = LoudnessMath.appliedGain(0.0)
        assertEquals(1f, unity.volumeFactor, 0.001f)
        assertEquals(0, unity.enhancerMillibels)
    }

    @Test
    fun loudnessResolveModes() {
        val tags = ReplayGainTags(
            trackGainDb = -6.0, albumGainDb = -4.0,
            trackPeak = 0.9, albumPeak = 0.95
        )
        assertEquals(
            LoudnessSource.NONE,
            LoudnessMath.resolve(LoudnessMode.OFF, tags, -20.0, 0.8).source
        )
        val track = LoudnessMath.resolve(LoudnessMode.TRACK, tags, null, null)
        assertEquals(-6.0, track.gainDb!!, 0.001)
        assertEquals(LoudnessSource.TAG, track.source)
        val album = LoudnessMath.resolve(LoudnessMode.ALBUM, tags, null, null)
        assertEquals(-4.0, album.gainDb!!, 0.001)
        // Album mode without album tag falls back to track tag.
        val trackOnly = ReplayGainTags(trackGainDb = -6.0, trackPeak = 0.9)
        val fallback = LoudnessMath.resolve(LoudnessMode.ALBUM, trackOnly, null, null)
        assertEquals(-6.0, fallback.gainDb!!, 0.001)
        assertTrue(fallback.detail.contains("no album tag"))
        // Measured: -23 LUFS -> +5 dB toward the -18 target.
        val measured = LoudnessMath.resolve(LoudnessMode.TRACK, null, -23.0, 0.4)
        assertEquals(LoudnessSource.MEASURED, measured.source)
        assertEquals(5.0, measured.gainDb!!, 0.001)
        // Nothing known: no gain, unity downstream.
        val unknown = LoudnessMath.resolve(LoudnessMode.TRACK, null, null, null)
        assertEquals(LoudnessSource.NONE, unknown.source)
        assertNull(unknown.gainDb)
    }

    @Test
    fun albumLufsEnergyAverage() {
        assertNull(LoudnessMath.albumLufs(emptyList()))
        assertEquals(-18.0, LoudnessMath.albumLufs(listOf(-18.0, -18.0))!!, 0.001)
        // Energy average sits closer to the louder track than arithmetic.
        val avg = LoudnessMath.albumLufs(listOf(-10.0, -20.0))!!
        assertTrue(avg > -15.0 && avg < -12.0)
    }

    // ---- Measured loudness on synthetic PCM ----

    private fun sine(
        seconds: Double,
        amplitude: Double,
        channels: Int = 2,
        sampleRate: Int = 44_100,
        frequency: Double = 1000.0
    ): FloatArray {
        val frames = (seconds * sampleRate).toInt()
        val out = FloatArray(frames * channels)
        for (frame in 0 until frames) {
            val value = (amplitude * sin(2 * PI * frequency * frame / sampleRate))
                .toFloat()
            for (c in 0 until channels) out[frame * channels + c] = value
        }
        return out
    }

    @Test
    fun measuredLoudnessSineStereo() {
        val acc = PcmLoudnessAccumulator(44_100, 2)
        acc.addInterleaved(sine(2.0, 0.5))
        val measured = acc.finish()
        assertNotNull(measured)
        // Per-channel mean square 0.125, summed 0.25 ->
        // -0.691 + 10*log10(0.25) = -6.71 LUFS approx.
        assertEquals(-6.71, measured!!.integratedLufs, 0.15)
        assertEquals(0.5, measured.truePeak, 0.02)
        assertEquals(2000L, measured.analyzedMs)
    }

    @Test
    fun measuredLoudnessQuietAndSilenceGating() {
        // -20 dB quieter sine measures ~20 LU lower.
        val loud = PcmLoudnessAccumulator(44_100, 2)
            .apply { addInterleaved(sine(2.0, 0.5)) }.finish()!!
        val quiet = PcmLoudnessAccumulator(44_100, 2)
            .apply { addInterleaved(sine(2.0, 0.05)) }.finish()!!
        assertEquals(20.0, loud.integratedLufs - quiet.integratedLufs, 0.3)

        // Half silence: gating keeps integrated near the loud half,
        // not 3 LU below it as an ungated average would give.
        val mixed = PcmLoudnessAccumulator(44_100, 2)
        mixed.addInterleaved(sine(2.0, 0.5))
        mixed.addInterleaved(FloatArray(44_100 * 2 * 2))
        val mixedMeasured = mixed.finish()!!
        assertTrue(
            "gated ${mixedMeasured.integratedLufs} vs loud ${loud.integratedLufs}",
            mixedMeasured.integratedLufs > loud.integratedLufs - 1.0
        )

        // Pure silence and empty input produce no value (never fake).
        val silence = PcmLoudnessAccumulator(44_100, 2)
        silence.addInterleaved(FloatArray(44_100 * 2))
        assertNull(silence.finish())
        assertNull(PcmLoudnessAccumulator(44_100, 2).finish())
    }

    @Test
    fun measuredLoudnessShortPcmAndPeak() {
        val acc = PcmLoudnessAccumulator(44_100, 1)
        // Full-scale-ish short samples, mono.
        acc.addInterleavedShorts(ShortArray(44_100) { 16384 })
        val measured = acc.finish()!!
        // Constant 0.5 mono: mean square 0.25 -> same -6.71 approx.
        assertEquals(-6.71, measured.integratedLufs, 0.15)
        assertEquals(0.5, measured.truePeak, 0.01)
    }
}
