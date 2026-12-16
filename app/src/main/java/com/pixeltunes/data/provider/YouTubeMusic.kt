package com.pixeltunes.data.provider

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

const val YOUTUBE_SCHEME = "pixeltunes-yt"

fun youtubeMediaUri(videoId: String): String = "$YOUTUBE_SCHEME://track/$videoId"

fun youtubeVideoId(uri: Uri): String? =
    if (uri.scheme == YOUTUBE_SCHEME) uri.pathSegments.lastOrNull()?.takeIf { it.isNotBlank() } else null

private data class InnerTubeClient(
    val name: String,
    val version: String,
    val id: String,
    val userAgent: String,
    val osName: String? = null,
    val osVersion: String? = null,
    val deviceMake: String? = null,
    val deviceModel: String? = null
)

private data class StreamFormat(
    val url: String,
    val contentLength: Long?,
    val bitrate: Long,
    val mimeType: String,
    val audioOnly: Boolean,
    val original: Boolean,
    val itag: Int
)

data class ResolvedAudio(
    val url: String,
    val mimeType: String,
    val contentLength: Long?,
    val extension: String
)

private data class CachedStream(
    val audio: ResolvedAudio,
    val expiresAtMs: Long
)

private val JSON_MEDIA_TYPE = "application/json".toMediaType()
private const val MUSIC_ORIGIN = "https://music.youtube.com"
private const val SONGS_FILTER = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"
private const val FALLBACK_VISITOR_DATA = "CgtsZG1ySnZiQWtSbyiMjuGSBg%3D%3D"
private val VISITOR_DATA_REGEX = Regex("^Cg[t|s]")

private val WEB_REMIX = InnerTubeClient(
    name = "WEB_REMIX",
    version = "1.20260213.01.00",
    id = "67",
    userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
)

private val VISIONOS = InnerTubeClient(
    name = "VISIONOS",
    version = "0.1",
    id = "101",
    userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15",
    osName = "visionOS",
    osVersion = "1.3.21O771",
    deviceMake = "Apple",
    deviceModel = "RealityDevice14,1"
)

private val IOS_PRODUCER = InnerTubeClient(
    name = "IOS_PRODUCER",
    version = "0.10",
    id = "92",
    userAgent = "com.google.ios.youtubeproducer/0.10 (iPhone16,2; U; CPU iOS 18_6_2 like Mac OS X;)",
    osName = "iPhone",
    osVersion = "18.6.2.22G100",
    deviceMake = "Apple",
    deviceModel = "iPhone16,2"
)

private val PLAYBACK_CLIENTS = listOf(VISIONOS, IOS_PRODUCER)

class YouTubeMusicProvider(
    private val http: OkHttpClient,
    ctx: Context
) : MetadataProvider {
    override val name = "YouTube Music"

    private val prefs = ctx.getSharedPreferences("pixeltunes_youtube", Context.MODE_PRIVATE)

    @Volatile
    private var visitorData: String? = prefs.getString("visitor_data", null)?.takeIf { it.isNotBlank() }

    private val streamCache = ConcurrentHashMap<String, CachedStream>()

    private val probeClient: OkHttpClient by lazy {
        http.newBuilder()
            .cache(null)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    override suspend fun search(query: String, limit: Int): List<RemoteTrack> = withContext(Dispatchers.IO) {
        val visitor = visitorData
        val response = postJson("search", WEB_REMIX, visitor, searchBody(query, visitor))
        response.obj("responseContext")?.str("visitorData")?.let(::rememberVisitorData)
        parseSearch(response, limit)
    }

    fun resolveStream(videoId: String, force: Boolean = false): String =
        resolveAudio(videoId, force).url

    @Synchronized
    fun resolveAudio(videoId: String, force: Boolean = false): ResolvedAudio {
        val now = System.currentTimeMillis()
        if (force) {
            streamCache.remove(videoId)
        } else {
            streamCache[videoId]?.takeIf { it.expiresAtMs > now + 15_000L }?.let { return it.audio }
        }

        val visitor = ensureVisitorData()
        val errors = mutableListOf<String>()

        for (client in PLAYBACK_CLIENTS) {
            try {
                val response = postJson("player", client, visitor, playerBody(client, videoId, visitor))
                val playability = response.obj("playabilityStatus")
                val status = playability?.str("status") ?: "ERROR"
                if (status != "OK") {
                    errors += playability?.str("reason")?.takeIf { it.isNotBlank() } ?: "$status (${client.name})"
                    continue
                }
                val streaming = response.obj("streamingData")
                if (streaming == null) {
                    errors += "no streaming data (${client.name})"
                    continue
                }
                val format = selectFormat(streaming)
                if (format == null) {
                    errors += "no direct audio (${client.name})"
                    continue
                }
                if (!validateStream(format.url, format.contentLength)) {
                    errors += "stream unavailable (${client.name})"
                    continue
                }
                val expiresSeconds = streaming.long("expiresInSeconds")?.takeIf { it > 0 } ?: 3600L
                val ttlMs = (expiresSeconds * 1000L - 120_000L).coerceAtLeast(30_000L)
                val audio = ResolvedAudio(
                    url = format.url,
                    mimeType = format.mimeType,
                    contentLength = format.contentLength,
                    extension = audioExtension(format)
                )
                streamCache[videoId] = CachedStream(audio, System.currentTimeMillis() + ttlMs)
                return audio
            } catch (e: IOException) {
                errors += e.message?.takeIf { it.isNotBlank() } ?: "network error (${client.name})"
            } catch (e: Exception) {
                errors += e.message?.takeIf { it.isNotBlank() } ?: "parse error (${client.name})"
            }
        }

        throw IOException("YouTube: ${errors.lastOrNull() ?: "no playable stream"}")
    }

    fun invalidateStream(videoId: String) {
        streamCache.remove(videoId)
    }

    private fun searchBody(query: String, visitor: String?): JsonObject = buildJsonObject {
        put("context", contextJson(WEB_REMIX, visitor))
        put("query", query)
        put("params", SONGS_FILTER)
    }

    private fun playerBody(client: InnerTubeClient, videoId: String, visitor: String?): JsonObject = buildJsonObject {
        put("context", contextJson(client, visitor))
        put("videoId", videoId)
        put("contentCheckOk", true)
        put("racyCheckOk", true)
    }

    private fun contextJson(client: InnerTubeClient, visitor: String?): JsonObject = buildJsonObject {
        put("client", buildJsonObject {
            put("clientName", client.name)
            put("clientVersion", client.version)
            put("gl", Locale.getDefault().country.ifBlank { "US" })
            put("hl", Locale.getDefault().toLanguageTag().ifBlank { "en" })
            client.osName?.let { put("osName", it) }
            client.osVersion?.let { put("osVersion", it) }
            client.deviceMake?.let { put("deviceMake", it) }
            client.deviceModel?.let { put("deviceModel", it) }
            visitor?.let { put("visitorData", it) }
        })
        put("request", buildJsonObject {
            put("internalExperimentFlags", JsonArray(emptyList<JsonElement>()))
            put("useSsl", true)
        })
        put("user", buildJsonObject {
            put("lockedSafetyMode", false)
        })
    }

    private fun postJson(
        endpoint: String,
        client: InnerTubeClient,
        visitor: String?,
        body: JsonObject
    ): JsonObject {
        val builder = Request.Builder()
            .url("$MUSIC_ORIGIN/youtubei/v1/$endpoint?prettyPrint=false")
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("X-Goog-Api-Format-Version", "1")
            .header("X-YouTube-Client-Name", client.id)
            .header("X-YouTube-Client-Version", client.version)
            .header("X-Origin", MUSIC_ORIGIN)
            .header("Referer", "$MUSIC_ORIGIN/")
            .header("User-Agent", client.userAgent)
        visitor?.let { builder.header("X-Goog-Visitor-Id", it) }
        val request = builder
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException("YouTube HTTP ${response.code}")
            return json.parseToJsonElement(text) as? JsonObject
                ?: throw IOException("Invalid YouTube response")
        }
    }

    private fun ensureVisitorData(): String {
        visitorData?.let { return it }
        val fetched = runCatching { fetchVisitorData() }.getOrNull()?.takeIf { it.isNotBlank() }
        val resolved = fetched ?: FALLBACK_VISITOR_DATA
        rememberVisitorData(resolved)
        return resolved
    }

    private fun rememberVisitorData(value: String?) {
        val next = value?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (next == visitorData) return
        visitorData = next
        prefs.edit().putString("visitor_data", next).apply()
    }

    private fun fetchVisitorData(): String? {
        val request = Request.Builder()
            .url("$MUSIC_ORIGIN/sw.js_data")
            .header("User-Agent", WEB_REMIX.userAgent)
            .header("Origin", MUSIC_ORIGIN)
            .header("Referer", "$MUSIC_ORIGIN/")
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val text = response.body?.string() ?: return null
            val payload = text.substringAfter(")]}'", text).trimStart()
            if (payload.isEmpty()) return null
            return findVisitorData(json.parseToJsonElement(payload))
        }
    }

    private fun findVisitorData(element: JsonElement): String? = when (element) {
        is JsonPrimitive -> if (element.isString) {
            element.content.takeIf { VISITOR_DATA_REGEX.containsMatchIn(it) }
        } else null
        is JsonArray -> element.firstNotNullOfOrNull { findVisitorData(it) }
        is JsonObject -> element.values.firstNotNullOfOrNull { findVisitorData(it) }
        else -> null
    }

    private fun parseSearch(response: JsonObject, limit: Int): List<RemoteTrack> {
        val renderers = mutableListOf<JsonObject>()
        collectRenderers(response, renderers)
        val seen = HashSet<String>()
        val tracks = ArrayList<RemoteTrack>()
        for (renderer in renderers) {
            val track = runCatching { parseSong(renderer) }.getOrNull() ?: continue
            if (!seen.add(track.remoteId)) continue
            tracks += track
            if (tracks.size >= limit) break
        }
        return tracks
    }

    private fun collectRenderers(element: JsonElement, out: MutableList<JsonObject>) {
        when (element) {
            is JsonObject -> {
                (element["musicResponsiveListItemRenderer"] as? JsonObject)?.let { out += it }
                element.values.forEach { collectRenderers(it, out) }
            }
            is JsonArray -> element.forEach { collectRenderers(it, out) }
            else -> Unit
        }
    }

    private fun parseSong(renderer: JsonObject): RemoteTrack? {
        val videoId = extractVideoId(renderer) ?: return null
        val columns = renderer.arr("flexColumns") ?: return null
        val title = columnRuns(columns, 0)
            .mapNotNull { it.str("text") }
            .joinToString("")
            .trim()
        if (title.isEmpty()) return null

        val groups = splitGroups(columnRuns(columns, 1))
        val durationText = groups.lastOrNull()?.takeIf { parseDurationMs(it) != null }
        val durationMs = durationText?.let(::parseDurationMs) ?: 0L
        val meta = if (durationText != null) groups.dropLast(1) else groups
        val artist = meta.firstOrNull().orEmpty()
        val album = meta.getOrNull(1)?.takeIf { it.isNotBlank() }
        val cover = parseThumbnail(renderer)

        return RemoteTrack(
            provider = name,
            remoteId = videoId,
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs,
            coverUrl = cover,
            previewUrl = youtubeMediaUri(videoId),
            full = true
        )
    }

    private fun extractVideoId(renderer: JsonObject): String? {
        renderer.obj("playlistItemData")?.str("videoId")?.takeIf { it.isNotBlank() }?.let { return it }
        renderer.obj("navigationEndpoint")
            ?.obj("watchEndpoint")
            ?.str("videoId")
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
        renderer.obj("overlay")
            ?.obj("musicItemThumbnailOverlayRenderer")
            ?.obj("content")
            ?.obj("musicPlayButtonRenderer")
            ?.obj("playNavigationEndpoint")
            ?.obj("watchEndpoint")
            ?.str("videoId")
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
        val columns = renderer.arr("flexColumns") ?: return null
        return columnRuns(columns, 0).firstOrNull()
            ?.obj("navigationEndpoint")
            ?.obj("watchEndpoint")
            ?.str("videoId")
            ?.takeIf { it.isNotBlank() }
    }

    private fun columnRuns(columns: JsonArray, index: Int): List<JsonObject> {
        val column = columns.getOrNull(index) as? JsonObject ?: return emptyList()
        val runs = column.obj("musicResponsiveListItemFlexColumnRenderer")
            ?.obj("text")
            ?.arr("runs")
            ?: return emptyList()
        return runs.mapNotNull { it as? JsonObject }
    }

    private fun splitGroups(runs: List<JsonObject>): List<String> {
        val groups = mutableListOf<String>()
        val current = mutableListOf<String>()
        fun flush() {
            val text = current.joinToString("").trim()
            if (text.isNotEmpty()) groups += text
            current.clear()
        }
        for (run in runs) {
            val text = run.str("text") ?: continue
            if (text.trim() == "•") {
                flush()
            } else {
                current += text
            }
        }
        flush()
        return groups
    }

    private fun parseDurationMs(text: String): Long? {
        val parts = text.trim().split(':', '.', ',').map { it.trim() }
        if (parts.size !in 2..3) return null
        val numbers = parts.map { it.toLongOrNull() ?: return null }
        return when (numbers.size) {
            2 -> (numbers[0] * 60 + numbers[1]) * 1000L
            else -> (numbers[0] * 3600 + numbers[1] * 60 + numbers[2]) * 1000L
        }
    }

    private fun parseThumbnail(renderer: JsonObject): String? {
        val thumb = renderer.obj("thumbnail") ?: return null
        val music = thumb.obj("musicThumbnailRenderer") ?: thumb.obj("croppedSquareThumbnailRenderer")
        val thumbnails = music?.obj("thumbnail")?.arr("thumbnails") ?: return null
        return thumbnails.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val url = obj.str("url")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val width = obj.long("width") ?: Long.MAX_VALUE
            url to width
        }.minByOrNull { it.second }?.first
    }

    private fun audioExtension(format: StreamFormat): String {
        val mime = format.mimeType.substringBefore(';').trim().lowercase()
        return when {
            mime == "audio/mp4" || mime == "audio/x-m4a" || mime == "audio/m4a" -> "m4a"
            mime == "audio/webm" -> "webm"
            mime == "audio/mpeg" || mime == "audio/mp3" -> "mp3"
            mime == "audio/ogg" || mime == "audio/opus" -> "ogg"
            mime == "video/mp4" || mime == "video/webm" -> if (format.audioOnly) "m4a" else mime.substringAfter('/')
            else -> if (format.mimeType.contains("webm", ignoreCase = true)) "webm" else "m4a"
        }
    }

    private fun selectFormat(streaming: JsonObject): StreamFormat? {
        val adaptive = parseFormats(streaming.arr("adaptiveFormats")).filter { it.audioOnly }
        if (adaptive.isNotEmpty()) {
            return adaptive.minWithOrNull(
                compareBy<StreamFormat> { if (it.original) 0 else 1 }
                    .thenBy { if (it.mimeType.contains("mp4", ignoreCase = true)) 0 else 1 }
                    .thenBy { abs(it.bitrate - 128_000L) }
            )
        }
        val progressive = parseFormats(streaming.arr("formats"))
        return progressive.firstOrNull { it.itag == 18 } ?: progressive.minByOrNull { it.bitrate }
    }

    private fun parseFormats(array: JsonArray?): List<StreamFormat> {
        if (array == null) return emptyList()
        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val url = obj.str("url")?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
            val mimeType = obj.str("mimeType").orEmpty()
            val audioOnly = obj.long("width") == null || mimeType.startsWith("audio/", ignoreCase = true)
            val autoDubbed = obj.obj("audioTrack")?.bool("isAutoDubbed") == true
            val bitrate = obj.long("bitrate") ?: obj.long("averageBitrate") ?: 0L
            StreamFormat(
                url = url,
                contentLength = obj.long("contentLength"),
                bitrate = bitrate,
                mimeType = mimeType,
                audioOnly = audioOnly,
                original = !autoDubbed,
                itag = obj.long("itag")?.toInt() ?: 0
            )
        }
    }

    private fun validateStream(url: String, contentLength: Long?): Boolean {
        return try {
            val probeAt = contentLength?.takeIf { it > 2 }?.let { it * 3 / 4 } ?: 0L
            val request = Request.Builder()
                .url(url)
                .header("Range", "bytes=$probeAt-${probeAt + 1}")
                .header("Cache-Control", "no-cache")
                .get()
                .build()
            probeClient.newCall(request).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            false
        }
    }
}

private fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject

private fun JsonObject.arr(name: String): JsonArray? = this[name] as? JsonArray

private fun JsonObject.str(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.long(name: String): Long? = (this[name] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()

private fun JsonObject.bool(name: String): Boolean? =
    (this[name] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()
