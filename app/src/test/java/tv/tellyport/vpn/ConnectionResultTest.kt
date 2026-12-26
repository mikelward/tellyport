package tv.tellyport.vpn

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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
import tv.tellyport.location.MockLocationStatus
import tv.tellyport.vpn.ProfileActivationCoordinator.ConnectionResult

/** What a switch notes about whose connection worked, for the Friends screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConnectionResultTest {

    private class Dispatcher : IntentDispatcher {
        override fun sendBroadcast(intent: Intent) = Unit
        override fun startActivity(intent: Intent) = true
        override fun resolveLaunchIntent(packageName: String): Intent? = null
    }

    private val sams = WireGuardServer("us-boston-1", "[Interface]\n# sam")
    private val kits = WireGuardServer("us-boston-2", "[Interface]\n# kit")
    private val boston = RegionalProfile(
        id = "boston", name = "Boston", regionCode = "US", latitude = 42.36, longitude = -71.06,
        vpnBackend = VpnBackend.WIREGUARD, servers = listOf(sams, kits), setLocation = false
    )

    private val vpn = MutableStateFlow(VpnConnectionState())
    private val engine = FakeBuiltInWireGuard(vpn)
    private var session: ActiveVpnSession? = null
    private var egress: EgressInfo? = EgressInfo("US", VpnExit(city = "Boston", latitude = 42.36, longitude = -71.06))
    private var online = true
    private var record: suspend (ConnectionResult) -> Unit = { results += it }
    private val results = mutableListOf<ConnectionResult>()

    private fun coordinator() = ProfileActivationCoordinator(
        vpnController = VpnController(Dispatcher()),
        vpnStateFlow = vpn,
        refreshLiveVpnState = { vpn.value },
        mockLocationStatusFlow = MutableStateFlow(MockLocationStatus()),
        startMockLocation = { _, _ -> },
        stopMockLocation = {},
        persistedSessionProvider = { session },
        persistActiveSession = { session = it },
        verifyEgressCountryProvider = { true },
        egressCountryVerifier = EgressCountryVerifier(object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode() = egress?.countryCode
            override suspend fun fetchEgress() = egress
        }),
        builtInWireGuard = engine,
        builtInServers = { BuiltInServers(it.servers) },
        recordConnection = { record(it) },
        hasDirectInternet = { online },
        handshakeTimeoutMs = 500,
        handshakePollMs = 10,
        stabilizationDelayMs = 0,
        vpnWaitTimeoutMs = 500
    )

    private fun worked(name: String, city: String? = null, country: String? = null) =
        ConnectionResult(
            profileId = "boston",
            name = name,
            worked = true,
            city = city,
            countryCode = country,
            configKey = boston.servers.firstOrNull { it.name == name }?.config?.let { tv.tellyport.data.wireGuardConfigKey(it) }
        )

    @Test
    fun aSwitch_notesTheServerThatDidntAnswer_andWhereTheNextCameOut() = runTest {
        engine.answering = setOf(kits.name)
        coordinator().activate(boston)
        assertEquals(
            listOf(ConnectionResult("boston", sams.name, false), worked(kits.name), worked(kits.name, "Boston", "US")),
            results
        )
    }

    @Test
    fun withNoInternetHere_aFailureIsNobodysFault() = runTest {
        online = false
        coordinator().activate(boston)
        assertTrue(results.isEmpty())
    }

    @Test
    fun aConnectionInTheWrongCountry_stillWorked_fromThere() = runTest {
        engine.answering = setOf(sams.name)
        egress = EgressInfo("CA", VpnExit(city = "Toronto"))
        coordinator().activate(boston)
        assertEquals(
            listOf(worked(sams.name), worked(sams.name, "Toronto", "CA"), ConnectionResult("boston", kits.name, false)),
            results
        )
    }

    @Test
    fun aTest_countsForTheProfileItTested_andTurnsItOffAgain() = runTest {
        engine.answering = setOf(sams.name)
        coordinator().detectLocation(boston.copy(servers = listOf(sams)))
        assertEquals(listOf(worked(sams.name), worked(sams.name, "Boston", "US")), results)
        assertEquals(null, engine.runningServer.value)

        results.clear()
        engine.answering = emptySet()
        val failed = coordinator().detectLocation(boston.copy(servers = listOf(sams)))
        assertEquals(listOf(ConnectionResult("boston", sams.name, false)), results)
        assertEquals(false, (failed as ProfileActivationCoordinator.DetectLocationResult.Failed).connected)
    }

    @Test
    fun theTailscaleApp_countsForNobody_asItMayUseAnotherExitNode() = runTest {
        vpn.value = VpnConnectionState(isConnected = true, inferredBackend = InferredVpnBackend.TAILSCALE, networkHandle = 7L)
        val external = boston.copy(vpnBackend = VpnBackend.TAILSCALE, tunnelName = "sams-pi", servers = emptyList())
        assertTrue(coordinator().activate(external) is ActivationProgress.Active)
        assertTrue(results.isEmpty())
    }

    @Test
    fun aNoteThatCantBeSaved_doesntStopTheSwitch() = runTest {
        engine.answering = setOf(sams.name)
        record = { throw java.io.IOException("disk full") }
        assertTrue(coordinator().activate(boston) is ActivationProgress.Active)
    }

    @Test
    fun egressCheck_includesProviderInConnectionResult() = runTest {
        engine.answering = setOf(sams.name)
        egress = EgressInfo("US", VpnExit(city = "Boston", provider = "Tzulo, Inc."))
        assertTrue(coordinator().activate(boston) is ActivationProgress.Active)
        assertEquals("Tzulo, Inc.", results.last().provider)
        assertEquals(tv.tellyport.data.wireGuardConfigKey(sams.config), results.last().configKey)
    }
}
