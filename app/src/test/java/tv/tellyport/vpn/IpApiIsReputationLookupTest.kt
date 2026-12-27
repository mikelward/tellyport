package tv.tellyport.vpn

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import tv.tellyport.data.IpSignalLevel
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class IpApiIsReputationLookupTest {

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private val requestCount = AtomicInteger(0)
    private val lastAuthHeader = AtomicReference<String?>(null)
    private val lastQuery = AtomicReference<String?>(null)
    private val nextStatus = AtomicInteger(200)
    private val nextBody = AtomicReference<String>("{}")

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requestCount.incrementAndGet()
            lastAuthHeader.set(exchange.requestHeaders.getFirst("Authorization"))
            lastQuery.set(exchange.requestURI.rawQuery)
            val body = nextBody.get().toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(nextStatus.get(), body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun normalizeIpApiIsKeyAcceptsValidKeysAndRejectsInvalidOnes() {
        assertEquals("ro_abc12345", normalizeIpApiIsKey("  ro_abc12345  "))
        assertEquals("1234567890abcdef", normalizeIpApiIsKey("1234567890abcdef"))
        assertNull(normalizeIpApiIsKey(null))
        assertNull(normalizeIpApiIsKey("   "))
        assertNull(normalizeIpApiIsKey("short"))
        assertNull(normalizeIpApiIsKey("has space inside"))
        assertNull(normalizeIpApiIsKey("has\nnewline123"))
        assertNull(normalizeIpApiIsKey("nonascii_é123456"))
    }

    private companion object {
        const val HOME_ASN = 2856L // BT (in HomeNetworks)
        const val HOST_ASN = 14061L // DigitalOcean (not in HomeNetworks)
    }

    @Test
    fun parseIpApiIsResponseClassifiesResidentialDatacenterVpnAndAbuser() {
        val homeOnly: (Long) -> Boolean? = { asn -> when (asn) { HOME_ASN -> true; HOST_ASN -> false; else -> null } }

        val residential = IpApiIsReputationLookup.parseIpApiIsResponse(
            """{"is_abuser":false,"is_tor":false,"is_vpn":false,"is_proxy":false,"is_datacenter":false,"is_mobile":false,"company":{"name":"Example ISP","type":"isp","abuser_score":"0.0005 (Very Low)"}}""",
            asn = HOME_ASN,
            isHomeNetwork = homeOnly
        )
        assertEquals(IpSignalLevel.GREEN, residential?.reputation)
        assertEquals(IpSignalLevel.GREEN, residential?.streaming)
        assertEquals(tv.tellyport.data.IpReputationSource.IPAPI_IS, residential?.details?.source)
        assertEquals("Example ISP", residential?.details?.companyName)
        assertEquals("isp", residential?.details?.companyType)
        assertEquals("0.0005 (Very Low)", residential?.details?.abuserScore)

        // Green takes proof: hosting provider or non-home ASN with all flags false is YELLOW, not GREEN.
        val hostingProvider = IpApiIsReputationLookup.parseIpApiIsResponse(
            """{"is_abuser":false,"is_tor":false,"is_vpn":false,"is_proxy":false,"is_datacenter":false,"company":{"type":"hosting"},"asn":{"type":"hosting"}}""",
            asn = HOME_ASN,
            isHomeNetwork = homeOnly
        )
        assertEquals(IpSignalLevel.GREEN, hostingProvider?.reputation)
        assertEquals(IpSignalLevel.YELLOW, hostingProvider?.streaming)

        val unknownAsn = IpApiIsReputationLookup.parseIpApiIsResponse(
            """{"is_abuser":false,"is_tor":false,"is_vpn":false,"is_proxy":false,"is_datacenter":false}""",
            asn = null,
            isHomeNetwork = homeOnly
        )
        assertEquals(IpSignalLevel.GREEN, unknownAsn?.reputation)
        assertNull(unknownAsn?.streaming)

        val datacenter = IpApiIsReputationLookup.parseIpApiIsResponse(
            """{"is_abuser":false,"is_tor":false,"is_vpn":false,"is_proxy":false,"is_datacenter":true}""",
            asn = HOME_ASN,
            isHomeNetwork = homeOnly
        )
        assertEquals(IpSignalLevel.GREEN, datacenter?.reputation)
        assertEquals(IpSignalLevel.YELLOW, datacenter?.streaming)
        assertEquals(true, datacenter?.details?.isDatacenter)

        val vpn = IpApiIsReputationLookup.parseIpApiIsResponse(
            """{"is_abuser":false,"is_tor":false,"is_vpn":true,"is_proxy":false,"is_datacenter":true,"vpn":{"service":"ExampleVPN"}}""",
            asn = HOME_ASN,
            isHomeNetwork = homeOnly
        )
        assertEquals(IpSignalLevel.GREEN, vpn?.reputation)
        assertEquals(IpSignalLevel.RED, vpn?.streaming)
        assertEquals("ExampleVPN", vpn?.details?.vpnService)

        val elevatedAbuse = IpApiIsReputationLookup.parseIpApiIsResponse(
            """{"is_abuser":false,"is_tor":false,"is_vpn":false,"is_proxy":false,"is_datacenter":false,"asn":{"abuser_score":"0.025 (Elevated)"}}""",
            asn = HOME_ASN,
            isHomeNetwork = homeOnly
        )
        assertEquals(IpSignalLevel.YELLOW, elevatedAbuse?.reputation)
        assertEquals(IpSignalLevel.GREEN, elevatedAbuse?.streaming)

        val abuserTor = IpApiIsReputationLookup.parseIpApiIsResponse(
            """{"is_abuser":true,"is_tor":true,"is_vpn":false,"is_proxy":false,"is_datacenter":false}""",
            asn = HOME_ASN,
            isHomeNetwork = homeOnly
        )
        assertEquals(IpSignalLevel.RED, abuserTor?.reputation)
        assertEquals(IpSignalLevel.RED, abuserTor?.streaming)

        assertNull(IpApiIsReputationLookup.parseIpApiIsResponse("""{"ip":"203.0.113.5"}"""))
        assertNull(IpApiIsReputationLookup.parseIpApiIsResponse("not json"))
    }

    @Test
    fun classifyUsesFallbackWithoutHttpWhenKeyUnset() = runTest {
        val fallbackResult = IpReputation(IpSignalLevel.GREEN, IpSignalLevel.YELLOW)
        val lookup = IpApiIsReputationLookup(
            fallback = fakeFallback(fallbackResult),
            apiKeyProvider = { null },
            baseUrl = baseUrl
        )

        val result = lookup.classify("203.0.113.5", asn = 64512L)
        assertEquals(fallbackResult, result)
        assertEquals(0, requestCount.get())
    }

    @Test
    fun classifySendsBearerHeaderAndCachesWithinTtl() = runTest {
        var now = 1_000L
        nextStatus.set(200)
        nextBody.set("""{"is_abuser":false,"is_tor":false,"is_vpn":false,"is_proxy":false,"is_datacenter":false}""")
        val lookup = IpApiIsReputationLookup(
            fallback = fakeFallback(IpReputation(IpSignalLevel.RED, IpSignalLevel.RED)),
            apiKeyProvider = { "ro_secret_key_123" },
            baseUrl = baseUrl,
            cacheTtlMs = 60_000L,
            isHomeNetwork = { it == HOME_ASN },
            nowMs = { now }
        )

        val first = lookup.classify("203.0.113.5", asn = HOME_ASN)
        assertEquals(IpSignalLevel.GREEN, first.reputation)
        assertEquals(IpSignalLevel.GREEN, first.streaming)
        assertEquals("Bearer ro_secret_key_123", lastAuthHeader.get())
        assertEquals("q=203.0.113.5", lastQuery.get())
        assertEquals(1, requestCount.get())

        // Cached within TTL
        now += 30_000L
        val cached = lookup.classify("203.0.113.5", asn = HOME_ASN)
        assertEquals(IpSignalLevel.GREEN, cached.reputation)
        assertEquals(IpSignalLevel.GREEN, cached.streaming)
        assertEquals(1, requestCount.get())

        // Re-fetched after TTL expires
        now += 31_000L
        nextBody.set("""{"is_abuser":false,"is_tor":false,"is_vpn":true,"is_proxy":false,"is_datacenter":true}""")
        val refreshed = lookup.classify("203.0.113.5", asn = HOME_ASN)
        assertEquals(IpSignalLevel.GREEN, refreshed.reputation)
        assertEquals(IpSignalLevel.RED, refreshed.streaming)
        assertEquals(2, requestCount.get())
    }

    @Test
    fun classifyBacksOffOnRateLimitAndFallsBack() = runTest {
        var now = 1_000L
        nextStatus.set(429)
        nextBody.set("""{"error":"rate limit"}""")
        val fallbackResult = IpReputation(IpSignalLevel.GREEN, IpSignalLevel.YELLOW)
        val lookup = IpApiIsReputationLookup(
            fallback = fakeFallback(fallbackResult),
            apiKeyProvider = { "ro_secret_key_123" },
            baseUrl = baseUrl,
            rateLimitBackoffMs = 60_000L,
            isHomeNetwork = { it == HOME_ASN },
            nowMs = { now }
        )

        assertEquals(fallbackResult, lookup.classify("203.0.113.5", asn = HOME_ASN))
        assertEquals(1, requestCount.get())

        // Still backed off — no HTTP request
        now += 30_000L
        assertEquals(fallbackResult, lookup.classify("203.0.113.6", asn = HOME_ASN))
        assertEquals(1, requestCount.get())

        // After backoff expires, tries again
        now += 31_000L
        nextStatus.set(200)
        nextBody.set("""{"is_abuser":false,"is_tor":false,"is_vpn":false,"is_proxy":false,"is_datacenter":false}""")
        val afterBackoff = lookup.classify("203.0.113.6", asn = HOME_ASN)
        assertEquals(IpSignalLevel.GREEN, afterBackoff.reputation)
        assertEquals(IpSignalLevel.GREEN, afterBackoff.streaming)
        assertEquals(2, requestCount.get())
    }

    @Test
    fun classifyStopsCallingOnRejectedKeyUntilKeyChanges() = runTest {
        var currentKey: String? = "ro_bad_key_12345"
        nextStatus.set(401)
        nextBody.set("""{"error":"invalid key"}""")
        val fallbackResult = IpReputation(IpSignalLevel.GREEN, IpSignalLevel.YELLOW)
        val lookup = IpApiIsReputationLookup(
            fallback = fakeFallback(fallbackResult),
            apiKeyProvider = { currentKey },
            baseUrl = baseUrl,
            isHomeNetwork = { it == HOME_ASN }
        )

        assertEquals(fallbackResult, lookup.classify("203.0.113.5", asn = HOME_ASN))
        assertEquals(1, requestCount.get())

        // Same rejected key -> skips HTTP
        assertEquals(fallbackResult, lookup.classify("203.0.113.6", asn = HOME_ASN))
        assertEquals(1, requestCount.get())

        // New key -> resumes calling
        currentKey = "ro_good_key_67890"
        nextStatus.set(200)
        nextBody.set("""{"is_abuser":false,"is_tor":false,"is_vpn":false,"is_proxy":false,"is_datacenter":false}""")
        val withNewKey = lookup.classify("203.0.113.6", asn = HOME_ASN)
        assertEquals(IpSignalLevel.GREEN, withNewKey.reputation)
        assertEquals(IpSignalLevel.GREEN, withNewKey.streaming)
        assertEquals(2, requestCount.get())
    }

    @Test
    fun classifyBacksOffOnServerErrorOrMalformedJson() = runTest {
        var now = 1_000L
        val fallbackResult = IpReputation(IpSignalLevel.YELLOW, IpSignalLevel.RED)
        val lookup = IpApiIsReputationLookup(
            fallback = fakeFallback(fallbackResult),
            apiKeyProvider = { "ro_secret_key_123" },
            baseUrl = baseUrl,
            transientErrorBackoffMs = 60_000L,
            isHomeNetwork = { it == HOME_ASN },
            nowMs = { now }
        )

        nextStatus.set(500)
        nextBody.set("error")
        assertEquals(fallbackResult, lookup.classify("203.0.113.5", asn = HOME_ASN))
        assertEquals(1, requestCount.get())

        // Within 60s transient backoff -> skips HTTP immediately
        now += 30_000L
        assertEquals(fallbackResult, lookup.classify("203.0.113.6", asn = HOME_ASN))
        assertEquals(1, requestCount.get())

        // After backoff expires, tries again and handles malformed JSON with backoff
        now += 31_000L
        nextStatus.set(200)
        nextBody.set("not-json")
        assertEquals(fallbackResult, lookup.classify("203.0.113.6", asn = HOME_ASN))
        assertEquals(2, requestCount.get())

        now += 10_000L
        assertEquals(fallbackResult, lookup.classify("203.0.113.7", asn = HOME_ASN))
        assertEquals(2, requestCount.get())
    }

    private fun fakeFallback(result: IpReputation): IpReputationLookup = object : IpReputationLookup {
        override suspend fun classify(ip: String, asn: Long?): IpReputation = result
    }
}
