package tv.tellyport.ui

import androidx.compose.foundation.lazy.grid.rememberLazyGridState

import androidx.compose.runtime.setValue

import androidx.compose.runtime.mutableStateOf

import androidx.compose.runtime.saveable.rememberSaveable

import tv.tellyport.vpn.EmbeddedTailscaleAuthState

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTheme

@Composable
fun TellyportApp(
    viewModel: TellyportViewModel,
    onRequestLocationPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestVpnPermission: () -> Unit = {}
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // The profile last opened in the editor, for the main screen to refocus on return.
    var returnFocusProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    val dashboardGrid = rememberLazyGridState()

    BackHandler(enabled = state.destination != TellyportDestination.Dashboard) {
        viewModel.navigateBack()
    }

    TellyportTheme {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(TellyportColors.Background)
                .safeDrawingPadding()
        ) {
            when (val destination = state.destination) {
            TellyportDestination.Dashboard -> {
                DashboardScreen(
                    state = state,
                    onActivateProfile = viewModel::activateProfile,
                    onOpenApp = viewModel::openApp,
                    onDisconnectAll = viewModel::disconnectAll,
                    onOpenAppConfigurator = viewModel::openAppConfigurator,
                    onOpenWorldCityPicker = viewModel::openWorldCityPicker,
                    onCreateProfile = { viewModel.openCreateProfile() },
                    onEditProfile = {
                        returnFocusProfileId = it.id
                        viewModel.openEditProfile(it)
                    },
                    focusProfileId = returnFocusProfileId,
                    onProfileFocused = { returnFocusProfileId = null },
                    gridState = dashboardGrid,
                    onOpenDiagnostics = viewModel::openDiagnostics,
                    onOpenPlayStore = { viewModel.openPlayStore() },
                    onDismissUpdateBanner = viewModel::dismissAvailableUpdate,
                    onDismissBanner = viewModel::dismissBannerMessage,
                    onChooseFirstVpn = viewModel::chooseFirstVpn
                )
            }

            TellyportDestination.AppConfigurator -> {
                AppConfiguratorScreen(
                    state = state,
                    onBack = viewModel::navigateToDashboard,
                    onAssignAppToProfile = viewModel::assignAppToProfile,
                    onEditProfile = { profile ->
                        viewModel.openEditProfile(
                            profile = profile,
                            returnTo = TellyportDestination.AppConfigurator
                        )
                    },
                    onCreateProfile = {
                        viewModel.openCreateProfile(returnTo = TellyportDestination.AppConfigurator)
                    },
                    onDismissBanner = viewModel::dismissBannerMessage
                )
            }

            TellyportDestination.WorldCityPicker -> {
                WorldCityPickerScreen(
                    activeMockCityName = if (state.mockLocationStatus.isActive) {
                        state.mockLocationStatus.activeProfileName
                    } else {
                        null
                    },
                    bannerMessage = state.bannerMessage,
                    onDismissBanner = viewModel::dismissBannerMessage,
                    onBack = viewModel::navigateToDashboard,
                    onMockCityNow = viewModel::startQuickMockCity,
                    onCreateProfileForCity = viewModel::openCreateProfileForCity
                )
            }

            TellyportDestination.Diagnostics -> {
                SetupScreen(
                    state = state,
                    onBack = viewModel::navigateToDashboard,
                    onRefresh = viewModel::refreshDiagnostics,
                    onOpenDeveloperOptions = { viewModel.openDeveloperOptions() },
                    onOpenAccessibilitySettings = { viewModel.openAccessibilitySettings() },
                    onRequestLocationPermission = onRequestLocationPermission,
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onRequestVpnPermission = onRequestVpnPermission,
                    onRequestShizukuPermission = viewModel::requestShizukuPermission,
                    onOpenShizuku = viewModel::openShizukuApp,
                    onOpenTailscale = viewModel::openTailscaleApp,
                    onOpenWgTunnel = viewModel::openWgTunnelApp,
                    onInstallWgTunnel = viewModel::installWgTunnel,
                    onTestWgTunnel = viewModel::testWgTunnel,
                    onSaveWgRemoteControlKey = viewModel::saveWgRemoteControlKey,
                    onUpdateAutoDisconnect = viewModel::setAutoDisconnectSettings,
                    onToggleTurnOffWhenAppCloses = viewModel::setTurnOffWhenAppCloses,
                    onToggleVerifyEgressCountry = viewModel::setVerifyEgressCountry,
                    onToggleBlockOnFailedCountryCheck = viewModel::setBlockOnFailedCountryCheck,
                    onToggleOpenAppsOnTap = viewModel::setOpenAppsOnTap,
                    onToggleStatusField = viewModel::setStatusField,
                    onToggleCheckForUpdates = viewModel::setCheckForUpdates,
                    onCheckForUpdatesNow = viewModel::checkForUpdatesNow,
                    onOpenPlayStore = { viewModel.openPlayStore() },
                    onSignInEmbeddedTailscale = viewModel::signInEmbeddedTailscale,
                    onSignOutEmbeddedTailscale = viewModel::signOutEmbeddedTailscale,
                    onTestTailscaleConnect = viewModel::triggerTailscaleConnect,
                    onTestTailscaleDisconnect = viewModel::triggerTailscaleDisconnect,
                    onResetDefaultProfiles = viewModel::resetDefaultProfiles,
                    onDismissBanner = viewModel::dismissBannerMessage,
                    onStartPhoneEntry = viewModel::startPhoneEntry,
                    onStopPhoneEntry = viewModel::stopPhoneEntry,
                    onConfirmPhoneBackup = viewModel::confirmPhoneBackup,
                    onDiscardPhoneBackup = viewModel::discardPhoneBackup,
                    onCopyPhoneConfigAndOpenWgTunnel = viewModel::copyPhoneConfigAndOpenWgTunnel,
                    onClearReceivedPhoneConfigs = viewModel::clearReceivedPhoneConfigs,
                    onUseReceivedPhoneConfigInProfile = viewModel::useReceivedPhoneConfigInProfile,
                    onSendBugReport = viewModel::sendBugReport
                )
            }

            is TellyportDestination.ProfileEditor -> {
                ProfileEditorScreen(
                    existingProfile = destination.editingProfile,
                    initialCity = destination.initialCity,
                    initialTunnelName = destination.initialTunnelName,
                    allProfiles = state.profiles,
                    installedApps = state.installedApps,
                    currentWgRemoteControlKey = state.wgRemoteControlKey,
                    discoveredExitNodes = state.embeddedTailscaleStatus.exitNodes,
                    builtInTailscaleAvailable = state.embeddedTailscaleStatus.authState != EmbeddedTailscaleAuthState.Unavailable,
                    setUpBackends = setUpVpnBackends(state),
                    tunnelNames = knownTunnelNames(
                        state.profiles,
                        state.receivedPhoneConfigs.map { it.tunnelName },
                        destination.editingProfile?.id
                    ),
                    onSave = viewModel::saveProfile,
                    onCancel = viewModel::navigateBack,
                    onDelete = { profile ->
                        viewModel.deleteProfile(profile)
                        viewModel.navigateBack()
                    }
                )
            }
        }
        }
    }
}
