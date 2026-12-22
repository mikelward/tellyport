package tv.tellyport.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-xhdpi")
// Real text measurement: without it, text takes no room.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WhichAppChoiceTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun onATv_everyAppAndJustSwitchCanBeReached_withManyApps() {
        val apps = (1..10).map { InstalledTvApp(label = "App $it", packageName = "com.example.app$it") }
        val profile = Samples.profiles().first { it.id == "preset-ny" }.copy(mappedPackages = apps.map { it.packageName })
        composeRule.setContent {
            TellyportTheme {
                // About what a dialog gets on a 540dp-high TV.
                Box(Modifier.width(480.dp).height(480.dp)) {
                    WhichAppChoice(profile, AppNames(apps, profile.mappedPackages), {}, {}, {})
                }
            }
        }
        composeRule.onNodeWithText("Just switch").assertIsDisplayed()
        composeRule.onNodeWithText("App 10").performScrollTo().assertIsDisplayed()
    }
}
