package tv.tellyport.location

import android.icu.util.TimeZone as IcuTimeZone
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.WorldCityCatalog
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow

/**
 * Offline resolver mapping a [RegionalProfile]'s country code and coordinates to a canonical IANA
 * time zone ID (e.g. `"Europe/London"`, `"America/New_York"`, `"Australia/Sydney"`).
 */
object ProfileTimeZoneResolver {

    private data class ZoneAnchor(
        val zoneId: String,
        val latitude: Double,
        val longitude: Double
    )

    // Civil time zones by administrative region (state/province) for major multi-zone countries,
    // matched via the bundled offline WorldCityCatalog so cities near zone borders (e.g. Detroit)
    // map to their civil zone rather than a closer city in an adjacent zone.
    private val ZONE_BY_ADMIN: Map<String, Map<String, String>> = mapOf(
        "US" to mapOf(
            "Alabama" to "America/Chicago",
            "Alaska" to "America/Anchorage",
            "Arizona" to "America/Phoenix",
            "Arkansas" to "America/Chicago",
            "California" to "America/Los_Angeles",
            "Colorado" to "America/Denver",
            "Connecticut" to "America/New_York",
            "Delaware" to "America/New_York",
            "District of Columbia" to "America/New_York",
            "Florida" to "America/New_York",
            "Georgia" to "America/New_York",
            "Hawaii" to "Pacific/Honolulu",
            "Idaho" to "America/Boise",
            "Illinois" to "America/Chicago",
            "Indiana" to "America/Indiana/Indianapolis",
            "Iowa" to "America/Chicago",
            "Kansas" to "America/Chicago",
            "Kentucky" to "America/New_York",
            "Louisiana" to "America/Chicago",
            "Maine" to "America/New_York",
            "Maryland" to "America/New_York",
            "Massachusetts" to "America/New_York",
            "Michigan" to "America/Detroit",
            "Minnesota" to "America/Chicago",
            "Mississippi" to "America/Chicago",
            "Missouri" to "America/Chicago",
            "Montana" to "America/Denver",
            "Nebraska" to "America/Chicago",
            "Nevada" to "America/Los_Angeles",
            "New Hampshire" to "America/New_York",
            "New Jersey" to "America/New_York",
            "New Mexico" to "America/Denver",
            "New York" to "America/New_York",
            "North Carolina" to "America/New_York",
            "North Dakota" to "America/Chicago",
            "Ohio" to "America/New_York",
            "Oklahoma" to "America/Chicago",
            "Oregon" to "America/Los_Angeles",
            "Pennsylvania" to "America/New_York",
            "Rhode Island" to "America/New_York",
            "South Carolina" to "America/New_York",
            "South Dakota" to "America/Chicago",
            "Tennessee" to "America/Chicago",
            "Texas" to "America/Chicago",
            "Utah" to "America/Denver",
            "Vermont" to "America/New_York",
            "Virginia" to "America/New_York",
            "Washington" to "America/Los_Angeles",
            "West Virginia" to "America/New_York",
            "Wisconsin" to "America/Chicago",
            "Wyoming" to "America/Denver"
        ),
        "CA" to mapOf(
            "Alberta" to "America/Edmonton",
            "British Columbia" to "America/Vancouver",
            "Manitoba" to "America/Winnipeg",
            "New Brunswick" to "America/Moncton",
            "Newfoundland and Labrador" to "America/St_Johns",
            "Nova Scotia" to "America/Halifax",
            "Ontario" to "America/Toronto",
            "Prince Edward Island" to "America/Halifax",
            "Quebec" to "America/Toronto",
            "Québec" to "America/Toronto",
            "Saskatchewan" to "America/Regina"
        ),
        "AU" to mapOf(
            "Australian Capital Territory" to "Australia/Sydney",
            "New South Wales" to "Australia/Sydney",
            "Northern Territory" to "Australia/Darwin",
            "Queensland" to "Australia/Brisbane",
            "South Australia" to "Australia/Adelaide",
            "Tasmania" to "Australia/Hobart",
            "Victoria" to "Australia/Melbourne",
            "Western Australia" to "Australia/Perth"
        )
    )

    // Fallback reference anchors for coordinates not near a catalog city in multi-zone countries.
    private val MULTI_ZONE_ANCHORS: Map<String, List<ZoneAnchor>> = mapOf(
        "US" to listOf(
            ZoneAnchor("America/New_York", 40.71, -74.01),
            ZoneAnchor("America/Detroit", 42.33, -83.05),
            ZoneAnchor("America/New_York", 33.75, -84.39),
            ZoneAnchor("America/New_York", 25.76, -80.19),
            ZoneAnchor("America/Chicago", 41.88, -87.63),
            ZoneAnchor("America/Chicago", 32.78, -96.80),
            ZoneAnchor("America/Chicago", 44.98, -93.27),
            ZoneAnchor("America/Denver", 39.74, -104.99),
            ZoneAnchor("America/Phoenix", 33.45, -112.07),
            ZoneAnchor("America/Los_Angeles", 34.05, -118.24),
            ZoneAnchor("America/Los_Angeles", 47.61, -122.33),
            ZoneAnchor("America/Anchorage", 61.22, -149.90),
            ZoneAnchor("Pacific/Honolulu", 21.31, -157.86)
        ),
        "CA" to listOf(
            ZoneAnchor("America/St_Johns", 47.56, -52.71),
            ZoneAnchor("America/Halifax", 44.65, -63.57),
            ZoneAnchor("America/Toronto", 43.65, -79.38),
            ZoneAnchor("America/Winnipeg", 49.90, -97.14),
            ZoneAnchor("America/Edmonton", 53.54, -113.49),
            ZoneAnchor("America/Vancouver", 49.28, -123.12)
        ),
        "AU" to listOf(
            ZoneAnchor("Australia/Sydney", -33.87, 151.21),
            ZoneAnchor("Australia/Melbourne", -37.81, 144.96),
            ZoneAnchor("Australia/Brisbane", -27.47, 153.03),
            ZoneAnchor("Australia/Hobart", -42.88, 147.33),
            ZoneAnchor("Australia/Adelaide", -34.93, 138.60),
            ZoneAnchor("Australia/Darwin", -12.46, 130.84),
            ZoneAnchor("Australia/Perth", -31.95, 115.86)
        ),
        "ES" to listOf(
            ZoneAnchor("Europe/Madrid", 40.42, -3.70),
            ZoneAnchor("Atlantic/Canary", 28.12, -15.43)
        ),
        "PT" to listOf(
            ZoneAnchor("Europe/Lisbon", 38.72, -9.14),
            ZoneAnchor("Atlantic/Madeira", 32.67, -16.92),
            ZoneAnchor("Atlantic/Azores", 37.74, -25.67)
        ),
        "NZ" to listOf(
            ZoneAnchor("Pacific/Auckland", -36.85, 174.76),
            ZoneAnchor("Pacific/Chatham", -43.95, -176.55)
        ),
        "MX" to listOf(
            ZoneAnchor("America/Cancun", 21.16, -86.85),
            ZoneAnchor("America/Mexico_City", 19.43, -99.13),
            ZoneAnchor("America/Mazatlan", 23.25, -106.41),
            ZoneAnchor("America/Tijuana", 32.51, -117.04)
        ),
        "BR" to listOf(
            ZoneAnchor("America/Sao_Paulo", -23.55, -46.63),
            ZoneAnchor("America/Manaus", -3.12, -60.02),
            ZoneAnchor("America/Rio_Branco", -9.97, -67.81)
        )
    )

    fun resolve(profile: RegionalProfile): String? =
        resolve(profile.regionCode, profile.latitude, profile.longitude)

    fun resolve(regionCode: String, latitude: Double, longitude: Double): String? {
        val iso = normalizeIsoCountry(regionCode) ?: return null

        // Prefer civil state/province zone from the nearest bundled city in the same country.
        ZONE_BY_ADMIN[iso]?.let { adminZones ->
            val nearestCity = WorldCityCatalog.findNearestCity(
                latitude = latitude,
                longitude = longitude,
                maxDistanceKm = 150.0
            )
            if (nearestCity != null && nearestCity.countryCode == iso) {
                adminZones[nearestCity.adminName]?.let { return it }
            }
        }

        MULTI_ZONE_ANCHORS[iso]?.let { anchors ->
            val nearest = anchors.minByOrNull { anchor ->
                approximateDistanceSq(latitude, longitude, anchor.latitude, anchor.longitude)
            }
            if (nearest != null) return nearest.zoneId
        }

        val candidates = IcuTimeZone.getAvailableIDs(iso)
            ?.mapNotNull { id -> IcuTimeZone.getCanonicalID(id) }
            ?.distinct()
            ?.filter { it.isNotBlank() }
            .orEmpty()
        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return candidates.single()

        val expectedOffsetMs = (longitude / 15.0) * 3_600_000.0
        return candidates.minByOrNull { zoneId ->
            abs(TimeZone.getTimeZone(zoneId).rawOffset - expectedOffsetMs)
        }
    }

    private fun normalizeIsoCountry(raw: String): String? {
        val upper = raw.trim().uppercase(Locale.US)
        if (upper.length != 2 || !upper.all { it in 'A'..'Z' }) return null
        return if (upper == "UK") "GB" else upper
    }

    private fun approximateDistanceSq(
        lat1: Double,
        lon1: Double,
        lat2: Double,
        lon2: Double
    ): Double {
        val dLat = lat1 - lat2
        val dLon = (lon1 - lon2) * cos(Math.toRadians((lat1 + lat2) / 2.0))
        return dLat.pow(2) + dLon.pow(2)
    }
}
