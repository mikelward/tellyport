package tv.tellyport.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WithoutIpv6Test {
    private val key = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="

    private fun config(address: String, dns: String, vararg allowedIps: String) =
        "[Interface]\nPrivateKey = $key\n$address\n$dns\n" + allowedIps.joinToString("") {
            "[Peer]\nPublicKey = $key\n$it\nEndpoint = [2001:db8::5]:51820\n"
        }

    @Test
    fun aFullTunnel_losesItsIpv6AddressDnsAndRoutes_butKeepsItsServer() {
        val dual = config("Address = 10.2.0.2/32, 2001:db8::2/128", "DNS = 10.2.0.1, 2001:db8::1", "AllowedIPs = 0.0.0.0/0, ::/0")
        val result = withoutIpv6(dual)
        assertEquals(config("Address = 10.2.0.2/32", "DNS = 10.2.0.1", "AllowedIPs = 0.0.0.0/0"), result)
        assertNotNull(parseWireGuardConfig(result))
    }

    @Test
    fun linesThatOnlyHaveIpv6_areDropped_soTheConfigStillReads() {
        val split = config("Address = 10.2.0.2/32\nAddress = 2001:db8::2/128", "DNS = 10.2.0.1", "AllowedIPs = 0.0.0.0/0\nAllowedIPs = ::/0")
        val result = withoutIpv6(split)
        assertFalse(result.contains("db8::2"))
        assertFalse(result.contains("::/0"))
        assertNotNull(parseWireGuardConfig(result))
    }

    @Test
    fun ipv6RoutesStay_whenAndroidWouldOtherwiseSendIpv6Home() {
        val pieces = config("Address = 10.2.0.2/32, 2001:db8::2/128", "DNS = 10.2.0.1", "AllowedIPs = 0.0.0.0/1, 128.0.0.0/1, ::/0")
        assertTrue(withoutIpv6(pieces).contains("AllowedIPs = 0.0.0.0/1, 128.0.0.0/1, ::/0"))
        val twoPeers = config("Address = 10.2.0.2/32", "DNS = 10.2.0.1", "AllowedIPs = 0.0.0.0/0, ::/0", "AllowedIPs = 10.9.0.0/16")
        assertTrue(withoutIpv6(twoPeers).contains("AllowedIPs = 0.0.0.0/0, ::/0"))
    }

    @Test
    fun aConfigThatNeedsIpv6_isLeftAlone() {
        val ipv6Only = config("Address = 2001:db8::2/128", "DNS = 2001:db8::1", "AllowedIPs = 0.0.0.0/0, ::/0")
        assertEquals(ipv6Only, withoutIpv6(ipv6Only))
        val ipv6Dns = config("Address = 10.2.0.2/32, 2001:db8::2/128", "DNS = 2001:db8::1", "AllowedIPs = 0.0.0.0/0, ::/0")
        assertEquals(ipv6Dns, withoutIpv6(ipv6Dns))
        // A search domain isn't a DNS server.
        val ipv6DnsAndDomain = config("Address = 10.2.0.2/32, 2001:db8::2/128", "DNS = 2001:db8::1, lan", "AllowedIPs = 0.0.0.0/0, ::/0")
        assertEquals(ipv6DnsAndDomain, withoutIpv6(ipv6DnsAndDomain))
    }

    @Test
    fun aSearchDomainStays_besideAnIpv4DnsServer() {
        val dual = config("Address = 10.2.0.2/32", "DNS = 10.2.0.1, 2001:db8::1, lan", "AllowedIPs = 0.0.0.0/0")
        assertTrue(withoutIpv6(dual).contains("DNS = 10.2.0.1, lan\n"))
    }

    @Test
    fun anyIpv6AddressBeyondTheLocalNetwork_countsAsIpv6() {
        fun may(address: String) = mayReachIpv6(InetAddress.getByName(address))
        assertTrue(may("2001:db8::2"))
        assertTrue(may("fc00:bbbb:bbbb:bb01::1"))
        // All a Tailscale tunnel has, even when its exit node sends IPv6 to the internet.
        assertTrue(may("fd7a:115c:a1e0::1"))
        assertFalse(may("fe80::1"))
        assertFalse(may("192.0.2.1"))
    }
}
