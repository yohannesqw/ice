package com.pro.ice

import android.app.Application
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File

class IceApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        YtDlp.attach(this)
    }
}

data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val uri: Uri,
    val artworkUri: Uri?,
    val folder: String,
    val genre: String,
    val track: Int,
    val year: Int,
    val sizeBytes: Long,
    val mimeType: String,
    val path: String?,
    val dateAdded: Long,
    /** MediaStore classification flags (v2.13 library filters). */
    val isMusic: Boolean = true,
    val isRingtone: Boolean = false,
    val isNotification: Boolean = false,
    val isAlarm: Boolean = false,
    /** MediaStore DATE_MODIFIED (seconds); validates loudness/hash caches. */
    val dateModified: Long = 0L
) {
    fun toMediaItem(): MediaItem = buildMediaItem(artworkUri)

    /** MediaItem with artwork resolved through the centralized priority
     *  system (manual > retrieved > global default), for notification,
     *  lock screen and Android Auto artwork. */
    fun toMediaItem(resolvedArtworkUri: Uri?): MediaItem = buildMediaItem(resolvedArtworkUri)

    private fun buildMediaItem(resolvedArtworkUri: Uri?): MediaItem = MediaItem.Builder()
        .setMediaId("song:$id")
        .setUri(uri)
        .setMimeType(mimeType.ifBlank { null })
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setArtworkUri(resolvedArtworkUri)
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .build()
        )
        .build()
}

@Entity(tableName = "favorites")
data class FavoriteEntity(@PrimaryKey val songId: Long, val addedAt: Long = System.currentTimeMillis())

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "playlist_songs", primaryKeys = ["playlistId", "songId"])
data class PlaylistSongEntity(val playlistId: Long, val songId: Long, val position: Int)

@Entity(tableName = "lyrics")
data class LyricsEntity(
    @PrimaryKey val songId: Long,
    val text: String,
    @ColumnInfo(defaultValue = "''") val title: String = "",
    @ColumnInfo(defaultValue = "''") val artist: String = "",
    /** synced | plain | instrumental | manual */
    @ColumnInfo(defaultValue = "'manual'") val format: String = "manual",
    @ColumnInfo(defaultValue = "0") val synced: Boolean = false,
    /** lrclib | local | manual */
    @ColumnInfo(defaultValue = "'manual'") val source: String = "manual",
    @ColumnInfo(defaultValue = "0") val providerId: Long = 0L,
    @ColumnInfo(defaultValue = "0") val retrievedAt: Long = 0L,
    @ColumnInfo(defaultValue = "0") val offsetMs: Long = 0L
)

@Entity(tableName = "metadata_overrides")
data class MetadataOverrideEntity(
    @PrimaryKey val songId: Long,
    val title: String,
    val artist: String,
    val album: String
)

/** One flushed segment of actual playback for ICE Wrapped (v2.9).
 *  Segments of one continuous play share playGroupId; segments of one
 *  listening session (30-minute gap rule) share sessionId. */
@Entity(tableName = "listening_events")
data class ListeningEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val songId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val genre: String,
    val startedAtMs: Long,
    val listenedMs: Long,
    val trackDurationMs: Long,
    val sessionId: Long,
    val playGroupId: Long
) {
    fun toEvent(): ListeningEvent = ListeningEvent(
        songId, title, artist, album, genre,
        startedAtMs, listenedMs, trackDurationMs, sessionId, playGroupId
    )
}

/** One saved ICE Sound Search discovery (v2.11). Recognition metadata only;
 *  microphone audio is never stored. */
@Entity(tableName = "recognition_history")
data class RecognitionHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val artist: String,
    val album: String,
    val artworkUrl: String?,
    /** nearby | hum */
    val mode: String,
    val provider: String,
    val timestampMs: Long,
    val confidence: Double?,
    val externalIdsJson: String,
    val linksJson: String,
    val localTrackId: Long?
)

/** v2.12 permanent-metadata index row. The external manifest is the source
 *  of truth; this table is a rebuildable local index of it. */
@Entity(tableName = "metadata_index")
data class MetadataIndexEntity(
    @PrimaryKey val stableKey: String,
    val songId: Long = 0,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val artworkFile: String = "",
    val artworkHash: String = "",
    val artworkSource: String = "",
    val artworkWidth: Int = 0,
    val artworkHeight: Int = 0,
    val artworkManual: Boolean = false,
    val artworkVersion: Int = 0,
    val lyricsSource: String = "",
    val lyricsEdited: Boolean = false,
    val storageRef: String = "",
    val lastVerifiedAt: Long = 0,
    val lastArtworkCheckAt: Long = 0,
    val updatedAt: Long = 0
)

/**
 * v2.13 loudness cache: ReplayGain tag values and/or ICE-measured
 * loudness per track. Validated against file size + modified time, so a
 * replaced file is re-analyzed instead of reusing stale values.
 */
@Entity(tableName = "loudness_cache")
data class LoudnessEntity(
    @PrimaryKey val songId: Long,
    val fileSize: Long = 0,
    val dateModified: Long = 0,
    /** tag | measured | none (checked, nothing found) */
    val source: String = "none",
    val trackGainDb: Double? = null,
    val albumGainDb: Double? = null,
    val trackPeak: Double? = null,
    val albumPeak: Double? = null,
    val measuredLufs: Double? = null,
    val measuredPeak: Double? = null,
    val analyzedMs: Long = 0,
    val updatedAt: Long = 0
) {
    fun isValidFor(song: Song): Boolean =
        fileSize == song.sizeBytes && dateModified == song.dateModified

    fun tags(): ReplayGainTags? =
        if (trackGainDb != null || albumGainDb != null) {
            ReplayGainTags(trackGainDb, albumGainDb, trackPeak, albumPeak)
        } else null
}

/** v2.13 duplicate-finder partial-content hash cache. */
@Entity(tableName = "partial_hash_cache")
data class PartialHashEntity(
    @PrimaryKey val songId: Long,
    val fileSize: Long = 0,
    val dateModified: Long = 0,
    val hash: String = "",
    val computedAt: Long = 0
) {
    fun isValidFor(song: Song): Boolean =
        hash.isNotBlank() && fileSize == song.sizeBytes &&
            dateModified == song.dateModified
}

/**
 * v2.14 Artist Intelligence index tables. The permanent
 * artists/<id>/profile.json files are the source of truth (they survive
 * uninstall); these tables are a rebuildable local index of them, the
 * same arrangement as the v2.12 metadata index. Every column default
 * below matches MIGRATION_6_7 exactly.
 */
@Entity(tableName = "artists")
data class ArtistEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(defaultValue = "''") val displayName: String = "",
    @ColumnInfo(defaultValue = "''") val sortName: String = "",
    @ColumnInfo(defaultValue = "''") val type: String = "",
    @ColumnInfo(defaultValue = "''") val country: String = "",
    @ColumnInfo(defaultValue = "''") val city: String = "",
    /** not-downloaded | partial | downloaded | manual | update-available | review */
    @ColumnInfo(defaultValue = "'not-downloaded'") val status: String = "not-downloaded",
    @ColumnInfo(defaultValue = "''") val musicBrainzId: String = "",
    @ColumnInfo(defaultValue = "''") val wikidataId: String = "",
    @ColumnInfo(defaultValue = "''") val wikipediaTitle: String = "",
    @ColumnInfo(defaultValue = "''") val wikipediaLang: String = "",
    @ColumnInfo(defaultValue = "''") val portraitFile: String = "",
    @ColumnInfo(defaultValue = "0") val localTrackCount: Int = 0,
    @ColumnInfo(defaultValue = "0") val localAlbumCount: Int = 0,
    @ColumnInfo(defaultValue = "0") val lastUpdatedAt: Long = 0,
    @ColumnInfo(defaultValue = "0") val lastCheckedAt: Long = 0,
    @ColumnInfo(defaultValue = "1") val version: Int = 1,
    /** Full ArtistProfile JSON; lets the index rebuild profiles even if
     *  a permanent file is temporarily unreadable. */
    @ColumnInfo(defaultValue = "''") val profileJson: String = ""
)

@Entity(tableName = "artist_aliases", primaryKeys = ["artistId", "alias"])
data class ArtistAliasEntity(
    val artistId: String,
    val alias: String,
    @ColumnInfo(defaultValue = "''") val normalized: String = ""
)

@Entity(tableName = "artist_biographies")
data class ArtistBiographyEntity(
    @PrimaryKey val artistId: String,
    @ColumnInfo(defaultValue = "''") val biography: String = "",
    @ColumnInfo(defaultValue = "''") val shortBio: String = "",
    @ColumnInfo(defaultValue = "''") val language: String = "",
    @ColumnInfo(defaultValue = "''") val source: String = ""
)

@Entity(tableName = "artist_portraits", primaryKeys = ["artistId", "file"])
data class ArtistPortraitEntity(
    val artistId: String,
    val file: String,
    @ColumnInfo(defaultValue = "0") val isPrimary: Boolean = false,
    @ColumnInfo(defaultValue = "''") val source: String = ""
)

@Entity(tableName = "artist_discography")
data class ArtistDiscographyEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(defaultValue = "''") val artistId: String = "",
    @ColumnInfo(defaultValue = "''") val title: String = "",
    @ColumnInfo(defaultValue = "''") val type: String = "",
    @ColumnInfo(defaultValue = "0") val year: Int = 0,
    @ColumnInfo(defaultValue = "''") val mbid: String = "",
    @ColumnInfo(defaultValue = "''") val localAlbum: String = "",
    @ColumnInfo(defaultValue = "0") val localTrackCount: Int = 0
)

@Entity(tableName = "artist_relationships")
data class ArtistRelationshipEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(defaultValue = "''") val artistId: String = "",
    @ColumnInfo(defaultValue = "''") val relatedName: String = "",
    @ColumnInfo(defaultValue = "''") val relation: String = "",
    @ColumnInfo(defaultValue = "''") val relatedArtistId: String = ""
)

@Entity(tableName = "artist_sources")
data class ArtistSourceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(defaultValue = "''") val artistId: String = "",
    @ColumnInfo(defaultValue = "''") val provider: String = "",
    @ColumnInfo(defaultValue = "''") val url: String = "",
    @ColumnInfo(defaultValue = "''") val license: String = "",
    @ColumnInfo(defaultValue = "''") val attribution: String = "",
    @ColumnInfo(defaultValue = "0") val retrievedAt: Long = 0
)

@Entity(tableName = "artist_profile_versions")
data class ArtistProfileVersionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(defaultValue = "''") val artistId: String = "",
    @ColumnInfo(defaultValue = "1") val version: Int = 1,
    @ColumnInfo(defaultValue = "''") val status: String = "",
    @ColumnInfo(defaultValue = "0") val updatedAt: Long = 0,
    @ColumnInfo(defaultValue = "''") val summary: String = ""
)

@Dao
interface IceDao {
    @Query("SELECT songId FROM favorites")
    suspend fun favoriteIds(): List<Long>

    @Query("SELECT * FROM favorites ORDER BY addedAt ASC")
    suspend fun favorites(): List<FavoriteEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addFavorite(favorite: FavoriteEntity)

    @Query("DELETE FROM favorites WHERE songId = :songId")
    suspend fun removeFavorite(songId: Long)

    @Query("SELECT * FROM playlists ORDER BY name COLLATE NOCASE ASC")
    suspend fun playlists(): List<PlaylistEntity>

    @Insert
    suspend fun createPlaylist(playlist: PlaylistEntity): Long

    @Query("DELETE FROM playlists WHERE id = :playlistId")
    suspend fun deletePlaylist(playlistId: Long)

    @Query("UPDATE playlists SET name = :name WHERE id = :playlistId")
    suspend fun renamePlaylist(playlistId: Long, name: String)

    @Query("UPDATE playlist_songs SET position = :position WHERE playlistId = :playlistId AND songId = :songId")
    suspend fun updatePlaylistPosition(playlistId: Long, songId: Long, position: Int)

    @Query("DELETE FROM playlist_songs WHERE playlistId = :playlistId")
    suspend fun clearPlaylistSongs(playlistId: Long)

    @Query("SELECT * FROM playlist_songs ORDER BY playlistId ASC, position ASC")
    suspend fun playlistSongs(): List<PlaylistSongEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addPlaylistSong(item: PlaylistSongEntity)

    @Query("DELETE FROM playlist_songs WHERE playlistId = :playlistId AND songId = :songId")
    suspend fun removePlaylistSong(playlistId: Long, songId: Long)

    @Query("SELECT COALESCE(MAX(position), -1) FROM playlist_songs WHERE playlistId = :playlistId")
    suspend fun maxPlaylistPosition(playlistId: Long): Int

    @Query("SELECT * FROM lyrics WHERE songId = :songId")
    suspend fun lyrics(songId: Long): LyricsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveLyrics(lyrics: LyricsEntity)

    @Query("DELETE FROM lyrics WHERE songId = :songId")
    suspend fun deleteLyrics(songId: Long)

    @Query("DELETE FROM lyrics")
    suspend fun clearAllLyrics()

    @Query("SELECT COUNT(*) FROM lyrics")
    suspend fun lyricsCount(): Int

    @Query("SELECT * FROM metadata_overrides")
    suspend fun metadataOverrides(): List<MetadataOverrideEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveMetadataOverride(override: MetadataOverrideEntity)

    // ---- ICE Wrapped listening events (v2.9) ----
    @Insert
    suspend fun insertListeningEvent(event: ListeningEventEntity)

    @Query("SELECT * FROM listening_events ORDER BY startedAtMs ASC")
    suspend fun listeningEvents(): List<ListeningEventEntity>

    @Query("SELECT COUNT(*) FROM listening_events")
    suspend fun listeningEventCount(): Int

    @Query("SELECT MIN(startedAtMs) FROM listening_events")
    suspend fun earliestListeningEventMs(): Long?

    @Query("DELETE FROM listening_events")
    suspend fun clearListeningEvents()

    @Query("DELETE FROM listening_events WHERE songId = :songId")
    suspend fun deleteListeningEventsForSong(songId: Long)

    // ---- ICE Sound Search recognition history (v2.11) ----
    @Insert
    suspend fun insertRecognition(entry: RecognitionHistoryEntity): Long

    @Query("SELECT * FROM recognition_history ORDER BY timestampMs DESC")
    suspend fun recognitionHistory(): List<RecognitionHistoryEntity>

    @Query("DELETE FROM recognition_history WHERE id = :id")
    suspend fun deleteRecognition(id: Long)

    @Query("DELETE FROM recognition_history")
    suspend fun clearRecognitionHistory()

    // ---- Permanent metadata index (v2.12) ----
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMetadataIndex(row: MetadataIndexEntity)

    @Query("SELECT * FROM metadata_index")
    suspend fun metadataIndex(): List<MetadataIndexEntity>

    @Query("SELECT * FROM metadata_index WHERE stableKey = :key")
    suspend fun metadataIndexRow(key: String): MetadataIndexEntity?

    @Query("DELETE FROM metadata_index")
    suspend fun clearMetadataIndex()

    @Query("DELETE FROM metadata_index WHERE stableKey = :key")
    suspend fun deleteMetadataIndexRow(key: String)

    @Query("SELECT * FROM lyrics")
    suspend fun allLyrics(): List<LyricsEntity>

    // ---- Loudness + duplicate hash caches (v2.13) ----
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLoudness(row: LoudnessEntity)

    @Query("SELECT * FROM loudness_cache WHERE songId = :songId")
    suspend fun loudness(songId: Long): LoudnessEntity?

    @Query("SELECT * FROM loudness_cache")
    suspend fun allLoudness(): List<LoudnessEntity>

    @Query("DELETE FROM loudness_cache WHERE songId = :songId")
    suspend fun deleteLoudness(songId: Long)

    @Query("DELETE FROM loudness_cache")
    suspend fun clearLoudness()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPartialHash(row: PartialHashEntity)

    @Query("SELECT * FROM partial_hash_cache")
    suspend fun allPartialHashes(): List<PartialHashEntity>

    @Query("SELECT * FROM partial_hash_cache WHERE songId = :songId")
    suspend fun partialHash(songId: Long): PartialHashEntity?

    @Query("DELETE FROM partial_hash_cache WHERE songId = :songId")
    suspend fun deletePartialHash(songId: Long)

    // ---- Artist Intelligence index (v2.14) ----
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertArtist(row: ArtistEntity)

    @Query("SELECT * FROM artists ORDER BY localTrackCount DESC, displayName COLLATE NOCASE ASC")
    suspend fun artists(): List<ArtistEntity>

    @Query("SELECT id FROM artists")
    suspend fun artistIds(): List<String>

    @Query("SELECT * FROM artists WHERE id = :id")
    suspend fun artist(id: String): ArtistEntity?

    @Query("DELETE FROM artists WHERE id = :id")
    suspend fun deleteArtist(id: String)

    @Query("DELETE FROM artists")
    suspend fun clearArtists()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertArtistAliases(rows: List<ArtistAliasEntity>)

    @Query("SELECT * FROM artist_aliases WHERE artistId = :artistId")
    suspend fun artistAliases(artistId: String): List<ArtistAliasEntity>

    @Query("DELETE FROM artist_aliases WHERE artistId = :artistId")
    suspend fun deleteArtistAliases(artistId: String)

    @Query("DELETE FROM artist_aliases")
    suspend fun clearArtistAliases()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertArtistBiography(row: ArtistBiographyEntity)

    @Query("SELECT * FROM artist_biographies WHERE artistId = :artistId")
    suspend fun artistBiography(artistId: String): ArtistBiographyEntity?

    @Query("DELETE FROM artist_biographies WHERE artistId = :artistId")
    suspend fun deleteArtistBiography(artistId: String)

    @Query("DELETE FROM artist_biographies")
    suspend fun clearArtistBiographies()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertArtistPortraits(rows: List<ArtistPortraitEntity>)

    @Query("SELECT * FROM artist_portraits WHERE artistId = :artistId")
    suspend fun artistPortraits(artistId: String): List<ArtistPortraitEntity>

    @Query("DELETE FROM artist_portraits WHERE artistId = :artistId")
    suspend fun deleteArtistPortraits(artistId: String)

    @Query("DELETE FROM artist_portraits")
    suspend fun clearArtistPortraits()

    @Insert
    suspend fun insertArtistDiscography(rows: List<ArtistDiscographyEntity>)

    @Query("SELECT * FROM artist_discography WHERE artistId = :artistId ORDER BY year DESC")
    suspend fun artistDiscography(artistId: String): List<ArtistDiscographyEntity>

    @Query("DELETE FROM artist_discography WHERE artistId = :artistId")
    suspend fun deleteArtistDiscography(artistId: String)

    @Query("DELETE FROM artist_discography")
    suspend fun clearArtistDiscography()

    @Insert
    suspend fun insertArtistRelationships(rows: List<ArtistRelationshipEntity>)

    @Query("SELECT * FROM artist_relationships WHERE artistId = :artistId")
    suspend fun artistRelationships(artistId: String): List<ArtistRelationshipEntity>

    @Query("DELETE FROM artist_relationships WHERE artistId = :artistId")
    suspend fun deleteArtistRelationships(artistId: String)

    @Query("DELETE FROM artist_relationships")
    suspend fun clearArtistRelationships()

    @Insert
    suspend fun insertArtistSources(rows: List<ArtistSourceEntity>)

    @Query("SELECT * FROM artist_sources WHERE artistId = :artistId")
    suspend fun artistSources(artistId: String): List<ArtistSourceEntity>

    @Query("DELETE FROM artist_sources WHERE artistId = :artistId")
    suspend fun deleteArtistSources(artistId: String)

    @Query("DELETE FROM artist_sources")
    suspend fun clearArtistSources()

    @Insert
    suspend fun insertArtistProfileVersion(row: ArtistProfileVersionEntity)

    @Query("SELECT * FROM artist_profile_versions WHERE artistId = :artistId ORDER BY updatedAt DESC")
    suspend fun artistProfileVersions(artistId: String): List<ArtistProfileVersionEntity>

    @Query("DELETE FROM artist_profile_versions WHERE artistId = :artistId")
    suspend fun deleteArtistProfileVersions(artistId: String)

    @Query("DELETE FROM artist_profile_versions")
    suspend fun clearArtistProfileVersions()
}

@Database(
    entities = [
        FavoriteEntity::class,
        PlaylistEntity::class,
        PlaylistSongEntity::class,
        LyricsEntity::class,
        MetadataOverrideEntity::class,
        ListeningEventEntity::class,
        RecognitionHistoryEntity::class,
        MetadataIndexEntity::class,
        LoudnessEntity::class,
        PartialHashEntity::class,
        ArtistEntity::class,
        ArtistAliasEntity::class,
        ArtistBiographyEntity::class,
        ArtistPortraitEntity::class,
        ArtistDiscographyEntity::class,
        ArtistRelationshipEntity::class,
        ArtistSourceEntity::class,
        ArtistProfileVersionEntity::class
    ],
    version = 7,
    exportSchema = false
)
abstract class IceDatabase : RoomDatabase() {
    abstract fun dao(): IceDao

    companion object {
        /** v2.1: lyrics cache metadata. Existing rows are manual lyrics. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE lyrics ADD COLUMN title TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE lyrics ADD COLUMN artist TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE lyrics ADD COLUMN format TEXT NOT NULL DEFAULT 'manual'")
                db.execSQL("ALTER TABLE lyrics ADD COLUMN synced INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE lyrics ADD COLUMN source TEXT NOT NULL DEFAULT 'manual'")
                db.execSQL("ALTER TABLE lyrics ADD COLUMN providerId INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE lyrics ADD COLUMN retrievedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE lyrics ADD COLUMN offsetMs INTEGER NOT NULL DEFAULT 0")
            }
        }
        /** v2.9: ICE Wrapped listening-event recording. Purely additive;
         *  all existing data is preserved. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `listening_events` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`songId` INTEGER NOT NULL, " +
                        "`title` TEXT NOT NULL, " +
                        "`artist` TEXT NOT NULL, " +
                        "`album` TEXT NOT NULL, " +
                        "`genre` TEXT NOT NULL, " +
                        "`startedAtMs` INTEGER NOT NULL, " +
                        "`listenedMs` INTEGER NOT NULL, " +
                        "`trackDurationMs` INTEGER NOT NULL, " +
                        "`sessionId` INTEGER NOT NULL, " +
                        "`playGroupId` INTEGER NOT NULL)"
                )
            }
        }
        /** v2.11: ICE Sound Search recognition history. Purely additive. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `recognition_history` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`title` TEXT NOT NULL, " +
                        "`artist` TEXT NOT NULL, " +
                        "`album` TEXT NOT NULL, " +
                        "`artworkUrl` TEXT, " +
                        "`mode` TEXT NOT NULL, " +
                        "`provider` TEXT NOT NULL, " +
                        "`timestampMs` INTEGER NOT NULL, " +
                        "`confidence` REAL, " +
                        "`externalIdsJson` TEXT NOT NULL, " +
                        "`linksJson` TEXT NOT NULL, " +
                        "`localTrackId` INTEGER)"
                )
            }
        }
        /** v2.12: permanent metadata index. Purely additive; the external
         *  manifest remains the source of truth and can rebuild this table. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `metadata_index` (" +
                        "`stableKey` TEXT NOT NULL, " +
                        "`songId` INTEGER NOT NULL DEFAULT 0, " +
                        "`title` TEXT NOT NULL DEFAULT '', " +
                        "`artist` TEXT NOT NULL DEFAULT '', " +
                        "`album` TEXT NOT NULL DEFAULT '', " +
                        "`artworkFile` TEXT NOT NULL DEFAULT '', " +
                        "`artworkHash` TEXT NOT NULL DEFAULT '', " +
                        "`artworkSource` TEXT NOT NULL DEFAULT '', " +
                        "`artworkWidth` INTEGER NOT NULL DEFAULT 0, " +
                        "`artworkHeight` INTEGER NOT NULL DEFAULT 0, " +
                        "`artworkManual` INTEGER NOT NULL DEFAULT 0, " +
                        "`artworkVersion` INTEGER NOT NULL DEFAULT 0, " +
                        "`lyricsSource` TEXT NOT NULL DEFAULT '', " +
                        "`lyricsEdited` INTEGER NOT NULL DEFAULT 0, " +
                        "`storageRef` TEXT NOT NULL DEFAULT '', " +
                        "`lastVerifiedAt` INTEGER NOT NULL DEFAULT 0, " +
                        "`lastArtworkCheckAt` INTEGER NOT NULL DEFAULT 0, " +
                        "`updatedAt` INTEGER NOT NULL DEFAULT 0, " +
                        "PRIMARY KEY(`stableKey`))"
                )
            }
        }
        /** v2.13: loudness + duplicate-hash caches. Purely additive. */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `loudness_cache` (" +
                        "`songId` INTEGER NOT NULL, " +
                        "`fileSize` INTEGER NOT NULL DEFAULT 0, " +
                        "`dateModified` INTEGER NOT NULL DEFAULT 0, " +
                        "`source` TEXT NOT NULL DEFAULT 'none', " +
                        "`trackGainDb` REAL, " +
                        "`albumGainDb` REAL, " +
                        "`trackPeak` REAL, " +
                        "`albumPeak` REAL, " +
                        "`measuredLufs` REAL, " +
                        "`measuredPeak` REAL, " +
                        "`analyzedMs` INTEGER NOT NULL DEFAULT 0, " +
                        "`updatedAt` INTEGER NOT NULL DEFAULT 0, " +
                        "PRIMARY KEY(`songId`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `partial_hash_cache` (" +
                        "`songId` INTEGER NOT NULL, " +
                        "`fileSize` INTEGER NOT NULL DEFAULT 0, " +
                        "`dateModified` INTEGER NOT NULL DEFAULT 0, " +
                        "`hash` TEXT NOT NULL DEFAULT '', " +
                        "`computedAt` INTEGER NOT NULL DEFAULT 0, " +
                        "PRIMARY KEY(`songId`))"
                )
            }
        }
        /** v2.14: Artist Intelligence index tables. Purely additive; the
         *  permanent artists/<id>/profile.json files remain the source of
         *  truth and can rebuild every table here. Column defaults match
         *  the entity @ColumnInfo defaults exactly. */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `artists` (" +
                        "`id` TEXT NOT NULL, " +
                        "`displayName` TEXT NOT NULL DEFAULT '', " +
                        "`sortName` TEXT NOT NULL DEFAULT '', " +
                        "`type` TEXT NOT NULL DEFAULT '', " +
                        "`country` TEXT NOT NULL DEFAULT '', " +
                        "`city` TEXT NOT NULL DEFAULT '', " +
                        "`status` TEXT NOT NULL DEFAULT 'not-downloaded', " +
                        "`musicBrainzId` TEXT NOT NULL DEFAULT '', " +
                        "`wikidataId` TEXT NOT NULL DEFAULT '', " +
                        "`wikipediaTitle` TEXT NOT NULL DEFAULT '', " +
                        "`wikipediaLang` TEXT NOT NULL DEFAULT '', " +
                        "`portraitFile` TEXT NOT NULL DEFAULT '', " +
                        "`localTrackCount` INTEGER NOT NULL DEFAULT 0, " +
                        "`localAlbumCount` INTEGER NOT NULL DEFAULT 0, " +
                        "`lastUpdatedAt` INTEGER NOT NULL DEFAULT 0, " +
                        "`lastCheckedAt` INTEGER NOT NULL DEFAULT 0, " +
                        "`version` INTEGER NOT NULL DEFAULT 1, " +
                        "`profileJson` TEXT NOT NULL DEFAULT '', " +
                        "PRIMARY KEY(`id`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `artist_aliases` (" +
                        "`artistId` TEXT NOT NULL, " +
                        "`alias` TEXT NOT NULL, " +
                        "`normalized` TEXT NOT NULL DEFAULT '', " +
                        "PRIMARY KEY(`artistId`, `alias`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `artist_biographies` (" +
                        "`artistId` TEXT NOT NULL, " +
                        "`biography` TEXT NOT NULL DEFAULT '', " +
                        "`shortBio` TEXT NOT NULL DEFAULT '', " +
                        "`language` TEXT NOT NULL DEFAULT '', " +
                        "`source` TEXT NOT NULL DEFAULT '', " +
                        "PRIMARY KEY(`artistId`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `artist_portraits` (" +
                        "`artistId` TEXT NOT NULL, " +
                        "`file` TEXT NOT NULL, " +
                        "`isPrimary` INTEGER NOT NULL DEFAULT 0, " +
                        "`source` TEXT NOT NULL DEFAULT '', " +
                        "PRIMARY KEY(`artistId`, `file`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `artist_discography` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`artistId` TEXT NOT NULL DEFAULT '', " +
                        "`title` TEXT NOT NULL DEFAULT '', " +
                        "`type` TEXT NOT NULL DEFAULT '', " +
                        "`year` INTEGER NOT NULL DEFAULT 0, " +
                        "`mbid` TEXT NOT NULL DEFAULT '', " +
                        "`localAlbum` TEXT NOT NULL DEFAULT '', " +
                        "`localTrackCount` INTEGER NOT NULL DEFAULT 0)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `artist_relationships` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`artistId` TEXT NOT NULL DEFAULT '', " +
                        "`relatedName` TEXT NOT NULL DEFAULT '', " +
                        "`relation` TEXT NOT NULL DEFAULT '', " +
                        "`relatedArtistId` TEXT NOT NULL DEFAULT '')"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `artist_sources` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`artistId` TEXT NOT NULL DEFAULT '', " +
                        "`provider` TEXT NOT NULL DEFAULT '', " +
                        "`url` TEXT NOT NULL DEFAULT '', " +
                        "`license` TEXT NOT NULL DEFAULT '', " +
                        "`attribution` TEXT NOT NULL DEFAULT '', " +
                        "`retrievedAt` INTEGER NOT NULL DEFAULT 0)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `artist_profile_versions` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`artistId` TEXT NOT NULL DEFAULT '', " +
                        "`version` INTEGER NOT NULL DEFAULT 1, " +
                        "`status` TEXT NOT NULL DEFAULT '', " +
                        "`updatedAt` INTEGER NOT NULL DEFAULT 0, " +
                        "`summary` TEXT NOT NULL DEFAULT '')"
                )
            }
        }
        @Volatile private var instance: IceDatabase? = null
        fun get(context: Context): IceDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                IceDatabase::class.java,
                "ice.db"
            ).addMigrations(
                MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5,
                MIGRATION_5_6, MIGRATION_6_7
            )
                // No destructive fallback: user data must never be wiped
                // by a migration gap (v2.12 preservation requirement).
                .build().also { instance = it }
        }
    }
}

object IcePrefs {
    private fun prefs(context: Context) =
        context.getSharedPreferences("ice", Context.MODE_PRIVATE)

    fun crossfadeSeconds(context: Context): Int = prefs(context).getInt("crossfade", 0)

    /**
     * Crossfade and gapless are mutually exclusive (see [GaplessLogic]):
     * turning crossfade on turns gapless off, and vice versa.
     */
    fun setCrossfadeSeconds(context: Context, seconds: Int) {
        val next = GaplessLogic.setCrossfade(
            GaplessLogic.State(gapless(context), crossfadeSeconds(context)), seconds
        )
        prefs(context).edit()
            .putInt("crossfade", next.crossfadeSeconds)
            .putBoolean("gapless", next.gapless)
            .apply()
    }

    /** Gapless timeline playback (v2.13). Default on when no crossfade. */
    fun gapless(context: Context): Boolean =
        prefs(context).getBoolean("gapless", true) && crossfadeSeconds(context) == 0

    fun setGapless(context: Context, enabled: Boolean) {
        val next = GaplessLogic.setGapless(
            GaplessLogic.State(gapless(context), crossfadeSeconds(context)), enabled
        )
        prefs(context).edit()
            .putBoolean("gapless", next.gapless)
            .putInt("crossfade", next.crossfadeSeconds)
            .apply()
    }

    // ---- Loudness / ReplayGain (v2.13) ----
    fun loudnessMode(context: Context): LoudnessMode =
        LoudnessMode.fromId(prefs(context).getString("loudness_mode", "off"))

    fun setLoudnessMode(context: Context, mode: LoudnessMode) =
        prefs(context).edit().putString("loudness_mode", mode.id).apply()

    fun loudnessPreampDb(context: Context): Float =
        prefs(context).getFloat("loudness_preamp_db", 0f)
            .coerceIn(LoudnessMath.MIN_PREAMP_DB.toFloat(), LoudnessMath.MAX_PREAMP_DB.toFloat())

    fun setLoudnessPreampDb(context: Context, value: Float) =
        prefs(context).edit().putFloat(
            "loudness_preamp_db",
            value.coerceIn(
                LoudnessMath.MIN_PREAMP_DB.toFloat(),
                LoudnessMath.MAX_PREAMP_DB.toFloat()
            )
        ).apply()

    // ---- Library filters (v2.13) ----
    fun libraryFilters(context: Context): LibraryFilterSettings {
        val p = prefs(context)
        return LibraryFilterSettings(
            excludedFolders = p.getStringSet("filter_excluded_folders", emptySet())
                ?: emptySet(),
            minDurationSec = p.getInt("filter_min_duration_sec", 0),
            excludeNonMusic = p.getBoolean("filter_exclude_non_music", true)
        ).sanitized()
    }

    fun setLibraryFilters(context: Context, settings: LibraryFilterSettings) {
        val s = settings.sanitized()
        prefs(context).edit()
            .putStringSet("filter_excluded_folders", s.excludedFolders)
            .putInt("filter_min_duration_sec", s.minDurationSec)
            .putBoolean("filter_exclude_non_music", s.excludeNonMusic)
            .apply()
    }

    /**
     * Duplicate merge: add the copies' play counts into the keeper and
     * point recent-history entries at the keeper. Counts are summed,
     * never double-counted for the keeper itself.
     */
    @Synchronized
    fun mergePlayCounts(context: Context, keeperId: Long, copyIds: List<Long>) {
        val copies = copyIds.filter { it != keeperId }.toSet()
        if (copies.isEmpty()) return
        val counts = playCounts(context).toMutableMap()
        var merged = counts[keeperId] ?: 0
        for (id in copies) {
            merged += counts.remove(id) ?: 0
        }
        if (merged > 0) counts[keeperId] = merged
        val history = historyIds(context)
            .map { if (it in copies) keeperId else it }
            .distinct().take(80)
        val trimmed = counts.entries.sortedByDescending { it.value }.take(500)
        prefs(context).edit()
            .putString("play_counts", trimmed.joinToString(",") { "${it.key}:${it.value}" })
            .putString("history_ids", history.joinToString(","))
            .apply()
    }

    fun sleepTimerEnd(context: Context): Long = prefs(context).getLong("sleep_end", 0L)
    fun setSleepTimerEnd(context: Context, end: Long) =
        prefs(context).edit().putLong("sleep_end", end).apply()

    fun setNowPlaying(context: Context, title: String, artist: String, playing: Boolean) =
        prefs(context).edit()
            .putString("widget_title", title)
            .putString("widget_artist", artist)
            .putBoolean("widget_playing", playing)
            .apply()

    fun widgetTitle(context: Context): String =
        prefs(context).getString("widget_title", "Nothing playing") ?: "Nothing playing"
    fun widgetArtist(context: Context): String =
        prefs(context).getString("widget_artist", "Tap play to resume") ?: "Tap play to resume"
    fun widgetPlaying(context: Context): Boolean = prefs(context).getBoolean("widget_playing", false)

    fun saveQueue(context: Context, songIds: List<Long>, index: Int) =
        prefs(context).edit()
            .putString("queue_ids", songIds.joinToString(","))
            .putInt("queue_index", index)
            .apply()

    fun queueIds(context: Context): List<Long> =
        prefs(context).getString("queue_ids", "")
            ?.split(",")?.mapNotNull { it.toLongOrNull() } ?: emptyList()

    fun queueIndex(context: Context): Int = prefs(context).getInt("queue_index", 0)

    fun shuffle(context: Context): Boolean = prefs(context).getBoolean("shuffle", false)
    fun setShuffle(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("shuffle", value).apply()

    fun repeatMode(context: Context): Int = prefs(context).getInt("repeat", 0)
    fun setRepeatMode(context: Context, value: Int) =
        prefs(context).edit().putInt("repeat", value).apply()

    // ---- Appearance (v2 theme engine) ----
    fun themeId(context: Context): String = prefs(context).getString("theme_id", "midnight") ?: "midnight"
    fun setThemeId(context: Context, value: String) = prefs(context).edit().putString("theme_id", value).apply()

    /** 0 = theme default accent. */
    fun accentColor(context: Context): Long = prefs(context).getLong("accent_color", 0L)
    fun setAccentColor(context: Context, value: Long) = prefs(context).edit().putLong("accent_color", value).apply()

    fun glassIntensity(context: Context): Float = prefs(context).getFloat("glass_intensity", 0.65f)
    fun setGlassIntensity(context: Context, value: Float) =
        prefs(context).edit().putFloat("glass_intensity", value.coerceIn(0f, 1f)).apply()

    fun cornerScale(context: Context): Float = prefs(context).getFloat("corner_scale", 1f)
    fun setCornerScale(context: Context, value: Float) =
        prefs(context).edit().putFloat("corner_scale", value.coerceIn(0.4f, 1.6f)).apply()

    fun dynamicColor(context: Context): Boolean = prefs(context).getBoolean("dynamic_color", true)
    fun setDynamicColor(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("dynamic_color", value).apply()

    // ---- Glass backdrop / ambient (original glass restored v2.3) ----
    fun glassBlur(context: Context): Float = prefs(context).getFloat("glass_blur", 0.7f)
    fun setGlassBlur(context: Context, v: Float) = prefs(context).edit().putFloat("glass_blur", v.coerceIn(0f, 1f)).apply()
    fun glassAnimation(context: Context): Float = prefs(context).getFloat("glass_animation", 0.7f)
    fun setGlassAnimation(context: Context, v: Float) = prefs(context).edit().putFloat("glass_animation", v.coerceIn(0f, 1f)).apply()
    fun glassPerformance(context: Context): String = prefs(context).getString("glass_performance", "balanced") ?: "balanced"
    fun setGlassPerformance(context: Context, v: String) = prefs(context).edit().putString("glass_performance", v).apply()
    fun reduceAnimations(context: Context): Boolean = prefs(context).getBoolean("reduce_animations", false)
    fun setReduceAnimations(context: Context, v: Boolean) = prefs(context).edit().putBoolean("reduce_animations", v).apply()

    // ---- Album artwork discovery (v2.2) ----
    fun artworkDiscovery(context: Context): Boolean = prefs(context).getBoolean("artwork_discovery", true)
    fun setArtworkDiscovery(context: Context, v: Boolean) = prefs(context).edit().putBoolean("artwork_discovery", v).apply()
    fun artworkAutoDownload(context: Context): Boolean = prefs(context).getBoolean("artwork_auto_download", false)
    fun setArtworkAutoDownload(context: Context, v: Boolean) = prefs(context).edit().putBoolean("artwork_auto_download", v).apply()
    fun artworkWifiOnly(context: Context): Boolean = prefs(context).getBoolean("artwork_wifi_only", false)
    fun setArtworkWifiOnly(context: Context, v: Boolean) = prefs(context).edit().putBoolean("artwork_wifi_only", v).apply()
    /** "saver" (300px) | "standard" (600px) | "high" (1200px) */
    fun artworkQuality(context: Context): String = prefs(context).getString("artwork_quality", "standard") ?: "standard"
    fun setArtworkQuality(context: Context, v: String) = prefs(context).edit().putString("artwork_quality", v).apply()

    /** Global custom default artwork config (v2.8), serialized; see
     *  GlobalArtworkConfig. The image itself lives in app storage. */
    fun globalArtworkConfig(context: Context): String? =
        prefs(context).getString("global_artwork_config", null)
    fun setGlobalArtworkConfig(context: Context, v: String) =
        prefs(context).edit().putString("global_artwork_config", v).apply()

    // ---- Now Playing (v2.2) ----
    fun nowPlayingLayout(context: Context): String = prefs(context).getString("np_layout", "liquid_glass") ?: "liquid_glass"
    fun setNowPlayingLayout(context: Context, v: String) = prefs(context).edit().putString("np_layout", v).apply()
    fun npDynamicBackground(context: Context): Boolean = prefs(context).getBoolean("np_dynamic_bg", true)
    fun setNpDynamicBackground(context: Context, v: Boolean) = prefs(context).edit().putBoolean("np_dynamic_bg", v).apply()
    fun npAnimatedArtwork(context: Context): Boolean = prefs(context).getBoolean("np_animated_art", true)
    fun setNpAnimatedArtwork(context: Context, v: Boolean) = prefs(context).edit().putBoolean("np_animated_art", v).apply()
    fun npAmbientColor(context: Context): Boolean = prefs(context).getBoolean("np_ambient", true)
    fun setNpAmbientColor(context: Context, v: Boolean) = prefs(context).edit().putBoolean("np_ambient", v).apply()
    fun npTransitions(context: Context): Boolean = prefs(context).getBoolean("np_transitions", true)
    fun setNpTransitions(context: Context, v: Boolean) = prefs(context).edit().putBoolean("np_transitions", v).apply()

    fun albumGrid(context: Context): Boolean = prefs(context).getBoolean("album_grid", true)
    fun setAlbumGrid(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("album_grid", value).apply()

    fun sortMode(context: Context): String = prefs(context).getString("sort_mode", "Title") ?: "Title"
    fun setSortMode(context: Context, value: String) = prefs(context).edit().putString("sort_mode", value).apply()

    fun lyricsTextScale(context: Context): Float = prefs(context).getFloat("lyrics_scale", 1f)
    fun setLyricsTextScale(context: Context, value: Float) =
        prefs(context).edit().putFloat("lyrics_scale", value.coerceIn(0.8f, 1.6f)).apply()

    // ---- Lyrics (v2.1 automated discovery) ----
    fun lyricsAutoSearch(context: Context): Boolean = prefs(context).getBoolean("lyrics_auto_search", true)
    fun setLyricsAutoSearch(context: Context, v: Boolean) = prefs(context).edit().putBoolean("lyrics_auto_search", v).apply()
    fun lyricsAutoDownload(context: Context): Boolean = prefs(context).getBoolean("lyrics_auto_download", false)
    fun setLyricsAutoDownload(context: Context, v: Boolean) = prefs(context).edit().putBoolean("lyrics_auto_download", v).apply()
    fun lyricsPreferSynced(context: Context): Boolean = prefs(context).getBoolean("lyrics_prefer_synced", true)
    fun setLyricsPreferSynced(context: Context, v: Boolean) = prefs(context).edit().putBoolean("lyrics_prefer_synced", v).apply()
    fun lyricsWifiOnly(context: Context): Boolean = prefs(context).getBoolean("lyrics_wifi_only", false)
    fun setLyricsWifiOnly(context: Context, v: Boolean) = prefs(context).edit().putBoolean("lyrics_wifi_only", v).apply()
    /** v2.14.1: download lyrics for the whole library automatically
     *  (default on, per Pro request; respects auto-search + Wi-Fi-only). */
    fun lyricsBulkAuto(context: Context): Boolean = prefs(context).getBoolean("lyrics_bulk_auto", false)
    fun setLyricsBulkAuto(context: Context, v: Boolean) = prefs(context).edit().putBoolean("lyrics_bulk_auto", v).apply()
    fun lyricsNotification(context: Context): Boolean = prefs(context).getBoolean("lyrics_notification", false)
    fun setLyricsNotification(context: Context, v: Boolean) = prefs(context).edit().putBoolean("lyrics_notification", v).apply()
    fun lyricsOverlay(context: Context): Boolean = prefs(context).getBoolean("lyrics_overlay", false)
    fun setLyricsOverlay(context: Context, v: Boolean) = prefs(context).edit().putBoolean("lyrics_overlay", v).apply()
    fun lyricsOverlayAlpha(context: Context): Float = prefs(context).getFloat("lyrics_overlay_alpha", 0.85f)
    fun setLyricsOverlayAlpha(context: Context, v: Float) = prefs(context).edit().putFloat("lyrics_overlay_alpha", v.coerceIn(0.3f, 1f)).apply()
    fun lyricsOverlayFontSp(context: Context): Float = prefs(context).getFloat("lyrics_overlay_font", 18f)
    fun setLyricsOverlayFontSp(context: Context, v: Float) = prefs(context).edit().putFloat("lyrics_overlay_font", v.coerceIn(12f, 30f)).apply()
    /** "center" or "start" */
    fun lyricsAlignment(context: Context): String = prefs(context).getString("lyrics_alignment", "center") ?: "center"
    fun setLyricsAlignment(context: Context, v: String) = prefs(context).edit().putString("lyrics_alignment", v).apply()
    fun lyricsGlobalOffsetMs(context: Context): Long = prefs(context).getLong("lyrics_global_offset", 0L)
    fun setLyricsGlobalOffsetMs(context: Context, v: Long) = prefs(context).edit().putLong("lyrics_global_offset", v.coerceIn(-10_000L, 10_000L)).apply()
    /** "auto" (LRCLIB then local) or "local" (local .lrc/manual first) */
    fun lyricsProviderPref(context: Context): String = prefs(context).getString("lyrics_provider", "auto") ?: "auto"
    fun setLyricsProviderPref(context: Context, v: String) = prefs(context).edit().putString("lyrics_provider", v).apply()

    // ---- Lyrics transliteration / translation (v2.13) ----
    /** "original" | "transliteration" | "translation" */
    fun lyricsDisplayMode(context: Context): String =
        prefs(context).getString("lyrics_display_mode", "original") ?: "original"
    fun setLyricsDisplayMode(context: Context, v: String) =
        prefs(context).edit().putString("lyrics_display_mode", v).apply()
    /** Explicit consent before any lyric text is sent to MyMemory. */
    fun lyricsTranslationConsent(context: Context): Boolean =
        prefs(context).getBoolean("lyrics_translation_consent", false)
    fun setLyricsTranslationConsent(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean("lyrics_translation_consent", v).apply()
    /** Optional email sent only to MyMemory (raises its free quota).
     *  Excluded from the permanent manifest settings snapshot. */
    fun lyricsTranslationEmail(context: Context): String =
        prefs(context).getString("lyrics_translation_email", "") ?: ""
    fun setLyricsTranslationEmail(context: Context, v: String) =
        prefs(context).edit().putString("lyrics_translation_email", v.trim()).apply()

    /** Negative cache: "timestamp:kind" per song so failures are not retried constantly. */
    fun lyricsFailure(context: Context, songId: Long): Pair<Long, String>? {
        val raw = prefs(context).getString("lyrics_fail_$songId", null) ?: return null
        val parts = raw.split(":", limit = 2)
        val ts = parts.getOrNull(0)?.toLongOrNull() ?: return null
        return ts to (parts.getOrNull(1) ?: "error")
    }
    fun setLyricsFailure(context: Context, songId: Long, kind: String) =
        prefs(context).edit().putString("lyrics_fail_$songId", "${System.currentTimeMillis()}:$kind").apply()
    fun clearLyricsFailure(context: Context, songId: Long) =
        prefs(context).edit().remove("lyrics_fail_$songId").apply()
    fun clearAllLyricsFailures(context: Context) {
        val editor = prefs(context).edit()
        prefs(context).all.keys.filter { it.startsWith("lyrics_fail_") }.forEach { editor.remove(it) }
        editor.apply()
    }

    fun playbackSpeed(context: Context): Float = prefs(context).getFloat("playback_speed", 1f)
    fun setPlaybackSpeed(context: Context, value: Float) =
        prefs(context).edit().putFloat("playback_speed", value.coerceIn(0.5f, 2f)).apply()

    // ---- Audio effects persistence ----
    fun eqEnabled(context: Context): Boolean = prefs(context).getBoolean("eq_enabled", true)
    fun setEqEnabled(context: Context, value: Boolean) = prefs(context).edit().putBoolean("eq_enabled", value).apply()
    fun bassStrength(context: Context): Int = prefs(context).getInt("bass_strength", 250)
    fun setBassStrength(context: Context, value: Int) =
        prefs(context).edit().putInt("bass_strength", value.coerceIn(0, 1000)).apply()
    fun virtualizerStrength(context: Context): Int = prefs(context).getInt("virtualizer_strength", 0)
    fun setVirtualizerStrength(context: Context, value: Int) =
        prefs(context).edit().putInt("virtualizer_strength", value.coerceIn(0, 1000)).apply()

    fun eqGraph(context: Context): Boolean = prefs(context).getBoolean("eq_graph", false)
    fun setEqGraph(context: Context, v: Boolean) = prefs(context).edit().putBoolean("eq_graph", v).apply()

    // ---- Slider Studio + dynamic album colors (v2.7, prefs only) ----
    fun sliderStudioState(context: Context): SliderStudioState = SliderStudioState(
        playback = SliderConfig.parse(prefs(context).getString("slider_playback", null)),
        equalizer = SliderConfig.parse(prefs(context).getString("slider_equalizer", null)),
        general = SliderConfig.parse(prefs(context).getString("slider_general", null)),
        dynamic = DynamicColorSettings.parse(prefs(context).getString("dynamic_album_colors", null))
    )

    fun setSliderStudioState(context: Context, state: SliderStudioState) =
        prefs(context).edit()
            .putString("slider_playback", state.playback.serialize())
            .putString("slider_equalizer", state.equalizer.serialize())
            .putString("slider_general", state.general.serialize())
            .putString("dynamic_album_colors", state.dynamic.serialize())
            .apply()

    /** Persisted palette cache: "key=dominant,secondary,accent,bg,highlight" lines, capped. */
    fun cachedPalette(context: Context, key: String): AlbumPalette? {
        val raw = prefs(context).getString("palette_cache", "") ?: return null
        for (line in raw.split('\n')) {
            val eq = line.indexOf('=')
            if (eq > 0 && line.substring(0, eq) == key) {
                return AlbumPalette.parse(line.substring(eq + 1))
            }
        }
        return null
    }

    fun cachePalette(context: Context, key: String, palette: AlbumPalette) {
        val existing = (prefs(context).getString("palette_cache", "") ?: "")
            .split('\n').filter { it.isNotBlank() && !it.startsWith("$key=") }
        val lines = (listOf("$key=${palette.serialize()}") + existing).take(60)
        prefs(context).edit().putString("palette_cache", lines.joinToString("\n")).apply()
    }

    fun lockedPalette(context: Context): AlbumPalette? =
        AlbumPalette.parse(prefs(context).getString("locked_palette", null))

    fun setLockedPalette(context: Context, palette: AlbumPalette?) =
        prefs(context).edit()
            .putString("locked_palette", palette?.serialize())
            .apply()

    /** Last resolved dynamic accent (ARGB) for widget accents; 0 = none. */
    fun dynamicAccentArgb(context: Context): Int = prefs(context).getInt("dynamic_accent_argb", 0)
    fun setDynamicAccentArgb(context: Context, argb: Int) =
        prefs(context).edit().putInt("dynamic_accent_argb", argb).apply()

    // ---- Listening history & play counts (prefs-based; Room data untouched) ----
    fun historyIds(context: Context): List<Long> =
        prefs(context).getString("history_ids", "")
            ?.split(",")?.mapNotNull { it.toLongOrNull() } ?: emptyList()

    fun playCounts(context: Context): Map<Long, Int> =
        prefs(context).getString("play_counts", "")
            ?.split(",")?.mapNotNull { entry ->
                val parts = entry.split(":")
                val id = parts.getOrNull(0)?.toLongOrNull()
                val count = parts.getOrNull(1)?.toIntOrNull()
                if (id != null && count != null) id to count else null
            }?.toMap() ?: emptyMap()

    @Synchronized
    fun recordPlay(context: Context, songId: Long) {
        val history = (listOf(songId) + historyIds(context).filter { it != songId }).take(80)
        val counts = playCounts(context).toMutableMap()
        counts[songId] = (counts[songId] ?: 0) + 1
        // Keep the counts map bounded to the 500 most played entries.
        val trimmed = counts.entries.sortedByDescending { it.value }.take(500)
        prefs(context).edit()
            .putString("history_ids", history.joinToString(","))
            .putString("play_counts", trimmed.joinToString(",") { "${it.key}:${it.value}" })
            .apply()
    }

    // ---- Recent searches ----
    fun recentSearches(context: Context): List<String> =
        prefs(context).getString("recent_searches", "")
            ?.split("\n")?.filter { it.isNotBlank() } ?: emptyList()

    fun addRecentSearch(context: Context, query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        val updated = (listOf(q) + recentSearches(context).filter { !it.equals(q, ignoreCase = true) }).take(10)
        prefs(context).edit().putString("recent_searches", updated.joinToString("\n")).apply()
    }

    fun clearRecentSearches(context: Context) =
        prefs(context).edit().remove("recent_searches").apply()

    // ---- BLACK & WHITE variant (v2.3) ----
    fun bwVariant(context: Context): String = prefs(context).getString("bw_variant", "balanced") ?: "balanced"
    fun setBwVariant(context: Context, v: String) = prefs(context).edit().putString("bw_variant", v).apply()

    // ---- Music discovery & downloads (v2.3) ----
    fun discoverySearches(context: Context): List<String> =
        prefs(context).getString("discovery_searches", "")?.split("\n")?.filter { it.isNotBlank() } ?: emptyList()
    fun addDiscoverySearch(context: Context, query: String) {
        val q = query.trim(); if (q.isEmpty()) return
        val updated = (listOf(q) + discoverySearches(context).filter { !it.equals(q, true) }).take(12)
        prefs(context).edit().putString("discovery_searches", updated.joinToString("\n")).apply()
    }
    fun clearDiscoverySearches(context: Context) = prefs(context).edit().remove("discovery_searches").apply()
    fun downloadWifiOnly(context: Context): Boolean = prefs(context).getBoolean("dl_wifi_only", false)
    fun setDownloadWifiOnly(context: Context, v: Boolean) = prefs(context).edit().putBoolean("dl_wifi_only", v).apply()
    fun downloadLimit(context: Context): Int = prefs(context).getInt("dl_limit", 2).coerceIn(1, 4)
    fun setDownloadLimit(context: Context, v: Int) = prefs(context).edit().putInt("dl_limit", v.coerceIn(1, 4)).apply()
    /** "public" = Music/ICE shared folder, "app" = ICE app folder. */
    fun downloadLocation(context: Context): String = prefs(context).getString("dl_location", "public") ?: "public"
    fun setDownloadLocation(context: Context, v: String) = prefs(context).edit().putString("dl_location", v).apply()
    fun downloadAutoAdd(context: Context): Boolean = prefs(context).getBoolean("dl_auto_add", true)
    fun setDownloadAutoAdd(context: Context, v: Boolean) = prefs(context).edit().putBoolean("dl_auto_add", v).apply()
    fun downloadNotifications(context: Context): Boolean = prefs(context).getBoolean("dl_notifications", true)
    fun setDownloadNotifications(context: Context, v: Boolean) = prefs(context).edit().putBoolean("dl_notifications", v).apply()

    // ---- Universal importer (v2.4) ----
    /** Optional user-supplied YouTube Data API v3 key. Never logged. */
    fun youtubeApiKey(context: Context): String =
        prefs(context).getString("yt_api_key", "")?.trim().orEmpty()
    fun setYoutubeApiKey(context: Context, v: String) =
        prefs(context).edit().putString("yt_api_key", v.trim()).apply()
    fun importHistory(context: Context): List<String> =
        prefs(context).getString("import_history", "")?.split("\n")?.filter { it.isNotBlank() }
            ?: emptyList()
    fun addImportHistory(context: Context, entry: String) {
        val e = entry.trim(); if (e.isEmpty()) return
        val updated = (listOf(e) + importHistory(context).filter { !it.equals(e, true) }).take(15)
        prefs(context).edit().putString("import_history", updated.joinToString("\n")).apply()
    }
    fun clearImportHistory(context: Context) =
        prefs(context).edit().remove("import_history").apply()

    // ---- Home-screen widgets (v2.5) ----
    /**
     * Last-played snapshot so widgets render correctly after a restart or
     * process death, before the playback service starts again.
     */
    fun saveWidgetSnapshot(context: Context, snapshot: WidgetSnapshot) =
        prefs(context).edit()
            .putLong("ws_song_id", snapshot.songId)
            .putString("ws_title", snapshot.title)
            .putString("ws_artist", snapshot.artist)
            .putString("ws_album", snapshot.album)
            .putBoolean("ws_playing", snapshot.playing)
            .putLong("ws_position", snapshot.positionMs)
            .putLong("ws_duration", snapshot.durationMs)
            .putString("ws_artwork_uri", snapshot.artworkUri)
            .putString("ws_path", snapshot.path)
            .putBoolean("ws_favorite", snapshot.favorite)
            .putBoolean("ws_shuffle", snapshot.shuffle)
            .putInt("ws_repeat", snapshot.repeatMode)
            .putLong("ws_updated_at", snapshot.updatedAt)
            .apply()

    fun widgetSnapshot(context: Context): WidgetSnapshot {
        val p = prefs(context)
        return WidgetSnapshot(
            songId = p.getLong("ws_song_id", -1L),
            title = p.getString("ws_title", null) ?: widgetTitle(context),
            artist = p.getString("ws_artist", null) ?: widgetArtist(context),
            album = p.getString("ws_album", "") ?: "",
            playing = p.getBoolean("ws_playing", false),
            positionMs = p.getLong("ws_position", 0L),
            durationMs = p.getLong("ws_duration", 0L),
            artworkUri = p.getString("ws_artwork_uri", null),
            path = p.getString("ws_path", null),
            favorite = p.getBoolean("ws_favorite", false),
            shuffle = p.getBoolean("ws_shuffle", shuffle(context)),
            repeatMode = p.getInt("ws_repeat", repeatMode(context)),
            updatedAt = p.getLong("ws_updated_at", 0L)
        )
    }

    /** Per-widget options; falls back to the global widget defaults. */
    fun widgetConfig(context: Context, appWidgetId: Int): WidgetConfig {
        val raw = prefs(context).getString("widget_cfg_$appWidgetId", null)
        return if (raw != null) WidgetConfig.parse(raw) else widgetDefaultConfig(context)
    }

    fun setWidgetConfig(context: Context, appWidgetId: Int, config: WidgetConfig) =
        prefs(context).edit().putString("widget_cfg_$appWidgetId", config.serialize()).apply()

    fun removeWidgetConfig(context: Context, appWidgetId: Int) =
        prefs(context).edit().remove("widget_cfg_$appWidgetId").apply()

    fun widgetDefaultConfig(context: Context): WidgetConfig =
        WidgetConfig.parse(prefs(context).getString("widget_cfg_default", null))

    fun setWidgetDefaultConfig(context: Context, config: WidgetConfig) =
        prefs(context).edit().putString("widget_cfg_default", config.serialize()).apply()

    // ---- Lyrics-only widget (v2.10) ----
    /**
     * Global lyrics-only defaults, edited from Settings. Stored as a full
     * [WidgetConfig]; only its lyrics-only fields (plus style preset) are
     * meaningful. Placed widgets without their own config follow these.
     */
    fun lyricsOnlyWidgetDefaultConfig(context: Context): WidgetConfig =
        WidgetConfig.parse(prefs(context).getString("widget_cfg_lyrics_only_default", null))

    fun setLyricsOnlyWidgetDefaultConfig(context: Context, config: WidgetConfig) =
        prefs(context).edit()
            .putString("widget_cfg_lyrics_only_default", config.serialize()).apply()

    /** Per-widget lyrics-only config, falling back to the global defaults. */
    fun lyricsOnlyWidgetConfig(context: Context, appWidgetId: Int): WidgetConfig {
        val raw = prefs(context).getString("widget_cfg_$appWidgetId", null)
        return if (raw != null) WidgetConfig.parse(raw)
        else lyricsOnlyWidgetDefaultConfig(context)
    }

    /** Last shown lyrics-only lines, restored after reboot/process death. */
    fun saveLyricsOnlySnapshot(context: Context, snapshot: LyricsOnlySnapshot) =
        prefs(context).edit()
            .putLong("lo_song_id", snapshot.songId)
            .putString("lo_prev", snapshot.previous)
            .putString("lo_cur", snapshot.current)
            .putString("lo_next", snapshot.next)
            .putInt("lo_index", snapshot.index)
            .apply()

    fun lyricsOnlySnapshot(context: Context): LyricsOnlySnapshot {
        val p = prefs(context)
        return LyricsOnlySnapshot(
            songId = p.getLong("lo_song_id", -1L),
            previous = p.getString("lo_prev", null),
            current = p.getString("lo_cur", null),
            next = p.getString("lo_next", null),
            index = p.getInt("lo_index", -1)
        )
    }

    /** Named Liquid Crystal presets saved from the lyrics widget config. */
    fun crystalPresets(context: Context): List<CrystalSavedPreset> =
        parseCrystalPresets(prefs(context).getString("crystal_presets", null))

    fun setCrystalPresets(context: Context, presets: List<CrystalSavedPreset>) =
        prefs(context).edit()
            .putString("crystal_presets", serializeCrystalPresets(presets))
            .apply()

    // ---- Visual identity / color system (v2.9) ----
    /** "" = theme default (Spotify solid, others gradient). */
    fun colorMode(context: Context): String = prefs(context).getString("color_mode", "") ?: ""
    fun setColorMode(context: Context, v: String) =
        prefs(context).edit().putString("color_mode", v).apply()

    fun lyricStyle(context: Context): LyricStyleSettings =
        LyricStyleSettings.parse(prefs(context).getString("lyric_style", null))
    fun setLyricStyle(context: Context, style: LyricStyleSettings) =
        prefs(context).edit().putString("lyric_style", style.serialize()).apply()

    fun customPalettes(context: Context): List<CustomPalette> =
        parseCustomPalettes(prefs(context).getString("custom_palettes", null))
    fun setCustomPalettes(context: Context, palettes: List<CustomPalette>) =
        prefs(context).edit()
            .putString("custom_palettes", serializeCustomPalettes(palettes)).apply()

    /** Id of the custom palette applied via the Custom theme; "" = none. */
    fun appliedPaletteId(context: Context): String =
        prefs(context).getString("applied_palette_id", "") ?: ""
    fun setAppliedPaletteId(context: Context, v: String) =
        prefs(context).edit().putString("applied_palette_id", v).apply()

    fun recentColors(context: Context): List<Int> =
        parseColorList(prefs(context).getString("recent_colors", null))
    fun setRecentColors(context: Context, colors: List<Int>) =
        prefs(context).edit().putString("recent_colors", serializeColorList(colors)).apply()

    fun savedColors(context: Context): List<Int> =
        parseColorList(prefs(context).getString("saved_colors", null))
    fun setSavedColors(context: Context, colors: List<Int>) =
        prefs(context).edit().putString("saved_colors", serializeColorList(colors)).apply()

    // ---- ICE Wrapped analytics (v2.9), local only ----
    fun analyticsEnabled(context: Context): Boolean =
        prefs(context).getBoolean("analytics_enabled", true)
    fun setAnalyticsEnabled(context: Context, v: Boolean) =
        prefs(context).edit().putBoolean("analytics_enabled", v).apply()

    fun analyticsExcludedSongIds(context: Context): Set<Long> =
        prefs(context).getString("analytics_excluded", "")
            ?.split(",")?.mapNotNull { it.toLongOrNull() }?.toSet() ?: emptySet()
    fun setAnalyticsExcludedSongIds(context: Context, ids: Set<Long>) =
        prefs(context).edit()
            .putString("analytics_excluded", ids.joinToString(",")).apply()

    // ---- Smart playlists (v2.13), JSON list of SmartPlaylistDef ----
    fun smartPlaylists(context: Context): List<SmartPlaylistDef> =
        SmartPlaylists.decodeDefs(prefs(context).getString("smart_playlists", null))

    fun setSmartPlaylists(context: Context, defs: List<SmartPlaylistDef>) =
        prefs(context).edit()
            .putString("smart_playlists", SmartPlaylists.encodeDefs(defs))
            .apply()
}

object MusicRepository {
    /**
     * Library scan with the user's v2.13 library filters applied
     * (excluded folders, minimum duration, non-music exclusion), so
     * every list, search result and playback queue built from a scan
     * respects them. Filtering only hides tracks; files are never
     * touched and every filter is reversible in Settings.
     */
    fun scan(context: Context): List<Song> {
        val settings = IcePrefs.libraryFilters(context)
        return LibraryFilters.apply(scanUnfiltered(context), settings) { song ->
            song.toFilterInput()
        }
    }

    /** Every audio track MediaStore knows, before library filters. */
    fun scanUnfiltered(context: Context): List<Song> {
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }
        val projection = mutableListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.IS_MUSIC,
            MediaStore.Audio.Media.IS_RINGTONE,
            MediaStore.Audio.Media.IS_NOTIFICATION,
            MediaStore.Audio.Media.IS_ALARM
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            projection += MediaStore.Audio.Media.RELATIVE_PATH
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            projection += MediaStore.Audio.Media.GENRE
        }
        // No IS_MUSIC gate here: ringtone/notification/voice-recording
        // exclusion is a user filter (default on, preserving the old
        // behavior) applied in scan(), so turning it off can reveal
        // those tracks again.
        val selection = "${MediaStore.Audio.Media.DURATION} > 0"
        val songs = mutableListOf<Song>()
        try {
            context.contentResolver.query(
                collection,
                projection.toTypedArray(),
                selection,
                null,
                "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
            )?.use { cursor ->
                fun idx(name: String) = cursor.getColumnIndex(name)
                val idI = idx(MediaStore.Audio.Media._ID)
                val titleI = idx(MediaStore.Audio.Media.TITLE)
                val artistI = idx(MediaStore.Audio.Media.ARTIST)
                val albumI = idx(MediaStore.Audio.Media.ALBUM)
                val albumIdI = idx(MediaStore.Audio.Media.ALBUM_ID)
                val durationI = idx(MediaStore.Audio.Media.DURATION)
                val dataI = idx(MediaStore.Audio.Media.DATA)
                val trackI = idx(MediaStore.Audio.Media.TRACK)
                val yearI = idx(MediaStore.Audio.Media.YEAR)
                val sizeI = idx(MediaStore.Audio.Media.SIZE)
                val mimeI = idx(MediaStore.Audio.Media.MIME_TYPE)
                val addedI = idx(MediaStore.Audio.Media.DATE_ADDED)
                val modifiedI = idx(MediaStore.Audio.Media.DATE_MODIFIED)
                val isMusicI = idx(MediaStore.Audio.Media.IS_MUSIC)
                val isRingtoneI = idx(MediaStore.Audio.Media.IS_RINGTONE)
                val isNotificationI = idx(MediaStore.Audio.Media.IS_NOTIFICATION)
                val isAlarmI = idx(MediaStore.Audio.Media.IS_ALARM)
                val relativeI = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    idx(MediaStore.Audio.Media.RELATIVE_PATH)
                } else -1
                val genreI = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    idx(MediaStore.Audio.Media.GENRE)
                } else -1

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idI)
                    val path = if (dataI >= 0) cursor.getString(dataI) else null
                    val relative = if (relativeI >= 0) cursor.getString(relativeI) else null
                    val folder = when {
                        !relative.isNullOrBlank() -> relative.trim('/').ifBlank { "Music" }
                        !path.isNullOrBlank() -> File(path).parentFile?.name ?: "Music"
                        else -> "Music"
                    }
                    val albumId = if (albumIdI >= 0) cursor.getLong(albumIdI) else 0L
                    val artwork = if (albumId > 0) {
                        ContentUris.withAppendedId(
                            Uri.parse("content://media/external/audio/albumart"),
                            albumId
                        )
                    } else null
                    songs += Song(
                        id = id,
                        title = clean(cursor.getString(titleI), "Unknown title"),
                        artist = clean(cursor.getString(artistI), "Unknown artist"),
                        album = clean(cursor.getString(albumI), "Unknown album"),
                        albumId = albumId,
                        durationMs = if (durationI >= 0) cursor.getLong(durationI) else 0L,
                        uri = ContentUris.withAppendedId(collection, id),
                        artworkUri = artwork,
                        folder = folder,
                        genre = clean(
                            if (genreI >= 0) cursor.getString(genreI) else null,
                            "Unknown genre"
                        ),
                        track = if (trackI >= 0) cursor.getInt(trackI) else 0,
                        year = if (yearI >= 0) cursor.getInt(yearI) else 0,
                        sizeBytes = if (sizeI >= 0) cursor.getLong(sizeI) else 0L,
                        mimeType = (if (mimeI >= 0) cursor.getString(mimeI) else null) ?: "",
                        path = path,
                        dateAdded = if (addedI >= 0) cursor.getLong(addedI) else 0L,
                        isMusic = isMusicI < 0 || cursor.getInt(isMusicI) != 0,
                        isRingtone = isRingtoneI >= 0 && cursor.getInt(isRingtoneI) != 0,
                        isNotification = isNotificationI >= 0 &&
                            cursor.getInt(isNotificationI) != 0,
                        isAlarm = isAlarmI >= 0 && cursor.getInt(isAlarmI) != 0,
                        dateModified = if (modifiedI >= 0) {
                            cursor.getLong(modifiedI)
                        } else 0L
                    )
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        } catch (_: Exception) {
            // Return whatever was collected before a provider error.
        }
        return songs
    }

    private fun clean(value: String?, fallback: String): String {
        val v = value?.trim().orEmpty()
        return if (v.isEmpty() || v == "<unknown>") fallback else v
    }

    fun applyOverrides(songs: List<Song>, overrides: List<MetadataOverrideEntity>): List<Song> {
        if (overrides.isEmpty()) return songs
        val byId = overrides.associateBy { it.songId }
        return songs.map { song ->
            val o = byId[song.id] ?: return@map song
            song.copy(
                title = o.title.ifBlank { song.title },
                artist = o.artist.ifBlank { song.artist },
                album = o.album.ifBlank { song.album }
            )
        }
    }

    fun sidecarLyrics(song: Song): String? {
        val path = song.path ?: return null
        val base = path.substringBeforeLast('.', path)
        val file = File("$base.lrc")
        return try {
            if (file.exists() && file.canRead()) file.readText().take(200_000) else null
        } catch (_: Exception) {
            null
        }
    }

    /** Best-effort MediaStore update; ICE also stores an override so edits always stick in-app. */
    fun updateMediaStoreMetadata(context: Context, song: Song, title: String, artist: String, album: String) {
        try {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.TITLE, title)
                put(MediaStore.Audio.Media.ARTIST, artist)
                put(MediaStore.Audio.Media.ALBUM, album)
            }
            context.contentResolver.update(song.uri, values, null, null)
        } catch (_: Exception) {
            // Scoped storage may reject edits to files ICE does not own.
        }
    }
}


/** Filter view of a song (v2.13 library filters). */
fun Song.toFilterInput(): FilterTrackInput = FilterTrackInput(
    songId = id,
    title = title,
    folder = folder,
    durationMs = durationMs,
    path = path,
    isMusic = isMusic,
    isRingtone = isRingtone,
    isNotification = isNotification,
    isAlarm = isAlarm
)
