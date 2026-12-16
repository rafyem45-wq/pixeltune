package com.pixeltunes.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import com.pixeltunes.ui.components.PixelTextField
import com.pixeltunes.ui.components.PixelToggle
import com.pixeltunes.ui.components.pixelGlass
import com.pixeltunes.ui.theme.Pal
import kotlinx.coroutines.delay

@Composable
fun SettingsScreen() {
    val app = LocalContext.current.applicationContext as PixelTunesApp
    val c = app.container
    val settings = c.settings
    val wifiOnly by settings.wifiOnly.collectAsState()
    val providers by settings.providers.collectAsState()
    val spotifyId by settings.spotifyClientId.collectAsState()
    val spotifySecret by settings.spotifyClientSecret.collectAsState()
    val pipedInstances by settings.pipedInstances.collectAsState()
    val customResolvers by settings.customResolvers.collectAsState()
    val vizEnabled by settings.visualizerEnabled.collectAsState()
    val vizBars by settings.visualizerBars.collectAsState()
    val vizIntensity by settings.visualizerIntensity.collectAsState()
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
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        PText("SETTINGS", size = 24.sp, color = Pal.Yellow, bold = true)

        GlassSection("DATA") {
            PixelToggle("Wi-Fi only (block mobile data)", wifiOnly) { settings.setWifiOnly(it) }
            PText("Downloaded this session: ${session / 1024} KB", size = 12.sp, color = Pal.TextDim)
            PText("HTTP cache: ${cacheSize / 1024} KB", size = 12.sp, color = Pal.TextDim)
            Spacer(Modifier.height(4.dp))
            PixelButton("CLEAR HTTP CACHE", {
                try { c.client.cache?.evictAll() } catch (e: Exception) { }
            }, color = Pal.Brown)
        }

        GlassSection("SOURCES") {
            c.catalog.names.forEach { name ->
                PixelToggle(name, name in providers) { settings.setProvider(name, it) }
            }
            PText(
                "YouTube Music / Piped resolve full-length audio. Spotify enriches metadata when credentials are set.",
                size = 12.sp,
                color = Pal.TextDim
            )
        }

        GlassSection("SPOTIFY (optional)") {
            PText("Client ID", size = 12.sp, color = Pal.TextDim)
            PixelTextField(spotifyId, { settings.setSpotifyClientId(it.trim()) }, "spotify client id")
            Spacer(Modifier.height(4.dp))
            PText("Client secret", size = 12.sp, color = Pal.TextDim)
            PixelTextField(spotifySecret, { settings.setSpotifyClientSecret(it.trim()) }, "spotify client secret")
            PText(
                "Leave empty to disable enrichment. Missing credentials never block playback.",
                size = 12.sp,
                color = Pal.TextDim
            )
        }

        GlassSection("PIPED INSTANCES") {
            PText("Comma-separated API base URLs. Tried in order with automatic failover.", size = 12.sp, color = Pal.TextDim)
            PixelTextField(pipedInstances, { settings.setPipedInstances(it) }, "https://pipedapi.example")
            Spacer(Modifier.height(4.dp))
            PText("CUSTOM RESOLVER ENDPOINTS", size = 12.sp, color = Pal.TextDim)
            PixelTextField(customResolvers, { settings.setCustomResolvers(it) }, "https://my-piped-api.example")
        }

        GlassSection("VISUALIZER") {
            PixelToggle("Cava-style spectrum bars", vizEnabled) { on ->
                settings.setVisualizerEnabled(on)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PixelButton("BARS $vizBars", {
                    val values = listOf(16, 24, 32, 48, 64)
                    val next = values[(values.indexOf(vizBars).coerceAtLeast(0) + 1) % values.size]
                    settings.setVisualizerBars(next)
                }, color = Pal.Plum)
                PixelButton("INT ${"%.1f".format(vizIntensity)}", {
                    val values = listOf(0.6f, 1f, 1.5f, 2f)
                    val idx = values.indexOfFirst { it >= vizIntensity }
                    val next = values[((if (idx < 0) 0 else idx) + 1) % values.size]
                    settings.setVisualizerIntensity(next)
                }, color = Pal.Plum)
            }
            PText(
                "Smooth playback-synced spectrum bars. Default is off to save battery.",
                size = 12.sp,
                color = Pal.TextDim
            )
        }
    }
}

@Composable
private fun GlassSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .pixelGlass(fill = Pal.GlassMid, border = Pal.RimLight, thickness = 2.dp, shadow = true)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        PText(title, color = Pal.Blue, bold = true, size = 13.sp)
        content()
    }
}
