package tv.tellyport.data

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.InputStream
import java.io.OutputStream

/**
 * Thrown when saving a profile with [VpnBackend.TAILSCALE] while another profile already
 * uses external Tailscale automation.
 */
class SingleTailscaleConstraintException(
    val existingProfileId: String,
    val existingProfileName: String
) : IllegalStateException(
    "Only one profile can use the Tailscale app, and $existingProfileName does. Choose Mullvad or WireGuard for this one."
)

/**
 * JSON [Serializer] for persisting [ProfileStore] inside Jetpack DataStore.
 * Automatically migrates v1 schema fields (`vpnTunnelOrNodeName` -> `tunnelName`,
 * `targetAppPackage` -> `mappedPackages`) so upgrading users never lose saved configuration.
 */
object ProfileStoreSerializer : Serializer<ProfileStore> {
    private val json = Json {
        prettyPrint = false
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override val defaultValue: ProfileStore = ProfileStore(
        schemaVersion = ProfileStore.CURRENT_SCHEMA_VERSION,
        initialized = false,
        profiles = emptyList()
    )

    override suspend fun readFrom(input: InputStream): ProfileStore {
        val raw = input.readBytes().decodeToString()
        if (raw.isBlank()) return defaultValue
        return try {
            val parsed = json.parseToJsonElement(raw)
            val migrated = migrateLegacyStoreJson(parsed)
            json.decodeFromJsonElement(ProfileStore.serializer(), migrated).withoutWgTunnel()
        } catch (ex: SerializationException) {
            throw CorruptionException("Unable to deserialize Tellyport profiles store", ex)
        } catch (ex: IllegalArgumentException) {
            throw CorruptionException("Unable to deserialize Tellyport profiles store", ex)
        }
    }

    private fun migrateLegacyStoreJson(element: JsonElement): JsonElement {
        val root = element as? JsonObject ?: return element
        val rawProfiles = root["profiles"] as? JsonArray ?: return buildJsonObject {
            root.forEach { (key, value) ->
                if (key == "activeSession") {
                    val backend = (value as? JsonObject)?.get("vpnBackend")?.let { (it as? JsonPrimitive)?.contentOrNull }
                    if (backend != "WINDSCRIBE") put(key, value)
                } else {
                    put(key, value)
                }
            }
        }

        // A package a profile already holds stays with it: an entry repaired into the same package
        // elsewhere is then dropped, so one package still belongs to one profile.
        val claimed = rawProfiles
            .flatMap { entry -> mappedPackagesOf(entry as? JsonObject ?: return@flatMap emptyList()) }
            .filter { it !in WRONG_PACKAGES && PackageNames.isValid(it) }
            .toMutableSet()
        val repairedProfiles = rawProfiles.map { entry ->
            val profileObj = entry as? JsonObject ?: return@map entry
            migrateLegacyProfileJson(profileObj, claimed)
        }
        // Before schema 3, a profile held one of a service's apps, so a phone missed Paramount+'s
        // phone app. Each gets its service's other apps once, where no other profile has them;
        // one removed after that stays removed: from schema 3, only the apps it didn't know are added.
        val version = (root["schemaVersion"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 1
        val addTwins = version < 4 && (root["initialized"] as? JsonPrimitive)?.contentOrNull == "true"
        // Every package a profile holds once repaired, a v1 targetAppPackage included, keeps its owner.
        if (addTwins) {
            repairedProfiles.forEach { entry -> (entry as? JsonObject)?.let { claimed += mappedPackagesOf(it) } }
        }
        val withApps = if (!addTwins) repairedProfiles else repairedProfiles.map { entry ->
            val profileObj = entry as? JsonObject ?: return@map entry
            withTwins(profileObj, claimed) { version < 3 || it in ADDED_IN_SCHEMA_4 }
        }
        // Before schema 5, every profile started with "Open an app when you activate" on, so a
        // saved "on" says nothing about what the user wants. It's turned off once.
        val openedAppsByDefault = version < 5
        val migratedProfiles = JsonArray(
            if (!openedAppsByDefault) withApps else withApps.map { entry ->
                val profileObj = entry as? JsonObject ?: return@map entry
                JsonObject(profileObj + ("autoLaunchApp" to JsonPrimitive(false)))
            }
        )

        return buildJsonObject {
            root.forEach { (key, value) ->
                when (key) {
                    "profiles" -> put("profiles", migratedProfiles)
                    "activeSession" -> {
                        val backend = (value as? JsonObject)?.get("vpnBackend")?.let { (it as? JsonPrimitive)?.contentOrNull }
                        if (backend != "WINDSCRIBE") put(key, value)
                    }
                    "schemaVersion" -> put(key, JsonPrimitive(maxOf(version, ProfileStore.CURRENT_SCHEMA_VERSION)))
                    else -> put(key, value)
                }
            }
        }
    }

    private fun withTwins(
        profile: JsonObject,
        claimed: MutableSet<String>,
        isNew: (String) -> Boolean
    ): JsonObject {
        val packages = mappedPackagesOf(profile)
        val added = packages.flatMap { ProfilePresets.twinsOf(it) }.distinct().filter { isNew(it) && claimed.add(it) }
        if (added.isEmpty()) return profile
        return buildJsonObject {
            profile.forEach { (key, value) -> put(key, value) }
            put("mappedPackages", JsonArray((packages + added).map { JsonPrimitive(it) }))
        }
    }

    /** The apps [profile] holds: its list, or v1's one `targetAppPackage`. */
    private fun mappedPackagesOf(profile: JsonObject): List<String> =
        savedPackagesOf(profile).ifEmpty {
            val target = (profile["targetAppPackage"] as? JsonPrimitive)?.contentOrNull?.trim()
            listOfNotNull(target?.ifEmpty { null })
        }

    private fun savedPackagesOf(profile: JsonObject): List<String> =
        (profile["mappedPackages"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()

    /**
     * [packages] as package names: BBC iPlayer and ITVX were seeded under ones that no app has, and an
     * entry can hold an app's package name pasted with other text. A repaired entry goes when
     * another profile has its package ([claimed], which takes the repaired ones in turn); one that
     * can't be repaired goes.
     */
    private fun repairedPackages(packages: List<String>, claimed: MutableSet<String>): List<String> {
        val own = packages.filter { it !in WRONG_PACKAGES && PackageNames.isValid(it) }.toSet()
        return packages.mapNotNull { pkg ->
            if (pkg in own) return@mapNotNull pkg
            val repaired = WRONG_PACKAGES[pkg] ?: PackageNames.clean(pkg)?.let { WRONG_PACKAGES[it] ?: it }
            repaired?.takeIf { it in own || claimed.add(it) }
        }.distinct()
    }

    private fun migrateLegacyProfileJson(profile: JsonObject, claimed: MutableSet<String>): JsonObject {
        val existingTunnel = (profile["tunnelName"] as? JsonPrimitive)?.contentOrNull?.trim()
        val legacyTunnel = (profile["vpnTunnelOrNodeName"] as? JsonPrimitive)?.contentOrNull?.trim()
        val legacyBackend = (profile["vpnBackend"] as? JsonPrimitive)?.contentOrNull

        val needsTunnelMigration = existingTunnel.isNullOrEmpty() && !legacyTunnel.isNullOrEmpty()
        val needsWindscribeMigration = legacyBackend == "WINDSCRIBE"
        val packages = repairedPackages(mappedPackagesOf(profile), claimed)
        val needsPackageMigration = packages != savedPackagesOf(profile)

        if (!needsTunnelMigration && !needsPackageMigration && !needsWindscribeMigration) {
            return profile
        }

        return buildJsonObject {
            profile.forEach { (key, value) ->
                put(key, value)
            }
            if (needsWindscribeMigration) {
                put("vpnBackend", JsonPrimitive(VpnBackend.UNCONFIGURED.name))
            }
            if (needsTunnelMigration) {
                put("tunnelName", JsonPrimitive(legacyTunnel))
            }
            if (needsPackageMigration) {
                put("mappedPackages", JsonArray(packages.map { JsonPrimitive(it) }))
            }
        }
    }

    /** Package names older presets gave apps, which no app on Google Play has, to the real ones. */
    private val WRONG_PACKAGES = mapOf(
        "uk.co.bbc.iplayer" to "bbc.iplayer.android",
        "com.itv.itvplayer" to "air.ITVMobilePlayer"
    )

    /** The TV apps of services that schema 3 took to have one app for phones and TVs. */
    private val ADDED_IN_SCHEMA_4 = setOf("com.google.android.youtube.tvunplugged", "au.com.ninenow.ctv")

    override suspend fun writeTo(t: ProfileStore, output: OutputStream) {
        val encoded = json.encodeToString(ProfileStore.serializer(), t)
        output.write(encoded.encodeToByteArray())
    }
}

/**
 * Repository managing user-configured [RegionalProfile] entries, active VPN session recovery,
 * auto-disconnect settings, WG Tunnel key, and boot diagnostics in Jetpack DataStore.
 */
class ProfileRepository(
    private val dataStore: DataStore<ProfileStore>,
    private val clock: () -> Long = System::currentTimeMillis
) {
    /** Outcome of applying a remote cloud sync pull with optimistic concurrency checking. */
    enum class PullApplyResult { APPLIED, STALE, FAILED }

    /** Called when an active WireGuard server is renamed (locally or via cloud sync). */
    @Volatile
    var onActiveWireGuardServerRenamed: ((oldName: String, newName: String, config: String) -> Unit)? = null

    private fun nextTimestamp(previous: Long): Long = maxOf(clock(), previous + 1L)

    val store: Flow<ProfileStore> = dataStore.data.map { current ->
        if (!current.initialized) {
            current.copy(profiles = ProfilePresets.defaultProfiles())
        } else {
            current
        }
    }

    val profiles: Flow<List<RegionalProfile>> = store.map { it.profiles }


    val activeSession: Flow<ActiveVpnSession?> = dataStore.data.map { it.activeSession }

    val autoDisconnectSettings: Flow<AutoDisconnectSettings> =
        dataStore.data.map { it.autoDisconnectSettings }

    val verifyEgressCountry: Flow<Boolean> =
        dataStore.data.map { it.verifyEgressCountry }

    val openAppsOnTap: Flow<Boolean> =
        dataStore.data.map { it.openAppsOnTap }

    val blockOnFailedCountryCheck: Flow<Boolean> =
        dataStore.data.map { it.blockOnFailedCountryCheck }

    val skipReputationPolicy: Flow<IpSkipPolicy> =
        dataStore.data.map { it.skipReputationPolicy }

    val skipStreamingPolicy: Flow<IpSkipPolicy> =
        dataStore.data.map { it.skipStreamingPolicy }

    val useLocalConnectionInRightCountry: Flow<Boolean> =
        dataStore.data.map { it.useLocalConnectionInRightCountry }

    val closeIncompatibleAppsOnSwitch: Flow<Boolean> =
        dataStore.data.map { it.closeIncompatibleAppsOnSwitch }

    val requestLocationAfterConnect: Flow<Boolean> =
        dataStore.data.map { it.requestLocationAfterConnect }

    val setTimeZoneWithShizuku: Flow<Boolean> =
        dataStore.data.map { it.setTimeZoneWithShizuku }

    val checkForUpdates: Flow<Boolean> =
        dataStore.data.map { it.checkForUpdates }

    val syncVpnSecrets: Flow<Boolean> =
        dataStore.data.map { it.syncVpnSecrets }

    val bootRecoveryDiagnostics: Flow<BootRecoveryDiagnostics?> =
        dataStore.data.map { it.bootRecoveryDiagnostics }

    suspend fun getStoreSnapshot(): ProfileStore = store.first()

    suspend fun getActiveSessionSnapshot(): ActiveVpnSession? = dataStore.data.first().activeSession

    suspend fun getProfilesSnapshot(): List<RegionalProfile> = profiles.first()

    suspend fun getAutoDisconnectSettingsSnapshot(): AutoDisconnectSettings =
        autoDisconnectSettings.first()

    suspend fun getVerifyEgressCountrySnapshot(): Boolean =
        verifyEgressCountry.first()

    suspend fun getBlockOnFailedCountryCheckSnapshot(): Boolean =
        blockOnFailedCountryCheck.first()

    suspend fun getUseIpv6Snapshot(): Boolean = dataStore.data.first().useIpv6

    suspend fun getSkipReputationPolicySnapshot(): IpSkipPolicy =
        skipReputationPolicy.first()

    suspend fun getSkipStreamingPolicySnapshot(): IpSkipPolicy =
        skipStreamingPolicy.first()

    suspend fun getUseLocalConnectionInRightCountrySnapshot(): Boolean =
        useLocalConnectionInRightCountry.first()

    suspend fun getCloseIncompatibleAppsOnSwitchSnapshot(): Boolean =
        closeIncompatibleAppsOnSwitch.first()

    suspend fun getRequestLocationAfterConnectSnapshot(): Boolean =
        requestLocationAfterConnect.first()

    suspend fun getSetTimeZoneWithShizukuSnapshot(): Boolean =
        setTimeZoneWithShizuku.first()

    suspend fun getCheckForUpdatesSnapshot(): Boolean =
        checkForUpdates.first()

    suspend fun getSyncVpnSecretsSnapshot(): Boolean =
        syncVpnSecrets.first()

    /**
     * Ensures the default agnostic profiles (New York, London, Sydney) are persisted on first run.
     */
    suspend fun ensureSeeded() {
        dataStore.updateData { current ->
            if (!current.initialized) {
                current.copy(
                    schemaVersion = ProfileStore.CURRENT_SCHEMA_VERSION,
                    initialized = true,
                    profiles = ProfilePresets.defaultProfiles()
                )
            } else {
                current
            }
        }
    }

    /**
     * Inserts or updates a profile, enforcing the single-[VpnBackend.TAILSCALE] constraint
     * across all persisted profiles.
     *
     * @throws SingleTailscaleConstraintException if another profile already uses [VpnBackend.TAILSCALE].
     */
    suspend fun upsertProfile(profile: RegionalProfile): Map<String, WireGuardServer> {
        val normalized = profile.copy(
            name = profile.name.trim(),
            regionCode = profile.regionCode.trim().uppercase(),
            tunnelName = profile.tunnelName?.trim()?.ifBlank { null },
            mappedPackages = profile.mappedPackages
                .mapNotNull { PackageNames.clean(it) }
                .distinct()
        )
        var renamedServers: Map<String, WireGuardServer> = emptyMap()

        updateSyncedData { current ->
            val baseList = if (!current.initialized) {
                ProfilePresets.defaultProfiles()
            } else {
                current.profiles
            }

            if (normalized.vpnBackend == VpnBackend.TAILSCALE) {
                val conflicting = baseList.firstOrNull {
                    it.id != normalized.id && it.vpnBackend == VpnBackend.TAILSCALE
                }
                if (conflicting != null) {
                    throw SingleTailscaleConstraintException(
                        existingProfileId = conflicting.id,
                        existingProfileName = conflicting.name
                    )
                }
            }

            val index = baseList.indexOfFirst { it.id == normalized.id }
            val previousServers = if (index >= 0) baseList[index].servers else emptyList()
            val updated = if (index >= 0) {
                baseList.toMutableList().apply { set(index, normalized) }
            } else {
                baseList + normalized
            }
            val serverRenames = renamedWireGuardServers(previousServers, normalized.servers)
            val updatedFriends = if (serverRenames.isEmpty()) {
                current.friends
            } else {
                current.friends.map { friend ->
                    val conn = friend.connection
                    val renamed = conn?.takeIf { it.profileId == normalized.id }?.let { serverRenames[it.name] }
                    if (renamed != null) friend.copy(connection = conn.copy(name = renamed)) else friend
                }
            }
            val updatedFriendChecks = if (serverRenames.isEmpty()) {
                current.friendChecks
            } else {
                current.friendChecks.mapValues { (_, check) ->
                    val renamed = if (check.connection.profileId == normalized.id) serverRenames[check.connection.name] else null
                    if (renamed != null) check.copy(connection = check.connection.copy(name = renamed)) else check
                }
            }
            val removedServerNames = if (serverRenames.isEmpty()) {
                emptySet()
            } else {
                previousServers
                    .filter { old ->
                        old.name !in serverRenames && normalized.servers.none {
                            it.name == old.name && wireGuardConfigKey(it.config) == wireGuardConfigKey(old.config)
                        }
                    }
                    .mapTo(HashSet()) { it.name }
            }
            val migratedRatings = if (serverRenames.isEmpty()) {
                current.serverRatings
            } else {
                val removedRatingKeys = removedServerNames.mapTo(HashSet()) {
                    serverRatingKey(VpnBackend.WIREGUARD, normalized.id, it)
                }
                val renamedKeys = serverRenames.entries.associate { (oldName, newName) ->
                    serverRatingKey(VpnBackend.WIREGUARD, normalized.id, oldName) to
                        serverRatingKey(VpnBackend.WIREGUARD, normalized.id, newName)
                }
                current.serverRatings.entries
                    .filterNot { (key, _) -> key in removedRatingKeys }
                    .associate { (key, value) -> (renamedKeys[key] ?: key) to value }
            }
            val migratedSpeedTests = if (serverRenames.isEmpty()) {
                current.savedSpeedTests
            } else {
                val speedKeyPrefix = "vpn:${VpnBackend.WIREGUARD.name}:${normalized.id}:"
                val removedSpeedKeys = removedServerNames.mapTo(HashSet()) { "$speedKeyPrefix$it" }
                val renamedSpeedKeys = serverRenames.entries.associate { (oldName, newName) ->
                    "$speedKeyPrefix$oldName" to "$speedKeyPrefix$newName"
                }
                current.savedSpeedTests.entries
                    .filterNot { (key, _) -> key in removedSpeedKeys }
                    .associate { (key, value) -> (renamedSpeedKeys[key] ?: key) to value }
            }
            val updatedSession = current.activeSession?.let { session ->
                val renamed = if (session.profileId == normalized.id) session.tunnelName?.let { serverRenames[it] } else null
                if (renamed != null) session.copy(tunnelName = renamed) else session
            }
            renamedServers = current.activeSession
                ?.takeIf { it.profileId == normalized.id }
                ?.tunnelName
                ?.let { oldName ->
                    serverRenames[oldName]?.let { newName ->
                        normalized.servers.firstOrNull { it.name == newName }?.let { mapOf(oldName to it) }
                    }
                }
                .orEmpty()
            val updatedLastServers = current.lastServers[normalized.id]
                ?.let { serverRenames[it] }
                ?.let { renamed -> current.lastServers + (normalized.id to renamed) }
                ?: current.lastServers
            val secretsStamp = if (previousServers != normalized.servers) {
                nextTimestamp(current.secretsUpdatedAtMillis)
            } else {
                current.secretsUpdatedAtMillis
            }
            current.copy(
                schemaVersion = ProfileStore.CURRENT_SCHEMA_VERSION,
                initialized = true,
                profiles = updated,
                activeSession = updatedSession,
                friends = updatedFriends,
                friendChecks = updatedFriendChecks,
                lastServers = updatedLastServers,
                savedSpeedTests = migratedSpeedTests,
                serverProviders = pruneServerProviders(current.serverProviders, updated),
                serverRatings = pruneWireGuardServerRatings(migratedRatings, updated),
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis),
                secretsUpdatedAtMillis = secretsStamp
            )
        }
        renamedServers.forEach { (oldName, server) ->
            onActiveWireGuardServerRenamed?.invoke(oldName, server.name, server.config)
        }
        return renamedServers
    }

    private fun removedWireGuardServerNames(
        previous: List<WireGuardServer>,
        next: List<WireGuardServer>,
        serverRenames: Map<String, String>
    ): Set<String> = previous
        .filter { old ->
            old.name !in serverRenames && next.none {
                it.name == old.name && wireGuardConfigKey(it.config) == wireGuardConfigKey(old.config)
            }
        }
        .mapTo(HashSet()) { it.name }

    private fun migrateWireGuardSpeedTests(
        savedSpeedTests: Map<String, SavedSpeedTest>,
        profileId: String,
        removedServerNames: Set<String>,
        serverRenames: Map<String, String>
    ): Map<String, SavedSpeedTest> {
        if (serverRenames.isEmpty()) return savedSpeedTests
        val speedKeyPrefix = "vpn:${VpnBackend.WIREGUARD.name}:$profileId:"
        val removedSpeedKeys = removedServerNames.mapTo(HashSet()) { "$speedKeyPrefix$it" }
        val renamedSpeedKeys = serverRenames.entries.associate { (oldName, newName) ->
            "$speedKeyPrefix$oldName" to "$speedKeyPrefix$newName"
        }
        return savedSpeedTests.entries
            .filterNot { (key, _) -> key in removedSpeedKeys }
            .associate { (key, value) -> (renamedSpeedKeys[key] ?: key) to value }
    }

    private fun renamedWireGuardServers(
        previous: List<WireGuardServer>,
        next: List<WireGuardServer>
    ): Map<String, String> {
        if (previous.isEmpty() || next.isEmpty()) return emptyMap()
        val remainingNext = next.toMutableList()
        val unmatchedPrevious = mutableListOf<WireGuardServer>()
        previous.forEach { old ->
            val oldKey = wireGuardConfigKey(old.config)
            val exactIndex = remainingNext.indexOfFirst {
                it.name == old.name && wireGuardConfigKey(it.config) == oldKey
            }
            if (exactIndex >= 0) {
                remainingNext.removeAt(exactIndex)
            } else {
                unmatchedPrevious += old
            }
        }
        if (unmatchedPrevious.isEmpty() || remainingNext.isEmpty()) return emptyMap()
        val nextByConfig = remainingNext.groupBy { wireGuardConfigKey(it.config) }
        val prevByConfig = unmatchedPrevious.groupBy { wireGuardConfigKey(it.config) }
        val renames = mutableMapOf<String, String>()
        prevByConfig.forEach { (configKey, prevMatches) ->
            val nextMatches = nextByConfig[configKey]
            if (prevMatches.size == 1 && nextMatches != null && nextMatches.size == 1) {
                val old = prevMatches.single()
                val replacement = nextMatches.single()
                if (replacement.name != old.name) {
                    renames[old.name] = replacement.name
                }
            }
        }
        return renames
    }

    /**
     * Atomically assigns [packageName] to a single profile ([targetProfileId]), or unmaps it
     * from all profiles when [targetProfileId] is `null`.
     *
     * Guarantees a package belongs to at most one profile at any time. If a non-null
     * [targetProfileId] does not exist in the store, leaves existing mappings untouched and
     * returns `false`.
     */
    suspend fun assignPackageToProfile(
        packageName: String,
        targetProfileId: String?
    ): Boolean {
        // Only a package name is saved: text pasted around one is trimmed off, anything else refused.
        val targetPkg = PackageNames.clean(packageName) ?: return false
        // A service's phone and TV apps move together, so it works the same on every device.
        val packages = listOf(targetPkg) + ProfilePresets.twinsOf(targetPkg)

        var updatedSuccessfully = false
        updateSyncedData { current ->
            val baseList = if (!current.initialized) {
                ProfilePresets.defaultProfiles()
            } else {
                current.profiles
            }

            if (targetProfileId != null && baseList.none { it.id == targetProfileId }) {
                updatedSuccessfully = false
                return@updateSyncedData current
            }

            val updatedProfiles = baseList.map { profile ->
                if (profile.id == targetProfileId) {
                    profile.copy(mappedPackages = (profile.mappedPackages + packages).distinct())
                } else {
                    val withoutPkg = profile.mappedPackages.filterNot { it in packages }
                    if (withoutPkg.size != profile.mappedPackages.size) {
                        profile.copy(mappedPackages = withoutPkg)
                    } else {
                        profile
                    }
                }
            }
            updatedSuccessfully = true
            current.copy(
                schemaVersion = ProfileStore.CURRENT_SCHEMA_VERSION,
                initialized = true,
                profiles = updatedProfiles,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
        return updatedSuccessfully
    }

    /**
     * Adds [packageName] (and its phone/TV twins) to [targetProfileId] if absent, or removes them
     * from [targetProfileId] if already present, leaving every other profile untouched.
     * Returns `true` if now mapped to [targetProfileId], `false` if removed, or `null` on invalid input.
     */
    suspend fun togglePackageInProfile(
        packageName: String,
        targetProfileId: String
    ): Boolean? {
        val targetPkg = PackageNames.clean(packageName) ?: return null
        val packages = listOf(targetPkg) + ProfilePresets.twinsOf(targetPkg)
        var added: Boolean? = null
        updateSyncedData { current ->
            val baseList = if (!current.initialized) ProfilePresets.defaultProfiles() else current.profiles
            if (baseList.none { it.id == targetProfileId }) return@updateSyncedData current
            val updatedProfiles = baseList.map { profile ->
                if (profile.id != targetProfileId) {
                    profile
                } else if (targetPkg in profile.mappedPackages) {
                    added = false
                    profile.copy(mappedPackages = profile.mappedPackages.filterNot { it in packages })
                } else {
                    added = true
                    profile.copy(mappedPackages = (profile.mappedPackages + packages).distinct())
                }
            }
            current.copy(
                schemaVersion = ProfileStore.CURRENT_SCHEMA_VERSION,
                initialized = true,
                profiles = updatedProfiles,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
        return added
    }

    /**
     * Deletes a profile by ID. Clears [ProfileStore.activeSession] if it referenced the deleted profile.
     */
    suspend fun deleteProfile(profileId: String) {
        updateSyncedData { current ->
            val baseList = if (!current.initialized) {
                ProfilePresets.defaultProfiles()
            } else {
                current.profiles
            }
            val removedHadServers = baseList.any { it.id == profileId && it.servers.isNotEmpty() }
            val updatedProfiles = baseList.filterNot { it.id == profileId }
            val updatedSession = current.activeSession?.takeUnless { it.profileId == profileId }
            current.copy(
                initialized = true,
                profiles = updatedProfiles,
                activeSession = updatedSession,
                serverProviders = pruneServerProviders(current.serverProviders, updatedProfiles),
                serverRatings = pruneWireGuardServerRatings(current.serverRatings, updatedProfiles),
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis),
                secretsUpdatedAtMillis = if (removedHadServers) {
                    nextTimestamp(current.secretsUpdatedAtMillis)
                } else {
                    current.secretsUpdatedAtMillis
                }
            )
        }
    }

    /** Reorders persisted profiles to match [orderedIds], keeping any unlisted profiles at the end. */
    suspend fun reorderProfiles(orderedIds: List<String>) {
        if (orderedIds.isEmpty()) return
        updateSyncedData { current ->
            val baseList = if (!current.initialized) {
                ProfilePresets.defaultProfiles()
            } else {
                current.profiles
            }
            if (baseList.size < 2) return@updateSyncedData current
            val byId = baseList.associateBy { it.id }
            val reordered = buildList(baseList.size) {
                val seen = HashSet<String>(baseList.size)
                orderedIds.forEach { id ->
                    if (seen.add(id)) {
                        byId[id]?.let(::add)
                    }
                }
                baseList.forEach { profile ->
                    if (seen.add(profile.id)) add(profile)
                }
            }
            if (reordered.map { it.id } == baseList.map { it.id }) {
                return@updateSyncedData current
            }
            current.copy(
                schemaVersion = ProfileStore.CURRENT_SCHEMA_VERSION,
                initialized = true,
                profiles = reordered,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    /**
     * Restores the built-in New York, London, and Sydney agnostic profiles.
     */
    suspend fun resetDefaults() {
        updateSyncedData { current ->
            val hadServers = current.profiles.any { it.servers.isNotEmpty() }
            val defaults = ProfilePresets.defaultProfiles()
            current.copy(
                schemaVersion = ProfileStore.CURRENT_SCHEMA_VERSION,
                initialized = true,
                profiles = defaults,
                activeSession = null,
                serverProviders = pruneServerProviders(current.serverProviders, defaults),
                serverRatings = pruneWireGuardServerRatings(current.serverRatings, defaults),
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis),
                secretsUpdatedAtMillis = if (hadServers) {
                    nextTimestamp(current.secretsUpdatedAtMillis)
                } else {
                    current.secretsUpdatedAtMillis
                }
            )
        }
    }

    /**
     * Replaces saved profiles (and optional auto-disconnect settings) from [backup], enforcing
     * all profile invariants (including single-[VpnBackend.TAILSCALE] and single-profile app
     * ownership) while preserving the device's existing WG Tunnel key and boot diagnostics.
     * The backup's friends are added, or put back as they were; friends it doesn't have stay.
     *
     * @throws ProfileBackupException if any profile or backup field is invalid.
     * @throws SingleTailscaleConstraintException if more than one profile uses [VpnBackend.TAILSCALE].
     */
    suspend fun importBackup(backup: ProfileBackup) {
        val validated = ProfileBackupCodec.validateAndNormalize(backup)
        updateSyncedData { current ->
            val existingServersById = current.profiles.associate { it.id to it.servers }
            val mergedProfiles = validated.profiles.map { profile ->
                if (profile.servers.isNotEmpty()) {
                    profile
                } else {
                    profile.copy(servers = existingServersById[profile.id].orEmpty())
                }
            }
            val oldServers = current.profiles.filter { it.servers.isNotEmpty() }.associate { it.id to it.servers }
            val newServers = mergedProfiles.filter { it.servers.isNotEmpty() }.associate { it.id to it.servers }
            val serversChanged = oldServers != newServers
            val restored = validated.friends.orEmpty()
            val restoredIds = restored.mapTo(HashSet()) { it.id }
            val friends = current.friends.filterNot { it.id in restoredIds } + restored
            val mergedRatings = pruneWireGuardServerRatings(
                current.serverRatings + validated.serverRatings.orEmpty(),
                mergedProfiles
            )
            val wireGuardPrefix = "vpn:${VpnBackend.WIREGUARD.name}:"
            val wgRatingsChanged = current.serverRatings.filterKeys { it.startsWith(wireGuardPrefix) } !=
                mergedRatings.filterKeys { it.startsWith(wireGuardPrefix) }
            current.copy(
                schemaVersion = ProfileStore.CURRENT_SCHEMA_VERSION,
                initialized = true,
                profiles = mergedProfiles,
                friends = friends,
                friendChecks = checksOf(friends, current.friendChecks),
                serverProviders = pruneServerProviders(current.serverProviders, mergedProfiles),
                serverRatings = mergedRatings,
                activeSession = null,
                autoDisconnectSettings = validated.autoDisconnectSettings ?: current.autoDisconnectSettings,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis),
                secretsUpdatedAtMillis = if (serversChanged || wgRatingsChanged) {
                    nextTimestamp(current.secretsUpdatedAtMillis)
                } else {
                    current.secretsUpdatedAtMillis
                }
            )
        }
    }

    val mullvad: Flow<MullvadDevice?> = dataStore.data.map { it.mullvad }

    suspend fun getMullvadSnapshot(): MullvadDevice? = dataStore.data.first().mullvad

    suspend fun setMullvad(device: MullvadDevice?) {
        updateSyncedData { current ->
            val previousRaw = if (current.secretsUpdatedAtMillis > 0L) {
                current.syncedMullvadAccountNumber
            } else {
                current.syncedMullvadAccountNumber ?: current.mullvad?.accountNumber
            }
            val previousAccount = previousRaw?.let { tv.tellyport.vpn.normalizeMullvadAccount(it) }
            val newAccount = device?.accountNumber?.let { tv.tellyport.vpn.normalizeMullvadAccount(it) }
            val accountChanged = previousAccount != newAccount
            current.copy(
                mullvad = device,
                syncedMullvadAccountNumber = newAccount,
                mullvadAutoRegisterFailedAccount = null,
                secretsUpdatedAtMillis = if (accountChanged) {
                    nextTimestamp(current.secretsUpdatedAtMillis)
                } else {
                    current.secretsUpdatedAtMillis
                }
            )
        }
    }

    /** Saves a Mullvad device registered from a synced account number without bumping [ProfileStore.secretsUpdatedAtMillis]. */
    suspend fun setMullvadFromSync(device: MullvadDevice) {
        dataStore.updateData { current ->
            current.copy(
                mullvad = device,
                syncedMullvadAccountNumber = tv.tellyport.vpn.normalizeMullvadAccount(device.accountNumber),
                mullvadAutoRegisterFailedAccount = null
            )
        }
    }

    /**
     * Atomically saves a synced Mullvad [device] only if [ProfileStore.syncVpnSecrets] is still on
     * and [ProfileStore.syncedMullvadAccountNumber] still matches [expectedAccount], preventing an
     * in-flight background registration from overwriting a newer manual sign-in, sign-out, or opt-out.
     */
    suspend fun setMullvadFromSyncIfMatching(device: MullvadDevice, expectedAccount: String): Boolean {
        val normalizedExpected = tv.tellyport.vpn.normalizeMullvadAccount(expectedAccount)
        var saved = false
        dataStore.updateData { current ->
            if (!current.syncVpnSecrets || current.syncedMullvadAccountNumber != normalizedExpected) {
                saved = false
                current
            } else {
                saved = true
                current.copy(
                    mullvad = device,
                    syncedMullvadAccountNumber = normalizedExpected,
                    mullvadAutoRegisterFailedAccount = null
                )
            }
        }
        return saved
    }

    /**
     * Remembers that automatic cloud-sync registration for [accountNumber] hit a permanent
     * Mullvad error (5-device limit or invalid account), suppressing automatic retries until
     * the user explicitly retries or the synced account changes.
     */
    suspend fun recordMullvadAutoRegisterFailedAccount(accountNumber: String) {
        val normalized = tv.tellyport.vpn.normalizeMullvadAccount(accountNumber) ?: return
        dataStore.updateData { current ->
            val localAccount = current.mullvad?.accountNumber?.let { tv.tellyport.vpn.normalizeMullvadAccount(it) }
            if (!current.syncVpnSecrets ||
                current.syncedMullvadAccountNumber != normalized ||
                localAccount == normalized ||
                current.mullvadAutoRegisterFailedAccount == normalized
            ) {
                current
            } else {
                current.copy(mullvadAutoRegisterFailedAccount = normalized)
            }
        }
    }

    /** Clears a remembered permanent Mullvad auto-registration failure for [accountNumber]. */
    suspend fun clearMullvadAutoRegisterFailedAccount(accountNumber: String) {
        val normalized = tv.tellyport.vpn.normalizeMullvadAccount(accountNumber) ?: return
        dataStore.updateData { current ->
            if (current.mullvadAutoRegisterFailedAccount == normalized) {
                current.copy(mullvadAutoRegisterFailedAccount = null)
            } else {
                current
            }
        }
    }

    /**
     * Forgets what belongs to the Google account on sign-out: its answer about syncing VPN
     * sign-ins, which would otherwise carry over to the next account, and a Mullvad account this
     * device never registered. The device's own sign-ins stay, so that offline edits don't later
     * erase them from Firestore upon signing back in.
     */
    suspend fun forgetSyncAccount() {
        dataStore.updateData { current ->
            current.copy(
                syncVpnSecrets = false,
                secretsEnabledAtMillis = 0L,
                secretsClearedAtMillis = 0L,
                syncedMullvadAccountNumber = current.mullvad?.accountNumber
                    ?.let { tv.tellyport.vpn.normalizeMullvadAccount(it) },
                mullvadAutoRegisterFailedAccount = null,
                syncedNordVpn = current.nordVpn,
                cloudSyncEstablishedUid = null
            )
        }
    }

    /** Records that [uid] has a confirmed remote `tellyport` document in Firestore. */
    suspend fun markCloudSyncEstablished(uid: String) {
        dataStore.updateData { current ->
            if (current.cloudSyncEstablishedUid == uid) current
            else current.copy(cloudSyncEstablishedUid = uid)
        }
    }

    suspend fun getMullvadRelaysSnapshot(): tv.tellyport.vpn.MullvadRelayList? = dataStore.data.first().mullvadRelays

    suspend fun setMullvadRelays(relays: tv.tellyport.vpn.MullvadRelayList) {
        dataStore.updateData { current -> current.copy(mullvadRelays = relays) }
    }

    val nordVpn: Flow<NordVpnAccount?> = dataStore.data.map { it.nordVpn }

    suspend fun getNordVpnSnapshot(): NordVpnAccount? = dataStore.data.first().nordVpn

    suspend fun setNordVpn(account: NordVpnAccount?) {
        updateSyncedData { current ->
            val changed = CloudSyncSecretsBundle.fromStore(current).nordVpn != account
            current.copy(
                nordVpn = account,
                syncedNordVpn = account,
                secretsUpdatedAtMillis = if (changed) {
                    nextTimestamp(current.secretsUpdatedAtMillis)
                } else {
                    current.secretsUpdatedAtMillis
                }
            )
        }
    }

    suspend fun getNordVpnRelaysSnapshot(): tv.tellyport.vpn.NordVpnRelayList? = dataStore.data.first().nordVpnRelays

    suspend fun setNordVpnRelays(relays: tv.tellyport.vpn.NordVpnRelayList) {
        dataStore.updateData { current -> current.copy(nordVpnRelays = relays) }
    }

    suspend fun getLastServerSnapshot(profileId: String): String? = dataStore.data.first().lastServers[profileId]

    suspend fun getAllLastServersSnapshot(): Set<String> = dataStore.data.first().lastServers.values.toSet()

    /** Remembers the server [profileId] last connected with, forgetting profiles that are gone. */
    suspend fun rememberServer(profileId: String, serverName: String) {
        dataStore.updateData { current ->
            val ids = current.profiles.mapTo(HashSet()) { it.id }
            current.copy(lastServers = current.lastServers.filterKeys { it in ids } + (profileId to serverName))
        }
    }

    /**
     * Remembers the egress network [provider] observed for a WireGuard config ([configKey]),
     * shortened for display. Multiple unsaved/draft configs checked before saving are all retained
     * until [upsertProfile] or [deleteProfile] prunes unused entries.
     */
    suspend fun rememberServerProvider(configKey: String, provider: String) {
        val cleanKey = configKey.trim()
        val cleanProvider = shortProviderName(provider)
        if (cleanKey.isEmpty() || cleanProvider.isEmpty()) return
        dataStore.updateData { current ->
            if (current.serverProviders[cleanKey] == cleanProvider) {
                return@updateData current
            }
            current.copy(serverProviders = current.serverProviders + (cleanKey to cleanProvider))
        }
    }

    private fun pruneServerProviders(
        providers: Map<String, String>,
        profiles: List<RegionalProfile>
    ): Map<String, String> {
        if (providers.isEmpty()) return providers
        val validKeys = buildSet {
            profiles.forEach { p -> p.servers.forEach { add(wireGuardConfigKey(it.config)) } }
        }
        return providers.filterKeys { it in validKeys }
    }

    private fun pruneWireGuardServerRatings(
        ratings: Map<String, ServerRating>,
        profiles: List<RegionalProfile>
    ): Map<String, ServerRating> {
        if (ratings.isEmpty()) return ratings
        val wireGuardPrefix = "vpn:${VpnBackend.WIREGUARD.name}:"
        val validWireGuardKeys = buildSet {
            profiles.forEach { p ->
                p.servers.forEach { add(serverRatingKey(VpnBackend.WIREGUARD, p.id, it.name)) }
            }
        }
        return ratings.filterKeys { key ->
            !key.startsWith(wireGuardPrefix) || key in validWireGuardKeys
        }
    }

    /** Adds [friend], or saves changes to them. */
    suspend fun saveFriend(friend: Friend) {
        val clean = friend.normalized()
        updateSyncedData { current ->
            val friends = if (current.friends.any { it.id == clean.id }) {
                current.friends.map { if (it.id == clean.id) clean else it }
            } else {
                current.friends + clean
            }
            current.copy(
                friends = friends,
                friendChecks = checksOf(friends, current.friendChecks),
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    suspend fun deleteFriend(friendId: String) {
        updateSyncedData { current ->
            val friends = current.friends.filterNot { it.id == friendId }
            current.copy(
                friends = friends,
                friendChecks = checksOf(friends, current.friendChecks),
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    /**
     * Notes on the friend whose connection it is, if any, whether [connection] [worked] just now
     * and where it came out. Repeats within the hour aren't saved: each save is a sync.
     */
    suspend fun recordConnectionResult(
        connection: FriendConnection,
        worked: Boolean,
        city: String? = null,
        countryCode: String? = null
    ) {
        if (dataStore.data.first().friends.none { it.connection == connection }) return
        updateSyncedData { current ->
            val known = checksOf(current.friends, current.friendChecks)
            val changed = current.friends.filter { it.connection == connection }.mapNotNull { friend ->
                val before = known[friend.id] ?: FriendCheck(connection)
                val after = before.with(worked, clock(), city, countryCode)
                if (before.isWorthSaving(after)) friend.id to after else null
            }
            if (changed.isEmpty()) {
                current
            } else {
                current.copy(
                    friendChecks = known + changed,
                    settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
                )
            }
        }
    }

    suspend fun setActiveSession(session: ActiveVpnSession?) {
        dataStore.updateData { current ->
            current.copy(activeSession = session)
        }
    }

    suspend fun getSwitchedWifiSnapshot(): SwitchedWifi? = dataStore.data.first().switchedWifi

    suspend fun setSwitchedWifi(switched: SwitchedWifi?) {
        dataStore.updateData { it.copy(switchedWifi = switched) }
    }

    suspend fun getSwitchedTimeZoneSnapshot(): String? = dataStore.data.first().switchedTimeZone

    suspend fun setSwitchedTimeZone(previousZoneId: String?) {
        dataStore.updateData { it.copy(switchedTimeZone = previousZoneId) }
    }

    suspend fun clearActiveSession() {
        setActiveSession(null)
    }

    /**
     * Clears [ProfileStore.activeSession] only if it still matches [lostNetworkHandle] (or either
     * handle is unknown), preventing a delayed `onVpnLost` callback from an older tunnel from
     * wiping out a newer VPN session that has already connected.
     */
    suspend fun clearActiveSessionIfHandleMatches(lostNetworkHandle: Long?) {
        dataStore.updateData { current ->
            val session = current.activeSession ?: return@updateData current
            if (lostNetworkHandle != null &&
                session.networkHandle != null &&
                session.networkHandle != lostNetworkHandle
            ) {
                current
            } else {
                current.copy(activeSession = null)
            }
        }
    }

    /**
     * Atomically updates only [ActiveVpnSession.exit] when the active session still matches
     * [profileId], [tunnelName], and [networkHandle]. Leaves [ActiveVpnSession.countryChecked]
     * untouched so a diagnostic refresh never bypasses region verification.
     */
    suspend fun updateActiveSessionExitIfMatches(
        profileId: String,
        tunnelName: String?,
        networkHandle: Long?,
        exit: VpnExit
    ) {
        dataStore.updateData { current ->
            val session = current.activeSession ?: return@updateData current
            if (session.profileId == profileId &&
                session.tunnelName == tunnelName &&
                session.networkHandle == networkHandle
            ) {
                current.copy(activeSession = session.copy(exit = exit))
            } else {
                current
            }
        }
    }

    suspend fun setAutoDisconnectSettings(enabled: Boolean, gracePeriodSeconds: Int) {
        val clampedGrace = gracePeriodSeconds.coerceIn(5, 600)
        updateSyncedData { current ->
            current.copy(
                autoDisconnectSettings = current.autoDisconnectSettings.copy(
                    enabled = enabled,
                    gracePeriodSeconds = clampedGrace
                ),
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    suspend fun setTurnOffWhenAppCloses(enabled: Boolean) {
        updateSyncedData { current ->
            current.copy(
                autoDisconnectSettings = current.autoDisconnectSettings.copy(whenAppCloses = enabled),
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    suspend fun setTurnOffWhenUnmappedAppOpens(enabled: Boolean) {
        updateSyncedData { current ->
            current.copy(
                autoDisconnectSettings = current.autoDisconnectSettings.copy(whenUnmappedAppOpens = enabled),
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    suspend fun setVerifyEgressCountry(enabled: Boolean) {
        updateSyncedData { current ->
            current.copy(
                verifyEgressCountry = enabled,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    suspend fun setStatusField(field: StatusField, shown: Boolean) {
        updateSyncedData { current ->
            current.copy(
                statusFields = if (shown) current.statusFields + field else current.statusFields - field,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    suspend fun setShowExitCountry(shown: Boolean) {
        updateSyncedData { current ->
            current.copy(
                showExitCountry = shown,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    suspend fun setShowIpReputation(shown: Boolean) {
        updateSyncedData { current ->
            current.copy(
                showIpReputation = shown,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    suspend fun setShowIpStreaming(shown: Boolean) {
        updateSyncedData { current ->
            current.copy(
                showIpStreaming = shown,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    suspend fun setShowSpeedQuality(shown: Boolean) {
        updateSyncedData { current ->
            current.copy(
                showSpeedQuality = shown,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    /** Saves the latest on-demand speed test for [connectionKey] on-device (capped at 32 most recent). */
    suspend fun saveSpeedTest(connectionKey: String, result: SavedSpeedTest) {
        dataStore.updateData { current ->
            val updated = (current.savedSpeedTests + (connectionKey to result))
                .entries
                .sortedByDescending { it.value.testedAtEpochMs }
                .take(MAX_SAVED_SPEED_TESTS)
                .associate { it.key to it.value }
            current.copy(savedSpeedTests = updated)
        }
    }

    /** Atomically moves a pending fallback speed test from [fromKey] to [toKey], removing [fromKey]. */
    suspend fun migrateSpeedTest(fromKey: String, toKey: String) {
        if (fromKey == toKey) return
        dataStore.updateData { current ->
            val fallback = current.savedSpeedTests[fromKey] ?: return@updateData current
            val existing = current.savedSpeedTests[toKey]
            val withoutFallback = current.savedSpeedTests - fromKey
            val merged = if (existing == null || fallback.testedAtEpochMs > existing.testedAtEpochMs) {
                withoutFallback + (toKey to fallback)
            } else {
                withoutFallback
            }
            val capped = merged.entries
                .sortedByDescending { it.value.testedAtEpochMs }
                .take(MAX_SAVED_SPEED_TESTS)
                .associate { it.key to it.value }
            current.copy(savedSpeedTests = capped)
        }
    }

    suspend fun getServerRatingsSnapshot(): Map<String, ServerRating> =
        dataStore.data.first().serverRatings

    suspend fun setServerRating(serverKey: String, rating: ServerRating?) {
        val cleanKey = serverKey.trim()
        if (cleanKey.isEmpty()) return
        val isWireGuard = cleanKey.startsWith("vpn:${VpnBackend.WIREGUARD.name}:")
        updateSyncedData { current ->
            val updated = if (rating == null) {
                current.serverRatings - cleanKey
            } else {
                current.serverRatings + (cleanKey to rating)
            }
            if (updated == current.serverRatings) {
                current
            } else {
                current.copy(
                    serverRatings = updated,
                    settingsUpdatedAtMillis = if (isWireGuard) {
                        current.settingsUpdatedAtMillis
                    } else {
                        nextTimestamp(current.settingsUpdatedAtMillis)
                    },
                    secretsUpdatedAtMillis = if (isWireGuard) {
                        nextTimestamp(current.secretsUpdatedAtMillis)
                    } else {
                        current.secretsUpdatedAtMillis
                    }
                )
            }
        }
    }

    suspend fun clearAllServerRatings() {
        val wireGuardPrefix = "vpn:${VpnBackend.WIREGUARD.name}:"
        updateSyncedData { current ->
            if (current.serverRatings.isEmpty()) {
                current
            } else {
                val hadWireGuard = current.serverRatings.keys.any { it.startsWith(wireGuardPrefix) }
                val hadPublic = current.serverRatings.keys.any { !it.startsWith(wireGuardPrefix) }
                current.copy(
                    serverRatings = emptyMap(),
                    settingsUpdatedAtMillis = if (hadPublic) {
                        nextTimestamp(current.settingsUpdatedAtMillis)
                    } else {
                        current.settingsUpdatedAtMillis
                    },
                    secretsUpdatedAtMillis = if (hadWireGuard) {
                        nextTimestamp(current.secretsUpdatedAtMillis)
                    } else {
                        current.secretsUpdatedAtMillis
                    }
                )
            }
        }
    }

    suspend fun setUseIpv6(enabled: Boolean) {
        updateSyncedData { current ->
            current.copy(
                useIpv6 = enabled,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    suspend fun setOpenAppsOnTap(enabled: Boolean) {
        updateSyncedData { current ->
            current.copy(
                openAppsOnTap = enabled,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    suspend fun setBlockOnFailedCountryCheck(enabled: Boolean) {
        updateSyncedData { current ->
            current.copy(
                blockOnFailedCountryCheck = enabled,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    suspend fun setSkipReputationPolicy(policy: IpSkipPolicy) {
        updateSyncedData { current ->
            current.copy(
                skipReputationPolicy = policy,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    suspend fun setSkipStreamingPolicy(policy: IpSkipPolicy) {
        updateSyncedData { current ->
            current.copy(
                skipStreamingPolicy = policy,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    suspend fun getIpApiIsKeySnapshot(): String? = dataStore.data.first().ipApiIsKey

    /** Saves or clears the optional device-only `ipapi.is` API key (never synced or backed up). */
    suspend fun setIpApiIsKey(key: String?) {
        val clean = tv.tellyport.vpn.normalizeIpApiIsKey(key)
        dataStore.updateData { current ->
            current.copy(ipApiIsKey = clean)
        }
    }

    suspend fun setUseLocalConnectionInRightCountry(enabled: Boolean) {
        updateSyncedData { current ->
            current.copy(
                useLocalConnectionInRightCountry = enabled,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    suspend fun setCloseIncompatibleAppsOnSwitch(enabled: Boolean) {
        updateSyncedData { current ->
            current.copy(
                closeIncompatibleAppsOnSwitch = enabled,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    suspend fun setRequestLocationAfterConnect(enabled: Boolean) {
        updateSyncedData { current ->
            current.copy(
                requestLocationAfterConnect = enabled,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    suspend fun setSetTimeZoneWithShizuku(enabled: Boolean) {
        updateSyncedData { current ->
            current.copy(
                setTimeZoneWithShizuku = enabled,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    suspend fun setCheckForUpdates(enabled: Boolean) {
        updateSyncedData { current ->
            current.copy(
                checkForUpdates = enabled,
                settingsUpdatedAtMillis = nextTimestamp(current.settingsUpdatedAtMillis)
            )
        }
    }

    /** Records the account's answer about syncing VPN sign-ins, later than any answer known here. */
    suspend fun setSyncVpnSecrets(enabled: Boolean) {
        dataStore.updateData { current ->
            when {
                !enabled -> current.withVpnSyncAnswer(
                    clearedAtMillis = nextTimestamp(maxOf(current.secretsClearedAtMillis, current.vpnSyncEnabledAtMillis))
                )
                current.syncVpnSecrets -> current.withVpnSyncAnswer().copy(mullvadAutoRegisterFailedAccount = null)
                else -> current.withVpnSyncAnswer(enabledAtMillis = nextTimestamp(current.secretsClearedAtMillis))
            }
        }
    }

    /** Marks whether the user skipped the initial Google sync prompt on this device (local-only). */
    suspend fun setCloudSyncSetupDismissed(dismissed: Boolean) {
        dataStore.updateData { current ->
            if (current.cloudSyncSetupDismissed == dismissed) {
                current
            } else {
                current.copy(cloudSyncSetupDismissed = dismissed)
            }
        }
    }

    /**
     * Records an explicit deletion of cloud VPN secrets so other synced devices turn off VPN
     * secrets sync instead of recreating the deleted document on their next sync.
     */
    suspend fun recordSecretsCleared(clearedAtMillis: Long) {
        dataStore.updateData { current -> current.withVpnSyncAnswer(clearedAtMillis = clearedAtMillis) }
    }

    /**
     * Records the timestamp assigned on a cloud settings push if no newer local edit occurred,
     * and applies any newer answer about VPN sign-in sync learned from the remote document during merge.
     */
    suspend fun markSettingsUpdatedAt(
        updatedAtMillis: Long,
        expectedUpdatedAtMillis: Long,
        secretsClearedAtMillis: Long = 0L,
        fieldUpdatedAt: Map<String, Long> = emptyMap(),
        secretsEnabledAtMillis: Long = 0L,
        establishedUid: String? = null
    ) {
        dataStore.updateData { current ->
            val sameRevision = current.settingsUpdatedAtMillis == expectedUpdatedAtMillis
            val nextSettingsStamp = if (sameRevision) updatedAtMillis else current.settingsUpdatedAtMillis
            val nextFieldStamps = if (sameRevision && fieldUpdatedAt.isNotEmpty()) {
                fieldUpdatedAt
            } else {
                current.settingsFieldUpdatedAt
            }
            current.copy(
                settingsUpdatedAtMillis = nextSettingsStamp,
                settingsFieldUpdatedAt = nextFieldStamps,
                cloudSyncEstablishedUid = establishedUid ?: current.cloudSyncEstablishedUid
            ).withVpnSyncAnswer(secretsEnabledAtMillis, secretsClearedAtMillis)
        }
    }

    /** Records the timestamp assigned on a secrets push if no newer local edit occurred in the meantime. */
    suspend fun markSecretsUpdatedAt(
        updatedAtMillis: Long,
        expectedUpdatedAtMillis: Long,
        fieldUpdatedAt: Map<String, Long> = emptyMap()
    ) {
        dataStore.updateData { current ->
            if (current.secretsUpdatedAtMillis == expectedUpdatedAtMillis) {
                val syncedAccount = if (current.secretsUpdatedAtMillis > 0L) {
                    current.syncedMullvadAccountNumber
                } else {
                    current.syncedMullvadAccountNumber
                        ?: current.mullvad?.accountNumber?.let { tv.tellyport.vpn.normalizeMullvadAccount(it) }
                }
                current.copy(
                    secretsUpdatedAtMillis = updatedAtMillis,
                    secretsFieldUpdatedAt = fieldUpdatedAt.ifEmpty { current.secretsFieldUpdatedAt },
                    syncedMullvadAccountNumber = syncedAccount,
                    mullvadAutoRegisterFailedAccount = current.mullvadAutoRegisterFailedAccount?.takeIf { it == syncedAccount },
                    syncedNordVpn = CloudSyncSecretsBundle.fromStore(current).nordVpn
                )
            } else {
                current
            }
        }
    }

    /**
     * Atomically applies a pulled or merged secret-free [bundle] if local [ProfileStore.settingsUpdatedAtMillis]
     * still matches [expectedUpdatedAtMillis], preserving existing per-profile WireGuard servers.
     */
    suspend fun applyPulledSettings(
        bundle: CloudSyncSettingsBundle,
        updatedAtMillis: Long,
        expectedUpdatedAtMillis: Long,
        fieldUpdatedAt: Map<String, Long> = emptyMap(),
        establishedUid: String? = null
    ): PullApplyResult {
        val clean = try {
            bundle.normalized()
        } catch (e: ProfileBackupException) {
            tv.tellyport.log.TellyportLog.failure(e, "sync: rejecting invalid pulled cloud settings bundle")
            return PullApplyResult.FAILED
        } catch (e: SingleTailscaleConstraintException) {
            tv.tellyport.log.TellyportLog.failure(e, "sync: rejecting pulled cloud settings with multiple external Tailscale profiles")
            return PullApplyResult.FAILED
        }
        var outcome = PullApplyResult.STALE
        dataStore.updateData { current ->
            if (current.settingsUpdatedAtMillis != expectedUpdatedAtMillis) {
                outcome = PullApplyResult.STALE
                return@updateData current
            }
            val existingServersById = current.profiles.associate { it.id to it.servers }
            val mergedProfiles = clean.profiles.map { profile ->
                profile.copy(servers = existingServersById[profile.id].orEmpty())
            }
            val keptIds = mergedProfiles.mapTo(HashSet()) { it.id }
            val updatedSession = current.activeSession?.takeIf { it.profileId in keptIds }
            val effectiveStamps = if (fieldUpdatedAt.isNotEmpty()) {
                fieldUpdatedAt
            } else {
                CloudSyncSettingsBundle.effectiveTimestamps(clean, clean.fieldUpdatedAt.orEmpty(), updatedAtMillis)
            }
            outcome = PullApplyResult.APPLIED
            current.copy(
                schemaVersion = ProfileStore.CURRENT_SCHEMA_VERSION,
                initialized = true,
                profiles = mergedProfiles,
                activeSession = updatedSession,
                autoDisconnectSettings = clean.autoDisconnectSettings,
                verifyEgressCountry = clean.verifyEgressCountry,
                blockOnFailedCountryCheck = clean.blockOnFailedCountryCheck,
                skipReputationPolicy = clean.skipReputationPolicy,
                skipStreamingPolicy = clean.skipStreamingPolicy,
                useLocalConnectionInRightCountry = clean.useLocalConnectionInRightCountry,
                closeIncompatibleAppsOnSwitch = clean.closeIncompatibleAppsOnSwitch,
                requestLocationAfterConnect = clean.requestLocationAfterConnect,
                setTimeZoneWithShizuku = clean.setTimeZoneWithShizuku,
                openAppsOnTap = clean.openAppsOnTap,
                statusFields = clean.statusFields,
                showExitCountry = clean.showExitCountry,
                showIpReputation = clean.showIpReputation,
                showIpStreaming = clean.showIpStreaming,
                showSpeedQuality = clean.showSpeedQuality,
                useIpv6 = clean.useIpv6,
                checkForUpdates = clean.checkForUpdates,
                serverRatings = pruneWireGuardServerRatings(
                    current.serverRatings.filterKeys { it.startsWith("vpn:${VpnBackend.WIREGUARD.name}:") },
                    mergedProfiles
                ) + clean.serverRatings,
                friends = clean.friends,
                friendChecks = clean.friendChecks,
                settingsUpdatedAtMillis = updatedAtMillis,
                settingsFieldUpdatedAt = effectiveStamps,
                cloudSyncEstablishedUid = establishedUid ?: current.cloudSyncEstablishedUid
            ).withVpnSyncAnswer(clean.secretsEnabledAtMillis, clean.secretsClearedAtMillis)
        }
        return outcome
    }

    /**
     * Atomically applies pulled or merged WireGuard configs, NordVPN key and portable Mullvad account number from [bundle]
     * if local [ProfileStore.secretsUpdatedAtMillis] still matches [expectedUpdatedAtMillis].
     * Per-device Mullvad keypair registration happens separately so a registration failure cannot
     * wipe the synced account number on later config edits.
     */
    suspend fun applyPulledSecrets(
        bundle: CloudSyncSecretsBundle,
        updatedAtMillis: Long,
        expectedUpdatedAtMillis: Long,
        fieldUpdatedAt: Map<String, Long> = emptyMap()
    ): PullApplyResult {
        val clean = bundle.normalized()
        var outcome = PullApplyResult.STALE
        var activeRenamed: Pair<String, WireGuardServer>? = null
        dataStore.updateData { current ->
            if (current.secretsUpdatedAtMillis != expectedUpdatedAtMillis) {
                outcome = PullApplyResult.STALE
                return@updateData current
            }
            val baseList = if (!current.initialized) ProfilePresets.defaultProfiles() else current.profiles
            val updatedProfiles = baseList.map { profile ->
                val syncedServers = clean.wireGuardServersByProfileId[profile.id].orEmpty()
                if (profile.servers == syncedServers) profile else profile.copy(servers = syncedServers)
            }
            var updatedSession = current.activeSession
            var updatedLastServers = current.lastServers
            var migratedSpeedTests = current.savedSpeedTests
            baseList.forEachIndexed { index, previous ->
                val next = updatedProfiles[index]
                if (previous.servers == next.servers) return@forEachIndexed
                val serverRenames = renamedWireGuardServers(previous.servers, next.servers)
                if (serverRenames.isEmpty()) return@forEachIndexed
                val removedNames = removedWireGuardServerNames(previous.servers, next.servers, serverRenames)
                migratedSpeedTests = migrateWireGuardSpeedTests(
                    migratedSpeedTests,
                    next.id,
                    removedNames,
                    serverRenames
                )
                updatedLastServers[next.id]?.let { serverRenames[it] }?.let { renamed ->
                    updatedLastServers = updatedLastServers + (next.id to renamed)
                }
                val session = updatedSession
                if (session != null && session.profileId == next.id) {
                    val oldName = session.tunnelName
                    val newName = oldName?.let { serverRenames[it] }
                    if (oldName != null && newName != null) {
                        updatedSession = session.copy(tunnelName = newName)
                        next.servers.firstOrNull { it.name == newName }?.let {
                            activeRenamed = oldName to it
                        }
                    }
                }
            }
            val effectiveStamps = if (fieldUpdatedAt.isNotEmpty()) {
                fieldUpdatedAt
            } else {
                CloudSyncSecretsBundle.effectiveTimestamps(clean, clean.fieldUpdatedAt.orEmpty(), updatedAtMillis)
            }
            val nonWireGuardRatings = current.serverRatings.filterKeys {
                !it.startsWith("vpn:${VpnBackend.WIREGUARD.name}:")
            }
            val syncedWireGuardRatings = pruneWireGuardServerRatings(clean.wireGuardServerRatings, updatedProfiles)
            outcome = PullApplyResult.APPLIED
            current.copy(
                schemaVersion = ProfileStore.CURRENT_SCHEMA_VERSION,
                initialized = true,
                profiles = updatedProfiles,
                activeSession = updatedSession,
                lastServers = updatedLastServers,
                savedSpeedTests = migratedSpeedTests,
                serverRatings = nonWireGuardRatings + syncedWireGuardRatings,
                syncedMullvadAccountNumber = clean.mullvadAccountNumber,
                mullvadAutoRegisterFailedAccount = current.mullvadAutoRegisterFailedAccount?.takeIf {
                    it == clean.mullvadAccountNumber
                },
                nordVpn = clean.nordVpn ?: current.nordVpn,
                syncedNordVpn = clean.nordVpn,
                secretsUpdatedAtMillis = updatedAtMillis,
                secretsFieldUpdatedAt = effectiveStamps
            )
        }
        if (outcome == PullApplyResult.APPLIED) {
            activeRenamed?.let { (oldName, server) ->
                onActiveWireGuardServerRenamed?.invoke(oldName, server.name, server.config)
            }
        }
        return outcome
    }

    private suspend fun updateSyncedData(transform: (ProfileStore) -> ProfileStore): ProfileStore =
        dataStore.updateData { current ->
            val next = transform(current)
            var stamped = next
            if (next.settingsUpdatedAtMillis > current.settingsUpdatedAtMillis) {
                val before = CloudSyncSettingsBundle.fromStore(current)
                val after = CloudSyncSettingsBundle.fromStore(next)
                val changed = CloudSyncSettingsBundle.changedFields(before, after)
                if (changed.isNotEmpty()) {
                    val base = CloudSyncSettingsBundle.effectiveTimestamps(
                        before,
                        current.settingsFieldUpdatedAt,
                        current.settingsUpdatedAtMillis
                    )
                    stamped = stamped.copy(
                        settingsFieldUpdatedAt = base + changed.associateWith { next.settingsUpdatedAtMillis }
                    )
                }
            }
            if (next.secretsUpdatedAtMillis > current.secretsUpdatedAtMillis) {
                val before = CloudSyncSecretsBundle.fromStore(current)
                val after = CloudSyncSecretsBundle.fromStore(next)
                val changed = CloudSyncSecretsBundle.changedFields(before, after)
                if (changed.isNotEmpty()) {
                    val base = CloudSyncSecretsBundle.effectiveTimestamps(
                        before,
                        current.secretsFieldUpdatedAt,
                        current.secretsUpdatedAtMillis
                    )
                    stamped = stamped.copy(
                        // Once stamped, the synced copy is what counts, so it must hold the sign-in.
                        syncedNordVpn = after.nordVpn,
                        secretsFieldUpdatedAt = base + changed.associateWith { next.secretsUpdatedAtMillis }
                    )
                }
            }
            stamped
        }

    suspend fun recordBootRecoveryDiagnostics(diagnostics: BootRecoveryDiagnostics) {
        dataStore.updateData { current ->
            current.copy(bootRecoveryDiagnostics = diagnostics)
        }
    }

    /**
     * Looks up the [RegionalProfile] mapped to [packageName], or `null` if unmapped.
     */
    suspend fun findProfileForPackage(packageName: String): RegionalProfile? {
        return findProfileForPackage(getProfilesSnapshot(), packageName)
    }

    companion object {
        private const val DATA_STORE_FILE_NAME = "tellyport_profiles.json"

        const val SINGLE_TAILSCALE_MESSAGE =
            "Only one profile can use the Tailscale app. Choose Mullvad or WireGuard for the others."

        /**
         * Pure package-to-profile matcher used by both [ProfileRepository] and
         * [tv.tellyport.accessibility.AppLaunchInterceptionEngine].
         */
        fun findProfilesForPackage(
            profiles: List<RegionalProfile>,
            packageName: String?
        ): List<RegionalProfile> {
            val target = packageName?.trim().orEmpty()
            if (target.isEmpty()) return emptyList()
            return profiles.filter { profile ->
                profile.mappedPackages.any { it.equals(target, ignoreCase = false) }
            }
        }

        fun findProfileForPackage(
            profiles: List<RegionalProfile>,
            packageName: String?
        ): RegionalProfile? = findProfilesForPackage(profiles, packageName).firstOrNull()

        /**
         * Finds an existing profile using [VpnBackend.TAILSCALE], optionally excluding [excludingProfileId].
         */
        fun findTailscaleProfile(
            profiles: List<RegionalProfile>,
            excludingProfileId: String? = null
        ): RegionalProfile? {
            return profiles.firstOrNull {
                it.vpnBackend == VpnBackend.TAILSCALE && it.id != excludingProfileId
            }
        }

        fun create(
            context: Context,
            scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        ): ProfileRepository {
            val dataStore = DataStoreFactory.create(
                serializer = ProfileStoreSerializer,
                corruptionHandler = ReplaceFileCorruptionHandler {
                    ProfileStore(
                        schemaVersion = ProfileStore.CURRENT_SCHEMA_VERSION,
                        initialized = true,
                        profiles = ProfilePresets.defaultProfiles()
                    )
                },
                scope = scope,
                produceFile = { context.applicationContext.dataStoreFile(DATA_STORE_FILE_NAME) }
            )
            return ProfileRepository(dataStore)
        }

        private const val MAX_SAVED_SPEED_TESTS = 32
    }
}

/** [ProfileStore] as it is now that WG Tunnel is gone: see [RegionalProfile.withoutWgTunnel]. */
internal fun ProfileStore.withoutWgTunnel(): ProfileStore {
    if (profiles.none { it.vpnBackend == VpnBackend.WG_TUNNEL } && activeSession?.vpnBackend != VpnBackend.WG_TUNNEL) {
        return this
    }
    return copy(
        profiles = profiles.map { it.withoutWgTunnel() },
        activeSession = activeSession?.takeIf { it.vpnBackend != VpnBackend.WG_TUNNEL }
    )
}
