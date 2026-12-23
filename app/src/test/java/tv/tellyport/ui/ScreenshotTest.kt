package tv.tellyport.ui

import tv.tellyport.vpn.ActivationStage

import tv.tellyport.vpn.ActivationProgress

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.tellyport.data.ActiveVpnSession
import tv.tellyport.data.VpnExit
import tv.tellyport.data.ProfilePresets
import tv.tellyport.data.VpnBackend
import tv.tellyport.location.MockLocationPermissionChecker
import tv.tellyport.location.MockLocationPermissionStatus
import tv.tellyport.location.MockLocationStatus
import tv.tellyport.ui.theme.TellyportTheme
import tv.tellyport.vpn.InferredVpnBackend
import tv.tellyport.vpn.VpnConnectionState

/**
 * Every screen at Google TV size (1920×1080). Re-record with
 * `./gradlew testDebugUnitTest -Proborazzi.test.record=true`; CI re-records and fails when any
 * pixel in `app/src/test/snapshots/images` changes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = TV)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenshotTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun dashboardActive() = capture("dashboard-active") {
        dashboard(Samples.active())
    }

    @Test
    fun dashboardTurningOff() {
        // The spinner never settles: step the clock by hand.
        compose.mainClock.autoAdvance = false
        compose.setContent { TellyportTheme { dashboard(Samples.active()) } }
        compose.mainClock.advanceTimeByFrame()
        compose.onAllNodesWithText("Stop")[0].performClick()
        compose.mainClock.advanceTimeBy(500L)
        compose.onRoot().captureRoboImage("src/test/snapshots/images/dashboard-turning-off.png")
    }

    @Test
    fun dashboardNeedsSetup() = capture("dashboard-needs-setup") {
        dashboard(Samples.needsSetup())
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun setupReady() = capture("setup-ready") {
        setup(Samples.active())
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun setupNeedsSetup() = capture("setup-needs-setup") {
        setup(Samples.needsSetup().copy(wgTunnelInstalled = false))
    }

    @Test
    fun setupPhoneEntry() = capture("setup-phone-entry") {
        androidx.compose.foundation.layout.Box(
            modifier = androidx.compose.ui.Modifier
                .fillMaxSize()
                .background(tv.tellyport.ui.theme.TellyportColors.Background)
                .padding(28.dp)
        ) {
            SetupCard(title = "Send from your phone") {
                PhoneEntrySection(
                    phoneEntry = PhoneEntryState.Running(
                        url = "http://192.168.1.20:41871/Xq3vT0pZr8kLmN2bC4dE6f",
                        wifiName = "Sample Home Wi-Fi"
                    ),
                    pendingBackup = PendingPhoneBackup(rawJson = "{}", profileCount = 3),
                    receivedConfigs = listOf(
                        tv.tellyport.phone.WireGuardConfigFile("gb-lon-wg-001.conf", "[Interface]"),
                        tv.tellyport.phone.WireGuardConfigFile("jp-tyo-wg-001.conf", "[Interface]")
                    ),
                    copiedConfigs = setOf("gb-lon-wg-001.conf"),
                    onStart = {},
                    onStop = {},
                    onConfirmBackup = {},
                    onDiscardBackup = {}
                )
            }
        }
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun setupDeveloperInfo() = capture("setup-developer-info") {
        setup(Samples.active(), showDeveloperInfo = true)
    }

    @Test
    fun profileEditor() = capture("profile-editor") {
        ProfileEditorScreen(
            existingProfile = Samples.profiles()[1],
            allProfiles = Samples.profiles(),
            installedApps = Samples.apps(),
            currentWgRemoteControlKey = "",
            onSave = { _, _ -> },
            onCancel = {}
        )
    }

    @Test
    fun appConfigurator() = capture("app-configurator") {
        AppConfiguratorScreen(
            state = Samples.active(),
            onBack = {},
            onAssignAppToProfile = { _, _, _ -> },
            onEditProfile = {},
            onCreateProfile = {},
            onDismissBanner = {}
        )
    }

    @Test
    fun dashboardSwitching() = capture("dashboard-switching") {
        dashboard(
            Samples.active().copy(
                activeSession = null,
                activationProgress = ActivationProgress.InProgress(
                    profileId = "preset-london",
                    message = "Checking the VPN's country…",
                    stage = ActivationStage.COUNTRY
                )
            )
        )
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun setupWgTunnel() = capture("setup-wg-tunnel") {
        setup(Samples.needsSetup().copy(wgTunnelInstalled = true))
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun profileEditorTunnelNames() = capture("profile-editor-tunnel-names") {
        ProfileEditorScreen(
            existingProfile = Samples.profiles()[1],
            allProfiles = Samples.profiles(),
            installedApps = Samples.apps(),
            currentWgRemoteControlKey = "sample-key",
            onSave = { _, _ -> },
            onCancel = {},
            builtInTailscaleAvailable = false,
            setUpBackends = setOf(VpnBackend.WG_TUNNEL),
            tunnelNames = listOf("au-syd-wg-101", "gb-lon-wg-001", "london", "us-nyc-wg-301")
        )
    }

    @Test
    fun worldCityPicker() = capture("world-city-picker") {
        WorldCityPickerScreen(onBack = {}, onMockCityNow = {}, onCreateProfileForCity = {})
    }

    // Phones: the same screens at a phone's width, tall enough to show everything.

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneDashboard() = capture("phone-dashboard") {
        dashboard(Samples.active())
    }

    @Test
    @Config(qualifiers = PHONE)
    fun phoneWhichApp() = capture("phone-which-app") {
        // As the dashboard asks: the apps this device has, one per service.
        val saved = Samples.profiles().first { it.id == "preset-ny" }
        val installed = Samples.apps().map { it.packageName }.toSet()
        val ny = saved.copy(mappedPackages = ProfilePresets.forDevice(saved.mappedPackages) { it in installed })
        WhichAppChoice(ny, AppNames(Samples.apps(), ny.mappedPackages), {}, {}, {})
    }

    @Test
    @Config(qualifiers = PHONE)
    fun phoneDashboardSwitching() = capture("phone-dashboard-switching") {
        dashboard(
            Samples.active().copy(
                activeSession = null,
                activationProgress = ActivationProgress.InProgress(
                    profileId = "preset-ny",
                    message = "Connecting WG Tunnel for New York…",
                    stage = ActivationStage.VPN
                )
            )
        )
    }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneDashboardOff() = capture("phone-dashboard-off") {
        dashboard(
            Samples.active().copy(
                activeSession = null,
                mockLocationStatus = MockLocationStatus(),
                vpnState = VpnConnectionState(),
                connection = VpnExit(ip = "198.51.100.7", city = "Sydney", postcode = "2000", provider = "Example Telecom Pty Ltd"),
                wifiName = "Example Wi-Fi"
            )
        )
    }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneDashboardNeedsSetup() = capture("phone-dashboard-needs-setup") {
        dashboard(Samples.needsSetup())
    }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneDashboardRealLocation() = capture("phone-dashboard-real-location") {
        val state = Samples.active()
        dashboard(state.copy(profiles = state.profiles.map { if (it.regionCode == "UK") it.copy(setLocation = false) else it }))
    }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneSetup() = capture("phone-setup") {
        setup(Samples.needsSetup().copy(wgTunnelInstalled = true))
    }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneProfileEditor() = capture("phone-profile-editor") {
        ProfileEditorScreen(
            existingProfile = Samples.profiles()[1],
            allProfiles = Samples.profiles(),
            installedApps = Samples.apps(),
            currentWgRemoteControlKey = "sample-key",
            onSave = { _, _ -> },
            onCancel = {},
            builtInTailscaleAvailable = false,
            setUpBackends = setOf(VpnBackend.WG_TUNNEL),
            tunnelNames = listOf("au-syd-wg-101", "gb-lon-wg-001", "london", "us-nyc-wg-301")
        )
    }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneAppConfigurator() = capture("phone-app-configurator") {
        AppConfiguratorScreen(
            state = Samples.active(),
            onBack = {},
            onAssignAppToProfile = { _, _, _ -> },
            onEditProfile = {},
            onCreateProfile = {},
            onDismissBanner = {}
        )
    }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneWorldCityPicker() = capture("phone-world-city-picker") {
        WorldCityPickerScreen(onBack = {}, onMockCityNow = {}, onCreateProfileForCity = {})
    }

    @Test
    fun textFieldFocused() {
        compose.setContent {
            val inputMode = androidx.compose.ui.platform.LocalInputModeManager.current
            androidx.compose.runtime.LaunchedEffect(Unit) {
                // A D-Pad TV is in keyboard mode, where the field's focus target can take focus.
                inputMode.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard)
            }
            TellyportTheme {
            androidx.compose.foundation.layout.Column(
                modifier = androidx.compose.ui.Modifier
                    .fillMaxSize()
                    .background(tv.tellyport.ui.theme.TellyportColors.Background)
                    .padding(28.dp),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp)
            ) {
                tv.tellyport.ui.components.TellyportTvTextField(
                    value = "london",
                    onValueChange = {},
                    label = { androidx.compose.material3.Text("Tunnel name") },
                    focusTag = "focused-field"
                )
                tv.tellyport.ui.components.TellyportTvTextField(
                    value = "",
                    onValueChange = {},
                    label = { androidx.compose.material3.Text("WG Tunnel remote control key") }
                )
            }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("focused-field").requestFocus()
        compose.onRoot().captureRoboImage("src/test/snapshots/images/text-field-focused.png")
    }

    @Composable
    private fun dashboard(state: TellyportUiState) = DashboardScreen(
        state = state,
        onActivateProfile = {},
        onDisconnectAll = {},
        onOpenAppConfigurator = {},
        onOpenWorldCityPicker = {},
        onCreateProfile = {},
        onEditProfile = {},
        onOpenDiagnostics = {},
        onDismissBanner = {}
    )

    @Composable
    private fun setup(state: TellyportUiState, showDeveloperInfo: Boolean = false) = SetupScreen(
        state = state,
        initiallyShowDeveloperInfo = showDeveloperInfo,
        onBack = {},
        onRefresh = {},
        onOpenDeveloperOptions = {},
        onOpenAccessibilitySettings = {},
        onRequestLocationPermission = {},
        onRequestNotificationPermission = {},
        onRequestShizukuPermission = {},
        onOpenShizuku = {},
        onOpenTailscale = {},
        onOpenWgTunnel = {},
        onSaveWgRemoteControlKey = {},
        onUpdateAutoDisconnect = { _, _ -> },
        onToggleVerifyEgressCountry = {},
        onSignInEmbeddedTailscale = {},
        onSignOutEmbeddedTailscale = {},
        onTestTailscaleConnect = {},
        onTestTailscaleDisconnect = {},
        onResetDefaultProfiles = {},
        onDismissBanner = {}
    )

    private fun capture(name: String, content: @Composable () -> Unit) {
        compose.setContent { TellyportTheme { content() } }
        compose.onRoot().captureRoboImage("src/test/snapshots/images/$name.png")
    }
}

private const val TV = "w960dp-h540dp-xhdpi"
private const val TV_TALL = "w960dp-h2400dp-xhdpi"
private const val PHONE_TALL = "w411dp-h1800dp-xxhdpi"
private const val PHONE = "w411dp-h914dp-xxhdpi"

/** Fake, obviously sample data: the preset profiles, two of them configured. */
internal object Samples {
    fun profiles() = ProfilePresets.defaultProfiles().map { profile ->
        when (profile.id) {
            "preset-london" -> profile.copy(vpnBackend = VpnBackend.WG_TUNNEL, tunnelName = "london")
            "preset-ny" -> profile.copy(vpnBackend = VpnBackend.TAILSCALE_EMBEDDED, tunnelName = "nyc-exit")
            else -> profile
        }
    }

    fun apps() = listOf(
        InstalledTvApp(label = "BBC iPlayer", packageName = "bbc.iplayer.android"),
        InstalledTvApp(label = "Paramount+", packageName = "com.cbs.ott"),
        InstalledTvApp(label = "Prime Video", packageName = "com.amazon.avod.thirdpartyclient"),
        InstalledTvApp(label = "Stan", packageName = "au.com.stan.and")
    )

    private fun readyPermissions() = MockLocationPermissionStatus(
        isMockLocationAppSelected = true,
        hasFineLocationPermission = true,
        hasNotificationPermission = true,
        isAccessibilityEnabled = true,
        hasWriteSecureSettingsPermission = true,
        adbCommand = MockLocationPermissionChecker.buildAdbMockLocationCommand("tv.tellyport")
    )

    fun active() = TellyportUiState(
        profiles = profiles(),
        wgRemoteControlKey = "sample-key",
        activeSession = ActiveVpnSession(profileId = "preset-london", vpnBackend = VpnBackend.WG_TUNNEL, tunnelName = "london", countryChecked = true, exit = VpnExit(ip = "203.0.113.5", city = "London", postcode = "EC1A", provider = "Example Hosting")),
        mockLocationStatus = MockLocationStatus(
            isActive = true,
            activeProfileId = "preset-london",
            activeProfileName = "London",
            configuredLatitude = 51.5074,
            configuredLongitude = -0.1278,
            lastInjectedLatitude = 51.5074,
            lastInjectedLongitude = -0.1278,
            gpsProviderRegistered = true,
            networkProviderRegistered = true,
            injectionCount = 120
        ),
        vpnState = VpnConnectionState(
            isConnected = true,
            hasInternetCapability = true,
            interfaceName = "tun0",
            inferredBackend = InferredVpnBackend.UNKNOWN_EXTERNAL
        ),
        permissionStatus = readyPermissions(),
        installedApps = apps()
    )

    fun needsSetup() = TellyportUiState(profiles = ProfilePresets.defaultProfiles())
}
