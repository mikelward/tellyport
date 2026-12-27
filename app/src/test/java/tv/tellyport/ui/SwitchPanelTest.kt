package tv.tellyport.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.vpn.ActivationProgress
import tv.tellyport.vpn.ActivationStage
import tv.tellyport.vpn.OpenAnyway

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-television-xhdpi")
class SwitchPanelTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val pressed = mutableListOf<String>()

    private fun show(opening: Opening, progress: ActivationProgress) {
        compose.setContent {
            // As with a remote: a button isn't selected in touch mode.
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
            SwitchPanel(opening, progress, { pressed += "cancel" }, { pressed += "tellyport" }, { pressed += "close" }, { pressed += it.packageName })
        }
    }

    @Test
    fun whileSwitching_itSaysTheStep_andCancelIsSelected() {
        show(Opening.Working, ActivationProgress.InProgress("ny", "Connecting Mullvad…", secondsLeft = 12, stage = ActivationStage.VPN))
        compose.onNodeWithText("Connecting Mullvad…", substring = true).assertExists()
        compose.onNodeWithText("12 s left", substring = true).assertExists()
        compose.onNodeWithText("Cancel").assertIsFocused().performClick()
        assertEquals(listOf("cancel"), pressed)
    }

    @Test
    fun aFailure_saysWhy_andOffersTellyport() {
        show(Opening.Failed("The VPN is in Canada."), ActivationProgress.Idle)
        compose.onNodeWithText("The VPN is in Canada.").assertExists()
        compose.onNodeWithText("Cancel").assertDoesNotExist()
        compose.onNodeWithText("Open Tellyport").assertIsFocused().performClick()
        compose.onNodeWithText("Close").performClick()
        assertEquals(listOf("tellyport", "close"), pressed)
    }

    @Test
    fun anAppKeptClosedByFlaggedServers_offersOpenAnyway() {
        show(Opening.Failed("New York's VPN is flagged.", OpenAnyway("ny", "com.cbs.ott")), ActivationProgress.Idle)
        compose.onNodeWithText("Open anyway").assertIsFocused().performClick()
        compose.onNodeWithText("Open Tellyport").performClick()
        assertEquals(listOf("com.cbs.ott", "tellyport"), pressed)
    }

    @Test
    fun withNothingToWaitFor_itShowsNothing() {
        show(Opening.Working, ActivationProgress.Active("ny", "New York is on."))
        compose.onNodeWithText("Cancel").assertDoesNotExist()
        compose.onNodeWithText("Close").assertDoesNotExist()
    }
}
