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
}
