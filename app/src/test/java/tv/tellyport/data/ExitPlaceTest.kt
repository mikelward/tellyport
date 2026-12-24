package tv.tellyport.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExitPlaceTest {

    @Test
    fun aSuburb_snapsToItsMetroArea() {
        // IP geolocation often names the wrong suburb; what counts is the city around it.
        val place = ExitPlaces.placeFor(VpnExit(city = "Kensington", countryCode = "GB", latitude = 51.50, longitude = -0.19))!!
        val london = WorldCityCatalog.cities.first { it.asciiName == "London" && it.countryCode == "GB" }
        assertEquals("London", place.label)
        assertEquals("UK", place.regionCode)
        assertEquals(london, place.city)
        assertEquals(london.latitude, place.latitude, 0.0)
        assertEquals(london.longitude, place.longitude, 0.0)
    }

    @Test
    fun farFromAnyBigCity_keepsTheLookupsOwnPoint() {
        val place = ExitPlaces.placeFor(VpnExit(city = "Ballarat", countryCode = "AU", latitude = -37.56, longitude = 143.85))!!
        assertEquals("Ballarat", place.label)
        assertEquals("AU", place.regionCode)
        assertNull(place.city)
        assertEquals(-37.56, place.latitude, 0.0)
        assertEquals(143.85, place.longitude, 0.0)
    }

    @Test
    fun aBigCityAcrossTheBorder_isNotTheMetroArea() {
        val near = city("Example City", "US", 42.33, -83.05)
        val place = ExitPlaces.placeFor(
            VpnExit(city = "Example Town", countryCode = "CA", latitude = 42.30, longitude = -83.03),
            cities = listOf(near)
        )!!
        assertEquals("CA", place.regionCode)
        assertEquals("Example Town", place.label)
        assertNull(place.city)
    }

    @Test
    fun withoutACountryOrCoordinates_thereIsNoPlace() {
        assertNull(ExitPlaces.placeFor(VpnExit(city = "London", latitude = 51.5, longitude = -0.12)))
        assertNull(ExitPlaces.placeFor(VpnExit(city = "London", countryCode = "GB")))
    }

    private fun city(name: String, country: String, lat: Double, lon: Double) = WorldCity(
        id = name, name = name, asciiName = name, adminName = "", country = country, countryCode = country,
        latitude = lat, longitude = lon, altitudeMeters = 10.0, population = 2_000_000
    )
}
