package tv.tellyport.data

import androidx.annotation.WorkerThread
import tv.tellyport.vpn.TailscaleExitNode

/**
 * Profiles made from Built-in Tailscale's exit nodes, so a new tailnet needs no typing: one per
 * place Tailscale knows, filling in a not-yet-set-up profile for the same country first.
 */
object ExitNodeProfiles {

    /** The exit nodes no profile uses yet. */
    fun unused(nodes: List<TailscaleExitNode>, profiles: List<RegionalProfile>): List<TailscaleExitNode> {
        val used = profiles.filter { it.vpnBackend == VpnBackend.TAILSCALE_EMBEDDED }.mapNotNull { it.tunnelName }
        return nodes.filter { node -> used.none(node::matchesIdentifier) }
    }

    /** The city a node is in, from the built-in list: its own city, else its country's biggest. */
    @WorkerThread
    fun cityFor(node: TailscaleExitNode, cities: List<WorldCity> = WorldCityCatalog.cities): WorldCity? {
        val country = node.countryCode?.trim()?.uppercase()?.ifEmpty { null } ?: return null
        val inCountry = cities.filter { it.countryCode == country }
        val named = node.city?.trim()?.ifEmpty { null }
        return inCountry.firstOrNull { named != null && (it.name.equals(named, true) || it.asciiName.equals(named, true)) }
            ?: inCountry.maxByOrNull { it.population }
    }

    /**
     * The profiles to save for [nodes]: each unused node whose place Tailscale knows, one per
     * city (the online node first), either filling in a profile for that country that has no VPN
     * yet, keeping its name and apps, or as a new profile named after the city ("Sydney 2" if a
     * profile has that name). Nodes with no location are left out: Tellyport can't tell their
     * country. Reads the city catalog, so call it off the main thread.
     */
    @WorkerThread
    fun profilesFor(
        nodes: List<TailscaleExitNode>,
        profiles: List<RegionalProfile>,
        cities: List<WorldCity> = WorldCityCatalog.cities
    ): List<RegionalProfile> {
        val waiting = profiles.filter { it.vpnBackend == VpnBackend.UNCONFIGURED }.toMutableList()
        val named = profiles.toMutableList()
        val unused = unused(nodes, profiles)
        // Cities a profile already reaches through one of its nodes get no second profile.
        val covered = (nodes - unused.toSet()).mapNotNull { cityFor(it, cities)?.id }.toSet()
        return unused
            .filter { it.hasLocation }
            .sortedByDescending { it.online }
            .mapNotNull { node -> cityFor(node, cities)?.let { node to it } }
            .filter { (_, city) -> city.id !in covered }
            .distinctBy { (_, city) -> city.id }
            .map { (node, city) ->
                val unset = waiting.firstOrNull { it.regionCode.equals(city.regionCode, ignoreCase = true) }
                if (unset != null) {
                    waiting.remove(unset)
                    unset.copy(vpnBackend = VpnBackend.TAILSCALE_EMBEDDED, tunnelName = node.hostName)
                } else {
                    RegionalProfile(
                        name = freeProfileName(city.name, named),
                        regionCode = city.regionCode,
                        latitude = city.latitude,
                        longitude = city.longitude,
                        altitude = city.altitudeMeters,
                        vpnBackend = VpnBackend.TAILSCALE_EMBEDDED,
                        tunnelName = node.hostName
                    ).also { named += it }
                }
            }
    }
}
