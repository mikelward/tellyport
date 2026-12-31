package tv.tellyport.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.mikelward.androidlog.safe
import tv.tellyport.BuildConfig
import tv.tellyport.R
import tv.tellyport.data.StatusField
import tv.tellyport.data.SyncStatus
import tv.tellyport.data.VpnSyncGap
import tv.tellyport.data.VpnBackend
import tv.tellyport.log.TellyportLog
import tv.tellyport.phone.WireGuardConfigFile
import tv.tellyport.ui.components.StatusPill
import tv.tellyport.ui.components.TellyportConfirmButton
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.components.TellyportSelectableChip
import tv.tellyport.ui.components.TellyportSwitchRow
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTextSize
import tv.tellyport.vpn.EmbeddedTailscaleAuthState
import tv.tellyport.vpn.normalizeIpApiIsKey

/** The pages behind Settings' tiles. */
enum class SettingsPage(@StringRes val title: Int) {
    /** Which profile each app opens with: [AppsScreen]. */
    APPS(R.string.apps_2),
    COUNTRY_CHECK(R.string.turning_on),
    TURNING_OFF(R.string.turning_off),
    /** Who shares their connection, and who's been asked: [FriendsScreen]. */
    FRIENDS(R.string.friends),
    VPN(R.string.vpn_accounts),
    MAIN_SCREEN(R.string.main_screen),
    SETUP(R.string.setup),
    PHONE(R.string.phone_and_backup),
    ABOUT(R.string.about)
}

/**
 * Settings: a tile for each page, showing what it's set to, or with [page] that page.
 * [SettingsPage.APPS] and [SettingsPage.FRIENDS] are screens of their own.
 */
@Composable
fun SettingsScreen(
    state: TellyportUiState,
    page: SettingsPage?,
    onOpenPage: (SettingsPage) -> Unit = {},
    /** The page just closed: its tile takes focus, so the remote is back where it was. */
    focusTile: SettingsPage = SettingsPage.APPS,
    versionCode: Int = BuildConfig.VERSION_CODE,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpenDeveloperOptions: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestLocationPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestVpnPermission: () -> Unit = {},
    onRequestShizukuPermission: () -> Unit,
    onOpenShizuku: () -> Unit,
    onOpenTailscale: () -> Unit,
    onSignInMullvad: (String) -> Unit = {},
    onSignOutMullvad: () -> Unit = {},
    onAddMullvadProfile: () -> Unit = {},
    onSignInNordVpn: (String) -> Unit = {},
    onSignOutNordVpn: () -> Unit = {},
    onAddNordVpnProfile: () -> Unit = {},
    onUpdateAutoDisconnect: (Boolean, Int) -> Unit,
    onToggleTurnOffWhenAppCloses: (Boolean) -> Unit = {},
    onToggleTurnOffWhenUnmappedAppOpens: (Boolean) -> Unit = {},
    onToggleVerifyEgressCountry: (Boolean) -> Unit,
    onToggleBlockOnFailedCountryCheck: (Boolean) -> Unit = {},
    onSetSkipReputationPolicy: (tv.tellyport.data.IpSkipPolicy) -> Unit = {},
    onSetSkipStreamingPolicy: (tv.tellyport.data.IpSkipPolicy) -> Unit = {},
    onSetIpApiIsKey: (String?) -> Unit = {},
    onToggleUseLocalConnectionInRightCountry: (Boolean) -> Unit = {},
    onToggleCloseIncompatibleAppsOnSwitch: (Boolean) -> Unit = {},
    onToggleRequestLocationAfterConnect: (Boolean) -> Unit = {},
    onToggleSetTimeZoneWithShizuku: (Boolean) -> Unit = {},
    onToggleOpenAppsOnTap: (Boolean) -> Unit = {},
    onToggleStatusField: (StatusField, Boolean) -> Unit = { _, _ -> },
    onToggleShowExitCountry: (Boolean) -> Unit = {},
    onToggleShowIpReputation: (Boolean) -> Unit = {},
    onToggleShowIpStreaming: (Boolean) -> Unit = {},
    onToggleShowSpeedQuality: (Boolean) -> Unit = {},
    onToggleUseIpv6: (Boolean) -> Unit = {},
    onRateServer: (String, tv.tellyport.data.ServerRating?) -> Unit = { _, _ -> },
    onClearAllServerRatings: () -> Unit = {},
    onToggleCheckForUpdates: (Boolean) -> Unit = {},
    onCheckForUpdatesNow: () -> Unit = {},
    onOpenPlayStore: () -> Unit = {},
    onGetTellypad: () -> Unit = {},
    onSignInEmbeddedTailscale: (String?) -> Unit,
    onSignOutEmbeddedTailscale: () -> Unit,
    onRenewEmbeddedTailscale: () -> Unit = {},
    onAddProfileForExitNode: (tv.tellyport.vpn.TailscaleExitNode) -> Unit = {},
    onAddProfilesForExitNodes: () -> Unit = {},
    /** Now, for whether Built-in Tailscale's sign-in ends soon; fixed in tests. */
    nowEpochMs: Long = System.currentTimeMillis(),
    onTestTailscaleConnect: () -> Unit,
    onTestTailscaleDisconnect: () -> Unit,
    onResetDefaultProfiles: () -> Unit,
    onDismissBanner: () -> Unit,
    onStartPhoneEntry: () -> Unit = {},
    onStopPhoneEntry: () -> Unit = {},
    onConfirmPhoneBackup: () -> Unit = {},
    onDiscardPhoneBackup: () -> Unit = {},
    onClearReceivedPhoneConfigs: () -> Unit = {},
    onUseReceivedPhoneConfigInProfile: (WireGuardConfigFile) -> Unit = {},
    onUploadConfigFiles: () -> Unit = {},
    onSaveBackup: () -> Unit = {},
    onRestoreBackup: () -> Unit = {},
    onSendBugReport: () -> Unit = {},
    onSignInCloudSync: () -> Unit = {},
    onSignOutCloudSync: () -> Unit = {},
    onDeleteCloudAccount: () -> Unit = {},
    onSyncCloudNow: () -> Unit = {},
    onToggleSyncVpnSecrets: (Boolean) -> Unit = {},
    onAnswerVpnSync: (Boolean) -> Unit = {},
    onDismissCloudSyncSetup: () -> Unit = {},
    initiallyShowDeveloperInfo: Boolean = false
) {
    // Each page scrolls on its own, from its top.
    key(page) {
        SettingsPageFrame(
            title = stringResource(page?.title ?: R.string.settings),
            bannerMessage = state.bannerMessage,
            onBack = onBack,
            onDismissBanner = onDismissBanner,
            onRefresh = onRefresh.takeIf { page == SettingsPage.SETUP }
        ) {
            when (page) {
                null, SettingsPage.APPS, SettingsPage.FRIENDS -> SettingsTiles(
                    state = state,
                    versionCode = versionCode,
                    focusTile = focusTile,
                    onOpen = onOpenPage
                )

                SettingsPage.SETUP -> SetupChecklistCard(
                    state = state,
                    onOpenDeveloperOptions = onOpenDeveloperOptions,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                    onRequestLocationPermission = onRequestLocationPermission,
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onRequestVpnPermission = onRequestVpnPermission,
                    onRequestShizukuPermission = onRequestShizukuPermission,
                    onOpenShizuku = onOpenShizuku,
                    onSetUpVpn = { onOpenPage(SettingsPage.VPN) },
                    onSignInCloudSync = onSignInCloudSync,
                    onSyncCloudNow = onSyncCloudNow,
                    onDismissCloudSyncSetup = onDismissCloudSyncSetup,
                    onEnableSyncVpnSecrets = { onToggleSyncVpnSecrets(true) }
                )

                SettingsPage.VPN -> {
                    val vpnAllowed = hasBuiltInVpnPermission(state)
                    var moveFocusAfterAllow by rememberSaveable { mutableStateOf(false) }
                    val nextFocusRequester = remember { FocusRequester() }
                    LaunchedEffect(vpnAllowed, moveFocusAfterAllow) {
                        if (vpnAllowed && moveFocusAfterAllow) {
                            moveFocusAfterAllow = false
                            withFrameNanos { }
                            runCatching { nextFocusRequester.requestFocus() }
                                .onFailure { TellyportLog.event("vpn: Couldn't focus Mullvad after Allow VPN: %s", safe(it.javaClass.simpleName)) }
                        }
                    }
                    if (!vpnAllowed) {
                        SetupCard(title = stringResource(R.string.allow_vpn)) {
                            AllowVpnSection(
                                onRequestVpnPermission = {
                                    moveFocusAfterAllow = true
                                    onRequestVpnPermission()
                                }
                            )
                        }
                    }
                    SetupCard(title = stringResource(R.string.mullvad)) {
                        MullvadSection(
                            state = state,
                            firstActionModifier = Modifier.focusRequester(nextFocusRequester),
                            onSignIn = onSignInMullvad,
                            onSignOut = onSignOutMullvad,
                            onAddProfile = onAddMullvadProfile,
                            onSendFromPhone = { onOpenPage(SettingsPage.PHONE) }
                        )
                    }
                    SetupCard(title = stringResource(R.string.nordvpn)) {
                        NordVpnSection(
                            state = state,
                            onSignIn = onSignInNordVpn,
                            onSignOut = onSignOutNordVpn,
                            onAddProfile = onAddNordVpnProfile,
                            onSendFromPhone = { onOpenPage(SettingsPage.PHONE) }
                        )
                    }
                    // Only builds that include Tailscale offer it: a card saying it's missing is noise.
                    if (state.embeddedTailscaleStatus.authState != EmbeddedTailscaleAuthState.Unavailable) {
                        SetupCard(title = stringResource(R.string.built_in_tailscale)) {
                            BuiltInTailscaleSection(
                                state = state,
                                onSignIn = onSignInEmbeddedTailscale,
                                onSignOut = onSignOutEmbeddedTailscale,
                                onSignInAgain = onRenewEmbeddedTailscale,
                                onAddProfileForExitNode = onAddProfileForExitNode,
                                onAddProfilesForExitNodes = onAddProfilesForExitNodes,
                                nowEpochMs = nowEpochMs
                            )
                        }
                    }
                    SetupCard(title = stringResource(R.string.wireguard)) {
                        WireGuardSection(
                            state = state,
                            onSendFromPhone = { onOpenPage(SettingsPage.PHONE) },
                            onUploadConfigFiles = onUploadConfigFiles,
                            onClearReceivedConfigs = onClearReceivedPhoneConfigs,
                            onUseConfigInProfile = onUseReceivedPhoneConfigInProfile
                        )
                    }
                    if (state.serverRatings.isNotEmpty()) {
                        SetupCard(title = stringResource(R.string.rated_servers_section)) {
                            RatedServersSection(
                                ratings = state.serverRatings,
                                profiles = state.profiles,
                                onRateServer = onRateServer,
                                onClearAll = onClearAllServerRatings
                            )
                        }
                    }
                    SetupCard {
                        TellyportSwitchRow(
                            title = stringResource(R.string.use_ipv6),
                            detail = stringResource(R.string.use_ipv6_detail),
                            checked = state.useIpv6,
                            onCheckedChange = onToggleUseIpv6
                        )
                    }
                }

                SettingsPage.TURNING_OFF -> TurningOffPage(
                    state,
                    onUpdateAutoDisconnect,
                    onToggleTurnOffWhenAppCloses,
                    onToggleTurnOffWhenUnmappedAppOpens
                )

                SettingsPage.COUNTRY_CHECK -> SetupCard {
                    TellyportSwitchRow(
                        title = stringResource(R.string.check_the_vpn_s_country_before),
                        detail = stringResource(R.string.asks_api_country_is_if_the),
                        checked = state.verifyEgressCountry,
                        onCheckedChange = onToggleVerifyEgressCountry
                    )
                    if (state.verifyEgressCountry) {
                        TellyportSwitchRow(
                            title = stringResource(R.string.use_local_in_right_country),
                            detail = stringResource(R.string.use_local_in_right_country_detail),
                            checked = state.useLocalConnectionInRightCountry,
                            onCheckedChange = onToggleUseLocalConnectionInRightCountry
                        )
                        TellyportSwitchRow(
                            title = stringResource(R.string.block_on_failed_country_check),
                            detail = stringResource(R.string.block_on_failed_country_check_detail),
                            checked = state.blockOnFailedCountryCheck,
                            onCheckedChange = onToggleBlockOnFailedCountryCheck
                        )
                        Text(
                            text = stringResource(R.string.skip_reputation_policy),
                            color = TellyportColors.TextSecondary,
                            fontSize = TellyportTextSize.Secondary
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            tv.tellyport.data.IpSkipPolicy.entries.forEach { policy ->
                                TellyportSelectableChip(
                                    label = stringResource(ipSkipPolicyLabel(policy)),
                                    selected = state.skipReputationPolicy == policy,
                                    onClick = { onSetSkipReputationPolicy(policy) }
                                )
                            }
                        }
                        Text(
                            text = stringResource(R.string.skip_streaming_policy),
                            color = TellyportColors.TextSecondary,
                            fontSize = TellyportTextSize.Secondary
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            tv.tellyport.data.IpSkipPolicy.entries.forEach { policy ->
                                TellyportSelectableChip(
                                    label = stringResource(ipSkipPolicyLabel(policy)),
                                    selected = state.skipStreamingPolicy == policy,
                                    onClick = { onSetSkipStreamingPolicy(policy) }
                                )
                            }
                        }
                        IpApiIsKeySection(
                            configured = state.ipApiIsKeyConfigured,
                            onSave = onSetIpApiIsKey
                        )
                    }
                    TellyportSwitchRow(
                        title = stringResource(R.string.close_incompatible_apps_on_switch),
                        detail = stringResource(R.string.close_incompatible_apps_on_switch_detail),
                        checked = state.closeIncompatibleAppsOnSwitch,
                        onCheckedChange = onToggleCloseIncompatibleAppsOnSwitch
                    )
                    TellyportSwitchRow(
                        title = stringResource(R.string.request_location_after_connect),
                        detail = stringResource(R.string.request_location_after_connect_detail),
                        checked = state.requestLocationAfterConnect,
                        onCheckedChange = onToggleRequestLocationAfterConnect
                    )
                    TellyportSwitchRow(
                        title = stringResource(R.string.set_time_zone_with_shizuku),
                        detail = stringResource(R.string.set_time_zone_with_shizuku_detail),
                        checked = state.setTimeZoneWithShizuku,
                        onCheckedChange = onToggleSetTimeZoneWithShizuku
                    )
                }

                SettingsPage.MAIN_SCREEN -> MainScreenPage(
                    state = state,
                    onToggleOpenAppsOnTap = onToggleOpenAppsOnTap,
                    onToggleStatusField = onToggleStatusField,
                    onToggleShowExitCountry = onToggleShowExitCountry,
                    onToggleShowIpReputation = onToggleShowIpReputation,
                    onToggleShowIpStreaming = onToggleShowIpStreaming,
                    onToggleShowSpeedQuality = onToggleShowSpeedQuality
                )

                SettingsPage.PHONE -> {
                    StopPhonePageOnLeaving(onStopPhoneEntry)
                    if (state.cloudSyncAvailable) {
                        SetupCard(title = stringResource(R.string.cloud_sync)) {
                            CloudSyncSection(
                                state = state,
                                onSignIn = onSignInCloudSync,
                                onSignOut = onSignOutCloudSync,
                                onDeleteAccount = onDeleteCloudAccount,
                                onSyncNow = onSyncCloudNow,
                                onToggleSyncVpnSecrets = onToggleSyncVpnSecrets,
                                onAnswerVpnSync = onAnswerVpnSync
                            )
                        }
                    }
                    if (isTelevision()) {
                        SetupCard(title = stringResource(R.string.send_from_your_phone)) {
                            PhoneEntrySection(
                                phoneEntry = state.phoneEntry,
                                pendingBackup = state.pendingPhoneBackup,
                                receivedConfigs = state.receivedPhoneConfigs,
                                onStart = onStartPhoneEntry,
                                onStop = onStopPhoneEntry,
                                onConfirmBackup = onConfirmPhoneBackup,
                                onDiscardBackup = onDiscardPhoneBackup,
                                onClearReceivedConfigs = onClearReceivedPhoneConfigs,
                                onUseConfigInProfile = onUseReceivedPhoneConfigInProfile
                            )
                        }
                    } else {
                        SetupCard(title = stringResource(R.string.wireguard_configs_title)) {
                            Text(
                                text = stringResource(R.string.wireguard_add_configs_local),
                                color = TellyportColors.TextSecondary,
                                fontSize = TellyportTextSize.Secondary
                            )
                            TellyportSecondaryButton(
                                text = stringResource(R.string.wireguard_upload_config),
                                icon = Icons.Rounded.UploadFile,
                                onClick = onUploadConfigFiles
                            )
                            UnmatchedConfigsSection(
                                receivedConfigs = state.receivedPhoneConfigs,
                                onClearReceivedConfigs = onClearReceivedPhoneConfigs,
                                onUseConfigInProfile = onUseReceivedPhoneConfigInProfile
                            )
                        }
                    }
                    SetupCard(title = stringResource(R.string.backup)) {
                        BackupSection(
                            onReset = onResetDefaultProfiles,
                            onSaveBackup = onSaveBackup,
                            onRestoreBackup = onRestoreBackup,
                            pendingBackup = state.pendingPhoneBackup,
                            onConfirmBackup = onConfirmPhoneBackup,
                            onDiscardBackup = onDiscardPhoneBackup
                        )
                    }
                }

                SettingsPage.ABOUT -> {
                    // A TV with nothing to share to offers the bug report on the phone page.
                    StopPhonePageOnLeaving(onStopPhoneEntry)
                    AboutPage(
                        state = state,
                        versionCode = versionCode,
                        initiallyShowDeveloperInfo = initiallyShowDeveloperInfo,
                        onToggleCheckForUpdates = onToggleCheckForUpdates,
                        onCheckForUpdatesNow = onCheckForUpdatesNow,
                        onOpenPlayStore = onOpenPlayStore,
                        onGetTellypad = onGetTellypad,
                        onSendBugReport = onSendBugReport,
                        onStartPhoneEntry = onStartPhoneEntry,
                        onStopPhoneEntry = onStopPhoneEntry,
                        onOpenTailscale = onOpenTailscale,
                        onTestTailscaleConnect = onTestTailscaleConnect,
                        onTestTailscaleDisconnect = onTestTailscaleDisconnect
                    )
                }
            }
        }
    }
}

/**
 * The phone page runs while the page showing its code is open, including while another app
 * opened from there is in front (WG Tunnel, to import a config the phone sent), so the phone can
 * send the next one; it stops when the page closes, or on its own timeout.
 */
@Composable
private fun StopPhonePageOnLeaving(onStop: () -> Unit) {
    DisposableEffect(Unit) { onDispose { onStop() } }
}

/** A Settings page's title with Back, then any message, then its content, scrolling together. */
@Composable
internal fun SettingsPageFrame(
    title: String,
    bannerMessage: String?,
    onBack: () -> Unit,
    onDismissBanner: () -> Unit,
    onRefresh: (() -> Unit)?,
    content: @Composable () -> Unit
) {
    val margin = if (LocalConfiguration.current.screenWidthDp < 600) 20.dp else 28.dp
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TellyportColors.Background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = margin, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TellyportSecondaryButton(
                text = stringResource(R.string.back),
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                onClick = onBack
            )
            Text(
                text = title,
                color = TellyportColors.TextPrimary,
                fontSize = TellyportTextSize.Title,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (onRefresh != null) {
                TellyportSecondaryButton(
                    text = stringResource(R.string.refresh),
                    icon = Icons.Rounded.Refresh,
                    onClick = onRefresh
                )
            }
        }
        SettingsBanner(bannerMessage, onDismissBanner)
        content()
    }
}

/** What just happened, until dismissed. */
@Composable
internal fun SettingsBanner(message: String?, onDismiss: () -> Unit) {
    if (message.isNullOrBlank()) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(TellyportColors.InfoContainer)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = message,
            color = TellyportColors.TextPrimary,
            fontSize = TellyportTextSize.Secondary,
            modifier = Modifier.weight(1f)
        )
        TellyportSecondaryButton(text = stringResource(R.string.dismiss), onClick = onDismiss)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TurningOffPage(
    state: TellyportUiState,
    onUpdateAutoDisconnect: (Boolean, Int) -> Unit,
    onToggleTurnOffWhenAppCloses: (Boolean) -> Unit,
    onToggleTurnOffWhenUnmappedAppOpens: (Boolean) -> Unit
) = SetupCard {
    val autoSwitchEnabled = tv.tellyport.accessibility.AccessibilityServiceState.isSupported &&
        state.permissionStatus.isAccessibilityEnabled
    if (tv.tellyport.accessibility.AccessibilityServiceState.isSupported) {
        TellyportSwitchRow(
            title = stringResource(R.string.turn_off_when_unmapped_app_opens),
            detail = stringResource(
                if (autoSwitchEnabled) {
                    R.string.turn_off_when_unmapped_app_opens_detail
                } else {
                    R.string.turn_off_when_unmapped_app_opens_detail_without_auto_switch
                }
            ),
            checked = state.autoDisconnectSettings.whenUnmappedAppOpens,
            onCheckedChange = onToggleTurnOffWhenUnmappedAppOpens
        )
    }
    TellyportSwitchRow(
        title = stringResource(R.string.turn_off_after_a_while_on),
        detail = stringResource(
            if (autoSwitchEnabled) {
                R.string.stops_the_vpn_and_the_set
            } else {
                R.string.stops_the_vpn_and_the_set_without_auto_switch
            }
        ),
        checked = state.autoDisconnectSettings.enabled,
        onCheckedChange = { enabled ->
            onUpdateAutoDisconnect(enabled, state.autoDisconnectSettings.gracePeriodSeconds)
        }
    )
    val shizukuReady = state.shizukuStatus.isReady
    TellyportSwitchRow(
        title = stringResource(R.string.turn_off_when_you_close_the_app),
        detail = stringResource(
            when {
                shizukuReady -> R.string.turn_off_when_you_close_the_app_detail
                state.shizukuStatus.isInstalled -> R.string.turn_off_when_you_close_the_app_start_shizuku
                else -> R.string.turn_off_when_you_close_the_app_install_shizuku
            }
        ),
        checked = shizukuReady && state.autoDisconnectSettings.whenAppCloses,
        onCheckedChange = onToggleTurnOffWhenAppCloses,
        enabled = shizukuReady
    )
    Text(
        text = stringResource(R.string.wait_before_turning_off),
        color = TellyportColors.TextSecondary,
        fontSize = TellyportTextSize.Secondary
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        AUTO_DISCONNECT_SECONDS.forEach { seconds ->
            TellyportSelectableChip(
                label = formatGracePeriod(seconds),
                selected = state.autoDisconnectSettings.gracePeriodSeconds == seconds,
                onClick = { onUpdateAutoDisconnect(state.autoDisconnectSettings.enabled, seconds) }
            )
        }
    }
}

private val AUTO_DISCONNECT_SECONDS = listOf(15, 30, 60, 120, 300)

@Composable
internal fun formatGracePeriod(seconds: Int): String =
    if (seconds >= 60 && seconds % 60 == 0) {
        stringResource(R.string.grace_period_minutes, seconds / 60)
    } else {
        stringResource(R.string.grace_period_seconds, seconds)
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MainScreenPage(
    state: TellyportUiState,
    onToggleOpenAppsOnTap: (Boolean) -> Unit,
    onToggleStatusField: (StatusField, Boolean) -> Unit,
    onToggleShowExitCountry: (Boolean) -> Unit,
    onToggleShowIpReputation: (Boolean) -> Unit,
    onToggleShowIpStreaming: (Boolean) -> Unit,
    onToggleShowSpeedQuality: (Boolean) -> Unit
) = SetupCard {
    TellyportSwitchRow(
        title = stringResource(R.string.open_apps_by_tapping_them),
        detail = stringResource(R.string.open_apps_by_tapping_them_detail),
        checked = state.openAppsOnTap,
        onCheckedChange = onToggleOpenAppsOnTap
    )
    Text(
        text = stringResource(R.string.top_bar_shows),
        color = TellyportColors.TextSecondary,
        fontSize = TellyportTextSize.Secondary
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        StatusField.entries.forEach { field ->
            val shown = field in state.statusFields
            TellyportSelectableChip(
                label = stringResource(statusFieldLabel(field)),
                selected = shown,
                onClick = { onToggleStatusField(field, !shown) }
            )
            if (field == StatusField.POSTCODE) {
                TellyportSelectableChip(
                    label = stringResource(R.string.status_field_country),
                    selected = state.showExitCountry,
                    onClick = { onToggleShowExitCountry(!state.showExitCountry) }
                )
            }
        }
        TellyportSelectableChip(
            label = stringResource(R.string.status_field_reputation),
            selected = state.showIpReputation,
            onClick = { onToggleShowIpReputation(!state.showIpReputation) }
        )
        TellyportSelectableChip(
            label = stringResource(R.string.status_field_streaming),
            selected = state.showIpStreaming,
            onClick = { onToggleShowIpStreaming(!state.showIpStreaming) }
        )
        TellyportSelectableChip(
            label = stringResource(R.string.status_field_speed),
            selected = state.showSpeedQuality,
            onClick = { onToggleShowSpeedQuality(!state.showSpeedQuality) }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AboutPage(
    state: TellyportUiState,
    versionCode: Int,
    initiallyShowDeveloperInfo: Boolean,
    onToggleCheckForUpdates: (Boolean) -> Unit,
    onCheckForUpdatesNow: () -> Unit,
    onOpenPlayStore: () -> Unit,
    onGetTellypad: () -> Unit,
    onSendBugReport: () -> Unit,
    onStartPhoneEntry: () -> Unit,
    onStopPhoneEntry: () -> Unit,
    onOpenTailscale: () -> Unit,
    onTestTailscaleConnect: () -> Unit,
    onTestTailscaleDisconnect: () -> Unit
) {
    var showDeveloperInfo by rememberSaveable { mutableStateOf(initiallyShowDeveloperInfo) }
    SetupCard(title = stringResource(R.string.version, versionCode)) {
        TellyportSwitchRow(
            title = stringResource(R.string.check_for_app_updates),
            detail = stringResource(R.string.check_for_app_updates_detail),
            checked = state.checkForUpdates,
            onCheckedChange = onToggleCheckForUpdates
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TellyportSecondaryButton(
                text = stringResource(R.string.open_play_store),
                icon = Icons.Rounded.SystemUpdate,
                onClick = onOpenPlayStore
            )
            TellyportSecondaryButton(
                text = stringResource(R.string.check_now),
                icon = Icons.Rounded.Refresh,
                onClick = onCheckForUpdatesNow
            )
        }
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TellyportSecondaryButton(
            text = stringResource(R.string.get_tellypad),
            icon = Icons.Rounded.Tv,
            onClick = onGetTellypad
        )
        TellyportSecondaryButton(
            text = stringResource(R.string.send_bug_report),
            icon = Icons.Rounded.BugReport,
            onClick = onSendBugReport
        )
        TellyportSecondaryButton(
            text = stringResource(if (showDeveloperInfo) R.string.hide_developer_info else R.string.show_developer_info),
            icon = if (showDeveloperInfo) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            onClick = { showDeveloperInfo = !showDeveloperInfo }
        )
    }
    if (state.showBugReportQr) {
        SetupCard(title = stringResource(R.string.bug_report_qr_title)) {
            BugReportQrSection(
                phoneEntry = state.phoneEntry,
                onRetry = onStartPhoneEntry,
                onStop = onStopPhoneEntry
            )
        }
    }
    if (showDeveloperInfo) {
        DeveloperInfoSection(
            state = state,
            onOpenTailscale = onOpenTailscale,
            onTestTailscaleConnect = onTestTailscaleConnect,
            onTestTailscaleDisconnect = onTestTailscaleDisconnect
        )
    }
}

@Composable
private fun SyncVpnDialog(onAnswer: (Boolean) -> Unit, onDismiss: () -> Unit) {
    val yes = remember { FocusRequester() }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        SyncVpnQuestion(onAnswer, yes)
    }
    LaunchedEffect(Unit) {
        runCatching { yes.requestFocus() }.exceptionOrNull()?.let {
            TellyportLog.event("ui: Couldn't focus the sync question: %s", safe(it.javaClass.simpleName))
        }
    }
}

/** The dialog's content, on its own for screenshots. */
@Composable
internal fun SyncVpnQuestion(onAnswer: (Boolean) -> Unit, yes: FocusRequester = remember { FocusRequester() }) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(TellyportColors.Surface)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.cloud_sync_vpn_question),
            color = TellyportColors.TextPrimary,
            fontSize = TellyportTextSize.Heading,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = stringResource(R.string.cloud_sync_vpn_question_detail),
            color = TellyportColors.TextSecondary,
            fontSize = TellyportTextSize.Secondary
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TellyportSecondaryButton(
                text = stringResource(R.string.yes),
                onClick = { onAnswer(true) },
                modifier = Modifier.focusRequester(yes)
            )
            TellyportSecondaryButton(text = stringResource(R.string.no), onClick = { onAnswer(false) })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CloudSyncSection(
    state: TellyportUiState,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onDeleteAccount: () -> Unit,
    onSyncNow: () -> Unit,
    onToggleSyncVpnSecrets: (Boolean) -> Unit,
    onAnswerVpnSync: (Boolean) -> Unit
) {
    val user = state.cloudSyncUser
    // Asked only once synced: until then, another device's answer may not have arrived.
    var askedLater by rememberSaveable(user?.uid) { mutableStateOf(false) }
    if (user != null && !state.vpnSyncAnswered && !askedLater && state.cloudSyncStatus is SyncStatus.Synced) {
        SyncVpnDialog(
            onAnswer = {
                askedLater = true
                onAnswerVpnSync(it)
            },
            onDismiss = { askedLater = true }
        )
    }
    if (user == null) {
        Text(
            text = stringResource(R.string.cloud_sync_about),
            color = TellyportColors.TextSecondary,
            fontSize = TellyportTextSize.Secondary
        )
        TellyportSecondaryButton(
            text = stringResource(R.string.cloud_sync_sign_in),
            icon = Icons.Rounded.CloudSync,
            onClick = onSignIn
        )
    } else {
        val accountLine = user.email?.takeIf { it.isNotBlank() }?.let {
            stringResource(R.string.cloud_sync_signed_in_as, it)
        } ?: stringResource(R.string.cloud_sync_signed_in)
        val statusText = when (state.cloudSyncStatus) {
            SyncStatus.Idle -> null
            SyncStatus.Syncing -> stringResource(R.string.cloud_sync_status_syncing)
            is SyncStatus.Synced -> stringResource(R.string.cloud_sync_status_synced)
            SyncStatus.Failed -> stringResource(R.string.cloud_sync_status_failed)
        }
        val statusColor = when (state.cloudSyncStatus) {
            is SyncStatus.Synced -> TellyportColors.Success
            SyncStatus.Failed -> TellyportColors.Warning
            else -> TellyportColors.TextSecondary
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = accountLine,
                color = TellyportColors.TextPrimary,
                fontSize = TellyportTextSize.Body
            )
            if (statusText != null) {
                Text(
                    text = statusText,
                    color = statusColor,
                    fontSize = TellyportTextSize.Secondary
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TellyportSecondaryButton(
                text = stringResource(R.string.cloud_sync_now),
                icon = Icons.Rounded.Sync,
                onClick = onSyncNow
            )
            TellyportSecondaryButton(
                text = stringResource(R.string.cloud_sync_sign_out),
                icon = Icons.AutoMirrored.Rounded.Logout,
                onClick = onSignOut
            )
            TellyportConfirmButton(
                text = stringResource(R.string.cloud_sync_delete_account),
                confirmText = stringResource(R.string.cloud_sync_delete_account_confirm),
                icon = Icons.Rounded.Delete,
                onConfirm = onDeleteAccount
            )
        }
        TellyportSwitchRow(
            title = stringResource(R.string.cloud_sync_vpn_secrets),
            detail = stringResource(R.string.cloud_sync_vpn_secrets_detail),
            checked = state.syncVpnSecrets,
            onCheckedChange = onToggleSyncVpnSecrets
        )
        if (state.vpnSyncGap != null && state.cloudSyncStatus is SyncStatus.Synced) {
            Text(
                text = stringResource(
                    when (state.vpnSyncGap) {
                        VpnSyncGap.TURN_ON_HERE -> R.string.cloud_sync_vpn_missing_here
                        VpnSyncGap.OTHER_DEVICE -> R.string.cloud_sync_vpn_missing_other_device
                    }
                ),
                color = TellyportColors.Warning,
                fontSize = TellyportTextSize.Secondary
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IpApiIsKeySection(
    configured: Boolean,
    onSave: (String?) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var input by rememberSaveable { mutableStateOf("") }
    var pasteError by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.ipapi_is_key_hint),
            color = TellyportColors.TextSecondary,
            fontSize = TellyportTextSize.Secondary
        )
        if (configured) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                StatusPill(
                    label = stringResource(R.string.ipapi_is_key_saved),
                    active = true
                )
                TellyportSecondaryButton(
                    text = stringResource(R.string.ipapi_is_key_remove),
                    icon = Icons.Rounded.Delete,
                    onClick = { onSave(null) }
                )
            }
        } else {
            TellyportTextField(
                value = input,
                onValueChange = {
                    input = it
                    pasteError = false
                },
                label = stringResource(R.string.ipapi_is_key_label),
                placeholder = "ro_…",
                isSecret = true
            )
            if (pasteError) {
                Text(
                    text = stringResource(R.string.no_ipapi_is_key_on_clipboard),
                    color = TellyportColors.Warning,
                    fontSize = TellyportTextSize.Secondary
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TellyportSecondaryButton(
                    text = stringResource(R.string.save_key),
                    icon = Icons.Rounded.VpnKey,
                    enabled = input.isNotBlank(),
                    onClick = {
                        val normalized = normalizeIpApiIsKey(input)
                        onSave(input)
                        if (normalized != null) {
                            input = ""
                            pasteError = false
                        }
                    }
                )
                TellyportSecondaryButton(
                    text = stringResource(R.string.paste),
                    icon = Icons.Rounded.ContentPaste,
                    onClick = {
                        val pasted = clipboard.getText()?.text
                        val normalized = normalizeIpApiIsKey(pasted)
                        if (normalized != null) {
                            input = ""
                            pasteError = false
                            onSave(normalized)
                        } else {
                            pasteError = true
                        }
                    }
                )
            }
        }
    }
}

/**
 * Lists rated VPN servers so the user can review, flip Good/Bad, or clear ratings (especially
 * Bad servers that Tellyport skips automatically). Used in both Settings -> VPN and ProfileEditorScreen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RatedServersSection(
    ratings: Map<String, tv.tellyport.data.ServerRating>,
    profiles: List<tv.tellyport.data.RegionalProfile>,
    onRateServer: (String, tv.tellyport.data.ServerRating?) -> Unit,
    onClearAll: (() -> Unit)? = null
) {
    val profileNames = remember(profiles) { profiles.associate { it.id to it.name } }
    val sorted = remember(ratings) {
        ratings.entries.sortedWith(
            compareBy<Map.Entry<String, tv.tellyport.data.ServerRating>> {
                if (it.value == tv.tellyport.data.ServerRating.BAD) 0 else 1
            }.thenBy { it.key }
        )
    }
    Text(
        text = stringResource(R.string.rated_servers_hint),
        color = TellyportColors.TextSecondary,
        fontSize = TellyportTextSize.Secondary
    )
    sorted.forEach { (key, rating) ->
        val isGood = rating == tv.tellyport.data.ServerRating.GOOD
        val isBad = rating == tv.tellyport.data.ServerRating.BAD
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = formatServerRatingLabel(key, profileNames),
                    color = TellyportColors.TextPrimary,
                    fontSize = TellyportTextSize.Secondary,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = stringResource(if (isGood) R.string.server_rating_good else R.string.server_rating_bad),
                    color = if (isGood) TellyportColors.Success else TellyportColors.Danger,
                    fontSize = TellyportTextSize.Label
                )
            }
            TellyportSecondaryButton(
                text = "",
                icon = Icons.Rounded.ThumbDown,
                iconContentDescription = stringResource(R.string.server_rating_mark_bad),
                containerColor = if (isBad) TellyportColors.DangerContainer else TellyportColors.SurfaceElevated,
                borderColor = if (isBad) TellyportColors.Danger else TellyportColors.BorderSubtle,
                contentColor = if (isBad) TellyportColors.Danger else TellyportColors.TextPrimary,
                onClick = { onRateServer(key, if (isBad) null else tv.tellyport.data.ServerRating.BAD) }
            )
            TellyportSecondaryButton(
                text = "",
                icon = Icons.Rounded.ThumbUp,
                iconContentDescription = stringResource(R.string.server_rating_mark_good),
                containerColor = if (isGood) TellyportColors.SuccessContainer else TellyportColors.SurfaceElevated,
                borderColor = if (isGood) TellyportColors.Success else TellyportColors.BorderSubtle,
                contentColor = if (isGood) TellyportColors.Success else TellyportColors.TextPrimary,
                onClick = { onRateServer(key, if (isGood) null else tv.tellyport.data.ServerRating.GOOD) }
            )
            TellyportSecondaryButton(
                text = "",
                icon = Icons.Rounded.Close,
                iconContentDescription = stringResource(R.string.server_rating_clear),
                onClick = { onRateServer(key, null) }
            )
        }
    }
    if (onClearAll != null && sorted.size > 1) {
        TellyportSecondaryButton(
            text = stringResource(R.string.server_rating_clear_all),
            icon = Icons.Rounded.Delete,
            contentColor = TellyportColors.Danger,
            onClick = onClearAll
        )
    }
}

internal fun formatServerRatingLabel(key: String, profileNames: Map<String, String>): String {
    val parts = key.split(":", limit = 4)
    if (parts.size < 3 || parts[0] != "vpn") return key
    val backend = runCatching { tv.tellyport.data.VpnBackend.valueOf(parts[1]) }.getOrNull()
    return when {
        backend == tv.tellyport.data.VpnBackend.WIREGUARD && parts.size == 4 -> {
            val profileName = profileNames[parts[2]]
            if (profileName != null) "${parts[3]} · $profileName" else "${parts[3]} · WireGuard"
        }
        backend != null -> {
            val server = key.removePrefix("vpn:${parts[1]}:")
            "$server · ${backend.displayName}"
        }
        else -> key
    }
}


