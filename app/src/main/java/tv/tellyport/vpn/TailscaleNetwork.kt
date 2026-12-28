package tv.tellyport.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import tv.tellyport.log.TellyportLog

/** One network interface, in the form `tailscale-engine/interfaces.go` reads. */
@Serializable
internal data class NetworkInterfaceDto(
    val name: String,
    val index: Int,
    val mtu: Int,
    val up: Boolean,
    val loopback: Boolean,
    val pointToPoint: Boolean,
    val addresses: List<String>
)

/**
 * This device's network interfaces for the Tailscale engine, which Android stops from reading
 * them itself. Empty when they can't be read, which the engine reports as an error.
 */
internal fun networkInterfacesJson(): String {
    val interfaces = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
    } catch (ex: SocketException) {
        TellyportLog.failure(ex, "tailscale: Failed to list network interfaces")
        return ""
    }
    val dtos = interfaces.mapNotNull { nif ->
        try {
            NetworkInterfaceDto(
                name = nif.name,
                index = nif.index,
                mtu = nif.mtu,
                up = nif.isUp,
                loopback = nif.isLoopback,
                pointToPoint = nif.isPointToPoint,
                addresses = nif.interfaceAddresses.mapNotNull { address ->
                    address?.address?.let { cidr(it, address.networkPrefixLength.toInt()) }
                }
            )
        } catch (ex: SocketException) {
            // It went away while being read. The others still count.
            TellyportLog.failure(ex, "tailscale: Failed to read a network interface")
            null
        }
    }
    return Json.encodeToString(ListSerializer(NetworkInterfaceDto.serializer()), dtos)
}

/** `address/prefix`, without the `%wlan0` Java adds to a link-local address. */
internal fun cidr(address: InetAddress, prefix: Int): String =
    "${address.hostAddress.orEmpty().substringBefore('%')}/$prefix"

/**
 * Calls [onChanged] whenever a network other than a VPN comes, goes or changes address, for as
 * long as the app runs: the engine it's for lives that long too.
 */
internal fun watchDirectNetworks(context: Context, onChanged: () -> Unit) {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    if (connectivity == null) {
        TellyportLog.warning("tailscale: No ConnectivityManager; not watching for network changes")
        return
    }
    val request = NetworkRequest.Builder()
        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        .build()
    try {
        connectivity.registerNetworkCallback(
            request,
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = onChanged()
                override fun onLost(network: Network) = onChanged()
                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = onChanged()
            }
        )
    } catch (ex: RuntimeException) {
        // Too many callbacks, or a platform refusal. The engine still looks every ten minutes.
        TellyportLog.failure(ex, "tailscale: Couldn't watch for network changes")
    }
}
