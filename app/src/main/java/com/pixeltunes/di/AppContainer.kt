package com.pixeltunes.di

import android.content.Context
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.room.Room
import com.pixeltunes.data.db.AppDb
import com.pixeltunes.data.provider.AudiusProvider
import com.pixeltunes.data.provider.DeezerProvider
import com.pixeltunes.data.provider.ItunesProvider
import com.pixeltunes.data.provider.MusicBrainzProvider
import com.pixeltunes.data.provider.ProviderRegistry
import com.pixeltunes.data.provider.YouTubeMusicProvider
import com.pixeltunes.data.repo.LibraryRepository
import com.pixeltunes.data.repo.LyricsRepository
import com.pixeltunes.data.settings.NetworkGuard
import com.pixeltunes.data.settings.SettingsStore
import okhttp3.Cache
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

const val USER_AGENT = "PixelTunes/0.1 (https://github.com/rafyem45-wq/pixeltune)"

class AppContainer(private val ctx: Context) {
    val settings = SettingsStore(ctx)
    val guard = NetworkGuard(ctx, settings)
    val downloadedBytes = AtomicLong(0)

    val client: OkHttpClient = OkHttpClient.Builder()
        .cache(Cache(File(ctx.cacheDir, "http"), 50L * 1024 * 1024))
        .addInterceptor(Interceptor { chain ->
            if (!guard.allowed()) throw IOException("Wi-Fi only mode is on")
            val request = chain.request()
            val withAgent = if (request.header("User-Agent") == null) {
                request.newBuilder().header("User-Agent", USER_AGENT).build()
            } else request
            chain.proceed(withAgent)
        })
        .addNetworkInterceptor(Interceptor { chain ->
            val resp = chain.proceed(chain.request())
            val len = resp.body?.contentLength() ?: -1L
            if (len > 0) downloadedBytes.addAndGet(len)
            // force 24h caching so repeated searches / covers cost no data
            resp.newBuilder()
                .header("Cache-Control", "public, max-age=86400")
                .removeHeader("Pragma")
                .build()
        })
        .build()

    val downloadClient: OkHttpClient = client.newBuilder().cache(null).build()

    val db: AppDb = Room.databaseBuilder(ctx, AppDb::class.java, "pixeltunes.db")
        .fallbackToDestructiveMigration()
        .build()
    val dao = db.trackDao()

    val library = LibraryRepository(ctx, dao)
    val lyrics = LyricsRepository(client, dao)
    val youtube = YouTubeMusicProvider(client, ctx)
    val registry = ProviderRegistry(
        listOf(
            youtube,
            AudiusProvider(client),
            DeezerProvider(client),
            ItunesProvider(client),
            MusicBrainzProvider(client)
        ),
        settings
    )

    val audioCache: SimpleCache by lazy {
        SimpleCache(
            File(ctx.cacheDir, "audio"),
            LeastRecentlyUsedCacheEvictor(200L * 1024 * 1024),
            StandaloneDatabaseProvider(ctx)
        )
    }
}
