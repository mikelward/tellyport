package tv.tellyport.ui

import android.content.pm.PackageManager
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.requestFocus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.tellyport.ui.theme.TellyportTheme

/**
 * A remote scrolls by moving focus, and the status chips can't take it: reaching the top cards has
 * to bring them back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DashboardScrollTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val gridState = LazyGridState()

    private fun show() {
        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
            TellyportTheme {
                DashboardScreen(
                    state = Samples.active(),
                    onActivateProfile = {},
                    onDisconnectAll = {},
                    onCreateProfile = {},
                    onEditProfile = {},
                    onOpenSettings = {},
                    onOpenSetup = {},
                    onDismissBanner = {},
                    gridState = gridState
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun downThenBackUp() {
        show()
        composeRule.onAllNodesWithText("Set up", substring = true)[0].requestFocus()
        composeRule.waitForIdle()
        assertTrue("the lower card didn't scroll the list", gridState.canScrollBackward)

        composeRule.onAllNodesWithText("Edit")[0].requestFocus()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Edit")[0].assertIsFocused()
        assertFalse("the top of the list is still cut off", gridState.canScrollBackward)
        assertEquals(0, gridState.firstVisibleItemIndex)
    }

    @Test
    fun onATv_goingBackUp_showsTheStatusAgain() {
        // Android TV scrolls a focused button to a third of the way down, even one already in view.
        shadowOf(RuntimeEnvironment.getApplication().packageManager)
            .setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        downThenBackUp()
    }

    @Test
    fun withAKeyboard_goingBackUp_showsTheStatusAgain() = downThenBackUp()
}
