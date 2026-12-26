package tv.tellyport.vpn

import android.content.Intent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.location.MockLocationStatus
import java.net.InetAddress

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DnsLeakCheckTest {

    private fun addr(literal: String): InetAddress = InetAddress.getByName(literal)

    @Test
    fun inspectDnsLeak_flagsStrictPrivateDnsHostname() {
        val warning = inspectDnsLeak(
            vpnDnsServers = listOf(addr("10.64.0.1")),
            vpnHasAddresses = true,
            underlyingDnsServers = listOf(addr("192.168.1.1")),
            privateDnsServerName = "dns.example.test"
        )
        assertEquals(DnsLeakWarning.PRIVATE_DNS_ACTIVE, warning)
    }

    @Test
    fun inspectDnsLeak_doesNotFlagOpportunisticPrivateDnsOrPublicAnycast() {
        val warning = inspectDnsLeak(
            vpnDnsServers = listOf(addr("1.1.1.1")),
            vpnHasAddresses = true,
            underlyingDnsServers = listOf(addr("1.1.1.1"), addr("192.168.1.1")),
            privateDnsServerName = null
        )
        assertNull(warning)
    }

    @Test
    fun inspectDnsLeak_flagsMissingVpnDnsWhenTunnelHasAddresses() {
        val warning = inspectDnsLeak(
            vpnDnsServers = emptyList(),
            vpnHasAddresses = true,
            underlyingDnsServers = listOf(addr("192.168.1.1")),
            privateDnsServerName = null
        )
        assertEquals(DnsLeakWarning.NO_VPN_DNS, warning)
    }

    @Test
    fun inspectDnsLeak_ignoresEmptyDnsBeforeTunnelHasAddresses() {
        val warning = inspectDnsLeak(
            vpnDnsServers = emptyList(),
            vpnHasAddresses = false,
            underlyingDnsServers = listOf(addr("192.168.1.1")),
            privateDnsServerName = null
        )
        assertNull(warning)
    }

    @Test
    fun inspectDnsLeak_flagsSharedPrivateHomeRouterDns() {
        val warning = inspectDnsLeak(
            vpnDnsServers = listOf(addr("192.168.1.1")),
            vpnHasAddresses = true,
            underlyingDnsServers = listOf(addr("192.168.1.1")),
            privateDnsServerName = null
        )
        assertEquals(DnsLeakWarning.SHARED_UNDERLYING_DNS, warning)
    }

    @Test
    fun inspectDnsLeak_doesNotFlagDistinctVpnPrivateDns() {
        val warning = inspectDnsLeak(
            vpnDnsServers = listOf(addr("10.64.0.1")),
            vpnHasAddresses = true,
            underlyingDnsServers = listOf(addr("192.168.1.1")),
            privateDnsServerName = null
        )
        assertNull(warning)
    }

    @Test
    fun inspectDnsLeak_flagsSharedUniqueLocalIpv6Dns() {
        val warning = inspectDnsLeak(
            vpnDnsServers = listOf(addr("fd00::1")),
            vpnHasAddresses = true,
            underlyingDnsServers = listOf(addr("fd00::1")),
            privateDnsServerName = null
        )
        assertEquals(DnsLeakWarning.SHARED_UNDERLYING_DNS, warning)
    }

    @Test
    fun inspectDnsLeak_doesNotFlagPrivateDnsWhenCoveredByVpnRoute() {
        val warning = inspectDnsLeak(
            vpnDnsServers = listOf(addr("192.168.1.1")),
            vpnHasAddresses = true,
            underlyingDnsServers = listOf(addr("192.168.1.1")),
            privateDnsServerName = null,
            isRoutedByVpn = { true }
        )
        assertNull(warning)
    }

    @Test
    fun inspectDnsLeak_prioritizesTunnelSpecificWarningsOverPrivateDns() {
        val missingDns = inspectDnsLeak(
            vpnDnsServers = emptyList(),
            vpnHasAddresses = true,
            underlyingDnsServers = listOf(addr("192.168.1.1")),
            privateDnsServerName = "dns.example.test"
        )
        assertEquals(DnsLeakWarning.NO_VPN_DNS, missingDns)

        val sharedHomeDns = inspectDnsLeak(
            vpnDnsServers = listOf(addr("192.168.1.1")),
            vpnHasAddresses = true,
            underlyingDnsServers = listOf(addr("192.168.1.1")),
            privateDnsServerName = "dns.example.test",
            isRoutedByVpn = { false }
        )
        assertEquals(DnsLeakWarning.SHARED_UNDERLYING_DNS, sharedHomeDns)
    }

    @Test
    fun coordinator_warnsOnDnsLeakAlongsideEgressCheck_andStillOpensApp() = runTest {
        val opened = mutableListOf<String?>()
        val dispatcher = object : IntentDispatcher {
            override fun sendBroadcast(intent: Intent) = Unit
            override fun startActivity(intent: Intent): Boolean {
                opened += intent.`package`
                return true
            }
            override fun resolveLaunchIntent(packageName: String) =
                Intent(Intent.ACTION_MAIN).apply { `package` = packageName }
        }
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 808L,
                inferredBackend = InferredVpnBackend.TAILSCALE,
                dnsLeakWarning = DnsLeakWarning.NO_VPN_DNS
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val notices = mutableListOf<String>()
        val london = RegionalProfile(
            id = "uk",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.TAILSCALE,
            mappedPackages = listOf("bbc.iplayer.android"),
            autoLaunchApp = true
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
            stopMockLocation = {},
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode(): String = "GB"
            }),
            notifyUser = { notices += it }
        )

        val result = coordinator.activate(london)
        result as ActivationProgress.Active
        assertEquals(DnsLeakWarning.NO_VPN_DNS.userMessage, result.notice)
        assertEquals(listOf(DnsLeakWarning.NO_VPN_DNS.userMessage), notices)
        assertEquals(listOf("bbc.iplayer.android"), opened)
    }

    @Test
    fun coordinator_showsPrivateDnsNoticeAtMostOncePerSession() = runTest {
        val dispatcher = object : IntentDispatcher {
            override fun sendBroadcast(intent: Intent) = Unit
            override fun startActivity(intent: Intent): Boolean = true
            override fun resolveLaunchIntent(packageName: String) =
                Intent(Intent.ACTION_MAIN).apply { `package` = packageName }
        }
        val vpnState = MutableStateFlow(
            VpnConnectionState(
                isConnected = true,
                networkHandle = 909L,
                inferredBackend = InferredVpnBackend.TAILSCALE,
                dnsLeakWarning = DnsLeakWarning.PRIVATE_DNS_ACTIVE
            )
        )
        val mockStatus = MutableStateFlow(MockLocationStatus())
        val notices = mutableListOf<String>()
        val london = RegionalProfile(
            id = "uk",
            name = "London",
            regionCode = "UK",
            latitude = 51.5074,
            longitude = -0.1278,
            vpnBackend = VpnBackend.TAILSCALE,
            mappedPackages = listOf("bbc.iplayer.android"),
            autoLaunchApp = true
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
            stopMockLocation = {},
            stabilizationDelayMs = 0L,
            verifyEgressCountryProvider = { true },
            egressCountryVerifier = EgressCountryVerifier(object : EgressCountryLookup {
                override suspend fun fetchEgressCountryCode(): String = "GB"
            }),
            notifyUser = { notices += it }
        )

        val first = coordinator.activate(london) as ActivationProgress.Active
        assertEquals(DnsLeakWarning.PRIVATE_DNS_ACTIVE.userMessage, first.notice)
        assertEquals(1, notices.size)

        val second = coordinator.activate(london) as ActivationProgress.Active
        assertNull(second.notice)
        assertEquals(1, notices.size)
    }
}
