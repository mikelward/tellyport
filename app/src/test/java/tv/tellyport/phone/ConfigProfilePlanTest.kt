package tv.tellyport.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.tellyport.data.ProfilePresets
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend

class ConfigProfilePlanTest {

    private fun city(name: String) = ConfigProfilePlan.guessCity(name)?.asciiName

    @Test
    fun guessesTheCityFromAProvidersFileName() {
        assertEquals("London", city("gb-lon-wg-001"))
        assertEquals("New York", city("us-nyc-wg-301"))
        assertEquals("Sydney", city("au-syd-wg-101"))
        assertEquals("Tokyo", city("jp-tyo-wg-001"))
    }

    @Test
    fun aCityNamedInSeveralWords_isThatCity_notTheBiggestSharingItsFirstWord() {
        assertEquals("San Diego", city("us-san-diego-wg-001"))
        assertEquals("San Jose", city("us-san-jose-wg-001"))
        assertEquals("Los Angeles", city("us-lax-premium-wg-1"))
        assertNull(city("us-san-nowhere-wg-001"))
    }

    @Test
    fun withOnlyACountry_guessesItsBiggestCity() {
        assertEquals("GB", ConfigProfilePlan.guessCity("uk-wg-2")?.countryCode)
        assertEquals("AU", ConfigProfilePlan.guessCity("au")?.countryCode)
    }

    @Test
    fun withoutACountryAndCityItKnows_guessesNothing() {
        assertNull(ConfigProfilePlan.guessCity("home"))
        assertNull(ConfigProfilePlan.guessCity("zz-lon"))
        // "my" is Malaysia's code, but no city there is called "tunnel": ask rather than guess.
        assertNull(ConfigProfilePlan.guessCity("my-tunnel-1"))
    }

    @Test
    fun givesTheTunnelToTheMatchingProfileWithNoVpn() {
        val plan = ConfigProfilePlan.plan("gb-lon-wg-001", ProfilePresets.defaultProfiles())
        plan as ConfigProfilePlan.Update
        assertEquals("preset-london", plan.profile.id)
        assertEquals(VpnBackend.WG_TUNNEL, plan.profile.vpnBackend)
        assertEquals("gb-lon-wg-001", plan.profile.tunnelName)
        // The rest of the profile is kept, apps included.
        assertEquals(ProfilePresets.defaultProfiles()[1].mappedPackages, plan.profile.mappedPackages)
    }

    @Test
    fun aProfileThatAlreadyHasAVpnIsLeftAlone_andANewOneIsAdded() {
        val london = ProfilePresets.defaultProfiles()[1].copy(vpnBackend = VpnBackend.TAILSCALE)
        val plan = ConfigProfilePlan.plan("gb-lon-wg-001", listOf(london), newId = { "new" })
        plan as ConfigProfilePlan.Create
        assertEquals("new", plan.profile.id)
        assertEquals("London 2", plan.profile.name)
        assertEquals("UK", plan.profile.regionCode)
        assertEquals(VpnBackend.WG_TUNNEL, plan.profile.vpnBackend)
        assertEquals("gb-lon-wg-001", plan.profile.tunnelName)
        assertTrue(plan.profile.mappedPackages.isEmpty())
    }

    @Test
    fun aTunnelAlreadyInUseChangesNothing() {
        val used = RegionalProfile(
            name = "Tokyo", regionCode = "JP", latitude = 35.68, longitude = 139.69,
            vpnBackend = VpnBackend.WG_TUNNEL, tunnelName = "jp-tyo-wg-001"
        )
        assertEquals(ConfigProfilePlan.AlreadyUsed(used), ConfigProfilePlan.plan("jp-tyo-wg-001", listOf(used)))
    }

    @Test
    fun aConfigsOwnNameIsTheTunnels_andItsFileNameSaysWhere() {
        val config = WireGuardConfigFile("gb-lon-wg-001.conf", "# Name = My London\n[Interface]")
        assertEquals("My London", config.tunnelName)
        assertEquals(config.text, config.clipboardText())
        val plan = ConfigProfilePlan.plan(
            config.tunnelName,
            ProfilePresets.defaultProfiles(),
            placeNames = listOf(config.tunnelName, config.fileStem)
        )
        plan as ConfigProfilePlan.Update
        assertEquals("preset-london", plan.profile.id)
        assertEquals("My London", plan.profile.tunnelName)
    }

    @Test
    fun aNameThatSaysNothingAboutWhere_asksForTheCity() {
        assertEquals(ConfigProfilePlan.NeedsCity, ConfigProfilePlan.plan("home", ProfilePresets.defaultProfiles()))
    }
}
