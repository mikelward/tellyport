package tv.tellyport.vpn

import com.mikelward.androidlog.safe
import tv.tellyport.log.TellyportLog
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.lang.reflect.Proxy

/**
 * Pure Kotlin parser converting JSON snapshots emitted by `tailscale-engine` (Go) into
 * [EmbeddedTailscaleStatus].
 */
object LibtailscaleStatusParser {
    private const val TAG = "LibtailscaleStatus"

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    internal data class GoExitNodeDto(
        val id: String = "",
        val hostName: String = "",
        val countryCode: String? = null,
        val city: String? = null,
        val online: Boolean = true
    )

    @Serializable
    internal data class GoStatusDto(
        val backendState: String = "",
        val authUrl: String? = null,
        val vpnRunning: Boolean = false,
        val nodeName: String? = null,
        val tailnetName: String? = null,
        val keyExpiryMs: Long = 0L,
        val activeExitNode: String? = null,
        val exitNodes: List<GoExitNodeDto> = emptyList(),
        val errorMessage: String? = null
    )

    private fun loggedIn(dto: GoStatusDto, exitNodes: List<TailscaleExitNode>, renewalUrl: String?) =
        EmbeddedTailscaleAuthState.LoggedIn(
            nodeName = dto.nodeName?.trim().orEmpty().ifEmpty { "tellyport-tv" },
            tailnetName = dto.tailnetName?.trim().orEmpty().ifEmpty { "tailnet" },
            exitNodes = exitNodes,
            renewalUrl = renewalUrl
        )

    fun parse(
        rawJson: String,
        vpnPermissionGranted: Boolean
    ): EmbeddedTailscaleStatus {
        val dto = try {
            json.decodeFromString(GoStatusDto.serializer(), rawJson)
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "tailscale: Failed to parse embedded Tailscale status JSON")
            return EmbeddedTailscaleStatus(
                engineAvailable = true,
                vpnPermissionGranted = vpnPermissionGranted,
                authState = EmbeddedTailscaleAuthState.LoggedOut,
                errorMessage = "Unable to parse Tailscale status."
            )
        }

        val exitNodes = dto.exitNodes
            .filter { it.id.isNotBlank() || it.hostName.isNotBlank() }
            .map { node ->
                TailscaleExitNode(
                    id = node.id.ifBlank { node.hostName },
                    hostName = node.hostName.ifBlank { node.id },
                    countryCode = node.countryCode?.trim()?.ifEmpty { null },
                    city = node.city?.trim()?.ifEmpty { null },
                    online = node.online
                )
            }

        val authUrl = dto.authUrl?.trim()?.ifEmpty { null }
        val signedIn = dto.backendState.equals("Running", ignoreCase = true) ||
            dto.backendState.equals("Stopped", ignoreCase = true) && !dto.nodeName.isNullOrBlank()
        val authState = when {
            // Signing in again to renew: the current sign-in still works until it expires.
            signedIn && authUrl != null && !dto.nodeName.isNullOrBlank() -> loggedIn(dto, exitNodes, renewalUrl = authUrl)
            authUrl != null -> EmbeddedTailscaleAuthState.NeedsLogin(authUrl)
            signedIn -> loggedIn(dto, exitNodes, renewalUrl = null)
            else -> EmbeddedTailscaleAuthState.LoggedOut
        }

        return EmbeddedTailscaleStatus(
            engineAvailable = true,
            isVpnRunning = dto.vpnRunning,
            vpnPermissionGranted = vpnPermissionGranted,
            authState = authState,
            activeExitNode = dto.activeExitNode?.trim()?.ifEmpty { null },
            errorMessage = dto.errorMessage?.trim()?.ifEmpty { null },
            keyExpiryEpochMs = dto.keyExpiryMs.takeIf { it > 0L }
        )
    }
}

/**
 * Reflection-backed bridge to the `gomobile`-compiled `tellyport-tailscale.aar` (`tailscale-engine`).
 *
 * Keeping the binding dynamic allows JVM unit tests and NDK-less local builds to compile cleanly
 * while automatically activating the real native Tailscale engine whenever `app/libs/tellyport-tailscale.aar`
 * is bundled into the APK/AAB.
 */
class LibtailscaleBackend(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val vpnPermissionChecker: (Context) -> Boolean = TellyportTailscaleVpnService::isVpnPermissionGranted
) : EmbeddedTailscaleBackend {

    private val appContext = context.applicationContext
    private val backendScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + ioDispatcher
    )
    private val _status = MutableStateFlow(
        EmbeddedTailscaleStatus(
            engineAvailable = true,
            vpnPermissionGranted = vpnPermissionChecker(appContext),
            authState = EmbeddedTailscaleAuthState.LoggedOut
        )
    )
    override val status: StateFlow<EmbeddedTailscaleStatus> = _status.asStateFlow()

    private val engineLock = Any()
    private var nativeEngine: Any? = null

    private val restoreJob = backendScope.launch {
        restorePersistedSessionIfPresent()
    }

    override suspend fun ensureSessionRestored() {
        restoreJob.join()
    }

    override fun refreshVpnPermission() {
        val granted = vpnPermissionChecker(appContext)
        val current = _status.value
        val clearedError = if (granted && current.errorMessage?.contains("VPN permission", ignoreCase = true) == true) {
            null
        } else {
            current.errorMessage
        }
        _status.value = current.copy(
            vpnPermissionGranted = granted,
            errorMessage = clearedError
        )
    }

    private suspend fun restorePersistedSessionIfPresent() {
        val stateFile = File(File(appContext.filesDir, "tailscale"), "tailscale.state")
        if (!stateFile.exists() || stateFile.length() == 0L) {
            return
        }
        try {
            if (vpnPermissionChecker(appContext)) {
                TellyportTailscaleVpnService.ensureServiceRunning(appContext)
            }
            val engine = getOrCreateEngine() ?: return
            engine.javaClass.getMethod("restoreSession").invoke(engine)
            refreshFromEngine(engine)
        } catch (ex: kotlinx.coroutines.CancellationException) {
            throw ex
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "tailscale: Failed to restore persisted embedded Tailscale session")
        }
    }

    override suspend fun startAndLogin(authKey: String?): Boolean = withContext(ioDispatcher) {
        try {
            if (!vpnPermissionChecker(appContext)) {
                _status.value = _status.value.copy(
                    vpnPermissionGranted = false,
                    errorMessage = "Grant Android VPN permission to Tellyport before starting Built-in Tailscale."
                )
                return@withContext false
            }
            if (!TellyportTailscaleVpnService.ensureServiceRunning(appContext)) {
                _status.value = _status.value.copy(
                    errorMessage = "Unable to start Tellyport VPN service."
                )
                return@withContext false
            }
            val engine = getOrCreateEngine() ?: return@withContext false
            val startMethod = engine.javaClass.getMethod("start", String::class.java)
            startMethod.invoke(engine, authKey.orEmpty())
            refreshFromEngine(engine)
            true
        } catch (ex: kotlinx.coroutines.CancellationException) {
            throw ex
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "tailscale: Failed to start embedded Tailscale engine")
            _status.value = _status.value.copy(
                errorMessage = "Built-in Tailscale failed to start: ${ex.cause?.message ?: ex.message}"
            )
            false
        }
    }

    override suspend fun selectExitNode(exitNodeIdOrName: String?): Boolean = withContext(ioDispatcher) {
        try {
            if (!exitNodeIdOrName.isNullOrBlank()) {
                if (!vpnPermissionChecker(appContext)) {
                    _status.value = _status.value.copy(
                        vpnPermissionGranted = false,
                        errorMessage = "Grant Android VPN permission to Tellyport before switching exit nodes."
                    )
                    return@withContext false
                }
                if (!TellyportTailscaleVpnService.ensureServiceRunning(appContext)) {
                    _status.value = _status.value.copy(
                        errorMessage = "Unable to start Tellyport VPN service."
                    )
                    return@withContext false
                }
            }
            val engine = getOrCreateEngine() ?: return@withContext false
            val selectMethod = engine.javaClass.getMethod("selectExitNode", String::class.java)
            selectMethod.invoke(engine, exitNodeIdOrName.orEmpty())
            refreshFromEngine(engine)
            true
        } catch (ex: kotlinx.coroutines.CancellationException) {
            throw ex
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "tailscale: Failed to switch embedded Tailscale exit node")
            _status.value = _status.value.copy(
                errorMessage = ex.cause?.message ?: "Failed to switch Tailscale exit node."
            )
            false
        }
    }

    override suspend fun reauthenticate(): Boolean = withContext(ioDispatcher) {
        try {
            val engine = synchronized(engineLock) { nativeEngine } ?: return@withContext false
            engine.javaClass.getMethod("reauthenticate").invoke(engine)
            refreshFromEngine(engine)
            true
        } catch (ex: kotlinx.coroutines.CancellationException) {
            throw ex
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "tailscale: Failed to ask for a new embedded Tailscale sign-in")
            _status.value = _status.value.copy(
                errorMessage = "Couldn't start signing in again. Sign out, then sign in."
            )
            false
        }
    }

    override suspend fun logout() {
        withContext(ioDispatcher) {
            try {
                val engine = synchronized(engineLock) { nativeEngine } ?: return@withContext
                engine.javaClass.getMethod("logout").invoke(engine)
                refreshFromEngine(engine)
                TellyportTailscaleVpnService.stopActiveService()
            } catch (ex: kotlinx.coroutines.CancellationException) {
                throw ex
            } catch (ex: Exception) {
                TellyportLog.failure(ex, "tailscale: Failed to sign out of embedded Tailscale")
            }
        }
    }

    override suspend fun stop() {
        withContext(ioDispatcher) {
            try {
                val engine = synchronized(engineLock) { nativeEngine } ?: return@withContext
                engine.javaClass.getMethod("stop").invoke(engine)
                refreshFromEngine(engine)
                TellyportTailscaleVpnService.stopActiveService()
            } catch (ex: kotlinx.coroutines.CancellationException) {
                throw ex
            } catch (ex: Exception) {
                TellyportLog.failure(ex, "tailscale: Failed to stop embedded Tailscale")
            }
        }
    }

    private fun getOrCreateEngine(): Any? = synchronized(engineLock) {
        nativeEngine?.let { return it }
        try {
            val pkgClass = Class.forName(GOMOBILE_CLASS_NAME)
            val tunProviderIface = Class.forName(TUN_PROVIDER_INTERFACE)
            val statusListenerIface = Class.forName(STATUS_LISTENER_INTERFACE)

            val tunProxy = Proxy.newProxyInstance(
                tunProviderIface.classLoader,
                arrayOf(tunProviderIface)
            ) { _, method, args ->
                when (method.name) {
                    "openTun" -> {
                        val ipv4 = args?.getOrNull(0) as? String ?: ""
                        val ipv6 = args?.getOrNull(1) as? String ?: ""
                        val routesCsv = args?.getOrNull(2) as? String ?: ""
                        val dns = args?.getOrNull(3) as? String ?: ""
                        val mtu = (args?.getOrNull(4) as? Number)?.toInt() ?: 1280
                        TellyportTailscaleVpnService.openTunFromActiveService(
                            ipv4Cidr = ipv4,
                            ipv6Cidr = ipv6,
                            routesCsv = routesCsv,
                            dnsServer = dns,
                            mtu = mtu
                        ).toLong()
                    }
                    "protectSocket" -> {
                        val fd = (args?.getOrNull(0) as? Number)?.toInt() ?: -1
                        TellyportTailscaleVpnService.protectSocketFromActiveService(fd)
                    }
                    "interfacesJSON" -> networkInterfacesJson()
                    else -> null
                }
            }

            val listenerProxy = Proxy.newProxyInstance(
                statusListenerIface.classLoader,
                arrayOf(statusListenerIface)
            ) { _, method, args ->
                if (method.name == "onStatusChanged") {
                    val rawJson = args?.getOrNull(0) as? String ?: return@newProxyInstance null
                    _status.value = LibtailscaleStatusParser.parse(
                        rawJson = rawJson,
                        vpnPermissionGranted = vpnPermissionChecker(appContext)
                    )
                }
                null
            }

            val stateDir = File(appContext.filesDir, "tailscale").absolutePath
            val hostname = "tellyport-${Build.MODEL.orEmpty().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "tv" }}"
            val newEngineMethod = pkgClass.getMethod(
                "newEngine",
                String::class.java,
                String::class.java,
                tunProviderIface,
                statusListenerIface
            )
            val created = newEngineMethod.invoke(null, stateDir, hostname, tunProxy, listenerProxy)
            nativeEngine = created
            if (created != null) {
                val networkChanged = created.javaClass.getMethod("networkChanged")
                watchDirectNetworks(appContext) { networkChanged.invoke(created) }
            }
            created
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "tailscale: Failed to initialize native libtailscale engine")
            _status.value = _status.value.copy(
                errorMessage = "Unable to initialize Built-in Tailscale engine."
            )
            null
        }
    }

    private fun refreshFromEngine(engine: Any) {
        try {
            val rawJson = engine.javaClass.getMethod("statusJSON").invoke(engine) as? String ?: return
            _status.value = LibtailscaleStatusParser.parse(
                rawJson = rawJson,
                vpnPermissionGranted = vpnPermissionChecker(appContext)
            )
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "tailscale: Failed to read embedded Tailscale status")
        }
    }

    companion object {
        private const val TAG = "LibtailscaleBackend"
        internal const val GOMOBILE_CLASS_NAME = "tv.tellyport.tailscaleengine.Tailscaleengine"
        private const val TUN_PROVIDER_INTERFACE = "tv.tellyport.tailscaleengine.TunProvider"
        private const val STATUS_LISTENER_INTERFACE = "tv.tellyport.tailscaleengine.StatusListener"

        fun isNativeEngineBundled(): Boolean {
            return try {
                Class.forName(
                    GOMOBILE_CLASS_NAME,
                    false,
                    LibtailscaleBackend::class.java.classLoader
                )
                true
            } catch (ex: ClassNotFoundException) {
                // Expected when building or testing without the optional native Go AAR.
                TellyportLog.event("tailscale: Native libtailscale AAR not present on classpath: %s", safe(ex.javaClass.simpleName))
                false
            } catch (ex: LinkageError) {
                TellyportLog.failure(ex, "tailscale: Native libtailscale AAR present but cannot be linked in this runtime")
                false
            }
        }
    }
}

/**
 * Selects [LibtailscaleBackend] when `tellyport-tailscale.aar` is bundled in the APK,
 * falling back cleanly to [UnbundledEmbeddedTailscaleBackend] otherwise (or under JVM/Robolectric
 * tests where Android ARM `.so` binaries cannot be loaded).
 */
object EmbeddedTailscaleBackendFactory {
    fun create(context: Context): EmbeddedTailscaleBackend {
        if (Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) {
            return UnbundledEmbeddedTailscaleBackend()
        }
        return if (LibtailscaleBackend.isNativeEngineBundled()) {
            LibtailscaleBackend(context)
        } else {
            UnbundledEmbeddedTailscaleBackend()
        }
    }
}
