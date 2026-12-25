package tv.tellyport.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import tv.tellyport.R
import tv.tellyport.phone.WireGuardConfigFile
import tv.tellyport.ui.components.QrCodeCard
import tv.tellyport.ui.components.TellyportConfirmButton
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTextSize

/** The "Send from your phone" card: a button, then a QR code and link while the page runs. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhoneEntrySection(
    phoneEntry: PhoneEntryState,
    pendingBackup: PendingPhoneBackup?,
    /** Configs whose names don't say where they are, waiting for a city. */
    receivedConfigs: List<WireGuardConfigFile> = emptyList(),
    onStart: () -> Unit,
    onStop: () -> Unit,
    onConfirmBackup: () -> Unit,
    onDiscardBackup: () -> Unit,
    onClearReceivedConfigs: () -> Unit = {},
    onUseConfigInProfile: (WireGuardConfigFile) -> Unit = {}
) {
    when (phoneEntry) {
        PhoneEntryState.Off -> {
            Secondary(stringResource(R.string.phone_entry_intro))
            TellyportSecondaryButton(
                text = stringResource(R.string.phone_entry_start),
                icon = Icons.Rounded.PhoneAndroid,
                onClick = onStart
            )
        }
        PhoneEntryState.Starting -> Secondary(stringResource(R.string.phone_entry_starting))
        PhoneEntryState.NoNetwork -> {
            Secondary(stringResource(R.string.phone_entry_no_network))
            TellyportSecondaryButton(
                text = stringResource(R.string.try_again),
                icon = Icons.Rounded.PhoneAndroid,
                onClick = onStart
            )
        }
        PhoneEntryState.Failed -> {
            Secondary(stringResource(R.string.phone_entry_failed))
            TellyportSecondaryButton(
                text = stringResource(R.string.try_again),
                icon = Icons.Rounded.PhoneAndroid,
                onClick = onStart
            )
        }
        is PhoneEntryState.Running -> Row(
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            QrCodeCard(
                content = phoneEntry.url,
                size = 160.dp,
                qrDescription = stringResource(R.string.phone_entry_qr_description)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.phone_entry_scan),
                    color = TellyportColors.TextPrimary,
                    fontSize = TellyportTextSize.Body,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = phoneEntry.url,
                    color = TellyportColors.Primary,
                    fontSize = TellyportTextSize.Secondary,
                    fontFamily = FontFamily.Monospace
                )
                Secondary(stopsText(phoneEntry))
                TellyportSecondaryButton(
                    text = stringResource(R.string.phone_entry_stop),
                    icon = Icons.Rounded.Close,
                    onClick = onStop
                )
            }
        }
    }

    UnmatchedConfigsSection(
        receivedConfigs = receivedConfigs,
        onClearReceivedConfigs = onClearReceivedConfigs,
        onUseConfigInProfile = onUseConfigInProfile
    )

    PendingBackupSection(
        pendingBackup = pendingBackup,
        onConfirmBackup = onConfirmBackup,
        onDiscardBackup = onDiscardBackup
    )
}

/** Configs whose names didn't identify a city, waiting for the user to pick one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UnmatchedConfigsSection(
    receivedConfigs: List<WireGuardConfigFile>,
    onClearReceivedConfigs: () -> Unit = {},
    onUseConfigInProfile: (WireGuardConfigFile) -> Unit = {}
) {
    if (receivedConfigs.isEmpty()) return
    Text(
        text = pluralStringResource(
            R.plurals.phone_entry_configs_ready,
            receivedConfigs.size,
            receivedConfigs.size
        ),
        color = TellyportColors.TextPrimary,
        fontSize = TellyportTextSize.Body,
        fontWeight = FontWeight.SemiBold
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        receivedConfigs.forEach { config ->
            TellyportSecondaryButton(
                text = stringResource(R.string.phone_entry_use_in_profile, config.tunnelName),
                icon = Icons.AutoMirrored.Rounded.ArrowForward,
                onClick = { onUseConfigInProfile(config) }
            )
        }
        TellyportSecondaryButton(
            text = stringResource(R.string.clear),
            icon = Icons.Rounded.Delete,
            onClick = onClearReceivedConfigs
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PendingBackupSection(
    pendingBackup: PendingPhoneBackup?,
    onConfirmBackup: () -> Unit,
    onDiscardBackup: () -> Unit
) {
    if (pendingBackup == null) return
    Text(
        text = pluralStringResource(
            if (pendingBackup.fromFile) R.plurals.backup_file_waiting else R.plurals.phone_entry_backup_waiting,
            pendingBackup.profileCount,
            pendingBackup.profileCount
        ),
        color = TellyportColors.TextPrimary,
        fontSize = TellyportTextSize.Body,
        fontWeight = FontWeight.SemiBold
    )
    if (pendingBackup.deletedWireGuardProfileCount > 0) {
        Text(
            text = pluralStringResource(
                R.plurals.backup_deletes_wireguard_configs,
                pendingBackup.deletedWireGuardProfileCount,
                pendingBackup.deletedWireGuardProfileCount
            ),
            color = TellyportColors.Warning,
            fontSize = TellyportTextSize.Secondary
        )
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TellyportConfirmButton(
            text = stringResource(R.string.phone_entry_replace_profiles),
            confirmText = stringResource(R.string.replace_all_profiles),
            icon = Icons.Rounded.Restore,
            onConfirm = onConfirmBackup
        )
        TellyportSecondaryButton(
            text = stringResource(R.string.phone_entry_discard),
            icon = Icons.Rounded.Delete,
            onClick = onDiscardBackup
        )
    }
}

/** Direct download QR code shown when "Send bug report" has no share app on the TV. */
@Composable
internal fun BugReportQrSection(
    phoneEntry: PhoneEntryState,
    onRetry: () -> Unit,
    onStop: () -> Unit
) {
    when (phoneEntry) {
        PhoneEntryState.Off, PhoneEntryState.Starting ->
            Secondary(stringResource(R.string.phone_entry_starting))
        PhoneEntryState.NoNetwork -> {
            Secondary(stringResource(R.string.phone_entry_no_network))
            TellyportSecondaryButton(
                text = stringResource(R.string.try_again),
                icon = Icons.Rounded.PhoneAndroid,
                onClick = onRetry
            )
        }
        PhoneEntryState.Failed -> {
            Secondary(stringResource(R.string.phone_entry_failed))
            TellyportSecondaryButton(
                text = stringResource(R.string.try_again),
                icon = Icons.Rounded.PhoneAndroid,
                onClick = onRetry
            )
        }
        is PhoneEntryState.Running -> {
            val reportUrl = "${phoneEntry.url}/report"
            Row(
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                QrCodeCard(
                    content = reportUrl,
                    size = 160.dp,
                    qrDescription = stringResource(R.string.bug_report_qr_description)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.bug_report_qr_scan),
                        color = TellyportColors.TextPrimary,
                        fontSize = TellyportTextSize.Body,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = reportUrl,
                        color = TellyportColors.Primary,
                        fontSize = TellyportTextSize.Secondary,
                        fontFamily = FontFamily.Monospace
                    )
                    Secondary(stopsText(phoneEntry))
                    TellyportSecondaryButton(
                        text = stringResource(R.string.phone_entry_stop),
                        icon = Icons.Rounded.Close,
                        onClick = onStop
                    )
                }
            }
        }
    }
}

@Composable
private fun Secondary(text: String) {
    Text(text = text, color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary)
}

/** Which Wi-Fi the phone needs, by name when the TV can tell. */
@Composable
private fun stopsText(phoneEntry: PhoneEntryState.Running): String =
    phoneEntry.wifiName?.let { stringResource(R.string.phone_entry_stops_on_wifi, it) }
        ?: stringResource(R.string.phone_entry_stops)
