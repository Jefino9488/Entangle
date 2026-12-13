package dev.entangle.app.telemetry

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/**
 * Lightweight ConnectivityManager observer exposing network transport categories
 * and invoking a recovery callback when connectivity is restored.
 */
class NetworkStatusMonitor(
    context: Context,
    private val onConnected: () -> Unit,
) {
    private val appContext = context.applicationContext
    private val connectivityManager: ConnectivityManager? =
        runCatching {
            appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        }.getOrNull()

    private var callback: ConnectivityManager.NetworkCallback? = null

    fun start() {
        val cm = connectivityManager ?: return
        if (callback != null) return
        val cb =
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    runCatching { onConnected() }
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    capabilities: NetworkCapabilities,
                ) {
                    if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                        runCatching { onConnected() }
                    }
                }
            }
        runCatching {
            cm.registerDefaultNetworkCallback(cb)
            callback = cb
        }
    }

    fun stop() {
        val cm = connectivityManager ?: return
        val cb = callback ?: return
        callback = null
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    fun currentStatus(): String {
        val cm = connectivityManager ?: return "unknown"
        val capabilities =
            runCatching {
                cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            }.getOrNull() ?: return "offline"
        if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return "offline"
        }
        return when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            else -> "online"
        }
    }

    fun isOnline(): Boolean = currentStatus() != "offline"
}
