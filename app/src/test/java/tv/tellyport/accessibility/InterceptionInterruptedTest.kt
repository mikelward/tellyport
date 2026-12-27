package tv.tellyport.accessibility

import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.ActiveVpnSession
import tv.tellyport.data.AutoDisconnectSettings
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.location.MockLocationStatus
import tv.tellyport.shizuku.ForceStopResult
import tv.tellyport.shizuku.PackageForceStopper
import tv.tellyport.vpn.EgressCountryLookup
import tv.tellyport.vpn.EgressCountryVerifier
import tv.tellyport.vpn.InferredVpnBackend
import tv.tellyport.vpn.IntentDispatcher
import tv.tellyport.vpn.ProfileActivationCoordinator
import tv.tellyport.vpn.VpnConnectionState
import tv.tellyport.vpn.VpnController

/** What happens to an intercepted launch that fails, or that the user interrupts. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InterceptionInterruptedTest {

    private val launched = mutableListOf<String?>()
    private val forceStopped = mutableListOf<String>()
    private var homeActions = 0
    private var onLaunch: () -> Unit = {}
    private var mockStops = 0
    private val vpnState = MutableStateFlow(VpnConnectionState())
    private val mockStatus = MutableStateFlow(MockLocationStatus())
    private var session: ActiveVpnSession? = null
    private var verifyCountry = true
    private var exitCountry = "US"
    private var autoDisconnect = false
    private var streaming: tv.tellyport.data.IpSignalLevel? = null
    private var canShowOpenAnyway = true
    private var openAnywayShown = 0
    private val warnings = mutableListOf<String>()
    private var beforeReadingProfiles: suspend () -> Unit = {}

    private val london = RegionalProfile(
        id = "uk",
        name = "London",
        regionCode = "UK",
        latitude = 51.5,
        longitude = -0.1,
        vpnBackend = VpnBackend.TAILSCALE,
        mappedPackages = listOf(APP)
    )

    private fun connectVpn() {
        vpnState.value = VpnConnectionState(
            isConnected = true,
            networkHandle = 5L,
            inferredBackend = InferredVpnBackend.TAILSCALE
        )
    }

    private fun engine(testScope: TestScope): AppLaunchInterceptionEngine {
        val dispatcher = object : IntentDispatcher {
            override fun sendBroadcast(intent: Intent) = Unit
            override fun startActivity(intent: Intent): Boolean {
                launched += intent.`package`
                onLaunch()
                return true
            }
            override fun resolveLaunchIntent(packageName: String): Intent =
                Intent(Intent.ACTION_MAIN).apply { `package` = packageName }
        }
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sid,
                    activeProfileId = profile.id,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = {
                mockStops++
                mockStatus.value = MockLocationStatus()
            },
            persistedSessionProvider = { session },
            persistActiveSession = { session = it },
            verifyEgressCountryProvider = { verifyCountry },
            egressCountryVerifier = EgressCountryVerifier(object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode() = exitCountry
                override suspend fun fetchEgress() = tv.tellyport.vpn.EgressInfo(
                    countryCode = exitCountry,
                    exit = streaming?.let { tv.tellyport.data.VpnExit(ip = "203.0.113.5", streaming = it) }
                )
            })
        )
        return AppLaunchInterceptionEngine(
            scope = testScope,
            profilesProvider = {
                beforeReadingProfiles()
                listOf(london)
            },
            autoDisconnectSettingsProvider = {
                AutoDisconnectSettings(enabled = autoDisconnect, gracePeriodSeconds = 60, whenUnmappedAppOpens = false)
            },
            hasActiveSessionOrVpn = { vpnState.value.isConnected || mockStatus.value.isActive },
            coordinator = coordinator,
            forceStopper = object : PackageForceStopper {
                override fun forceStop(packageName: String): ForceStopResult {
                    forceStopped += packageName
                    return ForceStopResult.SHIZUKU_FORCE_STOPPED
                }
            },
            performGlobalHomeAction = {
                homeActions++
                true
            },
            showBanner = { message, isWarning -> if (isWarning) warnings += message },
            showOpenAnyway = {
                if (canShowOpenAnyway) openAnywayShown++
                canShowOpenAnyway
            },
            clockElapsedMs = { testScope.testScheduler.currentTime }
        )
    }

    private suspend fun AppLaunchInterceptionEngine.show(packageName: String) =
        handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, packageName)

    @Test
    fun turningOffTheCountryCheckAfterAMismatch_launchesTheAppOnce() = runTest {
        connectVpn()
        val engine = engine(this)
        engine.show(APP)
        assertEquals(emptyList<String>(), launched)

        verifyCountry = false
        repeat(5) {
            engine.show(APP)
            advanceTimeBy(500)
        }

        assertEquals(listOf<String?>(APP), launched)
    }

    @Test
    fun reopeningTheAppWhileConnecting_sendsItHomeAgain() = runTest {
        val engine = engine(this)
        val switching = async { engine.show(APP) }
        runCurrent()
        engine.show(HOME)
        advanceTimeBy(3_000)

        // Still connecting, so the app must not stay open on the current region.
        engine.show(APP)
        // The rest of the app's own burst of window events is not another reopen.
        engine.show(APP)
        assertEquals(2, homeActions)
        assertEquals(listOf(APP, APP), forceStopped)

        advanceTimeBy(20_000)
        switching.await()
        assertEquals(emptyList<String>(), launched)
    }

    @Test
    fun reopeningTheAppWhileConnecting_stillLaunchesItOnceConnected() = runTest {
        exitCountry = "GB"
        val engine = engine(this)
        val switching = async { engine.show(APP) }
        runCurrent()
        engine.show(HOME)
        engine.show(APP)
        engine.show(HOME)

        connectVpn()
        advanceTimeBy(5_000)
        switching.await()

        assertEquals(listOf<String?>(APP), launched)
        engine.show(APP)
        assertEquals(2, homeActions)
    }

    @Test
    fun ourOwnRelaunchShowingBeforeTheSwitchReturns_isNotSentHome() = runTest {
        exitCountry = "GB"
        val engine = engine(this)
        // The app's window event is handled before activate() has returned from launching it.
        onLaunch = { launch(UnconfinedTestDispatcher(testScheduler)) { engine.show(APP) } }
        val switching = async { engine.show(APP) }
        runCurrent()
        engine.show(HOME)
        connectVpn()
        advanceTimeBy(5_000)
        switching.await()

        assertEquals(listOf<String?>(APP), launched)
        assertEquals(1, homeActions)
        assertEquals(listOf(APP), forceStopped)
    }

    @Test
    fun failedLaunchLeavingTheUserOnHome_stillAutoDisconnects() = runTest {
        autoDisconnect = true
        val engine = engine(this)
        val switching = async { engine.show(APP) }
        runCurrent()
        engine.show(HOME)
        connectVpn()
        advanceTimeBy(1_000)
        switching.await()
        assertEquals(emptyList<String>(), launched)
        assertTrue(vpnState.value.isConnected)
        assertEquals(0, mockStops)

        advanceTimeBy(61_000)
        assertEquals(1, mockStops)
    }

    @Test
    fun failedLaunchAfterTheUserOpenedAnotherApp_doesNotAutoDisconnect() = runTest {
        autoDisconnect = true
        val engine = engine(this)
        val switching = async { engine.show(APP) }
        runCurrent()
        engine.show(HOME)
        engine.show("com.android.tv.settings")
        connectVpn()
        advanceTimeBy(1_000)
        switching.await()

        advanceTimeBy(600_000)
        assertEquals(0, mockStops)
    }

    @Test
    fun openingAnUnmappedAppWhileConnecting_isNotCoveredByTheEarlierOne() = runTest {
        exitCountry = "GB"
        val engine = engine(this)
        val switching = async { engine.show(APP) }
        runCurrent()
        engine.show(HOME)
        engine.show(OTHER)
        connectVpn()
        advanceTimeBy(5_000)
        switching.await()

        assertEquals(emptyList<String>(), launched)
        // The switch finished, so the app now opens straight away.
        engine.show(HOME)
        engine.show(APP)
        assertEquals(1, homeActions)
    }

    @Test
    fun reopeningTheAppAfterAnUnmappedOne_launchesIt() = runTest {
        exitCountry = "GB"
        val engine = engine(this)
        val switching = async { engine.show(APP) }
        runCurrent()
        engine.show(HOME)
        engine.show(OTHER)
        engine.show(HOME)
        engine.show(APP)
        connectVpn()
        advanceTimeBy(5_000)
        switching.await()

        assertEquals(listOf<String?>(APP), launched)
    }

    @Test
    fun reopeningTheAppBeforeTheOtherOneIsHandled_launchesIt() = runTest {
        exitCountry = "GB"
        val engine = engine(this)
        val switching = async { engine.show(APP) }
        runCurrent()
        engine.show(HOME)
        val reading = CompletableDeferred<Unit>()
        beforeReadingProfiles = { reading.await() }
        val other = async { engine.show(OTHER) }
        runCurrent()
        beforeReadingProfiles = {}
        engine.show(APP)
        engine.show(HOME)
        reading.complete(Unit)
        other.await()
        connectVpn()
        advanceTimeBy(5_000)
        switching.await()

        assertEquals(listOf<String?>(APP), launched)
    }

    @Test
    fun openingAnotherAppBeforeAReopeningIsHandled_isLeftAlone() = runTest {
        exitCountry = "GB"
        val engine = engine(this)
        val switching = async { engine.show(APP) }
        runCurrent()
        engine.show(HOME)
        val reading = CompletableDeferred<Unit>()
        beforeReadingProfiles = { reading.await() }
        val reopening = async { engine.show(APP) }
        runCurrent()
        beforeReadingProfiles = {}
        engine.show(OTHER)
        val homeActionsBefore = homeActions
        val forceStopsBefore = forceStopped.size
        reading.complete(Unit)
        reopening.await()
        connectVpn()
        advanceTimeBy(5_000)
        switching.await()

        assertEquals(emptyList<String>(), launched)
        assertEquals("the app now in use must not be sent Home", homeActionsBefore, homeActions)
        assertEquals("it must not stay open on the wrong region", forceStopsBefore + 1, forceStopped.size)
    }

    @Test
    fun thePreviousAppsLastWindowBeforeHome_doesNotStopTheLaunch() = runTest {
        exitCountry = "GB"
        val engine = engine(this)
        val switching = async { engine.show(APP) }
        runCurrent()
        engine.show(OTHER)
        engine.show(HOME)
        connectVpn()
        advanceTimeBy(5_000)
        switching.await()

        assertEquals(listOf<String?>(APP), launched)
    }

    @Test
    fun goingHomeAfterAnUnmappedApp_stillAutoDisconnects() = runTest {
        exitCountry = "GB"
        autoDisconnect = true
        val engine = engine(this)
        val switching = async { engine.show(APP) }
        runCurrent()
        engine.show(HOME)
        engine.show(OTHER)
        engine.show(HOME)
        connectVpn()
        advanceTimeBy(5_000)
        switching.await()
        assertEquals(emptyList<String>(), launched)

        advanceTimeBy(61_000)
        assertEquals(1, mockStops)
    }

    @Test
    fun aFlaggedServer_offersOpenAnyway_orSaysWhyWhenItCant() = runTest {
        exitCountry = "GB"
        streaming = tv.tellyport.data.IpSignalLevel.RED
        connectVpn()
        val engine = engine(this)
        engine.show(APP)
        assertEquals(emptyList<String>(), launched)
        assertEquals(1, openAnywayShown)
        assertEquals(emptyList<String>(), warnings)

        canShowOpenAnyway = false
        engine.show(APP)
        assertEquals(emptyList<String>(), launched)
        assertEquals(listOf("London's VPN is flagged for streaming, so BBC iPlayer wasn't opened."), warnings)
    }

    private companion object {
        const val OTHER = "com.example.photos"
        const val APP = "bbc.iplayer.android"
        const val HOME = "com.google.android.apps.tv.launcherx"
    }
}
