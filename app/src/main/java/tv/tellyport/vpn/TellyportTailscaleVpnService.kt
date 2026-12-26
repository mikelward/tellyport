package tv.tellyport.vpn

import tv.tellyport.log.TellyportLog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import tv.tellyport.MainActivity
import tv.tellyport.R
import tv.tellyport.TellyportApplication

/**
 * Android foreground [VpnService] host (`foregroundServiceType="specialUse"`) for Tellyport's
 * built-in multi-exit-node Tailscale client ([tv.tellyport.data.VpnBackend.TAILSCALE_EMBEDDED]).
 */
class TellyportTailscaleVpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        synchronized(serviceLock) {
            activeService = this
            serviceReadyDeferred?.complete(this)
            serviceReadyDeferred = null
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = applicationContext as? TellyportApplication

        when (intent?.action) {
            ACTION_ENSURE_SERVICE -> {
                if (!promoteToForeground(exitNode = null)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                return START_STICKY
            }

            ACTION_STOP -> {
                serviceScope.launch {
                    app?.embeddedTailscaleBackend?.stop()
                    stopForegroundCompat()
                    stopSelf()
                }
                return START_NOT_STICKY
            }

            ACTION_SWITCH_EXIT_NODE -> {
                val exitNode = intent.getStringExtra(EXTRA_EXIT_NODE)
                if (!promoteToForeground(exitNode = exitNode)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                serviceScope.launch {
                    app?.embeddedTailscaleBackend?.selectExitNode(exitNode)
                }
                return START_STICKY
            }

            ACTION_START -> {
                val authKey = intent.getStringExtra(EXTRA_AUTH_KEY)
                val exitNode = intent.getStringExtra(EXTRA_EXIT_NODE)
                if (!promoteToForeground(exitNode = exitNode)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                val backend = app?.embeddedTailscaleBackend ?: run {
                    stopForegroundCompat()
                    stopSelf()
                    return START_NOT_STICKY
                }
                serviceScope.launch {
                    val started = backend.startAndLogin(authKey)
                    if (started && !exitNode.isNullOrBlank()) {
                        backend.selectExitNode(exitNode)
                    } else if (!started) {
                        stopForegroundCompat()
                        stopSelf()
                    }
                }
                return START_STICKY
            }

            else -> {
                TellyportLog.event("tailscaleVpn: Ignoring unrecognized VPN service action")
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
        }
    }

    override fun onRevoke() {
        TellyportLog.warning("tailscaleVpn: Android revoked Tellyport VPN permission; stopping embedded Tailscale")
        val app = applicationContext as? TellyportApplication
        serviceScope.launch {
            app?.embeddedTailscaleBackend?.stop()
            stopForegroundCompat()
            stopSelf()
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        synchronized(serviceLock) {
            if (activeService === this) {
                activeService = null
            }
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun promoteToForeground(exitNode: String?): Boolean {
        return try {
            val notification = buildNotification(exitNode)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "tailscaleVpn: Failed to promote TellyportTailscaleVpnService to foreground")
            false
        }
    }

    private fun stopForegroundCompat() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "tailscaleVpn: Failed to remove VPN foreground notification")
        }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            "Tellyport Built-in Tailscale VPN",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps Tellyport's built-in Tailscale VPN active during streaming playback."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(exitNode: String?): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val subtitle = if (!exitNode.isNullOrBlank()) {
            getString(R.string.vpn_notification_exit_node, exitNode)
        } else {
            getString(R.string.vpn_notification_active)
        }
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_tellyport)
            .setContentTitle(getString(R.string.vpn_notification_title))
            .setContentText(subtitle)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentPendingIntent)
            .build()
    }

    private fun openTun(
        ipv4Cidr: String,
        ipv6Cidr: String,
        routesCsv: String,
        dnsServer: String,
        mtu: Int
    ): Int {
        return try {
            val builder = Builder()
                .setSession("Tellyport Tailscale")
                .setMtu(mtu.coerceIn(1280, 1500))
            if (ipv4Cidr.contains('/')) {
                val parts = ipv4Cidr.split('/')
                val prefix = parts.getOrNull(1)?.toIntOrNull() ?: 32
                builder.addAddress(parts[0], prefix)
            }
            if (ipv6Cidr.contains('/')) {
                val parts = ipv6Cidr.split('/')
                val prefix = parts.getOrNull(1)?.toIntOrNull() ?: 128
                builder.addAddress(parts[0], prefix)
            }
            for ((address, prefix) in routesWithIpv6LeakGuard(parseCidrRoutes(routesCsv))) {
                builder.addRoute(address, prefix)
            }
            if (dnsServer.isNotBlank()) {
                builder.addDnsServer(dnsServer.trim())
            }
            val pfd = builder.establish() ?: return -1
            pfd.detachFd()
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "tailscaleVpn: Failed to establish Android VpnService TUN interface")
            -1
        }
    }

    companion object {
        private const val SERVICE_START_TIMEOUT_MS = 5_000L
        private const val NOTIFICATION_CHANNEL_ID = "tellyport_tailscale_vpn"
        internal const val NOTIFICATION_ID = 4202
        const val ACTION_ENSURE_SERVICE = "tv.tellyport.vpn.action.ENSURE_SERVICE"
        const val ACTION_START = "tv.tellyport.vpn.action.START_EMBEDDED_TAILSCALE"
        const val ACTION_SWITCH_EXIT_NODE = "tv.tellyport.vpn.action.SWITCH_EXIT_NODE"
        const val ACTION_STOP = "tv.tellyport.vpn.action.STOP_EMBEDDED_TAILSCALE"
        const val EXTRA_EXIT_NODE = "extra_exit_node"
        const val EXTRA_AUTH_KEY = "extra_auth_key"

        private val serviceLock = Any()

        @Volatile
        private var activeService: TellyportTailscaleVpnService? = null
        private var serviceReadyDeferred: CompletableDeferred<TellyportTailscaleVpnService>? = null

        internal fun parseCidrRoutes(routesCsv: String): List<Pair<String, Int>> {
            if (routesCsv.isBlank()) return emptyList()
            return routesCsv.split(',')
                .mapNotNull { raw ->
                    val token = raw.trim()
                    val slash = token.indexOf('/')
                    if (slash <= 0 || slash == token.lastIndex) return@mapNotNull null
                    val addr = token.substring(0, slash).trim()
                    val prefix = token.substring(slash + 1).trim().toIntOrNull() ?: return@mapNotNull null
                    val maxPrefix = if (addr.contains(':')) 128 else 32
                    if (addr.isEmpty() || prefix !in 0..maxPrefix) return@mapNotNull null
                    addr to prefix
                }
        }

        /**
         * Tailscale always adds a ULA IPv6 interface address (`fd7a:...`), which unblocks `AF_INET6`
         * on Android. When an exit node routes all IPv4 (`0.0.0.0/0`) without advertising `::/0`,
         * add `::/0` so public IPv6 traffic enters the TUN instead of leaking out home Wi-Fi.
         */
        internal fun routesWithIpv6LeakGuard(routes: List<Pair<String, Int>>): List<Pair<String, Int>> {
            val hasV4Default = routes.any { (addr, prefix) -> addr == "0.0.0.0" && prefix == 0 }
            val hasV6Default = routes.any { (addr, prefix) -> (addr == "::" || addr == "0::") && prefix == 0 }
            return if (hasV4Default && !hasV6Default) routes + ("::" to 0) else routes
        }

        internal suspend fun ensureServiceRunning(context: Context): Boolean {
            val appCtx = context.applicationContext
            val deferred = synchronized(serviceLock) {
                if (activeService != null) return true
                serviceReadyDeferred ?: CompletableDeferred<TellyportTailscaleVpnService>().also {
                    serviceReadyDeferred = it
                }
            }
            try {
                val intent = Intent(appCtx, TellyportTailscaleVpnService::class.java).apply {
                    action = ACTION_ENSURE_SERVICE
                }
                ContextCompat.startForegroundService(appCtx, intent)
            } catch (ex: Exception) {
                TellyportLog.failure(ex, "tailscaleVpn: Failed to start TellyportTailscaleVpnService")
                synchronized(serviceLock) {
                    if (serviceReadyDeferred === deferred) {
                        serviceReadyDeferred = null
                    }
                }
                return false
            }
            val started = withTimeoutOrNull(SERVICE_START_TIMEOUT_MS) {
                deferred.await()
            }
            if (started == null) {
                synchronized(serviceLock) {
                    if (serviceReadyDeferred === deferred) {
                        serviceReadyDeferred = null
                    }
                }
                return false
            }
            return true
        }

        internal fun stopActiveService() {
            val svc = synchronized(serviceLock) { activeService } ?: return
            svc.stopForegroundCompat()
            svc.stopSelf()
        }

        internal fun openTunFromActiveService(
            ipv4Cidr: String,
            ipv6Cidr: String,
            routesCsv: String,
            dnsServer: String,
            mtu: Int
        ): Int {
            val svc = activeService ?: return -1
            return svc.openTun(ipv4Cidr, ipv6Cidr, routesCsv, dnsServer, mtu)
        }

        internal fun protectSocketFromActiveService(fd: Int): Boolean {
            if (fd < 0) return false
            val svc = activeService ?: return false
            return svc.protect(fd)
        }

        /**
         * Returns `null` if Android VPN consent is already granted, or an [Intent] that must be
         * launched via `ActivityResultLauncher` to prompt the user for VPN permission.
         */
        fun prepareVpnConsentIntent(context: Context): Intent? {
            return try {
                prepare(context.applicationContext)
            } catch (ex: Exception) {
                TellyportLog.failure(ex, "tailscaleVpn: Failed to check Android VpnService.prepare()")
                null
            }
        }

        fun isVpnPermissionGranted(context: Context): Boolean {
            return prepareVpnConsentIntent(context) == null
        }
    }
}
