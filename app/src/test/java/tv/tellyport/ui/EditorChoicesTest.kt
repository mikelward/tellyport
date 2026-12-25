package tv.tellyport.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.WireGuardServer
import tv.tellyport.vpn.MullvadCity
import tv.tellyport.vpn.MullvadRelay
import tv.tellyport.vpn.MullvadRelayList

class EditorChoicesTest {

    private fun profile(id: String, region: String, backend: VpnBackend = VpnBackend.UNCONFIGURED, lat: Double = 0.0, lon: Double = 0.0) =
        RegionalProfile(id = id, name = id, regionCode = region, latitude = lat, longitude = lon, vpnBackend = backend)

    @Test
    fun vpnChoices_putMullvadAndTailscaleBeforeWireGuard_andSetUpOnesFirst() {
        assertEquals(
            listOf(
                VpnBackend.MULLVAD, VpnBackend.WINDSCRIBE, VpnBackend.TAILSCALE, VpnBackend.WIREGUARD,
                VpnBackend.SOCKS_WRAPPER, VpnBackend.WIFI, VpnBackend.NONE
            ),
            vpnChoices(VpnBackend.UNCONFIGURED, builtInTailscaleAvailable = false, setUp = emptySet())
        )
        assertEquals(
            VpnBackend.TAILSCALE_EMBEDDED,
            vpnChoices(VpnBackend.UNCONFIGURED, true, setOf(VpnBackend.TAILSCALE_EMBEDDED)).first()
        )
        // What a profile uses now always stays offered.
        assertTrue(VpnBackend.TAILSCALE_EMBEDDED in vpnChoices(VpnBackend.TAILSCALE_EMBEDDED, false, emptySet()))
    }

    @Test
    fun wgTunnel_isNeverOffered() {
        assertFalse(VpnBackend.WG_TUNNEL in vpnChoices(VpnBackend.UNCONFIGURED, true, emptySet()))
        assertFalse(VpnBackend.WG_TUNNEL in vpnChoices(VpnBackend.WG_TUNNEL, true, emptySet()))
    }

    @Test
    fun firstVpn_isAskedOnlyWhileNoProfileHasOne() {
        val fresh = listOf(profile("ny", "US"), profile("ldn", "UK"), profile("syd", "AU"))
        assertTrue(needsFirstVpnChoice(fresh))
        assertFalse(needsFirstVpnChoice(fresh + profile("x", "JP", VpnBackend.NONE)))
        val choices = firstVpnChoices(true, emptySet())
        assertEquals(VpnBackend.MULLVAD, choices.first())
        assertFalse(VpnBackend.TAILSCALE in choices)
        // One Wi-Fi network is in one country, so it never suits every profile.
        assertFalse(VpnBackend.WIFI in choices)
        // Each profile needs its own configs.
        assertFalse(VpnBackend.WIREGUARD in choices)
    }

    @Test
    fun firstVpn_mullvad_takesTheCityNearestEachProfile() {
        val relays = MullvadRelayList(
            relays = listOf(
                MullvadRelay("us-nyc-wg-001", "us-nyc", "Example Hosting", "key", "198.51.100.1"),
                MullvadRelay("us-lax-wg-001", "us-lax", "Example Hosting", "key", "198.51.100.2"),
                MullvadRelay("gb-lon-wg-001", "gb-lon", "Example Hosting", "key", "198.51.100.3")
            ),
            cities = listOf(
                MullvadCity("us-nyc", "New York, NY", "USA", 40.73, -73.99),
                MullvadCity("us-lax", "Los Angeles, CA", "USA", 34.05, -118.24),
                MullvadCity("gb-lon", "London", "UK", 51.51, -0.12)
            )
        )
        val profiles = listOf(
            profile("boston", "US", lat = 42.36, lon = -71.06),
            profile("ldn", "UK", lat = 51.5, lon = -0.1),
            profile("syd", "AU", lat = -33.87, lon = 151.21)
        )
        val updated = withFirstVpn(profiles, VpnBackend.MULLVAD, emptyMap(), relays)
        assertEquals(listOf("us-nyc", "gb-lon", null), updated.map { it.mullvadLocation })
        assertTrue(updated.all { it.vpnBackend == VpnBackend.MULLVAD })
    }

    @Test
    fun firstVpn_builtInTailscale_takesAnExitNodeInEachCountry() {
        val fresh = listOf(profile("ny", "US"), profile("ldn", "UK"), profile("syd", "AU"))
        val ts = withFirstVpn(fresh, VpnBackend.TAILSCALE_EMBEDDED, mapOf("AU" to "au-syd-exit"))
        assertEquals(listOf(null, null, "au-syd-exit"), ts.map { it.tunnelName })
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
}
