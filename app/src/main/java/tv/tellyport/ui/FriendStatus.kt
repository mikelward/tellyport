package tv.tellyport.ui

import tv.tellyport.data.Friend
import tv.tellyport.data.FriendCheck
import tv.tellyport.data.FriendConnection
import tv.tellyport.data.InviteState
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.vpn.TailscaleExitNode
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Where a friend is up to: what their connection did, or before there is one, their invitation. */
enum class FriendStatus {
    WORKING, ONLINE, OFFLINE, NOT_CONNECTING, NOT_USED, CONNECTION_GONE,
    NOT_INVITED, INVITED, SETTING_UP, CANT_SHARE
}

fun friendStatus(
    friend: Friend,
    check: FriendCheck?,
    profiles: List<RegionalProfile>,
    exitNodes: List<TailscaleExitNode>
): FriendStatus {
    val connection = friend.connection ?: return when (friend.state) {
        InviteState.NOT_INVITED -> FriendStatus.NOT_INVITED
        InviteState.INVITED -> FriendStatus.INVITED
        InviteState.SETTING_UP -> FriendStatus.SETTING_UP
        InviteState.CANT_SHARE -> FriendStatus.CANT_SHARE
    }
    val profile = profiles.firstOrNull { it.id == connection.profileId }
    if (profile == null || isGone(connection, profile)) return FriendStatus.CONNECTION_GONE
    val node = exitNodes.takeIf { profile.vpnBackend == VpnBackend.TAILSCALE_EMBEDDED }
        ?.firstOrNull { it.matchesIdentifier(connection.name) }
    val seen = check?.takeIf { it.connection == connection }
    return when {
        node?.online == false -> FriendStatus.OFFLINE
        // Tailscale knows better than an earlier failure.
        seen?.isFailing == true && node == null -> FriendStatus.NOT_CONNECTING
        seen != null && !seen.isFailing && seen.lastWorkedAtMillis > 0L -> FriendStatus.WORKING
        node != null -> FriendStatus.ONLINE
        else -> FriendStatus.NOT_USED
    }
}

/** A profile with no servers at all may only lack them on this device, where VPN configs don't sync. */
private fun isGone(connection: FriendConnection, profile: RegionalProfile): Boolean = when {
    profile.vpnBackend == VpnBackend.WIREGUARD ->
        profile.servers.isNotEmpty() && profile.servers.none { it.name == connection.name }
    profile.vpnBackend == VpnBackend.TAILSCALE_EMBEDDED -> profile.tunnelName?.trim() != connection.name
    else -> true
}

/** A profile's server or exit node, for the user to say whose it is. */
data class ConnectionChoice(val connection: FriendConnection, val profileName: String)

/** The connections [friend] could have: those no other friend has, and always the one they have. */
fun connectionChoices(friend: Friend, friends: List<Friend>, profiles: List<RegionalProfile>): List<ConnectionChoice> {
    val taken = friends.filter { it.id != friend.id }.mapNotNullTo(HashSet()) { it.connection }
    val choices = profiles.flatMap { profile ->
        val names = when {
            profile.vpnBackend == VpnBackend.WIREGUARD -> profile.servers.map { it.name }
            profile.vpnBackend == VpnBackend.TAILSCALE_EMBEDDED -> listOfNotNull(profile.tunnelName?.trim()?.ifEmpty { null })
            else -> emptyList()
        }
        names.map { ConnectionChoice(FriendConnection(profile.id, it), profile.name) }
    }.filter { it.connection !in taken }.distinctBy { it.connection }
    val current = friend.connection ?: return choices
    if (choices.any { it.connection == current }) return choices
    return listOf(ConnectionChoice(current, profiles.firstOrNull { it.id == current.profileId }?.name.orEmpty())) + choices
}

/** The profile to connect to test [connection] alone, or null when this device can't. */
fun testProfile(connection: FriendConnection, profiles: List<RegionalProfile>): RegionalProfile? {
    val profile = profiles.firstOrNull { it.id == connection.profileId } ?: return null
    return when {
        profile.vpnBackend == VpnBackend.WIREGUARD ->
            profile.servers.firstOrNull { it.name == connection.name }?.let { profile.copy(servers = listOf(it)) }
        profile.vpnBackend == VpnBackend.TAILSCALE_EMBEDDED -> profile.takeIf { it.tunnelName?.trim() == connection.name }
        else -> null
    }
}

/** Whole days from [thenMillis] to [nowMillis] on the calendar; never negative. */
fun daysBetween(thenMillis: Long, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): Int {
    val then = Instant.ofEpochMilli(thenMillis).atZone(zone).toLocalDate()
    val now = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    return ChronoUnit.DAYS.between(then, now).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
}
