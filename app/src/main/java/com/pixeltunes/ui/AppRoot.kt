package com.pixeltunes.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pixeltunes.PixelTunesApp
import com.pixeltunes.player.PlayerUi
import com.pixeltunes.ui.components.PText
import com.pixeltunes.ui.components.PixelButton
import com.pixeltunes.ui.components.PixelCover
import com.pixeltunes.ui.components.PixelProgressBar
import com.pixeltunes.ui.components.pixelBox
import com.pixeltunes.ui.components.pixelClickable
import com.pixeltunes.ui.theme.Pal

@Composable
fun AppRoot() {
    val app = LocalContext.current.applicationContext as PixelTunesApp
    val ui by app.player.ui.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var showNow by remember { mutableStateOf(false) }

    BackHandler(showNow) { showNow = false }

    Box(Modifier.fillMaxSize().background(Pal.Ink)) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            Box(Modifier.weight(1f)) {
                when (tab) {
                    0 -> LibraryScreen()
                    1 -> SearchScreen()
                    else -> SettingsScreen()
                }
            }
            if (ui.hasMedia) MiniPlayer(ui, onOpen = { showNow = true })
            NavBar(tab) { tab = it }
        }
        if (showNow) {
            Box(Modifier.fillMaxSize().background(Pal.Ink).systemBarsPadding()) {
                NowPlayingScreen(onClose = { showNow = false })
            }
        }
    }
}

@Composable
private fun NavBar(selected: Int, onSelect: (Int) -> Unit) {
    val labels = listOf("LIB", "FIND", "SET")
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        labels.forEachIndexed { i, l ->
            PixelButton(
                text = l,
                onClick = { onSelect(i) },
                modifier = Modifier.weight(1f),
                color = if (i == selected) Pal.Red else Pal.Plum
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
            .padding(horizontal = 12.dp)
            .pixelBox(fill = Pal.Black, border = Pal.Yellow)
            .pixelClickable(onClick = onOpen)
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PixelCover(ui.coverUrl, 40.dp)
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
                    color = if (ui.buffering) Pal.Blue else Pal.Silver,
                    maxLines = 1
                )
            }
            PixelButton(if (ui.isPlaying) "||" else "PLAY", { app.player.toggle() }, color = Pal.Green)
        }
        Spacer(Modifier.height(6.dp))
        PixelProgressBar(progress = progress, color = Pal.Yellow, height = 6.dp)
    }
}
