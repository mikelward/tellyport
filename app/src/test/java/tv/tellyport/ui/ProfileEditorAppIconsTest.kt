package tv.tellyport.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ProfileEditorAppIconsTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun appChipsShowEachAppsIcon() {
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = Samples.profiles()[1],
                    allProfiles = Samples.profiles(),
                    installedApps = Samples.apps(),
                    onSave = { },
                    onCancel = {}
                )
            }
        }
        // These test apps aren't really installed, so each chip shows the icon's stand-in, the
        // app's initials, next to its name: BBC iPlayer is mapped, a preset and installed.
        rule.onNodeWithText("Installed apps").performScrollTo().performClick()
        assertTrue(rule.onAllNodesWithText("BI").fetchSemanticsNodes().size >= 3)
        assertTrue(rule.onAllNodesWithText("PV").fetchSemanticsNodes().isNotEmpty())
    }
}
