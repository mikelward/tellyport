package tv.tellyport.ui

import tv.tellyport.R
import androidx.compose.ui.res.stringResource
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PublicOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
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
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.ui.components.InfoBadge
import tv.tellyport.ui.components.TellyportPrimaryButton
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.components.TellyportSelectableChip
import tv.tellyport.ui.components.TellyportTvTextField
import tv.tellyport.ui.theme.TellyportColors
import java.util.Locale
import tv.tellyport.ui.theme.TellyportTextSize

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppConfiguratorScreen(
    state: TellyportUiState,
    onBack: () -> Unit,
    onRefreshApps: () -> Unit,
    onAssignAppToProfile: (packageName: String, appLabel: String, targetProfileId: String?) -> Unit,
    onEditProfile: (RegionalProfile) -> Unit,
    onCreateProfile: () -> Unit,
    onDismissBanner: () -> Unit
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var filterMode by rememberSaveable { mutableStateOf(AppFilterMode.ALL) }
    var selectedPackageName by rememberSaveable { mutableStateOf<String?>(null) }
    var compactPickerOpen by rememberSaveable { mutableStateOf(false) }

    val allEntries = remember(state.installedApps, state.profiles) {
        AppFuzzyMatcher.buildConfigurableAppList(state.installedApps, state.profiles)
    }
    val filteredEntries = remember(allEntries, searchQuery, filterMode) {
        AppFuzzyMatcher.filterAndRank(allEntries, searchQuery, filterMode)
    }

    val mappedCount = remember(allEntries) { allEntries.count { it.assignedProfile != null } }
    val unmappedCount = allEntries.size - mappedCount

    // Keep selection coherent when filter results change.
    LaunchedEffect(filteredEntries) {
        if (filteredEntries.isEmpty()) {
            selectedPackageName = null
            compactPickerOpen = false
        } else if (selectedPackageName == null || filteredEntries.none { it.packageName == selectedPackageName }) {
            selectedPackageName = filteredEntries.first().packageName
        }
    }

    val selectedEntry = remember(allEntries, filteredEntries, selectedPackageName) {
        allEntries.firstOrNull { it.packageName == selectedPackageName }
            ?: filteredEntries.firstOrNull()
    }

    val appListFocusRequester = remember { FocusRequester() }
    val profilePickerFocusRequester = remember { FocusRequester() }
    var pendingPickerFocus by remember { mutableStateOf(false) }

    LaunchedEffect(pendingPickerFocus, selectedEntry?.packageName) {
        if (pendingPickerFocus && selectedEntry != null) {
            pendingPickerFocus = false
            runCatching { profilePickerFocusRequester.requestFocus() }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TellyportColors.Background)
            .padding(horizontal = 28.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Header bar (single row with weighted title on TV/tablet, stacked actions on portrait phone)
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val isWideHeader = maxWidth >= 680.dp
            if (isWideHeader) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        TellyportSecondaryButton(
                            text = stringResource(R.string.back),
                            icon = Icons.AutoMirrored.Rounded.ArrowBack,
                            onClick = onBack
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.app_routing_configurator),
                                color = TellyportColors.TextPrimary,
                                fontSize = TellyportTextSize.Title,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(R.string.of_apps_mapped_scroll_or_type, mappedCount, allEntries.size),
                                color = TellyportColors.TextSecondary,
                                fontSize = TellyportTextSize.Secondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TellyportSecondaryButton(
                            text = stringResource(R.string.refresh_apps),
                            icon = Icons.Rounded.Refresh,
                            onClick = onRefreshApps
                        )
                        TellyportPrimaryButton(
                            text = stringResource(R.string.new_profile_2),
                            icon = Icons.Rounded.Add,
                            onClick = onCreateProfile
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        TellyportSecondaryButton(
                            text = stringResource(R.string.back),
                            icon = Icons.AutoMirrored.Rounded.ArrowBack,
                            onClick = onBack
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.app_routing_configurator),
                                color = TellyportColors.TextPrimary,
                                fontSize = TellyportTextSize.Heading,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(R.string.of_apps_mapped, mappedCount, allEntries.size),
                                color = TellyportColors.TextSecondary,
                                fontSize = TellyportTextSize.Secondary
                            )
                        }
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TellyportSecondaryButton(
                            text = stringResource(R.string.refresh_apps),
                            icon = Icons.Rounded.Refresh,
                            onClick = onRefreshApps
                        )
                        TellyportPrimaryButton(
                            text = stringResource(R.string.new_profile_2),
                            icon = Icons.Rounded.Add,
                            onClick = onCreateProfile
                        )
                    }
                }
            }
        }

        // Optional confirmation/error banner
        if (!state.bannerMessage.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(TellyportColors.InfoContainer)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = state.bannerMessage,
                    color = TellyportColors.TextPrimary,
                    fontSize = TellyportTextSize.Secondary,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(12.dp))
                TellyportSecondaryButton(text = stringResource(R.string.dismiss), onClick = onDismissBanner)
            }
        }

        // Search box & filter chips
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TellyportTvTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = {
                    Text(
                        text = stringResource(R.string.type_to_fuzzy_filter_apps_package),
                        color = TellyportColors.TextMuted,
                        fontSize = TellyportTextSize.Secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = stringResource(R.string.search_apps),
                        tint = TellyportColors.Primary,
                        modifier = Modifier.size(20.dp)
                    )
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        runCatching { appListFocusRequester.requestFocus() }
                    }
                ),
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                containerColor = TellyportColors.Surface
            )

            if (searchQuery.isNotEmpty()) {
                TellyportSecondaryButton(
                    text = stringResource(R.string.clear),
                    icon = Icons.Rounded.Clear,
                    onClick = { searchQuery = "" }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TellyportSelectableChip(
                    label = "${stringResource(AppFilterMode.ALL.label)} (${allEntries.size})",
                    selected = filterMode == AppFilterMode.ALL,
                    onClick = { filterMode = AppFilterMode.ALL }
                )
                TellyportSelectableChip(
                    label = "${stringResource(AppFilterMode.MAPPED.label)} ($mappedCount)",
                    selected = filterMode == AppFilterMode.MAPPED,
                    onClick = { filterMode = AppFilterMode.MAPPED }
                )
                TellyportSelectableChip(
                    label = "${stringResource(AppFilterMode.UNMAPPED.label)} ($unmappedCount)",
                    selected = filterMode == AppFilterMode.UNMAPPED,
                    onClick = { filterMode = AppFilterMode.UNMAPPED }
                )
            }

            Text(
                text = if (searchQuery.isBlank()) {
                    stringResource(R.string.apps_3, filteredEntries.size)
                } else {
                    stringResource(R.string.matches_for, filteredEntries.size, searchQuery)
                },
                color = TellyportColors.TextSecondary,
                fontSize = TellyportTextSize.Secondary,
                fontWeight = FontWeight.Medium
            )
        }

        // Responsive two-pane (TV / tablet) vs single-pane picker (narrow mobile)
        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val isWideLayout = maxWidth >= 680.dp

            if (isWideLayout) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // Left pane: scrollable fuzzy-filtered apps list
                    Box(
                        modifier = Modifier
                            .weight(1.15f)
                            .fillMaxHeight()
                    ) {
                        AppListPane(
                            entries = filteredEntries,
                            selectedPackageName = selectedEntry?.packageName,
                            isLoading = state.isLoadingInstalledApps && allEntries.isEmpty(),
                            hasActiveFilter = searchQuery.isNotBlank() || filterMode != AppFilterMode.ALL,
                            firstItemFocusRequester = appListFocusRequester,
                            onSelectApp = { entry ->
                                selectedPackageName = entry.packageName
                                pendingPickerFocus = true
                            },
                            onClearFilter = {
                                searchQuery = ""
                                filterMode = AppFilterMode.ALL
                            }
                        )
                    }

                    // Right pane: Profile / VPN / Country selector for the chosen app
                    Box(
                        modifier = Modifier
                            .weight(0.85f)
                            .fillMaxHeight()
                    ) {
                        ProfileSelectorPane(
                            selectedApp = selectedEntry,
                            profiles = state.profiles,
                            showSelectedAppHeader = false,
                            firstOptionFocusRequester = profilePickerFocusRequester,
                            onAssignProfile = { targetProfileId ->
                                selectedEntry?.let { entry ->
                                    onAssignAppToProfile(entry.packageName, entry.label, targetProfileId)
                                }
                            },
                            onEditProfile = onEditProfile,
                            onCreateProfile = onCreateProfile
                        )
                    }
                }
            } else {
                // Compact screen: toggle between filtered list and full-width profile selector
                BackHandler(enabled = compactPickerOpen) {
                    compactPickerOpen = false
                }
                if (compactPickerOpen && selectedEntry != null) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        TellyportSecondaryButton(
                            text = stringResource(R.string.back_to_app_list),
                            icon = Icons.AutoMirrored.Rounded.ArrowBack,
                            onClick = { compactPickerOpen = false }
                        )
                        Box(modifier = Modifier.weight(1f)) {
                            ProfileSelectorPane(
                                selectedApp = selectedEntry,
                                profiles = state.profiles,
                                showSelectedAppHeader = true,
                                firstOptionFocusRequester = profilePickerFocusRequester,
                                onAssignProfile = { targetProfileId ->
                                    onAssignAppToProfile(selectedEntry.packageName, selectedEntry.label, targetProfileId)
                                    compactPickerOpen = false
                                },
                                onEditProfile = onEditProfile,
                                onCreateProfile = onCreateProfile
                            )
                        }
                    }
                } else {
                    AppListPane(
                        entries = filteredEntries,
                        selectedPackageName = selectedEntry?.packageName,
                        isLoading = state.isLoadingInstalledApps && allEntries.isEmpty(),
                        hasActiveFilter = searchQuery.isNotBlank() || filterMode != AppFilterMode.ALL,
                        firstItemFocusRequester = appListFocusRequester,
                        onSelectApp = { entry ->
                            selectedPackageName = entry.packageName
                            compactPickerOpen = true
                        },
                        onClearFilter = {
                            searchQuery = ""
                            filterMode = AppFilterMode.ALL
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun AppListPane(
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
private fun AppRowCard(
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
                    if (!entry.isInstalled) {
                        InfoBadge(
                            text = stringResource(R.string.not_installed),
                            containerColor = TellyportColors.Background,
                            contentColor = TellyportColors.TextMuted
                        )
                    }
                }
                Text(
                    text = entry.packageName,
                    color = TellyportColors.TextMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = TellyportTextSize.Label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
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
private fun ProfileSelectorPane(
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
private fun DirectOptionCard(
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
private fun ProfileOptionCard(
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

@Composable
private fun AppIconOrMonogram(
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

private fun loadAppIconBitmap(context: Context, packageName: String): ImageBitmap? {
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
        android.util.Log.d("AppConfigurator", "Failed to load app icon bitmap", ex)
        null
    }
}
