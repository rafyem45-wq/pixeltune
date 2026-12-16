package com.pixeltunes.data.provider

import com.pixeltunes.data.settings.SettingsStore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

class ProviderRegistry(
    private val providers: List<MetadataProvider>,
    private val settings: SettingsStore
) {
    val names: List<String> get() = providers.map { it.name }

    suspend fun search(query: String): List<RemoteTrack> = coroutineScope {
        val enabled = settings.providers.value
        val lists = providers
            .filter { it.name in enabled }
            .map { p -> async { try { p.search(query) } catch (e: Exception) { emptyList() } } }
            .awaitAll()
        mergeRemoteTracks(lists.flatten())
    }
}
