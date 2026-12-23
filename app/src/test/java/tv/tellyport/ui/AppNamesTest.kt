package tv.tellyport.ui

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tv.tellyport.data.RegionalProfile

class AppNamesTest {

    @Test
    fun namesTellSameNamedAppsApart() {
        val names = AppNames(
            listOf(
                InstalledTvApp("Paramount+", "com.cbs.ott"),
                InstalledTvApp("Paramount+", "com.cbs.ott.uk"),
                InstalledTvApp("BBC iPlayer", "bbc.iplayer.android")
            )
        )
        assertEquals("Paramount+ (UK)", names.name("com.cbs.ott.uk"))
        assertEquals("BBC iPlayer", names.name("bbc.iplayer.android"))
        assertEquals("Paramount+ International", names.name("com.cbs.ca"))
    }

    @Test
    fun appList_putsInstalledAppsFirst_andShowsPackagesOnlyWhenNeeded() {
        val profile = RegionalProfile(
            id = "p", name = "London", regionCode = "UK", latitude = 51.5, longitude = -0.12,
            mappedPackages = listOf("au.com.stan.and")
        )
        val entries = AppFuzzyMatcher.buildConfigurableAppList(
            listOf(
                InstalledTvApp("Paramount+", "com.cbs.ott"),
                InstalledTvApp("Paramount+", "com.cbs.app"),
                InstalledTvApp("Paramount+", "com.cbs.ott.uk"),
                InstalledTvApp("BBC iPlayer", "bbc.iplayer.android")
            ),
            listOf(profile)
        )
        assertEquals("au.com.stan.and", entries.last().packageName)
        val byPackage = entries.associateBy { it.packageName }
        assertEquals("UK", byPackage.getValue("com.cbs.ott.uk").tag)
        assertEquals(true, byPackage.getValue("com.cbs.app").showPackage)
        assertEquals(false, byPackage.getValue("bbc.iplayer.android").showPackage)
    }

    @Test
    fun countryName_readsTellyportsUkAndRejectsWhatIsntACountry() {
        assertEquals("United Kingdom", countryName("UK", Locale.US))
        assertEquals("Australia", countryName("au", Locale.US))
        assertNull(countryName("EU", Locale.US))
        assertNull(countryName("", Locale.US))
    }

    @Test
    fun aKnownAppGoesByItsPresetName_notItsOwnLabel() {
        val apps = listOf(InstalledTvApp("Unplugged", "com.google.android.apps.youtube.unplugged"))
        assertEquals("YouTube TV", AppNames(apps).name("com.google.android.apps.youtube.unplugged"))
        assertEquals(
            "YouTube TV",
            AppFuzzyMatcher.buildConfigurableAppList(apps, emptyList()).single().label
        )
    }

    @Test
    fun aTile_namesTheApp_onlyWhenItsFlagDoesntTellItApart() {
        fun shown(apps: List<InstalledTvApp>, pkg: String): Boolean {
            val names = AppNames(apps)
            return appTileShowsName(names, pkg)
        }
        val ukAndUs = listOf(InstalledTvApp("Paramount+", "com.cbs.ott"), InstalledTvApp("Paramount+", "com.cbs.ott.uk"))
        assertEquals(false, shown(ukAndUs, "com.cbs.ott.uk"))
        val twoUk = listOf(InstalledTvApp("Paramount+", "com.cbs.ott.uk"), InstalledTvApp("Paramount+", "com.cbs.app.uk"))
        assertEquals(true, shown(twoUk, "com.cbs.ott.uk"))
        assertEquals(true, shown(twoUk, "com.cbs.app.uk"))
    }

    @Test
    fun paramountPlusPhoneApp_besideItsTvApp_isJustParamountPlus() {
        val names = AppNames(
            listOf(InstalledTvApp(label = "Paramount+", packageName = "com.cbs.app")),
            otherPackages = listOf("com.cbs.ott")
        )
        assertEquals("Paramount+", names.name("com.cbs.ott"))
        assertEquals("Paramount+", names.name("com.cbs.app"))
    }
}
