package com.pluone7.rtlsdrtoolkit.modules

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pluone7.rtlsdrtoolkit.dsp.Util
import com.pluone7.rtlsdrtoolkit.ui.GeoPlot
import com.pluone7.rtlsdrtoolkit.ui.GeoPoint
import com.pluone7.rtlsdrtoolkit.ui.LinePlot
import java.io.File
import java.util.Locale
import kotlin.math.pow

/**
 * Power over time at one frequency, with optional GPS tagging.
 * Covers: solar radio bursts, meteor-scatter pings, antenna / field-strength tests, emissions checks on your own
 * devices, hydrogen-line integration, coverage heatmaps and citizen-science CSV export.
 */
class LoggerModule : Module("Logger") {
    override val defaultFreqHz = 1_420_405_000L
    override val defaultRate = 2_400_000
    private val cap = 3600
    private var series = FloatArray(cap) { -120f }
    private var count by mutableIntStateOf(0)
    private var shown by mutableStateOf(FloatArray(0))
    private var integrated by mutableStateOf(FloatArray(0))
    private var events by mutableIntStateOf(0)
    private var current by mutableFloatStateOf(-120f)
    private var halfBins by mutableIntStateOf(8)
    private var gps by mutableStateOf(true)
    private var geo by mutableStateOf(emptyList<Triple<Double, Double, Float>>())

    private val acc = DoubleArray(1024)
    private var accFrames = 0L
    private var sum = 0.0
    private var n = 0
    private var lastPush = 0L
    private var lastEvent = 0L
    private val times = LongArray(cap)
    private val lats = DoubleArray(cap)
    private val lons = DoubleArray(cap)
    private var hostRef: HostApi? = null

    override fun onSelected(host: HostApi) { hostRef = host; host.postStatus("Logger: set the frequency in Settings or use a preset.") }

    override fun onFrame(db: FloatArray) {
        for (i in 0 until 1024) acc[i] += 10.0.pow(db[i] / 10.0)
        accFrames++
        sum += 10.0.pow(Util.bandDb(db, halfBins) / 10.0); n++
        val now = System.currentTimeMillis()
        if (now - lastPush < 500) return
        lastPush = now
        val v = (10 * Math.log10(sum / n + 1e-15)).toFloat(); sum = 0.0; n = 0
        current = v
        val i = count % cap
        series[i] = v; times[i] = now
        val loc = if (gps) hostRef?.location() else null
        lats[i] = loc?.first ?: Double.NaN; lons[i] = loc?.second ?: Double.NaN
        count++
        val len = minOf(count, cap)
        val ordered = FloatArray(len) { series[(if (count > cap) (count + it) else it) % cap] }
        shown = ordered
        integrated = FloatArray(1024) { (10 * Math.log10(acc[it] / accFrames + 1e-15)).toFloat() }
        val recent = ordered.takeLast(60).toFloatArray()
        if (recent.size >= 20 && v > Util.median(recent) + 6f && now - lastEvent > 2000) { events++; lastEvent = now }
        if (gps && loc != null) geo = geo + Triple(loc.first, loc.second, v)
    }

    private fun reset() { acc.fill(0.0); accFrames = 0; count = 0; events = 0; geo = emptyList(); shown = FloatArray(0) }

    private fun save(host: HostApi) {
        val f = File(host.outDir, "log-${host.stamp()}.csv")
        f.bufferedWriter().use { w ->
            w.write("# centre_hz=${host.centerHz} sample_rate=${host.sampleRate} band_bins=${halfBins * 2 + 1} uncalibrated_dBFS\n")
            w.write("time_ms,power_db,lat,lon\n")
            val len = minOf(count, cap)
            for (k in 0 until len) {
                val i = (if (count > cap) (count + k) else k) % cap
                w.write(String.format(Locale.US, "%d,%.2f,%s,%s\n", times[i], series[i],
                    if (lats[i].isNaN()) "" else "%.6f".format(Locale.US, lats[i]), if (lons[i].isNaN()) "" else "%.6f".format(Locale.US, lons[i])))
            }
        }
        host.postStatus("Log saved: ${f.absolutePath}")
    }

    private fun saveKml(host: HostApi) {
        if (geo.isEmpty()) return
        val lo = geo.minOf { it.third }; val hi = geo.maxOf { it.third }.coerceAtLeast(lo + 1f)
        val f = File(host.outDir, "coverage-${host.stamp()}.kml")
        f.bufferedWriter().use { w ->
            w.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?><kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document>\n")
            for (s in 0..4) {
                val g = (s * 255 / 4); val col = "ff%02x%02x%02x".format(0, 255 - g, g) // ABGR: green->red
                w.write("<Style id=\"s$s\"><IconStyle><color>$col</color><scale>0.6</scale></IconStyle></Style>\n")
            }
            for ((la, lo2, v) in geo) {
                val s = (((v - lo) / (hi - lo)) * 4).toInt().coerceIn(0, 4)
                w.write(String.format(Locale.US, "<Placemark><name>%.1f dB</name><styleUrl>#s%d</styleUrl><Point><coordinates>%.6f,%.6f</coordinates></Point></Placemark>\n", v, s, lo2, la))
            }
            w.write("</Document></kml>")
        }
        host.postStatus("KML saved: ${f.absolutePath}")
    }

    @Composable
    override fun Content(host: HostApi) {
        Text("Power logger  now: ${"%.1f".format(current)} dBFS   events: $events", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AssistChip(onClick = { host.configure(1_420_405_000L, 2_400_000); reset() }, label = { Text("H-line 1420.405") })
            AssistChip(onClick = { host.configure(433_920_000L, 2_400_000); reset() }, label = { Text("433.92") })
            AssistChip(onClick = { host.configure(100_000_000L, 2_400_000); reset() }, label = { Text("FM 100") })
            AssistChip(onClick = { host.configure(150_000_000L, 2_400_000); reset() }, label = { Text("150") })
            AssistChip(onClick = { host.configure(1_090_000_000L, 2_400_000); reset() }, label = { Text("1090") })
        }
        Text("Time series (last ${shown.size / 2} s)")
        LinePlot(shown, (shown.minOrNull() ?: -100f) - 2f, (shown.maxOrNull() ?: -50f) + 2f, 130)
        Text("Integrated spectrum (${accFrames} frames) - long averages reveal faint lines such as hydrogen at 1420.405 MHz")
        LinePlot(integrated, (integrated.minOrNull() ?: -100f) - 1f, (integrated.maxOrNull() ?: -50f) + 1f, 130, androidx.compose.ui.graphics.Color(0xFFFFB74D))
        Text("Measurement width: ${halfBins * 2 + 1} bins (about ${"%.0f".format((halfBins * 2 + 1) * host.sampleRate / 1024.0 / 1000)} kHz)")
        Slider(halfBins.toFloat(), { halfBins = it.toInt() }, valueRange = 1f..100f)
        Row { Checkbox(gps, { gps = it; if (it) host.requestLocationPermission() }); Text("Tag with GPS (coverage heatmap)", Modifier.padding(top = 12.dp)) }
        if (geo.isNotEmpty()) {
            val lo = geo.minOf { it.third }; val hi = geo.maxOf { it.third }.coerceAtLeast(lo + 1f)
            Text("Coverage map: blue weak, red strong")
            GeoPlot(geo.map { GeoPoint(it.first, it.second, (it.third - lo) / (hi - lo)) }, 240, true)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { save(host) }, enabled = count > 0) { Text("Save CSV") }
            OutlinedButton(onClick = { saveKml(host) }, enabled = geo.isNotEmpty()) { Text("Save KML") }
            OutlinedButton(onClick = { reset() }) { Text("Reset") }
        }
        Text("Meteor-scatter and solar-burst events are counted when power jumps more than 6 dB above the recent median. Levels are uncalibrated.",
            style = MaterialTheme.typography.bodySmall)
    }
}
