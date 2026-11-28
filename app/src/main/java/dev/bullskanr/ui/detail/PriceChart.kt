package dev.bullskanr.ui.detail

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.bullskanr.data.db.PriceHistoryEntity
import dev.bullskanr.ui.theme.gainColor
import dev.bullskanr.ui.theme.lossColor
import kotlin.math.roundToInt

/** A chart marker: index into the plotted closes, and whether the news was good. */
internal data class ChartMarker(
    val index: Int,
    val positive: Boolean,
)

/**
 * Daily closes as a line with a baseline at the first close, dots where high-impact news landed, and a cursor
 * at [selected]. Touching or dragging reports the closest day through [onSelect] (null when the finger lifts).
 * [reveal] draws the line in from the left (0..1).
 *
 * [selected] and [reveal] are readers used only while drawing, and the line is built once per size and data, so
 * scrubbing and the draw-in redraw the chart without recomposing or rebuilding it.
 */
@Composable
internal fun PriceChart(
    closes: List<PriceHistoryEntity>,
    markers: List<ChartMarker>,
    selected: () -> Int?,
    lineColor: Color,
    onSelect: (Int?) -> Unit,
    description: String,
    modifier: Modifier = Modifier,
    reveal: () -> Float = { 1f },
) {
    val baseline = MaterialTheme.colorScheme.outlineVariant
    val cursor = MaterialTheme.colorScheme.onSurfaceVariant
    val ring = MaterialTheme.colorScheme.surface
    val good = gainColor()
    val bad = lossColor()
    val values = remember(closes) { closes.map { it.close } }
    // The gestures below outlive recompositions (they restart only when the closes change), so they must call the
    // latest callback: after a range switch with identical closes the old one writes to discarded state (UI-02).
    val select by rememberUpdatedState(onSelect)
    if (values.size < 2) return

    // Nearest day, so the latest close is as easy to reach as any other.
    fun indexAt(
        x: Float,
        width: Float,
    ) = ((x / width) * (values.size - 1)).roundToInt().coerceIn(0, values.size - 1)
    Spacer(
        modifier
            .semantics { contentDescription = description }
            // A horizontal drag scrubs through the days; vertical swipes still scroll the page.
            .pointerInput(values) {
                detectHorizontalDragGestures(
                    onDragStart = { select(indexAt(it.x, size.width.toFloat())) },
                    onDragEnd = { select(null) },
                    onDragCancel = { select(null) },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        select(indexAt(change.position.x, size.width.toFloat()))
                    },
                )
            }
            // Touch and hold shows that day; lifting the finger returns to the latest price.
            .pointerInput(values) {
                detectTapGestures(onPress = { at ->
                    select(indexAt(at.x, size.width.toFloat()))
                    try {
                        tryAwaitRelease()
                    } finally {
                        select(null)
                    }
                })
            }.drawWithCache {
                val min = values.min()
                val max = values.max()
                val span = (max - min).takeIf { it > 0 } ?: 1.0
                val pad = 6.dp.toPx() // room for markers at the top and bottom edges
                val h = size.height - 2 * pad

                fun pt(i: Int) = Offset(size.width * i / (values.size - 1), pad + (h * (1 - (values[i] - min) / span)).toFloat())
                val first = pt(0)
                val last = pt(values.size - 1)
                val path =
                    Path().apply {
                        moveTo(first.x, first.y)
                        for (i in 1 until values.size) pt(i).let { lineTo(it.x, it.y) }
                    }
                val line = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                val dots = markers.map { pt(it.index) to it.positive }
                onDrawBehind {
                    val shown = reveal()
                    drawLine(baseline, Offset(0f, first.y), Offset(size.width, first.y), strokeWidth = 1.dp.toPx())
                    clipRect(right = size.width * shown) {
                        drawPath(path, lineColor, style = line)
                        dots.forEach { (at, positive) ->
                            drawCircle(ring, radius = 5.dp.toPx(), center = at)
                            drawCircle(if (positive) good else bad, radius = 3.5.dp.toPx(), center = at)
                        }
                    }
                    val day = selected()
                    if (day != null) {
                        val p = pt(day)
                        drawLine(cursor, Offset(p.x, 0f), Offset(p.x, size.height), strokeWidth = 1.dp.toPx())
                        drawCircle(ring, radius = 6.dp.toPx(), center = p)
                        drawCircle(lineColor, radius = 4.5.dp.toPx(), center = p)
                    } else {
                        drawCircle(lineColor, radius = 3.5.dp.toPx() * shown, center = last, alpha = shown)
                    }
                }
            },
    )
}
