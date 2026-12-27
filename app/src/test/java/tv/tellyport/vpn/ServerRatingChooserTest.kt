package tv.tellyport.vpn

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import tv.tellyport.data.MullvadDevice
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.ServerRating
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.WireGuardServer
import tv.tellyport.data.serverRatingKey

class ServerRatingChooserTest {

    private val fakeDevice = MullvadDevice(
        accountNumber = "1234123412341234",
        deviceId = "dev-1",
        deviceName = "test-tv",
        privateKey = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        ipv4Address = "10.64.0.1/32",
        ipv6Address = "fc00::1/128"
    )

    private val bostonRelays = MullvadRelayList(
        fetchedAtEpochMs = 1_000L,
        cities = listOf(
            MullvadCity(code = "us-bos", city = "Boston", country = "USA", latitude = 42.36, longitude = -71.06)
        ),
        relays = listOf(
            MullvadRelay(hostname = "us-bos-wg-101", location = "us-bos", provider = "ExampleA", publicKey = "PUB1", ipv4 = "198.51.100.1", active = true),
            MullvadRelay(hostname = "us-bos-wg-102", location = "us-bos", provider = "ExampleA", publicKey = "PUB2", ipv4 = "198.51.100.2", active = true),
            MullvadRelay(hostname = "us-bos-wg-103", location = "us-bos", provider = "ExampleB", publicKey = "PUB3", ipv4 = "198.51.100.3", active = true)
        )
    )

    private val bostonProfile = RegionalProfile(
        id = "us-bos",
        name = "US Boston",
        regionCode = "US",
        latitude = 42.36,
        longitude = -71.06,
        vpnBackend = VpnBackend.MULLVAD,
        mullvadLocation = "us-bos"
    )

    private fun stubMullvadApi(relays: MullvadRelayList? = bostonRelays): MullvadApi = object : MullvadApi {
        override suspend fun addDevice(accountNumber: String, publicKey: String, privateKey: String): MullvadSignIn = error("unused")
        override suspend fun removeDevice(device: MullvadDevice): Boolean = true
        override suspend fun fetchRelays(nowEpochMs: Long): MullvadRelayList? = relays
    }

    @Test
    fun mullvadChooserPrefersGoodAndSkipsBadServers() = runTest {
        val ratings = mapOf(
            serverRatingKey(VpnBackend.MULLVAD, bostonProfile.id, "us-bos-wg-101") to ServerRating.BAD,
            serverRatingKey(VpnBackend.MULLVAD, bostonProfile.id, "us-bos-wg-103") to ServerRating.GOOD
        )
        val chooser = BuiltInServerChooser(
            mullvadDevice = { fakeDevice },
            savedRelays = { bostonRelays },
            saveRelays = {},
            lastServer = { "us-bos-wg-101" }, // Even if last server is now marked BAD, it must be skipped.
            api = stubMullvadApi(),
            serverRatings = { ratings },
            now = { 2_000L },
            shuffle = { it }
        )

        val chosen = chooser.serversFor(bostonProfile)

        assertEquals(listOf("us-bos-wg-103", "us-bos-wg-102"), chosen.servers.map { it.name })
    }

    @Test
    fun mullvadChooserFallsBackToBadServersWhenEveryServerIsMarkedBad() = runTest {
        val ratings = bostonRelays.relays.associate {
            serverRatingKey(VpnBackend.MULLVAD, bostonProfile.id, it.hostname) to ServerRating.BAD
        }
        val chooser = BuiltInServerChooser(
            mullvadDevice = { fakeDevice },
            savedRelays = { bostonRelays },
            saveRelays = {},
            lastServer = { null },
            api = stubMullvadApi(),
            serverRatings = { ratings },
            now = { 2_000L },
            shuffle = { it }
        )

        val chosen = chooser.serversFor(bostonProfile)

        assertEquals(listOf("us-bos-wg-101", "us-bos-wg-102", "us-bos-wg-103"), chosen.servers.map { it.name })
    }

    @Test
    fun wireGuardRatingKeysAreScopedPerProfileId() {
        val keyA = serverRatingKey(VpnBackend.WIREGUARD, "profile-a", "wg0")
        val keyB = serverRatingKey(VpnBackend.WIREGUARD, "profile-b", "wg0")
        assertNotEquals(keyA, keyB)

        val mullvadA = serverRatingKey(VpnBackend.MULLVAD, "profile-a", "us-bos-wg-101")
        val mullvadB = serverRatingKey(VpnBackend.MULLVAD, "profile-b", "us-bos-wg-101")
        assertEquals(mullvadA, mullvadB)
    }

    @Test
    fun wireGuardChooserPrefersGoodAndSkipsBadServers() = runTest {
        val profile = RegionalProfile(
            id = "wg-uk",
            name = "UK",
            regionCode = "GB",
            latitude = 51.5,
            longitude = -0.1,
            vpnBackend = VpnBackend.WIREGUARD,
            servers = listOf(
                WireGuardServer("uk-1", "[Interface]\nPrivateKey=A\n"),
                WireGuardServer("uk-2", "[Interface]\nPrivateKey=B\n"),
                WireGuardServer("uk-3", "[Interface]\nPrivateKey=C\n")
            )
        )
        val ratings = mapOf(
            serverRatingKey(VpnBackend.WIREGUARD, profile.id, "uk-1") to ServerRating.BAD,
            serverRatingKey(VpnBackend.WIREGUARD, profile.id, "uk-3") to ServerRating.GOOD
        )
        val chooser = BuiltInServerChooser(
            mullvadDevice = { null },
            savedRelays = { null },
            saveRelays = {},
            lastServer = { null },
            api = stubMullvadApi(null),
            serverRatings = { ratings }
        )

        val chosen = chooser.serversFor(profile)

        assertEquals(listOf("uk-3", "uk-2"), chosen.servers.map { it.name })
    }

    @Test
    fun nordVpnRelayRefreshPreservesGoodRatedHostnames() = runTest {
        var capturedKeepHostnames: Set<String> = emptySet()
        val fakeNordAccount = tv.tellyport.data.NordVpnAccount(
            privateKey = "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB="
        )
        val nordProfile = RegionalProfile(
            id = "us-bos-nord",
            name = "US Boston",
            regionCode = "US",
            latitude = 42.36,
            longitude = -71.06,
            vpnBackend = VpnBackend.NORDVPN,
            nordVpnLocation = "us-boston"
        )
        val fakeNordApi = object : NordVpnApi {
            override suspend fun fetchRelays(
                nowEpochMs: Long,
                keepHostnames: Set<String>,
                dedicatedServerIds: List<Long>
            ): NordVpnRelayList {
                capturedKeepHostnames = keepHostnames
                return NordVpnRelayList(
                    fetchedAtEpochMs = nowEpochMs,
                    standardOnly = true,
                    cities = listOf(NordVpnCity("us-boston", "Boston", "United States", "US")),
                    relays = listOf(
                        NordVpnRelay("us9999.nordvpn.com", "us-boston", "PUBNORD", "198.51.100.9", load = 80, active = true)
                    )
                )
            }

            override suspend fun fetchCredentials(accessToken: String): NordVpnSignIn = error("unused")
        }
        val ratings = mapOf(
            serverRatingKey(VpnBackend.NORDVPN, nordProfile.id, "us9999.nordvpn.com") to ServerRating.GOOD,
            serverRatingKey(VpnBackend.NORDVPN, nordProfile.id, "us1111.nordvpn.com") to ServerRating.BAD,
            serverRatingKey(VpnBackend.MULLVAD, "other", "us-bos-wg-101") to ServerRating.GOOD
        )
        val chooser = BuiltInServerChooser(
            mullvadDevice = { null },
            savedRelays = { null },
            saveRelays = {},
            lastServer = { null },
            api = stubMullvadApi(null),
            nordVpnAccount = { fakeNordAccount },
            savedNordVpnRelays = { null },
            saveNordVpnRelays = {},
            nordVpnApi = fakeNordApi,
            allLastServers = { setOf("us2222.nordvpn.com") },
            serverRatings = { ratings },
            now = { 2_000L }
        )

        val chosen = chooser.serversFor(nordProfile)

        assertEquals(setOf("us2222.nordvpn.com", "us9999.nordvpn.com"), capturedKeepHostnames)
        assertEquals(listOf("us9999.nordvpn.com"), chosen.servers.map { it.name })
    }

    @Test
    fun profileWithSpareServersExcludesSkippedBadServers() {
        val profile = RegionalProfile(
            id = "wg-uk",
            name = "London",
            regionCode = "GB",
            latitude = 51.5,
            longitude = -0.1,
            vpnBackend = VpnBackend.WIREGUARD,
            servers = listOf(
                WireGuardServer("uk-1", "[Interface]\nPrivateKey=A\n"),
                WireGuardServer("uk-2", "[Interface]\nPrivateKey=B\n")
            )
        )
        val session = tv.tellyport.data.ActiveVpnSession(
            profileId = profile.id,
            vpnBackend = VpnBackend.WIREGUARD,
            tunnelName = "uk-1"
        )
        val baseState = tv.tellyport.ui.TellyportUiState(
            profiles = listOf(profile),
            activeSession = session
        )
        // With uk-2 unmarked, there is a spare server.
        assertEquals(profile, tv.tellyport.ui.profileWithSpareServers(baseState))

        // With uk-2 marked BAD while uk-1 is unmarked, uk-2 is skipped so no spare remains.
        val onlyOtherBad = baseState.copy(
            serverRatings = mapOf(
                serverRatingKey(VpnBackend.WIREGUARD, profile.id, "uk-2") to ServerRating.BAD
            )
        )
        assertEquals(null, tv.tellyport.ui.profileWithSpareServers(onlyOtherBad))

        // When every server is marked BAD, the chooser falls back to BAD servers so uk-2 is available again.
        val allBad = baseState.copy(
            serverRatings = mapOf(
                serverRatingKey(VpnBackend.WIREGUARD, profile.id, "uk-1") to ServerRating.BAD,
                serverRatingKey(VpnBackend.WIREGUARD, profile.id, "uk-2") to ServerRating.BAD
            )
        )
        assertEquals(profile, tv.tellyport.ui.profileWithSpareServers(allBad))
    }
}
