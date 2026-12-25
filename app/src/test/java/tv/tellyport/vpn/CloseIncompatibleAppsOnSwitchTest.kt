package tv.tellyport.vpn

import androidx.test.core.app.ApplicationProvider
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
import tv.tellyport.data.SwitchedWifi
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.VpnExit
import tv.tellyport.data.WireGuardServer
import tv.tellyport.location.MockLocationStatus
import tv.tellyport.shizuku.ForceStopResult

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CloseIncompatibleAppsOnSwitchTest {

    private val usProfile = RegionalProfile(
        id = "us-ny",
        name = "New York",
        regionCode = "US",
        latitude = 40.7128,
        longitude = -74.0060,
        vpnBackend = VpnBackend.WIREGUARD,
        servers = listOf(
            WireGuardServer("us-nyc-1", "[Interface]\nPrivateKey = k1"),
            WireGuardServer("us-nyc-2", "[Interface]\nPrivateKey = k2")
        ),
        mappedPackages = listOf("com.hulu.plus", "com.amazon.avod.thirdpartyclient"),
        setLocation = false
    )

    private val ukProfile = RegionalProfile(
        id = "uk-lon",
        name = "London",
        regionCode = "UK",
        latitude = 51.5074,
        longitude = -0.1278,
        vpnBackend = VpnBackend.WIREGUARD,
        servers = listOf(WireGuardServer("gb-lon-1", "[Interface]\nPrivateKey = k3")),
        mappedPackages = listOf("bbc.iplayer.android", "com.amazon.avod.thirdpartyclient"),
        setLocation = false
    )

    private val gbProfile = RegionalProfile(
        id = "gb-man",
        name = "Manchester",
        regionCode = "GB",
        latitude = 53.4808,
        longitude = -2.2426,
        vpnBackend = VpnBackend.WIREGUARD,
        servers = listOf(WireGuardServer("gb-man-1", "[Interface]\nPrivateKey = k4")),
        mappedPackages = listOf("air.ITVMobilePlayer"),
        setLocation = false
    )

    private val auProfile = RegionalProfile(
        id = "au-syd",
        name = "Sydney",
        regionCode = "AU",
        latitude = -33.8688,
        longitude = 151.2093,
        vpnBackend = VpnBackend.NONE,
        mappedPackages = listOf("au.com.ninenow.ctv"),
        setLocation = false
    )

    private val allProfiles = listOf(usProfile, ukProfile, gbProfile, auProfile)

    @Test
    fun incompatibleMappedPackages_normalizesUkAndGbAndSkipsSharedApps() {
        assertEquals(
            listOf("bbc.iplayer.android", "air.ITVMobilePlayer", "au.com.ninenow.ctv"),
            incompatibleMappedPackages(usProfile, allProfiles)
        )
        assertEquals(
            listOf("com.hulu.plus", "au.com.ninenow.ctv"),
            incompatibleMappedPackages(ukProfile, allProfiles)
        )
        assertEquals(
            listOf("com.hulu.plus", "au.com.ninenow.ctv"),
            incompatibleMappedPackages(gbProfile, allProfiles)
        )
    }

    @Test
    fun incompatibleMappedPackages_respectsExcludePackageAndBlankCountry() {
        assertEquals(
            listOf("air.ITVMobilePlayer", "au.com.ninenow.ctv"),
            incompatibleMappedPackages(usProfile, allProfiles, excludePackage = "bbc.iplayer.android")
        )
        val blankTarget = usProfile.copy(regionCode = "  ")
        assertEquals(emptyList<String>(), incompatibleMappedPackages(blankTarget, allProfiles))
    }

    @Test
    fun activate_whenSettingIsOff_doesNotForceStopIncompatibleApps() = runTest {
        val vpn = MutableStateFlow(VpnConnectionState())
        val wg = FakeBuiltInWireGuard(vpn, answering = setOf("us-nyc-1"))
        val closed = mutableListOf<String>()
        val coordinator = newCoordinator(
            vpn = vpn,
            wg = wg,
            closeIncompatibleApps = { false },
            installed = setOf("bbc.iplayer.android", "air.ITVMobilePlayer", "au.com.ninenow.ctv"),
            onForceStop = {
                closed += it
                ForceStopResult.SHIZUKU_FORCE_STOPPED
            }
        )

        val result = coordinator.activate(usProfile)

        assertTrue(result is ActivationProgress.Active)
        assertEquals(emptyList<String>(), closed)
    }

    @Test
    fun activate_whenSettingIsOn_closesInstalledIncompatibleAppsBeforeSwitching() = runTest {
        val events = mutableListOf<String>()
        val vpn = MutableStateFlow(VpnConnectionState())
        val wg = object : BuiltInWireGuard {
            private val inner = FakeBuiltInWireGuard(vpn, answering = setOf("us-nyc-1"))
            override val runningServer = inner.runningServer
            override val runningConfig get() = inner.runningConfig
            override fun hasVpnPermission() = inner.hasVpnPermission()
            override suspend fun start(serverName: String, config: String): WireGuardStartError? {
                events += "start:$serverName"
                return inner.start(serverName, config)
            }
            override suspend fun stop() = inner.stop()
            override suspend fun hasHandshake() = inner.hasHandshake()
            override suspend fun stats() = inner.stats()
        }
        val coordinator = newCoordinator(
            vpn = vpn,
            wg = wg,
            closeIncompatibleApps = { true },
            // air.ITVMobilePlayer is intentionally not installed.
            installed = setOf("bbc.iplayer.android", "au.com.ninenow.ctv", "com.hulu.plus"),
            onForceStop = {
                events += "stop:$it"
                ForceStopResult.SHIZUKU_FORCE_STOPPED
            }
        )

        val result = coordinator.activate(usProfile)

        assertTrue(result is ActivationProgress.Active)
        assertEquals(
            listOf("stop:bbc.iplayer.android", "stop:au.com.ninenow.ctv", "start:us-nyc-1"),
            events
        )
    }

    @Test
    fun activate_whenAlreadySatisfiedOrTryingAnotherServer_doesNotCloseApps() = runTest {
        val vpn = MutableStateFlow(VpnConnectionState())
        val wg = FakeBuiltInWireGuard(vpn, answering = setOf("us-nyc-1", "us-nyc-2"))
        var session: ActiveVpnSession? = null
        val closed = mutableListOf<String>()
        val coordinator = newCoordinator(
            vpn = vpn,
            wg = wg,
            persistedSession = { session },
            persistSession = { session = it },
            closeIncompatibleApps = { true },
            installed = setOf("bbc.iplayer.android"),
            onForceStop = {
                closed += it
                ForceStopResult.SHIZUKU_FORCE_STOPPED
            }
        )

        assertTrue(coordinator.activate(usProfile) is ActivationProgress.Active)
        assertEquals(listOf("bbc.iplayer.android"), closed)
        closed.clear()

        // Already satisfied fast-path: nothing closed.
        assertTrue(coordinator.activate(usProfile) is ActivationProgress.Active)
        assertEquals(emptyList<String>(), closed)

        // Trying another server within the same profile/country: nothing closed.
        assertTrue(coordinator.activate(usProfile, anotherServer = true) is ActivationProgress.Active)
        assertEquals(emptyList<String>(), closed)
    }

    @Test
    fun activate_whenForceStopFailsOrThrows_notifiesUserAndContinues() = runTest {
        val vpn = MutableStateFlow(VpnConnectionState(isConnected = false))
        val wg = FakeBuiltInWireGuard(vpn, answering = setOf("us-nyc-1"))
        val closed = mutableListOf<String>()
        val notices = mutableListOf<String>()
        val coordinator = newCoordinator(
            vpn = vpn,
            wg = wg,
            closeIncompatibleApps = { true },
            installed = setOf("com.hulu.plus", "bbc.iplayer.android", "air.ITVMobilePlayer"),
            notifyUser = { notices += it },
            onForceStop = { pkg ->
                when (pkg) {
                    "com.hulu.plus" -> throw RuntimeException("simulated failure")
                    "air.ITVMobilePlayer" -> ForceStopResult.FAILED
                    else -> {
                        closed += pkg
                        ForceStopResult.FALLBACK_BACKGROUND_KILLED
                    }
                }
            }
        )

        val result = coordinator.activate(auProfile)

        assertTrue(result is ActivationProgress.Active)
        assertEquals(listOf("bbc.iplayer.android"), closed)
        assertEquals(listOf("Couldn't close 2 apps from other countries before switching."), notices)
    }

    @Test
    fun activate_fromSwitchedWifiToVpn_closesIncompatibleAppsBeforeRestoringWifiAndOnlyOnce() = runTest {
        val events = mutableListOf<String>()
        val vpn = MutableStateFlow(VpnConnectionState())
        val wg = object : BuiltInWireGuard {
            private val inner = FakeBuiltInWireGuard(vpn, answering = setOf("us-nyc-1"))
            override val runningServer = inner.runningServer
            override val runningConfig get() = inner.runningConfig
            override fun hasVpnPermission() = inner.hasVpnPermission()
            override suspend fun start(serverName: String, config: String): WireGuardStartError? {
                events += "start:$serverName"
                return inner.start(serverName, config)
            }
            override suspend fun stop() = inner.stop()
            override suspend fun hasHandshake() = inner.hasHandshake()
            override suspend fun stats() = inner.stats()
        }
        var currentWifi = WifiState(name = "UK-Router", isDefault = true, hasInternet = true, networkHandle = 11L)
        var switchedWifi: SwitchedWifi? = SwitchedWifi(networks = listOf("UK-Router"), previous = "Home-Wifi")
        val switcher = object : WifiSwitcher {
            override suspend fun state(): WifiState = currentWifi
            override suspend fun savedNetworks(): List<String> = listOf("Home-Wifi", "UK-Router")
            override suspend fun join(network: String): Boolean {
                events += "wifi:$network"
                currentWifi = WifiState(name = network, isDefault = true, hasInternet = true, networkHandle = 12L)
                return true
            }
            override fun openWifiList(): Boolean = false
        }
        val coordinator = newCoordinator(
            vpn = vpn,
            wg = wg,
            wifiSwitcher = switcher,
            switchedWifiProvider = { switchedWifi },
            persistSwitchedWifi = { switchedWifi = it },
            closeIncompatibleApps = { true },
            installed = setOf("bbc.iplayer.android"),
            onForceStop = {
                events += "stop:$it"
                ForceStopResult.SHIZUKU_FORCE_STOPPED
            }
        )

        val result = coordinator.activate(usProfile)

        assertTrue(result is ActivationProgress.Active)
        assertEquals(listOf("stop:bbc.iplayer.android", "wifi:Home-Wifi", "start:us-nyc-1"), events)
    }

    @Test
    fun activate_localBypassWithCachedUkConnection_closesUsAppsBeforeDisconnectingVpn() = runTest {
        val events = mutableListOf<String>()
        val vpn = MutableStateFlow(VpnConnectionState(isConnected = true, hasInternetCapability = true, networkHandle = 99L))
        val wg = object : BuiltInWireGuard {
            private val inner = FakeBuiltInWireGuard(vpn, answering = setOf("us-nyc-1"))
            override val runningServer = MutableStateFlow<String?>("us-nyc-1")
            override val runningConfig: String? = "[Interface]\nPrivateKey = k1"
            override fun hasVpnPermission() = true
            override suspend fun start(serverName: String, config: String): WireGuardStartError? {
                events += "start:$serverName"
                return inner.start(serverName, config)
            }
            override suspend fun stop() {
                events += "stop-vpn"
                runningServer.value = null
                vpn.value = VpnConnectionState()
            }
            override suspend fun hasHandshake() = inner.hasHandshake()
            override suspend fun stats() = inner.stats()
        }
        var session: ActiveVpnSession? = ActiveVpnSession(
            profileId = usProfile.id,
            vpnBackend = VpnBackend.WIREGUARD,
            tunnelName = "us-nyc-1",
            networkHandle = 99L,
            regionCode = "US"
        )
        val verifier = EgressCountryVerifier(
            lookup = object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode(): String = "GB"
            }
        )
        val coordinator = newCoordinator(
            vpn = vpn,
            wg = wg,
            persistedSession = { session },
            persistSession = { session = it },
            verifyEgressCountry = { true },
            useLocalConnectionInRightCountry = { true },
            currentDirectNetworkHandle = { 77L },
            egressCountryVerifier = verifier,
            closeIncompatibleApps = { true },
            installed = setOf("com.hulu.plus", "bbc.iplayer.android"),
            onForceStop = {
                events += "stop:$it"
                ForceStopResult.SHIZUKU_FORCE_STOPPED
            }
        )
        // Warm cached UK direct connection on handle 77L.
        coordinator.rememberDirectCountry(77L, "GB")

        val result = coordinator.activate(
            profile = ukProfile,
            targetPackageOverride = "bbc.iplayer.android",
            allowLocalBypass = true
        )

        assertTrue(result is ActivationProgress.Active)
        assertEquals(listOf("stop:com.hulu.plus", "stop-vpn"), events)
    }

    @Test
    fun activate_uncachedLocalBypassMismatch_fallsThroughToVpnWithoutClosingAppsTwice() = runTest {
        val events = mutableListOf<String>()
        val vpn = MutableStateFlow(VpnConnectionState())
        val wg = object : BuiltInWireGuard {
            private val inner = FakeBuiltInWireGuard(vpn, answering = setOf("us-nyc-1"))
            override val runningServer = inner.runningServer
            override val runningConfig get() = inner.runningConfig
            override fun hasVpnPermission() = inner.hasVpnPermission()
            override suspend fun start(serverName: String, config: String): WireGuardStartError? {
                events += "start:$serverName"
                return inner.start(serverName, config)
            }
            override suspend fun stop() = inner.stop()
            override suspend fun hasHandshake() = inner.hasHandshake()
            override suspend fun stats() = inner.stats()
        }
        val verifier = EgressCountryVerifier(
            lookup = object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode(): String = if (vpn.value.isConnected) "US" else "GB"
            }
        )
        val coordinator = newCoordinator(
            vpn = vpn,
            wg = wg,
            verifyEgressCountry = { true },
            useLocalConnectionInRightCountry = { true },
            currentDirectNetworkHandle = { 88L },
            egressCountryVerifier = verifier,
            closeIncompatibleApps = { true },
            installed = setOf("bbc.iplayer.android", "com.hulu.plus"),
            onForceStop = {
                events += "stop:$it"
                ForceStopResult.SHIZUKU_FORCE_STOPPED
            }
        )

        val result = coordinator.activate(
            profile = usProfile,
            targetPackageOverride = "com.hulu.plus",
            allowLocalBypass = true
        )

        assertTrue(result is ActivationProgress.Active)
        assertEquals(listOf("stop:bbc.iplayer.android", "start:us-nyc-1"), events)
    }

    private fun newCoordinator(
        vpn: MutableStateFlow<VpnConnectionState>,
        wg: BuiltInWireGuard,
        persistedSession: suspend () -> ActiveVpnSession? = { null },
        persistSession: suspend (ActiveVpnSession?) -> Unit = {},
        verifyEgressCountry: suspend () -> Boolean = { false },
        useLocalConnectionInRightCountry: suspend () -> Boolean = { false },
        currentDirectNetworkHandle: () -> Long? = { null },
        egressCountryVerifier: EgressCountryVerifier? = null,
        wifiSwitcher: WifiSwitcher? = null,
        switchedWifiProvider: suspend () -> SwitchedWifi? = { null },
        persistSwitchedWifi: suspend (SwitchedWifi?) -> Unit = {},
        notifyUser: (String) -> Unit = {},
        closeIncompatibleApps: suspend () -> Boolean,
        installed: Set<String>,
        onForceStop: suspend (String) -> ForceStopResult
    ): ProfileActivationCoordinator = ProfileActivationCoordinator(
        vpnController = VpnController(
            object : IntentDispatcher {
                override fun sendBroadcast(intent: android.content.Intent) = Unit
                override fun startActivity(intent: android.content.Intent): Boolean = true
                override fun resolveLaunchIntent(packageName: String): android.content.Intent =
                    android.content.Intent(android.content.Intent.ACTION_MAIN).apply { `package` = packageName }
            }
        ),
        vpnStateFlow = vpn,
        mockLocationStatusFlow = MutableStateFlow(MockLocationStatus()),
        startMockLocation = { _, _ -> },
        stopMockLocation = {},
        persistedSessionProvider = persistedSession,
        persistActiveSession = persistSession,
        verifyEgressCountryProvider = verifyEgressCountry,
        useLocalConnectionInRightCountryProvider = useLocalConnectionInRightCountry,
        currentDirectNetworkHandle = currentDirectNetworkHandle,
        egressCountryVerifier = egressCountryVerifier,
        stabilizationDelayMs = 0L,
        handshakePollMs = 1L,
        builtInWireGuard = wg,
        builtInServers = { BuiltInServers(it.servers) },
        wifiSwitcher = wifiSwitcher,
        switchedWifiProvider = switchedWifiProvider,
        persistSwitchedWifi = persistSwitchedWifi,
        notifyUser = notifyUser,
        closeIncompatibleAppsOnSwitchProvider = closeIncompatibleApps,
        profilesProvider = { allProfiles },
        isAppInstalled = { it in installed },
        forceStopApp = onForceStop
    )
}
