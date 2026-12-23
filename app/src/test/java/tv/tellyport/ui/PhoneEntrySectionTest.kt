package tv.tellyport.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneEntrySectionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun show(wifiName: String?) = composeRule.setContent {
        TellyportTheme {
            PhoneEntrySection(
                phoneEntry = PhoneEntryState.Running(url = "http://192.168.1.20:41871/token", wifiName = wifiName),
                pendingBackup = null,
                onStart = {},
                onStop = {},
                onConfirmBackup = {},
                onDiscardBackup = {}
            )
        }
    }

    @Test
    fun afterCopyingAConfig_offersTheNextStep() {
        val london = tv.tellyport.phone.WireGuardConfigFile("gb-lon-wg-001.conf", "[Interface]")
        val tokyo = tv.tellyport.phone.WireGuardConfigFile("jp-tyo-wg-001.conf", "[Interface]")
        var used: tv.tellyport.phone.WireGuardConfigFile? = null
        composeRule.setContent {
            TellyportTheme {
                PhoneEntrySection(
                    phoneEntry = PhoneEntryState.Off,
                    pendingBackup = null,
                    receivedConfigs = listOf(london, tokyo),
                    copiedConfigs = setOf(london.fileName),
                    onStart = {},
                    onStop = {},
                    onConfirmBackup = {},
                    onDiscardBackup = {},
                    onUseConfigInProfile = { used = it }
                )
            }
        }
        composeRule.onNodeWithText("Next: use jp-tyo-wg-001 in a profile").assertDoesNotExist()
        composeRule.onNodeWithText("Next: use gb-lon-wg-001 in a profile").performClick()
        org.junit.Assert.assertEquals(london, used)
    }

    @Test
    fun namesTheTvsWifi() {
        show(wifiName = "Sample Home Wi-Fi")
        composeRule.onNodeWithText("Wi-Fi network “Sample Home Wi-Fi”", substring = true).assertExists()
    }

    @Test
    fun withoutAWifiName_saysTheSameWifi() {
        show(wifiName = null)
        composeRule.onNodeWithText("on the same Wi-Fi", substring = true).assertExists()
    }
}
