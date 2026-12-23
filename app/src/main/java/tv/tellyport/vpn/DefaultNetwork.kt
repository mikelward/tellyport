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
