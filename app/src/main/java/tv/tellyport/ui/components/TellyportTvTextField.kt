package tv.tellyport.ui.components

import com.mikelward.androidlog.safe
import tv.tellyport.log.TellyportLog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import tv.tellyport.ui.theme.TellyportColors


/**
 * D-Pad-first wrapper around Material 3 [OutlinedTextField] for Google TV and mobile/tablet.
 *
 * Plain [OutlinedTextField] offsets its inner focusable text node past `leadingIcon` and can be
 * skipped by Compose's 2D D-Pad focus search when navigating vertically between left-aligned
 * controls, and automatically opens the TV keyboard on focus. This wrapper exposes a full-width
 * focus target while browsing so Up/Down always lands on the field with a visible focus ring
 * without popping up the keyboard, and transfers focus to the inner text field + soft keyboard
 * only when the user presses D-Pad Center/Enter or taps it.
 */
@Composable
fun TellyportTvTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    shape: RoundedCornerShape = RoundedCornerShape(12.dp),
    containerColor: Color = TellyportColors.Background,
    focusTag: String? = null
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val outerFocusRequester = remember { FocusRequester() }
    val innerFocusRequester = remember { FocusRequester() }

    var isEditing by remember { mutableStateOf(false) }
    var isOuterFocused by remember { mutableStateOf(false) }
    var hasReceivedInnerFocus by remember { mutableStateOf(false) }
    var returnFocusToOuter by remember { mutableStateOf(false) }

    val exitEditingToOuter = {
        keyboardController?.hide()
        hasReceivedInnerFocus = false
        isEditing = false
        returnFocusToOuter = true
    }

    BackHandler(enabled = isEditing) {
        exitEditingToOuter()
    }

    LaunchedEffect(isEditing) {
        if (isEditing) {
            isOuterFocused = false
            hasReceivedInnerFocus = false
            try {
                innerFocusRequester.requestFocus()
            } catch (ex: Exception) {
                TellyportLog.event("textField: Inner text field focus request failed: %s", safe(ex.javaClass.simpleName))
            }
            keyboardController?.show()
        }
    }

    LaunchedEffect(returnFocusToOuter, isEditing) {
        if (returnFocusToOuter && !isEditing) {
            returnFocusToOuter = false
            try {
                outerFocusRequester.requestFocus()
            } catch (ex: Exception) {
                TellyportLog.event("textField: Outer wrapper focus request failed: %s", safe(ex.javaClass.simpleName))
            }
        }
    }

    val borderColor = if (isOuterFocused || isEditing) {
        TellyportColors.FocusRing
    } else {
        TellyportColors.BorderSubtle
    }

    Box(modifier = modifier) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = label,
            placeholder = placeholder,
            leadingIcon = leadingIcon,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            shape = shape,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = TellyportColors.TextPrimary,
                unfocusedTextColor = TellyportColors.TextPrimary,
                focusedContainerColor = containerColor,
                unfocusedContainerColor = containerColor,
                focusedBorderColor = TellyportColors.FocusRing,
                unfocusedBorderColor = borderColor,
                cursorColor = TellyportColors.Primary
            ),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(innerFocusRequester)
                .focusProperties { canFocus = isEditing }
                .onFocusChanged { state ->
                    if (state.isFocused) {
                        hasReceivedInnerFocus = true
                    } else if (hasReceivedInnerFocus) {
                        hasReceivedInnerFocus = false
                        isEditing = false
                    }
                }
                .onPreviewKeyEvent { keyEvent ->
                    if (keyEvent.type != KeyEventType.KeyDown || !isEditing) {
                        return@onPreviewKeyEvent false
                    }
                    when (keyEvent.key) {
                        Key.DirectionUp -> if (singleLine) {
                            keyboardController?.hide()
                            focusManager.moveFocus(FocusDirection.Up)
                            true
                        } else {
                            false
                        }
                        Key.DirectionDown -> if (singleLine) {
                            keyboardController?.hide()
                            focusManager.moveFocus(FocusDirection.Down)
                            true
                        } else {
                            false
                        }
                        Key.Escape -> {
                            exitEditingToOuter()
                            true
                        }
                        else -> false
                    }
                }
        )

        if (!isEditing) {
            val overlayModifier = Modifier
                .matchParentSize()
                .let { base -> if (focusTag != null) base.testTag(focusTag) else base }
                .focusRequester(outerFocusRequester)
                .onFocusChanged { isOuterFocused = it.isFocused }
                .border(
                    width = if (isOuterFocused) 2.dp else 0.dp,
                    color = if (isOuterFocused) TellyportColors.FocusRing else Color.Transparent,
                    shape = shape
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    isEditing = true
                }
            Box(modifier = overlayModifier)
        }
    }
}
