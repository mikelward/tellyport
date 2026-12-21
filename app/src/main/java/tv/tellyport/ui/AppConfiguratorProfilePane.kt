package tv.tellyport.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PublicOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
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
import java.util.Locale
import tv.tellyport.R
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTextSize

@Composable
internal fun ProfileSelectorPane(
    selectedApp: ConfigurableAppEntry?,
    profiles: List<RegionalProfile>,
    showSelectedAppHeader: Boolean,
    firstOptionFocusRequester: FocusRequester,
    onAssignProfile: (String?) -> Unit,
    onEditProfile: (RegionalProfile) -> Unit,
    onCreateProfile: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(16.dp))
            .background(TellyportColors.Surface)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (selectedApp == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(R.string.select_an_app_from_the_list),
                    color = TellyportColors.TextSecondary,
                    fontSize = TellyportTextSize.Body
                )
            }
            return
        }

        if (showSelectedAppHeader) {
            // Selected app summary header (shown in single-pane compact mode where the list is hidden)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(TellyportColors.Background)
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                AppIconOrMonogram(
                    packageName = selectedApp.packageName,
                    label = selectedApp.label,
                    isInstalled = selectedApp.isInstalled,
                    modifier = Modifier.size(40.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = selectedApp.label,
                        color = TellyportColors.TextPrimary,
                        fontSize = TellyportTextSize.Body,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = selectedApp.packageName,
                        color = TellyportColors.TextMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = TellyportTextSize.Label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Text(
            text = if (showSelectedAppHeader) {
                stringResource(R.string.connection_profile_vpn_country)
            } else {
                stringResource(R.string.profile_for, selectedApp.label)
            },
            color = TellyportColors.TextSecondary,
            fontSize = TellyportTextSize.Secondary,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Option 0: Direct / No VPN (unmapped)
            item(key = "direct-unmapped") {
                DirectOptionCard(
                    selected = selectedApp.assignedProfile == null,
                    modifier = Modifier.focusRequester(firstOptionFocusRequester),
                    onClick = { onAssignProfile(null) }
                )
            }

            // Options 1..N: Each configured RegionalProfile
            items(profiles, key = { it.id }) { profile ->
                ProfileOptionCard(
                    profile = profile,
                    selected = selectedApp.assignedProfile?.id == profile.id,
                    onClick = { onAssignProfile(profile.id) }
                )
            }
        }

        // Quick profile edit/create footer (omit redundant New Profile button in wide mode when
        // profiles already exist and the app is unmapped, since New Profile is in the top bar)
        val assigned = selectedApp.assignedProfile
        val showNewProfileFooter = showSelectedAppHeader || profiles.isEmpty() || assigned != null
        if (assigned != null || showNewProfileFooter) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (assigned != null) {
                    TellyportSecondaryButton(
                        text = stringResource(R.string.edit_2, assigned.name),
                        icon = Icons.Rounded.Edit,
                        onClick = { onEditProfile(assigned) },
                        modifier = Modifier.weight(1f)
                    )
                }
                if (showNewProfileFooter) {
                    TellyportSecondaryButton(
                        text = stringResource(R.string.new_profile_2),
                        icon = Icons.Rounded.Add,
                        onClick = onCreateProfile,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun DirectOptionCard(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(12.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) TellyportColors.InfoContainer else TellyportColors.SurfaceElevated,
            contentColor = TellyportColors.TextPrimary,
            focusedContainerColor = TellyportColors.SurfaceFocused,
            focusedContentColor = Color.White
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(
                border = BorderStroke(
                    width = if (selected) 2.dp else 1.dp,
                    color = if (selected) TellyportColors.Primary else TellyportColors.BorderSubtle
                ),
                shape = RoundedCornerShape(12.dp)
            ),
            focusedBorder = Border(
                border = BorderStroke(2.5.dp, TellyportColors.FocusRing),
                shape = RoundedCornerShape(12.dp)
            )
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.PublicOff,
                contentDescription = null,
                tint = if (selected) TellyportColors.Primary else TellyportColors.TextMuted,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.direct_no_vpn_unmapped),
                    color = TellyportColors.TextPrimary,
                    fontSize = TellyportTextSize.Body,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(R.string.launch_normally_without_tellyport_interception),
                    color = TellyportColors.TextSecondary,
                    fontSize = TellyportTextSize.Label
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = stringResource(R.string.selected),
                    tint = TellyportColors.Primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun ProfileOptionCard(
    profile: RegionalProfile,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isUnconfigured = profile.vpnBackend == VpnBackend.UNCONFIGURED
    val backendDetail = buildString {
        append(profile.vpnBackend.displayName)
        if (!profile.tunnelName.isNullOrBlank()) {
            append(" • ")
            append(profile.tunnelName)
        }
    }

    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = ClickableSurfaceDefaults.shape(shape = RoundedCornerShape(12.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) TellyportColors.InfoContainer else TellyportColors.SurfaceElevated,
            contentColor = TellyportColors.TextPrimary,
            focusedContainerColor = TellyportColors.SurfaceFocused,
            focusedContentColor = Color.White
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(
                border = BorderStroke(
                    width = if (selected) 2.dp else 1.dp,
                    color = if (selected) TellyportColors.Primary else TellyportColors.BorderSubtle
                ),
                shape = RoundedCornerShape(12.dp)
            ),
            focusedBorder = Border(
                border = BorderStroke(2.5.dp, TellyportColors.FocusRing),
                shape = RoundedCornerShape(12.dp)
            )
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (selected) TellyportColors.Primary else TellyportColors.Background)
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = profile.regionCode.ifBlank { "??" },
                    color = if (selected) TellyportColors.OnPrimary else TellyportColors.Primary,
                    fontSize = TellyportTextSize.Secondary,
                    fontWeight = FontWeight.Bold
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = profile.name,
                        color = TellyportColors.TextPrimary,
                        fontSize = TellyportTextSize.Body,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (isUnconfigured) {
                        Icon(
                            imageVector = Icons.Rounded.Warning,
                            contentDescription = stringResource(R.string.vpn_backend_unconfigured),
                            tint = TellyportColors.Warning,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                Text(
                    text = if (isUnconfigured) {
                        stringResource(R.string.vpn_not_configured_yet_edit_profile)
                    } else {
                        String.format(
                            Locale.US,
                            "%s • %.3f, %.3f",
                            backendDetail,
                            profile.latitude,
                            profile.longitude
                        )
                    },
                    color = if (isUnconfigured) TellyportColors.Warning else TellyportColors.TextSecondary,
                    fontSize = TellyportTextSize.Label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = stringResource(R.string.selected),
                    tint = TellyportColors.Primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}
