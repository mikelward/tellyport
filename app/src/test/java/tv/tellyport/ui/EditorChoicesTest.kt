package tv.tellyport.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.WireGuardServer

class EditorChoicesTest {

    private fun profile(id: String, region: String, backend: VpnBackend = VpnBackend.UNCONFIGURED, tunnel: String? = null) =
        RegionalProfile(id = id, name = id, regionCode = region, latitude = 0.0, longitude = 0.0, vpnBackend = backend, tunnelName = tunnel)

    @Test
    fun vpnChoices_dropNotYetSetAndMissingBuiltIn_andPutSetUpFirst() {
        assertEquals(
            listOf(VpnBackend.WG_TUNNEL, VpnBackend.TAILSCALE, VpnBackend.WIREGUARD, VpnBackend.SOCKS_WRAPPER, VpnBackend.WIFI, VpnBackend.NONE),
            vpnChoices(VpnBackend.UNCONFIGURED, builtInTailscaleAvailable = false, setUp = setOf(VpnBackend.WG_TUNNEL))
        )
        assertTrue(VpnBackend.TAILSCALE_EMBEDDED in vpnChoices(VpnBackend.UNCONFIGURED, true, emptySet()))
        // What a profile uses now always stays offered.
        assertTrue(VpnBackend.TAILSCALE_EMBEDDED in vpnChoices(VpnBackend.TAILSCALE_EMBEDDED, false, emptySet()))
    }

    @Test
    fun knownTunnelNames_comeFromOtherProfiles() {
        val profiles = listOf(
            profile("a", "UK", VpnBackend.WG_TUNNEL, "gb-lon-wg-001"),
            profile("b", "US", VpnBackend.WG_TUNNEL, "us-nyc-wg-301"),
            profile("c", "AU", VpnBackend.TAILSCALE_EMBEDDED, "syd-exit")
        )
        assertEquals(
            listOf("gb-lon-wg-001"),
            knownTunnelNames(profiles, editingProfileId = "b")
        )
    }

    @Test
    fun guessTunnelName_matchesTheCountryInMullvadNames() {
        val names = listOf("au-syd-wg-101", "gb-lon-wg-002", "gb-lon-wg-001", "us-nyc-wg-301")
        assertEquals("gb-lon-wg-001", guessTunnelName("UK", names))
        assertEquals("us-nyc-wg-301", guessTunnelName("us", names))
        assertNull(guessTunnelName("JP", names))
        assertNull(guessTunnelName("UK", listOf("home", "work")))
    }

    @Test
    fun firstVpn_isAskedOnlyWhileNoProfileHasOne_andSetsTunnelsItCanGuess() {
        val fresh = listOf(profile("ny", "US"), profile("ldn", "UK"), profile("syd", "AU"))
        assertTrue(needsFirstVpnChoice(fresh))
        assertFalse(needsFirstVpnChoice(fresh + profile("x", "JP", VpnBackend.NONE)))
        assertFalse(VpnBackend.TAILSCALE in firstVpnChoices(true, emptySet()))
        // One Wi-Fi network is in one country, so it never suits every profile.
        assertFalse(VpnBackend.WIFI in firstVpnChoices(true, emptySet()))

        val wg = withFirstVpn(fresh, VpnBackend.WG_TUNNEL, listOf("gb-lon-wg-001", "us-nyc-wg-301"), emptyMap())
        assertEquals(listOf("us-nyc-wg-301", "gb-lon-wg-001", null), wg.map { it.tunnelName })
        assertTrue(wg.all { it.vpnBackend == VpnBackend.WG_TUNNEL })

        val ts = withFirstVpn(fresh, VpnBackend.TAILSCALE_EMBEDDED, emptyList(), mapOf("AU" to "au-syd-exit"))
        assertEquals(listOf(null, null, "au-syd-exit"), ts.map { it.tunnelName })
    }

    @Test
    fun wgTunnelKey_isAUuid() {
        assertTrue(looksLikeWgTunnelKey("3f2b8c1e-9a4d-4e6f-8b7a-1c2d3e4f5a6b"))
        assertTrue(looksLikeWgTunnelKey(" 3F2B8C1E-9A4D-4E6F-8B7A-1C2D3E4F5A6B\n"))
        assertFalse(looksLikeWgTunnelKey("hello"))
        assertFalse(looksLikeWgTunnelKey("[Interface]\nPrivateKey = abc"))
    }

    @Test
    fun pastedConfig_isNamedByItsHeader_orNumbered() {
        val config = "[Interface]\nPrivateKey = x\n[Peer]\nPublicKey = y"
        assertEquals("server-1", pastedServer(config, emptyList()) { true }?.name)
        assertEquals("Home", pastedServer("# Name = Home\n$config", emptyList()) { true }?.name)
        val existing = listOf(WireGuardServer("server-2", config))
        assertEquals("server-3", pastedServer(config, existing) { true }?.name)
        assertNull(pastedServer("hello", emptyList()) { true })
        assertNull(pastedServer(config, emptyList()) { false })
    }

    @Test
    fun firstVpnChoices_leaveOutWireGuard_whichNeedsConfigsForEachProfile() {
        assertFalse(VpnBackend.WIREGUARD in firstVpnChoices(builtInTailscaleAvailable = true, setUp = emptySet()))
        assertTrue(VpnBackend.WIREGUARD in vpnChoices(VpnBackend.UNCONFIGURED, true, emptySet()))
    }
}
