package tv.tellyport.boot

import com.mikelward.androidlog.safe
import tv.tellyport.log.TellyportLog
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import tv.tellyport.data.BootRecoveryDiagnostics
import tv.tellyport.shizuku.ShizukuForceStopper

/**
 * Result of waiting for Wi-Fi or Ethernet connectivity after boot.
 */
data class NetworkReadyResult(
    val connected: Boolean,
    val transportLabel: String
)

/**
 * Injectable platform bridge for [ShizukuBootHelper] enabling deterministic JVM unit testing.
 */
interface BootRecoveryPlatform {
    suspend fun awaitWifiOrEthernet(timeoutMs: Long): NetworkReadyResult
    fun hasWriteSecureSettingsPermission(): Boolean
    fun isWirelessDebuggingEnabled(): Boolean
    fun enableWirelessDebugging(): Boolean
    fun disableWirelessDebugging(): Boolean
    fun isShizukuInstalled(): Boolean
    fun isShizukuBinderAlive(): Boolean
    fun attemptStartShizuku(): Boolean
    fun currentTimeEpochMs(): Long
}

class AndroidBootRecoveryPlatform(
    private val context: Context
) : BootRecoveryPlatform {

    private val appContext = context.applicationContext

    override suspend fun awaitWifiOrEthernet(timeoutMs: Long): NetworkReadyResult {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return NetworkReadyResult(false, "Unavailable")

        detectCurrentWifiOrEthernet(cm)?.let { return it }

        val deferred = CompletableDeferred<NetworkReadyResult>()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = cm.getNetworkCapabilities(network)
                val label = transportLabel(caps)
                if (label != null && !deferred.isCompleted) {
                    deferred.complete(NetworkReadyResult(true, label))
                }
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) {
                val label = transportLabel(networkCapabilities)
                if (label != null && !deferred.isCompleted) {
                    deferred.complete(NetworkReadyResult(true, label))
                }
            }
        }

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()

        var registered = false
        try {
            cm.registerNetworkCallback(request, callback)
            registered = true
            // Re-check immediately after registration to avoid a race.
            detectCurrentWifiOrEthernet(cm)?.let { return it }
            return withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: NetworkReadyResult(false, "Timed out (${timeoutMs / 1000}s)")
        } catch (sec: SecurityException) {
            TellyportLog.failure(sec, "boot: Failed to register network callback during boot recovery")
            return NetworkReadyResult(false, "Network state permission denied")
        } finally {
            if (registered) {
                try {
                    cm.unregisterNetworkCallback(callback)
                } catch (ex: IllegalArgumentException) {
                    // Already unregistered by the system.
                    TellyportLog.event("boot: Boot recovery network callback already unregistered: %s", safe(ex.javaClass.simpleName))
                }
            }
        }
    }

    override fun hasWriteSecureSettingsPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED
    }

    override fun isWirelessDebuggingEnabled(): Boolean {
        return try {
            Settings.Global.getInt(appContext.contentResolver, ADB_WIFI_ENABLED_KEY, 0) == 1
        } catch (ex: Exception) {
            // Unknown state: report "off" so recovery turns it on and, crucially, off again.
            TellyportLog.failure(ex, "boot: Failed to read Wireless Debugging state")
            false
        }
    }

    override fun enableWirelessDebugging(): Boolean = setWirelessDebugging(true)

    override fun disableWirelessDebugging(): Boolean = setWirelessDebugging(false)

    private fun setWirelessDebugging(enabled: Boolean): Boolean {
        val verb = if (enabled) "enabling" else "disabling"
        return try {
            Settings.Global.putInt(appContext.contentResolver, ADB_WIFI_ENABLED_KEY, if (enabled) 1 else 0)
        } catch (sec: SecurityException) {
            TellyportLog.failure(sec, "boot: Permission denied %s Wireless Debugging", safe(verb))
            false
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "boot: Failed %s Wireless Debugging", safe(verb))
            false
        }
    }

    override fun isShizukuInstalled(): Boolean {
        return try {
            appContext.packageManager.getPackageInfo(ShizukuForceStopper.SHIZUKU_PACKAGE, 0)
            true
        } catch (ex: PackageManager.NameNotFoundException) {
            TellyportLog.event("boot: Shizuku is not installed; skipping its boot recovery: %s", safe(ex.javaClass.simpleName))
            false
        }
    }

    override fun isShizukuBinderAlive(): Boolean {
        return try {
            Shizuku.pingBinder()
        } catch (ex: Throwable) {
            TellyportLog.event("boot: Shizuku binder ping failed during boot recovery: %s", safe(ex.javaClass.simpleName))
            false
        }
    }

    override fun attemptStartShizuku(): Boolean {
        val pm = appContext.packageManager
        val launchIntent = pm.getLeanbackLaunchIntentForPackage(ShizukuForceStopper.SHIZUKU_PACKAGE)
            ?: pm.getLaunchIntentForPackage(ShizukuForceStopper.SHIZUKU_PACKAGE)
            ?: return false

        return try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(launchIntent)
            true
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "boot: Failed to launch Shizuku during boot recovery")
            false
        }
    }

    override fun currentTimeEpochMs(): Long = System.currentTimeMillis()

    private fun detectCurrentWifiOrEthernet(cm: ConnectivityManager): NetworkReadyResult? {
        @Suppress("DEPRECATION")
        val networks = try {
            cm.allNetworks.toList()
        } catch (sec: SecurityException) {
            TellyportLog.failure(sec, "boot: Falling back to activeNetwork after allNetworks SecurityException")
            listOfNotNull(cm.activeNetwork)
        }
        for (network in networks) {
            val label = transportLabel(cm.getNetworkCapabilities(network))
            if (label != null) {
                return NetworkReadyResult(true, label)
            }
        }
        return null
    }

    private fun transportLabel(caps: NetworkCapabilities?): String? {
        if (caps == null) return null
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            else -> null
        }
    }

    companion object {
        const val ADB_WIFI_ENABLED_KEY = "adb_wifi_enabled"
    }
}

/**
 * Orchestrates post-boot recovery for Shizuku once Wi-Fi or Ethernet is online, persisting
 * results to Jetpack DataStore.
 *
 * Shizuku needs Wireless Debugging (`adb_wifi_enabled`) only to start. Recovery turns it on only
 * when Shizuku is installed and not already running, waits for Shizuku's binder, then turns it off
 * again if recovery was the one that turned it on, so ADB isn't left listening on the network.
 * A Wireless Debugging setting the user turned on themselves is left alone.
 */
class ShizukuBootHelper(
    private val platform: BootRecoveryPlatform,
    private val recordDiagnostics: suspend (BootRecoveryDiagnostics) -> Unit,
    private val networkWaitTimeoutMs: Long = DEFAULT_NETWORK_WAIT_TIMEOUT_MS,
    private val shizukuRecheckDelayMs: Long = DEFAULT_SHIZUKU_RECHECK_DELAY_MS,
    private val shizukuWaitTimeoutMs: Long = DEFAULT_SHIZUKU_WAIT_TIMEOUT_MS
) {
    suspend fun runBootRecovery(): BootRecoveryDiagnostics {
        val networkResult = platform.awaitWifiOrEthernet(networkWaitTimeoutMs)
        val hasWriteSecure = platform.hasWriteSecureSettingsPermission()
        val shizukuInstalled = platform.isShizukuInstalled()

        var shizukuAlive = shizukuInstalled && platform.isShizukuBinderAlive()
        var adbWifiEnabled = false
        var recoveryTurnedOnAdbWifi = false
        var startAttempted = false

        var adbWifiTurnedOffAfter = false

        try {
            if (networkResult.connected && shizukuInstalled && !shizukuAlive) {
                if (hasWriteSecure) {
                    if (platform.isWirelessDebuggingEnabled()) {
                        adbWifiEnabled = true
                    } else {
                        adbWifiEnabled = platform.enableWirelessDebugging()
                        recoveryTurnedOnAdbWifi = adbWifiEnabled
                    }
                }
                startAttempted = platform.attemptStartShizuku()
                if (startAttempted) {
                    shizukuAlive = awaitShizukuBinder()
                }
            }
        } finally {
            // Also runs when the job is stopped mid-wait, so ADB is never left listening.
            if (recoveryTurnedOnAdbWifi) {
                adbWifiTurnedOffAfter = platform.disableWirelessDebugging()
            }
        }

        // Read whatever the setting is now, touched or not, so diagnostics never guess.
        val adbWifiOnAfterRecovery = platform.isWirelessDebuggingEnabled()

        val summary = buildString {
            if (!networkResult.connected) {
                append("Network offline after boot (${networkResult.transportLabel}).")
            } else if (!shizukuInstalled) {
                append("Network ready (${networkResult.transportLabel}). ")
                append("Shizuku not installed, so Wireless Debugging was left alone.")
            } else {
                append("Network ready (${networkResult.transportLabel}). ")
                when {
                    !startAttempted && shizukuAlive -> Unit
                    !hasWriteSecure ->
                        append("WRITE_SECURE_SETTINGS not granted (cannot toggle adb_wifi_enabled). ")
                    recoveryTurnedOnAdbWifi && adbWifiTurnedOffAfter ->
                        append("Wireless Debugging turned on to start Shizuku, then off again. ")
                    recoveryTurnedOnAdbWifi ->
                        append("Wireless Debugging turned on to start Shizuku but could not be turned off. ")
                    adbWifiEnabled -> append("Wireless Debugging was already on. ")
                    else -> append("Failed to enable Wireless Debugging. ")
                }
                append(
                    when {
                        shizukuAlive -> "Shizuku binder online."
                        startAttempted -> "Shizuku offline (wake attempted)."
                        else -> "Shizuku offline (app not launchable)."
                    }
                )
            }
        }.trim()

        val diagnostics = BootRecoveryDiagnostics(
            timestampEpochMs = platform.currentTimeEpochMs(),
            networkConnected = networkResult.connected,
            networkType = networkResult.transportLabel,
            writeSecureSettingsGranted = hasWriteSecure,
            adbWifiEnabled = adbWifiEnabled,
            shizukuRunning = shizukuAlive,
            shizukuStartAttempted = startAttempted,
            message = summary,
            adbWifiTurnedOffAfter = adbWifiTurnedOffAfter,
            adbWifiOnAfterRecovery = adbWifiOnAfterRecovery
        )
        recordDiagnostics(diagnostics)
        return diagnostics
    }

    private suspend fun awaitShizukuBinder(): Boolean {
        if (platform.isShizukuBinderAlive()) return true
        return withTimeoutOrNull(shizukuWaitTimeoutMs) {
            while (!platform.isShizukuBinderAlive()) {
                delay(shizukuRecheckDelayMs.coerceAtLeast(MIN_SHIZUKU_RECHECK_DELAY_MS))
            }
            true
        } ?: false
    }

    companion object {
        const val DEFAULT_NETWORK_WAIT_TIMEOUT_MS: Long = 60_000L
        const val DEFAULT_SHIZUKU_RECHECK_DELAY_MS: Long = 2_000L
        const val DEFAULT_SHIZUKU_WAIT_TIMEOUT_MS: Long = 60_000L
        private const val MIN_SHIZUKU_RECHECK_DELAY_MS: Long = 100L
    }
}
