package com.pro.ice

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * PermanentMusicMetadataManager (v2.12).
 *
 * Root cause this fixes: before v2.12, manual/downloaded/global artwork
 * lived in private filesDir/artwork and lyrics lived only in the Room
 * database. Both are deleted on uninstall (including the one-time v2.11
 * signature-mismatch uninstall), so covers and lyrics vanished even though
 * the music itself survived in shared storage.
 *
 * Permanent locations (survive uninstall/reinstall, cache clear and Room
 * recreation; deleted only if the user deletes them):
 *  - Default, no new permission on Android 10+: ALL permanent files,
 *    including artwork and artist portraits, in Download/ICE/Metadata
 *    via MediaStore.Downloads (v2.14.1). Images are deliberately NOT in
 *    MediaStore.Images/Pictures, so downloaded covers and artist photos
 *    never appear in the phone Gallery; .nomedia markers are written too.
 *    Android 8-9 use the same public folder through the legacy
 *    external-storage permission (maxSdk 28).
 *  - Optional user-picked SAF folder (recommended: Music/ICE) holding
 *    Metadata/{artwork,lyrics,backups,indexes} + manifest.json and
 *    Downloads/ sidecars. The SAF grant itself is lost on uninstall and is
 *    re-granted once after reinstall; the files remain.
 *
 * The manifest is the source of truth; Room metadata_index is a rebuildable
 * index. Private filesDir copies remain as a fast cache only.
 */
object PermanentPrefs {
    private fun prefs(context: Context) =
        context.getSharedPreferences("ice_preservation", Context.MODE_PRIVATE)

    fun mode(context: Context): String = prefs(context).getString("mode", "both") ?: "both"
    fun setMode(context: Context, v: String) = prefs(context).edit().putString("mode", v).apply()
    fun autoRetrieve(context: Context): Boolean = prefs(context).getBoolean("auto_retrieve", true)
    fun setAutoRetrieve(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean("auto_retrieve", v).apply()
    fun autoUpgrade(context: Context): Boolean = prefs(context).getBoolean("auto_upgrade", true)
    fun setAutoUpgrade(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean("auto_upgrade", v).apply()
    fun wifiOnly(context: Context): Boolean = prefs(context).getBoolean("wifi_only", false)
    fun setWifiOnly(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean("wifi_only", v).apply()
    fun qualityTarget(context: Context): Int = prefs(context).getInt("quality", 1000)
    fun setQualityTarget(context: Context, v: Int) =
        prefs(context).edit().putInt("quality", v).apply()
    fun autoBackup(context: Context): Boolean = prefs(context).getBoolean("auto_backup", true)
    fun setAutoBackup(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean("auto_backup", v).apply()
    fun safTreeUri(context: Context): String = prefs(context).getString("saf_tree", "") ?: ""
    fun setSafTreeUri(context: Context, v: String) =
        prefs(context).edit().putString("saf_tree", v).apply()
    fun migrated(context: Context): Boolean = prefs(context).getBoolean("migrated_v212", false)
    fun setMigrated(context: Context) =
        prefs(context).edit().putBoolean("migrated_v212", true).apply()
    fun lastRecoveryMessage(context: Context): String =
        prefs(context).getString("recovery_msg", "") ?: ""
    fun setLastRecoveryMessage(context: Context, v: String) =
        prefs(context).edit().putString("recovery_msg", v).apply()
    fun lastAutoBackupAt(context: Context): Long = prefs(context).getLong("auto_backup_at", 0L)
    fun setLastAutoBackupAt(context: Context, v: Long) =
        prefs(context).edit().putLong("auto_backup_at", v).apply()
    /** v2.13: library sections migrated into the manifest on this install. */
    fun libraryMigrated(context: Context): Boolean =
        prefs(context).getBoolean("migrated_v213", false)
    fun setLibraryMigrated(context: Context) =
        prefs(context).edit().putBoolean("migrated_v213", true).apply()
    /** v2.13: one-time automatic library restore already ran on this
     *  install, so later deletions are never resurrected by a relaunch. */
    fun libraryRestored(context: Context): Boolean =
        prefs(context).getBoolean("library_restored_v213", false)
    fun setLibraryRestored(context: Context) =
        prefs(context).edit().putBoolean("library_restored_v213", true).apply()
    /** v2.14.1: gallery-visible Pictures/ICE/Metadata images migrated. */
    fun galleryMigrated(context: Context): Boolean =
        prefs(context).getBoolean("gallery_migrated_v2141", false)
    fun setGalleryMigrated(context: Context) =
        prefs(context).edit().putBoolean("gallery_migrated_v2141", true).apply()
    fun galleryMigrationMessage(context: Context): String =
        prefs(context).getString("gallery_migration_msg", "") ?: ""
    fun setGalleryMigrationMessage(context: Context, v: String) =
        prefs(context).edit().putString("gallery_migration_msg", v).apply()
}

/** Logical permanent file: "manifest.json", "artwork/x.jpg", "lyrics/y.lrc",
 *  "backups/z.json", "indexes/review.json". */
private fun mimeFor(name: String): String = when (name.substringAfterLast('.').lowercase()) {
    "jpg", "jpeg" -> "image/jpeg"
    "png" -> "image/png"
    "webp" -> "image/webp"
    "json" -> "application/json"
    "zip" -> "application/zip"
    else -> "text/plain"
}

private fun extensionForBytes(bytes: ByteArray): String = when {
    bytes.size > 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() -> "png"
    bytes.size > 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
        String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> "webp"
    else -> "jpg"
}

object PermanentMusicMetadataManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val manifestMutex = Mutex()
    @Volatile private var cachedManifest: MetadataManifest? = null

    data class Status(
        val busy: Boolean = false,
        val message: String = "",
        val entries: Int = 0,
        val artworkFiles: Int = 0,
        val lyricsFiles: Int = 0,
        val storageBytes: Long = 0,
        val locationLabel: String = "",
        val favorites: Int = 0,
        val playlists: Int = 0,
        val listeningEvents: Int = 0,
        val recognition: Int = 0
    )

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status


    private fun appVersionName(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
    } catch (_: Exception) {
        ""
    }

    fun locationLabel(context: Context): String {
        val saf = PermanentPrefs.safTreeUri(context)
        return if (saf.isNotBlank()) {
            "Chosen folder (SAF): Metadata/artwork, Metadata/lyrics, manifest.json"
        } else if (Build.VERSION.SDK_INT >= 29) {
            "Download/ICE/Metadata incl. artwork (hidden from Gallery)"
        } else {
            "Download/ICE/Metadata incl. artwork (legacy, hidden from Gallery)"
        }
    }

    // ------------------------------------------------------------------
    // Low-level permanent file IO
    // ------------------------------------------------------------------

    private fun safRoot(context: Context): DocumentFile? {
        val raw = PermanentPrefs.safTreeUri(context)
        if (raw.isBlank()) return null
        return try {
            val root = DocumentFile.fromTreeUri(context, Uri.parse(raw)) ?: return null
            if (!root.canWrite()) null else root
        } catch (_: Exception) {
            null
        }
    }

    private fun safDir(context: Context, logicalDir: String, create: Boolean): DocumentFile? {
        val root = safRoot(context) ?: return null
        var current: DocumentFile = root
        // Structure under the picked folder (recommended Music/ICE):
        // Metadata/{artwork,lyrics,backups,indexes}, manifest at Metadata/.
        val parts = listOf("Metadata") +
            logicalDir.split('/').filter { it.isNotBlank() }
        for (part in parts) {
            val next: DocumentFile = current.findFile(part)
                ?: (if (create) current.createDirectory(part) else null)
                ?: return null
            current = next
        }
        return current
    }

    /** v2.14.1: every permanent file (images included) goes through
     *  MediaStore.Downloads so nothing ICE downloads is indexed as a
     *  gallery photo. [logicalPath] kept for call-site clarity. */
    @Suppress("UNUSED_PARAMETER")
    private fun mediaStoreCollection(logicalPath: String): Uri =
        MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL)

    /** Pre-v2.14.1 gallery-visible location, read/migrated/deleted only. */
    private fun legacyGalleryCollection(): Uri =
        MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)

    private fun isArtworkPath(logicalPath: String): Boolean =
        logicalPath.startsWith("artwork/")

    private fun relativePathFor(logicalPath: String): String =
        GalleryStorageCore.relativePathFor(logicalPath)

    private fun legacyFile(logicalPath: String): File {
        val name = logicalPath.substringAfterLast('/')
        return if (logicalPath.startsWith("artwork/")) {
            File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "ICE/Metadata/artwork/$name"
            )
        } else {
            val dir = logicalPath.substringBeforeLast('/', "")
            val base = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                if (dir.isBlank()) "ICE/Metadata" else "ICE/Metadata/$dir"
            )
            File(base, name)
        }
    }

    private fun findMediaStoreUri(context: Context, logicalPath: String): Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        val name = logicalPath.substringAfterLast('/')
        val collection = mediaStoreCollection(logicalPath)
        return try {
            context.contentResolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND " +
                    "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                arrayOf(name, relativePathFor(logicalPath) + "%"),
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    ContentUris.withAppendedId(collection, cursor.getLong(0))
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }


    /** Pre-v2.14.1 artwork lived in Pictures/ICE/Metadata/artwork and was
     *  indexed by the Gallery. These helpers only FIND those ICE-owned
     *  entries so they can be read (recovery), migrated and deleted. */
    private fun findLegacyGalleryUri(context: Context, logicalPath: String): Uri? {
        if (Build.VERSION.SDK_INT < 29 || !isArtworkPath(logicalPath)) return null
        val name = logicalPath.substringAfterLast('/')
        return try {
            context.contentResolver.query(
                legacyGalleryCollection(),
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND " +
                    "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                arrayOf(name, "Pictures/ICE/Metadata%"),
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    ContentUris.withAppendedId(legacyGalleryCollection(), cursor.getLong(0))
                } else null
            }
        } catch (_: Exception) { null }
    }

    private fun legacyGalleryEntries(context: Context): List<Pair<String, Uri>> {
        if (Build.VERSION.SDK_INT < 29) return emptyList()
        val out = ArrayList<Pair<String, Uri>>()
        try {
            context.contentResolver.query(
                legacyGalleryCollection(),
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME
                ),
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                arrayOf("Pictures/ICE/Metadata%"),
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val name = cursor.getString(1) ?: continue
                    out += name to ContentUris.withAppendedId(
                        legacyGalleryCollection(), cursor.getLong(0)
                    )
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    /** .nomedia markers so media scanners skip ICE metadata folders even
     *  on OEM galleries that scan Downloads. Best-effort, idempotent. */
    fun writeNoMediaMarkers(context: Context) {
        try { writePermanent(context, ".nomedia", ByteArray(0)) } catch (_: Exception) {}
        try { writePermanent(context, "artwork/.nomedia", ByteArray(0)) } catch (_: Exception) {}
        try { writePermanent(context, "artists/.nomedia", ByteArray(0)) } catch (_: Exception) {}
    }

    data class GalleryMigrationReport(
        val moved: Int, val alreadyHidden: Int, val failed: Int,
        val message: String
    )

    /**
     * v2.14.1: move every ICE-owned image out of the gallery-visible
     * Pictures/ICE/Metadata tree into Download/ICE/Metadata/artwork
     * (or the chosen SAF folder), verify byte-for-byte, then delete the
     * old MediaStore.Images entry. Only entries under Pictures/ICE/
     * Metadata are touched — user photos are never read or deleted.
     * Idempotent; safe to run on every launch until it reports clean.
     */
    suspend fun migrateGalleryImages(context: Context): GalleryMigrationReport =
        withContext(Dispatchers.IO) {
            var moved = 0
            var alreadyHidden = 0
            var failed = 0
            if (Build.VERSION.SDK_INT >= 29) {
                for ((name, uri) in legacyGalleryEntries(context)) {
                    try {
                        val bytes = context.contentResolver.openInputStream(uri)
                            ?.use { it.readBytes() }
                        if (bytes == null || bytes.isEmpty()) { failed++; continue }
                        val logical = "artwork/$name"
                        val existing = readPermanent(context, logical)
                        val stored = when {
                            existing != null &&
                                PermanentCore.sha256Hex(existing) ==
                                PermanentCore.sha256Hex(bytes) -> {
                                alreadyHidden++; true
                            }
                            else -> writePermanent(context, logical, bytes) &&
                                readPermanent(context, logical)?.let {
                                    PermanentCore.sha256Hex(it) ==
                                        PermanentCore.sha256Hex(bytes)
                                } == true
                        }
                        if (!stored) { failed++; continue }
                        // Copy verified hidden: remove the gallery entry.
                        val deleted = try {
                            context.contentResolver.delete(uri, null, null) > 0
                        } catch (_: Exception) { false }
                        if (deleted) moved++ else failed++
                    } catch (_: Exception) {
                        failed++
                    }
                }
            } else {
                // Android 8-9: plain files under Pictures/ICE/Metadata.
                try {
                    val oldDir = File(
                        Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_PICTURES
                        ),
                        "ICE/Metadata/artwork"
                    )
                    oldDir.listFiles()?.forEach { file ->
                        try {
                            val bytes = file.readBytes()
                            if (bytes.isNotEmpty() &&
                                writePermanent(context, "artwork/${file.name}", bytes) &&
                                readPermanent(context, "artwork/${file.name}")
                                    ?.contentEquals(bytes) == true &&
                                file.delete()
                            ) moved++ else failed++
                        } catch (_: Exception) { failed++ }
                    }
                } catch (_: Exception) {
                }
            }
            writeNoMediaMarkers(context)
            val message = when {
                moved > 0 -> "Moved $moved ICE image(s) out of your Gallery " +
                    "into Download/ICE/Metadata" +
                    if (failed > 0) " ($failed could not be moved yet)" else ""
                failed > 0 -> "$failed ICE image(s) still in the Gallery " +
                    "folder; ICE will retry on next launch"
                else -> "ICE artwork and artist photos are stored hidden " +
                    "from the Gallery (Download/ICE/Metadata)"
            }
            PermanentPrefs.setGalleryMigrationMessage(context, message)
            if (failed == 0) PermanentPrefs.setGalleryMigrated(context)
            GalleryMigrationReport(moved, alreadyHidden, failed, message)
        }

    /** Write (or atomically replace) a permanent file. Returns success. */
    fun writePermanent(context: Context, logicalPath: String, bytes: ByteArray): Boolean {
        val name = logicalPath.substringAfterLast('/')
        val dir = logicalPath.substringBeforeLast('/', "")
        // SAF folder wins when granted.
        safDir(context, dir, create = true)?.let { folder ->
            return try {
                val existing = folder.findFile(name)
                val target = existing ?: folder.createFile(mimeFor(name), name)
                    ?: return false
                context.contentResolver.openOutputStream(target.uri, "wt")?.use {
                    it.write(bytes)
                } ?: return false
                // Verify reload: size must match what we wrote.
                val readBack = context.contentResolver.openInputStream(target.uri)
                    ?.use { it.readBytes() }
                readBack != null && readBack.size == bytes.size
            } catch (_: Exception) {
                false
            }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            return try {
                val existing = findMediaStoreUri(context, logicalPath)
                val uri = existing ?: run {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                        put(MediaStore.MediaColumns.MIME_TYPE, mimeFor(name))
                        put(MediaStore.MediaColumns.RELATIVE_PATH, relativePathFor(logicalPath))
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    context.contentResolver.insert(mediaStoreCollection(logicalPath), values)
                } ?: return false
                context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) }
                    ?: return false
                if (existing == null) {
                    val done = ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }
                    context.contentResolver.update(uri, done, null, null)
                }
                val readBack = context.contentResolver.openInputStream(uri)
                    ?.use { it.readBytes() }
                readBack != null && readBack.size == bytes.size
            } catch (_: Exception) {
                false
            }
        }
        // Android 8-9 legacy public folders.
        return try {
            val file = legacyFile(logicalPath)
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, name + ".tmp")
            temp.writeBytes(bytes)
            if (!temp.renameTo(file)) {
                temp.copyTo(file, overwrite = true); temp.delete()
            }
            file.exists() && file.length() == bytes.size.toLong()
        } catch (_: Exception) {
            false
        }
    }

    fun readPermanent(context: Context, logicalPath: String): ByteArray? {
        val name = logicalPath.substringAfterLast('/')
        val dir = logicalPath.substringBeforeLast('/', "")
        safDir(context, dir, create = false)?.let { folder ->
            val file = folder.findFile(name) ?: return@let
            return try {
                context.contentResolver.openInputStream(file.uri)?.use { it.readBytes() }
            } catch (_: Exception) {
                null
            }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            val uri = findMediaStoreUri(context, logicalPath)
                ?: findLegacyGalleryUri(context, logicalPath) ?: return null
            return try {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            } catch (_: Exception) {
                null
            }
        }
        val file = legacyFile(logicalPath)
        return try {
            if (file.exists()) file.readBytes() else null
        } catch (_: Exception) {
            null
        }
    }

    fun listPermanent(context: Context, logicalDir: String): List<String> {
        safDir(context, logicalDir, create = false)?.let { folder ->
            return try {
                folder.listFiles().mapNotNull { it.name }
            } catch (_: Exception) {
                emptyList()
            }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            val probe = if (logicalDir.isBlank()) "manifest.json" else "$logicalDir/x"
            val collection = mediaStoreCollection(probe)
            val names = ArrayList<String>()
            try {
                context.contentResolver.query(
                    collection,
                    arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                    "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                    arrayOf(relativePathFor(probe) + "%"),
                    null
                )?.use { cursor ->
                    while (cursor.moveToNext()) cursor.getString(0)?.let { names += it }
                }
            } catch (_: Exception) {
            }
            if (logicalDir == "artwork") {
                for ((name, _) in legacyGalleryEntries(context)) {
                    if (name !in names) names += name
                }
            }
            return names
        }
        val dirFile = legacyFile(if (logicalDir.isBlank()) "x" else "$logicalDir/x").parentFile
        return dirFile?.listFiles()?.map { it.name } ?: emptyList()
    }

    fun deletePermanent(context: Context, logicalPath: String): Boolean {
        val name = logicalPath.substringAfterLast('/')
        val dir = logicalPath.substringBeforeLast('/', "")
        safDir(context, dir, create = false)?.let { folder ->
            return try {
                folder.findFile(name)?.delete() ?: false
            } catch (_: Exception) {
                false
            }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            var deleted = false
            findMediaStoreUri(context, logicalPath)?.let { uri ->
                deleted = try {
                    context.contentResolver.delete(uri, null, null) > 0
                } catch (_: Exception) { false } || deleted
            }
            findLegacyGalleryUri(context, logicalPath)?.let { uri ->
                deleted = try {
                    context.contentResolver.delete(uri, null, null) > 0
                } catch (_: Exception) { false } || deleted
            }
            return deleted
        }
        return try { legacyFile(logicalPath).delete() } catch (_: Exception) { false }
    }

    // ------------------------------------------------------------------
    // Manifest
    // ------------------------------------------------------------------

    suspend fun loadManifest(context: Context, forceReload: Boolean = false): MetadataManifest =
        withContext(Dispatchers.IO) {
            if (!forceReload) cachedManifest?.let { return@withContext it }
            val text = readPermanent(context, PermanentCore.MANIFEST_NAME)
                ?.toString(Charsets.UTF_8)
            val parsed = text?.let { PermanentCore.manifestFromJson(it) }
            val manifest = parsed ?: rebuildManifestFromFiles(context)
            cachedManifest = manifest
            manifest
        }

    /** Manifest missing/corrupt: rebuild entries from sidecar file names.
     *  Lyrics files carry their stable key; artwork is content-addressed,
     *  so associations without a manifest are recovered for lyrics and the
     *  artwork pool remains available for re-matching by hash. */
    private fun rebuildManifestFromFiles(context: Context): MetadataManifest {
        val entries = LinkedHashMap<String, ManifestEntry>()
        for (name in listPermanent(context, "lyrics")) {
            val translationMatch =
                Regex("lyr_([0-9a-f]{32})_tr_([a-z]{2})\\.json").matchEntire(name)
            if (translationMatch != null) {
                val key = translationMatch.groupValues[1]
                val lang = translationMatch.groupValues[2]
                val current = entries[key] ?: ManifestEntry(stableKey = key)
                entries[key] = current.copy(
                    translationFiles = current.translationFiles + (lang to name)
                )
                continue
            }
            val match = Regex("lyr_([0-9a-f]{32})(_edited)?\\.(lrc|txt)").matchEntire(name)
                ?: continue
            val key = match.groupValues[1]
            val edited = match.groupValues[2].isNotEmpty()
            val plain = match.groupValues[3] == "txt"
            val current = entries[key] ?: ManifestEntry(stableKey = key)
            entries[key] = when {
                edited -> current.copy(lyricsEditedFile = name, lyricsEdited = true)
                plain -> current.copy(lyricsPlainFile = name)
                else -> current.copy(lyricsSyncedFile = name)
            }
        }
        return MetadataManifest(
            appVersion = appVersionName(context),
            updatedAt = System.currentTimeMillis(),
            entries = entries.values.toList()
        )
    }

    private suspend fun saveManifestLocked(context: Context, manifest: MetadataManifest): Boolean {
        val stamped = manifest.copy(
            appVersion = appVersionName(context),
            updatedAt = System.currentTimeMillis()
        )
        val ok = writePermanent(
            context, PermanentCore.MANIFEST_NAME,
            PermanentCore.manifestToJson(stamped).toByteArray(Charsets.UTF_8)
        )
        if (ok) cachedManifest = stamped
        return ok
    }

    /** Read-modify-write the manifest under a mutex; also refreshes the
     *  Room index rows for changed entries. */
    suspend fun updateManifest(
        context: Context,
        transform: (MetadataManifest) -> MetadataManifest
    ): MetadataManifest = manifestMutex.withLock {
        val current = loadManifest(context)
        val updated = transform(current)
        saveManifestLocked(context.applicationContext, updated)
        syncIndex(context.applicationContext, updated)
        refreshStatus(context.applicationContext, updated)
        updated
    }

    fun entryFor(manifest: MetadataManifest, song: Song): ManifestEntry? =
        PermanentCore.matchEntry(
            PermanentCore.TrackFingerprint(
                song.id, song.title, song.artist, song.album, song.durationMs, song.sizeBytes
            ),
            manifest.entries
        ).first

    private fun baseEntry(song: Song, existing: ManifestEntry?): ManifestEntry {
        val key = existing?.stableKey ?: PermanentCore.stableKey(
            song.title, song.artist, song.album, song.durationMs
        )
        return (existing ?: ManifestEntry(stableKey = key)).copy(
            title = song.title, artist = song.artist, album = song.album,
            year = if (song.year > 0) song.year else existing?.year ?: 0,
            durationMs = song.durationMs, sizeBytes = song.sizeBytes,
            mediaStoreId = song.id, updatedAt = System.currentTimeMillis()
        )
    }

    private suspend fun upsertEntry(context: Context, entry: ManifestEntry) {
        updateManifest(context) { manifest ->
            val existing = manifest.entries.firstOrNull { it.stableKey == entry.stableKey }
            val merged = if (existing == null) entry
                else PermanentCore.mergeEntries(existing, entry)
            manifest.copy(
                entries = manifest.entries.filter { it.stableKey != entry.stableKey } + merged
            )
        }
    }

    // ------------------------------------------------------------------
    // Artwork / lyrics preservation entry points (called from existing code)
    // ------------------------------------------------------------------

    /** Preserve artwork bytes for a song. Manual art is never downgraded. */
    suspend fun preserveArtwork(
        context: Context,
        song: Song,
        bytes: ByteArray,
        source: String,
        manual: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        if (bytes.isEmpty()) return@withContext false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext false
        val hash = PermanentCore.sha256Hex(bytes)
        val fileName = PermanentCore.artworkFileName(hash, extensionForBytes(bytes))
        val manifest = loadManifest(context)
        val existing = entryFor(manifest, song)
        if (existing != null && existing.artworkManual && !manual &&
            existing.artworkFile.isNotBlank()
        ) {
            return@withContext false // manual artwork is protected
        }
        // Content-addressed: identical cover already stored = no rewrite.
        val already = existing?.artworkHash == hash &&
            readPermanent(context, "artwork/$fileName") != null
        if (!already && !writePermanent(context, "artwork/$fileName", bytes)) {
            return@withContext false
        }
        // Verify the stored copy decodes again.
        val stored = readPermanent(context, "artwork/$fileName") ?: return@withContext false
        val verify = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(stored, 0, stored.size, verify)
        if (verify.outWidth <= 0) return@withContext false
        upsertEntry(
            context,
            baseEntry(song, existing).copy(
                artworkFile = fileName, artworkHash = hash, artworkSource = source,
                artworkWidth = bounds.outWidth, artworkHeight = bounds.outHeight,
                artworkManual = manual || (existing?.artworkManual ?: false),
                artworkVersion = (existing?.artworkVersion ?: 0) + 1,
                lastVerifiedAt = System.currentTimeMillis()
            )
        )
        true
    }

    fun preserveArtworkAsync(context: Context, song: Song, bytes: ByteArray, source: String, manual: Boolean) {
        val app = context.applicationContext
        scope.launch { preserveArtwork(app, song, bytes, source, manual) }
    }

    suspend fun removeManualArtwork(context: Context, song: Song) {
        val manifest = loadManifest(context)
        val existing = entryFor(manifest, song) ?: return
        if (!existing.artworkManual) return
        updateManifest(context) { m ->
            m.copy(entries = m.entries.map {
                if (it.stableKey == existing.stableKey) {
                    it.copy(
                        artworkFile = "", artworkHash = "", artworkSource = "",
                        artworkWidth = 0, artworkHeight = 0, artworkManual = false,
                        updatedAt = System.currentTimeMillis()
                    )
                } else it
            })
        }
    }

    /** Preserve lyrics. Edited lyrics are stored separately and always win;
     *  provider lyrics never overwrite an existing user edit. */
    suspend fun preserveLyrics(
        context: Context,
        songId: Long,
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
        entity: LyricsEntity
    ): Boolean = withContext(Dispatchers.IO) {
        if (entity.text.isBlank() && entity.format != "instrumental") return@withContext false
        val manifest = loadManifest(context)
        val fingerprint = PermanentCore.TrackFingerprint(
            songId, title, artist, album, durationMs
        )
        val existing = PermanentCore.matchEntry(fingerprint, manifest.entries).first
        val key = existing?.stableKey ?: PermanentCore.stableKey(title, artist, album, durationMs)
        val edited = entity.format == "manual" || entity.source == "manual"
        if (!edited && existing != null &&
            !PermanentCore.mayStoreProviderLyrics(existing.lyricsEdited)
        ) {
            // Still record the offset/metadata, but keep the edited text.
            upsertEntry(
                context,
                (existing).copy(
                    lyricsOffsetMs = entity.offsetMs,
                    updatedAt = System.currentTimeMillis()
                )
            )
            return@withContext true
        }
        val kind = when {
            edited -> "edited"
            entity.synced -> "synced"
            else -> "plain"
        }
        val fileName = PermanentCore.lyricsFileName(key, kind)
        if (!writePermanent(context, "lyrics/$fileName", entity.text.toByteArray(Charsets.UTF_8))) {
            return@withContext false
        }
        val base = (existing ?: ManifestEntry(stableKey = key)).copy(
            title = title.ifBlank { existing?.title.orEmpty() },
            artist = artist.ifBlank { existing?.artist.orEmpty() },
            album = album.ifBlank { existing?.album.orEmpty() },
            durationMs = if (durationMs > 0) durationMs else existing?.durationMs ?: 0,
            mediaStoreId = if (songId > 0) songId else existing?.mediaStoreId ?: 0,
            updatedAt = System.currentTimeMillis()
        )
        upsertEntry(
            context,
            when (kind) {
                "edited" -> base.copy(
                    lyricsEditedFile = fileName, lyricsEdited = true,
                    lyricsSource = "manual", lyricsOffsetMs = entity.offsetMs
                )
                "synced" -> base.copy(
                    lyricsSyncedFile = fileName, lyricsSource = entity.source,
                    lyricsOffsetMs = entity.offsetMs,
                    lyricsRetrievedAt = entity.retrievedAt
                )
                else -> base.copy(
                    lyricsPlainFile = fileName, lyricsSource = entity.source,
                    lyricsOffsetMs = entity.offsetMs,
                    lyricsRetrievedAt = entity.retrievedAt
                )
            }
        )
        true
    }

    fun preserveLyricsAsync(
        context: Context, songId: Long, title: String, artist: String,
        album: String, durationMs: Long, entity: LyricsEntity
    ) {
        val app = context.applicationContext
        scope.launch { preserveLyrics(app, songId, title, artist, album, durationMs, entity) }
    }

    /** Lyrics recovered from permanent storage for a song, if any. */
    suspend fun recoveredLyrics(
        context: Context,
        songId: Long,
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
        preferSynced: Boolean
    ): LyricsEntity? = withContext(Dispatchers.IO) {
        val manifest = loadManifest(context)
        val entry = PermanentCore.matchEntry(
            PermanentCore.TrackFingerprint(songId, title, artist, album, durationMs),
            manifest.entries
        ).first ?: return@withContext null
        val kind = PermanentCore.chooseLyrics(
            hasEdited = entry.lyricsEditedFile.isNotBlank(),
            hasSynced = entry.lyricsSyncedFile.isNotBlank(),
            hasPlain = entry.lyricsPlainFile.isNotBlank(),
            preferSynced = preferSynced
        )
        val file = when (kind) {
            PermanentCore.LyricsKind.EDITED -> entry.lyricsEditedFile
            PermanentCore.LyricsKind.SYNCED -> entry.lyricsSyncedFile
            PermanentCore.LyricsKind.PLAIN -> entry.lyricsPlainFile
            PermanentCore.LyricsKind.NONE -> return@withContext null
        }
        val text = readPermanent(context, "lyrics/$file")?.toString(Charsets.UTF_8)
            ?: return@withContext null
        if (text.isBlank()) return@withContext null
        LyricsEntity(
            songId = songId, text = text, title = title, artist = artist,
            format = when (kind) {
                PermanentCore.LyricsKind.EDITED -> "manual"
                PermanentCore.LyricsKind.SYNCED -> "synced"
                else -> "plain"
            },
            synced = kind == PermanentCore.LyricsKind.SYNCED ||
                parseLyrics(text).isSynced(),
            source = if (kind == PermanentCore.LyricsKind.EDITED) "manual"
                else entry.lyricsSource.ifBlank { "permanent" },
            retrievedAt = entry.lyricsRetrievedAt,
            offsetMs = entry.lyricsOffsetMs
        )
    }

    // ------------------------------------------------------------------
    // v2.13 lyrics translations + tag-editor backups
    // ------------------------------------------------------------------

    private fun entryForSong(
        manifest: MetadataManifest,
        song: Song
    ): ManifestEntry {
        val existing = entryFor(manifest, song)
        return baseEntry(song, existing).copy(
            genre = song.genre.ifBlank { existing?.genre.orEmpty() },
            trackNumber = if (song.track > 0) {
                song.track
            } else existing?.trackNumber ?: 0
        )
    }

    /** Replace one entry exactly (no merge): tag writes may clear fields,
     *  and merge's never-downgrade rules would resurrect cleared values. */
    private suspend fun replaceEntry(context: Context, entry: ManifestEntry) {
        updateManifest(context) { manifest ->
            manifest.copy(
                entries = manifest.entries
                    .filter { it.stableKey != entry.stableKey } + entry
            )
        }
    }

    /**
     * Cache a translation record permanently for [song] + [language]
     * (target language code, e.g. "en"). The record file lives beside
     * the lyrics files and is referenced from the manifest entry, so it
     * survives uninstall/reinstall and works offline. The original
     * lyrics are never touched.
     */
    suspend fun preserveTranslation(
        context: Context,
        song: Song,
        language: String,
        recordJson: String
    ): Boolean = withContext(Dispatchers.IO) {
        val manifest = loadManifest(context)
        val entry = entryForSong(manifest, song)
        val fileName = PermanentCore.translationFileName(entry.stableKey, language)
        if (!writePermanent(
                context, "lyrics/$fileName",
                recordJson.toByteArray(Charsets.UTF_8)
            )
        ) {
            return@withContext false
        }
        replaceEntry(
            context,
            entry.copy(
                translationFiles = entry.translationFiles +
                    (language.lowercase() to fileName),
                updatedAt = System.currentTimeMillis()
            )
        )
        true
    }

    /** Cached translation record JSON for [song] + [language], if any. */
    suspend fun cachedTranslation(
        context: Context,
        song: Song,
        language: String
    ): String? = withContext(Dispatchers.IO) {
        val manifest = loadManifest(context)
        val entry = entryFor(manifest, song)
        val fileName = entry?.translationFiles?.get(language.lowercase())
            ?: PermanentCore.translationFileName(
                entry?.stableKey ?: PermanentCore.stableKey(
                    song.title, song.artist, song.album, song.durationMs
                ),
                language
            )
        readPermanent(context, "lyrics/$fileName")?.toString(Charsets.UTF_8)
    }

    /**
     * Back up a file's original tags into the permanent manifest before
     * ICE rewrites them. Returns false when the backup could not be
     * stored — the caller must then not modify the file.
     */
    suspend fun backupOriginalTags(
        context: Context,
        song: Song,
        originalTagsJson: String
    ): Boolean = withContext(Dispatchers.IO) {
        val manifest = loadManifest(context)
        val entry = entryForSong(manifest, song)
        replaceEntry(
            context,
            entry.copy(
                tagBackupJson = originalTagsJson,
                updatedAt = System.currentTimeMillis()
            )
        )
        // Confirm the backup actually landed in permanent storage.
        val reloaded = loadManifest(context, forceReload = true)
        entryFor(reloaded, song)?.tagBackupJson == originalTagsJson
    }

    /**
     * Record a successful tag write in the manifest: the entry follows
     * the new metadata (matched by MediaStore id, so the stable-key
     * change from a title/artist/album edit does not orphan artwork,
     * lyrics or translations).
     */
    suspend fun recordTagWrite(
        context: Context,
        song: Song,
        tags: AudioTags,
        newSizeBytes: Long
    ): Boolean = withContext(Dispatchers.IO) {
        val manifest = loadManifest(context)
        val entry = entryForSong(manifest, song)
        replaceEntry(
            context,
            entry.copy(
                title = tags.title.ifBlank { entry.title },
                artist = tags.artist.ifBlank { entry.artist },
                album = tags.album.ifBlank { entry.album },
                albumArtist = tags.albumArtist,
                year = tags.year,
                genre = tags.genre,
                trackNumber = tags.trackNumber,
                sizeBytes = if (newSizeBytes > 0) newSizeBytes else entry.sizeBytes,
                mediaStoreId = song.id,
                updatedAt = System.currentTimeMillis()
            )
        )
        true
    }

    suspend fun preserveGlobalArtwork(context: Context, bytes: ByteArray, config: String): Boolean =
        withContext(Dispatchers.IO) {
            if (bytes.isEmpty()) return@withContext false
            val hash = PermanentCore.sha256Hex(bytes)
            val fileName = "global_${hash.take(32)}.${extensionForBytes(bytes)}"
            if (!writePermanent(context, "artwork/$fileName", bytes)) return@withContext false
            updateManifest(context) {
                it.copy(
                    globalArtworkFile = fileName, globalArtworkHash = hash,
                    globalArtworkConfig = config
                )
            }
            true
        }

    // ------------------------------------------------------------------
    // Room index sync / rebuild
    // ------------------------------------------------------------------

    suspend fun syncIndex(context: Context, manifest: MetadataManifest) {
        try {
            val dao = IceDatabase.get(context).dao()
            for (e in manifest.entries) {
                dao.upsertMetadataIndex(
                    MetadataIndexEntity(
                        stableKey = e.stableKey, songId = e.mediaStoreId,
                        title = e.title, artist = e.artist, album = e.album,
                        artworkFile = e.artworkFile, artworkHash = e.artworkHash,
                        artworkSource = e.artworkSource,
                        artworkWidth = e.artworkWidth, artworkHeight = e.artworkHeight,
                        artworkManual = e.artworkManual, artworkVersion = e.artworkVersion,
                        lyricsSource = e.lyricsSource, lyricsEdited = e.lyricsEdited,
                        storageRef = locationLabel(context),
                        lastVerifiedAt = e.lastVerifiedAt,
                        lastArtworkCheckAt = e.lastArtworkCheckAt,
                        updatedAt = e.updatedAt
                    )
                )
            }
        } catch (_: Exception) {
        }
    }

    /** Rebuild the Room index from the manifest (database recreation path). */
    suspend fun rebuildIndex(context: Context): Int = withContext(Dispatchers.IO) {
        val manifest = loadManifest(context, forceReload = true)
        try {
            IceDatabase.get(context).dao().clearMetadataIndex()
        } catch (_: Exception) {
        }
        syncIndex(context, manifest)
        manifest.entries.size
    }

    private fun refreshStatus(context: Context, manifest: MetadataManifest) {
        _status.value = _status.value.copy(
            entries = manifest.entries.size,
            artworkFiles = manifest.entries.count { it.artworkFile.isNotBlank() },
            lyricsFiles = manifest.entries.count {
                it.lyricsSyncedFile.isNotBlank() || it.lyricsPlainFile.isNotBlank() ||
                    it.lyricsEditedFile.isNotBlank()
            },
            locationLabel = locationLabel(context),
            favorites = manifest.favorites.size,
            playlists = manifest.playlists.size,
            listeningEvents = manifest.listeningEvents.size,
            recognition = manifest.recognitionHistory.size
        )
    }

    suspend fun refreshStatus(context: Context): Status = withContext(Dispatchers.IO) {
        val manifest = loadManifest(context, forceReload = true)
        var bytes = 0L
        for (dir in listOf("artwork", "lyrics", "backups")) {
            for (name in listPermanent(context, dir)) {
                bytes += readPermanent(context, "$dir/$name")?.size?.toLong() ?: 0L
            }
        }
        refreshStatus(context, manifest)
        _status.value = _status.value.copy(storageBytes = bytes)
        _status.value
    }

    // ------------------------------------------------------------------
    // Migration from private storage (first v2.12 run, idempotent)
    // ------------------------------------------------------------------

    data class MigrationReport(
        val artworkCopied: Int, val lyricsCopied: Int,
        val globalCopied: Boolean, val failures: List<String>
    )

    suspend fun migratePrivateStorage(
        context: Context,
        songs: List<Song>,
        onProgress: (String) -> Unit = {}
    ): MigrationReport = withContext(Dispatchers.IO) {
        val failures = ArrayList<String>()
        var artworkCopied = 0
        var lyricsCopied = 0
        val artworkDir = File(context.filesDir, "artwork")
        val byId = songs.associateBy { it.id }
        val byCacheKey = songs.groupBy {
            ArtworkMatching.cacheKey(it.title, it.artist, it.album)
        }
        artworkDir.listFiles()?.forEach { file ->
            try {
                when {
                    file.name.startsWith("manual_") && file.extension == "jpg" -> {
                        val id = file.name.removePrefix("manual_")
                            .removeSuffix(".jpg").toLongOrNull()
                        val song = id?.let { byId[it] }
                        if (song != null && file.length() > 0) {
                            if (preserveArtwork(context, song, file.readBytes(), "manual", true)) {
                                artworkCopied++
                            } else failures += file.name
                        }
                    }
                    file.extension == "jpg" && file.name != GlobalArtworkStore.FILE_NAME -> {
                        val song = byCacheKey[file.nameWithoutExtension]?.firstOrNull()
                        val meta = File(artworkDir, file.nameWithoutExtension + ".meta")
                        val source = if (meta.exists()) {
                            meta.readLines().firstOrNull { it.startsWith("source=") }
                                ?.removePrefix("source=")?.lowercase() ?: "downloaded"
                        } else "downloaded"
                        if (song != null && file.length() > 0) {
                            if (preserveArtwork(context, song, file.readBytes(), source, false)) {
                                artworkCopied++
                            } else failures += file.name
                        }
                    }
                }
            } catch (e: Exception) {
                failures += file.name
            }
        }
        onProgress("Artwork migrated: $artworkCopied")
        // Global default artwork + its display config.
        var globalCopied = false
        try {
            val globalFile = GlobalArtworkStore.file(context)
            if (globalFile.exists() && globalFile.length() > 0) {
                globalCopied = preserveGlobalArtwork(
                    context, globalFile.readBytes(),
                    IcePrefs.globalArtworkConfig(context).orEmpty()
                )
            }
        } catch (_: Exception) {
            failures += "global artwork"
        }
        // Lyrics from Room (provider, manual/edited, offsets).
        try {
            val all = IceDatabase.get(context).dao().allLyrics()
            for (entity in all) {
                val song = byId[entity.songId]
                val ok = preserveLyrics(
                    context, entity.songId,
                    entity.title.ifBlank { song?.title.orEmpty() },
                    entity.artist.ifBlank { song?.artist.orEmpty() },
                    song?.album.orEmpty(), song?.durationMs ?: 0L, entity
                )
                if (ok) lyricsCopied++ else if (entity.text.isNotBlank()) {
                    failures += "lyrics:${entity.title}"
                }
            }
        } catch (_: Exception) {
            failures += "lyrics database"
        }
        onProgress("Lyrics migrated: $lyricsCopied")
        PermanentPrefs.setMigrated(context)
        MigrationReport(artworkCopied, lyricsCopied, globalCopied, failures)
    }

    // ------------------------------------------------------------------
    // Recovery after reinstall / database recreation
    // ------------------------------------------------------------------

    data class RecoveryReport(
        val found: Boolean,
        val entries: Int,
        val artworkRestored: Int,
        val lyricsRestored: Int,
        val globalRestored: Boolean,
        val message: String,
        val library: LibraryRestoreReport = LibraryRestoreReport()
    )

    /**
     * Find the permanent manifest, rebuild the Room index, rematch library
     * songs (MediaStore id -> stable key -> fuzzy) and restore private
     * caches so the existing artwork/lyrics priority works unchanged.
     */
    suspend fun recover(
        context: Context,
        songs: List<Song>,
        restoreLibrarySections: Boolean = true
    ): RecoveryReport =
        withContext(Dispatchers.IO) {
            val manifestText = readPermanent(context, PermanentCore.MANIFEST_NAME)
                ?.toString(Charsets.UTF_8)
            val manifest = manifestText?.let { PermanentCore.manifestFromJson(it) }
                ?: rebuildManifestFromFiles(context)
            val hasLibrary = manifest.favorites.isNotEmpty() ||
                manifest.playlists.isNotEmpty() ||
                manifest.listeningEvents.isNotEmpty() ||
                manifest.recognitionHistory.isNotEmpty() ||
                manifest.settings.isNotEmpty()
            if (manifest.entries.isEmpty() && manifest.globalArtworkFile.isBlank() &&
                !hasLibrary
            ) {
                val message = "No ICE permanent metadata was found in shared storage. " +
                    "Private data from a previous installation cannot be recovered; " +
                    "import a metadata backup or let Artwork Intelligence rediscover covers."
                PermanentPrefs.setLastRecoveryMessage(context, message)
                return@withContext RecoveryReport(false, 0, 0, 0, false, message)
            }
            cachedManifest = manifest
            rebuildIndex(context)
            var artworkRestored = 0
            var lyricsRestored = 0
            val artworkDir = File(context.filesDir, "artwork").apply { mkdirs() }
            for (song in songs) {
                val entry = entryFor(manifest, song) ?: continue
                if (entry.artworkFile.isNotBlank()) {
                    val bytes = readPermanent(context, "artwork/${entry.artworkFile}")
                    if (bytes != null && PermanentCore.sha256Hex(bytes) == entry.artworkHash) {
                        val target = if (entry.artworkManual) {
                            File(artworkDir, "manual_${song.id}.jpg")
                        } else {
                            File(
                                artworkDir,
                                "${ArtworkMatching.cacheKey(song.title, song.artist, song.album)}.jpg"
                            )
                        }
                        try {
                            target.writeBytes(bytes)
                            artworkRestored++
                        } catch (_: Exception) {
                        }
                    }
                }
                val recovered = recoveredLyrics(
                    context, song.id, song.title, song.artist, song.album,
                    song.durationMs, IcePrefs.lyricsPreferSynced(context)
                )
                if (recovered != null) {
                    try {
                        val dao = IceDatabase.get(context).dao()
                        val existing = dao.lyrics(song.id)
                        // Never overwrite a user edit already in the database.
                        if (existing == null || existing.format != "manual" ||
                            recovered.format == "manual"
                        ) {
                            dao.saveLyrics(recovered)
                            lyricsRestored++
                        }
                    } catch (_: Exception) {
                    }
                }
            }
            var globalRestored = false
            if (manifest.globalArtworkFile.isNotBlank()) {
                val bytes = readPermanent(context, "artwork/${manifest.globalArtworkFile}")
                if (bytes != null) {
                    try {
                        GlobalArtworkStore.file(context).writeBytes(bytes)
                        if (manifest.globalArtworkConfig.isNotBlank()) {
                            IcePrefs.setGlobalArtworkConfig(
                                context, manifest.globalArtworkConfig
                            )
                        }
                        ArtworkEngine.onGlobalArtworkChanged(context)
                        globalRestored = true
                    } catch (_: Exception) {
                    }
                }
            }
            ArtworkEngine.onArtworkRestored()
            // v2.13: favorites, playlists, Wrapped, recognition, settings.
            // Automatic launch recovery passes false after the first run so
            // later deletions are not resurrected; artwork/lyrics caches
            // still restore on every launch as before.
            val library = if (restoreLibrarySections) {
                restoreLibrary(context, songs, manifest)
            } else {
                LibraryRestoreReport()
            }
            val message = "Recovered ${manifest.entries.size} preserved track records: " +
                "$artworkRestored artwork and $lyricsRestored lyrics restored" +
                (if (globalRestored) ", global artwork restored" else "") +
                ". Library: ${library.summary()}."
            PermanentPrefs.setLastRecoveryMessage(context, message)
            refreshStatus(context, manifest)
            RecoveryReport(
                true, manifest.entries.size, artworkRestored, lyricsRestored,
                globalRestored, message, library
            )
        }

    // ------------------------------------------------------------------
    // Backup export / import / integrity
    // ------------------------------------------------------------------

    /**
     * Full library backup bundle: manifest (artwork/lyrics records plus
     * favorites, playlists, Wrapped events, recognition, settings, smart
     * playlists) + artwork + lyrics + one portable .m3u8 per playlist.
     * Callers should syncLibrary first so the manifest is current.
     */
    suspend fun exportBundle(context: Context): ByteArray? = withContext(Dispatchers.IO) {
        try {
            val manifest = loadManifest(context, forceReload = true)
            val out = ByteArrayOutputStream()
            ZipOutputStream(out).use { zip ->
                fun add(path: String, bytes: ByteArray) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(bytes)
                    zip.closeEntry()
                }
                add(
                    PermanentCore.MANIFEST_NAME,
                    PermanentCore.manifestToJson(manifest).toByteArray(Charsets.UTF_8)
                )
                val seen = HashSet<String>()
                for (entry in manifest.entries) {
                    if (entry.artworkFile.isNotBlank() && seen.add(entry.artworkFile)) {
                        readPermanent(context, "artwork/${entry.artworkFile}")
                            ?.let { add("artwork/${entry.artworkFile}", it) }
                    }
                    for (lyric in listOf(
                        entry.lyricsSyncedFile, entry.lyricsPlainFile, entry.lyricsEditedFile
                    ) + entry.translationFiles.values) {
                        if (lyric.isNotBlank() && seen.add(lyric)) {
                            readPermanent(context, "lyrics/$lyric")
                                ?.let { add("lyrics/$lyric", it) }
                        }
                    }
                }
                if (manifest.globalArtworkFile.isNotBlank() &&
                    seen.add(manifest.globalArtworkFile)
                ) {
                    readPermanent(context, "artwork/${manifest.globalArtworkFile}")
                        ?.let { add("artwork/${manifest.globalArtworkFile}", it) }
                }
                // v2.14 Artist Intelligence: profile files + portraits.
                readPermanent(context, "artists/index.json")?.let { indexBytes ->
                    add("artists/index.json", indexBytes)
                    val ids = try {
                        val arr = org.json.JSONObject(
                            indexBytes.toString(Charsets.UTF_8)
                        ).optJSONArray("ids")
                        if (arr == null) emptyList()
                        else (0 until arr.length()).map { arr.optString(it) }
                            .filter { it.isNotEmpty() }
                    } catch (_: Exception) {
                        emptyList()
                    }
                    for (id in ids) {
                        for (file in listOf(
                            "profile.json", "biography.txt", "sources.json",
                            "discography.json", "related.json"
                        )) {
                            readPermanent(context, "artists/$id/$file")
                                ?.let { add("artists/$id/$file", it) }
                        }
                    }
                }
                for (name in listPermanent(context, "artwork")) {
                    if (name.startsWith("artist-") && seen.add(name)) {
                        readPermanent(context, "artwork/$name")
                            ?.let { add("artwork/$name", it) }
                    }
                }
                val usedNames = HashSet<String>()
                for (playlist in manifest.playlists) {
                    var fileName = playlist.name
                        .replace(Regex("[^A-Za-z0-9 _-]"), "_").trim()
                        .ifBlank { "playlist" }
                    var suffix = 2
                    while (!usedNames.add(fileName.lowercase())) {
                        fileName = "${playlist.name} (${suffix++})"
                            .replace(Regex("[^A-Za-z0-9 _-]"), "_").trim()
                    }
                    val m3u = PlaylistIO.writeM3u(
                        playlist.name,
                        playlist.tracks.map { ref ->
                            PlaylistIO.ExportTrack(
                                ref.path.ifBlank { null }, ref.title,
                                ref.artist, ref.durationMs
                            )
                        }
                    )
                    add("playlists/$fileName.m3u8", m3u.toByteArray(Charsets.UTF_8))
                }
            }
            out.toByteArray()
        } catch (_: Exception) {
            null
        }
    }

    data class BundlePreview(
        val trackRecords: Int,
        val artworkFiles: Int,
        val lyricsFiles: Int,
        val favorites: Int,
        val playlists: Int,
        val playlistTracks: Int,
        val listeningEvents: Int,
        val recognition: Int,
        val settings: Int,
        val smartPlaylists: Int
    ) {
        fun summary(): String =
            "$trackRecords track records · $artworkFiles artwork · " +
                "$lyricsFiles lyrics · $favorites favorites · " +
                "$playlists playlists ($playlistTracks tracks) · " +
                "$listeningEvents Wrapped events · $recognition discoveries · " +
                "$settings settings · $smartPlaylists smart playlists"
    }

    private fun readBundleManifest(zipBytes: ByteArray): MetadataManifest? {
        var manifest: MetadataManifest? = null
        ZipInputStream(zipBytes.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name.replace('\\', '/') == PermanentCore.MANIFEST_NAME &&
                    !entry.isDirectory
                ) {
                    manifest = PermanentCore.manifestFromJson(
                        zip.readBytes().toString(Charsets.UTF_8)
                    )
                }
                entry = zip.nextEntry
            }
        }
        return manifest
    }

    /** Preview counts for a backup bundle, without importing anything. */
    fun previewBundle(zipBytes: ByteArray): BundlePreview? {
        val manifest = try {
            readBundleManifest(zipBytes)
        } catch (_: Exception) {
            null
        } ?: return null
        return BundlePreview(
            trackRecords = manifest.entries.size,
            artworkFiles = manifest.entries.count { it.artworkFile.isNotBlank() } +
                if (manifest.globalArtworkFile.isNotBlank()) 1 else 0,
            lyricsFiles = manifest.entries.sumOf { entry ->
                listOf(
                    entry.lyricsSyncedFile, entry.lyricsPlainFile,
                    entry.lyricsEditedFile
                ).count { it.isNotBlank() } +
                    entry.translationFiles.values.count { it.isNotBlank() }
            },
            favorites = manifest.favorites.size,
            playlists = manifest.playlists.size,
            playlistTracks = manifest.playlists.sumOf { it.tracks.size },
            listeningEvents = manifest.listeningEvents.size,
            recognition = manifest.recognitionHistory.size,
            settings = manifest.settings.size,
            smartPlaylists = manifest.smartPlaylists.size
        )
    }

    /**
     * Merge a backup bundle into permanent storage and the live library.
     * Merge never deletes existing user data; settings overwrite only
     * because the caller previewed and confirmed the import.
     */
    suspend fun importBundle(
        context: Context,
        zipBytes: ByteArray,
        songs: List<Song> = emptyList()
    ): String =
        withContext(Dispatchers.IO) {
            var importedManifest: MetadataManifest? = null
            var files = 0
            try {
                ZipInputStream(zipBytes.inputStream()).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        val name = entry.name.replace('\\', '/')
                        // Zip-slip guard: only known logical locations.
                        // v2.14 artist profiles live one level deeper:
                        // artists/<id>/<known file> plus artists/index.json.
                        val parts = name.split('/')
                        val safeArtist = name == "artists/index.json" ||
                            (parts.size == 3 && parts[0] == "artists" &&
                                parts[1].isNotEmpty() && parts[2] in setOf(
                                    "profile.json", "biography.txt",
                                    "sources.json", "discography.json",
                                    "related.json"
                                ))
                        val safe = name == PermanentCore.MANIFEST_NAME ||
                            name.startsWith("artwork/") ||
                            name.startsWith("lyrics/") || safeArtist
                        val maxDepth = if (safeArtist) 2 else 1
                        if (safe && !entry.isDirectory &&
                            !name.contains("..") &&
                            name.count { it == '/' } <= maxDepth
                        ) {
                            val bytes = zip.readBytes()
                            when {
                                name == PermanentCore.MANIFEST_NAME -> {
                                    importedManifest =
                                        PermanentCore.manifestFromJson(
                                            bytes.toString(Charsets.UTF_8)
                                        )
                                }
                                // Artist profiles merge instead of
                                // overwriting, so user edits and manual
                                // portraits on this device always win.
                                safeArtist && parts.getOrNull(2) ==
                                    "profile.json" -> {
                                    val incoming = ArtistCore.profileFromJson(
                                        bytes.toString(Charsets.UTF_8)
                                    )
                                    val existing = readPermanent(context, name)
                                        ?.toString(Charsets.UTF_8)
                                        ?.let { ArtistCore.profileFromJson(it) }
                                    val merged = when {
                                        incoming == null -> null
                                        existing == null -> incoming
                                        else -> ArtistCore.mergeProfiles(
                                            existing, incoming
                                        )
                                    }
                                    if (merged != null && writePermanent(
                                            context, name,
                                            ArtistCore.profileToJson(merged)
                                                .toByteArray(Charsets.UTF_8)
                                        )
                                    ) files++
                                }
                                safeArtist && parts.getOrNull(2) ==
                                    "biography.txt" -> {
                                    val existing = readPermanent(
                                        context,
                                        "artists/${parts[1]}/profile.json"
                                    )?.toString(Charsets.UTF_8)
                                        ?.let { ArtistCore.profileFromJson(it) }
                                    val edited = existing != null &&
                                        "biography" in existing.userEditedFields
                                    if (!edited &&
                                        writePermanent(context, name, bytes)
                                    ) files++
                                }
                                name == "artists/index.json" -> {
                                    // Union ids/tombstones; never drop
                                    // profiles only this device knows.
                                    fun parseIndex(raw: ByteArray?):
                                        Pair<List<String>, Map<String, String>> {
                                        if (raw == null) {
                                            return emptyList<String>() to
                                                emptyMap()
                                        }
                                        return try {
                                            val obj = org.json.JSONObject(
                                                raw.toString(Charsets.UTF_8)
                                            )
                                            val arr = obj.optJSONArray("ids")
                                            val ids = if (arr == null) {
                                                emptyList()
                                            } else {
                                                (0 until arr.length())
                                                    .map { arr.optString(it) }
                                                    .filter { it.isNotEmpty() }
                                            }
                                            val merged =
                                                LinkedHashMap<String, String>()
                                            obj.optJSONObject("mergedInto")
                                                ?.let { map ->
                                                    for (key in map.keys()) {
                                                        map.optString(key)
                                                            .takeIf {
                                                                it.isNotEmpty()
                                                            }
                                                            ?.let {
                                                                merged[key] = it
                                                            }
                                                    }
                                                }
                                            ids to merged
                                        } catch (_: Exception) {
                                            emptyList<String>() to emptyMap()
                                        }
                                    }
                                    val (oldIds, oldMerged) = parseIndex(
                                        readPermanent(context, name)
                                    )
                                    val (newIds, newMerged) = parseIndex(bytes)
                                    val union = org.json.JSONObject()
                                        .put(
                                            "format", "ice-artist-index"
                                        )
                                        .put(
                                            "ids",
                                            org.json.JSONArray(
                                                (oldIds + newIds).distinct()
                                            )
                                        )
                                        .put(
                                            "mergedInto",
                                            org.json.JSONObject(
                                                newMerged + oldMerged
                                            )
                                        )
                                    if (writePermanent(
                                            context, name,
                                            union.toString(2)
                                                .toByteArray(Charsets.UTF_8)
                                        )
                                    ) files++
                                }
                                name.startsWith("artwork/artist-") &&
                                    readPermanent(context, name) != null -> {
                                    // Keep the existing local portrait.
                                }
                                writePermanent(context, name, bytes) -> files++
                            }
                        }
                        entry = zip.nextEntry
                    }
                }
            } catch (e: Exception) {
                return@withContext "Import failed: ${e.message ?: "unreadable backup"}"
            }
            val incoming = importedManifest
                ?: return@withContext "That file is not an ICE metadata backup (no valid manifest)."
            val merged = updateManifest(context) { current ->
                PermanentCore.mergeManifests(current, incoming)
            }
            val library = if (songs.isNotEmpty()) {
                restoreLibrary(context, songs, merged, overwriteSettings = true)
            } else {
                LibraryRestoreReport()
            }
            "Imported $files files and ${incoming.entries.size} track records. " +
                "Library merged: ${library.summary()}. " +
                "Run Restore to rematch artwork and lyrics."
        }

    /** Periodic manifest backup with rotation (keeps the newest 5). */
    suspend fun autoBackup(context: Context, force: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
            if (!PermanentPrefs.autoBackup(context) && !force) return@withContext false
            val now = System.currentTimeMillis()
            if (!force && now - PermanentPrefs.lastAutoBackupAt(context) < 24L * 3600 * 1000) {
                return@withContext false
            }
            val manifest = loadManifest(context)
            val name = "manifest-backup-$now.json"
            val ok = writePermanent(
                context, "backups/$name",
                PermanentCore.manifestToJson(manifest).toByteArray(Charsets.UTF_8)
            )
            if (ok) {
                PermanentPrefs.setLastAutoBackupAt(context, now)
                val backups = listPermanent(context, "backups")
                    .filter { it.startsWith("manifest-backup-") }.sorted()
                backups.dropLast(5).forEach { deletePermanent(context, "backups/$it") }
            }
            ok
        }

    data class IntegrityReport(
        val entries: Int, val artworkOk: Int, val artworkMissing: Int,
        val artworkCorrupt: Int, val lyricsOk: Int, val lyricsMissing: Int
    ) {
        fun summary(): String =
            "$entries records · artwork $artworkOk ok, $artworkMissing missing, " +
                "$artworkCorrupt corrupt · lyrics $lyricsOk ok, $lyricsMissing missing"
    }

    suspend fun verifyIntegrity(context: Context): IntegrityReport =
        withContext(Dispatchers.IO) {
            val manifest = loadManifest(context, forceReload = true)
            var artOk = 0; var artMissing = 0; var artCorrupt = 0
            var lyrOk = 0; var lyrMissing = 0
            for (entry in manifest.entries) {
                if (entry.artworkFile.isNotBlank()) {
                    val bytes = readPermanent(context, "artwork/${entry.artworkFile}")
                    when {
                        bytes == null -> artMissing++
                        entry.artworkHash.isNotBlank() &&
                            PermanentCore.sha256Hex(bytes) != entry.artworkHash -> artCorrupt++
                        else -> artOk++
                    }
                }
                for (lyric in (listOf(
                    entry.lyricsSyncedFile, entry.lyricsPlainFile, entry.lyricsEditedFile
                ) + entry.translationFiles.values)
                    .filter { it.isNotBlank() }.distinct()) {
                    if (readPermanent(context, "lyrics/$lyric") == null) lyrMissing++ else lyrOk++
                }
            }
            // Stamp verification time on the manifest + index.
            updateManifest(context) { m ->
                m.copy(entries = m.entries.map {
                    it.copy(lastVerifiedAt = System.currentTimeMillis())
                })
            }
            IntegrityReport(
                manifest.entries.size, artOk, artMissing, artCorrupt, lyrOk, lyrMissing
            )
        }

    // ------------------------------------------------------------------
    // v2.13 library preservation: favorites, playlists, Wrapped events,
    // recognition history, important settings, play counts, history,
    // smart playlists — all in the same permanent manifest (schema 2).
    // ------------------------------------------------------------------

    private fun refFor(song: Song, addedAt: Long = 0, count: Int = 0) =
        PreservedTrackRef(
            stableKey = PermanentCore.stableKey(
                song.title, song.artist, song.album, song.durationMs
            ),
            title = song.title, artist = song.artist, album = song.album,
            durationMs = song.durationMs, mediaStoreId = song.id,
            path = song.path.orEmpty(), addedAt = addedAt, count = count
        )

    /** Settings keys that must never leave private storage. */
    private val secretSettingKeys = setOf("yt_api_key", "lyrics_translation_email")
    private val transientSettingPrefixes = listOf(
        "queue_", "ws_", "lo_", "lyrics_fail_", "palette_cache",
        "widget_title", "widget_artist", "widget_playing",
        "history_ids", "play_counts", "sleep_end", "dynamic_accent_argb",
        "recent_searches", "discovery_searches", "import_history",
        "smart_playlists"
    )

    /** Typed snapshot of important settings from both prefs files. */
    fun collectSettings(context: Context): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        fun collect(prefsName: String, prefix: String) {
            val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            for ((key, value) in prefs.all) {
                if (key in secretSettingKeys) continue
                if (transientSettingPrefixes.any { key.startsWith(it) }) continue
                if (key in setOf("saf_tree", "migrated_v212", "migrated_v213",
                        "library_restored_v213", "recovery_msg", "auto_backup_at")
                ) continue
                out[prefix + key] = when (value) {
                    is String -> "s:$value"
                    is Boolean -> "b:$value"
                    is Int -> "i:$value"
                    is Long -> "l:$value"
                    is Float -> "f:$value"
                    else -> continue
                }
            }
        }
        collect("ice", "")
        collect("ice_preservation", "preservation:")
        return out
    }

    /**
     * Apply preserved settings. Automatic recovery only fills keys that are
     * not set on this install (never silently downgrades); an explicit,
     * previewed backup import may overwrite.
     */
    fun applySettings(
        context: Context,
        settings: Map<String, String>,
        overwrite: Boolean
    ): Int {
        var applied = 0
        val editors = HashMap<String, android.content.SharedPreferences.Editor>()
        fun editorFor(name: String) = editors.getOrPut(name) {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
        }
        for ((rawKey, encoded) in settings) {
            val prefsName: String
            val key: String
            if (rawKey.startsWith("preservation:")) {
                prefsName = "ice_preservation"
                key = rawKey.removePrefix("preservation:")
            } else {
                prefsName = "ice"; key = rawKey
            }
            if (key in secretSettingKeys) continue
            if (transientSettingPrefixes.any { key.startsWith(it) }) continue
            val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            if (!overwrite && prefs.contains(key)) continue
            val type = encoded.substringBefore(':', "")
            val value = encoded.substringAfter(':', "")
            val editor = editorFor(prefsName)
            when (type) {
                "s" -> editor.putString(key, value)
                "b" -> editor.putBoolean(key, value.toBoolean())
                "i" -> value.toIntOrNull()?.let { editor.putInt(key, it) } ?: continue
                "l" -> value.toLongOrNull()?.let { editor.putLong(key, it) } ?: continue
                "f" -> value.toFloatOrNull()?.let { editor.putFloat(key, it) } ?: continue
                else -> continue
            }
            applied++
        }
        editors.values.forEach { it.apply() }
        return applied
    }

    data class LibrarySnapshot(
        val favorites: List<PreservedTrackRef>,
        val playlists: List<PreservedPlaylist>,
        val listeningEvents: List<PreservedListeningEvent>,
        val recognitionHistory: List<PreservedRecognition>,
        val settings: Map<String, String>,
        val playCounts: List<PreservedTrackRef>,
        val history: List<PreservedTrackRef>,
        val smartPlaylists: List<SmartPlaylistDef>,
        /** False when no library was supplied: favorites/playlists/counts/
         *  history sections must then be kept from the existing manifest. */
        val hasLibrarySections: Boolean
    )

    /**
     * Read the current library state into preserved form. [songs] may be
     * empty when called from playback/recognition paths; event, recognition
     * and settings sections are still collected from the database/prefs.
     */
    suspend fun collectLibrarySnapshot(
        context: Context,
        songs: List<Song>
    ): LibrarySnapshot = withContext(Dispatchers.IO) {
        val dao = IceDatabase.get(context).dao()
        val byId = songs.associateBy { it.id }
        val favorites = if (songs.isEmpty()) emptyList() else try {
            dao.favorites().mapNotNull { favorite ->
                byId[favorite.songId]?.let { refFor(it, addedAt = favorite.addedAt) }
            }
        } catch (_: Exception) {
            emptyList()
        }
        val playlists = if (songs.isEmpty()) emptyList() else try {
            val entries = dao.playlistSongs().groupBy { it.playlistId }
            dao.playlists().map { playlist ->
                PreservedPlaylist(
                    id = "pl-${playlist.createdAt}",
                    name = playlist.name,
                    createdAt = playlist.createdAt,
                    updatedAt = System.currentTimeMillis(),
                    tracks = entries[playlist.id].orEmpty()
                        .sortedBy { it.position }
                        .mapNotNull { entry -> byId[entry.songId]?.let { refFor(it) } }
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
        val events = try {
            dao.listeningEvents().map { event ->
                PreservedListeningEvent(
                    // Keyed on the event's own duration so identity is
                    // stable across collect/restore cycles.
                    stableKey = PermanentCore.stableKey(
                        event.title, event.artist, event.album,
                        event.trackDurationMs
                    ),
                    songId = event.songId, title = event.title,
                    artist = event.artist, album = event.album,
                    genre = event.genre, startedAtMs = event.startedAtMs,
                    listenedMs = event.listenedMs,
                    trackDurationMs = event.trackDurationMs,
                    sessionId = event.sessionId, playGroupId = event.playGroupId
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
        val recognition = try {
            dao.recognitionHistory().map { entry ->
                val local = entry.localTrackId?.let { byId[it] }
                PreservedRecognition(
                    title = entry.title, artist = entry.artist,
                    album = entry.album, artworkUrl = entry.artworkUrl.orEmpty(),
                    mode = entry.mode, provider = entry.provider,
                    timestampMs = entry.timestampMs,
                    confidence = entry.confidence ?: -1.0,
                    externalIdsJson = entry.externalIdsJson,
                    linksJson = entry.linksJson,
                    localTrackId = entry.localTrackId ?: 0,
                    localStableKey = local?.let {
                        PermanentCore.stableKey(it.title, it.artist, it.album, it.durationMs)
                    } ?: ""
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
        val playCounts = if (songs.isEmpty()) emptyList() else
            IcePrefs.playCounts(context).mapNotNull { (id, count) ->
                byId[id]?.let { refFor(it, count = count) }
            }
        val history = if (songs.isEmpty()) emptyList() else
            IcePrefs.historyIds(context).mapNotNull { id -> byId[id]?.let { refFor(it) } }
        LibrarySnapshot(
            favorites = favorites,
            playlists = playlists,
            listeningEvents = events,
            recognitionHistory = recognition,
            settings = collectSettings(context),
            playCounts = playCounts,
            history = history,
            smartPlaylists = IcePrefs.smartPlaylists(context),
            hasLibrarySections = songs.isNotEmpty()
        )
    }

    /**
     * Write the current library state into the permanent manifest. This is
     * the authoritative local snapshot, so deletions propagate; merging
     * (import/recovery) is the path that never deletes.
     */
    suspend fun syncLibrary(context: Context, songs: List<Song>): Boolean {
        // Never overwrite preserved library sections before the one-time
        // recovery for this install has run (fresh-install protection).
        if (!PermanentPrefs.libraryRestored(context)) return false
        val snapshot = collectLibrarySnapshot(context, songs)
        updateManifest(context) { manifest ->
            manifest.copy(
                favorites = if (snapshot.hasLibrarySections) {
                    snapshot.favorites
                } else manifest.favorites,
                playlists = if (snapshot.hasLibrarySections) {
                    snapshot.playlists
                } else manifest.playlists,
                listeningEvents = snapshot.listeningEvents,
                recognitionHistory = snapshot.recognitionHistory,
                settings = snapshot.settings,
                playCounts = if (snapshot.hasLibrarySections) {
                    snapshot.playCounts
                } else manifest.playCounts,
                history = if (snapshot.hasLibrarySections) {
                    snapshot.history
                } else manifest.history,
                smartPlaylists = snapshot.smartPlaylists
            )
        }
        PermanentPrefs.setLibraryMigrated(context)
        return true
    }

    @Volatile private var syncJob: Job? = null
    @Volatile private var pendingSongs: List<Song> = emptyList()

    /** Debounced auto-sync on change (favorites, playlists, events...). */
    fun scheduleLibrarySync(context: Context, songs: List<Song> = emptyList()) {
        val app = context.applicationContext
        if (songs.isNotEmpty()) pendingSongs = songs
        syncJob?.cancel()
        syncJob = scope.launch {
            delay(1500L)
            try {
                syncLibrary(app, pendingSongs)
            } catch (_: Exception) {
            }
        }
    }

    /** Rematch a preserved ref to a current library song. */
    fun rematchRef(ref: PreservedTrackRef, songs: List<Song>): Song? {
        if (ref.mediaStoreId > 0) {
            songs.firstOrNull { it.id == ref.mediaStoreId }?.let { song ->
                // Guard against MediaStore id reuse for a different track.
                if (ArtworkMatching.similarity(song.title, ref.title) >= 0.6f ||
                    ref.title.isBlank()
                ) return song
            }
        }
        songs.firstOrNull {
            PermanentCore.stableKey(it.title, it.artist, it.album, it.durationMs) ==
                ref.stableKey
        }?.let { return it }
        if (ref.path.isNotBlank()) {
            val normalized = PlaylistIO.normalizePath(ref.path).lowercase()
            songs.firstOrNull {
                it.path != null &&
                    PlaylistIO.normalizePath(it.path).lowercase() == normalized
            }?.let { return it }
        }
        val info = LibraryHealth.rematch(
            ref.title, ref.artist, ref.album, ref.durationMs,
            songs.map {
                LibraryTrackInfo(it.id, it.path, it.title, it.artist, it.album, it.durationMs)
            }
        )
        return info?.let { match -> songs.firstOrNull { it.id == match.songId } }
    }

    data class LibraryRestoreReport(
        val favoritesRestored: Int = 0,
        val playlistsRestored: Int = 0,
        val playlistTracksRestored: Int = 0,
        val eventsRestored: Int = 0,
        val recognitionRestored: Int = 0,
        val settingsApplied: Int = 0,
        val unmatched: Int = 0
    ) {
        fun summary(): String =
            "$favoritesRestored favorites, $playlistsRestored playlists " +
                "($playlistTracksRestored tracks), $eventsRestored Wrapped events, " +
                "$recognitionRestored discoveries, $settingsApplied settings" +
                if (unmatched > 0) " · $unmatched tracks not in library" else ""
    }

    /**
     * Additive restore of the manifest library sections into Room/prefs,
     * rematching stable keys to current MediaStore ids. Existing user data
     * is never deleted or downgraded: favorites/playlists/events merge,
     * play counts keep the maximum.
     */
    suspend fun restoreLibrary(
        context: Context,
        songs: List<Song>,
        manifest: MetadataManifest,
        overwriteSettings: Boolean = false
    ): LibraryRestoreReport = withContext(Dispatchers.IO) {
        val dao = IceDatabase.get(context).dao()
        var unmatched = 0

        var favoritesRestored = 0
        try {
            val existing = dao.favoriteIds().toSet()
            for (ref in manifest.favorites) {
                val song = rematchRef(ref, songs)
                if (song == null) { unmatched++; continue }
                if (song.id !in existing) {
                    dao.addFavorite(
                        FavoriteEntity(
                            song.id,
                            if (ref.addedAt > 0) ref.addedAt
                            else System.currentTimeMillis()
                        )
                    )
                    favoritesRestored++
                }
            }
        } catch (_: Exception) {
        }

        var playlistsRestored = 0
        var playlistTracksRestored = 0
        try {
            val existingPlaylists = dao.playlists().toMutableList()
            val existingEntries = dao.playlistSongs().groupBy { it.playlistId }
            for (preserved in manifest.playlists) {
                var target = existingPlaylists.firstOrNull {
                    it.createdAt == preserved.createdAt && preserved.createdAt > 0
                } ?: existingPlaylists.firstOrNull {
                    ArtworkMatching.normalize(it.name) ==
                        ArtworkMatching.normalize(preserved.name)
                }
                if (target == null) {
                    val id = dao.createPlaylist(
                        PlaylistEntity(
                            name = preserved.name,
                            createdAt = if (preserved.createdAt > 0) {
                                preserved.createdAt
                            } else System.currentTimeMillis()
                        )
                    )
                    target = PlaylistEntity(id, preserved.name, preserved.createdAt)
                    existingPlaylists += target
                    playlistsRestored++
                }
                val present = existingEntries[target.id].orEmpty()
                    .map { it.songId }.toMutableSet()
                var position = dao.maxPlaylistPosition(target.id) + 1
                for (ref in preserved.tracks) {
                    val song = rematchRef(ref, songs)
                    if (song == null) { unmatched++; continue }
                    if (present.add(song.id)) {
                        dao.addPlaylistSong(
                            PlaylistSongEntity(target.id, song.id, position++)
                        )
                        playlistTracksRestored++
                    }
                }
            }
        } catch (_: Exception) {
        }

        var eventsRestored = 0
        try {
            val existingIdentities = dao.listeningEvents().map { event ->
                PreservedListeningEvent(
                    stableKey = PermanentCore.stableKey(
                        event.title, event.artist, event.album, event.trackDurationMs
                    ),
                    startedAtMs = event.startedAtMs, listenedMs = event.listenedMs,
                    sessionId = event.sessionId, playGroupId = event.playGroupId
                ).identity()
            }.toMutableSet()
            for (event in manifest.listeningEvents) {
                if (!existingIdentities.add(event.identity())) continue
                val song = rematchRef(
                    PreservedTrackRef(
                        event.stableKey, event.title, event.artist,
                        event.album, event.trackDurationMs, event.songId
                    ),
                    songs
                )
                dao.insertListeningEvent(
                    ListeningEventEntity(
                        songId = song?.id ?: event.songId,
                        title = event.title, artist = event.artist,
                        album = event.album, genre = event.genre,
                        startedAtMs = event.startedAtMs,
                        listenedMs = event.listenedMs,
                        trackDurationMs = event.trackDurationMs,
                        sessionId = event.sessionId,
                        playGroupId = event.playGroupId
                    )
                )
                eventsRestored++
            }
        } catch (_: Exception) {
        }

        var recognitionRestored = 0
        try {
            val existingIdentities = dao.recognitionHistory().map { entry ->
                PreservedRecognition(
                    title = entry.title, artist = entry.artist,
                    mode = entry.mode, timestampMs = entry.timestampMs
                ).identity()
            }.toMutableSet()
            for (entry in manifest.recognitionHistory) {
                if (!existingIdentities.add(entry.identity())) continue
                val local = if (entry.localStableKey.isNotBlank()) {
                    songs.firstOrNull {
                        PermanentCore.stableKey(
                            it.title, it.artist, it.album, it.durationMs
                        ) == entry.localStableKey
                    }
                } else null
                dao.insertRecognition(
                    RecognitionHistoryEntity(
                        title = entry.title, artist = entry.artist,
                        album = entry.album,
                        artworkUrl = entry.artworkUrl.ifBlank { null },
                        mode = entry.mode, provider = entry.provider,
                        timestampMs = entry.timestampMs,
                        confidence = entry.confidence.takeIf { it >= 0 },
                        externalIdsJson = entry.externalIdsJson,
                        linksJson = entry.linksJson,
                        localTrackId = local?.id
                            ?: entry.localTrackId.takeIf { it > 0 }
                    )
                )
                recognitionRestored++
            }
        } catch (_: Exception) {
        }

        // Play counts keep the maximum; history merges preserved order first.
        try {
            val counts = IcePrefs.playCounts(context).toMutableMap()
            var countsChanged = false
            for (ref in manifest.playCounts) {
                val song = rematchRef(ref, songs) ?: continue
                if (ref.count > (counts[song.id] ?: 0)) {
                    counts[song.id] = ref.count
                    countsChanged = true
                }
            }
            val historyIds = IcePrefs.historyIds(context)
            val restoredHistory = manifest.history
                .mapNotNull { rematchRef(it, songs)?.id }
            val mergedHistory = (historyIds + restoredHistory)
                .distinct().take(80)
            if (countsChanged || mergedHistory != historyIds) {
                val prefs = context.getSharedPreferences("ice", Context.MODE_PRIVATE)
                prefs.edit()
                    .putString(
                        "play_counts",
                        counts.entries.sortedByDescending { it.value }.take(500)
                            .joinToString(",") { "${it.key}:${it.value}" }
                    )
                    .putString("history_ids", mergedHistory.joinToString(","))
                    .apply()
            }
        } catch (_: Exception) {
        }

        // Smart playlists merge by id; newer definition wins.
        try {
            val merged = PermanentCore.mergeSmart(
                IcePrefs.smartPlaylists(context), manifest.smartPlaylists
            )
            IcePrefs.setSmartPlaylists(context, merged)
        } catch (_: Exception) {
        }

        val settingsApplied = applySettings(
            context, manifest.settings, overwriteSettings
        )
        LibraryRestoreReport(
            favoritesRestored, playlistsRestored, playlistTracksRestored,
            eventsRestored, recognitionRestored, settingsApplied, unmatched
        )
    }

    fun launch(block: suspend () -> Unit) {
        scope.launch { block() }
    }
}
