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
        onChooseFirstVpn: (VpnBackend) -> Unit = {}
    ) {
        composeRule.setContent {
            val inputMode = LocalInputModeManager.current
            LaunchedEffect(Unit) { inputMode.requestInputMode(InputMode.Keyboard) }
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
                    onDismissBanner = {},
                    onChooseFirstVpn = onChooseFirstVpn,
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
        composeRule.onNodeWithText("WG Tunnel").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf(VpnBackend.WG_TUNNEL), chosen)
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
        listOf("Connecting VPN", "Setting location", "Checking country", "Opening the app").forEach {
            composeRule.onNodeWithText(it).assertExists()
        }
    }
}
