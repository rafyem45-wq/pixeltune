package com.pixeltunes.di

import android.content.Context
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.pixeltunes.data.db.AppDb
import com.pixeltunes.data.provider.CatalogRepository
import com.pixeltunes.data.provider.DeezerProvider
import com.pixeltunes.data.provider.ItunesProvider
import com.pixeltunes.data.provider.MusicBrainzProvider
import com.pixeltunes.data.provider.PipedApi
import com.pixeltunes.data.provider.PipedResolver
import com.pixeltunes.data.provider.ProviderRegistry
import com.pixeltunes.data.provider.ResolverRegistry
import com.pixeltunes.data.provider.SpotifyClient
import com.pixeltunes.data.provider.YouTubeMusicResolver
import com.pixeltunes.data.repo.LibraryRepository
import com.pixeltunes.data.repo.LyricsRepository
import com.pixeltunes.data.repo.MediaPreparer
import com.pixeltunes.data.settings.NetworkGuard
import com.pixeltunes.data.settings.SettingsStore
import okhttp3.Cache
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

const val USER_AGENT = "PixelTunes/0.1 (https://github.com/pixeltunes-app)"

class AppContainer(private val ctx: Context) {
    val settings = SettingsStore(ctx)
    val guard = NetworkGuard(ctx, settings)
    val downloadedBytes = AtomicLong(0)

    val client: OkHttpClient = OkHttpClient.Builder()
        .cache(Cache(File(ctx.cacheDir, "http"), 50L * 1024 * 1024))
        .addInterceptor(Interceptor { chain ->
            if (!guard.allowed()) throw IOException("Wi-Fi only mode is on")
            chain.proceed(chain.request().newBuilder().header("User-Agent", USER_AGENT).build())
        })
        .addNetworkInterceptor(Interceptor { chain ->
            val resp = chain.proceed(chain.request())
            val len = resp.body?.contentLength() ?: -1L
            if (len > 0) downloadedBytes.addAndGet(len)
            resp.newBuilder()
                .header("Cache-Control", "public, max-age=86400")
                .removeHeader("Pragma")
                .build()
        })
        .build()

    private val migration1To2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE tracks ADD COLUMN resolverId TEXT")
            db.execSQL("ALTER TABLE tracks ADD COLUMN streamUrl TEXT")
            db.execSQL("ALTER TABLE tracks ADD COLUMN streamExpiresAt INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE tracks ADD COLUMN isrc TEXT")
            db.execSQL("ALTER TABLE tracks ADD COLUMN releaseYear INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE tracks ADD COLUMN previewOnly INTEGER NOT NULL DEFAULT 0")
        }
    }

    val db: AppDb = Room.databaseBuilder(ctx, AppDb::class.java, "pixeltunes.db")
        .addMigrations(migration1To2)
        .fallbackToDestructiveMigration()
        .build()
    val dao = db.trackDao()

    val library = LibraryRepository(ctx, dao)
    val lyrics = LyricsRepository(client, dao)
    val registry = ProviderRegistry(
        listOf(DeezerProvider(client), ItunesProvider(client), MusicBrainzProvider(client)),
        settings
    )

    val spotify = SpotifyClient(client, settings)
    val pipedApi = PipedApi(client, settings)
    val resolvers = ResolverRegistry(
        listOf(YouTubeMusicResolver(pipedApi), PipedResolver(pipedApi)),
        settings
    )
    val catalog = CatalogRepository(registry, resolvers, spotify, settings)
    val preparer = MediaPreparer(dao, resolvers, spotify)

    val audioCache: SimpleCache by lazy {
        SimpleCache(
            File(ctx.cacheDir, "audio"),
            LeastRecentlyUsedCacheEvictor(200L * 1024 * 1024),
            StandaloneDatabaseProvider(ctx)
        )
    }
}
