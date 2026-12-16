package com.pixeltunes

import android.app.Application
import coil.Coil
import coil.ImageLoader
import com.pixeltunes.data.download.DownloadManager
import com.pixeltunes.di.AppContainer
import com.pixeltunes.player.PlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class PixelTunesApp : Application() {
    lateinit var container: AppContainer
        private set
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val player: PlayerController by lazy { PlayerController(this, appScope) }
    val downloads: DownloadManager by lazy {
        DownloadManager(this, container.downloadClient, container.youtube, appScope)
    }

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        Coil.setImageLoader(
            ImageLoader.Builder(this)
                .okHttpClient(container.client)
                .crossfade(false)
                .build()
        )
    }
}
