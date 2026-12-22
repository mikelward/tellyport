package tv.tellyport.apps

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.Uri
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.datastore.core.DataStoreFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import tv.tellyport.data.ProfileRepository
import tv.tellyport.data.ProfileStoreSerializer
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppShortcutsPublishTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun shortcutIds(context: Context) =
        ShortcutManagerCompat.getDynamicShortcuts(context).map { it.id }

    @Test
    fun aMappedAppInstalledLater_getsItsShortcut_andLosesItWhenRemoved() = runTest(StandardTestDispatcher()) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val storeJob = SupervisorJob()
        val repository = ProfileRepository(
            DataStoreFactory.create(
                serializer = ProfileStoreSerializer,
                scope = CoroutineScope(storeJob + dispatcher),
                produceFile = { tempFolder.root.resolve("shortcuts.json") }
            )
        )
        // Delivers broadcasts, then runs what they started.
        fun settle() {
            ShadowLooper.idleMainLooper()
            runCurrent()
        }
        try {
            repository.upsertProfile(
                RegionalProfile(
                    id = "ny", name = "New York", regionCode = "US", latitude = 40.7, longitude = -74.0,
                    vpnBackend = VpnBackend.TAILSCALE, mappedPackages = listOf("com.cbs.ott")
                )
            )
            backgroundScope.launch { AppShortcuts.keepPublished(context, repository, dispatcher) }
            settle()
            assertEquals(emptyList<String>(), shortcutIds(context))

            shadowOf(context.packageManager).installPackage(
                PackageInfo().apply {
                    packageName = "com.cbs.ott"
                    applicationInfo = ApplicationInfo().apply { packageName = "com.cbs.ott" }
                }
            )
            context.sendBroadcast(Intent(Intent.ACTION_PACKAGE_ADDED, Uri.parse("package:com.cbs.ott")))
            settle()
            assertEquals(listOf("open:ny:com.cbs.ott"), shortcutIds(context))

            shadowOf(context.packageManager).deletePackage("com.cbs.ott")
            context.sendBroadcast(Intent(Intent.ACTION_PACKAGE_REMOVED, Uri.parse("package:com.cbs.ott")))
            settle()
            assertEquals(emptyList<String>(), shortcutIds(context))
        } finally {
            storeJob.cancel()
        }
    }
}
