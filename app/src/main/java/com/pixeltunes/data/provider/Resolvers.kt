package com.pixeltunes.data.provider

import android.util.Log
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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

private const val TAG = "Resolvers"
private const val INSTANCE_TIMEOUT_MS = 4_500L
private const val INSTANCE_COOLDOWN_MS = 120_000L
private const val RESOLVE_TIMEOUT_MS = 25_000L

private val hlsSupported: Boolean by lazy {
    try {
        Class.forName("androidx.media3.exoplayer.hls.HlsMediaSource")
        true
    } catch (_: Throwable) {
        false
    }
}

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
    val videoStreams: List<PipedAudio> = emptyList(),
    val hls: String? = null,
    val livestream: Boolean = false,
    val error: String? = null,
    val message: String? = null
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

@Serializable
data class InvidiousSearchItem(
    val type: String = "",
    val title: String = "",
    val videoId: String = "",
    val author: String = "",
    val lengthSeconds: Int = 0,
    val videoThumbnails: List<InvidiousThumb> = emptyList()
)

@Serializable
data class InvidiousThumb(
    val url: String = "",
    val width: Int = 0,
    val height: Int = 0
)

@Serializable
data class InvidiousVideo(
    val title: String = "",
    val author: String = "",
    val lengthSeconds: Int = 0,
    val liveNow: Boolean = false,
    val error: String? = null,
    val adaptiveFormats: List<InvidiousFormat> = emptyList(),
    val formatStreams: List<InvidiousFormat> = emptyList(),
    val hlsUrl: String? = null
)

@Serializable
data class InvidiousFormat(
    val url: String = "",
    val type: String? = null,
    val bitrate: JsonPrimitive? = null,
    val container: String? = null,
    val encoding: String? = null
)

private sealed class FetchResult {
    data class Ok(val body: String) : FetchResult()
    data class Fail(val reason: String, val networkBlocked: Boolean = false) : FetchResult()
}

private suspend fun fetchText(http: OkHttpClient, url: String, skipCache: Boolean): FetchResult {
    val result = try {
        withTimeoutOrNull(INSTANCE_TIMEOUT_MS) {
            suspendCancellableCoroutine<FetchResult> { cont ->
                val reqBuilder = Request.Builder().url(url)
                if (skipCache) reqBuilder.cacheControl(CacheControl.FORCE_NETWORK)
                val call = http.newCall(reqBuilder.build())
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        val msg = e.message ?: e.javaClass.simpleName
                        val blocked = msg.contains("Wi-Fi only", ignoreCase = true)
                        if (cont.isActive) cont.resume(FetchResult.Fail(msg, blocked))
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.use { r ->
                            if (!r.isSuccessful) {
                                if (cont.isActive) {
                                    cont.resume(FetchResult.Fail("HTTP ${r.code} ${r.message}".trim()))
                                }
                                return
                            }
                            val body = try {
                                r.body?.string()
                            } catch (e: Exception) {
                                if (cont.isActive) {
                                    cont.resume(FetchResult.Fail("read error: ${e.message}"))
                                }
                                return
                            }
                            if (body.isNullOrBlank()) {
                                if (cont.isActive) cont.resume(FetchResult.Fail("empty response body"))
                            } else {
                                if (cont.isActive) cont.resume(FetchResult.Ok(body))
                            }
                        }
                    }
                })
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        FetchResult.Fail(e.message ?: e.javaClass.simpleName)
    }
    return result ?: FetchResult.Fail("timeout after ${INSTANCE_TIMEOUT_MS}ms")
}

private fun resolveHttpUrl(raw: String, base: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val candidate = when {
        trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true) -> trimmed
        trimmed.startsWith("//") -> "https:$trimmed"
        trimmed.startsWith("/") -> base.toHttpUrlOrNull()?.resolve(trimmed)?.toString() ?: "$base$trimmed"
        else -> base.toHttpUrlOrNull()?.resolve(trimmed)?.toString()
    } ?: return null
    return candidate.toHttpUrlOrNull()?.toString()
}

private fun prioritizeInstances(
    raw: List<String>,
    lastHealthy: String?,
    cooldowns: ConcurrentHashMap<String, Long>
): List<String> {
    val now = System.currentTimeMillis()
    val clean = raw
        .map { it.trim().trimEnd('/') }
        .filter { it.startsWith("https://") || it.startsWith("http://") }
        .distinct()
    val healthy = mutableListOf<String>()
    val cooled = mutableListOf<String>()
    for (url in clean) {
        val until = cooldowns[url] ?: 0L
        if (until > now) cooled += url else healthy += url
    }
    if (lastHealthy != null && lastHealthy in healthy) {
        healthy.remove(lastHealthy)
        healthy.add(0, lastHealthy)
    }
    return healthy + cooled
}

private class InvidiousApi(client: OkHttpClient, private val settings: SettingsStore) {
    private val http = client.newBuilder()
        .callTimeout(INSTANCE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()
    private val cooldowns = ConcurrentHashMap<String, Long>()
    @Volatile
    private var lastHealthy: String? = null

    fun instances(): List<String> {
        val custom = settings.customResolvers.value.split(',', '\n')
        return prioritizeInstances(custom + INVIDIOUS_DEFAULTS, lastHealthy, cooldowns)
    }

    suspend fun search(query: String, limit: Int): PipedSearch? {
        for (base in instances()) {
            val url = "$base/api/v1/search".toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("q", query)
                ?.addQueryParameter("type", "video")
                ?.build()
                ?.toString()
                ?: continue
            when (val res = fetchText(http, url, skipCache = false)) {
                is FetchResult.Fail -> {
                    Log.w(TAG, "Invidious search failed on $base: ${res.reason}")
                    if (res.networkBlocked) return null
                    cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                }
                is FetchResult.Ok -> {
                    val items = try {
                        json.decodeFromString<List<InvidiousSearchItem>>(res.body)
                    } catch (e: Exception) {
                        Log.w(TAG, "Invidious search parse error on $base: ${e.message}")
                        cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                        continue
                    }
                    val mapped = items.asSequence()
                        .filter { it.videoId.isNotBlank() && (it.type.isBlank() || it.type == "video") }
                        .take(limit)
                        .map { item ->
                            val thumb = item.videoThumbnails.lastOrNull()?.url?.let { resolveHttpUrl(it, base) }
                                ?: item.videoThumbnails.firstOrNull()?.url?.let { resolveHttpUrl(it, base) }
                            PipedItem(
                                url = "/watch?v=${item.videoId}",
                                type = "stream",
                                title = item.title,
                                thumbnail = thumb,
                                uploaderName = item.author,
                                duration = item.lengthSeconds
                            )
                        }
                        .toList()
                    if (mapped.isNotEmpty()) {
                        lastHealthy = base
                        cooldowns.remove(base)
                        return PipedSearch(mapped)
                    }
                    Log.d(TAG, "Invidious search returned 0 items on $base for '$query'")
                }
            }
        }
        return null
    }

    suspend fun resolveStreams(
        videoId: String,
        displayName: String,
        resolverId: String
    ): List<StreamSource> {
        if (videoId.isBlank()) return emptyList()
        for (base in instances()) {
            val url = "$base/api/v1/videos/$videoId"
            when (val res = fetchText(http, url, skipCache = true)) {
                is FetchResult.Fail -> {
                    Log.w(TAG, "Invidious streams($videoId) failed on $base: ${res.reason}")
                    if (res.networkBlocked) return emptyList()
                    cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                }
                is FetchResult.Ok -> {
                    val parsed = try {
                        json.decodeFromString<InvidiousVideo>(res.body)
                    } catch (e: Exception) {
                        Log.w(TAG, "Invidious streams($videoId) parse error on $base: ${e.message}")
                        cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                        continue
                    }
                    if (!parsed.error.isNullOrBlank()) {
                        Log.w(TAG, "Invidious streams($videoId) API error on $base: ${parsed.error}")
                        cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                        continue
                    }
                    val now = System.currentTimeMillis()
                    val audio = parsed.adaptiveFormats.asSequence()
                        .filter { it.type?.startsWith("audio/", ignoreCase = true) == true }
                        .mapNotNull { fmt ->
                            val resolved = resolveHttpUrl(fmt.url, base) ?: return@mapNotNull null
                            val bitrate = fmt.bitrate?.contentOrNull?.toIntOrNull() ?: 0
                            StreamSource(
                                url = resolved,
                                provider = displayName,
                                resolverId = resolverId,
                                mimeType = fmt.type,
                                bitrate = bitrate,
                                expiresAt = expiryOf(resolved, now)
                            )
                        }
                        .sortedWith(
                            compareByDescending<StreamSource> { it.url.startsWith("https://") }
                                .thenByDescending { it.bitrate }
                        )
                        .toList()
                    val muxed = parsed.formatStreams.asSequence()
                        .mapNotNull { fmt ->
                            val resolved = resolveHttpUrl(fmt.url, base) ?: return@mapNotNull null
                            val bitrate = fmt.bitrate?.contentOrNull?.toIntOrNull() ?: 0
                            StreamSource(
                                url = resolved,
                                provider = displayName,
                                resolverId = resolverId,
                                mimeType = fmt.type ?: fmt.container,
                                bitrate = bitrate,
                                expiresAt = expiryOf(resolved, now)
                            )
                        }
                        .sortedWith(
                            compareByDescending<StreamSource> { it.url.startsWith("https://") }
                                .thenBy { it.bitrate }
                        )
                        .toList()
                    val hls = if (hlsSupported) {
                        parsed.hlsUrl?.let { resolveHttpUrl(it, base) }?.let { hlsUrl ->
                            listOf(
                                StreamSource(
                                    url = hlsUrl,
                                    provider = displayName,
                                    resolverId = resolverId,
                                    mimeType = "application/x-mpegURL",
                                    expiresAt = now + 2 * 60 * 60 * 1000L
                                )
                            )
                        }.orEmpty()
                    } else {
                        emptyList()
                    }
                    val combined = (audio + muxed + hls).distinctBy { it.url }
                    if (combined.isNotEmpty()) {
                        lastHealthy = base
                        cooldowns.remove(base)
                        Log.d(
                            TAG,
                            "Invidious resolved $videoId via $base: audio=${audio.size} muxed=${muxed.size} hls=${hls.size}"
                        )
                        return combined
                    }
                    Log.w(
                        TAG,
                        "Invidious streams($videoId) on $base had no playable formats (live=${parsed.liveNow}, hlsPresent=${!parsed.hlsUrl.isNullOrBlank()}, hlsSupported=$hlsSupported)"
                    )
                }
            }
        }
        return emptyList()
    }

    companion object {
        val INVIDIOUS_DEFAULTS = listOf(
            "https://inv.nadeko.net",
            "https://invidious.nerdvpn.de",
            "https://yewtu.be",
            "https://invidious.privacyredirect.com"
        )
    }
}

class PipedApi(client: OkHttpClient, private val settings: SettingsStore) {
    private val http = client.newBuilder()
        .callTimeout(INSTANCE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()
    private val invidious = InvidiousApi(client, settings)
    private val cooldowns = ConcurrentHashMap<String, Long>()
    @Volatile
    private var lastHealthy: String? = null

    fun instances(): List<String> {
        val extra = buildList {
            BuildConfig.PIPED_INSTANCES.split(',', '\n').forEach { add(it) }
            settings.pipedInstances.value.split(',', '\n').forEach { add(it) }
            settings.customResolvers.value.split(',', '\n').forEach { add(it) }
        }
        return prioritizeInstances(extra + DEFAULTS, lastHealthy, cooldowns)
    }

    suspend fun search(query: String, filter: String, limit: Int): PipedSearch? {
        for (base in instances()) {
            val url = "$base/search".toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("q", query)
                ?.addQueryParameter("filter", filter)
                ?.build()
                ?.toString()
                ?: continue
            when (val res = fetchText(http, url, skipCache = false)) {
                is FetchResult.Fail -> {
                    Log.w(TAG, "Piped search($filter) failed on $base: ${res.reason}")
                    if (res.networkBlocked) return null
                    cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                }
                is FetchResult.Ok -> {
                    val parsed = try {
                        json.decodeFromString<PipedSearch>(res.body)
                    } catch (e: Exception) {
                        Log.w(TAG, "Piped search($filter) parse error on $base: ${e.message}")
                        cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                        continue
                    }
                    if (parsed.items.isNotEmpty()) {
                        lastHealthy = base
                        cooldowns.remove(base)
                        return parsed.copy(items = parsed.items.take(limit))
                    }
                    Log.d(TAG, "Piped search($filter) returned 0 items on $base for '$query'")
                }
            }
        }
        Log.i(TAG, "All Piped instances failed/empty for search($filter, '$query'); falling back to Invidious")
        return invidious.search(query, limit)
    }

    suspend fun streams(videoId: String): PipedStreams? {
        val (parsed, _) = fetchPipedStreams(videoId) ?: return null
        return parsed
    }

    private suspend fun fetchPipedStreams(videoId: String): Pair<PipedStreams, String>? {
        if (videoId.isBlank()) return null
        for (base in instances()) {
            when (val res = fetchText(http, "$base/streams/$videoId", skipCache = true)) {
                is FetchResult.Fail -> {
                    Log.w(TAG, "Piped streams($videoId) failed on $base: ${res.reason}")
                    if (res.networkBlocked) return null
                    cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                }
                is FetchResult.Ok -> {
                    val parsed = try {
                        json.decodeFromString<PipedStreams>(res.body)
                    } catch (e: Exception) {
                        Log.w(TAG, "Piped streams($videoId) parse error on $base: ${e.message}")
                        cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                        continue
                    }
                    val apiErr = parsed.error ?: parsed.message
                    if (!apiErr.isNullOrBlank()) {
                        Log.w(TAG, "Piped streams($videoId) API error on $base: $apiErr")
                        cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                        continue
                    }
                    val hasPlayableAudio = parsed.audioStreams.any {
                        !it.videoOnly && resolveHttpUrl(it.url, base) != null
                    }
                    val hasPlayableMuxed = parsed.videoStreams.any {
                        !it.videoOnly && resolveHttpUrl(it.url, base) != null
                    }
                    val hasPlayableHls = hlsSupported &&
                        parsed.hls?.let { resolveHttpUrl(it, base) } != null
                    if (hasPlayableAudio || hasPlayableMuxed || hasPlayableHls) {
                        lastHealthy = base
                        cooldowns.remove(base)
                        return parsed to base
                    }
                    Log.w(
                        TAG,
                        "Piped streams($videoId) on $base had no playable streams (audio=${parsed.audioStreams.size}, video=${parsed.videoStreams.size}, hlsPresent=${!parsed.hls.isNullOrBlank()}, hlsSupported=$hlsSupported, live=${parsed.livestream})"
                    )
                }
            }
        }
        return null
    }

    internal suspend fun resolveStreamsWithFallback(
        videoId: String,
        displayName: String,
        resolverId: String
    ): List<StreamSource> {
        val piped = fetchPipedStreams(videoId)
        if (piped != null) {
            val (info, base) = piped
            val sources = info.toStreamSources(base, displayName, resolverId)
            if (sources.isNotEmpty()) return sources
        }
        Log.i(TAG, "Falling back to Invidious for videoId=$videoId")
        return invidious.resolveStreams(videoId, displayName, resolverId)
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
    val trimmed = raw.trim()
    if (trimmed.matches(Regex("^[A-Za-z0-9_-]{11}$"))) return trimmed
    if (!trimmed.contains("watch") &&
        !trimmed.contains("youtu.be/") &&
        !trimmed.contains("/shorts/") &&
        !trimmed.contains("/embed/") &&
        !trimmed.contains("/live/")
    ) return null
    val fromQuery = trimmed.substringAfter("v=", "").substringBefore('&')
    if (fromQuery.isNotBlank()) return fromQuery
    val last = trimmed.substringAfterLast('/').substringBefore('?')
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
        if (item.type.isNotBlank() && item.type !in setOf("stream", "video")) return@mapNotNull null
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

private fun PipedStreams.toStreamSources(
    base: String,
    displayName: String,
    resolverId: String
): List<StreamSource> {
    val now = System.currentTimeMillis()
    val audio = audioStreams.asSequence()
        .filter { !it.videoOnly }
        .mapNotNull { s ->
            val url = resolveHttpUrl(s.url, base) ?: return@mapNotNull null
            if (url.startsWith("http://")) {
                Log.w(TAG, "Cleartext http:// audio stream from $base may fail under usesCleartextTraffic=false")
            }
            StreamSource(
                url = url,
                provider = displayName,
                resolverId = resolverId,
                mimeType = s.mimeType,
                bitrate = s.bitrate,
                expiresAt = expiryOf(url, now)
            )
        }
        .sortedWith(
            compareByDescending<StreamSource> { it.url.startsWith("https://") }
                .thenByDescending { it.bitrate }
        )
        .toList()
    val muxed = videoStreams.asSequence()
        .filter { !it.videoOnly }
        .mapNotNull { s ->
            val url = resolveHttpUrl(s.url, base) ?: return@mapNotNull null
            StreamSource(
                url = url,
                provider = displayName,
                resolverId = resolverId,
                mimeType = s.mimeType,
                bitrate = s.bitrate,
                expiresAt = expiryOf(url, now)
            )
        }
        .sortedWith(
            compareByDescending<StreamSource> { it.url.startsWith("https://") }
                .thenBy { it.bitrate }
        )
        .toList()
    val hlsSource = if (hlsSupported) {
        hls?.let { resolveHttpUrl(it, base) }?.let { hlsUrl ->
            listOf(
                StreamSource(
                    url = hlsUrl,
                    provider = displayName,
                    resolverId = resolverId,
                    mimeType = "application/x-mpegURL",
                    expiresAt = now + 2 * 60 * 60 * 1000L
                )
            )
        }.orEmpty()
    } else {
        emptyList()
    }
    Log.d(
        TAG,
        "Piped resolved via $base: audio=${audio.size} muxed=${muxed.size} hls=${hlsSource.size}"
    )
    return (audio + muxed + hlsSource).distinctBy { it.url }
}

class YouTubeMusicResolver(private val api: PipedApi) : AudioResolver {
    override val id = "ytmusic"
    override val displayName = "YouTube Music"

    override suspend fun search(query: String, limit: Int): List<RemoteTrack> =
        api.search(query, "music_songs", limit)?.toTracks(displayName, id, limit).orEmpty()

    override suspend fun resolve(remoteId: String): List<StreamSource> =
        api.resolveStreamsWithFallback(remoteId, displayName, id)
}

class PipedResolver(private val api: PipedApi) : AudioResolver {
    override val id = "piped"
    override val displayName = "Piped"

    override suspend fun search(query: String, limit: Int): List<RemoteTrack> =
        api.search(query, "videos", limit)?.toTracks(displayName, id, limit).orEmpty()

    override suspend fun resolve(remoteId: String): List<StreamSource> =
        api.resolveStreamsWithFallback(remoteId, displayName, id)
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
            .map { r ->
                async {
                    try {
                        r.search(query, limit)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Search failed in resolver=${r.displayName}: ${e.message}")
                        emptyList()
                    }
                }
            }
            .awaitAll()
            .flatten()
    }

    suspend fun resolve(
        track: TrackEntity,
        excludeUrls: Set<String> = emptySet(),
        forceRefresh: Boolean = false
    ): List<StreamSource> {
        val now = System.currentTimeMillis()
        val stored = track.streamUrl?.takeIf { url ->
            url.isNotBlank() &&
                url !in excludeUrls &&
                (track.streamExpiresAt == 0L || track.streamExpiresAt > now + 60_000L)
        }?.let { url ->
            listOf(
                StreamSource(
                    url = url,
                    provider = track.provider ?: "saved",
                    resolverId = track.resolverId ?: "",
                    isPreview = track.previewOnly,
                    expiresAt = track.streamExpiresAt
                )
            )
        }.orEmpty()

        val preview = track.previewUrl?.takeIf {
            it.isNotBlank() && it !in excludeUrls
        }?.let {
            listOf(StreamSource(url = it, provider = track.provider ?: "preview", isPreview = true))
        }.orEmpty()

        // Reuse valid cached full stream immediately when not forcing refresh
        if (!forceRefresh && stored.isNotEmpty() && !track.previewOnly && track.streamExpiresAt > now + 60_000L) {
            Log.d(TAG, "Using valid stored stream for id=${track.id}")
            return (stored + preview).distinctBy { it.url }
        }

        val fresh = try {
            val res = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { resolveFresh(track) }
            if (res == null) {
                Log.w(TAG, "resolveFresh timed out after ${RESOLVE_TIMEOUT_MS}ms for id=${track.id} title='${track.title}'")
                emptyList()
            } else {
                res
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "resolveFresh failed for id=${track.id}", e)
            emptyList()
        }.filter { it.url !in excludeUrls }

        val combined = (fresh + stored + preview).distinctBy { it.url }
        if (combined.isEmpty()) {
            Log.w(
                TAG,
                "No streams resolved for id=${track.id} title='${track.title}' artist='${track.artist}' hasPreview=${!track.previewUrl.isNullOrBlank()} excluded=${excludeUrls.size}"
            )
        }
        return combined
    }

    private suspend fun resolveFresh(track: TrackEntity): List<StreamSource> {
        val triedRemoteIds = HashSet<String>()
        val remoteId = track.id.substringAfter(':', "")
        val idPrefix = track.id.substringBefore(':')
        val directResolver = resolvers.firstOrNull { it.displayName == idPrefix }
        if (remoteId.isNotBlank() && directResolver != null) {
            triedRemoteIds += remoteId
            val directSources = try {
                directResolver.resolve(remoteId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Direct resolve failed for ${directResolver.displayName}:$remoteId: ${e.message}")
                emptyList()
            }
            if (directSources.isNotEmpty()) return directSources
            Log.w(TAG, "Direct resolve returned empty for ${directResolver.displayName}:$remoteId; trying search fallback")
        }

        val primaryQuery = listOf(track.title, track.artist)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .trim()
        if (primaryQuery.isBlank()) {
            Log.w(TAG, "Cannot search-resolve track id=${track.id}: title and artist are blank")
            return emptyList()
        }
        val simplifiedQuery = buildSimplifiedQuery(track.title, track.artist)
        val queries = listOfNotNull(
            primaryQuery,
            simplifiedQuery.takeIf { it.isNotBlank() && it != primaryQuery }
        )

        for (query in queries) {
            for (r in resolvers) {
                val results = try {
                    r.search(query, 8)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Resolver ${r.displayName} search error for '$query': ${e.message}")
                    emptyList()
                }
                if (results.isEmpty()) {
                    Log.d(TAG, "Resolver ${r.displayName} returned 0 search results for '$query'")
                    continue
                }
                val ranked = results
                    .map { it to score(track, it) }
                    .filter { (_, s) -> s > 0 }
                    .sortedByDescending { (_, s) -> s }
                    .take(3)
                if (ranked.isEmpty()) {
                    val topScore = results.maxOfOrNull { score(track, it) } ?: 0
                    Log.w(
                        TAG,
                        "Resolver ${r.displayName} returned ${results.size} candidates for '$query' but none scored > 0 (top=$topScore)"
                    )
                    continue
                }
                for ((candidate, candidateScore) in ranked) {
                    if (!triedRemoteIds.add(candidate.remoteId)) continue
                    val sources = try {
                        r.resolve(candidate.remoteId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Resolver ${r.displayName} failed resolving candidate ${candidate.remoteId}: ${e.message}")
                        emptyList()
                    }
                    if (sources.isNotEmpty()) {
                        Log.d(
                            TAG,
                            "Resolved '${track.title}' via ${r.displayName} candidate=${candidate.remoteId} score=$candidateScore sources=${sources.size}"
                        )
                        return sources
                    }
                }
            }
        }
        return emptyList()
    }

    private fun buildSimplifiedQuery(title: String, artist: String): String {
        val cleanTitle = title
            .replace(Regex("\\(.*?\\)|\\[.*?\\]"), " ")
            .replace(Regex("\\s+(feat\\.?|ft\\.?)\\s+.*$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        val cleanArtist = artist
            .substringBefore(',')
            .substringBefore('&')
            .replace(Regex("\\s+(feat\\.?|ft\\.?)\\s+.*$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        return listOf(cleanTitle, cleanArtist).filter { it.isNotBlank() }.joinToString(" ")
    }

    private fun normWords(s: String): Set<String> =
        s.lowercase()
            .replace(Regex("\\(.*?\\)|\\[.*?\\]"), " ")
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 2 }
            .toSet()

    private fun score(track: TrackEntity, candidate: RemoteTrack): Int {
        val a = normText(track.title)
        val b = normText(candidate.title)
        if (a.isBlank() || b.isBlank()) return 0
        val titleScore = when {
            a == b -> 4
            a.contains(b) || b.contains(a) -> 2
            else -> {
                val ta = normWords(track.title)
                val tb = normWords(candidate.title)
                val overlap = if (ta.isEmpty()) 0.0 else ta.intersect(tb).size.toDouble() / ta.size
                if (overlap >= 0.6) 1 else 0
            }
        }
        if (titleScore == 0) return 0
        val aa = normText(track.artist)
        val ba = normText(candidate.artist)
        val artistScore = when {
            aa.isBlank() -> 0
            ba.isNotBlank() && (aa.contains(ba) || ba.contains(aa)) -> 2
            b.contains(aa) -> 1
            else -> 0
        }
        var total = titleScore + artistScore
        if (track.durationMs > 0 && candidate.durationMs > 0) {
            val diff = kotlin.math.abs(track.durationMs - candidate.durationMs)
            total += when {
                diff <= 8_000 -> 1
                diff > 45_000 -> -1
                else -> 0
            }
        }
        return total
    }
}
