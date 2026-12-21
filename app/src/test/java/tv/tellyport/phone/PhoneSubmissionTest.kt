package tv.tellyport.phone

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class PhoneSubmissionTest {

    @Test
    fun fileNames_keepOnlyTheSafeBaseName() {
        assertEquals("passwd.conf", PhoneSubmission.safeFileName("../../etc/passwd", 0))
        assertEquals("us-nyc-wg-301.conf", PhoneSubmission.safeFileName("us-nyc-wg-301.conf", 0))
        assertEquals("my_tunnel.conf", PhoneSubmission.safeFileName("my tunnel.conf", 0))
        assertEquals("tunnel-3.conf", PhoneSubmission.safeFileName("", 2))
        assertEquals("tunnel-1.conf", PhoneSubmission.safeFileName("...", 0))
    }

    @Test
    fun parse_needsSomethingToSend() {
        assertThrows(PhoneSubmissionException::class.java) {
            PhoneSubmission.parse("""{"wgKey":"","backup":" ","configs":[]}""")
        }
    }

    @Test
    fun parse_capsTheNumberAndSizeOfConfigs() {
        val many = (1..21).joinToString(",") { """{"name":"t$it.conf","text":"x"}""" }
        assertThrows(PhoneSubmissionException::class.java) {
            PhoneSubmission.parse("""{"configs":[$many]}""")
        }
        val big = "x".repeat(PhoneSubmission.MAX_CONFIG_CHARS + 1)
        assertThrows(PhoneSubmissionException::class.java) {
            PhoneSubmission.parse("""{"configs":[{"name":"big.conf","text":"$big"}]}""")
        }
    }

    @Test
    fun lanAddress_isAPrivateIpv4OnWifiOrEthernet_neverTheVpn() {
        val vpn = LanCandidate(isHomeNetwork = false, isVpn = true, addresses = listOf(ip("100.64.0.5")))
        val wifi = LanCandidate(
            isHomeNetwork = true,
            isVpn = false,
            addresses = listOf(ip("fe80::1"), ip("8.8.8.8"), ip("192.168.1.20"))
        )
        assertEquals(ip("192.168.1.20"), pickLanAddress(listOf(vpn, wifi)))
        assertNull(pickLanAddress(listOf(vpn)))
        assertNull(
            pickLanAddress(listOf(LanCandidate(isHomeNetwork = true, isVpn = true, addresses = listOf(ip("10.0.0.2")))))
        )
    }

    private fun ip(literal: String): InetAddress = InetAddress.getByName(literal)
}
