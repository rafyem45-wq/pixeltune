package com.pixeltunes.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import com.pixeltunes.data.provider.toMediaItem
import com.pixeltunes.ui.components.PText
import com.pixeltunes.ui.components.PixelButton
import com.pixeltunes.ui.components.pixelGlass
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

    Column(Modifier.fillMaxSize().padding(14.dp)) {
        PText("PIXELTUNES", size = 24.sp, color = Pal.Yellow, bold = true)
        PText(
            if (tab == 0) "${local.size} local track(s)" else "${saved.size} saved track(s)",
            size = 11.sp,
            color = Pal.TextDim
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PixelButton("DEVICE", { tab = 0 }, color = if (tab == 0) Pal.Red else Pal.Ink)
            PixelButton("SAVED", { tab = 1 }, color = if (tab == 1) Pal.Red else Pal.Ink)
            PixelButton(if (scanning) "..." else "SCAN", { scan() }, color = Pal.Blue)
        }
        Spacer(Modifier.height(12.dp))
        if (list.isEmpty()) {
            PText(
                if (tab == 0) "No songs found. Allow audio permission, then press SCAN."
                else "Nothing saved yet. Use + on a result in FIND.",
                color = Pal.TextDim,
                modifier = Modifier
                    .fillMaxWidth()
                    .pixelGlass(fill = Pal.GlassDark, border = Pal.RimLight, thickness = 1.dp, shadow = false)
                    .padding(12.dp)
            )
            Spacer(Modifier.height(8.dp))
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(list, key = { _, t -> t.id }) { i, t ->
                TrackRow(
                    title = t.title,
                    subtitle = listOf(t.artist, t.album).filter { it.isNotBlank() }.joinToString(" - "),
                    coverUrl = t.coverUrl,
                    onClick = {
                        if (t.isLocal) {
                            app.player.playQueue(list.map { it.toMediaItem() }, i)
                        } else {
                            scope.launch {
                                val prepared = app.container.preparer.prepare(t)
                                val best = prepared.best
                                if (best == null) {
                                    Toast.makeText(ctx, "No playable source found", Toast.LENGTH_SHORT).show()
                                } else {
                                    if (best.isPreview) {
                                        Toast.makeText(ctx, "Full stream unavailable - preview only", Toast.LENGTH_SHORT).show()
                                    }
                                    app.player.playQueue(listOf(prepared.track.toMediaItem(best.url)), 0)
                                }
                            }
                        }
                    }
                )
            }
        }
    }
}
