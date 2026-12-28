package tv.tellyport.accessibility

import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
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
import tv.tellyport.vpn.ActivationProgress
import tv.tellyport.vpn.InferredVpnBackend
import tv.tellyport.vpn.IntentDispatcher
import tv.tellyport.vpn.ProfileActivationCoordinator
import tv.tellyport.vpn.VpnConnectionState
import tv.tellyport.vpn.VpnController

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppLaunchInterceptionEngineTest {

    private class FakeDispatcher : IntentDispatcher {
        val broadcasts = mutableListOf<Intent>()
        val startedActivities = mutableListOf<Intent>()
        override fun sendBroadcast(intent: Intent) { broadcasts.add(intent) }
        override fun startActivity(intent: Intent): Boolean {
            startedActivities.add(intent)
            return true
        }
        override fun resolveLaunchIntent(packageName: String): Intent {
            return Intent(Intent.ACTION_MAIN).apply { `package` = packageName }
        }
    }

    private class FakeForceStopper : PackageForceStopper {
        val stoppedPackages = mutableListOf<String>()
        override fun forceStop(packageName: String): ForceStopResult {
            stoppedPackages.add(packageName)
            return ForceStopResult.SHIZUKU_FORCE_STOPPED
        }
    }

    @Test
    fun ignoresNonWindowStateEventsAndSystemOwnKeyboardPackages() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(VpnConnectionState())
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val forceStopper = FakeForceStopper()
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, _ -> },
            stopMockLocation = {}
        )

        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = {
                listOf(
                    RegionalProfile(
                        id = "ny",
                        name = "New York",
                        regionCode = "US",
                        latitude = 40.7128,
                        longitude = -74.0060,
                        vpnBackend = VpnBackend.TAILSCALE,
                        mappedPackages = listOf("com.cbs.ott")
                    )
                )
            },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(enabled = false) },
            hasActiveSessionOrVpn = { false },
            coordinator = coordinator,
            forceStopper = forceStopper,
            performGlobalHomeAction = { true }
        )

        assertEquals(
            InterceptionOutcome.Ignored,
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, "com.cbs.ott")
        )
        assertEquals(
            InterceptionOutcome.Ignored,
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "tv.tellyport")
        )
        assertEquals(
            InterceptionOutcome.Ignored,
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.android.systemui")
        )
        assertEquals(
            InterceptionOutcome.Ignored,
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.inputmethod.latin")
        )
        assertEquals(
            InterceptionOutcome.Ignored,
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.unmapped.app")
        )
        assertTrue(forceStopper.stoppedPackages.isEmpty())
    }

    @Test
    fun interceptsMappedApp_sendsHomeForceStopsSwitchesVpnAndRelaunchesAndDebounces() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val forceStopper = FakeForceStopper()
        var homePressCount = 0
        var fakeClockMs = 10_000L
        var persistedSession: ActiveVpnSession? = null

        val nyProfile = RegionalProfile(
            id = "preset-ny",
            name = "New York",
            regionCode = "US",
            latitude = 40.7128,
            longitude = -74.0060,
            vpnBackend = VpnBackend.TAILSCALE,
            mappedPackages = listOf("com.cbs.ott")
        )

        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sid,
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
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it },
            stabilizationDelayMs = 500L
        )

        val toasts = mutableListOf<String>()
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { listOf(nyProfile) },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(enabled = false) },
            hasActiveSessionOrVpn = { vpnState.value.isConnected },
            coordinator = coordinator,
            forceStopper = forceStopper,
            performGlobalHomeAction = {
                homePressCount++
                true
            },
            showToast = { toasts.add(it) },
            clockElapsedMs = { fakeClockMs },
            relaunchDebounceMs = 4_000L
        )

        val outcomeDeferred = async {
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.cbs.ott")
        }
        runCurrent()

        // Toast shown, Home pressed & force-stop executed immediately before VPN finishes connecting.
        assertEquals(listOf("Connecting to 🇺🇸 New York..."), toasts)
        assertEquals(1, homePressCount)
        assertEquals(listOf("com.cbs.ott"), forceStopper.stoppedPackages)

        // Duplicate window event while activation is still in flight must be debounced.
        assertEquals(
            InterceptionOutcome.Debounced,
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.cbs.ott")
        )

        // Tailscale connects + stabilizes.
        vpnState.value = VpnConnectionState(
            isConnected = true,
            networkHandle = 101L,
            inferredBackend = InferredVpnBackend.TAILSCALE
        )
        advanceTimeBy(600L)

        val outcome = outcomeDeferred.await()
        assertTrue(outcome is InterceptionOutcome.Intercepted)
        assertTrue((outcome as InterceptionOutcome.Intercepted).progress is ActivationProgress.Active)
        assertEquals(1, dispatcher.startedActivities.size)
        assertEquals("com.cbs.ott", dispatcher.startedActivities.single().`package`)
        assertTrue((dispatcher.startedActivities.single().flags and Intent.FLAG_ACTIVITY_CLEAR_TASK) != 0)

        // Immediate window event from our own relaunch is debounced.
        fakeClockMs += 500L
        assertEquals(
            InterceptionOutcome.Debounced,
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.cbs.ott")
        )

        // Intra-app window transition after debounce sees AlreadySatisfied without spamming a toast.
        fakeClockMs += 5_000L
        assertEquals(
            InterceptionOutcome.AlreadySatisfied,
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.cbs.ott")
        )
        assertEquals(listOf("Connecting to 🇺🇸 New York..."), toasts)

        // Returning to Home Launcher and reopening com.cbs.ott shows "Already connected to 🇺🇸 New York".
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.apps.tv.launcherx")
        assertEquals(
            InterceptionOutcome.AlreadySatisfied,
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.cbs.ott")
        )
        assertEquals(
            listOf("Connecting to 🇺🇸 New York...", "Already connected to 🇺🇸 New York"),
            toasts
        )
        assertEquals(1, forceStopper.stoppedPackages.size)
    }

    @Test
    fun homeLauncherAutoDisconnect_triggersAfterGracePeriodAndCancelsWhenAppOpened() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(isConnected = true, inferredBackend = InferredVpnBackend.TAILSCALE)
        )
        val mockStatus = MutableStateFlow(MockLocationStatus(isActive = true, activeProfileId = "ny", injectionCount = 1L))
        var mockStoppedCount = 0

        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, _ -> },
            stopMockLocation = {
                mockStoppedCount++
                mockStatus.value = MockLocationStatus(isActive = false)
            }
        )

        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { emptyList() },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(enabled = true, gracePeriodSeconds = 60) },
            hasActiveSessionOrVpn = { vpnState.value.isConnected || mockStatus.value.isActive },
            coordinator = coordinator,
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true }
        )

        // Return to Google TV Launcher -> starts 60s timer.
        assertEquals(
            InterceptionOutcome.HomeGraceTimerScheduled,
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.apps.tv.launcherx")
        )
        advanceTimeBy(30_000L)
        assertEquals(0, mockStoppedCount)

        // User opens Tellyport at 30s -> Home auto-disconnect timer MUST be cancelled!
        assertEquals(
            InterceptionOutcome.Ignored,
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "tv.tellyport")
        )
        advanceTimeBy(60_000L)
        assertEquals(0, mockStoppedCount)

        // Return to launcher, then open Tailscale -> timer is also cancelled!
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.apps.tv.launcherx")
        advanceTimeBy(30_000L)
        assertEquals(
            InterceptionOutcome.Ignored,
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, VpnController.TAILSCALE_PACKAGE)
        )
        advanceTimeBy(60_000L)
        assertEquals(0, mockStoppedCount)

        // Return to launcher; a transient SystemUI overlay (e.g. volume bar) does NOT cancel the timer -> fires at 60s!
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.apps.tv.launcherx")
        advanceTimeBy(20_000L)
        assertEquals(
            InterceptionOutcome.Ignored,
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.android.systemui")
        )
        advanceTimeBy(41_000L)
        assertEquals(1, mockStoppedCount)
        assertTrue(dispatcher.broadcasts.any { it.action == VpnController.ACTION_TAILSCALE_DISCONNECT })
    }

    @Test
    fun openingDistinctMappedAppDuringActiveInterception_supersedesStaleAppAndLaunchesNewApp() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val forceStopper = FakeForceStopper()
        val toasts = mutableListOf<String>()

        val nyProfile = RegionalProfile(
            id = "preset-ny",
            name = "New York",
            regionCode = "US",
            latitude = 40.7128,
            longitude = -74.0060,
            vpnBackend = VpnBackend.TAILSCALE,
            mappedPackages = listOf("com.cbs.ott")
        )
        val sydneyProfile = RegionalProfile(
            id = "preset-sydney",
            name = "Sydney",
            regionCode = "AU",
            latitude = -33.8688,
            longitude = 151.2093,
            vpnBackend = VpnBackend.SOCKS_WRAPPER,
            tunnelName = "unifi-au-syd",
            mappedPackages = listOf("au.com.stan.and")
        )

        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sid,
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
            stabilizationDelayMs = 100L
        )

        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { listOf(nyProfile, sydneyProfile) },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(enabled = false) },
            hasActiveSessionOrVpn = { vpnState.value.isConnected },
            coordinator = coordinator,
            forceStopper = forceStopper,
            performGlobalHomeAction = { true },
            showToast = { toasts.add(it) }
        )

        // App A (Paramount+ / New York) starts intercepting and is waiting for Tailscale.
        val jobA = async {
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.cbs.ott")
        }
        runCurrent()
        assertEquals(listOf("Connecting to 🇺🇸 New York..."), toasts)

        // User opens distinct mapped App B (Stan / Sydney) while App A is still waiting!
        val jobB = async {
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "au.com.stan.and")
        }
        runCurrent()

        // App A must have been cancelled and App B is now connecting Sydney WG Tunnel.
        assertTrue(jobA.isCancelled)
        assertEquals(listOf("Connecting to 🇺🇸 New York...", "Connecting to 🇦🇺 Sydney..."), toasts)
        assertEquals(listOf("com.cbs.ott", "au.com.stan.and"), forceStopper.stoppedPackages)

        // Sydney WG Tunnel connects -> ONLY App B (Stan) is launched, NEVER stale App A!
        vpnState.value = VpnConnectionState(
            isConnected = true,
            networkHandle = 888L,
            inferredBackend = InferredVpnBackend.UNKNOWN_EXTERNAL,
            ipv4Addresses = listOf("10.20.0.2")
        )
        advanceTimeBy(200L)

        val outcomeB = jobB.await()
        assertTrue(outcomeB is InterceptionOutcome.Intercepted)
        assertTrue((outcomeB as InterceptionOutcome.Intercepted).progress is ActivationProgress.Active)
        assertEquals(listOf("au.com.stan.and"), dispatcher.startedActivities.map { it.`package` })
    }

    @Test
    fun openingA_thenB_thenA_withinDebounceWindow_supersedesBAndLaunchesA() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val forceStopper = FakeForceStopper()
        var fakeClockMs = 20_000L

        val nyProfile = RegionalProfile(
            id = "preset-ny",
            name = "New York",
            regionCode = "US",
            latitude = 40.7128,
            longitude = -74.0060,
            vpnBackend = VpnBackend.TAILSCALE,
            mappedPackages = listOf("com.cbs.ott")
        )
        val sydneyProfile = RegionalProfile(
            id = "preset-sydney",
            name = "Sydney",
            regionCode = "AU",
            latitude = -33.8688,
            longitude = 151.2093,
            vpnBackend = VpnBackend.SOCKS_WRAPPER,
            tunnelName = "unifi-au-syd",
            mappedPackages = listOf("au.com.stan.and")
        )

        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sid,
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
            stabilizationDelayMs = 100L
        )

        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { listOf(nyProfile, sydneyProfile) },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(enabled = false) },
            hasActiveSessionOrVpn = { vpnState.value.isConnected },
            coordinator = coordinator,
            forceStopper = forceStopper,
            performGlobalHomeAction = { true },
            clockElapsedMs = { fakeClockMs },
            relaunchDebounceMs = 4_000L
        )

        // A starts, then B supersedes A at +500ms, then user switches back to A at +1000ms (still < 4s).
        val jobA1 = async { engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.cbs.ott") }
        runCurrent()

        fakeClockMs += 500L
        val jobB = async { engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "au.com.stan.and") }
        runCurrent()
        assertTrue(jobA1.isCancelled)

        fakeClockMs += 500L
        val jobA2 = async { engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.cbs.ott") }
        runCurrent()
        assertTrue(jobB.isCancelled)

        vpnState.value = VpnConnectionState(
            isConnected = true,
            networkHandle = 1234L,
            inferredBackend = InferredVpnBackend.TAILSCALE
        )
        advanceTimeBy(200L)

        val outcomeA2 = jobA2.await()
        assertTrue(outcomeA2 is InterceptionOutcome.Intercepted)
        assertEquals(listOf("com.cbs.ott"), dispatcher.startedActivities.map { it.`package` })
    }

    @Test
    fun homeEventDuringInterception_doesNotScheduleAutoDisconnectWhileConnecting() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var mockStopCount = 0

        val nyProfile = RegionalProfile(
            id = "preset-ny",
            name = "New York",
            regionCode = "US",
            latitude = 40.7128,
            longitude = -74.0060,
            vpnBackend = VpnBackend.TAILSCALE,
            mappedPackages = listOf("com.cbs.ott")
        )

        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sid,
                    activeProfileId = profile.id,
                    activeProfileName = profile.name,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = {
                mockStopCount++
                mockStatus.value = MockLocationStatus(isActive = false)
            },
            stabilizationDelayMs = 500L
        )

        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { listOf(nyProfile) },
            // Grace period (5s) is shorter than the 6s VPN connection time below.
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(enabled = true, gracePeriodSeconds = 5) },
            hasActiveSessionOrVpn = { vpnState.value.isConnected || mockStatus.value.isActive },
            coordinator = coordinator,
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true }
        )

        val job = async {
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.cbs.ott")
        }
        runCurrent()

        // Interception's own GLOBAL_ACTION_HOME produces a launcher window event during activation.
        val homeOutcome = engine.handleEvent(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            "com.google.android.apps.tv.launcherx"
        )
        assertEquals(InterceptionOutcome.Ignored, homeOutcome)

        // Advance 6 seconds (> 5s grace period), then VPN connects.
        advanceTimeBy(6_000L)
        vpnState.value = VpnConnectionState(
            isConnected = true,
            networkHandle = 555L,
            inferredBackend = InferredVpnBackend.TAILSCALE
        )
        advanceTimeBy(600L)

        val outcome = job.await()
        assertTrue(outcome is InterceptionOutcome.Intercepted)
        assertEquals(0, mockStopCount)
        assertTrue(mockStatus.value.isActive)
        assertEquals(listOf("com.cbs.ott"), dispatcher.startedActivities.map { it.`package` })
    }

    private fun autoDisconnectEngine(
        scope: kotlinx.coroutines.CoroutineScope,
        settingsProvider: suspend () -> AutoDisconnectSettings,
        onDeactivate: () -> Unit
    ): AppLaunchInterceptionEngine {
        val vpnState = MutableStateFlow(
            VpnConnectionState(isConnected = true, networkHandle = 1L, inferredBackend = InferredVpnBackend.TAILSCALE)
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(FakeDispatcher()),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = MutableStateFlow(MockLocationStatus()),
            startMockLocation = { _, _ -> },
            stopMockLocation = onDeactivate
        )
        return AppLaunchInterceptionEngine(
            scope = scope,
            profilesProvider = { emptyList() },
            autoDisconnectSettingsProvider = settingsProvider,
            hasActiveSessionOrVpn = { true },
            coordinator = coordinator,
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true }
        )
    }

    @Test
    fun leavingHomeWhileSettingsLoad_doesNotAutoDisconnect() = runTest {
        val settingsGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var deactivations = 0
        val engine = autoDisconnectEngine(
            scope = this,
            settingsProvider = {
                settingsGate.await()
                AutoDisconnectSettings(enabled = true, gracePeriodSeconds = 5, whenUnmappedAppOpens = false)
            },
            onDeactivate = { deactivations++ }
        )

        val home = async {
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.apps.tv.launcherx")
        }
        runCurrent()
        // Opening an app reads the settings too, so it waits behind the same gate.
        val app = async { engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.unmapped.app") }
        runCurrent()
        settingsGate.complete(Unit)
        home.await()
        app.await()

        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(0, deactivations)
    }

    @Test
    fun homeEventHandledAfterNewerAppEvent_doesNotAutoDisconnect() = runTest {
        var deactivations = 0
        val engine = autoDisconnectEngine(
            scope = this,
            settingsProvider = { AutoDisconnectSettings(enabled = true, gracePeriodSeconds = 5, whenUnmappedAppOpens = false) },
            onDeactivate = { deactivations++ }
        )
        val homeSequence = engine.nextEventSequence()
        val appSequence = engine.nextEventSequence()

        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.unmapped.app", appSequence)
        val homeOutcome = engine.handleEvent(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            "com.google.android.apps.tv.launcherx",
            homeSequence
        )

        assertEquals(InterceptionOutcome.Ignored, homeOutcome)
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(0, deactivations)
    }

    @Test
    fun stayingOnHome_autoDisconnectsAfterGracePeriod() = runTest {
        var deactivations = 0
        val engine = autoDisconnectEngine(
            scope = this,
            settingsProvider = { AutoDisconnectSettings(enabled = true, gracePeriodSeconds = 5) },
            onDeactivate = { deactivations++ }
        )

        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.apps.tv.launcherx")
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.apps.tv.launcherx")
        advanceTimeBy(6_000L)
        runCurrent()
        assertEquals(1, deactivations)
    }

    @Test
    fun clockJumpingBackward_doesNotSuppressInterception() = runTest {
        val dispatcher = FakeDispatcher()
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val forceStopper = FakeForceStopper()
        var clockMs = 1_000_000L
        val londonDirect = RegionalProfile(
            id = "uk-direct",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.NONE,
            mappedPackages = listOf("bbc.iplayer.android")
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = MutableStateFlow(VpnConnectionState()),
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
            stopMockLocation = { mockStatus.value = MockLocationStatus() }
        )
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { listOf(londonDirect) },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(enabled = false) },
            hasActiveSessionOrVpn = { false },
            coordinator = coordinator,
            forceStopper = forceStopper,
            performGlobalHomeAction = { true },
            clockElapsedMs = { clockMs }
        )

        assertTrue(engine.handleWindowStateChanged("bbc.iplayer.android") is InterceptionOutcome.Intercepted)

        // Mock location stops and the clock jumps back an hour; reopening must intercept again.
        mockStatus.value = MockLocationStatus()
        clockMs -= 3_600_000L
        engine.handleWindowStateChanged("com.unmapped.app")
        assertTrue(engine.handleWindowStateChanged("bbc.iplayer.android") is InterceptionOutcome.Intercepted)
        assertEquals(2, forceStopper.stoppedPackages.size)
    }

    @Test
    fun reopeningAppWithinDebounceWindow_afterRegionNoLongerSatisfied_interceptsAgain() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val forceStopper = FakeForceStopper()
        var clockMs = 10_000L
        var persistedSession: ActiveVpnSession? = null

        val londonProfile = RegionalProfile(
            id = "uk",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.TAILSCALE,
            mappedPackages = listOf("bbc.iplayer.android")
        )

        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sid,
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
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it },
            stabilizationDelayMs = 0L
        )

        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { listOf(londonProfile) },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(enabled = false) },
            hasActiveSessionOrVpn = { vpnState.value.isConnected },
            coordinator = coordinator,
            forceStopper = forceStopper,
            performGlobalHomeAction = { true },
            clockElapsedMs = { clockMs },
            relaunchDebounceMs = 4_000L
        )

        // First launch connects Tailscale and relaunches iPlayer.
        val firstLaunch = async { engine.handleWindowStateChanged("bbc.iplayer.android") }
        runCurrent()
        vpnState.value = VpnConnectionState(
            isConnected = true,
            networkHandle = 101L,
            inferredBackend = InferredVpnBackend.TAILSCALE
        )
        assertTrue(firstLaunch.await() is InterceptionOutcome.Intercepted)

        // VPN drops (or another region took over) 1.5s later — still inside the 4s debounce window.
        clockMs += 1_500L
        vpnState.value = VpnConnectionState(isConnected = false)
        persistedSession = null

        // Reopening iPlayer must intercept and reconnect instead of debouncing onto the wrong region.
        val secondLaunch = async { engine.handleWindowStateChanged("bbc.iplayer.android") }
        runCurrent()
        vpnState.value = VpnConnectionState(
            isConnected = true,
            networkHandle = 102L,
            inferredBackend = InferredVpnBackend.TAILSCALE
        )
        assertTrue(secondLaunch.await() is InterceptionOutcome.Intercepted)
        assertEquals(2, forceStopper.stoppedPackages.size)
    }

    @Test
    fun closingTheProfilesApp_turnsItOff_butNotWhenTellyportRestartsIt() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var mockStops = 0
        var fakeClockMs = 10_000L
        var persistedSession: ActiveVpnSession? = null
        var settings = AutoDisconnectSettings(whenAppCloses = true, gracePeriodSeconds = 5)
        val nyProfile = RegionalProfile(
            id = "preset-ny", name = "New York", regionCode = "US", latitude = 40.7128, longitude = -74.0060,
            vpnBackend = VpnBackend.TAILSCALE, mappedPackages = listOf("com.cbs.ott")
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true, sessionId = sid, activeProfileId = profile.id,
                    configuredLatitude = profile.latitude, configuredLongitude = profile.longitude,
                    configuredAltitude = profile.altitude, configuredAccuracyMeters = profile.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = {
                mockStops++
                mockStatus.value = MockLocationStatus()
            },
            pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L),
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it },
            stabilizationDelayMs = 500L
        )
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { listOf(nyProfile) },
            autoDisconnectSettingsProvider = { settings },
            hasActiveSessionOrVpn = { vpnState.value.isConnected || persistedSession != null },
            activeProfileIdProvider = { persistedSession?.profileId },
            coordinator = coordinator,
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true },
            clockElapsedMs = { fakeClockMs },
            relaunchDebounceMs = 4_000L
        )

        val switching = async { engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.cbs.ott") }
        runCurrent()
        // Tellyport force stops the app itself to relaunch it on the new region.
        assertFalse(engine.handlePackageForceStopped("com.cbs.ott"))
        vpnState.value = VpnConnectionState(isConnected = true, networkHandle = 101L, inferredBackend = InferredVpnBackend.TAILSCALE)
        advanceTimeBy(600L)
        assertTrue(switching.await() is InterceptionOutcome.Intercepted)
        assertFalse(engine.handlePackageForceStopped("com.cbs.ott"))
        assertEquals(0, mockStops)

        // Another app closing, or the setting being off, leaves the profile on.
        fakeClockMs += 10_000L
        assertFalse(engine.handlePackageForceStopped("com.other.app"))
        settings = settings.copy(whenAppCloses = false)
        assertFalse(engine.handlePackageForceStopped("com.cbs.ott"))
        assertEquals(0, mockStops)

        // The user force stops it: the profile turns off at once.
        settings = settings.copy(whenAppCloses = true)
        assertTrue(engine.handlePackageForceStopped("com.cbs.ott"))
        assertEquals(1, mockStops)
        assertNull(persistedSession)
        assertTrue(dispatcher.broadcasts.any { it.action == VpnController.ACTION_TAILSCALE_DISCONNECT })
    }

    @Test
    fun openingAnAppWithoutAProfile_turnsTheProfileOffAfterTheWait_whenThatIsOn() = runTest {
        var deactivations = 0
        var settings = AutoDisconnectSettings(enabled = true, gracePeriodSeconds = 5, whenUnmappedAppOpens = false)
        val engine = autoDisconnectEngine(
            scope = this,
            settingsProvider = { settings },
            onDeactivate = { deactivations++ }
        )

        // Only the Home setting: another app doesn't turn it off.
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.unmapped.app")
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(0, deactivations)

        // With "when you close the app", leaving for another app does, after the wait.
        settings = AutoDisconnectSettings(enabled = false, gracePeriodSeconds = 5, whenAppCloses = true, whenUnmappedAppOpens = false)
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.unmapped.app")
        advanceTimeBy(3_000L)
        // Moving on to yet another such app keeps the first deadline.
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.unmapped.other")
        advanceTimeBy(1_000L)
        // Opening Tellyport, Settings or a VPN app pauses it.
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "tv.tellyport")
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(0, deactivations)

        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.unmapped.app")
        advanceTimeBy(3_000L)
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.unmapped.other")
        advanceTimeBy(3_000L)
        runCurrent()
        assertEquals(1, deactivations)

        // Going Home counts as leaving the app too, even with the Home setting off.
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.apps.tv.launcherx")
        advanceTimeBy(6_000L)
        runCurrent()
        assertEquals(2, deactivations)
    }

    @Test
    fun openingAnotherAppDuringASwitch_startsTheLeaveTimerOnceTheSwitchFinishes() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var mockStops = 0
        var persistedSession: ActiveVpnSession? = null
        val nyProfile = RegionalProfile(
            id = "preset-ny", name = "New York", regionCode = "US", latitude = 40.7128, longitude = -74.0060,
            vpnBackend = VpnBackend.TAILSCALE, mappedPackages = listOf("com.cbs.ott")
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true, sessionId = sid, activeProfileId = profile.id,
                    configuredLatitude = profile.latitude, configuredLongitude = profile.longitude,
                    configuredAltitude = profile.altitude, configuredAccuracyMeters = profile.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = {
                mockStops++
                mockStatus.value = MockLocationStatus()
            },
            pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L),
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it },
            stabilizationDelayMs = 500L
        )
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { listOf(nyProfile) },
            autoDisconnectSettingsProvider = {
                AutoDisconnectSettings(whenAppCloses = true, gracePeriodSeconds = 5, whenUnmappedAppOpens = false)
            },
            hasActiveSessionOrVpn = { vpnState.value.isConnected || mockStatus.value.isActive },
            coordinator = coordinator,
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true }
        )

        val switching = async { engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.cbs.ott") }
        runCurrent()
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.apps.tv.launcherx")
        // The user opens an app without a profile before the switch finishes.
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.unmapped.app")
        vpnState.value = VpnConnectionState(isConnected = true, networkHandle = 77L, inferredBackend = InferredVpnBackend.TAILSCALE)
        advanceTimeBy(600L)
        assertTrue(switching.await() is InterceptionOutcome.Intercepted)
        assertTrue(dispatcher.startedActivities.isEmpty())
        assertEquals(0, mockStops)

        advanceTimeBy(6_000L)
        runCurrent()
        assertEquals(1, mockStops)
    }

    @Test
    fun closingTheAppOfAProfileSharingTheSession_turnsItOff() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(isConnected = true, networkHandle = 600L, inferredBackend = InferredVpnBackend.UNKNOWN_EXTERNAL)
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var persistedSession: ActiveVpnSession? = ActiveVpnSession(
            profileId = "syd-a", vpnBackend = VpnBackend.SOCKS_WRAPPER, tunnelName = "au-syd-wg-101",
            networkHandle = 600L, countryChecked = true, regionCode = "AU"
        )
        fun sydney(id: String, pkg: String) = RegionalProfile(
            id = id, name = id, regionCode = "AU", latitude = -33.87, longitude = 151.21,
            vpnBackend = VpnBackend.SOCKS_WRAPPER, tunnelName = "au-syd-wg-101",
            mappedPackages = listOf(pkg), setLocation = false
        )
        val profiles = listOf(sydney("syd-a", "au.com.stan.and"), sydney("syd-b", "au.com.foxtel"))
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, _ -> },
            stopMockLocation = { },
            pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L),
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it }
        )
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { profiles },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(whenAppCloses = true) },
            hasActiveSessionOrVpn = { vpnState.value.isConnected || persistedSession != null },
            activeProfileIdProvider = { persistedSession?.profileId },
            coordinator = coordinator,
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true }
        )

        // syd-b's app opened on syd-a's session, which still names syd-a as its owner.
        assertTrue(engine.handlePackageForceStopped("au.com.foxtel"))
        assertNull(persistedSession)
        assertTrue(dispatcher.broadcasts.any { it.action == VpnController.ACTION_SOCKS_WRAPPER_DISCONNECT })
    }

    @Test
    fun returningToTheProfilesAppAsTheWaitEnds_keepsTheProfileOn() = runTest {
        var deactivations = 0
        val lookupGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var gateLookups = false
        val nyProfile = RegionalProfile(
            id = "preset-ny", name = "New York", regionCode = "US", latitude = 40.7128, longitude = -74.0060,
            vpnBackend = VpnBackend.TAILSCALE, mappedPackages = listOf("com.cbs.ott")
        )
        val vpnState = MutableStateFlow(
            VpnConnectionState(isConnected = true, networkHandle = 1L, inferredBackend = InferredVpnBackend.TAILSCALE)
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(FakeDispatcher()),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = MutableStateFlow(MockLocationStatus()),
            startMockLocation = { _, _ -> },
            stopMockLocation = { deactivations++ },
            pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L)
        )
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = {
                if (gateLookups) lookupGate.await()
                listOf(nyProfile)
            },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(enabled = true, gracePeriodSeconds = 5) },
            hasActiveSessionOrVpn = { true },
            coordinator = coordinator,
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true }
        )

        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.apps.tv.launcherx")
        advanceTimeBy(4_900L)
        // The user reopens the profile's app; reading the profiles outlasts the wait.
        gateLookups = true
        val reopening = async { engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.cbs.ott") }
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(0, deactivations)
        lookupGate.complete(Unit)
        reopening.cancel()
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(0, deactivations)
    }

    private fun homeOnlyEngine(
        scope: kotlinx.coroutines.CoroutineScope,
        profilesProvider: suspend () -> List<RegionalProfile>,
        mockStatus: MockLocationStatus = MockLocationStatus(),
        onDeactivate: () -> Unit
    ): AppLaunchInterceptionEngine {
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(FakeDispatcher()),
            vpnStateFlow = MutableStateFlow(
                VpnConnectionState(isConnected = true, networkHandle = 1L, inferredBackend = InferredVpnBackend.TAILSCALE)
            ),
            mockLocationStatusFlow = MutableStateFlow(mockStatus),
            startMockLocation = { _, _ -> },
            stopMockLocation = onDeactivate,
            pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L)
        )
        return AppLaunchInterceptionEngine(
            scope = scope,
            profilesProvider = profilesProvider,
            autoDisconnectSettingsProvider = {
                AutoDisconnectSettings(enabled = true, gracePeriodSeconds = 5, whenUnmappedAppOpens = false)
            },
            hasActiveSessionOrVpn = { true },
            coordinator = coordinator,
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true }
        )
    }

    private val homeOnlyProfiles = listOf(
        RegionalProfile(
            id = "preset-ny", name = "New York", regionCode = "US", latitude = 40.7128, longitude = -74.0060,
            vpnBackend = VpnBackend.TAILSCALE, mappedPackages = listOf("com.cbs.ott")
        )
    )

    @Test
    fun withOnlyTheHomeSetting_openingAnAppWithoutAProfile_keepsTheWaitGoing() = runTest {
        var deactivations = 0
        val engine = homeOnlyEngine(this, { homeOnlyProfiles }) { deactivations++ }

        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.apps.tv.launcherx")
        advanceTimeBy(2_000L)
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.unmapped.app")
        advanceTimeBy(4_000L)
        runCurrent()
        assertEquals(1, deactivations)
    }

    @Test
    fun aSlowLookupForAnOlderApp_doesNotCancelTheWaitAfterANewerHome() = runTest {
        var deactivations = 0
        val lookupGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var lookups = 0
        val engine = homeOnlyEngine(this, {
            if (lookups++ == 0) lookupGate.await()
            homeOnlyProfiles
        }) { deactivations++ }

        val older = async { engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.unmapped.app") }
        runCurrent()
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.apps.tv.launcherx")
        lookupGate.complete(Unit)
        older.await()
        advanceTimeBy(6_000L)
        runCurrent()
        assertEquals(1, deactivations)
    }

    @Test
    fun aSlowLookupForAnOlderProfileApp_doesNotCancelTheWaitAfterANewerHome() = runTest {
        var deactivations = 0
        val lookupGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var lookups = 0
        val ny = homeOnlyProfiles.single()
        // New York is already on, so the older event finds it satisfied and starts no switch.
        val onInNewYork = MockLocationStatus(
            isActive = true, sessionId = 1L, activeProfileId = ny.id, activeProfileName = ny.name,
            configuredLatitude = ny.latitude, configuredLongitude = ny.longitude,
            configuredAltitude = ny.altitude, configuredAccuracyMeters = ny.accuracyMeters, injectionCount = 1L
        )
        val engine = homeOnlyEngine(this, {
            if (lookups++ == 0) lookupGate.await()
            homeOnlyProfiles
        }, onInNewYork) { deactivations++ }

        val older = async { engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.cbs.ott") }
        runCurrent()
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.apps.tv.launcherx")
        lookupGate.complete(Unit)
        assertEquals(InterceptionOutcome.AlreadySatisfied, older.await())
        advanceTimeBy(6_000L)
        runCurrent()
        assertEquals(1, deactivations)
    }

    @Test
    fun aCloseReadWhileAnotherProfileStarts_doesNotTurnTheNewOneOff() = runTest {
        var deactivations = 0
        val lookupGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var lookups = 0
        val profiles = listOf(
            RegionalProfile(
                id = "a", name = "A", regionCode = "US", latitude = 40.7, longitude = -74.0,
                vpnBackend = VpnBackend.TAILSCALE, mappedPackages = listOf("pkg.a")
            ),
            RegionalProfile(
                id = "b", name = "B", regionCode = "GB", latitude = 51.5, longitude = -0.12,
                vpnBackend = VpnBackend.SOCKS_WRAPPER, tunnelName = "gb-lon-wg-001", mappedPackages = listOf("pkg.b")
            )
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(FakeDispatcher()),
            vpnStateFlow = MutableStateFlow(VpnConnectionState(isConnected = false)),
            mockLocationStatusFlow = MutableStateFlow(MockLocationStatus()),
            startMockLocation = { _, _ -> },
            stopMockLocation = { deactivations++ },
            pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L),
        )
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = {
                if (lookups++ == 0) lookupGate.await()
                profiles
            },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(whenAppCloses = true) },
            hasActiveSessionOrVpn = { true },
            activeProfileIdProvider = { "a" },
            coordinator = coordinator,
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true }
        )

        val closing = async { engine.handlePackageForceStopped("pkg.a") }
        runCurrent()
        // The user opens B's app while the close is still being read.
        val switching = async { engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "pkg.b") }
        runCurrent()
        lookupGate.complete(Unit)
        assertFalse(closing.await())
        assertEquals(0, deactivations)
        switching.cancel()
    }

    @Test
    fun aWaitThatRanOutDuringALookup_leavesNoSecondTimerBehind() = runTest {
        var deactivations = 0
        val lookupGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var lookups = 0
        val ny = homeOnlyProfiles.single()
        val onInNewYork = MockLocationStatus(
            isActive = true, sessionId = 1L, activeProfileId = ny.id, activeProfileName = ny.name,
            configuredLatitude = ny.latitude, configuredLongitude = ny.longitude,
            configuredAltitude = ny.altitude, configuredAccuracyMeters = ny.accuracyMeters, injectionCount = 1L
        )
        val engine = homeOnlyEngine(this, {
            if (lookups++ == 0) lookupGate.await()
            homeOnlyProfiles
        }, onInNewYork) { deactivations++ }

        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.apps.tv.launcherx")
        advanceTimeBy(4_900L)
        val older = async { engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.unmapped.app") }
        advanceTimeBy(1_000L)
        runCurrent()
        // The wait ran out during the lookup; the user goes Home again before it finishes.
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.apps.tv.launcherx")
        lookupGate.complete(Unit)
        older.await()
        runCurrent()
        assertEquals(1, deactivations)
        // Back in the profile's app: nothing may turn it off later.
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.cbs.ott")
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(1, deactivations)
    }

    @Test
    fun customProfileIcon_isShownInSwitchingAndTurnedOffBanners() = runTest {
        val customHome = RegionalProfile(
            id = "uk-home",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.NONE,
            mappedPackages = listOf("bbc.iplayer.android"),
            icon = "🏠"
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(FakeDispatcher()),
            vpnStateFlow = MutableStateFlow(VpnConnectionState()),
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { p, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sid,
                    activeProfileId = p.id,
                    activeProfileName = p.name,
                    configuredLatitude = p.latitude,
                    configuredLongitude = p.longitude,
                    configuredAltitude = p.altitude,
                    configuredAccuracyMeters = p.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = { mockStatus.value = MockLocationStatus() },
            persistedSessionProvider = { null },
            persistActiveSession = {}
        )
        val banners = mutableListOf<String>()
        val engine = AppLaunchInterceptionEngine(
            profilesProvider = { listOf(customHome) },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(whenAppCloses = true) },
            hasActiveSessionOrVpn = { mockStatus.value.isActive },
            coordinator = coordinator,
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true },
            showBanner = { msg, _ -> banners.add(msg) },
            clockElapsedMs = { 10_000L },
            relaunchDebounceMs = 0L,
            scope = this
        )

        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "bbc.iplayer.android")
        assertTrue(engine.handlePackageForceStopped("bbc.iplayer.android"))
        assertEquals(
            listOf("Connecting to 🏠 London...", "Turned off 🏠 London"),
            banners
        )
    }

    @Test
    fun openingUnmappedApp_stopsVpnAndShowsBanner_whenEnabled() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = true, networkHandle = 10L))
        val mockStatus = MutableStateFlow(
            MockLocationStatus(
                isActive = true,
                sessionId = 1L,
                activeProfileId = "preset-ny",
                activeProfileName = "New York",
                configuredLatitude = 40.7128,
                configuredLongitude = -74.0060,
                injectionCount = 1L
            )
        )
        var deactivations = 0
        val banners = mutableListOf<Pair<String, Boolean>>()
        val nyProfile = RegionalProfile(
            id = "preset-ny",
            name = "New York",
            regionCode = "US",
            latitude = 40.7128,
            longitude = -74.0060,
            vpnBackend = VpnBackend.MULLVAD,
            mullvadLocation = "us-nyc",
            mappedPackages = listOf("com.cbs.ott")
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, _ -> },
            stopMockLocation = {
                deactivations++
                mockStatus.value = MockLocationStatus()
                vpnState.value = VpnConnectionState(isConnected = false)
            },
            pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L)
        )
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { listOf(nyProfile) },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(whenUnmappedAppOpens = true) },
            hasActiveSessionOrVpn = { vpnState.value.isConnected || mockStatus.value.isActive },
            activeProfileIdProvider = { "preset-ny".takeIf { mockStatus.value.isActive } },
            coordinator = coordinator,
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true },
            showBanner = { msg, isWarning -> banners += msg to isWarning }
        )

        val outcome = engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.youtube.tv")
        assertEquals(InterceptionOutcome.DisconnectedForUnmappedApp("com.google.android.youtube.tv"), outcome)
        assertEquals(1, deactivations)
        assertEquals(listOf("Turned off ${nyProfile.displayLabel()}" to false), banners)

        // Opening another unmapped app when nothing is active shows no banner and does not deactivate again.
        val second = engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.netflix.ninja")
        assertEquals(InterceptionOutcome.Ignored, second)
        assertEquals(1, deactivations)
        assertEquals(1, banners.size)
    }

    @Test
    fun openingUnmappedApp_leavesVpnOn_whenSettingDisabled() = runTest {
        var deactivations = 0
        val banners = mutableListOf<String>()
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { homeOnlyProfiles },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(whenUnmappedAppOpens = false) },
            hasActiveSessionOrVpn = { true },
            coordinator = ProfileActivationCoordinator(
                vpnController = VpnController(FakeDispatcher()),
                vpnStateFlow = MutableStateFlow(VpnConnectionState(isConnected = true)),
                mockLocationStatusFlow = MutableStateFlow(MockLocationStatus(isActive = true)),
                startMockLocation = { _, _ -> },
                stopMockLocation = { deactivations++ },
                pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L)
            ),
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true },
            showBanner = { msg, _ -> banners += msg }
        )

        val outcome = engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.youtube.tv")
        assertEquals(InterceptionOutcome.Ignored, outcome)
        assertEquals(0, deactivations)
        assertTrue(banners.isEmpty())
    }

    @Test
    fun openingSystemOrUtilityApps_doesNotStopVpn() = runTest {
        var deactivations = 0
        val banners = mutableListOf<String>()
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { homeOnlyProfiles },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(whenUnmappedAppOpens = true) },
            hasActiveSessionOrVpn = { true },
            coordinator = ProfileActivationCoordinator(
                vpnController = VpnController(FakeDispatcher()),
                vpnStateFlow = MutableStateFlow(VpnConnectionState(isConnected = true)),
                mockLocationStatusFlow = MutableStateFlow(MockLocationStatus(isActive = true)),
                startMockLocation = { _, _ -> },
                stopMockLocation = { deactivations++ },
                pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L)
            ),
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true },
            showBanner = { msg, _ -> banners += msg }
        )

        val exemptPackages = listOf(
            "com.android.settings",
            "com.android.tv.settings",
            "com.google.android.tv.settings",
            "com.android.systemui",
            "com.android.vpndialogs",
            "com.google.android.katniss",
            "com.google.android.backdrop",
            "com.google.android.gms",
            "tv.tellyport",
            "tv.tellypad",
            "com.tailscale.ipn",
            "net.mullvad.mullvadvpn",
            "com.nordvpn.android"
        )
        for (pkg in exemptPackages) {
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, pkg)
        }

        assertEquals(0, deactivations)
        assertTrue("Expected no banners for exempt system apps, got: $banners", banners.isEmpty())
    }

    @Test
    fun overtakenUnmappedAppDuringSuspendingCheck_doesNotDeactivateVpn() = runTest {
        var deactivations = 0
        val banners = mutableListOf<String>()
        val vpnCheckGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { homeOnlyProfiles },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(whenUnmappedAppOpens = true) },
            hasActiveSessionOrVpn = {
                vpnCheckGate.await()
                true
            },
            activeProfileIdProvider = { homeOnlyProfiles.single().id },
            coordinator = ProfileActivationCoordinator(
                vpnController = VpnController(FakeDispatcher()),
                vpnStateFlow = MutableStateFlow(VpnConnectionState(isConnected = true)),
                mockLocationStatusFlow = MutableStateFlow(MockLocationStatus(isActive = true)),
                startMockLocation = { _, _ -> },
                stopMockLocation = { deactivations++ },
                pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L)
            ),
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true },
            showBanner = { msg, _ -> banners += msg }
        )

        val unmapped = async {
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.youtube.tv")
        }
        runCurrent()
        // A newer foreground event (e.g. returning to a mapped app or Settings) arrives before hasActiveSessionOrVpn returns.
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.android.tv.settings")
        vpnCheckGate.complete(Unit)

        assertEquals(InterceptionOutcome.Ignored, unmapped.await())
        assertEquals(0, deactivations)
        assertTrue(banners.isEmpty())
    }

    @Test
    fun unmappedAppArrivingDuringAlreadySatisfiedCheck_stillDisconnectsVpn() = runTest {
        var deactivations = 0
        val banners = mutableListOf<String>()
        val sessionGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var sessionReads = 0
        val nyProfile = homeOnlyProfiles.single()
        val vpnState = MutableStateFlow(
            VpnConnectionState(isConnected = true, networkHandle = 10L, inferredBackend = InferredVpnBackend.TAILSCALE)
        )
        val mockStatus = MutableStateFlow(
            MockLocationStatus(
                isActive = true,
                sessionId = 1L,
                activeProfileId = nyProfile.id,
                activeProfileName = nyProfile.name,
                configuredLatitude = nyProfile.latitude,
                configuredLongitude = nyProfile.longitude,
                configuredAltitude = nyProfile.altitude,
                configuredAccuracyMeters = nyProfile.accuracyMeters,
                injectionCount = 1L
            )
        )
        val session = ActiveVpnSession(
            profileId = nyProfile.id,
            vpnBackend = VpnBackend.TAILSCALE,
            networkHandle = 10L,
            countryChecked = true,
            regionCode = nyProfile.regionCode
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(FakeDispatcher()),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, _ -> },
            stopMockLocation = {
                deactivations++
                mockStatus.value = MockLocationStatus()
                vpnState.value = VpnConnectionState(isConnected = false)
            },
            persistedSessionProvider = {
                // Suspend inside isProfileCurrentlySatisfied() after flightLock has been acquired.
                if (++sessionReads == 2) sessionGate.await()
                session
            },
            pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L)
        )
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { listOf(nyProfile) },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(whenUnmappedAppOpens = true) },
            hasActiveSessionOrVpn = { vpnState.value.isConnected || mockStatus.value.isActive },
            activeProfileIdProvider = { nyProfile.id.takeIf { mockStatus.value.isActive } },
            coordinator = coordinator,
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true },
            showBanner = { msg, _ -> banners += msg }
        )

        val mapped = async {
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.cbs.ott")
        }
        runCurrent()
        // While the mapped app handler is inside isProfileCurrentlySatisfied(), the user opens an unmapped app.
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.youtube.tv")
        sessionGate.complete(Unit)
        assertEquals(InterceptionOutcome.AlreadySatisfied, mapped.await())

        assertEquals(1, deactivations)
        assertTrue(banners.contains("Turned off ${nyProfile.displayLabel()}"))
    }

    @Test
    fun unmappedEventDuringRelaunch_doesNotDisconnectLaunchedMappedApp() = runTest {
        var deactivations = 0
        val banners = mutableListOf<String>()
        val nyProfile = homeOnlyProfiles.single()
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var engineRef: AppLaunchInterceptionEngine? = null
        val dispatcher = object : IntentDispatcher {
            val startedActivities = mutableListOf<Intent>()
            override fun sendBroadcast(intent: Intent) = Unit
            override fun startActivity(intent: Intent): Boolean {
                startedActivities += intent
                // Simulate a stray unmapped window event arriving right after onBeforeLaunch commits to relaunch.
                if (intent.`package` == "com.cbs.ott") {
                    kotlinx.coroutines.runBlocking {
                        engineRef?.handleEvent(
                            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                            "com.google.android.youtube.tv"
                        )
                    }
                }
                return true
            }
            override fun resolveLaunchIntent(packageName: String) =
                Intent(Intent.ACTION_MAIN).apply { `package` = packageName }
        }
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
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
            stopMockLocation = {
                deactivations++
                mockStatus.value = MockLocationStatus()
                vpnState.value = VpnConnectionState(isConnected = false)
            },
            pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L),
            stabilizationDelayMs = 0L
        )
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { listOf(nyProfile) },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(whenUnmappedAppOpens = true) },
            hasActiveSessionOrVpn = { vpnState.value.isConnected || mockStatus.value.isActive },
            activeProfileIdProvider = { nyProfile.id.takeIf { mockStatus.value.isActive } },
            coordinator = coordinator,
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true },
            showBanner = { msg, _ -> banners += msg }
        )
        engineRef = engine

        val switching = async {
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.cbs.ott")
        }
        runCurrent()
        vpnState.value = VpnConnectionState(isConnected = true, networkHandle = 77L, inferredBackend = InferredVpnBackend.TAILSCALE)
        advanceTimeBy(1_000L)
        val outcome = switching.await()
        assertTrue(outcome is InterceptionOutcome.Intercepted)
        assertTrue(dispatcher.startedActivities.any { it.`package` == "com.cbs.ott" })
        assertEquals(0, deactivations)
        assertFalse(banners.any { it.startsWith("Turned off") })
    }

    @Test
    fun openingUnmappedApp_doesNotStopStandaloneVpnWithoutActiveProfile() = runTest {
        var deactivations = 0
        val banners = mutableListOf<String>()
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { homeOnlyProfiles },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(whenUnmappedAppOpens = true) },
            hasActiveSessionOrVpn = { true },
            activeProfileIdProvider = { null },
            coordinator = ProfileActivationCoordinator(
                vpnController = VpnController(FakeDispatcher()),
                vpnStateFlow = MutableStateFlow(VpnConnectionState(isConnected = true)),
                mockLocationStatusFlow = MutableStateFlow(MockLocationStatus()),
                startMockLocation = { _, _ -> },
                stopMockLocation = { deactivations++ },
                pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L)
            ),
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true },
            showBanner = { msg, _ -> banners += msg }
        )

        assertEquals(
            InterceptionOutcome.Ignored,
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.youtube.tv")
        )
        assertEquals(
            InterceptionOutcome.Ignored,
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.netflix.ninja")
        )
        assertEquals(0, deactivations)
        assertTrue(banners.isEmpty())
    }

    @Test
    fun openingDynamicKeyboardOrScreensaver_doesNotStopVpn() = runTest {
        var deactivations = 0
        val banners = mutableListOf<String>()
        val nyProfile = homeOnlyProfiles.single()
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { listOf(nyProfile) },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(whenUnmappedAppOpens = true) },
            hasActiveSessionOrVpn = { true },
            activeProfileIdProvider = { nyProfile.id },
            coordinator = ProfileActivationCoordinator(
                vpnController = VpnController(FakeDispatcher()),
                vpnStateFlow = MutableStateFlow(VpnConnectionState(isConnected = true)),
                mockLocationStatusFlow = MutableStateFlow(MockLocationStatus(isActive = true)),
                startMockLocation = { _, _ -> },
                stopMockLocation = { deactivations++ },
                pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L)
            ),
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true },
            showBanner = { msg, _ -> banners += msg },
            transientOverlayPackagesProvider = {
                setOf("com.samsung.android.honeyboard", "com.touchtype.swiftkey", "com.neilturner.aerialviews")
            }
        )

        for (pkg in listOf("com.samsung.android.honeyboard", "com.touchtype.swiftkey", "com.neilturner.aerialviews")) {
            assertEquals(InterceptionOutcome.Ignored, engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, pkg))
        }
        assertEquals(0, deactivations)
        assertTrue(banners.isEmpty())
    }

    @Test
    fun openingBrowserOrPlayStore_staysOnFromActiveProfileApp_butTurnsOffFromHome() = runTest {
        var deactivations = 0
        val banners = mutableListOf<String>()
        val nyProfile = homeOnlyProfiles.single()
        val vpnState = MutableStateFlow(
            VpnConnectionState(isConnected = true, networkHandle = 10L, inferredBackend = InferredVpnBackend.TAILSCALE)
        )
        val mockStatus = MutableStateFlow(
            MockLocationStatus(
                isActive = true,
                sessionId = 1L,
                activeProfileId = nyProfile.id,
                activeProfileName = nyProfile.name,
                configuredLatitude = nyProfile.latitude,
                configuredLongitude = nyProfile.longitude,
                configuredAltitude = nyProfile.altitude,
                configuredAccuracyMeters = nyProfile.accuracyMeters,
                injectionCount = 1L
            )
        )
        val session = ActiveVpnSession(
            profileId = nyProfile.id,
            vpnBackend = VpnBackend.TAILSCALE,
            networkHandle = 10L,
            countryChecked = true,
            regionCode = nyProfile.regionCode
        )
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { listOf(nyProfile) },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(whenUnmappedAppOpens = true) },
            hasActiveSessionOrVpn = { vpnState.value.isConnected || mockStatus.value.isActive },
            activeProfileIdProvider = { nyProfile.id.takeIf { mockStatus.value.isActive } },
            coordinator = ProfileActivationCoordinator(
                vpnController = VpnController(FakeDispatcher()),
                vpnStateFlow = vpnState,
                mockLocationStatusFlow = mockStatus,
                startMockLocation = { _, _ -> },
                stopMockLocation = {
                    deactivations++
                    mockStatus.value = MockLocationStatus()
                    vpnState.value = VpnConnectionState(isConnected = false)
                },
                persistedSessionProvider = { session },
                pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L)
            ),
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true },
            showBanner = { msg, _ -> banners += msg }
        )

        // Enter the active profile's mapped app, then open Chrome and Google Play directly from it.
        assertEquals(
            InterceptionOutcome.AlreadySatisfied,
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.cbs.ott")
        )
        banners.clear()
        assertEquals(
            InterceptionOutcome.Ignored,
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.android.chrome")
        )
        assertEquals(
            InterceptionOutcome.Ignored,
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.android.vending")
        )
        assertEquals(0, deactivations)
        assertTrue(banners.isEmpty())

        // Now go Home first, then open Chrome: it should turn off the active profile with a banner.
        engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.google.android.apps.tv.launcherx")
        val fromHome = engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.android.chrome")
        assertEquals(InterceptionOutcome.DisconnectedForUnmappedApp("com.android.chrome"), fromHome)
        assertEquals(1, deactivations)
        assertEquals(listOf("Turned off ${nyProfile.displayLabel()}"), banners)
    }

    @Test
    fun stayingInBrowserOpenedFromProfileApp_turnsOffAfterWait_whenAppClosesIsOn() = runTest {
        var deactivations = 0
        val nyProfile = homeOnlyProfiles.single()
        val vpnState = MutableStateFlow(
            VpnConnectionState(isConnected = true, networkHandle = 10L, inferredBackend = InferredVpnBackend.TAILSCALE)
        )
        val mockStatus = MutableStateFlow(
            MockLocationStatus(
                isActive = true,
                sessionId = 1L,
                activeProfileId = nyProfile.id,
                activeProfileName = nyProfile.name,
                configuredLatitude = nyProfile.latitude,
                configuredLongitude = nyProfile.longitude,
                configuredAltitude = nyProfile.altitude,
                configuredAccuracyMeters = nyProfile.accuracyMeters,
                injectionCount = 1L
            )
        )
        val session = ActiveVpnSession(
            profileId = nyProfile.id,
            vpnBackend = VpnBackend.TAILSCALE,
            networkHandle = 10L,
            countryChecked = true,
            regionCode = nyProfile.regionCode
        )
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { listOf(nyProfile) },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings(whenAppCloses = true, gracePeriodSeconds = 5) },
            hasActiveSessionOrVpn = { vpnState.value.isConnected || mockStatus.value.isActive },
            activeProfileIdProvider = { nyProfile.id.takeIf { mockStatus.value.isActive } },
            coordinator = ProfileActivationCoordinator(
                vpnController = VpnController(FakeDispatcher()),
                vpnStateFlow = vpnState,
                mockLocationStatusFlow = mockStatus,
                startMockLocation = { _, _ -> },
                stopMockLocation = {
                    deactivations++
                    mockStatus.value = MockLocationStatus()
                    vpnState.value = VpnConnectionState(isConnected = false)
                },
                persistedSessionProvider = { session },
                pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L)
            ),
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true },
            showBanner = { _, _ -> }
        )

        fun open(packageName: String) =
            async { engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, packageName) }.also { runCurrent() }

        // Back in the profile's app within the wait: a sign-in page doesn't turn it off.
        open("com.cbs.ott")
        open("com.android.chrome")
        advanceTimeBy(4_000)
        runCurrent()
        open("com.cbs.ott")
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(0, deactivations)

        // Staying away does, and moving on to Google Play doesn't restart the wait.
        open("com.android.chrome")
        advanceTimeBy(3_000)
        runCurrent()
        open("com.android.vending")
        advanceTimeBy(1_900)
        runCurrent()
        assertEquals(0, deactivations)
        advanceTimeBy(200)
        runCurrent()
        assertEquals(1, deactivations)
    }

    @Test
    fun interception_streamsLiveActivationStepsToProgressBannerAndDismissesOnSuccess() = runTest {
        val nyProfile = homeOnlyProfiles.single()
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val progressBanners = mutableListOf<String>()
        val finalBanners = mutableListOf<Pair<String, Boolean>>()
        var dismissCount = 0

        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(FakeDispatcher()),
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
            vpnWaitTimeoutMs = 10_000L,
            coldStartVpnWaitTimeoutMs = 10_000L,
            pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L)
        )
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { listOf(nyProfile) },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings() },
            hasActiveSessionOrVpn = { vpnState.value.isConnected },
            coordinator = coordinator,
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true },
            showBanner = { msg, isWarning -> finalBanners += msg to isWarning },
            showProgressBanner = { msg -> progressBanners += msg },
            dismissProgressBanner = { dismissCount++ }
        )

        val job = async {
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.cbs.ott")
        }
        // Advance past the 3.5 s old info banner timeout while VPN is still connecting.
        advanceTimeBy(5_000L)
        runCurrent()

        assertTrue(
            "Expected initial connecting banner, got: $progressBanners",
            progressBanners.firstOrNull() == "Connecting to ${nyProfile.displayLabel()}..."
        )
        assertTrue(
            "Expected live countdown step updates, got: $progressBanners",
            progressBanners.any { it.contains("s left") }
        )
        assertEquals(0, dismissCount)

        // VPN connects -> activation finishes and progress banner is dismissed.
        vpnState.value = VpnConnectionState(
            isConnected = true,
            networkHandle = 42L,
            inferredBackend = InferredVpnBackend.TAILSCALE
        )
        val outcome = job.await()
        assertTrue(outcome is InterceptionOutcome.Intercepted)
        assertTrue((outcome as InterceptionOutcome.Intercepted).progress is ActivationProgress.Active)
        assertEquals(1, dismissCount)
        assertTrue(finalBanners.isEmpty())
    }

    @Test
    fun interception_replacesProgressBannerWithTimedWarningOnTimeout() = runTest {
        val nyProfile = homeOnlyProfiles.single()
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val progressBanners = mutableListOf<String>()
        val finalBanners = mutableListOf<Pair<String, Boolean>>()
        var dismissCount = 0

        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(FakeDispatcher()),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, _ -> },
            stopMockLocation = {},
            vpnWaitTimeoutMs = 4_000L,
            coldStartVpnWaitTimeoutMs = 4_000L,
            pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L)
        )
        val engine = AppLaunchInterceptionEngine(
            scope = this,
            profilesProvider = { listOf(nyProfile) },
            autoDisconnectSettingsProvider = { AutoDisconnectSettings() },
            hasActiveSessionOrVpn = { vpnState.value.isConnected },
            coordinator = coordinator,
            forceStopper = FakeForceStopper(),
            performGlobalHomeAction = { true },
            showBanner = { msg, isWarning -> finalBanners += msg to isWarning },
            showProgressBanner = { msg -> progressBanners += msg },
            dismissProgressBanner = { dismissCount++ }
        )

        val job = async {
            engine.handleEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.cbs.ott")
        }
        advanceTimeBy(5_000L)
        val outcome = job.await()

        assertTrue(outcome is InterceptionOutcome.Intercepted)
        assertTrue((outcome as InterceptionOutcome.Intercepted).progress is ActivationProgress.Warning)
        assertTrue(progressBanners.any { it.contains("s left") })
        assertEquals(1, finalBanners.size)
        assertTrue(finalBanners.single().second)
        // Progress banner was replaced by the timed warning, not dismissed.
        assertEquals(0, dismissCount)
    }
}

