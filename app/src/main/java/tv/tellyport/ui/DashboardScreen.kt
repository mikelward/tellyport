package tv.tellyport.ui

import tv.tellyport.R
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.LocationCity
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Text
import tv.tellyport.BuildConfig
import tv.tellyport.data.ProfilePresets
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.ui.components.InfoBadge
import tv.tellyport.ui.components.SetupNeededBanner
import tv.tellyport.ui.components.StatusPill
import tv.tellyport.ui.components.TellyportConfirmButton
import tv.tellyport.ui.components.TellyportPrimaryButton
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.vpn.ActivationProgress
import tv.tellyport.vpn.InferredVpnBackend
import java.util.Locale
import tv.tellyport.ui.theme.TellyportTextSize

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(
    state: TellyportUiState,
    onActivateProfile: (RegionalProfile) -> Unit,
    onDisconnectAll: () -> Unit,
    onOpenAppConfigurator: () -> Unit,
    onOpenWorldCityPicker: () -> Unit,
    onCreateProfile: () -> Unit,
    onEditProfile: (RegionalProfile) -> Unit,
    onDeleteProfile: (RegionalProfile) -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenPlayStore: () -> Unit = {},
    onDismissUpdateBanner: () -> Unit = {},
    onDismissBanner: () -> Unit
) {
    val resources = LocalResources.current
    val isAnyActive = state.mockLocationStatus.isActive ||
        state.vpnState.isConnected ||
        state.activeSession != null

    val mappedAppsCount = state.profiles.flatMap { it.mappedPackages }.distinct().size

    val activeProfileName = state.activeSession?.let { session ->
        state.profiles.firstOrNull { it.id == session.profileId }?.name
    } ?: state.mockLocationStatus.activeProfileName

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 312.dp),
        modifier = Modifier
            .fillMaxSize()
            .background(TellyportColors.Background),
        contentPadding = PaddingValues(horizontal = 28.dp, vertical = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Header & Live Telemetry Status Pills
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(TellyportColors.InfoContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Public,
                                contentDescription = null,
                                tint = TellyportColors.Primary,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Text(
                            text = stringResource(R.string.app_name),
                            color = TellyportColors.TextPrimary,
                            fontSize = TellyportTextSize.Title,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StatusPill(
                            label = formatVpnPillLabel(state),
                            active = state.vpnState.isConnected,
                            activeColor = TellyportColors.Success,
                            activeContainer = TellyportColors.SuccessContainer
                        )
                        StatusPill(
                            label = formatLocationPillLabel(state, activeProfileName),
                            active = state.mockLocationStatus.isActive,
                            activeColor = TellyportColors.Primary,
                            activeContainer = TellyportColors.InfoContainer
                        )
                        StatusPill(
                            label = if (state.permissionStatus.isAccessibilityEnabled) {
                                stringResource(R.string.auto_switch_on)
                            } else {
                                stringResource(R.string.auto_switch_off)
                            },
                            active = state.permissionStatus.isAccessibilityEnabled,
                            activeColor = TellyportColors.Success,
                            activeContainer = TellyportColors.SuccessContainer
                        )
                    }
                }

                // Global Toolbar Actions (D-Pad friendly row)
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    TellyportPrimaryButton(
                        text = if (mappedAppsCount > 0) stringResource(R.string.apps, mappedAppsCount) else stringResource(R.string.apps_2),
                        icon = Icons.Rounded.Apps,
                        onClick = onOpenAppConfigurator
                    )
                    TellyportSecondaryButton(
                        text = stringResource(R.string.world_cities),
                        icon = Icons.Rounded.LocationCity,
                        onClick = onOpenWorldCityPicker
                    )
                    TellyportSecondaryButton(
                        text = stringResource(R.string.setup),
                        icon = Icons.Rounded.Build,
                        onClick = onOpenDiagnostics
                    )
                    TellyportPrimaryButton(
                        text = stringResource(R.string.stop_all),
                        icon = Icons.Rounded.PowerSettingsNew,
                        onClick = onDisconnectAll,
                        containerColor = if (isAnyActive) TellyportColors.Danger else TellyportColors.SurfaceElevated,
                        contentColor = if (isAnyActive) Color.White else TellyportColors.TextSecondary
                    )
                }
            }
        }

        val setup = setupProgress(state)
        if (!setup.isComplete || state.mockLocationStatus.mockPermissionDenied) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                SetupNeededBanner(done = setup.done, total = setup.total, onOpenSetup = onOpenDiagnostics)
            }
        }

        // Available Play Store update banner
        val availableUpdate = state.availableUpdate
        if (availableUpdate != null) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(TellyportColors.InfoContainer)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SystemUpdate,
                            contentDescription = null,
                            tint = TellyportColors.Primary,
                            modifier = Modifier.size(24.dp)
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.update_available_title, availableUpdate.tagName),
                                color = TellyportColors.TextPrimary,
                                fontSize = TellyportTextSize.Body,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(R.string.update_available_detail, BuildConfig.VERSION_CODE),
                                color = TellyportColors.TextSecondary,
                                fontSize = TellyportTextSize.Secondary
                            )
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TellyportPrimaryButton(
                            text = stringResource(R.string.update_in_play_store),
                            icon = Icons.Rounded.SystemUpdate,
                            onClick = onOpenPlayStore
                        )
                        TellyportSecondaryButton(
                            text = stringResource(R.string.dismiss),
                            onClick = onDismissUpdateBanner
                        )
                    }
                }
            }
        }

        // Activation Progress / Status Notification Banner
        val feedbackBanner = resolveFeedbackBanner(
            state.activationProgress,
            state.bannerMessage,
            state.mockLocationStatus.errorMessage,
            formatSecondsLeft = { message, seconds -> resources.getString(R.string.seconds_left, message, seconds) }
        )
        if (feedbackBanner != null) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(feedbackBanner.containerColor)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = feedbackBanner.text,
                        color = TellyportColors.TextPrimary,
                        fontSize = TellyportTextSize.Secondary,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    if (feedbackBanner.dismissible) {
                        Spacer(Modifier.width(12.dp))
                        TellyportSecondaryButton(
                            text = stringResource(R.string.dismiss),
                            onClick = onDismissBanner
                        )
                    }
                }
            }
        }

        // Section Label
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        text = stringResource(R.string.profiles),
                        color = TellyportColors.TextPrimary,
                        fontSize = TellyportTextSize.Heading,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (state.autoDisconnectSettings.enabled) {
                        Text(
                            text = stringResource(R.string.turns_off_s_after_you_go, state.autoDisconnectSettings.gracePeriodSeconds),
                            color = TellyportColors.TextSecondary,
                            fontSize = TellyportTextSize.Secondary
                        )
                    }
                }
                if (state.profiles.isNotEmpty()) {
                    TellyportSecondaryButton(
                        text = stringResource(R.string.new_profile),
                        icon = Icons.Rounded.Add,
                        onClick = onCreateProfile
                    )
                }
            }
        }

        // Empty State
        if (state.profiles.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(TellyportColors.Surface)
                        .padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.no_profiles_yet),
                        color = TellyportColors.TextPrimary,
                        fontSize = TellyportTextSize.Heading,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(R.string.a_profile_pairs_a_vpn_and),
                        color = TellyportColors.TextSecondary,
                        fontSize = TellyportTextSize.Body
                    )
                    TellyportPrimaryButton(
                        text = stringResource(R.string.add_profile),
                        icon = Icons.Rounded.Add,
                        onClick = onCreateProfile
                    )
                }
            }
        } else {
            items(state.profiles, key = { it.id }) { profile ->
                val isProfileActive =
                    (state.mockLocationStatus.isActive && state.mockLocationStatus.activeProfileId == profile.id) ||
                        (state.vpnState.isConnected && state.activeSession?.profileId == profile.id)
                val isProfileLoading = state.activationProgress is ActivationProgress.InProgress &&
                    state.activationProgress.profileId == profile.id

                RegionalProfileCard(
                    profile = profile,
                    isActive = isProfileActive,
                    isLoading = isProfileLoading,
                    onActivate = { onActivateProfile(profile) },
                    onStop = onDisconnectAll,
                    onEdit = { onEditProfile(profile) },
                    onDelete = { onDeleteProfile(profile) }
                )
            }
        }
    }
}

@Composable
internal fun formatVpnPillLabel(state: TellyportUiState): String {
    if (!state.vpnState.isConnected) return stringResource(R.string.vpn_off)
    val backendLabel = when {
        state.activeSession != null -> state.activeSession.vpnBackend.displayName
        state.vpnState.inferredBackend == InferredVpnBackend.TAILSCALE -> stringResource(R.string.tailscale)
        else -> state.vpnState.inferredBackend.displayName
    }
    return stringResource(R.string.vpn_pill, backendLabel)
}

@Composable
internal fun formatLocationPillLabel(state: TellyportUiState, activeProfileName: String?): String {
    if (!state.mockLocationStatus.isActive) return stringResource(R.string.real_location)
    val name = state.mockLocationStatus.activeProfileName ?: activeProfileName
    return if (name.isNullOrBlank()) stringResource(R.string.location_set) else stringResource(R.string.location_pill, name)
}

internal data class FeedbackBanner(
    val text: String,
    val containerColor: Color,
    val dismissible: Boolean = false
)

internal fun resolveFeedbackBanner(
    progress: ActivationProgress,
    bannerMessage: String?,
    serviceError: String?,
    formatSecondsLeft: (message: String, seconds: Int) -> String
): FeedbackBanner? {
    return when {
        progress is ActivationProgress.InProgress -> FeedbackBanner(
            text = progress.secondsLeft?.let { formatSecondsLeft(progress.message, it) } ?: progress.message,
            containerColor = TellyportColors.InfoContainer
        )
        !serviceError.isNullOrBlank() -> FeedbackBanner(
            text = serviceError,
            containerColor = TellyportColors.DangerContainer
        )
        !bannerMessage.isNullOrBlank() -> FeedbackBanner(
            text = bannerMessage,
            containerColor = TellyportColors.SurfaceElevated,
            dismissible = true
        )
        progress is ActivationProgress.Warning -> FeedbackBanner(
            text = progress.message,
            containerColor = TellyportColors.WarningContainer
        )
        progress is ActivationProgress.Active -> FeedbackBanner(
            text = progress.summary,
            containerColor = TellyportColors.SuccessContainer
        )
        else -> null
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun RegionalProfileCard(
    profile: RegionalProfile,
    isActive: Boolean,
    isLoading: Boolean,
    onActivate: () -> Unit,
    onStop: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = SurfaceDefaults.colors(
            containerColor = if (isActive) Color(0xFF102438) else TellyportColors.Surface,
            contentColor = TellyportColors.TextPrimary
        ),
        border = Border(
            border = BorderStroke(
                width = if (isActive) 2.dp else 1.dp,
                color = if (isActive) TellyportColors.Success else TellyportColors.BorderSubtle
            ),
            shape = RoundedCornerShape(16.dp)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Card Header: Region code + Name + Active badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isActive) TellyportColors.SuccessContainer else TellyportColors.InfoContainer)
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = profile.regionCode.uppercase(Locale.US),
                            color = if (isActive) TellyportColors.Success else TellyportColors.Primary,
                            fontSize = TellyportTextSize.Secondary,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                    Text(
                        text = profile.name,
                        color = TellyportColors.TextPrimary,
                        fontSize = TellyportTextSize.Heading,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (isActive) {
                    InfoBadge(
                        text = stringResource(R.string.active),
                        containerColor = TellyportColors.SuccessContainer,
                        contentColor = TellyportColors.Success
                    )
                }
            }

            // Coordinates
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.LocationOn,
                    contentDescription = null,
                    tint = TellyportColors.Primary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = String.format(Locale.US, "%.4f, %.4f", profile.latitude, profile.longitude),
                    color = TellyportColors.TextSecondary,
                    fontSize = TellyportTextSize.Secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // VPN Backend Badge & Mapped Streaming Apps
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val vpnLabel = buildString {
                    append(profile.vpnBackend.displayName)
                    if (!profile.tunnelName.isNullOrBlank()) {
                        append(" • ")
                        append(profile.tunnelName)
                    }
                }
                val (vpnBg, vpnFg) = when (profile.vpnBackend) {
                    VpnBackend.UNCONFIGURED -> TellyportColors.WarningContainer to TellyportColors.Warning
                    VpnBackend.TAILSCALE -> Color(0xFF1A2347) to Color(0xFF93C5FD)
                    VpnBackend.TAILSCALE_EMBEDDED -> Color(0xFF12303D) to Color(0xFF7DD3FC)
                    VpnBackend.WG_TUNNEL -> Color(0xFF2B1C3D) to Color(0xFFD8B4FE)
                    VpnBackend.SOCKS_WRAPPER -> Color(0xFF1B2E3C) to Color(0xFF67E8F9)
                    VpnBackend.NONE -> TellyportColors.SurfaceElevated to TellyportColors.TextSecondary
                }
                InfoBadge(
                    text = vpnLabel,
                    containerColor = vpnBg,
                    contentColor = vpnFg
                )

                if (profile.mappedPackages.isEmpty()) {
                    InfoBadge(
                        text = stringResource(R.string.no_apps),
                        containerColor = TellyportColors.SurfaceElevated,
                        contentColor = TellyportColors.TextMuted
                    )
                } else {
                    profile.mappedPackages.take(3).forEach { pkg ->
                        val friendly = ProfilePresets.friendlyAppName(pkg) ?: pkg
                        InfoBadge(
                            text = friendly,
                            containerColor = Color(0xFF122C2A),
                            contentColor = Color(0xFF5EEAD4)
                        )
                    }
                    if (profile.mappedPackages.size > 3) {
                        InfoBadge(
                            text = stringResource(R.string.more, profile.mappedPackages.size - 3),
                            containerColor = TellyportColors.SurfaceElevated,
                            contentColor = TellyportColors.TextSecondary
                        )
                    }
                }
            }

            Spacer(Modifier.height(4.dp))

            // Primary Controls Row (Focusable individually on D-Pad)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isActive) {
                    TellyportPrimaryButton(
                        text = stringResource(R.string.stop),
                        icon = Icons.Rounded.Stop,
                        onClick = onStop,
                        containerColor = TellyportColors.Danger,
                        contentColor = Color.White,
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    TellyportPrimaryButton(
                        text = when {
                            isLoading -> stringResource(R.string.activating)
                            profile.vpnBackend == VpnBackend.UNCONFIGURED -> stringResource(R.string.configure)
                            else -> stringResource(R.string.activate)
                        },
                        icon = if (profile.vpnBackend == VpnBackend.UNCONFIGURED) {
                            Icons.Rounded.Edit
                        } else {
                            Icons.Rounded.PlayArrow
                        },
                        onClick = if (profile.vpnBackend == VpnBackend.UNCONFIGURED) {
                            onEdit
                        } else {
                            onActivate
                        },
                        enabled = !isLoading,
                        modifier = Modifier.weight(1f)
                    )
                }

                TellyportSecondaryButton(
                    text = stringResource(R.string.edit),
                    icon = Icons.Rounded.Edit,
                    onClick = onEdit
                )

                DeleteProfileButton(profileName = profile.name, onDelete = onDelete)
            }
        }
    }
}

/** Deleting a profile takes two presses; see [TellyportConfirmButton]. */
@Composable
internal fun DeleteProfileButton(profileName: String, onDelete: () -> Unit) {
    TellyportConfirmButton(
        text = "",
        confirmText = stringResource(R.string.delete),
        icon = Icons.Rounded.DeleteOutline,
        iconContentDescription = stringResource(R.string.delete_2, profileName),
        onConfirm = onDelete
    )
}
