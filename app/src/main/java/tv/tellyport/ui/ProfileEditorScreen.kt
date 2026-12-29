package tv.tellyport.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.BorderStroke
import tv.tellyport.phone.PhoneEntryFor
import tv.tellyport.ui.components.TellyportSwitchRow
import androidx.compose.ui.semantics.semantics
import tv.tellyport.R
import androidx.annotation.StringRes
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.LocationCity
import androidx.compose.material.icons.rounded.Save
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import tv.tellyport.data.ProfilePresets
import tv.tellyport.data.ProfileRepository
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.ExitPlace
import tv.tellyport.data.ExitPlaces
import tv.tellyport.data.WorldCity
import tv.tellyport.data.WorldCityCatalog
import tv.tellyport.data.normalizeProfileIcon
import tv.tellyport.ui.components.TellyportFocusFlowRow
import tv.tellyport.ui.components.TellyportFocusFlowRowScope
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.components.TellyportSelectableChip
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.data.WireGuardServer
import tv.tellyport.vpn.MullvadRelayList
import tv.tellyport.vpn.toLocationOptions
import java.util.UUID
import tv.tellyport.ui.theme.TellyportTextSize

private val PRESET_PROFILE_ICONS = listOf("🏠", "✈️", "📺", "🎬", "⚽", "🌍", "🎮", "⭐")

@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
fun ProfileEditorScreen(
    existingProfile: RegionalProfile?,
    initialCity: WorldCity? = null,
    /** A WireGuard server a new profile starts with, from a config the phone sent. */
    initialServer: WireGuardServer? = null,
    /** A Built-in Tailscale exit node a new profile starts with. */
    initialExitNode: tv.tellyport.vpn.TailscaleExitNode? = null,
    /** A VPN backend a new profile starts with (e.g. Mullvad from Settings → VPN). */
    initialBackend: VpnBackend? = null,
    allProfiles: List<RegionalProfile>,
    installedApps: List<InstalledTvApp>,
    discoveredExitNodes: List<tv.tellyport.vpn.TailscaleExitNode> = emptyList(),
    onSave: (RegionalProfile) -> Unit,
    onCancel: () -> Unit,
    onDelete: ((RegionalProfile) -> Unit)? = null,
    builtInTailscaleAvailable: Boolean = true,
    setUpBackends: Set<VpnBackend> = emptySet(),
    mullvadSignedIn: Boolean = false,
    mullvadRelays: MullvadRelayList? = null,
    /** Asks for Mullvad's server list, when the editor needs it and has none. */
    onNeedMullvadRelays: () -> Unit = {},
    mullvadSigningIn: Boolean = false,
    mullvadSignInMessage: String? = null,
    onSignInMullvad: (String) -> Unit = {},
    nordVpnSignedIn: Boolean = false,
    nordVpnRelays: tv.tellyport.vpn.NordVpnRelayList? = null,
    onNeedNordVpnRelays: () -> Unit = {},
    nordVpnSigningIn: Boolean = false,
    nordVpnSignInMessage: String? = null,
    onSignInNordVpn: (String) -> Unit = {},
    phoneEntry: PhoneEntryState = PhoneEntryState.Off,
    onStartPhoneEntry: (PhoneEntryFor) -> Unit = {},
    onStopPhoneEntry: () -> Unit = {},
    /** WireGuard servers sent or uploaded for this profile, until [onTookServersFromPhone]. */
    serversFromPhone: List<WireGuardServer> = emptyList(),
    onTookServersFromPhone: (List<WireGuardServer>) -> Unit = {},
    wireGuardUploadMessage: String? = null,
    onUploadConfigFiles: () -> Unit = {},
    /** Last observed egress network provider per WireGuard server name, for this profile. */
    serverProviders: Map<String, String> = emptyMap(),
    /** User Good/Bad ratings per built-in VPN server key. */
    serverRatings: Map<String, tv.tellyport.data.ServerRating> = emptyMap(),
    onRateServer: (String, tv.tellyport.data.ServerRating?) -> Unit = { _, _ -> },
    /** Networks saved on this device; null when Tellyport can't see or switch them, without Shizuku. */
    savedWifiNetworks: List<String>? = null,
    currentWifi: String? = null,
    /** Where this profile's VPN or Wi-Fi comes out right now, to set its city from; null when not on. */
    exitPlace: ExitPlace? = null,
    /** Progress and outcome of automatic or manual GeoIP location detection in the editor. */
    locationDetection: EditorLocationDetection = EditorLocationDetection.Idle,
    /** Whether choosing a VPN/Wi-Fi on a new profile should automatically run GeoIP detection. */
    autoDetectLocation: Boolean = true,
    /** True when another app's VPN (not managed by Tellyport) is currently connected. */
    externalVpnActive: Boolean = false,
    onDetectLocation: (RegionalProfile) -> Unit = {}
) {
    var name by remember(existingProfile, initialCity, initialExitNode) {
        mutableStateOf(existingProfile?.name ?: initialCity?.name ?: initialExitNode?.hostName ?: "")
    }
    // The city the name came from: while the name is still that, it follows the city.
    var lastAutoCityName by remember(existingProfile, initialCity) {
        mutableStateOf(
            initialCity?.name
                ?: existingProfile?.let { WorldCityCatalog.findNearestCity(it.latitude, it.longitude)?.name }
        )
    }
    // Blank until a city is chosen, so a new profile is never saved somewhere nobody picked.
    var regionCode by remember(existingProfile, initialCity) {
        mutableStateOf(existingProfile?.regionCode ?: initialCity?.regionCode ?: "")
    }
    var iconText by remember(existingProfile) {
        mutableStateOf(existingProfile?.icon.orEmpty())
    }
    var latitudeText by remember(existingProfile, initialCity) {
        mutableStateOf((existingProfile?.latitude ?: initialCity?.latitude)?.toString() ?: "")
    }
    var longitudeText by remember(existingProfile, initialCity) {
        mutableStateOf((existingProfile?.longitude ?: initialCity?.longitude)?.toString() ?: "")
    }
    var altitudeText by remember(existingProfile, initialCity) {
        mutableStateOf((existingProfile?.altitude ?: initialCity?.altitudeMeters ?: 10.0).toString())
    }
    var accuracyText by remember(existingProfile) {
        mutableStateOf((existingProfile?.accuracyMeters ?: 5.0f).toString())
    }
    var vpnBackend by remember(existingProfile, initialServer, initialExitNode, initialBackend) {
        mutableStateOf(
            existingProfile?.vpnBackend
                ?: when {
                    initialServer != null -> VpnBackend.WIREGUARD
                    initialExitNode != null -> VpnBackend.TAILSCALE_EMBEDDED
                    initialBackend != null -> initialBackend
                    else -> VpnBackend.UNCONFIGURED
                }
        )
    }
    var tunnelName by remember(existingProfile, initialExitNode) {
        mutableStateOf(existingProfile?.takeIf { it.vpnBackend != VpnBackend.WIFI }?.tunnelName ?: initialExitNode?.hostName ?: "")
    }
    var servers by remember(existingProfile, initialServer) {
        mutableStateOf(existingProfile?.servers ?: listOfNotNull(initialServer))
    }
    var mullvadLocation by remember(existingProfile) { mutableStateOf(existingProfile?.mullvadLocation) }
    var mullvadProvider by remember(existingProfile) { mutableStateOf(existingProfile?.mullvadProvider) }
    var nordVpnLocation by remember(existingProfile) { mutableStateOf(existingProfile?.nordVpnLocation) }
    var nordVpnDedicatedServer by remember(existingProfile) { mutableStateOf(existingProfile?.nordVpnDedicatedServer) }
    // Apart from the tunnel's name, so changing between the two never leaves one's name in the other.
    var wifiNetwork by remember(existingProfile) {
        mutableStateOf(existingProfile?.takeIf { it.vpnBackend == VpnBackend.WIFI }?.tunnelName ?: "")
    }
    var mappedPackages by remember(existingProfile) {
        mutableStateOf(existingProfile?.mappedPackages ?: emptyList())
    }
    var customPackageInput by remember { mutableStateOf("") }
    var setLocation by remember(existingProfile) {
        mutableStateOf(existingProfile?.setLocation ?: true)
    }
    var autoLaunchApp by remember(existingProfile) {
        mutableStateOf(existingProfile?.autoLaunchApp ?: false)
    }
    var validationError by remember { mutableStateOf<String?>(null) }
    val appNames = remember(installedApps, mappedPackages) { AppNames(installedApps, mappedPackages) }
    val installedPackages = remember(installedApps) { installedApps.mapTo(HashSet()) { it.packageName } }
    val resources = LocalResources.current

    var citySearchQuery by remember { mutableStateOf("") }
    var showFullCityBrowser by remember { mutableStateOf(false) }
    var vpnLocationBrowserBackend by remember { mutableStateOf<VpnBackend?>(null) }
    var pendingVpnFocusTarget by remember { mutableStateOf<String?>(null) }
    var showAdvanced by remember { mutableStateOf(false) }
    var showInstalledApps by remember { mutableStateOf(false) }
    var showOtherApps by remember { mutableStateOf(false) }

    val allWorldCities = remember { WorldCityCatalog.cities }
    val inlineCityMatches = remember(citySearchQuery, allWorldCities) {
        if (citySearchQuery.isBlank()) {
            emptyList()
        } else {
            WorldCityCatalog.search(query = citySearchQuery, limit = 8, source = allWorldCities)
        }
    }

    val vpnFirstFocus = remember { FocusRequester() }
    val findCityFocus = remember { FocusRequester() }
    val browseAllCitiesFocus = remember { FocusRequester() }
    val nameFocus = remember { FocusRequester() }
    // The city just chosen leaves the screen with its list; the name it filled in is next.
    var focusName by remember { mutableStateOf(false) }
    var focusBrowseAllCities by remember { mutableStateOf(false) }

    val suggestName: (String, Boolean) -> Unit = { suggested, moveFocus ->
        if (name.isBlank() ||
            name == lastAutoCityName ||
            ProfilePresets.locationPresets.any { it.defaultName == name }
        ) {
            name = suggested
            lastAutoCityName = suggested
        }
        if (moveFocus) focusName = true
    }
    // True while the current coordinates came from picking a Mullvad/NordVPN city in this session,
    // so changing the VPN city updates the mock location without moving a manually chosen city.
    var locationFromVpn by remember(existingProfile) { mutableStateOf(false) }

    val applySelectedCity: (WorldCity, Boolean) -> Unit = { city, moveFocus ->
        suggestName(city.name, moveFocus)
        regionCode = city.regionCode
        latitudeText = city.latitude.toString()
        longitudeText = city.longitude.toString()
        altitudeText = city.altitudeMeters.toString()
        citySearchQuery = ""
        showFullCityBrowser = false
        locationFromVpn = false
    }
    val applyExitPlace: (ExitPlace, Boolean) -> Unit = { place, moveFocus ->
        val city = place.city
        if (city != null) {
            applySelectedCity(city, moveFocus)
        } else {
            suggestName(place.label, moveFocus)
            regionCode = place.regionCode
            latitudeText = place.latitude.toString()
            longitudeText = place.longitude.toString()
            altitudeText = place.altitudeMeters.toString()
            locationFromVpn = false
        }
    }
    val applyVpnCity: (String, String, Double, Double) -> Unit = { countryCode, cityName, lat, lon ->
        val pickedRegion = if (countryCode.equals("GB", ignoreCase = true)) "UK" else countryCode.uppercase()
        val differentCountry = regionCode.isNotBlank() && !regionCode.trim().equals(pickedRegion, ignoreCase = true)
        if (latitudeText.isBlank() || locationFromVpn || differentCountry) {
            val place = ExitPlaces.placeFor(
                tv.tellyport.data.VpnExit(city = cityName, countryCode = countryCode, latitude = lat, longitude = lon)
            )
            if (place != null) {
                applyExitPlace(place, false)
                locationFromVpn = true
            }
        }
    }

    val buildDraftForDetection: () -> RegionalProfile? = {
        val lat = latitudeText.trim().toDoubleOrNull()
        val lon = longitudeText.trim().toDoubleOrNull()
        val effectiveMullvad = if (vpnBackend == VpnBackend.MULLVAD) {
            effectiveMullvadLocation(mullvadLocation, mullvadRelays, regionCode, lat, lon) ?: mullvadLocation
        } else {
            null
        }
        val effectiveNordVpn = if (vpnBackend == VpnBackend.NORDVPN) {
            effectiveNordVpnLocation(nordVpnLocation, nordVpnRelays, regionCode, lat, lon) ?: nordVpnLocation
        } else {
            null
        }
        val ready = when (vpnBackend) {
            VpnBackend.UNCONFIGURED, VpnBackend.WG_TUNNEL -> false
            VpnBackend.WIREGUARD -> servers.isNotEmpty()
            VpnBackend.MULLVAD -> !effectiveMullvad.isNullOrBlank()
            VpnBackend.NORDVPN -> !effectiveNordVpn.isNullOrBlank()
            VpnBackend.TAILSCALE_EMBEDDED -> tunnelName.isNotBlank()
            VpnBackend.WIFI -> wifiNetwork.isNotBlank()
            VpnBackend.TAILSCALE, VpnBackend.SOCKS_WRAPPER, VpnBackend.NONE -> true
        }
        if (!ready) {
            null
        } else {
            RegionalProfile(
                id = existingProfile?.id ?: "__draft__",
                name = name.trim().ifEmpty { vpnBackend.displayName },
                regionCode = regionCode.trim().uppercase(),
                latitude = lat ?: 0.0,
                longitude = lon ?: 0.0,
                vpnBackend = vpnBackend,
                tunnelName = when (vpnBackend) {
                    VpnBackend.WIFI -> wifiNetwork.trim().ifEmpty { null }
                    VpnBackend.TAILSCALE, VpnBackend.TAILSCALE_EMBEDDED, VpnBackend.SOCKS_WRAPPER ->
                        tunnelName.trim().ifEmpty { null }
                    else -> null
                },
                servers = if (vpnBackend == VpnBackend.WIREGUARD) servers else emptyList(),
                mullvadLocation = effectiveMullvad,
                mullvadProvider = mullvadProvider.takeIf { effectiveMullvad != null && effectiveMullvad == mullvadLocation },
                nordVpnLocation = effectiveNordVpn,
                nordVpnDedicatedServer = nordVpnDedicatedServer.takeIf { effectiveNordVpn != null && effectiveNordVpn == nordVpnLocation },
                setLocation = false,
                autoLaunchApp = false
            )
        }
    }

    var lastAutoDetectedKey by remember(existingProfile) { mutableStateOf<String?>(null) }
    var lastAppliedDetectionSeq by remember(existingProfile) { mutableStateOf(-1L) }
    var pendingDetectionFingerprint by remember(existingProfile) { mutableStateOf<String?>(null) }

    val draftFingerprint = listOf(
        vpnBackend.name,
        servers.joinToString(",") { "${it.name}:${it.config.hashCode()}" },
        tunnelName.trim(),
        wifiNetwork.trim(),
        mullvadLocation.orEmpty(),
        nordVpnLocation.orEmpty(),
        nordVpnDedicatedServer.orEmpty(),
        regionCode.trim().uppercase(),
        latitudeText.trim(),
        longitudeText.trim()
    ).joinToString("|")

    val detectionTargetKey = if (existingProfile == null && latitudeText.isBlank()) {
        when (vpnBackend) {
            VpnBackend.WIREGUARD -> servers.firstOrNull()?.let { "wg:${it.name}:${it.config.hashCode()}" }
            VpnBackend.TAILSCALE_EMBEDDED -> tunnelName.trim().takeIf { entered ->
                entered.isNotEmpty() && discoveredExitNodes.any { it.matchesIdentifier(entered) }
            }?.let { "ts:$it" }
            VpnBackend.WIFI -> wifiNetwork.trim().takeIf { entered ->
                entered.isNotEmpty() &&
                    (savedWifiNetworks.orEmpty() + listOfNotNull(currentWifi)).any { it.trim() == entered }
            }?.let { "wifi:$it" }
            VpnBackend.NONE -> "none"
            else -> null
        }
    } else {
        null
    }
    val autoDetectTargetKey = detectionTargetKey.takeIf { autoDetectLocation && !externalVpnActive }

    val startLocationDetection: (RegionalProfile) -> Unit = { draft ->
        pendingDetectionFingerprint = draftFingerprint
        // Detecting by hand counts: it turns off another app's VPN, which would start this again.
        lastAutoDetectedKey = detectionTargetKey
        onDetectLocation(draft)
    }

    // While detecting, the VPN that's on is the one being detected, not another app's.
    val warnAboutOtherVpn = externalVpnActive && locationDetection !is EditorLocationDetection.Detecting

    LaunchedEffect(autoDetectTargetKey) {
        if (autoDetectTargetKey != null && autoDetectTargetKey != lastAutoDetectedKey) {
            val draft = buildDraftForDetection()
            if (draft != null) {
                startLocationDetection(draft)
            }
        }
    }

    LaunchedEffect(locationDetection, draftFingerprint) {
        if (locationDetection is EditorLocationDetection.Found &&
            locationDetection.seq != lastAppliedDetectionSeq
        ) {
            lastAppliedDetectionSeq = locationDetection.seq
            if (pendingDetectionFingerprint == draftFingerprint) {
                pendingDetectionFingerprint = null
                applyExitPlace(locationDetection.place, false)
            }
        }
    }

    if (vpnLocationBrowserBackend != null) {
        val backend = vpnLocationBrowserBackend
        val options = remember(backend, mullvadRelays, nordVpnRelays) {
            when (backend) {
                VpnBackend.MULLVAD -> mullvadRelays?.let { with(it) { toLocationOptions() } }.orEmpty()
                VpnBackend.NORDVPN -> nordVpnRelays?.let { with(it) { toLocationOptions() } }.orEmpty()
                else -> emptyList()
            }
        }
        val currentCode = when (backend) {
            VpnBackend.MULLVAD -> mullvadLocation
            VpnBackend.NORDVPN -> nordVpnLocation
            else -> null
        }
        VpnLocationPickerScreen(
            providerName = backend?.displayName.orEmpty(),
            options = options,
            selectedLocationCode = currentCode,
            onBack = {
                pendingVpnFocusTarget = VPN_FOCUS_BROWSE_ALL
                vpnLocationBrowserBackend = null
            },
            onSelectLocation = { option ->
                when (backend) {
                    VpnBackend.MULLVAD -> {
                        mullvadLocation = option.code
                        mullvadProvider = null
                    }
                    VpnBackend.NORDVPN -> {
                        nordVpnLocation = option.code
                        nordVpnDedicatedServer = null
                    }
                    else -> Unit
                }
                applyVpnCity(option.countryCode, option.shortName, option.latitude, option.longitude)
                pendingVpnFocusTarget = option.code
                vpnLocationBrowserBackend = null
            }
        )
        return
    }

    if (showFullCityBrowser) {
        val currentNearest = remember(latitudeText, longitudeText) {
            val lat = latitudeText.trim().toDoubleOrNull()
            val lon = longitudeText.trim().toDoubleOrNull()
            if (lat != null && lon != null) WorldCityCatalog.findNearestCity(lat, lon) else null
        }
        WorldCityPickerScreen(
            initialSelectedCityId = currentNearest?.id,
            onBack = {
                focusBrowseAllCities = true
                showFullCityBrowser = false
            },
            onSelectCity = { city -> applySelectedCity(city, true) }
        )
        return
    }

    val conflictingTailscaleProfile = remember(allProfiles, existingProfile) {
        ProfileRepository.findTailscaleProfile(allProfiles, excludingProfileId = existingProfile?.id)
    }
    val tailscaleBlocked = conflictingTailscaleProfile != null

    val scrollState = rememberScrollState()

    LaunchedEffect(Unit) {
        // A new profile starts with its VPN choice.
        if (existingProfile == null && vpnBackend == VpnBackend.UNCONFIGURED && !focusName && !focusBrowseAllCities) {
            vpnFirstFocus.requestFocus()
        }
    }
    LaunchedEffect(focusName) {
        if (focusName) {
            nameFocus.requestFocus()
            focusName = false
        }
    }
    LaunchedEffect(focusBrowseAllCities) {
        if (focusBrowseAllCities) {
            try {
                browseAllCitiesFocus.requestFocus()
            } catch (ex: IllegalStateException) {
                tv.tellyport.log.TellyportLog.event("profileEditor: Browse-all cities focus skipped")
            }
            focusBrowseAllCities = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TellyportColors.Background)
            .verticalScroll(scrollState)
            .padding(horizontal = 28.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Header; on a phone the title gets its own line, since the buttons fill the first.
        val wide = LocalConfiguration.current.screenWidthDp >= 600
        val title = @Composable {
            Text(
                text = if (existingProfile == null) stringResource(R.string.create_regional_profile) else stringResource(R.string.edit_profile, existingProfile.name),
                color = TellyportColors.TextPrimary,
                fontSize = TellyportTextSize.Title,
                fontWeight = FontWeight.Bold
            )
        }
        val saveProfile: () -> Unit = {
            val lat = latitudeText.trim().toDoubleOrNull()
            val lon = longitudeText.trim().toDoubleOrNull()
            val alt = altitudeText.trim().toDoubleOrNull()
            val acc = accuracyText.trim().toFloatOrNull()
            val coordinateError = coordinateFieldsError(lat, lon, alt, acc)

            when {
                latitudeText.isBlank() && longitudeText.isBlank() ->
                    validationError = resources.getString(R.string.city_needed)
                name.isBlank() -> validationError = resources.getString(R.string.profile_name_is_required)
                regionCode.isBlank() -> validationError = resources.getString(R.string.region_code_is_required_e_g)
                coordinateError != null || lat == null || lon == null || alt == null || acc == null ->
                    validationError = coordinateError?.let(resources::getString)
                vpnBackend == VpnBackend.TAILSCALE && tailscaleBlocked -> {
                    validationError = ProfileRepository.SINGLE_TAILSCALE_MESSAGE
                }
                vpnBackend == VpnBackend.WIFI && wifiNetwork.isBlank() ->
                    validationError = resources.getString(R.string.wifi_network_needed)
                vpnBackend == VpnBackend.MULLVAD && effectiveMullvadLocation(mullvadLocation, mullvadRelays, regionCode, lat, lon) == null ->
                    validationError = resources.getString(R.string.mullvad_choose_city)
                vpnBackend == VpnBackend.NORDVPN && effectiveNordVpnLocation(nordVpnLocation, nordVpnRelays, regionCode, lat, lon) == null ->
                    validationError = resources.getString(R.string.nordvpn_choose_city)
                else -> {
                    validationError = null
                    val builtIn = vpnBackend.usesBuiltInWireGuard
                    val savedMullvadLocation = if (vpnBackend == VpnBackend.MULLVAD) {
                        effectiveMullvadLocation(mullvadLocation, mullvadRelays, regionCode, lat, lon)
                    } else {
                        mullvadLocation
                    }
                    val savedNordVpnLocation = if (vpnBackend == VpnBackend.NORDVPN) {
                        effectiveNordVpnLocation(nordVpnLocation, nordVpnRelays, regionCode, lat, lon)
                    } else {
                        nordVpnLocation
                    }
                    onSave(
                        RegionalProfile(
                            id = existingProfile?.id ?: UUID.randomUUID().toString(),
                            name = name.trim(),
                            regionCode = regionCode.trim().uppercase(),
                            latitude = lat,
                            longitude = lon,
                            altitude = alt,
                            accuracyMeters = acc,
                            vpnBackend = vpnBackend,
                            tunnelName = if (builtIn) {
                                null
                            } else {
                                (if (vpnBackend == VpnBackend.WIFI) wifiNetwork else tunnelName).trim().ifBlank { null }
                            },
                            mappedPackages = mappedPackages,
                            autoLaunchApp = autoLaunchApp,
                            setLocation = setLocation,
                            // Keep per-backend configs intact when switching backends so switching back
                            // never loses imported WireGuard configs or provider selections.
                            servers = servers,
                            mullvadLocation = savedMullvadLocation,
                            // A company was chosen for a city; another city starts from any.
                            mullvadProvider = mullvadProvider.takeIf {
                                savedMullvadLocation != null && savedMullvadLocation == mullvadLocation
                            },
                            nordVpnLocation = savedNordVpnLocation,
                            nordVpnDedicatedServer = nordVpnDedicatedServer.takeIf {
                                savedNordVpnLocation != null && savedNordVpnLocation == nordVpnLocation
                            },
                            icon = normalizeProfileIcon(iconText)
                        )
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                TellyportSecondaryButton(
                    text = stringResource(R.string.cancel),
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    onClick = onCancel
                )
                if (wide) title()
            }

            if (existingProfile != null && onDelete != null) {
                DeleteProfileButton(profileName = existingProfile.name, onDelete = { onDelete(existingProfile) })
            }
            TellyportSecondaryButton(
                text = stringResource(R.string.save_profile),
                icon = Icons.Rounded.Save,
                onClick = saveProfile
            )
        }

        if (!wide) title()

        validationError?.let { ValidationErrorBanner(it) }

        // VPN Backend Section (first, so choosing a VPN can prefill or auto-detect the location below)
        EditorSection(title = stringResource(R.string.vpn_backend_automation)) {
            val choices = remember(builtInTailscaleAvailable, setUpBackends) {
                vpnChoices(existingProfile?.vpnBackend ?: VpnBackend.UNCONFIGURED, builtInTailscaleAvailable, setUpBackends)
            }
            TellyportFocusFlowRow(
                itemCount = choices.size,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                choices.forEachIndexed { index, backend ->
                    val isTailscaleBlockedHere = backend == VpnBackend.TAILSCALE && tailscaleBlocked
                    val label = if (isTailscaleBlockedHere) {
                        stringResource(R.string.in_use_by, backend.displayName, conflictingTailscaleProfile?.name.toString())
                    } else {
                        backend.displayName
                    }
                    TellyportSelectableChip(
                        label = label,
                        selected = vpnBackend == backend,
                        modifier = Modifier
                            .flowRowFocusItem(index)
                            .then(if (index == 0) Modifier.focusRequester(vpnFirstFocus) else Modifier),
                        onClick = {
                            if (isTailscaleBlockedHere) {
                                validationError = ProfileRepository.SINGLE_TAILSCALE_MESSAGE
                            } else {
                                if (validationError == ProfileRepository.SINGLE_TAILSCALE_MESSAGE) {
                                    validationError = null
                                }
                                vpnBackend = backend
                            }
                        }
                    )
                }
            }

            if (tailscaleBlocked) {
                Text(
                    text = ProfileRepository.SINGLE_TAILSCALE_MESSAGE,
                    color = TellyportColors.Warning,
                    fontSize = TellyportTextSize.Secondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(TellyportColors.WarningContainer)
                        .padding(12.dp)
                )
            }

            if (vpnBackend == VpnBackend.MULLVAD) {
                MullvadChoice(
                    signedIn = mullvadSignedIn,
                    relays = mullvadRelays,
                    regionCode = regionCode,
                    latitude = latitudeText.trim().toDoubleOrNull(),
                    longitude = longitudeText.trim().toDoubleOrNull(),
                    location = mullvadLocation,
                    provider = mullvadProvider,
                    onNeedRelays = onNeedMullvadRelays,
                    onLocation = {
                        mullvadLocation = it
                        mullvadProvider = null
                    },
                    onCityPicked = applyVpnCity,
                    onBrowseAll = { vpnLocationBrowserBackend = VpnBackend.MULLVAD },
                    focusTargetCode = pendingVpnFocusTarget,
                    onConsumedFocusTarget = { pendingVpnFocusTarget = null },
                    onProvider = { mullvadProvider = it },
                    signingIn = mullvadSigningIn,
                    signInMessage = mullvadSignInMessage,
                    onSignIn = onSignInMullvad,
                    phoneEntry = phoneEntry,
                    onStartPhoneEntry = { onStartPhoneEntry(PhoneEntryFor.MULLVAD) },
                    onStopPhoneEntry = onStopPhoneEntry
                )
            }

            if (vpnBackend == VpnBackend.NORDVPN) {
                NordVpnChoice(
                    signedIn = nordVpnSignedIn,
                    relays = nordVpnRelays,
                    regionCode = regionCode,
                    latitude = latitudeText.trim().toDoubleOrNull(),
                    longitude = longitudeText.trim().toDoubleOrNull(),
                    location = nordVpnLocation,
                    dedicatedServer = nordVpnDedicatedServer,
                    onNeedRelays = onNeedNordVpnRelays,
                    onLocation = { nordVpnLocation = it },
                    onDedicatedServer = { nordVpnDedicatedServer = it },
                    onCityPicked = applyVpnCity,
                    onBrowseAll = { vpnLocationBrowserBackend = VpnBackend.NORDVPN },
                    focusTargetCode = pendingVpnFocusTarget,
                    onConsumedFocusTarget = { pendingVpnFocusTarget = null },
                    signingIn = nordVpnSigningIn,
                    signInMessage = nordVpnSignInMessage,
                    onSignIn = onSignInNordVpn,
                    phoneEntry = phoneEntry,
                    onStartPhoneEntry = { onStartPhoneEntry(PhoneEntryFor.NORDVPN) },
                    onStopPhoneEntry = onStopPhoneEntry
                )
            }

            if (vpnBackend == VpnBackend.WIREGUARD) {
                LaunchedEffect(serversFromPhone) {
                    if (serversFromPhone.isNotEmpty()) {
                        servers = withSentServers(servers, serversFromPhone)
                        onTookServersFromPhone(serversFromPhone)
                    }
                }
                WireGuardServerList(
                    servers = servers,
                    onChange = { servers = it },
                    serverProviders = serverProviders,
                    phoneEntry = phoneEntry,
                    onStartPhoneEntry = { onStartPhoneEntry(PhoneEntryFor.PROFILE_CONFIGS) },
                    onStopPhoneEntry = onStopPhoneEntry,
                    uploadMessage = wireGuardUploadMessage,
                    onUploadConfigFiles = onUploadConfigFiles
                )
            }

            if (vpnBackend.usesBuiltInWireGuard && serverRatings.isNotEmpty()) {
                val profileId = existingProfile?.id
                val relevantRatings = remember(
                    serverRatings,
                    vpnBackend,
                    profileId,
                    mullvadLocation,
                    mullvadProvider,
                    mullvadRelays,
                    nordVpnLocation,
                    nordVpnRelays,
                    regionCode,
                    latitudeText,
                    longitudeText
                ) {
                    val lat = latitudeText.trim().toDoubleOrNull()
                    val lon = longitudeText.trim().toDoubleOrNull()
                    when (vpnBackend) {
                        VpnBackend.WIREGUARD -> if (profileId == null) {
                            emptyMap()
                        } else {
                            val prefix = "vpn:${VpnBackend.WIREGUARD.name}:$profileId:"
                            serverRatings.filterKeys { it.startsWith(prefix) }
                        }
                        VpnBackend.MULLVAD -> {
                            val loc = effectiveMullvadLocation(mullvadLocation, mullvadRelays, regionCode, lat, lon) ?: mullvadLocation
                            val cityHostnames = loc?.let { mullvadRelays?.candidates(it, mullvadProvider)?.mapTo(HashSet()) { r -> r.hostname } }
                            val prefix = "vpn:${VpnBackend.MULLVAD.name}:"
                            serverRatings.filterKeys { key ->
                                key.startsWith(prefix) &&
                                    (cityHostnames == null || cityHostnames.isEmpty() || key.removePrefix(prefix) in cityHostnames)
                            }
                        }
                        VpnBackend.NORDVPN -> {
                            val loc = effectiveNordVpnLocation(nordVpnLocation, nordVpnRelays, regionCode, lat, lon) ?: nordVpnLocation
                            val cityHostnames = loc?.let { nordVpnRelays?.candidates(it)?.mapTo(HashSet()) { r -> r.hostname } }
                            val prefix = "vpn:${VpnBackend.NORDVPN.name}:"
                            serverRatings.filterKeys { key ->
                                key.startsWith(prefix) &&
                                    (cityHostnames == null || cityHostnames.isEmpty() || key.removePrefix(prefix) in cityHostnames)
                            }
                        }
                        else -> emptyMap()
                    }
                }
                if (relevantRatings.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.rated_servers_section),
                        color = TellyportColors.TextSecondary,
                        fontSize = TellyportTextSize.Secondary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                    RatedServersSection(
                        ratings = relevantRatings,
                        profiles = allProfiles,
                        onRateServer = onRateServer
                    )
                }
            }

            if (vpnBackend == VpnBackend.TAILSCALE ||
                vpnBackend == VpnBackend.TAILSCALE_EMBEDDED ||
                vpnBackend == VpnBackend.SOCKS_WRAPPER
            ) {
                if (vpnBackend == VpnBackend.TAILSCALE_EMBEDDED && discoveredExitNodes.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.tailnet_exit_nodes),
                        color = TellyportColors.TextSecondary,
                        fontSize = TellyportTextSize.Secondary,
                        fontWeight = FontWeight.SemiBold
                    )
                    TellyportFocusFlowRow(itemCount = discoveredExitNodes.size) {
                        discoveredExitNodes.forEachIndexed { index, node ->
                            TellyportSelectableChip(
                                label = if (node.online) node.displayLabel else stringResource(R.string.exit_node_chip_offline, node.displayLabel),
                                selected = node.matchesIdentifier(tunnelName),
                                modifier = Modifier.flowRowFocusItem(index),
                                onClick = { tunnelName = node.hostName }
                            )
                        }
                    }
                }
                TellyportTextField(
                    value = tunnelName,
                    onValueChange = { tunnelName = it },
                    label = when (vpnBackend) {
                        VpnBackend.TAILSCALE_EMBEDDED -> stringResource(R.string.tailscale_exit_node_hostname_or_id)
                        VpnBackend.SOCKS_WRAPPER -> stringResource(R.string.socks_wrapper_profile_name)
                        else -> stringResource(R.string.tailscale_exit_node_label_reminder)
                    },
                    placeholder = when (vpnBackend) {
                        VpnBackend.TAILSCALE_EMBEDDED -> stringResource(R.string.e_g_apple_tv_london)
                        VpnBackend.SOCKS_WRAPPER -> stringResource(R.string.e_g_london_socks)
                        else -> stringResource(R.string.e_g_us_nyc_exit)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (vpnBackend == VpnBackend.WIFI) {
                val networks = savedWifiNetworks ?: listOfNotNull(currentWifi)
                if (networks.isNotEmpty()) {
                    TellyportFocusFlowRow(itemCount = networks.size) {
                        networks.forEachIndexed { index, network ->
                            TellyportSelectableChip(
                                label = network,
                                selected = wifiNetwork.trim() == network.trim(),
                                modifier = Modifier.flowRowFocusItem(index),
                                onClick = { wifiNetwork = network }
                            )
                        }
                    }
                }
                TellyportTextField(
                    value = wifiNetwork,
                    onValueChange = { wifiNetwork = it },
                    label = stringResource(R.string.wifi_network_name),
                    placeholder = stringResource(R.string.e_g_wifi_network),
                    modifier = Modifier.fillMaxWidth()
                )
                if (savedWifiNetworks == null) {
                    Text(
                        text = stringResource(R.string.wifi_without_shizuku),
                        color = TellyportColors.TextSecondary,
                        fontSize = TellyportTextSize.Secondary
                    )
                }
            }
        }

        EditorSection(title = stringResource(R.string.mock_location_city_world_cities_1m)) {
            val chosenCountry = countryName(regionCode)
            val chosenCity = remember(latitudeText, longitudeText) {
                val lat = latitudeText.trim().toDoubleOrNull()
                val lon = longitudeText.trim().toDoubleOrNull()
                if (lat != null && lon != null) WorldCityCatalog.findNearestCity(lat, lon) else null
            }
            val chosen = if (chosenCity != null) {
                stringResource(R.string.city_in_country, chosenCity.name, chosenCity.country)
            } else {
                chosenCountry
            }
            chosen?.let {
                Text(
                    text = it,
                    color = TellyportColors.TextPrimary,
                    fontSize = TellyportTextSize.Body
                )
            }

            val detectDraft = buildDraftForDetection()
            val detecting = locationDetection is EditorLocationDetection.Detecting
            val detectButton = @Composable {
                TellyportSecondaryButton(
                    text = stringResource(if (detecting) R.string.detecting_location else R.string.detect_location),
                    icon = Icons.Rounded.MyLocation,
                    enabled = detectDraft != null && !detecting,
                    onClick = { detectDraft?.let(startLocationDetection) }
                )
            }

            if (wide) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    detectButton()
                    TellyportTextField(
                        value = citySearchQuery,
                        onValueChange = { citySearchQuery = it },
                        label = stringResource(R.string.fuzzy_find_world_city),
                        placeholder = stringResource(R.string.type_city_country_state_or_code),
                        modifier = Modifier.weight(1f).focusRequester(findCityFocus)
                    )
                    if (citySearchQuery.isNotEmpty()) {
                        TellyportSecondaryButton(
                            text = stringResource(R.string.clear),
                            icon = Icons.Rounded.Clear,
                            onClick = { citySearchQuery = "" }
                        )
                    }
                    TellyportSecondaryButton(
                        text = stringResource(R.string.browse_all),
                        icon = Icons.Rounded.LocationCity,
                        modifier = Modifier.focusRequester(browseAllCitiesFocus),
                        onClick = { showFullCityBrowser = true }
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TellyportTextField(
                        value = citySearchQuery,
                        onValueChange = { citySearchQuery = it },
                        label = stringResource(R.string.fuzzy_find_world_city),
                        placeholder = stringResource(R.string.type_city_country_state_or_code),
                        modifier = Modifier.weight(1f).focusRequester(findCityFocus)
                    )
                    if (citySearchQuery.isNotEmpty()) {
                        TellyportSecondaryButton(
                            text = stringResource(R.string.clear),
                            icon = Icons.Rounded.Clear,
                            onClick = { citySearchQuery = "" }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    detectButton()
                    TellyportSecondaryButton(
                        text = stringResource(R.string.browse_all),
                        icon = Icons.Rounded.LocationCity,
                        modifier = Modifier.focusRequester(browseAllCitiesFocus),
                        onClick = { showFullCityBrowser = true }
                    )
                }
            }

            if (warnAboutOtherVpn && detectDraft != null) {
                Text(
                    text = stringResource(R.string.detect_location_external_vpn_warning),
                    color = TellyportColors.TextSecondary,
                    fontSize = TellyportTextSize.Secondary
                )
            }

            if (locationDetection is EditorLocationDetection.Failed) {
                Text(
                    text = locationDetection.message,
                    color = TellyportColors.Warning,
                    fontSize = TellyportTextSize.Secondary
                )
            }

            if (citySearchQuery.isNotBlank()) {
                if (inlineCityMatches.isEmpty()) {
                    Text(
                        text = stringResource(R.string.no_world_cities_1m_pop_matched, citySearchQuery),
                        color = TellyportColors.TextMuted,
                        fontSize = TellyportTextSize.Secondary
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        inlineCityMatches.forEach { city ->
                            WorldCityRowCard(
                                city = city,
                                isSelected = false,
                                onClick = { applySelectedCity(city, true) }
                            )
                        }
                    }
                }
            }

            val placeShown = exitPlace?.takeUnless { place ->
                regionCode.trim().equals(place.regionCode, ignoreCase = true) &&
                    latitudeText.trim().toDoubleOrNull() == place.latitude &&
                    longitudeText.trim().toDoubleOrNull() == place.longitude
            }
            placeShown?.let { place ->
                TellyportSecondaryButton(
                    text = stringResource(R.string.use_where_it_comes_out, place.label),
                    icon = Icons.Rounded.MyLocation,
                    onClick = { applyExitPlace(place, true) }
                )
            }

            val defaultFlag = countryFlag(regionCode)
            val normalizedIcon = normalizeProfileIcon(iconText)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                TellyportTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = stringResource(R.string.profile_name),
                    placeholder = stringResource(R.string.e_g_new_york_london_sydney),
                    modifier = Modifier.weight(1f).focusRequester(nameFocus)
                )
                TellyportTextField(
                    value = iconText,
                    onValueChange = { iconText = it },
                    label = stringResource(R.string.profile_icon),
                    placeholder = defaultFlag ?: "🇬🇧",
                    modifier = Modifier.width(112.dp)
                )
            }

            TellyportFocusFlowRow(itemCount = 1 + PRESET_PROFILE_ICONS.size) {
                TellyportSelectableChip(
                    label = defaultFlag?.let { stringResource(R.string.profile_icon_flag_default, it) }
                        ?: stringResource(R.string.profile_icon_default),
                    selected = normalizedIcon == null,
                    onClick = { iconText = "" },
                    modifier = Modifier.flowRowFocusItem(0)
                )
                PRESET_PROFILE_ICONS.forEachIndexed { index, emoji ->
                    TellyportSelectableChip(
                        label = emoji,
                        selected = normalizedIcon == emoji,
                        onClick = { iconText = emoji },
                        modifier = Modifier.flowRowFocusItem(index + 1)
                    )
                }
            }

            TellyportSecondaryButton(
                text = if (showAdvanced) stringResource(R.string.hide_advanced) else stringResource(R.string.show_advanced),
                icon = if (showAdvanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                onClick = { showAdvanced = !showAdvanced }
            )

            if (showAdvanced) {
                TellyportTextField(
                    value = regionCode,
                    onValueChange = { regionCode = it },
                    label = stringResource(R.string.region_code),
                    placeholder = stringResource(R.string.region_code_placeholder),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    TellyportTextField(
                        value = latitudeText,
                        onValueChange = { latitudeText = it },
                        label = stringResource(R.string.latitude),
                        placeholder = "40.7128",
                        keyboardType = KeyboardType.Decimal,
                        modifier = Modifier.weight(1f)
                    )
                    TellyportTextField(
                        value = longitudeText,
                        onValueChange = { longitudeText = it },
                        label = stringResource(R.string.longitude),
                        placeholder = "-74.0060",
                        keyboardType = KeyboardType.Decimal,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    TellyportTextField(
                        value = altitudeText,
                        onValueChange = { altitudeText = it },
                        label = stringResource(R.string.altitude_m),
                        placeholder = "10.0",
                        keyboardType = KeyboardType.Decimal,
                        modifier = Modifier.weight(1f)
                    )
                    TellyportTextField(
                        value = accuracyText,
                        onValueChange = { accuracyText = it },
                        label = stringResource(R.string.accuracy_m),
                        placeholder = "5.0",
                        keyboardType = KeyboardType.Decimal,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            TellyportSwitchRow(
                title = stringResource(R.string.set_location),
                detail = stringResource(R.string.set_location_detail),
                checked = setLocation,
                onCheckedChange = { setLocation = it }
            )
        }

        // Mapped Streaming Apps Section (Multi-app picker + presets + installed apps + custom)
        EditorSection(title = stringResource(R.string.mapped_streaming_apps_zero_touch_interception)) {
            Text(
                text = stringResource(R.string.when_any_mapped_app_is_opened),
                color = TellyportColors.TextSecondary,
                fontSize = TellyportTextSize.Secondary
            )

            if (mappedPackages.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.currently_mapped_select_to_remove),
                    color = TellyportColors.TextSecondary,
                    fontSize = TellyportTextSize.Secondary,
                    fontWeight = FontWeight.SemiBold
                )
                // A service's phone and TV apps as one chip, the one this device has, removed together.
                val shownMapped = ProfilePresets.forDevice(mappedPackages) { it in installedPackages }
                TellyportFocusFlowRow(itemCount = shownMapped.size) {
                    shownMapped.forEachIndexed { index, pkg ->
                        val label = "${appNames.name(pkg)} ✕"
                        val withTwins = setOf(pkg) + ProfilePresets.twinsOf(pkg)
                        TellyportSelectableChip(
                            label = label,
                            selected = true,
                            modifier = Modifier.flowRowFocusItem(index),
                            onClick = { mappedPackages = mappedPackages.filterNot { it in withTwins } },
                            leading = { ChipAppIcon(pkg, appNames.name(pkg), pkg in installedPackages) }
                        )
                    }
                }
            }

            val localPresets = remember(regionCode) { ProfilePresets.appsForRegion(regionCode) }
            val otherPresets = ProfilePresets.streamingAppPresets - localPresets.toSet()
            val presetChip: @Composable (ProfilePresets.StreamingAppPreset, Modifier) -> Unit = { preset, chipModifier ->
                // One chip per service: it adds or removes its phone and TV apps together.
                val isMapped = preset.packageNames.any { it in mappedPackages }
                val shown = preset.packageNames.firstOrNull { it in installedPackages } ?: preset.packageName
                TellyportSelectableChip(
                    label = appNames.name(shown),
                    selected = isMapped,
                    modifier = chipModifier,
                    leading = {
                        ChipAppIcon(shown, appNames.name(shown), shown in installedPackages)
                    },
                    onClick = {
                        mappedPackages = if (isMapped) {
                            mappedPackages.filterNot { it in preset.packageNames }
                        } else {
                            (mappedPackages + preset.packageNames).distinct()
                        }
                    }
                )
            }
            if (localPresets.isNotEmpty()) {
                // "Select all" leaves another profile's apps with it; their own chips still move them here.
                val takenElsewhere = remember(allProfiles, existingProfile) {
                    allProfiles.filter { it.id != existingProfile?.id }.flatMapTo(HashSet()) { it.mappedPackages }
                }
                val free = localPresets.filter { preset -> preset.packageNames.none { it in takenElsewhere } }
                val hasSelectAll = free.size > 1
                AppChipGroup(
                    title = stringResource(R.string.popular_apps_country, countryName(regionCode) ?: regionCode),
                    itemCount = localPresets.size + if (hasSelectAll) 1 else 0
                ) {
                    if (hasSelectAll) {
                        val allMapped = free.all { preset -> preset.packageNames.any { it in mappedPackages } }
                        TellyportSelectableChip(
                            label = stringResource(R.string.select_all),
                            selected = allMapped,
                            modifier = Modifier.flowRowFocusItem(0),
                            onClick = {
                                val packages = free.flatMap { it.packageNames }
                                mappedPackages = if (allMapped) {
                                    mappedPackages - packages.toSet()
                                } else {
                                    (mappedPackages + packages).distinct()
                                }
                            }
                        )
                    }
                    val offset = if (hasSelectAll) 1 else 0
                    localPresets.forEachIndexed { index, preset ->
                        presetChip(preset, Modifier.flowRowFocusItem(index + offset))
                    }
                }
            }
            if (installedApps.isNotEmpty()) {
                TellyportSecondaryButton(
                    text = stringResource(R.string.installed_apps_on_this_device_toggle),
                    icon = if (showInstalledApps) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    onClick = { showInstalledApps = !showInstalledApps }
                )
                if (showInstalledApps) {
                    TellyportFocusFlowRow(itemCount = installedApps.size) {
                        installedApps.forEachIndexed { index, app ->
                            val isMapped = app.packageName in mappedPackages
                            TellyportSelectableChip(
                                label = appNames.name(app.packageName),
                                selected = isMapped,
                                modifier = Modifier.flowRowFocusItem(index),
                                leading = { ChipAppIcon(app.packageName, appNames.name(app.packageName), true) },
                                onClick = {
                                    mappedPackages = if (isMapped) {
                                        mappedPackages.filterNot { it == app.packageName }
                                    } else {
                                        (mappedPackages + app.packageName).distinct()
                                    }
                                }
                            )
                        }
                    }
                }
            }

            TellyportSecondaryButton(
                text = stringResource(
                    if (localPresets.isEmpty()) R.string.popular_streaming_app_presets_toggle else R.string.other_popular_apps
                ),
                icon = if (showOtherApps) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                onClick = { showOtherApps = !showOtherApps }
            )
            if (showOtherApps) {
                TellyportFocusFlowRow(itemCount = otherPresets.size) {
                    otherPresets.forEachIndexed { index, preset ->
                        presetChip(preset, Modifier.flowRowFocusItem(index))
                    }
                }
            }

            val addSuggestions = remember(installedApps, mappedPackages, customPackageInput) {
                AppFuzzyMatcher.addAppSuggestions(installedApps, mappedPackages, customPackageInput)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TellyportTextField(
                    value = customPackageInput,
                    onValueChange = { customPackageInput = it },
                    label = stringResource(R.string.add_custom_package_name),
                    placeholder = stringResource(R.string.e_g_com_cbs_ott_uk),
                    modifier = Modifier.weight(1f)
                )
                // Adds a package name as typed, for an app that isn't installed or listed.
                TellyportSecondaryButton(
                    text = stringResource(R.string.add),
                    icon = Icons.Rounded.Add,
                    enabled = AppFuzzyMatcher.looksLikePackageName(customPackageInput),
                    onClick = {
                        val pkg = customPackageInput.trim()
                        if (AppFuzzyMatcher.looksLikePackageName(pkg)) {
                            mappedPackages = (mappedPackages + pkg).distinct()
                            customPackageInput = ""
                        }
                    }
                )
            }
            if (addSuggestions.isNotEmpty()) {
                TellyportFocusFlowRow(itemCount = addSuggestions.size) {
                    addSuggestions.forEachIndexed { index, entry ->
                        TellyportSelectableChip(
                            label = if (entry.showPackage) "${entry.displayName} · ${entry.packageName}" else entry.displayName,
                            selected = false,
                            modifier = Modifier.flowRowFocusItem(index),
                            leading = { ChipAppIcon(entry.packageName, entry.displayName, entry.packageName in installedPackages) },
                            onClick = {
                                mappedPackages = (mappedPackages + entry.packageName).distinct()
                                customPackageInput = ""
                            }
                        )
                    }
                }
            }

            TellyportSwitchRow(
                title = stringResource(R.string.auto_launch_first_mapped_app_on),
                detail = stringResource(R.string.launches_the_first_mapped_app_when),
                checked = autoLaunchApp,
                onCheckedChange = { autoLaunchApp = it }
            )
        }

        validationError?.let { ValidationErrorBanner(it) }

        // Pressing Down into this row lands on Save, not Cancel, which is nearer the middle of
        // the wide switch above.
        val bottomSave = remember { FocusRequester() }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .focusProperties { enter = { bottomSave } }
                .focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TellyportSecondaryButton(
                text = stringResource(R.string.save_profile),
                icon = Icons.Rounded.Save,
                modifier = Modifier.focusRequester(bottomSave),
                onClick = saveProfile
            )
            TellyportSecondaryButton(
                text = stringResource(R.string.cancel),
                onClick = onCancel
            )
        }

        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun ValidationErrorBanner(message: String) {
    Text(
        text = message,
        color = TellyportColors.Danger,
        fontSize = TellyportTextSize.Body,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(TellyportColors.DangerContainer)
            .padding(12.dp)
    )
}

@Composable
private fun AppChipGroup(
    title: String,
    itemCount: Int,
    chips: @Composable TellyportFocusFlowRowScope.() -> Unit
) {
    Text(
        text = title,
        color = TellyportColors.TextSecondary,
        fontSize = TellyportTextSize.Secondary,
        fontWeight = FontWeight.SemiBold
    )
    TellyportFocusFlowRow(
        itemCount = itemCount,
        content = chips
    )
}

/** An app's icon in a chip, or its initials when it isn't installed. */
@Composable
private fun ChipAppIcon(packageName: String, label: String, isInstalled: Boolean) {
    AppIconOrMonogram(packageName, label, isInstalled, Modifier.size(28.dp))
}

@Composable
private fun EditorSection(
    title: String,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(TellyportColors.Surface)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = title,
            color = TellyportColors.TextPrimary,
            fontSize = TellyportTextSize.Body,
            fontWeight = FontWeight.Bold
        )
        content()
    }
}

@Composable
internal fun TellyportTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    isSecret: Boolean = false
) {
    tv.tellyport.ui.components.TellyportTvTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, color = TellyportColors.TextSecondary, fontSize = TellyportTextSize.Secondary) },
        placeholder = { Text(placeholder, color = TellyportColors.TextMuted, fontSize = TellyportTextSize.Secondary) },
        singleLine = true,
        visualTransformation = if (isSecret) {
            PasswordVisualTransformation()
        } else {
            VisualTransformation.None
        },
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        containerColor = TellyportColors.Background
    )
}

/**
 * Returns the string resource of the error to show for the editor's coordinate fields, or `null` when they are all
 * valid. Unparseable or non-finite values are rejected instead of defaulted, so a typo never
 * silently saves different coordinates.
 */
@StringRes
internal fun coordinateFieldsError(
    latitude: Double?,
    longitude: Double?,
    altitude: Double?,
    accuracyMeters: Float?
): Int? = when {
    latitude == null || latitude !in -90.0..90.0 -> R.string.latitude_must_be_between_90_and_90
    longitude == null || longitude !in -180.0..180.0 -> R.string.longitude_must_be_between_180_and_180
    altitude == null || !altitude.isFinite() -> R.string.altitude_must_be_a_number_of_meters
    accuracyMeters == null || !accuracyMeters.isFinite() || accuracyMeters <= 0f ->
        R.string.accuracy_must_be_greater_than_0_meters
    else -> null
}

/**
 * Where [profile]'s own VPN or Wi-Fi comes out, as that profile's own exit-country check saw it,
 * snapped to the metro area: null unless the profile is on (or just failed its country check
 * with the VPN left up) and the check is on.
 */
internal fun exitPlaceFor(state: TellyportUiState, profile: RegionalProfile?): ExitPlace? {
    if (profile == null || profile.vpnBackend == VpnBackend.NONE || profile.vpnBackend == VpnBackend.UNCONFIGURED) return null
    // With the check turned off since, an earlier answer is no longer offered as where it comes out.
    if (!state.verifyEgressCountry) return null
    // Only this profile's own country check, never the main screen's lookup, which can lag an
    // in-place exit-node switch: the session's answer while it's on, or the wrong-country warning's.
    val session = state.activeSession?.takeIf { it.profileId == profile.id && it.countryChecked && it.exit != null }
    val warning = (state.activationProgress as? tv.tellyport.vpn.ActivationProgress.Warning)
        ?.takeIf { session == null && it.profileId == profile.id && it.exit != null }
    val exit = session?.exit ?: warning?.exit ?: return null
    val checkedHandle = session?.networkHandle ?: warning?.networkHandle
    val throughIt = if (profile.vpnBackend == VpnBackend.WIFI) {
        // A VPN on top of the Wi-Fi would have answered for itself.
        profile.tunnelName != null && state.currentWifi == profile.tunnelName && !state.vpnState.isConnected
    } else {
        // Still the tunnel that was checked, not another VPN app that took over since.
        state.vpnState.isConnected &&
            (checkedHandle == null || state.vpnState.networkHandle == null || checkedHandle == state.vpnState.networkHandle)
    }
    if (!throughIt) return null
    return ExitPlaces.placeFor(exit)
}
