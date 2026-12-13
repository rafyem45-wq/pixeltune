package com.pixeltunes.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import com.pixeltunes.PixelTunesApp
import com.pixeltunes.player.PlaybackService
import com.pixeltunes.ui.components.CavaVisualizer
import com.pixeltunes.ui.components.PText
import com.pixeltunes.ui.components.PixelButton
import com.pixeltunes.ui.components.PixelCover
import com.pixeltunes.ui.components.PixelProgressBar
import com.pixeltunes.ui.components.pixelGlass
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
    val settings = app.container.settings
    val ui by app.player.ui.collectAsState()
    val vizEnabled by settings.visualizerEnabled.collectAsState()
    val vizBars by settings.visualizerBars.collectAsState()
    val vizIntensity by settings.visualizerIntensity.collectAsState()
    var lyrics by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(ui.mediaId) {
        lyrics = null
        if (ui.mediaId.isNotEmpty()) {
            val e = app.container.dao.get(ui.mediaId)
            if (e != null) lyrics = app.container.lyrics.get(e)
        }
    }
    val lines = remember(lyrics) { lyrics?.let { parseLrc(it) }.orEmpty() }
    val current = lines.indexOfLast { it.timeMs <= ui.positionMs }
    val listState = rememberLazyListState()
    LaunchedEffect(current) {
        if (current >= 0) listState.animateScrollToItem((current - 2).coerceAtLeast(0))
    }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .pixelGlass(fill = Pal.GlassMid, border = Pal.RimLight, thickness = 1.dp, shadow = false)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                PText(
                    ui.provider.ifBlank { "NOW PLAYING" }.substringBefore('+').uppercase(),
                    size = 12.sp,
                    color = Pal.Cream,
                    bold = true,
                    maxLines = 1
                )
                if (ui.previewOnly) {
                    PText("PREVIEW ONLY", size = 10.sp, color = Pal.Orange, bold = true)
                } else if (ui.hasMedia) {
                    PText("FULL STREAM", size = 10.sp, color = Pal.Lime, bold = true)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PixelButton(
                    if (vizEnabled) "VIZ ON" else "VIZ",
                    { settings.setVisualizerEnabled(!vizEnabled) },
                    color = if (vizEnabled) Pal.Lime else Pal.Plum
                )
                PixelButton("X", onClose, color = Pal.Gray)
            }
        }
        Spacer(Modifier.height(10.dp))

        BoxWithConstraints(
            Modifier.fillMaxWidth().weight(0.40f),
            contentAlignment = Alignment.Center
        ) {
            val cover = minOf(maxWidth - 8.dp, maxHeight - 8.dp, 312.dp).coerceAtLeast(96.dp)
            PixelCover(ui.coverUrl, cover)
        }

        Spacer(Modifier.height(12.dp))
        PText(
            ui.title.ifBlank { "..." },
            size = 19.sp,
            color = Pal.Cream,
            bold = true,
            maxLines = 2,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(2.dp))
        PText(ui.artist, size = 14.sp, color = Pal.TextDim, maxLines = 1)
        if (ui.album.isNotBlank()) {
            val detail = listOf(ui.album, if (ui.releaseYear > 0) ui.releaseYear.toString() else "")
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            Spacer(Modifier.height(2.dp))
            PText(detail, size = 11.sp, color = Pal.Blue, maxLines = 1)
        }
        if (ui.buffering) {
            Spacer(Modifier.height(6.dp))
            PText(
                "BUFFERING...",
                size = 11.sp,
                color = Pal.Blue,
                bold = true,
                modifier = Modifier
                    .pixelGlass(fill = Pal.GlassDark, border = Pal.RimBlue, thickness = 1.dp, shadow = false)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }

        Spacer(Modifier.height(10.dp))
        if (vizEnabled) {
            CavaVisualizer(
                enabled = vizEnabled,
                isPlaying = ui.isPlaying,
                sessionId = PlaybackService.audioSessionId,
                bars = vizBars,
                intensity = vizIntensity,
                modifier = Modifier.fillMaxWidth(),
                positionMs = ui.positionMs,
                durationMs = ui.durationMs
            )
            Spacer(Modifier.height(8.dp))
        }

        PixelProgressBar(
            progress = if (ui.durationMs > 0) ui.positionMs.toFloat() / ui.durationMs else 0f,
            onSeek = { f -> app.player.seekTo((f * ui.durationMs).toLong()) }
        )
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            PText(fmt(ui.positionMs), size = 12.sp, color = Pal.TextDim)
            PText(fmt(ui.durationMs), size = 12.sp, color = Pal.TextDim)
        }

        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PixelButton("SHF", { app.player.toggleShuffle() }, color = if (ui.shuffle) Pal.Lime else Pal.Plum)
            PixelButton("|<", { app.player.previous() }, color = if (ui.hasPrevious) Pal.Blue else Pal.Gray)
            PixelButton(if (ui.isPlaying) "||" else "PLAY", { app.player.toggle() }, color = Pal.Red)
            PixelButton(">|", { app.player.next() }, color = if (ui.hasNext) Pal.Blue else Pal.Gray)
            PixelButton(
                when (ui.repeat) {
                    Player.REPEAT_MODE_ONE -> "RP1"
                    Player.REPEAT_MODE_ALL -> "RPA"
                    else -> "RP"
                },
                { app.player.cycleRepeat() },
                color = if (ui.repeat == Player.REPEAT_MODE_OFF) Pal.Plum else Pal.Lime
            )
        }

        Spacer(Modifier.height(12.dp))
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .pixelGlass(fill = Pal.GlassDark, border = Pal.RimLight, thickness = 2.dp, shadow = true)
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            when {
                lines.isNotEmpty() -> LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    itemsIndexed(lines) { i, l ->
                        PText(
                            l.text.ifBlank { "..." },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            size = if (i == current) 16.sp else 13.sp,
                            color = if (i == current) Pal.Yellow else Pal.TextDim,
                            bold = i == current,
                            textAlign = TextAlign.Center
                        )
                    }
                }
                !lyrics.isNullOrBlank() -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    PText(lyrics ?: "", size = 13.sp, color = Pal.TextDim, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                }
                else -> PText("no lyrics", color = Pal.Lavender, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
            }
        }
    }
}
