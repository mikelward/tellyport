package tv.tellyport.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.RegionalProfile
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class ProfileEditorIconTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun choosingPresetIcon_savesIt_andChoosingDefaultFlag_clearsIt() {
        val saved = mutableListOf<RegionalProfile>()
        val london = Samples.profiles()[1]
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = london,
                    allProfiles = Samples.profiles(),
                    installedApps = Samples.apps(),
                    onSave = { saved += it },
                    onCancel = {}
                )
            }
        }

        rule.onNodeWithText("🏠").performScrollTo().performClick()
        rule.onAllNodesWithText("Save").onFirst().performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals("🏠", saved.last().icon)

        rule.onNodeWithText("🇬🇧 Flag").performScrollTo().performClick()
        rule.onAllNodesWithText("Save").onFirst().performScrollTo().performClick()
        rule.waitForIdle()
        assertNull(saved.last().icon)
    }

    @Test
    fun typingCustomEmoji_savesNormalizedIcon() {
        val saved = mutableListOf<RegionalProfile>()
        val london = Samples.profiles()[1]
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = london,
                    allProfiles = Samples.profiles(),
                    installedApps = Samples.apps(),
                    onSave = { saved += it },
                    onCancel = {}
                )
            }
        }

        rule.onNodeWithText("Icon").performScrollTo().performTextReplacement(" 🏴󠁧󠁢󠁳󠁣󠁴󠁿 ")
        rule.onAllNodesWithText("Save").onFirst().performClick()
        rule.waitForIdle()
        assertEquals("🏴󠁧󠁢󠁳󠁣󠁴󠁿", saved.single().icon)
    }

    @Test
    fun dashboardCard_showsCustomIconWhenSet_andCountryFlagByDefault() {
        val custom = Samples.profiles()[1].copy(icon = "⚽")
        val defaultFlag = Samples.profiles()[0].copy(icon = null)
        rule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = TellyportUiState(profiles = listOf(defaultFlag, custom)),
                    onActivateProfile = {},
                    onDisconnectAll = {},
                    onEditProfile = {},
                    onCreateProfile = {},
                    onOpenSetup = {},
                    onOpenSettings = {},
                    onDismissBanner = {}
                )
            }
        }

        rule.onNodeWithText("🇺🇸", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("⚽", useUnmergedTree = true).assertIsDisplayed()
    }
}
