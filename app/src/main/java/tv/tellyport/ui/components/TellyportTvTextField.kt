package tv.tellyport.ui.components

import com.mikelward.androidlog.safe
import tv.tellyport.log.TellyportLog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalTextStyle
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tv.tellyport.ui.theme.TellyportColors


/**
 * D-Pad-first Material 3 outlined text field for Google TV and mobile/tablet.
 *
 * Plain [androidx.compose.material3.OutlinedTextField] offsets its inner focusable text node past `leadingIcon` and can be
 * skipped by Compose's 2D D-Pad focus search when navigating vertically between left-aligned
 * controls, and automatically opens the TV keyboard on focus. This wrapper exposes a full-width
 * focus target while browsing so Up/Down always lands on the field with a visible focus ring
 * without popping up the keyboard, and transfers focus to the inner text field + soft keyboard
 * only when the user presses D-Pad Center/Enter or taps it.
 */
@OptIn(ExperimentalMaterial3Api::class) // DecorationBox and Container, stable in later Material 3.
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
    focusTag: String? = null,
    openKeyboardOnFocus: Boolean = false,
    focusRequester: FocusRequester? = null
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val outerFocusRequester = focusRequester ?: remember { FocusRequester() }
    val innerFocusRequester = remember { FocusRequester() }

    var isEditing by remember { mutableStateOf(false) }
    var isOuterFocused by remember { mutableStateOf(false) }
    var hasReceivedInnerFocus by remember { mutableStateOf(false) }
    var returnFocusToOuter by remember { mutableStateOf(false) }
    var suppressAutoEdit by remember { mutableStateOf(false) }

    val exitEditingToOuter = {
        keyboardController?.hide()
        hasReceivedInnerFocus = false
        suppressAutoEdit = true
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
        val colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = TellyportColors.TextPrimary,
            unfocusedTextColor = TellyportColors.TextPrimary,
            focusedContainerColor = containerColor,
            unfocusedContainerColor = containerColor,
            focusedBorderColor = TellyportColors.FocusRing,
            unfocusedBorderColor = borderColor,
            cursorColor = TellyportColors.Primary
        )
        val interactionSource = remember { MutableInteractionSource() }
        // OutlinedTextField's own layout, but with the outline itself thickened while the field
        // is highlighted, so the focus ring is the outline rather than a second box around it.
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            interactionSource = interactionSource,
            textStyle = LocalTextStyle.current.merge(TextStyle(color = TellyportColors.TextPrimary)),
            cursorBrush = SolidColor(TellyportColors.Primary),
            decorationBox = { innerTextField ->
                OutlinedTextFieldDefaults.DecorationBox(
                    value = value,
                    innerTextField = innerTextField,
                    enabled = true,
                    singleLine = singleLine,
                    visualTransformation = visualTransformation,
                    interactionSource = interactionSource,
                    label = label,
                    placeholder = placeholder,
                    leadingIcon = leadingIcon,
                    colors = colors,
                    container = {
                        OutlinedTextFieldDefaults.Container(
                            enabled = true,
                            isError = false,
                            interactionSource = interactionSource,
                            colors = colors,
                            shape = shape,
                            unfocusedBorderThickness = if (isOuterFocused) {
                                OutlinedTextFieldDefaults.FocusedBorderThickness
                            } else {
                                OutlinedTextFieldDefaults.UnfocusedBorderThickness
                            }
                        )
                    }
                )
            },
            modifier = Modifier
                // Room for the label that sits on the outline, as OutlinedTextField leaves.
                .then(if (label != null) Modifier.padding(top = LabelOverlap) else Modifier)
                .defaultMinSize(
                    minWidth = OutlinedTextFieldDefaults.MinWidth,
                    minHeight = OutlinedTextFieldDefaults.MinHeight
                )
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
                .onFocusChanged { state ->
                    isOuterFocused = state.isFocused
                    if (state.isFocused) {
                        if (openKeyboardOnFocus && !suppressAutoEdit) {
                            isEditing = true
                        }
                    } else {
                        suppressAutoEdit = false
                    }
                }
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

/** Half the label's line height (Material's body-small, 16sp), which overhangs the outline. */
private val LabelOverlap @Composable get() = with(LocalDensity.current) { (16.sp / 2).toDp() }
