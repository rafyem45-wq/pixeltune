package com.pixeltunes.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pixeltunes.PixelTunesApp
import com.pixeltunes.player.PlayerUi
import com.pixeltunes.ui.components.PText
import com.pixeltunes.ui.components.PixelButton
import com.pixeltunes.ui.components.PixelCover
import com.pixeltunes.ui.components.PixelProgressBar
import com.pixeltunes.ui.components.pixelClickable
import com.pixeltunes.ui.components.pixelGlass
import com.pixeltunes.ui.theme.Pal

private fun Modifier.pixelGlassBackdrop(): Modifier = drawBehind {
    drawRect(Pal.Void)
    // Stepped pixel backdrop planes (no blur, no gradient — pure crisp pixel depth)
    drawRect(Pal.InkDeep, topLeft = Offset(0f, 0f), size = Size(size.width, size.height * 0.42f))
    drawRect(Pal.GlassPlum.copy(alpha = 0.22f), topLeft = Offset(size.width * 0.45f, size.height * 0.08f), size = Size(size.width * 0.55f, size.height * 0.28f))
    drawRect(Pal.GlassTint.copy(alpha = 0.30f), topLeft = Offset(0f, size.height * 0.58f), size = Size(size.width * 0.62f, size.height * 0.26f))
    val step = 24.dp.toPx()
    var y = step
    while (y < size.height) {
        drawRect(Pal.GridLine, topLeft = Offset(0f, y), size = Size(size.width, 1.dp.toPx()))
        y += step * 2f
    }
}

@Composable
fun AppRoot() {
    val app = LocalContext.current.applicationContext as PixelTunesApp
    val ui by app.player.ui.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var showNow by remember { mutableStateOf(false) }

    BackHandler(showNow) { showNow = false }

    Box(Modifier.fillMaxSize().pixelGlassBackdrop()) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            Box(Modifier.weight(1f)) {
                when (tab) {
                    0 -> LibraryScreen()
                    1 -> SearchScreen()
                    else -> SettingsScreen()
                }
            }
            AnimatedVisibility(
                visible = ui.hasMedia,
                enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 2 },
                exit = fadeOut(tween(140)) + slideOutVertically(tween(160)) { it / 2 }
            ) {
                MiniPlayer(ui, onOpen = { showNow = true })
            }
            NavBar(tab) { tab = it }
        }
        AnimatedVisibility(
            visible = showNow,
            enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 10 },
            exit = fadeOut(tween(150)) + slideOutVertically(tween(180)) { it / 10 }
        ) {
            Box(Modifier.fillMaxSize().pixelGlassBackdrop().systemBarsPadding()) {
                NowPlayingScreen(onClose = { showNow = false })
            }
        }
    }
}

@Composable
private fun NavBar(selected: Int, onSelect: (Int) -> Unit) {
    val labels = listOf("LIB", "FIND", "SET")
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .pixelGlass(fill = Pal.GlassDark, border = Pal.RimLight, thickness = 2.dp, shadow = true)
            .padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        labels.forEachIndexed { i, l ->
            PixelButton(
                text = l,
                onClick = { onSelect(i) },
                modifier = Modifier.weight(1f),
                color = if (i == selected) Pal.Red else Pal.Ink
            )
        }
    }
}

@Composable
private fun MiniPlayer(ui: PlayerUi, onOpen: () -> Unit) {
    val app = LocalContext.current.applicationContext as PixelTunesApp
    val progress = if (ui.durationMs > 0) ui.positionMs.toFloat() / ui.durationMs else 0f
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .pixelGlass(
                fill = Pal.GlassDark,
                border = if (ui.previewOnly) Pal.Orange else Pal.RimYellow,
                rim = Pal.RimStrong,
                thickness = 2.dp,
                shadow = true
            )
            .pixelClickable(onClick = onOpen)
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PixelCover(ui.coverUrl, 42.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                PText(
                    ui.title.ifBlank { "..." },
                    bold = true,
                    maxLines = 1,
                    color = if (ui.previewOnly) Pal.Peach else Pal.Cream
                )
                PText(
                    if (ui.buffering) "buffering..." else ui.artist,
                    size = 12.sp,
                    color = if (ui.buffering) Pal.Blue else Pal.TextDim,
                    maxLines = 1
                )
            }
            Spacer(Modifier.width(8.dp))
            PixelButton(if (ui.isPlaying) "||" else "PLAY", { app.player.toggle() }, color = Pal.Green)
        }
        Spacer(Modifier.height(7.dp))
        PixelProgressBar(progress = progress, color = Pal.Yellow, height = 8.dp)
    }
}
