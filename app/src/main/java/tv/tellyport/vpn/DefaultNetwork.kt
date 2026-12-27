package tv.tellyport.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import com.mikelward.androidlog.safe
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import tv.tellyport.log.TellyportLog

/**
 * The handle of the network apps use by default, VPN or not, and null while there's none.
 * Wi-Fi to mobile data, one Wi-Fi to another, or a VPN coming up each emits a new handle.
 */
fun defaultNetworkHandles(context: Context): Flow<Long?> = callbackFlow {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    if (connectivity == null) {
        TellyportLog.warning("network: No ConnectivityManager; not watching the default network")
        awaitClose()
        return@callbackFlow
    }
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            trySend(network.networkHandle)
        }

        override fun onLost(network: Network) {
            trySend(null)
        }
    }
    try {
        connectivity.registerDefaultNetworkCallback(callback)
    } catch (ex: RuntimeException) {
        // Too many callbacks, or a platform refusal: the lookup still runs on open and return.
        TellyportLog.failure(ex, "network: Couldn't watch the default network")
        awaitClose()
        return@callbackFlow
    }
    awaitClose {
        try {
            connectivity.unregisterNetworkCallback(callback)
        } catch (ex: IllegalArgumentException) {
            // Already unregistered: nothing left to clean up.
            TellyportLog.event("network: Default network callback was already gone: %s", safe(ex.javaClass.simpleName))
        }
    }
}.distinctUntilChanged()

/**
 * The handle of the current direct (non-VPN) internet network, or null when offline.
 * When a VPN is active on top of Wi-Fi or Ethernet, returns the underlying non-VPN network's
 * handle so cached local-country results remain usable across VPN sessions on the same network.
 */
fun currentDirectNetworkHandle(context: Context): Long? {
    val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return null
    val active = connectivity.activeNetwork
    if (active != null) {
        val caps = connectivity.getNetworkCapabilities(active)
        if (caps != null && !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) {
            return active.networkHandle
        }
    }
    @Suppress("DEPRECATION")
    val candidates = connectivity.allNetworks.mapNotNull { network ->
        val caps = connectivity.getNetworkCapabilities(network) ?: return@mapNotNull null
        if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
        if (!caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) return@mapNotNull null
        if (!caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)) return@mapNotNull null
        val rank = when {
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> 0
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> 1
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> 2
            else -> 3
        }
        val validated = if (caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 0 else 1
        Triple(validated, rank, network.networkHandle)
    }
    return candidates.minWithOrNull(compareBy<Triple<Int, Int, Long>> { it.first }.thenBy { it.second }.thenBy { it.third })?.third
}

/**
 * Short, non-PII transport label for the current direct (non-VPN) internet network:
 * `"ethernet"`, `"wifi"`, `"cellular"`, or `"other"` (null when offline).
 */
fun currentDirectNetworkTransport(context: Context): String? {
    val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return null
    val active = connectivity.activeNetwork
    val activeCaps = active?.let { connectivity.getNetworkCapabilities(it) }
    val caps = if (activeCaps != null && !activeCaps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) {
        activeCaps
    } else {
        @Suppress("DEPRECATION")
        connectivity.allNetworks.mapNotNull { network ->
            val c = connectivity.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
            if (!c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) return@mapNotNull null
            if (!c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)) return@mapNotNull null
            val rank = when {
                c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> 0
                c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> 1
                c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> 2
                else -> 3
            }
            val validated = if (c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 0 else 1
            Triple(validated, rank, c)
        }.minWithOrNull(compareBy<Triple<Int, Int, android.net.NetworkCapabilities>> { it.first }.thenBy { it.second })?.third
    } ?: return null
    return when {
        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
        else -> "other"
    }
}

/** Whether a network other than the VPN reaches the internet, as Android last checked. */
fun hasDirectInternet(context: Context): Boolean {
    val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
    @Suppress("DEPRECATION")
    return connectivity.allNetworks.any { network ->
        val caps = connectivity.getNetworkCapabilities(network) ?: return@any false
        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}
