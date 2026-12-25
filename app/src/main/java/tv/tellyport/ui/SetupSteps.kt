package tv.tellyport.ui

import tv.tellyport.data.VpnBackend

/** One thing the TV's owner does once so Tellyport can switch regions by itself. */
enum class SetupStep(val optional: Boolean = false) {
    MOCK_LOCATION,
    LOCATION,
    NOTIFICATIONS,
    ALLOW_VPN,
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
 * The setup steps that apply to this TV, in the order to do them. Allow VPN appears during
 * onboarding (before any profile has a VPN) and whenever a profile uses one of Tellyport's
 * built-in VPNs; profiles that only use Wi-Fi, an external VPN app, or no VPN don't need
 * Android's VPN consent for Tellyport. Restarting Shizuku after a reboot only appears once
 * Shizuku is installed, since without Shizuku it does nothing.
 */
fun setupSteps(state: TellyportUiState): List<SetupStepStatus> {
    val permissions = state.permissionStatus
    return buildList {
        add(SetupStepStatus(SetupStep.MOCK_LOCATION, permissions.isMockLocationAppSelected))
        add(SetupStepStatus(SetupStep.LOCATION, permissions.hasFineLocationPermission))
        add(SetupStepStatus(SetupStep.NOTIFICATIONS, permissions.hasNotificationPermission))
        if (needsBuiltInVpnPermission(state)) {
            add(SetupStepStatus(SetupStep.ALLOW_VPN, hasBuiltInVpnPermission(state)))
        }
        add(SetupStepStatus(SetupStep.VPN, hasConfiguredVpnProfile(state)))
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

private fun VpnBackend.usesBuiltInVpn(): Boolean = when (this) {
    VpnBackend.MULLVAD, VpnBackend.WINDSCRIBE, VpnBackend.WIREGUARD, VpnBackend.TAILSCALE_EMBEDDED -> true
    VpnBackend.UNCONFIGURED, VpnBackend.WG_TUNNEL, VpnBackend.TAILSCALE, VpnBackend.SOCKS_WRAPPER,
    VpnBackend.WIFI, VpnBackend.NONE -> false
}

/**
 * True when Tellyport holds Android's VPN permission across both the WireGuard check and, when
 * bundled, the Built-in Tailscale engine (which clears its flag immediately if revoked in-process).
 */
internal fun hasBuiltInVpnPermission(state: TellyportUiState): Boolean =
    state.builtInVpnAllowed &&
        (!state.embeddedTailscaleStatus.engineAvailable || state.embeddedTailscaleStatus.vpnPermissionGranted)

/**
 * True during onboarding (no profile has a VPN yet) or whenever a profile uses Tellyport's own
 * VPN service (Mullvad, Windscribe, Built-in Tailscale, or WireGuard).
 */
private fun needsBuiltInVpnPermission(state: TellyportUiState): Boolean {
    val hasConfiguredBackend = state.profiles.any {
        it.vpnBackend != VpnBackend.UNCONFIGURED && it.vpnBackend != VpnBackend.WG_TUNNEL
    }
    return !hasConfiguredBackend || state.profiles.any { it.vpnBackend.usesBuiltInVpn() }
}

/**
 * True when at least one profile has a VPN configured: a Mullvad or Windscribe profile needs a
 * sign-in and a city, a WireGuard one a server, and a Built-in Tailscale profile needs a
 * signed-in engine and an exit node (activation refuses one without). Android's VPN permission
 * is tracked separately by [SetupStep.ALLOW_VPN].
 */
private fun hasConfiguredVpnProfile(state: TellyportUiState): Boolean = state.profiles.any { profile ->
    when (profile.vpnBackend) {
        VpnBackend.UNCONFIGURED -> false
        VpnBackend.WG_TUNNEL -> false
        VpnBackend.TAILSCALE_EMBEDDED ->
            state.embeddedTailscaleStatus.isLoggedIn && !profile.tunnelName.isNullOrBlank()
        VpnBackend.WIFI -> !profile.tunnelName.isNullOrBlank()
        VpnBackend.MULLVAD -> state.mullvadSignedIn && profile.mullvadLocation != null
        VpnBackend.WINDSCRIBE -> state.windscribeSignedIn && profile.windscribeLocation != null
        VpnBackend.WIREGUARD -> profile.servers.isNotEmpty()
        VpnBackend.TAILSCALE, VpnBackend.SOCKS_WRAPPER, VpnBackend.NONE -> true
    }
}

/**
 * The unfinished step whose button Setup should focus first, so the remote starts where the
 * owner has work to do. The adb-only step has no button on the TV, so it's skipped; null when no
 * step with one is left.
 */
fun firstStepToFocus(state: TellyportUiState): SetupStep? =
    setupSteps(state).firstOrNull { (step, done) ->
        !done && when (step) {
            SetupStep.MOCK_LOCATION, SetupStep.LOCATION, SetupStep.NOTIFICATIONS,
            SetupStep.ALLOW_VPN, SetupStep.VPN, SetupStep.AUTO_SWITCH -> true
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
            SetupStep.LOCATION, SetupStep.NOTIFICATIONS, SetupStep.ALLOW_VPN, SetupStep.VPN, SetupStep.SHIZUKU -> null
        }
    }
}
