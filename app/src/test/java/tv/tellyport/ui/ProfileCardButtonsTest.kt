package tv.tellyport.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.semantics.SemanticsActions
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
@Config(sdk = [34], qualifiers = "w960dp-h2400dp-xhdpi")
class ProfileCardButtonsTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun cards_haveNoDelete_andUnconfiguredOnesOneButton() {
        composeRule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = Samples.active(),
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
        composeRule.onAllNodesWithContentDescription("Delete", substring = true).assertCountEquals(0)
        val profiles = Samples.active().profiles
        val configured = profiles.count { it.vpnBackend != tv.tellyport.data.VpnBackend.UNCONFIGURED }
        // Edit only on configured cards; unconfigured ones show Set up, which opens the editor.
        composeRule.onAllNodesWithText("Edit").assertCountEquals(configured)
        composeRule.onAllNodesWithText("Set up").assertCountEquals(profiles.size - configured)
        // The flag names the country for a screen reader.
        composeRule.onAllNodesWithContentDescription("United Kingdom").assertCountEquals(1)
    }

    @Test
    fun editor_deletesTheProfileAfterTwoPresses() {
        val profile = Samples.profiles()[1]
        var deleted: String? = null
        composeRule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = profile,
                    allProfiles = Samples.profiles(),
                    installedApps = Samples.apps(),
                    onSave = { },
                    onCancel = {},
                    onDelete = { deleted = it.id }
                )
            }
        }
        composeRule.onNodeWithContentDescription("Delete ${profile.name}")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Delete").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(profile.id, deleted)
    }

    @Test
    fun withTapToOpenOff_aProfilesAppsAreOnlyShown() {
        composeRule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = Samples.active().copy(openAppsOnTap = false),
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
        composeRule.onAllNodesWithContentDescription("Open Paramount+ in New York").assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription("Paramount+").assertCountEquals(1)
    }

    @Test
    fun aProfilesApps_openFromItsCard_onceItHasAVpn() {
        var opened: Pair<String, String>? = null
        composeRule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = Samples.active(),
                    onActivateProfile = {},
                    onDisconnectAll = {},
                    onOpenApp = { profile, pkg -> opened = profile.id to pkg },
                    onCreateProfile = {},
                    onEditProfile = {},
                    onOpenSettings = {},
                    onOpenSetup = {},
                    onDismissBanner = {}
                )
            }
        }
        composeRule.onNodeWithContentDescription("Open Paramount+ in New York")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals("preset-ny" to "com.cbs.ott", opened)
        // Sydney has no VPN yet, so its app is only shown.
        composeRule.onAllNodesWithContentDescription("Open Stan", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription("Stan").assertCountEquals(1)
    }

    @Test
    fun everyAppGetsAnOpenButton_notJustTheFirstFew() {
        val apps = listOf("com.cbs.ott", "bbc.iplayer.android", "com.amazon.avod.thirdpartyclient", "au.com.stan.and")
        val active = Samples.active()
        val state = active.copy(
            profiles = active.profiles.map { if (it.id == "preset-ny") it.copy(mappedPackages = apps) else it }
        )
        composeRule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = state,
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
        composeRule.onAllNodesWithContentDescription("in New York", substring = true).assertCountEquals(4)
    }

    private fun dashboardFor(
        state: TellyportUiState,
        onActivate: (tv.tellyport.data.RegionalProfile) -> Unit,
        onOpenApp: (tv.tellyport.data.RegionalProfile, String) -> Unit
    ) {
        composeRule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = state,
                    onActivateProfile = onActivate,
                    onDisconnectAll = {},
                    onOpenApp = onOpenApp,
                    onCreateProfile = {},
                    onEditProfile = {},
                    onOpenSettings = {},
                    onOpenSetup = {},
                    onDismissBanner = {}
                )
            }
        }
    }

    @Test
    fun activatingAProfileWithSeveralApps_asksWhichToOpen() {
        var opened: Pair<String, String>? = null
        var activated: tv.tellyport.data.RegionalProfile? = null
        // New York has Paramount+ and YouTube TV.
        val active = Samples.active()
        val state = active.copy(profiles = active.profiles.map { it.copy(autoLaunchApp = true) })
        dashboardFor(state, onActivate = { activated = it }, onOpenApp = { p, pkg -> opened = p.id to pkg })
        composeRule.onNodeWithText("Activate").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(null, activated)
        composeRule.onNodeWithText("Open which app in New York?").assertExists()
        composeRule.onNodeWithText("YouTube TV").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals("preset-ny" to "com.google.android.apps.youtube.unplugged", opened)
        composeRule.onAllNodesWithText("Open which app in New York?").assertCountEquals(0)

        // Or just switch, opening nothing.
        composeRule.onNodeWithText("Activate").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Just switch").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals("preset-ny", activated?.id)
        assertEquals(false, activated?.autoLaunchApp)
    }

    @Test
    fun activatingAProfileWithSeveralApps_justSwitchesByDefault() {
        var activated: tv.tellyport.data.RegionalProfile? = null
        dashboardFor(Samples.active(), onActivate = { activated = it }, onOpenApp = { _, _ -> })
        composeRule.onNodeWithText("Activate").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Open which app", substring = true).assertCountEquals(0)
        assertEquals("preset-ny", activated?.id)
        assertEquals(false, activated?.autoLaunchApp)
    }

    @Test
    fun activatingAProfileWithOneApp_opensIt_withoutAsking() {
        var activated: tv.tellyport.data.RegionalProfile? = null
        val active = Samples.active()
        val state = active.copy(
            profiles = active.profiles.map { if (it.id == "preset-ny") it.copy(mappedPackages = listOf("com.cbs.ott"), autoLaunchApp = true) else it }
        )
        dashboardFor(state, onActivate = { activated = it }, onOpenApp = { _, _ -> })
        composeRule.onNodeWithText("Activate").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals("preset-ny", activated?.id)
        assertEquals(true, activated?.autoLaunchApp)
        composeRule.onAllNodesWithText("Open which app", substring = true).assertCountEquals(0)
    }
}
