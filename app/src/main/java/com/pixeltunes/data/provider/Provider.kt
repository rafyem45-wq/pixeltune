package com.pixeltunes.data.provider

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.pixeltunes.data.db.TrackEntity
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

val json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
}

data class RemoteTrack(
    val provider: String,
    val remoteId: String,
    val title: String,
    val artist: String,
    val album: String?,
    val durationMs: Long,
    val coverUrl: String?,
    val previewUrl: String?,
    val sources: Set<String> = setOf(provider),
    /** true when previewUrl is a full-length stream, false for 30s previews */
    val full: Boolean = false
)

interface MetadataProvider {
    val name: String
    suspend fun search(query: String, limit: Int = 15): List<RemoteTrack>
}

suspend fun OkHttpClient.getString(url: HttpUrl): String = withContext(Dispatchers.IO) {
    newCall(Request.Builder().url(url).build()).execute().use { r ->
        if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
        r.body?.string() ?: ""
    }
}

fun RemoteTrack.toEntity() = TrackEntity(
    id = "$provider:$remoteId",
    title = title,
    artist = artist,
    album = album ?: "",
    durationMs = durationMs,
    uri = null,
    previewUrl = previewUrl,
    coverUrl = coverUrl,
    provider = sources.joinToString("+"),
    lyrics = null,
    isLocal = false,
    favorite = false,
    lastFetched = System.currentTimeMillis()
)

fun TrackEntity.toMediaItem(): MediaItem {
    val meta = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(artist)
        .setAlbumTitle(album)
        .setArtworkUri(coverUrl?.let { Uri.parse(it) })
        .build()
    return MediaItem.Builder()
        .setMediaId(id)
        .setUri(uri ?: previewUrl)
        .setMediaMetadata(meta)
        .build()
}
