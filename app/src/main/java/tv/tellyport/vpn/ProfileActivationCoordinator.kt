package tv.tellyport.vpn

import tv.tellyport.data.ProfilePresets

import com.mikelward.androidlog.safe
import tv.tellyport.log.TellyportLog
import kotlinx.coroutines.Job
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
import kotlinx.coroutines.withTimeoutOrNull
import tv.tellyport.data.ActiveVpnSession
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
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
 *    (Tailscale + WG Tunnel), wait up to 4s for `TRANSPORT_VPN` to drop (`onLost`), and clear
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
    private val wgRemoteControlKeyProvider: suspend () -> String = { "" },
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
    private val blockOnFailedCountryCheckProvider: suspend () -> Boolean = { false },
    private val egressCountryVerifier: EgressCountryVerifier? = null,
    private val embeddedTailscaleBackend: EmbeddedTailscaleBackend? = null
) {
    private val activationMutex = Mutex()

    /** Counts calls to [activate] and [deactivateAll], so a later step can tell whether it was overtaken. */
    private val requests = java.util.concurrent.atomic.AtomicLong()

    /** The number of the last [activate] or [deactivateAll] call; the next call gets one more. */
    fun lastRequest(): Long = requests.get()
    private val activeCallLock = Any()

    private val _progress = MutableStateFlow<ActivationProgress>(ActivationProgress.Idle)
    val progress: StateFlow<ActivationProgress> = _progress.asStateFlow()

    @Volatile
    private var pendingWgTunnelName: String? = null

    @Volatile
    private var pendingSocksWrapper: Boolean = false

    @Volatile
    private var rejectedEgress: RejectedEgress? = null

    private data class RejectedEgress(
        val profileId: String,
        val networkHandle: Long?
    )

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
     * used by [tv.tellyport.accessibility.AppLaunchInterceptionEngine] to allow normal app
     * launches when the region is already active.
     */
    suspend fun isProfileCurrentlySatisfied(profile: RegionalProfile): Boolean {
        if (profile.vpnBackend == VpnBackend.UNCONFIGURED) return false
        val liveVpn = refreshLiveVpnState()
        val persisted = persistedSessionProvider()
        val vpnSatisfied = when (profile.vpnBackend) {
            // A live tunnel means traffic is not on the direct connection a No VPN profile expects.
            VpnBackend.NONE -> !liveVpn.isConnected
            VpnBackend.TAILSCALE_EMBEDDED -> isEmbeddedTailscaleSatisfied(profile, liveVpn) &&
                !isEgressRejectedFor(profile, liveVpn)
            else -> isVpnAlreadySatisfied(liveVpn, persisted, profile) &&
                !isEgressRejectedFor(profile, liveVpn)
        }
        if (!vpnSatisfied) return false
        if (needsCountryCheck(profile, persisted)) return false
        val status = mockLocationStatusFlow.value
        // A mock location still starting would set a location this profile doesn't want.
        if (!profile.setLocation && mockStartMayBePending(status)) return false
        return isLocationAsProfileWants(status, profile)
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
        message: String
    ): ActivationProgress.Warning {
        when (profile.vpnBackend) {
            VpnBackend.WG_TUNNEL -> pendingWgTunnelName = normalizedTunnel(profile)
            VpnBackend.SOCKS_WRAPPER -> pendingSocksWrapper = true
            else -> Unit
        }
        persistActiveSession(null)
        val warning = ActivationProgress.Warning(profileId = profile.id, message = message)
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
     */
    suspend fun activate(
        profile: RegionalProfile,
        targetPackageOverride: String? = null,
        clearTaskOnLaunch: Boolean = false,
        onBeforeLaunch: () -> Boolean = { true }
    ): ActivationProgress {
        val myJob = currentCoroutineContext()[Job]
        requests.incrementAndGet()
        return activationMutex.withLock {
            synchronized(activeCallLock) {
                activeActivationJob = myJob
                activeActivationProfileId = profile.id
            }
            try {
                activateLocked(profile, targetPackageOverride, clearTaskOnLaunch, onBeforeLaunch)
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

    private suspend fun activateLocked(
        profile: RegionalProfile,
        targetPackageOverride: String?,
        clearTaskOnLaunch: Boolean,
        onBeforeLaunch: () -> Boolean
    ): ActivationProgress {
        val wgKey = wgRemoteControlKeyProvider().trim()
        val targetPackage = (targetPackageOverride ?: if (profile.autoLaunchApp) profile.primaryTargetPackage else null)
            ?.trim()
            .orEmpty()

        // Guard unconfigured profiles cleanly before touching VPN or mock location.
        if (profile.vpnBackend == VpnBackend.UNCONFIGURED) {
            val warning = ActivationProgress.Warning(
                profileId = profile.id,
                message = "Choose a VPN for ${profile.name} first: select Set up."
            )
            _progress.value = warning
            return warning
        }

        // Validate required authentication key before attempting WG Tunnel remote control.
        if (profile.vpnBackend == VpnBackend.WG_TUNNEL && wgKey.isEmpty()) {
            val warning = ActivationProgress.Warning(
                profileId = profile.id,
                message = "Save WG Tunnel's remote key first, in Settings under VPN."
            )
            _progress.value = warning
            return warning
        }

        // Step 1: Synchronously query live ConnectivityManager state + rehydrated DataStore session.
        val liveVpn = refreshLiveVpnState()
        val rawPersisted = persistedSessionProvider()
        val persistedSession = if (isPersistedSessionValidForLiveVpn(liveVpn, rawPersisted)) {
            rawPersisted
        } else {
            // Clear stale persisted session if VPN dropped, switched backend, or changed network handle.
            if (rawPersisted != null) {
                persistActiveSession(null)
            }
            null
        }

        // Profiles with VpnBackend.NONE use the direct connection: tear down any live tunnel
        // (e.g. another profile's region) so the app never launches through the wrong region.
        if (profile.vpnBackend == VpnBackend.NONE) {
            val directReady = if (liveVpn.isConnected) {
                _progress.value = ActivationProgress.InProgress(
                    profileId = profile.id,
                    message = "Disconnecting the VPN…",
                    stage = ActivationStage.VPN
                )
                disconnectLiveVpn(persistedSession, wgKey)
            } else {
                stopStalePendingWgTunnel(profile, wgKey)
                true
            }
            val mockResult = ensureMockLocationRunning(profile)
            return finishWithOptionalLaunch(
                profile = profile,
                targetPackage = targetPackage,
                clearTaskOnLaunch = clearTaskOnLaunch,
                onBeforeLaunch = onBeforeLaunch,
                vpnReady = directReady && !refreshLiveVpnState().isConnected,
                mockResult = mockResult
            )
        }

        if (profile.vpnBackend == VpnBackend.TAILSCALE_EMBEDDED) {
            return activateEmbeddedTailscale(
                profile = profile,
                liveVpn = liveVpn,
                persistedSession = persistedSession,
                wgKey = wgKey,
                targetPackage = targetPackage,
                clearTaskOnLaunch = clearTaskOnLaunch,
                onBeforeLaunch = onBeforeLaunch
            )
        }

        // Step 2: Already Satisfied Fast-Path (verified persisted profile match OR Tailscale 100.64.0.0/10 match).
        if (isVpnAlreadySatisfied(liveVpn, persistedSession, profile)) {
            val mockResult = ensureMockLocationRunning(profile)
            val revalidated = refreshLiveVpnState()
            val vpnStillReady = revalidated.isConnected && (
                (profile.vpnBackend == VpnBackend.TAILSCALE &&
                    revalidated.inferredBackend == InferredVpnBackend.TAILSCALE) ||
                    isPersistedSessionValidForLiveVpn(revalidated, persistedSession)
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
                onBeforeLaunch = onBeforeLaunch,
                vpnReady = vpnStillReady,
                mockResult = mockResult,
                expectedNetworkHandle = revalidated.networkHandle
            )
        }

        // Start/update MockLocationService early so provider setup runs in parallel with VPN switching.
        val sessionId = nextSessionId()
        var realLocationResult: MockWaitResult = MockWaitResult.Ready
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
            if (disconnectLiveVpn(persistedSession, wgKey)) {
                sawDisconnect = true
            }
        } else {
            stopStalePendingWgTunnel(profile, wgKey)
        }

        // Step 4: Connect Path — record pending WG/SOCKS tunnel BEFORE sending connect broadcast.
        if (profile.vpnBackend == VpnBackend.WG_TUNNEL) {
            pendingWgTunnelName = normalizedTunnel(profile)
        } else if (profile.vpnBackend == VpnBackend.SOCKS_WRAPPER) {
            pendingSocksWrapper = true
        }

        _progress.value = ActivationProgress.InProgress(
            profileId = profile.id,
            message = "Connecting ${profile.vpnBackend.displayName} for ${profile.name}…",
            stage = ActivationStage.VPN
        )
        vpnController.connect(profile, wgKey)

        val vpnWaitMs = currentVpnWaitTimeoutMs()
        val connectedState = awaitVpnWithCountdown(
            profile = profile,
            message = "Connecting ${profile.vpnBackend.displayName} for ${profile.name}…",
            timeoutMs = vpnWaitMs
        ) {
            vpnStateFlow.first { state ->
                if (!state.isConnected) {
                    sawDisconnect = true
                    return@first false
                }
                if (!isLiveVpnCompatibleWithProfile(state, profile)) {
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
            profile = profile
        )

        if (vpnReady) {
            pendingWgTunnelName = null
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
            onBeforeLaunch = onBeforeLaunch,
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
        wgKey: String,
        targetPackage: String,
        clearTaskOnLaunch: Boolean,
        onBeforeLaunch: () -> Boolean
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
                message = "Sign in to Built-in Tailscale first, in Settings under VPN."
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

        // If an external VPN is running (not our embedded client), tear it down first.
        if (liveVpn.isConnected && !status.isVpnRunning) {
            _progress.value = ActivationProgress.InProgress(
                profileId = profile.id,
                message = "Disconnecting the last VPN…",
                stage = ActivationStage.VPN
            )
            disconnectLiveVpn(persistedSession, wgKey)
        } else {
            stopStalePendingWgTunnel(profile, wgKey)
        }

        val needsSwitch = !isEmbeddedTailscaleSatisfied(profile, refreshLiveVpnState())
        if (needsSwitch) {
            _progress.value = ActivationProgress.InProgress(
                profileId = profile.id,
                message = "Switching the exit node to $targetExitNode…",
                stage = ActivationStage.VPN
            )
            val switched = backend.selectExitNode(targetExitNode)
            if (!switched) {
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
                message = "Connecting Built-in Tailscale for ${profile.name}…",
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
            persistActiveSession(null)
        }

        return finishWithOptionalLaunch(
            profile = profile,
            targetPackage = targetPackage,
            clearTaskOnLaunch = clearTaskOnLaunch,
            onBeforeLaunch = onBeforeLaunch,
            vpnReady = vpnReady,
            mockResult = mockResult,
            expectedNetworkHandle = finalVpn.networkHandle,
            vpnWaitMs = currentVpnWaitTimeoutMs()
        )
    }

    /**
     * Broadcasts disconnect to Tailscale plus the default, persisted, and pending WG tunnels
     * (and SOCKS Wrapper when it owns the persisted session), clears the persisted session,
     * and waits up to [teardownWaitTimeoutMs] for `TRANSPORT_VPN` to drop.
     *
     * @return `true` if the VPN dropped within the timeout.
     */
    private suspend fun disconnectLiveVpn(persistedSession: ActiveVpnSession?, wgKey: String): Boolean {
        if (embeddedTailscaleBackend?.status?.value?.isVpnRunning == true) {
            embeddedTailscaleBackend.stop()
        }
        val wgTunnelsToStop = buildList<String?> {
            add(null) // primary/default WG tunnel
            persistedSession?.takeIf { it.vpnBackend == VpnBackend.WG_TUNNEL }?.tunnelName?.let { add(it) }
            pendingWgTunnelName?.let { add(it) }
        }
        vpnController.disconnectAll(
            wgTunnelNames = wgTunnelsToStop,
            wgRemoteControlKey = wgKey,
            includeSocksWrapper = persistedSession?.vpnBackend == VpnBackend.SOCKS_WRAPPER ||
                pendingSocksWrapper
        )
        pendingWgTunnelName = null
        pendingSocksWrapper = false
        rejectedEgress = null
        persistActiveSession(null)

        val dropped = withTimeoutOrNull(teardownWaitTimeoutMs) {
            vpnStateFlow.first { state -> !state.isConnected }
        }
        return dropped != null
    }

    /**
     * Stops a lingering pending WG tunnel that differs from [profile]'s tunnel.
     */
    private fun stopStalePendingWgTunnel(profile: RegionalProfile, wgKey: String) {
        val stalePendingWg = pendingWgTunnelName ?: return
        if (profile.vpnBackend == VpnBackend.WG_TUNNEL && stalePendingWg == normalizedTunnel(profile)) return
        vpnController.disconnect(
            backend = VpnBackend.WG_TUNNEL,
            tunnelName = stalePendingWg,
            wgRemoteControlKey = wgKey
        )
        pendingWgTunnelName = null
    }

    /**
     * Aborts any in-flight activation (regardless of whether started by the UI or
     * AccessibilityService), then stops mock location injection, clears persisted [ActiveVpnSession],
     * and broadcasts disconnect to Tailscale plus any persisted/pending WG tunnels.
     */
    suspend fun deactivateAll() {
        requests.incrementAndGet()
        cancelActiveActivation()
        activationMutex.withLock { deactivateLocked() }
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
                activateLocked(previous, null, false) { true }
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

    private suspend fun deactivateLocked() {
        run {
            stopMockLocation()
            if (embeddedTailscaleBackend?.status?.value?.isVpnRunning == true) {
                embeddedTailscaleBackend.stop()
            }
            val persisted = persistedSessionProvider()
            val wgTunnelsToStop = buildList<String?> {
                persisted?.takeIf { it.vpnBackend == VpnBackend.WG_TUNNEL }?.tunnelName?.let { add(it) }
                pendingWgTunnelName?.let { add(it) }
            }
            vpnController.disconnectAll(
                wgTunnelNames = wgTunnelsToStop,
                wgRemoteControlKey = wgRemoteControlKeyProvider(),
                includeSocksWrapper = persisted?.vpnBackend == VpnBackend.SOCKS_WRAPPER ||
                    pendingSocksWrapper
            )
            pendingWgTunnelName = null
            pendingSocksWrapper = false
            rejectedEgress = null
            persistActiveSession(null)
            _progress.value = ActivationProgress.Idle
        }
    }

    /**
     * Clears persisted session state when [VpnNetworkMonitor] observes `TRANSPORT_VPN` lost.
     */
    suspend fun onVpnTransportLost() {
        rejectedEgress = null
        persistActiveSession(null)
    }

    private suspend fun ensureMockLocationRunning(profile: RegionalProfile): MockWaitResult {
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
     * A profile that leaves the location alone stops any other profile's mock location, and waits
     * until the service confirms its providers are gone (it marks itself inactive only after
     * removing them), so an app never opens while the old location is still set.
     */
    private suspend fun stopMockLocationIfRunning(profile: RegionalProfile): MockWaitResult {
        val status = mockLocationStatusFlow.value
        // A start sent earlier (say, by an activation this one replaced) may still be registering
        // its providers without showing as active yet, so it gets stopped too.
        val pending = pendingMockStart.get()
        if (!status.isActive && !mockStartMayBePending(status, pending)) return MockWaitResult.Ready
        TellyportLog.event("activation: %s uses the real location; stopping mock location", safe(profile.id))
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

    private suspend fun finishWithOptionalLaunch(
        profile: RegionalProfile,
        targetPackage: String,
        clearTaskOnLaunch: Boolean,
        onBeforeLaunch: () -> Boolean,
        vpnReady: Boolean,
        mockResult: MockWaitResult,
        expectedNetworkHandle: Long? = null,
        vpnWaitMs: Long = vpnWaitTimeoutMs
    ): ActivationProgress {
        if (!vpnReady && profile.vpnBackend == VpnBackend.NONE) {
            val warning = ActivationProgress.Warning(
                profileId = profile.id,
                message = "A VPN is still connected, so ${profile.name} can't go without one. The app wasn't opened."
            )
            _progress.value = warning
            return warning
        }

        if (!vpnReady && mockResult is MockWaitResult.Failed) {
            val warning = ActivationProgress.Warning(
                profileId = profile.id,
                message = "${profile.vpnBackend.displayName} didn't connect, and ${mockResult.reason} The app wasn't opened."
            )
            _progress.value = warning
            return warning
        }

        if (!vpnReady) {
            val warning = ActivationProgress.Warning(
                profileId = profile.id,
                message = "${profile.vpnBackend.displayName} didn't connect within ${vpnWaitMs / 1000} s, so the app wasn't opened."
            )
            _progress.value = warning
            return warning
        }

        if (mockResult is MockWaitResult.Failed) {
            val warning = ActivationProgress.Warning(
                profileId = profile.id,
                message = "${mockResult.reason} The app wasn't opened."
            )
            _progress.value = warning
            return warning
        }

        if (profile.vpnBackend != VpnBackend.NONE &&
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
                message = "Checking the VPN's country…",
                stage = ActivationStage.COUNTRY
            )
            var countryChecked = false
            var exit: tv.tellyport.data.VpnExit? = null
            when (val egress = egressCountryVerifier.verify(profile.regionCode)) {
                is EgressCountryResult.Mismatch -> return skipLaunchAfterCountryCheck(
                    profile,
                    "The VPN is in ${egress.actualCountry}, not ${egress.expectedCountry}, so the app wasn't opened."
                )
                is EgressCountryResult.Unavailable -> {
                    val block = blockOnFailedCountryCheckProvider()
                    // The reason is one of EgressCountryVerifier's fixed phrases.
                    TellyportLog.warning(
                        "activation: Egress country verification unavailable (%s); %s",
                        safe(egress.reason),
                        safe(if (block) "launch skipped, as set" else "proceeding with launch")
                    )
                    if (block) {
                        return skipLaunchAfterCountryCheck(
                            profile,
                            "Couldn't check the VPN's country, so the app wasn't opened."
                        )
                    }
                }
                is EgressCountryResult.Matched -> {
                    countryChecked = true
                    exit = egress.exit
                }
                EgressCountryResult.Skipped -> countryChecked = true
            }

            // Revalidate live VPN after the network lookup so a tunnel that dropped or was
            // replaced during the HTTP request is never launched through.
            val postLookupVpn = refreshLiveVpnState()
            val handleMatches = expectedNetworkHandle == null ||
                postLookupVpn.networkHandle == null ||
                postLookupVpn.networkHandle == expectedNetworkHandle
            if (!postLookupVpn.isConnected ||
                !isLiveVpnCompatibleWithProfile(postLookupVpn, profile) ||
                !handleMatches
            ) {
                persistActiveSession(null)
                val warning = ActivationProgress.Warning(
                    profileId = profile.id,
                    message = "${profile.vpnBackend.displayName} changed during the check, so the app wasn't opened."
                )
                _progress.value = warning
                return warning
            }

            if (countryChecked) {
                persistedSessionProvider()?.takeIf { it.profileId == profile.id }?.let {
                    persistActiveSession(it.copy(countryChecked = true, exit = exit))
                }
            }
            rejectedEgress = null
        } else if (rejectedEgress?.profileId == profile.id) {
            // The user turned the check off after a mismatch. Launching with the rejection still
            // held would leave the profile unsatisfied, so the app would be intercepted in a loop.
            rejectedEgress = null
        }

        var launchWarning: String? = null
        val launching = targetPackage.isNotEmpty() && onBeforeLaunch()
        if (launching) {
            _progress.value = ActivationProgress.InProgress(
                profileId = profile.id,
                message = "Opening ${ProfilePresets.friendlyAppName(targetPackage) ?: "the app"}…",
                stage = ActivationStage.APP
            )
            val launched = vpnController.launchApp(targetPackage, clearTask = clearTaskOnLaunch)
            if (!launched) {
                launchWarning = "${ProfilePresets.friendlyAppName(targetPackage) ?: "The app"} isn't installed."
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
                }
            )
        }

        _progress.value = finalState
        return finalState
    }

    companion object {
        const val DEFAULT_TEARDOWN_WAIT_TIMEOUT_MS: Long = 4_000L
        const val DEFAULT_VPN_WAIT_TIMEOUT_MS: Long = 8_000L
        const val DEFAULT_COLD_START_VPN_WAIT_TIMEOUT_MS: Long = 20_000L
        const val COLD_START_WINDOW_MS: Long = 5 * 60_000L
        const val DEFAULT_STABILIZATION_DELAY_MS: Long = 500L
        const val DEFAULT_MOCK_LOCATION_WAIT_TIMEOUT_MS: Long = 5_000L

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
            persisted: ActiveVpnSession?
        ): Boolean {
            if (persisted == null || !liveVpn.isConnected) return false

            // Live LinkProperties explicitly identifies Tailscale -> reject non-Tailscale sessions.
            if (liveVpn.inferredBackend == InferredVpnBackend.TAILSCALE &&
                persisted.vpnBackend != VpnBackend.TAILSCALE &&
                persisted.vpnBackend != VpnBackend.TAILSCALE_EMBEDDED
            ) {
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
    }
}
