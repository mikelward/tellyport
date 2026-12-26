package tv.tellyport.data

import kotlinx.serialization.Serializable
import java.util.UUID

/** How far a friend is with sharing their connection, as the user sets it. */
@Serializable
enum class InviteState { NOT_INVITED, INVITED, SETTING_UP, CANT_SHARE }

/**
 * One of the user's connections: [name] is a WireGuard server or a Tailscale exit node of the
 * profile [profileId]. The server's config isn't here, so this can sync without it.
 */
@Serializable
data class FriendConnection(val profileId: String, val name: String)

/** Someone who shares their home connection, or has been asked to. Never logged. */
@Serializable
data class Friend(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val place: String = "",
    val state: InviteState = InviteState.NOT_INVITED,
    /** When they were invited; 0 when they haven't been. */
    val invitedAtMillis: Long = 0L,
    val note: String = "",
    /** Their connection, once it's in Tellyport. */
    val connection: FriendConnection? = null
) {
    fun normalized(): Friend = copy(
        id = id.trim(),
        name = name.trim().take(MAX_NAME),
        place = place.trim().take(MAX_NAME),
        invitedAtMillis = invitedAtMillis.coerceAtLeast(0L),
        note = note.trim().take(MAX_NOTE),
        connection = connection?.takeIf { it.profileId.isNotBlank() && it.name.isNotBlank() }
    )

    companion object {
        const val MAX_NAME = 60
        const val MAX_NOTE = 300
    }
}

/**
 * How a friend's [connection] did when a device last used it. Kept apart from [Friend], so a TV
 * recording a result never overwrites a note edited on a phone. Never logged.
 */
@Serializable
data class FriendCheck(
    val connection: FriendConnection,
    val lastWorkedAtMillis: Long = 0L,
    val lastFailedAtMillis: Long = 0L,
    /** The first failure since it last worked; 0 when it isn't failing. */
    val failingSinceMillis: Long = 0L,
    /** Where it came out: a city, if the lookup said, and a country code. */
    val city: String? = null,
    val countryCode: String? = null
) {
    val isFailing: Boolean get() = failingSinceMillis > 0L

    /** With one more use: it [worked] at [atMillis], coming out in [city] if that's known. */
    fun with(worked: Boolean, atMillis: Long, city: String? = null, countryCode: String? = null): FriendCheck =
        if (worked) {
            copy(
                lastWorkedAtMillis = maxOf(lastWorkedAtMillis, atMillis),
                failingSinceMillis = 0L,
                // A country with no city is a new answer; neither is no answer, so keep the last.
                city = if (countryCode != null) city else this.city,
                countryCode = countryCode ?: this.countryCode
            )
        } else {
            copy(
                lastFailedAtMillis = maxOf(lastFailedAtMillis, atMillis),
                failingSinceMillis = if (isFailing) failingSinceMillis else atMillis
            )
        }

    /** Whether [next] says anything the user would notice, to save a sync for each app opened. */
    fun isWorthSaving(next: FriendCheck): Boolean =
        isFailing != next.isFailing ||
            city != next.city ||
            countryCode != next.countryCode ||
            next.lastWorkedAtMillis - lastWorkedAtMillis >= SAVE_INTERVAL_MILLIS ||
            next.lastFailedAtMillis - lastFailedAtMillis >= SAVE_INTERVAL_MILLIS

    companion object {
        private const val SAVE_INTERVAL_MILLIS = 60 * 60 * 1000L

        /** What two devices saw of the same connection. */
        fun merge(a: FriendCheck, b: FriendCheck): FriendCheck {
            val newer = if (a.lastWorkedAtMillis > b.lastWorkedAtMillis) a else b
            val worked = newer.lastWorkedAtMillis
            val failed = maxOf(a.lastFailedAtMillis, b.lastFailedAtMillis)
            val since = listOf(a.failingSinceMillis, b.failingSinceMillis).filter { it > worked }.minOrNull()
                ?: if (failed > worked) failed else 0L
            return newer.copy(lastFailedAtMillis = failed, failingSinceMillis = since)
        }
    }
}

/** [checks] by friend, less any for a friend who's gone or a connection that isn't theirs now. */
fun checksOf(friends: List<Friend>, checks: Map<String, FriendCheck>): Map<String, FriendCheck> =
    friends.mapNotNull { friend ->
        checks[friend.id]?.takeIf { it.connection == friend.connection }?.let { friend.id to it }
    }.toMap()

/**
 * Whether Tellyport picks the server or exit node itself, so it knows whose connection was used. With
 * the Tailscale app, the exit node is chosen there and a profile's is only a note.
 */
val VpnBackend.knowsWhoseConnection: Boolean
    get() = this == VpnBackend.WIREGUARD || this == VpnBackend.TAILSCALE_EMBEDDED

/** What one device's list and another's know of the same [friends]' connections. */
fun mergeChecks(
    friends: List<Friend>,
    a: Map<String, FriendCheck>,
    b: Map<String, FriendCheck>
): Map<String, FriendCheck> {
    val left = checksOf(friends, a)
    val right = checksOf(friends, b)
    return friends.mapNotNull { friend ->
        val l = left[friend.id]
        val r = right[friend.id]
        val merged = if (l != null && r != null) FriendCheck.merge(l, r) else l ?: r
        merged?.let { friend.id to it }
    }.toMap()
}
