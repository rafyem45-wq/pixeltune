package com.pixeltunes.data.download

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.pixeltunes.data.db.TrackEntity
import com.pixeltunes.data.provider.RemoteTrack
import com.pixeltunes.data.provider.ResolvedAudio
import com.pixeltunes.data.provider.YouTubeMusicProvider
import com.pixeltunes.data.provider.youtubeVideoId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class DownloadStatus {
    QUEUED,
    RESOLVING,
    DOWNLOADING,
    COMPLETED,
    FAILED,
    CANCELLED;

    val isActive: Boolean
        get() = this == QUEUED || this == RESOLVING || this == DOWNLOADING
}

data class DownloadUi(
    val trackId: String,
    val title: String = "",
    val artist: String = "",
    val status: DownloadStatus,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val error: String? = null,
    val fileUri: String? = null,
    val savedName: String? = null
) {
    val progress: Float?
        get() = if (totalBytes > 0L) {
            (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else null
}

data class DownloadRequest(
    val id: String,
    val title: String,
    val artist: String,
    val album: String?,
    val mediaUri: String?,
    val coverUrl: String?,
    val full: Boolean
)

fun isFullYoutubeMedia(uri: String?): Boolean {
    if (uri.isNullOrBlank()) return false
    return try {
        youtubeVideoId(Uri.parse(uri)) != null
    } catch (e: Exception) {
        false
    }
}

fun isSupportedDownload(request: DownloadRequest): Boolean {
    val uri = request.mediaUri
    if (!request.full || uri.isNullOrBlank()) return false
    return isFullYoutubeMedia(uri) || uri.startsWith("https://", ignoreCase = true)
}

fun RemoteTrack.toDownloadRequest() = DownloadRequest(
    id = "$provider:$remoteId",
    title = title,
    artist = artist,
    album = album,
    mediaUri = previewUrl,
    coverUrl = coverUrl,
    full = full
)

fun TrackEntity.toDownloadRequest() = DownloadRequest(
    id = id,
    title = title,
    artist = artist,
    album = album.takeIf { it.isNotBlank() },
    mediaUri = previewUrl,
    coverUrl = coverUrl,
    full = isFullYoutubeMedia(previewUrl) || isAudiusFull(previewUrl, provider)
)

private fun isAudiusFull(uri: String?, provider: String?): Boolean =
    !uri.isNullOrBlank() &&
        uri.startsWith("https://", ignoreCase = true) &&
        provider?.split('+')?.any { it.trim() == "Audius" } == true

private data class CompletedRecord(
    val treeUri: Uri,
    val docUri: Uri,
    val name: String
)

class DownloadManager(
    private val ctx: Context,
    private val http: OkHttpClient,
    private val youtube: YouTubeMusicProvider,
    private val scope: CoroutineScope
) {
    private val resolver = ctx.contentResolver
    private val prefs = ctx.getSharedPreferences("pixeltunes_downloads", Context.MODE_PRIVATE)

    private val _states = MutableStateFlow<Map<String, DownloadUi>>(emptyMap())
    val states: StateFlow<Map<String, DownloadUi>> = _states.asStateFlow()

    private val _folder = MutableStateFlow(prefs.getString(KEY_FOLDER, null)?.takeIf { it.isNotBlank() })
    val folder: StateFlow<String?> = _folder.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val jobs = ConcurrentHashMap<String, Job>()
    private val fileLock = Mutex()

    val hasFolder: Boolean
        get() = _folder.value != null

    fun setFolder(uri: Uri) {
        try {
            resolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (e: Exception) {
        }
        prefs.edit().putString(KEY_FOLDER, uri.toString()).apply()
        _folder.value = uri.toString()
    }

    @Synchronized
    fun enqueue(request: DownloadRequest) {
        if (jobs.containsKey(request.id)) return
        val current = _states.value[request.id]
        if (current?.status?.isActive == true || current?.status == DownloadStatus.COMPLETED) return

        if (!isSupportedDownload(request)) {
            _states.update {
                it + (request.id to DownloadUi(
                    trackId = request.id,
                    title = request.title,
                    artist = request.artist,
                    status = DownloadStatus.FAILED,
                    error = "Only full tracks can be downloaded"
                ))
            }
            _messages.tryEmit("Only full tracks can be downloaded")
            return
        }

        val tree = _folder.value?.let { Uri.parse(it) }
        if (tree == null) {
            _states.update {
                it + (request.id to DownloadUi(
                    trackId = request.id,
                    title = request.title,
                    artist = request.artist,
                    status = DownloadStatus.FAILED,
                    error = "Choose a download folder first"
                ))
            }
            _messages.tryEmit("Choose a download folder first")
            return
        }

        _states.update {
            it + (request.id to DownloadUi(
                trackId = request.id,
                title = request.title,
                artist = request.artist,
                status = DownloadStatus.QUEUED
            ))
        }

        val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            runDownload(request, tree)
        }
        jobs[request.id] = job
        job.invokeOnCompletion {
            if (jobs[request.id] === job) jobs.remove(request.id)
        }
        job.start()
    }

    fun cancel(trackId: String) {
        val job = jobs[trackId] ?: return
        if (!job.isActive) return
        job.cancel()
        _states.update { map ->
            val current = map[trackId] ?: return@update map
            if (!current.status.isActive) map
            else map + (trackId to current.copy(status = DownloadStatus.CANCELLED, error = null))
        }
        _messages.tryEmit("Download cancelled")
    }

    private suspend fun runDownload(request: DownloadRequest, tree: Uri) {
        val videoId = if (isFullYoutubeMedia(request.mediaUri)) {
            request.mediaUri?.let {
                try {
                    youtubeVideoId(Uri.parse(it))
                } catch (e: Exception) {
                    null
                }
            }
        } else null
        if (!isSupportedDownload(request)) {
            markFailed(request, "Only full tracks can be downloaded")
            return
        }

        var audioDoc: Uri? = null
        try {
            val existing = completedRecord(request.id, tree)
            if (existing != null) {
                markCompleted(request, existing.docUri, existing.name)
                _messages.tryEmit("Already downloaded: ${existing.name}")
                return
            }

            val base = safeFileBase(request)
            for (attempt in 0..1) {
                currentCoroutineContext().ensureActive()
                setResolving(request)
                try {
                    val (uri, name) = downloadOnce(request, tree, base, videoId, attempt)
                    audioDoc = uri
                    currentCoroutineContext().ensureActive()

                    saveCoverBestEffort(request, tree, base)
                    currentCoroutineContext().ensureActive()

                    saveCompleted(request.id, tree, uri, name)
                    audioDoc = null
                    markCompleted(request, uri, name)
                    _messages.tryEmit("Downloaded: $name")
                    return
                } catch (e: IOException) {
                    currentCoroutineContext().ensureActive()
                    audioDoc?.let { deleteDocument(it) }
                    audioDoc = null
                    if (attempt == 0) {
                        if (videoId != null) youtube.invalidateStream(videoId)
                        continue
                    }
                    throw e
                }
            }
        } catch (e: CancellationException) {
            audioDoc?.let { deleteDocument(it) }
            _states.update { map ->
                val current = map[request.id] ?: return@update map
                if (!current.status.isActive) map
                else map + (request.id to current.copy(status = DownloadStatus.CANCELLED, error = null))
            }
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            audioDoc?.let { deleteDocument(it) }
            markFailed(request, friendlyError(e))
        }
    }

    private suspend fun downloadOnce(
        request: DownloadRequest,
        tree: Uri,
        base: String,
        videoId: String?,
        attempt: Int
    ): Pair<Uri, String> {
        val audio = if (videoId != null) {
            youtube.resolveAudio(videoId, force = attempt > 0)
        } else {
            ResolvedAudio(
                url = request.mediaUri ?: throw IOException("No audio stream"),
                mimeType = "",
                contentLength = null,
                extension = ""
            )
        }
        currentCoroutineContext().ensureActive()
        val call = http.newCall(Request.Builder().url(audio.url).get().build())
        return withCallCancellation(call) {
            val response = awaitResponse(call)
            response.use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                val body = resp.body ?: throw IOException("Empty response")
                val responseMime = body.contentType()?.toString().orEmpty()
                val ext = audio.extension.ifBlank { audioExtensionFor(responseMime, audio.url) }
                val mime = cleanMime(responseMime.ifBlank { audio.mimeType }, ext)
                var docUri: Uri? = null
                try {
                    val (uri, name) = allocateDocument(tree, base, ext, mime)
                    docUri = uri

                    val total = body.contentLength().takeIf { it > 0 } ?: audio.contentLength ?: 0L
                    setProgress(request, 0L, total)

                    val output = resolver.openOutputStream(uri, "w") ?: throw IOException("Cannot write file")
                    output.use { out ->
                        val input = body.byteStream()
                        val buffer = ByteArray(64 * 1024)
                        var written = 0L
                        var lastUpdate = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            out.write(buffer, 0, read)
                            written += read
                            val now = System.currentTimeMillis()
                            if (now - lastUpdate >= 120L) {
                                setProgress(request, written, total)
                                lastUpdate = now
                            }
                        }
                        out.flush()
                        setProgress(request, written, if (total > 0L) total else written)
                    }
                    uri to name
                } catch (e: Throwable) {
                    docUri?.let { deleteDocument(it) }
                    currentCoroutineContext().ensureActive()
                    throw e
                }
            }
        }
    }

    private suspend fun saveCoverBestEffort(request: DownloadRequest, tree: Uri, base: String) {
        val url = request.coverUrl?.takeIf { it.isNotBlank() } ?: return
        var coverUri: Uri? = null
        try {
            val call = http.newCall(Request.Builder().url(url).get().build())
            withCallCancellation(call) {
                val response = awaitResponse(call)
                response.use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body ?: return@use
                    val type = body.contentType()?.toString()?.lowercase().orEmpty()
                    val ext = when {
                        type.contains("png") -> "png"
                        type.contains("webp") -> "webp"
                        else -> "jpg"
                    }
                    val mime = when (ext) {
                        "png" -> "image/png"
                        "webp" -> "image/webp"
                        else -> "image/jpeg"
                    }
                    val (uri, _) = allocateDocument(tree, base, ext, mime)
                    coverUri = uri
                    val output = resolver.openOutputStream(uri, "w")
                        ?: throw IOException("Cannot create cover file")
                    output.use { out ->
                        body.byteStream().use { input -> input.copyTo(out) }
                    }
                }
            }
        } catch (e: CancellationException) {
            coverUri?.let { deleteDocument(it) }
            throw e
        } catch (e: Exception) {
            coverUri?.let { deleteDocument(it) }
        }
    }

    private suspend fun awaitResponse(call: Call): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) else response.close()
            }
        })
    }

    private suspend fun <T> withCallCancellation(call: Call, block: suspend () -> T): T = coroutineScope {
        val watcher = launch {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            block()
        } finally {
            watcher.cancel()
        }
    }

    private suspend fun allocateDocument(
        tree: Uri,
        base: String,
        ext: String,
        mime: String
    ): Pair<Uri, String> = fileLock.withLock {
        val existing = childNames(tree)
        var name = "$base.$ext"
        var index = 2
        while (name in existing) {
            name = "$base ($index).$ext"
            index++
        }
        val parent = DocumentsContract.buildDocumentUriUsingTree(
            tree,
            DocumentsContract.getTreeDocumentId(tree)
        )
        val uri = DocumentsContract.createDocument(resolver, parent, mime, name)
            ?: throw IOException("Cannot create file in the selected folder")
        uri to name
    }

    private fun childNames(tree: Uri): Set<String> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            tree,
            DocumentsContract.getTreeDocumentId(tree)
        )
        val names = HashSet<String>()
        resolver.query(
            childrenUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                cursor.getString(0)?.let { names += it }
            }
        }
        return names
    }

    private fun completedRecord(trackId: String, tree: Uri): CompletedRecord? {
        val raw = prefs.getString(COMPLETED_PREFIX + trackId, null) ?: return null
        val parts = raw.split('\n', limit = 3)
        if (parts.size != 3) return null
        val savedTree = try {
            Uri.parse(parts[0])
        } catch (e: Exception) {
            return null
        }
        val docUri = try {
            Uri.parse(parts[1])
        } catch (e: Exception) {
            return null
        }
        if (savedTree != tree) return null
        if (!documentExists(docUri)) {
            prefs.edit().remove(COMPLETED_PREFIX + trackId).apply()
            return null
        }
        return CompletedRecord(savedTree, docUri, parts[2])
    }

    private fun documentExists(uri: Uri): Boolean {
        return try {
            resolver.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                null,
                null,
                null
            )?.use { it.moveToFirst() } == true
        } catch (e: Exception) {
            false
        }
    }

    private fun saveCompleted(trackId: String, tree: Uri, docUri: Uri, name: String) {
        prefs.edit()
            .putString(COMPLETED_PREFIX + trackId, "$tree\n$docUri\n$name")
            .apply()
    }

    private fun deleteDocument(uri: Uri) {
        try {
            DocumentsContract.deleteDocument(resolver, uri)
        } catch (e: Exception) {
        }
    }

    private fun setResolving(request: DownloadRequest) {
        _states.update { map ->
            val current = map[request.id]
            if (current?.status == DownloadStatus.CANCELLED) map
            else map + (request.id to (current ?: DownloadUi(
                trackId = request.id,
                title = request.title,
                artist = request.artist,
                status = DownloadStatus.RESOLVING
            )).copy(
                status = DownloadStatus.RESOLVING,
                bytesDownloaded = 0L,
                totalBytes = 0L,
                error = null,
                fileUri = null,
                savedName = null
            ))
        }
    }

    private fun setProgress(request: DownloadRequest, bytes: Long, total: Long) {
        _states.update { map ->
            val current = map[request.id] ?: DownloadUi(
                trackId = request.id,
                title = request.title,
                artist = request.artist,
                status = DownloadStatus.DOWNLOADING
            )
            if (current.status == DownloadStatus.CANCELLED ||
                current.status == DownloadStatus.FAILED ||
                current.status == DownloadStatus.COMPLETED
            ) {
                map
            } else {
                map + (request.id to current.copy(
                    status = DownloadStatus.DOWNLOADING,
                    bytesDownloaded = bytes,
                    totalBytes = total,
                    error = null
                ))
            }
        }
    }

    private fun markCompleted(request: DownloadRequest, uri: Uri, name: String) {
        _states.update { map ->
            val current = map[request.id]
            val doneBytes = current?.let {
                if (it.totalBytes > 0L) it.totalBytes else it.bytesDownloaded
            } ?: 0L
            val next = (current ?: DownloadUi(
                trackId = request.id,
                title = request.title,
                artist = request.artist,
                status = DownloadStatus.COMPLETED
            )).copy(
                status = DownloadStatus.COMPLETED,
                bytesDownloaded = doneBytes,
                totalBytes = doneBytes,
                error = null,
                fileUri = uri.toString(),
                savedName = name
            )
            map + (request.id to next)
        }
    }

    private fun markFailed(request: DownloadRequest, message: String) {
        _states.update { map ->
            val current = map[request.id] ?: DownloadUi(
                trackId = request.id,
                title = request.title,
                artist = request.artist,
                status = DownloadStatus.FAILED
            )
            map + (request.id to current.copy(status = DownloadStatus.FAILED, error = message))
        }
        _messages.tryEmit("Download failed: $message")
    }

    private fun friendlyError(e: Exception): String {
        if (e is SecurityException) return "Folder access denied. Choose the download folder again."
        val message = e.message?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() }
        return message?.take(140) ?: "Download failed"
    }

    private fun cleanMime(mimeType: String, ext: String): String {
        val base = mimeType.substringBefore(';').trim().lowercase()
        if (base.startsWith("audio/") || base == "video/mp4" || base == "video/webm") return base
        return when (ext) {
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "webm" -> "audio/webm"
            "ogg" -> "audio/ogg"
            "wav" -> "audio/wav"
            "mp4" -> "video/mp4"
            else -> "audio/mpeg"
        }
    }

    private fun audioExtensionFor(mimeType: String, url: String): String {
        val mime = mimeType.substringBefore(';').trim().lowercase()
        return when {
            mime == "audio/mpeg" || mime == "audio/mp3" -> "mp3"
            mime == "audio/mp4" || mime == "audio/x-m4a" || mime == "audio/m4a" -> "m4a"
            mime == "audio/webm" -> "webm"
            mime == "audio/ogg" || mime == "audio/opus" -> "ogg"
            mime == "audio/wav" || mime == "audio/x-wav" -> "wav"
            mime.startsWith("audio/") -> mime.substringAfter('/').take(5)
            else -> url.substringBefore('?')
                .substringAfterLast('.', "")
                .lowercase()
                .takeIf { it in setOf("mp3", "m4a", "webm", "ogg", "opus", "wav", "mp4", "flac") }
                ?: "mp3"
        }
    }

    private fun safeFileBase(request: DownloadRequest): String {
        val raw = when {
            request.artist.isBlank() -> request.title
            request.title.isBlank() -> request.artist
            else -> "${request.artist} - ${request.title}"
        }
        val clean = raw.map { ch ->
            if (ch.code < 0x20 || ch.code == 0x7F || ch in "\\/:*?\"<>|") ' ' else ch
        }.joinToString("")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('.', ' ')
        val limited = clean.take(110).trimEnd('.', ' ')
        return limited.ifBlank { "track_" + Integer.toHexString(request.id.hashCode()) }
    }

    private companion object {
        const val KEY_FOLDER = "tree_uri"
        const val COMPLETED_PREFIX = "completed:"
    }
}
