package tv.tellyport.ui

import androidx.compose.ui.test.junit4.createComposeRule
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
class ProfileEditorMullvadTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun aCompanyChosenForTheNearestCity_isSavedWithIt() {
        val saved = mutableListOf<RegionalProfile>()
        val london = Samples.profiles()[1].copy(vpnBackend = VpnBackend.MULLVAD, tunnelName = null, mullvadLocation = null)
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = london,
                    allProfiles = Samples.profiles(),
                    installedApps = Samples.apps(),
                    currentWgRemoteControlKey = "",
                    onSave = { profile, _ -> saved += profile },
                    onCancel = {},
                    setUpBackends = setOf(VpnBackend.MULLVAD),
                    mullvadSignedIn = true,
                    mullvadRelays = Samples.sampleRelays()
                )
            }
        }
        rule.onNodeWithText("Example Hosting (2)").performScrollTo().performClick()
        rule.onNodeWithText("Save").performClick()
        rule.waitForIdle()
        assertEquals("gb-lon", saved.single().mullvadLocation)
        assertEquals("Example Hosting", saved.single().mullvadProvider)
    }

    @Test
    fun aCompanyTheCityNoLongerHas_canBeCleared() {
        val saved = mutableListOf<RegionalProfile>()
        val london = Samples.profiles()[1].copy(
            vpnBackend = VpnBackend.MULLVAD, tunnelName = null,
            mullvadLocation = "gb-lon", mullvadProvider = "Gone Hosting"
        )
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = london,
                    allProfiles = Samples.profiles(),
                    installedApps = Samples.apps(),
                    currentWgRemoteControlKey = "",
                    onSave = { profile, _ -> saved += profile },
                    onCancel = {},
                    setUpBackends = setOf(VpnBackend.MULLVAD),
                    mullvadSignedIn = true,
                    mullvadRelays = Samples.sampleRelays()
                )
            }
        }
        rule.onNodeWithText("Gone Hosting (0)").performScrollTo()
        rule.onNodeWithText("Any").performScrollTo().performClick()
        rule.onNodeWithText("Save").performClick()
        rule.waitForIdle()
        assertEquals(null, saved.single().mullvadProvider)
    }
}
