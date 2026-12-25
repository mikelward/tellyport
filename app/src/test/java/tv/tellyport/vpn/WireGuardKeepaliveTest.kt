package tv.tellyport.vpn

import org.junit.Assert.assertEquals
import org.junit.Test

class WireGuardKeepaliveTest {
    @Test
    fun aPeerWithoutAKeepalive_getsOne() {
        val config = "[Interface]\nPrivateKey = example\nAddress = 10.64.0.2/32\n\n[Peer]\nPublicKey = example-peer\nEndpoint = 198.51.100.1:51820"
        assertEquals(
            "[Interface]\nPrivateKey = example\nAddress = 10.64.0.2/32\n\n[Peer]\nPublicKey = example-peer\nEndpoint = 198.51.100.1:51820\nPersistentKeepalive = 25\n",
            withKeepalive(config)
        )
    }

    @Test
    fun aPeersOwnKeepalive_isKept_andEachPeerIsSeenTo() {
        val config = "[Peer]\nPublicKey = a\npersistentkeepalive = 10\n[Peer]\nPublicKey = b\n"
        assertEquals(
            "[Peer]\nPublicKey = a\npersistentkeepalive = 10\n[Peer]\nPublicKey = b\nPersistentKeepalive = 25\n",
            withKeepalive(config)
        )
    }

    @Test
    fun theInterface_neverGetsOne() {
        assertEquals("[Interface]\nPrivateKey = example\n", withKeepalive("[Interface]\nPrivateKey = example"))
    }

    @Test
    fun aZeroOrOffKeepalive_isReplacedWithADefault() {
        assertEquals(
            "[Peer]\nPublicKey = a\nPersistentKeepalive = 25\n",
            withKeepalive("[Peer]\nPublicKey = a\nPersistentKeepalive = 0\n")
        )
        assertEquals(
            "[Peer]\nPublicKey = a\nPersistentKeepalive = 25\n",
            withKeepalive("[Peer]\nPublicKey = a\nPersistentKeepalive = off\n")
        )
    }

    @Test
    fun leadingUtf8Bom_isStripped() {
        val config = "\uFEFF[Interface]\nPrivateKey = example\n[Peer]\nPublicKey = a"
        assertEquals(
            "[Interface]\nPrivateKey = example\n[Peer]\nPublicKey = a\nPersistentKeepalive = 25\n",
            withKeepalive(config)
        )
    }
}
