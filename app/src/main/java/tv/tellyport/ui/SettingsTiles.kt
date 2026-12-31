package tv.tellyport.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.mikelward.androidlog.safe
import tv.tellyport.R
import tv.tellyport.data.AutoDisconnectSettings
import tv.tellyport.data.IpSkipPolicy
import tv.tellyport.data.ProfilePresets
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.StatusField
import tv.tellyport.data.VpnBackend
import tv.tellyport.log.TellyportLog
import tv.tellyport.ui.components.TellyportClickableSurface
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTextSize
import tv.tellyport.vpn.EmbeddedTailscaleAuthState

/** Settings' front page: every setting's current value, each tile opening its page. */
@Composable
internal fun SettingsTiles(
    state: TellyportUiState,
    versionCode: Int,
    focusTile: SettingsPage,
    onOpen: (SettingsPage) -> Unit
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        // The tiles may not be laid out, or able to take focus, on the first frame.
        withFrameNanos { }
        runCatching { focus.requestFocus() }
            .onFailure { TellyportLog.event("settings: Couldn't focus a tile: %s", safe(it.javaClass.simpleName)) }
    }
    val tile = @Composable { page: SettingsPage, modifier: Modifier ->
        val placed = modifier.then(if (page == focusTile) Modifier.focusRequester(focus) else Modifier)
        when (page) {
            SettingsPage.APPS -> AppsTile(state, placed) { onOpen(page) }
            SettingsPage.COUNTRY_CHECK -> TurningOnTile(state, placed) { onOpen(page) }
            SettingsPage.TURNING_OFF -> TurningOffTile(
                state.autoDisconnectSettings,
                state.shizukuStatus.isReady,
                placed
            ) { onOpen(page) }
            SettingsPage.FRIENDS -> FriendsTile(state, placed) { onOpen(page) }
            SettingsPage.VPN -> VpnAccountsTile(state, placed) { onOpen(page) }
            SettingsPage.MAIN_SCREEN -> MainScreenTile(state, placed) { onOpen(page) }
            SettingsPage.PHONE -> PhoneAndBackupTile(state, placed) { onOpen(page) }
            SettingsPage.SETUP -> SetupTile(state, placed) { onOpen(page) }
            SettingsPage.ABOUT -> AboutTile(state, versionCode, placed) { onOpen(page) }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(TileGap)) {
        if (LocalConfiguration.current.screenWidthDp >= 600) {
            TileRow {
                tile(SettingsPage.APPS, Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(TileGap)) {
                    TileRow {
                        tile(SettingsPage.COUNTRY_CHECK, Modifier.weight(1f).fillMaxHeight())
                        tile(SettingsPage.TURNING_OFF, Modifier.weight(1f).fillMaxHeight())
                    }
                    TileRow(Modifier.weight(1f)) {
                        tile(SettingsPage.FRIENDS, Modifier.weight(1f).fillMaxHeight())
                        tile(SettingsPage.VPN, Modifier.weight(1f).fillMaxHeight())
                    }
                }
            }
            TileRow {
                listOf(SettingsPage.MAIN_SCREEN, SettingsPage.SETUP, SettingsPage.PHONE, SettingsPage.ABOUT)
                    .forEach { tile(it, Modifier.weight(1f).fillMaxHeight()) }
            }
        } else {
            tile(SettingsPage.APPS, Modifier.fillMaxWidth())
            listOf(
                SettingsPage.COUNTRY_CHECK to SettingsPage.TURNING_OFF,
                SettingsPage.FRIENDS to SettingsPage.VPN,
                SettingsPage.MAIN_SCREEN to SettingsPage.SETUP,
                SettingsPage.PHONE to SettingsPage.ABOUT
            ).forEach { (left, right) ->
                TileRow {
                    tile(left, Modifier.weight(1f).fillMaxHeight())
                    tile(right, Modifier.weight(1f).fillMaxHeight())
                }
            }
        }
    }
}

private val TileGap = 12.dp

/** Tiles side by side, as tall as the tallest. */
@Composable
private fun TileRow(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(
        modifier = modifier.fillMaxWidth().height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(TileGap),
        content = content
    )
}

private const val TILE_FRIENDS = 4

@Composable
private fun FriendsTile(state: TellyportUiState, modifier: Modifier, onClick: () -> Unit) {
    val compact = LocalConfiguration.current.screenWidthDp >= 600
    Tile(SettingsPage.FRIENDS, modifier, onClick, verticalArrangement = Arrangement.Top) {
        Column(
            Modifier.padding(top = if (compact) 6.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp)
        ) {
            if (state.friends.isEmpty()) {
                TileMutedRow(stringResource(R.string.none_yet), compact, prominent = true)
                TileMutedRow(stringResource(R.string.tile_friends_detail), compact, maxLines = 2)
                return@Column
            }
            val shown = if (state.friends.size > TILE_FRIENDS) TILE_FRIENDS - 1 else state.friends.size
            state.friends.take(shown).forEach { friend ->
                val status = friendStatus(friend, state)
                val (icon, tint, prominent) = when (status) {
                    FriendStatus.WORKING, FriendStatus.ONLINE ->
                        Triple(Icons.Rounded.Check, TellyportColors.Success, true)
                    FriendStatus.OFFLINE, FriendStatus.NOT_CONNECTING, FriendStatus.CONNECTION_GONE ->
                        Triple(Icons.Rounded.Close, TellyportColors.Warning, true)
                    FriendStatus.CANT_SHARE ->
                        Triple(Icons.Rounded.Close, TellyportColors.TextMuted, false)
                    FriendStatus.NOT_USED, FriendStatus.NOT_INVITED, FriendStatus.INVITED, FriendStatus.SETTING_UP ->
                        Triple(Icons.Rounded.RadioButtonUnchecked, TellyportColors.TextMuted, false)
                }
                TileStatusRow(
                    label = friend.name,
                    icon = icon,
                    iconTint = tint,
                    statusDescription = stringResource(friendStatusLabel(status)),
                    prominent = prominent,
                    compact = compact
                )
            }
            if (state.friends.size > shown) {
                TileMutedRow(stringResource(R.string.more, state.friends.size - shown), compact)
            }
        }
    }
}

@Composable
private fun MainScreenTile(state: TellyportUiState, modifier: Modifier, onClick: () -> Unit) {
    val compact = LocalConfiguration.current.screenWidthDp >= 600
    val fields = listOf(
        stringResource(R.string.tile_field_name) to (StatusField.NAME in state.statusFields),
        stringResource(R.string.tile_field_ip) to (StatusField.IP in state.statusFields),
        stringResource(R.string.status_field_suburb) to (StatusField.SUBURB in state.statusFields),
        stringResource(R.string.status_field_city) to (StatusField.CITY in state.statusFields),
        stringResource(R.string.status_field_postcode) to (StatusField.POSTCODE in state.statusFields),
        stringResource(R.string.status_field_country) to state.showExitCountry,
        stringResource(R.string.status_field_provider) to (StatusField.PROVIDER in state.statusFields),
        stringResource(R.string.status_field_reputation) to state.showIpReputation,
        stringResource(R.string.status_field_streaming) to state.showIpStreaming,
        stringResource(R.string.status_field_speed) to state.showSpeedQuality
    )
    Tile(SettingsPage.MAIN_SCREEN, modifier, onClick, verticalArrangement = Arrangement.Top) {
        Column(
            Modifier.padding(top = if (compact) 6.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 1.dp else 4.dp)
        ) {
            TileSettingRow(stringResource(R.string.tile_main_open_on_tap), state.openAppsOnTap, compact)
            if (compact) {
                fields.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        pair.forEach { (label, enabled) ->
                            TileSettingRow(label, enabled, compact = true, modifier = Modifier.weight(1f))
                        }
                    }
                }
            } else {
                fields.forEach { (label, enabled) ->
                    TileSettingRow(label, enabled, compact = false)
                }
            }
        }
    }
}

@Composable
private fun PhoneAndBackupTile(state: TellyportUiState, modifier: Modifier, onClick: () -> Unit) {
    val compact = LocalConfiguration.current.screenWidthDp >= 600
    val synced = state.cloudSyncAvailable && state.cloudSyncUser != null
    Tile(SettingsPage.PHONE, modifier, onClick, verticalArrangement = Arrangement.Top) {
        Column(
            Modifier.padding(top = if (compact) 6.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp)
        ) {
            TileSettingRow(stringResource(R.string.cloud_sync), synced, compact)
            TileSettingRow(
                stringResource(R.string.tile_phone_vpn_sign_ins),
                synced && state.syncVpnSecrets && state.vpnSyncGap == null,
                compact
            )
            TileMutedRow(
                stringResource(if (isTelevision()) R.string.tile_phone_send else R.string.tile_phone_upload_configs),
                compact
            )
            TileMutedRow(stringResource(R.string.backup), compact)
        }
    }
}

@Composable
private fun SetupTile(state: TellyportUiState, modifier: Modifier, onClick: () -> Unit) {
    val compact = LocalConfiguration.current.screenWidthDp >= 600
    val steps = setupSteps(state)
    Tile(SettingsPage.SETUP, modifier, onClick, verticalArrangement = Arrangement.Top) {
        Column(
            Modifier.padding(top = if (compact) 6.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 1.dp else 4.dp)
        ) {
            if (compact) {
                steps.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        pair.forEach { (step, done) ->
                            TileSettingRow(
                                label = stringResource(setupStepTileLabel(step)),
                                enabled = done,
                                compact = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            } else {
                steps.forEach { (step, done) ->
                    TileSettingRow(stringResource(setupStepTileLabel(step)), done, compact = false)
                }
            }
        }
    }
}

private fun setupStepTileLabel(step: SetupStep): Int = when (step) {
    SetupStep.CLOUD_SYNC -> R.string.tile_setup_cloud_sync
    SetupStep.MOCK_LOCATION -> R.string.tile_setup_mock_location
    SetupStep.LOCATION -> R.string.tile_setup_location
    SetupStep.NOTIFICATIONS -> R.string.tile_setup_notifications
    SetupStep.ALLOW_VPN -> R.string.tile_setup_allow_vpn
    SetupStep.VPN -> R.string.vpn
    SetupStep.AUTO_SWITCH -> R.string.tile_setup_auto_switch
    SetupStep.SHIZUKU -> R.string.shizuku
    SetupStep.SHIZUKU_AFTER_REBOOT -> R.string.tile_setup_shizuku_boot
}

@Composable
private fun AboutTile(state: TellyportUiState, versionCode: Int, modifier: Modifier, onClick: () -> Unit) {
    val compact = LocalConfiguration.current.screenWidthDp >= 600
    Tile(SettingsPage.ABOUT, modifier, onClick, verticalArrangement = Arrangement.Top) {
        Column(
            Modifier.padding(top = if (compact) 6.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp)
        ) {
            TileMutedRow(stringResource(R.string.version, versionCode), compact, prominent = true)
            if (state.availableUpdate != null) {
                TileStatusRow(
                    label = stringResource(R.string.update_available),
                    icon = Icons.Rounded.Info,
                    iconTint = TellyportColors.Warning,
                    statusDescription = stringResource(R.string.update_available),
                    prominent = true,
                    compact = compact
                )
            }
            TileSettingRow(stringResource(R.string.tile_about_updates), state.checkForUpdates, compact)
            TileMutedRow(stringResource(R.string.tile_about_bug_reports), compact)
        }
    }
}

@Composable
private fun VpnAccountsTile(state: TellyportUiState, modifier: Modifier, onClick: () -> Unit) {
    val compact = LocalConfiguration.current.screenWidthDp >= 600
    val wgProfiles = state.profiles.count { it.vpnBackend == VpnBackend.WIREGUARD && it.servers.isNotEmpty() }
    val wireGuardLabel = if (wgProfiles > 0) {
        stringResource(R.string.tile_wireguard_profiles, wgProfiles)
    } else {
        stringResource(R.string.wireguard)
    }
    Tile(SettingsPage.VPN, modifier, onClick, verticalArrangement = Arrangement.Top) {
        Column(
            Modifier.padding(top = if (compact) 6.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp)
        ) {
            TileSettingRow(stringResource(R.string.mullvad), state.mullvadSignedIn, compact)
            TileSettingRow(stringResource(R.string.nordvpn), state.nordVpnSignedIn, compact)
            if (state.embeddedTailscaleStatus.authState != EmbeddedTailscaleAuthState.Unavailable) {
                TileSettingRow(stringResource(R.string.tailscale), state.embeddedTailscaleStatus.isLoggedIn, compact)
            }
            TileSettingRow(wireGuardLabel, wgProfiles > 0, compact)
            TileSettingRow(stringResource(R.string.use_ipv6), state.useIpv6, compact)
        }
    }
}

@Composable
private fun TurningOffTile(
    settings: AutoDisconnectSettings,
    shizukuReady: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val compact = LocalConfiguration.current.screenWidthDp >= 600
    val homeLabel = if (settings.enabled) {
        stringResource(R.string.tile_off_home_after, formatGracePeriod(settings.gracePeriodSeconds))
    } else {
        stringResource(R.string.tile_off_home)
    }
    Tile(SettingsPage.TURNING_OFF, modifier, onClick, verticalArrangement = Arrangement.Top) {
        Column(
            Modifier.padding(top = if (compact) 6.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp)
        ) {
            if (tv.tellyport.accessibility.AccessibilityServiceState.isSupported) {
                TileSettingRow(stringResource(R.string.tile_off_another_app), settings.whenUnmappedAppOpens, compact)
            }
            TileSettingRow(homeLabel, settings.enabled, compact)
            TileSettingRow(stringResource(R.string.tile_off_app_closes), shizukuReady && settings.whenAppCloses, compact)
        }
    }
}

@Composable
private fun TurningOnTile(state: TellyportUiState, modifier: Modifier, onClick: () -> Unit) {
    val compact = LocalConfiguration.current.screenWidthDp >= 600
    Tile(SettingsPage.COUNTRY_CHECK, modifier, onClick, verticalArrangement = Arrangement.Top) {
        Column(
            Modifier.padding(top = if (compact) 6.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 1.dp else 4.dp)
        ) {
            TileSettingRow(stringResource(R.string.tile_check_country), state.verifyEgressCountry, compact)
            if (state.verifyEgressCountry) {
                TileSettingRow(
                    stringResource(R.string.tile_check_same_country),
                    state.useLocalConnectionInRightCountry,
                    compact
                )
                TileSettingRow(
                    stringResource(R.string.tile_check_block_failed),
                    state.blockOnFailedCountryCheck,
                    compact
                )
                TileSettingRow(
                    label = if (state.skipReputationPolicy == IpSkipPolicy.OFF) {
                        stringResource(R.string.tile_check_reputation)
                    } else {
                        stringResource(
                            R.string.tile_check_reputation_policy,
                            stringResource(ipSkipPolicyLabel(state.skipReputationPolicy))
                        )
                    },
                    enabled = state.skipReputationPolicy != IpSkipPolicy.OFF,
                    compact = compact
                )
                TileSettingRow(
                    label = if (state.skipStreamingPolicy == IpSkipPolicy.OFF) {
                        stringResource(R.string.tile_check_streaming)
                    } else {
                        stringResource(
                            R.string.tile_check_streaming_policy,
                            stringResource(ipSkipPolicyLabel(state.skipStreamingPolicy))
                        )
                    },
                    enabled = state.skipStreamingPolicy != IpSkipPolicy.OFF,
                    compact = compact
                )
                TileSettingRow(
                    stringResource(R.string.tile_check_ipapi_key),
                    state.ipApiIsKeyConfigured,
                    compact
                )
            }
            TileSettingRow(
                stringResource(R.string.tile_check_close_other_apps),
                state.closeIncompatibleAppsOnSwitch,
                compact
            )
            TileSettingRow(
                stringResource(R.string.tile_check_request_location),
                state.requestLocationAfterConnect,
                compact
            )
            TileSettingRow(
                stringResource(R.string.tile_check_time_zone),
                state.setTimeZoneWithShizuku,
                compact
            )
        }
    }
}

@Composable
private fun TileSettingRow(
    label: String,
    enabled: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier
) = TileStatusRow(
    label = label,
    icon = if (enabled) Icons.Rounded.Check else Icons.Rounded.Close,
    iconTint = if (enabled) TellyportColors.Success else TellyportColors.TextMuted,
    statusDescription = stringResource(if (enabled) R.string.on else R.string.off),
    prominent = enabled,
    compact = compact,
    modifier = modifier
)

@Composable
private fun TileStatusRow(
    label: String,
    icon: ImageVector,
    iconTint: Color,
    statusDescription: String,
    prominent: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = statusDescription,
            tint = iconTint,
            modifier = Modifier.size(if (compact) 12.dp else 14.dp)
        )
        Text(
            text = label,
            color = if (prominent) TellyportColors.TextPrimary else TellyportColors.TextSecondary,
            fontSize = if (compact) TellyportTextSize.Label else TellyportTextSize.Secondary,
            lineHeight = if (compact) 12.sp else 16.sp,
            fontWeight = if (prominent) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun TileMutedRow(label: String, compact: Boolean, prominent: Boolean = false, maxLines: Int = 1) {
    Text(
        text = label,
        color = if (prominent) TellyportColors.TextPrimary else TellyportColors.TextSecondary,
        fontSize = if (compact) TellyportTextSize.Label else TellyportTextSize.Secondary,
        lineHeight = if (compact) 12.sp else 16.sp,
        fontWeight = if (prominent) FontWeight.Medium else FontWeight.Normal,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis
    )
}

private fun tileIcon(page: SettingsPage): ImageVector = when (page) {
    SettingsPage.APPS -> Icons.Rounded.Apps
    SettingsPage.TURNING_OFF -> Icons.Rounded.RocketLaunch
    SettingsPage.FRIENDS -> Icons.Rounded.People
    SettingsPage.COUNTRY_CHECK -> Icons.Rounded.RocketLaunch
    SettingsPage.VPN -> Icons.Rounded.VpnKey
    SettingsPage.SETUP -> Icons.Rounded.Checklist
    SettingsPage.MAIN_SCREEN -> Icons.Rounded.Home
    SettingsPage.PHONE -> Icons.Rounded.PhoneAndroid
    SettingsPage.ABOUT -> Icons.Rounded.Info
}

/** Which apps open with which profile, a row for each profile that has some. */
@Composable
private fun AppsTile(state: TellyportUiState, modifier: Modifier, onClick: () -> Unit) {
    val installed = remember(state.installedApps) { state.installedApps.mapTo(HashSet()) { it.packageName } }
    val names = remember(state.installedApps, state.profiles) {
        AppNames(state.installedApps, state.profiles.flatMap { it.mappedPackages })
    }
    val rows = remember(state.profiles, installed) {
        state.profiles
            .map { it to ProfilePresets.forDevice(it.mappedPackages) { pkg -> pkg in installed } }
            .filter { (_, apps) -> apps.isNotEmpty() }
    }
    Tile(SettingsPage.APPS, modifier, onClick, TellyportColors.InfoContainer) {
        Column(
            modifier = Modifier.padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            rows.take(TILE_PROFILES).forEach { (profile, apps) -> AppsTileRow(profile, apps, names, installed) }
        }
        Text(
            text = when {
                rows.isEmpty() -> stringResource(R.string.tile_no_apps)
                rows.size > TILE_PROFILES -> (rows.size - TILE_PROFILES).let { more ->
                    pluralStringResource(R.plurals.tile_more_profiles, more, more)
                }
                else -> stringResource(R.string.tile_other_apps)
            },
            color = TellyportColors.TextSecondary,
            fontSize = TellyportTextSize.Secondary
        )
    }
}

@Composable
private fun AppsTileRow(profile: RegionalProfile, apps: List<String>, names: AppNames, installed: Set<String>) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = profile.name,
            color = TellyportColors.TextPrimary,
            fontSize = TellyportTextSize.Body,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(80.dp)
        )
        // One more than fits becomes "+2".
        val shown = if (apps.size > TILE_APPS) TILE_APPS - 1 else apps.size
        apps.take(shown).forEach { pkg ->
            AppIconWithFlag(pkg, names.label(pkg), pkg in installed, countryFlag(names.tag(pkg)), size = 36.dp)
        }
        if (apps.size > shown) {
            Text(
                text = stringResource(R.string.tile_more_apps, apps.size - shown),
                color = TellyportColors.TextSecondary,
                fontSize = TellyportTextSize.Secondary,
                maxLines = 1
            )
        }
    }
}

private const val TILE_PROFILES = 3
private const val TILE_APPS = 5

@Composable
private fun Tile(
    page: SettingsPage,
    modifier: Modifier,
    onClick: () -> Unit,
    containerColor: Color = TellyportColors.Surface,
    verticalArrangement: Arrangement.Vertical = Arrangement.SpaceBetween,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    TellyportClickableSurface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        containerColor = containerColor,
        contentColor = TellyportColors.TextPrimary,
        focusedContainerColor = TellyportColors.SurfaceFocused,
        focusedContentColor = Color.White,
        border = BorderStroke(1.dp, TellyportColors.BorderSubtle),
        focusedBorder = BorderStroke(2.5.dp, TellyportColors.FocusRing),
        focusedScale = 1.02f
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 124.dp)
                .fillMaxHeight()
                .padding(16.dp),
            // The name at the top, the value at the bottom, however tall its neighbors make it.
            verticalArrangement = verticalArrangement
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    imageVector = tileIcon(page),
                    contentDescription = null,
                    tint = TellyportColors.TextSecondary,
                    modifier = Modifier
                        .size(16.dp)
                        .rotate(if (page == SettingsPage.TURNING_OFF) 90f else 0f)
                )
                Text(
                    text = stringResource(page.title),
                    color = TellyportColors.TextSecondary,
                    fontSize = TellyportTextSize.Secondary,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            content()
        }
    }
}
