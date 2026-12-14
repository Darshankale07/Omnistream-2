package com.example.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

data class NetworkMeteredSnapshot(
    val isMeteredOrCellular: Boolean,
    val isWifiUnmetered: Boolean,
)

/**
 * Pure, unit-testable policy governing OmniStream's Mobile Data Saver video quality cap.
 *
 * Behavior:
 * - When Mobile Data Saver is OFF -> returns `null` (uncapped 1080p / Best ABR).
 * - When Mobile Data Saver is ON and network is metered/cellular -> returns [configuredMaxHeight] (`480` or `720`).
 * - When Mobile Data Saver is ON and network is Wi-Fi / unmetered -> returns `null` (auto-restores 1080p / Best).
 */
object MobileDataSaverPolicy {

    const val CAP_480P = 480
    const val CAP_720P = 720
    const val DEFAULT_CAP_HEIGHT = CAP_480P

    fun sanitizeCapHeight(rawHeight: Int): Int =
        if (rawHeight == CAP_720P) CAP_720P else CAP_480P

    fun resolveMaxVideoHeight(
        dataSaverEnabled: Boolean,
        configuredCapHeight: Int,
        isMeteredOrCellular: Boolean,
    ): Int? {
        if (!dataSaverEnabled || !isMeteredOrCellular) return null
        return sanitizeCapHeight(configuredCapHeight)
    }

    /**
     * Converts a max video height cap to a matching max width (16:9 standard ceiling) for Media3
     * `TrackSelectionParameters.Builder.setMaxVideoSize(maxWidth, maxHeight)`.
     */
    fun maxWidthForHeightCap(maxHeight: Int): Int = when (sanitizeCapHeight(maxHeight)) {
        CAP_720P -> 1280
        else -> 854
    }

    /**
     * Reads current active network state from [ConnectivityManager].
     * Treats a connection as metered/cellular when `isActiveNetworkMetered` is true OR when
     * `TRANSPORT_CELLULAR` is active without `TRANSPORT_WIFI` / `TRANSPORT_ETHERNET`.
     */
    fun inspectCurrentNetwork(context: Context): NetworkMeteredSnapshot {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return NetworkMeteredSnapshot(isMeteredOrCellular = false, isWifiUnmetered = true)

        val activeNetwork = cm.activeNetwork
        val caps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val isWifiOrEthernet = caps != null && (
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            )
        val isCellularOnly = caps != null &&
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
            !isWifiOrEthernet
        val isNotMeteredCap = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
        val isMetered = cm.isActiveNetworkMetered || isCellularOnly || (caps != null && !isNotMeteredCap && !isWifiOrEthernet)
        return NetworkMeteredSnapshot(
            isMeteredOrCellular = isMetered,
            isWifiUnmetered = isWifiOrEthernet && !isMetered,
        )
    }

    /**
     * Observes live Wi-Fi <-> Cellular transitions via [ConnectivityManager.NetworkCallback].
     */
    fun observeMeteredState(context: Context): Flow<Boolean> = callbackFlow {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) {
            trySend(false)
            close()
            return@callbackFlow
        }

        fun emitCurrent() {
            trySend(inspectCurrentNetwork(context).isMeteredOrCellular)
        }

        emitCurrent()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                emitCurrent()
            }

            override fun onLost(network: Network) {
                emitCurrent()
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                emitCurrent()
            }
        }

        val registered = runCatching {
            cm.registerDefaultNetworkCallback(callback)
            true
        }.getOrElse {
            runCatching {
                val request = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                cm.registerNetworkCallback(request, callback)
                true
            }.getOrDefault(false)
        }

        awaitClose {
            if (registered) {
                runCatching { cm.unregisterNetworkCallback(callback) }
            }
        }
    }.distinctUntilChanged()
}
