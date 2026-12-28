package tv.tellyport.vpn

import android.content.Intent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.location.MockLocationStatus
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PostConnectLocationRefreshTest {

    private class RecordingDispatcher(
        private val events: MutableList<String>
    ) : IntentDispatcher {
        override fun sendBroadcast(intent: Intent) {}
        override fun startActivity(intent: Intent): Boolean {
            val pkg = intent.`package`
            if (pkg != null) events += "launch:$pkg"
            return true
        }

        override fun resolveLaunchIntent(packageName: String): Intent =
            Intent(Intent.ACTION_MAIN).setPackage(packageName)
    }

    private fun testProfile() = RegionalProfile(
        id = "uk-london",
        name = "London",
        regionCode = "GB",
        latitude = 51.5074,
        longitude = -0.1278,
        vpnBackend = VpnBackend.TAILSCALE,
        mappedPackages = listOf("bbc.iplayer.android")
    )

    @Test
    fun activate_requestsLocationAfterConnectAndCountryCheckBeforeLaunchingApp() = runTest {
        val events = mutableListOf<String>()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 77L,
                inferredBackend = InferredVpnBackend.TAILSCALE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(RecordingDispatcher(events)),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sessionId ->
                events += "mockStart"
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
            stopMockLocation = {},
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(
                lookup = object : EgressCountryLookup {
                    override suspend fun fetchEgressCountryCode(): String {
                        events += "countryCheck"
                        return "GB"
                    }
                }
            ),
            requestLocationAfterConnectProvider = { true },
            requestSystemLocation = { events += "requestLocation" },
            pendingMockStart = AtomicLong(0L)
        )

        val result = coordinator.activate(testProfile(), targetPackageOverride = "bbc.iplayer.android")

        assertTrue(result is ActivationProgress.Active)
        assertEquals(
            listOf("mockStart", "countryCheck", "requestLocation", "launch:bbc.iplayer.android"),
            events
        )
    }

    @Test
    fun activate_skipsLocationRequestWhenSettingIsOff() = runTest {
        val events = mutableListOf<String>()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 77L,
                inferredBackend = InferredVpnBackend.TAILSCALE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(RecordingDispatcher(events)),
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
            stopMockLocation = {},
            requestLocationAfterConnectProvider = { false },
            requestSystemLocation = { events += "requestLocation" },
            pendingMockStart = AtomicLong(0L)
        )

        val result = coordinator.activate(testProfile(), targetPackageOverride = "bbc.iplayer.android")

        assertTrue(result is ActivationProgress.Active)
        assertEquals(listOf("launch:bbc.iplayer.android"), events)
    }

    @Test
    fun activate_skipsLocationRequestWhenCountryCheckFails() = runTest {
        val events = mutableListOf<String>()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 77L,
                inferredBackend = InferredVpnBackend.TAILSCALE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(RecordingDispatcher(events)),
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
            stopMockLocation = {},
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(
                lookup = object : EgressCountryLookup {
                    override suspend fun fetchEgressCountryCode(): String = "US"
                }
            ),
            requestLocationAfterConnectProvider = { true },
            requestSystemLocation = { events += "requestLocation" },
            pendingMockStart = AtomicLong(0L)
        )

        val result = coordinator.activate(testProfile(), targetPackageOverride = "bbc.iplayer.android")

        assertTrue(result is ActivationProgress.Warning)
        assertTrue("Expected no location request on failed country check, got: $events", events.isEmpty())
    }

    @Test
    fun activate_abortsLaunchWhenVpnDropsDuringLocationRefresh() = runTest {
        val events = mutableListOf<String>()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 77L,
                inferredBackend = InferredVpnBackend.TAILSCALE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(RecordingDispatcher(events)),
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
            stopMockLocation = { mockStatus.value = MockLocationStatus() },
            stopMockLocationConfirmed = { stopId ->
                mockStatus.value = MockLocationStatus(stoppedRequestId = stopId)
            },
            isStopConfirmed = { status, stopId -> !status.isActive && status.stoppedRequestId == stopId },
            requestLocationAfterConnectProvider = { true },
            requestSystemLocation = {
                events += "requestLocation"
                vpnState.value = VpnConnectionState(isConnected = false)
            },
            pendingMockStart = AtomicLong(0L)
        )

        val result = coordinator.activate(testProfile(), targetPackageOverride = "bbc.iplayer.android")

        assertTrue(result is ActivationProgress.Warning)
        assertEquals(listOf("requestLocation"), events)
    }

    @Test
    fun activate_abortsLaunchWhenMockLocationStopsDuringLocationRefresh() = runTest {
        val events = mutableListOf<String>()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 77L,
                inferredBackend = InferredVpnBackend.TAILSCALE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(RecordingDispatcher(events)),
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
            stopMockLocation = {},
            requestLocationAfterConnectProvider = { true },
            requestSystemLocation = {
                events += "requestLocation"
                mockStatus.value = MockLocationStatus(isActive = false)
            },
            pendingMockStart = AtomicLong(0L)
        )

        val result = coordinator.activate(testProfile(), targetPackageOverride = "bbc.iplayer.android")

        assertTrue(result is ActivationProgress.Warning)
        assertEquals(listOf("requestLocation"), events)
    }

    @Test
    fun activate_abortsLocalBypassWhenVpnAppearsDuringLocationRefresh() = runTest {
        val events = mutableListOf<String>()
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(RecordingDispatcher(events)),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, _ -> },
            stopMockLocation = {},
            verifyEgressCountryProvider = { true },
            useLocalConnectionInRightCountryProvider = { true },
            currentDirectNetworkHandle = { 99L },
            egressCountryVerifier = EgressCountryVerifier(
                lookup = object : EgressCountryLookup {
                    override suspend fun fetchEgressCountryCode(): String = "GB"
                }
            ),
            requestLocationAfterConnectProvider = { true },
            requestSystemLocation = {
                events += "requestLocation"
                vpnState.value = VpnConnectionState(
                    isConnected = true,
                    networkHandle = 500L,
                    inferredBackend = InferredVpnBackend.TAILSCALE
                )
            },
            pendingMockStart = AtomicLong(0L)
        )

        val result = coordinator.activate(
            testProfile(),
            targetPackageOverride = "bbc.iplayer.android",
            allowLocalBypass = true
        )

        assertTrue(result is ActivationProgress.Warning)
        assertEquals(listOf("requestLocation"), events)
    }
}
