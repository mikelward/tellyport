package tv.tellyport.ui

import tv.tellyport.ui.components.TellyportClickableSurface
import tv.tellyport.R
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.LocationCity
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import tv.tellyport.data.WorldCity
import tv.tellyport.data.WorldCityCatalog
import tv.tellyport.ui.components.InfoBadge
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.components.TellyportSelectableChip
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTextSize

private data class QuickCountryFilter(
    /** Shown as-is; `null` means "All Countries". */
    val label: String?,
    val countryCode: String?
)

private val QUICK_COUNTRY_FILTERS = listOf(
    QuickCountryFilter(null, null),
    QuickCountryFilter("US", "US"),
    QuickCountryFilter("UK", "GB"),
    QuickCountryFilter("AU", "AU"),
    QuickCountryFilter("CA", "CA"),
    QuickCountryFilter("JP", "JP"),
    QuickCountryFilter("DE", "DE"),
    QuickCountryFilter("FR", "FR"),
    QuickCountryFilter("BR", "BR"),
    QuickCountryFilter("IN", "IN")
)

/**
 * Full-screen D-Pad and keyboard friendly fuzzy city picker covering all world cities with
 * population >= 1,000,000, for the profile editor.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorldCityPickerScreen(
    title: String = stringResource(R.string.select_mock_location_city_1m_pop),
    subtitle: String = stringResource(R.string.choose_any_world_city_over_1m),
    initialSelectedCityId: String? = null,
    onBack: () -> Unit,
    onSelectCity: (WorldCity) -> Unit
) {
    val allCities = remember { WorldCityCatalog.cities }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedCountryCode by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedCityId by rememberSaveable { mutableStateOf(initialSelectedCityId) }

    val countryFiltered = remember(allCities, selectedCountryCode) {
        val code = selectedCountryCode
        if (code == null) allCities else allCities.filter { it.countryCode == code }
    }
    val filteredCities = remember(countryFiltered, searchQuery) {
        WorldCityCatalog.search(query = searchQuery, source = countryFiltered)
    }

    val listState = rememberLazyListState()
    val listFocusRequester = remember { FocusRequester() }

    LaunchedEffect(filteredCities) {
        if (filteredCities.isEmpty()) {
            selectedCityId = null
        } else if (selectedCityId == null || filteredCities.none { it.id == selectedCityId }) {
            selectedCityId = filteredCities.first().id
        }
        if (searchQuery.isNotBlank()) {
            listState.scrollToItem(0)
        }
    }

    val selectedCity = remember(allCities, filteredCities, selectedCityId) {
        allCities.firstOrNull { it.id == selectedCityId } ?: filteredCities.firstOrNull()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TellyportColors.Background)
            .padding(horizontal = 28.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Header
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
                    onClick = onBack
                )
                Column {
                    Text(
                        text = title,
                        color = TellyportColors.TextPrimary,
                        fontSize = TellyportTextSize.Title,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = stringResource(R.string.cities_offline, subtitle, allCities.size),
                        color = TellyportColors.TextSecondary,
                        fontSize = TellyportTextSize.Secondary
                    )
                }
            }

        }

        // Fuzzy search box
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            tv.tellyport.ui.components.TellyportTvTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = {
                    Text(
                        text = stringResource(R.string.fuzzy_search_city_country_state_or),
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
                    onSearch = { runCatching { listFocusRequester.requestFocus() } }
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

        // Quick country filter chips & match count
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                QUICK_COUNTRY_FILTERS.forEach { filter ->
                    TellyportSelectableChip(
                        label = filter.label ?: stringResource(R.string.all_countries),
                        selected = selectedCountryCode == filter.countryCode,
                        onClick = { selectedCountryCode = filter.countryCode }
                    )
                }
            }

            Spacer(Modifier.width(12.dp))
            Text(
                text = if (searchQuery.isBlank()) {
                    stringResource(R.string.cities, filteredCities.size)
                } else {
                    stringResource(R.string.matches, filteredCities.size)
                },
                color = TellyportColors.TextSecondary,
                fontSize = TellyportTextSize.Secondary,
                fontWeight = FontWeight.Medium
            )
        }

        Box(modifier = Modifier.weight(1f)) {
            CityListPane(
                cities = filteredCities,
                selectedCityId = selectedCity?.id,
                listState = listState,
                firstItemFocusRequester = listFocusRequester,
                hasActiveFilter = searchQuery.isNotBlank() || selectedCountryCode != null,
                onCityClick = onSelectCity,
                onClearFilter = {
                    searchQuery = ""
                    selectedCountryCode = null
                }
            )
        }
    }
}

@Composable
private fun CityListPane(
    cities: List<WorldCity>,
    selectedCityId: String?,
    listState: androidx.compose.foundation.lazy.LazyListState,
    firstItemFocusRequester: FocusRequester,
    hasActiveFilter: Boolean,
    onCityClick: (WorldCity) -> Unit,
    onClearFilter: () -> Unit
) {
    if (cities.isEmpty()) {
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
                imageVector = Icons.Rounded.LocationCity,
                contentDescription = null,
                tint = TellyportColors.TextMuted,
                modifier = Modifier.size(40.dp)
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.no_world_cities_1m_population_matched),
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
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(cities, key = { it.id }) { city ->
            val isFirst = cities.firstOrNull()?.id == city.id
            WorldCityRowCard(
                city = city,
                isSelected = city.id == selectedCityId,
                modifier = if (isFirst) Modifier.focusRequester(firstItemFocusRequester) else Modifier,
                onClick = { onCityClick(city) }
            )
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

            InfoBadge(
                text = stringResource(R.string.pop, city.formattedPopulation),
                containerColor = TellyportColors.Background,
                contentColor = TellyportColors.TextSecondary
            )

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
