package tv.tellyport.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tv.tellyport.R

class ProfileEditorValidationTest {

    @Test
    fun acceptsValidCoordinates() {
        assertNull(coordinateFieldsError(51.5, -0.12, 15.0, 5f))
    }

    @Test
    fun rejectsUnparseableAltitudeInsteadOfDefaulting() {
        assertEquals(R.string.altitude_must_be_a_number_of_meters, coordinateFieldsError(51.5, -0.12, null, 5f))
    }

    @Test
    fun rejectsNonFiniteAltitudeAndAccuracy() {
        assertEquals(R.string.altitude_must_be_a_number_of_meters, coordinateFieldsError(51.5, -0.12, Double.NaN, 5f))
        assertEquals(R.string.accuracy_must_be_greater_than_0_meters, coordinateFieldsError(51.5, -0.12, 15.0, Float.NaN))
        assertEquals(
            R.string.accuracy_must_be_greater_than_0_meters,
            coordinateFieldsError(51.5, -0.12, 15.0, Float.POSITIVE_INFINITY)
        )
        assertEquals(R.string.accuracy_must_be_greater_than_0_meters, coordinateFieldsError(51.5, -0.12, 15.0, null))
    }

    @Test
    fun rejectsOutOfRangeOrNaNLatitudeAndLongitude() {
        assertEquals(R.string.latitude_must_be_between_90_and_90, coordinateFieldsError(Double.NaN, 0.0, 15.0, 5f))
        assertEquals(R.string.longitude_must_be_between_180_and_180, coordinateFieldsError(0.0, 181.0, 15.0, 5f))
    }
}
