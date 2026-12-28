package tv.tellyport.log

import tv.tellyport.data.SyncStatus
import tv.tellyport.ui.SetupStep
import tv.tellyport.ui.TellyportUiState
import tv.tellyport.ui.setupSteps
import tv.tellyport.vpn.ActivationProgress

/**
 * The app's section of a bug report: what a developer needs to read the log, as yes/no answers
 * and counts. Never a profile or app name, a coordinate, a key, a tunnel or exit-node name, or an
 * address (SPEC.md *Privacy*).
 */
object BugReport {

    data class Device(val appVersion: String, val model: String, val sdk: Int)

    fun section(device: Device, state: TellyportUiState, logLines: List<String>): String = buildString {
        appendLine("Tellyport ${device.appVersion} on ${device.model}, Android SDK ${device.sdk}")
        appendLine(
            "Setup: " + setupSteps(state).joinToString("; ") { "${stepName(it.step)} ${yesNo(it.done)}" }
        )
        val byBackend = state.profiles.groupingBy { it.vpnBackend.name.lowercase() }.eachCount()
        appendLine(
            "Profiles: ${state.profiles.size}" +
                (if (byBackend.isEmpty()) "" else " (" + byBackend.entries.joinToString(", ") { "${it.value} ${it.key}" } + ")") +
                "; mapped apps ${state.profiles.sumOf { it.mappedPackages.size }}"
        )
        appendLine(
            "VPN: connected ${yesNo(state.vpnState.isConnected)}; detected ${state.vpnState.inferredBackend.name.lowercase()}; " +
                "saved session ${yesNo(state.activeSession != null)}; check exit country ${yesNo(state.verifyEgressCountry)}; " +
                "block if check fails ${yesNo(state.blockOnFailedCountryCheck)}; " +
                "use local in right country ${yesNo(state.useLocalConnectionInRightCountry)}; " +
                "close incompatible apps ${yesNo(state.closeIncompatibleAppsOnSwitch)}; " +
                "request location after connect ${yesNo(state.requestLocationAfterConnect)}; " +
                "set time zone with Shizuku ${yesNo(state.setTimeZoneWithShizuku)}"
        )
        appendLine(
            "Tellyport's VPN: allowed ${yesNo(state.builtInVpnAllowed)}; " +
                "Mullvad signed in ${yesNo(state.mullvadSignedIn)}; " +
                "NordVPN signed in ${yesNo(state.nordVpnSignedIn)}"
        )
        appendLine(
            "Sync: available ${yesNo(state.cloudSyncAvailable)}; signed in ${yesNo(state.cloudSyncUser != null)}; " +
                "last sync ${syncStatusName(state.cloudSyncStatus)}; VPN sign-ins ${yesNo(state.syncVpnSecrets)}; " +
                "missing VPN setup ${yesNo(state.vpnSyncGap != null)}"
        )
        appendLine(
            "Shizuku: installed ${yesNo(state.shizukuStatus.isInstalled)}; running ${yesNo(state.shizukuStatus.isBinderAlive)}; " +
                "allowed ${yesNo(state.shizukuStatus.isPermissionGranted)}"
        )
        appendLine(
            "Mock location: app selected ${yesNo(state.permissionStatus.isMockLocationAppSelected)}; " +
                "fine location ${yesNo(state.permissionStatus.hasFineLocationPermission)}; active ${yesNo(state.mockLocationStatus.isActive)}"
        )
        appendLine("Last activation: ${activationName(state.activationProgress)}")
        appendLine()
        appendLine("--- log ---")
        logLines.forEach { appendLine(it) }
    }.trimEnd()

    private fun yesNo(value: Boolean) = if (value) "yes" else "no"

    private fun syncStatusName(status: SyncStatus) = when (status) {
        SyncStatus.Idle -> "none"
        SyncStatus.Syncing -> "in progress"
        is SyncStatus.Synced -> "ok"
        SyncStatus.Failed -> "failed"
    }

    private fun stepName(step: SetupStep) = step.name.lowercase()

    private fun activationName(progress: ActivationProgress) = when (progress) {
        ActivationProgress.Idle -> "none"
        is ActivationProgress.InProgress -> "in progress"
        is ActivationProgress.Active -> "active"
        is ActivationProgress.Warning -> "warning"
    }
}
