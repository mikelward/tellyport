package tv.tellyport.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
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
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ProfileEditorMullvadTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun signedOut_signsInWithoutLeavingTheEditor() {
        val signIns = mutableListOf<String>()
        var message by mutableStateOf<String?>("Something said before the editor opened")
        val london = Samples.profiles()[1].copy(vpnBackend = VpnBackend.MULLVAD, tunnelName = null, mullvadLocation = null)
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = london,
                    allProfiles = Samples.profiles(),
                    installedApps = Samples.apps(),
                    onSave = {},
                    onCancel = {},
                    mullvadSignedIn = false,
                    mullvadSignInMessage = message,
                    onSignInMullvad = { signIns += it }
                )
            }
        }
        rule.onNodeWithText("Sign in to Mullvad to choose a city.").performScrollTo().assertExists()
        rule.onNodeWithText("Something said before the editor opened").assertDoesNotExist()

        rule.onNodeWithText("Account number").performScrollTo().performTextInput("1234 1234 1234 1234")
        rule.onNodeWithText("Sign in").performScrollTo().performClick()
        assertEquals(listOf("1234 1234 1234 1234"), signIns)

        message = "That isn't a Mullvad account number."
        rule.onNodeWithText("That isn't a Mullvad account number.").performScrollTo().assertExists()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun signedOut_sendsTheAccountFromThePhoneAndStopsWhenTheEditorCloses() {
        var phone by mutableStateOf<PhoneEntryState>(PhoneEntryState.Off)
        var signedIn by mutableStateOf(false)
        var open by mutableStateOf(true)
        var stops = 0
        val london = Samples.profiles()[1].copy(vpnBackend = VpnBackend.MULLVAD, tunnelName = null, mullvadLocation = null)
        rule.setContent {
            TellyportTheme {
                if (open) {
                    ProfileEditorScreen(
                        existingProfile = london,
                        allProfiles = Samples.profiles(),
                        installedApps = Samples.apps(),
                        onSave = {},
                        onCancel = {},
                        mullvadSignedIn = signedIn,
                        phoneEntry = phone,
                        onStartPhoneEntry = { phone = PhoneEntryState.Starting },
                        onStopPhoneEntry = { stops++; phone = PhoneEntryState.Off }
                    )
                }
            }
        }
        rule.onNodeWithText("Send from phone").performScrollTo().performClick()
        rule.onNodeWithText("Send from phone").assertDoesNotExist()
        assertEquals(PhoneEntryState.Starting, phone)

        // The phone is still waiting for the TV's reply when the sign-in lands.
        signedIn = true
        rule.waitForIdle()
        assertEquals(0, stops)

        open = false
        rule.waitForIdle()
        assertEquals(1, stops)
    }

    @Test
    fun aCompanyChosenForTheNearestCity_isSavedWithIt() {
        val saved = mutableListOf<RegionalProfile>()
        val london = Samples.profiles()[1].copy(vpnBackend = VpnBackend.MULLVAD, tunnelName = null, mullvadLocation = null)
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = london,
                    allProfiles = Samples.profiles(),
                    installedApps = Samples.apps(),
                    onSave = { profile -> saved += profile },
                    onCancel = {},
                    setUpBackends = setOf(VpnBackend.MULLVAD),
                    mullvadSignedIn = true,
                    mullvadRelays = Samples.sampleRelays()
                )
            }
        }
        rule.onNodeWithText("Example Hosting (2)").performScrollTo().performClick()
        rule.onAllNodesWithText("Save").onFirst().performClick()
        rule.waitForIdle()
        assertEquals("gb-lon", saved.single().mullvadLocation)
        assertEquals("Example Hosting", saved.single().mullvadProvider)
    }

    @Test
    fun aCompanyTheCityNoLongerHas_canBeCleared() {
        val saved = mutableListOf<RegionalProfile>()
        val london = Samples.profiles()[1].copy(
            vpnBackend = VpnBackend.MULLVAD, tunnelName = null,
            mullvadLocation = "gb-lon", mullvadProvider = "Gone Hosting"
        )
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = london,
                    allProfiles = Samples.profiles(),
                    installedApps = Samples.apps(),
                    onSave = { profile -> saved += profile },
                    onCancel = {},
                    setUpBackends = setOf(VpnBackend.MULLVAD),
                    mullvadSignedIn = true,
                    mullvadRelays = Samples.sampleRelays()
                )
            }
        }
        rule.onNodeWithText("Gone Hosting (0)").performScrollTo()
        rule.onNodeWithText("Any").performScrollTo().performClick()
        rule.onAllNodesWithText("Save").onFirst().performClick()
        rule.waitForIdle()
        assertEquals(null, saved.single().mullvadProvider)
    }

    @Test
    fun initialBackendMullvad_startsWithMullvadSelected() {
        val saved = mutableListOf<RegionalProfile>()
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = null,
                    initialCity = tv.tellyport.data.WorldCityCatalog.cities.first { it.name == "New York City" || it.name == "New York" },
                    initialBackend = VpnBackend.MULLVAD,
                    allProfiles = Samples.profiles(),
                    installedApps = Samples.apps(),
                    onSave = { profile -> saved += profile },
                    onCancel = {},
                    setUpBackends = setOf(VpnBackend.MULLVAD),
                    mullvadSignedIn = true,
                    mullvadRelays = Samples.sampleRelays()
                )
            }
        }
        rule.onNodeWithText("Name").performScrollTo().performTextInput("US East")
        rule.onAllNodesWithText("Save").onLast().performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(VpnBackend.MULLVAD, saved.single().vpnBackend)
        assertEquals("us-nyc", saved.single().mullvadLocation)
    }

    @Test
    fun switchingFromWireGuardToMullvad_retainsImportedWireGuardServers() {
        val saved = mutableListOf<RegionalProfile>()
        val imported = listOf(
            tv.tellyport.data.WireGuardServer(
                name = "uk-home",
                config = "[Interface]\nPrivateKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=\n"
            )
        )
        val london = Samples.profiles()[1].copy(
            vpnBackend = VpnBackend.WIREGUARD,
            tunnelName = null,
            servers = imported
        )
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = london,
                    allProfiles = Samples.profiles(),
                    installedApps = Samples.apps(),
                    onSave = { profile -> saved += profile },
                    onCancel = {},
                    setUpBackends = setOf(VpnBackend.WIREGUARD, VpnBackend.MULLVAD),
                    mullvadSignedIn = true,
                    mullvadRelays = Samples.sampleRelays()
                )
            }
        }
        rule.onNodeWithText("Mullvad").performScrollTo().performClick()
        rule.onAllNodesWithText("Save").onFirst().performClick()
        rule.waitForIdle()
        assertEquals(VpnBackend.MULLVAD, saved.single().vpnBackend)
        assertEquals("gb-lon", saved.single().mullvadLocation)
        assertEquals(imported, saved.single().servers)
    }

    @Test
    fun switchingFromMullvadToWireGuard_retainsMullvadSelection() {
        val saved = mutableListOf<RegionalProfile>()
        val imported = listOf(
            tv.tellyport.data.WireGuardServer(
                name = "uk-home",
                config = "[Interface]\nPrivateKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=\n"
            )
        )
        val london = Samples.profiles()[1].copy(
            vpnBackend = VpnBackend.MULLVAD,
            tunnelName = null,
            servers = imported,
            mullvadLocation = "gb-lon",
            mullvadProvider = "Example Hosting"
        )
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = london,
                    allProfiles = Samples.profiles(),
                    installedApps = Samples.apps(),
                    onSave = { profile -> saved += profile },
                    onCancel = {},
                    setUpBackends = setOf(VpnBackend.WIREGUARD, VpnBackend.MULLVAD),
                    mullvadSignedIn = true,
                    mullvadRelays = Samples.sampleRelays()
                )
            }
        }
        rule.onNodeWithText("WireGuard").performScrollTo().performClick()
        rule.onAllNodesWithText("Save").onFirst().performClick()
        rule.waitForIdle()
        assertEquals(VpnBackend.WIREGUARD, saved.single().vpnBackend)
        assertEquals(imported, saved.single().servers)
        assertEquals("gb-lon", saved.single().mullvadLocation)
        assertEquals("Example Hosting", saved.single().mullvadProvider)
    }
}
