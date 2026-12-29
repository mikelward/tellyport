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
import tv.tellyport.data.WireGuardServer
import tv.tellyport.location.MockLocationStatus
import tv.tellyport.log.TellyportLog

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BuiltInWireGuardActivationTest {

    private class Dispatcher : IntentDispatcher {
        val opened = mutableListOf<String?>()
        override fun sendBroadcast(intent: Intent) = Unit
        override fun startActivity(intent: Intent): Boolean {
            opened += intent.`package`
            return true
        }
        override fun resolveLaunchIntent(packageName: String) = Intent(Intent.ACTION_MAIN).apply { `package` = packageName }
    }

    private val servers = listOf(
        WireGuardServer("gb-lon-wg-001", "[Interface]\n# one"),
        WireGuardServer("gb-lon-wg-002", "[Interface]\n# two"),
        WireGuardServer("gb-lon-wg-003", "[Interface]\n# three"),
        WireGuardServer("gb-lon-wg-004", "[Interface]\n# four")
    )

    private val london = RegionalProfile(
        id = "uk",
        name = "London",
        regionCode = "UK",
        latitude = 51.5,
        longitude = -0.12,
        vpnBackend = VpnBackend.WIREGUARD,
        servers = servers,
        mappedPackages = listOf("bbc.iplayer.android"),
        autoLaunchApp = true
    )

    private inner class Device(answering: Set<String>, problem: String? = null) {
        val vpn = MutableStateFlow(VpnConnectionState())
        val mock = MutableStateFlow(MockLocationStatus())
        val engine = FakeBuiltInWireGuard(vpn, answering)
        val dispatcher = Dispatcher()
        var session: ActiveVpnSession? = null
        val remembered = mutableListOf<Pair<String, String>>()
        /** Runs while the servers are being fetched, as Mullvad's list can be. */
        var whileFetchingServers: () -> Unit = {}
        var lastServerFirst = false
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpn,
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
            builtInWireGuard = engine,
            builtInServers = { profile ->
                whileFetchingServers()
                val last = remembered.lastOrNull()?.second.takeIf { lastServerFirst }
                BuiltInServers(if (problem == null) profile.servers.sortedByDescending { it.name == last } else emptyList(), problem)
            },
            rememberServer = { profileId, server -> remembered += profileId to server },
            stabilizationDelayMs = 0L
        )
    }

    @Test
    fun aServerThatAnswers_isUsed_remembered_andTheAppOpens() = runTest {
        val device = Device(answering = setOf("gb-lon-wg-001"))
        val result = device.coordinator.activate(london)
        assertTrue(result.toString(), result is ActivationProgress.Active)
        assertEquals(listOf("gb-lon-wg-001"), device.engine.started)
        assertEquals(listOf("uk" to "gb-lon-wg-001"), device.remembered)
        assertEquals("gb-lon-wg-001", device.session?.tunnelName)
        assertEquals(VpnBackend.WIREGUARD, device.session?.vpnBackend)
        assertEquals(listOf("bbc.iplayer.android"), device.dispatcher.opened)
    }

    @Test
    fun aServerThatDoesntAnswer_fallsBackToTheNext() = runTest {
        val device = Device(answering = setOf("gb-lon-wg-002"))
        val result = device.coordinator.activate(london)
        assertTrue(result.toString(), result is ActivationProgress.Active)
        assertEquals(listOf("gb-lon-wg-001", "gb-lon-wg-002"), device.engine.started)
        assertEquals("gb-lon-wg-002", device.session?.tunnelName)
    }

    @Test
    fun aServerThatWontStart_fallsBackToTheNext() = runTest {
        val device = Device(answering = setOf("gb-lon-wg-002"))
        device.engine.startError = { if (it == "gb-lon-wg-001") WireGuardStartError.BAD_CONFIG else null }
        assertTrue(device.coordinator.activate(london) is ActivationProgress.Active)
        assertEquals("gb-lon-wg-002", device.session?.tunnelName)
    }

    @Test
    fun whenNoServerAnswers_itTriesThree_stopsTheTunnel_andOpensNothing() = runTest {
        val device = Device(answering = emptySet())
        val result = device.coordinator.activate(london)
        result as ActivationProgress.Warning
        assertTrue(result.message, result.message.contains("any of 3 servers"))
        assertEquals(3, device.engine.started.size)
        assertNull(device.engine.runningServer.value)
        assertNull(device.session)
        assertTrue(device.remembered.isEmpty())
        assertTrue(device.dispatcher.opened.isEmpty())
    }

    @Test
    fun withoutTheVpnPermission_itSaysSo_andStartsNothing() = runTest {
        val device = Device(answering = setOf("gb-lon-wg-001"))
        device.engine.allowed = false
        val result = device.coordinator.activate(london)
        result as ActivationProgress.Warning
        assertTrue(result.message, result.message.contains("Allow Tellyport's VPN"))
        assertTrue(device.engine.started.isEmpty())
        assertTrue(device.dispatcher.opened.isEmpty())
    }

    @Test
    fun withNoServers_itSaysWhy() = runTest {
        val device = Device(answering = emptySet(), problem = "Sign in to Mullvad first, in Settings under VPN accounts.")
        val result = device.coordinator.activate(london)
        result as ActivationProgress.Warning
        assertEquals("Sign in to Mullvad first, in Settings under VPN accounts.", result.message)
        assertTrue(device.engine.started.isEmpty())
    }

    @Test
    fun turningTheProfileOff_stopsTheTunnel() = runTest {
        val device = Device(answering = setOf("gb-lon-wg-001"))
        device.coordinator.activate(london)
        device.coordinator.deactivateAll()
        assertNull(device.engine.runningServer.value)
        assertNull(device.session)
    }

    @Test
    fun aProfileAlreadyOnItsServer_isntReconnected() = runTest {
        val device = Device(answering = setOf("gb-lon-wg-001"))
        device.coordinator.activate(london)
        device.coordinator.activate(london)
        assertEquals(listOf("gb-lon-wg-001"), device.engine.started)
    }

    @Test
    fun anotherServer_movesOffTheOneThatsOn_reopensTheApp_andIsRemembered() = runTest {
        val device = Device(answering = setOf("gb-lon-wg-001", "gb-lon-wg-002"))
        device.coordinator.activate(london)
        val result = device.coordinator.activate(london, anotherServer = true)
        assertTrue(result.toString(), result is ActivationProgress.Active)
        assertEquals("gb-lon-wg-002", device.session?.tunnelName)
        assertEquals("uk" to "gb-lon-wg-002", device.remembered.last())
        assertEquals(listOf("bbc.iplayer.android", "bbc.iplayer.android"), device.dispatcher.opened)
        assertEquals("bbc.iplayer.android", device.coordinator.lastOpenedApp)
    }

    @Test
    fun anotherServer_givesEachATurn_beforeStartingOver() = runTest {
        val device = Device(answering = servers.map { it.name }.toSet())
        // As in the app, the server used last is offered first.
        device.lastServerFirst = true
        device.coordinator.activate(london)
        repeat(4) { device.coordinator.activate(london, anotherServer = true) }
        assertEquals(4, device.engine.started.take(4).toSet().size)
        assertFalse(device.engine.started[4] == device.engine.started[3])
    }

    @Test
    fun anotherServer_passesOverThoseThatDidntAnswer_nextTime() = runTest {
        val device = Device(answering = setOf("gb-lon-wg-001"))
        val five = london.copy(servers = servers + WireGuardServer("gb-lon-wg-005", "[Interface]\n# five"))
        device.coordinator.activate(five)
        // None of the three tried answers: back on the one that was on, so there's still a session
        // to try another server from, and the app isn't opened on the server that's blocked.
        val warning = device.coordinator.activate(five, anotherServer = true) as ActivationProgress.Warning
        assertEquals("Couldn't reach 3 other servers, so London is back on gb-lon-wg-001.", warning.message)
        assertEquals("gb-lon-wg-001", device.engine.runningServer.value)
        assertEquals("gb-lon-wg-001", device.session?.tunnelName)
        assertEquals(1, device.dispatcher.opened.size)
        device.engine.answering = setOf("gb-lon-wg-005")
        assertTrue(device.coordinator.activate(five, anotherServer = true) is ActivationProgress.Active)
        assertEquals("gb-lon-wg-005", device.engine.started.last())
        assertEquals(6, device.engine.started.size)
    }

    @Test
    fun anotherServer_afterMarkingRunningServerBad_fallsBackToRunningServerWhenOthersFail() = runTest {
        val vpn = MutableStateFlow(VpnConnectionState())
        val mock = MutableStateFlow(MockLocationStatus())
        val engine = FakeBuiltInWireGuard(vpn, answering = setOf("gb-lon-wg-001"))
        val dispatcher = Dispatcher()
        var session: ActiveVpnSession? = null
        var ratings: Map<String, tv.tellyport.data.ServerRating> = emptyMap()
        val chooser = BuiltInServerChooser(
            mullvadDevice = { null },
            savedRelays = { null },
            saveRelays = {},
            lastServer = { null },
            api = object : MullvadApi {
                override suspend fun addDevice(accountNumber: String, publicKey: String, privateKey: String): MullvadSignIn = error("unused")
                override suspend fun removeDevice(device: tv.tellyport.data.MullvadDevice): Boolean = true
                override suspend fun fetchRelays(nowEpochMs: Long): MullvadRelayList? = null
            },
            serverRatings = { ratings }
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpn,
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
            builtInWireGuard = engine,
            builtInServers = { profile -> chooser.serversFor(profile) },
            stabilizationDelayMs = 0L
        )

        assertTrue(coordinator.activate(london) is ActivationProgress.Active)
        assertEquals("gb-lon-wg-001", engine.runningServer.value)

        ratings = mapOf(
            tv.tellyport.data.serverRatingKey(VpnBackend.WIREGUARD, london.id, "gb-lon-wg-001") to tv.tellyport.data.ServerRating.BAD
        )
        val warning = coordinator.activate(london, anotherServer = true) as ActivationProgress.Warning
        assertEquals("Couldn't reach 3 other servers, so London is back on gb-lon-wg-001.", warning.message)
        assertEquals("gb-lon-wg-001", engine.runningServer.value)
        assertEquals("gb-lon-wg-001", session?.tunnelName)
    }

    @Test
    fun anotherServer_withOnlyOne_saysSo_andLeavesItOn() = runTest {
        val device = Device(answering = setOf("gb-lon-wg-001"))
        val one = london.copy(servers = servers.take(1))
        device.coordinator.activate(one)
        val result = device.coordinator.activate(one, anotherServer = true)
        assertEquals("London has no other server to try.", (result as ActivationProgress.Warning).message)
        assertEquals("gb-lon-wg-001", device.engine.runningServer.value)
        assertEquals("gb-lon-wg-001", device.session?.tunnelName)
    }

    @Test
    fun aServerReplacedUnderTheSameName_isConnectedAgain() = runTest {
        val device = Device(answering = setOf("gb-lon-wg-001"))
        device.coordinator.activate(london)
        val replaced = london.copy(servers = listOf(WireGuardServer("gb-lon-wg-001", "[Interface]\n# replaced")))
        assertFalse(device.coordinator.isProfileCurrentlySatisfied(replaced))
        device.coordinator.activate(replaced)
        assertEquals(listOf("gb-lon-wg-001", "gb-lon-wg-001"), device.engine.started)
        assertEquals("[Interface]\n# replaced", device.engine.runningConfig)
    }

    @Test
    fun aServerTheProfileNoLongerHas_isLeft() = runTest {
        val device = Device(answering = setOf("gb-lon-wg-001", "gb-lon-wg-002"))
        device.coordinator.activate(london)
        val withoutIt = london.copy(servers = servers.drop(1))
        device.coordinator.activate(withoutIt)
        assertEquals(listOf("gb-lon-wg-001", "gb-lon-wg-002"), device.engine.started)
    }

    @Test
    fun anotherProfileOnTheSameServer_takesOverTheSession_withoutReconnecting() = runTest {
        val device = Device(answering = setOf("gb-lon-wg-001"))
        device.coordinator.activate(london)
        val londonNoLocation = london.copy(id = "uk-real", setLocation = false)
        device.coordinator.activate(londonNoLocation)
        assertEquals(listOf("gb-lon-wg-001"), device.engine.started)
        assertEquals("uk-real", device.session?.profileId)
    }

    @Test
    fun noServerAnswering_turnsTheLocationOffAgain() = runTest {
        val device = Device(answering = emptySet())
        val result = device.coordinator.activate(london)
        assertTrue(result.toString(), result is ActivationProgress.Warning)
        assertFalse(device.mock.value.isActive)
    }

    @Test
    fun aTunnelThatDropsWhileTheServersAreFetched_isNotConnected() = runTest {
        val device = Device(answering = setOf("gb-lon-wg-001"))
        val realLocation = london.copy(setLocation = false)
        device.coordinator.activate(realLocation)
        assertTrue(device.coordinator.isProfileCurrentlySatisfied(realLocation))
        device.whileFetchingServers = { device.vpn.value = VpnConnectionState() }
        assertFalse(device.coordinator.isProfileCurrentlySatisfied(realLocation))
    }

    @Test
    fun cgnatBuiltInWireGuardTunnel_isAcceptedWhenEngineOwnsIt_andExcludedFromExternalTailscale() {
        // Providers such as Windscribe assign 100.64.0.0/10 tunnel addresses, which the address
        // heuristic labels TAILSCALE; verify engine ownership reconciles both directions.
        val liveCgnatVpn = VpnConnectionState(
            isConnected = true,
            networkHandle = 42L,
            inferredBackend = InferredVpnBackend.TAILSCALE,
            ipv4Addresses = listOf("100.64.12.34")
        )
        val session = ActiveVpnSession(
            profileId = london.id,
            vpnBackend = VpnBackend.WIREGUARD,
            tunnelName = "gb-lon-wg-001",
            networkHandle = 42L,
            regionCode = "UK"
        )
        assertTrue(revalidateConnectedVpn(liveCgnatVpn, liveCgnatVpn, london, builtInRunning = true))
        assertTrue(ProfileActivationCoordinator.isPersistedSessionValidForLiveVpn(liveCgnatVpn, session, builtInRunning = true))
        assertFalse(revalidateConnectedVpn(liveCgnatVpn, liveCgnatVpn, london, builtInRunning = false))
        assertFalse(ProfileActivationCoordinator.isPersistedSessionValidForLiveVpn(liveCgnatVpn, session, builtInRunning = false))

        val externalTailscale = london.copy(id = "ts-ext", vpnBackend = VpnBackend.TAILSCALE, servers = emptyList())
        assertFalse(isVpnAlreadySatisfied(liveCgnatVpn, null, externalTailscale, builtInRunning = true))
        assertFalse(isLiveVpnCompatibleWithProfile(liveCgnatVpn, externalTailscale, builtInRunning = true))
        assertTrue(isVpnAlreadySatisfied(liveCgnatVpn, null, externalTailscale, builtInRunning = false))
    }

    @Test
    fun aServerAnsweringOnRekeyRetryAfterFiveSeconds_stillConnects() = runTest {
        val device = Device(answering = setOf("gb-lon-wg-001"))
        // 22 polls * 250 ms = 5.5 s, modeling a lost initial handshake that completes on WireGuard's
        // 5 s + jitter RekeyTimeout retry (which timed out under the old 5 s limit).
        device.engine.handshakeAfterPolls = 22
        val result = device.coordinator.activate(london)
        assertTrue(result.toString(), result is ActivationProgress.Active)
        assertEquals("gb-lon-wg-001", device.session?.tunnelName)
        assertEquals(listOf("bbc.iplayer.android"), device.dispatcher.opened)
    }

    @Test
    fun unansweredServer_logsSafeByteAndPeerCounts() = runTest {
        val device = Device(answering = emptySet())
        device.engine.statsResult = WireGuardStats(peers = 1, rxBytes = 0L, txBytes = 148L)
        val captured = mutableListOf<String>()
        val sink = com.mikelward.androidlog.DebugLog.Sink { captured += it }
        TellyportLog.log.addSink(sink)
        val result = try {
            device.coordinator.activate(london)
        } finally {
            TellyportLog.log.removeSink(sink)
        }
        assertTrue(result.toString(), result is ActivationProgress.Warning)
        val added = captured.joinToString("\n")
        assertTrue(added, added.contains("activation: Server 1 of 3 didn't answer (peers=1 tx=148 rx=0)"))
    }

    @Test
    fun serverWithRedReputation_automaticallySkipsToCleanSpareServer() = runTest {
        val vpn = MutableStateFlow(VpnConnectionState())
        val mock = MutableStateFlow(MockLocationStatus())
        val engine = FakeBuiltInWireGuard(vpn, answering = setOf("gb-lon-wg-001", "gb-lon-wg-002"))
        val dispatcher = Dispatcher()
        var session: ActiveVpnSession? = null
        val lookup = object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String = "GB"
            override suspend fun fetchEgress(): EgressInfo {
                val rep = if (engine.runningServer.value == "gb-lon-wg-001") {
                    tv.tellyport.data.IpSignalLevel.RED
                } else {
                    tv.tellyport.data.IpSignalLevel.GREEN
                }
                return EgressInfo(
                    countryCode = "GB",
                    exit = tv.tellyport.data.VpnExit(
                        ip = "203.0.113.5",
                        reputation = rep,
                        streaming = tv.tellyport.data.IpSignalLevel.YELLOW
                    )
                )
            }
        }
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpn,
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
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(lookup),
            builtInWireGuard = engine,
            builtInServers = { BuiltInServers(it.servers) },
            stabilizationDelayMs = 0L
        )

        val result = coordinator.activate(london)
        assertTrue(result.toString(), result is ActivationProgress.Active)
        assertEquals(listOf("gb-lon-wg-001", "gb-lon-wg-002"), engine.started)
        assertEquals("gb-lon-wg-002", session?.tunnelName)
        assertEquals(tv.tellyport.data.IpSignalLevel.GREEN, session?.exit?.reputation)
        assertEquals(listOf("bbc.iplayer.android"), dispatcher.opened)
    }

    @Test
    fun allServersFlagged_stopsAfterMaxSkips_andDoesNotOpenTheApp() = runTest {
        val vpn = MutableStateFlow(VpnConnectionState())
        val mock = MutableStateFlow(MockLocationStatus())
        val engine = FakeBuiltInWireGuard(vpn, answering = servers.map { it.name }.toSet())
        val dispatcher = Dispatcher()
        var session: ActiveVpnSession? = null
        val lookup = object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String = "GB"
            override suspend fun fetchEgress(): EgressInfo = EgressInfo(
                countryCode = "GB",
                exit = tv.tellyport.data.VpnExit(
                    ip = "203.0.113.5",
                    reputation = tv.tellyport.data.IpSignalLevel.RED,
                    streaming = tv.tellyport.data.IpSignalLevel.RED
                )
            )
        }
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpn,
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
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(lookup),
            builtInWireGuard = engine,
            builtInServers = { BuiltInServers(it.servers) },
            stabilizationDelayMs = 0L
        )

        val result = coordinator.activate(london)
        result as ActivationProgress.Warning
        assertStoppedOnFlagged(result, session, vpn, mock)
        // Initial server + MAX_REPUTATION_SKIPS (2) = 3 total attempts, never loops forever.
        assertEquals(ProfileActivationCoordinator.MAX_REPUTATION_SKIPS + 1, engine.started.size)
        assertEquals(emptyList<String?>(), dispatcher.opened)
    }

    @Test
    fun redStreamingAutoSkip_defaultsToRedAndSkipsToCleanSpare() = runTest {
        val vpn = MutableStateFlow(VpnConnectionState())
        val mock = MutableStateFlow(MockLocationStatus())
        val engine = FakeBuiltInWireGuard(vpn, answering = setOf("gb-lon-wg-001", "gb-lon-wg-002"))
        val dispatcher = Dispatcher()
        var session: ActiveVpnSession? = null
        val lookup = object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String = "GB"
            override suspend fun fetchEgress(): EgressInfo {
                val streaming = if (engine.runningServer.value == "gb-lon-wg-001") {
                    tv.tellyport.data.IpSignalLevel.RED
                } else {
                    tv.tellyport.data.IpSignalLevel.YELLOW
                }
                return EgressInfo(
                    countryCode = "GB",
                    exit = tv.tellyport.data.VpnExit(
                        ip = "203.0.113.5",
                        reputation = tv.tellyport.data.IpSignalLevel.GREEN,
                        streaming = streaming
                    )
                )
            }
        }
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpn,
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
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(lookup),
            builtInWireGuard = engine,
            builtInServers = { BuiltInServers(it.servers) },
            stabilizationDelayMs = 0L
        )

        val result = coordinator.activate(london)
        assertTrue(result.toString(), result is ActivationProgress.Active)
        assertEquals(listOf("gb-lon-wg-001", "gb-lon-wg-002"), engine.started)
        assertEquals("gb-lon-wg-002", session?.tunnelName)
        assertEquals(listOf("bbc.iplayer.android"), dispatcher.opened)
    }

    @Test
    fun flaggedServer_whenSparesDoNotAnswer_doesNotOpenTheApp() = runTest {
        val vpn = MutableStateFlow(VpnConnectionState())
        val mock = MutableStateFlow(MockLocationStatus())
        // Only the first server answers; spares fail handshakes.
        val engine = FakeBuiltInWireGuard(vpn, answering = setOf("gb-lon-wg-001"))
        val dispatcher = Dispatcher()
        var session: ActiveVpnSession? = null
        val lookup = object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String = "GB"
            override suspend fun fetchEgress(): EgressInfo = EgressInfo(
                countryCode = "GB",
                exit = tv.tellyport.data.VpnExit(
                    ip = "203.0.113.5",
                    reputation = tv.tellyport.data.IpSignalLevel.RED,
                    streaming = tv.tellyport.data.IpSignalLevel.RED
                )
            )
        }
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpn,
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
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(lookup),
            builtInWireGuard = engine,
            builtInServers = { BuiltInServers(it.servers) },
            stabilizationDelayMs = 0L
        )

        val result = coordinator.activate(london)
        result as ActivationProgress.Warning
        assertStoppedOnFlagged(result, session, vpn, mock)
        assertEquals(emptyList<String?>(), dispatcher.opened)
    }

    @Test
    fun flaggedServer_whenSpareExitsInWrongCountry_doesNotOpenTheApp() = runTest {
        val vpn = MutableStateFlow(VpnConnectionState())
        val mock = MutableStateFlow(MockLocationStatus())
        val engine = FakeBuiltInWireGuard(vpn, answering = setOf("gb-lon-wg-001", "gb-lon-wg-002"))
        val dispatcher = Dispatcher()
        var session: ActiveVpnSession? = null
        val lookup = object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String =
                if (engine.runningServer.value == "gb-lon-wg-002") "NL" else "GB"
            override suspend fun fetchEgress(): EgressInfo {
                val country = if (engine.runningServer.value == "gb-lon-wg-002") "NL" else "GB"
                return EgressInfo(
                    countryCode = country,
                    exit = tv.tellyport.data.VpnExit(
                        ip = "203.0.113.5",
                        reputation = tv.tellyport.data.IpSignalLevel.RED,
                        streaming = tv.tellyport.data.IpSignalLevel.RED
                    )
                )
            }
        }
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpn,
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
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(lookup),
            builtInWireGuard = engine,
            builtInServers = { BuiltInServers(it.servers) },
            stabilizationDelayMs = 0L
        )

        val result = coordinator.activate(london)
        result as ActivationProgress.Warning
        assertStoppedOnFlagged(result, session, vpn, mock)
        assertEquals(emptyList<String?>(), dispatcher.opened)
    }

    @Test
    fun wrongCountryEgress_fallsBackToNextServerAndOpensApp() = runTest {
        val vpn = MutableStateFlow(VpnConnectionState())
        val mock = MutableStateFlow(MockLocationStatus())
        val engine = FakeBuiltInWireGuard(vpn, answering = setOf("gb-lon-wg-001", "gb-lon-wg-002"))
        val dispatcher = Dispatcher()
        var session: ActiveVpnSession? = null
        val remembered = mutableListOf<Pair<String, String>>()
        val lookup = object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String =
                if (engine.runningServer.value == "gb-lon-wg-001") "NL" else "GB"
            override suspend fun fetchEgress(): EgressInfo {
                val country = fetchEgressCountryCode()
                return EgressInfo(
                    countryCode = country,
                    exit = tv.tellyport.data.VpnExit(ip = "203.0.113.5", countryCode = country)
                )
            }
        }
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpn,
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
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(lookup),
            builtInWireGuard = engine,
            builtInServers = { BuiltInServers(it.servers) },
            rememberServer = { profileId, server -> remembered += profileId to server },
            stabilizationDelayMs = 0L
        )

        val result = coordinator.activate(london)
        assertTrue(result.toString(), result is ActivationProgress.Active)
        assertEquals(listOf("gb-lon-wg-001", "gb-lon-wg-002"), engine.started)
        assertEquals("gb-lon-wg-002", session?.tunnelName)
        assertEquals("uk" to "gb-lon-wg-002", remembered.last())
        assertEquals(listOf("bbc.iplayer.android"), dispatcher.opened)
    }

    @Test
    fun wrongCountryEgress_whenAllServersExitInWrongCountry_warnsAndSkipsLaunch() = runTest {
        val vpn = MutableStateFlow(VpnConnectionState())
        val mock = MutableStateFlow(MockLocationStatus())
        val engine = FakeBuiltInWireGuard(vpn, answering = servers.map { it.name }.toSet())
        val dispatcher = Dispatcher()
        var session: ActiveVpnSession? = null
        val lookup = object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String = "DE"
            override suspend fun fetchEgress(): EgressInfo = EgressInfo(
                countryCode = "DE",
                exit = tv.tellyport.data.VpnExit(ip = "203.0.113.5", countryCode = "DE")
            )
        }
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpn,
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
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(lookup),
            builtInWireGuard = engine,
            builtInServers = { BuiltInServers(it.servers) },
            stabilizationDelayMs = 0L
        )

        val result = coordinator.activate(london)
        result as ActivationProgress.Warning
        assertTrue(result.message, result.message.contains("DE") && result.message.contains("UK"))
        assertEquals(
            listOf("gb-lon-wg-001", "gb-lon-wg-002", "gb-lon-wg-003"),
            engine.started
        )
        assertTrue(dispatcher.opened.isEmpty())
    }

    @Test
    fun wrongCountryEgress_whenSpareUnreachable_stopsTunnelAndDoesNotFallBackToWrongCountry() = runTest {
        val vpn = MutableStateFlow(VpnConnectionState())
        val mock = MutableStateFlow(MockLocationStatus())
        val twoServers = london.copy(servers = servers.take(2))
        val engine = FakeBuiltInWireGuard(vpn, answering = setOf("gb-lon-wg-001"))
        val dispatcher = Dispatcher()
        var session: ActiveVpnSession? = null
        val lookup = object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String = "NL"
            override suspend fun fetchEgress(): EgressInfo = EgressInfo(
                countryCode = "NL",
                exit = tv.tellyport.data.VpnExit(ip = "203.0.113.5", countryCode = "NL")
            )
        }
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpn,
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
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(lookup),
            builtInWireGuard = engine,
            builtInServers = { BuiltInServers(it.servers) },
            stabilizationDelayMs = 0L
        )

        val result = coordinator.activate(twoServers)
        result as ActivationProgress.Warning
        assertTrue(result.message, result.message.contains("Couldn't reach"))
        assertEquals(listOf("gb-lon-wg-001", "gb-lon-wg-002"), engine.started)
        assertNull(engine.runningServer.value)
        assertNull(session)
        assertTrue(dispatcher.opened.isEmpty())
    }

    @Test
    fun wrongCountryEgress_whenRetryCancelledBeforeReplacement_keepsProfileUnsatisfied() = runTest {
        val vpn = MutableStateFlow(VpnConnectionState())
        val mock = MutableStateFlow(MockLocationStatus())
        val engine = FakeBuiltInWireGuard(vpn, answering = setOf("gb-lon-wg-001", "gb-lon-wg-002"))
        val dispatcher = Dispatcher()
        var session: ActiveVpnSession? = null
        var serverFetches = 0
        val lookup = object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String = "NL"
            override suspend fun fetchEgress(): EgressInfo = EgressInfo(
                countryCode = "NL",
                exit = tv.tellyport.data.VpnExit(ip = "203.0.113.5", countryCode = "NL")
            )
        }
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpn,
            mockLocationStatusFlow = mock,
            startMockLocation = { profile, sessionId ->
                mock.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sessionId,
                    activeProfileId = profile.id,
                    activeProfileName = profile.name,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    // Without these the profile counts as unsatisfied whatever the country check said.
                    configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters,
                    lastInjectedLatitude = profile.latitude,
                    lastInjectedLongitude = profile.longitude,
                    injectionCount = 1L
                )
            },
            stopMockLocation = { mock.value = MockLocationStatus() },
            persistedSessionProvider = { session },
            persistActiveSession = { session = it },
            verifyEgressCountryProvider = { true },
            blockOnFailedCountryCheckProvider = { false },
            egressCountryVerifier = EgressCountryVerifier(lookup),
            builtInWireGuard = engine,
            builtInServers = {
                serverFetches++
                if (serverFetches == 2) throw kotlinx.coroutines.CancellationException("cancelled during retry")
                BuiltInServers(it.servers)
            },
            stabilizationDelayMs = 0L
        )

        try {
            coordinator.activate(london)
        } catch (_: kotlinx.coroutines.CancellationException) {
            // Expected cancellation while waiting in builtInServers on the retry.
        }
        assertFalse(coordinator.isProfileCurrentlySatisfied(london))
        assertTrue(dispatcher.opened.isEmpty())
    }

    private fun assertStoppedOnFlagged(
        result: ActivationProgress.Warning,
        session: ActiveVpnSession?,
        vpn: MutableStateFlow<VpnConnectionState>,
        mock: MutableStateFlow<MockLocationStatus>
    ) {
        assertEquals(
            "All the servers tried for London are flagged for poor reputation and streaming, so BBC iPlayer wasn't opened.",
            result.message
        )
        assertEquals(OpenAnyway("uk", "bbc.iplayer.android"), result.openAnyway)
        assertNull(session)
        assertFalse(vpn.value.isConnected)
        assertFalse(mock.value.isActive)
    }

    /** A device whose servers in [flagged] are rated red for streaming. */
    private inner class FlaggedDevice(var flagged: Set<String>) {
        val vpn = MutableStateFlow(VpnConnectionState())
        val mock = MutableStateFlow(MockLocationStatus())
        val engine = FakeBuiltInWireGuard(vpn, answering = servers.map { it.name }.toSet())
        val dispatcher = Dispatcher()
        var session: ActiveVpnSession? = null
        var last: String? = null
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpn,
            mockLocationStatusFlow = mock,
            startMockLocation = { profile, sessionId ->
                mock.value = MockLocationStatus(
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
            stopMockLocation = { mock.value = MockLocationStatus() },
            persistedSessionProvider = { session },
            persistActiveSession = { session = it },
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode() = "GB"
                override suspend fun fetchEgress() = EgressInfo(
                    countryCode = "GB",
                    exit = tv.tellyport.data.VpnExit(
                        ip = "203.0.113.5",
                        streaming = if (engine.runningServer.value in flagged) {
                            tv.tellyport.data.IpSignalLevel.RED
                        } else {
                            tv.tellyport.data.IpSignalLevel.GREEN
                        }
                    )
                )
            }),
            builtInWireGuard = engine,
            builtInServers = { BuiltInServers(it.servers.sortedByDescending { server -> server.name == last }) },
            rememberServer = { _, server -> last = server },
            stabilizationDelayMs = 0L
        )
    }

    private val oneServer = london.copy(servers = servers.take(1))

    @Test
    fun aFlaggedOnlyServer_opensTheAppOnlyWhenAskedTo_andThenForAsLongAsItsOn() = runTest {
        val device = FlaggedDevice(setOf("gb-lon-wg-001"))
        val blocked = device.coordinator.activate(oneServer) as ActivationProgress.Warning
        assertEquals("London's VPN is flagged for streaming, so BBC iPlayer wasn't opened.", blocked.message)
        assertEquals(emptyList<String?>(), device.dispatcher.opened)
        assertFalse(device.vpn.value.isConnected)
        assertFalse(device.mock.value.isActive)

        val opened = device.coordinator.activate(oneServer, allowFlagged = true)
        assertTrue(opened.toString(), opened is ActivationProgress.Active)
        assertEquals(listOf("bbc.iplayer.android"), device.dispatcher.opened)
        assertTrue(device.coordinator.isProfileCurrentlySatisfied(oneServer))

        // The mock location has to start again, but the connection is the one the user kept.
        device.mock.value = MockLocationStatus()
        assertTrue(device.coordinator.activate(oneServer) is ActivationProgress.Active)
        assertEquals(2, device.dispatcher.opened.size)

        // That choice went with the connection.
        device.coordinator.deactivateAll()
        assertTrue(device.coordinator.activate(oneServer) is ActivationProgress.Warning)
        assertEquals(2, device.dispatcher.opened.size)
    }

    @Test
    fun aFlaggedOnlyServer_turnedOnWithNoAppToOpen_staysOn_andSaysSo() = runTest {
        val device = FlaggedDevice(setOf("gb-lon-wg-001"))
        val result = device.coordinator.activate(oneServer.copy(autoLaunchApp = false)) as ActivationProgress.Active
        assertEquals("London's VPN is flagged for streaming, so some apps may not work.", result.notice)
        assertTrue(device.vpn.value.isConnected)
    }

    @Test
    fun openingTheAppAgain_triesTheServersNotTriedYet_thenStartsOver() = runTest {
        val device = FlaggedDevice(servers.map { it.name }.toSet())
        assertTrue(device.coordinator.activate(london) is ActivationProgress.Warning)
        assertEquals(servers.take(3).map { it.name }, device.engine.started)
        assertTrue(device.coordinator.activate(london) is ActivationProgress.Warning)
        assertEquals(servers.map { it.name }.toSet(), device.engine.started.toSet())

        // One is fine by now: a new round finds it.
        device.flagged = servers.map { it.name }.toSet() - "gb-lon-wg-002"
        assertTrue(device.coordinator.activate(london) is ActivationProgress.Active)
        assertEquals("gb-lon-wg-002", device.engine.runningServer.value)
        assertEquals(listOf("bbc.iplayer.android"), device.dispatcher.opened)
    }

    @Test
    fun aServerAlreadyOn_foundFlagged_movesToASpare() = runTest {
        val device = FlaggedDevice(emptySet())
        device.coordinator.activate(london)
        device.flagged = setOf("gb-lon-wg-001")
        device.mock.value = MockLocationStatus()
        assertTrue(device.coordinator.activate(london) is ActivationProgress.Active)
        assertEquals("gb-lon-wg-002", device.engine.runningServer.value)
        assertEquals(2, device.dispatcher.opened.size)
    }
}
