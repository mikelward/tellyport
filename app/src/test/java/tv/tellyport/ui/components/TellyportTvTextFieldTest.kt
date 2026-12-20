package tv.tellyport.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTheme

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TellyportTvTextFieldTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun dpadUpAndDown_landsOnFilterFieldWithoutOpeningEditorUntilSelectPressed() {
        lateinit var focusManager: FocusManager
        var typedValue = ""

        composeRule.setContent {
            focusManager = LocalFocusManager.current
            var query by remember { mutableStateOf("") }
            TellyportTheme {
                Column(modifier = Modifier.fillMaxWidth()) {
                    TellyportSecondaryButton(
                        text = "Back",
                        onClick = {},
                        modifier = Modifier.testTag("top_button")
                    )
                    TellyportTvTextField(
                        value = query,
                        onValueChange = {
                            query = it
                            typedValue = it
                        },
                        placeholder = { Text("Type to filter...") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = "Search",
                                tint = TellyportColors.Primary,
                                modifier = Modifier.size(20.dp)
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        focusTag = "filter_field"
                    )
                    TellyportSelectableChip(
                        label = "All (42)",
                        selected = true,
                        onClick = {},
                        modifier = Modifier.testTag("bottom_chip")
                    )
                }
            }
        }

        // Start focused on the left-aligned Back button above the filter field.
        composeRule.onNodeWithTag("top_button").requestFocus()
        composeRule.onNodeWithTag("top_button").assertIsFocused()

        // Pressing Down lands on the filter field wrapper without focusing the inner text editor.
        composeRule.runOnIdle {
            assertTrue(focusManager.moveFocus(FocusDirection.Down))
        }
        composeRule.onNodeWithTag("filter_field").assertIsFocused()
        composeRule.onNode(hasSetTextAction()).assertIsNotFocused()
        composeRule.onNodeWithTag("bottom_chip").assertIsNotFocused()

        // Pressing Down again moves from the filter field to the chip below.
        composeRule.runOnIdle {
            assertTrue(focusManager.moveFocus(FocusDirection.Down))
        }
        composeRule.onNodeWithTag("bottom_chip").assertIsFocused()

        // Pressing Up from the left-aligned chip lands back on the filter field without opening edit mode.
        composeRule.runOnIdle {
            assertTrue(focusManager.moveFocus(FocusDirection.Up))
        }
        composeRule.onNodeWithTag("filter_field").assertIsFocused()
        composeRule.onNode(hasSetTextAction()).assertIsNotFocused()

        // Pressing D-Pad Center / Select enters edit mode so the user can type.
        composeRule.onNodeWithTag("filter_field").performKeyInput {
            pressKey(Key.DirectionCenter)
        }
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).assertIsFocused()
        composeRule.onNode(hasSetTextAction()).performTextInput("iplayer")
        composeRule.runOnIdle {
            assertEquals("iplayer", typedValue)
        }

        // Pressing Escape exits edit mode and returns focus to the outer wrapper.
        composeRule.onNode(hasSetTextAction()).performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("filter_field").assertIsFocused()
        composeRule.onNode(hasSetTextAction()).assertIsNotFocused()
    }
}
