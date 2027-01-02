package tv.tellyport.apps

import android.content.Intent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.AutoDisconnectSettings
import tv.tellyport.data.RegionalProfile
import tv.tellyport.location.MockLocationStatus
import tv.tellyport.vpn.IntentDispatcher
import tv.tellyport.vpn.ProfileActivationCoordinator
import tv.tellyport.vpn.VpnConnectionState
import tv.tellyport.vpn.VpnController

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomeWaitTest {
    private class NoopDispatcher : IntentDispatcher {
        override fun sendBroadcast(intent: Intent) {}
        override fun startActivity(intent: Intent) = true
        override fun resolveLaunchIntent(packageName: String) = Intent(Intent.ACTION_MAIN).setPackage(packageName)
    }

    private var settings = AutoDisconnectSettings(enabled = true, gracePeriodSeconds = 60)
    private var active = true
    private var autoSwitch = false
    private var turnedOff = 0
    private var holdProfiles: CompletableDeferred<Unit>? = null
    private var holdTurnOff: CompletableDeferred<Unit>? = null

    private val coordinator = ProfileActivationCoordinator(
        vpnController = VpnController(NoopDispatcher()),
        vpnStateFlow = MutableStateFlow(VpnConnectionState(isConnected = false)),
        mockLocationStatusFlow = MutableStateFlow(MockLocationStatus()),
        startMockLocation = { _, _ -> },
        stopMockLocation = {}
    )

    private fun TestScope.homeWait() = HomeWait(
        scope = backgroundScope,
        settings = { settings },
        hasActiveSessionOrVpn = { active },
        profiles = {
            holdProfiles?.await()
            listOf(
                RegionalProfile(
                    id = "at", name = "Vienna", regionCode = "AT", latitude = 48.2, longitude = 16.4,
                    mappedPackages = listOf("com.example.orf")
                )
            )
        },
        coordinator = coordinator,
        autoSwitchRuns = { autoSwitch },
        turnOff = {
            holdTurnOff?.await()
            turnedOff++
        }
    )

    private fun TestScope.pass(seconds: Int) {
        advanceTimeBy(seconds * 1_000L)
        runCurrent()
    }

    @Test
    fun turnsOffAfterTheWaitOnHome_andNotBefore() = runTest {
        homeWait().onHome()
        pass(59)
        assertEquals(0, turnedOff)
        pass(1)
        assertEquals(1, turnedOff)
    }

    @Test
    fun whenAppClosesAlone_doesNotStartHomeWait() = runTest {
        settings = AutoDisconnectSettings(enabled = false, whenAppCloses = true, gracePeriodSeconds = 60)
        homeWait().onHome()
        pass(120)
        assertEquals(0, turnedOff)
    }

    @Test
    fun theHomeSettingAloneIsEnough_andWithNeitherItStaysOn() = runTest {
        settings = AutoDisconnectSettings(gracePeriodSeconds = 60)
        val wait = homeWait()
        wait.onHome()
        pass(120)
        assertEquals(0, turnedOff)
        settings = settings.copy(enabled = true)
        wait.onHome()
        pass(60)
        assertEquals(1, turnedOff)
    }

    @Test
    fun goingBackToTheProfilesApp_orSomewhereUnknown_keepsItOn() = runTest {
        val wait = homeWait()
        // No profile has it, but it was opened in this region from a launcher.
        coordinator.noteAppOpened("com.example.news")
        // Settings and VPN apps pause the wait too, as with auto-switch.
        for (opened in listOf("com.example.orf", "com.example.news", null, "com.android.tv.settings", "tv.tellyport")) {
            wait.onHome()
            pass(30)
            wait.onLeft(opened)
            pass(120)
            assertEquals("after opening $opened", 0, turnedOff)
        }
    }

    @Test
    fun openingAnAppWithoutAProfile_keepsTheWaitGoing() = runTest {
        val wait = homeWait()
        wait.onHome()
        pass(30)
        wait.onLeft("com.example.other")
        // Back on Home for a moment: the time already waited counts.
        wait.onHome()
        pass(30)
        assertEquals(1, turnedOff)
    }

    @Test
    fun theWaitEndingWhileTheOpenedAppIsLookedUp_dependsOnTheApp() = runTest {
        for ((opened, expected) in listOf("com.example.orf" to 0, "com.example.other" to 1)) {
            val hold = CompletableDeferred<Unit>()
            holdProfiles = hold
            val wait = homeWait()
            wait.onHome()
            pass(59)
            backgroundScope.launch { wait.onLeft(opened) }
            pass(5)
            assertEquals("while looking up $opened", 0, turnedOff)
            hold.complete(Unit)
            runCurrent()
            assertEquals("after opening $opened", expected, turnedOff)
        }
    }

    @Test
    fun withAutoSwitchOn_orNothingOn_itDoesNothing() = runTest {
        val wait = homeWait()
        autoSwitch = true
        wait.onHome()
        pass(120)
        autoSwitch = false
        active = false
        wait.onHome()
        pass(120)
        assertEquals(0, turnedOff)
    }

    @Test
    fun turningOff_isntCutShortByOpeningAnApp() = runTest {
        val hold = CompletableDeferred<Unit>()
        holdTurnOff = hold
        val wait = homeWait()
        wait.onHome()
        pass(60)
        wait.cancel()
        hold.complete(Unit)
        runCurrent()
        assertEquals(1, turnedOff)
    }
}
