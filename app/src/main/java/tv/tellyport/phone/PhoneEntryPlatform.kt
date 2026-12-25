package tv.tellyport.phone

import tv.tellyport.log.TellyportLog
import com.mikelward.androidlog.safe
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.provider.OpenableColumns
import androidx.annotation.WorkerThread
import tv.tellyport.data.ProfileBackupException
import java.io.ByteArrayOutputStream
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

/** What the phone page needs from Android, kept behind an interface for tests. */
interface PhoneEntryPlatform {
    @WorkerThread
    fun lanAddress(): Inet4Address?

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
}

/**
 * Reads user-selected local `.conf` or `.zip` URIs while enforcing strict file count, per-file,
 * and aggregate memory caps so large multi-file selections never exhaust heap. Never logs file
 * names or contents.
 */
@WorkerThread
fun readUploadedConfigFiles(context: Context, uris: List<Uri>): List<UploadedConfigFile> {
    val resolver = context.contentResolver
    return PhoneSubmission.readBoundedUploadStreams(
        fileCount = uris.size,
        log = AndroidPhoneEntryLog
    ) { index ->
        val uri = uris[index]
        val displayName = queryDisplayName(context, uri)
        val stream = try {
            resolver.openInputStream(uri)
        } catch (ex: SecurityException) {
            TellyportLog.failure(ex, "config upload: permission denied opening selected file")
            throw PhoneSubmissionException("Couldn't read $displayName.")
        } catch (ex: IOException) {
            TellyportLog.failure(ex, "config upload: I/O error opening selected file")
            throw PhoneSubmissionException("Couldn't read $displayName.")
        }
        if (stream == null) {
            displayName to null
        } else {
            val guarded = object : java.io.FilterInputStream(stream) {
                override fun read(): Int = try {
                    super.read()
                } catch (ex: SecurityException) {
                    TellyportLog.failure(ex, "config upload: permission denied reading selected file")
                    throw PhoneSubmissionException("Couldn't read $displayName.")
                } catch (ex: IOException) {
                    TellyportLog.failure(ex, "config upload: I/O error reading selected file")
                    throw PhoneSubmissionException("Couldn't read $displayName.")
                }

                override fun read(b: ByteArray, off: Int, len: Int): Int = try {
                    super.read(b, off, len)
                } catch (ex: SecurityException) {
                    TellyportLog.failure(ex, "config upload: permission denied reading selected file")
                    throw PhoneSubmissionException("Couldn't read $displayName.")
                } catch (ex: IOException) {
                    TellyportLog.failure(ex, "config upload: I/O error reading selected file")
                    throw PhoneSubmissionException("Couldn't read $displayName.")
                }
            }
            displayName to guarded
        }
    }
}

private fun queryDisplayName(context: Context, uri: Uri): String {
    val queried = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx)?.trim()?.ifEmpty { null } else null
        }
    } catch (ex: SecurityException) {
        TellyportLog.failure(ex, "config upload: couldn't query display name")
        null
    } catch (ex: IllegalArgumentException) {
        TellyportLog.failure(ex, "config upload: invalid URI for display name query")
        null
    }
    return queried
        ?: uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')?.trim()?.ifEmpty { null }
        ?: "config.conf"
}

const val MAX_BACKUP_FILE_BYTES = 1024 * 1024

/** Writes a profile backup JSON payload to a user-selected document URI. Never logs URI or contents. */
@WorkerThread
fun writeProfileBackupFile(context: Context, uri: Uri, json: String) {
    val resolver = context.contentResolver
    val output = try {
        resolver.openOutputStream(uri, "wt")
    } catch (ex: IllegalArgumentException) {
        TellyportLog.failure(ex, "backup export: provider rejected wt mode, retrying default")
        resolver.openOutputStream(uri)
    } ?: throw IOException("Couldn't open backup destination.")
    output.use { stream ->
        stream.write(json.toByteArray(Charsets.UTF_8))
        stream.flush()
    }
}

/**
 * Reads a user-selected profile backup JSON document while enforcing [maxBytes] so large files
 * cannot exhaust heap. Never logs URI, filename, or contents.
 */
@WorkerThread
fun readProfileBackupFile(
    context: Context,
    uri: Uri,
    maxBytes: Int = MAX_BACKUP_FILE_BYTES
): String {
    val stream = context.contentResolver.openInputStream(uri)
        ?: throw IOException("Couldn't open backup file.")
    stream.use { input ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw ProfileBackupException("Backup file is too large.")
            }
            out.write(buf, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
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
