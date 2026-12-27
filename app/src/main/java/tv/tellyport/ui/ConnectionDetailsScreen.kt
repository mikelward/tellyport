package tv.tellyport.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DoNotDisturbOn
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import tv.tellyport.R
import tv.tellyport.data.IpReputationDetails
import tv.tellyport.data.IpReputationSource
import tv.tellyport.data.IpSignalLevel
import tv.tellyport.data.RegionalProfile
import tv.tellyport.data.VpnExit
import tv.tellyport.data.displayCountryName
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTextSize
import tv.tellyport.vpn.SpeedTestResult
import tv.tellyport.vpn.SpeedTestStage
import tv.tellyport.vpn.SpeedTestState

/**
 * Full breakdown of the current VPN or direct connection: active profile & tunnel, on-demand
 * speed test with HD/4K/8K readiness, IPv4 & IPv6 exit addresses, reputation & streaming check
 * details (from `api.ipapi.is` or the offline lists), and on-device DNS & DNS-leak diagnostics.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConnectionDetailsScreen(
    state: TellyportUiState,
    speedTestState: SpeedTestState = SpeedTestState.Idle,
    onBack: () -> Unit,
    onRecheck: () -> Unit,
    onStartSpeedTest: () -> Unit = {},
    onCancelSpeedTest: () -> Unit = {},
    onDisconnectAll: () -> Unit,
    onTryAnotherServer: (RegionalProfile) -> Unit,
    onRateServer: (String, tv.tellyport.data.ServerRating?, RegionalProfile?) -> Unit = { _, _, _ -> },
    onDismissBanner: () -> Unit,
    nowEpochMs: Long = System.currentTimeMillis()
) {
    val isAnyActive = state.mockLocationStatus.isActive ||
        state.vpnState.isConnected ||
        state.activeSession != null
    val activeProfile = state.activeSession?.let { session ->
        state.profiles.firstOrNull { it.id == session.profileId }
    }
    val activeLabel = activeProfile?.name
        ?: state.mockLocationStatus.activeProfileName
        ?: if (state.vpnState.isConnected) formatVpnPillLabel(state) else null
    val tunnelName = state.activeSession?.tunnelName ?: activeProfile?.tunnelName
    val spareProfile = profileWithSpareServers(state)
        ?.takeUnless { state.activationProgress is tv.tellyport.vpn.ActivationProgress.InProgress }

    val exit = activeExitFor(state)

    SettingsPageFrame(
        title = stringResource(R.string.connection_details_title),
        bannerMessage = state.bannerMessage,
        onBack = onBack,
        onDismissBanner = onDismissBanner,
        onRefresh = onRecheck
    ) {
        // 1. Connection summary card
        FocusableDetailCard(title = stringResource(R.string.connection_details_section_connection)) {
            DetailRow(
                label = stringResource(R.string.connection_details_status),
                value = activeLabel ?: stringResource(R.string.connection_details_no_vpn),
                valueColor = if (isAnyActive) TellyportColors.Success else TellyportColors.TextPrimary
            )
            if (!isAnyActive && !state.wifiName.isNullOrBlank()) {
                DetailRow(
                    label = stringResource(R.string.connection_details_wifi),
                    value = state.wifiName
                )
            }
            if (activeProfile != null) {
                DetailRow(
                    label = stringResource(R.string.connection_details_vpn_type),
                    value = activeProfile.vpnBackend.displayName
                )
            }
            if (!tunnelName.isNullOrBlank()) {
                DetailRow(
                    label = stringResource(R.string.connection_details_server),
                    value = tunnelName
                )
            }
            val mockText = if (state.mockLocationStatus.isActive) {
                state.mockLocationStatus.activeProfileName ?: stringResource(R.string.location_set)
            } else {
                stringResource(R.string.connection_details_mock_location_off)
            }
            DetailRow(
                label = stringResource(R.string.connection_details_mock_location),
                value = mockText
            )
            val turnsOff = if (isAnyActive) turnsOffText(state) else null
            if (turnsOff != null) {
                DetailRow(
                    label = stringResource(R.string.connection_details_auto_disconnect),
                    value = turnsOff
                )
            }
            if (isAnyActive) {
                val ratingKey = activeServerRatingKey(state)
                val currentRating = ratingKey?.let { state.serverRatings[it] }
                FlowRow(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (ratingKey != null) {
                        val isBad = currentRating == tv.tellyport.data.ServerRating.BAD
                        val isGood = currentRating == tv.tellyport.data.ServerRating.GOOD
                        TellyportSecondaryButton(
                            text = stringResource(R.string.server_rating_bad),
                            icon = Icons.Rounded.ThumbDown,
                            containerColor = if (isBad) TellyportColors.DangerContainer else TellyportColors.SurfaceElevated,
                            borderColor = if (isBad) TellyportColors.Danger else TellyportColors.BorderSubtle,
                            contentColor = if (isBad) TellyportColors.Danger else TellyportColors.TextPrimary,
                            onClick = {
                                val next = if (isBad) null else tv.tellyport.data.ServerRating.BAD
                                onRateServer(ratingKey, next, if (next == tv.tellyport.data.ServerRating.BAD) spareProfile else null)
                            }
                        )
                        TellyportSecondaryButton(
                            text = stringResource(R.string.server_rating_good),
                            icon = Icons.Rounded.ThumbUp,
                            containerColor = if (isGood) TellyportColors.SuccessContainer else TellyportColors.SurfaceElevated,
                            borderColor = if (isGood) TellyportColors.Success else TellyportColors.BorderSubtle,
                            contentColor = if (isGood) TellyportColors.Success else TellyportColors.TextPrimary,
                            onClick = {
                                val next = if (isGood) null else tv.tellyport.data.ServerRating.GOOD
                                onRateServer(ratingKey, next, null)
                            }
                        )
                    }
                    if (spareProfile != null) {
                        TellyportSecondaryButton(
                            text = stringResource(R.string.server_rating_next_server),
                            icon = Icons.Rounded.SkipNext,
                            onClick = { onTryAnotherServer(spareProfile) }
                        )
                    }
                    TellyportSecondaryButton(
                        text = stringResource(R.string.stop),
                        icon = Icons.Rounded.Stop,
                        contentColor = TellyportColors.Danger,
                        onClick = onDisconnectAll
                    )
                }
            }
        }

        // 2. On-demand speed test card
        SpeedTestCard(
            state = speedTestState,
            saved = state.savedSpeedTests[speedTestKeyFor(state)],
            nowEpochMs = nowEpochMs,
            onStart = onStartSpeedTest,
            onCancel = onCancelSpeedTest
        )

        // 3. IPv4 & IPv6 card
        FocusableDetailCard(title = stringResource(R.string.connection_details_section_addresses)) {
            if (!state.verifyEgressCountry) {
                Text(
                    text = stringResource(R.string.connection_details_check_off),
                    color = TellyportColors.TextSecondary,
                    fontSize = TellyportTextSize.Secondary
                )
            } else {
                when (state.connectionCheckState) {
                    ConnectionCheckState.CHECKING -> Text(
                        text = stringResource(R.string.connection_details_checking),
                        color = TellyportColors.Primary,
                        fontSize = TellyportTextSize.Secondary,
                        fontWeight = FontWeight.Medium
                    )
                    ConnectionCheckState.FAILED -> Text(
                        text = stringResource(R.string.connection_details_check_failed),
                        color = TellyportColors.Warning,
                        fontSize = TellyportTextSize.Secondary,
                        fontWeight = FontWeight.Medium
                    )
                    ConnectionCheckState.IDLE -> Unit
                }
                if (exit == null || exit.isEmpty) {
                    if (state.connectionCheckState == ConnectionCheckState.IDLE) {
                        Text(
                            text = stringResource(R.string.connection_details_check_pending),
                            color = TellyportColors.TextSecondary,
                            fontSize = TellyportTextSize.Secondary
                        )
                    }
                } else {
                    val (ipv4, ipv4Country, ipv6, ipv6Country) = splitExitAddresses(exit)
                    DetailRow(
                        label = stringResource(R.string.connection_details_ipv4),
                        value = formatIpWithCountry(ipv4, ipv4Country)
                            ?: stringResource(R.string.connection_details_not_detected)
                    )
                    DetailRow(
                        label = stringResource(R.string.connection_details_ipv6),
                        value = formatIpWithCountry(ipv6, ipv6Country)
                            ?: stringResource(R.string.connection_details_not_detected)
                    )
                    if (exit.isInTwoCountries) {
                        Text(
                            text = stringResource(R.string.connection_details_two_countries_warning),
                            color = TellyportColors.Warning,
                            fontSize = TellyportTextSize.Secondary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    val place = listOfNotNull(
                        exit.suburb,
                        exit.city,
                        exit.postcode,
                        exit.countryCode?.let(::displayCountryName)
                    ).distinct().joinToString(", ")
                    if (place.isNotEmpty()) {
                        DetailRow(
                            label = stringResource(R.string.connection_details_location),
                            value = place
                        )
                    }
                    if (!exit.provider.isNullOrBlank()) {
                        DetailRow(
                            label = stringResource(R.string.connection_details_provider),
                            value = exit.provider
                        )
                    }
                    if (exit.asn != null) {
                        DetailRow(
                            label = stringResource(R.string.connection_details_asn),
                            value = "AS${exit.asn}"
                        )
                    }
                }
            }
            if (state.vpnState.isConnected) {
                state.vpnState.interfaceName?.let { iface ->
                    DetailRow(
                        label = stringResource(R.string.connection_details_interface),
                        value = iface
                    )
                }
                if (state.vpnState.ipv4Addresses.isNotEmpty()) {
                    DetailRow(
                        label = stringResource(R.string.connection_details_tunnel_ipv4),
                        value = state.vpnState.ipv4Addresses.joinToString(", ")
                    )
                }
                if (state.vpnState.ipv6Addresses.isNotEmpty()) {
                    DetailRow(
                        label = stringResource(R.string.connection_details_tunnel_ipv6),
                        value = state.vpnState.ipv6Addresses.joinToString(", ")
                    )
                }
            }
        }

        // 3. Reputation & Streaming card
        FocusableDetailCard(title = stringResource(R.string.connection_details_section_reputation)) {
            SignalDetailRow(
                label = stringResource(R.string.status_field_reputation),
                level = exit?.reputation
            )
            SignalDetailRow(
                label = stringResource(R.string.status_field_streaming),
                level = exit?.streaming
            )
            val primaryDetails = exit?.details
            val secondaryDetails = exit?.otherDetails
            val primaryIsV6 = exit?.ip?.contains(':') == true
            val v4Details = if (primaryIsV6) secondaryDetails else primaryDetails
            val v6Details = if (primaryIsV6) primaryDetails else secondaryDetails

            val source = v4Details?.source ?: v6Details?.source
            if (source != null) {
                DetailRow(
                    label = stringResource(R.string.connection_details_source),
                    value = when (source) {
                        IpReputationSource.IPAPI_IS -> stringResource(R.string.connection_details_source_ipapi)
                        IpReputationSource.LOCAL_LISTS -> stringResource(R.string.connection_details_source_local)
                    }
                )
            }
            if (v4Details != null) {
                if (v6Details != null) {
                    SectionSubheader(stringResource(R.string.connection_details_ipv4_breakdown))
                }
                ReputationBreakdownRows(v4Details)
            }
            if (v6Details != null) {
                SectionSubheader(stringResource(R.string.connection_details_ipv6_breakdown))
                ReputationBreakdownRows(v6Details)
            }
        }

        // 4. DNS card
        FocusableDetailCard(title = stringResource(R.string.connection_details_section_dns)) {
            DetailRow(
                label = stringResource(R.string.connection_details_dns_servers),
                value = state.vpnState.dnsServers.joinToString(", ")
                    .ifEmpty { stringResource(R.string.connection_details_dns_none) }
            )
            if (state.vpnState.isConnected && state.vpnState.underlyingDnsServers.isNotEmpty()) {
                DetailRow(
                    label = stringResource(R.string.connection_details_underlying_dns),
                    value = state.vpnState.underlyingDnsServers.joinToString(", ")
                )
            }
            DetailRow(
                label = stringResource(R.string.connection_details_private_dns),
                value = state.vpnState.privateDnsServerName
                    ?: stringResource(R.string.connection_details_private_dns_auto)
            )
            if (state.vpnState.isConnected) {
                val warning = state.vpnState.dnsLeakWarning
                DetailRow(
                    label = stringResource(R.string.connection_details_dns_leak_check),
                    value = warning?.userMessage ?: stringResource(R.string.connection_details_dns_leak_ok),
                    valueColor = if (warning != null) TellyportColors.Warning else TellyportColors.Success
                )
            }
        }
    }
}

/**
 * Wraps [SetupCard] in a D-Pad-focusable container with a visible focus ring so Google TV remote
 * users can scroll down through read-only diagnostic cards using the arrow keys.
 */
@Composable
private fun FocusableDetailCard(
    title: String,
    content: @Composable () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .then(if (focused) Modifier.border(2.dp, TellyportColors.FocusRing, shape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .focusable()
    ) {
        SetupCard(title = title, content = content)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeedTestCard(
    state: SpeedTestState,
    saved: tv.tellyport.data.SavedSpeedTest? = null,
    nowEpochMs: Long = System.currentTimeMillis(),
    onStart: () -> Unit,
    onCancel: () -> Unit
) {
    FocusableDetailCard(title = stringResource(R.string.speed_test_section)) {
        when (state) {
            SpeedTestState.Idle -> {
                if (saved != null) {
                    SpeedTestResultRows(
                        result = saved.toResult(),
                        testedAge = formatSpeedTestAge(saved.testedAtEpochMs, nowEpochMs)
                    )
                    TellyportSecondaryButton(
                        text = stringResource(R.string.speed_test_run_again),
                        icon = Icons.Rounded.Speed,
                        onClick = onStart
                    )
                } else {
                    Text(
                        text = stringResource(R.string.speed_test_hint),
                        color = TellyportColors.TextSecondary,
                        fontSize = TellyportTextSize.Secondary
                    )
                    TellyportSecondaryButton(
                        text = stringResource(R.string.speed_test_run),
                        icon = Icons.Rounded.Speed,
                        onClick = onStart
                    )
                }
            }

            is SpeedTestState.Running -> {
                val p = state.progress
                val stageText = when (p.stage) {
                    SpeedTestStage.LATENCY -> stringResource(R.string.speed_test_stage_latency)
                    SpeedTestStage.DOWNLOAD -> stringResource(R.string.speed_test_stage_download)
                    SpeedTestStage.UPLOAD -> stringResource(R.string.speed_test_stage_upload)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        androidx.compose.material3.CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = TellyportColors.Primary,
                            strokeWidth = 2.dp
                        )
                        Text(
                            text = stageText,
                            color = TellyportColors.Primary,
                            fontSize = TellyportTextSize.Secondary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    p.estimatedRemainingSeconds?.let { seconds ->
                        Text(
                            text = stringResource(R.string.speed_test_eta_seconds, seconds),
                            color = TellyportColors.TextSecondary,
                            fontSize = TellyportTextSize.Label
                        )
                    }
                }
                SpeedTestSegmentedProgressBar(
                    stage = p.stage,
                    phaseProgress = p.phaseProgress
                )
                p.downloadMbps?.let {
                    DetailRow(
                        label = stringResource(R.string.speed_test_download),
                        value = stringResource(R.string.speed_test_mbps, it)
                    )
                }
                p.uploadMbps?.let {
                    DetailRow(
                        label = stringResource(R.string.speed_test_upload),
                        value = stringResource(R.string.speed_test_mbps, it)
                    )
                }
                p.latencyMs?.let {
                    DetailRow(
                        label = stringResource(R.string.speed_test_ping),
                        value = stringResource(R.string.speed_test_ms, it)
                    )
                }
                p.jitterMs?.let {
                    DetailRow(
                        label = stringResource(R.string.speed_test_jitter),
                        value = stringResource(R.string.speed_test_ms, it)
                    )
                }
                TellyportSecondaryButton(
                    text = stringResource(R.string.speed_test_stop),
                    icon = Icons.Rounded.Stop,
                    contentColor = TellyportColors.Danger,
                    onClick = onCancel
                )
            }

            is SpeedTestState.Done -> {
                SpeedTestResultRows(
                    result = state.result,
                    testedAge = saved?.let { formatSpeedTestAge(it.testedAtEpochMs, nowEpochMs) }
                )
                TellyportSecondaryButton(
                    text = stringResource(R.string.speed_test_run_again),
                    icon = Icons.Rounded.Speed,
                    onClick = onStart
                )
            }

            is SpeedTestState.Failed -> {
                Text(
                    text = state.message,
                    color = TellyportColors.Warning,
                    fontSize = TellyportTextSize.Secondary,
                    fontWeight = FontWeight.Medium
                )
                if (saved != null) {
                    SpeedTestResultRows(
                        result = saved.toResult(),
                        testedAge = formatSpeedTestAge(saved.testedAtEpochMs, nowEpochMs)
                    )
                }
                TellyportSecondaryButton(
                    text = stringResource(R.string.speed_test_run_again),
                    icon = Icons.Rounded.Speed,
                    onClick = onStart
                )
            }
        }
    }
}

@Composable
private fun SpeedTestSegmentedProgressBar(
    stage: SpeedTestStage,
    phaseProgress: Float
) {
    val stages = listOf(
        SpeedTestStage.LATENCY to stringResource(R.string.speed_test_ping),
        SpeedTestStage.DOWNLOAD to stringResource(R.string.speed_test_download),
        SpeedTestStage.UPLOAD to stringResource(R.string.speed_test_upload)
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        stages.forEach { (segmentStage, label) ->
            val targetFraction = when {
                segmentStage.ordinal < stage.ordinal -> 1f
                segmentStage == stage -> phaseProgress.coerceIn(0.05f, 1f)
                else -> 0f
            }
            val animatedFraction by animateFloatAsState(
                targetValue = targetFraction,
                animationSpec = tween(durationMillis = 220),
                label = "speedTestSegment_${segmentStage.name}"
            )
            val fillColor = when {
                segmentStage.ordinal < stage.ordinal -> TellyportColors.Success
                segmentStage == stage -> TellyportColors.Primary
                else -> Color.Transparent
            }
            val labelColor = when {
                segmentStage == stage -> TellyportColors.Primary
                segmentStage.ordinal < stage.ordinal -> TellyportColors.Success
                else -> TellyportColors.TextMuted
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(CircleShape)
                        .background(TellyportColors.BorderSubtle)
                ) {
                    if (animatedFraction > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(animatedFraction)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .background(fillColor)
                        )
                    }
                }
                Text(
                    text = label,
                    color = labelColor,
                    fontSize = TellyportTextSize.Label,
                    fontWeight = if (segmentStage == stage) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SpeedTestResultRows(
    result: SpeedTestResult,
    testedAge: String?
) {
    DetailRow(
        label = stringResource(R.string.speed_test_download),
        value = stringResource(R.string.speed_test_mbps, result.downloadMbps)
    )
    DetailRow(
        label = stringResource(R.string.speed_test_upload),
        value = result.uploadMbps?.let { stringResource(R.string.speed_test_mbps, it) }
            ?: stringResource(R.string.speed_test_unavailable)
    )
    DetailRow(
        label = stringResource(R.string.speed_test_ping),
        value = stringResource(R.string.speed_test_ms, result.latencyMs)
    )
    DetailRow(
        label = stringResource(R.string.speed_test_jitter),
        value = stringResource(R.string.speed_test_ms, result.jitterMs)
    )
    StreamingResolutionRow(result = result)
    if (testedAge != null) {
        DetailRow(
            label = stringResource(R.string.speed_test_tested),
            value = testedAge
        )
    }
}

@Composable
private fun formatSpeedTestAge(testedAtEpochMs: Long, nowEpochMs: Long): String {
    val ageMs = (nowEpochMs - testedAtEpochMs).coerceAtLeast(0L)
    val minutes = ageMs / 60_000L
    val hours = minutes / 60L
    val days = hours / 24L
    return when {
        minutes < 1L -> stringResource(R.string.speed_test_age_just_now)
        hours < 1L -> stringResource(R.string.speed_test_age_minutes, minutes)
        days < 1L -> stringResource(R.string.speed_test_age_hours, hours)
        else -> stringResource(R.string.speed_test_age_days, days)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StreamingResolutionRow(result: SpeedTestResult) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.speed_test_streaming_quality),
            color = TellyportColors.TextSecondary,
            fontSize = TellyportTextSize.Secondary,
            modifier = Modifier.padding(end = 16.dp)
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ResolutionBadge(label = stringResource(R.string.speed_test_hd), supported = result.supportsHd)
            ResolutionBadge(label = stringResource(R.string.speed_test_4k), supported = result.supports4k)
            ResolutionBadge(label = stringResource(R.string.speed_test_8k), supported = result.supports8k)
        }
    }
}

@Composable
private fun ResolutionBadge(
    label: String,
    supported: Boolean
) {
    val icon = if (supported) Icons.Rounded.CheckCircle else Icons.Rounded.Cancel
    val tint = if (supported) TellyportColors.Success else TellyportColors.TextMuted
    val description = stringResource(
        if (supported) R.string.speed_test_supported else R.string.speed_test_not_supported
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = "$label: $description",
            tint = tint,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = label,
            color = if (supported) TellyportColors.Success else TellyportColors.TextSecondary,
            fontSize = TellyportTextSize.Secondary,
            fontWeight = FontWeight.Medium
        )
    }
}

private data class SplitExitAddresses(
    val ipv4: String?,
    val ipv4Country: String?,
    val ipv6: String?,
    val ipv6Country: String?
)

private fun splitExitAddresses(exit: VpnExit): SplitExitAddresses {
    val first = exit.ip
    val second = exit.otherIp
    return when {
        first != null && ':' in first -> SplitExitAddresses(
            ipv4 = second,
            ipv4Country = exit.otherCountryCode,
            ipv6 = first,
            ipv6Country = exit.countryCode
        )
        else -> SplitExitAddresses(
            ipv4 = first,
            ipv4Country = exit.countryCode,
            ipv6 = second,
            ipv6Country = exit.otherCountryCode
        )
    }
}

private fun formatIpWithCountry(ip: String?, countryCode: String?): String? {
    if (ip.isNullOrBlank()) return null
    val country = countryCode?.let(::displayCountryName)
    return if (country != null) "$ip ($country)" else ip
}

@Composable
private fun SectionSubheader(title: String) {
    Text(
        text = title,
        color = TellyportColors.TextSecondary,
        fontSize = TellyportTextSize.Secondary,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 6.dp)
    )
}

@Composable
private fun DetailRow(
    label: String,
    value: String,
    valueColor: Color = TellyportColors.TextPrimary
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            color = TellyportColors.TextSecondary,
            fontSize = TellyportTextSize.Secondary,
            modifier = Modifier.padding(end = 16.dp)
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = TellyportTextSize.Secondary,
            fontWeight = FontWeight.Medium,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SignalDetailRow(
    label: String,
    level: IpSignalLevel?
) {
    val (icon, tint, textRes) = when (level) {
        IpSignalLevel.GREEN -> Triple(Icons.Rounded.CheckCircle, TellyportColors.Success, R.string.ip_signal_good)
        IpSignalLevel.YELLOW -> Triple(Icons.Rounded.Warning, TellyportColors.Warning, R.string.ip_signal_fair)
        IpSignalLevel.RED -> Triple(Icons.Rounded.DoNotDisturbOn, TellyportColors.Danger, R.string.ip_signal_poor)
        null -> Triple(null, TellyportColors.TextMuted, R.string.connection_details_unknown)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = TellyportColors.TextSecondary,
            fontSize = TellyportTextSize.Secondary,
            modifier = Modifier.padding(end = 16.dp)
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(16.dp)
                )
            }
            Text(
                text = stringResource(textRes),
                color = tint,
                fontSize = TellyportTextSize.Secondary,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun ReputationBreakdownRows(details: IpReputationDetails) {
    when (details.source) {
        IpReputationSource.IPAPI_IS -> {
            details.isVpn?.let { isVpn ->
                val value = when {
                    isVpn && !details.vpnService.isNullOrBlank() ->
                        "${stringResource(R.string.connection_details_yes)} (${details.vpnService})"
                    isVpn -> stringResource(R.string.connection_details_yes)
                    else -> stringResource(R.string.connection_details_no)
                }
                DetailRow(
                    label = stringResource(R.string.connection_details_flag_vpn),
                    value = value,
                    valueColor = if (isVpn) TellyportColors.Danger else TellyportColors.Success
                )
            }
            details.isProxy?.let { isProxy ->
                DetailRow(
                    label = stringResource(R.string.connection_details_flag_proxy),
                    value = stringResource(if (isProxy) R.string.connection_details_yes else R.string.connection_details_no),
                    valueColor = if (isProxy) TellyportColors.Danger else TellyportColors.Success
                )
            }
            details.isTor?.let { isTor ->
                DetailRow(
                    label = stringResource(R.string.connection_details_flag_tor),
                    value = stringResource(if (isTor) R.string.connection_details_yes else R.string.connection_details_no),
                    valueColor = if (isTor) TellyportColors.Danger else TellyportColors.Success
                )
            }
            details.isDatacenter?.let { isDc ->
                DetailRow(
                    label = stringResource(R.string.connection_details_flag_datacenter),
                    value = stringResource(if (isDc) R.string.connection_details_yes else R.string.connection_details_no),
                    valueColor = if (isDc) TellyportColors.Warning else TellyportColors.Success
                )
            }
            details.isAbuser?.let { isAbuser ->
                DetailRow(
                    label = stringResource(R.string.connection_details_flag_abuser),
                    value = stringResource(if (isAbuser) R.string.connection_details_yes else R.string.connection_details_no),
                    valueColor = if (isAbuser) TellyportColors.Danger else TellyportColors.Success
                )
            }
            details.isMobile?.let { isMobile ->
                DetailRow(
                    label = stringResource(R.string.connection_details_flag_mobile),
                    value = stringResource(if (isMobile) R.string.connection_details_yes else R.string.connection_details_no)
                )
            }
            if (!details.companyName.isNullOrBlank()) {
                val orgText = if (!details.companyType.isNullOrBlank()) {
                    "${details.companyName} (${details.companyType})"
                } else {
                    details.companyName
                }
                DetailRow(
                    label = stringResource(R.string.connection_details_company),
                    value = orgText
                )
            }
            if (!details.abuserScore.isNullOrBlank()) {
                DetailRow(
                    label = stringResource(R.string.connection_details_abuser_score),
                    value = details.abuserScore
                )
            }
        }
        IpReputationSource.LOCAL_LISTS, null -> {
            details.ipsumLevel?.let { level ->
                val text = if (level == 0) {
                    stringResource(R.string.connection_details_ipsum_none)
                } else {
                    stringResource(R.string.connection_details_ipsum_level, level)
                }
                val color = when {
                    level >= 3 -> TellyportColors.Danger
                    level == 2 -> TellyportColors.Warning
                    else -> TellyportColors.Success
                }
                DetailRow(
                    label = stringResource(R.string.connection_details_ipsum_list),
                    value = text,
                    valueColor = color
                )
            }
            details.localListMatch?.let { match ->
                val (textRes, color) = when (match) {
                    "vpn" -> R.string.connection_details_x4bnet_vpn to TellyportColors.Danger
                    "datacenter" -> R.string.connection_details_x4bnet_datacenter to TellyportColors.Warning
                    else -> R.string.connection_details_x4bnet_none to TellyportColors.Success
                }
                DetailRow(
                    label = stringResource(R.string.connection_details_x4bnet_list),
                    value = stringResource(textRes),
                    valueColor = color
                )
            }
            details.isHomeNetwork?.let { isHome ->
                DetailRow(
                    label = stringResource(R.string.connection_details_home_network),
                    value = stringResource(
                        if (isHome) R.string.connection_details_home_network_yes
                        else R.string.connection_details_home_network_no
                    ),
                    valueColor = if (isHome) TellyportColors.Success else TellyportColors.Warning
                )
            }
        }
    }
}
