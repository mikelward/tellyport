package tv.tellyport.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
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
class SetupScreenFocusTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun show(state: TellyportUiState) {
        composeRule.setContent {
            val inputMode = androidx.compose.ui.platform.LocalInputModeManager.current
            androidx.compose.runtime.LaunchedEffect(Unit) {
                // A TV driven by a remote is in keyboard mode; only then do buttons take focus.
                inputMode.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard)
            }
            TellyportTheme {
                SetupScreen(
                    state = state,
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
    fun whenSetUp_stepsFoldAway_untilAsked() {
        show(Samples.active())
        composeRule.onAllNodesWithText("Allow location").assertCountEquals(0)
        composeRule.onNodeWithText("Show steps").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Allow location").assertCountEquals(1)
    }

    @Test
    fun withoutBuiltInTailscale_itsCardIsLeftOut() {
        show(Samples.needsSetup())
        composeRule.onAllNodesWithText("Built-in Tailscale").assertCountEquals(0)
        composeRule.onAllNodesWithText("Not included in this build").assertCountEquals(0)
    }

    @Test
    fun withBuiltInTailscale_itsCardShows() {
        show(
            Samples.needsSetup().copy(
                embeddedTailscaleStatus = EmbeddedTailscaleStatus(authState = EmbeddedTailscaleAuthState.LoggedOut)
            )
        )
        composeRule.onAllNodesWithText("Built-in Tailscale").assertCountEquals(1)
    }

    @Test
    fun commandsHaveNoCopyButton() {
        show(Samples.needsSetup())
        composeRule.onAllNodesWithText("Copy").assertCountEquals(0)
    }
}
