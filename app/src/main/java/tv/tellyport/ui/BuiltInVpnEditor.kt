package tv.tellyport.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import tv.tellyport.R
import tv.tellyport.data.WireGuardServer
import tv.tellyport.phone.uniqueIn
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.components.TellyportSelectableChip
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTextSize
import tv.tellyport.vpn.MullvadRelayList
import tv.tellyport.vpn.VpnLocationMatcher
import tv.tellyport.vpn.isMullvadCityIn
import tv.tellyport.vpn.toLocationOptions

/** Sentinel focus target meaning "focus the All countries button" when returning from the picker. */
internal const val VPN_FOCUS_BROWSE_ALL = "__browse_all__"

/**
 * The Mullvad city a profile uses: the one chosen while it's in the profile's country, or else
 * the one nearest its place, as the editor shows selected before anything is picked. A city
 * chosen before the profile moved country is never kept.
 */
internal fun effectiveMullvadLocation(
    chosen: String?,
    relays: MullvadRelayList?,
    regionCode: String,
    latitude: Double?,
    longitude: Double?
): String? {
    if (chosen != null && isMullvadCityIn(chosen, regionCode)) return chosen
    if (relays == null || latitude == null || longitude == null) return null
    return relays.nearestCity(regionCode, latitude, longitude)?.code
}

/** The editor's Mullvad part: a city in the profile's country, then optionally one company's servers. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MullvadChoice(
    signedIn: Boolean,
    relays: MullvadRelayList?,
    regionCode: String,
    latitude: Double?,
    longitude: Double?,
    location: String?,
    provider: String?,
    onNeedRelays: () -> Unit,
    onLocation: (String) -> Unit,
    onCityPicked: (countryCode: String, cityName: String, latitude: Double, longitude: Double) -> Unit = { _, _, _, _ -> },
    onBrowseAll: (() -> Unit)? = null,
    focusTargetCode: String? = null,
    onConsumedFocusTarget: () -> Unit = {},
    onProvider: (String?) -> Unit,
    signingIn: Boolean = false,
    /** What the last sign-in said, such as a mistyped number. */
    signInMessage: String? = null,
    onSignIn: (String) -> Unit = {},
    phoneEntry: PhoneEntryState = PhoneEntryState.Off,
    onStartPhoneEntry: () -> Unit = {},
    onStopPhoneEntry: () -> Unit = {}
) {
    val onTv = isTelevision()
    var startedPhone by remember { mutableStateOf(false) }
    // The phone page this started closes with the editor, not on signing in: the phone is still
    // waiting for the TV's reply then.
    DisposableEffect(Unit) { onDispose { if (startedPhone) onStopPhoneEntry() } }
    if (!signedIn) {
        // Signing in here keeps what's been typed in the editor, which a trip to Settings would lose.
        Note(stringResource(R.string.mullvad_sign_in_first))
        var asked by remember { mutableStateOf(false) }
        MullvadSignInForm(busy = signingIn, onSignIn = { asked = true; onSignIn(it) }) {
            if (onTv && phoneEntry == PhoneEntryState.Off) {
                TellyportSecondaryButton(
                    text = stringResource(R.string.phone_entry_start),
                    icon = Icons.Rounded.PhoneAndroid,
                    onClick = {
                        startedPhone = true
                        onStartPhoneEntry()
                    }
                )
            }
        }
        if (onTv && phoneEntry != PhoneEntryState.Off) {
            PhoneEntrySection(
                phoneEntry = phoneEntry,
                pendingBackup = null,
                onStart = onStartPhoneEntry,
                onStop = onStopPhoneEntry,
                onConfirmBackup = {},
                onDiscardBackup = {}
            )
        }
        // Only an answer to this sign-in: anything said before the editor opened isn't about it.
        if (asked && !signingIn && signInMessage != null) Note(signInMessage, warning = true)
        return
    }
    if (relays == null) {
        LaunchedEffect(Unit) { onNeedRelays() }
        Note(stringResource(R.string.mullvad_loading_servers))
        return
    }
    var focusCityCode by remember { mutableStateOf<String?>(null) }
    val effectiveFocusTarget = focusTargetCode ?: focusCityCode
    val pickedCityFocus = remember { FocusRequester() }
    val browseAllFocus = remember { FocusRequester() }
    if (regionCode.isBlank()) {
        var search by remember { mutableStateOf("") }
        val allOptions = remember(relays) { relays.toLocationOptions() }
        val matches = remember(search, allOptions) {
            VpnLocationMatcher.search(query = search, options = allOptions, limit = 10)
        }
        LaunchedEffect(focusTargetCode) {
            if (focusTargetCode == VPN_FOCUS_BROWSE_ALL && onBrowseAll != null) {
                try {
                    browseAllFocus.requestFocus()
                } catch (ex: IllegalStateException) {
                    tv.tellyport.log.TellyportLog.event("vpnEditor: Mullvad browse-all focus skipped")
                }
                onConsumedFocusTarget()
            }
        }
        Label(stringResource(R.string.mullvad_city))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TellyportTextField(
                value = search,
                onValueChange = { search = it },
                label = stringResource(R.string.vpn_search_city_or_country),
                placeholder = stringResource(R.string.vpn_search_city_placeholder),
                modifier = Modifier.weight(1f)
            )
            if (onBrowseAll != null) {
                TellyportSecondaryButton(
                    text = stringResource(R.string.vpn_browse_all_locations),
                    icon = Icons.Rounded.Public,
                    modifier = Modifier.focusRequester(browseAllFocus),
                    onClick = onBrowseAll
                )
            }
        }
        if (matches.isEmpty()) {
            Note(stringResource(R.string.vpn_no_matching_cities, search.trim()))
        } else {
            tv.tellyport.ui.components.TellyportFocusFlowRow(itemCount = matches.size) {
                matches.forEachIndexed { index, option ->
                    TellyportSelectableChip(
                        label = "${option.shortName}, ${option.country}",
                        selected = option.code == location,
                        modifier = Modifier.flowRowFocusItem(index),
                        onClick = {
                            focusCityCode = option.code
                            onLocation(option.code)
                            onCityPicked(option.countryCode, option.shortName, option.latitude, option.longitude)
                        }
                    )
                }
            }
        }
        return
    }
    val cities = remember(relays, regionCode) { relays.citiesIn(regionCode) }
    if (cities.isEmpty()) {
        LaunchedEffect(focusTargetCode) {
            if (focusTargetCode == VPN_FOCUS_BROWSE_ALL && onBrowseAll != null) {
                try {
                    browseAllFocus.requestFocus()
                } catch (ex: IllegalStateException) {
                    tv.tellyport.log.TellyportLog.event("vpnEditor: Mullvad browse-all focus skipped")
                }
                onConsumedFocusTarget()
            }
        }
        Note(stringResource(R.string.mullvad_no_cities), warning = true)
        if (onBrowseAll != null) {
            TellyportSecondaryButton(
                text = stringResource(R.string.vpn_browse_all_locations),
                icon = Icons.Rounded.Public,
                modifier = Modifier.focusRequester(browseAllFocus),
                onClick = onBrowseAll
            )
        }
        return
    }
    val selected = effectiveMullvadLocation(location, relays, regionCode, latitude, longitude)
    LaunchedEffect(effectiveFocusTarget, regionCode, cities) {
        val target = effectiveFocusTarget ?: return@LaunchedEffect
        if (target == VPN_FOCUS_BROWSE_ALL && onBrowseAll != null) {
            try {
                browseAllFocus.requestFocus()
            } catch (ex: IllegalStateException) {
                tv.tellyport.log.TellyportLog.event("vpnEditor: Mullvad browse-all focus skipped")
            }
            onConsumedFocusTarget()
        } else if (cities.any { it.code == target }) {
            try {
                pickedCityFocus.requestFocus()
            } catch (ex: IllegalStateException) {
                tv.tellyport.log.TellyportLog.event("vpnEditor: Mullvad city focus skipped")
            }
            if (focusCityCode == target) focusCityCode = null
            if (focusTargetCode == target) onConsumedFocusTarget()
        }
    }
    Label(stringResource(R.string.mullvad_city))
    tv.tellyport.ui.components.TellyportFocusFlowRow(itemCount = cities.size + if (onBrowseAll != null) 1 else 0) {
        cities.forEachIndexed { index, city ->
            TellyportSelectableChip(
                label = city.shortName,
                selected = city.code == selected,
                modifier = Modifier
                    .flowRowFocusItem(index)
                    .then(if (city.code == effectiveFocusTarget) Modifier.focusRequester(pickedCityFocus) else Modifier),
                onClick = {
                    onLocation(city.code)
                    onCityPicked(city.countryCode, city.shortName, city.latitude, city.longitude)
                }
            )
        }
        if (onBrowseAll != null) {
            TellyportSecondaryButton(
                text = stringResource(R.string.vpn_browse_all_locations),
                icon = Icons.Rounded.Public,
                modifier = Modifier
                    .flowRowFocusItem(cities.size)
                    .focusRequester(browseAllFocus),
                onClick = onBrowseAll
            )
        }
    }
    val servers = relays.relaysIn(selected)
    if (servers.isNotEmpty()) {
        Note(stringResource(R.string.mullvad_city_servers, servers.size, servers.count { it.active }))
    }
    val listed = remember(relays, selected) { relays.providersIn(selected) }
    // A company chosen earlier stays shown, even one the city no longer has, so it can be cleared.
    val providers = if (provider != null && listed.none { it.equals(provider, ignoreCase = true) }) {
        listed + provider
    } else {
        listed
    }
    if (providers.size > 1 || provider != null) {
        Label(stringResource(R.string.mullvad_provider))
        tv.tellyport.ui.components.TellyportFocusFlowRow(itemCount = providers.size + 1) {
            TellyportSelectableChip(
                label = stringResource(R.string.mullvad_any_provider),
                selected = provider == null,
                modifier = Modifier.flowRowFocusItem(0),
                onClick = { onProvider(null) }
            )
            providers.forEachIndexed { index, company ->
                val working = servers.count { it.provider == company && it.active }
                TellyportSelectableChip(
                    label = "$company ($working)",
                    selected = company.equals(provider, ignoreCase = true),
                    modifier = Modifier.flowRowFocusItem(index + 1),
                    onClick = {
                        // A company goes with the city shown, even one picked as the nearest.
                        if (selected != null && selected != location) onLocation(selected)
                        onProvider(company)
                    }
                )
            }
        }
    }
}

/**
 * The NordVPN city a profile uses: the one chosen while it's in the profile's country, or else
 * the one nearest its place.
 */
internal fun effectiveNordVpnLocation(
    chosen: String?,
    relays: tv.tellyport.vpn.NordVpnRelayList?,
    regionCode: String,
    latitude: Double?,
    longitude: Double?
): String? {
    if (chosen != null && tv.tellyport.vpn.isNordVpnCityIn(chosen, regionCode)) return chosen
    if (relays == null || latitude == null || longitude == null) return null
    return relays.nearestCity(regionCode, latitude, longitude)?.code
}

/** The editor's NordVPN part: sign-in form if needed, then a city in the profile's country. */
@Composable
internal fun NordVpnChoice(
    signedIn: Boolean,
    relays: tv.tellyport.vpn.NordVpnRelayList?,
    regionCode: String,
    latitude: Double?,
    longitude: Double?,
    location: String?,
    dedicatedServer: String? = null,
    onNeedRelays: () -> Unit,
    onLocation: (String) -> Unit,
    onDedicatedServer: (String?) -> Unit = {},
    onCityPicked: (countryCode: String, cityName: String, latitude: Double, longitude: Double) -> Unit = { _, _, _, _ -> },
    onBrowseAll: (() -> Unit)? = null,
    focusTargetCode: String? = null,
    onConsumedFocusTarget: () -> Unit = {},
    signingIn: Boolean = false,
    signInMessage: String? = null,
    onSignIn: (String) -> Unit = {},
    phoneEntry: PhoneEntryState = PhoneEntryState.Off,
    onStartPhoneEntry: () -> Unit = {},
    onStopPhoneEntry: () -> Unit = {}
) {
    val onTv = isTelevision()
    var startedPhone by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { if (startedPhone) onStopPhoneEntry() } }
    if (!signedIn) {
        Note(stringResource(R.string.nordvpn_sign_in_first))
        var asked by remember { mutableStateOf(false) }
        NordVpnSignInForm(busy = signingIn, onSignIn = { asked = true; onSignIn(it) }) {
            if (onTv && phoneEntry == PhoneEntryState.Off) {
                TellyportSecondaryButton(
                    text = stringResource(R.string.phone_entry_start),
                    icon = Icons.Rounded.PhoneAndroid,
                    onClick = {
                        startedPhone = true
                        onStartPhoneEntry()
                    }
                )
            }
        }
        if (onTv && phoneEntry != PhoneEntryState.Off) {
            PhoneEntrySection(
                phoneEntry = phoneEntry,
                pendingBackup = null,
                onStart = onStartPhoneEntry,
                onStop = onStopPhoneEntry,
                onConfirmBackup = {},
                onDiscardBackup = {}
            )
        }
        if (asked && !signingIn && signInMessage != null) Note(signInMessage, warning = true)
        return
    }
    if (relays == null) {
        LaunchedEffect(Unit) { onNeedRelays() }
        Note(stringResource(R.string.nordvpn_loading_servers))
        return
    }
    var focusCityCode by remember { mutableStateOf<String?>(null) }
    val effectiveFocusTarget = focusTargetCode ?: focusCityCode
    val pickedCityFocus = remember { FocusRequester() }
    val browseAllFocus = remember { FocusRequester() }
    if (regionCode.isBlank()) {
        var search by remember { mutableStateOf("") }
        val allOptions = remember(relays) { relays.toLocationOptions() }
        val matches = remember(search, allOptions) {
            VpnLocationMatcher.search(query = search, options = allOptions, limit = 10)
        }
        LaunchedEffect(focusTargetCode) {
            if (focusTargetCode == VPN_FOCUS_BROWSE_ALL && onBrowseAll != null) {
                try {
                    browseAllFocus.requestFocus()
                } catch (ex: IllegalStateException) {
                    tv.tellyport.log.TellyportLog.event("vpnEditor: NordVPN browse-all focus skipped")
                }
                onConsumedFocusTarget()
            }
        }
        Label(stringResource(R.string.mullvad_city))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TellyportTextField(
                value = search,
                onValueChange = { search = it },
                label = stringResource(R.string.vpn_search_city_or_country),
                placeholder = stringResource(R.string.vpn_search_city_placeholder),
                modifier = Modifier.weight(1f)
            )
            if (onBrowseAll != null) {
                TellyportSecondaryButton(
                    text = stringResource(R.string.vpn_browse_all_locations),
                    icon = Icons.Rounded.Public,
                    modifier = Modifier.focusRequester(browseAllFocus),
                    onClick = onBrowseAll
                )
            }
        }
        val allDedicated = remember(relays) { relays.dedicatedRelays }
        if (allDedicated.isNotEmpty()) {
            Label(stringResource(R.string.nordvpn_dedicated_ip))
            tv.tellyport.ui.components.TellyportFocusFlowRow(itemCount = allDedicated.size) {
                allDedicated.forEachIndexed { index, relay ->
                    val city = relays.city(relay.location)
                    val chipLabel = if (city != null) {
                        "${city.shortName}, ${city.country} (${relay.hostname.substringBefore('.')})"
                    } else {
                        relay.hostname.substringBefore('.')
                    }
                    TellyportSelectableChip(
                        label = chipLabel,
                        selected = dedicatedServer.equals(relay.hostname, ignoreCase = true),
                        modifier = Modifier.flowRowFocusItem(index),
                        onClick = {
                            focusCityCode = relay.location
                            onLocation(relay.location)
                            onDedicatedServer(relay.hostname)
                            if (city != null) {
                                onCityPicked(city.countryCode, city.shortName, city.latitude, city.longitude)
                            }
                        }
                    )
                }
            }
        }
        if (matches.isEmpty()) {
            Note(stringResource(R.string.vpn_no_matching_cities, search.trim()))
        } else {
            tv.tellyport.ui.components.TellyportFocusFlowRow(itemCount = matches.size) {
                matches.forEachIndexed { index, option ->
                    TellyportSelectableChip(
                        label = "${option.shortName}, ${option.country}",
                        selected = dedicatedServer == null && option.code == location,
                        modifier = Modifier.flowRowFocusItem(index),
                        onClick = {
                            focusCityCode = option.code
                            onLocation(option.code)
                            onDedicatedServer(null)
                            onCityPicked(option.countryCode, option.shortName, option.latitude, option.longitude)
                        }
                    )
                }
            }
        }
        return
    }
    val cities = remember(relays, regionCode) { relays.citiesIn(regionCode) }
    val dedicatedInCountry = remember(relays, regionCode) { relays.dedicatedRelaysIn(regionCode) }
    if (cities.isEmpty() && dedicatedInCountry.isEmpty()) {
        LaunchedEffect(focusTargetCode) {
            if (focusTargetCode == VPN_FOCUS_BROWSE_ALL && onBrowseAll != null) {
                try {
                    browseAllFocus.requestFocus()
                } catch (ex: IllegalStateException) {
                    tv.tellyport.log.TellyportLog.event("vpnEditor: NordVPN browse-all focus skipped")
                }
                onConsumedFocusTarget()
            }
        }
        Note(stringResource(R.string.nordvpn_no_cities), warning = true)
        if (onBrowseAll != null) {
            TellyportSecondaryButton(
                text = stringResource(R.string.vpn_browse_all_locations),
                icon = Icons.Rounded.Public,
                modifier = Modifier.focusRequester(browseAllFocus),
                onClick = onBrowseAll
            )
        }
        return
    }
    val selected = effectiveNordVpnLocation(location, relays, regionCode, latitude, longitude)
    LaunchedEffect(effectiveFocusTarget, regionCode, cities) {
        val target = effectiveFocusTarget ?: return@LaunchedEffect
        if (target == VPN_FOCUS_BROWSE_ALL && onBrowseAll != null) {
            try {
                browseAllFocus.requestFocus()
            } catch (ex: IllegalStateException) {
                tv.tellyport.log.TellyportLog.event("vpnEditor: NordVPN browse-all focus skipped")
            }
            onConsumedFocusTarget()
        } else if (cities.any { it.code == target }) {
            try {
                pickedCityFocus.requestFocus()
            } catch (ex: IllegalStateException) {
                tv.tellyport.log.TellyportLog.event("vpnEditor: NordVPN city focus skipped")
            }
            if (focusCityCode == target) focusCityCode = null
            if (focusTargetCode == target) onConsumedFocusTarget()
        }
    }
    if (cities.isNotEmpty()) {
        Label(stringResource(R.string.mullvad_city))
        tv.tellyport.ui.components.TellyportFocusFlowRow(itemCount = cities.size + if (onBrowseAll != null) 1 else 0) {
            cities.forEachIndexed { index, city ->
                TellyportSelectableChip(
                    label = city.shortName,
                    selected = dedicatedServer == null && city.code == selected,
                    modifier = Modifier
                        .flowRowFocusItem(index)
                        .then(if (city.code == effectiveFocusTarget) Modifier.focusRequester(pickedCityFocus) else Modifier),
                    onClick = {
                        onLocation(city.code)
                        onDedicatedServer(null)
                        onCityPicked(city.countryCode, city.shortName, city.latitude, city.longitude)
                    }
                )
            }
            if (onBrowseAll != null) {
                TellyportSecondaryButton(
                    text = stringResource(R.string.vpn_browse_all_locations),
                    icon = Icons.Rounded.Public,
                    modifier = Modifier
                        .flowRowFocusItem(cities.size)
                        .focusRequester(browseAllFocus),
                    onClick = onBrowseAll
                )
            }
        }
    }
    if (dedicatedInCountry.isNotEmpty()) {
        Label(stringResource(R.string.nordvpn_dedicated_ip))
        val includeStandardChip = cities.isNotEmpty()
        tv.tellyport.ui.components.TellyportFocusFlowRow(
            itemCount = dedicatedInCountry.size + if (includeStandardChip) 1 else 0
        ) {
            if (includeStandardChip) {
                TellyportSelectableChip(
                    label = stringResource(R.string.nordvpn_standard_servers),
                    selected = dedicatedServer == null,
                    modifier = Modifier.flowRowFocusItem(0),
                    onClick = { onDedicatedServer(null) }
                )
            }
            dedicatedInCountry.forEachIndexed { idx, relay ->
                val city = relays.city(relay.location)
                val chipLabel = if (city != null) {
                    "${city.shortName} (${relay.hostname.substringBefore('.')})"
                } else {
                    relay.hostname.substringBefore('.')
                }
                TellyportSelectableChip(
                    label = chipLabel,
                    selected = dedicatedServer.equals(relay.hostname, ignoreCase = true),
                    modifier = Modifier.flowRowFocusItem(idx + if (includeStandardChip) 1 else 0),
                    onClick = {
                        onLocation(relay.location)
                        onDedicatedServer(relay.hostname)
                        if (city != null) {
                            onCityPicked(city.countryCode, city.shortName, city.latitude, city.longitude)
                        }
                    }
                )
            }
        }
    }
    if (dedicatedServer == null) {
        val servers = relays.relaysIn(selected)
        if (servers.isNotEmpty()) {
            Note(stringResource(R.string.mullvad_city_servers, servers.size, servers.count { it.active }))
        }
    }
}

/** The editor's WireGuard part: the profile's servers, tried in order, and ways to add more. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WireGuardServerList(
    servers: List<WireGuardServer>,
    onChange: (List<WireGuardServer>) -> Unit,
    serverProviders: Map<String, String> = emptyMap(),
    phoneEntry: PhoneEntryState = PhoneEntryState.Off,
    onStartPhoneEntry: () -> Unit = {},
    onStopPhoneEntry: () -> Unit = {},
    uploadMessage: String? = null,
    onUploadConfigFiles: () -> Unit = {}
) {
    val clipboard = LocalClipboardManager.current
    var pasteFailed by remember { mutableStateOf(false) }
    var renamingIndex by remember(servers.size) { mutableStateOf<Int?>(null) }
    var draftName by remember { mutableStateOf("") }
    val onTv = isTelevision()
    if (servers.isEmpty()) {
        Note(stringResource(if (onTv) R.string.wireguard_no_servers else R.string.wireguard_no_servers_local))
    } else {
        Label(stringResource(R.string.wireguard_server_list))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            servers.forEachIndexed { index, server ->
                val provider = serverProviders[tv.tellyport.data.wireGuardConfigKey(server.config)]
                    ?.trim()
                    ?.ifEmpty { null }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(TellyportColors.SurfaceElevated)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (renamingIndex == index) {
                        val trimmed = draftName.trim()
                        val nameTaken = trimmed.isNotEmpty() && servers.indices.any { other ->
                            other != index && servers[other].name == trimmed
                        }
                        TellyportTextField(
                            value = draftName,
                            onValueChange = { draftName = it },
                            label = stringResource(R.string.wireguard_server_name),
                            placeholder = server.name,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (nameTaken) {
                            Note(stringResource(R.string.wireguard_server_name_taken), warning = true)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TellyportSecondaryButton(
                                text = stringResource(R.string.rename),
                                enabled = trimmed.isNotEmpty() && !nameTaken,
                                onClick = {
                                    renameWireGuardServer(servers, index, draftName)?.let { updated ->
                                        onChange(updated)
                                    }
                                    renamingIndex = null
                                }
                            )
                            TellyportSecondaryButton(
                                text = stringResource(R.string.cancel),
                                onClick = { renamingIndex = null }
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = wireGuardServerChipLabel(server.name, provider),
                                    color = TellyportColors.TextPrimary,
                                    fontSize = TellyportTextSize.Body,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            TellyportSecondaryButton(
                                text = "",
                                icon = Icons.Rounded.Edit,
                                iconContentDescription = stringResource(R.string.rename_server, server.name),
                                onClick = {
                                    renamingIndex = index
                                    draftName = server.name
                                }
                            )
                            TellyportSecondaryButton(
                                text = "",
                                icon = Icons.Rounded.Close,
                                iconContentDescription = stringResource(R.string.remove_server, server.name),
                                contentColor = TellyportColors.Danger,
                                onClick = {
                                    if (renamingIndex == index) renamingIndex = null
                                    onChange(servers.filterIndexed { i, _ -> i != index })
                                }
                            )
                        }
                    }
                }
            }
        }
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!onTv) {
            TellyportSecondaryButton(
                text = stringResource(R.string.wireguard_upload_config),
                icon = Icons.Rounded.UploadFile,
                onClick = onUploadConfigFiles
            )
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
    }
    if (pasteFailed) Note(stringResource(R.string.wireguard_no_config_on_clipboard), warning = true)
    if (!onTv && !uploadMessage.isNullOrBlank()) Note(uploadMessage, warning = true)

    // On a TV the QR code opens as soon as WireGuard is chosen for a profile with no servers.
    // Phones, tablets, and desktops pick .conf or .zip files directly instead of showing a QR code.
    if (onTv) {
        LaunchedEffect(Unit) { if (servers.isEmpty()) onStartPhoneEntry() }
        DisposableEffect(Unit) { onDispose { onStopPhoneEntry() } }
        if (phoneEntry == PhoneEntryState.Off) {
            TellyportSecondaryButton(
                text = stringResource(R.string.phone_entry_start),
                icon = Icons.Rounded.PhoneAndroid,
                onClick = onStartPhoneEntry
            )
        } else {
            PhoneEntrySection(
                phoneEntry = phoneEntry,
                pendingBackup = null,
                onStart = onStartPhoneEntry,
                onStop = onStopPhoneEntry,
                onConfirmBackup = {},
                onDiscardBackup = {}
            )
        }
    }
}

/** Label for a WireGuard server in the editor, including its observed egress provider when known. */
internal fun wireGuardServerChipLabel(name: String, provider: String?): String {
    val clean = provider?.trim()?.ifEmpty { null }
    return if (clean != null) "$name · $clean" else name
}

/**
 * Returns [servers] with the entry at [index] renamed to [newName] (trimmed), or null when the
 * index is out of bounds, the trimmed name is blank, or another server already uses that name.
 */
internal fun renameWireGuardServer(
    servers: List<WireGuardServer>,
    index: Int,
    newName: String
): List<WireGuardServer>? {
    if (index !in servers.indices) return null
    val trimmed = newName.trim()
    if (trimmed.isEmpty()) return null
    if (servers.indices.any { other -> other != index && servers[other].name == trimmed }) return null
    return servers.mapIndexed { i, server ->
        if (i == index) server.copy(name = trimmed) else server
    }
}

/** [servers] with those the phone [sent], leaving out configs already there and renaming on a clash. */
internal fun withSentServers(servers: List<WireGuardServer>, sent: List<WireGuardServer>): List<WireGuardServer> =
    sent.fold(servers) { all, server ->
        if (all.any { it.config.trim() == server.config.trim() }) all else all + server.uniqueIn(all)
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
