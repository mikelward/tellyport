package tv.tellyport.ui

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.requestFocus
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-xhdpi")
class DashboardReorderTest {

    @get:Rule
    val rule = createComposeRule()

    private fun longPressOk(): KeyEvent = KeyEvent(
        AndroidKeyEvent(
            0L,
            0L,
            AndroidKeyEvent.ACTION_DOWN,
            AndroidKeyEvent.KEYCODE_DPAD_CENTER,
            1,
            0,
            0,
            0,
            AndroidKeyEvent.FLAG_LONG_PRESS
        )
    )

    private fun keyDown(code: Int): KeyEvent = KeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_DOWN, code))
    private fun keyUp(code: Int): KeyEvent = KeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_UP, code))

    @Test
    fun moveProfileInList_clampsAndMovesByDelta() {
        val profiles = Samples.profiles()
        val ids = profiles.map { it.id }
        assertEquals(ids, moveProfileInList(profiles, ids[0], -1).map { it.id })
        assertEquals(listOf(ids[1], ids[0], ids[2]), moveProfileInList(profiles, ids[0], +1).map { it.id })
        assertEquals(listOf(ids[2], ids[0], ids[1]), moveProfileInList(profiles, ids[2], -5).map { it.id })
    }

    @Test
    fun longPressOk_movesProfileWithArrowsAndSavesOnOk() {
        val state = Samples.active()
        val initialIds = state.profiles.map { it.id }
        val reordered = mutableListOf<List<String>>()
        var edits = 0
        rule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = state,
                    onActivateProfile = {},
                    onDisconnectAll = {},
                    onCreateProfile = {},
                    onEditProfile = { edits++ },
                    onReorderProfiles = { reordered += it },
                    onOpenSettings = {},
                    onOpenSetup = {},
                    onDismissBanner = {}
                )
            }
        }

        val firstEdit = rule.onAllNodesWithText("Edit").onFirst()
        firstEdit.requestFocus()
        firstEdit.performKeyPress(longPressOk())
        firstEdit.performKeyPress(keyUp(AndroidKeyEvent.KEYCODE_DPAD_CENTER))
        rule.onNodeWithText("Move with arrows · OK to drop").assertIsDisplayed()

        firstEdit.performKeyPress(keyDown(AndroidKeyEvent.KEYCODE_DPAD_RIGHT))
        firstEdit.performKeyPress(keyDown(AndroidKeyEvent.KEYCODE_DPAD_CENTER))
        firstEdit.performKeyPress(keyUp(AndroidKeyEvent.KEYCODE_DPAD_CENTER))

        rule.onNodeWithText("Move with arrows · OK to drop").assertDoesNotExist()
        assertEquals(0, edits)
        assertEquals(listOf(listOf(initialIds[1], initialIds[0], initialIds[2])), reordered)
    }

    @Test
    fun longPressOk_backCancelsWithoutSaving() {
        val state = Samples.active()
        val reordered = mutableListOf<List<String>>()
        rule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = state,
                    onActivateProfile = {},
                    onDisconnectAll = {},
                    onCreateProfile = {},
                    onEditProfile = {},
                    onReorderProfiles = { reordered += it },
                    onOpenSettings = {},
                    onOpenSetup = {},
                    onDismissBanner = {}
                )
            }
        }

        val firstEdit = rule.onAllNodesWithText("Edit").onFirst()
        firstEdit.requestFocus()
        firstEdit.performKeyPress(longPressOk())
        firstEdit.performKeyPress(keyUp(AndroidKeyEvent.KEYCODE_DPAD_CENTER))
        firstEdit.performKeyPress(keyDown(AndroidKeyEvent.KEYCODE_DPAD_RIGHT))
        firstEdit.performKeyPress(keyDown(AndroidKeyEvent.KEYCODE_BACK))

        rule.onNodeWithText("Move with arrows · OK to drop").assertDoesNotExist()
        assertEquals(emptyList<List<String>>(), reordered)
    }
}
