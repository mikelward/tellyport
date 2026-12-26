package tv.tellyport.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.mikelward.androidlog.safe
import tv.tellyport.R
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.log.TellyportLog
import tv.tellyport.ui.components.InfoBadge
import tv.tellyport.ui.components.TellyportClickableSurface
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.components.TellyportTvTextField
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTextSize

/** Apps under the profile they open with; [profile] is null for those that don't switch. */
internal data class AppSection(val profile: RegionalProfile?, val apps: List<ConfigurableAppEntry>)

/**
 * A section for each profile, then the apps that don't switch. While searching, only the sections
 * with a match.
 */
internal fun appSections(
    apps: List<ConfigurableAppEntry>,
    profiles: List<RegionalProfile>,
    searching: Boolean
): List<AppSection> {
    val byProfile = linkedMapOf<String?, MutableList<ConfigurableAppEntry>>()
    for (app in apps) {
        if (app.assignedProfiles.isEmpty()) {
            byProfile.getOrPut(null) { mutableListOf() }.add(app)
        } else {
            for (profile in app.assignedProfiles) {
                byProfile.getOrPut(profile.id) { mutableListOf() }.add(app)
            }
        }
    }
    return (profiles.map { AppSection(it, byProfile[it.id].orEmpty()) } + AppSection(null, byProfile[null].orEmpty()))
        .filter { it.apps.isNotEmpty() || (it.profile != null && !searching) }
}

/**
 * Settings' Apps page: every app under the profile it opens with. Selecting one offers the others,
 * beside the apps on a TV and over them on a phone.
 */
@Composable
fun AppsScreen(
    state: TellyportUiState,
    onBack: () -> Unit,
    onAssignAppToProfile: (packageName: String, appLabel: String, targetProfileId: String?) -> Unit,
    onCreateProfile: () -> Unit,
    onDismissBanner: () -> Unit,
    /** An app to go straight to, as selecting it would. */
    showApp: String? = null,
    onShownApp: () -> Unit = {}
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selectedPackage by rememberSaveable { mutableStateOf<String?>(null) }
    var sheetOpen by rememberSaveable { mutableStateOf(false) }

    val allApps = remember(state.installedApps, state.profiles) {
        AppFuzzyMatcher.buildConfigurableAppList(state.installedApps, state.profiles)
    }
    val sections = remember(allApps, state.profiles, query) {
        appSections(AppFuzzyMatcher.filterAndRank(allApps, query), state.profiles, searching = query.isNotBlank())
    }
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    val shown = sections.flatMap { it.apps }
    val selected = shown.firstOrNull { it.packageName == selectedPackage }
        ?: if (wide) shown.firstOrNull() else null
    LaunchedEffect(sheetOpen, selected) {
        if (sheetOpen && selected == null) sheetOpen = false
    }

    val firstApp = remember { FocusRequester() }
    val currentOption = remember { FocusRequester() }
    var focusPicker by remember { mutableStateOf(false) }
    LaunchedEffect(focusPicker) {
        if (focusPicker) {
            focusPicker = false
            runCatching { currentOption.requestFocus() }
                .onFailure { TellyportLog.event("apps: Couldn't focus the profile picker: %s", safe(it.javaClass.simpleName)) }
        }
    }

    LaunchedEffect(showApp, allApps, state.isLoadingInstalledApps) {
        // The list may still be on its way.
        if (showApp == null || state.isLoadingInstalledApps) return@LaunchedEffect
        if (allApps.any { it.packageName == showApp }) {
            query = ""
            selectedPackage = showApp
            if (wide) focusPicker = true else sheetOpen = true
        } else {
            TellyportLog.event("apps: The app asked for isn't in the list")
        }
        onShownApp()
    }

    val search = @Composable { modifier: Modifier ->
        SearchField(query, { query = it }, modifier) {
            runCatching { firstApp.requestFocus() }
                .onFailure { TellyportLog.event("apps: Couldn't focus the first match: %s", safe(it.javaClass.simpleName)) }
        }
    }
    val picker = @Composable { app: ConfigurableAppEntry ->
        ProfilePicker(
            app = app,
            profiles = state.profiles,
            currentOption = currentOption,
            onPick = { id ->
                if (id == null) {
                    sheetOpen = false
                    if (app.assignedProfiles.isNotEmpty()) onAssignAppToProfile(app.packageName, app.label, null)
                } else {
                    onAssignAppToProfile(app.packageName, app.label, id)
                }
            },
            onCreateProfile = onCreateProfile
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TellyportColors.Background)
            .padding(horizontal = if (wide) 28.dp else 20.dp)
            .padding(top = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            TellyportSecondaryButton(
                text = stringResource(R.string.back),
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                onClick = onBack
            )
            Text(
                text = stringResource(R.string.apps_2),
                color = TellyportColors.TextPrimary,
                fontSize = TellyportTextSize.Title,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (wide) search(Modifier.width(PickerWidth))
        }
        if (!wide) search(Modifier.fillMaxWidth())
        SettingsBanner(state.bannerMessage, onDismissBanner)

        Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            if (allApps.isEmpty() || (shown.isEmpty() && query.isNotBlank())) {
                Text(
                    text = stringResource(
                        when {
                            allApps.isNotEmpty() -> R.string.no_apps_match_your_current_filter
                            state.isLoadingInstalledApps -> R.string.scanning_installed_apps
                            else -> R.string.no_launchable_apps_were_discovered_on
                        }
                    ),
                    color = TellyportColors.TextSecondary,
                    fontSize = TellyportTextSize.Body
                )
            } else {
                AppGrid(
                    sections = sections,
                    // On a phone the sheet names the app; nothing is chosen until one's tapped.
                    selectedPackage = selected?.packageName.takeIf { wide },
                    firstApp = firstApp,
                    onSelect = { app ->
                        selectedPackage = app.packageName
                        if (wide) focusPicker = true else sheetOpen = true
                    },
                    modifier = Modifier.weight(1f)
                )
                if (wide && selected != null) {
                    Column(
                        modifier = Modifier
                            .width(PickerWidth)
                            .padding(bottom = 24.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(TellyportColors.Surface)
                    ) { picker(selected) }
                }
            }
        }
    }
    if (!wide && sheetOpen && selected != null) {
        PickerSheet(onDismiss = { sheetOpen = false }) { picker(selected) }
    }
}

private val PickerWidth = 300.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickerSheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = TellyportColors.Surface
    ) { content() }
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit, modifier: Modifier, onSearch: () -> Unit) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TellyportTvTextField(
            value = query,
            onValueChange = onChange,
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
                    contentDescription = null,
                    tint = TellyportColors.TextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
            modifier = Modifier.weight(1f),
            containerColor = TellyportColors.Surface
        )
        if (query.isNotEmpty()) {
            TellyportSecondaryButton(
                text = "",
                icon = Icons.Rounded.Clear,
                iconContentDescription = stringResource(R.string.clear),
                onClick = { onChange("") }
            )
        }
    }
}

@Composable
private fun AppGrid(
    sections: List<AppSection>,
    selectedPackage: String?,
    firstApp: FocusRequester,
    onSelect: (ConfigurableAppEntry) -> Unit,
    modifier: Modifier
) {
    val first = sections.firstNotNullOfOrNull { it.apps.firstOrNull() }?.packageName
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 92.dp),
        modifier = modifier,
        contentPadding = PaddingValues(bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        sections.forEach { section ->
            item(key = "section-${section.profile?.id}", span = { GridItemSpan(maxLineSpan) }) { SectionHeader(section) }
            items(section.apps, key = { "${section.profile?.id}:${it.packageName}" }) { app ->
                AppGridTile(
                    app = app,
                    isSelected = app.packageName == selectedPackage,
                    modifier = if (app.packageName == first && section == sections.firstOrNull { it.apps.isNotEmpty() }) Modifier.focusRequester(firstApp) else Modifier,
                    onClick = { onSelect(app) }
                )
            }
        }
    }
}

@Composable
private fun SectionHeader(section: AppSection) {
    Row(
        modifier = Modifier.padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        section.profile?.let { CountryBadge(it) }
        Text(
            text = section.profile?.name ?: stringResource(R.string.direct_no_vpn_unmapped),
            color = TellyportColors.TextPrimary,
            fontSize = TellyportTextSize.Body,
            fontWeight = FontWeight.SemiBold
        )
        if (section.apps.isEmpty()) {
            Text(
                text = stringResource(R.string.no_apps),
                color = TellyportColors.TextSecondary,
                fontSize = TellyportTextSize.Secondary
            )
        }
    }
}

@Composable
private fun CountryBadge(profile: RegionalProfile) {
    val badge = profile.displayIcon() ?: profile.regionCode.takeIf { it.isNotBlank() } ?: return
    InfoBadge(
        text = badge,
        containerColor = TellyportColors.InfoContainer,
        contentColor = TellyportColors.Primary
    )
}

@Composable
private fun AppGridTile(app: ConfigurableAppEntry, isSelected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    TellyportClickableSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().semantics { selected = isSelected },
        shape = RoundedCornerShape(12.dp),
        containerColor = Color.Transparent,
        contentColor = TellyportColors.TextPrimary,
        focusedContainerColor = TellyportColors.SurfaceFocused,
        focusedContentColor = Color.White,
        border = if (isSelected) BorderStroke(2.dp, TellyportColors.Primary) else null,
        focusedBorder = BorderStroke(2.5.dp, TellyportColors.FocusRing)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            AppIconOrMonogram(app.packageName, app.label, app.isInstalled, Modifier.size(56.dp))
            TileLabel(app.displayName, TellyportColors.TextPrimary)
            // The package name only when nothing else tells two apps apart.
            if (app.showPackage) TileLabel(app.packageName, TellyportColors.TextSecondary)
            if (!app.isInstalled) TileLabel(stringResource(R.string.not_installed), TellyportColors.TextSecondary)
        }
    }
}

@Composable
private fun TileLabel(text: String, color: Color) {
    Text(
        text = text,
        color = color,
        fontSize = TellyportTextSize.Label,
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )
}

/** Which profile(s) [app] opens with: each profile, then not switching. */
@Composable
internal fun ProfilePicker(
    app: ConfigurableAppEntry,
    profiles: List<RegionalProfile>,
    onPick: (String?) -> Unit,
    onCreateProfile: () -> Unit,
    /** Focuses the first profile it opens with now. */
    currentOption: FocusRequester = remember { FocusRequester() }
) {
    val assignedIds = remember(app.assignedProfiles) { app.assignedProfiles.mapTo(hashSetOf()) { it.id } }
    val firstAssignedId = app.assignedProfiles.firstOrNull()?.id
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.padding(bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AppIconOrMonogram(app.packageName, app.label, app.isInstalled, Modifier.size(44.dp))
            Column {
                Text(
                    text = app.displayName,
                    color = TellyportColors.TextPrimary,
                    fontSize = TellyportTextSize.Heading,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(R.string.opens_with),
                    color = TellyportColors.TextSecondary,
                    fontSize = TellyportTextSize.Secondary
                )
            }
        }
        if (profiles.isEmpty()) {
            Text(
                text = stringResource(R.string.no_profiles_yet),
                color = TellyportColors.TextSecondary,
                fontSize = TellyportTextSize.Body
            )
            TellyportSecondaryButton(
                text = stringResource(R.string.new_profile),
                icon = Icons.Rounded.Add,
                onClick = onCreateProfile,
                modifier = Modifier.focusRequester(currentOption)
            )
        } else {
            profiles.forEach { profile ->
                val selected = profile.id in assignedIds
                PickerOption(
                    label = profile.name,
                    warning = stringResource(R.string.vpn_backend_unconfigured)
                        .takeIf { profile.vpnBackend == VpnBackend.UNCONFIGURED },
                    isSelected = selected,
                    focusTarget = profile.id == firstAssignedId,
                    currentOption = currentOption,
                    onClick = { onPick(profile.id) }
                )
            }
            PickerOption(
                label = stringResource(R.string.direct_no_vpn_unmapped),
                warning = null,
                isSelected = assignedIds.isEmpty(),
                focusTarget = assignedIds.isEmpty(),
                currentOption = currentOption,
                onClick = { onPick(null) }
            )
        }
    }
}

@Composable
private fun PickerOption(
    label: String,
    warning: String?,
    isSelected: Boolean,
    focusTarget: Boolean,
    currentOption: FocusRequester,
    onClick: () -> Unit
) {
    TellyportClickableSurface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (focusTarget) Modifier.focusRequester(currentOption) else Modifier)
            .semantics { selected = isSelected },
        shape = RoundedCornerShape(12.dp),
        containerColor = if (isSelected) TellyportColors.InfoContainer else TellyportColors.SurfaceElevated,
        contentColor = TellyportColors.TextPrimary,
        focusedContainerColor = TellyportColors.SurfaceFocused,
        focusedContentColor = Color.White,
        border = BorderStroke(
            width = if (isSelected) 2.dp else 1.dp,
            color = if (isSelected) TellyportColors.Primary else TellyportColors.BorderSubtle
        ),
        focusedBorder = BorderStroke(2.5.dp, TellyportColors.FocusRing),
        focusedScale = 1.02f,
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = label,
                    fontSize = TellyportTextSize.Body,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (warning != null) {
                    Text(text = warning, color = TellyportColors.Warning, fontSize = TellyportTextSize.Secondary)
                }
            }
            if (isSelected) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = TellyportColors.Primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}
