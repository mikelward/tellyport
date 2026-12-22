package tv.tellyport.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.tellyport.ui.theme.TellyportTheme
import tv.tellyport.vpn.ActivationStage

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h914dp-xxhdpi")
// Real text measurement: without it, text takes no room.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ActivationStagesTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun onAPhone_theStepsTakeAFewLines_notALetterALine() {
        composeRule.setContent {
            TellyportTheme {
                Box(Modifier.width(320.dp).testTag("stages")) { ActivationStages(current = ActivationStage.VPN) }
            }
        }
        val bounds = composeRule.onNodeWithTag("stages").getBoundsInRoot()
        val height = bounds.bottom - bounds.top
        assertTrue("steps are $height tall", height < 120.dp)
    }
}
