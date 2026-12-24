package tv.tellyport.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.tellyport.data.ProfilePresets
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.WireGuardServer
import tv.tellyport.shizuku.ShizukuStatus
import tv.tellyport.vpn.EmbeddedTailscaleAuthState
import tv.tellyport.vpn.EmbeddedTailscaleStatus

class SetupStepsTest {

    private fun done(state: TellyportUiState, step: SetupStep) =
        setupSteps(state).single { it.step == step }.done

    @Test
    fun freshInstall_hasEveryRequiredStepToDo() {
        val state = Samples.needsSetup()
        val progress = setupProgress(state)
        // Auto-switch is optional: apps can be opened from Tellyport instead.
        assertEquals(4, progress.total)
        // Notifications default to granted below Android 13.
        assertEquals(1, progress.done)
        assertFalse(progress.isComplete)
    }

    @Test
    fun readyTv_isComplete_withoutShizuku() {
        val state = Samples.active()
        assertFalse(state.shizukuStatus.isReady)
        assertTrue(setupProgress(state).isComplete)
    }

    @Test
    fun shizukuSteps_areOptional_andRebootStepNeedsShizukuInstalled() {
        val withoutShizuku = setupSteps(Samples.active()).map { it.step }
        assertTrue(SetupStep.SHIZUKU in withoutShizuku)
        assertFalse(SetupStep.SHIZUKU_AFTER_REBOOT in withoutShizuku)

        val installed = Samples.active().copy(
            shizukuStatus = ShizukuStatus(isInstalled = true, isBinderAlive = false, isPermissionGranted = false)
        )
        assertTrue(SetupStep.SHIZUKU_AFTER_REBOOT in setupSteps(installed).map { it.step })
        assertTrue(setupProgress(installed).isComplete)
    }

    @Test
    fun vpnStep_needsAProfileWhoseVpnCanConnect() {
        val unconfigured = Samples.active().copy(profiles = ProfilePresets.defaultProfiles())
        assertFalse(done(unconfigured, SetupStep.VPN))

        val wgWithoutKey = Samples.active().copy(
            profiles = listOf(ProfilePresets.defaultProfiles()[1].copy(vpnBackend = VpnBackend.WG_TUNNEL)),
            wgRemoteControlKey = ""
        )
        assertFalse(done(wgWithoutKey, SetupStep.VPN))
        assertTrue(done(wgWithoutKey.copy(wgRemoteControlKey = "key"), SetupStep.VPN))

        val london = ProfilePresets.defaultProfiles()[1]
        val wireGuard = Samples.active().copy(
            profiles = listOf(london.copy(vpnBackend = VpnBackend.WIREGUARD)),
            builtInVpnAllowed = true
        )
        assertFalse(done(wireGuard, SetupStep.VPN))
        val withServer = wireGuard.copy(
            profiles = listOf(london.copy(vpnBackend = VpnBackend.WIREGUARD, servers = listOf(WireGuardServer("a", "[Interface]"))))
        )
        assertTrue(done(withServer, SetupStep.VPN))
        // Tellyport's own VPN needs Android's permission.
        assertFalse(done(withServer.copy(builtInVpnAllowed = false), SetupStep.VPN))

        val mullvadSignedOut = Samples.active().copy(
            profiles = listOf(london.copy(vpnBackend = VpnBackend.MULLVAD, tunnelName = null, mullvadLocation = "gb-lon")),
            wgRemoteControlKey = "",
            builtInVpnAllowed = true
        )
        assertFalse(done(mullvadSignedOut, SetupStep.VPN))
        val mullvadSignedIn = mullvadSignedOut.copy(mullvad = Samples.sampleMullvad())
        assertTrue(done(mullvadSignedIn, SetupStep.VPN))
        assertFalse(done(mullvadSignedIn.copy(builtInVpnAllowed = false), SetupStep.VPN))
        assertFalse(
            done(mullvadSignedIn.copy(profiles = mullvadSignedIn.profiles.map { it.copy(mullvadLocation = null) }), SetupStep.VPN)
        )

        val tailscaleSignedOut = Samples.active().copy(
            profiles = listOf(ProfilePresets.defaultProfiles()[0].copy(
                    vpnBackend = VpnBackend.TAILSCALE_EMBEDDED,
                    tunnelName = "nyc-exit"
                )
            ),
            embeddedTailscaleStatus = EmbeddedTailscaleStatus(authState = EmbeddedTailscaleAuthState.LoggedOut)
        )
        assertFalse(done(tailscaleSignedOut, SetupStep.VPN))
        val signedIn = tailscaleSignedOut.copy(
            embeddedTailscaleStatus = EmbeddedTailscaleStatus(
                engineAvailable = true,
                authState = EmbeddedTailscaleAuthState.LoggedIn(nodeName = "tv", tailnetName = "example")
            )
        )
        assertTrue(done(signedIn, SetupStep.VPN))
        val noExitNode = signedIn.copy(profiles = signedIn.profiles.map { it.copy(tunnelName = null) })
        assertFalse(done(noExitNode, SetupStep.VPN))
    }

    @Test
    fun wgTunnelCard_offersInstall_onlyWhenMissingAndUnused() {
        val fresh = Samples.needsSetup()
        assertEquals(WgTunnelCard.INSTALL, wgTunnelCard(fresh.copy(wgTunnelInstalled = false)))
        assertEquals(WgTunnelCard.KEY, wgTunnelCard(fresh.copy(wgTunnelInstalled = true)))
        // Not checked yet: keep the key field rather than flip once the check finishes.
        assertEquals(WgTunnelCard.KEY, wgTunnelCard(fresh.copy(wgTunnelInstalled = null)))
        // A saved key or a WG Tunnel profile keeps the key field even if the app is gone.
        assertEquals(WgTunnelCard.KEY, wgTunnelCard(fresh.copy(wgTunnelInstalled = false, wgRemoteControlKey = "k")))
        val wgProfile = fresh.copy(
            wgTunnelInstalled = false,
            profiles = listOf(ProfilePresets.defaultProfiles()[1].copy(vpnBackend = VpnBackend.WG_TUNNEL))
        )
        assertEquals(WgTunnelCard.KEY, wgTunnelCard(wgProfile))
    }

    @Test
    fun firstStepToFocus_isTheFirstUnfinishedStepWithAButton() {
        assertEquals(SetupStep.MOCK_LOCATION, firstStepToFocus(Samples.needsSetup()))

        val mockDone = Samples.needsSetup().let {
            it.copy(permissionStatus = it.permissionStatus.copy(isMockLocationAppSelected = true))
        }
        assertEquals(SetupStep.LOCATION, firstStepToFocus(mockDone))

        // Only the VPN is left.
        val onlyVpnLeft = Samples.active().copy(wgRemoteControlKey = "")
        assertEquals(SetupStep.VPN, firstStepToFocus(onlyVpnLeft))

        val shizukuInstalled = Samples.active().copy(
            shizukuStatus = ShizukuStatus(isInstalled = true, isBinderAlive = false, isPermissionGranted = false)
        )
        assertEquals(SetupStep.SHIZUKU, firstStepToFocus(shizukuInstalled))
    }

    @Test
    fun withoutAutoSwitch_setupIsStillComplete() {
        val active = Samples.active()
        val state = active.copy(permissionStatus = active.permissionStatus.copy(isAccessibilityEnabled = false))
        assertTrue(setupProgress(state).isComplete)
        assertFalse(done(state, SetupStep.AUTO_SWITCH))
    }
}
