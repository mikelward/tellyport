package tv.tellyport.apps

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import tv.tellyport.MainActivity
import tv.tellyport.TellyportApplication
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LauncherOpenAppActivityTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<TellyportApplication>()
    private var controller: ActivityController<LauncherOpenAppActivity>? = null

    @After
    fun tearDown() {
        controller?.pause()?.stop()?.destroy()
    }

    private fun open(packageName: String): LauncherOpenAppActivity {
        val intent = Intent(LauncherOpenAppActivity.ACTION_OPEN_APP_IN_REGION)
            .setPackage((app as Context).packageName)
            .putExtra(Intent.EXTRA_PACKAGE_NAME, packageName)
        return Robolectric.buildActivity(LauncherOpenAppActivity::class.java, intent).also { controller = it }.setup().get()
    }

    private fun install(packageName: String) {
        val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName)
        val info = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                this.packageName = packageName
                name = "$packageName.Main"
                applicationInfo = android.content.pm.ApplicationInfo().apply { this.packageName = packageName }
            }
        }
        shadowOf(app.packageManager).installPackage(android.content.pm.PackageInfo().apply { this.packageName = packageName; applicationInfo = info.activityInfo.applicationInfo })
        @Suppress("DEPRECATION")
        shadowOf(app.packageManager).addResolveInfoForIntent(launch, info)
    }

    private fun waitFor(condition: () -> Boolean) = composeRule.waitUntil(10_000) {
        ShadowLooper.idleMainLooper()
        condition()
    }

    private fun shows(text: String) = composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun anAppNoProfileHas_opens_andThisCloses() {
        install("com.example.news")
        val activity = open("com.example.news")
        waitFor { activity.isFinishing }
        assertEquals("com.example.news", shadowOf(app).nextStartedActivity.let { it.`package` ?: it.component?.packageName })
    }

    @Test
    fun anAppThatCannotOpenYet_saysWhy_andOpensTellyport() {
        install("com.example.player")
        runBlocking {
            app.profileRepository.setVerifyEgressCountry(false)
            app.profileRepository.setUseLocalConnectionInRightCountry(false)
            app.profileRepository.upsertProfile(
                RegionalProfile(
                    id = "ny", name = "New York", regionCode = "US", latitude = 40.71, longitude = -74.0,
                    vpnBackend = VpnBackend.UNCONFIGURED, mappedPackages = listOf("com.example.player")
                )
            )
        }
        val activity = open("com.example.player")
        waitFor { shows("Open Tellyport") }
        assertFalse(activity.isFinishing)
        assertNull("the app isn't opened in the wrong region", shadowOf(app).nextStartedActivity)

        composeRule.onNodeWithText("Open Tellyport").performClick()
        waitFor { activity.isFinishing }
        assertEquals(MainActivity::class.java.name, shadowOf(activity).nextStartedActivity.component?.className)
    }

    @Test
    fun somethingThatIsNotAnApp_opensNothing() {
        val activity = open("not an app")
        assertTrue(activity.isFinishing)
        assertNull(OpenAppRequests.requests.value)
    }

    @Test
    fun showingOpenAnyway_withNothingToOffer_closes() {
        val intent = Intent(LauncherOpenAppActivity.ACTION_SHOW_OPEN_ANYWAY).setPackage((app as Context).packageName)
        val activity = Robolectric.buildActivity(LauncherOpenAppActivity::class.java, intent).also { controller = it }.setup().get()
        waitFor { activity.isFinishing }
        assertNull(shadowOf(app).nextStartedActivity)
    }
}
