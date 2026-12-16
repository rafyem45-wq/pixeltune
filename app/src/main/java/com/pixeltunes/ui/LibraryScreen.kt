package com.pixeltunes.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pixeltunes.PixelTunesApp
import com.pixeltunes.data.db.TrackEntity
import com.pixeltunes.data.download.toDownloadRequest
import com.pixeltunes.data.provider.toMediaItem
import com.pixeltunes.ui.components.PText
import com.pixeltunes.ui.components.GlassButton
import com.pixeltunes.ui.theme.Pal
import kotlinx.coroutines.launch

@Composable
fun LibraryScreen() {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as PixelTunesApp
    val repo = app.container.library
    val local by repo.local.collectAsState(initial = emptyList<TrackEntity>())
    val saved by repo.saved.collectAsState(initial = emptyList<TrackEntity>())
    var tab by remember { mutableIntStateOf(0) }
    var scanning by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val requestDownload = rememberDownloadRequester()

    fun scan() {
        scope.launch {
            scanning = true
            repo.scan()
            scanning = false
        }
    }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { scan() }

    LaunchedEffect(Unit) {
        if (hasAudioPermission(ctx)) scan() else launcher.launch(requiredPermissions())
    }

    val list = if (tab == 0) local else saved

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        PText("Your music", size = 28.sp, color = Pal.Cream, bold = true)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassButton("Device", { tab = 0 }, color = if (tab == 0) Pal.Red else Pal.Plum)
            GlassButton("Saved", { tab = 1 }, color = if (tab == 1) Pal.Red else Pal.Plum)
            GlassButton(if (scanning) "..." else "Scan", { scan() }, color = Pal.Blue)
        }
        Spacer(Modifier.height(12.dp))
        if (list.isEmpty()) {
            PText(
                if (tab == 0) "No songs found. Allow audio permission, then press SCAN."
                else "Nothing saved yet. Use + on a result in FIND.",
                color = Pal.Lavender
            )
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(list, key = { _, t -> t.id }) { i, t ->
                TrackRow(
                    title = t.title,
                    subtitle = listOf(t.artist, t.album).filter { it.isNotBlank() }.joinToString(" - "),
                    coverUrl = t.coverUrl,
                    onClick = { app.player.playQueue(list.map { it.toMediaItem() }, i) },
                    trailing = {
                        if (tab == 1) {
                            DownloadButton(t.toDownloadRequest(), requestDownload)
                        }
                    }
                )
            }
        }
    }
}
