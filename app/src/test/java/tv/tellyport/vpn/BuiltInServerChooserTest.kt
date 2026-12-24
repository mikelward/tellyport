package tv.tellyport.vpn

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.WireGuardServer

class BuiltInServerChooserTest {
    private val a = WireGuardServer("a", "[Interface]\n# a")
    private val b = WireGuardServer("b", "[Interface]\n# b")
    private val profile = RegionalProfile(
        id = "uk", name = "London", regionCode = "UK", latitude = 51.5, longitude = -0.12,
        vpnBackend = VpnBackend.WIREGUARD, servers = listOf(a, b)
    )

    @Test
    fun triesTheServerThatWorkedLastFirst() = runTest {
        assertEquals(listOf(b, a), BuiltInServerChooser { "b" }.serversFor(profile).servers)
        assertEquals(listOf(a, b), BuiltInServerChooser { "gone" }.serversFor(profile).servers)
        assertEquals(listOf(a, b), BuiltInServerChooser { null }.serversFor(profile).servers)
    }

    @Test
    fun otherVpns_haveNoServers() = runTest {
        val tailscale = profile.copy(vpnBackend = VpnBackend.TAILSCALE_EMBEDDED)
        assertEquals(emptyList<WireGuardServer>(), BuiltInServerChooser { null }.serversFor(tailscale).servers)
    }
}
