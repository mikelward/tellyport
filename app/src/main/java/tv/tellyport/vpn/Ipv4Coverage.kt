package tv.tellyport.vpn

private const val ALL_IPV4 = 1L shl 32

/**
 * Whether [routes] (address to prefix length) carry most of IPv4, so the VPN is meant for everything.
 * Some configs list that in pieces: `0.0.0.0/1, 128.0.0.0/1`, or every range but the home network's.
 */
internal fun coversMostIpv4(routes: List<Pair<String, Int>>): Boolean = ipv4Covered(routes) > ALL_IPV4 / 2

/** How many IPv4 addresses [routes] carry, counting one that is in several only once. */
internal fun ipv4Covered(routes: List<Pair<String, Int>>): Long {
    val ranges = routes.mapNotNull { (address, prefix) ->
        val start = ipv4Number(address) ?: return@mapNotNull null
        if (prefix !in 0..32) return@mapNotNull null
        val size = 1L shl (32 - prefix)
        val first = start - start % size
        first to first + size
    }.sortedBy { it.first }
    var covered = 0L
    var reached = 0L
    for ((first, end) in ranges) {
        if (end <= reached) continue
        covered += end - maxOf(first, reached)
        reached = end
    }
    return covered
}

/** The routes in an `AllowedIPs` value. An address without a prefix length is that address alone. */
internal fun ipv4Routes(allowedIps: String): List<Pair<String, Int>> = allowedIps.split(',').mapNotNull { entry ->
    val address = entry.substringBefore('/').trim()
    if (ipv4Number(address) == null) return@mapNotNull null
    val prefix = if ('/' in entry) entry.substringAfter('/').trim().toIntOrNull() else 32
    prefix?.let { address to it }
}

private fun ipv4Number(address: String): Long? {
    val parts = address.split('.')
    if (parts.size != 4) return null
    return parts.fold(0L) { number, part ->
        val byte = part.toIntOrNull()?.takeIf { it in 0..255 } ?: return null
        number * 256 + byte
    }
}
