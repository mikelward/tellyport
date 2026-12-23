package tv.tellyport.vpn

import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import com.mikelward.androidlog.safe
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tv.tellyport.log.TellyportLog
import tv.tellyport.phone.AndroidPhoneEntryPlatform
import tv.tellyport.phone.wifiDisplayName
import tv.tellyport.shizuku.ShizukuForceStopper

/** The device's Wi-Fi right now. [name] is null when not on Wi-Fi, or when it can't be read. */
data class WifiState(
    val name: String? = null,
    val networkHandle: Long? = null,
    /** Whether apps' traffic goes over this Wi-Fi, rather than a cable, mobile data or a VPN. */
    val isDefault: Boolean = false,
    /** Whether Android has reached the internet over this Wi-Fi: not so before a sign-in page. */
    val hasInternet: Boolean = false,
    /** Whether apps' traffic goes over a network cable. */
    val usesCable: Boolean = false
) {
    /** Whether the device is connected to the network called [network]. */
    fun isNetwork(network: String): Boolean = name != null && name.trim() == network.trim()

    /** Whether apps reach the internet over the network called [network]. */
    fun isOnlineOver(network: String): Boolean = isNetwork(network) && isDefault && hasInternet
}

/** Reads and changes the Wi-Fi network the device is on. */
interface WifiSwitcher {
    suspend fun state(): WifiState

    /** Names of the networks saved on the device; null when Tellyport can't see them (no Shizuku). */
    suspend fun savedNetworks(): List<String>?

    /**
     * Asks Android to join the saved network called [network]. False when Tellyport can't: without
     * Shizuku, or when the network isn't saved. The user then has to pick it.
     */
    suspend fun join(network: String): Boolean

    /** Opens Android's Wi-Fi list. */
    fun openWifiList(): Boolean
}

/** A network in `cmd wifi list-networks`. */
internal data class SavedWifi(val id: Int, val name: String)

/**
 * Reads `cmd wifi list-networks`: an id padded to 12 columns, a space, the name padded to 32,
 * then the security type, which never has a space. The name itself can.
 */
internal fun parseSavedNetworks(output: String): List<SavedWifi> = output.lineSequence().mapNotNull { line ->
    val id = line.substringBefore(' ').toIntOrNull() ?: return@mapNotNull null
    if (line.length <= NAME_COLUMN) return@mapNotNull null
    val name = line.substring(NAME_COLUMN).trimEnd().substringBeforeLast(' ', "").trim()
    if (name.isEmpty()) null else SavedWifi(id, name)
}.toList()

private const val NAME_COLUMN = 13

/** The connected network's name in `cmd wifi status`, or null. */
internal fun parseConnectedNetwork(output: String): String? = output.lineSequence()
    .firstOrNull { it.startsWith(CONNECTED_TO) }
    ?.let { wifiDisplayName(it.removePrefix(CONNECTED_TO).trim()) }

private const val CONNECTED_TO = "Wifi is connected to "

/**
 * [WifiSwitcher] on a real device. Android lets no ordinary app change the network, so joining
 * goes through Shizuku. Names are never logged.
 */
class AndroidWifiSwitcher(
    private val context: Context,
    private val shizuku: ShizukuForceStopper,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : WifiSwitcher {
    private val names = AndroidPhoneEntryPlatform(context)

    override suspend fun state(): WifiState = withContext(ioDispatcher) {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return@withContext WifiState()
        try {
            val active = connectivity.activeNetwork
            val usesCable = active != null &&
                connectivity.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
            @Suppress("DEPRECATION") // The only way to see the Wi-Fi while something else carries the traffic.
            val wifi: Network = connectivity.allNetworks.firstOrNull { network ->
                val caps = connectivity.getNetworkCapabilities(network)
                caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            } ?: return@withContext WifiState(usesCable = usesCable)
            WifiState(
                // Android hides the name from an app that isn't in front; Shizuku's shell still sees it.
                name = names.wifiName() ?: shizuku.withShell { it.wifiStatus() }?.let(::parseConnectedNetwork),
                networkHandle = wifi.networkHandle,
                isDefault = wifi == active,
                hasInternet = connectivity.getNetworkCapabilities(wifi)
                    ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
                usesCable = usesCable
            )
        } catch (ex: SecurityException) {
            TellyportLog.failure(ex, "wifi: Couldn't read the network")
            WifiState()
        }
    }

    override suspend fun savedNetworks(): List<String>? = withContext(ioDispatcher) {
        shizuku.withShell { it.listWifiNetworks() }
            ?.let { output -> parseSavedNetworks(output).map { it.name }.distinct().sorted() }
    }

    override suspend fun join(network: String): Boolean = withContext(ioDispatcher) {
        val output = shizuku.withShell { it.listWifiNetworks() }
        if (output == null) {
            TellyportLog.event("wifi: Can't switch without Shizuku")
            return@withContext false
        }
        // One name can be saved more than once, for different kinds of security.
        val matches = parseSavedNetworks(output).filter { it.name == network.trim() }
        val joined = matches.any { saved -> shizuku.withShell { it.joinWifiNetwork(saved.id) } == true }
        TellyportLog.event("wifi: Join asked; saved %d, accepted %s", matches.size, joined)
        joined
    }

    override fun openWifiList(): Boolean {
        val isTv = context.getSystemService(UiModeManager::class.java)?.currentModeType ==
            Configuration.UI_MODE_TYPE_TELEVISION
        // Phones have a small Wi-Fi sheet that opens over Tellyport.
        val actions = listOfNotNull(
            Settings.Panel.ACTION_WIFI.takeIf { !isTv && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q },
            Settings.ACTION_WIFI_SETTINGS
        )
        return actions.any { action ->
            try {
                context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } catch (ex: RuntimeException) {
                TellyportLog.event("wifi: Couldn't open %s: %s", safe(action), safe(ex.javaClass.simpleName))
                false
            }
        }
    }
}
