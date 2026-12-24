package tv.tellyport.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * Scope for [TellyportFocusFlowRow], providing [flowRowFocusItem] to attach to each focusable
 * child in visual order (`0 until itemCount`).
 */
interface TellyportFocusFlowRowScope {
    fun Modifier.flowRowFocusItem(index: Int): Modifier
}

/**
 * A [FlowRow] with predictable D-Pad traversal across wrapped rows (both LTR and RTL):
 * - Moving forward (Right in LTR, Left in RTL) from the last item on a row wraps to the first
 *   item on the next row, and stays put on the final item instead of jumping to an unrelated
 *   control far up the screen.
 * - Moving backward (Left in LTR, Right in RTL) from the first item on a wrapped row wraps back
 *   to the last item on the previous row.
 * - Down / Up from any item on a row always lands on the horizontally nearest item of the
 *   adjacent row, even when the next row is shorter than the current row.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TellyportFocusFlowRow(
    itemCount: Int,
    modifier: Modifier = Modifier,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(8.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(8.dp),
    content: @Composable TellyportFocusFlowRowScope.() -> Unit
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val requesters = remember(itemCount) { List(itemCount) { FocusRequester() } }
    // Updated in onGloballyPositioned and read lazily inside focusProperties at key-press time.
    val rects = remember(itemCount) { Array<Rect?>(itemCount) { null } }

    val scope = remember(requesters, rects, isRtl) {
        object : TellyportFocusFlowRowScope {
            override fun Modifier.flowRowFocusItem(index: Int): Modifier {
                if (index !in requesters.indices) return this
                return this
                    .focusRequester(requesters[index])
                    .onGloballyPositioned { coords ->
                        rects[index] = coords.boundsInParent()
                    }
                    .focusProperties {
                        val nav = computeFlowRowNeighbors(index, rects, isRtl = isRtl)
                        nav.right?.let { right = requesters[it] }
                        if (nav.blockRight) right = FocusRequester.Cancel
                        nav.left?.let { left = requesters[it] }
                        if (nav.blockLeft) left = FocusRequester.Cancel
                        nav.down?.let { down = requesters[it] }
                        nav.up?.let { up = requesters[it] }
                    }
            }
        }
    }

    FlowRow(
        modifier = modifier,
        horizontalArrangement = horizontalArrangement,
        verticalArrangement = verticalArrangement
    ) {
        scope.content()
    }
}

internal data class FlowRowNeighbors(
    val left: Int? = null,
    val right: Int? = null,
    val up: Int? = null,
    val down: Int? = null,
    val blockLeft: Boolean = false,
    val blockRight: Boolean = false
)

/**
 * Computes D-Pad neighbors for item [index] from [rects] laid out in reading order, top-to-bottom.
 */
internal fun computeFlowRowNeighbors(
    index: Int,
    rects: Array<Rect?>,
    isRtl: Boolean = false
): FlowRowNeighbors {
    val current = rects.getOrNull(index) ?: return FlowRowNeighbors()
    val rows = mutableListOf<MutableList<Int>>()
    var currentRowBottom = Float.NEGATIVE_INFINITY
    for (i in rects.indices) {
        val r = rects[i] ?: continue
        if (rows.isEmpty() || r.top >= currentRowBottom - 1f) {
            rows += mutableListOf(i)
            currentRowBottom = r.bottom
        } else {
            rows.last() += i
            currentRowBottom = maxOf(currentRowBottom, r.bottom)
        }
    }

    val rowIdx = rows.indexOfFirst { index in it }
    if (rowIdx < 0) return FlowRowNeighbors()
    val row = rows[rowIdx]
    val colIdx = row.indexOf(index)

    val forward = when {
        colIdx + 1 < row.size -> row[colIdx + 1]
        rowIdx + 1 < rows.size -> rows[rowIdx + 1].first()
        else -> null
    }
    val backward = when {
        colIdx > 0 -> row[colIdx - 1]
        rowIdx > 0 -> rows[rowIdx - 1].last()
        else -> null
    }
    val down = if (rowIdx + 1 < rows.size) {
        closestByCenterX(current.center.x, rows[rowIdx + 1], rects)
    } else {
        null
    }
    val up = if (rowIdx > 0) {
        closestByCenterX(current.center.x, rows[rowIdx - 1], rects)
    } else {
        null
    }
    val blockForward = forward == null && rows.size > 1

    return if (isRtl) {
        FlowRowNeighbors(
            left = forward,
            right = backward,
            up = up,
            down = down,
            blockLeft = blockForward
        )
    } else {
        FlowRowNeighbors(
            left = backward,
            right = forward,
            up = up,
            down = down,
            blockRight = blockForward
        )
    }
}

private fun closestByCenterX(targetX: Float, candidates: List<Int>, rects: Array<Rect?>): Int? =
    candidates.minByOrNull { idx ->
        val r = rects[idx] ?: return@minByOrNull Float.MAX_VALUE
        abs(r.center.x - targetX)
    }
