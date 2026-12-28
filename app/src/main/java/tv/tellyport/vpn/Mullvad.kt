package tv.tellyport.vpn

import com.mikelward.androidlog.safe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.buildJsonObject
import tv.tellyport.data.MullvadDevice
import tv.tellyport.log.TellyportLog
import java.net.HttpURLConnection
import java.net.URL

/** One of Mullvad's WireGuard servers, as its public server list describes it. */
@Serializable
data class MullvadRelay(
    val hostname: String,
    /** Mullvad's city code with its country's (`us-nyc`). */
    val location: String,
    val provider: String,
    val publicKey: String,
    val ipv4: String,
    val active: Boolean = true,
    /** Mullvad's own preference when picking servers; 1 means it's steering people away. */
    val weight: Int = 100,
    /** Whether Mullvad owns the machine, rather than renting it. */
    val owned: Boolean = false
)

/** A Mullvad city. */
@Serializable
data class MullvadCity(
    val code: String,
    val city: String,
    val country: String,
    val latitude: Double = 0.0,
    val longitude: Double = 0.0
) {
    /** The ISO country code, upper case, from the code's first part (`us-nyc` is US). */
    val countryCode: String get() = code.substringBefore('-').uppercase()

    /** The city without the state Mullvad adds for US cities: "New York", not "New York, NY". */
    val shortName: String get() = city.substringBefore(',').trim()
}

/** Mullvad's WireGuard servers and cities, and when Tellyport downloaded them. */
@Serializable
data class MullvadRelayList(
    val relays: List<MullvadRelay> = emptyList(),
    val cities: List<MullvadCity> = emptyList(),
    val fetchedAtEpochMs: Long = 0L
) {
    fun city(code: String?): MullvadCity? = cities.firstOrNull { it.code == code }

    /** The cities in [regionCode] that have a working server, biggest first by how many. */
    fun citiesIn(regionCode: String): List<MullvadCity> {
        val iso = mullvadCountryCode(regionCode)
        val counts = relays.filter { it.active }.groupingBy { it.location }.eachCount()
        return cities.filter { it.countryCode == iso && (counts[it.code] ?: 0) > 0 }
            .sortedByDescending { counts[it.code] ?: 0 }
    }

    /** Every server in [location], up or not. */
    fun relaysIn(location: String?): List<MullvadRelay> = relays.filter { it.location == location }

    /** The providers with working servers in [location], most first. */
    fun providersIn(location: String?): List<String> = relaysIn(location)
        .filter { it.active && it.provider.isNotBlank() }
        .groupingBy { it.provider }.eachCount()
        .entries.sortedByDescending { it.value }.map { it.key }

    /**
     * The servers to try for a city, best first: only working ones, only [provider]'s if given,
     * [preferred] first when it's still there, then those Mullvad prefers, in [shuffle]'s order so
     * that not every TV picks the same one.
     */
    fun candidates(
        location: String?,
        provider: String?,
        preferred: String? = null,
        shuffle: (List<MullvadRelay>) -> List<MullvadRelay> = { it.shuffled() }
    ): List<MullvadRelay> {
        val usable = relaysIn(location).filter { it.active }
            .filter { provider == null || it.provider.equals(provider, ignoreCase = true) }
        val first = usable.filter { it.hostname == preferred }
        val rest = usable - first.toSet()
        val (favored, steeredAway) = rest.partition { it.weight > 1 }
        return first + shuffle(favored) + shuffle(steeredAway)
    }

    /** The city in [regionCode] nearest to a place, for a profile made before it chose one. */
    fun nearestCity(regionCode: String, latitude: Double, longitude: Double): MullvadCity? =
        citiesIn(regionCode).minByOrNull {
            val dLat = it.latitude - latitude
            val dLon = (it.longitude - longitude) * kotlin.math.cos(Math.toRadians(latitude))
            dLat * dLat + dLon * dLon
        }

    companion object {
        /**
         * Reads Mullvad's app server list (`/app/v1/relays`). Servers that aren't WireGuard, or
         * that are missing what a config needs, are left out.
         */
        fun parse(body: String, fetchedAtEpochMs: Long): MullvadRelayList {
            val root = Json.parseToJsonElement(body).jsonObject
            val cities = root["locations"]?.jsonObject.orEmpty().mapNotNull { (code, value) ->
                val place = value as? JsonObject ?: return@mapNotNull null
                MullvadCity(
                    code = code,
                    city = place.string("city") ?: return@mapNotNull null,
                    country = place.string("country") ?: "",
                    latitude = place["latitude"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: 0.0,
                    longitude = place["longitude"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: 0.0
                )
            }
            val relays = root["wireguard"]?.jsonObject?.get("relays")?.jsonArray.orEmpty().mapNotNull { element ->
                val relay = element as? JsonObject ?: return@mapNotNull null
                MullvadRelay(
                    hostname = relay.string("hostname") ?: return@mapNotNull null,
                    location = relay.string("location") ?: return@mapNotNull null,
                    provider = relay.string("provider") ?: "",
                    publicKey = relay.string("public_key") ?: return@mapNotNull null,
                    ipv4 = relay.string("ipv4_addr_in") ?: return@mapNotNull null,
                    active = relay["active"]?.jsonPrimitive?.booleanOrNull ?: true,
                    weight = relay["weight"]?.jsonPrimitive?.intOrNull ?: 100,
                    owned = relay["owned"]?.jsonPrimitive?.booleanOrNull ?: false
                )
            }
            return MullvadRelayList(relays, cities, fetchedAtEpochMs)
        }

        private fun JsonObject.string(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { null }
    }
}

/** A WireGuard config for [relay], from this device's key and the addresses Mullvad gave it. */
fun mullvadConfig(device: MullvadDevice, relay: MullvadRelay): String = buildString {
    appendLine("[Interface]")
    appendLine("PrivateKey = ${device.privateKey}")
    appendLine("Address = " + listOfNotNull(device.ipv4Address, device.ipv6Address?.takeIf { it.isNotBlank() }).joinToString(", "))
    appendLine("DNS = $MULLVAD_DNS")
    appendLine()
    appendLine("[Peer]")
    appendLine("PublicKey = ${relay.publicKey}")
    appendLine("AllowedIPs = 0.0.0.0/0, ::/0")
    appendLine("Endpoint = ${relay.ipv4}:$MULLVAD_PORT")
}

/**
 * [raw] as a Mullvad account number, spaces and dashes left out, or null when it isn't one: 16
 * digits, as Mullvad shows it in groups of four.
 */
fun normalizeMullvadAccount(raw: String): String? =
    raw.filterNot { it.isWhitespace() || it == '-' }.takeIf { it.length == 16 && it.all(Char::isDigit) }

/** Mullvad's DNS inside the tunnel. */
const val MULLVAD_DNS = "10.64.0.1"
const val MULLVAD_PORT = 51820

/** Why signing in to Mullvad didn't work. */
enum class MullvadSignInError {
    /** No account has that number. */
    INVALID_ACCOUNT,
    /** The account already has its five devices. */
    TOO_MANY_DEVICES,
    /** Mullvad couldn't be reached, or answered something Tellyport didn't expect. */
    UNAVAILABLE;

    /** True when retrying automatically with the same account won't succeed until the user changes something. */
    val isPermanent: Boolean
        get() = this == INVALID_ACCOUNT || this == TOO_MANY_DEVICES
}

sealed interface MullvadSignIn {
    data class Done(val device: MullvadDevice) : MullvadSignIn
    data class Failed(val error: MullvadSignInError) : MullvadSignIn
}

/** What Tellyport asks of Mullvad, behind an interface for tests. */
interface MullvadApi {
    /** Mullvad's current server list, or null if it couldn't be fetched. */
    suspend fun fetchRelays(nowEpochMs: Long): MullvadRelayList?

    /** Registers [publicKey] as a device on [accountNumber]. */
    suspend fun addDevice(accountNumber: String, publicKey: String, privateKey: String): MullvadSignIn

    /** Removes [device] from its account, so it frees one of the five. True if it's gone. */
    suspend fun removeDevice(device: MullvadDevice): Boolean
}

/**
 * Mullvad's API at api.mullvad.net: the public server list, and the two calls its own app makes to
 * add and remove a device. Only the account number and the device's public key are sent; the
 * private key never leaves the device. Nothing it sends or gets back is logged beyond HTTP status.
 */
class HttpMullvadApi(
    private val baseUrl: String = "https://api.mullvad.net",
    private val timeoutMs: Int = 15_000,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : MullvadApi {

    override suspend fun fetchRelays(nowEpochMs: Long): MullvadRelayList? = withContext(ioDispatcher) {
        val response = request("GET", "/app/v1/relays") ?: return@withContext null
        if (response.code !in 200..299) {
            TellyportLog.warning("mullvad: The server list returned HTTP %s", safe(response.code))
            return@withContext null
        }
        try {
            MullvadRelayList.parse(response.body, nowEpochMs).takeIf { it.relays.isNotEmpty() }
                ?: run {
                    TellyportLog.warning("mullvad: The server list had no WireGuard servers")
                    null
                }
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "mullvad: Couldn't read the server list")
            null
        }
    }

    override suspend fun addDevice(accountNumber: String, publicKey: String, privateKey: String): MullvadSignIn =
        withContext(ioDispatcher) {
            val tokenResponse = request(
                "POST", "/auth/v1/token",
                buildJsonObject { put("account_number", accountNumber) }.toString()
            ) ?: return@withContext MullvadSignIn.Failed(MullvadSignInError.UNAVAILABLE)
            if (tokenResponse.code !in 200..299) {
                TellyportLog.warning("mullvad: Signing in returned HTTP %s", safe(tokenResponse.code))
                return@withContext MullvadSignIn.Failed(errorFor(tokenResponse))
            }
            val token = runCatching {
                Json.parseToJsonElement(tokenResponse.body).jsonObject["access_token"]?.jsonPrimitive?.contentOrNull
            }.onFailure { TellyportLog.failure(it, "mullvad: Couldn't read the sign-in answer") }.getOrNull()
                ?: run {
                    TellyportLog.warning("mullvad: Signing in gave no token")
                    return@withContext MullvadSignIn.Failed(MullvadSignInError.UNAVAILABLE)
                }
            val deviceResponse = request(
                "POST", "/accounts/v1/devices",
                buildJsonObject {
                    put("pubkey", publicKey)
                    put("hijack_dns", false)
                }.toString(),
                bearer = token
            ) ?: return@withContext MullvadSignIn.Failed(MullvadSignInError.UNAVAILABLE)
            if (deviceResponse.code !in 200..299) {
                TellyportLog.warning("mullvad: Adding the device returned HTTP %s", safe(deviceResponse.code))
                return@withContext MullvadSignIn.Failed(errorFor(deviceResponse))
            }
            try {
                val device = Json.parseToJsonElement(deviceResponse.body).jsonObject
                MullvadSignIn.Done(
                    MullvadDevice(
                        accountNumber = accountNumber,
                        deviceId = device["id"]!!.jsonPrimitive.content,
                        deviceName = device["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        privateKey = privateKey,
                        ipv4Address = device["ipv4_address"]!!.jsonPrimitive.content,
                        ipv6Address = device["ipv6_address"]?.jsonPrimitive?.contentOrNull
                    )
                )
            } catch (ex: Exception) {
                TellyportLog.failure(ex, "mullvad: Couldn't read the new device")
                MullvadSignIn.Failed(MullvadSignInError.UNAVAILABLE)
            }
        }

    override suspend fun removeDevice(device: MullvadDevice): Boolean = withContext(ioDispatcher) {
        val token = request(
            "POST", "/auth/v1/token",
            buildJsonObject { put("account_number", device.accountNumber) }.toString()
        )?.takeIf { it.code in 200..299 }?.let { response ->
            try {
                Json.parseToJsonElement(response.body).jsonObject["access_token"]?.jsonPrimitive?.contentOrNull
                    .also { if (it == null) TellyportLog.warning("mullvad: Sign-in for removing the device gave no token") }
            } catch (ex: Exception) {
                // The body holds the token, so only the exception's type and stack are logged.
                TellyportLog.failure(ex, "mullvad: Couldn't read the sign-in for removing the device")
                null
            }
        } ?: return@withContext false
        val response = request("DELETE", "/accounts/v1/devices/${device.deviceId}", bearer = token)
            ?: return@withContext false
        // Already gone counts as removed.
        (response.code in 200..299 || response.code == 404).also { removed ->
            if (!removed) TellyportLog.warning("mullvad: Removing the device returned HTTP %s", safe(response.code))
        }
    }

    private fun errorFor(response: Response): MullvadSignInError {
        val code = try {
            Json.parseToJsonElement(response.body).jsonObject["code"]?.jsonPrimitive?.contentOrNull
        } catch (ex: Exception) {
            // Not Mullvad's JSON error (a proxy's page, say): the HTTP status decides below.
            TellyportLog.failure(ex, "mullvad: Couldn't read an error from HTTP %s", safe(response.code))
            null
        }
        return when (code) {
            "INVALID_ACCOUNT" -> MullvadSignInError.INVALID_ACCOUNT
            "MAX_DEVICES_REACHED" -> MullvadSignInError.TOO_MANY_DEVICES
            else -> if (response.code == 401 || response.code == 404) {
                MullvadSignInError.INVALID_ACCOUNT
            } else {
                MullvadSignInError.UNAVAILABLE
            }
        }
    }

    private class Response(val code: Int, val body: String)

    private fun request(method: String, path: String, json: String? = null, bearer: String? = null): Response? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                bearer?.let { setRequestProperty("Authorization", "Bearer $it") }
                if (json != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            Response(code, stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty())
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            // The exception's message can quote the URL, which holds no secret here, but stays out anyway.
            TellyportLog.failure(ex, "mullvad: Request failed")
            null
        } finally {
            connection?.disconnect()
        }
    }
}

/** The country code Mullvad uses for [regionCode]: Tellyport says UK where Mullvad says GB. */
internal fun mullvadCountryCode(regionCode: String): String =
    regionCode.trim().uppercase().let { if (it == "UK") "GB" else it }

/** Whether the Mullvad city [location] (`gb-lon`) is in [regionCode]. */
fun isMullvadCityIn(location: String, regionCode: String): Boolean =
    location.substringBefore('-').uppercase() == mullvadCountryCode(regionCode)
