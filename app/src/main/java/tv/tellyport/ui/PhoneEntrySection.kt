package tv.tellyport.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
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
import tv.tellyport.ui.components.TellyportPrimaryButton
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTextSize

/** Setup's "Send from your phone" card: a button, then a QR code and link while the page runs. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhoneEntrySection(
    phoneEntry: PhoneEntryState,
    pendingBackup: PendingPhoneBackup?,
    receivedConfigs: List<WireGuardConfigFile> = emptyList(),
    copiedConfigs: Set<String> = emptySet(),
    onStart: () -> Unit,
    onStop: () -> Unit,
    onConfirmBackup: () -> Unit,
    onDiscardBackup: () -> Unit,
    onCopyConfigAndOpenWgTunnel: (WireGuardConfigFile) -> Unit = {},
    onClearReceivedConfigs: () -> Unit = {},
    onUseConfigInProfile: (WireGuardConfigFile) -> Unit = {}
) {
    when (phoneEntry) {
        PhoneEntryState.Off -> {
            Secondary(stringResource(R.string.phone_entry_intro))
            TellyportPrimaryButton(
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

    if (receivedConfigs.isNotEmpty()) {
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
                if (config.fileName in copiedConfigs) {
                    // Back from WG Tunnel: the next step comes first, copying again second.
                    TellyportPrimaryButton(
                        text = stringResource(R.string.phone_entry_use_in_profile, config.tunnelName),
                        icon = Icons.AutoMirrored.Rounded.ArrowForward,
                        onClick = { onUseConfigInProfile(config) }
                    )
                    TellyportSecondaryButton(
                        text = stringResource(R.string.phone_entry_copy_open_wg, config.tunnelName),
                        icon = Icons.Rounded.ContentCopy,
                        onClick = { onCopyConfigAndOpenWgTunnel(config) }
                    )
                } else {
                    TellyportPrimaryButton(
                        text = stringResource(R.string.phone_entry_copy_open_wg, config.tunnelName),
                        icon = Icons.Rounded.ContentCopy,
                        onClick = { onCopyConfigAndOpenWgTunnel(config) }
                    )
                }
            }
            TellyportSecondaryButton(
                text = stringResource(R.string.clear),
                icon = Icons.Rounded.Delete,
                onClick = onClearReceivedConfigs
            )
        }
    }

    if (pendingBackup != null) {
        Text(
            text = pluralStringResource(
                R.plurals.phone_entry_backup_waiting,
                pendingBackup.profileCount,
                pendingBackup.profileCount
            ),
            color = TellyportColors.TextPrimary,
            fontSize = TellyportTextSize.Body,
            fontWeight = FontWeight.SemiBold
        )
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
