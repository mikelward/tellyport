package tv.tellyport.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.Friend
import tv.tellyport.data.InviteState
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-xhdpi")
class FriendsScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private var state by mutableStateOf(Samples.withFriends())
    private var test by mutableStateOf<FriendTest>(FriendTest.Idle)
    private val saved = mutableListOf<Friend>()
    private val deleted = mutableListOf<Friend>()
    private val tested = mutableListOf<Friend>()
    private var backs = 0

    private fun show() {
        compose.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
            TellyportTheme {
                FriendsScreen(
                    state = state,
                    test = test,
                    onSave = { saved += it },
                    onDelete = { deleted += it },
                    onTest = { tested += it },
                    onBack = { backs++ },
                    onDismissBanner = {},
                    nowMillis = Samples.FRIENDS_NOW
                )
            }
        }
        compose.waitForIdle()
    }

    @OptIn(ExperimentalTestApi::class)
    private fun press(key: Key) {
        compose.onRoot().performKeyInput { pressKey(key) }
        compose.waitForIdle()
    }

    private fun click(text: String) {
        compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    private fun assertFocused(text: String) = compose.onNode(isFocused()).assert(hasText(text, substring = true))

    @Test
    fun theRemote_opensAFriend_testsThem_andComesBackToThem() {
        show()
        // Those who share come first, by name.
        assertFocused("Priya")
        press(Key.DirectionDown)
        assertFocused("Sam")
        press(Key.DirectionCenter)
        assertFocused("Test")
        press(Key.DirectionCenter)
        assertEquals(listOf("Sam"), tested.map { it.name })
        test = FriendTest.Done("1", "It works.")
        compose.waitForIdle()
        compose.onNodeWithText("It works.").assertExists()
        press(Key.DirectionUp)
        press(Key.DirectionCenter)
        assertFocused("Sam")
        assertEquals(0, backs)
    }

    @Test
    fun invitingAFriend_datesIt_andACorrectionMovesTheDate() {
        state = state.copy(friends = emptyList(), friendChecks = emptyMap())
        show()
        assertFocused("Add a friend")
        press(Key.DirectionCenter)
        compose.onNodeWithTag("Name").assertIsFocused()
        click("A day earlier")
        compose.onNodeWithText("Invited yesterday").assertExists()
        click("Not invited yet")
        compose.onNodeWithText("Invited yesterday").assertDoesNotExist()
        click("Setting up")
        compose.onNodeWithText("Invited today").assertExists()
        // Nothing to save without a name.
        compose.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test
    fun savingAFriend_keepsWhatWasntChanged() {
        show()
        click("Alex")
        click("Setting up")
        click("None yet")
        click("Save")
        val alex = saved.single()
        assertEquals(InviteState.SETTING_UP, alex.state)
        assertEquals("Waiting for a Raspberry Pi", alex.note)
        assertEquals(Samples.withFriends().friends.first { it.name == "Alex" }.invitedAtMillis, alex.invitedAtMillis)
        assertFocused("Alex")
    }

    @Test
    fun deleting_takesTwoPresses() {
        show()
        click("Jo")
        click("Delete")
        assertTrue(deleted.isEmpty())
        click("Delete Jo")
        assertEquals(listOf("Jo"), deleted.map { it.name })
    }
}
