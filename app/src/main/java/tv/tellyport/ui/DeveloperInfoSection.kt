package tv.tellyport.ui

import tv.tellyport.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.theme.TellyportColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import tv.tellyport.ui.theme.TellyportTextSize

/** Technical readouts for debugging a TV: the live VPN, the last reboot, and the mock location. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DeveloperInfoSection(
    state: TellyportUiState,
    onOpenTailscale: () -> Unit,
    onTestTailscaleConnect: () -> Unit,
    onTestTailscaleDisconnect: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SetupCard(title = stringResource(R.string.vpn)) {
            InfoRow(
                label = "TRANSPORT_VPN",
                value = if (state.vpnState.isConnected) stringResource(R.string.connected) else stringResource(R.string.not_connected),
                valueColor = if (state.vpnState.isConnected) TellyportColors.Success else TellyportColors.TextSecondary
            )
            InfoRow(label = stringResource(R.string.detected_backend), value = state.vpnState.inferredBackend.displayName)
            InfoRow(
                label = stringResource(R.string.vpn_ipv4_addresses),
                value = state.vpnState.ipv4Addresses.joinToString(", ").ifBlank { stringResource(R.string.none) },
                monospace = true
            )
            InfoRow(label = stringResource(R.string.interface_label), value = state.vpnState.interfaceName ?: stringResource(R.string.none), monospace = true)
            InfoRow(
                label = "NET_CAPABILITY_INTERNET",
                value = if (state.vpnState.hasInternetCapability) stringResource(R.string.yes) else stringResource(R.string.no)
            )
            InfoRow(
                label = stringResource(R.string.saved_session),
                value = state.activeSession?.let { session ->
                    val name = state.profiles.firstOrNull { it.id == session.profileId }?.name ?: session.profileId
                    "$name (${session.vpnBackend.displayName})"
                } ?: stringResource(R.string.none)
            )
            InfoRow(
                label = stringResource(R.string.built_in_tailscale_exit_node),
                value = state.embeddedTailscaleStatus.activeExitNode ?: stringResource(R.string.none)
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TellyportSecondaryButton(text = stringResource(R.string.open_tailscale_app), icon = Icons.Rounded.VpnKey, onClick = onOpenTailscale)
                TellyportSecondaryButton(text = stringResource(R.string.send_tailscale_connect), onClick = onTestTailscaleConnect)
                TellyportSecondaryButton(text = stringResource(R.string.send_tailscale_disconnect), onClick = onTestTailscaleDisconnect)
            }
        }

        SetupCard(title = stringResource(R.string.last_reboot)) {
            val boot = state.bootRecoveryDiagnostics
            if (boot == null) {
                Text(text = stringResource(R.string.nothing_recorded_since_install), color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary)
            } else {
                InfoRow(
                    label = stringResource(R.string.developer_at),
                    value = SimpleDateFormat(stringResource(R.string.yyyy_mm_dd_hh_mm_ss), Locale.US).format(Date(boot.timestampEpochMs)),
                    monospace = true
                )
                InfoRow(
                    label = stringResource(R.string.network),
                    value = if (boot.networkConnected) stringResource(R.string.connected_2, boot.networkType) else boot.networkType
                )
                InfoRow(
                    label = stringResource(R.string.wireless_debugging),
                    value = when {
                        boot.adbWifiTurnedOffAfter -> stringResource(R.string.on_to_start_shizuku_then_off)
                        boot.adbWifiOnAfterRecovery == true -> stringResource(R.string.on)
                        boot.adbWifiOnAfterRecovery == false -> stringResource(R.string.off)
                        else -> stringResource(R.string.not_checked)
                    }
                )
                InfoRow(
                    label = stringResource(R.string.shizuku),
                    value = when {
                        boot.shizukuRunning -> stringResource(R.string.running)
                        boot.shizukuStartAttempted -> stringResource(R.string.didn_t_start)
                        else -> stringResource(R.string.not_running)
                    }
                )
                Text(text = boot.message, color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary)
            }
        }

        SetupCard(title = stringResource(R.string.mock_location)) {
            val mock = state.mockLocationStatus
            InfoRow(
                label = stringResource(R.string.service),
                value = if (mock.isActive) stringResource(R.string.running_2, mock.activeProfileName ?: stringResource(R.string.no_profile)) else stringResource(R.string.stopped),
                valueColor = if (mock.isActive) TellyportColors.Success else TellyportColors.TextSecondary
            )
            InfoRow(label = "GPS_PROVIDER", value = if (mock.gpsProviderRegistered) stringResource(R.string.registered) else stringResource(R.string.not_registered))
            InfoRow(label = "NETWORK_PROVIDER", value = if (mock.networkProviderRegistered) stringResource(R.string.registered) else stringResource(R.string.not_registered))
            InfoRow(
                label = stringResource(R.string.set_to),
                value = formatCoordinates(mock.configuredLatitude, mock.configuredLongitude),
                monospace = true
            )
            InfoRow(
                label = stringResource(R.string.last_fix_with_jitter_under_2),
                value = formatCoordinates(mock.lastInjectedLatitude, mock.lastInjectedLongitude),
                monospace = true
            )
            InfoRow(label = stringResource(R.string.fixes_sent_1_a_second), value = mock.injectionCount.toString(), monospace = true)
            InfoRow(
                label = stringResource(R.string.last_fix_at),
                value = mock.lastUpdatedEpochMs?.let { SimpleDateFormat(stringResource(R.string.hh_mm_ss_sss), Locale.US).format(Date(it)) } ?: "—",
                monospace = true
            )
            if (!mock.errorMessage.isNullOrBlank()) {
                InfoRow(label = stringResource(R.string.last_error), value = mock.errorMessage, valueColor = TellyportColors.Danger)
            }
        }
    }
}

private fun formatCoordinates(latitude: Double?, longitude: Double?): String =
    if (latitude != null && longitude != null) {
        String.format(Locale.US, "%.6f, %.6f", latitude, longitude)
    } else {
        "—"
    }
