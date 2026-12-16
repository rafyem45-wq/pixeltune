package com.pixeltunes.data.repo

import android.util.Log
import com.pixeltunes.data.db.TrackDao
import com.pixeltunes.data.db.TrackEntity
import com.pixeltunes.data.provider.ResolverRegistry
import com.pixeltunes.data.provider.SpotifyClient
import com.pixeltunes.data.provider.StreamSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "MediaPreparer"
private const val DIAG_TAG = "PixelTunesDiag"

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
    private val cacheLock = Any()
    private val sourceCache = object : LinkedHashMap<String, List<StreamSource>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<StreamSource>>?): Boolean =
            size > 50
    }

    suspend fun prepare(
        input: TrackEntity,
        forceRefresh: Boolean = false,
        excludeUrls: Set<String> = emptySet()
    ): PreparedTrack {
        if (input.isLocal) return PreparedTrack(input, emptyList())
        var track = input

        Log.d(
            DIAG_TAG,
            "prepare() start id=${track.id} title='${track.title}' artist='${track.artist}' provider=${track.provider} forceRefresh=$forceRefresh excluded=${excludeUrls.size}"
        )

        if (!forceRefresh && excludeUrls.isNotEmpty()) {
            val now = System.currentTimeMillis()
            val cached = synchronized(cacheLock) {
                sourceCache[track.id]?.toList()
            }?.filter { s ->
                s.url.isNotBlank() &&
                    s.url !in excludeUrls &&
                    (s.expiresAt == 0L || s.expiresAt > now + 60_000L)
            }.orEmpty()
            if (cached.isNotEmpty()) {
                val next = cached.firstOrNull { !it.isPreview } ?: cached.first()
                track = track.copy(
                    streamUrl = next.url,
                    streamExpiresAt = next.expiresAt,
                    resolverId = track.resolverId ?: next.resolverId.takeIf { it.isNotBlank() },
                    previewOnly = next.isPreview
                )
                Log.d(
                    TAG,
                    "Reusing ${cached.size} cached fallback source(s) for id=${track.id} nextProvider=${next.provider}"
                )
                return PreparedTrack(track, cached)
            }
        }

        if (!forceRefresh) {
            try {
                if (spotify.configured) {
                    withTimeoutOrNull(8_000) { spotify.enrich(track) }?.let { meta ->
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
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Spotify enrich failed for id=${track.id}: ${e.message}")
            }
        }

        val sources = try {
            resolvers.resolve(track, excludeUrls = excludeUrls, forceRefresh = forceRefresh)
                .filter { it.url.startsWith("https://") || it.url.startsWith("http://") }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "ResolverRegistry.resolve failed for id=${track.id}", e)
            emptyList()
        }

        synchronized(cacheLock) {
            if (sources.isNotEmpty()) {
                sourceCache[track.id] = sources
            } else if (forceRefresh) {
                sourceCache.remove(track.id)
            }
        }

        val chosen = sources.firstOrNull { !it.isPreview } ?: sources.firstOrNull()
        if (chosen != null) {
            track = track.copy(
                streamUrl = chosen.url,
                streamExpiresAt = chosen.expiresAt,
                resolverId = track.resolverId ?: chosen.resolverId.takeIf { it.isNotBlank() },
                previewOnly = chosen.isPreview
            )
            Log.d(
                TAG,
                "Prepared id=${track.id} sources=${sources.size} chosenProvider=${chosen.provider} preview=${chosen.isPreview}"
            )
            Log.d(
                DIAG_TAG,
                "prepare() SUCCESS id=${track.id} sources=${sources.size} mime=${chosen.mimeType} bitrate=${chosen.bitrate} url=${chosen.url.take(120)}"
            )
        } else {
            Log.w(
                TAG,
                "No playable source found for id=${track.id} title='${track.title}' artist='${track.artist}' provider=${track.provider} hasPreview=${!track.previewUrl.isNullOrBlank()} excluded=${excludeUrls.size}"
            )
            Log.w(
                DIAG_TAG,
                "prepare() FAILED id=${track.id} title='${track.title}' artist='${track.artist}' storedUrl=${!track.streamUrl.isNullOrBlank()} previewUrl=${!track.previewUrl.isNullOrBlank()}"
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
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed persisting prepared track id=${track.id}: ${e.message}")
        }
        return PreparedTrack(track, sources)
    }
}
