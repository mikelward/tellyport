package tv.tellyport

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.mikelward.androidlog.DebugLog
import com.mikelward.androidlog.safe
import com.mikelward.androidlog.android.DebugFileSink
import com.mikelward.androidlog.android.LogcatSink
import com.mikelward.androidlog.android.ProcessExits
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import tv.tellyport.data.ProfileRepository
import tv.tellyport.location.MockLocationPermissionChecker
import tv.tellyport.log.TellyportLog
import tv.tellyport.location.MockLocationState
import tv.tellyport.service.MockLocationService
import tv.tellyport.shizuku.ShizukuForceStopper
import tv.tellyport.vpn.ProfileActivationCoordinator
import tv.tellyport.vpn.VpnController
import tv.tellyport.vpn.VpnNetworkMonitor

/**
 * Application-scoped dependency container for Tellyport so both the Compose UI and
 * background components (`AppLaunchAccessibilityService`, `BootRecoveryReceiver`) share
 * a single [ProfileRepository], [VpnNetworkMonitor], and [ProfileActivationCoordinator].
 */
open class TellyportApplication : Application() {

    /** Overridden in tests so background startup work runs on a test dispatcher instead of [Dispatchers.Default]. */
    protected open fun applicationDispatcher(): CoroutineDispatcher = Dispatchers.Default

    val applicationScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + applicationDispatcher())
    }

    lateinit var profileRepository: ProfileRepository
        private set

    /** False until [onCreate] has made [profileRepository]: a provider can be asked before then. */
    val isProfileRepositoryReady: Boolean
        get() = ::profileRepository.isInitialized

    lateinit var vpnController: VpnController
        private set

    lateinit var vpnNetworkMonitor: VpnNetworkMonitor
        private set

    lateinit var permissionChecker: MockLocationPermissionChecker
        private set

    lateinit var shizukuForceStopper: ShizukuForceStopper
        private set

    lateinit var embeddedTailscaleBackend: tv.tellyport.vpn.EmbeddedTailscaleBackend
        private set

    lateinit var wifiSwitcher: tv.tellyport.vpn.WifiSwitcher
        private set

    /** Whether one of Tellyport's screens is showing. */
    @Volatile
    private var isInFront = false

    lateinit var activationCoordinator: ProfileActivationCoordinator
        private set

    /** Tellyport's own WireGuard tunnel, for Mullvad and imported configs. */
    lateinit var builtInWireGuard: tv.tellyport.vpn.BuiltInWireGuard
        private set

    val mullvadApi: tv.tellyport.vpn.MullvadApi by lazy { tv.tellyport.vpn.HttpMullvadApi() }

    val nordVpnApi: tv.tellyport.vpn.NordVpnApi by lazy { tv.tellyport.vpn.HttpNordVpnApi() }

    lateinit var builtInServerChooser: tv.tellyport.vpn.BuiltInServerChooser
        private set

    lateinit var ipReputationLookup: tv.tellyport.vpn.IpReputationLookup
        private set

    /** Auto-switch's handling of a force-stopped app, while auto-switch runs. */
    @Volatile
    var accessibilityAppCloseHandler: (suspend (String) -> Boolean)? = null

    /** Turns the profile off after a while on a launcher's Home, without auto-switch. */
    lateinit var homeWait: tv.tellyport.apps.HomeWait
        private set

    val isHomeWaitReady: Boolean get() = ::homeWait.isInitialized

    /** The persisted debug log, for bug reports; null if it couldn't be set up. */
    var diagnosticSink: DebugFileSink? = null
        private set

    /** Optional Firebase Auth + Firestore settings sync (dormant without google-services.json). */
    lateinit var cloudSync: tv.tellyport.data.CloudSyncClient
        private set

    /** Shared across UI Mullvad sign-in/sign-out and cloud-sync Mullvad auto-registration. */
    val mullvadAccountLock = kotlinx.coroutines.sync.Mutex()

    override fun onCreate() {
        super.onCreate()
        installDiagnosticLog()
        TellyportLog.pinnedEvent("app: started, version %s", safe(BuildConfig.VERSION_NAME))
        logProcessExits()
        profileRepository = ProfileRepository.create(this, applicationScope)
        vpnController = VpnController(this)
        permissionChecker = MockLocationPermissionChecker(this)
        shizukuForceStopper = ShizukuForceStopper(this)
        wifiSwitcher = tv.tellyport.vpn.AndroidWifiSwitcher(this, shizukuForceStopper)
        watchForeground()
        embeddedTailscaleBackend = tv.tellyport.vpn.EmbeddedTailscaleBackendFactory.create(this)
        builtInWireGuard = tv.tellyport.vpn.GoBackendWireGuard(
            this,
            useIpv6 = { profileRepository.getUseIpv6Snapshot() }
        )
        profileRepository.onActiveWireGuardServerRenamed = builtInWireGuard::renameRunningServer
        builtInServerChooser = tv.tellyport.vpn.BuiltInServerChooser(
            mullvadDevice = { profileRepository.getMullvadSnapshot() },
            savedRelays = { profileRepository.getMullvadRelaysSnapshot() },
            saveRelays = { profileRepository.setMullvadRelays(it) },
            lastServer = { profileRepository.getLastServerSnapshot(it) },
            api = mullvadApi,
            nordVpnAccount = { profileRepository.getNordVpnSnapshot() },
            savedNordVpnRelays = { profileRepository.getNordVpnRelaysSnapshot() },
            saveNordVpnRelays = { profileRepository.setNordVpnRelays(it) },
            nordVpnApi = nordVpnApi,
            allLastServers = { profileRepository.getAllLastServersSnapshot() },
            serverRatings = { profileRepository.getServerRatingsSnapshot() }
        )

        vpnNetworkMonitor = VpnNetworkMonitor(
            context = this,
            onVpnLostCallback = { lostNetworkHandle ->
                applicationScope.launch {
                    profileRepository.clearActiveSessionIfHandleMatches(lostNetworkHandle)
                    if (::activationCoordinator.isInitialized) {
                        activationCoordinator.reconcileSwitchedTimeZoneIfIdle()
                    }
                }
            }
        )
        vpnNetworkMonitor.start()

        val localReputationLookup = tv.tellyport.vpn.CachedIpReputationLookup(
            cacheDir = java.io.File(cacheDir, "ip-reputation"),
            backgroundScope = applicationScope
        )
        ipReputationLookup = tv.tellyport.vpn.IpApiIsReputationLookup(
            fallback = localReputationLookup,
            apiKeyProvider = { profileRepository.getIpApiIsKeySnapshot() }
        )
        val egressCountryVerifier = tv.tellyport.vpn.EgressCountryVerifier(
            lookup = tv.tellyport.vpn.HttpEgressCountryLookup(
                reputationLookup = ipReputationLookup,
                hasIpv6 = { tv.tellyport.vpn.activeNetworkHasIpv6(this) }
            )
        )

        activationCoordinator = ProfileActivationCoordinator(
            vpnController = vpnController,
            vpnStateFlow = vpnNetworkMonitor.state,
            refreshLiveVpnState = vpnNetworkMonitor::refreshState,
            mockLocationStatusFlow = MockLocationState.status,
            startMockLocation = { profile, sessionId ->
                MockLocationService.start(applicationContext, profile, sessionId)
            },
            stopMockLocation = {
                MockLocationService.stop(applicationContext)
            },
            stopMockLocationConfirmed = { stopRequestId ->
                MockLocationService.stop(applicationContext, stopRequestId)
            },
            isStopConfirmed = { status, stopRequestId -> !status.isActive && status.stoppedRequestId == stopRequestId },
            persistedSessionProvider = { profileRepository.getActiveSessionSnapshot() },
            persistActiveSession = { session -> profileRepository.setActiveSession(session) },
            verifyEgressCountryProvider = { profileRepository.getVerifyEgressCountrySnapshot() },
            blockOnFailedCountryCheckProvider = { profileRepository.getBlockOnFailedCountryCheckSnapshot() },
            skipReputationPolicyProvider = { profileRepository.getSkipReputationPolicySnapshot() },
            skipStreamingPolicyProvider = { profileRepository.getSkipStreamingPolicySnapshot() },
            useLocalConnectionInRightCountryProvider = { profileRepository.getUseLocalConnectionInRightCountrySnapshot() },
            currentDirectNetworkHandle = { tv.tellyport.vpn.currentDirectNetworkHandle(this) },
            closeIncompatibleAppsOnSwitchProvider = { profileRepository.getCloseIncompatibleAppsOnSwitchSnapshot() },
            requestLocationAfterConnectProvider = { profileRepository.getRequestLocationAfterConnectSnapshot() },
            requestSystemLocation = {
                tv.tellyport.location.SystemLocationRefresher(applicationContext).refresh()
            },
            setTimeZoneWithShizukuProvider = { profileRepository.getSetTimeZoneWithShizukuSnapshot() },
            timeZoneSwitcher = tv.tellyport.shizuku.ShizukuTimeZoneSwitcher(shizukuForceStopper),
            switchedTimeZoneProvider = { profileRepository.getSwitchedTimeZoneSnapshot() },
            persistSwitchedTimeZone = { profileRepository.setSwitchedTimeZone(it) },
            profilesProvider = { profileRepository.getProfilesSnapshot() },
            forceStopApp = { pkg ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    shizukuForceStopper.forceStop(pkg)
                }
            },
            egressCountryVerifier = egressCountryVerifier,
            embeddedTailscaleBackend = embeddedTailscaleBackend,
            builtInWireGuard = builtInWireGuard,
            builtInServers = builtInServerChooser::serversFor,
            rememberServer = profileRepository::rememberServer,
            recordConnection = { result ->
                profileRepository.recordConnectionResult(
                    connection = tv.tellyport.data.FriendConnection(result.profileId, result.name),
                    worked = result.worked,
                    city = result.city,
                    countryCode = result.countryCode
                )
                if (result.worked && !result.configKey.isNullOrBlank() && !result.provider.isNullOrBlank()) {
                    profileRepository.rememberServerProvider(result.configKey, result.provider)
                }
            },
            hasDirectInternet = { tv.tellyport.vpn.hasDirectInternet(this) },
            elapsedSinceBootMs = SystemClock::elapsedRealtime,
            wifiSwitcher = wifiSwitcher,
            switchedWifiProvider = { profileRepository.getSwitchedWifiSnapshot() },
            persistSwitchedWifi = { profileRepository.setSwitchedWifi(it) },
            // Android lets an accessibility service open apps from the background.
            canOpenApps = { isInFront || tv.tellyport.accessibility.AccessibilityServiceState.isConnected.value },
            notifyUser = ::showToast
        )

        val firebaseSync = tv.tellyport.data.FirebaseTellyportSync(
            context = this,
            repository = profileRepository,
            scope = applicationScope,
            onBeforeRemovingProfiles = { removedIds ->
                val activeOrPendingIds = setOfNotNull(
                    profileRepository.getActiveSessionSnapshot()?.profileId,
                    MockLocationState.status.value.activeProfileId,
                    (activationCoordinator.progress.value as? tv.tellyport.vpn.ActivationProgress.InProgress)?.profileId
                )
                val removingActive = activeOrPendingIds.any { it in removedIds } ||
                    removedIds.any { activationCoordinator.isActivatingProfile(it) }
                if (removingActive) {
                    TellyportLog.event("sync: deactivating active profile removed remotely")
                    activationCoordinator.deactivateAll()
                }
            },
            onSyncedMullvadAccount = { account ->
                val normalizedRequested = tv.tellyport.vpn.normalizeMullvadAccount(account)
                    ?: return@FirebaseTellyportSync null
                mullvadAccountLock.withLock {
                    val before = profileRepository.getStoreSnapshot()
                    val beforeLocal = before.mullvad?.accountNumber?.let { tv.tellyport.vpn.normalizeMullvadAccount(it) }
                    if (!before.syncVpnSecrets ||
                        before.syncedMullvadAccountNumber != normalizedRequested ||
                        beforeLocal == normalizedRequested
                    ) {
                        return@withLock null
                    }
                    suspend fun removeDeviceBestEffort(device: tv.tellyport.data.MullvadDevice, contextMsg: String) {
                        try {
                            if (!mullvadApi.removeDevice(device)) {
                                TellyportLog.warning("sync: %s (API returned false)", safe(contextMsg))
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            TellyportLog.failure(e, "sync: %s", safe(contextMsg))
                        }
                    }
                    val pair = com.wireguard.crypto.KeyPair()
                    when (val res = mullvadApi.addDevice(normalizedRequested, pair.publicKey.toBase64(), pair.privateKey.toBase64())) {
                        is tv.tellyport.vpn.MullvadSignIn.Done -> {
                            val latest = profileRepository.getStoreSnapshot()
                            if (!latest.syncVpnSecrets || latest.syncedMullvadAccountNumber != normalizedRequested) {
                                removeDeviceBestEffort(res.device, "couldn't remove superseded Mullvad device")
                                return@withLock null
                            }
                            val previous = latest.mullvad?.takeIf { it.deviceId != res.device.deviceId }
                            if (previous != null) {
                                val session = profileRepository.getActiveSessionSnapshot()
                                val profiles = profileRepository.getProfilesSnapshot()
                                val connectingId =
                                    (activationCoordinator.progress.value as? tv.tellyport.vpn.ActivationProgress.InProgress)?.profileId
                                val connectingMullvad = profiles.any { profile ->
                                    profile.vpnBackend == tv.tellyport.data.VpnBackend.MULLVAD &&
                                        (profile.id == connectingId || activationCoordinator.isActivatingProfile(profile.id))
                                }
                                val mullvadTunnelUp =
                                    activationCoordinator.builtInRunningConfig?.contains(previous.privateKey) == true
                                if (session?.vpnBackend == tv.tellyport.data.VpnBackend.MULLVAD ||
                                    connectingMullvad ||
                                    mullvadTunnelUp
                                ) {
                                    TellyportLog.event("sync: turning off Mullvad before replacing its device")
                                    activationCoordinator.deactivateAll()
                                }
                            }
                            val saved = profileRepository.setMullvadFromSyncIfMatching(
                                device = res.device,
                                expectedAccount = normalizedRequested
                            )
                            if (!saved) {
                                removeDeviceBestEffort(res.device, "couldn't remove superseded Mullvad device")
                                return@withLock null
                            }
                            if (previous != null) {
                                removeDeviceBestEffort(previous, "couldn't remove previous Mullvad device after account switch")
                            }
                            builtInServerChooser.relays(false)
                            TellyportLog.event("sync: registered Mullvad device for synced account")
                            null
                        }
                        is tv.tellyport.vpn.MullvadSignIn.Failed -> {
                            TellyportLog.warning("sync: Mullvad auto-registration failed: %s", safe(res.error.name))
                            val msgRes = when (res.error) {
                                tv.tellyport.vpn.MullvadSignInError.INVALID_ACCOUNT -> R.string.msg_mullvad_no_account
                                tv.tellyport.vpn.MullvadSignInError.TOO_MANY_DEVICES -> R.string.msg_mullvad_too_many_devices
                                tv.tellyport.vpn.MullvadSignInError.UNAVAILABLE -> R.string.msg_mullvad_unavailable
                            }
                            showToast(getString(msgRes))
                            res.error
                        }
                    }
                }
            }
        )
        cloudSync = firebaseSync

        homeWait = tv.tellyport.apps.HomeWait(
            scope = applicationScope,
            settings = { profileRepository.getAutoDisconnectSettingsSnapshot() },
            hasActiveSessionOrVpn = ::hasActiveSessionOrVpn,
            profiles = { profileRepository.getProfilesSnapshot() },
            coordinator = activationCoordinator,
            autoSwitchRuns = { accessibilityAppCloseHandler != null },
            turnOff = ::turnOffAfterHome
        )
        watchForAppsBeingClosed()
        watchForWifiProfileEnding()
        applicationScope.launch {
            tv.tellyport.apps.AppShortcuts.keepPublished(this@TellyportApplication, profileRepository)
        }
        applicationScope.launch {
            val activeProfileId = kotlinx.coroutines.flow.combine(
                profileRepository.activeSession.map { it?.profileId },
                MockLocationState.status.map { it.takeIf { s -> s.isActive }?.activeProfileId },
            ) { sessionId, mockId -> sessionId ?: mockId }
            tv.tellyport.apps.MappedAppsProvider.keepLaunchersUpdated(
                this@TellyportApplication,
                profileRepository.profiles,
                activeProfileId,
            )
        }

        applicationScope.launch {
            // The kind of step only: a step's message names the profile and its region.
            activationCoordinator.progress
                .map { it.javaClass.simpleName }
                .distinctUntilChanged()
                .collect { TellyportLog.event("activation: %s", safe(it)) }
        }

        applicationScope.launch {
            profileRepository.ensureSeeded()
            firebaseSync.start()
            reconcileSavedSession()
            observeAppCloseWatcher()
        }
    }

    private suspend fun hasActiveSessionOrVpn(): Boolean =
        vpnNetworkMonitor.refreshState().isConnected ||
            profileRepository.getActiveSessionSnapshot() != null ||
            MockLocationState.status.value.isActive

    private suspend fun turnOffAfterHome() {
        try {
            val activeId = currentActiveProfileId()
            val profile = profileRepository.getProfilesSnapshot().firstOrNull { it.id == activeId }
            activationCoordinator.deactivateAll()
            if (profile != null) showToast(getString(R.string.turned_off_profile, profile.displayLabel()))
        } catch (ex: Exception) {
            if (ex is kotlinx.coroutines.CancellationException) throw ex
            TellyportLog.failure(ex, "app: Failed to turn off after a while on Home")
            showToast(getString(R.string.turn_off_failed))
        }
    }

    /** Stops the VPN and the set location, whatever screen is open. If that throws, says so and runs [onFailure]. */
    fun turnOff(
        onFailure: () -> Unit,
        deactivate: suspend () -> Unit = { activationCoordinator.deactivateAll() }
    ) {
        applicationScope.launch {
            try {
                deactivate()
            } catch (ex: Exception) {
                if (ex is kotlinx.coroutines.CancellationException) throw ex
                TellyportLog.failure(ex, "app: Failed to turn off")
                onFailure()
                showToast(getString(R.string.turn_off_failed))
            }
        }
    }

    /** On a cold start, forgets a saved session whose VPN is no longer the live one. */
    protected open suspend fun reconcileSavedSession() {
        val persisted = profileRepository.getActiveSessionSnapshot()
        if (activationCoordinator.isSessionOver(persisted)) {
            profileRepository.clearActiveSessionIfHandleMatches(persisted?.networkHandle)
        }
        activationCoordinator.reconcileSwitchedTimeZoneIfIdle()
    }

    private fun showToast(message: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** A Wi-Fi profile is over once the device leaves its network, as a VPN's is when the VPN drops. */
    protected open fun watchForWifiProfileEnding() {
        applicationScope.launch {
            tv.tellyport.vpn.defaultNetworkHandles(this@TellyportApplication).collect {
                val session = profileRepository.getActiveSessionSnapshot()
                // A VPN's end is the VPN monitor's to notice.
                val ofWifi = session?.takeIf { it.vpnBackend == tv.tellyport.data.VpnBackend.WIFI }
                if (activationCoordinator.isSessionOver(ofWifi)) {
                    TellyportLog.event("app: The Wi-Fi profile's network is gone")
                    profileRepository.clearActiveSessionIfHandleMatches(ofWifi?.networkHandle)
                    activationCoordinator.reconcileSwitchedTimeZoneIfIdle()
                }
            }
        }
    }

    private fun watchForeground() {
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: android.app.Activity) {
                isInFront = true
                if (isHomeWaitReady) homeWait.cancel()
            }

            override fun onActivityPaused(activity: android.app.Activity) {
                isInFront = false
            }

            override fun onActivityCreated(activity: android.app.Activity, state: android.os.Bundle?) = Unit
            override fun onActivityStarted(activity: android.app.Activity) = Unit
            override fun onActivityStopped(activity: android.app.Activity) = Unit
            override fun onActivitySaveInstanceState(activity: android.app.Activity, state: android.os.Bundle) = Unit
            override fun onActivityDestroyed(activity: android.app.Activity) = Unit
        })
    }

    /**
     * The system says so when an app is force stopped (not when it merely goes to the
     * background), which can turn its profile off. Only the system sends this broadcast, and it
     * reaches Tellyport while its process runs, which a switch keeps it doing.
     */
    suspend fun currentActiveProfileId(): String? =
        profileRepository.getActiveSessionSnapshot()?.profileId
            ?: MockLocationState.status.value.takeIf { it.isActive }?.activeProfileId

    private fun watchForAppsBeingClosed() {
        val withoutAutoSwitch = tv.tellyport.apps.AppCloseTurnOff(
            autoDisconnectSettingsProvider = { profileRepository.getAutoDisconnectSettingsSnapshot() },
            hasActiveSessionOrVpn = ::hasActiveSessionOrVpn,
            profilesProvider = { profileRepository.getProfilesSnapshot() },
            activeProfileIdProvider = ::currentActiveProfileId,
            coordinator = activationCoordinator,
            isOwnForceStop = { tv.tellyport.shizuku.OwnForceStops.isRecent(it) }
        )
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context, intent: android.content.Intent) {
                if (intent.action != android.content.Intent.ACTION_PACKAGE_RESTARTED) return
                val pkg = intent.data?.schemeSpecificPart ?: return
                applicationScope.launch {
                    try {
                        val autoSwitch = accessibilityAppCloseHandler
                        if (autoSwitch != null) {
                            autoSwitch(pkg)
                        } else {
                            withoutAutoSwitch.handle(pkg)?.let { profile ->
                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                    android.widget.Toast.makeText(
                                        this@TellyportApplication,
                                        getString(R.string.turned_off_profile, profile.displayLabel()),
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    } catch (ex: Exception) {
                        if (ex is kotlinx.coroutines.CancellationException) throw ex
                        TellyportLog.failure(ex, "app: Failed to handle a force-stopped app")
                    }
                }
            }
        }
        val filter = android.content.IntentFilter(android.content.Intent.ACTION_PACKAGE_RESTARTED).apply {
            addDataScheme("package")
        }
        try {
            androidx.core.content.ContextCompat.registerReceiver(
                this, receiver, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
            TellyportLog.event("app: Watching for apps being force stopped")
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "app: Couldn't watch for apps being force stopped")
        }
    }

    private suspend fun observeAppCloseWatcher() {
        val watcher = tv.tellyport.apps.AppCloseWatcher(
            scope = applicationScope,
            settingsProvider = { profileRepository.getAutoDisconnectSettingsSnapshot() },
            activeProfileProvider = {
                val id = currentActiveProfileId() ?: return@AppCloseWatcher null
                profileRepository.getProfilesSnapshot().firstOrNull { it.id == id }
            },
            isPackageRunning = { pkg ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    shizukuForceStopper.isPackageRunning(pkg)
                }
            },
            isActivating = { activationCoordinator.isActivating() },
            isOwnForceStop = { tv.tellyport.shizuku.OwnForceStops.isRecent(it) },
            extraPackagesProvider = { activationCoordinator.appsOnCurrentConnection },
            stateTokenProvider = { activationCoordinator.currentRequestToken() },
            onClosed = { profile, tokenBeforePoll ->
                val expectedToken = tokenBeforePoll ?: activationCoordinator.currentRequestToken()
                applicationScope.launch {
                    val toastText = try {
                        if (activationCoordinator.deactivateIfUnchanged(expectedToken, profile.id)) {
                            getString(R.string.turned_off_profile, profile.displayLabel())
                        } else {
                            null
                        }
                    } catch (ex: kotlinx.coroutines.CancellationException) {
                        throw ex
                    } catch (ex: Exception) {
                        TellyportLog.failure(ex, "autoDisconnect: Failed to turn off after app closed")
                        getString(R.string.turn_off_failed)
                    }
                    if (toastText != null) {
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            android.widget.Toast.makeText(
                                this@TellyportApplication,
                                toastText,
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }
        )
        kotlinx.coroutines.flow.combine(
            profileRepository.autoDisconnectSettings,
            profileRepository.activeSession,
            MockLocationState.status
        ) { settings, session, mockStatus ->
            settings.whenAppCloses && (session != null || mockStatus.isActive)
        }.distinctUntilChanged().collect { shouldWatch ->
            if (shouldWatch) watcher.start() else watcher.stop()
        }
    }

    /**
     * Logcat plus the persisted file, before anything else runs, so a crash anywhere after
     * onCreate is captured. A failure here is logged to logcat and otherwise ignored: the log
     * exists to diagnose the app, not to take it down.
     */
    protected open fun installDiagnosticLog() {
        try {
            diagnosticSink = installDiagnosticSinks(TellyportLog.log, this)
        } catch (e: Exception) {
            // The debug log is what failed, so logcat is the only place left to say so.
            Log.w(TAG, "diagnostic log setup failed", e)
        }
    }

    /** Why the previous processes ended (ANR, crash, update), off the main thread. */
    protected open fun logProcessExits() {
        Thread {
            try {
                ProcessExits.logRecent(this, TellyportLog.log)
            } catch (e: Exception) {
                TellyportLog.failure(e, "app: process exit collection failed")
            }
        }.start()
    }

    override fun onTerminate() {
        applicationScope.cancel()
        super.onTerminate()
    }

    companion object {
        const val TAG = "Tellyport"
    }
}

/** Registers logcat and the persisted file on [log]; the file's rotation runs before this run's writes. */
internal fun installDiagnosticSinks(log: DebugLog, context: Context, installCrashHandler: Boolean = true): DebugFileSink {
    log.addSink(LogcatSink(TellyportApplication.TAG), DebugLog.Destination.DEVICE)
    val fileSink = DebugFileSink(log, context)
    // Tellyport's own crash handler rather than the library's, which would record the crash
    // with its message (see TellyportLog).
    fileSink.start(installCrashHandler = false)
    log.addSink(fileSink, DebugLog.Destination.DEVICE)
    if (installCrashHandler) installCrashHandler(fileSink)
    return fileSink
}

/** Records an uncaught exception without its messages, saves the log, then lets the crash proceed. */
private fun installCrashHandler(fileSink: DebugFileSink) {
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
        try {
            TellyportLog.failure(throwable, "app: Uncaught exception in thread %s", thread.name)
            fileSink.flushForCrash()
        } catch (e: Throwable) {
            // The process is already dying; the platform's own handler below still reports the crash.
            Log.w(TellyportApplication.TAG, "Couldn't save the log for a crash: ${e.javaClass.simpleName}")
        }
        previous?.uncaughtException(thread, throwable)
    }
}
