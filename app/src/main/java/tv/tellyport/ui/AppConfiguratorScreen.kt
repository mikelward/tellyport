package tv.tellyport.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import tv.tellyport.R
import tv.tellyport.data.RegionalProfile
import tv.tellyport.ui.components.TellyportPrimaryButton
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.components.TellyportSelectableChip
import tv.tellyport.ui.components.TellyportTvTextField
import tv.tellyport.ui.theme.TellyportColors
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
