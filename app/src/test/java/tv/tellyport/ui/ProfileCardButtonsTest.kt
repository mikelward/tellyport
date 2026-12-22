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
                    onOpenAppConfigurator = {},
                    onOpenWorldCityPicker = {},
                    onCreateProfile = {},
                    onEditProfile = {},
                    onOpenDiagnostics = {},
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
        // London is active, so no Stop all beside the card's own Stop.
        composeRule.onAllNodesWithText("Stop all").assertCountEquals(0)
        composeRule.onAllNodesWithText("United Kingdom").assertCountEquals(1)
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
                    currentWgRemoteControlKey = "",
                    onSave = { _, _ -> },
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
    fun aProfilesApps_openFromItsCard_onceItHasAVpn() {
        var opened: Pair<String, String>? = null
        composeRule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = Samples.active(),
                    onActivateProfile = {},
                    onDisconnectAll = {},
                    onOpenApp = { profile, pkg -> opened = profile.id to pkg },
                    onOpenAppConfigurator = {},
                    onOpenWorldCityPicker = {},
                    onCreateProfile = {},
                    onEditProfile = {},
                    onOpenDiagnostics = {},
                    onDismissBanner = {}
                )
            }
        }
        composeRule.onNodeWithContentDescription("Open Paramount+ in New York")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals("preset-ny" to "com.cbs.ott", opened)
        // Sydney has no VPN yet, so its app is only named.
        composeRule.onAllNodesWithContentDescription("Open Stan", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("Stan").assertCountEquals(1)
    }

    @Test
    fun everyAppGetsAnOpenButton_notJustTheFirstFew() {
        val apps = listOf("com.cbs.ott", "uk.co.bbc.iplayer", "com.amazon.avod.thirdpartyclient", "au.com.stan.and")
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
                    onOpenAppConfigurator = {},
                    onOpenWorldCityPicker = {},
                    onCreateProfile = {},
                    onEditProfile = {},
                    onOpenDiagnostics = {},
                    onDismissBanner = {}
                )
            }
        }
        composeRule.onAllNodesWithContentDescription("in New York", substring = true).assertCountEquals(4)
    }
}
