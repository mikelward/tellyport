package tv.tellyport.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SetupScreenPhoneEntryLifecycleTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class TestOwner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test
    fun stopsPhoneEntryWhenSetupGoesToTheBackground() {
        val owner = TestOwner().apply { registry.currentState = Lifecycle.State.RESUMED }
        var stops = 0
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                TellyportTheme {
                    SetupScreen(
                        state = Samples.active(),
                        onBack = {},
                        onRefresh = {},
                        onOpenDeveloperOptions = {},
                        onOpenAccessibilitySettings = {},
                        onCopyCommand = { _, _ -> },
                        onRequestLocationPermission = {},
                        onRequestNotificationPermission = {},
                        onRequestShizukuPermission = {},
                        onOpenShizuku = {},
                        onOpenTailscale = {},
                        onOpenWgTunnel = {},
                        onSaveWgRemoteControlKey = {},
                        onUpdateAutoDisconnect = { _, _ -> },
                        onToggleVerifyEgressCountry = {},
                        onSignInEmbeddedTailscale = {},
                        onSignOutEmbeddedTailscale = {},
                        onTestTailscaleConnect = {},
                        onTestTailscaleDisconnect = {},
                        onExportProfilesBackup = {},
                        onImportProfilesBackup = {},
                        onResetDefaultProfiles = {},
                        onDismissBanner = {},
                        onStopPhoneEntry = { stops++ }
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(0, stops)

        composeRule.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
        composeRule.waitForIdle()
        assertEquals(1, stops)
    }
}
