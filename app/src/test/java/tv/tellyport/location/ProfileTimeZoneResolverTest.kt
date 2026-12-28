package tv.tellyport.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProfileTimeZoneResolverTest {

    @Test
    fun resolve_singleZoneCountries() {
        assertEquals("Europe/London", ProfileTimeZoneResolver.resolve("UK", 51.5074, -0.1278))
        assertEquals("Europe/London", ProfileTimeZoneResolver.resolve("GB", 51.5074, -0.1278))
        assertEquals("Europe/Paris", ProfileTimeZoneResolver.resolve("FR", 48.8566, 2.3522))
        assertEquals("Europe/Berlin", ProfileTimeZoneResolver.resolve("DE", 52.5200, 13.4050))
        assertEquals("Asia/Tokyo", ProfileTimeZoneResolver.resolve("JP", 35.6762, 139.6503))
    }

    @Test
    fun resolve_multiZoneCountriesByCoordinates() {
        assertEquals("America/New_York", ProfileTimeZoneResolver.resolve("US", 40.7128, -74.0060))
        assertEquals("America/Detroit", ProfileTimeZoneResolver.resolve("US", 42.3314, -83.0458))
        assertEquals("America/New_York", ProfileTimeZoneResolver.resolve("US", 33.7490, -84.3880))
        assertEquals("America/New_York", ProfileTimeZoneResolver.resolve("US", 25.7617, -80.1918))
        assertEquals("America/Chicago", ProfileTimeZoneResolver.resolve("US", 41.8781, -87.6298))
        assertEquals("America/Los_Angeles", ProfileTimeZoneResolver.resolve("US", 34.0522, -118.2437))
        assertEquals("Pacific/Honolulu", ProfileTimeZoneResolver.resolve("US", 21.3069, -157.8583))
        assertEquals("Australia/Sydney", ProfileTimeZoneResolver.resolve("AU", -33.8688, 151.2093))
        assertEquals("Australia/Perth", ProfileTimeZoneResolver.resolve("AU", -31.9505, 115.8605))
        assertEquals("Europe/Madrid", ProfileTimeZoneResolver.resolve("ES", 40.4168, -3.7038))
        assertEquals("Atlantic/Canary", ProfileTimeZoneResolver.resolve("ES", 28.1235, -15.4363))
        assertEquals("America/Toronto", ProfileTimeZoneResolver.resolve("CA", 43.6532, -79.3832))
        assertEquals("America/Vancouver", ProfileTimeZoneResolver.resolve("CA", 49.2827, -123.1207))
    }

    @Test
    fun resolve_returnsNullForInvalidRegionCode() {
        assertNull(ProfileTimeZoneResolver.resolve("", 0.0, 0.0))
        assertNull(ProfileTimeZoneResolver.resolve("ZZZ", 0.0, 0.0))
    }
}
