package tv.tellyport.ui

import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.vpn.MullvadRelayList
import tv.tellyport.vpn.WindscribeRelayList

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
        backend != VpnBackend.UNCONFIGURED && backend != VpnBackend.WG_TUNNEL && backend == current || when (backend) {
            VpnBackend.UNCONFIGURED, VpnBackend.WG_TUNNEL -> false
            VpnBackend.TAILSCALE_EMBEDDED -> builtInTailscaleAvailable
            else -> true
        }
    }
    .sortedBy { if (it in setUp) 0 else 1 }

/** The VPNs ready to use on this TV, for [vpnChoices] to put first. */
fun setUpVpnBackends(state: TellyportUiState): Set<VpnBackend> = buildSet {
    if (state.mullvadSignedIn) add(VpnBackend.MULLVAD)
    if (state.windscribeSignedIn) add(VpnBackend.WINDSCRIBE)
    if (state.embeddedTailscaleStatus.isLoggedIn) add(VpnBackend.TAILSCALE_EMBEDDED)
}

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
 * Each unconfigured profile set to [backend], with what it needs guessed where one fits: a
 * Tailscale exit node in its country, or the Mullvad / Windscribe city nearest its place.
 */
fun withFirstVpn(
    profiles: List<RegionalProfile>,
    backend: VpnBackend,
    exitNodesByCountry: Map<String, String>,
    mullvadRelays: MullvadRelayList? = null,
    windscribeRelays: WindscribeRelayList? = null
): List<RegionalProfile> = profiles.filter { it.vpnBackend == VpnBackend.UNCONFIGURED }.map { profile ->
    when (backend) {
        VpnBackend.TAILSCALE_EMBEDDED -> {
            val iso = profile.regionCode.trim().uppercase().let { if (it == "UK") "GB" else it }
            profile.copy(vpnBackend = backend, tunnelName = exitNodesByCountry[iso] ?: profile.tunnelName)
        }
        VpnBackend.MULLVAD -> profile.copy(
            vpnBackend = backend,
            mullvadLocation = profile.mullvadLocation
                ?: mullvadRelays?.nearestCity(profile.regionCode, profile.latitude, profile.longitude)?.code
        )
        VpnBackend.WINDSCRIBE -> profile.copy(
            vpnBackend = backend,
            windscribeLocation = profile.windscribeLocation
                ?: windscribeRelays?.nearestCity(profile.regionCode, profile.latitude, profile.longitude)?.code
        )
        else -> profile.copy(vpnBackend = backend)
    }
}
