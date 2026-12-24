package tv.tellyport.data

/**
 * Where a profile could be set from where its connection comes out: the [city] of the metro area
 * when there is one nearby, or else the lookup's own rough point, named [label].
 */
data class ExitPlace(
    val regionCode: String,
    val latitude: Double,
    val longitude: Double,
    val altitudeMeters: Double,
    val label: String,
    val city: WorldCity? = null
)

object ExitPlaces {
    /**
     * How far from a big city's center a lookup's point still counts as that city's metro area.
     * IP geolocation rarely gets the suburb right (a North London line can show as Kensington),
     * but usually gets the metro area, which is what services that check a market compare.
     */
    const val METRO_RADIUS_KM: Double = 60.0

    /**
     * The place [exit] says the connection comes out, snapped to the nearest big city in the same
     * country within [METRO_RADIUS_KM]; null when the lookup gave no country or coordinates.
     */
    fun placeFor(exit: VpnExit, cities: List<WorldCity> = WorldCityCatalog.cities): ExitPlace? {
        val country = exit.countryCode?.uppercase() ?: return null
        val lat = exit.latitude ?: return null
        val lon = exit.longitude ?: return null
        val metro = metroFor(country, lat, lon, cities)
        val regionCode = if (country == "GB") "UK" else country
        return if (metro != null) {
            ExitPlace(metro.regionCode, metro.latitude, metro.longitude, metro.altitudeMeters, metro.name, metro)
        } else {
            ExitPlace(regionCode, lat, lon, DEFAULT_ALTITUDE_METERS, exit.city ?: regionCode)
        }
    }

    /** The big city in [countryCode] (ISO-2) whose metro area holds this point, or null. */
    fun metroFor(countryCode: String, latitude: Double, longitude: Double, cities: List<WorldCity> = WorldCityCatalog.cities): WorldCity? {
        val country = countryCode.uppercase()
        return WorldCityCatalog.findNearestCity(
            latitude,
            longitude,
            maxDistanceKm = METRO_RADIUS_KM,
            source = cities.filter { it.countryCode == country }
        )
    }

    private const val DEFAULT_ALTITUDE_METERS = 10.0
}
