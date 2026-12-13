package com.pixeltunes.data.provider

import android.net.Uri
import android.os.Bundle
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
    val resolverId: String? = null,
    val isrc: String? = null,
    val releaseYear: Int = 0,
    val streamUrl: String? = null,
    val previewOnly: Boolean = false
)

interface MetadataProvider {
    val name: String
    suspend fun search(query: String, limit: Int = 15): List<RemoteTrack>
}

fun normText(s: String): String =
    s.lowercase()
        .replace(Regex("\\(.*?\\)|\\[.*?\\]"), "")
        .replace(Regex("[^\\p{L}\\p{N}]"), "")

fun mergeRemoteTracks(all: List<RemoteTrack>): List<RemoteTrack> {
    val map = LinkedHashMap<String, RemoteTrack>()
    for (t in all) {
        val k = normText(t.title) + "|" + normText(t.artist)
        val old = map[k]
        map[k] = if (old == null) {
            t
        } else {
            old.copy(
                album = old.album ?: t.album,
                coverUrl = old.coverUrl ?: t.coverUrl,
                previewUrl = old.previewUrl ?: t.previewUrl,
                streamUrl = old.streamUrl ?: t.streamUrl,
                durationMs = if (old.durationMs > 0) old.durationMs else t.durationMs,
                resolverId = old.resolverId ?: t.resolverId,
                isrc = old.isrc ?: t.isrc,
                releaseYear = if (old.releaseYear > 0) old.releaseYear else t.releaseYear,
                sources = old.sources + t.sources
            )
        }
    }
    return map.values.toList()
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
    lastFetched = System.currentTimeMillis(),
    resolverId = resolverId,
    streamUrl = null,
    streamExpiresAt = 0L,
    isrc = isrc,
    releaseYear = releaseYear,
    previewOnly = previewOnly
)

fun TrackEntity.toMediaItem(streamOverride: String? = null): MediaItem {
    val playUrl = streamOverride ?: streamUrl ?: uri ?: previewUrl
    val extras = Bundle().apply {
        putString("provider", provider)
        putString("resolverId", resolverId)
        isrc?.let { putString("isrc", it) }
        putInt("releaseYear", releaseYear)
        putBoolean("previewOnly", previewOnly)
    }
    val meta = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(artist)
        .setAlbumTitle(album)
        .setArtworkUri(coverUrl?.let { Uri.parse(it) })
        .setExtras(extras)
        .build()
    val builder = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(meta)
    if (playUrl != null) builder.setUri(playUrl)
    return builder.build()
}
