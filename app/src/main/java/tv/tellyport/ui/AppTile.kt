package tv.tellyport.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import java.util.Locale
import tv.tellyport.ui.components.TellyportClickableSurface
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTextSize

/** The flag's share of the icon's edge, as Type Launcher's country badge. */
private const val FLAG_BADGE_FRACTION = 0.40f

/**
 * The flag emoji for a two-letter country code, or null for anything else. "UK", as profiles and
 * app names write it, is the flag of "GB".
 */
internal fun countryFlag(code: String?): String? {
    val upper = code?.trim()?.uppercase(Locale.US) ?: return null
    if (upper.length != 2 || upper.any { it !in 'A'..'Z' }) return null
    val iso = if (upper == "UK") "GB" else upper
    return iso.map { Character.toChars(0x1F1E6 + (it - 'A')).concatToString() }.joinToString("")
}

/** An app's icon, with its country's flag in the corner when that's what tells it apart. */
@Composable
internal fun AppIconWithFlag(
    packageName: String,
    label: String,
    isInstalled: Boolean,
    flag: String?,
    size: Dp,
    modifier: Modifier = Modifier
) {
    Box(modifier.size(size)) {
        AppIconOrMonogram(packageName, label, isInstalled, Modifier.size(size))
        if (flag != null) FlagBadge(flag, size)
    }
}

@Composable
private fun BoxScope.FlagBadge(flag: String, iconSize: Dp) {
    val badge = iconSize * FLAG_BADGE_FRACTION
    // Through the density, so the flag keeps to its box at large font sizes.
    val flagSp = with(LocalDensity.current) { (badge - 2.dp).toSp() }
    Box(Modifier.align(Alignment.BottomStart).size(badge), contentAlignment = Alignment.Center) {
        Text(text = flag, fontSize = flagSp, lineHeight = flagSp, textAlign = TextAlign.Center)
    }
}

/**
 * Whether an app's tile names it: when its name tells it apart from a same-named app by more than
 * the country its flag shows, such as a package name when two share a country too.
 */
internal fun appTileShowsName(appNames: AppNames, packageName: String): Boolean {
    val tag = appNames.tag(packageName)
    val name = appNames.name(packageName)
    val label = appNames.label(packageName)
    return name != label && (countryFlag(tag) == null || name != "$label ($tag)")
}

/**
 * A button that opens an app: its icon, flagged when the flag tells it apart, and its name only
 * when nothing else does.
 */
@Composable
internal fun AppTile(
    packageName: String,
    appNames: AppNames,
    isInstalled: Boolean,
    description: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val flag = countryFlag(appNames.tag(packageName))
    val name = appNames.name(packageName)
    val showName = appTileShowsName(appNames, packageName)
    TellyportClickableSurface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.semantics { contentDescription = description },
        shape = RoundedCornerShape(12.dp),
        containerColor = TellyportColors.SurfaceElevated,
        contentColor = TellyportColors.TextPrimary,
        focusedContainerColor = TellyportColors.SurfaceFocused,
        focusedContentColor = Color.White,
        border = BorderStroke(1.dp, TellyportColors.BorderSubtle),
        focusedBorder = BorderStroke(2.5.dp, TellyportColors.FocusRing),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AppIconWithFlag(packageName, appNames.label(packageName), isInstalled, flag, size = 40.dp)
            if (showName) {
                Text(
                    text = name,
                    fontSize = TellyportTextSize.Secondary,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = 8.dp)
                )
            }
        }
    }
}
