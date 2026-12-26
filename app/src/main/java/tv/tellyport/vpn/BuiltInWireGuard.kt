package tv.tellyport.vpn

import android.content.Context
import android.content.pm.PackageManager
import com.mikelward.androidlog.safe
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.BadConfigException
import com.wireguard.config.Config
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import tv.tellyport.log.TellyportLog
import java.io.StringReader

/** Why the built-in tunnel didn't start. */
enum class WireGuardStartError {
    /** Android hasn't been asked, or said no, to Tellyport running a VPN. */
    NO_VPN_PERMISSION,
    /** The config isn't one WireGuard can read. */
    BAD_CONFIG,
    /** WireGuard couldn't bring the tunnel up. */
    FAILED
}

/** Byte and peer counters for diagnostics; carries no addresses, hostnames, or keys. */
data class WireGuardStats(val peers: Int, val rxBytes: Long, val txBytes: Long)

/** Tellyport's own WireGuard tunnel, behind an interface for tests. */
interface BuiltInWireGuard {
    /** The name of the server the tunnel is up with, or null when it's down. */
    val runningServer: StateFlow<String?>

    /** The config the tunnel is up with, as given to [start], or null when it's down. */
    val runningConfig: String?

    /** Whether Android lets Tellyport run a VPN, as asked once in Settings. */
    fun hasVpnPermission(): Boolean

    /** Brings the tunnel up with [config], replacing any server it was up with. Null when up. */
    suspend fun start(serverName: String, config: String): WireGuardStartError?

    /** Takes the tunnel down, if it's up. */
    suspend fun stop()

    /**
     * Whether the running server has answered: a WireGuard tunnel shows as connected at once, even
     * when the server can't be reached, so only a handshake proves it works.
     */
    suspend fun hasHandshake(): Boolean

    /** Peer count and byte totals for the running tunnel, or null when down or unavailable. */
    suspend fun stats(): WireGuardStats? = null
}

/** Whether [config] is a WireGuard config Tellyport can run. */
fun isValidWireGuardConfig(config: String): Boolean = parseWireGuardConfig(config) != null

private fun stripBom(config: String): String = config.removePrefix("\uFEFF")

/**
 * [config] with a positive keepalive for each peer that has none (or `0`, which disables it).
 * WireGuard only shakes hands when it has traffic to send, and right after a switch nothing may be
 * sending, so the handshake Tellyport waits for to know a server works might never come; a
 * keepalive starts one at once, and keeps the tunnel open through home routers while a stream plays.
 */
internal fun withKeepalive(config: String, seconds: Int = KEEPALIVE_SECONDS): String {
    val out = StringBuilder()
    var inPeer = false
    var peerHasKeepalive = false
    fun endPeer() {
        if (inPeer && !peerHasKeepalive) out.append("PersistentKeepalive = ").append(seconds).append('\n')
    }
    for (line in stripBom(config).trimEnd().lines()) {
        val trimmed = line.trim()
        if (trimmed.startsWith("[")) {
            endPeer()
            inPeer = trimmed.equals("[Peer]", ignoreCase = true)
            peerHasKeepalive = false
            out.append(line).append('\n')
        } else if (inPeer && trimmed.substringBefore('=').trim().equals("PersistentKeepalive", ignoreCase = true)) {
            val rawValue = trimmed.substringAfter('=', "").substringBefore('#').trim()
            val value = rawValue.toIntOrNull()
            peerHasKeepalive = true
            if (value == 0 || rawValue.equals("off", ignoreCase = true)) {
                // 0 / off disables keepalive; replace it so the tunnel still initiates a handshake.
                out.append("PersistentKeepalive = ").append(seconds).append('\n')
            } else {
                out.append(line).append('\n')
            }
        } else {
            out.append(line).append('\n')
        }
    }
    endPeer()
    return out.toString()
}

private const val KEEPALIVE_SECONDS = 25

/**
 * [config] with `::/0` added to any `[Peer]` whose `AllowedIPs` routes all IPv4 (`0.0.0.0/0`)
 * without routing all IPv6 (`::/0`). `GoBackend` unconditionally calls `allowFamily(AF_INET6)`,
 * so without `::/0` Android falls IPv6 traffic through to the underlying home Wi-Fi instead of
 * keeping it inside the VPN. Split-tunnel configs (without `0.0.0.0/0`) are left untouched.
 */
internal fun withIpv6DefaultRoute(config: String): String {
    val clean = stripBom(config)
    val lines = clean.lines()
    var inPeer = false
    val peerAllowedIpLines = mutableListOf<Int>()
    var peerHasV4Default = false
    var peerHasV6Default = false
    var anyPeerHasV6Default = false
    val appendIndices = HashSet<Int>()

    fun finishPeer() {
        if (inPeer && peerHasV6Default) {
            anyPeerHasV6Default = true
        }
        if (inPeer && peerHasV4Default && !peerHasV6Default && peerAllowedIpLines.isNotEmpty()) {
            appendIndices.add(peerAllowedIpLines.last())
        }
        peerAllowedIpLines.clear()
        peerHasV4Default = false
        peerHasV6Default = false
    }

    lines.forEachIndexed { idx, raw ->
        val trimmed = raw.trim()
        if (trimmed.startsWith("[")) {
            finishPeer()
            inPeer = trimmed.equals("[Peer]", ignoreCase = true)
        } else if (inPeer && trimmed.substringBefore('=').trim().equals("AllowedIPs", ignoreCase = true)) {
            peerAllowedIpLines.add(idx)
            val entries = trimmed.substringAfter('=', "").substringBefore('#').split(',')
            for (entry in entries) {
                val cidr = entry.trim()
                if (cidr == "0.0.0.0/0") peerHasV4Default = true
                if (cidr == "::/0" || cidr == "0::/0") peerHasV6Default = true
            }
        }
    }
    finishPeer()

    if (anyPeerHasV6Default || appendIndices.isEmpty()) return clean
    return lines.mapIndexed { idx, line ->
        if (idx !in appendIndices) {
            line
        } else {
            val hashIdx = line.indexOf('#')
            if (hashIdx >= 0) {
                "${line.substring(0, hashIdx).trimEnd()}, ::/0 ${line.substring(hashIdx)}"
            } else {
                "${line.trimEnd()}, ::/0"
            }
        }
    }.joinToString("\n")
}

/**
 * Tellypad, the launcher, which has a page of its own for typing keys from a phone. Android keeps
 * the home network out of every app inside a VPN that carries everything, so it stays outside.
 */
private val TELLYPAD_PACKAGES = listOf("tv.tellypad", "tv.tellypad.debug")

/** Which of Tellypad's apps are here. The VPN can't start if it names one that isn't. */
internal fun installedTellypad(context: Context): List<String> = TELLYPAD_PACKAGES.filter {
    try {
        context.packageManager.getApplicationInfo(it, 0)
        true
    } catch (ex: PackageManager.NameNotFoundException) {
        // Usual: most TVs have one of the two, or neither.
        TellyportLog.event("wireguard: Not leaving out a launcher that isn't here (%s)", safe(ex.javaClass.simpleName))
        false
    }
}

/**
 * [config] with [packages] outside the tunnel. A config that lists the apps inside it is left
 * alone: it can't list both.
 */
internal fun leavingOut(packages: List<String>, config: String): String {
    val clean = stripBom(config)
    val lines = clean.lines()
    val listsAppsInside = lines.any {
        it.substringBefore('=').trim().equals("IncludedApplications", ignoreCase = true)
    }
    if (packages.isEmpty() || listsAppsInside) return clean
    return lines.joinToString("\n") { line ->
        if (line.trim().startsWith("[Interface]", ignoreCase = true)) {
            "$line\nExcludedApplications = ${packages.joinToString(", ")}"
        } else {
            line
        }
    }
}

internal fun parseWireGuardConfig(config: String): Config? = try {
    Config.parse(java.io.BufferedReader(StringReader(stripBom(config))))
} catch (ex: BadConfigException) {
    // Log only the parser's fixed enum fields; ex.message/ex.text can quote lines containing keys.
    TellyportLog.event(
        "wireguard: A config didn't parse (%s %s/%s/%s)",
        safe(ex.javaClass.simpleName),
        safe(ex.section.name),
        safe(ex.location.name),
        safe(ex.reason.name)
    )
    null
} catch (ex: Exception) {
    // The parser's message can quote the line with the key, so only its type is logged.
    TellyportLog.event("wireguard: A config didn't parse (%s)", safe(ex.javaClass.simpleName))
    null
}

/**
 * [BuiltInWireGuard] on the WireGuard project's Go backend, which runs its own `VpnService`. One
 * tunnel at a time: starting a server takes the last one down. Calls run on one thread, since the
 * backend blocks and isn't meant to be called from two at once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GoBackendWireGuard(
    context: Context,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)
) : BuiltInWireGuard {
    private val appContext = context.applicationContext
    private val backend by lazy { GoBackend(appContext) }
    private val _runningServer = MutableStateFlow<String?>(null)
    override val runningServer: StateFlow<String?> = _runningServer.asStateFlow()
    @Volatile override var runningConfig: String? = null
        private set
    @Volatile private var tunnel: NamedTunnel? = null

    /** Tells [onDown] when it goes down, including when Android turns the VPN off for another app. */
    internal class NamedTunnel(
        private val tunnelName: String,
        private val onDown: (NamedTunnel) -> Unit
    ) : Tunnel {
        /** Whether it has gone down; read and written under the engine's lock. */
        var isDown = false
        override fun getName(): String = tunnelName
        override fun onStateChange(newState: Tunnel.State) {
            TellyportLog.event("wireguard: Tunnel is now %s", safe(newState.name))
            if (newState == Tunnel.State.DOWN) onDown(this)
        }
    }

    internal fun newTunnel(): NamedTunnel = NamedTunnel("tellyport", ::forget)

    /**
     * Records [next] as up with [serverName]'s [config], unless it already went down: Android can
     * revoke the VPN as soon as it's up, before this runs. Returns whether it was recorded.
     */
    internal fun markRunning(next: NamedTunnel, serverName: String, config: String): Boolean = synchronized(this) {
        if (next.isDown) return@synchronized false
        tunnel = next
        runningConfig = config
        _runningServer.value = serverName
        true
    }

    /** Forgets [down] if it's the running tunnel: it may go down from another thread, when the VPN is revoked. */
    private fun forget(down: NamedTunnel) = synchronized(this) {
        down.isDown = true
        if (tunnel !== down) return@synchronized
        tunnel = null
        runningConfig = null
        _runningServer.value = null
    }

    override fun hasVpnPermission(): Boolean = TellyportTailscaleVpnService.isVpnPermissionGranted(appContext)

    override suspend fun start(serverName: String, config: String): WireGuardStartError? = withContext(dispatcher) {
        if (!hasVpnPermission()) return@withContext WireGuardStartError.NO_VPN_PERMISSION
        val parsed = parseWireGuardConfig(
            leavingOut(installedTellypad(appContext), withKeepalive(withIpv6DefaultRoute(config)))
        ) ?: return@withContext WireGuardStartError.BAD_CONFIG
        try {
            tunnel?.let {
                backend.setState(it, Tunnel.State.DOWN, null)
                forget(it)
            }
            // WireGuard limits tunnel names to 15 characters of a set it accepts.
            val next = newTunnel()
            backend.setState(next, Tunnel.State.UP, parsed)
            if (!markRunning(next, serverName, config)) {
                TellyportLog.warning("wireguard: The tunnel went down as it started")
                return@withContext WireGuardStartError.FAILED
            }
            TellyportLog.event("wireguard: Started")
            null
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "wireguard: Couldn't start the tunnel")
            synchronized(this@GoBackendWireGuard) {
                tunnel = null
                runningConfig = null
                _runningServer.value = null
            }
            WireGuardStartError.FAILED
        }
    }

    override suspend fun hasHandshake(): Boolean = withContext(dispatcher) {
        val current = tunnel ?: return@withContext false
        try {
            val stats = backend.getStatistics(current)
            stats.peers().any { key -> (stats.peer(key)?.latestHandshakeEpochMillis() ?: 0L) > 0L }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "wireguard: Couldn't read the tunnel's statistics")
            false
        }
    }

    override suspend fun stats(): WireGuardStats? = withContext(dispatcher) {
        val current = tunnel ?: return@withContext null
        try {
            val stats = backend.getStatistics(current)
            WireGuardStats(
                peers = stats.peers().size,
                rxBytes = stats.totalRx(),
                txBytes = stats.totalTx()
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "wireguard: Couldn't read the tunnel's statistics")
            null
        }
    }

    override suspend fun stop() = withContext(dispatcher) {
        val current = tunnel ?: return@withContext
        try {
            backend.setState(current, Tunnel.State.DOWN, null)
            TellyportLog.event("wireguard: Stopped")
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "wireguard: Couldn't stop the tunnel")
        } finally {
            forget(current)
        }
    }
}
