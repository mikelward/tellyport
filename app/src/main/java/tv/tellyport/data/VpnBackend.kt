package tv.tellyport.data

import kotlinx.serialization.Serializable

/**
 * Supported VPN automation backends for a [RegionalProfile].
 *
 * Profiles default to [UNCONFIGURED]. External [TAILSCALE] is limited to at most one profile
 * app-wide (the external Tailscale app has no exit-node intent extra), while [TAILSCALE_EMBEDDED]
 * supports unlimited profiles each targeting its own Tailscale exit node.
 */
@Serializable
enum class VpnBackend(val displayName: String) {
    UNCONFIGURED("No VPN yet"),
    /** A Mullvad city, run by Tellyport's own WireGuard: it picks a working server there. */
    MULLVAD("Mullvad"),
    /** A NordVPN city, run by Tellyport's own WireGuard: it picks a working server there. */
    NORDVPN("NordVPN"),
    TAILSCALE("Tailscale app"),
    TAILSCALE_EMBEDDED("Built-in Tailscale"),
    /** WireGuard configs imported into the profile, run by Tellyport's own WireGuard. */
    WIREGUARD("WireGuard"),
    /** Only in stores and backups from before WG Tunnel was dropped: read as [UNCONFIGURED]. */
    WG_TUNNEL("WG Tunnel"),
    SOCKS_WRAPPER("SOCKS wrapper"),
    /** No VPN: a Wi-Fi network that is already in the country. The profile's tunnel name is its name. */
    WIFI("Wi-Fi network"),
    NONE("No VPN");

    /** True when Tellyport brings up its own WireGuard tunnel for this backend. */
    val usesBuiltInWireGuard: Boolean
        get() = this == MULLVAD || this == NORDVPN || this == WIREGUARD
}
