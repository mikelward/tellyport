package tv.tellyport.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.WireGuardServer
import tv.tellyport.phone.PhoneEntryFor
import tv.tellyport.ui.theme.TellyportTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class ProfileEditorWireGuardPhoneTest {

    @get:Rule
    val rule = createComposeRule()

    private val starts = mutableStateListOf<PhoneEntryFor>()
    private val saved = mutableListOf<RegionalProfile>()
    private var phone by mutableStateOf<PhoneEntryState>(PhoneEntryState.Off)
    private var sent by mutableStateOf(emptyList<WireGuardServer>())
    private var uploadClicks = 0
    private var uploadMessage by mutableStateOf<String?>(null)
    private val first = WireGuardServer("gb-lon-wg-001", "[Interface]\n# one")

    private fun open(
        servers: List<WireGuardServer> = emptyList(),
        serverProviders: Map<String, String> = emptyMap()
    ) {
        val london = Samples.profiles()[1].copy(
            vpnBackend = if (servers.isEmpty()) VpnBackend.NONE else VpnBackend.WIREGUARD,
            tunnelName = null, servers = servers
        )
        rule.setContent {
            TellyportTheme {
                ProfileEditorScreen(
                    existingProfile = london,
                    allProfiles = Samples.profiles(),
                    installedApps = Samples.apps(),
                    onSave = { saved += it },
                    onCancel = {},
                    phoneEntry = phone,
                    onStartPhoneEntry = {
                        starts += it
                        phone = PhoneEntryState.Running("http://192.168.1.20:41871/example")
                    },
                    onStopPhoneEntry = { phone = PhoneEntryState.Off },
                    serversFromPhone = sent,
                    onTookServersFromPhone = { sent = sent - it.toSet() },
                    wireGuardUploadMessage = uploadMessage,
                    onUploadConfigFiles = { uploadClicks++ },
                    serverProviders = serverProviders
                )
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun choosingWireGuard_showsTheCode_andLeavingItStopsThePage() {
        open()
        rule.onNodeWithText("WireGuard").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf(PhoneEntryFor.PROFILE_CONFIGS), starts.toList())
        rule.onNodeWithText("http://192.168.1.20:41871/example").performScrollTo().assertExists()

        rule.onNodeWithText("No VPN").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(PhoneEntryState.Off, phone)
    }

    @Test
    fun serversThePhoneSends_areAddedToTheOpenProfile() {
        open(listOf(first))
        // It has a server already, so the page waits to be asked for.
        assertEquals(0, starts.size)
        rule.onNodeWithText("Send from phone").performScrollTo().performClick()

        sent = listOf(first, WireGuardServer("gb-lon-wg-001", "[Interface]\n# two"))
        rule.waitForIdle()
        assertEquals(emptyList<WireGuardServer>(), sent)
        rule.onAllNodesWithText("Save").onFirst().performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("gb-lon-wg-001", "gb-lon-wg-001-2"), saved.single().servers.map { it.name })
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun onAPhone_showsUploadConfigFileInsteadOfQrCode() {
        open()
        rule.onNodeWithText("WireGuard").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(0, starts.size)
        rule.onNodeWithText("Send from phone").assertDoesNotExist()
        rule.onNodeWithText("Upload config file").performScrollTo().performClick()
        assertEquals(1, uploadClicks)

        uploadMessage = "bad.conf isn't a valid WireGuard config."
        rule.waitForIdle()
        rule.onNodeWithText("bad.conf isn't a valid WireGuard config.").performScrollTo().assertExists()
    }

    @Test
    @Config(qualifiers = "w1280dp-h720dp-desk-xhdpi")
    fun onADesktop_showsUploadConfigFileInsteadOfQrCode() {
        open()
        rule.onNodeWithText("WireGuard").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(0, starts.size)
        rule.onNodeWithText("Send from phone").assertDoesNotExist()
        rule.onNodeWithText("Upload config file").performScrollTo().performClick()
        assertEquals(1, uploadClicks)
    }

    @Test
    fun serverRows_showObservedProviderWhenKnown_andIgnoreReplacedConfigWithSameName() {
        val second = WireGuardServer("gb-lon-wg-002", "[Interface]\n# two")
        val replacedFirst = WireGuardServer("gb-lon-wg-001", "[Interface]\n# replacement")
        open(
            servers = listOf(first, second),
            serverProviders = mapOf(tv.tellyport.data.wireGuardConfigKey(first.config) to "M247")
        )
        rule.onNodeWithText("gb-lon-wg-001 · M247").performScrollTo().assertExists()
        rule.onNodeWithText("gb-lon-wg-002").performScrollTo().assertExists()

        // A different config reusing the same name must not inherit the old config's provider.
        assertEquals(
            "gb-lon-wg-001",
            wireGuardServerChipLabel(
                replacedFirst.name,
                mapOf(tv.tellyport.data.wireGuardConfigKey(first.config) to "M247")[
                    tv.tellyport.data.wireGuardConfigKey(replacedFirst.config)
                ]
            )
        )
    }

    @Test
    fun renamingServerInline_updatesItsNameOnSave_andRejectsDuplicates() {
        val second = WireGuardServer("gb-lon-wg-002", "[Interface]\n# two")
        open(servers = listOf(first, second))

        rule.onNode(androidx.compose.ui.test.hasContentDescription("Rename gb-lon-wg-001"))
            .performScrollTo()
            .performClick()
        rule.waitForIdle()

        // Duplicate name shows a warning and keeps the existing name.
        val nameField = androidx.compose.ui.test.hasSetTextAction() and androidx.compose.ui.test.hasText("Server name")
        rule.onNode(nameField)
            .performScrollTo()
            .performTextReplacement("gb-lon-wg-002")
        rule.waitForIdle()
        rule.onNodeWithText("Another server already has that name.").performScrollTo().assertExists()

        // Unique name renames the server cleanly.
        rule.onNode(nameField)
            .performTextReplacement("Sam's home")
        rule.waitForIdle()
        rule.onNodeWithText("Rename").performScrollTo().performClick()
        rule.waitForIdle()

        rule.onAllNodesWithText("Save").onFirst().performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("Sam's home", "gb-lon-wg-002"), saved.single().servers.map { it.name })
        assertEquals(first.config, saved.single().servers.first().config)
    }

    @Test
    fun removingServer_removesOnlyThatServer() {
        val second = WireGuardServer("gb-lon-wg-002", "[Interface]\n# two")
        open(servers = listOf(first, second))
        rule.onNode(androidx.compose.ui.test.hasContentDescription("Remove gb-lon-wg-001"))
            .performScrollTo()
            .performClick()
        rule.waitForIdle()
        rule.onAllNodesWithText("Save").onFirst().performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("gb-lon-wg-002"), saved.single().servers.map { it.name })
    }
}
