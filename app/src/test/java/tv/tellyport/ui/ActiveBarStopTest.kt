package tv.tellyport.ui

import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h914dp-xxhdpi")
class ActiveBarStopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun afterStop_theBarSaysItsTurningOff_whileTheVpnIsStillUp_andStopComesBackLater() {
        var stops = 0
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = Samples.active(),
                    onActivateProfile = {},
                    onDisconnectAll = { stops++ },
                    onOpenAppConfigurator = {},
                    onOpenWorldCityPicker = {},
                    onCreateProfile = {},
                    onEditProfile = {},
                    onOpenDiagnostics = {},
                    onDismissBanner = {}
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        // The bar's Stop and the active profile card's.
        assertEquals(2, composeRule.onAllNodesWithText("Stop").fetchSemanticsNodes().size)
        composeRule.onAllNodesWithText("Stop")[1].performClick()
        composeRule.mainClock.advanceTimeBy(1_000L)
        assertEquals(1, stops)
        assertEquals(2, composeRule.onAllNodesWithText("Turning off…").fetchSemanticsNodes().size)
        composeRule.onNodeWithText("Stop").assertDoesNotExist()

        // Still on long after: Stop again, so it can be retried.
        composeRule.mainClock.advanceTimeBy(25_000L)
        assertEquals(2, composeRule.onAllNodesWithText("Stop").fetchSemanticsNodes().size)
    }

    @Test
    fun theBarShowsWhereTheVpnComesOut_onceTheCountryCheckHasSeenIt() {
        val active = Samples.active()
        composeRule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = active.copy(
                        activeSession = active.activeSession?.copy(
                            countryChecked = true,
                            exit = tv.tellyport.data.VpnExit("203.0.113.5", "London", "EC1A", "Example Hosting")
                        )
                    ),
                    onActivateProfile = {},
                    onDisconnectAll = {},
                    onOpenAppConfigurator = {},
                    onOpenWorldCityPicker = {},
                    onCreateProfile = {},
                    onEditProfile = {},
                    onOpenDiagnostics = {},
                    onDismissBanner = {}
                )
            }
        }
        // Which tunnel and its address, then where it comes out and whose network it is.
        composeRule.onNodeWithText("london 203.0.113.5").assertExists()
        composeRule.onNodeWithText("London EC1A Example Hosting").assertExists()
    }

    @Test
    fun withNothingOn_theBarSaysWhereTheConnectionComesOut() {
        composeRule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = TellyportUiState(
                        connection = tv.tellyport.data.VpnExit("198.51.100.7", "Sydney", "2000", "Example Telecom Pty Ltd"),
                        wifiName = "Example Wi-Fi"
                    ),
                    onActivateProfile = {},
                    onDisconnectAll = {},
                    onOpenAppConfigurator = {},
                    onOpenWorldCityPicker = {},
                    onCreateProfile = {},
                    onEditProfile = {},
                    onOpenDiagnostics = {},
                    onDismissBanner = {}
                )
            }
        }
        composeRule.onNodeWithText("Example Wi-Fi 198.51.100.7").assertExists()
        composeRule.onNodeWithText("Sydney 2000 Example Telecom").assertExists()
        composeRule.onNodeWithText("Stop").assertDoesNotExist()
    }

    @Test
    fun theBarShowsOnlyWhatTheUserChose() {
        composeRule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = TellyportUiState(
                        connection = tv.tellyport.data.VpnExit("198.51.100.7", "Sydney", "2000", "Example Telecom"),
                        wifiName = "Example Wi-Fi",
                        statusFields = setOf(tv.tellyport.data.StatusField.CITY, tv.tellyport.data.StatusField.PROVIDER)
                    ),
                    onActivateProfile = {},
                    onDisconnectAll = {},
                    onOpenAppConfigurator = {},
                    onOpenWorldCityPicker = {},
                    onCreateProfile = {},
                    onEditProfile = {},
                    onOpenDiagnostics = {},
                    onDismissBanner = {}
                )
            }
        }
        composeRule.onNodeWithText("Sydney Example Telecom").assertExists()
        composeRule.onNodeWithText("198.51.100.7", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Example Wi-Fi", substring = true).assertDoesNotExist()
    }
}
