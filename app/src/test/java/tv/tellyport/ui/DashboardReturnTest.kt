package tv.tellyport.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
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
import tv.tellyport.data.VpnBackend
import tv.tellyport.ui.theme.TellyportTheme
import tv.tellyport.vpn.ActivationProgress
import tv.tellyport.vpn.ActivationStage

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h2400dp-xhdpi")
class DashboardReturnTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun show(
        state: TellyportUiState,
        focusProfileId: String? = null,
        onChooseFirstVpn: (VpnBackend) -> Unit = {},
        onSignInCloudSync: () -> Unit = {},
        onDismissCloudSyncSetup: () -> Unit = {},
        onEnableSyncVpnSecrets: () -> Unit = {}
    ) {
        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
            TellyportTheme {
                DashboardScreen(
                    state = state,
                    onActivateProfile = {},
                    onDisconnectAll = {},
                    onCreateProfile = {},
                    onEditProfile = {},
                    onOpenSettings = {},
                    onOpenSetup = {},
                    onDismissBanner = {},
                    onChooseFirstVpn = onChooseFirstVpn,
                    onSignInCloudSync = onSignInCloudSync,
                    onDismissCloudSyncSetup = onDismissCloudSyncSetup,
                    onEnableSyncVpnSecrets = onEnableSyncVpnSecrets,
                    focusProfileId = focusProfileId
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun afterEditing_theEditedCardHasFocus() {
        // Samples.profiles(): New York and London have VPNs, so each shows an Edit button.
        show(Samples.active(), focusProfileId = "preset-ny")
        composeRule.onAllNodesWithText("Edit")[0].assertIsFocused()
    }

    @Test
    fun firstRun_asksWhichVpn_andAppliesTheAnswer() {
        val chosen = mutableListOf<VpnBackend>()
        show(Samples.needsSetup(), onChooseFirstVpn = { chosen += it })
        composeRule.onNodeWithText("Which VPN do you use?").assertExists()
        composeRule.onNodeWithText("Mullvad").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf(VpnBackend.MULLVAD), chosen)
    }

    @Test
    fun firstRun_withCloudSyncAvailable_asksToSignInBeforeWhichVpn() {
        var signIns = 0
        var skips = 0
        show(
            Samples.needsSetup().copy(cloudSyncAvailable = true),
            onSignInCloudSync = { signIns += 1 },
            onDismissCloudSyncSetup = { skips += 1 }
        )
        composeRule.onNodeWithText("Already use Tellyport?").assertExists()
        composeRule.onNodeWithText("Which VPN do you use?").assertDoesNotExist()
        composeRule.onNodeWithText("Sign in with Google").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Set up without syncing").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, signIns)
        assertEquals(1, skips)
    }

    @Test
    fun afterSyncingMullvadProfiles_offersSyncVpnConfigsBeforeManualSetup() {
        var enabled = 0
        var dismissed = 0
        val newYork = tv.tellyport.data.ProfilePresets.defaultProfiles()[0]
        val london = tv.tellyport.data.ProfilePresets.defaultProfiles()[1]
        show(
            Samples.needsSetup().copy(
                cloudSyncAvailable = true,
                cloudSyncUser = tv.tellyport.data.SyncUser("uid-1", "alex@example.com"),
                cloudSyncStatus = tv.tellyport.data.SyncStatus.Synced(1_000L),
                profiles = listOf(
                    newYork.copy(vpnBackend = VpnBackend.NONE),
                    london.copy(vpnBackend = VpnBackend.MULLVAD, mullvadLocation = "gb-lon")
                )
            ),
            onEnableSyncVpnSecrets = { enabled += 1 },
            onDismissCloudSyncSetup = { dismissed += 1 }
        )
        composeRule.onNodeWithText("Sync your VPN sign-ins?").assertExists()
        composeRule.onNodeWithText("Which VPN do you use?").assertDoesNotExist()
        composeRule.onNodeWithText("Sync VPN sign-ins").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Not now").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, enabled)
        assertEquals(1, dismissed)
    }

    @Test
    fun configuredProfiles_areNotAskedAgain() {
        show(Samples.active())
        composeRule.onNodeWithText("Which VPN do you use?").assertDoesNotExist()
    }

    @Test
    fun switching_showsEachStage() {
        show(
            Samples.active().copy(
                activeSession = null,
                activationProgress = ActivationProgress.InProgress("preset-london", "Checking…", stage = ActivationStage.COUNTRY)
            )
        )
        listOf("Connecting", "Setting location", "Checking country", "Opening the app").forEach {
            composeRule.onNodeWithText(it).assertExists()
        }
    }
}
