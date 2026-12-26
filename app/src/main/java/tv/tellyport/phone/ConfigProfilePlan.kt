package tv.tellyport.phone

import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.WireGuardServer
import tv.tellyport.data.WorldCity
import tv.tellyport.data.WorldCityCatalog

/** Where a WireGuard config the phone sent goes: one of a profile's servers. */
sealed interface ConfigProfilePlan {
    /** A profile already has this server: nothing to change. */
    data class AlreadyUsed(val profile: RegionalProfile) : ConfigProfilePlan

    /** A profile in the server's country takes it as one more server, or its first. */
    data class Update(val profile: RegionalProfile) : ConfigProfilePlan

    /** No such profile: a new one for the server's city. */
    data class Create(val profile: RegionalProfile) : ConfigProfilePlan

    /** The server's name doesn't say where it is: the person picks the city. */
    data object NeedsCity : ConfigProfilePlan

    companion object {
        /**
         * Works out where [server] goes, given the current [profiles]. The city comes from the
         * first of [placeNames] that says where (the server's name, then its file's), or from the
         * server Proton names in the config. A WireGuard
         * profile for that country takes it, the one named after its city first; else one still
         * waiting for a VPN; else a new profile for the city.
         */
        fun plan(
            server: WireGuardServer,
            profiles: List<RegionalProfile>,
            placeNames: List<String> = listOf(server.name),
            cities: List<WorldCity> = WorldCityCatalog.cities,
            newId: () -> String = { java.util.UUID.randomUUID().toString() }
        ): ConfigProfilePlan {
            profiles.firstOrNull { profile ->
                profile.vpnBackend == VpnBackend.WIREGUARD && profile.servers.any { it.config.trim() == server.config.trim() }
            }?.let { return AlreadyUsed(it) }
            val city = placeNames.firstNotNullOfOrNull { guessCity(it, cities) }
                ?: (placeNames + server.config.lines()).firstNotNullOfOrNull { protonCountry(it) }?.let { guessCity(it, cities) }
                ?: placeNames.firstNotNullOfOrNull { windscribeCity(it, cities) }
                ?: return NeedsCity
            fun inCountry(backend: VpnBackend) = profiles.filter {
                it.vpnBackend == backend && it.regionCode.equals(city.regionCode, ignoreCase = true)
            }.let { candidates -> candidates.firstOrNull { it.name.equals(city.name, ignoreCase = true) } ?: candidates.firstOrNull() }
            inCountry(VpnBackend.WIREGUARD)?.let { return Update(it.copy(servers = it.servers + server.uniqueIn(it.servers))) }
            inCountry(VpnBackend.UNCONFIGURED)?.let {
                return Update(it.copy(vpnBackend = VpnBackend.WIREGUARD, tunnelName = null, servers = listOf(server)))
            }
            return Create(
                RegionalProfile(
                    id = newId(),
                    name = tv.tellyport.data.freeProfileName(city.name, profiles),
                    regionCode = city.regionCode,
                    latitude = city.latitude,
                    longitude = city.longitude,
                    altitude = city.altitudeMeters,
                    vpnBackend = VpnBackend.WIREGUARD,
                    servers = listOf(server)
                )
            )
        }

        /**
         * The city a tunnel's name points to, as VPN providers name their configs: a country
         * code first, then often a city code or name (`gb-lon-wg-001` is London, `us-nyc-wg-301` New
         * York, `us-san-diego-wg-001` San Diego). With only a country (`uk-wg-2`), its biggest city. Null when the name doesn't
         * start that way, names a city it can't find, or is only `TV`: better to ask than guess wrong.
         */
        fun guessCity(tunnelName: String, cities: List<WorldCity> = WorldCityCatalog.cities): WorldCity? {
            val tokens = tunnelName.lowercase().split(nonAlphanumeric).filter { it.isNotEmpty() }
            val first = tokens.firstOrNull()?.takeIf { it.length == 2 } ?: return null
            val country = countryCode(first)
            val inCountry = cities.filter { it.countryCode == country }
            if (inCountry.isEmpty()) return null
            // The words between the country and what the provider adds (`wg`, a number).
            val words = tokens.drop(1).takeWhile { it.all(Char::isLetter) && it != "wg" }
            if (words.isEmpty()) {
                // `TV` and `TV 2` are what people call a television, far likelier than Tuvalu.
                return if (country == "TV") null else inCountry.maxByOrNull { it.population }
            }
            if (words.size > 1) {
                // A city named in words (`us-san-diego`): all of them, not just the first, which
                // would make San Diego San Francisco. A code then a provider's word
                // (`us-lax-premium`) still finds its city by the code.
                val phrase = words.joinToString(" ")
                inCountry.filter { spaced(it.asciiName).startsWith(phrase) }.maxByOrNull { it.population }
                    ?.let { return it }
                val code = cityCodes[words.first()] ?: return null
                return inCountry.filter { spaced(it.asciiName).startsWith(code) }.maxByOrNull { it.population }
            }
            val prefix = cityCodes[words.first()] ?: words.first()
            return inCountry.filter { spaced(it.asciiName).startsWith(prefix) }.maxByOrNull { it.population }
        }

        /**
         * The country of a Proton server: `AT#106` in a config's comment, `AT-106` at the end of a
         * file's name after whatever the user called it. Null for a server with two places
         * (`US-CA#5`, `CH-AT#1`), whose city the country alone could get wrong.
         */
        private fun protonCountry(text: String): String? =
            (protonComment.matchEntire(text.trim()) ?: protonFile.find(text.trim()))?.groupValues?.get(1)

        private val protonComment = Regex("#\\s*([A-Z]{2})#\\d+")
        private val protonFile = Regex("(?<![A-Z]{2})[-_]([A-Z]{2})-\\d+$")

        /**
         * The city of a Windscribe WireGuard config downloaded from windscribe.com/getconfig/wireguard,
         * e.g. `Windscribe-Boston-MIT-WG`, `Windscribe-New-York-Empire-WG`, `Windscribe-Vienna-Boltzmanngasse`,
         * `Windscribe-London-Custard`, or `Windscribe-NewYork-Empire`.
         */
        private fun windscribeCity(text: String, cities: List<WorldCity>): WorldCity? {
            val rest = windscribePrefix.find(text.trim())?.groupValues?.get(1)?.trim() ?: return null
            val rawParts = rest.split('-', '_').map { it.trim() }.filter { it.isNotEmpty() }
            if (rawParts.isEmpty()) return null
            val parts = if (rawParts.size > 1 && rawParts.last().equals("wg", ignoreCase = true)) {
                rawParts.dropLast(1)
            } else {
                rawParts
            }
            // Try longest leading prefix first, e.g. "New York" in Windscribe-New-York-Empire-WG
            // or Windscribe-New-York-WG, and "Boston" in Windscribe-Boston-MIT-WG, also splitting
            // CamelCase like "NewYork".
            val candidates = buildList {
                for (len in parts.size downTo 1) {
                    add(parts.take(len).joinToString(" "))
                }
            }.map { splitCamelCase(it) }.map { spaced(it) }.filter { it.isNotEmpty() }.distinct()

            for (candidate in candidates) {
                cities.filter { spaced(it.asciiName) == candidate }
                    .maxByOrNull { it.population }
                    ?.let { return it }
            }
            return null
        }

        private fun splitCamelCase(text: String): String =
            text.replace(Regex("([a-z])([A-Z])"), "$1 $2")

        private val windscribePrefix = Regex("^windscribe[-_](.+)$", RegexOption.IGNORE_CASE)

        /** A city's name as lowercase words: `Winston-Salem` is `winston salem`. */
        private fun spaced(name: String): String = name.lowercase().split(nonAlphanumeric).filter { it.isNotEmpty() }.joinToString(" ")

        /** City codes providers use that aren't the start of the city's name. */
        private val cityCodes = mapOf(
            "nyc" to "new york",
            "lax" to "los angeles",
            "sjc" to "san jose",
            "phx" to "phoenix",
            "tyo" to "tokyo",
            "bne" to "brisbane",
            "akl" to "auckland",
            "zrh" to "zurich",
            "mtr" to "montreal",
            "yul" to "montreal",
            "yyz" to "toronto",
            "yvr" to "vancouver",
            "hkg" to "hong kong"
        )

        private fun countryCode(token: String): String = token.uppercase().let { if (it == "UK") "GB" else it }

        private val nonAlphanumeric = Regex("[^a-z0-9]+")
    }
}

/** [this], renamed if [servers] already has one by its name, since a name picks one. */
internal fun WireGuardServer.uniqueIn(servers: List<WireGuardServer>): WireGuardServer {
    val taken = servers.mapTo(HashSet()) { it.name }
    if (name !in taken) return this
    return copy(name = generateSequence(2) { it + 1 }.map { "$name-$it" }.first { it !in taken })
}
