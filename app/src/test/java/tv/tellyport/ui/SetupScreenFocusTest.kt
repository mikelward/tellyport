package tv.tellyport.ui

import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SetupScreenFocusTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun show(state: TellyportUiState) {
        composeRule.setContent {
            TellyportTheme {
                SetupScreen(
                    state = state,
                    onBack = {},
                    onRefresh = {},
                    onOpenDeveloperOptions = {},
                    onOpenAccessibilitySettings = {},
                    onCopyCommand = { _, _ -> },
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
                    onExportProfilesBackup = {},
                    onImportProfilesBackup = {},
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
}
