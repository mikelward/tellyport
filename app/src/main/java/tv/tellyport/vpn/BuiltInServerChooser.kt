package tv.tellyport.vpn

import com.mikelward.androidlog.safe
import tv.tellyport.data.MullvadDevice
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.WindscribeAccount
import tv.tellyport.data.WireGuardServer
import tv.tellyport.log.TellyportLog

/**
 * Picks the servers a Mullvad, Windscribe, or WireGuard profile tries, best first. A WireGuard
 * profile has its own list; a Mullvad or Windscribe one takes the working servers in its city
 * from the provider's list, downloading it when there's none yet or it's more than a day old.
 * Either way the server that worked last goes first, so a TV keeps to one that's good for it.
 */
class BuiltInServerChooser(
    private val mullvadDevice: suspend () -> MullvadDevice?,
    private val savedRelays: suspend () -> MullvadRelayList?,
    private val saveRelays: suspend (MullvadRelayList) -> Unit,
    private val lastServer: suspend (profileId: String) -> String?,
    private val api: MullvadApi,
    private val windscribeAccount: suspend () -> WindscribeAccount? = { null },
    private val savedWindscribeRelays: suspend () -> WindscribeRelayList? = { null },
    private val saveWindscribeRelays: suspend (WindscribeRelayList) -> Unit = {},
    private val windscribeApi: WindscribeApi? = null,
    private val now: () -> Long = System::currentTimeMillis,
    private val shuffle: (List<MullvadRelay>) -> List<MullvadRelay> = { it.shuffled() },
    private val shuffleWindscribe: (List<WindscribeRelay>) -> List<WindscribeRelay> = { it.shuffled() }
) {
    suspend fun serversFor(profile: RegionalProfile): BuiltInServers {
        val last = lastServer(profile.id)
        return when (profile.vpnBackend) {
            VpnBackend.WIREGUARD -> {
                val first = profile.servers.filter { it.name == last }
                BuiltInServers(first + (profile.servers - first.toSet()))
            }
            VpnBackend.MULLVAD -> mullvadServers(profile, last)
            VpnBackend.WINDSCRIBE -> windscribeServers(profile, last)
            else -> BuiltInServers(emptyList())
        }
    }

    private suspend fun mullvadServers(profile: RegionalProfile, last: String?): BuiltInServers {
        val device = mullvadDevice() ?: return BuiltInServers(emptyList(), "Sign in to Mullvad first, in Settings under VPN.")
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

    private suspend fun windscribeServers(profile: RegionalProfile, last: String?): BuiltInServers {
        val account = windscribeAccount()
            ?: return BuiltInServers(emptyList(), "Sign in to Windscribe first, in Settings under VPN.")
        val relays = windscribeRelays()
            ?: return BuiltInServers(emptyList(), "Couldn't get Windscribe's server list. Try again.")
        val location = profile.windscribeLocation?.takeIf { isWindscribeCityIn(it, profile.regionCode) }
            ?: return BuiltInServers(emptyList(), "Choose a Windscribe city for ${profile.name}: select Edit.")
        val candidates = relays.candidates(location, last, shuffleWindscribe)
        if (candidates.isEmpty()) {
            val where = relays.city(location)?.shortName ?: location
            return BuiltInServers(emptyList(), "Windscribe has no working servers in $where right now.")
        }
        return BuiltInServers(candidates.map { WireGuardServer(it.hostname, windscribeConfig(account, it)) })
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

    /** Windscribe's saved list while it's under a day old, else a new one, else the saved one. */
    suspend fun windscribeRelays(forceRefresh: Boolean = false): WindscribeRelayList? {
        val account = windscribeAccount() ?: return null
        val saved = savedWindscribeRelays()
        if (!forceRefresh && saved != null && now() - saved.fetchedAtEpochMs in 0 until RELAYS_MAX_AGE_MS) return saved
        val fresh = windscribeApi?.fetchRelays(account, now())
        if (fresh != null) {
            saveWindscribeRelays(fresh)
            TellyportLog.event("windscribe: Got %s servers", safe(fresh.relays.size))
            return fresh
        }
        return saved
    }

    companion object {
        const val RELAYS_MAX_AGE_MS = 24 * 60 * 60_000L
    }
}
