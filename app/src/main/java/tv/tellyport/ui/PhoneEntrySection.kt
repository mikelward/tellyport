package tv.tellyport.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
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
    onStart: () -> Unit,
    onStop: () -> Unit,
    onConfirmBackup: () -> Unit,
    onDiscardBackup: () -> Unit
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
                Secondary(stringResource(R.string.phone_entry_stops))
                TellyportSecondaryButton(
                    text = stringResource(R.string.phone_entry_stop),
                    icon = Icons.Rounded.Close,
                    onClick = onStop
                )
            }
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

@Composable
private fun Secondary(text: String) {
    Text(text = text, color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary)
}
