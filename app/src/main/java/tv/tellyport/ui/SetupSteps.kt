package tv.tellyport.ui

import tv.tellyport.data.VpnBackend

/** One thing the TV's owner does once so Tellyport can switch regions by itself. */
enum class SetupStep(val optional: Boolean = false) {
    MOCK_LOCATION,
    LOCATION,
    NOTIFICATIONS,
    VPN,
    // Without it, apps are opened from Tellyport, which switches first.
    AUTO_SWITCH(optional = true),
    SHIZUKU(optional = true),
    SHIZUKU_AFTER_REBOOT(optional = true)
}

data class SetupStepStatus(val step: SetupStep, val done: Boolean)

/** How far through the required steps setup is. */
data class SetupProgress(val done: Int, val total: Int) {
    val isComplete: Boolean get() = done == total
}

/**
 * The setup steps that apply to this TV, in the order to do them. Restarting Shizuku after a
 * reboot only appears once Shizuku is installed, since without Shizuku it does nothing.
 */
fun setupSteps(state: TellyportUiState): List<SetupStepStatus> {
    val permissions = state.permissionStatus
    return buildList {
        add(SetupStepStatus(SetupStep.MOCK_LOCATION, permissions.isMockLocationAppSelected))
        add(SetupStepStatus(SetupStep.LOCATION, permissions.hasFineLocationPermission))
        add(SetupStepStatus(SetupStep.NOTIFICATIONS, permissions.hasNotificationPermission))
        add(SetupStepStatus(SetupStep.VPN, hasUsableVpnProfile(state)))
        add(SetupStepStatus(SetupStep.AUTO_SWITCH, permissions.isAccessibilityEnabled))
        add(SetupStepStatus(SetupStep.SHIZUKU, state.shizukuStatus.isReady))
        if (state.shizukuStatus.isInstalled) {
            add(SetupStepStatus(SetupStep.SHIZUKU_AFTER_REBOOT, permissions.hasWriteSecureSettingsPermission))
        }
    }
}

fun setupProgress(state: TellyportUiState): SetupProgress {
    val required = setupSteps(state).filterNot { it.step.optional }
    return SetupProgress(done = required.count { it.done }, total = required.size)
}

/**
 * True when at least one profile has a VPN that can actually connect: a WG Tunnel profile needs
 * the remote-control key, a Mullvad one a sign-in and a city, a WireGuard one a server (both
 * also Android's VPN permission), and a Built-in
 * Tailscale profile needs a signed-in engine and an exit node (activation refuses one without).
 */
private fun hasUsableVpnProfile(state: TellyportUiState): Boolean = state.profiles.any { profile ->
    when (profile.vpnBackend) {
        VpnBackend.UNCONFIGURED -> false
        VpnBackend.WG_TUNNEL -> state.wgRemoteControlKey.isNotBlank()
        VpnBackend.TAILSCALE_EMBEDDED ->
            state.embeddedTailscaleStatus.isLoggedIn && !profile.tunnelName.isNullOrBlank()
        VpnBackend.WIFI -> !profile.tunnelName.isNullOrBlank()
        VpnBackend.MULLVAD -> state.mullvadSignedIn && state.builtInVpnAllowed && profile.mullvadLocation != null
        VpnBackend.WIREGUARD -> state.builtInVpnAllowed && profile.servers.isNotEmpty()
        VpnBackend.TAILSCALE, VpnBackend.SOCKS_WRAPPER, VpnBackend.NONE -> true
    }
}

/** What the WG Tunnel card on the Setup screen offers. */
enum class WgTunnelCard {
    /** WG Tunnel isn't on the TV and nothing uses it yet: offer to install it. */
    INSTALL,

    /** WG Tunnel is installed or in use: ask for its remote-control key. */
    KEY
}

/**
 * Offers to install WG Tunnel when it isn't on the TV and no profile or saved key uses it, and
 * asks for its key otherwise. While it's still unknown whether WG Tunnel is installed, the key
 * field stays, so the card doesn't flip as the check finishes.
 */
fun wgTunnelCard(state: TellyportUiState): WgTunnelCard {
    val usesWgTunnel = state.profiles.any { it.vpnBackend == VpnBackend.WG_TUNNEL } ||
        state.wgRemoteControlKey.isNotBlank()
    return if (state.wgTunnelInstalled == false && !usesWgTunnel) WgTunnelCard.INSTALL else WgTunnelCard.KEY
}

/**
 * The unfinished step whose button Setup should focus first, so the remote starts where the
 * owner has work to do. The adb-only step has no button on the TV, so it's skipped; null when no
 * step with one is left.
 */
fun firstStepToFocus(state: TellyportUiState): SetupStep? =
    setupSteps(state).firstOrNull { (step, done) ->
        !done && when (step) {
            SetupStep.MOCK_LOCATION, SetupStep.LOCATION, SetupStep.NOTIFICATIONS, SetupStep.AUTO_SWITCH,
            SetupStep.VPN -> true
            SetupStep.SHIZUKU -> state.shizukuStatus.isInstalled
            SetupStep.SHIZUKU_AFTER_REBOOT -> false
        }
    }?.step

/**
 * The adb commands for unfinished steps, for the phone page to show: a TV's clipboard can't
 * reach the computer that runs them.
 */
fun pendingAdbCommands(state: TellyportUiState): List<String> {
    val permissions = state.permissionStatus
    return setupSteps(state).filterNot { it.done }.mapNotNull { (step, _) ->
        when (step) {
            SetupStep.MOCK_LOCATION -> permissions.adbCommand
            SetupStep.AUTO_SWITCH -> permissions.adbAccessibilityCommand
            SetupStep.SHIZUKU_AFTER_REBOOT -> permissions.adbWriteSecureSettingsCommand
            SetupStep.LOCATION, SetupStep.NOTIFICATIONS, SetupStep.VPN, SetupStep.SHIZUKU -> null
        }
    }
}

private val WG_TUNNEL_KEY = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

/** WG Tunnel's remote key is a random UUID; anything else on the clipboard is left alone. */
fun looksLikeWgTunnelKey(text: String): Boolean = WG_TUNNEL_KEY.matches(text.trim())
