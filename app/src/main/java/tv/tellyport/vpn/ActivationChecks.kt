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
    profile: RegionalProfile,
    builtInRunning: Boolean = false
): Boolean {
    if (connectedState == null || !finalVpnState.isConnected) return false
    if (!isLiveVpnCompatibleWithProfile(finalVpnState, profile, builtInRunning)) return false
    val expectedHandle = connectedState.networkHandle
    val finalHandle = finalVpnState.networkHandle
    if (expectedHandle != null && finalHandle != null && finalHandle != expectedHandle) {
        return false
    }
    return true
}

internal fun isLiveVpnCompatibleWithProfile(
    liveVpn: VpnConnectionState,
    profile: RegionalProfile,
    builtInRunning: Boolean = false
): Boolean {
    if (!liveVpn.isConnected) return false
    if (liveVpn.inferredBackend == InferredVpnBackend.TAILSCALE &&
        profile.vpnBackend != VpnBackend.TAILSCALE &&
        profile.vpnBackend != VpnBackend.TAILSCALE_EMBEDDED &&
        !(profile.usesBuiltInWireGuard && builtInRunning)
    ) {
        return false
    }
    if (profile.vpnBackend == VpnBackend.TAILSCALE && builtInRunning) {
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
    targetProfile: RegionalProfile,
    builtInRunning: Boolean = false
): Boolean {
    if (!liveVpn.isConnected) return false

    // 1. Persisted DataStore session matches this exact profile, backend, and tunnel,
    //    AND is still verified against the live VPN's inferred backend & networkHandle.
    if (persisted != null &&
        ProfileActivationCoordinator.isPersistedSessionValidForLiveVpn(liveVpn, persisted, builtInRunning) &&
        sharesSession(persisted, targetProfile)
    ) {
        return true
    }

    // 2. Cold-start / external Tailscale recovery: LinkProperties confirms 100.64.0.0/10
    //    (or 100.100.100.100 MagicDNS) is active and the target profile uses TAILSCALE,
    //    excluding Tellyport's own built-in WireGuard engine (which can also use 100.64.0.0/10).
    if (targetProfile.vpnBackend == VpnBackend.TAILSCALE &&
        liveVpn.inferredBackend == InferredVpnBackend.TAILSCALE &&
        !builtInRunning
    ) {
        return true
    }

    return false
}

/**
 * Whether [profile] can use [persisted]'s VPN as it is: the session is its own, or another
 * profile's for the same country on the same backend and tunnel (say, one that sets the location
 * and one that doesn't), so switching between them never drops the VPN.
 */
internal fun sharesSession(persisted: ActiveVpnSession, profile: RegionalProfile): Boolean {
    if (persisted.vpnBackend != profile.vpnBackend) return false
    val wantsDedicated = profile.vpnBackend == VpnBackend.NORDVPN && !profile.nordVpnDedicatedServer.isNullOrBlank()
    if (persisted.dedicated != wantsDedicated) return false
    // A built-in tunnel's session names the server it's on, one of the profile's several.
    val sameTunnel = if (profile.usesBuiltInWireGuard) {
        profile.ownsServer(persisted.tunnelName)
    } else {
        persisted.tunnelName == normalizedTunnel(profile)
    }
    if (!sameTunnel) return false
    return persisted.profileId == profile.id ||
        persisted.regionCode?.equals(profile.regionCode, ignoreCase = true) == true
}

/**
 * Whether the mock location is as [profile] wants it: running at its coordinates, or, for a
 * profile that leaves the location alone, not running at all.
 */
internal fun isLocationAsProfileWants(status: MockLocationStatus, profile: RegionalProfile): Boolean =
    if (profile.setLocation) isMockLocationAlreadyRunningFor(status, profile) else !status.isActive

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

/** Normalizes a profile's country code to uppercase ISO-3166-1 alpha-2 (`UK` -> `GB`). */
internal fun normalizedCountryCode(regionCode: String): String =
    regionCode.trim().uppercase(java.util.Locale.US).let { if (it == "UK") "GB" else it }

/**
 * Mapped app packages belonging to profiles in a different country than [targetProfile],
 * excluding any package that is also mapped to a same-country profile (or [excludePackage]).
 */
internal fun incompatibleMappedPackages(
    targetProfile: RegionalProfile,
    profiles: List<RegionalProfile>,
    excludePackage: String = ""
): List<String> {
    val targetCountry = normalizedCountryCode(targetProfile.regionCode)
    if (targetCountry.isEmpty()) return emptyList()
    val excluded = excludePackage.trim()
    val compatible = buildSet {
        targetProfile.mappedPackages.forEach { pkg -> pkg.trim().takeIf { it.isNotEmpty() }?.let(::add) }
        profiles.forEach { profile ->
            if (normalizedCountryCode(profile.regionCode) == targetCountry) {
                profile.mappedPackages.forEach { pkg -> pkg.trim().takeIf { it.isNotEmpty() }?.let(::add) }
            }
        }
        if (excluded.isNotEmpty()) add(excluded)
    }
    return buildList {
        val seen = HashSet<String>()
        profiles.forEach { profile ->
            val country = normalizedCountryCode(profile.regionCode)
            if (country.isNotEmpty() && country != targetCountry) {
                profile.mappedPackages.forEach { raw ->
                    val pkg = raw.trim()
                    if (pkg.isNotEmpty() && pkg !in compatible && seen.add(pkg)) {
                        add(pkg)
                    }
                }
            }
        }
    }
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
