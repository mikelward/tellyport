package tv.tellyport.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WgTunnelKeyTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val saved = mutableListOf<String>()
    private val key = "3f2b8c1e-9a4d-4e6f-8b7a-1c2d3e4f5a6b"

    private fun copy(text: String) {
        val clipboard = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("", text))
    }

    /** Whether Tellyport's window has focus; false while the owner is in WG Tunnel. */
    private var windowFocused by mutableStateOf(true)

    private fun show() {
        composeRule.setContent {
            val real = LocalWindowInfo.current
            val window = remember {
                object : WindowInfo {
                    override val isWindowFocused: Boolean get() = windowFocused
                    override val containerSize: IntSize get() = real.containerSize
                }
            }
            CompositionLocalProvider(LocalWindowInfo provides window) {
            TellyportTheme {
                SettingsScreen(
                    state = Samples.needsSetup().copy(wgTunnelInstalled = true),
                    page = SettingsPage.VPN,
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
                    onSaveWgRemoteControlKey = { saved += it },
                    onUpdateAutoDisconnect = { _, _ -> },
                    onToggleVerifyEgressCountry = {},
                    onSignInEmbeddedTailscale = {},
                    onSignOutEmbeddedTailscale = {},
                    onTestTailscaleConnect = {},
                    onTestTailscaleDisconnect = {},
                    onResetDefaultProfiles = {},
                    onDismissBanner = {}
                )
            }
            }
        }
        composeRule.waitForIdle()
    }

    private fun press(label: String) {
        composeRule.onNodeWithText(label).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
    }

    @Test
    fun pasteKey_savesTheKeyWgTunnelCopied() {
        copy("  $key\n")
        show()
        press("Paste key")
        assertEquals(listOf(key), saved)
    }

    @Test
    fun pasteKey_leavesOtherClipboardTextAlone_andSaysWhatToCopy() {
        copy("[Interface]\nPrivateKey = not-a-remote-key")
        show()
        press("Paste key")
        assertEquals(emptyList<String>(), saved)
        composeRule.onNodeWithText("The clipboard doesn't hold a WG Tunnel key", substring = true).assertExists()
    }

    @Test
    fun comingBackFromWgTunnel_savesTheCopiedKeyUnasked() {
        show()
        press("Open WG Tunnel")
        // Still focused for a moment after the press: nothing is read yet.
        assertEquals(emptyList<String>(), saved)
        windowFocused = false
        composeRule.waitForIdle()
        // In WG Tunnel the owner selects Remote key, then comes back.
        copy(key)
        windowFocused = true
        composeRule.waitForIdle()
        assertEquals(listOf(key), saved)
    }
}
