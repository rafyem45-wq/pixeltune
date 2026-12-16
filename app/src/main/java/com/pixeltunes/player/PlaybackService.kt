package com.pixeltunes.player

import android.content.Intent
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.pixeltunes.PixelTunesApp
import com.pixeltunes.data.provider.YouTubeMusicProvider
import com.pixeltunes.data.provider.youtubeVideoId
import com.pixeltunes.data.settings.NetworkGuard
import com.pixeltunes.di.USER_AGENT
import java.io.IOException

/** Routes http(s) through the audio cache, everything else (content://, file://) straight through. */
private class RoutingDataSource(
    private val remote: DataSource,
    private val local: DataSource,
    private val youtube: YouTubeMusicProvider,
    private val guard: NetworkGuard
) : DataSource {
    private var active: DataSource? = null
    private var activeYoutubeVideoId: String? = null

    override fun addTransferListener(transferListener: TransferListener) {
        remote.addTransferListener(transferListener)
        local.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        runCatching { active?.close() }
        active = null
        activeYoutubeVideoId = null

        val uri = dataSpec.uri
        val videoId = youtubeVideoId(uri)
        if (videoId != null) {
            if (!guard.allowed()) throw IOException("Wi-Fi only mode is on")
            return openYoutube(dataSpec, videoId)
        }

        val scheme = uri.scheme
        active = if (scheme == "http" || scheme == "https") {
            if (!guard.allowed()) throw IOException("Wi-Fi only mode is on")
            remote
        } else local
        return active!!.open(dataSpec)
    }

    private fun openYoutube(dataSpec: DataSpec, videoId: String): Long {
        val firstUrl = youtube.resolveStream(videoId)
        try {
            return openResolved(dataSpec, firstUrl, videoId)
        } catch (e: IOException) {
            resetRemote()
            youtube.invalidateStream(videoId)
        }
        val freshUrl = youtube.resolveStream(videoId, force = true)
        return try {
            openResolved(dataSpec, freshUrl, videoId)
        } catch (e: IOException) {
            resetRemote()
            youtube.invalidateStream(videoId)
            throw e
        }
    }

    private fun openResolved(dataSpec: DataSpec, url: String, videoId: String): Long {
        runCatching { remote.close() }
        active = remote
        activeYoutubeVideoId = videoId
        return remote.open(dataSpec.withUri(Uri.parse(url)))
    }

    private fun resetRemote() {
        runCatching { remote.close() }
        active = null
        activeYoutubeVideoId = null
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val source = active ?: throw IOException("No active data source")
        return try {
            source.read(buffer, offset, length)
        } catch (e: IOException) {
            activeYoutubeVideoId?.let { youtube.invalidateStream(it) }
            throw e
        }
    }

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        active?.responseHeaders ?: emptyMap()

    override fun close() {
        try {
            active?.close()
        } finally {
            active = null
            activeYoutubeVideoId = null
        }
    }
}

class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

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
            RoutingDataSource(
                cached.createDataSource(),
                local.createDataSource(),
                app.container.youtube,
                app.container.guard
            )
        }

        val tap = SpectrumTap()
        val sink = DefaultAudioSink.Builder(this)
            .setAudioProcessors(arrayOf<AudioProcessor>(tap))
            .build()
        val renderers = RenderersFactory { handler, _, audioListener, _, _ ->
            arrayOf<Renderer>(
                MediaCodecAudioRenderer(this, MediaCodecSelector.DEFAULT, handler, audioListener, sink)
            )
        }

        val player = ExoPlayer.Builder(this, renderers)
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
        session = MediaSession.Builder(this, player).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
