package com.pixeltunes.data.provider

import com.pixeltunes.BuildConfig
import com.pixeltunes.data.db.TrackEntity
import com.pixeltunes.data.settings.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

data class StreamSource(
    val url: String,
    val provider: String,
    val resolverId: String = "",
    val mimeType: String? = null,
    val bitrate: Int = 0,
    val isPreview: Boolean = false,
    val expiresAt: Long = 0L
)

interface AudioResolver {
    val id: String
    val displayName: String
    suspend fun search(query: String, limit: Int = 15): List<RemoteTrack>
    suspend fun resolve(remoteId: String): List<StreamSource>
}

@Serializable
data class PipedSearch(val items: List<PipedItem> = emptyList())

@Serializable
data class PipedItem(
    val url: String = "",
    val type: String = "",
    val title: String = "",
    val thumbnail: String? = null,
    val uploaderName: String = "",
    val duration: Int = 0
)

@Serializable
data class PipedStreams(
    val title: String = "",
    val uploader: String = "",
    val thumbnailUrl: String? = null,
    val duration: Int = 0,
    val audioStreams: List<PipedAudio> = emptyList(),
    val hls: String? = null,
    val livestream: Boolean = false
)

@Serializable
data class PipedAudio(
    val url: String = "",
    @SerialName("mimeType") val mimeType: String? = null,
    val bitrate: Int = 0,
    val codec: String? = null,
    val quality: String? = null,
    val videoOnly: Boolean = false
)

class PipedApi(client: OkHttpClient, private val settings: SettingsStore) {
    private val http = client.newBuilder()
        .callTimeout(7, TimeUnit.SECONDS)
        .build()

    fun instances(): List<String> {
        val extra = buildList {
            BuildConfig.PIPED_INSTANCES.split(',', '\n').forEach { add(it) }
            settings.pipedInstances.value.split(',', '\n').forEach { add(it) }
            settings.customResolvers.value.split(',', '\n').forEach { add(it) }
        }
        return (extra + DEFAULTS)
            .map { it.trim().trimEnd('/') }
            .filter { it.startsWith("http://") || it.startsWith("https://") }
            .distinct()
    }

    suspend fun search(query: String, filter: String, limit: Int): PipedSearch? {
        for (base in instances()) {
            val body = try {
                withTimeoutOrNull(7000) {
                    val url = "$base/search".toHttpUrlOrNull()?.newBuilder()
                        ?.addQueryParameter("q", query)
                        ?.addQueryParameter("filter", filter)
                        ?.build()
                        ?: return@withTimeoutOrNull null
                    get(url.toString())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } ?: continue
            val parsed = try {
                json.decodeFromString<PipedSearch>(body)
            } catch (e: Exception) {
                continue
            }
            if (parsed.items.isNotEmpty()) return parsed.copy(items = parsed.items.take(limit))
        }
        return null
    }

    suspend fun streams(videoId: String): PipedStreams? {
        if (videoId.isBlank()) return null
        for (base in instances()) {
            val body = try {
                withTimeoutOrNull(7000) {
                    get("$base/streams/$videoId")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } ?: continue
            val parsed = try {
                json.decodeFromString<PipedStreams>(body)
            } catch (e: Exception) {
                continue
            }
            if (parsed.audioStreams.isNotEmpty() || !parsed.hls.isNullOrBlank()) return parsed
        }
        return null
    }

    private suspend fun get(url: String): String? = suspendCancellableCoroutine { cont ->
        val call = http.newCall(Request.Builder().url(url).build())
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resume(null)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { r ->
                    val body = try {
                        if (r.isSuccessful) r.body?.string() else null
                    } catch (e: Exception) {
                        null
                    }
                    if (cont.isActive) cont.resume(body)
                }
            }
        })
    }

    companion object {
        val DEFAULTS = listOf(
            "https://pipedapi.kavin.rocks",
            "https://pipedapi.adminforge.de",
            "https://pipedapi.reallyaweso.me",
            "https://api.piped.private.coffee"
        )
    }
}

fun youtubeVideoId(raw: String): String? {
    if (!raw.contains("watch") && !raw.contains("youtu.be/")) return null
    val fromQuery = raw.substringAfter("v=", "").substringBefore('&')
    if (fromQuery.isNotBlank()) return fromQuery
    val last = raw.substringAfterLast('/').substringBefore('?')
    return last.takeIf { it.length in 8..20 && !it.contains(':') }
}

private fun expiryOf(url: String, now: Long): Long {
    val parsed = url.toHttpUrlOrNull() ?: return now + 60 * 60 * 1000L
    val expire = parsed.queryParameter("expire")?.toLongOrNull()
        ?: parsed.queryParameter("expires")?.toLongOrNull()
    return if (expire != null && expire > 0) expire * 1000L else now + 60 * 60 * 1000L
}

private fun PipedSearch.toTracks(displayName: String, resolverId: String, limit: Int): List<RemoteTrack> {
    val seen = HashSet<String>()
    return items.asSequence().mapNotNull { item ->
        if (item.type.isNotBlank() && item.type != "stream") return@mapNotNull null
        val id = youtubeVideoId(item.url) ?: return@mapNotNull null
        if (!seen.add(id)) return@mapNotNull null
        RemoteTrack(
            provider = displayName,
            remoteId = id,
            title = item.title,
            artist = item.uploaderName,
            album = null,
            durationMs = item.duration.coerceAtLeast(0) * 1000L,
            coverUrl = item.thumbnail,
            previewUrl = null,
            resolverId = resolverId
        )
    }.take(limit).toList()
}

private suspend fun PipedApi.resolveStreams(remoteId: String, displayName: String, resolverId: String): List<StreamSource> {
    val info = streams(remoteId) ?: return emptyList()
    val now = System.currentTimeMillis()
    val out = info.audioStreams.asSequence()
        .filter { !it.videoOnly && it.url.startsWith("http") }
        .sortedByDescending { it.bitrate }
        .map {
            StreamSource(
                url = it.url,
                provider = displayName,
                resolverId = resolverId,
                mimeType = it.mimeType,
                bitrate = it.bitrate,
                expiresAt = expiryOf(it.url, now)
            )
        }
        .toMutableList()
    info.hls?.takeIf { it.startsWith("http") }?.let {
        out += StreamSource(
            url = it,
            provider = displayName,
            resolverId = resolverId,
            mimeType = "application/x-mpegURL",
            expiresAt = now + 2 * 60 * 60 * 1000L
        )
    }
    return out.distinctBy { it.url }
}

class YouTubeMusicResolver(private val api: PipedApi) : AudioResolver {
    override val id = "ytmusic"
    override val displayName = "YouTube Music"

    override suspend fun search(query: String, limit: Int): List<RemoteTrack> =
        api.search(query, "music_songs", limit)?.toTracks(displayName, id, limit).orEmpty()

    override suspend fun resolve(remoteId: String): List<StreamSource> =
        api.resolveStreams(remoteId, displayName, id)
}

class PipedResolver(private val api: PipedApi) : AudioResolver {
    override val id = "piped"
    override val displayName = "Piped"

    override suspend fun search(query: String, limit: Int): List<RemoteTrack> =
        api.search(query, "videos", limit)?.toTracks(displayName, id, limit).orEmpty()

    override suspend fun resolve(remoteId: String): List<StreamSource> =
        api.resolveStreams(remoteId, displayName, id)
}

class ResolverRegistry(
    private val resolvers: List<AudioResolver>,
    private val settings: SettingsStore
) {
    val names: List<String> get() = resolvers.map { it.displayName }

    suspend fun search(query: String, limit: Int = 15): List<RemoteTrack> = coroutineScope {
        val enabled = settings.providers.value
        resolvers
            .filter { it.displayName in enabled }
            .map { r -> async { try { r.search(query, limit) } catch (e: Exception) { emptyList() } } }
            .awaitAll()
            .flatten()
    }

    suspend fun resolve(track: TrackEntity): List<StreamSource> {
        val fresh = try {
            withTimeoutOrNull(15_000) { resolveFresh(track) } ?: emptyList()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        val now = System.currentTimeMillis()
        val stored = track.streamUrl?.takeIf {
            it.isNotBlank() && (track.streamExpiresAt == 0L || track.streamExpiresAt > now + 60_000)
        }?.let {
            listOf(
                StreamSource(
                    url = it,
                    provider = track.provider ?: "saved",
                    resolverId = track.resolverId ?: "",
                    isPreview = track.previewOnly,
                    expiresAt = track.streamExpiresAt
                )
            )
        }.orEmpty()
        val preview = track.previewUrl?.takeIf { it.isNotBlank() }?.let {
            listOf(StreamSource(url = it, provider = track.provider ?: "preview", isPreview = true))
        }.orEmpty()
        return (fresh + stored + preview).distinctBy { it.url }
    }

    private suspend fun resolveFresh(track: TrackEntity): List<StreamSource> {
        val remoteId = track.id.substringAfter(':', "")
        val idPrefix = track.id.substringBefore(':')
        val idIsYouTube = resolvers.any { it.displayName == idPrefix }
        if (remoteId.isNotBlank() && idIsYouTube) {
            for (r in resolvers) {
                val sources = try { r.resolve(remoteId) } catch (e: Exception) { emptyList() }
                if (sources.isNotEmpty()) return sources
            }
        }

        val query = listOf(track.title, track.artist).filter { it.isNotBlank() }.joinToString(" ")
        if (query.isBlank()) return emptyList()
        for (r in resolvers) {
            val results = try { r.search(query, 6) } catch (e: Exception) { emptyList() }
            val best = results.maxByOrNull { score(track, it) } ?: continue
            if (score(track, best) <= 0) continue
            val sources = try { r.resolve(best.remoteId) } catch (e: Exception) { emptyList() }
            if (sources.isNotEmpty()) return sources
        }
        return emptyList()
    }

    private fun score(track: TrackEntity, candidate: RemoteTrack): Int {
        val a = normText(track.title)
        val b = normText(candidate.title)
        if (a.isBlank() || b.isBlank()) return 0
        val titleScore = when {
            a == b -> 4
            a.contains(b) || b.contains(a) -> 2
            else -> {
                val ta = a.toSet()
                val tb = b.toSet()
                val overlap = ta.intersect(tb).size.toDouble() / ta.size.coerceAtLeast(1)
                if (overlap >= 0.6) 1 else 0
            }
        }
        if (titleScore == 0) return 0
        val aa = normText(track.artist)
        val ba = normText(candidate.artist)
        val artistScore = if (aa.isNotBlank() && ba.isNotBlank() && (aa.contains(ba) || ba.contains(aa))) 1 else 0
        var total = titleScore + artistScore
        if (track.durationMs > 0 && candidate.durationMs > 0) {
            val diff = kotlin.math.abs(track.durationMs - candidate.durationMs)
            total += when {
                diff <= 8_000 -> 1
                diff > 30_000 -> -2
                else -> 0
            }
        }
        return total
    }
}
