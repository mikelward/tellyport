package tv.tellyport.vpn

import com.mikelward.androidlog.safe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import tv.tellyport.data.WindscribeAccount
import tv.tellyport.log.TellyportLog
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** One of Windscribe's WireGuard datacenters, as `/Inventory/locations` describes it. */
@Serializable
data class WindscribeRelay(
    val hostname: String,
    /** Windscribe city key (`at-vienna`, `gb-london`). */
    val location: String,
    val nick: String,
    val publicKey: String,
    val endpoint: String,
    val active: Boolean = true,
    val premium: Boolean = false
)

/** A Windscribe city. */
@Serializable
data class WindscribeCity(
    val code: String,
    val city: String,
    val country: String,
    val latitude: Double = 0.0,
    val longitude: Double = 0.0
) {
    /** The ISO country code, upper case, from the code's first part (`at-vienna` is AT). */
    val countryCode: String get() = code.substringBefore('-').uppercase()

    val shortName: String get() = city.trim()
}

/** Windscribe's WireGuard servers and cities accessible to this account, and when downloaded. */
@Serializable
data class WindscribeRelayList(
    val relays: List<WindscribeRelay> = emptyList(),
    val cities: List<WindscribeCity> = emptyList(),
    val fetchedAtEpochMs: Long = 0L
) {
    fun city(code: String?): WindscribeCity? = cities.firstOrNull { it.code == code }

    /** The cities in [regionCode] that have a working server, biggest first by how many. */
    fun citiesIn(regionCode: String): List<WindscribeCity> {
        val iso = windscribeCountryCode(regionCode)
        val counts = relays.filter { it.active }.groupingBy { it.location }.eachCount()
        return cities.filter { it.countryCode == iso && (counts[it.code] ?: 0) > 0 }
            .sortedWith(compareByDescending<WindscribeCity> { counts[it.code] ?: 0 }.thenBy { it.city })
    }

    /** Every server in [location], up or not. */
    fun relaysIn(location: String?): List<WindscribeRelay> = relays.filter { it.location == location }

    /**
     * The servers to try for a city, best first: only working ones, [preferred] first when it's
     * still there, then the rest in [shuffle]'s order.
     */
    fun candidates(
        location: String?,
        preferred: String? = null,
        shuffle: (List<WindscribeRelay>) -> List<WindscribeRelay> = { it.shuffled() }
    ): List<WindscribeRelay> {
        val usable = relaysIn(location).filter { it.active }
        val first = usable.filter { it.hostname == preferred }
        val rest = usable - first.toSet()
        return first + shuffle(rest)
    }

    /** The city in [regionCode] nearest to a place. */
    fun nearestCity(regionCode: String, latitude: Double, longitude: Double): WindscribeCity? =
        citiesIn(regionCode).minByOrNull {
            val dLat = it.latitude - latitude
            val dLon = (it.longitude - longitude) * kotlin.math.cos(Math.toRadians(latitude))
            dLat * dLat + dLon * dLon
        }

    companion object {
        /**
         * Reads Windscribe's `/Inventory/locations` response. Datacenters without a WireGuard key
         * or endpoint, or outside this account's plan ([isPremium] / [alcCountries]), are left out.
         */
        fun parse(
            body: String,
            fetchedAtEpochMs: Long,
            isPremium: Boolean = true,
            alcCountries: Set<String> = emptySet()
        ): WindscribeRelayList {
            val root = Json.parseToJsonElement(body).jsonObject
            val locations = root["data"]?.jsonObject?.get("locations")?.jsonArray
                ?: root["locations"]?.jsonArray
                ?: return WindscribeRelayList(fetchedAtEpochMs = fetchedAtEpochMs)

            val normalizedAlc = alcCountries.mapTo(HashSet()) { windscribeCountryCode(it) }
            val citiesByCode = LinkedHashMap<String, WindscribeCity>()
            val relays = mutableListOf<WindscribeRelay>()
            val usedHostnames = HashSet<String>()

            for (locElement in locations) {
                val loc = locElement as? JsonObject ?: continue
                val rawCountry = loc.string("country_code") ?: loc.string("short_name") ?: continue
                val countryCode = windscribeCountryCode(rawCountry)
                val countryName = loc.string("name") ?: countryCode
                val locationPremium = (loc["premium_only"]?.jsonPrimitive?.intOrNull ?: 0) == 1
                val datacenters = loc["datacenters"] as? JsonArray ?: continue

                for (dcElement in datacenters) {
                    val dc = dcElement as? JsonObject ?: continue
                    val city = dc.string("city") ?: continue
                    val pubkey = dc.string("wg_pubkey")?.takeIf(::isSafeConfigToken) ?: continue
                    val endpoint = dc.string("wg_endpoint")?.takeIf(::isSafeConfigToken) ?: continue
                    val dcPremium = (dc["premium"]?.jsonPrimitive?.intOrNull ?: if (locationPremium) 1 else 0) == 1
                    val accessible = isPremium || !dcPremium || countryCode in normalizedAlc
                    if (!accessible) continue

                    val status = dc["status"]?.jsonPrimitive?.intOrNull ?: 1
                    val locationCode = windscribeLocationCode(countryCode, city)
                    val nick = dc.string("nick").orEmpty()
                    val dcId = dc["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val nickSlug = slugify(nick).ifEmpty { slugify(dcId).ifEmpty { "node" } }
                    var hostname = "$locationCode-$nickSlug"
                    if (!usedHostnames.add(hostname)) {
                        val suffix = slugify(dcId).ifEmpty { usedHostnames.size.toString() }
                        hostname = "$locationCode-$nickSlug-$suffix"
                        usedHostnames.add(hostname)
                    }

                    if (locationCode !in citiesByCode) {
                        val (lat, lon) = parseGps(dc.string("gps"))
                        citiesByCode[locationCode] = WindscribeCity(
                            code = locationCode,
                            city = city,
                            country = countryName,
                            latitude = lat,
                            longitude = lon
                        )
                    }

                    relays.add(
                        WindscribeRelay(
                            hostname = hostname,
                            location = locationCode,
                            nick = nick,
                            publicKey = pubkey,
                            endpoint = endpoint,
                            active = status == 1,
                            premium = dcPremium
                        )
                    )
                }
            }

            return WindscribeRelayList(
                relays = relays,
                cities = citiesByCode.values.toList(),
                fetchedAtEpochMs = fetchedAtEpochMs
            )
        }

        private fun parseGps(raw: String?): Pair<Double, Double> {
            val parts = raw?.split(',') ?: return 0.0 to 0.0
            if (parts.size != 2) return 0.0 to 0.0
            val lat = parts[0].trim().toDoubleOrNull() ?: return 0.0 to 0.0
            val lon = parts[1].trim().toDoubleOrNull() ?: return 0.0 to 0.0
            return lat to lon
        }

        private fun JsonObject.string(key: String): String? =
            this[key]?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { null }
    }
}

/**
 * Derives this device's deterministic Windscribe IPv4 tunnel address (`a.b.c.d/32`) from its
 * WireGuard public key and the server-provided `HashedCIDR`, matching Windscribe's official
 * Android client (`WireguardUtil`).
 */
@OptIn(ExperimentalEncodingApi::class)
fun deriveWindscribeIpv4(publicKeyBase64: String, cidr: String): String? {
    val parts = cidr.trim().split('/')
    if (parts.size != 2) return null
    val prefixLength = parts[1].toIntOrNull() ?: return null
    if (prefixLength !in 0..32) return null

    val octets = parts[0].split('.').mapNotNull { it.toIntOrNull()?.takeIf { o -> o in 0..255 } }
    if (octets.size != 4) return null

    val keyBytes = try {
        Base64.decode(publicKeyBase64.trim())
    } catch (ex: Exception) {
        TellyportLog.failure(ex, "windscribe: Couldn't decode public key for IPv4 derivation")
        return null
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(keyBytes)

    val networkAddr = (octets[0] shl 24) or (octets[1] shl 16) or (octets[2] shl 8) or octets[3]
    val networkMask = if (prefixLength == 0) 0 else (-1 shl (32 - prefixLength))
    val hostMask = networkMask.inv()
    val hashInt = ((digest[0].toInt() and 0xFF) shl 24) or
        ((digest[1].toInt() and 0xFF) shl 16) or
        ((digest[2].toInt() and 0xFF) shl 8) or
        (digest[3].toInt() and 0xFF)

    val ipInt = (networkAddr and networkMask) or (hashInt and hostMask)
    return "${(ipInt ushr 24) and 0xFF}.${(ipInt ushr 16) and 0xFF}.${(ipInt ushr 8) and 0xFF}.${ipInt and 0xFF}/32"
}

/**
 * Derives this device's deterministic Windscribe IPv6 tunnel address (`.../128`) from its
 * WireGuard public key and `HashedCIDRv6`, matching Windscribe's official Android client.
 * IPv6 is optional; if derivation fails, the error is logged and callers fall back to IPv4 only.
 */
@OptIn(ExperimentalEncodingApi::class)
fun deriveWindscribeIpv6(publicKeyBase64: String, cidr: String): String? {
    val parts = cidr.trim().split('/')
    if (parts.size != 2) return null
    val prefixLength = parts[1].toIntOrNull() ?: return null
    if (prefixLength !in 0..64) return null

    val baseAddr = try {
        InetAddress.getByName(parts[0]) as? Inet6Address
    } catch (ex: Exception) {
        // IPv6 is optional; fall back to IPv4-only after logging the failure without the address.
        TellyportLog.failure(ex, "windscribe: Couldn't parse HashedCIDRv6 prefix")
        null
    } ?: return null
    val baseBytes = baseAddr.address
    if (baseBytes.size != 16) return null

    val keyBytes = try {
        Base64.decode(publicKeyBase64.trim())
    } catch (ex: Exception) {
        TellyportLog.failure(ex, "windscribe: Couldn't decode public key for IPv6 derivation")
        return null
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(keyBytes)

    val result = ByteArray(16)
    System.arraycopy(baseBytes, 0, result, 0, 8)
    System.arraycopy(digest, 0, result, 8, 8)
    val formatted = try {
        InetAddress.getByAddress(result).hostAddress
    } catch (ex: Exception) {
        TellyportLog.failure(ex, "windscribe: Couldn't format derived IPv6 address")
        null
    } ?: return null
    return "$formatted/128"
}

/** A WireGuard config for [relay], from this device's Windscribe key and preshared key. */
fun windscribeConfig(account: WindscribeAccount, relay: WindscribeRelay): String {
    val endpoint = formatWindscribeEndpoint(relay.endpoint)
    val addresses = listOfNotNull(
        account.ipv4Address.takeIf { it.isNotBlank() },
        account.ipv6Address?.takeIf { it.isNotBlank() }
    ).joinToString(", ")
    val allowedIps = account.allowedIps.takeIf { it.isNotBlank() } ?: "0.0.0.0/0, ::/0"
    return buildString {
        appendLine("[Interface]")
        appendLine("PrivateKey = ${account.privateKey}")
        appendLine("Address = $addresses")
        appendLine("DNS = $WINDSCRIBE_DNS")
        appendLine()
        appendLine("[Peer]")
        appendLine("PublicKey = ${relay.publicKey}")
        if (account.presharedKey.isNotBlank()) {
            appendLine("PresharedKey = ${account.presharedKey}")
        }
        appendLine("AllowedIPs = $allowedIps")
        appendLine("Endpoint = $endpoint")
    }
}

internal fun formatWindscribeEndpoint(raw: String): String {
    val trimmed = raw.trim()
    val hasPort = if (trimmed.startsWith("[")) {
        trimmed.contains("]:")
    } else {
        val lastColon = trimmed.lastIndexOf(':')
        lastColon > 0 && trimmed.substring(lastColon + 1).all(Char::isDigit)
    }
    return if (hasPort) trimmed else "$trimmed:$WINDSCRIBE_PORT"
}

/** Windscribe's DNS inside the tunnel. */
const val WINDSCRIBE_DNS = "10.255.255.1"
const val WINDSCRIBE_PORT = 443
const val WINDSCRIBE_LAZY_LOGIN_URL = "https://windscribe.com/lazy"

/** A started Lazy Login (`XpressLogin`) session waiting for approval on windscribe.com/lazy. */
data class WindscribeLazyLoginStart(
    val code: String,
    val signature: String,
    val ttlSeconds: Int = 300,
    val url: String = WINDSCRIBE_LAZY_LOGIN_URL
)

/** One poll of a Lazy Login code. */
sealed interface WindscribeLazyLoginPoll {
    data object Pending : WindscribeLazyLoginPoll
    data class Approved(val sessionAuthHash: String) : WindscribeLazyLoginPoll
    data object Expired : WindscribeLazyLoginPoll
    data object Failed : WindscribeLazyLoginPoll
}

/** Why signing in to Windscribe didn't work. */
enum class WindscribeSignInError {
    /** Session was invalid or expired. */
    SESSION_EXPIRED,
    /** Account is banned or expired. */
    ACCOUNT_DISABLED,
    /** Account hit its WireGuard key limit even after force_init. */
    TOO_MANY_KEYS,
    /** Windscribe couldn't be reached, or answered something Tellyport didn't expect. */
    UNAVAILABLE
}

sealed interface WindscribeSignIn {
    data class Done(val account: WindscribeAccount) : WindscribeSignIn
    data class Failed(val error: WindscribeSignInError) : WindscribeSignIn
}

/** What Tellyport asks of Windscribe, behind an interface for tests. */
interface WindscribeApi {
    /** Starts a TV-friendly Lazy Login (`POST /XpressLogin`). */
    suspend fun startLazyLogin(): WindscribeLazyLoginStart?

    /** Polls a Lazy Login code (`GET /XpressLogin`). */
    suspend fun pollLazyLogin(code: String, signature: String): WindscribeLazyLoginPoll

    /**
     * Fetches account info (`/Session`) and registers [publicKey] (`/WgConfigs/init`) for
     * [sessionAuthHash]. The [privateKey] stays on-device.
     */
    suspend fun completeSignIn(
        sessionAuthHash: String,
        publicKey: String,
        privateKey: String,
        deviceId: String
    ): WindscribeSignIn

    /** Downloads Windscribe's server list (`/Inventory/locations`) for [account]. */
    suspend fun fetchRelays(account: WindscribeAccount, nowEpochMs: Long): WindscribeRelayList?

    /** Ends [sessionAuthHash] (`DELETE /Session`). True if Windscribe accepted it. */
    suspend fun signOut(sessionAuthHash: String): Boolean
}

/**
 * Windscribe's client API at api.windscribe.com. Uses Lazy Login (`XpressLogin`), `/Session`,
 * `/WgConfigs/init`, and `/Inventory/locations`. Only the WireGuard public key and a random
 * per-sign-in UUID are sent; the private key never leaves the device. Nothing sensitive is logged.
 */
class HttpWindscribeApi(
    private val baseUrl: String = "https://api.windscribe.com",
    private val timeoutMs: Int = 15_000,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : WindscribeApi {

    override suspend fun startLazyLogin(): WindscribeLazyLoginStart? = withContext(ioDispatcher) {
        val form = formEncode("platform" to PLATFORM, "app_version" to APP_VERSION)
        val response = request("POST", "/XpressLogin", formBody = form) ?: return@withContext null
        if (response.code !in 200..299) {
            TellyportLog.warning("windscribe: Lazy login start returned HTTP %s", safe(response.code))
            return@withContext null
        }
        try {
            val data = Json.parseToJsonElement(response.body).jsonObject["data"]?.jsonObject ?: return@withContext null
            val code = data["xpress_code"]?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { null } ?: return@withContext null
            val sig = data["sig"]?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { null } ?: return@withContext null
            val ttl = data["ttl"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 } ?: 300
            WindscribeLazyLoginStart(code = code, signature = sig, ttlSeconds = ttl)
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "windscribe: Couldn't read lazy login start response")
            null
        }
    }

    override suspend fun pollLazyLogin(code: String, signature: String): WindscribeLazyLoginPoll =
        withContext(ioDispatcher) {
            val query = formEncode(
                "session_type_id" to "3",
                "xpress_code" to code,
                "sig" to signature,
                "platform" to PLATFORM,
                "app_version" to APP_VERSION
            )
            val response = request("GET", "/XpressLogin?$query") ?: return@withContext WindscribeLazyLoginPoll.Failed
            val root = parseJsonObject(response.body, "lazy login poll", response.code)
                ?: return@withContext WindscribeLazyLoginPoll.Failed
            val errorCode = root.prim("errorCode")?.intOrNull
            if (errorCode != null) {
                return@withContext when (errorCode) {
                    ERROR_XPRESS_EXPIRED, ERROR_XPRESS_INVALID -> WindscribeLazyLoginPoll.Expired
                    else -> WindscribeLazyLoginPoll.Pending
                }
            }
            if (response.code !in 200..299) {
                return@withContext if (response.code == 404 || response.code == 410) {
                    WindscribeLazyLoginPoll.Expired
                } else {
                    WindscribeLazyLoginPoll.Pending
                }
            }
            val dataElement = root["data"]
            val dataObj = when {
                dataElement == null -> null
                dataElement is JsonObject -> dataElement
                else -> {
                    TellyportLog.warning("windscribe: Unexpected data shape in lazy login poll (HTTP %s)", safe(response.code))
                    return@withContext WindscribeLazyLoginPoll.Failed
                }
            }
            val hash = dataObj?.prim("session_auth_hash")?.contentOrNull?.trim()?.ifEmpty { null }
            if (hash != null) WindscribeLazyLoginPoll.Approved(hash) else WindscribeLazyLoginPoll.Pending
        }

    override suspend fun completeSignIn(
        sessionAuthHash: String,
        publicKey: String,
        privateKey: String,
        deviceId: String
    ): WindscribeSignIn = withContext(ioDispatcher) {
        val sessionQuery = formEncode("platform" to PLATFORM, "app_version" to APP_VERSION)
        val sessionResp = request("GET", "/Session?$sessionQuery", bearer = sessionAuthHash)
            ?: return@withContext WindscribeSignIn.Failed(WindscribeSignInError.UNAVAILABLE)
        val sessionRoot = parseJsonObject(sessionResp.body, "session lookup", sessionResp.code)
        val sessionErr = sessionRoot?.prim("errorCode")?.intOrNull
        if (sessionErr != null || sessionResp.code !in 200..299) {
            TellyportLog.warning(
                "windscribe: Session lookup failed: HTTP %s, code %s",
                safe(sessionResp.code),
                safe(sessionErr ?: 0)
            )
            return@withContext WindscribeSignIn.Failed(mapErrorCode(sessionErr, sessionResp.code))
        }
        val sessionData = sessionRoot?.obj("data")
            ?: run {
                TellyportLog.warning("windscribe: Session lookup missing data object (HTTP %s)", safe(sessionResp.code))
                return@withContext WindscribeSignIn.Failed(WindscribeSignInError.UNAVAILABLE)
            }
        val status = sessionData.prim("status")?.intOrNull ?: 1
        if (status == 3) {
            return@withContext WindscribeSignIn.Failed(WindscribeSignInError.ACCOUNT_DISABLED)
        }
        val username = sessionData.prim("username")?.contentOrNull?.trim().orEmpty()
        val isPremium = (sessionData.prim("is_premium")?.intOrNull ?: 0) == 1
        val alc = (sessionData["alc"] as? JsonArray)
            ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }?.uppercase() }
            .orEmpty()

        val initResult = initWireGuardKey(sessionAuthHash, publicKey, deviceId, forceInit = false)
            .let { first ->
                when (first) {
                    is WgInitOutcome.RetryWithForce ->
                        initWireGuardKey(sessionAuthHash, publicKey, deviceId, forceInit = true)
                    is WgInitOutcome.RetryTransient ->
                        initWireGuardKey(sessionAuthHash, publicKey, deviceId, forceInit = false)
                    else -> first
                }
            }

        when (initResult) {
            is WgInitOutcome.Success -> WindscribeSignIn.Done(
                WindscribeAccount(
                    username = username,
                    sessionAuthHash = sessionAuthHash,
                    isPremium = isPremium,
                    alcCountries = alc,
                    deviceId = deviceId,
                    privateKey = privateKey,
                    publicKey = publicKey,
                    presharedKey = initResult.presharedKey,
                    ipv4Address = initResult.ipv4Address,
                    ipv6Address = initResult.ipv6Address,
                    allowedIps = initResult.allowedIps
                )
            )
            is WgInitOutcome.Failed -> WindscribeSignIn.Failed(initResult.error)
            is WgInitOutcome.RetryWithForce -> WindscribeSignIn.Failed(WindscribeSignInError.TOO_MANY_KEYS)
            is WgInitOutcome.RetryTransient -> WindscribeSignIn.Failed(WindscribeSignInError.UNAVAILABLE)
        }
    }

    private sealed interface WgInitOutcome {
        data class Success(
            val presharedKey: String,
            val ipv4Address: String,
            val ipv6Address: String?,
            val allowedIps: String
        ) : WgInitOutcome

        data object RetryWithForce : WgInitOutcome
        data object RetryTransient : WgInitOutcome
        data class Failed(val error: WindscribeSignInError) : WgInitOutcome
    }

    private fun initWireGuardKey(
        sessionAuthHash: String,
        publicKey: String,
        deviceId: String,
        forceInit: Boolean
    ): WgInitOutcome {
        val params = buildList {
            add("wg_pubkey" to publicKey)
            add("device_id" to deviceId)
            add("platform" to PLATFORM)
            add("app_version" to APP_VERSION)
            if (forceInit) add("force_init" to "1")
        }
        val response = request("POST", "/WgConfigs/init", formBody = formEncode(*params.toTypedArray()), bearer = sessionAuthHash)
            ?: return WgInitOutcome.Failed(WindscribeSignInError.UNAVAILABLE)
        val root = parseJsonObject(response.body, "WireGuard init", response.code)
        val errorCode = root?.prim("errorCode")?.intOrNull
        if (errorCode != null) {
            TellyportLog.warning(
                "windscribe: WgConfigs/init returned HTTP %s, code %s",
                safe(response.code),
                safe(errorCode)
            )
            return when (errorCode) {
                ERROR_WG_KEY_LIMIT -> if (!forceInit) WgInitOutcome.RetryWithForce else WgInitOutcome.Failed(WindscribeSignInError.TOO_MANY_KEYS)
                ERROR_WG_PSK_FAILED -> WgInitOutcome.RetryTransient
                else -> WgInitOutcome.Failed(mapErrorCode(errorCode, response.code))
            }
        }
        if (response.code !in 200..299) {
            TellyportLog.warning("windscribe: WgConfigs/init returned HTTP %s", safe(response.code))
            return WgInitOutcome.Failed(mapErrorCode(null, response.code))
        }
        val config = root?.obj("data")?.obj("config")
            ?: run {
                TellyportLog.warning("windscribe: WgConfigs/init missing config object (HTTP %s)", safe(response.code))
                return WgInitOutcome.Failed(WindscribeSignInError.UNAVAILABLE)
            }
        val presharedKey = config.prim("PresharedKey")?.contentOrNull?.trim()
            ?.takeIf(::isSafeConfigToken) ?: return WgInitOutcome.Failed(WindscribeSignInError.UNAVAILABLE)
        val cidrV4 = ((config["HashedCIDR"] as? JsonArray)?.firstOrNull() as? kotlinx.serialization.json.JsonPrimitive)
            ?.contentOrNull?.trim()
            ?: return WgInitOutcome.Failed(WindscribeSignInError.UNAVAILABLE)
        val ipv4 = deriveWindscribeIpv4(publicKey, cidrV4)
            ?: return WgInitOutcome.Failed(WindscribeSignInError.UNAVAILABLE)
        val cidrV6 = ((config["HashedCIDRv6"] as? JsonArray)?.firstOrNull() as? kotlinx.serialization.json.JsonPrimitive)
            ?.contentOrNull?.trim()
        val ipv6 = cidrV6?.let { deriveWindscribeIpv6(publicKey, it) }
        val allowedV4 = config.prim("AllowedIPs")?.contentOrNull?.trim()?.ifEmpty { null } ?: "0.0.0.0/0"
        val allowedV6 = config.prim("AllowedIPsV6")?.contentOrNull?.trim()?.ifEmpty { null }
        val allowedIps = listOfNotNull(allowedV4, allowedV6.takeIf { ipv6 != null }).joinToString(", ")
        return WgInitOutcome.Success(presharedKey, ipv4, ipv6, allowedIps)
    }

    override suspend fun fetchRelays(account: WindscribeAccount, nowEpochMs: Long): WindscribeRelayList? =
        withContext(ioDispatcher) {
            val query = formEncode("platform" to PLATFORM, "app_version" to APP_VERSION)
            val (isPremium, alcCountries) = fetchEntitlements(account.sessionAuthHash)
                ?: (account.isPremium to account.alcCountries.toSet())
            val response = request("GET", "/Inventory/locations?$query", bearer = account.sessionAuthHash)
                ?: return@withContext null
            if (response.code !in 200..299) {
                TellyportLog.warning("windscribe: The server list returned HTTP %s", safe(response.code))
                return@withContext null
            }
            try {
                WindscribeRelayList.parse(
                    body = response.body,
                    fetchedAtEpochMs = nowEpochMs,
                    isPremium = isPremium,
                    alcCountries = alcCountries
                ).takeIf { it.relays.isNotEmpty() } ?: run {
                    TellyportLog.warning("windscribe: The server list had no accessible WireGuard servers")
                    null
                }
            } catch (ex: Exception) {
                TellyportLog.failure(ex, "windscribe: Couldn't read the server list")
                null
            }
        }

    /** Refreshes Pro / Build-A-Plan entitlements from `/Session` so plan upgrades unlock new cities. */
    private fun fetchEntitlements(sessionAuthHash: String): Pair<Boolean, Set<String>>? {
        val query = formEncode("platform" to PLATFORM, "app_version" to APP_VERSION)
        val resp = request("GET", "/Session?$query", bearer = sessionAuthHash) ?: return null
        if (resp.code !in 200..299) {
            TellyportLog.warning("windscribe: Entitlement refresh returned HTTP %s", safe(resp.code))
            return null
        }
        val root = parseJsonObject(resp.body, "entitlement refresh", resp.code) ?: return null
        val data = root.obj("data") ?: return null
        val isPremium = (data.prim("is_premium")?.intOrNull ?: 0) == 1
        val alc = (data["alc"] as? JsonArray)
            ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }?.uppercase() }
            ?.toSet()
            .orEmpty()
        return isPremium to alc
    }

    override suspend fun signOut(sessionAuthHash: String): Boolean = withContext(ioDispatcher) {
        val query = formEncode("platform" to PLATFORM, "app_version" to APP_VERSION)
        val response = request("DELETE", "/Session?$query", bearer = sessionAuthHash)
            ?: return@withContext false
        (response.code in 200..299 || response.code == 401 || response.code == 403).also { ok ->
            if (!ok) TellyportLog.warning("windscribe: Signing out returned HTTP %s", safe(response.code))
        }
    }

    private fun parseJsonObject(body: String, operation: String, httpCode: Int): JsonObject? = try {
        Json.parseToJsonElement(body).jsonObject
    } catch (ex: Exception) {
        // Never log the response body, which may contain session tokens or keys.
        TellyportLog.failure(ex, "windscribe: Couldn't parse %s response (HTTP %s)", safe(operation), safe(httpCode))
        null
    }

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

    private fun JsonObject.prim(key: String): kotlinx.serialization.json.JsonPrimitive? =
        this[key] as? kotlinx.serialization.json.JsonPrimitive

    private fun mapErrorCode(errorCode: Int?, httpCode: Int): WindscribeSignInError = when (errorCode) {
        ERROR_SESSION_INVALID -> WindscribeSignInError.SESSION_EXPIRED
        ERROR_ACCOUNT_DISABLED -> WindscribeSignInError.ACCOUNT_DISABLED
        ERROR_WG_KEY_LIMIT -> WindscribeSignInError.TOO_MANY_KEYS
        else -> when (httpCode) {
            401, 403 -> WindscribeSignInError.SESSION_EXPIRED
            else -> WindscribeSignInError.UNAVAILABLE
        }
    }

    private class Response(val code: Int, val body: String)

    private fun request(
        method: String,
        path: String,
        formBody: String? = null,
        bearer: String? = null
    ): Response? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                bearer?.let { setRequestProperty("Authorization", "Bearer $it") }
                if (formBody != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    outputStream.use { it.write(formBody.toByteArray(Charsets.UTF_8)) }
                }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            Response(code, stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty())
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "windscribe: Request failed")
            null
        } finally {
            connection?.disconnect()
        }
    }

    companion object {
        private const val PLATFORM = "android"
        private const val APP_VERSION = "3.98.0"

        private const val ERROR_SESSION_INVALID = 701
        private const val ERROR_XPRESS_EXPIRED = 702
        private const val ERROR_XPRESS_INVALID = 703
        private const val ERROR_WG_PSK_FAILED = 1310
        private const val ERROR_WG_KEY_LIMIT = 1313
        private const val ERROR_ACCOUNT_DISABLED = 1700

        private fun formEncode(vararg pairs: Pair<String, String>): String =
            pairs.joinToString("&") { (k, v) ->
                "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
            }
    }
}

private fun isSafeConfigToken(value: String): Boolean =
    value.isNotEmpty() && value.none { it.isWhitespace() || it == '\r' || it == '\n' }

private fun slugify(raw: String): String =
    raw.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

/** The country code Windscribe uses for [regionCode]: Tellyport says UK where ISO says GB. */
internal fun windscribeCountryCode(regionCode: String): String =
    regionCode.trim().uppercase().let { if (it == "UK") "GB" else it }

/** Stable city key for a Windscribe city (`gb-london`, `at-vienna`). */
fun windscribeLocationCode(countryCode: String, city: String): String =
    "${windscribeCountryCode(countryCode).lowercase()}-${slugify(city).ifEmpty { "city" }}"

/** Whether the Windscribe city [location] (`gb-london`) is in [regionCode]. */
fun isWindscribeCityIn(location: String, regionCode: String): Boolean =
    location.substringBefore('-').uppercase() == windscribeCountryCode(regionCode)
