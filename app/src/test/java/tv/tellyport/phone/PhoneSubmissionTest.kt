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
    fun wifiName_dropsAndroidsQuotes_andHidesWhatAPersonWouldNotRecognize() {
        assertEquals("Sample Home Wi-Fi", wifiDisplayName("\"Sample Home Wi-Fi\""))
        assertNull(wifiDisplayName("<unknown ssid>"))
        assertNull(wifiDisplayName(null))
        assertNull(wifiDisplayName("\"\""))
        assertNull(wifiDisplayName("c3e9"))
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

    @Test
    fun parse_extractsConfFilesFromZipArchive() {
        val baos = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("mullvad/gb-lon-wg-001.conf"))
            zos.write("[Interface]\nPrivateKey = abc\n".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(java.util.zip.ZipEntry("__MACOSX/._gb-lon-wg-001.conf"))
            zos.write("ignored".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(java.util.zip.ZipEntry("README.txt"))
            zos.write("ignored".toByteArray())
            zos.closeEntry()
        }
        val b64 = java.util.Base64.getEncoder().encodeToString(baos.toByteArray())

        val submission = PhoneSubmission.parse("""{"configs":[{"name":"mullvad.zip","zipBase64":"$b64"}]}""")

        assertEquals(1, submission.wireGuardConfigs.size)
        assertEquals("gb-lon-wg-001.conf", submission.wireGuardConfigs[0].fileName)
        assertEquals("gb-lon-wg-001", submission.wireGuardConfigs[0].tunnelName)
        assertEquals(
            "# Name = gb-lon-wg-001\n[Interface]\nPrivateKey = abc\n",
            submission.wireGuardConfigs[0].clipboardText()
        )
    }

    @Test
    fun parse_rejectsZipWithNoConfFilesOrBinaryConf() {
        val baos = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("README.txt"))
            zos.write("no configs here".toByteArray())
            zos.closeEntry()
        }
        val b64 = java.util.Base64.getEncoder().encodeToString(baos.toByteArray())

        assertThrows(PhoneSubmissionException::class.java) {
            PhoneSubmission.parse("""{"configs":[{"name":"empty.zip","zipBase64":"$b64"}]}""")
        }
        assertThrows(PhoneSubmissionException::class.java) {
            PhoneSubmission.parse("""{"configs":[{"name":"bad.conf","text":"PK\u0000binary"}]}""")
        }
    }

    private fun ip(literal: String): InetAddress = InetAddress.getByName(literal)
}
