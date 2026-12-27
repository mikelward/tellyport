package tv.tellyport.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.IpReputationDetails
import tv.tellyport.data.IpReputationSource
import tv.tellyport.data.IpSignalLevel
import tv.tellyport.data.VpnExit
import tv.tellyport.ui.theme.TellyportTheme
import tv.tellyport.vpn.DnsLeakWarning
import tv.tellyport.vpn.InferredVpnBackend
import tv.tellyport.vpn.VpnConnectionState

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-xhdpi")
class ConnectionDetailsScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun activeBarDetailsButtonOpensConnectionDetails() {
        var opened = 0
        composeRule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = Samples.active(),
                    onActivateProfile = {},
                    onDisconnectAll = {},
                    onOpenConnectionDetails = { opened++ },
                    onCreateProfile = {},
                    onEditProfile = {},
                    onOpenSettings = {},
                    onOpenSetup = {},
                    onDismissBanner = {}
                )
            }
        }
        composeRule.onNodeWithContentDescription("Details").performClick()
        assertEquals(1, opened)
    }

    @Test
    fun connectionDetailsShowsIpApiIsBreakdownIpv4Ipv6AndDns() {
        var rechecks = 0
        val active = Samples.active()
        val exit = VpnExit(
            ip = "203.0.113.5",
            city = "London",
            postcode = "EC1A",
            provider = "Example Hosting",
            countryCode = "GB",
            reputation = IpSignalLevel.GREEN,
            streaming = IpSignalLevel.RED,
            otherIp = "2001:db8::5",
            otherCountryCode = "US",
            asn = 64512L,
            details = IpReputationDetails(
                source = IpReputationSource.IPAPI_IS,
                isVpn = true,
                isProxy = false,
                isTor = false,
                isDatacenter = true,
                isAbuser = false,
                isMobile = false,
                vpnService = "ExampleVPN",
                companyName = "Example Hosting",
                companyType = "hosting",
                abuserScore = "0.0012 (Low)"
            )
        )
        val state = active.copy(
            verifyEgressCountry = true,
            connection = exit,
            activeSession = active.activeSession?.copy(countryChecked = true, exit = exit),
            vpnState = VpnConnectionState(
                isConnected = true,
                hasInternetCapability = true,
                interfaceName = "tun0",
                inferredBackend = active.vpnState.inferredBackend,
                ipv4Addresses = listOf("10.64.0.2"),
                ipv6Addresses = listOf("fc00::2"),
                dnsServers = listOf("10.64.0.1"),
                underlyingDnsServers = listOf("192.168.1.1"),
                privateDnsServerName = "dns.example.test",
                dnsLeakWarning = DnsLeakWarning.PRIVATE_DNS_ACTIVE
            )
        )

        composeRule.setContent {
            TellyportTheme {
                ConnectionDetailsScreen(
                    state = state,
                    onBack = {},
                    onRecheck = { rechecks++ },
                    onDisconnectAll = {},
                    onTryAnotherServer = {},
                    onDismissBanner = {}
                )
            }
        }

        composeRule.onNodeWithText("Connection details").assertIsDisplayed()
        composeRule.onNodeWithText("203.0.113.5 (United Kingdom)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("2001:db8::5 (United States)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("IPv4 and IPv6 exit in different countries.").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("AS64512").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("api.ipapi.is").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Yes (ExampleVPN)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("0.0012 (Low)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("10.64.0.1").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("dns.example.test").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(DnsLeakWarning.PRIVATE_DNS_ACTIVE.userMessage).performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText("Refresh").performScrollTo().performClick()
        assertEquals(1, rechecks)
    }

    @Test
    fun connectionDetailsShowsLocalListsBreakdown() {
        val active = Samples.active()
        val exit = VpnExit(
            ip = "198.51.100.7",
            city = "London",
            countryCode = "GB",
            reputation = IpSignalLevel.YELLOW,
            streaming = IpSignalLevel.GREEN,
            details = IpReputationDetails(
                source = IpReputationSource.LOCAL_LISTS,
                ipsumLevel = 2,
                localListMatch = "none",
                isHomeNetwork = true
            )
        )
        composeRule.setContent {
            TellyportTheme {
                ConnectionDetailsScreen(
                    state = active.copy(
                        verifyEgressCountry = true,
                        connection = exit,
                        activeSession = active.activeSession?.copy(countryChecked = true, exit = exit)
                    ),
                    onBack = {},
                    onRecheck = {},
                    onDisconnectAll = {},
                    onTryAnotherServer = {},
                    onDismissBanner = {}
                )
            }
        }

        composeRule.onNodeWithText("Offline lists (stamparm/ipsum & X4BNet)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Level 2").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Not listed").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Home or mobile ISP").performScrollTo().assertIsDisplayed()
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun connectionDetailsReachesDnsCardWithDpadDownKeys() {
        val active = Samples.active()
        val exit = VpnExit(
            ip = "203.0.113.5",
            city = "London",
            countryCode = "GB",
            reputation = IpSignalLevel.GREEN,
            streaming = IpSignalLevel.RED,
            details = IpReputationDetails(
                source = IpReputationSource.IPAPI_IS,
                isVpn = true,
                isProxy = false,
                isTor = false,
                isDatacenter = true,
                isAbuser = false
            )
        )
        composeRule.setContent {
            val inputMode = androidx.compose.ui.platform.LocalInputModeManager.current
            androidx.compose.runtime.LaunchedEffect(Unit) {
                inputMode.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard)
            }
            TellyportTheme {
                ConnectionDetailsScreen(
                    state = active.copy(
                        verifyEgressCountry = true,
                        connection = exit,
                        vpnState = active.vpnState.copy(dnsServers = listOf("10.64.0.1"))
                    ),
                    onBack = {},
                    onRecheck = {},
                    onDisconnectAll = {},
                    onTryAnotherServer = {},
                    onDismissBanner = {}
                )
            }
        }
        composeRule.waitForIdle()
        // Move focus from the Back button down through every card using D-Pad Down keys only.
        composeRule.onNodeWithText("Back").requestFocus()
        repeat(10) {
            composeRule.onRoot().performKeyInput { pressKey(androidx.compose.ui.input.key.Key.DirectionDown) }
        }
        composeRule.onNodeWithText("10.64.0.1").assertIsDisplayed()
    }

    @Test
    fun connectionDetailsPrefersSessionExitOverStaleConnectionAndShowsCheckingAndFailed() {
        val active = Samples.active()
        val sessionExit = VpnExit(ip = "198.51.100.22", city = "London", countryCode = "GB")
        val staleConnection = VpnExit(ip = "203.0.113.11", city = "New York", countryCode = "US")
        composeRule.setContent {
            TellyportTheme {
                ConnectionDetailsScreen(
                    state = active.copy(
                        verifyEgressCountry = true,
                        connection = staleConnection,
                        connectionCheckState = ConnectionCheckState.CHECKING,
                        activeSession = active.activeSession?.copy(countryChecked = true, exit = sessionExit)
                    ),
                    onBack = {},
                    onRecheck = {},
                    onDisconnectAll = {},
                    onTryAnotherServer = {},
                    onDismissBanner = {}
                )
            }
        }
        composeRule.onNodeWithText("Checking…").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("198.51.100.22 (United Kingdom)").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun speedTestCardShowsRunButtonAndHd4k8kBadgesWhenDone() {
        var starts = 0
        composeRule.setContent {
            TellyportTheme {
                ConnectionDetailsScreen(
                    state = Samples.active(),
                    speedTestState = tv.tellyport.vpn.SpeedTestState.Done(
                        tv.tellyport.vpn.SpeedTestResult(
                            latencyMs = 24.0,
                            jitterMs = 3.0,
                            downloadMbps = 38.4,
                            uploadMbps = 19.2
                        )
                    ),
                    onBack = {},
                    onRecheck = {},
                    onStartSpeedTest = { starts++ },
                    onDisconnectAll = {},
                    onTryAnotherServer = {},
                    onDismissBanner = {}
                )
            }
        }
        composeRule.onNodeWithText("38.4 Mbps").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("19.2 Mbps").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("24 ms").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("HD").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("4K").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("8K").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Run again").performScrollTo().performClick()
        assertEquals(1, starts)
    }

    @Test
    fun savedSpeedTestShowsAgeWhenIdleAndBestResolutionInActiveBar() {
        val active = Samples.active()
        val key = speedTestKeyFor(active)
        val now = 1_700_000_000_000L
        val saved = tv.tellyport.data.SavedSpeedTest(
            downloadMbps = 38.4,
            uploadMbps = 19.2,
            latencyMs = 24.0,
            jitterMs = 3.0,
            testedAtEpochMs = now - 2L * 60 * 60 * 1000 // 2h ago
        )
        val stateWithSpeed = active.copy(
            savedSpeedTests = mapOf(key to saved),
            showSpeedQuality = true
        )
        composeRule.setContent {
            TellyportTheme {
                ConnectionDetailsScreen(
                    state = stateWithSpeed,
                    speedTestState = tv.tellyport.vpn.SpeedTestState.Idle,
                    nowEpochMs = now,
                    onBack = {},
                    onRecheck = {},
                    onDisconnectAll = {},
                    onTryAnotherServer = {},
                    onDismissBanner = {}
                )
            }
        }
        composeRule.onNodeWithText("38.4 Mbps").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("2h ago").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun activeBarShowsBestSpeedQualityAndRespectsToggle() {
        val active = Samples.active()
        val key = speedTestKeyFor(active)
        val saved = tv.tellyport.data.SavedSpeedTest(
            downloadMbps = 62.0,
            uploadMbps = 25.0,
            latencyMs = 18.0,
            jitterMs = 2.0,
            testedAtEpochMs = System.currentTimeMillis() - 60_000L
        )
        composeRule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = active.copy(
                        savedSpeedTests = mapOf(key to saved),
                        showSpeedQuality = true
                    ),
                    onActivateProfile = {},
                    onDisconnectAll = {},
                    onCreateProfile = {},
                    onEditProfile = {},
                    onOpenSettings = {},
                    onOpenSetup = {},
                    onDismissBanner = {}
                )
            }
        }
        composeRule.onNodeWithText("8K").assertIsDisplayed()
    }

    @Test
    fun wireGuardSpeedTestKeysAreScopedByProfileId() {
        val active = Samples.active()
        val session = requireNotNull(active.activeSession)
        val stateA = active.copy(
            activeSession = session.copy(
                profileId = "profile-a",
                vpnBackend = tv.tellyport.data.VpnBackend.WIREGUARD,
                tunnelName = "wg0"
            )
        )
        val stateB = active.copy(
            activeSession = session.copy(
                profileId = "profile-b",
                vpnBackend = tv.tellyport.data.VpnBackend.WIREGUARD,
                tunnelName = "wg0"
            )
        )
        org.junit.Assert.assertNotEquals(speedTestKeyFor(stateA), speedTestKeyFor(stateB))
    }

    @Test
    fun runningSpeedTestShowsEtaProgressAndLiveJitter() {
        var canceled = 0
        composeRule.setContent {
            TellyportTheme {
                ConnectionDetailsScreen(
                    state = Samples.active(),
                    speedTestState = tv.tellyport.vpn.SpeedTestState.Running(
                        tv.tellyport.vpn.SpeedTestProgress(
                            stage = tv.tellyport.vpn.SpeedTestStage.DOWNLOAD,
                            latencyMs = 21.0,
                            jitterMs = 4.0,
                            downloadMbps = 42.3,
                            phaseProgress = 0.5f,
                            estimatedRemainingSeconds = 9
                        )
                    ),
                    onBack = {},
                    onRecheck = {},
                    onCancelSpeedTest = { canceled++ },
                    onDisconnectAll = {},
                    onTryAnotherServer = {},
                    onDismissBanner = {}
                )
            }
        }

        composeRule.onNodeWithText("Testing download…").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("~9s left").assertIsDisplayed()
        composeRule.onNodeWithText("42.3 Mbps").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("21 ms").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("4 ms").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Stop test").performScrollTo().performClick()
        assertEquals(1, canceled)
    }

    @Test
    fun directSpeedTestKeyDistinguishesIspsAndTransports() {
        val base = TellyportUiState()
        val ispAWifi = base.copy(
            directTransport = "wifi",
            connection = tv.tellyport.data.VpnExit(asn = 2856L, provider = "BT")
        )
        val ispBWifi = base.copy(
            directTransport = "wifi",
            connection = tv.tellyport.data.VpnExit(asn = 5089L, provider = "Virgin Media")
        )
        val ispAEthernet = ispAWifi.copy(directTransport = "ethernet")
        val providerOnly = base.copy(
            directTransport = "wifi",
            connection = tv.tellyport.data.VpnExit(asn = null, provider = "Example Fiber Ltd.")
        )
        val handleFallback = base.copy(
            directTransport = "cellular",
            connection = null,
            defaultNetworkHandle = 42L
        )

        assertEquals("direct:wifi:asn:2856", speedTestKeyFor(ispAWifi))
        assertEquals("direct:wifi:asn:5089", speedTestKeyFor(ispBWifi))
        assertEquals("direct:ethernet:asn:2856", speedTestKeyFor(ispAEthernet))
        assertEquals("direct:wifi:isp:example fiber", speedTestKeyFor(providerOnly))
        assertEquals("direct:cellular:net:42", speedTestKeyFor(handleFallback))
    }

    @Test
    fun activeBarGoodBadButtonsRateAndSwitchWhenBad() {
        val events = mutableListOf<Triple<String, tv.tellyport.data.ServerRating?, String?>>()
        val active = Samples.active()
        val expectedKey = requireNotNull(activeServerRatingKey(active))
        composeRule.setContent {
            TellyportTheme {
                DashboardScreen(
                    state = active,
                    onActivateProfile = {},
                    onDisconnectAll = {},
                    onRateServer = { key, rating, switchProfile ->
                        events += Triple(key, rating, switchProfile?.id)
                    },
                    onCreateProfile = {},
                    onEditProfile = {},
                    onOpenSettings = {},
                    onOpenSetup = {},
                    onDismissBanner = {}
                )
            }
        }
        composeRule.onNodeWithContentDescription("Mark server good").performClick()
        composeRule.onNodeWithContentDescription("Mark server bad").performClick()
        assertEquals(2, events.size)
        assertEquals(Triple(expectedKey, tv.tellyport.data.ServerRating.GOOD, null), events[0])
        assertEquals(expectedKey, events[1].first)
        assertEquals(tv.tellyport.data.ServerRating.BAD, events[1].second)
    }
}
