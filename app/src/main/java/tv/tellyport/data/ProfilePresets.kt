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
        StreamingAppPreset("HBO Max", "com.wbd.stream", regions = setOf("US")),
        StreamingAppPreset("Fubo", "tv.fubo.mobile", listOf("com.fubo.firetv.screen"), regions = setOf("US")),
        StreamingAppPreset("FOX One", "com.fox.foxone", regions = setOf("US")),
        StreamingAppPreset("PBS Kids Video", "org.pbskids.video", regions = setOf("US")),
        StreamingAppPreset("Kayo Sports", "au.com.kayosports", listOf("au.com.kayosports.tv"), regions = setOf("AU")),
        StreamingAppPreset("Binge", "au.com.streamotion.ares", listOf("au.com.streamotion.ares.tv"), regions = setOf("AU")),
        StreamingAppPreset("SBS On Demand", "com.sbs.ondemand.android", listOf("com.sbs.ondemand.tv"), regions = setOf("AU")),
        StreamingAppPreset("Network 10", "au.com.tenplay", regions = setOf("AU")),
        StreamingAppPreset("Foxtel", "au.com.foxtel.Go", listOf("au.com.foxtel.atv"), regions = setOf("AU")),
        // Paramount+ outside the US is a different app.
        StreamingAppPreset("Paramount+ International", "com.cbs.ca", regions = setOf("AU", "UK", "CA")),
        StreamingAppPreset("Channel 5", "com.mobileiq.demand5", listOf("com.channel5.my5"), regions = setOf("UK")),
        StreamingAppPreset("NOW", "com.bskyb.nowtv.beta", regions = setOf("UK")),
        StreamingAppPreset("Sky Go", "com.bskyb.skygo", regions = setOf("UK")),
        StreamingAppPreset("U", "uk.co.uktv.dave", regions = setOf("UK")),
        StreamingAppPreset("STV Player", "tv.stv.android.player", regions = setOf("UK")),
        StreamingAppPreset("S4C Clic", "com.boxuk.s4c", regions = setOf("UK")),
        // discovery+ in the US is a different app from the UK's.
        StreamingAppPreset("discovery+", "com.discovery.dplay", regions = setOf("UK")),
        StreamingAppPreset("discovery+ US", "com.discovery.discoveryplus.mobile", regions = setOf("US")),
        StreamingAppPreset("Peacock", "com.peacocktv.peacockandroid", regions = setOf("US")),
        StreamingAppPreset("ESPN", "com.espn.score_center", regions = setOf("US")),
        StreamingAppPreset("NBC", "com.nbcuni.nbc", listOf("com.nbcuni.nbc.androidtv"), regions = setOf("US")),
        StreamingAppPreset("PBS", "com.pbs.video", regions = setOf("US")),
        StreamingAppPreset("Sling", "com.sling", regions = setOf("US")),
        StreamingAppPreset("Philo", "com.philo.philo.google", regions = setOf("US")),
        StreamingAppPreset("DIRECTV", "com.att.tv", regions = setOf("US")),
        StreamingAppPreset("Pluto TV", "tv.pluto.android", regions = setOf("US")),
        StreamingAppPreset("CBC Gem", "ca.cbc.android.cbctv", regions = setOf("CA")),
        StreamingAppPreset("Crave", "ca.bellmedia.cravetv", regions = setOf("CA")),
        StreamingAppPreset("TSN", "ca.tsn.mobile.android", regions = setOf("CA")),
        StreamingAppPreset("Sportsnet", "com.rogers.sportsnet.sportsnet", regions = setOf("CA")),
        StreamingAppPreset("Citytv+", "com.rogers.citytvplus", regions = setOf("CA")),
        StreamingAppPreset("STACKTV", "com.shawmedia.smglobal", regions = setOf("CA")),
        StreamingAppPreset("ZDF", "com.zdf.android.mediathek", regions = setOf("DE")),
        StreamingAppPreset("ARD Mediathek", "de.swr.avp.ard", listOf("de.swr.avp.ard.tv"), regions = setOf("DE")),
        StreamingAppPreset("tagesschau", "de.tagesschau", regions = setOf("DE")),
        StreamingAppPreset("RTL+", "de.rtli.tvnow", regions = setOf("DE")),
        StreamingAppPreset("Joyn", "de.prosiebensat1digital.seventv", regions = setOf("DE")),
        StreamingAppPreset("WOW", "de.sky.online", regions = setOf("DE")),
        StreamingAppPreset("ORF ON", "com.nousguide.android.orftvthek", regions = setOf("AT")),
        StreamingAppPreset("Joyn Austria", "at.zappn", regions = setOf("AT")),
        StreamingAppPreset("ServusTV On", "com.mautilus.servus", regions = setOf("AT")),
        StreamingAppPreset("Play SRF", "ch.srf.mobile.srfplayer", regions = setOf("CH")),
        StreamingAppPreset("Play RTS", "ch.rts.player", regions = setOf("CH")),
        StreamingAppPreset("Play RSI", "ch.rsi.player", regions = setOf("CH")),
        StreamingAppPreset("Play Suisse", "ch.srgssr.playsuisse.tv", regions = setOf("CH")),
        StreamingAppPreset("blue TV", "com.swisscom.tv2", regions = setOf("CH")),
        StreamingAppPreset("Zattoo", "com.zattoo.player", regions = setOf("CH", "DE", "AT")),
        StreamingAppPreset("Canal+", "com.canal.android.canal", regions = setOf("FR")),
        StreamingAppPreset("TF1+", "fr.tf1.mytf1", regions = setOf("FR")),
        StreamingAppPreset("france.tv", "fr.francetv.pluzz", regions = setOf("FR")),
        StreamingAppPreset("M6+", "fr.m6.m6replay", regions = setOf("FR")),
        StreamingAppPreset("ARTE", "tv.arte.plus7", regions = setOf("FR", "DE")),
        StreamingAppPreset("VOYO.hr", "hr.rtl.play.android", regions = setOf("HR")),
        StreamingAppPreset("HRTi", "hr.hrt.hrti", regions = setOf("HR")),
        StreamingAppPreset("RTL+ Hungary", "hu.telekomnewmedia.android.rtlmost", regions = setOf("HU")),
        StreamingAppPreset("RTL play", "com.tapptic.rtl.tvi", regions = setOf("BE")),
        StreamingAppPreset("Videoland", "nl.rtl.videoland.v2", regions = setOf("NL")),
        StreamingAppPreset("RTL Play Luxembourg", "lu.rtl.newmedia.rtlplay", listOf("lu.rtl.newmedia.rtlplaytv"), regions = setOf("LU"))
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
                "com.tubitv",
                "com.peacocktv.peacockandroid"
            )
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
            mappedPackages = listOf("com.amazon.avod.thirdpartyclient", "com.amazon.amazonvideo.livingroom", "bbc.iplayer.android")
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
            mappedPackages = listOf(
                "au.com.stan.and",
                "au.com.mi9.jumpin.app",
                "au.com.ninenow.ctv",
                "com.swm.live",
                "au.net.abc.iview"
            )
        )
    )

    /**
     * The name a preset gives a streaming app, if it's one: shown in place of the app's own label,
     * which can be one nobody would know it by (YouTube TV calls itself "Unplugged").
     */
    fun presetAppName(packageName: String?): String? =
        streamingAppPresets.firstOrNull { packageName?.trim() in it.packageNames }?.label

    /**
     * Whether [packageName]'s preset name already tells it apart from another preset's, as
     * "Paramount+ International" does from "Paramount+": it needs no country tag of its own, and
     * mustn't cost the other's apps theirs.
     */
    fun hasDistinctName(packageName: String): Boolean = packageName in distinctlyNamed

    private val distinctlyNamed: Set<String> by lazy {
        streamingAppPresets
            .filter { preset -> streamingAppPresets.any { preset.label.startsWith("${it.label} ") } }
            .flatMapTo(HashSet()) { it.packageNames }
    }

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
