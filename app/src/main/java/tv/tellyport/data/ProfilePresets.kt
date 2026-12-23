package tv.tellyport.data

import java.util.Locale

/**
 * Built-in presets for agnostic regional profiles, coordinates, and popular streaming apps.
 */
object ProfilePresets {

    data class LocationPreset(
        val label: String,
        val defaultName: String,
        val regionCode: String,
        val latitude: Double,
        val longitude: Double,
        val altitude: Double
    )

    /**
     * A streaming service: its app's package name, its other app's for phones or TVs, if any, and
     * the region codes of the countries whose profile it's suggested for.
     */
    data class StreamingAppPreset(
        val label: String,
        val packageName: String,
        val otherPackages: List<String> = emptyList(),
        val regions: Set<String> = emptySet()
    ) {
        val packageNames: List<String> get() = listOf(packageName) + otherPackages
    }

    val locationPresets: List<LocationPreset> = listOf(
        LocationPreset(
            label = "New York (US East)",
            defaultName = "New York",
            regionCode = "US",
            latitude = 40.7128,
            longitude = -74.0060,
            altitude = 10.0
        ),
        LocationPreset(
            label = "London (UK)",
            defaultName = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            altitude = 11.0
        ),
        LocationPreset(
            label = "Sydney (Australia)",
            defaultName = "Sydney",
            regionCode = "AU",
            latitude = -33.8688,
            longitude = 151.2093,
            altitude = 19.0
        ),
        LocationPreset(
            label = "Los Angeles (US West)",
            defaultName = "Los Angeles",
            regionCode = "US",
            latitude = 34.0522,
            longitude = -118.2437,
            altitude = 89.0
        ),
        LocationPreset(
            label = "Toronto (Canada)",
            defaultName = "Toronto",
            regionCode = "CA",
            latitude = 43.6532,
            longitude = -79.3832,
            altitude = 76.0
        ),
        LocationPreset(
            label = "Tokyo (Japan)",
            defaultName = "Tokyo",
            regionCode = "JP",
            latitude = 35.6762,
            longitude = 139.6503,
            altitude = 40.0
        )
    )

    // Checked against each app's Google Play listing, which also says whether it's for phones, TVs or
    // both: https://play.google.com/store/apps/details?id=<package>&gl=<country it's sold in>.
    val streamingAppPresets: List<StreamingAppPreset> = listOf(
        StreamingAppPreset("Paramount+", "com.cbs.ott", listOf("com.cbs.app"), regions = setOf("US")),
        StreamingAppPreset("Prime Video", "com.amazon.avod.thirdpartyclient", listOf("com.amazon.amazonvideo.livingroom"), regions = setOf("US", "UK")),
        StreamingAppPreset("BBC iPlayer", "bbc.iplayer.android", regions = setOf("UK")),
        StreamingAppPreset("Stan", "au.com.stan.and", regions = setOf("AU")),
        StreamingAppPreset("9Now", "au.com.mi9.jumpin.app", listOf("au.com.ninenow.ctv"), regions = setOf("AU")),
        StreamingAppPreset("7plus", "com.swm.live", regions = setOf("AU")),
        StreamingAppPreset("ABC iview", "au.net.abc.iview", regions = setOf("AU")),
        StreamingAppPreset("ITVX", "air.ITVMobilePlayer", regions = setOf("UK")),
        StreamingAppPreset("Channel 4", "com.channel4.ondemand", regions = setOf("UK")),
        StreamingAppPreset("Hulu", "com.hulu.plus", listOf("com.hulu.livingroomplus"), regions = setOf("US")),
        StreamingAppPreset(
            "YouTube TV",
            "com.google.android.apps.youtube.unplugged",
            listOf("com.google.android.youtube.tvunplugged"),
            regions = setOf("US")
        ),
        StreamingAppPreset("Tubi", "com.tubitv", regions = setOf("US")),
        StreamingAppPreset("Disney+", "com.disney.disneyplus", regions = setOf("US")),
        StreamingAppPreset("HBO Max", "com.wbd.stream", regions = setOf("US"))
    )

    /**
     * Agnostic pre-seeded city profiles (New York, London, Sydney) leaving [VpnBackend]
     * explicitly configurable per profile without hardcoding which city uses Tailscale vs WG Tunnel.
     */
    fun defaultProfiles(): List<RegionalProfile> = listOf(
        RegionalProfile(
            id = "preset-ny",
            name = "New York",
            regionCode = "US",
            latitude = 40.7128,
            longitude = -74.0060,
            altitude = 10.0,
            accuracyMeters = 5.0f,
            vpnBackend = VpnBackend.UNCONFIGURED,
            tunnelName = null,
            mappedPackages = listOf(
                "com.cbs.ott",
                "com.cbs.app",
                "com.google.android.apps.youtube.unplugged",
                "com.google.android.youtube.tvunplugged",
                "com.tubitv"
            ),
            autoLaunchApp = true
        ),
        RegionalProfile(
            id = "preset-london",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            altitude = 11.0,
            accuracyMeters = 5.0f,
            vpnBackend = VpnBackend.UNCONFIGURED,
            tunnelName = null,
            mappedPackages = listOf("com.amazon.avod.thirdpartyclient", "com.amazon.amazonvideo.livingroom", "bbc.iplayer.android"),
            autoLaunchApp = true
        ),
        RegionalProfile(
            id = "preset-sydney",
            name = "Sydney",
            regionCode = "AU",
            latitude = -33.8688,
            longitude = 151.2093,
            altitude = 19.0,
            accuracyMeters = 5.0f,
            vpnBackend = VpnBackend.UNCONFIGURED,
            tunnelName = null,
            mappedPackages = listOf("au.com.stan.and", "au.com.mi9.jumpin.app", "au.com.ninenow.ctv", "com.swm.live"),
            autoLaunchApp = true
        )
    )

    /**
     * The name a preset gives a streaming app, if it's one: shown in place of the app's own label,
     * which can be one nobody would know it by (YouTube TV calls itself "Unplugged").
     */
    fun presetAppName(packageName: String?): String? =
        streamingAppPresets.firstOrNull { packageName?.trim() in it.packageNames }?.label

    /** The streaming apps suggested for a profile in [regionCode]; `GB` and `UK` are the same country. */
    fun appsForRegion(regionCode: String): List<StreamingAppPreset> {
        val region = regionCode.trim().uppercase(Locale.ROOT).let { if (it == "GB") "UK" else it }
        return streamingAppPresets.filter { region in it.regions }
    }

    /** The other package names of [packageName]'s service: Paramount+'s TV app for its phone app. */
    fun twinsOf(packageName: String): List<String> =
        streamingAppPresets.firstOrNull { packageName in it.packageNames }?.packageNames?.minus(packageName).orEmpty()

    /**
     * [packages] as this device sees them: one app per service, the one installed here (or the
     * first, with none installed), so a phone shows and opens Paramount+'s phone app, not its TV one.
     */
    fun forDevice(packages: List<String>, isInstalled: (String) -> Boolean): List<String> =
        packages.filter { pkg ->
            val others = twinsOf(pkg).filter { it in packages }
            when {
                others.isEmpty() -> true
                isInstalled(pkg) -> true
                others.any(isInstalled) -> false
                else -> packages.indexOf(pkg) < others.minOf { packages.indexOf(it) }
            }
        }

    fun friendlyAppName(packageName: String?): String? {
        if (packageName.isNullOrBlank()) return null
        return presetAppName(packageName)
            ?: packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }
}
