package tv.tellyport.vpn

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.tellyport.data.NordVpnAccount
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import java.net.InetSocketAddress
import java.util.Base64

class NordVpnTest {

    @Test
    fun normalizeNordVpnToken_acceptsHexTokensAndRejectsJunk() {
        val token = "a".repeat(64)
        assertEquals(token, normalizeNordVpnToken("  ${token.uppercase()}  "))
        assertNull(normalizeNordVpnToken("short"))
        assertNull(normalizeNordVpnToken("not-hex-" + "a".repeat(56)))
        assertNull(normalizeNordVpnToken("1234 5678 9012 3456"))
    }

    @Test
    fun parse_filtersOfflineAndNonWireGuardAndCapsLowestLoadPerCity() {
        val body = """
            [
              {
                "hostname": "uk2001.nordvpn.com",
                "station": "203.0.113.10",
                "status": "online",
                "load": 60,
                "locations": [{"country": {"name": "United Kingdom", "code": "GB", "city": {"name": "London", "latitude": 51.5, "longitude": -0.1}}}],
                "groups": [{"identifier": "legacy_standard"}],
                "technologies": [{"identifier": "wireguard_udp", "metadata": [{"name": "public_key", "value": "PUB_LONDON_HIGH"}]}]
              },
              {
                "hostname": "uk2002.nordvpn.com",
                "station": "203.0.113.11",
                "status": "online",
                "load": 12,
                "locations": [{"country": {"name": "United Kingdom", "code": "GB", "city": {"name": "London", "latitude": 51.5, "longitude": -0.1}}}],
                "groups": [{"identifier": "legacy_standard"}],
                "technologies": [{"identifier": "wireguard_udp", "metadata": [{"name": "public_key", "value": "PUB_LONDON_LOW"}]}]
              },
              {
                "hostname": "uk2003.nordvpn.com",
                "station": "203.0.113.12",
                "status": "offline",
                "load": 5,
                "locations": [{"country": {"name": "United Kingdom", "code": "GB", "city": {"name": "London", "latitude": 51.5, "longitude": -0.1}}}],
                "groups": [{"identifier": "legacy_standard"}],
                "technologies": [{"identifier": "wireguard_udp", "metadata": [{"name": "public_key", "value": "PUB_OFFLINE"}]}]
              },
              {
                "hostname": "uk2004.nordvpn.com",
                "station": "203.0.113.13",
                "status": "online",
                "load": 10,
                "locations": [{"country": {"name": "United Kingdom", "code": "GB", "city": {"name": "London", "latitude": 51.5, "longitude": -0.1}}}],
                "groups": [{"identifier": "legacy_standard"}],
                "technologies": [{"identifier": "openvpn_udp", "metadata": []}]
              },
              {
                "hostname": "us8261.nordvpn.com",
                "station": "203.0.113.20",
                "status": "online",
                "load": 25,
                "locations": [{"country": {"name": "United States", "code": "US", "city": {"name": "New York", "latitude": 40.7, "longitude": -74.0}}}],
                "groups": [{"identifier": "legacy_standard"}],
                "technologies": [{"identifier": "wireguard_udp", "metadata": [{"name": "public_key", "value": "PUB_NY"}]}]
              }
            ]
        """.trimIndent()

        val list = NordVpnRelayList.parse(body, fetchedAtEpochMs = 1_000L, maxPerCity = 1)
        assertEquals(2, list.cities.size)
        assertEquals(listOf("gb-london"), list.citiesIn("UK").map { it.code })
        assertEquals(listOf("us-new-york"), list.citiesIn("US").map { it.code })
        // Cap of 1 per city keeps the lowest-load online WireGuard server.
        assertEquals(listOf("uk2002.nordvpn.com"), list.relaysIn("gb-london").map { it.hostname })
        assertEquals("gb-london", list.nearestCity("UK", 51.5, -0.1)?.code)
        assertTrue(list.standardOnly)
    }

    @Test
    fun candidates_prefersLastServerThenLightLoadBeforeBusy() {
        val relays = NordVpnRelayList(
            relays = listOf(
                NordVpnRelay("uk1.nordvpn.com", "gb-london", "PK1", "203.0.113.1", load = 80),
                NordVpnRelay("uk2.nordvpn.com", "gb-london", "PK2", "203.0.113.2", load = 15),
                NordVpnRelay("uk3.nordvpn.com", "gb-london", "PK3", "203.0.113.3", load = 70)
            ),
            cities = listOf(NordVpnCity("gb-london", "London", "United Kingdom", "GB", 51.5, -0.1))
        )
        val ordered = relays.candidates("gb-london", preferred = "uk3.nordvpn.com", shuffle = { it })
        assertEquals(
            listOf("uk3.nordvpn.com", "uk2.nordvpn.com", "uk1.nordvpn.com"),
            ordered.map { it.hostname }
        )
    }

    @Test
    fun nordVpnConfig_containsStandardNordLynxInterfaceAndPeer() {
        val config = nordVpnConfig(
            account = NordVpnAccount(privateKey = "PRIVATE_KEY_PLACEHOLDER"),
            relay = NordVpnRelay("uk2002.nordvpn.com", "gb-london", "PUBLIC_KEY_PLACEHOLDER", "203.0.113.11")
        )
        assertTrue(config.contains("PrivateKey = PRIVATE_KEY_PLACEHOLDER"))
        assertTrue(config.contains("Address = 10.5.0.2/32"))
        assertTrue(config.contains("DNS = 103.86.96.100, 103.86.99.100"))
        assertTrue(config.contains("PublicKey = PUBLIC_KEY_PLACEHOLDER"))
        assertTrue(config.contains("Endpoint = 203.0.113.11:51820"))
    }

    @Test
    fun httpNordVpnApi_exchangesTokenAndParsesRelays() = runTest {
        val expectedToken = "b".repeat(64)
        val expectedAuth = "Basic " + Base64.getEncoder().encodeToString("token:$expectedToken".toByteArray())
        var serversQuery: String? = null
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/users/services/credentials") { exchange ->
            val auth = exchange.requestHeaders.getFirst("Authorization")
            if (auth == expectedAuth) {
                val payload = """{"nordlynx_private_key":"TEST_NORDLYNX_KEY"}""".toByteArray()
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            } else {
                exchange.sendResponseHeaders(401, -1)
                exchange.close()
            }
        }
        server.createContext("/v1/users/services") { exchange ->
            val payload = "[]".toByteArray()
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.createContext("/v1/servers") { exchange ->
            serversQuery = exchange.requestURI.rawQuery
            val payload = """
                [{"hostname":"uk100.nordvpn.com","station":"203.0.113.5","status":"online","load":20,
                  "locations":[{"country":{"name":"United Kingdom","code":"GB","city":{"name":"London","latitude":51.5,"longitude":-0.1}}}],
                  "groups":[{"identifier":"legacy_standard"}],
                  "technologies":[{"identifier":"wireguard_udp","metadata":[{"name":"public_key","value":"TEST_PUBKEY"}]}]}]
            """.trimIndent().toByteArray()
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()
        try {
            val api = HttpNordVpnApi(baseUrl = "http://127.0.0.1:${server.address.port}")
            val ok = api.fetchCredentials(expectedToken)
            assertEquals(NordVpnSignIn.Done(NordVpnAccount("TEST_NORDLYNX_KEY")), ok)

            val bad = api.fetchCredentials("c".repeat(64))
            assertEquals(NordVpnSignIn.Failed(NordVpnSignInError.INVALID_TOKEN), bad)

            val relays = api.fetchRelays(nowEpochMs = 5_000L)
            assertNotNull(relays)
            assertEquals(listOf("uk100.nordvpn.com"), relays!!.relays.map { it.hostname })
            assertTrue(
                "Expected legacy_standard group filter in query: $serversQuery",
                serversQuery?.contains("filters%5Bservers_groups%5D%5Bidentifier%5D=legacy_standard") == true
            )
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun builtInServerChooser_selectsNordVpnServersAndValidatesCountry() = runTest {
        val relayList = NordVpnRelayList(
            relays = listOf(NordVpnRelay("uk100.nordvpn.com", "gb-london", "PUB", "203.0.113.5", load = 10)),
            cities = listOf(NordVpnCity("gb-london", "London", "United Kingdom", "GB", 51.5, -0.1)),
            fetchedAtEpochMs = 1_000L
        )
        val fakeNordApi = object : NordVpnApi {
            override suspend fun fetchRelays(nowEpochMs: Long, keepHostnames: Set<String>, dedicatedServerIds: List<Long>) = relayList
            override suspend fun fetchCredentials(accessToken: String) = NordVpnSignIn.Failed(NordVpnSignInError.UNAVAILABLE)
        }
        val fakeMullvadApi = object : MullvadApi {
            override suspend fun fetchRelays(nowEpochMs: Long) = null
            override suspend fun addDevice(accountNumber: String, publicKey: String, privateKey: String) =
                MullvadSignIn.Failed(MullvadSignInError.UNAVAILABLE)
            override suspend fun removeDevice(device: tv.tellyport.data.MullvadDevice) = false
        }
        val chooser = BuiltInServerChooser(
            mullvadDevice = { null },
            savedRelays = { null },
            saveRelays = {},
            lastServer = { null },
            api = fakeMullvadApi,
            nordVpnAccount = { NordVpnAccount("KEY") },
            savedNordVpnRelays = { relayList },
            saveNordVpnRelays = {},
            nordVpnApi = fakeNordApi,
            now = { 2_000L }
        )

        val ukProfile = RegionalProfile(
            id = "uk",
            name = "London",
            regionCode = "UK",
            latitude = 51.5,
            longitude = -0.1,
            vpnBackend = VpnBackend.NORDVPN,
            nordVpnLocation = "gb-london"
        )
        val chosen = chooser.serversFor(ukProfile)
        assertNull(chosen.problem)
        assertEquals(listOf("uk100.nordvpn.com"), chosen.servers.map { it.name })
        assertTrue(ukProfile.ownsServer("uk100.nordvpn.com"))
        assertFalse(ukProfile.ownsServer("us100.nordvpn.com"))

        // Mismatched country city is rejected.
        val movedProfile = ukProfile.copy(regionCode = "US")
        val rejected = chooser.serversFor(movedProfile)
        assertTrue(rejected.servers.isEmpty())
        assertNotNull(rejected.problem)
    }

    @Test
    fun parse_retainsPinnedLastServerEvenWhenLoadExceedsCityCap() {
        val body = (1..20).joinToString(prefix = "[", postfix = "]") { i ->
            val load = if (i == 1) 95 else i
            """
            {"hostname":"us$i.nordvpn.com","station":"203.0.113.$i","status":"online","load":$load,
             "locations":[{"country":{"name":"United States","code":"US","city":{"name":"New York","latitude":40.7,"longitude":-74.0}}}],
             "groups":[{"identifier":"legacy_standard"}],
             "technologies":[{"identifier":"wireguard_udp","metadata":[{"name":"public_key","value":"PUB_$i"}]}]}
            """.trimIndent()
        }
        val list = NordVpnRelayList.parse(
            body = body,
            fetchedAtEpochMs = 10_000L,
            maxPerCity = 5,
            keepHostnames = setOf("us1.nordvpn.com")
        )
        val hostnames = list.relaysIn("us-new-york").map { it.hostname }
        assertEquals(6, hostnames.size)
        assertTrue("us1.nordvpn.com" in hostnames)
        assertEquals("us1.nordvpn.com", list.candidates("us-new-york", preferred = "us1.nordvpn.com").first().hostname)
    }

    @Test
    fun parse_toleratesNullLoadAndNonStringMetadata() {
        val body = """
            [
              {
                "hostname": "uk1.nordvpn.com",
                "station": "203.0.113.1",
                "status": "online",
                "load": 15,
                "locations": [{"country": {"name": "United Kingdom", "code": "GB", "city": {"name": "London", "latitude": 51.5, "longitude": -0.1}}}],
                "groups": [{"identifier": "legacy_standard"}],
                "technologies": [{"identifier": "wireguard_udp", "metadata": [{"name": "public_key", "value": "PUB_1"}]}]
              },
              {
                "hostname": "uk2.nordvpn.com",
                "station": "203.0.113.2",
                "status": "online",
                "load": null,
                "locations": [{"country": {"name": "United Kingdom", "code": "GB", "city": {"name": "London", "latitude": 51.5, "longitude": -0.1}}}],
                "groups": [{"identifier": "legacy_standard"}],
                "technologies": [
                  {"identifier": "proxy_ssl", "metadata": [{"name": "port", "value": 89}, {"name": "flags", "value": ["a"]}]},
                  {"identifier": "wireguard_udp", "metadata": [{"name": "public_key", "value": "PUB_2"}]}
                ]
              },
              {
                "hostname": "uk3.nordvpn.com",
                "station": "203.0.113.3",
                "status": "online",
                "load": 25,
                "locations": [{"country": {"name": "United Kingdom", "code": "GB", "city": {"name": "London", "latitude": 51.5, "longitude": -0.1}}}],
                "groups": [{"identifier": "legacy_standard"}],
                "technologies": [{"identifier": "wireguard_udp", "metadata": [{"name": "public_key", "value": "PUB_3"}]}]
              }
            ]
        """.trimIndent()

        val list = NordVpnRelayList.parse(body, fetchedAtEpochMs = 1_000L)
        assertEquals(
            listOf("uk2.nordvpn.com", "uk1.nordvpn.com", "uk3.nordvpn.com"),
            list.relaysIn("gb-london").map { it.hostname }
        )
        assertEquals(0, list.relaysIn("gb-london").first { it.hostname == "uk2.nordvpn.com" }.load)
    }

    @Test
    fun parse_excludesDedicatedIpAndMultiHopServersEvenAtZeroLoad() {
        val body = """
            [
              {
                "hostname": "us10001.nordvpn.com",
                "station": "203.0.113.1",
                "status": "online",
                "load": 0,
                "locations": [{"country": {"name": "United States", "code": "US", "city": {"name": "New York", "latitude": 40.7, "longitude": -74.0}}}],
                "groups": [{"identifier": "legacy_dedicated_ip"}],
                "technologies": [{"identifier": "wireguard_udp", "metadata": [{"name": "public_key", "value": "PUB_DEDICATED"}], "pivot": {"status": "online"}}]
              },
              {
                "hostname": "us10002.nordvpn.com",
                "station": "203.0.113.2",
                "status": "online",
                "load": 1,
                "locations": [{"country": {"name": "United States", "code": "US", "city": {"name": "New York", "latitude": 40.7, "longitude": -74.0}}}],
                "groups": [{"identifier": "legacy_double_vpn"}],
                "technologies": [{"identifier": "wireguard_udp", "metadata": [{"name": "public_key", "value": "PUB_DOUBLE"}], "pivot": {"status": "online"}}]
              },
              {
                "hostname": "us10003.nordvpn.com",
                "station": "203.0.113.3",
                "status": "online",
                "load": 2,
                "locations": [{"country": {"name": "United States", "code": "US", "city": {"name": "New York", "latitude": 40.7, "longitude": -74.0}}}],
                "groups": [{"identifier": "legacy_onion_over_vpn"}],
                "technologies": [{"identifier": "wireguard_udp", "metadata": [{"name": "public_key", "value": "PUB_ONION"}], "pivot": {"status": "online"}}]
              },
              {
                "hostname": "us10004.nordvpn.com",
                "station": "203.0.113.4",
                "status": "online",
                "load": 5,
                "locations": [{"country": {"name": "United States", "code": "US", "city": {"name": "New York", "latitude": 40.7, "longitude": -74.0}}}],
                "groups": [{"identifier": "legacy_standard"}],
                "technologies": [{"identifier": "wireguard_udp", "metadata": [{"name": "public_key", "value": "PUB_WG_OFFLINE"}], "pivot": {"status": "offline"}}]
              },
              {
                "hostname": "us10005.nordvpn.com",
                "station": "203.0.113.5",
                "status": "online",
                "load": 35,
                "locations": [{"country": {"name": "United States", "code": "US", "city": {"name": "New York", "latitude": 40.7, "longitude": -74.0}}}],
                "groups": [{"identifier": "legacy_standard"}, {"identifier": "legacy_p2p"}],
                "technologies": [{"identifier": "wireguard_udp", "metadata": [{"name": "public_key", "value": "PUB_STD"}], "pivot": {"status": "online"}}]
              }
            ]
        """.trimIndent()

        val list = NordVpnRelayList.parse(body, fetchedAtEpochMs = 1_000L, maxPerCity = 1)
        assertEquals(listOf("us10005.nordvpn.com"), list.relaysIn("us-new-york").map { it.hostname })
        assertTrue(list.standardOnly)
    }

    @Test
    fun builtInServerChooser_refreshesPreFixNordVpnCacheEvenWhenFresh() = runTest {
        val staleUnfiltered = NordVpnRelayList(
            relays = listOf(NordVpnRelay("us-ded.nordvpn.com", "us-new-york", "PUB_DED", "203.0.113.1", load = 0)),
            cities = listOf(NordVpnCity("us-new-york", "New York", "United States", "US", 40.7, -74.0)),
            fetchedAtEpochMs = 1_000L,
            standardOnly = false
        )
        val freshFiltered = NordVpnRelayList(
            relays = listOf(NordVpnRelay("us-std.nordvpn.com", "us-new-york", "PUB_STD", "203.0.113.2", load = 30)),
            cities = listOf(NordVpnCity("us-new-york", "New York", "United States", "US", 40.7, -74.0)),
            fetchedAtEpochMs = 2_000L,
            standardOnly = true
        )
        var fetchCalls = 0
        var saved: NordVpnRelayList? = staleUnfiltered
        val fakeNordApi = object : NordVpnApi {
            override suspend fun fetchRelays(
                nowEpochMs: Long,
                keepHostnames: Set<String>,
                dedicatedServerIds: List<Long>
            ): NordVpnRelayList {
                fetchCalls++
                return freshFiltered
            }
            override suspend fun fetchCredentials(accessToken: String) = NordVpnSignIn.Failed(NordVpnSignInError.UNAVAILABLE)
        }
        val fakeMullvadApi = object : MullvadApi {
            override suspend fun fetchRelays(nowEpochMs: Long) = null
            override suspend fun addDevice(accountNumber: String, publicKey: String, privateKey: String) =
                MullvadSignIn.Failed(MullvadSignInError.UNAVAILABLE)
            override suspend fun removeDevice(device: tv.tellyport.data.MullvadDevice) = false
        }
        val chooser = BuiltInServerChooser(
            mullvadDevice = { null },
            savedRelays = { null },
            saveRelays = {},
            lastServer = { null },
            api = fakeMullvadApi,
            nordVpnAccount = { NordVpnAccount("KEY") },
            savedNordVpnRelays = { saved },
            saveNordVpnRelays = { saved = it },
            nordVpnApi = fakeNordApi,
            now = { 2_000L }
        )

        val first = chooser.nordVpnRelays()
        assertEquals(1, fetchCalls)
        assertEquals(listOf("us-std.nordvpn.com"), first!!.relays.map { it.hostname })

        val second = chooser.nordVpnRelays()
        assertEquals(1, fetchCalls)
        assertEquals(listOf("us-std.nordvpn.com"), second!!.relays.map { it.hostname })
    }

    @Test
    fun parseDedicatedServerIds_extractsActiveDedicatedIpServersAndSkipsExpired() {
        val nowMs = java.time.Instant.parse("2026-12-26T12:00:00Z").toEpochMilli()
        val body = """
            [
              {
                "id": 111,
                "service": {"id": 1, "identifier": "vpn"},
                "expires_at": "2027-06-01 00:00:00",
                "details": {"servers": [{"id": 9999}]}
              },
              {
                "id": 222,
                "service": {"id": 11, "identifier": "dedicated_ip"},
                "expires_at": "2027-06-01 00:00:00",
                "details": {"servers": [{"id": 1002778}, {"id": 1002779}]}
              },
              {
                "id": 333,
                "service": {"id": 11, "identifier": "dedicated_ip"},
                "expires_at": "2026-01-01 00:00:00",
                "details": {"servers": [{"id": 1002780}]}
              }
            ]
        """.trimIndent()

        val ids = NordVpnRelayList.parseDedicatedServerIds(body, nowEpochMs = nowMs)
        assertEquals(listOf(1002778L, 1002779L), ids)
    }

    @Test
    fun httpNordVpnApi_fetchesDedicatedServerIdsAndMergesDedicatedRelays() = runTest {
        val expectedToken = "d".repeat(64)
        val expectedAuth = "Basic " + Base64.getEncoder().encodeToString("token:$expectedToken".toByteArray())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/users/services/credentials") { exchange ->
            if (exchange.requestHeaders.getFirst("Authorization") == expectedAuth) {
                val payload = """{"nordlynx_private_key":"TEST_KEY"}""".toByteArray()
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            } else {
                exchange.sendResponseHeaders(401, -1)
                exchange.close()
            }
        }
        server.createContext("/v1/users/services") { exchange ->
            if (exchange.requestHeaders.getFirst("Authorization") == expectedAuth) {
                val payload = """
                    [{"id":439594579,"service":{"id":11,"identifier":"dedicated_ip"},
                      "expires_at":"2028-01-01 00:00:00",
                      "details":{"servers":[{"id":1002778}]}}]
                """.trimIndent().toByteArray()
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            } else {
                exchange.sendResponseHeaders(401, -1)
                exchange.close()
            }
        }
        server.createContext("/v1/servers") { exchange ->
            val query = exchange.requestURI.rawQuery.orEmpty()
            val payload = if (query.contains("servers.id%5D=1002778")) {
                """
                [{"hostname":"us2943.nordvpn.com","station":"203.0.113.99","status":"online","load":0,
                  "locations":[{"country":{"name":"United States","code":"US","city":{"name":"New York","latitude":40.7,"longitude":-74.0}}}],
                  "groups":[{"identifier":"legacy_dedicated_ip"}],
                  "technologies":[{"identifier":"wireguard_udp","metadata":[{"name":"public_key","value":"DED_PUB"}],"pivot":{"status":"online"}}]}]
                """.trimIndent()
            } else {
                """
                [{"hostname":"us5825.nordvpn.com","station":"203.0.113.10","status":"online","load":30,
                  "locations":[{"country":{"name":"United States","code":"US","city":{"name":"New York","latitude":40.7,"longitude":-74.0}}}],
                  "groups":[{"identifier":"legacy_standard"}],
                  "technologies":[{"identifier":"wireguard_udp","metadata":[{"name":"public_key","value":"STD_PUB"}],"pivot":{"status":"online"}}]}]
                """.trimIndent()
            }.toByteArray()
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()
        try {
            val api = HttpNordVpnApi(
                baseUrl = "http://127.0.0.1:${server.address.port}",
                now = { java.time.Instant.parse("2026-12-26T12:00:00Z").toEpochMilli() }
            )
            val signIn = api.fetchCredentials(expectedToken) as NordVpnSignIn.Done
            assertEquals(listOf(1002778L), signIn.account.dedicatedServerIds)

            val relays = api.fetchRelays(nowEpochMs = 5_000L, dedicatedServerIds = signIn.account.dedicatedServerIds)!!
            // Standard city candidates exclude dedicated servers; dedicatedRelays exposes them.
            assertEquals(listOf("us5825.nordvpn.com"), relays.candidates("us-new-york").map { it.hostname })
            assertEquals(listOf("us2943.nordvpn.com"), relays.dedicatedRelaysIn("US").map { it.hostname })
            assertEquals("us2943.nordvpn.com", relays.dedicatedRelay("us2943.nordvpn.com")?.hostname)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun builtInServerChooser_selectsDedicatedIpServerWhenConfigured() = runTest {
        val relayList = NordVpnRelayList(
            relays = listOf(
                NordVpnRelay("us5825.nordvpn.com", "us-new-york", "STD_PUB", "203.0.113.10", load = 30, dedicated = false),
                NordVpnRelay("us2943.nordvpn.com", "us-new-york", "DED_PUB", "203.0.113.99", load = 0, dedicated = true)
            ),
            cities = listOf(NordVpnCity("us-new-york", "New York", "United States", "US", 40.7, -74.0)),
            fetchedAtEpochMs = 1_000L,
            standardOnly = true
        )
        val fakeNordApi = object : NordVpnApi {
            override suspend fun fetchRelays(nowEpochMs: Long, keepHostnames: Set<String>, dedicatedServerIds: List<Long>) = relayList
            override suspend fun fetchCredentials(accessToken: String) = NordVpnSignIn.Failed(NordVpnSignInError.UNAVAILABLE)
        }
        val fakeMullvadApi = object : MullvadApi {
            override suspend fun fetchRelays(nowEpochMs: Long) = null
            override suspend fun addDevice(accountNumber: String, publicKey: String, privateKey: String) =
                MullvadSignIn.Failed(MullvadSignInError.UNAVAILABLE)
            override suspend fun removeDevice(device: tv.tellyport.data.MullvadDevice) = false
        }
        val chooser = BuiltInServerChooser(
            mullvadDevice = { null },
            savedRelays = { null },
            saveRelays = {},
            lastServer = { null },
            api = fakeMullvadApi,
            nordVpnAccount = { NordVpnAccount("KEY", dedicatedServerIds = listOf(1002778L)) },
            savedNordVpnRelays = { relayList },
            saveNordVpnRelays = {},
            nordVpnApi = fakeNordApi,
            now = { 2_000L }
        )

        val dedicatedProfile = RegionalProfile(
            id = "ny",
            name = "New York",
            regionCode = "US",
            latitude = 40.7,
            longitude = -74.0,
            vpnBackend = VpnBackend.NORDVPN,
            nordVpnLocation = "us-new-york",
            nordVpnDedicatedServer = "us2943.nordvpn.com"
        )
        val chosen = chooser.serversFor(dedicatedProfile)
        assertNull(chosen.problem)
        assertEquals(listOf("us2943.nordvpn.com"), chosen.servers.map { it.name })
        assertTrue(dedicatedProfile.ownsServer("us2943.nordvpn.com"))
        assertFalse(dedicatedProfile.ownsServer("us5825.nordvpn.com"))

        // Dedicated IP in a mismatched country is rejected.
        val wrongCountry = chooser.serversFor(dedicatedProfile.copy(regionCode = "UK"))
        assertTrue(wrongCountry.servers.isEmpty())
        assertNotNull(wrongCountry.problem)
    }

    @Test
    fun builtInServerChooser_preservesCachedDedicatedRelayAndRetriesAfterPartialFailure() = runTest {
        val cachedComplete = NordVpnRelayList(
            relays = listOf(
                NordVpnRelay("us5825.nordvpn.com", "us-new-york", "STD_PUB", "203.0.113.10", load = 30),
                NordVpnRelay("us2943.nordvpn.com", "us-new-york", "DED_PUB", "203.0.113.99", load = 0, dedicated = true, dedicatedServerId = 1002778L)
            ),
            cities = listOf(NordVpnCity("us-new-york", "New York", "United States", "US", 40.7, -74.0)),
            fetchedAtEpochMs = 1_000L,
            standardOnly = true,
            dedicatedComplete = true,
            dedicatedServerIds = listOf(1002778L)
        )
        val partialRefresh = NordVpnRelayList(
            relays = listOf(
                NordVpnRelay("us5826.nordvpn.com", "us-new-york", "STD_PUB_2", "203.0.113.11", load = 20)
            ),
            cities = listOf(NordVpnCity("us-new-york", "New York", "United States", "US", 40.7, -74.0)),
            fetchedAtEpochMs = BuiltInServerChooser.RELAYS_MAX_AGE_MS + 2_000L,
            standardOnly = true,
            dedicatedComplete = false,
            dedicatedServerIds = listOf(1002778L)
        )
        val recoveredRefresh = partialRefresh.copy(
            relays = partialRefresh.relays + NordVpnRelay(
                "us2943.nordvpn.com",
                "us-new-york",
                "DED_PUB_NEW",
                "203.0.113.99",
                load = 0,
                dedicated = true,
                dedicatedServerId = 1002778L
            ),
            dedicatedComplete = true
        )

        var clockMs = BuiltInServerChooser.RELAYS_MAX_AGE_MS + 2_000L
        var fetchCalls = 0
        var saved: NordVpnRelayList? = cachedComplete
        val fakeNordApi = object : NordVpnApi {
            override suspend fun fetchRelays(
                nowEpochMs: Long,
                keepHostnames: Set<String>,
                dedicatedServerIds: List<Long>
            ): NordVpnRelayList {
                fetchCalls++
                return if (fetchCalls == 1) {
                    partialRefresh.copy(fetchedAtEpochMs = nowEpochMs)
                } else {
                    recoveredRefresh.copy(fetchedAtEpochMs = nowEpochMs)
                }
            }
            override suspend fun fetchCredentials(accessToken: String) = NordVpnSignIn.Failed(NordVpnSignInError.UNAVAILABLE)
        }
        val fakeMullvadApi = object : MullvadApi {
            override suspend fun fetchRelays(nowEpochMs: Long) = null
            override suspend fun addDevice(accountNumber: String, publicKey: String, privateKey: String) =
                MullvadSignIn.Failed(MullvadSignInError.UNAVAILABLE)
            override suspend fun removeDevice(device: tv.tellyport.data.MullvadDevice) = false
        }
        val chooser = BuiltInServerChooser(
            mullvadDevice = { null },
            savedRelays = { null },
            saveRelays = {},
            lastServer = { null },
            api = fakeMullvadApi,
            nordVpnAccount = { NordVpnAccount("KEY", dedicatedServerIds = listOf(1002778L)) },
            savedNordVpnRelays = { saved },
            saveNordVpnRelays = { saved = it },
            nordVpnApi = fakeNordApi,
            now = { clockMs }
        )

        // First refresh fails dedicated lookup: preserves cached dedicated relay and stays incomplete.
        val afterPartial = chooser.nordVpnRelays()!!
        assertEquals(1, fetchCalls)
        assertFalse(afterPartial.dedicatedComplete)
        assertEquals("us2943.nordvpn.com", afterPartial.dedicatedRelay("us2943.nordvpn.com")?.hostname)
        assertEquals("DED_PUB", afterPartial.dedicatedRelay("us2943.nordvpn.com")?.publicKey)

        // Within the 15-minute incomplete window, reuse cache instead of re-downloading on every switch.
        clockMs += BuiltInServerChooser.INCOMPLETE_RELAYS_MAX_AGE_MS - 1_000L
        chooser.nordVpnRelays()
        assertEquals(1, fetchCalls)

        // After 15 minutes, retries instead of waiting 24 hours.
        clockMs += 1_000L
        val afterRetry = chooser.nordVpnRelays()!!
        assertEquals(2, fetchCalls)
        assertTrue(afterRetry.dedicatedComplete)
        assertEquals("DED_PUB_NEW", afterRetry.dedicatedRelay("us2943.nordvpn.com")?.publicKey)

        // Once complete, subsequent calls within 24h hit cache.
        clockMs += BuiltInServerChooser.INCOMPLETE_RELAYS_MAX_AGE_MS + 1_000L
        chooser.nordVpnRelays()
        assertEquals(2, fetchCalls)
    }

    @Test
    fun sharesSession_doesNotShareBetweenStandardAndDedicatedNordVpnProfiles() {
        val standardProfile = RegionalProfile(
            id = "ny-std",
            name = "New York",
            regionCode = "US",
            latitude = 40.7,
            longitude = -74.0,
            vpnBackend = VpnBackend.NORDVPN,
            nordVpnLocation = "us-new-york"
        )
        val dedicatedProfile = standardProfile.copy(
            id = "ny-ded",
            nordVpnDedicatedServer = "us2943.nordvpn.com"
        )
        val dedicatedSession = tv.tellyport.data.ActiveVpnSession(
            profileId = "ny-ded",
            vpnBackend = VpnBackend.NORDVPN,
            tunnelName = "us2943.nordvpn.com",
            regionCode = "US",
            dedicated = true
        )
        val standardSession = tv.tellyport.data.ActiveVpnSession(
            profileId = "ny-std",
            vpnBackend = VpnBackend.NORDVPN,
            tunnelName = "us5825.nordvpn.com",
            regionCode = "US",
            dedicated = false
        )

        assertTrue(sharesSession(dedicatedSession, dedicatedProfile))
        assertFalse(sharesSession(dedicatedSession, standardProfile))
        assertTrue(sharesSession(standardSession, standardProfile))
        assertFalse(sharesSession(standardSession, dedicatedProfile))
    }

    @Test
    fun httpNordVpnApi_marksDiscoveryFailedOnServicesErrorAndIncompleteWhenDedicatedOffline() = runTest {
        val token = "e".repeat(64)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/users/services/credentials") { exchange ->
            val payload = """{"nordlynx_private_key":"TEST_KEY"}""".toByteArray()
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.createContext("/v1/users/services") { exchange ->
            exchange.sendResponseHeaders(500, -1)
            exchange.close()
        }
        server.createContext("/v1/servers") { exchange ->
            val query = exchange.requestURI.rawQuery.orEmpty()
            val payload = if (query.contains("servers.id%5D=1002778")) {
                // Dedicated server is temporarily offline.
                """
                [{"hostname":"us2943.nordvpn.com","station":"203.0.113.99","status":"offline","load":0,
                  "locations":[{"country":{"name":"United States","code":"US","city":{"name":"New York","latitude":40.7,"longitude":-74.0}}}],
                  "groups":[{"identifier":"legacy_dedicated_ip"}],
                  "technologies":[{"identifier":"wireguard_udp","metadata":[{"name":"public_key","value":"DED_PUB"}],"pivot":{"status":"offline"}}]}]
                """.trimIndent()
            } else {
                """
                [{"hostname":"us5825.nordvpn.com","station":"203.0.113.10","status":"online","load":30,
                  "locations":[{"country":{"name":"United States","code":"US","city":{"name":"New York","latitude":40.7,"longitude":-74.0}}}],
                  "groups":[{"identifier":"legacy_standard"}],
                  "technologies":[{"identifier":"wireguard_udp","metadata":[{"name":"public_key","value":"STD_PUB"}],"pivot":{"status":"online"}}]}]
                """.trimIndent()
            }.toByteArray()
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
        server.start()
        try {
            val api = HttpNordVpnApi(baseUrl = "http://127.0.0.1:${server.address.port}")
            val signIn = api.fetchCredentials(token) as NordVpnSignIn.Done
            assertTrue(signIn.dedicatedDiscoveryFailed)
            assertTrue(signIn.account.dedicatedServerIds.isEmpty())

            val relays = api.fetchRelays(nowEpochMs = 5_000L, dedicatedServerIds = listOf(1002778L))!!
            assertFalse(relays.dedicatedComplete)
            assertTrue(relays.dedicatedRelays.isEmpty())
            assertEquals(listOf(1002778L), relays.dedicatedServerIds)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun builtInServerChooser_refreshesWhenAccountDedicatedAssignmentsChange() = runTest {
        val oldCache = NordVpnRelayList(
            relays = listOf(NordVpnRelay("us5825.nordvpn.com", "us-new-york", "STD_PUB", "203.0.113.10", load = 30)),
            cities = listOf(NordVpnCity("us-new-york", "New York", "United States", "US", 40.7, -74.0)),
            fetchedAtEpochMs = 1_000L,
            standardOnly = true,
            dedicatedComplete = true,
            dedicatedServerIds = emptyList()
        )
        val refreshedWithDedicated = oldCache.copy(
            relays = oldCache.relays + NordVpnRelay(
                "us2943.nordvpn.com",
                "us-new-york",
                "DED_PUB",
                "203.0.113.99",
                load = 0,
                dedicated = true,
                dedicatedServerId = 1002778L
            ),
            fetchedAtEpochMs = 2_000L,
            dedicatedServerIds = listOf(1002778L)
        )
        var fetchCalls = 0
        var saved: NordVpnRelayList? = oldCache
        val fakeNordApi = object : NordVpnApi {
            override suspend fun fetchRelays(
                nowEpochMs: Long,
                keepHostnames: Set<String>,
                dedicatedServerIds: List<Long>
            ): NordVpnRelayList? {
                fetchCalls++
                // First (forced sign-in) refresh fails; second (non-forced) refresh succeeds.
                return if (fetchCalls == 1) null else refreshedWithDedicated
            }
            override suspend fun fetchCredentials(accessToken: String) = NordVpnSignIn.Failed(NordVpnSignInError.UNAVAILABLE)
        }
        val fakeMullvadApi = object : MullvadApi {
            override suspend fun fetchRelays(nowEpochMs: Long) = null
            override suspend fun addDevice(accountNumber: String, publicKey: String, privateKey: String) =
                MullvadSignIn.Failed(MullvadSignInError.UNAVAILABLE)
            override suspend fun removeDevice(device: tv.tellyport.data.MullvadDevice) = false
        }
        val chooser = BuiltInServerChooser(
            mullvadDevice = { null },
            savedRelays = { null },
            saveRelays = {},
            lastServer = { null },
            api = fakeMullvadApi,
            nordVpnAccount = { NordVpnAccount("KEY", dedicatedServerIds = listOf(1002778L)) },
            savedNordVpnRelays = { saved },
            saveNordVpnRelays = { saved = it },
            nordVpnApi = fakeNordApi,
            now = { 2_000L }
        )

        // Forced refresh on sign-in fails and falls back to oldCache.
        val afterFailedSignIn = chooser.nordVpnRelays(forceRefresh = true)!!
        assertEquals(1, fetchCalls)
        assertTrue(afterFailedSignIn.dedicatedRelays.isEmpty())

        // Subsequent non-forced call still retries because oldCache doesn't cover 1002778L.
        val recovered = chooser.nordVpnRelays(forceRefresh = false)!!
        assertEquals(2, fetchCalls)
        assertEquals(listOf("us2943.nordvpn.com"), recovered.dedicatedRelays.map { it.hostname })

        // Once saved cache matches 1002778L, non-forced calls hit cache.
        chooser.nordVpnRelays(forceRefresh = false)
        assertEquals(2, fetchCalls)
    }
}
