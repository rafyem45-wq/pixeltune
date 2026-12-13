package com.pixeltunes.data.provider

import android.security.NetworkSecurityPolicy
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
import kotlinx.serialization.json.JsonObject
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

private const val DIAG_TAG = "PixelTunesDiag"
private const val INSTANCE_CONNECT_TIMEOUT_MS = 4_000L
private const val INSTANCE_READ_TIMEOUT_MS = 8_000L
private const val INSTANCE_TIMEOUT_MS = 9_000L
private const val INSTANCE_COOLDOWN_MS = 60_000L
private const val RESOLVE_TIMEOUT_MS = 45_000L
private const val MAX_SEARCH_PIPED_INSTANCES = 5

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
    val expiresAt: Long = 0L,
    val headers: Map<String, String> = emptyMap()
)

interface AudioResolver {
    val id: String
    val displayName: String
    suspend fun search(query: String, limit: Int = 15): List<RemoteTrack>
    suspend fun resolve(remoteId: String): List<StreamSource>
    suspend fun resolve(remoteId: String, excludeUrls: Set<String>): List<StreamSource> = resolve(remoteId)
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
    val duration: JsonPrimitive? = null
)

@Serializable
data class PipedStreams(
    val title: String = "",
    val uploader: String = "",
    val thumbnailUrl: String? = null,
    val duration: JsonPrimitive? = null,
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
    val bitrate: JsonPrimitive? = null,
    val codec: String? = null,
    val quality: String? = null,
    val videoOnly: Boolean? = null
)

@Serializable
data class InvidiousSearchItem(
    val type: String = "",
    val title: String = "",
    val videoId: String = "",
    val author: String = "",
    val lengthSeconds: JsonPrimitive? = null,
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
    val lengthSeconds: JsonPrimitive? = null,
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

private fun JsonPrimitive?.asIntOrZero(): Int =
    this?.contentOrNull?.toDoubleOrNull()?.toInt() ?: 0

private sealed class FetchResult {
    data class Ok(val body: String, val httpCode: Int) : FetchResult()
    data class Fail(
        val reason: String,
        val httpCode: Int? = null,
        val networkBlocked: Boolean = false
    ) : FetchResult()
}

private suspend fun fetchText(http: OkHttpClient, url: String, skipCache: Boolean): FetchResult {
    val result = try {
        withTimeoutOrNull(INSTANCE_TIMEOUT_MS) {
            suspendCancellableCoroutine<FetchResult> { cont ->
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Accept-Language", "en-US,en;q=0.9")
                if (skipCache) reqBuilder.cacheControl(CacheControl.FORCE_NETWORK)
                val call = http.newCall(reqBuilder.build())
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        val msg = e.message ?: e.javaClass.simpleName
                        val blocked = msg.contains("Wi-Fi only", ignoreCase = true)
                        if (cont.isActive) {
                            cont.resume(FetchResult.Fail("${e.javaClass.simpleName}: $msg", networkBlocked = blocked))
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.use { r ->
                            val ct = r.header("Content-Type").orEmpty()
                            if (!r.isSuccessful) {
                                val errSnippet = try {
                                    r.body?.string()?.trim()?.take(200)?.replace(Regex("\\s+"), " ").orEmpty()
                                } catch (_: Exception) {
                                    ""
                                }
                                val detail = buildString {
                                    append("HTTP ").append(r.code)
                                    if (r.message.isNotBlank()) append(' ').append(r.message)
                                    if (errSnippet.isNotBlank()) append(" body=").append(errSnippet)
                                }
                                if (cont.isActive) {
                                    cont.resume(FetchResult.Fail(detail, httpCode = r.code))
                                }
                                return
                            }
                            val body = try {
                                r.body?.string()
                            } catch (e: Exception) {
                                if (cont.isActive) {
                                    cont.resume(FetchResult.Fail("HTTP ${r.code} read error: ${e.message}", httpCode = r.code))
                                }
                                return
                            }
                            if (body.isNullOrBlank()) {
                                if (cont.isActive) {
                                    cont.resume(FetchResult.Fail("HTTP ${r.code} empty response body", httpCode = r.code))
                                }
                                return
                            }
                            val trimmed = body.trimStart()
                            if (ct.contains("text/html", ignoreCase = true) ||
                                ct.contains("application/xhtml", ignoreCase = true) ||
                                trimmed.startsWith("<")
                            ) {
                                val snippet = trimmed.take(120).replace(Regex("\\s+"), " ")
                                if (cont.isActive) {
                                    cont.resume(
                                        FetchResult.Fail(
                                            "HTTP ${r.code} non-JSON response (ct=$ct): $snippet",
                                            httpCode = r.code
                                        )
                                    )
                                }
                                return
                            }
                            if (cont.isActive) cont.resume(FetchResult.Ok(body, r.code))
                        }
                    }
                })
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        FetchResult.Fail("${e.javaClass.simpleName}: ${e.message}")
    }
    return result ?: FetchResult.Fail("timeout after ${INSTANCE_TIMEOUT_MS}ms")
}

private fun extractJsonError(body: String): String? {
    val trimmed = body.trimStart()
    if (!trimmed.startsWith("{")) return null
    return try {
        val obj = json.decodeFromString<JsonObject>(trimmed)
        val err = (obj["error"] as? JsonPrimitive)?.contentOrNull
            ?: (obj["message"] as? JsonPrimitive)?.contentOrNull
        err?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }
}

private fun resolveHttpUrl(raw: String, base: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val baseHttp = base.toHttpUrlOrNull()
    val candidate = when {
        trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true) -> trimmed
        trimmed.startsWith("//") -> "${if (baseHttp?.isHttps == false) "http" else "https"}:$trimmed"
        trimmed.startsWith("/") -> baseHttp?.resolve(trimmed)?.toString() ?: "${base.trimEnd('/')}$trimmed"
        else -> baseHttp?.resolve(trimmed)?.toString()
    } ?: return null
    val parsed = candidate.toHttpUrlOrNull() ?: return null
    if (!parsed.isHttps && baseHttp != null && baseHttp.isHttps && parsed.host.equals(baseHttp.host, ignoreCase = true)) {
        val upgraded = parsed.newBuilder().scheme("https")
        if (parsed.port == 80) upgraded.port(443)
        return upgraded.build().toString()
    }
    return parsed.toString()
}

private fun isStreamUrlPermitted(url: String): Boolean {
    val parsed = url.toHttpUrlOrNull() ?: return false
    if (parsed.isHttps) return true
    return try {
        NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(parsed.host)
    } catch (_: Throwable) {
        false
    }
}

private fun isHlsStream(url: String, mimeType: String?): Boolean {
    if (mimeType?.contains("mpegurl", ignoreCase = true) == true) return true
    val path = url.toHttpUrlOrNull()?.encodedPath?.lowercase() ?: url.lowercase()
    return path.endsWith(".m3u8") || path.contains(".m3u8?")
}

private fun streamHeadersFor(streamUrl: String, base: String): Map<String, String> {
    val streamHost = streamUrl.toHttpUrlOrNull()?.host?.lowercase()
    val baseHttp = base.toHttpUrlOrNull()
    val baseHost = baseHttp?.host?.lowercase()
    val sameInstanceOrSibling = streamHost != null && baseHost != null && (
        streamHost == baseHost ||
            streamHost.endsWith(".$baseHost") ||
            baseHost.substringAfter('.') == streamHost.substringAfter('.')
        )
    return if (sameInstanceOrSibling && baseHttp != null) {
        val origin = "${baseHttp.scheme}://${baseHttp.host}" +
            if ((baseHttp.isHttps && baseHttp.port != 443) || (!baseHttp.isHttps && baseHttp.port != 80)) ":${baseHttp.port}" else ""
        mapOf(
            "Accept" to "*/*",
            "Referer" to "$origin/",
            "Origin" to origin
        )
    } else {
        mapOf("Accept" to "*/*")
    }
}

private fun prioritizeInstances(
    raw: List<String>,
    lastHealthy: String?,
    cooldowns: ConcurrentHashMap<String, Long>
): List<String> {
    val now = System.currentTimeMillis()
    val clean = raw
        .asSequence()
        .map { it.trim().trimEnd('/') }
        .filter { it.isNotEmpty() }
        .map { if ("://" !in it) "https://$it" else it }
        .mapNotNull { candidate -> candidate.toHttpUrlOrNull()?.let { candidate } }
        .distinct()
        .toList()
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
        .connectTimeout(INSTANCE_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(INSTANCE_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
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
        val all = instances()
        if (all.isEmpty()) return null
        val ordered = if (lastHealthy != null && all.firstOrNull() == lastHealthy) {
            listOf(listOf(all.first())) + all.drop(1).chunked(2)
        } else {
            all.chunked(2)
        }
        for (batch in ordered) {
            val batchResults = coroutineScope {
                batch.map { base ->
                    async { base to searchOnInstance(base, query, limit) }
                }.awaitAll()
            }
            for ((base, result) in batchResults) {
                when (result) {
                    is SearchOutcome.Blocked -> return null
                    is SearchOutcome.Hit -> {
                        lastHealthy = base
                        cooldowns.remove(base)
                        return result.search
                    }
                    SearchOutcome.Miss -> Unit
                }
            }
        }
        return null
    }

    private sealed class SearchOutcome {
        data class Hit(val search: PipedSearch) : SearchOutcome()
        data object Miss : SearchOutcome()
        data object Blocked : SearchOutcome()
    }

    private suspend fun searchOnInstance(base: String, query: String, limit: Int): SearchOutcome {
        val url = "$base/api/v1/search".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("q", query)
            ?.addQueryParameter("type", "video")
            ?.build()
            ?.toString()
            ?: return SearchOutcome.Miss
        return when (val res = fetchText(http, url, skipCache = false)) {
            is FetchResult.Fail -> {
                Log.w(TAG, "Invidious search failed on $base: ${res.reason}")
                if (res.networkBlocked) return SearchOutcome.Blocked
                cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                SearchOutcome.Miss
            }
            is FetchResult.Ok -> {
                val apiErr = extractJsonError(res.body)
                if (apiErr != null) {
                    Log.w(TAG, "Invidious search API error on $base (HTTP ${res.httpCode}): $apiErr")
                    cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                    return SearchOutcome.Miss
                }
                val items = try {
                    json.decodeFromString<List<InvidiousSearchItem>>(res.body)
                } catch (e: Exception) {
                    Log.w(TAG, "Invidious search parse error on $base (HTTP ${res.httpCode}): ${e.message}")
                    cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                    return SearchOutcome.Miss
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
                    SearchOutcome.Hit(PipedSearch(mapped))
                } else {
                    Log.d(TAG, "Invidious search returned 0 items on $base for '$query'")
                    SearchOutcome.Miss
                }
            }
        }
    }

    private sealed class VideoOutcome {
        data class Ok(val sources: List<StreamSource>) : VideoOutcome()
        data object RetryProxy : VideoOutcome()
        data object Failed : VideoOutcome()
        data object Blocked : VideoOutcome()
    }

    private suspend fun fetchVideoStreams(
        base: String,
        videoId: String,
        displayName: String,
        resolverId: String,
        localProxy: Boolean
    ): VideoOutcome {
        val url = if (localProxy) "$base/api/v1/videos/$videoId?local=true" else "$base/api/v1/videos/$videoId"
        return when (val res = fetchText(http, url, skipCache = true)) {
            is FetchResult.Fail -> {
                Log.w(TAG, "Invidious streams($videoId, local=$localProxy) failed on $base: ${res.reason}")
                if (res.networkBlocked) return VideoOutcome.Blocked
                cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                VideoOutcome.Failed
            }
            is FetchResult.Ok -> {
                val parsed = try {
                    json.decodeFromString<InvidiousVideo>(res.body)
                } catch (e: Exception) {
                    val apiErr = extractJsonError(res.body)
                    Log.w(
                        TAG,
                        "Invidious streams($videoId, local=$localProxy) parse error on $base (HTTP ${res.httpCode}): ${apiErr ?: e.message}"
                    )
                    cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                    return VideoOutcome.Failed
                }
                if (!parsed.error.isNullOrBlank()) {
                    Log.w(TAG, "Invidious streams($videoId, local=$localProxy) API error on $base: ${parsed.error}")
                    cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                    return VideoOutcome.Failed
                }
                val now = System.currentTimeMillis()
                var skippedExpired = 0
                var skippedCleartext = 0
                val audio = parsed.adaptiveFormats.asSequence()
                    .filter { fmt ->
                        val t = fmt.type?.lowercase()
                        t?.startsWith("audio/") == true ||
                            (t == null && fmt.container?.lowercase() in setOf("m4a", "mp3", "ogg", "opus", "webm"))
                    }
                    .mapNotNull { fmt ->
                        val resolved = resolveHttpUrl(fmt.url, base) ?: return@mapNotNull null
                        if (!isStreamUrlPermitted(resolved)) {
                            skippedCleartext++
                            return@mapNotNull null
                        }
                        if (isHlsStream(resolved, fmt.type) && !hlsSupported) return@mapNotNull null
                        val exp = expiryOf(resolved, now)
                        if (exp <= now + 60_000L) {
                            skippedExpired++
                            return@mapNotNull null
                        }
                        val bitrate = fmt.bitrate?.contentOrNull?.toDoubleOrNull()?.toInt() ?: 0
                        StreamSource(
                            url = resolved,
                            provider = displayName,
                            resolverId = resolverId,
                            mimeType = fmt.type ?: fmt.container,
                            bitrate = bitrate,
                            expiresAt = exp,
                            headers = streamHeadersFor(resolved, base)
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
                        if (!isStreamUrlPermitted(resolved)) {
                            skippedCleartext++
                            return@mapNotNull null
                        }
                        if (isHlsStream(resolved, fmt.type) && !hlsSupported) return@mapNotNull null
                        val exp = expiryOf(resolved, now)
                        if (exp <= now + 60_000L) {
                            skippedExpired++
                            return@mapNotNull null
                        }
                        val bitrate = fmt.bitrate?.contentOrNull?.toDoubleOrNull()?.toInt() ?: 0
                        StreamSource(
                            url = resolved,
                            provider = displayName,
                            resolverId = resolverId,
                            mimeType = fmt.type ?: fmt.container,
                            bitrate = bitrate,
                            expiresAt = exp,
                            headers = streamHeadersFor(resolved, base)
                        )
                    }
                    .sortedWith(
                        compareByDescending<StreamSource> { it.url.startsWith("https://") }
                            .thenBy { it.bitrate }
                    )
                    .toList()
                val hls = if (hlsSupported) {
                    parsed.hlsUrl?.let { resolveHttpUrl(it, base) }
                        ?.takeIf { isStreamUrlPermitted(it) }
                        ?.let { hlsUrl ->
                            listOf(
                                StreamSource(
                                    url = hlsUrl,
                                    provider = displayName,
                                    resolverId = resolverId,
                                    mimeType = "application/x-mpegURL",
                                    expiresAt = now + 2 * 60 * 60 * 1000L,
                                    headers = streamHeadersFor(hlsUrl, base)
                                )
                            )
                        }.orEmpty()
                } else {
                    emptyList()
                }
                val combined = (audio + muxed + hls).distinctBy { it.url }
                if (combined.isNotEmpty()) {
                    Log.d(
                        TAG,
                        "Invidious resolved $videoId via $base (local=$localProxy): audio=${audio.size} muxed=${muxed.size} hls=${hls.size}"
                    )
                    VideoOutcome.Ok(combined)
                } else {
                    Log.w(
                        TAG,
                        "Invidious streams($videoId, local=$localProxy) on $base had no usable formats (live=${parsed.liveNow}, expired=$skippedExpired, cleartext=$skippedCleartext, hlsPresent=${!parsed.hlsUrl.isNullOrBlank()}, hlsSupported=$hlsSupported)"
                    )
                    if (!localProxy) VideoOutcome.RetryProxy else VideoOutcome.Failed
                }
            }
        }
    }

    suspend fun resolveStreams(
        videoId: String,
        displayName: String,
        resolverId: String,
        excludeUrls: Set<String> = emptySet()
    ): List<StreamSource> {
        if (videoId.isBlank()) return emptyList()
        val all = instances()
        if (all.isEmpty()) return emptyList()
        val ordered = if (lastHealthy != null && all.firstOrNull() == lastHealthy) {
            listOf(listOf(all.first())) + all.drop(1).chunked(2)
        } else {
            all.chunked(2)
        }
        for (batch in ordered) {
            val outcomes = coroutineScope {
                batch.map { base ->
                    async {
                        val direct = fetchVideoStreams(base, videoId, displayName, resolverId, localProxy = false)
                        when (direct) {
                            VideoOutcome.Blocked -> base to VideoOutcome.Blocked
                            VideoOutcome.Failed -> base to VideoOutcome.Failed
                            VideoOutcome.RetryProxy -> {
                                base to fetchVideoStreams(base, videoId, displayName, resolverId, localProxy = true)
                            }
                            is VideoOutcome.Ok -> {
                                val usable = direct.sources.filter { it.url !in excludeUrls }
                                if (usable.isNotEmpty()) {
                                    base to VideoOutcome.Ok(usable)
                                } else {
                                    Log.d(
                                        TAG,
                                        "Invidious direct streams($videoId) on $base all excluded (${direct.sources.size}); trying ?local=true proxy"
                                    )
                                    val proxied = fetchVideoStreams(base, videoId, displayName, resolverId, localProxy = true)
                                    if (proxied is VideoOutcome.Ok) {
                                        val usableProxy = proxied.sources.filter { it.url !in excludeUrls }
                                        base to if (usableProxy.isNotEmpty()) VideoOutcome.Ok(usableProxy) else VideoOutcome.Failed
                                    } else {
                                        base to proxied
                                    }
                                }
                            }
                        }
                    }
                }.awaitAll()
            }
            for ((base, outcome) in outcomes) {
                when (outcome) {
                    VideoOutcome.Blocked -> return emptyList()
                    is VideoOutcome.Ok -> {
                        lastHealthy = base
                        cooldowns.remove(base)
                        return outcome.sources
                    }
                    VideoOutcome.Failed, VideoOutcome.RetryProxy -> {
                        if (lastHealthy == base) lastHealthy = null
                    }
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
            "https://invidious.privacyredirect.com",
            "https://invidious.jing.rocks",
            "https://invidious.perennialte.ch"
        )
    }
}

class PipedApi(client: OkHttpClient, private val settings: SettingsStore) {
    private val http = client.newBuilder()
        .connectTimeout(INSTANCE_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(INSTANCE_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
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

    private sealed class SearchOutcome {
        data class Hit(val search: PipedSearch) : SearchOutcome()
        data object Miss : SearchOutcome()
        data object Blocked : SearchOutcome()
    }

    suspend fun search(query: String, filter: String, limit: Int): PipedSearch? {
        val candidates = instances().take(MAX_SEARCH_PIPED_INSTANCES)
        if (candidates.isNotEmpty()) {
            val ordered = if (lastHealthy != null && candidates.firstOrNull() == lastHealthy) {
                listOf(listOf(candidates.first())) + candidates.drop(1).chunked(2)
            } else {
                candidates.chunked(2)
            }
            for (batch in ordered) {
                val outcomes = coroutineScope {
                    batch.map { base -> async { base to searchOnInstance(base, query, filter, limit) } }.awaitAll()
                }
                for ((base, outcome) in outcomes) {
                    when (outcome) {
                        SearchOutcome.Blocked -> return null
                        is SearchOutcome.Hit -> {
                            lastHealthy = base
                            cooldowns.remove(base)
                            return outcome.search
                        }
                        SearchOutcome.Miss -> Unit
                    }
                }
            }
        }
        Log.i(TAG, "All Piped instances failed/empty for search($filter, '$query'); falling back to Invidious")
        return invidious.search(query, limit)
    }

    private suspend fun searchOnInstance(
        base: String,
        query: String,
        filter: String,
        limit: Int
    ): SearchOutcome {
        val url = "$base/search".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("q", query)
            ?.addQueryParameter("filter", filter)
            ?.build()
            ?.toString()
            ?: return SearchOutcome.Miss
        return when (val res = fetchText(http, url, skipCache = false)) {
            is FetchResult.Fail -> {
                Log.w(TAG, "Piped search($filter) failed on $base: ${res.reason}")
                if (res.networkBlocked) return SearchOutcome.Blocked
                cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                SearchOutcome.Miss
            }
            is FetchResult.Ok -> {
                val apiErr = extractJsonError(res.body)
                if (apiErr != null) {
                    Log.w(TAG, "Piped search($filter) API error on $base (HTTP ${res.httpCode}): $apiErr")
                    cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                    return SearchOutcome.Miss
                }
                val parsed = try {
                    json.decodeFromString<PipedSearch>(res.body)
                } catch (e: Exception) {
                    Log.w(TAG, "Piped search($filter) parse error on $base (HTTP ${res.httpCode}): ${e.message}")
                    cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                    return SearchOutcome.Miss
                }
                if (parsed.items.isNotEmpty()) {
                    val resolvedItems = parsed.items.take(limit).map { item ->
                        val resolvedThumb = item.thumbnail?.let { resolveHttpUrl(it, base) }
                        if (resolvedThumb != item.thumbnail) item.copy(thumbnail = resolvedThumb) else item
                    }
                    SearchOutcome.Hit(parsed.copy(items = resolvedItems))
                } else {
                    Log.d(TAG, "Piped search($filter) returned 0 items on $base for '$query'")
                    SearchOutcome.Miss
                }
            }
        }
    }

    suspend fun streams(videoId: String): PipedStreams? {
        if (videoId.isBlank()) return null
        for (base in instances()) {
            when (val res = fetchPipedOnInstance(base, videoId)) {
                is PipedFetchOutcome.Blocked -> return null
                is PipedFetchOutcome.Ok -> {
                    lastHealthy = base
                    cooldowns.remove(base)
                    return res.streams
                }
                PipedFetchOutcome.Failed -> Unit
            }
        }
        return null
    }

    private sealed class PipedFetchOutcome {
        data class Ok(val streams: PipedStreams) : PipedFetchOutcome()
        data object Failed : PipedFetchOutcome()
        data object Blocked : PipedFetchOutcome()
    }

    private suspend fun fetchPipedOnInstance(base: String, videoId: String): PipedFetchOutcome {
        return when (val res = fetchText(http, "$base/streams/$videoId", skipCache = true)) {
            is FetchResult.Fail -> {
                Log.w(TAG, "Piped streams($videoId) failed on $base: ${res.reason}")
                if (res.networkBlocked) return PipedFetchOutcome.Blocked
                cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                PipedFetchOutcome.Failed
            }
            is FetchResult.Ok -> {
                val parsed = try {
                    json.decodeFromString<PipedStreams>(res.body)
                } catch (e: Exception) {
                    val apiErr = extractJsonError(res.body)
                    Log.w(
                        TAG,
                        "Piped streams($videoId) parse error on $base (HTTP ${res.httpCode}): ${apiErr ?: e.message}"
                    )
                    cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                    return PipedFetchOutcome.Failed
                }
                val apiErr = parsed.error ?: parsed.message
                if (!apiErr.isNullOrBlank()) {
                    Log.w(TAG, "Piped streams($videoId) API error on $base (HTTP ${res.httpCode}): $apiErr")
                    cooldowns[base] = System.currentTimeMillis() + INSTANCE_COOLDOWN_MS
                    return PipedFetchOutcome.Failed
                }
                PipedFetchOutcome.Ok(parsed)
            }
        }
    }

    private suspend fun fetchPipedStreams(
        videoId: String,
        displayName: String,
        resolverId: String,
        excludeUrls: Set<String>
    ): List<StreamSource> {
        if (videoId.isBlank()) return emptyList()
        val all = instances()
        if (all.isEmpty()) return emptyList()
        val ordered = if (lastHealthy != null && all.firstOrNull() == lastHealthy) {
            listOf(listOf(all.first())) + all.drop(1).chunked(2)
        } else {
            all.chunked(2)
        }
        for (batch in ordered) {
            val results = coroutineScope {
                batch.map { base ->
                    async {
                        when (val res = fetchPipedOnInstance(base, videoId)) {
                            PipedFetchOutcome.Blocked -> Triple(base, true, emptyList())
                            PipedFetchOutcome.Failed -> Triple(base, false, emptyList())
                            is PipedFetchOutcome.Ok -> {
                                val sources = res.streams.toStreamSources(base, displayName, resolverId)
                                val usable = sources.filter { it.url !in excludeUrls }
                                if (usable.isEmpty() && sources.isNotEmpty()) {
                                    Log.w(
                                        TAG,
                                        "Piped streams($videoId) on $base yielded ${sources.size} stream(s), all excluded (excluded=${excludeUrls.size})"
                                    )
                                }
                                Triple(base, false, usable)
                            }
                        }
                    }
                }.awaitAll()
            }
            for ((base, blocked, usable) in results) {
                if (blocked) return emptyList()
                if (usable.isNotEmpty()) {
                    lastHealthy = base
                    cooldowns.remove(base)
                    return usable
                }
                if (lastHealthy == base) {
                    lastHealthy = null
                }
            }
        }
        return emptyList()
    }

    internal suspend fun resolveStreamsWithFallback(
        videoId: String,
        displayName: String,
        resolverId: String,
        excludeUrls: Set<String> = emptySet()
    ): List<StreamSource> {
        val pipedSources = fetchPipedStreams(videoId, displayName, resolverId, excludeUrls)
        if (pipedSources.isNotEmpty()) return pipedSources
        Log.i(TAG, "Falling back to Invidious for videoId=$videoId (excluded=${excludeUrls.size})")
        return invidious.resolveStreams(videoId, displayName, resolverId, excludeUrls)
    }

    companion object {
        val DEFAULTS = listOf(
            "https://pipedapi.kavin.rocks",
            "https://pipedapi.adminforge.de",
            "https://pipedapi.reallyaweso.me",
            "https://api.piped.private.coffee",
            "https://pipedapi.drgns.space",
            "https://pipedapi.ducks.party",
            "https://pipedapi.ngn.tf"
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
    val fromQuery = trimmed.substringAfter("v=", "")
        .substringBefore('&')
        .substringBefore('#')
        .trim()
    if (fromQuery.matches(Regex("^[A-Za-z0-9_-]{8,20}$"))) return fromQuery
    val last = trimmed.substringAfterLast('/')
        .substringBefore('?')
        .substringBefore('#')
        .trim()
    return last.takeIf { it.matches(Regex("^[A-Za-z0-9_-]{8,20}$")) }
}

private fun expiryOf(url: String, now: Long): Long {
    val parsed = url.toHttpUrlOrNull() ?: return now + 60 * 60 * 1000L
    val expire = parsed.queryParameter("expire")?.toLongOrNull()
        ?: parsed.queryParameter("expires")?.toLongOrNull()
    if (expire != null && expire > 0) {
        return if (expire > 10_000_000_000L) expire else expire * 1000L
    }
    return now + 60 * 60 * 1000L
}

private fun PipedSearch.toTracks(displayName: String, resolverId: String, limit: Int): List<RemoteTrack> {
    val seen = HashSet<String>()
    return items.asSequence().mapNotNull { item ->
        val typeLower = item.type.lowercase()
        if (typeLower.isNotBlank() && typeLower !in setOf("stream", "video", "song", "music")) {
            return@mapNotNull null
        }
        val id = youtubeVideoId(item.url) ?: return@mapNotNull null
        if (!seen.add(id)) return@mapNotNull null
        RemoteTrack(
            provider = displayName,
            remoteId = id,
            title = item.title,
            artist = item.uploaderName,
            album = null,
            durationMs = item.duration.asIntOrZero().coerceAtLeast(0) * 1000L,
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
    var skippedExpired = 0
    var skippedCleartext = 0
    val audio = audioStreams.asSequence()
        .filter { it.videoOnly != true }
        .mapNotNull { s ->
            val url = resolveHttpUrl(s.url, base) ?: return@mapNotNull null
            if (!isStreamUrlPermitted(url)) {
                skippedCleartext++
                return@mapNotNull null
            }
            if (isHlsStream(url, s.mimeType) && !hlsSupported) return@mapNotNull null
            val exp = expiryOf(url, now)
            if (exp <= now + 60_000L) {
                skippedExpired++
                return@mapNotNull null
            }
            StreamSource(
                url = url,
                provider = displayName,
                resolverId = resolverId,
                mimeType = s.mimeType,
                bitrate = s.bitrate.asIntOrZero(),
                expiresAt = exp,
                headers = streamHeadersFor(url, base)
            )
        }
        .sortedWith(
            compareByDescending<StreamSource> { it.url.startsWith("https://") }
                .thenByDescending { it.bitrate }
        )
        .toList()
    val muxed = videoStreams.asSequence()
        .filter { it.videoOnly != true }
        .mapNotNull { s ->
            val url = resolveHttpUrl(s.url, base) ?: return@mapNotNull null
            if (!isStreamUrlPermitted(url)) {
                skippedCleartext++
                return@mapNotNull null
            }
            if (isHlsStream(url, s.mimeType) && !hlsSupported) return@mapNotNull null
            val exp = expiryOf(url, now)
            if (exp <= now + 60_000L) {
                skippedExpired++
                return@mapNotNull null
            }
            StreamSource(
                url = url,
                provider = displayName,
                resolverId = resolverId,
                mimeType = s.mimeType,
                bitrate = s.bitrate.asIntOrZero(),
                expiresAt = exp,
                headers = streamHeadersFor(url, base)
            )
        }
        .sortedWith(
            compareByDescending<StreamSource> { it.url.startsWith("https://") }
                .thenBy { it.bitrate }
        )
        .toList()
    val hlsSource = if (hlsSupported) {
        hls?.let { resolveHttpUrl(it, base) }
            ?.takeIf { isStreamUrlPermitted(it) }
            ?.let { hlsUrl ->
                listOf(
                    StreamSource(
                        url = hlsUrl,
                        provider = displayName,
                        resolverId = resolverId,
                        mimeType = "application/x-mpegURL",
                        expiresAt = now + 2 * 60 * 60 * 1000L,
                        headers = streamHeadersFor(hlsUrl, base)
                    )
                )
            }.orEmpty()
    } else {
        emptyList()
    }
    if (audio.isEmpty() && muxed.isEmpty() && hlsSource.isEmpty()) {
        Log.w(
            TAG,
            "Piped streams on $base had 0 usable streams (rawAudio=${audioStreams.size}, rawVideo=${videoStreams.size}, expired=$skippedExpired, cleartext=$skippedCleartext, hlsPresent=${!hls.isNullOrBlank()}, hlsSupported=$hlsSupported, live=$livestream)"
        )
    } else {
        Log.d(
            TAG,
            "Piped resolved via $base: audio=${audio.size} muxed=${muxed.size} hls=${hlsSource.size} (expired=$skippedExpired, cleartext=$skippedCleartext)"
        )
    }
    return (audio + muxed + hlsSource).distinctBy { it.url }
}

class YouTubeMusicResolver(private val api: PipedApi) : AudioResolver {
    override val id = "ytmusic"
    override val displayName = "YouTube Music"

    override suspend fun search(query: String, limit: Int): List<RemoteTrack> =
        api.search(query, "music_songs", limit)?.toTracks(displayName, id, limit).orEmpty()

    override suspend fun resolve(remoteId: String): List<StreamSource> =
        resolve(remoteId, emptySet())

    override suspend fun resolve(remoteId: String, excludeUrls: Set<String>): List<StreamSource> =
        api.resolveStreamsWithFallback(remoteId, displayName, id, excludeUrls)
}

class PipedResolver(private val api: PipedApi) : AudioResolver {
    override val id = "piped"
    override val displayName = "Piped"

    override suspend fun search(query: String, limit: Int): List<RemoteTrack> =
        api.search(query, "videos", limit)?.toTracks(displayName, id, limit).orEmpty()

    override suspend fun resolve(remoteId: String): List<StreamSource> =
        resolve(remoteId, emptySet())

    override suspend fun resolve(remoteId: String, excludeUrls: Set<String>): List<StreamSource> =
        api.resolveStreamsWithFallback(remoteId, displayName, id, excludeUrls)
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
                isStreamUrlPermitted(url) &&
                !track.previewOnly &&
                track.streamExpiresAt > now + 60_000L
        }?.let { url ->
            listOf(
                StreamSource(
                    url = url,
                    provider = track.provider ?: "saved",
                    resolverId = track.resolverId ?: "",
                    isPreview = false,
                    expiresAt = track.streamExpiresAt
                )
            )
        }.orEmpty()

        val preview = track.previewUrl?.takeIf {
            it.isNotBlank() && it !in excludeUrls && isStreamUrlPermitted(it)
        }?.let {
            listOf(StreamSource(url = it, provider = track.provider ?: "preview", isPreview = true))
        }.orEmpty()

        // Reuse valid cached full stream immediately when not forcing refresh
        if (!forceRefresh && stored.isNotEmpty()) {
            Log.d(TAG, "Using valid stored stream for id=${track.id} expiresInSec=${(track.streamExpiresAt - now) / 1000}")
            return (stored + preview).distinctBy { it.url }
        }

        val fresh = try {
            val res = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { resolveFresh(track, excludeUrls) }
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
        }.filter { it.url !in excludeUrls && isStreamUrlPermitted(it.url) }

        val combined = (fresh + stored + preview).distinctBy { it.url }
        if (combined.isEmpty()) {
            Log.w(
                TAG,
                "No streams resolved for id=${track.id} title='${track.title}' artist='${track.artist}' hasPreview=${!track.previewUrl.isNullOrBlank()} excluded=${excludeUrls.size}"
            )
        }
        return combined
    }

    private suspend fun resolveFresh(track: TrackEntity, excludeUrls: Set<String>): List<StreamSource> {
        val triedRemoteIds = HashSet<String>()
        val remoteId = track.id.substringAfter(':', "")
        val idPrefix = track.id.substringBefore(':')
        val directResolver = resolvers.firstOrNull { it.displayName == idPrefix }
        if (remoteId.isNotBlank() && directResolver != null) {
            triedRemoteIds += remoteId
            val directSources = try {
                directResolver.resolve(remoteId, excludeUrls)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Direct resolve failed for ${directResolver.displayName}:$remoteId: ${e.message}")
                emptyList()
            }.filter { it.url !in excludeUrls }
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

        val orderedResolvers = if (!track.resolverId.isNullOrBlank()) {
            resolvers.sortedByDescending { it.id == track.resolverId }
        } else {
            resolvers
        }

        for (query in queries) {
            for (r in orderedResolvers) {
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
                        r.resolve(candidate.remoteId, excludeUrls)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Resolver ${r.displayName} failed resolving candidate ${candidate.remoteId}: ${e.message}")
                        emptyList()
                    }.filter { it.url !in excludeUrls }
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
            .replace(Regex("\\s+-\\s+(remaster(ed)?|radio edit|single version|album version|explicit|clean|live).*$", RegexOption.IGNORE_CASE), "")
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

    private fun normWords(s: String): Set<String> {
        val stopWords = setOf(
            "official", "video", "audio", "music", "lyric", "lyrics", "visualizer",
            "remastered", "remaster", "edit", "version", "explicit", "clean", "hd", "hq"
        )
        return s.lowercase()
            .replace(Regex("\\(.*?\\)|\\[.*?\\]"), " ")
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 2 && it !in stopWords }
            .toSet()
    }
    private fun score(track: TrackEntity, candidate: RemoteTrack): Int {
        val a = normText(track.title)
        val b = normText(candidate.title)
        if (b.isBlank()) return 0
            val titleScore = when {
                a.isBlank() -> 1
                a == b -> 4
                a.contains(b) || b.contains(a) -> 3
                else -> {
                    val ta = normWords(track.title)
                    val tb = normWords(candidate.title)
                    val overlap = if (ta.isEmpty()) 0.0 else ta.intersect(tb).size.toDouble() / ta.size
                    when {
                        overlap >= 0.5 -> 2
                        overlap > 0.0 -> 1
                        else -> 0
                    }
                }
            }
            if (titleScore == 0) return 0
                val aa = normText(track.artist)
                val aaPrimary = normText(track.artist.substringBefore(',').substringBefore('&'))
                val ba = normText(candidate.artist.replace(Regex("\\s*-\\s*Topic$", RegexOption.IGNORE_CASE), ""))
                val artistScore = when {
                    aa.isBlank() -> 1
                    ba.isNotBlank() && (aa.contains(ba) || ba.contains(aa)) -> 2
                    aaPrimary.isNotBlank() && ba.isNotBlank() && (aaPrimary.contains(ba) || ba.contains(aaPrimary)) -> 2
                    b.contains(aa) || (aaPrimary.isNotBlank() && b.contains(aaPrimary)) -> 1
                    else -> 0
                }
                var total = titleScore + artistScore
                if (track.durationMs > 0 && candidate.durationMs > 0) {
                    val diff = kotlin.math.abs(track.durationMs - candidate.durationMs)
                    total += when {
                        diff <= 10_000 -> 1
                        diff > 60_000 -> -1
                        else -> 0
                    }
                }
                return total
    }
