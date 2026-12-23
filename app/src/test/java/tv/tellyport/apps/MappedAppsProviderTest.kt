package tv.tellyport.apps

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.RegionalProfile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MappedAppsProviderTest {

    private fun profile(id: String, vararg packages: String) = RegionalProfile(
        id = id, name = id, regionCode = "US", latitude = 40.71, longitude = -74.0, mappedPackages = packages.toList()
    )

    @Test
    fun theList_hasEachAppWithAProfile_once() {
        val profiles = listOf(profile("ny", "com.cbs.ott", " bbc.iplayer.android "), profile("ldn", "bbc.iplayer.android", ""))
        assertEquals(listOf("com.cbs.ott", "bbc.iplayer.android"), MappedAppsProvider.mappedPackages(profiles))
    }

    @Test
    fun launchersHear_whenTheAppsChange_notWhenAnythingElseDoes() = runTest(StandardTestDispatcher()) {
        var notices = 0
        val profiles = MutableStateFlow(listOf(profile("ny", "com.cbs.ott")))
        val job = launch { MappedAppsProvider.notifyWhenAppsChange(profiles) { notices++ } }
        try {
            runCurrent()
            assertEquals(1, notices)

            profiles.value = listOf(profile("ny", "com.cbs.ott").copy(name = "New York"))
            runCurrent()
            assertEquals("a rename isn't news to a launcher", 1, notices)

            profiles.value = listOf(profile("ny", "com.cbs.ott", "bbc.iplayer.android"))
            runCurrent()
            assertEquals(2, notices)
        } finally {
            job.cancel()
        }
    }
}
