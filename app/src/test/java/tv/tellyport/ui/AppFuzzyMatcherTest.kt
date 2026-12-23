package tv.tellyport.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend

class AppFuzzyMatcherTest {

    private val nyProfile = RegionalProfile(
        id = "preset-ny",
        name = "New York",
        regionCode = "US",
        latitude = 40.7128,
        longitude = -74.0060,
        vpnBackend = VpnBackend.TAILSCALE,
        mappedPackages = listOf("com.cbs.ott")
    )

    private val londonProfile = RegionalProfile(
        id = "preset-london",
        name = "London",
        regionCode = "UK",
        latitude = 51.5074,
        longitude = -0.1278,
        vpnBackend = VpnBackend.WG_TUNNEL,
        tunnelName = "uk-lon-wg",
        mappedPackages = listOf("bbc.iplayer.android", "com.amazon.avod.thirdpartyclient")
    )

    private val sydneyProfile = RegionalProfile(
        id = "preset-sydney",
        name = "Sydney",
        regionCode = "AU",
        latitude = -33.8688,
        longitude = 151.2093,
        vpnBackend = VpnBackend.WG_TUNNEL,
        tunnelName = "au-syd-wg",
        mappedPackages = listOf("au.com.stan.and")
    )

    private val installedApps = listOf(
        InstalledTvApp("BBC iPlayer", "bbc.iplayer.android"),
        InstalledTvApp("Netflix", "com.netflix.ninja"),
        InstalledTvApp("Paramount+", "com.cbs.ott"),
        InstalledTvApp("Prime Video", "com.amazon.avod.thirdpartyclient"),
        InstalledTvApp("YouTube", "com.google.android.youtube.tv")
    )

    @Test
    fun buildConfigurableAppList_mergesInstalledAndUninstalledMappedApps_installedFirst() {
        val entries = AppFuzzyMatcher.buildConfigurableAppList(
            installedApps = installedApps,
            profiles = listOf(nyProfile, londonProfile, sydneyProfile)
        )

        assertEquals(
            listOf("BBC iPlayer", "Netflix", "Paramount+", "Prime Video", "YouTube", "Stan"),
            entries.map { it.label }
        )
        val stan = entries.first { it.packageName == "au.com.stan.and" }
        assertFalse(stan.isInstalled)
        assertEquals("preset-sydney", stan.assignedProfile?.id)

        val netflix = entries.first { it.packageName == "com.netflix.ninja" }
        assertTrue(netflix.isInstalled)
        assertNull(netflix.assignedProfile)
    }

    @Test
    fun filterAndRank_supportsFuzzySubsequenceTypoMultiTokenAndCountryMetadata() {
        val entries = AppFuzzyMatcher.buildConfigurableAppList(
            installedApps = installedApps,
            profiles = listOf(nyProfile, londonProfile, sydneyProfile)
        )

        // Subsequence fuzzy match ("iplr" -> BBC iPlayer)
        val subsequence = AppFuzzyMatcher.filterAndRank(entries, "iplr")
        assertEquals(listOf("BBC iPlayer"), subsequence.map { it.label })

        // Single-edit typo tolerance ("ipalyer" -> BBC iPlayer, "netflx" -> Netflix)
        val typoTransposition = AppFuzzyMatcher.filterAndRank(entries, "ipalyer")
        assertEquals(listOf("BBC iPlayer"), typoTransposition.map { it.label })

        val typoDeletion = AppFuzzyMatcher.filterAndRank(entries, "netflx")
        assertEquals(listOf("Netflix"), typoDeletion.map { it.label })

        // Multi-token match across name + country ("bbc uk" -> BBC iPlayer)
        val multiToken = AppFuzzyMatcher.filterAndRank(entries, "bbc uk")
        assertEquals(listOf("BBC iPlayer"), multiToken.map { it.label })

        // Package name match ("cbs" -> Paramount+)
        val packageMatch = AppFuzzyMatcher.filterAndRank(entries, "cbs")
        assertEquals(listOf("Paramount+"), packageMatch.map { it.label })

        // Country / VPN backend metadata filter ("tailscale" -> Paramount+)
        val backendMatch = AppFuzzyMatcher.filterAndRank(entries, "tailscale")
        assertEquals(listOf("Paramount+"), backendMatch.map { it.label })

        // Non-matching query returns empty list
        assertTrue(AppFuzzyMatcher.filterAndRank(entries, "zzzznotanapp").isEmpty())
    }

    @Test
    fun filterAndRank_ranksDirectPrefixHigherThanLooseFuzzyMatches() {
        val entries = listOf(
            ConfigurableAppEntry("Super Prime Sports", "com.sports.super", true, null),
            ConfigurableAppEntry("Prime Video", "com.amazon.avod.thirdpartyclient", true, londonProfile),
            ConfigurableAppEntry("Player Room", "com.room.player", true, null)
        )

        val ranked = AppFuzzyMatcher.filterAndRank(entries, "prime")
        assertEquals("Prime Video", ranked.first().label)
        assertEquals(listOf("Prime Video", "Super Prime Sports"), ranked.map { it.label })
    }

    @Test
    fun buildConfigurableAppList_knowsWhichAppsHaveAProfile() {
        val entries = AppFuzzyMatcher.buildConfigurableAppList(
            installedApps = installedApps,
            profiles = listOf(nyProfile, londonProfile, sydneyProfile)
        )

        val (mapped, unmapped) = entries.partition { it.assignedProfile != null }
        assertEquals(4, mapped.size)
        assertEquals(listOf("Netflix", "YouTube"), unmapped.map { it.label })
    }

    @Test
    fun buildConfigurableAppList_showsAServicesPhoneAndTvAppsOnce() {
        val preset = tv.tellyport.data.ProfilePresets.streamingAppPresets.first { it.otherPackages.isNotEmpty() }
        val profile = londonProfile.copy(mappedPackages = preset.packageNames)
        val here = preset.otherPackages.first()
        assertEquals(
            listOf(here),
            AppFuzzyMatcher.buildConfigurableAppList(listOf(InstalledTvApp(preset.label, here)), listOf(profile))
                .map { it.packageName }
        )
        // With neither installed, one still stands for both.
        assertEquals(1, AppFuzzyMatcher.buildConfigurableAppList(emptyList(), listOf(profile)).size)
    }

    @Test
    fun buildConfigurableAppList_showsBothPhoneAndTvApps_whenTheirProfilesDiffer() {
        val preset = tv.tellyport.data.ProfilePresets.streamingAppPresets.first { it.otherPackages.isNotEmpty() }
        val here = preset.otherPackages.first()
        // Only the app that isn't on this device has a profile: it can still be seen and changed.
        val profile = londonProfile.copy(mappedPackages = listOf(preset.packageName))
        val apps = AppFuzzyMatcher.buildConfigurableAppList(listOf(InstalledTvApp(preset.label, here)), listOf(profile))
        assertEquals(
            mapOf(here to null, preset.packageName to profile.id),
            apps.associate { it.packageName to it.assignedProfile?.id }
        )
    }

    @Test
    fun filterAndRank_handlesExpandingUppercaseUnicodeWithoutIndexOutOfBounds() {
        val entries = listOf(
            ConfigurableAppEntry("İzle", "tr.tv.izle", true, null),
            ConfigurableAppEntry("İstanbul TV", "tr.tv.istanbul", true, null)
        )

        val matchedE = AppFuzzyMatcher.filterAndRank(entries, "e")
        assertEquals(listOf("İzle"), matchedE.map { it.label })

        val matchedSubseq = AppFuzzyMatcher.filterAndRank(entries, "zl")
        assertEquals(listOf("İzle"), matchedSubseq.map { it.label })

        val matchedIstanbul = AppFuzzyMatcher.filterAndRank(entries, "tb")
        assertEquals(listOf("İstanbul TV"), matchedIstanbul.map { it.label })
    }

    @Test
    fun addingAnApp_findsItByNameOrPackage_amongInstalledAppsAndPresets() {
        val installed = listOf(
            InstalledTvApp(label = "BBC iPlayer", packageName = "bbc.iplayer.android"),
            InstalledTvApp(label = "Plex", packageName = "com.plexapp.android")
        )
        // By name, misspelled, and by a piece of the package name.
        assertEquals("bbc.iplayer.android", AppFuzzyMatcher.addAppSuggestions(installed, emptyList(), "iplyr").first().packageName)
        assertEquals("com.plexapp.android", AppFuzzyMatcher.addAppSuggestions(installed, emptyList(), "plexapp").first().packageName)
        // A preset that isn't installed, by name.
        assertEquals("com.cbs.ott", AppFuzzyMatcher.addAppSuggestions(installed, emptyList(), "paramount").first().packageName)
        // Apps already in the profile aren't offered again.
        assertTrue(AppFuzzyMatcher.addAppSuggestions(installed, listOf("bbc.iplayer.android"), "iplayer").none { it.packageName == "bbc.iplayer.android" })
        assertTrue(AppFuzzyMatcher.addAppSuggestions(installed, emptyList(), " ").isEmpty())
    }

    @Test
    fun onlyAPackageNameIsAddedAsTyped() {
        assertTrue(AppFuzzyMatcher.looksLikePackageName("com.cbs.ott"))
        assertTrue(AppFuzzyMatcher.looksLikePackageName(" bbc.iplayer.android "))
        assertFalse(AppFuzzyMatcher.looksLikePackageName("Paramount+"))
        assertFalse(AppFuzzyMatcher.looksLikePackageName("bbc iplayer"))
        assertFalse(AppFuzzyMatcher.looksLikePackageName("cbs"))
    }

    @Test
    fun anInstalledAppSharingAPresetsName_isToldApartFromIt() {
        val installed = listOf(InstalledTvApp(label = "Paramount+", packageName = "com.cbs.ott.uk"))
        val names = AppFuzzyMatcher.addAppSuggestions(installed, emptyList(), "paramount")
            .filter { it.packageName in setOf("com.cbs.ott", "com.cbs.ott.uk") }
            .map { it.displayName to it.showPackage }
        assertEquals(2, names.size)
        assertEquals(2, names.toSet().size)
        assertTrue(names.toString(), names.any { (name, showPackage) -> showPackage || name.contains("(") })
    }
}
