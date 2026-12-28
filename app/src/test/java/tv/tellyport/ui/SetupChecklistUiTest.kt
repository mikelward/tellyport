package tv.tellyport.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.ui.theme.TellyportTheme
import tv.tellyport.vpn.EmbeddedTailscaleAuthState
import tv.tellyport.vpn.EmbeddedTailscaleStatus

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h2400dp-xhdpi")
class SetupChecklistUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun setupPage_showsAllowVpnBeforeSetUpVpn_requestsPermissionAndAdvancesFocus() {
        var vpnRequests = 0
        val readyForAllowVpn = Samples.needsSetup().let {
            it.copy(
                permissionStatus = it.permissionStatus.copy(
                    isMockLocationAppSelected = true,
                    hasFineLocationPermission = true,
                    hasNotificationPermission = true
                )
            )
        }
        var state by mutableStateOf(readyForAllowVpn)

        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
            TellyportTheme {
                SettingsScreen(
                    state = state,
                    page = SettingsPage.SETUP,
                    onBack = {},
                    onRefresh = {},
                    onOpenDeveloperOptions = {},
                    onOpenAccessibilitySettings = {},
                    onRequestLocationPermission = {},
                    onRequestNotificationPermission = {},
                    onRequestVpnPermission = {
                        vpnRequests += 1
                        state = state.copy(builtInVpnAllowed = true)
                    },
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
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Allow VPN").assertIsDisplayed()
        composeRule.onNodeWithText("Set up a VPN").assertIsDisplayed()
        composeRule.onNodeWithText("Allow").assertIsFocused()

        composeRule.onNodeWithText("Allow").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(1, vpnRequests)
        composeRule.onAllNodesWithText("Allow").assertCountEquals(0)
        composeRule.onNodeWithText("Set up").assertIsFocused()
    }

    @Test
    fun setupPage_backgroundStepCompletion_doesNotPullFocusAway() {
        val readyForAllowVpn = Samples.needsSetup().let {
            it.copy(
                permissionStatus = it.permissionStatus.copy(
                    isMockLocationAppSelected = true,
                    hasFineLocationPermission = true,
                    hasNotificationPermission = true
                )
            )
        }
        var state by mutableStateOf(readyForAllowVpn)

        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
            TellyportTheme {
                SettingsScreen(
                    state = state,
                    page = SettingsPage.SETUP,
                    onBack = {},
                    onRefresh = {},
                    onOpenDeveloperOptions = {},
                    onOpenAccessibilitySettings = {},
                    onRequestLocationPermission = {},
                    onRequestNotificationPermission = {},
                    onRequestVpnPermission = {},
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
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Back").performSemanticsAction(SemanticsActions.RequestFocus)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Back").assertIsFocused()

        // Completing an earlier step without clicking its button must not steal focus from Back.
        state = state.copy(builtInVpnAllowed = true)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Back").assertIsFocused()
    }

    @Test
    fun vpnPage_showsSingleAllowVpnCardOnlyWhenNotAllowed_andTransfersFocus() {
        var vpnRequests = 0
        var state by mutableStateOf(Samples.needsSetup())

        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
            TellyportTheme {
                SettingsScreen(
                    state = state,
                    page = SettingsPage.VPN,
                    onBack = {},
                    onRefresh = {},
                    onOpenDeveloperOptions = {},
                    onOpenAccessibilitySettings = {},
                    onRequestLocationPermission = {},
                    onRequestNotificationPermission = {},
                    onRequestVpnPermission = {
                        vpnRequests += 1
                        state = state.copy(builtInVpnAllowed = true)
                    },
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
            }
        }
        composeRule.waitForIdle()

        // Title + button inside the single top card (2 nodes total), never repeated on provider cards.
        composeRule.onAllNodesWithText("Allow VPN").assertCountEquals(2)
        composeRule.onAllNodesWithText("Allow VPN")[1].performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(1, vpnRequests)
        composeRule.onAllNodesWithText("Allow VPN").assertCountEquals(0)
        // Focus transfers cleanly to Mullvad's first action button when the Allow VPN card disappears.
        composeRule.onAllNodesWithText("Sign in").onFirst().assertIsFocused()
    }

    @Test
    fun vpnPage_showsAllowVpnCard_whenEmbeddedTailscaleReportsRevokedPermission() {
        val revoked = Samples.active().copy(
            builtInVpnAllowed = true,
            embeddedTailscaleStatus = EmbeddedTailscaleStatus(
                engineAvailable = true,
                vpnPermissionGranted = false,
                authState = EmbeddedTailscaleAuthState.LoggedOut
            )
        )

        composeRule.setContent {
            TellyportTheme {
                SettingsScreen(
                    state = revoked,
                    page = SettingsPage.VPN,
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
            }
        }
        composeRule.waitForIdle()

        composeRule.onAllNodesWithText("Allow VPN").assertCountEquals(2)
    }

    @Test
    fun setupPage_withCloudSyncAvailable_asksToSignInBeforeVpnSteps_andAdvancesFocusOnSkip() {
        var signInClicks = 0
        var dismissClicks = 0
        val readyForSync = Samples.needsSetup().let {
            it.copy(
                cloudSyncAvailable = true,
                permissionStatus = it.permissionStatus.copy(
                    isMockLocationAppSelected = true,
                    hasFineLocationPermission = true,
                    hasNotificationPermission = true
                )
            )
        }
        var state by mutableStateOf(readyForSync)

        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
            TellyportTheme {
                SettingsScreen(
                    state = state,
                    page = SettingsPage.SETUP,
                    onBack = {},
                    onRefresh = {},
                    onOpenDeveloperOptions = {},
                    onOpenAccessibilitySettings = {},
                    onRequestLocationPermission = {},
                    onRequestNotificationPermission = {},
                    onRequestVpnPermission = {},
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
                    onSignInCloudSync = { signInClicks += 1 },
                    onDismissCloudSyncSetup = {
                        dismissClicks += 1
                        state = state.copy(cloudSyncSetupDismissed = true)
                    }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Sign in to sync").assertIsDisplayed()
        composeRule.onNodeWithText("Sign in with Google").assertIsFocused()
        composeRule.onAllNodesWithText("Allow VPN").assertCountEquals(0)
        composeRule.onAllNodesWithText("Set up a VPN").assertCountEquals(0)

        composeRule.onNodeWithText("Sign in with Google").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, signInClicks)

        composeRule.onNodeWithText("Set up without syncing").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(1, dismissClicks)
        composeRule.onAllNodesWithText("Sign in to sync").assertCountEquals(0)
        composeRule.onNodeWithText("Allow VPN").assertIsDisplayed()
        composeRule.onNodeWithText("Set up a VPN").assertIsDisplayed()
        composeRule.onNodeWithText("Allow").assertIsFocused()
    }

    @Test
    fun setupPage_afterSyncingWireGuardProfiles_offersSyncVpnConfigsButton() {
        var secretsEnabled = false
        val london = tv.tellyport.data.ProfilePresets.defaultProfiles()[1]
        val syncedWireGuard = Samples.needsSetup().let {
            it.copy(
                cloudSyncAvailable = true,
                cloudSyncUser = tv.tellyport.data.SyncUser("uid-1", "alex@example.com"),
                cloudSyncStatus = tv.tellyport.data.SyncStatus.Synced(1_000L),
                builtInVpnAllowed = true,
                profiles = listOf(london.copy(vpnBackend = tv.tellyport.data.VpnBackend.WIREGUARD, servers = emptyList())),
                permissionStatus = it.permissionStatus.copy(
                    isMockLocationAppSelected = true,
                    hasFineLocationPermission = true,
                    hasNotificationPermission = true
                )
            )
        }

        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
            TellyportTheme {
                SettingsScreen(
                    state = syncedWireGuard,
                    page = SettingsPage.SETUP,
                    onBack = {},
                    onRefresh = {},
                    onOpenDeveloperOptions = {},
                    onOpenAccessibilitySettings = {},
                    onRequestLocationPermission = {},
                    onRequestNotificationPermission = {},
                    onRequestVpnPermission = {},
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
                    onToggleSyncVpnSecrets = { secretsEnabled = it }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Sign in to sync").assertIsDisplayed()
        composeRule.onNodeWithText("Sync VPN sign-ins").assertIsDisplayed().assertIsFocused()
        composeRule.onNodeWithText("Sync VPN sign-ins").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(true, secretsEnabled)
    }

    @Test
    fun setupPage_withMixedNoneAndWireGuardProfiles_keepsSyncVpnConfigsActionVisible() {
        var secretsEnabled = false
        val newYork = tv.tellyport.data.ProfilePresets.defaultProfiles()[0]
        val london = tv.tellyport.data.ProfilePresets.defaultProfiles()[1]
        val mixed = Samples.needsSetup().let {
            it.copy(
                cloudSyncAvailable = true,
                cloudSyncUser = tv.tellyport.data.SyncUser("uid-1", "alex@example.com"),
                cloudSyncStatus = tv.tellyport.data.SyncStatus.Synced(1_000L),
                builtInVpnAllowed = true,
                profiles = listOf(
                    newYork.copy(vpnBackend = tv.tellyport.data.VpnBackend.NONE),
                    london.copy(vpnBackend = tv.tellyport.data.VpnBackend.WIREGUARD, servers = emptyList())
                ),
                permissionStatus = it.permissionStatus.copy(
                    isMockLocationAppSelected = true,
                    hasFineLocationPermission = true,
                    hasNotificationPermission = true
                )
            )
        }

        composeRule.setContent {
            TellyportTheme {
                SettingsScreen(
                    state = mixed,
                    page = SettingsPage.SETUP,
                    onBack = {},
                    onRefresh = {},
                    onOpenDeveloperOptions = {},
                    onOpenAccessibilitySettings = {},
                    onRequestLocationPermission = {},
                    onRequestNotificationPermission = {},
                    onRequestVpnPermission = {},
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
                    onToggleSyncVpnSecrets = { secretsEnabled = it }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Sync VPN sign-ins").assertIsDisplayed()
        composeRule.onNodeWithText("Sync VPN sign-ins").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(true, secretsEnabled)
    }
}
