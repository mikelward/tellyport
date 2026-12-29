package tv.tellyport.vpn

import tv.tellyport.data.ProfilePresets

import com.mikelward.androidlog.safe
import tv.tellyport.log.TellyportLog
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tv.tellyport.data.ActiveVpnSession
import tv.tellyport.data.ExitPlace
import tv.tellyport.data.ExitPlaces
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.SwitchedWifi
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.VpnExit
import tv.tellyport.data.WireGuardServer
import tv.tellyport.data.knowsWhoseConnection
import tv.tellyport.location.MockLocationState
import tv.tellyport.location.MockLocationStatus

/**
 * Coordinates VPN state reconciliation, mock location injection, persisted active-session
 * recovery, and clean streaming app relaunching without relying on redacted `ownerUid`.
 *
 * Reconciliation rules:
 * 1. Query live `ConnectivityManager` state synchronously + rehydrated DataStore [ActiveVpnSession]
 *    + `LinkProperties` Tailscale heuristic (`100.64.0.0/10` / `100.100.100.100`).
 * 2. **Already Satisfied Fast-Path:** If `TRANSPORT_VPN` is active AND (persisted
 *    `activeProfileId == targetProfile.id` OR (`targetProfile.vpnBackend == TAILSCALE` and
 *    `LinkProperties` confirms `100.64.0.0/10` is active)), skip disconnect/reconnect entirely,
 *    ensure `MockLocationService` is running for `targetProfile`, and proceed straight to launch.
 * 3. **Switching / Unattributed Conflict Path:** If `TRANSPORT_VPN` is active for a different
 *    profile or an `UNKNOWN_EXTERNAL` tunnel, broadcast disconnect to both external backends
 *    (Tailscale, SOCKS Wrapper, Tellyport's own tunnels), wait up to 4s for `TRANSPORT_VPN` to drop (`onLost`), and clear
 *    persisted session state.
 * 4. **Connect Path:** Send target connect broadcast, wait up to 8s for `TRANSPORT_VPN` (+ 500ms
 *    stabilization delay), wait for the profile's first mock location fix, revalidate VPN state,
 *    persist [ActiveVpnSession] to DataStore, and launch the target app.
 */
class ProfileActivationCoordinator(
    private val vpnController: VpnController,
    private val vpnStateFlow: StateFlow<VpnConnectionState>,
    private val refreshLiveVpnState: () -> VpnConnectionState = { vpnStateFlow.value },
    private val mockLocationStatusFlow: StateFlow<MockLocationStatus>,
    private val startMockLocation: (RegionalProfile, Long) -> Unit,
    private val stopMockLocation: () -> Unit,
    // Stops the mock location with a request id the service echoes once its providers are gone,
    // and tells whether a status shows that request done. Tests may leave these as a plain stop.
    private val stopMockLocationConfirmed: (Long) -> Unit = { stopMockLocation() },
    private val isStopConfirmed: (MockLocationStatus, Long) -> Boolean = { status, _ -> !status.isActive },
    // Shared with every other caller that starts the mock location (the quick city picker), so a
    // real-location switch also stops a start that one sent.
    private val pendingMockStart: java.util.concurrent.atomic.AtomicLong = MockLocationState.pendingStart,
    private val persistedSessionProvider: suspend () -> ActiveVpnSession? = { null },
    private val persistActiveSession: suspend (ActiveVpnSession?) -> Unit = {},
    private val teardownWaitTimeoutMs: Long = DEFAULT_TEARDOWN_WAIT_TIMEOUT_MS,
    private val vpnWaitTimeoutMs: Long = DEFAULT_VPN_WAIT_TIMEOUT_MS,
    // VPN apps start cold right after a reboot, so the first connections get longer.
    private val coldStartVpnWaitTimeoutMs: Long = DEFAULT_COLD_START_VPN_WAIT_TIMEOUT_MS,
    // Time since boot. Production passes SystemClock::elapsedRealtime; the default treats the
    // device as long since booted.
    private val elapsedSinceBootMs: () -> Long = { Long.MAX_VALUE },
    private val stabilizationDelayMs: Long = DEFAULT_STABILIZATION_DELAY_MS,
    private val mockLocationWaitTimeoutMs: Long = DEFAULT_MOCK_LOCATION_WAIT_TIMEOUT_MS,
    private val nextSessionId: () -> Long = MockLocationState::nextSessionId,
    private val epochTimeProvider: () -> Long = { System.currentTimeMillis() },
    private val verifyEgressCountryProvider: suspend () -> Boolean = { false },
    private val blockOnFailedCountryCheckProvider: suspend () -> Boolean = { true },
    private val skipReputationPolicyProvider: suspend () -> tv.tellyport.data.IpSkipPolicy = { tv.tellyport.data.IpSkipPolicy.RED },
    private val skipStreamingPolicyProvider: suspend () -> tv.tellyport.data.IpSkipPolicy = { tv.tellyport.data.IpSkipPolicy.RED },
    private val useLocalConnectionInRightCountryProvider: suspend () -> Boolean = { false },
    private val currentDirectNetworkHandle: () -> Long? = { null },
    private val closeIncompatibleAppsOnSwitchProvider: suspend () -> Boolean = { false },
    private val requestLocationAfterConnectProvider: suspend () -> Boolean = { true },
    private val requestSystemLocation: suspend () -> Unit = {},
    private val setTimeZoneWithShizukuProvider: suspend () -> Boolean = { false },
    private val timeZoneSwitcher: tv.tellyport.shizuku.TimeZoneSwitcher? = null,
    private val switchedTimeZoneProvider: suspend () -> String? = { null },
    private val persistSwitchedTimeZone: suspend (String?) -> Unit = {},
    private val profilesProvider: suspend () -> List<RegionalProfile> = { emptyList() },
    private val isAppInstalled: (String) -> Boolean = { vpnController.isAppInstalled(it) },
    private val forceStopApp: suspend (String) -> tv.tellyport.shizuku.ForceStopResult = {
        tv.tellyport.shizuku.ForceStopResult.SHIZUKU_FORCE_STOPPED
    },
    private val egressCountryVerifier: EgressCountryVerifier? = null,
    private val embeddedTailscaleBackend: EmbeddedTailscaleBackend? = null,
    /** Tellyport's own WireGuard tunnel, for Mullvad and imported configs. */
    private val builtInWireGuard: BuiltInWireGuard? = null,
    /** The servers to try for a Mullvad or WireGuard profile, best first, or why there are none. */
    private val builtInServers: suspend (RegionalProfile) -> BuiltInServers = { BuiltInServers(emptyList()) },
    /** Remembers the server a profile connected with, to try first next time. */
    private val rememberServer: suspend (profileId: String, serverName: String) -> Unit = { _, _ -> },
    /** Notes whether a profile's server or exit node worked, for the Friends screen. */
    private val recordConnection: suspend (ConnectionResult) -> Unit = {},
    /** Whether this device's own network reaches the internet: if not, nothing that fails is the server's fault. */
    private val hasDirectInternet: () -> Boolean = { true },
    private val handshakeTimeoutMs: Long = DEFAULT_HANDSHAKE_TIMEOUT_MS,
    private val handshakePollMs: Long = DEFAULT_HANDSHAKE_POLL_MS,
    private val wifiSwitcher: WifiSwitcher? = null,
    private val switchedWifiProvider: suspend () -> SwitchedWifi? = { null },
    private val persistSwitchedWifi: suspend (SwitchedWifi?) -> Unit = {},
    /** Whether Android would let Tellyport open an app now: it's in front, or auto-switch is on. */
    private val canOpenApps: () -> Boolean = { true },
    /** Says something to the user whatever app is in front. */
    private val notifyUser: (String) -> Unit = {},
    private val wifiJoinTimeoutMs: Long = DEFAULT_WIFI_JOIN_TIMEOUT_MS,
    private val wifiChoiceTimeoutMs: Long = DEFAULT_WIFI_CHOICE_TIMEOUT_MS
) {
    /** A use of the server or exit node [name] of the profile [profileId]. */
    data class ConnectionResult(
        val profileId: String,
        val name: String,
        val worked: Boolean,
        /** Where it came out, when it worked and a lookup said. */
        val city: String? = null,
        val countryCode: String? = null,
        /** The egress network provider, when a lookup said. */
        val provider: String? = null,
        /** Stable fingerprint of the WireGuard config, when [profile] uses built-in WireGuard. */
        val configKey: String? = null
    )

    private val activationMutex = Mutex()

    /** The profile a brief test connects for, which runs under an id of its own. */
    @Volatile
    private var probedProfileId: String? = null

    private suspend fun noteWorked(profile: RegionalProfile, name: String?, exit: VpnExit? = null, countryCode: String? = null) {
        if (name.isNullOrBlank() || !profile.vpnBackend.knowsWhoseConnection) return
        val configKey = if (profile.vpnBackend == VpnBackend.WIREGUARD) {
            val config = builtInWireGuard?.takeIf { it.runningServer.value == name }?.runningConfig
                ?: profile.servers.firstOrNull { it.name == name }?.config
            config?.let { tv.tellyport.data.wireGuardConfigKey(it) }
        } else {
            null
        }
        record(
            ConnectionResult(
                profileId = recordedId(profile),
                name = name,
                worked = true,
                city = exit?.city,
                countryCode = countryCode,
                provider = exit?.provider,
                configKey = configKey
            )
        )
    }

    private suspend fun noteFailed(profile: RegionalProfile, name: String) {
        if (!hasDirectInternet()) {
            TellyportLog.event("activation: Not counting a failed connection: this device has no internet")
            return
        }
        record(ConnectionResult(recordedId(profile), name, worked = false))
    }

    /** A note that can't be saved is no reason not to switch. */
    private suspend fun record(result: ConnectionResult) {
        try {
            recordConnection(result)
        } catch (e: java.io.IOException) {
            TellyportLog.failure(e, "activation: Couldn't save how a connection did")
        }
    }

    private fun recordedId(profile: RegionalProfile): String =
        if (profile.id == DETECT_LOCATION_PROFILE_ID) probedProfileId ?: profile.id else profile.id

    /** Counts calls to [activate] and [deactivateAll], so a later step can tell whether it was overtaken. */
    private val requests = java.util.concurrent.atomic.AtomicLong()

    /** Ensures the device-wide Private DNS notice is shown at most once per process session. */
    private val notifiedPrivateDnsLeak = java.util.concurrent.atomic.AtomicBoolean(false)

    /** The number of the last [activate] or [deactivateAll] call; the next call gets one more. */
    fun lastRequest(): Long = requests.get()
    private val activeCallLock = Any()

    private val _progress = MutableStateFlow<ActivationProgress>(ActivationProgress.Idle)
    val progress: StateFlow<ActivationProgress> = _progress.asStateFlow()

    @Volatile
    private var pendingSocksWrapper: Boolean = false

    @Volatile
    private var preserveMockLocationDuringProbe: Boolean = false

    @Volatile
    private var skipEgressCheckDuringProbe: Boolean = false

    @Volatile
    private var rejectedEgress: RejectedEgress? = null

    /** The connection the user keeps although it's flagged, so its apps open for as long as it lasts. */
    @Volatile
    private var acceptedFlaggedHandle: Long? = null

    /**
     * A network the device was asked to join that it hasn't been seen on yet. Android carries on
     * joining it even after the switch is cancelled, so it must be overtaken, not only forgotten.
     */
    @Volatile
    private var pendingWifi: String? = null

    /** The servers a stream was blocked on or that didn't answer, by profile, since the last full round. */
    private val triedServers = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()

    /** The app last opened in its profile's region, so that switching server can reopen it. */
    @Volatile
    var lastOpenedApp: String? = null
        private set

    private val _appsOnCurrentConnection = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val appOpenEvents = java.util.concurrent.atomic.AtomicLong(0)

    /** Packages opened while the current connection was active, including from other profiles reusing it. */
    val appsOnCurrentConnection: Set<String>
        get() = _appsOnCurrentConnection.toSet()

    /** An app opened while its region was already right, without going through [activate]. */
    fun noteAppOpened(packageName: String) {
        lastOpenedApp = packageName
        _appsOnCurrentConnection.add(packageName)
        appOpenEvents.incrementAndGet()
    }

    private data class RejectedEgress(
        val profileId: String,
        val networkHandle: Long?
    )

    private data class CachedDirectCountry(
        val networkHandle: Long,
        /** [TWO_COUNTRIES] when its IPv4 and IPv6 addresses differ, which matches no profile. */
        val countryCode: String
    )

    @Volatile
    private var cachedDirectCountry: CachedDirectCountry? = null

    /**
     * Remembers the country observed on a direct (non-VPN) network handle so app launches on the
     * same network can bypass the VPN without repeating the lookup. Kept in memory, never logged.
     */
    fun rememberDirectCountry(networkHandle: Long, countryCode: String) {
        val normalized = EgressCountryVerifier.normalizeIsoCountryCode(countryCode) ?: return
        cachedDirectCountry = CachedDirectCountry(networkHandle, normalized)
    }

    /** As above, from a lookup that may have found two addresses. */
    fun rememberDirectCountry(networkHandle: Long, exit: VpnExit) {
        if (exit.isInTwoCountries) {
            cachedDirectCountry = CachedDirectCountry(networkHandle, TWO_COUNTRIES)
        } else {
            exit.countryCode?.let { rememberDirectCountry(networkHandle, it) }
        }
    }

    private var activeActivationJob: Job? = null
    private var activeActivationProfileId: String? = null

    /**
     * Returns `true` if any caller (UI or AccessibilityService) is currently activating [profileId].
     */
    fun isActivatingProfile(profileId: String): Boolean = synchronized(activeCallLock) {
        activeActivationJob?.isActive == true && activeActivationProfileId == profileId
    }

    /** Returns `true` while any caller is switching to any profile. */
    fun isActivating(): Boolean = synchronized(activeCallLock) {
        activeActivationJob?.isActive == true
    }

    /**
     * Cancels and awaits any in-flight activation (from UI or AccessibilityService), optionally
     * scoped to [onlyProfileId]. Safe to call before acquiring [activationMutex].
     */
    suspend fun cancelActiveActivation(onlyProfileId: String? = null) {
        val jobToCancel = synchronized(activeCallLock) {
            val currentJob = activeActivationJob?.takeIf { it.isActive } ?: return@synchronized null
            if (onlyProfileId != null && activeActivationProfileId != onlyProfileId) {
                return@synchronized null
            }
            currentJob
        }
        jobToCancel?.cancelAndJoin()
    }

    /**
     * The latest switch chosen on any of Tellyport's screens, from before it reaches [activate]
     * (closing the app first, say). Whoever replaces it cancels and awaits it, so an older choice
     * never carries on over a newer one. Only used on the main thread.
     */
    var chosenSwitch: Job? = null

    /** Turning a region off after a cancelled opening. A newer choice waits for it. */
    @Volatile
    private var turningOffCancelled: Job? = null

    /**
     * Turns everything off in [scope] once [opening], which the user cancelled, has stopped. That can
     * take a while, as closing an app can't be interrupted, so whatever's chosen next waits for this
     * rather than being turned off by it. Call on the main thread.
     */
    fun turnOffCancelled(opening: Job?, scope: CoroutineScope) {
        val earlier = turningOffCancelled
        turningOffCancelled = scope.launch {
            earlier?.join()
            opening?.cancelAndJoin()
            deactivateAll()
        }
    }

    /**
     * Resets [progress] to [ActivationProgress.Idle] under [activationMutex] so a superseded
     * or cancelled activation does not leave stale `InProgress` / `Active` / `Warning` UI state.
     */
    suspend fun resetProgressToIdle() {
        activationMutex.withLock {
            _progress.value = ActivationProgress.Idle
        }
    }

    /**
     * Checks whether [profile] is already satisfied right now (both VPN and mock location),
     * used by [tv.tellyport.accessibility.AppLaunchInterceptionEngine] and app-opening flows
     * to allow normal app launches when the region is already active.
     *
     * When [allowLocalBypass] is true and the setting is on, a profile is also satisfied when
     * no VPN, switched Wi-Fi, or mock location is active and the direct connection is already
     * in [profile]'s country.
     */
    suspend fun isProfileCurrentlySatisfied(
        profile: RegionalProfile,
        allowLocalBypass: Boolean = false
    ): Boolean {
        // What it's about to turn off doesn't count.
        turningOffCancelled?.join()
        val liveVpn = refreshLiveVpnState()
        val persisted = persistedSessionProvider()
        val status = mockLocationStatusFlow.value
        val vpnSatisfied = isProfileTransportSatisfied(profile, liveVpn, persisted)
        if (vpnSatisfied &&
            !needsCountryCheck(profile, persisted) &&
            (profile.setLocation || !mockStartMayBePending(status)) &&
            isLocationAsProfileWants(status, profile)
        ) {
            return true
        }
        if (allowLocalBypass &&
            !liveVpn.isConnected &&
            !hasSwitchedOrPendingWifi() &&
            !status.isActive &&
            !mockStartMayBePending(status) &&
            isLocalBypassEligible(profile)
        ) {
            return isDirectConnectionCachedInProfileCountry(profile)
        }
        return false
    }

    private suspend fun hasSwitchedOrPendingWifi(): Boolean = pendingWifi != null || isOnSwitchedWifi()

    private suspend fun isProfileTransportSatisfied(
        profile: RegionalProfile,
        liveVpn: VpnConnectionState,
        persisted: ActiveVpnSession?
    ): Boolean = when (profile.vpnBackend) {
        // Nothing to connect: only the local connection can put it in its country.
        VpnBackend.UNCONFIGURED -> false
        // A live tunnel means traffic is not on the direct connection a No VPN profile expects.
        // Nor is another country's Wi-Fi that Tellyport moved to.
        VpnBackend.NONE -> !liveVpn.isConnected && !isOnSwitchedWifi()
        VpnBackend.WIFI -> !liveVpn.isConnected &&
            persisted != null &&
            sharesSession(persisted, profile) &&
            isWifiSessionLive(persisted) &&
            rejectedEgress?.profileId != profile.id
        VpnBackend.TAILSCALE_EMBEDDED -> isEmbeddedTailscaleSatisfied(profile, liveVpn) &&
            !isEgressRejectedFor(profile, liveVpn)
        VpnBackend.MULLVAD, VpnBackend.NORDVPN, VpnBackend.WIREGUARD -> isBuiltInSatisfied(profile, liveVpn, persisted) &&
            !isEgressRejectedFor(profile, liveVpn)
        else -> isVpnAlreadySatisfied(liveVpn, persisted, profile, builtInRunning = isAnyBuiltInWireGuardRunning) &&
            !isEgressRejectedFor(profile, liveVpn)
    }

    private suspend fun isLocalBypassEligible(profile: RegionalProfile): Boolean {
        if (profile.vpnBackend == VpnBackend.NONE) return false
        if (egressCountryVerifier == null) return false
        if (EgressCountryVerifier.normalizeIsoCountryCode(profile.regionCode) == null) return false
        return verifyEgressCountryProvider() && useLocalConnectionInRightCountryProvider()
    }

    /** Cached country for the current direct (underlying non-VPN) network, or null if uncached. */
    private fun cachedDirectCountryForCurrentNetwork(): Pair<Long, String>? {
        val handle = currentDirectNetworkHandle() ?: return null
        val cached = cachedDirectCountry?.takeIf { it.networkHandle == handle } ?: return null
        return handle to cached.countryCode
    }

    /**
     * Cache-only check used before closing/force-stopping an intercepted app so an uncached or
     * failing HTTP lookup never leaves the app open on the wrong region.
     */
    private fun isDirectConnectionCachedInProfileCountry(profile: RegionalProfile): Boolean {
        val expected = EgressCountryVerifier.normalizeIsoCountryCode(profile.regionCode) ?: return false
        val (_, cachedCountry) = cachedDirectCountryForCurrentNetwork() ?: return false
        return cachedCountry == expected
    }

    private sealed class DirectCountryCheckResult {
        data class Matched(val directNetworkHandle: Long?) : DirectCountryCheckResult()
        data object NotMatched : DirectCountryCheckResult()

        /** The lookup couldn't be reached, so the country isn't known. */
        data object Unavailable : DirectCountryCheckResult()
    }

    /**
     * Checks whether the current direct (non-VPN, non-switched-Wi-Fi) connection is in [profile]'s
     * country, reusing a cached result for the same direct network handle when available.
     * Never bypasses when the lookup is unavailable or if the network changes during the check.
     */
    private suspend fun checkDirectConnectionInProfileCountry(
        profile: RegionalProfile,
        publishCheckingProgress: Boolean = false
    ): DirectCountryCheckResult {
        val expected = EgressCountryVerifier.normalizeIsoCountryCode(profile.regionCode)
            ?: return DirectCountryCheckResult.NotMatched
        val verifier = egressCountryVerifier ?: return DirectCountryCheckResult.NotMatched
        val handleBefore = currentDirectNetworkHandle()
        if (handleBefore != null) {
            cachedDirectCountry?.takeIf { it.networkHandle == handleBefore }?.let { cached ->
                return if (cached.countryCode == expected) {
                    DirectCountryCheckResult.Matched(handleBefore)
                } else {
                    DirectCountryCheckResult.NotMatched
                }
            }
        }
        if (publishCheckingProgress) {
            _progress.value = ActivationProgress.InProgress(
                profileId = profile.id,
                message = "Checking your connection's country…",
                stage = ActivationStage.COUNTRY
            )
        }
        val actualCountry = when (val result = verifier.verify(profile.regionCode)) {
            is EgressCountryResult.Matched -> EgressCountryVerifier.normalizeIsoCountryCode(result.actualCountry)
            is EgressCountryResult.Mismatch -> if (result.exit?.isInTwoCountries == true) {
                TWO_COUNTRIES
            } else {
                EgressCountryVerifier.normalizeIsoCountryCode(result.actualCountry)
            }
            is EgressCountryResult.Unavailable, EgressCountryResult.Skipped -> null
        } ?: return DirectCountryCheckResult.Unavailable
        // Only trust or cache the lookup if we are still on the same direct connection.
        if (refreshLiveVpnState().isConnected || hasSwitchedOrPendingWifi()) return DirectCountryCheckResult.NotMatched
        val handleAfter = currentDirectNetworkHandle()
        if (handleBefore != null && handleAfter != handleBefore) return DirectCountryCheckResult.NotMatched
        if (handleBefore != null) {
            cachedDirectCountry = CachedDirectCountry(handleBefore, actualCountry)
        }
        return if (actualCountry == expected) {
            DirectCountryCheckResult.Matched(handleBefore)
        } else {
            DirectCountryCheckResult.NotMatched
        }
    }

    /**
     * A session connected without a confirmed country (the lookup was down, or the check was off)
     * must be checked before another app opens once failed checks keep apps closed.
     */
    private suspend fun needsCountryCheck(
        profile: RegionalProfile,
        persisted: ActiveVpnSession?
    ): Boolean {
        if (profile.vpnBackend == VpnBackend.NONE || egressCountryVerifier == null) return false
        if (persisted != null && persisted.countryChecked && sharesSession(persisted, profile)) return false
        return verifyEgressCountryProvider() && blockOnFailedCountryCheckProvider()
    }

    private fun isEmbeddedTailscaleSatisfied(
        profile: RegionalProfile,
        liveVpn: VpnConnectionState
    ): Boolean {
        val backend = embeddedTailscaleBackend ?: return false
        val status = backend.status.value
        val desiredExitNode = normalizedTunnel(profile) ?: return false
        if (!status.engineAvailable || !status.isLoggedIn || !status.isVpnRunning || !liveVpn.isConnected) {
            return false
        }
        val activeNode = status.activeExitNode ?: return false
        if (activeNode.equals(desiredExitNode, ignoreCase = true)) return true
        return status.exitNodes.any { node ->
            node.matchesIdentifier(desiredExitNode) && node.matchesIdentifier(activeNode)
        }
    }

    /**
     * Ends an activation whose exit country was wrong, or couldn't be checked, without launching.
     * The tunnel is remembered so it can still be stopped, and [rejectedEgress] stays set so the
     * next launch checks again.
     */
    private suspend fun skipLaunchAfterCountryCheck(
        profile: RegionalProfile,
        message: String,
        exit: tv.tellyport.data.VpnExit? = null,
        networkHandle: Long? = null
    ): ActivationProgress.Warning {
        when (profile.vpnBackend) {
            VpnBackend.SOCKS_WRAPPER -> pendingSocksWrapper = true
            // The wrong country's Wi-Fi: go back to the one from before, if Tellyport can.
            VpnBackend.WIFI -> leaveSwitchedWifi()
            else -> Unit
        }
        persistActiveSession(null)
        val warning = ActivationProgress.Warning(profileId = profile.id, message = message, exit = exit, networkHandle = networkHandle)
        _progress.value = warning
        return warning
    }

    private fun isEgressRejectedFor(
        profile: RegionalProfile,
        liveVpn: VpnConnectionState
    ): Boolean {
        val rejected = rejectedEgress ?: return false
        if (rejected.profileId != profile.id) return false
        return rejected.networkHandle == null ||
            liveVpn.networkHandle == null ||
            rejected.networkHandle == liveVpn.networkHandle
    }

    /**
     * Executes the full activation / reconciliation sequence for [profile].
     *
     * @param targetPackageOverride explicit package to launch (e.g., intercepted streaming app).
     *   When `null`, falls back to [RegionalProfile.primaryTargetPackage] if `autoLaunchApp` is true.
     * @param clearTaskOnLaunch when `true`, launches with `FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_CLEAR_TASK`.
     * @param onBeforeLaunch called just before the app is launched, and never when the launch is already
     *   skipped. Returning `false` leaves the profile connected without launching the app.
     * @param anotherServer when `true`, moves a Mullvad or WireGuard profile off the server it's on,
     *   for a stream that server is blocked from. Each press tries one it hasn't been on yet, until
     *   they've all had a turn.
     * @param allowLocalBypass when `true` (app launches, not manual Activate) and the setting is on,
     *   bypass VPN and mock location if the direct connection is already in [profile]'s country.
     * @param allowFlagged when `true` (the user chose **Open anyway**), uses the first server that
     *   connects, however the skip settings rate it.
     * @param onBeforeVpnActivation called only if local bypass does not apply and the profile's own
     *   VPN/Wi-Fi/location activation is about to run. Returning `false` aborts without starting them.
     */
    suspend fun activate(
        profile: RegionalProfile,
        targetPackageOverride: String? = null,
        clearTaskOnLaunch: Boolean = false,
        targetLinkUri: String? = null,
        anotherServer: Boolean = false,
        allowLocalBypass: Boolean = false,
        allowFlagged: Boolean = false,
        onBeforeVpnActivation: () -> Boolean = { true },
        onBeforeLaunch: () -> Boolean = { true },
    ): ActivationProgress {
        val myJob = currentCoroutineContext()[Job]
        turningOffCancelled?.join()
        requests.incrementAndGet()
        return activationMutex.withLock {
            synchronized(activeCallLock) {
                activeActivationJob = myJob
                activeActivationProfileId = profile.id
            }
            try {
                activateLocked(
                    profile = profile,
                    targetPackageOverride = targetPackageOverride,
                    clearTaskOnLaunch = clearTaskOnLaunch,
                    targetLinkUri = targetLinkUri,
                    anotherServer = anotherServer,
                    allowLocalBypass = allowLocalBypass,
                    allowFlagged = allowFlagged,
                    onBeforeVpnActivation = onBeforeVpnActivation,
                    onBeforeLaunch = onBeforeLaunch
                )
            } finally {
                synchronized(activeCallLock) {
                    if (activeActivationJob === myJob) {
                        activeActivationJob = null
                        activeActivationProfileId = null
                    }
                }
            }
        }
    }

    /**
     * Whether [activate] with `allowLocalBypass = true` would attempt local-connection bypass
     * before falling back to [profile]'s VPN/location (e.g. direct connection is uncached or
     * cached as matching [profile]'s country).
     */
    suspend fun willAttemptLocalBypass(profile: RegionalProfile): Boolean {
        if (!isLocalBypassEligible(profile)) return false
        val liveVpn = refreshLiveVpnState()
        val rawPersisted = persistedSessionProvider()
        val persistedSession = rawPersisted?.takeIf { isSessionLive(it, liveVpn) }
        if (isProfileTransportSatisfied(profile, liveVpn, persistedSession)) return false
        return shouldAttemptLocalBypass(profile, liveVpn)
    }

    private suspend fun shouldAttemptLocalBypass(
        profile: RegionalProfile,
        liveVpn: VpnConnectionState
    ): Boolean {
        val expectedCountry = EgressCountryVerifier.normalizeIsoCountryCode(profile.regionCode)
        val cachedUnderlying = cachedDirectCountryForCurrentNetwork()?.second
        val onSwitchedWifi = hasSwitchedOrPendingWifi()
        return when {
            !liveVpn.isConnected && !onSwitchedWifi -> cachedUnderlying == null || cachedUnderlying == expectedCountry
            cachedUnderlying != null -> cachedUnderlying == expectedCountry
            // Don't tear down a built-in WireGuard tunnel or switched Wi-Fi speculatively when
            // the local country isn't cached yet: switching directly avoids a local-traffic gap.
            liveVpn.isConnected && profile.usesBuiltInWireGuard && isAnyBuiltInWireGuardRunning -> false
            onSwitchedWifi && profile.vpnBackend == VpnBackend.WIFI -> false
            else -> true
        }
    }

    private suspend fun activateLocked(
        profile: RegionalProfile,
        targetPackageOverride: String?,
        clearTaskOnLaunch: Boolean,
        targetLinkUri: String? = null,
        anotherServer: Boolean = false,
        allowLocalBypass: Boolean = false,
        closeIncompatibleApps: Boolean = true,
        allowFlagged: Boolean = false,
        onBeforeVpnActivation: () -> Boolean = { true },
        onBeforeLaunch: () -> Boolean,
    ): ActivationProgress {
        val targetPackage = (targetPackageOverride ?: if (profile.autoLaunchApp) profile.primaryTargetPackage else null)
            ?.trim()
            .orEmpty()

        // Step 1: Synchronously query live ConnectivityManager state + rehydrated DataStore session.
        var liveVpn = refreshLiveVpnState()
        val rawPersisted = persistedSessionProvider()
        var persistedSession = if (isSessionLive(rawPersisted, liveVpn)) {
            rawPersisted
        } else {
            // Clear stale persisted session if VPN dropped, switched backend, or changed network handle.
            if (rawPersisted != null) {
                persistActiveSession(null)
            }
            null
        }

        var incompatibleAppsClosed = false
        val closeIncompatibleAppsOnce: suspend () -> Unit = {
            if (closeIncompatibleApps && !incompatibleAppsClosed) {
                incompatibleAppsClosed = true
                closeIncompatibleAppsIfEnabled(profile, targetPackage)
            }
        }

        // When opening a mapped app and already in the profile's country on the local connection,
        // skip the profile's VPN and mock location (disconnecting any other region's VPN first).
        var localCountryUnknown = false
        var triedLocal = false
        if (allowLocalBypass &&
            !anotherServer &&
            isLocalBypassEligible(profile) &&
            !isProfileTransportSatisfied(profile, liveVpn, persistedSession) &&
            shouldAttemptLocalBypass(profile, liveVpn)
        ) {
            triedLocal = true
            closeIncompatibleAppsOnce()
            if (liveVpn.isConnected) {
                _progress.value = ActivationProgress.InProgress(
                    profileId = profile.id,
                    message = "Disconnecting the last VPN…",
                    stage = ActivationStage.VPN
                )
                if (disconnectLiveVpn(persistedSession)) {
                    liveVpn = refreshLiveVpnState()
                    persistedSession = null
                }
            }
            if (!liveVpn.isConnected && hasSwitchedOrPendingWifi()) {
                leaveSwitchedWifi()
                if (persistedSession?.vpnBackend == VpnBackend.WIFI) {
                    persistActiveSession(null)
                    persistedSession = null
                }
            }
            if (!liveVpn.isConnected && !hasSwitchedOrPendingWifi()) {
                val match = checkDirectConnectionInProfileCountry(profile, publishCheckingProgress = true)
                if (match is DirectCountryCheckResult.Matched) {
                    return finishOnLocalConnection(
                        profile = profile,
                        targetPackage = targetPackage,
                        clearTaskOnLaunch = clearTaskOnLaunch,
                        targetLinkUri = targetLinkUri,
                        expectedDirectNetworkHandle = match.directNetworkHandle,
                        onBeforeLaunch = onBeforeLaunch
                    )
                }
                localCountryUnknown = match is DirectCountryCheckResult.Unavailable
            }
        }

        // With no VPN chosen, the local connection was the only way into the profile's country.
        if (profile.vpnBackend == VpnBackend.UNCONFIGURED) {
            // Trying it may have turned another region's VPN off: its location goes too.
            if (triedLocal && !liveVpn.isConnected) {
                val stopped = stopMockLocationIfRunning(profile, reason = "has no VPN chosen")
                if (stopped is MockWaitResult.Failed) {
                    return warn(profile, "${stopped.reason} The app wasn't opened.")
                }
            }
            return warn(
                profile,
                if (localCountryUnknown) {
                    "Couldn't check your connection's country, so the app wasn't opened. Try again."
                } else {
                    "Choose a VPN or Wi-Fi for ${profile.name} first: select Set up."
                }
            )
        }

        if (!onBeforeVpnActivation()) {
            _progress.value = ActivationProgress.Idle
            return ActivationProgress.Idle
        }

        if (profile.vpnBackend == VpnBackend.WIFI) {
            return activateWifi(
                profile = profile,
                liveVpn = liveVpn,
                persistedSession = persistedSession,
                targetPackage = targetPackage,
                clearTaskOnLaunch = clearTaskOnLaunch,
                targetLinkUri = targetLinkUri,
                onBeforeLaunch = onBeforeLaunch,
                allowFlagged = allowFlagged,
                closeIncompatibleAppsOnce = closeIncompatibleAppsOnce
            )
        }

        // Profiles with VpnBackend.NONE use the direct connection: tear down any live tunnel
        // (e.g. another profile's region) so the app never launches through the wrong region.
        if (profile.vpnBackend == VpnBackend.NONE) {
            val switching = liveVpn.isConnected ||
                isOnSwitchedWifi() ||
                persistedSession == null ||
                normalizedCountryCode(persistedSession.regionCode.orEmpty()) != normalizedCountryCode(profile.regionCode)
            if (switching) {
                _appsOnCurrentConnection.clear()
                closeIncompatibleAppsOnce()
            }
            val directReady = if (liveVpn.isConnected) {
                _progress.value = ActivationProgress.InProgress(
                    profileId = profile.id,
                    message = "Disconnecting the VPN…",
                    stage = ActivationStage.VPN
                )
                disconnectLiveVpn(persistedSession)
            } else {
                true
            }
            // Its Wi-Fi profile is over, whether or not there is another network to go back to.
            if (persistedSession?.vpnBackend == VpnBackend.WIFI) persistActiveSession(null)
            if (!directReady) {
                return warn(
                    profile,
                    "A VPN is still connected, so ${profile.name} can't go without one. The app wasn't opened."
                )
            }
            val mockResult = ensureMockLocationRunning(profile)
            // The direct connection is the usual one, not another country's Wi-Fi.
            if (!leaveSwitchedWifi(askUser = profile)) {
                stopStartedMockLocation(profile)
                return warn(
                    profile,
                    "Still on another profile's Wi-Fi, so the app wasn't opened. Choose your usual Wi-Fi, then try again."
                )
            }
            return finishWithOptionalLaunch(
                profile = profile,
                targetPackage = targetPackage,
                clearTaskOnLaunch = clearTaskOnLaunch,
            targetLinkUri = targetLinkUri,
                onBeforeLaunch = onBeforeLaunch,
                allowFlagged = allowFlagged,
                vpnReady = !refreshLiveVpnState().isConnected,
                mockResult = mockResult
            )
        }

        // A VPN goes out over the usual Wi-Fi if Tellyport can go back to it; it works over either.
        if (!liveVpn.isConnected) {
            if (!anotherServer && hasSwitchedOrPendingWifi()) {
                closeIncompatibleAppsOnce()
            }
            leaveSwitchedWifi()
        }

        if (profile.usesBuiltInWireGuard) {
            return activateBuiltInWireGuard(
                profile = profile,
                anotherServer = anotherServer,
                liveVpn = liveVpn,
                persistedSession = persistedSession,
                targetPackage = targetPackage,
                clearTaskOnLaunch = clearTaskOnLaunch,
            targetLinkUri = targetLinkUri,
                onBeforeLaunch = onBeforeLaunch,
                allowFlagged = allowFlagged,
                closeIncompatibleAppsOnce = closeIncompatibleAppsOnce
            )
        }

        if (profile.vpnBackend == VpnBackend.TAILSCALE_EMBEDDED) {
            return activateEmbeddedTailscale(
                profile = profile,
                liveVpn = liveVpn,
                persistedSession = persistedSession,
                targetPackage = targetPackage,
                clearTaskOnLaunch = clearTaskOnLaunch,
            targetLinkUri = targetLinkUri,
                onBeforeLaunch = onBeforeLaunch,
                allowFlagged = allowFlagged,
                closeIncompatibleAppsOnce = closeIncompatibleAppsOnce
            )
        }

        // Step 2: Already Satisfied Fast-Path (verified persisted profile match OR Tailscale 100.64.0.0/10 match).
        if (isVpnAlreadySatisfied(liveVpn, persistedSession, profile, builtInRunning = isAnyBuiltInWireGuardRunning)) {
            val mockResult = ensureMockLocationRunning(profile)
            val revalidated = refreshLiveVpnState()
            val builtInRunning = isAnyBuiltInWireGuardRunning
            val vpnStillReady = revalidated.isConnected && (
                (profile.vpnBackend == VpnBackend.TAILSCALE &&
                    revalidated.inferredBackend == InferredVpnBackend.TAILSCALE &&
                    !builtInRunning) ||
                    isPersistedSessionValidForLiveVpn(revalidated, persistedSession, builtInRunning = builtInRunning)
                )

            if (vpnStillReady) {
                persistActiveSession(
                    ActiveVpnSession(
                        profileId = profile.id,
                        vpnBackend = profile.vpnBackend,
                        tunnelName = normalizedTunnel(profile),
                        networkHandle = revalidated.networkHandle,
                        activatedAtEpochMs = epochTimeProvider(),
                        regionCode = profile.regionCode
                    )
                )
            } else {
                persistActiveSession(null)
            }

            return finishWithOptionalLaunch(
                profile = profile,
                targetPackage = targetPackage,
                clearTaskOnLaunch = clearTaskOnLaunch,
            targetLinkUri = targetLinkUri,
                onBeforeLaunch = onBeforeLaunch,
                allowFlagged = allowFlagged,
                vpnReady = vpnStillReady,
                mockResult = mockResult,
                expectedNetworkHandle = revalidated.networkHandle
            )
        }

        closeIncompatibleAppsOnce()

        // Start/update MockLocationService early so provider setup runs in parallel with VPN switching.
        val sessionId = nextSessionId()
        var realLocationResult: MockWaitResult = MockWaitResult.Ready
        if (!preserveMockLocationDuringProbe) {
            if (profile.setLocation) {
                _progress.value = ActivationProgress.InProgress(
                    profileId = profile.id,
                    message = "Setting the location to ${profile.name}…",
                    stage = ActivationStage.VPN
                )
                startMockLocationTracked(profile, sessionId)
            } else {
                realLocationResult = stopMockLocationIfRunning(profile)
            }
        }

        val previousHandle = liveVpn.networkHandle
        val hadConflictingVpn = liveVpn.isConnected
        var sawDisconnect = !hadConflictingVpn

        // Step 3: Switching / Unattributed Conflict Path.
        if (hadConflictingVpn) {
            _progress.value = ActivationProgress.InProgress(
                profileId = profile.id,
                message = "Disconnecting the last VPN…",
                stage = ActivationStage.VPN
            )
            if (disconnectLiveVpn(persistedSession)) {
                sawDisconnect = true
            }
        }

        // Step 4: Connect Path — record a pending SOCKS tunnel BEFORE sending connect broadcast.
        if (profile.vpnBackend == VpnBackend.SOCKS_WRAPPER) {
            pendingSocksWrapper = true
        }

        _progress.value = ActivationProgress.InProgress(
            profileId = profile.id,
            message = "Connecting ${profile.vpnBackend.displayName} for ${profile.displayLabel()}…",
            stage = ActivationStage.VPN
        )
        vpnController.connect(profile)

        val vpnWaitMs = currentVpnWaitTimeoutMs()
        val connectedState = awaitVpnWithCountdown(
            profile = profile,
            message = "Connecting ${profile.vpnBackend.displayName} for ${profile.displayLabel()}…",
            timeoutMs = vpnWaitMs
        ) {
            vpnStateFlow.first { state ->
                if (!state.isConnected) {
                    sawDisconnect = true
                    return@first false
                }
                if (!isLiveVpnCompatibleWithProfile(state, profile, builtInRunning = isAnyBuiltInWireGuardRunning)) {
                    return@first false
                }
                if (!hadConflictingVpn) {
                    true
                } else {
                    val hasNewHandle = previousHandle != null &&
                        state.networkHandle != null &&
                        state.networkHandle != previousHandle
                    sawDisconnect || hasNewHandle
                }
            }
        }

        if (connectedState != null && stabilizationDelayMs > 0L) {
            _progress.value = ActivationProgress.InProgress(
                profileId = profile.id,
                message = "Waiting for ${profile.vpnBackend.displayName} to settle…",
                stage = ActivationStage.VPN
            )
            delay(stabilizationDelayMs)
        }

        val mockResult = if (profile.setLocation) waitForMockLocationFix(profile, sessionId) else realLocationResult

        // Revalidate live VPN handle & backend compatibility after stabilization & mock-location wait
        // so a replacement VPN network during the wait is never persisted or launched through.
        val finalVpnState = refreshLiveVpnState()
        val vpnReady = revalidateConnectedVpn(
            connectedState = connectedState,
            finalVpnState = finalVpnState,
            profile = profile,
            builtInRunning = isAnyBuiltInWireGuardRunning
        )

        if (vpnReady) {
            pendingSocksWrapper = false
            persistActiveSession(
                ActiveVpnSession(
                    profileId = profile.id,
                    vpnBackend = profile.vpnBackend,
                    tunnelName = normalizedTunnel(profile),
                    networkHandle = finalVpnState.networkHandle,
                    activatedAtEpochMs = epochTimeProvider(),
                    regionCode = profile.regionCode
                )
            )
        } else {
            persistActiveSession(null)
        }

        return finishWithOptionalLaunch(
            profile = profile,
            targetPackage = targetPackage,
            clearTaskOnLaunch = clearTaskOnLaunch,
            targetLinkUri = targetLinkUri,
            onBeforeLaunch = onBeforeLaunch,
            allowFlagged = allowFlagged,
            vpnReady = vpnReady,
            mockResult = mockResult,
            expectedNetworkHandle = finalVpnState.networkHandle,
            vpnWaitMs = vpnWaitMs
        )
    }

    private fun currentVpnWaitTimeoutMs(): Long =
        if (elapsedSinceBootMs() < COLD_START_WINDOW_MS) {
            maxOf(vpnWaitTimeoutMs, coldStartVpnWaitTimeoutMs)
        } else {
            vpnWaitTimeoutMs
        }

    /**
     * Runs [block] for up to [timeoutMs], publishing [message] with a once-a-second countdown so the
     * dashboard shows how long Tellyport will keep waiting.
     */
    private suspend fun <T> awaitVpnWithCountdown(
        profile: RegionalProfile,
        message: String,
        timeoutMs: Long,
        block: suspend () -> T
    ): T? = coroutineScope {
        val ticker = launch {
            var secondsLeft = ((timeoutMs + 999L) / 1000L).toInt()
            while (secondsLeft > 0) {
                _progress.value = ActivationProgress.InProgress(profile.id, message, secondsLeft, ActivationStage.VPN)
                delay(1_000L)
                secondsLeft--
            }
        }
        try {
            withTimeoutOrNull(timeoutMs) { block() }
        } finally {
            ticker.cancel()
        }
    }

    private suspend fun activateEmbeddedTailscale(
        profile: RegionalProfile,
        liveVpn: VpnConnectionState,
        persistedSession: ActiveVpnSession?,
        targetPackage: String,
        clearTaskOnLaunch: Boolean,
        targetLinkUri: String? = null,
        onBeforeLaunch: () -> Boolean,
        allowFlagged: Boolean = false,
        closeIncompatibleAppsOnce: suspend () -> Unit = {}
    ): ActivationProgress {
        val backend = embeddedTailscaleBackend
        backend?.ensureSessionRestored()
        val status = backend?.status?.value
        if (backend == null || status == null || !status.engineAvailable) {
            val warning = ActivationProgress.Warning(
                profileId = profile.id,
                message = UnbundledEmbeddedTailscaleBackend.ENGINE_UNAVAILABLE_MESSAGE
            )
            _progress.value = warning
            return warning
        }
        if (!status.isLoggedIn) {
            val warning = ActivationProgress.Warning(
                profileId = profile.id,
                message = "Sign in to Built-in Tailscale first, in Settings under VPN accounts."
            )
            _progress.value = warning
            return warning
        }
        val targetExitNode = normalizedTunnel(profile)
        if (targetExitNode == null) {
            val warning = ActivationProgress.Warning(
                profileId = profile.id,
                message = "Choose an exit node for ${profile.name} first: select Edit."
            )
            _progress.value = warning
            return warning
        }

        val needsExternalDisconnect = liveVpn.isConnected && !status.isVpnRunning
        val needsSwitchBeforeDisconnect = needsExternalDisconnect || !isEmbeddedTailscaleSatisfied(profile, liveVpn)
        if (needsSwitchBeforeDisconnect) {
            closeIncompatibleAppsOnce()
        }

        // If an external VPN is running (not our embedded client), tear it down first.
        if (needsExternalDisconnect) {
            _progress.value = ActivationProgress.InProgress(
                profileId = profile.id,
                message = "Disconnecting the last VPN…",
                stage = ActivationStage.VPN
            )
            disconnectLiveVpn(persistedSession)
        }

        val needsSwitch = !isEmbeddedTailscaleSatisfied(profile, refreshLiveVpnState())
        if (needsSwitch) {
            _appsOnCurrentConnection.clear()
            _progress.value = ActivationProgress.InProgress(
                profileId = profile.id,
                message = "Switching the exit node to $targetExitNode…",
                stage = ActivationStage.VPN
            )
            val switched = backend.selectExitNode(targetExitNode)
            if (!switched) {
                _appsOnCurrentConnection.clear()
                persistActiveSession(null)
                val warning = ActivationProgress.Warning(
                    profileId = profile.id,
                    message = backend.status.value.errorMessage
                        ?: "Couldn't switch the exit node to $targetExitNode, so the app wasn't opened."
                )
                _progress.value = warning
                return warning
            }
            val connectedState = awaitVpnWithCountdown(
                profile = profile,
                message = "Connecting Built-in Tailscale for ${profile.displayLabel()}…",
                timeoutMs = currentVpnWaitTimeoutMs()
            ) {
                vpnStateFlow.first { it.isConnected }
            }
            if (connectedState != null && stabilizationDelayMs > 0L) {
                delay(stabilizationDelayMs)
            }
        }

        val mockResult = ensureMockLocationRunning(profile)
        val finalVpn = refreshLiveVpnState()
        val vpnReady = finalVpn.isConnected &&
            backend.status.value.isVpnRunning &&
            isEmbeddedTailscaleSatisfied(profile, finalVpn)

        if (vpnReady) {
            if (needsSwitch || persistedSession?.vpnBackend != VpnBackend.TAILSCALE_EMBEDDED || persistedSession.tunnelName != targetExitNode) {
                _appsOnCurrentConnection.clear()
            }
            persistActiveSession(
                ActiveVpnSession(
                    profileId = profile.id,
                    vpnBackend = VpnBackend.TAILSCALE_EMBEDDED,
                    tunnelName = targetExitNode,
                    networkHandle = finalVpn.networkHandle,
                    activatedAtEpochMs = epochTimeProvider(),
                    regionCode = profile.regionCode
                )
            )
        } else {
            _appsOnCurrentConnection.clear()
            persistActiveSession(null)
        }
        // Tailscale stays up with the exit node gone, and says so.
        val exitNode = backend.status.value.exitNodes.firstOrNull { it.matchesIdentifier(targetExitNode) }
        if (backend.status.value.isVpnRunning && exitNode?.online == false) noteFailed(profile, targetExitNode)

        return finishWithOptionalLaunch(
            profile = profile,
            targetPackage = targetPackage,
            clearTaskOnLaunch = clearTaskOnLaunch,
            targetLinkUri = targetLinkUri,
            onBeforeLaunch = onBeforeLaunch,
            allowFlagged = allowFlagged,
            vpnReady = vpnReady,
            mockResult = mockResult,
            expectedNetworkHandle = finalVpn.networkHandle,
            vpnWaitMs = currentVpnWaitTimeoutMs()
        )
    }

    /**
     * Whether the built-in tunnel is up, as the session says, with one of the servers [profile]
     * would choose now, config and all: a server edited, replaced under the same name or no
     * longer allowed for the profile means connecting again.
     */
    private suspend fun isBuiltInSatisfied(
        profile: RegionalProfile,
        liveVpn: VpnConnectionState,
        persisted: ActiveVpnSession?
    ): Boolean {
        val engine = builtInWireGuard ?: return false
        val running = engine.runningServer.value ?: return false
        if (persisted?.tunnelName != running || !isVpnAlreadySatisfied(liveVpn, persisted, profile, builtInRunning = true)) return false
        val config = engine.runningConfig
        // This can wait on Mullvad or Windscribe for a fresh server list, so look at the tunnel again after.
        val servers = builtInServers(profile).servers
        val liveAfter = refreshLiveVpnState()
        if (engine.runningServer.value != running || engine.runningConfig != config) return false
        if (liveAfter.networkHandle != liveVpn.networkHandle || !isVpnAlreadySatisfied(liveAfter, persisted, profile, builtInRunning = true)) return false
        return servers.any { it.name == running && it.config == config }
    }

    /**
     * Switches to a Mullvad or WireGuard profile on Tellyport's own tunnel: tries its servers in
     * order, moving on from one that doesn't answer, so a server that's down or blocked costs a
     * few seconds instead of the app.
     */
    private suspend fun activateBuiltInWireGuard(
        profile: RegionalProfile,
        anotherServer: Boolean,
        liveVpn: VpnConnectionState,
        persistedSession: ActiveVpnSession?,
        targetPackage: String,
        clearTaskOnLaunch: Boolean,
        targetLinkUri: String? = null,
        onBeforeLaunch: () -> Boolean,
        allowFlagged: Boolean = false,
        closeIncompatibleAppsOnce: suspend () -> Unit = {},
        reputationSkipRemaining: Int = MAX_REPUTATION_SKIPS,
        wrongCountrySkipRemaining: Int = MAX_WRONG_COUNTRY_SKIPS,
        verifiedFallbackServer: WireGuardServer? = null,
        forcedServers: List<WireGuardServer>? = null,
        allowRunningFallback: Boolean = true
    ): ActivationProgress {
        val engine = builtInWireGuard
            ?: return warn(profile, "This version of Tellyport can't run ${profile.vpnBackend.displayName}.")
        if (!engine.hasVpnPermission()) {
            return warn(profile, "Allow Tellyport's VPN first, in Setup.")
        }

        if (!anotherServer && forcedServers == null && isBuiltInSatisfied(profile, liveVpn, persistedSession)) {
            val mockResult = ensureMockLocationRunning(profile)
            val revalidated = refreshLiveVpnState()
            val stillReady = isBuiltInSatisfied(profile, revalidated, persistedSession)
            if (!stillReady) {
                persistActiveSession(null)
            } else if (persistedSession != null && persistedSession.profileId != profile.id) {
                // Another profile for the same country and server: the tunnel stays, the session moves.
                persistActiveSession(persistedSession.copy(profileId = profile.id, regionCode = profile.regionCode))
            }
            val current = builtInServers(profile).servers.let { all ->
                all.firstOrNull { it.name == engine.runningServer.value }?.takeIf { hasUntriedServer(profile, it, all) }
            }
            return finishWithOptionalLaunch(
                profile = profile,
                targetPackage = targetPackage,
                clearTaskOnLaunch = clearTaskOnLaunch,
                targetLinkUri = targetLinkUri,
                onBeforeLaunch = onBeforeLaunch,
                allowFlagged = allowFlagged,
                vpnReady = stillReady,
                mockResult = mockResult,
                expectedNetworkHandle = revalidated.networkHandle,
                onSkipBadServer = current?.let {
                    {
                        activateBuiltInWireGuard(
                            profile = profile,
                            anotherServer = true,
                            liveVpn = refreshLiveVpnState(),
                            persistedSession = persistedSessionProvider(),
                            targetPackage = targetPackage,
                            clearTaskOnLaunch = clearTaskOnLaunch,
                            targetLinkUri = targetLinkUri,
                            onBeforeLaunch = onBeforeLaunch,
                            closeIncompatibleAppsOnce = closeIncompatibleAppsOnce,
                            reputationSkipRemaining = reputationSkipRemaining - 1,
                            wrongCountrySkipRemaining = wrongCountrySkipRemaining,
                            verifiedFallbackServer = it
                        )
                    }
                }
            )
        }

        val choice = if (forcedServers != null) BuiltInServers(forcedServers) else builtInServers(profile)
        val candidates = when {
            forcedServers != null -> forcedServers
            anotherServer -> untriedServers(profile, choice.servers).take(MAX_SERVER_TRIES)
            else -> choice.servers.take(MAX_SERVER_TRIES)
        }
        if (candidates.isEmpty() && choice.servers.isNotEmpty()) {
            return warn(profile, "${profile.name} has no other server to try.")
        }
        // Back to the one that was on if none of these answers: the VPN stays up, and the next
        // press goes on to those still untried.
        val isReputationSkip = verifiedFallbackServer != null
        val fallback = verifiedFallbackServer
            ?: if (anotherServer && forcedServers == null && allowRunningFallback) {
                (choice.servers + choice.skippedServers).firstOrNull { it.name == engine.runningServer.value }
            } else {
                null
            }
        val servers = candidates + listOfNotNull(fallback?.takeIf { fb -> candidates.none { it.name == fb.name } })
        if (servers.isEmpty()) {
            return warn(profile, choice.problem ?: "${profile.name} has no servers yet: select Edit.")
        }

        if (!anotherServer && forcedServers == null) {
            closeIncompatibleAppsOnce()
        }

        val sessionId = nextSessionId()
        var realLocationResult: MockWaitResult = MockWaitResult.Ready
        if (!preserveMockLocationDuringProbe) {
            if (profile.setLocation) {
                _progress.value = ActivationProgress.InProgress(
                    profileId = profile.id,
                    message = "Setting the location to ${profile.name}…",
                    stage = ActivationStage.VPN
                )
                startMockLocationTracked(profile, sessionId)
            } else {
                realLocationResult = stopMockLocationIfRunning(profile)
            }
        }

        // Another app's VPN goes first; Tellyport's own just switches server.
        if (liveVpn.isConnected && engine.runningServer.value == null) {
            _progress.value = ActivationProgress.InProgress(
                profileId = profile.id,
                message = "Disconnecting the last VPN…",
                stage = ActivationStage.VPN
            )
            disconnectLiveVpn(persistedSession)
        } else if (persistedSession != null) {
            persistActiveSession(null)
        }

        var connected: Pair<WireGuardServer, VpnConnectionState>? = null
        for ((index, server) in servers.withIndex()) {
            val message = if (servers.size > 1) {
                "Connecting to ${server.name} for ${profile.displayLabel()} (${index + 1} of ${servers.size})…"
            } else {
                "Connecting to ${server.name} for ${profile.displayLabel()}…"
            }
            _progress.value = ActivationProgress.InProgress(profile.id, message, stage = ActivationStage.VPN)
            val previousHandle = refreshLiveVpnState().networkHandle
            _appsOnCurrentConnection.clear()
            when (engine.start(server.name, server.config)) {
                null -> Unit
                WireGuardStartError.NO_VPN_PERMISSION -> {
                    persistActiveSession(null)
                    // The location set above would otherwise stay on with no VPN behind it.
                    stopStartedMockLocation(profile)
                    return warn(profile, "Allow Tellyport's VPN first, in Setup.")
                }
                WireGuardStartError.BAD_CONFIG, WireGuardStartError.FAILED -> {
                    TellyportLog.event("activation: Server %s of %s didn't start", safe(index + 1), safe(servers.size))
                    if (anotherServer) markTried(profile, server.name)
                    continue
                }
            }
            val state = awaitVpnWithCountdown(profile, message, currentVpnWaitTimeoutMs()) {
                vpnStateFlow.first { it.isConnected && (previousHandle == null || it.networkHandle != previousHandle) }
            }
            val answered = state != null && withTimeoutOrNull(handshakeTimeoutMs) {
                while (!engine.hasHandshake()) delay(handshakePollMs)
                true
            } == true
            if (state != null && answered) {
                connected = server to state
                break
            }
            // With no tunnel at all, it's this device that failed.
            if (state != null) noteFailed(profile, server.name)
            val stats = if (state != null) engine.stats() else null
            if (stats != null) {
                TellyportLog.event(
                    "activation: Server %s of %s didn't answer (peers=%s tx=%s rx=%s)",
                    safe(index + 1),
                    safe(servers.size),
                    safe(stats.peers),
                    safe(stats.txBytes),
                    safe(stats.rxBytes)
                )
            } else {
                TellyportLog.event("activation: Server %s of %s didn't answer", safe(index + 1), safe(servers.size))
            }
            if (anotherServer) markTried(profile, server.name)
        }

        if (connected == null) {
            engine.stop()
            persistActiveSession(null)
            // The location set above would otherwise stay on with no VPN behind it.
            stopStartedMockLocation(profile)
            val tried = if (servers.size > 1) "any of ${servers.size} servers" else servers.single().name
            return warn(profile, "Couldn't reach $tried for ${profile.name}, so the app wasn't opened.")
        }
        val (server, connectedState) = connected
        rememberServer(profile.id, server.name)
        noteWorked(profile, server.name)

        if (stabilizationDelayMs > 0L) delay(stabilizationDelayMs)
        val mockResult = if (profile.setLocation) waitForMockLocationFix(profile, sessionId) else realLocationResult
        val finalVpnState = refreshLiveVpnState()
        val builtInRunning = engine.runningServer.value == server.name
        val vpnReady = builtInRunning && revalidateConnectedVpn(connectedState, finalVpnState, profile, builtInRunning = true)
        persistActiveSession(
            if (vpnReady) {
                ActiveVpnSession(
                    profileId = profile.id,
                    vpnBackend = profile.vpnBackend,
                    tunnelName = server.name,
                    networkHandle = finalVpnState.networkHandle,
                    activatedAtEpochMs = epochTimeProvider(),
                    regionCode = profile.regionCode,
                    dedicated = profile.vpnBackend == VpnBackend.NORDVPN && !profile.nordVpnDedicatedServer.isNullOrBlank()
                )
            } else {
                null
            }
        )
        val backOnTheSame = server == fallback
        val manualFallback = backOnTheSame && !isReputationSkip
        val hasUntriedSpare = forcedServers == null && hasUntriedServer(profile, server, choice.servers)
        val onSkipBadServer: (suspend () -> ActivationProgress)? =
            if (!backOnTheSame && reputationSkipRemaining > 0 && hasUntriedSpare) {
                {
                    markTried(profile, server.name)
                    activateBuiltInWireGuard(
                        profile = profile,
                        anotherServer = true,
                        liveVpn = refreshLiveVpnState(),
                        persistedSession = persistedSessionProvider(),
                        targetPackage = targetPackage,
                        clearTaskOnLaunch = clearTaskOnLaunch,
                        targetLinkUri = targetLinkUri,
                        onBeforeLaunch = onBeforeLaunch,
                        allowFlagged = allowFlagged,
                        closeIncompatibleAppsOnce = closeIncompatibleAppsOnce,
                        reputationSkipRemaining = reputationSkipRemaining - 1,
                        wrongCountrySkipRemaining = wrongCountrySkipRemaining,
                        verifiedFallbackServer = verifiedFallbackServer ?: server
                    )
                }
            } else {
                null
            }
        val onSkipWrongCountryServer: (suspend () -> ActivationProgress)? =
            if (!backOnTheSame && wrongCountrySkipRemaining > 0 && hasUntriedSpare) {
                {
                    markTried(profile, server.name)
                    activateBuiltInWireGuard(
                        profile = profile,
                        anotherServer = true,
                        liveVpn = refreshLiveVpnState(),
                        persistedSession = persistedSessionProvider(),
                        targetPackage = targetPackage,
                        clearTaskOnLaunch = clearTaskOnLaunch,
                        targetLinkUri = targetLinkUri,
                        onBeforeLaunch = onBeforeLaunch,
                        allowFlagged = allowFlagged,
                        closeIncompatibleAppsOnce = closeIncompatibleAppsOnce,
                        reputationSkipRemaining = reputationSkipRemaining,
                        wrongCountrySkipRemaining = wrongCountrySkipRemaining - 1,
                        verifiedFallbackServer = verifiedFallbackServer,
                        allowRunningFallback = false
                    )
                }
            } else {
                null
            }
        val onFallbackToVerifiedServer: (suspend () -> ActivationProgress)? =
            if (verifiedFallbackServer != null && server.name != verifiedFallbackServer.name) {
                {
                    markTried(profile, server.name)
                    activateBuiltInWireGuard(
                        profile = profile,
                        anotherServer = false,
                        liveVpn = refreshLiveVpnState(),
                        persistedSession = persistedSessionProvider(),
                        targetPackage = targetPackage,
                        clearTaskOnLaunch = clearTaskOnLaunch,
                        targetLinkUri = targetLinkUri,
                        onBeforeLaunch = onBeforeLaunch,
                        allowFlagged = allowFlagged,
                        closeIncompatibleAppsOnce = closeIncompatibleAppsOnce,
                        reputationSkipRemaining = 0,
                        wrongCountrySkipRemaining = 0,
                        verifiedFallbackServer = null,
                        forcedServers = listOf(verifiedFallbackServer)
                    )
                }
            } else {
                null
            }
        val result = finishWithOptionalLaunch(
            profile = profile,
            targetPackage = if (manualFallback) "" else targetPackage,
            clearTaskOnLaunch = clearTaskOnLaunch,
            targetLinkUri = targetLinkUri,
            onBeforeLaunch = onBeforeLaunch,
            allowFlagged = allowFlagged,
            vpnReady = vpnReady,
            mockResult = mockResult,
            expectedNetworkHandle = finalVpnState.networkHandle,
            onSkipBadServer = onSkipBadServer,
            onSkipWrongCountryServer = onSkipWrongCountryServer,
            onFallbackToVerifiedServer = onFallbackToVerifiedServer,
            triedOtherServers = reputationSkipRemaining < MAX_REPUTATION_SKIPS || verifiedFallbackServer != null
        )
        if (result is ActivationProgress.Warning && result.openAnyway != null &&
            !hasUntriedServer(profile, server, builtInServers(profile).servers)
        ) {
            // Every one has had a turn, so the next opening starts a new round.
            triedServers.remove(profile.id)
        }
        if (!manualFallback || result !is ActivationProgress.Active) return result
        val tried = if (candidates.size > 1) "${candidates.size} other servers" else candidates.single().name
        return warn(profile, "Couldn't reach $tried, so ${profile.name} is back on ${server.name}.")
    }

    /**
     * [servers] without the one that's on and those already moved off; once every one has had a
     * turn, all but the one that's on, since a block can be lifted.
     */
    private fun untriedServers(profile: RegionalProfile, servers: List<WireGuardServer>): List<WireGuardServer> {
        val current = builtInWireGuard?.runningServer?.value
        current?.let { markTried(profile, it) }
        val left = servers.filter { it.name !in triedServers[profile.id].orEmpty() }
        TellyportLog.event("activation: Trying another server, %s of %s left", safe(left.size), safe(servers.size))
        if (left.isNotEmpty()) return left
        triedServers[profile.id] = setOfNotNull(current)
        return servers.filter { it.name != current }
    }

    private fun hasUntriedServer(profile: RegionalProfile, current: WireGuardServer, servers: List<WireGuardServer>): Boolean =
        servers.any { it.name != current.name && it.name !in triedServers[profile.id].orEmpty() }

    private fun markTried(profile: RegionalProfile, serverName: String) {
        triedServers[profile.id] = triedServers[profile.id].orEmpty() + serverName
    }

    private suspend fun closeIncompatibleAppsIfEnabled(
        profile: RegionalProfile,
        targetPackage: String
    ) {
        if (!closeIncompatibleAppsOnSwitchProvider()) return
        val candidates = incompatibleMappedPackages(profile, profilesProvider(), excludePackage = targetPackage)
            .filter(isAppInstalled)
        if (candidates.isEmpty()) return
        var closed = 0
        var failed = 0
        for (pkg in candidates) {
            try {
                when (forceStopApp(pkg)) {
                    tv.tellyport.shizuku.ForceStopResult.SHIZUKU_FORCE_STOPPED,
                    tv.tellyport.shizuku.ForceStopResult.FALLBACK_BACKGROUND_KILLED -> closed++
                    tv.tellyport.shizuku.ForceStopResult.FAILED -> failed++
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (ex: Exception) {
                failed++
                TellyportLog.failure(ex, "activation: Couldn't close an incompatible mapped app")
            }
        }
        if (failed > 0) {
            TellyportLog.warning(
                "activation: Closed %d of %d incompatible mapped apps (%d failed)",
                closed,
                candidates.size,
                failed
            )
            val message = if (failed == 1) {
                "Couldn't close 1 app from another country before switching."
            } else {
                "Couldn't close $failed apps from other countries before switching."
            }
            notifyUser(message)
        } else {
            TellyportLog.event("activation: Closed %d of %d incompatible mapped apps", closed, candidates.size)
        }
    }

    private fun warn(profile: RegionalProfile, message: String): ActivationProgress.Warning {
        val warning = ActivationProgress.Warning(profileId = profile.id, message = message)
        _progress.value = warning
        return warning
    }

    /**
     * Moves the device to the profile's Wi-Fi network: by itself through Shizuku, or by opening
     * Android's Wi-Fi list for the user to pick it. The app opens only once traffic goes over it.
     */
    private suspend fun activateWifi(
        profile: RegionalProfile,
        liveVpn: VpnConnectionState,
        persistedSession: ActiveVpnSession?,
        targetPackage: String,
        clearTaskOnLaunch: Boolean,
        targetLinkUri: String? = null,
        onBeforeLaunch: () -> Boolean,
        allowFlagged: Boolean = false,
        closeIncompatibleAppsOnce: suspend () -> Unit = {}
    ): ActivationProgress {
        val network = normalizedTunnel(profile)
            ?: return warn(profile, "Choose a Wi-Fi network for ${profile.name} first: select Edit.")
        val switcher = wifiSwitcher
            ?: return warn(profile, "Tellyport can't switch Wi-Fi on this device, so the app wasn't opened.")

        val before = switcher.state()
        if (before.usesCable) {
            // The cable would carry the traffic whatever Wi-Fi is joined.
            return warn(
                profile,
                "This device is using its network cable. Unplug it to use $network. The app wasn't opened."
            )
        }

        val pending = pendingWifi
        val switching = liveVpn.isConnected || !before.isNetwork(network) || (pending != null && pending != network)
        if (switching) {
            closeIncompatibleAppsOnce()
        }

        if (liveVpn.isConnected) {
            _progress.value = ActivationProgress.InProgress(
                profileId = profile.id,
                message = "Disconnecting the VPN…",
                stage = ActivationStage.VPN
            )
            if (!disconnectLiveVpn(persistedSession)) {
                return warn(profile, "A VPN is still connected, so the app wasn't opened.")
            }
        }

        // Before the network changes: the location service must start while Tellyport is in front.
        val mockResult = ensureMockLocationRunning(profile)

        if (!before.isNetwork(network) || (pending != null && pending != network)) {
            _appsOnCurrentConnection.clear()
            persistActiveSession(null)
            rememberSwitch(network, before)
            joinWifi(profile, switcher, network, needsFront = targetPackage.isNotEmpty())?.let { warning ->
                stopStartedMockLocation(profile)
                _progress.value = warning
                return warning
            }
            if (stabilizationDelayMs > 0L) delay(stabilizationDelayMs)
        }

        val wifi = awaitWifi(WIFI_SETTLE_TIMEOUT_MS) { it.isOnlineOver(network) }
        if (wifi == null) {
            stopStartedMockLocation(profile)
            return warn(profile, wifiFailure(network, switcher.state(), "$network dropped"))
        }
        // This may be the usual network itself: nothing to go back from then.
        forgetSwitchIfOver()
        if (switching || persistedSession?.vpnBackend != VpnBackend.WIFI || persistedSession.tunnelName != network) {
            _appsOnCurrentConnection.clear()
        }
        persistActiveSession(
            ActiveVpnSession(
                profileId = profile.id,
                vpnBackend = VpnBackend.WIFI,
                tunnelName = network,
                networkHandle = wifi.networkHandle,
                activatedAtEpochMs = epochTimeProvider(),
                regionCode = profile.regionCode
            )
        )
        return finishWithOptionalLaunch(
            profile = profile,
            targetPackage = targetPackage,
            clearTaskOnLaunch = clearTaskOnLaunch,
            targetLinkUri = targetLinkUri,
            onBeforeLaunch = onBeforeLaunch,
            allowFlagged = allowFlagged,
            vpnReady = true,
            mockResult = mockResult,
            expectedNetworkHandle = wifi.networkHandle
        )
    }

    /** Gets the device onto [network]; returns the warning if that didn't work. */
    private suspend fun joinWifi(
        profile: RegionalProfile,
        switcher: WifiSwitcher,
        network: String,
        needsFront: Boolean
    ): ActivationProgress.Warning? {
        _progress.value = ActivationProgress.InProgress(
            profileId = profile.id,
            message = "Connecting to $network…",
            stage = ActivationStage.VPN
        )
        pendingWifi = network
        if (switcher.join(network)) {
            val joined = awaitVpnWithCountdown(profile, "Connecting to $network…", wifiJoinTimeoutMs) {
                pollWifi { it.isOnlineOver(network) }
            }
            if (joined != null) {
                pendingWifi = null
                return null
            }
            val reason = wifiFailure(network, switcher.state(), "Didn't connect to $network within ${wifiJoinTimeoutMs / 1000} s")
            leaveSwitchedWifi()
            return warn(profile, reason)
        }

        TellyportLog.event("activation: Asking the user to pick the Wi-Fi")
        if (!switcher.openWifiList()) {
            pendingWifi = null
            forgetSwitchIfOver()
            return warn(profile, "Choose $network in Android's Wi-Fi settings, then try again. The app wasn't opened.")
        }
        notifyUser("Choose $network")
        val message = if (needsFront && !canOpenApps()) {
            "Choose $network in the Wi-Fi list, then come back to Tellyport"
        } else {
            "Choose $network in the Wi-Fi list"
        }
        val chosen = awaitVpnWithCountdown(profile, message, wifiChoiceTimeoutMs) {
            // Android won't let Tellyport open the app while its Wi-Fi settings are in front.
            pollWifi { it.isOnlineOver(network) && (!needsFront || canOpenApps()) }
        }
        pendingWifi = null
        if (chosen != null) return null
        forgetSwitchIfOver()
        return warn(profile, wifiFailure(network, switcher.state(), "$network wasn't chosen"))
    }

    /** Why the device isn't using [network], as far as [now] tells; [otherwise] if it doesn't. */
    private fun wifiFailure(network: String, now: WifiState, otherwise: String): String = when {
        now.usesCable -> "This device is using its network cable. Unplug it to use $network. The app wasn't opened."
        now.isNetwork(network) && !now.isOnlineOver(network) -> "$network has no internet, so the app wasn't opened."
        now.networkHandle != null && now.name == null ->
            "Android won't say which Wi-Fi this is, so the app wasn't opened. Turn on Location in Android's settings."
        else -> "$otherwise, so the app wasn't opened."
    }

    private suspend fun awaitWifi(timeoutMs: Long, ready: (WifiState) -> Boolean): WifiState? =
        withTimeoutOrNull(timeoutMs) { pollWifi(ready) }

    /** Asks rather than listens: the network's name isn't in any callback Android sends every app. */
    private suspend fun pollWifi(ready: (WifiState) -> Boolean): WifiState {
        while (true) {
            val now = wifiSwitcher?.state()
            if (now != null && ready(now)) return now
            delay(WIFI_POLL_MS)
        }
    }

    /** Records that Tellyport is moving the device from [before] to [network], so it can go back. */
    private suspend fun rememberSwitch(network: String, before: WifiState) {
        val earlier = switchedWifiProvider()
        // Moving on from a network Tellyport chose: the usual one is still the one before that, and
        // the device may stay on the current one if the next can't be joined.
        val switched = earlier?.takeIf { before.name == null || it.networks.any(before::isNetwork) }
            ?: SwitchedWifi(emptyList(), before.name)
        if (switched.previous?.trim() == network) return
        persistSwitchedWifi(switched.copy(networks = (switched.networks + network).distinct()))
    }

    /** Forgets the switch once the device is on a network Tellyport didn't move it to. */
    private suspend fun forgetSwitchIfOver() {
        if (pendingWifi != null) return
        val switched = switchedWifiProvider() ?: return
        val now = wifiSwitcher?.state() ?: return
        if (now.name != null && switched.networks.none(now::isNetwork)) persistSwitchedWifi(null)
    }

    /** Whether the device is still on a network Tellyport moved it to. When it can't tell, it says yes. */
    private suspend fun isOnSwitchedWifi(): Boolean {
        val switched = switchedWifiProvider() ?: return false
        return isStillOn(switched, wifiSwitcher?.state() ?: return false)
    }

    private fun isStillOn(switched: SwitchedWifi, now: WifiState): Boolean =
        !now.usesCable && now.networkHandle != null && (now.name == null || switched.networks.any(now::isNetwork))

    /**
     * Goes back to the Wi-Fi from before Tellyport changed it. Returns true once the device is off
     * the network Tellyport chose. Without Shizuku only the user can change it: with [askUser],
     * opens the Wi-Fi list for that profile and waits; otherwise leaves it.
     */
    private suspend fun leaveSwitchedWifi(askUser: RegionalProfile? = null): Boolean {
        val switcher = wifiSwitcher ?: return true
        val switched = switchedWifiProvider() ?: return true
        val pending = pendingWifi
        if (pending == null && !isStillOn(switched, switcher.state())) {
            persistSwitchedWifi(null)
            return true
        }
        val previous = switched.previous
        if (previous != null && switcher.join(previous) &&
            awaitWifi(wifiJoinTimeoutMs) { it.isNetwork(previous) && it.isDefault } != null
        ) {
            pendingWifi = null
            persistSwitchedWifi(null)
            return true
        }
        pendingWifi = null
        // Nothing could overtake a join under way. It may still land, so the way back is kept.
        if (pending != null && !isStillOn(switched, switcher.state())) return true
        if (askUser == null || !switcher.openWifiList()) {
            TellyportLog.event("wifi: Still on the profile's network")
            return false
        }
        val message = previous?.let { "Choose $it in the Wi-Fi list" } ?: "Choose your usual Wi-Fi in the Wi-Fi list"
        notifyUser(previous?.let { "Choose $it" } ?: "Choose your usual Wi-Fi")
        val left = awaitVpnWithCountdown(askUser, message, wifiChoiceTimeoutMs) {
            pollWifi { it.isDefault && !isStillOn(switched, it) && canOpenApps() }
        } != null || !isStillOn(switched, switcher.state())
        if (left) persistSwitchedWifi(null)
        return left
    }

    /** Whether [session]'s Wi-Fi is the one in use: the same connection, not only the same name. */
    private suspend fun isWifiSessionLive(session: ActiveVpnSession): Boolean {
        val now = wifiSwitcher?.state() ?: return false
        return now.isDefault &&
            now.networkHandle != null && now.networkHandle == session.networkHandle &&
            // Android can hide the name from an app that isn't in front.
            (now.name == null || session.tunnelName == null || now.isNetwork(session.tunnelName))
    }

    private val isAnyBuiltInWireGuardRunning: Boolean
        get() = builtInWireGuard?.runningServer?.value != null

    private fun isBuiltInRunningFor(session: ActiveVpnSession?): Boolean =
        session != null &&
            session.tunnelName != null &&
            builtInWireGuard?.runningServer?.value == session.tunnelName

    private fun isBuiltInRunningFor(profile: RegionalProfile): Boolean =
        profile.usesBuiltInWireGuard &&
            builtInWireGuard?.runningServer?.value?.let { profile.ownsServer(it) } == true

    /** Whether [session] still describes how the device is connected. */
    private suspend fun isSessionLive(session: ActiveVpnSession?, liveVpn: VpnConnectionState): Boolean =
        if (session?.vpnBackend == VpnBackend.WIFI) {
            !liveVpn.isConnected && isWifiSessionLive(session)
        } else {
            val builtInRunning = if (session?.vpnBackend?.usesBuiltInWireGuard == true) {
                isBuiltInRunningFor(session)
            } else {
                isAnyBuiltInWireGuardRunning
            }
            isPersistedSessionValidForLiveVpn(liveVpn, session, builtInRunning = builtInRunning)
        }

    /**
     * The network changed outside a switch: whether [session] is over. A switched Wi-Fi the device
     * has left is forgotten too, so Tellyport never moves it back from one the user chose.
     */
    suspend fun isSessionOver(session: ActiveVpnSession?): Boolean {
        if (isActivating() || activationMutex.isLocked) return false
        forgetSwitchIfOver()
        return session != null && !isSessionLive(session, refreshLiveVpnState())
    }

    /**
     * Stops Tellyport's own tunnels and broadcasts disconnect to Tailscale (and SOCKS Wrapper
     * when it owns the persisted session), clears the persisted session,
     * and waits up to [teardownWaitTimeoutMs] for `TRANSPORT_VPN` to drop.
     *
     * @return `true` if the VPN dropped within the timeout.
     */
    private suspend fun disconnectLiveVpn(persistedSession: ActiveVpnSession?): Boolean {
        if (embeddedTailscaleBackend?.status?.value?.isVpnRunning == true) {
            embeddedTailscaleBackend.stop()
        }
        if (builtInWireGuard?.runningServer?.value != null) builtInWireGuard.stop()
        vpnController.disconnectAll(
            includeSocksWrapper = persistedSession?.vpnBackend == VpnBackend.SOCKS_WRAPPER ||
                pendingSocksWrapper
        )
        pendingSocksWrapper = false
        rejectedEgress = null
        _appsOnCurrentConnection.clear()
        persistActiveSession(null)

        val dropped = withTimeoutOrNull(teardownWaitTimeoutMs) {
            vpnStateFlow.first { state -> !state.isConnected }
        }
        return dropped != null
    }

    /**
     * Aborts any in-flight activation (regardless of whether started by the UI or
     * AccessibilityService), then stops mock location injection, clears persisted [ActiveVpnSession],
     * and stops every VPN Tellyport started.
     */
    /** The config Tellyport's own tunnel is running, or null when it's off. */
    val builtInRunningConfig: String? get() = builtInWireGuard?.runningConfig

    suspend fun deactivateAll() {
        requests.incrementAndGet()
        cancelActiveActivation()
        activationMutex.withLock { deactivateLocked() }
    }

    /** Snapshot of activation and app-open counters; advances on every switch, teardown, or app open. */
    fun currentRequestToken(): Pair<Long, Long> = requests.get() to appOpenEvents.get()

    /**
     * Turns everything off only if no newer activation, deactivation, or app-open event has
     * occurred since [expectedToken] and [expectedProfileId] is still the active profile.
     * Returns whether teardown ran.
     */
    suspend fun deactivateIfUnchanged(expectedToken: Pair<Long, Long>, expectedProfileId: String): Boolean {
        if (currentRequestToken() != expectedToken) return false
        return activationMutex.withLock {
            if (currentRequestToken() != expectedToken) return@withLock false
            val activeId = persistedSessionProvider()?.profileId
                ?: mockLocationStatusFlow.value.takeIf { it.isActive }?.activeProfileId
            if (activeId != expectedProfileId) return@withLock false
            deactivateLocked()
            true
        }
    }

    /**
     * Undoes a test switch made by the [activate] call numbered [testRequest]: back to [previous],
     * or everything off when nothing was on. Does nothing if anything asked for a switch after the
     * test, such as an app opened meanwhile, so a test never overrides a newer choice.
     */
    suspend fun undoTestSwitch(previous: RegionalProfile?, testRequest: Long): UndoResult {
        if (previous == null) {
            return activationMutex.withLock {
                if (requests.get() != testRequest) return@withLock UndoResult.Superseded
                deactivateLocked()
                UndoResult.Undone
            }
        }
        val myRequest = requests.incrementAndGet()
        return activationMutex.withLock {
            if (myRequest != testRequest + 1 || requests.get() != myRequest) return@withLock UndoResult.Superseded
            val myJob = currentCoroutineContext()[Job]
            synchronized(activeCallLock) {
                activeActivationJob = myJob
                activeActivationProfileId = previous.id
            }
            val result = try {
                activateLocked(
                    profile = previous,
                    targetPackageOverride = null,
                    clearTaskOnLaunch = false,
                    // It was on before the test, flagged or not.
                    allowFlagged = true,
                    onBeforeLaunch = { true }
                )
            } finally {
                synchronized(activeCallLock) {
                    if (activeActivationJob === myJob) {
                        activeActivationJob = null
                        activeActivationProfileId = null
                    }
                }
            }
            when (result) {
                is ActivationProgress.Active -> UndoResult.Undone
                is ActivationProgress.Warning -> UndoResult.Failed(result.message)
                else -> UndoResult.Failed(null)
            }
        }
    }

    /** How [undoTestSwitch] went. */
    sealed interface UndoResult {
        data object Undone : UndoResult
        /** A newer switch came after the test, so it was left alone. */
        data object Superseded : UndoResult
        /** Switching back to the earlier profile didn't work; [message] says why, when known. */
        data class Failed(val message: String?) : UndoResult
    }

    /** Outcome of [detectLocation] for a draft profile in the editor. */
    sealed interface DetectLocationResult {
        /** GeoIP returned coordinates (snapped to a nearby metro when within 60 km). */
        data class Found(val place: ExitPlace) : DetectLocationResult
        /** GeoIP returned only a country code (e.g. Cloudflare trace) with no city coordinates. */
        data class CountryOnly(val countryCode: String) : DetectLocationResult
        /** Connecting or looking up the exit failed; [message] explains why. */
        data class Failed(val message: String, /** Whether it connected first. */ val connected: Boolean = false) : DetectLocationResult
    }

    /**
     * Connects [profile]'s VPN or Wi-Fi (if not already connected), looks up where it comes out
     * via GeoIP, revalidates that the transport stayed up during the lookup, snaps to the nearest
     * metro via [ExitPlaces.placeFor], and reverts to the previously active profile (resolved under
     * [activationMutex] via [resolvePreviousProfile]) or disconnects afterward. Never closes apps,
     * and changes mock location only to turn off a wrong-country profile's along with its VPN.
     */
    suspend fun detectLocation(
        profile: RegionalProfile,
        previousProfile: RegionalProfile? = null,
        resolvePreviousProfile: (String) -> RegionalProfile? = { null }
    ): DetectLocationResult {
        val verifier = egressCountryVerifier
            ?: return DetectLocationResult.Failed("Location lookup isn't available.")
        when (profile.vpnBackend) {
            VpnBackend.UNCONFIGURED, VpnBackend.WG_TUNNEL ->
                return DetectLocationResult.Failed("Choose a VPN or Wi-Fi first.")
            VpnBackend.WIREGUARD -> if (profile.servers.isEmpty()) {
                return DetectLocationResult.Failed("Add a WireGuard server first.")
            }
            VpnBackend.MULLVAD -> if (profile.mullvadLocation.isNullOrBlank()) {
                return DetectLocationResult.Failed("Choose a Mullvad city first.")
            }
            VpnBackend.NORDVPN -> if (profile.nordVpnLocation.isNullOrBlank()) {
                return DetectLocationResult.Failed("Choose a NordVPN city first.")
            }
            VpnBackend.TAILSCALE_EMBEDDED -> if (profile.tunnelName.isNullOrBlank()) {
                return DetectLocationResult.Failed("Choose a Tailscale exit node first.")
            }
            VpnBackend.WIFI -> if (profile.tunnelName.isNullOrBlank()) {
                return DetectLocationResult.Failed("Choose a Wi-Fi network first.")
            }
            VpnBackend.TAILSCALE, VpnBackend.SOCKS_WRAPPER, VpnBackend.NONE -> Unit
        }

        return activationMutex.withLock {
            val liveVpn = refreshLiveVpnState()
            val persisted = persistedSessionProvider()?.takeIf { isSessionLive(it, liveVpn) }
            val priorProfile = persisted?.profileId?.let(resolvePreviousProfile) ?: previousProfile
            // A profile rejected for its country has no session to go back to, but its VPN and location
            // are still on: its location goes off with its VPN.
            val rejectedProfileId = rejectedEgress?.profileId
            val alreadyConnected = when (profile.vpnBackend) {
                VpnBackend.NONE -> !liveVpn.isConnected && !hasSwitchedOrPendingWifi()
                else -> isProfileTransportSatisfied(profile, liveVpn, persisted)
            }

            var startedTemporary = false
            try {
                if (!alreadyConnected) {
                    val inferredRegion = when (profile.vpnBackend) {
                        VpnBackend.MULLVAD -> profile.regionCode.ifBlank {
                            profile.mullvadLocation?.substringBefore('-')?.uppercase()?.let { if (it == "GB") "UK" else it }.orEmpty()
                        }
                        VpnBackend.NORDVPN -> profile.regionCode.ifBlank {
                            profile.nordVpnLocation?.substringBefore('-')?.uppercase()?.let { if (it == "GB") "UK" else it }.orEmpty()
                        }
                        else -> ""
                    }
                    val probeProfile = profile.copy(
                        id = DETECT_LOCATION_PROFILE_ID,
                        name = profile.name.ifBlank { profile.vpnBackend.displayName },
                        regionCode = inferredRegion,
                        setLocation = false,
                        autoLaunchApp = false
                    )
                    startedTemporary = true
                    probedProfileId = profile.id
                    preserveMockLocationDuringProbe = true
                    skipEgressCheckDuringProbe = true
                    val activation = activateLocked(
                        profile = probeProfile,
                        targetPackageOverride = "",
                        clearTaskOnLaunch = false,
                        allowLocalBypass = false,
                        closeIncompatibleApps = false,
                        onBeforeLaunch = { true }
                    )
                    if (activation !is ActivationProgress.Active) {
                        return@withLock DetectLocationResult.Failed(
                            "Couldn't connect to ${profile.vpnBackend.displayName} — use Find city."
                        )
                    }
                }

                // Capture probed transport identity before GeoIP so a tunnel drop or network switch
                // mid-lookup cannot attribute the home connection's coordinates to a VPN profile.
                val preLookupVpn = refreshLiveVpnState()
                val preLookupServer = if (profile.usesBuiltInWireGuard) builtInWireGuard?.runningServer?.value else null
                val preLookupWifi = if (profile.vpnBackend == VpnBackend.WIFI) wifiSwitcher?.state() else null

                val exit = verifier.lookupExit()
                    ?: return@withLock DetectLocationResult.Failed("Couldn't detect the location — use Find city.", connected = true)
                if (exit.isInTwoCountries) {
                    return@withLock DetectLocationResult.Failed("This connection comes out in two countries. Use Find city.", connected = true)
                }

                val postLookupVpn = refreshLiveVpnState()
                val transportStillMatches = when (profile.vpnBackend) {
                    VpnBackend.NONE -> !postLookupVpn.isConnected && !hasSwitchedOrPendingWifi()
                    VpnBackend.WIFI -> {
                        val postWifi = wifiSwitcher?.state()
                        val handleUnchanged = preLookupWifi?.networkHandle == null ||
                            postWifi?.networkHandle == preLookupWifi.networkHandle
                        !postLookupVpn.isConnected &&
                            (preLookupWifi == null || (postWifi?.name == preLookupWifi.name && handleUnchanged))
                    }
                    else -> {
                        val handleUnchanged = preLookupVpn.networkHandle == null ||
                            postLookupVpn.networkHandle == preLookupVpn.networkHandle
                        val serverUnchanged = !profile.usesBuiltInWireGuard ||
                            builtInWireGuard?.runningServer?.value == preLookupServer
                        postLookupVpn.isConnected && handleUnchanged && serverUnchanged
                    }
                }
                if (!transportStillMatches) {
                    return@withLock DetectLocationResult.Failed(
                        "The connection changed during detection — try again or use Find city."
                    )
                }

                val place = ExitPlaces.placeFor(exit)
                val testedName = if (profile.usesBuiltInWireGuard) preLookupServer else profile.tunnelName
                exit.countryCode?.let(EgressCountryVerifier::displayCountryCode)?.let { noteWorked(profile, testedName, exit, it) }
                if (place != null) {
                    DetectLocationResult.Found(place)
                } else {
                    val code = exit.countryCode?.let(EgressCountryVerifier::displayCountryCode)
                    if (code != null) {
                        DetectLocationResult.CountryOnly(code)
                    } else {
                        DetectLocationResult.Failed("Couldn't detect the location — use Find city.")
                    }
                }
            } finally {
                // Re-enable country verification before reverting so a previously rejected profile
                // cannot be restored without re-checking its egress country.
                skipEgressCheckDuringProbe = false
                probedProfileId = null
                try {
                    if (startedTemporary) {
                        withContext(NonCancellable) {
                            if (priorProfile != null) {
                                activateLocked(
                                    profile = priorProfile.copy(autoLaunchApp = false),
                                    targetPackageOverride = "",
                                    clearTaskOnLaunch = false,
                                    allowLocalBypass = false,
                                    closeIncompatibleApps = false,
                                    onBeforeLaunch = { true }
                                )
                            } else {
                                deactivateLocked(
                                    stopMock = rejectedProfileId != null &&
                                        mockLocationStatusFlow.value.activeProfileId == rejectedProfileId
                                )
                            }
                        }
                    }
                } finally {
                    preserveMockLocationDuringProbe = false
                }
            }
        }
    }

    private suspend fun deactivateLocked(stopMock: Boolean = true, publishIdle: Boolean = true) {
        run {
            if (stopMock) stopMockLocation()
            if (embeddedTailscaleBackend?.status?.value?.isVpnRunning == true) {
                embeddedTailscaleBackend.stop()
            }
            if (builtInWireGuard?.runningServer?.value != null) builtInWireGuard.stop()
            refreshLiveVpnState().let { }
            val persisted = persistedSessionProvider()
            vpnController.disconnectAll(
                includeSocksWrapper = persisted?.vpnBackend == VpnBackend.SOCKS_WRAPPER ||
                    pendingSocksWrapper
            )
            pendingSocksWrapper = false
            rejectedEgress = null
            _appsOnCurrentConnection.clear()
            persistActiveSession(null)
            if (publishIdle) _progress.value = ActivationProgress.Idle
            if (!leaveSwitchedWifi()) {
                notifyUser(
                    switchedWifiProvider()?.previous
                        ?.let { "You're still on this profile's Wi-Fi. Choose $it in Android's settings to go back." }
                        ?: "You're still on this profile's Wi-Fi. Choose your usual one in Android's settings."
                )
            }
            if (stopMock) restoreSwitchedTimeZone()
        }
    }

    /**
     * Clears persisted session state when [VpnNetworkMonitor] observes `TRANSPORT_VPN` lost.
     */
    suspend fun onVpnTransportLost() {
        rejectedEgress = null
        _appsOnCurrentConnection.clear()
        persistActiveSession(null)
    }

    private suspend fun ensureMockLocationRunning(profile: RegionalProfile): MockWaitResult {
        if (preserveMockLocationDuringProbe) return MockWaitResult.Ready
        if (!profile.setLocation) return stopMockLocationIfRunning(profile)
        if (isMockLocationAlreadyRunningFor(mockLocationStatusFlow.value, profile)) {
            return MockWaitResult.Ready
        }
        val sessionId = nextSessionId()
        _progress.value = ActivationProgress.InProgress(
            profileId = profile.id,
            message = "Setting the location to ${profile.name}…",
            stage = ActivationStage.LOCATION
        )
        startMockLocationTracked(profile, sessionId)
        return waitForMockLocationFix(profile, sessionId)
    }

    /**
     * Turns off the mock location this switch started, so a failed switch never leaves spoofed
     * coordinates active with no matching VPN or Wi-Fi behind them.
     */
    private suspend fun stopStartedMockLocation(profile: RegionalProfile) {
        if (profile.setLocation) stopMockLocationIfRunning(profile, reason = "failed")
    }

    /**
     * A profile that leaves the location alone stops any other profile's mock location, and waits
     * until the service confirms its providers are gone (it marks itself inactive only after
     * removing them), so an app never opens while the old location is still set.
     */
    private suspend fun stopMockLocationIfRunning(
        profile: RegionalProfile,
        reason: String = "uses the real location"
    ): MockWaitResult {
        if (preserveMockLocationDuringProbe) return MockWaitResult.Ready
        val status = mockLocationStatusFlow.value
        // A start sent earlier (say, by an activation this one replaced) may still be registering
        // its providers without showing as active yet, so it gets stopped too.
        val pending = pendingMockStart.get()
        if (!status.isActive && !mockStartMayBePending(status, pending)) return MockWaitResult.Ready
        TellyportLog.event("activation: %s %s; stopping mock location", safe(profile.id), safe(reason))
        _progress.value = ActivationProgress.InProgress(
            profileId = profile.id,
            message = "Turning off the mock location…",
            stage = ActivationStage.LOCATION
        )
        val stopRequestId = nextSessionId()
        stopMockLocationConfirmed(stopRequestId)
        val stopped = withTimeoutOrNull(mockLocationWaitTimeoutMs) {
            mockLocationStatusFlow.first { isStopConfirmed(it, stopRequestId) }
        }
        if (stopped != null) pendingMockStart.compareAndSet(pending, 0L)
        if (stopped == null) {
            TellyportLog.warning("activation: Mock location didn't stop within %d s", mockLocationWaitTimeoutMs / 1000)
            return MockWaitResult.Failed(
                "The mock location didn't turn off within ${mockLocationWaitTimeoutMs / 1000} s."
            )
        }
        return MockWaitResult.Ready
    }

    /** A start was sent that has neither shown as active nor failed, and no stop confirmed since. */
    private fun mockStartMayBePending(
        status: MockLocationStatus,
        pending: Long = pendingMockStart.get()
    ): Boolean = pending != 0L && status.sessionId != pending && status.failedSessionId != pending

    private fun startMockLocationTracked(profile: RegionalProfile, sessionId: Long) {
        pendingMockStart.set(sessionId)
        startMockLocation(profile, sessionId)
    }

    private sealed class MockWaitResult {
        data object Ready : MockWaitResult()
        data class Failed(val reason: String) : MockWaitResult()
    }

    private suspend fun waitForMockLocationFix(
        profile: RegionalProfile,
        sessionId: Long
    ): MockWaitResult {
        if (preserveMockLocationDuringProbe) return MockWaitResult.Ready
        val current = mockLocationStatusFlow.value
        if (isMockFixReady(current, profile.id, sessionId)) {
            return MockWaitResult.Ready
        }
        if (isMockStartupFailed(current, sessionId)) {
            return MockWaitResult.Failed(
                current.errorMessage ?: "Mock location service failed to start for ${profile.name}."
            )
        }

        _progress.value = ActivationProgress.InProgress(
            profileId = profile.id,
            message = "Waiting for the location to take…",
            stage = ActivationStage.LOCATION
        )

        val observed = withTimeoutOrNull(mockLocationWaitTimeoutMs) {
            mockLocationStatusFlow.first { status ->
                isMockFixReady(status, profile.id, sessionId) ||
                    isMockStartupFailed(status, sessionId)
            }
        }

        return when {
            observed == null -> MockWaitResult.Failed(
                "Mock location service did not inject a fix for ${profile.name} within ${mockLocationWaitTimeoutMs / 1000}s."
            )
            isMockFixReady(observed, profile.id, sessionId) -> MockWaitResult.Ready
            else -> MockWaitResult.Failed(
                observed.errorMessage ?: "Mock location service failed to start for ${profile.name}."
            )
        }
    }

    /**
     * Completes an app launch on the direct (non-VPN) connection when it is already in [profile]'s
     * country: ensures any active mock location is stopped, confirms no VPN or switched Wi-Fi came
     * back up, clears any saved session, and launches [targetPackage] without starting a VPN.
     */
    private suspend fun finishOnLocalConnection(
        profile: RegionalProfile,
        targetPackage: String,
        clearTaskOnLaunch: Boolean,
        targetLinkUri: String? = null,
        expectedDirectNetworkHandle: Long? = null,
        onBeforeLaunch: () -> Boolean
    ): ActivationProgress {
        TellyportLog.event("activation: Local connection already matches profile country; bypassing VPN and mock location")
        val stopResult = stopMockLocationIfRunning(profile, reason = "uses the local connection")
        if (stopResult is MockWaitResult.Failed) {
            val warning = ActivationProgress.Warning(
                profileId = profile.id,
                message = "${stopResult.reason} The app wasn't opened."
            )
            _progress.value = warning
            return warning
        }
        val postStopHandle = currentDirectNetworkHandle()
        if (refreshLiveVpnState().isConnected ||
            hasSwitchedOrPendingWifi() ||
            (expectedDirectNetworkHandle != null && postStopHandle != expectedDirectNetworkHandle)
        ) {
            return warn(profile, "The connection changed during the check, so the app wasn't opened.")
        }
        persistActiveSession(null)
        if (rejectedEgress?.profileId == profile.id) {
            rejectedEgress = null
        }

        val restoreAttempt = restoreSwitchedTimeZone()
        val refreshedLocation = refreshLocationIfEnabled(profile)
        if (restoreAttempt != TimeZoneAttempt.NOT_ATTEMPTED || refreshedLocation) {
            val postRefreshHandle = currentDirectNetworkHandle()
            if (refreshLiveVpnState().isConnected ||
                hasSwitchedOrPendingWifi() ||
                mockLocationStatusFlow.value.isActive ||
                (expectedDirectNetworkHandle != null && postRefreshHandle != expectedDirectNetworkHandle)
            ) {
                return warn(profile, "The connection changed while updating location, so the app wasn't opened.")
            }
        }

        var launchWarning: String? = null
        val launching = targetPackage.isNotEmpty() && onBeforeLaunch()
        if (launching) {
            _progress.value = ActivationProgress.InProgress(
                profileId = profile.id,
                message = "Opening ${ProfilePresets.friendlyAppName(targetPackage) ?: "the app"}…",
                stage = ActivationStage.APP
            )
            val launched = vpnController.launchApp(targetPackage, clearTask = clearTaskOnLaunch, linkUri = targetLinkUri)
            if (!launched) {
                launchWarning = "${ProfilePresets.friendlyAppName(targetPackage) ?: "The app"} isn't installed."
            } else {
                noteAppOpened(targetPackage)
            }
        }

        val finalState = if (launchWarning != null) {
            ActivationProgress.Warning(
                profileId = profile.id,
                message = "Using local connection. $launchWarning"
            )
        } else {
            ActivationProgress.Active(
                profileId = profile.id,
                summary = buildString {
                    append("Using local connection")
                    if (launching) {
                        append(" • Opened ${ProfilePresets.friendlyAppName(targetPackage) ?: "the app"}")
                    }
                }
            )
        }
        _progress.value = finalState
        return finalState
    }

    private suspend fun finishWithOptionalLaunch(
        profile: RegionalProfile,
        targetPackage: String,
        clearTaskOnLaunch: Boolean,
        targetLinkUri: String? = null,
        onBeforeLaunch: () -> Boolean,
        allowFlagged: Boolean = false,
        vpnReady: Boolean,
        mockResult: MockWaitResult,
        expectedNetworkHandle: Long? = null,
        vpnWaitMs: Long = vpnWaitTimeoutMs,
        onSkipBadServer: (suspend () -> ActivationProgress)? = null,
        onSkipWrongCountryServer: (suspend () -> ActivationProgress)? = null,
        onFallbackToVerifiedServer: (suspend () -> ActivationProgress)? = null,
        triedOtherServers: Boolean = false
    ): ActivationProgress {
        if (!vpnReady) {
            stopStartedMockLocation(profile)
            val message = when {
                profile.vpnBackend == VpnBackend.NONE ->
                    "A VPN is still connected, so ${profile.name} can't go without one. The app wasn't opened."
                mockResult is MockWaitResult.Failed ->
                    "${profile.vpnBackend.displayName} didn't connect, and ${mockResult.reason} The app wasn't opened."
                else ->
                    "${profile.vpnBackend.displayName} didn't connect within ${vpnWaitMs / 1000} s, so the app wasn't opened."
            }
            return warn(profile, message)
        }

        if (mockResult is MockWaitResult.Failed) {
            val warning = ActivationProgress.Warning(
                profileId = profile.id,
                message = "${mockResult.reason} The app wasn't opened."
            )
            _progress.value = warning
            return warning
        }

        val onWifi = profile.vpnBackend == VpnBackend.WIFI
        val connection = if (onWifi) "Wi-Fi" else "VPN"
        if (!skipEgressCheckDuringProbe &&
            profile.vpnBackend != VpnBackend.NONE &&
            egressCountryVerifier != null &&
            verifyEgressCountryProvider()
        ) {
            // Mark verification incomplete BEFORE suspending so a cancelled lookup cannot leave
            // isProfileCurrentlySatisfied() returning true for a superseding app on the same profile.
            rejectedEgress = RejectedEgress(
                profileId = profile.id,
                networkHandle = expectedNetworkHandle
            )
            _progress.value = ActivationProgress.InProgress(
                profileId = profile.id,
                message = if (onWifi) "Checking the Wi-Fi's country…" else "Checking the VPN's country…",
                stage = ActivationStage.COUNTRY
            )
            var countryChecked = false
            var exit: tv.tellyport.data.VpnExit? = null
            // The country a lookup saw it come out in, and the rest it said.
            var answeredFrom: Pair<String, VpnExit?>? = null
            when (val egress = egressCountryVerifier.verify(profile.regionCode)) {
                is EgressCountryResult.Mismatch -> {
                    // The connection works, if from somewhere unexpected; not when it's in two countries.
                    // A tunnel that went during the lookup would make this the home connection's answer.
                    val sameTunnel = refreshLiveVpnState().let { it.isConnected && it.networkHandle == expectedNetworkHandle }
                    if (sameTunnel && egress.exit?.isInTwoCountries != true) {
                        noteWorked(profile, persistedSessionProvider()?.takeIf { it.profileId == profile.id }?.tunnelName, egress.exit, egress.actualCountry)
                    }
                    if (onSkipWrongCountryServer != null && (sameTunnel || expectedNetworkHandle == null)) {
                        TellyportLog.warning("activation: Server exited in wrong country; trying another")
                        return onSkipWrongCountryServer()
                    }
                    if (onFallbackToVerifiedServer != null) {
                        TellyportLog.warning("activation: Spare server exited in wrong country; returning to verified server")
                        return onFallbackToVerifiedServer()
                    }
                    return skipLaunchAfterCountryCheck(
                        profile,
                        "The $connection is in ${egress.actualCountry}, not ${egress.expectedCountry}, so the app wasn't opened.",
                        exit = egress.exit,
                        networkHandle = expectedNetworkHandle
                    )
                }
                is EgressCountryResult.Unavailable -> {
                    val block = blockOnFailedCountryCheckProvider()
                    // The reason is one of EgressCountryVerifier's fixed phrases.
                    TellyportLog.warning(
                        "activation: Egress country verification unavailable (%s); %s",
                        safe(egress.reason),
                        safe(if (block) "launch skipped, as set" else "proceeding with launch")
                    )
                    if (block) {
                        if (onFallbackToVerifiedServer != null) {
                            TellyportLog.warning("activation: Spare server country check unavailable; returning to verified server")
                            return onFallbackToVerifiedServer()
                        }
                        return skipLaunchAfterCountryCheck(
                            profile,
                            "Couldn't check the $connection's country, so the app wasn't opened."
                        )
                    }
                }
                is EgressCountryResult.Matched -> {
                    countryChecked = true
                    exit = egress.exit
                    answeredFrom = egress.actualCountry to egress.exit
                }
                EgressCountryResult.Skipped -> countryChecked = true
            }

            // Revalidate live VPN after the network lookup so a tunnel that dropped or was
            // replaced during the HTTP request is never launched through.
            val postLookupVpn = refreshLiveVpnState()
            val handleMatches = expectedNetworkHandle == null ||
                postLookupVpn.networkHandle == null ||
                postLookupVpn.networkHandle == expectedNetworkHandle
            val stillConnected = if (onWifi) {
                !postLookupVpn.isConnected && persistedSessionProvider()?.let { isWifiSessionLive(it) } == true
            } else {
                val builtInRunning = if (profile.usesBuiltInWireGuard) isBuiltInRunningFor(profile) else isAnyBuiltInWireGuardRunning
                postLookupVpn.isConnected &&
                    isLiveVpnCompatibleWithProfile(postLookupVpn, profile, builtInRunning = builtInRunning) &&
                    handleMatches
            }
            if (!stillConnected) {
                persistActiveSession(null)
                stopStartedMockLocation(profile)
                return warn(profile, "The $connection changed during the check, so the app wasn't opened.")
            }

            answeredFrom?.let { (country, seen) ->
                noteWorked(profile, persistedSessionProvider()?.takeIf { it.profileId == profile.id }?.tunnelName, seen, country)
            }
            if (countryChecked) {
                persistedSessionProvider()?.takeIf { it.profileId == profile.id }?.let {
                    persistActiveSession(it.copy(countryChecked = true, exit = exit))
                }
            }
            rejectedEgress = null

            var flaggedNotice: String? = null
            if (exit != null) {
                val skipReputation = skipReputationPolicyProvider().shouldSkip(exit.reputation)
                val skipStreaming = skipStreamingPolicyProvider().shouldSkip(exit.streaming)
                val accepted = allowFlagged ||
                    (expectedNetworkHandle != null && expectedNetworkHandle == acceptedFlaggedHandle)
                if (skipReputation || skipStreaming) {
                    val reason = when {
                        skipReputation && skipStreaming -> "poor reputation and streaming"
                        skipReputation -> "poor reputation"
                        else -> "streaming"
                    }
                    if (accepted) {
                        TellyportLog.event("activation: Keeping a server flagged for %s, as the user chose", safe(reason))
                    } else {
                        if (onSkipBadServer != null) {
                            TellyportLog.event("activation: Skipping server flagged for %s; trying another", safe(reason))
                            return onSkipBadServer()
                        }
                        val flagged = if (triedOtherServers) {
                            "All the servers tried for ${profile.name} are flagged for $reason"
                        } else {
                            "${profile.name}'s $connection is flagged for $reason"
                        }
                        if (targetPackage.isNotEmpty()) {
                            TellyportLog.event("activation: No unflagged servers left for %s; not opening the app", safe(reason))
                            return stopOnFlaggedServer(profile, flagged, targetPackage, targetLinkUri)
                        }
                        // Turned on by itself: there's no app to keep closed.
                        TellyportLog.event("activation: No unflagged servers left for %s; no app to open, so staying on", safe(reason))
                        flaggedNotice = "$flagged, so some apps may not work."
                    }
                    acceptedFlaggedHandle = expectedNetworkHandle
                }
            }
            var dnsLeakWarning: DnsLeakWarning? = null
            if (!onWifi) {
                val detected = postLookupVpn.dnsLeakWarning
                if (detected != null) {
                    TellyportLog.warning("activation: Possible DNS leak detected (%s)", safe(detected.name))
                    val shouldNotify = detected != DnsLeakWarning.PRIVATE_DNS_ACTIVE ||
                        notifiedPrivateDnsLeak.compareAndSet(false, true)
                    if (shouldNotify) {
                        dnsLeakWarning = detected
                    }
                }
            }
            val postCheckNotice = listOfNotNull(dnsLeakWarning?.userMessage, flaggedNotice)
                .joinToString(" ")
                .ifEmpty { null }
            if (postCheckNotice != null) {
                notifyUser(postCheckNotice)
            }
            return completeLaunch(
                profile = profile,
                targetPackage = targetPackage,
                clearTaskOnLaunch = clearTaskOnLaunch,
                targetLinkUri = targetLinkUri,
                onBeforeLaunch = onBeforeLaunch,
                postCheckNotice = postCheckNotice,
                expectedNetworkHandle = expectedNetworkHandle
            )
        } else if (rejectedEgress?.profileId == profile.id) {
            // The user turned the check off after a mismatch. Launching with the rejection still
            // held would leave the profile unsatisfied, so the app would be intercepted in a loop.
            rejectedEgress = null
        }

        return completeLaunch(
            profile = profile,
            targetPackage = targetPackage,
            clearTaskOnLaunch = clearTaskOnLaunch,
            targetLinkUri = targetLinkUri,
            onBeforeLaunch = onBeforeLaunch,
            postCheckNotice = null,
            expectedNetworkHandle = expectedNetworkHandle
        )
    }

    /**
     * Turns [profile] off again instead of opening [targetPackage], as every server it could try is
     * [flagged], and offers to open it all the same.
     */
    private suspend fun stopOnFlaggedServer(
        profile: RegionalProfile,
        flagged: String,
        targetPackage: String,
        targetLinkUri: String?
    ): ActivationProgress.Warning {
        _progress.value = ActivationProgress.InProgress(
            profileId = profile.id,
            message = "Disconnecting…",
            stage = ActivationStage.COUNTRY
        )
        deactivateLocked(publishIdle = false)
        val dropped = withTimeoutOrNull(teardownWaitTimeoutMs) { vpnStateFlow.first { !it.isConnected } } != null
        if (!dropped) TellyportLog.warning("activation: The VPN is still on after a flagged server")
        val warning = ActivationProgress.Warning(
            profileId = profile.id,
            message = "$flagged, so ${ProfilePresets.friendlyAppName(targetPackage) ?: "the app"} wasn't opened.",
            openAnyway = OpenAnyway(profile.id, targetPackage, targetLinkUri)
        )
        _progress.value = warning
        return warning
    }

    private suspend fun refreshLocationIfEnabled(profile: RegionalProfile): Boolean {
        if (preserveMockLocationDuringProbe || !requestLocationAfterConnectProvider()) return false
        _progress.value = ActivationProgress.InProgress(
            profileId = profile.id,
            message = "Updating location…",
            stage = ActivationStage.LOCATION
        )
        requestSystemLocation()
        return true
    }

    private enum class TimeZoneAttempt { NOT_ATTEMPTED, APPLIED, FAILED }

    private suspend fun applyProfileTimeZoneIfEnabled(profile: RegionalProfile): TimeZoneAttempt {
        if (preserveMockLocationDuringProbe || !setTimeZoneWithShizukuProvider()) {
            return TimeZoneAttempt.NOT_ATTEMPTED
        }
        val switcher = timeZoneSwitcher ?: return TimeZoneAttempt.NOT_ATTEMPTED
        val targetZone = tv.tellyport.location.ProfileTimeZoneResolver.resolve(profile)
            ?: return TimeZoneAttempt.NOT_ATTEMPTED
        val currentZone = switcher.currentTimeZoneId()
        if (currentZone == targetZone) return TimeZoneAttempt.NOT_ATTEMPTED
        val savedOriginal = switchedTimeZoneProvider()
        // Persist recovery state BEFORE the cancellable Shizuku call so a cancellation mid-IPC
        // cannot strand the device in the foreign zone without a saved original to restore.
        if (savedOriginal == null) {
            persistSwitchedTimeZone(currentZone)
        }
        val applied = switcher.setTimeZone(targetZone)
        if (applied) {
            if (savedOriginal == targetZone) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    persistSwitchedTimeZone(null)
                }
            }
            return TimeZoneAttempt.APPLIED
        }
        if (savedOriginal == null) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                persistSwitchedTimeZone(null)
            }
        }
        notifyUser(TIME_ZONE_SET_FAILED_NOTICE)
        return TimeZoneAttempt.FAILED
    }

    /**
     * Restores a persisted pre-switch time zone when no profile session or mock location is active
     * (for example after a device reboot), leaving the saved zone intact if restoration fails or a
     * profile is still active.
     */
    suspend fun reconcileSwitchedTimeZoneIfIdle(): Boolean = activationMutex.withLock {
        val persisted = persistedSessionProvider()
        val sessionActive = persisted != null && isSessionLive(persisted, refreshLiveVpnState())
        if (sessionActive || mockLocationStatusFlow.value.isActive) {
            return@withLock false
        }
        restoreSwitchedTimeZone(notifyOnFailure = false) == TimeZoneAttempt.APPLIED
    }

    private suspend fun restoreSwitchedTimeZone(notifyOnFailure: Boolean = true): TimeZoneAttempt {
        if (preserveMockLocationDuringProbe) return TimeZoneAttempt.NOT_ATTEMPTED
        val original = switchedTimeZoneProvider() ?: return TimeZoneAttempt.NOT_ATTEMPTED
        val switcher = timeZoneSwitcher
        if (switcher == null) {
            persistSwitchedTimeZone(null)
            return TimeZoneAttempt.NOT_ATTEMPTED
        }
        if (switcher.currentTimeZoneId() == original) {
            persistSwitchedTimeZone(null)
            return TimeZoneAttempt.NOT_ATTEMPTED
        }
        val restored = switcher.setTimeZone(original)
        if (restored) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                persistSwitchedTimeZone(null)
            }
            return TimeZoneAttempt.APPLIED
        }
        if (notifyOnFailure) {
            notifyUser(TIME_ZONE_RESTORE_FAILED_NOTICE)
        }
        return TimeZoneAttempt.FAILED
    }

    private suspend fun completeLaunch(
        profile: RegionalProfile,
        targetPackage: String,
        clearTaskOnLaunch: Boolean,
        targetLinkUri: String?,
        onBeforeLaunch: () -> Boolean,
        postCheckNotice: String?,
        expectedNetworkHandle: Long? = null
    ): ActivationProgress {
        val preRefreshMockSessionId = mockLocationStatusFlow.value.sessionId
        val refreshedLocation = refreshLocationIfEnabled(profile)
        val timeZoneAttempt = applyProfileTimeZoneIfEnabled(profile)
        if (refreshedLocation || timeZoneAttempt != TimeZoneAttempt.NOT_ATTEMPTED) {
            val postRefreshVpn = refreshLiveVpnState()
            val connectionStillValid = when (profile.vpnBackend) {
                VpnBackend.NONE -> !postRefreshVpn.isConnected && !hasSwitchedOrPendingWifi()
                VpnBackend.WIFI -> !postRefreshVpn.isConnected &&
                    persistedSessionProvider()?.let { isWifiSessionLive(it) } == true
                else -> {
                    val handleMatches = expectedNetworkHandle == null ||
                        postRefreshVpn.networkHandle == null ||
                        postRefreshVpn.networkHandle == expectedNetworkHandle
                    val builtInRunning = if (profile.usesBuiltInWireGuard) {
                        isBuiltInRunningFor(profile)
                    } else {
                        isAnyBuiltInWireGuardRunning
                    }
                    postRefreshVpn.isConnected &&
                        isLiveVpnCompatibleWithProfile(postRefreshVpn, profile, builtInRunning = builtInRunning) &&
                        handleMatches
                }
            }
            if (!connectionStillValid) {
                val connection = when (profile.vpnBackend) {
                    VpnBackend.WIFI -> "Wi-Fi"
                    VpnBackend.NONE -> "connection"
                    else -> "VPN"
                }
                persistActiveSession(null)
                stopStartedMockLocation(profile)
                restoreSwitchedTimeZone()
                return warn(profile, "The $connection changed while updating location, so the app wasn't opened.")
            }
            if (profile.setLocation && !isMockFixReady(mockLocationStatusFlow.value, profile.id, preRefreshMockSessionId)) {
                restoreSwitchedTimeZone()
                return warn(profile, "The mock location stopped before the app opened.")
            }
            if (!profile.setLocation && mockLocationStatusFlow.value.isActive) {
                restoreSwitchedTimeZone()
                return warn(profile, "The mock location turned back on before the app opened.")
            }
        }
        val effectiveNotice = listOfNotNull(
            postCheckNotice,
            TIME_ZONE_SET_FAILED_NOTICE.takeIf { timeZoneAttempt == TimeZoneAttempt.FAILED }
        ).joinToString(" ").ifEmpty { null }
        var launchWarning: String? = null
        val launching = targetPackage.isNotEmpty() && onBeforeLaunch()
        if (launching) {
            _progress.value = ActivationProgress.InProgress(
                profileId = profile.id,
                message = "Opening ${ProfilePresets.friendlyAppName(targetPackage) ?: "the app"}…",
                stage = ActivationStage.APP
            )
            val launched = vpnController.launchApp(targetPackage, clearTask = clearTaskOnLaunch, linkUri = targetLinkUri)
            if (!launched) {
                launchWarning = "${ProfilePresets.friendlyAppName(targetPackage) ?: "The app"} isn't installed."
            } else {
                noteAppOpened(targetPackage)
            }
        }

        val finalState = if (launchWarning != null) {
            ActivationProgress.Warning(
                profileId = profile.id,
                message = "${profile.name} is on. $launchWarning"
            )
        } else {
            ActivationProgress.Active(
                profileId = profile.id,
                summary = buildString {
                    append("${profile.name} is on")
                    if (profile.vpnBackend != VpnBackend.NONE) {
                        append(" • ${profile.vpnBackend.displayName}")
                    }
                    if (launching) {
                        append(" • Opened ${ProfilePresets.friendlyAppName(targetPackage) ?: "the app"}")
                    }
                },
                notice = effectiveNotice
            )
        }

        _progress.value = finalState
        return finalState
    }

    companion object {
        /** Not a country code, so no profile matches it. */
        private const val TWO_COUNTRIES = "two countries"

        const val DEFAULT_TEARDOWN_WAIT_TIMEOUT_MS: Long = 4_000L
        const val DEFAULT_VPN_WAIT_TIMEOUT_MS: Long = 8_000L
        const val DEFAULT_COLD_START_VPN_WAIT_TIMEOUT_MS: Long = 20_000L
        const val COLD_START_WINDOW_MS: Long = 5 * 60_000L
        /**
         * How long a WireGuard server gets to answer once its tunnel is up.
         *
         * `GoBackend` calls `wgTurnOn` before `VpnService.protect`, so an immediate keepalive
         * handshake can be dropped before the UDP socket is protected; `wireguard-go` then waits
         * `RekeyTimeout` (5 s + up to 333 ms jitter) before retransmitting, so 10 s guarantees at
         * least one full rekey retry plus transcontinental RTT.
         */
        const val DEFAULT_HANDSHAKE_TIMEOUT_MS: Long = 10_000L
        const val DEFAULT_HANDSHAKE_POLL_MS: Long = 250L
        /** How many of a profile's servers one switch tries before giving up. */
        const val MAX_SERVER_TRIES = 3
        /** How many times a single switch may automatically skip a server whose IP trips the skip policy. */
        const val MAX_REPUTATION_SKIPS = 2
        /** How many times a single switch may automatically skip a server that exits in the wrong country. */
        const val MAX_WRONG_COUNTRY_SKIPS = 2
        const val DEFAULT_STABILIZATION_DELAY_MS: Long = 500L
        const val DEFAULT_MOCK_LOCATION_WAIT_TIMEOUT_MS: Long = 5_000L
        /** Leaving one network, joining another and getting an address takes a TV several seconds. */
        const val DEFAULT_WIFI_JOIN_TIMEOUT_MS: Long = 30_000L
        /** Long enough to find a network in Android's list with a remote, and type its password. */
        const val DEFAULT_WIFI_CHOICE_TIMEOUT_MS: Long = 180_000L
        private const val WIFI_SETTLE_TIMEOUT_MS: Long = 5_000L
        private const val WIFI_POLL_MS: Long = 500L

        /**
         * Verifies that a persisted [ActiveVpnSession] still matches the currently active
         * `TRANSPORT_VPN` network:
         * - Rejects when disconnected.
         * - Rejects explicit backend mismatches (e.g., live Tailscale `100.64.0.0/10` vs persisted WG,
         *   or persisted Tailscale when live VPN has non-Tailscale IPv4 addresses).
         * - Rejects when the live `networkHandle` differs from the persisted `networkHandle`, or
         *   when a non-Tailscale persisted session has no verifiable `networkHandle`.
         */
        fun isPersistedSessionValidForLiveVpn(
            liveVpn: VpnConnectionState,
            persisted: ActiveVpnSession?,
            builtInRunning: Boolean = false
        ): Boolean {
            if (persisted == null || !liveVpn.isConnected) return false

            val builtInOwned = builtInRunning && persisted.vpnBackend.usesBuiltInWireGuard
            // Live LinkProperties explicitly identifies Tailscale -> reject non-Tailscale sessions
            // unless Tellyport's own built-in WireGuard tunnel (e.g. Windscribe on 100.64.0.0/10) is up.
            if (liveVpn.inferredBackend == InferredVpnBackend.TAILSCALE &&
                persisted.vpnBackend != VpnBackend.TAILSCALE &&
                persisted.vpnBackend != VpnBackend.TAILSCALE_EMBEDDED &&
                !builtInOwned
            ) {
                return false
            }

            // Persisted Tailscale session while Tellyport's own built-in WireGuard engine is running.
            if (persisted.vpnBackend == VpnBackend.TAILSCALE && builtInRunning) {
                return false
            }

            // Persisted Tailscale session while live VPN is non-Tailscale with observed IPv4 addresses.
            if (persisted.vpnBackend == VpnBackend.TAILSCALE &&
                liveVpn.inferredBackend == InferredVpnBackend.UNKNOWN_EXTERNAL &&
                liveVpn.ipv4Addresses.isNotEmpty()
            ) {
                return false
            }

            val persistedHandle = persisted.networkHandle
            val liveHandle = liveVpn.networkHandle
            if (persistedHandle != null && liveHandle != null && persistedHandle != liveHandle) {
                return false
            }

            // Require a verifiable networkHandle for non-Tailscale backends so an unattributed
            // external VPN cannot falsely satisfy a persisted WG/SOCKS session without handle proof.
            if (persisted.vpnBackend != VpnBackend.TAILSCALE &&
                (persistedHandle == null || liveHandle == null)
            ) {
                return false
            }

            return true
        }

        private const val DETECT_LOCATION_PROFILE_ID = "__detect_location__"
        internal const val TIME_ZONE_SET_FAILED_NOTICE = "Couldn't set the time zone with Shizuku."
        internal const val TIME_ZONE_RESTORE_FAILED_NOTICE = "Couldn't restore your time zone with Shizuku."
    }
}

/** The servers a Mullvad or WireGuard profile can use, best first; when none, [problem] says why. */
data class BuiltInServers(
    val servers: List<WireGuardServer>,
    val problem: String? = null,
    val skippedServers: List<WireGuardServer> = emptyList()
)
