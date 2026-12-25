package tv.tellyport.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VpnNetworkMonitorTest {

    private fun vpnCapabilities(): NetworkCapabilities =
        ShadowNetworkCapabilities.newInstance().apply {
            shadowOf(this).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            shadowOf(this).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }

    @Test
    fun onLost_marksDisconnectedEvenWhenAllNetworksStillContainsLostVpn() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val shadowCm = shadowOf(cm)

        val vpnNetwork = ShadowNetwork.newInstance(101)
        shadowCm.addNetwork(vpnNetwork, null)
        shadowCm.setNetworkCapabilities(vpnNetwork, vpnCapabilities())
        shadowCm.setLinkProperties(vpnNetwork, LinkProperties().apply { interfaceName = "tun0" })

        val lostHandles = mutableListOf<Long?>()
        val monitor = VpnNetworkMonitor(context, onVpnLostCallback = { lostHandles.add(it) })
        monitor.start()

        assertTrue(monitor.state.value.isConnected)
        assertEquals(vpnNetwork.networkHandle, monitor.state.value.networkHandle)

        // Simulate Android delivering onLost while deprecated cm.allNetworks still returns vpnNetwork.
        shadowCm.networkCallbacks.forEach { it.onLost(vpnNetwork) }

        assertFalse("Expected disconnected immediately on onLost even when allNetworks is stale", monitor.state.value.isConnected)
        assertEquals(listOf<Long?>(vpnNetwork.networkHandle), lostHandles)

        // A follow-up refresh while allNetworks is still stale must not flip back to connected.
        assertFalse(monitor.refreshState().isConnected)
        assertEquals(listOf<Long?>(vpnNetwork.networkHandle), lostHandles)

        // A new VPN network with a fresh handle connects normally.
        val nextVpn = ShadowNetwork.newInstance(102)
        shadowCm.addNetwork(nextVpn, null)
        shadowCm.setNetworkCapabilities(nextVpn, vpnCapabilities())
        shadowCm.setLinkProperties(nextVpn, LinkProperties().apply { interfaceName = "tun0" })
        shadowCm.networkCallbacks.forEach { it.onAvailable(nextVpn) }

        assertTrue(monitor.state.value.isConnected)
        assertEquals(nextVpn.networkHandle, monitor.state.value.networkHandle)

        monitor.stop()
    }

    @Test
    fun onLost_keepsConnectedWhenAnotherVpnNetworkRemainsActive() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val shadowCm = shadowOf(cm)

        val oldVpn = ShadowNetwork.newInstance(201)
        val newVpn = ShadowNetwork.newInstance(202)
        shadowCm.addNetwork(oldVpn, null)
        shadowCm.setNetworkCapabilities(oldVpn, vpnCapabilities())
        shadowCm.addNetwork(newVpn, null)
        shadowCm.setNetworkCapabilities(newVpn, vpnCapabilities())

        val lostHandles = mutableListOf<Long?>()
        val monitor = VpnNetworkMonitor(context, onVpnLostCallback = { lostHandles.add(it) })
        monitor.start()

        assertTrue(monitor.state.value.isConnected)

        shadowCm.networkCallbacks.forEach { it.onLost(oldVpn) }

        assertTrue(monitor.state.value.isConnected)
        assertEquals(newVpn.networkHandle, monitor.state.value.networkHandle)
        assertTrue(lostHandles.isEmpty())

        monitor.stop()
    }
}
