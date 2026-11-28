package tv.tellyport.vpn

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import tv.tellyport.TellyportApplication

/**
 * Android [VpnService] host for Tellyport's built-in multi-exit-node Tailscale client
 * ([tv.tellyport.data.VpnBackend.TAILSCALE_EMBEDDED]).
 */
class TellyportTailscaleVpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = applicationContext as? TellyportApplication ?: return START_NOT_STICKY
        val backend = app.embeddedTailscaleBackend

        when (intent?.action) {
            ACTION_STOP -> {
                serviceScope.launch {
                    backend.stop()
                    stopSelf()
                }
                return START_NOT_STICKY
            }

            ACTION_SWITCH_EXIT_NODE -> {
                val exitNode = intent.getStringExtra(EXTRA_EXIT_NODE)
                serviceScope.launch {
                    backend.selectExitNode(exitNode)
                }
                return START_STICKY
            }

            ACTION_START -> {
                val authKey = intent.getStringExtra(EXTRA_AUTH_KEY)
                val exitNode = intent.getStringExtra(EXTRA_EXIT_NODE)
                serviceScope.launch {
                    val started = backend.startAndLogin(authKey)
                    if (started && !exitNode.isNullOrBlank()) {
                        backend.selectExitNode(exitNode)
                    } else if (!started) {
                        stopSelf()
                    }
                }
                return START_STICKY
            }

            else -> {
                Log.d(TAG, "Ignoring unrecognized VPN service action")
                stopSelf()
                return START_NOT_STICKY
            }
        }
    }

    override fun onRevoke() {
        Log.w(TAG, "Android revoked Tellyport VPN permission; stopping embedded Tailscale")
        val app = applicationContext as? TellyportApplication
        serviceScope.launch {
            app?.embeddedTailscaleBackend?.stop()
            stopSelf()
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "TellyportTailscaleVpn"
        const val ACTION_START = "tv.tellyport.vpn.action.START_EMBEDDED_TAILSCALE"
        const val ACTION_SWITCH_EXIT_NODE = "tv.tellyport.vpn.action.SWITCH_EXIT_NODE"
        const val ACTION_STOP = "tv.tellyport.vpn.action.STOP_EMBEDDED_TAILSCALE"
        const val EXTRA_EXIT_NODE = "extra_exit_node"
        const val EXTRA_AUTH_KEY = "extra_auth_key"

        /**
         * Returns `null` if Android VPN consent is already granted, or an [Intent] that must be
         * launched via `ActivityResultLauncher` to prompt the user for VPN permission.
         */
        fun prepareVpnConsentIntent(context: Context): Intent? {
            return try {
                prepare(context.applicationContext)
            } catch (ex: Exception) {
                Log.w(TAG, "Failed to check Android VpnService.prepare()", ex)
                null
            }
        }

        fun isVpnPermissionGranted(context: Context): Boolean {
            return prepareVpnConsentIntent(context) == null
        }
    }
}
