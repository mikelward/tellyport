package tv.tellyport.vpn

import tv.tellyport.log.TellyportLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * An exit node advertised on the user's tailnet (e.g., a family Apple TV or GL.iNet box).
 */
data class TailscaleExitNode(
    val id: String,
    val hostName: String,
    val countryCode: String? = null,
    val city: String? = null,
    val online: Boolean = true
) {
    val displayLabel: String
        get() = buildString {
            append(hostName)
            if (!countryCode.isNullOrBlank()) {
                append(" (")
                append(countryCode.uppercase())
                append(")")
            }
        }

    /** Whether Tailscale knows where it is: its country, and maybe its city. */
    val hasLocation: Boolean get() = !countryCode.isNullOrBlank()

    fun matchesIdentifier(identifier: String?): Boolean {
        val target = identifier?.trim().orEmpty()
        if (target.isEmpty()) return false
        return id.equals(target, ignoreCase = true) ||
            hostName.equals(target, ignoreCase = true)
    }
}

/**
 * Authentication lifecycle state of Tellyport's built-in Tailscale client.
 */
sealed class EmbeddedTailscaleAuthState {
    /** Native `libtailscale` `.aar` is not bundled in this build yet. */
    data object Unavailable : EmbeddedTailscaleAuthState()

    /** Engine is available but not signed into a tailnet. */
    data object LoggedOut : EmbeddedTailscaleAuthState()

    /** Interactive browser sign-in is required; show [authUrl] (and QR code) on TV. */
    data class NeedsLogin(val authUrl: String) : EmbeddedTailscaleAuthState()

    /**
     * Signed into [tailnetName] as [nodeName] with discovered [exitNodes]. While signing in again
     * to renew it, [renewalUrl] is the sign-in page; the current sign-in keeps working meanwhile.
     */
    data class LoggedIn(
        val nodeName: String,
        val tailnetName: String,
        val exitNodes: List<TailscaleExitNode> = emptyList(),
        val renewalUrl: String? = null
    ) : EmbeddedTailscaleAuthState()
}

/**
 * Live telemetry and control state for Tellyport's built-in Tailscale client.
 */
data class EmbeddedTailscaleStatus(
    val engineAvailable: Boolean = false,
    val isVpnRunning: Boolean = false,
    val vpnPermissionGranted: Boolean = false,
    val authState: EmbeddedTailscaleAuthState = EmbeddedTailscaleAuthState.Unavailable,
    val activeExitNode: String? = null,
    val errorMessage: String? = null,
    /**
     * When this device's sign-in expires, or expired: kept once it has, when Tailscale asks to
     * sign in again, so Tellyport can say why. Null when key expiry is off for this device.
     */
    val keyExpiryEpochMs: Long? = null
) {
    val isLoggedIn: Boolean
        get() = authState is EmbeddedTailscaleAuthState.LoggedIn

    val exitNodes: List<TailscaleExitNode>
        get() = (authState as? EmbeddedTailscaleAuthState.LoggedIn)?.exitNodes.orEmpty()
}

/**
 * Abstraction for Tellyport's embedded Tailscale client (`VpnBackend.TAILSCALE_EMBEDDED`),
 * allowing deterministic JVM testing and clean separation from the native `libtailscale` `.aar`.
 */
interface EmbeddedTailscaleBackend {
    val status: StateFlow<EmbeddedTailscaleStatus>

    /**
     * Awaits any in-flight persisted session restoration triggered on app startup so callers
     * never observe a transient [EmbeddedTailscaleAuthState.LoggedOut] state after a reboot.
     */
    suspend fun ensureSessionRestored() {}

    /**
     * Re-checks Android [android.net.VpnService.prepare] consent state and updates [status].
     */
    fun refreshVpnPermission() {}

    /**
     * Starts the embedded Tailscale engine and initiates sign-in (interactive login URL when
     * [authKey] is blank, or non-interactive login when an auth key is provided).
     */
    suspend fun startAndLogin(authKey: String? = null): Boolean

    /**
     * Switches the active exit node on the running embedded Tailscale client without tearing
     * down the VPN interface. Pass `null` to clear the exit node.
     */
    suspend fun selectExitNode(exitNodeIdOrName: String?): Boolean

    /**
     * Asks for a fresh sign-in while staying signed in, so the sign-in can be renewed before it
     * expires; the sign-in URL then appears as [EmbeddedTailscaleAuthState.NeedsLogin].
     */
    suspend fun reauthenticate(): Boolean = startAndLogin(null)

    /**
     * Signs out of the tailnet and clears local Tailscale client credentials.
     */
    suspend fun logout()

    /**
     * Stops the embedded Tailscale tunnel and clears [EmbeddedTailscaleStatus.activeExitNode].
     */
    suspend fun stop()
}

/**
 * Default [EmbeddedTailscaleBackend] used when the native Go `libtailscale` `.aar` is not
 * compiled into the APK yet. Surfaces clear, non-silent status instead of failing silently.
 */
class UnbundledEmbeddedTailscaleBackend : EmbeddedTailscaleBackend {
    private val _status = MutableStateFlow(
        EmbeddedTailscaleStatus(
            engineAvailable = false,
            authState = EmbeddedTailscaleAuthState.Unavailable
        )
    )
    override val status: StateFlow<EmbeddedTailscaleStatus> = _status.asStateFlow()

    override suspend fun startAndLogin(authKey: String?): Boolean {
        TellyportLog.warning("tailscale: Cannot start built-in Tailscale: native libtailscale engine is not bundled in this build")
        _status.value = _status.value.copy(
            engineAvailable = false,
            isVpnRunning = false,
            errorMessage = ENGINE_UNAVAILABLE_MESSAGE
        )
        return false
    }

    override suspend fun selectExitNode(exitNodeIdOrName: String?): Boolean {
        TellyportLog.warning("tailscale: Cannot switch built-in Tailscale exit node: native libtailscale engine is not bundled")
        _status.value = _status.value.copy(
            errorMessage = ENGINE_UNAVAILABLE_MESSAGE
        )
        return false
    }

    override suspend fun logout() {
        _status.value = EmbeddedTailscaleStatus(
            engineAvailable = false,
            authState = EmbeddedTailscaleAuthState.Unavailable
        )
    }

    override suspend fun stop() {
        _status.value = _status.value.copy(
            isVpnRunning = false,
            activeExitNode = null
        )
    }

    companion object {
        const val ENGINE_UNAVAILABLE_MESSAGE =
            "Built-in Tailscale engine (libtailscale) is not bundled in this build yet."
    }
}
