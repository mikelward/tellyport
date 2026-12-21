package tv.tellyport.ui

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
        SetupCard(title = "VPN") {
            InfoRow(
                label = "TRANSPORT_VPN",
                value = if (state.vpnState.isConnected) "Connected" else "Not connected",
                valueColor = if (state.vpnState.isConnected) TellyportColors.Success else TellyportColors.TextSecondary
            )
            InfoRow(label = "Detected backend", value = state.vpnState.inferredBackend.displayName)
            InfoRow(
                label = "VPN IPv4 addresses",
                value = state.vpnState.ipv4Addresses.joinToString(", ").ifBlank { "None" },
                monospace = true
            )
            InfoRow(label = "Interface", value = state.vpnState.interfaceName ?: "None", monospace = true)
            InfoRow(
                label = "NET_CAPABILITY_INTERNET",
                value = if (state.vpnState.hasInternetCapability) "Yes" else "No"
            )
            InfoRow(
                label = "Saved session",
                value = state.activeSession?.let { session ->
                    val name = state.profiles.firstOrNull { it.id == session.profileId }?.name ?: session.profileId
                    "$name (${session.vpnBackend.displayName})"
                } ?: "None"
            )
            InfoRow(
                label = "Built-in Tailscale exit node",
                value = state.embeddedTailscaleStatus.activeExitNode ?: "None"
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TellyportSecondaryButton(text = "Open Tailscale app", icon = Icons.Rounded.VpnKey, onClick = onOpenTailscale)
                TellyportSecondaryButton(text = "Send Tailscale connect", onClick = onTestTailscaleConnect)
                TellyportSecondaryButton(text = "Send Tailscale disconnect", onClick = onTestTailscaleDisconnect)
            }
        }

        SetupCard(title = "Last reboot") {
            val boot = state.bootRecoveryDiagnostics
            if (boot == null) {
                Text(text = "Nothing recorded since install.", color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary)
            } else {
                InfoRow(
                    label = "At",
                    value = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(boot.timestampEpochMs)),
                    monospace = true
                )
                InfoRow(
                    label = "Network",
                    value = if (boot.networkConnected) "Connected (${boot.networkType})" else boot.networkType
                )
                InfoRow(
                    label = "Wireless Debugging",
                    value = when {
                        boot.adbWifiTurnedOffAfter -> "On to start Shizuku, then off"
                        boot.adbWifiOnAfterRecovery == true -> "On"
                        boot.adbWifiOnAfterRecovery == false -> "Off"
                        else -> "Not checked"
                    }
                )
                InfoRow(
                    label = "Shizuku",
                    value = when {
                        boot.shizukuRunning -> "Running"
                        boot.shizukuStartAttempted -> "Didn't start"
                        else -> "Not running"
                    }
                )
                Text(text = boot.message, color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary)
            }
        }

        SetupCard(title = "Mock location") {
            val mock = state.mockLocationStatus
            InfoRow(
                label = "Service",
                value = if (mock.isActive) "Running (${mock.activeProfileName ?: "no profile"})" else "Stopped",
                valueColor = if (mock.isActive) TellyportColors.Success else TellyportColors.TextSecondary
            )
            InfoRow(label = "GPS_PROVIDER", value = if (mock.gpsProviderRegistered) "Registered" else "Not registered")
            InfoRow(label = "NETWORK_PROVIDER", value = if (mock.networkProviderRegistered) "Registered" else "Not registered")
            InfoRow(
                label = "Set to",
                value = formatCoordinates(mock.configuredLatitude, mock.configuredLongitude),
                monospace = true
            )
            InfoRow(
                label = "Last fix (with jitter under 2 m)",
                value = formatCoordinates(mock.lastInjectedLatitude, mock.lastInjectedLongitude),
                monospace = true
            )
            InfoRow(label = "Fixes sent (1 a second)", value = mock.injectionCount.toString(), monospace = true)
            InfoRow(
                label = "Last fix at",
                value = mock.lastUpdatedEpochMs?.let { SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(it)) } ?: "—",
                monospace = true
            )
            if (!mock.errorMessage.isNullOrBlank()) {
                InfoRow(label = "Last error", value = mock.errorMessage, valueColor = TellyportColors.Danger)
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
