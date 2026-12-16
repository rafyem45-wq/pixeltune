package com.pixeltunes.data.provider

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

// ---------- Deezer ----------
@Serializable
data class DzResp(val data: List<DzTrack> = emptyList())

@Serializable
data class DzTrack(
    val id: Long = 0,
    val title: String = "",
    val duration: Int = 0,
    val preview: String? = null,
    val artist: DzArtist? = null,
    val album: DzAlbum? = null
)

@Serializable
data class DzArtist(val name: String = "")

@Serializable
data class DzAlbum(
    val title: String = "",
    @SerialName("cover_small") val coverSmall: String? = null
)

class DeezerProvider(private val client: OkHttpClient) : MetadataProvider {
    override val name = "Deezer"
    override suspend fun search(query: String, limit: Int): List<RemoteTrack> {
        val url = "https://api.deezer.com/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("limit", limit.toString())
            .build()
        val resp = json.decodeFromString<DzResp>(client.getString(url))
        return resp.data.map {
            RemoteTrack(
                provider = name,
                remoteId = it.id.toString(),
                title = it.title,
                artist = it.artist?.name ?: "",
                album = it.album?.title,
                durationMs = it.duration * 1000L,
                coverUrl = it.album?.coverSmall,
                previewUrl = it.preview?.takeIf { p -> p.isNotBlank() }
            )
        }
    }
}

// ---------- iTunes ----------
@Serializable
data class ItResp(val results: List<ItTrack> = emptyList())

@Serializable
data class ItTrack(
    val trackId: Long = 0,
    val trackName: String? = null,
    val artistName: String? = null,
    val collectionName: String? = null,
    val trackTimeMillis: Long? = null,
    val artworkUrl60: String? = null,
    val previewUrl: String? = null
)

class ItunesProvider(private val client: OkHttpClient) : MetadataProvider {
    override val name = "iTunes"
    override suspend fun search(query: String, limit: Int): List<RemoteTrack> {
        val url = "https://itunes.apple.com/search".toHttpUrl().newBuilder()
            .addQueryParameter("term", query)
            .addQueryParameter("media", "music")
            .addQueryParameter("entity", "song")
            .addQueryParameter("limit", limit.toString())
            .build()
        val resp = json.decodeFromString<ItResp>(client.getString(url))
        return resp.results.filter { it.trackName != null }.map {
            RemoteTrack(
                provider = name,
                remoteId = it.trackId.toString(),
                title = it.trackName ?: "",
                artist = it.artistName ?: "",
                album = it.collectionName,
                durationMs = it.trackTimeMillis ?: 0L,
                coverUrl = it.artworkUrl60,
                previewUrl = it.previewUrl
            )
        }
    }
}

// ---------- MusicBrainz (metadata only, rate limited 1 req/sec) ----------
@Serializable
data class MbResp(val recordings: List<MbRec> = emptyList())

@Serializable
data class MbRec(
    val id: String = "",
    val title: String = "",
    val length: Long? = null,
    @SerialName("artist-credit") val artistCredit: List<MbCredit> = emptyList(),
    val releases: List<MbRelease> = emptyList()
)

@Serializable
data class MbCredit(val name: String = "")

@Serializable
data class MbRelease(val id: String = "", val title: String = "")

class MusicBrainzProvider(private val client: OkHttpClient) : MetadataProvider {
    override val name = "MusicBrainz"
    private val mutex = Mutex()
    private var last = 0L

    private suspend fun throttle() = mutex.withLock {
        val wait = 1100L - (System.currentTimeMillis() - last)
        if (wait > 0) delay(wait)
        last = System.currentTimeMillis()
    }

    override suspend fun search(query: String, limit: Int): List<RemoteTrack> {
        throttle()
        val url = "https://musicbrainz.org/ws/2/recording".toHttpUrl().newBuilder()
            .addQueryParameter("query", query)
            .addQueryParameter("fmt", "json")
            .addQueryParameter("limit", limit.toString())
            .build()
        val resp = json.decodeFromString<MbResp>(client.getString(url))
        return resp.recordings.map { r ->
            val rel = r.releases.firstOrNull()
            RemoteTrack(
                provider = name,
                remoteId = r.id,
                title = r.title,
                artist = r.artistCredit.joinToString(", ") { it.name },
                album = rel?.title,
                durationMs = r.length ?: 0L,
                coverUrl = rel?.let { "https://coverartarchive.org/release/${it.id}/front-250" },
                previewUrl = null
            )
        }
    }
}

// ---------- Audius (FULL-length tracks, free, no API key) ----------
@Serializable
data class AuResp(val data: List<AuTrack> = emptyList())

@Serializable
data class AuTrack(
    val id: String = "",
    val title: String = "",
    val duration: Int = 0,
    val user: AuUser? = null,
    val artwork: AuArt? = null,
    @SerialName("is_streamable") val isStreamable: Boolean = true
)

@Serializable
data class AuUser(val name: String = "")

@Serializable
data class AuArt(@SerialName("150x150") val small: String? = null)

class AudiusProvider(private val client: OkHttpClient) : MetadataProvider {
    override val name = "Audius"
    private val appName = "PixelTunes"

    override suspend fun search(query: String, limit: Int): List<RemoteTrack> {
        val url = "https://api.audius.co/v1/tracks/search".toHttpUrl().newBuilder()
            .addQueryParameter("query", query)
            .addQueryParameter("limit", limit.toString())
            .addQueryParameter("app_name", appName)
            .build()
        val resp = json.decodeFromString<AuResp>(client.getString(url))
        return resp.data.filter { it.id.isNotBlank() && it.isStreamable }.map {
            RemoteTrack(
                provider = name,
                remoteId = it.id,
                title = it.title,
                artist = it.user?.name ?: "",
                album = null,
                durationMs = it.duration * 1000L,
                coverUrl = it.artwork?.small,
                previewUrl = "https://api.audius.co/v1/tracks/${it.id}/stream?app_name=$appName",
                full = true
            )
        }
    }
}
