package tv.tellyport.data

import android.content.Context
import androidx.datastore.core.DataStoreFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
        val secretsObservers = mutableMapOf<String, MutableList<() -> Unit>>()
        val reconcileSettingsCount = kotlinx.coroutines.flow.MutableStateFlow(0)
        var failNextSettingsReconcile: Boolean = false
        var failNextDelete: Boolean = false
        var deletedSecretsCount = 0

        private fun remoteClearedAt(uid: String): Long = maxOf(
            settingsDocs[uid]?.bundle?.normalized()?.secretsClearedAtMillis ?: 0L,
            topLevelClearedAt[uid] ?: 0L
        )

        override suspend fun reconcileSettings(
            uid: String,
            local: CloudSyncSettingsBundle,
            localUpdatedAtMillis: Long,
            nowMillis: Long,
            localFieldUpdatedAt: Map<String, Long>,
            remotePreviouslyExisted: Boolean
        ): SyncDecision<CloudSyncSettingsBundle> {
            reconcileSettingsCount.value += 1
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
                nowMillis = nowMillis,
                localFieldUpdatedAt = localFieldUpdatedAt,
                remotePreviouslyExisted = remotePreviouslyExisted && uid !in settingsDocs && uid !in topLevelClearedAt
            )
            when (decision) {
                is SyncDecision.Push -> {
                    settingsDocs[uid] = CloudDocument(decision.bundle, decision.updatedAtMillis, decision.fieldUpdatedAt)
                    topLevelClearedAt[uid] = decision.bundle.secretsClearedAtMillis
                }
                is SyncDecision.Merge -> {
                    settingsDocs[uid] = CloudDocument(decision.bundle, decision.updatedAtMillis, decision.fieldUpdatedAt)
                    topLevelClearedAt[uid] = decision.bundle.secretsClearedAtMillis
                }
                is SyncDecision.Pull -> if (decision.bundle.secretsClearedAtMillis > remoteCleared) {
                    settingsDocs[uid] = CloudDocument(decision.bundle, decision.updatedAtMillis, decision.fieldUpdatedAt)
                    topLevelClearedAt[uid] = decision.bundle.secretsClearedAtMillis
                }
                SyncDecision.NoChange, SyncDecision.RemoteDeleted -> Unit
            }
            settingsDocs[uid]?.bundle?.let {
                if (it.secretsClearedAtMillis > remoteCleared && it.secretsEnabledAtMillis <= it.secretsClearedAtMillis) {
                    secretsDocs.remove(uid)
                }
            }
            return decision
        }

        override suspend fun reconcileSecrets(
            uid: String,
            local: CloudSyncSecretsBundle,
            localUpdatedAtMillis: Long,
            expectedSecretsClearedAtMillis: Long,
            nowMillis: Long,
            localFieldUpdatedAt: Map<String, Long>,
            remotePreviouslyExisted: Boolean
        ): SecretsReconcileResult {
            beforeReconcileSecrets?.invoke()
            if (remotePreviouslyExisted && uid !in settingsDocs && uid !in topLevelClearedAt) {
                return SecretsReconcileResult.Decision(SyncDecision.RemoteDeleted)
            }
            val cleared = remoteClearedAt(uid)
            if (cleared > expectedSecretsClearedAtMillis) {
                return SecretsReconcileResult.Cleared(cleared)
            }
            val decision = CloudSyncReconciler.reconcileSecrets(
                local = local,
                localUpdatedAtMillis = localUpdatedAtMillis,
                remote = secretsDocs[uid],
                nowMillis = nowMillis,
                localFieldUpdatedAt = localFieldUpdatedAt
            )
            when (decision) {
                is SyncDecision.Push -> secretsDocs[uid] = CloudDocument(decision.bundle, decision.updatedAtMillis, decision.fieldUpdatedAt)
                is SyncDecision.Merge -> secretsDocs[uid] = CloudDocument(decision.bundle, decision.updatedAtMillis, decision.fieldUpdatedAt)
                SyncDecision.NoChange, SyncDecision.RemoteDeleted, is SyncDecision.Pull -> Unit
            }
            return SecretsReconcileResult.Decision(decision)
        }

        override suspend fun deleteSecrets(uid: String, clearedAtMillis: Long): Long {
            deletedSecretsCount++
            val enabled = settingsDocs[uid]?.bundle?.secretsEnabledAtMillis ?: 0L
            if (failNextDelete) {
                failNextDelete = false
                throw java.io.IOException("Simulated offline network")
            }
            val effectiveCleared = maxOf(remoteClearedAt(uid) + 1L, enabled + 1L, clearedAtMillis)
            topLevelClearedAt[uid] = effectiveCleared
            settingsDocs[uid]?.let { existing ->
                settingsDocs[uid] = existing.copy(
                    bundle = existing.bundle.copy(secretsClearedAtMillis = effectiveCleared)
                )
            }
            secretsDocs.remove(uid)
            return effectiveCleared
        }

        var failNextAccountDelete: Boolean = false
        var deletedAccountDataCount = 0
        var beforeDeleteAccountData: (suspend (String) -> Unit)? = null

        override suspend fun deleteAccountData(uid: String) {
            beforeDeleteAccountData?.invoke(uid)
            deletedAccountDataCount += 1
            if (failNextAccountDelete) {
                failNextAccountDelete = false
                throw java.io.IOException("Simulated offline network")
            }
            settingsDocs.remove(uid)
            secretsDocs.remove(uid)
            topLevelClearedAt.remove(uid)
        }

        override fun observeSettings(uid: String, onRemoteChange: () -> Unit): () -> Unit {
            val list = settingsObservers.getOrPut(uid) { mutableListOf() }
            list += onRemoteChange
            return { list.remove(onRemoteChange) }
        }

        override fun observeSecrets(uid: String, onRemoteChange: () -> Unit): () -> Unit {
            val list = secretsObservers.getOrPut(uid) { mutableListOf() }
            list += onRemoteChange
            return { list.remove(onRemoteChange) }
        }

        fun notifySettingsSnapshot(uid: String, hasPendingWrites: Boolean = false, isFromCache: Boolean = false) {
            if (FirestoreCloudSyncStore.shouldNotifySnapshot(hasPendingWrites, isFromCache)) {
                settingsObservers[uid]?.toList()?.forEach { it() }
            }
        }

        fun notifySecretsSnapshot(uid: String, hasPendingWrites: Boolean = false, isFromCache: Boolean = false) {
            if (FirestoreCloudSyncStore.shouldNotifySnapshot(hasPendingWrites, isFromCache)) {
                secretsObservers[uid]?.toList()?.forEach { it() }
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
            closeIncompatibleAppsOnSwitch = true,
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
        assertTrue(decoded.closeIncompatibleAppsOnSwitch)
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
            CloudSyncReconciler.reconcileSettings(
                local = defaults,
                localUpdatedAtMillis = 0L,
                remote = null,
                nowMillis = 500L
            )
        )

        val custom = defaults.copy(verifyEgressCountry = false)
        val pulled = CloudSyncReconciler.reconcileSettings(
            local = defaults,
            localUpdatedAtMillis = 100L,
            remote = CloudDocument(custom, 200L),
            nowMillis = 300L
        )
        assertTrue(pulled is SyncDecision.Pull)
        assertEquals(200L, (pulled as SyncDecision.Pull).updatedAtMillis)

        val pushed = CloudSyncReconciler.reconcileSettings(
            local = custom,
            localUpdatedAtMillis = 250L,
            remote = CloudDocument(defaults, 200L),
            nowMillis = 300L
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
    fun endToEndTwoDevices_syncsProfilesByDefaultAndSecretsOnceTheAccountOptsIn() = runTest {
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

        // Device 2: fresh install signs in -> pulls profiles, attaches WG servers, triggers Mullvad registration once.
        val repo2 = newRepository("tv2.json", clock = { 500L })
        repo2.ensureSeeded()
        val autoRegisteredAccounts = mutableListOf<String>()
        val sync2 = FirebaseTellyportSync(
            context = context,
            repository = repo2,
            scope = this,
            onSyncedMullvadAccount = { account ->
                autoRegisteredAccounts += account
                null
            },
            store = fakeStore,
            io = dispatcher,
            now = { 3_000L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync2.onAuthUserChanged(SyncUser("uid-1", "user@example.com"))
        assertTrue(sync2.syncNow())

        // Device 1's answer holds for Device 2: it pulls WireGuard servers and registers its own Mullvad keypair.
        assertTrue(repo2.getSyncVpnSecretsSnapshot())
        assertEquals(listOf(wgServer), repo2.profiles.first().first { it.id == "nyc-wg" }.servers)
        assertEquals(setOf("1234567890123456"), autoRegisteredAccounts.toSet())

        // Turning off VPN secrets on Device 1 removes the remote secrets doc.
        assertTrue(sync1.setSyncVpnSecrets(false))
        assertNull(fakeStore.secretsDocs["uid-1"])
        assertEquals(1, fakeStore.deletedSecretsCount)
    }

    @Test
    fun optingInOnTheNewDevice_reportsVpnSetupStillMissingUntilTheOtherSyncs() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeStore = FakeCloudSyncStore()
        fun syncFor(repository: ProfileRepository) = FirebaseTellyportSync(
            context = context,
            repository = repository,
            scope = this,
            store = fakeStore,
            io = dispatcher,
            now = { 2_000L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        val wgServer = WireGuardServer("us-nyc-1", "[Interface]\nPrivateKey = WG_PRIVATE_KEY")
        val repo1 = newRepository("tv1.json")
        repo1.importBackup(
            ProfileBackup(profiles = listOf(
                RegionalProfile(
                    id = "nyc-wg",
                    name = "New York WG",
                    regionCode = "US",
                    latitude = 40.71,
                    longitude = -74.0,
                    vpnBackend = VpnBackend.WIREGUARD,
                    servers = listOf(wgServer)
                )
            ))
        )
        val sync1 = syncFor(repo1)
        sync1.onAuthUserChanged(SyncUser("uid-1", "user@example.com"))
        assertTrue(sync1.syncNow())
        assertNull(VpnSyncGap.of(repo1.getStoreSnapshot()))

        val repo2 = newRepository("phone.json")
        repo2.ensureSeeded()
        val sync2 = syncFor(repo2)
        sync2.onAuthUserChanged(SyncUser("uid-1", "user@example.com"))
        assertTrue(sync2.syncNow())
        assertEquals(VpnSyncGap.TURN_ON_HERE, VpnSyncGap.of(repo2.getStoreSnapshot()))
        assertTrue(sync2.setSyncVpnSecrets(true))
        assertEquals(VpnSyncGap.OTHER_DEVICE, VpnSyncGap.of(repo2.getStoreSnapshot()))

        // The other device needs only to sync, not its own switch.
        assertTrue(sync1.syncNow())
        assertTrue(sync2.syncNow())
        assertNull(VpnSyncGap.of(repo2.getStoreSnapshot()))
    }

    @Test
    fun vpnSyncGap_ignoresAMullvadAccountThatArrivedButIsNotRegisteredYet() {
        val store = ProfileStore(
            initialized = true,
            profiles = listOf(
                RegionalProfile(
                    id = "uk",
                    name = "London",
                    regionCode = "GB",
                    latitude = 51.5,
                    longitude = -0.1,
                    vpnBackend = VpnBackend.MULLVAD
                )
            )
        )
        assertEquals(VpnSyncGap.TURN_ON_HERE, VpnSyncGap.of(store))
        val optedIn = store.copy(syncVpnSecrets = true)
        assertEquals(VpnSyncGap.OTHER_DEVICE, VpnSyncGap.of(optedIn))
        assertNull(VpnSyncGap.of(optedIn.copy(syncedMullvadAccountNumber = "1234567890123456")))
    }

    private fun kotlinx.coroutines.test.TestScope.syncFor(
        repository: ProfileRepository,
        store: CloudSyncStore,
        now: () -> Long = { 2_000L }
    ) = FirebaseTellyportSync(
        context = ApplicationProvider.getApplicationContext(),
        repository = repository,
        scope = this,
        store = store,
        io = StandardTestDispatcher(testScheduler),
        now = now,
        firebaseAvailable = { true },
        webClientId = { "test-web-client" }
    )

    @Test
    fun answeringYesOnOneDevice_syncsVpnSignInsOnEveryDevice_andNoTurnsThemAllOff() = runTest {
        val user = SyncUser("uid-1", "user@example.com")
        val cloud = FakeCloudSyncStore()
        val nord = NordVpnAccount("NORD_KEY", listOf(7L))
        val repo1 = newRepository("tv1.json")
        repo1.ensureSeeded()
        repo1.setVerifyEgressCountry(false)
        repo1.setNordVpn(nord)
        val sync1 = syncFor(repo1, cloud)
        sync1.onAuthUserChanged(user)
        assertTrue(sync1.syncNow())
        assertFalse(repo1.getStoreSnapshot().vpnSyncAnswered)
        assertNull(cloud.secretsDocs["uid-1"])
        assertFalse(CloudSyncSettingsBundle.encode(cloud.settingsDocs["uid-1"]!!.bundle).contains("NORD_KEY"))

        assertTrue(sync1.setSyncVpnSecrets(true))
        val repo2 = newRepository("phone.json")
        repo2.ensureSeeded()
        val sync2 = syncFor(repo2, cloud)
        sync2.onAuthUserChanged(user)
        assertTrue(sync2.syncNow())
        assertTrue(repo2.getStoreSnapshot().vpnSyncAnswered)
        assertTrue(repo2.getSyncVpnSecretsSnapshot())
        assertEquals(nord, repo2.getNordVpnSnapshot())

        // Off anywhere is off everywhere, with the device's own sign-in kept.
        assertTrue(sync2.setSyncVpnSecrets(false))
        assertTrue(sync1.syncNow())
        assertFalse(repo1.getSyncVpnSecretsSnapshot())
        assertNull(cloud.secretsDocs["uid-1"])
        assertEquals(nord, repo1.getNordVpnSnapshot())

        // And back on again.
        assertTrue(sync1.setSyncVpnSecrets(true))
        assertTrue(sync2.syncNow())
        assertTrue(repo2.getSyncVpnSecretsSnapshot())
        assertEquals(nord, cloud.secretsDocs["uid-1"]!!.bundle.nordVpn)
    }

    @Test
    fun turningOffWhileOffline_removesTheCloudCopyAtTheNextSync() = runTest {
        val cloud = FakeCloudSyncStore()
        val repo = newRepository()
        repo.ensureSeeded()
        repo.setNordVpn(NordVpnAccount("NORD_KEY"))
        val sync = syncFor(repo, cloud)
        sync.onAuthUserChanged(SyncUser("uid-1", null))
        assertTrue(sync.setSyncVpnSecrets(true))
        assertNotNull(cloud.secretsDocs["uid-1"])

        cloud.failNextDelete = true
        assertFalse(sync.setSyncVpnSecrets(false))
        assertNotNull(cloud.secretsDocs["uid-1"])
        assertTrue(sync.syncNow())
        assertNull(cloud.secretsDocs["uid-1"])
        assertFalse(repo.getSyncVpnSecretsSnapshot())
    }

    @Test
    fun aDeviceThatTurnedSyncOnBeforeItWasAccountWide_turnsItOnForTheOthers() {
        val store = ProfileStore(initialized = true, syncVpnSecrets = true, secretsClearedAtMillis = 500L)
        val bundle = CloudSyncSettingsBundle.fromStore(store)
        assertTrue(bundle.secretsEnabledAtMillis > bundle.secretsClearedAtMillis)
        assertTrue(ProfileStore().withVpnSyncAnswer(bundle.secretsEnabledAtMillis, 500L).syncVpnSecrets)
    }

    @Test
    fun signingOutOfNordVpnOnOneDevice_removesItFromTheCloudButNotFromOthers() = runTest {
        val user = SyncUser("uid-1", null)
        val cloud = FakeCloudSyncStore()
        val nord = NordVpnAccount("NORD_KEY")
        var clock = 1_000L
        val repo1 = newRepository("tv1.json", clock = { clock })
        repo1.ensureSeeded()
        repo1.setNordVpn(nord)
        val sync1 = syncFor(repo1, cloud)
        sync1.onAuthUserChanged(user)
        assertTrue(sync1.setSyncVpnSecrets(true))
        val repo2 = newRepository("tv2.json", clock = { clock })
        repo2.ensureSeeded()
        val sync2 = syncFor(repo2, cloud)
        sync2.onAuthUserChanged(user)
        assertTrue(sync2.syncNow())

        clock = 5_000L
        repo1.setNordVpn(null)
        assertTrue(sync1.syncNow())
        assertTrue(sync2.syncNow())
        assertTrue(sync1.syncNow())
        assertNull(cloud.secretsDocs["uid-1"]!!.bundle.nordVpn)
        assertNull(repo1.getNordVpnSnapshot())
        assertEquals(nord, repo2.getNordVpnSnapshot())
    }

    @Test
    fun aNordVpnSignInFromBeforeItSynced_isUploadedNotErased() = runTest {
        val user = SyncUser("uid-1", null)
        val nord = NordVpnAccount("NORD_KEY")
        val server = WireGuardServer("a", "[Interface]")
        val file = tempFolder.newFile("old.json")
        val ds = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(SupervisorJob()),
            produceFile = { file }
        )
        val profile = ProfilePresets.defaultProfiles().first().copy(vpnBackend = VpnBackend.WIREGUARD, servers = listOf(server))
        ds.updateData {
            ProfileStore(
                initialized = true,
                profiles = listOf(profile),
                nordVpn = nord,
                syncVpnSecrets = true,
                secretsUpdatedAtMillis = 100L,
                secretsFieldUpdatedAt = mapOf(CloudSyncSecretsBundle.wireGuardFieldKey(profile.id) to 100L)
            )
        }
        val repo = ProfileRepository(ds, clock = { 1_000L })
        val cloud = FakeCloudSyncStore()
        repo.upsertProfile(profile.copy(servers = listOf(server.copy(name = "b"))))
        val sync = syncFor(repo, cloud)
        sync.onAuthUserChanged(user)
        assertTrue(sync.syncNow())
        assertTrue(sync.syncNow())
        assertEquals(nord, cloud.secretsDocs["uid-1"]!!.bundle.nordVpn)
        assertEquals(nord, repo.getNordVpnSnapshot())
    }

    @Test
    fun signingOutOfGoogle_forgetsTheAccountsAnswer() = runTest {
        val repo = newRepository()
        repo.setNordVpn(NordVpnAccount("NORD_KEY"))
        repo.setSyncVpnSecrets(false)
        assertTrue(repo.getStoreSnapshot().vpnSyncAnswered)
        repo.forgetSyncAccount()
        assertFalse(repo.getStoreSnapshot().vpnSyncAnswered)
        assertNotNull(repo.getNordVpnSnapshot())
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
                    return@FirebaseTellyportSync tv.tellyport.vpn.MullvadSignInError.TOO_MANY_DEVICES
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
                null
            },
            store = fakeStore,
            io = dispatcher,
            now = { clock2 },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync2.onAuthUserChanged(SyncUser("uid-mullvad", "user@example.com"), triggerInitialSync = false)
        assertTrue(sync2.setSyncVpnSecrets(true))
        assertEquals(1, registrationAttempts)
        assertNull(repo2.getMullvadSnapshot())
        assertEquals("1234567890123456", repo2.getStoreSnapshot().syncedMullvadAccountNumber)
        assertEquals("1234567890123456", repo2.getStoreSnapshot().mullvadAutoRegisterFailedAccount)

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
        assertNull(repo2.getStoreSnapshot().mullvadAutoRegisterFailedAccount)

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
                    null
                } else {
                    tv.tellyport.vpn.MullvadSignInError.UNAVAILABLE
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
        repo.forgetSyncAccount()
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
    fun importBackup_putsBackItsFriends_keepsTheOthers_andMarksThemToSync() = runTest {
        var clock = 1_000L
        val repo = newRepository("import-friends.json", clock = { clock })
        repo.ensureSeeded()
        val sam = Friend(id = "sam", name = "Sam", place = "Sydney")
        val priya = Friend(id = "priya", name = "Priya")
        repo.saveFriend(sam.copy(place = "Boston"))
        repo.saveFriend(priya)
        val profiles = repo.getProfilesSnapshot()
        val before = repo.getStoreSnapshot()

        clock = 2_000L
        repo.importBackup(ProfileBackup(profiles = profiles, friends = listOf(sam)))
        val restored = repo.getStoreSnapshot()
        assertEquals(setOf(sam, priya), restored.friends.toSet())
        assertEquals(2_000L, restored.settingsFieldUpdatedAt[CloudSyncSettingsBundle.friendFieldKey("sam")])
        assertEquals(before.settingsFieldUpdatedAt[CloudSyncSettingsBundle.friendFieldKey("priya")], restored.settingsFieldUpdatedAt[CloudSyncSettingsBundle.friendFieldKey("priya")])

        // A backup from before Friends takes none away.
        repo.importBackup(ProfileBackup(profiles = profiles))
        assertEquals(setOf(sam, priya), repo.getStoreSnapshot().friends.toSet())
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
        val fakeStore = FakeCloudSyncStore()
        var clock = 1_000L

        val repo = newRepository("offline-first.json", clock = { clock })
        val sync = FirebaseTellyportSync(
            context = context,
            repository = repo,
            scope = this,
            store = fakeStore,
            io = kotlinx.coroutines.Dispatchers.IO,
            now = { clock },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync.onAuthUserChanged(SyncUser("uid-offline", "user@example.com"))
        fakeStore.reconcileSettingsCount.first { it >= 1 }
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
        assertNull(fakeStore.settingsDocs["uid-offline"])

        // When connectivity returns, Firestore emits a server-confirmed nonexistent-document snapshot,
        // which must trigger reconciliation and upload the pending profile.
        clock = 3_000L
        fakeStore.notifySettingsSnapshot("uid-offline", hasPendingWrites = false, isFromCache = false)
        sync.status.first { it is SyncStatus.Synced }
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

    @Test
    fun secondDeviceChangingPreferenceBeforeSignInStillPullsFirstDeviceProfiles() = runTest {
        var now = 1_000L
        val store = FakeCloudSyncStore()
        val firstRepo = newRepository("first_device.json") { now }
        val customProfile = ProfilePresets.defaultProfiles().first().copy(
            id = "custom-jp",
            name = "Tokyo",
            mappedPackages = listOf("com.example.jp")
        )
        firstRepo.upsertProfile(customProfile)
        val firstSync = FirebaseTellyportSync(
            context = ApplicationProvider.getApplicationContext(),
            repository = firstRepo,
            scope = backgroundScope,
            store = store,
            io = StandardTestDispatcher(testScheduler),
            now = { now },
            firebaseAvailable = { true },
            webClientId = { "web-client-id" }
        )
        assertTrue(firstSync.syncForUid("uid-two-tvs"))

        // Second device toggles a preference later (t=2000) before signing in.
        now = 2_000L
        val secondRepo = newRepository("second_device.json") { now }
        secondRepo.setOpenAppsOnTap(false)
        val secondSync = FirebaseTellyportSync(
            context = ApplicationProvider.getApplicationContext(),
            repository = secondRepo,
            scope = backgroundScope,
            store = store,
            io = StandardTestDispatcher(testScheduler),
            now = { now },
            firebaseAvailable = { true },
            webClientId = { "web-client-id" }
        )
        assertTrue(secondSync.syncForUid("uid-two-tvs"))

        val secondSnapshot = secondRepo.getStoreSnapshot()
        assertTrue(secondSnapshot.profiles.any { it.id == "custom-jp" })
        assertFalse(secondSnapshot.openAppsOnTap)

        val remote = store.settingsDocs["uid-two-tvs"]!!
        assertTrue(remote.bundle.profiles.any { it.id == "custom-jp" })
        assertFalse(remote.bundle.openAppsOnTap)
    }

    @Test
    fun reconcileSecrets_mergesWireGuardPerProfileIdAndPreservesMullvadAccount() {
        val ukServer = listOf(WireGuardServer("UK 1", "[Interface]\nPrivateKey=uk"))
        val usServer = listOf(WireGuardServer("US 1", "[Interface]\nPrivateKey=us"))
        val remote = CloudDocument(
            bundle = CloudSyncSecretsBundle(
                wireGuardServersByProfileId = mapOf("uk" to ukServer),
                mullvadAccountNumber = "1234567890123456"
            ),
            updatedAtMillis = 1_000L,
            fieldUpdatedAt = mapOf(
                CloudSyncSecretsBundle.KEY_MULLVAD_ACCOUNT to 1_000L,
                CloudSyncSecretsBundle.wireGuardFieldKey("uk") to 1_000L
            )
        )
        val local = CloudSyncSecretsBundle(
            wireGuardServersByProfileId = mapOf("us" to usServer),
            mullvadAccountNumber = null
        )

        val decision = CloudSyncReconciler.reconcileSecrets(
            local = local,
            localUpdatedAtMillis = 2_000L,
            remote = remote,
            nowMillis = 2_500L,
            localFieldUpdatedAt = mapOf(CloudSyncSecretsBundle.wireGuardFieldKey("us") to 2_000L)
        )

        assertTrue(decision is SyncDecision.Merge)
        val merged = decision as SyncDecision.Merge
        assertEquals("1234567890123456", merged.bundle.mullvadAccountNumber)
        assertEquals(mapOf("uk" to ukServer, "us" to usServer), merged.bundle.wireGuardServersByProfileId)
    }

    @Test
    fun reconcileSecrets_honorsRemoteServerDeletionOnEqualPositiveTimestampTie() {
        val ukServer = listOf(WireGuardServer("UK 1", "[Interface]\nPrivateKey=uk"))
        val ukKey = CloudSyncSecretsBundle.wireGuardFieldKey("uk")
        val remote = CloudDocument(
            bundle = CloudSyncSecretsBundle(wireGuardServersByProfileId = emptyMap()),
            updatedAtMillis = 500L,
            fieldUpdatedAt = mapOf(ukKey to 500L)
        )
        val local = CloudSyncSecretsBundle(wireGuardServersByProfileId = mapOf("uk" to ukServer))

        val decision = CloudSyncReconciler.reconcileSecrets(
            local = local,
            localUpdatedAtMillis = 500L,
            remote = remote,
            nowMillis = 600L,
            localFieldUpdatedAt = mapOf(ukKey to 500L)
        )

        assertTrue(decision is SyncDecision.Pull)
        val pulled = decision as SyncDecision.Pull
        assertTrue(pulled.bundle.wireGuardServersByProfileId.isEmpty())
    }

    @Test
    fun fieldUpdatedAt_roundTripsInsideBothCloudPayloads() {
        val settingsStamps = mapOf("profiles" to 100L, "openAppsOnTap" to 200L)
        val settingsEncoded = CloudSyncSettingsBundle.encode(
            CloudSyncSettingsBundle(profiles = ProfilePresets.defaultProfiles(), fieldUpdatedAt = settingsStamps)
        )
        assertEquals(settingsStamps, CloudSyncSettingsBundle.decode(settingsEncoded)?.fieldUpdatedAt)

        val secretsStamps = mapOf(
            CloudSyncSecretsBundle.KEY_MULLVAD_ACCOUNT to 300L,
            CloudSyncSecretsBundle.wireGuardFieldKey("uk") to 400L
        )
        val secretsEncoded = CloudSyncSecretsBundle.encode(
            CloudSyncSecretsBundle(mullvadAccountNumber = "1234567890123456", fieldUpdatedAt = secretsStamps)
        )
        assertEquals(secretsStamps, CloudSyncSecretsBundle.decode(secretsEncoded)?.fieldUpdatedAt)
    }

    @Test
    fun knownSettingKeys_matchesAllSyncedBundleFields() {
        val descriptor = CloudSyncSettingsBundle.serializer().descriptor
        val serializedFields = (0 until descriptor.elementsCount)
            .map { descriptor.getElementName(it) }
            .toSet()
        // Friends and serverRatings have a timestamp per entry, and friend checks merge by time instead.
        val metadataFields = setOf("formatVersion", "secretsClearedAtMillis", "secretsEnabledAtMillis", "fieldUpdatedAt", "friends", "friendChecks", "serverRatings")
        assertEquals(serializedFields - metadataFields, CloudSyncSettingsBundle.KNOWN_SETTING_KEYS)
    }

    @Test
    fun reconcileSettings_preservesNonDefaultValueForEveryKnownSettingKey() {
        val defaults = CloudSyncSettingsBundle.fromStore(ProfileStore(initialized = false))
        val customProfiles = listOf(
            RegionalProfile(
                id = "custom-nz",
                name = "Auckland",
                regionCode = "NZ",
                latitude = -36.85,
                longitude = 174.76,
                vpnBackend = VpnBackend.MULLVAD
            )
        )
        val nonDefaults = CloudSyncSettingsBundle(
            profiles = customProfiles,
            autoDisconnectSettings = AutoDisconnectSettings(
                enabled = true,
                gracePeriodSeconds = 120,
                whenAppCloses = true
            ),
            verifyEgressCountry = false,
            blockOnFailedCountryCheck = false,
            skipReputationPolicy = IpSkipPolicy.YELLOW_AND_RED,
            skipStreamingPolicy = IpSkipPolicy.OFF,
            useLocalConnectionInRightCountry = false,
            closeIncompatibleAppsOnSwitch = true,
            requestLocationAfterConnect = false,
            setTimeZoneWithShizuku = true,
            openAppsOnTap = false,
            statusFields = setOf(StatusField.NAME, StatusField.SUBURB),
            showExitCountry = true,
            showIpReputation = false,
            showIpStreaming = false,
            showSpeedQuality = false,
            useIpv6 = true,
            checkForUpdates = false,
            serverRatings = mapOf("vpn:MULLVAD:us-bos-wg-101" to ServerRating.GOOD)
        )

        // Every known key (plus per-entry rating key) must be detected by both configuredFields and changedFields.
        val expectedKeys = CloudSyncSettingsBundle.KNOWN_SETTING_KEYS +
            CloudSyncSettingsBundle.serverRatingFieldKey("vpn:MULLVAD:us-bos-wg-101")
        assertEquals(expectedKeys, CloudSyncSettingsBundle.configuredFields(nonDefaults))
        assertEquals(expectedKeys, CloudSyncSettingsBundle.changedFields(defaults, nonDefaults))

        // Split half the non-default keys on local and half on remote, then merge.
        val local = defaults.copy(
            profiles = nonDefaults.profiles,
            verifyEgressCountry = nonDefaults.verifyEgressCountry,
            skipReputationPolicy = nonDefaults.skipReputationPolicy,
            useLocalConnectionInRightCountry = nonDefaults.useLocalConnectionInRightCountry,
            requestLocationAfterConnect = nonDefaults.requestLocationAfterConnect,
            statusFields = nonDefaults.statusFields,
            showExitCountry = nonDefaults.showExitCountry,
            showIpReputation = nonDefaults.showIpReputation
        )
        val remote = CloudDocument(
            bundle = defaults.copy(
                autoDisconnectSettings = nonDefaults.autoDisconnectSettings,
                blockOnFailedCountryCheck = nonDefaults.blockOnFailedCountryCheck,
                skipStreamingPolicy = nonDefaults.skipStreamingPolicy,
                closeIncompatibleAppsOnSwitch = nonDefaults.closeIncompatibleAppsOnSwitch,
                setTimeZoneWithShizuku = nonDefaults.setTimeZoneWithShizuku,
                openAppsOnTap = nonDefaults.openAppsOnTap,
                showIpStreaming = nonDefaults.showIpStreaming,
                showSpeedQuality = nonDefaults.showSpeedQuality,
                useIpv6 = nonDefaults.useIpv6,
                checkForUpdates = nonDefaults.checkForUpdates,
                serverRatings = nonDefaults.serverRatings
            ),
            updatedAtMillis = 200L,
            fieldUpdatedAt = mapOf(
                "autoDisconnectSettings" to 200L,
                "blockOnFailedCountryCheck" to 200L,
                "skipStreamingPolicy" to 200L,
                "closeIncompatibleAppsOnSwitch" to 200L,
                "setTimeZoneWithShizuku" to 200L,
                "openAppsOnTap" to 200L,
                "showIpStreaming" to 200L,
                "showSpeedQuality" to 200L,
                "useIpv6" to 200L,
                "checkForUpdates" to 200L,
                CloudSyncSettingsBundle.serverRatingFieldKey("vpn:MULLVAD:us-bos-wg-101") to 200L
            )
        )
        val decision = CloudSyncReconciler.reconcileSettings(
            local = local,
            localUpdatedAtMillis = 200L,
            remote = remote,
            nowMillis = 300L,
            localFieldUpdatedAt = mapOf(
                "profiles" to 200L,
                "verifyEgressCountry" to 200L,
                "skipReputationPolicy" to 200L,
                "useLocalConnectionInRightCountry" to 200L,
                "requestLocationAfterConnect" to 200L,
                "statusFields" to 200L,
                "showExitCountry" to 200L,
                "showIpReputation" to 200L
            )
        )
        assertTrue(decision is SyncDecision.Merge)
        val merged = (decision as SyncDecision.Merge).bundle
        assertTrue(CloudSyncSettingsBundle.sameContent(nonDefaults, merged))
        assertEquals(expectedKeys, decision.fieldUpdatedAt.keys)
    }

    @Test
    fun reconcile_retainsExplicitTimestampsForWinningDefaultsAndDeletions() {
        val defaults = CloudSyncSettingsBundle.fromStore(ProfileStore(initialized = false))

        // Local explicitly reset checkForUpdates back to true (default) at t=200;
        // remote edited verifyEgressCountry=false at t=100 and never stamped checkForUpdates.
        val remoteSettings = CloudDocument(
            bundle = defaults.copy(verifyEgressCountry = false),
            updatedAtMillis = 100L,
            fieldUpdatedAt = mapOf("verifyEgressCountry" to 100L)
        )
        val settingsMerge = CloudSyncReconciler.reconcileSettings(
            local = defaults,
            localUpdatedAtMillis = 200L,
            remote = remoteSettings,
            nowMillis = 300L,
            localFieldUpdatedAt = mapOf("checkForUpdates" to 200L)
        )
        assertTrue(settingsMerge is SyncDecision.Merge)
        val mergedSettings = settingsMerge as SyncDecision.Merge
        assertEquals(200L, mergedSettings.fieldUpdatedAt["checkForUpdates"])
        assertEquals(100L, mergedSettings.fieldUpdatedAt["verifyEgressCountry"])

        // An offline device with checkForUpdates=false stamped 150 must NOT overwrite the newer reset.
        val offlineDecision = CloudSyncReconciler.reconcileSettings(
            local = defaults.copy(checkForUpdates = false),
            localUpdatedAtMillis = 150L,
            remote = CloudDocument(mergedSettings.bundle, mergedSettings.updatedAtMillis, mergedSettings.fieldUpdatedAt),
            nowMillis = 350L,
            localFieldUpdatedAt = mapOf("checkForUpdates" to 150L)
        )
        assertTrue(offlineDecision is SyncDecision.Pull)
        assertTrue((offlineDecision as SyncDecision.Pull).bundle.checkForUpdates)

        // Secrets: local explicitly deleted UK WireGuard and signed out of Mullvad at t=200;
        // remote edited US WireGuard at t=100 without stamps for UK or Mullvad.
        val usServer = listOf(WireGuardServer("US 1", "[Interface]\nPrivateKey=us"))
        val ukKey = CloudSyncSecretsBundle.wireGuardFieldKey("uk")
        val usKey = CloudSyncSecretsBundle.wireGuardFieldKey("us")
        val secretsMerge = CloudSyncReconciler.reconcileSecrets(
            local = CloudSyncSecretsBundle(),
            localUpdatedAtMillis = 200L,
            remote = CloudDocument(
                bundle = CloudSyncSecretsBundle(wireGuardServersByProfileId = mapOf("us" to usServer)),
                updatedAtMillis = 100L,
                fieldUpdatedAt = mapOf(usKey to 100L)
            ),
            nowMillis = 300L,
            localFieldUpdatedAt = mapOf(
                ukKey to 200L,
                CloudSyncSecretsBundle.KEY_MULLVAD_ACCOUNT to 200L
            )
        )
        assertTrue(secretsMerge is SyncDecision.Merge)
        val mergedSecrets = secretsMerge as SyncDecision.Merge
        assertEquals(200L, mergedSecrets.fieldUpdatedAt[ukKey])
        assertEquals(200L, mergedSecrets.fieldUpdatedAt[CloudSyncSecretsBundle.KEY_MULLVAD_ACCOUNT])
        assertEquals(100L, mergedSecrets.fieldUpdatedAt[usKey])
    }

    @Test
    fun legacySecondDeviceWithDefaultProfiles_preservesCloudProfilesOnSignIn() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeStore = FakeCloudSyncStore()

        val tokyoProfile = ProfilePresets.defaultProfiles().first().copy(
            id = "custom-jp",
            name = "Tokyo",
            mappedPackages = listOf("com.example.jp")
        )
        val defaults = CloudSyncSettingsBundle.fromStore(ProfileStore(initialized = false))
        fakeStore.settingsDocs["uid-legacy-2nd"] = CloudDocument(
            bundle = defaults.copy(profiles = listOf(tokyoProfile)),
            updatedAtMillis = 100L,
            fieldUpdatedAt = mapOf("profiles" to 100L)
        )

        // Case 1: Second device had default profiles, changed one preference on the old version at t=200,
        // upgraded, and signed in directly. Cloud's Tokyo profile must win over untouched default profiles.
        val legacyFile1 = tempFolder.newFile("legacy-second-direct.json")
        val legacyStore = ProfileStore(
            initialized = true,
            profiles = ProfilePresets.defaultProfiles(),
            openAppsOnTap = false,
            settingsUpdatedAtMillis = 200L,
            settingsFieldUpdatedAt = emptyMap()
        )
        legacyFile1.writeText(kotlinx.serialization.json.Json.encodeToString(ProfileStore.serializer(), legacyStore))
        val repo1 = ProfileRepository(
            DataStoreFactory.create(
                serializer = ProfileStoreSerializer,
                scope = CoroutineScope(SupervisorJob()),
                produceFile = { legacyFile1 }
            ),
            clock = { 300L }
        )
        val sync1 = FirebaseTellyportSync(
            context = context,
            repository = repo1,
            scope = backgroundScope,
            store = fakeStore,
            io = dispatcher,
            now = { 300L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        assertTrue(sync1.syncForUid("uid-legacy-2nd"))
        assertEquals(listOf("custom-jp"), repo1.getProfilesSnapshot().map { it.id })
        assertFalse(repo1.getStoreSnapshot().openAppsOnTap)
        assertEquals(listOf("custom-jp"), fakeStore.settingsDocs["uid-legacy-2nd"]!!.bundle.profiles.map { it.id })

        // Case 2: Same legacy second device edits another preference AFTER upgrading at t=300 before signing in.
        // Untouched default profiles must STILL remain unstamped so cloud's Tokyo profile wins.
        fakeStore.settingsDocs["uid-legacy-2nd-edit"] = CloudDocument(
            bundle = defaults.copy(profiles = listOf(tokyoProfile)),
            updatedAtMillis = 100L,
            fieldUpdatedAt = mapOf("profiles" to 100L)
        )
        val legacyFile2 = tempFolder.newFile("legacy-second-edit.json")
        legacyFile2.writeText(kotlinx.serialization.json.Json.encodeToString(ProfileStore.serializer(), legacyStore))
        val repo2 = ProfileRepository(
            DataStoreFactory.create(
                serializer = ProfileStoreSerializer,
                scope = CoroutineScope(SupervisorJob()),
                produceFile = { legacyFile2 }
            ),
            clock = { 300L }
        )
        repo2.setCheckForUpdates(false)
        val sync2 = FirebaseTellyportSync(
            context = context,
            repository = repo2,
            scope = backgroundScope,
            store = fakeStore,
            io = dispatcher,
            now = { 300L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        assertTrue(sync2.syncForUid("uid-legacy-2nd-edit"))
        assertEquals(listOf("custom-jp"), repo2.getProfilesSnapshot().map { it.id })
        assertFalse(repo2.getStoreSnapshot().openAppsOnTap)
        assertFalse(repo2.getStoreSnapshot().checkForUpdates)
        assertEquals(listOf("custom-jp"), fakeStore.settingsDocs["uid-legacy-2nd-edit"]!!.bundle.profiles.map { it.id })
    }

    @Test
    fun wireGuardServerRatingsStayLocalAndPruneOnProfileEditOrDelete() = runTest {
        val repo = newRepository("wg-ratings-privacy.json", clock = { 1_000L })
        val wg1 = WireGuardServer("my-home-wg-1", "[Interface]\nPrivateKey = KEY1")
        val wg2 = WireGuardServer("my-home-wg-2", "[Interface]\nPrivateKey = KEY2")
        val profile = RegionalProfile(
            id = "uk-wg",
            name = "London",
            regionCode = "GB",
            latitude = 51.5,
            longitude = -0.1,
            vpnBackend = VpnBackend.WIREGUARD,
            servers = listOf(wg1, wg2)
        )
        repo.upsertProfile(profile)

        val wg1Key = serverRatingKey(VpnBackend.WIREGUARD, profile.id, wg1.name)
        val wg2Key = serverRatingKey(VpnBackend.WIREGUARD, profile.id, wg2.name)
        val mullvadKey = serverRatingKey(VpnBackend.MULLVAD, "ignored", "us-bos-wg-101")
        repo.setServerRating(wg1Key, ServerRating.BAD)
        repo.setServerRating(wg2Key, ServerRating.GOOD)
        repo.setServerRating(mullvadKey, ServerRating.GOOD)

        // Ordinary cloud sync bundle must exclude WireGuard server names while keeping public relay ratings.
        val bundle = CloudSyncSettingsBundle.fromStore(repo.getStoreSnapshot())
        assertEquals(mapOf(mullvadKey to ServerRating.GOOD), bundle.serverRatings)

        // Applying a remote bundle preserves local WireGuard ratings alongside remote public ratings.
        val nordKey = serverRatingKey(VpnBackend.NORDVPN, "ignored", "uk1234.nordvpn.com")
        val remoteBundle = bundle.copy(serverRatings = mapOf(nordKey to ServerRating.BAD))
        val applyResult = repo.applyPulledSettings(
            bundle = remoteBundle,
            updatedAtMillis = 2_000L,
            expectedUpdatedAtMillis = repo.getStoreSnapshot().settingsUpdatedAtMillis
        )
        assertEquals(ProfileRepository.PullApplyResult.APPLIED, applyResult)
        assertEquals(
            mapOf(
                wg1Key to ServerRating.BAD,
                wg2Key to ServerRating.GOOD,
                nordKey to ServerRating.BAD
            ),
            repo.getServerRatingsSnapshot()
        )

        // Removing a WireGuard server prunes its rating while keeping surviving servers and public ratings.
        repo.upsertProfile(profile.copy(servers = listOf(wg2)))
        assertEquals(
            mapOf(wg2Key to ServerRating.GOOD, nordKey to ServerRating.BAD),
            repo.getServerRatingsSnapshot()
        )

        // Deleting the profile prunes its remaining WireGuard ratings while keeping public ratings.
        repo.deleteProfile(profile.id)
        assertEquals(mapOf(nordKey to ServerRating.BAD), repo.getServerRatingsSnapshot())
    }

    @Test
    fun wireGuardServerRatingsSyncViaSecretsBundleBetweenDevices() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeStore = FakeCloudSyncStore()
        var clock1 = 1_000L
        var clock2 = 1_500L

        val repo1 = newRepository("wg-ratings-sync-1.json", clock = { clock1 })
        val repo2 = newRepository("wg-ratings-sync-2.json", clock = { clock2 })
        val wg1 = WireGuardServer("my-home-wg-1", "[Interface]\nPrivateKey = KEY1")
        val wg2 = WireGuardServer("my-home-wg-2", "[Interface]\nPrivateKey = KEY2")
        val profile = RegionalProfile(
            id = "uk-wg",
            name = "London",
            regionCode = "GB",
            latitude = 51.5,
            longitude = -0.1,
            vpnBackend = VpnBackend.WIREGUARD,
            servers = listOf(wg1, wg2)
        )
        repo1.upsertProfile(profile)
        val wg1Key = serverRatingKey(VpnBackend.WIREGUARD, profile.id, wg1.name)
        val mullvadKey = serverRatingKey(VpnBackend.MULLVAD, "ignored", "us-bos-wg-101")
        clock1 = 1_100L
        repo1.setServerRating(wg1Key, ServerRating.BAD)
        repo1.setServerRating(mullvadKey, ServerRating.GOOD)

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
        sync1.onAuthUserChanged(SyncUser("uid-wgratings", "user@example.com"))
        assertTrue(sync1.setSyncVpnSecrets(true))

        // Settings doc carries only Mullvad/NordVPN ratings; secrets doc carries WireGuard ratings.
        assertEquals(mapOf(mullvadKey to ServerRating.GOOD), fakeStore.settingsDocs["uid-wgratings"]!!.bundle.serverRatings)
        assertEquals(mapOf(wg1Key to ServerRating.BAD), fakeStore.secretsDocs["uid-wgratings"]!!.bundle.wireGuardServerRatings)

        // Second device enables VPN secrets sync and receives both Mullvad and WireGuard ratings.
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
        sync2.onAuthUserChanged(SyncUser("uid-wgratings", "user@example.com"))
        assertTrue(sync2.setSyncVpnSecrets(true))
        assertEquals(
            mapOf(mullvadKey to ServerRating.GOOD, wg1Key to ServerRating.BAD),
            repo2.getServerRatingsSnapshot()
        )

        // Device 2 flips the WireGuard rating to GOOD and syncs back to Device 1.
        clock2 = 2_000L
        repo2.setServerRating(wg1Key, ServerRating.GOOD)
        assertTrue(sync2.syncNow())
        clock1 = 2_500L
        assertTrue(sync1.syncNow())
        assertEquals(
            mapOf(mullvadKey to ServerRating.GOOD, wg1Key to ServerRating.GOOD),
            repo1.getServerRatingsSnapshot()
        )
    }

    @Test
    fun backupExportAndImportRestoresPublicRatingsAndPreservesLocalWireGuardRatings() = runTest {
        val repo = newRepository("backup-ratings.json", clock = { 1_000L })
        val wg = WireGuardServer("private-home-wg", "[Interface]\nPrivateKey = KEY1")
        val profile = RegionalProfile(
            id = "uk-wg",
            name = "London",
            regionCode = "GB",
            latitude = 51.5,
            longitude = -0.1,
            vpnBackend = VpnBackend.WIREGUARD,
            servers = listOf(wg)
        )
        repo.upsertProfile(profile)
        val wgKey = serverRatingKey(VpnBackend.WIREGUARD, profile.id, wg.name)
        val mullvadKey = serverRatingKey(VpnBackend.MULLVAD, "ignored", "us-bos-wg-101")
        val nordKey = serverRatingKey(VpnBackend.NORDVPN, "ignored", "uk1234.nordvpn.com")
        repo.setServerRating(wgKey, ServerRating.BAD)
        repo.setServerRating(mullvadKey, ServerRating.GOOD)

        val exported = ProfileBackupCodec.exportJson(
            profiles = repo.getProfilesSnapshot(),
            autoDisconnectSettings = repo.getAutoDisconnectSettingsSnapshot(),
            friends = repo.getStoreSnapshot().friends,
            serverRatings = repo.getServerRatingsSnapshot()
        )
        val parsed = ProfileBackupCodec.parseBackupJson(exported)
        // Secret-free backup exports public Mullvad/NordVPN ratings and excludes WireGuard names.
        assertEquals(mapOf(mullvadKey to ServerRating.GOOD), parsed.serverRatings)

        // Restoring a backup with an additional NordVPN rating keeps local WireGuard ratings intact.
        repo.importBackup(parsed.copy(serverRatings = mapOf(mullvadKey to ServerRating.GOOD, nordKey to ServerRating.BAD)))
        assertEquals(
            mapOf(wgKey to ServerRating.BAD, mullvadKey to ServerRating.GOOD, nordKey to ServerRating.BAD),
            repo.getServerRatingsSnapshot()
        )
    }

    @Test
    fun concurrentServerRatingsOnDifferentServersArePreservedAndClearsStick() {
        val m1 = serverRatingKey(VpnBackend.MULLVAD, "ignored", "us-bos-wg-101")
        val m2 = serverRatingKey(VpnBackend.MULLVAD, "ignored", "us-bos-wg-102")
        val remoteSettings = CloudDocument(
            bundle = CloudSyncSettingsBundle(profiles = emptyList(), serverRatings = mapOf(m1 to ServerRating.BAD)),
            updatedAtMillis = 100L,
            fieldUpdatedAt = mapOf(CloudSyncSettingsBundle.serverRatingFieldKey(m1) to 100L)
        )
        val localSettings = CloudSyncSettingsBundle(profiles = emptyList(), serverRatings = mapOf(m2 to ServerRating.BAD))
        val settingsDecision = CloudSyncReconciler.reconcileSettings(
            local = localSettings,
            localUpdatedAtMillis = 200L,
            remote = remoteSettings,
            nowMillis = 250L,
            localFieldUpdatedAt = mapOf(CloudSyncSettingsBundle.serverRatingFieldKey(m2) to 200L)
        ) as SyncDecision.Merge
        assertEquals(mapOf(m1 to ServerRating.BAD, m2 to ServerRating.BAD), settingsDecision.bundle.serverRatings)

        // Clearing m1 on local at t=300 must not be resurrected by remote's older t=100 entry.
        val clearedSettingsDecision = CloudSyncReconciler.reconcileSettings(
            local = CloudSyncSettingsBundle(profiles = emptyList(), serverRatings = mapOf(m2 to ServerRating.BAD)),
            localUpdatedAtMillis = 300L,
            remote = remoteSettings,
            nowMillis = 350L,
            localFieldUpdatedAt = mapOf(
                CloudSyncSettingsBundle.serverRatingFieldKey(m1) to 300L,
                CloudSyncSettingsBundle.serverRatingFieldKey(m2) to 200L
            )
        ) as SyncDecision.Push
        assertEquals(mapOf(m2 to ServerRating.BAD), clearedSettingsDecision.bundle.serverRatings)

        val wg1 = serverRatingKey(VpnBackend.WIREGUARD, "uk-wg", "one")
        val wg2 = serverRatingKey(VpnBackend.WIREGUARD, "uk-wg", "two")
        val remoteSecrets = CloudDocument(
            bundle = CloudSyncSecretsBundle(wireGuardServerRatings = mapOf(wg1 to ServerRating.BAD)),
            updatedAtMillis = 100L,
            fieldUpdatedAt = mapOf(CloudSyncSecretsBundle.wireGuardRatingFieldKey(wg1) to 100L)
        )
        val localSecrets = CloudSyncSecretsBundle(wireGuardServerRatings = mapOf(wg2 to ServerRating.BAD))
        val secretsDecision = CloudSyncReconciler.reconcileSecrets(
            local = localSecrets,
            localUpdatedAtMillis = 200L,
            remote = remoteSecrets,
            nowMillis = 250L,
            localFieldUpdatedAt = mapOf(CloudSyncSecretsBundle.wireGuardRatingFieldKey(wg2) to 200L)
        ) as SyncDecision.Merge
        assertEquals(mapOf(wg1 to ServerRating.BAD, wg2 to ServerRating.BAD), secretsDecision.bundle.wireGuardServerRatings)

        // Clearing wg1 on local at t=300 must not be resurrected by remote's older t=100 entry.
        val clearedSecretsDecision = CloudSyncReconciler.reconcileSecrets(
            local = CloudSyncSecretsBundle(wireGuardServerRatings = mapOf(wg2 to ServerRating.BAD)),
            localUpdatedAtMillis = 300L,
            remote = remoteSecrets,
            nowMillis = 350L,
            localFieldUpdatedAt = mapOf(
                CloudSyncSecretsBundle.wireGuardRatingFieldKey(wg1) to 300L,
                CloudSyncSecretsBundle.wireGuardRatingFieldKey(wg2) to 200L
            )
        ) as SyncDecision.Push
        assertEquals(mapOf(wg2 to ServerRating.BAD), clearedSecretsDecision.bundle.wireGuardServerRatings)
    }

    @Test
    fun decodePreservesLegacyServerRatingsTimestampThroughReconciliation() {
        val m1 = serverRatingKey(VpnBackend.MULLVAD, "ignored", "us-bos-wg-101")
        // Serialized payload as written by the previous version with a single legacy "serverRatings" timestamp.
        val legacyJson = """
            {
              "formatVersion": 1,
              "profiles": [],
              "serverRatings": { "$m1": "BAD" },
              "fieldUpdatedAt": { "profiles": 100, "serverRatings": 500 }
            }
        """.trimIndent()
        val decoded = CloudSyncSettingsBundle.decode(legacyJson)
        assertNotNull(decoded)
        assertEquals(500L, decoded!!.fieldUpdatedAt?.get(CloudSyncSettingsBundle.serverRatingFieldKey(m1)))

        val remote = CloudDocument(
            bundle = decoded,
            updatedAtMillis = 500L
        )
        val local = CloudSyncSettingsBundle(
            profiles = emptyList(),
            serverRatings = mapOf(m1 to ServerRating.GOOD)
        )
        val decision = CloudSyncReconciler.reconcileSettings(
            local = local,
            localUpdatedAtMillis = 200L,
            remote = remote,
            nowMillis = 600L,
            localFieldUpdatedAt = mapOf(CloudSyncSettingsBundle.serverRatingFieldKey(m1) to 200L)
        ) as SyncDecision.Pull
        assertEquals(mapOf(m1 to ServerRating.BAD), decision.bundle.serverRatings)

        // Legacy cleared payload: newer "serverRatings" timestamp with empty map must clear older local BAD rating.
        val legacyClearedJson = """
            {
              "formatVersion": 1,
              "profiles": [],
              "serverRatings": {},
              "fieldUpdatedAt": { "profiles": 100, "serverRatings": 300 }
            }
        """.trimIndent()
        val decodedCleared = CloudSyncSettingsBundle.decode(legacyClearedJson)
        assertNotNull(decodedCleared)
        val clearedDecision = CloudSyncReconciler.reconcileSettings(
            local = CloudSyncSettingsBundle(profiles = emptyList(), serverRatings = mapOf(m1 to ServerRating.BAD)),
            localUpdatedAtMillis = 150L,
            remote = CloudDocument(bundle = decodedCleared!!, updatedAtMillis = 300L),
            nowMillis = 400L,
            localFieldUpdatedAt = mapOf(CloudSyncSettingsBundle.serverRatingFieldKey(m1) to 150L)
        )
        val (mergedCleared, clearedStamps) = when (clearedDecision) {
            is SyncDecision.Pull -> clearedDecision.bundle to clearedDecision.fieldUpdatedAt
            is SyncDecision.Merge -> clearedDecision.bundle to clearedDecision.fieldUpdatedAt
            else -> error("Expected Pull or Merge, got $clearedDecision")
        }
        assertEquals(emptyMap<String, ServerRating>(), mergedCleared.serverRatings)
        assertEquals(300L, clearedStamps[CloudSyncSettingsBundle.LEGACY_SERVER_RATINGS_KEY])

        // Even after another device rewrites the cloud doc with an unrelated change, a third device
        // reconnecting with an older rating for another server still respects the 300L watermark.
        val m2 = serverRatingKey(VpnBackend.MULLVAD, "ignored", "us-bos-wg-202")
        val thirdDeviceDecision = CloudSyncReconciler.reconcileSettings(
            local = CloudSyncSettingsBundle(profiles = emptyList(), serverRatings = mapOf(m2 to ServerRating.BAD)),
            localUpdatedAtMillis = 100L,
            remote = CloudDocument(bundle = mergedCleared, updatedAtMillis = 400L, fieldUpdatedAt = clearedStamps),
            nowMillis = 500L,
            localFieldUpdatedAt = mapOf(CloudSyncSettingsBundle.serverRatingFieldKey(m2) to 100L)
        )
        val thirdMerged = when (thirdDeviceDecision) {
            is SyncDecision.Pull -> thirdDeviceDecision.bundle
            is SyncDecision.Merge -> thirdDeviceDecision.bundle
            else -> error("Expected Pull or Merge, got $thirdDeviceDecision")
        }
        assertEquals(emptyMap<String, ServerRating>(), thirdMerged.serverRatings)
    }

    @Test
    fun mullvadPermanentDeviceLimit_doesNotRetryAutomaticallyOnBackgroundSyncs() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fakeStore = FakeCloudSyncStore()

        val repo1 = newRepository("limit-tv1.json", clock = { 1_000L })
        repo1.ensureSeeded()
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
            io = kotlinx.coroutines.Dispatchers.IO,
            now = { 1_500L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync1.onAuthUserChanged(SyncUser("uid-limit", "user@example.com"), triggerInitialSync = false)
        assertTrue(sync1.setSyncVpnSecrets(true))

        var clock2 = 2_000L
        var attempts = 0
        var allowRegistration = false
        val repo2 = newRepository("limit-phone.json", clock = { clock2 })
        repo2.ensureSeeded()
        fun makeSync() = FirebaseTellyportSync(
            context = context,
            repository = repo2,
            scope = this,
            onSyncedMullvadAccount = { account ->
                attempts++
                if (!allowRegistration) {
                    return@FirebaseTellyportSync tv.tellyport.vpn.MullvadSignInError.TOO_MANY_DEVICES
                }
                repo2.setMullvadFromSync(
                    MullvadDevice(
                        accountNumber = account,
                        deviceId = "dev-phone",
                        deviceName = "Pixel",
                        privateKey = "PHONE_PRIVATE_KEY",
                        ipv4Address = "10.64.0.2/32"
                    )
                )
                null
            },
            store = fakeStore,
            io = kotlinx.coroutines.Dispatchers.IO,
            now = { clock2 },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )

        val sync2 = makeSync()
        val beforeInitial = fakeStore.reconcileSettingsCount.value
        sync2.onAuthUserChanged(SyncUser("uid-limit", "user@example.com"))
        fakeStore.reconcileSettingsCount.first { it >= beforeInitial + 1 }
        assertTrue(sync2.syncInBackground())
        assertEquals(1, attempts)
        assertEquals("1234567890123456", repo2.getStoreSnapshot().mullvadAutoRegisterFailedAccount)

        // Paired Firestore reconnect snapshots and background syncs must not retry a permanent failure.
        clock2 = 10_000L
        val beforeSnapshots = fakeStore.reconcileSettingsCount.value
        fakeStore.notifySettingsSnapshot("uid-limit")
        fakeStore.notifySecretsSnapshot("uid-limit")
        fakeStore.reconcileSettingsCount.first { it >= beforeSnapshots + 2 }
        assertTrue(sync2.syncInBackground())
        assertEquals(1, attempts)

        // Even much later (past any transient cooldown) and after a local preference change, background sync stays quiet.
        clock2 = 1_000_000L
        repo2.setVerifyEgressCountry(false)
        assertTrue(sync2.syncInBackground())
        assertEquals(1, attempts)

        // Simulating a cold app restart (new FirebaseTellyportSync against persisted repo2) must still not retry.
        clock2 = 2_000_000L
        val restartedSync = makeSync()
        val beforeRestart = fakeStore.reconcileSettingsCount.value
        restartedSync.onAuthUserChanged(SyncUser("uid-limit", "user@example.com"))
        fakeStore.reconcileSettingsCount.first { it >= beforeRestart + 1 }
        assertTrue(restartedSync.syncInBackground())
        assertEquals(1, attempts)

        // Explicit Sync now DOES retry; if the limit is still hit, it stays suppressed for future background syncs.
        clock2 = 2_100_000L
        assertTrue(restartedSync.syncNow())
        assertEquals(2, attempts)
        val beforePostExplicitSnapshot = fakeStore.reconcileSettingsCount.value
        fakeStore.notifySecretsSnapshot("uid-limit")
        fakeStore.reconcileSettingsCount.first { it >= beforePostExplicitSnapshot + 1 }
        assertTrue(restartedSync.syncInBackground())
        assertEquals(2, attempts)

        // Once the user frees a device slot and taps Sync now, registration succeeds and clears the remembered failure.
        allowRegistration = true
        clock2 = 2_200_000L
        assertTrue(restartedSync.syncNow())
        assertEquals(3, attempts)
        assertEquals("dev-phone", repo2.getMullvadSnapshot()?.deviceId)
        assertNull(repo2.getStoreSnapshot().mullvadAutoRegisterFailedAccount)
    }

    @Test
    fun mullvadPermanentFailure_retriesWhenSyncedAccountChangesOrSyncReenabled() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fakeStore = FakeCloudSyncStore()

        var clock1 = 1_000L
        val repo1 = newRepository("inv-tv1.json", clock = { clock1 })
        repo1.ensureSeeded()
        repo1.setMullvad(
            MullvadDevice("1111111111111111", "dev-1a", "TV1-A", "KEY1A", "10.64.0.1/32")
        )
        val sync1 = FirebaseTellyportSync(
            context = context,
            repository = repo1,
            scope = this,
            store = fakeStore,
            io = kotlinx.coroutines.Dispatchers.IO,
            now = { clock1 },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync1.onAuthUserChanged(SyncUser("uid-inv", "user@example.com"), triggerInitialSync = false)
        assertTrue(sync1.setSyncVpnSecrets(true))

        var clock2 = 2_000L
        val attemptedAccounts = mutableListOf<String>()
        val repo2 = newRepository("inv-phone.json", clock = { clock2 })
        repo2.ensureSeeded()
        val sync2 = FirebaseTellyportSync(
            context = context,
            repository = repo2,
            scope = this,
            onSyncedMullvadAccount = { account ->
                attemptedAccounts += account
                if (account == "1111111111111111") {
                    tv.tellyport.vpn.MullvadSignInError.INVALID_ACCOUNT
                } else {
                    repo2.setMullvadFromSync(
                        MullvadDevice(account, "dev-2b", "Phone-B", "KEY2B", "10.64.0.2/32")
                    )
                    null
                }
            },
            store = fakeStore,
            io = kotlinx.coroutines.Dispatchers.IO,
            now = { clock2 },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        val beforeInitial = fakeStore.reconcileSettingsCount.value
        sync2.onAuthUserChanged(SyncUser("uid-inv", "user@example.com"))
        fakeStore.reconcileSettingsCount.first { it >= beforeInitial + 1 }
        assertTrue(sync2.syncInBackground())
        assertEquals(listOf("1111111111111111"), attemptedAccounts)
        assertEquals("1111111111111111", repo2.getStoreSnapshot().mullvadAutoRegisterFailedAccount)

        // Background sync does not retry the invalid account.
        clock2 = 100_000L
        val beforeBg = fakeStore.reconcileSettingsCount.value
        fakeStore.notifySecretsSnapshot("uid-inv")
        fakeStore.reconcileSettingsCount.first { it >= beforeBg + 1 }
        assertTrue(sync2.syncInBackground())
        assertEquals(listOf("1111111111111111"), attemptedAccounts)

        // Switching to a different Mullvad account on Device 1 clears suppression and auto-registers automatically.
        clock1 = 200_000L
        repo1.setMullvad(
            MullvadDevice("2222222222222222", "dev-1b", "TV1-B", "KEY1B", "10.64.0.3/32")
        )
        assertTrue(sync1.syncNow())

        clock2 = 201_000L
        val beforeSwitch = fakeStore.reconcileSettingsCount.value
        fakeStore.notifySecretsSnapshot("uid-inv")
        fakeStore.reconcileSettingsCount.first { it >= beforeSwitch + 1 }
        assertTrue(sync2.syncInBackground())
        assertEquals(listOf("1111111111111111", "2222222222222222"), attemptedAccounts)
        assertEquals("2222222222222222", repo2.getMullvadSnapshot()?.accountNumber)
        assertNull(repo2.getStoreSnapshot().mullvadAutoRegisterFailedAccount)

        // Turning VPN sign-in sync off or forgetting the Google sync account also clears any remembered failure.
        repo2.setMullvad(null)
        repo2.applyPulledSecrets(
            CloudSyncSecretsBundle(mullvadAccountNumber = "1111111111111111"),
            updatedAtMillis = 250_000L,
            expectedUpdatedAtMillis = repo2.getStoreSnapshot().secretsUpdatedAtMillis
        )
        repo2.recordMullvadAutoRegisterFailedAccount("1111111111111111")
        assertEquals("1111111111111111", repo2.getStoreSnapshot().mullvadAutoRegisterFailedAccount)
        repo2.setSyncVpnSecrets(false)
        assertNull(repo2.getStoreSnapshot().mullvadAutoRegisterFailedAccount)

        repo2.setSyncVpnSecrets(true)
        repo2.applyPulledSecrets(
            CloudSyncSecretsBundle(mullvadAccountNumber = "1111111111111111"),
            updatedAtMillis = 260_000L,
            expectedUpdatedAtMillis = repo2.getStoreSnapshot().secretsUpdatedAtMillis
        )
        repo2.recordMullvadAutoRegisterFailedAccount("1111111111111111")
        assertEquals("1111111111111111", repo2.getStoreSnapshot().mullvadAutoRegisterFailedAccount)
        repo2.forgetSyncAccount()
        assertNull(repo2.getStoreSnapshot().mullvadAutoRegisterFailedAccount)
    }

    @Test
    fun mullvadTransientFailure_throttlesBurstRetriesAndRetriesAfterCooldown() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fakeStore = FakeCloudSyncStore()

        val repo1 = newRepository("transient-tv1.json", clock = { 1_000L })
        repo1.ensureSeeded()
        repo1.setMullvad(
            MullvadDevice("1234567890123456", "dev-tv1", "TV One", "TV1_KEY", "10.64.0.1/32")
        )
        val sync1 = FirebaseTellyportSync(
            context = context,
            repository = repo1,
            scope = this,
            store = fakeStore,
            io = kotlinx.coroutines.Dispatchers.IO,
            now = { 1_500L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        sync1.onAuthUserChanged(SyncUser("uid-transient", "user@example.com"), triggerInitialSync = false)
        assertTrue(sync1.setSyncVpnSecrets(true))

        var clock2 = 2_000L
        var attempts = 0
        var available = false
        val repo2 = newRepository("transient-phone.json", clock = { clock2 })
        repo2.ensureSeeded()
        val sync2 = FirebaseTellyportSync(
            context = context,
            repository = repo2,
            scope = this,
            onSyncedMullvadAccount = { account ->
                attempts++
                if (!available) {
                    tv.tellyport.vpn.MullvadSignInError.UNAVAILABLE
                } else {
                    repo2.setMullvadFromSync(
                        MullvadDevice(account, "dev-phone", "Phone", "PHONE_KEY", "10.64.0.2/32")
                    )
                    null
                }
            },
            store = fakeStore,
            io = kotlinx.coroutines.Dispatchers.IO,
            now = { clock2 },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" }
        )
        val beforeInitial = fakeStore.reconcileSettingsCount.value
        sync2.onAuthUserChanged(SyncUser("uid-transient", "user@example.com"))
        fakeStore.reconcileSettingsCount.first { it >= beforeInitial + 1 }
        assertTrue(sync2.syncInBackground())
        assertEquals(1, attempts)
        // Transient failures are not persisted as permanent failures.
        assertNull(repo2.getStoreSnapshot().mullvadAutoRegisterFailedAccount)

        // Immediate paired reconnect snapshots within cooldown do not burst-retry.
        clock2 = 4_000L
        val beforeBurst = fakeStore.reconcileSettingsCount.value
        fakeStore.notifySettingsSnapshot("uid-transient")
        fakeStore.notifySecretsSnapshot("uid-transient")
        fakeStore.reconcileSettingsCount.first { it >= beforeBurst + 2 }
        assertTrue(sync2.syncInBackground())
        assertEquals(1, attempts)

        // Explicit Sync now retries immediately even during the transient cooldown.
        clock2 = 5_000L
        assertTrue(sync2.syncNow())
        assertEquals(2, attempts)

        // Once the cooldown elapses, a background sync automatically retries and succeeds.
        available = true
        clock2 = 5_000L + FirebaseTellyportSync.TRANSIENT_MULLVAD_RETRY_COOLDOWN_MS
        val beforeRetry = fakeStore.reconcileSettingsCount.value
        fakeStore.notifySecretsSnapshot("uid-transient")
        fakeStore.reconcileSettingsCount.first { it >= beforeRetry + 1 }
        assertTrue(sync2.syncInBackground())
        assertEquals(3, attempts)
        assertEquals("dev-phone", repo2.getMullvadSnapshot()?.deviceId)
    }

    @Test
    fun deleteAccount_removesCloudDocumentsAndAuthAccountWhileKeepingLocalData() = runTest {
        val context: Context = ApplicationProvider.getApplicationContext()
        val user = SyncUser("uid-del", "user@example.com")
        val cloud = FakeCloudSyncStore()
        val nord = NordVpnAccount("NORD_KEY", listOf(7L))
        val repo = newRepository("del-ok.json")
        repo.ensureSeeded()
        repo.setNordVpn(nord)
        var authDeleteCalls = 0
        val sync = FirebaseTellyportSync(
            context = context,
            repository = repo,
            scope = this,
            store = cloud,
            io = StandardTestDispatcher(testScheduler),
            now = { 3_000L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" },
            deleteAuthUser = {
                authDeleteCalls += 1
                AuthDeleteOutcome.DELETED
            }
        )
        sync.onAuthUserChanged(user)
        assertTrue(sync.setSyncVpnSecrets(true))
        assertNotNull(cloud.settingsDocs["uid-del"])
        assertNotNull(cloud.secretsDocs["uid-del"])

        val result = sync.deleteAccount(context)
        assertEquals(SyncAccountDeleteResult.Success, result)
        assertEquals(1, cloud.deletedAccountDataCount)
        assertEquals(1, authDeleteCalls)
        assertNull(cloud.settingsDocs["uid-del"])
        assertNull(cloud.secretsDocs["uid-del"])
        assertNull(sync.user.value)
        assertEquals(SyncStatus.Idle, sync.status.value)
        assertFalse(repo.getStoreSnapshot().syncVpnSecrets)
        // Local profiles and VPN sign-ins stay intact on this device.
        assertEquals(nord, repo.getStoreSnapshot().nordVpn)
        assertTrue(repo.getStoreSnapshot().profiles.isNotEmpty())
        // Observers are detached so remote/local changes don't re-upload.
        assertTrue(cloud.settingsObservers["uid-del"].orEmpty().isEmpty())
        assertTrue(cloud.secretsObservers["uid-del"].orEmpty().isEmpty())
    }

    @Test
    fun deleteAccount_whenReauthRequired_stillDeletesCloudDocsAndSignsOutLocally() = runTest {
        val context: Context = ApplicationProvider.getApplicationContext()
        val user = SyncUser("uid-reauth", "user@example.com")
        val cloud = FakeCloudSyncStore()
        val repo = newRepository("del-reauth.json")
        repo.ensureSeeded()
        repo.setVerifyEgressCountry(false)
        val sync = FirebaseTellyportSync(
            context = context,
            repository = repo,
            scope = this,
            store = cloud,
            io = StandardTestDispatcher(testScheduler),
            now = { 3_000L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" },
            deleteAuthUser = { AuthDeleteOutcome.REAUTH_REQUIRED }
        )
        sync.onAuthUserChanged(user)
        assertTrue(sync.syncNow())
        assertNotNull(cloud.settingsDocs["uid-reauth"])

        val result = sync.deleteAccount(context)
        assertEquals(SyncAccountDeleteResult.ReauthRequired, result)
        assertNull(cloud.settingsDocs["uid-reauth"])
        assertNull(sync.user.value)
        // A later local edit does not recreate the deleted cloud document.
        repo.setVerifyEgressCountry(true)
        assertFalse(sync.syncNow())
        assertNull(cloud.settingsDocs["uid-reauth"])
    }

    @Test
    fun deleteAccount_whenFirestoreDeleteFails_keepsAuthUserAndRestoresObservers() = runTest {
        val context: Context = ApplicationProvider.getApplicationContext()
        val user = SyncUser("uid-fail", "user@example.com")
        val cloud = FakeCloudSyncStore()
        val repo = newRepository("del-fail.json")
        repo.ensureSeeded()
        var authDeleteCalls = 0
        val sync = FirebaseTellyportSync(
            context = context,
            repository = repo,
            scope = this,
            store = cloud,
            io = StandardTestDispatcher(testScheduler),
            now = { 3_000L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" },
            deleteAuthUser = {
                authDeleteCalls += 1
                AuthDeleteOutcome.DELETED
            }
        )
        sync.onAuthUserChanged(user)
        assertTrue(sync.setSyncVpnSecrets(true))
        cloud.failNextAccountDelete = true

        val result = sync.deleteAccount(context)
        assertEquals(SyncAccountDeleteResult.Failed, result)
        assertEquals(0, authDeleteCalls)
        assertEquals(user, sync.user.value)
        assertNotNull(cloud.settingsDocs["uid-fail"])
        assertEquals(1, cloud.settingsObservers["uid-fail"].orEmpty().size)
        assertEquals(1, cloud.secretsObservers["uid-fail"].orEmpty().size)
    }

    @Test
    fun deleteAccount_whenSignedOut_returnsUnavailableWithoutTouchingStore() = runTest {
        val context: Context = ApplicationProvider.getApplicationContext()
        val cloud = FakeCloudSyncStore()
        val repo = newRepository("del-signedout.json")
        val sync = syncFor(repo, cloud)
        assertEquals(SyncAccountDeleteResult.Unavailable, sync.deleteAccount(context))
        assertEquals(0, cloud.deletedAccountDataCount)
    }

    @Test
    fun deleteAccount_otherSignedInDeviceDoesNotRestoreDeletedDocuments() = runTest {
        val context: Context = ApplicationProvider.getApplicationContext()
        val user = SyncUser("uid-shared", "user@example.com")
        val cloud = FakeCloudSyncStore()
        val nord = NordVpnAccount("NORD_KEY", listOf(7L))

        val repoA = newRepository("del-dev-a.json")
        repoA.ensureSeeded()
        repoA.setNordVpn(nord)
        val syncA = FirebaseTellyportSync(
            context = context,
            repository = repoA,
            scope = this,
            store = cloud,
            io = StandardTestDispatcher(testScheduler),
            now = { 3_000L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" },
            deleteAuthUser = { AuthDeleteOutcome.DELETED }
        )

        val repoB = newRepository("del-dev-b.json")
        repoB.ensureSeeded()
        val syncB = FirebaseTellyportSync(
            context = context,
            repository = repoB,
            scope = this,
            store = cloud,
            io = kotlinx.coroutines.Dispatchers.IO,
            now = { 3_000L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" },
            deleteAuthUser = { AuthDeleteOutcome.DELETED }
        )

        syncA.onAuthUserChanged(user)
        assertTrue(syncA.setSyncVpnSecrets(true))
        syncB.onAuthUserChanged(user)
        assertTrue(syncB.syncNow())
        assertEquals(nord, repoB.getStoreSnapshot().nordVpn)
        assertEquals("uid-shared", repoB.getStoreSnapshot().cloudSyncEstablishedUid)

        // Device A deletes cloud data and account.
        assertEquals(SyncAccountDeleteResult.Success, syncA.deleteAccount(context))
        assertNull(cloud.settingsDocs["uid-shared"])
        assertNull(cloud.secretsDocs["uid-shared"])

        // Firestore notifies Device B's listeners of the deleted documents.
        cloud.notifySettingsSnapshot("uid-shared")
        cloud.notifySecretsSnapshot("uid-shared")
        syncB.user.first { it == null }

        assertNull(cloud.settingsDocs["uid-shared"])
        assertNull(cloud.secretsDocs["uid-shared"])
        assertNull(syncB.user.value)
        assertFalse(repoB.getStoreSnapshot().syncVpnSecrets)
        assertNull(repoB.getStoreSnapshot().cloudSyncEstablishedUid)
        // Device B keeps its own local copy intact.
        assertEquals(nord, repoB.getStoreSnapshot().nordVpn)

        // Later local edits on Device B still do not resurrect cloud documents.
        repoB.setVerifyEgressCountry(false)
        assertFalse(syncB.syncNow())
        assertNull(cloud.settingsDocs["uid-shared"])
        assertNull(cloud.secretsDocs["uid-shared"])
    }

    @Test
    fun deleteAccount_deletedBetweenSettingsAndSecretsSync_doesNotRecreateSecrets() = runTest {
        val context: Context = ApplicationProvider.getApplicationContext()
        val user = SyncUser("uid-race", "user@example.com")
        var deleteDuringSecrets = false
        lateinit var cloud: FakeCloudSyncStore
        cloud = FakeCloudSyncStore(
            beforeReconcileSecrets = {
                if (deleteDuringSecrets) {
                    deleteDuringSecrets = false
                    cloud.deleteAccountData("uid-race")
                }
            }
        )
        val nord = NordVpnAccount("NORD_KEY", listOf(7L))
        val repo = newRepository("del-race.json")
        repo.ensureSeeded()
        repo.setNordVpn(nord)
        val sync = FirebaseTellyportSync(
            context = context,
            repository = repo,
            scope = this,
            store = cloud,
            io = StandardTestDispatcher(testScheduler),
            now = { 3_000L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" },
            deleteAuthUser = { AuthDeleteOutcome.DELETED }
        )

        sync.onAuthUserChanged(user)
        assertTrue(sync.setSyncVpnSecrets(true))
        assertNotNull(cloud.settingsDocs["uid-race"])
        assertNotNull(cloud.secretsDocs["uid-race"])

        // Delete remote documents right between reconcileSettings and reconcileSecrets.
        deleteDuringSecrets = true
        assertFalse(sync.syncNow())
        assertNull(cloud.settingsDocs["uid-race"])
        assertNull(cloud.secretsDocs["uid-race"])
        assertNull(sync.user.value)
        assertFalse(repo.getStoreSnapshot().syncVpnSecrets)
    }

    @Test
    fun deleteAccount_whenCallerCancelledDuringAuthDelete_stillCleansUpLocalSession() = runTest {
        val context: Context = ApplicationProvider.getApplicationContext()
        val user = SyncUser("uid-cancel", "user@example.com")
        val cloud = FakeCloudSyncStore()
        val repo = newRepository("del-cancel.json")
        repo.ensureSeeded()
        repo.setVerifyEgressCountry(false)
        val authStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val neverCompletes = kotlinx.coroutines.CompletableDeferred<AuthDeleteOutcome>()
        val sync = FirebaseTellyportSync(
            context = context,
            repository = repo,
            scope = this,
            store = cloud,
            io = StandardTestDispatcher(testScheduler),
            now = { 3_000L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" },
            deleteAuthUser = {
                authStarted.complete(Unit)
                neverCompletes.await()
            }
        )
        sync.onAuthUserChanged(user)
        assertTrue(sync.setSyncVpnSecrets(true))
        assertNotNull(cloud.settingsDocs["uid-cancel"])

        val job = launch { sync.deleteAccount(context) }
        authStarted.await()
        // Simulate Activity/ViewModel cancellation while waiting for Google re-authentication.
        job.cancel()
        job.join()

        assertNull(cloud.settingsDocs["uid-cancel"])
        assertNull(cloud.secretsDocs["uid-cancel"])
        assertNull(sync.user.value)
        assertFalse(repo.getStoreSnapshot().syncVpnSecrets)
        assertNull(repo.getStoreSnapshot().cloudSyncEstablishedUid)
        assertTrue(cloud.settingsObservers["uid-cancel"].orEmpty().isEmpty())
        assertTrue(cloud.secretsObservers["uid-cancel"].orEmpty().isEmpty())
        // Queued syncs or local edits cannot recreate the deleted documents.
        repo.setVerifyEgressCountry(true)
        assertFalse(sync.syncNow())
        assertNull(cloud.settingsDocs["uid-cancel"])
    }

    @Test
    fun deleteAccount_whenAccountSwitchesDuringFirestoreDelete_doesNotTouchNewAccount() = runTest {
        val context: Context = ApplicationProvider.getApplicationContext()
        val userA = SyncUser("uid-a", "a@example.com")
        val userB = SyncUser("uid-b", "b@example.com")
        val cloud = FakeCloudSyncStore()
        val repo = newRepository("del-switch.json")
        repo.ensureSeeded()
        repo.setVerifyEgressCountry(false)
        var authDeleteCalls = 0
        val deleteStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val allowDeleteToFinish = kotlinx.coroutines.CompletableDeferred<Unit>()
        cloud.beforeDeleteAccountData = {
            deleteStarted.complete(Unit)
            allowDeleteToFinish.await()
        }
        val sync = FirebaseTellyportSync(
            context = context,
            repository = repo,
            scope = this,
            store = cloud,
            io = kotlinx.coroutines.Dispatchers.IO,
            now = { 3_000L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" },
            deleteAuthUser = {
                authDeleteCalls += 1
                AuthDeleteOutcome.DELETED
            }
        )
        sync.onAuthUserChanged(userA, triggerInitialSync = false)
        assertTrue(sync.syncNow())
        assertNotNull(cloud.settingsDocs["uid-a"])

        var result: SyncAccountDeleteResult? = null
        val job = launch { result = sync.deleteAccount(context) }
        deleteStarted.await()
        // User signs out of A and signs into B while A's Firestore deletion is still in flight.
        sync.onAuthUserChanged(userB, triggerInitialSync = false)
        allowDeleteToFinish.complete(Unit)
        job.join()

        assertEquals(SyncAccountDeleteResult.ReauthRequired, result)
        assertNull(cloud.settingsDocs["uid-a"])
        assertEquals(0, authDeleteCalls)
        // Account B stays signed in and untouched.
        assertEquals(userB, sync.user.value)
    }

    @Test
    fun deleteAccount_whenAuthListenerFiresSignedOutDuringDelete_stillForgetsLocalSyncState() = runTest {
        val context: Context = ApplicationProvider.getApplicationContext()
        val user = SyncUser("uid-listener", "user@example.com")
        val cloud = FakeCloudSyncStore()
        val repo = newRepository("del-listener.json")
        repo.ensureSeeded()
        repo.setVerifyEgressCountry(false)
        lateinit var sync: FirebaseTellyportSync
        sync = FirebaseTellyportSync(
            context = context,
            repository = repo,
            scope = this,
            store = cloud,
            io = StandardTestDispatcher(testScheduler),
            now = { 3_000L },
            firebaseAvailable = { true },
            webClientId = { "test-web-client" },
            deleteAuthUser = {
                // Simulate FirebaseAuth firing AuthStateListener(null) as soon as user.delete()
                // or auth.signOut() completes, advancing authGeneration before cleanup runs.
                sync.onAuthUserChanged(null)
                AuthDeleteOutcome.DELETED
            }
        )
        sync.onAuthUserChanged(user, triggerInitialSync = false)
        assertTrue(sync.setSyncVpnSecrets(true))
        assertEquals("uid-listener", repo.getStoreSnapshot().cloudSyncEstablishedUid)
        assertTrue(repo.getStoreSnapshot().syncVpnSecrets)

        assertEquals(SyncAccountDeleteResult.Success, sync.deleteAccount(context))
        assertNull(sync.user.value)
        // Repository sync state MUST still be cleared despite the AuthStateListener transition.
        assertFalse(repo.getStoreSnapshot().syncVpnSecrets)
        assertNull(repo.getStoreSnapshot().cloudSyncEstablishedUid)

        // Signing back into the same account later is allowed (not immediately signed out as
        // RemoteDeleted) so a canceled re-auth retry can succeed.
        sync.onAuthUserChanged(user, triggerInitialSync = false)
        assertTrue(sync.syncNow())
        assertEquals(user, sync.user.value)
    }
}
