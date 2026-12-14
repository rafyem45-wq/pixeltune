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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

private const val TAG = "PixelTunesResolver"
private const val DIAG_TAG = "PixelTunesDiag"
private const val INSTANCE_CONNECT_TIMEOUT_MS = 4_000L
private const val INSTANCE_READ_TIMEOUT_MS = 8_000L
private const val INSTANCE_TIMEOUT_MS = 9_000L
private const val INSTANCE_COOLDOWN_MS = 60_000L
private const val RESOLVE_TIMEOUT_MS = 45_000L
private const val MAX_SEARCH_PIPED_INSTANCES = 5
private const val INNERTUBE_TIMEOUT_MS = 12_000L

private val resolverJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
}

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

private suspend fun fetchText(
    http: OkHttpClient,
    url: String,
    skipCache: Boolean,
    headers: Map<String, String> = emptyMap(),
    timeoutMs: Long = INSTANCE_TIMEOUT_MS
): FetchResult {
    val result = try {
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<FetchResult> { cont ->
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Accept-Language", "en-US,en;q=0.9")
                headers.forEach { (k, v) -> reqBuilder.header(k, v) }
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
    return result ?: FetchResult.Fail("timeout after ${timeoutMs}ms")
}

private suspend fun postJson(
    http: OkHttpClient,
    url: String,
    bodyJson: String,
    headers: Map<String, String> = emptyMap(),
    timeoutMs: Long = INSTANCE_TIMEOUT_MS,
    skipCache: Boolean = true
): FetchResult {
    val result = try {
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<FetchResult> { cont ->
                val reqBuilder = Request.Builder()
                    .url(url)
                    .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Accept-Language", "en-US,en;q=0.9")
                headers.forEach { (k, v) -> reqBuilder.header(k, v) }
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
                            val body = try { r.body?.string() } catch (e: Exception) { null }
                            if (!r.isSuccessful) {
                                val errSnippet = body?.trim()?.take(200)?.replace(Regex("\\s+"), " ").orEmpty()
                                val detail = buildString {
                                    append("HTTP ").append(r.code)
                                    if (r.message.isNotBlank()) append(' ').append(r.message)
                                    if (errSnippet.isNotBlank()) append(" body=").append(errSnippet)
                                }
                                if (cont.isActive) cont.resume(FetchResult.Fail(detail, httpCode = r.code))
                                return
                            }
                            if (body.isNullOrBlank()) {
                                if (cont.isActive) cont.resume(FetchResult.Fail("HTTP ${r.code} empty response body", httpCode = r.code))
                                return
                            }
                            val trimmed = body.trimStart()
                            val ct = r.header("Content-Type").orEmpty()
                            if (ct.contains("text/html", ignoreCase = true) || ct.contains("application/xhtml", ignoreCase = true) || trimmed.startsWith("<")) {
                                val snippet = trimmed.take(120).replace(Regex("\\s+"), " ")
                                if (cont.isActive) cont.resume(FetchResult.Fail("HTTP ${r.code} non-JSON response (ct=$ct): $snippet", httpCode = r.code))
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
    return result ?: FetchResult.Fail("timeout after ${timeoutMs}ms")
}

private fun extractJsonError(body: String): String? {
    val trimmed = body.trimStart()
    if (!trimmed.startsWith("{")) return null
    return try {
        val obj = resolverJson.decodeFromString<JsonObject>(trimmed)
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
                    resolverJson.decodeFromString<List<InvidiousSearchItem>>(res.body)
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
                    resolverJson.decodeFromString<InvidiousVideo>(res.body)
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
    internal val rawClient: OkHttpClient = client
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
                    resolverJson.decodeFromString<PipedSearch>(res.body)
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
                    resolverJson.decodeFromString<PipedStreams>(res.body)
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

private fun normMatchText(s: String): String = s.lowercase()
    .replace(Regex("\\(.*?\\)|\\[.*?\\]"), " ")
    .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
    .replace(Regex("\\s+"), " ")
    .trim()

internal interface PipedApiProvider {
    val pipedApi: PipedApi
}

interface StreamExtractor {
    fun extract(
        playerResponseBody: String,
        displayName: String,
        resolverId: String,
        excludeUrls: Set<String> = emptySet()
    ): List<StreamSource>
}

class InnerTubeStreamExtractor : StreamExtractor {
    override fun extract(
        playerResponseBody: String,
        displayName: String,
        resolverId: String,
        excludeUrls: Set<String>
    ): List<StreamSource> {
        val root = try {
            resolverJson.parseToJsonElement(playerResponseBody).jsonObject
        } catch (e: Exception) {
            Log.w(TAG, "InnerTube player parse failed: ${e.message}")
            return emptyList()
        }

        val playability = root["playabilityStatus"]?.asObjectOrNull()
        val status = playability?.string("status")
        if (status != null && !status.equals("OK", ignoreCase = true)) {
            val reason = playability.string("reason") ?: playability.string("messages")
            Log.w(TAG, "InnerTube playability not OK: status=$status reason=${reason.orEmpty().take(160)}")
            return emptyList()
        }

        val streamingData = root["streamingData"]?.asObjectOrNull() ?: return emptyList()
        val now = System.currentTimeMillis()
        val formats = buildList {
            streamingData["adaptiveFormats"]?.asArrayOrNull()?.forEach { add(it) }
            streamingData["formats"]?.asArrayOrNull()?.forEach { add(it) }
        }

        val audio = ArrayList<StreamSource>(formats.size)
        val muxed = ArrayList<StreamSource>(2)
        var skippedCipher = 0
        var skippedCleartext = 0
        var skippedExpired = 0

        for (el in formats) {
            val fmt = el.asObjectOrNull() ?: continue
            val rawUrl = fmt.string("url")?.trim().orEmpty()
            val mimeType = fmt.string("mimeType")
            val bitrate = fmt.int("bitrate")
            val audioQuality = fmt.string("audioQuality")
            val hasAudio = mimeType?.startsWith("audio/", ignoreCase = true) == true || !audioQuality.isNullOrBlank()
            val hasVideo = mimeType?.startsWith("video/", ignoreCase = true) == true && audioQuality.isNullOrBlank()
            val isAudioOnly = hasAudio && !mimeType.orEmpty().contains("video/", ignoreCase = true)

            if (rawUrl.isBlank()) {
                val hasCipher = !fmt.string("signatureCipher").isNullOrBlank() || !fmt.string("cipher").isNullOrBlank()
                if (hasCipher) skippedCipher++
                continue
            }
            val resolved = resolveHttpUrl(rawUrl, "https://music.youtube.com") ?: continue
            if (resolved in excludeUrls) continue
            if (!isStreamUrlPermitted(resolved)) {
                skippedCleartext++
                continue
            }
            if (isHlsStream(resolved, mimeType) && !hlsSupported) continue

            val exp = expiryOf(resolved, now)
            if (exp <= now + 60_000L) {
                skippedExpired++
                continue
            }

            val source = StreamSource(
                url = resolved,
                provider = displayName,
                resolverId = resolverId,
                mimeType = mimeType,
                bitrate = bitrate,
                isPreview = false,
                expiresAt = exp,
                headers = mapOf(
                    "Accept" to "*/*",
                    "User-Agent" to INNERTUBE_UA,
                    "Origin" to "https://music.youtube.com",
                    "Referer" to "https://music.youtube.com/"
                )
            )
            if (isAudioOnly) audio += source else if (hasAudio && !hasVideo) audio += source else if (hasAudio) muxed += source
        }

        val sortedAudio = audio.distinctBy { it.url }.sortedWith(
            compareByDescending<StreamSource> { audioScore(it.mimeType) }
                .thenByDescending { it.url.startsWith("https://") }
                .thenByDescending { it.bitrate }
        )
        val sortedMuxed = muxed.distinctBy { it.url }.sortedWith(
            compareByDescending<StreamSource> { it.url.startsWith("https://") }
                .thenByDescending { it.bitrate }
        )

        val hls = streamingData.string("hlsManifestUrl")?.let { resolveHttpUrl(it, "https://music.youtube.com") }
            ?.takeIf { hlsSupported && isStreamUrlPermitted(it) && it !in excludeUrls }
            ?.let {
                StreamSource(
                    url = it,
                    provider = displayName,
                    resolverId = resolverId,
                    mimeType = "application/x-mpegURL",
                    expiresAt = now + 2 * 60 * 60 * 1000L,
                    headers = mapOf("Accept" to "*/*", "User-Agent" to INNERTUBE_UA)
                )
            }

        val combined = (sortedAudio + sortedMuxed + listOfNotNull(hls)).distinctBy { it.url }
        if (combined.isEmpty()) {
            Log.w(TAG, "InnerTube extractor produced 0 usable streams (formats=${formats.size}, cipher=$skippedCipher, cleartext=$skippedCleartext, expired=$skippedExpired)")
        } else {
            Log.d(TAG, "InnerTube extractor: audio=${sortedAudio.size} muxed=${sortedMuxed.size} hls=${if (hls != null) 1 else 0} (cipher=$skippedCipher, expired=$skippedExpired)")
        }
        return combined
    }

    private fun audioScore(mimeType: String?): Int {
        val m = mimeType?.lowercase().orEmpty()
        return when {
            "audio/mp4" in m || "m4a" in m -> 4
            "audio/webm" in m && "opus" in m -> 3
            "audio/webm" in m -> 2
            "audio/" in m -> 1
            else -> 0
        }
    }
}

private fun JsonElement?.asObjectOrNull(): JsonObject? = this as? JsonObject
private fun JsonElement?.asArrayOrNull(): JsonArray? = this as? JsonArray
private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
private fun JsonObject.int(key: String): Int = (this[key] as? JsonPrimitive)?.intOrNull
    ?: (this[key] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toInt() ?: 0
private fun JsonObject.long(key: String): Long = (this[key] as? JsonPrimitive)?.longOrNull
    ?: (this[key] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toLong() ?: 0L
private fun JsonObject.bool(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull ?: false

private const val INNERTUBE_API_KEY = "AIzaSyA8eiZmM1FaDVjRy-df2KTyQ_vz_yYM39w"
private const val INNERTUBE_UA = "com.google.android.apps.youtube.music/7.29.52 (Linux; U; Android 13) gzip"
private const val INNERTUBE_WEB_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

private data class InnerTubeClientProfile(
    val name: String,
    val clientName: String,
    val clientVersion: String,
    val userAgent: String,
    val apiKey: String = INNERTUBE_API_KEY,
    val extraParams: String? = null,
    val androidSdkVersion: Int? = null,
    val platform: String? = null
) {
    fun context(videoId: String? = null): String = buildString {
        append("{\"context\":{\"client\":{")
        append("\"clientName\":\"").append(clientName).append("\"")
        append(",\"clientVersion\":\"").append(clientVersion).append("\"")
        append(",\"hl\":\"en\",\"gl\":\"US\"")
        if (platform != null) append(",\"platform\":\"").append(platform).append("\"")
        if (androidSdkVersion != null) append(",\"androidSdkVersion\":").append(androidSdkVersion)
        append("}},\"contentCheckOk\":true,\"racyCheckOk\":true")
        if (videoId != null) append(",\"videoId\":\"").append(escapeJson(videoId)).append("\"")
        append("}")
    }

    fun searchBody(query: String): String = buildString {
        append("{\"context\":{\"client\":{")
        append("\"clientName\":\"").append(clientName).append("\"")
        append(",\"clientVersion\":\"").append(clientVersion).append("\"")
        append(",\"hl\":\"en\",\"gl\":\"US\"")
        if (platform != null) append(",\"platform\":\"").append(platform).append("\"")
        if (androidSdkVersion != null) append(",\"androidSdkVersion\":").append(androidSdkVersion)
        append("}}")
        append(",\"query\":\"").append(escapeJson(query)).append("\"")
        append(",\"params\":\"EgWKAQIIAWoKEAoQCRADEAQQBQ%3D%3D\"")
        append("}")
    }

    fun headers(): Map<String, String> = buildMap {
        put("User-Agent", userAgent)
        put("X-Goog-Api-Format-Version", "1")
        put("X-YouTube-Client-Name", when (clientName) {
            "ANDROID" -> "3"
            "IOS" -> "5"
            "WEB_REMIX" -> "67"
            else -> "1"
        })
        put("X-YouTube-Client-Version", clientVersion)
        put("Origin", "https://music.youtube.com")
        put("Referer", "https://music.youtube.com/")
    }
}

private fun escapeJson(s: String): String = buildString(s.length + 8) {
    for (c in s) {
        when (c) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c.code < 0x20) append(String.format("\\u%04x", c.code)) else append(c)
        }
    }
}

class YouTubeMusicResolver(private val api: PipedApi) : AudioResolver, PipedApiProvider {
    override val id = "ytmusic"
    override val displayName = "YouTube Music"
    override val pipedApi: PipedApi get() = api

    override suspend fun search(query: String, limit: Int): List<RemoteTrack> =
        api.search(query, "music_songs", limit)?.toTracks(displayName, id, limit).orEmpty()

    override suspend fun resolve(remoteId: String): List<StreamSource> =
        resolve(remoteId, emptySet())

    override suspend fun resolve(remoteId: String, excludeUrls: Set<String>): List<StreamSource> =
        api.resolveStreamsWithFallback(remoteId, displayName, id, excludeUrls)
}

class PipedResolver(private val api: PipedApi) : AudioResolver, PipedApiProvider {
    override val id = "piped"
    override val displayName = "Piped"
    override val pipedApi: PipedApi get() = api

    override suspend fun search(query: String, limit: Int): List<RemoteTrack> =
        api.search(query, "videos", limit)?.toTracks(displayName, id, limit).orEmpty()

    override suspend fun resolve(remoteId: String): List<StreamSource> =
        resolve(remoteId, emptySet())

    override suspend fun resolve(remoteId: String, excludeUrls: Set<String>): List<StreamSource> =
        api.resolveStreamsWithFallback(remoteId, displayName, id, excludeUrls)
}

class InnerTubeAudioResolver(
    client: OkHttpClient,
    private val extractor: StreamExtractor = InnerTubeStreamExtractor()
) : AudioResolver {
    override val id = "innertube"
    override val displayName = "YouTube Music Direct"

    private val http = client.newBuilder()
        .callTimeout(INNERTUBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    private val searchProfiles = listOf(
        InnerTubeClientProfile(
            name = "WEB_REMIX",
            clientName = "WEB_REMIX",
            clientVersion = "1.20240902.03.00",
            userAgent = INNERTUBE_WEB_UA
        ),
        InnerTubeClientProfile(
            name = "ANDROID",
            clientName = "ANDROID",
            clientVersion = "19.36.35",
            userAgent = INNERTUBE_UA,
            androidSdkVersion = 33,
            platform = "MOBILE"
        )
    )

    private val playerProfiles = listOf(
        InnerTubeClientProfile(
            name = "ANDROID",
            clientName = "ANDROID",
            clientVersion = "19.36.35",
            userAgent = INNERTUBE_UA,
            androidSdkVersion = 33,
            platform = "MOBILE"
        ),
        InnerTubeClientProfile(
            name = "IOS",
            clientName = "IOS",
            clientVersion = "19.36.1",
            userAgent = "com.google.ios.youtube/19.36.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X;)"
        ),
        InnerTubeClientProfile(
            name = "WEB_REMIX",
            clientName = "WEB_REMIX",
            clientVersion = "1.20240902.03.00",
            userAgent = INNERTUBE_WEB_UA
        )
    )

    override suspend fun search(query: String, limit: Int): List<RemoteTrack> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()
        for (profile in searchProfiles) {
            val url = "https://music.youtube.com/youtubei/v1/search?prettyPrint=false&key=${profile.apiKey}"
            when (val res = postJson(http, url, profile.searchBody(q), profile.headers(), timeoutMs = INNERTUBE_TIMEOUT_MS, skipCache = true)) {
                is FetchResult.Fail -> {
                    Log.w(TAG, "InnerTube search(${profile.name}) failed: ${res.reason}")
                    if (res.networkBlocked) return emptyList()
                }
                is FetchResult.Ok -> {
                    val tracks = parseSearchResults(res.body, limit)
                    if (tracks.isNotEmpty()) {
                        Log.d(TAG, "InnerTube search(${profile.name}) ok: ${tracks.size} item(s) for '$q'")
                        return tracks
                    }
                    Log.d(TAG, "InnerTube search(${profile.name}) returned 0 items for '$q'")
                }
            }
        }
        return emptyList()
    }

    override suspend fun resolve(remoteId: String): List<StreamSource> = resolve(remoteId, emptySet())

    override suspend fun resolve(remoteId: String, excludeUrls: Set<String>): List<StreamSource> {
        val videoId = youtubeVideoId(remoteId) ?: remoteId.trim()
        if (videoId.isBlank()) return emptyList()

        for (profile in playerProfiles) {
            val url = "https://music.youtube.com/youtubei/v1/player?prettyPrint=false&key=${profile.apiKey}"
            when (val res = postJson(http, url, profile.context(videoId), profile.headers(), timeoutMs = INNERTUBE_TIMEOUT_MS, skipCache = true)) {
                is FetchResult.Fail -> {
                    Log.w(TAG, "InnerTube player(${profile.name}, $videoId) failed: ${res.reason}")
                    if (res.networkBlocked) return emptyList()
                }
                is FetchResult.Ok -> {
                    val sources = extractor.extract(res.body, displayName, id, excludeUrls)
                        .filter { it.url !in excludeUrls }
                    if (sources.isNotEmpty()) {
                        Log.d(TAG, "InnerTube resolved $videoId via ${profile.name}: ${sources.size} source(s)")
                        return sources
                    }
                }
            }
        }
        Log.w(TAG, "InnerTube resolve returned no usable streams for $videoId (excluded=${excludeUrls.size})")
        return emptyList()
    }

    private fun parseSearchResults(body: String, limit: Int): List<RemoteTrack> {
        val root = try {
            resolverJson.parseToJsonElement(body).jsonObject
        } catch (e: Exception) {
            Log.w(TAG, "InnerTube search parse failed: ${e.message}")
            return emptyList()
        }

        val out = ArrayList<RemoteTrack>(limit)
        val seen = HashSet<String>()

        fun addTrack(videoId: String?, title: String?, artist: String?, durationText: String?, thumb: String?) {
            val id = videoId?.takeIf { it.isNotBlank() } ?: return
            if (!seen.add(id)) return
            val safeTitle = title?.trim().orEmpty()
            if (safeTitle.isBlank()) return
            out += RemoteTrack(
                provider = displayName,
                remoteId = id,
                title = safeTitle,
                artist = artist?.trim().orEmpty(),
                album = null,
                durationMs = parseDurationMs(durationText),
                coverUrl = thumb,
                previewUrl = null,
                resolverId = this.id
            )
        }

        val shelves = root["contents"]?.asObjectOrNull()
            ?.get("tabbedSearchResultsRenderer")?.asObjectOrNull()
            ?.get("tabs")?.asArrayOrNull()
            ?.firstOrNull()?.asObjectOrNull()
            ?.get("tabRenderer")?.asObjectOrNull()
            ?.get("content")?.asObjectOrNull()
            ?.get("sectionListRenderer")?.asObjectOrNull()
            ?.get("contents")?.asArrayOrNull()
            .orEmpty()

        for (sectionEl in shelves) {
            val section = sectionEl.asObjectOrNull() ?: continue
            val shelf = section["musicShelfRenderer"]?.asObjectOrNull()
            val contents = shelf?.get("contents")?.asArrayOrNull() ?: continue
            for (itemEl in contents) {
                val mrlir = itemEl.asObjectOrNull()?.get("musicResponsiveListItemRenderer")?.asObjectOrNull() ?: continue
                val videoId = mrlir["playlistItemData"]?.asObjectOrNull()?.string("videoId")
                    ?: mrlir["overlay"]?.asObjectOrNull()
                        ?.get("musicItemThumbnailOverlayRenderer")?.asObjectOrNull()
                        ?.get("content")?.asObjectOrNull()
                        ?.get("musicPlayButtonRenderer")?.asObjectOrNull()
                        ?.get("playNavigationEndpoint")?.asObjectOrNull()
                        ?.get("watchEndpoint")?.asObjectOrNull()
                        ?.string("videoId")

                val flexCols = mrlir["flexColumns"]?.asArrayOrNull().orEmpty()
                val title = flexCols.getOrNull(0)?.asObjectOrNull()
                    ?.get("musicResponsiveListItemFlexColumnRenderer")?.asObjectOrNull()
                    ?.get("text")?.asObjectOrNull()?.let { extractRunsText(it) }
                val subtitle = flexCols.getOrNull(1)?.asObjectOrNull()
                    ?.get("musicResponsiveListItemFlexColumnRenderer")?.asObjectOrNull()
                    ?.get("text")?.asObjectOrNull()?.let { extractRunsText(it) }
                val (artist, durationText) = splitSubtitle(subtitle)

                val thumb = mrlir["thumbnail"]?.asObjectOrNull()
                    ?.get("musicThumbnailRenderer")?.asObjectOrNull()
                    ?.get("thumbnail")?.asObjectOrNull()
                    ?.get("thumbnails")?.asArrayOrNull()
                    ?.lastOrNull()?.asObjectOrNull()?.string("url")

                addTrack(videoId, title, artist, durationText, thumb)
                if (out.size >= limit) return out
            }
        }
        return out
    }

    private fun extractRunsText(textObj: JsonObject): String? {
        val runs = textObj["runs"]?.asArrayOrNull()
        if (runs != null && !runs.isEmpty()) {
            return runs.mapNotNull { run ->
                run.asObjectOrNull()?.string("text")
            }.joinToString("").trim().ifBlank { null }
        }
        return textObj.string("simpleText")
    }

    private fun splitSubtitle(subtitle: String?): Pair<String?, String?> {
        if (subtitle.isNullOrBlank()) return null to null
        val parts = subtitle.split(" • ", " · ", " | ").map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null to null
        val duration = parts.lastOrNull()?.takeIf { it.matches(Regex("^\\d{1,2}:\\d{2}(:\\d{2})?$")) }
        val artist = parts.firstOrNull { it != duration && !it.equals("Song", true) && !it.equals("Video", true) }
        return artist to duration
    }

    private fun parseDurationMs(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val parts = text.trim().split(":").mapNotNull { it.toLongOrNull() }
        if (parts.isEmpty()) return 0L
        return when (parts.size) {
            3 -> ((parts[0] * 3600) + (parts[1] * 60) + parts[2]) * 1000L
            2 -> ((parts[0] * 60) + parts[1]) * 1000L
            1 -> parts[0] * 1000L
            else -> 0L
        }
    }
}

class ResolverRegistry(
    private val resolvers: List<AudioResolver>,
    private val settings: SettingsStore
) {
    private val innerTube: InnerTubeAudioResolver? =
        resolvers.filterIsInstance<PipedApiProvider>().firstOrNull()?.let {
            InnerTubeAudioResolver(it.pipedApi.rawClient)
        }

    private val effectiveResolvers: List<AudioResolver>
        get() = buildList {
            innerTube?.let { add(it) }
            resolvers.forEach { if (it.id != "innertube") add(it) }
        }

    val names: List<String> get() = effectiveResolvers.map { it.displayName }.distinct()

    suspend fun search(query: String, limit: Int = 15): List<RemoteTrack> = coroutineScope {
        val enabled = settings.providers.value
        effectiveResolvers
            .filter { it.id == "innertube" || it.displayName in enabled }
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
        val allResolvers = effectiveResolvers
        val directResolver = allResolvers.firstOrNull { it.displayName == idPrefix || it.id == idPrefix.lowercase() }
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

        val orderedResolvers = buildList {
            val preferred = track.resolverId?.takeIf { it.isNotBlank() }
            if (preferred != null) {
                allResolvers.filter { it.id == preferred }.forEach { add(it) }
            }
            // InnerTube first (if not already added), then configured resolvers as fallback chain.
            allResolvers.forEach { if (it !in this) add(it) }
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
        val a = normMatchText(track.title)
        val b = normMatchText(candidate.title)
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
                val aa = normMatchText(track.artist)
                val aaPrimary = normMatchText(track.artist.substringBefore(',').substringBefore('&'))
                val ba = normMatchText(candidate.artist.replace(Regex("\\s*-\\s*Topic$", RegexOption.IGNORE_CASE), ""))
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
}
