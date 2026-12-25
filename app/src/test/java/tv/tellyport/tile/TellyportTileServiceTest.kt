package tv.tellyport.tile

import android.Manifest
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import tv.tellyport.MainActivity
import tv.tellyport.R
import tv.tellyport.TellyportApplication
import tv.tellyport.data.ActiveVpnSession
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.location.MockLocationState
import tv.tellyport.location.MockLocationStatus
import tv.tellyport.ui.SettingsPage
import tv.tellyport.ui.TellyportDestination
import tv.tellyport.ui.TellyportViewModel
import tv.tellyport.vpn.ActivationProgress
import tv.tellyport.vpn.InferredVpnBackend
import tv.tellyport.vpn.VpnConnectionState

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TellyportTileServiceTest {

    private val sampleProfiles = listOf(
        RegionalProfile(
            id = "london",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.MULLVAD
        ),
        RegionalProfile(
            id = "ny",
            name = "New York",
            regionCode = "US",
            latitude = 40.7128,
            longitude = -74.0060,
            vpnBackend = VpnBackend.MULLVAD
        )
    )

    @After
    fun tearDown() {
        MockLocationState.markInactive()
    }

    @Test
    fun resolveTilePresentation_isInactiveWhenNothingIsActive() {
        val presentation = resolveTilePresentation(
            appName = "Tellyport",
            profiles = sampleProfiles,
            activeSession = null,
            mockLocationStatus = MockLocationStatus(),
            vpnState = VpnConnectionState(),
            activationProgress = ActivationProgress.Idle,
            activatingLabel = "Activating…",
            activeLabel = "Active",
            connectedLabel = "Connected",
            locationSetLabel = "Location set",
            offLabel = "Off",
            supportsSubtitle = true
        )

        assertEquals(Tile.STATE_INACTIVE, presentation.state)
        assertEquals("Tellyport", presentation.label)
        assertEquals("Off", presentation.subtitle)
        assertEquals("Tellyport, Off", presentation.contentDescription)
    }

    @Test
    fun resolveTilePresentation_showsActiveProfileFlagInSubtitleOnApi29Plus() {
        val presentation = resolveTilePresentation(
            appName = "Tellyport",
            profiles = sampleProfiles,
            activeSession = ActiveVpnSession(
                profileId = "london",
                vpnBackend = VpnBackend.MULLVAD,
                networkHandle = 100L
            ),
            mockLocationStatus = MockLocationStatus(),
            vpnState = VpnConnectionState(isConnected = true, networkHandle = 100L),
            activationProgress = ActivationProgress.Idle,
            activatingLabel = "Activating…",
            activeLabel = "Active",
            connectedLabel = "Connected",
            locationSetLabel = "Location set",
            offLabel = "Off",
            supportsSubtitle = true
        )

        assertEquals(Tile.STATE_ACTIVE, presentation.state)
        assertEquals("Tellyport", presentation.label)
        assertEquals("🇬🇧 London", presentation.subtitle)
        assertEquals("Tellyport, London", presentation.contentDescription)
    }

    @Test
    fun resolveTilePresentation_usesCustomProfileEmojiWhenSet() {
        val customProfile = sampleProfiles.first().copy(id = "home", name = "Home", icon = "🫖")
        val presentation = resolveTilePresentation(
            appName = "Tellyport",
            profiles = listOf(customProfile),
            activeSession = ActiveVpnSession(
                profileId = "home",
                vpnBackend = VpnBackend.MULLVAD,
                networkHandle = 100L
            ),
            mockLocationStatus = MockLocationStatus(),
            vpnState = VpnConnectionState(isConnected = true, networkHandle = 100L),
            activationProgress = ActivationProgress.Idle,
            activatingLabel = "Activating…",
            activeLabel = "Active",
            connectedLabel = "Connected",
            locationSetLabel = "Location set",
            offLabel = "Off",
            supportsSubtitle = true
        )

        assertEquals(Tile.STATE_ACTIVE, presentation.state)
        assertEquals("Tellyport", presentation.label)
        assertEquals("🫖 Home", presentation.subtitle)
        assertEquals("Tellyport, Home", presentation.contentDescription)
    }

    @Test
    fun resolveTilePresentation_putsActiveProfileWithIconInLabelWhenSubtitleUnsupported() {
        val presentation = resolveTilePresentation(
            appName = "Tellyport",
            profiles = sampleProfiles,
            activeSession = ActiveVpnSession(
                profileId = "london",
                vpnBackend = VpnBackend.MULLVAD,
                networkHandle = 100L
            ),
            mockLocationStatus = MockLocationStatus(),
            vpnState = VpnConnectionState(isConnected = true, networkHandle = 100L),
            activationProgress = ActivationProgress.Idle,
            activatingLabel = "Activating…",
            activeLabel = "Active",
            connectedLabel = "Connected",
            locationSetLabel = "Location set",
            offLabel = "Off",
            supportsSubtitle = false
        )

        assertEquals(Tile.STATE_ACTIVE, presentation.state)
        assertEquals("🇬🇧 London", presentation.label)
    }

    @Test
    fun resolveTilePresentation_showsActivatingWithProfileIconWhileSwitchIsInProgress() {
        val presentation = resolveTilePresentation(
            appName = "Tellyport",
            profiles = sampleProfiles,
            activeSession = null,
            mockLocationStatus = MockLocationStatus(),
            vpnState = VpnConnectionState(),
            activationProgress = ActivationProgress.InProgress(profileId = "ny", message = "Connecting"),
            activatingLabel = "Activating…",
            activeLabel = "Active",
            connectedLabel = "Connected",
            locationSetLabel = "Location set",
            offLabel = "Off",
            supportsSubtitle = true
        )

        assertEquals(Tile.STATE_ACTIVE, presentation.state)
        assertEquals("Tellyport", presentation.label)
        assertEquals("🇺🇸 Activating…", presentation.subtitle)
        assertEquals("Tellyport, Activating…", presentation.contentDescription)
    }

    @Test
    fun resolveTilePresentation_fallsBackToConnectedWhenAnotherVpnReplacesSavedSession() {
        val presentation = resolveTilePresentation(
            appName = "Tellyport",
            profiles = sampleProfiles,
            activeSession = ActiveVpnSession(
                profileId = "london",
                vpnBackend = VpnBackend.MULLVAD,
                networkHandle = 100L
            ),
            mockLocationStatus = MockLocationStatus(
                isActive = true,
                activeProfileId = "london",
                activeProfileName = "London"
            ),
            vpnState = VpnConnectionState(isConnected = true, networkHandle = 200L),
            activationProgress = ActivationProgress.Idle,
            activatingLabel = "Activating…",
            activeLabel = "Active",
            connectedLabel = "Connected",
            locationSetLabel = "Location set",
            offLabel = "Off",
            supportsSubtitle = true
        )

        assertEquals(Tile.STATE_ACTIVE, presentation.state)
        assertEquals("Tellyport", presentation.label)
        assertEquals("Connected", presentation.subtitle)
        assertEquals("Tellyport, Connected", presentation.contentDescription)
    }

    @Test
    fun resolveTilePresentation_fallsBackToConnectedOnBackendMismatchAndInactiveWhenVpnDropped() {
        val tailscaleReplacedMullvad = resolveTilePresentation(
            appName = "Tellyport",
            profiles = sampleProfiles,
            activeSession = ActiveVpnSession(
                profileId = "london",
                vpnBackend = VpnBackend.MULLVAD,
                tunnelName = "gb-lon-wg-001",
                networkHandle = 100L
            ),
            mockLocationStatus = MockLocationStatus(),
            vpnState = VpnConnectionState(
                isConnected = true,
                inferredBackend = InferredVpnBackend.TAILSCALE,
                networkHandle = 100L
            ),
            activationProgress = ActivationProgress.Idle,
            activatingLabel = "Activating…",
            activeLabel = "Active",
            connectedLabel = "Connected",
            locationSetLabel = "Location set",
            offLabel = "Off",
            builtInRunningServer = null,
            supportsSubtitle = true
        )
        assertEquals(Tile.STATE_ACTIVE, tailscaleReplacedMullvad.state)
        assertEquals("Connected", tailscaleReplacedMullvad.subtitle)

        val staleDisconnectedSession = resolveTilePresentation(
            appName = "Tellyport",
            profiles = sampleProfiles,
            activeSession = ActiveVpnSession(
                profileId = "london",
                vpnBackend = VpnBackend.MULLVAD,
                networkHandle = 100L
            ),
            mockLocationStatus = MockLocationStatus(),
            vpnState = VpnConnectionState(isConnected = false),
            activationProgress = ActivationProgress.Idle,
            activatingLabel = "Activating…",
            activeLabel = "Active",
            connectedLabel = "Connected",
            locationSetLabel = "Location set",
            offLabel = "Off",
            supportsSubtitle = true
        )
        assertEquals(Tile.STATE_INACTIVE, staleDisconnectedSession.state)
        assertEquals("Off", staleDisconnectedSession.subtitle)
    }

    @Test
    fun resolveTilePresentation_fallsBackForConnectedVpnOrMockLocationWithoutProfile() {
        val vpnOnly = resolveTilePresentation(
            appName = "Tellyport",
            profiles = emptyList(),
            activeSession = null,
            mockLocationStatus = MockLocationStatus(),
            vpnState = VpnConnectionState(isConnected = true),
            activationProgress = ActivationProgress.Idle,
            activatingLabel = "Activating…",
            activeLabel = "Active",
            connectedLabel = "Connected",
            locationSetLabel = "Location set",
            offLabel = "Off",
            supportsSubtitle = true
        )
        assertEquals(Tile.STATE_ACTIVE, vpnOnly.state)
        assertEquals("Connected", vpnOnly.subtitle)

        val mockOnly = resolveTilePresentation(
            appName = "Tellyport",
            profiles = emptyList(),
            activeSession = null,
            mockLocationStatus = MockLocationStatus(isActive = true),
            vpnState = VpnConnectionState(),
            activationProgress = ActivationProgress.Idle,
            activatingLabel = "Activating…",
            activeLabel = "Active",
            connectedLabel = "Connected",
            locationSetLabel = "Location set",
            offLabel = "Off",
            supportsSubtitle = true
        )
        assertEquals(Tile.STATE_ACTIVE, mockOnly.state)
        assertEquals("Location set", mockOnly.subtitle)

        val unknownWifiSession = resolveTilePresentation(
            appName = "Tellyport",
            profiles = emptyList(),
            activeSession = ActiveVpnSession(profileId = "missing", vpnBackend = VpnBackend.WIFI),
            mockLocationStatus = MockLocationStatus(),
            vpnState = VpnConnectionState(),
            activationProgress = ActivationProgress.Idle,
            activatingLabel = "Activating…",
            activeLabel = "Active",
            connectedLabel = "Connected",
            locationSetLabel = "Location set",
            offLabel = "Off",
            supportsSubtitle = true
        )
        assertEquals(Tile.STATE_ACTIVE, unknownWifiSession.state)
        assertEquals("Active", unknownWifiSession.subtitle)
    }

    @Test
    fun manifestDeclaresQuickSettingsTileWithAppIconAndPermission() {
        val app = ApplicationProvider.getApplicationContext<TellyportApplication>()
        val pm = app.packageManager
        val component = ComponentName(app, TellyportTileService::class.java)
        val info = pm.getServiceInfo(component, PackageManager.GET_META_DATA)

        assertTrue(info.exported)
        assertEquals(Manifest.permission.BIND_QUICK_SETTINGS_TILE, info.permission)
        assertEquals(R.drawable.ic_notification_tellyport, info.icon)
        assertEquals(R.string.app_name, info.labelRes)
        assertFalse(info.metaData.getBoolean(TileService.META_DATA_ACTIVE_TILE, true))
        assertFalse(info.metaData.getBoolean(TileService.META_DATA_TOGGLEABLE_TILE, true))

        val resolved = pm.queryIntentServices(Intent(TileService.ACTION_QS_TILE), 0)
        assertTrue(resolved.any { it.serviceInfo.name == TellyportTileService::class.java.name })

        val preferencesTargets = pm.queryIntentActivities(Intent(TileService.ACTION_QS_TILE_PREFERENCES), 0)
        assertTrue(preferencesTargets.any { it.activityInfo.name == MainActivity::class.java.name })
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun listeningReflectsActiveProfileAndStopsAfterOnStopListening() {
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<TellyportApplication>()
            app.profileRepository.upsertProfile(sampleProfiles.first())
            app.profileRepository.setActiveSession(null)

            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val shadowCm = shadowOf(cm)
            val vpnNetwork = ShadowNetwork.newInstance(301)
            val vpnCaps = ShadowNetworkCapabilities.newInstance().apply {
                shadowOf(this).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                shadowOf(this).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }

            val controller = Robolectric.buildService(TellyportTileService::class.java).create()
            val service = controller.get()
            service.mainDispatcher = UnconfinedTestDispatcher()

            service.onStartListening()
            ShadowLooper.idleMainLooper()

            assertEquals(Tile.STATE_INACTIVE, service.qsTile.state)
            assertEquals("Tellyport", service.qsTile.label)
            assertEquals("Off", service.qsTile.subtitle)
            assertEquals(R.drawable.ic_notification_tellyport, service.qsTile.icon.resId)

            shadowCm.addNetwork(vpnNetwork, null)
            shadowCm.setNetworkCapabilities(vpnNetwork, vpnCaps)
            shadowCm.setLinkProperties(vpnNetwork, LinkProperties().apply { interfaceName = "tun0" })
            app.vpnNetworkMonitor.refreshState()
            app.profileRepository.setActiveSession(
                ActiveVpnSession(
                    profileId = "london",
                    vpnBackend = VpnBackend.MULLVAD,
                    networkHandle = vpnNetwork.networkHandle
                )
            )
            ShadowLooper.idleMainLooper()

            assertEquals(Tile.STATE_ACTIVE, service.qsTile.state)
            assertEquals("🇬🇧 London", service.qsTile.subtitle)

            // Replace live VPN with another handle while saved session still points at the old one.
            val replacementVpn = ShadowNetwork.newInstance(302)
            shadowCm.addNetwork(replacementVpn, null)
            shadowCm.setNetworkCapabilities(replacementVpn, vpnCaps)
            shadowCm.setLinkProperties(replacementVpn, LinkProperties().apply { interfaceName = "tun1" })
            shadowCm.networkCallbacks.forEach { it.onLost(vpnNetwork) }
            app.vpnNetworkMonitor.refreshState()
            ShadowLooper.idleMainLooper()

            assertEquals(Tile.STATE_ACTIVE, service.qsTile.state)
            assertEquals("Connected", service.qsTile.subtitle)

            service.onStopListening()
            app.profileRepository.setActiveSession(null)
            ShadowLooper.idleMainLooper()

            // No further tile updates after stopping listening.
            assertEquals(Tile.STATE_ACTIVE, service.qsTile.state)
            assertEquals("Connected", service.qsTile.subtitle)
        }
    }

    @Test
    fun onClickOnApi34_launchesMainActivityWithPendingIntent() {
        val launched = mutableListOf<PendingIntent>()
        val controller = Robolectric.buildService(TellyportTileService::class.java).create()
        val service = controller.get().apply {
            isDeviceLocked = { false }
            launchPendingIntent = { launched += it }
        }

        service.onClick()

        assertEquals(1, launched.size)
        val savedIntent = shadowOf(launched.single()).savedIntent
        assertEquals(MainActivity::class.java.name, savedIntent.component?.className)
        assertEquals(TellyportTileService.ACTION_OPEN_FROM_TILE, savedIntent.action)
        assertTrue(savedIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue(savedIntent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
    }

    @Test
    @Config(sdk = [28])
    fun onClickOnApi28_launchesMainActivityWithIntent() {
        val launched = mutableListOf<Intent>()
        val controller = Robolectric.buildService(TellyportTileService::class.java).create()
        val service = controller.get().apply {
            isDeviceLocked = { false }
            launchIntentLegacy = { launched += it }
        }

        service.onClick()

        assertEquals(1, launched.size)
        assertEquals(MainActivity::class.java.name, launched.single().component?.className)
        assertEquals(TellyportTileService.ACTION_OPEN_FROM_TILE, launched.single().action)
    }

    @Test
    fun onClickWhenLocked_requestsUnlockBeforeOpeningMainActivity() {
        val launched = mutableListOf<PendingIntent>()
        var unlockRequested = false
        val controller = Robolectric.buildService(TellyportTileService::class.java).create()
        val service = controller.get().apply {
            isDeviceLocked = { true }
            runAfterUnlock = { runnable ->
                unlockRequested = true
                runnable.run()
            }
            launchPendingIntent = { launched += it }
        }

        service.onClick()

        assertTrue(unlockRequested)
        assertEquals(1, launched.size)
    }

    @Test
    fun mainActivityNavigatesBackToDashboardWhenOpenedFromTile() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val viewModel = ViewModelProvider(activity)[TellyportViewModel::class.java]

        viewModel.openSettings(SettingsPage.ABOUT)
        ShadowLooper.idleMainLooper()
        assertNotNull(viewModel.uiState.value.destination as? TellyportDestination.Settings)

        controller.newIntent(TellyportTileService.buildLaunchIntent(activity))
        ShadowLooper.idleMainLooper()
        assertEquals(TellyportDestination.Dashboard, viewModel.uiState.value.destination)

        viewModel.openSettings(SettingsPage.VPN)
        ShadowLooper.idleMainLooper()
        controller.newIntent(Intent(TileService.ACTION_QS_TILE_PREFERENCES))
        ShadowLooper.idleMainLooper()
        assertEquals(TellyportDestination.Dashboard, viewModel.uiState.value.destination)

        controller.pause().stop().destroy()
    }
}
