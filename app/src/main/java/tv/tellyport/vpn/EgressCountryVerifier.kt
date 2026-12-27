package tv.tellyport.vpn

import com.mikelward.androidlog.safe
import tv.tellyport.log.TellyportLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import tv.tellyport.data.VpnExit
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.coroutines.coroutineContext

/**
 * Outcome of verifying the active VPN tunnel's egress country against a profile's expected region.
 */
sealed class EgressCountryResult {
    /** [exit] is where the lookup saw the VPN come out, if it said. */
    data class Matched(val actualCountry: String, val exit: VpnExit? = null) : EgressCountryResult()
    data class Mismatch(val expectedCountry: String, val actualCountry: String, val exit: VpnExit? = null) : EgressCountryResult()
    data object Skipped : EgressCountryResult()
    data class Unavailable(val reason: String) : EgressCountryResult()
}

/** Where the VPN comes out: its ISO-3166-1 alpha-2 country and, if known, its IP and the rest. */
data class EgressInfo(
    val countryCode: String,
    val exit: VpnExit? = null,
    /** The number of the network the address is on, to tell a home provider's from a host's. */
    val asn: Long? = null
)

/**
 * Abstraction for looking up the current egress ISO-3166-1 alpha-2 country code.
 */
interface EgressCountryLookup {
    suspend fun fetchEgressCountryCode(): String?

    /** The country and the rest in one lookup; lookups that only know the country leave the rest out. */
    suspend fun fetchEgress(): EgressInfo? = fetchEgressCountryCode()?.let { EgressInfo(it) }
}

/**
 * Lightweight HTTPS lookup returning the egress ISO-2 country code and what else it knows about
 * the address it saw: the IP, approximate city and postcode, and network provider. Queries
 * `api.country.is` first and falls back to `ifconfig.co/json` and `1.1.1.1/cdn-cgi/trace` when an
 * endpoint is blocked (e.g. by DNS filters) or rate-limited. Sends no profile data, keys, or
 * device identifiers; then asks the same trace page over the other of IPv4 and IPv6, since apps
 * can use either and only IPv4 has a reputation list. Fails cleanly on timeout or network errors. None of the answer is logged,
 * and successful requests are not logged.
 */
class HttpEgressCountryLookup(
    private val endpointUrl: String = DEFAULT_ENDPOINT_URL,
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val endpointUrls: List<String> = listOf(endpointUrl) +
        if (endpointUrl == DEFAULT_ENDPOINT_URL) DEFAULT_FALLBACK_ENDPOINT_URLS else emptyList(),
    private val reputationLookup: IpReputationLookup? = null,
    private val ipv4Url: String? = CLOUDFLARE_TRACE_ENDPOINT_URL.takeIf { endpointUrls.first() == DEFAULT_ENDPOINT_URL },
    private val ipv6Url: String? = CLOUDFLARE_TRACE_IPV6_ENDPOINT_URL.takeIf { endpointUrls.first() == DEFAULT_ENDPOINT_URL },
    /** Whether the connection has IPv6 at all: without it, asking would only wait for a timeout. */
    private val hasIpv6: () -> Boolean = { false }
) : EgressCountryLookup {

    override suspend fun fetchEgressCountryCode(): String? = fetchEgress()?.countryCode

    override suspend fun fetchEgress(): EgressInfo? = withContext(ioDispatcher) {
        for (url in endpointUrls) {
            coroutineContext.ensureActive()
            fetchEndpoint(url)?.let { info ->
                return@withContext enrichReputation(withOtherAddress(info))
            }
        }
        null
    }

    /** [info] with the address of the other kind, if the connection comes out with one. */
    private fun withOtherAddress(info: EgressInfo): EgressInfo {
        val exit = info.exit ?: return info
        val ip = exit.ip ?: return info
        val gotIpv6 = ':' in ip
        val url = (if (gotIpv6) ipv4Url else ipv6Url?.takeIf { hasIpv6() }) ?: return info
        val other = fetchEndpoint(url) ?: return info
        val otherIp = other.exit?.ip?.takeIf { (':' in it) != gotIpv6 } ?: return info
        return info.copy(exit = exit.copy(otherIp = otherIp, otherCountryCode = other.countryCode))
    }

    private suspend fun enrichReputation(info: EgressInfo): EgressInfo {
        val lookup = reputationLookup ?: return info
        val ip = info.exit?.ip ?: return info
        val first: IpReputation
        val second: IpReputation?
        val classified = try {
            // The page asked for the other address doesn't name its network. It's the same connection,
            // so the same provider's; the lists still check the address itself.
            first = lookup.classify(ip, info.asn)
            second = info.exit.otherIp?.let { lookup.classify(it, info.asn) }
            second?.let { first.worseOf(it) } ?: first
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "egress: Local IP reputation lookup failed")
            return info
        }
        if (classified.reputation == null && classified.streaming == null && first.details == null && second?.details == null) {
            return info
        }
        return info.copy(
            exit = info.exit.copy(
                reputation = classified.reputation,
                streaming = classified.streaming,
                details = first.details,
                otherDetails = second?.details
            )
        )
    }

    private fun fetchEndpoint(urlString: String): EgressInfo? {
        val label = safeEndpointLabel(urlString)
        var connection: HttpURLConnection? = null
        return try {
            val url = URL(urlString)
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Connection", "close")
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                TellyportLog.warning("egress: Egress country lookup returned HTTP %s (%s)", safe(code), safe(label))
                return null
            }
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val parsed = parseEgress(body)
            if (parsed == null) {
                TellyportLog.warning("egress: Egress country lookup returned an unreadable response (%s)", safe(label))
            }
            parsed
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "egress: Egress country lookup failed (%s)", safe(label))
            null
        } finally {
            connection?.disconnect()
        }
    }

    companion object {
        private const val TAG = "HttpEgressCountryLookup"
        const val DEFAULT_ENDPOINT_URL = "https://api.country.is/?fields=city,postal,asn,location"
        const val IFCONFIG_CO_ENDPOINT_URL = "https://ifconfig.co/json"
        const val CLOUDFLARE_TRACE_ENDPOINT_URL = "https://1.1.1.1/cdn-cgi/trace"
        const val CLOUDFLARE_TRACE_IPV6_ENDPOINT_URL = "https://[2606:4700:4700::1111]/cdn-cgi/trace"
        val DEFAULT_FALLBACK_ENDPOINT_URLS: List<String> = listOf(
            IFCONFIG_CO_ENDPOINT_URL,
            CLOUDFLARE_TRACE_ENDPOINT_URL
        )
        const val DEFAULT_TIMEOUT_MS = 3_000

        private val json = Json { ignoreUnknownKeys = true }

        private fun safeEndpointLabel(endpointUrl: String): String = when (endpointUrl) {
            DEFAULT_ENDPOINT_URL -> "api.country.is"
            IFCONFIG_CO_ENDPOINT_URL -> "ifconfig.co"
            CLOUDFLARE_TRACE_ENDPOINT_URL -> "1.1.1.1"
            CLOUDFLARE_TRACE_IPV6_ENDPOINT_URL -> "1.1.1.1 over IPv6"
            else -> "custom"
        }

        /**
         * Extracts a 2-letter country code from a JSON payload (`api.country.is` or `ifconfig.co`),
         * a Cloudflare `cdn-cgi/trace` payload, or a plain 2-letter response body.
         */
        internal fun parseCountryCode(rawBody: String): String? = parseEgress(rawBody)?.countryCode

        /**
         * Parses `api.country.is` JSON, `ifconfig.co/json`, Cloudflare `cdn-cgi/trace` key=value
         * lines, or a plain ISO-2 country code.
         */
        internal fun parseEgress(rawBody: String): EgressInfo? {
            val trimmed = rawBody.trim()
            if (trimmed.isEmpty()) return null
            if (trimmed.startsWith("{")) {
                val obj = try {
                    json.parseToJsonElement(trimmed) as? JsonObject
                } catch (ex: Exception) {
                    TellyportLog.failure(ex, "egress: Unable to parse egress country JSON response")
                    return null
                } ?: return null
                val country = (obj["country"] as? JsonPrimitive)?.contentOrNull
                    ?.let(EgressCountryVerifier::normalizeIsoCountryCode)
                    ?: (obj["country_iso"] as? JsonPrimitive)?.contentOrNull
                        ?.let(EgressCountryVerifier::normalizeIsoCountryCode)
                    ?: return null
                val ip = text(obj["ip"])?.takeIf { IP_LITERAL.matches(it) }
                val location = coordinates(obj["location"]) ?: coordinatePair(obj["latitude"], obj["longitude"])
                // The metro area, not the suburb, which IP geolocation often gets wrong ("London W8",
                // not "Kensington W8"); the lookup's own name only where no big city is near.
                val metro = location?.let { (lat, lon) -> tv.tellyport.data.ExitPlaces.metroFor(country, lat, lon) }
                val named = text(obj["city"])
                val asn = networkNumber(obj["asn"])
                val exit = VpnExit(
                    ip = ip,
                    city = metro?.name ?: named,
                    suburb = named?.takeIf { metro != null && !it.equals(metro.name, ignoreCase = true) },
                    postcode = text(obj["postal"]) ?: text(obj["zip_code"]),
                    provider = text((obj["asn"] as? JsonObject)?.get("organization")) ?: text(obj["asn_org"]),
                    latitude = location?.first,
                    longitude = location?.second,
                    asn = asn
                )
                return EgressInfo(country, exit.takeUnless { it.isEmpty }, asn = asn)
            }
            if (trimmed.contains('=')) {
                return parseCloudflareTrace(trimmed)
            }
            return EgressCountryVerifier.normalizeIsoCountryCode(trimmed)?.let { EgressInfo(it) }
        }

        private fun parseCloudflareTrace(trimmed: String): EgressInfo? {
            val fields = trimmed.lineSequence()
                .mapNotNull { line ->
                    val sep = line.indexOf('=')
                    if (sep <= 0) null else line.substring(0, sep).trim() to line.substring(sep + 1).trim()
                }
                .toMap()
            val country = fields["loc"]
                ?.let(EgressCountryVerifier::normalizeIsoCountryCode)
                ?.takeUnless { it == "XX" }
                ?: return null
            val ip = fields["ip"]?.takeIf { IP_LITERAL.matches(it) }
            return EgressInfo(country, ip?.let { VpnExit(ip = it) })
        }

        /** A short line of plain text, for the screen: no markup's control characters, no essays. */
        private fun text(element: kotlinx.serialization.json.JsonElement?): String? =
            (element as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.filterNot { it.isISOControl() }?.trim()
                ?.takeIf { it.isNotEmpty() && it.length <= MAX_TEXT }

        private const val MAX_TEXT = 80

        /** The number in `{"number":64500,…}` (`api.country.is`) or `"AS64500"` (`ifconfig.co`). */
        private fun networkNumber(element: kotlinx.serialization.json.JsonElement?): Long? = when (element) {
            is JsonObject -> (element["number"] as? JsonPrimitive)?.contentOrNull
            is JsonPrimitive -> element.contentOrNull?.trim()?.removePrefix("AS")
            else -> null
        }?.toLongOrNull()?.takeIf { it > 0 }

        private fun number(element: kotlinx.serialization.json.JsonElement?): Double? =
            (element as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toDoubleOrNull()?.takeIf { it.isFinite() }

        private fun coordinatePair(
            latElement: kotlinx.serialization.json.JsonElement?,
            lonElement: kotlinx.serialization.json.JsonElement?
        ): Pair<Double, Double>? {
            val lat = number(latElement)
            val lon = number(lonElement)
            if (lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
            return lat to lon
        }

        /**
         * Latitude and longitude from `{"latitude":51.5,"longitude":-0.12}` or `[51.5,-0.12]`;
         * null when missing, malformed or off the globe.
         */
        private fun coordinates(element: kotlinx.serialization.json.JsonElement?): Pair<Double, Double>? = when (element) {
            is JsonObject -> coordinatePair(element["latitude"], element["longitude"])
            is kotlinx.serialization.json.JsonArray -> coordinatePair(element.getOrNull(0), element.getOrNull(1))
            else -> null
        }

        /** An IPv4 or IPv6 address as text: shown on screen, so nothing else gets through. */
        private val IP_LITERAL = Regex("^(?:\\d{1,3}(?:\\.\\d{1,3}){3}|[0-9A-Fa-f:]*:[0-9A-Fa-f:.]*)$")
    }
}

/** Whether the network in use may reach the internet over IPv6. */
fun activeNetworkHasIpv6(context: android.content.Context): Boolean {
    val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
    val link = connectivity.activeNetwork?.let(connectivity::getLinkProperties) ?: return false
    return link.linkAddresses.any { mayReachIpv6(it.address) }
}

/**
 * Whether [address] suggests IPv6 to the internet. Tailscale's own (`fd7a:115c:a1e0::/48`) counts:
 * it's all the tunnel has, even when the exit node does have IPv6, so asking is the only way to know.
 */
internal fun mayReachIpv6(address: java.net.InetAddress): Boolean =
    address is java.net.Inet6Address && !address.isLinkLocalAddress && !address.isLoopbackAddress

/**
 * Compares the active VPN tunnel's egress country against a [tv.tellyport.data.RegionalProfile]'s
 * expected `regionCode`, normalizing Tellyport's `UK` convention to ISO `GB`.
 */
class EgressCountryVerifier(
    private val lookup: EgressCountryLookup
) {
    suspend fun verify(expectedRegionCode: String): EgressCountryResult {
        val normalizedExpected = normalizeIsoCountryCode(expectedRegionCode)
            ?: return EgressCountryResult.Skipped

        val egress = try {
            lookup.fetchEgress()
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "egress: Egress country lookup threw unexpectedly")
            return EgressCountryResult.Unavailable("lookup failed")
        }

        val normalizedActual = egress?.countryCode?.let(::normalizeIsoCountryCode)
            ?: return EgressCountryResult.Unavailable("no country code returned")

        // The exit carries its country, so a profile can take its place from this very answer.
        val exit = egress.exit?.copy(countryCode = normalizedActual)
        // Apps can use either address, so both have to be in the right country.
        val elsewhere = egress.exit?.otherCountryCode?.let(::normalizeIsoCountryCode)?.takeIf { it != normalizedExpected }
        return if (normalizedActual == normalizedExpected && elsewhere != null) {
            TellyportLog.warning("egress: IPv4 and IPv6 come out in different countries")
            EgressCountryResult.Mismatch(
                expectedCountry = displayCountryCode(normalizedExpected),
                actualCountry = displayCountryCode(elsewhere),
                exit = exit
            )
        } else if (normalizedActual == normalizedExpected) {
            EgressCountryResult.Matched(actualCountry = displayCountryCode(normalizedActual), exit = exit)
        } else {
            EgressCountryResult.Mismatch(
                expectedCountry = displayCountryCode(normalizedExpected),
                actualCountry = displayCountryCode(normalizedActual),
                exit = exit
            )
        }
    }

    /** Looks up where the current connection comes out, without comparing against a target country. */
    suspend fun lookupExit(): VpnExit? {
        val egress = try {
            lookup.fetchEgress()
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "egress: Location lookup threw unexpectedly")
            return null
        }
        val normalized = egress?.countryCode?.let(::normalizeIsoCountryCode) ?: return null
        return (egress.exit ?: VpnExit()).copy(countryCode = normalized)
    }

    companion object {
        private const val TAG = "EgressCountryVerifier"
        private val ISO_ALPHA2_REGEX = Regex("^[A-Z]{2}$")

        /**
         * Normalizes a region code to ISO-3166-1 alpha-2 (`UK` -> `GB`), returning `null`
         * for non-country labels (e.g. `VPN` or blank strings).
         */
        fun normalizeIsoCountryCode(raw: String): String? {
            val upper = raw.trim().uppercase(Locale.US)
            val mapped = if (upper == "UK") "GB" else upper
            return mapped.takeIf { ISO_ALPHA2_REGEX.matches(it) }
        }

        /**
         * Formats an ISO-2 code using Tellyport's display convention (`GB` -> `UK`).
         */
        fun displayCountryCode(isoCode: String): String {
            val upper = isoCode.trim().uppercase(Locale.US)
            return if (upper == "GB") "UK" else upper
        }
    }
}
