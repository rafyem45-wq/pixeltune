package com.pixeltunes.data.settings

import android.content.Context
import android.net.ConnectivityManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class SettingsStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val defaultProviders = setOf(
        "Deezer", "iTunes", "MusicBrainz", "YouTube Music", "Piped", "Spotify"
    )

    private val _wifiOnly = MutableStateFlow(sp.getBoolean("wifi_only", false))
    val wifiOnly: StateFlow<Boolean> = _wifiOnly

    private val _providers = MutableStateFlow(loadProviders())
    val providers: StateFlow<Set<String>> = _providers

    private fun loadProviders(): Set<String> {
        val stored = sp.getStringSet("providers", null)?.toSet()
        if (!sp.getBoolean("providers_seeded_v2", false)) {
            val seeded = if (stored == null) defaultProviders else stored + setOf("YouTube Music", "Piped", "Spotify")
            sp.edit().putStringSet("providers", seeded).putBoolean("providers_seeded_v2", true).apply()
            return seeded
        }
        return stored ?: defaultProviders
    }

    private val _spotifyClientId = MutableStateFlow(sp.getString("spotify_client_id", "") ?: "")
    val spotifyClientId: StateFlow<String> = _spotifyClientId

    private val _spotifyClientSecret = MutableStateFlow(sp.getString("spotify_client_secret", "") ?: "")
    val spotifyClientSecret: StateFlow<String> = _spotifyClientSecret

    private val _pipedInstances = MutableStateFlow(sp.getString("piped_instances", "") ?: "")
    val pipedInstances: StateFlow<String> = _pipedInstances

    private val _customResolvers = MutableStateFlow(sp.getString("custom_resolvers", "") ?: "")
    val customResolvers: StateFlow<String> = _customResolvers

    private val _visualizerEnabled = MutableStateFlow(sp.getBoolean("viz_enabled", false))
    val visualizerEnabled: StateFlow<Boolean> = _visualizerEnabled

    private val _visualizerBars = MutableStateFlow(sp.getInt("viz_bars", 32))
    val visualizerBars: StateFlow<Int> = _visualizerBars

    private val _visualizerIntensity = MutableStateFlow(sp.getFloat("viz_intensity", 1f))
    val visualizerIntensity: StateFlow<Float> = _visualizerIntensity

    fun setWifiOnly(v: Boolean) {
        sp.edit().putBoolean("wifi_only", v).apply()
        _wifiOnly.value = v
    }

    fun setProvider(name: String, on: Boolean) {
        val next = if (on) _providers.value + name else _providers.value - name
        sp.edit().putStringSet("providers", next).apply()
        _providers.value = next
    }

    fun setSpotifyClientId(v: String) {
        sp.edit().putString("spotify_client_id", v).apply()
        _spotifyClientId.value = v
    }

    fun setSpotifyClientSecret(v: String) {
        sp.edit().putString("spotify_client_secret", v).apply()
        _spotifyClientSecret.value = v
    }

    fun setPipedInstances(v: String) {
        sp.edit().putString("piped_instances", v).apply()
        _pipedInstances.value = v
    }

    fun setCustomResolvers(v: String) {
        sp.edit().putString("custom_resolvers", v).apply()
        _customResolvers.value = v
    }

    fun setVisualizerEnabled(v: Boolean) {
        sp.edit().putBoolean("viz_enabled", v).apply()
        _visualizerEnabled.value = v
    }

    fun setVisualizerBars(v: Int) {
        val clamped = v.coerceIn(8, 64)
        sp.edit().putInt("viz_bars", clamped).apply()
        _visualizerBars.value = clamped
    }

    fun setVisualizerIntensity(v: Float) {
        val clamped = v.coerceIn(0.3f, 2.5f)
        sp.edit().putFloat("viz_intensity", clamped).apply()
        _visualizerIntensity.value = clamped
    }
}

class NetworkGuard(private val ctx: Context, private val settings: SettingsStore) {
    fun allowed(): Boolean {
        if (!settings.wifiOnly.value) return true
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return !cm.isActiveNetworkMetered
    }
}
