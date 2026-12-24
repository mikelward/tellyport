package tv.tellyport.ui

import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.vpn.MullvadRelayList

/**
 * The VPNs the editor offers, ones already set up first. "No VPN yet" is where a profile starts,
 * not a choice; Built-in Tailscale shows only in builds that have it. Whatever the profile uses
 * now always stays, so opening the editor never changes it.
 */
fun vpnChoices(
    current: VpnBackend,
    builtInTailscaleAvailable: Boolean,
    setUp: Set<VpnBackend>
): List<VpnBackend> = VpnBackend.entries
    .filter { backend ->
        backend != VpnBackend.UNCONFIGURED && backend == current || when (backend) {
            VpnBackend.UNCONFIGURED -> false
            VpnBackend.TAILSCALE_EMBEDDED -> builtInTailscaleAvailable
            else -> true
        }
    }
    .sortedBy { if (it in setUp) 0 else 1 }

/** The VPNs ready to use on this TV, for [vpnChoices] to put first. */
fun setUpVpnBackends(state: TellyportUiState): Set<VpnBackend> = buildSet {
    if (state.mullvadSignedIn) add(VpnBackend.MULLVAD)
    if (state.wgRemoteControlKey.isNotBlank()) add(VpnBackend.WG_TUNNEL)
    if (state.embeddedTailscaleStatus.isLoggedIn) add(VpnBackend.TAILSCALE_EMBEDDED)
}

/**
 * WG Tunnel names Tellyport has seen, to pick instead of typing (WG Tunnel matches them
 * exactly): the names other profiles use.
 */
fun knownTunnelNames(
    profiles: List<RegionalProfile>,
    editingProfileId: String?
): List<String> = profiles.filter { it.id != editingProfileId && it.vpnBackend == VpnBackend.WG_TUNNEL }
    .mapNotNull { it.tunnelName }
    .map { it.trim() }
    .filter { it.isNotEmpty() }
    .distinct()
    .sorted()

/** True while every profile still waits for a VPN: the main screen then asks for one, once. */
fun needsFirstVpnChoice(profiles: List<RegionalProfile>): Boolean =
    profiles.isNotEmpty() && profiles.all { it.vpnBackend == VpnBackend.UNCONFIGURED }

/**
 * The VPNs the first-run choice offers: one that every profile can share. The Tailscale app is
 * left out, since only one profile may use it; Wi-Fi, since a network is in one country; and
 * WireGuard, since each profile needs its own configs.
 */
fun firstVpnChoices(builtInTailscaleAvailable: Boolean, setUp: Set<VpnBackend>): List<VpnBackend> =
    vpnChoices(VpnBackend.UNCONFIGURED, builtInTailscaleAvailable, setUp)
        .filter { it != VpnBackend.TAILSCALE && it != VpnBackend.WIFI && it != VpnBackend.WIREGUARD }

/**
 * The tunnel name that serves [regionCode], from names that say their country the way Mullvad's
 * do (`gb-lon-wg-001`, `us-nyc-wg-301`); null when none or several countries' names fit unclearly.
 */
fun guessTunnelName(regionCode: String, names: List<String>): String? {
    val iso = regionCode.trim().lowercase().let { if (it == "uk") "gb" else it }
    if (iso.length != 2) return null
    return names.sorted().firstOrNull { name ->
        name.lowercase().split('-', '_', '.', ' ').any { it == iso || (iso == "gb" && it == "uk") }
    }
}

/**
 * Each unconfigured profile set to [backend], with what it needs guessed where one fits: a WG
 * Tunnel tunnel or Tailscale exit node in its country, or the Mullvad city nearest its place.
 */
fun withFirstVpn(
    profiles: List<RegionalProfile>,
    backend: VpnBackend,
    tunnelNames: List<String>,
    exitNodesByCountry: Map<String, String>,
    mullvadRelays: MullvadRelayList? = null
): List<RegionalProfile> = profiles.filter { it.vpnBackend == VpnBackend.UNCONFIGURED }.map { profile ->
    if (backend == VpnBackend.MULLVAD) {
        return@map profile.copy(
            vpnBackend = backend,
            mullvadLocation = profile.mullvadLocation
                ?: mullvadRelays?.nearestCity(profile.regionCode, profile.latitude, profile.longitude)?.code
        )
    }
    val guess = when (backend) {
        VpnBackend.WG_TUNNEL -> guessTunnelName(profile.regionCode, tunnelNames)
        VpnBackend.TAILSCALE_EMBEDDED -> {
            val iso = profile.regionCode.trim().uppercase().let { if (it == "UK") "GB" else it }
            exitNodesByCountry[iso]
        }
        else -> null
    }
    profile.copy(vpnBackend = backend, tunnelName = guess ?: profile.tunnelName)
}
