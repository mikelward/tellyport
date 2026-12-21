package tv.tellyport.log

import com.mikelward.androidlog.DebugLog

/**
 * Tellyport's debug log (mikelward/androidlog). Lines stay on the device until the user sends a
 * bug report, which carries them as written. So a line never records a profile, a coordinate, a
 * key, a tunnel or exit-node name, or the installed apps (SPEC.md *Privacy*): log what happened
 * and why, with values wrapped in `safe(...)` once they are known to be none of those.
 *
 * A wrapper rather than a [DebugLog] of its own, so that an exception can only be recorded
 * through [failure], which drops every message in its cause chain and keeps the types and
 * frames. An exception's message is written by whatever threw it, and routinely quotes what
 * failed: the built-in Tailscale engine names a missing exit node, a platform call names a
 * network. Only Tellyport's own code reaches [log] directly: the sinks, the report and the crash
 * handler.
 */
object TellyportLog {
    /** The underlying log, for the sinks and the bug report. Record through this object instead. */
    val log: DebugLog = DebugLog()

    fun event(format: String, vararg args: Any?) {
        log.event(format, *args)
    }

    fun pinnedEvent(format: String, vararg args: Any?) {
        log.pinnedEvent(format, *args)
    }

    fun info(format: String, vararg args: Any?) {
        log.info(format, *args)
    }

    fun warning(format: String, vararg args: Any?) {
        log.warning(format, *args)
    }

    /** A warning with the exception behind it, its messages dropped (see the class comment). */
    fun failure(throwable: Throwable, format: String, vararg args: Any?) {
        log.failure(withoutMessages(throwable), format, *args)
    }

    /** [throwable] with every message in its cause chain dropped; its types and frames kept. */
    fun withoutMessages(throwable: Throwable): Throwable = log.offDeviceThrowable(throwable)
}
