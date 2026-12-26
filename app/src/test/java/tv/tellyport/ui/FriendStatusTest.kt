package tv.tellyport.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tv.tellyport.data.Friend
import tv.tellyport.data.FriendCheck
import tv.tellyport.data.FriendConnection
import tv.tellyport.data.InviteState
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.WireGuardServer
import tv.tellyport.vpn.TailscaleExitNode
import java.time.ZoneId

class FriendStatusTest {

    private val servers = listOf(WireGuardServer("us-boston-1", "a"), WireGuardServer("us-boston-2", "b"))
    private val boston = RegionalProfile(
        id = "boston", name = "Boston", regionCode = "US", latitude = 0.0, longitude = 0.0,
        vpnBackend = VpnBackend.WIREGUARD, servers = servers
    )
    private val london = boston.copy(
        id = "london", name = "London", vpnBackend = VpnBackend.TAILSCALE_EMBEDDED, tunnelName = "priya-pi", servers = emptyList()
    )
    private val profiles = listOf(boston, london)
    private val sams = FriendConnection("boston", "us-boston-1")
    private val priyas = FriendConnection("london", "priya-pi")
    private val sam = Friend(id = "sam", name = "Sam", connection = sams)
    private val priya = Friend(id = "priya", name = "Priya", connection = priyas)

    private fun status(friend: Friend, check: FriendCheck? = null, nodes: List<TailscaleExitNode> = emptyList(), on: List<RegionalProfile> = profiles) =
        friendStatus(friend, check, on, nodes)

    @Test
    fun beforeTheresAConnection_itsTheInvitation() {
        assertEquals(FriendStatus.INVITED, status(Friend(name = "Alex", state = InviteState.INVITED)))
        assertEquals(FriendStatus.CANT_SHARE, status(Friend(name = "Jo", state = InviteState.CANT_SHARE)))
    }

    @Test
    fun aWireGuardConnection_saysHowItLastDid() {
        val worked = FriendCheck(sams, lastWorkedAtMillis = 10L)
        assertEquals(FriendStatus.NOT_USED, status(sam))
        assertEquals(FriendStatus.WORKING, status(sam, worked))
        assertEquals(FriendStatus.NOT_CONNECTING, status(sam, worked.with(worked = false, atMillis = 20L)))
        // How another connection did says nothing about this one.
        assertEquals(FriendStatus.NOT_USED, status(sam, worked.copy(connection = priyas)))
    }

    @Test
    fun aTailscaleConnection_saysWhetherItsOnlineNow() {
        val node = TailscaleExitNode(id = "n1", hostName = "priya-pi", online = false)
        assertEquals(FriendStatus.OFFLINE, status(priya, FriendCheck(priyas, lastWorkedAtMillis = 10L), listOf(node)))
        assertEquals(FriendStatus.ONLINE, status(priya, FriendCheck(priyas).with(false, 5L), listOf(node.copy(online = true))))
    }

    @Test
    fun aRemovedConnection_isGone_butConfigsKeptOnAnotherDeviceArent() {
        assertEquals(FriendStatus.CONNECTION_GONE, status(sam, on = listOf(london)))
        assertEquals(FriendStatus.CONNECTION_GONE, status(sam, on = listOf(boston.copy(servers = servers.drop(1)))))
        val withoutConfigs = listOf(boston.copy(servers = emptyList()))
        assertEquals(FriendStatus.WORKING, status(sam, FriendCheck(sams, lastWorkedAtMillis = 10L), on = withoutConfigs))
        assertNull(testProfile(sams, withoutConfigs))
    }

    @Test
    fun withTheTailscaleApp_nobodyKnowsWhichExitNodeItUses() {
        val external = listOf(london.copy(vpnBackend = VpnBackend.TAILSCALE))
        assertEquals(emptyList<ConnectionChoice>(), connectionChoices(Friend(name = "Alex"), emptyList(), external))
        assertNull(testProfile(priyas, external))
        assertEquals(FriendStatus.CONNECTION_GONE, status(priya, FriendCheck(priyas, lastWorkedAtMillis = 10L), on = external))
    }

    @Test
    fun choices_leaveOutOtherFriendsConnections_andKeepTheirOwn() {
        val alex = Friend(id = "alex", name = "Alex")
        assertEquals(
            listOf("us-boston-2", "priya-pi"),
            connectionChoices(alex, listOf(sam, alex), profiles).map { it.connection.name }
        )
        // One this device doesn't have stays, so saving another change doesn't lose it.
        assertEquals(
            listOf(sams, priyas),
            connectionChoices(sam, listOf(sam), listOf(boston.copy(servers = emptyList()), london)).map { it.connection }
        )
    }

    @Test
    fun aTest_connectsToThatFriendsServerAlone() {
        assertEquals(listOf("us-boston-1"), testProfile(sams, profiles)?.servers?.map { it.name })
        assertEquals("priya-pi", testProfile(priyas, profiles)?.tunnelName)
    }

    @Test
    fun days_areCalendarDays() {
        val utc = ZoneId.of("UTC")
        val midnight = 1_800_057_600_000L / 86_400_000L * 86_400_000L
        assertEquals(1, daysBetween(midnight - 1, midnight, utc))
        assertEquals(0, daysBetween(midnight, midnight + 86_399_999L, utc))
        assertEquals(0, daysBetween(midnight + 1, midnight, utc))
    }
}
