package com.pixeltunes.ui

import android.widget.Toast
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pixeltunes.PixelTunesApp
import com.pixeltunes.player.PlayerUi
import com.pixeltunes.ui.components.CavaVisualizer
import com.pixeltunes.ui.components.Cover
import com.pixeltunes.ui.components.GlassIconButton
import com.pixeltunes.ui.components.GlyphIcon
import com.pixeltunes.ui.components.Ic
import com.pixeltunes.ui.components.PText
import com.pixeltunes.ui.components.PixelShape
import com.pixeltunes.ui.components.glass
import com.pixeltunes.ui.components.tapClickable
import com.pixeltunes.ui.theme.Pal
import kotlinx.coroutines.flow.collect

@Composable
fun AppRoot() {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as PixelTunesApp
    val ui by app.player.ui.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var showNow by remember { mutableStateOf(false) }

    LaunchedEffect(ui.error) {
        ui.error?.let { Toast.makeText(ctx, "Playback failed: $it", Toast.LENGTH_LONG).show() }
    }

    LaunchedEffect(Unit) {
        app.downloads.messages.collect { message ->
            Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show()
        }
    }

    BackHandler(showNow) { showNow = false }

    Box(
        Modifier
            .fillMaxSize()
            .background(Pal.Ink)
            .drawBehind {
                drawRect(
                    Brush.radialGradient(
                        listOf(Pal.Violet.copy(alpha = 0.45f), Color.Transparent),
                        center = Offset(size.width * 0.10f, size.height * 0.05f),
                        radius = size.width * 0.95f
                    )
                )
                drawRect(
                    Brush.radialGradient(
                        listOf(Pal.Red.copy(alpha = 0.28f), Color.Transparent),
                        center = Offset(size.width * 0.95f, size.height * 0.85f),
                        radius = size.width * 0.95f
                    )
                )
            }
    ) {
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
            Box(Modifier.fillMaxSize().background(Pal.Ink)) {
                NowPlayingScreen(onClose = { showNow = false })
            }
        }
    }
}

@Composable
private fun NavBar(selected: Int, onSelect: (Int) -> Unit) {
    val items = listOf(Ic.Library to "Library", Ic.Search to "Search", Ic.Settings to "Settings")
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .glass(PixelShape(3.dp))
            .padding(6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        items.forEachIndexed { i, (icon, label) ->
            val sel = i == selected
            Row(
                Modifier
                    .weight(1f)
                    .clip(PixelShape(3.dp))
                    .background(if (sel) Pal.Violet.copy(alpha = 0.50f) else Color.Transparent)
                    .tapClickable { onSelect(i) }
                    .padding(vertical = 11.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                GlyphIcon(icon, tint = if (sel) Pal.Cream else Pal.Silver, size = 22.dp)
                if (sel) {
                    Spacer(Modifier.width(8.dp))
                    PText(label, size = 13.sp, bold = true, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun MiniPlayer(ui: PlayerUi, onOpen: () -> Unit) {
    val app = LocalContext.current.applicationContext as PixelTunesApp
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .glass(PixelShape(3.dp), alpha = 0.12f)
            .tapClickable(onClick = onOpen)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Cover(ui.coverUrl, 46.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            PText(ui.title.ifBlank { "..." }, bold = true, maxLines = 1, size = 14.sp)
            PText(ui.artist, size = 12.sp, color = Pal.Silver, maxLines = 1)
        }
        CavaVisualizer(ui.isPlaying, Modifier.width(72.dp).height(34.dp), barsPerSide = 6)
        Spacer(Modifier.width(8.dp))
        GlassIconButton(
            kind = if (ui.isPlaying) Ic.Pause else Ic.Play,
            onClick = { app.player.toggle() },
            size = 44.dp,
            active = true
        )
    }
}
