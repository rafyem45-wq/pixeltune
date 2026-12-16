package com.pixeltunes.player

import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.C
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class PlayerUi(
    val hasMedia: Boolean = false,
    val mediaId: String = "",
    val title: String = "",
    val artist: String = "",
    val coverUrl: String? = null,
    val mediaUri: String? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    val repeat: Int = Player.REPEAT_MODE_OFF,
    val error: String? = null
)

class PlayerController(private val ctx: Context, scope: CoroutineScope) {
    private val _ui = MutableStateFlow(PlayerUi())
    val ui: StateFlow<PlayerUi> = _ui.asStateFlow()

    private var controller: MediaController? = null
    private val pending = mutableListOf<(MediaController) -> Unit>()
    private var lastError: String? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            refresh()
        }

        override fun onPlayerError(error: PlaybackException) {
            lastError = error.message?.takeIf { it.isNotBlank() } ?: "Playback failed"
            refresh()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            lastError = null
            refresh()
        }
    }

    init {
        val token = SessionToken(ctx, ComponentName(ctx, PlaybackService::class.java))
        val future = MediaController.Builder(ctx, token).buildAsync()
        future.addListener({
            try {
                val c = future.get()
                controller = c
                c.addListener(listener)
                pending.forEach { it(c) }
                pending.clear()
                refresh()
            } catch (e: Exception) {
                // service connection failed; UI stays idle
            }
        }, ContextCompat.getMainExecutor(ctx))

        scope.launch {
            while (true) {
                delay(500)
                if (controller?.isPlaying == true) refresh()
            }
        }
    }

    private fun refresh() {
        val c = controller ?: return
        val m = c.currentMediaItem
        val dur = c.duration
        _ui.value = PlayerUi(
            hasMedia = m != null,
            mediaId = m?.mediaId ?: "",
            title = m?.mediaMetadata?.title?.toString() ?: "",
            artist = m?.mediaMetadata?.artist?.toString() ?: "",
            coverUrl = m?.mediaMetadata?.artworkUri?.toString(),
            mediaUri = m?.localConfiguration?.uri?.toString(),
            isPlaying = c.isPlaying,
            positionMs = c.currentPosition.coerceAtLeast(0L),
            durationMs = if (dur == C.TIME_UNSET) 0L else dur.coerceAtLeast(0L),
            shuffle = c.shuffleModeEnabled,
            repeat = c.repeatMode,
            error = lastError
        )
    }

    private fun withController(block: (MediaController) -> Unit) {
        val c = controller
        if (c != null) block(c) else pending.add(block)
    }

    fun playQueue(items: List<MediaItem>, startIndex: Int) = withController { c ->
        lastError = null
        c.setMediaItems(items, startIndex, 0L)
        c.prepare()
        c.play()
    }

    fun toggle() = withController { if (it.isPlaying) it.pause() else it.play() }
    fun next() = withController { it.seekToNextMediaItem() }
    fun previous() = withController { it.seekToPreviousMediaItem() }
    fun seekTo(ms: Long) = withController { it.seekTo(ms) }
    fun toggleShuffle() = withController { it.shuffleModeEnabled = !it.shuffleModeEnabled }
    fun cycleRepeat() = withController {
        it.repeatMode = when (it.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }
}
