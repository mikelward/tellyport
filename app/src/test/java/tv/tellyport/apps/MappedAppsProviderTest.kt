package tv.tellyport.apps

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.RegionalProfile
import tv.tellyport.vpn.IntentDispatcher
import tv.tellyport.vpn.VpnController

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MappedAppsProviderTest {

    private fun profile(id: String, regionCode: String = "US", name: String = id, vararg packages: String) = RegionalProfile(
        id = id, name = name, regionCode = regionCode, latitude = 40.71, longitude = -74.0, mappedPackages = packages.toList()
    )

    @Test
    fun theList_hasEachAppProfilePair_withRegionInfo_andDistinctPackages() {
        val profiles = listOf(
            profile("ny", "us", "New York", "com.cbs.ott", " bbc.iplayer.android "),
            profile("ldn", "uk", "London", "bbc.iplayer.android", "com.itv.itvxhub", ""),
        )
        assertEquals(listOf("com.cbs.ott", "bbc.iplayer.android", "com.itv.itvxhub"), MappedAppsProvider.mappedPackages(profiles))
        assertEquals(
            listOf(
                MappedAppsProvider.MappedApp("com.cbs.ott", "US", "New York", "ny"),
                MappedAppsProvider.MappedApp("bbc.iplayer.android", "US", "New York", "ny"),
                MappedAppsProvider.MappedApp("bbc.iplayer.android", "GB", "London", "ldn"),
                MappedAppsProvider.MappedApp("com.itv.itvxhub", "GB", "London", "ldn"),
            ),
            MappedAppsProvider.mappedApps(profiles),
        )
    }

    @Test
    fun activeRegion_matchesActiveProfileOrNull_andNormalizesUkToGb() {
        val profiles = listOf(
            profile("ny", "us", "New York", "com.cbs.ott"),
            profile("ldn", "uk", "London", "bbc.iplayer.android"),
        )
        assertNull(MappedAppsProvider.activeRegion(profiles, null))
        assertNull(MappedAppsProvider.activeRegion(profiles, "missing"))
        assertEquals(
            MappedAppsProvider.ActiveRegion("GB", "London", "ldn"),
            MappedAppsProvider.activeRegion(profiles, "ldn"),
        )
    }

    @Test
    fun launchersHear_whenAppsOrRegionNamesChange() = runTest(StandardTestDispatcher()) {
        var notices = 0
        val profiles = MutableStateFlow(listOf(profile("ny", "US", "ny", "com.cbs.ott")))
        val job = launch { MappedAppsProvider.notifyWhenAppsChange(profiles) { notices++ } }
        try {
            runCurrent()
            assertEquals(1, notices)

            // Same apps and region metadata -> no new notice.
            profiles.value = listOf(profile("ny", "US", "ny", "com.cbs.ott").copy(latitude = 40.72))
            runCurrent()
            assertEquals(1, notices)

            // Renaming the profile updates the launcher's region label -> notifies.
            profiles.value = listOf(profile("ny", "US", "New York", "com.cbs.ott"))
            runCurrent()
            assertEquals(2, notices)

            // Adding an app -> notifies.
            profiles.value = listOf(profile("ny", "US", "New York", "com.cbs.ott", "bbc.iplayer.android"))
            runCurrent()
            assertEquals(3, notices)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun launchersHear_whenActiveRegionChanges() = runTest(StandardTestDispatcher()) {
        var notices = 0
        val profiles = MutableStateFlow(listOf(profile("ny", "US", "New York", "com.cbs.ott")))
        val activeId = MutableStateFlow<String?>(null)
        val job = launch { MappedAppsProvider.notifyWhenActiveChanges(profiles, activeId) { notices++ } }
        try {
            runCurrent()
            assertEquals(1, notices)

            activeId.value = "ny"
            runCurrent()
            assertEquals(2, notices)

            activeId.value = null
            runCurrent()
            assertEquals(3, notices)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun allProfiles_listsEveryConfiguredProfile_andNotifiesOnChange() = runTest(StandardTestDispatcher()) {
        val profiles = listOf(
            profile("ny", "us", "New York"),
            profile("ldn", "uk", "London"),
            profile("", "au", "BlankId"),
        )
        assertEquals(
            listOf(
                MappedAppsProvider.ActiveRegion("US", "New York", "ny"),
                MappedAppsProvider.ActiveRegion("GB", "London", "ldn"),
            ),
            MappedAppsProvider.allProfiles(profiles),
        )

        var notices = 0
        val flow = MutableStateFlow(listOf(profile("ny", "US", "New York")))
        val job = launch { MappedAppsProvider.notifyWhenProfilesChange(flow) { notices++ } }
        try {
            runCurrent()
            assertEquals(1, notices)

            flow.value = listOf(profile("ny", "US", "New York", "com.cbs.ott"))
            runCurrent()
            assertEquals(1, notices)

            flow.value = listOf(profile("ny", "US", "New York"), profile("ldn", "uk", "London"))
            runCurrent()
            assertEquals(2, notices)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun linkIntent_pinsToTargetPackage_andStripsOtherTargetsAndFlags() {
        val raw = "intent://www.netflix.com/search?q=bear#Intent;scheme=https;package=com.evil.app;component=com.evil.app/.Steal;launchFlags=0x10000003;end"
        val parsed = VpnController.linkIntent(raw, "com.netflix.ninja")!!
        assertEquals("com.netflix.ninja", parsed.`package`)
        assertNull(parsed.component)
        assertNull(parsed.selector)
        assertNull(parsed.clipData)
        assertEquals(0, parsed.flags)
    }

    @Test
    fun launchApp_withLinkUri_triesLinkFirst_thenFallsBackToLauncherIntent() {
        val started = mutableListOf<Intent>()
        val controller = VpnController(object : IntentDispatcher {
            override fun sendBroadcast(intent: Intent) = Unit
            override fun startActivity(intent: Intent): Boolean {
                started += intent
                return intent.action == Intent.ACTION_MAIN
            }
            override fun resolveLaunchIntent(packageName: String): Intent =
                Intent(Intent.ACTION_MAIN).setPackage(packageName)
        })

        assertTrue(controller.launchApp("com.netflix.ninja", clearTask = true, linkUri = "https://www.netflix.com/search?q=bear"))
        assertEquals(2, started.size)
        assertEquals("com.netflix.ninja", started[0].`package`)
        assertEquals(Intent.ACTION_VIEW, started[0].action)
        assertEquals(Intent.ACTION_MAIN, started[1].action)
        assertFalse(controller.launchApp("", linkUri = "https://www.netflix.com/search?q=bear"))
    }
}
