package tv.tellyport.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.RegionalProfile
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ProfileEditorSetLocationTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun turningOffSetLocation_savesAProfileThatUsesTheRealLocation() {
        val saved = mutableListOf<RegionalProfile>()
        val london = Samples.profiles()[1]
        assertTrue(london.setLocation)
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = london,
                    allProfiles = Samples.profiles(),
                    installedApps = Samples.apps(),
                    onSave = { profile -> saved += profile },
                    onCancel = {}
                )
            }
        }
        rule.onNodeWithText("Set location").performScrollTo().performClick()
        rule.onAllNodesWithText("Save").onFirst().performScrollTo().performClick()
        rule.waitForIdle()

        assertEquals(1, saved.size)
        assertFalse(saved.single().setLocation)
        assertEquals(london.copy(setLocation = false), saved.single())
    }
}
