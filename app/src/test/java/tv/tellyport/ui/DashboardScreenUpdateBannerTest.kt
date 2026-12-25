package tv.tellyport.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.ui.theme.TellyportTheme
import tv.tellyport.update.AvailableAppUpdate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-xhdpi")
class DashboardScreenUpdateBannerTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun updateBanner_displaysAndTriggersPlayStoreAndDismissCallbacks() {
        var openedPlayStore = false
        var dismissed = false

        composeRule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = TellyportUiState(
                        availableUpdate = AvailableAppUpdate(
                            latestVersionCode = 99,
                            tagName = "v99",
                            releaseUrl = "https://github.com/mikelward/tellyport/releases/tag/v99"
                        )
                    ),
                    onActivateProfile = {},
                    onDisconnectAll = {},
                    onCreateProfile = {},
                    onEditProfile = {},
                    onOpenSettings = {},
                    onOpenSetup = {},
                    onOpenPlayStore = { openedPlayStore = true },
                    onDismissUpdateBanner = { dismissed = true },
                    onDismissBanner = {}
                )
            }
        }

        composeRule.onNodeWithText("Update available (v99)").assertIsDisplayed()
        composeRule.onNodeWithText("Update in Play Store")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Dismiss")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)

        assertTrue(openedPlayStore)
        assertTrue(dismissed)
    }

    @Test
    fun dismissingTheBanner_leavesTheDotOnSettings() {
        composeRule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = TellyportUiState(
                        availableUpdate = AvailableAppUpdate(99, "v99", "https://github.com/mikelward/tellyport/releases/tag/v99"),
                        updateBannerDismissed = true
                    ),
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

        composeRule.onNodeWithText("Update in Play Store").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Settings, update available").assertIsDisplayed()
    }

    @Test
    fun updateBanner_hiddenWhenNoUpdateAvailable() {
        composeRule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = TellyportUiState(availableUpdate = null),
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

        composeRule.onNodeWithText("Update in Play Store").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Settings").assertIsDisplayed()
    }
}
