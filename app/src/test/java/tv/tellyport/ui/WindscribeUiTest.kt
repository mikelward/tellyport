package tv.tellyport.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.ActiveVpnSession
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.WindscribeAccount
import tv.tellyport.ui.theme.TellyportTheme
import tv.tellyport.vpn.WINDSCRIBE_LAZY_LOGIN_URL
import tv.tellyport.vpn.WindscribeCity
import tv.tellyport.vpn.WindscribeRelay
import tv.tellyport.vpn.WindscribeRelayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WindscribeUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val sampleAccount = WindscribeAccount(
        username = "alice",
        sessionAuthHash = "token",
        isPremium = true,
        deviceId = "dev-1",
        privateKey = "priv",
        publicKey = "pub",
        presharedKey = "psk",
        ipv4Address = "100.64.0.2/32"
    )

    private val sampleRelays = WindscribeRelayList(
        relays = listOf(
            WindscribeRelay("at-vienna-boltzmanngasse", "at-vienna", "Boltzmanngasse", "k1", "vie.example.net", active = true, premium = true),
            WindscribeRelay("at-vienna-hofburg", "at-vienna", "Hofburg", "k2", "vie2.example.net", active = true, premium = true)
        ),
        cities = listOf(
            WindscribeCity("at-vienna", "Vienna", "Austria", 48.21, 16.37)
        ),
        fetchedAtEpochMs = 1L
    )

    @Test
    fun settingsVpn_waitingForLazyLogin_showsQrAndCode() {
        var cancelled = false
        composeRule.setContent {
            TellyportTheme {
                SettingsScreen(
                    state = TellyportUiState(
                        windscribeLazyLogin = WindscribeLazyLoginUi.Waiting(
                            code = "XYZ789",
                            url = WINDSCRIBE_LAZY_LOGIN_URL
                        )
                    ),
                    page = SettingsPage.VPN,
                    onBack = {},
                    onRefresh = {},
                    onOpenDeveloperOptions = {},
                    onOpenAccessibilitySettings = {},
                    onRequestLocationPermission = {},
                    onRequestNotificationPermission = {},
                    onRequestShizukuPermission = {},
                    onOpenShizuku = {},
                    onOpenTailscale = {},
                    onCancelWindscribeSignIn = { cancelled = true },
                    onUpdateAutoDisconnect = { _, _ -> },
                    onToggleVerifyEgressCountry = {},
                    onSignInEmbeddedTailscale = {},
                    onSignOutEmbeddedTailscale = {},
                    onTestTailscaleConnect = {},
                    onTestTailscaleDisconnect = {},
                    onResetDefaultProfiles = {},
                    onDismissBanner = {}
                )
            }
        }

        composeRule.onNodeWithText("XYZ789").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Windscribe sign-in QR code").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        assertTrue(cancelled)
    }

    @Test
    fun settingsVpn_signedInWindscribe_showsUsernameAndAddProfile() {
        var addedProfile = false
        composeRule.setContent {
            TellyportTheme {
                SettingsScreen(
                    state = TellyportUiState(
                        windscribe = sampleAccount,
                        windscribeRelays = sampleRelays,
                        builtInVpnAllowed = true
                    ),
                    page = SettingsPage.VPN,
                    onBack = {},
                    onRefresh = {},
                    onOpenDeveloperOptions = {},
                    onOpenAccessibilitySettings = {},
                    onRequestLocationPermission = {},
                    onRequestNotificationPermission = {},
                    onRequestShizukuPermission = {},
                    onOpenShizuku = {},
                    onOpenTailscale = {},
                    onAddWindscribeProfile = { addedProfile = true },
                    onUpdateAutoDisconnect = { _, _ -> },
                    onToggleVerifyEgressCountry = {},
                    onSignInEmbeddedTailscale = {},
                    onSignOutEmbeddedTailscale = {},
                    onTestTailscaleConnect = {},
                    onTestTailscaleDisconnect = {},
                    onResetDefaultProfiles = {},
                    onDismissBanner = {}
                )
            }
        }

        composeRule.onNodeWithText("Signed in as alice").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("2 in 1 cities").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Add profile").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        assertTrue(addedProfile)
    }

    @Test
    fun profileEditor_savesWindscribeCity() {
        var saved: RegionalProfile? = null
        val existing = RegionalProfile(
            id = "at",
            name = "Austria",
            regionCode = "AT",
            latitude = 48.21,
            longitude = 16.37,
            vpnBackend = VpnBackend.UNCONFIGURED
        )
        composeRule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = existing,
                    allProfiles = listOf(existing),
                    installedApps = emptyList(),
                    windscribeSignedIn = true,
                    windscribeRelays = sampleRelays,
                    onSave = { saved = it },
                    onCancel = {}
                )
            }
        }

        composeRule.onNodeWithText("Windscribe").performScrollTo().performClick()
        composeRule.onNodeWithText("Vienna").performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithText("Save").onFirst().performScrollTo().performClick()

        assertNotNull(saved)
        assertEquals(VpnBackend.WINDSCRIBE, saved!!.vpnBackend)
        assertEquals("at-vienna", saved.windscribeLocation)
    }

    @Test
    fun dashboardHelpers_formatWindscribeBadgeAndDetectSpareServers() {
        val profile = RegionalProfile(
            id = "at",
            name = "Austria",
            regionCode = "AT",
            latitude = 48.21,
            longitude = 16.37,
            vpnBackend = VpnBackend.WINDSCRIBE,
            windscribeLocation = "at-vienna"
        )
        assertEquals("Windscribe • Vienna", vpnBadgeLabel(profile, null, sampleRelays))

        val state = TellyportUiState(
            profiles = listOf(profile),
            windscribe = sampleAccount,
            windscribeRelays = sampleRelays,
            activeSession = ActiveVpnSession(
                profileId = "at",
                vpnBackend = VpnBackend.WINDSCRIBE,
                tunnelName = "at-vienna-boltzmanngasse"
            )
        )
        assertEquals("at", profileWithSpareServers(state)?.id)
    }
}
