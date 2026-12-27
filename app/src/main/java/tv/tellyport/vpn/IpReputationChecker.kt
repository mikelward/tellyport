package tv.tellyport.vpn

import com.mikelward.androidlog.safe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tv.tellyport.data.IpReputationDetails
import tv.tellyport.data.IpReputationSource
import tv.tellyport.data.IpSignalLevel
import tv.tellyport.log.TellyportLog
import java.io.File
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URL

/** Local IP classification result: abuse reputation, streaming friendliness, and breakdown details. */
data class IpReputation(
    val reputation: IpSignalLevel? = null,
    val streaming: IpSignalLevel? = null,
    val details: IpReputationDetails? = null
) {
    /**
     * The two together, for a connection with an IPv4 and an IPv6 address: apps can use either, so
     * the worse one counts. Reputation is the IPv4 one's, as there's no list for IPv6. Streaming is
     * only green when both are known to be.
     */
    fun worseOf(other: IpReputation): IpReputation {
        val streams = listOfNotNull(streaming, other.streaming)
        return IpReputation(
            reputation = listOfNotNull(reputation, other.reputation).maxOrNull(),
            streaming = streams.maxOrNull()?.takeIf { streams.size == 2 || it != IpSignalLevel.GREEN },
            details = details ?: other.details
        )
    }
}

/** Classifies a public IP address locally against cached open-source IP lists. */
interface IpReputationLookup {
    /** [asn] is the number of the network [ip] is on, if known. */
    suspend fun classify(ip: String, asn: Long? = null): IpReputation

    /** Optional background warm-up so lists are already cached before the first VPN switch. */
    suspend fun warmUp() {}
}

/**
 * Classifies exit IPs locally against daily-updated open-source lists cached on disk for 24 hours:
 * - Reputation: `stamparm/ipsum` (Unlicense / public domain) — level 2 = YELLOW, level 3+ = RED,
 *   unlisted IPv4 = GREEN. IPv6 reputation is left null because `ipsum` is IPv4-only.
 * - Streaming: `X4BNet/lists_vpn` (MIT; upstream IPLocate CC BY-SA 4.0) — `output/vpn/` = RED,
 *   `output/datacenter/` = YELLOW. The lists miss some hosts, so an unlisted address is only GREEN
 *   on a home or mobile provider's network ([HomeNetworks]), YELLOW on any other, and null when its
 *   network isn't known.
 *
 * When [backgroundScope] is provided (production), [classify] never blocks on network downloads:
 * it reads from memory/disk immediately and triggers a parallel background refresh whenever any
 * list is missing or older than [cacheTtlMs] (throttled by [retryCooldownMs]).
 *
 * The user's exit IP is never sent to any external service; only static list files are fetched from
 * `raw.githubusercontent.com`. Fails open (returns null signals) when required lists are missing.
 */
class CachedIpReputationLookup(
    private val cacheDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val backgroundScope: CoroutineScope? = null,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
    private val retryCooldownMs: Long = DEFAULT_RETRY_COOLDOWN_MS,
    /** Whether a network number is a home or mobile provider's; null when that isn't known. */
    private val isHomeNetwork: (Long) -> Boolean? = HomeNetworks::contains,
    private val fetcher: (String) -> String? = { url -> fetchText(url, timeoutMs) }
) : IpReputationLookup {

    private val diskLoadMutex = Mutex()
    private val refreshMutex = Mutex()
    @Volatile
    private var diskLoaded = false
    @Volatile
    private var snapshot: LoadedLists? = null
    private var lastAttemptMs: Long = 0L

    override suspend fun classify(ip: String, asn: Long?): IpReputation {
        val trimmed = ip.trim()
        if (trimmed.isEmpty()) return IpReputation()
        val lists = getOrTriggerRefresh() ?: return IpReputation()
        val homeNetwork = asn?.let(isHomeNetwork)
        return lists.classify(trimmed, homeNetwork) {
            when (homeNetwork) {
                true -> IpSignalLevel.GREEN
                false -> IpSignalLevel.YELLOW
                null -> null
            }
        }
    }

    override suspend fun warmUp() {
        refreshIfNeeded()
    }

    private suspend fun ensureDiskLoaded(now: Long): LoadedLists? {
        snapshot?.let { return it }
        if (diskLoaded) return snapshot
        return withContext(ioDispatcher) {
            diskLoadMutex.withLock {
                snapshot?.let { return@withLock it }
                if (!diskLoaded) {
                    val disk = loadFromDisk(now)
                    if (disk != null) snapshot = disk
                    diskLoaded = true
                }
                snapshot
            }
        }
    }

    private suspend fun getOrTriggerRefresh(): LoadedLists? {
        val scope = backgroundScope
        if (scope == null) {
            return refreshIfNeeded()
        }
        val now = nowMs()
        val current = ensureDiskLoaded(now)
        if (current == null || !current.isCompletelyFresh(now, cacheTtlMs)) {
            scope.launch(ioDispatcher) {
                refreshIfNeeded()
            }
        }
        return current
    }

    internal suspend fun refreshIfNeeded(): LoadedLists? = withContext(ioDispatcher) {
        val current = snapshot
        val now = nowMs()
        if (current != null && current.isCompletelyFresh(now, cacheTtlMs)) {
            return@withContext current
        }
        val disk = ensureDiskLoaded(now)
        if (disk != null && disk.isCompletelyFresh(now, cacheTtlMs)) {
            return@withContext disk
        }
        refreshMutex.withLock {
            val lockedCurrent = snapshot
            val lockedNow = nowMs()
            if (lockedCurrent != null && lockedCurrent.isCompletelyFresh(lockedNow, cacheTtlMs)) {
                return@withLock lockedCurrent
            }
            if (lastAttemptMs > 0L && lockedNow - lastAttemptMs < retryCooldownMs) {
                return@withLock snapshot
            }
            lastAttemptMs = lockedNow
            val refreshed = refreshAll(lockedNow)
            if (refreshed != null) {
                snapshot = refreshed
            }
            snapshot
        }
    }

    private fun loadFromDisk(now: Long): LoadedLists? {
        if (!cacheDir.exists()) return null
        val entries = ListSpec.entries.associateWith { spec ->
            readCachedEntry(File(cacheDir, spec.fileName), spec)
        }
        if (entries.values.all { it == null }) return null
        return buildLoadedLists(entries, now)
    }

    private suspend fun refreshAll(now: Long): LoadedLists? {
        if (!cacheDir.exists() && !cacheDir.mkdirs()) {
            TellyportLog.warning("reputation: Couldn't create cache directory")
        }
        val fetchedEntries = coroutineScope {
            ListSpec.entries.map { spec ->
                async(ioDispatcher) {
                    spec to refreshOne(spec, now)
                }
            }.awaitAll().toMap()
        }
        if (fetchedEntries.values.all { it == null }) return null
        return buildLoadedLists(fetchedEntries, now)
    }

    private fun refreshOne(spec: ListSpec, now: Long): ParsedEntry? {
        val file = File(cacheDir, spec.fileName)
        val cached = readCachedEntry(file, spec)
        if (cached != null && now - cached.mtimeMs < cacheTtlMs) {
            return cached
        }
        val downloaded = try {
            fetcher(spec.url)
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "reputation: Couldn't fetch list %s", safe(spec.label))
            null
        }
        if (downloaded != null) {
            val parsed = parseSpec(spec, downloaded)
            if (parsed != null) {
                writeAtomically(file, downloaded, now)
                return ParsedEntry(parsed, now)
            }
            TellyportLog.warning("reputation: Ignoring empty or unparseable list %s", safe(spec.label))
        }
        return cached
    }

    private fun readCachedEntry(file: File, spec: ListSpec): ParsedEntry? {
        if (!file.isFile || file.length() <= 0L) return null
        val text = try {
            file.readText(Charsets.UTF_8)
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "reputation: Couldn't read cached list %s", safe(spec.label))
            return null
        }
        val parsed = parseSpec(spec, text) ?: return null
        return ParsedEntry(parsed, file.lastModified())
    }

    private fun writeAtomically(target: File, content: String, mtimeMs: Long) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            tmp.writeText(content, Charsets.UTF_8)
            tmp.setLastModified(mtimeMs)
            if (!tmp.renameTo(target)) {
                target.writeText(content, Charsets.UTF_8)
                target.setLastModified(mtimeMs)
                tmp.delete()
            }
        } catch (ex: Exception) {
            TellyportLog.failure(ex, "reputation: Couldn't write cache file")
            tmp.delete()
        }
    }

    private data class ParsedEntry(val data: Any, val mtimeMs: Long)

    private fun parseSpec(spec: ListSpec, text: String): Any? = when (spec) {
        ListSpec.IPSUM_L2, ListSpec.IPSUM_L3 -> Ipv4Set.parse(text).takeUnless { it.isEmpty }
        ListSpec.VPN_V4, ListSpec.DATACENTER_V4 -> Ipv4CidrTable.parse(text).takeUnless { it.isEmpty }
        ListSpec.VPN_V6, ListSpec.DATACENTER_V6 -> Ipv6CidrTable.parse(text).takeUnless { it.isEmpty }
    }

    private fun buildLoadedLists(entries: Map<ListSpec, ParsedEntry?>, now: Long): LoadedLists {
        val allPresent = ListSpec.entries.all { entries[it] != null }
        val oldestMtime = if (allPresent) {
            entries.values.filterNotNull().minOfOrNull { it.mtimeMs } ?: 0L
        } else {
            0L
        }
        return LoadedLists(
            allPresent = allPresent,
            oldestFreshAtMs = oldestMtime.coerceAtMost(now),
            ipsumL2 = entries[ListSpec.IPSUM_L2]?.data as? Ipv4Set,
            ipsumL3 = entries[ListSpec.IPSUM_L3]?.data as? Ipv4Set,
            vpnV4 = entries[ListSpec.VPN_V4]?.data as? Ipv4CidrTable,
            datacenterV4 = entries[ListSpec.DATACENTER_V4]?.data as? Ipv4CidrTable,
            vpnV6 = entries[ListSpec.VPN_V6]?.data as? Ipv6CidrTable,
            datacenterV6 = entries[ListSpec.DATACENTER_V6]?.data as? Ipv6CidrTable
        )
    }

    internal enum class ListSpec(val fileName: String, val label: String, val url: String) {
        IPSUM_L2("ipsum_l2.txt", "ipsum-l2", IPSUM_LEVEL2_URL),
        IPSUM_L3("ipsum_l3.txt", "ipsum-l3", IPSUM_LEVEL3_URL),
        VPN_V4("vpn_v4.txt", "vpn-v4", X4BNET_VPN_V4_URL),
        DATACENTER_V4("datacenter_v4.txt", "datacenter-v4", X4BNET_DATACENTER_V4_URL),
        VPN_V6("vpn_v6.txt", "vpn-v6", X4BNET_VPN_V6_URL),
        DATACENTER_V6("datacenter_v6.txt", "datacenter-v6", X4BNET_DATACENTER_V6_URL)
    }

    internal class LoadedLists(
        private val allPresent: Boolean,
        private val oldestFreshAtMs: Long,
        private val ipsumL2: Ipv4Set?,
        private val ipsumL3: Ipv4Set?,
        private val vpnV4: Ipv4CidrTable?,
        private val datacenterV4: Ipv4CidrTable?,
        private val vpnV6: Ipv6CidrTable?,
        private val datacenterV6: Ipv6CidrTable?
    ) {
        fun isCompletelyFresh(now: Long, ttlMs: Long): Boolean =
            allPresent && oldestFreshAtMs > 0L && (now - oldestFreshAtMs < ttlMs)

        /** [unlisted] is the streaming signal for an address on none of the lists. */
        fun classify(
            ip: String,
            homeNetwork: Boolean? = null,
            unlisted: () -> IpSignalLevel?
        ): IpReputation {
            val v4 = parseIpv4(ip)
            if (v4 != null) {
                // Only report YELLOW or GREEN when the higher-severity list is also loaded, so a
                // partial download never downgrades RED to YELLOW or falsely reports GREEN.
                val ipsumLevel = when {
                    ipsumL3 != null && ipsumL3.contains(v4) -> 3
                    ipsumL2 != null && ipsumL3 != null && ipsumL2.contains(v4) -> 2
                    ipsumL2 != null && ipsumL3 != null -> 0
                    else -> null
                }
                val reputation = when (ipsumLevel) {
                    3 -> IpSignalLevel.RED
                    2 -> IpSignalLevel.YELLOW
                    0 -> IpSignalLevel.GREEN
                    else -> null
                }
                val localListMatch = when {
                    vpnV4 != null && vpnV4.contains(v4) -> "vpn"
                    datacenterV4 != null && vpnV4 != null && datacenterV4.contains(v4) -> "datacenter"
                    vpnV4 != null && datacenterV4 != null -> "none"
                    else -> null
                }
                val streaming = when (localListMatch) {
                    "vpn" -> IpSignalLevel.RED
                    "datacenter" -> IpSignalLevel.YELLOW
                    "none" -> unlisted()
                    else -> null
                }
                val details = if (reputation != null || streaming != null) {
                    IpReputationDetails(
                        source = IpReputationSource.LOCAL_LISTS,
                        ipsumLevel = ipsumLevel,
                        localListMatch = localListMatch,
                        isHomeNetwork = homeNetwork
                    )
                } else {
                    null
                }
                return IpReputation(reputation = reputation, streaming = streaming, details = details)
            }
            val v6 = parseIpv6(ip)
            if (v6 != null) {
                val localListMatch = when {
                    vpnV6 != null && vpnV6.contains(v6.first, v6.second) -> "vpn"
                    datacenterV6 != null && vpnV6 != null && datacenterV6.contains(v6.first, v6.second) -> "datacenter"
                    vpnV6 != null && datacenterV6 != null -> "none"
                    else -> null
                }
                val streaming = when (localListMatch) {
                    "vpn" -> IpSignalLevel.RED
                    "datacenter" -> IpSignalLevel.YELLOW
                    "none" -> unlisted()
                    else -> null
                }
                val details = if (streaming != null) {
                    IpReputationDetails(
                        source = IpReputationSource.LOCAL_LISTS,
                        localListMatch = localListMatch,
                        isHomeNetwork = homeNetwork
                    )
                } else {
                    null
                }
                // stamparm/ipsum is IPv4-only; leave IPv6 reputation null rather than claiming green.
                return IpReputation(reputation = null, streaming = streaming, details = details)
            }
            return IpReputation()
        }
    }

    companion object {
        const val IPSUM_LEVEL2_URL = "https://raw.githubusercontent.com/stamparm/ipsum/master/levels/2.txt"
        const val IPSUM_LEVEL3_URL = "https://raw.githubusercontent.com/stamparm/ipsum/master/levels/3.txt"
        const val X4BNET_VPN_V4_URL = "https://raw.githubusercontent.com/X4BNet/lists_vpn/main/output/vpn/ipv4.txt"
        const val X4BNET_DATACENTER_V4_URL = "https://raw.githubusercontent.com/X4BNet/lists_vpn/main/output/datacenter/ipv4.txt"
        const val X4BNET_VPN_V6_URL = "https://raw.githubusercontent.com/X4BNet/lists_vpn/main/output/vpn/ipv6.txt"
        const val X4BNET_DATACENTER_V6_URL = "https://raw.githubusercontent.com/X4BNet/lists_vpn/main/output/datacenter/ipv6.txt"

        const val DEFAULT_TIMEOUT_MS = 5_000
        const val DEFAULT_CACHE_TTL_MS = 24L * 60 * 60 * 1000
        const val DEFAULT_RETRY_COOLDOWN_MS = 15L * 60 * 1000

        private fun fetchText(urlString: String, timeoutMs: Int): String? {
            var connection: HttpURLConnection? = null
            return try {
                connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    instanceFollowRedirects = true
                }
                val code = connection.responseCode
                if (code !in 200..299) {
                    TellyportLog.warning("reputation: List fetch returned HTTP %s", safe(code))
                    return null
                }
                connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } catch (ex: Exception) {
                TellyportLog.failure(ex, "reputation: List fetch failed")
                null
            } finally {
                connection?.disconnect()
            }
        }
    }
}

/** Compact sorted unsigned IPv4 address set backed by a single LongArray for fast binary search. */
internal class Ipv4Set private constructor(private val sorted: LongArray) {
    val isEmpty: Boolean get() = sorted.isEmpty()

    fun contains(ipv4Unsigned: Long): Boolean = sorted.binarySearch(ipv4Unsigned) >= 0

    companion object {
        fun parse(text: String): Ipv4Set {
            val list = ArrayList<Long>(1024)
            text.lineSequence().forEach { raw ->
                val line = raw.substringBefore('#').trim()
                if (line.isEmpty()) return@forEach
                val token = line.substringBefore('\t').substringBefore(' ').substringBefore('/')
                parseIpv4(token)?.let { list.add(it) }
            }
            val arr = LongArray(list.size) { list[it] }
            arr.sort()
            return Ipv4Set(arr)
        }
    }
}

/** Merged, sorted IPv4 CIDR intervals supporting O(log N) membership tests. */
internal class Ipv4CidrTable private constructor(
    private val starts: LongArray,
    private val ends: LongArray
) {
    val isEmpty: Boolean get() = starts.isEmpty()

    fun contains(ipv4Unsigned: Long): Boolean {
        if (starts.isEmpty()) return false
        var lo = 0
        var hi = starts.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val s = starts[mid]
            if (ipv4Unsigned < s) {
                hi = mid - 1
            } else if (ipv4Unsigned > ends[mid]) {
                lo = mid + 1
            } else {
                return true
            }
        }
        return false
    }

    companion object {
        fun parse(text: String): Ipv4CidrTable {
            val ranges = ArrayList<Pair<Long, Long>>(2048)
            text.lineSequence().forEach { raw ->
                val line = raw.substringBefore('#').trim()
                if (line.isEmpty()) return@forEach
                val slash = line.indexOf('/')
                val ipPart = if (slash >= 0) line.substring(0, slash) else line
                val prefix = if (slash >= 0) line.substring(slash + 1).toIntOrNull() else 32
                val ip = parseIpv4(ipPart) ?: return@forEach
                if (prefix == null || prefix !in 0..32) return@forEach
                val mask = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
                val start = ip and mask
                val end = start or (mask.inv() and 0xFFFFFFFFL)
                ranges.add(start to end)
            }
            if (ranges.isEmpty()) return Ipv4CidrTable(LongArray(0), LongArray(0))
            ranges.sortWith(compareBy<Pair<Long, Long>> { it.first }.thenBy { it.second })
            val mergedStarts = ArrayList<Long>(ranges.size)
            val mergedEnds = ArrayList<Long>(ranges.size)
            var curStart = ranges[0].first
            var curEnd = ranges[0].second
            for (i in 1 until ranges.size) {
                val (s, e) = ranges[i]
                if (s <= curEnd + 1L) {
                    if (e > curEnd) curEnd = e
                } else {
                    mergedStarts.add(curStart)
                    mergedEnds.add(curEnd)
                    curStart = s
                    curEnd = e
                }
            }
            mergedStarts.add(curStart)
            mergedEnds.add(curEnd)
            return Ipv4CidrTable(
                LongArray(mergedStarts.size) { mergedStarts[it] },
                LongArray(mergedEnds.size) { mergedEnds[it] }
            )
        }
    }
}

/** IPv6 CIDR prefix matcher using masked 128-bit (hi, lo) comparisons. */
internal class Ipv6CidrTable private constructor(
    private val hiPrefixes: LongArray,
    private val loPrefixes: LongArray,
    private val hiMasks: LongArray,
    private val loMasks: LongArray
) {
    val isEmpty: Boolean get() = hiPrefixes.isEmpty()

    fun contains(hi: Long, lo: Long): Boolean {
        for (i in hiPrefixes.indices) {
            if ((hi and hiMasks[i]) == hiPrefixes[i] && (lo and loMasks[i]) == loPrefixes[i]) {
                return true
            }
        }
        return false
    }

    companion object {
        fun parse(text: String): Ipv6CidrTable {
            val his = ArrayList<Long>(512)
            val los = ArrayList<Long>(512)
            val hiMasks = ArrayList<Long>(512)
            val loMasks = ArrayList<Long>(512)
            text.lineSequence().forEach { raw ->
                val line = raw.substringBefore('#').trim()
                if (line.isEmpty()) return@forEach
                val slash = line.indexOf('/')
                val ipPart = if (slash >= 0) line.substring(0, slash) else line
                val prefix = if (slash >= 0) line.substring(slash + 1).toIntOrNull() else 128
                val addr = parseIpv6(ipPart) ?: return@forEach
                if (prefix == null || prefix !in 0..128) return@forEach
                val hiMask = when {
                    prefix == 0 -> 0L
                    prefix >= 64 -> -1L
                    else -> -1L shl (64 - prefix)
                }
                val loMask = when {
                    prefix <= 64 -> 0L
                    prefix == 128 -> -1L
                    else -> -1L shl (128 - prefix)
                }
                his.add(addr.first and hiMask)
                los.add(addr.second and loMask)
                hiMasks.add(hiMask)
                loMasks.add(loMask)
            }
            return Ipv6CidrTable(
                LongArray(his.size) { his[it] },
                LongArray(los.size) { los[it] },
                LongArray(hiMasks.size) { hiMasks[it] },
                LongArray(loMasks.size) { loMasks[it] }
            )
        }
    }
}

/** Parses a dotted-quad IPv4 literal into an unsigned 32-bit Long, or null if invalid. */
internal fun parseIpv4(ip: String): Long? {
    val parts = ip.split('.')
    if (parts.size != 4) return null
    var result = 0L
    for (part in parts) {
        if (part.isEmpty() || part.length > 3) return null
        var value = 0
        for (ch in part) {
            if (ch !in '0'..'9') return null
            value = value * 10 + (ch - '0')
        }
        if (value !in 0..255) return null
        result = (result shl 8) or value.toLong()
    }
    return result
}

private val IPV6_LITERAL = Regex("^[0-9A-Fa-f:]+(?::\\d{1,3}(?:\\.\\d{1,3}){3})?$")

/** Parses an IPv6 literal (never triggering DNS) into a (hi, lo) 128-bit pair, or null if invalid. */
internal fun parseIpv6(ip: String): Pair<Long, Long>? {
    if (!ip.contains(':') || !IPV6_LITERAL.matches(ip)) return null
    val bytes = try {
        (InetAddress.getByName(ip) as? Inet6Address)?.address
    } catch (_: Exception) {
        // Malformed IPv6 literal from an external list or input: ignore safely.
        null
    } ?: return null
    if (bytes.size != 16) return null
    var hi = 0L
    var lo = 0L
    for (i in 0 until 8) hi = (hi shl 8) or (bytes[i].toLong() and 0xFFL)
    for (i in 8 until 16) lo = (lo shl 8) or (bytes[i].toLong() and 0xFFL)
    return hi to lo
}
