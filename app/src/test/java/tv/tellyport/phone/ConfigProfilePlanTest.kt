package tv.tellyport.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.tellyport.data.ProfilePresets
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.WireGuardServer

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

    private fun server(name: String, config: String = "[Interface]\n# $name") = WireGuardServer(name, config)

    private fun placed(name: String, config: String = "[Interface]\n# $name") =
        (ConfigProfilePlan.plan(server(name, config), emptyList()) as? ConfigProfilePlan.Create)?.profile?.regionCode

    @Test
    fun aProtonServer_goesToItsCountry_whateverTheUserCalledIt() {
        assertEquals("AT", placed("living-room-AT-106"))
        assertEquals("AU", placed("living-room", "[Interface]\n[Peer]\n# AU#243\nPublicKey = x"))
    }

    @Test
    fun aProtonServerWithTwoPlaces_isAskedAbout() {
        assertNull(placed("tv-US-CA-5"))
        assertNull(placed("living-room", "[Interface]\n[Peer]\n# CH-AT#1\nPublicKey = x"))
        assertNull(placed("home-tv-2"))
    }

    @Test
    fun aConfigNamedAfterTheTv_isAskedAbout_notPutInTuvalu() {
        listOf("TV", "TV 1", "tv-2", "tv-wg-1", "Bedroom-TV-2").forEach { assertNull(it, placed(it)) }
        // Its file, or a city in its name, can still say where.
        val plan = ConfigProfilePlan.plan(server("TV"), emptyList(), placeNames = listOf("TV", "us-boston"))
        assertEquals("Boston", (plan as ConfigProfilePlan.Create).profile.name)
        assertEquals("Funafuti", city("tv-funafuti"))
    }

    @Test
    fun givesTheServerToTheMatchingProfileWithNoVpn() {
        val plan = ConfigProfilePlan.plan(server("gb-lon-wg-001"), ProfilePresets.defaultProfiles())
        plan as ConfigProfilePlan.Update
        assertEquals("preset-london", plan.profile.id)
        assertEquals(VpnBackend.WIREGUARD, plan.profile.vpnBackend)
        assertEquals(listOf("gb-lon-wg-001"), plan.profile.servers.map { it.name })
        // The rest of the profile is kept, apps included.
        assertEquals(ProfilePresets.defaultProfiles()[1].mappedPackages, plan.profile.mappedPackages)
    }

    @Test
    fun aSecondServerInTheSameCity_joinsThatProfile_renamedIfItsNameIsTaken() {
        val london = ProfilePresets.defaultProfiles()[1].copy(
            vpnBackend = VpnBackend.WIREGUARD,
            servers = listOf(server("gb-lon-wg-001"))
        )
        val plan = ConfigProfilePlan.plan(server("gb-lon-wg-001", "[Interface]\n# another"), listOf(london))
        plan as ConfigProfilePlan.Update
        assertEquals(listOf("gb-lon-wg-001", "gb-lon-wg-001-2"), plan.profile.servers.map { it.name })
    }

    @Test
    fun aProfileWithAnotherVpnIsLeftAlone_andANewOneIsAdded() {
        val london = ProfilePresets.defaultProfiles()[1].copy(vpnBackend = VpnBackend.TAILSCALE)
        val plan = ConfigProfilePlan.plan(server("gb-lon-wg-001"), listOf(london), newId = { "new" })
        plan as ConfigProfilePlan.Create
        assertEquals("new", plan.profile.id)
        assertEquals("London 2", plan.profile.name)
        assertEquals("UK", plan.profile.regionCode)
        assertEquals(VpnBackend.WIREGUARD, plan.profile.vpnBackend)
        assertEquals(listOf("gb-lon-wg-001"), plan.profile.servers.map { it.name })
        assertTrue(plan.profile.mappedPackages.isEmpty())
    }

    @Test
    fun aConfigAlreadyInUseChangesNothing() {
        val tokyo = server("jp-tyo-wg-001")
        val used = RegionalProfile(
            name = "Tokyo", regionCode = "JP", latitude = 35.68, longitude = 139.69,
            vpnBackend = VpnBackend.WIREGUARD, servers = listOf(tokyo)
        )
        assertEquals(ConfigProfilePlan.AlreadyUsed(used), ConfigProfilePlan.plan(tokyo.copy(name = "other"), listOf(used)))
    }

    @Test
    fun aConfigsOwnNameNamesTheServer_andItsFileNameSaysWhere() {
        val config = WireGuardConfigFile("gb-lon-wg-001.conf", "# Name = My London\n[Interface]")
        assertEquals("My London", config.tunnelName)
        val plan = ConfigProfilePlan.plan(
            WireGuardServer(config.tunnelName, config.text),
            ProfilePresets.defaultProfiles(),
            placeNames = listOf(config.tunnelName, config.fileStem)
        )
        plan as ConfigProfilePlan.Update
        assertEquals("preset-london", plan.profile.id)
        assertEquals("My London", plan.profile.servers.single().name)
    }

    @Test
    fun aNameThatSaysNothingAboutWhere_asksForTheCity() {
        assertEquals(ConfigProfilePlan.NeedsCity, ConfigProfilePlan.plan(server("home"), ProfilePresets.defaultProfiles()))
    }

    @Test
    fun windscribeConfigs_routeToTheirCityOrCountryProfile() {
        val vienna = ConfigProfilePlan.plan(server("Windscribe-Vienna-Boltzmanngasse"), ProfilePresets.defaultProfiles())
        assertTrue(vienna is ConfigProfilePlan.Create)
        assertEquals("AT", (vienna as ConfigProfilePlan.Create).profile.regionCode)
        assertEquals("Vienna", vienna.profile.name)

        val london = ConfigProfilePlan.plan(server("Windscribe-London-Custard"), ProfilePresets.defaultProfiles())
        assertTrue(london is ConfigProfilePlan.Update)
        assertEquals("UK", (london as ConfigProfilePlan.Update).profile.regionCode)

        val nyc = ConfigProfilePlan.plan(server("Windscribe-NewYork-Empire"), ProfilePresets.defaultProfiles())
        assertTrue(nyc is ConfigProfilePlan.Update)
        assertEquals("US", (nyc as ConfigProfilePlan.Update).profile.regionCode)

        val bostonWg = ConfigProfilePlan.plan(server("Windscribe-Boston-MIT-WG"), ProfilePresets.defaultProfiles())
        assertTrue(bostonWg is ConfigProfilePlan.Update)
        assertEquals("US", (bostonWg as ConfigProfilePlan.Update).profile.regionCode)

        // Multi-word hyphenated city with trailing -WG must match New York (US), not York (UK).
        val nycHyphenWg = ConfigProfilePlan.plan(server("Windscribe-New-York-Empire-WG"), ProfilePresets.defaultProfiles())
        assertTrue(nycHyphenWg is ConfigProfilePlan.Update)
        assertEquals("US", (nycHyphenWg as ConfigProfilePlan.Update).profile.regionCode)

        val nycNoNickWg = ConfigProfilePlan.plan(server("Windscribe-New-York-WG"), ProfilePresets.defaultProfiles())
        assertTrue(nycNoNickWg is ConfigProfilePlan.Update)
        assertEquals("US", (nycNoNickWg as ConfigProfilePlan.Update).profile.regionCode)
    }
}
