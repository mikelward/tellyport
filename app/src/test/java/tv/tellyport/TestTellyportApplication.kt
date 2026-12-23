package tv.tellyport

import tv.tellyport.log.TellyportLog

/**
 * [TellyportApplication] without the process-wide parts of the debug log (see
 * robolectric.properties), or work on background threads that races the tests.
 */
class TestTellyportApplication : TellyportApplication() {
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
