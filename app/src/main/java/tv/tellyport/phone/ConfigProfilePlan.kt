package tv.tellyport.phone

import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.WorldCity
import tv.tellyport.data.WorldCityCatalog

/** What "Use in a profile" does with a WireGuard config the phone sent, once it's in WG Tunnel. */
sealed interface ConfigProfilePlan {
    /** A profile already uses this tunnel: nothing to change. */
    data class AlreadyUsed(val profile: RegionalProfile) : ConfigProfilePlan

    /** A profile in the tunnel's country with no VPN chosen yet: give it this tunnel. */
    data class Update(val profile: RegionalProfile) : ConfigProfilePlan

    /** No such profile: a new one for the tunnel's city. */
    data class Create(val profile: RegionalProfile) : ConfigProfilePlan

    /** The tunnel's name doesn't say where it is: the person picks the city. */
    data object NeedsCity : ConfigProfilePlan

    companion object {
        /**
         * Works out what to do with [tunnelName], given the current [profiles]. The city comes
         * from the first of [placeNames] that says where (the tunnel's name, then its file's).
         */
        fun plan(
            tunnelName: String,
            profiles: List<RegionalProfile>,
            placeNames: List<String> = listOf(tunnelName),
            cities: List<WorldCity> = WorldCityCatalog.cities,
            newId: () -> String = { java.util.UUID.randomUUID().toString() }
        ): ConfigProfilePlan {
            profiles.firstOrNull { it.vpnBackend == VpnBackend.WG_TUNNEL && it.tunnelName == tunnelName }
                ?.let { return AlreadyUsed(it) }
            val city = placeNames.firstNotNullOfOrNull { guessCity(it, cities) } ?: return NeedsCity
            val unset = profiles.filter {
                it.vpnBackend == VpnBackend.UNCONFIGURED && it.regionCode.equals(city.regionCode, ignoreCase = true)
            }
            val match = unset.firstOrNull { it.name.equals(city.name, ignoreCase = true) } ?: unset.firstOrNull()
            if (match != null) {
                return Update(match.copy(vpnBackend = VpnBackend.WG_TUNNEL, tunnelName = tunnelName))
            }
            return Create(
                RegionalProfile(
                    id = newId(),
                    name = freeName(city.name, profiles),
                    regionCode = city.regionCode,
                    latitude = city.latitude,
                    longitude = city.longitude,
                    altitude = city.altitudeMeters,
                    vpnBackend = VpnBackend.WG_TUNNEL,
                    tunnelName = tunnelName
                )
            )
        }

        /**
         * The city a tunnel's name points to, as VPN providers name their configs: a country
         * code first, then often a city code or name (`gb-lon-wg-001` is London, `us-nyc-wg-301` New
         * York, `us-san-diego-wg-001` San Diego). With only a country (`uk-wg-2`), its biggest city. Null when the name doesn't
         * start that way, or names a city it can't find: better to ask than guess wrong.
         */
        fun guessCity(tunnelName: String, cities: List<WorldCity> = WorldCityCatalog.cities): WorldCity? {
            val tokens = tunnelName.lowercase().split(nonAlphanumeric).filter { it.isNotEmpty() }
            val first = tokens.firstOrNull()?.takeIf { it.length == 2 } ?: return null
            val country = countryCode(first)
            val inCountry = cities.filter { it.countryCode == country }
            if (inCountry.isEmpty()) return null
            // The words between the country and what the provider adds (`wg`, a number).
            val words = tokens.drop(1).takeWhile { it.all(Char::isLetter) && it != "wg" }
            if (words.isEmpty()) return inCountry.maxByOrNull { it.population }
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

        private fun freeName(base: String, profiles: List<RegionalProfile>): String {
            val taken = profiles.mapTo(HashSet()) { it.name.lowercase() }
            if (base.lowercase() !in taken) return base
            return generateSequence(2) { it + 1 }.map { "$base $it" }.first { it.lowercase() !in taken }
        }

        private val nonAlphanumeric = Regex("[^a-z0-9]+")
    }
}
