package tv.tellyport

import tv.tellyport.log.TellyportLog

/** [TellyportApplication] without the process-wide parts of the debug log (see robolectric.properties). */
class TestTellyportApplication : TellyportApplication() {
    override fun installDiagnosticLog() {
        TellyportLog.log.clearSinks()
    }

    override fun logProcessExits() = Unit
}
