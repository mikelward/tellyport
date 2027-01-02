package tv.tellyport.apps

import com.mikelward.androidlog.safe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tv.tellyport.accessibility.AppLaunchInterceptionEngine.Companion.NON_INTERCEPTED_FOREGROUND_APPS
import tv.tellyport.data.AutoDisconnectSettings
import tv.tellyport.data.ProfileRepository
import tv.tellyport.data.RegionalProfile
import tv.tellyport.log.TellyportLog
import tv.tellyport.vpn.ProfileActivationCoordinator

/**
 * Turns the profile off after a while on the Home screen without auto-switch, for a launcher that
 * says when it's showing (see [MappedAppsProvider]). Auto-switch sees Home itself, so while it
 * runs this does nothing.
 */
class HomeWait(
    private val scope: CoroutineScope,
    private val settings: suspend () -> AutoDisconnectSettings,
    private val hasActiveSessionOrVpn: suspend () -> Boolean,
    private val profiles: suspend () -> List<RegionalProfile>,
    private val coordinator: ProfileActivationCoordinator,
    private val autoSwitchRuns: () -> Boolean,
    private val turnOff: suspend () -> Unit
) {
    private val lock = Any()
    private var waiting: Job? = null

    /** Held while an opened app is looked up, so a wait that ends meanwhile holds off until it's known. */
    private val lookup = Mutex()

    /** The launcher's Home came up. A wait that's already going keeps its time. */
    fun onHome() {
        synchronized(lock) {
            if (waiting?.isActive == true) return
            waiting = scope.launch(start = CoroutineStart.LAZY) { waitThenTurnOff() }.also { it.start() }
        }
    }

    /**
     * The launcher's Home went away, for [packageName] if that's known. The wait goes on only in
     * an app no profile has, and that wasn't opened in this region: anything else could be the profile's own app coming back.
     */
    suspend fun onLeft(packageName: String?) = lookup.withLock {
        val elsewhere = packageName != null &&
            packageName !in NON_INTERCEPTED_FOREGROUND_APPS &&
            packageName !in coordinator.appsOnCurrentConnection &&
            ProfileRepository.findProfilesForPackage(profiles(), packageName).isEmpty()
        if (!elsewhere) cancel()
    }

    /** Something that isn't leaving the profile's app came up, such as Tellyport itself. */
    fun cancel() {
        synchronized(lock) {
            waiting?.cancel()
            waiting = null
        }
    }

    private suspend fun waitThenTurnOff() {
        if (autoSwitchRuns()) return
        val now = settings()
        if (!now.enabled) return
        if (!hasActiveSessionOrVpn()) return
        val self = kotlinx.coroutines.currentCoroutineContext()[Job]
        TellyportLog.event("autoDisconnect: Home came up, waiting %s s", safe(now.gracePeriodSeconds))
        delay(now.gracePeriodSeconds.coerceAtLeast(1) * 1_000L)
        lookup.withLock {
            if (autoSwitchRuns() || coordinator.isActivating() || !hasActiveSessionOrVpn()) return
            // From here on it's turning off, which must not be cut short halfway.
            synchronized(lock) {
                if (waiting !== self) return
                waiting = null
            }
        }
        TellyportLog.event("autoDisconnect: turning off after %s s on Home", safe(now.gracePeriodSeconds))
        turnOff()
    }
}
