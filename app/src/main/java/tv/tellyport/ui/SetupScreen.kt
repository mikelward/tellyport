package tv.tellyport.ui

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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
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
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
    onCopyCommand: (String, String) -> Unit,
    onRequestLocationPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestVpnPermission: () -> Unit = {},
    onRequestShizukuPermission: () -> Unit,
    onOpenShizuku: () -> Unit,
    onOpenTailscale: () -> Unit,
    onOpenWgTunnel: () -> Unit,
    onSaveWgRemoteControlKey: (String) -> Unit,
    onUpdateAutoDisconnect: (Boolean, Int) -> Unit,
    onToggleVerifyEgressCountry: (Boolean) -> Unit,
    onSignInEmbeddedTailscale: (String?) -> Unit,
    onSignOutEmbeddedTailscale: () -> Unit,
    onTestTailscaleConnect: () -> Unit,
    onTestTailscaleDisconnect: () -> Unit,
    onExportProfilesBackup: () -> Unit,
    onImportProfilesBackup: (String) -> Unit,
    onResetDefaultProfiles: () -> Unit,
    onDismissBanner: () -> Unit,
    initiallyShowDeveloperInfo: Boolean = false
) {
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
                    text = "Back",
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    onClick = onBack
                )
                Text(
                    text = "Setup",
                    color = TellyportColors.TextPrimary,
                    fontSize = TellyportTextSize.Title,
                    fontWeight = FontWeight.Bold
                )
            }
            TellyportSecondaryButton(
                text = "Refresh",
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
                TellyportSecondaryButton(text = "Dismiss", onClick = onDismissBanner)
            }
        }

        SetupChecklistCard(
            state = state,
            onOpenDeveloperOptions = onOpenDeveloperOptions,
            onOpenAccessibilitySettings = onOpenAccessibilitySettings,
            onCopyCommand = onCopyCommand,
            onRequestLocationPermission = onRequestLocationPermission,
            onRequestNotificationPermission = onRequestNotificationPermission,
            onRequestShizukuPermission = onRequestShizukuPermission,
            onOpenShizuku = onOpenShizuku
        )

        SetupCard(title = "Built-in Tailscale") {
            BuiltInTailscaleSection(
                state = state,
                onCopyCommand = onCopyCommand,
                onRequestVpnPermission = onRequestVpnPermission,
                onSignIn = onSignInEmbeddedTailscale,
                onSignOut = onSignOutEmbeddedTailscale
            )
        }

        SetupCard(title = "WG Tunnel") {
            WgTunnelSection(
                savedKey = state.wgRemoteControlKey,
                onSave = onSaveWgRemoteControlKey,
                onOpenWgTunnel = onOpenWgTunnel
            )
        }

        SetupCard(title = "When you go Home") {
            SettingSwitchRow(
                title = "Turn off after a while on the Home screen",
                detail = "Stops the VPN and the set location.",
                checked = state.autoDisconnectSettings.enabled,
                onCheckedChange = { enabled ->
                    onUpdateAutoDisconnect(enabled, state.autoDisconnectSettings.gracePeriodSeconds)
                }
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

        SetupCard(title = "VPN country check") {
            SettingSwitchRow(
                title = "Check the VPN's country before opening an app",
                detail = "Asks api.country.is. If the country is wrong, the app isn't opened.",
                checked = state.verifyEgressCountry,
                onCheckedChange = onToggleVerifyEgressCountry
            )
        }

        SetupCard(title = "Backup") {
            BackupSection(
                onExport = onExportProfilesBackup,
                onImport = onImportProfilesBackup,
                onReset = onResetDefaultProfiles
            )
        }

        TellyportSecondaryButton(
            text = if (showDeveloperInfo) "Hide developer info" else "Show developer info",
            icon = if (showDeveloperInfo) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            onClick = { showDeveloperInfo = !showDeveloperInfo }
        )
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

private fun formatGracePeriod(seconds: Int): String =
    if (seconds >= 60 && seconds % 60 == 0) "${seconds / 60} min" else "$seconds s"

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupChecklistCard(
    state: TellyportUiState,
    onOpenDeveloperOptions: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onCopyCommand: (String, String) -> Unit,
    onRequestLocationPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestShizukuPermission: () -> Unit,
    onOpenShizuku: () -> Unit
) {
    val steps = setupSteps(state)
    val progress = setupProgress(state)
    val permissions = state.permissionStatus

    SetupCard(
        title = if (progress.isComplete) "Ready" else "Get started",
        trailing = {
            Text(
                text = "${progress.done} of ${progress.total} done",
                color = if (progress.isComplete) TellyportColors.Success else TellyportColors.TextSecondary,
                fontSize = TellyportTextSize.Secondary
            )
        }
    ) {
        var shownOptionalHeading = false
        steps.forEach { (step, done) ->
            if (step.optional && !shownOptionalHeading) {
                shownOptionalHeading = true
                Text(
                    text = "Optional",
                    color = TellyportColors.TextSecondary,
                    fontSize = TellyportTextSize.Secondary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
            when (step) {
                SetupStep.MOCK_LOCATION -> SetupStepRow(
                    done = done,
                    title = "Allow mock location",
                    detail = "In Developer options, set Select mock location app to Tellyport, or run:",
                    command = permissions.adbCommand,
                    onCopy = { onCopyCommand("Mock location ADB", permissions.adbCommand) }
                ) {
                    TellyportSecondaryButton(
                        text = "Developer options",
                        icon = Icons.Rounded.DeveloperMode,
                        onClick = onOpenDeveloperOptions
                    )
                }
                SetupStep.LOCATION -> SetupStepRow(
                    done = done,
                    title = "Allow location",
                    detail = "Needed to set the TV's location."
                ) {
                    TellyportSecondaryButton(
                        text = "Allow",
                        icon = Icons.Rounded.MyLocation,
                        onClick = onRequestLocationPermission
                    )
                }
                SetupStep.NOTIFICATIONS -> SetupStepRow(
                    done = done,
                    title = "Allow notifications",
                    detail = "Android shows one while a location is set."
                ) {
                    TellyportSecondaryButton(
                        text = "Allow",
                        icon = Icons.Rounded.Notifications,
                        onClick = onRequestNotificationPermission
                    )
                }
                SetupStep.AUTO_SWITCH -> SetupStepRow(
                    done = done,
                    title = "Turn on auto-switch",
                    detail = "Lets Tellyport see which app you open. Turn on Tellyport in Accessibility settings, or run:",
                    command = permissions.adbAccessibilityCommand,
                    onCopy = { onCopyCommand("Accessibility ADB", permissions.adbAccessibilityCommand) }
                ) {
                    TellyportSecondaryButton(
                        text = "Accessibility settings",
                        icon = Icons.Rounded.AccessibilityNew,
                        onClick = onOpenAccessibilitySettings
                    )
                }
                SetupStep.VPN -> SetupStepRow(
                    done = done,
                    title = "Set up a VPN",
                    detail = "Sign in to Built-in Tailscale or save your WG Tunnel key below, then choose it in a profile."
                )
                SetupStep.SHIZUKU -> SetupStepRow(
                    done = done,
                    title = "Shizuku",
                    detail = "Closes apps more cleanly before switching. Everything works without it."
                ) {
                    if (state.shizukuStatus.isInstalled) {
                        TellyportSecondaryButton(
                            text = "Authorize",
                            icon = Icons.Rounded.Security,
                            onClick = onRequestShizukuPermission
                        )
                        TellyportSecondaryButton(text = "Open Shizuku", onClick = onOpenShizuku)
                    }
                }
                SetupStep.SHIZUKU_AFTER_REBOOT -> SetupStepRow(
                    done = done,
                    title = "Restart Shizuku after a reboot",
                    detail = "Lets Tellyport turn on Wireless Debugging just long enough to start Shizuku. Run:",
                    command = permissions.adbWriteSecureSettingsCommand,
                    onCopy = {
                        onCopyCommand("WRITE_SECURE_SETTINGS ADB", permissions.adbWriteSecureSettingsCommand)
                    }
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
    onCopy: () -> Unit = {},
    actions: @Composable () -> Unit = {}
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = if (done) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = if (done) "Done" else "To do",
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
                    CommandRow(command = command, onCopy = onCopy)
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
    onCopyCommand: (String, String) -> Unit,
    onRequestVpnPermission: () -> Unit,
    onSignIn: (String?) -> Unit,
    onSignOut: () -> Unit
) {
    val embedded = state.embeddedTailscaleStatus
    val auth = embedded.authState
    var authKeyInput by remember { mutableStateOf("") }

    StatusPill(
        label = when (auth) {
            is EmbeddedTailscaleAuthState.LoggedIn -> "Signed in as ${auth.nodeName} on ${auth.tailnetName}"
            is EmbeddedTailscaleAuthState.NeedsLogin -> "Waiting for you to sign in"
            EmbeddedTailscaleAuthState.LoggedOut -> "Signed out"
            EmbeddedTailscaleAuthState.Unavailable -> "Not included in this build"
        },
        active = embedded.isLoggedIn
    )
    if (auth == EmbeddedTailscaleAuthState.Unavailable) return

    if (auth is EmbeddedTailscaleAuthState.NeedsLogin) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val link = @Composable {
                CommandRow(
                    label = "Scan with your phone, or open this link:",
                    command = auth.authUrl,
                    onCopy = { onCopyCommand("Tailscale sign-in link", auth.authUrl) }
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
            label = "Exit nodes",
            value = if (auth.exitNodes.isEmpty()) "None shared with you" else auth.exitNodes.joinToString(", ") { it.displayLabel }
        )
    }
    if (!embedded.errorMessage.isNullOrBlank()) {
        Text(text = embedded.errorMessage, color = TellyportColors.Warning, fontSize = TellyportTextSize.Secondary)
    }
    if (!embedded.isLoggedIn) {
        TellyportTvTextField(
            value = authKeyInput,
            onValueChange = { authKeyInput = it },
            label = { Text("Auth key (optional)", color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary) },
            placeholder = { Text("Leave blank to sign in with a link", color = TellyportColors.TextMuted, fontSize = TellyportTextSize.Secondary) },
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
                text = "Allow VPN",
                icon = Icons.Rounded.Security,
                onClick = onRequestVpnPermission
            )
        }
        if (embedded.isLoggedIn) {
            TellyportSecondaryButton(text = "Sign out", onClick = onSignOut)
        } else {
            TellyportPrimaryButton(
                text = "Sign in",
                icon = Icons.Rounded.VpnKey,
                onClick = { onSignIn(authKeyInput.ifBlank { null }) }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WgTunnelSection(
    savedKey: String,
    onSave: (String) -> Unit,
    onOpenWgTunnel: () -> Unit
) {
    var keyInput by remember(savedKey) { mutableStateOf(savedKey) }
    StatusPill(label = if (savedKey.isNotBlank()) "Key saved" else "No key", active = savedKey.isNotBlank())
    Text(
        text = "In WG Tunnel, turn on Remote app control in Settings and paste its key here.",
        color = TellyportColors.TextSecondary,
        fontSize = TellyportTextSize.Secondary
    )
    TellyportTvTextField(
        value = keyInput,
        onValueChange = { keyInput = it },
        label = { Text("Remote control key", color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        containerColor = TellyportColors.Background
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TellyportPrimaryButton(text = "Save key", icon = Icons.Rounded.Save, onClick = { onSave(keyInput) })
        TellyportSecondaryButton(text = "Open WG Tunnel", icon = Icons.Rounded.VpnKey, onClick = onOpenWgTunnel)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BackupSection(
    onExport: () -> Unit,
    onImport: (String) -> Unit,
    onReset: () -> Unit
) {
    var backupInput by remember { mutableStateOf("") }
    Text(
        text = "Copy your profiles and app choices to set up another TV. Keys aren't included.",
        color = TellyportColors.TextSecondary,
        fontSize = TellyportTextSize.Secondary
    )
    TellyportTvTextField(
        value = backupInput,
        onValueChange = { backupInput = it },
        label = { Text("Backup to import", color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary) },
        placeholder = { Text("Paste a backup here", color = TellyportColors.TextMuted, fontSize = TellyportTextSize.Secondary) },
        singleLine = false,
        minLines = 2,
        maxLines = 4,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        containerColor = TellyportColors.Background
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TellyportPrimaryButton(text = "Copy backup", icon = Icons.Rounded.ContentCopy, onClick = onExport)
        TellyportSecondaryButton(text = "Import", icon = Icons.Rounded.Download, onClick = { onImport(backupInput) })
        TellyportConfirmButton(
            text = "Reset profiles",
            confirmText = "Replace all profiles?",
            icon = Icons.Rounded.Restore,
            onConfirm = onReset
        )
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    detail: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text = title, color = TellyportColors.TextPrimary, fontSize = TellyportTextSize.Body, fontWeight = FontWeight.SemiBold)
            Text(text = detail, color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = TellyportColors.OnPrimary,
                checkedTrackColor = TellyportColors.Primary
            )
        )
    }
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
    onCopy: () -> Unit,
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
            TellyportSecondaryButton(text = "Copy", icon = Icons.Rounded.ContentCopy, onClick = onCopy)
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
