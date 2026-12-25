package tv.tellyport.vpn

import com.sun.net.httpserver.HttpServer
import com.wireguard.crypto.KeyPair
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.tellyport.data.ProfileBackupCodec
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.WindscribeAccount
import tv.tellyport.ui.effectiveWindscribeLocation
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

class WindscribeTest {

    private val locationsBody = """
        {
          "data": {
            "locations": [
              {
                "id": 1,
                "name": "Austria",
                "country_code": "AT",
                "short_name": "AT",
                "premium_only": 1,
                "datacenters": [
                  {
                    "id": 101,
                    "city": "Vienna",
                    "nick": "Boltzmanngasse",
                    "iata": "VIE",
                    "status": 1,
                    "gps": "48.21,16.37",
                    "wg_pubkey": "k-vie-1",
                    "wg_endpoint": "vie-001.example.net",
                    "premium": 1
                  },
                  {
                    "id": 102,
                    "city": "Vienna",
                    "nick": "Hofburg",
                    "iata": "VIE",
                    "status": 0,
                    "gps": "48.21,16.37",
                    "wg_pubkey": "k-vie-2",
                    "wg_endpoint": "vie-002.example.net",
                    "premium": 1
                  }
                ]
              },
              {
                "id": 2,
                "name": "United Kingdom",
                "country_code": "GB",
                "short_name": "UK",
                "premium_only": 0,
                "datacenters": [
                  {
                    "id": 201,
                    "city": "London",
                    "nick": "Custard",
                    "iata": "LHR",
                    "status": 1,
                    "gps": "51.51,-0.12",
                    "wg_pubkey": "k-lon-1",
                    "wg_endpoint": "lon-001.example.net:65142",
                    "premium": 0
                  },
                  {
                    "id": 202,
                    "city": "London",
                    "nick": "Crumpets",
                    "iata": "LHR",
                    "status": 1,
                    "gps": "51.51,-0.12",
                    "wg_pubkey": "k-lon-2",
                    "wg_endpoint": "lon-002.example.net",
                    "premium": 1
                  },
                  {
                    "id": 203,
                    "city": "Manchester",
                    "nick": "United",
                    "iata": "MAN",
                    "status": 1,
                    "gps": "53.48,-2.24",
                    "wg_pubkey": "k-man-1",
                    "wg_endpoint": "man-001.example.net",
                    "premium": 1
                  },
                  {
                    "id": 204,
                    "city": "Edinburgh",
                    "nick": "Broken",
                    "status": 1,
                    "gps": "55.95,-3.19"
                  }
                ]
              }
            ]
          }
        }
    """.trimIndent()

    private val proRelays = WindscribeRelayList.parse(locationsBody, fetchedAtEpochMs = 10L, isPremium = true)

    private val sampleAccount = WindscribeAccount(
        username = "sample-user",
        sessionAuthHash = "session-token",
        isPremium = true,
        alcCountries = emptyList(),
        deviceId = "00000000-0000-0000-0000-000000000001",
        privateKey = KeyPair().privateKey.toBase64(),
        publicKey = KeyPair().publicKey.toBase64(),
        presharedKey = KeyPair().publicKey.toBase64(),
        ipv4Address = "100.64.12.34/32",
        ipv6Address = "fd54:4::1234/128",
        allowedIps = "0.0.0.0/0, ::/0"
    )

    @Test
    fun parse_filtersByPlan_andMapsUkToGb() {
        assertEquals(listOf("at-vienna"), proRelays.citiesIn("AT").map { it.code })
        assertEquals(listOf("gb-london", "gb-manchester"), proRelays.citiesIn("UK").map { it.code })

        val freeRelays = WindscribeRelayList.parse(locationsBody, fetchedAtEpochMs = 10L, isPremium = false)
        assertTrue(freeRelays.citiesIn("AT").isEmpty())
        assertEquals(listOf("gb-london"), freeRelays.citiesIn("UK").map { it.code })
        assertEquals(1, freeRelays.relaysIn("gb-london").size)

        val alcRelays = WindscribeRelayList.parse(
            locationsBody,
            fetchedAtEpochMs = 10L,
            isPremium = false,
            alcCountries = setOf("AT")
        )
        assertEquals(listOf("at-vienna"), alcRelays.citiesIn("AT").map { it.code })
    }

    @Test
    fun candidates_skipsInactive_andPutsPreferredFirst() {
        val keepOrder: (List<WindscribeRelay>) -> List<WindscribeRelay> = { it }
        assertEquals(listOf("at-vienna-boltzmanngasse"), proRelays.candidates("at-vienna", shuffle = keepOrder).map { it.hostname })
        assertEquals(
            listOf("gb-london-crumpets", "gb-london-custard"),
            proRelays.candidates("gb-london", preferred = "gb-london-crumpets", shuffle = keepOrder).map { it.hostname }
        )
    }

    @Test
    fun nearestCity_andEffectiveLocation_respectCountry() {
        assertEquals("gb-manchester", proRelays.nearestCity("UK", 53.5, -2.2)?.code)
        assertEquals("at-vienna", effectiveWindscribeLocation(null, proRelays, "AT", 48.2, 16.3))
        // City from another country is discarded.
        assertEquals("at-vienna", effectiveWindscribeLocation("gb-london", proRelays, "AT", 48.2, 16.3))
    }

    @Test
    fun deriveAddresses_producesDeterministicAddressesInsideCidr() {
        val pubKey = KeyPair().publicKey.toBase64()
        val ipv4 = deriveWindscribeIpv4(pubKey, "100.64.0.0/10")
        assertNotNull(ipv4)
        assertEquals(ipv4, deriveWindscribeIpv4(pubKey, "100.64.0.0/10"))
        assertTrue(ipv4!!, ipv4.startsWith("100.") && ipv4.endsWith("/32"))
        val secondOctet = ipv4.substringAfter("100.").substringBefore('.').toInt()
        assertTrue("Second octet $secondOctet outside /10", secondOctet in 64..127)

        val ipv6 = deriveWindscribeIpv6(pubKey, "fd54:4::/64")
        assertNotNull(ipv6)
        assertEquals(ipv6, deriveWindscribeIpv6(pubKey, "fd54:4::/64"))
        assertTrue(ipv6!!, ipv6.startsWith("fd54:4:") && ipv6.endsWith("/128"))

        assertNull(deriveWindscribeIpv4("not-base64!!!", "100.64.0.0/10"))
        assertNull(deriveWindscribeIpv4(pubKey, "100.64.0.0/99"))
    }

    @Test
    fun windscribeConfig_isValidWireGuardConfig_andFormatsPort() {
        val peerKey = KeyPair().publicKey.toBase64()
        val relayNoPort = proRelays.relays.first { it.hostname == "at-vienna-boltzmanngasse" }.copy(publicKey = peerKey)
        val relayWithPort = proRelays.relays.first { it.hostname == "gb-london-custard" }.copy(publicKey = peerKey)

        val cfg1 = windscribeConfig(sampleAccount, relayNoPort)
        assertTrue(cfg1, isValidWireGuardConfig(cfg1))
        assertTrue(cfg1, cfg1.contains("PresharedKey = ${sampleAccount.presharedKey}"))
        assertTrue(cfg1, cfg1.contains("DNS = $WINDSCRIBE_DNS"))
        assertTrue(cfg1, cfg1.contains("Endpoint = vie-001.example.net:$WINDSCRIBE_PORT"))

        val cfg2 = windscribeConfig(sampleAccount, relayWithPort)
        assertTrue(cfg2, isValidWireGuardConfig(cfg2))
        assertTrue(cfg2, cfg2.contains("Endpoint = lon-001.example.net:65142"))
    }

    @Test
    fun httpApi_handlesLazyLogin_forceInitRetry_relays_andSignOut() = runTest {
        val pollCount = AtomicInteger(0)
        val initCount = AtomicInteger(0)
        var sawForceInit = false
        var sawDeleteSession = false

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/XpressLogin") { ex ->
            val body = if (ex.requestMethod == "POST") {
                """{"data":{"xpress_code":"ABC123","sig":"sig-1","time":1,"ttl":300}}"""
            } else {
                if (pollCount.incrementAndGet() == 1) {
                    """{"data":{}}"""
                } else {
                    """{"data":{"session_auth_hash":"hash-ok"}}"""
                }
            }
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/Session") { ex ->
            val body = if (ex.requestMethod == "DELETE") {
                sawDeleteSession = true
                """{"data":{"success":1}}"""
            } else {
                """{"data":{"username":"alice","is_premium":1,"status":1,"alc":["AT"]}}"""
            }
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/WgConfigs/init") { ex ->
            val reqBody = ex.requestBody.bufferedReader().readText()
            val body = if (initCount.incrementAndGet() == 1) {
                """{"errorCode":1313,"errorMessage":"Key limit"}"""
            } else {
                sawForceInit = reqBody.contains("force_init=1")
                """{"data":{"config":{"PresharedKey":"${sampleAccount.presharedKey}","AllowedIPs":"0.0.0.0/0","AllowedIPsV6":"::/0","HashedCIDR":["100.64.0.0/10"],"HashedCIDRv6":["fd54:4::/64"]}}}"""
            }
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/Inventory/locations") { ex ->
            val bytes = locationsBody.toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val api = HttpWindscribeApi(baseUrl = "http://127.0.0.1:${server.address.port}")
            val start = api.startLazyLogin()
            assertNotNull(start)
            assertEquals("ABC123", start!!.code)

            assertEquals(WindscribeLazyLoginPoll.Pending, api.pollLazyLogin(start.code, start.signature))
            val approved = api.pollLazyLogin(start.code, start.signature)
            assertEquals(WindscribeLazyLoginPoll.Approved("hash-ok"), approved)

            val kp = KeyPair()
            val signIn = api.completeSignIn("hash-ok", kp.publicKey.toBase64(), kp.privateKey.toBase64(), "dev-1")
            assertTrue("Expected Done, got $signIn", signIn is WindscribeSignIn.Done)
            assertTrue("Expected retry with force_init=1", sawForceInit)
            val account = (signIn as WindscribeSignIn.Done).account
            assertEquals("alice", account.username)
            assertTrue(account.isPremium)
            assertTrue(account.ipv4Address.endsWith("/32"))

            val relays = api.fetchRelays(account, nowEpochMs = 100L)
            assertNotNull(relays)
            assertEquals(listOf("at-vienna"), relays!!.citiesIn("AT").map { it.code })

            assertTrue(api.signOut(account.sessionAuthHash))
            assertTrue(sawDeleteSession)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun builtInServerChooser_selectsWindscribeServers_andChecksOwnsServer() = runTest {
        var saved: WindscribeRelayList? = null
        val fakeApi = object : WindscribeApi {
            override suspend fun startLazyLogin(): WindscribeLazyLoginStart? = null
            override suspend fun pollLazyLogin(code: String, signature: String) = WindscribeLazyLoginPoll.Pending
            override suspend fun completeSignIn(
                sessionAuthHash: String,
                publicKey: String,
                privateKey: String,
                deviceId: String
            ) = WindscribeSignIn.Failed(WindscribeSignInError.UNAVAILABLE)

            override suspend fun fetchRelays(account: WindscribeAccount, nowEpochMs: Long) = proRelays
            override suspend fun signOut(sessionAuthHash: String) = true
        }
        val chooser = BuiltInServerChooser(
            mullvadDevice = { null },
            savedRelays = { null },
            saveRelays = {},
            lastServer = { "gb-london-crumpets" },
            api = object : MullvadApi {
                override suspend fun fetchRelays(nowEpochMs: Long) = null
                override suspend fun addDevice(accountNumber: String, publicKey: String, privateKey: String) =
                    MullvadSignIn.Failed(MullvadSignInError.UNAVAILABLE)
                override suspend fun removeDevice(device: tv.tellyport.data.MullvadDevice) = false
            },
            windscribeAccount = { sampleAccount },
            savedWindscribeRelays = { saved },
            saveWindscribeRelays = { saved = it },
            windscribeApi = fakeApi,
            now = { 1_000L },
            shuffleWindscribe = { it }
        )

        val profile = RegionalProfile(
            id = "uk-ws",
            name = "London",
            regionCode = "UK",
            latitude = 51.51,
            longitude = -0.12,
            vpnBackend = VpnBackend.WINDSCRIBE,
            windscribeLocation = "gb-london"
        )
        val result = chooser.serversFor(profile)
        assertNull(result.problem)
        assertEquals(listOf("gb-london-crumpets", "gb-london-custard"), result.servers.map { it.name })
        assertTrue(profile.ownsServer("gb-london-crumpets"))
        assertFalse(profile.ownsServer("at-vienna-boltzmanngasse"))

        // Portable backup preserves windscribeLocation without leaking credentials.
        val exported = ProfileBackupCodec.exportJson(listOf(profile))
        val parsed = ProfileBackupCodec.parseBackupJson(exported)
        assertEquals("gb-london", parsed.profiles.single().windscribeLocation)
        assertFalse(exported.contains(sampleAccount.sessionAuthHash))
    }

    @Test
    fun cgnatBuiltInTunnel_isAcceptedWhenEngineOwnsIt_andRejectedWhenExternal() {
        val profile = RegionalProfile(
            id = "at-ws",
            name = "Vienna",
            regionCode = "AT",
            latitude = 48.21,
            longitude = 16.37,
            vpnBackend = VpnBackend.WINDSCRIBE,
            windscribeLocation = "at-vienna"
        )
        // Windscribe assigns 100.64.0.0/10, which the address heuristic labels TAILSCALE.
        val liveCgnatVpn = VpnConnectionState(
            isConnected = true,
            networkHandle = 42L,
            inferredBackend = InferredVpnBackend.TAILSCALE,
            ipv4Addresses = listOf("100.64.12.34")
        )
        val session = tv.tellyport.data.ActiveVpnSession(
            profileId = "at-ws",
            vpnBackend = VpnBackend.WINDSCRIBE,
            tunnelName = "at-vienna-boltzmanngasse",
            networkHandle = 42L,
            regionCode = "AT"
        )

        // When Tellyport's own built-in WireGuard engine is running this tunnel, accept it.
        assertTrue(revalidateConnectedVpn(liveCgnatVpn, liveCgnatVpn, profile, builtInRunning = true))
        assertTrue(ProfileActivationCoordinator.isPersistedSessionValidForLiveVpn(liveCgnatVpn, session, builtInRunning = true))

        // When Tellyport's built-in engine is NOT running (external Tailscale), still reject it.
        assertFalse(revalidateConnectedVpn(liveCgnatVpn, liveCgnatVpn, profile, builtInRunning = false))
        assertFalse(ProfileActivationCoordinator.isPersistedSessionValidForLiveVpn(liveCgnatVpn, session, builtInRunning = false))

        // Conversely, while Tellyport's built-in WireGuard engine is running a CGNAT tunnel,
        // an external Tailscale profile must NOT treat that tunnel as already satisfied.
        val externalTailscale = RegionalProfile(
            id = "ts-ext",
            name = "Home",
            regionCode = "US",
            latitude = 40.71,
            longitude = -74.00,
            vpnBackend = VpnBackend.TAILSCALE
        )
        assertFalse(isVpnAlreadySatisfied(liveCgnatVpn, null, externalTailscale, builtInRunning = true))
        assertFalse(isLiveVpnCompatibleWithProfile(liveCgnatVpn, externalTailscale, builtInRunning = true))
        assertTrue(isVpnAlreadySatisfied(liveCgnatVpn, null, externalTailscale, builtInRunning = false))
    }

    @Test
    fun pollLazyLogin_returnsFailedOnMalformedJsonOrInvalidShape() = runTest {
        val call = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/XpressLogin") { ex ->
            val bytes = if (call.incrementAndGet() == 1) {
                "not-json-at-all".toByteArray()
            } else {
                """{"data":null}""".toByteArray()
            }
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val api = HttpWindscribeApi(baseUrl = "http://127.0.0.1:${server.address.port}")
            assertEquals(WindscribeLazyLoginPoll.Failed, api.pollLazyLogin("ABC123", "sig-1"))
            assertEquals(WindscribeLazyLoginPoll.Failed, api.pollLazyLogin("ABC123", "sig-1"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun fetchRelays_refreshesEntitlementsAfterPlanUpgrade() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/Session") { ex ->
            val bytes = """{"data":{"username":"alice","is_premium":1,"status":1,"alc":[]}}""".toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/Inventory/locations") { ex ->
            val bytes = locationsBody.toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val api = HttpWindscribeApi(baseUrl = "http://127.0.0.1:${server.address.port}")
            // Persisted account was signed in while Free, then upgraded to Pro on the server.
            val freeAccount = sampleAccount.copy(isPremium = false, alcCountries = emptyList())
            val relays = api.fetchRelays(freeAccount, nowEpochMs = 200L)
            assertNotNull(relays)
            assertEquals(listOf("at-vienna"), relays!!.citiesIn("AT").map { it.code })
        } finally {
            server.stop(0)
        }
    }
}
