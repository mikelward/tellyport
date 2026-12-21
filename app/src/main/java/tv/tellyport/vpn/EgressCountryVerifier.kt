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
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Outcome of verifying the active VPN tunnel's egress country against a profile's expected region.
 */
sealed class EgressCountryResult {
    data class Matched(val actualCountry: String) : EgressCountryResult()
    data class Mismatch(val expectedCountry: String, val actualCountry: String) : EgressCountryResult()
    data object Skipped : EgressCountryResult()
    data class Unavailable(val reason: String) : EgressCountryResult()
}

/**
 * Abstraction for looking up the current egress ISO-3166-1 alpha-2 country code.
 */
interface EgressCountryLookup {
    suspend fun fetchEgressCountryCode(): String?
}

/**
 * Lightweight HTTPS lookup against `api.country.is` returning only the egress ISO-2 country code.
 * Sends no profile data, keys, or device identifiers; fails cleanly on timeout or network errors.
 */
class HttpEgressCountryLookup(
    private val endpointUrl: String = DEFAULT_ENDPOINT_URL,
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : EgressCountryLookup {

    override suspend fun fetchEgressCountryCode(): String? = withContext(ioDispatcher) {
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
            parseCountryCode(body)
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
        const val DEFAULT_ENDPOINT_URL = "https://api.country.is/"
        const val DEFAULT_TIMEOUT_MS = 3_000

        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Extracts a 2-letter country code from a JSON payload such as `{"ip":"...","country":"GB"}`
         * or a plain 2-letter response body.
         */
        internal fun parseCountryCode(rawBody: String): String? {
            val trimmed = rawBody.trim()
            if (trimmed.isEmpty()) return null
            if (trimmed.startsWith("{")) {
                val obj = try {
                    json.parseToJsonElement(trimmed) as? JsonObject
                } catch (ex: Exception) {
                    TellyportLog.failure(ex, "egress: Unable to parse egress country JSON response")
                    return null
                } ?: return null
                val raw = (obj["country"] as? JsonPrimitive)?.contentOrNull
                return raw?.let(EgressCountryVerifier::normalizeIsoCountryCode)
            }
            return EgressCountryVerifier.normalizeIsoCountryCode(trimmed)
        }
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

        val rawActual = try {
            lookup.fetchEgressCountryCode()
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "egress: Egress country lookup threw unexpectedly")
            return EgressCountryResult.Unavailable("lookup failed")
        }

        val normalizedActual = rawActual?.let(::normalizeIsoCountryCode)
            ?: return EgressCountryResult.Unavailable("no country code returned")

        return if (normalizedActual == normalizedExpected) {
            EgressCountryResult.Matched(actualCountry = displayCountryCode(normalizedActual))
        } else {
            EgressCountryResult.Mismatch(
                expectedCountry = displayCountryCode(normalizedExpected),
                actualCountry = displayCountryCode(normalizedActual)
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
