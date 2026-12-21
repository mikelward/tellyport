package tv.tellyport.phone

import tv.tellyport.log.TellyportLog
import com.mikelward.androidlog.safe
import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.WorkerThread
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress

/** One network the TV is on, as far as choosing an address for the phone page goes. */
data class LanCandidate(
    val isHomeNetwork: Boolean,
    val isVpn: Boolean,
    val addresses: List<InetAddress>
)

/**
 * The address a phone on the same Wi-Fi can reach: a private IPv4 address on Wi-Fi or Ethernet,
 * never the VPN's.
 */
fun pickLanAddress(candidates: List<LanCandidate>): Inet4Address? = candidates
    .asSequence()
    .filter { it.isHomeNetwork && !it.isVpn }
    .flatMap { it.addresses.asSequence() }
    .filterIsInstance<Inet4Address>()
    .firstOrNull { it.isSiteLocalAddress }

/**
 * The Wi-Fi name to show, from Android's raw SSID: the quotes Android adds removed, and nothing
 * when Android hides it (no location permission, or location off) or the TV isn't on Wi-Fi.
 */
fun wifiDisplayName(rawSsid: String?): String? {
    if (rawSsid == null || rawSsid == UNKNOWN_SSID) return null
    val name = if (rawSsid.length >= 2 && rawSsid.startsWith('"') && rawSsid.endsWith('"')) {
        rawSsid.substring(1, rawSsid.length - 1)
    } else {
        // Not valid UTF-8, so Android gives hex digits: not something a person would recognize.
        return null
    }
    return name.takeIf { it.isNotBlank() }
}

private const val UNKNOWN_SSID = "<unknown ssid>"

/** Result of saving a WireGuard config where WG Tunnel can import it. */
enum class ConfigSaveResult { SAVED, UNSUPPORTED, FAILED }

/** What the phone page needs from Android, kept behind an interface for tests. */
interface PhoneEntryPlatform {
    @WorkerThread
    fun lanAddress(): Inet4Address?

    @WorkerThread
    fun saveWireGuardConfig(file: WireGuardConfigFile): ConfigSaveResult

    /** The name of the Wi-Fi network the TV is on, or null if it isn't on one or can't tell. */
    @WorkerThread
    fun wifiName(): String? = null
}

class AndroidPhoneEntryPlatform(private val context: Context) : PhoneEntryPlatform {

    @WorkerThread
    override fun lanAddress(): Inet4Address? {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val candidates = try {
            @Suppress("DEPRECATION") // allNetworks is the only way to see Wi-Fi while a VPN is up.
            connectivity.allNetworks.mapNotNull { network ->
                val caps = connectivity.getNetworkCapabilities(network) ?: return@mapNotNull null
                val link = connectivity.getLinkProperties(network) ?: return@mapNotNull null
                LanCandidate(
                    isHomeNetwork = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
                    isVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
                    addresses = link.linkAddresses.map { it.address }
                )
            }
        } catch (ex: SecurityException) {
            TellyportLog.failure(ex, "phone: Couldn't read network addresses")
            return null
        }
        return pickLanAddress(candidates)
    }

    @WorkerThread
    override fun wifiName(): String? {
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java) ?: return null
        return try {
            // Deprecated for apps that need more than the SSID; still returns it when the app
            // holds location permission, which mock locations already need.
            @Suppress("DEPRECATION")
            wifiDisplayName(wifi.connectionInfo?.ssid)
        } catch (ex: SecurityException) {
            // Without the permission the card falls back to "the same Wi-Fi".
            TellyportLog.event("phone: Wi-Fi name unavailable: %s", safe(ex.javaClass.simpleName))
            null
        }
    }

    @WorkerThread
    override fun saveWireGuardConfig(file: WireGuardConfigFile): ConfigSaveResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return ConfigSaveResult.UNSUPPORTED
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.fileName)
            // octet-stream keeps the .conf name; text/plain would get .txt appended.
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        } catch (ex: IllegalArgumentException) {
            TellyportLog.failure(ex, "phone: Couldn't create a Downloads entry")
            null
        } ?: return ConfigSaveResult.FAILED
        return try {
            resolver.openOutputStream(uri)?.use { it.write(file.text.toByteArray(Charsets.UTF_8)) }
                ?: throw IOException("No output stream")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            ConfigSaveResult.SAVED
        } catch (ex: IOException) {
            TellyportLog.failure(ex, "phone: Couldn't write a WireGuard config to Downloads")
            // Remove the half-written entry so Downloads doesn't show an empty file.
            resolver.delete(uri, null, null)
            ConfigSaveResult.FAILED
        }
    }
}

/**
 * Sends the server's log lines to the debug log. Each message is built by the server from fixed
 * text, a port, a stop reason or an exception's type, never a request's contents, so it is safe
 * to keep in a bug report.
 */
object AndroidPhoneEntryLog : PhoneEntryLog {
    override fun info(message: String) {
        TellyportLog.info("phone: %s", safe(message))
    }

    override fun warn(message: String) {
        TellyportLog.warning("phone: %s", safe(message))
    }
}
