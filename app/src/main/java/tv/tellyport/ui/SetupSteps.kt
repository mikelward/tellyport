package tv.tellyport.ui

import tv.tellyport.accessibility.AccessibilityServiceState
import tv.tellyport.data.SyncStatus
import tv.tellyport.data.VpnBackend

/** One thing the TV's owner does once so Tellyport can switch regions by itself. */
enum class SetupStep(val optional: Boolean = false) {
    CLOUD_SYNC,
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
 * The setup steps that apply to this TV, in the order to do them. When cloud sync is available
 * on a fresh device (no profile or VPN provider set up yet), Sign in to sync comes first and
 * VPN setup steps wait until the user signs in and syncs or chooses to set up without syncing.
 * Allow VPN appears before VPN setup whenever a profile uses one of Tellyport's built-in VPNs
 * (or during fresh local setup); profiles that only use Wi-Fi, an external VPN app, or no VPN
 * don't need Android's VPN consent for Tellyport. Restarting Shizuku after a reboot only appears
 * once Shizuku is installed, since without Shizuku it does nothing.
 */
fun setupSteps(state: TellyportUiState): List<SetupStepStatus> {
    val permissions = state.permissionStatus
    val waitingForSync = isWaitingForCloudSyncDecision(state)
    val cloudSyncDone = state.cloudSyncAvailable &&
        state.cloudSyncUser != null &&
        !waitingForSync &&
        (state.cloudSyncStatus != SyncStatus.Failed || hasLocalVpnSetup(state))
    return buildList {
        if (waitingForSync || cloudSyncDone) {
            add(SetupStepStatus(SetupStep.CLOUD_SYNC, done = cloudSyncDone))
        }
        add(SetupStepStatus(SetupStep.MOCK_LOCATION, permissions.isMockLocationAppSelected))
        add(SetupStepStatus(SetupStep.LOCATION, permissions.hasFineLocationPermission))
        add(SetupStepStatus(SetupStep.NOTIFICATIONS, permissions.hasNotificationPermission))
        if (!waitingForSync) {
            if (needsBuiltInVpnPermission(state)) {
                add(SetupStepStatus(SetupStep.ALLOW_VPN, hasBuiltInVpnPermission(state)))
            }
            add(SetupStepStatus(SetupStep.VPN, hasConfiguredVpnProfile(state)))
        }
        if (AccessibilityServiceState.isSupported) {
            add(SetupStepStatus(SetupStep.AUTO_SWITCH, permissions.isAccessibilityEnabled))
        }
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

internal fun hasAnyConfiguredVpnBackend(state: TellyportUiState): Boolean =
    state.profiles.any {
        it.vpnBackend != VpnBackend.UNCONFIGURED && it.vpnBackend != VpnBackend.WG_TUNNEL
    }

private fun hasLocalVpnSetup(state: TellyportUiState): Boolean =
    hasAnyConfiguredVpnBackend(state) ||
        state.mullvadSignedIn ||
        state.nordVpnSignedIn ||
        state.embeddedTailscaleStatus.isLoggedIn

/**
 * True on a fresh device (no profile or VPN provider configured yet) when Google sync is
 * available, the user hasn't signed in yet, and hasn't chosen to set up without syncing.
 */
internal fun shouldOfferSyncBeforeVpnSetup(state: TellyportUiState): Boolean =
    state.cloudSyncAvailable &&
        state.cloudSyncUser == null &&
        !state.cloudSyncSetupDismissed &&
        !hasLocalVpnSetup(state)

/**
 * True right after signing in on a fresh device while the first sync is still in flight, so
 * VPN prompts wait for synced profiles to arrive.
 */
internal fun isInitialCloudSyncPending(state: TellyportUiState): Boolean =
    state.cloudSyncAvailable &&
        state.cloudSyncUser != null &&
        !state.cloudSyncSetupDismissed &&
        state.cloudSyncStatus == SyncStatus.Syncing &&
        !hasLocalVpnSetup(state)

/**
 * True right after signing in on a fresh device if the first sync failed before any profiles
 * arrived, so the user can retry sync or skip before setting up VPNs locally.
 */
internal fun isInitialCloudSyncFailed(state: TellyportUiState): Boolean =
    state.cloudSyncAvailable &&
        state.cloudSyncUser != null &&
        !state.cloudSyncSetupDismissed &&
        state.cloudSyncStatus == SyncStatus.Failed &&
        !hasLocalVpnSetup(state)

/**
 * True while Tellyport is asking to sign in and sync (or waiting for that initial sync) before
 * deciding whether to show VPN setup steps and prompts.
 */
internal fun isWaitingForCloudSyncDecision(state: TellyportUiState): Boolean =
    shouldOfferSyncBeforeVpnSetup(state) ||
        isInitialCloudSyncPending(state) ||
        isInitialCloudSyncFailed(state)

/**
 * True when the user is signed in to Google sync, hasn't enabled VPN sign-in sync yet, and has
 * synced WireGuard, Mullvad, or NordVPN profiles that still need configs or a sign-in on this device.
 */
internal fun canOfferVpnSecretsSyncInSetup(state: TellyportUiState): Boolean =
    state.cloudSyncAvailable &&
        state.cloudSyncUser != null &&
        !state.syncVpnSecrets &&
        state.profiles.any { profile ->
            (profile.vpnBackend == VpnBackend.WIREGUARD && profile.servers.isEmpty()) ||
                (profile.vpnBackend == VpnBackend.MULLVAD && !state.mullvadSignedIn) ||
                (profile.vpnBackend == VpnBackend.NORDVPN && !state.nordVpnSignedIn)
        }

private fun VpnBackend.usesBuiltInVpn(): Boolean = when (this) {
    VpnBackend.MULLVAD, VpnBackend.NORDVPN, VpnBackend.WIREGUARD, VpnBackend.TAILSCALE_EMBEDDED -> true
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
 * VPN service (Mullvad, NordVPN, Built-in Tailscale, or WireGuard).
 */
private fun needsBuiltInVpnPermission(state: TellyportUiState): Boolean =
    !hasAnyConfiguredVpnBackend(state) || state.profiles.any { it.vpnBackend.usesBuiltInVpn() }

/**
 * True when at least one profile has a VPN configured: a Mullvad or NordVPN profile needs a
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
        VpnBackend.NORDVPN -> state.nordVpnSignedIn && profile.nordVpnLocation != null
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
            SetupStep.CLOUD_SYNC -> !isInitialCloudSyncPending(state)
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
            SetupStep.CLOUD_SYNC, SetupStep.LOCATION, SetupStep.NOTIFICATIONS,
            SetupStep.ALLOW_VPN, SetupStep.VPN, SetupStep.SHIZUKU -> null
        }
    }
}
