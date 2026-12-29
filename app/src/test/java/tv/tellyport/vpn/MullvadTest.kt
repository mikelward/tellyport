package tv.tellyport.vpn

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.tellyport.data.MullvadDevice
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.WireGuardServer
import tv.tellyport.ui.effectiveMullvadLocation

class MullvadTest {

    /** Mullvad's relay list in its shape, with made-up servers. */
    private val body = """
        {
          "locations": {
            "gb-lon": {"country": "UK", "city": "London", "latitude": 51.51, "longitude": -0.12},
            "gb-mnc": {"country": "UK", "city": "Manchester", "latitude": 53.48, "longitude": -2.24},
            "gb-gla": {"country": "UK", "city": "Glasgow", "latitude": 55.86, "longitude": -4.25},
            "us-nyc": {"country": "USA", "city": "New York, NY", "latitude": 40.73, "longitude": -73.99},
            "us-bos": {"country": "USA", "city": "Boston, MA", "latitude": 42.36, "longitude": -71.06}
          },
          "openvpn": {"relays": [{"hostname": "gb-lon-ovpn-001", "location": "gb-lon"}]},
          "wireguard": {
            "relays": [
              {"hostname": "gb-lon-wg-001", "location": "gb-lon", "provider": "Example Hosting", "public_key": "k1", "ipv4_addr_in": "198.51.100.1", "active": true, "weight": 100},
              {"hostname": "gb-lon-wg-002", "location": "gb-lon", "provider": "Example Hosting", "public_key": "k2", "ipv4_addr_in": "198.51.100.2", "active": false},
              {"hostname": "gb-lon-wg-101", "location": "gb-lon", "provider": "Example Telecom", "public_key": "k3", "ipv4_addr_in": "198.51.100.3", "weight": 1},
              {"hostname": "gb-mnc-wg-001", "location": "gb-mnc", "provider": "Example Telecom", "public_key": "k4", "ipv4_addr_in": "198.51.100.4"},
              {"hostname": "us-nyc-wg-001", "location": "us-nyc", "provider": "Example Hosting", "public_key": "k5", "ipv4_addr_in": "198.51.100.5"},
              {"hostname": "broken", "location": "us-nyc"},
              {"hostname": "gb-mnc-wg-002", "location": "gb-mnc", "provider": "", "public_key": "k6", "ipv4_addr_in": "198.51.100.6"},
              {"hostname": "gb-gla-wg-001", "location": "gb-gla", "provider": "Example Hosting", "public_key": "k7", "ipv4_addr_in": "198.51.100.7", "active": false}
            ]
          }
        }
    """.trimIndent()

    private val relays = MullvadRelayList.parse(body, fetchedAtEpochMs = 5L)

    private val device = MullvadDevice(
        accountNumber = "0000000000000000",
        deviceId = "example-device",
        deviceName = "Sample Otter",
        privateKey = "example-private-key",
        ipv4Address = "10.64.0.2/32",
        ipv6Address = "fc00:bbbb:bbbb:bb01::2/128"
    )

    @Test
    fun parse_readsWireGuardServersAndCities_skippingIncompleteOnes() {
        assertEquals(
            listOf("gb-lon-wg-001", "gb-lon-wg-002", "gb-lon-wg-101", "gb-mnc-wg-001", "us-nyc-wg-001", "gb-mnc-wg-002", "gb-gla-wg-001"),
            relays.relays.map { it.hostname }
        )
        assertEquals(5L, relays.fetchedAtEpochMs)
        assertEquals("New York", relays.city("us-nyc")?.shortName)
        assertEquals("US", relays.city("us-nyc")?.countryCode)
        assertTrue(relays.relays.single { it.hostname == "gb-lon-wg-002" }.active.not())
    }

    @Test
    fun citiesIn_listsOnlyCitiesWithServers_mostFirst_andTakesUkForGb() {
        assertEquals(listOf("gb-lon", "gb-mnc"), relays.citiesIn("UK").map { it.code })
        // Boston has no servers.
        assertEquals(listOf("us-nyc"), relays.citiesIn("US").map { it.code })
        assertEquals(listOf("Example Hosting", "Example Telecom"), relays.providersIn("gb-lon"))
    }

    @Test
    fun citiesAndCompanies_withNoWorkingServer_areLeftOut() {
        // Glasgow's only server is down, and one in Manchester names no company.
        assertEquals(listOf("gb-lon", "gb-mnc"), relays.citiesIn("GB").map { it.code })
        assertEquals(listOf("Example Telecom"), relays.providersIn("gb-mnc"))
        // Two London servers are Example Hosting's, but only one works.
        assertEquals(listOf("Example Telecom", "Example Hosting").toSet(), relays.providersIn("gb-lon").toSet())
    }

    @Test
    fun candidates_areWorkingServers_lastOneFirst_thenFavoredOnes() {
        val keepOrder: (List<MullvadRelay>) -> List<MullvadRelay> = { it }
        assertEquals(listOf("gb-lon-wg-001", "gb-lon-wg-101"), relays.candidates("gb-lon", null, shuffle = keepOrder).map { it.hostname })
        assertEquals(
            listOf("gb-lon-wg-101", "gb-lon-wg-001"),
            relays.candidates("gb-lon", null, preferred = "gb-lon-wg-101", shuffle = keepOrder).map { it.hostname }
        )
        assertEquals(listOf("gb-lon-wg-101"), relays.candidates("gb-lon", "example telecom", shuffle = keepOrder).map { it.hostname })
        assertTrue(relays.candidates("gb-lon", "Nobody").isEmpty())
    }

    @Test
    fun nearestCity_isInTheProfilesCountry() {
        assertEquals("us-nyc", relays.nearestCity("US", 42.36, -71.06)?.code)
        assertEquals("gb-mnc", relays.nearestCity("UK", 53.8, -1.55)?.code)
        assertNull(relays.nearestCity("AU", -33.87, 151.21))
    }

    @Test
    fun accountNumber_isSixteenDigits_spacesAndDashesAside() {
        assertEquals("1234123412341234", normalizeMullvadAccount(" 1234 1234-1234 1234 "))
        assertNull(normalizeMullvadAccount("1234"))
        assertNull(normalizeMullvadAccount("abcd1234abcd1234"))
    }

    @Test
    fun config_pointsAtTheServerWithTheDevicesKeyAndAddresses() {
        val config = mullvadConfig(device, relays.relays.first())
        assertTrue(config, config.contains("PrivateKey = example-private-key"))
        assertTrue(config, config.contains("Address = 10.64.0.2/32, fc00:bbbb:bbbb:bb01::2/128"))
        assertTrue(config, config.contains("DNS = $MULLVAD_DNS"))
        assertTrue(config, config.contains("PublicKey = k1"))
        assertTrue(config, config.contains("Endpoint = 198.51.100.1:$MULLVAD_PORT"))
    }

    @Test
    fun config_withABlankIpv6Address_listsOnlyIpv4() {
        val config = mullvadConfig(device.copy(ipv6Address = ""), relays.relays.first())
        assertTrue(config, config.lines().contains("Address = 10.64.0.2/32"))
    }

    private class FakeApi(var list: MullvadRelayList?) : MullvadApi {
        var fetches = 0
        override suspend fun fetchRelays(nowEpochMs: Long): MullvadRelayList? {
            fetches++
            return list?.copy(fetchedAtEpochMs = nowEpochMs)
        }
        override suspend fun addDevice(accountNumber: String, publicKey: String, privateKey: String) =
            MullvadSignIn.Failed(MullvadSignInError.UNAVAILABLE)
        override suspend fun removeDevice(device: MullvadDevice) = true
    }

    private fun profile(location: String? = "gb-lon", provider: String? = null) = RegionalProfile(
        id = "uk", name = "London", regionCode = "UK", latitude = 51.5, longitude = -0.12,
        vpnBackend = VpnBackend.MULLVAD, mullvadLocation = location, mullvadProvider = provider
    )

    private fun chooser(
        api: FakeApi,
        signedIn: Boolean = true,
        saved: MullvadRelayList? = null,
        last: String? = null,
        now: Long = 1_000L
    ): Pair<BuiltInServerChooser, MutableList<MullvadRelayList>> {
        val stored = mutableListOf<MullvadRelayList>()
        return BuiltInServerChooser(
            mullvadDevice = { if (signedIn) device else null },
            savedRelays = { stored.lastOrNull() ?: saved },
            saveRelays = { stored += it },
            lastServer = { last },
            api = api,
            now = { now },
            shuffle = { it }
        ) to stored
    }

    @Test
    fun chooser_mullvad_buildsAConfigForEachWorkingServerInTheCity() = runTest {
        val (chooser, stored) = chooser(FakeApi(relays), last = "gb-lon-wg-101")
        val servers = chooser.serversFor(profile())
        assertEquals(listOf("gb-lon-wg-101", "gb-lon-wg-001"), servers.servers.map { it.name })
        assertTrue(servers.servers.first().config.contains("Endpoint = 198.51.100.3:"))
        assertNull(servers.problem)
        assertEquals(1, stored.size)
    }

    @Test
    fun chooser_mullvad_saysWhyThereAreNoServers() = runTest {
        assertEquals(
            "Sign in to Mullvad first, in Settings under VPN accounts.",
            chooser(FakeApi(relays), signedIn = false).first.serversFor(profile()).problem
        )
        assertEquals(
            "Couldn't get Mullvad's server list. Try again.",
            chooser(FakeApi(null)).first.serversFor(profile()).problem
        )
        assertEquals(
            "Choose a Mullvad city for London: select Edit.",
            chooser(FakeApi(relays)).first.serversFor(profile(location = null)).problem
        )
        // London, kept from before the profile became Sydney.
        assertEquals(
            "Choose a Mullvad city for London: select Edit.",
            chooser(FakeApi(relays)).first.serversFor(profile().copy(regionCode = "AU")).problem
        )
        assertEquals(
            "Mullvad has no working servers from Nobody in London right now.",
            chooser(FakeApi(relays)).first.serversFor(profile(provider = "Nobody")).problem
        )
    }

    @Test
    fun chooser_keepsTheServerListForADay() = runTest {
        val api = FakeApi(relays)
        val fresh = relays.copy(fetchedAtEpochMs = 1_000L)
        chooser(api, saved = fresh, now = 1_000L + BuiltInServerChooser.RELAYS_MAX_AGE_MS - 1).first.relays()
        assertEquals(0, api.fetches)
        chooser(api, saved = fresh, now = 1_000L + BuiltInServerChooser.RELAYS_MAX_AGE_MS).first.relays()
        assertEquals(1, api.fetches)
        // Offline, an old list beats none.
        val offline = FakeApi(null)
        assertEquals(fresh, chooser(offline, saved = fresh, now = Long.MAX_VALUE).first.relays())
    }

    @Test
    fun chooser_wireGuard_triesTheServerThatWorkedLastFirst() = runTest {
        val a = WireGuardServer("a", "[Interface]\n# a")
        val b = WireGuardServer("b", "[Interface]\n# b")
        val wg = profile().copy(vpnBackend = VpnBackend.WIREGUARD, servers = listOf(a, b))
        assertEquals(listOf(b, a), chooser(FakeApi(null), last = "b").first.serversFor(wg).servers)
        assertEquals(listOf(a, b), chooser(FakeApi(null), last = "gone").first.serversFor(wg).servers)
    }

    @Test
    fun aCityFromAnotherCountry_givesWayToTheNearestInThisOne() {
        assertEquals("gb-lon", effectiveMullvadLocation("gb-lon", relays, "UK", 51.5, -0.1))
        assertEquals("us-nyc", effectiveMullvadLocation("gb-lon", relays, "US", 40.7, -74.0))
        assertNull(effectiveMullvadLocation("gb-lon", null, "US", 40.7, -74.0))
        assertTrue(isMullvadCityIn("gb-lon", "uk"))
        assertFalse(isMullvadCityIn("gb-lon", "US"))
    }
}
