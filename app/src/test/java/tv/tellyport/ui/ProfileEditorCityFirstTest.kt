package tv.tellyport.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.WorldCityCatalog
import tv.tellyport.ui.theme.TellyportTheme

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class ProfileEditorCityFirstTest {

    @get:Rule
    val rule = createComposeRule()

    private val saved = mutableListOf<RegionalProfile>()

    private fun open(profile: RegionalProfile? = null) {
        lateinit var input: InputModeManager
        var shown by mutableStateOf(false)
        rule.setContent {
            input = LocalInputModeManager.current
            if (shown) TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = profile,
                    allProfiles = emptyList(),
                    installedApps = emptyList(),
                    onSave = { saved += it },
                    onCancel = {}
                )
            }
        }
        // A TV is already being driven by its remote when the page opens.
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        shown = true
        rule.waitForIdle()
    }

    private fun field(label: String) = rule.onNode(hasText(label) and hasSetTextAction())

    private fun choose(query: String, result: String) {
        field("Find city").performScrollTo().performTextReplacement(query)
        rule.onAllNodesWithText(result, substring = true).onFirst().performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun save() {
        rule.onAllNodesWithText("Save").onFirst().performScrollTo().performClick()
        rule.waitForIdle()
    }

    /** Typing into whatever has focus, as the remote's OK and the keyboard would. */
    private fun typeWhereFocused(text: String) {
        assertEquals(1, rule.onAllNodes(isFocused()).fetchSemanticsNodes().size)
        rule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.waitForIdle()
        rule.onNode(isFocused() and hasSetTextAction()).performTextReplacement(text)
        rule.waitForIdle()
    }

    @Test
    fun aNewProfile_startsOnFindCity_andTakesItsNameFromTheCity() {
        open()
        typeWhereFocused("sydney")
        rule.onAllNodesWithText("Sydney", substring = true).onFirst().performScrollTo().performClick()
        rule.waitForIdle()
        save()
        assertEquals("Sydney", saved.single().name)
        assertEquals("AU", saved.single().regionCode)
    }

    @Test
    fun choosingACity_movesToTheName_toChangeIt() {
        open()
        choose("sydney", "Sydney")
        typeWhereFocused("Footy")
        // A name typed by hand stays when the city changes.
        choose("melbourne", "Melbourne")
        save()
        assertEquals("Footy", saved.single().name)
        assertEquals(-37.8, saved.single().latitude, 0.3)
    }

    @Test
    fun changingAnExistingProfilesCity_changesANameThatWasItsCity() {
        val brisbane = WorldCityCatalog.cities.first { it.name == "Brisbane" }
        open(
            RegionalProfile(
                id = "brisbane", name = brisbane.name, regionCode = "AU",
                latitude = brisbane.latitude, longitude = brisbane.longitude
            )
        )
        choose("melbourne", "Melbourne")
        save()
        assertEquals("Melbourne", saved.single().name)
    }

    @Test
    fun aNewProfileWithoutACity_isNotSaved() {
        open()
        field("Name").performScrollTo().performTextReplacement("Somewhere")
        save()
        assertTrue(saved.isEmpty())
        rule.onAllNodesWithText("Choose a city.").onFirst().assertExists()
    }
}
