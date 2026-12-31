package tv.tellyport.data

import kotlinx.serialization.Serializable
import java.util.UUID

/**
 * User-configurable regional profile coordinating VPN backend, mock coordinates,
 * and mapped streaming app packages for zero-touch interception & launching.
 */
@Serializable
data class RegionalProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val regionCode: String,
    val latitude: Double,
    val longitude: Double,
    val altitude: Double = 15.0,
    val accuracyMeters: Float = 5.0f,
    val vpnBackend: VpnBackend = VpnBackend.UNCONFIGURED,
    val tunnelName: String? = null,
    val mappedPackages: List<String> = emptyList(),
    /** Whether Activate on the main screen also opens one of the profile's apps. */
    val autoLaunchApp: Boolean = false,
    /**
     * Whether switching to this profile sets the mock location. When false, the profile only
     * switches the VPN and stops any mock location, so apps see the device's real location.
     */
    val setLocation: Boolean = true,
    /** For [VpnBackend.WIREGUARD]: the profile's servers, tried in order. Never logged or backed up. */
    val servers: List<WireGuardServer> = emptyList(),
    /** For [VpnBackend.MULLVAD]: the Mullvad city, as Mullvad names it (`us-nyc`). */
    val mullvadLocation: String? = null,
    /** For [VpnBackend.MULLVAD]: only this provider's servers (`xtom`), or null for any. */
    val mullvadProvider: String? = null,
    /** For [VpnBackend.NORDVPN]: the NordVPN city (`gb-london`, `us-new-york`). */
    val nordVpnLocation: String? = null,
    /** For [VpnBackend.NORDVPN]: a specific Dedicated IP server hostname (`us2943.nordvpn.com`), or null for standard city servers. */
    val nordVpnDedicatedServer: String? = null,
    /** Optional custom icon/emoji shown for this profile; null uses the country's flag. */
    val icon: String? = null
) {
    /**
     * This profile as it is now that WG Tunnel is gone: one that used it waits for a VPN to be
     * chosen again, keeping its name, place and apps. WG Tunnel never shared its configs, so
     * there's nothing to carry over.
     */
    fun withoutWgTunnel(): RegionalProfile =
        if (vpnBackend == VpnBackend.WG_TUNNEL) copy(vpnBackend = VpnBackend.UNCONFIGURED, tunnelName = null) else this

    /** Uses Tellyport's own WireGuard tunnel rather than another app's. */
    val usesBuiltInWireGuard: Boolean
        get() = vpnBackend.usesBuiltInWireGuard

    /** Whether [serverName], a running built-in tunnel, is one of this profile's servers. */
    fun ownsServer(serverName: String?): Boolean {
        val name = serverName?.trim()?.ifEmpty { null } ?: return false
        return when (vpnBackend) {
            VpnBackend.WIREGUARD -> servers.any { it.name == name }
            VpnBackend.MULLVAD -> mullvadLocation?.let { name.startsWith("$it-") } == true
            VpnBackend.NORDVPN -> nordVpnDedicatedServer?.let { dedicated ->
                name.equals(dedicated, ignoreCase = true)
            } ?: nordVpnLocation?.let { loc ->
                val countryPrefix = loc.substringBefore('-').lowercase(java.util.Locale.US)
                val normalized = if (countryPrefix == "gb") "uk" else countryPrefix
                name.lowercase(java.util.Locale.US).startsWith(normalized) && name.endsWith(".nordvpn.com")
            } == true
            else -> false
        }
    }

    /**
     * Convenience accessor for the primary mapped package used when manually activating
     * a profile from the dashboard.
     */
    val primaryTargetPackage: String?
        get() = mappedPackages.firstOrNull { it.isNotBlank() }?.trim()

    /** The icon shown for this profile: its custom icon, or else its country's flag. */
    fun displayIcon(): String? = normalizeProfileIcon(icon) ?: countryFlag(regionCode)

    /** The profile's icon and name together (e.g. "🇬🇧 London"), or just its name if no icon applies. */
    fun displayLabel(): String = formatProfileLabel(displayIcon(), name)
}

/** Combines an optional profile icon/emoji with [name] (e.g. "🇬🇧 London"). */
fun formatProfileLabel(icon: String?, name: String): String {
    val cleanIcon = normalizeProfileIcon(icon)
    val cleanName = name.trim()
    return when {
        cleanIcon != null && cleanName.isNotEmpty() -> "$cleanIcon $cleanName"
        cleanName.isNotEmpty() -> cleanName
        cleanIcon != null -> cleanIcon
        else -> ""
    }
}

private const val MAX_PROFILE_ICON_CHARS = 16

/**
 * The flag emoji for a two-letter country code, or null for anything else. "UK", as profiles and
 * app names write it, is the flag of "GB".
 */
fun countryFlag(code: String?): String? {
    val upper = code?.trim()?.uppercase(java.util.Locale.US) ?: return null
    if (upper.length != 2 || upper.any { it !in 'A'..'Z' }) return null
    val iso = if (upper == "UK") "GB" else upper
    return iso.map { Character.toChars(0x1F1E6 + (it - 'A')).concatToString() }.joinToString("")
}

/** Cleans an optional custom profile icon: strips control characters, trims, and caps length safely. */
fun normalizeProfileIcon(raw: String?): String? {
    val cleaned = raw
        ?.filterNot { it.isISOControl() }
        ?.trim()
        ?.ifEmpty { null }
        ?: return null
    if (cleaned.length <= MAX_PROFILE_ICON_CHARS) return cleaned
    val end = if (Character.isHighSurrogate(cleaned[MAX_PROFILE_ICON_CHARS - 1])) {
        MAX_PROFILE_ICON_CHARS - 1
    } else {
        MAX_PROFILE_ICON_CHARS
    }
    return cleaned.substring(0, end).trim().ifEmpty { null }
}

/** A WireGuard config, named the way the user or the provider named it (`us-nyc-wg-301`). */
@Serializable
data class WireGuardServer(val name: String, val config: String)

/**
 * This device as Mullvad knows it: the account it signed in with and the WireGuard key it
 * registered. All of it stays on the device; the account number and key are never logged.
 */
@Serializable
data class MullvadDevice(
    val accountNumber: String,
    val deviceId: String,
    /** Mullvad's name for the device, such as "Happy Seal", to find it on Mullvad's site. */
    val deviceName: String,
    val privateKey: String,
    val ipv4Address: String,
    val ipv6Address: String? = null
)

/**
 * This device's NordVPN WireGuard (NordLynx) credentials fetched from an Access Token.
 * Leaves the device only with [ProfileStore.syncVpnSecrets] on; the private key is never logged
 * or included in plain backups.
 */
@Serializable
data class NordVpnAccount(
    val privateKey: String,
    /** NordVPN server IDs assigned to this account's active Dedicated IP add-ons, if any. */
    val dedicatedServerIds: List<Long> = emptyList()
)

/**
 * Persisted active VPN session rehydrated across process restarts / cold starts.
 */
@Serializable
data class ActiveVpnSession(
    val profileId: String,
    val vpnBackend: VpnBackend,
    val tunnelName: String? = null,
    val networkHandle: Long? = null,
    val activatedAtEpochMs: Long = 0L,
    /** Whether the exit country was confirmed for this session, or the profile has none to confirm. */
    val countryChecked: Boolean = false,
    /** The profile's country; another profile for the same country and tunnel shares the session. */
    val regionCode: String? = null,
    /** Where the country check saw the VPN come out, shown while it's on. Kept on the device. */
    val exit: VpnExit? = null,
    /** True when this session is connected to a NordVPN Dedicated IP server rather than a standard one. */
    val dedicated: Boolean = false
)

/**
 * The Wi-Fi networks Tellyport has moved the device to, and the one it was on before (null if
 * none), so turning the profile off can go back. More than one after moving between profiles: a
 * join that fails can leave the device on an earlier one. Kept on the device; never logged.
 */
@Serializable
data class SwitchedWifi(val networks: List<String>, val previous: String? = null)

/** Three-level quality signal for an exit IP (Reputation or Streaming). */
@Serializable
enum class IpSignalLevel {
    GREEN,
    YELLOW,
    RED;

    /** Emoji matching the UI icon (green checkmark, yellow triangle, red no-entry sign) for notifications. */
    fun notificationSymbol(): String = when (this) {
        GREEN -> "\u2705"
        YELLOW -> "\u26A0\uFE0F"
        RED -> "\u26D4"
    }
}

/** Which signal levels cause Tellyport to automatically try another spare server. */
@Serializable
enum class IpSkipPolicy {
    OFF,
    RED,
    YELLOW_AND_RED;

    fun shouldSkip(level: IpSignalLevel?): Boolean = when (this) {
        OFF -> false
        RED -> level == IpSignalLevel.RED
        YELLOW_AND_RED -> level == IpSignalLevel.YELLOW || level == IpSignalLevel.RED
    }
}

/** Where the IP reputation and streaming signals came from. */
@Serializable
enum class IpReputationSource {
    LOCAL_LISTS,
    IPAPI_IS
}

/** Detailed breakdown from the local IP lists or `api.ipapi.is` for one exit address. Never logged. */
@Serializable
data class IpReputationDetails(
    val source: IpReputationSource? = null,
    val isVpn: Boolean? = null,
    val isProxy: Boolean? = null,
    val isTor: Boolean? = null,
    val isDatacenter: Boolean? = null,
    val isAbuser: Boolean? = null,
    val isMobile: Boolean? = null,
    val vpnService: String? = null,
    val companyName: String? = null,
    val companyType: String? = null,
    val abuserScore: String? = null,
    /** Local `stamparm/ipsum` hit level: 0 = not listed, 2 = level 2, 3 = level 3+. */
    val ipsumLevel: Int? = null,
    /** Local `X4BNet/lists_vpn` match: `"vpn"`, `"datacenter"`, or `"none"`. */
    val localListMatch: String? = null,
    /** Whether the ASN matched Tellyport's bundled home/mobile ISP list (`HomeNetworks`). */
    val isHomeNetwork: Boolean? = null
)

/** Last on-demand speed test measurement saved on-device for a VPN server or direct connection. */
@Serializable
data class SavedSpeedTest(
    val downloadMbps: Double,
    val uploadMbps: Double? = null,
    val latencyMs: Double,
    val jitterMs: Double,
    val testedAtEpochMs: Long
) {
    fun toResult(): tv.tellyport.vpn.SpeedTestResult = tv.tellyport.vpn.SpeedTestResult(
        latencyMs = latencyMs,
        jitterMs = jitterMs,
        downloadMbps = downloadMbps,
        uploadMbps = uploadMbps
    )
}

/** User judgment of a single VPN server: [GOOD] is preferred first, [BAD] is skipped when spares exist. */
@Serializable
enum class ServerRating {
    GOOD,
    BAD
}

/**
 * Stable, non-PII key for a single built-in VPN server rating.
 * WireGuard server names are only unique within a profile, so they include [profileId];
 * Mullvad and NordVPN relay hostnames are global so ratings carry across profiles and TVs.
 */
fun serverRatingKey(backend: VpnBackend, profileId: String, serverName: String): String {
    val cleanName = serverName.trim()
    return when (backend) {
        VpnBackend.WIREGUARD -> "vpn:${backend.name}:$profileId:$cleanName"
        else -> "vpn:${backend.name}:$cleanName"
    }
}

/** What the exit-country check learned about the VPN's public address. Never logged. */
@Serializable
data class VpnExit(
    val ip: String? = null,
    /** Approximate: often where the VPN's data center is. */
    val city: String? = null,
    val postcode: String? = null,
    /** The network provider that owns the address. */
    val provider: String? = null,
    /** The country (ISO-3166-1 alpha-2), set on the main screen's lookup only. Not shown. */
    val countryCode: String? = null,
    /** Where the lookup places the address, roughly. Not shown. */
    val latitude: Double? = null,
    val longitude: Double? = null,
    /** The lookup's own place name, when [city] is the metro area around it instead (`Kensington`). */
    val suburb: String? = null,
    /** Abuse reputation classification for [ip]; null when unknown. */
    val reputation: IpSignalLevel? = null,
    /** Whether [ip] is a VPN (red), another non-home network (yellow) or a home one (green); null when unknown. */
    val streaming: IpSignalLevel? = null,
    /** The address of the other kind, when it comes out with both an IPv4 and an IPv6 one. */
    val otherIp: String? = null,
    /** The country of [otherIp], which can differ: apps may use either address. */
    val otherCountryCode: String? = null,
    /** Autonomous System Number of the network owning [ip], when known. */
    val asn: Long? = null,
    /** Detailed reputation/streaming breakdown for [ip], when known. */
    val details: IpReputationDetails? = null,
    /** Detailed reputation/streaming breakdown for [otherIp], when known. */
    val otherDetails: IpReputationDetails? = null
) {
    /** Whether its two addresses are in different countries, so it isn't simply in either. */
    val isInTwoCountries: Boolean
        get() = countryCode != null && otherCountryCode != null && otherCountryCode != countryCode

    val isEmpty: Boolean get() = ip == null && city == null && postcode == null && provider == null &&
        latitude == null && longitude == null && suburb == null && reputation == null && streaming == null &&
        otherIp == null && asn == null && details == null && otherDetails == null

    /**
     * Two lines, leaving out what isn't known: [name] (the tunnel, or the Wi-Fi) and the address
     * (`london-wg-001 203.0.113.5`, and the IPv6 one after it if there are both), then where and
     * whose (`London EC1A Example Hosting`).
     */
    fun lines(
        name: String? = null,
        show: Set<StatusField> = StatusField.DEFAULTS,
        showCountry: Boolean = false
    ): List<String> {
        fun StatusField.of(value: String?) = value?.trim()?.ifEmpty { null }?.takeIf { this in show }
        val addresses = listOfNotNull(ip, otherIp).sortedBy { ':' in it }.joinToString(" ")
        val country = countryCode?.takeIf { showCountry }?.let(::displayCountryName)
        return listOfNotNull(
            listOfNotNull(StatusField.NAME.of(name), StatusField.IP.of(addresses)).joinToString(" ").ifEmpty { null },
            listOfNotNull(
                StatusField.SUBURB.of(suburb),
                StatusField.CITY.of(city),
                StatusField.POSTCODE.of(postcode),
                country,
                StatusField.PROVIDER.of(provider?.let(::shortProviderName))
            ).joinToString(" ").ifEmpty { null }
        )
    }

    /**
     * Notification-friendly third line showing enabled reputation/streaming indicators with
     * distinct symbols (e.g. `✅ Reputation   ⛔ Streaming`), or null when neither is shown/known.
     */
    fun notificationSignalLine(
        showReputation: Boolean = true,
        showStreaming: Boolean = true,
        reputationLabel: String = "Reputation",
        streamingLabel: String = "Streaming"
    ): String? {
        val parts = buildList {
            if (showReputation && reputation != null) {
                add("${reputation.notificationSymbol()} $reputationLabel")
            }
            if (showStreaming && streaming != null) {
                add("${streaming.notificationSymbol()} $streamingLabel")
            }
        }
        return parts.joinToString("   ").ifEmpty { null }
    }
}

/** What the bar at the top can show about the connection, in the order it shows them. */
@Serializable
enum class StatusField {
    NAME, IP, SUBURB, CITY, POSTCODE, PROVIDER;

    companion object {
        /** All but the suburb, which IP geolocation rarely gets right: the city and postcode say enough. */
        val DEFAULTS: Set<StatusField> = entries.toSet() - SUBURB
    }
}

private val COMPANY_SUFFIX = Regex(
    "[,.]?\\s+(pty\\.?\\s+ltd|l\\.?l\\.?c|ltd|limited|inc|incorporated|corp|corporation|co|company|" +
        "plc|gmbh|ag|s\\.?a|s\\.?r\\.?l|b\\.?v|ab|oy|as|sarl|ltda|pte)\\.?$",
    RegexOption.IGNORE_CASE
)

/** Human-readable country name for an ISO-3166-1 alpha-2 code (`AT` -> `Austria`, `UK` -> `United Kingdom`). */
fun displayCountryName(countryCode: String): String? {
    val normalized = countryCode.trim().uppercase(java.util.Locale.US).let { if (it == "UK") "GB" else it }
    if (normalized.length != 2 || !normalized.all { it in 'A'..'Z' }) return null
    val name = try {
        java.util.Locale.Builder().setRegion(normalized).build().getDisplayCountry(java.util.Locale.getDefault())
    } catch (e: Exception) {
        tv.tellyport.log.TellyportLog.failure(e, "country: display name lookup failed")
        normalized
    }
    return name.trim().ifEmpty { normalized }
}

/** A network provider's name without its company type: "tzulo", not "tzulo, inc.". */
fun shortProviderName(provider: String): String {
    var name = provider.trim()
    while (true) {
        val shorter = name.replace(COMPANY_SUFFIX, "").trim()
        if (shorter == name || shorter.isEmpty()) return name
        name = shorter
    }
}

/**
 * When Tellyport turns the active profile off by itself.
 *
 * [whenUnmappedAppOpens] turns it off right away (with an overlay banner) when you open an app
 * that isn't assigned to a profile, ignoring system/utility apps like Settings.
 * [enabled] turns it off after [gracePeriodSeconds] on the Home screen. [whenAppCloses] also turns
 * it off right away when the profile's app is force stopped, and after the same wait when you
 * leave that app for Home or for an app no profile switches for.
 */
@Serializable
data class AutoDisconnectSettings(
    val enabled: Boolean = false,
    val gracePeriodSeconds: Int = DEFAULT_GRACE_PERIOD_SECONDS,
    val whenAppCloses: Boolean = false,
    val whenUnmappedAppOpens: Boolean = true
) {
    companion object {
        const val DEFAULT_GRACE_PERIOD_SECONDS = 60
    }
}

/**
 * Persisted diagnostics recorded by [tv.tellyport.boot.BootRecoveryReceiver] after reboot.
 */
@Serializable
data class BootRecoveryDiagnostics(
    val timestampEpochMs: Long,
    val networkConnected: Boolean,
    val networkType: String,
    val writeSecureSettingsGranted: Boolean,
    val adbWifiEnabled: Boolean,
    val shizukuRunning: Boolean,
    val shizukuStartAttempted: Boolean,
    val message: String,
    /** Wireless Debugging was turned on by recovery and turned off again once Shizuku was up. */
    val adbWifiTurnedOffAfter: Boolean = false,
    /** Wireless Debugging's setting when recovery finished; null in records from older versions. */
    val adbWifiOnAfterRecovery: Boolean? = null
)

/**
 * Persisted wrapper stored in Jetpack DataStore so profiles, active VPN session,
 * auto-disconnect preferences, the Mullvad sign-in, and boot recovery diagnostics survive restarts.
 */
@Serializable
data class ProfileStore(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val initialized: Boolean = false,
    val profiles: List<RegionalProfile> = emptyList(),
    val activeSession: ActiveVpnSession? = null,
    /** Set while the device is on a Wi-Fi network Tellyport chose. */
    val switchedWifi: SwitchedWifi? = null,
    /** The device's original IANA time zone saved before Tellyport changed it via Shizuku. */
    val switchedTimeZone: String? = null,
    val autoDisconnectSettings: AutoDisconnectSettings = AutoDisconnectSettings(),
    val verifyEgressCountry: Boolean = true,
    val blockOnFailedCountryCheck: Boolean = true,
    /** Which IP reputation levels cause Tellyport to automatically try another spare server. */
    val skipReputationPolicy: IpSkipPolicy = IpSkipPolicy.RED,
    /** Which IP streaming-risk levels cause Tellyport to automatically try another spare server. */
    val skipStreamingPolicy: IpSkipPolicy = IpSkipPolicy.RED,
    /** When already in a profile's country, open its mapped apps on the local connection without VPN or mock location. */
    val useLocalConnectionInRightCountry: Boolean = true,
    /** Whether switching to a profile closes installed apps mapped to other countries. */
    val closeIncompatibleAppsOnSwitch: Boolean = false,
    /** Whether Tellyport requests the device's location after connecting so automatic time zone can update first. */
    val requestLocationAfterConnect: Boolean = true,
    /** Whether Tellyport sets the device's system time zone via Shizuku to match the profile and restores it on disconnect. */
    val setTimeZoneWithShizuku: Boolean = false,
    /** Whether tapping an app's icon on a profile's card switches to the profile and opens it. */
    val openAppsOnTap: Boolean = true,
    /** What the bar at the top shows about the connection. */
    val statusFields: Set<StatusField> = StatusField.DEFAULTS,
    /** Whether the top bar and notification show the exit country name. Off by default. */
    val showExitCountry: Boolean = false,
    /** Whether the top bar and notification show the local IP Reputation indicator. */
    val showIpReputation: Boolean = true,
    /** Whether the top bar and notification show the local IP Streaming indicator. */
    val showIpStreaming: Boolean = true,
    /** Whether the top bar shows the best streaming quality (8K/4K/HD/Slow) from the last saved speed test. */
    val showSpeedQuality: Boolean = true,
    /** Whether Tellyport's own WireGuard tunnel carries IPv6. Off, apps use IPv4 and IPv6 is blocked. */
    val useIpv6: Boolean = false,
    val checkForUpdates: Boolean = true,
    /** Signed in to Mullvad; null when not. */
    val mullvad: MullvadDevice? = null,
    /** Mullvad's server list as last downloaded, with when. */
    val mullvadRelays: tv.tellyport.vpn.MullvadRelayList? = null,
    /** Signed in to NordVPN; null when not. */
    val nordVpn: NordVpnAccount? = null,
    /** NordVPN's WireGuard server list as last downloaded, with when. */
    val nordVpnRelays: tv.tellyport.vpn.NordVpnRelayList? = null,
    /** Optional user-supplied ipapi.is API key for IP reputation/streaming lookups. Kept on-device; never logged or synced. */
    val ipApiIsKey: String? = null,
    /** Last on-demand speed test result per connection key (device-only; never synced or logged). */
    val savedSpeedTests: Map<String, SavedSpeedTest> = emptyMap(),
    /** User Good/Bad ratings per built-in VPN server key (synced across devices). */
    val serverRatings: Map<String, ServerRating> = emptyMap(),
    /** The server each profile last connected with, by profile id: tried first next time. */
    val lastServers: Map<String, String> = emptyMap(),
    /** The egress network provider last seen for each WireGuard server config, by [wireGuardConfigKey]. */
    val serverProviders: Map<String, String> = emptyMap(),
    /** Friends who share their connection, or have been asked to. */
    val friends: List<Friend> = emptyList(),
    /** How each friend's connection last did, by friend id. */
    val friendChecks: Map<String, FriendCheck> = emptyMap(),
    val bootRecoveryDiagnostics: BootRecoveryDiagnostics? = null,
    /** Last local modification timestamp of portable profiles/preferences, for cloud sync. */
    val settingsUpdatedAtMillis: Long = 0L,
    /** Per-field last-modified timestamps for portable settings, for per-field LWW cloud sync. */
    val settingsFieldUpdatedAt: Map<String, Long> = emptyMap(),
    /** Last local modification timestamp of synced VPN configs / Mullvad account, for cloud sync. */
    val secretsUpdatedAtMillis: Long = 0L,
    /** Per-field last-modified timestamps for synced VPN secrets (Mullvad account and per-profile WireGuard configs). */
    val secretsFieldUpdatedAt: Map<String, Long> = emptyMap(),
    /** Whether VPN sign-ins (WireGuard configs, Mullvad account number, NordVPN key) also sync. */
    val syncVpnSecrets: Boolean = false,
    /** Monotonic timestamp of the latest explicit cloud VPN-secrets deletion across synced devices. */
    val secretsClearedAtMillis: Long = 0L,
    /** When VPN sign-in sync was last turned on, on any of the account's devices. */
    val secretsEnabledAtMillis: Long = 0L,
    /** Portable Mullvad account number retained from cloud sync even if local device registration hasn't succeeded yet. */
    val syncedMullvadAccountNumber: String? = null,
    /**
     * Normalized Mullvad account number whose cloud-sync auto-registration hit a permanent error
     * (5-device limit or invalid account). Device-only (never synced or backed up): stops automatic
     * background retries until the user retries explicitly or the synced account changes.
     */
    val mullvadAutoRegisterFailedAccount: String? = null,
    /** NordVPN credentials as last synced: null after another device signed out, which leaves [nordVpn] alone. */
    val syncedNordVpn: NordVpnAccount? = null,
    /** Local-only flag set when the user skips the Google sync prompt during setup on this device. */
    val cloudSyncSetupDismissed: Boolean = false,
    /**
     * Local-only Firebase UID for which a remote `tellyport` document has already been confirmed.
     * If that document later disappears (`remote == null`), reconciliation signs out locally
     * instead of re-uploading and resurrecting a deleted cloud account.
     */
    val cloudSyncEstablishedUid: String? = null
) {
    /** [secretsEnabledAtMillis], or a stand-in for a device that turned sync on before that was kept. */
    val vpnSyncEnabledAtMillis: Long
        get() = if (syncVpnSecrets && secretsEnabledAtMillis <= secretsClearedAtMillis) {
            secretsClearedAtMillis + 1L
        } else {
            secretsEnabledAtMillis
        }

    /** Whether the account has said yes or no to syncing VPN sign-ins. */
    val vpnSyncAnswered: Boolean
        get() = vpnSyncEnabledAtMillis > 0L || secretsClearedAtMillis > 0L

    /** Takes in when VPN sign-in sync was turned on and off across the account; the later of the two holds. */
    fun withVpnSyncAnswer(enabledAtMillis: Long = 0L, clearedAtMillis: Long = 0L): ProfileStore {
        val enabledAt = maxOf(vpnSyncEnabledAtMillis, enabledAtMillis)
        val clearedAt = maxOf(secretsClearedAtMillis, clearedAtMillis)
        val on = enabledAt > clearedAt
        val turnedOn = on && !syncVpnSecrets
        return copy(
            syncVpnSecrets = on,
            secretsEnabledAtMillis = enabledAt,
            secretsClearedAtMillis = clearedAt,
            syncedMullvadAccountNumber = when {
                !on -> null
                turnedOn -> syncedMullvadAccountNumber
                    ?: mullvad?.accountNumber?.let { tv.tellyport.vpn.normalizeMullvadAccount(it) }
                else -> syncedMullvadAccountNumber
            },
            mullvadAutoRegisterFailedAccount = if (!on || turnedOn) null else mullvadAutoRegisterFailedAccount,
            syncedNordVpn = if (turnedOn) syncedNordVpn ?: nordVpn else syncedNordVpn
        )
    }

    companion object {
        /**
         * 3: profiles hold each streaming service's phone and TV apps.
         * 4: the same for 9Now's and YouTube TV's TV apps, which 3 didn't know.
         */
        const val CURRENT_SCHEMA_VERSION = 5
    }
}

/** [base], or "[base] 2", "[base] 3"… if a profile already has that name, ignoring case. */
fun freeProfileName(base: String, profiles: List<RegionalProfile>): String {
    val taken = profiles.mapTo(HashSet()) { it.name.lowercase() }
    if (base.lowercase() !in taken) return base
    return generateSequence(2) { it + 1 }.map { "$base $it" }.first { it.lowercase() !in taken }
}

/** Stable, non-reversible SHA-256 fingerprint of a WireGuard [config] for local provider caching. */
fun wireGuardConfigKey(config: String): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
        .digest(config.trim().toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }
}
