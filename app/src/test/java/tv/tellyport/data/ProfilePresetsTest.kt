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
}
