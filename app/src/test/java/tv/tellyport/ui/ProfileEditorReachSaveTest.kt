package tv.tellyport.ui

import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.RegionalProfile
import tv.tellyport.ui.theme.TellyportTheme

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class ProfileEditorReachSaveTest {

    @get:Rule
    val rule = createComposeRule()

    private fun reachesBottomSave(profile: RegionalProfile?) {
        val saved = mutableListOf<RegionalProfile>()
        lateinit var input: InputModeManager
        rule.setContent {
            input = LocalInputModeManager.current
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = profile,
                    allProfiles = Samples.profiles(),
                    installedApps = Samples.apps(),
                    onSave = { saved += it },
                    onCancel = {}
                )
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        rule.onAllNodesWithText("Save").onFirst().performSemanticsAction(SemanticsActions.RequestFocus)
        val path = mutableListOf<String>()
        fun atBottomSave() = rule.onAllNodesWithText("Save").onLast().fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.Focused) == true
        var presses = 0
        while (!atBottomSave() && presses++ < 40) {
            rule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
            rule.waitForIdle()
            path += rule.onAllNodes(isFocused()).fetchSemanticsNodes().joinToString("|") {
                it.config.getOrNull(SemanticsProperties.Text)?.joinToString() ?: it.config.toString().take(80)
            }
        }
        assertTrue("Down never reached the bottom Save: $path", atBottomSave())
        rule.onAllNodesWithText("Save").onLast().assertIsDisplayed()
        if (profile != null) {
            rule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
            rule.waitForIdle()
            assertEquals(1, saved.size)
        }
        // Cancel is still one press away.
        rule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        rule.waitForIdle()
        rule.onAllNodesWithText("Cancel").onLast().assertIsFocused()
    }

    @Test
    fun downReachesTheBottomSave_onANewProfile() = reachesBottomSave(null)

    @Test
    fun downReachesTheBottomSave_onAnExistingProfile() = reachesBottomSave(Samples.profiles()[0])
}
