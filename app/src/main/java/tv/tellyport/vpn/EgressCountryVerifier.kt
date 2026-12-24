package tv.tellyport.vpn

import com.mikelward.androidlog.safe
import tv.tellyport.log.TellyportLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import tv.tellyport.data.VpnExit
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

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
data class EgressInfo(val countryCode: String, val exit: VpnExit? = null)

/**
 * Abstraction for looking up the current egress ISO-3166-1 alpha-2 country code.
 */
interface EgressCountryLookup {
    suspend fun fetchEgressCountryCode(): String?

    /** The country and the rest in one lookup; lookups that only know the country leave the rest out. */
    suspend fun fetchEgress(): EgressInfo? = fetchEgressCountryCode()?.let { EgressInfo(it) }
}

/**
 * Lightweight HTTPS lookup against `api.country.is` returning the egress ISO-2 country code and
 * what else it knows about the address it saw: the IP, approximate city and postcode, and network
 * provider. Sends no profile data, keys, or device identifiers; fails cleanly on timeout or
 * network errors. None of the answer is logged.
 */
class HttpEgressCountryLookup(
    private val endpointUrl: String = DEFAULT_ENDPOINT_URL,
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : EgressCountryLookup {

    override suspend fun fetchEgressCountryCode(): String? = fetchEgress()?.countryCode

    override suspend fun fetchEgress(): EgressInfo? = withContext(ioDispatcher) {
        var connection: HttpURLConnection? = null
        try {
            val url = URL(endpointUrl)
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                TellyportLog.warning("egress: Egress country lookup returned HTTP %s", safe(code))
                return@withContext null
            }
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            parseEgress(body)
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "egress: Egress country lookup failed")
            null
        } finally {
            connection?.disconnect()
        }
    }

    companion object {
        private const val TAG = "HttpEgressCountryLookup"
        const val DEFAULT_ENDPOINT_URL = "https://api.country.is/?fields=city,postal,asn,location"
        const val DEFAULT_TIMEOUT_MS = 3_000

        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Extracts a 2-letter country code from a JSON payload such as `{"ip":"...","country":"GB"}`
         * or a plain 2-letter response body.
         */
        internal fun parseCountryCode(rawBody: String): String? = parseEgress(rawBody)?.countryCode

        /**
         * The country and the rest from
         * `{"ip":"...","country":"GB","city":"London","postal":"EC1A","asn":{"organization":"..."},
         * "location":{"latitude":51.5,"longitude":-0.12}}`, or a country alone from a plain body.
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
                    ?.let(EgressCountryVerifier::normalizeIsoCountryCode) ?: return null
                val ip = text(obj["ip"])?.takeIf { IP_LITERAL.matches(it) }
                val location = coordinates(obj["location"])
                // The metro area, not the suburb, which IP geolocation often gets wrong ("London W8",
                // not "Kensington W8"); the lookup's own name only where no big city is near.
                val metro = location?.let { (lat, lon) -> tv.tellyport.data.ExitPlaces.metroFor(country, lat, lon) }
                val named = text(obj["city"])
                val exit = VpnExit(
                    ip = ip,
                    city = metro?.name ?: named,
                    suburb = named?.takeIf { metro != null && !it.equals(metro.name, ignoreCase = true) },
                    postcode = text(obj["postal"]),
                    provider = text((obj["asn"] as? JsonObject)?.get("organization")),
                    latitude = location?.first,
                    longitude = location?.second
                )
                return EgressInfo(country, exit.takeUnless { it.isEmpty })
            }
            return EgressCountryVerifier.normalizeIsoCountryCode(trimmed)?.let { EgressInfo(it) }
        }

        /** A short line of plain text, for the screen: no markup's control characters, no essays. */
        private fun text(element: kotlinx.serialization.json.JsonElement?): String? =
            (element as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.filterNot { it.isISOControl() }?.trim()
                ?.takeIf { it.isNotEmpty() && it.length <= MAX_TEXT }

        private const val MAX_TEXT = 80

        /**
         * Latitude and longitude from `{"latitude":51.5,"longitude":-0.12}` or `[51.5,-0.12]`;
         * null when missing, malformed or off the globe.
         */
        private fun coordinates(element: kotlinx.serialization.json.JsonElement?): Pair<Double, Double>? {
            fun number(e: kotlinx.serialization.json.JsonElement?): Double? =
                (e as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toDoubleOrNull()?.takeIf { it.isFinite() }
            val (lat, lon) = when (element) {
                is JsonObject -> number(element["latitude"]) to number(element["longitude"])
                is kotlinx.serialization.json.JsonArray -> number(element.getOrNull(0)) to number(element.getOrNull(1))
                else -> return null
            }
            if (lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
            return lat to lon
        }

        /** An IPv4 or IPv6 address as text: shown on screen, so nothing else gets through. */
        private val IP_LITERAL = Regex("^(?:\\d{1,3}(?:\\.\\d{1,3}){3}|[0-9A-Fa-f:]*:[0-9A-Fa-f:.]*)$")
    }
}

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
        return if (normalizedActual == normalizedExpected) {
            EgressCountryResult.Matched(actualCountry = displayCountryCode(normalizedActual), exit = exit)
        } else {
            EgressCountryResult.Mismatch(
                expectedCountry = displayCountryCode(normalizedExpected),
                actualCountry = displayCountryCode(normalizedActual),
                exit = exit
            )
        }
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
