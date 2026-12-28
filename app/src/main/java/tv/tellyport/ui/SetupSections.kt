package tv.tellyport.ui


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
import tv.tellyport.data.VpnBackend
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.DeveloperMode
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.runtime.Composable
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
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.components.TellyportTvTextField
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.vpn.EmbeddedTailscaleAuthState
import tv.tellyport.vpn.EmbeddedTailscaleStatus
import tv.tellyport.vpn.TailscaleExitNode
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalUriHandler
import tv.tellyport.ui.theme.TellyportTextSize

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SetupChecklistCard(
    state: TellyportUiState,
    onOpenDeveloperOptions: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestLocationPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestVpnPermission: () -> Unit = {},
    onRequestShizukuPermission: () -> Unit,
    onOpenShizuku: () -> Unit,
    onSetUpVpn: () -> Unit,
    onSignInCloudSync: () -> Unit = {},
    onSyncCloudNow: () -> Unit = {},
    onDismissCloudSyncSetup: () -> Unit = {},
    onEnableSyncVpnSecrets: () -> Unit = {}
) {
    val steps = setupSteps(state)
    val progress = setupProgress(state)
    val permissions = state.permissionStatus
    val focusStep = firstStepToFocus(state)
    val focusRequester = remember { FocusRequester() }
    var didInitialFocus by remember { mutableStateOf(false) }
    var pendingAdvanceFrom by remember { mutableStateOf<SetupStep?>(null) }
    if (focusStep != null) {
        LaunchedEffect(focusStep, pendingAdvanceFrom) {
            val shouldFocus = !didInitialFocus || (pendingAdvanceFrom != null && pendingAdvanceFrom != focusStep)
            if (!shouldFocus) return@LaunchedEffect
            didInitialFocus = true
            pendingAdvanceFrom = null
            // The first unfinished step's buttons may not be laid out, or able to take focus,
            // on the first frame.
            withFrameNanos { }
            runCatching { focusRequester.requestFocus() }
                .onFailure { TellyportLog.event("setup: Couldn't focus the first unfinished setup step: %s", safe(it.javaClass.simpleName)) }
        }
    }
    fun focusFor(step: SetupStep): Modifier =
        if (step == focusStep) Modifier.focusRequester(focusRequester) else Modifier
    fun onStepAction(step: SetupStep, action: () -> Unit): () -> Unit = {
        if (step == focusStep) pendingAdvanceFrom = step
        action()
    }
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
                SetupStep.CLOUD_SYNC -> SetupStepRow(
                    done = done,
                    title = stringResource(R.string.setup_sync_title),
                    detail = when {
                        isInitialCloudSyncPending(state) -> stringResource(R.string.cloud_sync_status_syncing)
                        isInitialCloudSyncFailed(state) -> stringResource(R.string.setup_sync_failed_detail)
                        else -> stringResource(R.string.setup_sync_detail)
                    }
                ) {
                    when {
                        isInitialCloudSyncPending(state) -> Unit
                        isInitialCloudSyncFailed(state) -> {
                            TellyportSecondaryButton(
                                text = stringResource(R.string.cloud_sync_now),
                                modifier = focusFor(SetupStep.CLOUD_SYNC),
                                icon = Icons.Rounded.Sync,
                                onClick = onStepAction(SetupStep.CLOUD_SYNC, onSyncCloudNow)
                            )
                            TellyportSecondaryButton(
                                text = stringResource(R.string.setup_without_syncing),
                                onClick = onStepAction(SetupStep.CLOUD_SYNC, onDismissCloudSyncSetup)
                            )
                        }
                        else -> {
                            TellyportSecondaryButton(
                                text = stringResource(R.string.cloud_sync_sign_in),
                                modifier = focusFor(SetupStep.CLOUD_SYNC),
                                icon = Icons.Rounded.CloudSync,
                                onClick = onStepAction(SetupStep.CLOUD_SYNC, onSignInCloudSync)
                            )
                            TellyportSecondaryButton(
                                text = stringResource(R.string.setup_without_syncing),
                                onClick = onStepAction(SetupStep.CLOUD_SYNC, onDismissCloudSyncSetup)
                            )
                        }
                    }
                }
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
                        onClick = onStepAction(SetupStep.MOCK_LOCATION, onOpenDeveloperOptions)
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
                        onClick = onStepAction(SetupStep.LOCATION, onRequestLocationPermission)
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
                        onClick = onStepAction(SetupStep.NOTIFICATIONS, onRequestNotificationPermission)
                    )
                }
                SetupStep.ALLOW_VPN -> SetupStepRow(
                    done = done,
                    title = stringResource(R.string.allow_vpn),
                    detail = stringResource(R.string.allow_vpn_detail)
                ) {
                    TellyportSecondaryButton(
                        text = stringResource(R.string.allow),
                        modifier = focusFor(SetupStep.ALLOW_VPN),
                        icon = Icons.Rounded.Security,
                        onClick = onStepAction(SetupStep.ALLOW_VPN, onRequestVpnPermission)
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
                        onClick = onStepAction(SetupStep.AUTO_SWITCH, onOpenAccessibilitySettings)
                    )
                }
                SetupStep.VPN -> {
                    val offerSecretsSync = canOfferVpnSecretsSyncInSetup(state)
                    val detailRes = when {
                        offerSecretsSync -> R.string.setup_vpn_sync_secrets_detail
                        hasAnyConfiguredVpnBackend(state) -> R.string.setup_vpn_sign_in_profiles_detail
                        else -> R.string.sign_in_to_built_in_tailscale
                    }
                    SetupStepRow(
                        done = done,
                        title = stringResource(R.string.set_up_a_vpn),
                        detail = stringResource(detailRes),
                        keepDetailsVisibleWhenDone = offerSecretsSync
                    ) {
                        if (offerSecretsSync) {
                            TellyportSecondaryButton(
                                text = stringResource(R.string.setup_sync_vpn_configs),
                                modifier = focusFor(SetupStep.VPN),
                                icon = Icons.Rounded.CloudSync,
                                onClick = onStepAction(SetupStep.VPN, onEnableSyncVpnSecrets)
                            )
                            TellyportSecondaryButton(
                                text = stringResource(R.string.set_up),
                                icon = Icons.Rounded.VpnKey,
                                onClick = onStepAction(SetupStep.VPN, onSetUpVpn)
                            )
                        } else {
                            TellyportSecondaryButton(
                                text = stringResource(R.string.set_up),
                                modifier = focusFor(SetupStep.VPN),
                                icon = Icons.Rounded.VpnKey,
                                onClick = onStepAction(SetupStep.VPN, onSetUpVpn)
                            )
                        }
                    }
                }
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
                            onClick = onStepAction(SetupStep.SHIZUKU, onRequestShizukuPermission)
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

/** One-time Android VPN permission, shared by Mullvad, Windscribe, Built-in Tailscale, and WireGuard. */
@Composable
internal fun AllowVpnSection(onRequestVpnPermission: () -> Unit) {
    Text(
        text = stringResource(R.string.allow_vpn_detail),
        color = TellyportColors.TextSecondary,
        fontSize = TellyportTextSize.Secondary
    )
    TellyportSecondaryButton(
        text = stringResource(R.string.allow_vpn),
        icon = Icons.Rounded.Security,
        onClick = onRequestVpnPermission
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupStepRow(
    done: Boolean,
    title: String,
    detail: String,
    command: String? = null,
    keepDetailsVisibleWhenDone: Boolean = false,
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
            if (!done || keepDetailsVisibleWhenDone) {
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

/** Whether this is a TV, which signs in by a QR code scanned with a phone rather than a browser. */
@Composable
internal fun isTelevision(): Boolean =
    (LocalConfiguration.current.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION

/** The guide to send someone who'd share a device as an exit node. */
internal const val SHARE_EXIT_NODE_GUIDE_URL = "https://mikelward.github.io/tellyport/share-an-exit-node.html"

/** How long before Built-in Tailscale's sign-in ends to start saying so. */
internal const val TAILSCALE_SIGN_IN_WARNING_MS = 14L * 24 * 60 * 60 * 1000

/** Built-in Tailscale's sign-in needs the user: it ends within two weeks, or has ended. */
internal sealed class TailscaleSignInNotice {
    data class EndsSoon(val atEpochMs: Long) : TailscaleSignInNotice()
    data object Ended : TailscaleSignInNotice()
}

/**
 * Whether Built-in Tailscale's sign-in ends soon or has ended; null while that's no concern. An
 * expired sign-in reads as signed out, so the expiry, not the sign-in state, says it ended.
 */
internal fun tailscaleSignInNotice(status: EmbeddedTailscaleStatus, nowEpochMs: Long): TailscaleSignInNotice? {
    if (status.authState == EmbeddedTailscaleAuthState.Unavailable) return null
    val expiry = status.keyExpiryEpochMs ?: return null
    return when {
        expiry <= nowEpochMs -> TailscaleSignInNotice.Ended
        status.isLoggedIn && expiry - nowEpochMs <= TAILSCALE_SIGN_IN_WARNING_MS -> TailscaleSignInNotice.EndsSoon(expiry)
        else -> null
    }
}

/** A date as the user's locale writes it: "Mar 1, 2027". */
internal fun formatDay(epochMs: Long): String =
    java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, java.util.Locale.getDefault()).format(java.util.Date(epochMs))

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BuiltInTailscaleSection(
    state: TellyportUiState,
    onSignIn: (String?) -> Unit,
    onSignOut: () -> Unit,
    onSignInAgain: () -> Unit = {},
    onAddProfileForExitNode: (TailscaleExitNode) -> Unit = {},
    onAddProfilesForExitNodes: () -> Unit = {},
    nowEpochMs: Long = System.currentTimeMillis()
) {
    val embedded = state.embeddedTailscaleStatus
    val auth = embedded.authState
    val tv = isTelevision()
    val uriHandler = LocalUriHandler.current
    var authKeyInput by remember { mutableStateOf("") }
    var otherWays by rememberSaveable { mutableStateOf(false) }
    // On a phone, the sign-in page opens by itself once the user asks to sign in, but never unasked.
    var openWhenReady by rememberSaveable { mutableStateOf(false) }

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

    val openSignInPage: (String) -> Unit = { url ->
        try {
            uriHandler.openUri(url)
        } catch (ex: Exception) {
            // No browser: the QR code under "Other ways to sign in" still works from another device.
            TellyportLog.failure(ex, "tailscale: Couldn't open the sign-in page")
            otherWays = true
        }
    }
    // Signing in, or signing in again to renew while the current sign-in keeps working.
    val signInUrl = (auth as? EmbeddedTailscaleAuthState.NeedsLogin)?.authUrl
        ?: (auth as? EmbeddedTailscaleAuthState.LoggedIn)?.renewalUrl
    if (signInUrl != null) {
        LaunchedEffect(signInUrl, tv) {
            if (!tv && openWhenReady) {
                openWhenReady = false
                openSignInPage(signInUrl)
            }
        }
        // A TV signs in from a phone; a phone signs in in its own browser, or from another device.
        if (tv || otherWays) {
            SignInQrCode(url = signInUrl)
        }
    }

    val signInNotice = tailscaleSignInNotice(embedded, nowEpochMs)
    // An expired sign-in reads as signed out: say why, so signing in again makes sense.
    if (signInNotice == TailscaleSignInNotice.Ended && auth !is EmbeddedTailscaleAuthState.LoggedIn) {
        Text(
            text = stringResource(R.string.tailscale_sign_in_ended),
            color = TellyportColors.Warning,
            fontSize = TellyportTextSize.Secondary
        )
    }
    if (auth is EmbeddedTailscaleAuthState.LoggedIn) {
        val expiry = embedded.keyExpiryEpochMs
        when (val notice = signInNotice) {
            is TailscaleSignInNotice.EndsSoon -> Text(
                text = stringResource(R.string.tailscale_sign_in_ends, formatDay(notice.atEpochMs)),
                color = TellyportColors.Warning,
                fontSize = TellyportTextSize.Secondary
            )
            TailscaleSignInNotice.Ended -> Text(
                text = stringResource(R.string.tailscale_sign_in_ended),
                color = TellyportColors.Warning,
                fontSize = TellyportTextSize.Secondary
            )
            null -> if (expiry != null) {
                Text(
                    text = stringResource(R.string.tailscale_signed_in_until, formatDay(expiry)),
                    color = TellyportColors.TextSecondary,
                    fontSize = TellyportTextSize.Secondary
                )
            }
        }
        ExitNodeList(
            nodes = auth.exitNodes,
            profiles = state.profiles,
            onAddProfile = onAddProfileForExitNode,
            onAddProfiles = onAddProfilesForExitNodes
        )
    }
    if (!embedded.errorMessage.isNullOrBlank()) {
        Text(text = embedded.errorMessage, color = TellyportColors.Warning, fontSize = TellyportTextSize.Secondary)
    }
    if (!embedded.isLoggedIn && otherWays) {
        TellyportTvTextField(
            value = authKeyInput,
            onValueChange = { authKeyInput = it },
            label = { Text(stringResource(R.string.auth_key), color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary) },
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
        when {
            auth is EmbeddedTailscaleAuthState.LoggedIn -> {
                if (auth.renewalUrl != null && !tv) {
                    TellyportSecondaryButton(
                        text = stringResource(R.string.tailscale_open_sign_in_page),
                        icon = Icons.Rounded.VpnKey,
                        onClick = { openSignInPage(auth.renewalUrl) }
                    )
                } else if (auth.renewalUrl == null && signInNotice != null) {
                    TellyportSecondaryButton(
                        text = stringResource(R.string.tailscale_sign_in_again),
                        icon = Icons.Rounded.VpnKey,
                        onClick = {
                            openWhenReady = true
                            onSignInAgain()
                        }
                    )
                }
                TellyportSecondaryButton(text = stringResource(R.string.sign_out), onClick = onSignOut)
            }
            auth is EmbeddedTailscaleAuthState.NeedsLogin && !tv -> TellyportSecondaryButton(
                text = stringResource(R.string.tailscale_open_sign_in_page),
                icon = Icons.Rounded.VpnKey,
                onClick = { openSignInPage(auth.authUrl) }
            )
            auth !is EmbeddedTailscaleAuthState.NeedsLogin -> TellyportSecondaryButton(
                text = stringResource(R.string.sign_in),
                icon = Icons.Rounded.VpnKey,
                onClick = {
                    openWhenReady = true
                    onSignIn(null)
                }
            )
        }
        if (!embedded.isLoggedIn && otherWays && authKeyInput.isNotBlank()) {
            TellyportSecondaryButton(
                text = stringResource(R.string.tailscale_sign_in_with_key),
                onClick = { onSignIn(authKeyInput.trim()) }
            )
        }
        if (!embedded.isLoggedIn && !otherWays) {
            TellyportSecondaryButton(
                text = stringResource(R.string.tailscale_other_ways_to_sign_in),
                onClick = { otherWays = true }
            )
        }
    }
}

/** The sign-in page as a QR code to scan with a phone, with its link. */
@Composable
private fun SignInQrCode(url: String) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val link = @Composable {
            CommandRow(
                label = stringResource(R.string.scan_with_your_phone_or_open),
                command = url
            )
        }
        if (maxWidth >= 480.dp) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                QrCodeCard(content = url, size = 160.dp, qrDescription = stringResource(R.string.tailscale_sign_in_qr_code))
                Box(Modifier.weight(1f)) { link() }
            }
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                QrCodeCard(content = url, size = 160.dp, qrDescription = stringResource(R.string.tailscale_sign_in_qr_code))
                link()
            }
        }
    }
}

/**
 * The exit nodes this device can use, each with the profile that uses it or a way to add one,
 * and offline ones marked. With none, what to ask someone who'd share one, and a guide for them.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExitNodeList(
    nodes: List<TailscaleExitNode>,
    profiles: List<tv.tellyport.data.RegionalProfile>,
    onAddProfile: (TailscaleExitNode) -> Unit,
    onAddProfiles: () -> Unit
) {
    Text(
        text = stringResource(R.string.exit_nodes),
        color = TellyportColors.TextSecondary,
        fontSize = TellyportTextSize.Secondary,
        fontWeight = FontWeight.SemiBold
    )
    if (nodes.isEmpty()) {
        Text(text = stringResource(R.string.tailscale_no_exit_nodes), color = TellyportColors.TextPrimary, fontSize = TellyportTextSize.Body)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            QrCodeCard(content = SHARE_EXIT_NODE_GUIDE_URL, size = 120.dp, qrDescription = stringResource(R.string.tailscale_share_guide_qr))
            Text(text = stringResource(R.string.tailscale_share_guide), color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary)
        }
        return
    }
    val tailscaleProfiles = profiles.filter { it.vpnBackend == VpnBackend.TAILSCALE_EMBEDDED }
    nodes.forEach { node ->
        val profile = tailscaleProfiles.firstOrNull { node.matchesIdentifier(it.tunnelName) }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = node.hostName, color = TellyportColors.TextPrimary, fontSize = TellyportTextSize.Body)
                val place = listOfNotNull(node.city, node.countryCode?.let { countryName(it) ?: it.uppercase() })
                    .distinct().joinToString(", ")
                val detail = listOfNotNull(
                    place.ifEmpty { null },
                    stringResource(R.string.exit_node_offline).takeUnless { node.online },
                    profile?.let { stringResource(R.string.exit_node_in_profile, it.name) }
                ).joinToString(" · ")
                if (detail.isNotEmpty()) {
                    Text(
                        text = detail,
                        color = if (node.online) TellyportColors.TextSecondary else TellyportColors.Warning,
                        fontSize = TellyportTextSize.Secondary
                    )
                }
            }
            if (profile == null) {
                TellyportSecondaryButton(text = stringResource(R.string.add_profile), onClick = { onAddProfile(node) })
            }
        }
    }
    // Reads the city catalog: worked out off the main thread, for these nodes and profiles.
    val workDispatcher = LocalWorkDispatcher.current
    val canAddAll by androidx.compose.runtime.produceState(false, nodes, profiles) {
        value = kotlinx.coroutines.withContext(workDispatcher) {
            tv.tellyport.data.ExitNodeProfiles.profilesFor(nodes, profiles).isNotEmpty()
        }
    }
    if (canAddAll) {
        TellyportSecondaryButton(text = stringResource(R.string.add_a_profile_for_each_exit_node), onClick = onAddProfiles)
    }
}

/**
 * Mullvad: the account number to sign in with (typed, pasted or sent from the phone), or once
 * signed in, the device name Mullvad gave this TV and a way to sign out.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MullvadSection(
    state: TellyportUiState,
    firstActionModifier: Modifier = Modifier,
    onSignIn: (String) -> Unit,
    onSignOut: () -> Unit,
    onAddProfile: () -> Unit = {},
    onSendFromPhone: () -> Unit
) {
    val device = state.mullvad
    StatusPill(
        label = if (device != null) {
            stringResource(R.string.mullvad_signed_in_as, device.deviceName)
        } else {
            stringResource(R.string.signed_out)
        },
        active = device != null
    )
    Text(
        text = stringResource(R.string.mullvad_streaming_note),
        color = TellyportColors.TextSecondary,
        fontSize = TellyportTextSize.Secondary
    )
    if (device != null) {
        val relays = state.mullvadRelays
        if (relays != null) {
            InfoRow(
                label = stringResource(R.string.mullvad_servers),
                value = stringResource(R.string.mullvad_servers_value, relays.relays.count { it.active }, relays.cities.size)
            )
        }
        val mullvadProfiles = state.profiles.filter { it.vpnBackend == VpnBackend.MULLVAD }
        InfoRow(
            label = stringResource(R.string.profiles),
            value = if (mullvadProfiles.isEmpty()) {
                stringResource(R.string.none_yet)
            } else {
                mullvadProfiles.joinToString(", ") { it.name }
            }
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TellyportSecondaryButton(
                text = stringResource(R.string.add_profile),
                modifier = firstActionModifier,
                icon = Icons.Rounded.Add,
                onClick = onAddProfile
            )
            TellyportSecondaryButton(
                text = stringResource(R.string.sign_out),
                onClick = { if (!state.mullvadBusy) onSignOut() }
            )
        }
        return
    }
    val onTv = isTelevision()
    MullvadSignInForm(busy = state.mullvadBusy, onSignIn = onSignIn, firstActionModifier = firstActionModifier) {
        if (onTv) {
            TellyportSecondaryButton(
                text = stringResource(R.string.phone_entry_start),
                icon = Icons.Rounded.PhoneAndroid,
                onClick = onSendFromPhone
            )
        }
    }
}

/**
 * Mullvad's account number, with Sign in and Paste, and [moreButtons] after them. Settings and
 * the profile editor both show it while Tellyport isn't signed in.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MullvadSignInForm(
    busy: Boolean,
    onSignIn: (String) -> Unit,
    firstActionModifier: Modifier = Modifier,
    moreButtons: @Composable () -> Unit = {}
) {
    val clipboard = LocalClipboardManager.current
    var accountInput by remember { mutableStateOf("") }
    var pasteFailed by remember { mutableStateOf(false) }
    TellyportTvTextField(
        value = accountInput,
        onValueChange = { accountInput = it },
        label = { Text(stringResource(R.string.mullvad_account_number), color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        containerColor = TellyportColors.Background
    )
    if (pasteFailed) {
        Text(
            text = stringResource(R.string.no_mullvad_number_on_clipboard),
            color = TellyportColors.Warning,
            fontSize = TellyportTextSize.Secondary
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TellyportSecondaryButton(
            text = stringResource(if (busy) R.string.signing_in else R.string.sign_in),
            modifier = firstActionModifier,
            icon = Icons.Rounded.VpnKey,
            onClick = { if (!busy) onSignIn(accountInput) }
        )
        TellyportSecondaryButton(
            text = stringResource(R.string.paste),
            icon = Icons.Rounded.ContentPaste,
            onClick = {
                val pasted = clipboard.getText()?.text?.let { tv.tellyport.vpn.normalizeMullvadAccount(it) }
                pasteFailed = pasted == null
                if (pasted != null) accountInput = pasted
            }
        )
        moreButtons()
    }
}

/**
 * NordVPN: the access token to sign in with (typed, pasted or sent from the phone), or once
 * signed in, server counts, profiles using it, and a way to sign out.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NordVpnSection(
    state: TellyportUiState,
    onSignIn: (String) -> Unit,
    onSignOut: () -> Unit,
    onAddProfile: () -> Unit = {},
    onSendFromPhone: () -> Unit
) {
    val signedIn = state.nordVpnSignedIn
    StatusPill(
        label = stringResource(if (signedIn) R.string.signed_in else R.string.signed_out),
        active = signedIn
    )
    if (signedIn) {
        val relays = state.nordVpnRelays
        if (relays != null) {
            InfoRow(
                label = stringResource(R.string.mullvad_servers),
                value = stringResource(R.string.mullvad_servers_value, relays.relays.count { it.active }, relays.cities.size)
            )
        }
        val nordProfiles = state.profiles.filter { it.vpnBackend == VpnBackend.NORDVPN }
        InfoRow(
            label = stringResource(R.string.profiles),
            value = if (nordProfiles.isEmpty()) {
                stringResource(R.string.none_yet)
            } else {
                nordProfiles.joinToString(", ") { it.name }
            }
        )
        if (relays == null || relays.dedicatedRelays.isEmpty()) {
            Text(
                text = stringResource(R.string.nordvpn_dedicated_ip_hint),
                color = TellyportColors.TextSecondary,
                fontSize = TellyportTextSize.Secondary
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TellyportSecondaryButton(
                text = stringResource(R.string.add_profile),
                icon = Icons.Rounded.Add,
                onClick = onAddProfile
            )
            TellyportSecondaryButton(
                text = stringResource(R.string.sign_out),
                onClick = { if (!state.nordVpnBusy) onSignOut() }
            )
        }
        return
    }
    val onTv = isTelevision()
    NordVpnSignInForm(busy = state.nordVpnBusy, onSignIn = onSignIn) {
        if (onTv) {
            TellyportSecondaryButton(
                text = stringResource(R.string.phone_entry_start),
                icon = Icons.Rounded.PhoneAndroid,
                onClick = onSendFromPhone
            )
        }
    }
}

/**
 * NordVPN access token field, with Sign in and Paste, and [moreButtons] after them. Settings and
 * the profile editor both show it while Tellyport isn't signed in.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NordVpnSignInForm(
    busy: Boolean,
    onSignIn: (String) -> Unit,
    moreButtons: @Composable () -> Unit = {}
) {
    val clipboard = LocalClipboardManager.current
    var tokenInput by remember { mutableStateOf("") }
    var pasteFailed by remember { mutableStateOf(false) }
    Text(
        text = stringResource(R.string.nordvpn_token_hint),
        color = TellyportColors.TextSecondary,
        fontSize = TellyportTextSize.Secondary
    )
    TellyportTvTextField(
        value = tokenInput,
        onValueChange = { tokenInput = it },
        label = { Text(stringResource(R.string.nordvpn_access_token), color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        containerColor = TellyportColors.Background
    )
    if (pasteFailed) {
        Text(
            text = stringResource(R.string.no_nordvpn_token_on_clipboard),
            color = TellyportColors.Warning,
            fontSize = TellyportTextSize.Secondary
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TellyportSecondaryButton(
            text = stringResource(if (busy) R.string.signing_in else R.string.sign_in),
            icon = Icons.Rounded.VpnKey,
            onClick = { if (!busy) onSignIn(tokenInput) }
        )
        TellyportSecondaryButton(
            text = stringResource(R.string.paste),
            icon = Icons.Rounded.ContentPaste,
            onClick = {
                val pasted = clipboard.getText()?.text?.let { tv.tellyport.vpn.normalizeNordVpnToken(it) }
                pasteFailed = pasted == null
                if (pasted != null) tokenInput = pasted
            }
        )
        moreButtons()
    }
}

/**
 * WireGuard configs from any provider and where configs come in from.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WireGuardSection(
    state: TellyportUiState,
    onSendFromPhone: () -> Unit,
    onUploadConfigFiles: () -> Unit = {},
    onClearReceivedConfigs: () -> Unit = {},
    onUseConfigInProfile: (tv.tellyport.phone.WireGuardConfigFile) -> Unit = {}
) {
    val onTv = isTelevision()
    val profiles = state.profiles.filter { it.vpnBackend == VpnBackend.WIREGUARD }
    InfoRow(
        label = stringResource(R.string.wireguard_servers),
        value = if (profiles.isEmpty()) {
            stringResource(R.string.none_yet)
        } else {
            profiles.joinToString(", ") { "${it.name} (${it.servers.size})" }
        }
    )
    Text(
        text = stringResource(if (onTv) R.string.wireguard_add_configs else R.string.wireguard_add_configs_local),
        color = TellyportColors.TextSecondary,
        fontSize = TellyportTextSize.Secondary
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (onTv) {
            TellyportSecondaryButton(
                text = stringResource(R.string.phone_entry_start),
                icon = Icons.Rounded.PhoneAndroid,
                onClick = onSendFromPhone
            )
        } else {
            TellyportSecondaryButton(
                text = stringResource(R.string.wireguard_upload_config),
                icon = Icons.Rounded.UploadFile,
                onClick = onUploadConfigFiles
            )
        }
    }
    if (!onTv) {
        UnmatchedConfigsSection(
            receivedConfigs = state.receivedPhoneConfigs,
            onClearReceivedConfigs = onClearReceivedConfigs,
            onUseConfigInProfile = onUseConfigInProfile
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BackupSection(
    onReset: () -> Unit,
    onSaveBackup: () -> Unit = {},
    onRestoreBackup: () -> Unit = {},
    pendingBackup: PendingPhoneBackup? = null,
    onConfirmBackup: () -> Unit = {},
    onDiscardBackup: () -> Unit = {}
) {
    val onTv = isTelevision()
    Text(
        text = stringResource(if (onTv) R.string.copy_your_profiles_and_app_choices else R.string.backup_local_description),
        color = TellyportColors.TextSecondary,
        fontSize = TellyportTextSize.Secondary
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!onTv) {
            TellyportSecondaryButton(
                text = stringResource(R.string.save_backup),
                icon = Icons.Rounded.Download,
                onClick = onSaveBackup
            )
            TellyportSecondaryButton(
                text = stringResource(R.string.restore_backup),
                icon = Icons.Rounded.UploadFile,
                onClick = onRestoreBackup
            )
        }
        TellyportConfirmButton(
            text = stringResource(R.string.reset_profiles),
            confirmText = stringResource(R.string.replace_all_profiles),
            icon = Icons.Rounded.Restore,
            onConfirm = onReset
        )
    }
    if (!onTv) {
        PendingBackupSection(
            pendingBackup = pendingBackup,
            onConfirmBackup = onConfirmBackup,
            onDiscardBackup = onDiscardBackup
        )
    }
}

@Composable
internal fun SetupCard(
    /** Left out where the page's own title says it. */
    title: String? = null,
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
        if (title != null) Row(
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

/** A status field's chip label in Settings. */
internal fun statusFieldLabel(field: tv.tellyport.data.StatusField): Int = when (field) {
    tv.tellyport.data.StatusField.NAME -> R.string.status_field_name
    tv.tellyport.data.StatusField.IP -> R.string.status_field_ip
    tv.tellyport.data.StatusField.SUBURB -> R.string.status_field_suburb
    tv.tellyport.data.StatusField.CITY -> R.string.status_field_city
    tv.tellyport.data.StatusField.POSTCODE -> R.string.status_field_postcode
    tv.tellyport.data.StatusField.PROVIDER -> R.string.status_field_provider
}

internal fun ipSkipPolicyLabel(policy: tv.tellyport.data.IpSkipPolicy): Int = when (policy) {
    tv.tellyport.data.IpSkipPolicy.OFF -> R.string.ip_skip_off
    tv.tellyport.data.IpSkipPolicy.RED -> R.string.ip_skip_red
    tv.tellyport.data.IpSkipPolicy.YELLOW_AND_RED -> R.string.ip_skip_yellow_and_red
}
