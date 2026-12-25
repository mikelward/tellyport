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
    fun freshInstall_hasEveryRequiredStepToDo_withAllowVpnBeforeVpn() {
        val state = Samples.needsSetup()
        val steps = setupSteps(state).map { it.step }
        assertTrue(steps.indexOf(SetupStep.ALLOW_VPN) in 0 until steps.indexOf(SetupStep.VPN))

        val progress = setupProgress(state)
        // Auto-switch is optional: apps can be opened from Tellyport instead.
        assertEquals(5, progress.total)
        // Notifications default to granted below Android 13.
        assertEquals(1, progress.done)
        assertFalse(progress.isComplete)
        assertFalse(done(state, SetupStep.ALLOW_VPN))
        assertFalse(done(state, SetupStep.VPN))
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
    fun vpnStep_needsAConfiguredProfile_andAllowVpnTracksPermissionSeparately() {
        val unconfigured = Samples.active().copy(profiles = ProfilePresets.defaultProfiles())
        assertFalse(done(unconfigured, SetupStep.VPN))

        val london = ProfilePresets.defaultProfiles()[1]
        val mullvadSignedOut = Samples.active().copy(
            profiles = listOf(london.copy(vpnBackend = VpnBackend.MULLVAD, mullvadLocation = "gb-lon")),
            mullvad = null
        )
        assertFalse(done(mullvadSignedOut, SetupStep.VPN))
        assertTrue(done(mullvadSignedOut.copy(mullvad = Samples.sampleMullvad()), SetupStep.VPN))
        // Without Android's VPN permission, Allow VPN is unfinished while VPN setup stays checked.
        val mullvadWithoutPermission = mullvadSignedOut.copy(mullvad = Samples.sampleMullvad(), builtInVpnAllowed = false)
        assertTrue(done(mullvadWithoutPermission, SetupStep.VPN))
        assertFalse(done(mullvadWithoutPermission, SetupStep.ALLOW_VPN))
        assertFalse(setupProgress(mullvadWithoutPermission).isComplete)

        val wireGuard = Samples.active().copy(profiles = listOf(london.copy(vpnBackend = VpnBackend.WIREGUARD)))
        assertFalse(done(wireGuard, SetupStep.VPN))
        val withServer = wireGuard.copy(
            profiles = listOf(london.copy(vpnBackend = VpnBackend.WIREGUARD, servers = listOf(WireGuardServer("a", "[Interface]"))))
        )
        assertTrue(done(withServer, SetupStep.VPN))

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
                vpnPermissionGranted = true,
                authState = EmbeddedTailscaleAuthState.LoggedIn(nodeName = "tv", tailnetName = "example")
            )
        )
        assertTrue(done(signedIn, SetupStep.VPN))
        assertTrue(done(signedIn, SetupStep.ALLOW_VPN))
        assertFalse(setupProgress(signedIn.copy(builtInVpnAllowed = false)).isComplete)
        val revokedInTailscale = signedIn.copy(
            embeddedTailscaleStatus = signedIn.embeddedTailscaleStatus.copy(vpnPermissionGranted = false)
        )
        assertFalse(done(revokedInTailscale, SetupStep.ALLOW_VPN))
        assertFalse(setupProgress(revokedInTailscale).isComplete)
        val noExitNode = signedIn.copy(profiles = signedIn.profiles.map { it.copy(tunnelName = null) })
        assertFalse(done(noExitNode, SetupStep.VPN))
    }

    @Test
    fun externalOrNonVpnProfilesOnly_doNotRequireAllowVpn() {
        val london = ProfilePresets.defaultProfiles()[1]
        val wifiOnly = Samples.active().copy(
            profiles = listOf(london.copy(vpnBackend = VpnBackend.WIFI, tunnelName = "TravelUK")),
            builtInVpnAllowed = false
        )
        assertFalse(SetupStep.ALLOW_VPN in setupSteps(wifiOnly).map { it.step })
        assertTrue(setupProgress(wifiOnly).isComplete)

        val externalTailscaleOnly = Samples.active().copy(
            profiles = listOf(london.copy(vpnBackend = VpnBackend.TAILSCALE)),
            builtInVpnAllowed = false
        )
        assertFalse(SetupStep.ALLOW_VPN in setupSteps(externalTailscaleOnly).map { it.step })
        assertTrue(setupProgress(externalTailscaleOnly).isComplete)
    }

    @Test
    fun firstStepToFocus_isTheFirstUnfinishedStepWithAButton() {
        assertEquals(SetupStep.MOCK_LOCATION, firstStepToFocus(Samples.needsSetup()))

        val mockDone = Samples.needsSetup().let {
            it.copy(permissionStatus = it.permissionStatus.copy(isMockLocationAppSelected = true))
        }
        assertEquals(SetupStep.LOCATION, firstStepToFocus(mockDone))

        val permissionsDone = mockDone.let {
            it.copy(permissionStatus = it.permissionStatus.copy(hasFineLocationPermission = true))
        }
        assertEquals(SetupStep.ALLOW_VPN, firstStepToFocus(permissionsDone))

        val allowVpnDone = permissionsDone.copy(builtInVpnAllowed = true)
        assertEquals(SetupStep.VPN, firstStepToFocus(allowVpnDone))

        // Only the VPN provider setup is left.
        val onlyVpnLeft = Samples.active().copy(mullvad = null)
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
