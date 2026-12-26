package tv.tellyport.vpn

import com.mikelward.androidlog.safe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import tv.tellyport.data.NordVpnAccount
import tv.tellyport.log.TellyportLog
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.Locale

/** One of NordVPN's WireGuard (NordLynx) servers, as its public server list describes it. */
@Serializable
data class NordVpnRelay(
    val hostname: String,
    /** Normalized city code with its ISO country prefix (`gb-london`, `us-new-york`). */
    val location: String,
    val publicKey: String,
    val ipv4: String,
    /** Server load percentage reported by NordVPN (0..100); lower is less crowded. */
    val load: Int = 0,
    val active: Boolean = true,
    /** True when this server is a Dedicated IP assigned to the signed-in account. */
    val dedicated: Boolean = false,
    /** NordVPN server ID for a Dedicated IP relay, used to preserve cached entries on partial lookup failure. */
    val dedicatedServerId: Long? = null
)

/** A NordVPN city with WireGuard servers. */
@Serializable
data class NordVpnCity(
    val code: String,
    val city: String,
    val country: String,
    val countryCode: String,
    val latitude: Double = 0.0,
    val longitude: Double = 0.0
) {
    val shortName: String get() = city.substringBefore(',').trim()
}

/** NordVPN's WireGuard servers and cities, and when Tellyport downloaded them. */
@Serializable
data class NordVpnRelayList(
    val relays: List<NordVpnRelay> = emptyList(),
    val cities: List<NordVpnCity> = emptyList(),
    val fetchedAtEpochMs: Long = 0L,
    /** True when built with the standard-server filter; false on pre-fix cached lists so they refresh once. */
    val standardOnly: Boolean = false,
    /** False when one or more Dedicated IP lookups failed transiently, so the next check retries. */
    val dedicatedComplete: Boolean = true,
    /** The account's Dedicated IP server IDs this cached list was fetched for. */
    val dedicatedServerIds: List<Long> = emptyList()
) {
    fun city(code: String?): NordVpnCity? = cities.firstOrNull { it.code == code }

    /** The cities in [regionCode] that have a working standard server, biggest first by how many. */
    fun citiesIn(regionCode: String): List<NordVpnCity> {
        val iso = nordVpnCountryCode(regionCode)
        val counts = relays.filter { it.active && !it.dedicated }.groupingBy { it.location }.eachCount()
        return cities.filter { it.countryCode == iso && (counts[it.code] ?: 0) > 0 }
            .sortedByDescending { counts[it.code] ?: 0 }
    }

    /** Every standard server in [location]. */
    fun relaysIn(location: String?): List<NordVpnRelay> = relays.filter { it.location == location && !it.dedicated }

    /** Active Dedicated IP servers assigned to the signed-in account. */
    val dedicatedRelays: List<NordVpnRelay>
        get() = relays.filter { it.dedicated && it.active }

    /** Active Dedicated IP servers in [regionCode]. */
    fun dedicatedRelaysIn(regionCode: String): List<NordVpnRelay> =
        dedicatedRelays.filter { isNordVpnCityIn(it.location, regionCode) }

    /** The assigned Dedicated IP server with [hostname], or null if not present. */
    fun dedicatedRelay(hostname: String?): NordVpnRelay? =
        hostname?.trim()?.ifEmpty { null }?.let { target ->
            relays.firstOrNull { it.dedicated && it.hostname.equals(target, ignoreCase = true) }
        }

    /**
     * The standard servers to try for a city, best first: only working ones, [preferred] first
     * when it's still there, then lightly loaded servers shuffled before busier ones.
     */
    fun candidates(
        location: String?,
        preferred: String? = null,
        shuffle: (List<NordVpnRelay>) -> List<NordVpnRelay> = { it.shuffled() }
    ): List<NordVpnRelay> {
        val usable = relaysIn(location).filter { it.active }
        val first = usable.filter { it.hostname == preferred }
        val rest = usable - first.toSet()
        val (light, busy) = rest.partition { it.load < 50 }
        return first + shuffle(light) + shuffle(busy)
    }

    /** The city in [regionCode] nearest to a place. */
    fun nearestCity(regionCode: String, latitude: Double, longitude: Double): NordVpnCity? =
        citiesIn(regionCode).minByOrNull {
            val dLat = it.latitude - latitude
            val dLon = (it.longitude - longitude) * kotlin.math.cos(Math.toRadians(latitude))
            dLat * dLat + dLon * dLon
        }

    companion object {
        /** Caps stored relays per city so DataStore stays compact while keeping plenty of fallbacks. */
        const val DEFAULT_MAX_RELAYS_PER_CITY = 15

        private val streamJson = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }

        /** Parses a JSON string of NordVPN servers via [parse] streaming reader. */
        fun parse(
            body: String,
            fetchedAtEpochMs: Long,
            maxPerCity: Int = DEFAULT_MAX_RELAYS_PER_CITY,
            keepHostnames: Set<String> = emptySet()
        ): NordVpnRelayList = parse(
            inputStream = ByteArrayInputStream(body.toByteArray(Charsets.UTF_8)),
            fetchedAtEpochMs = fetchedAtEpochMs,
            maxPerCity = maxPerCity,
            keepHostnames = keepHostnames
        )

        /**
         * Stream-parses NordVPN's `/v1/servers` JSON array without buffering the full payload or
         * building an AST, keeping memory bounded on low-RAM TVs. Retains up to [maxPerCity]
         * lowest-load online WireGuard servers per city plus any online server in [keepHostnames]
         * so an active or last-working connection is not evicted on refresh.
         */
        @OptIn(ExperimentalSerializationApi::class)
        fun parse(
            inputStream: InputStream,
            fetchedAtEpochMs: Long,
            maxPerCity: Int = DEFAULT_MAX_RELAYS_PER_CITY,
            keepHostnames: Set<String> = emptySet()
        ): NordVpnRelayList {
            val limit = maxPerCity.coerceAtLeast(1)
            val cityMap = LinkedHashMap<String, NordVpnCity>()
            val topByCity = LinkedHashMap<String, MutableList<NordVpnRelay>>()
            val pinnedByCity = LinkedHashMap<String, MutableList<NordVpnRelay>>()

            for (wire in streamJson.decodeToSequence<NordVpnServerWire>(inputStream, DecodeSequenceMode.ARRAY_WRAPPED)) {
                val status = wire.status?.trim()
                if (!status.isNullOrEmpty() && !status.equals("online", ignoreCase = true)) continue
                if (wire.groups.none { it?.identifier == NORDVPN_STANDARD_GROUP }) continue
                val hostname = wire.hostname?.trim()?.ifEmpty { null } ?: continue
                val ipv4 = wire.station?.trim()?.ifEmpty { null } ?: continue
                val wgTech = wire.technologies.firstOrNull { it?.identifier == "wireguard_udp" } ?: continue
                val wgStatus = wgTech.pivot?.status?.trim()
                if (!wgStatus.isNullOrEmpty() && !wgStatus.equals("online", ignoreCase = true)) continue
                val publicKey = wgTech.metadata
                    .firstOrNull { it?.name == "public_key" }
                    ?.value?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.ifEmpty { null } }
                    ?: continue

                val loc = wire.locations.firstOrNull { it != null } ?: continue
                val country = loc.country ?: continue
                val countryCode = nordVpnCountryCode(country.code?.trim()?.ifEmpty { null } ?: continue)
                val countryName = country.name?.trim()?.ifEmpty { null } ?: countryCode
                val city = country.city ?: continue
                val cityName = city.name?.trim()?.ifEmpty { null } ?: continue
                val lat = city.latitude ?: loc.latitude ?: 0.0
                val lon = city.longitude ?: loc.longitude ?: 0.0

                val cityCode = nordVpnCityCode(countryCode, cityName)
                cityMap.putIfAbsent(
                    cityCode,
                    NordVpnCity(
                        code = cityCode,
                        city = cityName,
                        country = countryName,
                        countryCode = countryCode,
                        latitude = lat,
                        longitude = lon
                    )
                )
                val relay = NordVpnRelay(
                    hostname = hostname,
                    location = cityCode,
                    publicKey = publicKey,
                    ipv4 = ipv4,
                    load = wire.load,
                    active = true
                )
                if (hostname in keepHostnames) {
                    val pinned = pinnedByCity.getOrPut(cityCode) { mutableListOf() }
                    if (pinned.none { it.hostname == hostname }) pinned.add(relay)
                } else {
                    val bucket = topByCity.getOrPut(cityCode) { mutableListOf() }
                    if (bucket.size < limit) {
                        bucket.add(relay)
                    } else {
                        var worstIdx = 0
                        for (i in 1 until bucket.size) {
                            if (bucket[i].load > bucket[worstIdx].load) worstIdx = i
                        }
                        if (relay.load < bucket[worstIdx].load) {
                            bucket[worstIdx] = relay
                        }
                    }
                }
            }

            val relays = cityMap.keys.flatMap { cityCode ->
                val pinned = pinnedByCity[cityCode].orEmpty()
                val top = topByCity[cityCode].orEmpty().sortedBy { it.load }
                pinned + top
            }
            return NordVpnRelayList(
                relays = relays,
                cities = cityMap.values.toList(),
                fetchedAtEpochMs = fetchedAtEpochMs,
                standardOnly = true
            )
        }

        /** Parses a `/v1/servers?filters[servers.id]=<id>` response into Dedicated IP relays and their cities. */
        fun parseDedicated(body: String): Pair<List<NordVpnRelay>, List<NordVpnCity>> =
            parseDedicated(ByteArrayInputStream(body.toByteArray(Charsets.UTF_8)))

        /** Stream-parses `/v1/servers?filters[servers.id]=<id>` into Dedicated IP relays and their cities. */
        @OptIn(ExperimentalSerializationApi::class)
        fun parseDedicated(inputStream: InputStream): Pair<List<NordVpnRelay>, List<NordVpnCity>> {
            val relays = mutableListOf<NordVpnRelay>()
            val cities = LinkedHashMap<String, NordVpnCity>()
            for (wire in streamJson.decodeToSequence<NordVpnServerWire>(inputStream, DecodeSequenceMode.ARRAY_WRAPPED)) {
                val status = wire.status?.trim()
                if (!status.isNullOrEmpty() && !status.equals("online", ignoreCase = true)) continue
                val hostname = wire.hostname?.trim()?.ifEmpty { null } ?: continue
                val ipv4 = wire.station?.trim()?.ifEmpty { null } ?: continue
                val wgTech = wire.technologies.firstOrNull { it?.identifier == "wireguard_udp" } ?: continue
                val wgStatus = wgTech.pivot?.status?.trim()
                if (!wgStatus.isNullOrEmpty() && !wgStatus.equals("online", ignoreCase = true)) continue
                val publicKey = wgTech.metadata
                    .firstOrNull { it?.name == "public_key" }
                    ?.value?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.ifEmpty { null } }
                    ?: continue

                val loc = wire.locations.firstOrNull { it != null } ?: continue
                val country = loc.country ?: continue
                val countryCode = nordVpnCountryCode(country.code?.trim()?.ifEmpty { null } ?: continue)
                val countryName = country.name?.trim()?.ifEmpty { null } ?: countryCode
                val city = country.city ?: continue
                val cityName = city.name?.trim()?.ifEmpty { null } ?: continue
                val lat = city.latitude ?: loc.latitude ?: 0.0
                val lon = city.longitude ?: loc.longitude ?: 0.0

                val cityCode = nordVpnCityCode(countryCode, cityName)
                cities.putIfAbsent(
                    cityCode,
                    NordVpnCity(
                        code = cityCode,
                        city = cityName,
                        country = countryName,
                        countryCode = countryCode,
                        latitude = lat,
                        longitude = lon
                    )
                )
                relays += NordVpnRelay(
                    hostname = hostname,
                    location = cityCode,
                    publicKey = publicKey,
                    ipv4 = ipv4,
                    load = wire.load,
                    active = true,
                    dedicated = true
                )
            }
            return relays to cities.values.toList()
        }

        /**
         * Extracts active Dedicated IP server IDs from NordVPN's `/v1/users/services` response:
         * entries where `service.identifier == "dedicated_ip"` and `expires_at` (if present and
         * parseable) is not in the past.
         */
        fun parseDedicatedServerIds(
            body: String,
            nowEpochMs: Long = System.currentTimeMillis()
        ): List<Long> {
            val services = streamJson.decodeFromString<List<NordVpnUserServiceWire?>>(body)
            val ids = LinkedHashSet<Long>()
            for (entry in services) {
                if (entry?.service?.identifier != NORDVPN_DEDICATED_IP_SERVICE) continue
                val expiresAt = entry.expires_at?.trim()?.ifEmpty { null }
                if (expiresAt != null) {
                    val expiryMs = parseNordVpnTimestampMs(expiresAt)
                    if (expiryMs != null && expiryMs <= nowEpochMs) continue
                }
                for (server in entry.details?.servers.orEmpty()) {
                    val id = server?.id
                    if (id != null && id > 0L) ids.add(id)
                }
            }
            return ids.toList()
        }

        private fun parseNordVpnTimestampMs(raw: String): Long? = runCatching {
            val iso = if ('T' in raw) raw else raw.replace(' ', 'T')
            val withZone = if (iso.endsWith("Z") || iso.contains('+') || iso.indexOf('-', 10) >= 0) iso else "${iso}Z"
            java.time.Instant.parse(withZone).toEpochMilli()
        }.getOrNull()
    }
}

internal const val NORDVPN_STANDARD_GROUP = "legacy_standard"
internal const val NORDVPN_DEDICATED_IP_SERVICE = "dedicated_ip"

@Serializable
private data class NordVpnUserServiceWire(
    val service: NordVpnServiceIdentifierWire? = null,
    val expires_at: String? = null,
    val details: NordVpnServiceDetailsWire? = null
)

@Serializable
private data class NordVpnServiceIdentifierWire(
    val identifier: String? = null
)

@Serializable
private data class NordVpnServiceDetailsWire(
    val servers: List<NordVpnServiceServerWire?> = emptyList()
)

@Serializable
private data class NordVpnServiceServerWire(
    val id: Long? = null
)

@Serializable
private data class NordVpnServerWire(
    val hostname: String? = null,
    val station: String? = null,
    val status: String? = null,
    val load: Int = 0,
    val locations: List<NordVpnLocationWire?> = emptyList(),
    val groups: List<NordVpnGroupWire?> = emptyList(),
    val technologies: List<NordVpnTechWire?> = emptyList()
)

@Serializable
private data class NordVpnGroupWire(
    val identifier: String? = null
)

@Serializable
private data class NordVpnLocationWire(
    val latitude: Double? = null,
    val longitude: Double? = null,
    val country: NordVpnCountryWire? = null
)

@Serializable
private data class NordVpnCountryWire(
    val name: String? = null,
    val code: String? = null,
    val city: NordVpnCityWire? = null
)

@Serializable
private data class NordVpnCityWire(
    val name: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null
)

@Serializable
private data class NordVpnTechWire(
    val identifier: String? = null,
    val metadata: List<NordVpnMetaWire?> = emptyList(),
    val pivot: NordVpnTechPivotWire? = null
)

@Serializable
private data class NordVpnTechPivotWire(
    val status: String? = null
)

@Serializable
private data class NordVpnMetaWire(
    val name: String? = null,
    val value: JsonElement? = null
)

/** NordVPN's fixed WireGuard (NordLynx) tunnel address, DNS servers, and UDP port. */
const val NORDVPN_ADDRESS = "10.5.0.2/32"
const val NORDVPN_DNS = "103.86.96.100, 103.86.99.100"
const val NORDVPN_PORT = 51820

/** Builds a WireGuard config for [relay] using [account]'s NordLynx private key. */
fun nordVpnConfig(account: NordVpnAccount, relay: NordVpnRelay): String = buildString {
    appendLine("[Interface]")
    appendLine("PrivateKey = ${account.privateKey}")
    appendLine("Address = $NORDVPN_ADDRESS")
    appendLine("DNS = $NORDVPN_DNS")
    appendLine()
    appendLine("[Peer]")
    appendLine("PublicKey = ${relay.publicKey}")
    appendLine("AllowedIPs = 0.0.0.0/0, ::/0")
    appendLine("Endpoint = ${relay.ipv4}:$NORDVPN_PORT")
}

/** Normalizes a NordVPN Access Token (64-character hex string from the Nord Account dashboard). */
fun normalizeNordVpnToken(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.length !in 32..128) return null
    if (!trimmed.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
    return trimmed.lowercase(Locale.US)
}

internal fun nordVpnCountryCode(regionCode: String): String =
    regionCode.trim().uppercase(Locale.US).let { if (it == "UK") "GB" else it }

internal fun nordVpnCityCode(countryCode: String, cityName: String): String {
    val iso = nordVpnCountryCode(countryCode).lowercase(Locale.US)
    val slug = cityName.lowercase(Locale.US)
        .replace(Regex("[^a-z0-9]+"), "-")
        .trim('-')
        .ifEmpty { "city" }
    return "$iso-$slug"
}

/** True when [location] (`gb-london`) belongs to [regionCode] (`GB` or `UK`). */
fun isNordVpnCityIn(location: String, regionCode: String): Boolean =
    location.substringBefore('-').uppercase(Locale.US) == nordVpnCountryCode(regionCode)

/** Why signing in to NordVPN didn't work. */
enum class NordVpnSignInError {
    /** The access token was rejected by NordVPN. */
    INVALID_TOKEN,
    /** NordVPN couldn't be reached, or answered something Tellyport didn't expect. */
    UNAVAILABLE
}

sealed interface NordVpnSignIn {
    data class Done(
        val account: NordVpnAccount,
        /** True when `/v1/users/services` couldn't be read, so Dedicated IP assignments weren't verified. */
        val dedicatedDiscoveryFailed: Boolean = false
    ) : NordVpnSignIn
    data class Failed(val error: NordVpnSignInError) : NordVpnSignIn
}

/** What Tellyport asks of NordVPN, behind an interface for tests. */
interface NordVpnApi {
    /** NordVPN's current WireGuard server list (plus any assigned Dedicated IP servers), or null if it couldn't be fetched. */
    suspend fun fetchRelays(
        nowEpochMs: Long,
        keepHostnames: Set<String> = emptySet(),
        dedicatedServerIds: List<Long> = emptyList()
    ): NordVpnRelayList?

    /** Exchanges a NordVPN Access Token for the account's NordLynx WireGuard private key and any Dedicated IP server IDs. */
    suspend fun fetchCredentials(accessToken: String): NordVpnSignIn
}

/**
 * NordVPN's API at `api.nordvpn.com`: exchanges a user's Access Token for their NordLynx
 * WireGuard private key and active Dedicated IP server IDs, and stream-parses the public
 * WireGuard server list. Never logs the token, private key, or server IDs.
 */
class HttpNordVpnApi(
    private val baseUrl: String = "https://api.nordvpn.com",
    private val timeoutMs: Int = 15_000,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis
) : NordVpnApi {

    override suspend fun fetchRelays(
        nowEpochMs: Long,
        keepHostnames: Set<String>,
        dedicatedServerIds: List<Long>
    ): NordVpnRelayList? = withContext(ioDispatcher) {
        val path = "/v1/servers?limit=0" +
            "&filters%5Bservers_technologies%5D%5Bidentifier%5D=wireguard_udp" +
            "&filters%5Bservers_groups%5D%5Bidentifier%5D=$NORDVPN_STANDARD_GROUP"
        var connection: HttpURLConnection? = null
        val standardList = try {
            val conn = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
            connection = conn
            conn.requestMethod = "GET"
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            if (code !in 200..299) {
                TellyportLog.warning("nordvpn: The server list returned HTTP %s", safe(code))
                return@withContext null
            }
            conn.inputStream.buffered().use { stream ->
                NordVpnRelayList.parse(
                    inputStream = stream,
                    fetchedAtEpochMs = nowEpochMs,
                    keepHostnames = keepHostnames
                ).takeIf { it.relays.isNotEmpty() }
                    ?: run {
                        TellyportLog.warning("nordvpn: The server list had no WireGuard servers")
                        null
                    }
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "nordvpn: Couldn't read the server list")
            null
        } finally {
            connection?.disconnect()
        } ?: return@withContext null

        val uniqueIds = dedicatedServerIds.distinct().filter { it > 0L }
        if (uniqueIds.isEmpty()) return@withContext standardList

        val mergedRelays = standardList.relays.toMutableList()
        val seenDedicated = HashSet<String>()
        val cityMap = LinkedHashMap<String, NordVpnCity>()
        standardList.cities.forEach { cityMap[it.code] = it }
        var allDedicatedLookupsSucceeded = true

        for (id in uniqueIds) {
            val lookup = fetchDedicatedServer(id)
            if (lookup == null || lookup.first.isEmpty()) {
                allDedicatedLookupsSucceeded = false
                continue
            }
            val (dedRelays, dedCities) = lookup
            for (city in dedCities) cityMap.putIfAbsent(city.code, city)
            for (relay in dedRelays) {
                if (seenDedicated.add(relay.hostname.lowercase(Locale.US))) {
                    mergedRelays += relay.copy(dedicatedServerId = id)
                }
            }
        }
        if (seenDedicated.isNotEmpty()) {
            TellyportLog.event("nordvpn: Found %s dedicated IP server(s)", safe(seenDedicated.size))
        }
        standardList.copy(
            relays = mergedRelays,
            cities = cityMap.values.toList(),
            dedicatedComplete = allDedicatedLookupsSucceeded,
            dedicatedServerIds = uniqueIds
        )
    }

    private fun fetchDedicatedServer(serverId: Long): Pair<List<NordVpnRelay>, List<NordVpnCity>>? {
        val path = "/v1/servers?filters%5Bservers.id%5D=$serverId"
        var connection: HttpURLConnection? = null
        return try {
            val conn = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
            connection = conn
            conn.requestMethod = "GET"
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            if (code !in 200..299) {
                TellyportLog.warning("nordvpn: Dedicated IP server lookup returned HTTP %s", safe(code))
                return null
            }
            conn.inputStream.buffered().use { stream ->
                NordVpnRelayList.parseDedicated(stream)
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "nordvpn: Couldn't read a Dedicated IP server")
            null
        } finally {
            connection?.disconnect()
        }
    }

    override suspend fun fetchCredentials(accessToken: String): NordVpnSignIn = withContext(ioDispatcher) {
        val basicAuth = Base64.getEncoder().encodeToString("token:$accessToken".toByteArray(Charsets.UTF_8))
        val response = request(
            path = "/v1/users/services/credentials",
            authorization = "Basic $basicAuth"
        ) ?: return@withContext NordVpnSignIn.Failed(NordVpnSignInError.UNAVAILABLE)
        if (response.code == 401 || response.code == 403) {
            TellyportLog.warning("nordvpn: Signing in returned HTTP %s", safe(response.code))
            return@withContext NordVpnSignIn.Failed(NordVpnSignInError.INVALID_TOKEN)
        }
        if (response.code !in 200..299) {
            TellyportLog.warning("nordvpn: Signing in returned HTTP %s", safe(response.code))
            return@withContext NordVpnSignIn.Failed(NordVpnSignInError.UNAVAILABLE)
        }
        val privateKey = runCatching {
            Json.parseToJsonElement(response.body).jsonObject["nordlynx_private_key"]
                ?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { null }
        }.onFailure { TellyportLog.failure(it, "nordvpn: Couldn't read the credentials answer") }.getOrNull()
            ?: run {
                TellyportLog.warning("nordvpn: Credentials answer had no NordLynx private key")
                return@withContext NordVpnSignIn.Failed(NordVpnSignInError.UNAVAILABLE)
            }
        val dedicatedServerIds = fetchDedicatedServerIds(basicAuth)
        NordVpnSignIn.Done(
            account = NordVpnAccount(privateKey = privateKey, dedicatedServerIds = dedicatedServerIds.orEmpty()),
            dedicatedDiscoveryFailed = dedicatedServerIds == null
        )
    }

    /** Returns active Dedicated IP server IDs, or null if `/v1/users/services` couldn't be read. */
    private fun fetchDedicatedServerIds(basicAuth: String): List<Long>? {
        val response = request(path = "/v1/users/services", authorization = "Basic $basicAuth")
            ?: return null
        if (response.code !in 200..299) {
            TellyportLog.warning("nordvpn: Checking account services returned HTTP %s", safe(response.code))
            return null
        }
        return runCatching {
            NordVpnRelayList.parseDedicatedServerIds(response.body, nowEpochMs = now())
        }.onFailure {
            TellyportLog.failure(it, "nordvpn: Couldn't read account services")
        }.getOrNull()
    }

    private data class Response(val code: Int, val body: String)

    private fun request(path: String, authorization: String? = null): Response? {
        var connection: HttpURLConnection? = null
        return try {
            val conn = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
            connection = conn
            conn.requestMethod = "GET"
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("Accept", "application/json")
            if (authorization != null) conn.setRequestProperty("Authorization", authorization)
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            Response(code, body)
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "nordvpn: Request to %s failed", safe(path.substringBefore('?')))
            null
        } finally {
            connection?.disconnect()
        }
    }
}
