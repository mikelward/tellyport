package tv.tellyport.vpn

import android.content.Intent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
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
import tv.tellyport.data.SwitchedWifi
import tv.tellyport.data.VpnBackend
import tv.tellyport.location.MockLocationStatus

/** Profiles that reach their country over a Wi-Fi network instead of a VPN. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WifiProfileTest {

    private class FakeWifi(var now: WifiState, val saved: List<String>?) : WifiSwitcher {
        val joined = mutableListOf<String>()
        var listOpened = 0
        /** Networks that take the request but never connect. */
        var outOfRange = emptySet<String>()
        /** The last join asked for that hasn't connected; Android finishes it unless another replaces it. */
        var underWay: String? = null
        private var nextHandle = 10L

        fun connect(name: String?, isDefault: Boolean = true, hasInternet: Boolean = true) {
            now = WifiState(name = name, networkHandle = nextHandle++, isDefault = isDefault, hasInternet = hasInternet)
        }

        override suspend fun state() = now
        override suspend fun savedNetworks() = saved
        override suspend fun join(network: String): Boolean {
            if (saved?.contains(network) != true) return false
            joined += network
            underWay = network.takeIf { it in outOfRange }
            if (network !in outOfRange) connect(network)
            return true
        }

        override fun openWifiList(): Boolean {
            listOpened++
            return true
        }
    }

    private class Dispatcher(private val vpn: MutableStateFlow<VpnConnectionState>) : IntentDispatcher {
        val opened = mutableListOf<String?>()
        override fun sendBroadcast(intent: Intent) {
            if (intent.action == VpnController.ACTION_SOCKS_WRAPPER_DISCONNECT) vpn.value = VpnConnectionState()
            if (intent.action == VpnController.ACTION_SOCKS_WRAPPER_CONNECT) {
                vpn.value = VpnConnectionState(isConnected = true, networkHandle = 900L)
            }
        }

        override fun startActivity(intent: Intent): Boolean {
            opened += intent.`package`
            return true
        }

        override fun resolveLaunchIntent(packageName: String) = Intent(Intent.ACTION_MAIN).apply { `package` = packageName }
    }

    private class Device(saved: List<String>?, country: String? = "GB") {
        val wifi = FakeWifi(WifiState(HOME, networkHandle = 1L, isDefault = true, hasInternet = true), saved)
        val vpn = MutableStateFlow(VpnConnectionState())
        val mock = MutableStateFlow(MockLocationStatus())
        val dispatcher = Dispatcher(vpn)
        var session: ActiveVpnSession? = null
        var switched: SwitchedWifi? = null
        var inFront = true
        val notices = mutableListOf<String>()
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
            egressCountryVerifier = EgressCountryVerifier(object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode(): String? = country
            }),
            wifiSwitcher = wifi,
            switchedWifiProvider = { switched },
            persistSwitchedWifi = { switched = it },
            canOpenApps = { inFront },
            notifyUser = { notices += it }
        )
    }

    private fun profile(backend: VpnBackend, name: String?, app: String, region: String = "UK") = RegionalProfile(
        id = "$region-$backend",
        name = region,
        regionCode = region,
        latitude = 0.0,
        longitude = 0.0,
        vpnBackend = backend,
        tunnelName = name,
        mappedPackages = listOf(app),
        autoLaunchApp = true,
        setLocation = false
    )

    private val uk = profile(VpnBackend.WIFI, UK_WIFI, IPLAYER)
    private val direct = profile(VpnBackend.NONE, null, "com.example.local", region = "AU")

    @Test
    fun withShizuku_joinsTheNetworkOpensTheAppAndStopGoesBack() = runTest {
        val device = Device(saved = listOf(HOME, UK_WIFI))

        val result = device.coordinator.activate(uk)

        assertTrue("$result", result is ActivationProgress.Active)
        assertEquals(listOf(UK_WIFI), device.wifi.joined)
        assertEquals(listOf<String?>(IPLAYER), device.dispatcher.opened)
        assertEquals(0, device.wifi.listOpened)
        assertTrue(device.session?.countryChecked == true)
        assertTrue(device.coordinator.isProfileCurrentlySatisfied(uk))

        device.coordinator.deactivateAll()

        assertEquals(HOME, device.wifi.now.name)
        assertNull(device.switched)
        assertNull(device.session)
        assertTrue(device.notices.isEmpty())
        assertFalse(device.coordinator.isProfileCurrentlySatisfied(uk))
    }

    @Test
    fun withoutShizuku_waitsForTheUserToPickTheNetworkAndComeBack() = runTest {
        val device = Device(saved = null)
        val switching = async { device.coordinator.activate(uk) }
        runCurrent()
        assertEquals(1, device.wifi.listOpened)
        assertEquals(listOf("Choose $UK_WIFI"), device.notices)

        device.inFront = false
        advanceTimeBy(60_000L)
        device.wifi.connect("Example Cafe")
        advanceTimeBy(5_000L)
        assertTrue("The wrong network must not open the app", device.dispatcher.opened.isEmpty())
        device.wifi.connect(UK_WIFI)
        advanceTimeBy(5_000L)
        assertTrue("Android blocks opening an app from the background", device.dispatcher.opened.isEmpty())
        device.inFront = true
        advanceTimeBy(5_000L)

        assertTrue(switching.await() is ActivationProgress.Active)
        assertEquals(listOf<String?>(IPLAYER), device.dispatcher.opened)

        // Only the user can change it back, so Stop says so.
        device.coordinator.deactivateAll()
        assertEquals(UK_WIFI, device.wifi.now.name)
        assertTrue(device.notices.last(), device.notices.last().contains(HOME))
    }

    @Test
    fun networkNeverPicked_keepsTheAppClosedAndForgetsTheSwitch() = runTest {
        val device = Device(saved = null)

        val result = device.coordinator.activate(uk)

        assertTrue(result is ActivationProgress.Warning)
        assertTrue(device.dispatcher.opened.isEmpty())
        assertNull(device.switched)
    }

    @Test
    fun networkOutOfRange_keepsTheAppClosedAndGoesBack() = runTest {
        val device = Device(saved = listOf(HOME, UK_WIFI))
        device.wifi.outOfRange = setOf(UK_WIFI)

        val result = device.coordinator.activate(uk) as ActivationProgress.Warning

        assertTrue(result.message, result.message.contains("Didn't connect to $UK_WIFI"))
        assertTrue(device.dispatcher.opened.isEmpty())
        assertEquals(HOME, device.wifi.now.name)
        assertNull(device.switched)
    }

    @Test
    fun stopWhileJoining_replacesTheJoinSoItCannotLandLater() = runTest {
        val device = Device(saved = listOf(HOME, UK_WIFI))
        device.wifi.outOfRange = setOf(UK_WIFI)
        val switching = launch { device.coordinator.activate(uk) }
        advanceTimeBy(2_000L)
        assertEquals(UK_WIFI, device.wifi.underWay)

        device.coordinator.deactivateAll()

        assertTrue(switching.isCancelled)
        assertNull("Android would still finish the UK join", device.wifi.underWay)
        assertEquals(HOME, device.wifi.now.name)
        assertNull(device.switched)
    }

    @Test
    fun stopJustAfterPickingTheNetwork_stillKnowsTheUsualOneWhenItConnects() = runTest {
        val device = Device(saved = null)
        val switching = launch { device.coordinator.activate(uk) }
        advanceTimeBy(2_000L)

        device.coordinator.deactivateAll()
        assertTrue(switching.isCancelled)
        device.wifi.connect(UK_WIFI)

        assertEquals(HOME, device.switched?.previous)
        assertFalse(device.coordinator.isProfileCurrentlySatisfied(direct))
    }

    @Test
    fun wrongCountry_keepsTheAppClosedAndGoesBack() = runTest {
        val device = Device(saved = listOf(HOME, UK_WIFI), country = "US")

        val result = device.coordinator.activate(uk) as ActivationProgress.Warning

        assertTrue(result.message, result.message.startsWith("The Wi-Fi is in US, not UK"))
        assertTrue(device.dispatcher.opened.isEmpty())
        assertEquals(HOME, device.wifi.now.name)
        assertNull(device.session)
        assertFalse(device.coordinator.isProfileCurrentlySatisfied(uk))
    }

    @Test
    fun onACable_asksToUnplugItAndChangesNothing() = runTest {
        val device = Device(saved = listOf(UK_WIFI))
        device.wifi.now = WifiState(usesCable = true)

        val result = device.coordinator.activate(uk) as ActivationProgress.Warning

        assertTrue(result.message, result.message.contains("network cable"))
        assertTrue(device.wifi.joined.isEmpty())
        assertTrue(device.dispatcher.opened.isEmpty())
    }

    @Test
    fun networkWithoutInternet_saysSo() = runTest {
        val device = Device(saved = null)
        val switching = async { device.coordinator.activate(uk) }
        runCurrent()
        device.wifi.connect(UK_WIFI, isDefault = false)

        val result = switching.await() as ActivationProgress.Warning

        assertTrue(result.message, result.message.contains("has no internet"))
        assertTrue(device.dispatcher.opened.isEmpty())
    }

    @Test
    fun networkWithASignInPage_keepsTheAppClosed() = runTest {
        // The only network, so Android uses it anyway, and the country lookup can't answer.
        val device = Device(saved = null, country = null)
        val switching = async { device.coordinator.activate(uk) }
        runCurrent()
        device.wifi.connect(UK_WIFI, hasInternet = false)

        val result = switching.await() as ActivationProgress.Warning

        assertTrue(result.message, result.message.contains("has no internet"))
        assertTrue(device.dispatcher.opened.isEmpty())
    }

    @Test
    fun secondNetworkOutOfRange_goesHomeRatherThanStayOnTheFirst() = runTest {
        val device = Device(saved = listOf(HOME, UK_WIFI, "Example UK 2"))
        device.wifi.outOfRange = setOf("Example UK 2")
        device.coordinator.activate(uk)

        assertTrue(device.coordinator.activate(uk.copy(id = "uk-2", tunnelName = "Example UK 2")) is ActivationProgress.Warning)

        assertEquals(HOME, device.wifi.now.name)
        assertNull(device.switched)
    }

    @Test
    fun secondNetworkNeverPicked_stillKnowsTheFirstIsntTheUsualOne() = runTest {
        val device = Device(saved = null)
        val switching = async { device.coordinator.activate(uk) }
        runCurrent()
        device.wifi.connect(UK_WIFI)
        switching.await()

        device.coordinator.activate(uk.copy(id = "uk-2", tunnelName = "Example UK 2"))

        assertEquals(HOME, device.switched?.previous)
        assertFalse(device.coordinator.isProfileCurrentlySatisfied(direct))
    }

    @Test
    fun profileForTheUsualNetwork_leavesNothingToGoBackFrom() = runTest {
        val device = Device(saved = listOf(HOME, UK_WIFI))
        device.coordinator.activate(uk)

        assertTrue(device.coordinator.activate(uk.copy(id = "home", tunnelName = HOME)) is ActivationProgress.Active)

        assertEquals(HOME, device.wifi.now.name)
        assertNull(device.switched)
    }

    @Test
    fun noVpnProfile_goesBackToTheUsualWifiFirst() = runTest {
        val device = Device(saved = listOf(HOME, UK_WIFI))
        device.coordinator.activate(uk)
        assertFalse("The UK Wi-Fi isn't the usual connection", device.coordinator.isProfileCurrentlySatisfied(direct))

        val result = device.coordinator.activate(direct)

        assertTrue("$result", result is ActivationProgress.Active)
        assertEquals(HOME, device.wifi.now.name)
        assertNull(device.session)
        assertTrue(device.coordinator.isProfileCurrentlySatisfied(direct))
    }

    @Test
    fun noVpnProfileWithoutShizuku_staysClosedWhileOnTheOtherCountrysWifi() = runTest {
        val device = Device(saved = null)
        val switching = async { device.coordinator.activate(uk) }
        runCurrent()
        device.wifi.connect(UK_WIFI)
        switching.await()

        val result = device.coordinator.activate(direct)

        assertTrue("$result", result is ActivationProgress.Warning)
        assertEquals(listOf<String?>(IPLAYER), device.dispatcher.opened)
    }

    @Test
    fun switchingBetweenAVpnAndWifi_dropsOneForTheOther() = runTest {
        val device = Device(saved = listOf(HOME, UK_WIFI))
        val vpnProfile = profile(VpnBackend.SOCKS_WRAPPER, "london", "com.example.vpnapp")
        device.coordinator.activate(vpnProfile)
        assertTrue(device.vpn.value.isConnected)

        assertTrue(device.coordinator.activate(uk) is ActivationProgress.Active)
        assertFalse(device.vpn.value.isConnected)
        assertEquals(UK_WIFI, device.wifi.now.name)

        assertTrue(device.coordinator.activate(vpnProfile) is ActivationProgress.Active)
        assertTrue(device.vpn.value.isConnected)
        assertEquals(HOME, device.wifi.now.name)
    }

    @Test
    fun fromOneProfilesWifiToAnothers_stopStillGoesHome() = runTest {
        val device = Device(saved = listOf(HOME, UK_WIFI, "Example UK 2"))
        device.coordinator.activate(uk)
        device.coordinator.activate(uk.copy(id = "uk-2", tunnelName = "Example UK 2"))

        device.coordinator.deactivateAll()

        assertEquals(HOME, device.wifi.now.name)
    }

    @Test
    fun alreadyOnTheNetwork_stopLeavesItAlone() = runTest {
        val device = Device(saved = listOf(HOME, UK_WIFI))
        device.wifi.connect(UK_WIFI)
        assertTrue(device.coordinator.activate(uk) is ActivationProgress.Active)

        device.coordinator.deactivateAll()

        assertTrue(device.wifi.joined.isEmpty())
        assertEquals(UK_WIFI, device.wifi.now.name)
    }

    @Test
    fun leavingTheNetworkEndsTheProfileAndIsNeverUndone() = runTest {
        val device = Device(saved = listOf(HOME, UK_WIFI))
        device.coordinator.activate(uk)
        assertFalse(device.coordinator.isSessionOver(device.session))

        device.wifi.connect("Example Cafe")

        assertTrue(device.coordinator.isSessionOver(device.session))
        assertFalse(device.coordinator.isProfileCurrentlySatisfied(uk))
        device.coordinator.deactivateAll()
        assertEquals("Example Cafe", device.wifi.now.name)
    }

    @Test
    fun noNetworkChosen_saysToChooseOne() = runTest {
        val device = Device(saved = listOf(HOME))
        val result = device.coordinator.activate(uk.copy(tunnelName = null)) as ActivationProgress.Warning
        assertTrue(result.message, result.message.contains("Choose a Wi-Fi network"))
    }

    @Test
    fun joinFails_turnsTheLocationOffAgain() = runTest {
        val device = Device(saved = listOf(HOME, UK_WIFI))
        device.wifi.outOfRange = setOf(UK_WIFI)
        val result = device.coordinator.activate(uk.copy(setLocation = true))
        assertTrue("$result", result is ActivationProgress.Warning)
        assertEquals(result, device.coordinator.progress.value)
        assertFalse(device.mock.value.isActive)
    }

    @Test
    fun directProfileStillOnSwitchedWifi_turnsTheLocationOffAgain() = runTest {
        val device = Device(saved = null)
        device.wifi.connect(UK_WIFI)
        device.switched = SwitchedWifi(listOf(UK_WIFI), HOME)
        val result = device.coordinator.activate(direct.copy(setLocation = true))
        assertTrue("$result", result is ActivationProgress.Warning)
        assertEquals(result, device.coordinator.progress.value)
        assertFalse(device.mock.value.isActive)
    }

    @Test
    fun readsSavedNetworksAsAndroidPrintsThem() {
        val output = """
            |Network Id      SSID                         Security type
            |0            Example Home                     wpa2-psk/wpa3-sae^
            |12           Example (UK) 5 GHz               open
            |3            A name that is exactly 32 chars! wpa2
        """.trimMargin()
        assertEquals(
            listOf(
                SavedWifi(0, "Example Home"),
                SavedWifi(12, "Example (UK) 5 GHz"),
                SavedWifi(3, "A name that is exactly 32 chars!")
            ),
            parseSavedNetworks(output)
        )
        assertEquals(emptyList<SavedWifi>(), parseSavedNetworks("No networks"))
    }

    @Test
    fun readsTheConnectedNetworkAsAndroidPrintsIt() {
        assertEquals(
            "Example UK",
            parseConnectedNetwork("Wifi is enabled\n==== Primary ClientModeManager instance ====\nWifi is connected to \"Example UK\"\nWifiInfo: x")
        )
        assertNull(parseConnectedNetwork("Wifi is enabled\nWifi is not connected"))
        assertNull(parseConnectedNetwork("Wifi is connected to <unknown ssid>"))
    }

    private companion object {
        const val HOME = "Example Home"
        const val UK_WIFI = "Example UK"
        const val IPLAYER = "bbc.iplayer.android"
    }
}
