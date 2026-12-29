package tv.tellyport.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ProfileEditorInstalledAppsTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun installedAppsStartCollapsed_andEveryInstalledAppIsListedWhenExpanded() {
        val apps = (1..40).map { InstalledTvApp("Example app $it", "com.example.app$it") }
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = null,
                    allProfiles = emptyList(),
                    installedApps = apps,
                    onSave = { },
                    onCancel = {}
                )
            }
        }
        assertEquals(0, rule.onAllNodesWithText(apps.first().label).fetchSemanticsNodes().size)

        rule.onNodeWithText("Installed apps").performScrollTo().performClick()
        apps.forEach { assertEquals(it.label, 1, rule.onAllNodesWithText(it.label).fetchSemanticsNodes().size) }

        rule.onNodeWithText("Installed apps").performScrollTo().performClick()
        assertEquals(0, rule.onAllNodesWithText(apps.first().label).fetchSemanticsNodes().size)
    }
}
