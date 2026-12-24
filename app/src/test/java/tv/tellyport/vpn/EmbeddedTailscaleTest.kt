package tv.tellyport.vpn

import android.content.Intent
import androidx.datastore.core.DataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.ActiveVpnSession
import tv.tellyport.data.ProfileRepository
import tv.tellyport.data.ProfileStoreSerializer
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.location.MockLocationStatus

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EmbeddedTailscaleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeDispatcher : IntentDispatcher {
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

    private class FakeEmbeddedTailscaleBackend(
        initialStatus: EmbeddedTailscaleStatus,
        private val onSelectNode: (String?) -> Boolean = { true },
        private val onStop: () -> Unit = {}
    ) : EmbeddedTailscaleBackend {
        private val _status = MutableStateFlow(initialStatus)
        override val status: StateFlow<EmbeddedTailscaleStatus> = _status.asStateFlow()

        val selectedNodes = mutableListOf<String?>()
        var stopCount = 0

        override suspend fun startAndLogin(authKey: String?): Boolean = true

        override suspend fun selectExitNode(exitNodeIdOrName: String?): Boolean {
            selectedNodes.add(exitNodeIdOrName)
            val ok = onSelectNode(exitNodeIdOrName)
            if (ok) {
                _status.value = _status.value.copy(
                    isVpnRunning = exitNodeIdOrName != null,
                    activeExitNode = exitNodeIdOrName,
                    errorMessage = null
                )
            }
            return ok
        }

        override suspend fun logout() {
            _status.value = _status.value.copy(
                isVpnRunning = false,
                activeExitNode = null,
                authState = EmbeddedTailscaleAuthState.LoggedOut
            )
        }

        override suspend fun stop() {
            stopCount++
            _status.value = _status.value.copy(
                isVpnRunning = false,
                activeExitNode = null
            )
            onStop()
        }
    }

    private val londonEmbedded = RegionalProfile(
        id = "uk-embedded",
        name = "London",
        regionCode = "UK",
        latitude = 51.5074,
        longitude = -0.1278,
        vpnBackend = VpnBackend.TAILSCALE_EMBEDDED,
        tunnelName = "apple-tv-london",
        mappedPackages = listOf("bbc.iplayer.android"),
        autoLaunchApp = true
    )

    private val sydneyEmbedded = RegionalProfile(
        id = "au-embedded",
        name = "Sydney",
        regionCode = "AU",
        latitude = -33.8688,
        longitude = 151.2093,
        vpnBackend = VpnBackend.TAILSCALE_EMBEDDED,
        tunnelName = "apple-tv-sydney",
        mappedPackages = listOf("au.com.stan.and"),
        autoLaunchApp = true
    )

    @Test
    fun repository_allowsMultipleEmbeddedTailscaleProfiles() = runTest {
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.IO)
        try {
            val file = tempFolder.root.resolve("multi_embedded_ts.json")
            val store = DataStoreFactory.create(
                serializer = ProfileStoreSerializer,
                scope = scope,
                produceFile = { file }
            )
            val repo = ProfileRepository(store)
            repo.upsertProfile(londonEmbedded)
            repo.upsertProfile(sydneyEmbedded)

            val saved = repo.profiles.first()
            assertEquals(2, saved.count { it.vpnBackend == VpnBackend.TAILSCALE_EMBEDDED })
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun coordinator_switchesBetweenEmbeddedExitNodesWithoutTeardown() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 701L,
                inferredBackend = InferredVpnBackend.TAILSCALE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        var persistedSession: ActiveVpnSession? = null
        var currentCountry = "GB"

        val backend = FakeEmbeddedTailscaleBackend(
            initialStatus = EmbeddedTailscaleStatus(
                engineAvailable = true,
                isVpnRunning = true,
                vpnPermissionGranted = true,
                authState = EmbeddedTailscaleAuthState.LoggedIn(
                    nodeName = "google-tv",
                    tailnetName = "family.ts.net",
                    exitNodes = listOf(
                        TailscaleExitNode("node-uk", "apple-tv-london", "UK"),
                        TailscaleExitNode("node-au", "apple-tv-sydney", "AU")
                    )
                ),
                activeExitNode = "apple-tv-london"
            ),
            onSelectNode = { target ->
                currentCountry = if (target == "apple-tv-sydney") "AU" else "GB"
                true
            }
        )

        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sid,
                    activeProfileId = profile.id,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = { mockStatus.value = MockLocationStatus() },
            persistedSessionProvider = { persistedSession },
            persistActiveSession = { persistedSession = it },
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode(): String = currentCountry
            }),
            embeddedTailscaleBackend = backend
        )

        // Activate London (already on apple-tv-london -> no exit-node switch needed).
        assertTrue(coordinator.activate(londonEmbedded) is ActivationProgress.Active)
        assertTrue(backend.selectedNodes.isEmpty())
        assertTrue(coordinator.isProfileCurrentlySatisfied(londonEmbedded))

        // Switch directly to Sydney -> calls selectExitNode without calling stop() or disconnect broadcasts.
        assertTrue(coordinator.activate(sydneyEmbedded) is ActivationProgress.Active)
        assertEquals(listOf("apple-tv-sydney"), backend.selectedNodes)
        assertEquals(0, backend.stopCount)
        assertTrue(dispatcher.broadcasts.isEmpty())
        assertEquals(2, dispatcher.startedActivities.size)
        assertEquals("au.com.stan.and", dispatcher.startedActivities.last().`package`)
        assertEquals(sydneyEmbedded.id, persistedSession?.profileId)
    }

    @Test
    fun coordinator_warnsAndSkipsLaunchWhenEmbeddedEngineUnbundledOrLoggedOutOrMissingNode() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(VpnConnectionState())
        val mockStatus = MutableStateFlow(MockLocationStatus())

        val unbundledCoordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, _ -> },
            stopMockLocation = {},
            embeddedTailscaleBackend = UnbundledEmbeddedTailscaleBackend()
        )
        assertTrue(unbundledCoordinator.activate(londonEmbedded) is ActivationProgress.Warning)
        assertTrue(dispatcher.startedActivities.isEmpty())

        val loggedOutBackend = FakeEmbeddedTailscaleBackend(
            initialStatus = EmbeddedTailscaleStatus(
                engineAvailable = true,
                authState = EmbeddedTailscaleAuthState.LoggedOut
            )
        )
        val loggedOutCoordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, _ -> },
            stopMockLocation = {},
            embeddedTailscaleBackend = loggedOutBackend
        )
        assertTrue(loggedOutCoordinator.activate(londonEmbedded) is ActivationProgress.Warning)

        val loggedInBackend = FakeEmbeddedTailscaleBackend(
            initialStatus = EmbeddedTailscaleStatus(
                engineAvailable = true,
                authState = EmbeddedTailscaleAuthState.LoggedIn("tv", "family.ts.net")
            )
        )
        val missingNodeCoordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, _ -> },
            stopMockLocation = {},
            embeddedTailscaleBackend = loggedInBackend
        )
        assertTrue(
            missingNodeCoordinator.activate(londonEmbedded.copy(tunnelName = null)) is ActivationProgress.Warning
        )
        assertTrue(dispatcher.startedActivities.isEmpty())
    }

    @Test
    fun coordinator_stopsEmbeddedTailscaleOnDeactivateAll() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(isConnected = true, inferredBackend = InferredVpnBackend.TAILSCALE)
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val backend = FakeEmbeddedTailscaleBackend(
            initialStatus = EmbeddedTailscaleStatus(
                engineAvailable = true,
                isVpnRunning = true,
                authState = EmbeddedTailscaleAuthState.LoggedIn("tv", "family.ts.net"),
                activeExitNode = "apple-tv-london"
            ),
            onStop = { vpnState.value = VpnConnectionState(isConnected = false) }
        )

        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { _, _ -> },
            stopMockLocation = {},
            embeddedTailscaleBackend = backend
        )

        coordinator.deactivateAll()
        assertEquals(1, backend.stopCount)
        assertFalse(backend.status.value.isVpnRunning)
    }

    @Test
    fun statusParser_parsesLoggedInAndNeedsLoginSnapshots() {
        val loggedInJson = """
            {
              "backendState": "Running",
              "vpnRunning": true,
              "nodeName": "google-tv",
              "tailnetName": "family.ts.net",
              "activeExitNode": "brothers-apple-tv",
              "exitNodes": [
                {"id": "n1", "hostName": "brothers-apple-tv", "countryCode": "GB", "city": "London", "online": true}
              ]
            }
        """.trimIndent()
        val parsed = LibtailscaleStatusParser.parse(loggedInJson, vpnPermissionGranted = true)
        assertTrue(parsed.engineAvailable)
        assertTrue(parsed.isVpnRunning)
        assertTrue(parsed.isLoggedIn)
        assertEquals("brothers-apple-tv", parsed.activeExitNode)
        assertEquals(1, parsed.exitNodes.size)
        assertEquals("brothers-apple-tv (GB)", parsed.exitNodes.single().displayLabel)

        val needsLoginJson = """
            {"backendState": "NeedsLogin", "authUrl": "https://login.tailscale.com/a/12345", "exitNodes": []}
        """.trimIndent()
        val loginParsed = LibtailscaleStatusParser.parse(needsLoginJson, vpnPermissionGranted = false)
        assertTrue(loginParsed.authState is EmbeddedTailscaleAuthState.NeedsLogin)
        assertEquals(
            "https://login.tailscale.com/a/12345",
            (loginParsed.authState as EmbeddedTailscaleAuthState.NeedsLogin).authUrl
        )
    }

    @Test
    fun statusParser_keepsTheSignInWorkingWhileRenewing() {
        val renewing = LibtailscaleStatusParser.parse(
            """{"backendState": "Running", "nodeName": "google-tv", "authUrl": "https://login.tailscale.com/a/0123456789"}""",
            vpnPermissionGranted = true
        )
        assertTrue(renewing.isLoggedIn)
        assertEquals(
            "https://login.tailscale.com/a/0123456789",
            (renewing.authState as EmbeddedTailscaleAuthState.LoggedIn).renewalUrl
        )
    }

    @Test
    fun statusParser_readsWhenTheSignInExpires() {
        val expiring = LibtailscaleStatusParser.parse(
            """{"backendState": "Running", "nodeName": "google-tv", "keyExpiryMs": 1803988800000}""",
            vpnPermissionGranted = true
        )
        assertEquals(1_803_988_800_000L, expiring.keyExpiryEpochMs)

        // Key expiry off for this device: the engine leaves the field out.
        val lasting = LibtailscaleStatusParser.parse("""{"backendState": "Running", "nodeName": "google-tv"}""", vpnPermissionGranted = true)
        assertEquals(null, lasting.keyExpiryEpochMs)

        // Expired: Tailscale asks to sign in again, and the expiry still says why.
        val expired = LibtailscaleStatusParser.parse(
            """{"backendState": "NeedsLogin", "keyExpiryMs": 1803988800000}""",
            vpnPermissionGranted = true
        )
        assertEquals(EmbeddedTailscaleAuthState.LoggedOut, expired.authState)
        assertEquals(1_803_988_800_000L, expired.keyExpiryEpochMs)
    }

    @Test
    fun parseCidrRoutes_parsesEngineConfiguredRoutesWithoutAddingDefaultRoutes() {
        val tailnetOnly = TellyportTailscaleVpnService.parseCidrRoutes(
            "100.64.0.0/10, fd7a:115c:a1e0::/48"
        )
        assertEquals(
            listOf("100.64.0.0" to 10, "fd7a:115c:a1e0::" to 48),
            tailnetOnly
        )

        val withExitNode = TellyportTailscaleVpnService.parseCidrRoutes(
            "100.64.0.0/10,0.0.0.0/0,::/0,invalid,10.0.0.1/99"
        )
        assertEquals(
            listOf("100.64.0.0" to 10, "0.0.0.0" to 0, "::" to 0),
            withExitNode
        )
        assertTrue(TellyportTailscaleVpnService.parseCidrRoutes("").isEmpty())
    }

    @Test
    fun coordinator_awaitsSessionRestoreBeforeCheckingLoginState() = runTest {
        val dispatcher = FakeDispatcher()
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 808L,
                inferredBackend = InferredVpnBackend.TAILSCALE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())

        val restoringBackend = object : EmbeddedTailscaleBackend {
            private val _status = MutableStateFlow(
                EmbeddedTailscaleStatus(
                    engineAvailable = true,
                    vpnPermissionGranted = true,
                    authState = EmbeddedTailscaleAuthState.LoggedOut
                )
            )
            override val status: StateFlow<EmbeddedTailscaleStatus> = _status.asStateFlow()

            override suspend fun ensureSessionRestored() {
                _status.value = _status.value.copy(
                    authState = EmbeddedTailscaleAuthState.LoggedIn(
                        nodeName = "google-tv",
                        tailnetName = "family.ts.net",
                        exitNodes = listOf(TailscaleExitNode("node-uk", "apple-tv-london", "GB"))
                    )
                )
            }

            override suspend fun startAndLogin(authKey: String?): Boolean = true

            override suspend fun selectExitNode(exitNodeIdOrName: String?): Boolean {
                _status.value = _status.value.copy(
                    isVpnRunning = exitNodeIdOrName != null,
                    activeExitNode = exitNodeIdOrName
                )
                return true
            }

            override suspend fun logout() {}
            override suspend fun stop() {}
        }

        val coordinator = ProfileActivationCoordinator(
            vpnController = VpnController(dispatcher),
            vpnStateFlow = vpnState,
            mockLocationStatusFlow = mockStatus,
            startMockLocation = { profile, sid ->
                mockStatus.value = MockLocationStatus(
                    isActive = true,
                    sessionId = sid,
                    activeProfileId = profile.id,
                    configuredLatitude = profile.latitude,
                    configuredLongitude = profile.longitude,
                    configuredAltitude = profile.altitude,
                    configuredAccuracyMeters = profile.accuracyMeters,
                    injectionCount = 1L
                )
            },
            stopMockLocation = { mockStatus.value = MockLocationStatus() },
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { false },
            embeddedTailscaleBackend = restoringBackend
        )

        val result = coordinator.activate(londonEmbedded)
        assertTrue("Expected Active after persisted session restore, got $result", result is ActivationProgress.Active)
        assertEquals("apple-tv-london", restoringBackend.status.value.activeExitNode)
    }

    @Test
    fun vpnService_promotesToForegroundOnEnsureService() {
        val intent = Intent(TellyportTailscaleVpnService.ACTION_ENSURE_SERVICE)
        val controller = org.robolectric.Robolectric.buildService(
            TellyportTailscaleVpnService::class.java,
            intent
        ).create().startCommand(0, 1)
        val service = controller.get()
        val shadow = org.robolectric.Shadows.shadowOf(service)
        assertTrue(
            "Expected TellyportTailscaleVpnService to promote itself to foreground",
            shadow.lastForegroundNotification != null
        )
        assertEquals(TellyportTailscaleVpnService.NOTIFICATION_ID, shadow.lastForegroundNotificationId)
        controller.destroy()
    }

    @Test
    fun backendFactory_usesUnbundledBackendUnderRobolectric() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val backend = EmbeddedTailscaleBackendFactory.create(context)
        assertTrue(backend is UnbundledEmbeddedTailscaleBackend)
    }

    @Test
    fun libtailscaleBackend_refreshVpnPermissionUpdatesStatusAndClearsError() = runTest {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        var granted = false
        val backend = LibtailscaleBackend(
            context = context,
            vpnPermissionChecker = { granted }
        )
        assertFalse(backend.status.value.vpnPermissionGranted)
        assertFalse(backend.startAndLogin())
        assertTrue(backend.status.value.errorMessage?.contains("VPN permission") == true)

        granted = true
        backend.refreshVpnPermission()
        assertTrue(backend.status.value.vpnPermissionGranted)
        assertEquals(null, backend.status.value.errorMessage)
    }
}
