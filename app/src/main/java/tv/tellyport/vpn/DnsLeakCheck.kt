package tv.tellyport.vpn

import android.net.LinkProperties
import java.net.Inet6Address
import java.net.InetAddress

/**
 * On-device DNS-leak risk inferred from Android's [LinkProperties] without any outbound requests.
 */
enum class DnsLeakWarning(val userMessage: String) {
    /** The VPN tunnel has addresses but no DNS servers, so Android falls back to the home network's DNS. */
    NO_VPN_DNS("Possible DNS leak: the VPN has no DNS server set."),

    /** The VPN lists a private/LAN DNS server that is also on the underlying home network. */
    SHARED_UNDERLYING_DNS("Possible DNS leak: the VPN is using your home network's DNS."),

    /** Android strict Private DNS (DoT hostname) is active and may resolve outside the VPN's DNS. */
    PRIVATE_DNS_ACTIVE("Possible DNS leak: Android Private DNS is on and may bypass the VPN's DNS.")
}

/**
 * Inspects [vpnLinkProperties] against [underlyingLinkProperties] for local DNS-leak risks.
 * Returns `null` when no local leak risk is detected or when [vpnLinkProperties] is unavailable.
 */
internal fun inspectDnsLeak(
    vpnLinkProperties: LinkProperties?,
    underlyingLinkProperties: Collection<LinkProperties>
): DnsLeakWarning? {
    val vpn = vpnLinkProperties ?: return null
    val strictPrivateDns = vpn.privateDnsServerName?.takeIf { it.isNotBlank() }
        ?: underlyingLinkProperties.firstNotNullOfOrNull { it.privateDnsServerName?.takeIf(String::isNotBlank) }
    val underlyingDns = underlyingLinkProperties.flatMap { it.dnsServers }
    val vpnRoutes = vpn.routes
    return inspectDnsLeak(
        vpnDnsServers = vpn.dnsServers,
        vpnHasAddresses = vpn.linkAddresses.isNotEmpty(),
        underlyingDnsServers = underlyingDns,
        privateDnsServerName = strictPrivateDns,
        isRoutedByVpn = { dns -> vpnRoutes.any { route -> route.matches(dns) } }
    )
}

/**
 * Pure DNS-leak check over parsed DNS server lists and Android strict Private DNS hostname.
 *
 * Public anycast resolvers (e.g. `1.1.1.1`, `8.8.8.8`) are not flagged even if also listed on
 * the underlying network, because inside a full-tunnel VPN they route through the VPN's PoP.
 * A private DNS address (e.g. `192.168.1.1`) that is covered by a VPN route is likewise not
 * flagged, because it reaches the remote/friend router inside the tunnel rather than the home LAN.
 * Opportunistic Private DNS (`privateDnsServerName == null`) is not flagged.
 */
internal fun inspectDnsLeak(
    vpnDnsServers: Collection<InetAddress>,
    vpnHasAddresses: Boolean,
    underlyingDnsServers: Collection<InetAddress>,
    privateDnsServerName: String?,
    isRoutedByVpn: (InetAddress) -> Boolean = { false }
): DnsLeakWarning? {
    if (vpnHasAddresses && vpnDnsServers.isEmpty()) {
        return DnsLeakWarning.NO_VPN_DNS
    }
    val underlyingSet = underlyingDnsServers.toSet()
    if (vpnDnsServers.any { dns -> dns in underlyingSet && isPrivateOrLocalDns(dns) && !isRoutedByVpn(dns) }) {
        return DnsLeakWarning.SHARED_UNDERLYING_DNS
    }
    if (!privateDnsServerName.isNullOrBlank()) {
        return DnsLeakWarning.PRIVATE_DNS_ACTIVE
    }
    return null
}

private fun isPrivateOrLocalDns(address: InetAddress): Boolean {
    if (address.isSiteLocalAddress || address.isLinkLocalAddress) return true
    if (address is Inet6Address) {
        val firstByte = address.address.firstOrNull()?.toInt()?.and(0xFF) ?: return false
        // RFC 4193 Unique Local IPv6 (fc00::/7)
        if ((firstByte and 0xFE) == 0xFC) return true
    }
    return false
}
