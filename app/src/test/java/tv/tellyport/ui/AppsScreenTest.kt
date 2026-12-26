package tv.tellyport.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-xhdpi")
class AppsScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val assigned = mutableListOf<Pair<String, String?>>()

    private fun profile(id: String, name: String, vararg packages: String) = RegionalProfile(
        id = id,
        name = name,
        regionCode = "UK",
        latitude = 51.5,
        longitude = -0.12,
        vpnBackend = VpnBackend.MULLVAD,
        tunnelName = "tunnel",
        mappedPackages = packages.toList()
    )

    private val state = TellyportUiState(
        installedApps = listOf(
            InstalledTvApp(label = "Example Player", packageName = "com.example.player"),
            InstalledTvApp(label = "Example Music", packageName = "com.example.music")
        ),
        profiles = listOf(profile("uk", "London", "com.example.player"), profile("fr", "Paris"))
    )

    private var shown = 0

    private fun show(state: TellyportUiState = this.state, showApp: String? = null) {
        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
            TellyportTheme {
                AppsScreen(
                    state = state,
                    onBack = {},
                    onAssignAppToProfile = { pkg, _, id -> assigned += pkg to id },
                    onCreateProfile = {},
                    onDismissBanner = {},
                    showApp = showApp,
                    onShownApp = { shown++ }
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun select(text: String, index: Int = 0) {
        composeRule.onAllNodesWithText(text)[index].performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
    }

    @Test
    fun appsAreUnderEveryAssignedProfile_andTheRestDontSwitch() {
        val sharedProfiles = listOf(
            state.profiles[0],
            state.profiles[1].copy(mappedPackages = listOf("com.example.player")),
        )
        val apps = AppFuzzyMatcher.buildConfigurableAppList(state.installedApps, sharedProfiles)
        val sections = appSections(apps, sharedProfiles, searching = false)
        assertEquals(listOf("London", "Paris", null), sections.map { it.profile?.name })
        assertEquals(
            listOf(listOf("Example Player"), listOf("Example Player"), listOf("Example Music")),
            sections.map { section -> section.apps.map { it.label } }
        )
        // A profile with no match says nothing while searching.
        val found = appSections(AppFuzzyMatcher.filterAndRank(apps, "music"), state.profiles, searching = true)
        assertEquals(listOf(null), found.map { it.profile })
    }

    @Test
    fun selectingAnApp_focusesTheProfileItOpensWith() {
        show()
        select("Example Music")
        // The section's title, then the picker's option.
        composeRule.onNodeWithText("Opens with").assertExists()
        composeRule.onAllNodesWithText("Don't switch")[1].assertIsFocused().assertIsSelected()
    }

    @Test
    fun openedAtAnApp_focusesTheProfileItOpensWith() {
        show(showApp = "com.example.music")
        composeRule.onAllNodesWithText("Example Music").assertCountEquals(2)
        composeRule.onAllNodesWithText("Don't switch")[1].assertIsFocused().assertIsSelected()
        assertEquals(1, shown)
    }

    @Test
    fun openedAtAnApp_waitsForTheAppsToLoad() {
        show(state.copy(isLoadingInstalledApps = true), showApp = "com.example.music")
        assertEquals(0, shown)
    }

    @Test
    fun openedAtAnAppThatIsntHere_showsTheList() {
        show(showApp = "com.example.gone")
        composeRule.onAllNodesWithText("Example Player").assertCountEquals(2)
        assertEquals(1, shown)
    }

    @Test
    fun openedAtAnApp_withoutProfiles_focusesNewProfile() {
        show(state.copy(profiles = emptyList()), showApp = "com.example.music")
        composeRule.onNodeWithText("New profile").assertIsFocused()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
    fun onAPhone_openedAtAnApp_showsItsProfiles() {
        show(showApp = "com.example.music")
        composeRule.onNodeWithText("Opens with").assertExists()
    }

    @Test
    fun choosingProfiles_togglesEachProfile_andDontSwitchClearsAll() {
        show()
        select("Example Player")
        select("London", index = 1)
        select("Paris", index = 1)
        select("Don't switch", index = 1)
        assertEquals(
            listOf("com.example.player" to "uk", "com.example.player" to "fr", "com.example.player" to null),
            assigned
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
    fun onAPhone_theProfilesOpenOverTheApps() {
        show()
        composeRule.onAllNodesWithText("Opens with").assertCountEquals(0)
        select("Example Player")
        composeRule.onNodeWithText("Opens with").assertExists()
    }

    @Test
    fun withoutProfiles_offersANewOne() {
        show(state.copy(profiles = emptyList()))
        composeRule.onNodeWithText("New profile").assertExists()
    }
}
