package tv.tellyport.ui

import tv.tellyport.log.TellyportLog
import com.mikelward.androidlog.safe
import tv.tellyport.data.ProfilePresets
import tv.tellyport.apps.OpenAppRequests
import tv.tellyport.apps.OpenAppRequest
import tv.tellyport.log.BugReport
import tv.tellyport.BuildConfig
import tv.tellyport.R
import android.os.Build
import com.mikelward.androidlog.android.CollectedReport
import com.mikelward.androidlog.android.DebugFileSink
import com.mikelward.androidlog.android.DebugReport
import com.mikelward.androidlog.android.ShareOutcome
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.tellyport.TellyportApplication
import tv.tellyport.accessibility.AccessibilityServiceState
import tv.tellyport.update.AvailableAppUpdate
import tv.tellyport.update.PlayUpdateChecker
import tv.tellyport.update.UpdateCheckResult
import tv.tellyport.data.ActiveVpnSession
import tv.tellyport.data.AutoDisconnectSettings
import tv.tellyport.data.BootRecoveryDiagnostics
import tv.tellyport.data.ProfileBackupCodec
import tv.tellyport.data.ProfileBackupException
import tv.tellyport.data.ProfileRepository
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.SingleTailscaleConstraintException
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.WorldCity
import tv.tellyport.location.MockLocationPermissionChecker
import tv.tellyport.location.MockLocationPermissionStatus
import tv.tellyport.location.MockLocationState
import tv.tellyport.location.MockLocationStatus
import tv.tellyport.phone.AndroidPhoneEntryLog
import tv.tellyport.phone.ConfigProfilePlan
import tv.tellyport.phone.AndroidPhoneEntryPlatform
import tv.tellyport.phone.ConfigSaveResult
import tv.tellyport.phone.PhoneEntryPlatform
import tv.tellyport.phone.PhoneEntryServer
import tv.tellyport.phone.PhoneEntryStopReason
import tv.tellyport.phone.PhoneField
import tv.tellyport.phone.PhoneSubmission
import tv.tellyport.phone.PhoneSubmissionReply
import tv.tellyport.phone.WireGuardConfigFile
import tv.tellyport.service.MockLocationService
import tv.tellyport.shizuku.ShizukuForceStopper
import tv.tellyport.shizuku.ShizukuStatus
import tv.tellyport.vpn.ActivationProgress
import tv.tellyport.vpn.HttpEgressCountryLookup
import tv.tellyport.data.VpnExit
import tv.tellyport.vpn.ProfileActivationCoordinator
import tv.tellyport.vpn.VpnConnectionState
import tv.tellyport.vpn.VpnController
import tv.tellyport.vpn.VpnNetworkMonitor

data class InstalledTvApp(
    val label: String,
    val packageName: String
)

sealed class TellyportDestination {
    data object Dashboard : TellyportDestination()
    data object AppConfigurator : TellyportDestination()
    data object WorldCityPicker : TellyportDestination()
    data object Diagnostics : TellyportDestination()
    data class ProfileEditor(
        val editingProfile: RegionalProfile?,
        val initialCity: WorldCity? = null,
        val returnTo: TellyportDestination = Dashboard,
        /** A WG Tunnel tunnel the new profile starts with, from a config the phone sent. */
        val initialTunnelName: String? = null
    ) : TellyportDestination()
}

data class TellyportUiState(
    val profiles: List<RegionalProfile> = emptyList(),
    val wgRemoteControlKey: String = "",
    val activeSession: ActiveVpnSession? = null,
    val autoDisconnectSettings: AutoDisconnectSettings = AutoDisconnectSettings(),
    val verifyEgressCountry: Boolean = true,
    val blockOnFailedCountryCheck: Boolean = false,
    /** Whether tapping an app on a profile's card opens it there. */
    val openAppsOnTap: Boolean = true,
    /** What the bar at the top shows about the connection. */
    val statusFields: Set<tv.tellyport.data.StatusField> = tv.tellyport.data.StatusField.entries.toSet(),
    val checkForUpdates: Boolean = true,
    val availableUpdate: AvailableAppUpdate? = null,
    val bootRecoveryDiagnostics: BootRecoveryDiagnostics? = null,
    val mockLocationStatus: MockLocationStatus = MockLocationStatus(),
    val vpnState: VpnConnectionState = VpnConnectionState(),
    val embeddedTailscaleStatus: tv.tellyport.vpn.EmbeddedTailscaleStatus = tv.tellyport.vpn.EmbeddedTailscaleStatus(),
    val permissionStatus: MockLocationPermissionStatus = MockLocationPermissionStatus(
        isMockLocationAppSelected = false,
        hasFineLocationPermission = false,
        hasNotificationPermission = true,
        adbCommand = MockLocationPermissionChecker.buildAdbMockLocationCommand("tv.tellyport")
    ),
    val shizukuStatus: ShizukuStatus = ShizukuStatus(
        isInstalled = false,
        isBinderAlive = false,
        isPermissionGranted = false
    ),
    val installedApps: List<InstalledTvApp> = emptyList(),
    /**
     * Where this device's connection comes out right now, VPN or not, from api.country.is; null
     * until known, while the network changes, or with the country check off.
     */
    val connection: VpnExit? = null,
    /** The Wi-Fi network's name, shown beside [connection] with no VPN on; null on mobile data. */
    val wifiName: String? = null,
    /** Whether WG Tunnel is on the TV; null until checked. */
    val wgTunnelInstalled: Boolean? = null,
    val isLoadingInstalledApps: Boolean = false,
    val activationProgress: ActivationProgress = ActivationProgress.Idle,
    val destination: TellyportDestination = TellyportDestination.Dashboard,
    val bannerMessage: String? = null,
    val phoneEntry: PhoneEntryState = PhoneEntryState.Off,
    /** A backup sent from the phone, waiting for the user to confirm it on the TV. */
    val pendingPhoneBackup: PendingPhoneBackup? = null,
    /** WireGuard configs sent from the phone, ready to copy to clipboard for WG Tunnel. */
    val receivedPhoneConfigs: List<WireGuardConfigFile> = emptyList(),
    /** File names of [receivedPhoneConfigs] already copied for WG Tunnel: next, use them in a profile. */
    val copiedPhoneConfigs: Set<String> = emptySet(),
    /** True when "Send bug report" fell back to showing a download QR code on the TV. */
    val showBugReportQr: Boolean = false
)

/** The "Send from phone" page's state, as Setup shows it. */
sealed interface PhoneEntryState {
    data object Off : PhoneEntryState
    data object Starting : PhoneEntryState
    data class Running(val url: String, val wifiName: String? = null) : PhoneEntryState
    data object NoNetwork : PhoneEntryState
    data object Failed : PhoneEntryState
}

data class PendingPhoneBackup(val rawJson: String, val profileCount: Int)

class TellyportViewModel(
    private val appContext: Context,
    private val profileRepository: ProfileRepository,
    private val vpnController: VpnController,
    private val vpnNetworkMonitor: VpnNetworkMonitor,
    private val permissionChecker: MockLocationPermissionChecker,
    private val shizukuForceStopper: ShizukuForceStopper,
    private val coordinator: ProfileActivationCoordinator,
    private val embeddedTailscaleBackend: tv.tellyport.vpn.EmbeddedTailscaleBackend =
        tv.tellyport.vpn.UnbundledEmbeddedTailscaleBackend(),
    private val vpnStateFlow: StateFlow<VpnConnectionState> = vpnNetworkMonitor.state,
    private val mockLocationStatusFlow: StateFlow<MockLocationStatus> = MockLocationState.status,
    private val permissionStatusProvider: () -> MockLocationPermissionStatus = {
        permissionChecker.checkStatus()
    },
    private val shizukuStatusProvider: () -> ShizukuStatus = {
        shizukuForceStopper.checkStatus()
    },
    private val wgTunnelInstalledProvider: () -> Boolean = { vpnController.isWgTunnelInstalled() },
    private val loadInstalledApps: suspend () -> List<InstalledTvApp> = {
        queryInstalledLaunchableApps(appContext)
    },
    private val startQuickMockLocation: (WorldCity, Long) -> Unit = { city, sessionId ->
        MockLocationService.start(
            context = appContext,
            profile = RegionalProfile(
                id = "city-${city.id}",
                name = city.displayLabel,
                regionCode = city.regionCode,
                latitude = city.latitude,
                longitude = city.longitude,
                altitude = city.altitudeMeters,
                accuracyMeters = 5.0f,
                vpnBackend = VpnBackend.NONE,
                autoLaunchApp = false
            ),
            sessionId = sessionId
        )
    },
    private val phoneEntryPlatform: PhoneEntryPlatform = AndroidPhoneEntryPlatform(appContext),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** The default network's handle: a new one means the connection comes out somewhere else. */
    private val defaultNetworkFlow: kotlinx.coroutines.flow.Flow<Long?> = tv.tellyport.vpn.defaultNetworkHandles(appContext),
    /** Looks up where the connection comes out (the exit-country check's service). */
    private val lookUpConnection: suspend () -> VpnExit? = { HttpEgressCountryLookup().fetchEgress()?.exit },
    /** Whether this device has an app that handles plain-text share intents. */
    private val canShareBugReport: () -> Boolean = { hasShareTextTarget(appContext) },
    /** Where a "Send bug report" goes: the share sheet, with a clipboard copy. Blocking. */
    private val deliverBugReport: (CollectedReport) -> ShareOutcome = { report ->
        DebugReport.deliver(
            context = appContext,
            log = TellyportLog.log,
            report = report,
            subject = appContext.getString(R.string.bug_report_subject),
            chooserTitle = appContext.getString(R.string.send_bug_report),
            clipboardLabel = appContext.getString(R.string.bug_report_subject)
        )
    },
    private val bugReportDevice: BugReport.Device = BugReport.Device(
        appVersion = BuildConfig.VERSION_NAME,
        model = "${Build.MANUFACTURER} ${Build.MODEL}",
        sdk = Build.VERSION.SDK_INT
    ),
    private val diagnosticSink: () -> DebugFileSink? = {
        (appContext.applicationContext as? TellyportApplication)?.diagnosticSink
    },
    private val checkForAppUpdate: suspend () -> UpdateCheckResult = { UpdateCheckResult.UpToDate },
    /** Closes an app before it's opened in another region, so it doesn't keep the old one. Blocking. */
    private val forceStopApp: (String) -> Unit = { pkg ->
        TellyportLog.event("ui: Closing %s before opening it: %s", safe(pkg), safe(shizukuForceStopper.forceStop(pkg).name))
    },
    /** Requests from Tellyport's home-screen shortcuts. */
    private val openAppRequests: StateFlow<OpenAppRequest?> = OpenAppRequests.requests,
    private val takeOpenAppRequest: (OpenAppRequest) -> OpenAppRequest? = OpenAppRequests::take
) : ViewModel() {

    private val _permissionStatus = MutableStateFlow(permissionStatusProvider())
    private val _shizukuStatus = MutableStateFlow(shizukuStatusProvider())
    private val _installedApps = MutableStateFlow<List<InstalledTvApp>>(emptyList())
    private val _connection = MutableStateFlow<VpnExit?>(null)
    private val _wifiName = MutableStateFlow<String?>(null)
    private var connectionJob: Job? = null

    private val _wgTunnelInstalled = MutableStateFlow<Boolean?>(null)
    private val _isLoadingInstalledApps = MutableStateFlow(false)
    private val _destination = MutableStateFlow<TellyportDestination>(TellyportDestination.Dashboard)
    private val _bannerMessage = MutableStateFlow<String?>(null)
    private val _phoneEntry = MutableStateFlow<PhoneEntryState>(PhoneEntryState.Off)
    private val _pendingPhoneBackup = MutableStateFlow<PendingPhoneBackup?>(null)
    private val _availableUpdate = MutableStateFlow<AvailableAppUpdate?>(null)
    private val _dismissedUpdateVersionCode = MutableStateFlow<Int?>(null)
    private val _receivedPhoneConfigs = MutableStateFlow<List<WireGuardConfigFile>>(emptyList())
    private val _copiedPhoneConfigs = MutableStateFlow<Set<String>>(emptySet())
    /** One Next at a time: two taps reading the same profiles would both take the same one. */
    private val phoneConfigProfileLock = Mutex()
    private val _showBugReportQr = MutableStateFlow(false)
    @Volatile private var phoneServer: PhoneEntryServer? = null

    private var activationJob: Job? = null
    private var wgTestJob: Job? = null
    private var activatingProfileId: String? = null
    private var installedAppsLoadJob: Job? = null
    private var installedAppsLoadSeq: Long = 0L
    private var updateCheckJob: Job? = null

    private val runtimeFlows = combine(
        profileRepository.store,
        mockLocationStatusFlow,
        vpnStateFlow,
        _permissionStatus,
        coordinator.progress
    ) { store, mockStatus, vpnState, perms, progress ->
        TellyportUiState(
            profiles = store.profiles,
            wgRemoteControlKey = store.wgRemoteControlKey,
            activeSession = store.activeSession,
            autoDisconnectSettings = store.autoDisconnectSettings,
            verifyEgressCountry = store.verifyEgressCountry,
            blockOnFailedCountryCheck = store.blockOnFailedCountryCheck,
            openAppsOnTap = store.openAppsOnTap,
            statusFields = store.statusFields,
            checkForUpdates = store.checkForUpdates,
            bootRecoveryDiagnostics = store.bootRecoveryDiagnostics,
            mockLocationStatus = mockStatus,
            vpnState = vpnState,
            permissionStatus = perms,
            activationProgress = progress
        )
    }

    private val visibleUpdateFlow = combine(
        _availableUpdate,
        _dismissedUpdateVersionCode
    ) { update, dismissedCode ->
        if (update != null && update.latestVersionCode != dismissedCode) update else null
    }

    private val phoneUiFlow = combine(
        _phoneEntry,
        _pendingPhoneBackup,
        _receivedPhoneConfigs,
        _copiedPhoneConfigs,
        _showBugReportQr
    ) { phone, pending, configs, copied, showReportQr ->
        PhoneUiState(phone, pending, configs, copied, showReportQr)
    }

    val uiState: StateFlow<TellyportUiState> = combine(
        runtimeFlows,
        combine(_shizukuStatus, embeddedTailscaleBackend.status) { shizuku, embeddedTs ->
            shizuku to embeddedTs
        },
        combine(_installedApps, _isLoadingInstalledApps, _wgTunnelInstalled) { apps, loading, wg ->
            Triple(apps, loading, wg)
        },
        combine(AccessibilityServiceState.isConnected, visibleUpdateFlow, combine(_connection, _wifiName) { c, w -> c to w }) { bound, update, connection ->
            Triple(bound, update, connection)
        },
        combine(_destination, _bannerMessage, phoneUiFlow) { dest, banner, phoneUi ->
            NavAndPhone(dest, banner, phoneUi)
        }
    ) { base, shizukuAndEmbeddedTs, appsAndLoading, accessibilityAndUpdate, navAndBanner ->
        val accessibilityBound = accessibilityAndUpdate.first
        val visibleUpdate = if (base.checkForUpdates) accessibilityAndUpdate.second else null
        val updatedPerms = if (accessibilityBound && !base.permissionStatus.isAccessibilityEnabled) {
            base.permissionStatus.copy(isAccessibilityEnabled = true)
        } else {
            base.permissionStatus
        }
        base.copy(
            permissionStatus = updatedPerms,
            shizukuStatus = shizukuAndEmbeddedTs.first,
            embeddedTailscaleStatus = shizukuAndEmbeddedTs.second,
            installedApps = appsAndLoading.first,
            isLoadingInstalledApps = appsAndLoading.second,
            wgTunnelInstalled = appsAndLoading.third,
            availableUpdate = visibleUpdate,
            connection = if (base.verifyEgressCountry) accessibilityAndUpdate.third.first else null,
            wifiName = if (base.verifyEgressCountry) accessibilityAndUpdate.third.second else null,
            destination = navAndBanner.destination,
            bannerMessage = navAndBanner.banner,
            phoneEntry = navAndBanner.phone.phoneEntry,
            pendingPhoneBackup = navAndBanner.phone.pendingPhoneBackup,
            receivedPhoneConfigs = navAndBanner.phone.receivedPhoneConfigs,
            copiedPhoneConfigs = navAndBanner.phone.copiedPhoneConfigs,
            showBugReportQr = navAndBanner.phone.showBugReportQr
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = TellyportUiState(
            permissionStatus = _permissionStatus.value,
            shizukuStatus = _shizukuStatus.value,
            embeddedTailscaleStatus = embeddedTailscaleBackend.status.value
        )
    )

    init {
        viewModelScope.launch {
            openAppRequests.collect { request ->
                val taken = request?.let(takeOpenAppRequest) ?: return@collect
                openAppFromShortcut(taken)
            }
        }
        vpnNetworkMonitor.start()
        // The main screen shows each profile's app icons, so it needs the installed apps too.
        refreshInstalledAppsAsync()
        // A new network, VPN or not, comes out somewhere else: forget the old answer and ask again.
        viewModelScope.launch {
            // The VPN monitor sees only VPNs; the default network also changes with Wi-Fi or mobile data.
            combine(vpnStateFlow.map { it.isConnected to it.networkHandle }, defaultNetworkFlow) { vpn, default ->
                vpn to default
            }
                .distinctUntilChanged()
                .collect { refreshConnection(forget = true) }
        }
        viewModelScope.launch {
            profileRepository.ensureSeeded()
            if (profileRepository.getCheckForUpdatesSnapshot()) {
                runUpdateCheck(showUpToDateBanner = false)
            }
        }
    }

    fun refreshDiagnostics() {
        _permissionStatus.value = permissionStatusProvider()
        _shizukuStatus.value = shizukuStatusProvider()
        vpnNetworkMonitor.refreshState()
        embeddedTailscaleBackend.refreshVpnPermission()
        refreshWgTunnelInstalled()
    }

    private fun refreshWgTunnelInstalled() {
        viewModelScope.launch {
            _wgTunnelInstalled.value = withContext(ioDispatcher) { wgTunnelInstalledProvider() }
        }
    }

    fun installWgTunnel() {
        if (!vpnController.openWgTunnelStoreListing()) {
            _bannerMessage.value = appContext.getString(R.string.msg_store_failed)
        }
    }

    fun onVpnPermissionResult(granted: Boolean) {
        embeddedTailscaleBackend.refreshVpnPermission()
        _bannerMessage.value = if (granted) {
            appContext.getString(R.string.msg_vpn_permission_granted)
        } else {
            appContext.getString(R.string.msg_vpn_permission_needed)
        }
    }

    fun openAppConfigurator() {
        _bannerMessage.value = null
        refreshInstalledApps()
        _destination.value = TellyportDestination.AppConfigurator
    }

    fun openWorldCityPicker() {
        _bannerMessage.value = null
        refreshDiagnostics()
        _destination.value = TellyportDestination.WorldCityPicker
    }

    /** Back in Tellyport: what changed while it was away shows without a refresh button. */
    fun onAppResumed() {
        refreshDiagnostics()
        refreshConnection(forget = false)
        // An app installed or removed while Tellyport was away shows its icon, or its letters.
        refreshInstalledApps()
    }

    /**
     * Asks where the connection comes out, when the exit-country check is on. [forget] drops the
     * last answer first, for a network change: an old address is never shown as the current one.
     */
    private fun refreshConnection(forget: Boolean) {
        if (forget) {
            _connection.value = null
            _wifiName.value = null
        }
        connectionJob?.cancel()
        connectionJob = viewModelScope.launch {
            if (!profileRepository.getVerifyEgressCountrySnapshot()) {
                _connection.value = null
                _wifiName.value = null
                return@launch
            }
            // Kept on the device and never logged, like the answer below.
            _wifiName.value = withContext(ioDispatcher) { phoneEntryPlatform.wifiName() }
            // The lookup logs its own failures, without the answer; none leaves the last one.
            val found = withContext(ioDispatcher) { lookUpConnection() }
            _connection.value = found ?: _connection.value.takeUnless { forget }
        }
    }

    fun refreshInstalledApps() {
        refreshInstalledAppsAsync()
    }

    fun openDiagnostics() {
        refreshDiagnostics()
        _destination.value = TellyportDestination.Diagnostics
    }

    fun openCreateProfile(
        returnTo: TellyportDestination = TellyportDestination.Dashboard,
        initialCity: WorldCity? = null,
        initialTunnelName: String? = null
    ) {
        refreshInstalledAppsAsync()
        _destination.value = TellyportDestination.ProfileEditor(
            editingProfile = null,
            initialCity = initialCity,
            returnTo = returnTo,
            initialTunnelName = initialTunnelName
        )
    }

    fun openCreateProfileForCity(city: WorldCity) {
        openCreateProfile(
            returnTo = TellyportDestination.Dashboard,
            initialCity = city
        )
    }

    fun openEditProfile(
        profile: RegionalProfile,
        returnTo: TellyportDestination = TellyportDestination.Dashboard
    ) {
        refreshInstalledAppsAsync()
        _destination.value = TellyportDestination.ProfileEditor(
            editingProfile = profile,
            returnTo = returnTo
        )
    }

    fun navigateBack() {
        when (val current = _destination.value) {
            is TellyportDestination.ProfileEditor -> {
                if (current.returnTo != TellyportDestination.Dashboard) {
                    _destination.value = current.returnTo
                } else {
                    navigateToDashboard()
                }
            }
            TellyportDestination.Dashboard -> Unit
            else -> navigateToDashboard()
        }
    }

    fun navigateToDashboard() {
        refreshDiagnostics()
        _destination.value = TellyportDestination.Dashboard
    }

    fun dismissBannerMessage() {
        _bannerMessage.value = null
    }

    fun startQuickMockCity(city: WorldCity) {
        refreshDiagnostics()
        val perms = _permissionStatus.value
        if (!perms.hasFineLocationPermission) {
            _bannerMessage.value = appContext.getString(R.string.msg_allow_location_first)
            return
        }
        if (!perms.isMockLocationAppSelected) {
            _bannerMessage.value = appContext.getString(R.string.msg_allow_mock_location_first)
            return
        }

        val pendingJob = activationJob
        activationJob = null
        activatingProfileId = null
        viewModelScope.launch {
            pendingJob?.cancelAndJoin()
            coordinator.cancelActiveActivation()
            coordinator.resetProgressToIdle()
            val sessionId = MockLocationState.nextSessionId()
            startQuickMockLocation(city, sessionId)
            _destination.value = TellyportDestination.Dashboard
            _bannerMessage.value = appContext.getString(R.string.msg_location_set, city.displayLabel)
        }
    }

    fun assignAppToProfile(
        packageName: String,
        appLabel: String,
        targetProfileId: String?
    ) {
        viewModelScope.launch {
            val updated = profileRepository.assignPackageToProfile(packageName, targetProfileId)
            if (!updated) {
                _bannerMessage.value = appContext.getString(R.string.msg_app_profile_failed, appLabel)
                return@launch
            }
            val displayLabel = appLabel.trim().ifEmpty { packageName }
            if (targetProfileId == null) {
                _bannerMessage.value = appContext.getString(R.string.msg_app_dont_switch, displayLabel)
            } else {
                val profile = profileRepository.getProfilesSnapshot().firstOrNull { it.id == targetProfileId }
                _bannerMessage.value = if (profile != null) {
                    "$displayLabel → ${profile.name} (${profile.regionCode} • ${profile.vpnBackend.displayName})"
                } else {
                    appContext.getString(R.string.msg_app_profile_changed, displayLabel)
                }
            }
        }
    }

    /** Gives every profile still waiting for a VPN [backend], guessing tunnels where it can. */
    fun chooseFirstVpn(backend: VpnBackend) {
        val state = uiState.value
        val exitNodes = state.embeddedTailscaleStatus.exitNodes
            .filter { it.online && it.countryCode != null }
            .groupBy { it.countryCode!!.uppercase() }
            .mapValues { (_, nodes) -> nodes.minBy { it.hostName }.hostName }
        val updated = withFirstVpn(
            state.profiles,
            backend,
            knownTunnelNames(state.profiles, state.receivedPhoneConfigs.map { it.tunnelName }, null),
            exitNodes
        )
        viewModelScope.launch {
            try {
                updated.forEach { profileRepository.upsertProfile(it) }
                val needsName = backend in setOf(VpnBackend.WG_TUNNEL, VpnBackend.TAILSCALE_EMBEDDED, VpnBackend.SOCKS_WRAPPER)
                val missing = if (needsName) updated.count { it.tunnelName.isNullOrBlank() } else 0
                _bannerMessage.value = if (missing == 0) {
                    appContext.getString(R.string.msg_first_vpn_set, backend.displayName)
                } else {
                    appContext.resources.getQuantityString(R.plurals.msg_first_vpn_needs_names, missing, backend.displayName, missing)
                }
            } catch (ex: SingleTailscaleConstraintException) {
                TellyportLog.warning("ui: First VPN choice rejected: single Tailscale profile")
                _bannerMessage.value = ProfileRepository.SINGLE_TAILSCALE_MESSAGE
            }
        }
    }

    /** Says what's missing, in the banner, when [profile] can't be switched to yet. */
    private fun canActivate(profile: RegionalProfile): Boolean {
        refreshDiagnostics()
        val perms = _permissionStatus.value
        _bannerMessage.value = when {
            profile.vpnBackend == VpnBackend.UNCONFIGURED -> appContext.getString(R.string.msg_choose_vpn_first, profile.name)
            // A profile that keeps the real location never starts the mock location.
            !profile.setLocation -> return true
            !perms.hasFineLocationPermission -> appContext.getString(R.string.msg_allow_location_first)
            !perms.isMockLocationAppSelected -> appContext.getString(R.string.msg_allow_mock_location_first)
            else -> return true
        }
        return false
    }

    fun activateProfile(profile: RegionalProfile) {
        if (!canActivate(profile)) return

        val previousJob = activationJob
        activatingProfileId = profile.id
        activationJob = viewModelScope.launch {
            previousJob?.cancelAndJoin()
            _bannerMessage.value = null
            try {
                // The first app this device has: Paramount+'s phone app on a phone, its TV app on a TV.
                val installed = _installedApps.value.mapTo(mutableSetOf()) { it.packageName }
                val launch = if (profile.autoLaunchApp) {
                    ProfilePresets.forDevice(profile.mappedPackages.filter { it.isNotBlank() }) { it in installed }.firstOrNull()
                } else null
                coordinator.activate(profile, targetPackageOverride = launch)
            } finally {
                if (activatingProfileId == profile.id) {
                    activatingProfileId = null
                }
            }
        }
    }

    /**
     * Switches to [profile], then opens [packageName] in its region. Without auto-switch, this is
     * how a mapped app gets opened in the right region. An app already in the right region opens
     * as it is; otherwise it's closed first, so it doesn't keep the region it had.
     */
    fun openApp(profile: RegionalProfile, packageName: String) {
        if (!canActivate(profile)) return

        val previousJob = activationJob
        activatingProfileId = profile.id
        activationJob = viewModelScope.launch {
            previousJob?.cancelAndJoin()
            _bannerMessage.value = null
            try {
                TellyportLog.event("ui: Opening %s in %s", safe(packageName), safe(profile.id))
                if (coordinator.isProfileCurrentlySatisfied(profile)) {
                    if (!vpnController.launchApp(packageName)) {
                        _bannerMessage.value = appContext.getString(R.string.msg_app_not_installed, appName(packageName))
                    }
                } else {
                    withContext(ioDispatcher) { forceStopApp(packageName) }
                    coordinator.activate(profile, targetPackageOverride = packageName, clearTaskOnLaunch = true)
                }
            } finally {
                if (activatingProfileId == profile.id) {
                    activatingProfileId = null
                }
            }
        }
    }

    private suspend fun openAppFromShortcut(request: OpenAppRequest) {
        navigateToDashboard()
        val profiles = profileRepository.getProfilesSnapshot()
        if (request.profileId == null) {
            // From a launcher: the app's own profile, if it still has one.
            val owner = profiles.firstOrNull { request.packageName in it.mappedPackages }
            if (owner != null) {
                openApp(owner, request.packageName)
            } else {
                // The launcher's list was out of date: open the app as it would have.
                TellyportLog.event("launcher: No profile has %s; opening it as it is", safe(request.packageName))
                if (!vpnController.launchApp(request.packageName)) {
                    _bannerMessage.value = appContext.getString(R.string.msg_app_not_installed, appName(request.packageName))
                }
            }
            return
        }
        val profile = profiles.firstOrNull { it.id == request.profileId }
            ?.takeIf { request.packageName in it.mappedPackages }
        if (profile == null) {
            // The profile was deleted, or the app moved to another one, since the shortcut was made.
            TellyportLog.event("shortcut: Out of date for %s", safe(request.packageName))
            _bannerMessage.value = appContext.getString(R.string.msg_shortcut_out_of_date)
            return
        }
        openApp(profile, request.packageName)
    }

    private fun appName(packageName: String): String =
        _installedApps.value.firstOrNull { it.packageName == packageName }?.label
            ?: ProfilePresets.friendlyAppName(packageName)
            ?: packageName

    /**
     * Tries WG Tunnel with the first profile that uses it, without opening an app, and says how it
     * went. The switch is undone after, so a test leaves the TV as it was.
     */
    fun testWgTunnel() {
        // A second press mid-test would take the test's own profile for what was on before.
        if (wgTestJob?.isActive == true) return
        val state = uiState.value
        val profile = state.profiles.firstOrNull { it.vpnBackend == VpnBackend.WG_TUNNEL } ?: return
        if (!canActivate(profile)) return
        // What was on before, to put back after: a test shouldn't leave the TV disconnected.
        val previousId = state.activeSession?.profileId ?: state.mockLocationStatus.activeProfileId
        val previous = state.profiles.firstOrNull { it.id == previousId }
        val previousJob = activationJob
        activatingProfileId = profile.id
        activationJob = viewModelScope.launch {
            previousJob?.cancelAndJoin()
            _bannerMessage.value = appContext.getString(R.string.msg_testing_wg, profile.name)
            var outcome: String? = null
            // The test's own request: anything numbered after it is newer than the test.
            val testRequest = coordinator.lastRequest() + 1
            try {
                val result = coordinator.activate(profile.withoutApps())
                outcome = when (result) {
                    is ActivationProgress.Active -> {
                        val country = countryName(profile.regionCode)
                        val checked = uiState.value.activeSession?.countryChecked == true && country != null
                        if (checked) appContext.getString(R.string.msg_wg_works_country, country) else appContext.getString(R.string.msg_wg_works, profile.name)
                    }
                    is ActivationProgress.Warning -> appContext.getString(R.string.msg_wg_test_failed, result.message)
                    else -> appContext.getString(R.string.msg_wg_test_unfinished)
                }
            } finally {
                if (activatingProfileId == profile.id) activatingProfileId = null
                // Runs to the end even if the test is cancelled, so no test tunnel is left up.
                val undo = withContext(NonCancellable) {
                    if (previous?.id == profile.id) {
                        null
                    } else {
                        coordinator.undoTestSwitch(previous?.withoutApps(), testRequest)
                    }
                }
                when (undo) {
                    null -> Unit
                    ProfileActivationCoordinator.UndoResult.Undone -> TellyportLog.event("ui: WG Tunnel test done; switch undone")
                    ProfileActivationCoordinator.UndoResult.Superseded -> TellyportLog.event("ui: WG Tunnel test done; a newer switch stays")
                    is ProfileActivationCoordinator.UndoResult.Failed -> {
                        TellyportLog.warning("ui: WG Tunnel test done; switching back failed")
                        // Never let the test's result hide that the earlier profile didn't come back.
                        outcome = appContext.getString(
                            R.string.msg_wg_restore_failed,
                            outcome ?: appContext.getString(R.string.msg_wg_test_unfinished),
                            previous?.name.orEmpty(),
                            undo.message ?: appContext.getString(R.string.msg_unknown_reason)
                        )
                    }
                }
                _bannerMessage.value = outcome ?: appContext.getString(R.string.msg_wg_test_unfinished)
            }
        }
        wgTestJob = activationJob
    }

    /** [this] for switching without opening any of its apps. */
    private fun RegionalProfile.withoutApps() = copy(autoLaunchApp = false, mappedPackages = emptyList())

    fun disconnectAll() {
        val pendingJob = activationJob
        activationJob = null
        activatingProfileId = null
        viewModelScope.launch {
            pendingJob?.cancelAndJoin()
            coordinator.deactivateAll()
            _bannerMessage.value = appContext.getString(R.string.msg_stopped)
        }
    }

    fun saveProfile(profile: RegionalProfile, updatedWgRemoteControlKey: String? = null) {
        val returnDestination = (_destination.value as? TellyportDestination.ProfileEditor)?.returnTo
            ?: TellyportDestination.Dashboard
        viewModelScope.launch {
            try {
                if (updatedWgRemoteControlKey != null) {
                    profileRepository.setWgRemoteControlKey(updatedWgRemoteControlKey)
                }
                profileRepository.upsertProfile(profile)
                _destination.value = returnDestination
                _bannerMessage.value = appContext.getString(R.string.msg_profile_saved, profile.name)
            } catch (ex: SingleTailscaleConstraintException) {
                _bannerMessage.value = ProfileRepository.SINGLE_TAILSCALE_MESSAGE
            }
        }
    }

    fun saveWgRemoteControlKey(key: String) {
        viewModelScope.launch {
            profileRepository.setWgRemoteControlKey(key)
            _bannerMessage.value = if (key.isBlank()) {
                appContext.getString(R.string.msg_wg_key_cleared)
            } else {
                appContext.getString(R.string.msg_wg_key_saved)
            }
        }
    }

    fun setAutoDisconnectSettings(enabled: Boolean, gracePeriodSeconds: Int) {
        viewModelScope.launch {
            profileRepository.setAutoDisconnectSettings(enabled, gracePeriodSeconds)
        }
    }

    fun setTurnOffWhenAppCloses(enabled: Boolean) {
        viewModelScope.launch {
            profileRepository.setTurnOffWhenAppCloses(enabled)
        }
    }

    fun setVerifyEgressCountry(enabled: Boolean) {
        viewModelScope.launch {
            profileRepository.setVerifyEgressCountry(enabled)
            refreshConnection(forget = !enabled)
        }
    }

    fun setStatusField(field: tv.tellyport.data.StatusField, shown: Boolean) {
        viewModelScope.launch {
            profileRepository.setStatusField(field, shown)
        }
    }

    fun setOpenAppsOnTap(enabled: Boolean) {
        viewModelScope.launch {
            profileRepository.setOpenAppsOnTap(enabled)
        }
    }

    fun setBlockOnFailedCountryCheck(enabled: Boolean) {
        viewModelScope.launch {
            profileRepository.setBlockOnFailedCountryCheck(enabled)
        }
    }

    fun deleteProfile(profile: RegionalProfile) {
        val isDeletingPendingActivation = activatingProfileId == profile.id ||
            coordinator.isActivatingProfile(profile.id) ||
            (coordinator.progress.value as? ActivationProgress.InProgress)?.profileId == profile.id
        val isDeletingActiveProfile = mockLocationStatusFlow.value.activeProfileId == profile.id ||
            uiState.value.activeSession?.profileId == profile.id
        val pendingJob = if (isDeletingPendingActivation || isDeletingActiveProfile) {
            activationJob.also {
                activationJob = null
                activatingProfileId = null
            }
        } else {
            null
        }

        viewModelScope.launch {
            if (pendingJob != null) {
                pendingJob.cancelAndJoin()
            }
            if (isDeletingPendingActivation || isDeletingActiveProfile) {
                coordinator.deactivateAll()
            }
            profileRepository.deleteProfile(profile.id)
            _bannerMessage.value = appContext.getString(R.string.msg_profile_deleted, profile.name)
        }
    }

    fun resetDefaultProfiles() {
        val pendingJob = activationJob
        activationJob = null
        activatingProfileId = null
        viewModelScope.launch {
            pendingJob?.cancelAndJoin()
            // Tear down any active/pending named tunnel BEFORE clearing persisted session metadata.
            coordinator.deactivateAll()
            profileRepository.resetDefaults()
            _bannerMessage.value = appContext.getString(R.string.msg_profiles_reset)
        }
    }

    /** The backup the phone page downloads: profiles and settings, never the WG Tunnel key. */
    private suspend fun profilesBackupJson(): String {
        val profiles = profileRepository.getProfilesSnapshot()
        val autoDisconnect = profileRepository.getAutoDisconnectSettingsSnapshot()
        return ProfileBackupCodec.exportJson(profiles, autoDisconnect)
    }

    fun importProfilesBackup(rawJson: String) {
        val backup = try {
            ProfileBackupCodec.parseBackupJson(rawJson)
        } catch (ex: ProfileBackupException) {
            TellyportLog.warning("ui: Profile backup import rejected: invalid backup payload")
            _bannerMessage.value = ex.message ?: "Invalid profile backup."
            return
        } catch (ex: SingleTailscaleConstraintException) {
            TellyportLog.warning("ui: Profile backup import rejected: multiple Tailscale profiles")
            _bannerMessage.value = ProfileRepository.SINGLE_TAILSCALE_MESSAGE
            return
        }

        val pendingJob = activationJob
        activationJob = null
        activatingProfileId = null
        viewModelScope.launch {
            pendingJob?.cancelAndJoin()
            // Tear down any active/pending named tunnel BEFORE replacing profile metadata.
            coordinator.deactivateAll()
            profileRepository.importBackup(backup)
            _bannerMessage.value = appContext.resources.getQuantityString(R.plurals.msg_imported, backup.profiles.size, backup.profiles.size)
        }
    }

    /**
     * The bug report's text: the app's state as yes/no answers and counts, then the debug log
     * and the earlier runs it kept. Blocking: call it off the main thread.
     */
    internal fun collectBugReport(): CollectedReport {
        val state = uiState.value
        return DebugReport.collect(TellyportLog.log, diagnosticSink()) {
            val rest = BugReport.section(bugReportDevice, state, emptyList())
            val budget = maxOf(DebugReport.APP_SECTION_CHARS - rest.length, 0)
            BugReport.section(bugReportDevice, state, DebugReport.logLines(TellyportLog.log, budget))
        }
    }

    /** Opens the share sheet with a bug report, or shows a phone download QR code on TVs with no share app. */
    fun sendBugReport() {
        viewModelScope.launch {
            TellyportLog.event("report: started")
            val hasShareApp = withContext(ioDispatcher) { canShareBugReport() }
            if (!hasShareApp) {
                TellyportLog.event("report: no share app, showing qr")
                _showBugReportQr.value = true
                startPhoneEntry()
                return@launch
            }
            val outcome = withContext(ioDispatcher) { deliverBugReport(collectBugReport()) }
            TellyportLog.event("report: %s", com.mikelward.androidlog.safe(outcome))
            when (outcome) {
                ShareOutcome.SHARED -> Unit
                ShareOutcome.COPIED_ONLY -> {
                    _showBugReportQr.value = true
                    startPhoneEntry()
                    _bannerMessage.value =
                        appContext.getString(R.string.msg_report_copied)
                }
                ShareOutcome.FAILED -> {
                    _showBugReportQr.value = true
                    startPhoneEntry()
                    _bannerMessage.value =
                        appContext.getString(R.string.msg_report_no_share)
                }
            }
        }
    }

    /** Starts the phone page; it runs until [stopPhoneEntry], leaving Setup, or 10 minutes. */
    fun startPhoneEntry() {
        val current = _phoneEntry.value
        if (current is PhoneEntryState.Starting || current is PhoneEntryState.Running) return
        _phoneEntry.value = PhoneEntryState.Starting
        viewModelScope.launch {
            val address = withContext(ioDispatcher) { phoneEntryPlatform.lanAddress() }
            // Shown on the TV only: never logged or put in a bug report.
            val wifiName = withContext(ioDispatcher) { phoneEntryPlatform.wifiName() }
            if (address == null) {
                TellyportLog.info("ui: Phone page not started: no Wi-Fi or Ethernet address")
                _phoneEntry.value = PhoneEntryState.NoNetwork
                return@launch
            }
            lateinit var server: PhoneEntryServer
            server = PhoneEntryServer(
                bindAddress = address,
                handler = ::handlePhoneSubmission,
                report = { withContext(ioDispatcher) { collectBugReport().text } },
                backup = { profilesBackupJson() },
                adbCommands = { pendingAdbCommands(uiState.value) },
                onStopped = { reason -> onPhoneEntryStopped(server, reason) },
                ioDispatcher = ioDispatcher,
                log = AndroidPhoneEntryLog
            )
            try {
                server.start(viewModelScope)
            } catch (ex: java.io.IOException) {
                TellyportLog.failure(ex, "ui: Phone page failed to start")
                _phoneEntry.value = PhoneEntryState.Failed
                return@launch
            }
            if (_phoneEntry.value !is PhoneEntryState.Starting) {
                // Setup closed while the socket was opening.
                server.stop(PhoneEntryStopReason.CLOSED)
                return@launch
            }
            phoneServer = server
            _phoneEntry.value = PhoneEntryState.Running(
                url = "http://${address.hostAddress}:${server.port}/${server.token}",
                wifiName = wifiName
            )
        }
    }

    fun stopPhoneEntry() {
        val server = phoneServer
        phoneServer = null
        _phoneEntry.value = PhoneEntryState.Off
        _showBugReportQr.value = false
        server?.stop(PhoneEntryStopReason.CLOSED)
    }

    private fun onPhoneEntryStopped(server: PhoneEntryServer, reason: PhoneEntryStopReason) {
        if (phoneServer !== server) return
        phoneServer = null
        _phoneEntry.value = PhoneEntryState.Off
        _showBugReportQr.value = false
        when (reason) {
            PhoneEntryStopReason.TIMED_OUT -> _bannerMessage.value = appContext.getString(R.string.msg_phone_timed_out)
            PhoneEntryStopReason.FAILED -> _bannerMessage.value = appContext.getString(R.string.msg_phone_failed)
            PhoneEntryStopReason.CLOSED -> Unit
        }
    }

    /** Runs on the server's IO thread for each form the phone sends. Returns the phone's reply. */
    internal suspend fun handlePhoneSubmission(submission: PhoneSubmission): PhoneSubmissionReply {
        val tv = mutableListOf<String>()
        val phone = mutableListOf<String>()
        val accepted = mutableSetOf<PhoneField>()

        submission.wgRemoteControlKey?.let { key ->
            profileRepository.setWgRemoteControlKey(key)
            tv += "WG Tunnel key saved"
            phone += "WG Tunnel key saved."
            accepted += PhoneField.WG_KEY
        }

        if (submission.wireGuardConfigs.isNotEmpty()) {
            _receivedPhoneConfigs.value = submission.wireGuardConfigs
            _copiedPhoneConfigs.value = emptySet()
            val results = withContext(ioDispatcher) {
                submission.wireGuardConfigs.map { phoneEntryPlatform.saveWireGuardConfig(it) }
            }
            val saved = results.count { it == ConfigSaveResult.SAVED }
            accepted += PhoneField.CONFIGS
            if (submission.skippedConfigs > 0) {
                val total = submission.wireGuardConfigs.size + submission.skippedConfigs
                phone += "That's too many servers, so the TV kept ${submission.wireGuardConfigs.size} of $total, picked at random across cities."
            }
            when {
                saved == results.size -> {
                    tv += "$saved config(s) ready to copy into WG Tunnel (and saved to Downloads)"
                    phone += "$saved config(s) sent to the TV. Pick a config on the TV to copy and open WG Tunnel, then choose Add tunnel -> Clipboard."
                }
                else -> {
                    tv += "${submission.wireGuardConfigs.size} config(s) ready to copy into WG Tunnel"
                    phone += "${submission.wireGuardConfigs.size} config(s) sent to the TV. Pick a config on the TV to copy and open WG Tunnel, then choose Add tunnel -> Clipboard."
                }
            }
        }

        submission.profileBackup?.let { raw ->
            try {
                val backup = ProfileBackupCodec.parseBackupJson(raw)
                _pendingPhoneBackup.value = PendingPhoneBackup(raw, backup.profiles.size)
                accepted += PhoneField.BACKUP
                tv += "${backup.profiles.size} profile(s) to confirm"
                phone += "${backup.profiles.size} profile(s) ready. Confirm on the TV to replace its profiles."
            } catch (ex: ProfileBackupException) {
                TellyportLog.warning("ui: Phone backup rejected: invalid backup payload")
                phone += "The backup wasn't valid: ${ex.message ?: "unknown problem"}"
            } catch (ex: SingleTailscaleConstraintException) {
                TellyportLog.warning("ui: Phone backup rejected: multiple Tailscale profiles")
                phone += ProfileRepository.SINGLE_TAILSCALE_MESSAGE
            }
        }

        if (tv.isNotEmpty()) {
            _bannerMessage.value = appContext.getString(R.string.msg_from_phone, tv.joinToString(", "))
        }
        return PhoneSubmissionReply(phone.joinToString("\n"), accepted)
    }

    fun copyPhoneConfigAndOpenWgTunnel(config: WireGuardConfigFile) {
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("WireGuard config", config.clipboardText()))
        val opened = vpnController.openWgTunnelApp()
        _copiedPhoneConfigs.value = _copiedPhoneConfigs.value + config.fileName
        _bannerMessage.value = if (opened) {
            appContext.getString(R.string.msg_config_copied, config.tunnelName)
        } else {
            appContext.getString(R.string.msg_config_copied_no_wg, config.tunnelName)
        }
    }

    fun clearReceivedPhoneConfigs() {
        _receivedPhoneConfigs.value = emptyList()
        _copiedPhoneConfigs.value = emptySet()
    }

    /**
     * The step after importing [config] in WG Tunnel: gives its tunnel to the profile for its
     * country that has no VPN yet, or adds a profile for its city, without leaving Setup (so the
     * phone page stays open for the next one). Only when the name doesn't say where the tunnel
     * is does the profile editor open, with the tunnel filled in.
     */
    fun useReceivedPhoneConfigInProfile(config: WireGuardConfigFile) {
        viewModelScope.launch { phoneConfigProfileLock.withLock { useConfigInProfile(config) } }
    }

    private suspend fun useConfigInProfile(config: WireGuardConfigFile) {
        val profiles = profileRepository.profiles.first()
        // The city catalog loads from disk the first time.
        val plan = withContext(ioDispatcher) {
            ConfigProfilePlan.plan(config.tunnelName, profiles, placeNames = listOf(config.tunnelName, config.fileStem))
        }
        TellyportLog.event("phone config: %s", com.mikelward.androidlog.safe(plan.javaClass.simpleName))
        val message = when (plan) {
            is ConfigProfilePlan.AlreadyUsed ->
                appContext.getString(R.string.msg_config_already_used, config.tunnelName, plan.profile.name)
            is ConfigProfilePlan.Update -> {
                if (!saveConfigProfile(plan.profile)) return
                appContext.getString(R.string.msg_config_used, plan.profile.name, config.tunnelName)
            }
            is ConfigProfilePlan.Create -> {
                if (!saveConfigProfile(plan.profile)) return
                appContext.getString(R.string.msg_config_profile_added, plan.profile.name, config.tunnelName)
            }
            ConfigProfilePlan.NeedsCity -> {
                openCreateProfile(
                    returnTo = TellyportDestination.Diagnostics,
                    initialTunnelName = config.tunnelName
                )
                return
            }
        }
        _receivedPhoneConfigs.value = _receivedPhoneConfigs.value.filterNot { it.fileName == config.fileName }
        _copiedPhoneConfigs.value = _copiedPhoneConfigs.value - config.fileName
        _bannerMessage.value = message
    }

    private suspend fun saveConfigProfile(profile: RegionalProfile): Boolean = try {
        profileRepository.upsertProfile(profile)
        true
    } catch (ex: SingleTailscaleConstraintException) {
        // A WG Tunnel profile can't break the one-Tailscale-profile rule, but say so if it does.
        TellyportLog.failure(ex, "phone config: profile not saved")
        _bannerMessage.value = ProfileRepository.SINGLE_TAILSCALE_MESSAGE
        false
    }

    /** Replaces the profiles with the backup the phone sent. */
    fun confirmPhoneBackup() {
        val pending = _pendingPhoneBackup.value ?: return
        _pendingPhoneBackup.value = null
        importProfilesBackup(pending.rawJson)
    }

    fun discardPhoneBackup() {
        _pendingPhoneBackup.value = null
    }

    override fun onCleared() {
        stopPhoneEntry()
        super.onCleared()
    }

    fun openTailscaleApp() {
        val opened = vpnController.openTailscaleApp()
        _bannerMessage.value = if (opened) {
            appContext.getString(R.string.msg_opened_tailscale)
        } else {
            appContext.getString(R.string.msg_no_tailscale)
        }
    }

    fun openWgTunnelApp() {
        val opened = vpnController.openWgTunnelApp()
        _bannerMessage.value = if (opened) {
            appContext.getString(R.string.msg_opened_wg)
        } else {
            appContext.getString(R.string.msg_no_wg)
        }
    }

    fun openShizukuApp() {
        val opened = vpnController.openShizukuApp()
        _bannerMessage.value = if (opened) {
            appContext.getString(R.string.msg_opened_shizuku)
        } else {
            appContext.getString(R.string.msg_no_shizuku)
        }
    }

    fun requestShizukuPermission() {
        val requested = shizukuForceStopper.requestPermission()
        _bannerMessage.value = if (requested) {
            appContext.getString(R.string.msg_shizuku_asked)
        } else {
            appContext.getString(R.string.msg_shizuku_off)
        }
        refreshDiagnostics()
    }

    fun triggerTailscaleConnect() {
        vpnController.connect(
            RegionalProfile(
                name = "Tailscale",
                regionCode = "VPN",
                latitude = 0.0,
                longitude = 0.0,
                vpnBackend = VpnBackend.TAILSCALE
            )
        )
        _bannerMessage.value = appContext.getString(R.string.msg_tailscale_connect)
    }

    fun triggerTailscaleDisconnect() {
        vpnController.disconnect(VpnBackend.TAILSCALE)
        _bannerMessage.value = appContext.getString(R.string.msg_tailscale_disconnect)
    }

    fun signInEmbeddedTailscale(authKey: String? = null) {
        viewModelScope.launch {
            val trimmedKey = authKey?.trim()?.ifEmpty { null }
            val started = embeddedTailscaleBackend.startAndLogin(trimmedKey)
            val status = embeddedTailscaleBackend.status.value
            _bannerMessage.value = when {
                !started -> status.errorMessage ?: "Unable to start Built-in Tailscale."
                status.authState is tv.tellyport.vpn.EmbeddedTailscaleAuthState.NeedsLogin ->
                    appContext.getString(R.string.msg_tailscale_sign_in)
                status.isLoggedIn -> "Signed in to Built-in Tailscale."
                else -> "Started Built-in Tailscale."
            }
        }
    }

    fun signOutEmbeddedTailscale() {
        viewModelScope.launch {
            coordinator.cancelActiveActivation()
            embeddedTailscaleBackend.stop()
            embeddedTailscaleBackend.logout()
            _bannerMessage.value = appContext.getString(R.string.msg_tailscale_signed_out)
        }
    }

    fun setCheckForUpdates(enabled: Boolean) {
        viewModelScope.launch {
            profileRepository.setCheckForUpdates(enabled)
            if (enabled) {
                runUpdateCheck(showUpToDateBanner = false)
            } else {
                updateCheckJob?.cancel()
                _availableUpdate.value = null
            }
        }
    }

    fun checkForUpdatesNow() {
        _dismissedUpdateVersionCode.value = null
        runUpdateCheck(showUpToDateBanner = true)
    }

    fun dismissAvailableUpdate() {
        _dismissedUpdateVersionCode.value = _availableUpdate.value?.latestVersionCode
    }

    fun openPlayStore(): Boolean {
        val pkg = appContext.packageName.removeSuffix(".debug")
        val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            appContext.startActivity(marketIntent)
            true
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "ui: Play Store market:// intent failed; trying web URL")
            try {
                val webIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=$pkg")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                appContext.startActivity(webIntent)
                true
            } catch (webEx: Exception) {
                TellyportLog.failure(webEx, "ui: Failed to open Google Play Store listing")
                _bannerMessage.value = appContext.getString(R.string.msg_no_play_store)
                false
            }
        }
    }

    private fun runUpdateCheck(showUpToDateBanner: Boolean) {
        updateCheckJob?.cancel()
        updateCheckJob = viewModelScope.launch {
            val result = try {
                checkForAppUpdate()
            } catch (cancelled: CancellationException) {
                // A newer check took over, or the setting was turned off: not a failure to report.
                throw cancelled
            } catch (ex: Exception) {
                TellyportLog.failure(ex, "ui: App update check failed")
                UpdateCheckResult.Failed
            }
            when (result) {
                is UpdateCheckResult.Available -> {
                    _availableUpdate.value = result.update
                    if (showUpToDateBanner) {
                        _bannerMessage.value =
                            appContext.getString(R.string.msg_update_available, result.update.latestVersionCode, BuildConfig.VERSION_CODE)
                    }
                }
                UpdateCheckResult.UpToDate -> {
                    _availableUpdate.value = null
                    if (showUpToDateBanner) {
                        _bannerMessage.value = appContext.getString(R.string.msg_up_to_date)
                    }
                }
                UpdateCheckResult.Failed -> {
                    // Retain any previously discovered update instead of clearing it on a transient error.
                    if (showUpToDateBanner) {
                        _bannerMessage.value = appContext.getString(R.string.msg_update_check_failed)
                    }
                }
            }
        }
    }

    fun openDeveloperOptions(): Boolean {
        return try {
            val intent: Intent = permissionChecker.buildDeveloperOptionsIntent()
            appContext.startActivity(intent)
            true
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "ui: Failed to open Developer Options")
            _bannerMessage.value = appContext.getString(R.string.msg_no_developer_options)
            false
        }
    }

    fun openAccessibilitySettings(): Boolean {
        return try {
            val intent: Intent = permissionChecker.buildAccessibilitySettingsIntent()
            appContext.startActivity(intent)
            true
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "ui: Failed to open Accessibility Settings")
            _bannerMessage.value = appContext.getString(R.string.msg_no_accessibility_settings)
            false
        }
    }

    private fun refreshInstalledAppsAsync() {
        val seq = ++installedAppsLoadSeq
        installedAppsLoadJob?.cancel()
        installedAppsLoadJob = viewModelScope.launch {
            _isLoadingInstalledApps.value = true
            try {
                val apps = withContext(ioDispatcher) { loadInstalledApps() }
                if (installedAppsLoadSeq == seq) {
                    _installedApps.value = apps
                }
            } finally {
                if (installedAppsLoadSeq == seq) {
                    _isLoadingInstalledApps.value = false
                }
            }
        }
    }

    class Factory(private val app: TellyportApplication) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            val updateChecker = PlayUpdateChecker()
            return TellyportViewModel(
                appContext = app.applicationContext,
                profileRepository = app.profileRepository,
                vpnController = app.vpnController,
                vpnNetworkMonitor = app.vpnNetworkMonitor,
                permissionChecker = app.permissionChecker,
                shizukuForceStopper = app.shizukuForceStopper,
                coordinator = app.activationCoordinator,
                embeddedTailscaleBackend = app.embeddedTailscaleBackend,
                checkForAppUpdate = { updateChecker.checkForUpdate(BuildConfig.VERSION_CODE) }
            ) as T
        }
    }

    private data class PhoneUiState(
        val phoneEntry: PhoneEntryState,
        val pendingPhoneBackup: PendingPhoneBackup?,
        val receivedPhoneConfigs: List<WireGuardConfigFile>,
        val copiedPhoneConfigs: Set<String>,
        val showBugReportQr: Boolean
    )

    private data class NavAndPhone(
        val destination: TellyportDestination,
        val banner: String?,
        val phone: PhoneUiState
    )

    companion object {
        private fun hasShareTextTarget(context: Context): Boolean {
            val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
            return try {
                @Suppress("DEPRECATION")
                context.packageManager.queryIntentActivities(intent, 0).isNotEmpty()
            } catch (ex: Exception) {
                TellyportLog.failure(ex, "ui: Failed to query text share targets")
                false
            }
        }

        private fun queryInstalledLaunchableApps(context: Context): List<InstalledTvApp> {
            val pm = context.packageManager
            val discovered = linkedMapOf<String, InstalledTvApp>()

            val queries = listOf(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER),
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            )
            for (intent in queries) {
                @Suppress("DEPRECATION")
                val resolved = try {
                    pm.queryIntentActivities(intent, 0)
                } catch (ex: Exception) {
                    TellyportLog.failure(ex, "ui: Failed to query launchable activities")
                    emptyList()
                }
                for (info in resolved) {
                    val pkg = info.activityInfo?.packageName ?: continue
                    if (pkg == context.packageName) continue
                    if (pkg !in discovered) {
                        val label = info.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
                        discovered[pkg] = InstalledTvApp(label = label, packageName = pkg)
                    }
                }
            }
            return discovered.values.sortedBy { it.label.lowercase() }
        }
    }
}
