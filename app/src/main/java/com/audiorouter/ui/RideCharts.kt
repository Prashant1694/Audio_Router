package com.audiorouter.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.audiorouter.ui.theme.tabular
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Evenly spaced round numbers from the first at or below [low] to the first at or above [high]:
 * [about] steps, one more or less if that leaves less of the chart empty.
 */
internal fun cleanTicks(low: Float, high: Float, about: Int = 3): List<Float> {
    val span = max(high - low, 1e-3f)
    val power = 10f.pow(floor(log10(span / about)))
    // Quarters only where they're whole numbers: 25, 250.
    val steps = if (power > 9f) listOf(10f, 5f, 2.5f, 2f, 1f) else listOf(10f, 5f, 2f, 1f)
    return steps
        .map { it * power }
        .map { step ->
            val from = floor(low / step + 1e-4f).toInt()
            val to = max(ceil(high / step - 1e-4f).toInt(), from + 1)
            (from..to).map { it * step }
        }
        .minBy { ticks -> abs(ticks.size - 1 - about) * 0.25f + 1 - span / (ticks.last() - ticks.first()) }
}

/** A value to mark on a chart: the top speed, the highest point. */
internal data class ChartMark(val index: Int, val text: String)

/**
 * Something that changes along the way: speed or height, from the start on the left to the end.
 * Slide a finger over it to read it at any place ([picked], 0..1); several charts can share that.
 */
@Composable
internal fun WayChart(
    values: FloatArray,
    lengthM: Double,
    color: Color,
    description: String,
    picked: Float?,
    onPick: (Float) -> Unit,
    modifier: Modifier = Modifier,
    /** The scale starts at 0 (speeds), or just below the lowest value (heights). */
    fromZero: Boolean = true,
    /** At least this much from the bottom to the top of the scale, so a flat way looks flat. */
    leastSpan: Float = 0f,
    mark: ChartMark? = null,
    /** A dashed line across it: its value and its name. */
    reference: Pair<Float, String>? = null,
    height: Dp = 168.dp,
) {
    val colors = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer()
    val small = MaterialTheme.typography.labelSmall.tabular().copy(color = colors.onSurfaceVariant)
    val strong = MaterialTheme.typography.labelMedium.copy(color = colors.onSurface)
    val pick by rememberUpdatedState(onPick)
    val low = if (fromZero) 0f else values.min()
    val high = max(values.max(), low + leastSpan)
    val ticks = remember(low, high) { cleanTicks(low, high) }
    val tickTexts = ticks.map { measurer.measure(it.roundToInt().toString(), small) }
    val density = LocalDensity.current
    val left = with(density) { tickTexts.maxOf { it.size.width }.toDp() } + 8.dp
    val grid = colors.outlineVariant.copy(alpha = 0.55f)
    val axis = colors.outlineVariant
    val surface = colors.surfaceContainerLowest
    val place = { x: Float, width: Float -> ((x - with(density) { left.toPx() }) / (width - with(density) { left.toPx() })).coerceIn(0f, 1f) }
    Canvas(
        modifier
            .fillMaxWidth()
            .height(height)
            .semantics { contentDescription = description }
            .pointerInput(values) { detectTapGestures { pick(place(it.x, size.width.toFloat())) } }
            .pointerInput(values) {
                detectHorizontalDragGestures(onDragStart = { pick(place(it.x, size.width.toFloat())) }) { change, _ ->
                    change.consume()
                    pick(place(change.position.x, size.width.toFloat()))
                }
            },
    ) {
        val from = left.toPx()
        val right = size.width - 1.dp.toPx()
        val top = 22.dp.toPx()
        val bottom = size.height - 20.dp.toPx()
        val scaleLow = ticks.first()
        val scaleHigh = ticks.last()
        fun x(i: Float) = from + (right - from) * i / (values.size - 1).coerceAtLeast(1)
        fun y(v: Float) = bottom - (bottom - top) * (v - scaleLow) / (scaleHigh - scaleLow)

        ticks.forEachIndexed { k, t ->
            val line = y(t)
            drawLine(if (k == 0) axis else grid, Offset(from, line), Offset(right, line), 1.dp.toPx())
            drawText(tickTexts[k], topLeft = Offset(from - 8.dp.toPx() - tickTexts[k].size.width, line - tickTexts[k].size.height / 2f))
        }
        wayScale(lengthM, from, right, bottom + 5.dp.toPx(), measurer, small)

        val line = Path()
        values.forEachIndexed { i, v -> if (i == 0) line.moveTo(x(0f), y(v)) else line.lineTo(x(i.toFloat()), y(v)) }
        val area = Path().apply {
            addPath(line)
            lineTo(x((values.size - 1).toFloat()), bottom)
            lineTo(x(0f), bottom)
            close()
        }
        drawPath(area, Brush.verticalGradient(listOf(color.copy(alpha = 0.20f), color.copy(alpha = 0.04f)), top, bottom))
        drawPath(line, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))

        if (reference != null) {
            val at = y(reference.first)
            drawLine(colors.onSurfaceVariant, Offset(from, at), Offset(right, at), 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())))
            // Its name on a piece of the surface, so the line behind can't cross it out.
            val name = measurer.measure(reference.second, small)
            val pad = 4.dp.toPx()
            val nx = right - name.size.width - pad
            val ny = (at - name.size.height - 3.dp.toPx()).coerceAtLeast(0f)
            drawRoundRect(surface.copy(alpha = 0.82f), Offset(nx - pad, ny), androidx.compose.ui.geometry.Size(name.size.width + 2 * pad, name.size.height.toFloat()), androidx.compose.ui.geometry.CornerRadius(pad))
            drawText(name, topLeft = Offset(nx, ny))
        }
        if (mark != null && picked == null) {
            val at = Offset(x(mark.index.toFloat()), y(values[mark.index]))
            dot(at, color, surface)
            val name = measurer.measure(mark.text, strong)
            val nx = (at.x - name.size.width / 2f).coerceIn(from, right - name.size.width)
            drawText(name, topLeft = Offset(nx, (at.y - name.size.height - 7.dp.toPx()).coerceAtLeast(0f)))
        }
        if (picked != null) {
            val i = (picked * (values.size - 1)).roundToInt().coerceIn(values.indices)
            val at = Offset(x(i.toFloat()), y(values[i]))
            drawLine(colors.onSurface.copy(alpha = 0.55f), Offset(at.x, top - 6.dp.toPx()), Offset(at.x, bottom), 1.dp.toPx())
            dot(at, color, surface)
        }
    }
}

private fun DrawScope.dot(at: Offset, color: Color, ring: Color) {
    drawCircle(ring, 7.dp.toPx(), at)
    drawCircle(color, 5.dp.toPx(), at)
}

/** Kilometres under a chart. */
private fun DrawScope.wayScale(lengthM: Double, from: Float, right: Float, y: Float, measurer: TextMeasurer, style: TextStyle) {
    val km = lengthM / 1000
    val inMetres = km < 1.5
    val whole = if (inMetres) lengthM else km
    val ticks = cleanTicks(0f, whole.toFloat(), 4).filter { it <= whole * 1.0001 }
    var free = -1f
    for ((k, t) in ticks.withIndex()) {
        val number = if (t % 1f == 0f) "${t.roundToInt()}" else "%.1f".format(java.util.Locale.US, t)
        val text = measurer.measure(if (k == ticks.lastIndex) "$number ${if (inMetres) "m" else "km"}" else number, style)
        val x = from + (right - from) * (t / whole).toFloat()
        val at = (x - text.size.width / 2f).coerceIn(from, right - text.size.width)
        if (at < free) continue
        drawText(text, topLeft = Offset(at, y))
        free = at + text.size.width + 8.dp.toPx()
    }
}

/** One bar with its name in front and its value at its end. [note]: a second fact, quietly on the right. */
@Composable
internal fun BarRow(label: String, value: String, part: Float, color: Color, modifier: Modifier = Modifier, labelWidth: Dp = 84.dp, note: String? = null, noteWidth: Dp = 0.dp) {
    Row(
        modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { }
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, modifier = Modifier.width(labelWidth))
        BoxWithConstraints(Modifier.weight(1f)) {
            // The value stands at the bar's end, so the longest bar leaves room for it.
            val most = (maxWidth - 78.dp).coerceAtLeast(20.dp)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    Modifier
                        .width((most * part.coerceIn(0f, 1f)).coerceAtLeast(3.dp))
                        .height(14.dp)
                        .clip(RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp))
                        .background(color),
                )
                Text(value, style = MaterialTheme.typography.labelLarge.tabular(), color = MaterialTheme.colorScheme.onSurface, maxLines = 1, softWrap = false)
            }
        }
        if (noteWidth > 0.dp) {
            Text(note.orEmpty(), style = MaterialTheme.typography.labelMedium.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, modifier = Modifier.width(noteWidth))
        }
    }
}

/** The outline of a ride's way, from its summary: x and y in turns, 0..1000. A ring where it began, a dot where it ended. */
@Composable
internal fun RouteShape(shape: List<Int>, color: Color, ground: Color, modifier: Modifier = Modifier, width: Dp = 3.dp) {
    Canvas(modifier) {
        if (shape.size < 4) return@Canvas
        val pad = width.toPx() * 2.2f
        val side = min(size.width, size.height) - 2 * pad
        val x0 = (size.width - side) / 2
        val y0 = (size.height - side) / 2
        fun at(i: Int) = Offset(x0 + side * shape[i * 2] / 1000f, y0 + side * shape[i * 2 + 1] / 1000f)
        val n = shape.size / 2
        val path = Path().apply {
            moveTo(at(0).x, at(0).y)
            for (i in 1 until n) at(i).let { lineTo(it.x, it.y) }
        }
        drawPath(path, color, style = Stroke(width.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(color, width.toPx() * 1.55f, at(0))
        drawCircle(ground, width.toPx() * 0.85f, at(0))
        drawCircle(ground, width.toPx() * 2.1f, at(n - 1))
        drawCircle(color, width.toPx() * 1.55f, at(n - 1))
    }
}

/** A number and what it is, for the report's grid. */
@Composable
internal fun NumberTile(value: String, unit: String?, label: String, modifier: Modifier = Modifier) {
    Column(modifier.semantics(mergeDescendants = true) { }) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(value, style = MaterialTheme.typography.headlineSmall, maxLines = 1, softWrap = false)
            if (unit != null) {
                Text(
                    unit,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
        }
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}
