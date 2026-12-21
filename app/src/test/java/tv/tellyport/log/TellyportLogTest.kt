package tv.tellyport.log

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TellyportLogTest {

    @Test
    fun failure_keepsTheExceptionTypesAndDropsTheirMessages() {
        TellyportLog.failure(
            IllegalStateException("tunnel gb-lon-wg-001 failed", IllegalArgumentException("exit node jp-tyo not found")),
            "test: Switching failed"
        )

        val recorded = TellyportLog.log.snapshot().joinToString("\n")
        assertTrue(recorded, recorded.contains("test: Switching failed"))
        assertTrue(recorded, recorded.contains("IllegalStateException"))
        assertTrue(recorded, recorded.contains("IllegalArgumentException"))
        assertFalse(recorded, recorded.contains("gb-lon-wg-001"))
        assertFalse(recorded, recorded.contains("jp-tyo"))
    }
}
