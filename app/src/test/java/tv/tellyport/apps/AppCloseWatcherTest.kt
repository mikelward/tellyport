package tv.tellyport.apps

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tv.tellyport.data.AutoDisconnectSettings
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend

class AppCloseWatcherTest {

    private val london = RegionalProfile(
        id = "gb-london",
        name = "London",
        regionCode = "GB",
        latitude = 51.5072,
        longitude = -0.1276,
        vpnBackend = VpnBackend.MULLVAD,
        mappedPackages = listOf("bbc.iplayer.android", "com.channel4.ondemand")
    )

    @Test
    fun turnsOffOnlyAfterObservingAppRunningAndThenStopped() = runTest {
        var running = false
        val closed = mutableListOf<RegionalProfile>()
        val watcher = AppCloseWatcher(
            scope = this,
            settingsProvider = { AutoDisconnectSettings(whenAppCloses = true) },
            activeProfileProvider = { london },
            isPackageRunning = { pkg -> pkg == "bbc.iplayer.android" && running },
            isActivating = { false },
            onClosed = { profile, _ -> closed += profile }
        )

        // Before the app starts, seeing it not running must not turn off the profile.
        assertNull(watcher.checkOnce())
        assertEquals(emptyList<RegionalProfile>(), closed)

        // App starts running.
        running = true
        assertNull(watcher.checkOnce())
        assertEquals(emptyList<RegionalProfile>(), closed)

        // App closes: now it turns off the profile.
        running = false
        assertEquals(london, watcher.checkOnce())
        assertEquals(listOf(london), closed)

        // Subsequent checks stay idle until the app is seen running again.
        assertNull(watcher.checkOnce())
        assertEquals(1, closed.size)
    }

    @Test
    fun ignoresUnknownShizukuStatus_andDoesNotTurnOff() = runTest {
        var state: Boolean? = true
        val closed = mutableListOf<RegionalProfile>()
        val watcher = AppCloseWatcher(
            scope = this,
            settingsProvider = { AutoDisconnectSettings(whenAppCloses = true) },
            activeProfileProvider = { london },
            isPackageRunning = { state },
            isActivating = { false },
            onClosed = { profile, _ -> closed += profile }
        )

        assertNull(watcher.checkOnce())
        // Shizuku unavailable / IPC failed returns null: must not treat as app closed.
        state = null
        assertNull(watcher.checkOnce())
        assertEquals(emptyList<RegionalProfile>(), closed)
    }

    @Test
    fun ignoresOwnForceStop_andDisabledSetting() = runTest {
        var running = true
        var ownStop = false
        var enabled = true
        val closed = mutableListOf<RegionalProfile>()
        val watcher = AppCloseWatcher(
            scope = this,
            settingsProvider = { AutoDisconnectSettings(whenAppCloses = enabled) },
            activeProfileProvider = { london },
            isPackageRunning = { running },
            isActivating = { false },
            isOwnForceStop = { ownStop },
            onClosed = { profile, _ -> closed += profile }
        )

        assertNull(watcher.checkOnce())
        running = false
        ownStop = true
        assertNull(watcher.checkOnce())
        assertEquals(emptyList<RegionalProfile>(), closed)

        ownStop = false
        enabled = false
        assertNull(watcher.checkOnce())
        assertEquals(emptyList<RegionalProfile>(), closed)
    }

    @Test
    fun observesRunningAppDuringOwnForceStopWindow_andTurnsOffAfterWindow() = runTest {
        var running = true
        var ownStop = true
        val closed = mutableListOf<RegionalProfile>()
        val watcher = AppCloseWatcher(
            scope = this,
            settingsProvider = { AutoDisconnectSettings(whenAppCloses = true) },
            activeProfileProvider = { london },
            isPackageRunning = { pkg -> pkg == "bbc.iplayer.android" && running },
            isActivating = { false },
            isOwnForceStop = { ownStop },
            onClosed = { profile, _ -> closed += profile }
        )

        // Relaunched app is observed running while Tellyport's own-force-stop window is still active.
        assertNull(watcher.checkOnce())
        // App closes before the window expires: turn-off is suppressed while window is active.
        running = false
        assertNull(watcher.checkOnce())
        assertEquals(emptyList<RegionalProfile>(), closed)

        // Once the window expires, the earlier running observation still triggers turn-off.
        ownStop = false
        assertEquals(london, watcher.checkOnce())
        assertEquals(listOf(london), closed)
    }

    @Test
    fun keepsConnectionOnWhileSharedAppFromAnotherProfileIsStillRunning() = runTest {
        val running = mutableSetOf("bbc.iplayer.android", "com.itv.hub")
        val closed = mutableListOf<RegionalProfile>()
        val watcher = AppCloseWatcher(
            scope = this,
            settingsProvider = { AutoDisconnectSettings(whenAppCloses = true) },
            activeProfileProvider = { london },
            isPackageRunning = { pkg -> pkg in running },
            isActivating = { false },
            extraPackagesProvider = { setOf("com.itv.hub") },
            onClosed = { profile, _ -> closed += profile }
        )

        assertNull(watcher.checkOnce())
        // Original profile's app is killed, but the compatible app sharing the connection is still running.
        running.remove("bbc.iplayer.android")
        assertNull(watcher.checkOnce())
        assertEquals(emptyList<RegionalProfile>(), closed)

        // Once the shared app closes too, the profile turns off.
        running.remove("com.itv.hub")
        assertEquals(london, watcher.checkOnce())
        assertEquals(listOf(london), closed)
    }

    @Test
    fun defersTurnOff_whenCompatibleAppOpensMidPoll() = runTest {
        var bbcRunning = true
        val extra = mutableSetOf<String>()
        val closed = mutableListOf<RegionalProfile>()
        val watcher = AppCloseWatcher(
            scope = this,
            settingsProvider = { AutoDisconnectSettings(whenAppCloses = true) },
            activeProfileProvider = { london },
            isPackageRunning = { pkg ->
                if (pkg == "bbc.iplayer.android") {
                    val was = bbcRunning
                    if (!was) extra += "com.itv.hub"
                    was
                } else {
                    pkg == "com.itv.hub"
                }
            },
            isActivating = { false },
            extraPackagesProvider = { extra.toSet() },
            onClosed = { profile, _ -> closed += profile }
        )

        assertNull(watcher.checkOnce())
        // BBC stops, and com.itv.hub opens mid-poll: teardown must be deferred.
        bbcRunning = false
        assertNull(watcher.checkOnce())
        assertEquals(emptyList<RegionalProfile>(), closed)
    }

    @Test
    fun forceStopUserService_preservesUnknownWhenPidofFails() {
        val service = tv.tellyport.shizuku.ForceStopUserService()
        assertEquals(
            tv.tellyport.shizuku.ForceStopUserService.PACKAGE_RUNNING,
            service.checkProcessRunning("bbc.iplayer.android") {
                tv.tellyport.shizuku.ForceStopUserService.CommandResult(0, "12345\n")
            }
        )
        assertEquals(
            tv.tellyport.shizuku.ForceStopUserService.PACKAGE_NOT_RUNNING,
            service.checkProcessRunning("bbc.iplayer.android") {
                tv.tellyport.shizuku.ForceStopUserService.CommandResult(1, "")
            }
        )
        assertEquals(
            tv.tellyport.shizuku.ForceStopUserService.PACKAGE_CHECK_FAILED,
            service.checkProcessRunning("bbc.iplayer.android") { null }
        )
        assertEquals(
            tv.tellyport.shizuku.ForceStopUserService.PACKAGE_CHECK_FAILED,
            service.checkProcessRunning("bbc.iplayer.android") {
                tv.tellyport.shizuku.ForceStopUserService.CommandResult(127, "")
            }
        )
    }
}
