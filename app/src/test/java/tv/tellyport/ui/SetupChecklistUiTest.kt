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
    fun vpnPage_showsSingleAllowVpnCardOnlyWhenNotAllowed() {
        var vpnRequests = 0
        var state by mutableStateOf(Samples.needsSetup())

        composeRule.setContent {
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
    }
}
