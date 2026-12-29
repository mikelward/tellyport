package tv.tellyport.shizuku

import android.os.IBinder
import androidx.annotation.Keep
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Shizuku UserService executing inside Shizuku's privileged shell process (UID 2000),
 * avoiding Android 12+ hidden-API client restrictions on `IActivityManager.Stub.asInterface`.
 */
@Keep
class ForceStopUserService : IForceStopService.Stub() {

    override fun forceStopPackage(packageName: String?): Boolean {
        val target = packageName?.trim().orEmpty()
        if (!PACKAGE_NAME_REGEX.matches(target)) return false

        return try {
            val devNull = File("/dev/null")
            val process = ProcessBuilder("am", "force-stop", target)
                .redirectOutput(devNull)
                .redirectError(devNull)
                .start()
            val finished = process.waitFor(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                false
            } else {
                process.exitValue() == 0
            }
        } catch (ex: Throwable) {
            // Runs in Shizuku's process, where Tellyport's debug log has no sinks, so logcat is the only record.
            android.util.Log.w(TAG, "Failed to run am force-stop", ex)
            false
        }
    }

    override fun listWifiNetworks(): String? = readCommand("cmd", "wifi", "list-networks")

    override fun wifiStatus(): String? = readCommand("cmd", "wifi", "status")

    /**
     * `cmd wifi` has no command to join a saved network, and its `connect-network` needs the
     * password (and root on Android 13 and 14). The call behind [android.net.wifi.WifiManager.enableNetwork]
     * does it by id, with the shell's permission to change networks; it has kept its shape on every version.
     */
    override fun joinWifiNetwork(networkId: Int): Boolean {
        if (networkId < 0) return false
        return try {
            val binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java)
                .invoke(null, "wifi") as? IBinder ?: return false
            val wifi = Class.forName("android.net.wifi.IWifiManager\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder)
            Class.forName("android.net.wifi.IWifiManager")
                .getMethod("enableNetwork", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, String::class.java)
                .invoke(wifi, networkId, true, SHELL_PACKAGE) as Boolean
        } catch (ex: Throwable) {
            // As above: logcat is the only record here. The call carries an id, not the network's name.
            android.util.Log.w(TAG, "Failed to join a Wi-Fi network", ex)
            false
        }
    }

    override fun setTimeZone(timeZoneId: String?): Boolean {
        val target = timeZoneId?.trim().orEmpty()
        if (!isValidTimeZoneId(target)) return false
        return try {
            val binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java)
                .invoke(null, "alarm") as? IBinder ?: return false
            val alarm = Class.forName("android.app.IAlarmManager\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder)
            Class.forName("android.app.IAlarmManager")
                .getMethod("setTimeZone", String::class.java)
                .invoke(alarm, target)
            true
        } catch (ex: Throwable) {
            // As above: logcat is the only record here.
            android.util.Log.w(TAG, "Failed to set system time zone", ex)
            false
        }
    }

    override fun isPackageRunning(packageName: String?): Int {
        val target = packageName?.trim().orEmpty()
        if (!PACKAGE_NAME_REGEX.matches(target)) return PACKAGE_CHECK_FAILED
        return checkProcessRunning(target)
    }

    /**
     * Checks whether [packageName] has a running process using `pidof`.
     * `pidof` exits 0 with PIDs when running and 1 when no process matches; any other exit code,
     * timeout, or execution error returns [PACKAGE_CHECK_FAILED] so callers don't mistake a
     * broken check for an app closing.
     */
    internal fun checkProcessRunning(
        packageName: String,
        commandRunner: (Array<String>) -> CommandResult? = ::runCommand
    ): Int {
        val result = commandRunner(arrayOf("pidof", packageName)) ?: return PACKAGE_CHECK_FAILED
        return when {
            result.exitCode == 0 && result.stdout.isNotBlank() -> PACKAGE_RUNNING
            result.exitCode == 1 && result.stdout.isBlank() -> PACKAGE_NOT_RUNNING
            else -> PACKAGE_CHECK_FAILED
        }
    }

    internal data class CommandResult(val exitCode: Int, val stdout: String)

    /** Runs [command] with a timeout, returning its exit code and stdout, or null if it failed or timed out. */
    private fun runCommand(command: Array<String>): CommandResult? {
        var process: Process? = null
        return try {
            process = ProcessBuilder(*command).redirectError(File("/dev/null")).start()
            // Printed in one go by the system: reading ends when the command does.
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val finished = process.waitFor(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (finished) CommandResult(process.exitValue(), output) else null
        } catch (ex: Throwable) {
            android.util.Log.w(TAG, "Failed to run ${command.joinToString(" ")}", ex)
            null
        } finally {
            process?.destroy()
        }
    }

    /** What [command] prints, or null if it failed. */
    private fun readCommand(vararg command: String): String? =
        runCommand(arrayOf(*command))?.takeIf { it.exitCode == 0 }?.stdout

    override fun destroy() {
        exitProcess(0)
    }

    companion object {
        const val PACKAGE_RUNNING = 1
        const val PACKAGE_NOT_RUNNING = 0
        const val PACKAGE_CHECK_FAILED = -1
        private const val TAG = "ForceStopUserService"
        private const val SHELL_PACKAGE = "com.android.shell"
        private const val COMMAND_TIMEOUT_SECONDS = 3L
        internal val PACKAGE_NAME_REGEX =
            Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
        internal val TIME_ZONE_ID_REGEX =
            Regex("^[A-Za-z0-9_+\\-]+(/[A-Za-z0-9_+\\-]+){0,2}$")
        private val availableZoneIds: Set<String> by lazy {
            java.util.TimeZone.getAvailableIDs().toHashSet()
        }

        internal fun isValidTimeZoneId(id: String): Boolean =
            TIME_ZONE_ID_REGEX.matches(id) && id in availableZoneIds
    }
}
