package com.pixeltunes.player

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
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
import com.pixeltunes.data.provider.toMediaItem
import com.pixeltunes.di.USER_AGENT
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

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
        val scheme = dataSpec.uri.scheme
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
        val http = DefaultHttpDataSource.Factory().setUserAgent(USER_AGENT)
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
                lastPosition = player.currentPosition.coerceAtLeast(lastPosition)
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
                    if (pos > lastPosition) lastPosition = pos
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
        if (fallbackBusy) return
        val item = player.currentMediaItem ?: return
        val mediaId = item.mediaId
        item.localConfiguration?.uri?.toString()?.let { triedUrls += it }
        val app = application as PixelTunesApp
        fallbackBusy = true
        scope.launch {
            try {
                val entity = app.container.dao.get(mediaId) ?: return@launch
                if (entity.isLocal) return@launch
                val prepared = app.container.preparer.prepare(entity)
                val next = prepared.sources.firstOrNull { it.url !in triedUrls } ?: return@launch
                triedUrls += next.url
                val position = lastPosition.coerceAtLeast(0L)
                player.setMediaItem(prepared.track.toMediaItem(next.url), position)
                player.prepare()
                player.play()
            } catch (e: Exception) {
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
