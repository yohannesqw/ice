package com.pro.ice

import android.app.RecoverableSecurityException
import androidx.annotation.RequiresApi
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * Android side of the tag editor (v2.13 feature 14): bounded reads,
 * permanent backup of the original tags, temp-copy verification, and
 * write-back through the content resolver with the platform consent
 * flow. A failure at any step before the final write leaves the
 * original file untouched; a failed final write attempts to restore
 * the original bytes from the temp copy and says so honestly.
 */
object TagEditorEngine {

    sealed interface WriteResult {
        data class Success(val updatedSong: Song, val message: String) : WriteResult
        /** Android needs the user's approval to modify this file. The UI
         *  launches [intentSender] and calls [writeTags] again on OK. */
        data class NeedsConsent(
            val intentSender: IntentSender,
            val message: String
        ) : WriteResult
        data class Failed(val message: String) : WriteResult
    }

    data class LoadedTags(
        val format: TagFormat,
        val tags: AudioTags,
        val error: String? = null
    )

    /** Read just the tag/metadata header to populate the editor. */
    suspend fun loadTags(context: Context, song: Song): LoadedTags =
        withContext(Dispatchers.IO) {
            try {
                val head = readBounded(
                    context, song.uri, TagEditorCore.MAX_HEADER_BYTES.toLong()
                )
                val parsed = try {
                    TagEditorCore.parse(head.bytes, song.mimeType, song.path)
                } catch (e: TagException) {
                    // A tag larger than the header cap parses as truncated;
                    // say that plainly instead of showing wrong fields.
                    if (head.truncated) {
                        return@withContext LoadedTags(
                            TagEditorCore.detectFormat(head.bytes, song.mimeType, song.path),
                            AudioTags(),
                            error = "This file's tag is larger than " +
                                "${TagEditorCore.MAX_HEADER_BYTES / (1024 * 1024)} MB, " +
                                "so ICE will not edit it."
                        )
                    }
                    throw e
                }
                LoadedTags(parsed.format, parsed.tags)
            } catch (e: TagException) {
                LoadedTags(
                    TagFormat.UNKNOWN, AudioTags(),
                    error = "Tags could not be read: ${e.message} " +
                        "The file will not be modified."
                )
            } catch (e: Exception) {
                LoadedTags(
                    TagFormat.UNKNOWN, AudioTags(),
                    error = "The file could not be opened: " +
                        "${e.message ?: "unknown error"}"
                )
            }
        }

    private class BoundedRead(val bytes: ByteArray, val truncated: Boolean)

    private fun readBounded(context: Context, uri: Uri, cap: Long): BoundedRead {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Could not open the file.")
        return input.use { readBounded(it, cap) }
    }

    private fun readBounded(input: InputStream, cap: Long): BoundedRead {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > cap) {
                // Keep only up to the cap; caller decides if that is fatal.
                val keep = (cap - (total - read)).toInt().coerceAtLeast(0)
                if (keep > 0) out.write(buffer, 0, keep)
                return BoundedRead(out.toByteArray(), truncated = true)
            }
            out.write(buffer, 0, read)
        }
        return BoundedRead(out.toByteArray(), truncated = false)
    }

    /**
     * Write [newTags] into [song]'s file. [consentGranted] is true when
     * retrying after the user approved a [WriteResult.NeedsConsent]
     * request, so a second refusal is reported instead of looping.
     */
    suspend fun writeTags(
        context: Context,
        song: Song,
        newTags: AudioTags,
        consentGranted: Boolean = false
    ): WriteResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        try {
            if (song.sizeBytes > TagEditorCore.MAX_FILE_BYTES) {
                return@withContext WriteResult.Failed(
                    "This file is larger than " +
                        "${TagEditorCore.MAX_FILE_BYTES / (1024 * 1024)} MB, " +
                        "so ICE will not rewrite it in memory. " +
                        "The file was not modified."
                )
            }
            val read = readBounded(appContext, song.uri, TagEditorCore.MAX_FILE_BYTES)
            if (read.truncated) {
                return@withContext WriteResult.Failed(
                    "This file is larger than " +
                        "${TagEditorCore.MAX_FILE_BYTES / (1024 * 1024)} MB. " +
                        "The file was not modified."
                )
            }
            val original = read.bytes
            val parsed = TagEditorCore.parse(original, song.mimeType, song.path)
            if (!parsed.format.writable) {
                return@withContext WriteResult.Failed(
                    TagEditorCore.readOnlyMessage(parsed.format)
                )
            }
            val cleaned = newTags.copy(
                title = newTags.title.trim(),
                artist = newTags.artist.trim(),
                album = newTags.album.trim(),
                albumArtist = newTags.albumArtist.trim(),
                genre = newTags.genre.trim(),
                year = newTags.year.coerceIn(0, 9999),
                trackNumber = newTags.trackNumber.coerceAtLeast(0),
                trackTotal = newTags.trackTotal.coerceAtLeast(0)
            )
            if (cleaned == parsed.tags) {
                return@withContext WriteResult.Success(
                    song, "No tag changes to write."
                )
            }
            // 1. Original tags into the permanent manifest BEFORE writing.
            val backupJson = org.json.JSONObject()
                .put("backedUpAt", System.currentTimeMillis())
                .put("format", parsed.format.name)
                .put("tags", org.json.JSONObject(parsed.tags.toJson()))
                .toString()
            val backedUp = PermanentMusicMetadataManager.backupOriginalTags(
                appContext, song, backupJson
            )
            if (!backedUp) {
                return@withContext WriteResult.Failed(
                    "ICE could not back up the original tags to permanent " +
                        "storage, so the file was not modified. Check the " +
                        "preservation storage in Settings."
                )
            }
            // 2. Build + verify the new image in memory.
            val rewritten = TagEditorCore.writeTags(original, cleaned)
            TagEditorCore.verify(original, rewritten, cleaned)?.let { problem ->
                return@withContext WriteResult.Failed(
                    "$problem The file was not modified."
                )
            }
            // 3. Temp copies: new image verified on disk, original kept
            //    for restore if the final write fails midway.
            val tempDir = File(appContext.cacheDir, "tag-editor").apply { mkdirs() }
            val tempNew = File(tempDir, "new-${song.id}.bin")
            val tempOriginal = File(tempDir, "original-${song.id}.bin")
            try {
                tempOriginal.writeBytes(original)
                tempNew.writeBytes(rewritten)
                val tempCheck = tempNew.readBytes()
                if (!tempCheck.contentEquals(rewritten)) {
                    return@withContext WriteResult.Failed(
                        "Temp copy verification failed. The file was not modified."
                    )
                }
                // 4. Write back through the content resolver.
                try {
                    writeBack(appContext, song.uri, rewritten)
                } catch (e: SecurityException) {
                    // API 29: RecoverableSecurityException carries the
                    // consent intent. API 30+: createWriteRequest below.
                    if (!consentGranted && Build.VERSION.SDK_INT >= 29) {
                        recoverableSender(e)?.let { sender ->
                            return@withContext WriteResult.NeedsConsent(
                                sender,
                                "Android needs your approval to modify this file."
                            )
                        }
                    }
                    if (!consentGranted && Build.VERSION.SDK_INT >= 30) {
                        val request = MediaStore.createWriteRequest(
                            appContext.contentResolver, listOf(song.uri)
                        )
                        return@withContext WriteResult.NeedsConsent(
                            request.intentSender,
                            "Android needs your approval to modify this file."
                        )
                    }
                    return@withContext WriteResult.Failed(
                        "Android denied permission to modify this file. " +
                            "It was not modified."
                    )
                } catch (e: Exception) {
                    // The write may have truncated the file; restore.
                    val restored = try {
                        writeBack(appContext, song.uri, tempOriginal.readBytes())
                        true
                    } catch (_: Exception) {
                        false
                    }
                    return@withContext WriteResult.Failed(
                        if (restored) {
                            "Writing failed (${e.message ?: "unknown error"}); " +
                                "the original file was restored unchanged."
                        } else {
                            "Writing failed (${e.message ?: "unknown error"}) " +
                                "and ICE could not restore the original. " +
                                "The original tags are backed up in ICE " +
                                "permanent storage."
                        }
                    )
                }
                // 5. Read back and verify what actually landed.
                val landed = readBounded(
                    appContext, song.uri, TagEditorCore.MAX_FILE_BYTES
                )
                val landedProblem = if (landed.truncated) {
                    "the file grew beyond the size cap"
                } else {
                    TagEditorCore.verify(original, landed.bytes, cleaned)
                }
                if (landedProblem != null) {
                    val restored = try {
                        writeBack(appContext, song.uri, tempOriginal.readBytes())
                        true
                    } catch (_: Exception) {
                        false
                    }
                    return@withContext WriteResult.Failed(
                        "Verification after writing failed ($landedProblem); " +
                            if (restored) {
                                "the original file was restored unchanged."
                            } else {
                                "ICE could not restore the original. The " +
                                    "original tags are backed up in ICE " +
                                    "permanent storage."
                            }
                    )
                }
            } finally {
                tempNew.delete()
                tempOriginal.delete()
            }
            // 6. Library + manifest follow the file.
            updateMediaStore(appContext, song, cleaned)
            PermanentMusicMetadataManager.recordTagWrite(
                appContext, song, cleaned, rewritten.size.toLong()
            )
            val updated = song.copy(
                title = cleaned.title.ifBlank { song.title },
                artist = cleaned.artist.ifBlank { song.artist },
                album = cleaned.album.ifBlank { song.album },
                year = cleaned.year,
                track = cleaned.trackNumber,
                genre = cleaned.genre,
                sizeBytes = rewritten.size.toLong()
            )
            WriteResult.Success(
                updated,
                "Tags written to the file (${parsed.format.label}). " +
                    "Original tags backed up in permanent storage."
            )
        } catch (e: TagException) {
            WriteResult.Failed("${e.message} The file was not modified.")
        } catch (e: Exception) {
            WriteResult.Failed(
                "Tag writing failed: ${e.message ?: "unknown error"}. " +
                    "The file was not modified."
            )
        }
    }

    @RequiresApi(29)
    private fun recoverableSender(e: SecurityException): IntentSender? =
        (e as? RecoverableSecurityException)
            ?.userAction?.actionIntent?.intentSender

    private fun writeBack(context: Context, uri: Uri, bytes: ByteArray) {
        val output = context.contentResolver.openOutputStream(uri, "wt")
            ?: throw IOException("Could not open the file for writing.")
        output.use {
            it.write(bytes)
            it.flush()
        }
    }

    /** Best-effort MediaStore sync so other apps see the new tags too. */
    private fun updateMediaStore(context: Context, song: Song, tags: AudioTags) {
        try {
            val values = ContentValues().apply {
                if (tags.title.isNotBlank()) {
                    put(MediaStore.Audio.Media.TITLE, tags.title)
                }
                if (tags.artist.isNotBlank()) {
                    put(MediaStore.Audio.Media.ARTIST, tags.artist)
                }
                if (tags.album.isNotBlank()) {
                    put(MediaStore.Audio.Media.ALBUM, tags.album)
                }
                if (Build.VERSION.SDK_INT >= 30 && tags.albumArtist.isNotBlank()) {
                    put(MediaStore.Audio.Media.ALBUM_ARTIST, tags.albumArtist)
                }
                if (tags.year > 0) put(MediaStore.Audio.Media.YEAR, tags.year)
                if (tags.trackNumber > 0) {
                    put(MediaStore.Audio.Media.TRACK, tags.trackNumber)
                }
                if (tags.genre.isNotBlank()) {
                    put(MediaStore.Audio.Media.GENRE, tags.genre)
                }
            }
            if (values.size() > 0) {
                context.contentResolver.update(song.uri, values, null, null)
            }
        } catch (_: Exception) {
            // The file itself is written; MediaStore will rescan it.
        }
    }
}
