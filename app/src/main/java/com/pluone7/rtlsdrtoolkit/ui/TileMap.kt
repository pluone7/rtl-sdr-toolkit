package com.pluone7.rtlsdrtoolkit.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

data class MapMarker(val lat: Double, val lon: Double, val headingDeg: Double?, val label: String, val trail: List<Pair<Double, Double>> = emptyList())

/** OpenStreetMap tile cache: memory plus app cache folder. Needs internet; without it the map shows a plain grid. */
object Tiles {
    private val mem = object : LinkedHashMap<String, Bitmap>(64, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Bitmap>) = size > 96 }
    private val pending = HashSet<String>()
    private val pool = Executors.newFixedThreadPool(3)
    var dir: File? = null
    var tick by mutableIntStateOf(0)
    var failed by mutableStateOf(false)

    @Synchronized fun get(z: Int, x: Int, y: Int): Bitmap? {
        val key = "$z/$x/$y"
        mem[key]?.let { return it }
        if (pending.add(key)) pool.execute { load(z, x, y, key) }
        return null
    }

    private fun load(z: Int, x: Int, y: Int, key: String) {
        try {
            val f = dir?.let { File(it, "tiles/$z-$x-$y.png") }
            var bmp: Bitmap? = f?.takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
            if (bmp == null) {
                val c = URL("https://tile.openstreetmap.org/$z/$x/$y.png").openConnection() as HttpURLConnection
                c.setRequestProperty("User-Agent", "RtlSdrToolkit/1.0 (personal ADS-B viewer)")
                c.connectTimeout = 8000; c.readTimeout = 8000
                val data = c.inputStream.use { it.readBytes() }
                bmp = BitmapFactory.decodeByteArray(data, 0, data.size)
                if (bmp != null && f != null) { f.parentFile?.mkdirs(); f.writeBytes(data) }
            }
            if (bmp != null) synchronized(this) { mem[key] = bmp; failed = false }
        } catch (e: Exception) { failed = true }
        synchronized(this) { pending.remove(key) }
        tick++
    }
}

private fun worldX(lon: Double, z: Int) = (lon + 180.0) / 360.0 * 256.0 * (1 shl z)
private fun worldY(lat: Double, z: Int): Double {
    val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
    return (1.0 - Math.log(Math.tan(r) + 1.0 / Math.cos(r)) / Math.PI) / 2.0 * 256.0 * (1 shl z)
}

/** Best zoom (3..12) so that all points fit in roughly a 600x450 px view. */
fun fitZoom(points: List<Pair<Double, Double>>): Int {
    if (points.size < 2) return 9
    for (z in 12 downTo 3) {
        val xs = points.map { worldX(it.second, z) }; val ys = points.map { worldY(it.first, z) }
        if (xs.max() - xs.min() < 520 && ys.max() - ys.min() < 380) return z
    }
    return 3
}

@Composable
fun TileMap(centerLat: Double, centerLon: Double, zoom: Int, markers: List<MapMarker>, me: Pair<Double, Double>?, heightDp: Int = 320) {
    Tiles.tick
    Canvas(Modifier.fillMaxWidth().height(heightDp.dp)) {
        drawRect(Color(0xFF2B2F36))
        val w = size.width; val h = size.height
        val cx = worldX(centerLon, zoom); val cy = worldY(centerLat, zoom)
        val x0 = Math.floor((cx - w / 2) / 256).toInt(); val x1 = Math.floor((cx + w / 2) / 256).toInt()
        val y0 = Math.floor((cy - h / 2) / 256).toInt(); val y1 = Math.floor((cy + h / 2) / 256).toInt()
        val n = 1 shl zoom
        for (tx in x0..x1) for (ty in y0..y1) {
            if (ty < 0 || ty >= n) continue
            val bmp = Tiles.get(zoom, ((tx % n) + n) % n, ty)
            val ox = (tx * 256 - cx + w / 2).toFloat(); val oy = (ty * 256 - cy + h / 2).toFloat()
            if (bmp != null) drawImage(bmp.asImageBitmap(), dstOffset = IntOffset(ox.toInt(), oy.toInt()), dstSize = IntSize(256, 256))
            else drawRect(Color(0x22FFFFFF), Offset(ox, oy), androidx.compose.ui.geometry.Size(255f, 255f), style = Stroke(1f))
        }
        fun px(lat: Double, lon: Double) = Offset((worldX(lon, zoom) - cx + w / 2).toFloat(), (worldY(lat, zoom) - cy + h / 2).toFloat())
        val paint = Paint().apply { color = android.graphics.Color.BLACK; textSize = 26f; isAntiAlias = true; setShadowLayer(4f, 0f, 0f, android.graphics.Color.WHITE) }
        for (m in markers) {
            if (m.trail.size > 1) {
                val path = Path(); val s = px(m.trail[0].first, m.trail[0].second); path.moveTo(s.x, s.y)
                for (p in m.trail.drop(1)) { val o = px(p.first, p.second); path.lineTo(o.x, o.y) }
                drawPath(path, Color(0xAAD32F2F), style = Stroke(3f))
            }
            val p = px(m.lat, m.lon)
            if (p.x < -40 || p.y < -40 || p.x > w + 40 || p.y > h + 40) continue
            rotate(((m.headingDeg ?: 0.0)).toFloat(), p) {
                val t = Path(); t.moveTo(p.x, p.y - 16f); t.lineTo(p.x + 10f, p.y + 12f); t.lineTo(p.x, p.y + 6f); t.lineTo(p.x - 10f, p.y + 12f); t.close()
                drawPath(t, Color(0xFFE53935)); drawPath(t, Color.White, style = Stroke(2f))
            }
            drawContext.canvas.nativeCanvas.drawText(m.label, p.x + 14f, p.y - 8f, paint)
        }
        me?.let { val p = px(it.first, it.second); drawCircle(Color(0xFF1E88E5), 9f, p); drawCircle(Color.White, 9f, p, style = Stroke(3f)) }
        val attr = Paint().apply { color = android.graphics.Color.DKGRAY; textSize = 20f }
        drawContext.canvas.nativeCanvas.drawText("© OpenStreetMap contributors", 6f, h - 8f, attr)
    }
}
