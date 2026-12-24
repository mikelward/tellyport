package tv.tellyport.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.ui.theme.TellyportTheme
import tv.tellyport.vpn.EmbeddedTailscaleAuthState
import tv.tellyport.vpn.EmbeddedTailscaleStatus
import tv.tellyport.vpn.TailscaleExitNode

/** The main screen says when Built-in Tailscale's sign-in is ending, or an exit node is offline. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-xhdpi")
class DashboardTailscaleTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val day = 24L * 60 * 60 * 1000
    private val relative = RegionalProfile(
        name = "Example relative", regionCode = "AU", latitude = -33.87, longitude = 151.21,
        vpnBackend = VpnBackend.TAILSCALE_EMBEDDED, tunnelName = "sydney-relative"
    )

    private fun show(profiles: List<RegionalProfile>, expiry: Long?, online: Boolean = true, onRenew: () -> Unit = {}) {
        composeRule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = TellyportUiState(
                        profiles = profiles,
                        embeddedTailscaleStatus = EmbeddedTailscaleStatus(
                            engineAvailable = true,
                            vpnPermissionGranted = true,
                            authState = EmbeddedTailscaleAuthState.LoggedIn(
                                nodeName = "living-room-tv",
                                tailnetName = "example.ts.net",
                                exitNodes = listOf(TailscaleExitNode("n1", "sydney-relative", "AU", "Sydney", online))
                            ),
                            keyExpiryEpochMs = expiry
                        )
                    ),
                    onActivateProfile = {},
                    onDisconnectAll = {},
                    onCreateProfile = {},
                    onEditProfile = {},
                    onOpenSettings = {},
                    onOpenSetup = {},
                    onDismissBanner = {},
                    onRenewTailscaleSignIn = onRenew,
                    nowEpochMs = 0L
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun signInEndingWithinTwoWeeks_warnsAndOffersToSignInAgain() {
        var renewed = false
        show(listOf(relative), expiry = 5 * day, onRenew = { renewed = true })

        composeRule.onAllNodesWithText("Tailscale sign-in ends", substring = true).assertCountEquals(1)
        composeRule.onNodeWithText("Sign in again").performSemanticsAction(SemanticsActions.OnClick)
        assertTrue(renewed)
    }

    @Test
    fun signInEndingLater_saysNothing() {
        show(listOf(relative), expiry = 30 * day)
        composeRule.onAllNodesWithText("Tailscale sign-in", substring = true).assertCountEquals(0)
    }

    @Test
    fun signInEnding_withNoProfileUsingIt_saysNothing() {
        show(listOf(relative.copy(vpnBackend = VpnBackend.MULLVAD)), expiry = 5 * day)
        composeRule.onAllNodesWithText("Tailscale sign-in", substring = true).assertCountEquals(0)
    }

    @Test
    fun offlineExitNode_isSaidOnItsProfileCard() {
        show(listOf(relative), expiry = null, online = false)
        composeRule.onAllNodesWithText("Exit node offline").assertCountEquals(1)
    }

    @Test
    fun onlineExitNode_saysNothing() {
        show(listOf(relative), expiry = null)
        composeRule.onAllNodesWithText("Exit node offline").assertCountEquals(0)
    }
}
