package tv.tellyport.ui

import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h914dp-xxhdpi")
// Real text measurement: without it, text takes no room.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DashboardHeaderTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun show(state: TellyportUiState) {
        composeRule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = state,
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
    }

    @Test
    fun onAPhone_theStatusFitsOneRow_andTheActionsTheNext() {
        show(Samples.active())
        val width = composeRule.onRoot().getUnclippedBoundsInRoot().right
        val vpn = composeRule.onNodeWithContentDescription("VPN: WG Tunnel").getUnclippedBoundsInRoot()
        val autoSwitch = composeRule.onNodeWithContentDescription("Auto-switch on").getUnclippedBoundsInRoot()
        assertEquals((vpn.top + vpn.bottom) / 2, (autoSwitch.top + autoSwitch.bottom) / 2)
        assertTrue("status runs to ${autoSwitch.right} of $width", autoSwitch.right <= width - 28.dp)

        val apps = composeRule.onNodeWithText("Apps", substring = true).getUnclippedBoundsInRoot()
        val setup = composeRule.onNodeWithText("Cities").getUnclippedBoundsInRoot()
        assertEquals((apps.top + apps.bottom) / 2, (setup.top + setup.bottom) / 2)
        assertTrue(apps.top > vpn.bottom)
    }
}
