package tv.tellyport

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import tv.tellyport.ui.SettingsPage
import tv.tellyport.ui.TellyportDestination
import tv.tellyport.ui.TellyportViewModel

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppSettingsIntentTest {
    /** Runs the screen's composition, which Robolectric otherwise stops after a JVM's first activity. */
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun intent(packageName: String?) = Intent(MainActivity.ACTION_APP_SETTINGS)
        .setPackage(context.packageName)
        .putExtra(Intent.EXTRA_PACKAGE_NAME, packageName)

    private fun waitForPage(activity: MainActivity, wanted: (TellyportDestination.Settings?) -> Boolean) {
        composeRule.waitUntil(10_000) {
            // The view model's updates wait on the main looper, which the rule doesn't always run.
            ShadowLooper.idleMainLooper()
            wanted(page(activity))
        }
        composeRule.waitForIdle()
    }

    private fun page(activity: MainActivity) =
        ViewModelProvider(activity)[TellyportViewModel::class.java].uiState.value.destination as? TellyportDestination.Settings

    @Test
    fun aLauncherFindsThePage() {
        val found = context.packageManager.resolveActivity(intent("com.example.player"), 0)
        assertEquals(MainActivity::class.java.name, found?.activityInfo?.name)
    }

    @Test
    fun opensTheAppsPage_andBackReturnsToTheLauncher() {
        val controller = Robolectric.buildActivity(MainActivity::class.java, intent("com.example.player")).setup()
        val activity = controller.get()
        waitForPage(activity) { it?.page == SettingsPage.APPS }

        activity.onBackPressedDispatcher.onBackPressed()
        assertTrue(activity.isFinishing)
        controller.pause().stop().destroy()
    }

    @Test
    fun opensTheAppsPage_whenTellyportIsAlreadyOpen() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        controller.newIntent(intent("not a package"))
        waitForPage(controller.get()) { it?.page == SettingsPage.APPS && it.openedFromOutside && it.showApp == null }
        controller.pause().stop().destroy()
    }

    @Test
    fun backFromTheAppsPage_staysInTellyport_whenOpenedThere() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        ViewModelProvider(activity)[TellyportViewModel::class.java].openSettings(SettingsPage.APPS)
        waitForPage(activity) { it?.page == SettingsPage.APPS }

        activity.onBackPressedDispatcher.onBackPressed()
        waitForPage(activity) { it == TellyportDestination.Settings() }
        assertFalse(activity.isFinishing)
        controller.pause().stop().destroy()
    }
}
