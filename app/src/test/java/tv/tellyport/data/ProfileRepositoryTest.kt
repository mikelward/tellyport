package tv.tellyport.data

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class ProfileRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createRepository(fileName: String, scope: CoroutineScope): ProfileRepository {
        val file = tempFolder.root.resolve(fileName)
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = scope,
            produceFile = { file }
        )
        return ProfileRepository(dataStore)
    }

    @Test
    fun freshRepository_preSeedsAgnosticNewYorkLondonAndSydneyProfiles() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("seeded_profiles.json", scope)
            repo.ensureSeeded()

            val profiles = repo.profiles.first()
            assertEquals(3, profiles.size)
            assertEquals(listOf("New York", "London", "Sydney"), profiles.map { it.name })
            assertEquals(listOf("US", "UK", "AU"), profiles.map { it.regionCode })
            assertTrue(profiles.all { it.vpnBackend == VpnBackend.UNCONFIGURED })

            val ny = profiles.first { it.name == "New York" }
            assertEquals(40.7128, ny.latitude, 0.001)
            assertEquals(-74.0060, ny.longitude, 0.001)
            assertEquals(listOf("com.cbs.ott", "com.cbs.app", "com.google.android.apps.youtube.unplugged", "com.google.android.youtube.tvunplugged", "com.tubitv", "com.peacocktv.peacockandroid"), ny.mappedPackages)

            val london = profiles.first { it.name == "London" }
            assertEquals(51.5074, london.latitude, 0.001)
            assertEquals(-0.1278, london.longitude, 0.001)
            assertEquals(listOf("com.amazon.avod.thirdpartyclient", "com.amazon.amazonvideo.livingroom", "bbc.iplayer.android"), london.mappedPackages)

            val sydney = profiles.first { it.name == "Sydney" }
            assertEquals(-33.8688, sydney.latitude, 0.001)
            assertEquals(151.2093, sydney.longitude, 0.001)
            assertEquals(listOf("au.com.stan.and", "au.com.mi9.jumpin.app", "au.com.ninenow.ctv", "com.swm.live", "au.net.abc.iview"), sydney.mappedPackages)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun singleTailscaleConstraint_allowsOneProfileAndRejectsSecondProfile() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("single_tailscale.json", scope)
            repo.ensureSeeded()

            val ny = repo.profiles.first().first { it.name == "New York" }
            val london = repo.profiles.first().first { it.name == "London" }

            // Assigning TAILSCALE to New York succeeds.
            repo.upsertProfile(ny.copy(vpnBackend = VpnBackend.TAILSCALE))
            assertEquals(VpnBackend.TAILSCALE, repo.profiles.first().first { it.id == ny.id }.vpnBackend)

            // Re-saving New York with TAILSCALE still succeeds.
            repo.upsertProfile(ny.copy(vpnBackend = VpnBackend.TAILSCALE, tunnelName = "us-nyc-exit"))

            // Assigning TAILSCALE to London while New York already uses it must fail.
            var caught: SingleTailscaleConstraintException? = null
            try {
                repo.upsertProfile(london.copy(vpnBackend = VpnBackend.TAILSCALE))
            } catch (ex: SingleTailscaleConstraintException) {
                caught = ex
            }
            assertNotNull("Expected SingleTailscaleConstraintException", caught)
            assertEquals(ny.id, caught!!.existingProfileId)
            assertEquals("New York", caught.existingProfileName)
            assertEquals(VpnBackend.UNCONFIGURED, repo.profiles.first().first { it.id == london.id }.vpnBackend)

            // Reassigning New York to WireGuard frees TAILSCALE for London.
            repo.upsertProfile(ny.copy(vpnBackend = VpnBackend.WIREGUARD, tunnelName = null))
            repo.upsertProfile(london.copy(vpnBackend = VpnBackend.TAILSCALE))
            assertEquals(VpnBackend.TAILSCALE, repo.profiles.first().first { it.id == london.id }.vpnBackend)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun findProfileForPackage_mapsStreamingPackagesAccurately() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("package_lookup.json", scope)
            repo.ensureSeeded()

            assertEquals("New York", repo.findProfileForPackage("com.cbs.ott")?.name)
            assertEquals("London", repo.findProfileForPackage("bbc.iplayer.android")?.name)
            assertEquals("London", repo.findProfileForPackage("com.amazon.avod.thirdpartyclient")?.name)
            assertEquals("Sydney", repo.findProfileForPackage("au.com.stan.and")?.name)
            assertEquals("Sydney", repo.findProfileForPackage("au.com.mi9.jumpin.app")?.name)
            assertEquals("Sydney", repo.findProfileForPackage("com.swm.live")?.name)
            assertNull(repo.findProfileForPackage("com.unknown.app"))
            assertNull(repo.findProfileForPackage("   "))
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun assignPackageToProfile_enforcesSingleProfileOwnershipMovesAndUnmapsCleanly() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("assign_package.json", scope)
            repo.ensureSeeded()

            // Assign a new app to New York.
            assertTrue(repo.assignPackageToProfile("com.netflix.ninja", "preset-ny"))
            assertEquals("preset-ny", repo.findProfileForPackage("com.netflix.ninja")?.id)

            // Reassign the same app to London -> atomically removed from New York.
            assertTrue(repo.assignPackageToProfile("com.netflix.ninja", "preset-london"))
            val profilesAfterMove = repo.profiles.first()
            assertFalse(profilesAfterMove.first { it.id == "preset-ny" }.mappedPackages.contains("com.netflix.ninja"))
            assertTrue(profilesAfterMove.first { it.id == "preset-london" }.mappedPackages.contains("com.netflix.ninja"))

            // Invalid profile ID returns false without removing existing assignment.
            assertFalse(repo.assignPackageToProfile("com.netflix.ninja", "does-not-exist"))
            assertEquals("preset-london", repo.findProfileForPackage("com.netflix.ninja")?.id)

            // Unassign (null) removes it from all profiles (Direct / No VPN).
            assertTrue(repo.assignPackageToProfile("com.netflix.ninja", null))
            assertNull(repo.findProfileForPackage("com.netflix.ninja"))

            // A service's phone and TV apps move together.
            val both = ProfilePresets.streamingAppPresets.first { it.otherPackages.isNotEmpty() }.packageNames
            assertTrue(repo.assignPackageToProfile(both.last(), "preset-sydney"))
            assertEquals(setOf("preset-sydney"), both.map { repo.findProfileForPackage(it)?.id }.toSet())
            assertTrue(repo.assignPackageToProfile(both.first(), null))
            assertEquals(setOf(null), both.map { repo.findProfileForPackage(it)?.id }.toSet())

            // Blank package name is rejected cleanly.
            assertFalse(repo.assignPackageToProfile("   ", "preset-ny"))

            // Text that isn't a package name is never saved; one pasted with extra text is repaired.
            assertFalse(repo.assignPackageToProfile("Version 10.50.3", "preset-ny"))
            assertTrue(repo.profiles.first().flatMap { it.mappedPackages }.none { it.startsWith("Version") })
            assertTrue(repo.assignPackageToProfile("Version 10.50.3\ncom.example.tv", "preset-ny"))
            assertEquals("preset-ny", repo.findProfileForPackage("com.example.tv")?.id)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun upsertProfile_allowsSamePackageInMultipleProfiles() = runTest {
        val fileName = "multi_region.json"
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository(fileName, scope)
            val initial = repo.profiles.first()
            val ny = initial.first { it.id == "preset-ny" }
            val london = initial.first { it.id == "preset-london" }

            repo.upsertProfile(ny.copy(mappedPackages = (ny.mappedPackages + "com.netflix.ninja").distinct()))
            repo.upsertProfile(london.copy(mappedPackages = (london.mappedPackages + "com.netflix.ninja").distinct()))

            val updated = repo.profiles.first()
            val owners = ProfileRepository.findProfilesForPackage(updated, "com.netflix.ninja")
            assertEquals(listOf("preset-ny", "preset-london"), owners.map { it.id })

            // Toggling London off removes only London, keeping New York.
            assertEquals(false, repo.togglePackageInProfile("com.netflix.ninja", "preset-london"))
            assertEquals(listOf("preset-ny"), ProfileRepository.findProfilesForPackage(repo.profiles.first(), "com.netflix.ninja").map { it.id })

            // Toggling London back on restores both.
            assertEquals(true, repo.togglePackageInProfile("com.netflix.ninja", "preset-london"))
            assertEquals(listOf("preset-ny", "preset-london"), ProfileRepository.findProfilesForPackage(repo.profiles.first(), "com.netflix.ninja").map { it.id })

            // If only a phone/TV twin is mapped, toggling the unmapped twin adds it instead of removing the twin.
            val pair = ProfilePresets.twinsOf("com.cbs.ott").first()
            val nyOnlyTwin = repo.profiles.first().first { it.id == "preset-ny" }
            repo.upsertProfile(nyOnlyTwin.copy(mappedPackages = listOf(pair)))
            assertEquals(true, repo.togglePackageInProfile("com.cbs.ott", "preset-ny"))
            assertTrue("com.cbs.ott" in repo.profiles.first().first { it.id == "preset-ny" }.mappedPackages)
            assertTrue(pair in repo.profiles.first().first { it.id == "preset-ny" }.mappedPackages)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun activeSessionAutoDisconnectBootDiagnosticsAndProfiles_persistAcrossRestarts() = runTest {
        val fileName = "full_roundtrip.json"

        val job1 = SupervisorJob()
        val scope1 = CoroutineScope(job1 + Dispatchers.IO)
        try {
            val repo1 = createRepository(fileName, scope1)
            repo1.ensureSeeded()

            repo1.setMullvad(MullvadDevice("1234123412341234", "dev-1", "Sample Otter", "example-private-key", "10.64.0.2/32"))
            repo1.setAutoDisconnectSettings(enabled = true, gracePeriodSeconds = 90)
            repo1.setActiveSession(
                ActiveVpnSession(
                    profileId = "preset-sydney",
                    vpnBackend = VpnBackend.MULLVAD,
                    tunnelName = "au-syd-wg-001",
                    activatedAtEpochMs = 1_730_000_000_000L
                )
            )
            repo1.recordBootRecoveryDiagnostics(
                BootRecoveryDiagnostics(
                    timestampEpochMs = 1_730_000_005_000L,
                    networkConnected = true,
                    networkType = "Ethernet",
                    writeSecureSettingsGranted = true,
                    adbWifiEnabled = true,
                    shizukuRunning = true,
                    shizukuStartAttempted = false,
                    message = "Network ready (Ethernet). Wireless Debugging enabled. Shizuku binder online."
                )
            )

            val customTokyo = RegionalProfile(
                id = "custom-jp",
                name = "Tokyo",
                regionCode = "JP",
                latitude = 35.6762,
                longitude = 139.6503,
                altitude = 40.0,
                accuracyMeters = 3.5f,
                vpnBackend = VpnBackend.SOCKS_WRAPPER,
                tunnelName = "jp-socks",
                mappedPackages = listOf("jp.nhk.plus"),
                autoLaunchApp = false
            )
            repo1.upsertProfile(customTokyo)
        } finally {
            job1.cancelAndJoin()
        }

        val job2 = SupervisorJob()
        val scope2 = CoroutineScope(job2 + Dispatchers.IO)
        try {
            val repo2 = createRepository(fileName, scope2)
            assertEquals("dev-1", repo2.mullvad.first()?.deviceId)
            assertEquals(AutoDisconnectSettings(enabled = true, gracePeriodSeconds = 90), repo2.autoDisconnectSettings.first())
            val session = repo2.activeSession.first()
            assertNotNull(session)
            assertEquals("preset-sydney", session!!.profileId)
            assertEquals(VpnBackend.MULLVAD, session.vpnBackend)
            assertEquals("au-syd-wg-001", session.tunnelName)

            val boot = repo2.bootRecoveryDiagnostics.first()
            assertNotNull(boot)
            assertTrue(boot!!.adbWifiEnabled)
            assertEquals("Ethernet", boot.networkType)

            val tokyo = repo2.profiles.first().first { it.id == "custom-jp" }
            assertEquals(VpnBackend.SOCKS_WRAPPER, tokyo.vpnBackend)
            assertEquals(listOf("jp.nhk.plus"), tokyo.mappedPackages)
            assertFalse(tokyo.autoLaunchApp)
        } finally {
            job2.cancelAndJoin()
        }
    }

    @Test
    fun deletingAllProfiles_staysEmptyInsteadOfReSeeding() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("delete_all.json", scope)
            repo.ensureSeeded()
            repo.profiles.first().forEach { repo.deleteProfile(it.id) }

            assertTrue(repo.profiles.first().isEmpty())

            repo.resetDefaults()
            assertEquals(3, repo.profiles.first().size)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun upgrading_givesEachProfileItsServicesPhoneAndTvApps_once() = runTest {
        fun store(version: Int) = """{"schemaVersion":$version,"initialized":true,"profiles":[
            {"id":"ny","name":"New York","regionCode":"US","latitude":40.7,"longitude":-74.0,
             "mappedPackages":["com.cbs.ott","com.hulu.plus"]},
            {"id":"la","name":"Los Angeles","regionCode":"US","latitude":34.0,"longitude":-118.2,
             "mappedPackages":["com.hulu.livingroomplus"]}]}"""
        suspend fun read(json: String) = ProfileStoreSerializer.readFrom(ByteArrayInputStream(json.toByteArray()))

        val upgraded = read(store(2))
        assertEquals(ProfileStore.CURRENT_SCHEMA_VERSION, upgraded.schemaVersion)
        // Paramount+'s phone app joins its TV app; Hulu's TV app stays with the profile that has it.
        assertEquals(listOf("com.cbs.ott", "com.hulu.plus", "com.cbs.app"), upgraded.profiles.first { it.id == "ny" }.mappedPackages)
        assertEquals(listOf("com.hulu.livingroomplus"), upgraded.profiles.first { it.id == "la" }.mappedPackages)

        // From v1, each profile's one app keeps its owner: neither takes the other's.
        val v1 = read("""{"initialized":true,"profiles":[
            {"id":"ny","name":"New York","regionCode":"US","latitude":40.7,"longitude":-74.0,"targetAppPackage":"com.cbs.ott"},
            {"id":"la","name":"Los Angeles","regionCode":"US","latitude":34.0,"longitude":-118.2,"targetAppPackage":"com.cbs.app"}]}""")
        assertEquals(listOf("com.cbs.ott"), v1.profiles.first { it.id == "ny" }.mappedPackages)
        assertEquals(listOf("com.cbs.app"), v1.profiles.first { it.id == "la" }.mappedPackages)

        // Once upgraded, an app the user removed stays removed.
        assertEquals(listOf("com.cbs.ott", "com.hulu.plus"), read(store(3)).profiles.first { it.id == "ny" }.mappedPackages)
    }

    @Test
    fun profileStoreSerializer_roundTripsAndRejectsCorruptJson() = runTest {
        val original = ProfileStore(
            schemaVersion = ProfileStore.CURRENT_SCHEMA_VERSION,
            initialized = true,
            mullvad = MullvadDevice("1234123412341234", "dev-1", "Sample Otter", "example-private-key", "10.64.0.2/32"),
            activeSession = ActiveVpnSession("p-1", VpnBackend.TAILSCALE, null, 1234L),
            autoDisconnectSettings = AutoDisconnectSettings(enabled = true, gracePeriodSeconds = 45),
            profiles = listOf(
                RegionalProfile(
                    id = "p-1",
                    name = "Toronto",
                    regionCode = "CA",
                    latitude = 43.6532,
                    longitude = -79.3832,
                    altitude = 76.0,
                    accuracyMeters = 6.0f,
                    vpnBackend = VpnBackend.TAILSCALE,
                    tunnelName = null,
                    mappedPackages = listOf("ca.cbc.gem"),
                    autoLaunchApp = true
                )
            )
        )

        val output = ByteArrayOutputStream()
        ProfileStoreSerializer.writeTo(original, output)
        val decoded = ProfileStoreSerializer.readFrom(ByteArrayInputStream(output.toByteArray()))

        assertEquals(original, decoded)
        assertNull(decoded.profiles.single().tunnelName)

        var threwCorruption = false
        try {
            ProfileStoreSerializer.readFrom(ByteArrayInputStream("{not valid json".toByteArray()))
        } catch (_: CorruptionException) {
            threwCorruption = true
        }
        assertTrue("Expected CorruptionException for invalid JSON", threwCorruption)
    }

    @Test
    fun profileStoreSerializer_migratesLegacyV1TunnelAndTargetAppFields() = runTest {
        val legacyV1Json = """
            {
              "schemaVersion": 1,
              "initialized": true,
              "wgRemoteControlKey": "saved-wg-key",
              "profiles": [
                {
                  "id": "preset-au",
                  "name": "AU",
                  "regionCode": "AU",
                  "latitude": -33.8688,
                  "longitude": 151.2093,
                  "altitude": 19.0,
                  "accuracyMeters": 5.0,
                  "vpnBackend": "WG_TUNNEL",
                  "vpnTunnelOrNodeName": "unifi-au-syd",
                  "targetAppPackage": "com.amazon.avod.thirdpartyclient",
                  "autoLaunchApp": true
                }
              ]
            }
        """.trimIndent()

        val decoded = ProfileStoreSerializer.readFrom(ByteArrayInputStream(legacyV1Json.toByteArray()))
        assertEquals(1, decoded.profiles.size)

        val migrated = decoded.profiles.single()
        // WG Tunnel is gone, so its profiles need a VPN chosen again.
        assertEquals(VpnBackend.UNCONFIGURED, migrated.vpnBackend)
        assertNull(migrated.tunnelName)
        // Upgraded from v1, the profile also gets Prime Video's TV app.
        assertEquals(listOf("com.amazon.avod.thirdpartyclient", "com.amazon.amazonvideo.livingroom"), migrated.mappedPackages)
    }

    @Test
    fun openingAnAppOnActivate_isTurnedOffOnceOnUpgrade() = runTest {
        fun store(version: Int) = """
            {
              "schemaVersion": $version,
              "initialized": true,
              "profiles": [
                {"id": "ny", "name": "New York", "regionCode": "US", "latitude": 40.7, "longitude": -74.0,
                 "mappedPackages": ["com.tubitv"], "autoLaunchApp": true}
              ]
            }
        """.trimIndent()

        val upgraded = ProfileStoreSerializer.readFrom(ByteArrayInputStream(store(4).toByteArray()))
        assertFalse(upgraded.profiles.single().autoLaunchApp)
        assertEquals(listOf("com.tubitv"), upgraded.profiles.single().mappedPackages)
        assertEquals(5, upgraded.schemaVersion)

        // Turned on after that, it stays on.
        val current = ProfileStoreSerializer.readFrom(ByteArrayInputStream(store(5).toByteArray()))
        assertTrue(current.profiles.single().autoLaunchApp)
    }

    @Test
    fun wgTunnelSession_isDroppedOnRead() = runTest {
        val json = """
            {
              "schemaVersion": 4,
              "initialized": true,
              "wgRemoteControlKey": "old-key",
              "activeSession": {"profileId": "uk", "vpnBackend": "WG_TUNNEL", "tunnelName": "london"},
              "profiles": []
            }
        """.trimIndent()
        val decoded = ProfileStoreSerializer.readFrom(ByteArrayInputStream(json.toByteArray()))
        assertNull(decoded.activeSession)
    }

    @Test
    fun clearActiveSessionIfHandleMatches_preservesNewerSessionWithDifferentHandle() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("handle_matched_clear.json", scope)
            val newerSession = ActiveVpnSession(
                profileId = "preset-sydney",
                vpnBackend = VpnBackend.SOCKS_WRAPPER,
                tunnelName = "unifi-au-syd",
                networkHandle = 200L
            )
            repo.setActiveSession(newerSession)

            // Delayed loss callback for an older tunnel (handle 100) must not wipe handle 200.
            repo.clearActiveSessionIfHandleMatches(lostNetworkHandle = 100L)
            assertEquals(newerSession, repo.getActiveSessionSnapshot())

            // Loss callback for handle 200 clears it.
            repo.clearActiveSessionIfHandleMatches(lostNetworkHandle = 200L)
            assertNull(repo.getActiveSessionSnapshot())

            // Unknown lost handle (null) clears the active session.
            repo.setActiveSession(newerSession)
            repo.clearActiveSessionIfHandleMatches(lostNetworkHandle = null)
            assertNull(repo.getActiveSessionSnapshot())
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun importBackup_replacesProfilesAndKeepsMullvadAndBootDiagnostics() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("import_backup.json", scope)
            repo.ensureSeeded()
            repo.setMullvad(MullvadDevice("1234123412341234", "dev-1", "Sample Otter", "example-private-key", "10.64.0.2/32"))
            repo.setActiveSession(
                ActiveVpnSession(
                    profileId = "preset-ny",
                    vpnBackend = VpnBackend.TAILSCALE,
                    networkHandle = 55L
                )
            )
            val boot = BootRecoveryDiagnostics(
                timestampEpochMs = 1_730_000_000_000L,
                networkConnected = true,
                networkType = "Ethernet",
                writeSecureSettingsGranted = true,
                adbWifiEnabled = true,
                shizukuRunning = true,
                shizukuStartAttempted = false,
                message = "OK"
            )
            repo.recordBootRecoveryDiagnostics(boot)

            val importedTokyo = RegionalProfile(
                id = "jp-tokyo",
                name = "Tokyo",
                regionCode = "JP",
                latitude = 35.6762,
                longitude = 139.6503,
                vpnBackend = VpnBackend.SOCKS_WRAPPER,
                tunnelName = "jp-socks",
                mappedPackages = listOf("jp.nhk.plus")
            )
            repo.importBackup(
                ProfileBackup(
                    profiles = listOf(importedTokyo),
                    autoDisconnectSettings = AutoDisconnectSettings(enabled = true, gracePeriodSeconds = 45)
                )
            )

            assertEquals(listOf(importedTokyo), repo.profiles.first())
            assertEquals("dev-1", repo.mullvad.first()?.deviceId)
            assertEquals(boot, repo.bootRecoveryDiagnostics.first())
            assertNull(repo.getActiveSessionSnapshot())
            assertEquals(AutoDisconnectSettings(enabled = true, gracePeriodSeconds = 45), repo.autoDisconnectSettings.first())
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun importBackup_preservesExistingWireGuardServersForMatchingIdsWithoutBumpingSecretsTimestamp() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("import_backup_preserve_wg.json", scope)
            repo.ensureSeeded()
            val server = WireGuardServer("gb-lon-wg-001", "[Interface]\nPrivateKey = secret")
            val london = repo.profiles.first().first { it.id == "preset-london" }
            val ny = repo.profiles.first().first { it.id == "preset-ny" }
            repo.upsertProfile(london.copy(vpnBackend = VpnBackend.WIREGUARD, servers = listOf(server)))
            val secretsBefore = repo.getStoreSnapshot().secretsUpdatedAtMillis

            // Round-trip a secret-free backup containing the same London ID: servers stay and secrets timestamp does not advance.
            val exported = ProfileBackupCodec.exportJson(repo.profiles.first())
            val backup = ProfileBackupCodec.parseBackupJson(exported)
            assertTrue(backup.profiles.first { it.id == "preset-london" }.servers.isEmpty())
            repo.importBackup(backup)

            val restoredLondon = repo.profiles.first().first { it.id == "preset-london" }
            assertEquals(listOf(server), restoredLondon.servers)
            assertEquals(secretsBefore, repo.getStoreSnapshot().secretsUpdatedAtMillis)

            // Restoring a backup that omits London removes its servers and advances secretsUpdatedAtMillis.
            repo.importBackup(ProfileBackup(profiles = listOf(ny)))
            assertEquals(listOf("preset-ny"), repo.profiles.first().map { it.id })
            assertTrue(repo.getStoreSnapshot().secretsUpdatedAtMillis > secretsBefore)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun importBackup_rejectsMultipleTailscaleProfilesWithoutModifyingStore() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("import_backup_tailscale_reject.json", scope)
            repo.ensureSeeded()
            val originalProfiles = repo.profiles.first()

            val first = RegionalProfile(
                id = "ts-1",
                name = "New York",
                regionCode = "US",
                latitude = 40.7128,
                longitude = -74.0060,
                vpnBackend = VpnBackend.TAILSCALE
            )
            val second = RegionalProfile(
                id = "ts-2",
                name = "London",
                regionCode = "UK",
                latitude = 51.5074,
                longitude = -0.1278,
                vpnBackend = VpnBackend.TAILSCALE
            )

            var caught: SingleTailscaleConstraintException? = null
            try {
                repo.importBackup(ProfileBackup(profiles = listOf(first, second)))
            } catch (ex: SingleTailscaleConstraintException) {
                caught = ex
            }

            assertNotNull("Expected SingleTailscaleConstraintException", caught)
            assertEquals(originalProfiles, repo.profiles.first())
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun verifyEgressCountry_defaultsTrueAndPersistsOptOut() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("verify_egress_country.json", scope)
            assertTrue(repo.getVerifyEgressCountrySnapshot())

            repo.setVerifyEgressCountry(false)
            assertFalse(repo.getVerifyEgressCountrySnapshot())

            repo.setVerifyEgressCountry(true)
            assertTrue(repo.getVerifyEgressCountrySnapshot())
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun openAppsOnTap_defaultsOnAndPersists() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("open_apps_on_tap.json", scope)
            assertTrue(repo.openAppsOnTap.first())
            repo.setOpenAppsOnTap(false)
            assertFalse(repo.openAppsOnTap.first())

            // The bar shows all but the suburb until the user changes it.
            repo.setStatusField(StatusField.IP, false)
            assertEquals(StatusField.DEFAULTS - StatusField.IP, repo.store.first().statusFields)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun blockOnFailedCountryCheck_defaultsOnAndPersists() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("block_on_failed_country_check.json", scope)
            assertTrue(repo.getBlockOnFailedCountryCheckSnapshot())

            repo.setBlockOnFailedCountryCheck(false)
            assertFalse(repo.getBlockOnFailedCountryCheckSnapshot())
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun closeIncompatibleAppsOnSwitch_defaultsOffAndPersists() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("close_incompatible_apps_on_switch.json", scope)
            assertFalse(repo.getCloseIncompatibleAppsOnSwitchSnapshot())

            repo.setCloseIncompatibleAppsOnSwitch(true)
            assertTrue(repo.getCloseIncompatibleAppsOnSwitchSnapshot())
        } finally {
            job.cancelAndJoin()
        }
    }

    private suspend fun packagesAfterReading(schemaVersion: Int, vararg profiles: Pair<String, List<String>>): Map<String, List<String>> {
        val entries = profiles.joinToString(",") { (id, packages) ->
            val mapped = packages.joinToString(",") { "\"$it\"" }
            """{"id":"$id","name":"$id","regionCode":"US","latitude":40.7,"longitude":-74.0,"mappedPackages":[$mapped]}"""
        }
        val stored = """{"schemaVersion":$schemaVersion,"initialized":true,"profiles":[$entries]}"""
        return ProfileStoreSerializer.readFrom(ByteArrayInputStream(stored.toByteArray()))
            .profiles.associate { it.id to it.mappedPackages }
    }

    @Test
    fun upgrading_correctsIPlayerAndItvx() = runTest {
        assertEquals(
            mapOf("ldn" to listOf("bbc.iplayer.android", "air.ITVMobilePlayer")),
            packagesAfterReading(3, "ldn" to listOf("uk.co.bbc.iplayer", "com.itv.itvplayer"))
        )
        // The real app, added by hand, stays with the profile that has it.
        assertEquals(
            mapOf("ldn" to listOf("com.channel4.ondemand"), "leeds" to listOf("bbc.iplayer.android")),
            packagesAfterReading(
                3,
                "ldn" to listOf("uk.co.bbc.iplayer", "com.channel4.ondemand"),
                "leeds" to listOf("bbc.iplayer.android")
            )
        )
        // From v1's one app per profile too.
        val v1 = """{"initialized":true,"profiles":[{"id":"ldn","name":"London","regionCode":"UK",
            "latitude":51.5,"longitude":-0.1,"targetAppPackage":"uk.co.bbc.iplayer"}]}"""
        assertEquals(
            listOf("bbc.iplayer.android"),
            ProfileStoreSerializer.readFrom(ByteArrayInputStream(v1.toByteArray())).profiles.single().mappedPackages
        )
    }

    @Test
    fun upgrading_addsYouTubeTvsAnd9NowsTvApps_once() = runTest {
        val phoneApps = listOf("com.cbs.ott", "com.google.android.apps.youtube.unplugged", "au.com.mi9.jumpin.app")
        // Paramount+'s phone app, removed since schema 3 added it, stays removed.
        assertEquals(
            mapOf("ny" to phoneApps + listOf("com.google.android.youtube.tvunplugged", "au.com.ninenow.ctv")),
            packagesAfterReading(3, "ny" to phoneApps)
        )
        assertEquals(mapOf("ny" to phoneApps), packagesAfterReading(4, "ny" to phoneApps))
        // Another profile's app stays with it, under the name it was saved with.
        val split = mapOf(
            "ny" to listOf("com.google.android.youtube.tvunplugged"),
            "la" to listOf("com.google.android.apps.youtube.unplugged")
        )
        assertEquals(split, packagesAfterReading(3, *split.toList().toTypedArray()))
    }

    @Test
    fun profileStoreSerializer_recoversAPackageNamePastedWithOtherText() = runTest {
        // As reported from a phone: a version and a line break saved along with YouTube TV's package.
        val pasted = "Version 10.50.3com.google.android.apps.youtube.unplugged\\ncom.google.android.apps.youtube.unplugged"
        val stored = """
            {"profiles":[
              {"id":"preset-ny","name":"New York","regionCode":"US","latitude":40.7,"longitude":-74.0,
               "mappedPackages":["com.cbs.ott","$pasted","no package here"]},
              {"id":"ldn","name":"London","regionCode":"GB","latitude":51.5,"longitude":-0.12,
               "mappedPackages":["bbc.iplayer.android","Version 1.0\ncom.cbs.ott"]}
            ]}
        """.trimIndent()
        val profiles = ProfileStoreSerializer.readFrom(ByteArrayInputStream(stored.toByteArray())).profiles
        assertEquals(
            listOf("com.cbs.ott", "com.google.android.apps.youtube.unplugged"),
            profiles.first { it.id == "preset-ny" }.mappedPackages
        )
        // Repaired into an app New York already has: dropped, so it keeps one profile.
        assertEquals(listOf("bbc.iplayer.android"), profiles.first { it.id == "ldn" }.mappedPackages)
    }

    @Test
    fun packageNames_findThePackageInPastedText() {
        assertEquals("com.cbs.ott", PackageNames.clean(" com.cbs.ott "))
        assertEquals("com.cbs.ott", PackageNames.clean("Version 10.50.3\ncom.cbs.ott"))
        assertEquals(null, PackageNames.clean("Version 10.50.3"))
        assertEquals(null, PackageNames.clean("com.cbs.ott/.Main"))
        assertEquals(null, PackageNames.clean(""))
    }

    @Test
    fun rememberServerProvider_retainsDraftConfigAcrossSaveAndPrunesRemovedConfigs() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("server-providers.json", scope)
            val first = WireGuardServer("at-vie-01", "[Interface]\n# one")
            val second = WireGuardServer("at-vie-02", "[Interface]\n# two")
            val firstKey = wireGuardConfigKey(first.config)
            val secondKey = wireGuardConfigKey(second.config)

            // Observed while testing two draft configs before the profile is saved.
            repo.rememberServerProvider(firstKey, "M247 Europe S.R.L.")
            repo.rememberServerProvider(secondKey, "Tzulo, Inc.")
            assertEquals(
                mapOf(firstKey to "M247 Europe", secondKey to "Tzulo"),
                repo.store.first().serverProviders
            )

            // Saving the profile retains both draft observations.
            val profile = RegionalProfile(
                id = "at-vienna",
                name = "Vienna",
                regionCode = "AT",
                latitude = 48.2082,
                longitude = 16.3738,
                vpnBackend = VpnBackend.WIREGUARD,
                servers = listOf(first, second)
            )
            repo.upsertProfile(profile)

            assertEquals(
                mapOf(firstKey to "M247 Europe", secondKey to "Tzulo"),
                repo.store.first().serverProviders
            )

            // Replacing/removing the first server prunes its provider immediately on save.
            val replacement = WireGuardServer("at-vie-01", "[Interface]\n# replacement")
            repo.upsertProfile(profile.copy(servers = listOf(replacement, second)))

            assertEquals(
                mapOf(secondKey to "Tzulo"),
                repo.store.first().serverProviders
            )
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun setCloudSyncSetupDismissed_persistsLocallyWithoutBumpingSyncTimestamp() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("cloud_sync_setup_dismissed.json", scope)
            repo.ensureSeeded()
            val beforeStamp = repo.getStoreSnapshot().settingsUpdatedAtMillis

            repo.setCloudSyncSetupDismissed(true)
            val dismissed = repo.getStoreSnapshot()
            assertTrue(dismissed.cloudSyncSetupDismissed)
            assertEquals(beforeStamp, dismissed.settingsUpdatedAtMillis)

            repo.setCloudSyncSetupDismissed(false)
            assertFalse(repo.getStoreSnapshot().cloudSyncSetupDismissed)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun upsertProfile_renamingWireGuardServer_migratesFriendsRatingsAndSession() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("server-rename.json", scope)
            val server = WireGuardServer("gb-lon-wg-001", "[Interface]\n# one")
            val profile = RegionalProfile(
                id = "gb-london",
                name = "London",
                regionCode = "GB",
                latitude = 51.5072,
                longitude = -0.1276,
                vpnBackend = VpnBackend.WIREGUARD,
                servers = listOf(server)
            )
            repo.upsertProfile(profile)
            val oldConn = FriendConnection(profile.id, server.name)
            repo.saveFriend(Friend(id = "f1", name = "Sam", connection = oldConn))
            repo.recordConnectionResult(oldConn, worked = true, city = "London", countryCode = "GB")
            repo.setServerRating(serverRatingKey(VpnBackend.WIREGUARD, profile.id, server.name), ServerRating.GOOD)
            repo.setActiveSession(
                ActiveVpnSession(
                    profileId = profile.id,
                    vpnBackend = VpnBackend.WIREGUARD,
                    tunnelName = server.name
                )
            )

            // Rename the server while keeping the same config.
            repo.upsertProfile(profile.copy(servers = listOf(server.copy(name = "Sam's home"))))

            val after = repo.getStoreSnapshot()
            val newConn = FriendConnection(profile.id, "Sam's home")
            assertEquals(newConn, after.friends.single { it.id == "f1" }.connection)
            assertEquals(newConn, after.friendChecks.values.single().connection)
            assertEquals(
                mapOf(serverRatingKey(VpnBackend.WIREGUARD, profile.id, "Sam's home") to ServerRating.GOOD),
                after.serverRatings
            )
            assertEquals("Sam's home", after.activeSession?.tunnelName)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun upsertProfile_removingServerAndRenamingAnotherToItsName_keepsSurvivingServerRating() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("server-rename-reuse-name.json", scope)
            val serverA = WireGuardServer("server-a", "[Interface]\n# A")
            val serverB = WireGuardServer("server-b", "[Interface]\n# B")
            val profile = RegionalProfile(
                id = "gb-london",
                name = "London",
                regionCode = "GB",
                latitude = 51.5072,
                longitude = -0.1276,
                vpnBackend = VpnBackend.WIREGUARD,
                servers = listOf(serverA, serverB)
            )
            repo.upsertProfile(profile)
            repo.setServerRating(serverRatingKey(VpnBackend.WIREGUARD, profile.id, serverA.name), ServerRating.GOOD)
            repo.setServerRating(serverRatingKey(VpnBackend.WIREGUARD, profile.id, serverB.name), ServerRating.BAD)
            val speedA = SavedSpeedTest(downloadMbps = 120.0, uploadMbps = 40.0, latencyMs = 15.0, jitterMs = 2.0, testedAtEpochMs = 1_000L)
            val speedB = SavedSpeedTest(downloadMbps = 5.0, uploadMbps = 2.0, latencyMs = 200.0, jitterMs = 20.0, testedAtEpochMs = 2_000L)
            repo.saveSpeedTest("vpn:WIREGUARD:${profile.id}:${serverA.name}", speedA)
            repo.saveSpeedTest("vpn:WIREGUARD:${profile.id}:${serverB.name}", speedB)

            // Remove server-b and rename server-a to server-b in one save.
            repo.upsertProfile(profile.copy(servers = listOf(serverA.copy(name = serverB.name))))

            val after = repo.getStoreSnapshot()
            assertEquals(
                mapOf(serverRatingKey(VpnBackend.WIREGUARD, profile.id, serverB.name) to ServerRating.GOOD),
                after.serverRatings
            )
            assertEquals(
                mapOf("vpn:WIREGUARD:${profile.id}:${serverB.name}" to speedA),
                after.savedSpeedTests
            )
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun upsertProfile_renamingServer_migratesLastServer_scopesActiveRename_andHandlesDuplicateConfigs() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("server-rename-extra.json", scope)
            val sharedConfig = "[Interface]\n# shared"
            val s1 = WireGuardServer("copy-1", sharedConfig)
            val s2 = WireGuardServer("copy-2", sharedConfig)
            val activeProfile = RegionalProfile(
                id = "gb-london",
                name = "London",
                regionCode = "GB",
                latitude = 51.5072,
                longitude = -0.1276,
                vpnBackend = VpnBackend.WIREGUARD,
                servers = listOf(s1, s2)
            )
            val inactiveProfile = RegionalProfile(
                id = "us-ny",
                name = "New York",
                regionCode = "US",
                latitude = 40.7128,
                longitude = -74.0060,
                vpnBackend = VpnBackend.WIREGUARD,
                servers = listOf(s1)
            )
            repo.upsertProfile(activeProfile)
            repo.upsertProfile(inactiveProfile)
            repo.rememberServer(activeProfile.id, s1.name)
            repo.setActiveSession(
                ActiveVpnSession(
                    profileId = activeProfile.id,
                    vpnBackend = VpnBackend.WIREGUARD,
                    tunnelName = s1.name
                )
            )

            // Renaming the same-named/same-config server on an inactive profile must not report an active rename.
            val inactiveRenames = repo.upsertProfile(inactiveProfile.copy(servers = listOf(s1.copy(name = "ny-copy"))))
            assertEquals(emptyMap<String, WireGuardServer>(), inactiveRenames)
            assertEquals(s1.name, repo.getStoreSnapshot().activeSession?.tunnelName)

            // Renaming one of two identical-config servers on the active profile migrates lastServers and returns the active rename.
            val renamed = s1.copy(name = "Sam's home")
            val activeRenames = repo.upsertProfile(activeProfile.copy(servers = listOf(renamed, s2)))
            assertEquals(mapOf(s1.name to renamed), activeRenames)
            assertEquals("Sam's home", repo.getLastServerSnapshot(activeProfile.id))
            assertEquals("Sam's home", repo.getStoreSnapshot().activeSession?.tunnelName)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun applyPulledSecrets_renamingWireGuardServer_migratesSessionLastServerSpeedTestsAndNotifiesEngine() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("server-rename-sync.json", scope)
            val server = WireGuardServer("gb-lon-wg-001", "[Interface]\n# synced")
            val profile = RegionalProfile(
                id = "gb-london",
                name = "London",
                regionCode = "GB",
                latitude = 51.5072,
                longitude = -0.1276,
                vpnBackend = VpnBackend.WIREGUARD,
                servers = listOf(server)
            )
            repo.upsertProfile(profile)
            repo.rememberServer(profile.id, server.name)
            val speed = SavedSpeedTest(downloadMbps = 80.0, uploadMbps = 25.0, latencyMs = 20.0, jitterMs = 3.0, testedAtEpochMs = 5_000L)
            repo.saveSpeedTest("vpn:WIREGUARD:${profile.id}:${server.name}", speed)
            repo.setActiveSession(
                ActiveVpnSession(
                    profileId = profile.id,
                    vpnBackend = VpnBackend.WIREGUARD,
                    tunnelName = server.name
                )
            )
            val engineRenames = mutableListOf<Triple<String, String, String>>()
            repo.onActiveWireGuardServerRenamed = { oldName, newName, config ->
                engineRenames += Triple(oldName, newName, config)
            }

            val before = repo.getStoreSnapshot()
            val renamed = server.copy(name = "Sam's home")
            val result = repo.applyPulledSecrets(
                bundle = CloudSyncSecretsBundle(wireGuardServersByProfileId = mapOf(profile.id to listOf(renamed))),
                updatedAtMillis = before.secretsUpdatedAtMillis + 100L,
                expectedUpdatedAtMillis = before.secretsUpdatedAtMillis
            )

            assertEquals(ProfileRepository.PullApplyResult.APPLIED, result)
            val after = repo.getStoreSnapshot()
            assertEquals("Sam's home", after.activeSession?.tunnelName)
            assertEquals("Sam's home", after.lastServers[profile.id])
            assertEquals(mapOf("vpn:WIREGUARD:${profile.id}:Sam's home" to speed), after.savedSpeedTests)
            assertEquals(listOf(Triple(server.name, renamed.name, renamed.config)), engineRenames)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun reorderProfiles_persistsOrderPreservesUnlistedAndSkipsNoOp() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val repo = createRepository("reorder-profiles.json", scope)
            val initial = repo.getProfilesSnapshot()
            val ids = initial.map { it.id }
            assertEquals(3, ids.size)

            val stampBeforeNoOp = repo.getStoreSnapshot().settingsUpdatedAtMillis
            repo.reorderProfiles(ids)
            assertEquals(stampBeforeNoOp, repo.getStoreSnapshot().settingsUpdatedAtMillis)

            // Reorder with a duplicate, an unknown ID, and omitting the first ID (which stays at the end).
            repo.reorderProfiles(listOf(ids[2], "unknown-id", ids[1], ids[2]))
            val after = repo.getStoreSnapshot()
            assertEquals(listOf(ids[2], ids[1], ids[0]), after.profiles.map { it.id })
            assertTrue(after.settingsUpdatedAtMillis > stampBeforeNoOp)
        } finally {
            job.cancelAndJoin()
        }
    }
}
