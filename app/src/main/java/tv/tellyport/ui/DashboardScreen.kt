package tv.tellyport.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.foundation.lazy.grid.rememberLazyGridState

import androidx.compose.runtime.withFrameNanos

import com.mikelward.androidlog.safe

import tv.tellyport.log.TellyportLog

import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf

import androidx.compose.runtime.LaunchedEffect

import androidx.compose.ui.focus.focusRequester

import androidx.compose.ui.focus.FocusRequester

import tv.tellyport.vpn.EmbeddedTailscaleAuthState

import androidx.compose.material.icons.rounded.RadioButtonUnchecked

import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp

import tv.tellyport.vpn.ActivationStage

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
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.DoNotDisturbOn
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.zIndex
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
import tv.tellyport.data.IpSignalLevel
import tv.tellyport.data.ProfilePresets
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.StatusField
import tv.tellyport.data.VpnBackend
import tv.tellyport.data.VpnExit
import tv.tellyport.ui.components.TellyportLogo
import tv.tellyport.ui.components.InfoBadge
import tv.tellyport.ui.components.SetupNeededBanner
import tv.tellyport.ui.components.StatusPill
import tv.tellyport.ui.components.TellyportConfirmButton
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
    /** Switches to the profile, then opens one of its apps. */
    onOpenApp: (RegionalProfile, String) -> Unit = { _, _ -> },
    /** Moves the profile that's on to its next server, for a stream the current one is blocked from. */
    onTryAnotherServer: (RegionalProfile) -> Unit = {},
    /** Marks the active built-in VPN server Good, Bad (switching away if spares exist), or clears it. */
    onRateServer: (String, tv.tellyport.data.ServerRating?, RegionalProfile?) -> Unit = { _, _, _ -> },
    /** Opens the Connection Details screen for the active VPN or direct connection. */
    onOpenConnectionDetails: () -> Unit = {},
    onCreateProfile: () -> Unit,
    onEditProfile: (RegionalProfile) -> Unit,
    /** Persists a new profile order after long-press drag (touch) or long-press OK move (TV). */
    onReorderProfiles: (List<String>) -> Unit = {},
    onOpenSettings: () -> Unit,
    onOpenSetup: () -> Unit,
    onOpenPlayStore: () -> Unit = {},
    onDismissUpdateBanner: () -> Unit = {},
    onDismissBanner: () -> Unit,
    onChooseFirstVpn: (VpnBackend) -> Unit = {},
    onSignInCloudSync: () -> Unit = {},
    onSyncCloudNow: () -> Unit = {},
    onDismissCloudSyncSetup: () -> Unit = {},
    onEnableSyncVpnSecrets: () -> Unit = {},
    /** Starts signing in to Built-in Tailscale again, on the page that shows how. */
    onRenewTailscaleSignIn: () -> Unit = {},
    /** Opens Settings at the VPN page, where Mullvad's sign-in is. */
    onSignInToMullvad: () -> Unit = {},
    onOpenAnyway: (tv.tellyport.vpn.OpenAnyway) -> Unit = {},
    /** Now, for whether Built-in Tailscale's sign-in ends soon; fixed in tests. */
    nowEpochMs: Long = System.currentTimeMillis(),
    /** The profile just edited: its card takes focus, so the remote is back where it was. */
    focusProfileId: String? = null,
    onProfileFocused: () -> Unit = {},
    /** Kept by the caller, so the list is where it was after the editor closes. */
    gridState: LazyGridState = rememberLazyGridState()
) {
    val returnFocus = remember { FocusRequester() }
    if (focusProfileId != null) {
        LaunchedEffect(focusProfileId) {
            // The grid lays its cards out over the first frames: try for a few before giving up.
            var lastFailure: Throwable? = null
            for (frame in 0 until 10) {
                withFrameNanos { }
                lastFailure = runCatching { returnFocus.requestFocus() }.exceptionOrNull() ?: break
            }
            lastFailure?.let { TellyportLog.event("ui: Couldn't refocus the edited profile: %s", safe(it.javaClass.simpleName)) }
            onProfileFocused()
        }
    }
    val resources = LocalResources.current
    val isAnyActive = state.mockLocationStatus.isActive ||
        state.vpnState.isConnected ||
        state.activeSession != null

    val appNames = androidx.compose.runtime.remember(state.installedApps, state.profiles) {
        AppNames(state.installedApps, state.profiles.flatMap { it.mappedPackages })
    }

    // The profile whose apps are on offer after Activate: it has more than one to open.
    var choosingAppFor by remember { mutableStateOf<RegionalProfile?>(null) }

    val activeProfile = state.activeSession?.let { session ->
        state.profiles.firstOrNull { it.id == session.profileId }
    } ?: state.mockLocationStatus.activeProfileId?.let { id ->
        state.profiles.firstOrNull { it.id == id }
    }
    val activeProfileName = activeProfile?.name ?: state.mockLocationStatus.activeProfileName

    // Phones get narrower margins, so cards and buttons have the room.
    val margin = if (LocalConfiguration.current.screenWidthDp < 600) 20.dp else 28.dp
    val installedPackages = androidx.compose.runtime.remember(state.installedApps) {
        state.installedApps.mapTo(HashSet()) { it.packageName }
    }
    val setup = setupProgress(state)
    val activeLabel = activeProfileName ?: if (state.vpnState.isConnected) formatVpnPillLabel(state) else null
    Column(Modifier.fillMaxSize().background(TellyportColors.Background)) {
    DashboardTopBar(
        scrolled = gridState.canScrollBackward,
        margin = margin,
        showNewProfile = state.profiles.isNotEmpty(),
        onCreateProfile = onCreateProfile,
        updateAvailable = state.availableUpdate != null,
        onOpenSettings = onOpenSettings
    )
    // Stop asks the VPN app to disconnect, which takes it a few seconds: say so meanwhile, rather
    // than show Stop as if the tap did nothing. Stop comes back if it's still on after a while.
    var stopping by remember { mutableStateOf(false) }
    LaunchedEffect(isAnyActive) { if (!isAnyActive) stopping = false }
    LaunchedEffect(stopping) {
        if (stopping) {
            kotlinx.coroutines.delay(STOP_WAIT_MS)
            stopping = false
        }
    }
    val stop = {
        stopping = true
        onDisconnectAll()
    }
    if (isAnyActive) {
        // Where the VPN or Wi-Fi comes out: what the country check saw, or else the latest lookup.
        val exit = activeExitFor(state)
        val activeIcon = activeProfile?.displayIcon() ?: exit?.countryCode?.let { countryFlag(it) }
        // The tunnel first ("us-nyc-wg-806 203.0.113.5"): which server, so a blocked one can be named.
        val tunnel = state.activeSession?.tunnelName
            ?: state.profiles.firstOrNull { it.id == state.activeSession?.profileId }?.tunnelName
        val exitLines = (exit ?: VpnExit())
            .lines(tunnel, state.statusFields, showCountry = state.showExitCountry)
            .takeUnless { stopping }
            .orEmpty()
        val shownReputation = exit?.reputation?.takeIf { !stopping && state.showIpReputation }
        val shownStreaming = exit?.streaming?.takeIf { !stopping && state.showIpStreaming }
        val nowMs = System.currentTimeMillis()
        val shownSpeedQuality = state.savedSpeedTests[speedTestKeyFor(state)]
            ?.takeIf { nowMs - it.testedAtEpochMs <= TOP_BAR_SPEED_MAX_AGE_MS }
            ?.toResult()?.bestQuality
            ?.takeIf { !stopping && state.showSpeedQuality }
        val spareProfile = profileWithSpareServers(state)
            ?.takeUnless { state.activationProgress is ActivationProgress.InProgress }
        val ratingKey = activeServerRatingKey(state)
        val currentRating = ratingKey?.let { state.serverRatings[it] }
        ActiveBar(
            label = activeLabel ?: stringResource(R.string.location_set),
            icon = activeIcon,
            exit = exitLines,
            reputation = shownReputation,
            streaming = shownStreaming,
            speedQuality = shownSpeedQuality,
            detail = if (stopping) stringResource(R.string.turning_off_now) else turnsOffText(state),
            margin = margin,
            stopping = stopping,
            onStop = stop,
            onOpenDetails = onOpenConnectionDetails,
            serverRating = currentRating,
            onRateGood = ratingKey?.let { key ->
                {
                    val next = if (currentRating == tv.tellyport.data.ServerRating.GOOD) null else tv.tellyport.data.ServerRating.GOOD
                    onRateServer(key, next, null)
                }
            },
            onRateBad = ratingKey?.let { key ->
                {
                    val next = if (currentRating == tv.tellyport.data.ServerRating.BAD) null else tv.tellyport.data.ServerRating.BAD
                    onRateServer(key, next, if (next == tv.tellyport.data.ServerRating.BAD) spareProfile else null)
                }
            },
            onTryAnotherServer = spareProfile?.let { profile -> { onTryAnotherServer(profile) } }
        )
    } else {
        // No VPN: where the connection comes out as it is, to compare with a profile's.
        val conn = state.connection
        val connLines = conn?.lines(state.wifiName, state.statusFields, showCountry = state.showExitCountry).orEmpty()
        val connRep = conn?.reputation?.takeIf { state.showIpReputation }
        val connStream = conn?.streaming?.takeIf { state.showIpStreaming }
        val nowMs = System.currentTimeMillis()
        val connSpeed = state.savedSpeedTests[speedTestKeyFor(state)]
            ?.takeIf { nowMs - it.testedAtEpochMs <= TOP_BAR_SPEED_MAX_AGE_MS }
            ?.toResult()?.bestQuality
            ?.takeIf { state.showSpeedQuality }
        if (connLines.isNotEmpty() || connRep != null || connStream != null || connSpeed != null) {
            ConnectionBar(
                lines = connLines,
                flag = conn?.countryCode?.let { countryFlag(it) },
                reputation = connRep,
                streaming = connStream,
                speedQuality = connSpeed,
                margin = margin,
                onOpenDetails = onOpenConnectionDetails
            )
        }
    }
    // A remote scrolls by moving focus, and the status chips can't take it: focusing anything as far
    // up as the first row of cards goes back to the top.
    val showsTop = remember(gridState) { Modifier.scrollsToTopOnFocus(gridState) { true } }
    val haptics = LocalHapticFeedback.current
    var previewOrder by remember { mutableStateOf<List<RegionalProfile>?>(null) }
    var draggingProfileId by remember { mutableStateOf<String?>(null) }
    var draggedOrigin by remember { mutableStateOf<Offset?>(null) }
    var keyboardMovingId by remember { mutableStateOf<String?>(null) }
    var ignoreNextOkUp by remember { mutableStateOf(false) }
    val latestStateProfiles by rememberUpdatedState(state.profiles)
    val latestOnReorderProfiles by rememberUpdatedState(onReorderProfiles)
    LaunchedEffect(state.profiles) {
        val preview = previewOrder ?: return@LaunchedEffect
        // If profiles changed externally (e.g. cloud sync added or removed one), cancel reordering.
        if (preview.mapTo(HashSet()) { it.id } != state.profiles.mapTo(HashSet()) { it.id }) {
            previewOrder = null
            draggingProfileId = null
            draggedOrigin = null
            keyboardMovingId = null
            ignoreNextOkUp = false
        }
    }
    LaunchedEffect(keyboardMovingId, previewOrder) {
        val movingId = keyboardMovingId ?: return@LaunchedEffect
        val list = previewOrder ?: return@LaunchedEffect
        val profileIndex = list.indexOfFirst { it.id == movingId }
        if (profileIndex < 0) return@LaunchedEffect
        val layoutInfo = gridState.layoutInfo
        val gridIndex = (layoutInfo.totalItemsCount - list.size + profileIndex).coerceAtLeast(0)
        val visible = layoutInfo.visibleItemsInfo.firstOrNull { it.key == movingId }
        val isFullyVisible = visible != null &&
            visible.offset.y >= 0 &&
            visible.offset.y + visible.size.height <= layoutInfo.viewportEndOffset
        if (!isFullyVisible) {
            gridState.animateScrollToItem(if (profileIndex == 0) 0 else gridIndex)
        }
    }
    val displayedProfiles = previewOrder ?: state.profiles
    val latestDisplayedProfiles by rememberUpdatedState(displayedProfiles)
    val firstProfileId by rememberUpdatedState(displayedProfiles.firstOrNull()?.id)
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Adaptive(minSize = 312.dp),
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f),
        contentPadding = PaddingValues(start = margin, end = margin, top = 8.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // What's on.
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                // One row, icons for prefixes so it fits a phone; it scrolls if a long name doesn't.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                        StatusPill(
                            label = formatVpnPillLabel(state, short = true),
                            description = formatVpnPillLabel(state),
                            icon = Icons.Rounded.VpnKey,
                            active = state.vpnState.isConnected,
                            activeColor = TellyportColors.Success,
                            activeContainer = TellyportColors.SuccessContainer
                        )
                        StatusPill(
                            label = formatLocationPillLabel(state, activeProfileName, short = true),
                            description = formatLocationPillLabel(state, activeProfileName),
                            icon = Icons.Rounded.Place,
                            active = state.mockLocationStatus.isActive,
                            activeColor = TellyportColors.Primary,
                            activeContainer = TellyportColors.InfoContainer
                        )
                        if (tv.tellyport.accessibility.AccessibilityServiceState.isSupported) {
                            val autoSwitchLabel = if (state.permissionStatus.isAccessibilityEnabled) {
                                stringResource(R.string.auto_switch_on)
                            } else {
                                stringResource(R.string.auto_switch_off)
                            }
                            StatusPill(
                                icon = Icons.Rounded.SwapHoriz,
                                label = autoSwitchLabel,
                                description = autoSwitchLabel,
                                active = state.permissionStatus.isAccessibilityEnabled,
                                activeColor = TellyportColors.Success,
                                activeContainer = TellyportColors.SuccessContainer
                            )
                        }
                    }

            }
        }

        if (!setup.isComplete || state.mockLocationStatus.mockPermissionDenied) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Box(showsTop) {
                    SetupNeededBanner(done = setup.done, total = setup.total, onOpenSetup = onOpenSetup)
                }
            }
        }

        // Built-in Tailscale's sign-in ending, while a profile uses it.
        val signInNotice = tailscaleSignInNotice(state.embeddedTailscaleStatus, nowEpochMs)
            ?.takeIf { state.profiles.any { it.vpnBackend == VpnBackend.TAILSCALE_EMBEDDED } }
        if (signInNotice != null) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Box(showsTop) {
                    TailscaleSignInBanner(notice = signInNotice, onSignInAgain = onRenewTailscaleSignIn)
                }
            }
        }

        // Available Play Store update banner
        val availableUpdate = state.availableUpdate
        if (availableUpdate != null && !state.updateBannerDismissed) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    modifier = showsTop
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
                        TellyportSecondaryButton(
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
            formatSecondsLeft = { message, seconds -> resources.getString(R.string.seconds_left, message, seconds) },
            activeBarProfileId = activeProfileId(state),
            needsMullvadSignIn = needsMullvadSignIn(state)
        )
        if (feedbackBanner != null) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    modifier = showsTop
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(feedbackBanner.containerColor)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        feedbackBanner.stage?.let { ActivationStages(current = it) }
                        Text(
                            text = feedbackBanner.text,
                            color = TellyportColors.TextPrimary,
                            fontSize = TellyportTextSize.Secondary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    if (feedbackBanner.signInToMullvad) {
                        Spacer(Modifier.width(12.dp))
                        TellyportSecondaryButton(
                            text = stringResource(R.string.sign_in),
                            icon = Icons.Rounded.VpnKey,
                            onClick = onSignInToMullvad
                        )
                    }
                    feedbackBanner.openAnyway?.let { app ->
                        Spacer(Modifier.width(12.dp))
                        TellyportSecondaryButton(
                            text = stringResource(R.string.open_anyway),
                            onClick = { onOpenAnyway(app) }
                        )
                    }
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

        when {
            isWaitingForCloudSyncDecision(state) -> {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(showsTop) {
                        FirstSyncChoice(
                            syncing = isInitialCloudSyncPending(state),
                            failed = isInitialCloudSyncFailed(state),
                            onSignIn = onSignInCloudSync,
                            onSyncNow = onSyncCloudNow,
                            onSkip = onDismissCloudSyncSetup
                        )
                    }
                }
            }
            canOfferVpnSecretsSyncInSetup(state) && !state.cloudSyncSetupDismissed -> {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(showsTop) {
                        FirstSyncVpnSecretsChoice(
                            onEnable = onEnableSyncVpnSecrets,
                            onDismiss = onDismissCloudSyncSetup
                        )
                    }
                }
            }
            needsFirstVpnChoice(state.profiles) -> {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(showsTop) {
                        FirstVpnChoice(
                            choices = firstVpnChoices(
                                builtInTailscaleAvailable = state.embeddedTailscaleStatus.authState != EmbeddedTailscaleAuthState.Unavailable,
                                setUp = setUpVpnBackends(state)
                            ),
                            onChoose = onChooseFirstVpn
                        )
                    }
                }
            }
        }

        // Empty State
        if (state.profiles.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    modifier = showsTop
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
                    TellyportSecondaryButton(
                        text = stringResource(R.string.add_profile),
                        icon = Icons.Rounded.Add,
                        onClick = onCreateProfile
                    )
                }
            }
        } else {
            val canReorder = displayedProfiles.size > 1
            items(displayedProfiles, key = { it.id }) { saved ->
                // Its apps as this device has them: Paramount+'s phone app on a phone, not its TV one.
                val profile = remember(saved, installedPackages) {
                    saved.copy(mappedPackages = ProfilePresets.forDevice(saved.mappedPackages) { it in installedPackages })
                }
                val isProfileActive = activeProfileId(state) == profile.id
                val isProfileLoading = state.activationProgress is ActivationProgress.InProgress &&
                    state.activationProgress.profileId == profile.id
                val isDragging = draggingProfileId == saved.id
                val isKeyboardMoving = keyboardMovingId == saved.id

                val cardModifier = remember(gridState, saved.id) {
                    Modifier.scrollsToTopOnFocus(gridState) { gridState.inSameRow(saved.id, firstProfileId) }
                }
                    .let { if (isDragging) it else it.animateItem() }
                    .zIndex(if (isDragging || isKeyboardMoving) 1f else 0f)
                    .graphicsLayer {
                        if (isDragging) {
                            val origin = draggedOrigin
                            val currentOffset = gridState.layoutInfo.visibleItemsInfo
                                .firstOrNull { it.key == saved.id }
                                ?.offset
                            if (origin != null && currentOffset != null) {
                                translationX = origin.x - currentOffset.x
                                translationY = origin.y - currentOffset.y
                            }
                            scaleX = 1.02f
                            scaleY = 1.02f
                        }
                    }
                    .pointerInput(saved.id, canReorder) {
                        if (!canReorder) return@pointerInput
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                if (keyboardMovingId != null) return@detectDragGesturesAfterLongPress
                                val startOffset = gridState.layoutInfo.visibleItemsInfo
                                    .firstOrNull { it.key == saved.id }
                                    ?.offset
                                draggingProfileId = saved.id
                                draggedOrigin = startOffset?.let { Offset(it.x.toFloat(), it.y.toFloat()) }
                                previewOrder = latestStateProfiles
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            },
                            onDrag = { change, dragAmount ->
                                if (draggingProfileId != saved.id) return@detectDragGesturesAfterLongPress
                                change.consume()
                                val currentOrder = previewOrder ?: latestDisplayedProfiles
                                val profileIds = currentOrder.mapTo(HashSet()) { it.id }
                                val visible = gridState.layoutInfo.visibleItemsInfo
                                val draggedInfo = visible.firstOrNull { it.key == saved.id } ?: return@detectDragGesturesAfterLongPress
                                val origin = (draggedOrigin ?: Offset(draggedInfo.offset.x.toFloat(), draggedInfo.offset.y.toFloat())) + dragAmount
                                draggedOrigin = origin
                                val centerX = origin.x + draggedInfo.size.width / 2f
                                val centerY = origin.y + draggedInfo.size.height / 2f
                                val target = visible.firstOrNull { item ->
                                    val key = item.key as? String ?: return@firstOrNull false
                                    key != saved.id && key in profileIds &&
                                        centerX >= item.offset.x && centerX <= item.offset.x + item.size.width &&
                                        centerY >= item.offset.y && centerY <= item.offset.y + item.size.height
                                } ?: return@detectDragGesturesAfterLongPress
                                val targetId = target.key as String
                                val fromIndex = currentOrder.indexOfFirst { it.id == saved.id }
                                val toIndex = currentOrder.indexOfFirst { it.id == targetId }
                                if (fromIndex >= 0 && toIndex >= 0 && fromIndex != toIndex) {
                                    previewOrder = moveProfileInList(currentOrder, saved.id, toIndex - fromIndex)
                                }
                            },
                            onDragEnd = {
                                if (draggingProfileId != saved.id) return@detectDragGesturesAfterLongPress
                                val committed = previewOrder
                                draggingProfileId = null
                                draggedOrigin = null
                                previewOrder = null
                                if (committed != null && committed.map { it.id } != latestStateProfiles.map { it.id }) {
                                    latestOnReorderProfiles(committed.map { it.id })
                                }
                            },
                            onDragCancel = {
                                if (draggingProfileId != saved.id) return@detectDragGesturesAfterLongPress
                                draggingProfileId = null
                                draggedOrigin = null
                                previewOrder = null
                            }
                        )
                    }
                    .onPreviewKeyEvent { event ->
                        val isOkKey = event.key == Key.DirectionCenter || event.key == Key.Enter
                        if (isOkKey && event.type == KeyEventType.KeyUp && ignoreNextOkUp) {
                            ignoreNextOkUp = false
                            return@onPreviewKeyEvent true
                        }
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false

                        if (keyboardMovingId == null) {
                            if (
                                isOkKey &&
                                draggingProfileId == null &&
                                canReorder &&
                                (event.nativeKeyEvent.isLongPress || event.nativeKeyEvent.repeatCount > 0)
                            ) {
                                keyboardMovingId = saved.id
                                previewOrder = latestStateProfiles
                                ignoreNextOkUp = true
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                return@onPreviewKeyEvent true
                            }
                            return@onPreviewKeyEvent false
                        }

                        if (keyboardMovingId != saved.id) return@onPreviewKeyEvent false

                        val currentOrder = previewOrder ?: latestDisplayedProfiles
                        val profileIds = currentOrder.mapTo(HashSet()) { it.id }
                        val columns = (gridState.layoutInfo.visibleItemsInfo
                            .filter { it.key in profileIds }
                            .maxOfOrNull { it.column } ?: 0) + 1
                        when (event.key) {
                            Key.DirectionLeft -> {
                                previewOrder = moveProfileInList(currentOrder, saved.id, -1)
                                true
                            }
                            Key.DirectionRight -> {
                                previewOrder = moveProfileInList(currentOrder, saved.id, +1)
                                true
                            }
                            Key.DirectionUp -> {
                                previewOrder = moveProfileInList(currentOrder, saved.id, -columns)
                                true
                            }
                            Key.DirectionDown -> {
                                previewOrder = moveProfileInList(currentOrder, saved.id, +columns)
                                true
                            }
                            Key.DirectionCenter, Key.Enter -> {
                                if (event.nativeKeyEvent.repeatCount == 0) {
                                    val committed = previewOrder
                                    keyboardMovingId = null
                                    previewOrder = null
                                    ignoreNextOkUp = true
                                    if (committed != null && committed.map { it.id } != latestStateProfiles.map { it.id }) {
                                        latestOnReorderProfiles(committed.map { it.id })
                                    }
                                }
                                true
                            }
                            Key.Back, Key.Escape -> {
                                keyboardMovingId = null
                                previewOrder = null
                                ignoreNextOkUp = false
                                true
                            }
                            else -> false
                        }
                    }

                RegionalProfileCard(
                    profile = profile,
                    modifier = cardModifier,
                    isActive = isProfileActive,
                    isLoading = isProfileLoading,
                    isReordering = isDragging || isKeyboardMoving,
                    showReorderHint = isKeyboardMoving,
                    appNames = appNames,
                    countryChecked = isProfileActive && state.activeSession?.profileId == profile.id &&
                        state.activeSession.countryChecked,
                    onActivate = {
                        if (asksWhichApp(profile)) choosingAppFor = profile else onActivateProfile(profile)
                    },
                    onOpenApp = { pkg -> onOpenApp(profile, pkg) },
                    onStop = stop,
                    stopping = stopping,
                    onEdit = { onEditProfile(saved) },
                    focusModifier = if (profile.id == focusProfileId) Modifier.focusRequester(returnFocus) else Modifier,
                    isInstalled = { it in installedPackages },
                    openAppsOnTap = state.openAppsOnTap,
                    mullvadRelays = state.mullvadRelays,
                    nordVpnRelays = state.nordVpnRelays,
                    exitNodeOffline = profile.vpnBackend == VpnBackend.TAILSCALE_EMBEDDED &&
                        state.embeddedTailscaleStatus.exitNodes.any { !it.online && it.matchesIdentifier(profile.tunnelName) }
                )
            }
        }
    }

    }

    choosingAppFor?.let { profile ->
        WhichAppDialog(
            profile = profile,
            appNames = appNames,
            onOpenApp = { pkg ->
                choosingAppFor = null
                onOpenApp(profile, pkg)
            },
            onJustSwitch = {
                choosingAppFor = null
                onActivateProfile(profile.copy(autoLaunchApp = false))
            },
            onDismiss = { choosingAppFor = null }
        )
    }
}

/**
 * Focus on anything inside scrolls [gridState] as near its top as keeps the focused control in view,
 * while [applies]: the grid is asked to show the whole viewport ending at that control.
 */
@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.scrollsToTopOnFocus(gridState: LazyGridState, applies: () -> Boolean): Modifier =
    bringIntoViewResponder(object : BringIntoViewResponder {
        override fun calculateRectForParent(localRect: Rect): Rect {
            val viewport = gridState.layoutInfo.viewportSize.height
            return if (applies()) localRect.copy(top = minOf(localRect.top, localRect.bottom - viewport)) else localRect
        }

        // Nothing in here scrolls; the grid does.
        override suspend fun bringChildIntoView(localRect: () -> Rect?) = Unit
    })

private fun LazyGridState.inSameRow(key: Any, otherKey: Any?): Boolean {
    val items = layoutInfo.visibleItemsInfo
    val row = items.firstOrNull { it.key == key }?.row ?: return false
    return items.any { it.key == otherKey && it.row == row }
}

/**
 * The logo and name, pinned above the list on every form factor; a line under it once the list
 * scrolls beneath.
 */
@Composable
private fun DashboardTopBar(
    scrolled: Boolean,
    margin: Dp,
    showNewProfile: Boolean,
    onCreateProfile: () -> Unit,
    updateAvailable: Boolean,
    onOpenSettings: () -> Unit
) {
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = margin, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            TellyportLogo(size = 32.dp)
            Text(
                text = stringResource(R.string.app_name),
                color = TellyportColors.TextPrimary,
                fontSize = TellyportTextSize.Title,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (showNewProfile) {
                // Named where there's room; a plus on a phone.
                TellyportSecondaryButton(
                    text = if (wide) stringResource(R.string.new_profile) else "",
                    icon = Icons.Rounded.Add,
                    iconContentDescription = stringResource(R.string.new_profile),
                    onClick = onCreateProfile
                )
            }
            TellyportSecondaryButton(
                text = "",
                icon = Icons.Rounded.Settings,
                iconContentDescription = stringResource(if (updateAvailable) R.string.settings_update_available else R.string.settings),
                iconDot = updateAvailable,
                onClick = onOpenSettings
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(if (scrolled) TellyportColors.BorderSubtle else Color.Transparent)
        )
    }
}

/** What's on, pinned under the top bar, with Stop: no scrolling to the card to turn it off. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActiveBar(
    label: String,
    detail: String?,
    margin: Dp,
    stopping: Boolean,
    onStop: () -> Unit,
    icon: String? = null,
    onOpenDetails: () -> Unit = {},
    exit: List<String> = emptyList(),
    reputation: IpSignalLevel? = null,
    streaming: IpSignalLevel? = null,
    speedQuality: tv.tellyport.vpn.SpeedQualityTier? = null,
    serverRating: tv.tellyport.data.ServerRating? = null,
    onRateGood: (() -> Unit)? = null,
    onRateBad: (() -> Unit)? = null,
    /** Null when there's no other server. */
    onTryAnotherServer: (() -> Unit)? = null
) {
    // Beside the text on TV; on a phone's width, move all buttons (including Stop) to one row underneath.
    val narrow = LocalConfiguration.current.screenWidthDp < 600
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = margin, vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(TellyportColors.SuccessContainer)
            .padding(start = 16.dp, end = if (narrow) 16.dp else 8.dp, top = 8.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (icon != null) {
                Text(
                    text = icon,
                    fontSize = TellyportTextSize.Heading
                )
            } else {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .background(TellyportColors.Success)
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = label,
                    color = TellyportColors.TextPrimary,
                    fontSize = TellyportTextSize.Body,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                exit.forEach { line ->
                    Text(
                        text = line,
                        color = TellyportColors.TextSecondary,
                        fontSize = TellyportTextSize.Secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (reputation != null || streaming != null || speedQuality != null) {
                    IpSignalRow(reputation = reputation, streaming = streaming, speedQuality = speedQuality)
                }
                if (detail != null) {
                    Text(
                        text = detail,
                        color = TellyportColors.TextSecondary,
                        fontSize = TellyportTextSize.Secondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (stopping) {
                androidx.compose.material3.CircularProgressIndicator(
                    modifier = Modifier.padding(horizontal = 12.dp).size(24.dp),
                    color = TellyportColors.Success,
                    strokeWidth = 3.dp
                )
            } else if (!narrow) {
                ActiveBarSecondaryActions(
                    onOpenDetails = onOpenDetails,
                    serverRating = serverRating,
                    onRateBad = onRateBad,
                    onRateGood = onRateGood,
                    onTryAnotherServer = onTryAnotherServer
                )
                TellyportSecondaryButton(
                    text = stringResource(R.string.stop),
                    icon = Icons.Rounded.Stop,
                    onClick = onStop,
                    contentColor = TellyportColors.Danger
                )
            }
        }
        if (narrow && !stopping) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ActiveBarSecondaryActions(
                    onOpenDetails = onOpenDetails,
                    serverRating = serverRating,
                    onRateBad = onRateBad,
                    onRateGood = onRateGood,
                    onTryAnotherServer = onTryAnotherServer
                )
                TellyportSecondaryButton(
                    text = stringResource(R.string.stop),
                    icon = Icons.Rounded.Stop,
                    onClick = onStop,
                    contentColor = TellyportColors.Danger
                )
            }
        }
    }
}

@Composable
private fun ActiveBarSecondaryActions(
    onOpenDetails: () -> Unit,
    serverRating: tv.tellyport.data.ServerRating?,
    onRateBad: (() -> Unit)?,
    onRateGood: (() -> Unit)?,
    onTryAnotherServer: (() -> Unit)?
) {
    ConnectionDetailsButton(onClick = onOpenDetails)
    if (onRateBad != null) {
        val isBad = serverRating == tv.tellyport.data.ServerRating.BAD
        TellyportSecondaryButton(
            text = "",
            icon = Icons.Rounded.ThumbDown,
            iconContentDescription = stringResource(R.string.server_rating_mark_bad),
            containerColor = if (isBad) TellyportColors.DangerContainer else TellyportColors.SurfaceElevated,
            borderColor = if (isBad) TellyportColors.Danger else TellyportColors.BorderSubtle,
            contentColor = if (isBad) TellyportColors.Danger else TellyportColors.TextPrimary,
            onClick = onRateBad
        )
    }
    if (onRateGood != null) {
        val isGood = serverRating == tv.tellyport.data.ServerRating.GOOD
        TellyportSecondaryButton(
            text = "",
            icon = Icons.Rounded.ThumbUp,
            iconContentDescription = stringResource(R.string.server_rating_mark_good),
            containerColor = if (isGood) TellyportColors.SuccessContainer else TellyportColors.SurfaceElevated,
            borderColor = if (isGood) TellyportColors.Success else TellyportColors.BorderSubtle,
            contentColor = if (isGood) TellyportColors.Success else TellyportColors.TextPrimary,
            onClick = onRateGood
        )
    }
    if (onTryAnotherServer != null) {
        TryAnotherServerButton(onTryAnotherServer)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IpSignalRow(
    reputation: IpSignalLevel?,
    streaming: IpSignalLevel?,
    speedQuality: tv.tellyport.vpn.SpeedQualityTier? = null
) {
    FlowRow(
        modifier = Modifier.padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        reputation?.let { IpSignalItem(label = stringResource(R.string.status_field_reputation), level = it) }
        streaming?.let { IpSignalItem(label = stringResource(R.string.status_field_streaming), level = it) }
        speedQuality?.let { SpeedQualityItem(tier = it) }
    }
}

@Composable
private fun SpeedQualityItem(tier: tv.tellyport.vpn.SpeedQualityTier) {
    val (labelRes, tint) = when (tier) {
        tv.tellyport.vpn.SpeedQualityTier.EIGHT_K -> R.string.speed_test_8k to TellyportColors.Success
        tv.tellyport.vpn.SpeedQualityTier.FOUR_K -> R.string.speed_test_4k to TellyportColors.Success
        tv.tellyport.vpn.SpeedQualityTier.HD -> R.string.speed_test_hd to TellyportColors.Success
        tv.tellyport.vpn.SpeedQualityTier.SLOW -> R.string.speed_quality_slow to TellyportColors.Warning
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.Speed,
            contentDescription = stringResource(R.string.status_field_speed),
            tint = tint,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = stringResource(labelRes),
            color = tint,
            fontSize = TellyportTextSize.Secondary,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun IpSignalItem(
    label: String,
    level: IpSignalLevel
) {
    val (icon, tint, levelRes) = when (level) {
        IpSignalLevel.GREEN -> Triple(Icons.Rounded.CheckCircle, TellyportColors.Success, R.string.ip_signal_good)
        IpSignalLevel.YELLOW -> Triple(Icons.Rounded.Warning, TellyportColors.Warning, R.string.ip_signal_fair)
        IpSignalLevel.RED -> Triple(Icons.Rounded.DoNotDisturbOn, TellyportColors.Danger, R.string.ip_signal_poor)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = stringResource(levelRes),
            tint = tint,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = label,
            color = tint,
            fontSize = TellyportTextSize.Secondary,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ConnectionDetailsButton(onClick: () -> Unit) {
    TellyportSecondaryButton(
        text = "",
        icon = Icons.Rounded.Info,
        iconContentDescription = stringResource(R.string.connection_details_button),
        onClick = onClick
    )
}

@Composable
private fun TryAnotherServerButton(onClick: () -> Unit) {
    TellyportSecondaryButton(
        text = "",
        icon = Icons.Rounded.SkipNext,
        iconContentDescription = stringResource(R.string.server_rating_next_server),
        onClick = onClick
    )
}

/** Rating key for the currently connected built-in VPN server, or null if none is active. */
internal fun activeServerRatingKey(state: TellyportUiState): String? {
    val session = state.activeSession ?: return null
    if (!state.vpnState.isConnected || !session.vpnBackend.usesBuiltInWireGuard) return null
    val server = session.tunnelName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return tv.tellyport.data.serverRatingKey(session.vpnBackend, session.profileId, server)
}

/** The profile that's on, if Tellyport runs its VPN and it has a server besides the one it's on. */
internal fun profileWithSpareServers(state: TellyportUiState): RegionalProfile? {
    val session = state.activeSession ?: return null
    val profile = state.profiles.firstOrNull { it.id == session.profileId } ?: return null
    val names = when (profile.vpnBackend) {
        VpnBackend.WIREGUARD -> profile.servers.map { it.name }
        VpnBackend.MULLVAD -> state.mullvadRelays
            ?.candidates(profile.mullvadLocation, profile.mullvadProvider)?.map { it.hostname }.orEmpty()
        VpnBackend.NORDVPN -> if (profile.nordVpnDedicatedServer != null) {
            emptyList()
        } else {
            state.nordVpnRelays?.candidates(profile.nordVpnLocation)?.map { it.hostname }.orEmpty()
        }
        else -> emptyList()
    }
    val nonBad = names.filter { name ->
        val key = tv.tellyport.data.serverRatingKey(profile.vpnBackend, profile.id, name)
        state.serverRatings[key] != tv.tellyport.data.ServerRating.BAD
    }
    val usable = nonBad.ifEmpty { names }
    return profile.takeIf { usable.any { it != session.tunnelName } }
}

/** Where the connection comes out with nothing on: the active bar's place, without Stop. */
@Composable
private fun ConnectionBar(
    lines: List<String>,
    margin: Dp,
    flag: String? = null,
    reputation: IpSignalLevel? = null,
    streaming: IpSignalLevel? = null,
    speedQuality: tv.tellyport.vpn.SpeedQualityTier? = null,
    onOpenDetails: () -> Unit = {}
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = margin, vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(TellyportColors.Surface)
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (flag != null) {
            Text(
                text = flag,
                fontSize = TellyportTextSize.Heading
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.Public,
                contentDescription = null,
                tint = TellyportColors.TextMuted,
                modifier = Modifier.size(16.dp)
            )
        }
        Column(Modifier.weight(1f)) {
            lines.forEach { line ->
                Text(
                    text = line,
                    color = TellyportColors.TextSecondary,
                    fontSize = TellyportTextSize.Secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (reputation != null || streaming != null || speedQuality != null) {
                IpSignalRow(reputation = reputation, streaming = streaming, speedQuality = speedQuality)
            }
        }
        ConnectionDetailsButton(onOpenDetails)
    }
}

/** How long the active bar says it's turning off before offering Stop again. */
private const val STOP_WAIT_MS = 20_000L

/** When what's on turns itself off, if it does. */
@Composable
internal fun turnsOffText(state: TellyportUiState): String? {
    val autoDisconnect = state.autoDisconnectSettings
    val autoSwitch = tv.tellyport.accessibility.AccessibilityServiceState.isSupported &&
        state.permissionStatus.isAccessibilityEnabled
    return when {
        autoDisconnect.whenAppCloses && state.shizukuStatus.isReady ->
            stringResource(R.string.turns_off_when_you_close_app)
        autoDisconnect.enabled && autoSwitch ->
            stringResource(R.string.turns_off_s_after_you_go, autoDisconnect.gracePeriodSeconds)
        else -> null
    }
}

/** Activate asks which app to open: the profile opens one, and has more than one. */
internal fun asksWhichApp(profile: RegionalProfile): Boolean =
    profile.autoLaunchApp && profile.mappedPackages.count { it.isNotBlank() } > 1

/** After Activate, for a profile with several apps: open one of them, or just switch. */
@Composable
private fun WhichAppDialog(
    profile: RegionalProfile,
    appNames: AppNames,
    onOpenApp: (String) -> Unit,
    onJustSwitch: () -> Unit,
    onDismiss: () -> Unit
) {
    val firstApp = remember { FocusRequester() }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        WhichAppChoice(profile, appNames, onOpenApp, onJustSwitch, onDismiss, firstApp)
    }
    // The remote starts on the first app, not wherever focus was behind the dialog.
    LaunchedEffect(Unit) {
        runCatching { firstApp.requestFocus() }.exceptionOrNull()?.let {
            TellyportLog.event("ui: Couldn't focus the first app: %s", safe(it.javaClass.simpleName))
        }
    }
}

/** The dialog's content, on its own for screenshots. */
@Composable
internal fun WhichAppChoice(
    profile: RegionalProfile,
    appNames: AppNames,
    onOpenApp: (String) -> Unit,
    onJustSwitch: () -> Unit,
    onDismiss: () -> Unit,
    firstApp: FocusRequester = remember { FocusRequester() }
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(TellyportColors.Surface)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.open_which_app, profile.name),
            color = TellyportColors.TextPrimary,
            fontSize = TellyportTextSize.Heading,
            fontWeight = FontWeight.Bold
        )
        // The apps scroll, between a title and buttons that stay: a TV is only 540dp high.
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(androidx.compose.foundation.rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            profile.mappedPackages.filter { it.isNotBlank() }.forEachIndexed { index, pkg ->
                TellyportSecondaryButton(
                    text = appNames.name(pkg),
                    icon = Icons.AutoMirrored.Rounded.OpenInNew,
                    onClick = { onOpenApp(pkg) },
                    modifier = Modifier.fillMaxWidth()
                        .then(if (index == 0) Modifier.focusRequester(firstApp) else Modifier)
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TellyportSecondaryButton(text = stringResource(R.string.just_switch), onClick = onJustSwitch)
            TellyportSecondaryButton(text = stringResource(R.string.cancel), onClick = onDismiss)
        }
    }
}

/** Whether the profile that's on uses a Wi-Fi network rather than a VPN. */
internal fun isOnWifiProfile(state: TellyportUiState): Boolean = state.activeSession?.vpnBackend == VpnBackend.WIFI

/** Where the active VPN or direct connection comes out: prefers the active session's checked exit. */
internal fun activeExitFor(state: TellyportUiState): VpnExit? {
    val isAnyActive = state.mockLocationStatus.isActive ||
        state.vpnState.isConnected ||
        state.activeSession != null
    return if (isAnyActive) {
        state.activeSession
            ?.takeIf { it.countryChecked && (state.vpnState.isConnected || isOnWifiProfile(state)) }
            ?.exit
            ?: state.connection
    } else {
        state.connection
    }
}

/** Top bar hides saved speed badges older than 24 hours; Connection details still shows them with age. */
internal const val TOP_BAR_SPEED_MAX_AGE_MS = 24L * 60L * 60L * 1000L

/** Stable, non-PII storage key for the last saved speed test on the current VPN server or direct link. */
internal fun speedTestKeyFor(state: TellyportUiState): String {
    val session = state.activeSession
    if (session != null && (state.vpnState.isConnected || isOnWifiProfile(state))) {
        val server = session.tunnelName?.takeIf { it.isNotBlank() }
        return when {
            server == null -> "vpn:${session.vpnBackend.name}:${session.profileId}"
            session.vpnBackend == tv.tellyport.data.VpnBackend.WIREGUARD ||
                session.vpnBackend == tv.tellyport.data.VpnBackend.WIFI ->
                "vpn:${session.vpnBackend.name}:${session.profileId}:$server"
            else -> "vpn:${session.vpnBackend.name}:$server"
        }
    }
    if (state.vpnState.isConnected) {
        val handle = state.vpnState.networkHandle?.takeIf { it != 0L }
        return if (handle != null) {
            "vpn:${state.vpnState.inferredBackend.name}:$handle"
        } else {
            "vpn:${state.vpnState.inferredBackend.name}"
        }
    }
    val transport = state.directTransport?.takeIf { it.isNotBlank() } ?: "other"
    val conn = state.connection
    val asn = conn?.asn
    if (asn != null) {
        return "direct:$transport:asn:$asn"
    }
    val provider = conn?.provider
        ?.let { tv.tellyport.data.shortProviderName(it) }
        ?.trim()
        ?.lowercase(java.util.Locale.US)
        ?.takeIf { it.isNotEmpty() }
    if (provider != null) {
        return "direct:$transport:isp:$provider"
    }
    return state.defaultNetworkHandle?.takeIf { it != 0L }?.let { "direct:$transport:net:$it" } ?: "direct:$transport"
}

/** The profile whose location, VPN or Wi-Fi is on now, if any. */
internal fun activeProfileId(state: TellyportUiState): String? = state.profiles.firstOrNull { profile ->
    (state.mockLocationStatus.isActive && state.mockLocationStatus.activeProfileId == profile.id) ||
        ((state.vpnState.isConnected || isOnWifiProfile(state)) && state.activeSession?.profileId == profile.id)
}?.id

/**
 * The country a region code names, in the user's language: `UK` is Tellyport's spelling of
 * `GB`. Null for a code that isn't a country.
 */
internal fun countryName(regionCode: String, locale: Locale = Locale.getDefault()): String? {
    val iso = regionCode.trim().uppercase(Locale.ROOT).let { if (it == "UK") "GB" else it }
    if (iso.length != 2 || iso !in Locale.getISOCountries()) return null
    return Locale("", iso).getDisplayCountry(locale).takeIf { it.isNotBlank() }
}

@Composable
internal fun formatVpnPillLabel(state: TellyportUiState, short: Boolean = false): String {
    if (!state.vpnState.isConnected) return stringResource(R.string.vpn_off)
    val backendLabel = when {
        state.activeSession != null -> state.activeSession.vpnBackend.displayName
        state.vpnState.inferredBackend == InferredVpnBackend.TAILSCALE -> stringResource(R.string.tailscale)
        else -> state.vpnState.inferredBackend.displayName
    }
    return if (short) backendLabel else stringResource(R.string.vpn_pill, backendLabel)
}

@Composable
internal fun formatLocationPillLabel(state: TellyportUiState, activeProfileName: String?, short: Boolean = false): String {
    if (!state.mockLocationStatus.isActive) return stringResource(R.string.real_location)
    val name = state.mockLocationStatus.activeProfileName ?: activeProfileName
    return when {
        name.isNullOrBlank() -> stringResource(R.string.location_set)
        short -> name
        else -> stringResource(R.string.location_pill, name)
    }
}

internal data class FeedbackBanner(
    val text: String,
    val containerColor: Color,
    val dismissible: Boolean = false,
    /** While switching: the part under way, shown as steps above [text]. */
    val stage: ActivationStage? = null,
    /** Offers Mullvad's sign-in, for a profile that couldn't start without it. */
    val signInToMullvad: Boolean = false,
    /** Offers the app that only flagged servers kept closed. */
    val openAnyway: tv.tellyport.vpn.OpenAnyway? = null
)

/** Whether the switch that just failed was a Mullvad or NordVPN profile's, with Tellyport not signed in. */
internal fun needsMullvadSignIn(state: TellyportUiState): Boolean {
    val warning = state.activationProgress as? ActivationProgress.Warning ?: return false
    return (!state.mullvadSignedIn &&
        state.profiles.any { it.id == warning.profileId && it.vpnBackend == VpnBackend.MULLVAD }) ||
        (!state.nordVpnSignedIn &&
            state.profiles.any { it.id == warning.profileId && it.vpnBackend == VpnBackend.NORDVPN })
}

internal fun resolveFeedbackBanner(
    progress: ActivationProgress,
    bannerMessage: String?,
    serviceError: String?,
    formatSecondsLeft: (message: String, seconds: Int) -> String,
    /** The profile the bar at the top shows as on: its "is on" banner would only repeat it. */
    activeBarProfileId: String? = null,
    needsMullvadSignIn: Boolean = false
): FeedbackBanner? {
    return when {
        progress is ActivationProgress.InProgress -> FeedbackBanner(
            text = progress.secondsLeft?.let { formatSecondsLeft(progress.message, it) } ?: progress.message,
            containerColor = TellyportColors.InfoContainer,
            stage = progress.stage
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
            containerColor = TellyportColors.WarningContainer,
            signInToMullvad = needsMullvadSignIn,
            openAnyway = progress.openAnyway
        )
        progress is ActivationProgress.Active && !progress.notice.isNullOrBlank() -> FeedbackBanner(
            text = progress.notice,
            containerColor = TellyportColors.WarningContainer
        )
        progress is ActivationProgress.Active && progress.profileId == activeBarProfileId -> null
        progress is ActivationProgress.Active -> FeedbackBanner(
            text = progress.summary,
            containerColor = TellyportColors.SuccessContainer
        )
        else -> null
    }
}

internal fun moveProfileInList(
    profiles: List<RegionalProfile>,
    profileId: String,
    delta: Int
): List<RegionalProfile> {
    val from = profiles.indexOfFirst { it.id == profileId }
    if (from < 0 || delta == 0) return profiles
    val to = (from + delta).coerceIn(0, profiles.lastIndex)
    if (to == from) return profiles
    return profiles.toMutableList().apply { add(to, removeAt(from)) }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun RegionalProfileCard(
    profile: RegionalProfile,
    modifier: Modifier,
    isActive: Boolean,
    isLoading: Boolean,
    isReordering: Boolean = false,
    showReorderHint: Boolean = false,
    appNames: AppNames,
    countryChecked: Boolean,
    onActivate: () -> Unit,
    onStop: () -> Unit,
    onEdit: () -> Unit,
    onOpenApp: (String) -> Unit = {},
    stopping: Boolean = false,
    focusModifier: Modifier = Modifier,
    isInstalled: (String) -> Boolean = { true },
    openAppsOnTap: Boolean = true,
    mullvadRelays: tv.tellyport.vpn.MullvadRelayList? = null,
    nordVpnRelays: tv.tellyport.vpn.NordVpnRelayList? = null,
    /** Its Built-in Tailscale exit node is offline, so switching to it would fail. */
    exitNodeOffline: Boolean = false
) {
    // An app can be opened from here once its profile has a VPN to switch to.
    val appsOpen = openAppsOnTap && profile.vpnBackend != VpnBackend.UNCONFIGURED
    val country = countryName(profile.regionCode)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = SurfaceDefaults.colors(
            containerColor = if (isActive) Color(0xFF102438) else TellyportColors.Surface,
            contentColor = TellyportColors.TextPrimary
        ),
        border = Border(
            border = BorderStroke(
                width = if (isReordering || isActive) 2.dp else 1.dp,
                color = when {
                    isReordering -> TellyportColors.Primary
                    isActive -> TellyportColors.Success
                    else -> TellyportColors.BorderSubtle
                }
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
                    val badgeIcon = profile.displayIcon()
                    val badgeName = country ?: profile.regionCode.uppercase(Locale.US)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isActive) TellyportColors.SuccessContainer else TellyportColors.InfoContainer)
                            .padding(horizontal = if (badgeIcon != null) 8.dp else 12.dp, vertical = if (badgeIcon != null) 4.dp else 8.dp)
                            .clearAndSetSemantics { contentDescription = badgeName }
                    ) {
                        Text(
                            // The profile's icon (or its country's flag) says it at a glance; its code where there's none.
                            text = badgeIcon ?: profile.regionCode.uppercase(Locale.US),
                            color = if (isActive) TellyportColors.Success else TellyportColors.Primary,
                            fontSize = if (badgeIcon != null) TellyportTextSize.Heading else TellyportTextSize.Secondary,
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

                when {
                    showReorderHint -> InfoBadge(
                        text = stringResource(R.string.reorder_move_hint),
                        containerColor = TellyportColors.InfoContainer,
                        contentColor = TellyportColors.Primary
                    )
                    isActive -> InfoBadge(
                        text = if (countryChecked && country != null) {
                            stringResource(R.string.vpn_in_country, country)
                        } else {
                            stringResource(R.string.active)
                        },
                        containerColor = TellyportColors.SuccessContainer,
                        contentColor = TellyportColors.Success
                    )
                }
            }

            // Said before it's pressed, rather than as a failure after.
            if (exitNodeOffline) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CloudOff,
                        contentDescription = null,
                        tint = TellyportColors.Warning,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.exit_node_offline_on_card),
                        color = TellyportColors.Warning,
                        fontSize = TellyportTextSize.Secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // The flag says the country; a profile that leaves the location alone says that.
            if (!profile.setLocation) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LocationOff,
                        contentDescription = null,
                        tint = TellyportColors.TextMuted,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.real_location),
                        color = TellyportColors.TextSecondary,
                        fontSize = TellyportTextSize.Secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // VPN Backend Badge & Mapped Streaming Apps
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val vpnLabel = vpnBadgeLabel(
                    profile = profile,
                    mullvadRelays = mullvadRelays,
                    nordVpnRelays = nordVpnRelays,
                    serverCountLabel = { stringResource(R.string.wireguard_server_count, it) },
                    dedicatedIpLabel = stringResource(R.string.nordvpn_dedicated_ip)
                )
                val (vpnBg, vpnFg) = when (profile.vpnBackend) {
                    VpnBackend.UNCONFIGURED -> TellyportColors.WarningContainer to TellyportColors.Warning
                    VpnBackend.TAILSCALE -> Color(0xFF1A2347) to Color(0xFF93C5FD)
                    VpnBackend.TAILSCALE_EMBEDDED -> Color(0xFF12303D) to Color(0xFF7DD3FC)
                    VpnBackend.MULLVAD -> Color(0xFF2A2A12) to Color(0xFFFDE68A)
                    VpnBackend.NORDVPN -> Color(0xFF132645) to Color(0xFF93C5FD)
                    VpnBackend.WIREGUARD -> Color(0xFF2B1C3D) to Color(0xFFD8B4FE)
                    VpnBackend.WG_TUNNEL -> Color(0xFF2B1C3D) to Color(0xFFD8B4FE)
                    VpnBackend.SOCKS_WRAPPER -> Color(0xFF1B2E3C) to Color(0xFF67E8F9)
                    VpnBackend.WIFI -> Color(0xFF14342B) to Color(0xFF6EE7B7)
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
                }
            }

            if (!appsOpen && profile.mappedPackages.isNotEmpty()) {
                // Not openable yet: the apps' icons only, to say what the profile is for.
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    profile.mappedPackages.forEach { pkg ->
                        val name = appNames.name(pkg)
                        AppIconWithFlag(
                            packageName = pkg,
                            label = appNames.label(pkg),
                            isInstalled = isInstalled(pkg),
                            flag = countryFlag(appNames.tag(pkg)),
                            size = 32.dp,
                            modifier = Modifier.clearAndSetSemantics { contentDescription = name }
                        )
                    }
                }
            }

            if (appsOpen && profile.mappedPackages.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Every app, not the first few: without auto-switch this is the only way to open it.
                    profile.mappedPackages.forEach { pkg ->
                        val installed = isInstalled(pkg)
                        AppTile(
                            packageName = pkg,
                            appNames = appNames,
                            isInstalled = installed,
                            description = if (installed) {
                                stringResource(R.string.open_app_in_profile, appNames.name(pkg), profile.name)
                            } else {
                                stringResource(R.string.install_app_from_play_store, appNames.name(pkg))
                            },
                            onClick = { onOpenApp(pkg) },
                            enabled = !isLoading
                        )
                    }
                }
            }

            // Primary Controls Row (Focusable individually on D-Pad)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                when {
                    isActive -> TellyportSecondaryButton(
                        text = stringResource(if (stopping) R.string.turning_off_now else R.string.stop),
                        icon = Icons.Rounded.Stop,
                        onClick = onStop,
                        enabled = !stopping,
                        contentColor = TellyportColors.Danger,
                        modifier = Modifier.weight(1f)
                    )
                    profile.vpnBackend == VpnBackend.UNCONFIGURED -> TellyportSecondaryButton(
                        text = stringResource(R.string.set_up_profile),
                        icon = Icons.Rounded.Edit,
                        onClick = onEdit,
                        modifier = Modifier.weight(1f).then(focusModifier)
                    )
                    else -> TellyportSecondaryButton(
                        text = if (isLoading) stringResource(R.string.activating) else stringResource(R.string.activate),
                        icon = Icons.Rounded.PlayArrow,
                        onClick = onActivate,
                        enabled = !isLoading,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Unconfigured cards' main button already opens the editor.
                if (profile.vpnBackend != VpnBackend.UNCONFIGURED) {
                    TellyportSecondaryButton(
                        text = stringResource(R.string.edit),
                        icon = Icons.Rounded.Edit,
                        onClick = onEdit,
                        modifier = focusModifier
                    )
                }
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

/**
 * The parts of a switch as steps: done ones ticked, the current one bold. They wrap on a narrow
 * screen: in one row, the last step was squeezed to no width, a letter a line.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActivationStages(current: ActivationStage) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        ActivationStage.entries.forEach { stage ->
            val done = stage.ordinal < current.ordinal
            val isCurrent = stage == current
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (done) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = when {
                        done -> TellyportColors.Success
                        isCurrent -> TellyportColors.Primary
                        else -> TellyportColors.TextMuted
                    },
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(
                        when (stage) {
                            ActivationStage.LOCATION -> R.string.stage_location
                            ActivationStage.VPN -> R.string.stage_vpn
                            ActivationStage.COUNTRY -> R.string.stage_country
                            ActivationStage.APP -> R.string.stage_app
                        }
                    ),
                    color = if (isCurrent) TellyportColors.TextPrimary else TellyportColors.TextSecondary,
                    fontSize = TellyportTextSize.Label,
                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal
                )
            }
        }
    }
}

/**
 * Shown on a fresh device before [FirstVpnChoice] so existing users can sign in with Google and
 * pull their synced profiles before being prompted to set up VPNs locally.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FirstSyncChoice(
    syncing: Boolean,
    failed: Boolean,
    onSignIn: () -> Unit,
    onSyncNow: () -> Unit,
    onSkip: () -> Unit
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
            text = stringResource(R.string.first_sync_title),
            color = TellyportColors.TextPrimary,
            fontSize = TellyportTextSize.Heading,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = when {
                syncing -> stringResource(R.string.cloud_sync_status_syncing)
                failed -> stringResource(R.string.setup_sync_failed_detail)
                else -> stringResource(R.string.first_sync_detail)
            },
            color = TellyportColors.TextSecondary,
            fontSize = TellyportTextSize.Secondary
        )
        if (!syncing) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (failed) {
                    TellyportSecondaryButton(
                        text = stringResource(R.string.cloud_sync_now),
                        icon = Icons.Rounded.Sync,
                        onClick = onSyncNow
                    )
                } else {
                    TellyportSecondaryButton(
                        text = stringResource(R.string.cloud_sync_sign_in),
                        icon = Icons.Rounded.CloudSync,
                        onClick = onSignIn
                    )
                }
                TellyportSecondaryButton(
                    text = stringResource(R.string.setup_without_syncing),
                    onClick = onSkip
                )
            }
        }
    }
}

/**
 * Shown after Google sign-in brings over WireGuard or Mullvad profiles whose configs/account
 * aren't on this device yet, offering one-tap opt-in to VPN secrets sync.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FirstSyncVpnSecretsChoice(
    onEnable: () -> Unit,
    onDismiss: () -> Unit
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
            text = stringResource(R.string.first_sync_vpn_secrets_title),
            color = TellyportColors.TextPrimary,
            fontSize = TellyportTextSize.Heading,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = stringResource(R.string.first_sync_vpn_secrets_detail),
            color = TellyportColors.TextSecondary,
            fontSize = TellyportTextSize.Secondary
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TellyportSecondaryButton(
                text = stringResource(R.string.setup_sync_vpn_configs),
                icon = Icons.Rounded.CloudSync,
                onClick = onEnable
            )
            TellyportSecondaryButton(
                text = stringResource(R.string.not_now),
                onClick = onDismiss
            )
        }
    }
}

/** Asked once, while no profile has a VPN: sets them all at one go instead of one Set up each. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FirstVpnChoice(choices: List<VpnBackend>, onChoose: (VpnBackend) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(TellyportColors.Surface)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.which_vpn),
            color = TellyportColors.TextPrimary,
            fontSize = TellyportTextSize.Heading,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = stringResource(R.string.which_vpn_detail),
            color = TellyportColors.TextSecondary,
            fontSize = TellyportTextSize.Secondary
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            choices.forEach { backend ->
                TellyportSecondaryButton(text = backend.displayName, onClick = { onChoose(backend) })
            }
        }
    }
}

/**
 * A profile card's VPN, as a person would say it: "Mullvad • New York • xtom", "WireGuard • 3
 * servers", "WG Tunnel • us-nyc-wg-301".
 */
internal inline fun vpnBadgeLabel(
    profile: RegionalProfile,
    mullvadRelays: tv.tellyport.vpn.MullvadRelayList?,
    nordVpnRelays: tv.tellyport.vpn.NordVpnRelayList? = null,
    serverCountLabel: (Int) -> String = { "$it servers" },
    dedicatedIpLabel: String = "Dedicated IP"
): String =
    listOfNotNull(
        profile.vpnBackend.displayName,
        when (profile.vpnBackend) {
            VpnBackend.MULLVAD -> profile.mullvadLocation?.let { code ->
                mullvadRelays?.city(code)?.shortName ?: code
            }
            VpnBackend.NORDVPN -> profile.nordVpnLocation?.let { code ->
                nordVpnRelays?.city(code)?.shortName ?: code
            }
            VpnBackend.WIREGUARD -> when (profile.servers.size) {
                0 -> null
                1 -> profile.servers.single().name
                else -> serverCountLabel(profile.servers.size)
            }
            else -> profile.tunnelName?.trim()?.ifEmpty { null }
        },
        profile.mullvadProvider?.takeIf { profile.vpnBackend == VpnBackend.MULLVAD },
        dedicatedIpLabel.takeIf { profile.vpnBackend == VpnBackend.NORDVPN && !profile.nordVpnDedicatedServer.isNullOrBlank() }
    ).joinToString(" • ")

/** Built-in Tailscale's sign-in ends soon, or has ended, while a profile uses it. */
@Composable
private fun TailscaleSignInBanner(notice: TailscaleSignInNotice, onSignInAgain: () -> Unit) {
    // Stacked like the update banner, so a phone's width doesn't squeeze the text.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(TellyportColors.WarningContainer)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Warning,
                contentDescription = null,
                tint = TellyportColors.Warning,
                modifier = Modifier.size(24.dp)
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = when (notice) {
                        is TailscaleSignInNotice.EndsSoon -> stringResource(R.string.tailscale_banner_ends, formatDay(notice.atEpochMs))
                        TailscaleSignInNotice.Ended -> stringResource(R.string.tailscale_banner_ended)
                    },
                    color = TellyportColors.TextPrimary,
                    fontSize = TellyportTextSize.Body,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(R.string.tailscale_banner_detail),
                    color = TellyportColors.TextSecondary,
                    fontSize = TellyportTextSize.Secondary
                )
            }
        }
        TellyportSecondaryButton(
            text = stringResource(R.string.tailscale_sign_in_again),
            onClick = onSignInAgain
        )
    }
}
