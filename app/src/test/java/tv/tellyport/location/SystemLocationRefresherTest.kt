package tv.tellyport.location

import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SystemLocationRefresherTest {

    private val directExecutor = Executor { it.run() }

    @Test
    fun refresh_skipsWhenLocationPermissionNotGranted() = runTest {
        val context = RuntimeEnvironment.getApplication()
        var managerQueried = false
        val refresher = SystemLocationRefresher(
            context = context,
            locationManagerProvider = {
                managerQueried = true
                context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            },
            hasLocationPermission = { false },
            callbackExecutor = directExecutor
        )

        assertFalse(refresher.refresh())
        assertFalse(managerQueried)
    }

    @Test
    fun refresh_skipsWhenNoProviderEnabled() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val shadow = Shadows.shadowOf(manager)
        shadow.setProviderEnabled(LocationManager.FUSED_PROVIDER, false)
        shadow.setProviderEnabled(LocationManager.GPS_PROVIDER, false)
        shadow.setProviderEnabled(LocationManager.NETWORK_PROVIDER, false)

        val refresher = SystemLocationRefresher(
            context = context,
            timeoutMs = 500L,
            locationManagerProvider = { manager },
            hasLocationPermission = { true },
            callbackExecutor = directExecutor
        )

        assertFalse(refresher.refresh())
    }

    @Test
    fun refresh_receivesFixFromEnabledProvider() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val shadow = Shadows.shadowOf(manager)
        shadow.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        shadow.setProviderEnabled(LocationManager.FUSED_PROVIDER, false)

        val refresher = SystemLocationRefresher(
            context = context,
            timeoutMs = 2_000L,
            locationManagerProvider = { manager },
            hasLocationPermission = { true },
            callbackExecutor = directExecutor
        )

        val job = async { refresher.refresh() }
        runCurrent()

        val fix = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 51.5074
            longitude = -0.1278
            time = System.currentTimeMillis()
        }
        shadow.simulateLocation(fix)
        runCurrent()

        assertTrue(job.await())
    }

    @Test
    fun refresh_timesOutCleanlyWhenNoFixArrives() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val shadow = Shadows.shadowOf(manager)
        shadow.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        shadow.setProviderEnabled(LocationManager.FUSED_PROVIDER, false)

        val refresher = SystemLocationRefresher(
            context = context,
            timeoutMs = 500L,
            locationManagerProvider = { manager },
            hasLocationPermission = { true },
            callbackExecutor = directExecutor
        )

        val job = async { refresher.refresh() }
        advanceTimeBy(600L)
        runCurrent()

        assertFalse(job.await())
    }

    @Test
    fun refresh_rethrowsCancellationException() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val shadow = Shadows.shadowOf(manager)
        shadow.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        shadow.setProviderEnabled(LocationManager.FUSED_PROVIDER, false)

        val refresher = SystemLocationRefresher(
            context = context,
            timeoutMs = 5_000L,
            locationManagerProvider = { manager },
            hasLocationPermission = { true },
            callbackExecutor = directExecutor
        )

        var returnedNormally = false
        val job = async {
            refresher.refresh()
            returnedNormally = true
        }
        runCurrent()
        job.cancel()
        runCurrent()

        assertTrue(job.isCancelled)
        assertFalse(returnedNormally)
    }
}
