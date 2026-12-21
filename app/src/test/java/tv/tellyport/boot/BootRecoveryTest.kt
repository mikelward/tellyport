package tv.tellyport.boot

import android.app.job.JobScheduler
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.BootRecoveryDiagnostics

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BootRecoveryTest {

    private class FakeBootPlatform(
        private val networkResult: NetworkReadyResult,
        private val writeSecureGranted: Boolean,
        private val enableWifiSuccess: Boolean = true,
        private val shizukuAliveStates: MutableList<Boolean> = mutableListOf(false, true),
        private val startShizukuResult: Boolean = true,
        private val shizukuInstalled: Boolean = true,
        var wirelessDebuggingOn: Boolean = false,
        private val disableWifiSuccess: Boolean = true
    ) : BootRecoveryPlatform {
        var enableWirelessDebuggingCalled = false
        var disableWirelessDebuggingCalled = false
        var attemptStartShizukuCalled = false

        override suspend fun awaitWifiOrEthernet(timeoutMs: Long): NetworkReadyResult = networkResult

        override fun hasWriteSecureSettingsPermission(): Boolean = writeSecureGranted

        override fun isWirelessDebuggingEnabled(): Boolean = wirelessDebuggingOn

        override fun enableWirelessDebugging(): Boolean {
            enableWirelessDebuggingCalled = true
            if (enableWifiSuccess) wirelessDebuggingOn = true
            return enableWifiSuccess
        }

        override fun disableWirelessDebugging(): Boolean {
            disableWirelessDebuggingCalled = true
            if (disableWifiSuccess) wirelessDebuggingOn = false
            return disableWifiSuccess
        }

        override fun isShizukuInstalled(): Boolean = shizukuInstalled

        override fun isShizukuBinderAlive(): Boolean {
            return if (shizukuAliveStates.size > 1) {
                shizukuAliveStates.removeAt(0)
            } else {
                shizukuAliveStates.firstOrNull() ?: false
            }
        }

        override fun attemptStartShizuku(): Boolean {
            attemptStartShizukuCalled = true
            return startShizukuResult
        }

        override fun currentTimeEpochMs(): Long = 1_730_000_000_000L
    }

    @Test
    fun bootRecoveryReceiver_schedulesBootRecoveryJobServiceOnBootCompletedAndIgnoresOtherActions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        scheduler.cancelAll()

        val receiver = BootRecoveryReceiver()
        receiver.onReceive(context, Intent(Intent.ACTION_TIME_CHANGED))
        assertNull(scheduler.getPendingJob(BootRecoveryJobService.JOB_ID))

        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        val scheduled = scheduler.getPendingJob(BootRecoveryJobService.JOB_ID)
        assertNotNull(scheduled)
        assertEquals(BootRecoveryJobService::class.java.name, scheduled?.service?.className)
    }

    @Test
    fun bootRecovery_enablesAdbWifiAndWakesOfflineShizukuOnceEthernetReady() = runTest {
        val platform = FakeBootPlatform(
            networkResult = NetworkReadyResult(connected = true, transportLabel = "Ethernet"),
            writeSecureGranted = true,
            shizukuAliveStates = mutableListOf(false, true)
        )
        var recorded: BootRecoveryDiagnostics? = null

        val helper = ShizukuBootHelper(
            platform = platform,
            recordDiagnostics = { recorded = it },
            shizukuRecheckDelayMs = 100L
        )

        val result = helper.runBootRecovery()

        assertTrue(platform.enableWirelessDebuggingCalled)
        assertTrue(platform.attemptStartShizukuCalled)
        assertEquals(result, recorded)
        assertTrue(result.networkConnected)
        assertEquals("Ethernet", result.networkType)
        assertTrue(result.adbWifiEnabled)
        assertTrue(result.shizukuRunning)
        assertTrue(result.shizukuStartAttempted)
        assertFalse("Wireless Debugging must not stay on after Shizuku starts", platform.wirelessDebuggingOn)
        assertTrue(result.adbWifiTurnedOffAfter)
        assertEquals(false, result.adbWifiOnAfterRecovery)
    }

    @Test
    fun bootRecovery_turnsWirelessDebuggingOffEvenWhenShizukuNeverStarts() = runTest {
        val platform = FakeBootPlatform(
            networkResult = NetworkReadyResult(connected = true, transportLabel = "Wi-Fi"),
            writeSecureGranted = true,
            shizukuAliveStates = mutableListOf(false)
        )

        val result = ShizukuBootHelper(
            platform = platform,
            recordDiagnostics = {},
            shizukuRecheckDelayMs = 1_000L,
            shizukuWaitTimeoutMs = 10_000L
        ).runBootRecovery()

        assertTrue(platform.attemptStartShizukuCalled)
        assertFalse(result.shizukuRunning)
        assertFalse(platform.wirelessDebuggingOn)
        assertTrue(result.adbWifiTurnedOffAfter)
    }

    @Test
    fun bootRecovery_waitsForSlowShizukuBeforeTurningWirelessDebuggingOff() = runTest {
        var turnedOffWhileShizukuOffline = false
        val alive = mutableListOf(false, false, false, false, true)
        val platform = object : BootRecoveryPlatform {
            var on = false
            var started = false
            override suspend fun awaitWifiOrEthernet(timeoutMs: Long) = NetworkReadyResult(true, "Wi-Fi")
            override fun hasWriteSecureSettingsPermission() = true
            override fun isWirelessDebuggingEnabled() = on
            override fun enableWirelessDebugging(): Boolean { on = true; return true }
            override fun disableWirelessDebugging(): Boolean {
                if (alive.first() == false) turnedOffWhileShizukuOffline = true
                on = false
                return true
            }
            override fun isShizukuInstalled() = true
            override fun isShizukuBinderAlive(): Boolean =
                if (alive.size > 1) alive.removeAt(0) else alive.first()
            override fun attemptStartShizuku(): Boolean { started = true; return true }
            override fun currentTimeEpochMs() = 0L
        }

        val result = ShizukuBootHelper(
            platform = platform,
            recordDiagnostics = {},
            shizukuRecheckDelayMs = 2_000L,
            shizukuWaitTimeoutMs = 60_000L
        ).runBootRecovery()

        assertTrue(result.shizukuRunning)
        assertFalse(turnedOffWhileShizukuOffline)
        assertFalse(platform.on)
    }

    @Test
    fun bootRecovery_turnsWirelessDebuggingOffWhenStoppedWhileWaitingForShizuku() = runTest {
        val platform = FakeBootPlatform(
            networkResult = NetworkReadyResult(connected = true, transportLabel = "Wi-Fi"),
            writeSecureGranted = true,
            shizukuAliveStates = mutableListOf(false)
        )
        val helper = ShizukuBootHelper(
            platform = platform,
            recordDiagnostics = {},
            shizukuRecheckDelayMs = 2_000L,
            shizukuWaitTimeoutMs = 60_000L
        )

        val job = launch { helper.runBootRecovery() }
        advanceTimeBy(5_000L)
        assertTrue(platform.wirelessDebuggingOn)
        job.cancelAndJoin()

        assertFalse(platform.wirelessDebuggingOn)
    }

    @Test
    fun bootRecovery_leavesWirelessDebuggingTheUserTurnedOnAlone() = runTest {
        val platform = FakeBootPlatform(
            networkResult = NetworkReadyResult(connected = true, transportLabel = "Wi-Fi"),
            writeSecureGranted = true,
            shizukuAliveStates = mutableListOf(false, true),
            wirelessDebuggingOn = true
        )

        val result = ShizukuBootHelper(
            platform = platform,
            recordDiagnostics = {},
            shizukuRecheckDelayMs = 100L
        ).runBootRecovery()

        assertFalse(platform.enableWirelessDebuggingCalled)
        assertFalse(platform.disableWirelessDebuggingCalled)
        assertTrue(platform.wirelessDebuggingOn)
        assertTrue(result.adbWifiEnabled)
        assertFalse(result.adbWifiTurnedOffAfter)
    }

    @Test
    fun bootRecovery_withoutShizukuInstalled_neverTurnsOnWirelessDebugging() = runTest {
        val platform = FakeBootPlatform(
            networkResult = NetworkReadyResult(connected = true, transportLabel = "Ethernet"),
            writeSecureGranted = true,
            shizukuInstalled = false
        )

        val result = ShizukuBootHelper(
            platform = platform,
            recordDiagnostics = {},
            shizukuRecheckDelayMs = 100L
        ).runBootRecovery()

        assertFalse(platform.enableWirelessDebuggingCalled)
        assertFalse(platform.attemptStartShizukuCalled)
        assertFalse(platform.wirelessDebuggingOn)
        assertFalse(result.adbWifiEnabled)
        assertTrue(result.message.contains("Shizuku not installed"))
    }

    @Test
    fun bootRecovery_recordsWirelessDebuggingStateItDidNotTouch() = runTest {
        val platform = FakeBootPlatform(
            networkResult = NetworkReadyResult(connected = true, transportLabel = "Ethernet"),
            writeSecureGranted = false,
            shizukuInstalled = false,
            wirelessDebuggingOn = true
        )

        val result = ShizukuBootHelper(platform = platform, recordDiagnostics = {}).runBootRecovery()

        assertFalse(platform.enableWirelessDebuggingCalled)
        assertEquals(true, result.adbWifiOnAfterRecovery)
    }

    @Test
    fun bootRecovery_whenShizukuAlreadyRunning_leavesWirelessDebuggingOff() = runTest {
        val platform = FakeBootPlatform(
            networkResult = NetworkReadyResult(connected = true, transportLabel = "Ethernet"),
            writeSecureGranted = true,
            shizukuAliveStates = mutableListOf(true)
        )

        val result = ShizukuBootHelper(platform = platform, recordDiagnostics = {}).runBootRecovery()

        assertFalse(platform.enableWirelessDebuggingCalled)
        assertFalse(platform.attemptStartShizukuCalled)
        assertTrue(result.shizukuRunning)
    }

    @Test
    fun bootRecovery_withoutWriteSecureSettings_skipsAdbWifiToggle() = runTest {
        val platform = FakeBootPlatform(
            networkResult = NetworkReadyResult(connected = true, transportLabel = "Wi-Fi"),
            writeSecureGranted = false,
            shizukuAliveStates = mutableListOf(true)
        )

        val helper = ShizukuBootHelper(
            platform = platform,
            recordDiagnostics = {},
            shizukuRecheckDelayMs = 0L
        )

        val result = helper.runBootRecovery()

        assertFalse(platform.enableWirelessDebuggingCalled)
        assertFalse(platform.attemptStartShizukuCalled)
        assertFalse(result.writeSecureSettingsGranted)
        assertFalse(result.adbWifiEnabled)
        assertTrue(result.shizukuRunning)
    }

    @Test
    fun bootRecovery_whenNetworkTimesOut_skipsRecoveryAndRecordsOfflineDiagnostics() = runTest {
        val platform = FakeBootPlatform(
            networkResult = NetworkReadyResult(connected = false, transportLabel = "Timed out (60s)"),
            writeSecureGranted = true,
            shizukuAliveStates = mutableListOf(false)
        )
        var recorded: BootRecoveryDiagnostics? = null

        val helper = ShizukuBootHelper(
            platform = platform,
            recordDiagnostics = { recorded = it },
            shizukuRecheckDelayMs = 0L
        )

        val result = helper.runBootRecovery()

        assertFalse(platform.enableWirelessDebuggingCalled)
        assertFalse(platform.attemptStartShizukuCalled)
        assertFalse(result.networkConnected)
        assertFalse(result.adbWifiEnabled)
        assertEquals(result, recorded)
    }
}
