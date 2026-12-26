package tv.tellyport

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import tv.tellyport.log.TellyportLog

/**
 * [TellyportApplication] without the process-wide parts of the debug log (see
 * robolectric.properties), running [applicationScope] on a test dispatcher so startup
 * work never races Robolectric's [android.net.ConnectivityManager] on background threads.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TestTellyportApplication : TellyportApplication() {
    override fun applicationDispatcher(): CoroutineDispatcher = UnconfinedTestDispatcher()

    override fun installDiagnosticLog() {
        TellyportLog.log.clearSinks()
    }

    override fun logProcessExits() = Unit

    // It reads Robolectric's ConnectivityManager on a background thread while a test changes it,
    // which can throw into whichever test is running. No test relies on it.
    override suspend fun reconcileSavedSession() = Unit

    // For the same reason.
    override fun watchForWifiProfileEnding() = Unit
}
