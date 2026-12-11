package com.example

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.example.core.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class OmniStreamApp : Application(), ImageLoaderFactory {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Silently refresh remote provider config (6h DataStore TTL) and sync download Wi-Fi preference
        appScope.launch {
            container.omniDownloadEngine.setWifiOnlyDownloads(
                container.settingsStore.getWifiOnlyDownloads(),
            )
            container.remoteProviderConfigRepository.refreshIfStale()
        }
    }

    override fun newImageLoader(): ImageLoader = container.imageLoader
}
