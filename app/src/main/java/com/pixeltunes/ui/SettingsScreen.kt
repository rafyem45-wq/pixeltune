package com.pixeltunes.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pixeltunes.PixelTunesApp
import com.pixeltunes.ui.components.PText
import com.pixeltunes.ui.components.GlassButton
import com.pixeltunes.ui.components.GlassToggle
import com.pixeltunes.ui.theme.Pal
import kotlinx.coroutines.delay

@Composable
fun SettingsScreen() {
    val app = LocalContext.current.applicationContext as PixelTunesApp
    val c = app.container
    val wifiOnly by c.settings.wifiOnly.collectAsState()
    val providers by c.settings.providers.collectAsState()
    val folder by app.downloads.folder.collectAsState()
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) app.downloads.setFolder(uri)
    }
    var session by remember { mutableLongStateOf(0L) }
    var cacheSize by remember { mutableLongStateOf(0L) }

    LaunchedEffect(Unit) {
        while (true) {
            session = c.downloadedBytes.get()
            cacheSize = try { c.client.cache?.size() ?: 0L } catch (e: Exception) { 0L }
            delay(1000)
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        PText("Settings", size = 28.sp, color = Pal.Cream, bold = true)
        Spacer(Modifier.height(8.dp))

        PText("Data", color = Pal.Pink, bold = true)
        GlassToggle("Wi-Fi only (block mobile data)", wifiOnly) { c.settings.setWifiOnly(it) }
        PText("Downloaded this session: ${session / 1024} KB", size = 12.sp, color = Pal.Silver)
        PText("HTTP cache: ${cacheSize / 1024} KB", size = 12.sp, color = Pal.Silver)
        Spacer(Modifier.height(4.dp))
        GlassButton("Clear cache", {
            try { c.client.cache?.evictAll() } catch (e: Exception) { }
        }, color = Pal.Plum)

        Spacer(Modifier.height(16.dp))
        PText("Sources", color = Pal.Pink, bold = true)
        c.registry.names.forEach { name ->
            GlassToggle(name, name in providers) { c.settings.setProvider(name, it) }
        }
        PText("Metadata + previews. YouTube Music plays full tracks. Covers are tiny and cached.", size = 12.sp, color = Pal.Silver)

        Spacer(Modifier.height(16.dp))
        PText("Downloads", color = Pal.Pink, bold = true)
        val folderLabel = folder?.let { Uri.parse(it).lastPathSegment ?: it } ?: "No folder selected"
        PText("Folder: $folderLabel", size = 12.sp, color = Pal.Silver, maxLines = 1)
        Spacer(Modifier.height(4.dp))
        GlassButton(
            if (folder == null) "Choose folder" else "Change folder",
            { folderPicker.launch(null) },
            color = Pal.Blue
        )
        PText("Full tracks only. Preview clips are never downloaded.", size = 12.sp, color = Pal.Silver)
    }
}
