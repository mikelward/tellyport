package tv.tellyport.ui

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
                    onDisconnectAll = viewModel::disconnectAll,
                    onOpenAppConfigurator = viewModel::openAppConfigurator,
                    onOpenWorldCityPicker = viewModel::openWorldCityPicker,
                    onCreateProfile = { viewModel.openCreateProfile() },
                    onEditProfile = { viewModel.openEditProfile(it) },
                    onDeleteProfile = viewModel::deleteProfile,
                    onOpenDiagnostics = viewModel::openDiagnostics,
                    onOpenPlayStore = { viewModel.openPlayStore() },
                    onDismissUpdateBanner = viewModel::dismissAvailableUpdate,
                    onDismissBanner = viewModel::dismissBannerMessage
                )
            }

            TellyportDestination.AppConfigurator -> {
                AppConfiguratorScreen(
                    state = state,
                    onBack = viewModel::navigateToDashboard,
                    onRefreshApps = viewModel::refreshInstalledApps,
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
                    onCopyCommand = viewModel::copyCommandToClipboard,
                    onRequestLocationPermission = onRequestLocationPermission,
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onRequestVpnPermission = onRequestVpnPermission,
                    onRequestShizukuPermission = viewModel::requestShizukuPermission,
                    onOpenShizuku = viewModel::openShizukuApp,
                    onOpenTailscale = viewModel::openTailscaleApp,
                    onOpenWgTunnel = viewModel::openWgTunnelApp,
                    onInstallWgTunnel = viewModel::installWgTunnel,
                    onSaveWgRemoteControlKey = viewModel::saveWgRemoteControlKey,
                    onUpdateAutoDisconnect = viewModel::setAutoDisconnectSettings,
                    onToggleVerifyEgressCountry = viewModel::setVerifyEgressCountry,
                    onToggleBlockOnFailedCountryCheck = viewModel::setBlockOnFailedCountryCheck,
                    onToggleCheckForUpdates = viewModel::setCheckForUpdates,
                    onCheckForUpdatesNow = viewModel::checkForUpdatesNow,
                    onOpenPlayStore = { viewModel.openPlayStore() },
                    onSignInEmbeddedTailscale = viewModel::signInEmbeddedTailscale,
                    onSignOutEmbeddedTailscale = viewModel::signOutEmbeddedTailscale,
                    onTestTailscaleConnect = viewModel::triggerTailscaleConnect,
                    onTestTailscaleDisconnect = viewModel::triggerTailscaleDisconnect,
                    onExportProfilesBackup = viewModel::copyProfilesBackupToClipboard,
                    onImportProfilesBackup = viewModel::importProfilesBackup,
                    onResetDefaultProfiles = viewModel::resetDefaultProfiles,
                    onDismissBanner = viewModel::dismissBannerMessage,
                    onStartPhoneEntry = viewModel::startPhoneEntry,
                    onStopPhoneEntry = viewModel::stopPhoneEntry,
                    onConfirmPhoneBackup = viewModel::confirmPhoneBackup,
                    onDiscardPhoneBackup = viewModel::discardPhoneBackup,
                    onCopyPhoneConfigAndOpenWgTunnel = viewModel::copyPhoneConfigAndOpenWgTunnel,
                    onClearReceivedPhoneConfigs = viewModel::clearReceivedPhoneConfigs,
                    onSendBugReport = viewModel::sendBugReport
                )
            }

            is TellyportDestination.ProfileEditor -> {
                ProfileEditorScreen(
                    existingProfile = destination.editingProfile,
                    initialCity = destination.initialCity,
                    allProfiles = state.profiles,
                    installedApps = state.installedApps,
                    currentWgRemoteControlKey = state.wgRemoteControlKey,
                    discoveredExitNodes = state.embeddedTailscaleStatus.exitNodes,
                    onSave = viewModel::saveProfile,
                    onCancel = viewModel::navigateBack
                )
            }
        }
        }
    }
}
