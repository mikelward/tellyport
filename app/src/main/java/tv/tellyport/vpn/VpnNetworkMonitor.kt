package tv.tellyport.vpn

import com.mikelward.androidlog.safe
import tv.tellyport.log.TellyportLog
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.Inet6Address

/**
 * Live state of Android's [NetworkCapabilities.TRANSPORT_VPN] tunnel transport.
 *
 * Uses [LinkProperties]-based [inferredBackend] instead of `NetworkCapabilities.getOwnerUid()`,
 * which Android 14 redacts (`Process.INVALID_UID`) for external VPN apps.
 */
data class VpnConnectionState(
    val isConnected: Boolean = false,
    val hasInternetCapability: Boolean = false,
    val interfaceName: String? = null,
    val networkHandle: Long? = null,
    val inferredBackend: InferredVpnBackend = InferredVpnBackend.NONE,
    val ipv4Addresses: List<String> = emptyList(),
    val ipv6Addresses: List<String> = emptyList(),
    /** Active DNS servers: the VPN's when connected, or the default network's when disconnected. */
    val dnsServers: List<String> = emptyList(),
    /** Underlying non-VPN network DNS servers when a VPN is connected. */
    val underlyingDnsServers: List<String> = emptyList(),
    /** Android strict Private DNS (DoT) hostname if active on the VPN or underlying network. */
    val privateDnsServerName: String? = null,
    val dnsLeakWarning: DnsLeakWarning? = null
)

/**
 * Observes [ConnectivityManager.NetworkCallback] for active VPN transports
 * ([NetworkCapabilities.TRANSPORT_VPN]) and exposes live state as a [StateFlow].
 */
class VpnNetworkMonitor(
    context: Context,
    private val onVpnLostCallback: ((Long?) -> Unit)? = null
) {
    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _state = MutableStateFlow(VpnConnectionState())
    val state: StateFlow<VpnConnectionState> = _state.asStateFlow()

    private val stateLock = Any()
    private val lostNetworkHandles = LinkedHashSet<Long>()
    private var registered = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            synchronized(stateLock) {
                lostNetworkHandles.remove(network.networkHandle)
            }
            refreshState()
        }

        override fun onCapabilitiesChanged(
            network: Network,
            networkCapabilities: NetworkCapabilities
        ) {
            refreshState()
        }

        override fun onLinkPropertiesChanged(
            network: Network,
            linkProperties: LinkProperties
        ) {
            refreshState()
        }

        override fun onLost(network: Network) {
            synchronized(stateLock) {
                lostNetworkHandles.add(network.networkHandle)
                while (lostNetworkHandles.size > MAX_REMEMBERED_LOST_HANDLES) {
                    val oldest = lostNetworkHandles.first()
                    lostNetworkHandles.remove(oldest)
                }
            }
            refreshState()
        }
    }

    /**
     * Begins observing [NetworkCapabilities.TRANSPORT_VPN] changes. Safe to call multiple times.
     */
    fun start() {
        val cm = connectivityManager ?: return
        refreshState()
        if (registered) return
        // Explicitly remove NET_CAPABILITY_NOT_VPN so Android delivers callbacks for VPN networks.
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        try {
            cm.registerNetworkCallback(request, networkCallback)
            registered = true
        } catch (sec: SecurityException) {
            TellyportLog.failure(sec, "vpnMonitor: Failed to register VPN network callback")
            registered = false
        }
    }

    /**
     * Unregisters the [ConnectivityManager.NetworkCallback].
     */
    fun stop() {
        if (!registered) return
        val cm = connectivityManager ?: return
        try {
            cm.unregisterNetworkCallback(networkCallback)
        } catch (ex: IllegalArgumentException) {
            // Already unregistered by the system or a prior stop() call.
            TellyportLog.event("vpnMonitor: VPN network callback already unregistered: %s", safe(ex.javaClass.simpleName))
        } finally {
            registered = false
        }
    }

    /**
     * Synchronously inspects active networks for [NetworkCapabilities.TRANSPORT_VPN]
     * and inspects [LinkProperties] to infer Tailscale (`100.64.0.0/10` / `100.100.100.100`)
     * vs an unattributed external VPN.
     */
    fun refreshState(): VpnConnectionState {
        val cm = connectivityManager
        val (previous, next) = synchronized(stateLock) {
            val prev = _state.value
            if (cm == null) {
                val disconnected = VpnConnectionState()
                _state.value = disconnected
                return@synchronized prev to disconnected
            }

            @Suppress("DEPRECATION")
            val networks = try {
                cm.allNetworks.toList()
            } catch (sec: SecurityException) {
                TellyportLog.failure(sec, "vpnMonitor: Falling back to activeNetwork after allNetworks SecurityException")
                listOfNotNull(cm.activeNetwork)
            }

            val vpnNetwork = networks.firstOrNull { network ->
                if (network.networkHandle in lostNetworkHandles) return@firstOrNull false
                val caps = cm.getNetworkCapabilities(network)
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }

            val updated = if (vpnNetwork != null) {
                val caps = cm.getNetworkCapabilities(vpnNetwork)
                val linkProps = cm.getLinkProperties(vpnNetwork)
                val underlyingLinkProps = networks.mapNotNull { network ->
                    if (network == vpnNetwork || network.networkHandle in lostNetworkHandles) return@mapNotNull null
                    val netCaps = cm.getNetworkCapabilities(network) ?: return@mapNotNull null
                    if (netCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
                    if (!netCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return@mapNotNull null
                    cm.getLinkProperties(network)
                }
                val underlyingDns = underlyingLinkProps
                    .flatMap { it.dnsServers }
                    .mapNotNull { it.hostAddress }
                    .distinct()
                val ipv4List = linkProps?.linkAddresses
                    ?.mapNotNull { (it.address as? Inet4Address)?.hostAddress }
                    .orEmpty()
                val ipv6List = linkProps?.linkAddresses
                    ?.mapNotNull { (it.address as? Inet6Address)?.hostAddress }
                    .orEmpty()
                val vpnDns = linkProps?.dnsServers
                    ?.mapNotNull { it.hostAddress }
                    ?.distinct()
                    .orEmpty()
                val privateDns = linkProps?.privateDnsServerName?.takeIf { it.isNotBlank() }
                    ?: underlyingLinkProps.firstNotNullOfOrNull { it.privateDnsServerName?.takeIf(String::isNotBlank) }
                VpnConnectionState(
                    isConnected = true,
                    hasInternetCapability = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true,
                    interfaceName = linkProps?.interfaceName,
                    networkHandle = vpnNetwork.networkHandle,
                    inferredBackend = VpnBackendHeuristic.inferFromLinkProperties(linkProps),
                    ipv4Addresses = ipv4List,
                    ipv6Addresses = ipv6List,
                    dnsServers = vpnDns,
                    underlyingDnsServers = underlyingDns,
                    privateDnsServerName = privateDns,
                    dnsLeakWarning = inspectDnsLeak(linkProps, underlyingLinkProps)
                )
            } else {
                val activeLinkProps = cm.activeNetwork
                    ?.takeUnless { it.networkHandle in lostNetworkHandles }
                    ?.let { cm.getLinkProperties(it) }
                val activeDns = activeLinkProps?.dnsServers
                    ?.mapNotNull { it.hostAddress }
                    ?.distinct()
                    .orEmpty()
                val privateDns = activeLinkProps?.privateDnsServerName?.takeIf { it.isNotBlank() }
                VpnConnectionState(
                    isConnected = false,
                    inferredBackend = InferredVpnBackend.NONE,
                    dnsServers = activeDns,
                    privateDnsServerName = privateDns
                )
            }

            _state.value = updated
            prev to updated
        }

        if (!previous.isConnected && next.isConnected) {
            TellyportLog.event("vpnMonitor: VPN connected (%s)", safe(next.inferredBackend.name))
        } else if (previous.isConnected && !next.isConnected) {
            TellyportLog.event("vpnMonitor: VPN disconnected")
            onVpnLostCallback?.invoke(previous.networkHandle)
        }
        return next
    }

    private companion object {
        const val MAX_REMEMBERED_LOST_HANDLES = 16
    }
}
