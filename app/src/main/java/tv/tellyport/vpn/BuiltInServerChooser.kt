package tv.tellyport.vpn

import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend

/**
 * Picks the servers a WireGuard profile tries, best first: its own list, with the server that
 * worked last first, so a TV keeps to one that's good for it.
 */
class BuiltInServerChooser(
    private val lastServer: suspend (profileId: String) -> String?
) {
    suspend fun serversFor(profile: RegionalProfile): BuiltInServers {
        if (profile.vpnBackend != VpnBackend.WIREGUARD) return BuiltInServers(emptyList())
        val last = lastServer(profile.id)
        val first = profile.servers.filter { it.name == last }
        return BuiltInServers(first + (profile.servers - first.toSet()))
    }
}
