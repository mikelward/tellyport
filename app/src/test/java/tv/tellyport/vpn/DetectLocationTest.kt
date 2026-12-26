package tv.tellyport.vpn

import android.content.Intent
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import tv.tellyport.data.ActiveVpnSession
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.VpnExit
import tv.tellyport.data.WireGuardServer
import tv.tellyport.location.MockLocationState
import tv.tellyport.location.MockLocationStatus

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DetectLocationTest {

    private class Dispatcher : IntentDispatcher {
        val opened = mutableListOf<String?>()
        override fun sendBroadcast(intent: Intent) = Unit
        override fun startActivity(intent: Intent): Boolean {
            opened += intent.`package`
            return true
        }
        override fun resolveLaunchIntent(packageName: String) =
            Intent(Intent.ACTION_MAIN).apply { `package` = packageName }
    }

    private val nyServer = WireGuardServer("us-nyc-wg-001", "[Interface]\n# nyc")
    private val ukServer = WireGuardServer("gb-lon-wg-001", "[Interface]\n# lon")

    private val previousNyProfile = RegionalProfile(
        id = "us",
        name = "New York",
        regionCode = "US",
        latitude = 40.7128,
        longitude = -74.0060,
        vpnBackend = VpnBackend.WIREGUARD,
        servers = listOf(nyServer),
        mappedPackages = listOf("com.hulu.livingroomplus"),
        setLocation = true,
        autoLaunchApp = true
    )

    private val draftUkProfile = RegionalProfile(
        id = "__draft__",
        name = "WireGuard",
        regionCode = "",
        latitude = 0.0,
        longitude = 0.0,
        vpnBackend = VpnBackend.WIREGUARD,
        servers = listOf(ukServer),
        setLocation = false
    )

    @Test
    fun detectLocation_connectsProbesSnapsToMetroLeavesMockUntouchedAndRevertsToPreviousProfile() = runTest {
        val vpn = MutableStateFlow(VpnConnectionState())
        val mock = MutableStateFlow(
            MockLocationStatus(
                isActive = true,
                sessionId = 1L,
                activeProfileId = previousNyProfile.id,
                activeProfileName = previousNyProfile.name,
                configuredLatitude = previousNyProfile.latitude,
                configuredLongitude = previousNyProfile.longitude,
                lastInjectedLatitude = previousNyProfile.latitude,
                lastInjectedLongitude = previousNyProfile.longitude,
                injectionCount = 1L
            )
        )
        val engine = FakeBuiltInWireGuard(vpn, answering = setOf(nyServer.name, ukServer.name))
        val dispatcher = Dispatcher()
        var session: ActiveVpnSession? = null
        var mockStarts = 0
        var mockStops = 0

        val lookup = object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String = "GB"
            override suspend fun fetchEgress(): EgressInfo {
                return if (engine.runningServer.value == ukServer.name) {
                    EgressInfo(
                        countryCode = "GB",
                        exit = VpnExit(
                            city = "Kensington",
                            countryCode = "GB",
                            latitude = 51.50,
                            longitude = -0.19
                        )
                    )
                } else {
                    EgressInfo(
                        countryCode = "US",
                        exit = VpnExit(
                            city = "New York",
                            countryCode = "US",
                            latitude = 40.71,
                            longitude = -74.01
                        )
                    )
                }
            }
        }

        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpn,
            refreshLiveVpnState = { vpn.value },
            mockLocationStatusFlow = mock,
            startMockLocation = { _, _ -> mockStarts++ },
            stopMockLocation = { mockStops++ },
            persistedSessionProvider = { session },
            persistActiveSession = { session = it },
            egressCountryVerifier = EgressCountryVerifier(lookup),
            builtInWireGuard = engine,
            builtInServers = { profile -> BuiltInServers(profile.servers) },
            handshakeTimeoutMs = 500,
            handshakePollMs = 10,
            stabilizationDelayMs = 0,
            vpnWaitTimeoutMs = 500
        )

        // Start on the previous NY profile first.
        engine.start(nyServer.name, nyServer.config)
        session = ActiveVpnSession(
            profileId = previousNyProfile.id,
            vpnBackend = VpnBackend.WIREGUARD,
            tunnelName = nyServer.name,
            regionCode = "US",
            networkHandle = vpn.value.networkHandle
        )

        val result = coordinator.detectLocation(draftUkProfile, previousProfile = previousNyProfile)

        assertTrue("Expected Found, got $result", result is ProfileActivationCoordinator.DetectLocationResult.Found)
        val place = (result as ProfileActivationCoordinator.DetectLocationResult.Found).place
        assertEquals("London", place.label)
        assertEquals("UK", place.regionCode)
        // Mock location was never started or stopped during the probe or revert.
        assertEquals(0, mockStarts)
        assertEquals(0, mockStops)
        // Reverting never launches the previous profile's mapped app even with autoLaunchApp = true.
        assertTrue(dispatcher.opened.isEmpty())
        // Reverted back to the previous NY profile's tunnel.
        assertEquals(nyServer.name, engine.runningServer.value)
        assertEquals(previousNyProfile.id, session?.profileId)
    }

    @Test
    fun detectLocation_withoutPreviousProfile_disconnectsTemporaryTunnelAndPreservesMockLocation() = runTest {
        val vpn = MutableStateFlow(VpnConnectionState())
        val mock = MutableStateFlow(MockLocationStatus(isActive = true, sessionId = 1L, activeProfileId = "local"))
        val engine = FakeBuiltInWireGuard(vpn, answering = setOf(ukServer.name))
        var session: ActiveVpnSession? = null
        var mockStops = 0

        val lookup = object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String = "GB"
            override suspend fun fetchEgress(): EgressInfo = EgressInfo(
                countryCode = "GB",
                exit = VpnExit(countryCode = "GB")
            )
        }

        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(Dispatcher()),
            vpnStateFlow = vpn,
            refreshLiveVpnState = { vpn.value },
            mockLocationStatusFlow = mock,
            startMockLocation = { _, _ -> },
            stopMockLocation = { mockStops++ },
            persistedSessionProvider = { session },
            persistActiveSession = { session = it },
            egressCountryVerifier = EgressCountryVerifier(lookup),
            builtInWireGuard = engine,
            builtInServers = { profile -> BuiltInServers(profile.servers) },
            handshakeTimeoutMs = 500,
            handshakePollMs = 10,
            stabilizationDelayMs = 0,
            vpnWaitTimeoutMs = 500
        )

        val result = coordinator.detectLocation(draftUkProfile, previousProfile = null)

        assertEquals(
            ProfileActivationCoordinator.DetectLocationResult.CountryOnly("UK"),
            result
        )
        assertNull(engine.runningServer.value)
        assertFalse(vpn.value.isConnected)
        assertNull(session)
        // Existing mock location (e.g. from a No VPN profile) stays untouched on probe teardown.
        assertEquals(0, mockStops)
    }

    @Test
    fun detectLocation_rejectsResultWhenVpnDropsDuringLookup() = runTest {
        val vpn = MutableStateFlow(VpnConnectionState())
        val mock = MutableStateFlow(MockLocationStatus())
        val engine = FakeBuiltInWireGuard(vpn, answering = setOf(ukServer.name))
        var session: ActiveVpnSession? = null

        val lookup = object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String = "US"
            override suspend fun fetchEgress(): EgressInfo {
                // Simulate the VPN tunnel dropping mid-lookup so fallback hits the home connection.
                engine.stop()
                return EgressInfo(
                    countryCode = "US",
                    exit = VpnExit(city = "New York", countryCode = "US", latitude = 40.71, longitude = -74.01)
                )
            }
        }

        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(Dispatcher()),
            vpnStateFlow = vpn,
            refreshLiveVpnState = { vpn.value },
            mockLocationStatusFlow = mock,
            startMockLocation = { _, _ -> },
            stopMockLocation = {},
            persistedSessionProvider = { session },
            persistActiveSession = { session = it },
            egressCountryVerifier = EgressCountryVerifier(lookup),
            builtInWireGuard = engine,
            builtInServers = { profile -> BuiltInServers(profile.servers) },
            handshakeTimeoutMs = 500,
            handshakePollMs = 10,
            stabilizationDelayMs = 0,
            vpnWaitTimeoutMs = 500
        )

        val result = coordinator.detectLocation(draftUkProfile, previousProfile = null)
        assertTrue("Expected Failed on mid-lookup drop, got $result", result is ProfileActivationCoordinator.DetectLocationResult.Failed)
    }

    @Test
    fun detectLocation_picksNoCountry_whenTheVpnComesOutInTwo() = runTest {
        val vpn = MutableStateFlow(VpnConnectionState())
        val engine = FakeBuiltInWireGuard(vpn, answering = setOf(ukServer.name))
        var session: ActiveVpnSession? = null
        val lookup = object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String = "GB"
            override suspend fun fetchEgress() =
                EgressInfo("GB", VpnExit(ip = "203.0.113.5", otherIp = "2001:db8::1", otherCountryCode = "US"))
        }
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(Dispatcher()),
            vpnStateFlow = vpn,
            refreshLiveVpnState = { vpn.value },
            mockLocationStatusFlow = MutableStateFlow(MockLocationStatus()),
            startMockLocation = { _, _ -> },
            stopMockLocation = {},
            persistedSessionProvider = { session },
            persistActiveSession = { session = it },
            egressCountryVerifier = EgressCountryVerifier(lookup),
            builtInWireGuard = engine,
            builtInServers = { profile -> BuiltInServers(profile.servers) },
            handshakeTimeoutMs = 500,
            handshakePollMs = 10,
            stabilizationDelayMs = 0,
            vpnWaitTimeoutMs = 500
        )
        val result = coordinator.detectLocation(draftUkProfile, previousProfile = null)
        assertTrue("Expected Failed, got $result", result is ProfileActivationCoordinator.DetectLocationResult.Failed)
        assertFalse(vpn.value.isConnected)
    }

    @Test
    fun detectLocation_afterWrongCountryProfile_turnsItsMockLocationOffWithItsVpn() = runTest {
        val vpn = MutableStateFlow(VpnConnectionState())
        val mock = MutableStateFlow(MockLocationStatus())
        val engine = FakeBuiltInWireGuard(vpn, answering = setOf(nyServer.name, ukServer.name))
        var session: ActiveVpnSession? = null

        // Every server comes out in the Netherlands, so New York fails its country check.
        val lookup = object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String = "NL"
            override suspend fun fetchEgress(): EgressInfo =
                EgressInfo(countryCode = "NL", exit = VpnExit(countryCode = "NL"))
        }

        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(Dispatcher()),
            vpnStateFlow = vpn,
            refreshLiveVpnState = { vpn.value },
            mockLocationStatusFlow = mock,
            startMockLocation = { profile, sessionId ->
                mock.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sessionId,
                    activeProfileId = profile.id,
                    activeProfileName = profile.name,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    lastInjectedLatitude = profile.latitude,
                    lastInjectedLongitude = profile.longitude,
                    injectionCount = 1L
                )
            },
            stopMockLocation = { mock.value = MockLocationStatus() },
            persistedSessionProvider = { session },
            persistActiveSession = { session = it },
            egressCountryVerifier = EgressCountryVerifier(lookup),
            verifyEgressCountryProvider = { true },
            builtInWireGuard = engine,
            builtInServers = { profile -> BuiltInServers(profile.servers) },
            handshakeTimeoutMs = 500,
            handshakePollMs = 10,
            stabilizationDelayMs = 0,
            vpnWaitTimeoutMs = 500
        )

        coordinator.activate(previousNyProfile)
        assertNull("The wrong country leaves no session", session)
        assertTrue(mock.value.isActive)

        coordinator.detectLocation(draftUkProfile, resolvePreviousProfile = { previousNyProfile })

        assertNull(engine.runningServer.value)
        assertFalse("New York's location stayed on without its VPN", mock.value.isActive)
    }
}
