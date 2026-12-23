package tv.tellyport.apps

import android.content.Intent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.AutoDisconnectSettings
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.location.MockLocationStatus
import tv.tellyport.vpn.IntentDispatcher
import tv.tellyport.vpn.ProfileActivationCoordinator
import tv.tellyport.vpn.VpnConnectionState
import tv.tellyport.vpn.VpnController

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppCloseTurnOffTest {
    private class NoopDispatcher : IntentDispatcher {
        override fun sendBroadcast(intent: Intent) {}
        override fun startActivity(intent: Intent) = true
        override fun resolveLaunchIntent(packageName: String) = Intent(Intent.ACTION_MAIN).setPackage(packageName)
    }

    private val ny = RegionalProfile(
        id = "ny", name = "New York", regionCode = "US", latitude = 40.7, longitude = -74.0,
        vpnBackend = VpnBackend.TAILSCALE, mappedPackages = listOf("com.cbs.ott")
    )
    private val ldn = RegionalProfile(
        id = "ldn", name = "London", regionCode = "GB", latitude = 51.5, longitude = -0.12,
        vpnBackend = VpnBackend.TAILSCALE, mappedPackages = listOf("bbc.iplayer.android")
    )

    private class Setup(val turnOff: AppCloseTurnOff, val coordinator: ProfileActivationCoordinator, val stops: () -> Int)

    private fun setUp(ownForceStops: Set<String> = emptySet()): Setup {
        var stops = 0
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(NoopDispatcher()),
            vpnStateFlow = MutableStateFlow(VpnConnectionState(isConnected = false)),
            mockLocationStatusFlow = MutableStateFlow(MockLocationStatus()),
            startMockLocation = { _, _ -> },
            stopMockLocation = { stops++ },
            pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L)
        )
        val turnOff = AppCloseTurnOff(
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(whenAppCloses = true) },
            hasActiveSessionOrVpn = { true },
            profilesProvider = { listOf(ny, ldn) },
            activeProfileIdProvider = { "ny" },
            coordinator = coordinator,
            isOwnForceStop = { it in ownForceStops }
        )
        return Setup(turnOff, coordinator) { stops }
    }

    @Test
    fun closingTheActiveProfilesApp_turnsItOff() = runTest {
        val setup = setUp()
        assertEquals("ny", setup.turnOff.handle("com.cbs.ott")?.id)
        assertEquals(1, setup.stops())
        // Another profile's app isn't this one's to turn off.
        assertNull(setup.turnOff.handle("bbc.iplayer.android"))
    }

    @Test
    fun tellyportClosingTheAppToReopenIt_isntTheUserClosingIt() = runTest {
        val setup = setUp(ownForceStops = setOf("com.cbs.ott"))
        assertNull(setup.turnOff.handle("com.cbs.ott"))
        assertEquals(0, setup.stops())
    }

    @Test
    fun aCloseDuringASwitch_leavesTheSwitchAlone() = runTest {
        val setup = setUp()
        // London's VPN never connects here, so its switch is still running.
        val switching = async { setup.coordinator.activate(ldn) }
        runCurrent()
        assertNull(setup.turnOff.handle("com.cbs.ott"))
        assertEquals(0, setup.stops())
        switching.cancel()
    }
}
