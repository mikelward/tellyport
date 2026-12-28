package tv.tellyport.vpn

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.mikelward.androidlog.safe
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.log.TellyportLog
import java.net.URISyntaxException

/**
 * Abstraction for dispatching Android broadcasts and launching activities, allowing clean
 * unit testing without requiring a real device.
 */
interface IntentDispatcher {
    fun sendBroadcast(intent: Intent)
    fun startActivity(intent: Intent): Boolean
    fun resolveLaunchIntent(packageName: String): Intent?
    fun isPackageInstalled(packageName: String): Boolean = resolveLaunchIntent(packageName) != null
}

class AndroidIntentDispatcher(
    private val context: Context
) : IntentDispatcher {
    override fun sendBroadcast(intent: Intent) {
        context.sendBroadcast(intent)
    }

    override fun startActivity(intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "vpn: Failed to start activity")
            false
        }
    }

    override fun resolveLaunchIntent(packageName: String): Intent? {
        val pm = context.packageManager
        // Prefer Android TV Leanback launcher intent when present on Google TV Streamer.
        return pm.getLeanbackLaunchIntentForPackage(packageName)
            ?: pm.getLaunchIntentForPackage(packageName)
    }

    override fun isPackageInstalled(packageName: String): Boolean = try {
        context.packageManager.getPackageInfo(packageName, 0)
        true
    } catch (ex: android.content.pm.PackageManager.NameNotFoundException) {
        // Expected when checking whether a mapped app is installed before launching or opening Play Store.
        TellyportLog.event("vpn: Package %s is not installed", com.mikelward.androidlog.safe(packageName))
        false
    }
}

/**
 * Coordinates VPN connect/disconnect broadcasts for Tailscale and SOCKS Wrapper,
 * plus fallback launching of VPN / Shizuku / streaming apps.
 */
class VpnController(
    private val dispatcher: IntentDispatcher
) {
    constructor(context: Context) : this(AndroidIntentDispatcher(context.applicationContext))

    fun buildTailscaleConnectIntent(): Intent {
        return Intent(ACTION_TAILSCALE_CONNECT).apply {
            `package` = TAILSCALE_PACKAGE
            component = ComponentName(TAILSCALE_PACKAGE, TAILSCALE_RECEIVER)
        }
    }

    fun buildTailscaleDisconnectIntent(): Intent {
        return Intent(ACTION_TAILSCALE_DISCONNECT).apply {
            `package` = TAILSCALE_PACKAGE
            component = ComponentName(TAILSCALE_PACKAGE, TAILSCALE_RECEIVER)
        }
    }

    /**
     * Builds the broadcast [Intent] to start a SOCKS Wrapper tunnel profile.
     */
    fun buildSocksWrapperConnectIntent(tunnelName: String?): Intent {
        return Intent(ACTION_SOCKS_WRAPPER_CONNECT).apply {
            `package` = SOCKS_WRAPPER_PACKAGE
            if (!tunnelName.isNullOrBlank()) {
                putExtra(EXTRA_SOCKS_PROFILE_NAME, tunnelName.trim())
            }
        }
    }

    /**
     * Builds the broadcast [Intent] to stop a SOCKS Wrapper tunnel profile.
     */
    fun buildSocksWrapperDisconnectIntent(tunnelName: String?): Intent {
        return Intent(ACTION_SOCKS_WRAPPER_DISCONNECT).apply {
            `package` = SOCKS_WRAPPER_PACKAGE
            if (!tunnelName.isNullOrBlank()) {
                putExtra(EXTRA_SOCKS_PROFILE_NAME, tunnelName.trim())
            }
        }
    }

    fun buildConnectIntent(backend: VpnBackend, tunnelName: String? = null): Intent? {
        return when (backend) {
            VpnBackend.TAILSCALE -> buildTailscaleConnectIntent()
            VpnBackend.SOCKS_WRAPPER -> buildSocksWrapperConnectIntent(tunnelName)
            VpnBackend.TAILSCALE_EMBEDDED, VpnBackend.MULLVAD, VpnBackend.NORDVPN, VpnBackend.WIREGUARD,
            VpnBackend.WG_TUNNEL, VpnBackend.WIFI, VpnBackend.NONE, VpnBackend.UNCONFIGURED -> null
        }
    }

    fun buildDisconnectIntent(backend: VpnBackend, tunnelName: String? = null): Intent? {
        return when (backend) {
            VpnBackend.TAILSCALE -> buildTailscaleDisconnectIntent()
            VpnBackend.SOCKS_WRAPPER -> buildSocksWrapperDisconnectIntent(tunnelName)
            VpnBackend.TAILSCALE_EMBEDDED, VpnBackend.MULLVAD, VpnBackend.NORDVPN, VpnBackend.WIREGUARD,
            VpnBackend.WG_TUNNEL, VpnBackend.WIFI, VpnBackend.NONE, VpnBackend.UNCONFIGURED -> null
        }
    }

    fun connect(profile: RegionalProfile): Intent? {
        val intent = buildConnectIntent(backend = profile.vpnBackend, tunnelName = profile.tunnelName)
        if (intent != null) {
            dispatcher.sendBroadcast(intent)
        }
        return intent
    }

    /**
     * Sends disconnect broadcasts to Tailscale, plus optionally SOCKS Wrapper, so whichever app
     * owns an unattributed `TRANSPORT_VPN` tunnel tears it down cleanly.
     */
    fun disconnectAll(includeSocksWrapper: Boolean = false): List<Intent> {
        val intents = buildList {
            add(buildTailscaleDisconnectIntent())
            if (includeSocksWrapper) {
                add(buildSocksWrapperDisconnectIntent(null))
            }
        }
        intents.forEach { dispatcher.sendBroadcast(it) }
        return intents
    }

    fun openTailscaleApp(): Boolean {
        val intent = dispatcher.resolveLaunchIntent(TAILSCALE_PACKAGE) ?: return false
        return dispatcher.startActivity(intent)
    }

    fun openShizukuApp(): Boolean {
        val intent = dispatcher.resolveLaunchIntent(SHIZUKU_PACKAGE) ?: return false
        return dispatcher.startActivity(intent)
    }

    /**
     * Launches a target streaming app package (preferring TV Leanback launcher when available).
     * When [linkUri] is given, tries that link pinned to [packageName] first and falls back to the
     * app's launcher activity if the link is unreadable or nothing in [packageName] handles it.
     * When [clearTask] is true (e.g., after intercepting and force-stopping an app), sets
     * `FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_CLEAR_TASK` so the app restarts cleanly. A link that
     * [needsFreshStart] gets the same, but its fallback keeps the app's place.
     */
    fun launchApp(packageName: String, clearTask: Boolean = false, linkUri: String? = null): Boolean {
        val trimmed = packageName.trim()
        if (trimmed.isEmpty()) return false
        val flags = if (clearTask) {
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        } else {
            Intent.FLAG_ACTIVITY_NEW_TASK
        }
        if (!linkUri.isNullOrBlank()) {
            val link = linkIntent(linkUri, trimmed)
            if (link != null) {
                if (!clearTask && needsFreshStart(link, trimmed)) {
                    link.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    TellyportLog.event("launcher: Starting %s afresh for a live channel", safe(trimmed))
                }
                if (dispatcher.startActivity(link.addFlags(flags))) {
                    return true
                }
                TellyportLog.event("launcher: Link didn't open in %s; opening its main screen", safe(trimmed))
            }
        }
        val intent = dispatcher.resolveLaunchIntent(trimmed) ?: return false
        intent.addFlags(flags)
        return dispatcher.startActivity(intent)
    }

    fun isAppInstalled(packageName: String): Boolean {
        val trimmed = packageName.trim()
        return trimmed.isNotEmpty() && dispatcher.isPackageInstalled(trimmed)
    }

    fun openPlayStore(packageName: String): Boolean {
        val trimmed = packageName.trim()
        if (trimmed.isEmpty()) return false
        val encoded = android.net.Uri.encode(trimmed)
        val marketIntent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=$encoded"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (dispatcher.startActivity(marketIntent)) return true
        TellyportLog.event("vpn: Play Store market:// intent failed; trying web URL")
        val webIntent = Intent(
            Intent.ACTION_VIEW,
            android.net.Uri.parse("https://play.google.com/store/apps/details?id=$encoded")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return dispatcher.startActivity(webIntent)
    }

    companion object {
        const val TAILSCALE_PACKAGE = "com.tailscale.ipn"
        const val TAILSCALE_RECEIVER = "com.tailscale.ipn.IPNReceiver"
        const val ACTION_TAILSCALE_CONNECT = "com.tailscale.ipn.CONNECT_VPN"
        const val ACTION_TAILSCALE_DISCONNECT = "com.tailscale.ipn.DISCONNECT_VPN"

        const val SOCKS_WRAPPER_PACKAGE = "tv.tellyport.socks"
        const val ACTION_SOCKS_WRAPPER_CONNECT = "tv.tellyport.socks.action.CONNECT"
        const val ACTION_SOCKS_WRAPPER_DISCONNECT = "tv.tellyport.socks.action.DISCONNECT"
        const val EXTRA_SOCKS_PROFILE_NAME = "profile_name"

        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

        private const val CHANNEL_4_PACKAGE = "com.channel4.ondemand"

        /**
         * Whether [link] is one of Channel 4's live channels (`channel4.com/now/…`), which are
         * reported to show a grey screen when its app is already open:
         * https://community.getchannels.com/t/freeview-deeplink-uk/40586?page=2
         */
        private fun needsFreshStart(link: Intent, packageName: String): Boolean =
            packageName == CHANNEL_4_PACKAGE &&
                link.data?.host == "www.channel4.com" &&
                link.data?.pathSegments?.firstOrNull() == "now"

        /**
         * Parses [linkUri] into an intent pinned strictly to [packageName], stripping selector,
         * clipData, flags, and any mismatched component so a launcher-supplied URI can never open
         * another app or borrow Tellyport's permissions. Returns null if unreadable.
         */
        fun linkIntent(linkUri: String, packageName: String): Intent? = try {
            Intent.parseUri(linkUri, Intent.URI_INTENT_SCHEME or Intent.URI_ANDROID_APP_SCHEME).apply {
                selector = null
                if (component?.packageName != packageName) component = null
                setPackage(packageName)
                flags = 0
                clipData = null
                // Intent.parseUri adds CATEGORY_BROWSABLE to intent: URIs, which prevents
                // data-less search intents from matching apps that only declare CATEGORY_DEFAULT.
                if (data == null && (action == Intent.ACTION_SEARCH || action == "android.search.action.GLOBAL_SEARCH")) {
                    removeCategory(Intent.CATEGORY_BROWSABLE)
                }
            }
        } catch (e: URISyntaxException) {
            TellyportLog.failure(e, "launcher: Unreadable link URI")
            null
        }
    }
}
