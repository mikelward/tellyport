package tv.tellyport.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeleteProfileButtonTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun onePress_doesNotDelete_secondPressDoes() {
        var deletes = 0
        composeRule.setContent {
            TellyportTheme { DeleteProfileButton(profileName = "London", onDelete = { deletes++ }) }
        }

        composeRule.onNodeWithContentDescription("Delete London").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(0, deletes)

        composeRule.onNodeWithText("Delete").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, deletes)
    }
}
