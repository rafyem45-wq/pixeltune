package com.pixeltunes.data.settings

import android.content.Context
import android.net.ConnectivityManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class SettingsStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val defaultProviders = setOf("YouTube Music", "Audius", "Deezer", "iTunes", "MusicBrainz")

    private val _wifiOnly = MutableStateFlow(sp.getBoolean("wifi_only", false))
    val wifiOnly: StateFlow<Boolean> = _wifiOnly

    private val _providers = MutableStateFlow(loadProviders())
    val providers: StateFlow<Set<String>> = _providers

    private fun loadProviders(): Set<String> {
        val stored = sp.getStringSet("providers", null)?.toSet()
        val migrated = sp.getBoolean("providers_youtube_migrated", false)
        val initial = when {
            stored == null -> defaultProviders
            !migrated -> stored + "YouTube Music"
            else -> stored
        }
        if (stored == null || !migrated) {
            sp.edit()
                .putStringSet("providers", initial)
                .putBoolean("providers_youtube_migrated", true)
                .apply()
        }
        return initial
    }

    fun setWifiOnly(v: Boolean) {
        sp.edit().putBoolean("wifi_only", v).apply()
        _wifiOnly.value = v
    }

    fun setProvider(name: String, on: Boolean) {
        val next = if (on) _providers.value + name else _providers.value - name
        sp.edit().putStringSet("providers", next).apply()
        _providers.value = next
    }
}

class NetworkGuard(private val ctx: Context, private val settings: SettingsStore) {
    fun allowed(): Boolean {
        if (!settings.wifiOnly.value) return true
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return !cm.isActiveNetworkMetered
    }
}
