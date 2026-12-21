package tv.tellyport.vpn

import tv.tellyport.data.ActiveVpnSession
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.location.MockLocationStatus
import kotlin.math.abs

// Pure checks used by ProfileActivationCoordinator: whether a live VPN or a running mock
// location already matches a profile.

internal fun revalidateConnectedVpn(
    connectedState: VpnConnectionState?,
    finalVpnState: VpnConnectionState,
    profile: RegionalProfile
): Boolean {
    if (connectedState == null || !finalVpnState.isConnected) return false
    if (!isLiveVpnCompatibleWithProfile(finalVpnState, profile)) return false
    val expectedHandle = connectedState.networkHandle
    val finalHandle = finalVpnState.networkHandle
    if (expectedHandle != null && finalHandle != null && finalHandle != expectedHandle) {
        return false
    }
    return true
}

internal fun isLiveVpnCompatibleWithProfile(
    liveVpn: VpnConnectionState,
    profile: RegionalProfile
): Boolean {
    if (!liveVpn.isConnected) return false
    if (liveVpn.inferredBackend == InferredVpnBackend.TAILSCALE &&
        profile.vpnBackend != VpnBackend.TAILSCALE &&
        profile.vpnBackend != VpnBackend.TAILSCALE_EMBEDDED
    ) {
        return false
    }
    if (profile.vpnBackend == VpnBackend.TAILSCALE &&
        liveVpn.inferredBackend == InferredVpnBackend.UNKNOWN_EXTERNAL &&
        liveVpn.ipv4Addresses.isNotEmpty()
    ) {
        return false
    }
    return true
}

internal fun isVpnAlreadySatisfied(
    liveVpn: VpnConnectionState,
    persisted: ActiveVpnSession?,
    targetProfile: RegionalProfile
): Boolean {
    if (!liveVpn.isConnected) return false

    // 1. Persisted DataStore session matches this exact profile, backend, and tunnel,
    //    AND is still verified against the live VPN's inferred backend & networkHandle.
    if (persisted != null &&
        ProfileActivationCoordinator.isPersistedSessionValidForLiveVpn(liveVpn, persisted) &&
        persisted.profileId == targetProfile.id &&
        persisted.vpnBackend == targetProfile.vpnBackend &&
        persisted.tunnelName == normalizedTunnel(targetProfile)
    ) {
        return true
    }

    // 2. Cold-start / external Tailscale recovery: LinkProperties confirms 100.64.0.0/10
    //    (or 100.100.100.100 MagicDNS) is active and the target profile uses TAILSCALE.
    if (targetProfile.vpnBackend == VpnBackend.TAILSCALE &&
        liveVpn.inferredBackend == InferredVpnBackend.TAILSCALE
    ) {
        return true
    }

    return false
}

internal fun isMockLocationAlreadyRunningFor(
    status: MockLocationStatus,
    profile: RegionalProfile
): Boolean {
    if (!status.isActive || status.activeProfileId != profile.id || status.injectionCount <= 0L) {
        return false
    }
    val latMatch = status.configuredLatitude?.let { abs(it - profile.latitude) < 1e-5 } == true
    val lonMatch = status.configuredLongitude?.let { abs(it - profile.longitude) < 1e-5 } == true
    val altMatch = status.configuredAltitude?.let { abs(it - profile.altitude) < 1e-3 } == true
    val accMatch = status.configuredAccuracyMeters?.let { abs(it - profile.accuracyMeters) < 1e-3f } == true
    return latMatch && lonMatch && altMatch && accMatch
}

internal fun isMockFixReady(
    status: MockLocationStatus,
    profileId: String,
    sessionId: Long
): Boolean {
    return status.isActive &&
        status.activeProfileId == profileId &&
        status.sessionId == sessionId &&
        status.injectionCount > 0L
}

internal fun isMockStartupFailed(
    status: MockLocationStatus,
    sessionId: Long
): Boolean {
    return !status.isActive &&
        status.failedSessionId == sessionId &&
        (status.mockPermissionDenied || !status.errorMessage.isNullOrBlank())
}

internal fun normalizedTunnel(profile: RegionalProfile): String? {
    return profile.tunnelName?.trim()?.ifEmpty { null }
}
