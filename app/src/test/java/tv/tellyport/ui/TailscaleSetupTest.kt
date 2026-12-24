package tv.tellyport.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.ui.theme.TellyportTheme
import tv.tellyport.vpn.EmbeddedTailscaleAuthState
import tv.tellyport.vpn.EmbeddedTailscaleStatus
import tv.tellyport.vpn.TailscaleExitNode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TailscaleSetupTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val opened = mutableListOf<String>()
    private val signIns = mutableListOf<String?>()
    private val added = mutableListOf<TailscaleExitNode>()
    private var auth by mutableStateOf<EmbeddedTailscaleAuthState>(EmbeddedTailscaleAuthState.LoggedOut)
    private var keyExpiry by mutableStateOf<Long?>(null)
    private val signInUrl = "https://login.tailscale.com/a/0123456789"
    private val day = 24L * 60 * 60 * 1000

    private fun show(profiles: List<tv.tellyport.data.RegionalProfile> = Samples.profiles(), now: Long = 0L) {
        composeRule.setContent {
            CompositionLocalProvider(LocalUriHandler provides object : UriHandler {
                override fun openUri(uri: String) {
                    opened += uri
                }
            }) {
                TellyportTheme {
                    Column {
                        BuiltInTailscaleSection(
                            state = TellyportUiState(
                                profiles = profiles,
                                embeddedTailscaleStatus = EmbeddedTailscaleStatus(
                                    engineAvailable = true,
                                    vpnPermissionGranted = true,
                                    authState = auth,
                                    keyExpiryEpochMs = keyExpiry
                                )
                            ),
                            onRequestVpnPermission = {},
                            onSignIn = { signIns += it },
                            onSignOut = {},
                            onAddProfileForExitNode = { added += it },
                            nowEpochMs = now
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun onAPhone_signingInOpensTheSignInPageInTheBrowser() {
        show()
        composeRule.onNodeWithText("Sign in").performClick()
        assertEquals(listOf<String?>(null), signIns)

        auth = EmbeddedTailscaleAuthState.NeedsLogin(signInUrl)
        composeRule.waitForIdle()

        assertEquals(listOf(signInUrl), opened)
        // No QR code to scan: this is the phone that signs in.
        composeRule.onAllNodesWithContentDescription("Tailscale sign-in QR code").assertCountEquals(0)
        composeRule.onNodeWithText("Open sign-in page").performClick()
        assertEquals(listOf(signInUrl, signInUrl), opened)
    }

    @Test
    fun onAPhone_theSignInPageNeverOpensUnasked() {
        auth = EmbeddedTailscaleAuthState.NeedsLogin(signInUrl)
        show()
        assertTrue(opened.isEmpty())
        composeRule.onAllNodesWithText("Open sign-in page").assertCountEquals(1)
    }

    @Test
    fun onAPhone_otherWaysToSignInOffersTheQrCodeAndAnAuthKey() {
        auth = EmbeddedTailscaleAuthState.NeedsLogin(signInUrl)
        show()
        composeRule.onAllNodesWithText("Auth key").assertCountEquals(0)

        composeRule.onNodeWithText("Other ways to sign in").performClick()

        composeRule.onAllNodesWithText("Auth key").assertCountEquals(1)
        composeRule.onAllNodesWithContentDescription("Tailscale sign-in QR code").assertCountEquals(1)
    }

    @Test
    @Config(qualifiers = "television")
    fun onATv_signingInShowsAQrCodeAndOpensNothing() {
        show()
        composeRule.onNodeWithText("Sign in").performClick()
        auth = EmbeddedTailscaleAuthState.NeedsLogin(signInUrl)
        composeRule.waitForIdle()

        assertTrue(opened.isEmpty())
        composeRule.onAllNodesWithContentDescription("Tailscale sign-in QR code").assertCountEquals(1)
        composeRule.onAllNodesWithText(signInUrl).assertCountEquals(1)
        composeRule.onAllNodesWithText("Open sign-in page").assertCountEquals(0)
    }

    @Test
    fun exitNodes_markOfflineOnesAndOfferAProfileForUnusedOnes() {
        val relative = TailscaleExitNode("n3", "example-relative-pc", online = true)
        auth = signedIn(
            TailscaleExitNode("n1", "nyc-exit", "US", "New York", online = false),
            relative
        )
        show()

        composeRule.onAllNodesWithText("New York, United States · Offline · In New York", substring = true).assertCountEquals(1)
        // The New York profile uses nyc-exit, so only the other node offers a profile.
        composeRule.onAllNodesWithText("Add profile").assertCountEquals(1)
        composeRule.onNodeWithText("Add profile").performClick()
        assertEquals(listOf(relative), added)
    }

    @Test
    fun noExitNodes_saysWhatToAskForWithAGuide() {
        auth = signedIn()
        show()
        composeRule.onAllNodesWithText("No exit nodes yet", substring = true).assertCountEquals(1)
        composeRule.onAllNodesWithContentDescription("QR code for the guide to sharing an exit node").assertCountEquals(1)
    }

    @Test
    fun signIn_saysWhenItEnds() {
        auth = signedIn()
        keyExpiry = 100 * day
        show(now = 10 * day)
        composeRule.onAllNodesWithText("Signed in until", substring = true).assertCountEquals(1)
        composeRule.onAllNodesWithText("Sign in again").assertCountEquals(0)
    }

    @Test
    fun signIn_offersToSignInAgainInTheLastTwoWeeks() {
        auth = signedIn()
        keyExpiry = 100 * day
        show(now = 90 * day)
        composeRule.onAllNodesWithText("Sign-in ends", substring = true).assertCountEquals(1)
        composeRule.onAllNodesWithText("Sign in again").assertCountEquals(1)
    }

    @Test
    fun onAPhone_signingInAgainOpensTheSignInPageAndStaysSignedIn() {
        auth = signedIn()
        keyExpiry = 100 * day
        show(now = 90 * day)
        composeRule.onNodeWithText("Sign in again").performClick()

        auth = signedIn().copy(renewalUrl = signInUrl)
        composeRule.waitForIdle()

        assertEquals(listOf(signInUrl), opened)
        composeRule.onAllNodesWithText("Signed in as", substring = true).assertCountEquals(1)
        composeRule.onAllNodesWithText("Open sign-in page").assertCountEquals(1)
    }

    @Test
    fun expiredSignIn_saysItEndedWhileSignedOut() {
        keyExpiry = day
        show(now = 2 * day)
        composeRule.onAllNodesWithText("Sign-in has ended", substring = true).assertCountEquals(1)
        composeRule.onAllNodesWithText("Sign in").assertCountEquals(1)
    }

    @Test
    fun signInNotice_onlyWithinTwoWeeksOrOnceEnded() {
        assertNull(tailscaleSignInNotice(status(signedIn(), null), nowEpochMs = 0L))
        assertNull(tailscaleSignInNotice(status(signedIn(), 15 * day), nowEpochMs = 0L))
        assertEquals(TailscaleSignInNotice.EndsSoon(14 * day), tailscaleSignInNotice(status(signedIn(), 14 * day), nowEpochMs = 0L))
        assertEquals(TailscaleSignInNotice.Ended, tailscaleSignInNotice(status(signedIn(), day), nowEpochMs = day))
        assertNull(tailscaleSignInNotice(status(EmbeddedTailscaleAuthState.LoggedOut, null), nowEpochMs = 0L))
        // Expired: Tailscale reads as signed out, and the expiry says why.
        assertEquals(TailscaleSignInNotice.Ended, tailscaleSignInNotice(status(EmbeddedTailscaleAuthState.LoggedOut, day), nowEpochMs = day))
        // Not yet expired but signed out (signed out by hand): nothing to warn about.
        assertNull(tailscaleSignInNotice(status(EmbeddedTailscaleAuthState.LoggedOut, 5 * day), nowEpochMs = 0L))
    }

    private fun signedIn(vararg nodes: TailscaleExitNode) = EmbeddedTailscaleAuthState.LoggedIn(
        nodeName = "living-room-tv",
        tailnetName = "example.ts.net",
        exitNodes = nodes.toList()
    )

    private fun status(auth: EmbeddedTailscaleAuthState, expiry: Long?) =
        EmbeddedTailscaleStatus(engineAvailable = true, authState = auth, keyExpiryEpochMs = expiry)
}
