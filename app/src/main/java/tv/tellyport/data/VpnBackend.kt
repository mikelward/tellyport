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
    UNCONFIGURED("Unconfigured"),
    TAILSCALE("Tailscale"),
    TAILSCALE_EMBEDDED("Tailscale (Built-in)"),
    WG_TUNNEL("WG Tunnel"),
    SOCKS_WRAPPER("SOCKS Wrapper"),
    NONE("No VPN")
}
