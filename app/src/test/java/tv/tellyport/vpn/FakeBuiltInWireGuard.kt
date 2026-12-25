package tv.tellyport.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Tellyport's own tunnel without Android: [start] brings [vpn] up on a new network, and only
 * servers in [answering] handshake.
 */
class FakeBuiltInWireGuard(
    private val vpn: MutableStateFlow<VpnConnectionState>,
    var answering: Set<String> = emptySet(),
    var allowed: Boolean = true,
    var startError: (String) -> WireGuardStartError? = { null },
    var handshakeAfterPolls: Int = 0,
    var statsResult: WireGuardStats? = null
) : BuiltInWireGuard {
    private val running = MutableStateFlow<String?>(null)
    override val runningServer: StateFlow<String?> = running
    override var runningConfig: String? = null
    val started = mutableListOf<String>()
    var stops = 0
    private var nextHandle = 1_000L
    private var handshakePolls = 0

    override fun hasVpnPermission() = allowed

    override suspend fun start(serverName: String, config: String): WireGuardStartError? {
        started += serverName
        startError(serverName)?.let { return it }
        handshakePolls = 0
        running.value = serverName
        runningConfig = config
        vpn.value = VpnConnectionState(isConnected = true, hasInternetCapability = true, networkHandle = nextHandle++)
        return null
    }

    override suspend fun stop() {
        stops++
        handshakePolls = 0
        running.value = null
        runningConfig = null
        vpn.value = VpnConnectionState()
    }

    override suspend fun hasHandshake(): Boolean {
        if (running.value !in answering) return false
        return handshakePolls++ >= handshakeAfterPolls
    }

    override suspend fun stats(): WireGuardStats? = if (running.value != null) statsResult else null
}
