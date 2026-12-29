package tv.tellyport.apps

import com.mikelward.androidlog.safe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import tv.tellyport.data.AutoDisconnectSettings
import tv.tellyport.data.RegionalProfile
import tv.tellyport.log.TellyportLog

/**
 * Watches the active profile's mapped apps through Shizuku while
 * [AutoDisconnectSettings.whenAppCloses] is on. Once at least one of the profile's apps has been
 * seen running and every mapped app later stops running, calls [onClosed] to turn the profile off.
 *
 * A null answer from [isPackageRunning] means Shizuku wasn't available or the check failed, which
 * is ignored so a transient Shizuku error never turns off an active VPN.
 */
class AppCloseWatcher(
    private val scope: CoroutineScope,
    private val settingsProvider: suspend () -> AutoDisconnectSettings,
    private val activeProfileProvider: suspend () -> RegionalProfile?,
    private val isPackageRunning: suspend (String) -> Boolean?,
    private val isActivating: () -> Boolean,
    private val isOwnForceStop: (String) -> Boolean = { false },
    private val extraPackagesProvider: () -> Set<String> = { emptySet() },
    private val stateTokenProvider: () -> Pair<Long, Long>? = { null },
    private val onClosed: suspend (RegionalProfile, Pair<Long, Long>?) -> Unit,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS
) {
    private val lock = Any()
    private var watchJob: Job? = null
    private var watchedProfileId: String? = null
    private var sawRunning = false

    fun start(): Job = synchronized(lock) {
        watchJob?.takeIf { it.isActive } ?: scope.launch {
            while (isActive) {
                try {
                    checkOnce()
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    TellyportLog.failure(ex, "autoDisconnect: App-close check failed")
                }
                delay(pollIntervalMs)
            }
        }.also { watchJob = it }
    }

    fun stop() {
        synchronized(lock) {
            watchJob?.cancel()
            watchJob = null
            watchedProfileId = null
            sawRunning = false
        }
    }

    /** Runs a single poll step; returns the profile that was turned off, or null. */
    suspend fun checkOnce(): RegionalProfile? {
        if (!settingsProvider().whenAppCloses || isActivating()) {
            resetTracking()
            return null
        }
        val profile = activeProfileProvider()
        val tokenBeforePoll = stateTokenProvider()
        val packages = if (profile == null) {
            emptyList()
        } else {
            watchedPackages(profile)
        }
        if (profile == null || packages.isEmpty()) {
            resetTracking()
            return null
        }
        if (watchedProfileId != profile.id) {
            watchedProfileId = profile.id
            sawRunning = false
        }

        var anyRunning = false
        var anyUnknown = false
        for (pkg in packages) {
            when (isPackageRunning(pkg)) {
                true -> {
                    anyRunning = true
                    break
                }
                null -> anyUnknown = true
                false -> Unit
            }
        }
        if (anyRunning) {
            sawRunning = true
            return null
        }
        if (anyUnknown || !sawRunning) return null

        // Re-check before turning off in case a new activation started, another compatible app
        // opened during the shell calls, or Tellyport just force-stopped an app.
        if (!settingsProvider().whenAppCloses || isActivating()) return null
        if (stateTokenProvider() != tokenBeforePoll) return null
        val currentProfile = activeProfileProvider() ?: return null
        if (currentProfile.id != profile.id) return null
        val currentPackages = watchedPackages(currentProfile)
        if (currentPackages.any { it !in packages }) return null
        if (currentPackages.any { isOwnForceStop(it) }) return null

        TellyportLog.event("autoDisconnect: %s's app closed (Shizuku); turning it off", safe(profile.id))
        resetTracking()
        onClosed(profile, tokenBeforePoll)
        return profile
    }

    private fun watchedPackages(profile: RegionalProfile): List<String> =
        (profile.mappedPackages + extraPackagesProvider())
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()

    private fun resetTracking() {
        watchedProfileId = null
        sawRunning = false
    }

    companion object {
        const val DEFAULT_POLL_INTERVAL_MS = 2_000L
    }
}
