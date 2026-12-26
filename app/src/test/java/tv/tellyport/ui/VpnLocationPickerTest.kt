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
import tv.tellyport.ui.theme.TellyportTheme
import tv.tellyport.vpn.VpnLocationMatcher
import tv.tellyport.vpn.VpnLocationOption

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class VpnLocationPickerTest {

    @get:Rule
    val rule = createComposeRule()

    private val sampleOptions = listOf(
        VpnLocationOption("au-syd", "Sydney", "Sydney", "Australia", "AU", -33.87, 151.21, activeServers = 12, totalServers = 12),
        VpnLocationOption("au-mel", "Melbourne", "Melbourne", "Australia", "AU", -37.81, 144.96, activeServers = 8, totalServers = 8),
        VpnLocationOption("jp-tyo", "Tokyo", "Tokyo", "Japan", "JP", 35.68, 139.77, activeServers = 15, totalServers = 15),
        VpnLocationOption("gb-lon", "London", "London", "United Kingdom", "GB", 51.51, -0.13, activeServers = 30, totalServers = 32),
        VpnLocationOption("gb-mnc", "Manchester", "Manchester", "United Kingdom", "GB", 53.48, -2.24, activeServers = 6, totalServers = 6),
        VpnLocationOption("us-nyc", "New York, NY", "New York", "United States", "US", 40.71, -74.01, activeServers = 25, totalServers = 25)
    )

    @Test
    fun matcher_supportsFuzzySubsequenceTyposAndUkAlias() {
        assertEquals("gb-lon", VpnLocationMatcher.search("ldn", sampleOptions).first().code)
        assertEquals("gb-lon", VpnLocationMatcher.search("londn", sampleOptions).first().code)
        assertEquals(listOf("gb-lon", "gb-mnc"), VpnLocationMatcher.search("uk", sampleOptions).map { it.code })
        assertEquals("us-nyc", VpnLocationMatcher.search("nyc", sampleOptions).first().code)

        val groups = VpnLocationMatcher.groupByCountry(sampleOptions)
        assertEquals(listOf("Australia", "Japan", "United Kingdom", "United States"), groups.map { it.country })
        assertEquals(listOf("gb-lon", "gb-mnc"), groups.first { it.countryCode == "GB" }.cities.map { it.code })
    }

    @Test
    fun picker_startsFocusOnFirstCountry_pressUpFocusesFuzzyFilterAndOpensEditing() {
        val picked = mutableListOf<VpnLocationOption>()
        lateinit var input: InputModeManager
        var shown by mutableStateOf(false)
        rule.setContent {
            input = LocalInputModeManager.current
            if (shown) {
                TellyportTheme {
                    VpnLocationPickerScreen(
                        providerName = "NordVPN",
                        options = sampleOptions,
                        onBack = {},
                        onSelectLocation = { picked += it }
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
        rule.onNode(isFocused() and hasSetTextAction()).performTextReplacement("ldn")
        rule.waitForIdle()

        rule.onNodeWithText("London, United Kingdom", substring = true).performClick()
        rule.waitForIdle()
        assertEquals(listOf("gb-lon"), picked.map { it.code })
    }

    @Test
    fun picker_drillsDownIntoMultiCityCountryAndSelectsSingleCityCountryImmediately() {
        val picked = mutableListOf<VpnLocationOption>()
        rule.setContent {
            TellyportTheme {
                VpnLocationPickerScreen(
                    providerName = "Mullvad",
                    options = sampleOptions,
                    onBack = {},
                    onSelectLocation = { picked += it }
                )
            }
        }
        rule.waitForIdle()

        // Multi-city country drills down to its cities.
        rule.onNodeWithText("United Kingdom", substring = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Manchester").assertExists()
        rule.onNodeWithText("London").assertExists()

        // Back returns to the country list.
        rule.onNodeWithText("Back").performClick()
        rule.waitForIdle()
        assertTrue(picked.isEmpty())

        // Single-city country (Japan) selects Tokyo immediately.
        rule.onNodeWithText("Japan", substring = true).performClick()
        rule.waitForIdle()
        assertEquals(listOf("jp-tyo"), picked.map { it.code })
    }

    @Test
    fun picker_pressingDownOnZeroMatches_doesNotCrash() {
        lateinit var input: InputModeManager
        var shown by mutableStateOf(false)
        rule.setContent {
            input = LocalInputModeManager.current
            if (shown) {
                TellyportTheme {
                    VpnLocationPickerScreen(
                        providerName = "NordVPN",
                        options = sampleOptions,
                        onBack = {},
                        onSelectLocation = {}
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
    }

    @Test
    fun matcher_ranksExactCountryCodeAheadOfPartialCityMatches() {
        val options = sampleOptions + listOf(
            VpnLocationOption("nz-akl", "Auckland", "Auckland", "New Zealand", "NZ", -36.85, 174.76, activeServers = 10, totalServers = 10),
            VpnLocationOption("ua-iev", "Kyiv", "Kyiv", "Ukraine", "UA", 50.45, 30.52, activeServers = 5, totalServers = 5),
            VpnLocationOption("us-aus", "Austin", "Austin", "United States", "US", 30.27, -97.74, activeServers = 10, totalServers = 10)
        )
        assertEquals(listOf("gb-lon", "gb-mnc"), VpnLocationMatcher.search("uk", options).take(2).map { it.code })
        assertEquals(listOf("au-syd", "au-mel"), VpnLocationMatcher.search("au", options).take(2).map { it.code })
        // By name too, ahead of a city that starts the same.
        val india = options + listOf(
            VpnLocationOption("us-ind", "Indianapolis", "Indianapolis", "United States", "US", 39.77, -86.16, activeServers = 50, totalServers = 50),
            VpnLocationOption("in-bom", "Mumbai", "Mumbai", "India", "IN", 19.08, 72.88, activeServers = 5, totalServers = 5)
        )
        assertEquals("in-bom", VpnLocationMatcher.search("india", india).first().code)
        assertEquals("US", VpnLocationMatcher.search("usa", india).first().countryCode)
    }

    @Test
    fun picker_backFromDrilledCountryFocusesThatCountry_andClearFocusesFilter() {
        lateinit var input: InputModeManager
        var shown by mutableStateOf(false)
        rule.setContent {
            input = LocalInputModeManager.current
            if (shown) {
                TellyportTheme {
                    VpnLocationPickerScreen(
                        providerName = "NordVPN",
                        options = sampleOptions,
                        onBack = {},
                        onSelectLocation = {}
                    )
                }
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        shown = true
        rule.waitForIdle()

        // Drill into United Kingdom (not index 0), then return via Back: focus lands on United Kingdom.
        rule.onNodeWithText("United Kingdom", substring = true).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Back").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("United Kingdom", substring = true).assertIsFocused()

        // Type a filter query, then click Clear: focus returns to the filter field.
        rule.onNode(hasSetTextAction()).performTextReplacement("ldn")
        rule.waitForIdle()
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
    private fun Picker(selected: String?) = VpnLocationPickerScreen(
        providerName = "NordVPN",
        options = (10..39).map {
            VpnLocationOption("c$it", "City $it", "City $it", "Country $it", "X$it", 1.0, 1.0, activeServers = 1, totalServers = 1)
        },
        selectedLocationCode = selected,
        onBack = {},
        onSelectLocation = {}
    )
}
