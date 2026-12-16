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
        merge(lists.flatten())
    }

    private fun merge(all: List<RemoteTrack>): List<RemoteTrack> {
        val map = LinkedHashMap<String, RemoteTrack>()
        for (t in all) {
            val k = norm(t.title) + "|" + norm(t.artist)
            val old = map[k]
            map[k] = if (old == null) t else {
                val takeNewStream = t.full && !old.full
                old.copy(
                    provider = if (takeNewStream) t.provider else old.provider,
                    remoteId = if (takeNewStream) t.remoteId else old.remoteId,
                    album = old.album ?: t.album,
                    coverUrl = old.coverUrl ?: t.coverUrl,
                    previewUrl = if (takeNewStream) t.previewUrl else (old.previewUrl ?: t.previewUrl),
                    full = old.full || t.full,
                    durationMs = if (old.durationMs > 0) old.durationMs else t.durationMs,
                    sources = old.sources + t.sources
                )
            }
        }
        return map.values.toList()
    }

    private fun norm(s: String): String =
        s.lowercase()
            .replace(Regex("\\(.*?\\)|\\[.*?\\]"), "")
            .replace(Regex("[^\\p{L}\\p{N}]"), "")
}
