package tv.tellyport.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTextSize

/** A setting's title, what it does, and a switch, all flipped by pressing anywhere on the row. */
@Composable
fun TellyportSwitchRow(
    title: String,
    detail: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    // The whole row flips the switch, by touch or remote, and shows the remote's focus ring.
    TellyportClickableSurface(
        onClick = { onCheckedChange(!checked) },
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.5f)
            // The highlight reaches past the text, which lines up with the content around it.
            .layout { measurable, constraints ->
                val bleed = RowInset.roundToPx()
                val wider = constraints.copy(
                    minWidth = constraints.minWidth + 2 * bleed,
                    maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth + 2 * bleed else constraints.maxWidth
                )
                val placeable = measurable.measure(wider)
                layout(placeable.width - 2 * bleed, placeable.height) { placeable.place(-bleed, 0) }
            }
            .semantics(mergeDescendants = true) { toggleableState = ToggleableState(checked) },
        shape = RoundedCornerShape(12.dp),
        containerColor = Color.Transparent,
        contentColor = TellyportColors.TextPrimary,
        focusedContainerColor = TellyportColors.SurfaceFocused,
        focusedContentColor = Color.White,
        focusedBorder = BorderStroke(2.5.dp, TellyportColors.FocusRing),
        focusedScale = 1.01f,
        role = Role.Switch
    ) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = RowInset, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = title,
                color = TellyportColors.TextPrimary,
                fontSize = TellyportTextSize.Body,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = detail,
                color = TellyportColors.TextSecondary,
                fontSize = TellyportTextSize.Secondary
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            // The row handles the press, so the switch itself takes no focus of its own.
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = TellyportColors.OnPrimary,
                checkedTrackColor = TellyportColors.Primary
            )
        )
    }
    }
}


/** How far the row's highlight reaches past its text on each side. */
private val RowInset = 8.dp
