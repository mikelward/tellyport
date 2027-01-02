package tv.tellyport.ui

import android.content.Context
import android.content.Intent
import androidx.datastore.core.DataStoreFactory
import androidx.test.core.app.ApplicationProvider
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.ProfileRepository
import tv.tellyport.data.ProfileStoreSerializer
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.location.MockLocationPermissionChecker
import tv.tellyport.location.MockLocationPermissionStatus
import tv.tellyport.location.MockLocationState
import tv.tellyport.R
import tv.tellyport.location.MockLocationStatus
import tv.tellyport.shizuku.ShizukuForceStopper
import tv.tellyport.shizuku.ShizukuStatus
import tv.tellyport.update.UpdateCheckResult
import tv.tellyport.vpn.ActivationProgress
import tv.tellyport.vpn.IntentDispatcher
import tv.tellyport.vpn.ProfileActivationCoordinator
import tv.tellyport.vpn.VpnConnectionState
import tv.tellyport.vpn.VpnController
import tv.tellyport.vpn.VpnNetworkMonitor

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TellyportViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        MockLocationState.markInactive()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        MockLocationState.markInactive()
    }

    private class FakeIntentDispatcher : IntentDispatcher {
        val broadcasts = mutableListOf<Intent>()
        val startedActivities = mutableListOf<Intent>()

        override fun sendBroadcast(intent: Intent) {
            broadcasts.add(intent)
        }

        override fun startActivity(intent: Intent): Boolean {
            startedActivities.add(intent)
            return true
        }

        override fun resolveLaunchIntent(packageName: String): Intent {
            return Intent(Intent.ACTION_MAIN).apply { `package` = packageName }
        }
    }

    @Test
    fun deletingProfileDuringPendingActivation_cancelsActivationStopsTheVpnAndNeverLaunchesDeletedApp() = runTest(testDispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storeJob = SupervisorJob()
        val storeScope = CoroutineScope(storeJob + testDispatcher)
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = storeScope,
            produceFile = { tempFolder.root.resolve("vm_delete_pending.json") }
        )
        val repository = ProfileRepository(dataStore)
        val dispatcher = FakeIntentDispatcher()
        val vpnController = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var stopMockCount = 0

        val coordinator = ProfileActivationCoordinator(
            vpnController = vpnController,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sessionId ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sessionId,
                    activeProfileId = profile.id,
                    activeProfileName = profile.name,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = { stopMockCount++ },
            persistedSessionProvider = { repository.getActiveSessionSnapshot() },
            persistActiveSession = { repository.setActiveSession(it) },
            vpnWaitTimeoutMs = 8_000L
        )

        val readyPermissions = MockLocationPermissionStatus(
            isMockLocationAppSelected = true,
            hasFineLocationPermission = true,
            hasNotificationPermission = true,
            adbCommand = MockLocationPermissionChecker.buildAdbMockLocationCommand("tv.tellyport")
        )

        val viewModel = TellyportViewModel(
            appContext = context,
            lookUpConnection = { null },
            defaultNetworkFlow = kotlinx.coroutines.flow.flowOf(null),
            profileRepository = repository,
            vpnController = vpnController,
            vpnNetworkMonitor = VpnNetworkMonitor(context),
            permissionChecker = MockLocationPermissionChecker(context),
            shizukuForceStopper = ShizukuForceStopper(context),
            coordinator = coordinator,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            permissionStatusProvider = { readyPermissions },
            shizukuStatusProvider = { ShizukuStatus(false, false, false) },
            loadInstalledApps = { emptyList() }
        )

        try {
            runCurrent()

            val targetProfile = RegionalProfile(
                id = "pending-au",
                name = "Pending Sydney",
                regionCode = "AU",
                latitude = -33.8688,
                longitude = 151.2093,
                vpnBackend = VpnBackend.SOCKS_WRAPPER,
                tunnelName = "unifi-au-syd",
                mappedPackages = listOf("au.com.stan.and"),
                autoLaunchApp = true
            )
            repository.upsertProfile(targetProfile)
            runCurrent()

            viewModel.activateProfile(targetProfile)
            advanceTimeBy(1_000L)
            runCurrent()

            viewModel.deleteProfile(targetProfile)
            runCurrent()

            assertTrue(dispatcher.broadcasts.any { it.action == VpnController.ACTION_SOCKS_WRAPPER_DISCONNECT })

            vpnState.value = VpnConnectionState(isConnected = true, networkHandle = 500L)
            advanceTimeBy(10_000L)
            runCurrent()

            assertTrue(dispatcher.startedActivities.isEmpty())
            assertTrue(stopMockCount >= 1)
            assertEquals(ActivationProgress.Idle, viewModel.uiState.first().activationProgress)
            assertTrue(repository.profiles.first().none { it.id == targetProfile.id })
        } finally {
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun resetDefaultProfiles_stopsTheVpnBeforeClearingSessionAndResetting() = runTest(testDispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storeJob = SupervisorJob()
        val storeScope = CoroutineScope(storeJob + testDispatcher)
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = storeScope,
            produceFile = { tempFolder.root.resolve("vm_reset_active.json") }
        )
        val repository = ProfileRepository(dataStore)
        val dispatcher = FakeIntentDispatcher()
        val vpnController = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = true, networkHandle = 901L))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var stopMockCount = 0

        val coordinator = ProfileActivationCoordinator(
            vpnController = vpnController,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sessionId ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sessionId,
                    activeProfileId = profile.id,
                    activeProfileName = profile.name,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = {
                stopMockCount++
                mockStatus.value = MockLocationStatus(isActive = false)
            },
            persistedSessionProvider = { repository.getActiveSessionSnapshot() },
            persistActiveSession = { repository.setActiveSession(it) }
        )

        val readyPermissions = MockLocationPermissionStatus(
            isMockLocationAppSelected = true,
            hasFineLocationPermission = true,
            hasNotificationPermission = true,
            adbCommand = MockLocationPermissionChecker.buildAdbMockLocationCommand("tv.tellyport")
        )

        val viewModel = TellyportViewModel(
            appContext = context,
            lookUpConnection = { null },
            defaultNetworkFlow = kotlinx.coroutines.flow.flowOf(null),
            profileRepository = repository,
            vpnController = vpnController,
            vpnNetworkMonitor = VpnNetworkMonitor(context),
            permissionChecker = MockLocationPermissionChecker(context),
            shizukuForceStopper = ShizukuForceStopper(context),
            coordinator = coordinator,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            permissionStatusProvider = { readyPermissions },
            shizukuStatusProvider = { ShizukuStatus(false, false, false) },
            loadInstalledApps = { emptyList() }
        )

        try {
            repository.setActiveSession(
                tv.tellyport.data.ActiveVpnSession(
                    profileId = "custom-syd",
                    vpnBackend = VpnBackend.SOCKS_WRAPPER,
                    tunnelName = "unifi-au-syd",
                    networkHandle = 901L,
                    activatedAtEpochMs = 1_000L
                )
            )
            runCurrent()

            viewModel.resetDefaultProfiles()
            runCurrent()

            assertTrue(dispatcher.broadcasts.any { it.action == VpnController.ACTION_SOCKS_WRAPPER_DISCONNECT })
            assertTrue(stopMockCount >= 1)
            assertEquals(null, repository.getActiveSessionSnapshot())
            assertEquals(3, repository.profiles.first().size)
        } finally {
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun appConfigurator_assignsReassignsUnassignsAppsAndReturnsFromEditor() = runTest(testDispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storeJob = SupervisorJob()
        val storeScope = CoroutineScope(storeJob + testDispatcher)
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = storeScope,
            produceFile = { tempFolder.root.resolve("vm_app_configurator.json") }
        )
        val repository = ProfileRepository(dataStore)
        val dispatcher = FakeIntentDispatcher()
        val vpnController = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())

        val coordinator = ProfileActivationCoordinator(
            vpnController = vpnController,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, _ -> },
            stopMockLocation = {}
        )

        val readyPermissions = MockLocationPermissionStatus(
            isMockLocationAppSelected = true,
            hasFineLocationPermission = true,
            hasNotificationPermission = true,
            adbCommand = MockLocationPermissionChecker.buildAdbMockLocationCommand("tv.tellyport")
        )

        val fakeApps = listOf(
            InstalledTvApp("Netflix", "com.netflix.ninja"),
            InstalledTvApp("BBC iPlayer", "bbc.iplayer.android")
        )

        val viewModel = TellyportViewModel(
            appContext = context,
            lookUpConnection = { null },
            defaultNetworkFlow = kotlinx.coroutines.flow.flowOf(null),
            profileRepository = repository,
            vpnController = vpnController,
            vpnNetworkMonitor = VpnNetworkMonitor(context),
            permissionChecker = MockLocationPermissionChecker(context),
            shizukuForceStopper = ShizukuForceStopper(context),
            coordinator = coordinator,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            permissionStatusProvider = { readyPermissions },
            shizukuStatusProvider = { ShizukuStatus(false, false, false) },
            loadInstalledApps = { fakeApps },
            ioDispatcher = testDispatcher
        )

        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            runCurrent()
            viewModel.openSettings(SettingsPage.APPS)
            runCurrent()
            assertEquals(TellyportDestination.Settings(SettingsPage.APPS), viewModel.uiState.value.destination)
            assertEquals(fakeApps, viewModel.uiState.value.installedApps)

            // Toggle Netflix onto Sydney, also onto London (both stay), toggle Sydney off, then set to Direct (null).
            viewModel.assignAppToProfile("com.netflix.ninja", "Netflix", "preset-sydney")
            runCurrent()
            assertEquals(listOf("preset-sydney"), ProfileRepository.findProfilesForPackage(repository.profiles.first(), "com.netflix.ninja").map { it.id })

            viewModel.assignAppToProfile("com.netflix.ninja", "Netflix", "preset-london")
            runCurrent()
            assertEquals(
                listOf("preset-london", "preset-sydney"),
                ProfileRepository.findProfilesForPackage(repository.profiles.first(), "com.netflix.ninja").map { it.id }
            )

            viewModel.assignAppToProfile("com.netflix.ninja", "Netflix", "preset-sydney")
            runCurrent()
            assertEquals("preset-london", repository.findProfileForPackage("com.netflix.ninja")?.id)
            assertTrue(
                repository.profiles.first().first { it.id == "preset-sydney" }.mappedPackages.none {
                    it == "com.netflix.ninja"
                }
            )

            viewModel.assignAppToProfile("com.netflix.ninja", "Netflix", null)
            runCurrent()
            assertEquals(null, repository.findProfileForPackage("com.netflix.ninja"))

            // Opening ProfileEditor from the Apps page and pressing back returns there.
            val london = repository.profiles.first().first { it.id == "preset-london" }
            viewModel.openEditProfile(london, returnTo = TellyportDestination.Settings(SettingsPage.APPS))
            runCurrent()
            assertTrue(viewModel.uiState.value.destination is TellyportDestination.ProfileEditor)

            viewModel.navigateBack()
            runCurrent()
            assertEquals(TellyportDestination.Settings(SettingsPage.APPS), viewModel.uiState.value.destination)

            // Back from a page is Settings, and from there the main screen.
            viewModel.navigateBack()
            runCurrent()
            assertEquals(TellyportDestination.Settings(), viewModel.uiState.value.destination)
            viewModel.navigateBack()
            runCurrent()
            assertEquals(TellyportDestination.Dashboard, viewModel.uiState.value.destination)

            // The main screen's "Set up" goes straight to the Setup page, and Back returns.
            viewModel.openSettings(SettingsPage.SETUP, from = TellyportDestination.Dashboard)
            runCurrent()
            val setup = viewModel.uiState.value.destination
            viewModel.openSettings(SettingsPage.VPN, from = setup)
            viewModel.navigateBack()
            runCurrent()
            assertEquals(setup, viewModel.uiState.value.destination)
            viewModel.navigateBack()
            runCurrent()
            assertEquals(TellyportDestination.Dashboard, viewModel.uiState.value.destination)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    private class FakePhoneEntryPlatform(
        private val address: java.net.Inet4Address? = null,
        private val wifi: String? = null
    ) : tv.tellyport.phone.PhoneEntryPlatform {
        override fun wifiName() = wifi
        override fun lanAddress() = address
    }

    /** Mullvad without the network: [results] answers each sign-in in turn. */
    private class FakeMullvadApi(
        val results: ArrayDeque<tv.tellyport.vpn.MullvadSignIn> = ArrayDeque(),
        var removeWorks: Boolean = true,
        /** How long Mullvad takes to add a device, so two sign-ins can overlap. */
        val addDelayMs: Long = 0L
    ) : tv.tellyport.vpn.MullvadApi {
        /** Runs while Mullvad is removing a device. */
        var whileRemoving: suspend () -> Unit = {}
        val added = mutableListOf<Pair<String, String>>()
        val removed = mutableListOf<String>()
        override suspend fun fetchRelays(nowEpochMs: Long): tv.tellyport.vpn.MullvadRelayList? = null
        override suspend fun addDevice(accountNumber: String, publicKey: String, privateKey: String): tv.tellyport.vpn.MullvadSignIn {
            added += accountNumber to publicKey
            if (addDelayMs > 0) kotlinx.coroutines.delay(addDelayMs)
            return results.removeFirstOrNull() ?: tv.tellyport.vpn.MullvadSignIn.Failed(tv.tellyport.vpn.MullvadSignInError.UNAVAILABLE)
        }
        override suspend fun removeDevice(device: tv.tellyport.data.MullvadDevice): Boolean {
            removed += device.deviceId
            whileRemoving()
            return removeWorks
        }
    }

    private fun mullvadDevice(id: String, account: String = "1234123412341234") = tv.tellyport.data.MullvadDevice(
        accountNumber = account,
        deviceId = id,
        deviceName = "Sample $id",
        privateKey = "example-private-key",
        ipv4Address = "10.64.0.2/32"
    )

    private fun phoneViewModel(
        repository: ProfileRepository,
        platform: FakePhoneEntryPlatform,
        checkForAppUpdate: suspend () -> UpdateCheckResult = { UpdateCheckResult.UpToDate },
        loadInstalledApps: suspend () -> List<InstalledTvApp> = { emptyList() },
        lookUpConnection: suspend () -> tv.tellyport.data.VpnExit? = { null },
        defaultNetwork: kotlinx.coroutines.flow.Flow<Long?> = kotlinx.coroutines.flow.flowOf(null),
        deliverBugReport: (com.mikelward.androidlog.android.CollectedReport) -> com.mikelward.androidlog.android.ShareOutcome =
            { com.mikelward.androidlog.android.ShareOutcome.SHARED },
        mullvadApi: tv.tellyport.vpn.MullvadApi = FakeMullvadApi(),
        mullvadRelays: suspend (Boolean) -> tv.tellyport.vpn.MullvadRelayList? = { null },
        vpnState: MutableStateFlow<VpnConnectionState> = MutableStateFlow(VpnConnectionState(isConnected = false)),
        builtInWireGuard: tv.tellyport.vpn.BuiltInWireGuard? = null,
        builtInServers: suspend (RegionalProfile) -> tv.tellyport.vpn.BuiltInServers = { tv.tellyport.vpn.BuiltInServers(emptyList()) },
        embeddedTailscale: tv.tellyport.vpn.EmbeddedTailscaleBackend = tv.tellyport.vpn.UnbundledEmbeddedTailscaleBackend(),
        intents: tv.tellyport.vpn.IntentDispatcher = FakeIntentDispatcher(),
        forceStopApp: (String) -> Unit = {},
        builtInVpnAllowedProvider: () -> Boolean = { true },
        readConfigFiles: suspend (List<android.net.Uri>) -> List<tv.tellyport.phone.UploadedConfigFile> = { emptyList() },
        writeBackupFile: suspend (android.net.Uri, String) -> Unit = { _, _ -> },
        readBackupFile: suspend (android.net.Uri) -> String = { "" },
        cloudSync: tv.tellyport.data.CloudSyncClient = tv.tellyport.data.NoOpCloudSyncClient
    ): TellyportViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vpnController = VpnController(intents)
        val mockStatus = MutableStateFlow(MockLocationStatus())
        return TellyportViewModel(
            appContext = context,
            lookUpConnection = lookUpConnection,
            defaultNetworkFlow = defaultNetwork,
            profileRepository = repository,
            vpnController = vpnController,
            vpnNetworkMonitor = VpnNetworkMonitor(context),
            permissionChecker = MockLocationPermissionChecker(context),
            shizukuForceStopper = ShizukuForceStopper(context),
            coordinator = ProfileActivationCoordinator(
                vpnController = vpnController,
                vpnStateFlow = vpnState,
                mockLocationStatusFlow = mockStatus,
                startMockLocation = { _, _ -> },
                stopMockLocation = {},
                builtInWireGuard = builtInWireGuard,
                builtInServers = builtInServers
            ),
            embeddedTailscaleBackend = embeddedTailscale,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            permissionStatusProvider = {
                MockLocationPermissionStatus(
                    isMockLocationAppSelected = true,
                    hasFineLocationPermission = true,
                    hasNotificationPermission = true,
                    adbCommand = MockLocationPermissionChecker.buildAdbMockLocationCommand("tv.tellyport")
                )
            },
            shizukuStatusProvider = { ShizukuStatus(false, false, false) },
            loadInstalledApps = loadInstalledApps,
            phoneEntryPlatform = platform,
            ioDispatcher = testDispatcher,
            canShareBugReport = { true },
            deliverBugReport = deliverBugReport,
            forceStopApp = forceStopApp,
            bugReportDevice = tv.tellyport.log.BugReport.Device("1.0-test", "Sony BRAVIA", 28),
            diagnosticSink = { null },
            checkForAppUpdate = checkForAppUpdate,
            builtInVpnAllowedProvider = builtInVpnAllowedProvider,
            mullvadApi = mullvadApi,
            mullvadRelays = mullvadRelays,
            newKeyPair = { "example-private-key" to "example-public-key" },
            // Robolectric has no WireGuard parser; a config here is one with an [Interface].
            isValidConfig = { it.contains("[Interface]") },
            readConfigFiles = readConfigFiles,
            writeBackupFile = writeBackupFile,
            readBackupFile = readBackupFile,
            cloudSync = cloudSync
        )
    }

    @Test
    fun turningOnVpnConfigSync_saysWhenTheConfigsStillAreNotHere() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_vpn_sync_gap.json", storeJob)
        val cloudSync = object : tv.tellyport.data.CloudSyncClient by tv.tellyport.data.NoOpCloudSyncClient {
            override suspend fun setSyncVpnSecrets(enabled: Boolean): Boolean {
                repository.setSyncVpnSecrets(enabled)
                return true
            }
        }
        val profile = RegionalProfile(
            id = "nyc", name = "New York", regionCode = "US", latitude = 40.71, longitude = -74.0,
            vpnBackend = VpnBackend.WIREGUARD
        )
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform(), cloudSync = cloudSync)
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            repository.importBackup(tv.tellyport.data.ProfileBackup(profiles = listOf(profile)))
            viewModel.setSyncVpnSecrets(true)
            runCurrent()
            val missing = viewModel.uiState.value
            assertTrue(missing.bannerMessage, missing.bannerMessage!!.startsWith("Some profiles need a VPN config"))
            assertEquals(tv.tellyport.data.VpnSyncGap.OTHER_DEVICE, missing.vpnSyncGap)

            repository.upsertProfile(
                profile.copy(servers = listOf(tv.tellyport.data.WireGuardServer("us-nyc-1", "[Interface]")))
            )
            viewModel.setSyncVpnSecrets(true)
            runCurrent()
            assertEquals("VPN sign-ins synced.", viewModel.uiState.value.bannerMessage)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun theMainScreen_knowsTheInstalledApps_withoutOpeningTheAppPicker_andAgainOnReturn() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("vm_installed_on_start.json") }
        )
        var installed = listOf(InstalledTvApp("BBC iPlayer", "bbc.iplayer.android"))
        val viewModel = phoneViewModel(
            ProfileRepository(dataStore),
            FakePhoneEntryPlatform(address = null),
            loadInstalledApps = { installed }
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            runCurrent()
            assertEquals(TellyportDestination.Dashboard, viewModel.uiState.value.destination)
            assertEquals(installed, viewModel.uiState.value.installedApps)

            installed = installed + InstalledTvApp("Netflix", "com.netflix.ninja")
            viewModel.onAppResumed()
            runCurrent()
            assertEquals(installed, viewModel.uiState.value.installedApps)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun theMainScreen_saysWhereTheConnectionComesOut_andForgetsItWithTheCheckOff() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("vm_connection.json") }
        )
        var answer: tv.tellyport.data.VpnExit? =
            tv.tellyport.data.VpnExit("198.51.100.7", "Sydney", "2000", "Example Telecom")
        val viewModel = phoneViewModel(
            ProfileRepository(dataStore),
            FakePhoneEntryPlatform(address = null, wifi = "Example Wi-Fi"),
            lookUpConnection = { answer }
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            runCurrent()
            assertEquals(answer, viewModel.uiState.value.connection)
            assertEquals("Example Wi-Fi", viewModel.uiState.value.wifiName)

            // Back in Tellyport after moving: the new answer. A failed lookup keeps the last one.
            answer = tv.tellyport.data.VpnExit("203.0.113.9", "Melbourne", "3000", "Example Telecom")
            viewModel.onAppResumed()
            runCurrent()
            assertEquals("203.0.113.9", viewModel.uiState.value.connection?.ip)
            answer = null
            viewModel.onAppResumed()
            runCurrent()
            assertEquals("203.0.113.9", viewModel.uiState.value.connection?.ip)

            viewModel.setVerifyEgressCountry(false)
            runCurrent()
            assertEquals(null, viewModel.uiState.value.connection)
            assertEquals(null, viewModel.uiState.value.wifiName)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun aNewWifiOrMobileNetwork_dropsTheOldAddress_andAsksAgain() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("vm_connection_network.json") }
        )
        val network = MutableStateFlow<Long?>(100L)
        val reply = kotlinx.coroutines.CompletableDeferred<tv.tellyport.data.VpnExit?>()
        var asks = 0
        val viewModel = phoneViewModel(
            ProfileRepository(dataStore),
            FakePhoneEntryPlatform(address = null),
            lookUpConnection = {
                asks++
                if (asks == 1) tv.tellyport.data.VpnExit(ip = "198.51.100.7") else reply.await()
            },
            defaultNetwork = network
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            runCurrent()
            assertEquals("198.51.100.7", viewModel.uiState.value.connection?.ip)

            // Home Wi-Fi to mobile data, no VPN: the home address goes at once, not when the answer comes.
            network.value = 200L
            runCurrent()
            assertEquals(null, viewModel.uiState.value.connection)
            reply.complete(tv.tellyport.data.VpnExit(ip = "203.0.113.9"))
            runCurrent()
            assertEquals("203.0.113.9", viewModel.uiState.value.connection?.ip)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun checkingForUpdatesAgain_doesNotReportTheFirstCheckAsFailed() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("vm_update_check_twice.json") }
        )
        val viewModel = phoneViewModel(
            ProfileRepository(dataStore),
            FakePhoneEntryPlatform(address = null),
            checkForAppUpdate = { awaitCancellation() }
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            viewModel.checkForUpdatesNow()
            runCurrent()
            viewModel.checkForUpdatesNow()
            runCurrent()
            assertEquals(null, viewModel.uiState.value.bannerMessage)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun dismissingTheUpdateBanner_keepsTheUpdate_untilCheckingIsTurnedOff() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("vm_update_dismissed.json") }
        )
        val update = tv.tellyport.update.AvailableAppUpdate(99, "v99", "https://github.com/mikelward/tellyport/releases/tag/v99")
        val viewModel = phoneViewModel(
            ProfileRepository(dataStore),
            FakePhoneEntryPlatform(address = null),
            checkForAppUpdate = { UpdateCheckResult.Available(update) }
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            viewModel.checkForUpdatesNow()
            runCurrent()
            assertEquals(false, viewModel.uiState.value.updateBannerDismissed)
            viewModel.dismissAvailableUpdate()
            runCurrent()
            assertEquals(true, viewModel.uiState.value.updateBannerDismissed)
            assertEquals(update, viewModel.uiState.value.availableUpdate)
            viewModel.setCheckForUpdates(false)
            runCurrent()
            assertEquals(null, viewModel.uiState.value.availableUpdate)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun sendBugReport_sharesTheStateAndLog_withoutTheKeyOrNames() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("vm_bug_report.json") }
        )
        val repository = ProfileRepository(dataStore)
        repository.setMullvad(mullvadDevice("secret-device").copy(accountNumber = "9876987698769876", privateKey = "secret-private-key"))
        repository.upsertProfile(
            RegionalProfile(
                id = "p1", name = "Grandma's Tokyo", regionCode = "JP", latitude = 35.68, longitude = 139.69,
                vpnBackend = VpnBackend.WIREGUARD,
                servers = listOf(tv.tellyport.data.WireGuardServer("jp-tyo-wg-001", "[Interface]\nPrivateKey = secret-config-key"))
            )
        )
        val sent = mutableListOf<String>()
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform(), deliverBugReport = { report ->
            sent += report.text
            com.mikelward.androidlog.android.ShareOutcome.COPIED_ONLY
        })
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            runCurrent()
            // The built-in Tailscale engine's error names the missing exit node.
            tv.tellyport.log.TellyportLog.failure(
                IllegalStateException("wrap", IllegalArgumentException("exit node jp-tyo-wg-001 not found")),
                "tailscale: Failed to switch embedded Tailscale exit node"
            )
            viewModel.sendBugReport()
            runCurrent()

            val text = sent.single()
            assertTrue(text, text.startsWith("Tellyport 1.0-test on Sony BRAVIA, Android SDK 28"))
            assertTrue(text, text.contains("1 wireguard)"))
            assertTrue(text, text.contains("Mullvad signed in yes"))
            assertTrue(text, text.contains("Sync: available no; signed in no; last sync none; VPN sign-ins no"))
            assertTrue(text, text.contains("report: started"))
            assertTrue(text, text.contains("IllegalArgumentException"))
            // A line's time (20:31:35.681) can contain a coordinate's digits by chance.
            val withoutTimes = text.replace(Regex("""\d\d:\d\d:\d\d\.\d{3}"""), "")
            for (secret in listOf(
                "9876987698769876", "secret-private-key", "secret-device", "secret-config-key",
                "Grandma", "jp-tyo-wg-001", "35.68", "139.69"
            )) {
                assertFalse("Report leaked $secret", withoutTimes.contains(secret))
            }
            assertTrue(viewModel.uiState.value.showBugReportQr)
            assertTrue(viewModel.uiState.value.bannerMessage?.contains("QR code") == true)
            viewModel.stopPhoneEntry()
            runCurrent()
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun sendBugReport_withoutShareApp_showsQrDownloadDirectly() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("vm_bug_report_qr.json") }
        )
        val repository = ProfileRepository(dataStore)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vpnController = VpnController(FakeIntentDispatcher())
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var shareCalled = false
        val viewModel = TellyportViewModel(
            appContext = context,
            lookUpConnection = { null },
            defaultNetworkFlow = kotlinx.coroutines.flow.flowOf(null),
            profileRepository = repository,
            vpnController = vpnController,
            vpnNetworkMonitor = VpnNetworkMonitor(context),
            permissionChecker = MockLocationPermissionChecker(context),
            shizukuForceStopper = ShizukuForceStopper(context),
            coordinator = ProfileActivationCoordinator(
                vpnController = vpnController,
                vpnStateFlow = vpnState,
                mockLocationStatusFlow = mockStatus,
                startMockLocation = { _, _ -> },
                stopMockLocation = {}
            ),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            phoneEntryPlatform = FakePhoneEntryPlatform(),
            ioDispatcher = testDispatcher,
            canShareBugReport = { false },
            deliverBugReport = {
                shareCalled = true
                com.mikelward.androidlog.android.ShareOutcome.SHARED
            },
            diagnosticSink = { null }
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            viewModel.sendBugReport()
            runCurrent()
            assertFalse(shareCalled)
            assertTrue(viewModel.uiState.value.showBugReportQr)
            assertEquals(PhoneEntryState.NoNetwork, viewModel.uiState.value.phoneEntry)
            viewModel.stopPhoneEntry()
            runCurrent()
            assertFalse(viewModel.uiState.value.showBugReportQr)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun hasShareTextTarget_ignoresTvAndFrameworkStubs() {
        val ctx = context()
        val shadowPm = org.robolectric.Shadows.shadowOf(ctx.packageManager)
        val sendIntent = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
        val stubInfo = android.content.pm.ResolveInfo().apply {
            activityInfo = android.content.pm.ActivityInfo().apply {
                packageName = "com.android.tv.frameworkpackagestubs"
                name = "Stubs\$SendStub"
            }
        }
        shadowPm.addResolveInfoForIntent(sendIntent, stubInfo)
        assertFalse(TellyportViewModel.hasShareTextTarget(ctx))

        val mailInfo = android.content.pm.ResolveInfo().apply {
            activityInfo = android.content.pm.ActivityInfo().apply {
                packageName = "com.example.mail"
                name = "ComposeActivity"
            }
        }
        shadowPm.addResolveInfoForIntent(sendIntent, mailInfo)
        assertTrue(TellyportViewModel.hasShareTextTarget(ctx))

        // On Android TV (FEATURE_LEANBACK), always use the QR code download instead of ACTION_SEND.
        shadowPm.setSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK, true)
        assertFalse(TellyportViewModel.hasShareTextTarget(ctx))
    }

    private fun phoneRepository(name: String, storeJob: kotlinx.coroutines.Job) = ProfileRepository(
        DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve(name) }
        )
    )

    @Test
    fun phoneSubmissionForMullvadOnly_turnsDownConfigsAndBackups() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_phone_mullvad_only.json", storeJob)
        val api = FakeMullvadApi()
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform(), mullvadApi = api)
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            repository.ensureSeeded()
            runCurrent()
            val before = repository.profiles.first()
            val reply = viewModel.handlePhoneSubmission(
                tv.tellyport.phone.PhoneSubmission(
                    mullvadAccount = "1234 1234 1234 1234",
                    profileBackup = tv.tellyport.data.ProfileBackupCodec.exportJson(before),
                    wireGuardConfigs = listOf(tv.tellyport.phone.WireGuardConfigFile("gb-lon-wg-001.conf", "[Interface]\n# one"))
                ),
                pageFor = tv.tellyport.phone.PhoneEntryFor.MULLVAD
            )
            runCurrent()

            assertTrue(reply.accepted.isEmpty())
            assertTrue(reply.message.contains("Settings"))
            assertTrue(api.added.isEmpty())
            assertEquals(null, viewModel.uiState.value.pendingPhoneBackup)
            assertEquals(before, repository.profiles.first())
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun phoneSubmission_signsInToMullvad_placesConfigs_andHoldsBackupUntilConfirmed() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_phone_entry.json", storeJob)
        val api = FakeMullvadApi(ArrayDeque(listOf(tv.tellyport.vpn.MullvadSignIn.Done(mullvadDevice("dev-1")))))
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform(), mullvadApi = api)
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            repository.ensureSeeded()
            runCurrent()
            val before = repository.profiles.first()
            val phoneProfile = RegionalProfile(
                id = "phone-tokyo", name = "Tokyo", regionCode = "JP", latitude = 35.68, longitude = 139.69,
                vpnBackend = VpnBackend.MULLVAD, mullvadLocation = "jp-tyo"
            )
            val backup = tv.tellyport.data.ProfileBackupCodec.exportJson(listOf(phoneProfile))

            val reply = viewModel.handlePhoneSubmission(
                tv.tellyport.phone.PhoneSubmission(
                    mullvadAccount = "1234 1234 1234 1234",
                    profileBackup = backup,
                    wireGuardConfigs = listOf(
                        tv.tellyport.phone.WireGuardConfigFile("gb-lon-wg-001.conf", "[Interface]\n# one"),
                        tv.tellyport.phone.WireGuardConfigFile("home.conf", "[Interface]\n# home"),
                        tv.tellyport.phone.WireGuardConfigFile("notes.conf", "not a config")
                    )
                )
            )
            runCurrent()

            assertEquals(listOf("1234123412341234" to "example-public-key"), api.added)
            assertEquals("dev-1", repository.getMullvadSnapshot()?.deviceId)
            val london = repository.profiles.first().single { it.id == "preset-london" }
            assertEquals(VpnBackend.WIREGUARD, london.vpnBackend)
            assertEquals(listOf("gb-lon-wg-001"), london.servers.map { it.name })
            // One config said nothing about where: it waits for a city on the TV.
            assertEquals(listOf("home.conf"), viewModel.uiState.value.receivedPhoneConfigs.map { it.fileName })
            assertTrue(reply.message, reply.message.contains("Signed in to Mullvad as Sample dev-1."))
            assertTrue(reply.message, reply.message.contains("Added 1 server to London"))
            assertTrue(reply.message, reply.message.contains("1 needs a city"))
            assertTrue(reply.message, reply.message.contains("notes.conf isn't a WireGuard config"))
            assertTrue(reply.message, reply.message.contains("Confirm on the TV"))
            assertEquals(
                setOf(
                    tv.tellyport.phone.PhoneField.MULLVAD,
                    tv.tellyport.phone.PhoneField.CONFIGS,
                    tv.tellyport.phone.PhoneField.BACKUP
                ),
                reply.accepted
            )
            // Nothing replaced until the TV confirms.
            assertEquals(before.filterNot { it.id == "preset-london" }, repository.profiles.first().filterNot { it.id == "preset-london" })

            viewModel.confirmPhoneBackup()
            runCurrent()
            assertEquals(listOf("phone-tokyo"), repository.profiles.first().map { it.id })
            assertEquals(null, viewModel.uiState.value.pendingPhoneBackup)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun phoneSubmission_aBadAccountNumberOrBackup_isntAccepted() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_phone_entry_bad.json", storeJob)
        val api = FakeMullvadApi()
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform(), mullvadApi = api)
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            val reply = viewModel.handlePhoneSubmission(
                tv.tellyport.phone.PhoneSubmission(mullvadAccount = "1234", profileBackup = "not a backup")
            )
            runCurrent()
            assertTrue(reply.message, reply.message.contains("16 digits"))
            assertTrue(reply.message, reply.message.contains("wasn't valid"))
            assertEquals(emptySet<tv.tellyport.phone.PhoneField>(), reply.accepted)
            assertTrue(api.added.isEmpty())
            assertEquals(null, viewModel.uiState.value.pendingPhoneBackup)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun phoneConfigs_inTheSameCity_allJoinOneProfile() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_phone_config_city.json", storeJob)
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform())
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            repository.ensureSeeded()
            viewModel.handlePhoneSubmission(
                tv.tellyport.phone.PhoneSubmission(
                    wireGuardConfigs = listOf(
                        tv.tellyport.phone.WireGuardConfigFile("gb-lon-wg-001.conf", "[Interface]\n# one"),
                        tv.tellyport.phone.WireGuardConfigFile("gb-lon-wg-002.conf", "[Interface]\n# two"),
                        tv.tellyport.phone.WireGuardConfigFile("jp-tyo-wg-001.conf", "[Interface]\n# tokyo")
                    )
                )
            )
            runCurrent()
            val profiles = repository.profiles.first()
            assertEquals(
                listOf("gb-lon-wg-001", "gb-lon-wg-002"),
                profiles.single { it.id == "preset-london" }.servers.map { it.name }
            )
            // No Tokyo profile: one is added for it.
            val tokyo = profiles.single { it.servers.any { server -> server.name == "jp-tyo-wg-001" } }
            assertEquals("Tokyo", tokyo.name)
            assertEquals(VpnBackend.WIREGUARD, tokyo.vpnBackend)

            // Sent again, nothing changes.
            viewModel.handlePhoneSubmission(
                tv.tellyport.phone.PhoneSubmission(
                    wireGuardConfigs = listOf(tv.tellyport.phone.WireGuardConfigFile("gb-lon-wg-001.conf", "[Interface]\n# one"))
                )
            )
            runCurrent()
            assertEquals(2, repository.profiles.first().single { it.id == "preset-london" }.servers.size)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun phoneConfigs_forTheOpenProfile_waitForTheEditorAndChangeNoProfile() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_phone_config_open.json", storeJob)
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform())
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        val forEditor = tv.tellyport.phone.PhoneEntryFor.PROFILE_CONFIGS
        try {
            repository.ensureSeeded()
            runCurrent()
            val before = repository.profiles.first()
            val reply = viewModel.handlePhoneSubmission(
                tv.tellyport.phone.PhoneSubmission(
                    wireGuardConfigs = listOf(
                        tv.tellyport.phone.WireGuardConfigFile("gb-lon-wg-001.conf", "[Interface]\n# one"),
                        tv.tellyport.phone.WireGuardConfigFile("notes.conf", "not a config")
                    )
                ),
                forEditor
            )
            runCurrent()
            val sent = listOf(tv.tellyport.data.WireGuardServer("gb-lon-wg-001", "[Interface]\n# one"))
            assertEquals(sent, viewModel.editorServers.value)
            assertEquals(before, repository.profiles.first())
            assertTrue(viewModel.uiState.value.receivedPhoneConfigs.isEmpty())
            assertTrue(reply.message, reply.message.contains("Added 1 server"))
            assertTrue(reply.message, reply.message.contains("notes.conf isn't a WireGuard config"))

            viewModel.editorTookServers(sent)
            assertTrue(viewModel.editorServers.value.isEmpty())

            // What the page didn't ask for is turned down.
            val account = viewModel.handlePhoneSubmission(
                tv.tellyport.phone.PhoneSubmission(mullvadAccount = "1234 1234 1234 1234"), forEditor
            )
            assertTrue(account.accepted.isEmpty())
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun phonePage_stoppedWhileStarting_staysStopped() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val viewModel = phoneViewModel(phoneRepository("vm_phone_stopped.json", storeJob), FakePhoneEntryPlatform())
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            // WireGuard chosen, then something else, before the page was up.
            viewModel.startPhoneEntry(tv.tellyport.phone.PhoneEntryFor.PROFILE_CONFIGS)
            viewModel.stopPhoneEntry()
            runCurrent()
            assertEquals(PhoneEntryState.Off, viewModel.uiState.value.phoneEntry)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun phoneConfig_whoseNameDoesntSayWhere_opensTheEditorWithTheServer() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_phone_config_editor.json", storeJob)
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform())
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            repository.ensureSeeded()
            val home = tv.tellyport.phone.WireGuardConfigFile("home.conf", "[Interface]")
            viewModel.handlePhoneSubmission(tv.tellyport.phone.PhoneSubmission(wireGuardConfigs = listOf(home)))
            runCurrent()
            viewModel.useReceivedPhoneConfigInProfile(home)
            runCurrent()
            val editor = viewModel.uiState.value.destination as TellyportDestination.ProfileEditor
            assertEquals(null, editor.editingProfile)
            assertEquals(tv.tellyport.data.WireGuardServer("home", "[Interface]"), editor.initialServer)
            assertEquals(TellyportDestination.Settings(SettingsPage.PHONE), editor.returnTo)
            // Cancelling keeps the config waiting, so it needn't be sent again.
            viewModel.navigateBack()
            runCurrent()
            assertEquals(listOf(home), viewModel.uiState.value.receivedPhoneConfigs)

            viewModel.useReceivedPhoneConfigInProfile(home)
            runCurrent()
            viewModel.saveProfile(
                tv.tellyport.data.RegionalProfile(
                    id = "home", name = "Home", regionCode = "UK", latitude = 51.5, longitude = -0.12,
                    vpnBackend = VpnBackend.WIREGUARD, servers = listOf(editor.initialServer!!)
                )
            )
            runCurrent()
            assertTrue(viewModel.uiState.value.receivedPhoneConfigs.isEmpty())
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun mullvadSignIn_saysWhatWentWrong() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_mullvad_errors.json", storeJob)
        val api = FakeMullvadApi(
            ArrayDeque(
                listOf(
                    tv.tellyport.vpn.MullvadSignIn.Failed(tv.tellyport.vpn.MullvadSignInError.INVALID_ACCOUNT),
                    tv.tellyport.vpn.MullvadSignIn.Failed(tv.tellyport.vpn.MullvadSignInError.TOO_MANY_DEVICES),
                    tv.tellyport.vpn.MullvadSignIn.Failed(tv.tellyport.vpn.MullvadSignInError.UNAVAILABLE)
                )
            )
        )
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform(), mullvadApi = api)
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            viewModel.signInMullvad("12")
            runCurrent()
            assertEquals(context().getString(R.string.msg_mullvad_bad_number), viewModel.uiState.value.bannerMessage)
            assertTrue(api.added.isEmpty())
            for (message in listOf(R.string.msg_mullvad_no_account, R.string.msg_mullvad_too_many_devices, R.string.msg_mullvad_unavailable)) {
                viewModel.signInMullvad("1234-1234-1234-1234")
                runCurrent()
                assertEquals(context().getString(message), viewModel.uiState.value.bannerMessage)
                assertEquals(null, repository.getMullvadSnapshot())
            }
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun mullvadSignIn_dropsTheOlderMessageWhileItWaits() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_mullvad_older_message.json", storeJob)
        val api = FakeMullvadApi(addDelayMs = 1_000L)
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform(), mullvadApi = api)
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            viewModel.signInMullvad("12")
            runCurrent()
            assertEquals(context().getString(R.string.msg_mullvad_bad_number), viewModel.uiState.value.bannerMessage)

            viewModel.signInMullvad("1234123412341234")
            runCurrent()
            assertTrue(viewModel.uiState.value.mullvadBusy)
            assertEquals(null, viewModel.uiState.value.bannerMessage)

            advanceUntilIdle()
            assertEquals(context().getString(R.string.msg_mullvad_unavailable), viewModel.uiState.value.bannerMessage)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun mullvadSignInAgain_removesTheEarlierDevice_andSignOutRemovesTheLast() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_mullvad_again.json", storeJob)
        val api = FakeMullvadApi(ArrayDeque(listOf(tv.tellyport.vpn.MullvadSignIn.Done(mullvadDevice("dev-2")))))
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform(), mullvadApi = api)
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            repository.setMullvad(mullvadDevice("dev-1"))
            viewModel.signInMullvad("1234123412341234")
            runCurrent()
            assertEquals(listOf("dev-1"), api.removed)
            assertEquals("dev-2", repository.getMullvadSnapshot()?.deviceId)
            assertTrue(viewModel.uiState.value.mullvadSignedIn)

            api.removeWorks = false
            viewModel.signOutMullvad()
            runCurrent()
            assertEquals(listOf("dev-1", "dev-2"), api.removed)
            assertEquals(null, repository.getMullvadSnapshot())
            // Mullvad still lists it, so say where to remove it.
            assertEquals(
                context().getString(R.string.msg_mullvad_signed_out_device_kept, "Sample dev-2"),
                viewModel.uiState.value.bannerMessage
            )
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    private fun context() = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun mullvadSignOut_forgetsTheDeviceBeforeMullvadRemovesIt() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_mullvad_sign_out_order.json", storeJob)
        val api = FakeMullvadApi()
        var deviceWhileRemoving: tv.tellyport.data.MullvadDevice? = mullvadDevice("unset")
        api.whileRemoving = { deviceWhileRemoving = repository.getMullvadSnapshot() }
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform(), mullvadApi = api)
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            repository.setMullvad(mullvadDevice("dev-1"))
            viewModel.signOutMullvad()
            advanceUntilIdle()
            assertEquals(listOf("dev-1"), api.removed)
            // A switch started meanwhile finds no device to connect with.
            assertEquals(null, deviceWhileRemoving)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun mullvadSignOut_stopsATunnelLeftUpWithoutASession() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_mullvad_sign_out_warning.json", storeJob)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val engine = tv.tellyport.vpn.FakeBuiltInWireGuard(vpnState)
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform(), vpnState = vpnState, builtInWireGuard = engine)
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            val device = mullvadDevice("dev-1")
            repository.setMullvad(device)
            // As after a country-check warning: the tunnel is up but no session is saved.
            engine.start("gb-lon-wg-001", "[Interface]\nPrivateKey = ${device.privateKey}\n")
            runCurrent()
            assertEquals(null, repository.getActiveSessionSnapshot())

            viewModel.signOutMullvad()
            runCurrent()
            assertEquals(null, engine.runningServer.value)
            assertEquals(null, repository.getMullvadSnapshot())
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun phoneSignInAgain_whileMullvadIsOn_turnsItOffBeforeRemovingTheDevice() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_mullvad_phone_again.json", storeJob)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val engine = tv.tellyport.vpn.FakeBuiltInWireGuard(vpnState)
        val api = FakeMullvadApi(ArrayDeque(listOf(tv.tellyport.vpn.MullvadSignIn.Done(mullvadDevice("dev-2")))))
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform(), mullvadApi = api, vpnState = vpnState, builtInWireGuard = engine)
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            val earlier = mullvadDevice("dev-1")
            repository.setMullvad(earlier)
            engine.start("gb-lon-wg-001", "[Interface]\nPrivateKey = ${earlier.privateKey}\n")
            runCurrent()

            viewModel.handlePhoneSubmission(tv.tellyport.phone.PhoneSubmission(mullvadAccount = "1234123412341234"))
            runCurrent()
            assertEquals(null, engine.runningServer.value)
            assertEquals(listOf("dev-1"), api.removed)
            assertEquals("dev-2", repository.getMullvadSnapshot()?.deviceId)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun mullvadSignInAgain_savesTheNewDeviceBeforeMullvadRemovesTheEarlierOne() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_mullvad_sign_in_order.json", storeJob)
        val api = FakeMullvadApi(ArrayDeque(listOf(tv.tellyport.vpn.MullvadSignIn.Done(mullvadDevice("dev-2")))))
        var deviceIdWhileRemoving: String? = "unset"
        api.whileRemoving = { deviceIdWhileRemoving = repository.getMullvadSnapshot()?.deviceId }
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform(), mullvadApi = api)
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            repository.setMullvad(mullvadDevice("dev-1"))
            viewModel.signInMullvad("1234123412341234")
            advanceUntilIdle()
            assertEquals(listOf("dev-1"), api.removed)
            // A switch started while Mullvad deletes the earlier device uses the new one.
            assertEquals("dev-2", deviceIdWhileRemoving)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun addingProfilesForExitNodesTwiceAtOnce_addsEachCityOnce() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_exit_node_profiles.json", storeJob)
        val tailscale = object : tv.tellyport.vpn.EmbeddedTailscaleBackend {
            override val status = MutableStateFlow(
                tv.tellyport.vpn.EmbeddedTailscaleStatus(
                    engineAvailable = true,
                    authState = tv.tellyport.vpn.EmbeddedTailscaleAuthState.LoggedIn(
                        nodeName = "living-room-tv",
                        tailnetName = "example.ts.net",
                        exitNodes = listOf(tv.tellyport.vpn.TailscaleExitNode("n1", "tokyo-relative", "JP", "Tokyo"))
                    )
                )
            )
            override suspend fun startAndLogin(authKey: String?) = true
            override suspend fun selectExitNode(exitNodeIdOrName: String?) = true
            override suspend fun logout() {}
            override suspend fun stop() {}
        }
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform(), embeddedTailscale = tailscale)
        try {
            viewModel.addProfilesForExitNodes()
            viewModel.addProfilesForExitNodes()
            advanceUntilIdle()

            val tokyo = repository.profiles.first().filter { it.tunnelName == "tokyo-relative" }
            assertEquals(listOf("Tokyo"), tokyo.map { it.name })
        } finally {
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun twoPhoneSignInsAtOnce_leaveNoDeviceBehind() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_mullvad_twice.json", storeJob)
        val api = FakeMullvadApi(
            ArrayDeque(listOf(
                tv.tellyport.vpn.MullvadSignIn.Done(mullvadDevice("dev-1")),
                tv.tellyport.vpn.MullvadSignIn.Done(mullvadDevice("dev-2"))
            )),
            addDelayMs = 1_000L
        )
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform(), mullvadApi = api)
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            val submission = tv.tellyport.phone.PhoneSubmission(mullvadAccount = "1234123412341234")
            val first = async { viewModel.handlePhoneSubmission(submission) }
            val second = async { viewModel.handlePhoneSubmission(submission) }
            first.await()
            second.await()
            // The second sign-in removed the first one's device: nothing is left on the account.
            assertEquals(listOf("dev-1"), api.removed)
            assertEquals("dev-2", repository.getMullvadSnapshot()?.deviceId)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun twoPhoneSignInsAtOnce_showBusyUntilBothFinish() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_mullvad_busy.json", storeJob)
        val api = FakeMullvadApi(
            ArrayDeque(listOf(
                tv.tellyport.vpn.MullvadSignIn.Done(mullvadDevice("dev-1")),
                tv.tellyport.vpn.MullvadSignIn.Done(mullvadDevice("dev-2"))
            )),
            addDelayMs = 1_000L
        )
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform(), mullvadApi = api)
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            val submission = tv.tellyport.phone.PhoneSubmission(mullvadAccount = "1234123412341234")
            val first = async { viewModel.handlePhoneSubmission(submission) }
            val second = async { viewModel.handlePhoneSubmission(submission) }
            first.await()
            runCurrent()
            // The second sign-in is still talking to Mullvad.
            assertTrue(viewModel.uiState.value.mullvadBusy)
            second.await()
            runCurrent()
            assertFalse(viewModel.uiState.value.mullvadBusy)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun aPhoneSignIn_finishesWhenThePhonePageCloses() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_mullvad_page_closed.json", storeJob)
        val api = FakeMullvadApi(
            ArrayDeque(listOf(tv.tellyport.vpn.MullvadSignIn.Done(mullvadDevice("dev-1")))),
            addDelayMs = 1_000L
        )
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform(), mullvadApi = api)
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            val request = launch {
                viewModel.handlePhoneSubmission(tv.tellyport.phone.PhoneSubmission(mullvadAccount = "1234123412341234"))
            }
            advanceTimeBy(500L)
            // Leaving the page stops the phone server, cancelling the request mid sign-in.
            request.cancelAndJoin()
            advanceUntilIdle()
            assertEquals("dev-1", repository.getMullvadSnapshot()?.deviceId)
            assertFalse(viewModel.uiState.value.mullvadBusy)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun mullvadSignOut_stopsAProfileStillConnecting() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_mullvad_sign_out_connecting.json", storeJob)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        // The server never answers, so the switch is still waiting when the user signs out.
        val engine = tv.tellyport.vpn.FakeBuiltInWireGuard(vpnState)
        val viewModel = phoneViewModel(
            repository, FakePhoneEntryPlatform(),
            vpnState = vpnState,
            builtInWireGuard = engine,
            builtInServers = { tv.tellyport.vpn.BuiltInServers(listOf(tv.tellyport.data.WireGuardServer("gb-lon-wg-001", "[Interface]"))) }
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            repository.setMullvad(mullvadDevice("dev-1"))
            val london = RegionalProfile(
                id = "uk", name = "London", regionCode = "UK", latitude = 51.5, longitude = -0.12,
                vpnBackend = VpnBackend.MULLVAD, mullvadLocation = "gb-lon", setLocation = false
            )
            repository.upsertProfile(london)
            runCurrent()
            viewModel.activateProfile(london)
            runCurrent()
            assertEquals("gb-lon-wg-001", engine.runningServer.value)
            assertEquals(null, repository.getActiveSessionSnapshot())

            viewModel.signOutMullvad()
            runCurrent()
            assertEquals(null, engine.runningServer.value)
            assertEquals(null, repository.getMullvadSnapshot())
            advanceUntilIdle()
            assertEquals(null, repository.getActiveSessionSnapshot())
            assertEquals(listOf("gb-lon-wg-001"), engine.started)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun tryingAnotherServer_closesTheAppThatWasOpen_andReopensItOnTheNextServer() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_another_server.json", storeJob)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val servers = listOf("at-1", "at-2").map { tv.tellyport.data.WireGuardServer(it, "[Interface]\n# $it") }
        val engine = tv.tellyport.vpn.FakeBuiltInWireGuard(vpnState, answering = servers.map { it.name }.toSet())
        val intents = FakeIntentDispatcher()
        val closedOn = mutableListOf<Pair<String, String?>>()
        val viewModel = phoneViewModel(
            repository, FakePhoneEntryPlatform(),
            vpnState = vpnState,
            builtInWireGuard = engine,
            builtInServers = { tv.tellyport.vpn.BuiltInServers(it.servers) },
            intents = intents,
            forceStopApp = { closedOn += it to engine.runningServer.value }
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            // Two apps, so the one to reopen has to be the one that was open.
            val vienna = RegionalProfile(
                id = "at", name = "Vienna", regionCode = "AT", latitude = 48.2, longitude = 16.4,
                mappedPackages = listOf("com.example.other", "com.example.orf"),
                vpnBackend = VpnBackend.WIREGUARD, servers = servers, setLocation = false
            )
            repository.upsertProfile(vienna)
            runCurrent()
            viewModel.openApp(vienna, "com.example.orf")
            advanceUntilIdle()
            closedOn.clear()
            intents.startedActivities.clear()

            viewModel.tryAnotherServer(vienna)
            advanceUntilIdle()
            assertEquals(listOf<Pair<String, String?>>("com.example.orf" to "at-1"), closedOn)
            assertEquals("at-2", engine.runningServer.value)
            assertEquals(listOf("com.example.orf"), intents.startedActivities.map { it.`package` })

            // So is one no profile has, opened here from a launcher.
            viewModel.openApp(vienna, "com.example.news")
            advanceUntilIdle()
            closedOn.clear()
            intents.startedActivities.clear()
            viewModel.tryAnotherServer(vienna)
            advanceUntilIdle()
            assertEquals(listOf("com.example.news"), closedOn.map { it.first })
            assertEquals(listOf("com.example.news"), intents.startedActivities.map { it.`package` })
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun firstVpnMullvad_asksMullvadForItsServersOnlyOnceSignedIn() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_first_vpn_mullvad.json", storeJob)
        val relays = tv.tellyport.vpn.MullvadRelayList(
            relays = listOf(tv.tellyport.vpn.MullvadRelay("gb-lon-wg-001", "gb-lon", "Example Hosting", "key", "198.51.100.1")),
            cities = listOf(tv.tellyport.vpn.MullvadCity("gb-lon", "London", "UK", 51.51, -0.12))
        )
        var fetches = 0
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform(), mullvadRelays = { fetches++; relays })
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            repository.ensureSeeded()
            runCurrent()
            viewModel.chooseFirstVpn(VpnBackend.MULLVAD)
            runCurrent()
            assertEquals(0, fetches)
            assertTrue(repository.profiles.first().all { it.vpnBackend == VpnBackend.MULLVAD && it.mullvadLocation == null })

            repository.upsertProfile(repository.profiles.first().single { it.id == "preset-london" }.copy(vpnBackend = VpnBackend.UNCONFIGURED))
            repository.setMullvad(mullvadDevice("dev-1"))
            runCurrent()
            viewModel.chooseFirstVpn(VpnBackend.MULLVAD)
            runCurrent()
            assertEquals(1, fetches)
            assertEquals("gb-lon", repository.profiles.first().single { it.id == "preset-london" }.mullvadLocation)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun phoneEntry_withoutWifiOrEthernet_saysSo() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("vm_phone_entry_offline.json") }
        )
        val viewModel = phoneViewModel(ProfileRepository(dataStore), FakePhoneEntryPlatform(address = null))
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            viewModel.startPhoneEntry()
            runCurrent()
            assertEquals(PhoneEntryState.NoNetwork, viewModel.uiState.value.phoneEntry)
            viewModel.stopPhoneEntry()
            runCurrent()
            assertEquals(PhoneEntryState.Off, viewModel.uiState.value.phoneEntry)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun realLocationProfile_switchesWithoutMockLocationPermissions() = runTest(testDispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storeJob = SupervisorJob()
        val storeScope = CoroutineScope(storeJob + testDispatcher)
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = storeScope,
            produceFile = { tempFolder.root.resolve("vm_real_location_test.json") }
        )
        val repository = ProfileRepository(dataStore)
        val dispatcher = FakeIntentDispatcher()
        val vpnController = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val coordinator = ProfileActivationCoordinator(
            vpnController = vpnController,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, _ -> },
            stopMockLocation = { },
            pendingMockStart = java.util.concurrent.atomic.AtomicLong(0L),
            persistedSessionProvider = { repository.getActiveSessionSnapshot() },
            persistActiveSession = { repository.setActiveSession(it) },
            stabilizationDelayMs = 0L
        )
        val noPermissions = MockLocationPermissionStatus(
            isMockLocationAppSelected = false,
            hasFineLocationPermission = false,
            hasNotificationPermission = true,
            adbCommand = MockLocationPermissionChecker.buildAdbMockLocationCommand("tv.tellyport")
        )
        val viewModel = TellyportViewModel(
            appContext = context,
            lookUpConnection = { null },
            defaultNetworkFlow = kotlinx.coroutines.flow.flowOf(null),
            profileRepository = repository,
            vpnController = vpnController,
            vpnNetworkMonitor = VpnNetworkMonitor(context),
            permissionChecker = MockLocationPermissionChecker(context),
            shizukuForceStopper = ShizukuForceStopper(context),
            coordinator = coordinator,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            permissionStatusProvider = { noPermissions },
            shizukuStatusProvider = { ShizukuStatus(false, false, false) },
            loadInstalledApps = { emptyList() }
        )
        val collectorJob = launch { viewModel.uiState.collect { } }
        try {
            val home = RegionalProfile(
                id = "home", name = "Home", regionCode = "GB", latitude = 51.5, longitude = -0.12,
                vpnBackend = VpnBackend.NONE, setLocation = false
            )
            repository.upsertProfile(home)
            runCurrent()

            viewModel.activateProfile(home)
            advanceTimeBy(5_000L)
            runCurrent()
            assertTrue(coordinator.progress.value.toString(), coordinator.progress.value is ActivationProgress.Active)

            // A profile that sets the location still asks for what it needs.
            viewModel.activateProfile(home.copy(setLocation = true))
            runCurrent()
            assertEquals(context.getString(R.string.msg_allow_location_first), viewModel.uiState.value.bannerMessage)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun openingAnApp_closesItSwitchesThenOpensIt_andOpensItAsItIsOnceSwitched() = runTest(testDispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("vm_open_app.json") }
        )
        val repository = ProfileRepository(dataStore)
        val dispatcher = FakeIntentDispatcher()
        val vpnController = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val events = mutableListOf<String>()
        // Holds back the next app being closed, which can't be interrupted, until it's run.
        var holdNextClose = false
        var heldClose: Runnable? = null
        val closingDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (holdNextClose) {
                    holdNextClose = false
                    heldClose = block
                } else {
                    testDispatcher.dispatch(context, block)
                }
            }
        }
        var checkCountry = false
        val coordinator = ProfileActivationCoordinator(
            vpnController = vpnController,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sessionId ->
                mockStatus.value = MockLocationStatus(
                    isActive = true, sessionId = sessionId, activeProfileId = profile.id,
                    activeProfileName = profile.name, configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude, configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters, injectionCount = 1L
                )
            },
            stopMockLocation = { mockStatus.value = MockLocationStatus() },
            persistedSessionProvider = { repository.getActiveSessionSnapshot() },
            persistActiveSession = { repository.setActiveSession(it) },
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { checkCountry },
            useLocalConnectionInRightCountryProvider = { checkCountry },
            egressCountryVerifier = tv.tellyport.vpn.EgressCountryVerifier(
                lookup = object : tv.tellyport.vpn.EgressCountryLookup {
                    override suspend fun fetchEgressCountryCode(): String = "US"
                }
            )
        )
        val requests = MutableStateFlow<tv.tellyport.apps.OpenAppRequest?>(null)
        fun screen(requests: MutableStateFlow<tv.tellyport.apps.OpenAppRequest?>) = TellyportViewModel(
            appContext = context,
            lookUpConnection = { null },
            defaultNetworkFlow = kotlinx.coroutines.flow.flowOf(null),
            profileRepository = repository,
            vpnController = vpnController,
            vpnNetworkMonitor = VpnNetworkMonitor(context),
            permissionChecker = MockLocationPermissionChecker(context),
            shizukuForceStopper = ShizukuForceStopper(context),
            coordinator = coordinator,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            permissionStatusProvider = {
                MockLocationPermissionStatus(
                    isMockLocationAppSelected = true,
                    hasFineLocationPermission = true,
                    hasNotificationPermission = true,
                    adbCommand = MockLocationPermissionChecker.buildAdbMockLocationCommand("tv.tellyport")
                )
            },
            shizukuStatusProvider = { ShizukuStatus(false, false, false) },
            loadInstalledApps = { emptyList() },
            ioDispatcher = closingDispatcher,
            forceStopApp = { events.add("close $it") },
            openAppRequests = requests,
            takeOpenAppRequest = { request -> request.takeIf { requests.compareAndSet(it, null) } }
        )
        val viewModel = screen(requests)
        val collectorJob = launch { viewModel.uiState.collect { } }
        try {
            // No VPN to wait for: the location alone makes it New York.
            val ny = RegionalProfile(
                id = "ny", name = "New York", regionCode = "US", latitude = 40.71, longitude = -74.0,
                vpnBackend = VpnBackend.NONE, mappedPackages = listOf("com.cbs.ott")
            )
            repository.upsertProfile(ny)
            runCurrent()

            viewModel.openApp(ny, "com.cbs.ott")
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals(listOf("close com.cbs.ott"), events)
            val first = dispatcher.startedActivities.single()
            assertEquals("com.cbs.ott", first.`package`)
            assertTrue("reopened cleanly", first.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK != 0)

            // Already in New York: it opens as it is.
            viewModel.openApp(ny, "com.cbs.ott")
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals(listOf("close com.cbs.ott"), events)
            assertEquals(2, dispatcher.startedActivities.size)
            assertEquals(0, dispatcher.startedActivities.last().flags and Intent.FLAG_ACTIVITY_CLEAR_TASK)

            // A shortcut for an app no profile has any more opens nothing, and says so.
            requests.value = tv.tellyport.apps.OpenAppRequest("ny", "bbc.iplayer.android")
            runCurrent()
            assertEquals(2, dispatcher.startedActivities.size)
            assertEquals(context.getString(R.string.msg_shortcut_out_of_date), viewModel.uiState.value.bannerMessage)

            requests.value = tv.tellyport.apps.OpenAppRequest("ny", "com.cbs.ott")
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals(3, dispatcher.startedActivities.size)
            assertEquals(null, requests.value)

            // A launcher names only the app: it opens in its own profile's region.
            requests.value = tv.tellyport.apps.OpenAppRequest(null, "com.cbs.ott")
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals(4, dispatcher.startedActivities.size)
            assertEquals("com.cbs.ott", dispatcher.startedActivities.last().`package`)
            assertEquals(null, requests.value)

            // An app no profile has (the launcher's list was out of date) opens as it is, unclosed.
            requests.value = tv.tellyport.apps.OpenAppRequest(null, "com.example.news")
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals(5, dispatcher.startedActivities.size)
            assertEquals("com.example.news", dispatcher.startedActivities.last().`package`)
            assertEquals(listOf("close com.cbs.ott"), events)
            assertEquals(Opening.Over, viewModel.opening.value)

            // A profile picked in a launcher needn't have the app.
            val london = ny.copy(id = "ldn", name = "London", regionCode = "GB", latitude = 51.5, longitude = -0.12, mappedPackages = emptyList())
            repository.upsertProfile(london)
            runCurrent()
            requests.value = tv.tellyport.apps.OpenAppRequest("ldn", "com.example.news", fromLauncher = true)
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals(6, dispatcher.startedActivities.size)
            assertEquals("com.example.news", dispatcher.startedActivities.last().`package`)
            assertEquals("close com.example.news", events.last())
            assertTrue(coordinator.isProfileCurrentlySatisfied(london))

            // One deleted since leaves it to the profile that has the app, or none.
            requests.value = tv.tellyport.apps.OpenAppRequest("gone", "com.cbs.ott", fromLauncher = true)
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals(7, dispatcher.startedActivities.size)
            assertEquals("com.cbs.ott", dispatcher.startedActivities.last().`package`)
            assertTrue(coordinator.isProfileCurrentlySatisfied(ny))

            // Another app chosen part way: the first one ending doesn't end the wait for the second.
            val waiting = ny.copy(id = "waiting", vpnBackend = VpnBackend.TAILSCALE, mappedPackages = listOf("com.example.player", "com.example.other"))
            repository.upsertProfile(waiting)
            requests.value = tv.tellyport.apps.OpenAppRequest(null, "com.example.player")
            runCurrent()
            assertEquals(Opening.Working, viewModel.opening.value)
            val seen = mutableListOf<Opening>()
            val watching = launch { viewModel.opening.collect { seen += it } }
            runCurrent()
            requests.value = tv.tellyport.apps.OpenAppRequest(null, "com.example.other")
            runCurrent()
            assertEquals(listOf<Opening>(Opening.Working), seen)
            assertTrue(coordinator.progress.value.toString(), coordinator.progress.value is ActivationProgress.InProgress)
            watching.cancel()

            // Cancelled part way: the app never opens, and the region goes off again.
            viewModel.openApp(waiting, "com.example.player")
            runCurrent()
            assertEquals(Opening.Working, viewModel.opening.value)
            assertTrue(coordinator.progress.value.toString(), coordinator.progress.value is ActivationProgress.InProgress)
            viewModel.cancelOpening(this)
            advanceTimeBy(120_000L)
            runCurrent()
            assertEquals(7, dispatcher.startedActivities.size)
            assertEquals(ActivationProgress.Idle, coordinator.progress.value)
            assertEquals(false, mockStatus.value.isActive)

            // Cancelled while its app is still closing, then another chosen: only the first goes off.
            holdNextClose = true
            viewModel.openApp(waiting, "com.example.player")
            runCurrent()
            viewModel.cancelOpening(this)
            viewModel.openApp(waiting, "com.example.other")
            runCurrent()
            assertEquals(Opening.Working, viewModel.opening.value)
            heldClose!!.run()
            runCurrent()
            assertEquals("close com.example.other", events.last())
            assertEquals(Opening.Working, viewModel.opening.value)
            assertTrue(coordinator.progress.value.toString(), coordinator.progress.value is ActivationProgress.InProgress)
            viewModel.cancelOpening(this)
            runCurrent()

            // Another chosen from another screen, while this one's app is still closing: only that opens.
            holdNextClose = true
            viewModel.openApp(waiting, "com.example.player")
            runCurrent()
            val launcherRequests = MutableStateFlow<tv.tellyport.apps.OpenAppRequest?>(null)
            val launcherScreen = screen(launcherRequests)
            launcherRequests.value = tv.tellyport.apps.OpenAppRequest(null, "com.cbs.ott")
            runCurrent()
            heldClose!!.run()
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals("close com.cbs.ott", events.last())
            assertEquals("com.cbs.ott", dispatcher.startedActivities.last().`package`)
            assertEquals("ny", (coordinator.progress.value as? ActivationProgress.Active)?.profileId)
            assertEquals(Opening.Over, launcherScreen.opening.value)
            assertEquals(Opening.Over, viewModel.opening.value)

            // One that can't switch says why.
            viewModel.openApp(ny.copy(vpnBackend = VpnBackend.UNCONFIGURED), "com.cbs.ott")
            runCurrent()
            assertEquals(Opening.Failed(context.getString(R.string.msg_choose_vpn_first, "New York")), viewModel.opening.value)

            // With no VPN chosen, it still opens when this connection is already in its country.
            viewModel.disconnectAll()
            advanceTimeBy(5_000L)
            runCurrent()
            checkCountry = true
            val openedBefore = dispatcher.startedActivities.size
            viewModel.openApp(ny.copy(vpnBackend = VpnBackend.UNCONFIGURED), "com.cbs.ott")
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals(Opening.Over, viewModel.opening.value)
            assertEquals(openedBefore + 1, dispatcher.startedActivities.size)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun openAppRequests_waitUntilActivityResumed_whenAlreadyActiveOrColdStart() = runTest(testDispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("open_app_wait_resume.json") }
        )
        val repository = ProfileRepository(dataStore)
        val events = mutableListOf<String>()
        val dispatcher = FakeIntentDispatcher()
        val vpnController = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val coordinator = ProfileActivationCoordinator(
            vpnController = vpnController,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sessionId ->
                mockStatus.value = MockLocationStatus(
                    isActive = true, sessionId = sessionId, activeProfileId = profile.id,
                    activeProfileName = profile.name, configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude, configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters, injectionCount = 1L
                )
            },
            stopMockLocation = { mockStatus.value = MockLocationStatus() },
            persistedSessionProvider = { repository.getActiveSessionSnapshot() },
            persistActiveSession = { repository.setActiveSession(it) },
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { false }
        )
        val ny = RegionalProfile(
            id = "ny", name = "New York", regionCode = "US", latitude = 40.71, longitude = -74.0,
            vpnBackend = VpnBackend.NONE, mappedPackages = listOf("com.cbs.ott")
        )
        repository.upsertProfile(ny)

        // Cold start: a request posted before MainActivity resumes waits for onAppResumed().
        val coldRequest = tv.tellyport.apps.OpenAppRequest(null, "com.cbs.ott")
        val requests = MutableStateFlow<tv.tellyport.apps.OpenAppRequest?>(coldRequest)
        val viewModel = TellyportViewModel(
            appContext = context,
            lookUpConnection = { null },
            defaultNetworkFlow = kotlinx.coroutines.flow.flowOf(null),
            profileRepository = repository,
            vpnController = vpnController,
            vpnNetworkMonitor = VpnNetworkMonitor(context),
            permissionChecker = MockLocationPermissionChecker(context),
            shizukuForceStopper = ShizukuForceStopper(context),
            coordinator = coordinator,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            permissionStatusProvider = {
                MockLocationPermissionStatus(
                    isMockLocationAppSelected = true,
                    hasFineLocationPermission = true,
                    hasNotificationPermission = true,
                    adbCommand = MockLocationPermissionChecker.buildAdbMockLocationCommand("tv.tellyport")
                )
            },
            shizukuStatusProvider = { ShizukuStatus(false, false, false) },
            loadInstalledApps = { emptyList() },
            ioDispatcher = testDispatcher,
            forceStopApp = { events.add("close $it") },
            openAppRequests = requests,
            takeOpenAppRequest = { request -> request.takeIf { requests.compareAndSet(it, null) } },
            initiallyResumed = false
        )
        val collectorJob = launch { viewModel.uiState.collect { } }
        try {
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals(0, dispatcher.startedActivities.size)
            assertEquals(coldRequest, requests.value)

            viewModel.onAppResumed()
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals(1, dispatcher.startedActivities.size)
            assertEquals("com.cbs.ott", dispatcher.startedActivities.last().`package`)
            assertEquals(null, requests.value)

            // Warm start while profile is already active: pausing MainActivity holds the next
            // launcher request until MainActivity resumes so it doesn't race MainActivity to front.
            viewModel.onAppPaused()
            val warmRequest = tv.tellyport.apps.OpenAppRequest(null, "com.cbs.ott")
            requests.value = warmRequest
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals(1, dispatcher.startedActivities.size)
            assertEquals(warmRequest, requests.value)

            viewModel.onAppResumed()
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals(2, dispatcher.startedActivities.size)
            assertEquals("com.cbs.ott", dispatcher.startedActivities.last().`package`)
            assertEquals(0, dispatcher.startedActivities.last().flags and Intent.FLAG_ACTIVITY_CLEAR_TASK)
            assertEquals(listOf("close com.cbs.ott"), events)
            assertEquals(null, requests.value)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun openApp_whenNotInstalled_opensPlayStoreListing() = runTest(testDispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("open_app_uninstalled.json") }
        )
        val repository = ProfileRepository(dataStore)
        val events = mutableListOf<String>()
        val started = mutableListOf<Intent>()
        val dispatcher = object : tv.tellyport.vpn.IntentDispatcher {
            override fun sendBroadcast(intent: Intent) = Unit
            override fun startActivity(intent: Intent): Boolean {
                started += intent
                return true
            }
            override fun resolveLaunchIntent(packageName: String): Intent? = null
        }
        val vpnController = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val coordinator = ProfileActivationCoordinator(
            vpnController = vpnController,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, _ -> },
            stopMockLocation = { mockStatus.value = MockLocationStatus() },
            persistedSessionProvider = { repository.getActiveSessionSnapshot() },
            persistActiveSession = { repository.setActiveSession(it) },
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { false }
        )
        val viewModel = TellyportViewModel(
            appContext = context,
            lookUpConnection = { null },
            defaultNetworkFlow = kotlinx.coroutines.flow.flowOf(null),
            profileRepository = repository,
            vpnController = vpnController,
            vpnNetworkMonitor = VpnNetworkMonitor(context),
            permissionChecker = MockLocationPermissionChecker(context),
            shizukuForceStopper = ShizukuForceStopper(context),
            coordinator = coordinator,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            permissionStatusProvider = {
                MockLocationPermissionStatus(
                    isMockLocationAppSelected = true,
                    hasFineLocationPermission = true,
                    hasNotificationPermission = true,
                    adbCommand = MockLocationPermissionChecker.buildAdbMockLocationCommand("tv.tellyport")
                )
            },
            shizukuStatusProvider = { ShizukuStatus(false, false, false) },
            loadInstalledApps = { emptyList() },
            ioDispatcher = testDispatcher,
            forceStopApp = { events.add("close $it") }
        )
        try {
            val austria = RegionalProfile(
                id = "at",
                name = "Vienna",
                regionCode = "AT",
                latitude = 48.2082,
                longitude = 16.3738,
                vpnBackend = VpnBackend.MULLVAD,
                mullvadLocation = "at-vie",
                mappedPackages = listOf("com.nousguide.android.orftvthek")
            )

            viewModel.openApp(austria, "com.nousguide.android.orftvthek")
            runCurrent()

            assertEquals(emptyList<String>(), events)
            val launched = started.single()
            assertEquals(Intent.ACTION_VIEW, launched.action)
            assertEquals("market://details?id=com.nousguide.android.orftvthek", launched.dataString)
        } finally {
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun openApp_withDeepLinkWhenPackageInstalledWithoutLauncher_activatesAndLaunchesDeepLink() = runTest(testDispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("open_app_deeplink_no_launcher.json") }
        )
        val repository = ProfileRepository(dataStore)
        val started = mutableListOf<Intent>()
        val dispatcher = object : tv.tellyport.vpn.IntentDispatcher {
            override fun sendBroadcast(intent: Intent) = Unit
            override fun startActivity(intent: Intent): Boolean {
                started += intent
                return true
            }
            override fun resolveLaunchIntent(packageName: String): Intent? = null
            override fun isPackageInstalled(packageName: String): Boolean = packageName == "com.cbs.ott"
        }
        val vpnController = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val coordinator = ProfileActivationCoordinator(
            vpnController = vpnController,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sessionId ->
                mockStatus.value = MockLocationStatus(
                    isActive = true, sessionId = sessionId, activeProfileId = profile.id,
                    activeProfileName = profile.name, configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude, configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters, injectionCount = 1L
                )
            },
            stopMockLocation = { mockStatus.value = MockLocationStatus() },
            persistedSessionProvider = { repository.getActiveSessionSnapshot() },
            persistActiveSession = { repository.setActiveSession(it) },
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { false }
        )
        val viewModel = TellyportViewModel(
            appContext = context,
            lookUpConnection = { null },
            defaultNetworkFlow = kotlinx.coroutines.flow.flowOf(null),
            profileRepository = repository,
            vpnController = vpnController,
            vpnNetworkMonitor = VpnNetworkMonitor(context),
            permissionChecker = MockLocationPermissionChecker(context),
            shizukuForceStopper = ShizukuForceStopper(context),
            coordinator = coordinator,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            permissionStatusProvider = {
                MockLocationPermissionStatus(
                    isMockLocationAppSelected = true,
                    hasFineLocationPermission = true,
                    hasNotificationPermission = true,
                    adbCommand = MockLocationPermissionChecker.buildAdbMockLocationCommand("tv.tellyport")
                )
            },
            shizukuStatusProvider = { ShizukuStatus(false, false, false) },
            loadInstalledApps = { emptyList() },
            ioDispatcher = testDispatcher,
            forceStopApp = {}
        )
        try {
            val ny = RegionalProfile(
                id = "ny",
                name = "New York",
                regionCode = "US",
                latitude = 40.71,
                longitude = -74.0,
                vpnBackend = VpnBackend.NONE,
                mappedPackages = listOf("com.cbs.ott")
            )
            repository.upsertProfile(ny)
            runCurrent()

            viewModel.openApp(ny, "com.cbs.ott", linkUri = "https://www.paramountplus.com/shows/123")
            advanceTimeBy(5_000L)
            runCurrent()

            val launched = started.single()
            assertEquals("com.cbs.ott", launched.`package`)
            assertEquals("https://www.paramountplus.com/shows/123", launched.dataString)
        } finally {
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun openAnyway_opensTheAppThatAFlaggedServerKeptClosed() = runTest(testDispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("open_anyway.json") }
        )
        val repository = ProfileRepository(dataStore)
        val started = mutableListOf<Intent>()
        val dispatcher = object : tv.tellyport.vpn.IntentDispatcher {
            override fun sendBroadcast(intent: Intent) = Unit
            override fun startActivity(intent: Intent): Boolean {
                started += intent
                return true
            }
            override fun resolveLaunchIntent(packageName: String): Intent? = null
            override fun isPackageInstalled(packageName: String): Boolean = packageName == "com.cbs.ott"
        }
        val vpnController = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = true, networkHandle = 5L, inferredBackend = tv.tellyport.vpn.InferredVpnBackend.TAILSCALE))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val coordinator = ProfileActivationCoordinator(
            vpnController = vpnController,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sessionId ->
                mockStatus.value = MockLocationStatus(
                    isActive = true, sessionId = sessionId, activeProfileId = profile.id,
                    activeProfileName = profile.name, configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude, configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters, injectionCount = 1L
                )
            },
            stopMockLocation = { mockStatus.value = MockLocationStatus() },
            persistedSessionProvider = { repository.getActiveSessionSnapshot() },
            persistActiveSession = { repository.setActiveSession(it) },
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = tv.tellyport.vpn.EgressCountryVerifier(object : tv.tellyport.vpn.EgressCountryLookup {
                override suspend fun fetchEgressCountryCode() = "US"
                override suspend fun fetchEgress() = tv.tellyport.vpn.EgressInfo(
                    countryCode = "US",
                    exit = tv.tellyport.data.VpnExit(ip = "203.0.113.5", streaming = tv.tellyport.data.IpSignalLevel.RED)
                )
            })
        )
        val viewModel = TellyportViewModel(
            appContext = context,
            lookUpConnection = { null },
            defaultNetworkFlow = kotlinx.coroutines.flow.flowOf(null),
            profileRepository = repository,
            vpnController = vpnController,
            vpnNetworkMonitor = VpnNetworkMonitor(context),
            permissionChecker = MockLocationPermissionChecker(context),
            shizukuForceStopper = ShizukuForceStopper(context),
            coordinator = coordinator,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            permissionStatusProvider = {
                MockLocationPermissionStatus(
                    isMockLocationAppSelected = true,
                    hasFineLocationPermission = true,
                    hasNotificationPermission = true,
                    adbCommand = MockLocationPermissionChecker.buildAdbMockLocationCommand("tv.tellyport")
                )
            },
            shizukuStatusProvider = { ShizukuStatus(false, false, false) },
            loadInstalledApps = { emptyList() },
            ioDispatcher = testDispatcher,
            forceStopApp = {}
        )
        try {
            val ny = RegionalProfile(
                id = "ny",
                name = "New York",
                regionCode = "US",
                latitude = 40.71,
                longitude = -74.0,
                vpnBackend = VpnBackend.TAILSCALE,
                mappedPackages = listOf("com.cbs.ott")
            )
            repository.upsertProfile(ny)
            runCurrent()

            val link = "https://www.paramountplus.com/shows/123"
            viewModel.openApp(ny, "com.cbs.ott", linkUri = link)
            advanceTimeBy(30_000L)
            runCurrent()
            assertEquals(emptyList<Intent>(), started)
            val failed = viewModel.opening.value as Opening.Failed
            assertEquals(tv.tellyport.vpn.OpenAnyway("ny", "com.cbs.ott", link), failed.openAnyway)

            // Auto-switch's panel offers the same.
            viewModel.showOpenAnyway()
            assertEquals(failed, viewModel.opening.value)

            viewModel.openAnyway(failed.openAnyway!!)
            advanceTimeBy(30_000L)
            runCurrent()
            assertEquals(link, started.single().dataString)
            assertEquals(Opening.Over, viewModel.opening.value)

            viewModel.showOpenAnyway()
            assertEquals("Nothing to offer any more", Opening.Over, viewModel.opening.value)
        } finally {
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun onVpnPermissionResult_updatesStateAndShowsGeneralMessages() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("vm_vpn_perm.json") }
        )
        val repository = ProfileRepository(dataStore)
        var allowed = false
        val viewModel = phoneViewModel(
            repository = repository,
            platform = FakePhoneEntryPlatform(),
            builtInVpnAllowedProvider = { allowed }
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            runCurrent()
            assertFalse(viewModel.uiState.value.builtInVpnAllowed)

            viewModel.onVpnPermissionResult(false)
            runCurrent()
            assertFalse(viewModel.uiState.value.builtInVpnAllowed)
            assertEquals("Tellyport needs the VPN permission to connect.", viewModel.uiState.value.bannerMessage)

            allowed = true
            viewModel.onVpnPermissionResult(true)
            runCurrent()
            assertTrue(viewModel.uiState.value.builtInVpnAllowed)
            assertEquals("Tellyport can now connect to a VPN.", viewModel.uiState.value.bannerMessage)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun signInEmbeddedTailscale_failureRefreshesBuiltInVpnAllowed() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("vm_ts_revoke.json") }
        )
        val repository = ProfileRepository(dataStore)
        var allowed = true
        val failingTailscale = object : tv.tellyport.vpn.EmbeddedTailscaleBackend {
            private val _status = MutableStateFlow(
                tv.tellyport.vpn.EmbeddedTailscaleStatus(
                    engineAvailable = true,
                    vpnPermissionGranted = true,
                    authState = tv.tellyport.vpn.EmbeddedTailscaleAuthState.LoggedOut
                )
            )
            override val status = _status
            override fun refreshVpnPermission() {}
            override suspend fun startAndLogin(authKey: String?): Boolean {
                allowed = false
                _status.value = _status.value.copy(
                    vpnPermissionGranted = false,
                    errorMessage = "Grant Android VPN permission to Tellyport before starting Built-in Tailscale."
                )
                return false
            }
            override suspend fun reauthenticate(): Boolean = false
            override suspend fun selectExitNode(exitNodeIdOrName: String?): Boolean = false
            override suspend fun stop() {}
            override suspend fun logout() {}
        }
        val viewModel = phoneViewModel(
            repository = repository,
            platform = FakePhoneEntryPlatform(),
            embeddedTailscale = failingTailscale,
            builtInVpnAllowedProvider = { allowed }
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            viewModel.refreshDiagnostics()
            runCurrent()
            assertTrue(viewModel.uiState.value.builtInVpnAllowed)

            viewModel.signInEmbeddedTailscale()
            runCurrent()

            assertFalse(viewModel.uiState.value.builtInVpnAllowed)
            assertFalse(viewModel.uiState.value.embeddedTailscaleStatus.vpnPermissionGranted)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun testingAFriend_saysWhenTheirConnectionDoesntAnswer_orIsntOnThisDevice() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_friend_test.json", storeJob)
        repository.ensureSeeded()
        val london = repository.profiles.first().first { it.id == "preset-london" }
        repository.upsertProfile(
            london.copy(vpnBackend = VpnBackend.WIREGUARD, servers = listOf(tv.tellyport.data.WireGuardServer("gb-london-1", "[Interface]")))
        )
        val priya = tv.tellyport.data.Friend(
            name = "Priya",
            connection = tv.tellyport.data.FriendConnection("preset-london", "gb-london-1")
        )
        var allowed = false
        val viewModel = phoneViewModel(
            repository = repository,
            platform = FakePhoneEntryPlatform(),
            builtInVpnAllowedProvider = { allowed }
        )
        fun message() = (viewModel.friendTest.value as FriendTest.Done).message
        try {
            viewModel.testFriend(priya)
            assertEquals(FriendTest.Running(priya.id), viewModel.friendTest.value)
            advanceUntilIdle()
            assertEquals("Allow Tellyport's VPN first, in Setup.", message())
            allowed = true
            viewModel.testFriend(priya)
            advanceUntilIdle()
            assertEquals("Couldn't connect.", message())
            viewModel.testFriend(priya.copy(connection = priya.connection!!.copy(name = "gb-london-2")))
            advanceUntilIdle()
            assertTrue(message(), message().contains("isn't on this device"))
        } finally {
            storeJob.cancel()
        }
    }

    @Test
    fun importWireGuardConfigFiles_placesMatchedQueuesUnmatchedAndReportsInvalid() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_upload_settings.json", storeJob)
        repository.ensureSeeded()
        val files = listOf(
            tv.tellyport.phone.UploadedConfigFile("gb-lon-wg-001.conf", "[Interface]\n# lon".toByteArray()),
            tv.tellyport.phone.UploadedConfigFile("mystery.conf", "[Interface]\n# unknown".toByteArray()),
            tv.tellyport.phone.UploadedConfigFile("notes.txt", "not wireguard".toByteArray())
        )
        val viewModel = phoneViewModel(
            repository = repository,
            platform = FakePhoneEntryPlatform(),
            readConfigFiles = { files }
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            viewModel.openSettings(SettingsPage.VPN)
            viewModel.importWireGuardConfigFiles(listOf(android.net.Uri.parse("content://example/1")), forOpenEditor = false)
            advanceUntilIdle()

            val london = repository.profiles.first().first { it.id == "preset-london" }
            assertEquals(VpnBackend.WIREGUARD, london.vpnBackend)
            assertEquals(listOf("gb-lon-wg-001"), london.servers.map { it.name })
            assertEquals(listOf("mystery.conf"), viewModel.uiState.value.receivedPhoneConfigs.map { it.fileName })
            val banner = viewModel.uiState.value.bannerMessage.orEmpty()
            assertTrue(banner, banner.contains("London"))
            assertTrue(banner, banner.contains("1 needs a city"))
            assertTrue(banner, banner.contains("notes.txt.conf"))

            // Choosing the unmatched config from VPN settings returns to VPN settings.
            viewModel.useReceivedPhoneConfigInProfile(viewModel.uiState.value.receivedPhoneConfigs.single())
            runCurrent()
            val dest = viewModel.uiState.value.destination as TellyportDestination.ProfileEditor
            assertEquals(TellyportDestination.Settings(SettingsPage.VPN), dest.returnTo)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun importWireGuardConfigFiles_forOpenEditor_addsValidReportsInvalidAndDropsIfEditorClosed() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_upload_editor.json", storeJob)
        repository.ensureSeeded()
        var nextFiles = listOf(
            tv.tellyport.phone.UploadedConfigFile("gb-lon-wg-001.conf", "[Interface]\n# lon".toByteArray()),
            tv.tellyport.phone.UploadedConfigFile("bad.conf", "nope".toByteArray())
        )
        var onRead: (() -> Unit)? = null
        val viewModel = phoneViewModel(
            repository = repository,
            platform = FakePhoneEntryPlatform(),
            readConfigFiles = {
                onRead?.invoke()
                nextFiles
            }
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            val london = repository.profiles.first().first { it.id == "preset-london" }
            viewModel.openEditProfile(london)
            viewModel.importWireGuardConfigFiles(listOf(android.net.Uri.parse("content://example/2")), forOpenEditor = true)
            advanceUntilIdle()

            assertEquals(listOf("gb-lon-wg-001"), viewModel.editorServers.value.map { it.name })
            assertTrue(viewModel.editorUploadMessage.value.orEmpty().contains("bad.conf"))

            // Leaving the editor clears any unconsumed editorServers so they cannot leak into another profile.
            viewModel.navigateBack()
            assertTrue(viewModel.editorServers.value.isEmpty())
            assertEquals(null, viewModel.editorUploadMessage.value)

            // If the editor closes and another identical new-profile editor opens while reading,
            // the abandoned upload must still be rejected by its session token.
            viewModel.openCreateProfile()
            nextFiles = listOf(tv.tellyport.phone.UploadedConfigFile("late.conf", "[Interface]\n# late".toByteArray()))
            onRead = {
                viewModel.navigateBack()
                viewModel.openCreateProfile()
            }
            viewModel.importWireGuardConfigFiles(listOf(android.net.Uri.parse("content://example/3")), forOpenEditor = true)
            advanceUntilIdle()

            assertTrue(viewModel.editorServers.value.isEmpty())
            assertEquals(null, viewModel.editorUploadMessage.value)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun exportProfilesBackupToFile_writesSecretFreeJsonAndReportsOutcome() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_export_backup.json", storeJob)
        repository.ensureSeeded()
        val london = repository.profiles.first().first { it.id == "preset-london" }
        repository.upsertProfile(
            london.copy(
                vpnBackend = VpnBackend.WIREGUARD,
                servers = listOf(tv.tellyport.data.WireGuardServer("gb-lon", "[Interface]\nPrivateKey = secret"))
            )
        )
        var writtenJson: String? = null
        var failWrite = false
        val viewModel = phoneViewModel(
            repository = repository,
            platform = FakePhoneEntryPlatform(),
            writeBackupFile = { _, json ->
                if (failWrite) throw java.io.IOException("disk full")
                writtenJson = json
            }
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            val sam = tv.tellyport.data.Friend(name = "Sam", place = "Boston")
            repository.saveFriend(sam)
            viewModel.exportProfilesBackupToFile(android.net.Uri.parse("content://example/backup.json"))
            advanceUntilIdle()

            val exported = writtenJson
            assertNotNull(exported)
            assertFalse("WireGuard private keys must not be exported", exported!!.contains("PrivateKey"))
            val parsed = tv.tellyport.data.ProfileBackupCodec.parseBackupJson(exported)
            assertEquals(listOf(sam), parsed.friends)
            assertEquals(repository.profiles.first().size, parsed.profiles.size)
            assertEquals("Backup saved.", viewModel.uiState.value.bannerMessage)

            failWrite = true
            viewModel.exportProfilesBackupToFile(android.net.Uri.parse("content://example/backup.json"))
            advanceUntilIdle()
            assertEquals("Couldn't save the backup.", viewModel.uiState.value.bannerMessage)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun importProfilesBackupFromFile_stagesForConfirmationAndHandlesErrors() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_import_backup.json", storeJob)
        repository.ensureSeeded()
        val wgServer = tv.tellyport.data.WireGuardServer("gb-lon-wg-001", "[Interface]\nPrivateKey = secret")
        val london = repository.profiles.first().first { it.id == "preset-london" }
        val newYork = repository.profiles.first().first { it.id == "preset-ny" }
        repository.upsertProfile(london.copy(vpnBackend = VpnBackend.WIREGUARD, servers = listOf(wgServer)))

        // Round-trip including London: no WireGuard profiles deleted, and London keeps its server after confirm.
        val exportedWithLondon = tv.tellyport.data.ProfileBackupCodec.exportJson(
            listOf(london.copy(name = "UK Backup"))
        )
        var nextPayload: () -> String = { exportedWithLondon }
        val viewModel = phoneViewModel(
            repository = repository,
            platform = FakePhoneEntryPlatform(),
            readBackupFile = { nextPayload() }
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            viewModel.importProfilesBackupFromFile(android.net.Uri.parse("content://example/backup.json"))
            advanceUntilIdle()

            val staged = viewModel.uiState.value.pendingPhoneBackup
            assertNotNull(staged)
            assertEquals(1, staged!!.profileCount)
            assertTrue(staged.fromFile)
            assertEquals(0, staged.deletedWireGuardProfileCount)
            // Current profiles are untouched until the user confirms.
            assertTrue(repository.profiles.first().size > 1)

            viewModel.confirmPhoneBackup()
            advanceUntilIdle()
            assertEquals(null, viewModel.uiState.value.pendingPhoneBackup)
            val restored = repository.profiles.first().single()
            assertEquals("UK Backup", restored.name)
            assertEquals(listOf(wgServer), restored.servers)

            // Importing a backup that omits London warns that 1 WireGuard profile's configs will be deleted.
            nextPayload = { tv.tellyport.data.ProfileBackupCodec.exportJson(listOf(newYork)) }
            viewModel.importProfilesBackupFromFile(android.net.Uri.parse("content://example/omit-wg.json"))
            advanceUntilIdle()
            assertEquals(1, viewModel.uiState.value.pendingPhoneBackup?.deletedWireGuardProfileCount)
            viewModel.discardPhoneBackup()
            advanceUntilIdle()

            nextPayload = { "{not valid json" }
            viewModel.importProfilesBackupFromFile(android.net.Uri.parse("content://example/bad.json"))
            advanceUntilIdle()
            assertEquals(null, viewModel.uiState.value.pendingPhoneBackup)
            assertTrue(viewModel.uiState.value.bannerMessage.orEmpty().contains("Invalid backup JSON"))

            nextPayload = { throw java.io.IOException("unreadable") }
            viewModel.importProfilesBackupFromFile(android.net.Uri.parse("content://example/missing.json"))
            advanceUntilIdle()
            assertEquals("Couldn't read that backup file.", viewModel.uiState.value.bannerMessage)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun cloudSyncSetupDismissed_persistsAndResetsOnSuccessfulSignIn() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val repository = phoneRepository("vm_cloud_sync_dismiss.json", storeJob)
        repository.ensureSeeded()
        val fakeCloudSync = object : tv.tellyport.data.CloudSyncClient {
            override val available = true
            override val user = MutableStateFlow<tv.tellyport.data.SyncUser?>(null)
            override val status = MutableStateFlow<tv.tellyport.data.SyncStatus>(tv.tellyport.data.SyncStatus.Idle)
            var nextSignInResult: tv.tellyport.data.SyncSignInResult = tv.tellyport.data.SyncSignInResult.Canceled

            override suspend fun signIn(activityContext: Context): tv.tellyport.data.SyncSignInResult {
                if (nextSignInResult == tv.tellyport.data.SyncSignInResult.Success) {
                    user.value = tv.tellyport.data.SyncUser("uid-1", "alex@example.com")
                    status.value = tv.tellyport.data.SyncStatus.Synced(1_000L)
                }
                return nextSignInResult
            }

            override suspend fun signOut(context: Context) {
                user.value = null
                status.value = tv.tellyport.data.SyncStatus.Idle
            }

            override suspend fun setSyncVpnSecrets(enabled: Boolean) = true
            override suspend fun syncNow() = true
        }
        val viewModel = phoneViewModel(
            repository = repository,
            platform = FakePhoneEntryPlatform(),
            cloudSync = fakeCloudSync
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.cloudSyncAvailable)
            assertFalse(viewModel.uiState.value.cloudSyncSetupDismissed)

            viewModel.dismissCloudSyncSetup()
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.cloudSyncSetupDismissed)

            // Canceled sign-in keeps the user's prior dismissal.
            fakeCloudSync.nextSignInResult = tv.tellyport.data.SyncSignInResult.Canceled
            viewModel.signInCloudSync(ApplicationProvider.getApplicationContext())
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.cloudSyncSetupDismissed)

            // Successful sign-in clears the dismissal so post-sync VPN config prompts can show.
            fakeCloudSync.nextSignInResult = tv.tellyport.data.SyncSignInResult.Success
            viewModel.signInCloudSync(ApplicationProvider.getApplicationContext())
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.cloudSyncSetupDismissed)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }
}
