package com.pixeltunes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import coil.compose.AsyncImage
import com.pixeltunes.PixelTunesApp
import com.pixeltunes.data.db.TrackEntity
import com.pixeltunes.data.download.DownloadRequest
import com.pixeltunes.data.download.isFullYoutubeMedia
import com.pixeltunes.data.download.toDownloadRequest
import com.pixeltunes.ui.components.CavaVisualizer
import com.pixeltunes.ui.components.Cover
import com.pixeltunes.ui.components.GlassIconButton
import com.pixeltunes.ui.components.GlassProgressBar
import com.pixeltunes.ui.components.GlyphIcon
import com.pixeltunes.ui.components.Ic
import com.pixeltunes.ui.components.PText
import com.pixeltunes.ui.components.PixelShape
import com.pixeltunes.ui.components.glass
import com.pixeltunes.ui.components.tapClickable
import com.pixeltunes.ui.theme.Pal

data class LrcLine(val timeMs: Long, val text: String)

fun parseLrc(raw: String): List<LrcLine> {
    val re = Regex("""\[(\d+):(\d+)(?:[.:](\d+))?\](.*)""")
    return raw.lines().mapNotNull { line ->
        val m = re.matchEntire(line.trim()) ?: return@mapNotNull null
        val min = m.groupValues[1].toLong()
        val sec = m.groupValues[2].toLong()
        val frac = m.groupValues[3]
        val ms = if (frac.isEmpty()) 0L else frac.padEnd(3, '0').take(3).toLong()
        LrcLine(min * 60000 + sec * 1000 + ms, m.groupValues[4].trim())
    }
}

@Composable
fun NowPlayingScreen(onClose: () -> Unit) {
    val app = LocalContext.current.applicationContext as PixelTunesApp
    val ui by app.player.ui.collectAsState()
    val requestDownload = rememberDownloadRequester()
    var lyrics by remember { mutableStateOf<String?>(null) }
    var track by remember { mutableStateOf<TrackEntity?>(null) }
    val downloadRequest = remember(ui.mediaId, track, ui.title, ui.artist, ui.mediaUri, ui.coverUrl) {
        val entity = track?.takeIf { it.id == ui.mediaId }
        if (entity != null) {
            entity.toDownloadRequest()
        } else {
            val uri = ui.mediaUri
            if (ui.mediaId.isBlank() || uri.isNullOrBlank()) null
            else DownloadRequest(
                id = ui.mediaId,
                title = ui.title,
                artist = ui.artist,
                album = null,
                mediaUri = uri,
                coverUrl = ui.coverUrl,
                full = isFullYoutubeMedia(uri)
            )
        }
    }

    LaunchedEffect(ui.mediaId) {
        lyrics = null
        track = null
        if (ui.mediaId.isNotEmpty()) {
            val e = app.container.dao.get(ui.mediaId)
            track = e
            if (e != null) lyrics = app.container.lyrics.get(e)
        }
    }
    val lines = remember(lyrics) { lyrics?.let { parseLrc(it) }.orEmpty() }
    val current = lines.indexOfLast { it.timeMs <= ui.positionMs }
    val listState = rememberLazyListState()
    LaunchedEffect(current) {
        if (current >= 0) listState.animateScrollToItem((current - 2).coerceAtLeast(0))
    }

    val big = ui.coverUrl

    Box(Modifier.fillMaxSize()) {
        // blurred cover as the backdrop (blur needs Android 12+, older phones just get a dim image)
        if (big != null) {
            AsyncImage(
                model = big,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().blur(48.dp)
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(Pal.Ink.copy(alpha = 0.55f), Pal.Ink.copy(alpha = 0.94f))
                    )
                )
        )

        Column(
            Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(Ic.Close, onClose, size = 44.dp)
                PText(
                    "Now playing",
                    modifier = Modifier.weight(1f),
                    color = Pal.Silver,
                    size = 13.sp,
                    textAlign = TextAlign.Center
                )
                if (downloadRequest != null) {
                    DownloadButton(downloadRequest, requestDownload, size = 44.dp)
                } else {
                    Spacer(Modifier.size(44.dp))
                }
            }
            Spacer(Modifier.height(14.dp))
            Cover(big, 210.dp, pixels = 56)
            Spacer(Modifier.height(16.dp))
            PText(
                ui.title.ifBlank { "..." },
                size = 20.sp,
                bold = true,
                maxLines = 2,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            PText(
                ui.artist,
                size = 14.sp,
                color = Pal.Silver,
                maxLines = 1,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(14.dp))
            CavaVisualizer(ui.isPlaying, Modifier.fillMaxWidth().height(64.dp), barsPerSide = 24)
            Spacer(Modifier.height(10.dp))
            GlassProgressBar(
                progress = if (ui.durationMs > 0) ui.positionMs.toFloat() / ui.durationMs else 0f,
                onSeek = { f -> app.player.seekTo((f * ui.durationMs).toLong()) }
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                PText(fmt(ui.positionMs), size = 12.sp, color = Pal.Silver)
                PText(fmt(ui.durationMs), size = 12.sp, color = Pal.Silver)
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                GlassIconButton(Ic.Shuffle, { app.player.toggleShuffle() }, size = 46.dp, active = ui.shuffle)
                GlassIconButton(Ic.Prev, { app.player.previous() }, size = 52.dp)
                Box(
                    Modifier
                        .size(72.dp)
                        .clip(PixelShape(3.dp))
                        .background(Brush.linearGradient(listOf(Pal.Red, Pal.Violet)))
                        .tapClickable { app.player.toggle() },
                    contentAlignment = Alignment.Center
                ) {
                    GlyphIcon(if (ui.isPlaying) Ic.Pause else Ic.Play, size = 34.dp)
                }
                GlassIconButton(Ic.Next, { app.player.next() }, size = 52.dp)
                GlassIconButton(
                    if (ui.repeat == Player.REPEAT_MODE_ONE) Ic.RepeatOne else Ic.Repeat,
                    { app.player.cycleRepeat() },
                    size = 46.dp,
                    active = ui.repeat != Player.REPEAT_MODE_OFF
                )
            }
            Spacer(Modifier.height(14.dp))
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .glass(PixelShape(3.dp))
                    .padding(12.dp)
            ) {
                when {
                    lines.isNotEmpty() -> LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                        itemsIndexed(lines) { i, l ->
                            PText(
                                l.text.ifBlank { "..." },
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                size = if (i == current) 18.sp else 14.sp,
                                color = if (i == current) Pal.Cream else Pal.Lavender,
                                bold = i == current,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                    !lyrics.isNullOrBlank() -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        PText(
                            lyrics ?: "",
                            size = 14.sp,
                            color = Pal.Silver,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    else -> PText(
                        "No lyrics",
                        color = Pal.Lavender,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}
