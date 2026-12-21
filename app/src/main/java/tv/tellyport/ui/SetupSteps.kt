package tv.tellyport.ui

import tv.tellyport.data.VpnBackend

/** One thing the TV's owner does once so Tellyport can switch regions by itself. */
enum class SetupStep(val optional: Boolean = false) {
    MOCK_LOCATION,
    LOCATION,
    NOTIFICATIONS,
    AUTO_SWITCH,
    VPN,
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
        add(SetupStepStatus(SetupStep.AUTO_SWITCH, permissions.isAccessibilityEnabled))
        add(SetupStepStatus(SetupStep.VPN, hasUsableVpnProfile(state)))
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
 * the remote-control key, and a Built-in Tailscale profile needs a signed-in engine and an exit
 * node (activation refuses one without).
 */
private fun hasUsableVpnProfile(state: TellyportUiState): Boolean = state.profiles.any { profile ->
    when (profile.vpnBackend) {
        VpnBackend.UNCONFIGURED -> false
        VpnBackend.WG_TUNNEL -> state.wgRemoteControlKey.isNotBlank()
        VpnBackend.TAILSCALE_EMBEDDED ->
            state.embeddedTailscaleStatus.isLoggedIn && !profile.tunnelName.isNullOrBlank()
        VpnBackend.TAILSCALE, VpnBackend.SOCKS_WRAPPER, VpnBackend.NONE -> true
    }
}
