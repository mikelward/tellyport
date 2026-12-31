package tv.tellyport.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PendingAdbCommandsTest {

    @Test
    fun onlyUnfinishedStepsCommandsAreListed() {
        val state = Samples.needsSetup()
        val permissions = state.permissionStatus
        assertEquals(
            listOf(permissions.adbCommand),
            pendingAdbCommands(state)
        )
        val mockDone = state.copy(permissionStatus = permissions.copy(isMockLocationAppSelected = true))
        assertEquals(emptyList<String>(), pendingAdbCommands(mockDone))
        assertEquals(emptyList<String>(), pendingAdbCommands(Samples.active()))
    }
}
