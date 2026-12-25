package tv.tellyport.data

import android.content.Context
import androidx.datastore.core.DataStoreFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CloudSyncTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newRepository(
        name: String = "store.json",
        clock: () -> Long = { 1_000L }
    ): ProfileRepository {
        val file = tempFolder.newFile(name)
        val ds = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(SupervisorJob()),
            produceFile = { file }
        )
        return ProfileRepository(ds, clock = clock)
    }

    private class FakeCloudSyncStore(
        private val beforeReconcileSecrets: (suspend () -> Unit)? = null
    ) : CloudSyncStore {
        val settingsDocs = mutableMapOf<String, CloudDocument<CloudSyncSettingsBundle>>()
        val topLevelClearedAt = mutableMapOf<String, Long>()
        val secretsDocs = mutableMapOf<String, CloudDocument<CloudSyncSecretsBundle>>()
        val settingsObservers = mutableMapOf<String, MutableList<() -> Unit>>()
        var failNextSettingsReconcile: Boolean = false
        var deletedSecretsCount = 0

        private fun remoteClearedAt(uid: String): Long = maxOf(
            settingsDocs[uid]?.bundle?.normalized()?.secretsClearedAtMillis ?: 0L,
            topLevelClearedAt[uid] ?: 0L
        )

        override suspend fun reconcileSettings(
            uid: String,
            local: CloudSyncSettingsBundle,
            localUpdatedAtMillis: Long,
            nowMillis: Long
        ): SyncDecision<CloudSyncSettingsBundle> {
            if (failNextSettingsReconcile) {
                failNextSettingsReconcile = false
                throw java.io.IOException("Simulated offline network")
            }
            val cleared = topLevelClearedAt[uid] ?: 0L
            val remote = settingsDocs[uid]?.let { doc ->
                val merged = maxOf(doc.bundle.secretsClearedAtMillis, cleared)
                doc.copy(bundle = doc.bundle.copy(secretsClearedAtMillis = merged))
            }
            val remoteCleared = remoteClearedAt(uid)
            val effectiveLocal = if (remote == null && cleared > local.secretsClearedAtMillis) {
                local.copy(secretsClearedAtMillis = cleared)
            } else {
                local
            }
            val decision = CloudSyncReconciler.reconcileSettings(
                local = effectiveLocal,
                localUpdatedAtMillis = localUpdatedAtMillis,
                remote = remote,
                nowMillis = nowMillis
            )
            when (decision) {
                is SyncDecision.Push -> {
                    settingsDocs[uid] = CloudDocument(decision.bundle, decision.updatedAtMillis)
                    topLevelClearedAt[uid] = decision.bundle.secretsClearedAtMillis
                }
                is SyncDecision.Pull -> if (decision.bundle.secretsClearedAtMillis > remoteCleared) {
                    settingsDocs[uid] = CloudDocument(decision.bundle, decision.updatedAtMillis)
                    topLevelClearedAt[uid] = decision.bundle.secretsClearedAtMillis
                }
                SyncDecision.NoChange -> Unit
            }
            return decision
        }

        override suspend fun reconcileSecrets(
            uid: String,
            local: CloudSyncSecretsBundle,
            localUpdatedAtMillis: Long,
            expectedSecretsClearedAtMillis: Long,
            nowMillis: Long
        ): SecretsReconcileResult {
            beforeReconcileSecrets?.invoke()
            val cleared = remoteClearedAt(uid)
            if (cleared > expectedSecretsClearedAtMillis) {
                return SecretsReconcileResult.Cleared(cleared)
            }
            val decision = CloudSyncReconciler.reconcile(
                local = local,
                localUpdatedAtMillis = localUpdatedAtMillis,
                remote = secretsDocs[uid],
                nowMillis = nowMillis,
                normalize = CloudSyncSecretsBundle::normalized,
                hasConfiguredValues = CloudSyncSecretsBundle::hasConfiguredValues
            )
            if (decision is SyncDecision.Push) {
                secretsDocs[uid] = CloudDocument(decision.bundle, decision.updatedAtMillis)
            }
            return SecretsReconcileResult.Decision(decision)
        }

        override suspend fun deleteSecrets(uid: String, clearedAtMillis: Long): Long {
            deletedSecretsCount++
            val effectiveCleared = maxOf(remoteClearedAt(uid) + 1L, clearedAtMillis)
            topLevelClearedAt[uid] = effectiveCleared
            settingsDocs[uid]?.let { existing ->
                settingsDocs[uid] = existing.copy(
                    bundle = existing.bundle.copy(secretsClearedAtMillis = effectiveCleared)
                )
            }
            secretsDocs.remove(uid)
            return effectiveCleared
        }

        override fun observeSettings(uid: String, onRemoteChange: () -> Unit): () -> Unit {
            val list = settingsObservers.getOrPut(uid) { mutableListOf() }
            list += onRemoteChange
            return { list.remove(onRemoteChange) }
        }

        fun notifySettingsSnapshot(uid: String, hasPendingWrites: Boolean = false, isFromCache: Boolean = false) {
            if (FirestoreCloudSyncStore.shouldNotifySnapshot(hasPendingWrites, isFromCache)) {
                settingsObservers[uid]?.toList()?.forEach { it() }
            }
        }
    }

    @Test
    fun settingsBundle_stripsWireGuardServersAndRoundTripsPreferences() {
        val profile = RegionalProfile(
            id = "uk-wg",
            name = "London WG",
            regionCode = "GB",
            latitude = 51.5,
            longitude = -0.1,
            vpnBackend = VpnBackend.WIREGUARD,
            servers = listOf(WireGuardServer("gb-lon-1", "[Interface]\nPrivateKey = SUPERSECRET"))
        )
        val store = ProfileStore(
            initialized = true,
            profiles = listOf(profile),
            verifyEgressCountry = false,
            blockOnFailedCountryCheck = true,
            openAppsOnTap = false,
            checkForUpdates = false,
            autoDisconnectSettings = AutoDisconnectSettings(enabled = true, gracePeriodSeconds = 120, whenAppCloses = true)
        )
        val encoded = CloudSyncSettingsBundle.encode(CloudSyncSettingsBundle.fromStore(store))
        assertFalse("WireGuard private key must not appear in settings bundle", encoded.contains("SUPERSECRET"))

        val decoded = CloudSyncSettingsBundle.decode(encoded)
        assertNotNull(decoded)
        assertEquals(emptyList<WireGuardServer>(), decoded!!.profiles.single().servers)
        assertFalse(decoded.verifyEgressCountry)
        assertTrue(decoded.blockOnFailedCountryCheck)
        assertFalse(decoded.openAppsOnTap)
        assertFalse(decoded.checkForUpdates)
        assertEquals(120, decoded.autoDisconnectSettings.gracePeriodSeconds)
        assertTrue(decoded.autoDisconnectSettings.whenAppCloses)
    }

    @Test
    fun secretsBundle_carriesWireGuardConfigsAndNormalizedMullvadAccountWithoutPrivateKey() {
        val store = ProfileStore(
            initialized = true,
            profiles = listOf(
                RegionalProfile(
                    id = "uk-wg",
                    name = "London WG",
                    regionCode = "GB",
                    latitude = 51.5,
                    longitude = -0.1,
                    vpnBackend = VpnBackend.WIREGUARD,
                    servers = listOf(WireGuardServer("gb-lon-1", "[Interface]\nPrivateKey = WG_CFG_KEY"))
                )
            ),
            mullvad = MullvadDevice(
                accountNumber = "1234 5678 9012 3456",
                deviceId = "dev-id-1",
                deviceName = "Happy Seal",
                privateKey = "MULLVAD_DEVICE_PRIVATE_KEY",
                ipv4Address = "10.64.0.1/32"
            )
        )
        val encoded = CloudSyncSecretsBundle.encode(CloudSyncSecretsBundle.fromStore(store))
        assertFalse("Mullvad device private key must never be synced", encoded.contains("MULLVAD_DEVICE_PRIVATE_KEY"))
        assertFalse("Mullvad deviceId must never be synced", encoded.contains("dev-id-1"))

        val decoded = CloudSyncSecretsBundle.decode(encoded)
        assertNotNull(decoded)
        assertEquals("1234567890123456", decoded!!.mullvadAccountNumber)
        assertEquals(1, decoded.wireGuardServersByProfileId["uk-wg"]?.size)
    }

    @Test
    fun reconciler_skipsUntouchedDefaultPushAndAppliesLastWriteWins() {
        val defaults = CloudSyncSettingsBundle.fromStore(ProfileStore(initialized = false))
        assertEquals(
            SyncDecision.NoChange,
            CloudSyncReconciler.reconcile(
                local = defaults,
                localUpdatedAtMillis = 0L,
                remote = null,
                nowMillis = 500L,
                normalize = CloudSyncSettingsBundle::normalized,
                hasConfiguredValues = CloudSyncSettingsBundle::hasConfiguredValues
            )
        )

        val custom = defaults.copy(verifyEgressCountry = false)
        val pulled = CloudSyncReconciler.reconcile(
            local = defaults,
            localUpdatedAtMillis = 100L,
            remote = CloudDocument(custom, 200L),
            nowMillis = 300L,
            normalize = CloudSyncSettingsBundle::normalized,
            hasConfiguredValues = CloudSyncSettingsBundle::hasConfiguredValues
        )
        assertTrue(pulled is SyncDecision.Pull)
        assertEquals(200L, (pulled as SyncDecision.Pull).updatedAtMillis)

        val pushed = CloudSyncReconciler.reconcile(
            local = custom,
            localUpdatedAtMillis = 250L,
            remote = CloudDocument(defaults, 200L),
            nowMillis = 300L,
            normalize = CloudSyncSettingsBundle::normalized,
            hasConfiguredValues = CloudSyncSettingsBundle::hasConfiguredValues
        )
        assertTrue(pushed is SyncDecision.Push)
        assertEquals(250L, (pushed as SyncDecision.Push).updatedAtMillis)
    }

    @Test
    fun applyPulledSettings_preservesLocalWireGuardServersAndDetectsStaleEdit() = runTest {
        val repo = newRepository("pull-preserve.json", clock = { 100L })
        val wgServer = WireGuardServer("gb-1", "[Interface]\nPrivateKey = LOCAL_KEY")
        val initial = RegionalProfile(
            id = "uk-wg",
            name = "London",
            regionCode = "GB",
            latitude = 51.5,
            longitude = -0.1,
            vpnBackend = VpnBackend.WIREGUARD,
            servers = listOf(wgServer)
        )
        repo.upsertProfile(initial)
        val beforeStamp = repo.getStoreSnapshot().settingsUpdatedAtMillis

        val remoteBundle = CloudSyncSettingsBundle(
            profiles = listOf(initial.copy(name = "London Updated", servers = emptyList())),
            verifyEgressCountry = false
        )
        val result = repo.applyPulledSettings(remoteBundle, updatedAtMillis = 500L, expectedUpdatedAtMillis = beforeStamp)
        assertEquals(ProfileRepository.PullApplyResult.APPLIED, result)

        val after = repo.getStoreSnapshot()
        assertEquals("London Updated", after.profiles.single().name)
        assertEquals(listOf(wgServer), after.profiles.single().servers)
        assertFalse(after.verifyEgressCountry)

        // Stale pull with outdated expectedUpdatedAtMillis must not overwrite newer local state.
        val stale = repo.applyPulledSettings(
            remoteBundle.copy(verifyEgressCountry = true),
            updatedAtMillis = 600L,
            expectedUpdatedAtMillis = beforeStamp
        )
        assertEquals(ProfileRepository.PullApplyResult.STALE, stale)
        assertFalse(repo.getStoreSnapshot().verifyEgressCountry)
    }

    @Test
    fun endToEndTwoDevices_syncsProfilesByDefaultAndSecretsOnlyWhenOptedIn() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeStore = FakeCloudSyncStore()

        // Device 1: has WireGuard profile + Mullvad sign-in, initially with syncVpnSecrets = false.
        val repo1 = newRepository("tv1.json", clock = { 1_000L })
        val wgServer = WireGuardServer("us-nyc-1", "[Interface]\nPrivateKey = WG_PRIVATE_KEY")
        repo1.upsertProfile(
            RegionalProfile(
                id = "nyc-wg",
                name = "New York WG",
                regionCode = "US",
                latitude = 40.71,
                longitude = -74.0,
                vpnBackend = VpnBackend.WIREGUARD,
                mappedPackages = listOf("com.example.stream"),
                servers = listOf(wgServer)
            )
        )
        repo1.setMullvad(
            MullvadDevice(
                accountNumber = "1234567890123456",
                deviceId = "dev-tv1",
                deviceName = "TV One",
                privateKey = "TV1_MULLVAD_KEY",
                ipv4Address = "10.64.0.1/32"
            )
        )

        val sync1 = FirebaseTellyportSync(
            context = context,
            repository = repo1,
            scope = this,
            store = fakeStore,
            io = dispatcher,
            now = { 2_000L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync1.onAuthUserChanged(SyncUser("uid-1", "user@example.com"))
        assertTrue(sync1.syncNow())

        // Default sync pushed settings only; secrets document must remain absent.
        assertNotNull(fakeStore.settingsDocs["uid-1"])
        assertNull(fakeStore.secretsDocs["uid-1"])
        assertEquals(emptyList<WireGuardServer>(), fakeStore.settingsDocs["uid-1"]!!.bundle.profiles.first { it.id == "nyc-wg" }.servers)

        // Opting in on Device 1 uploads WireGuard configs + Mullvad account number.
        assertTrue(sync1.setSyncVpnSecrets(true))
        assertNotNull(fakeStore.secretsDocs["uid-1"])
        assertEquals("1234567890123456", fakeStore.secretsDocs["uid-1"]!!.bundle.mullvadAccountNumber)
        assertEquals(listOf(wgServer), fakeStore.secretsDocs["uid-1"]!!.bundle.wireGuardServersByProfileId["nyc-wg"])

        // Device 2: fresh install signs in and opts in -> pulls profiles, attaches WG servers, triggers Mullvad registration once.
        val repo2 = newRepository("tv2.json", clock = { 500L })
        repo2.ensureSeeded()
        val autoRegisteredAccounts = mutableListOf<String>()
        val sync2 = FirebaseTellyportSync(
            context = context,
            repository = repo2,
            scope = this,
            onSyncedMullvadAccount = { account -> autoRegisteredAccounts += account },
            store = fakeStore,
            io = dispatcher,
            now = { 3_000L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync2.onAuthUserChanged(SyncUser("uid-1", "user@example.com"))
        assertTrue(sync2.syncNow())

        // Before opting in on Device 2: profile pulled without WireGuard servers, no Mullvad registration.
        assertEquals(emptyList<WireGuardServer>(), repo2.profiles.first().first { it.id == "nyc-wg" }.servers)
        assertTrue(autoRegisteredAccounts.isEmpty())

        // Opting in on Device 2 pulls WireGuard servers and triggers Mullvad auto-registration for Device 2's own keypair.
        assertTrue(sync2.setSyncVpnSecrets(true))
        assertEquals(listOf(wgServer), repo2.profiles.first().first { it.id == "nyc-wg" }.servers)
        assertEquals(listOf("1234567890123456"), autoRegisteredAccounts)

        // Turning off VPN secrets on Device 1 removes the remote secrets doc.
        assertTrue(sync1.setSyncVpnSecrets(false))
        assertNull(fakeStore.secretsDocs["uid-1"])
        assertEquals(1, fakeStore.deletedSecretsCount)
    }

    @Test
    fun emptyProfileList_syncsToOtherDevicesWithoutThrowing() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeStore = FakeCloudSyncStore()
        var clock1 = 1_000L

        val repo1 = newRepository("empty-tv1.json", clock = { clock1 })
        repo1.ensureSeeded()
        val sync1 = FirebaseTellyportSync(
            context = context,
            repository = repo1,
            scope = this,
            store = fakeStore,
            io = dispatcher,
            now = { clock1 },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync1.onAuthUserChanged(SyncUser("uid-empty", "user@example.com"))

        // Deleting every profile (leaving an empty list) must still serialize, push, and pull cleanly.
        clock1 = 2_000L
        for (existing in repo1.getProfilesSnapshot()) {
            repo1.deleteProfile(existing.id)
        }
        assertTrue(repo1.getProfilesSnapshot().isEmpty())
        assertTrue(sync1.syncNow())
        assertEquals(emptyList<RegionalProfile>(), fakeStore.settingsDocs["uid-empty"]!!.bundle.profiles)

        val encoded = CloudSyncSettingsBundle.encode(fakeStore.settingsDocs["uid-empty"]!!.bundle)
        assertEquals(emptyList<RegionalProfile>(), CloudSyncSettingsBundle.decode(encoded)?.profiles)

        val repo2 = newRepository("empty-tv2.json", clock = { 500L })
        repo2.ensureSeeded()
        assertTrue(repo2.getProfilesSnapshot().isNotEmpty())
        val sync2 = FirebaseTellyportSync(
            context = context,
            repository = repo2,
            scope = this,
            store = fakeStore,
            io = dispatcher,
            now = { 3_000L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync2.onAuthUserChanged(SyncUser("uid-empty", "user@example.com"))
        assertTrue(sync2.syncNow())
        assertEquals(emptyList<RegionalProfile>(), repo2.getProfilesSnapshot())
    }

    @Test
    fun failedMullvadAutoRegistration_retainsSyncedAccountOnLaterConfigUpload() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeStore = FakeCloudSyncStore()

        // Device 1 uploads Mullvad account + profile.
        val repo1 = newRepository("mullvad-tv1.json", clock = { 1_000L })
        val profile = RegionalProfile(
            id = "uk-wg",
            name = "London WG",
            regionCode = "GB",
            latitude = 51.5,
            longitude = -0.1,
            vpnBackend = VpnBackend.WIREGUARD
        )
        repo1.upsertProfile(profile)
        repo1.setMullvad(
            MullvadDevice(
                accountNumber = "1234567890123456",
                deviceId = "dev-tv1",
                deviceName = "TV One",
                privateKey = "TV1_PRIVATE_KEY",
                ipv4Address = "10.64.0.1/32"
            )
        )
        val sync1 = FirebaseTellyportSync(
            context = context,
            repository = repo1,
            scope = this,
            store = fakeStore,
            io = dispatcher,
            now = { 1_500L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync1.onAuthUserChanged(SyncUser("uid-mullvad", "user@example.com"))
        assertTrue(sync1.setSyncVpnSecrets(true))
        assertEquals("1234567890123456", fakeStore.secretsDocs["uid-mullvad"]!!.bundle.mullvadAccountNumber)

        // Device 2 opts in, pulls the Mullvad account, but auto-registration fails initially (e.g. 5-device limit).
        var clock2 = 2_000L
        var allowRegistration = false
        var registrationAttempts = 0
        val repo2 = newRepository("mullvad-tv2.json", clock = { clock2 })
        repo2.ensureSeeded()
        val sync2 = FirebaseTellyportSync(
            context = context,
            repository = repo2,
            scope = this,
            onSyncedMullvadAccount = { account ->
                registrationAttempts++
                if (!allowRegistration) {
                    throw IllegalStateException("Too many devices")
                }
                repo2.setMullvadFromSync(
                    MullvadDevice(
                        accountNumber = account,
                        deviceId = "dev-tv2",
                        deviceName = "TV Two",
                        privateKey = "TV2_PRIVATE_KEY",
                        ipv4Address = "10.64.0.2/32"
                    )
                )
            },
            store = fakeStore,
            io = dispatcher,
            now = { clock2 },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync2.onAuthUserChanged(SyncUser("uid-mullvad", "user@example.com"))
        assertTrue(sync2.setSyncVpnSecrets(true))
        assertEquals(1, registrationAttempts)
        assertNull(repo2.getMullvadSnapshot())
        assertEquals("1234567890123456", repo2.getStoreSnapshot().syncedMullvadAccountNumber)

        // Later, Device 2 imports a WireGuard config and pushes a newer secrets bundle;
        // the synced Mullvad account number must remain intact in Firestore.
        clock2 = 5_000L
        val addedServer = WireGuardServer("gb-lon-2", "[Interface]\nPrivateKey = WG_KEY_2")
        repo2.upsertProfile(repo2.getProfilesSnapshot().first { it.id == "uk-wg" }.copy(servers = listOf(addedServer)))
        assertTrue(sync2.syncNow())
        assertEquals(2, registrationAttempts)

        val updatedRemote = fakeStore.secretsDocs["uid-mullvad"]!!
        assertEquals("1234567890123456", updatedRemote.bundle.mullvadAccountNumber)
        assertEquals(listOf(addedServer), updatedRemote.bundle.wireGuardServersByProfileId["uk-wg"])

        // Once a slot frees up, a subsequent Sync now retries even when remote secrets are unchanged (NoChange).
        allowRegistration = true
        assertTrue(sync2.syncNow())
        assertEquals(3, registrationAttempts)
        assertEquals("dev-tv2", repo2.getMullvadSnapshot()?.deviceId)

        // Once registered locally, further syncs must not re-register.
        assertTrue(sync2.syncNow())
        assertEquals(3, registrationAttempts)
    }

    @Test
    fun remoteSecretsDeletion_propagatesToOtherDevicesWithoutReuploading() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeStore = FakeCloudSyncStore()
        var clock1 = 1_000L
        var clock2 = 1_500L

        val repo1 = newRepository("del-tv1.json", clock = { clock1 })
        val wgServer = WireGuardServer("gb-1", "[Interface]\nPrivateKey = WG_SECRET")
        repo1.upsertProfile(
            RegionalProfile(
                id = "uk-wg",
                name = "London",
                regionCode = "GB",
                latitude = 51.5,
                longitude = -0.1,
                vpnBackend = VpnBackend.WIREGUARD,
                servers = listOf(wgServer)
            )
        )
        val sync1 = FirebaseTellyportSync(
            context = context,
            repository = repo1,
            scope = this,
            store = fakeStore,
            io = dispatcher,
            now = { clock1 },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync1.onAuthUserChanged(SyncUser("uid-del", "user@example.com"))
        assertTrue(sync1.setSyncVpnSecrets(true))

        val repo2 = newRepository("del-tv2.json", clock = { clock2 })
        repo2.ensureSeeded()
        val sync2 = FirebaseTellyportSync(
            context = context,
            repository = repo2,
            scope = this,
            store = fakeStore,
            io = dispatcher,
            now = { clock2 },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync2.onAuthUserChanged(SyncUser("uid-del", "user@example.com"))
        assertTrue(sync2.setSyncVpnSecrets(true))
        assertEquals(listOf(wgServer), repo2.getProfilesSnapshot().first { it.id == "uk-wg" }.servers)

        // Device 1 turns off VPN secrets sync -> deletes cloud secrets and publishes deletion marker.
        clock1 = 3_000L
        assertTrue(sync1.setSyncVpnSecrets(false))
        assertNull(fakeStore.secretsDocs["uid-del"])

        // Even if Device 2 edits a setting offline with a newer timestamp, syncing must NOT recreate
        // the deleted cloud secrets document and must disable VPN secrets sync on Device 2.
        clock2 = 4_000L
        repo2.setVerifyEgressCountry(false)
        assertTrue(sync2.syncNow())
        assertNull(fakeStore.secretsDocs["uid-del"])
        assertFalse(repo2.getSyncVpnSecretsSnapshot())

        // Subsequent Sync now on Device 2 keeps cloud secrets deleted.
        assertTrue(sync2.syncNow())
        assertNull(fakeStore.secretsDocs["uid-del"])
    }

    @Test
    fun mullvadAccountSwitch_replacesLocalCredentialsAndNeverOverwritesCloudWithStaleAccount() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeStore = FakeCloudSyncStore()
        var clock1 = 1_000L
        var clock2 = 1_500L

        val repo1 = newRepository("switch-tv1.json", clock = { clock1 })
        val profile = RegionalProfile(
            id = "uk-wg",
            name = "London",
            regionCode = "GB",
            latitude = 51.5,
            longitude = -0.1,
            vpnBackend = VpnBackend.WIREGUARD
        )
        repo1.upsertProfile(profile)
        repo1.setMullvad(
            MullvadDevice("1111111111111111", "dev-1a", "TV1-A", "KEY1A", "10.64.0.1/32")
        )
        val sync1 = FirebaseTellyportSync(
            context = context,
            repository = repo1,
            scope = this,
            store = fakeStore,
            io = dispatcher,
            now = { clock1 },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync1.onAuthUserChanged(SyncUser("uid-switch", "user@example.com"))
        assertTrue(sync1.setSyncVpnSecrets(true))

        // Device 2 starts registered to Account A as well.
        val repo2 = newRepository("switch-tv2.json", clock = { clock2 })
        repo2.ensureSeeded()
        var allowSwitchRegistration = false
        val registeredAccounts = mutableListOf<String>()
        val sync2 = FirebaseTellyportSync(
            context = context,
            repository = repo2,
            scope = this,
            onSyncedMullvadAccount = { account ->
                registeredAccounts += account
                if (allowSwitchRegistration) {
                    repo2.setMullvadFromSync(
                        MullvadDevice(account, "dev-2b", "TV2-B", "KEY2B", "10.64.0.2/32")
                    )
                }
            },
            store = fakeStore,
            io = dispatcher,
            now = { clock2 },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync2.onAuthUserChanged(SyncUser("uid-switch", "user@example.com"))
        repo2.setMullvadFromSync(
            MullvadDevice("1111111111111111", "dev-2a", "TV2-A", "KEY2A", "10.64.0.9/32")
        )
        assertTrue(sync2.setSyncVpnSecrets(true))
        assertTrue(registeredAccounts.isEmpty())

        // Device 1 switches to Account B.
        clock1 = 3_000L
        repo1.setMullvad(
            MullvadDevice("2222222222222222", "dev-1b", "TV1-B", "KEY1B", "10.64.0.3/32")
        )
        assertTrue(sync1.syncNow())
        assertEquals("2222222222222222", fakeStore.secretsDocs["uid-switch"]!!.bundle.mullvadAccountNumber)

        // Device 2 pulls Account B while registration fails: local credentials stay on A temporarily,
        // but a subsequent WireGuard edit on Device 2 must keep exporting Account B (never stale A).
        clock2 = 4_000L
        assertTrue(sync2.syncNow())
        assertEquals(listOf("2222222222222222"), registeredAccounts)

        clock2 = 5_000L
        val server = WireGuardServer("gb-lon-3", "[Interface]\nPrivateKey = WG_KEY_3")
        repo2.upsertProfile(repo2.getProfilesSnapshot().first { it.id == "uk-wg" }.copy(servers = listOf(server)))
        assertTrue(sync2.syncNow())
        assertEquals("2222222222222222", fakeStore.secretsDocs["uid-switch"]!!.bundle.mullvadAccountNumber)

        // Once registration succeeds, Device 2 replaces its local Mullvad device with Account B.
        allowSwitchRegistration = true
        assertTrue(sync2.syncNow())
        assertEquals("2222222222222222", repo2.getMullvadSnapshot()?.accountNumber)
        assertEquals("dev-2b", repo2.getMullvadSnapshot()?.deviceId)
    }

    @Test
    fun remoteProfileDeletion_invokesDeactivationHookBeforeRemovingActiveProfile() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeStore = FakeCloudSyncStore()
        var clock1 = 1_000L

        val repo1 = newRepository("deact-tv1.json", clock = { clock1 })
        repo1.ensureSeeded()
        val sync1 = FirebaseTellyportSync(
            context = context,
            repository = repo1,
            scope = this,
            store = fakeStore,
            io = dispatcher,
            now = { clock1 },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync1.onAuthUserChanged(SyncUser("uid-deact", "user@example.com"))
        assertTrue(sync1.syncNow())

        // Device 2 has preset-london active.
        val repo2 = newRepository("deact-tv2.json", clock = { 500L })
        repo2.ensureSeeded()
        repo2.setActiveSession(
            ActiveVpnSession(
                profileId = "preset-london",
                vpnBackend = VpnBackend.MULLVAD,
                activatedAtEpochMs = 900L
            )
        )
        val removedBeforeApply = mutableListOf<Set<String>>()
        var sessionPresentDuringHook = false
        val sync2 = FirebaseTellyportSync(
            context = context,
            repository = repo2,
            scope = this,
            onBeforeRemovingProfiles = { removedIds ->
                removedBeforeApply += removedIds
                sessionPresentDuringHook = repo2.getActiveSessionSnapshot()?.profileId == "preset-london"
                repo2.clearActiveSession()
            },
            store = fakeStore,
            io = dispatcher,
            now = { 2_000L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync2.onAuthUserChanged(SyncUser("uid-deact", "user@example.com"))

        // Device 1 deletes preset-london and pushes.
        clock1 = 3_000L
        repo1.deleteProfile("preset-london")
        assertTrue(sync1.syncNow())

        // Device 2 pulls the deletion: hook runs BEFORE applyPulledSettings discards the profile.
        assertTrue(sync2.syncNow())
        assertEquals(listOf(setOf("preset-london")), removedBeforeApply)
        assertTrue(sessionPresentDuringHook)
        assertNull(repo2.getActiveSessionSnapshot())
        assertFalse(repo2.getProfilesSnapshot().any { it.id == "preset-london" })
    }

    @Test
    fun googleSignOut_preservesLocalMullvadAccountAcrossOfflineWireGuardEdit() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeStore = FakeCloudSyncStore()
        var clock = 1_000L

        val repo = newRepository("signout-tv1.json", clock = { clock })
        val profile = RegionalProfile(
            id = "uk-wg",
            name = "London",
            regionCode = "GB",
            latitude = 51.5,
            longitude = -0.1,
            vpnBackend = VpnBackend.WIREGUARD
        )
        repo.upsertProfile(profile)
        repo.setMullvad(
            MullvadDevice("1234567890123456", "dev-1", "TV1", "KEY1", "10.64.0.1/32")
        )
        val sync = FirebaseTellyportSync(
            context = context,
            repository = repo,
            scope = this,
            store = fakeStore,
            io = dispatcher,
            now = { clock },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync.onAuthUserChanged(SyncUser("uid-so", "user@example.com"))
        assertTrue(sync.setSyncVpnSecrets(true))
        assertEquals("1234567890123456", fakeStore.secretsDocs["uid-so"]!!.bundle.mullvadAccountNumber)

        // Simulate signing out of Google (clearing unregistered synced cache), editing a WireGuard
        // server while signed out, and signing back in: cloud Mullvad account must stay intact.
        repo.clearSyncedMullvadAccount()
        sync.onAuthUserChanged(null)

        clock = 3_000L
        val addedServer = WireGuardServer("gb-lon-new", "[Interface]\nPrivateKey = WG_NEW")
        repo.upsertProfile(repo.getProfilesSnapshot().first { it.id == "uk-wg" }.copy(servers = listOf(addedServer)))

        sync.onAuthUserChanged(SyncUser("uid-so", "user@example.com"))
        assertTrue(sync.syncNow())
        assertEquals("1234567890123456", fakeStore.secretsDocs["uid-so"]!!.bundle.mullvadAccountNumber)
        assertEquals(listOf(addedServer), fakeStore.secretsDocs["uid-so"]!!.bundle.wireGuardServersByProfileId["uk-wg"])
    }

    @Test
    fun setMullvadFromSyncIfMatching_rejectsSupersededAccountOrOptOut() = runTest {
        val repo = newRepository("cas-mullvad.json", clock = { 1_000L })
        repo.setSyncVpnSecrets(true)
        assertEquals(
            ProfileRepository.PullApplyResult.APPLIED,
            repo.applyPulledSecrets(
                CloudSyncSecretsBundle(mullvadAccountNumber = "2222222222222222"),
                updatedAtMillis = 2_000L,
                expectedUpdatedAtMillis = 0L
            )
        )

        // User manually signs in to Account C while Account B's background registration is in flight.
        val accountC = MullvadDevice("3333333333333333", "dev-c", "TV-C", "KEY-C", "10.64.0.3/32")
        repo.setMullvad(accountC)

        val staleAccountB = MullvadDevice("2222222222222222", "dev-b", "TV-B", "KEY-B", "10.64.0.2/32")
        assertFalse(repo.setMullvadFromSyncIfMatching(staleAccountB, expectedAccount = "2222222222222222"))
        assertEquals("dev-c", repo.getMullvadSnapshot()?.deviceId)
        assertEquals("3333333333333333", repo.getStoreSnapshot().syncedMullvadAccountNumber)

        // Turning off VPN secrets sync also rejects any late-arriving synced registration.
        repo.setSyncVpnSecrets(false)
        assertFalse(repo.setMullvadFromSyncIfMatching(accountC, expectedAccount = "3333333333333333"))
    }

    @Test
    fun importBackup_withNewWireGuardServers_advancesSecretsTimestamp() = runTest {
        var clock = 1_000L
        val repo = newRepository("import-servers.json", clock = { clock })
        repo.ensureSeeded()
        val beforeStamp = repo.getStoreSnapshot().secretsUpdatedAtMillis

        clock = 2_000L
        val wgServer = WireGuardServer("gb-1", "[Interface]\nPrivateKey = IMPORTED_KEY")
        val imported = RegionalProfile(
            id = "uk-wg",
            name = "London",
            regionCode = "GB",
            latitude = 51.5,
            longitude = -0.1,
            vpnBackend = VpnBackend.WIREGUARD,
            servers = listOf(wgServer)
        )
        repo.importBackup(ProfileBackup(profiles = listOf(imported)))
        assertTrue(repo.getStoreSnapshot().secretsUpdatedAtMillis > beforeStamp)
    }

    @Test
    fun pullSettings_skipsApplyWhenAuthChangesDuringTeardownHook() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeStore = FakeCloudSyncStore()
        var clock1 = 1_000L

        val repo1 = newRepository("authgen-tv1.json", clock = { clock1 })
        repo1.ensureSeeded()
        val sync1 = FirebaseTellyportSync(
            context = context,
            repository = repo1,
            scope = this,
            store = fakeStore,
            io = dispatcher,
            now = { clock1 },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync1.onAuthUserChanged(SyncUser("uid-authgen", "user@example.com"))
        clock1 = 2_000L
        repo1.deleteProfile("preset-london")
        assertTrue(sync1.syncNow())

        val repo2 = newRepository("authgen-tv2.json", clock = { 500L })
        repo2.ensureSeeded()
        lateinit var sync2: FirebaseTellyportSync
        sync2 = FirebaseTellyportSync(
            context = context,
            repository = repo2,
            scope = this,
            onBeforeRemovingProfiles = {
                // User signs out while profile teardown is suspending.
                sync2.onAuthUserChanged(null)
            },
            store = fakeStore,
            io = dispatcher,
            now = { 3_000L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync2.onAuthUserChanged(SyncUser("uid-authgen", "user@example.com"))

        assertFalse(sync2.syncNow())
        assertTrue(repo2.getProfilesSnapshot().any { it.id == "preset-london" })
    }

    @Test
    fun concurrentSecretsDeleteBetweenSettingsAndSecrets_doesNotRecreateCloudSecrets() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        var clock1 = 1_000L
        var clock2 = 1_500L

        val repo1 = newRepository("race-tv1.json", clock = { clock1 })
        val repo2 = newRepository("race-tv2.json", clock = { clock2 })
        val wgServer = WireGuardServer("gb-1", "[Interface]\nPrivateKey = SECRET_KEY")
        val profile = RegionalProfile(
            id = "uk-wg",
            name = "London",
            regionCode = "GB",
            latitude = 51.5,
            longitude = -0.1,
            vpnBackend = VpnBackend.WIREGUARD,
            servers = listOf(wgServer)
        )
        repo1.upsertProfile(profile)
        repo1.setMullvad(MullvadDevice("1234567890123456", "dev-1", "TV1", "PRIV1", "10.64.0.1/32"))

        var triggerConcurrentDelete = false
        lateinit var sync1: FirebaseTellyportSync
        val fakeStore = FakeCloudSyncStore(
            beforeReconcileSecrets = {
                if (triggerConcurrentDelete) {
                    triggerConcurrentDelete = false
                    clock1 = 3_000L
                    assertTrue(sync1.setSyncVpnSecrets(false))
                }
            }
        )
        sync1 = FirebaseTellyportSync(
            context = context,
            repository = repo1,
            scope = this,
            store = fakeStore,
            io = dispatcher,
            now = { clock1 },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync1.onAuthUserChanged(SyncUser("uid-race", "user@example.com"))
        assertTrue(sync1.setSyncVpnSecrets(true))
        assertNotNull(fakeStore.secretsDocs["uid-race"])

        // TV 2 pulls settings and secrets while secrets sync is enabled.
        val sync2 = FirebaseTellyportSync(
            context = context,
            repository = repo2,
            scope = this,
            store = fakeStore,
            io = dispatcher,
            now = { clock2 },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync2.onAuthUserChanged(SyncUser("uid-race", "user@example.com"))
        assertTrue(sync2.setSyncVpnSecrets(true))

        // TV 2 edits a WireGuard server locally, then starts syncing. Right after TV 2's settings
        // reconciliation finishes and before its secrets transaction runs, TV 1 turns off secrets sync.
        clock2 = 2_500L
        repo2.upsertProfile(
            repo2.getProfilesSnapshot().first { it.id == "uk-wg" }
                .copy(servers = listOf(wgServer, WireGuardServer("gb-2", "[Interface]\nPrivateKey = KEY2")))
        )
        triggerConcurrentDelete = true
        assertTrue(sync2.syncNow())

        // TV 2's secrets transaction sees the atomic deletion generation, refuses to recreate
        // tellyport_secrets, and turns off local VPN secrets sync.
        assertNull(fakeStore.secretsDocs["uid-race"])
        assertFalse(repo2.getSyncVpnSecretsSnapshot())
        assertTrue(repo2.getStoreSnapshot().secretsClearedAtMillis >= 3_000L)
    }

    @Test
    fun failedFirstUpload_retriesOnServerConfirmedMissingSnapshot() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeStore = FakeCloudSyncStore()
        var clock = 1_000L

        val repo = newRepository("offline-first.json", clock = { clock })
        val sync = FirebaseTellyportSync(
            context = context,
            repository = repo,
            scope = this,
            store = fakeStore,
            io = dispatcher,
            now = { clock },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync.onAuthUserChanged(SyncUser("uid-offline", "user@example.com"))
        testScheduler.advanceUntilIdle()
        assertNull(fakeStore.settingsDocs["uid-offline"])

        // User edits a profile while offline; initial upload fails and remote doc still does not exist.
        clock = 2_000L
        repo.upsertProfile(
            RegionalProfile(
                id = "offline-uk",
                name = "Offline UK",
                regionCode = "GB",
                latitude = 51.5,
                longitude = -0.1,
                vpnBackend = VpnBackend.UNCONFIGURED
            )
        )
        fakeStore.failNextSettingsReconcile = true
        assertFalse(sync.syncNow())
        assertEquals(SyncStatus.Failed, sync.status.value)
        assertNull(fakeStore.settingsDocs["uid-offline"])

        // Cached snapshots are ignored while offline.
        fakeStore.notifySettingsSnapshot("uid-offline", hasPendingWrites = false, isFromCache = true)
        testScheduler.advanceUntilIdle()
        assertNull(fakeStore.settingsDocs["uid-offline"])

        // When connectivity returns, Firestore emits a server-confirmed nonexistent-document snapshot,
        // which must trigger reconciliation and upload the pending profile.
        clock = 3_000L
        fakeStore.notifySettingsSnapshot("uid-offline", hasPendingWrites = false, isFromCache = false)
        testScheduler.advanceUntilIdle()
        val uploaded = fakeStore.settingsDocs["uid-offline"]
        assertNotNull(uploaded)
        assertTrue(uploaded!!.bundle.profiles.any { it.id == "offline-uk" })
        assertTrue(sync.status.value is SyncStatus.Synced)
    }

    @Test
    fun start_staysDormantWhenWebClientIdMissing() = runTest {
        val repo = newRepository("dormant.json")
        val context: Context = ApplicationProvider.getApplicationContext()
        var authTouched = false
        val sync = FirebaseTellyportSync(
            context = context,
            repository = repo,
            scope = backgroundScope,
            store = FakeCloudSyncStore(),
            io = StandardTestDispatcher(testScheduler),
            firebaseAvailable = { true },
            webClientId = { null },
            auth = {
                authTouched = true
                error("auth must not be accessed when sync is dormant")
            }
        )
        assertFalse(sync.available)
        sync.start()
        assertFalse(authTouched)
    }
}
