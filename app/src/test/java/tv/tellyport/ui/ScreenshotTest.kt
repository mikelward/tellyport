package tv.tellyport.ui

import tv.tellyport.vpn.ActivationStage

import tv.tellyport.vpn.ActivationProgress

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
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
import tv.tellyport.data.WorldCityCatalog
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
    @Config(qualifiers = TV_TALL)
    fun connectionDetails() = capture("connection-details") {
        val active = Samples.active()
        val exit = VpnExit(
            ip = "203.0.113.5",
            city = "London",
            postcode = "EC1A",
            provider = "Example Hosting",
            countryCode = "GB",
            reputation = tv.tellyport.data.IpSignalLevel.GREEN,
            streaming = tv.tellyport.data.IpSignalLevel.RED,
            otherIp = "2001:db8::5",
            otherCountryCode = "GB",
            asn = 64512L,
            details = tv.tellyport.data.IpReputationDetails(
                source = tv.tellyport.data.IpReputationSource.IPAPI_IS,
                isVpn = true,
                isProxy = false,
                isTor = false,
                isDatacenter = true,
                isAbuser = false,
                isMobile = false,
                vpnService = "ExampleVPN",
                companyName = "Example Hosting",
                companyType = "hosting",
                abuserScore = "0.0012 (Low)"
            )
        )
        ConnectionDetailsScreen(
            state = active.copy(
                verifyEgressCountry = true,
                connection = exit,
                activeSession = active.activeSession?.copy(countryChecked = true, exit = exit),
                vpnState = active.vpnState.copy(
                    ipv6Addresses = listOf("fc00::2"),
                    dnsServers = listOf("10.64.0.1"),
                    underlyingDnsServers = listOf("192.168.1.1")
                )
            ),
            speedTestState = tv.tellyport.vpn.SpeedTestState.Done(
                tv.tellyport.vpn.SpeedTestResult(
                    latencyMs = 24.0,
                    jitterMs = 3.0,
                    downloadMbps = 38.4,
                    uploadMbps = 19.2
                )
            ),
            onBack = {},
            onRecheck = {},
            onDisconnectAll = {},
            onTryAnotherServer = {},
            onDismissBanner = {}
        )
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
    fun dashboardUpdateDismissed() = capture("dashboard-update-dismissed") {
        dashboard(
            Samples.active().copy(
                availableUpdate = tv.tellyport.update.AvailableAppUpdate(99, "v99", "https://github.com/mikelward/tellyport/releases/tag/v99"),
                updateBannerDismissed = true
            )
        )
    }

    @Test
    fun dashboardNeedsSetup() = capture("dashboard-needs-setup") {
        dashboard(Samples.needsSetup())
    }

    @Test
    fun dashboardNeedsSetupSync() = capture("dashboard-needs-setup-sync") {
        dashboard(Samples.needsSetup().copy(cloudSyncAvailable = true))
    }

    @Test
    fun settings() = capture("settings") {
        settings(Samples.active(), page = null)
    }

    @Test
    fun settingsNeedsSetup() = capture("settings-needs-setup") {
        settings(Samples.needsSetup(), page = null)
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun settingsSetup() = capture("settings-setup") {
        settings(Samples.needsSetup(), SettingsPage.SETUP)
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun settingsSetupSync() = capture("settings-setup-sync") {
        settings(Samples.needsSetup().copy(cloudSyncAvailable = true), SettingsPage.SETUP)
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun settingsSetupSyncVpnSecrets() = capture("settings-setup-sync-vpn-secrets") {
        val london = ProfilePresets.defaultProfiles()[1]
        settings(
            Samples.needsSetup().copy(
                cloudSyncAvailable = true,
                cloudSyncUser = tv.tellyport.data.SyncUser("uid-1", "alex@example.com"),
                cloudSyncStatus = tv.tellyport.data.SyncStatus.Synced(1_000L),
                profiles = listOf(london.copy(vpnBackend = VpnBackend.MULLVAD, mullvadLocation = "gb-lon"))
            ),
            SettingsPage.SETUP
        )
    }

    @Test
    fun settingsTurningOff() = capture("settings-turning-off") {
        settings(Samples.active(), SettingsPage.TURNING_OFF)
    }

    @Test
    fun settingsTurningOffWithoutAutoSwitch() = capture("settings-turning-off-without-auto-switch") {
        val state = Samples.active()
        settings(
            state.copy(permissionStatus = state.permissionStatus.copy(isAccessibilityEnabled = false)),
            SettingsPage.TURNING_OFF
        )
    }

    @Test
    fun settingsCountryCheck() = capture("settings-country-check") {
        settings(Samples.active().copy(verifyEgressCountry = true), SettingsPage.COUNTRY_CHECK)
    }

    @Test
    fun settingsMainScreen() = capture("settings-main-screen") {
        settings(Samples.active(), SettingsPage.MAIN_SCREEN)
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun settingsPhone() = capture("settings-phone") {
        settings(
            Samples.active().copy(
                phoneEntry = PhoneEntryState.Running(
                    url = "http://192.168.1.20:41871/Xq3vT0pZr8kLmN2bC4dE6f",
                    wifiName = "Sample Home Wi-Fi"
                ),
                pendingPhoneBackup = PendingPhoneBackup(rawJson = "{}", profileCount = 3),
                receivedPhoneConfigs = listOf(
                    tv.tellyport.phone.WireGuardConfigFile("home.conf", "[Interface]")
                )
            ),
            SettingsPage.PHONE
        )
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun settingsPhoneSync() = capture("settings-phone-sync") {
        settings(
            Samples.active().copy(
                cloudSyncAvailable = true,
                cloudSyncUser = tv.tellyport.data.SyncUser("uid-1", "alex@example.com"),
                cloudSyncStatus = tv.tellyport.data.SyncStatus.Synced(1_000L),
                syncVpnSecrets = true
            ),
            SettingsPage.PHONE
        )
    }

    @Test
    fun syncVpnQuestion() = capture("sync-vpn-question") {
        SyncVpnQuestion({})
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun settingsAbout() = capture("settings-about") {
        settings(Samples.active(), SettingsPage.ABOUT, showDeveloperInfo = true)
    }

    @Test
    fun profileEditor() = capture("profile-editor") {
        ProfileEditorScreen(
            existingProfile = Samples.profiles()[1],
            allProfiles = Samples.profiles(),
            installedApps = Samples.apps(),
            onSave = { },
            onCancel = {},
            onDelete = {},
            mullvadSignedIn = true,
            mullvadRelays = Samples.sampleRelays()
        )
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun newProfile() = capture("new-profile") {
        ProfileEditorScreen(
            existingProfile = null,
            initialCity = WorldCityCatalog.cities.first { it.name == "Melbourne" },
            allProfiles = Samples.profiles().filter { it.id != "preset-sydney" },
            installedApps = Samples.apps(),
            onSave = { },
            onCancel = {}
        )
    }

    @Test
    fun newProfileNoCity() = capture("new-profile-no-city") {
        ProfileEditorScreen(
            existingProfile = null,
            allProfiles = Samples.profiles(),
            installedApps = Samples.apps(),
            onSave = { },
            onCancel = {}
        )
    }

    @Test
    fun apps() = capture("apps") {
        AppsScreen(
            state = Samples.active().copy(installedApps = Samples.apps() + InstalledTvApp("Example Music", "com.example.music")),
            onBack = {},
            onAssignAppToProfile = { _, _, _ -> },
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
    fun settingsVpn() = capture("settings-vpn") {
        settings(Samples.needsSetup().withBuiltInTailscale(), SettingsPage.VPN)
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun settingsVpnTailscaleSignIn() = capture("settings-vpn-tailscale-sign-in") {
        settings(Samples.needsSetup().withTailscale(Samples.tailscaleNeedsLogin()), SettingsPage.VPN)
    }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneSettingsVpnTailscaleSignIn() = capture("phone-settings-vpn-tailscale-sign-in") {
        settings(Samples.needsSetup().withTailscale(Samples.tailscaleNeedsLogin()), SettingsPage.VPN)
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun settingsVpnTailscaleExitNodes() = capture("settings-vpn-tailscale-exit-nodes") {
        settings(Samples.active().withTailscale(Samples.tailscaleLoggedIn()), SettingsPage.VPN)
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun settingsVpnTailscaleNoExitNodes() = capture("settings-vpn-tailscale-no-exit-nodes") {
        settings(
            Samples.needsSetup().withTailscale(Samples.tailscaleLoggedIn().copy(exitNodes = emptyList())),
            SettingsPage.VPN
        )
    }

    @Test
    fun dashboardTailscaleSignInEnds() = capture("dashboard-tailscale-sign-in-ends") {
        dashboard(
            Samples.active().withTailscale(Samples.tailscaleLoggedIn()),
            nowEpochMs = Samples.TAILSCALE_KEY_EXPIRY - 5L * 24 * 60 * 60 * 1000
        )
    }

    @Test
    @Config(qualifiers = PHONE)
    fun phoneDashboardTailscaleSignInEnds() = capture("phone-dashboard-tailscale-sign-in-ends") {
        dashboard(
            Samples.active().withTailscale(Samples.tailscaleLoggedIn()),
            nowEpochMs = Samples.TAILSCALE_KEY_EXPIRY - 5L * 24 * 60 * 60 * 1000
        )
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun profileEditorMullvad() = capture("profile-editor-mullvad") {
        ProfileEditorScreen(
            existingProfile = Samples.profiles()[1],
            allProfiles = Samples.profiles(),
            installedApps = Samples.apps(),
            onSave = { },
            onCancel = {},
            builtInTailscaleAvailable = true,
            setUpBackends = setOf(VpnBackend.MULLVAD),
            mullvadSignedIn = true,
            mullvadRelays = Samples.sampleRelays()
        )
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun profileEditorMullvadSignIn() = capture("profile-editor-mullvad-sign-in") {
        ProfileEditorScreen(
            existingProfile = Samples.profiles().first { it.id == "preset-london" },
            allProfiles = Samples.profiles(),
            installedApps = Samples.apps(),
            onSave = { },
            onCancel = {},
            builtInTailscaleAvailable = true,
            mullvadSignedIn = false
        )
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun profileEditorMullvadSignInFromPhone() = capture("profile-editor-mullvad-sign-in-phone") {
        ProfileEditorScreen(
            existingProfile = Samples.profiles().first { it.id == "preset-london" },
            allProfiles = Samples.profiles(),
            installedApps = Samples.apps(),
            onSave = { },
            onCancel = {},
            builtInTailscaleAvailable = true,
            mullvadSignedIn = false,
            phoneEntry = PhoneEntryState.Running(
                url = "http://192.168.1.20:41871/Xq3vT0pZr8kLmN2bC4dE6f",
                wifiName = "Sample Home Wi-Fi"
            )
        )
    }

    @Test
    fun dashboardMullvadSignIn() = capture("dashboard-mullvad-sign-in") {
        dashboard(
            Samples.active().copy(
                mullvad = null,
                activeSession = null,
                activationProgress = ActivationProgress.Warning(
                    profileId = "preset-london",
                    message = "Sign in to Mullvad first, in Settings under VPN accounts."
                )
            )
        )
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun profileEditorExitPlace() = capture("profile-editor-exit-place") {
        val relative = Samples.profiles().first { it.id == "preset-ny" }.copy(name = "Example relative")
        ProfileEditorScreen(
            existingProfile = relative,
            allProfiles = Samples.profiles(),
            installedApps = Samples.apps(),
            onSave = { },
            onCancel = {},
            builtInTailscaleAvailable = true,
            exitPlace = tv.tellyport.data.ExitPlaces.placeFor(
                VpnExit(city = "Kensington", countryCode = "GB", latitude = 51.50, longitude = -0.19)
            )
        )
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun profileEditorWireGuard() = capture("profile-editor-wireguard") {
        val firstConfig = "[Interface]\n# lon-1"
        val secondConfig = "[Interface]\n# lon-2"
        ProfileEditorScreen(
            existingProfile = Samples.profiles()[1].copy(
                vpnBackend = VpnBackend.WIREGUARD,
                servers = listOf(
                    tv.tellyport.data.WireGuardServer("gb-lon-wg-001", firstConfig),
                    tv.tellyport.data.WireGuardServer("gb-lon-wg-002", secondConfig)
                )
            ),
            allProfiles = Samples.profiles(),
            installedApps = Samples.apps(),
            onSave = { },
            onCancel = {},
            serverProviders = mapOf(
                tv.tellyport.data.wireGuardConfigKey(firstConfig) to "M247",
                tv.tellyport.data.wireGuardConfigKey(secondConfig) to "Tzulo"
            ),
            builtInTailscaleAvailable = true
        )
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun newProfileWireGuard() = capture("new-profile-wireguard") {
        ProfileEditorScreen(
            existingProfile = null,
            initialCity = WorldCityCatalog.cities.first { it.name == "Melbourne" },
            initialBackend = VpnBackend.WIREGUARD,
            allProfiles = Samples.profiles(),
            installedApps = Samples.apps(),
            onSave = { },
            onCancel = {},
            phoneEntry = PhoneEntryState.Running(
                url = "http://192.168.1.20:41871/Xq3vT0pZr8kLmN2bC4dE6f",
                wifiName = "Sample Home Wi-Fi"
            )
        )
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun settingsVpnSignedIn() = capture("settings-vpn-signed-in") {
        settings(Samples.active().withBuiltInTailscale(), SettingsPage.VPN)
    }

    @Test
    @Config(qualifiers = TV_TALL)
    fun profileEditorWifi() = capture("profile-editor-wifi") {
        ProfileEditorScreen(
            existingProfile = Samples.profiles()[1].copy(vpnBackend = VpnBackend.WIFI, tunnelName = "Example UK"),
            allProfiles = Samples.profiles(),
            installedApps = Samples.apps(),
            onSave = { },
            onCancel = {},
            builtInTailscaleAvailable = true,
            savedWifiNetworks = listOf("Example Home", "Example UK")
        )
    }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneProfileEditorWifi() = capture("phone-profile-editor-wifi") {
        ProfileEditorScreen(
            existingProfile = Samples.profiles()[1].copy(vpnBackend = VpnBackend.WIFI, tunnelName = "Example UK"),
            allProfiles = Samples.profiles(),
            installedApps = Samples.apps(),
            onSave = { },
            onCancel = {},
            builtInTailscaleAvailable = true,
            currentWifi = "Example Home"
        )
    }

    @Test
    fun worldCityPicker() = capture("world-city-picker") {
        WorldCityPickerScreen(onBack = {}, onSelectCity = {})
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
                    message = "Connecting Mullvad for New York…",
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
    fun dashboardBothAddresses() = capture("dashboard-both-addresses") {
        val state = Samples.active()
        val exit = VpnExit(
            ip = "203.0.113.5", city = "London", postcode = "EC1A", provider = "Example Hosting",
            reputation = tv.tellyport.data.IpSignalLevel.GREEN, streaming = tv.tellyport.data.IpSignalLevel.RED,
            otherIp = "2001:db8:4f2a:1c03:9d1e:77b0:5c24:e8a1"
        )
        dashboard(state.copy(activeSession = state.activeSession?.copy(exit = exit)))
    }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneDashboardNeedsSetup() = capture("phone-dashboard-needs-setup") {
        dashboard(Samples.needsSetup())
    }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneDashboardNeedsSetupSync() = capture("phone-dashboard-needs-setup-sync") {
        dashboard(Samples.needsSetup().copy(cloudSyncAvailable = true))
    }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneDashboardRealLocation() = capture("phone-dashboard-real-location") {
        val state = Samples.active()
        dashboard(state.copy(profiles = state.profiles.map { if (it.regionCode == "UK") it.copy(setLocation = false) else it }))
    }

    @Test
    fun friends() = capture("friends") { friends(Samples.withFriends()) }

    @Test
    fun friendsEmpty() = capture("friends-empty") { friends(Samples.active()) }

    @Test
    @Config(qualifiers = TV_TALL)
    fun friendOpen() = capture("friend-open") {
        friends(Samples.withFriends(), open = Samples.withFriends().friends.first { it.name == "Sam" })
    }

    @Test
    fun settingsWithFriends() = capture("settings-with-friends") { settings(Samples.withFriends(), page = null) }

    @Test
    @Config(qualifiers = PHONE)
    fun phoneFriends() = capture("phone-friends") { friends(Samples.withFriends()) }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneFriendOpen() = capture("phone-friend-open") {
        friends(Samples.withFriends(), open = Samples.withFriends().friends.first { it.name == "Alex" })
    }

    @Composable
    private fun friends(state: TellyportUiState, open: tv.tellyport.data.Friend? = null) = FriendsScreen(
        state = state,
        test = FriendTest.Idle,
        onSave = {},
        onDelete = {},
        onTest = {},
        onBack = {},
        onDismissBanner = {},
        nowMillis = Samples.FRIENDS_NOW,
        initiallyOpen = open
    )

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneSettings() = capture("phone-settings") {
        settings(Samples.active(), page = null)
    }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneSettingsSetup() = capture("phone-settings-setup") {
        settings(Samples.needsSetup(), SettingsPage.SETUP)
    }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneSettingsSetupSync() = capture("phone-settings-setup-sync") {
        settings(Samples.needsSetup().copy(cloudSyncAvailable = true), SettingsPage.SETUP)
    }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneSettingsVpn() = capture("phone-settings-vpn") {
        settings(Samples.needsSetup().withBuiltInTailscale(), SettingsPage.VPN)
    }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneProfileEditor() = capture("phone-profile-editor") {
        ProfileEditorScreen(
            existingProfile = Samples.profiles()[1],
            allProfiles = Samples.profiles(),
            installedApps = Samples.apps(),
            onSave = { },
            onCancel = {},
            onDelete = {},
            builtInTailscaleAvailable = true,
            setUpBackends = setOf(VpnBackend.MULLVAD),
            mullvadSignedIn = true,
            mullvadRelays = Samples.sampleRelays()
        )
    }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneProfileEditorWireGuard() = capture("phone-profile-editor-wireguard") {
        ProfileEditorScreen(
            existingProfile = Samples.profiles()[1].copy(
                vpnBackend = VpnBackend.WIREGUARD,
                tunnelName = null,
                mullvadLocation = null,
                mullvadProvider = null,
                servers = emptyList()
            ),
            allProfiles = Samples.profiles(),
            installedApps = Samples.apps(),
            onSave = {},
            onCancel = {},
            onDelete = {}
        )
    }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneApps() = capture("phone-apps") {
        AppsScreen(
            state = Samples.active().copy(installedApps = Samples.apps() + InstalledTvApp("Example Music", "com.example.music")),
            onBack = {},
            onAssignAppToProfile = { _, _, _ -> },
            onCreateProfile = {},
            onDismissBanner = {}
        )
    }

    @Test
    @Config(qualifiers = PHONE)
    fun phoneAppProfile() = capture("phone-app-profile") {
        val profiles = Samples.profiles()
        val app = AppFuzzyMatcher.buildConfigurableAppList(Samples.apps(), profiles).first { it.label == "BBC iPlayer" }
        androidx.compose.foundation.layout.Box(
            androidx.compose.ui.Modifier.background(tv.tellyport.ui.theme.TellyportColors.Surface)
        ) {
            ProfilePicker(app, profiles, onPick = {}, onCreateProfile = {})
        }
    }

    @Test
    @Config(qualifiers = PHONE_TALL)
    fun phoneWorldCityPicker() = capture("phone-world-city-picker") {
        WorldCityPickerScreen(onBack = {}, onSelectCity = {})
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
                    label = { androidx.compose.material3.Text("Mullvad account number") }
                )
            }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("focused-field").requestFocus()
        compose.onRoot().captureRoboImage("src/test/snapshots/images/text-field-focused.png")
    }

    @Composable
    private fun dashboard(state: TellyportUiState, nowEpochMs: Long = System.currentTimeMillis()) = DashboardScreen(
        state = state,
        nowEpochMs = nowEpochMs,
        onActivateProfile = {},
        onDisconnectAll = {},
        onCreateProfile = {},
        onEditProfile = {},
        onOpenSettings = {},
        onOpenSetup = {},
        onDismissBanner = {}
    )

    @Composable
    private fun settings(
        state: TellyportUiState,
        page: SettingsPage?,
        showDeveloperInfo: Boolean = false
    ) = SettingsScreen(
        state = state,
        page = page,
        versionCode = 123,
        initiallyShowDeveloperInfo = showDeveloperInfo,
        // Two months before the sample Tailscale sign-in ends, so it's no concern yet.
        nowEpochMs = Samples.TAILSCALE_KEY_EXPIRY - 60L * 24 * 60 * 60 * 1000,
        onBack = {},
        onRefresh = {},
        onOpenDeveloperOptions = {},
        onOpenAccessibilitySettings = {},
        onRequestLocationPermission = {},
        onRequestNotificationPermission = {},
        onRequestShizukuPermission = {},
        onOpenShizuku = {},
        onOpenTailscale = {},
        onUpdateAutoDisconnect = { _, _ -> },
        onToggleVerifyEgressCountry = {},
        onSignInEmbeddedTailscale = {},
        onSignOutEmbeddedTailscale = {},
        onTestTailscaleConnect = {},
        onTestTailscaleDisconnect = {},
        onResetDefaultProfiles = {},
        onDismissBanner = {}
    )

    @Test
    fun switchPanel() = capture("switch-panel") {
        WithRemote()
        OverLauncher {
            SwitchPanel(
                opening = Opening.Working,
                progress = ActivationProgress.InProgress("preset-ny", "Checking the VPN's country…", stage = ActivationStage.COUNTRY),
                onCancel = {}, onOpenTellyport = {}, onClose = {}
            )
        }
    }

    @Test
    fun switchPanelFailed() = capture("switch-panel-failed") {
        WithRemote()
        OverLauncher {
            SwitchPanel(
                opening = Opening.Failed("The VPN is in Canada, not United States, so the app wasn't opened."),
                progress = ActivationProgress.Idle,
                onCancel = {}, onOpenTellyport = {}, onClose = {}
            )
        }
    }

    @Test
    fun switchPanelOpenAnyway() = capture("switch-panel-open-anyway") {
        WithRemote()
        OverLauncher { FlaggedPanel() }
    }

    @Test
    @Config(qualifiers = PHONE)
    fun phoneSwitchPanelOpenAnyway() = capture("phone-switch-panel-open-anyway") {
        OverLauncher { FlaggedPanel() }
    }

    private val flaggedApp = tv.tellyport.vpn.OpenAnyway("preset-ny", "com.cbs.ott")
    private val flaggedMessage = "New York's VPN is flagged for streaming, so Paramount+ wasn't opened."

    @Composable
    private fun FlaggedPanel() = SwitchPanel(
        opening = Opening.Failed(flaggedMessage, flaggedApp),
        progress = ActivationProgress.Idle,
        onCancel = {}, onOpenTellyport = {}, onClose = {}
    )

    @Test
    fun dashboardOpenAnyway() = capture("dashboard-open-anyway") {
        dashboard(Samples.active().copy(
            activeSession = null,
            vpnState = tv.tellyport.vpn.VpnConnectionState(),
            mockLocationStatus = tv.tellyport.location.MockLocationStatus(),
            activationProgress = ActivationProgress.Warning("preset-ny", flaggedMessage, openAnyway = flaggedApp)
        ))
    }

    @Test
    @Config(qualifiers = PHONE)
    fun phoneSwitchPanel() = capture("phone-switch-panel") {
        OverLauncher {
            SwitchPanel(
                opening = Opening.Working,
                progress = ActivationProgress.InProgress("preset-ny", "Connecting Mullvad for New York…", stage = ActivationStage.VPN),
                onCancel = {}, onOpenTellyport = {}, onClose = {}
            )
        }
    }

    /** Out of touch mode, so a button is selected. */
    @Composable
    private fun WithRemote() {
        val inputMode = androidx.compose.ui.platform.LocalInputModeManager.current
        androidx.compose.runtime.LaunchedEffect(Unit) { inputMode.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard) }
    }

    /** Stands in for the launcher the panel is over. */
    @Composable
    private fun OverLauncher(content: @Composable () -> Unit) {
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF6B7A90))) { content() }
    }

    private fun capture(name: String, content: @Composable () -> Unit) {
        // Work a screen does off the main thread finishes before the capture, not sometimes after.
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(LocalWorkDispatcher provides kotlinx.coroutines.Dispatchers.Unconfined) {
                TellyportTheme { content() }
            }
        }
        compose.onRoot().captureRoboImage("src/test/snapshots/images/$name.png")
    }
}

private const val TV = "w960dp-h540dp-television-xhdpi"
private const val TV_TALL = "w960dp-h2400dp-television-xhdpi"
private const val PHONE_TALL = "w411dp-h1800dp-xxhdpi"
private const val PHONE = "w411dp-h914dp-xxhdpi"

/** Fake, obviously sample data: the preset profiles, two of them configured. */
internal object Samples {
    fun profiles() = ProfilePresets.defaultProfiles().map { profile ->
        when (profile.id) {
            "preset-london" -> profile.copy(vpnBackend = VpnBackend.MULLVAD, mullvadLocation = "gb-lon", mullvadProvider = "Example Hosting")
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
        mullvad = sampleMullvad(),
        mullvadRelays = sampleRelays(),
        builtInVpnAllowed = true,
        activeSession = ActiveVpnSession(profileId = "preset-london", vpnBackend = VpnBackend.MULLVAD, tunnelName = "gb-lon-wg-001", countryChecked = true, exit = VpnExit(ip = "203.0.113.5", city = "London", postcode = "EC1A", provider = "Example Hosting")),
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

    const val FRIENDS_NOW = 1_800_000_000_000L
    private const val DAY = 24 * 60 * 60 * 1000L

    fun withFriends(): TellyportUiState {
        val sam = tv.tellyport.data.FriendConnection("boston", "us-boston-1")
        val priya = tv.tellyport.data.FriendConnection("london", "gb-london-1")
        fun wireGuard(id: String, name: String, region: String, server: String) = tv.tellyport.data.RegionalProfile(
            id = id, name = name, regionCode = region, latitude = 0.0, longitude = 0.0,
            vpnBackend = VpnBackend.WIREGUARD,
            servers = listOf(tv.tellyport.data.WireGuardServer(server, "[Interface]"))
        )
        return active().copy(
            profiles = profiles() + wireGuard("boston", "Boston", "US", sam.name) + wireGuard("london", "London", "UK", priya.name),
            friends = listOf(
                tv.tellyport.data.Friend("1", "Sam", "Boston", tv.tellyport.data.InviteState.SETTING_UP, FRIENDS_NOW - 20 * DAY, connection = sam),
                tv.tellyport.data.Friend("2", "Priya", "London", tv.tellyport.data.InviteState.SETTING_UP, FRIENDS_NOW - 30 * DAY, connection = priya),
                tv.tellyport.data.Friend("3", "Alex", "Toronto", tv.tellyport.data.InviteState.INVITED, FRIENDS_NOW - 5 * DAY, "Waiting for a Raspberry Pi"),
                tv.tellyport.data.Friend("4", "Jo", "Dublin", tv.tellyport.data.InviteState.CANT_SHARE, FRIENDS_NOW - 5 * DAY, "CGNAT")
            ),
            friendChecks = mapOf(
                "1" to tv.tellyport.data.FriendCheck(sam, FRIENDS_NOW - DAY, city = "Boston", countryCode = "US"),
                "2" to tv.tellyport.data.FriendCheck(priya, FRIENDS_NOW - 6 * DAY, FRIENDS_NOW, FRIENDS_NOW - 4 * DAY, "London", "UK")
            )
        )
    }

    fun needsSetup() = TellyportUiState(profiles = ProfilePresets.defaultProfiles())

    /** When the sample Tailscale sign-in ends: Mar 2, 2027, 12:00 UTC. */
    const val TAILSCALE_KEY_EXPIRY = 1_803_988_800_000L

    fun tailscaleNeedsLogin() = tv.tellyport.vpn.EmbeddedTailscaleAuthState.NeedsLogin("https://login.tailscale.com/a/0123456789")

    /** Three exit nodes: one in a profile and offline, one Tailscale places, one it doesn't. */
    fun tailscaleLoggedIn() = tv.tellyport.vpn.EmbeddedTailscaleAuthState.LoggedIn(
        nodeName = "living-room-tv",
        tailnetName = "example.ts.net",
        exitNodes = listOf(
            tv.tellyport.vpn.TailscaleExitNode("n1", "nyc-exit", "US", "New York", online = false),
            tv.tellyport.vpn.TailscaleExitNode("n2", "sydney-relative", "AU", "Sydney", online = true),
            tv.tellyport.vpn.TailscaleExitNode("n3", "example-relative-pc", null, null, online = true)
        )
    )

    fun sampleMullvad() = tv.tellyport.data.MullvadDevice(
        accountNumber = "0000000000000000",
        deviceId = "example-device",
        deviceName = "Sample Otter",
        privateKey = "example-private-key",
        ipv4Address = "10.64.0.2/32"
    )

    /** A made-up server list in Mullvad's shape: three cities, two companies in London. */
    fun sampleRelays() = tv.tellyport.vpn.MullvadRelayList(
        relays = listOf(
            tv.tellyport.vpn.MullvadRelay("gb-lon-wg-001", "gb-lon", "Example Hosting", "key", "198.51.100.1"),
            tv.tellyport.vpn.MullvadRelay("gb-lon-wg-002", "gb-lon", "Example Hosting", "key", "198.51.100.2"),
            tv.tellyport.vpn.MullvadRelay("gb-lon-wg-003", "gb-lon", "Example Hosting", "key", "198.51.100.8", active = false),
            tv.tellyport.vpn.MullvadRelay("gb-lon-wg-101", "gb-lon", "Example Telecom", "key", "198.51.100.3"),
            tv.tellyport.vpn.MullvadRelay("gb-mnc-wg-001", "gb-mnc", "Example Telecom", "key", "198.51.100.4"),
            tv.tellyport.vpn.MullvadRelay("gb-glw-wg-001", "gb-glw", "Example Hosting", "key", "198.51.100.5"),
            tv.tellyport.vpn.MullvadRelay("us-nyc-wg-001", "us-nyc", "Example Hosting", "key", "198.51.100.6"),
            tv.tellyport.vpn.MullvadRelay("au-syd-wg-001", "au-syd", "Example Hosting", "key", "198.51.100.7")
        ),
        cities = listOf(
            tv.tellyport.vpn.MullvadCity("gb-lon", "London", "UK", 51.51, -0.12),
            tv.tellyport.vpn.MullvadCity("gb-mnc", "Manchester", "UK", 53.48, -2.24),
            tv.tellyport.vpn.MullvadCity("gb-glw", "Glasgow", "UK", 55.86, -4.25),
            tv.tellyport.vpn.MullvadCity("us-nyc", "New York, NY", "USA", 40.73, -73.99),
            tv.tellyport.vpn.MullvadCity("au-syd", "Sydney", "Australia", -33.87, 151.21)
        ),
        fetchedAtEpochMs = 1L
    )
}

private fun TellyportUiState.withTailscale(auth: tv.tellyport.vpn.EmbeddedTailscaleAuthState) = copy(
    builtInVpnAllowed = true,
    embeddedTailscaleStatus = tv.tellyport.vpn.EmbeddedTailscaleStatus(
        engineAvailable = true,
        vpnPermissionGranted = true,
        authState = auth,
        keyExpiryEpochMs = Samples.TAILSCALE_KEY_EXPIRY
    )
)

/** As in a release build, which includes Built-in Tailscale: signed out. */
private fun TellyportUiState.withBuiltInTailscale() = copy(
    embeddedTailscaleStatus = tv.tellyport.vpn.EmbeddedTailscaleStatus(
        authState = tv.tellyport.vpn.EmbeddedTailscaleAuthState.LoggedOut
    )
)
