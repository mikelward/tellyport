package tv.tellyport.shizuku

import android.os.SystemClock

/**
 * The apps Tellyport itself force stopped lately, so the system's "app was force stopped"
 * broadcast for them isn't taken for the user closing the app.
 */
object OwnForceStops {
    /** Long enough for the broadcast to arrive after the stop, short of the user's next close. */
    const val WINDOW_MS = 15_000L

    private val stoppedAt = mutableMapOf<String, Long>()

    fun record(packageName: String, nowMs: Long = SystemClock.elapsedRealtime()) {
        synchronized(stoppedAt) { stoppedAt[packageName] = nowMs }
    }

    fun isRecent(packageName: String, nowMs: Long = SystemClock.elapsedRealtime()): Boolean {
        val at = synchronized(stoppedAt) { stoppedAt[packageName] } ?: return false
        return nowMs - at in 0 until WINDOW_MS
    }
}
