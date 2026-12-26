package tv.tellyport.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.WorldCityCatalog
import tv.tellyport.ui.theme.TellyportTheme

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class ProfileEditorCityFirstTest {

    @get:Rule
    val rule = createComposeRule()

    private val saved = mutableListOf<RegionalProfile>()

    private fun open(profile: RegionalProfile? = null) {
        lateinit var input: InputModeManager
        var shown by mutableStateOf(false)
        rule.setContent {
            input = LocalInputModeManager.current
            if (shown) TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = profile,
                    allProfiles = emptyList(),
                    installedApps = emptyList(),
                    onSave = { saved += it },
                    onCancel = {}
                )
            }
        }
        // A TV is already being driven by its remote when the page opens.
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        shown = true
        rule.waitForIdle()
    }

    private fun field(label: String) = rule.onNode(hasText(label) and hasSetTextAction())

    private fun choose(query: String, result: String) {
        field("Find city").performScrollTo().performTextReplacement(query)
        rule.onAllNodesWithText(result, substring = true).onFirst().performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun save() {
        rule.onAllNodesWithText("Save").onFirst().performScrollTo().performClick()
        rule.waitForIdle()
    }

    /** Typing into whatever has focus, as the remote's OK and the keyboard would. */
    private fun typeWhereFocused(text: String) {
        assertEquals(1, rule.onAllNodes(isFocused()).fetchSemanticsNodes().size)
        rule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        rule.waitForIdle()
        rule.onNode(isFocused() and hasSetTextAction()).performTextReplacement(text)
        rule.waitForIdle()
    }

    @Test
    fun aNewProfile_startsOnVpnChoice_andFindCityStillPrefillsName() {
        open()
        assertEquals(1, rule.onAllNodes(isFocused()).fetchSemanticsNodes().size)
        choose("sydney", "Sydney")
        save()
        assertEquals("Sydney", saved.single().name)
        assertEquals("AU", saved.single().regionCode)
    }

    @Test
    fun choosingACity_movesToTheName_toChangeIt() {
        open()
        choose("sydney", "Sydney")
        typeWhereFocused("Footy")
        // A name typed by hand stays when the city changes.
        choose("melbourne", "Melbourne")
        save()
        assertEquals("Footy", saved.single().name)
        assertEquals(-37.8, saved.single().latitude, 0.3)
    }

    @Test
    fun changingAnExistingProfilesCity_changesANameThatWasItsCity() {
        val brisbane = WorldCityCatalog.cities.first { it.name == "Brisbane" }
        open(
            RegionalProfile(
                id = "brisbane", name = brisbane.name, regionCode = "AU",
                latitude = brisbane.latitude, longitude = brisbane.longitude
            )
        )
        choose("melbourne", "Melbourne")
        save()
        assertEquals("Melbourne", saved.single().name)
    }

    @Test
    fun aNewProfileWithoutACity_isNotSaved() {
        open()
        field("Name").performScrollTo().performTextReplacement("Somewhere")
        save()
        assertTrue(saved.isEmpty())
        rule.onAllNodesWithText("Choose a city.").onFirst().assertExists()
    }

    @Test
    fun pickingNordVpnCityFirst_prefillsMockLocationAndMetroName() {
        val relays = tv.tellyport.vpn.NordVpnRelayList(
            relays = listOf(
                tv.tellyport.vpn.NordVpnRelay("uk1.nordvpn.com", "gb-london", "PUB", "203.0.113.1", load = 10)
            ),
            cities = listOf(
                tv.tellyport.vpn.NordVpnCity("gb-london", "London", "United Kingdom", "GB", 51.5074, -0.1278)
            ),
            fetchedAtEpochMs = 1_000L
        )
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = null,
                    allProfiles = emptyList(),
                    installedApps = emptyList(),
                    nordVpnSignedIn = true,
                    nordVpnRelays = relays,
                    initialBackend = tv.tellyport.data.VpnBackend.NORDVPN,
                    onSave = { saved += it },
                    onCancel = {}
                )
            }
        }
        rule.onNodeWithText("London, United Kingdom").performScrollTo().performClick()
        rule.waitForIdle()
        save()
        assertEquals("London", saved.single().name)
        assertEquals("UK", saved.single().regionCode)
        assertEquals("gb-london", saved.single().nordVpnLocation)
    }

    @Test
    fun autoDetectOnNewProfile_prefillsMetroNameAndCoords() {
        val detectedDrafts = mutableListOf<RegionalProfile>()
        var detection by mutableStateOf<EditorLocationDetection>(EditorLocationDetection.Idle)
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = null,
                    allProfiles = emptyList(),
                    installedApps = emptyList(),
                    locationDetection = detection,
                    autoDetectLocation = true,
                    onDetectLocation = { draft ->
                        detectedDrafts += draft
                        val place = tv.tellyport.data.ExitPlaces.placeFor(
                            tv.tellyport.data.VpnExit(city = "Kensington", countryCode = "GB", latitude = 51.50, longitude = -0.19)
                        )!!
                        detection = EditorLocationDetection.Found(place, seq = 1L)
                    },
                    onSave = { saved += it },
                    onCancel = {}
                )
            }
        }
        rule.onNodeWithText("No VPN").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(1, detectedDrafts.size)
        save()
        assertEquals("London", saved.single().name)
        assertEquals("UK", saved.single().regionCode)
    }

    @Test
    fun staleDetectionResult_isDiscardedAfterManualCitySelection() {
        var detection by mutableStateOf<EditorLocationDetection>(EditorLocationDetection.Idle)
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = null,
                    allProfiles = emptyList(),
                    installedApps = emptyList(),
                    locationDetection = detection,
                    autoDetectLocation = true,
                    onDetectLocation = { detection = EditorLocationDetection.Detecting },
                    onSave = { saved += it },
                    onCancel = {}
                )
            }
        }
        rule.onNodeWithText("No VPN").performScrollTo().performClick()
        rule.waitForIdle()
        // While detection is in flight, the user picks Sydney manually.
        choose("sydney", "Sydney")
        // Then the earlier London detection finishes late — it must not overwrite Sydney.
        val london = tv.tellyport.data.ExitPlaces.placeFor(
            tv.tellyport.data.VpnExit(city = "Kensington", countryCode = "GB", latitude = 51.50, longitude = -0.19)
        )!!
        detection = EditorLocationDetection.Found(london, seq = 1L)
        rule.waitForIdle()
        save()
        assertEquals("Sydney", saved.single().name)
        assertEquals("AU", saved.single().regionCode)
    }

    @Test
    fun changingVpnCityOnExistingProfile_preservesManualLocation() {
        val boston = WorldCityCatalog.cities.first { it.name == "Boston" }
        val relays = tv.tellyport.vpn.NordVpnRelayList(
            relays = listOf(
                tv.tellyport.vpn.NordVpnRelay("us1.nordvpn.com", "us-new-york", "PUB1", "203.0.113.1", load = 10),
                tv.tellyport.vpn.NordVpnRelay("us2.nordvpn.com", "us-chicago", "PUB2", "203.0.113.2", load = 10)
            ),
            cities = listOf(
                tv.tellyport.vpn.NordVpnCity("us-new-york", "New York", "United States", "US", 40.71, -74.01),
                tv.tellyport.vpn.NordVpnCity("us-chicago", "Chicago", "United States", "US", 41.88, -87.63)
            ),
            fetchedAtEpochMs = 1_000L
        )
        val existing = RegionalProfile(
            id = "boston",
            name = "Boston",
            regionCode = "US",
            latitude = boston.latitude,
            longitude = boston.longitude,
            vpnBackend = tv.tellyport.data.VpnBackend.NORDVPN,
            nordVpnLocation = "us-new-york"
        )
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = existing,
                    allProfiles = listOf(existing),
                    installedApps = emptyList(),
                    nordVpnSignedIn = true,
                    nordVpnRelays = relays,
                    onSave = { saved += it },
                    onCancel = {}
                )
            }
        }
        rule.onNodeWithText("Chicago").performScrollTo().performClick()
        rule.waitForIdle()
        save()
        assertEquals("Boston", saved.single().name)
        assertEquals(boston.latitude, saved.single().latitude, 0.01)
        assertEquals("us-chicago", saved.single().nordVpnLocation)
    }

    @Test
    fun externalVpnActive_skipsAutoDetectAndShowsWarning() {
        var detectCalls = 0
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = null,
                    allProfiles = emptyList(),
                    installedApps = emptyList(),
                    autoDetectLocation = true,
                    externalVpnActive = true,
                    onDetectLocation = { detectCalls++ },
                    onSave = { saved += it },
                    onCancel = {}
                )
            }
        }
        rule.onNodeWithText("No VPN").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(0, detectCalls)
        rule.onNodeWithText("Detecting will disconnect your current VPN.").performScrollTo().assertExists()
    }

    @Test
    fun detectingByHandWhileAnotherVpnIsOn_detectsOnce() {
        var detectCalls = 0
        var vpnOn by mutableStateOf(true)
        var detection by mutableStateOf<EditorLocationDetection>(EditorLocationDetection.Idle)
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = null,
                    allProfiles = emptyList(),
                    installedApps = emptyList(),
                    initialBackend = tv.tellyport.data.VpnBackend.NONE,
                    autoDetectLocation = true,
                    externalVpnActive = vpnOn,
                    locationDetection = detection,
                    onDetectLocation = {
                        detectCalls++
                        detection = EditorLocationDetection.Detecting
                    },
                    onSave = { saved += it },
                    onCancel = {}
                )
            }
        }
        rule.onNodeWithText("Detect location").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(1, detectCalls)

        // The other VPN is off by the time detection fails; that isn't a reason to try again.
        vpnOn = false
        rule.waitForIdle()
        detection = EditorLocationDetection.Failed("No answer")
        rule.waitForIdle()
        assertEquals(1, detectCalls)
    }

    @Test
    fun detecting_neverWarnsAboutItsOwnVpn() {
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = null,
                    allProfiles = emptyList(),
                    installedApps = emptyList(),
                    externalVpnActive = true,
                    locationDetection = EditorLocationDetection.Detecting,
                    onSave = { saved += it },
                    onCancel = {}
                )
            }
        }
        rule.onNodeWithText("No VPN").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Detecting location…").assertExists()
        rule.onNodeWithText("Detecting will disconnect your current VPN.").assertDoesNotExist()
    }

    @Test
    fun crossCountryVpnCityPickOnExistingProfile_updatesRegionAndVpnLocation() {
        val boston = WorldCityCatalog.cities.first { it.name == "Boston" }
        val relays = tv.tellyport.vpn.NordVpnRelayList(
            relays = listOf(
                tv.tellyport.vpn.NordVpnRelay("us1.nordvpn.com", "us-new-york", "PUB1", "203.0.113.1", load = 10),
                tv.tellyport.vpn.NordVpnRelay("jp1.nordvpn.com", "jp-tokyo", "PUB2", "203.0.113.2", load = 10)
            ),
            cities = listOf(
                tv.tellyport.vpn.NordVpnCity("us-new-york", "New York", "United States", "US", 40.71, -74.01),
                tv.tellyport.vpn.NordVpnCity("jp-tokyo", "Tokyo", "Japan", "JP", 35.68, 139.77)
            ),
            fetchedAtEpochMs = 1_000L
        )
        val existing = RegionalProfile(
            id = "boston",
            name = "Boston",
            regionCode = "US",
            latitude = boston.latitude,
            longitude = boston.longitude,
            vpnBackend = tv.tellyport.data.VpnBackend.NORDVPN,
            nordVpnLocation = "us-new-york"
        )
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = existing,
                    allProfiles = listOf(existing),
                    installedApps = emptyList(),
                    nordVpnSignedIn = true,
                    nordVpnRelays = relays,
                    onSave = { saved += it },
                    onCancel = {}
                )
            }
        }
        rule.onNodeWithText("All countries").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Japan", substring = true).performClick()
        rule.waitForIdle()
        save()
        assertEquals("JP", saved.single().regionCode)
        assertEquals("jp-tokyo", saved.single().nordVpnLocation)
        assertEquals("Tokyo", saved.single().name)
    }

    @Test
    fun closingAllCountriesPicker_restoresFocusInEditor() {
        val boston = WorldCityCatalog.cities.first { it.name == "Boston" }
        val relays = tv.tellyport.vpn.NordVpnRelayList(
            relays = listOf(
                tv.tellyport.vpn.NordVpnRelay("us1.nordvpn.com", "us-new-york", "PUB1", "203.0.113.1", load = 10),
                tv.tellyport.vpn.NordVpnRelay("jp1.nordvpn.com", "jp-tokyo", "PUB2", "203.0.113.2", load = 10)
            ),
            cities = listOf(
                tv.tellyport.vpn.NordVpnCity("us-new-york", "New York", "United States", "US", 40.71, -74.01),
                tv.tellyport.vpn.NordVpnCity("jp-tokyo", "Tokyo", "Japan", "JP", 35.68, 139.77)
            ),
            fetchedAtEpochMs = 1_000L
        )
        val existing = RegionalProfile(
            id = "boston",
            name = "Boston",
            regionCode = "US",
            latitude = boston.latitude,
            longitude = boston.longitude,
            vpnBackend = tv.tellyport.data.VpnBackend.NORDVPN,
            nordVpnLocation = "us-new-york"
        )
        lateinit var input: androidx.compose.ui.input.InputModeManager
        var shown by mutableStateOf(false)
        rule.setContent {
            input = androidx.compose.ui.platform.LocalInputModeManager.current
            if (shown) {
                TellyportTheme {
                    ProfileEditorScreen(
                        existingProfile = existing,
                        allProfiles = listOf(existing),
                        installedApps = emptyList(),
                        nordVpnSignedIn = true,
                        nordVpnRelays = relays,
                        onSave = { saved += it },
                        onCancel = {}
                    )
                }
            }
        }
        rule.runOnIdle { input.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard) }
        shown = true
        rule.waitForIdle()

        // Closing the picker via Back restores focus to All countries.
        rule.onNodeWithText("All countries").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Back").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("All countries").assertIsFocused()

        // Picking a city from the picker restores focus to the picked city chip.
        rule.onNodeWithText("All countries").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Japan", substring = true).performClick()
        rule.waitForIdle()
        rule.onNode(hasText("Tokyo") and !hasSetTextAction()).assertIsFocused()
    }

    @Test
    fun closingBrowseAllCities_restoresFocusInEditor() {
        lateinit var input: InputModeManager
        var shown by mutableStateOf(false)
        rule.setContent {
            input = LocalInputModeManager.current
            if (shown) {
                TellyportTheme {
                    ProfileEditorScreen(
                        existingProfile = null,
                        allProfiles = emptyList(),
                        installedApps = emptyList(),
                        onSave = { saved += it },
                        onCancel = {}
                    )
                }
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        shown = true
        rule.waitForIdle()

        rule.onNodeWithText("Browse cities").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Back").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Browse cities").assertIsFocused()
    }
}


