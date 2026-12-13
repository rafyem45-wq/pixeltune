package com.pixeltunes.data.repo

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import com.pixeltunes.data.db.TrackDao
import com.pixeltunes.data.db.TrackEntity
import com.pixeltunes.data.provider.getString
import com.pixeltunes.data.provider.json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

class LibraryRepository(private val ctx: Context, private val dao: TrackDao) {
    val local = dao.observeLocal()
    val saved = dao.observeSaved()

    suspend fun scan() = withContext(Dispatchers.IO) {
        val list = mutableListOf<TrackEntity>()
        val proj = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION
        )
        try {
            ctx.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                proj,
                "${MediaStore.Audio.Media.IS_MUSIC} != 0",
                null,
                "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
            )?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val iTitle = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val iArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val iAlbum = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val iDur = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                while (c.moveToNext()) {
                    val id = c.getLong(iId)
                    val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                    fun clean(s: String?) = if (s == null || s == "<unknown>") "" else s
                    list += TrackEntity(
                        id = "local:$id",
                        title = c.getString(iTitle) ?: "Unknown",
                        artist = clean(c.getString(iArtist)),
                        album = clean(c.getString(iAlbum)),
                        durationMs = c.getLong(iDur),
                        uri = uri.toString(),
                        previewUrl = null,
                        coverUrl = null,
                        provider = null,
                        lyrics = null,
                        isLocal = true,
                        favorite = false,
                        lastFetched = System.currentTimeMillis()
                    )
                }
            }
            dao.replaceLocal(list)
        } catch (e: SecurityException) {
            // permission not granted yet
        }
    }
}

@Serializable
data class LrcResp(val plainLyrics: String? = null, val syncedLyrics: String? = null)

class LyricsRepository(private val client: OkHttpClient, private val dao: TrackDao) {
    suspend fun get(track: TrackEntity): String? {
        track.lyrics?.let { return it }
        for (withDuration in listOf(true, false)) {
            if (withDuration && track.durationMs <= 0) continue
            try {
                val b = "https://lrclib.net/api/get".toHttpUrl().newBuilder()
                    .addQueryParameter("track_name", track.title)
                    .addQueryParameter("artist_name", track.artist)
                if (withDuration) b.addQueryParameter("duration", (track.durationMs / 1000).toString())
                val dto = json.decodeFromString<LrcResp>(client.getString(b.build()))
                val text = dto.syncedLyrics ?: dto.plainLyrics
                if (!text.isNullOrBlank()) {
                    dao.setLyrics(track.id, text)
                    return text
                }
            } catch (e: Exception) {
                // try next variant
            }
        }
        return null
    }
}
