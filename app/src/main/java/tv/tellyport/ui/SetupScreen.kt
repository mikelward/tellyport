package tv.tellyport.ui

import tv.tellyport.ui.components.TellyportSwitchRow
import tv.tellyport.data.VpnBackend

import androidx.compose.material.icons.rounded.NetworkCheck

import androidx.compose.material.icons.rounded.ContentPaste

import androidx.compose.ui.platform.LocalWindowInfo

import androidx.compose.ui.platform.LocalClipboardManager

import com.mikelward.androidlog.safe
import tv.tellyport.log.TellyportLog
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import tv.tellyport.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeveloperMode
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import tv.tellyport.ui.components.QrCodeCard
import tv.tellyport.ui.components.StatusPill
import tv.tellyport.ui.components.TellyportConfirmButton
import tv.tellyport.ui.components.TellyportPrimaryButton
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.components.TellyportSelectableChip
import tv.tellyport.ui.components.TellyportTvTextField
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.vpn.EmbeddedTailscaleAuthState
import tv.tellyport.ui.theme.TellyportTextSize

/**
 * One-time setup in plain words: a checklist of what the TV needs, the settings a household might
 * change, and the VPN sign-ins. The technical readouts live in a collapsed Developer info section.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SetupScreen(
    state: TellyportUiState,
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
    onOpenWgTunnel: () -> Unit,
    onInstallWgTunnel: () -> Unit = {},
    onTestWgTunnel: () -> Unit = {},
    onSaveWgRemoteControlKey: (String) -> Unit,
    onUpdateAutoDisconnect: (Boolean, Int) -> Unit,
    onToggleTurnOffWhenAppCloses: (Boolean) -> Unit = {},
    onToggleVerifyEgressCountry: (Boolean) -> Unit,
    onToggleBlockOnFailedCountryCheck: (Boolean) -> Unit = {},
    onToggleOpenAppsOnTap: (Boolean) -> Unit = {},
    onToggleStatusField: (tv.tellyport.data.StatusField, Boolean) -> Unit = { _, _ -> },
    onToggleCheckForUpdates: (Boolean) -> Unit = {},
    onCheckForUpdatesNow: () -> Unit = {},
    onOpenPlayStore: () -> Unit = {},
    onSignInEmbeddedTailscale: (String?) -> Unit,
    onSignOutEmbeddedTailscale: () -> Unit,
    onTestTailscaleConnect: () -> Unit,
    onTestTailscaleDisconnect: () -> Unit,
    onResetDefaultProfiles: () -> Unit,
    onDismissBanner: () -> Unit,
    onStartPhoneEntry: () -> Unit = {},
    onStopPhoneEntry: () -> Unit = {},
    onConfirmPhoneBackup: () -> Unit = {},
    onDiscardPhoneBackup: () -> Unit = {},
    onCopyPhoneConfigAndOpenWgTunnel: (tv.tellyport.phone.WireGuardConfigFile) -> Unit = {},
    onClearReceivedPhoneConfigs: () -> Unit = {},
    onUseReceivedPhoneConfigInProfile: (tv.tellyport.phone.WireGuardConfigFile) -> Unit = {},
    onSendBugReport: () -> Unit = {},
    initiallyShowDeveloperInfo: Boolean = false
) {
    // The phone page runs while Setup is open, including while another app opened from here is
    // in front (WG Tunnel, to import a config the phone sent), so the phone can send the next
    // one; it stops when Setup closes, or on its own timeout.
    DisposableEffect(Unit) { onDispose { onStopPhoneEntry() } }
    val scrollState = rememberScrollState()
    var showDeveloperInfo by rememberSaveable { mutableStateOf(initiallyShowDeveloperInfo) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TellyportColors.Background)
            .verticalScroll(scrollState)
            .padding(horizontal = 28.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                TellyportSecondaryButton(
                    text = stringResource(R.string.back),
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    onClick = onBack
                )
                Text(
                    text = stringResource(R.string.setup),
                    color = TellyportColors.TextPrimary,
                    fontSize = TellyportTextSize.Title,
                    fontWeight = FontWeight.Bold
                )
            }
            TellyportSecondaryButton(
                text = stringResource(R.string.refresh),
                icon = Icons.Rounded.Refresh,
                onClick = onRefresh
            )
        }

        if (!state.bannerMessage.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(TellyportColors.InfoContainer)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = state.bannerMessage,
                    color = TellyportColors.TextPrimary,
                    fontSize = TellyportTextSize.Secondary,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(12.dp))
                TellyportSecondaryButton(text = stringResource(R.string.dismiss), onClick = onDismissBanner)
            }
        }

        SetupChecklistCard(
            state = state,
            onOpenDeveloperOptions = onOpenDeveloperOptions,
            onOpenAccessibilitySettings = onOpenAccessibilitySettings,
            onRequestLocationPermission = onRequestLocationPermission,
            onRequestNotificationPermission = onRequestNotificationPermission,
            onRequestShizukuPermission = onRequestShizukuPermission,
            onOpenShizuku = onOpenShizuku
        )

        // Only builds that include Tailscale offer it: a card saying it's missing is noise.
        if (state.embeddedTailscaleStatus.authState != EmbeddedTailscaleAuthState.Unavailable) SetupCard(title = stringResource(R.string.built_in_tailscale)) {
            BuiltInTailscaleSection(
                state = state,
                onRequestVpnPermission = onRequestVpnPermission,
                onSignIn = onSignInEmbeddedTailscale,
                onSignOut = onSignOutEmbeddedTailscale
            )
        }

        SetupCard(title = stringResource(R.string.wg_tunnel)) {
            WgTunnelSection(
                card = wgTunnelCard(state),
                installed = state.wgTunnelInstalled == true,
                savedKey = state.wgRemoteControlKey,
                canTest = state.profiles.any { it.vpnBackend == VpnBackend.WG_TUNNEL },
                hasTunnel = state.profiles.any { it.vpnBackend == VpnBackend.WG_TUNNEL && !it.tunnelName.isNullOrBlank() },
                onSave = onSaveWgRemoteControlKey,
                onOpenWgTunnel = onOpenWgTunnel,
                onInstallWgTunnel = onInstallWgTunnel,
                onTest = onTestWgTunnel
            )
        }

        SetupCard(title = stringResource(R.string.send_from_your_phone)) {
            PhoneEntrySection(
                phoneEntry = state.phoneEntry,
                pendingBackup = state.pendingPhoneBackup,
                receivedConfigs = state.receivedPhoneConfigs,
                copiedConfigs = state.copiedPhoneConfigs,
                onStart = onStartPhoneEntry,
                onStop = onStopPhoneEntry,
                onConfirmBackup = onConfirmPhoneBackup,
                onDiscardBackup = onDiscardPhoneBackup,
                onCopyConfigAndOpenWgTunnel = onCopyPhoneConfigAndOpenWgTunnel,
                onClearReceivedConfigs = onClearReceivedPhoneConfigs,
                onUseConfigInProfile = onUseReceivedPhoneConfigInProfile
            )
        }

        Text(
            text = stringResource(R.string.settings),
            color = TellyportColors.TextPrimary,
            fontSize = TellyportTextSize.Title,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 8.dp)
        )

        SetupCard(title = stringResource(R.string.turning_off)) {
            TellyportSwitchRow(
                title = stringResource(R.string.turn_off_after_a_while_on),
                detail = stringResource(R.string.stops_the_vpn_and_the_set),
                checked = state.autoDisconnectSettings.enabled,
                onCheckedChange = { enabled ->
                    onUpdateAutoDisconnect(enabled, state.autoDisconnectSettings.gracePeriodSeconds)
                }
            )
            TellyportSwitchRow(
                title = stringResource(R.string.turn_off_when_you_close_the_app),
                detail = stringResource(R.string.turn_off_when_you_close_the_app_detail),
                checked = state.autoDisconnectSettings.whenAppCloses,
                onCheckedChange = onToggleTurnOffWhenAppCloses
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

        SetupCard(title = stringResource(R.string.main_screen)) {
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
                tv.tellyport.data.StatusField.entries.forEach { field ->
                    val shown = field in state.statusFields
                    TellyportSelectableChip(
                        label = stringResource(statusFieldLabel(field)),
                        selected = shown,
                        onClick = { onToggleStatusField(field, !shown) }
                    )
                }
            }
        }

        SetupCard(title = stringResource(R.string.vpn_country_check)) {
            TellyportSwitchRow(
                title = stringResource(R.string.check_the_vpn_s_country_before),
                detail = stringResource(R.string.asks_api_country_is_if_the),
                checked = state.verifyEgressCountry,
                onCheckedChange = onToggleVerifyEgressCountry
            )
            if (state.verifyEgressCountry) {
                TellyportSwitchRow(
                    title = stringResource(R.string.block_on_failed_country_check),
                    detail = stringResource(R.string.block_on_failed_country_check_detail),
                    checked = state.blockOnFailedCountryCheck,
                    onCheckedChange = onToggleBlockOnFailedCountryCheck
                )
            }
        }

        SetupCard(title = stringResource(R.string.app_updates)) {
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
                TellyportPrimaryButton(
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

        SetupCard(title = stringResource(R.string.backup)) {
            BackupSection(onReset = onResetDefaultProfiles)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TellyportSecondaryButton(
                text = if (showDeveloperInfo) stringResource(R.string.hide_developer_info) else stringResource(R.string.show_developer_info),
                icon = if (showDeveloperInfo) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                onClick = { showDeveloperInfo = !showDeveloperInfo }
            )
            TellyportSecondaryButton(
                text = stringResource(R.string.send_bug_report),
                icon = Icons.Rounded.BugReport,
                onClick = onSendBugReport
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
}

private val AUTO_DISCONNECT_SECONDS = listOf(15, 30, 60, 120, 300)

@Composable
private fun formatGracePeriod(seconds: Int): String =
    if (seconds >= 60 && seconds % 60 == 0) {
        stringResource(R.string.grace_period_minutes, seconds / 60)
    } else {
        stringResource(R.string.grace_period_seconds, seconds)
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupChecklistCard(
    state: TellyportUiState,
    onOpenDeveloperOptions: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestLocationPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestShizukuPermission: () -> Unit,
    onOpenShizuku: () -> Unit
) {
    val steps = setupSteps(state)
    val progress = setupProgress(state)
    val permissions = state.permissionStatus
    val focusStep = remember { firstStepToFocus(state) }
    val focusRequester = remember { FocusRequester() }
    if (focusStep != null) {
        LaunchedEffect(Unit) {
            // The first unfinished step's buttons may not be laid out, or able to take focus,
            // on the first frame.
            withFrameNanos { }
            runCatching { focusRequester.requestFocus() }
                .onFailure { TellyportLog.event("setup: Couldn't focus the first unfinished setup step: %s", safe(it.javaClass.simpleName)) }
        }
    }
    fun focusFor(step: SetupStep): Modifier =
        if (step == focusStep) Modifier.focusRequester(focusRequester) else Modifier
    var showSteps by rememberSaveable { mutableStateOf(false) }
    val showsAdbStep = steps.any { (step, done) ->
        !done && step in setOf(SetupStep.MOCK_LOCATION, SetupStep.AUTO_SWITCH, SetupStep.SHIZUKU_AFTER_REBOOT)
    }

    SetupCard(
        title = if (progress.isComplete) stringResource(R.string.ready) else stringResource(R.string.get_started),
        trailing = {
            Text(
                text = stringResource(R.string.of_done, progress.done, progress.total),
                color = if (progress.isComplete) TellyportColors.Success else TellyportColors.TextSecondary,
                fontSize = TellyportTextSize.Secondary
            )
        }
    ) {
        if (progress.isComplete) {
            // Once set up, the steps are history: keep them one press away.
            TellyportSecondaryButton(
                text = if (showSteps) stringResource(R.string.hide_steps) else stringResource(R.string.show_steps),
                icon = if (showSteps) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                onClick = { showSteps = !showSteps }
            )
            if (!showSteps) return@SetupCard
        }
        if (showsAdbStep) {
            Text(
                text = stringResource(R.string.setup_tv_script_hint),
                color = TellyportColors.TextSecondary,
                fontSize = TellyportTextSize.Secondary
            )
        }
        var shownOptionalHeading = false
        steps.forEach { (step, done) ->
            if (step.optional && !shownOptionalHeading) {
                shownOptionalHeading = true
                Text(
                    text = stringResource(R.string.optional),
                    color = TellyportColors.TextSecondary,
                    fontSize = TellyportTextSize.Secondary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
            when (step) {
                SetupStep.MOCK_LOCATION -> SetupStepRow(
                    done = done,
                    title = stringResource(R.string.allow_mock_location),
                    detail = stringResource(R.string.in_developer_options_set_select_mock),
                    command = permissions.adbCommand
                ) {
                    TellyportSecondaryButton(
                        text = stringResource(R.string.developer_options),
                        modifier = focusFor(SetupStep.MOCK_LOCATION),
                        icon = Icons.Rounded.DeveloperMode,
                        onClick = onOpenDeveloperOptions
                    )
                }
                SetupStep.LOCATION -> SetupStepRow(
                    done = done,
                    title = stringResource(R.string.allow_location),
                    detail = stringResource(R.string.needed_to_set_the_tv_s)
                ) {
                    TellyportSecondaryButton(
                        text = stringResource(R.string.allow),
                        modifier = focusFor(SetupStep.LOCATION),
                        icon = Icons.Rounded.MyLocation,
                        onClick = onRequestLocationPermission
                    )
                }
                SetupStep.NOTIFICATIONS -> SetupStepRow(
                    done = done,
                    title = stringResource(R.string.allow_notifications),
                    detail = stringResource(R.string.android_shows_one_while_a_location)
                ) {
                    TellyportSecondaryButton(
                        text = stringResource(R.string.allow),
                        modifier = focusFor(SetupStep.NOTIFICATIONS),
                        icon = Icons.Rounded.Notifications,
                        onClick = onRequestNotificationPermission
                    )
                }
                SetupStep.AUTO_SWITCH -> SetupStepRow(
                    done = done,
                    title = stringResource(R.string.turn_on_auto_switch),
                    detail = stringResource(R.string.lets_tellyport_see_which_app_you),
                    command = permissions.adbAccessibilityCommand
                ) {
                    TellyportSecondaryButton(
                        text = stringResource(R.string.accessibility_settings),
                        modifier = focusFor(SetupStep.AUTO_SWITCH),
                        icon = Icons.Rounded.AccessibilityNew,
                        onClick = onOpenAccessibilitySettings
                    )
                }
                SetupStep.VPN -> SetupStepRow(
                    done = done,
                    title = stringResource(R.string.set_up_a_vpn),
                    detail = stringResource(R.string.sign_in_to_built_in_tailscale)
                )
                SetupStep.SHIZUKU -> SetupStepRow(
                    done = done,
                    title = stringResource(R.string.shizuku),
                    detail = stringResource(R.string.closes_apps_more_cleanly_before_switching)
                ) {
                    if (state.shizukuStatus.isInstalled) {
                        TellyportSecondaryButton(
                            text = stringResource(R.string.authorize),
                        modifier = focusFor(SetupStep.SHIZUKU),
                            icon = Icons.Rounded.Security,
                            onClick = onRequestShizukuPermission
                        )
                        TellyportSecondaryButton(text = stringResource(R.string.open_shizuku), onClick = onOpenShizuku)
                    }
                }
                SetupStep.SHIZUKU_AFTER_REBOOT -> SetupStepRow(
                    done = done,
                    title = stringResource(R.string.restart_shizuku_after_a_reboot),
                    detail = stringResource(R.string.lets_tellyport_turn_on_wireless_debugging),
                    command = permissions.adbWriteSecureSettingsCommand
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupStepRow(
    done: Boolean,
    title: String,
    detail: String,
    command: String? = null,
    actions: @Composable () -> Unit = {}
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = if (done) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = if (done) stringResource(R.string.done) else stringResource(R.string.to_do),
            tint = if (done) TellyportColors.Success else TellyportColors.TextMuted,
            modifier = Modifier
                .padding(top = 4.dp)
                .size(20.dp)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                color = TellyportColors.TextPrimary,
                fontSize = TellyportTextSize.Body,
                fontWeight = FontWeight.SemiBold
            )
            if (!done) {
                Text(text = detail, color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary)
                if (command != null) {
                    CommandRow(command = command)
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    actions()
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BuiltInTailscaleSection(
    state: TellyportUiState,
    onRequestVpnPermission: () -> Unit,
    onSignIn: (String?) -> Unit,
    onSignOut: () -> Unit
) {
    val embedded = state.embeddedTailscaleStatus
    val auth = embedded.authState
    var authKeyInput by remember { mutableStateOf("") }

    StatusPill(
        label = when (auth) {
            is EmbeddedTailscaleAuthState.LoggedIn -> stringResource(R.string.signed_in_as_on, auth.nodeName, auth.tailnetName)
            is EmbeddedTailscaleAuthState.NeedsLogin -> stringResource(R.string.waiting_for_you_to_sign_in)
            EmbeddedTailscaleAuthState.LoggedOut -> stringResource(R.string.signed_out)
            EmbeddedTailscaleAuthState.Unavailable -> stringResource(R.string.not_included_in_this_build)
        },
        active = embedded.isLoggedIn
    )
    if (auth == EmbeddedTailscaleAuthState.Unavailable) return

    if (auth is EmbeddedTailscaleAuthState.NeedsLogin) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val link = @Composable {
                CommandRow(
                    label = stringResource(R.string.scan_with_your_phone_or_open),
                    command = auth.authUrl
                )
            }
            if (maxWidth >= 480.dp) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    QrCodeCard(content = auth.authUrl, size = 160.dp)
                    Box(Modifier.weight(1f)) { link() }
                }
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    QrCodeCard(content = auth.authUrl, size = 160.dp)
                    link()
                }
            }
        }
    }
    if (auth is EmbeddedTailscaleAuthState.LoggedIn) {
        InfoRow(
            label = stringResource(R.string.exit_nodes),
            value = if (auth.exitNodes.isEmpty()) stringResource(R.string.none_shared_with_you) else auth.exitNodes.joinToString(", ") { it.displayLabel }
        )
    }
    if (!embedded.errorMessage.isNullOrBlank()) {
        Text(text = embedded.errorMessage, color = TellyportColors.Warning, fontSize = TellyportTextSize.Secondary)
    }
    if (!embedded.isLoggedIn) {
        TellyportTvTextField(
            value = authKeyInput,
            onValueChange = { authKeyInput = it },
            label = { Text(stringResource(R.string.auth_key_optional), color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary) },
            placeholder = { Text(stringResource(R.string.leave_blank_to_sign_in_with), color = TellyportColors.TextMuted, fontSize = TellyportTextSize.Secondary) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            containerColor = TellyportColors.Background
        )
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!embedded.vpnPermissionGranted) {
            TellyportPrimaryButton(
                text = stringResource(R.string.allow_vpn),
                icon = Icons.Rounded.Security,
                onClick = onRequestVpnPermission
            )
        }
        if (embedded.isLoggedIn) {
            TellyportSecondaryButton(text = stringResource(R.string.sign_out), onClick = onSignOut)
        } else {
            TellyportPrimaryButton(
                text = stringResource(R.string.sign_in),
                icon = Icons.Rounded.VpnKey,
                onClick = { onSignIn(authKeyInput.ifBlank { null }) }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WgTunnelSection(
    card: WgTunnelCard,
    installed: Boolean,
    savedKey: String,
    canTest: Boolean,
    hasTunnel: Boolean,
    onSave: (String) -> Unit,
    onOpenWgTunnel: () -> Unit,
    onInstallWgTunnel: () -> Unit,
    onTest: () -> Unit
) {
    if (card == WgTunnelCard.INSTALL) {
        Text(
            text = stringResource(R.string.wg_tunnel_not_installed),
            color = TellyportColors.TextSecondary,
            fontSize = TellyportTextSize.Secondary
        )
        TellyportPrimaryButton(
            text = stringResource(R.string.install_wg_tunnel),
            icon = Icons.Rounded.Download,
            onClick = onInstallWgTunnel
        )
        return
    }
    val clipboard = LocalClipboardManager.current
    var keyInput by remember(savedKey) { mutableStateOf(savedKey) }
    var pasteFailed by remember { mutableStateOf(false) }
    // Set when the owner leaves for WG Tunnel from here: coming back, the key they copied there
    // is saved without another press. Only then is the clipboard read unasked.
    var awaitingKey by rememberSaveable { mutableStateOf(false) }
    fun useClipboard(): Boolean {
        val text = clipboard.getText()?.text?.trim()
        if (text == null || !looksLikeWgTunnelKey(text)) return false
        keyInput = text
        if (text != savedKey) onSave(text)
        return true
    }
    // Wait to see the window lose focus to WG Tunnel and get it back: the press itself leaves
    // the window focused for a moment, and reading then would find no key yet.
    var leftForWgTunnel by rememberSaveable { mutableStateOf(false) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(windowFocused, awaitingKey) {
        if (!awaitingKey) return@LaunchedEffect
        if (!windowFocused) {
            leftForWgTunnel = true
        } else if (leftForWgTunnel) {
            awaitingKey = false
            leftForWgTunnel = false
            if (!useClipboard()) {
                TellyportLog.event("setup: Back from WG Tunnel without a key on the clipboard")
            }
        }
    }

    StatusPill(label = if (savedKey.isNotBlank()) stringResource(R.string.key_saved) else stringResource(R.string.no_key), active = savedKey.isNotBlank())
    WgTunnelStep(number = 1, done = installed, text = stringResource(R.string.wg_step_install))
    WgTunnelStep(number = 2, done = hasTunnel, text = stringResource(R.string.wg_step_add_tunnel))
    WgTunnelStep(number = 3, done = savedKey.isNotBlank(), text = stringResource(R.string.wg_step_remote_control))
    WgTunnelStep(number = 4, done = savedKey.isNotBlank(), text = stringResource(R.string.wg_step_come_back))
    TellyportSecondaryButton(
        text = stringResource(R.string.open_wg_tunnel),
        icon = Icons.Rounded.VpnKey,
        onClick = {
            awaitingKey = true
            onOpenWgTunnel()
        }
    )
    TellyportTvTextField(
        value = keyInput,
        onValueChange = { keyInput = it },
        label = { Text(stringResource(R.string.remote_control_key), color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        containerColor = TellyportColors.Background
    )
    if (pasteFailed) {
        Text(
            text = stringResource(R.string.no_wg_key_on_clipboard),
            color = TellyportColors.Warning,
            fontSize = TellyportTextSize.Secondary
        )
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TellyportPrimaryButton(text = stringResource(R.string.save_key), icon = Icons.Rounded.Save, onClick = { onSave(keyInput) })
        TellyportSecondaryButton(
            text = stringResource(R.string.paste_key),
            icon = Icons.Rounded.ContentPaste,
            onClick = { pasteFailed = !useClipboard() }
        )
        if (savedKey.isNotBlank() && canTest) {
            TellyportSecondaryButton(
                text = stringResource(R.string.test_wg_tunnel),
                icon = Icons.Rounded.NetworkCheck,
                onClick = onTest
            )
        }
    }
}

@Composable
private fun WgTunnelStep(number: Int, done: Boolean, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        if (done) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = stringResource(R.string.done),
                tint = TellyportColors.Success,
                modifier = Modifier.size(20.dp)
            )
        } else {
            Text(
                text = "$number.",
                color = TellyportColors.TextSecondary,
                fontSize = TellyportTextSize.Secondary,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.width(20.dp)
            )
        }
        Text(text = text, color = TellyportColors.TextPrimary, fontSize = TellyportTextSize.Secondary)
    }
}

@Composable
private fun BackupSection(onReset: () -> Unit) {
    Text(
        text = stringResource(R.string.copy_your_profiles_and_app_choices),
        color = TellyportColors.TextSecondary,
        fontSize = TellyportTextSize.Secondary
    )
    TellyportConfirmButton(
        text = stringResource(R.string.reset_profiles),
        confirmText = stringResource(R.string.replace_all_profiles),
        icon = Icons.Rounded.Restore,
        onConfirm = onReset
    )
}

@Composable
internal fun SetupCard(
    title: String,
    trailing: @Composable () -> Unit = {},
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(TellyportColors.Surface)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = title, color = TellyportColors.TextPrimary, fontSize = TellyportTextSize.Heading, fontWeight = FontWeight.Bold)
            trailing()
        }
        content()
    }
}

@Composable
internal fun CommandRow(
    command: String,
    label: String? = null
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (label != null) {
            Text(text = label, color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(TellyportColors.Background)
                    .padding(12.dp)
            ) {
                Text(text = command, color = TellyportColors.Primary, fontFamily = FontFamily.Monospace, fontSize = TellyportTextSize.Secondary)
            }
        }
    }
}

@Composable
internal fun InfoRow(
    label: String,
    value: String,
    valueColor: Color = TellyportColors.TextPrimary,
    monospace: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary)
        Spacer(Modifier.weight(1f))
        Text(
            text = value,
            color = valueColor,
            fontSize = TellyportTextSize.Secondary,
            fontWeight = FontWeight.SemiBold,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default
        )
    }
}

/** A status field's chip label in Setup. */
private fun statusFieldLabel(field: tv.tellyport.data.StatusField): Int = when (field) {
    tv.tellyport.data.StatusField.NAME -> R.string.status_field_name
    tv.tellyport.data.StatusField.IP -> R.string.status_field_ip
    tv.tellyport.data.StatusField.CITY -> R.string.status_field_city
    tv.tellyport.data.StatusField.POSTCODE -> R.string.status_field_postcode
    tv.tellyport.data.StatusField.PROVIDER -> R.string.status_field_provider
}
