package tv.tellyport.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ProfilePresetsTest {
    @Test
    fun aPhone_showsAndOpensParamountPlusPhoneApp_andATvItsTvApp() {
        val mapped = listOf("com.cbs.ott", "com.cbs.app", "com.google.android.apps.youtube.unplugged")
        assertEquals(
            listOf("com.cbs.app", "com.google.android.apps.youtube.unplugged"),
            ProfilePresets.forDevice(mapped) { it == "com.cbs.app" }
        )
        assertEquals(
            listOf("com.cbs.ott", "com.google.android.apps.youtube.unplugged"),
            ProfilePresets.forDevice(mapped) { it == "com.cbs.ott" }
        )
        // Neither installed: one Paramount+, the first.
        assertEquals(listOf("com.cbs.ott", "com.google.android.apps.youtube.unplugged"), ProfilePresets.forDevice(mapped) { false })
        assertEquals("Paramount+", ProfilePresets.presetAppName("com.cbs.app"))
        assertEquals(true, "com.cbs.app" in ProfilePresets.defaultProfiles().first { it.id == "preset-ny" }.mappedPackages)
    }

    @Test
    fun aCountrysApps_coverWhatItsBuiltInProfileOpens() {
        // So a profile deleted and made again in the same country can get its apps back.
        ProfilePresets.defaultProfiles().forEach { profile ->
            val suggested = ProfilePresets.appsForRegion(profile.regionCode).flatMap { it.packageNames }
            assertEquals(profile.name, emptyList<String>(), profile.mappedPackages - suggested.toSet())
        }
        assertEquals(ProfilePresets.appsForRegion("UK"), ProfilePresets.appsForRegion("gb"))
        assertEquals(true, ProfilePresets.appsForRegion("US").any { it.packageName == "com.tubitv" })
        assertEquals(emptyList<Any>(), ProfilePresets.appsForRegion("JP"))
    }

    @Test
    fun everyCountryWithSuggestedApps_hasACityToMakeAProfileFor() {
        val regions = ProfilePresets.streamingAppPresets.flatMapTo(HashSet()) { it.regions }
        val withCity = WorldCityCatalog.cities.mapTo(HashSet()) { it.regionCode }
        assertEquals(emptySet<String>(), regions - withCity)
    }

    @Test
    fun noPackageBelongsToTwoServices() {
        val packages = ProfilePresets.streamingAppPresets.flatMap { it.packageNames }
        assertEquals(packages.size, packages.toSet().size)
        assertEquals(ProfilePresets.streamingAppPresets.size, ProfilePresets.streamingAppPresets.map { it.label }.toSet().size)
    }

    @Test
    fun countriesSuggestTheirOwnServices() {
        fun labels(region: String) = ProfilePresets.appsForRegion(region).map { it.label }
        assertEquals(true, labels("US").containsAll(listOf("YouTube TV", "Tubi", "Peacock", "Fubo", "FOX One", "PBS Kids Video")))
        assertEquals(true, "com.peacocktv.peacockandroid" in ProfilePresets.defaultProfiles().first { it.id == "preset-ny" }.mappedPackages)
        assertEquals(true, labels("DE").containsAll(listOf("ZDF", "ARD Mediathek", "tagesschau", "RTL+")))
        assertEquals(true, "ORF ON" in labels("AT"))
        assertEquals(true, "Play SRF" in labels("CH"))
        assertEquals(true, "Canal+" in labels("FR"))
        assertEquals(listOf("VOYO.hr", "HRTi"), labels("HR"))
        assertEquals(true, labels("AU").containsAll(listOf("Stan", "9Now", "7plus", "ABC iview", "Kayo Sports", "Binge", "SBS On Demand", "Network 10", "Foxtel")))
        assertEquals(true, "au.net.abc.iview" in ProfilePresets.defaultProfiles().first { it.id == "preset-sydney" }.mappedPackages)
        assertEquals(true, "CBC Gem" in labels("CA"))
        // Paramount+ is a different app outside the US: each country suggests only its own.
        assertEquals(listOf("com.cbs.ott"), ProfilePresets.appsForRegion("US").map { it.packageName }.filter { it.startsWith("com.cbs.") })
        assertEquals(listOf("com.cbs.ca"), ProfilePresets.appsForRegion("AU").map { it.packageName }.filter { it.startsWith("com.cbs.") })
        assertEquals("Kayo Sports", ProfilePresets.presetAppName("au.com.kayosports.tv"))
        // So is discovery+.
        fun discovery(region: String) = ProfilePresets.appsForRegion(region).map { it.packageName }.filter { it.startsWith("com.discovery.") }
        assertEquals(listOf("com.discovery.discoveryplus.mobile"), discovery("US"))
        assertEquals(listOf("com.discovery.dplay"), discovery("UK"))
    }
}
