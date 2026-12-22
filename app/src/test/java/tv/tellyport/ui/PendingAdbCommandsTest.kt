package tv.tellyport.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PendingAdbCommandsTest {

    @Test
    fun onlyUnfinishedStepsCommandsAreListed() {
        val state = Samples.needsSetup()
        val permissions = state.permissionStatus
        assertEquals(
            listOf(permissions.adbCommand, permissions.adbAccessibilityCommand),
            pendingAdbCommands(state)
        )
        val mockDone = state.copy(permissionStatus = permissions.copy(isMockLocationAppSelected = true))
        assertEquals(listOf(permissions.adbAccessibilityCommand), pendingAdbCommands(mockDone))
        assertEquals(emptyList<String>(), pendingAdbCommands(Samples.active()))
    }
}
