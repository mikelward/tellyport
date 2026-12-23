package tv.tellyport.service

import android.Manifest
import android.app.Application
import android.app.Service
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.CountDownLatch
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.location.LocationManager
import android.os.Looper
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import tv.tellyport.R
import tv.tellyport.TellyportApplication
import tv.tellyport.data.ActiveVpnSession
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.location.MockLocationState
import tv.tellyport.vpn.VpnController

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MockLocationServiceTest {

    private val profile = RegionalProfile(
        id = "uk",
        name = "London",
        regionCode = "UK",
        latitude = 51.5074,
        longitude = -0.1278,
        vpnBackend = VpnBackend.NONE
    )

    @Test
    fun start_withoutLocationPermission_reportsFailureWithoutStartingService() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        MockLocationService.start(app, profile, sessionId = 77L)

        assertNull(shadowOf(app).nextStartedService)
        val status = MockLocationState.status.value
        assertFalse(status.isActive)
        assertEquals(77L, status.failedSessionId)
        assertEquals(MockLocationService.FINE_LOCATION_REQUIRED_MESSAGE, status.errorMessage)
    }

    @Test
    fun start_whenForegroundServiceStartDenied_reportsFailureInsteadOfCrashing() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val deniedContext = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent?): ComponentName? {
                throw IllegalStateException("Background foreground service start denied")
            }
        }

        MockLocationService.start(deniedContext, profile, sessionId = 79L)

        val status = MockLocationState.status.value
        assertFalse(status.isActive)
        assertEquals(79L, status.failedSessionId)
        assertNotNull(status.errorMessage)
        assertTrue(status.errorMessage!!.isNotBlank())
    }

    @Test
    fun registerTestProvider_whenProviderRejected_returnsFalseInsteadOfCrashing() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val manager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val controller = Robolectric.buildService(MockLocationService::class.java).create()
        val service = controller.get()
        service.addAndEnableProvider = { _, _ ->
            throw IllegalArgumentException("GPS provider not supported on this device")
        }

        val registered = service.registerTestProvider(
            manager = manager,
            provider = LocationManager.GPS_PROVIDER,
            sessionId = 0L
        )

        assertFalse(registered)
        controller.destroy()
    }

    @Test(expected = SecurityException::class)
    fun registerTestProvider_whenMockPermissionDenied_stillThrowsSecurityException() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val manager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val controller = Robolectric.buildService(MockLocationService::class.java).create()
        val service = controller.get()
        service.addAndEnableProvider = { _, _ ->
            throw SecurityException("not allowed to perform MOCK_LOCATION")
        }

        try {
            service.registerTestProvider(
                manager = manager,
                provider = LocationManager.GPS_PROVIDER,
                sessionId = 0L
            )
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun startCommand_asksSystemToRedeliverIntentAfterProcessKill() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val intent = MockLocationService.buildStartIntent(app, profile, sessionId = 78L)
        val controller = Robolectric.buildService(MockLocationService::class.java, intent).create()

        val result = controller.get().onStartCommand(intent, 0, 1)

        assertEquals(Service.START_REDELIVER_INTENT, result)
        controller.destroy()
    }

    // Before the fix, the worker joined itself and never reached stopSelf. The timeout guards a hang.
    @Test(timeout = 30_000)
    fun providerFailureDuringStart_stopsTheServiceWithoutHanging() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val intent = MockLocationService.buildStartIntent(app, profile, sessionId = 81L)
        val controller = Robolectric.buildService(MockLocationService::class.java, intent).create()
        val service = controller.get()
        // Queued, as on a real worker thread, so the failure runs inside the started job.
        val worker = StandardTestDispatcher()
        service.workerDispatcher = worker
        service.addAndEnableProvider = { _, _ ->
            throw SecurityException("not allowed to perform MOCK_LOCATION")
        }

        service.onStartCommand(intent, 0, 1)
        worker.scheduler.advanceUntilIdle()

        val status = MockLocationState.status.value
        assertFalse(status.isActive)
        assertEquals(81L, status.failedSessionId)
        assertTrue(shadowOf(service).isStoppedBySelf)
        controller.destroy()
    }

    @Test
    fun stopRequest_isConfirmedOnceProvidersAreRemoved() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val stopIntent = MockLocationService.buildStopIntent(app, stopRequestId = 82L)
        val controller = Robolectric.buildService(MockLocationService::class.java, stopIntent).create()

        controller.get().onStartCommand(stopIntent, 0, 1)

        val status = MockLocationState.status.value
        assertFalse(status.isActive)
        assertEquals(82L, status.stoppedRequestId)
        controller.destroy()
    }

    // It used to stop only the location, leaving the VPN connected. The timeout guards a hang.
    @Test(timeout = 30_000)
    @OptIn(ExperimentalCoroutinesApi::class)
    fun theNotificationsStop_disconnectsTheVpnToo() {
        val app = ApplicationProvider.getApplicationContext<TellyportApplication>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        runBlocking {
            app.profileRepository.setWgRemoteControlKey("test-key")
            app.profileRepository.setActiveSession(
                ActiveVpnSession(profileId = "uk", vpnBackend = VpnBackend.WG_TUNNEL, tunnelName = "london")
            )
        }
        val start = MockLocationService.buildStartIntent(app, profile, sessionId = 83L)
        val controller = Robolectric.buildService(MockLocationService::class.java, start).create()
        val service = controller.get()
        service.workerDispatcher = UnconfinedTestDispatcher()
        service.onStartCommand(start, 0, 1)

        val stop = shadowOf(service).lastForegroundNotification.actions.single()
        service.onStartCommand(shadowOf(stop.actionIntent).savedIntent, 0, 2)

        // The saved session is cleared last, once every VPN app has been told to disconnect.
        runBlocking { app.profileRepository.activeSession.first { it == null } }
        val disconnect = shadowOf(app).broadcastIntents.single { it.action == VpnController.ACTION_WG_TUNNEL_DISCONNECT }
        assertEquals("london", disconnect.getStringExtra(VpnController.EXTRA_WG_TUNNEL_NAME))
        controller.destroy()
    }

    @Test(timeout = 30_000)
    fun aFailedTurnOff_saysTheVpnMayStillBeOn() {
        val app = ApplicationProvider.getApplicationContext<TellyportApplication>()
        val cleanedUp = CountDownLatch(1)

        app.turnOff(onFailure = { cleanedUp.countDown() }, deactivate = { throw IllegalStateException("no session") })

        cleanedUp.await()
        // The message is posted from the turn-off's own thread, just after the cleanup.
        while (ShadowToast.getLatestToast() == null) shadowOf(Looper.getMainLooper()).idle()
        assertEquals(app.getString(R.string.turn_off_failed), ShadowToast.getTextOfLatestToast())
    }
}
