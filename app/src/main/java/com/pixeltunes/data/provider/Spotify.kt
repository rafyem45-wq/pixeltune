package com.pixeltunes.data.provider

import android.util.Base64
import com.pixeltunes.BuildConfig
import com.pixeltunes.data.db.TrackEntity
import com.pixeltunes.data.settings.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class SpotifyMeta(
    val title: String,
    val artist: String,
    val album: String?,
    val coverUrl: String?,
    val durationMs: Long,
    val isrc: String?,
    val releaseYear: Int
)

@Serializable
data class SpotifyToken(
    @SerialName("access_token") val accessToken: String = "",
    @SerialName("expires_in") val expiresIn: Long = 0,
    @SerialName("token_type") val tokenType: String = ""
)

@Serializable
data class SpotifySearch(val tracks: SpotifyTracks? = null)

@Serializable
data class SpotifyTracks(val items: List<SpotifyTrack> = emptyList())

@Serializable
data class SpotifyTrack(
    val id: String = "",
    val name: String = "",
    val artists: List<SpotifyArtist> = emptyList(),
    val album: SpotifyAlbum? = null,
    @SerialName("duration_ms") val durationMs: Long = 0,
    @SerialName("external_ids") val externalIds: SpotifyExternalIds? = null
)

@Serializable
data class SpotifyArtist(val name: String = "")

@Serializable
data class SpotifyAlbum(
    val name: String = "",
    @SerialName("release_date") val releaseDate: String? = null,
    val images: List<SpotifyImage> = emptyList()
)

@Serializable
data class SpotifyImage(val url: String = "", val width: Int = 0, val height: Int = 0)

@Serializable
data class SpotifyExternalIds(val isrc: String? = null)

class SpotifyClient(client: OkHttpClient, private val settings: SettingsStore) {
    private val http = client.newBuilder()
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var token: String? = null

    @Volatile
    private var tokenExpiresAt = 0L

    private fun clientId(): String =
        settings.spotifyClientId.value.ifBlank { BuildConfig.SPOTIFY_CLIENT_ID }

    private fun clientSecret(): String =
        settings.spotifyClientSecret.value.ifBlank { BuildConfig.SPOTIFY_CLIENT_SECRET }

    val configured: Boolean get() = clientId().isNotBlank() && clientSecret().isNotBlank()

    private suspend fun accessToken(): String? {
        val cached = token
        if (cached != null && System.currentTimeMillis() < tokenExpiresAt - 30_000L) return cached
        if (!configured) return null
        return withContext(Dispatchers.IO) {
            try {
                val basic = Base64.encodeToString(
                    "${clientId()}:${clientSecret()}".toByteArray(),
                    Base64.NO_WRAP
                )
                val request = Request.Builder()
                    .url("https://accounts.spotify.com/api/token")
                    .addHeader("Authorization", "Basic $basic")
                    .post(FormBody.Builder().add("grant_type", "client_credentials").build())
                    .build()
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@withContext null
                    val parsed = json.decodeFromString<SpotifyToken>(response.body?.string() ?: "")
                    if (parsed.accessToken.isBlank()) return@withContext null
                    token = parsed.accessToken
                    tokenExpiresAt = System.currentTimeMillis() + parsed.expiresIn.coerceAtLeast(0) * 1000L
                    parsed.accessToken
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
    }

    private suspend fun getJson(url: String, bearer: String): String? = withContext(Dispatchers.IO) {
        try {
            http.newCall(
                Request.Builder()
                    .url(url)
                    .addHeader("Authorization", "Bearer $bearer")
                    .build()
            ).execute().use { response ->
                if (response.isSuccessful) response.body?.string() else null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    suspend fun search(query: String, limit: Int = 15): List<RemoteTrack> {
        val bearer = accessToken() ?: return emptyList()
        val url = try {
            "https://api.spotify.com/v1/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("type", "track")
                .addQueryParameter("limit", limit.coerceIn(1, 50).toString())
                .build()
                .toString()
        } catch (e: Exception) {
            return emptyList()
        }
        val body = getJson(url, bearer) ?: return emptyList()
        val parsed = try { json.decodeFromString<SpotifySearch>(body) } catch (e: Exception) { return emptyList() }
        return parsed.tracks?.items.orEmpty().mapNotNull { it.toRemoteTrack() }
    }

    suspend fun enrich(track: TrackEntity): SpotifyMeta? {
        if (!configured) return null
        val query = listOf(
            "track:${track.title}",
            "artist:${track.artist}"
        ).filter { it.substringAfter(':').isNotBlank() }.joinToString(" ")
        if (query.isBlank()) return null
        val results = try { search(query, 6) } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
        if (results.isEmpty()) return null
        val wantedTitle = normText(track.title)
        val wantedArtist = normText(track.artist)
        val best = results.maxByOrNull { candidate ->
            val ct = normText(candidate.title)
            var score = when {
                ct == wantedTitle -> 2
                ct.contains(wantedTitle) || wantedTitle.contains(ct) -> 1
                else -> 0
            }
            val ca = normText(candidate.artist)
            if (wantedArtist.isNotBlank() && ca.isNotBlank() && (ca.contains(wantedArtist) || wantedArtist.contains(ca))) {
                score += 1
            }
            score
        } ?: return null
        val titleNorm = normText(best.title)
        val titleMatch = titleNorm == wantedTitle ||
            titleNorm.contains(wantedTitle) ||
            wantedTitle.contains(titleNorm)
        if (!titleMatch) return null
        return SpotifyMeta(
            title = best.title,
            artist = best.artist,
            album = best.album,
            coverUrl = best.coverUrl,
            durationMs = best.durationMs,
            isrc = best.isrc,
            releaseYear = best.releaseYear
        )
    }

    private fun SpotifyTrack.toRemoteTrack(): RemoteTrack? {
        if (id.isBlank() || name.isBlank()) return null
        val cover = album?.images?.minByOrNull { it.width.coerceAtLeast(it.height) }?.url
        return RemoteTrack(
            provider = "Spotify",
            remoteId = id,
            title = name,
            artist = artists.joinToString(", ") { it.name },
            album = album?.name?.takeIf { it.isNotBlank() },
            durationMs = durationMs,
            coverUrl = cover,
            previewUrl = null,
            resolverId = null,
            isrc = externalIds?.isrc,
            releaseYear = album?.releaseDate?.take(4)?.toIntOrNull() ?: 0
        )
    }
}
