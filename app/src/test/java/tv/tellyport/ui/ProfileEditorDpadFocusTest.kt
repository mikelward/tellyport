package tv.tellyport.ui

import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.requestFocus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.ui.components.FlowRowNeighbors
import tv.tellyport.ui.components.computeFlowRowNeighbors
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-xhdpi")
class ProfileEditorDpadFocusTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun dpadNavigationAcrossWrappedPopularApps_reachesSecondRowAndWrapsBack() {
        lateinit var focusManager: FocusManager
        val london = Samples.profiles()[1]
        rule.setContent {
            val inputMode = LocalInputModeManager.current
            androidx.compose.runtime.LaunchedEffect(Unit) {
                inputMode.requestInputMode(InputMode.Keyboard)
            }
            focusManager = LocalFocusManager.current
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = london,
                    allProfiles = Samples.profiles(),
                    installedApps = Samples.apps(),
                    onSave = {},
                    onCancel = {}
                )
            }
        }
        rule.waitForIdle()

        // Focus "S4C Clic" (last chip on row 1 of Popular apps: United Kingdom at 960dp wide).
        // Row 2 has "discovery+" on the far left.
        rule.onNodeWithText("S4C Clic").performScrollTo().requestFocus()
        rule.waitForIdle()
        rule.onNodeWithText("S4C Clic").assertIsFocused()

        // Pressing Right from the last chip on row 1 wraps to "discovery+" on row 2 instead of jumping away.
        rule.runOnIdle { focusManager.moveFocus(FocusDirection.Right) }
        rule.waitForIdle()
        rule.onNodeWithText("discovery+").assertIsFocused()

        // Pressing Left from the first chip on row 2 wraps back to "S4C Clic" on row 1.
        rule.runOnIdle { focusManager.moveFocus(FocusDirection.Left) }
        rule.waitForIdle()
        rule.onNodeWithText("S4C Clic").assertIsFocused()

        // Pressing Down from the right end of row 1 still reaches "discovery+" on the shorter row 2.
        rule.runOnIdle { focusManager.moveFocus(FocusDirection.Down) }
        rule.waitForIdle()
        rule.onNodeWithText("discovery+").assertIsFocused()

        // Pressing Up from row 2 returns to row 1 ("Select all", directly above).
        rule.runOnIdle { focusManager.moveFocus(FocusDirection.Up) }
        rule.waitForIdle()
        rule.onNodeWithText("Select all").assertIsFocused()
    }

    @Test
    fun computeFlowRowNeighbors_handlesUnevenWrappedRows() {
        val rects = arrayOf<Rect?>(
            // Row 0: 3 chips
            Rect(0f, 0f, 100f, 40f),
            Rect(110f, 0f, 210f, 40f),
            Rect(220f, 0f, 320f, 40f),
            // Row 1: 1 chip on the left
            Rect(0f, 48f, 100f, 88f)
        )
        // End of row 0 wraps Right to row 1[0], and Down reaches row 1[0] despite being to the right.
        assertEquals(
            FlowRowNeighbors(left = 1, right = 3, up = null, down = 3, blockRight = false),
            computeFlowRowNeighbors(2, rects)
        )
        // Start of row 1 wraps Left to row 0[2], Up to row 0[0], Down exits (null), Right blocked.
        val row1 = computeFlowRowNeighbors(3, rects)
        assertEquals(2, row1.left)
        assertEquals(null, row1.right)
        assertEquals(0, row1.up)
        assertEquals(null, row1.down)
        assertTrue(row1.blockRight)
    }

    @Test
    fun computeFlowRowNeighbors_handlesRtlWrappedRows() {
        val rects = arrayOf<Rect?>(
            // Row 0 placed right-to-left: index 0 on the right, index 2 on the left.
            Rect(220f, 0f, 320f, 40f),
            Rect(110f, 0f, 210f, 40f),
            Rect(0f, 0f, 100f, 40f),
            // Row 1: 1 chip on the right.
            Rect(220f, 48f, 320f, 88f)
        )
        // Middle of row 0: Left advances to 2, Right returns to 0, Down lands on 3 (only item on row 1).
        assertEquals(
            FlowRowNeighbors(left = 2, right = 0, up = null, down = 3),
            computeFlowRowNeighbors(1, rects, isRtl = true)
        )
        // End of row 0 (index 2): Left wraps to row 1[0] (index 3).
        assertEquals(
            FlowRowNeighbors(left = 3, right = 1, up = null, down = 3),
            computeFlowRowNeighbors(2, rects, isRtl = true)
        )
        // Start of row 1 (index 3): Right wraps back to row 0[2] (index 2), Up lands on 0, Left blocked.
        assertEquals(
            FlowRowNeighbors(left = null, right = 2, up = 0, down = null, blockLeft = true),
            computeFlowRowNeighbors(3, rects, isRtl = true)
        )
    }
}
