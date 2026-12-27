package tv.tellyport.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ProfileEditorWifiTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun wifiNeedsANetwork_andSavesTheOnePicked() {
        val saved = mutableListOf<RegionalProfile>()
        val london = Samples.profiles()[1].copy(vpnBackend = VpnBackend.SOCKS_WRAPPER, tunnelName = "gb-lon-socks")
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = london,
                    allProfiles = Samples.profiles(),
                    installedApps = Samples.apps(),
                    onSave = { profile -> saved += profile },
                    onCancel = {},
                    savedWifiNetworks = listOf("Example Home", "Example UK")
                )
            }
        }
        rule.onNodeWithText("Wi-Fi network").performScrollTo().performClick()
        rule.onAllNodesWithText("Save").onFirst().performClick()
        rule.waitForIdle()
        // The tunnel's name isn't taken for a network's.
        assertEquals(emptyList<RegionalProfile>(), saved)
        rule.onAllNodesWithText("Choose a Wi-Fi network.").onFirst().assertExists()

        rule.onNodeWithText("Example UK").performScrollTo().performClick()
        rule.onAllNodesWithText("Save").onFirst().performClick()
        rule.waitForIdle()

        // Existing per-backend settings (like Mullvad's city) are retained if the user switches back.
        assertEquals(
            listOf(london.copy(vpnBackend = VpnBackend.WIFI, tunnelName = "Example UK")),
            saved
        )
    }
}
