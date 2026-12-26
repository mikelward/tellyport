package tv.tellyport.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileBackupCodecTest {

    private val ny = RegionalProfile(
        id = "us-ny",
        name = "New York",
        regionCode = "US",
        latitude = 40.7128,
        longitude = -74.0060,
        altitude = 10.0,
        accuracyMeters = 5.0f,
        vpnBackend = VpnBackend.TAILSCALE,
        tunnelName = "us-nyc-exit",
        mappedPackages = listOf("com.cbs.ott")
    )

    private val sydney = RegionalProfile(
        id = "au-syd",
        name = "Sydney",
        regionCode = "AU",
        latitude = -33.8688,
        longitude = 151.2093,
        altitude = 19.0,
        accuracyMeters = 4.0f,
        vpnBackend = VpnBackend.MULLVAD,
        tunnelName = "unifi-au-syd",
        mappedPackages = listOf("au.com.stan.and", "com.swm.live")
    )

    @Test
    fun exportAndParse_roundTripsProfilesAndSettingsWithoutSecrets() {
        val json = ProfileBackupCodec.exportJson(
            profiles = listOf(ny, sydney),
            autoDisconnectSettings = AutoDisconnectSettings(enabled = true, gracePeriodSeconds = 90)
        )

        assertFalse(json.contains("wgRemoteControlKey"))
        assertFalse(json.contains("activeSession"))
        assertFalse(json.contains("bootRecoveryDiagnostics"))

        val parsed = ProfileBackupCodec.parseBackupJson(json)
        assertEquals(ProfileBackup.CURRENT_FORMAT_VERSION, parsed.formatVersion)
        assertEquals(listOf(ny, sydney), parsed.profiles)
        assertEquals(AutoDisconnectSettings(enabled = true, gracePeriodSeconds = 90), parsed.autoDisconnectSettings)
    }

    @Test
    fun exportAndParse_roundTripsFriends_andAnOlderBackupHasNone() {
        val friends = listOf(Friend(name = "Sam", place = "Sydney", note = "Apple TV", connection = FriendConnection("au-syd", "sam-tv")))

        val json = ProfileBackupCodec.exportJson(listOf(ny, sydney), friends = friends)
        assertEquals(friends, ProfileBackupCodec.parseBackupJson(json).friends)

        val older = json.replace("\"friends\"", "\"unknown\"")
        assertEquals(null, ProfileBackupCodec.parseBackupJson(older).friends)
    }

    @Test
    fun exportAndParse_preservesAndNormalizesCustomProfileIcons() {
        val json = ProfileBackupCodec.exportJson(
            profiles = listOf(ny.copy(icon = "  🗽\n"), sydney.copy(icon = "   "))
        )
        val parsed = ProfileBackupCodec.parseBackupJson(json).profiles
        assertEquals("🗽", parsed[0].icon)
        assertEquals(null, parsed[1].icon)
    }

    @Test
    fun export_leavesOutWireGuardConfigs_whichHoldPrivateKeys() {
        val withServer = sydney.copy(
            vpnBackend = VpnBackend.WIREGUARD,
            tunnelName = null,
            servers = listOf(WireGuardServer("au-syd-wg-001", "[Interface]\nPrivateKey = example-private-key"))
        )
        val json = ProfileBackupCodec.exportJson(listOf(withServer))
        assertFalse(json.contains("example-private-key"))
        assertEquals(emptyList<WireGuardServer>(), ProfileBackupCodec.parseBackupJson(json).profiles.single().servers)
    }

    @Test
    fun import_turnsWgTunnelProfilesIntoOnesThatNeedAVpn() {
        val json = ProfileBackupCodec.exportJson(listOf(sydney)).replace("\"MULLVAD\"", "\"WG_TUNNEL\"")
        val imported = ProfileBackupCodec.parseBackupJson(json).profiles.single()
        assertEquals(VpnBackend.UNCONFIGURED, imported.vpnBackend)
        assertEquals(null, imported.tunnelName)
    }

    @Test(expected = SingleTailscaleConstraintException::class)
    fun parseBackupJson_rejectsMultipleTailscaleProfiles() {
        val secondTailscale = sydney.copy(vpnBackend = VpnBackend.TAILSCALE)
        val json = ProfileBackupCodec.exportJson(listOf(ny, secondTailscale))

        ProfileBackupCodec.parseBackupJson(json)
    }

    @Test
    fun parseBackupJson_preservesSharedPackagesAcrossProfilesAndDeduplicatesWithinProfileAndIds() {
        val sharedPkg = sydney.copy(
            id = ny.id,
            mappedPackages = listOf("com.cbs.ott", "au.com.stan.and", "au.com.stan.and")
        )
        val json = ProfileBackupCodec.exportJson(listOf(ny, sharedPkg))

        val parsed = ProfileBackupCodec.parseBackupJson(json)
        assertEquals(2, parsed.profiles.size)
        assertNotEquals(parsed.profiles[0].id, parsed.profiles[1].id)
        assertEquals(listOf("com.cbs.ott"), parsed.profiles[0].mappedPackages)
        assertEquals(listOf("com.cbs.ott", "au.com.stan.and"), parsed.profiles[1].mappedPackages)
    }

    @Test(expected = ProfileBackupException::class)
    fun parseBackupJson_rejectsEmptyProfileList() {
        ProfileBackupCodec.parseBackupJson("""{"formatVersion": 1, "profiles": []}""")
    }

    @Test(expected = ProfileBackupException::class)
    fun parseBackupJson_rejectsUnsupportedFutureFormatVersion() {
        ProfileBackupCodec.parseBackupJson("""{"formatVersion": 99, "profiles": []}""")
    }

    @Test(expected = ProfileBackupException::class)
    fun parseBackupJson_rejectsInvalidCoordinates() {
        val badLat = ny.copy(latitude = 123.0)
        val json = ProfileBackupCodec.exportJson(listOf(badLat))
        ProfileBackupCodec.parseBackupJson(json)
    }

    @Test(expected = ProfileBackupException::class)
    fun parseBackupJson_rejectsNonPositiveAccuracy() {
        val badAccuracy = ny.copy(accuracyMeters = 0f)
        val json = ProfileBackupCodec.exportJson(listOf(badAccuracy))
        ProfileBackupCodec.parseBackupJson(json)
    }

    @Test
    fun parseBackupJson_clampsAutoDisconnectGracePeriod() {
        val json = ProfileBackupCodec.exportJson(
            profiles = listOf(ny),
            autoDisconnectSettings = AutoDisconnectSettings(enabled = true, gracePeriodSeconds = 1)
        )
        val parsed = ProfileBackupCodec.parseBackupJson(json)
        assertTrue(parsed.autoDisconnectSettings!!.gracePeriodSeconds == 5)
    }

    @Test
    fun legacyWindscribeProfilesAndSessions_migrateToUnconfiguredWithoutDataLoss() = kotlinx.coroutines.test.runTest {
        val backupJson = """
            {
              "formatVersion": 1,
              "profiles": [
                {
                  "id": "at-ws",
                  "name": "Vienna",
                  "regionCode": "AT",
                  "latitude": 48.21,
                  "longitude": 16.37,
                  "vpnBackend": "WINDSCRIBE",
                  "windscribeLocation": "at-vienna",
                  "mappedPackages": ["com.orf.on"]
                }
              ]
            }
        """.trimIndent()
        val parsedBackup = ProfileBackupCodec.parseBackupJson(backupJson)
        assertEquals(1, parsedBackup.profiles.size)
        assertEquals(VpnBackend.UNCONFIGURED, parsedBackup.profiles.single().vpnBackend)
        assertEquals(listOf("com.orf.on"), parsedBackup.profiles.single().mappedPackages)

        val storeJson = """
            {
              "schemaVersion": 5,
              "initialized": true,
              "profiles": [
                {
                  "id": "at-ws",
                  "name": "Vienna",
                  "regionCode": "AT",
                  "latitude": 48.21,
                  "longitude": 16.37,
                  "vpnBackend": "WINDSCRIBE",
                  "windscribeLocation": "at-vienna"
                },
                {
                  "id": "uk-mv",
                  "name": "London",
                  "regionCode": "UK",
                  "latitude": 51.51,
                  "longitude": -0.12,
                  "vpnBackend": "MULLVAD",
                  "mullvadLocation": "gb-lon"
                }
              ],
              "activeSession": {
                "profileId": "at-ws",
                "vpnBackend": "WINDSCRIBE",
                "tunnelName": "at-vienna-boltzmanngasse"
              }
            }
        """.trimIndent()
        val store = ProfileStoreSerializer.readFrom(storeJson.byteInputStream())
        assertEquals(2, store.profiles.size)
        assertEquals(VpnBackend.UNCONFIGURED, store.profiles[0].vpnBackend)
        assertEquals(VpnBackend.MULLVAD, store.profiles[1].vpnBackend)
        org.junit.Assert.assertNull(store.activeSession)
    }
}
