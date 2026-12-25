package tv.tellyport.tile

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import tv.tellyport.MainActivity
import tv.tellyport.R
import tv.tellyport.TellyportApplication
import tv.tellyport.data.ActiveVpnSession
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.location.MockLocationState
import tv.tellyport.location.MockLocationStatus
import tv.tellyport.log.TellyportLog
import tv.tellyport.vpn.ActivationProgress
import tv.tellyport.vpn.ProfileActivationCoordinator
import tv.tellyport.vpn.VpnConnectionState

/** What the Quick Settings tile shows for the current Tellyport state. */
data class TilePresentation(
    val state: Int,
    val label: String,
    val subtitle: String,
    val contentDescription: String
)

/**
 * Resolves the tile's active state, label, subtitle, and accessibility description from
 * Tellyport's current profiles, VPN, mock location, and activation progress.
 */
internal fun resolveTilePresentation(
    appName: String,
    profiles: List<RegionalProfile>,
    activeSession: ActiveVpnSession?,
    mockLocationStatus: MockLocationStatus,
    vpnState: VpnConnectionState,
    activationProgress: ActivationProgress,
    activatingLabel: String,
    activeLabel: String,
    connectedLabel: String,
    locationSetLabel: String,
    offLabel: String,
    builtInRunningServer: String? = null,
    contentDescriptionFormatter: (String, String) -> String = { title, status -> "$title, $status" },
    supportsSubtitle: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
): TilePresentation {
    if (activationProgress is ActivationProgress.InProgress) {
        val activatingProfile = profiles.firstOrNull { it.id == activationProgress.profileId }
        val activatingIcon = activatingProfile?.displayIcon()
        val subtitle = if (activatingIcon != null) "$activatingIcon $activatingLabel" else activatingLabel
        val label = if (supportsSubtitle) appName else (activatingProfile?.let(::formatProfileTileText) ?: appName)
        return TilePresentation(
            state = Tile.STATE_ACTIVE,
            label = label,
            subtitle = subtitle,
            contentDescription = contentDescriptionFormatter(appName, activatingLabel)
        )
    }

    val validSession = validatedSession(
        session = activeSession,
        vpnState = vpnState,
        builtInRunningServer = builtInRunningServer
    )
    // If another VPN replaced the saved session's VPN without disconnecting, don't advertise the
    // stale profile via mockLocationStatus either: fall back to the generic connected state.
    val sessionReplacedByOtherVpn = activeSession != null && validSession == null && vpnState.isConnected
    val isAnyActive = validSession != null || vpnState.isConnected || mockLocationStatus.isActive
    if (isAnyActive) {
        val activeProfile = validSession?.let { session ->
            profiles.firstOrNull { it.id == session.profileId }
        } ?: mockLocationStatus.takeIf { it.isActive && !sessionReplacedByOtherVpn }?.activeProfileId?.let { id ->
            profiles.firstOrNull { it.id == id }
        }
        val fallbackProfileName = mockLocationStatus
            .takeIf { it.isActive && !sessionReplacedByOtherVpn }
            ?.activeProfileName
            ?.takeIf { it.isNotBlank() }
        val displayStatus = when {
            activeProfile != null -> formatProfileTileText(activeProfile)
            fallbackProfileName != null -> fallbackProfileName
            vpnState.isConnected -> connectedLabel
            mockLocationStatus.isActive -> locationSetLabel
            else -> activeLabel
        }
        val spokenStatus = when {
            activeProfile != null -> activeProfile.name
            fallbackProfileName != null -> fallbackProfileName
            vpnState.isConnected -> connectedLabel
            mockLocationStatus.isActive -> locationSetLabel
            else -> activeLabel
        }
        val label = if (supportsSubtitle) {
            appName
        } else {
            activeProfile?.let(::formatProfileTileText) ?: fallbackProfileName ?: appName
        }
        return TilePresentation(
            state = Tile.STATE_ACTIVE,
            label = label,
            subtitle = displayStatus,
            contentDescription = contentDescriptionFormatter(appName, spokenStatus)
        )
    }

    return TilePresentation(
        state = Tile.STATE_INACTIVE,
        label = appName,
        subtitle = offLabel,
        contentDescription = contentDescriptionFormatter(appName, offLabel)
    )
}

/**
 * Returns [session] only when it still matches the live network state:
 * - Wi-Fi and direct (`NONE`) sessions are valid only while no VPN is overriding them.
 * - VPN-backed sessions are verified against [vpnState] via
 *   [ProfileActivationCoordinator.isPersistedSessionValidForLiveVpn].
 */
private fun validatedSession(
    session: ActiveVpnSession?,
    vpnState: VpnConnectionState,
    builtInRunningServer: String?
): ActiveVpnSession? {
    if (session == null) return null
    if (session.vpnBackend == VpnBackend.WIFI || session.vpnBackend == VpnBackend.NONE) {
        return session.takeUnless { vpnState.isConnected }
    }
    val builtInRunning = if (session.vpnBackend in setOf(VpnBackend.MULLVAD, VpnBackend.WIREGUARD)) {
        session.tunnelName != null && builtInRunningServer == session.tunnelName
    } else {
        builtInRunningServer != null
    }
    return session.takeIf {
        ProfileActivationCoordinator.isPersistedSessionValidForLiveVpn(
            liveVpn = vpnState,
            persisted = it,
            builtInRunning = builtInRunning
        )
    }
}

private fun formatProfileTileText(profile: RegionalProfile): String {
    val icon = profile.displayIcon()
    return if (icon != null) "$icon ${profile.name}" else profile.name
}

/**
 * Optional Quick Settings tile on phones and tablets showing Tellyport's monochrome app icon
 * and current profile status. Tapping it collapses Quick Settings and opens Tellyport's main
 * screen so the user can choose or stop a profile.
 */
class TellyportTileService : TileService() {

    /** Overridable for unit tests. */
    internal var mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
    internal var isDeviceLocked: () -> Boolean = { isLocked }
    internal var runAfterUnlock: (Runnable) -> Unit = { unlockAndRun(it) }
    internal var launchPendingIntent: (PendingIntent) -> Unit = { pendingIntent ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(pendingIntent)
        }
    }

    @Suppress("DEPRECATION")
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    internal var launchIntentLegacy: (Intent) -> Unit = { intent ->
        // API 28–33 has no PendingIntent overload; openMainView() routes API 34+ to launchPendingIntent.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(intent)
        }
    }

    private val serviceScope by lazy { CoroutineScope(SupervisorJob() + mainDispatcher) }
    private var listeningJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listeningJob?.cancel()
        val app = application as? TellyportApplication
        if (app == null || !app.isProfileRepositoryReady) {
            TellyportLog.event("tile: Opened before profiles were loaded")
            applyPresentation(
                resolveForContext(
                    profiles = emptyList(),
                    activeSession = null,
                    mockLocationStatus = MockLocationState.status.value,
                    vpnState = VpnConnectionState(),
                    activationProgress = ActivationProgress.Idle,
                    builtInRunningServer = null
                )
            )
            return
        }
        listeningJob = serviceScope.launch {
            try {
                combine(
                    combine(
                        app.profileRepository.profiles,
                        app.profileRepository.activeSession,
                        app.builtInWireGuard.runningServer,
                        ::Triple
                    ),
                    combine(
                        MockLocationState.status,
                        app.vpnNetworkMonitor.state,
                        app.activationCoordinator.progress,
                        ::Triple
                    )
                ) { (profiles, activeSession, builtInRunningServer), (mockStatus, vpnState, progress) ->
                    resolveForContext(
                        profiles = profiles,
                        activeSession = activeSession,
                        mockLocationStatus = mockStatus,
                        vpnState = vpnState,
                        activationProgress = progress,
                        builtInRunningServer = builtInRunningServer
                    )
                }.distinctUntilChanged().collect { presentation ->
                    applyPresentation(presentation)
                }
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                TellyportLog.failure(ex, "tile: Couldn't update Quick Settings tile")
            }
        }
    }

    override fun onStopListening() {
        listeningJob?.cancel()
        listeningJob = null
        super.onStopListening()
    }

    override fun onDestroy() {
        listeningJob?.cancel()
        listeningJob = null
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        TellyportLog.event("tile: Tapped")
        if (isDeviceLocked()) {
            runAfterUnlock { openMainView() }
        } else {
            openMainView()
        }
    }

    private fun openMainView() {
        val intent = buildLaunchIntent(this)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pendingIntent = PendingIntent.getActivity(
                    this,
                    LAUNCH_REQUEST_CODE,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                launchPendingIntent(pendingIntent)
            } else {
                launchIntentLegacy(intent)
            }
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "tile: Couldn't open Tellyport")
        }
    }

    private fun resolveForContext(
        profiles: List<RegionalProfile>,
        activeSession: ActiveVpnSession?,
        mockLocationStatus: MockLocationStatus,
        vpnState: VpnConnectionState,
        activationProgress: ActivationProgress,
        builtInRunningServer: String?
    ): TilePresentation = resolveTilePresentation(
        appName = getString(R.string.app_name),
        profiles = profiles,
        activeSession = activeSession,
        mockLocationStatus = mockLocationStatus,
        vpnState = vpnState,
        activationProgress = activationProgress,
        activatingLabel = getString(R.string.activating),
        activeLabel = getString(R.string.active),
        connectedLabel = getString(R.string.connected),
        locationSetLabel = getString(R.string.location_set),
        offLabel = getString(R.string.off),
        builtInRunningServer = builtInRunningServer,
        contentDescriptionFormatter = { title, status ->
            getString(R.string.tile_content_description, title, status)
        }
    )

    private fun applyPresentation(presentation: TilePresentation) {
        val tile = qsTile ?: return
        try {
            tile.state = presentation.state
            tile.label = presentation.label
            tile.icon = Icon.createWithResource(this, R.drawable.ic_notification_tellyport)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = presentation.subtitle
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                tile.contentDescription = presentation.contentDescription
            }
            tile.updateTile()
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "tile: Couldn't apply Quick Settings tile state")
        }
    }

    companion object {
        const val ACTION_OPEN_FROM_TILE = "tv.tellyport.action.OPEN_FROM_TILE"
        private const val LAUNCH_REQUEST_CODE = 4101

        fun buildLaunchIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_OPEN_FROM_TILE)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
    }
}
