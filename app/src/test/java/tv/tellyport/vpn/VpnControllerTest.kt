package tv.tellyport.vpn

import android.content.Intent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.ActiveVpnSession
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.location.MockLocationStatus
import java.net.InetAddress

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VpnControllerTest {

    private class RecordingIntentDispatcher(
        private val installedPackages: Set<String> = setOf(
            VpnController.TAILSCALE_PACKAGE,
            VpnController.SHIZUKU_PACKAGE,
            "com.cbs.ott",
            "bbc.iplayer.android",
            "com.amazon.avod.thirdpartyclient",
            "au.com.stan.and"
        )
    ) : IntentDispatcher {
        val broadcasts = mutableListOf<Intent>()
        val startedActivities = mutableListOf<Intent>()

        override fun sendBroadcast(intent: Intent) {
            broadcasts.add(intent)
        }

        override fun startActivity(intent: Intent): Boolean {
            startedActivities.add(intent)
            return true
        }

        override fun resolveLaunchIntent(packageName: String): Intent? {
            return if (packageName in installedPackages) {
                Intent(Intent.ACTION_MAIN).apply { `package` = packageName }
            } else {
                null
            }
        }
    }

    private fun autoInjectingMockStarter(
        mockStatus: MutableStateFlow<MockLocationStatus>,
        recorded: MutableList<RegionalProfile> = mutableListOf()
    ): (RegionalProfile, Long) -> Unit = { profile, sessionId ->
        recorded.add(profile)
        mockStatus.value = MockLocationStatus(
            isActive = true,
            sessionId = sessionId,
            activeProfileId = profile.id,
            activeProfileName = profile.name,
            configuredLatitude = profile.latitude,
            configuredLongitude = profile.longitude,
            configuredAltitude = profile.altitude,
            configuredAccuracyMeters = profile.accuracyMeters,
            lastInjectedLatitude = profile.latitude,
            lastInjectedLongitude = profile.longitude,
            injectionCount = 1L
        )
    }

    @Test
    fun vpnBackendHeuristic_identifiesTailscaleCgnatAndMagicDnsWithoutOwnerUid() {
        assertEquals(
            InferredVpnBackend.TAILSCALE,
            VpnBackendHeuristic.inferFromAddresses(
                linkAddresses = listOf(InetAddress.getByName("100.64.0.1"))
            )
        )
        assertEquals(
            InferredVpnBackend.TAILSCALE,
            VpnBackendHeuristic.inferFromAddresses(
                linkAddresses = listOf(InetAddress.getByName("100.127.255.254"))
            )
        )
        assertEquals(
            InferredVpnBackend.TAILSCALE,
            VpnBackendHeuristic.inferFromAddresses(
                linkAddresses = listOf(InetAddress.getByName("10.0.0.2")),
                dnsServers = listOf(InetAddress.getByName("100.100.100.100"))
            )
        )
        // Outside 100.64.0.0/10 -> UNKNOWN_EXTERNAL
        assertEquals(
            InferredVpnBackend.UNKNOWN_EXTERNAL,
            VpnBackendHeuristic.inferFromAddresses(
                linkAddresses = listOf(InetAddress.getByName("100.63.255.255"))
            )
        )
        assertEquals(
            InferredVpnBackend.UNKNOWN_EXTERNAL,
            VpnBackendHeuristic.inferFromAddresses(
                linkAddresses = listOf(InetAddress.getByName("100.128.0.1"))
            )
        )
        assertEquals(
            InferredVpnBackend.UNKNOWN_EXTERNAL,
            VpnBackendHeuristic.inferFromAddresses(
                linkAddresses = listOf(InetAddress.getByName("10.10.0.5")),
                dnsServers = listOf(InetAddress.getByName("1.1.1.1"))
            )
        )
    }

    @Test
    fun tailscaleAndSocksIntents_matchExpectedContracts() {
        val dispatcher = RecordingIntentDispatcher()
        val controller = VpnController(dispatcher)

        val tsConnect = controller.buildTailscaleConnectIntent()
        assertEquals(VpnController.ACTION_TAILSCALE_CONNECT, tsConnect.action)
        assertEquals(VpnController.TAILSCALE_PACKAGE, tsConnect.`package`)
        assertEquals(VpnController.TAILSCALE_RECEIVER, tsConnect.component?.className)

        val socksConnect = controller.buildSocksWrapperConnectIntent("  london-socks ")
        assertEquals(VpnController.ACTION_SOCKS_WRAPPER_CONNECT, socksConnect.action)
        assertEquals(VpnController.SOCKS_WRAPPER_PACKAGE, socksConnect.`package`)
        assertEquals("london-socks", socksConnect.getStringExtra(VpnController.EXTRA_SOCKS_PROFILE_NAME))

        // Tellyport's own tunnels and Wi-Fi need no broadcast.
        assertNull(controller.buildConnectIntent(VpnBackend.WIREGUARD))
        assertNull(controller.buildConnectIntent(VpnBackend.MULLVAD))
    }

    @Test
    fun coldStartRedactedOwnerUid_tailscaleAlreadyConnectedVia100_64_takesFastPathWithoutDisconnectOrTimeout() = runTest {
        val dispatcher = RecordingIntentDispatcher()
        val controller = VpnController(dispatcher)
        // Cold start: persistedSession is null, ownerUid is unavailable/redacted,
        // but LinkProperties heuristic detects Tailscale 100.64.0.0/10!
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 100L,
                inferredBackend = InferredVpnBackend.TAILSCALE,
                ipv4Addresses = listOf("100.101.42.7")
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var persistedSession: ActiveVpnSession? = null

        val coordinator = ProfileActivationCoordinator(
            vpnController = controller,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = autoInjectingMockStarter(mockStatus),
            stopMockLocation = {},
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it }
        )

        val nyTailscale = RegionalProfile(
            id = "preset-ny",
            name = "New York",
            regionCode = "US",
            latitude = 40.7128,
            longitude = -74.0060,
            vpnBackend = VpnBackend.TAILSCALE,
            mappedPackages = listOf("com.cbs.ott"),
            autoLaunchApp = true
        )

        val result = coordinator.activate(nyTailscale)

        // Must take Already Satisfied Fast-Path: ZERO disconnect/connect broadcasts, no timeout,
        // mock location started, session persisted, and app launched immediately!
        assertTrue(result is ActivationProgress.Active)
        assertTrue("Expected zero VPN broadcasts on Tailscale fast-path", dispatcher.broadcasts.isEmpty())
        assertEquals("preset-ny", persistedSession?.profileId)
        assertEquals(VpnBackend.TAILSCALE, persistedSession?.vpnBackend)
        assertEquals(listOf("com.cbs.ott"), dispatcher.startedActivities.map { it.`package` })
    }

    @Test
    fun unattributedExternalVpnConflict_broadcastsDisconnectWaitsThenConnectsAndStabilizes() = runTest {
        val dispatcher = RecordingIntentDispatcher()
        val controller = VpnController(dispatcher)
        // Unattributed external VPN (e.g., 10.0.0.2 -> UNKNOWN_EXTERNAL, no persisted session).
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 500L,
                inferredBackend = InferredVpnBackend.UNKNOWN_EXTERNAL,
                ipv4Addresses = listOf("10.0.0.2")
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var persistedSession: ActiveVpnSession? = null

        val coordinator = ProfileActivationCoordinator(
            vpnController = controller,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = autoInjectingMockStarter(mockStatus),
            stopMockLocation = {},
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it }
        )

        val sydneyWg = RegionalProfile(
            id = "preset-sydney",
            name = "Sydney",
            regionCode = "AU",
            latitude = -33.8688,
            longitude = 151.2093,
            vpnBackend = VpnBackend.SOCKS_WRAPPER,
            tunnelName = "unifi-au-syd",
            mappedPackages = listOf("au.com.stan.and"),
            autoLaunchApp = true
        )

        val deferred = async {
            coordinator.activate(
                profile = sydneyWg,
                targetPackageOverride = "au.com.stan.and",
                clearTaskOnLaunch = true
            )
        }
        advanceTimeBy(500L)

        // Must have broadcast disconnect to Tailscale before connecting.
        assertEquals(1, dispatcher.broadcasts.size)
        assertEquals(VpnController.ACTION_TAILSCALE_DISCONNECT, dispatcher.broadcasts[0].action)
        assertTrue(dispatcher.startedActivities.isEmpty())

        // Simulate TRANSPORT_VPN dropping (onLost).
        vpnState.value = VpnConnectionState(isConnected = false, inferredBackend = InferredVpnBackend.NONE)
        runCurrent()

        // Coordinator now starts the SOCKS Wrapper profile.
        assertEquals(2, dispatcher.broadcasts.size)
        assertEquals(VpnController.ACTION_SOCKS_WRAPPER_CONNECT, dispatcher.broadcasts[1].action)
        assertEquals("unifi-au-syd", dispatcher.broadcasts[1].getStringExtra(VpnController.EXTRA_SOCKS_PROFILE_NAME))

        // Simulate the new tunnel coming up on handle 600.
        vpnState.value = VpnConnectionState(
            isConnected = true,
            networkHandle = 600L,
            inferredBackend = InferredVpnBackend.UNKNOWN_EXTERNAL
        )

        // Advance 250ms: still inside 500ms stabilization delay -> app must not launch yet.
        advanceTimeBy(250L)
        assertTrue(dispatcher.startedActivities.isEmpty())

        // Advance past 500ms stabilization delay -> app launches with CLEAR_TASK and session persisted!
        advanceTimeBy(300L)
        val result = deferred.await()

        assertTrue(result is ActivationProgress.Active)
        assertEquals("preset-sydney", persistedSession?.profileId)
        assertEquals(VpnBackend.SOCKS_WRAPPER, persistedSession?.vpnBackend)
        assertEquals("unifi-au-syd", persistedSession?.tunnelName)
        assertEquals(1, dispatcher.startedActivities.size)
        val launchedIntent = dispatcher.startedActivities.single()
        assertEquals("au.com.stan.and", launchedIntent.`package`)
        assertTrue((launchedIntent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK) != 0)
        assertTrue((launchedIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
    }

    @Test
    fun unconfiguredProfile_returnsWarningWithoutTouchingVpnOrLaunching() = runTest {
        val dispatcher = RecordingIntentDispatcher()
        val controller = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState())
        val mockStatus = MutableStateFlow(MockLocationStatus())

        val coordinator = ProfileActivationCoordinator(
            vpnController = controller,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = autoInjectingMockStarter(mockStatus),
            stopMockLocation = {}
        )

        val unconfigured = RegionalProfile(
            id = "preset-london",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.UNCONFIGURED,
            mappedPackages = listOf("bbc.iplayer.android"),
            autoLaunchApp = true
        )

        val result = coordinator.activate(unconfigured)
        assertTrue(result is ActivationProgress.Warning)
        assertTrue(dispatcher.broadcasts.isEmpty())
        assertTrue(dispatcher.startedActivities.isEmpty())
    }

    @Test
    fun cancellationDuringPendingSocksTunnel_stopsItAndClearsSession() = runTest {
        val dispatcher = RecordingIntentDispatcher()
        val controller = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var persistedSession: ActiveVpnSession? = null

        val coordinator = ProfileActivationCoordinator(
            vpnController = controller,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = autoInjectingMockStarter(mockStatus),
            stopMockLocation = {},
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it }
        )

        val wgProfile = RegionalProfile(
            id = "au-wg-named",
            name = "Sydney",
            regionCode = "AU",
            latitude = -33.8688,
            longitude = 151.2093,
            vpnBackend = VpnBackend.SOCKS_WRAPPER,
            tunnelName = "unifi-au-syd",
            mappedPackages = listOf("au.com.stan.and"),
            autoLaunchApp = true
        )

        val pendingJob = async { coordinator.activate(wgProfile) }
        advanceTimeBy(1_000L)
        assertEquals(VpnController.ACTION_SOCKS_WRAPPER_CONNECT, dispatcher.broadcasts.last().action)

        pendingJob.cancel()
        coordinator.deactivateAll()

        val wgStops = dispatcher.broadcasts.filter { it.action == VpnController.ACTION_SOCKS_WRAPPER_DISCONNECT }
        assertEquals(1, wgStops.size)
        assertNull(persistedSession)
        assertTrue(dispatcher.startedActivities.isEmpty())
    }

    @Test
    fun whenVpnDropsDuringMockLocationWait_skipsAppLaunchAndWarns() = runTest {
        val dispatcher = RecordingIntentDispatcher()
        val controller = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var capturedSessionId = -1L

        val coordinator = ProfileActivationCoordinator(
            vpnController = controller,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, sid -> capturedSessionId = sid },
            stopMockLocation = {},
            stabilizationDelayMs = 100L
        )

        val profile = RegionalProfile(
            id = "us-drop",
            name = "New York",
            regionCode = "US",
            latitude = 40.7128,
            longitude = -74.0060,
            vpnBackend = VpnBackend.TAILSCALE,
            mappedPackages = listOf("com.cbs.ott"),
            autoLaunchApp = true
        )

        val deferred = async { coordinator.activate(profile) }
        runCurrent()

        vpnState.value = VpnConnectionState(
            isConnected = true,
            networkHandle = 777L,
            inferredBackend = InferredVpnBackend.TAILSCALE
        )
        advanceTimeBy(300L)

        // VPN drops before first mock fix arrives.
        vpnState.value = VpnConnectionState(isConnected = false, inferredBackend = InferredVpnBackend.NONE)
        advanceTimeBy(100L)

        mockStatus.value = MockLocationStatus(
            isActive = true,
            sessionId = capturedSessionId,
            activeProfileId = profile.id,
            activeProfileName = profile.name,
            configuredLatitude = profile.latitude,
            configuredLongitude = profile.longitude,
            injectionCount = 1L
        )

        val result = deferred.await()
        assertTrue(result is ActivationProgress.Warning)
        assertTrue(dispatcher.startedActivities.isEmpty())
    }

    @Test
    fun newCoordinatorInstance_generatesUniqueSessionIdAndWaitsForFreshFix() = runTest {
        val dispatcher = RecordingIntentDispatcher()
        val controller = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())

        val profileV1 = RegionalProfile(
            id = "uk-none",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.NONE,
            mappedPackages = listOf("bbc.iplayer.android"),
            autoLaunchApp = true
        )

        var firstSessionId = -1L
        val coordinator1 = ProfileActivationCoordinator(
            vpnController = controller,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                firstSessionId = sid
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sid,
                    activeProfileId = profile.id,
                    activeProfileName = profile.name,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    injectionCount = 1L
                )
            },
            stopMockLocation = {}
        )
        assertTrue(coordinator1.activate(profileV1) is ActivationProgress.Active)
        assertEquals(1, dispatcher.startedActivities.size)

        // Recreate coordinator while service is still active on firstSessionId; edit coordinates.
        val profileV2 = profileV1.copy(latitude = 53.4808, longitude = -2.2426)
        var secondSessionId = -1L
        val coordinator2 = ProfileActivationCoordinator(
            vpnController = controller,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, sid -> secondSessionId = sid },
            stopMockLocation = {}
        )

        val deferred = async { coordinator2.activate(profileV2) }
        advanceTimeBy(500L)
        assertTrue(secondSessionId > firstSessionId)
        assertEquals(1, dispatcher.startedActivities.size)

        mockStatus.value = MockLocationStatus(
            isActive = true,
            sessionId = secondSessionId,
            activeProfileId = profileV2.id,
            activeProfileName = profileV2.name,
            configuredLatitude = profileV2.latitude,
            configuredLongitude = profileV2.longitude,
            injectionCount = 1L
        )
        assertTrue(deferred.await() is ActivationProgress.Active)
        assertEquals(2, dispatcher.startedActivities.size)
    }

    @Test
    fun openHelperApps_launchInstalledPackages() {
        val dispatcher = RecordingIntentDispatcher()
        val controller = VpnController(dispatcher)

        assertTrue(controller.openTailscaleApp())
        assertTrue(controller.openShizukuApp())
        assertFalse(controller.launchApp("com.not.installed"))
    }

    @Test
    fun stalePersistedWgSession_whenLiveVpnIsTailscale_rejectsFastPathTearsDownAndConnectsWg() = runTest {
        val dispatcher = RecordingIntentDispatcher()
        val controller = VpnController(dispatcher)
        // User switched externally to Tailscale (handle 700, 100.64.x) while Tellyport was dead,
        // leaving behind a stale persisted WG Tunnel session (handle 600).
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 700L,
                inferredBackend = InferredVpnBackend.TAILSCALE,
                ipv4Addresses = listOf("100.88.1.5")
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var persistedSession: ActiveVpnSession? = ActiveVpnSession(
            profileId = "preset-sydney",
            vpnBackend = VpnBackend.SOCKS_WRAPPER,
            tunnelName = "unifi-au-syd",
            networkHandle = 600L,
            activatedAtEpochMs = 1_000L
        )

        val coordinator = ProfileActivationCoordinator(
            vpnController = controller,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = autoInjectingMockStarter(mockStatus),
            stopMockLocation = {},
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it },
            stabilizationDelayMs = 100L
        )

        val sydneyWg = RegionalProfile(
            id = "preset-sydney",
            name = "Sydney",
            regionCode = "AU",
            latitude = -33.8688,
            longitude = 151.2093,
            vpnBackend = VpnBackend.SOCKS_WRAPPER,
            tunnelName = "unifi-au-syd",
            mappedPackages = listOf("au.com.stan.and"),
            autoLaunchApp = true
        )

        val deferred = async { coordinator.activate(sydneyWg) }
        advanceTimeBy(200L)

        // Must NOT take fast-path: stale session cleared, Tailscale & WG disconnects dispatched, app NOT launched yet.
        assertNull(persistedSession)
        assertTrue(dispatcher.broadcasts.any { it.action == VpnController.ACTION_TAILSCALE_DISCONNECT })
        assertTrue(dispatcher.startedActivities.isEmpty())

        // Tailscale drops, then WG Tunnel connects on handle 800.
        vpnState.value = VpnConnectionState(isConnected = false, inferredBackend = InferredVpnBackend.NONE)
        runCurrent()
        assertEquals(VpnController.ACTION_SOCKS_WRAPPER_CONNECT, dispatcher.broadcasts.last().action)

        vpnState.value = VpnConnectionState(
            isConnected = true,
            networkHandle = 800L,
            inferredBackend = InferredVpnBackend.UNKNOWN_EXTERNAL,
            ipv4Addresses = listOf("10.20.0.2")
        )
        advanceTimeBy(200L)

        val result = deferred.await()
        assertTrue(result is ActivationProgress.Active)
        assertEquals(800L, persistedSession?.networkHandle)
        assertEquals(listOf("au.com.stan.and"), dispatcher.startedActivities.map { it.`package` })
    }

    @Test
    fun validPersistedWgSession_withMatchingNetworkHandle_takesFastPathWithoutDisconnect() = runTest {
        val dispatcher = RecordingIntentDispatcher()
        val controller = VpnController(dispatcher)
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 600L,
                inferredBackend = InferredVpnBackend.UNKNOWN_EXTERNAL,
                ipv4Addresses = listOf("10.20.0.2")
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var persistedSession: ActiveVpnSession? = ActiveVpnSession(
            profileId = "preset-sydney",
            vpnBackend = VpnBackend.SOCKS_WRAPPER,
            tunnelName = "unifi-au-syd",
            networkHandle = 600L,
            activatedAtEpochMs = 1_000L
        )

        val coordinator = ProfileActivationCoordinator(
            vpnController = controller,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = autoInjectingMockStarter(mockStatus),
            stopMockLocation = {},
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it }
        )

        val sydneyWg = RegionalProfile(
            id = "preset-sydney",
            name = "Sydney",
            regionCode = "AU",
            latitude = -33.8688,
            longitude = 151.2093,
            vpnBackend = VpnBackend.SOCKS_WRAPPER,
            tunnelName = "unifi-au-syd",
            mappedPackages = listOf("au.com.stan.and"),
            autoLaunchApp = true
        )

        val result = coordinator.activate(sydneyWg)
        assertTrue(result is ActivationProgress.Active)
        assertTrue(dispatcher.broadcasts.isEmpty())
        assertEquals(600L, persistedSession?.networkHandle)
        assertEquals(listOf("au.com.stan.and"), dispatcher.startedActivities.map { it.`package` })
    }

    @Test
    fun whenVpnReplacedByDifferentNetworkDuringStabilization_rejectsAndSkipsLaunch() = runTest {
        val dispatcher = RecordingIntentDispatcher()
        val controller = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var persistedSession: ActiveVpnSession? = null

        val coordinator = ProfileActivationCoordinator(
            vpnController = controller,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = autoInjectingMockStarter(mockStatus),
            stopMockLocation = {},
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it },
            stabilizationDelayMs = 500L
        )

        val sydneyWg = RegionalProfile(
            id = "preset-sydney",
            name = "Sydney",
            regionCode = "AU",
            latitude = -33.8688,
            longitude = 151.2093,
            vpnBackend = VpnBackend.SOCKS_WRAPPER,
            tunnelName = "unifi-au-syd",
            mappedPackages = listOf("au.com.stan.and"),
            autoLaunchApp = true
        )

        val deferred = async { coordinator.activate(sydneyWg) }
        runCurrent()

        // Requested WG Tunnel connects on handle 800.
        vpnState.value = VpnConnectionState(
            isConnected = true,
            networkHandle = 800L,
            inferredBackend = InferredVpnBackend.UNKNOWN_EXTERNAL,
            ipv4Addresses = listOf("10.20.0.2")
        )
        advanceTimeBy(200L)

        // During stabilization, another VPN (Tailscale on handle 900) replaces it!
        vpnState.value = VpnConnectionState(
            isConnected = true,
            networkHandle = 900L,
            inferredBackend = InferredVpnBackend.TAILSCALE,
            ipv4Addresses = listOf("100.64.5.5")
        )
        advanceTimeBy(400L)

        val result = deferred.await()
        assertTrue(result is ActivationProgress.Warning)
        assertNull(persistedSession)
        assertTrue(dispatcher.startedActivities.isEmpty())
    }

    @Test
    fun editingAltitudeOrAccuracyOnActiveProfile_restartsMockLocationInsteadOfSkipping() = runTest {
        val dispatcher = RecordingIntentDispatcher()
        val controller = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val startedProfiles = mutableListOf<RegionalProfile>()

        val coordinator = ProfileActivationCoordinator(
            vpnController = controller,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = autoInjectingMockStarter(mockStatus, startedProfiles),
            stopMockLocation = {}
        )

        val baseProfile = RegionalProfile(
            id = "uk-edit-alt-acc",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            altitude = 12.0,
            accuracyMeters = 3.0f,
            vpnBackend = VpnBackend.NONE,
            autoLaunchApp = false
        )

        assertTrue(coordinator.activate(baseProfile) is ActivationProgress.Active)
        assertEquals(1, startedProfiles.size)

        // Identical profile -> mock location already satisfied, no restart.
        assertTrue(coordinator.activate(baseProfile) is ActivationProgress.Active)
        assertEquals(1, startedProfiles.size)

        // Altitude edited -> must restart mock location.
        val altitudeEdited = baseProfile.copy(altitude = 85.0)
        assertFalse(coordinator.isProfileCurrentlySatisfied(altitudeEdited))
        assertTrue(coordinator.activate(altitudeEdited) is ActivationProgress.Active)
        assertEquals(2, startedProfiles.size)
        assertEquals(85.0, startedProfiles.last().altitude, 1e-6)

        // Accuracy edited -> must restart mock location.
        val accuracyEdited = altitudeEdited.copy(accuracyMeters = 15.0f)
        assertFalse(coordinator.isProfileCurrentlySatisfied(accuracyEdited))
        assertTrue(coordinator.activate(accuracyEdited) is ActivationProgress.Active)
        assertEquals(3, startedProfiles.size)
        assertEquals(15.0f, startedProfiles.last().accuracyMeters, 1e-6f)
    }

    @Test
    fun profileThatLeavesTheLocationAlone_stopsMockLocation_andSwitchesOnlyTheVpn() = runTest {
        val dispatcher = RecordingIntentDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 600L,
                inferredBackend = InferredVpnBackend.UNKNOWN_EXTERNAL,
                ipv4Addresses = listOf("10.20.0.2")
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val mockStarts = mutableListOf<RegionalProfile>()
        var mockStops = 0
        var persistedSession: ActiveVpnSession? = null
        val coordinator = ProfileActivationCoordinator(
            pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L),
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = autoInjectingMockStarter(mockStatus, mockStarts),
            stopMockLocation = {
                mockStops++
                mockStatus.value = MockLocationStatus()
            },
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it }
        )
        // Sydney, set up with the same tunnel twice: one sets the location, one doesn't.
        val withLocation = wgSydney().copy(id = "syd-mock", mappedPackages = emptyList())
        val realLocation = wgSydney().copy(id = "syd-real", mappedPackages = emptyList(), setLocation = false)
        persistedSession = ActiveVpnSession(
            profileId = withLocation.id,
            vpnBackend = VpnBackend.SOCKS_WRAPPER,
            tunnelName = withLocation.tunnelName,
            networkHandle = 600L,
            activatedAtEpochMs = 1_000L,
            regionCode = "AU"
        )

        assertTrue(coordinator.activate(withLocation) is ActivationProgress.Active)
        assertEquals(listOf("syd-mock"), mockStarts.map { it.id })
        assertTrue(mockStatus.value.isActive)

        assertTrue(coordinator.activate(realLocation) is ActivationProgress.Active)
        // The mock location stopped, none started, and the tunnel was left alone.
        assertEquals(1, mockStops)
        assertEquals(listOf("syd-mock"), mockStarts.map { it.id })
        assertFalse(mockStatus.value.isActive)
        assertTrue(dispatcher.broadcasts.isEmpty())
        assertEquals("syd-real", persistedSession?.profileId)
        assertTrue(coordinator.isProfileCurrentlySatisfied(realLocation))
        assertFalse(coordinator.isProfileCurrentlySatisfied(withLocation))

        // And back: the location is set again, still on the same tunnel.
        assertTrue(coordinator.activate(withLocation) is ActivationProgress.Active)
        assertEquals(listOf("syd-mock", "syd-mock"), mockStarts.map { it.id })
        assertTrue(dispatcher.broadcasts.isEmpty())
    }

    @Test
    fun realLocationProfile_waitsForTheMockLocationToStop_beforeOpeningTheApp() = runTest {
        val dispatcher = RecordingIntentDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 600L,
                inferredBackend = InferredVpnBackend.UNKNOWN_EXTERNAL,
                ipv4Addresses = listOf("10.20.0.2")
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val stopRequested = CompletableDeferred<Unit>()
        var persistedSession: ActiveVpnSession? = ActiveVpnSession(
            profileId = "syd-mock",
            vpnBackend = VpnBackend.SOCKS_WRAPPER,
            tunnelName = wgSydney().tunnelName,
            networkHandle = 600L,
            regionCode = "AU"
        )
        val coordinator = ProfileActivationCoordinator(
            pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L),
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = autoInjectingMockStarter(mockStatus),
            // Like the real service: the stop is only a request, confirmed later.
            stopMockLocation = { stopRequested.complete(Unit) },
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it },
            mockLocationWaitTimeoutMs = 5_000L
        )
        val withLocation = wgSydney().copy(id = "syd-mock")
        val realLocation = wgSydney().copy(id = "syd-real", setLocation = false)
        coordinator.activate(withLocation)
        dispatcher.startedActivities.clear()

        val switching = async { coordinator.activate(realLocation) }
        stopRequested.await()
        runCurrent()
        // The old location is still set, so the app mustn't open yet.
        assertTrue(dispatcher.startedActivities.isEmpty())
        mockStatus.value = MockLocationStatus()
        assertTrue(switching.await() is ActivationProgress.Active)
        assertEquals(listOf("au.com.stan.and"), dispatcher.startedActivities.map { it.`package` })

        // A stop that never confirms keeps the app closed and says why.
        coordinator.activate(withLocation)
        dispatcher.startedActivities.clear()
        val stuck = coordinator.activate(realLocation)
        assertTrue(stuck is ActivationProgress.Warning)
        assertTrue((stuck as ActivationProgress.Warning).message, stuck.message.contains("didn't turn off"))
        assertTrue(dispatcher.startedActivities.isEmpty())
    }

    @Test
    fun realLocationProfile_stopsAMockLocationStillStarting_fromAReplacedSwitch() = runTest {
        val dispatcher = RecordingIntentDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 600L,
                inferredBackend = InferredVpnBackend.UNKNOWN_EXTERNAL,
                ipv4Addresses = listOf("10.20.0.2")
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val stopIds = mutableListOf<Long>()
        val pending = java.util.concurrent.atomic.AtomicLong(0L)
        var persistedSession: ActiveVpnSession? = ActiveVpnSession(
            profileId = "syd-mock",
            vpnBackend = VpnBackend.SOCKS_WRAPPER,
            tunnelName = wgSydney().tunnelName,
            networkHandle = 600L,
            regionCode = "AU"
        )
        val coordinator = ProfileActivationCoordinator(
            pendingMockStart = pending,
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            // The service hasn't registered its providers yet, so nothing shows as active.
            startMockLocation = { _, _ -> },
            stopMockLocation = { },
            stopMockLocationConfirmed = { id -> stopIds += id },
            isStopConfirmed = { status, id -> !status.isActive && status.stoppedRequestId == id },
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it },
            mockLocationWaitTimeoutMs = 5_000L
        )
        val withLocation = wgSydney().copy(id = "syd-mock")
        val realLocation = wgSydney().copy(id = "syd-real", setLocation = false)

        val replaced = async { coordinator.activate(withLocation) }
        runCurrent()
        replaced.cancel()

        // Opening its app mustn't skip the switch while that start may still land.
        assertFalse(coordinator.isProfileCurrentlySatisfied(realLocation))

        val switching = async { coordinator.activate(realLocation) }
        runCurrent()
        assertEquals(1, stopIds.size)
        assertTrue(dispatcher.startedActivities.isEmpty())
        mockStatus.value = MockLocationStatus(stoppedRequestId = stopIds.single())
        assertTrue(switching.await() is ActivationProgress.Active)
        assertEquals(listOf("au.com.stan.and"), dispatcher.startedActivities.map { it.`package` })

        // A start sent by another caller, like the quick city picker, is stopped too.
        pending.set(4242L)
        assertFalse(coordinator.isProfileCurrentlySatisfied(realLocation))
        val afterQuickCity = async { coordinator.activate(realLocation) }
        runCurrent()
        assertEquals(2, stopIds.size)
        mockStatus.value = MockLocationStatus(stoppedRequestId = stopIds.last())
        assertTrue(afterQuickCity.await() is ActivationProgress.Active)

        // Once that stop is confirmed, nothing is left to stop.
        dispatcher.startedActivities.clear()
        assertTrue(coordinator.isProfileCurrentlySatisfied(realLocation))
        assertTrue(coordinator.activate(realLocation) is ActivationProgress.Active)
        assertEquals(2, stopIds.size)
    }

    @Test
    fun anotherCountrysProfile_onTheSameTunnelName_stillReconnects() = runTest {
        val dispatcher = RecordingIntentDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 600L,
                inferredBackend = InferredVpnBackend.UNKNOWN_EXTERNAL,
                ipv4Addresses = listOf("10.20.0.2")
            )
        )
        val persisted = ActiveVpnSession(
            profileId = "syd",
            vpnBackend = VpnBackend.SOCKS_WRAPPER,
            tunnelName = wgSydney().tunnelName,
            networkHandle = 600L,
            regionCode = "AU"
        )
        val elsewhere = wgSydney().copy(id = "nz", regionCode = "NZ")
        assertFalse(isVpnAlreadySatisfied(vpnState.value, persisted, elsewhere))
        assertTrue(isVpnAlreadySatisfied(vpnState.value, persisted, wgSydney().copy(id = "syd-2")))
        // A session saved before profiles shared tunnels names no country, so only its own profile reuses it.
        assertFalse(isVpnAlreadySatisfied(vpnState.value, persisted.copy(regionCode = null), wgSydney().copy(id = "syd-2")))
        assertTrue(isVpnAlreadySatisfied(vpnState.value, persisted.copy(regionCode = null), wgSydney().copy(id = "syd")))
    }

    private fun wgSydney() = RegionalProfile(
        id = "preset-sydney",
        name = "Sydney",
        regionCode = "AU",
        latitude = -33.8688,
        longitude = 151.2093,
        vpnBackend = VpnBackend.SOCKS_WRAPPER,
        tunnelName = "unifi-au-syd",
        mappedPackages = listOf("au.com.stan.and"),
        autoLaunchApp = true
    )

    private fun coldStartCoordinator(
        vpnState: MutableStateFlow<VpnConnectionState>,
        sinceBootMs: Long
    ): ProfileActivationCoordinator {
        val mockStatus = MutableStateFlow(MockLocationStatus())
        return ProfileActivationCoordinator(
            vpnController = VpnController(RecordingIntentDispatcher()),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = autoInjectingMockStarter(mockStatus),
            stopMockLocation = { mockStatus.value = MockLocationStatus(isActive = false) },
            vpnWaitTimeoutMs = 8_000L,
            coldStartVpnWaitTimeoutMs = 20_000L,
            elapsedSinceBootMs = { sinceBootMs }
        )
    }

    @Test
    fun rightAfterBoot_waitsLongerForTheVpn_andConnectsAfterTheUsualTimeout() = runTest {
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val coordinator = coldStartCoordinator(vpnState, sinceBootMs = 60_000L)

        val result = async { coordinator.activate(wgSydney()) }
        advanceTimeBy(12_000L)
        assertFalse("Still waiting past the usual 8 s", result.isCompleted)
        vpnState.value = VpnConnectionState(isConnected = true, networkHandle = 7L)
        advanceUntilIdle()

        assertTrue(result.await() is ActivationProgress.Active)
    }

    @Test
    fun longAfterBoot_givesUpAfterTheUsualTimeout_andSaysHowLongItWaited() = runTest {
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val coordinator = coldStartCoordinator(vpnState, sinceBootMs = 60 * 60_000L)

        val result = coordinator.activate(wgSydney())

        assertTrue(result is ActivationProgress.Warning)
        assertTrue((result as ActivationProgress.Warning).message.contains("within 8 s"))
    }

    @Test
    fun waitingForTheVpn_countsDownTheSecondsLeft() = runTest {
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val coordinator = coldStartCoordinator(vpnState, sinceBootMs = 60 * 60_000L)

        val result = async { coordinator.activate(wgSydney()) }
        advanceTimeBy(500L)
        assertEquals(8, (coordinator.progress.value as ActivationProgress.InProgress).secondsLeft)
        advanceTimeBy(3_000L)
        assertEquals(5, (coordinator.progress.value as ActivationProgress.InProgress).secondsLeft)
        result.await()
    }

    @Test
    fun deactivateAll_cancelsAnotherCallersInFlightActivationImmediatelyBeforeTearingDown() = runTest {
        val dispatcher = RecordingIntentDispatcher()
        val controller = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var stopMockCount = 0

        val coordinator = ProfileActivationCoordinator(
            vpnController = controller,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = autoInjectingMockStarter(mockStatus),
            stopMockLocation = {
                stopMockCount++
                mockStatus.value = MockLocationStatus(isActive = false)
            },
            vpnWaitTimeoutMs = 8_000L
        )

        val sydneyWg = RegionalProfile(
            id = "preset-sydney",
            name = "Sydney",
            regionCode = "AU",
            latitude = -33.8688,
            longitude = 151.2093,
            vpnBackend = VpnBackend.SOCKS_WRAPPER,
            tunnelName = "unifi-au-syd",
            mappedPackages = listOf("au.com.stan.and"),
            autoLaunchApp = true
        )

        // Caller A (e.g., AccessibilityService) starts activation and blocks waiting for WG Tunnel.
        val callerA = async { coordinator.activate(sydneyWg) }
        runCurrent()
        assertTrue(coordinator.isActivatingProfile("preset-sydney"))

        // Caller B (e.g., UI Stop All) invokes deactivateAll() without holding Caller A's Job.
        // It must cancel Caller A immediately without waiting for the 8s VPN timeout!
        val callerB = async { coordinator.deactivateAll() }
        runCurrent()

        assertTrue(callerA.isCancelled)
        callerB.await()
        assertFalse(coordinator.isActivatingProfile("preset-sydney"))
        assertTrue(stopMockCount >= 1)
        val wgStop = dispatcher.broadcasts.last { it.action == VpnController.ACTION_SOCKS_WRAPPER_DISCONNECT }
        assertTrue(dispatcher.startedActivities.isEmpty())
    }

    @Test
    fun noVpnProfile_disconnectsAnotherProfilesTunnelBeforeLaunching() = runTest {
        val dispatcher = RecordingIntentDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 42L,
                inferredBackend = InferredVpnBackend.UNKNOWN_EXTERNAL
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var persisted: ActiveVpnSession? = ActiveVpnSession(
            profileId = "preset-sydney",
            vpnBackend = VpnBackend.SOCKS_WRAPPER,
            tunnelName = "unifi-au-syd",
            networkHandle = 42L
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = autoInjectingMockStarter(mockStatus),
            stopMockLocation = {},
            persistedSessionProvider = { persisted },
            persistActiveSession = { persisted = it }
        )
        val londonDirect = RegionalProfile(
            id = "uk-direct",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.NONE,
            mappedPackages = listOf("bbc.iplayer.android"),
            autoLaunchApp = true
        )

        assertFalse(coordinator.isProfileCurrentlySatisfied(londonDirect))

        val result = async { coordinator.activate(londonDirect) }
        runCurrent()
        assertTrue(dispatcher.startedActivities.isEmpty())
        val wgStop = dispatcher.broadcasts.last { it.action == VpnController.ACTION_SOCKS_WRAPPER_DISCONNECT }

        vpnState.value = VpnConnectionState(isConnected = false)
        assertTrue(result.await() is ActivationProgress.Active)
        assertNull(persisted)
        assertEquals(listOf("bbc.iplayer.android"), dispatcher.startedActivities.map { it.`package` })
        assertTrue(coordinator.isProfileCurrentlySatisfied(londonDirect))
    }

    @Test
    fun noVpnProfile_skipsLaunchWhenTunnelStaysUp() = runTest {
        val dispatcher = RecordingIntentDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 7L,
                inferredBackend = InferredVpnBackend.TAILSCALE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = autoInjectingMockStarter(mockStatus),
            stopMockLocation = {},
            teardownWaitTimeoutMs = 4_000L
        )
        val londonDirect = RegionalProfile(
            id = "uk-direct",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.NONE,
            mappedPackages = listOf("bbc.iplayer.android"),
            autoLaunchApp = true
        )

        val result = coordinator.activate(londonDirect)

        assertTrue(result is ActivationProgress.Warning)
        assertTrue(dispatcher.broadcasts.any { it.action == VpnController.ACTION_TAILSCALE_DISCONNECT })
        assertTrue(dispatcher.startedActivities.isEmpty())
        assertFalse(mockStatus.value.isActive)
    }

    @Test
    fun vpnConnectTimeout_turnsTheLocationOffAgain() = runTest {
        val dispatcher = RecordingIntentDispatcher()
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = autoInjectingMockStarter(mockStatus),
            stopMockLocation = { mockStatus.value = MockLocationStatus() },
            vpnWaitTimeoutMs = 1_000L,
            stabilizationDelayMs = 0L
        )
        val profile = RegionalProfile(
            id = "uk-ts",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.TAILSCALE,
            mappedPackages = listOf("bbc.iplayer.android"),
            autoLaunchApp = true,
            setLocation = true
        )

        val result = coordinator.activate(profile)

        assertTrue("$result", result is ActivationProgress.Warning)
        assertEquals(result, coordinator.progress.value)
        assertFalse(mockStatus.value.isActive)
    }

    @Test
    fun vpnDroppedDuringCountryCheck_turnsTheLocationOffAgain() = runTest {
        val dispatcher = RecordingIntentDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 42L,
                inferredBackend = InferredVpnBackend.TAILSCALE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = autoInjectingMockStarter(mockStatus),
            stopMockLocation = { mockStatus.value = MockLocationStatus() },
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode(): String {
                    vpnState.value = VpnConnectionState(isConnected = false)
                    return "GB"
                }
            }),
            stabilizationDelayMs = 0L
        )
        val profile = RegionalProfile(
            id = "uk-ts",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.TAILSCALE,
            mappedPackages = listOf("bbc.iplayer.android"),
            autoLaunchApp = true,
            setLocation = true
        )

        val result = coordinator.activate(profile)

        assertTrue("$result", result is ActivationProgress.Warning)
        assertEquals(result, coordinator.progress.value)
        assertFalse(mockStatus.value.isActive)
    }
}
