package com.pro.ice

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Semaphore

/**
 * Android side of v2.13 features 4-5: bounded partial-content hashing,
 * bounded ReplayGain header reads, and background measured-loudness
 * analysis (MediaExtractor + MediaCodec PCM decode). Everything is
 * size/time/concurrency bounded and cached in Room; unknown stays
 * unknown — no values are invented.
 */
object LibraryAudioEngine {

    /** ReplayGain headers are read from at most this many leading bytes. */
    const val HEADER_READ_LIMIT_BYTES = 1024 * 1024

    /** Measured analysis decodes at most this much audio per track. */
    const val MAX_ANALYZE_MS = 10 * 60 * 1000L

    /** Wall-clock cap per analyzed track. */
    const val MAX_ANALYZE_WALL_MS = 120_000L

    /** One decode at a time, ever: analysis must not fight playback. */
    private val decodePermit = Semaphore(1)
    private val analyzingIds = mutableSetOf<Long>()

    fun isAnalyzing(songId: Long): Boolean = synchronized(analyzingIds) {
        songId in analyzingIds
    }

    // ------------------------------------------------------------------
    // Duplicate partial hash (first + last 64 KB via content resolver)
    // ------------------------------------------------------------------

    /**
     * Partial hash for one track, from the Room cache when still valid.
     * Reads at most 128 KB through the content resolver (seekable file
     * descriptor). Null when the file cannot be opened/read.
     */
    suspend fun partialHash(context: Context, song: Song): String? =
        withContext(Dispatchers.IO) {
            val dao = IceDatabase.get(context).dao()
            try {
                dao.partialHash(song.id)
                    ?.takeIf { it.isValidFor(song) }
                    ?.let { return@withContext it.hash }
            } catch (_: Exception) {
            }
            val hash = computePartialHash(context, song) ?: return@withContext null
            try {
                dao.upsertPartialHash(
                    PartialHashEntity(
                        songId = song.id,
                        fileSize = song.sizeBytes,
                        dateModified = song.dateModified,
                        hash = hash,
                        computedAt = System.currentTimeMillis()
                    )
                )
            } catch (_: Exception) {
            }
            hash
        }

    private fun computePartialHash(context: Context, song: Song): String? {
        val window = Duplicates.PARTIAL_WINDOW_BYTES
        return try {
            context.contentResolver.openFileDescriptor(song.uri, "r")?.use { pfd ->
                val size = pfd.statSize.takeIf { it > 0 } ?: song.sizeBytes
                if (size <= 0) return null
                FileInputStream(pfd.fileDescriptor).use { input ->
                    val channel = input.channel
                    fun readAt(position: Long, length: Int): ByteArray {
                        val buffer = ByteBuffer.allocate(length)
                        var read = 0
                        while (read < length) {
                            val n = channel.read(buffer, position + read)
                            if (n < 0) break
                            read += n
                        }
                        return buffer.array().copyOf(read)
                    }
                    val headLength = minOf(window.toLong(), size).toInt()
                    val head = readAt(0, headLength)
                    val tail = if (size > window) {
                        readAt(size - window, window)
                    } else ByteArray(0)
                    if (head.isEmpty()) null
                    else Duplicates.partialHash(size, head, tail)
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------
    // ReplayGain header read (bounded)
    // ------------------------------------------------------------------

    /** Read at most [HEADER_READ_LIMIT_BYTES] from the start of a track. */
    fun readHeader(context: Context, song: Song): ByteArray? = try {
        context.contentResolver.openInputStream(song.uri)?.use { input ->
            val buffer = ByteArray(HEADER_READ_LIMIT_BYTES)
            var read = 0
            while (read < buffer.size) {
                val n = input.read(buffer, read, buffer.size - read)
                if (n < 0) break
                read += n
            }
            buffer.copyOf(read)
        }
    } catch (_: Exception) {
        null
    }

    fun readReplayGainTags(context: Context, song: Song): ReplayGainTags? {
        val head = readHeader(context, song) ?: return null
        return ReplayGainParser.parseHead(head)
    }

    // ------------------------------------------------------------------
    // Loudness resolution + cache
    // ------------------------------------------------------------------

    /**
     * Resolve loudness for playback: Room cache first, then a bounded
     * ReplayGain header parse (cached), then — only when [analyzeIfMissing]
     * and the mode is on — a background PCM measurement (cached). Album
     * mode uses the energy average of the album's measured tracks when
     * at least two are known.
     */
    suspend fun resolveLoudness(
        context: Context,
        song: Song,
        mode: LoudnessMode,
        albumSongs: List<Song> = emptyList(),
        analyzeIfMissing: Boolean = true
    ): LoudnessInfo = withContext(Dispatchers.IO) {
        if (mode == LoudnessMode.OFF) {
            return@withContext LoudnessMath.resolve(mode, null, null, null)
        }
        val dao = IceDatabase.get(context).dao()
        var row = try {
            dao.loudness(song.id)?.takeIf { it.isValidFor(song) }
        } catch (_: Exception) {
            null
        }
        if (row == null) {
            // First sight of this file version: look for RG tags.
            val tags = readReplayGainTags(context, song)
            row = LoudnessEntity(
                songId = song.id,
                fileSize = song.sizeBytes,
                dateModified = song.dateModified,
                source = if (tags?.hasAnyGain == true) "tag" else "none",
                trackGainDb = tags?.trackGainDb,
                albumGainDb = tags?.albumGainDb,
                trackPeak = tags?.trackPeak,
                albumPeak = tags?.albumPeak,
                updatedAt = System.currentTimeMillis()
            )
            try {
                dao.upsertLoudness(row)
            } catch (_: Exception) {
            }
        }
        if (row.tags() == null && row.measuredLufs == null && analyzeIfMissing) {
            val measured = analyzeTrack(context, song)
            if (measured != null) {
                row = row.copy(
                    source = "measured",
                    measuredLufs = measured.integratedLufs,
                    measuredPeak = measured.truePeak,
                    analyzedMs = measured.analyzedMs,
                    updatedAt = System.currentTimeMillis()
                )
                try {
                    dao.upsertLoudness(row)
                } catch (_: Exception) {
                }
            }
        }
        val albumLufs = if (mode == LoudnessMode.ALBUM && row.tags() == null) {
            val albumIds = albumSongs.map { it.id }.toSet()
            val measured = try {
                dao.allLoudness()
                    .filter { it.songId in albumIds && it.measuredLufs != null }
                    .mapNotNull { it.measuredLufs }
            } catch (_: Exception) {
                emptyList()
            }
            if (measured.size >= 2) LoudnessMath.albumLufs(measured) else null
        } else null
        LoudnessMath.resolve(
            mode = mode,
            tags = row.tags(),
            measuredTrackLufs = row.measuredLufs,
            measuredTrackPeak = row.measuredPeak,
            measuredAlbumLufs = albumLufs
        )
    }

    /**
     * Analyze up to [limit] tracks that lack both RG tags and a measured
     * value, sequentially. Returns (analyzed, skippedOrFailed). Bounded
     * and cancellable; progress is reported per track.
     */
    suspend fun analyzeLibrary(
        context: Context,
        songs: List<Song>,
        limit: Int = 50,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val dao = IceDatabase.get(context).dao()
        val cached = try {
            dao.allLoudness().associateBy { it.songId }
        } catch (_: Exception) {
            emptyMap()
        }
        val pending = songs.filter { song ->
            val row = cached[song.id]?.takeIf { it.isValidFor(song) }
            row == null || (row.tags() == null && row.measuredLufs == null)
        }.take(limit.coerceIn(1, 200))
        var analyzed = 0
        var skipped = 0
        pending.forEachIndexed { index, song ->
            currentCoroutineContext().ensureActive()
            val info = resolveLoudness(
                context, song, LoudnessMode.TRACK, analyzeIfMissing = true
            )
            if (info.source == LoudnessSource.NONE) skipped++ else analyzed++
            onProgress(index + 1, pending.size)
        }
        analyzed to skipped
    }

    /** How many of [songs] already have tag or measured loudness cached. */
    suspend fun loudnessCoverage(
        context: Context,
        songs: List<Song>
    ): Int = withContext(Dispatchers.IO) {
        val cached = try {
            IceDatabase.get(context).dao().allLoudness().associateBy { it.songId }
        } catch (_: Exception) {
            emptyMap()
        }
        songs.count { song ->
            val row = cached[song.id]?.takeIf { it.isValidFor(song) }
            row != null && (row.tags() != null || row.measuredLufs != null)
        }
    }

    // ------------------------------------------------------------------
    // Measured loudness: decode PCM with MediaCodec (bounded)
    // ------------------------------------------------------------------

    /**
     * Decode a track to PCM and measure approximate integrated loudness
     * + true-peak estimate. At most [MAX_ANALYZE_MS] of audio and
     * [MAX_ANALYZE_WALL_MS] wall time; one decode at a time process-wide
     * (returns null immediately if another analysis is running, so
     * playback-triggered analysis never queues up behind a batch).
     */
    suspend fun analyzeTrack(context: Context, song: Song): MeasuredLoudness? {
        synchronized(analyzingIds) {
            if (song.id in analyzingIds) return null
            analyzingIds += song.id
        }
        try {
            if (!decodePermit.tryAcquire()) return null
            try {
                return withContext(Dispatchers.IO) { decodeAndMeasure(context, song) }
            } finally {
                decodePermit.release()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        } finally {
            synchronized(analyzingIds) { analyzingIds -= song.id }
        }
    }

    private suspend fun decodeAndMeasure(
        context: Context,
        song: Song
    ): MeasuredLoudness? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, song.uri, null)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(i)
                val mime = candidate.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = candidate
                    break
                }
            }
            if (trackIndex < 0 || format == null) return null
            extractor.selectTrack(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val deadline = System.currentTimeMillis() + MAX_ANALYZE_WALL_MS
            var accumulator: PcmLoudnessAccumulator? = null
            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()
            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (System.currentTimeMillis() > deadline) break
                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val buffer = codec.getInputBuffer(inputIndex)
                        val sampleTimeUs = extractor.sampleTime
                        val size = if (buffer != null) {
                            extractor.readSampleData(buffer, 0)
                        } else -1
                        if (size < 0 || sampleTimeUs > MAX_ANALYZE_MS * 1000) {
                            codec.queueInputBuffer(
                                inputIndex, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(
                                inputIndex, 0, size,
                                sampleTimeUs.coerceAtLeast(0), 0
                            )
                            extractor.advance()
                        }
                    }
                }
                val outputIndex = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outputIndex >= 0 -> {
                        val outputFormat = codec.outputFormat
                        val sampleRate = outputFormat.getInteger(
                            MediaFormat.KEY_SAMPLE_RATE
                        )
                        val channels = outputFormat.getInteger(
                            MediaFormat.KEY_CHANNEL_COUNT
                        ).coerceIn(1, 8)
                        val acc = accumulator ?: PcmLoudnessAccumulator(
                            sampleRate, channels
                        ).also { accumulator = it }
                        val buffer = codec.getOutputBuffer(outputIndex)
                        if (buffer != null && info.size > 0) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            val pcmEncoding = if (outputFormat.containsKey(
                                    MediaFormat.KEY_PCM_ENCODING
                                )
                            ) {
                                outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            } else {
                                android.media.AudioFormat.ENCODING_PCM_16BIT
                            }
                            if (pcmEncoding ==
                                android.media.AudioFormat.ENCODING_PCM_FLOAT
                            ) {
                                val floats = FloatArray(info.size / 4)
                                buffer.order(ByteOrder.nativeOrder())
                                    .asFloatBuffer().get(floats)
                                acc.addInterleaved(floats)
                            } else {
                                val shorts = ShortArray(info.size / 2)
                                buffer.order(ByteOrder.nativeOrder())
                                    .asShortBuffer().get(shorts)
                                acc.addInterleavedShorts(shorts)
                            }
                        }
                        codec.releaseOutputBuffer(outputIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outputDone = true
                        }
                    }
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        // Accumulator is created from the new format on the
                        // next output buffer.
                        accumulator = null
                    }
                }
            }
            return accumulator?.finish()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        } finally {
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            try {
                codec?.release()
            } catch (_: Exception) {
            }
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }
    }

    /** True when ICE has local artwork (manual or cached) for a song. */
    fun hasLocalArtwork(context: Context, song: Song): Boolean {
        val dir = File(context.filesDir, "artwork")
        return File(dir, "manual_${song.id}.jpg").let {
            it.exists() && it.length() > 0
        } || File(
            dir,
            "${ArtworkMatching.cacheKey(song.title, song.artist, song.album)}.jpg"
        ).let { it.exists() && it.length() > 0 }
    }
}
