package com.pixeltunes.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pixeltunes.PixelTunesApp
import com.pixeltunes.data.download.toDownloadRequest
import com.pixeltunes.data.provider.RemoteTrack
import com.pixeltunes.data.provider.toEntity
import com.pixeltunes.data.provider.toMediaItem
import com.pixeltunes.ui.components.PText
import com.pixeltunes.ui.components.GlassButton
import com.pixeltunes.ui.components.GlassTextField
import com.pixeltunes.ui.theme.Pal
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SearchScreen() {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as PixelTunesApp
    val c = app.container
    val scope = rememberCoroutineScope()
    val requestDownload = rememberDownloadRequester()

    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<RemoteTrack>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(query) {
        if (query.trim().length < 2) {
            results = emptyList()
            message = null
            loading = false
            return@LaunchedEffect
        }
        delay(400) // debounce
        loading = true
        message = null
        val r = c.registry.search(query.trim())
        results = r
        loading = false
        if (r.isEmpty()) {
            message = if (c.guard.allowed()) "No results (or network error)." else "Wi-Fi only mode is on."
        }
    }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        PText("Search", size = 28.sp, color = Pal.Cream, bold = true)
        Spacer(Modifier.height(8.dp))
        GlassTextField(query, { query = it }, "song or artist...")
        Spacer(Modifier.height(12.dp))
        if (loading) PText("searching...", color = Pal.Blue)
        message?.let { PText(it, color = Pal.Lavender) }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(results, key = { "${it.provider}:${it.remoteId}" }) { t ->
                val sub = listOf(t.artist, t.album ?: "").filter { it.isNotBlank() }.joinToString(" - ")
                TrackRow(
                    title = t.title,
                    subtitle = sub + "  [" + t.sources.joinToString("+") + "]",
                    coverUrl = t.coverUrl,
                    onClick = {
                        if (t.previewUrl == null) {
                            Toast.makeText(ctx, "No preview for this track", Toast.LENGTH_SHORT).show()
                        } else if (!c.guard.allowed()) {
                            Toast.makeText(ctx, "Wi-Fi only mode is on", Toast.LENGTH_SHORT).show()
                        } else {
                            scope.launch {
                                val e = t.toEntity()
                                c.dao.insertIgnore(e)
                                app.player.playQueue(listOf(e.toMediaItem()), 0)
                            }
                        }
                    },
                    trailing = {
                        PText(
                            if (t.full) "FULL" else "30s",
                            size = 11.sp,
                            color = if (t.full) Pal.Lime else Pal.Orange,
                            bold = true
                        )
                        Spacer(Modifier.width(8.dp))
                        GlassButton("+", {
                            scope.launch {
                                val e = t.toEntity()
                                c.dao.insertIgnore(e)
                                c.dao.setFavorite(e.id, true)
                                Toast.makeText(ctx, "Saved", Toast.LENGTH_SHORT).show()
                            }
                        }, color = Pal.Green)
                        Spacer(Modifier.width(6.dp))
                        DownloadButton(t.toDownloadRequest(), requestDownload)
                    }
                )
            }
        }
    }
}
