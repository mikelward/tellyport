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

/** Current cloud sync status shown in Settings. */
sealed interface SyncStatus {
    data object Idle : SyncStatus
    data object Syncing : SyncStatus
    data class Synced(val atMillis: Long) : SyncStatus
    data object Failed : SyncStatus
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
    val blockOnFailedCountryCheck: Boolean = false,
    val useLocalConnectionInRightCountry: Boolean = true,
    val openAppsOnTap: Boolean = true,
    val statusFields: Set<StatusField> = StatusField.DEFAULTS,
    val checkForUpdates: Boolean = true,
    val secretsClearedAtMillis: Long = 0L
) {
    /** Validates and strips any embedded WireGuard servers from [profiles], allowing an empty list. */
    fun normalized(): CloudSyncSettingsBundle {
        val clampedAutoDisconnect = autoDisconnectSettings.copy(
            gracePeriodSeconds = autoDisconnectSettings.gracePeriodSeconds.coerceIn(5, 600)
        )
        val cleanClearedAt = secretsClearedAtMillis.coerceAtLeast(0L)
        if (profiles.isEmpty()) {
            return copy(
                formatVersion = CURRENT_FORMAT_VERSION,
                profiles = emptyList(),
                autoDisconnectSettings = clampedAutoDisconnect,
                statusFields = statusFields.ifEmpty { emptySet() },
                secretsClearedAtMillis = cleanClearedAt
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
            secretsClearedAtMillis = cleanClearedAt
        )
    }

    companion object {
        const val CURRENT_FORMAT_VERSION = 1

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
                useLocalConnectionInRightCountry = store.useLocalConnectionInRightCountry,
                openAppsOnTap = store.openAppsOnTap,
                statusFields = store.statusFields,
                checkForUpdates = store.checkForUpdates,
                secretsClearedAtMillis = store.secretsClearedAtMillis
            ).normalized()
        }

        fun hasConfiguredValues(bundle: CloudSyncSettingsBundle): Boolean {
            val clean = bundle.normalized()
            val defaultProfiles = ProfilePresets.defaultProfiles().map { it.copy(servers = emptyList()) }
            return clean.profiles != defaultProfiles ||
                clean.autoDisconnectSettings != AutoDisconnectSettings() ||
                !clean.verifyEgressCountry ||
                clean.blockOnFailedCountryCheck ||
                !clean.useLocalConnectionInRightCountry ||
                !clean.openAppsOnTap ||
                clean.statusFields != StatusField.DEFAULTS ||
                !clean.checkForUpdates ||
                clean.secretsClearedAtMillis > 0L
        }
    }
}

/**
 * Opt-in VPN secrets synced to `users/{uid}/settings/tellyport_secrets`.
 *
 * Carries imported WireGuard configs (keyed by profile ID) and the Mullvad account number only
 * (never the per-device Mullvad private key or device ID, so each TV registers its own keypair).
 */
@Serializable
data class CloudSyncSecretsBundle(
    val formatVersion: Int = CURRENT_FORMAT_VERSION,
    val wireGuardServersByProfileId: Map<String, List<WireGuardServer>> = emptyMap(),
    val mullvadAccountNumber: String? = null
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
        return CloudSyncSecretsBundle(
            formatVersion = CURRENT_FORMAT_VERSION,
            wireGuardServersByProfileId = cleanServers,
            mullvadAccountNumber = cleanAccount
        )
    }

    companion object {
        const val CURRENT_FORMAT_VERSION = 1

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
            return CloudSyncSecretsBundle(
                wireGuardServersByProfileId = servers,
                mullvadAccountNumber = account
            ).normalized()
        }

        fun hasConfiguredValues(bundle: CloudSyncSecretsBundle): Boolean {
            val clean = bundle.normalized()
            return clean.wireGuardServersByProfileId.isNotEmpty() || !clean.mullvadAccountNumber.isNullOrBlank()
        }
    }
}

/** A versioned cloud document stored in Firestore with its last-modified timestamp. */
data class CloudDocument<T>(
    val bundle: T,
    val updatedAtMillis: Long
)

/** Outcome of reconciling a local bundle against a remote cloud copy. */
sealed interface SyncDecision<out T> {
    data object NoChange : SyncDecision<Nothing>
    data class Push<T>(val bundle: T, val updatedAtMillis: Long) : SyncDecision<T>
    data class Pull<T>(val bundle: T, val updatedAtMillis: Long) : SyncDecision<T>
}

/** Result of reconciling `users/{uid}/settings/tellyport_secrets` against the remote deletion generation. */
sealed interface SecretsReconcileResult {
    data class Decision(val decision: SyncDecision<CloudSyncSecretsBundle>) : SecretsReconcileResult
    data class Cleared(val clearedAtMillis: Long) : SecretsReconcileResult
}

/**
 * Pure last-write-wins conflict resolution shared by both Tellyport settings and VPN secrets sync.
 *
 * Skips redundant writes when normalized content matches and avoids overwriting an absent remote
 * document with untouched defaults on a freshly installed device.
 */
object CloudSyncReconciler {
    /**
     * Reconciles secret-free settings while max-merging [CloudSyncSettingsBundle.secretsClearedAtMillis]
     * monotonically so an offline edit on one device cannot discard another device's cloud secrets deletion.
     */
    fun reconcileSettings(
        local: CloudSyncSettingsBundle,
        localUpdatedAtMillis: Long,
        remote: CloudDocument<CloudSyncSettingsBundle>?,
        nowMillis: Long
    ): SyncDecision<CloudSyncSettingsBundle> {
        val cleanLocal = local.normalized()
        if (remote == null) {
            return reconcile(
                local = cleanLocal,
                localUpdatedAtMillis = localUpdatedAtMillis,
                remote = null,
                nowMillis = nowMillis,
                normalize = CloudSyncSettingsBundle::normalized,
                hasConfiguredValues = CloudSyncSettingsBundle::hasConfiguredValues
            )
        }
        val cleanRemote = remote.bundle.normalized()
        val mergedClearedAt = maxOf(cleanLocal.secretsClearedAtMillis, cleanRemote.secretsClearedAtMillis)
        val decision = reconcile(
            local = cleanLocal,
            localUpdatedAtMillis = localUpdatedAtMillis,
            remote = CloudDocument(cleanRemote, remote.updatedAtMillis),
            nowMillis = nowMillis,
            normalize = CloudSyncSettingsBundle::normalized,
            hasConfiguredValues = CloudSyncSettingsBundle::hasConfiguredValues
        )
        return when (decision) {
            SyncDecision.NoChange -> SyncDecision.NoChange
            is SyncDecision.Push -> decision.copy(bundle = decision.bundle.copy(secretsClearedAtMillis = mergedClearedAt))
            is SyncDecision.Pull -> {
                val mergedBundle = decision.bundle.copy(secretsClearedAtMillis = mergedClearedAt)
                val mergedStamp = if (mergedClearedAt > cleanRemote.secretsClearedAtMillis) {
                    maxOf(decision.updatedAtMillis + 1L, nowMillis)
                } else {
                    decision.updatedAtMillis
                }
                SyncDecision.Pull(mergedBundle, mergedStamp)
            }
        }
    }

    fun <T> reconcile(
        local: T,
        localUpdatedAtMillis: Long,
        remote: CloudDocument<T>?,
        nowMillis: Long,
        normalize: (T) -> T,
        hasConfiguredValues: (T) -> Boolean
    ): SyncDecision<T> {
        val cleanLocal = normalize(local)
        if (remote == null) {
            if (localUpdatedAtMillis <= 0L && !hasConfiguredValues(cleanLocal)) {
                return SyncDecision.NoChange
            }
            val stamp = if (localUpdatedAtMillis > 0L) localUpdatedAtMillis else nowMillis.coerceAtLeast(1L)
            return SyncDecision.Push(cleanLocal, stamp)
        }
        val cleanRemote = normalize(remote.bundle)
        if (localUpdatedAtMillis == remote.updatedAtMillis && cleanLocal == cleanRemote) {
            return SyncDecision.NoChange
        }
        return when {
            remote.updatedAtMillis > localUpdatedAtMillis -> SyncDecision.Pull(cleanRemote, remote.updatedAtMillis)
            localUpdatedAtMillis > remote.updatedAtMillis -> SyncDecision.Push(cleanLocal, localUpdatedAtMillis)
            // Equal timestamps with differing content: prefer remote so a newly signed-in TV adopts cloud state.
            else -> SyncDecision.Pull(cleanRemote, remote.updatedAtMillis)
        }
    }
}
