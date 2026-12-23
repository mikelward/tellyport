package tv.tellyport.ui

import android.content.Context
import android.content.Intent
import androidx.datastore.core.DataStoreFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun deletingProfileDuringPendingActivation_cancelsActivationStopsNamedWgTunnelAndNeverLaunchesDeletedApp() = runTest(testDispatcher) {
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
            wgRemoteControlKeyProvider = { "wg-key-delete-test" },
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
            repository.setWgRemoteControlKey("wg-key-delete-test")
            runCurrent()

            val targetProfile = RegionalProfile(
                id = "pending-au",
                name = "Pending Sydney",
                regionCode = "AU",
                latitude = -33.8688,
                longitude = 151.2093,
                vpnBackend = VpnBackend.WG_TUNNEL,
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

            val wgStop = dispatcher.broadcasts.last { it.action == VpnController.ACTION_WG_TUNNEL_DISCONNECT }
            assertEquals("unifi-au-syd", wgStop.getStringExtra(VpnController.EXTRA_WG_TUNNEL_NAME))
            assertEquals("wg-key-delete-test", wgStop.getStringExtra(VpnController.EXTRA_WG_REMOTE_KEY))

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
    fun resetDefaultProfiles_stopsActiveNamedWgTunnelBeforeClearingSessionAndResetting() = runTest(testDispatcher) {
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
            wgRemoteControlKeyProvider = { "wg-key-reset" },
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
            repository.setWgRemoteControlKey("wg-key-reset")
            repository.setActiveSession(
                tv.tellyport.data.ActiveVpnSession(
                    profileId = "custom-syd",
                    vpnBackend = VpnBackend.WG_TUNNEL,
                    tunnelName = "unifi-au-syd",
                    networkHandle = 901L,
                    activatedAtEpochMs = 1_000L
                )
            )
            runCurrent()

            viewModel.resetDefaultProfiles()
            runCurrent()

            val wgStop = dispatcher.broadcasts.lastOrNull { it.action == VpnController.ACTION_WG_TUNNEL_DISCONNECT }
            assertEquals("unifi-au-syd", wgStop?.getStringExtra(VpnController.EXTRA_WG_TUNNEL_NAME))
            assertEquals("wg-key-reset", wgStop?.getStringExtra(VpnController.EXTRA_WG_REMOTE_KEY))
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
            viewModel.openAppConfigurator()
            runCurrent()
            assertEquals(TellyportDestination.AppConfigurator, viewModel.uiState.value.destination)
            assertEquals(fakeApps, viewModel.uiState.value.installedApps)

            // Assign Netflix to Sydney, then move to London, then set to Direct (null).
            viewModel.assignAppToProfile("com.netflix.ninja", "Netflix", "preset-sydney")
            runCurrent()
            assertEquals("preset-sydney", repository.findProfileForPackage("com.netflix.ninja")?.id)

            viewModel.assignAppToProfile("com.netflix.ninja", "Netflix", "preset-london")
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

            // Opening ProfileEditor from AppConfigurator and pressing back returns to AppConfigurator.
            val london = repository.profiles.first().first { it.id == "preset-london" }
            viewModel.openEditProfile(london, returnTo = TellyportDestination.AppConfigurator)
            runCurrent()
            assertTrue(viewModel.uiState.value.destination is TellyportDestination.ProfileEditor)

            viewModel.navigateBack()
            runCurrent()
            assertEquals(TellyportDestination.AppConfigurator, viewModel.uiState.value.destination)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun worldCityPicker_quickMockStartsMockLocationAndCreateProfilePrefillsCity() = runTest(testDispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storeJob = SupervisorJob()
        val storeScope = CoroutineScope(storeJob + testDispatcher)
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = storeScope,
            produceFile = { tempFolder.root.resolve("vm_world_city.json") }
        )
        val repository = ProfileRepository(dataStore)
        val dispatcher = FakeIntentDispatcher()
        val vpnController = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val mockedCities = mutableListOf<tv.tellyport.data.WorldCity>()

        val coordinator = ProfileActivationCoordinator(
            vpnController = vpnController,
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, _ -> },
            stopMockLocation = {}
        )

        var mockAppSelected = false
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
                    isMockLocationAppSelected = mockAppSelected,
                    hasFineLocationPermission = true,
                    hasNotificationPermission = true,
                    adbCommand = MockLocationPermissionChecker.buildAdbMockLocationCommand("tv.tellyport")
                )
            },
            shizukuStatusProvider = { ShizukuStatus(false, false, false) },
            loadInstalledApps = { emptyList() },
            startQuickMockLocation = { city, _ -> mockedCities.add(city) },
            ioDispatcher = testDispatcher
        )

        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            val tokyo = tv.tellyport.data.WorldCityCatalog.search("Tokyo", limit = 1).single()
            viewModel.openWorldCityPicker()
            runCurrent()
            assertEquals(TellyportDestination.WorldCityPicker, viewModel.uiState.value.destination)

            // Without mock location app selected, quick mock refuses cleanly and warns.
            viewModel.startQuickMockCity(tokyo)
            runCurrent()
            assertTrue(mockedCities.isEmpty())
            assertEquals(TellyportDestination.WorldCityPicker, viewModel.uiState.value.destination)

            // Start a pending profile activation (InProgress), then switch to a quick mock city.
            mockAppSelected = true
            val pendingProfile = RegionalProfile(
                id = "pending-us",
                name = "New York",
                regionCode = "US",
                latitude = 40.7128,
                longitude = -74.0060,
                vpnBackend = VpnBackend.TAILSCALE,
                autoLaunchApp = false
            )
            viewModel.activateProfile(pendingProfile)
            advanceTimeBy(500L)
            runCurrent()
            assertTrue(viewModel.uiState.value.activationProgress is ActivationProgress.InProgress)

            // Quick mock city cancels the pending activation, resets progress to Idle, and shows city banner.
            viewModel.startQuickMockCity(tokyo)
            runCurrent()
            assertEquals(listOf(tokyo), mockedCities)
            assertEquals(ActivationProgress.Idle, viewModel.uiState.value.activationProgress)
            assertEquals(TellyportDestination.Dashboard, viewModel.uiState.value.destination)
            assertTrue(viewModel.uiState.value.bannerMessage?.contains("Tokyo") == true)

            // Creating a profile for a city pre-populates ProfileEditor with initialCity.
            viewModel.openCreateProfileForCity(tokyo)
            runCurrent()
            val editorDest = viewModel.uiState.value.destination as? TellyportDestination.ProfileEditor
            assertEquals(tokyo, editorDest?.initialCity)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    private class FakePhoneEntryPlatform(
        private val address: java.net.Inet4Address? = null,
        private val saveResult: tv.tellyport.phone.ConfigSaveResult = tv.tellyport.phone.ConfigSaveResult.SAVED,
        private val wifi: String? = null
    ) : tv.tellyport.phone.PhoneEntryPlatform {
        override fun wifiName() = wifi
        val saved = mutableListOf<tv.tellyport.phone.WireGuardConfigFile>()
        override fun lanAddress() = address
        override fun saveWireGuardConfig(file: tv.tellyport.phone.WireGuardConfigFile): tv.tellyport.phone.ConfigSaveResult {
            saved += file
            return saveResult
        }
    }

    private fun phoneViewModel(
        repository: ProfileRepository,
        platform: FakePhoneEntryPlatform,
        checkForAppUpdate: suspend () -> UpdateCheckResult = { UpdateCheckResult.UpToDate },
        loadInstalledApps: suspend () -> List<InstalledTvApp> = { emptyList() },
        lookUpConnection: suspend () -> tv.tellyport.data.VpnExit? = { null },
        defaultNetwork: kotlinx.coroutines.flow.Flow<Long?> = kotlinx.coroutines.flow.flowOf(null),
        deliverBugReport: (com.mikelward.androidlog.android.CollectedReport) -> com.mikelward.androidlog.android.ShareOutcome =
            { com.mikelward.androidlog.android.ShareOutcome.SHARED }
    ): TellyportViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vpnController = VpnController(FakeIntentDispatcher())
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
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
                stopMockLocation = {}
            ),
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
            bugReportDevice = tv.tellyport.log.BugReport.Device("1.0-test", "Sony BRAVIA", 28),
            diagnosticSink = { null },
            checkForAppUpdate = checkForAppUpdate
        )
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
    fun sendBugReport_sharesTheStateAndLog_withoutTheKeyOrNames() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("vm_bug_report.json") }
        )
        val repository = ProfileRepository(dataStore)
        repository.setWgRemoteControlKey("secret-wg-key")
        repository.upsertProfile(
            RegionalProfile(
                id = "p1", name = "Grandma's Tokyo", regionCode = "JP", latitude = 35.68, longitude = 139.69,
                vpnBackend = VpnBackend.WG_TUNNEL, tunnelName = "jp-tyo-wg-001"
            )
        )
        val sent = mutableListOf<String>()
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform()) { report ->
            sent += report.text
            com.mikelward.androidlog.android.ShareOutcome.COPIED_ONLY
        }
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
            assertTrue(text, text.contains("1 wg_tunnel)"))
            assertTrue(text, text.contains("key set yes"))
            assertTrue(text, text.contains("report: started"))
            assertTrue(text, text.contains("IllegalArgumentException"))
            // A line's time (20:31:35.681) can contain a coordinate's digits by chance.
            val withoutTimes = text.replace(Regex("""\d\d:\d\d:\d\d\.\d{3}"""), "")
            for (secret in listOf("secret-wg-key", "Grandma", "jp-tyo-wg-001", "35.68", "139.69")) {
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
    fun phoneSubmission_savesKeyAndConfigs_andHoldsBackupUntilConfirmed() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("vm_phone_entry.json") }
        )
        val repository = ProfileRepository(dataStore)
        val platform = FakePhoneEntryPlatform()
        val viewModel = phoneViewModel(repository, platform)
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            repository.ensureSeeded()
            runCurrent()
            val before = repository.profiles.first()
            val phoneProfile = RegionalProfile(
                id = "phone-tokyo",
                name = "Tokyo",
                regionCode = "JP",
                latitude = 35.68,
                longitude = 139.69,
                vpnBackend = VpnBackend.WG_TUNNEL,
                tunnelName = "jp-tyo"
            )
            val backup = tv.tellyport.data.ProfileBackupCodec.exportJson(listOf(phoneProfile))

            val reply = viewModel.handlePhoneSubmission(
                tv.tellyport.phone.PhoneSubmission(
                    wgRemoteControlKey = "phone-key",
                    profileBackup = backup,
                    wireGuardConfigs = listOf(
                        tv.tellyport.phone.WireGuardConfigFile("gb-lon.conf", "[Interface]"),
                        tv.tellyport.phone.WireGuardConfigFile("jp-tyo.conf", "[Interface]")
                    )
                )
            )
            runCurrent()

            assertEquals("phone-key", repository.wgRemoteControlKey.first())
            assertEquals(listOf("gb-lon.conf", "jp-tyo.conf"), platform.saved.map { it.fileName })
            assertEquals(
                listOf("gb-lon.conf", "jp-tyo.conf"),
                viewModel.uiState.value.receivedPhoneConfigs.map { it.fileName }
            )
            assertTrue(reply.message.contains("WG Tunnel key saved."))
            assertTrue(reply.message.contains("2 config(s) sent to the TV"))
            assertTrue(reply.message.contains("Confirm on the TV"))
            assertEquals(tv.tellyport.phone.PhoneField.entries.toSet(), reply.accepted)
            assertEquals(1, viewModel.uiState.value.pendingPhoneBackup?.profileCount)
            // Nothing replaced until the TV confirms.
            assertEquals(before, repository.profiles.first())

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
    fun phoneSubmission_onAndroid9_acceptsConfigsForClipboard_andBadBackupIsNotStaged() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("vm_phone_entry_old.json") }
        )
        val repository = ProfileRepository(dataStore)
        val viewModel = phoneViewModel(
            repository,
            FakePhoneEntryPlatform(saveResult = tv.tellyport.phone.ConfigSaveResult.UNSUPPORTED)
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            val reply = viewModel.handlePhoneSubmission(
                tv.tellyport.phone.PhoneSubmission(
                    wgRemoteControlKey = "phone-key",
                    profileBackup = "not a backup",
                    wireGuardConfigs = listOf(tv.tellyport.phone.WireGuardConfigFile("gb-lon.conf", "[Interface]"))
                )
            )
            runCurrent()
            assertTrue(reply.message.contains("Add tunnel -> Clipboard"))
            assertTrue(reply.message.contains("wasn't valid"))
            assertEquals(
                setOf(tv.tellyport.phone.PhoneField.WG_KEY, tv.tellyport.phone.PhoneField.CONFIGS),
                reply.accepted
            )
            assertEquals(listOf("gb-lon.conf"), viewModel.uiState.value.receivedPhoneConfigs.map { it.fileName })
            assertEquals(null, viewModel.uiState.value.pendingPhoneBackup)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun phoneConfig_afterCopying_nextGivesItsTunnelToTheProfileForItsCity() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("vm_phone_config_profile.json") }
        )
        val repository = ProfileRepository(dataStore)
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform())
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            repository.ensureSeeded()
            val london = tv.tellyport.phone.WireGuardConfigFile("gb-lon-wg-001.conf", "[Interface]")
            val tokyo = tv.tellyport.phone.WireGuardConfigFile("jp-tyo-wg-001.conf", "[Interface]")
            viewModel.handlePhoneSubmission(tv.tellyport.phone.PhoneSubmission(wireGuardConfigs = listOf(london, tokyo)))
            runCurrent()
            assertEquals(emptySet<String>(), viewModel.uiState.value.copiedPhoneConfigs)

            viewModel.copyPhoneConfigAndOpenWgTunnel(london)
            runCurrent()
            assertEquals(setOf("gb-lon-wg-001.conf"), viewModel.uiState.value.copiedPhoneConfigs)

            // The London preset has no VPN yet: it gets the tunnel, and Setup stays open.
            viewModel.useReceivedPhoneConfigInProfile(london)
            runCurrent()
            val updated = repository.profiles.first().single { it.id == "preset-london" }
            assertEquals(VpnBackend.WG_TUNNEL, updated.vpnBackend)
            assertEquals("gb-lon-wg-001", updated.tunnelName)
            assertEquals(listOf("jp-tyo-wg-001.conf"), viewModel.uiState.value.receivedPhoneConfigs.map { it.fileName })
            assertEquals(emptySet<String>(), viewModel.uiState.value.copiedPhoneConfigs)
            assertEquals("London now uses WG Tunnel's gb-lon-wg-001 tunnel.", viewModel.uiState.value.bannerMessage)
            assertEquals(TellyportDestination.Dashboard, viewModel.uiState.value.destination)

            // No Tokyo profile: one is added for it.
            viewModel.useReceivedPhoneConfigInProfile(tokyo)
            runCurrent()
            val added = repository.profiles.first().single { it.tunnelName == "jp-tyo-wg-001" }
            assertEquals("Tokyo", added.name)
            assertEquals("JP", added.regionCode)
            assertEquals(VpnBackend.WG_TUNNEL, added.vpnBackend)
            assertTrue(viewModel.uiState.value.receivedPhoneConfigs.isEmpty())
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun phoneConfig_twoNextTapsAtOnce_doNotBothTakeTheSameProfile() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("vm_phone_config_race.json") }
        )
        val repository = ProfileRepository(dataStore)
        val viewModel = phoneViewModel(repository, FakePhoneEntryPlatform())
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect {} }
        try {
            repository.ensureSeeded()
            val first = tv.tellyport.phone.WireGuardConfigFile("gb-lon-wg-001.conf", "[Interface]")
            val second = tv.tellyport.phone.WireGuardConfigFile("gb-lon-wg-002.conf", "[Interface]")
            viewModel.handlePhoneSubmission(tv.tellyport.phone.PhoneSubmission(wireGuardConfigs = listOf(first, second)))
            runCurrent()

            viewModel.useReceivedPhoneConfigInProfile(first)
            viewModel.useReceivedPhoneConfigInProfile(second)
            runCurrent()

            val profiles = repository.profiles.first()
            assertEquals("gb-lon-wg-001", profiles.single { it.id == "preset-london" }.tunnelName)
            assertEquals("London 2", profiles.single { it.tunnelName == "gb-lon-wg-002" }.name)
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }

    @Test
    fun phoneConfig_whoseNameDoesntSayWhere_opensTheEditorWithTheTunnel() = runTest(testDispatcher) {
        val storeJob = SupervisorJob()
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = CoroutineScope(storeJob + testDispatcher),
            produceFile = { tempFolder.root.resolve("vm_phone_config_editor.json") }
        )
        val repository = ProfileRepository(dataStore)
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
            assertEquals("home", editor.initialTunnelName)
            assertEquals(TellyportDestination.Diagnostics, editor.returnTo)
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
    fun testingWgTunnel_putsBackTheProfileThatWasOn_withoutOpeningApps() = runTest(testDispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storeJob = SupervisorJob()
        val storeScope = CoroutineScope(storeJob + testDispatcher)
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = storeScope,
            produceFile = { tempFolder.root.resolve("vm_wg_test.json") }
        )
        val repository = ProfileRepository(dataStore)
        val dispatcher = FakeIntentDispatcher()
        val vpnController = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var handle = 100L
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
                    injectionCount = 1L
                )
            },
            stopMockLocation = { mockStatus.value = MockLocationStatus() },
            wgRemoteControlKeyProvider = { "wg-key-test" },
            persistedSessionProvider = { repository.getActiveSessionSnapshot() },
            persistActiveSession = { repository.setActiveSession(it) },
            vpnWaitTimeoutMs = 8_000L,
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { false }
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
        val collectorJob = launch { viewModel.uiState.collect { } }
        // Each connect broadcast brings the tunnel up on a new network, as WG Tunnel does.
        val connectWatcher = launch {
            var seen = 0
            while (true) {
                val connects = dispatcher.broadcasts.count { it.action == VpnController.ACTION_WG_TUNNEL_CONNECT }
                if (connects > seen) {
                    seen = connects
                    vpnState.value = VpnConnectionState(isConnected = true, networkHandle = ++handle)
                }
                kotlinx.coroutines.delay(100L)
            }
        }
        try {
            repository.setWgRemoteControlKey("wg-key-test")
            val tested = RegionalProfile(
                id = "a-test", name = "Tested", regionCode = "GB", latitude = 51.5, longitude = -0.12,
                vpnBackend = VpnBackend.WG_TUNNEL, tunnelName = "gb-lon-wg-001"
            )
            val watching = RegionalProfile(
                id = "b-watching", name = "Watching", regionCode = "AU", latitude = -33.87, longitude = 151.21,
                vpnBackend = VpnBackend.WG_TUNNEL, tunnelName = "au-syd-wg-101",
                mappedPackages = listOf("au.com.stan.and"), autoLaunchApp = true
            )
            repository.upsertProfile(tested)
            repository.upsertProfile(watching)
            runCurrent()

            viewModel.activateProfile(watching)
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals("b-watching", repository.getActiveSessionSnapshot()?.profileId)
            val launchesBefore = dispatcher.startedActivities.size

            viewModel.testWgTunnel()
            advanceTimeBy(500L)
            runCurrent()
            // A second press while the test runs must not take the test's profile for the earlier one.
            viewModel.testWgTunnel()
            advanceTimeBy(20_000L)
            runCurrent()

            val lastConnect = dispatcher.broadcasts.last { it.action == VpnController.ACTION_WG_TUNNEL_CONNECT }
            assertEquals("au-syd-wg-101", lastConnect.getStringExtra(VpnController.EXTRA_WG_TUNNEL_NAME))
            assertTrue(dispatcher.broadcasts.any {
                it.action == VpnController.ACTION_WG_TUNNEL_CONNECT &&
                    it.getStringExtra(VpnController.EXTRA_WG_TUNNEL_NAME) == "gb-lon-wg-001"
            })
            assertEquals("b-watching", repository.getActiveSessionSnapshot()?.profileId)
            assertEquals(launchesBefore, dispatcher.startedActivities.size)
            assertTrue(viewModel.uiState.value.bannerMessage.orEmpty(), viewModel.uiState.value.bannerMessage?.startsWith("WG Tunnel works") == true)
        } finally {
            connectWatcher.cancel()
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }
    @Test
    fun testingWgTunnel_saysSoWhenTheEarlierProfileDoesNotComeBack() = runTest(testDispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storeJob = SupervisorJob()
        val storeScope = CoroutineScope(storeJob + testDispatcher)
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = storeScope,
            produceFile = { tempFolder.root.resolve("vm_wg_test_restore_fails.json") }
        )
        val repository = ProfileRepository(dataStore)
        val dispatcher = FakeIntentDispatcher()
        val vpnController = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var handle = 100L
        // Once set, WG Tunnel brings up only the tested tunnel, so switching back never connects.
        var onlyTested = false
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
                    injectionCount = 1L
                )
            },
            stopMockLocation = { mockStatus.value = MockLocationStatus() },
            wgRemoteControlKeyProvider = { "wg-key-test" },
            persistedSessionProvider = { repository.getActiveSessionSnapshot() },
            persistActiveSession = { repository.setActiveSession(it) },
            vpnWaitTimeoutMs = 8_000L,
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { false }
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
        val collectorJob = launch { viewModel.uiState.collect { } }
        // Each connect broadcast brings the tunnel up on a new network, as WG Tunnel does.
        val connectWatcher = launch {
            var seen = 0
            while (true) {
                val connects = dispatcher.broadcasts.count { it.action == VpnController.ACTION_WG_TUNNEL_CONNECT }
                if (connects > seen) {
                    seen = connects
                    val name = dispatcher.broadcasts.last { it.action == VpnController.ACTION_WG_TUNNEL_CONNECT }
                        .getStringExtra(VpnController.EXTRA_WG_TUNNEL_NAME)
                    if (!onlyTested || name == "gb-lon-wg-001") {
                        vpnState.value = VpnConnectionState(isConnected = true, networkHandle = ++handle)
                    } else {
                        vpnState.value = VpnConnectionState(isConnected = false)
                    }
                }
                kotlinx.coroutines.delay(100L)
            }
        }
        try {
            repository.setWgRemoteControlKey("wg-key-test")
            val tested = RegionalProfile(
                id = "a-test", name = "Tested", regionCode = "GB", latitude = 51.5, longitude = -0.12,
                vpnBackend = VpnBackend.WG_TUNNEL, tunnelName = "gb-lon-wg-001"
            )
            val watching = RegionalProfile(
                id = "b-watching", name = "Watching", regionCode = "AU", latitude = -33.87, longitude = 151.21,
                vpnBackend = VpnBackend.WG_TUNNEL, tunnelName = "au-syd-wg-101",
                mappedPackages = listOf("au.com.stan.and"), autoLaunchApp = true
            )
            repository.upsertProfile(tested)
            repository.upsertProfile(watching)
            runCurrent()

            viewModel.activateProfile(watching)
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals("b-watching", repository.getActiveSessionSnapshot()?.profileId)
            val launchesBefore = dispatcher.startedActivities.size

            onlyTested = true
            viewModel.testWgTunnel()
            advanceTimeBy(60_000L)
            runCurrent()

            val banner = viewModel.uiState.value.bannerMessage.orEmpty()
            assertTrue(banner, banner.contains("switching back to Watching didn't work"))
        } finally {
            connectWatcher.cancel()
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }
    @Test
    fun testingWgTunnel_leavesAProfileSwitchedOnMidTest() = runTest(testDispatcher) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storeJob = SupervisorJob()
        val storeScope = CoroutineScope(storeJob + testDispatcher)
        val dataStore = DataStoreFactory.create(
            serializer = ProfileStoreSerializer,
            scope = storeScope,
            produceFile = { tempFolder.root.resolve("vm_wg_test_newer.json") }
        )
        val repository = ProfileRepository(dataStore)
        val dispatcher = FakeIntentDispatcher()
        val vpnController = VpnController(dispatcher)
        val vpnState = MutableStateFlow(VpnConnectionState(isConnected = false))
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var handle = 100L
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
                    injectionCount = 1L
                )
            },
            stopMockLocation = { mockStatus.value = MockLocationStatus() },
            wgRemoteControlKeyProvider = { "wg-key-test" },
            persistedSessionProvider = { repository.getActiveSessionSnapshot() },
            persistActiveSession = { repository.setActiveSession(it) },
            vpnWaitTimeoutMs = 8_000L,
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { false }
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
        val collectorJob = launch { viewModel.uiState.collect { } }
        // Each connect broadcast brings the tunnel up on a new network, as WG Tunnel does.
        val connectWatcher = launch {
            var seen = 0
            while (true) {
                val connects = dispatcher.broadcasts.count { it.action == VpnController.ACTION_WG_TUNNEL_CONNECT }
                if (connects > seen) {
                    seen = connects
                    vpnState.value = VpnConnectionState(isConnected = true, networkHandle = ++handle)
                }
                kotlinx.coroutines.delay(100L)
            }
        }
        try {
            repository.setWgRemoteControlKey("wg-key-test")
            val tested = RegionalProfile(
                id = "a-test", name = "Tested", regionCode = "GB", latitude = 51.5, longitude = -0.12,
                vpnBackend = VpnBackend.WG_TUNNEL, tunnelName = "gb-lon-wg-001"
            )
            val watching = RegionalProfile(
                id = "b-watching", name = "Watching", regionCode = "AU", latitude = -33.87, longitude = 151.21,
                vpnBackend = VpnBackend.WG_TUNNEL, tunnelName = "au-syd-wg-101",
                mappedPackages = listOf("au.com.stan.and"), autoLaunchApp = true
            )
            repository.upsertProfile(tested)
            repository.upsertProfile(watching)
            runCurrent()

            viewModel.activateProfile(watching)
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals("b-watching", repository.getActiveSessionSnapshot()?.profileId)
            val launchesBefore = dispatcher.startedActivities.size

            val opened = RegionalProfile(
                id = "c-opened", name = "Opened", regionCode = "US", latitude = 40.71, longitude = -74.0,
                vpnBackend = VpnBackend.WG_TUNNEL, tunnelName = "us-nyc-wg-301"
            )
            repository.upsertProfile(opened)
            runCurrent()

            viewModel.testWgTunnel()
            advanceTimeBy(500L)
            runCurrent()
            // An app mapped to another profile is opened while the test runs.
            val appSwitch = launch { coordinator.activate(opened) }
            advanceTimeBy(30_000L)
            runCurrent()
            appSwitch.join()

            val lastConnect = dispatcher.broadcasts.last { it.action == VpnController.ACTION_WG_TUNNEL_CONNECT }
            assertEquals("us-nyc-wg-301", lastConnect.getStringExtra(VpnController.EXTRA_WG_TUNNEL_NAME))
            assertEquals("c-opened", repository.getActiveSessionSnapshot()?.profileId)
        } finally {
            connectWatcher.cancel()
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
        val requests = MutableStateFlow<tv.tellyport.apps.OpenAppRequest?>(null)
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
            takeOpenAppRequest = { request -> request.takeIf { requests.compareAndSet(it, null) } }
        )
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
        } finally {
            collectorJob.cancel()
            storeJob.cancelAndJoin()
        }
    }
}
