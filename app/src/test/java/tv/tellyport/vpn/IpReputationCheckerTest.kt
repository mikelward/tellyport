package tv.tellyport.vpn

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tv.tellyport.data.IpSignalLevel
import tv.tellyport.data.IpSkipPolicy
import tv.tellyport.data.StatusField
import tv.tellyport.data.VpnExit
import java.io.File

class IpReputationCheckerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun ipv4SetParsesCommentsAndScoresAndMatchesExactIps() {
        val set = Ipv4Set.parse(
            """
            # header comment
            203.0.113.10
            198.51.100.5	3
            192.0.2.1 # trailing comment
            not-an-ip
            256.0.0.1
            """.trimIndent()
        )
        assertTrue(set.contains(parseIpv4("203.0.113.10")!!))
        assertTrue(set.contains(parseIpv4("198.51.100.5")!!))
        assertTrue(set.contains(parseIpv4("192.0.2.1")!!))
        assertFalse(set.contains(parseIpv4("203.0.113.11")!!))
    }

    @Test
    fun ipv4CidrTableMergesRangesAndMatchesSubnets() {
        val table = Ipv4CidrTable.parse(
            """
            # VPN subnets
            203.0.113.0/25
            203.0.113.128/25
            198.51.100.42/32
            bad/cidr
            """.trimIndent()
        )
        assertTrue(table.contains(parseIpv4("203.0.113.0")!!))
        assertTrue(table.contains(parseIpv4("203.0.113.200")!!))
        assertTrue(table.contains(parseIpv4("198.51.100.42")!!))
        assertFalse(table.contains(parseIpv4("198.51.100.43")!!))
        assertFalse(table.contains(parseIpv4("192.0.2.1")!!))
    }

    @Test
    fun ipv6CidrTableMatchesPrefixes() {
        val table = Ipv6CidrTable.parse(
            """
            2001:db8:abcd::/48
            2001:db8:1234:5678::1/128
            """.trimIndent()
        )
        val inside = parseIpv6("2001:db8:abcd:9999::42")!!
        val exact = parseIpv6("2001:db8:1234:5678::1")!!
        val outside = parseIpv6("2001:db8:ffff::1")!!
        assertTrue(table.contains(inside.first, inside.second))
        assertTrue(table.contains(exact.first, exact.second))
        assertFalse(table.contains(outside.first, outside.second))
        assertNull(parseIpv6("example.com"))
    }

    @Test
    fun cachedLookupClassifiesIpv4AndIpv6AndUsesDiskCache() = runTest {
        var now = 1_000_000L
        val fetchCount = java.util.concurrent.atomic.AtomicInteger(0)
        val fixtures = mapOf(
            CachedIpReputationLookup.IPSUM_LEVEL2_URL to "203.0.113.20\n203.0.113.30\n",
            CachedIpReputationLookup.IPSUM_LEVEL3_URL to "203.0.113.30\n",
            CachedIpReputationLookup.X4BNET_VPN_V4_URL to "203.0.113.0/24\n",
            CachedIpReputationLookup.X4BNET_DATACENTER_V4_URL to "198.51.100.0/24\n203.0.113.0/24\n",
            CachedIpReputationLookup.X4BNET_VPN_V6_URL to "2001:db8:1::/48\n",
            CachedIpReputationLookup.X4BNET_DATACENTER_V6_URL to "2001:db8:2::/48\n"
        )
        val dir = File(tempFolder.root, "rep-cache")
        val lookup = CachedIpReputationLookup(
            cacheDir = dir,
            nowMs = { now },
            isHomeNetwork = { it == HOME_ASN },
            fetcher = { url ->
                fetchCount.incrementAndGet()
                fixtures[url]
            }
        )

        // Flagged on 3+ blacklists and in VPN range -> RED / RED
        val redVpn = lookup.classify("203.0.113.30")
        assertEquals(IpReputation(IpSignalLevel.RED, IpSignalLevel.RED), redVpn.copy(details = null))
        assertEquals(3, redVpn.details?.ipsumLevel)
        assertEquals("vpn", redVpn.details?.localListMatch)
        // Flagged on 2 blacklists and in VPN range -> YELLOW / RED
        assertEquals(IpReputation(IpSignalLevel.YELLOW, IpSignalLevel.RED), lookup.classify("203.0.113.20").copy(details = null))
        // Clean IP in datacenter range -> GREEN / YELLOW
        assertEquals(IpReputation(IpSignalLevel.GREEN, IpSignalLevel.YELLOW), lookup.classify("198.51.100.7").copy(details = null))
        // Clean residential IP -> GREEN / GREEN
        val homeRes = lookup.classify("192.0.2.5", HOME_ASN)
        assertEquals(IpReputation(IpSignalLevel.GREEN, IpSignalLevel.GREEN), homeRes.copy(details = null))
        assertEquals(true, homeRes.details?.isHomeNetwork)
        // On neither list, but not a home network -> YELLOW, never GREEN
        assertEquals(IpReputation(IpSignalLevel.GREEN, IpSignalLevel.YELLOW), lookup.classify("192.0.2.5", HOST_ASN).copy(details = null))
        // On neither list, network unknown -> says nothing about streaming
        assertEquals(IpReputation(IpSignalLevel.GREEN, null), lookup.classify("192.0.2.5").copy(details = null))
        // The lists win over a home network
        assertEquals(IpSignalLevel.RED, lookup.classify("203.0.113.30", HOME_ASN).streaming)
        assertEquals(IpSignalLevel.YELLOW, lookup.classify("198.51.100.7", HOME_ASN).streaming)
        // IPv6 VPN -> null reputation (IPv4-only ipsum) + RED streaming
        assertEquals(IpReputation(null, IpSignalLevel.RED), lookup.classify("2001:db8:1::9").copy(details = null))
        // IPv6 datacenter -> null reputation + YELLOW streaming
        assertEquals(IpReputation(null, IpSignalLevel.YELLOW), lookup.classify("2001:db8:2::9").copy(details = null))
        // IPv6 residential -> null reputation + GREEN streaming
        assertEquals(IpReputation(null, IpSignalLevel.GREEN), lookup.classify("2001:db8:9::9", HOME_ASN).copy(details = null))
        // IPv6 on another unlisted network -> null reputation + YELLOW streaming
        assertEquals(IpReputation(null, IpSignalLevel.YELLOW), lookup.classify("2001:db8:9::9", HOST_ASN).copy(details = null))

        // All 6 lists fetched exactly once thanks to in-memory cache
        assertEquals(6, fetchCount.get())

        // Fresh instance reads from disk cache without re-fetching when within 24h TTL
        val secondFetches = java.util.concurrent.atomic.AtomicInteger(0)
        val fromDisk = CachedIpReputationLookup(
            cacheDir = dir,
            nowMs = { now + 60_000L },
            fetcher = {
                secondFetches.incrementAndGet()
                null
            }
        )
        assertEquals(IpReputation(IpSignalLevel.RED, IpSignalLevel.RED), fromDisk.classify("203.0.113.30").copy(details = null))
        assertEquals(0, secondFetches.get())
    }

    @Test
    fun bundledHomeNetworks_haveHomeProvidersAndNotHosts() {
        // BT, EE, Three UK, Telstra, A1 Austria, Deutsche Telekom, Comcast
        for (asn in listOf(2856L, 12576L, 60339L, 1221L, 8447L, 3320L, 7922L)) assertEquals("AS$asn", true, HomeNetworks.contains(asn))
        // Mullvad's hosts in Sydney whose addresses the lists partly miss: Owl (xTom), Eisenia
        for (asn in listOf(43357L, 197854L)) assertEquals("AS$asn", false, HomeNetworks.contains(asn))
        // Proton, Proton, xTom, xTom Hong Kong, Cogent, G-Core, M247, PacketHub, Datacamp, DigitalOcean
        for (asn in listOf(62371L, 199218L, 3214L, 9312L, 174L, 199524L, 9009L, 136787L, 212238L, 14061L)) assertEquals("AS$asn", false, HomeNetworks.contains(asn))
    }

    @Test
    fun cachedLookupFailsOpenWhenOfflineAndUncached() = runTest {
        val dir = File(tempFolder.root, "empty-cache")
        val lookup = CachedIpReputationLookup(
            cacheDir = dir,
            fetcher = { null }
        )
        // Must return null (unknown), never falsely GREEN when lists aren't available.
        assertEquals(IpReputation(null, null), lookup.classify("192.0.2.5"))
    }

    @Test
    fun skipPolicyMatchesConfiguredThresholds() {
        assertFalse(IpSkipPolicy.OFF.shouldSkip(IpSignalLevel.RED))
        assertFalse(IpSkipPolicy.OFF.shouldSkip(IpSignalLevel.YELLOW))
        assertFalse(IpSkipPolicy.RED.shouldSkip(IpSignalLevel.GREEN))
        assertFalse(IpSkipPolicy.RED.shouldSkip(IpSignalLevel.YELLOW))
        assertTrue(IpSkipPolicy.RED.shouldSkip(IpSignalLevel.RED))
        assertFalse(IpSkipPolicy.RED.shouldSkip(null))
        assertFalse(IpSkipPolicy.YELLOW_AND_RED.shouldSkip(IpSignalLevel.GREEN))
        assertTrue(IpSkipPolicy.YELLOW_AND_RED.shouldSkip(IpSignalLevel.YELLOW))
        assertTrue(IpSkipPolicy.YELLOW_AND_RED.shouldSkip(IpSignalLevel.RED))
    }

    @Test
    fun partialListFailure_preservesUnknownInsteadOfGreenOrDowngradedYellow() = runTest {
        val dir = File(tempFolder.root, "partial-cache")
        val lookup = CachedIpReputationLookup(
            cacheDir = dir,
            fetcher = { url ->
                when (url) {
                    // Only level 2 and datacenter_v4 succeed; level 3 and vpn_v4 fail.
                    CachedIpReputationLookup.IPSUM_LEVEL2_URL -> "203.0.113.20\n"
                    CachedIpReputationLookup.X4BNET_DATACENTER_V4_URL -> "198.51.100.0/24\n"
                    else -> null
                }
            }
        )
        // Missing level 3 -> must NOT downgrade to YELLOW or report GREEN.
        assertEquals(IpReputation(null, null), lookup.classify("203.0.113.20"))
        // Missing vpn_v4 -> must NOT report YELLOW or GREEN.
        assertEquals(IpReputation(null, null), lookup.classify("198.51.100.7"))
        // 2856 is a home network and 62371 isn't, but either address could be on the missing list.
        assertEquals(IpReputation(null, null), lookup.classify("192.0.2.5", 2856L))
        assertEquals(IpReputation(null, null), lookup.classify("192.0.2.5", 62371L))
    }

    @Test
    fun failedDownload_retriesAfterCooldownInsteadOfWaiting24Hours() = runTest {
        var now = 1_000_000L
        var vpnAvailable = false
        val fixtures = mapOf(
            CachedIpReputationLookup.IPSUM_LEVEL2_URL to "203.0.113.20\n",
            CachedIpReputationLookup.IPSUM_LEVEL3_URL to "203.0.113.30\n",
            CachedIpReputationLookup.X4BNET_DATACENTER_V4_URL to "198.51.100.0/24\n",
            CachedIpReputationLookup.X4BNET_VPN_V6_URL to "2001:db8:1::/48\n",
            CachedIpReputationLookup.X4BNET_DATACENTER_V6_URL to "2001:db8:2::/48\n"
        )
        val dir = File(tempFolder.root, "retry-cache")
        val lookup = CachedIpReputationLookup(
            cacheDir = dir,
            nowMs = { now },
            fetcher = { url ->
                if (url == CachedIpReputationLookup.X4BNET_VPN_V4_URL) {
                    if (vpnAvailable) "203.0.113.0/24\n" else null
                } else {
                    fixtures[url]
                }
            }
        )

        // First attempt: vpn_v4 fails -> streaming is unknown (null).
        assertEquals(IpReputation(IpSignalLevel.RED, null), lookup.classify("203.0.113.30").copy(details = null))

        // Network recovers; after 15-minute cooldown (1 hour later), retry succeeds without waiting 24h.
        vpnAvailable = true
        now += 60L * 60 * 1000
        assertEquals(IpReputation(IpSignalLevel.RED, IpSignalLevel.RED), lookup.classify("203.0.113.30").copy(details = null))
    }

    @Test
    fun emptyOrGarbageReply_isRejectedAndKeepsGoodCachedCopy() = runTest {
        var now = 1_000_000L
        var returnGarbage = false
        val good = mapOf(
            CachedIpReputationLookup.IPSUM_LEVEL2_URL to "203.0.113.20\n",
            CachedIpReputationLookup.IPSUM_LEVEL3_URL to "203.0.113.30\n",
            CachedIpReputationLookup.X4BNET_VPN_V4_URL to "203.0.113.0/24\n",
            CachedIpReputationLookup.X4BNET_DATACENTER_V4_URL to "198.51.100.0/24\n",
            CachedIpReputationLookup.X4BNET_VPN_V6_URL to "2001:db8:1::/48\n",
            CachedIpReputationLookup.X4BNET_DATACENTER_V6_URL to "2001:db8:2::/48\n"
        )
        val dir = File(tempFolder.root, "garbage-cache")
        val lookup = CachedIpReputationLookup(
            cacheDir = dir,
            nowMs = { now },
            fetcher = { url -> if (returnGarbage) "<html>rate limited</html>" else good[url] }
        )

        assertEquals(IpReputation(IpSignalLevel.RED, IpSignalLevel.RED), lookup.classify("203.0.113.30").copy(details = null))

        // Next day: upstream returns HTML error page with 200 OK -> ignored, stale good cache preserved.
        returnGarbage = true
        now += CachedIpReputationLookup.DEFAULT_CACHE_TTL_MS + 1_000L
        assertEquals(IpReputation(IpSignalLevel.RED, IpSignalLevel.RED), lookup.classify("203.0.113.30").copy(details = null))
    }

    @Test
    fun notificationSignalLineRespectsToggleFlags() {
        val exit = VpnExit(
            ip = "203.0.113.5",
            reputation = IpSignalLevel.GREEN,
            streaming = IpSignalLevel.RED
        )
        assertEquals(
            "\u2705 Reputation   \u26D4 Streaming",
            exit.notificationSignalLine(showReputation = true, showStreaming = true)
        )
        assertEquals(
            "\u2705 Reputation",
            exit.notificationSignalLine(showReputation = true, showStreaming = false)
        )
        assertNull(exit.notificationSignalLine(showReputation = false, showStreaming = false))
    }

    @Test
    fun coldCacheConcurrentClassify_doesNotBlockOnInFlightRefresh() = runTest {
        val fetchStarted = java.util.concurrent.CountDownLatch(1)
        val releaseFetch = java.util.concurrent.CountDownLatch(1)
        val dir = File(tempFolder.root, "concurrent-cache")
        val bgScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO + kotlinx.coroutines.SupervisorJob())
        try {
            val lookup = CachedIpReputationLookup(
                cacheDir = dir,
                backgroundScope = bgScope,
                fetcher = {
                    fetchStarted.countDown()
                    releaseFetch.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    null
                }
            )
            // First call starts the background refresh and returns unknown immediately.
            assertEquals(IpReputation(null, null), lookup.classify("203.0.113.30"))
            assertTrue(fetchStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))

            // Second call while refresh holds refreshMutex must STILL return immediately (not block).
            val second = kotlinx.coroutines.withTimeout(1_000L) {
                lookup.classify("203.0.113.30")
            }
            assertEquals(IpReputation(null, null), second)
        } finally {
            releaseFetch.countDown()
            bgScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun wireGuardIpv6LeakGuard_addsDefaultV6RouteOnlyForFullTunnelV4Configs() {
        val v4OnlyFullTunnel = """
            [Interface]
            PrivateKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=
            Address = 10.0.0.2/32

            [Peer]
            PublicKey = BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=
            Endpoint = 198.51.100.1:51820
            AllowedIPs = 0.0.0.0/0
        """.trimIndent()
        val guarded = withIpv6DefaultRoute(v4OnlyFullTunnel)
        assertTrue(guarded, guarded.contains("AllowedIPs = 0.0.0.0/0, ::/0"))

        val alreadyDualStack = v4OnlyFullTunnel.replace("0.0.0.0/0", "0.0.0.0/0, ::/0")
        assertEquals(alreadyDualStack, withIpv6DefaultRoute(alreadyDualStack))

        val splitTunnel = v4OnlyFullTunnel.replace("0.0.0.0/0", "10.0.0.0/24")
        assertEquals(splitTunnel, withIpv6DefaultRoute(splitTunnel))

        // Everything in two halves, and everything but the home network's ranges.
        val everythingButPrivate = "0.0.0.0/5, 8.0.0.0/7, 11.0.0.0/8, 12.0.0.0/6, 16.0.0.0/4, 32.0.0.0/3, " +
            "64.0.0.0/2, 128.0.0.0/3, 160.0.0.0/5, 168.0.0.0/6, 172.0.0.0/12, 172.32.0.0/11, 172.64.0.0/10, " +
            "172.128.0.0/9, 173.0.0.0/8, 174.0.0.0/7, 176.0.0.0/4, 192.0.0.0/9, 192.128.0.0/11, " +
            "192.160.0.0/13, 192.169.0.0/16, 192.170.0.0/15, 192.172.0.0/14, 192.176.0.0/12, " +
            "192.192.0.0/10, 193.0.0.0/8, 194.0.0.0/7, 196.0.0.0/6, 200.0.0.0/5, 208.0.0.0/4"
        for (pieces in listOf("0.0.0.0/1, 128.0.0.0/1", everythingButPrivate)) {
            val config = v4OnlyFullTunnel.replace("0.0.0.0/0", pieces)
            assertTrue(withIpv6DefaultRoute(config).contains("AllowedIPs = $pieces, ::/0"))
        }
        val halvesOnTwoLines = v4OnlyFullTunnel.replace("AllowedIPs = 0.0.0.0/0", "AllowedIPs = 0.0.0.0/1\nAllowedIPs = 128.0.0.0/1")
        assertTrue(withIpv6DefaultRoute(halvesOnTwoLines).endsWith("AllowedIPs = 0.0.0.0/1\nAllowedIPs = 128.0.0.0/1, ::/0"))

        // The same range twice isn't everything.
        val sameHalfTwice = v4OnlyFullTunnel.replace("0.0.0.0/0", "0.0.0.0/1, 0.0.0.0/1, 10.0.0.0/8")
        assertEquals(sameHalfTwice, withIpv6DefaultRoute(sameHalfTwice))

        val multiPeerSeparateV6AndV4 = """
            [Interface]
            PrivateKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=
            Address = 10.0.0.2/32, fd00::2/128

            [Peer]
            PublicKey = BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=
            Endpoint = [2001:db8::1]:51820
            AllowedIPs = ::/0

            [Peer]
            PublicKey = CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCC=
            Endpoint = 198.51.100.1:51820
            AllowedIPs = 0.0.0.0/0
        """.trimIndent()
        assertEquals(multiPeerSeparateV6AndV4, withIpv6DefaultRoute(multiPeerSeparateV6AndV4))
    }

    @Test
    fun tailscaleIpv6LeakGuard_addsDefaultV6RouteOnlyWhenExitNodeAdvertisesV4Default() {
        val tailnetOnly = listOf("100.64.0.0" to 10, "fd7a:115c:a1e0::" to 48)
        assertEquals(tailnetOnly, TellyportTailscaleVpnService.routesWithIpv6LeakGuard(tailnetOnly))

        val v4ExitNode = listOf("100.64.0.0" to 10, "0.0.0.0" to 0)
        assertEquals(
            v4ExitNode + ("::" to 0),
            TellyportTailscaleVpnService.routesWithIpv6LeakGuard(v4ExitNode)
        )

        val dualStackExitNode = listOf("100.64.0.0" to 10, "0.0.0.0" to 0, "::" to 0)
        assertEquals(dualStackExitNode, TellyportTailscaleVpnService.routesWithIpv6LeakGuard(dualStackExitNode))
    }

    @Test
    fun vpnExitLines_includesCountryNameOnlyWhenShowCountryIsEnabled() {
        val exit = VpnExit(
            ip = "146.70.244.10",
            city = "Vienna",
            postcode = "1010",
            provider = "M247 Europe SRL",
            countryCode = "AT"
        )
        val withoutCountry = exit.lines(name = "at-vie-01", show = StatusField.DEFAULTS, showCountry = false)
        assertFalse(withoutCountry.joinToString(" ").contains("Austria"))

        val withCountry = exit.lines(name = "at-vie-01", show = StatusField.DEFAULTS, showCountry = true)
        assertTrue(withCountry.toString(), withCountry.last().contains("Austria"))
    }

    private companion object {
        const val HOME_ASN = 64500L
        const val HOST_ASN = 64501L
    }
}
