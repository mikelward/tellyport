package tv.tellyport.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.VpnBackend
import tv.tellyport.ui.theme.TellyportTheme

/**
 * Phones and tablets are driven by touch, keyboards, mice and game controllers, not only a
 * remote: every control must answer a tap, Enter, Space and a controller's A button.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class TouchInputTest {

    @get:Rule
    val rule = createComposeRule()

    private val events = mutableListOf<String>()

    private fun showDashboard() {
        rule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = Samples.needsSetup(),
                    onActivateProfile = { events += "activate" },
                    onDisconnectAll = {},
                    onOpenAppConfigurator = { events += "apps" },
                    onOpenWorldCityPicker = { events += "cities" },
                    onCreateProfile = { events += "new" },
                    onEditProfile = { events += "edit:${it.id}" },
                    onOpenDiagnostics = { events += "setup" },
                    onDismissBanner = {},
                    onChooseFirstVpn = { events += "vpn:$it" }
                )
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun tappingButtonsRunsThem() {
        showDashboard()
        // The "Finish setup" banner's Set up, then the first profile card's.
        rule.onAllNodesWithText("Set up")[0].performClick()
        rule.onAllNodesWithText("Set up")[1].performScrollTo().performClick()
        rule.onNodeWithText("Apps", substring = true).performClick()
        rule.onNodeWithText("WG Tunnel").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("setup", "edit:preset-ny", "apps", "vpn:${VpnBackend.WG_TUNNEL}"), events)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun keyboardsAndGameControllersPressButtons() {
        showDashboard()
        val setUp = rule.onAllNodesWithText("Set up")[0]
        setUp.requestFocus()
        setUp.performKeyInput { pressKey(Key.Enter) }
        setUp.performKeyInput { pressKey(Key.Spacebar) }
        setUp.performKeyInput { pressKey(Key.ButtonA) }
        setUp.performKeyInput { pressKey(Key.DirectionCenter) }
        rule.waitForIdle()
        assertEquals(listOf("setup", "setup", "setup", "setup"), events)
    }
}
