package tv.tellyport.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import tv.tellyport.R
import tv.tellyport.ui.components.TellyportSecondaryButton
import tv.tellyport.ui.theme.TellyportColors
import tv.tellyport.ui.theme.TellyportTextSize
import tv.tellyport.vpn.ActivationProgress
import tv.tellyport.vpn.OpenAnyway

/**
 * A region switch over the launcher that asked for it: the step under way with Cancel, or why the
 * app didn't open. Nothing while there's nothing to wait for, so an app whose region is already on
 * opens as if the launcher had opened it.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalTvMaterial3Api::class)
@Composable
fun SwitchPanel(opening: Opening, progress: ActivationProgress, onCancel: () -> Unit, onOpenTellyport: () -> Unit, onClose: () -> Unit, onOpenAnyway: (OpenAnyway) -> Unit = {}) {
    val failed = opening as? Opening.Failed
    val step = (progress as? ActivationProgress.InProgress)?.takeIf { opening == Opening.Working }
    if (failed == null && step == null) return
    val firstButton = remember { FocusRequester() }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).safeDrawingPadding().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(TellyportColors.Surface)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            step?.stage?.let { ActivationStages(current = it) }
            Text(
                text = failed?.message ?: step?.let { now ->
                    now.secondsLeft?.let { stringResource(R.string.seconds_left, now.message, it) } ?: now.message
                }.orEmpty(),
                color = TellyportColors.TextPrimary,
                fontSize = TellyportTextSize.Body
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (failed == null) {
                    TellyportSecondaryButton(stringResource(R.string.cancel), onCancel, Modifier.focusRequester(firstButton))
                } else {
                    val openAnyway = failed.openAnyway
                    if (openAnyway != null) {
                        TellyportSecondaryButton(stringResource(R.string.open_anyway), { onOpenAnyway(openAnyway) }, Modifier.focusRequester(firstButton))
                    }
                    TellyportSecondaryButton(
                        stringResource(R.string.open_tellyport),
                        onOpenTellyport,
                        if (openAnyway == null) Modifier.focusRequester(firstButton) else Modifier
                    )
                    TellyportSecondaryButton(stringResource(R.string.close), onClose)
                }
            }
        }
    }
    LaunchedEffect(failed == null) {
        // Once the buttons are laid out.
        withFrameNanos { }
        firstButton.requestFocus()
    }
}
