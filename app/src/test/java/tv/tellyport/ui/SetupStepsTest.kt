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
    fun withoutAutoSwitch_setupIsStillComplete_andOmitsDisabledAccessibilityStep() {
        val active = Samples.active()
        val state = active.copy(permissionStatus = active.permissionStatus.copy(isAccessibilityEnabled = false))
        assertTrue(setupProgress(state).isComplete)
        assertFalse(SetupStep.AUTO_SWITCH in setupSteps(state).map { it.step })
    }

    @Test
    fun cloudSyncAvailable_onFreshInstall_asksToSignInBeforeVpnSteps() {
        val freshWithSync = Samples.needsSetup().copy(cloudSyncAvailable = true)
        val steps = setupSteps(freshWithSync).map { it.step }

        assertEquals(SetupStep.CLOUD_SYNC, steps.first())
        assertEquals(SetupStep.CLOUD_SYNC, firstStepToFocus(freshWithSync))
        assertFalse(done(freshWithSync, SetupStep.CLOUD_SYNC))
        assertFalse(SetupStep.ALLOW_VPN in steps)
        assertFalse(SetupStep.VPN in steps)
        assertEquals(4, setupProgress(freshWithSync).total)

        // Skipping sync removes the sync step and reveals Allow VPN + Set up a VPN.
        val skipped = freshWithSync.copy(cloudSyncSetupDismissed = true)
        val skippedSteps = setupSteps(skipped).map { it.step }
        assertFalse(SetupStep.CLOUD_SYNC in skippedSteps)
        assertTrue(SetupStep.ALLOW_VPN in skippedSteps)
        assertTrue(SetupStep.VPN in skippedSteps)
        assertEquals(SetupStep.MOCK_LOCATION, firstStepToFocus(skipped))
    }

    @Test
    fun cloudSync_initialSyncPendingAndFailed_holdBackVpnStepsUntilSettled() {
        val user = tv.tellyport.data.SyncUser("uid-1", "alex@example.com")
        val syncing = Samples.needsSetup().copy(
            cloudSyncAvailable = true,
            cloudSyncUser = user,
            cloudSyncStatus = tv.tellyport.data.SyncStatus.Syncing
        )
        assertTrue(SetupStep.CLOUD_SYNC in setupSteps(syncing).map { it.step })
        assertFalse(done(syncing, SetupStep.CLOUD_SYNC))
        assertFalse(SetupStep.ALLOW_VPN in setupSteps(syncing).map { it.step })
        assertFalse(SetupStep.VPN in setupSteps(syncing).map { it.step })
        // While syncing, CLOUD_SYNC has no action button so focus skips to the next step with one.
        assertEquals(SetupStep.MOCK_LOCATION, firstStepToFocus(syncing))

        val failed = syncing.copy(cloudSyncStatus = tv.tellyport.data.SyncStatus.Failed)
        assertFalse(done(failed, SetupStep.CLOUD_SYNC))
        assertEquals(SetupStep.CLOUD_SYNC, firstStepToFocus(failed))
        assertFalse(SetupStep.VPN in setupSteps(failed).map { it.step })

        // Dismissing after a failed initial sync hides CLOUD_SYNC instead of showing a fake checkmark.
        val skippedAfterFailure = failed.copy(cloudSyncSetupDismissed = true)
        assertFalse(SetupStep.CLOUD_SYNC in setupSteps(skippedAfterFailure).map { it.step })
        assertTrue(SetupStep.VPN in setupSteps(skippedAfterFailure).map { it.step })
    }

    @Test
    fun cloudSync_afterSyncingProfiles_evaluatesVpnStepsAgainstSyncedProfiles() {
        val user = tv.tellyport.data.SyncUser("uid-1", "alex@example.com")
        val london = ProfilePresets.defaultProfiles()[1]

        // Synced Wi-Fi profile: no Allow VPN needed and VPN setup is already done.
        val syncedWifi = Samples.needsSetup().copy(
            cloudSyncAvailable = true,
            cloudSyncUser = user,
            cloudSyncStatus = tv.tellyport.data.SyncStatus.Synced(1_000L),
            profiles = listOf(london.copy(vpnBackend = VpnBackend.WIFI, tunnelName = "TravelUK"))
        )
        assertTrue(done(syncedWifi, SetupStep.CLOUD_SYNC))
        assertFalse(SetupStep.ALLOW_VPN in setupSteps(syncedWifi).map { it.step })
        assertTrue(done(syncedWifi, SetupStep.VPN))
        assertFalse(canOfferVpnSecretsSyncInSetup(syncedWifi))

        // Synced WireGuard profile without local configs offers VPN secrets sync until enabled and populated.
        val syncedWireGuard = syncedWifi.copy(
            profiles = listOf(london.copy(vpnBackend = VpnBackend.WIREGUARD, servers = emptyList()))
        )
        assertTrue(done(syncedWireGuard, SetupStep.CLOUD_SYNC))
        assertTrue(SetupStep.ALLOW_VPN in setupSteps(syncedWireGuard).map { it.step })
        assertFalse(done(syncedWireGuard, SetupStep.VPN))
        assertTrue(canOfferVpnSecretsSyncInSetup(syncedWireGuard))

        val syncedWireGuardWithServers = syncedWireGuard.copy(
            syncVpnSecrets = true,
            profiles = listOf(
                london.copy(vpnBackend = VpnBackend.WIREGUARD, servers = listOf(WireGuardServer("gb-1", "[Interface]")))
            )
        )
        assertTrue(done(syncedWireGuardWithServers, SetupStep.VPN))
        assertFalse(canOfferVpnSecretsSyncInSetup(syncedWireGuardWithServers))

        // Synced Mullvad profile without local device registration also offers VPN secrets sync.
        val syncedMullvad = syncedWifi.copy(
            profiles = listOf(london.copy(vpnBackend = VpnBackend.MULLVAD, mullvadLocation = "gb-lon")),
            mullvad = null
        )
        assertFalse(done(syncedMullvad, SetupStep.VPN))
        assertTrue(canOfferVpnSecretsSyncInSetup(syncedMullvad))
        assertTrue(done(syncedMullvad.copy(syncVpnSecrets = true, mullvad = Samples.sampleMullvad()), SetupStep.VPN))

        // Synced NordVPN profile without local sign-in also offers VPN sign-in sync.
        val syncedNord = syncedWifi.copy(
            profiles = listOf(london.copy(vpnBackend = VpnBackend.NORDVPN, nordVpnLocation = "gb-london")),
            nordVpn = null
        )
        assertFalse(done(syncedNord, SetupStep.VPN))
        assertTrue(canOfferVpnSecretsSyncInSetup(syncedNord))

        // Mixed profiles (usable Wi-Fi or NONE alongside WireGuard/Mullvad/NordVPN missing credentials)
        // still offer VPN sign-in sync so the remaining profiles can be restored.
        val newYork = ProfilePresets.defaultProfiles()[0]
        val mixedProfiles = syncedWifi.copy(
            profiles = listOf(
                newYork.copy(vpnBackend = VpnBackend.NONE),
                london.copy(vpnBackend = VpnBackend.WIREGUARD, servers = emptyList())
            )
        )
        assertTrue(done(mixedProfiles, SetupStep.VPN))
        assertTrue(canOfferVpnSecretsSyncInSetup(mixedProfiles))

        // Signed in to an empty cloud account reveals Allow VPN and Set up a VPN.
        val syncedEmpty = syncedWifi.copy(profiles = ProfilePresets.defaultProfiles())
        assertTrue(done(syncedEmpty, SetupStep.CLOUD_SYNC))
        assertTrue(SetupStep.ALLOW_VPN in setupSteps(syncedEmpty).map { it.step })
        assertFalse(done(syncedEmpty, SetupStep.VPN))
        assertFalse(canOfferVpnSecretsSyncInSetup(syncedEmpty))
    }

    @Test
    fun cloudSync_alreadyConfiguredDevice_staysCompleteEvenIfSignedOutOrSyncFails() {
        val configuredSignedOut = Samples.active().copy(cloudSyncAvailable = true, cloudSyncUser = null)
        assertFalse(SetupStep.CLOUD_SYNC in setupSteps(configuredSignedOut).map { it.step })
        assertTrue(setupProgress(configuredSignedOut).isComplete)

        val configuredSyncFailed = configuredSignedOut.copy(
            cloudSyncUser = tv.tellyport.data.SyncUser("uid-1", "alex@example.com"),
            cloudSyncStatus = tv.tellyport.data.SyncStatus.Failed
        )
        assertTrue(done(configuredSyncFailed, SetupStep.CLOUD_SYNC))
        assertTrue(setupProgress(configuredSyncFailed).isComplete)
    }
}
