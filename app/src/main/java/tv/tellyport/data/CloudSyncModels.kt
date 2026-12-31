package tv.tellyport.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import tv.tellyport.log.TellyportLog
import tv.tellyport.vpn.normalizeMullvadAccount

/** The signed-in Google/Firebase account used for cloud sync. */
data class SyncUser(val uid: String, val email: String?)

/** Outcome of an interactive Sign in with Google attempt. */
sealed interface SyncSignInResult {
    data object Success : SyncSignInResult
    data object Canceled : SyncSignInResult
    data object Refused : SyncSignInResult
    data object NoAccount : SyncSignInResult
    data object Unavailable : SyncSignInResult
    data object Failed : SyncSignInResult
}

/** Outcome of deleting synced cloud data and the Firebase sync account. */
sealed interface SyncAccountDeleteResult {
    data object Success : SyncAccountDeleteResult
    data object ReauthRequired : SyncAccountDeleteResult
    data object Unavailable : SyncAccountDeleteResult
    data object Failed : SyncAccountDeleteResult
}

/** Current cloud sync status shown in Settings. */
sealed interface SyncStatus {
    data object Idle : SyncStatus
    data object Syncing : SyncStatus
    data class Synced(val atMillis: Long) : SyncStatus
    data object Failed : SyncStatus
}

/** What would fill in the VPN sign-ins that this device's profiles lack: its own switch, or another device's sync. */
enum class VpnSyncGap {
    TURN_ON_HERE,
    OTHER_DEVICE;

    companion object {
        /** Null when no profile lacks a WireGuard config or a Mullvad or NordVPN sign-in that sync could bring. */
        fun of(store: ProfileStore): VpnSyncGap? {
            // An account that did arrive isn't a sync gap: registering this device failed, which says so itself.
            val lacksMullvad = store.mullvad == null &&
                (!store.syncVpnSecrets || store.syncedMullvadAccountNumber.isNullOrBlank())
            val missing = store.profiles.any { profile ->
                when (profile.vpnBackend) {
                    VpnBackend.WIREGUARD -> profile.servers.isEmpty()
                    VpnBackend.MULLVAD -> lacksMullvad
                    VpnBackend.NORDVPN -> store.nordVpn == null
                    else -> false
                }
            }
            return when {
                !missing -> null
                store.syncVpnSecrets -> OTHER_DEVICE
                else -> TURN_ON_HERE
            }
        }
    }
}

/**
 * Secret-free portable settings synced to `users/{uid}/settings/tellyport`.
 *
 * Profiles always have [RegionalProfile.servers] stripped so WireGuard private keys never leave
 * the device unless the user explicitly enables [ProfileStore.syncVpnSecrets].
 */
@Serializable
data class CloudSyncSettingsBundle(
    val formatVersion: Int = CURRENT_FORMAT_VERSION,
    val profiles: List<RegionalProfile>,
    val autoDisconnectSettings: AutoDisconnectSettings = AutoDisconnectSettings(),
    val verifyEgressCountry: Boolean = true,
    val blockOnFailedCountryCheck: Boolean = true,
    val skipReputationPolicy: IpSkipPolicy = IpSkipPolicy.RED,
    val skipStreamingPolicy: IpSkipPolicy = IpSkipPolicy.RED,
    val useLocalConnectionInRightCountry: Boolean = true,
    val closeIncompatibleAppsOnSwitch: Boolean = false,
    val requestLocationAfterConnect: Boolean = true,
    val setTimeZoneWithShizuku: Boolean = false,
    val openAppsOnTap: Boolean = true,
    val statusFields: Set<StatusField> = StatusField.DEFAULTS,
    val showExitCountry: Boolean = false,
    val showIpReputation: Boolean = true,
    val showIpStreaming: Boolean = true,
    val showSpeedQuality: Boolean = true,
    val useIpv6: Boolean = false,
    val checkForUpdates: Boolean = true,
    /** User Good/Bad ratings per built-in VPN server key. */
    val serverRatings: Map<String, ServerRating> = emptyMap(),
    /** Friends who share their connection, or have been asked to. Each merges on its own. */
    val friends: List<Friend> = emptyList(),
    /** How each friend's connection last did, by friend id: the newest of what every device saw. */
    val friendChecks: Map<String, FriendCheck> = emptyMap(),
    val secretsClearedAtMillis: Long = 0L,
    /** When VPN sign-in sync was last turned on; it's on for the whole account while later than [secretsClearedAtMillis]. */
    val secretsEnabledAtMillis: Long = 0L,
    /** Optional per-field last-modified timestamps carried inside the synced payload JSON. */
    val fieldUpdatedAt: Map<String, Long>? = null
) {
    /** Validates and strips any embedded WireGuard servers from [profiles], allowing an empty list. */
    fun normalized(): CloudSyncSettingsBundle {
        val clampedAutoDisconnect = autoDisconnectSettings.copy(
            gracePeriodSeconds = autoDisconnectSettings.gracePeriodSeconds.coerceIn(5, 600)
        )
        val cleanClearedAt = secretsClearedAtMillis.coerceAtLeast(0L)
        val cleanEnabledAt = secretsEnabledAtMillis.coerceAtLeast(0L)
        val cleanRatings = serverRatings
            .filterKeys { it.isNotBlank() && !it.startsWith("vpn:${VpnBackend.WIREGUARD.name}:") }
            .toSortedMap()
            .toMap()
        val cleanFieldStamps = fieldUpdatedAt
            ?.let { normalizeFieldTimestamps(cleanRatings.keys, it) }
            ?.ifEmpty { null }
        val cleanFriends = friends.map { it.normalized() }
            .filter { it.id.isNotEmpty() && it.name.isNotEmpty() }
            .distinctBy { it.id }
            .sortedBy { it.id }
        val cleanChecks = checksOf(cleanFriends, friendChecks)
        if (profiles.isEmpty()) {
            return copy(
                formatVersion = CURRENT_FORMAT_VERSION,
                profiles = emptyList(),
                autoDisconnectSettings = clampedAutoDisconnect,
                statusFields = statusFields.ifEmpty { emptySet() },
                serverRatings = cleanRatings,
                friends = cleanFriends,
                friendChecks = cleanChecks,
                secretsClearedAtMillis = cleanClearedAt,
                secretsEnabledAtMillis = cleanEnabledAt,
                fieldUpdatedAt = cleanFieldStamps
            )
        }
        val validated = ProfileBackupCodec.validateAndNormalize(
            ProfileBackup(
                formatVersion = ProfileBackup.CURRENT_FORMAT_VERSION,
                profiles = profiles.map { it.copy(servers = emptyList()) },
                autoDisconnectSettings = clampedAutoDisconnect
            )
        )
        return copy(
            formatVersion = CURRENT_FORMAT_VERSION,
            profiles = validated.profiles.map { it.copy(servers = emptyList()) },
            autoDisconnectSettings = validated.autoDisconnectSettings ?: AutoDisconnectSettings(),
            statusFields = statusFields.ifEmpty { emptySet() },
            serverRatings = cleanRatings,
            friends = cleanFriends,
            friendChecks = cleanChecks,
            secretsClearedAtMillis = cleanClearedAt,
            secretsEnabledAtMillis = cleanEnabledAt,
            fieldUpdatedAt = cleanFieldStamps
        )
    }

    companion object {
        const val CURRENT_FORMAT_VERSION = 1

        val KNOWN_SETTING_KEYS = setOf(
            "profiles",
            "autoDisconnectSettings",
            "verifyEgressCountry",
            "blockOnFailedCountryCheck",
            "skipReputationPolicy",
            "skipStreamingPolicy",
            "useLocalConnectionInRightCountry",
            "closeIncompatibleAppsOnSwitch",
            "requestLocationAfterConnect",
            "setTimeZoneWithShizuku",
            "openAppsOnTap",
            "statusFields",
            "showExitCountry",
            "showIpReputation",
            "showIpStreaming",
            "showSpeedQuality",
            "useIpv6",
            "checkForUpdates"
        )

        private const val FRIEND_KEY_PREFIX = "friend."
        private const val SERVER_RATING_KEY_PREFIX = "serverRating."
        internal const val LEGACY_SERVER_RATINGS_KEY = "serverRatings"

        /** Each friend has a timestamp of its own, so edits to two friends on two devices both stay. */
        fun friendFieldKey(friendId: String): String = "$FRIEND_KEY_PREFIX$friendId"

        fun friendIdFromKey(key: String): String? =
            if (key.startsWith(FRIEND_KEY_PREFIX)) key.removePrefix(FRIEND_KEY_PREFIX).ifEmpty { null } else null

        /** Each server rating has a timestamp of its own, so rating different servers on two devices keeps both. */
        fun serverRatingFieldKey(serverKey: String): String = "$SERVER_RATING_KEY_PREFIX${serverKey.trim()}"

        fun serverKeyFromRatingKey(key: String): String? =
            if (key.startsWith(SERVER_RATING_KEY_PREFIX)) key.removePrefix(SERVER_RATING_KEY_PREFIX).trim().ifEmpty { null } else null

        private fun isTimestampKey(key: String): Boolean =
            key in KNOWN_SETTING_KEYS || friendIdFromKey(key) != null || serverKeyFromRatingKey(key) != null

        private val json = Json {
            prettyPrint = false
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun encode(bundle: CloudSyncSettingsBundle): String =
            json.encodeToString(serializer(), bundle.normalized())

        fun decode(raw: String): CloudSyncSettingsBundle? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            return try {
                val parsed = json.decodeFromString(serializer(), trimmed)
                if (parsed.formatVersion !in 1..CURRENT_FORMAT_VERSION) return null
                parsed.normalized()
            } catch (e: SerializationException) {
                TellyportLog.failure(e, "sync: ignoring unreadable cloud settings payload")
                null
            } catch (e: IllegalArgumentException) {
                TellyportLog.failure(e, "sync: ignoring invalid cloud settings payload")
                null
            } catch (e: SingleTailscaleConstraintException) {
                TellyportLog.failure(e, "sync: ignoring cloud settings payload with multiple external Tailscale profiles")
                null
            }
        }

        fun fromStore(store: ProfileStore): CloudSyncSettingsBundle {
            val profiles = if (!store.initialized && store.profiles.isEmpty()) {
                ProfilePresets.defaultProfiles()
            } else {
                store.profiles
            }
            return CloudSyncSettingsBundle(
                profiles = profiles.map { it.copy(servers = emptyList()) },
                autoDisconnectSettings = store.autoDisconnectSettings,
                verifyEgressCountry = store.verifyEgressCountry,
                blockOnFailedCountryCheck = store.blockOnFailedCountryCheck,
                skipReputationPolicy = store.skipReputationPolicy,
                skipStreamingPolicy = store.skipStreamingPolicy,
                useLocalConnectionInRightCountry = store.useLocalConnectionInRightCountry,
                closeIncompatibleAppsOnSwitch = store.closeIncompatibleAppsOnSwitch,
                requestLocationAfterConnect = store.requestLocationAfterConnect,
                setTimeZoneWithShizuku = store.setTimeZoneWithShizuku,
                openAppsOnTap = store.openAppsOnTap,
                statusFields = store.statusFields,
                showExitCountry = store.showExitCountry,
                showIpReputation = store.showIpReputation,
                showIpStreaming = store.showIpStreaming,
                showSpeedQuality = store.showSpeedQuality,
                useIpv6 = store.useIpv6,
                checkForUpdates = store.checkForUpdates,
                serverRatings = store.serverRatings,
                friends = store.friends,
                friendChecks = store.friendChecks,
                secretsClearedAtMillis = store.secretsClearedAtMillis,
                secretsEnabledAtMillis = store.vpnSyncEnabledAtMillis
            ).normalized()
        }

        fun changedFields(before: CloudSyncSettingsBundle, after: CloudSyncSettingsBundle): Set<String> {
            val a = before.normalized()
            val b = after.normalized()
            return buildSet {
                if (a.profiles != b.profiles) add("profiles")
                if (a.autoDisconnectSettings != b.autoDisconnectSettings) add("autoDisconnectSettings")
                if (a.verifyEgressCountry != b.verifyEgressCountry) add("verifyEgressCountry")
                if (a.blockOnFailedCountryCheck != b.blockOnFailedCountryCheck) add("blockOnFailedCountryCheck")
                if (a.skipReputationPolicy != b.skipReputationPolicy) add("skipReputationPolicy")
                if (a.skipStreamingPolicy != b.skipStreamingPolicy) add("skipStreamingPolicy")
                if (a.useLocalConnectionInRightCountry != b.useLocalConnectionInRightCountry) add("useLocalConnectionInRightCountry")
                if (a.closeIncompatibleAppsOnSwitch != b.closeIncompatibleAppsOnSwitch) add("closeIncompatibleAppsOnSwitch")
                if (a.requestLocationAfterConnect != b.requestLocationAfterConnect) add("requestLocationAfterConnect")
                if (a.setTimeZoneWithShizuku != b.setTimeZoneWithShizuku) add("setTimeZoneWithShizuku")
                if (a.openAppsOnTap != b.openAppsOnTap) add("openAppsOnTap")
                if (a.statusFields != b.statusFields) add("statusFields")
                if (a.showExitCountry != b.showExitCountry) add("showExitCountry")
                if (a.showIpReputation != b.showIpReputation) add("showIpReputation")
                if (a.showIpStreaming != b.showIpStreaming) add("showIpStreaming")
                if (a.showSpeedQuality != b.showSpeedQuality) add("showSpeedQuality")
                if (a.useIpv6 != b.useIpv6) add("useIpv6")
                if (a.checkForUpdates != b.checkForUpdates) add("checkForUpdates")
                (a.serverRatings.keys + b.serverRatings.keys).forEach { serverKey ->
                    if (a.serverRatings[serverKey] != b.serverRatings[serverKey]) {
                        add(serverRatingFieldKey(serverKey))
                    }
                }
                val friendsBefore = a.friends.associateBy { it.id }
                val friendsAfter = b.friends.associateBy { it.id }
                (friendsBefore.keys + friendsAfter.keys).forEach { id ->
                    if (friendsBefore[id] != friendsAfter[id]) add(friendFieldKey(id))
                }
            }
        }

        fun configuredFields(bundle: CloudSyncSettingsBundle): Set<String> {
            val clean = bundle.normalized()
            val defaultProfiles = ProfilePresets.defaultProfiles().map { it.copy(servers = emptyList()) }
            return buildSet {
                if (clean.profiles != defaultProfiles) add("profiles")
                if (clean.autoDisconnectSettings != AutoDisconnectSettings()) add("autoDisconnectSettings")
                if (!clean.verifyEgressCountry) add("verifyEgressCountry")
                if (!clean.blockOnFailedCountryCheck) add("blockOnFailedCountryCheck")
                if (clean.skipReputationPolicy != IpSkipPolicy.RED) add("skipReputationPolicy")
                if (clean.skipStreamingPolicy != IpSkipPolicy.RED) add("skipStreamingPolicy")
                if (!clean.useLocalConnectionInRightCountry) add("useLocalConnectionInRightCountry")
                if (clean.closeIncompatibleAppsOnSwitch) add("closeIncompatibleAppsOnSwitch")
                if (!clean.requestLocationAfterConnect) add("requestLocationAfterConnect")
                if (clean.setTimeZoneWithShizuku) add("setTimeZoneWithShizuku")
                if (!clean.openAppsOnTap) add("openAppsOnTap")
                if (clean.statusFields != StatusField.DEFAULTS) add("statusFields")
                if (clean.showExitCountry) add("showExitCountry")
                if (!clean.showIpReputation) add("showIpReputation")
                if (!clean.showIpStreaming) add("showIpStreaming")
                if (!clean.showSpeedQuality) add("showSpeedQuality")
                if (clean.useIpv6) add("useIpv6")
                if (!clean.checkForUpdates) add("checkForUpdates")
                clean.serverRatings.keys.forEach { add(serverRatingFieldKey(it)) }
                clean.friends.forEach { add(friendFieldKey(it.id)) }
            }
        }

        private fun normalizeFieldTimestamps(
            ratingKeys: Set<String>,
            fieldUpdatedAt: Map<String, Long>
        ): Map<String, Long> {
            val legacyRatingsStamp = fieldUpdatedAt[LEGACY_SERVER_RATINGS_KEY]?.takeIf { it > 0L }
            return buildMap {
                fieldUpdatedAt.forEach { (k, v) ->
                    if (v > 0L && isTimestampKey(k)) put(k, v)
                }
                if (legacyRatingsStamp != null) {
                    put(LEGACY_SERVER_RATINGS_KEY, legacyRatingsStamp)
                    ratingKeys.forEach { serverKey ->
                        val perKey = serverRatingFieldKey(serverKey)
                        if (perKey !in this) put(perKey, legacyRatingsStamp)
                    }
                }
            }
        }

        fun effectiveTimestamps(
            bundle: CloudSyncSettingsBundle,
            fieldUpdatedAt: Map<String, Long>,
            fallbackUpdatedAtMillis: Long
        ): Map<String, Long> {
            val clean = normalizeFieldTimestamps(bundle.serverRatings.keys, fieldUpdatedAt)
            if (clean.isNotEmpty()) return clean
            if (fallbackUpdatedAtMillis <= 0L) return emptyMap()
            return configuredFields(bundle).associateWith { fallbackUpdatedAtMillis }
        }

        fun sameContent(a: CloudSyncSettingsBundle, b: CloudSyncSettingsBundle): Boolean =
            a.normalized().copy(fieldUpdatedAt = null) == b.normalized().copy(fieldUpdatedAt = null)

        fun hasConfiguredValues(bundle: CloudSyncSettingsBundle): Boolean {
            val clean = bundle.normalized()
            return configuredFields(clean).isNotEmpty() || clean.secretsClearedAtMillis > 0L || clean.secretsEnabledAtMillis > 0L
        }
    }
}

/**
 * Opt-in VPN secrets synced to `users/{uid}/settings/tellyport_secrets`.
 *
 * Carries imported WireGuard configs (keyed by profile ID), the NordVPN key and the Mullvad account number only
 * (never the per-device Mullvad private key or device ID, so each TV registers its own keypair).
 */
@Serializable
data class CloudSyncSecretsBundle(
    val formatVersion: Int = CURRENT_FORMAT_VERSION,
    val wireGuardServersByProfileId: Map<String, List<WireGuardServer>> = emptyMap(),
    val mullvadAccountNumber: String? = null,
    val wireGuardServerRatings: Map<String, ServerRating> = emptyMap(),
    /** NordVPN gives an account one key, for all its devices. */
    val nordVpn: NordVpnAccount? = null,
    /** Optional per-field last-modified timestamps carried inside the synced payload JSON. */
    val fieldUpdatedAt: Map<String, Long>? = null
) {
    fun normalized(): CloudSyncSecretsBundle {
        val cleanServers = wireGuardServersByProfileId
            .mapKeys { (id, _) -> id.trim() }
            .filterKeys { it.isNotEmpty() }
            .mapValues { (_, list) ->
                list.mapNotNull { server ->
                    val name = server.name.trim()
                    val cfg = server.config.trim()
                    if (name.isEmpty() || cfg.isEmpty()) null else WireGuardServer(name, cfg)
                }
            }
            .filterValues { it.isNotEmpty() }
            .toSortedMap()
        val cleanAccount = mullvadAccountNumber?.let(::normalizeMullvadAccount)
        val wireGuardPrefix = "vpn:${VpnBackend.WIREGUARD.name}:"
        val cleanWireGuardRatings = wireGuardServerRatings
            .mapKeys { (k, _) -> k.trim() }
            .filterKeys { it.startsWith(wireGuardPrefix) && it.length > wireGuardPrefix.length }
            .toSortedMap()
            .toMap()
        val cleanFieldStamps = fieldUpdatedAt
            ?.filterKeys { isValidTimestampKey(it) }
            ?.filterValues { it > 0L }
            ?.ifEmpty { null }
        return CloudSyncSecretsBundle(
            formatVersion = CURRENT_FORMAT_VERSION,
            wireGuardServersByProfileId = cleanServers,
            mullvadAccountNumber = cleanAccount,
            wireGuardServerRatings = cleanWireGuardRatings,
            nordVpn = nordVpn?.takeIf { it.privateKey.isNotBlank() },
            fieldUpdatedAt = cleanFieldStamps
        )
    }

    companion object {
        const val CURRENT_FORMAT_VERSION = 1
        const val KEY_MULLVAD_ACCOUNT = "mullvadAccountNumber"
        const val KEY_NORDVPN = "nordVpn"
        private const val WG_KEY_PREFIX = "wireGuardServers."
        private const val WG_RATING_KEY_PREFIX = "wireGuardServerRating."

        fun wireGuardFieldKey(profileId: String): String = "$WG_KEY_PREFIX${profileId.trim()}"

        fun profileIdFromWireGuardKey(key: String): String? =
            if (key.startsWith(WG_KEY_PREFIX)) key.removePrefix(WG_KEY_PREFIX).trim().ifEmpty { null } else null

        fun wireGuardRatingFieldKey(serverKey: String): String = "$WG_RATING_KEY_PREFIX${serverKey.trim()}"

        fun serverKeyFromWireGuardRatingKey(key: String): String? =
            if (key.startsWith(WG_RATING_KEY_PREFIX)) key.removePrefix(WG_RATING_KEY_PREFIX).trim().ifEmpty { null } else null

        private fun isValidTimestampKey(key: String): Boolean =
            key == KEY_MULLVAD_ACCOUNT ||
                key == KEY_NORDVPN ||
                profileIdFromWireGuardKey(key) != null ||
                serverKeyFromWireGuardRatingKey(key) != null

        private val json = Json {
            prettyPrint = false
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun encode(bundle: CloudSyncSecretsBundle): String =
            json.encodeToString(serializer(), bundle.normalized())

        fun decode(raw: String): CloudSyncSecretsBundle? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            return try {
                val parsed = json.decodeFromString(serializer(), trimmed)
                if (parsed.formatVersion !in 1..CURRENT_FORMAT_VERSION) return null
                parsed.normalized()
            } catch (e: SerializationException) {
                TellyportLog.failure(e, "sync: ignoring unreadable cloud secrets payload")
                null
            } catch (e: IllegalArgumentException) {
                TellyportLog.failure(e, "sync: ignoring invalid cloud secrets payload")
                null
            }
        }

        fun fromStore(store: ProfileStore): CloudSyncSecretsBundle {
            val servers = store.profiles
                .filter { it.servers.isNotEmpty() }
                .associate { it.id to it.servers }
            // Once secrets sync has acknowledged a timestamp, syncedMullvadAccountNumber is the
            // authoritative portable account so stale per-device Mullvad credentials cannot
            // overwrite a newly pulled account or a remote Mullvad sign-out.
            val account = if (store.secretsUpdatedAtMillis > 0L) {
                store.syncedMullvadAccountNumber
            } else {
                store.syncedMullvadAccountNumber ?: store.mullvad?.accountNumber
            }
            val wireGuardPrefix = "vpn:${VpnBackend.WIREGUARD.name}:"
            val wgRatings = store.serverRatings.filterKeys { it.startsWith(wireGuardPrefix) }
            return CloudSyncSecretsBundle(
                wireGuardServersByProfileId = servers,
                mullvadAccountNumber = account,
                wireGuardServerRatings = wgRatings,
                // As for Mullvad: once synced, the synced copy, so another device's sign-out stands.
                nordVpn = if (KEY_NORDVPN in store.secretsFieldUpdatedAt) {
                    store.syncedNordVpn
                } else {
                    store.syncedNordVpn ?: store.nordVpn
                }
            ).normalized()
        }

        fun changedFields(before: CloudSyncSecretsBundle, after: CloudSyncSecretsBundle): Set<String> {
            val a = before.normalized()
            val b = after.normalized()
            return buildSet {
                if (a.mullvadAccountNumber != b.mullvadAccountNumber) add(KEY_MULLVAD_ACCOUNT)
                if (a.nordVpn != b.nordVpn) add(KEY_NORDVPN)
                (a.wireGuardServerRatings.keys + b.wireGuardServerRatings.keys).forEach { serverKey ->
                    if (a.wireGuardServerRatings[serverKey] != b.wireGuardServerRatings[serverKey]) {
                        add(wireGuardRatingFieldKey(serverKey))
                    }
                }
                val allIds = a.wireGuardServersByProfileId.keys + b.wireGuardServersByProfileId.keys
                allIds.forEach { id ->
                    if (a.wireGuardServersByProfileId[id] != b.wireGuardServersByProfileId[id]) {
                        add(wireGuardFieldKey(id))
                    }
                }
            }
        }

        fun configuredFields(bundle: CloudSyncSecretsBundle): Set<String> {
            val clean = bundle.normalized()
            return buildSet {
                if (!clean.mullvadAccountNumber.isNullOrBlank()) add(KEY_MULLVAD_ACCOUNT)
                if (clean.nordVpn != null) add(KEY_NORDVPN)
                clean.wireGuardServerRatings.keys.forEach { serverKey -> add(wireGuardRatingFieldKey(serverKey)) }
                clean.wireGuardServersByProfileId.keys.forEach { id -> add(wireGuardFieldKey(id)) }
            }
        }

        fun effectiveTimestamps(
            bundle: CloudSyncSecretsBundle,
            fieldUpdatedAt: Map<String, Long>,
            fallbackUpdatedAtMillis: Long
        ): Map<String, Long> {
            val clean = fieldUpdatedAt
                .filterKeys { isValidTimestampKey(it) }
                .filterValues { it > 0L }
            if (clean.isNotEmpty()) return clean
            if (fallbackUpdatedAtMillis <= 0L) return emptyMap()
            return configuredFields(bundle).associateWith { fallbackUpdatedAtMillis }
        }

        fun sameContent(a: CloudSyncSecretsBundle, b: CloudSyncSecretsBundle): Boolean =
            a.normalized().copy(fieldUpdatedAt = null) == b.normalized().copy(fieldUpdatedAt = null)

        fun hasConfiguredValues(bundle: CloudSyncSecretsBundle): Boolean =
            configuredFields(bundle).isNotEmpty()
    }
}

/** A versioned cloud document stored in Firestore with whole-bundle and per-field timestamps. */
data class CloudDocument<T>(
    val bundle: T,
    val updatedAtMillis: Long,
    val fieldUpdatedAt: Map<String, Long> = emptyMap()
)

/** Outcome of reconciling a local bundle against a remote cloud copy. */
sealed interface SyncDecision<out T> {
    data object NoChange : SyncDecision<Nothing>
    /** The remote document previously existed for this account and was deleted (e.g. from another device). */
    data object RemoteDeleted : SyncDecision<Nothing>
    data class Push<T>(
        val bundle: T,
        val updatedAtMillis: Long,
        val fieldUpdatedAt: Map<String, Long> = emptyMap()
    ) : SyncDecision<T>

    data class Pull<T>(
        val bundle: T,
        val updatedAtMillis: Long,
        val fieldUpdatedAt: Map<String, Long> = emptyMap()
    ) : SyncDecision<T>

    /** Both local and remote contributed winning fields: write merged state to cloud and apply locally. */
    data class Merge<T>(
        val bundle: T,
        val updatedAtMillis: Long,
        val fieldUpdatedAt: Map<String, Long> = emptyMap()
    ) : SyncDecision<T>
}

/** Result of reconciling `users/{uid}/settings/tellyport_secrets` against the remote deletion generation. */
sealed interface SecretsReconcileResult {
    data class Decision(val decision: SyncDecision<CloudSyncSecretsBundle>) : SecretsReconcileResult
    data class Cleared(val clearedAtMillis: Long) : SecretsReconcileResult
}

/**
 * Pure per-field last-write-wins conflict resolution for Tellyport settings and VPN secrets sync.
 *
 * - Enabling sync on a second device pulls every cloud setting the second device hasn't touched,
 *   even if the second device changed a different setting before signing in.
 * - Independent edits on two devices (including WireGuard servers for different profiles) merge
 *   cleanly while keeping `profiles` atomic so single-Tailscale and app-ownership invariants hold.
 * - Equal positive field timestamps prefer remote (cloud wins ties, including deletions); unstamped
 *   pre-sync configured values are preserved over unset/default remote values.
 * - `secretsClearedAtMillis` and `secretsEnabledAtMillis` are always max-merged monotonically so an
 *   offline edit cannot discard another device's answer about syncing VPN sign-ins.
 */
object CloudSyncReconciler {
    fun reconcileSettings(
        local: CloudSyncSettingsBundle,
        localUpdatedAtMillis: Long,
        remote: CloudDocument<CloudSyncSettingsBundle>?,
        nowMillis: Long,
        localFieldUpdatedAt: Map<String, Long> = emptyMap(),
        remotePreviouslyExisted: Boolean = false
    ): SyncDecision<CloudSyncSettingsBundle> {
        val cleanLocal = local.normalized().copy(fieldUpdatedAt = null)
        val localStamps = CloudSyncSettingsBundle.effectiveTimestamps(cleanLocal, localFieldUpdatedAt, localUpdatedAtMillis)
        if (remote == null) {
            if (remotePreviouslyExisted) {
                return SyncDecision.RemoteDeleted
            }
            if (localUpdatedAtMillis <= 0L && localStamps.isEmpty() && !CloudSyncSettingsBundle.hasConfiguredValues(cleanLocal)) {
                return SyncDecision.NoChange
            }
            val stamp = if (localUpdatedAtMillis > 0L) localUpdatedAtMillis else nowMillis.coerceAtLeast(1L)
            val seeded = buildMap {
                putAll(localStamps)
                CloudSyncSettingsBundle.configuredFields(cleanLocal).forEach { field ->
                    if ((this[field] ?: 0L) <= 0L) put(field, stamp)
                }
            }
            val topStamp = maxOf(stamp, seeded.values.maxOrNull() ?: 0L)
            return SyncDecision.Push(cleanLocal, topStamp, seeded)
        }

        val cleanRemote = remote.bundle.normalized().copy(fieldUpdatedAt = null)
        val explicitRemoteStamps = remote.fieldUpdatedAt.ifEmpty { remote.bundle.fieldUpdatedAt.orEmpty() }
        val remoteStamps = CloudSyncSettingsBundle.effectiveTimestamps(
            cleanRemote,
            explicitRemoteStamps,
            remote.updatedAtMillis
        )
        val mergedClearedAt = maxOf(cleanLocal.secretsClearedAtMillis, cleanRemote.secretsClearedAtMillis)
        val mergedEnabledAt = maxOf(cleanLocal.secretsEnabledAtMillis, cleanRemote.secretsEnabledAtMillis)

        if (localUpdatedAtMillis == remote.updatedAtMillis &&
            CloudSyncSettingsBundle.sameContent(cleanLocal, cleanRemote) &&
            localStamps == remoteStamps
        ) {
            return SyncDecision.NoChange
        }

        val localConfigured = CloudSyncSettingsBundle.configuredFields(cleanLocal)
        val remoteConfigured = CloudSyncSettingsBundle.configuredFields(cleanRemote)
        val fallbackStamp = maxOf(nowMillis, localUpdatedAtMillis, remote.updatedAtMillis).coerceAtLeast(1L)
        val mergedStamps = LinkedHashMap<String, Long>()

        fun <T> mergeField(field: String, localVal: T, remoteVal: T): T {
            val lt = localStamps[field] ?: 0L
            val rt = remoteStamps[field] ?: 0L
            return when {
                lt > rt -> {
                    mergedStamps[field] = lt
                    localVal
                }
                rt > lt -> {
                    mergedStamps[field] = rt
                    remoteVal
                }
                rt == 0L && field in localConfigured && field !in remoteConfigured -> {
                    mergedStamps[field] = fallbackStamp
                    localVal
                }
                else -> {
                    if (rt > 0L) mergedStamps[field] = rt
                    remoteVal
                }
            }
        }

        val localFriends = cleanLocal.friends.associateBy { it.id }
        val remoteFriends = cleanRemote.friends.associateBy { it.id }
        val friendIds = localFriends.keys + remoteFriends.keys +
            (localStamps.keys + remoteStamps.keys).mapNotNull(CloudSyncSettingsBundle::friendIdFromKey)
        // A deleted friend has a timestamp and no entry, so another device's copy doesn't bring them back.
        val mergedFriends = friendIds.mapNotNull { id ->
            mergeField(CloudSyncSettingsBundle.friendFieldKey(id), localFriends[id], remoteFriends[id])
        }

        val localLegacyRatingsStamp = localStamps[CloudSyncSettingsBundle.LEGACY_SERVER_RATINGS_KEY] ?: 0L
        val remoteLegacyRatingsStamp = remoteStamps[CloudSyncSettingsBundle.LEGACY_SERVER_RATINGS_KEY] ?: 0L
        val mergedLegacyRatingsStamp = maxOf(localLegacyRatingsStamp, remoteLegacyRatingsStamp)
        if (mergedLegacyRatingsStamp > 0L) {
            mergedStamps[CloudSyncSettingsBundle.LEGACY_SERVER_RATINGS_KEY] = mergedLegacyRatingsStamp
        }
        val ratingKeys = cleanLocal.serverRatings.keys + cleanRemote.serverRatings.keys +
            (localStamps.keys + remoteStamps.keys).mapNotNull(CloudSyncSettingsBundle::serverKeyFromRatingKey)
        // A cleared rating has a timestamp and no entry, so another device's copy doesn't bring it back.
        val mergedServerRatings = buildMap<String, ServerRating> {
            ratingKeys.forEach { serverKey ->
                val field = CloudSyncSettingsBundle.serverRatingFieldKey(serverKey)
                val lt = maxOf(localStamps[field] ?: 0L, localLegacyRatingsStamp)
                val rt = maxOf(remoteStamps[field] ?: 0L, remoteLegacyRatingsStamp)
                val localVal = cleanLocal.serverRatings[serverKey]
                val remoteVal = cleanRemote.serverRatings[serverKey]
                val chosen = when {
                    lt > rt -> {
                        mergedStamps[field] = lt
                        localVal
                    }
                    rt > lt -> {
                        mergedStamps[field] = rt
                        remoteVal
                    }
                    rt == 0L && field in localConfigured && field !in remoteConfigured -> {
                        mergedStamps[field] = fallbackStamp
                        localVal
                    }
                    else -> {
                        if (rt > 0L) mergedStamps[field] = rt
                        remoteVal
                    }
                }
                if (chosen != null) put(serverKey, chosen)
            }
        }

        val merged = CloudSyncSettingsBundle(
            formatVersion = CloudSyncSettingsBundle.CURRENT_FORMAT_VERSION,
            profiles = mergeField("profiles", cleanLocal.profiles, cleanRemote.profiles),
            autoDisconnectSettings = mergeField("autoDisconnectSettings", cleanLocal.autoDisconnectSettings, cleanRemote.autoDisconnectSettings),
            verifyEgressCountry = mergeField("verifyEgressCountry", cleanLocal.verifyEgressCountry, cleanRemote.verifyEgressCountry),
            blockOnFailedCountryCheck = mergeField("blockOnFailedCountryCheck", cleanLocal.blockOnFailedCountryCheck, cleanRemote.blockOnFailedCountryCheck),
            skipReputationPolicy = mergeField("skipReputationPolicy", cleanLocal.skipReputationPolicy, cleanRemote.skipReputationPolicy),
            skipStreamingPolicy = mergeField("skipStreamingPolicy", cleanLocal.skipStreamingPolicy, cleanRemote.skipStreamingPolicy),
            useLocalConnectionInRightCountry = mergeField(
                "useLocalConnectionInRightCountry",
                cleanLocal.useLocalConnectionInRightCountry,
                cleanRemote.useLocalConnectionInRightCountry
            ),
            closeIncompatibleAppsOnSwitch = mergeField(
                "closeIncompatibleAppsOnSwitch",
                cleanLocal.closeIncompatibleAppsOnSwitch,
                cleanRemote.closeIncompatibleAppsOnSwitch
            ),
            requestLocationAfterConnect = mergeField(
                "requestLocationAfterConnect",
                cleanLocal.requestLocationAfterConnect,
                cleanRemote.requestLocationAfterConnect
            ),
            setTimeZoneWithShizuku = mergeField(
                "setTimeZoneWithShizuku",
                cleanLocal.setTimeZoneWithShizuku,
                cleanRemote.setTimeZoneWithShizuku
            ),
            openAppsOnTap = mergeField("openAppsOnTap", cleanLocal.openAppsOnTap, cleanRemote.openAppsOnTap),
            statusFields = mergeField("statusFields", cleanLocal.statusFields, cleanRemote.statusFields),
            showExitCountry = mergeField("showExitCountry", cleanLocal.showExitCountry, cleanRemote.showExitCountry),
            showIpReputation = mergeField("showIpReputation", cleanLocal.showIpReputation, cleanRemote.showIpReputation),
            showIpStreaming = mergeField("showIpStreaming", cleanLocal.showIpStreaming, cleanRemote.showIpStreaming),
            showSpeedQuality = mergeField("showSpeedQuality", cleanLocal.showSpeedQuality, cleanRemote.showSpeedQuality),
            useIpv6 = mergeField("useIpv6", cleanLocal.useIpv6, cleanRemote.useIpv6),
            checkForUpdates = mergeField("checkForUpdates", cleanLocal.checkForUpdates, cleanRemote.checkForUpdates),
            serverRatings = mergedServerRatings,
            friends = mergedFriends,
            friendChecks = mergeChecks(mergedFriends, cleanLocal.friendChecks, cleanRemote.friendChecks),
            secretsClearedAtMillis = mergedClearedAt,
            secretsEnabledAtMillis = mergedEnabledAt
        ).normalized().copy(fieldUpdatedAt = null)

        var mergedUpdatedAt = maxOf(
            localUpdatedAtMillis.coerceAtLeast(0L),
            remote.updatedAtMillis.coerceAtLeast(0L),
            mergedStamps.values.maxOrNull() ?: 0L
        )
        if (mergedClearedAt > cleanRemote.secretsClearedAtMillis || mergedEnabledAt > cleanRemote.secretsEnabledAtMillis) {
            mergedUpdatedAt = maxOf(mergedUpdatedAt + 1L, nowMillis)
        }

        val remoteNeedsUpdate = !CloudSyncSettingsBundle.sameContent(cleanRemote, merged) ||
            mergedStamps.any { (k, v) -> v > (remoteStamps[k] ?: 0L) } ||
            mergedUpdatedAt > remote.updatedAtMillis
        val localNeedsUpdate = !CloudSyncSettingsBundle.sameContent(cleanLocal, merged) ||
            mergedStamps.any { (k, v) -> v > (localStamps[k] ?: 0L) } ||
            mergedUpdatedAt > localUpdatedAtMillis

        return when {
            remoteNeedsUpdate && localNeedsUpdate -> SyncDecision.Merge(merged, mergedUpdatedAt, mergedStamps)
            remoteNeedsUpdate -> SyncDecision.Push(merged, mergedUpdatedAt, mergedStamps)
            localNeedsUpdate -> SyncDecision.Pull(merged, mergedUpdatedAt, mergedStamps)
            else -> SyncDecision.NoChange
        }
    }

    fun reconcileSecrets(
        local: CloudSyncSecretsBundle,
        localUpdatedAtMillis: Long,
        remote: CloudDocument<CloudSyncSecretsBundle>?,
        nowMillis: Long,
        localFieldUpdatedAt: Map<String, Long> = emptyMap()
    ): SyncDecision<CloudSyncSecretsBundle> {
        val cleanLocal = local.normalized().copy(fieldUpdatedAt = null)
        val localStamps = CloudSyncSecretsBundle.effectiveTimestamps(cleanLocal, localFieldUpdatedAt, localUpdatedAtMillis)
        if (remote == null) {
            if (localUpdatedAtMillis <= 0L && localStamps.isEmpty() && !CloudSyncSecretsBundle.hasConfiguredValues(cleanLocal)) {
                return SyncDecision.NoChange
            }
            val stamp = if (localUpdatedAtMillis > 0L) localUpdatedAtMillis else nowMillis.coerceAtLeast(1L)
            val seeded = buildMap {
                putAll(localStamps)
                CloudSyncSecretsBundle.configuredFields(cleanLocal).forEach { field ->
                    if ((this[field] ?: 0L) <= 0L) put(field, stamp)
                }
            }
            val topStamp = maxOf(stamp, seeded.values.maxOrNull() ?: 0L)
            return SyncDecision.Push(cleanLocal, topStamp, seeded)
        }

        val cleanRemote = remote.bundle.normalized().copy(fieldUpdatedAt = null)
        val explicitRemoteStamps = remote.fieldUpdatedAt.ifEmpty { remote.bundle.fieldUpdatedAt.orEmpty() }
        val remoteStamps = CloudSyncSecretsBundle.effectiveTimestamps(
            cleanRemote,
            explicitRemoteStamps,
            remote.updatedAtMillis
        )

        if (localUpdatedAtMillis == remote.updatedAtMillis &&
            CloudSyncSecretsBundle.sameContent(cleanLocal, cleanRemote) &&
            localStamps == remoteStamps
        ) {
            return SyncDecision.NoChange
        }

        val fallbackStamp = maxOf(nowMillis, localUpdatedAtMillis, remote.updatedAtMillis).coerceAtLeast(1L)
        val mergedStamps = LinkedHashMap<String, Long>()

        val accountLt = localStamps[CloudSyncSecretsBundle.KEY_MULLVAD_ACCOUNT] ?: 0L
        val accountRt = remoteStamps[CloudSyncSecretsBundle.KEY_MULLVAD_ACCOUNT] ?: 0L
        val mergedAccount = when {
            accountLt > accountRt -> {
                mergedStamps[CloudSyncSecretsBundle.KEY_MULLVAD_ACCOUNT] = accountLt
                cleanLocal.mullvadAccountNumber
            }
            accountRt > accountLt -> {
                mergedStamps[CloudSyncSecretsBundle.KEY_MULLVAD_ACCOUNT] = accountRt
                cleanRemote.mullvadAccountNumber
            }
            accountRt == 0L && !cleanLocal.mullvadAccountNumber.isNullOrBlank() && cleanRemote.mullvadAccountNumber.isNullOrBlank() -> {
                mergedStamps[CloudSyncSecretsBundle.KEY_MULLVAD_ACCOUNT] = fallbackStamp
                cleanLocal.mullvadAccountNumber
            }
            else -> {
                if (accountRt > 0L) mergedStamps[CloudSyncSecretsBundle.KEY_MULLVAD_ACCOUNT] = accountRt
                cleanRemote.mullvadAccountNumber
            }
        }

        val nordLt = localStamps[CloudSyncSecretsBundle.KEY_NORDVPN] ?: 0L
        val nordRt = remoteStamps[CloudSyncSecretsBundle.KEY_NORDVPN] ?: 0L
        val mergedNordVpn = when {
            // A sign-in from before NordVPN synced has no timestamp; nothing in the cloud may erase it.
            nordLt == 0L && cleanLocal.nordVpn != null && cleanRemote.nordVpn == null -> {
                mergedStamps[CloudSyncSecretsBundle.KEY_NORDVPN] = maxOf(fallbackStamp, nordRt + 1L)
                cleanLocal.nordVpn
            }
            nordLt > nordRt -> {
                mergedStamps[CloudSyncSecretsBundle.KEY_NORDVPN] = nordLt
                cleanLocal.nordVpn
            }
            else -> {
                if (nordRt > 0L) mergedStamps[CloudSyncSecretsBundle.KEY_NORDVPN] = nordRt
                cleanRemote.nordVpn
            }
        }

        val allProfileIds = buildSet {
            addAll(cleanLocal.wireGuardServersByProfileId.keys)
            addAll(cleanRemote.wireGuardServersByProfileId.keys)
            localStamps.keys.mapNotNullTo(this, CloudSyncSecretsBundle::profileIdFromWireGuardKey)
            remoteStamps.keys.mapNotNullTo(this, CloudSyncSecretsBundle::profileIdFromWireGuardKey)
        }
        val mergedServers = buildMap<String, List<WireGuardServer>> {
            allProfileIds.forEach { profileId ->
                val key = CloudSyncSecretsBundle.wireGuardFieldKey(profileId)
                val localList = cleanLocal.wireGuardServersByProfileId[profileId]
                val remoteList = cleanRemote.wireGuardServersByProfileId[profileId]
                val lt = localStamps[key] ?: 0L
                val rt = remoteStamps[key] ?: 0L
                val chosen = when {
                    lt > rt -> {
                        mergedStamps[key] = lt
                        localList
                    }
                    rt > lt -> {
                        mergedStamps[key] = rt
                        remoteList
                    }
                    rt == 0L && !localList.isNullOrEmpty() && remoteList.isNullOrEmpty() -> {
                        mergedStamps[key] = fallbackStamp
                        localList
                    }
                    else -> {
                        if (rt > 0L) {
                            mergedStamps[key] = rt
                            remoteList
                        } else {
                            remoteList ?: localList
                        }
                    }
                }
                if (!chosen.isNullOrEmpty()) put(profileId, chosen)
            }
        }

        val allRatingKeys = buildSet {
            addAll(cleanLocal.wireGuardServerRatings.keys)
            addAll(cleanRemote.wireGuardServerRatings.keys)
            localStamps.keys.mapNotNullTo(this, CloudSyncSecretsBundle::serverKeyFromWireGuardRatingKey)
            remoteStamps.keys.mapNotNullTo(this, CloudSyncSecretsBundle::serverKeyFromWireGuardRatingKey)
        }
        // A cleared rating has a timestamp and no entry, so another device's copy doesn't bring it back.
        val mergedWireGuardRatings = buildMap<String, ServerRating> {
            allRatingKeys.forEach { serverKey ->
                val key = CloudSyncSecretsBundle.wireGuardRatingFieldKey(serverKey)
                val localRating = cleanLocal.wireGuardServerRatings[serverKey]
                val remoteRating = cleanRemote.wireGuardServerRatings[serverKey]
                val lt = localStamps[key] ?: 0L
                val rt = remoteStamps[key] ?: 0L
                val chosen = when {
                    lt > rt -> {
                        mergedStamps[key] = lt
                        localRating
                    }
                    rt > lt -> {
                        mergedStamps[key] = rt
                        remoteRating
                    }
                    rt == 0L && localRating != null && remoteRating == null -> {
                        mergedStamps[key] = fallbackStamp
                        localRating
                    }
                    else -> {
                        if (rt > 0L) {
                            mergedStamps[key] = rt
                            remoteRating
                        } else {
                            remoteRating ?: localRating
                        }
                    }
                }
                if (chosen != null) put(serverKey, chosen)
            }
        }

        val merged = CloudSyncSecretsBundle(
            formatVersion = CloudSyncSecretsBundle.CURRENT_FORMAT_VERSION,
            wireGuardServersByProfileId = mergedServers,
            mullvadAccountNumber = mergedAccount,
            wireGuardServerRatings = mergedWireGuardRatings,
            nordVpn = mergedNordVpn
        ).normalized().copy(fieldUpdatedAt = null)

        val mergedUpdatedAt = maxOf(
            localUpdatedAtMillis.coerceAtLeast(0L),
            remote.updatedAtMillis.coerceAtLeast(0L),
            mergedStamps.values.maxOrNull() ?: 0L
        )

        val remoteNeedsUpdate = !CloudSyncSecretsBundle.sameContent(cleanRemote, merged) ||
            mergedStamps.any { (k, v) -> v > (remoteStamps[k] ?: 0L) } ||
            mergedUpdatedAt > remote.updatedAtMillis
        val localNeedsUpdate = !CloudSyncSecretsBundle.sameContent(cleanLocal, merged) ||
            mergedStamps.any { (k, v) -> v > (localStamps[k] ?: 0L) } ||
            mergedUpdatedAt > localUpdatedAtMillis

        return when {
            remoteNeedsUpdate && localNeedsUpdate -> SyncDecision.Merge(merged, mergedUpdatedAt, mergedStamps)
            remoteNeedsUpdate -> SyncDecision.Push(merged, mergedUpdatedAt, mergedStamps)
            localNeedsUpdate -> SyncDecision.Pull(merged, mergedUpdatedAt, mergedStamps)
            else -> SyncDecision.NoChange
        }
    }
}
