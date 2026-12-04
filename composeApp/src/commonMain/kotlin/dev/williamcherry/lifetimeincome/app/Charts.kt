package dev.williamcherry.lifetimeincome.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/** Percentile bands for one year (Monte Carlo). */
data class Band(val p10: Double, val p25: Double, val p50: Double, val p75: Double, val p90: Double)

/** A round axis maximum at or above [max], with four steps. */
private fun niceMax(max: Double): Double {
    if (max <= 0) return 1.0
    val step = max / 4
    val magnitude = 10.0.pow(floor(log10(step)))
    val nice = listOf(1.0, 2.0, 2.5, 5.0, 10.0).first { it * magnitude >= step } * magnitude
    return nice * 4
}

/**
 * Portfolio balance by year: a line for [values] and, when given, shaded percentile [bands]. Tapping or
 * dragging selects a year. Years with no money left are marked from [depletionYear] on.
 */
@Composable
fun BalanceChart(
    years: List<Int>,
    values: List<Double>?,
    bands: List<Band>? = null,
    selectedYear: Int? = null,
    depletionYear: Int? = null,
    onSelect: (Int) -> Unit = {},
    height: Dp = 220.dp,
) {
    if (years.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val line = colors.primary
    val band = colors.primary
    val grid = colors.outlineVariant
    val labelColor = colors.onSurfaceVariant
    val warn = colors.error
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(fontSize = 11.sp, color = labelColor)

    val top = niceMax(maxOf(values?.maxOrNull() ?: 0.0, bands?.maxOfOrNull { it.p90 } ?: 0.0))
    val leftPad = 52f
    val bottomPad = 22f

    fun yearAt(x: Float, width: Float): Int {
        val plot = width - leftPad
        val i = ((x - leftPad) / plot * (years.size - 1)).roundToInt().coerceIn(0, years.size - 1)
        return years[i]
    }

    Canvas(
        Modifier.fillMaxWidth().height(height)
            .pointerInput(years) { detectTapGestures { onSelect(yearAt(it.x, size.width.toFloat())) } }
            .pointerInput(years) {
                detectDragGestures { change, _ -> onSelect(yearAt(change.position.x, size.width.toFloat())) }
            },
    ) {
        val plotW = size.width - leftPad
        val plotH = size.height - bottomPad
        fun x(i: Int) = leftPad + if (years.size == 1) plotW / 2 else plotW * i / (years.size - 1)
        fun y(v: Double) = (plotH - (v.coerceAtLeast(0.0) / top * plotH)).toFloat()

        // Grid and y labels.
        for (step in 0..4) {
            val v = top * step / 4
            val gy = y(v)
            drawLine(grid, Offset(leftPad, gy), Offset(size.width, gy), strokeWidth = 1f)
            val text = measurer.measure(compactMoney(v), labelStyle)
            drawText(text, topLeft = Offset(leftPad - text.size.width - 6f, gy - text.size.height / 2))
        }
        // X labels: about five.
        val every = maxOf(1, ceil(years.size / 5.0).toInt())
        for (i in years.indices step every) {
            val text = measurer.measure(years[i].toString(), labelStyle)
            drawText(text, topLeft = Offset((x(i) - text.size.width / 2).coerceIn(leftPad, size.width - text.size.width), plotH + 4f))
        }

        depletionYear?.let { dy ->
            val i = years.indexOf(dy)
            if (i >= 0) {
                drawLine(warn, Offset(x(i), 0f), Offset(x(i), plotH), strokeWidth = 2f,
                         pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)))
            }
        }

        fun area(lower: (Band) -> Double, upper: (Band) -> Double, alpha: Float) {
            val b = bands ?: return
            val path = Path()
            b.forEachIndexed { i, v -> if (i == 0) path.moveTo(x(i), y(upper(v))) else path.lineTo(x(i), y(upper(v))) }
            for (i in b.indices.reversed()) path.lineTo(x(i), y(lower(b[i])))
            path.close()
            drawPath(path, band.copy(alpha = alpha))
        }
        area({ it.p10 }, { it.p90 }, 0.14f)
        area({ it.p25 }, { it.p75 }, 0.24f)

        fun polyline(points: List<Double>, width: Float, dashed: Boolean = false) {
            val path = Path()
            points.forEachIndexed { i, v -> if (i == 0) path.moveTo(x(i), y(v)) else path.lineTo(x(i), y(v)) }
            drawPath(path, line, style = Stroke(width = width,
                                                pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(10f, 6f)) else null))
        }
        bands?.let { b -> polyline(b.map { it.p50 }, 3f, dashed = values != null) }
        values?.let { polyline(it, 4f) }

        selectedYear?.let { sy ->
            val i = years.indexOf(sy)
            if (i >= 0) {
                drawLine(labelColor, Offset(x(i), 0f), Offset(x(i), plotH), strokeWidth = 1.5f)
                values?.getOrNull(i)?.let { drawCircle(line, 7f, Offset(x(i), y(it))) }
            }
        }
    }
}
