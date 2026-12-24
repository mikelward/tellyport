package tv.tellyport.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import tv.tellyport.R
import tv.tellyport.data.WireGuardServer
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.components.TellyportSelectableChip
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTextSize

/** The editor's WireGuard part: the profile's servers, tried in order, and a way to paste one more. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WireGuardServerList(
    servers: List<WireGuardServer>,
    onChange: (List<WireGuardServer>) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var pasteFailed by remember { mutableStateOf(false) }
    if (servers.isEmpty()) {
        Note(stringResource(R.string.wireguard_no_servers))
    } else {
        Label(stringResource(R.string.wireguard_server_list))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            servers.forEach { server ->
                TellyportSelectableChip(
                    label = "${server.name} ✕",
                    selected = true,
                    onClick = { onChange(servers - server) }
                )
            }
        }
    }
    TellyportSecondaryButton(
        text = stringResource(R.string.wireguard_paste_config),
        icon = Icons.Rounded.ContentPaste,
        onClick = {
            val pasted = clipboard.getText()?.text?.let { pastedServer(it, servers) }
            pasteFailed = pasted == null
            if (pasted != null) onChange(servers + pasted)
        }
    )
    if (pasteFailed) Note(stringResource(R.string.wireguard_no_config_on_clipboard), warning = true)
}

/**
 * A server from pasted config [text], named by its `# Name =` line or else numbered after
 * [existing]; null when it isn't a WireGuard config.
 */
internal fun pastedServer(
    text: String,
    existing: List<WireGuardServer>,
    isValid: (String) -> Boolean = { tv.tellyport.vpn.isValidWireGuardConfig(it) }
): WireGuardServer? {
    val config = text.trim()
    if (!config.contains("[Interface]", ignoreCase = true) || !isValid(config)) return null
    val named = config.lineSequence().firstOrNull()?.trim()
        ?.takeIf { it.startsWith("# Name =", ignoreCase = true) }
        ?.substringAfter('=')?.trim()?.ifEmpty { null }
    val taken = existing.mapTo(HashSet()) { it.name }
    val name = named?.takeIf { it !in taken }
        ?: generateSequence(existing.size + 1) { it + 1 }.map { "server-$it" }.first { it !in taken }
    return WireGuardServer(name, config)
}

@Composable
private fun Label(text: String) {
    Text(text = text, color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun Note(text: String, warning: Boolean = false) {
    Text(
        text = text,
        color = if (warning) TellyportColors.Warning else TellyportColors.TextSecondary,
        fontSize = TellyportTextSize.Secondary
    )
}
