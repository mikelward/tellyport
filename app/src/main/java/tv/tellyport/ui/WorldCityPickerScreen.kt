package tv.tellyport.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import tv.tellyport.R
import tv.tellyport.data.WorldCity
import tv.tellyport.data.WorldCityCatalog
import tv.tellyport.data.WorldCountryGroup
import tv.tellyport.ui.components.TellyportClickableSurface
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.components.TellyportTvTextField
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTextSize

/**
 * Full-screen D-Pad and keyboard friendly country/city drill-down and fuzzy city picker for
 * selecting a mock-location city in the profile editor.
 *
 * Initial focus lands on the first country row; pressing Up once focuses the fuzzy filter and
 * opens the keyboard. Picking a multi-city country drills down to its cities; picking a
 * single-city country selects that city immediately.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun WorldCityPickerScreen(
    title: String = stringResource(R.string.select_mock_location_city_1m_pop),
    initialSelectedCityId: String? = null,
    cities: List<WorldCity> = WorldCityCatalog.cities,
    onBack: () -> Unit,
    onSelectCity: (WorldCity) -> Unit
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var drilledCountryCode by rememberSaveable { mutableStateOf<String?>(null) }

    // The country chosen now comes first, so changing city doesn't mean finding it again.
    val countries = remember(cities, initialSelectedCityId) {
        WorldCityCatalog.groupByCountry(cities)
            .sortedByDescending { group -> group.cities.any { it.id == initialSelectedCityId } }
    }
    val drilledCountry = remember(countries, drilledCountryCode) {
        drilledCountryCode?.let { code -> countries.firstOrNull { it.countryCode == code } }
    }

    val searchScope = remember(cities, drilledCountry) {
        drilledCountry?.cities ?: cities
    }
    val filteredCities = remember(searchQuery, searchScope) {
        if (searchQuery.isBlank()) {
            drilledCountry?.cities.orEmpty()
        } else {
            WorldCityCatalog.search(query = searchQuery, source = searchScope)
        }
    }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val setQuery: (String) -> Unit = { query ->
        searchQuery = query
        // The countries come back from the top, not from as far down as the matches were.
        if (query.isBlank()) scope.launch { listState.scrollToItem(0) }
    }
    val filterFocus = remember { FocusRequester() }
    val firstListItemFocus = remember { FocusRequester() }
    val returnCountryFocus = remember { FocusRequester() }
    var returnToCountryCode by remember { mutableStateOf<String?>(null) }

    val handleBack = {
        val current = drilledCountry
        if (current != null) {
            returnToCountryCode = current.countryCode
            drilledCountryCode = null
            searchQuery = ""
        } else {
            onBack()
        }
    }

    BackHandler { handleBack() }

    // Initial focus lands on the first country (or first city after drilling down), or back on
    // the country just closed when returning via Back.
    LaunchedEffect(drilledCountryCode, countries.isNotEmpty()) {
        if (searchQuery.isBlank() && (drilledCountry != null || countries.isNotEmpty())) {
            val returningCode = if (drilledCountryCode == null) returnToCountryCode else null
            if (returningCode != null) {
                val idx = countries.indexOfFirst { it.countryCode == returningCode }
                if (idx >= 0) {
                    listState.scrollToItem(idx)
                    try {
                        returnCountryFocus.requestFocus()
                    } catch (ex: IllegalStateException) {
                        // Country row may not be attached yet on the transition frame.
                        tv.tellyport.log.TellyportLog.event("worldCityPicker: Return country focus request skipped")
                    }
                    returnToCountryCode = null
                    return@LaunchedEffect
                }
                returnToCountryCode = null
            }
            listState.scrollToItem(0)
            try {
                firstListItemFocus.requestFocus()
            } catch (ex: IllegalStateException) {
                // List item may not be attached yet while transitioning between country and city lists.
                tv.tellyport.log.TellyportLog.event("worldCityPicker: Initial focus request skipped")
            }
        }
    }

    LaunchedEffect(searchQuery) {
        if (searchQuery.isNotBlank()) {
            listState.scrollToItem(0)
        }
    }

    val showingCities = searchQuery.isNotBlank() || drilledCountry != null

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TellyportColors.Background)
            .padding(horizontal = 28.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                TellyportSecondaryButton(
                    text = stringResource(R.string.back),
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    onClick = handleBack
                )
                Column {
                    Text(
                        text = drilledCountry?.let {
                            val flag = countryFlag(it.countryCode)
                            if (flag != null) "$flag ${it.country}" else it.country
                        } ?: title,
                        color = TellyportColors.TextPrimary,
                        fontSize = TellyportTextSize.Title,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (showingCities) {
                            stringResource(R.string.cities, filteredCities.size)
                        } else {
                            stringResource(R.string.vpn_countries_count, countries.size)
                        },
                        color = TellyportColors.TextSecondary,
                        fontSize = TellyportTextSize.Secondary
                    )
                }
            }
        }

        // Fuzzy filter box: pressing Up from the first list row focuses here and opens the keyboard.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TellyportTvTextField(
                value = searchQuery,
                onValueChange = setQuery,
                placeholder = {
                    Text(
                        text = drilledCountry?.let {
                            stringResource(R.string.vpn_filter_cities_in_country, it.country)
                        } ?: stringResource(
                            if (isTelevision()) R.string.vpn_filter_countries_or_cities_tv else R.string.vpn_filter_countries_or_cities
                        ),
                        color = TellyportColors.TextMuted,
                        fontSize = TellyportTextSize.Secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = stringResource(R.string.search_world_cities),
                        tint = TellyportColors.Primary,
                        modifier = Modifier.size(20.dp)
                    )
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        try {
                            firstListItemFocus.requestFocus()
                        } catch (ex: IllegalStateException) {
                            // No matching rows or index 0 scrolled out of view.
                            tv.tellyport.log.TellyportLog.event("worldCityPicker: Search focus request skipped")
                        }
                    }
                ),
                openKeyboardOnFocus = true,
                focusRequester = filterFocus,
                focusTag = "world_city_filter",
                modifier = Modifier
                    .weight(1f)
                    .focusProperties {
                        val hasRows = if (showingCities) filteredCities.isNotEmpty() else countries.isNotEmpty()
                        down = when {
                            !hasRows -> FocusRequester.Cancel
                            listState.firstVisibleItemIndex == 0 -> firstListItemFocus
                            else -> FocusRequester.Default
                        }
                    },
                shape = RoundedCornerShape(12.dp),
                containerColor = TellyportColors.Surface
            )

            if (searchQuery.isNotEmpty()) {
                TellyportSecondaryButton(
                    text = stringResource(R.string.clear),
                    icon = Icons.Rounded.Clear,
                    onClick = {
                        setQuery("")
                        try {
                            filterFocus.requestFocus()
                        } catch (ex: IllegalStateException) {
                            // Filter may already hold focus when clearing.
                            tv.tellyport.log.TellyportLog.event("worldCityPicker: Clear focus request skipped")
                        }
                    }
                )
            }
        }

        Box(modifier = Modifier.weight(1f)) {
            if (showingCities) {
                if (filteredCities.isEmpty()) {
                    Text(
                        text = stringResource(R.string.vpn_no_matching_cities, searchQuery.trim()),
                        color = TellyportColors.TextSecondary,
                        fontSize = TellyportTextSize.Body
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(filteredCities, key = { _, city -> city.id }) { index, city ->
                            WorldCityRowCard(
                                city = city,
                                isSelected = city.id == initialSelectedCityId,
                                modifier = if (index == 0) {
                                    Modifier
                                        .focusRequester(firstListItemFocus)
                                        .focusProperties { up = filterFocus }
                                } else {
                                    Modifier
                                },
                                onClick = { onSelectCity(city) }
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(countries, key = { _, group -> group.countryCode }) { index, group ->
                        val rowModifier = Modifier
                            .then(
                                if (index == 0) {
                                    Modifier
                                        .focusRequester(firstListItemFocus)
                                        .focusProperties { up = filterFocus }
                                } else {
                                    Modifier
                                }
                            )
                            .then(
                                if (group.countryCode == returnToCountryCode) {
                                    Modifier.focusRequester(returnCountryFocus)
                                } else {
                                    Modifier
                                }
                            )
                        WorldCountryRowCard(
                            group = group,
                            selected = group.cities.any { it.id == initialSelectedCityId },
                            modifier = rowModifier,
                            onClick = {
                                if (group.cities.size == 1) {
                                    onSelectCity(group.cities.first())
                                } else {
                                    drilledCountryCode = group.countryCode
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WorldCountryRowCard(
    group: WorldCountryGroup,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val flag = countryFlag(group.countryCode)
    val title = if (flag != null) "$flag  ${group.country}" else group.country
    val subtitle = if (group.cities.size == 1) {
        group.cities.first().name
    } else {
        pluralStringResource(R.plurals.world_country_city_count, group.cities.size, group.cities.size)
    }

    TellyportClickableSurface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        containerColor = if (selected) TellyportColors.SurfaceElevated else TellyportColors.Surface,
        contentColor = TellyportColors.TextPrimary,
        focusedContainerColor = TellyportColors.SurfaceFocused,
        focusedContentColor = Color.White,
        border = BorderStroke(1.dp, if (selected) TellyportColors.Primary else TellyportColors.BorderSubtle),
        focusedBorder = BorderStroke(2.dp, TellyportColors.FocusRing),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    color = TellyportColors.TextPrimary,
                    fontSize = TellyportTextSize.Body,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    color = TellyportColors.TextSecondary,
                    fontSize = TellyportTextSize.Secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (group.cities.size > 1) {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = TellyportColors.TextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun WorldCityRowCard(
    city: WorldCity,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    TellyportClickableSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        containerColor = if (isSelected) TellyportColors.SurfaceElevated else TellyportColors.Surface,
        contentColor = TellyportColors.TextPrimary,
        focusedContainerColor = TellyportColors.SurfaceFocused,
        focusedContentColor = Color.White,
        border = BorderStroke(
            width = if (isSelected) 1.75.dp else 1.dp,
            color = if (isSelected) TellyportColors.Primary else TellyportColors.BorderSubtle
        ),
        focusedBorder = BorderStroke(2.5.dp, TellyportColors.FocusRing),
        focusedScale = 1.015f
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
                    .background(if (isSelected) TellyportColors.Primary else TellyportColors.InfoContainer)
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = city.regionCode,
                    color = if (isSelected) TellyportColors.OnPrimary else TellyportColors.Primary,
                    fontSize = TellyportTextSize.Secondary,
                    fontWeight = FontWeight.Bold
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = city.name,
                    color = TellyportColors.TextPrimary,
                    fontSize = TellyportTextSize.Body,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = city.subtitle,
                    color = TellyportColors.TextSecondary,
                    fontSize = TellyportTextSize.Secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (isSelected) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = stringResource(R.string.selected),
                    tint = TellyportColors.Primary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
