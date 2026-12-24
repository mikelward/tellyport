package tv.tellyport.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.tellyport.vpn.TailscaleExitNode

class ExitNodeProfilesTest {

    private val cities = listOf(
        city(1, "London", "GB", 8_900_000),
        city(2, "Manchester", "GB", 2_700_000),
        city(3, "Sydney", "AU", 5_300_000),
        city(4, "Melbourne", "AU", 5_100_000),
        city(5, "New York City", "US", 8_300_000)
    )

    @Test
    fun cityFor_usesTheNodesOwnCityElseItsCountrysBiggest() {
        assertEquals("Melbourne", ExitNodeProfiles.cityFor(node("a", "AU", "Melbourne"), cities)?.name)
        assertEquals("London", ExitNodeProfiles.cityFor(node("b", "GB", "Kensington"), cities)?.name)
        assertEquals(null, ExitNodeProfiles.cityFor(node("c", null, null), cities))
    }

    @Test
    fun profilesFor_addsANewProfileForEachPlaceTailscaleKnows() {
        val made = ExitNodeProfiles.profilesFor(
            listOf(node("sydney-relative", "AU", "Sydney"), node("example-relative-pc", null, null)),
            profiles = emptyList(),
            cities = cities
        )

        val sydney = made.single()
        assertEquals("Sydney", sydney.name)
        assertEquals("AU", sydney.regionCode)
        assertEquals(VpnBackend.TAILSCALE_EMBEDDED, sydney.vpnBackend)
        assertEquals("sydney-relative", sydney.tunnelName)
        assertEquals(-33.87, sydney.latitude, 0.01)
    }

    @Test
    fun profilesFor_fillsInAProfileForThatCountryThatHasNoVpnYet() {
        val waiting = RegionalProfile(id = "preset-london", name = "UK", regionCode = "UK", latitude = 51.5, longitude = -0.12,
            mappedPackages = listOf("bbc.iplayer.android"))

        val made = ExitNodeProfiles.profilesFor(listOf(node("london-relative", "GB", "London")), listOf(waiting), cities)

        val filled = made.single()
        assertEquals("preset-london", filled.id)
        assertEquals("UK", filled.name)
        assertEquals(listOf("bbc.iplayer.android"), filled.mappedPackages)
        assertEquals(VpnBackend.TAILSCALE_EMBEDDED, filled.vpnBackend)
        assertEquals("london-relative", filled.tunnelName)
    }

    @Test
    fun profilesFor_skipsNodesAProfileUsesAndMakesOnePerCityPreferringOnlineNodes() {
        val used = RegionalProfile(name = "NY", regionCode = "US", latitude = 40.7, longitude = -74.0,
            vpnBackend = VpnBackend.TAILSCALE_EMBEDDED, tunnelName = "nyc-exit")

        val made = ExitNodeProfiles.profilesFor(
            listOf(
                node("nyc-exit", "US", "New York City"),
                node("sydney-old", "AU", "Sydney", online = false),
                node("sydney-new", "AU", "Sydney")
            ),
            listOf(used),
            cities
        )

        assertEquals(listOf("sydney-new"), made.map { it.tunnelName })
        assertTrue(ExitNodeProfiles.unused(listOf(node("nyc-exit", "US", null)), listOf(used)).isEmpty())
    }

    @Test
    fun profilesFor_addsNothingForACityAProfileAlreadyReaches() {
        val nodes = listOf(node("sydney-a", "AU", "Sydney"), node("sydney-b", "AU", "Sydney"))
        val first = ExitNodeProfiles.profilesFor(nodes, emptyList(), cities)
        assertEquals(1, first.size)

        // Pressing it again adds no second Sydney profile for the other node.
        assertTrue(ExitNodeProfiles.profilesFor(nodes, first, cities).isEmpty())
    }

    @Test
    fun profilesFor_namesANewProfileApartFromOnesThatExist() {
        val mullvadSydney = RegionalProfile(name = "Sydney", regionCode = "AU", latitude = -33.87, longitude = 151.21,
            vpnBackend = VpnBackend.MULLVAD)

        val made = ExitNodeProfiles.profilesFor(listOf(node("sydney-relative", "AU", "Sydney")), listOf(mullvadSydney), cities)

        assertEquals(listOf("Sydney 2"), made.map { it.name })
    }

    private fun node(host: String, country: String?, city: String?, online: Boolean = true) =
        TailscaleExitNode(id = "id-$host", hostName = host, countryCode = country, city = city, online = online)

    private fun city(id: Int, name: String, countryCode: String, population: Long): WorldCity {
        val (lat, lon) = when (name) {
            "Sydney" -> -33.87 to 151.21
            "Melbourne" -> -37.81 to 144.96
            else -> 0.0 to 0.0
        }
        return WorldCity("$id", name, name, "", countryCode, countryCode, lat, lon, 10.0, population)
    }
}
