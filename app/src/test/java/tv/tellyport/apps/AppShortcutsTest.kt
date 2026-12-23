package tv.tellyport.apps

import org.junit.Assert.assertEquals
import org.junit.Test
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend

class AppShortcutsTest {
    private fun profile(id: String, backend: VpnBackend, vararg apps: String) = RegionalProfile(
        id = id, name = id, regionCode = "US", latitude = 40.7, longitude = -74.0,
        vpnBackend = backend, mappedPackages = apps.toList()
    )

    @Test
    fun oneShortcutPerApp_inProfileOrder_skippingProfilesWithoutAVpn() {
        val targets = shortcutTargets(
            listOf(
                profile("ny", VpnBackend.TAILSCALE, "com.cbs.ott", "com.hulu.plus"),
                profile("syd", VpnBackend.UNCONFIGURED, "au.com.stan.and"),
                profile("ldn", VpnBackend.WG_TUNNEL, "bbc.iplayer.android")
            ),
            max = 10
        )
        assertEquals(
            listOf("ny" to "com.cbs.ott", "ny" to "com.hulu.plus", "ldn" to "bbc.iplayer.android"),
            targets.map { it.profileId to it.packageName }
        )
        assertEquals("open:ny:com.cbs.ott", targets.first().id)
    }

    @Test
    fun keepsToTheLaunchersLimit() {
        val targets = shortcutTargets(listOf(profile("ny", VpnBackend.TAILSCALE, "a", "b", "c")), max = 2)
        assertEquals(listOf("a", "b"), targets.map { it.packageName })
    }

    @Test
    fun appsThatArentInstalled_dontUseUpTheLimit() {
        val targets = shortcutTargets(
            listOf(profile("ny", VpnBackend.TAILSCALE, "gone1", "gone2", "here")),
            max = 1
        ) { it == "here" }
        assertEquals(listOf("here"), targets.map { it.packageName })
    }
}
