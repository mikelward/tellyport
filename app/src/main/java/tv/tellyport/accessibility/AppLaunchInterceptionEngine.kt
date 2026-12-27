package tv.tellyport.accessibility

import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tv.tellyport.data.AutoDisconnectSettings
import tv.tellyport.apps.AppCloseTurnOff
import tv.tellyport.log.TellyportLog
import com.mikelward.androidlog.safe
import tv.tellyport.data.ProfileRepository
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.shizuku.PackageForceStopper
import tv.tellyport.vpn.ActivationProgress
import tv.tellyport.vpn.ProfileActivationCoordinator
import tv.tellyport.vpn.VpnController
import java.util.concurrent.atomic.AtomicLong

/**
 * Outcome returned by [AppLaunchInterceptionEngine.handleWindowStateChanged] for observability
 * and deterministic unit testing.
 */
sealed class InterceptionOutcome {
    data object Ignored : InterceptionOutcome()
    data object AlreadySatisfied : InterceptionOutcome()
    data object Debounced : InterceptionOutcome()
    data object HomeGraceTimerScheduled : InterceptionOutcome()
    data class Intercepted(
        val packageName: String,
        val profileId: String,
        val progress: ActivationProgress
    ) : InterceptionOutcome()
}

/**
 * Pure, testable interception engine driven by [AppLaunchAccessibilityService].
 *
 * Strictly handles [AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED], ignores Tellyport itself,
 * SystemUI/dialogs, keyboards, VPN apps, and stock TV launchers, manages the Home Launcher
 * auto-disconnect grace timer, and performs mutex-protected debounced interception for mapped
 * streaming apps. If the user opens a distinct mapped app while an earlier interception is still
 * waiting on VPN/mock-location, the stale interception is superseded so the latest app wins.
 */
class AppLaunchInterceptionEngine(
    private val scope: CoroutineScope,
    private val profilesProvider: suspend () -> List<RegionalProfile>,
    private val autoDisconnectSettingsProvider: suspend () -> AutoDisconnectSettings,
    private val hasActiveSessionOrVpn: suspend () -> Boolean,
    // The profile that is on now, if any: its app being closed can turn it off.
    private val activeProfileIdProvider: suspend () -> String? = { null },
    private val coordinator: ProfileActivationCoordinator,
    private val forceStopper: PackageForceStopper,
    private val performGlobalHomeAction: () -> Boolean,
    private val showToast: (String) -> Unit = {},
    private val showBanner: (message: String, isWarning: Boolean) -> Unit = { msg, _ -> showToast(msg) },
    // Shows why the app wasn't opened with a way to open it anyway; false if it couldn't.
    private val showOpenAnyway: () -> Boolean = { false },
    // Monotonic: a wall-clock jump (e.g. NTP sync after boot) must not suppress interception.
    private val clockElapsedMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val relaunchDebounceMs: Long = DEFAULT_RELAUNCH_DEBOUNCE_MS,
    private val additionalLauncherPackages: Set<String> = emptySet(),
    // Tellyport stopped the app itself (see OwnForceStops).
    isOwnForceStop: (String) -> Boolean = { false }
) {
    private val appCloseTurnOff = AppCloseTurnOff(
        autoDisconnectSettingsProvider = autoDisconnectSettingsProvider,
        hasActiveSessionOrVpn = hasActiveSessionOrVpn,
        profilesProvider = profilesProvider,
        activeProfileIdProvider = activeProfileIdProvider,
        coordinator = coordinator,
        isOwnForceStop = isOwnForceStop
    )

    private val interceptionMutex = Mutex()
    private val flightLock = Any()
    private val recentRelaunchTimestamps = mutableMapOf<String, Long>()
    private val homeTimerLock = Any()
    private var homeDisconnectJob: Job? = null
    private val eventSequence = AtomicLong(0L)
    private var latestForegroundSequence = 0L

    private var inFlightPackage: String? = null
    private var inFlightJob: Job? = null

    // Sequence of the last Home event seen during the in-flight interception, and whether the
    // app opening again now would be the user reopening it. Guarded by flightLock.
    private var inFlightHomeSequence: Long? = null
    private var inFlightAppSentHome = false
    private var inFlightRelaunching = false

    // The first Home event since the app was last opened. Guarded by flightLock.
    private var inFlightFirstHomeSequence: Long? = null

    // The user went Home and opened an app that needs no switch: the intercepted app must not
    // come up over it. The sequence of that opening, as events can be handled out of order.
    // Guarded by flightLock.
    private var inFlightLeftSequence: Long? = null

    @Volatile
    private var lastForegroundPackage: String? = null

    private val _lastInterceptedSummary = MutableStateFlow<String?>(null)
    val lastInterceptedSummary: StateFlow<String?> = _lastInterceptedSummary.asStateFlow()

    /**
     * Allocates the ordering sequence for an event. Call it synchronously where the event is
     * received (before dispatching to a concurrent scope) so events handled out of order can
     * be recognized as stale.
     */
    fun nextEventSequence(): Long = eventSequence.incrementAndGet()

    /**
     * Entry point called from [AppLaunchAccessibilityService.onAccessibilityEvent].
     */
    suspend fun handleEvent(
        eventType: Int,
        packageName: String?,
        sequence: Long = nextEventSequence()
    ): InterceptionOutcome {
        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return InterceptionOutcome.Ignored
        }
        return handleWindowStateChanged(packageName, sequence)
    }

    suspend fun handleWindowStateChanged(
        rawPackageName: String?,
        sequence: Long = nextEventSequence()
    ): InterceptionOutcome {
        val packageName = rawPackageName?.trim().orEmpty()
        if (packageName.isEmpty()) return InterceptionOutcome.Ignored

        // Ignore transient system overlays (SystemUI, volume/permission dialogs, keyboards)
        // without cancelling the Home auto-disconnect timer or changing lastForegroundPackage.
        if (packageName in TRANSIENT_OVERLAY_PACKAGES) {
            return InterceptionOutcome.Ignored
        }

        // Drop window events that were overtaken by a newer foreground event, so a stale Home
        // event can't schedule an auto-disconnect while the user is already in an app.
        val isLatest = synchronized(homeTimerLock) {
            if (sequence < latestForegroundSequence) {
                false
            } else {
                latestForegroundSequence = sequence
                true
            }
        }
        if (!isLatest) return InterceptionOutcome.Ignored

        // Handle returning to the Google TV / Android TV Home Launcher.
        if (isHomeLauncher(packageName)) {
            // Suppress scheduling the Home auto-disconnect timer while an automatic interception
            // is actively running (interception itself invokes GLOBAL_ACTION_HOME).
            val suppressed = synchronized(flightLock) {
                val inFlight = inFlightJob?.isActive == true
                if (inFlight) {
                    inFlightHomeSequence = sequence
                    if (inFlightFirstHomeSequence == null) inFlightFirstHomeSequence = sequence
                    inFlightAppSentHome = !inFlightRelaunching
                }
                inFlight
            }
            if (suppressed) {
                cancelHomeAutoDisconnectTimer()
                return InterceptionOutcome.Ignored
            }
            lastForegroundPackage = packageName
            scheduleHomeAutoDisconnectIfEnabled(sequence)
            return InterceptionOutcome.HomeGraceTimerScheduled
        }

        // Exclude Tellyport itself, VPN utilities, Shizuku, and Settings from interception, and
        // cancel any pending auto-disconnect so editing profiles or managing VPNs isn't
        // interrupted.
        if (packageName in NON_INTERCEPTED_FOREGROUND_APPS) {
            cancelHomeAutoDisconnectTimer()
            lastForegroundPackage = packageName
            return InterceptionOutcome.Ignored
        }

        val previousPackage = lastForegroundPackage
        // Until we know whether this app has a profile, a pending auto-disconnect must not fire:
        // it may be the profile's own app coming back. It keeps its deadline if the app has none.
        holdAutoDisconnect(sequence)
        val matchedProfile = try {
            val candidates = ProfileRepository.findProfilesForPackage(profilesProvider(), packageName)
                // Unconfigured profiles cannot be auto-switched; allow normal launch rather than blocking.
                .filter { it.vpnBackend != VpnBackend.UNCONFIGURED }
            candidates.firstOrNull { coordinator.isProfileCurrentlySatisfied(it, allowLocalBypass = true) } ?: candidates.firstOrNull()
        } catch (ex: Throwable) {
            // Cancelled (the service is going away): drop a due auto-disconnect with it. On a
            // failed lookup, keep it, as for an app without a profile.
            releaseAutoDisconnectHold(sequence, keepTimer = ex !is CancellationException)
            throw ex
        }
        if (matchedProfile == null) {
            releaseAutoDisconnectHold(sequence, keepTimer = true)
            leaveInFlightLaunch(sequence)
            lastForegroundPackage = packageName
            // An app no profile switches for: the profile's app was left, if that turns it off.
            scheduleLeftAppAutoDisconnectIfEnabled(sequence)
            return InterceptionOutcome.Ignored
        }

        // The user entered an app that has a profile; cancel any pending auto-disconnect, unless a
        // newer foreground event arrived while the profiles were read and now owns it.
        val stillLatest = synchronized(homeTimerLock) {
            (latestForegroundSequence == sequence).also { latest ->
                if (latest) cancelHomeAutoDisconnectTimer()
            }
        }
        releaseAutoDisconnectHold(sequence, keepTimer = !stillLatest)

        val myJob = currentCoroutineContext()[Job]
        var alreadyInFlight = false
        var reopened = false
        val jobToSupersede: Job? = synchronized(flightLock) {
            val activeJob = inFlightJob?.takeIf { it.isActive }
            if (activeJob != null && inFlightPackage == packageName) {
                alreadyInFlight = true
                val overtaken = inFlightLeftSequence?.let { it > sequence } == true
                // Without a Home event in between, this is only the app's own burst of windows.
                reopened = inFlightAppSentHome && !overtaken
                if (overtaken) {
                    // Another app is in front by now: close this one without sending that one Home.
                    forceStopper.forceStop(packageName)
                }
                if (reopened) {
                    inFlightAppSentHome = false
                    inFlightFirstHomeSequence = null
                    inFlightLeftSequence = null
                    // The user opened the app again before the switch finished: it must not stay
                    // open, or keep state, on the wrong region. Done under the lock, so our own
                    // launch (see onBeforeLaunch below) can only come after it.
                    performGlobalHomeAction()
                    forceStopper.forceStop(packageName)
                }
                null
            } else {
                inFlightPackage = packageName
                inFlightJob = myJob
                inFlightHomeSequence = null
                inFlightAppSentHome = false
                inFlightRelaunching = false
                inFlightFirstHomeSequence = null
                inFlightLeftSequence = null
                activeJob
            }
        }
        if (alreadyInFlight) {
            if (reopened) {
                showBanner("Connecting to ${matchedProfile.displayLabel()}...", false)
            }
            return InterceptionOutcome.Debounced
        }

        // If another mapped app was being intercepted, cancel that stale activation first so it
        // does not relaunch over the user's newer app choice.
        if (jobToSupersede != null) {
            jobToSupersede.cancelAndJoin()
        }

        var homeSequenceAtEnd: Long? = null
        var leftSequenceAtEnd: Long? = null
        var launchLeft = false
        val outcome = try {
            interceptionMutex.withLock {
                // If an even newer distinct app superseded us while we waited, yield cleanly.
                val stillCurrent = synchronized(flightLock) {
                    inFlightJob === myJob && inFlightPackage == packageName
                }
                if (!stillCurrent) {
                    return@withLock InterceptionOutcome.Debounced
                }

                val satisfiedByProfile = coordinator.isProfileCurrentlySatisfied(matchedProfile)
                val satisfiedLocally = !satisfiedByProfile &&
                    coordinator.isProfileCurrentlySatisfied(matchedProfile, allowLocalBypass = true)
                if (satisfiedByProfile || satisfiedLocally) {
                    lastForegroundPackage = packageName
                    coordinator.noteAppOpened(packageName)
                    // Debounce our own immediate relaunch event without showing a toast, but only
                    // while the profile is still satisfied so a dropped VPN or region switch never
                    // lets the app open on the wrong region.
                    if (jobToSupersede == null) {
                        val lockedLastRelaunch = synchronized(recentRelaunchTimestamps) {
                            recentRelaunchTimestamps[packageName]
                        }
                        if (isWithinRelaunchDebounce(lockedLastRelaunch)) {
                            return@withLock InterceptionOutcome.Debounced
                        }
                    }
                    if (previousPackage != packageName) {
                        val banner = if (satisfiedLocally) {
                            "Using local connection for ${matchedProfile.displayLabel()}"
                        } else {
                            "Already connected to ${matchedProfile.displayLabel()}"
                        }
                        showBanner(banner, false)
                    }
                    return@withLock InterceptionOutcome.AlreadySatisfied
                }

                cancelHomeAutoDisconnectTimer()

                // Notify user on screen before returning home & switching regions.
                showBanner("Connecting to ${matchedProfile.displayLabel()}...", false)

                // 1. Return to Home so the app does not render in the wrong region.
                performGlobalHomeAction()

                // 2. Force-stop target app (Shizuku IActivityManager.forceStopPackage -> fallback killBackgroundProcesses).
                forceStopper.forceStop(packageName)

                // 3. Record debounce timestamp BEFORE relaunch so our own relaunch event is ignored,
                //    but invalidate it if this activation is cancelled or never relaunches the app.
                synchronized(recentRelaunchTimestamps) {
                    recentRelaunchTimestamps[packageName] = clockElapsedMs()
                }

                // 4. Reconcile VPN + start/update MockLocationService + cleanly relaunch with CLEAR_TASK.
                val progress = try {
                    coordinator.activate(
                        profile = matchedProfile,
                        targetPackageOverride = packageName,
                        clearTaskOnLaunch = true,
                        allowLocalBypass = true,
                        onBeforeLaunch = {
                            synchronized(flightLock) {
                                if (inFlightJob === myJob) {
                                    launchLeft = inFlightLeftSequence != null
                                    if (!launchLeft) {
                                        // From here the app showing up is our own relaunch.
                                        inFlightAppSentHome = false
                                        inFlightRelaunching = true
                                    }
                                }
                                !launchLeft
                            }
                        }
                    )
                } catch (ce: CancellationException) {
                    synchronized(recentRelaunchTimestamps) {
                        recentRelaunchTimestamps.remove(packageName)
                    }
                    throw ce
                }

                cancelHomeAutoDisconnectTimer()

                if (progress is ActivationProgress.Warning) {
                    synchronized(recentRelaunchTimestamps) {
                        recentRelaunchTimestamps.remove(packageName)
                    }
                    // A banner has no buttons. Not over an app the user has opened meanwhile, though.
                    val left = synchronized(flightLock) { inFlightLeftSequence != null }
                    if (progress.openAnyway == null || left || !showOpenAnyway()) {
                        showBanner(progress.message, true)
                    }
                    lastForegroundPackage = null
                } else if (launchLeft) {
                    // Nothing of ours is coming up, so the next opening is the user's.
                    synchronized(recentRelaunchTimestamps) {
                        recentRelaunchTimestamps.remove(packageName)
                    }
                } else {
                    synchronized(recentRelaunchTimestamps) {
                        recentRelaunchTimestamps[packageName] = clockElapsedMs()
                    }
                    lastForegroundPackage = packageName
                }

                _lastInterceptedSummary.value = "Intercepted $packageName → ${matchedProfile.name}"
                InterceptionOutcome.Intercepted(
                    packageName = packageName,
                    profileId = matchedProfile.id,
                    progress = progress
                )
            }
        } finally {
            synchronized(flightLock) {
                if (inFlightJob === myJob) {
                    homeSequenceAtEnd = inFlightHomeSequence
                    leftSequenceAtEnd = inFlightLeftSequence
                    inFlightJob = null
                    inFlightPackage = null
                    inFlightHomeSequence = null
                    inFlightAppSentHome = false
                    inFlightRelaunching = false
                    inFlightFirstHomeSequence = null
                    inFlightLeftSequence = null
                }
            }
        }

        // A switch that launched nothing leaves the user on Home, or in the app they opened
        // meanwhile, and the event that would have started the auto-disconnect timer was
        // suppressed while it ran. Start it now for the later of the two; the timer checks that
        // that event is still the latest.
        val homeSequence = homeSequenceAtEnd
        val leftSequence = leftSequenceAtEnd
        if (outcome is InterceptionOutcome.Intercepted &&
            (launchLeft || outcome.progress is ActivationProgress.Warning)
        ) {
            if (leftSequence != null && (homeSequence == null || leftSequence > homeSequence)) {
                scheduleLeftAppAutoDisconnectIfEnabled(leftSequence)
            } else if (homeSequence != null) {
                scheduleHomeAutoDisconnectIfEnabled(homeSequence)
            }
        }
        return outcome
    }

    /**
     * Stops the in-flight interception opening its app over the one the user has just opened. The
     * switch itself finishes. Only once Home has shown: until then a window can be the previous
     * app's, on its way out. [sequence] is that opening's; reopening the intercepted app after it
     * wins, even when this is handled later.
     */
    private fun leaveInFlightLaunch(sequence: Long) {
        synchronized(flightLock) {
            val firstHome = inFlightFirstHomeSequence ?: return
            if (inFlightJob?.isActive == true && sequence > firstHome && !inFlightRelaunching) {
                inFlightLeftSequence = maxOf(sequence, inFlightLeftSequence ?: sequence)
            }
        }
    }

    /**
     * Whether our own relaunch at [lastRelaunch] happened within [relaunchDebounceMs]. A clock
     * that reads earlier than [lastRelaunch] is treated as stale rather than as a recent relaunch.
     */
    private fun isWithinRelaunchDebounce(lastRelaunch: Long?): Boolean {
        if (lastRelaunch == null) return false
        val elapsed = clockElapsedMs() - lastRelaunch
        return elapsed in 0 until relaunchDebounceMs
    }

    fun cancelHomeAutoDisconnectTimer() {
        synchronized(homeTimerLock) {
            homeDisconnectJob?.cancel()
            homeDisconnectJob = null
            pendingFireWhileHeld = null
        }
    }

    /** Cancels the pending auto-disconnect, unless a newer foreground event now owns it. */
    private fun cancelAutoDisconnectIfLatest(sequence: Long) {
        synchronized(homeTimerLock) {
            if (latestForegroundSequence != sequence) return
            homeDisconnectJob?.cancel()
            homeDisconnectJob = null
            pendingFireWhileHeld = null
        }
    }

    // The event whose app is being looked up, during which a due auto-disconnect waits, and that
    // auto-disconnect if it fell due meanwhile. Guarded by homeTimerLock.
    private var autoDisconnectHoldSequence: Long? = null
    private var pendingFireWhileHeld: (suspend () -> Unit)? = null

    private fun holdAutoDisconnect(sequence: Long) {
        synchronized(homeTimerLock) { autoDisconnectHoldSequence = sequence }
    }

    /** Ends the hold; with [keepTimer], an auto-disconnect that fell due meanwhile happens now. */
    private fun releaseAutoDisconnectHold(sequence: Long, keepTimer: Boolean) {
        val due = synchronized(homeTimerLock) {
            if (autoDisconnectHoldSequence == sequence) autoDisconnectHoldSequence = null
            if (autoDisconnectHoldSequence != null) return
            pendingFireWhileHeld.also { pendingFireWhileHeld = null }
        }
        if (keepTimer && due != null) {
            synchronized(homeTimerLock) {
                // Never orphan a timer: one replaced here could otherwise still fire later.
                homeDisconnectJob?.cancel()
                homeDisconnectJob = scope.launch { due() }
            }
        }
    }

    private fun isInterceptionInFlight(): Boolean = synchronized(flightLock) {
        inFlightJob?.isActive == true
    }

    private suspend fun scheduleHomeAutoDisconnectIfEnabled(homeSequence: Long) {
        scheduleAutoDisconnect(homeSequence, onHome = true)
    }

    private suspend fun scheduleLeftAppAutoDisconnectIfEnabled(sequence: Long) {
        scheduleAutoDisconnect(sequence, onHome = false)
    }

    /**
     * The profile's app was force stopped. With [AutoDisconnectSettings.whenAppCloses] on, that
     * turns the profile off at once, unless Tellyport stopped it itself to relaunch it.
     */
    suspend fun handlePackageForceStopped(packageName: String): Boolean {
        val sequenceAtClose = synchronized(homeTimerLock) { latestForegroundSequence }
        val profile = appCloseTurnOff.handle(packageName) {
            val ownRelaunch = synchronized(recentRelaunchTimestamps) { recentRelaunchTimestamps[packageName] }
            // The user opened something since, which may be starting another profile.
            val unchanged = synchronized(homeTimerLock) { latestForegroundSequence == sequenceAtClose }
            unchanged && !isInterceptionInFlight() && !isWithinRelaunchDebounce(ownRelaunch)
        } ?: return false
        cancelHomeAutoDisconnectTimer()
        _lastInterceptedSummary.value = "Turned off ${profile.name} when its app closed"
        showBanner("Turned off ${profile.displayLabel()}", false)
        return true
    }

    private suspend fun scheduleAutoDisconnect(sequence: Long, onHome: Boolean) {
        val homeSequence = sequence
        if (isInterceptionInFlight()) {
            cancelAutoDisconnectIfLatest(sequence)
            return
        }
        val settings = autoDisconnectSettingsProvider()
        if (!onHome && !settings.whenAppCloses) {
            // Only the Home setting is on: a wait started on Home carries on in an app without
            // a profile, as it always has.
            return
        }
        if (!settings.whenAppCloses && !settings.enabled) {
            cancelAutoDisconnectIfLatest(sequence)
            return
        }
        if (!hasActiveSessionOrVpn()) {
            cancelAutoDisconnectIfLatest(sequence)
            return
        }
        val delayMs = settings.gracePeriodSeconds.coerceAtLeast(1) * 1_000L
        val fire: suspend () -> Unit = {
            if (!isInterceptionInFlight() && hasActiveSessionOrVpn()) {
                TellyportLog.event(
                    "autoDisconnect: turning off after %d s %s",
                    settings.gracePeriodSeconds,
                    if (onHome) "on Home" else "in another app"
                )
                coordinator.deactivateAll()
                _lastInterceptedSummary.value = if (onHome) {
                    "Auto-disconnected after ${settings.gracePeriodSeconds}s on Home Launcher"
                } else {
                    "Auto-disconnected after ${settings.gracePeriodSeconds}s in another app"
                }
            }
        }
        synchronized(homeTimerLock) {
            // The user left Home (e.g. opened an app) while the settings were being read.
            if (latestForegroundSequence != homeSequence) return
            if (homeDisconnectJob?.isActive == true || pendingFireWhileHeld != null) {
                // Grace timer already running while user remains on the Home Launcher.
                return
            }
            homeDisconnectJob = scope.launch {
                delay(delayMs)
                val held = synchronized(homeTimerLock) {
                    if (autoDisconnectHoldSequence != null) {
                        pendingFireWhileHeld = fire
                        true
                    } else {
                        false
                    }
                }
                if (!held) fire()
            }
        }
    }

    private fun isHomeLauncher(packageName: String): Boolean {
        return packageName in DEFAULT_LAUNCHER_PACKAGES || packageName in additionalLauncherPackages
    }

    companion object {
        const val OWN_PACKAGE = "tv.tellyport"
        const val DEFAULT_RELAUNCH_DEBOUNCE_MS = 4_000L

        val DEFAULT_LAUNCHER_PACKAGES: Set<String> = setOf(
            "com.google.android.apps.tv.launcherx",
            "com.google.android.tvlauncher",
            "com.google.android.apps.nexuslauncher",
            "com.android.launcher3"
        )

        val TRANSIENT_OVERLAY_PACKAGES: Set<String> = setOf(
            "android",
            "com.android.systemui",
            "com.google.android.permissioncontroller",
            "com.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.google.android.inputmethod.latin",
            "com.google.android.inputmethod.leanback",
            "com.android.inputmethod.latin"
        )

        val NON_INTERCEPTED_FOREGROUND_APPS: Set<String> = setOf(
            OWN_PACKAGE,
            "$OWN_PACKAGE.debug",
            "com.android.settings",
            "com.android.tv.settings",
            VpnController.TAILSCALE_PACKAGE,
            VpnController.SOCKS_WRAPPER_PACKAGE,
            VpnController.SHIZUKU_PACKAGE
        )
    }
}
