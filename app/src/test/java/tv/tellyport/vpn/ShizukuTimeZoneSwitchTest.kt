package tv.tellyport.vpn

import android.content.Intent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.location.MockLocationStatus
import tv.tellyport.shizuku.TimeZoneSwitcher
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShizukuTimeZoneSwitchTest {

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

    private class FakeTimeZoneSwitcher(
        var currentZone: String = "Europe/London",
        var succeed: Boolean = true,
        private val events: MutableList<String>
    ) : TimeZoneSwitcher {
        override fun currentTimeZoneId(): String = currentZone
        override suspend fun setTimeZone(timeZoneId: String): Boolean {
            events += "setTz:$timeZoneId"
            if (!succeed) return false
            currentZone = timeZoneId
            return true
        }
    }

    private val nyProfile = RegionalProfile(
        id = "us-ny",
        name = "New York",
        regionCode = "US",
        latitude = 40.7128,
        longitude = -74.0060,
        vpnBackend = VpnBackend.TAILSCALE,
        mappedPackages = listOf("com.cbs.ott")
    )

    private val sydneyProfile = RegionalProfile(
        id = "au-syd",
        name = "Sydney",
        regionCode = "AU",
        latitude = -33.8688,
        longitude = 151.2093,
        vpnBackend = VpnBackend.TAILSCALE,
        mappedPackages = listOf("au.com.stan.and")
    )

    private val ukProfile = RegionalProfile(
        id = "uk-lon",
        name = "London",
        regionCode = "GB",
        latitude = 51.5074,
        longitude = -0.1278,
        vpnBackend = VpnBackend.TAILSCALE,
        mappedPackages = listOf("bbc.iplayer.android")
    )

    @Test
    fun activateAndDeactivate_switchesTimeZonePreservesOriginalAcrossProfilesAndRestores() = runTest {
        val events = mutableListOf<String>()
        val switcher = FakeTimeZoneSwitcher(currentZone = "Europe/London", events = events)
        var savedOriginal: String? = null
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 10L,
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
                    injectionCount = 1L
                )
            },
            stopMockLocation = { mockStatus.value = MockLocationStatus() },
            requestLocationAfterConnectProvider = { false },
            setTimeZoneWithShizukuProvider = { true },
            timeZoneSwitcher = switcher,
            switchedTimeZoneProvider = { savedOriginal },
            persistSwitchedTimeZone = { savedOriginal = it },
            pendingMockStart = AtomicLong(0L)
        )

        // 1. Switch to New York: sets America/New_York before launching and saves Europe/London.
        val r1 = coordinator.activate(nyProfile, targetPackageOverride = "com.cbs.ott")
        assertTrue(r1 is ActivationProgress.Active)
        assertEquals("America/New_York", switcher.currentZone)
        assertEquals("Europe/London", savedOriginal)
        assertEquals(listOf("setTz:America/New_York", "launch:com.cbs.ott"), events)

        // 2. Switch to Sydney: sets Australia/Sydney and keeps Europe/London as the original.
        events.clear()
        val r2 = coordinator.activate(sydneyProfile, targetPackageOverride = "au.com.stan.and")
        assertTrue(r2 is ActivationProgress.Active)
        assertEquals("Australia/Sydney", switcher.currentZone)
        assertEquals("Europe/London", savedOriginal)
        assertEquals(listOf("setTz:Australia/Sydney", "launch:au.com.stan.and"), events)

        // 3. Deactivate: restores Europe/London and clears persisted original.
        events.clear()
        coordinator.deactivateAll()
        assertEquals("Europe/London", switcher.currentZone)
        assertNull(savedOriginal)
        assertEquals(listOf("setTz:Europe/London"), events)
    }

    @Test
    fun activate_skipsTimeZoneSwitchWhenSettingIsOff() = runTest {
        val events = mutableListOf<String>()
        val switcher = FakeTimeZoneSwitcher(currentZone = "Europe/London", events = events)
        var savedOriginal: String? = null
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 10L,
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
                    injectionCount = 1L
                )
            },
            stopMockLocation = {},
            requestLocationAfterConnectProvider = { false },
            setTimeZoneWithShizukuProvider = { false },
            timeZoneSwitcher = switcher,
            switchedTimeZoneProvider = { savedOriginal },
            persistSwitchedTimeZone = { savedOriginal = it },
            pendingMockStart = AtomicLong(0L)
        )

        val result = coordinator.activate(nyProfile, targetPackageOverride = "com.cbs.ott")
        assertTrue(result is ActivationProgress.Active)
        assertEquals("Europe/London", switcher.currentZone)
        assertNull(savedOriginal)
        assertEquals(listOf("launch:com.cbs.ott"), events)
    }

    @Test
    fun activate_onLocalBypassRestoresPreviouslySwitchedTimeZone() = runTest {
        val events = mutableListOf<String>()
        val switcher = FakeTimeZoneSwitcher(currentZone = "America/New_York", events = events)
        var savedOriginal: String? = "Europe/London"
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
            requestLocationAfterConnectProvider = { false },
            setTimeZoneWithShizukuProvider = { true },
            timeZoneSwitcher = switcher,
            switchedTimeZoneProvider = { savedOriginal },
            persistSwitchedTimeZone = { savedOriginal = it },
            pendingMockStart = AtomicLong(0L)
        )

        val result = coordinator.activate(
            ukProfile,
            targetPackageOverride = "bbc.iplayer.android",
            allowLocalBypass = true
        )
        assertTrue(result is ActivationProgress.Active)
        assertEquals("Europe/London", switcher.currentZone)
        assertNull(savedOriginal)
        assertEquals(listOf("setTz:Europe/London", "launch:bbc.iplayer.android"), events)
    }

    @Test
    fun activate_stillLaunchesAppAndNotifiesUserWhenShizukuSetTimeZoneFails() = runTest {
        val events = mutableListOf<String>()
        val notices = mutableListOf<String>()
        val switcher = FakeTimeZoneSwitcher(currentZone = "Europe/London", succeed = false, events = events)
        var savedOriginal: String? = null
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 10L,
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
                    injectionCount = 1L
                )
            },
            stopMockLocation = {},
            requestLocationAfterConnectProvider = { false },
            setTimeZoneWithShizukuProvider = { true },
            timeZoneSwitcher = switcher,
            switchedTimeZoneProvider = { savedOriginal },
            persistSwitchedTimeZone = { savedOriginal = it },
            notifyUser = { notices += it },
            pendingMockStart = AtomicLong(0L)
        )

        val result = coordinator.activate(nyProfile, targetPackageOverride = "com.cbs.ott")
        assertTrue(result is ActivationProgress.Active)
        assertEquals(
            ProfileActivationCoordinator.TIME_ZONE_SET_FAILED_NOTICE,
            (result as ActivationProgress.Active).notice
        )
        assertEquals(listOf(ProfileActivationCoordinator.TIME_ZONE_SET_FAILED_NOTICE), notices)
        assertNull(savedOriginal)
        assertEquals(listOf("setTz:America/New_York", "launch:com.cbs.ott"), events)
    }

    @Test
    fun activate_revalidatesVpnEvenWhenShizukuSetTimeZoneFails() = runTest {
        val events = mutableListOf<String>()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 10L,
                inferredBackend = InferredVpnBackend.TAILSCALE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val switcher = object : TimeZoneSwitcher {
            override fun currentTimeZoneId(): String = "Europe/London"
            override suspend fun setTimeZone(timeZoneId: String): Boolean {
                events += "setTz:$timeZoneId"
                vpnState.value = VpnConnectionState(isConnected = false)
                return false
            }
        }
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
                    injectionCount = 1L
                )
            },
            stopMockLocation = { mockStatus.value = MockLocationStatus() },
            stopMockLocationConfirmed = { stopId ->
                mockStatus.value = MockLocationStatus(stoppedRequestId = stopId)
            },
            isStopConfirmed = { status, stopId -> !status.isActive && status.stoppedRequestId == stopId },
            requestLocationAfterConnectProvider = { false },
            setTimeZoneWithShizukuProvider = { true },
            timeZoneSwitcher = switcher,
            pendingMockStart = AtomicLong(0L)
        )

        val result = coordinator.activate(nyProfile, targetPackageOverride = "com.cbs.ott")
        assertTrue(result is ActivationProgress.Warning)
        assertEquals(listOf("setTz:America/New_York"), events)
    }

    @Test
    fun activate_persistsOriginalZoneBeforeCancellableShizukuCallSoDeactivateRestoresIt() = runTest {
        val events = mutableListOf<String>()
        var currentZone = "Europe/London"
        var savedOriginal: String? = null
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 10L,
                inferredBackend = InferredVpnBackend.TAILSCALE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val switcher = object : TimeZoneSwitcher {
            override fun currentTimeZoneId(): String = currentZone
            override suspend fun setTimeZone(timeZoneId: String): Boolean {
                events += "setTz:$timeZoneId"
                currentZone = timeZoneId
                if (timeZoneId == "America/New_York") {
                    throw kotlinx.coroutines.CancellationException("cancelled mid-IPC")
                }
                return true
            }
        }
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
                    injectionCount = 1L
                )
            },
            stopMockLocation = { mockStatus.value = MockLocationStatus() },
            requestLocationAfterConnectProvider = { false },
            setTimeZoneWithShizukuProvider = { true },
            timeZoneSwitcher = switcher,
            switchedTimeZoneProvider = { savedOriginal },
            persistSwitchedTimeZone = { savedOriginal = it },
            pendingMockStart = AtomicLong(0L)
        )

        var cancelled = false
        try {
            coordinator.activate(nyProfile, targetPackageOverride = "com.cbs.ott")
        } catch (_: kotlinx.coroutines.CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertEquals("Europe/London", savedOriginal)

        coordinator.deactivateAll()
        assertEquals("Europe/London", currentZone)
        assertNull(savedOriginal)
    }

    @Test
    fun reconcileSwitchedTimeZoneIfIdle_restoresAfterRebootAndPreservesIfUnavailableOrActive() = runTest {
        val events = mutableListOf<String>()
        val switcher = FakeTimeZoneSwitcher(currentZone = "America/New_York", succeed = false, events = events)
        var savedOriginal: String? = "Europe/London"
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var persistedSession: tv.tellyport.data.ActiveVpnSession? = null
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(RecordingDispatcher(events)),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, _ -> },
            stopMockLocation = {},
            persistedSessionProvider = { persistedSession },
            timeZoneSwitcher = switcher,
            switchedTimeZoneProvider = { savedOriginal },
            persistSwitchedTimeZone = { savedOriginal = it },
            pendingMockStart = AtomicLong(0L)
        )

        // 1. If a profile is still active, leave the time zone and saved original untouched.
        mockStatus.value = MockLocationStatus(isActive = true, activeProfileId = nyProfile.id)
        assertEquals(false, coordinator.reconcileSwitchedTimeZoneIfIdle())
        assertEquals("America/New_York", switcher.currentZone)
        assertEquals("Europe/London", savedOriginal)
        assertTrue(events.isEmpty())

        // 2. Even with a stale persisted session whose VPN is gone, restore once Shizuku is ready;
        //    while Shizuku isn't ready yet, preserve savedOriginal for retry.
        mockStatus.value = MockLocationStatus()
        persistedSession = tv.tellyport.data.ActiveVpnSession(
            profileId = nyProfile.id,
            vpnBackend = VpnBackend.TAILSCALE,
            networkHandle = 10L
        )
        assertEquals(false, coordinator.reconcileSwitchedTimeZoneIfIdle())
        assertEquals("America/New_York", switcher.currentZone)
        assertEquals("Europe/London", savedOriginal)

        // 3. Once Shizuku comes up (e.g. after BootRecoveryJobService), restore and clear savedOriginal.
        switcher.succeed = true
        assertTrue(coordinator.reconcileSwitchedTimeZoneIfIdle())
        assertEquals("Europe/London", switcher.currentZone)
        assertNull(savedOriginal)
    }
}
