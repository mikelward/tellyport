package tv.tellyport.vpn

import com.mikelward.androidlog.safe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import tv.tellyport.data.IpSignalLevel
import tv.tellyport.log.TellyportLog
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Normalizes a user-supplied `ipapi.is` API key (standard or `ro_…` lookup-only key), or returns
 * null when blank or malformed. Keys must be printable ASCII without spaces or control chars.
 */
fun normalizeIpApiIsKey(raw: String?): String? {
    val trimmed = raw?.trim() ?: return null
    if (trimmed.length !in 8..128) return null
    if (trimmed.any { it.isWhitespace() || it.isISOControl() || it.code > 0x7E }) return null
    return trimmed
}

/**
 * Optional `api.ipapi.is` IP reputation & streaming lookup with a user-supplied API key, falling
 * back to [fallback] (the offline local lists) whenever no key is configured, the API is
 * rate-limited/rejected, or the request fails.
 *
 * Sends the key in `Authorization: Bearer <key>` (never in the URL) and never logs the key or
 * queried IP address. Caches results in memory per IP for [cacheTtlMs] to stay well within the
 * free 1,000 requests/day quota.
 */
class IpApiIsReputationLookup(
    private val fallback: IpReputationLookup,
    private val apiKeyProvider: suspend () -> String?,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
    private val rateLimitBackoffMs: Long = DEFAULT_RATE_LIMIT_BACKOFF_MS,
    private val transientErrorBackoffMs: Long = DEFAULT_TRANSIENT_ERROR_BACKOFF_MS,
    private val isHomeNetwork: (Long) -> Boolean? = HomeNetworks::contains,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMs: () -> Long = System::currentTimeMillis
) : IpReputationLookup {

    private data class CachedResult(val value: IpReputation, val storedAtMs: Long)

    private val stateMutex = Mutex()
    private val cache = object : LinkedHashMap<String, CachedResult>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedResult>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }
    private var backoffUntilMs: Long = 0L
    private var rejectedKey: String? = null
    private var lastKey: String? = null

    override suspend fun warmUp() {
        fallback.warmUp()
    }

    override suspend fun classify(ip: String, asn: Long?): IpReputation {
        val trimmedIp = ip.trim()
        if (trimmedIp.isEmpty()) return IpReputation()

        val key = normalizeIpApiIsKey(apiKeyProvider())
            ?: return fallback.classify(trimmedIp, asn)

        val now = nowMs()
        val cachedOrSkip = stateMutex.withLock {
            if (lastKey != key) {
                cache.clear()
                backoffUntilMs = 0L
                if (rejectedKey != key) rejectedKey = null
                lastKey = key
            }
            if (rejectedKey == key) return@withLock LookupGate.Skip
            if (backoffUntilMs > now) return@withLock LookupGate.Skip
            val hit = cache[trimmedIp]
            if (hit != null && now - hit.storedAtMs in 0 until cacheTtlMs) {
                return@withLock LookupGate.Cached(hit.value)
            }
            LookupGate.Fetch
        }

        return when (cachedOrSkip) {
            is LookupGate.Cached -> cachedOrSkip.result
            LookupGate.Skip -> fallback.classify(trimmedIp, asn)
            LookupGate.Fetch -> {
                val remote = fetchFromIpApiIs(trimmedIp, key, asn)
                if (remote != null) {
                    stateMutex.withLock {
                        if (lastKey == key) {
                            cache[trimmedIp] = CachedResult(remote, nowMs())
                        }
                    }
                    remote
                } else {
                    fallback.classify(trimmedIp, asn)
                }
            }
        }
    }

    private sealed interface LookupGate {
        data class Cached(val result: IpReputation) : LookupGate
        data object Skip : LookupGate
        data object Fetch : LookupGate
    }

    private suspend fun setBackoff(durationMs: Long) {
        val until = nowMs() + durationMs
        stateMutex.withLock {
            if (until > backoffUntilMs) backoffUntilMs = until
        }
    }

    private suspend fun fetchFromIpApiIs(ip: String, apiKey: String, asn: Long?): IpReputation? = withContext(ioDispatcher) {
        var connection: HttpURLConnection? = null
        try {
            val encodedIp = URLEncoder.encode(ip, Charsets.UTF_8.name())
            val url = URL("${baseUrl.trimEnd('/')}/?q=$encodedIp")
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Authorization", "Bearer $apiKey")
                setRequestProperty("Connection", "close")
            }
            val code = connection.responseCode
            when (code) {
                in 200..299 -> {
                    val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    parseIpApiIsResponse(body, asn, isHomeNetwork) ?: run {
                        TellyportLog.warning("reputation: ipapi.is answer lacked classification flags; using local lists")
                        setBackoff(transientErrorBackoffMs)
                        null
                    }
                }
                429, 402 -> {
                    TellyportLog.warning("reputation: ipapi.is rate-limited (HTTP %s); falling back to local lists", safe(code))
                    setBackoff(rateLimitBackoffMs)
                    null
                }
                401, 403 -> {
                    TellyportLog.warning("reputation: ipapi.is rejected the API key (HTTP %s); falling back to local lists", safe(code))
                    stateMutex.withLock { rejectedKey = apiKey }
                    null
                }
                else -> {
                    TellyportLog.warning("reputation: ipapi.is returned HTTP %s; falling back to local lists", safe(code))
                    setBackoff(transientErrorBackoffMs)
                    null
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "reputation: ipapi.is lookup failed; falling back to local lists")
            setBackoff(transientErrorBackoffMs)
            null
        } finally {
            connection?.disconnect()
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.ipapi.is"
        const val DEFAULT_TIMEOUT_MS = 2_500
        const val DEFAULT_CACHE_TTL_MS = 10L * 60 * 1000
        const val DEFAULT_RATE_LIMIT_BACKOFF_MS = 15L * 60 * 1000
        const val DEFAULT_TRANSIENT_ERROR_BACKOFF_MS = 60L * 1000
        private const val MAX_CACHE_ENTRIES = 64
        private const val ELEVATED_ABUSER_SCORE = 0.01

        /**
         * Parses an `api.ipapi.is` JSON payload into [IpReputation], or null when the payload is
         * malformed or lacks the boolean detection flags (e.g. a reduced anonymous response).
         *
         * Preserves SPEC's "green takes proof" rule for streaming: an address with all flags false
         * is only [IpSignalLevel.GREEN] when its ASN is on [HomeNetworks]; non-home/hosting ASNs
         * are [IpSignalLevel.YELLOW], and unknown ASNs leave streaming `null`.
         */
        fun parseIpApiIsResponse(
            body: String,
            asn: Long? = null,
            isHomeNetwork: (Long) -> Boolean? = HomeNetworks::contains
        ): IpReputation? {
            val root = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return null
            val isAbuser = root.bool("is_abuser")
            val isTor = root.bool("is_tor")
            val isVpn = root.bool("is_vpn")
            val isProxy = root.bool("is_proxy")
            val isDatacenter = root.bool("is_datacenter")
            val isMobile = root.bool("is_mobile")

            val company = root["company"] as? JsonObject
            val asnObj = root["asn"] as? JsonObject
            val effectiveAsn = asn ?: asnObj?.get("asn")?.jsonPrimitive?.contentOrNull?.toLongOrNull()
            val vpnObj = root["vpn"] as? JsonObject

            val companyScore = company?.abuserScorePair()
            val asnScore = asnObj?.abuserScorePair()
            val maxScore = listOfNotNull(companyScore, asnScore).maxByOrNull { it.first }
            val abuserScore = maxScore?.first

            val reputation = when {
                isAbuser == true || isTor == true -> IpSignalLevel.RED
                abuserScore != null && abuserScore >= ELEVATED_ABUSER_SCORE -> IpSignalLevel.YELLOW
                isAbuser == false && isTor == false -> IpSignalLevel.GREEN
                else -> null
            }

            val streaming = when {
                isVpn == true || isProxy == true || isTor == true -> IpSignalLevel.RED
                isDatacenter == true -> IpSignalLevel.YELLOW
                isVpn == false && isProxy == false && isDatacenter == false && isTor == false -> {
                    val companyType = company?.get("type")?.jsonPrimitive?.contentOrNull?.lowercase()
                    val asnType = asnObj?.get("type")?.jsonPrimitive?.contentOrNull?.lowercase()
                    when {
                        companyType == "hosting" || asnType == "hosting" -> IpSignalLevel.YELLOW
                        else -> when (effectiveAsn?.let(isHomeNetwork)) {
                            true -> IpSignalLevel.GREEN
                            false -> IpSignalLevel.YELLOW
                            null -> null
                        }
                    }
                }
                else -> null
            }

            if (reputation == null && streaming == null) return null
            val details = tv.tellyport.data.IpReputationDetails(
                source = tv.tellyport.data.IpReputationSource.IPAPI_IS,
                isVpn = isVpn,
                isProxy = isProxy,
                isTor = isTor,
                isDatacenter = isDatacenter,
                isAbuser = isAbuser,
                isMobile = isMobile,
                vpnService = vpnObj?.cleanText("service"),
                companyName = company?.cleanText("name") ?: asnObj?.cleanText("org"),
                companyType = company?.cleanText("type") ?: asnObj?.cleanText("type"),
                abuserScore = maxScore?.second
            )
            return IpReputation(reputation = reputation, streaming = streaming, details = details)
        }

        private fun JsonObject.bool(key: String): Boolean? =
            this[key]?.jsonPrimitive?.booleanOrNull

        private fun JsonObject.cleanText(key: String): String? =
            this[key]?.jsonPrimitive?.contentOrNull
                ?.filterNot { it.isISOControl() }
                ?.trim()
                ?.takeIf { it.isNotEmpty() && it.length <= 120 }

        private fun JsonObject.abuserScorePair(): Pair<Double, String>? {
            val raw = cleanText("abuser_score") ?: return null
            // ipapi.is formats abuser_score as "0.0021 (Low)" or a plain decimal number.
            val value = raw.substringBefore(' ').toDoubleOrNull() ?: return null
            return value to raw
        }
    }
}
