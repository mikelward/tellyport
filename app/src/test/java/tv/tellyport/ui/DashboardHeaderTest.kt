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
                    onCreateProfile = {},
                    onEditProfile = {},
                    onOpenSettings = {},
                    onOpenSetup = {},
                    onDismissBanner = {}
                )
            }
        }
    }

    @Test
    fun onAPhone_theStatusFitsOneRow() {
        show(Samples.active())
        val width = composeRule.onRoot().getUnclippedBoundsInRoot().right
        val vpn = composeRule.onNodeWithContentDescription("VPN: Mullvad").getUnclippedBoundsInRoot()
        val location = composeRule.onNodeWithContentDescription("Location: London").getUnclippedBoundsInRoot()
        assertEquals((vpn.top + vpn.bottom) / 2, (location.top + location.bottom) / 2)
        assertTrue("status runs to ${location.right} of $width", location.right <= width - 28.dp)
        composeRule.onNodeWithContentDescription("Auto-switch on").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Auto-switch off").assertDoesNotExist()
    }
}
