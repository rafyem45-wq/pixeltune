package com.pixeltunes.player

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.pixeltunes.MainActivity
import com.pixeltunes.PixelTunesApp
import com.pixeltunes.data.db.TrackEntity
import com.pixeltunes.data.provider.toMediaItem
import com.pixeltunes.di.USER_AGENT
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val TAG = "PlaybackService"

private class RoutingDataSource(
    private val remote: DataSource,
    private val local: DataSource
) : DataSource {
    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        remote.addTransferListener(transferListener)
        local.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val scheme = dataSpec.uri.scheme?.lowercase()
        active = if (scheme == "http" || scheme == "https") remote else local
        return active!!.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        active!!.read(buffer, offset, length)

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        active?.responseHeaders ?: emptyMap()

    override fun close() {
        try {
            active?.close()
        } finally {
            active = null
        }
    }
}

class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var lastPosition = 0L
    private var lastMediaId = ""
    private var fallbackBusy = false
    private val triedUrls = mutableSetOf<String>()

    override fun onCreate() {
        super.onCreate()
        val app = application as PixelTunesApp
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(10_000)
        val cached = CacheDataSource.Factory()
            .setCache(app.container.audioCache)
            .setUpstreamDataSourceFactory(http)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val local = DefaultDataSource.Factory(this)
        val routed = DataSource.Factory {
            RoutingDataSource(cached.createDataSource(), local.createDataSource())
        }

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(routed))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()

        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val item = player.currentMediaItem
                Log.e(
                    TAG,
                    "ExoPlayer error code=${error.errorCodeName} mediaId=${item?.mediaId} uri=${item?.localConfiguration?.uri}: ${error.message}",
                    error
                )
                val pos = player.currentPosition
                if (pos != C.TIME_UNSET && pos > lastPosition) lastPosition = pos
                tryFallback(player)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val id = mediaItem?.mediaId.orEmpty()
                if (id != lastMediaId) {
                    lastMediaId = id
                    triedUrls.clear()
                    lastPosition = 0L
                }
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (player.playbackState == Player.STATE_READY) {
                    val pos = player.currentPosition
                    if (pos != C.TIME_UNSET && pos > lastPosition) lastPosition = pos
                }
            }
        })

        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .build()

        scope.launch {
            while (isActive) {
                audioSessionId = try { player.audioSessionId } catch (e: Exception) { 0 }
                delay(500)
            }
        }
    }

    private fun tryFallback(player: Player) {
        if (fallbackBusy) {
            Log.d(TAG, "tryFallback skipped: already in progress")
            return
        }
        val item = player.currentMediaItem
        if (item == null) {
            Log.w(TAG, "tryFallback skipped: currentMediaItem is null")
            return
        }
        val mediaId = item.mediaId
        if (mediaId.isBlank()) {
            Log.w(TAG, "tryFallback skipped: mediaId is blank")
            return
        }
        val failedUrl = item.localConfiguration?.uri?.toString()
        if (!failedUrl.isNullOrBlank()) {
            triedUrls += failedUrl
        }
        val app = application as PixelTunesApp
        fallbackBusy = true
        scope.launch {
            try {
                val entity = app.container.dao.get(mediaId) ?: run {
                    val title = item.mediaMetadata.title?.toString().orEmpty()
                    val artist = item.mediaMetadata.artist?.toString().orEmpty()
                    if (title.isBlank() && artist.isBlank()) {
                        Log.w(TAG, "tryFallback aborted: track missing in DB and metadata empty for mediaId=$mediaId")
                        return@launch
                    }
                    Log.w(TAG, "Track mediaId=$mediaId missing in DB; building transient entity for fallback")
                    TrackEntity(
                        id = mediaId,
                        title = title,
                        artist = artist,
                        album = item.mediaMetadata.albumTitle?.toString().orEmpty(),
                        durationMs = (item.mediaMetadata.durationMs ?: 0L).takeIf { it > 0L } ?: 0L,
                        uri = null,
                        previewUrl = null,
                        coverUrl = item.mediaMetadata.artworkUri?.toString(),
                        provider = item.mediaMetadata.extras?.getString("provider"),
                        lyrics = null,
                        isLocal = false,
                        favorite = false,
                        lastFetched = System.currentTimeMillis(),
                        resolverId = item.mediaMetadata.extras?.getString("resolverId")
                    )
                }
                if (entity.isLocal) {
                    Log.w(TAG, "tryFallback skipped for local track mediaId=$mediaId uri=$failedUrl")
                    return@launch
                }

                val excluded = triedUrls.toSet()
                var prepared = app.container.preparer.prepare(
                    entity,
                    forceRefresh = false,
                    excludeUrls = excluded
                )
                var next = prepared.sources.firstOrNull { it.url !in triedUrls }
                if (next == null) {
                    Log.i(TAG, "Cached sources exhausted for mediaId=$mediaId; forcing fresh stream resolve")
                    prepared = app.container.preparer.prepare(
                        entity,
                        forceRefresh = true,
                        excludeUrls = excluded
                    )
                    next = prepared.sources.firstOrNull { it.url !in triedUrls }
                }
                if (next == null) {
                    Log.e(
                        TAG,
                        "All playback fallback sources exhausted for mediaId=$mediaId title='${entity.title}' tried=${triedUrls.size}"
                    )
                    return@launch
                }
                if (player.currentMediaItem?.mediaId != mediaId) {
                    Log.d(
                        TAG,
                        "tryFallback aborted: current mediaId changed from $mediaId to ${player.currentMediaItem?.mediaId}"
                    )
                    return@launch
                }
                triedUrls += next.url
                val nextTrack = prepared.track.copy(
                    streamUrl = next.url,
                    streamExpiresAt = next.expiresAt,
                    resolverId = next.resolverId.takeIf { it.isNotBlank() } ?: prepared.track.resolverId,
                    previewOnly = next.isPreview
                )
                val nextItem = nextTrack.toMediaItem(next.url)
                if (nextItem.localConfiguration?.uri == null) {
                    Log.e(TAG, "tryFallback produced MediaItem without valid URI for mediaId=$mediaId")
                    return@launch
                }
                val position = lastPosition.coerceAtLeast(0L)
                val idx = player.currentMediaItemIndex
                Log.i(
                    TAG,
                    "Switching to fallback stream for mediaId=$mediaId provider=${next.provider} mime=${next.mimeType} preview=${next.isPreview} pos=$position"
                )
                if (idx in 0 until player.mediaItemCount) {
                    player.replaceMediaItem(idx, nextItem)
                    player.seekTo(idx, position)
                } else {
                    player.setMediaItem(nextItem, position)
                }
                player.prepare()
                player.play()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "tryFallback failed for mediaId=$mediaId", e)
            } finally {
                fallbackBusy = false
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        var audioSessionId: Int = 0
    }
}
