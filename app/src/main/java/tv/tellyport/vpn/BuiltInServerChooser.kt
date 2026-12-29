package tv.tellyport.vpn

import com.mikelward.androidlog.safe
import tv.tellyport.data.MullvadDevice
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.WireGuardServer
import tv.tellyport.log.TellyportLog

/**
 * Picks the servers a Mullvad or WireGuard profile tries, best first. A WireGuard profile has its
 * own list; a Mullvad one takes the working servers in its city from Mullvad's list, downloading it
 * when there's none yet or it's more than a day old. Either way the server that worked last goes
 * first, so a TV keeps to one that's good for it.
 */
class BuiltInServerChooser(
    private val mullvadDevice: suspend () -> MullvadDevice?,
    private val savedRelays: suspend () -> MullvadRelayList?,
    private val saveRelays: suspend (MullvadRelayList) -> Unit,
    private val lastServer: suspend (profileId: String) -> String?,
    private val api: MullvadApi,
    private val nordVpnAccount: suspend () -> tv.tellyport.data.NordVpnAccount? = { null },
    private val savedNordVpnRelays: suspend () -> NordVpnRelayList? = { null },
    private val saveNordVpnRelays: suspend (NordVpnRelayList) -> Unit = {},
    private val nordVpnApi: NordVpnApi = HttpNordVpnApi(),
    private val allLastServers: suspend () -> Set<String> = { emptySet() },
    private val serverRatings: suspend () -> Map<String, tv.tellyport.data.ServerRating> = { emptyMap() },
    private val now: () -> Long = System::currentTimeMillis,
    private val shuffle: (List<MullvadRelay>) -> List<MullvadRelay> = { it.shuffled() },
    private val shuffleNordVpn: (List<NordVpnRelay>) -> List<NordVpnRelay> = { it.shuffled() }
) {
    suspend fun serversFor(profile: RegionalProfile): BuiltInServers {
        val last = lastServer(profile.id)
        val ratings = serverRatings()
        val raw = when (profile.vpnBackend) {
            VpnBackend.WIREGUARD -> {
                val first = profile.servers.filter { it.name == last }
                BuiltInServers(first + (profile.servers - first.toSet()))
            }
            VpnBackend.MULLVAD -> mullvadServers(profile, last)
            VpnBackend.NORDVPN -> nordVpnServers(profile, last)
            else -> BuiltInServers(emptyList())
        }
        if (raw.servers.isEmpty() || ratings.isEmpty()) return raw
        val (chosen, skipped) = orderByRating(profile, raw.servers, last, ratings)
        return raw.copy(servers = chosen, skippedServers = skipped)
    }

    /**
     * Orders [servers] by user rating: GOOD first, then unmarked, skipping BAD whenever any
     * non-BAD server exists in the candidate list (so a user is never trapped if every server
     * in a city is marked BAD). Preserves [last] first within its tier, and returns any skipped
     * BAD servers separately so the coordinator can still fall back to a running server if
     * none of the alternatives answer.
     */
    private fun orderByRating(
        profile: RegionalProfile,
        servers: List<WireGuardServer>,
        last: String?,
        ratings: Map<String, tv.tellyport.data.ServerRating>
    ): Pair<List<WireGuardServer>, List<WireGuardServer>> {
        fun List<WireGuardServer>.lastFirst(): List<WireGuardServer> {
            if (last == null) return this
            val preferred = filter { it.name == last }
            return if (preferred.isEmpty()) this else preferred + filterNot { it.name == last }
        }
        val good = mutableListOf<WireGuardServer>()
        val neutral = mutableListOf<WireGuardServer>()
        val bad = mutableListOf<WireGuardServer>()
        for (server in servers) {
            val key = tv.tellyport.data.serverRatingKey(profile.vpnBackend, profile.id, server.name)
            when (ratings[key]) {
                tv.tellyport.data.ServerRating.GOOD -> good += server
                tv.tellyport.data.ServerRating.BAD -> bad += server
                null -> neutral += server
            }
        }
        val usable = good.lastFirst() + neutral.lastFirst()
        val orderedBad = bad.lastFirst()
        return if (usable.isNotEmpty()) {
            usable to orderedBad
        } else {
            orderedBad to emptyList()
        }
    }

    private suspend fun mullvadServers(profile: RegionalProfile, last: String?): BuiltInServers {
        val device = mullvadDevice() ?: return BuiltInServers(emptyList(), "Sign in to Mullvad first, in Settings under VPN accounts.")
        val relays = relays() ?: return BuiltInServers(emptyList(), "Couldn't get Mullvad's server list. Try again.")
        // A city left over from before the profile moved country would open its apps in the wrong one.
        val location = profile.mullvadLocation?.takeIf { isMullvadCityIn(it, profile.regionCode) }
            ?: return BuiltInServers(emptyList(), "Choose a Mullvad city for ${profile.name}: select Edit.")
        val candidates = relays.candidates(location, profile.mullvadProvider, last, shuffle)
        if (candidates.isEmpty()) {
            val where = relays.city(location)?.shortName ?: location
            val whose = profile.mullvadProvider?.let { " from $it" }.orEmpty()
            return BuiltInServers(emptyList(), "Mullvad has no working servers$whose in $where right now.")
        }
        return BuiltInServers(candidates.map { WireGuardServer(it.hostname, mullvadConfig(device, it)) })
    }

    private suspend fun nordVpnServers(profile: RegionalProfile, last: String?): BuiltInServers {
        val account = nordVpnAccount() ?: return BuiltInServers(emptyList(), "Sign in to NordVPN first, in Settings under VPN accounts.")
        val relays = nordVpnRelays() ?: return BuiltInServers(emptyList(), "Couldn't get NordVPN's server list. Try again.")
        val dedicatedHostname = profile.nordVpnDedicatedServer?.trim()?.ifEmpty { null }
        if (dedicatedHostname != null) {
            val dedicated = relays.dedicatedRelay(dedicatedHostname)
                ?.takeIf { it.active && isNordVpnCityIn(it.location, profile.regionCode) }
                ?: return BuiltInServers(
                    emptyList(),
                    "That NordVPN Dedicated IP isn't available for ${profile.name}. Choose another in Edit."
                )
            return BuiltInServers(listOf(WireGuardServer(dedicated.hostname, nordVpnConfig(account, dedicated))))
        }
        val location = profile.nordVpnLocation?.takeIf { isNordVpnCityIn(it, profile.regionCode) }
            ?: return BuiltInServers(emptyList(), "Choose a NordVPN city for ${profile.name}: select Edit.")
        val candidates = relays.candidates(location, last, shuffleNordVpn)
        if (candidates.isEmpty()) {
            val where = relays.city(location)?.shortName ?: location
            return BuiltInServers(emptyList(), "NordVPN has no working servers in $where right now.")
        }
        return BuiltInServers(candidates.map { WireGuardServer(it.hostname, nordVpnConfig(account, it)) })
    }

    /** The saved list while it's under a day old, else a new one, else the saved one however old. */
    suspend fun relays(forceRefresh: Boolean = false): MullvadRelayList? {
        val saved = savedRelays()
        if (!forceRefresh && saved != null && now() - saved.fetchedAtEpochMs in 0 until RELAYS_MAX_AGE_MS) return saved
        val fresh = api.fetchRelays(now())
        if (fresh != null) {
            saveRelays(fresh)
            TellyportLog.event("mullvad: Got %s servers", safe(fresh.relays.size))
            return fresh
        }
        return saved
    }

    /** The saved NordVPN list while it's fresh (24h when complete, 15m when a Dedicated IP lookup failed) and matches the account's Dedicated IP IDs, else a new one, else the saved one however old. */
    suspend fun nordVpnRelays(forceRefresh: Boolean = false): NordVpnRelayList? {
        val dedicatedIds = nordVpnAccount()?.dedicatedServerIds.orEmpty().distinct().filter { it > 0L }
        val saved = savedNordVpnRelays()
        if (!forceRefresh && saved != null && saved.standardOnly &&
            saved.dedicatedServerIds.toSet() == dedicatedIds.toSet()
        ) {
            val maxAgeMs = if (saved.dedicatedComplete) RELAYS_MAX_AGE_MS else INCOMPLETE_RELAYS_MAX_AGE_MS
            if (now() - saved.fetchedAtEpochMs in 0 until maxAgeMs) return saved
        }
        val goodNordHostnames = serverRatings()
            .filterValues { it == tv.tellyport.data.ServerRating.GOOD }
            .keys
            .mapNotNull { key ->
                val prefix = "vpn:${VpnBackend.NORDVPN.name}:"
                if (key.startsWith(prefix)) key.removePrefix(prefix).ifEmpty { null } else null
            }
            .toSet()
        val fresh = nordVpnApi.fetchRelays(
            now(),
            keepHostnames = allLastServers() + goodNordHostnames,
            dedicatedServerIds = dedicatedIds
        )
        if (fresh != null) {
            val merged = if (!fresh.dedicatedComplete && saved != null && dedicatedIds.isNotEmpty()) {
                preserveMissingDedicatedRelays(fresh, saved, dedicatedIds.toSet())
            } else {
                fresh
            }
            saveNordVpnRelays(merged)
            TellyportLog.event("nordvpn: Got %s servers", safe(merged.relays.size))
            return merged
        }
        return saved
    }

    private fun preserveMissingDedicatedRelays(
        fresh: NordVpnRelayList,
        saved: NordVpnRelayList,
        assignedIds: Set<Long>
    ): NordVpnRelayList {
        val freshHostnames = fresh.dedicatedRelays.mapTo(HashSet()) { it.hostname.lowercase(java.util.Locale.US) }
        val freshIds = fresh.dedicatedRelays.mapNotNullTo(HashSet()) { it.dedicatedServerId }
        val preserved = saved.dedicatedRelays.filter { relay ->
            val key = relay.hostname.lowercase(java.util.Locale.US)
            if (key in freshHostnames) return@filter false
            val id = relay.dedicatedServerId
            id == null || (id in assignedIds && id !in freshIds)
        }
        if (preserved.isEmpty()) return fresh
        val cityMap = LinkedHashMap<String, NordVpnCity>()
        fresh.cities.forEach { cityMap[it.code] = it }
        for (relay in preserved) {
            saved.city(relay.location)?.let { cityMap.putIfAbsent(it.code, it) }
        }
        return fresh.copy(relays = fresh.relays + preserved, cities = cityMap.values.toList())
    }

    companion object {
        const val RELAYS_MAX_AGE_MS = 24 * 60 * 60_000L
        const val INCOMPLETE_RELAYS_MAX_AGE_MS = 15 * 60_000L
    }
}
