package tv.tellyport.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.ActiveVpnSession
import tv.tellyport.data.ExitPlaces
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.VpnExit
import tv.tellyport.data.WorldCityCatalog
import tv.tellyport.ui.theme.TellyportTheme
import tv.tellyport.vpn.ActivationProgress
import tv.tellyport.vpn.VpnConnectionState

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ProfileEditorExitPlaceTest {

    @get:Rule
    val rule = createComposeRule()

    /** A relative's exit node, set up as New York, that turns out to come out in London. */
    private val relative = RegionalProfile(
        id = "relative",
        name = "Example relative",
        regionCode = "US",
        latitude = 40.7128,
        longitude = -74.0060,
        vpnBackend = VpnBackend.TAILSCALE_EMBEDDED,
        tunnelName = "example-exit"
    )
    private val inKensington = VpnExit(city = "Kensington", countryCode = "GB", latitude = 51.50, longitude = -0.19)
    private val inBrooklyn = VpnExit(city = "Brooklyn", countryCode = "US", latitude = 40.65, longitude = -73.95)
    private val london = WorldCityCatalog.cities.first { it.asciiName == "London" && it.countryCode == "GB" }

    private fun state(
        sessionFor: String? = null,
        warningFor: String? = null,
        vpnUp: Boolean = true,
        checkedHandle: Long? = 7L,
        liveHandle: Long? = 7L,
        exit: VpnExit? = inKensington,
        // The main screen's lookup, which can lag an in-place exit-node switch.
        connection: VpnExit? = inBrooklyn
    ) = TellyportUiState(
        profiles = listOf(relative),
        activeSession = sessionFor?.let {
            ActiveVpnSession(
                profileId = it, vpnBackend = VpnBackend.TAILSCALE_EMBEDDED, networkHandle = checkedHandle,
                countryChecked = exit != null, exit = exit
            )
        },
        activationProgress = warningFor?.let {
            ActivationProgress.Warning(
                profileId = it, message = "The VPN is in GB, not US, so the app wasn't opened.", exit = exit,
                networkHandle = checkedHandle
            )
        } ?: ActivationProgress.Idle,
        vpnState = VpnConnectionState(isConnected = vpnUp, networkHandle = liveHandle),
        connection = connection
    )

    @Test
    fun whileTheProfileIsOn_offersTheMetroAreaItsOwnCheckSaw() {
        assertEquals("London", exitPlaceFor(state(sessionFor = "relative"), relative)?.label)
        // Its country check failed, but its VPN is still up.
        assertEquals("London", exitPlaceFor(state(warningFor = "relative"), relative)?.label)
    }

    @Test
    fun otherwise_offersNothing() {
        assertNull(exitPlaceFor(state(sessionFor = "someone-else"), relative))
        assertNull(exitPlaceFor(state(), relative))
        // The VPN didn't come up: the lookup saw the home connection.
        assertNull(exitPlaceFor(state(warningFor = "relative", vpnUp = false), relative))
        // The country check is off, so nothing was looked up, whatever the main screen saw.
        assertNull(exitPlaceFor(state(sessionFor = "relative", exit = null), relative))
        // A warning for something other than the wrong country, with another profile's VPN still up.
        assertNull(exitPlaceFor(state(warningFor = "relative", exit = null), relative))
        assertNull(exitPlaceFor(state(sessionFor = "relative"), null))
        // The check was turned off after it ran.
        assertNull(exitPlaceFor(state(sessionFor = "relative").copy(verifyEgressCountry = false), relative))
        assertNull(exitPlaceFor(state(warningFor = "relative").copy(verifyEgressCountry = false), relative))
        // Another VPN app took over since the check.
        assertNull(exitPlaceFor(state(sessionFor = "relative", liveHandle = 8L), relative))
        assertNull(exitPlaceFor(state(warningFor = "relative", liveHandle = 8L), relative))
    }

    @Test
    fun aWifiProfile_withAVpnOnTop_offersNothing() {
        val wifi = relative.copy(vpnBackend = VpnBackend.WIFI, tunnelName = "Example UK")
        val onWifi = state(sessionFor = "relative", vpnUp = false, checkedHandle = null, liveHandle = null)
            .copy(currentWifi = "Example UK")
        assertEquals("London", exitPlaceFor(onWifi, wifi)?.label)
        assertNull(exitPlaceFor(onWifi.copy(vpnState = VpnConnectionState(isConnected = true)), wifi))
    }

    @Test
    fun theRightCoordinatesButTheWrongCountry_stillOffersIt() {
        val wrongCountry = relative.copy(regionCode = "US", latitude = london.latitude, longitude = london.longitude)
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = wrongCountry,
                    allProfiles = listOf(wrongCountry),
                    installedApps = Samples.apps(),
                    exitPlace = ExitPlaces.placeFor(inKensington),
                    onSave = {},
                    onCancel = {}
                )
            }
        }
        rule.onAllNodesWithText("Use where it comes out: London").assertCountEquals(1)
    }

    @Test
    fun usingIt_setsTheProfilesCityAndCountry() {
        val saved = mutableListOf<RegionalProfile>()
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = relative,
                    allProfiles = listOf(relative),
                    installedApps = Samples.apps(),
                    exitPlace = ExitPlaces.placeFor(inKensington),
                    onSave = { profile -> saved += profile },
                    onCancel = {}
                )
            }
        }
        rule.onNodeWithText("Use where it comes out: London").performScrollTo().performClick()
        // It's where the profile is now, so there's nothing more to offer.
        rule.onAllNodesWithText("Use where it comes out: London").assertCountEquals(0)
        rule.onAllNodesWithText("Save").onFirst().performClick()
        rule.waitForIdle()

        val profile = saved.single()
        assertEquals("UK", profile.regionCode)
        assertEquals(london.latitude, profile.latitude, 0.0)
        assertEquals(london.longitude, profile.longitude, 0.0)
        // A name the user typed stays.
        assertEquals("Example relative", profile.name)
    }
}
