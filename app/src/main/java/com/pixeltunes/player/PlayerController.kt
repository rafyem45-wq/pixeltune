package com.pixeltunes.player

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val TAG = "PlayerController"

data class PlayerUi(
    val hasMedia: Boolean = false,
    val mediaId: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val provider: String = "",
    val releaseYear: Int = 0,
    val coverUrl: String? = null,
    val isPlaying: Boolean = false,
    val buffering: Boolean = false,
    val previewOnly: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    val repeat: Int = Player.REPEAT_MODE_OFF,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false
)

class PlayerController(private val ctx: Context, scope: CoroutineScope) {
    private val _ui = MutableStateFlow(PlayerUi())
    val ui: StateFlow<PlayerUi> = _ui.asStateFlow()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var controller: MediaController? = null
    private val pending = mutableListOf<(MediaController) -> Unit>()

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            refresh()
        }

        override fun onPlayerError(error: PlaybackException) {
            val item = controller?.currentMediaItem
            Log.e(
                TAG,
                "Player error code=${error.errorCodeName} mediaId=${item?.mediaId} uri=${item?.localConfiguration?.uri}: ${error.message}",
                error
            )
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
                Log.e(TAG, "Failed to connect MediaController to PlaybackService", e)
            }
        }, ContextCompat.getMainExecutor(ctx))

        scope.launch {
            while (isActive) {
                delay(500)
                val c = controller
                if (c != null && (c.isPlaying || c.playbackState == Player.STATE_BUFFERING)) refresh()
            }
        }
    }

    private fun refresh() {
        val c = controller ?: return
        val m = c.currentMediaItem
        val metadata = m?.mediaMetadata
        val rawDuration = c.duration
        val metaDuration = metadata?.durationMs ?: C.TIME_UNSET
        val duration = when {
            rawDuration != C.TIME_UNSET && rawDuration > 0 -> rawDuration
            metaDuration > 0 -> metaDuration
            else -> 0L
        }
        _ui.value = PlayerUi(
            hasMedia = m != null,
            mediaId = m?.mediaId ?: "",
            title = metadata?.title?.toString() ?: "",
            artist = metadata?.artist?.toString() ?: "",
            album = metadata?.albumTitle?.toString() ?: "",
            provider = metadata?.extras?.getString("provider").orEmpty(),
            releaseYear = metadata?.extras?.getInt("releaseYear") ?: 0,
            coverUrl = metadata?.artworkUri?.toString(),
            isPlaying = c.isPlaying,
            buffering = c.playbackState == Player.STATE_BUFFERING,
            previewOnly = metadata?.extras?.getBoolean("previewOnly") == true,
            positionMs = c.currentPosition.coerceAtLeast(0L),
            durationMs = duration,
            shuffle = c.shuffleModeEnabled,
            repeat = c.repeatMode,
            hasNext = c.hasNextMediaItem(),
            hasPrevious = c.hasPreviousMediaItem()
        )
    }

    private fun withController(block: (MediaController) -> Unit) {
        val runOnMain: () -> Unit = {
            val c = controller
            if (c != null) {
                block(c)
            } else {
                pending.add(block)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runOnMain()
        } else {
            mainHandler.post(runOnMain)
        }
    }

    fun playQueue(items: List<MediaItem>, startIndex: Int) {
        if (items.isEmpty()) {
            Log.w(TAG, "playQueue ignored: empty items list")
            return
        }
        val valid = mutableListOf<MediaItem>()
        var adjustedIndex = 0
        items.forEachIndexed { idx, item ->
            val uri = item.localConfiguration?.uri?.toString()
            if (uri.isNullOrBlank()) {
                Log.w(TAG, "Skipping MediaItem without valid URI: mediaId=${item.mediaId} title=${item.mediaMetadata.title}")
            } else {
                if (idx == startIndex) adjustedIndex = valid.size
                valid += item
            }
        }
        if (valid.isEmpty()) {
            Log.e(TAG, "playQueue aborted: no MediaItem had a playable URI (inputCount=${items.size})")
            return
        }
        val safeIndex = adjustedIndex.coerceIn(0, valid.lastIndex)
        val target = valid[safeIndex]
        Log.d(
            TAG,
            "Queuing ${valid.size} item(s) at index=$safeIndex mediaId=${target.mediaId} uri=${target.localConfiguration?.uri}"
        )
        withController { c ->
            c.setMediaItems(valid, safeIndex, 0L)
            c.prepare()
            c.play()
        }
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
