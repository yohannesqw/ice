package com.pro.ice

import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Pure tag reading/writing for the tag editor (v2.13 feature 14).
 * No Android dependencies; unit-tested with synthetic MP3/FLAC files.
 *
 * Writable formats, written by ICE's own writers:
 *  - MP3 with ID3v2.3 / ID3v2.4 (or no tag yet): unknown frames, APIC
 *    embedded art, TXXX (incl. ReplayGain), COMM/USLT etc. are preserved
 *    byte-for-byte; only frames whose edited value actually changed are
 *    replaced. Audio bytes after the tag (including any ID3v1 trailer)
 *    are preserved exactly.
 *  - FLAC: the Vorbis comment block is rewritten in place among the
 *    other metadata blocks; STREAMINFO, PICTURE, PADDING and unknown
 *    blocks and every audio frame are preserved byte-for-byte. Unknown
 *    comment entries (incl. ReplayGain) and the vendor string survive;
 *    only changed keys are replaced.
 * Everything else (M4A/MP4, OGG/Opus, WAV, ID3v2.2, …) is read-only
 * with an honest message — ICE never pretends to write what it cannot.
 */

data class AudioTags(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val albumArtist: String = "",
    /** 0 = unset. */
    val year: Int = 0,
    /** 0 = unset. */
    val trackNumber: Int = 0,
    /** 0 = unset; preserved from "3/12" style track fields. */
    val trackTotal: Int = 0,
    val genre: String = ""
) {
    fun toJson(): String {
        val o = JSONObject()
        o.put("title", title); o.put("artist", artist); o.put("album", album)
        o.put("albumArtist", albumArtist); o.put("year", year)
        o.put("trackNumber", trackNumber); o.put("trackTotal", trackTotal)
        o.put("genre", genre)
        return o.toString()
    }

    companion object {
        fun fromJson(json: String): AudioTags? = try {
            val o = JSONObject(json)
            AudioTags(
                title = o.optString("title"), artist = o.optString("artist"),
                album = o.optString("album"),
                albumArtist = o.optString("albumArtist"),
                year = o.optInt("year"), trackNumber = o.optInt("trackNumber"),
                trackTotal = o.optInt("trackTotal"), genre = o.optString("genre")
            )
        } catch (_: Exception) {
            null
        }
    }
}

enum class TagFormat(val label: String, val writable: Boolean) {
    MP3_ID3V23("MP3 · ID3v2.3", true),
    MP3_ID3V24("MP3 · ID3v2.4", true),
    MP3_UNTAGGED("MP3 · no tag yet", true),
    FLAC("FLAC · Vorbis comments", true),
    M4A("M4A/MP4", false),
    OGG("OGG/Opus", false),
    WAV("WAV", false),
    ID3V22("MP3 · ID3v2.2", false),
    UNKNOWN("Unknown format", false)
}

class TagException(message: String) : Exception(message)

data class ParsedTags(
    val format: TagFormat,
    val tags: AudioTags,
    /** Byte offset where audio data begins (after tag/metadata blocks). */
    val audioStart: Int
)

object TagEditorCore {

    /** Hard cap for reading a whole file into memory to rewrite tags. */
    const val MAX_FILE_BYTES: Long = 200L * 1024 * 1024

    /** Header reads for display never exceed this. */
    const val MAX_HEADER_BYTES: Int = 32 * 1024 * 1024

    fun readOnlyMessage(format: TagFormat): String = when (format) {
        TagFormat.M4A ->
            "M4A/MP4 tags are read-only in ICE for now — the file will not " +
                "be modified. You can still save title/artist/album in ICE only."
        TagFormat.OGG ->
            "OGG/Opus tags are read-only in ICE for now — the file will not " +
                "be modified. You can still save title/artist/album in ICE only."
        TagFormat.WAV ->
            "WAV tags are read-only in ICE — the file will not be modified. " +
                "You can still save title/artist/album in ICE only."
        TagFormat.ID3V22 ->
            "This MP3 uses old ID3v2.2 tags, which ICE does not rewrite — " +
                "the file will not be modified."
        TagFormat.UNKNOWN ->
            "ICE could not recognize this file's tag format, so it will not " +
                "be modified."
        else -> ""
    }

    /** Detect format from magic bytes (mime/extension only as a hint). */
    fun detectFormat(head: ByteArray, mimeType: String = "", path: String? = null): TagFormat {
        fun ascii(offset: Int, s: String): Boolean =
            head.size >= offset + s.length &&
                s.indices.all { head[offset + it] == s[it].code.toByte() }
        return when {
            ascii(0, "fLaC") -> TagFormat.FLAC
            ascii(0, "OggS") -> TagFormat.OGG
            ascii(0, "RIFF") && ascii(8, "WAVE") -> TagFormat.WAV
            ascii(4, "ftyp") -> TagFormat.M4A
            ascii(0, "ID3") && head.size >= 4 -> when (head[3].toInt() and 0xFF) {
                3 -> TagFormat.MP3_ID3V23
                4 -> TagFormat.MP3_ID3V24
                2 -> TagFormat.ID3V22
                else -> TagFormat.UNKNOWN
            }
            // MPEG audio frame sync (untagged MP3).
            head.size >= 2 && head[0] == 0xFF.toByte() &&
                (head[1].toInt() and 0xE0) == 0xE0 -> TagFormat.MP3_UNTAGGED
            else -> {
                val hint = (mimeType + " " + path.orEmpty()).lowercase()
                when {
                    "flac" in hint -> TagFormat.FLAC
                    "mp4" in hint || "m4a" in hint || "aac" in hint -> TagFormat.M4A
                    "ogg" in hint || "opus" in hint -> TagFormat.OGG
                    "wav" in hint -> TagFormat.WAV
                    "mpeg" in hint || "mp3" in hint -> TagFormat.MP3_UNTAGGED
                    else -> TagFormat.UNKNOWN
                }
            }
        }
    }

    /**
     * Parse tags from [bytes]. For display this may be only the file head
     * (tag/metadata blocks); [ParsedTags.audioStart] then points past the
     * tag within the given bytes. Throws [TagException] on corrupt tags —
     * such files are never rewritten.
     */
    fun parse(bytes: ByteArray, mimeType: String = "", path: String? = null): ParsedTags {
        return when (val format = detectFormat(bytes, mimeType, path)) {
            TagFormat.MP3_ID3V23, TagFormat.MP3_ID3V24 -> parseId3(bytes, format)
            TagFormat.MP3_UNTAGGED -> ParsedTags(format, AudioTags(), 0)
            TagFormat.FLAC -> parseFlac(bytes)
            else -> ParsedTags(format, AudioTags(), 0)
        }
    }

    /**
     * Return a new file image with [newTags] written. Only changed fields
     * replace existing frames/entries; everything else is preserved.
     * Throws [TagException] for read-only formats and corrupt input; the
     * caller must verify with [verify] before touching the real file.
     */
    fun writeTags(bytes: ByteArray, newTags: AudioTags): ByteArray {
        val parsed = parse(bytes)
        return when (parsed.format) {
            TagFormat.MP3_ID3V23, TagFormat.MP3_ID3V24, TagFormat.MP3_UNTAGGED ->
                writeId3(bytes, parsed, newTags)
            TagFormat.FLAC -> writeFlac(bytes, parsed, newTags)
            else -> throw TagException(readOnlyMessage(parsed.format))
        }
    }

    /**
     * Verify a rewritten image: tags reparse to [expected] and the audio
     * payload is byte-identical to the original's. Returns an error
     * message, or null when the rewrite is sound.
     */
    fun verify(original: ByteArray, rewritten: ByteArray, expected: AudioTags): String? {
        val before = try {
            parse(original)
        } catch (e: TagException) {
            return "Original tags unreadable: ${e.message}"
        }
        val after = try {
            parse(rewritten)
        } catch (e: TagException) {
            return "Rewritten tags do not reparse: ${e.message}"
        }
        if (after.tags != expected.copy(
                trackTotal = if (expected.trackNumber > 0) expected.trackTotal else 0
            )
        ) {
            return "Rewritten tags do not match the edit " +
                "(got ${after.tags}, expected $expected)."
        }
        val audioBefore = original.copyOfRange(before.audioStart, original.size)
        val audioAfter = rewritten.copyOfRange(after.audioStart, rewritten.size)
        if (!audioBefore.contentEquals(audioAfter)) {
            return "Audio data would change — refusing to write."
        }
        return null
    }

    // -------------------------------------------------------------------
    // Shared helpers
    // -------------------------------------------------------------------

    private fun synchsafe(bytes: ByteArray, offset: Int): Int? {
        if (offset + 4 > bytes.size) return null
        var value = 0
        for (i in 0 until 4) {
            val b = bytes[offset + i].toInt() and 0xFF
            if (b and 0x80 != 0) return null
            value = (value shl 7) or b
        }
        return value
    }

    private fun synchsafeBytes(value: Int): ByteArray = byteArrayOf(
        ((value shr 21) and 0x7F).toByte(),
        ((value shr 14) and 0x7F).toByte(),
        ((value shr 7) and 0x7F).toByte(),
        (value and 0x7F).toByte()
    )

    private fun beInt(bytes: ByteArray, offset: Int): Int {
        if (offset + 4 > bytes.size) return -1
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }

    private fun beIntBytes(value: Int): ByteArray = byteArrayOf(
        ((value shr 24) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        (value and 0xFF).toByte()
    )

    /** "3/12" -> 3 to 12; "3" -> 3 to 0; junk -> 0 to 0. */
    fun parseTrack(raw: String): Pair<Int, Int> {
        val parts = raw.trim().split('/', limit = 2)
        val number = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: 0
        val total = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
        return number.coerceAtLeast(0) to total.coerceAtLeast(0)
    }

    fun formatTrack(tags: AudioTags): String = when {
        tags.trackNumber <= 0 -> ""
        tags.trackTotal > 0 -> "${tags.trackNumber}/${tags.trackTotal}"
        else -> tags.trackNumber.toString()
    }

    /** First plausible 4-digit year in a date string, else 0. */
    fun parseYear(raw: String): Int =
        Regex("""(1[5-9]\d\d|20\d\d|21\d\d)""").find(raw)?.value?.toIntOrNull() ?: 0

    // ID3v1 genre table (the common 0..125 set) for "(17)" style TCON.
    private val id3v1Genres = listOf(
        "Blues", "Classic Rock", "Country", "Dance", "Disco", "Funk",
        "Grunge", "Hip-Hop", "Jazz", "Metal", "New Age", "Oldies", "Other",
        "Pop", "R&B", "Rap", "Reggae", "Rock", "Techno", "Industrial",
        "Alternative", "Ska", "Death Metal", "Pranks", "Soundtrack",
        "Euro-Techno", "Ambient", "Trip-Hop", "Vocal", "Jazz+Funk",
        "Fusion", "Trance", "Classical", "Instrumental", "Acid", "House",
        "Game", "Sound Clip", "Gospel", "Noise", "AlternRock", "Bass",
        "Soul", "Punk", "Space", "Meditative", "Instrumental Pop",
        "Instrumental Rock", "Ethnic", "Gothic", "Darkwave",
        "Techno-Industrial", "Electronic", "Pop-Folk", "Eurodance",
        "Dream", "Southern Rock", "Comedy", "Cult", "Gangsta", "Top 40",
        "Christian Rap", "Pop/Funk", "Jungle", "Native American", "Cabaret",
        "New Wave", "Psychadelic", "Rave", "Showtunes", "Trailer", "Lo-Fi",
        "Tribal", "Acid Punk", "Acid Jazz", "Polka", "Retro", "Musical",
        "Rock & Roll", "Hard Rock", "Folk", "Folk-Rock", "National Folk",
        "Swing", "Fast Fusion", "Bebob", "Latin", "Revival", "Celtic",
        "Bluegrass", "Avantgarde", "Gothic Rock", "Progressive Rock",
        "Psychedelic Rock", "Symphonic Rock", "Slow Rock", "Big Band",
        "Chorus", "Easy Listening", "Acoustic", "Humour", "Speech",
        "Chanson", "Opera", "Chamber Music", "Sonata", "Symphony",
        "Booty Bass", "Primus", "Porn Groove", "Satire", "Slow Jam",
        "Club", "Tango", "Samba", "Folklore", "Ballad", "Power Ballad",
        "Rhythmic Soul", "Freestyle", "Duet", "Punk Rock", "Drum Solo",
        "Acapella", "Euro-House", "Dance Hall"
    )

    /** "(17)" -> "Rock"; "(RX)" -> "Remix"; plain text passes through. */
    fun decodeGenre(raw: String): String {
        val trimmed = raw.trim()
        val match = Regex("""^\((\d+|RX|CR)\)\s*(.*)$""").find(trimmed)
            ?: return trimmed
        val code = match.groupValues[1]
        val rest = match.groupValues[2].trim()
        if (rest.isNotEmpty()) return rest
        return when (code) {
            "RX" -> "Remix"
            "CR" -> "Cover"
            else -> id3v1Genres.getOrNull(code.toIntOrNull() ?: -1) ?: trimmed
        }
    }

    // -------------------------------------------------------------------
    // ID3v2.3 / v2.4
    // -------------------------------------------------------------------

    private class Id3Frame(
        val id: String,
        val flags: Int,
        val payload: ByteArray
    )

    private class Id3Tag(
        val major: Int,
        val frames: List<Id3Frame>,
        /** Total tag bytes in the file, header and footer included. */
        val totalSize: Int
    )

    private fun readId3(bytes: ByteArray): Id3Tag {
        if (bytes.size < 10) throw TagException("Truncated ID3 header.")
        val major = bytes[3].toInt() and 0xFF
        if (major != 3 && major != 4) {
            throw TagException("Unsupported ID3 version 2.$major.")
        }
        val flags = bytes[5].toInt() and 0xFF
        val tagSize = synchsafe(bytes, 6)
            ?: throw TagException("Corrupt ID3 tag size.")
        val hasFooter = major == 4 && flags and 0x10 != 0
        val totalSize = 10 + tagSize + if (hasFooter) 10 else 0
        if (totalSize > bytes.size) {
            throw TagException(
                "ID3 tag claims $totalSize bytes but only ${bytes.size} " +
                    "are available (truncated file or header read)."
            )
        }
        var body = bytes.copyOfRange(10, 10 + tagSize)
        if (flags and 0x80 != 0) {
            // Unsynchronisation: 0xFF 0x00 -> 0xFF throughout the tag.
            val clean = ByteArrayOutputStream(body.size)
            var i = 0
            while (i < body.size) {
                clean.write(body[i].toInt())
                if (body[i] == 0xFF.toByte() && i + 1 < body.size &&
                    body[i + 1] == 0.toByte()
                ) {
                    i++
                }
                i++
            }
            body = clean.toByteArray()
        }
        var pos = 0
        if (flags and 0x40 != 0) {
            // Extended header: skip it (it is dropped on rewrite; its CRC
            // would be invalid after any edit anyway).
            if (body.size < 4) throw TagException("Truncated ID3 extended header.")
            val extSize = if (major == 4) {
                synchsafe(body, 0) ?: throw TagException("Corrupt ID3 extended header.")
            } else {
                beInt(body, 0) + 4
            }
            if (extSize < 4 || extSize > body.size) {
                throw TagException("Corrupt ID3 extended header size.")
            }
            pos = extSize
        }
        val frames = ArrayList<Id3Frame>()
        while (pos + 10 <= body.size) {
            val id = String(body, pos, 4, Charsets.US_ASCII)
            if (id.all { it == '\u0000' }) break // padding
            if (!id.all { it in 'A'..'Z' || it in '0'..'9' }) {
                throw TagException("Corrupt ID3 frame id at offset $pos.")
            }
            val frameSize = if (major == 4) {
                synchsafe(body, pos + 4)
                    ?: throw TagException("Corrupt ID3v2.4 frame size for $id.")
            } else {
                beInt(body, pos + 4)
            }
            if (frameSize < 0 || pos + 10 + frameSize > body.size) {
                throw TagException("ID3 frame $id extends past the tag.")
            }
            val frameFlags = ((body[pos + 8].toInt() and 0xFF) shl 8) or
                (body[pos + 9].toInt() and 0xFF)
            frames += Id3Frame(
                id, frameFlags,
                body.copyOfRange(pos + 10, pos + 10 + frameSize)
            )
            pos += 10 + frameSize
        }
        // Anything left must be zero padding.
        for (i in pos until body.size) {
            if (body[i] != 0.toByte()) {
                throw TagException("Unexpected non-padding data in ID3 tag.")
            }
        }
        return Id3Tag(major, frames, totalSize)
    }

    private fun decodeTextFrame(payload: ByteArray): String {
        if (payload.isEmpty()) return ""
        val encoding = payload[0].toInt() and 0xFF
        val body = payload.copyOfRange(1, payload.size)
        val text = when (encoding) {
            0 -> String(body, Charsets.ISO_8859_1)
            1 -> String(body, Charsets.UTF_16)
            2 -> String(body, Charsets.UTF_16BE)
            3 -> String(body, Charsets.UTF_8)
            else -> String(body, Charsets.ISO_8859_1)
        }
        // Multi-value frames: the editor edits the first value; unchanged
        // frames keep every value because they are preserved as-is.
        return text.split('\u0000').firstOrNull()?.trim().orEmpty()
    }

    private fun encodeTextFrame(major: Int, value: String): ByteArray {
        return if (major == 4) {
            byteArrayOf(3) + value.toByteArray(Charsets.UTF_8)
        } else if (value.all { it.code < 256 }) {
            byteArrayOf(0) + value.toByteArray(Charsets.ISO_8859_1)
        } else {
            // ID3v2.3 has no UTF-8; UTF-16 with BOM is the spec encoding.
            byteArrayOf(1) + value.toByteArray(Charsets.UTF_16)
        }
    }

    private fun tagsFromFrames(frames: List<Id3Frame>): AudioTags {
        fun text(vararg ids: String): String {
            for (id in ids) {
                val frame = frames.firstOrNull { it.id == id } ?: continue
                val value = decodeTextFrame(frame.payload)
                if (value.isNotEmpty()) return value
            }
            return ""
        }
        val (track, total) = parseTrack(text("TRCK"))
        return AudioTags(
            title = text("TIT2"),
            artist = text("TPE1"),
            album = text("TALB"),
            albumArtist = text("TPE2"),
            year = parseYear(text("TDRC", "TYER", "TDOR")),
            trackNumber = track,
            trackTotal = total,
            genre = decodeGenre(text("TCON"))
        )
    }

    private fun parseId3(bytes: ByteArray, format: TagFormat): ParsedTags {
        val tag = readId3(bytes)
        return ParsedTags(format, tagsFromFrames(tag.frames), tag.totalSize)
    }

    private fun writeId3(bytes: ByteArray, parsed: ParsedTags, newTags: AudioTags): ByteArray {
        val old = parsed.tags
        val major: Int
        val oldFrames: List<Id3Frame>
        val oldTotalSize: Int
        val audio: ByteArray
        if (parsed.format == TagFormat.MP3_UNTAGGED) {
            major = 3
            oldFrames = emptyList()
            oldTotalSize = 0
            audio = bytes
        } else {
            val tag = readId3(bytes)
            major = tag.major
            oldFrames = tag.frames
            oldTotalSize = tag.totalSize
            audio = bytes.copyOfRange(tag.totalSize, bytes.size)
        }

        // Field -> frame ids it owns. A field is only rewritten when its
        // value changed, so multi-value/oddly-encoded originals survive
        // untouched edits of other fields.
        data class Field(val ids: List<String>, val changed: Boolean, val value: String)
        val yearFrame = if (major == 4) "TDRC" else "TYER"
        val fields = listOf(
            Field(listOf("TIT2"), newTags.title != old.title, newTags.title),
            Field(listOf("TPE1"), newTags.artist != old.artist, newTags.artist),
            Field(listOf("TALB"), newTags.album != old.album, newTags.album),
            Field(listOf("TPE2"), newTags.albumArtist != old.albumArtist, newTags.albumArtist),
            Field(
                listOf("TYER", "TDRC"),
                newTags.year != old.year,
                if (newTags.year > 0) newTags.year.toString() else ""
            ),
            Field(
                listOf("TRCK"),
                newTags.trackNumber != old.trackNumber ||
                    newTags.trackTotal != old.trackTotal,
                formatTrack(newTags)
            ),
            Field(listOf("TCON"), newTags.genre != old.genre, newTags.genre)
        )
        val replacedIds = fields.filter { it.changed }
            .flatMap { it.ids }.toSet()
        val frames = ArrayList<Id3Frame>()
        // Preserved frames first, in original order (APIC, TXXX/ReplayGain,
        // unknown frames, unchanged text frames — byte-for-byte).
        for (frame in oldFrames) {
            if (frame.id !in replacedIds) frames += frame
        }
        for (field in fields) {
            if (!field.changed || field.value.isBlank()) continue
            val id = when {
                field.ids.contains("TYER") -> yearFrame
                else -> field.ids.first()
            }
            frames += Id3Frame(id, 0, encodeTextFrame(major, field.value.trim()))
        }

        val body = ByteArrayOutputStream()
        for (frame in frames) {
            body.write(frame.id.toByteArray(Charsets.US_ASCII))
            body.write(
                if (major == 4) synchsafeBytes(frame.payload.size)
                else beIntBytes(frame.payload.size)
            )
            body.write((frame.flags shr 8) and 0xFF)
            body.write(frame.flags and 0xFF)
            body.write(frame.payload)
        }
        val bodyBytes = body.toByteArray()
        // Reuse the original tag size when the frames fit, so the audio
        // offset does not move; otherwise grow with fresh padding.
        val oldBodySize = if (oldTotalSize > 0) {
            oldTotalSize - 10 - if (major == 4 && hasFooter(bytes)) 10 else 0
        } else 0
        val newBodySize = if (bodyBytes.size <= oldBodySize) oldBodySize
            else bodyBytes.size + 1024
        val out = ByteArrayOutputStream(10 + newBodySize + audio.size)
        out.write("ID3".toByteArray(Charsets.US_ASCII))
        out.write(major); out.write(0); out.write(0) // revision, flags
        out.write(synchsafeBytes(newBodySize))
        out.write(bodyBytes)
        repeat(newBodySize - bodyBytes.size) { out.write(0) }
        out.write(audio)
        return out.toByteArray()
    }

    private fun hasFooter(bytes: ByteArray): Boolean =
        bytes.size >= 6 && (bytes[5].toInt() and 0x10) != 0

    // -------------------------------------------------------------------
    // FLAC
    // -------------------------------------------------------------------

    private class FlacBlock(val type: Int, val data: ByteArray)

    private class FlacFile(
        val blocks: List<FlacBlock>,
        /** Offset of the first audio frame. */
        val audioStart: Int
    )

    private fun readFlac(bytes: ByteArray): FlacFile {
        if (bytes.size < 8 || String(bytes, 0, 4, Charsets.US_ASCII) != "fLaC") {
            throw TagException("Not a FLAC file (missing fLaC marker).")
        }
        val blocks = ArrayList<FlacBlock>()
        var pos = 4
        while (true) {
            if (pos + 4 > bytes.size) {
                throw TagException("Truncated FLAC metadata blocks.")
            }
            val header = bytes[pos].toInt() and 0xFF
            val isLast = header and 0x80 != 0
            val type = header and 0x7F
            if (type == 127) throw TagException("Invalid FLAC metadata block type.")
            val length = ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                (bytes[pos + 3].toInt() and 0xFF)
            if (pos + 4 + length > bytes.size) {
                throw TagException(
                    "FLAC metadata block $type extends past the available bytes."
                )
            }
            blocks += FlacBlock(type, bytes.copyOfRange(pos + 4, pos + 4 + length))
            pos += 4 + length
            if (isLast) break
            if (blocks.size > 64) throw TagException("Too many FLAC metadata blocks.")
        }
        if (blocks.isEmpty() || blocks.first().type != 0) {
            throw TagException("FLAC file has no STREAMINFO block.")
        }
        if (blocks.count { it.type == 4 } > 1) {
            throw TagException("FLAC file has multiple Vorbis comment blocks.")
        }
        return FlacFile(blocks, pos)
    }

    private class VorbisComment(
        val vendor: String,
        /** Raw "KEY=value" entries, order preserved. */
        val entries: List<String>
    ) {
        fun first(vararg keys: String): String {
            for (key in keys) {
                for (entry in entries) {
                    val eq = entry.indexOf('=')
                    if (eq > 0 && entry.substring(0, eq).trim()
                            .equals(key, ignoreCase = true)
                    ) {
                        val value = entry.substring(eq + 1).trim()
                        if (value.isNotEmpty()) return value
                    }
                }
            }
            return ""
        }
    }

    private fun parseVorbisComment(data: ByteArray): VorbisComment {
        var pos = 0
        fun leInt(): Int {
            if (pos + 4 > data.size) throw TagException("Truncated Vorbis comment.")
            val value = (data[pos].toInt() and 0xFF) or
                ((data[pos + 1].toInt() and 0xFF) shl 8) or
                ((data[pos + 2].toInt() and 0xFF) shl 16) or
                ((data[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4
            if (value < 0) throw TagException("Corrupt Vorbis comment length.")
            return value
        }
        val vendorLength = leInt()
        if (pos + vendorLength > data.size) {
            throw TagException("Truncated Vorbis vendor string.")
        }
        val vendor = String(data, pos, vendorLength, Charsets.UTF_8)
        pos += vendorLength
        val count = leInt()
        if (count > 10_000) throw TagException("Unreasonable Vorbis comment count.")
        val entries = ArrayList<String>(count)
        repeat(count) {
            val length = leInt()
            if (pos + length > data.size) {
                throw TagException("Truncated Vorbis comment entry.")
            }
            entries += String(data, pos, length, Charsets.UTF_8)
            pos += length
        }
        return VorbisComment(vendor, entries)
    }

    private fun buildVorbisComment(vendor: String, entries: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        fun leInt(value: Int) {
            out.write(value and 0xFF)
            out.write((value shr 8) and 0xFF)
            out.write((value shr 16) and 0xFF)
            out.write((value shr 24) and 0xFF)
        }
        val vendorBytes = vendor.toByteArray(Charsets.UTF_8)
        leInt(vendorBytes.size); out.write(vendorBytes)
        leInt(entries.size)
        for (entry in entries) {
            val entryBytes = entry.toByteArray(Charsets.UTF_8)
            leInt(entryBytes.size); out.write(entryBytes)
        }
        return out.toByteArray()
    }

    private fun tagsFromComment(comment: VorbisComment?): AudioTags {
        if (comment == null) return AudioTags()
        val (track, totalInTrack) = parseTrack(comment.first("TRACKNUMBER"))
        val total = totalInTrack.takeIf { it > 0 }
            ?: comment.first("TRACKTOTAL", "TOTALTRACKS").toIntOrNull() ?: 0
        return AudioTags(
            title = comment.first("TITLE"),
            artist = comment.first("ARTIST"),
            album = comment.first("ALBUM"),
            albumArtist = comment.first("ALBUMARTIST", "ALBUM ARTIST"),
            year = parseYear(comment.first("DATE", "YEAR")),
            trackNumber = track,
            trackTotal = total.coerceAtLeast(0),
            genre = comment.first("GENRE")
        )
    }

    private fun parseFlac(bytes: ByteArray): ParsedTags {
        val flac = readFlac(bytes)
        val commentBlock = flac.blocks.firstOrNull { it.type == 4 }
        val comment = commentBlock?.let { parseVorbisComment(it.data) }
        return ParsedTags(TagFormat.FLAC, tagsFromComment(comment), flac.audioStart)
    }

    private fun writeFlac(bytes: ByteArray, parsed: ParsedTags, newTags: AudioTags): ByteArray {
        val flac = readFlac(bytes)
        val old = parsed.tags
        val commentBlock = flac.blocks.firstOrNull { it.type == 4 }
        val oldComment = commentBlock?.let { parseVorbisComment(it.data) }
        val vendor = oldComment?.vendor ?: "ICE"
        val entries = (oldComment?.entries ?: emptyList()).toMutableList()

        // Replace only changed keys; unknown entries (ReplayGain etc.)
        // and unchanged duplicates stay exactly as they were.
        fun setKey(keys: List<String>, canonical: String, value: String, changed: Boolean) {
            if (!changed) return
            entries.removeAll { entry ->
                val eq = entry.indexOf('=')
                eq > 0 && keys.any {
                    entry.substring(0, eq).trim().equals(it, ignoreCase = true)
                }
            }
            if (value.isNotBlank()) entries += "$canonical=${value.trim()}"
        }
        setKey(listOf("TITLE"), "TITLE", newTags.title, newTags.title != old.title)
        setKey(listOf("ARTIST"), "ARTIST", newTags.artist, newTags.artist != old.artist)
        setKey(listOf("ALBUM"), "ALBUM", newTags.album, newTags.album != old.album)
        setKey(
            listOf("ALBUMARTIST", "ALBUM ARTIST"), "ALBUMARTIST",
            newTags.albumArtist, newTags.albumArtist != old.albumArtist
        )
        setKey(
            listOf("DATE", "YEAR"), "DATE",
            if (newTags.year > 0) newTags.year.toString() else "",
            newTags.year != old.year
        )
        val trackChanged = newTags.trackNumber != old.trackNumber ||
            newTags.trackTotal != old.trackTotal
        if (trackChanged) {
            setKey(
                listOf("TRACKNUMBER"), "TRACKNUMBER",
                if (newTags.trackNumber > 0) newTags.trackNumber.toString() else "",
                changed = true
            )
            setKey(
                listOf("TRACKTOTAL", "TOTALTRACKS"), "TRACKTOTAL",
                if (newTags.trackNumber > 0 && newTags.trackTotal > 0) {
                    newTags.trackTotal.toString()
                } else "",
                changed = true
            )
        }
        setKey(listOf("GENRE"), "GENRE", newTags.genre, newTags.genre != old.genre)

        val newCommentData = buildVorbisComment(vendor, entries)
        val newBlocks = ArrayList<FlacBlock>()
        var commentPlaced = false
        for (block in flac.blocks) {
            when {
                block.type == 4 -> {
                    newBlocks += FlacBlock(4, newCommentData)
                    commentPlaced = true
                }
                else -> newBlocks += block
            }
        }
        if (!commentPlaced) {
            // Insert right after STREAMINFO.
            newBlocks.add(1, FlacBlock(4, newCommentData))
        }
        val audio = bytes.copyOfRange(flac.audioStart, bytes.size)
        val out = ByteArrayOutputStream(bytes.size + newCommentData.size)
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        newBlocks.forEachIndexed { index, block ->
            val isLast = index == newBlocks.lastIndex
            out.write((if (isLast) 0x80 else 0) or block.type)
            out.write((block.data.size shr 16) and 0xFF)
            out.write((block.data.size shr 8) and 0xFF)
            out.write(block.data.size and 0xFF)
            out.write(block.data)
        }
        out.write(audio)
        return out.toByteArray()
    }
}
