package com.pluone7.rtlsdrtoolkit.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

@Composable
fun LinePlot(values: FloatArray, lo: Float, hi: Float, heightDp: Int = 140, color: Color = Color(0xFF4FC3F7)) {
    Canvas(Modifier.fillMaxWidth().height(heightDp.dp)) {
        for (g in 1..3) {
            val y = size.height * g / 4f
            drawLine(Color(0x33FFFFFF), Offset(0f, y), Offset(size.width, y))
        }
        if (values.isEmpty()) return@Canvas
        val path = Path()
        val w = size.width.toInt().coerceAtLeast(1)
        for (x in 0 until w) {
            val v = values[(x.toLong() * values.size / w).toInt().coerceAtMost(values.size - 1)]
            val y = size.height * (1f - ((v - lo) / (hi - lo)).coerceIn(0f, 1f))
            if (x == 0) path.moveTo(0f, y) else path.lineTo(x.toFloat(), y)
        }
        drawPath(path, color, style = Stroke(2f))
    }
}

data class GeoPoint(val lat: Double, val lon: Double, val value: Float = 0f, val headingDeg: Double? = null)

/** North-up scatter of lat/lon points scaled to fit. [value] 0..1 picks a blue-to-red colour. */
@Composable
fun GeoPlot(points: List<GeoPoint>, heightDp: Int = 240, colorByValue: Boolean = false) {
    Canvas(Modifier.fillMaxWidth().height(heightDp.dp)) {
        val cx = size.width / 2; val cy = size.height / 2
        drawCircle(Color(0x33FFFFFF), size.minDimension / 2 - 4f, Offset(cx, cy), style = Stroke(1f))
        drawCircle(Color(0x33FFFFFF), size.minDimension / 4, Offset(cx, cy), style = Stroke(1f))
        if (points.isEmpty()) return@Canvas
        val lat0 = points.map { it.lat }.average(); val lon0 = points.map { it.lon }.average()
        val kx = cos(Math.toRadians(lat0))
        val maxR = points.maxOf { hypot((it.lon - lon0) * kx, it.lat - lat0) }.coerceAtLeast(0.0005)
        val scale = (size.minDimension / 2 - 12f) / maxR.toFloat()
        for (p in points) {
            val x = cx + ((p.lon - lon0) * kx * scale).toFloat()
            val y = cy - ((p.lat - lat0) * scale).toFloat()
            val col = if (colorByValue) Color.hsv((1f - p.value.coerceIn(0f, 1f)) * 240f, 1f, 1f) else Color(0xFFFFB74D)
            drawCircle(col, 6f, Offset(x, y))
            p.headingDeg?.let { h ->
                val r = Math.toRadians(h)
                drawLine(col, Offset(x, y), Offset(x + (sin(r) * 16).toFloat(), y - (cos(r) * 16).toFloat()), 2f)
            }
        }
    }
}

/** Polar plot: 36 buckets of 10 degrees, north at top. */
@Composable
fun PolarPlot(buckets: FloatArray, lo: Float, hi: Float, heightDp: Int = 240) {
    Canvas(Modifier.fillMaxWidth().height(heightDp.dp)) {
        val cx = size.width / 2; val cy = size.height / 2
        val r0 = size.minDimension / 2 - 8f
        drawCircle(Color(0x33FFFFFF), r0, Offset(cx, cy), style = Stroke(1f))
        drawCircle(Color(0x33FFFFFF), r0 / 2, Offset(cx, cy), style = Stroke(1f))
        for (b in buckets.indices) {
            val v = buckets[b]
            if (v <= -900f) continue
            val a = Math.toRadians(b * 10.0 + 5.0)
            val r = r0 * ((v - lo) / (hi - lo)).coerceIn(0.02f, 1f)
            drawLine(Color(0xFF81C784), Offset(cx, cy), Offset(cx + (sin(a) * r).toFloat(), cy - (cos(a) * r).toFloat()), 8f)
        }
    }
}
