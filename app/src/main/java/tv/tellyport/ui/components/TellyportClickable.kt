package tv.tellyport.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.tv.material3.LocalContentColor

/**
 * Everything Tellyport lets the owner select: a button, chip or row. It answers to a finger, a
 * mouse (with a hover state and hand pointer), a keyboard's Enter or Space, a game controller's A
 * button, a remote's D-Pad center and TalkBack; Compose for TV's own surfaces answer only the last
 * two, which left every button dead on a phone. Focus, from a remote or keyboard, shows a ring and
 * a slight zoom; a touch shows a ripple. Never smaller than 48 dp to a finger.
 */
@Composable
fun TellyportClickableSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape,
    containerColor: Color,
    contentColor: Color,
    focusedContainerColor: Color,
    focusedContentColor: Color,
    border: BorderStroke? = null,
    focusedBorder: BorderStroke? = null,
    focusedScale: Float = 1.04f,
    enabled: Boolean = true,
    role: Role = Role.Button,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable BoxScope.() -> Unit
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val hovered by interactions.collectIsHoveredAsState()
    val pressed by interactions.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = when {
            focused -> focusedScale
            pressed -> 0.98f
            else -> 1f
        },
        label = "clickableScale"
    )
    val highlighted = focused || hovered
    val stroke = if (focused) focusedBorder ?: border else border
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(if (highlighted) focusedContainerColor else containerColor, shape)
            .then(if (stroke != null) Modifier.border(stroke, shape) else Modifier)
            // Enter and D-Pad center are the clickable's own; Space and a controller's A are added.
            .onKeyEvent { event ->
                val extraKey = event.key == Key.Spacebar || event.key == Key.ButtonA
                if (!enabled || !extraKey) return@onKeyEvent false
                if (event.type == KeyEventType.KeyUp) onClick()
                true
            }
            .clickable(
                interactionSource = interactions,
                indication = ripple(),
                enabled = enabled,
                role = role,
                onClick = onClick
            )
            .pointerHoverIcon(PointerIcon.Hand),
        contentAlignment = contentAlignment
    ) {
        CompositionLocalProvider(
            LocalContentColor provides if (highlighted) focusedContentColor else contentColor,
            androidx.compose.material3.LocalContentColor provides if (highlighted) focusedContentColor else contentColor
        ) {
            content()
        }
    }
}
