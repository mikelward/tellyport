package tv.tellyport.vpn

import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.accessibility.AppLaunchInterceptionEngine
import tv.tellyport.accessibility.InterceptionOutcome
import tv.tellyport.data.ActiveVpnSession
import tv.tellyport.data.AutoDisconnectSettings
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.VpnExit
import tv.tellyport.data.WireGuardServer
import tv.tellyport.location.MockLocationStatus
import tv.tellyport.shizuku.ForceStopResult
import tv.tellyport.shizuku.PackageForceStopper
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalConnectionBypassTest {

    private class RecordingDispatcher : IntentDispatcher {
        val launchedPackages = mutableListOf<String?>()
        override fun sendBroadcast(intent: Intent) = Unit
        override fun startActivity(intent: Intent): Boolean {
            launchedPackages += intent.`package`
            return true
        }

        override fun resolveLaunchIntent(packageName: String) =
            Intent(Intent.ACTION_MAIN).apply { `package` = packageName }
    }

    private class RecordingForceStopper : PackageForceStopper {
        val stopped = mutableListOf<String>()
        override fun forceStop(packageName: String): ForceStopResult {
            stopped += packageName
            return ForceStopResult.SHIZUKU_FORCE_STOPPED
        }
    }

    private val ukProfile = RegionalProfile(
        id = "preset-london",
        name = "London",
        regionCode = "UK",
        latitude = 51.5074,
        longitude = -0.1278,
        vpnBackend = VpnBackend.WIREGUARD,
        servers = listOf(WireGuardServer("gb-lon-wg-001", "[Interface]\nPrivateKey = k")),
        mappedPackages = listOf("bbc.iplayer.android")
    )

    private val usProfile = RegionalProfile(
        id = "preset-ny",
        name = "New York",
        regionCode = "US",
        latitude = 40.7128,
        longitude = -74.0060,
        vpnBackend = VpnBackend.WIREGUARD,
        servers = listOf(WireGuardServer("us-nyc-wg-001", "[Interface]\nPrivateKey = k")),
        mappedPackages = listOf("com.hulu.plus")
    )

    @Test
    fun isProfileCurrentlySatisfied_isCacheOnlyAndInvalidatesOnNetworkChange() = runTest {
        var lookups = 0
        var directHandle: Long? = 100L
        val verifier = EgressCountryVerifier(
            lookup = object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode(): String {
                    lookups++
                    return "GB"
                }
            }
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(RecordingDispatcher()),
            vpnStateFlow = MutableStateFlow(VpnConnectionState(isConnected = false)),
            mockLocationStatusFlow = MutableStateFlow(MockLocationStatus(isActive = false)),
            startMockLocation = { _, _ -> },
            stopMockLocation = {},
            pendingMockStart = AtomicLong(0L),
            verifyEgressCountryProvider = { true },
            useLocalConnectionInRightCountryProvider = { true },
            currentDirectNetworkHandle = { directHandle },
            egressCountryVerifier = verifier
        )

        // Uncached: never performs an HTTP lookup before closing the app.
        assertFalse(coordinator.isProfileCurrentlySatisfied(ukProfile, allowLocalBypass = true))
        assertEquals(0, lookups)

        // Once cached for network 100, app launches are satisfied without any lookup, while manual Activate isn't.
        coordinator.rememberDirectCountry(100L, "GB")
        assertFalse(coordinator.isProfileCurrentlySatisfied(ukProfile, allowLocalBypass = false))
        assertTrue(coordinator.isProfileCurrentlySatisfied(ukProfile, allowLocalBypass = true))
        assertEquals(0, lookups)

        // Switching to a different direct network invalidates the cache.
        directHandle = 200L
        assertFalse(coordinator.isProfileCurrentlySatisfied(ukProfile, allowLocalBypass = true))
        assertEquals(0, lookups)
    }

    @Test
    fun aHomeConnectionInTwoCountries_isInNeither_evenOnceRemembered() = runTest {
        val exit = VpnExit(ip = "203.0.113.5", countryCode = "GB", otherIp = "2001:db8::1", otherCountryCode = "US")
        fun coordinator() = ProfileActivationCoordinator(
            vpnController = VpnController(RecordingDispatcher()),
            vpnStateFlow = MutableStateFlow(VpnConnectionState(isConnected = false)),
            mockLocationStatusFlow = MutableStateFlow(MockLocationStatus(isActive = false)),
            startMockLocation = { _, _ -> },
            stopMockLocation = {},
            pendingMockStart = AtomicLong(0L),
            verifyEgressCountryProvider = { true },
            useLocalConnectionInRightCountryProvider = { true },
            currentDirectNetworkHandle = { 100L },
            egressCountryVerifier = EgressCountryVerifier(
                lookup = object : EgressCountryLookup {
                    override suspend fun fetchEgressCountryCode(): String = "GB"
                    override suspend fun fetchEgress() = EgressInfo("GB", exit)
                }
            )
        )

        // Remembered from the main screen's lookup.
        val fromMainScreen = coordinator()
        fromMainScreen.rememberDirectCountry(100L, exit)
        assertFalse(fromMainScreen.isProfileCurrentlySatisfied(ukProfile, allowLocalBypass = true))
        assertFalse(fromMainScreen.isProfileCurrentlySatisfied(usProfile, allowLocalBypass = true))

        // Remembered from opening a UK app.
        val fromOpening = coordinator()
        fromOpening.activate(ukProfile, targetPackageOverride = "bbc.iplayer.android", allowLocalBypass = true)
        assertFalse(fromOpening.isProfileCurrentlySatisfied(ukProfile, allowLocalBypass = true))
        assertFalse(fromOpening.isProfileCurrentlySatisfied(usProfile, allowLocalBypass = true))
    }

    @Test
    fun isProfileCurrentlySatisfied_doesNotBypassWhenSettingOffOrCountryCheckOff() = runTest {
        var settingOn = false
        var checkOn = true
        val verifier = EgressCountryVerifier(
            lookup = object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode(): String = "GB"
            }
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(RecordingDispatcher()),
            vpnStateFlow = MutableStateFlow(VpnConnectionState(isConnected = false)),
            mockLocationStatusFlow = MutableStateFlow(MockLocationStatus(isActive = false)),
            startMockLocation = { _, _ -> },
            stopMockLocation = {},
            pendingMockStart = AtomicLong(0L),
            verifyEgressCountryProvider = { checkOn },
            useLocalConnectionInRightCountryProvider = { settingOn },
            currentDirectNetworkHandle = { 100L },
            egressCountryVerifier = verifier
        )
        coordinator.rememberDirectCountry(100L, "GB")

        assertFalse(coordinator.isProfileCurrentlySatisfied(ukProfile, allowLocalBypass = true))

        settingOn = true
        checkOn = false
        assertFalse(coordinator.isProfileCurrentlySatisfied(ukProfile, allowLocalBypass = true))
    }

    @Test
    fun activate_disconnectsOtherVpnAndStopsMockLocationWhenCachedInRightCountry() = runTest {
        val dispatcher = RecordingDispatcher()
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val fakeWg = FakeBuiltInWireGuard(vpnState, answering = setOf("us-nyc-wg-001", "gb-lon-wg-001"))
        fakeWg.start("us-nyc-wg-001", "[Interface]\nPrivateKey = k")

        val mockStatus = MutableStateFlow(
            MockLocationStatus(
                isActive = true,
                sessionId = 1L,
                activeProfileId = usProfile.id,
                activeProfileName = usProfile.name,
                configuredLatitude = usProfile.latitude,
                configuredLongitude = usProfile.longitude,
                injectionCount = 1L
            )
        )
        var persisted: ActiveVpnSession? = ActiveVpnSession(
            profileId = usProfile.id,
            vpnBackend = VpnBackend.WIREGUARD,
            tunnelName = "us-nyc-wg-001",
            networkHandle = vpnState.value.networkHandle,
            countryChecked = true,
            regionCode = "US"
        )

        var mockStarts = 0
        var mockStops = 0
        var lookups = 0
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, _ -> mockStarts++ },
            stopMockLocation = {
                mockStops++
                mockStatus.value = MockLocationStatus(isActive = false)
            },
            stopMockLocationConfirmed = { stopId ->
                mockStops++
                mockStatus.value = MockLocationStatus(isActive = false, stoppedRequestId = stopId)
            },
            isStopConfirmed = { status, stopId -> !status.isActive && status.stoppedRequestId == stopId },
            pendingMockStart = AtomicLong(0L),
            persistedSessionProvider = { persisted },
            persistActiveSession = { persisted = it },
            verifyEgressCountryProvider = { true },
            useLocalConnectionInRightCountryProvider = { true },
            currentDirectNetworkHandle = { 100L },
            egressCountryVerifier = EgressCountryVerifier(
                lookup = object : EgressCountryLookup {
                    override suspend fun fetchEgressCountryCode(): String {
                        lookups++
                        return "GB"
                    }
                }
            ),
            builtInWireGuard = fakeWg,
            builtInServers = { BuiltInServers(it.servers) }
        )
        coordinator.rememberDirectCountry(100L, "GB")

        val result = coordinator.activate(
            profile = ukProfile,
            targetPackageOverride = "bbc.iplayer.android",
            clearTaskOnLaunch = true,
            allowLocalBypass = true
        )

        assertTrue(result is ActivationProgress.Active)
        assertFalse(vpnState.value.isConnected)
        assertNull(fakeWg.runningServer.value)
        assertEquals(0, mockStarts)
        assertEquals(1, mockStops)
        assertEquals(0, lookups)
        assertNull(persisted)
        assertEquals(listOf("bbc.iplayer.android"), dispatcher.launchedPackages)
        // Only the initial US tunnel was ever brought up; UK tunnel was never started.
        assertEquals(listOf("us-nyc-wg-001"), fakeWg.started)
    }

    @Test
    fun activate_betweenTwoForeignCountries_doesNotDropBuiltInWireGuardFirst() = runTest {
        val dispatcher = RecordingDispatcher()
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val fakeWg = FakeBuiltInWireGuard(vpnState, answering = setOf("us-nyc-wg-001", "gb-lon-wg-001"))
        fakeWg.start("us-nyc-wg-001", "[Interface]\nPrivateKey = k")

        val mockStatus = MutableStateFlow(MockLocationStatus(isActive = false))
        var persisted: ActiveVpnSession? = ActiveVpnSession(
            profileId = usProfile.id,
            vpnBackend = VpnBackend.WIREGUARD,
            tunnelName = "us-nyc-wg-001",
            networkHandle = vpnState.value.networkHandle,
            countryChecked = true,
            regionCode = "US"
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sessionId ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sessionId,
                    activeProfileId = profile.id,
                    activeProfileName = profile.name,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = { mockStatus.value = MockLocationStatus(isActive = false) },
            pendingMockStart = AtomicLong(0L),
            persistedSessionProvider = { persisted },
            persistActiveSession = { persisted = it },
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { true },
            useLocalConnectionInRightCountryProvider = { true },
            currentDirectNetworkHandle = { 100L },
            egressCountryVerifier = EgressCountryVerifier(
                lookup = object : EgressCountryLookup {
                    override suspend fun fetchEgressCountryCode(): String = "GB"
                }
            ),
            builtInWireGuard = fakeWg,
            builtInServers = { BuiltInServers(it.servers) }
        )
        // Local connection is AU: switching from US WireGuard to UK WireGuard must not stop WireGuard first.
        coordinator.rememberDirectCountry(100L, "AU")

        val result = coordinator.activate(
            profile = ukProfile,
            targetPackageOverride = "bbc.iplayer.android",
            clearTaskOnLaunch = true,
            allowLocalBypass = true
        )

        assertTrue(result is ActivationProgress.Active)
        assertEquals(0, fakeWg.stops)
        assertEquals(listOf("us-nyc-wg-001", "gb-lon-wg-001"), fakeWg.started)
        assertEquals(ukProfile.id, persisted?.profileId)
    }

    @Test
    fun activate_abortsLocalBypassIfDirectNetworkChangesWhileStoppingMockLocation() = runTest {
        val dispatcher = RecordingDispatcher()
        var directHandle: Long? = 100L
        val mockStatus = MutableStateFlow(
            MockLocationStatus(
                isActive = true,
                sessionId = 1L,
                activeProfileId = usProfile.id,
                activeProfileName = usProfile.name,
                configuredLatitude = usProfile.latitude,
                configuredLongitude = usProfile.longitude,
                injectionCount = 1L
            )
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = MutableStateFlow(VpnConnectionState(isConnected = false)),
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, _ -> },
            stopMockLocation = {},
            stopMockLocationConfirmed = { stopId ->
                // Simulate Wi-Fi dropping to cellular while waiting for mock location to turn off.
                directHandle = 200L
                mockStatus.value = MockLocationStatus(isActive = false, stoppedRequestId = stopId)
            },
            isStopConfirmed = { status, stopId -> !status.isActive && status.stoppedRequestId == stopId },
            pendingMockStart = AtomicLong(0L),
            verifyEgressCountryProvider = { true },
            useLocalConnectionInRightCountryProvider = { true },
            currentDirectNetworkHandle = { directHandle },
            egressCountryVerifier = EgressCountryVerifier(
                lookup = object : EgressCountryLookup {
                    override suspend fun fetchEgressCountryCode(): String = "GB"
                }
            )
        )
        coordinator.rememberDirectCountry(100L, "GB")

        val result = coordinator.activate(
            profile = ukProfile,
            targetPackageOverride = "bbc.iplayer.android",
            clearTaskOnLaunch = true,
            allowLocalBypass = true
        )

        assertTrue(result is ActivationProgress.Warning)
        assertTrue(dispatcher.launchedPackages.isEmpty())
    }

    @Test
    fun manualActivate_stillConnectsVpnAndMockLocationEvenWhenAlreadyInRightCountry() = runTest {
        val dispatcher = RecordingDispatcher()
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus(isActive = false))
        var persisted: ActiveVpnSession? = null
        val fakeWg = FakeBuiltInWireGuard(vpnState, answering = setOf("gb-lon-wg-001"))
        var mockStarts = 0
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sessionId ->
                mockStarts++
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sessionId,
                    activeProfileId = profile.id,
                    activeProfileName = profile.name,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = { mockStatus.value = MockLocationStatus(isActive = false) },
            pendingMockStart = AtomicLong(0L),
            persistedSessionProvider = { persisted },
            persistActiveSession = { persisted = it },
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { true },
            useLocalConnectionInRightCountryProvider = { true },
            currentDirectNetworkHandle = { 100L },
            egressCountryVerifier = EgressCountryVerifier(
                lookup = object : EgressCountryLookup {
                    override suspend fun fetchEgressCountryCode(): String = "GB"
                }
            ),
            builtInWireGuard = fakeWg,
            builtInServers = { BuiltInServers(it.servers) }
        )
        coordinator.rememberDirectCountry(100L, "GB")

        // Manual Activate (allowLocalBypass = false) must still connect the UK VPN.
        val result = coordinator.activate(profile = ukProfile, allowLocalBypass = false)

        assertTrue(result is ActivationProgress.Active)
        assertTrue(vpnState.value.isConnected)
        assertEquals(listOf("gb-lon-wg-001"), fakeWg.started)
        assertEquals(1, mockStarts)
        assertEquals(ukProfile.id, persisted?.profileId)
    }

    @Test
    fun interceptionEngine_closesAppBeforeUncachedLookupThenAllowsCachedLaunchesDirectly() = runTest {
        val dispatcher = RecordingDispatcher()
        val forceStopper = RecordingForceStopper()
        val banners = mutableListOf<String>()
        val events = mutableListOf<String>()
        var lookups = 0
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = MutableStateFlow(VpnConnectionState(isConnected = false)),
            mockLocationStatusFlow = MutableStateFlow(MockLocationStatus(isActive = false)),
            startMockLocation = { _, _ -> },
            stopMockLocation = {},
            pendingMockStart = AtomicLong(0L),
            verifyEgressCountryProvider = { true },
            useLocalConnectionInRightCountryProvider = { true },
            currentDirectNetworkHandle = { 100L },
            egressCountryVerifier = EgressCountryVerifier(
                lookup = object : EgressCountryLookup {
                    override suspend fun fetchEgressCountryCode(): String {
                        lookups++
                        events += "lookup"
                        return "GB"
                    }
                }
            )
        )
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { listOf(ukProfile) },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings() },
            hasActiveSessionOrVpn = { false },
            coordinator = coordinator,
            forceStopper = forceStopper,
            performGlobalHomeAction = {
                events += "home"
                true
            },
            showBanner = { msg, _ -> banners += msg },
            relaunchDebounceMs = 0L
        )

        // First launch (uncached): goes Home and force-stops before doing a single lookup, then opens locally.
        val first = engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "bbc.iplayer.android")
        assertTrue(first is InterceptionOutcome.Intercepted)
        assertEquals(listOf("home", "lookup"), events)
        assertEquals(1, lookups)
        assertEquals(listOf("bbc.iplayer.android"), forceStopper.stopped)
        assertEquals(listOf("bbc.iplayer.android"), dispatcher.launchedPackages)

        // Second launch on the same network (now cached): allowed directly with no Home, force-stop, or lookup.
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.apps.tv.launcherx")
        val second = engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "bbc.iplayer.android")
        assertEquals(InterceptionOutcome.AlreadySatisfied, second)
        assertEquals(1, lookups)
        assertEquals(listOf("bbc.iplayer.android"), forceStopper.stopped)
        assertTrue(banners.contains("Using local connection for 🇬🇧 London"))
    }

    @Test
    fun activate_defersOnBeforeVpnActivationUntilLocalBypassIsRuledOut() = runTest {
        val dispatcher = RecordingDispatcher()
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val fakeWg = FakeBuiltInWireGuard(vpnState, answering = setOf("gb-lon-wg-001"))
        var directCountry = "GB"
        var directHandle = 100L
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = MutableStateFlow(MockLocationStatus(isActive = false)),
            startMockLocation = { _, _ -> },
            stopMockLocation = {},
            pendingMockStart = AtomicLong(0L),
            verifyEgressCountryProvider = { true },
            useLocalConnectionInRightCountryProvider = { true },
            currentDirectNetworkHandle = { directHandle },
            egressCountryVerifier = EgressCountryVerifier(
                lookup = object : EgressCountryLookup {
                    override suspend fun fetchEgressCountryCode(): String = directCountry
                }
            ),
            builtInWireGuard = fakeWg,
            builtInServers = { BuiltInServers(it.servers) }
        )

        // Uncached direct connection in GB: bypasses VPN without invoking onBeforeVpnActivation.
        var permissionChecks = 0
        assertTrue(coordinator.willAttemptLocalBypass(ukProfile))
        val localResult = coordinator.activate(
            profile = ukProfile,
            targetPackageOverride = "bbc.iplayer.android",
            allowLocalBypass = true,
            onBeforeVpnActivation = {
                permissionChecks++
                false
            }
        )
        assertTrue(localResult is ActivationProgress.Active)
        assertEquals(0, permissionChecks)
        assertTrue(fakeWg.started.isEmpty())
        assertEquals(listOf("bbc.iplayer.android"), dispatcher.launchedPackages)

        // Different network in US: bypass is ruled out, onBeforeVpnActivation runs and aborts before VPN starts.
        directHandle = 200L
        directCountry = "US"
        val fallbackResult = coordinator.activate(
            profile = ukProfile,
            targetPackageOverride = "bbc.iplayer.android",
            allowLocalBypass = true,
            onBeforeVpnActivation = {
                permissionChecks++
                false
            }
        )
        assertEquals(ActivationProgress.Idle, fallbackResult)
        assertEquals(1, permissionChecks)
        assertTrue(fakeWg.started.isEmpty())
    }

    /** London as it's seeded, before a VPN is chosen, opened with [directCountry] (null: lookup down). */
    private class NoVpnChosen(profile: RegionalProfile, directCountry: String?, private val usVpnOn: Boolean = false, skipInSameCountry: Boolean = true) {
        val london = profile.copy(vpnBackend = VpnBackend.UNCONFIGURED, servers = emptyList())
        val dispatcher = RecordingDispatcher()
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus(isActive = usVpnOn, sessionId = 1L))
        private val wireGuard = FakeBuiltInWireGuard(vpnState, answering = setOf("us-nyc-wg-001"))
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, _ -> },
            stopMockLocation = { mockStatus.value = MockLocationStatus(isActive = false) },
            stopMockLocationConfirmed = { id ->
                mockStatus.value = MockLocationStatus(isActive = false, stoppedRequestId = id)
            },
            isStopConfirmed = { status, id -> !status.isActive && status.stoppedRequestId == id },
            pendingMockStart = AtomicLong(0L),
            verifyEgressCountryProvider = { true },
            useLocalConnectionInRightCountryProvider = { skipInSameCountry },
            currentDirectNetworkHandle = { 100L },
            egressCountryVerifier = EgressCountryVerifier(
                lookup = object : EgressCountryLookup {
                    override suspend fun fetchEgressCountryCode(): String =
                        directCountry ?: throw java.io.IOException("offline")
                }
            ),
            builtInWireGuard = wireGuard,
            builtInServers = { BuiltInServers(it.servers) }
        )

        suspend fun open(): ActivationProgress {
            if (usVpnOn) wireGuard.start("us-nyc-wg-001", "[Interface]\nPrivateKey = k")
            return coordinator.activate(
                profile = london,
                targetPackageOverride = "bbc.iplayer.android",
                allowLocalBypass = true
            )
        }
    }

    @Test
    fun noVpnChosen_opensOnTheLocalConnectionInTheRightCountry() = runTest {
        val setup = NoVpnChosen(ukProfile, directCountry = "GB")
        assertTrue(setup.coordinator.willAttemptLocalBypass(setup.london))
        assertTrue(setup.open() is ActivationProgress.Active)
        assertEquals(listOf("bbc.iplayer.android"), setup.dispatcher.launchedPackages)
        // Known by now, so the next opening needs no switch; turning the profile on still needs a VPN.
        assertTrue(setup.coordinator.isProfileCurrentlySatisfied(setup.london, allowLocalBypass = true))
        assertFalse(setup.coordinator.isProfileCurrentlySatisfied(setup.london))
        assertTrue(setup.coordinator.activate(setup.london) is ActivationProgress.Warning)
    }

    @Test
    fun noVpnChosen_turnsAnotherRegionOffToOpenOnTheLocalConnection() = runTest {
        val setup = NoVpnChosen(ukProfile, directCountry = "GB", usVpnOn = true)
        assertTrue(setup.open() is ActivationProgress.Active)
        assertFalse(setup.vpnState.value.isConnected)
        assertFalse(setup.mockStatus.value.isActive)
        assertEquals(listOf("bbc.iplayer.android"), setup.dispatcher.launchedPackages)
    }

    @Test
    fun noVpnChosen_inAnotherCountry_asksForAVpnAndLeavesNoOldLocation() = runTest {
        val setup = NoVpnChosen(ukProfile, directCountry = "US", usVpnOn = true)
        val result = setup.open()
        assertEquals(
            "Choose a VPN or Wi-Fi for London first: select Set up.",
            (result as ActivationProgress.Warning).message
        )
        assertFalse(setup.mockStatus.value.isActive)
        assertTrue(setup.dispatcher.launchedPackages.isEmpty())
    }

    @Test
    fun noVpnChosen_countryUnknown_saysTheCheckFailed() = runTest {
        val setup = NoVpnChosen(ukProfile, directCountry = null)
        val result = setup.open()
        assertEquals(
            "Couldn't check your connection's country, so the app wasn't opened. Try again.",
            (result as ActivationProgress.Warning).message
        )
        assertTrue(setup.dispatcher.launchedPackages.isEmpty())
    }

    @Test
    fun noVpnChosen_withSkipInSameCountryOff_asksForAVpnAndTouchesNothing() = runTest {
        val setup = NoVpnChosen(ukProfile, directCountry = "GB", usVpnOn = true, skipInSameCountry = false)
        assertFalse(setup.coordinator.willAttemptLocalBypass(setup.london))
        val result = setup.open()
        assertEquals(
            "Choose a VPN or Wi-Fi for London first: select Set up.",
            (result as ActivationProgress.Warning).message
        )
        assertTrue(setup.vpnState.value.isConnected)
        assertTrue(setup.mockStatus.value.isActive)
        assertTrue(setup.dispatcher.launchedPackages.isEmpty())
    }
}
