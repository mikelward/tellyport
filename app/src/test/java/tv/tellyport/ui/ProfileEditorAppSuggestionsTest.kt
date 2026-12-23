package tv.tellyport.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.WorldCityCatalog
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ProfileEditorAppSuggestionsTest {

    @get:Rule
    val rule = createComposeRule()

    private val saved = mutableListOf<RegionalProfile>()

    private fun newBostonProfile(others: List<RegionalProfile>) {
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = null,
                    initialCity = WorldCityCatalog.cities.first { it.name == "Boston" },
                    allProfiles = others,
                    installedApps = emptyList(),
                    currentWgRemoteControlKey = "",
                    onSave = { profile, _ -> saved += profile },
                    onCancel = {}
                )
            }
        }
    }

    @Test
    fun afterDeletingNewYork_oneTapGivesBostonItsApps() {
        val newYork = Samples.profiles().first { it.id == "preset-ny" }
        newBostonProfile(Samples.profiles() - newYork)

        rule.onNodeWithText("Popular apps: United States").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Select all").performScrollTo().performClick()
        rule.onNodeWithText("Save").performScrollTo().performClick()
        rule.waitForIdle()

        val apps = saved.single().mappedPackages
        assertTrue(apps.containsAll(newYork.mappedPackages))
        // London still has Prime Video, and British apps aren't suggested here.
        assertFalse("com.amazon.avod.thirdpartyclient" in apps)
        assertFalse("air.ITVMobilePlayer" in apps)
    }

    @Test
    fun selectAll_pressedAgain_takesThemOff() {
        newBostonProfile(emptyList())
        rule.onNodeWithText("Select all").performScrollTo().performClick()
        rule.onNodeWithText("Select all").performScrollTo().performClick()
        rule.onNodeWithText("Save").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(emptyList<String>(), saved.single().mappedPackages)
    }

    @Test
    fun otherCountriesApps_showOnceAskedFor() {
        newBostonProfile(emptyList())
        rule.onNodeWithText("Kayo Sports").assertDoesNotExist()
        rule.onNodeWithText("Other popular apps").performScrollTo().performClick()
        rule.onNodeWithText("Kayo Sports").performScrollTo().performClick()
        rule.onNodeWithText("Save").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("au.com.kayosports", "au.com.kayosports.tv"), saved.single().mappedPackages)
    }

    @Test
    fun delete_isInReachWithoutScrolling() {
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = Samples.profiles()[0],
                    allProfiles = Samples.profiles(),
                    installedApps = emptyList(),
                    currentWgRemoteControlKey = "",
                    onSave = { _, _ -> },
                    onCancel = {},
                    onDelete = {}
                )
            }
        }
        rule.onNodeWithContentDescription("Delete New York").assertIsDisplayed()
    }
}
