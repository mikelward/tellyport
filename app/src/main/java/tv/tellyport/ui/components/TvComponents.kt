package tv.tellyport.ui.components

import tv.tellyport.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeveloperMode
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import tv.tellyport.location.MockLocationPermissionStatus
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTextSize

/**
 * Primary action button, for the remote, touch, mouse, keyboard and game controller alike.
 */
@Composable
fun TellyportPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    containerColor: Color = TellyportColors.Primary,
    contentColor: Color = TellyportColors.OnPrimary,
    enabled: Boolean = true
) {
    TellyportClickableSurface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.alpha(if (enabled) 1f else 0.5f),
        shape = RoundedCornerShape(12.dp),
        containerColor = containerColor,
        contentColor = contentColor,
        focusedContainerColor = Color.White,
        focusedContentColor = TellyportColors.Background,
        focusedBorder = BorderStroke(2.5.dp, TellyportColors.FocusRing),
        contentAlignment = Alignment.Center
    ) {
        ButtonContent(text = text, icon = icon, iconContentDescription = null, fontWeight = FontWeight.SemiBold, fontSize = TellyportTextSize.Body)
    }
}

/**
 * Secondary outlined button, for the remote, touch, mouse, keyboard and game controller alike.
 */
@Composable
fun TellyportSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    borderColor: Color = TellyportColors.BorderSubtle,
    contentColor: Color = TellyportColors.TextPrimary,
    enabled: Boolean = true,
    /** Spoken label for an icon-only button (empty [text]). */
    iconContentDescription: String? = null,
    /** A dot on the icon's corner: there's something new behind it. [iconContentDescription] says what. */
    iconDot: Boolean = false
) {
    TellyportClickableSurface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.alpha(if (enabled) 1f else 0.5f),
        shape = RoundedCornerShape(12.dp),
        containerColor = TellyportColors.SurfaceElevated,
        contentColor = contentColor,
        focusedContainerColor = TellyportColors.SurfaceFocused,
        focusedContentColor = Color.White,
        border = BorderStroke(1.dp, borderColor),
        focusedBorder = BorderStroke(2.5.dp, TellyportColors.FocusRing),
        contentAlignment = Alignment.Center
    ) {
        ButtonContent(text = text, icon = icon, iconContentDescription = iconContentDescription, fontWeight = FontWeight.Medium, fontSize = TellyportTextSize.Secondary, iconDot = iconDot)
    }
}

@Composable
private fun ButtonContent(
    text: String,
    icon: ImageVector?,
    iconContentDescription: String?,
    fontWeight: FontWeight,
    fontSize: TextUnit,
    iconDot: Boolean = false
) {
    Row(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Box {
                Icon(
                    imageVector = icon,
                    contentDescription = if (text.isEmpty()) iconContentDescription else null,
                    modifier = Modifier.size(16.dp)
                )
                if (iconDot) {
                    // Over the icon's corner, taking no room of its own.
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 4.dp, y = (-4).dp)
                            .size(8.dp)
                            .background(TellyportColors.Primary, CircleShape)
                    )
                }
            }
            if (text.isNotEmpty()) Spacer(Modifier.width(8.dp))
        }
        if (text.isNotEmpty()) {
            Text(
                text = text,
                fontWeight = fontWeight,
                fontSize = fontSize,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * A destructive action that takes two presses: the first turns the button red and shows
 * [confirmText], the second runs [onConfirm]. Moving focus away cancels, so a stray press on the
 * remote can't delete anything.
 */
@Composable
fun TellyportConfirmButton(
    text: String,
    confirmText: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconContentDescription: String? = null
) {
    var armed by remember { mutableStateOf(false) }
    TellyportSecondaryButton(
        text = if (armed) confirmText else text,
        icon = icon,
        iconContentDescription = iconContentDescription,
        onClick = {
            if (armed) {
                armed = false
                onConfirm()
            } else {
                armed = true
            }
        },
        contentColor = TellyportColors.Danger,
        borderColor = if (armed) TellyportColors.Danger else TellyportColors.BorderSubtle,
        modifier = modifier.onFocusChanged { if (!it.hasFocus) armed = false }
    )
}

/**
 * Focusable chip used for presets and backend toggles on TV & mobile.
 */
@Composable
fun TellyportSelectableChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** Shown before the label, such as an app's icon. */
    leading: (@Composable () -> Unit)? = null
) {
    TellyportClickableSurface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        containerColor = if (selected) TellyportColors.InfoContainer else TellyportColors.SurfaceElevated,
        contentColor = if (selected) TellyportColors.Primary else TellyportColors.TextSecondary,
        focusedContainerColor = TellyportColors.SurfaceFocused,
        focusedContentColor = Color.White,
        border = BorderStroke(
                    width = if (selected) 1.5.dp else 1.dp,
                    color = if (selected) TellyportColors.Primary else TellyportColors.BorderSubtle
                ),
        focusedBorder = BorderStroke(2.5.dp, TellyportColors.FocusRing),
        focusedScale = 1.04f
    ) {
        if (leading == null) {
            Text(
                text = label,
                fontSize = TellyportTextSize.Secondary,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                maxLines = 1
            )
        } else {
            Row(
                modifier = Modifier.padding(start = 8.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                leading()
                Text(
                    text = label,
                    fontSize = TellyportTextSize.Secondary,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1
                )
            }
        }
    }
}

/**
 * Compact status indicator pill (e.g., VPN Connected / Mock Location Active).
 */
@Composable
fun StatusPill(
    label: String,
    active: Boolean,
    activeColor: Color = TellyportColors.Success,
    activeContainer: Color = TellyportColors.SuccessContainer,
    modifier: Modifier = Modifier,
    /** Says what the label is about, in place of a prefix: the label is then shorter. */
    icon: ImageVector? = null,
    /** What a screen reader says, when [icon] stands in for words. */
    description: String? = null
) {
    Row(
        modifier = modifier
            .then(
                if (description != null) {
                    Modifier.clearAndSetSemantics { contentDescription = description }
                } else {
                    Modifier
                }
            )
            .clip(RoundedCornerShape(999.dp))
            .background(if (active) activeContainer else TellyportColors.SurfaceElevated)
            .padding(horizontal = if (icon != null) 10.dp else 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (icon != null) 6.dp else 8.dp)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (active) activeColor else TellyportColors.TextMuted,
                modifier = Modifier.size(16.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (active) activeColor else TellyportColors.TextMuted)
            )
        }
        Text(
            text = label,
            color = if (active) TellyportColors.TextPrimary else TellyportColors.TextSecondary,
            fontSize = TellyportTextSize.Secondary,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Small informational badge for VPN backend or Target App on profile cards.
 */
@Composable
fun InfoBadge(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(containerColor)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(
            text = text,
            color = contentColor,
            fontSize = TellyportTextSize.Label,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Shown on the main screen until the required setup steps are done. */
@Composable
fun SetupNeededBanner(
    done: Int,
    total: Int,
    onOpenSetup: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(TellyportColors.WarningContainer)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Rounded.Warning,
            contentDescription = null,
            tint = TellyportColors.Warning,
            modifier = Modifier.size(24.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.finish_setup),
                color = TellyportColors.TextPrimary,
                fontSize = TellyportTextSize.Body,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.of_steps_done_tellyport_can_t, done, total),
                color = TellyportColors.TextSecondary,
                fontSize = TellyportTextSize.Secondary
            )
        }
        TellyportPrimaryButton(
            text = stringResource(R.string.set_up),
            onClick = onOpenSetup,
            containerColor = TellyportColors.Warning,
            contentColor = TellyportColors.Background
        )
    }
}
