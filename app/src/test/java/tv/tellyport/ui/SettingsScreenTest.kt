package tv.tellyport.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.ui.theme.TellyportTheme
import tv.tellyport.vpn.EmbeddedTailscaleAuthState
import tv.tellyport.vpn.EmbeddedTailscaleStatus

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val opened = mutableListOf<SettingsPage>()

    private fun show(
        state: TellyportUiState,
        page: SettingsPage? = SettingsPage.SETUP,
        focusTile: SettingsPage = SettingsPage.APPS,
        onAddMullvadProfile: () -> Unit = {},
        onToggleUseIpv6: (Boolean) -> Unit = {}
    ) {
        composeRule.setContent {
            val inputMode = androidx.compose.ui.platform.LocalInputModeManager.current
            androidx.compose.runtime.LaunchedEffect(Unit) {
                // A TV driven by a remote is in keyboard mode; only then do buttons take focus.
                inputMode.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard)
            }
            TellyportTheme {
                SettingsScreen(
                    state = state,
                    page = page,
                    onOpenPage = { opened += it },
                    focusTile = focusTile,
                    onBack = {},
                    onRefresh = {},
                    onOpenDeveloperOptions = {},
                    onOpenAccessibilitySettings = {},
                    onRequestLocationPermission = {},
                    onRequestNotificationPermission = {},
                    onRequestShizukuPermission = {},
                    onOpenShizuku = {},
                    onOpenTailscale = {},
                    onAddMullvadProfile = onAddMullvadProfile,
                    onToggleUseIpv6 = onToggleUseIpv6,
                    onUpdateAutoDisconnect = { _, _ -> },
                    onToggleVerifyEgressCountry = {},
                    onSignInEmbeddedTailscale = {},
                    onSignOutEmbeddedTailscale = {},
                    onTestTailscaleConnect = {},
                    onTestTailscaleDisconnect = {},
                    onResetDefaultProfiles = {},
                    onDismissBanner = {}
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun opensFocusedOnTheFirstUnfinishedStep() {
        show(Samples.needsSetup())
        composeRule.onNodeWithText("Developer options").assertIsFocused()
    }

    @Test
    fun skipsFinishedSteps() {
        val state = Samples.needsSetup().let {
            it.copy(permissionStatus = it.permissionStatus.copy(isMockLocationAppSelected = true))
        }
        show(state)
        // The first "Allow" is location's; mock location is done, so its button isn't shown.
        composeRule.onAllNodesWithText("Allow")[0].assertIsFocused()
    }

    @Test
    fun focusesNothingInTheChecklistWhenSetupIsDone() {
        show(Samples.active())
        composeRule.onNodeWithText("Back").assertIsNotFocused()
        composeRule.onAllNodesWithText("Allow").fetchSemanticsNodes().let { assert(it.isEmpty()) }
    }

    @Test
    fun theVpnStep_opensTheVpnPage() {
        show(Samples.needsSetup())
        composeRule.onNodeWithText("Set up").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf(SettingsPage.VPN), opened)
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun ipv6_isOffAtFirst_andTheRemoteTurnsItOn() {
        val asked = mutableListOf<Boolean>()
        show(Samples.active(), page = SettingsPage.VPN, onToggleUseIpv6 = { asked += it })
        val root = composeRule.onNode(androidx.compose.ui.test.isRoot())
        val focusedSwitch = androidx.compose.ui.test.isFocused() and androidx.compose.ui.test.hasText("Use IPv6")
        var presses = 0
        while (composeRule.onAllNodes(focusedSwitch).fetchSemanticsNodes().isEmpty() && presses++ < 40) {
            root.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionDown) }
            composeRule.waitForIdle()
        }
        composeRule.onNode(focusedSwitch).assertIsFocused()
        root.performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionCenter) }
        composeRule.waitForIdle()
        assertEquals(listOf(true), asked)
    }

    @Test
    fun tilesShowWhatEachSettingIs_andOpenItsPage() {
        val state = Samples.active()
        show(
            state.copy(
                verifyEgressCountry = true,
                autoDisconnectSettings = state.autoDisconnectSettings.copy(
                    enabled = true,
                    gracePeriodSeconds = 120,
                    whenAppCloses = false
                )
            ),
            page = null
        )
        composeRule.onNodeWithText("Home (2 min)", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Check country", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Mullvad", useUnmergedTree = true).assertExists()
        SettingsPage.entries.forEach { page ->
            composeRule.onNodeWithText(context.getString(page.title)).performSemanticsAction(SemanticsActions.OnClick)
        }
        assertEquals(SettingsPage.entries, opened)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w960dp-h540dp-xhdpi")
    fun onATv_everyTileIsOnScreen() {
        show(Samples.active(), page = null)
        SettingsPage.entries.forEach { page ->
            composeRule.onNodeWithText(context.getString(page.title)).assertIsDisplayed()
        }
        listOf("New York", "London", "Sydney").forEach {
            composeRule.onNodeWithText(it, useUnmergedTree = true).assertIsDisplayed()
        }
    }

    @Test
    fun turningOffTile_showsEverySettingRow() {
        val state = Samples.active()
        var settings by mutableStateOf(
            state.autoDisconnectSettings.copy(enabled = false, whenAppCloses = false, whenUnmappedAppOpens = false)
        )
        composeRule.setContent {
            TellyportTheme { SettingsTiles(state.copy(autoDisconnectSettings = settings), 1, SettingsPage.APPS) {} }
        }
        composeRule.onAllNodesWithText("Another app", useUnmergedTree = true).assertCountEquals(0)
        composeRule.onNodeWithText("Home screen", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("App closes", useUnmergedTree = true).assertExists()
        settings = settings.copy(enabled = true, gracePeriodSeconds = 60, whenAppCloses = true, whenUnmappedAppOpens = true)
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Another app", useUnmergedTree = true).assertCountEquals(0)
        composeRule.onNodeWithText("Home (1 min)", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("App closes", useUnmergedTree = true).assertExists()
    }

    @Test
    fun turningOnTile_showsEverySettingRow() {
        var state by mutableStateOf(
            Samples.active().copy(
                verifyEgressCountry = true,
                useLocalConnectionInRightCountry = true,
                blockOnFailedCountryCheck = false,
                skipReputationPolicy = tv.tellyport.data.IpSkipPolicy.RED,
                skipStreamingPolicy = tv.tellyport.data.IpSkipPolicy.OFF,
                ipApiIsKeyConfigured = false,
                closeIncompatibleAppsOnSwitch = true,
                requestLocationAfterConnect = false,
                setTimeZoneWithShizuku = true
            )
        )
        composeRule.setContent {
            TellyportTheme { SettingsTiles(state, 1, SettingsPage.APPS) {} }
        }
        listOf(
            "Check country",
            "Same country",
            "Block if check fails",
            "Reputation: Red",
            "Streaming flags",
            "ipapi.is key",
            "Close other apps",
            "Request location",
            "Set time zone"
        ).forEach { label ->
            composeRule.onNodeWithText(label, useUnmergedTree = true).assertExists()
        }
        state = state.copy(verifyEgressCountry = false)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Check country", useUnmergedTree = true).assertExists()
        composeRule.onAllNodesWithText("Same country", useUnmergedTree = true).assertCountEquals(0)
        composeRule.onNodeWithText("Close other apps", useUnmergedTree = true).assertExists()
    }

    @Test
    fun vpnAccountsTile_showsEveryProviderAndIpv6() {
        val state = Samples.active().copy(
            embeddedTailscaleStatus = EmbeddedTailscaleStatus(authState = Samples.tailscaleLoggedIn())
        )
        composeRule.setContent {
            TellyportTheme { SettingsTiles(state, 1, SettingsPage.APPS) {} }
        }
        listOf("Mullvad", "NordVPN", "Tailscale", "WireGuard", "Use IPv6").forEach { label ->
            composeRule.onNodeWithText(label, useUnmergedTree = true).assertExists()
        }
    }

    @Test
    fun friendsTile_showsEachFriendAndOverflowCount() {
        val friends = listOf("Alice", "Bob", "Carol", "Dave", "Eve").map { name ->
            tv.tellyport.data.Friend(name = name)
        }
        composeRule.setContent {
            TellyportTheme { SettingsTiles(Samples.active().copy(friends = friends), 1, SettingsPage.APPS) {} }
        }
        listOf("Alice", "Bob", "Carol", "+2 more").forEach { label ->
            composeRule.onNodeWithText(label, useUnmergedTree = true).assertExists()
        }
        composeRule.onAllNodesWithText("Dave", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun mainScreenPhoneSetupAndAboutTiles_showCompactStatusRows() {
        val state = Samples.active().copy(cloudSyncAvailable = true)
        composeRule.setContent {
            TellyportTheme { SettingsTiles(state, 256, SettingsPage.APPS) {} }
        }
        listOf(
            "Open apps on tap",
            "Reputation",
            "Sync settings",
            "VPN sign-ins",
            "Mock GPS",
            "Version 256",
            "Check for updates"
        ).forEach { label ->
            composeRule.onNodeWithText(label, useUnmergedTree = true).assertExists()
        }
        composeRule.onAllNodesWithText("Auto-switch", useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("Another app", useUnmergedTree = true).assertCountEquals(0)
    }

    private fun showTurningOff(autoSwitch: Boolean) {
        val state = Samples.active()
        show(
            state.copy(permissionStatus = state.permissionStatus.copy(isAccessibilityEnabled = autoSwitch)),
            SettingsPage.TURNING_OFF
        )
    }

    @Test
    fun turningOff_withAccessibilityDisabled_hidesAnotherAppAndSaysTellypad() {
        showTurningOff(autoSwitch = false)
        composeRule.onAllNodesWithText("Turn off when opening another app").assertCountEquals(0)
        composeRule.onAllNodesWithText("Tellypad", substring = true).assertCountEquals(1)
    }

    @Test
    fun turningOff_evenIfLegacyFlagTrue_staysConsistentWhileAccessibilityDisabled() {
        showTurningOff(autoSwitch = true)
        composeRule.onAllNodesWithText("Turn off when opening another app").assertCountEquals(0)
        composeRule.onAllNodesWithText("Tellypad", substring = true).assertCountEquals(1)
    }

    @Test
    fun turningOff_withoutShizuku_disablesCloseAppToggleWithInstallPrompt() {
        val state = Samples.active().copy(
            shizukuStatus = tv.tellyport.shizuku.ShizukuStatus(
                isInstalled = false,
                isBinderAlive = false,
                isPermissionGranted = false
            )
        )
        show(state, SettingsPage.TURNING_OFF)
        composeRule.onNodeWithText("Install Shizuku to enable this feature").assertExists()
    }

    @Test
    fun backOnTheTiles_thePageJustClosedHasFocus() {
        show(Samples.active(), page = null, focusTile = SettingsPage.PHONE)
        composeRule.onNodeWithText("Phone and backup").assertIsFocused()
    }

    @Test
    fun withoutBuiltInTailscale_itsCardIsLeftOut() {
        show(Samples.needsSetup(), SettingsPage.VPN)
        composeRule.onAllNodesWithText("Built-in Tailscale").assertCountEquals(0)
        composeRule.onAllNodesWithText("Not included in this build").assertCountEquals(0)
    }

    @Test
    fun withBuiltInTailscale_itsCardShows() {
        show(
            Samples.needsSetup().copy(
                embeddedTailscaleStatus = EmbeddedTailscaleStatus(authState = EmbeddedTailscaleAuthState.LoggedOut)
            ),
            SettingsPage.VPN
        )
        composeRule.onAllNodesWithText("Built-in Tailscale").assertCountEquals(1)
    }

    @Test
    fun commandsHaveNoCopyButton() {
        show(Samples.needsSetup())
        composeRule.onAllNodesWithText("Copy").assertCountEquals(0)
    }

    @Test
    fun signedInToMullvad_offersAddProfile() {
        var added = 0
        show(
            state = Samples.active().copy(
                profiles = emptyList(),
                embeddedTailscaleStatus = EmbeddedTailscaleStatus(authState = EmbeddedTailscaleAuthState.Unavailable)
            ),
            page = SettingsPage.VPN,
            onAddMullvadProfile = { added++ }
        )
        composeRule.onNodeWithText("Add profile").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, added)
    }

    @Test
    fun aboutPage_offersGetTellypadLink() {
        var openedTellypad = 0
        composeRule.setContent {
            TellyportTheme {
                SettingsScreen(
                    state = Samples.active(),
                    page = SettingsPage.ABOUT,
                    onOpenPage = {},
                    focusTile = SettingsPage.ABOUT,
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
                    onGetTellypad = { openedTellypad++ },
                    onSignInEmbeddedTailscale = {},
                    onSignOutEmbeddedTailscale = {},
                    onTestTailscaleConnect = {},
                    onTestTailscaleDisconnect = {},
                    onResetDefaultProfiles = {},
                    onDismissBanner = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Get Tellypad").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, openedTellypad)
    }

    @Test
    fun phonePage_showsCloudSyncSignInWhenAvailableAndInvokesCallback() {
        var signIns = 0
        composeRule.setContent {
            TellyportTheme {
                SettingsScreen(
                    state = Samples.active().copy(cloudSyncAvailable = true),
                    page = SettingsPage.PHONE,
                    onOpenPage = {},
                    focusTile = SettingsPage.PHONE,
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
                    onDismissBanner = {},
                    onSignInCloudSync = { signIns++ }
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Sign in with Google").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, signIns)
    }

    @Test
    fun phonePage_signedInCloudSyncShowsActionsAndOptInVpnSecretsToggle() {
        var syncedNow = 0
        var signedOut = 0
        var toggledSecrets: Boolean? = null
        var gap by androidx.compose.runtime.mutableStateOf<tv.tellyport.data.VpnSyncGap?>(
            tv.tellyport.data.VpnSyncGap.TURN_ON_HERE
        )
        composeRule.setContent {
            TellyportTheme {
                SettingsScreen(
                    state = Samples.active().copy(
                        cloudSyncAvailable = true,
                        cloudSyncUser = tv.tellyport.data.SyncUser("uid-1", "alex@example.com"),
                        cloudSyncStatus = tv.tellyport.data.SyncStatus.Synced(1_000L),
                        syncVpnSecrets = false,
                        vpnSyncGap = gap
                    ),
                    page = SettingsPage.PHONE,
                    onOpenPage = {},
                    focusTile = SettingsPage.PHONE,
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
                    onDismissBanner = {},
                    onSyncCloudNow = { syncedNow++ },
                    onSignOutCloudSync = { signedOut++ },
                    onToggleSyncVpnSecrets = { toggledSecrets = it }
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Signed in as alex@example.com").assertExists()
        composeRule.onNodeWithText("Sync now").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Sign out").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Sync VPN sign-ins").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, syncedNow)
        assertEquals(1, signedOut)
        assertEquals(true, toggledSecrets)
        composeRule.onNodeWithText("from another device, turn this on", substring = true).assertExists()
        gap = tv.tellyport.data.VpnSyncGap.OTHER_DEVICE
        composeRule.waitForIdle()
        composeRule.onNodeWithText("update Tellyport there", substring = true).assertExists()
        gap = null
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Some profiles need a VPN config", substring = true).assertDoesNotExist()
    }

    @Test
    fun phonePage_asksOnceAboutSyncingVpnSignIns_startingOnYes() {
        val answers = mutableListOf<Boolean>()
        composeRule.setContent {
            TellyportTheme {
                SettingsScreen(
                    state = Samples.active().copy(
                        cloudSyncAvailable = true,
                        cloudSyncUser = tv.tellyport.data.SyncUser("uid-1", "alex@example.com"),
                        cloudSyncStatus = tv.tellyport.data.SyncStatus.Synced(1_000L),
                        syncVpnSecrets = false,
                        vpnSyncAnswered = false
                    ),
                    page = SettingsPage.PHONE,
                    onOpenPage = {},
                    focusTile = SettingsPage.PHONE,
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
                    onDismissBanner = {},
                    onAnswerVpnSync = { answers += it }
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Sync VPN sign-ins too?").assertExists()
        composeRule.onNodeWithText("Yes").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(true), answers)
        composeRule.onNodeWithText("Sync VPN sign-ins too?").assertDoesNotExist()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
    fun phoneVpnAndBackupPages_showUploadConfigFileInsteadOfQrCode() {
        var uploadClicks = 0
        var saveBackupClicks = 0
        var restoreBackupClicks = 0
        var chosenConfig: tv.tellyport.phone.WireGuardConfigFile? = null
        val unmatched = tv.tellyport.phone.WireGuardConfigFile("custom.conf", "[Interface]\n")
        var currentPage by androidx.compose.runtime.mutableStateOf(SettingsPage.VPN)
        composeRule.setContent {
            TellyportTheme {
                SettingsScreen(
                    state = Samples.active().copy(
                        receivedPhoneConfigs = listOf(unmatched),
                        pendingPhoneBackup = PendingPhoneBackup(
                            rawJson = "{}",
                            profileCount = 2,
                            fromFile = true,
                            deletedWireGuardProfileCount = 1
                        )
                    ),
                    page = currentPage,
                    onOpenPage = {},
                    focusTile = currentPage,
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
                    onDismissBanner = {},
                    onUploadConfigFiles = { uploadClicks++ },
                    onSaveBackup = { saveBackupClicks++ },
                    onRestoreBackup = { restoreBackupClicks++ },
                    onUseReceivedPhoneConfigInProfile = { chosenConfig = it }
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Upload config file").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, uploadClicks)
        composeRule.onNodeWithText("custom").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(unmatched, chosenConfig)

        currentPage = SettingsPage.PHONE
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Send from your phone").assertDoesNotExist()
        composeRule.onNodeWithText("WireGuard configs").assertExists()
        composeRule.onNodeWithText("Upload config file").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(2, uploadClicks)
        composeRule.onNodeWithText("Save backup").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Restore backup").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, saveBackupClicks)
        assertEquals(1, restoreBackupClicks)
        composeRule.onNodeWithText("Backup has 2 profiles. They replace your current profiles.").assertExists()
        composeRule.onNodeWithText("1 WireGuard profile isn't in this backup; its configs will be deleted.").assertExists()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvPhonePage_keepsSendFromYourPhoneQrFlow() {
        var startedPhone = 0
        composeRule.setContent {
            TellyportTheme {
                SettingsScreen(
                    state = Samples.active(),
                    page = SettingsPage.PHONE,
                    onOpenPage = {},
                    focusTile = SettingsPage.PHONE,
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
                    onDismissBanner = {},
                    onStartPhoneEntry = { startedPhone++ }
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Upload config file").assertDoesNotExist()
        composeRule.onNodeWithText("Save backup").assertDoesNotExist()
        composeRule.onNodeWithText("Restore backup").assertDoesNotExist()
        composeRule.onNodeWithText("Send from phone").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, startedPhone)
    }

    @Test
    fun countryCheckPage_showsAndTogglesSkipInSameCountry() {
        var verify by mutableStateOf(true)
        var toggledTo: Boolean? = null
        composeRule.setContent {
            TellyportTheme {
                SettingsScreen(
                    state = Samples.active().copy(
                        verifyEgressCountry = verify,
                        useLocalConnectionInRightCountry = true
                    ),
                    page = SettingsPage.COUNTRY_CHECK,
                    onOpenPage = {},
                    focusTile = SettingsPage.COUNTRY_CHECK,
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
                    onToggleVerifyEgressCountry = { verify = it },
                    onToggleUseLocalConnectionInRightCountry = { toggledTo = it },
                    onSignInEmbeddedTailscale = {},
                    onSignOutEmbeddedTailscale = {},
                    onTestTailscaleConnect = {},
                    onTestTailscaleDisconnect = {},
                    onResetDefaultProfiles = {},
                    onDismissBanner = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Skip in same country").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(false, toggledTo)

        verify = false
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Skip in same country").assertDoesNotExist()
    }

    @Test
    fun countryCheckPage_togglesCloseIncompatibleAppsEvenWhenCountryCheckIsOff() {
        var toggledTo: Boolean? = null
        composeRule.setContent {
            TellyportTheme {
                SettingsScreen(
                    state = Samples.active().copy(
                        verifyEgressCountry = false,
                        closeIncompatibleAppsOnSwitch = false
                    ),
                    page = SettingsPage.COUNTRY_CHECK,
                    onOpenPage = {},
                    focusTile = SettingsPage.COUNTRY_CHECK,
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
                    onToggleCloseIncompatibleAppsOnSwitch = { toggledTo = it },
                    onSignInEmbeddedTailscale = {},
                    onSignOutEmbeddedTailscale = {},
                    onTestTailscaleConnect = {},
                    onTestTailscaleDisconnect = {},
                    onResetDefaultProfiles = {},
                    onDismissBanner = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Close other countries' apps when switching")
            .performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(true, toggledTo)
    }

    @Test
    fun phonePage_deleteCloudDataRequiresConfirmationBeforeDeleting() {
        var deleteCalls = 0
        composeRule.setContent {
            TellyportTheme {
                SettingsScreen(
                    state = Samples.active().copy(
                        cloudSyncAvailable = true,
                        cloudSyncUser = tv.tellyport.data.SyncUser("uid-1", "alex@example.com"),
                        cloudSyncStatus = tv.tellyport.data.SyncStatus.Synced(1_000L),
                        vpnSyncAnswered = true
                    ),
                    page = SettingsPage.PHONE,
                    onOpenPage = {},
                    focusTile = SettingsPage.PHONE,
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
                    onDismissBanner = {},
                    onDeleteCloudAccount = { deleteCalls++ }
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Delete cloud data").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(0, deleteCalls)
        composeRule.onNodeWithText("Delete cloud data and account?").assertExists()
        composeRule.onNodeWithText("Delete cloud data and account?").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, deleteCalls)
    }
}
