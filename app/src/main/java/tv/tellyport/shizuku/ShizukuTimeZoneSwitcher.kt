package tv.tellyport.shizuku

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tv.tellyport.log.TellyportLog
import java.util.TimeZone

/**
 * Sets and restores the device's system time zone through Shizuku's privileged shell process.
 */
interface TimeZoneSwitcher {
    fun currentTimeZoneId(): String = TimeZone.getDefault().id
    suspend fun setTimeZone(timeZoneId: String): Boolean
}

class ShizukuTimeZoneSwitcher(
    private val shizuku: ShizukuForceStopper
) : TimeZoneSwitcher {

    override suspend fun setTimeZone(timeZoneId: String): Boolean = withContext(Dispatchers.IO) {
        val applied = shizuku.withShell { it.setTimeZone(timeZoneId) } == true
        if (applied) {
            TellyportLog.event("timezone: Updated system time zone via Shizuku")
        } else {
            TellyportLog.event("timezone: Could not update system time zone via Shizuku")
        }
        applied
    }
}
