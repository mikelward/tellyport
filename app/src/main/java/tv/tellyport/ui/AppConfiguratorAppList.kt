package tv.tellyport.ui

import com.mikelward.androidlog.safe
import tv.tellyport.log.TellyportLog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tv.tellyport.R
import tv.tellyport.data.VpnBackend
import tv.tellyport.ui.components.InfoBadge
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTextSize

@Composable
internal fun AppListPane(
    entries: List<ConfigurableAppEntry>,
    selectedPackageName: String?,
    isLoading: Boolean,
    hasActiveFilter: Boolean,
    firstItemFocusRequester: FocusRequester,
    onSelectApp: (ConfigurableAppEntry) -> Unit,
    onClearFilter: () -> Unit
) {
    if (isLoading) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(16.dp))
                .background(TellyportColors.Surface),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = stringResource(R.string.scanning_installed_apps),
                color = TellyportColors.TextSecondary,
                fontSize = TellyportTextSize.Body
            )
        }
        return
    }

    if (entries.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(16.dp))
                .background(TellyportColors.Surface)
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Rounded.Apps,
                contentDescription = null,
                tint = TellyportColors.TextMuted,
                modifier = Modifier.size(40.dp)
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = if (hasActiveFilter) {
                    stringResource(R.string.no_apps_match_your_current_filter)
                } else {
                    stringResource(R.string.no_launchable_apps_were_discovered_on)
                },
                color = TellyportColors.TextSecondary,
                fontSize = TellyportTextSize.Body
            )
            if (hasActiveFilter) {
                Spacer(Modifier.height(16.dp))
                TellyportSecondaryButton(
                    text = stringResource(R.string.reset_filter),
                    icon = Icons.Rounded.Clear,
                    onClick = onClearFilter
                )
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(entries, key = { it.packageName }) { entry ->
            val isFirst = entries.firstOrNull()?.packageName == entry.packageName
            AppRowCard(
                entry = entry,
                isSelected = entry.packageName == selectedPackageName,
                modifier = if (isFirst) Modifier.focusRequester(firstItemFocusRequester) else Modifier,
                onClick = { onSelectApp(entry) }
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun AppRowCard(
    entry: ConfigurableAppEntry,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val profile = entry.assignedProfile
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(12.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (isSelected) TellyportColors.InfoContainer else TellyportColors.Surface,
            contentColor = TellyportColors.TextPrimary,
            focusedContainerColor = TellyportColors.SurfaceFocused,
            focusedContentColor = Color.White
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(
                border = BorderStroke(
                    width = if (isSelected) 2.dp else 1.dp,
                    color = if (isSelected) TellyportColors.Primary else TellyportColors.BorderSubtle
                ),
                shape = RoundedCornerShape(12.dp)
            ),
            focusedBorder = Border(
                border = BorderStroke(2.5.dp, TellyportColors.FocusRing),
                shape = RoundedCornerShape(12.dp)
            )
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.015f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AppIconOrMonogram(
                packageName = entry.packageName,
                label = entry.label,
                isInstalled = entry.isInstalled,
                modifier = Modifier.size(40.dp)
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = entry.label,
                        color = TellyportColors.TextPrimary,
                        fontSize = TellyportTextSize.Body,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    entry.tag?.let { tag ->
                        InfoBadge(
                            text = tag,
                            containerColor = TellyportColors.InfoContainer,
                            contentColor = TellyportColors.Primary
                        )
                    }
                    if (!entry.isInstalled) {
                        InfoBadge(
                            text = stringResource(R.string.not_installed),
                            containerColor = TellyportColors.Background,
                            contentColor = TellyportColors.TextMuted
                        )
                    }
                }
                // The package name is noise unless it's all that tells two apps apart.
                if (entry.showPackage) {
                    Text(
                        text = entry.packageName,
                        color = TellyportColors.TextMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = TellyportTextSize.Label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (profile != null) {
                val badgeColor = when (profile.vpnBackend) {
                    VpnBackend.UNCONFIGURED -> TellyportColors.WarningContainer
                    VpnBackend.NONE -> TellyportColors.InfoContainer
                    else -> TellyportColors.SuccessContainer
                }
                val badgeTextColor = when (profile.vpnBackend) {
                    VpnBackend.UNCONFIGURED -> TellyportColors.Warning
                    VpnBackend.NONE -> TellyportColors.Primary
                    else -> TellyportColors.Success
                }
                InfoBadge(
                    text = "${profile.regionCode} • ${profile.name} • ${profile.vpnBackend.displayName}",
                    containerColor = badgeColor,
                    contentColor = badgeTextColor
                )
            } else {
                InfoBadge(
                    text = stringResource(R.string.direct),
                    containerColor = TellyportColors.Background,
                    contentColor = TellyportColors.TextMuted
                )
            }
        }
    }
}

@Composable
internal fun AppIconOrMonogram(
    packageName: String,
    label: String,
    isInstalled: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val appIcon by produceState<ImageBitmap?>(initialValue = null, packageName, isInstalled) {
        value = if (isInstalled) {
            withContext(Dispatchers.IO) { loadAppIconBitmap(context, packageName) }
        } else {
            null
        }
    }

    if (appIcon != null) {
        Image(
            bitmap = appIcon!!,
            contentDescription = null,
            modifier = modifier.clip(RoundedCornerShape(12.dp))
        )
    } else {
        val initials = remember(label, packageName) {
            val source = label.trim().ifEmpty { packageName }
            source.split(Regex("[\\s._-]+"))
                .filter { it.isNotEmpty() }
                .take(2)
                .joinToString("") { it.first().uppercaseChar().toString() }
                .ifEmpty { "?" }
        }
        val accentPalette = listOf(
            Color(0xFF1E3A5F),
            Color(0xFF28355E),
            Color(0xFF1D4347),
            Color(0xFF3E2C59),
            Color(0xFF423526)
        )
        val containerColor = accentPalette[(packageName.hashCode() and Int.MAX_VALUE) % accentPalette.size]

        Box(
            modifier = modifier
                .clip(RoundedCornerShape(12.dp))
                .background(containerColor),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = initials,
                color = TellyportColors.TextPrimary,
                fontSize = TellyportTextSize.Secondary,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

internal fun loadAppIconBitmap(context: Context, packageName: String): ImageBitmap? {
    return try {
        val rawDrawable = context.packageManager.getApplicationIcon(packageName)
        val drawable = rawDrawable.constantState?.newDrawable()?.mutate() ?: rawDrawable
        val sizePx = 96
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        bitmap.asImageBitmap()
    } catch (ex: Throwable) {
        // Fall back to the monogram badge when an app icon cannot be loaded or rendered.
        TellyportLog.event("apps: Failed to load app icon bitmap: %s", safe(ex.javaClass.simpleName))
        null
    }
}
