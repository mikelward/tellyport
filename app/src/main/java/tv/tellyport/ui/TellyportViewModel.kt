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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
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
import kotlinx.coroutines.flow.update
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
import tv.tellyport.data.MullvadDevice
import tv.tellyport.data.WireGuardServer
import tv.tellyport.vpn.MullvadApi
import tv.tellyport.vpn.MullvadRelayList
import tv.tellyport.vpn.MullvadSignIn
import tv.tellyport.vpn.MullvadSignInError
import tv.tellyport.vpn.normalizeMullvadAccount
import tv.tellyport.vpn.normalizeNordVpnToken
import tv.tellyport.location.MockLocationPermissionChecker
import tv.tellyport.location.MockLocationPermissionStatus
import tv.tellyport.location.MockLocationState
import tv.tellyport.location.MockLocationStatus
import tv.tellyport.phone.AndroidPhoneEntryLog
import tv.tellyport.phone.ConfigProfilePlan
import tv.tellyport.phone.AndroidPhoneEntryPlatform
import tv.tellyport.phone.PhoneEntryFor
import tv.tellyport.phone.PhoneEntryPlatform
import tv.tellyport.phone.PhoneEntryServer
import tv.tellyport.phone.PhoneEntryStopReason
import tv.tellyport.phone.PhoneField
import tv.tellyport.phone.PhoneSubmission
import tv.tellyport.phone.PhoneSubmissionException
import tv.tellyport.phone.PhoneSubmissionReply
import tv.tellyport.phone.UploadedConfigFile
import tv.tellyport.phone.WireGuardConfigFile
import tv.tellyport.phone.readProfileBackupFile
import tv.tellyport.phone.readUploadedConfigFiles
import tv.tellyport.phone.writeProfileBackupFile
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

enum class ConnectionCheckState { IDLE, CHECKING, FAILED }

sealed class TellyportDestination {
    data object Dashboard : TellyportDestination()
    data object ConnectionDetails : TellyportDestination()

    /** Settings' tiles, or one of its pages. Back goes to [from], or else up a level. */
    data class Settings(
        val page: SettingsPage? = null,
        val from: TellyportDestination? = null,
        /** The app the Apps page is to show, until it has. */
        val showApp: String? = null,
        /** Whether another app, such as a launcher, opened this page, so Back returns there. */
        val openedFromOutside: Boolean = false
    ) : TellyportDestination()

    data class ProfileEditor(
        val editingProfile: RegionalProfile?,
        val initialCity: WorldCity? = null,
        val returnTo: TellyportDestination = Dashboard,
        /** A WireGuard server the new profile starts with, from a config the phone sent. */
        val initialServer: WireGuardServer? = null,
        /** A Built-in Tailscale exit node the new profile starts with. */
        val initialExitNode: tv.tellyport.vpn.TailscaleExitNode? = null,
        /** A VPN backend the new profile starts with (e.g. Mullvad from Settings → VPN). */
        val initialBackend: VpnBackend? = null
    ) : TellyportDestination()
}

data class TellyportUiState(
    val profiles: List<RegionalProfile> = emptyList(),
    /** The Mullvad device Tellyport signed in as, or null when it isn't signed in. */
    val mullvad: MullvadDevice? = null,
    /** Mullvad's server list as last downloaded, for choosing a city. */
    val mullvadRelays: MullvadRelayList? = null,
    /** True while signing in to or out of Mullvad. */
    val mullvadBusy: Boolean = false,
    /** The NordVPN credentials Tellyport signed in with, or null when it isn't signed in. */
    val nordVpn: tv.tellyport.data.NordVpnAccount? = null,
    /** NordVPN's WireGuard server list as last downloaded, for choosing a city. */
    val nordVpnRelays: tv.tellyport.vpn.NordVpnRelayList? = null,
    /** True while signing in to or out of NordVPN. */
    val nordVpnBusy: Boolean = false,
    /** Whether Android lets Tellyport run its own VPN, for Mullvad, NordVPN, and WireGuard profiles. */
    val builtInVpnAllowed: Boolean = false,
    val activeSession: ActiveVpnSession? = null,
    val autoDisconnectSettings: AutoDisconnectSettings = AutoDisconnectSettings(),
    val verifyEgressCountry: Boolean = true,
    val blockOnFailedCountryCheck: Boolean = true,
    val skipReputationPolicy: tv.tellyport.data.IpSkipPolicy = tv.tellyport.data.IpSkipPolicy.RED,
    val skipStreamingPolicy: tv.tellyport.data.IpSkipPolicy = tv.tellyport.data.IpSkipPolicy.RED,
    val ipApiIsKeyConfigured: Boolean = false,
    val useLocalConnectionInRightCountry: Boolean = true,
    val closeIncompatibleAppsOnSwitch: Boolean = false,
    val requestLocationAfterConnect: Boolean = true,
    val setTimeZoneWithShizuku: Boolean = false,
    /** Whether tapping an app on a profile's card opens it there. */
    val openAppsOnTap: Boolean = true,
    /** What the bar at the top shows about the connection. */
    val statusFields: Set<tv.tellyport.data.StatusField> = tv.tellyport.data.StatusField.DEFAULTS,
    val showExitCountry: Boolean = false,
    val showIpReputation: Boolean = true,
    val showIpStreaming: Boolean = true,
    val showSpeedQuality: Boolean = true,
    val savedSpeedTests: Map<String, tv.tellyport.data.SavedSpeedTest> = emptyMap(),
    val serverRatings: Map<String, tv.tellyport.data.ServerRating> = emptyMap(),
    val defaultNetworkHandle: Long? = null,
    val directTransport: String? = null,
    val useIpv6: Boolean = false,
    val checkForUpdates: Boolean = true,
    val availableUpdate: AvailableAppUpdate? = null,
    /** The user closed the main screen's banner about [availableUpdate]; the dot on Settings stays. */
    val updateBannerDismissed: Boolean = false,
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
    /** Status of the latest on-demand or automatic exit-country lookup. */
    val connectionCheckState: ConnectionCheckState = ConnectionCheckState.IDLE,
    /** The Wi-Fi network's name, shown beside [connection] with no VPN on; null on mobile data. */
    val wifiName: String? = null,
    /** Wi-Fi networks saved on this device, for a profile to use; null without Shizuku. */
    val savedWifiNetworks: List<String>? = null,
    /** The Wi-Fi this device is on, for a profile to use. */
    val currentWifi: String? = null,
    val isLoadingInstalledApps: Boolean = false,
    val activationProgress: ActivationProgress = ActivationProgress.Idle,
    val destination: TellyportDestination = TellyportDestination.Dashboard,
    val bannerMessage: String? = null,
    val phoneEntry: PhoneEntryState = PhoneEntryState.Off,
    /** A backup sent from the phone, waiting for the user to confirm it on the TV. */
    val pendingPhoneBackup: PendingPhoneBackup? = null,
    /** WireGuard configs sent from the phone whose names don't say where they are: pick a city. */
    val receivedPhoneConfigs: List<WireGuardConfigFile> = emptyList(),
    /** True when "Send bug report" fell back to showing a download QR code on the TV. */
    val showBugReportQr: Boolean = false,
    /** True when this build was configured with Firebase Auth + Firestore sync. */
    val cloudSyncAvailable: Boolean = false,
    val cloudSyncUser: tv.tellyport.data.SyncUser? = null,
    val cloudSyncStatus: tv.tellyport.data.SyncStatus = tv.tellyport.data.SyncStatus.Idle,
    /** Whether VPN sign-ins sync too, across the account. */
    val syncVpnSecrets: Boolean = false,
    /** False until the account says yes or no to syncing VPN sign-ins. */
    val vpnSyncAnswered: Boolean = true,
    /** Set when profiles lack VPN configs or sign-ins that another device could sync. */
    val vpnSyncGap: tv.tellyport.data.VpnSyncGap? = null,
    /** Local-only flag set when the user chooses to set up this device without Google sync. */
    val cloudSyncSetupDismissed: Boolean = false,
    /** Friends who share their connection, or have been asked to. */
    val friends: List<tv.tellyport.data.Friend> = emptyList(),
    /** How each friend's connection last did, by friend id. */
    val friendChecks: Map<String, tv.tellyport.data.FriendCheck> = emptyMap(),
    /** Last observed egress network provider for each WireGuard server config, by [tv.tellyport.data.wireGuardConfigKey]. */
    val serverProviders: Map<String, String> = emptyMap()
) {
    val mullvadSignedIn: Boolean get() = mullvad != null
    val nordVpnSignedIn: Boolean get() = nordVpn != null
}

/** The "Send from phone" page's state, as Settings shows it. */
sealed interface PhoneEntryState {
    data object Off : PhoneEntryState
    data object Starting : PhoneEntryState
    data class Running(val url: String, val wifiName: String? = null) : PhoneEntryState
    data object NoNetwork : PhoneEntryState
    data object Failed : PhoneEntryState
}

data class PendingPhoneBackup(
    val rawJson: String,
    val profileCount: Int,
    val fromFile: Boolean = false,
    val deletedWireGuardProfileCount: Int = 0
)

/** How opening an app in its region is going. */
sealed interface Opening {
    data object Working : Opening
    /** The app is open, or something newer has taken over. */
    data object Over : Opening
    data class Failed(
        val message: String,
        /** Offers to open the app all the same, when only flagged servers kept it closed. */
        val openAnyway: tv.tellyport.vpn.OpenAnyway? = null
    ) : Opening
}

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
    /** Whether Android lets Tellyport run its own VPN. Blocking. */
    private val builtInVpnAllowedProvider: () -> Boolean = {
        tv.tellyport.vpn.TellyportTailscaleVpnService.isVpnPermissionGranted(appContext)
    },
    /** Updates the running WireGuard tunnel's recorded name when its server is renamed. */
    private val onRunningServerRenamed: (oldName: String, newName: String, config: String) -> Unit = { _, _, _ -> },
    private val mullvadApi: MullvadApi = tv.tellyport.vpn.HttpMullvadApi(),
    /** Mullvad's server list: the saved one while it's fresh, else downloaded. */
    private val mullvadRelays: suspend (forceRefresh: Boolean) -> MullvadRelayList? = { null },
    private val nordVpnApi: tv.tellyport.vpn.NordVpnApi = tv.tellyport.vpn.HttpNordVpnApi(),
    /** NordVPN's server list: the saved one while it's fresh, else downloaded. */
    private val nordVpnRelays: suspend (forceRefresh: Boolean) -> tv.tellyport.vpn.NordVpnRelayList? = { null },
    /** A new WireGuard key pair, as (private, public) in base64. */
    private val newKeyPair: () -> Pair<String, String> = {
        com.wireguard.crypto.KeyPair().let { it.privateKey.toBase64() to it.publicKey.toBase64() }
    },
    /** Whether [config] is a WireGuard config Tellyport can run. */
    private val isValidConfig: (String) -> Boolean = { tv.tellyport.vpn.isValidWireGuardConfig(it) },
    private val loadInstalledApps: suspend () -> List<InstalledTvApp> = {
        queryInstalledLaunchableApps(appContext)
    },
    private val phoneEntryPlatform: PhoneEntryPlatform = AndroidPhoneEntryPlatform(appContext),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** The default network's handle: a new one means the connection comes out somewhere else. */
    private val defaultNetworkFlow: kotlinx.coroutines.flow.Flow<Long?> = tv.tellyport.vpn.defaultNetworkHandles(appContext),
    /** Looks up where the connection comes out (the exit-country check's service). */
    private val lookUpConnection: suspend () -> VpnExit? = {
        val repLookup = (appContext.applicationContext as? TellyportApplication)?.ipReputationLookup
        HttpEgressCountryLookup(
            reputationLookup = repLookup,
            hasIpv6 = { tv.tellyport.vpn.activeNetworkHasIpv6(appContext) }
        ).fetchEgress()?.let { info ->
            (info.exit ?: VpnExit()).copy(countryCode = info.countryCode)
        }
    },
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
    private val wifiSwitcher: tv.tellyport.vpn.WifiSwitcher =
        tv.tellyport.vpn.AndroidWifiSwitcher(appContext, shizukuForceStopper, ioDispatcher),
    private val takeOpenAppRequest: (OpenAppRequest) -> OpenAppRequest? = OpenAppRequests::take,
    private val cloudSync: tv.tellyport.data.CloudSyncClient = tv.tellyport.data.NoOpCloudSyncClient,
    /**
     * One Mullvad sign-in, sign-out, or cloud-sync registration at a time: two at once could both
     * read the same earlier device and leave one new device on the account, using up one of five.
     */
    private val mullvadAccountLock: Mutex = Mutex(),
    private val readConfigFiles: suspend (List<Uri>) -> List<UploadedConfigFile> = { uris ->
        readUploadedConfigFiles(appContext, uris)
    },
    private val writeBackupFile: suspend (Uri, String) -> Unit = { uri, json ->
        writeProfileBackupFile(appContext, uri, json)
    },
    private val readBackupFile: suspend (Uri) -> String = { uri ->
        readProfileBackupFile(appContext, uri)
    },
    /** Whether [MainActivity] is already resumed; tests default to true, while the activity waits for `onResume`. */
    initiallyResumed: Boolean = true,
    /** Only there to open an app: it looks up neither an update nor where the connection comes out. */
    private val onlyOpensApps: Boolean = false,
    /** On-demand speed test runner against speed.cloudflare.com. */
    private val speedTester: tv.tellyport.vpn.ConnectionSpeedTester = tv.tellyport.vpn.CloudflareSpeedTester()
) : ViewModel() {

    private val _activityResumed = MutableStateFlow(initiallyResumed)
    private val _permissionStatus = MutableStateFlow(permissionStatusProvider())
    private val _shizukuStatus = MutableStateFlow(shizukuStatusProvider())
    private val _installedApps = MutableStateFlow<List<InstalledTvApp>>(emptyList())
    private val _connection = MutableStateFlow<VpnExit?>(null)
    private val _connectionCheckState = MutableStateFlow(ConnectionCheckState.IDLE)
    private val _wifiName = MutableStateFlow<String?>(null)
    private var connectionJob: Job? = null

    private val _speedTestState = MutableStateFlow<tv.tellyport.vpn.SpeedTestState>(tv.tellyport.vpn.SpeedTestState.Idle)
    val speedTestState: StateFlow<tv.tellyport.vpn.SpeedTestState> = _speedTestState
    private var speedTestJob: Job? = null
    private var speedTestSeq: Long = 0L

    private val _opening = MutableStateFlow<Opening>(Opening.Working)
    /** How opening an app in its region is going, for a screen that's there only for that. */
    val opening: StateFlow<Opening> = _opening

    /** The latest app to open. Only used on the main thread. */
    private var openingId = 0

    private val _builtInVpnAllowed = MutableStateFlow(false)
    private val _mullvadBusy = MutableStateFlow(false)
    /** Mullvad sign-ins and sign-outs running or waiting for [mullvadAccountLock]. */
    private var mullvadOperations = 0

    /** Shows Mullvad as busy while [block] runs, until every overlapping one has finished. */
    private suspend fun <T> whileMullvadBusy(block: suspend () -> T): T {
        synchronized(this) {
            mullvadOperations++
            _mullvadBusy.value = true
        }
        try {
            return block()
        } finally {
            synchronized(this) {
                mullvadOperations--
                if (mullvadOperations == 0) _mullvadBusy.value = false
            }
        }
    }

    private val nordVpnAccountLock = kotlinx.coroutines.sync.Mutex()
    private val _nordVpnBusy = MutableStateFlow(false)
    private var nordVpnOperations = 0

    private suspend fun <T> whileNordVpnBusy(block: suspend () -> T): T {
        synchronized(this) {
            nordVpnOperations++
            _nordVpnBusy.value = true
        }
        try {
            return block()
        } finally {
            synchronized(this) {
                nordVpnOperations--
                if (nordVpnOperations == 0) _nordVpnBusy.value = false
            }
        }
    }
    private val _isLoadingInstalledApps = MutableStateFlow(false)
    private val _destination = MutableStateFlow<TellyportDestination>(TellyportDestination.Dashboard)
    private val _bannerMessage = MutableStateFlow<String?>(null)
    private val _phoneEntry = MutableStateFlow<PhoneEntryState>(PhoneEntryState.Off)
    private val _pendingPhoneBackup = MutableStateFlow<PendingPhoneBackup?>(null)
    private val _availableUpdate = MutableStateFlow<AvailableAppUpdate?>(null)
    private val _dismissedUpdateVersionCode = MutableStateFlow<Int?>(null)
    private val _wifiChoices = MutableStateFlow<Pair<List<String>?, String?>>(null to null)
    private val _receivedPhoneConfigs = MutableStateFlow<List<WireGuardConfigFile>>(emptyList())
    /** One batch of configs at a time: two reading the same profiles would both add a server to it. */
    private val phoneConfigProfileLock = Mutex()
    /** One bulk add from exit nodes at a time: two reading the same profiles would add a city twice. */
    private val exitNodeProfilesLock = Mutex()
    private val _showBugReportQr = MutableStateFlow(false)
    @Volatile private var phoneServer: PhoneEntryServer? = null
    /** The latest start of the phone page, so one stopped while starting never replaces the next. */
    private var phoneStart: Any? = null

    /** WireGuard servers sent or uploaded for the profile open in the editor, until it takes them. */
    private val _editorServers = MutableStateFlow<List<WireGuardServer>>(emptyList())
    val editorServers: StateFlow<List<WireGuardServer>> = _editorServers

    /** Feedback from a local config file upload in the open profile editor. */
    private val _editorUploadMessage = MutableStateFlow<String?>(null)
    val editorUploadMessage: StateFlow<String?> = _editorUploadMessage

    /** State of automatic or manual GeoIP location detection inside the open profile editor. */
    private val _editorLocationDetection = MutableStateFlow<EditorLocationDetection>(EditorLocationDetection.Idle)
    val editorLocationDetection: StateFlow<EditorLocationDetection> = _editorLocationDetection
    private var detectLocationJob: Job? = null
    private var detectLocationSeq: Long = 0L

    /** Monotonic token bumped on every entry to or exit from [TellyportDestination.ProfileEditor]. */
    private var editorSessionSeq: Long = 0L

    private fun setDestination(next: TellyportDestination) {
        if (_destination.value is TellyportDestination.ProfileEditor || next is TellyportDestination.ProfileEditor) {
            editorSessionSeq++
            _editorServers.value = emptyList()
            _editorUploadMessage.value = null
            detectLocationJob?.cancel()
            detectLocationJob = null
            _editorLocationDetection.value = EditorLocationDetection.Idle
        }
        _destination.value = next
    }

    /** Shared with Tellyport's other screens. */
    private var activationJob: Job? by coordinator::chosenSwitch
    private var activatingProfileId: String? = null
    private var installedAppsLoadJob: Job? = null
    private var installedAppsLoadSeq: Long = 0L
    private var updateCheckJob: Job? = null

    private val _defaultNetworkHandle = MutableStateFlow<Long?>(null)
    private val _directTransport = MutableStateFlow<String?>(null)

    private val runtimeFlows = combine(
        combine(
            profileRepository.store,
            _wifiChoices,
            combine(_defaultNetworkHandle, _directTransport) { handle, transport -> handle to transport }
        ) { store, wifi, networkInfo ->
            Triple(store, wifi, networkInfo)
        },
        mockLocationStatusFlow,
        vpnStateFlow,
        _permissionStatus,
        coordinator.progress
    ) { (store, wifiChoices, networkInfo), mockStatus, vpnState, perms, progress ->
        val (defaultHandle, directTransport) = networkInfo
        TellyportUiState(
            profiles = store.profiles,
            mullvad = store.mullvad,
            mullvadRelays = store.mullvadRelays,
            nordVpn = store.nordVpn,
            nordVpnRelays = store.nordVpnRelays,
            activeSession = store.activeSession,
            autoDisconnectSettings = store.autoDisconnectSettings,
            verifyEgressCountry = store.verifyEgressCountry,
            blockOnFailedCountryCheck = store.blockOnFailedCountryCheck,
            skipReputationPolicy = store.skipReputationPolicy,
            skipStreamingPolicy = store.skipStreamingPolicy,
            ipApiIsKeyConfigured = !store.ipApiIsKey.isNullOrBlank(),
            useLocalConnectionInRightCountry = store.useLocalConnectionInRightCountry,
            closeIncompatibleAppsOnSwitch = store.closeIncompatibleAppsOnSwitch,
            requestLocationAfterConnect = store.requestLocationAfterConnect,
            setTimeZoneWithShizuku = store.setTimeZoneWithShizuku,
            openAppsOnTap = store.openAppsOnTap,
            statusFields = store.statusFields,
            showExitCountry = store.showExitCountry,
            showIpReputation = store.showIpReputation,
            showIpStreaming = store.showIpStreaming,
            showSpeedQuality = store.showSpeedQuality,
            savedSpeedTests = store.savedSpeedTests,
            serverRatings = store.serverRatings,
            defaultNetworkHandle = defaultHandle,
            directTransport = directTransport,
            useIpv6 = store.useIpv6,
            checkForUpdates = store.checkForUpdates,
            bootRecoveryDiagnostics = store.bootRecoveryDiagnostics,
            mockLocationStatus = mockStatus,
            vpnState = vpnState,
            permissionStatus = perms,
            activationProgress = progress,
            savedWifiNetworks = wifiChoices.first,
            currentWifi = wifiChoices.second,
            cloudSyncAvailable = cloudSync.available,
            syncVpnSecrets = store.syncVpnSecrets,
            vpnSyncAnswered = store.vpnSyncAnswered,
            vpnSyncGap = tv.tellyport.data.VpnSyncGap.of(store),
            cloudSyncSetupDismissed = store.cloudSyncSetupDismissed,
            friends = store.friends,
            friendChecks = store.friendChecks,
            serverProviders = store.serverProviders
        )
    }

    /** The newer version, and whether its banner was dismissed. */
    private val updateFlow = combine(
        _availableUpdate,
        _dismissedUpdateVersionCode
    ) { update, dismissedCode ->
        update to (update != null && update.latestVersionCode == dismissedCode)
    }

    private val phoneUiFlow = combine(
        _phoneEntry,
        _pendingPhoneBackup,
        _receivedPhoneConfigs,
        combine(_builtInVpnAllowed, _mullvadBusy, _nordVpnBusy) { allowed, mullvadBusy, nordBusy ->
            Triple(allowed, mullvadBusy, nordBusy)
        },
        combine(_showBugReportQr, cloudSync.user, cloudSync.status) { showReportQr, syncUser, syncStatus ->
            Triple(showReportQr, syncUser, syncStatus)
        }
    ) { phone, pending, configs, builtIn, qrAndSync ->
        PhoneUiState(
            phoneEntry = phone,
            pendingPhoneBackup = pending,
            receivedPhoneConfigs = configs,
            builtInVpnAllowed = builtIn.first,
            mullvadBusy = builtIn.second,
            nordVpnBusy = builtIn.third,
            showBugReportQr = qrAndSync.first,
            cloudSyncUser = qrAndSync.second,
            cloudSyncStatus = qrAndSync.third
        )
    }

    val uiState: StateFlow<TellyportUiState> = combine(
        runtimeFlows,
        combine(_shizukuStatus, embeddedTailscaleBackend.status) { shizuku, embeddedTs ->
            shizuku to embeddedTs
        },
        combine(_installedApps, _isLoadingInstalledApps) { apps, loading -> apps to loading },
        combine(
            AccessibilityServiceState.isConnected,
            updateFlow,
            combine(_connection, _wifiName, _connectionCheckState) { c, w, s -> Triple(c, w, s) }
        ) { bound, update, connection ->
            Triple(bound, update, connection)
        },
        combine(_destination, _bannerMessage, phoneUiFlow) { dest, banner, phoneUi ->
            NavAndPhone(dest, banner, phoneUi)
        }
    ) { base, shizukuAndEmbeddedTs, appsAndLoading, accessibilityAndUpdate, navAndBanner ->
        val accessibilityBound = AccessibilityServiceState.isSupported && accessibilityAndUpdate.first
        val (update, updateDismissed) = accessibilityAndUpdate.second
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
            availableUpdate = update.takeIf { base.checkForUpdates },
            updateBannerDismissed = updateDismissed,
            connection = if (base.verifyEgressCountry) accessibilityAndUpdate.third.first else null,
            wifiName = if (base.verifyEgressCountry) accessibilityAndUpdate.third.second else null,
            connectionCheckState = if (base.verifyEgressCountry) accessibilityAndUpdate.third.third else ConnectionCheckState.IDLE,
            destination = navAndBanner.destination,
            bannerMessage = navAndBanner.banner,
            phoneEntry = navAndBanner.phone.phoneEntry,
            pendingPhoneBackup = navAndBanner.phone.pendingPhoneBackup,
            receivedPhoneConfigs = navAndBanner.phone.receivedPhoneConfigs,
            builtInVpnAllowed = navAndBanner.phone.builtInVpnAllowed,
            mullvadBusy = navAndBanner.phone.mullvadBusy,
            nordVpnBusy = navAndBanner.phone.nordVpnBusy,
            showBugReportQr = navAndBanner.phone.showBugReportQr,
            cloudSyncUser = navAndBanner.phone.cloudSyncUser,
            cloudSyncStatus = navAndBanner.phone.cloudSyncStatus
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = TellyportUiState(
            permissionStatus = _permissionStatus.value,
            shizukuStatus = _shizukuStatus.value,
            embeddedTailscaleStatus = embeddedTailscaleBackend.status.value,
            cloudSyncAvailable = cloudSync.available,
            cloudSyncUser = cloudSync.user.value,
            cloudSyncStatus = cloudSync.status.value
        )
    )

    init {
        viewModelScope.launch {
            // Wait until the screen is resumed before acting on a shortcut or launcher hand-off:
            // when the profile is already active, launching the target app while MainActivity is
            // still coming to the front lets MainActivity resume over it (or hits background launch limits).
            combine(openAppRequests, _activityResumed) { request, resumed ->
                request.takeIf { resumed }
            }.collect { request ->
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
                .collect { (_, defaultNetwork) ->
                    _defaultNetworkHandle.value = defaultNetwork
                    _directTransport.value = withContext(ioDispatcher) {
                        tv.tellyport.vpn.currentDirectNetworkTransport(appContext)
                    }
                    cancelSpeedTest(clearDone = true)
                    vpnNetworkMonitor.refreshState()
                    refreshConnection(forget = true)
                }
        }
        viewModelScope.launch {
            profileRepository.ensureSeeded()
            if (!onlyOpensApps && profileRepository.getCheckForUpdatesSnapshot()) {
                runUpdateCheck(showUpToDateBanner = false)
            }
        }
    }

    fun refreshDiagnostics() {
        _permissionStatus.value = permissionStatusProvider()
        _shizukuStatus.value = shizukuStatusProvider()
        vpnNetworkMonitor.refreshState()
        embeddedTailscaleBackend.refreshVpnPermission()
        refreshBuiltInVpnAllowed()
    }

    private fun refreshBuiltInVpnAllowed() {
        viewModelScope.launch {
            _builtInVpnAllowed.value = withContext(ioDispatcher) { builtInVpnAllowedProvider() }
        }
    }

    /**
     * Signs in to Mullvad with [accountNumber]: makes a key on this device and adds it to the
     * account, which sends Mullvad the number and the public key. Replaces an earlier sign-in,
     * removing its device so it doesn't keep one of the account's five.
     */
    fun signInMullvad(accountNumber: String) {
        val account = normalizeMullvadAccount(accountNumber)
        if (account == null) {
            _bannerMessage.value = appContext.getString(R.string.msg_mullvad_bad_number)
            return
        }
        if (_mullvadBusy.value) return
        // An older message would otherwise read as this sign-in's answer until it comes.
        _bannerMessage.value = null
        viewModelScope.launch {
            _bannerMessage.value = whileMullvadBusy { mullvadSignIn(account) }
        }
    }

    /** Signs in, returning what to tell the person. */
    private suspend fun mullvadSignIn(account: String): String = mullvadAccountLock.withLock {
        val (privateKey, publicKey) = withContext(ioDispatcher) { newKeyPair() }
        when (val result = mullvadApi.addDevice(account, publicKey, privateKey)) {
            is MullvadSignIn.Done -> {
                val previous = profileRepository.getMullvadSnapshot()?.takeIf { it.deviceId != result.device.deviceId }
                if (previous != null) {
                    // Signing in again from the phone can happen while a Mullvad profile is on.
                    stopUsingMullvadDevice(previous)
                }
                // Save the new device before removing the old one, so a switch started meanwhile uses it.
                profileRepository.setMullvad(result.device)
                if (previous != null && !mullvadApi.removeDevice(previous)) {
                    TellyportLog.warning("ui: Couldn't remove the earlier Mullvad device")
                }
                TellyportLog.event("ui: Signed in to Mullvad")
                mullvadRelays(false)
                appContext.getString(R.string.msg_mullvad_signed_in, result.device.deviceName)
            }
            is MullvadSignIn.Failed -> {
                TellyportLog.warning("ui: Mullvad sign-in failed: %s", safe(result.error.name))
                when (result.error) {
                    MullvadSignInError.INVALID_ACCOUNT -> appContext.getString(R.string.msg_mullvad_no_account)
                    MullvadSignInError.TOO_MANY_DEVICES -> appContext.getString(R.string.msg_mullvad_too_many_devices)
                    MullvadSignInError.UNAVAILABLE -> appContext.getString(R.string.msg_mullvad_unavailable)
                }
            }
        }
    }

    /** Signs out of Mullvad, removing this device from the account so it frees one of the five. */
    fun signOutMullvad() {
        if (_mullvadBusy.value) return
        viewModelScope.launch {
            whileMullvadBusy { mullvadAccountLock.withLock { signOutMullvadLocked() } }
        }
    }

    /**
     * A profile on Mullvad stops working once [device] is removed, so turn it off first: one
     * that's on, one still connecting, or a tunnel left up after a country-check warning.
     */
    private suspend fun stopUsingMullvadDevice(device: MullvadDevice) {
        val session = profileRepository.getActiveSessionSnapshot()
        val connectingId = (coordinator.progress.value as? ActivationProgress.InProgress)?.profileId
        val connectingMullvad = connectingId != null &&
            profileRepository.getProfilesSnapshot().any { it.id == connectingId && it.vpnBackend == VpnBackend.MULLVAD }
        val mullvadTunnelUp = coordinator.builtInRunningConfig?.contains(device.privateKey) == true
        if (session?.vpnBackend == VpnBackend.MULLVAD || connectingMullvad || mullvadTunnelUp) {
            TellyportLog.event("ui: Turning off Mullvad before its device is removed")
            activationJob?.cancelAndJoin()
            coordinator.deactivateAll()
        }
    }

    private suspend fun signOutMullvadLocked() {
        val device = profileRepository.getMullvadSnapshot() ?: return
        stopUsingMullvadDevice(device)
        // Forget the device here first, so a switch started while Mullvad removes it can't use it.
        profileRepository.setMullvad(null)
        val removed = mullvadApi.removeDevice(device)
        TellyportLog.event("ui: Signed out of Mullvad; device removed: %s", safe(removed))
        _bannerMessage.value = if (removed) {
            appContext.getString(R.string.msg_mullvad_signed_out)
        } else {
            appContext.getString(R.string.msg_mullvad_signed_out_device_kept, device.deviceName)
        }
    }

    /** Downloads Mullvad's server list again, as the editor does when it opens a Mullvad profile. */
    fun refreshMullvadRelays(force: Boolean = false) {
        viewModelScope.launch {
            if (mullvadRelays(force) == null) _bannerMessage.value = appContext.getString(R.string.msg_mullvad_unavailable)
        }
    }

    /**
     * Signs in to NordVPN with an Access Token: fetches the account's NordLynx WireGuard private
     * key from NordVPN, discards the token, and downloads NordVPN's WireGuard server list.
     */
    fun signInNordVpn(rawToken: String) {
        val token = tv.tellyport.vpn.normalizeNordVpnToken(rawToken)
        if (token == null) {
            _bannerMessage.value = appContext.getString(R.string.msg_nordvpn_bad_token)
            return
        }
        if (_nordVpnBusy.value) return
        _bannerMessage.value = null
        viewModelScope.launch {
            _bannerMessage.value = whileNordVpnBusy { nordVpnSignIn(token) }
        }
    }

    private suspend fun nordVpnSignIn(token: String): String = nordVpnAccountLock.withLock {
        when (val result = nordVpnApi.fetchCredentials(token)) {
            is tv.tellyport.vpn.NordVpnSignIn.Done -> {
                val existing = profileRepository.getNordVpnSnapshot()
                val previous = existing?.takeIf { it.privateKey != result.account.privateKey }
                if (previous != null) {
                    stopUsingNordVpnAccount(previous)
                }
                val accountToSave = if (
                    result.dedicatedDiscoveryFailed &&
                    existing != null &&
                    existing.privateKey == result.account.privateKey
                ) {
                    result.account.copy(dedicatedServerIds = existing.dedicatedServerIds)
                } else {
                    result.account
                }
                profileRepository.setNordVpn(accountToSave)
                TellyportLog.event("ui: Signed in to NordVPN")
                nordVpnRelays(true)
                if (result.dedicatedDiscoveryFailed) {
                    appContext.getString(R.string.msg_nordvpn_signed_in_no_dedicated)
                } else {
                    appContext.getString(R.string.msg_nordvpn_signed_in)
                }
            }
            is tv.tellyport.vpn.NordVpnSignIn.Failed -> {
                TellyportLog.warning("ui: NordVPN sign-in failed: %s", safe(result.error.name))
                when (result.error) {
                    tv.tellyport.vpn.NordVpnSignInError.INVALID_TOKEN -> appContext.getString(R.string.msg_nordvpn_invalid_token)
                    tv.tellyport.vpn.NordVpnSignInError.UNAVAILABLE -> appContext.getString(R.string.msg_nordvpn_unavailable)
                }
            }
        }
    }

    private suspend fun stopUsingNordVpnAccount(account: tv.tellyport.data.NordVpnAccount) {
        val session = profileRepository.getActiveSessionSnapshot()
        val connectingId = (coordinator.progress.value as? ActivationProgress.InProgress)?.profileId
        val connectingNord = connectingId != null &&
            profileRepository.getProfilesSnapshot().any { it.id == connectingId && it.vpnBackend == VpnBackend.NORDVPN }
        val nordTunnelUp = coordinator.builtInRunningConfig?.contains(account.privateKey) == true
        if (session?.vpnBackend == VpnBackend.NORDVPN || connectingNord || nordTunnelUp) {
            TellyportLog.event("ui: Turning off NordVPN before changing credentials")
            activationJob?.cancelAndJoin()
            coordinator.deactivateAll()
        }
    }

    /** Signs out of NordVPN, stopping any active NordVPN tunnel first and forgetting the key. */
    fun signOutNordVpn() {
        if (_nordVpnBusy.value) return
        viewModelScope.launch {
            whileNordVpnBusy {
                nordVpnAccountLock.withLock {
                    val account = profileRepository.getNordVpnSnapshot() ?: return@withLock
                    stopUsingNordVpnAccount(account)
                    profileRepository.setNordVpn(null)
                    TellyportLog.event("ui: Signed out of NordVPN")
                    _bannerMessage.value = appContext.getString(R.string.msg_nordvpn_signed_out)
                }
            }
        }
    }

    /** Downloads NordVPN's server list again, as the editor does when it opens a NordVPN profile. */
    fun refreshNordVpnRelays(force: Boolean = false) {
        viewModelScope.launch {
            if (nordVpnRelays(force) == null) _bannerMessage.value = appContext.getString(R.string.msg_nordvpn_unavailable)
        }
    }

    fun onVpnPermissionResult(granted: Boolean) {
        embeddedTailscaleBackend.refreshVpnPermission()
        refreshBuiltInVpnAllowed()
        _bannerMessage.value = if (granted) {
            appContext.getString(R.string.msg_vpn_permission_granted)
        } else {
            appContext.getString(R.string.msg_vpn_permission_needed)
        }
    }

    /** Back in Tellyport: what changed while it was away shows without a refresh button. */
    fun onAppResumed() {
        refreshDiagnostics()
        refreshConnection(forget = false)
        // An app installed or removed while Tellyport was away shows its icon, or its letters.
        refreshInstalledApps()
        _activityResumed.value = true
    }

    /** Leaving Tellyport: pause shortcut and launcher hand-offs until MainActivity is resumed again. */
    fun onAppPaused() {
        _activityResumed.value = false
    }

    /**
     * Asks where the connection comes out, when the exit-country check is on. [forget] drops the
     * last answer first, for a network change: an old address is never shown as the current one.
     */
    private fun refreshConnection(forget: Boolean, updateActiveSession: Boolean = false) {
        if (onlyOpensApps) return
        if (forget) {
            _connection.value = null
            _wifiName.value = null
        }
        connectionJob?.cancel()
        connectionJob = viewModelScope.launch {
            if (!profileRepository.getVerifyEgressCountrySnapshot()) {
                _connection.value = null
                _wifiName.value = null
                _connectionCheckState.value = ConnectionCheckState.IDLE
                return@launch
            }
            _connectionCheckState.value = ConnectionCheckState.CHECKING
            val sessionBefore = if (updateActiveSession) profileRepository.getActiveSessionSnapshot() else null
            // Kept on the device and never logged, like the answer below.
            _wifiName.value = withContext(ioDispatcher) { phoneEntryPlatform.wifiName() }
            val directHandleBefore = if (!vpnStateFlow.value.isConnected) {
                tv.tellyport.vpn.currentDirectNetworkHandle(appContext)
            } else {
                null
            }
            // The lookup logs its own failures, without the answer; none leaves the last one.
            val found = withContext(ioDispatcher) { lookUpConnection() }
            if (directHandleBefore != null &&
                !vpnStateFlow.value.isConnected &&
                tv.tellyport.vpn.currentDirectNetworkHandle(appContext) == directHandleBefore &&
                profileRepository.getSwitchedWifiSnapshot() == null
            ) {
                found?.let { coordinator.rememberDirectCountry(directHandleBefore, it) }
            }
            if (found != null && sessionBefore != null) {
                profileRepository.updateActiveSessionExitIfMatches(
                    profileId = sessionBefore.profileId,
                    tunnelName = sessionBefore.tunnelName,
                    networkHandle = sessionBefore.networkHandle,
                    exit = found
                )
            }
            _connection.value = found ?: _connection.value.takeUnless { forget }
            if (directHandleBefore != null &&
                found != null &&
                !vpnStateFlow.value.isConnected &&
                withContext(ioDispatcher) { tv.tellyport.vpn.currentDirectNetworkHandle(appContext) } == directHandleBefore
            ) {
                val snapshot = uiState.value
                val transport = snapshot.directTransport?.takeIf { it.isNotBlank() } ?: "other"
                val fallbackKey = "direct:$transport:net:$directHandleBefore"
                val resolvedKey = speedTestKeyFor(snapshot.copy(connection = found))
                if (resolvedKey != fallbackKey && fallbackKey in snapshot.savedSpeedTests) {
                    profileRepository.migrateSpeedTest(fallbackKey, resolvedKey)
                }
            }
            _connectionCheckState.value = if (found != null) ConnectionCheckState.IDLE else ConnectionCheckState.FAILED
        }
    }

    fun refreshInstalledApps() {
        refreshInstalledAppsAsync()
    }

    /** Opens Settings, or one of its [page]s; Back from it goes to [from], or else up a level. */
    fun openSettings(page: SettingsPage? = null, from: TellyportDestination? = null) {
        _bannerMessage.value = null
        refreshDiagnostics()
        if (page == SettingsPage.APPS) refreshInstalledApps()
        if (page == SettingsPage.FRIENDS && _friendTest.value is FriendTest.Done) _friendTest.value = FriendTest.Idle
        setDestination(TellyportDestination.Settings(page, from))
    }

    /** Opens the Apps page for a launcher, at [packageName] if it named one; Back returns to it. */
    fun openAppSettings(packageName: String?) {
        openSettings(SettingsPage.APPS)
        setDestination(TellyportDestination.Settings(SettingsPage.APPS, showApp = packageName, openedFromOutside = true))
    }

    /** The Apps page has shown the app it was opened at, or there's no such app. */
    fun shownApp() {
        val current = _destination.value as? TellyportDestination.Settings ?: return
        if (current.showApp != null) setDestination(current.copy(showApp = null))
    }

    /** The Wi-Fi networks the editor offers. Kept on the device and never logged. */
    private fun refreshWifiChoices() {
        viewModelScope.launch { _wifiChoices.value = wifiSwitcher.savedNetworks() to wifiSwitcher.state().name }
    }

    fun openCreateProfile(
        returnTo: TellyportDestination = TellyportDestination.Dashboard,
        initialCity: WorldCity? = null,
        initialServer: WireGuardServer? = null,
        initialExitNode: tv.tellyport.vpn.TailscaleExitNode? = null,
        initialBackend: VpnBackend? = null
    ) {
        refreshInstalledAppsAsync()
        refreshWifiChoices()
        setDestination(
            TellyportDestination.ProfileEditor(
                editingProfile = null,
                initialCity = initialCity,
                returnTo = returnTo,
                initialServer = initialServer,
                initialExitNode = initialExitNode,
                initialBackend = initialBackend
            )
        )
    }

    /** A new Mullvad profile, returning to the VPN settings page. */
    fun openCreateMullvadProfile() {
        openCreateProfile(
            returnTo = TellyportDestination.Settings(SettingsPage.VPN),
            initialBackend = VpnBackend.MULLVAD
        )
    }

    /** A new NordVPN profile, returning to the VPN settings page. */
    fun openCreateNordVpnProfile() {
        openCreateProfile(
            returnTo = TellyportDestination.Settings(SettingsPage.VPN),
            initialBackend = VpnBackend.NORDVPN
        )
    }

    /** A new profile for [node], in its city when Tailscale knows it, returning to the VPN settings. */
    fun openCreateProfileForExitNode(node: tv.tellyport.vpn.TailscaleExitNode) {
        viewModelScope.launch {
            val city = withContext(ioDispatcher) { tv.tellyport.data.ExitNodeProfiles.cityFor(node) }
            openCreateProfile(
                returnTo = TellyportDestination.Settings(SettingsPage.VPN),
                initialCity = city,
                initialExitNode = node
            )
        }
    }

    /** Saves a profile for each exit node whose place Tailscale knows and no profile uses yet. */
    fun addProfilesForExitNodes() {
        viewModelScope.launch {
            val profiles = exitNodeProfilesLock.withLock {
                val nodes = embeddedTailscaleBackend.status.value.exitNodes
                val existing = profileRepository.profiles.first()
                withContext(ioDispatcher) { tv.tellyport.data.ExitNodeProfiles.profilesFor(nodes, existing) }
                    .onEach { profileRepository.upsertProfile(it) }
            }
            TellyportLog.event("tailscale: Added or filled in %s profiles from exit nodes", profiles.size)
            _bannerMessage.value = appContext.resources.getQuantityString(
                R.plurals.msg_added_exit_node_profiles, profiles.size, profiles.size
            )
        }
    }

    fun openEditProfile(
        profile: RegionalProfile,
        returnTo: TellyportDestination = TellyportDestination.Dashboard
    ) {
        refreshInstalledAppsAsync()
        refreshWifiChoices()
        setDestination(
            TellyportDestination.ProfileEditor(
                editingProfile = profile,
                returnTo = returnTo
            )
        )
    }

    fun openConnectionDetails() {
        _bannerMessage.value = null
        refreshDiagnostics()
        setDestination(TellyportDestination.ConnectionDetails)
    }

    fun recheckConnection() {
        refreshDiagnostics()
        refreshConnection(forget = true, updateActiveSession = true)
    }

    fun startSpeedTest() {
        speedTestJob?.cancel()
        val runId = ++speedTestSeq
        _speedTestState.value = tv.tellyport.vpn.SpeedTestState.Running(
            tv.tellyport.vpn.SpeedTestProgress(tv.tellyport.vpn.SpeedTestStage.LATENCY)
        )
        speedTestJob = viewModelScope.launch {
            try {
                val result = speedTester.run { progress ->
                    if (speedTestSeq == runId) {
                        _speedTestState.value = tv.tellyport.vpn.SpeedTestState.Running(progress)
                    }
                }
                if (speedTestSeq != runId) return@launch
                val saveKey = speedTestKeyFor(uiState.value)
                profileRepository.saveSpeedTest(
                    saveKey,
                    tv.tellyport.data.SavedSpeedTest(
                        downloadMbps = result.downloadMbps,
                        uploadMbps = result.uploadMbps,
                        latencyMs = result.latencyMs,
                        jitterMs = result.jitterMs,
                        testedAtEpochMs = System.currentTimeMillis()
                    )
                )
                if (speedTestSeq == runId) {
                    _speedTestState.value = tv.tellyport.vpn.SpeedTestState.Done(result)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (ex: Exception) {
                if (speedTestSeq != runId) return@launch
                TellyportLog.failure(ex, "speedtest: speed test failed")
                _speedTestState.value = tv.tellyport.vpn.SpeedTestState.Failed(
                    appContext.getString(R.string.speed_test_failed)
                )
            }
        }
    }

    fun cancelSpeedTest(clearDone: Boolean = false) {
        speedTestSeq++
        speedTestJob?.cancel()
        speedTestJob = null
        if (clearDone || _speedTestState.value is tv.tellyport.vpn.SpeedTestState.Running) {
            _speedTestState.value = tv.tellyport.vpn.SpeedTestState.Idle
        }
    }

    fun navigateBack() {
        when (val current = _destination.value) {
            is TellyportDestination.ProfileEditor -> {
                if (current.returnTo != TellyportDestination.Dashboard) {
                    setDestination(current.returnTo)
                } else {
                    navigateToDashboard()
                }
            }
            is TellyportDestination.Settings -> {
                val up = current.from
                    ?: if (current.page == null) TellyportDestination.Dashboard else TellyportDestination.Settings()
                if (up == TellyportDestination.Dashboard) navigateToDashboard() else setDestination(up)
            }
            TellyportDestination.ConnectionDetails -> {
                cancelSpeedTest()
                navigateToDashboard()
            }
            TellyportDestination.Dashboard -> Unit
        }
    }

    fun navigateToDashboard() {
        refreshDiagnostics()
        setDestination(TellyportDestination.Dashboard)
    }

    fun dismissBannerMessage() {
        _bannerMessage.value = null
    }

    fun assignAppToProfile(
        packageName: String,
        appLabel: String,
        targetProfileId: String?
    ) {
        viewModelScope.launch {
            val displayLabel = appLabel.trim().ifEmpty { packageName }
            if (targetProfileId == null) {
                val updated = profileRepository.assignPackageToProfile(packageName, null)
                if (!updated) {
                    _bannerMessage.value = appContext.getString(R.string.msg_app_profile_failed, appLabel)
                    return@launch
                }
                _bannerMessage.value = appContext.getString(R.string.msg_app_dont_switch, displayLabel)
                return@launch
            }
            val added = profileRepository.togglePackageInProfile(packageName, targetProfileId)
            if (added == null) {
                _bannerMessage.value = appContext.getString(R.string.msg_app_profile_failed, appLabel)
                return@launch
            }
            val profiles = profileRepository.getProfilesSnapshot()
            val profile = profiles.firstOrNull { it.id == targetProfileId }
            val remaining = ProfileRepository.findProfilesForPackage(profiles, packageName)
            _bannerMessage.value = when {
                added && profile != null ->
                    "$displayLabel → ${profile.name} (${profile.regionCode} • ${profile.vpnBackend.displayName})"
                !added && remaining.isEmpty() ->
                    appContext.getString(R.string.msg_app_dont_switch, displayLabel)
                else ->
                    appContext.getString(R.string.msg_app_profile_changed, displayLabel)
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
        viewModelScope.launch {
            // A Mullvad or NordVPN profile's city is the one nearest its place, from that provider's
            // list, which Tellyport asks for only once signed in.
            val relays = if (backend == VpnBackend.MULLVAD && state.mullvadSignedIn) mullvadRelays(false) else null
            val nordRelays = if (backend == VpnBackend.NORDVPN && state.nordVpnSignedIn) nordVpnRelays(false) else null
            val updated = withFirstVpn(state.profiles, backend, exitNodes, relays, nordRelays)
            try {
                updated.forEach { profileRepository.upsertProfile(it) }
                val missing = when (backend) {
                    VpnBackend.TAILSCALE_EMBEDDED, VpnBackend.SOCKS_WRAPPER -> updated.count { it.tunnelName.isNullOrBlank() }
                    VpnBackend.MULLVAD -> updated.count { it.mullvadLocation == null }
                    VpnBackend.NORDVPN -> updated.count { it.nordVpnLocation == null }
                    else -> 0
                }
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
            // Android gives the Wi-Fi's name only to apps allowed the location.
            profile.vpnBackend == VpnBackend.WIFI && !perms.hasFineLocationPermission ->
                appContext.getString(R.string.msg_allow_location_first)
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
    fun openApp(profile: RegionalProfile, packageName: String, linkUri: String? = null, allowFlagged: Boolean = false) {
        val id = startOpening()
        if (!vpnController.isAppInstalled(packageName)) {
            TellyportLog.event("ui: %s not installed; opening Play Store", safe(packageName))
            finishOpening(id, openPlayStore(packageName))
            return
        }
        val previousJob = activationJob
        activatingProfileId = profile.id
        activationJob = viewModelScope.launch {
            previousJob?.cancelAndJoin()
            _bannerMessage.value = null
            try {
                TellyportLog.event("ui: Opening %s in %s", safe(packageName), safe(profile.id))
                if (coordinator.isProfileCurrentlySatisfied(profile, allowLocalBypass = true)) {
                    if (vpnController.launchApp(packageName, linkUri = linkUri)) {
                        coordinator.noteAppOpened(packageName)
                        finishOpening(id, opened = true)
                    } else {
                        finishOpening(id, openPlayStore(packageName))
                    }
                } else {
                    val mayBypass = coordinator.willAttemptLocalBypass(profile)
                    if (!mayBypass && !canActivate(profile)) {
                        finishOpening(id, opened = false)
                        return@launch
                    }
                    withContext(ioDispatcher) { forceStopApp(packageName) }
                    val result = coordinator.activate(
                        profile,
                        targetPackageOverride = packageName,
                        clearTaskOnLaunch = true,
                        targetLinkUri = linkUri,
                        allowLocalBypass = true,
                        allowFlagged = allowFlagged,
                        onBeforeVpnActivation = { canActivate(profile) },
                    )
                    val warning = result as? ActivationProgress.Warning
                    finishOpening(id, result is ActivationProgress.Active, warning?.message, warning?.openAnyway)
                }
            } finally {
                // Another switch, from a tile or auto-switch say, stopped this one.
                if (id == openingId) _opening.compareAndSet(Opening.Working, Opening.Over)
                if (activatingProfileId == profile.id) {
                    activatingProfileId = null
                }
            }
        }
    }

    /** Numbers each app to open, so one that ends after a newer one has begun says nothing about it. */
    private fun startOpening(): Int {
        _opening.value = Opening.Working
        return ++openingId
    }

    /** The app numbered [id] is [opened], or else why not: [reason], or what the banner says. */
    private fun finishOpening(
        id: Int,
        opened: Boolean,
        reason: String? = null,
        openAnyway: tv.tellyport.vpn.OpenAnyway? = null
    ) {
        if (id != openingId) return
        val problem = reason ?: _bannerMessage.value
        // With nothing to say, another switch has taken over.
        _opening.value = if (opened || problem.isNullOrBlank()) Opening.Over else Opening.Failed(problem, openAnyway)
    }

    /** Opens the app that only flagged servers kept closed, on the server that connects. */
    fun openAnyway(app: tv.tellyport.vpn.OpenAnyway) {
        val id = startOpening()
        viewModelScope.launch {
            val profile = profileRepository.getProfilesSnapshot().firstOrNull { it.id == app.profileId }
            // Something newer was chosen meanwhile.
            if (id != openingId) return@launch
            if (profile == null) {
                TellyportLog.event("ui: Open anyway: its profile is gone")
                _bannerMessage.value = appContext.getString(R.string.msg_profile_gone)
                finishOpening(id, opened = false)
                return@launch
            }
            TellyportLog.event("ui: Opening %s anyway", safe(app.packageName))
            openApp(profile, app.packageName, app.linkUri, allowFlagged = true)
        }
    }

    /** Shows why auto-switch didn't open an app, when it can be opened anyway. */
    fun showOpenAnyway() {
        val id = startOpening()
        val warning = coordinator.progress.value as? ActivationProgress.Warning
        // With nothing to offer, another switch has taken over.
        if (warning?.openAnyway == null) finishOpening(id, opened = true)
        else finishOpening(id, opened = false, reason = warning.message, openAnyway = warning.openAnyway)
    }

    /** Stops opening an app part way and turns its region off, in [scope], as this may be going away. */
    fun cancelOpening(scope: CoroutineScope) {
        TellyportLog.event("ui: Cancelled opening an app")
        openingId++
        val pendingJob = activationJob
        activationJob = null
        activatingProfileId = null
        pendingJob?.cancel()
        coordinator.turnOffCancelled(pendingJob, scope)
    }

    /**
     * Marks a single built-in VPN server as GOOD, BAD, or clears its rating (null).
     * When marking BAD on an active profile with spare servers, immediately switches away.
     */
    fun setServerRating(
        serverKey: String,
        rating: tv.tellyport.data.ServerRating?,
        switchToAnotherServerProfile: RegionalProfile? = null
    ) {
        viewModelScope.launch {
            profileRepository.setServerRating(serverKey, rating)
            if (rating == tv.tellyport.data.ServerRating.BAD && switchToAnotherServerProfile != null) {
                tryAnotherServer(switchToAnotherServerProfile)
            }
        }
    }

    fun clearAllServerRatings() {
        viewModelScope.launch {
            profileRepository.clearAllServerRatings()
        }
    }

    /**
     * Moves [profile] to a server it hasn't been on yet and reopens the app that was playing: a
     * streaming app doesn't tell Tellyport when it blocks a server, so the user does.
     */
    fun tryAnotherServer(profile: RegionalProfile) {
        if (!canActivate(profile)) return

        val previousJob = activationJob
        activatingProfileId = profile.id
        activationJob = viewModelScope.launch {
            previousJob?.cancelAndJoin()
            _bannerMessage.value = null
            try {
                val installed = _installedApps.value.mapTo(mutableSetOf()) { it.packageName }
                val app = coordinator.lastOpenedApp
                    // A launcher can open an app in a profile that doesn't have it.
                    ?.takeIf { it in profile.mappedPackages || it in coordinator.appsOnCurrentConnection }
                    // Not known after a restart: only a profile's one app is sure to be the one.
                    ?: ProfilePresets.forDevice(profile.mappedPackages.filter { it.isNotBlank() }) { it in installed }
                        .singleOrNull { it in installed }
                val ratings = profileRepository.getServerRatingsSnapshot()
                val currentState = uiState.value
                val hasSpare = if (currentState.activeSession?.profileId == profile.id) {
                    profileWithSpareServers(currentState.copy(serverRatings = ratings)) != null
                } else {
                    true
                }
                TellyportLog.event("ui: Trying another server, reopening an app: %s", safe(app != null && hasSpare))
                // Closed first, so it doesn't keep what it was told on the server that's blocked,
                // but only if there is actually another server to switch to.
                if (app != null && hasSpare) withContext(ioDispatcher) { forceStopApp(app) }
                val result = coordinator.activate(
                    profile,
                    targetPackageOverride = app.orEmpty(),
                    clearTaskOnLaunch = true,
                    anotherServer = true
                )
                // Connection details can't offer Open anyway: the main screen does.
                if ((result as? ActivationProgress.Warning)?.openAnyway != null &&
                    _destination.value == TellyportDestination.ConnectionDetails
                ) {
                    navigateToDashboard()
                }
            } finally {
                if (activatingProfileId == profile.id) {
                    activatingProfileId = null
                }
            }
        }
    }

    private suspend fun openAppFromShortcut(request: OpenAppRequest) {
        val id = startOpening()
        // Another of Tellyport's screens may still be opening one: this is the newer choice.
        activationJob?.cancelAndJoin()
        coordinator.cancelActiveActivation()
        navigateToDashboard()
        val profiles = profileRepository.getProfilesSnapshot()
        val named = profiles.firstOrNull { it.id == request.profileId }
        if (request.fromLauncher && named != null) {
            openApp(named, request.packageName, request.linkUri)
            return
        }
        if (request.fromLauncher || request.profileId == null) {
            if (request.profileId != null) TellyportLog.event("launcher: The profile picked for %s is gone", safe(request.packageName))
            // From a launcher: prefer an already-satisfied profile, then a configured profile, else the first matching one.
            val matching = ProfileRepository.findProfilesForPackage(profiles, request.packageName)
            val configured = matching.filter { it.vpnBackend != VpnBackend.UNCONFIGURED }
            val candidates = configured.ifEmpty { matching }
            val owner = candidates.firstOrNull { coordinator.isProfileCurrentlySatisfied(it, allowLocalBypass = true) }
                ?: candidates.firstOrNull()
            if (owner != null) {
                openApp(owner, request.packageName, request.linkUri)
            } else {
                // The launcher's list was out of date: open the app as it would have.
                TellyportLog.event("launcher: No profile has %s; opening it as it is", safe(request.packageName))
                val opened = vpnController.launchApp(request.packageName, linkUri = request.linkUri)
                if (!opened) {
                    _bannerMessage.value = appContext.getString(R.string.msg_app_not_installed, appName(request.packageName))
                }
                finishOpening(id, opened)
            }
            return
        }
        val profile = named?.takeIf { request.packageName in it.mappedPackages }
        if (profile == null) {
            // The profile was deleted, or the app moved to another one, since the shortcut was made.
            TellyportLog.event("shortcut: Out of date for %s", safe(request.packageName))
            _bannerMessage.value = appContext.getString(R.string.msg_shortcut_out_of_date)
            finishOpening(id, opened = false)
            return
        }
        openApp(profile, request.packageName, request.linkUri)
    }

    private fun appName(packageName: String): String =
        _installedApps.value.firstOrNull { it.packageName == packageName }?.label
            ?: ProfilePresets.friendlyAppName(packageName)
            ?: packageName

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

    fun saveProfile(profile: RegionalProfile) {
        val editor = _destination.value as? TellyportDestination.ProfileEditor
        val returnDestination = editor?.returnTo ?: TellyportDestination.Dashboard
        viewModelScope.launch {
            try {
                val renamedServers = profileRepository.upsertProfile(profile)
                renamedServers.forEach { (oldName, server) ->
                    onRunningServerRenamed(oldName, server.name, server.config)
                }
                // A config from the phone stays waiting until the profile it went to is saved.
                editor?.initialServer?.let { server ->
                    _receivedPhoneConfigs.value = _receivedPhoneConfigs.value.filterNot { it.text == server.config }
                }
                setDestination(returnDestination)
                _bannerMessage.value = appContext.getString(R.string.msg_profile_saved, profile.name)
            } catch (ex: SingleTailscaleConstraintException) {
                _bannerMessage.value = ProfileRepository.SINGLE_TAILSCALE_MESSAGE
            }
        }
    }

    fun reorderProfiles(orderedIds: List<String>) {
        viewModelScope.launch {
            profileRepository.reorderProfiles(orderedIds)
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

    fun setTurnOffWhenUnmappedAppOpens(enabled: Boolean) {
        viewModelScope.launch {
            profileRepository.setTurnOffWhenUnmappedAppOpens(enabled)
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

    fun setShowExitCountry(shown: Boolean) {
        viewModelScope.launch {
            profileRepository.setShowExitCountry(shown)
        }
    }

    fun setShowIpReputation(shown: Boolean) {
        viewModelScope.launch {
            profileRepository.setShowIpReputation(shown)
        }
    }

    fun setShowIpStreaming(shown: Boolean) {
        viewModelScope.launch {
            profileRepository.setShowIpStreaming(shown)
        }
    }

    fun setShowSpeedQuality(shown: Boolean) {
        viewModelScope.launch {
            profileRepository.setShowSpeedQuality(shown)
        }
    }

    fun setUseIpv6(enabled: Boolean) {
        viewModelScope.launch {
            profileRepository.setUseIpv6(enabled)
        }
    }

    fun setBlockOnFailedCountryCheck(enabled: Boolean) {
        viewModelScope.launch {
            profileRepository.setBlockOnFailedCountryCheck(enabled)
        }
    }

    fun setSkipReputationPolicy(policy: tv.tellyport.data.IpSkipPolicy) {
        viewModelScope.launch {
            profileRepository.setSkipReputationPolicy(policy)
        }
    }

    fun setSkipStreamingPolicy(policy: tv.tellyport.data.IpSkipPolicy) {
        viewModelScope.launch {
            profileRepository.setSkipStreamingPolicy(policy)
        }
    }

    fun setIpApiIsKey(raw: String?) {
        val trimmed = raw?.trim()
        if (trimmed.isNullOrEmpty()) {
            viewModelScope.launch {
                profileRepository.setIpApiIsKey(null)
                _bannerMessage.value = appContext.getString(R.string.msg_ipapi_is_key_removed)
            }
            return
        }
        val normalized = tv.tellyport.vpn.normalizeIpApiIsKey(trimmed)
        if (normalized == null) {
            _bannerMessage.value = appContext.getString(R.string.msg_ipapi_is_key_invalid)
            return
        }
        viewModelScope.launch {
            profileRepository.setIpApiIsKey(normalized)
            _bannerMessage.value = appContext.getString(R.string.msg_ipapi_is_key_saved)
        }
    }

    fun setUseLocalConnectionInRightCountry(enabled: Boolean) {
        viewModelScope.launch {
            profileRepository.setUseLocalConnectionInRightCountry(enabled)
        }
    }

    fun setCloseIncompatibleAppsOnSwitch(enabled: Boolean) {
        viewModelScope.launch {
            profileRepository.setCloseIncompatibleAppsOnSwitch(enabled)
        }
    }

    fun setRequestLocationAfterConnect(enabled: Boolean) {
        viewModelScope.launch {
            profileRepository.setRequestLocationAfterConnect(enabled)
        }
    }

    fun setSetTimeZoneWithShizuku(enabled: Boolean) {
        viewModelScope.launch {
            profileRepository.setSetTimeZoneWithShizuku(enabled)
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

    /** The backup the phone page downloads: profiles, settings and friends, never the WG Tunnel key. */
    private suspend fun profilesBackupJson(): String {
        val profiles = profileRepository.getProfilesSnapshot()
        val autoDisconnect = profileRepository.getAutoDisconnectSettingsSnapshot()
        val store = profileRepository.getStoreSnapshot()
        return ProfileBackupCodec.exportJson(profiles, autoDisconnect, store.friends, store.serverRatings)
    }

    fun importProfilesBackup(rawJson: String) {
        val backup = try {
            ProfileBackupCodec.parseBackupJson(rawJson)
        } catch (ex: ProfileBackupException) {
            TellyportLog.warning("ui: Profile backup import rejected: invalid backup payload")
            _bannerMessage.value = ex.message ?: appContext.getString(R.string.msg_backup_invalid)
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

    /** Saves a secret-free profile backup JSON file to a user-selected document URI. */
    fun exportProfilesBackupToFile(uri: Uri) {
        viewModelScope.launch {
            try {
                val json = profilesBackupJson()
                withContext(ioDispatcher) {
                    writeBackupFile(uri, json)
                }
                TellyportLog.event("backup export: saved")
                _bannerMessage.value = appContext.getString(R.string.msg_backup_saved)
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                TellyportLog.failure(ex, "backup export: failed")
                _bannerMessage.value = appContext.getString(R.string.msg_backup_save_failed)
            }
        }
    }

    /** Reads and validates a local backup JSON file, staging it for confirmation before replacing profiles. */
    fun importProfilesBackupFromFile(uri: Uri) {
        viewModelScope.launch {
            try {
                val raw = withContext(ioDispatcher) {
                    readBackupFile(uri)
                }
                val backup = ProfileBackupCodec.parseBackupJson(raw)
                _pendingPhoneBackup.value = pendingBackupFor(raw, backup, fromFile = true)
                TellyportLog.event("backup import: staged %s profile(s)", backup.profiles.size)
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: ProfileBackupException) {
                TellyportLog.warning("backup import: rejected invalid backup payload")
                _bannerMessage.value = ex.message ?: appContext.getString(R.string.msg_backup_invalid)
            } catch (ex: SingleTailscaleConstraintException) {
                TellyportLog.warning("backup import: rejected multiple Tailscale profiles")
                _bannerMessage.value = ProfileRepository.SINGLE_TAILSCALE_MESSAGE
            } catch (ex: Exception) {
                TellyportLog.failure(ex, "backup import: failed")
                _bannerMessage.value = appContext.getString(R.string.msg_backup_read_failed)
            }
        }
    }

    private suspend fun pendingBackupFor(
        raw: String,
        backup: tv.tellyport.data.ProfileBackup,
        fromFile: Boolean
    ): PendingPhoneBackup {
        val incomingIds = backup.profiles.mapTo(HashSet()) { it.id }
        val deletedWireGuardCount = profileRepository.getProfilesSnapshot()
            .count { it.id !in incomingIds && it.servers.isNotEmpty() }
        return PendingPhoneBackup(
            rawJson = raw,
            profileCount = backup.profiles.size,
            fromFile = fromFile,
            deletedWireGuardProfileCount = deletedWireGuardCount
        )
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

    /**
     * Starts the phone page; it runs until [stopPhoneEntry], leaving its page, or 10 minutes. With
     * [pageFor] the profile editor it takes only what that asked for: the editor has nowhere to
     * confirm a backup, and keeps configs for its own profile.
     */
    fun startPhoneEntry(pageFor: PhoneEntryFor = PhoneEntryFor.EVERYTHING) {
        val current = _phoneEntry.value
        if (current is PhoneEntryState.Starting || current is PhoneEntryState.Running) return
        _phoneEntry.value = PhoneEntryState.Starting
        val start = Any()
        phoneStart = start
        val everything = pageFor == PhoneEntryFor.EVERYTHING
        viewModelScope.launch {
            val address = withContext(ioDispatcher) { phoneEntryPlatform.lanAddress() }
            // Shown on the TV only: never logged or put in a bug report.
            val wifiName = withContext(ioDispatcher) { phoneEntryPlatform.wifiName() }
            if (phoneStart !== start) return@launch
            if (address == null) {
                TellyportLog.info("ui: Phone page not started: no Wi-Fi or Ethernet address")
                _phoneEntry.value = PhoneEntryState.NoNetwork
                return@launch
            }
            lateinit var server: PhoneEntryServer
            server = PhoneEntryServer(
                bindAddress = address,
                handler = { handlePhoneSubmission(it, pageFor) },
                report = if (!everything) null else ({ withContext(ioDispatcher) { collectBugReport().text } }),
                backup = if (!everything) null else ({ profilesBackupJson() }),
                adbCommands = { if (!everything) emptyList() else pendingAdbCommands(uiState.value) },
                pageFor = pageFor,
                onStopped = { reason -> onPhoneEntryStopped(server, reason) },
                ioDispatcher = ioDispatcher,
                log = AndroidPhoneEntryLog
            )
            try {
                server.start(viewModelScope)
            } catch (ex: java.io.IOException) {
                TellyportLog.failure(ex, "ui: Phone page failed to start")
                if (phoneStart === start) _phoneEntry.value = PhoneEntryState.Failed
                return@launch
            }
            if (phoneStart !== start) {
                // The page closed while the socket was opening.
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
        phoneStart = null
        _editorServers.value = emptyList()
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
    internal suspend fun handlePhoneSubmission(submission: PhoneSubmission, pageFor: PhoneEntryFor = PhoneEntryFor.EVERYTHING): PhoneSubmissionReply {
        val tv = mutableListOf<String>()
        val phone = mutableListOf<String>()
        val accepted = mutableSetOf<PhoneField>()
        val unasked = when (pageFor) {
            PhoneEntryFor.EVERYTHING -> false
            PhoneEntryFor.MULLVAD -> submission.nordVpnToken != null || submission.wireGuardConfigs.isNotEmpty() || submission.profileBackup != null
            PhoneEntryFor.NORDVPN -> submission.mullvadAccount != null || submission.wireGuardConfigs.isNotEmpty() || submission.profileBackup != null
            PhoneEntryFor.PROFILE_CONFIGS -> submission.mullvadAccount != null || submission.nordVpnToken != null || submission.profileBackup != null
        }
        if (unasked) {
            TellyportLog.warning("ui: Phone page for the profile editor turned down something it didn't ask for")
            return PhoneSubmissionReply(appContext.getString(R.string.phone_send_from_settings), emptySet())
        }

        submission.mullvadAccount?.let { raw ->
            val account = normalizeMullvadAccount(raw)
            if (account == null) {
                phone += appContext.getString(R.string.phone_mullvad_bad_number)
            } else {
                // Leaving the phone page stops its server and cancels this request, so the sign-in
                // runs on without it: cut short, it could leave a device on the account unsaved.
                val message = viewModelScope.async { whileMullvadBusy { mullvadSignIn(account) } }.await()
                tv += message
                phone += message
                if (profileRepository.getMullvadSnapshot()?.accountNumber == account) accepted += PhoneField.MULLVAD
            }
        }

        submission.nordVpnToken?.let { raw ->
            val token = normalizeNordVpnToken(raw)
            if (token == null) {
                phone += appContext.getString(R.string.msg_nordvpn_bad_token)
            } else {
                val message = viewModelScope.async { whileNordVpnBusy { nordVpnSignIn(token) } }.await()
                tv += message
                phone += message
                if (profileRepository.getNordVpnSnapshot() != null) accepted += PhoneField.NORDVPN
            }
        }

        if (submission.wireGuardConfigs.isNotEmpty()) {
            accepted += PhoneField.CONFIGS
            if (submission.skippedConfigs > 0) {
                val total = submission.wireGuardConfigs.size + submission.skippedConfigs
                phone += appContext.getString(R.string.phone_too_many_servers, submission.wireGuardConfigs.size, total)
            }
            val (valid, invalid) = withContext(ioDispatcher) {
                submission.wireGuardConfigs.partition { isValidConfig(it.text) }
            }
            invalid.forEach { phone += appContext.getString(R.string.phone_invalid_wireguard_config, it.fileName) }
            if (pageFor == PhoneEntryFor.PROFILE_CONFIGS) {
                if (valid.isNotEmpty()) {
                    _editorServers.update { waiting -> waiting + valid.map { WireGuardServer(it.tunnelName, it.text) } }
                    phone += appContext.resources.getQuantityString(R.plurals.msg_configs_for_editor, valid.size, valid.size)
                }
                TellyportLog.event("phone config: %s for the open profile", valid.size)
                return PhoneSubmissionReply(phone.joinToString("\n"), accepted)
            }
            val placed = phoneConfigProfileLock.withLock { placeConfigs(valid) }
            if (placed.added > 0) {
                val line = appContext.resources.getQuantityString(
                    R.plurals.msg_configs_added, placed.added, placed.added, placed.profileNames.joinToString(", ")
                )
                tv += line
                phone += line
            }
            if (placed.needCity > 0) {
                val line = appContext.resources.getQuantityString(R.plurals.msg_configs_need_city, placed.needCity, placed.needCity)
                tv += line
                phone += line
            }
        }

        submission.profileBackup?.let { raw ->
            try {
                val backup = ProfileBackupCodec.parseBackupJson(raw)
                _pendingPhoneBackup.value = pendingBackupFor(raw, backup, fromFile = false)
                accepted += PhoneField.BACKUP
                tv += appContext.getString(R.string.phone_backup_to_confirm, backup.profiles.size)
                phone += appContext.getString(R.string.phone_backup_ready, backup.profiles.size)
            } catch (ex: ProfileBackupException) {
                TellyportLog.warning("ui: Phone backup rejected: invalid backup payload")
                val reason = ex.message ?: appContext.getString(R.string.unknown_problem)
                phone += appContext.getString(R.string.phone_backup_invalid, reason)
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

    /** The editor has added [taken] to its profile. */
    fun editorTookServers(taken: List<WireGuardServer>) {
        _editorServers.update { it - taken.toSet() }
    }

    /**
     * Briefly connects [draft]'s VPN or Wi-Fi (when not already connected), looks up where it exits
     * via GeoIP, and reverts to the previously active profile without changing mock location.
     */
    fun detectEditorLocation(draft: RegionalProfile) {
        detectLocationJob?.cancel()
        val session = editorSessionSeq
        val seq = ++detectLocationSeq
        _editorLocationDetection.value = EditorLocationDetection.Detecting
        detectLocationJob = viewModelScope.launch {
            val result = coordinator.detectLocation(
                profile = draft,
                resolvePreviousProfile = { id -> uiState.value.profiles.firstOrNull { it.id == id } }
            )
            if (editorSessionSeq != session || detectLocationSeq != seq) return@launch
            _editorLocationDetection.value = when (result) {
                is ProfileActivationCoordinator.DetectLocationResult.Found ->
                    EditorLocationDetection.Found(result.place, seq)
                is ProfileActivationCoordinator.DetectLocationResult.CountryOnly -> {
                    val country = countryName(result.countryCode) ?: result.countryCode
                    EditorLocationDetection.Failed(
                        appContext.getString(R.string.detect_location_country_only, country)
                    )
                }
                is ProfileActivationCoordinator.DetectLocationResult.Failed ->
                    EditorLocationDetection.Failed(result.message)
            }
        }
    }

    private val _friendTest = MutableStateFlow<FriendTest>(FriendTest.Idle)
    val friendTest: StateFlow<FriendTest> = _friendTest

    fun saveFriend(friend: tv.tellyport.data.Friend) {
        viewModelScope.launch { profileRepository.saveFriend(friend) }
    }

    fun deleteFriend(friend: tv.tellyport.data.Friend) {
        viewModelScope.launch { profileRepository.deleteFriend(friend.id) }
    }

    /** Connects to [friend]'s connection for a moment, then goes back to what was on. */
    fun testFriend(friend: tv.tellyport.data.Friend) {
        if (_friendTest.value is FriendTest.Running) return
        _friendTest.value = FriendTest.Running(friend.id)
        viewModelScope.launch {
            var message = appContext.getString(R.string.friend_test_failed)
            try {
                message = friendTestMessage(friend)
            } finally {
                _friendTest.value = FriendTest.Done(friend.id, message)
            }
        }
    }

    private suspend fun friendTestMessage(friend: tv.tellyport.data.Friend): String {
        val profile = friend.connection?.let { testProfile(it, profileRepository.getProfilesSnapshot()) }
            ?: return appContext.getString(R.string.connection_not_here)
        if (profile.vpnBackend != VpnBackend.TAILSCALE && !withContext(ioDispatcher) { builtInVpnAllowedProvider() }) {
            return appContext.getString(R.string.friend_test_allow_vpn)
        }
        val result = coordinator.detectLocation(
            profile = profile,
            resolvePreviousProfile = { id -> uiState.value.profiles.firstOrNull { it.id == id } }
        )
        return when (result) {
            is ProfileActivationCoordinator.DetectLocationResult.Found ->
                appContext.getString(R.string.friend_test_works, result.place.label)
            is ProfileActivationCoordinator.DetectLocationResult.CountryOnly ->
                appContext.getString(R.string.friend_test_works, countryName(result.countryCode) ?: result.countryCode)
            is ProfileActivationCoordinator.DetectLocationResult.Failed -> appContext.getString(
                if (result.connected) R.string.friend_test_no_answer else R.string.friend_test_failed
            )
        }
    }

    /** Reports that no document picker is installed when trying to upload a local config file. */
    fun reportNoFilePicker(forOpenEditor: Boolean) {
        val message = appContext.getString(R.string.wireguard_no_file_picker)
        if (forOpenEditor) {
            _editorUploadMessage.value = message
        } else {
            _bannerMessage.value = message
        }
    }

    /**
     * Imports local `.conf` or `.zip` files chosen on a phone, tablet, or desktop, either into
     * the open profile editor ([forOpenEditor]) or auto-placed into profiles by city/country.
     */
    fun importWireGuardConfigFiles(uris: List<Uri>, forOpenEditor: Boolean) {
        if (uris.isEmpty()) return
        val expectedEditorSession = if (forOpenEditor) {
            if (_destination.value !is TellyportDestination.ProfileEditor) return
            editorSessionSeq
        } else {
            null
        }
        if (forOpenEditor) {
            _editorUploadMessage.value = null
        }
        viewModelScope.launch {
            try {
                val parsed = withContext(ioDispatcher) {
                    val files = readConfigFiles(uris)
                    PhoneSubmission.parseUploadedFiles(files, log = AndroidPhoneEntryLog)
                }
                val (valid, invalid) = withContext(ioDispatcher) {
                    parsed.configs.partition { isValidConfig(it.text) }
                }
                val warnings = mutableListOf<String>()
                if (parsed.skippedConfigs > 0) {
                    warnings += appContext.getString(
                        R.string.msg_upload_kept_configs,
                        parsed.configs.size,
                        parsed.configs.size + parsed.skippedConfigs
                    )
                }
                invalid.forEach { warnings += appContext.getString(R.string.msg_upload_invalid_config, it.fileName) }

                if (forOpenEditor) {
                    if (editorSessionSeq != expectedEditorSession || _destination.value !is TellyportDestination.ProfileEditor) {
                        return@launch
                    }
                    if (valid.isNotEmpty()) {
                        _editorServers.update { waiting -> waiting + valid.map { WireGuardServer(it.tunnelName, it.text) } }
                    }
                    TellyportLog.event("config upload: %s valid, %s invalid for open profile", valid.size, invalid.size)
                    _editorUploadMessage.value = warnings.joinToString(" ").ifEmpty { null }
                    return@launch
                }

                val placed = phoneConfigProfileLock.withLock { placeConfigs(valid) }
                val parts = mutableListOf<String>()
                if (placed.added > 0) {
                    parts += appContext.resources.getQuantityString(
                        R.plurals.msg_configs_added,
                        placed.added,
                        placed.added,
                        placed.profileNames.joinToString(", ")
                    )
                }
                if (placed.needCity > 0) {
                    parts += appContext.resources.getQuantityString(
                        R.plurals.msg_upload_need_city,
                        placed.needCity,
                        placed.needCity
                    )
                }
                parts += warnings
                if (parts.isEmpty() && valid.isNotEmpty() && placed.profileNames.isNotEmpty()) {
                    parts += appContext.getString(R.string.msg_configs_already_added, placed.profileNames.joinToString(", "))
                }
                TellyportLog.event("config upload: %s added, %s need city, %s invalid", placed.added, placed.needCity, invalid.size)
                if (parts.isNotEmpty()) {
                    _bannerMessage.value = parts.joinToString(". ")
                }
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: PhoneSubmissionException) {
                TellyportLog.warning("config upload: rejected")
                val msg = ex.message ?: appContext.getString(R.string.wireguard_upload_failed)
                if (forOpenEditor) {
                    if (editorSessionSeq == expectedEditorSession && _destination.value is TellyportDestination.ProfileEditor) {
                        _editorUploadMessage.value = msg
                    }
                } else {
                    _bannerMessage.value = msg
                }
            } catch (ex: Exception) {
                TellyportLog.failure(ex, "config upload: failed")
                val msg = appContext.getString(R.string.wireguard_upload_failed)
                if (forOpenEditor) {
                    if (editorSessionSeq == expectedEditorSession && _destination.value is TellyportDestination.ProfileEditor) {
                        _editorUploadMessage.value = msg
                    }
                } else {
                    _bannerMessage.value = msg
                }
            }
        }
    }

    fun clearReceivedPhoneConfigs() {
        _receivedPhoneConfigs.value = emptyList()
    }

    private data class PlacedConfigs(val added: Int, val profileNames: List<String>, val needCity: Int)

    /**
     * Adds each of [configs] to the profile for its country as one more server, or to a new
     * profile for its city. Those whose names don't say where wait in [receivedPhoneConfigs] for
     * the person to pick a city.
     */
    private suspend fun placeConfigs(configs: List<WireGuardConfigFile>): PlacedConfigs {
        var added = 0
        val names = linkedSetOf<String>()
        val needCity = mutableListOf<WireGuardConfigFile>()
        for (config in configs) {
            val profiles = profileRepository.profiles.first()
            val server = WireGuardServer(config.tunnelName, config.text)
            // The city catalog loads from disk the first time.
            val plan = withContext(ioDispatcher) {
                ConfigProfilePlan.plan(server, profiles, placeNames = listOf(config.tunnelName, config.fileStem))
            }
            TellyportLog.event("phone config: %s", safe(plan.javaClass.simpleName))
            when (plan) {
                is ConfigProfilePlan.AlreadyUsed -> names += plan.profile.name
                is ConfigProfilePlan.Update -> if (saveConfigProfile(plan.profile)) {
                    added++
                    names += plan.profile.name
                }
                is ConfigProfilePlan.Create -> if (saveConfigProfile(plan.profile)) {
                    added++
                    names += plan.profile.name
                }
                ConfigProfilePlan.NeedsCity -> needCity += config
            }
        }
        val sentNames = configs.mapTo(HashSet()) { it.fileName }
        _receivedPhoneConfigs.value = _receivedPhoneConfigs.value.filterNot { it.fileName in sentNames } + needCity
        return PlacedConfigs(added, names.toList(), needCity.size)
    }

    /** Opens a new profile with [config] as its server, for one whose name doesn't say where it is. */
    fun useReceivedPhoneConfigInProfile(config: WireGuardConfigFile) {
        val returnTo = (_destination.value as? TellyportDestination.Settings)
            ?: TellyportDestination.Settings(SettingsPage.PHONE)
        openCreateProfile(
            returnTo = returnTo,
            initialServer = WireGuardServer(config.tunnelName, config.text)
        )
    }

    private suspend fun saveConfigProfile(profile: RegionalProfile): Boolean = try {
        profileRepository.upsertProfile(profile)
        true
    } catch (ex: SingleTailscaleConstraintException) {
        // A WireGuard profile can't break the one-Tailscale-profile rule, but say so if it does.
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
        vpnController.disconnectAll()
        _bannerMessage.value = appContext.getString(R.string.msg_tailscale_disconnect)
    }

    fun signInEmbeddedTailscale(authKey: String? = null) {
        viewModelScope.launch {
            val trimmedKey = authKey?.trim()?.ifEmpty { null }
            val started = embeddedTailscaleBackend.startAndLogin(trimmedKey)
            if (!started) refreshBuiltInVpnAllowed()
            val status = embeddedTailscaleBackend.status.value
            _bannerMessage.value = when {
                !started -> status.errorMessage ?: appContext.getString(R.string.msg_embedded_tailscale_start_failed)
                status.authState is tv.tellyport.vpn.EmbeddedTailscaleAuthState.NeedsLogin ->
                    appContext.getString(R.string.msg_tailscale_sign_in)
                status.isLoggedIn -> appContext.getString(R.string.msg_embedded_tailscale_signed_in)
                else -> appContext.getString(R.string.msg_embedded_tailscale_started)
            }
        }
    }

    /** Renews the sign-in before it expires: a new sign-in page, staying signed in meanwhile. */
    fun renewEmbeddedTailscaleSignIn() {
        viewModelScope.launch {
            if (!embeddedTailscaleBackend.reauthenticate()) {
                refreshBuiltInVpnAllowed()
                _bannerMessage.value = embeddedTailscaleBackend.status.value.errorMessage
                    ?: appContext.getString(R.string.msg_embedded_tailscale_reauth_failed)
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

    fun openPlayStore(packageName: String = appContext.packageName.removeSuffix(".debug")): Boolean {
        if (vpnController.openPlayStore(packageName)) return true
        _bannerMessage.value = appContext.getString(R.string.msg_no_play_store)
        return false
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

    class Factory(private val app: TellyportApplication, private val onlyOpensApps: Boolean = false) : ViewModelProvider.Factory {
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
                builtInVpnAllowedProvider = { app.builtInWireGuard.hasVpnPermission() },
                onRunningServerRenamed = { oldName, newName, config ->
                    app.builtInWireGuard.renameRunningServer(oldName, newName, config)
                },
                mullvadApi = app.mullvadApi,
                mullvadRelays = { force -> app.builtInServerChooser.relays(force) },
                nordVpnApi = app.nordVpnApi,
                nordVpnRelays = { force -> app.builtInServerChooser.nordVpnRelays(force) },
                checkForAppUpdate = { updateChecker.checkForUpdate(BuildConfig.VERSION_CODE) },
                cloudSync = app.cloudSync,
                mullvadAccountLock = app.mullvadAccountLock,
                initiallyResumed = false,
                onlyOpensApps = onlyOpensApps
            ) as T
        }
    }

    fun signInCloudSync(activityContext: Context) {
        viewModelScope.launch {
            val result = cloudSync.signIn(activityContext)
            if (result == tv.tellyport.data.SyncSignInResult.Success) {
                profileRepository.setCloudSyncSetupDismissed(false)
            }
            val msgRes = when (result) {
                tv.tellyport.data.SyncSignInResult.Success -> R.string.msg_cloud_sync_signed_in
                tv.tellyport.data.SyncSignInResult.Canceled -> null
                tv.tellyport.data.SyncSignInResult.Refused -> R.string.msg_cloud_sync_refused
                tv.tellyport.data.SyncSignInResult.NoAccount -> R.string.msg_cloud_sync_no_account
                tv.tellyport.data.SyncSignInResult.Unavailable -> R.string.msg_cloud_sync_unavailable
                tv.tellyport.data.SyncSignInResult.Failed -> R.string.msg_cloud_sync_failed
            }
            if (msgRes != null) {
                _bannerMessage.value = appContext.getString(msgRes)
            }
        }
    }

    fun dismissCloudSyncSetup() {
        viewModelScope.launch {
            profileRepository.setCloudSyncSetupDismissed(true)
        }
    }

    private var cloudDeleteJob: Job? = null

    fun signOutCloudSync(context: Context) {
        viewModelScope.launch {
            cloudSync.signOut(context)
            _bannerMessage.value = appContext.getString(R.string.msg_cloud_sync_signed_out)
        }
    }

    fun deleteCloudAccount(activityContext: Context) {
        if (cloudDeleteJob?.isActive == true) return
        cloudDeleteJob = viewModelScope.launch {
            val result = cloudSync.deleteAccount(activityContext)
            val msgRes = when (result) {
                tv.tellyport.data.SyncAccountDeleteResult.Success -> R.string.msg_cloud_sync_deleted
                tv.tellyport.data.SyncAccountDeleteResult.ReauthRequired -> R.string.msg_cloud_sync_deleted_reauth
                tv.tellyport.data.SyncAccountDeleteResult.Unavailable -> R.string.msg_cloud_sync_unavailable
                tv.tellyport.data.SyncAccountDeleteResult.Failed -> R.string.msg_cloud_sync_delete_failed
            }
            _bannerMessage.value = appContext.getString(msgRes)
        }
    }

    fun syncCloudNow() {
        viewModelScope.launch {
            val ok = cloudSync.syncNow()
            _bannerMessage.value = appContext.getString(
                if (ok) R.string.msg_cloud_sync_now_ok else R.string.msg_cloud_sync_now_failed
            )
        }
    }

    /** Declining needs no message: nothing was synced, and the answer reaches the cloud at the next sync if not now. */
    fun answerVpnSync(sync: Boolean) {
        if (sync) setSyncVpnSecrets(true) else viewModelScope.launch { cloudSync.setSyncVpnSecrets(false) }
    }

    fun setSyncVpnSecrets(enabled: Boolean) {
        viewModelScope.launch {
            val ok = cloudSync.setSyncVpnSecrets(enabled)
            val stillMissing = enabled && ok &&
                tv.tellyport.data.VpnSyncGap.of(profileRepository.getStoreSnapshot()) != null
            _bannerMessage.value = appContext.getString(
                when {
                    stillMissing -> R.string.cloud_sync_vpn_missing_other_device
                    enabled && ok -> R.string.msg_cloud_sync_secrets_on
                    enabled -> R.string.msg_cloud_sync_now_failed
                    ok -> R.string.msg_cloud_sync_secrets_off
                    else -> R.string.msg_cloud_sync_secrets_off_failed
                }
            )
        }
    }

    private data class PhoneUiState(
        val phoneEntry: PhoneEntryState,
        val pendingPhoneBackup: PendingPhoneBackup?,
        val receivedPhoneConfigs: List<WireGuardConfigFile>,
        val builtInVpnAllowed: Boolean,
        val mullvadBusy: Boolean,
        val nordVpnBusy: Boolean,
        val showBugReportQr: Boolean,
        val cloudSyncUser: tv.tellyport.data.SyncUser? = null,
        val cloudSyncStatus: tv.tellyport.data.SyncStatus = tv.tellyport.data.SyncStatus.Idle
    )

    private data class NavAndPhone(
        val destination: TellyportDestination,
        val banner: String?,
        val phone: PhoneUiState
    )

    companion object {
        internal fun hasShareTextTarget(context: Context): Boolean {
            val pm = context.packageManager
            // Android TV ships a stub ACTION_SEND handler (com.android.tv.frameworkpackagestubs)
            // that toasts "You don't have an app that can do this", so TVs always use the QR download.
            if (pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)) {
                return false
            }
            val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
            return try {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0).any { info ->
                    val pkg = info.activityInfo?.packageName
                    pkg != null && pkg != "com.android.tv.frameworkpackagestubs" && pkg != "android"
                }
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

/** State of automatic or manual GeoIP location detection in the profile editor. */
sealed interface EditorLocationDetection {
    data object Idle : EditorLocationDetection
    data object Detecting : EditorLocationDetection
    data class Found(val place: tv.tellyport.data.ExitPlace, val seq: Long) : EditorLocationDetection
    data class Failed(val message: String) : EditorLocationDetection
}
