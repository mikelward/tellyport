package tv.tellyport.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
class PhonePageLifecycleTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class TestOwner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test
    fun keepsPhoneEntryWhileAnotherAppIsInFrontAndStopsWhenItsPageCloses() {
        val owner = TestOwner().apply { registry.currentState = Lifecycle.State.RESUMED }
        var stops = 0
        var showPage by mutableStateOf(true)
        composeRule.setContent {
            if (showPage) CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                TellyportTheme {
                    SettingsScreen(
                        state = Samples.active(),
                        page = SettingsPage.PHONE,
                        onBack = {},
                        onRefresh = {},
                        onOpenDeveloperOptions = {},
                        onOpenAccessibilitySettings = {},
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
                        onResetDefaultProfiles = {},
                        onDismissBanner = {},
                        onStopPhoneEntry = { stops++ }
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(0, stops)

        // "Copy and open WG Tunnel": Tellyport goes to the background and comes back, and the
        // phone can still send the next config.
        composeRule.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
        composeRule.waitForIdle()
        assertEquals(0, stops)
        composeRule.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        composeRule.waitForIdle()
        assertEquals(0, stops)

        composeRule.runOnIdle { showPage = false }
        composeRule.waitForIdle()
        assertEquals(1, stops)
    }
}
