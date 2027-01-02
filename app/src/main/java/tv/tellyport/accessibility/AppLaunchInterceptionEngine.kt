package tv.tellyport.accessibility

import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
    data class DisconnectedForUnmappedApp(val packageName: String) : InterceptionOutcome()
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
    private val showProgressBanner: ((message: String) -> Unit)? = null,
    private val dismissProgressBanner: () -> Unit = {},
    private val formatSecondsLeft: (message: String, seconds: Int) -> String = { msg, seconds -> "$msg $seconds s left" },
    // Shows why the app wasn't opened with a way to open it anyway; false if it couldn't.
    private val showOpenAnyway: () -> Boolean = { false },
    // Monotonic: a wall-clock jump (e.g. NTP sync after boot) must not suppress interception.
    private val clockElapsedMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val relaunchDebounceMs: Long = DEFAULT_RELAUNCH_DEBOUNCE_MS,
    private val additionalLauncherPackages: Set<String> = emptySet(),
    private val transientOverlayPackagesProvider: () -> Set<String> = { emptySet() },
    private val browserPackagesProvider: () -> Set<String> = { emptySet() },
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
    private var inFlightLeftPackage: String? = null
    private var pendingUnmappedSequence: Long? = null
    private var pendingUnmappedPackage: String? = null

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

        // Ignore transient system overlays (SystemUI, volume/permission dialogs, keyboards, screensavers)
        // without cancelling the Home auto-disconnect timer or changing lastForegroundPackage.
        if (packageName in TRANSIENT_OVERLAY_PACKAGES || packageName in transientOverlayPackagesProvider()) {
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
        val profiles: List<RegionalProfile>
        val matchedProfile = try {
            profiles = profilesProvider()
            val candidates = ProfileRepository.findProfilesForPackage(profiles, packageName)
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
            if (packageName in coordinator.appsOnCurrentConnection) {
                // No profile has it, but the user picked this region for it in a launcher.
                synchronized(homeTimerLock) {
                    if (latestForegroundSequence == sequence) cancelHomeAutoDisconnectTimer()
                }
                releaseAutoDisconnectHold(sequence, keepTimer = false)
                lastForegroundPackage = packageName
                return InterceptionOutcome.Ignored
            }
            if (isSignInOrStoreHelper(packageName) && isFromActiveProfileApp(previousPackage, profiles)) {
                // Not turned off right away, but staying here still counts as leaving the app.
                releaseAutoDisconnectHold(sequence, keepTimer = true)
                scheduleLeftAppAutoDisconnectIfEnabled(sequence)
                return InterceptionOutcome.Ignored
            }
            val deferredToInFlight = synchronized(flightLock) {
                val active = inFlightJob?.isActive == true
                if (active && !inFlightRelaunching) {
                    if (pendingUnmappedSequence == null || sequence >= pendingUnmappedSequence!!) {
                        pendingUnmappedSequence = sequence
                        pendingUnmappedPackage = packageName
                    }
                    val firstHome = inFlightFirstHomeSequence
                    if (firstHome != null && sequence > firstHome) {
                        if (inFlightLeftSequence == null || sequence >= inFlightLeftSequence!!) {
                            inFlightLeftSequence = sequence
                            inFlightLeftPackage = packageName
                        }
                    }
                }
                active
            }
            lastForegroundPackage = packageName
            if (!deferredToInFlight && autoDisconnectSettingsProvider().whenUnmappedAppOpens) {
                if (disconnectForUnmappedApp(packageName, sequence, profiles)) {
                    return InterceptionOutcome.DisconnectedForUnmappedApp(packageName)
                }
            }
            releaseAutoDisconnectHold(sequence, keepTimer = true)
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
                    inFlightLeftPackage = null
                    pendingUnmappedSequence = null
                    pendingUnmappedPackage = null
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
                inFlightLeftPackage = null
                pendingUnmappedSequence = null
                pendingUnmappedPackage = null
                activeJob
            }
        }
        if (alreadyInFlight) {
            if (reopened) {
                val currentStep = (coordinator.progress.value as? ActivationProgress.InProgress)
                    ?.takeIf { it.profileId == matchedProfile.id }
                    ?.let(::formatProgress)
                emitProgressBanner(currentStep ?: "Connecting to ${matchedProfile.displayLabel()}...")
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
        var leftPackageAtEnd: String? = null
        var pendingUnmappedSeqAtEnd: Long? = null
        var pendingUnmappedPkgAtEnd: String? = null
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

                var bannerReplacedByFinalOutcome = false
                var progressJob: Job? = null
                try {
                    // Notify user on screen before returning home & switching regions.
                    emitProgressBanner("Connecting to ${matchedProfile.displayLabel()}...")

                    // 1. Return to Home so the app does not render in the wrong region.
                    performGlobalHomeAction()

                    // 2. Force-stop target app (Shizuku IActivityManager.forceStopPackage -> fallback killBackgroundProcesses).
                    forceStopper.forceStop(packageName)

                    // 3. Record debounce timestamp BEFORE relaunch so our own relaunch event is ignored,
                    //    but invalidate it if this activation is cancelled or never relaunches the app.
                    synchronized(recentRelaunchTimestamps) {
                        recentRelaunchTimestamps[packageName] = clockElapsedMs()
                    }

                    // 4. Mirror live activation steps to the overlay banner while reconciling VPN,
                    //    mock location, country check, and relaunching with CLEAR_TASK.
                    progressJob = showProgressBanner?.let { updateProgress ->
                        scope.launch {
                            coordinator.progress.collect { state ->
                                if (state is ActivationProgress.InProgress && state.profileId == matchedProfile.id) {
                                    updateProgress(formatProgress(state))
                                }
                            }
                        }
                    }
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
                                            pendingUnmappedSequence = null
                                            pendingUnmappedPackage = null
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
                    } finally {
                        withContext(NonCancellable) {
                            progressJob?.cancelAndJoin()
                        }
                        progressJob = null
                    }

                    cancelHomeAutoDisconnectTimer()

                    if (progress is ActivationProgress.Warning) {
                        synchronized(recentRelaunchTimestamps) {
                            recentRelaunchTimestamps.remove(packageName)
                        }
                        // A banner has no buttons. Not over an app the user has opened meanwhile, though.
                        val left = synchronized(flightLock) { inFlightLeftSequence != null }
                        if (progress.openAnyway == null || left || !showOpenAnyway()) {
                            bannerReplacedByFinalOutcome = true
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
                } finally {
                    withContext(NonCancellable) {
                        progressJob?.cancelAndJoin()
                    }
                    if (!bannerReplacedByFinalOutcome) {
                        dismissProgressBanner()
                    }
                }
            }
        } finally {
            synchronized(flightLock) {
                if (inFlightJob === myJob) {
                    homeSequenceAtEnd = inFlightHomeSequence
                    leftSequenceAtEnd = inFlightLeftSequence
                    leftPackageAtEnd = inFlightLeftPackage
                    pendingUnmappedSeqAtEnd = pendingUnmappedSequence
                    pendingUnmappedPkgAtEnd = pendingUnmappedPackage
                    inFlightJob = null
                    inFlightPackage = null
                    inFlightHomeSequence = null
                    inFlightAppSentHome = false
                    inFlightRelaunching = false
                    inFlightFirstHomeSequence = null
                    inFlightLeftSequence = null
                    inFlightLeftPackage = null
                    pendingUnmappedSequence = null
                    pendingUnmappedPackage = null
                }
            }
        }

        // If an unmapped app came to the foreground while we held flightLock (including during an
        // AlreadySatisfied or Debounced check, or when a switch did not launch its app), handle its
        // immediate disconnect now that our handler has finished. Never tear down a switch that
        // committed to relaunching the mapped app.
        val appWasNotLaunched = outcome !is InterceptionOutcome.Intercepted ||
            launchLeft ||
            outcome.progress is ActivationProgress.Warning
        val pendingUnmappedSeq = pendingUnmappedSeqAtEnd
        val pendingUnmappedPkg = pendingUnmappedPkgAtEnd
        val disconnectedPendingUnmapped = if (
            appWasNotLaunched &&
            pendingUnmappedSeq != null &&
            pendingUnmappedPkg != null &&
            synchronized(homeTimerLock) { latestForegroundSequence == pendingUnmappedSeq } &&
            autoDisconnectSettingsProvider().whenUnmappedAppOpens
        ) {
            disconnectForUnmappedApp(pendingUnmappedPkg, pendingUnmappedSeq, profilesProvider())
        } else {
            false
        }

        // A switch that launched nothing leaves the user on Home, or in the app they opened
        // meanwhile, and the event that would have started the auto-disconnect timer was
        // suppressed while it ran. Start it now for the later of the two; the timer checks that
        // that event is still the latest.
        val homeSequence = homeSequenceAtEnd
        val leftSequence = leftSequenceAtEnd
        if (!disconnectedPendingUnmapped &&
            outcome is InterceptionOutcome.Intercepted &&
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

    private suspend fun disconnectForUnmappedApp(
        packageName: String,
        sequence: Long,
        profiles: List<RegionalProfile>
    ): Boolean = interceptionMutex.withLock {
        if (synchronized(homeTimerLock) { latestForegroundSequence != sequence } || isInterceptionInFlight()) {
            return@withLock false
        }
        if (!autoDisconnectSettingsProvider().whenUnmappedAppOpens) return@withLock false
        if (!hasActiveSessionOrVpn()) return@withLock false
        // Only turn off what a Tellyport profile turned on; leave standalone VPNs (e.g. Tailscale
        // kept on for home access, or another VPN app Tellyport can't stop) untouched.
        val activeProfileId = activeProfileIdProvider() ?: return@withLock false
        val activeLabel = profiles.firstOrNull { it.id == activeProfileId }?.displayLabel()
            ?: return@withLock false
        // Revalidate after suspending reads so an overtaken unmapped event cannot tear down a newer foreground app.
        if (synchronized(homeTimerLock) { latestForegroundSequence != sequence } || isInterceptionInFlight()) {
            return@withLock false
        }
        cancelHomeAutoDisconnectTimer()
        releaseAutoDisconnectHold(sequence, keepTimer = false)
        TellyportLog.event("autoDisconnect: turning off for unmapped app")
        coordinator.deactivateAll()
        val bannerText = "Turned off $activeLabel"
        _lastInterceptedSummary.value = "$bannerText (opened $packageName)"
        showBanner(bannerText, false)
        true
    }

    private fun isSignInOrStoreHelper(packageName: String): Boolean =
        packageName in SIGN_IN_OR_STORE_PACKAGES || packageName in browserPackagesProvider()

    private suspend fun isFromActiveProfileApp(
        previousPackage: String?,
        profiles: List<RegionalProfile>
    ): Boolean {
        if (previousPackage.isNullOrBlank()) return false
        val activeProfileId = activeProfileIdProvider() ?: return false
        val activeProfile = profiles.firstOrNull { it.id == activeProfileId } ?: return false
        return previousPackage in activeProfile.mappedPackages || previousPackage in coordinator.appsOnCurrentConnection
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
        if (!onHome) {
            // A wait started on Home carries on in an app without a profile, as it always has.
            return
        }
        if (!settings.enabled) {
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
                TellyportLog.event("autoDisconnect: turning off after %d s on Home", settings.gracePeriodSeconds)
                coordinator.deactivateAll()
                _lastInterceptedSummary.value =
                    "Auto-disconnected after ${settings.gracePeriodSeconds}s on Home Launcher"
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

    private fun emitProgressBanner(message: String) {
        if (showProgressBanner != null) {
            showProgressBanner.invoke(message)
        } else {
            showBanner(message, false)
        }
    }

    private fun formatProgress(state: ActivationProgress.InProgress): String =
        state.secondsLeft?.let { formatSecondsLeft(state.message, it) } ?: state.message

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
            "com.android.launcher3",
            "tv.tellypad",
            "tv.tellypad.debug"
        )

        val TRANSIENT_OVERLAY_PACKAGES: Set<String> = setOf(
            "android",
            "com.android.systemui",
            "com.android.vpndialogs",
            "com.google.android.permissioncontroller",
            "com.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.google.android.inputmethod.latin",
            "com.google.android.inputmethod.leanback",
            "com.android.inputmethod.latin",
            "com.google.android.katniss",
            "com.google.android.backdrop",
            "com.android.dreams.basic",
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.google.android.tv.remote.service"
        )

        val NON_INTERCEPTED_FOREGROUND_APPS: Set<String> = setOf(
            OWN_PACKAGE,
            "$OWN_PACKAGE.debug",
            "com.android.settings",
            "com.android.tv.settings",
            "com.google.android.tv.settings",
            "com.samsung.android.tv.settings",
            "com.sony.dtv.osat.setting",
            "com.android.documentsui",
            "com.google.android.documentsui",
            "com.android.captiveportallogin",
            "com.google.android.captiveportallogin",
            VpnController.TAILSCALE_PACKAGE,
            VpnController.SOCKS_WRAPPER_PACKAGE,
            VpnController.SHIZUKU_PACKAGE,
            "com.wireguard.android",
            "com.zaneschepke.wireguardautotunnel",
            "net.mullvad.mullvadvpn",
            "com.nordvpn.android"
        )

        val SIGN_IN_OR_STORE_PACKAGES: Set<String> = setOf(
            "com.android.vending",
            "com.android.chrome",
            "com.chrome.beta",
            "com.chrome.dev",
            "org.mozilla.firefox",
            "org.mozilla.tv.firefox",
            "com.phlox.tvwebbrowser",
            "com.opera.browser",
            "com.brave.browser",
            "com.microsoft.emmx",
            "com.sec.android.app.sbrowser",
            "com.amazon.cloud9"
        )
    }
}
