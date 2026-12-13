package com.pixeltunes.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import com.pixeltunes.data.provider.RemoteTrack
import com.pixeltunes.data.provider.toEntity
import com.pixeltunes.data.provider.toMediaItem
import com.pixeltunes.ui.components.PText
import com.pixeltunes.ui.components.PixelButton
import com.pixeltunes.ui.components.PixelTextField
import com.pixeltunes.ui.components.pixelGlass
import com.pixeltunes.ui.theme.Pal
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
fun SearchScreen() {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as PixelTunesApp
    val c = app.container
    val scope = rememberCoroutineScope()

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
        delay(400)
        loading = true
        message = null
        val r = withTimeoutOrNull(20_000) { c.catalog.search(query.trim()) } ?: emptyList()
        results = r
        loading = false
        if (r.isEmpty()) {
            message = if (c.guard.allowed()) "No results (or network error)." else "Wi-Fi only mode is on."
        }
    }

    Column(Modifier.fillMaxSize().padding(14.dp)) {
        PText("FIND", size = 24.sp, color = Pal.Yellow, bold = true)
        PText("streams & previews across enabled sources", size = 11.sp, color = Pal.TextDim)
        Spacer(Modifier.height(10.dp))
        PixelTextField(query, { query = it }, "song or artist...")
        Spacer(Modifier.height(12.dp))
        if (loading) {
            PText(
                "searching...",
                color = Pal.Blue,
                bold = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .pixelGlass(fill = Pal.GlassDark, border = Pal.RimBlue, thickness = 1.dp, shadow = false)
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            )
            Spacer(Modifier.height(8.dp))
        }
        message?.let {
            PText(
                it,
                color = Pal.TextDim,
                modifier = Modifier
                    .fillMaxWidth()
                    .pixelGlass(fill = Pal.GlassDark, border = Pal.RimLight, thickness = 1.dp, shadow = false)
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            )
            Spacer(Modifier.height(8.dp))
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(results, key = { "${it.provider}:${it.remoteId}" }) { t ->
                val sub = listOf(t.artist, t.album ?: "").filter { it.isNotBlank() }.joinToString(" - ")
                val meta = buildString {
                    append(sub)
                    if (t.durationMs > 0) append("  ").append(fmt(t.durationMs))
                    append("  [").append(t.sources.joinToString("+")).append("]")
                }
                TrackRow(
                    title = t.title,
                    subtitle = meta,
                    coverUrl = t.coverUrl,
                    onClick = {
                        if (!c.guard.allowed()) {
                            Toast.makeText(ctx, "Wi-Fi only mode is on", Toast.LENGTH_SHORT).show()
                        } else {
                            scope.launch {
                                val base = t.toEntity()
                                c.dao.insertIgnore(base)
                                val stored = c.dao.get(base.id) ?: base
                                val prepared = c.preparer.prepare(stored)
                                val best = prepared.best
                                if (best == null) {
                                    Toast.makeText(ctx, "No playable source found", Toast.LENGTH_SHORT).show()
                                    return@launch
                                }
                                if (best.isPreview) {
                                    Toast.makeText(ctx, "Full stream unavailable - preview only", Toast.LENGTH_SHORT).show()
                                }
                                app.player.playQueue(listOf(prepared.track.toMediaItem(best.url)), 0)
                            }
                        }
                    },
                    trailing = {
                        PixelButton("+", {
                            scope.launch {
                                val e = t.toEntity()
                                c.dao.insertIgnore(e)
                                c.dao.setFavorite(e.id, true)
                                Toast.makeText(ctx, "Saved", Toast.LENGTH_SHORT).show()
                            }
                        }, color = Pal.Green)
                    }
                )
            }
        }
    }
}
