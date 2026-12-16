package com.pixeltunes.data.provider

import com.pixeltunes.data.settings.SettingsStore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

class CatalogRepository(
    private val metadata: ProviderRegistry,
    private val resolvers: ResolverRegistry,
    private val spotify: SpotifyClient,
    private val settings: SettingsStore
) {
    val names: List<String> get() = metadata.names + resolvers.names + listOf("Spotify")

    suspend fun search(query: String): List<RemoteTrack> = coroutineScope {
        val enabled = settings.providers.value
        val jobs = buildList {
            add(async { try { metadata.search(query) } catch (e: Exception) { emptyList() } })
            add(async { try { resolvers.search(query) } catch (e: Exception) { emptyList() } })
            if ("Spotify" in enabled && spotify.configured) {
                add(async { try { spotify.search(query) } catch (e: Exception) { emptyList() } })
            }
        }
        mergeRemoteTracks(jobs.awaitAll().flatten())
    }
}
