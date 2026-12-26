package tv.tellyport.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.WorldCity
import tv.tellyport.data.WorldCityCatalog
import tv.tellyport.ui.theme.TellyportTheme

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class WorldCityPickerTest {

    @get:Rule
    val rule = createComposeRule()

    private val sampleCities = listOf(
        WorldCity("au-sydney", "Sydney", "Sydney", "New South Wales", "Australia", "AU", -33.87, 151.21, 19.0, 5_312_000),
        WorldCity("au-melbourne", "Melbourne", "Melbourne", "Victoria", "Australia", "AU", -37.81, 144.96, 31.0, 5_078_000),
        WorldCity("jp-tokyo", "Tokyo", "Tokyo", "Tokyo", "Japan", "JP", 35.68, 139.77, 40.0, 37_732_000),
        WorldCity("gb-london", "London", "London", "England", "United Kingdom", "GB", 51.51, -0.13, 11.0, 11_262_000),
        WorldCity("gb-manchester", "Manchester", "Manchester", "England", "United Kingdom", "GB", 53.48, -2.24, 38.0, 2_730_000),
        WorldCity("us-new-york", "New York", "New York", "New York", "United States", "US", 40.71, -74.01, 10.0, 18_908_000)
    )

    @Test
    fun groupByCountry_sortsCountriesAlphabeticallyAndCitiesByPopulation() {
        val groups = WorldCityCatalog.groupByCountry(sampleCities)
        assertEquals(listOf("Australia", "Japan", "United Kingdom", "United States"), groups.map { it.country })
        assertEquals(listOf("gb-london", "gb-manchester"), groups.first { it.countryCode == "GB" }.cities.map { it.id })
    }

    @Test
    fun picker_startsFocusOnFirstCountry_pressUpFocusesFilterAndOmitsPopulation() {
        val picked = mutableListOf<WorldCity>()
        lateinit var input: InputModeManager
        var shown by mutableStateOf(false)
        rule.setContent {
            input = LocalInputModeManager.current
            if (shown) {
                TellyportTheme {
                    WorldCityPickerScreen(
                        cities = sampleCities,
                        onBack = {},
                        onSelectCity = { picked += it }
                    )
                }
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        shown = true
        rule.waitForIdle()

        // Cursor starts on the first country alphabetically (Australia).
        rule.onNodeWithText("Australia", substring = true).assertIsFocused()

        // Pressing Up once moves focus to the fuzzy filter and opens editing/keyboard immediately.
        rule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        rule.waitForIdle()
        rule.onNode(isFocused() and hasSetTextAction()).performTextReplacement("lodnon")
        rule.waitForIdle()

        // City rows do not display population badges.
        rule.onNodeWithText("Pop ", substring = true).assertDoesNotExist()
        rule.onNodeWithText("London").performClick()
        rule.waitForIdle()
        assertEquals(listOf("gb-london"), picked.map { it.id })
    }

    @Test
    fun picker_drillsDownIntoMultiCityCountry_backFocusesCountry_singleCitySelectsImmediately() {
        val picked = mutableListOf<WorldCity>()
        lateinit var input: InputModeManager
        var shown by mutableStateOf(false)
        rule.setContent {
            input = LocalInputModeManager.current
            if (shown) {
                TellyportTheme {
                    WorldCityPickerScreen(
                        cities = sampleCities,
                        onBack = {},
                        onSelectCity = { picked += it }
                    )
                }
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        shown = true
        rule.waitForIdle()

        // Multi-city country (United Kingdom, not index 0) drills down to its cities without population badges.
        rule.onNodeWithText("United Kingdom", substring = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("London").assertExists()
        rule.onNodeWithText("Manchester").assertExists()
        rule.onNodeWithText("Pop ", substring = true).assertDoesNotExist()

        // Back returns to the country list and focuses United Kingdom.
        rule.onNodeWithText("Back").performClick()
        rule.waitForIdle()
        assertTrue(picked.isEmpty())
        rule.onNodeWithText("United Kingdom", substring = true).assertIsFocused()

        // Single-city country (Japan) selects Tokyo immediately.
        rule.onNodeWithText("Japan", substring = true).performClick()
        rule.waitForIdle()
        assertEquals(listOf("jp-tokyo"), picked.map { it.id })
    }

    @Test
    fun picker_clearFocusesFilter_andDownOnZeroMatchesDoesNotCrash() {
        lateinit var input: InputModeManager
        var shown by mutableStateOf(false)
        rule.setContent {
            input = LocalInputModeManager.current
            if (shown) {
                TellyportTheme {
                    WorldCityPickerScreen(
                        cities = sampleCities,
                        onBack = {},
                        onSelectCity = {}
                    )
                }
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        shown = true
        rule.waitForIdle()

        rule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        rule.waitForIdle()
        rule.onNode(isFocused() and hasSetTextAction()).performTextReplacement("zzzzzz")
        rule.waitForIdle()
        rule.onNodeWithText("No cities matched \"zzzzzz\".").assertExists()

        // Pressing Down when no rows exist must not throw IllegalStateException.
        rule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        rule.waitForIdle()

        // Clicking Clear returns focus to the filter field.
        rule.onNodeWithText("Clear").performClick()
        rule.waitForIdle()
        rule.onNode(hasSetTextAction()).assertIsFocused()
    }

    @Test
    fun picker_putsTheChosenCountryFirst_withTheFilterStillOneUpAway() {
        open { Picker("c20") }
        rule.onNodeWithText("Country 20", substring = true).assertIsFocused()
        rule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        rule.waitForIdle()
        rule.onNode(hasSetTextAction()).assertIsFocused()
    }

    @Test
    fun picker_clearingTheFilter_goesBackToTheTop() {
        open { Picker(null) }
        rule.onRoot().performKeyInput { pressKey(Key.DirectionUp) }
        rule.waitForIdle()
        rule.onNode(isFocused() and hasSetTextAction()).performTextReplacement("city")
        rule.waitForIdle()
        repeat(12) {
            rule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
            rule.waitForIdle()
        }
        rule.onNodeWithText("Clear").performClick()
        rule.waitForIdle()
        rule.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        rule.waitForIdle()
        rule.onNodeWithText("Country 10", substring = true).assertIsFocused()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h914dp-xxhdpi")
    fun picker_onAPhone_doesNotSayToPressUp() {
        open { Picker(null) }
        rule.onNodeWithText("Filter countries or cities").assertExists()
        rule.onNodeWithText("press Up", substring = true).assertDoesNotExist()
    }

    private fun open(content: @androidx.compose.runtime.Composable () -> Unit) {
        lateinit var input: InputModeManager
        var shown by mutableStateOf(false)
        rule.setContent {
            input = LocalInputModeManager.current
            if (shown) TellyportTheme { content() }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        shown = true
        rule.waitForIdle()
    }

    /** Thirty countries of one city each, in name order from Country 10. */
    @androidx.compose.runtime.Composable
    private fun Picker(selected: String?) = WorldCityPickerScreen(
        initialSelectedCityId = selected,
        cities = (10..39).map {
            WorldCity("c$it", "City $it", "City $it", "", "Country $it", "X$it", 1.0, 1.0, 1.0, 2_000_000)
        },
        onBack = {},
        onSelectCity = {}
    )
}
