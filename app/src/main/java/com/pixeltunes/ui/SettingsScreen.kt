package com.pixeltunes.ui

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
import com.pixeltunes.ui.components.PixelButton
import com.pixeltunes.ui.components.PixelToggle
import com.pixeltunes.ui.theme.Pal
import kotlinx.coroutines.delay

@Composable
fun SettingsScreen() {
    val app = LocalContext.current.applicationContext as PixelTunesApp
    val c = app.container
    val wifiOnly by c.settings.wifiOnly.collectAsState()
    val providers by c.settings.providers.collectAsState()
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
        PText("SETTINGS", size = 22.sp, color = Pal.Yellow, bold = true)
        Spacer(Modifier.height(8.dp))

        PText("DATA", color = Pal.Blue, bold = true)
        PixelToggle("Wi-Fi only (block mobile data)", wifiOnly) { c.settings.setWifiOnly(it) }
        PText("Downloaded this session: ${session / 1024} KB", size = 12.sp, color = Pal.Silver)
        PText("HTTP cache: ${cacheSize / 1024} KB", size = 12.sp, color = Pal.Silver)
        Spacer(Modifier.height(4.dp))
        PixelButton("CLEAR HTTP CACHE", {
            try { c.client.cache?.evictAll() } catch (e: Exception) { }
        }, color = Pal.Brown)

        Spacer(Modifier.height(16.dp))
        PText("PROVIDERS", color = Pal.Blue, bold = true)
        c.registry.names.forEach { name ->
            PixelToggle(name, name in providers) { c.settings.setProvider(name, it) }
        }
        PText("Metadata + 30s previews only. Covers are tiny and cached.", size = 12.sp, color = Pal.Silver)
    }
}
