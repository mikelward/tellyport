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
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.mikelward.androidlog.safe
import tv.tellyport.R
import tv.tellyport.data.AutoDisconnectSettings
import tv.tellyport.data.ProfilePresets
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.log.TellyportLog
import tv.tellyport.ui.components.TellyportClickableSurface
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTextSize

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
        if (page == SettingsPage.APPS) {
            AppsTile(state, placed) { onOpen(page) }
        } else {
            ValueTile(page, tileValue(page, state, versionCode), placed) { onOpen(page) }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(TileGap)) {
        if (LocalConfiguration.current.screenWidthDp >= 600) {
            TileRow {
                tile(SettingsPage.APPS, Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(TileGap)) {
                    // Two equal halves, or the first would take all the height.
                    TileRow(Modifier.weight(1f)) {
                        tile(SettingsPage.TURNING_OFF, Modifier.weight(1f).fillMaxHeight())
                        tile(SettingsPage.FRIENDS, Modifier.weight(1f).fillMaxHeight())
                    }
                    TileRow(Modifier.weight(1f)) {
                        tile(SettingsPage.COUNTRY_CHECK, Modifier.weight(1f).fillMaxHeight())
                        tile(SettingsPage.VPN, Modifier.weight(1f).fillMaxHeight())
                    }
                }
            }
            TileRow {
                listOf(SettingsPage.SETUP, SettingsPage.MAIN_SCREEN, SettingsPage.PHONE, SettingsPage.ABOUT)
                    .forEach { tile(it, Modifier.weight(1f).fillMaxHeight()) }
            }
        } else {
            tile(SettingsPage.APPS, Modifier.fillMaxWidth())
            listOf(
                SettingsPage.TURNING_OFF to SettingsPage.FRIENDS,
                SettingsPage.COUNTRY_CHECK to SettingsPage.VPN,
                SettingsPage.SETUP to SettingsPage.MAIN_SCREEN,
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

/** What a tile shows: the setting's value, large, and a line about it. */
private data class TileValue(val value: String, val detail: String?, val color: Color = TellyportColors.TextPrimary)

@Composable
private fun tileValue(page: SettingsPage, state: TellyportUiState, versionCode: Int): TileValue = when (page) {
    SettingsPage.APPS -> error("Apps has a tile of its own")
    SettingsPage.TURNING_OFF -> turningOffValue(state.autoDisconnectSettings)
    SettingsPage.FRIENDS -> friendsValue(state)
    SettingsPage.COUNTRY_CHECK -> if (state.verifyEgressCountry) {
        TileValue(stringResource(R.string.on), stringResource(R.string.tile_country_check_on), TellyportColors.Success)
    } else {
        TileValue(stringResource(R.string.off), stringResource(R.string.tile_country_check_off))
    }
    SettingsPage.VPN -> {
        val setUp = setUpVpnBackends(state)
        when {
            setUp.size > 1 -> TileValue(stringResource(R.string.ready), setUp.joinToString(", ") { it.displayName })
            VpnBackend.MULLVAD in setUp -> TileValue(stringResource(R.string.mullvad), stringResource(R.string.signed_in))
            VpnBackend.NORDVPN in setUp -> TileValue(stringResource(R.string.nordvpn), stringResource(R.string.signed_in))
            setUp.isNotEmpty() -> TileValue(stringResource(R.string.tailscale), stringResource(R.string.signed_in))
            state.profiles.any { it.vpnBackend == VpnBackend.WIREGUARD && it.servers.isNotEmpty() } ->
                TileValue(stringResource(R.string.wireguard), null)
            else -> TileValue(stringResource(R.string.not_set_up), null)
        }
    }
    SettingsPage.SETUP -> {
        val progress = setupProgress(state)
        val detail = stringResource(R.string.of_done, progress.done, progress.total)
        if (progress.isComplete) {
            TileValue(stringResource(R.string.ready), detail, TellyportColors.Success)
        } else {
            TileValue(stringResource(R.string.unfinished), detail, TellyportColors.Warning)
        }
    }
    SettingsPage.MAIN_SCREEN -> {
        val count = state.statusFields.size +
            (if (state.showExitCountry) 1 else 0) +
            (if (state.showIpReputation) 1 else 0) +
            (if (state.showIpStreaming) 1 else 0) +
            (if (state.showSpeedQuality) 1 else 0)
        TileValue(
            pluralStringResource(R.plurals.tile_details, count, count),
            stringResource(R.string.tile_details_where)
        )
    }
    SettingsPage.PHONE -> if (state.cloudSyncUser != null) {
        TileValue(
            stringResource(R.string.tile_phone_synced),
            if (state.syncVpnSecrets && state.vpnSyncGap == null) stringResource(R.string.tile_phone_synced_secrets) else state.cloudSyncUser.email,
            TellyportColors.Success
        )
    } else {
        TileValue(
            stringResource(if (isTelevision()) R.string.send else R.string.tile_phone_upload),
            stringResource(R.string.tile_phone_detail)
        )
    }
    SettingsPage.ABOUT -> TileValue(
        stringResource(R.string.version, versionCode),
        stringResource(if (state.availableUpdate != null) R.string.update_available else R.string.tile_about_detail)
    )
}

/** How many friends' connections work, and what needs a look; before any does, how many are invited. */
@Composable
private fun friendsValue(state: TellyportUiState): TileValue {
    val counts = state.friends.groupingBy { friendStatus(it, state) }.eachCount()
    fun count(vararg statuses: FriendStatus) = statuses.sumOf { counts[it] ?: 0 }
    val working = count(FriendStatus.WORKING, FriendStatus.ONLINE)
    val failing = count(FriendStatus.NOT_CONNECTING, FriendStatus.OFFLINE, FriendStatus.CONNECTION_GONE)
    val invited = count(FriendStatus.INVITED, FriendStatus.SETTING_UP)
    val notConnecting = stringResource(R.string.tile_friends_not_connecting, failing)
    val invitedText = stringResource(R.string.tile_friends_invited, invited)
    return when {
        state.friends.isEmpty() -> TileValue(stringResource(R.string.none_yet), stringResource(R.string.tile_friends_detail))
        working > 0 -> TileValue(
            stringResource(R.string.tile_friends_working, working),
            if (failing > 0) notConnecting else if (invited > 0) invitedText else null,
            TellyportColors.Success
        )
        failing > 0 -> TileValue(notConnecting, if (invited > 0) invitedText else null, TellyportColors.Warning)
        invited > 0 -> TileValue(invitedText, null)
        else -> TileValue(state.friends.size.toString(), null)
    }
}

@Composable
private fun turningOffValue(settings: AutoDisconnectSettings): TileValue {
    val wait = formatGracePeriod(settings.gracePeriodSeconds)
    return when {
        settings.whenAppCloses -> TileValue(
            stringResource(R.string.tile_off_on_close),
            if (settings.enabled) stringResource(R.string.tile_off_or_after_home, wait) else null
        )
        settings.enabled -> TileValue(stringResource(R.string.tile_off_after, wait), stringResource(R.string.tile_off_on_home))
        settings.whenUnmappedAppOpens -> TileValue(
            stringResource(R.string.tile_off_on_other_app),
            stringResource(R.string.tile_off_on_other_app_detail)
        )
        else -> TileValue(stringResource(R.string.tile_off_never), stringResource(R.string.tile_off_never_detail))
    }
}

private fun tileIcon(page: SettingsPage): ImageVector = when (page) {
    SettingsPage.APPS -> Icons.Rounded.Apps
    SettingsPage.TURNING_OFF -> Icons.Rounded.PowerSettingsNew
    SettingsPage.FRIENDS -> Icons.Rounded.People
    SettingsPage.COUNTRY_CHECK -> Icons.Rounded.Public
    SettingsPage.VPN -> Icons.Rounded.VpnKey
    SettingsPage.SETUP -> Icons.Rounded.Checklist
    SettingsPage.MAIN_SCREEN -> Icons.Rounded.Home
    SettingsPage.PHONE -> Icons.Rounded.PhoneAndroid
    SettingsPage.ABOUT -> Icons.Rounded.Info
}

@Composable
private fun ValueTile(page: SettingsPage, value: TileValue, modifier: Modifier, onClick: () -> Unit) {
    Tile(page, modifier, onClick) {
        Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = value.value,
                color = value.color,
                fontSize = TellyportTextSize.Title,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value.detail.orEmpty(),
                color = TellyportColors.TextSecondary,
                fontSize = TellyportTextSize.Secondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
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
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    imageVector = tileIcon(page),
                    contentDescription = null,
                    tint = TellyportColors.TextSecondary,
                    modifier = Modifier.size(16.dp)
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
