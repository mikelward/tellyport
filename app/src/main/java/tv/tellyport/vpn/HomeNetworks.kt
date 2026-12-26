package tv.tellyport.vpn

import tv.tellyport.log.TellyportLog

/**
 * The network numbers (ASNs) of home and mobile internet providers, bundled with the app and made
 * by `scripts/generate-home-networks.py`. A network that isn't here is a data center, a business
 * or a VPN company, as far as Tellyport knows.
 */
object HomeNetworks {
    private const val RESOURCE_PATH = "/tv/tellyport/vpn/home_networks.txt"

    /** Null when the list can't be read, so nothing is claimed either way. Reads it on first use. */
    private val asns: LongArray? by lazy { load() }

    /** Whether [asn] is a home or mobile internet provider's; null when that isn't known. */
    fun contains(asn: Long): Boolean? = asns?.let { it.binarySearch(asn) >= 0 }

    private fun load(): LongArray? = try {
        HomeNetworks::class.java.getResourceAsStream(RESOURCE_PATH)
            ?.bufferedReader(Charsets.UTF_8)
            ?.useLines { lines -> lines.mapNotNull { it.trim().toLongOrNull() }.toList().toLongArray() }
            ?.also { it.sort() }
            ?.takeIf { it.isNotEmpty() }
            .also { if (it == null) TellyportLog.warning("reputation: The home network list is missing or empty") }
    } catch (ex: java.io.IOException) {
        TellyportLog.failure(ex, "reputation: Couldn't read the home network list")
        null
    }
}
