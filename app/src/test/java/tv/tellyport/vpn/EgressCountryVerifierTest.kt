package tv.tellyport.vpn

import android.content.Intent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import tv.tellyport.data.IpSignalLevel
import tv.tellyport.data.VpnExit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.ActiveVpnSession
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.location.MockLocationStatus

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EgressCountryVerifierTest {

    private class FakeDispatcher : IntentDispatcher {
        val startedActivities = mutableListOf<Intent>()
        override fun sendBroadcast(intent: Intent) = Unit
        override fun startActivity(intent: Intent): Boolean {
            startedActivities.add(intent)
            return true
        }
        override fun resolveLaunchIntent(packageName: String): Intent {
            return Intent(Intent.ACTION_MAIN).apply { `package` = packageName }
        }
    }

    @Test
    fun verify_normalizesUkAndGbAsMatching() = runTest {
        val verifier = EgressCountryVerifier(object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String = "GB"
        })

        assertEquals(EgressCountryResult.Matched("UK"), verifier.verify("UK"))
        assertEquals(EgressCountryResult.Matched("UK"), verifier.verify("gb"))
    }

    @Test
    fun verify_reportsMismatchWhenCountriesDiffer() = runTest {
        val verifier = EgressCountryVerifier(object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String = "US"
        })

        assertEquals(
            EgressCountryResult.Mismatch(expectedCountry = "UK", actualCountry = "US"),
            verifier.verify("UK")
        )
    }

    @Test
    fun verify_skipsNonCountryRegionCodes() = runTest {
        var lookupCalls = 0
        val verifier = EgressCountryVerifier(object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String {
                lookupCalls++
                return "US"
            }
        })

        assertEquals(EgressCountryResult.Skipped, verifier.verify("VPN"))
        assertEquals(EgressCountryResult.Skipped, verifier.verify("   "))
        assertEquals(0, lookupCalls)
    }

    @Test
    fun verify_returnsUnavailableWhenLookupFailsOrReturnsNull() = runTest {
        val nullVerifier = EgressCountryVerifier(object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String? = null
        })
        assertTrue(nullVerifier.verify("AU") is EgressCountryResult.Unavailable)

        val throwingVerifier = EgressCountryVerifier(object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String? {
                throw RuntimeException("timeout")
            }
        })
        assertTrue(throwingVerifier.verify("AU") is EgressCountryResult.Unavailable)
    }

    @Test
    fun parseCountryCode_extractsFromCountryIsJsonAndPlainText() {
        assertEquals("GB", HttpEgressCountryLookup.parseCountryCode("""{"ip":"203.0.113.5","country":"GB"}"""))
        assertEquals("AU", HttpEgressCountryLookup.parseCountryCode("au\n"))
        assertNull(HttpEgressCountryLookup.parseCountryCode("""{"ip":"203.0.113.5"}"""))
        assertNull(HttpEgressCountryLookup.parseCountryCode("not-json-or-code"))
    }

    @Test
    fun parseEgress_keepsTheIp_onlyWhenItIsAnAddress() {
        assertEquals(
            EgressInfo("GB", VpnExit(ip = "203.0.113.5")),
            HttpEgressCountryLookup.parseEgress("""{"ip":"203.0.113.5","country":"GB"}""")
        )
        assertEquals(
            EgressInfo("US", VpnExit(ip = "2001:db8::1")),
            HttpEgressCountryLookup.parseEgress("""{"ip":"2001:db8::1","country":"US"}""")
        )
        assertEquals(EgressInfo("GB"), HttpEgressCountryLookup.parseEgress("""{"ip":"<b>hi</b>","country":"GB"}"""))
        assertEquals(EgressInfo("AU"), HttpEgressCountryLookup.parseEgress("au"))
    }

    @Test
    fun parseEgress_keepsTheCityPostcodeAndProvider_asShortPlainText() {
        assertEquals(
            EgressInfo("GB", VpnExit("203.0.113.5", "London", "EC1A", "Example Hosting", asn = 64500), asn = 64500),
            HttpEgressCountryLookup.parseEgress(
                """{"ip":"203.0.113.5","country":"GB","city":"London","postal":"EC1A","asn":{"number":64500,"organization":"Example Hosting"}}"""
            )
        )
        // Unknown fields come back null; a non-string or an overlong value is dropped.
        assertEquals(
            EgressInfo("GB", VpnExit(ip = "203.0.113.5")),
            HttpEgressCountryLookup.parseEgress(
                """{"ip":"203.0.113.5","country":"GB","city":null,"postal":12345,"asn":{"organization":"${"x".repeat(200)}"}}"""
            )
        )
    }

    @Test
    fun parseEgress_readsTheLocation_asAnObjectOrAPair_andDropsABadOne() {
        assertEquals(
            EgressInfo("GB", VpnExit(ip = "203.0.113.5", city = "London", latitude = 51.5, longitude = -0.19)),
            HttpEgressCountryLookup.parseEgress(
                """{"ip":"203.0.113.5","country":"GB","location":{"latitude":51.5,"longitude":-0.19}}"""
            )
        )
        assertEquals(
            EgressInfo("AU", VpnExit(city = "Sydney", latitude = -33.87, longitude = 151.21)),
            HttpEgressCountryLookup.parseEgress("""{"country":"AU","location":[-33.87,151.21]}""")
        )
        // Off the globe, as text, or half there: no location.
        listOf(
            """{"location":{"latitude":91,"longitude":0}}""",
            """{"location":["51.5","-0.19"]}""",
            """{"location":{"latitude":51.5}}""",
            """{"location":"London"}"""
        ).forEach { location ->
            val body = """{"ip":"203.0.113.5","country":"GB",""" + location.removePrefix("{")
            assertEquals(location, EgressInfo("GB", VpnExit(ip = "203.0.113.5")), HttpEgressCountryLookup.parseEgress(body))
        }
    }

    @Test
    fun parseEgress_namesTheMetroArea_notTheSuburb() {
        val kensington = """{"country":"GB","city":"Kensington","postal":"W8","location":{"latitude":51.50,"longitude":-0.19}}"""
        assertEquals(listOf("London W8"), HttpEgressCountryLookup.parseEgress(kensington)?.exit?.lines())
        // The suburb only when asked for, before the city.
        assertEquals(
            listOf("Kensington London W8"),
            HttpEgressCountryLookup.parseEgress(kensington)?.exit?.lines(show = tv.tellyport.data.StatusField.entries.toSet())
        )
        // A lookup that already names the metro area has no suburb to add.
        assertEquals(
            null,
            HttpEgressCountryLookup.parseEgress(
                """{"country":"GB","city":"London","location":{"latitude":51.50,"longitude":-0.19}}"""
            )?.exit?.suburb
        )
        // No big city near, or no location: the lookup's own name.
        assertEquals(
            "Ballarat",
            HttpEgressCountryLookup.parseEgress(
                """{"country":"AU","city":"Ballarat","location":{"latitude":-37.56,"longitude":143.85}}"""
            )?.exit?.city
        )
        assertEquals("Kensington", HttpEgressCountryLookup.parseEgress("""{"country":"GB","city":"Kensington"}""")?.exit?.city)
    }

    @Test
    fun theLookup_asksForTheLocation_andListsFallbacksInOrder() {
        assertTrue(HttpEgressCountryLookup.DEFAULT_ENDPOINT_URL.contains("location"))
        assertEquals(
            listOf(
                HttpEgressCountryLookup.IFCONFIG_CO_ENDPOINT_URL,
                HttpEgressCountryLookup.CLOUDFLARE_TRACE_ENDPOINT_URL
            ),
            HttpEgressCountryLookup.DEFAULT_FALLBACK_ENDPOINT_URLS
        )
    }

    @Test
    fun parseEgress_parsesIfconfigCoJson() {
        val body = """
            {
              "ip": "203.0.113.5",
              "country": "United Kingdom",
              "country_iso": "GB",
              "city": "Kensington",
              "zip_code": "W8",
              "latitude": 51.50,
              "longitude": -0.19,
              "asn": "AS64500",
              "asn_org": "Example Hosting LLC"
            }
        """.trimIndent()
        val parsed = HttpEgressCountryLookup.parseEgress(body)
        assertEquals(
            EgressInfo(
                countryCode = "GB",
                exit = VpnExit(
                    ip = "203.0.113.5",
                    city = "London",
                    postcode = "W8",
                    provider = "Example Hosting LLC",
                    suburb = "Kensington",
                    latitude = 51.50,
                    longitude = -0.19,
                    asn = 64500
                ),
                asn = 64500
            ),
            parsed
        )
    }

    @Test
    fun parseEgress_parsesCloudflareTraceAndRejectsUnknownLocations() {
        val trace = """
            fl=1333f102
            h=1.1.1.1
            ip=203.0.113.5
            loc=US
            tls=TLSv1.3
        """.trimIndent()
        assertEquals(EgressInfo("US", VpnExit(ip = "203.0.113.5")), HttpEgressCountryLookup.parseEgress(trace))

        val badIp = "ip=not-an-ip\nloc=GB\n"
        assertEquals(EgressInfo("GB", null), HttpEgressCountryLookup.parseEgress(badIp))

        // Cloudflare uses XX for unknown and T1 for Tor; neither is a country.
        assertNull(HttpEgressCountryLookup.parseEgress("ip=203.0.113.5\nloc=XX\n"))
        assertNull(HttpEgressCountryLookup.parseEgress("ip=203.0.113.5\nloc=T1\n"))
        assertNull(HttpEgressCountryLookup.parseEgress("ip=203.0.113.5\n"))
    }

    @Test
    fun httpLookup_fallsBackAcrossEndpointsAndStopsAtFirstSuccess() = runTest {
        val hits = mutableListOf<String>()
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        try {
            fun respond(exchange: com.sun.net.httpserver.HttpExchange, status: Int, body: String) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                exchange.sendResponseHeaders(status, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            server.createContext("/primary-ok") { ex ->
                hits += "/primary-ok"
                respond(ex, 200, """{"ip":"203.0.113.5","country":"GB","city":"London"}""")
            }
            server.createContext("/primary-500") { ex ->
                hits += "/primary-500"
                respond(ex, 500, "error")
            }
            server.createContext("/primary-html") { ex ->
                hits += "/primary-html"
                respond(ex, 200, "<html>blocked</html>")
            }
            server.createContext("/ifconfig-ok") { ex ->
                hits += "/ifconfig-ok"
                respond(ex, 200, """{"ip":"203.0.113.9","country":"United States","country_iso":"US","city":"Boston","zip_code":"02108","asn_org":"Example Net"}""")
            }
            server.createContext("/ifconfig-429") { ex ->
                hits += "/ifconfig-429"
                respond(ex, 429, "rate limited")
            }
            server.createContext("/trace-ok") { ex ->
                hits += "/trace-ok"
                respond(ex, 200, "h=1.1.1.1\nip=203.0.113.12\nloc=US\n")
            }
            server.start()
            val base = "http://127.0.0.1:${server.address.port}"

            // Closed port to simulate DNS sinkhole / ConnectException (0.0.0.0).
            val closedPort = java.net.ServerSocket(0).use { it.localPort }
            val closedUrl = "http://127.0.0.1:$closedPort/blocked"

            // Primary succeeds: fallback is not queried.
            hits.clear()
            val ok = HttpEgressCountryLookup(
                endpointUrls = listOf("$base/primary-ok", "$base/ifconfig-ok", "$base/trace-ok")
            ).fetchEgress()
            assertEquals(EgressInfo("GB", VpnExit(ip = "203.0.113.5", city = "London")), ok)
            assertEquals(listOf("/primary-ok"), hits)

            // Primary refused (ConnectException): falls back to ifconfig.co format.
            hits.clear()
            val fromIfconfig = HttpEgressCountryLookup(
                endpointUrls = listOf(closedUrl, "$base/ifconfig-ok", "$base/trace-ok")
            ).fetchEgress()
            assertEquals(
                EgressInfo("US", VpnExit(ip = "203.0.113.9", city = "Boston", postcode = "02108", provider = "Example Net")),
                fromIfconfig
            )
            assertEquals(listOf("/ifconfig-ok"), hits)

            // Primary unreadable HTML + second rate-limited (429): falls back to Cloudflare trace.
            hits.clear()
            val fromTrace = HttpEgressCountryLookup(
                endpointUrls = listOf("$base/primary-html", "$base/ifconfig-429", "$base/trace-ok")
            ).fetchEgress()
            assertEquals(EgressInfo("US", VpnExit(ip = "203.0.113.12")), fromTrace)
            assertEquals(listOf("/primary-html", "/ifconfig-429", "/trace-ok"), hits)

            // All fail -> returns null.
            hits.clear()
            val allFailed = HttpEgressCountryLookup(
                endpointUrls = listOf("$base/primary-500", "$base/ifconfig-429")
            ).fetchEgress()
            assertNull(allFailed)
            assertEquals(listOf("/primary-500", "/ifconfig-429"), hits)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun httpLookup_asksForTheOtherAddress_andTakesTheIpv4Reputation() = runTest {
        val hits = mutableListOf<String>()
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        fun page(path: String, body: String) = server.createContext(path) { ex ->
            hits += path
            ex.sendResponseHeaders(200, body.length.toLong())
            ex.responseBody.use { it.write(body.toByteArray()) }
        }
        val reputation = object : IpReputationLookup {
            override suspend fun classify(ip: String, asn: Long?) =
                if (':' in ip) IpReputation(streaming = IpSignalLevel.RED) else IpReputation(IpSignalLevel.YELLOW, IpSignalLevel.GREEN)
        }
        try {
            page("/v6-first", "{\"ip\":\"2001:db8::1\",\"country\":\"GB\",\"city\":\"London\"}")
            page("/v4-first", "{\"ip\":\"203.0.113.5\",\"country\":\"GB\"}")
            page("/v4", "ip=203.0.113.5\nloc=GB\n")
            page("/v6", "ip=2001:db8::1\nloc=US\n")
            server.start()
            val base = "http://127.0.0.1:${server.address.port}"
            fun lookup(first: String, hasIpv6: Boolean, v4: String = "/v4") = HttpEgressCountryLookup(
                endpointUrls = listOf(base + first),
                reputationLookup = reputation,
                ipv4Url = base + v4,
                ipv6Url = "$base/v6",
                hasIpv6 = { hasIpv6 }
            )

            val fromIpv6 = lookup("/v6-first", hasIpv6 = true).fetchEgress()!!
            assertEquals(VpnExit("2001:db8::1", "London", reputation = IpSignalLevel.YELLOW, streaming = IpSignalLevel.RED, otherIp = "203.0.113.5", otherCountryCode = "GB"), fromIpv6.exit)
            assertEquals("GB", fromIpv6.exit?.otherCountryCode)

            val fromIpv4 = lookup("/v4-first", hasIpv6 = true).fetchEgress()!!
            assertEquals("2001:db8::1", fromIpv4.exit?.otherIp)
            assertEquals("US", fromIpv4.exit?.otherCountryCode)

            // No IPv6 on the connection: nothing more is asked.
            hits.clear()
            assertNull(lookup("/v4-first", hasIpv6 = false).fetchEgress()?.exit?.otherIp)
            assertEquals(listOf("/v4-first"), hits)

            // The other address couldn't be found: left out, and the first answer still counts.
            val alone = lookup("/v6-first", hasIpv6 = true, v4 = "/missing").fetchEgress()!!
            assertEquals("GB", alone.countryCode)
            assertNull(alone.exit?.otherIp)
            assertNull(alone.exit?.reputation)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun httpLookup_checksBothAddressesAgainstTheConnectionsNetwork() = runTest {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        fun page(path: String, body: String) = server.createContext(path) { ex ->
            ex.sendResponseHeaders(200, body.length.toLong())
            ex.responseBody.use { it.write(body.toByteArray()) }
        }
        val asked = mutableListOf<Pair<String, Long?>>()
        val reputation = object : IpReputationLookup {
            override suspend fun classify(ip: String, asn: Long?): IpReputation {
                asked += ip to asn
                return IpReputation(streaming = IpSignalLevel.GREEN)
            }
        }
        try {
            page("/first", "{\"ip\":\"203.0.113.5\",\"country\":\"GB\",\"asn\":{\"number\":64500,\"organization\":\"Example\"}}")
            page("/v6", "ip=2001:db8::1\nloc=GB\n")
            server.start()
            val base = "http://127.0.0.1:${server.address.port}"
            val found = HttpEgressCountryLookup(
                endpointUrls = listOf("$base/first"),
                reputationLookup = reputation,
                ipv6Url = "$base/v6",
                hasIpv6 = { true }
            ).fetchEgress()!!
            assertEquals(listOf("203.0.113.5" to 64500L, "2001:db8::1" to 64500L), asked)
            assertEquals(IpSignalLevel.GREEN, found.exit?.streaming)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun parseEgress_readsTheNetworkNumber() {
        fun asn(json: String) = HttpEgressCountryLookup.parseEgress("{\"country\":\"GB\",\"asn\":$json}")!!.asn
        assertEquals(64500L, asn("{\"number\":64500,\"organization\":\"Example\"}"))
        assertEquals(64500L, asn("\"AS64500\""))
        assertNull(asn("null"))
        assertNull(asn("\"Example\""))
        assertNull(asn("{\"organization\":\"Example\"}"))
    }

    @Test
    fun verify_isAMismatch_whenEitherAddressIsInTheWrongCountry() = runTest {
        fun exit(first: String, other: String) = VpnExit(ip = "203.0.113.5", countryCode = first, otherIp = "2001:db8::1", otherCountryCode = other)
        suspend fun verify(first: String, other: String) = EgressCountryVerifier(object : EgressCountryLookup {
            override suspend fun fetchEgressCountryCode(): String = first
            override suspend fun fetchEgress() = EgressInfo(first, exit(first, other))
        }).verify("UK")
        assertEquals(EgressCountryResult.Matched("UK", exit("GB", "GB")), verify("GB", "GB"))
        assertEquals(EgressCountryResult.Mismatch("UK", "US", exit("GB", "US")), verify("GB", "US"))
        assertEquals(EgressCountryResult.Mismatch("UK", "US", exit("US", "GB")), verify("US", "GB"))
    }

    @Test
    fun worseOf_onlySaysGreen_whenBothAddressesAreKnownToBe() {
        val green = IpReputation(IpSignalLevel.GREEN, IpSignalLevel.GREEN)
        assertEquals(green, green.worseOf(IpReputation(streaming = IpSignalLevel.GREEN)))
        assertEquals(IpReputation(IpSignalLevel.GREEN, null), green.worseOf(IpReputation()))
        assertEquals(IpSignalLevel.RED, green.worseOf(IpReputation(streaming = IpSignalLevel.RED)).streaming)
    }

    @Test
    fun vpnExitLines_showBothAddresses_ipv4First() {
        assertEquals(
            listOf("lon-1 203.0.113.5 2001:db8::1"),
            VpnExit(ip = "2001:db8::1", otherIp = "203.0.113.5").lines("lon-1")
        )
    }

    @Test
    fun vpnExitLines_nameAndAddress_thenPlaceAndProvider_leavingOutWhatIsntKnown() {
        assertEquals(
            listOf("london-wg-001 203.0.113.5", "London EC1A Example Hosting"),
            VpnExit("203.0.113.5", "London", "EC1A", "Example Hosting").lines("london-wg-001")
        )
        assertEquals(listOf("203.0.113.5", "Example Hosting"), VpnExit(ip = "203.0.113.5", provider = "Example Hosting").lines())
        assertEquals(listOf("Home Wi-Fi"), VpnExit().lines("Home Wi-Fi"))
        assertEquals(emptyList<String>(), VpnExit().lines())
        // Only what the user chose: the place and the provider, say.
        val placeAndProvider = setOf(tv.tellyport.data.StatusField.CITY, tv.tellyport.data.StatusField.POSTCODE, tv.tellyport.data.StatusField.PROVIDER)
        assertEquals(
            listOf("London EC1A Example Hosting"),
            VpnExit("203.0.113.5", "London", "EC1A", "Example Hosting").lines("london-wg-001", placeAndProvider)
        )
    }

    @Test
    fun providerNames_dropTheirCompanyType() {
        assertEquals("tzulo", tv.tellyport.data.shortProviderName("tzulo, inc."))
        assertEquals("Example Telecom", tv.tellyport.data.shortProviderName("Example Telecom Limited"))
        assertEquals("Example Net", tv.tellyport.data.shortProviderName("Example Net Pty Ltd"))
        assertEquals("Example Hosting", tv.tellyport.data.shortProviderName("Example Hosting LLC"))
        assertEquals("Example Carrier", tv.tellyport.data.shortProviderName("Example Carrier Co., Ltd."))
        assertEquals("Example Europe", tv.tellyport.data.shortProviderName("Example Europe SRL"))
        // A name that is only a company type, or ends in a word that merely looks like one, stays.
        assertEquals("Limited", tv.tellyport.data.shortProviderName("Limited"))
        assertEquals("Texas Broadband", tv.tellyport.data.shortProviderName("Texas Broadband"))
    }

    @Test
    fun coordinator_blocksLaunchAndClearsSessionOnCountryMismatch() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 501L,
                inferredBackend = InferredVpnBackend.TAILSCALE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var persistedSession: ActiveVpnSession? = null

        val londonProfile = RegionalProfile(
            id = "uk",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.TAILSCALE,
            mappedPackages = listOf("bbc.iplayer.android"),
            autoLaunchApp = true
        )

        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sid,
                    activeProfileId = profile.id,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = {},
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it },
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode(): String = "US"
                override suspend fun fetchEgress() =
                    EgressInfo("US", VpnExit(city = "Brooklyn", latitude = 40.65, longitude = -73.95))
            })
        )

        val result = coordinator.activate(londonProfile)
        assertTrue(result is ActivationProgress.Warning)
        assertTrue((result as ActivationProgress.Warning).message.contains("US"))
        assertTrue(result.message.contains("UK"))
        // Where this profile's own VPN came out, with its country, for "Use where it comes out".
        assertEquals(VpnExit(city = "Brooklyn", countryCode = "US", latitude = 40.65, longitude = -73.95), result.exit)
        assertTrue(dispatcher.startedActivities.isEmpty())
        assertNull(persistedSession)
    }

    @Test
    fun coordinator_keepsWhereTheVpnComesOutFromAMatchingCountryCheck() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 501L,
                inferredBackend = InferredVpnBackend.TAILSCALE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var persistedSession: ActiveVpnSession? = null

        val londonProfile = RegionalProfile(
            id = "uk",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.TAILSCALE,
            mappedPackages = listOf("bbc.iplayer.android"),
            autoLaunchApp = true
        )

        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sid,
                    activeProfileId = profile.id,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = {},
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it },
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode(): String = "GB"
                override suspend fun fetchEgress() = EgressInfo("GB", VpnExit("203.0.113.5", "London", "EC1A", "Example Hosting"))
            })
        )

        val result = coordinator.activate(londonProfile)
        assertTrue(result is ActivationProgress.Active)
        assertEquals(true, persistedSession?.countryChecked)
        assertEquals(VpnExit("203.0.113.5", "London", "EC1A", "Example Hosting", countryCode = "GB"), persistedSession?.exit)
    }

    @Test
    fun coordinator_launchesNormallyWhenLookupUnavailableOrOptedOut() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 502L,
                inferredBackend = InferredVpnBackend.TAILSCALE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var enabled = true

        val londonProfile = RegionalProfile(
            id = "uk",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.TAILSCALE,
            mappedPackages = listOf("bbc.iplayer.android"),
            autoLaunchApp = true
        )

        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sid,
                    activeProfileId = profile.id,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = {},
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { enabled },
            blockOnFailedCountryCheckProvider = { false },
            egressCountryVerifier = EgressCountryVerifier(object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode(): String? = if (enabled) null else "US"
            })
        )

        // Lookup unavailable -> fail open and launch app.
        assertTrue(coordinator.activate(londonProfile) is ActivationProgress.Active)
        assertEquals(1, dispatcher.startedActivities.size)

        // Opted out -> skips verification even if lookup would return mismatch.
        enabled = false
        assertTrue(coordinator.activate(londonProfile) is ActivationProgress.Active)
        assertEquals(2, dispatcher.startedActivities.size)
    }

    @Test
    fun coordinator_keepsAppClosedWhenLookupUnavailableAndSetToBlock() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 507L,
                inferredBackend = InferredVpnBackend.TAILSCALE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var persistedSession: ActiveVpnSession? = null
        var country: String? = null
        val londonProfile = RegionalProfile(
            id = "uk",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.TAILSCALE,
            mappedPackages = listOf("bbc.iplayer.android"),
            autoLaunchApp = true
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sid,
                    activeProfileId = profile.id,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = {},
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it },
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { true },
            blockOnFailedCountryCheckProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode(): String? = country
            })
        )

        val result = coordinator.activate(londonProfile)
        assertEquals(
            "Couldn't check the VPN's country, so the app wasn't opened.",
            (result as ActivationProgress.Warning).message
        )
        assertTrue(dispatcher.startedActivities.isEmpty())
        assertNull(persistedSession)
        assertFalse(coordinator.isProfileCurrentlySatisfied(londonProfile))

        // Opening the app again checks again, and launches once the check answers.
        country = "GB"
        assertTrue(coordinator.activate(londonProfile) is ActivationProgress.Active)
        assertEquals(1, dispatcher.startedActivities.size)
    }

    @Test
    fun coordinator_rechecksUncheckedSessionOnceSetToBlock() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 508L,
                inferredBackend = InferredVpnBackend.TAILSCALE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var persistedSession: ActiveVpnSession? = null
        var country: String? = null
        var block = false
        val londonProfile = RegionalProfile(
            id = "uk",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.TAILSCALE,
            mappedPackages = listOf("bbc.iplayer.android"),
            autoLaunchApp = true
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sid,
                    activeProfileId = profile.id,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = {},
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it },
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { true },
            blockOnFailedCountryCheckProvider = { block },
            egressCountryVerifier = EgressCountryVerifier(object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode(): String? = country
            })
        )

        // Opened without an answer from the lookup, then set to keep apps closed.
        assertTrue(coordinator.activate(londonProfile) is ActivationProgress.Active)
        assertTrue(coordinator.isProfileCurrentlySatisfied(londonProfile))
        block = true
        assertFalse(coordinator.isProfileCurrentlySatisfied(londonProfile))

        // Once the country is confirmed, later apps open without another check.
        country = "GB"
        assertTrue(coordinator.activate(londonProfile) is ActivationProgress.Active)
        assertTrue(coordinator.isProfileCurrentlySatisfied(londonProfile))
    }

    @Test
    fun verify_propagatesCancellationExceptionInsteadOfReturningUnavailable() = runTest {
        val gate = CompletableDeferred<String?>()
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 503L,
                inferredBackend = InferredVpnBackend.TAILSCALE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val londonProfile = RegionalProfile(
            id = "uk",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.TAILSCALE,
            mappedPackages = listOf("bbc.iplayer.android"),
            autoLaunchApp = true
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sid,
                    activeProfileId = profile.id,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = {},
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode(): String? = gate.await()
            })
        )

        var caughtCancellation = false
        val job = launch {
            try {
                coordinator.activate(londonProfile)
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
        }
        runCurrent()
        job.cancel()
        job.join()

        assertTrue(caughtCancellation)
        assertTrue(dispatcher.startedActivities.isEmpty())
        assertFalse(coordinator.isProfileCurrentlySatisfied(londonProfile))
    }

    @Test
    fun coordinator_rejectedTailscaleProfileIsNotSatisfiedOnNextCheck() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 504L,
                inferredBackend = InferredVpnBackend.TAILSCALE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val londonProfile = RegionalProfile(
            id = "uk",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.TAILSCALE,
            mappedPackages = listOf("bbc.iplayer.android"),
            autoLaunchApp = true
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sid,
                    activeProfileId = profile.id,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = {},
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode(): String = "US"
            })
        )

        assertTrue(coordinator.activate(londonProfile) is ActivationProgress.Warning)
        assertFalse(coordinator.isProfileCurrentlySatisfied(londonProfile))
    }

    @Test
    fun coordinator_socksWrapperMismatchStillDisconnectsSocksOnDeactivateAll() = runTest {
        val broadcasts = mutableListOf<Intent>()
        val dispatcher = object : IntentDispatcher {
            override fun sendBroadcast(intent: Intent) {
                broadcasts.add(intent)
            }
            override fun startActivity(intent: Intent): Boolean = true
            override fun resolveLaunchIntent(packageName: String): Intent =
                Intent(Intent.ACTION_MAIN).apply { `package` = packageName }
        }
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var persistedSession: ActiveVpnSession? = null
        val socksProfile = RegionalProfile(
            id = "uk-socks",
            name = "London SOCKS",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.SOCKS_WRAPPER,
            tunnelName = "london-socks",
            mappedPackages = listOf("bbc.iplayer.android"),
            autoLaunchApp = true
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sid,
                    activeProfileId = profile.id,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = {},
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it },
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode(): String = "US"
            })
        )

        val activation = async { coordinator.activate(socksProfile) }
        runCurrent()
        vpnState.value = VpnConnectionState(
            isConnected = true,
            networkHandle = 505L,
            inferredBackend = InferredVpnBackend.UNKNOWN_EXTERNAL
        )
        assertTrue(activation.await() is ActivationProgress.Warning)
        assertNull(persistedSession)

        broadcasts.clear()
        coordinator.deactivateAll()
        assertTrue(broadcasts.any { it.action == VpnController.ACTION_SOCKS_WRAPPER_DISCONNECT })
    }

    @Test
    fun coordinator_blocksLaunchIfVpnDropsDuringEgressLookup() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 506L,
                inferredBackend = InferredVpnBackend.TAILSCALE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var persistedSession: ActiveVpnSession? = null
        val londonProfile = RegionalProfile(
            id = "uk",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.TAILSCALE,
            mappedPackages = listOf("bbc.iplayer.android"),
            autoLaunchApp = true
        )
        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sid,
                    activeProfileId = profile.id,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = {},
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it },
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode(): String {
                    // Simulate VPN dropping while the HTTP lookup is in flight.
                    vpnState.value = VpnConnectionState(isConnected = false)
                    return "GB"
                }
            })
        )

        val result = coordinator.activate(londonProfile)
        assertTrue(result is ActivationProgress.Warning)
        assertTrue(dispatcher.startedActivities.isEmpty())
        assertNull(persistedSession)
    }
}
