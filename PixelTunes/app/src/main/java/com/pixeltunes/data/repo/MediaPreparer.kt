package com.pixeltunes.data.repo

import com.pixeltunes.data.db.TrackDao
import com.pixeltunes.data.db.TrackEntity
import com.pixeltunes.data.provider.ResolverRegistry
import com.pixeltunes.data.provider.SpotifyClient
import com.pixeltunes.data.provider.StreamSource

data class PreparedTrack(
    val track: TrackEntity,
    val sources: List<StreamSource>
) {
    val best: StreamSource? get() = sources.firstOrNull { !it.isPreview } ?: sources.firstOrNull()
    val hasFullStream: Boolean get() = sources.any { !it.isPreview }
}

class MediaPreparer(
    private val dao: TrackDao,
    private val resolvers: ResolverRegistry,
    private val spotify: SpotifyClient
) {
    suspend fun prepare(input: TrackEntity): PreparedTrack {
        if (input.isLocal) return PreparedTrack(input, emptyList())
        var track = input
        try {
            if (spotify.configured) {
                spotify.enrich(track)?.let { meta ->
                    track = track.copy(
                        title = meta.title.ifBlank { track.title },
                        artist = meta.artist.ifBlank { track.artist },
                        album = meta.album ?: track.album,
                        coverUrl = meta.coverUrl ?: track.coverUrl,
                        durationMs = if (meta.durationMs > 0) meta.durationMs else track.durationMs,
                        isrc = meta.isrc ?: track.isrc,
                        releaseYear = if (meta.releaseYear > 0) meta.releaseYear else track.releaseYear
                    )
                }
            }
        } catch (e: Exception) {
        }
        val sources = try { resolvers.resolve(track) } catch (e: Exception) { emptyList() }
        val chosen = sources.firstOrNull { !it.isPreview } ?: sources.firstOrNull()
        if (chosen != null) {
            track = track.copy(
                streamUrl = chosen.url,
                streamExpiresAt = chosen.expiresAt,
                resolverId = track.resolverId ?: chosen.resolverId.takeIf { it.isNotBlank() },
                previewOnly = chosen.isPreview
            )
        }
        try {
            dao.setMeta(
                track.id,
                track.title,
                track.artist,
                track.album,
                track.coverUrl,
                track.isrc,
                track.releaseYear,
                track.durationMs
            )
            if (chosen != null) {
                dao.setStream(
                    track.id,
                    track.streamUrl,
                    track.streamExpiresAt,
                    track.resolverId,
                    track.previewOnly
                )
            }
        } catch (e: Exception) {
        }
        return PreparedTrack(track, sources)
    }
}
