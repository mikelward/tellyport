package tv.tellyport.apps

import org.junit.Assert.assertEquals
import org.junit.Test

class AppDisambiguationTest {

    @Test
    fun sameNameAppsGetTheCountryInTheirPackage() {
        val apps = listOf(
            AppIdentity("Paramount+", "com.cbs.ott"),
            AppIdentity("Paramount+", "com.cbs.ott.uk"),
            AppIdentity("Paramount+", "com.cbs.ott.au")
        )
        val tags = computeDisambiguators(apps)
        assertEquals(mapOf("com.cbs.ott.uk" to "UK", "com.cbs.ott.au" to "AU"), tags)
        assertEquals(emptySet<String>(), indistinguishablePackages(apps, tags))
    }

    @Test
    fun aCountrySuffixInTheNameCounts() {
        val tags = computeDisambiguators(
            listOf(AppIdentity("Stan", "au.com.stan.and"), AppIdentity("Stan US", "au.com.stan.us"))
        )
        assertEquals("US", tags["au.com.stan.us"])
    }

    @Test
    fun differentAppsAreLeftAlone() {
        val apps = listOf(
            AppIdentity("BBC iPlayer", "bbc.iplayer.android"),
            AppIdentity("BBC Sounds", "uk.co.bbc.sounds"),
            AppIdentity("Prime Video", "com.amazon.avod.thirdpartyclient")
        )
        val tags = computeDisambiguators(apps)
        assertEquals(emptyMap<String, String>(), tags)
        assertEquals(emptySet<String>(), indistinguishablePackages(apps, tags))
    }

    @Test
    fun withNoCountryToGoOn_onlyThePackageTellsThemApart() {
        val apps = listOf(AppIdentity("Paramount+", "com.cbs.ott"), AppIdentity("Paramount+", "com.cbs.app"))
        val tags = computeDisambiguators(apps)
        assertEquals(emptyMap<String, String>(), tags)
        assertEquals(setOf("com.cbs.ott", "com.cbs.app"), indistinguishablePackages(apps, tags))
    }
}
