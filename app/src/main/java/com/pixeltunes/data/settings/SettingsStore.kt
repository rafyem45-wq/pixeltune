package com.pixeltunes.data.settings

import android.content.Context
import android.net.ConnectivityManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class SettingsStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val defaultProviders = setOf("Audius", "Deezer", "iTunes", "MusicBrainz")

    private val _wifiOnly = MutableStateFlow(sp.getBoolean("wifi_only", false))
    val wifiOnly: StateFlow<Boolean> = _wifiOnly

    private val _providers = MutableStateFlow(sp.getStringSet("providers", null)?.toSet() ?: defaultProviders)
    val providers: StateFlow<Set<String>> = _providers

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
