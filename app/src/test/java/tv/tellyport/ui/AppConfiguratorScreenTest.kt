package tv.tellyport.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-xhdpi")
class AppConfiguratorScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleState(): TellyportUiState = TellyportUiState(
        installedApps = listOf(
            InstalledTvApp(label = "5", packageName = "com.channel5.my5"),
            InstalledTvApp(label = "BBC iPlayer", packageName = "com.nvidia.bbciplayer")
        ),
        profiles = listOf(
            RegionalProfile(
                id = "uk-1",
                name = "UK London",
                regionCode = "GB",
                latitude = 51.5074,
                longitude = -0.1278,
                vpnBackend = VpnBackend.WG_TUNNEL,
                tunnelName = "uk-exit"
            )
        ),
        bannerMessage = "Refreshed 23 installed apps."
    )

    @Test
    fun wideTvLayout_omitsRedundantAppHeaderAndShowsProfileOptions() {
        composeRule.setContent {
            TellyportTheme {
                Box(modifier = Modifier.size(width = 960.dp, height = 540.dp)) {
                    AppConfiguratorScreen(
                        state = sampleState(),
                        onBack = {},
                        onRefreshApps = {},
                        onAssignAppToProfile = { _, _, _ -> },
                        onEditProfile = {},
                        onCreateProfile = {},
                        onDismissBanner = {}
                    )
                }
            }
        }

        // Package name appears only in the left app list, not duplicated in a right-pane header card.
        composeRule.onAllNodesWithText("com.channel5.my5").assertCountEquals(1)
        composeRule.onNodeWithText("Profile for 5").assertIsDisplayed()

        // Both Direct and configured profile options fit visibly even when the banner is shown.
        composeRule.onNodeWithText("Direct / No VPN (Unmapped)").assertIsDisplayed()
        composeRule.onNodeWithText("UK London").assertIsDisplayed()

        // Only the top-bar New Profile button is rendered when profiles exist and the app is unmapped.
        composeRule.onAllNodesWithText("New Profile").assertCountEquals(1)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w380dp-h800dp-xhdpi")
    fun compactLayout_keepsSelectedAppHeaderWhenPickerIsOpen() {
        composeRule.setContent {
            TellyportTheme {
                Box(modifier = Modifier.size(width = 380.dp, height = 800.dp)) {
                    AppConfiguratorScreen(
                        state = sampleState().copy(bannerMessage = null),
                        onBack = {},
                        onRefreshApps = {},
                        onAssignAppToProfile = { _, _, _ -> },
                        onEditProfile = {},
                        onCreateProfile = {},
                        onDismissBanner = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("com.channel5.my5").performSemanticsAction(SemanticsActions.OnClick)

        // In single-pane compact mode the app list is hidden, so the selected app header is shown.
        composeRule.onNodeWithText("com.channel5.my5").assertIsDisplayed()
        composeRule.onNodeWithText("Connection Profile / VPN / Country").assertIsDisplayed()
        composeRule.onNodeWithText("UK London").assertIsDisplayed()
    }
}
