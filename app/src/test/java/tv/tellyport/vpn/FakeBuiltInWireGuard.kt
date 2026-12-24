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
    var startError: (String) -> WireGuardStartError? = { null }
) : BuiltInWireGuard {
    private val running = MutableStateFlow<String?>(null)
    override val runningServer: StateFlow<String?> = running
    override var runningConfig: String? = null
    val started = mutableListOf<String>()
    var stops = 0
    private var nextHandle = 1_000L

    override fun hasVpnPermission() = allowed

    override suspend fun start(serverName: String, config: String): WireGuardStartError? {
        started += serverName
        startError(serverName)?.let { return it }
        running.value = serverName
        runningConfig = config
        vpn.value = VpnConnectionState(isConnected = true, hasInternetCapability = true, networkHandle = nextHandle++)
        return null
    }

    override suspend fun stop() {
        stops++
        running.value = null
        runningConfig = null
        vpn.value = VpnConnectionState()
    }

    override suspend fun hasHandshake() = running.value in answering
}
