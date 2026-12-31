package tv.tellyport.ui

import androidx.compose.foundation.lazy.grid.rememberLazyGridState

import androidx.compose.runtime.setValue

import androidx.compose.runtime.mutableStateOf

import androidx.compose.runtime.saveable.rememberSaveable

import tv.tellyport.vpn.EmbeddedTailscaleAuthState

import android.content.ActivityNotFoundException
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import tv.tellyport.log.TellyportLog
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTheme

@Composable
fun TellyportApp(
    viewModel: TellyportViewModel,
    onRequestLocationPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestVpnPermission: () -> Unit = {},
    /** Goes back to the app that opened this page. */
    onLeave: () -> Unit = {}
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // The profile last opened in the editor, for the main screen to refocus on return.
    var returnFocusProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    val dashboardGrid = rememberLazyGridState()
    // The Settings page last opened, for its tile to have focus on return.
    var lastSettingsPage by rememberSaveable { mutableStateOf(SettingsPage.APPS) }

    val uploadConfigsForSettings = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        viewModel.importWireGuardConfigFiles(uris, forOpenEditor = false)
    }
    val uploadConfigsForEditor = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        viewModel.importWireGuardConfigFiles(uris, forOpenEditor = true)
    }
    val launchConfigPicker = { forOpenEditor: Boolean ->
        try {
            if (forOpenEditor) {
                uploadConfigsForEditor.launch(arrayOf("*/*"))
            } else {
                uploadConfigsForSettings.launch(arrayOf("*/*"))
            }
        } catch (ex: ActivityNotFoundException) {
            TellyportLog.failure(ex, "config upload: no document picker activity")
            viewModel.reportNoFilePicker(forOpenEditor)
        }
    }
    val saveBackupFile = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) viewModel.exportProfilesBackupToFile(uri)
    }
    val restoreBackupFile = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importProfilesBackupFromFile(uri)
    }
    val launchSaveBackup = {
        try {
            saveBackupFile.launch("tellyport-backup.json")
        } catch (ex: ActivityNotFoundException) {
            TellyportLog.failure(ex, "backup export: no document picker activity")
            viewModel.reportNoFilePicker(forOpenEditor = false)
        }
    }
    val launchRestoreBackup = {
        try {
            restoreBackupFile.launch(arrayOf("application/json", "text/plain", "*/*"))
        } catch (ex: ActivityNotFoundException) {
            TellyportLog.failure(ex, "backup import: no document picker activity")
            viewModel.reportNoFilePicker(forOpenEditor = false)
        }
    }

    val leaveSettings = {
        if ((state.destination as? TellyportDestination.Settings)?.openedFromOutside == true) onLeave() else viewModel.navigateBack()
    }
    BackHandler(enabled = state.destination != TellyportDestination.Dashboard) { leaveSettings() }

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
                    onTryAnotherServer = viewModel::tryAnotherServer,
                    onRateServer = viewModel::setServerRating,
                    onOpenConnectionDetails = viewModel::openConnectionDetails,
                    onCreateProfile = { viewModel.openCreateProfile() },
                    onEditProfile = {
                        returnFocusProfileId = it.id
                        viewModel.openEditProfile(it)
                    },
                    onReorderProfiles = viewModel::reorderProfiles,
                    focusProfileId = returnFocusProfileId,
                    onProfileFocused = { returnFocusProfileId = null },
                    gridState = dashboardGrid,
                    onOpenSettings = {
                        lastSettingsPage = SettingsPage.APPS
                        viewModel.openSettings()
                    },
                    onOpenSetup = {
                        lastSettingsPage = SettingsPage.SETUP
                        viewModel.openSettings(SettingsPage.SETUP, from = destination)
                    },
                    onOpenPlayStore = { viewModel.openPlayStore() },
                    onDismissUpdateBanner = viewModel::dismissAvailableUpdate,
                    onDismissBanner = viewModel::dismissBannerMessage,
                    onChooseFirstVpn = viewModel::chooseFirstVpn,
                    onSignInCloudSync = { viewModel.signInCloudSync(context) },
                    onSyncCloudNow = viewModel::syncCloudNow,
                    onDismissCloudSyncSetup = viewModel::dismissCloudSyncSetup,
                    onEnableSyncVpnSecrets = { viewModel.setSyncVpnSecrets(true) },
                    onRenewTailscaleSignIn = {
                        viewModel.renewEmbeddedTailscaleSignIn()
                        lastSettingsPage = SettingsPage.VPN
                        viewModel.openSettings(SettingsPage.VPN, from = destination)
                    },
                    onOpenAnyway = viewModel::openAnyway,
                    onSignInToMullvad = {
                        lastSettingsPage = SettingsPage.VPN
                        viewModel.openSettings(SettingsPage.VPN, from = destination)
                    }
                )
            }

            TellyportDestination.ConnectionDetails -> {
                ConnectionDetailsScreen(
                    state = state,
                    speedTestState = viewModel.speedTestState.collectAsStateWithLifecycle().value,
                    onBack = viewModel::navigateBack,
                    onRecheck = viewModel::recheckConnection,
                    onStartSpeedTest = viewModel::startSpeedTest,
                    onCancelSpeedTest = viewModel::cancelSpeedTest,
                    onDisconnectAll = viewModel::disconnectAll,
                    onTryAnotherServer = viewModel::tryAnotherServer,
                    onRateServer = viewModel::setServerRating,
                    onDismissBanner = viewModel::dismissBannerMessage
                )
            }

            is TellyportDestination.Settings -> if (destination.page == SettingsPage.FRIENDS) {
                FriendsScreen(
                    state = state,
                    test = viewModel.friendTest.collectAsStateWithLifecycle().value,
                    onSave = viewModel::saveFriend,
                    onDelete = viewModel::deleteFriend,
                    onTest = viewModel::testFriend,
                    onBack = viewModel::navigateBack,
                    onDismissBanner = viewModel::dismissBannerMessage
                )
            } else if (destination.page == SettingsPage.APPS) {
                AppsScreen(
                    state = state,
                    showApp = destination.showApp,
                    onShownApp = viewModel::shownApp,
                    onBack = leaveSettings,
                    onAssignAppToProfile = viewModel::assignAppToProfile,
                    onCreateProfile = { viewModel.openCreateProfile(returnTo = destination) },
                    onDismissBanner = viewModel::dismissBannerMessage
                )
            } else {
                SettingsScreen(
                    state = state,
                    page = destination.page,
                    onOpenPage = { page ->
                        // A page opened from another goes back to it; from the tiles, to them.
                        if (destination.page == null) lastSettingsPage = page
                        viewModel.openSettings(page, from = destination)
                    },
                    focusTile = lastSettingsPage,
                    onBack = viewModel::navigateBack,
                    onRefresh = viewModel::refreshDiagnostics,
                    onOpenDeveloperOptions = { viewModel.openDeveloperOptions() },
                    onOpenAccessibilitySettings = { viewModel.openAccessibilitySettings() },
                    onRequestLocationPermission = onRequestLocationPermission,
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onRequestVpnPermission = onRequestVpnPermission,
                    onRequestShizukuPermission = viewModel::requestShizukuPermission,
                    onOpenShizuku = viewModel::openShizukuApp,
                    onOpenTailscale = viewModel::openTailscaleApp,
                    onSignInMullvad = viewModel::signInMullvad,
                    onSignOutMullvad = viewModel::signOutMullvad,
                    onAddMullvadProfile = viewModel::openCreateMullvadProfile,
                    onSignInNordVpn = viewModel::signInNordVpn,
                    onSignOutNordVpn = viewModel::signOutNordVpn,
                    onAddNordVpnProfile = viewModel::openCreateNordVpnProfile,
                    onUpdateAutoDisconnect = viewModel::setAutoDisconnectSettings,
                    onToggleTurnOffWhenAppCloses = viewModel::setTurnOffWhenAppCloses,
                    onToggleTurnOffWhenUnmappedAppOpens = viewModel::setTurnOffWhenUnmappedAppOpens,
                    onToggleVerifyEgressCountry = viewModel::setVerifyEgressCountry,
                    onToggleBlockOnFailedCountryCheck = viewModel::setBlockOnFailedCountryCheck,
                    onSetSkipReputationPolicy = viewModel::setSkipReputationPolicy,
                    onSetSkipStreamingPolicy = viewModel::setSkipStreamingPolicy,
                    onSetIpApiIsKey = viewModel::setIpApiIsKey,
                    onToggleUseLocalConnectionInRightCountry = viewModel::setUseLocalConnectionInRightCountry,
                    onToggleCloseIncompatibleAppsOnSwitch = viewModel::setCloseIncompatibleAppsOnSwitch,
                    onToggleRequestLocationAfterConnect = viewModel::setRequestLocationAfterConnect,
                    onToggleSetTimeZoneWithShizuku = viewModel::setSetTimeZoneWithShizuku,
                    onToggleOpenAppsOnTap = viewModel::setOpenAppsOnTap,
                    onToggleStatusField = viewModel::setStatusField,
                    onToggleShowExitCountry = viewModel::setShowExitCountry,
                    onToggleShowIpReputation = viewModel::setShowIpReputation,
                    onToggleShowIpStreaming = viewModel::setShowIpStreaming,
                    onToggleShowSpeedQuality = viewModel::setShowSpeedQuality,
                    onToggleUseIpv6 = viewModel::setUseIpv6,
                    onRateServer = { key, rating -> viewModel.setServerRating(key, rating, null) },
                    onClearAllServerRatings = viewModel::clearAllServerRatings,
                    onToggleCheckForUpdates = viewModel::setCheckForUpdates,
                    onCheckForUpdatesNow = viewModel::checkForUpdatesNow,
                    onOpenPlayStore = { viewModel.openPlayStore() },
                    onGetTellypad = { viewModel.openPlayStore("tv.tellypad") },
                    onSignInEmbeddedTailscale = viewModel::signInEmbeddedTailscale,
                    onSignOutEmbeddedTailscale = viewModel::signOutEmbeddedTailscale,
                    onRenewEmbeddedTailscale = viewModel::renewEmbeddedTailscaleSignIn,
                    onAddProfileForExitNode = viewModel::openCreateProfileForExitNode,
                    onAddProfilesForExitNodes = viewModel::addProfilesForExitNodes,
                    onTestTailscaleConnect = viewModel::triggerTailscaleConnect,
                    onTestTailscaleDisconnect = viewModel::triggerTailscaleDisconnect,
                    onResetDefaultProfiles = viewModel::resetDefaultProfiles,
                    onDismissBanner = viewModel::dismissBannerMessage,
                    onStartPhoneEntry = { viewModel.startPhoneEntry() },
                    onStopPhoneEntry = viewModel::stopPhoneEntry,
                    onConfirmPhoneBackup = viewModel::confirmPhoneBackup,
                    onDiscardPhoneBackup = viewModel::discardPhoneBackup,
                    onClearReceivedPhoneConfigs = viewModel::clearReceivedPhoneConfigs,
                    onUseReceivedPhoneConfigInProfile = viewModel::useReceivedPhoneConfigInProfile,
                    onUploadConfigFiles = { launchConfigPicker(false) },
                    onSaveBackup = launchSaveBackup,
                    onRestoreBackup = launchRestoreBackup,
                    onSendBugReport = viewModel::sendBugReport,
                    onSignInCloudSync = { viewModel.signInCloudSync(context) },
                    onSignOutCloudSync = { viewModel.signOutCloudSync(context) },
                    onDeleteCloudAccount = { viewModel.deleteCloudAccount(context) },
                    onSyncCloudNow = viewModel::syncCloudNow,
                    onToggleSyncVpnSecrets = viewModel::setSyncVpnSecrets,
                    onAnswerVpnSync = viewModel::answerVpnSync,
                    onDismissCloudSyncSetup = viewModel::dismissCloudSyncSetup
                )
            }

            is TellyportDestination.ProfileEditor -> {
                ProfileEditorScreen(
                    existingProfile = destination.editingProfile,
                    initialCity = destination.initialCity,
                    initialServer = destination.initialServer,
                    initialExitNode = destination.initialExitNode,
                    initialBackend = destination.initialBackend,
                    allProfiles = state.profiles,
                    installedApps = state.installedApps,
                    discoveredExitNodes = state.embeddedTailscaleStatus.exitNodes,
                    builtInTailscaleAvailable = state.embeddedTailscaleStatus.authState != EmbeddedTailscaleAuthState.Unavailable,
                    setUpBackends = setUpVpnBackends(state),
                    mullvadSignedIn = state.mullvadSignedIn,
                    mullvadRelays = state.mullvadRelays,
                    onNeedMullvadRelays = { viewModel.refreshMullvadRelays() },
                    mullvadSigningIn = state.mullvadBusy,
                    mullvadSignInMessage = state.bannerMessage,
                    onSignInMullvad = viewModel::signInMullvad,
                    nordVpnSignedIn = state.nordVpnSignedIn,
                    nordVpnRelays = state.nordVpnRelays,
                    onNeedNordVpnRelays = { viewModel.refreshNordVpnRelays() },
                    nordVpnSigningIn = state.nordVpnBusy,
                    nordVpnSignInMessage = state.bannerMessage,
                    onSignInNordVpn = viewModel::signInNordVpn,
                    phoneEntry = state.phoneEntry,
                    onStartPhoneEntry = viewModel::startPhoneEntry,
                    serversFromPhone = viewModel.editorServers.collectAsStateWithLifecycle().value,
                    onTookServersFromPhone = viewModel::editorTookServers,
                    wireGuardUploadMessage = viewModel.editorUploadMessage.collectAsStateWithLifecycle().value,
                    onUploadConfigFiles = { launchConfigPicker(true) },
                    serverProviders = state.serverProviders,
                    serverRatings = state.serverRatings,
                    onRateServer = { key, rating -> viewModel.setServerRating(key, rating, null) },
                    onStopPhoneEntry = viewModel::stopPhoneEntry,
                    savedWifiNetworks = state.savedWifiNetworks,
                    currentWifi = state.currentWifi,
                    exitPlace = exitPlaceFor(state, destination.editingProfile),
                    locationDetection = viewModel.editorLocationDetection.collectAsStateWithLifecycle().value,
                    autoDetectLocation = state.verifyEgressCountry,
                    externalVpnActive = state.vpnState.isConnected && state.activeSession == null,
                    onDetectLocation = viewModel::detectEditorLocation,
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
