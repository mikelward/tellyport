package tv.tellyport.vpn

import android.net.ConnectivityManager
import android.net.LinkProperties
import java.net.Inet6Address
import java.net.InetAddress
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TailscaleNetworkTest {

    @Test
    fun networkInterfacesJson_listsThisMachinesLoopback() {
        val interfaces = Json.decodeFromString(
            ListSerializer(NetworkInterfaceDto.serializer()),
            networkInterfacesJson()
        )
        val loopback = interfaces.single { it.loopback }
        assertTrue(loopback.up)
        assertTrue(loopback.addresses.toString(), "127.0.0.1/8" in loopback.addresses)
    }

    @Test
    fun cidr_dropsTheScopeFromALinkLocalAddress() {
        val bytes = InetAddress.getByName("fe80::1").address
        assertEquals("fe80:0:0:0:0:0:0:1/64", cidr(Inet6Address.getByAddress(null, bytes, 7), 64))
        assertEquals("192.0.2.5/24", cidr(InetAddress.getByName("192.0.2.5"), 24))
    }

    @Test
    fun watchDirectNetworks_reportsANetworkComingChangingAndGoing() {
        val context = RuntimeEnvironment.getApplication()
        val connectivity = shadowOf(context.getSystemService(ConnectivityManager::class.java))
        val appsOwn = connectivity.networkCallbacks.toSet()
        var changes = 0
        watchDirectNetworks(context) { changes++ }
        val callback = (connectivity.networkCallbacks - appsOwn).single()
        val network = ShadowNetwork.newInstance(1)

        callback.onAvailable(network)
        callback.onLinkPropertiesChanged(network, LinkProperties())
        callback.onLost(network)

        assertEquals(3, changes)
    }
}
