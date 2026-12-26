package tv.tellyport.vpn

import tv.tellyport.data.CountryNames
import tv.tellyport.data.FuzzyTextMatcher
import java.util.Locale

/**
 * A selectable VPN city from Mullvad or NordVPN, normalized for fuzzy search and country/city
 * drill-down in the profile editor.
 */
data class VpnLocationOption(
    val code: String,
    val city: String,
    val shortName: String,
    val country: String,
    /** ISO-3166-1 alpha-2 uppercase country code (`GB`, `US`, `AU`, …). */
    val countryCode: String,
    val latitude: Double,
    val longitude: Double,
    val activeServers: Int,
    val totalServers: Int
)

/** A country with one or more active VPN cities, for drill-down browsing. */
data class VpnCountryGroup(
    val countryCode: String,
    val country: String,
    val cities: List<VpnLocationOption>,
    val activeServers: Int
)

fun MullvadRelayList.toLocationOptions(): List<VpnLocationOption> {
    val activeByCity = relays.filter { it.active }.groupingBy { it.location }.eachCount()
    val totalByCity = relays.groupingBy { it.location }.eachCount()
    return cities.mapNotNull { city ->
        val active = activeByCity[city.code] ?: 0
        if (active <= 0) return@mapNotNull null
        VpnLocationOption(
            code = city.code,
            city = city.city,
            shortName = city.shortName,
            country = city.country,
            countryCode = city.countryCode.uppercase(Locale.US),
            latitude = city.latitude,
            longitude = city.longitude,
            activeServers = active,
            totalServers = totalByCity[city.code] ?: active
        )
    }
}

fun NordVpnRelayList.toLocationOptions(): List<VpnLocationOption> {
    val activeByCity = relays.filter { it.active && !it.dedicated }.groupingBy { it.location }.eachCount()
    val totalByCity = relays.filter { !it.dedicated }.groupingBy { it.location }.eachCount()
    return cities.mapNotNull { city ->
        val active = activeByCity[city.code] ?: 0
        if (active <= 0) return@mapNotNull null
        VpnLocationOption(
            code = city.code,
            city = city.city,
            shortName = city.shortName,
            country = city.country,
            countryCode = city.countryCode.uppercase(Locale.US),
            latitude = city.latitude,
            longitude = city.longitude,
            activeServers = active,
            totalServers = totalByCity[city.code] ?: active
        )
    }
}

/**
 * Pure-Kotlin fuzzy search and country/city grouping for Mullvad and NordVPN server locations.
 * Delegates field matching to [FuzzyTextMatcher] so abbreviations, subsequences (`"ldn"`, `"nyc"`),
 * and single-character typos work consistently with city and app search.
 */
object VpnLocationMatcher {
    private const val EXACT_COUNTRY_BONUS = 2000
    private const val CITY_NAME_BONUS = 220
    private const val COUNTRY_NAME_BONUS = 100
    private const val CODE_BONUS = 40

    /**
     * Groups [options] by country, sorted alphabetically by country name, with each country's
     * cities sorted by active server count descending then city name ascending.
     */
    fun groupByCountry(options: List<VpnLocationOption>): List<VpnCountryGroup> =
        options.groupBy { it.countryCode }
            .values
            .map { group ->
                val sortedCities = group.sortedWith(
                    compareByDescending<VpnLocationOption> { it.activeServers }
                        .thenBy { it.shortName.lowercase(Locale.US) }
                )
                val first = sortedCities.first()
                VpnCountryGroup(
                    countryCode = first.countryCode,
                    country = first.country,
                    cities = sortedCities,
                    activeServers = sortedCities.sumOf { it.activeServers }
                )
            }
            .sortedBy { it.country.lowercase(Locale.US) }

    /**
     * Searches [options] using multi-token fuzzy matching across city name, country name,
     * ISO country code (`UK` also matches `GB`), and city code (`gb-lon`, `us-new-york`).
     * A country's exact name or code ranks its cities first, and 1–2 letter tokens only match prefixes/codes
     * rather than scattered letters. When [query] is blank, returns [options] sorted by active
     * server count descending.
     */
    fun search(
        query: String,
        options: List<VpnLocationOption>,
        limit: Int = Int.MAX_VALUE
    ): List<VpnLocationOption> {
        val tokens = query.trim()
            .split(Regex("[\\s,]+"))
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) {
            return options.sortedWith(
                compareByDescending<VpnLocationOption> { it.activeServers }
                    .thenBy { it.shortName.lowercase(Locale.US) }
            ).take(limit)
        }
        val scored = mutableListOf<Pair<VpnLocationOption, Int>>()
        for (option in options) {
            val score = scoreOption(option, tokens)
            if (score != null) scored.add(option to score)
        }
        return scored.sortedWith(
            compareByDescending<Pair<VpnLocationOption, Int>> { it.second }
                .thenByDescending { it.first.activeServers }
                .thenBy { it.first.shortName.lowercase(Locale.US) }
        ).take(limit).map { it.first }
    }

    internal fun scoreOption(option: VpnLocationOption, tokens: List<String>): Int? {
        val typedCountry = CountryNames.matches(tokens.joinToString(" "), option.countryCode, option.country)
        var total = if (typedCountry) EXACT_COUNTRY_BONUS else 0
        val countrySearch = buildString {
            append(option.country)
            append(' ')
            append(option.countryCode)
            if (option.countryCode == "GB") append(" UK")
        }
        for (token in tokens) {
            val normalizedToken = token.trim()
            val exactCountry = CountryNames.matches(normalizedToken, option.countryCode, option.country)
            val exactCountryScore = if (exactCountry) EXACT_COUNTRY_BONUS else null

            val cityScore = scoreFieldForToken(option.city, normalizedToken)?.let { it + CITY_NAME_BONUS }
            val shortScore = if (option.shortName != option.city) {
                scoreFieldForToken(option.shortName, normalizedToken)?.let { it + CITY_NAME_BONUS }
            } else {
                null
            }
            val countryScore = scoreFieldForToken(countrySearch, normalizedToken)?.let { it + COUNTRY_NAME_BONUS }
            val codeScore = scoreFieldForToken(option.code, normalizedToken)?.let { it + CODE_BONUS }
            val best = listOfNotNull(exactCountryScore, cityScore, shortScore, countryScore, codeScore).maxOrNull()
                ?: return null
            total += best
        }
        return total
    }

    /**
     * For 1–2 letter tokens, require a word-prefix match rather than scattered subsequence letters
     * (so `"uk"` matches United Kingdom instead of `"Auckland"`, and `"au"` matches Australia/Austin
     * rather than arbitrary words containing `a` then `u`).
     */
    private fun scoreFieldForToken(candidate: String, token: String): Int? {
        val score = FuzzyTextMatcher.scoreField(candidate, token) ?: return null
        if (token.length <= 2) {
            val lower = candidate.lowercase(Locale.US)
            val t = token.lowercase(Locale.US)
            val wordPrefix = lower.startsWith(t) ||
                lower.split(Regex("[^a-z0-9]+")).any { it.startsWith(t) }
            if (!wordPrefix) return null
        }
        return score
    }
}
