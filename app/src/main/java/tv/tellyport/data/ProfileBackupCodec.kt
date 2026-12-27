package tv.tellyport.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import java.util.UUID

/**
 * Thrown when a profile backup JSON payload cannot be parsed or fails validation.
 */
class ProfileBackupException(message: String, cause: Throwable? = null) :
    IllegalArgumentException(message, cause)

/**
 * Portable backup of regional profiles, app mappings, friends, and optional auto-disconnect preferences.
 *
 * Intentionally excludes device-local secrets and runtime state (the Mullvad sign-in, WireGuard
 * configs, which hold private keys, `activeSession`, and `bootRecoveryDiagnostics`) so backups are
 * safe to share across TVs. A WireGuard profile comes back without its servers.
 */
@Serializable
data class ProfileBackup(
    val formatVersion: Int = CURRENT_FORMAT_VERSION,
    val profiles: List<RegionalProfile>,
    val autoDisconnectSettings: AutoDisconnectSettings? = null,
    /** The Friends list, without how their connections did; null in a backup from before it. */
    val friends: List<Friend>? = null,
    /** Public Mullvad/NordVPN server ratings (WireGuard ratings stay out of secret-free backups); null in older backups. */
    val serverRatings: Map<String, ServerRating>? = null
) {
    companion object {
        const val CURRENT_FORMAT_VERSION = 1
    }
}

/**
 * Encodes and validates JSON backups of [RegionalProfile] lists and app mappings.
 */
object ProfileBackupCodec {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /**
     * Serializes [profiles], [autoDisconnectSettings], [friends], and public [serverRatings]
     * to portable JSON without secrets.
     */
    fun exportJson(
        profiles: List<RegionalProfile>,
        autoDisconnectSettings: AutoDisconnectSettings? = null,
        friends: List<Friend>? = null,
        serverRatings: Map<String, ServerRating>? = null
    ): String {
        val publicRatings = serverRatings
            ?.filterKeys { it.isNotBlank() && !it.startsWith("vpn:${VpnBackend.WIREGUARD.name}:") }
            ?.toSortedMap()
            ?.toMap()
        val backup = ProfileBackup(
            formatVersion = ProfileBackup.CURRENT_FORMAT_VERSION,
            profiles = profiles.map { it.copy(servers = emptyList()) },
            autoDisconnectSettings = autoDisconnectSettings,
            friends = friends,
            serverRatings = publicRatings
        )
        return json.encodeToString(ProfileBackup.serializer(), backup)
    }

    /**
     * Parses, normalizes, and validates a [ProfileBackup] JSON string.
     *
     * Enforces:
     * - Supported format version (`1..CURRENT_FORMAT_VERSION`).
     * - Non-empty profile list with valid names, region codes, finite coordinates, and positive accuracy.
     * - Single-[VpnBackend.TAILSCALE] constraint across all imported profiles.
     * - Single-profile ownership per mapped package (earlier profile keeps ownership if duplicated).
     *
     * @throws ProfileBackupException if JSON is malformed or any profile fails validation.
     * @throws SingleTailscaleConstraintException if more than one profile uses [VpnBackend.TAILSCALE].
     */
    fun parseBackupJson(rawJson: String): ProfileBackup {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            throw ProfileBackupException("Backup JSON is empty.")
        }

        val decoded = try {
            val element = json.parseToJsonElement(trimmed)
            json.decodeFromJsonElement(ProfileBackup.serializer(), migrateLegacyBackupJson(element))
        } catch (ex: SerializationException) {
            throw ProfileBackupException("Invalid backup JSON format.", ex)
        } catch (ex: IllegalArgumentException) {
            throw ProfileBackupException("Invalid backup JSON format.", ex)
        }

        return validateAndNormalize(decoded)
    }

    private fun migrateLegacyBackupJson(element: kotlinx.serialization.json.JsonElement): kotlinx.serialization.json.JsonElement {
        val root = element as? kotlinx.serialization.json.JsonObject ?: return element
        val rawProfiles = root["profiles"] as? kotlinx.serialization.json.JsonArray ?: return root
        val migratedProfiles = kotlinx.serialization.json.JsonArray(
            rawProfiles.map { entry ->
                val obj = entry as? kotlinx.serialization.json.JsonObject ?: return@map entry
                val backend = (obj["vpnBackend"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
                if (backend == "WINDSCRIBE") {
                    kotlinx.serialization.json.JsonObject(
                        obj + ("vpnBackend" to kotlinx.serialization.json.JsonPrimitive(VpnBackend.UNCONFIGURED.name))
                    )
                } else {
                    obj
                }
            }
        )
        return kotlinx.serialization.json.JsonObject(root + ("profiles" to migratedProfiles))
    }

    /**
     * Validates and normalizes an already-constructed [ProfileBackup], enforcing format version,
     * coordinate bounds, single-[VpnBackend.TAILSCALE] ownership, single-profile package
     * ownership, and clamped auto-disconnect grace period.
     *
     * @throws ProfileBackupException if any profile or format field is invalid.
     * @throws SingleTailscaleConstraintException if more than one profile uses [VpnBackend.TAILSCALE].
     */
    fun validateAndNormalize(decoded: ProfileBackup): ProfileBackup {
        if (decoded.formatVersion < 1 || decoded.formatVersion > ProfileBackup.CURRENT_FORMAT_VERSION) {
            throw ProfileBackupException(
                "Unsupported backup format version ${decoded.formatVersion}."
            )
        }
        if (decoded.profiles.isEmpty()) {
            throw ProfileBackupException("Backup contains no profiles.")
        }

        val seenIds = mutableSetOf<String>()
        var tailscaleProfile: RegionalProfile? = null

        val validatedProfiles = decoded.profiles.mapIndexed { index, raw ->
            val label = "Profile #${index + 1}"
            val name = raw.name.trim()
            if (name.isEmpty()) {
                throw ProfileBackupException("$label is missing a name.")
            }
            val regionCode = raw.regionCode.trim().uppercase()
            if (regionCode.isEmpty()) {
                throw ProfileBackupException("\"$name\" is missing a region code.")
            }
            if (!raw.latitude.isFinite() || raw.latitude !in -90.0..90.0) {
                throw ProfileBackupException("\"$name\" has an invalid latitude.")
            }
            if (!raw.longitude.isFinite() || raw.longitude !in -180.0..180.0) {
                throw ProfileBackupException("\"$name\" has an invalid longitude.")
            }
            if (!raw.altitude.isFinite()) {
                throw ProfileBackupException("\"$name\" has an invalid altitude.")
            }
            if (!raw.accuracyMeters.isFinite() || raw.accuracyMeters <= 0f) {
                throw ProfileBackupException("\"$name\" has an invalid accuracy.")
            }

            val id = raw.id.trim().takeIf { it.isNotEmpty() && seenIds.add(it) }
                ?: UUID.randomUUID().toString().also { seenIds.add(it) }

            val uniquePackages = raw.mappedPackages
                .mapNotNull { PackageNames.clean(it) }
                .distinct()

            val normalized = raw.withoutWgTunnel().copy(
                id = id,
                name = name,
                regionCode = regionCode,
                tunnelName = raw.withoutWgTunnel().tunnelName?.trim()?.ifBlank { null },
                mappedPackages = uniquePackages,
                icon = normalizeProfileIcon(raw.icon)
            )

            if (normalized.vpnBackend == VpnBackend.TAILSCALE) {
                val existing = tailscaleProfile
                if (existing != null) {
                    throw SingleTailscaleConstraintException(
                        existingProfileId = existing.id,
                        existingProfileName = existing.name
                    )
                }
                tailscaleProfile = normalized
            }

            normalized
        }

        val normalizedAutoDisconnect = decoded.autoDisconnectSettings?.let { settings ->
            settings.copy(gracePeriodSeconds = settings.gracePeriodSeconds.coerceIn(5, 600))
        }

        return ProfileBackup(
            formatVersion = ProfileBackup.CURRENT_FORMAT_VERSION,
            profiles = validatedProfiles,
            autoDisconnectSettings = normalizedAutoDisconnect,
            friends = decoded.friends?.map { it.normalized() }
                ?.filter { it.id.isNotEmpty() && it.name.isNotEmpty() }
                ?.distinctBy { it.id },
            serverRatings = decoded.serverRatings
                ?.mapKeys { (k, _) -> k.trim() }
                ?.filterKeys { it.isNotEmpty() && !it.startsWith("vpn:${VpnBackend.WIREGUARD.name}:") }
                ?.toSortedMap()
                ?.toMap()
        )
    }
}
