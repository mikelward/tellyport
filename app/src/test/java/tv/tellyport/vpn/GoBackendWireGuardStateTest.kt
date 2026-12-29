package tv.tellyport.vpn

import androidx.test.core.app.ApplicationProvider
import com.wireguard.android.backend.Tunnel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoBackendWireGuardStateTest {

    private val engine = GoBackendWireGuard(ApplicationProvider.getApplicationContext())

    @Test
    fun aTunnelAndroidTurnsOff_isNoLongerRunning() {
        val tunnel = engine.newTunnel()
        engine.markRunning(tunnel, "gb-lon-wg-001", "[Interface]")
        // As when another app's VPN takes over and Android revokes Tellyport's.
        tunnel.onStateChange(Tunnel.State.DOWN)
        assertEquals(null, engine.runningServer.value)
        assertEquals(null, engine.runningConfig)
    }

    @Test
    fun anEarlierTunnelGoingDown_leavesTheRunningOneAlone() {
        val earlier = engine.newTunnel()
        val running = engine.newTunnel()
        engine.markRunning(running, "gb-lon-wg-002", "[Interface]")
        earlier.onStateChange(Tunnel.State.DOWN)
        assertEquals("gb-lon-wg-002", engine.runningServer.value)
        assertEquals("[Interface]", engine.runningConfig)
    }

    @Test
    fun aTunnelTurnedOffBeforeItIsRecorded_isNotRunning() {
        val tunnel = engine.newTunnel()
        // Android revokes the VPN the moment it's up, before Tellyport records it.
        tunnel.onStateChange(Tunnel.State.DOWN)
        assertEquals(false, engine.markRunning(tunnel, "gb-lon-wg-001", "[Interface]"))
        assertEquals(null, engine.runningServer.value)
        assertEquals(null, engine.runningConfig)
    }

    @Test
    fun renamingRunningServer_updatesRecordedNameWhenConfigMatches() {
        val tunnel = engine.newTunnel()
        val config = "[Interface]\n# A"
        engine.markRunning(tunnel, "gb-lon-wg-001", config)

        // Different config or name leaves the running server alone.
        engine.renameRunningServer("gb-lon-wg-001", "wrong-config", "[Interface]\n# B")
        assertEquals("gb-lon-wg-001", engine.runningServer.value)
        engine.renameRunningServer("other-server", "wrong-name", config)
        assertEquals("gb-lon-wg-001", engine.runningServer.value)

        // Matching name and config updates the running server in place.
        engine.renameRunningServer("gb-lon-wg-001", "Sam's home", config)
        assertEquals("Sam's home", engine.runningServer.value)
        assertEquals(config, engine.runningConfig)
    }
}
