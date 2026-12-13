package com.pixeltunes.data.db

import androidx.room.Dao
import androidx.room.ColumnInfo
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "tracks")
data class TrackEntity(
    @PrimaryKey val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val uri: String?,
    val previewUrl: String?,
    val coverUrl: String?,
    val provider: String?,
    val lyrics: String?,
    val isLocal: Boolean,
    val favorite: Boolean,
    val lastFetched: Long,
    val resolverId: String? = null,
    val streamUrl: String? = null,
    @ColumnInfo(defaultValue = "0") val streamExpiresAt: Long = 0L,
    val isrc: String? = null,
    @ColumnInfo(defaultValue = "0") val releaseYear: Int = 0,
    @ColumnInfo(defaultValue = "0") val previewOnly: Boolean = false
)

@Dao
abstract class TrackDao {
    @Query("SELECT * FROM tracks WHERE isLocal = 1 ORDER BY title COLLATE NOCASE")
    abstract fun observeLocal(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE isLocal = 0 AND favorite = 1 ORDER BY title COLLATE NOCASE")
    abstract fun observeSaved(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE id = :id")
    abstract suspend fun get(id: String): TrackEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertIgnore(track: TrackEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertAll(list: List<TrackEntity>)

    @Query("DELETE FROM tracks WHERE isLocal = 1")
    abstract suspend fun deleteLocal()

    @Query("UPDATE tracks SET favorite = :fav WHERE id = :id")
    abstract suspend fun setFavorite(id: String, fav: Boolean)

    @Query("UPDATE tracks SET lyrics = :lyrics WHERE id = :id")
    abstract suspend fun setLyrics(id: String, lyrics: String)

    @Query("UPDATE tracks SET streamUrl = :streamUrl, streamExpiresAt = :expiresAt, resolverId = :resolverId, previewOnly = :previewOnly WHERE id = :id")
    abstract suspend fun setStream(
        id: String,
        streamUrl: String?,
        expiresAt: Long,
        resolverId: String?,
        previewOnly: Boolean
    )

    @Query("UPDATE tracks SET title = :title, artist = :artist, album = :album, coverUrl = :coverUrl, isrc = :isrc, releaseYear = :releaseYear, durationMs = :durationMs WHERE id = :id")
    abstract suspend fun setMeta(
        id: String,
        title: String,
        artist: String,
        album: String,
        coverUrl: String?,
        isrc: String?,
        releaseYear: Int,
        durationMs: Long
    )

    @Transaction
    open suspend fun replaceLocal(list: List<TrackEntity>) {
        deleteLocal()
        upsertAll(list)
    }
}

@Database(entities = [TrackEntity::class], version = 2, exportSchema = false)
abstract class AppDb : RoomDatabase() {
    abstract fun trackDao(): TrackDao
}
