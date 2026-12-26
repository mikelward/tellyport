package tv.tellyport

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestDispatcher
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.coroutines.ContinuationInterceptor

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TestTellyportApplicationTest {

    @Test
    fun applicationScope_usesTestDispatcher_andCancelsOnTerminate() {
        val app = ApplicationProvider.getApplicationContext<TellyportApplication>()
        val dispatcher = app.applicationScope.coroutineContext[ContinuationInterceptor]
        assertTrue(
            "Expected TestDispatcher in tests, got $dispatcher",
            dispatcher is TestDispatcher
        )

        var cancelled = false
        val job = app.applicationScope.launch {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        assertTrue(job.isActive)

        app.onTerminate()

        assertFalse(app.applicationScope.isActive)
        assertTrue(cancelled)
    }
}
