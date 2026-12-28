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

    private fun profile(
        id: String,
        regionCode: String = "US",
        name: String = id,
        vararg packages: String,
        icon: String? = null,
    ) = RegionalProfile(
        id = id,
        name = name,
        regionCode = regionCode,
        latitude = 40.71,
        longitude = -74.0,
        mappedPackages = packages.toList(),
        icon = icon,
    )

    @Test
    fun theList_hasEachAppProfilePair_withRegionInfo_andDistinctPackages() {
        val profiles = listOf(
            profile("ny", "us", "New York", "com.cbs.ott", " bbc.iplayer.android "),
            profile("ldn", "uk", "London", "bbc.iplayer.android", "com.itv.itvxhub", "", icon = "🏠"),
        )
        assertEquals(listOf("com.cbs.ott", "bbc.iplayer.android", "com.itv.itvxhub"), MappedAppsProvider.mappedPackages(profiles))
        assertEquals(
            listOf(
                MappedAppsProvider.MappedApp("com.cbs.ott", "US", "New York", "ny", "🇺🇸"),
                MappedAppsProvider.MappedApp("bbc.iplayer.android", "US", "New York", "ny", "🇺🇸"),
                MappedAppsProvider.MappedApp("bbc.iplayer.android", "GB", "London", "ldn", "🏠"),
                MappedAppsProvider.MappedApp("com.itv.itvxhub", "GB", "London", "ldn", "🏠"),
            ),
            MappedAppsProvider.mappedApps(profiles),
        )
    }

    @Test
    fun aLauncherCanSayWhetherItsHomeIsShowing() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        fun say(showing: Boolean?, opened: String? = null) = context.contentResolver.update(
            MappedAppsProvider.homeUri(context),
            android.content.ContentValues().apply {
                put(MappedAppsProvider.COLUMN_SHOWING, showing)
                put(MappedAppsProvider.COLUMN_PACKAGE, opened)
            },
            null,
            null,
        )
        assertEquals(1, say(showing = true))
        assertEquals(1, say(showing = false, opened = "com.example.app"))
        assertEquals(1, say(showing = false))
        assertEquals(0, say(showing = null))
    }

    @Test
    fun activeRegion_matchesActiveProfileOrNull_andNormalizesUkToGb() {
        val profiles = listOf(
            profile("ny", "us", "New York", "com.cbs.ott"),
            profile("ldn", "uk", "London", "bbc.iplayer.android"),
            profile("home", "uk", "Home UK", icon = "🏠"),
        )
        assertNull(MappedAppsProvider.activeRegion(profiles, null))
        assertNull(MappedAppsProvider.activeRegion(profiles, "missing"))
        assertEquals(
            MappedAppsProvider.ActiveRegion("GB", "London", "ldn", "🇬🇧"),
            MappedAppsProvider.activeRegion(profiles, "ldn"),
        )
        assertEquals(
            MappedAppsProvider.ActiveRegion("GB", "Home UK", "home", "🏠"),
            MappedAppsProvider.activeRegion(profiles, "home"),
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

            // Changing the profile icon updates the launcher's badge -> notifies.
            profiles.value = listOf(profile("ny", "US", "New York", "com.cbs.ott", icon = "🗽"))
            runCurrent()
            assertEquals(3, notices)

            // Adding an app -> notifies.
            profiles.value = listOf(profile("ny", "US", "New York", "com.cbs.ott", "bbc.iplayer.android", icon = "🗽"))
            runCurrent()
            assertEquals(4, notices)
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

            profiles.value = listOf(profile("ny", "US", "New York", "com.cbs.ott", icon = "🗽"))
            runCurrent()
            assertEquals(3, notices)

            activeId.value = null
            runCurrent()
            assertEquals(4, notices)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun allProfiles_listsEveryConfiguredProfile_andNotifiesOnChange() = runTest(StandardTestDispatcher()) {
        val profiles = listOf(
            profile("ny", "us", "New York"),
            profile("ldn", "uk", "London", icon = "⚽"),
            profile("", "au", "BlankId"),
        )
        assertEquals(
            listOf(
                MappedAppsProvider.ActiveRegion("US", "New York", "ny", "🇺🇸"),
                MappedAppsProvider.ActiveRegion("GB", "London", "ldn", "⚽"),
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

            flow.value = listOf(profile("ny", "US", "New York", icon = "🏠"))
            runCurrent()
            assertEquals(2, notices)

            flow.value = listOf(profile("ny", "US", "New York", icon = "🏠"), profile("ldn", "uk", "London"))
            runCurrent()
            assertEquals(3, notices)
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
    fun linkIntent_stripsBrowsableCategoryFromSearchIntents() {
        val raw = Intent(Intent.ACTION_SEARCH)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .putExtra(android.app.SearchManager.QUERY, "reacher")
            .setPackage("com.amazon.avod.thirdpartyclient")
            .toUri(Intent.URI_INTENT_SCHEME)
        val parsed = VpnController.linkIntent(raw, "com.amazon.avod.thirdpartyclient")!!
        assertEquals(Intent.ACTION_SEARCH, parsed.action)
        assertEquals("com.amazon.avod.thirdpartyclient", parsed.`package`)
        assertEquals("reacher", parsed.getStringExtra(android.app.SearchManager.QUERY))
        assertFalse(parsed.hasCategory(Intent.CATEGORY_BROWSABLE))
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

    @Test
    fun launchApp_startsChannel4AfreshForALiveChannelOnly() {
        val started = mutableListOf<Intent>()
        val controller = VpnController(object : IntentDispatcher {
            override fun sendBroadcast(intent: Intent) = Unit
            override fun startActivity(intent: Intent): Boolean = started.add(intent)
            override fun resolveLaunchIntent(packageName: String): Intent =
                Intent(Intent.ACTION_MAIN).setPackage(packageName)
        })
        fun startsAfresh(packageName: String, link: String?): Boolean {
            started.clear()
            assertTrue(controller.launchApp(packageName, linkUri = link))
            val intent = started.single()
            assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
            return intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0
        }

        assertTrue(startsAfresh("com.channel4.ondemand", "https://www.channel4.com/now/C4"))
        assertFalse(startsAfresh("com.channel4.ondemand", "https://www.channel4.com/programmes/bake-off"))
        assertFalse(startsAfresh("com.channel4.ondemand", null))
        assertFalse(startsAfresh("bbc.iplayer.android", "https://www.channel4.com/now/C4"))
    }

    @Test
    fun launchApp_keepsChannel4sPlaceWhenItDoesntTakeTheLiveLink() {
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

        assertTrue(controller.launchApp("com.channel4.ondemand", linkUri = "https://www.channel4.com/now/C4"))
        assertEquals(Intent.ACTION_MAIN, started.last().action)
        assertEquals(0, started.last().flags and Intent.FLAG_ACTIVITY_CLEAR_TASK)
    }
}
