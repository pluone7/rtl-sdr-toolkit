package com.pluone7.rtlsdrtoolkit.modules

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pluone7.rtlsdrtoolkit.dsp.*
import com.pluone7.rtlsdrtoolkit.ui.GeoPlot
import com.pluone7.rtlsdrtoolkit.ui.GeoPoint

/** Weather-balloon tracker for Vaisala RS41, Graw DFM and Meteomodem M10 sondes (400-406 MHz). RS92 is not decoded. */
class SondeModule : Module("Radiosonde") {
    override val defaultFreqHz = 403_000_000L
    override val defaultRate = 1_200_000
    private var freq by mutableStateOf("403.000")
    private var track by mutableStateOf(emptyList<SondeFix>())
    private var syncs by mutableIntStateOf(0)
    private var rsInfo by mutableStateOf("")
    private var level by mutableFloatStateOf(-100f)
    @Volatile private var rx: Receiver? = null
    private var type by mutableStateOf("Auto")
    private var info by mutableStateOf("")
    private var dec: SondeDecoder? = null
    private var hostRef: HostApi? = null
    private val lock = AutoLock()

    private fun tune() {
        val h = hostRef ?: return
        val f = (freq.toDoubleOrNull() ?: return) * 1e6
        h.configure((f - 100_000).toLong(), 1_200_000)
        val sink = { fix: SondeFix -> track = (track + fix).takeLast(2000) }
        val d: SondeDecoder = when (type) {
            "DFM" -> DfmDecoder(sink)
            "M10" -> M10Decoder(sink)
            "RS92" -> Rs92Decoder()
            "Auto" -> AutoSondeDecoder(sink, Rs41Adapter(sink))
            else -> Rs41Adapter(sink)
        }
        dec = d
        rx = Receiver(Demod.DATA, 1_200_000, -100_000.0) { a, n -> for (i in 0 until n) d.push(a[i]) }
    }
    override fun onSelected(host: HostApi) { hostRef = host; tune(); host.postStatus("Radiosonde: find the sonde frequency with the Scanner on 400-406 MHz (peaks 10 kHz wide), then tune here.") }
    override fun onStart(host: HostApi) { hostRef = host; tune() }
    override fun onStop() { rx = null }
    override fun onTapFreq(hz: Long, host: HostApi): Boolean { freq = "%.3f".format(Math.round(hz / 5_000.0) * 0.005); tune(); return true }
    override fun onIq(buf: ByteArray, len: Int) { if (lock.active) { lock.feed(buf, len); return }; rx?.let { it.process(buf, len); level = it.rfDb.toFloat(); syncs = dec?.syncs ?: 0; info = dec?.info ?: ""; rsInfo = dec?.let { if (it !is Rs41Adapter) it.note else if (it.rsCalibrated) "Reed-Solomon active, ${it.rsFixed} bytes repaired" else "Reed-Solomon waiting for a clean frame to calibrate" } ?: "" } }

    @Composable
    override fun Content(host: HostApi) {
        Text("$type radiosonde: ${track.size} positions, $syncs frame syncs", style = MaterialTheme.typography.titleMedium)
        AutoLockRow(host, lock, "400-406") { l -> l.firstOrNull()?.let { freq = "%.3f".format(it) }; tune() }
        FreqSlider(freq, 400.0, 406.0, 0.005, { freq = "%.3f".format(it.toDouble()) }, { tune() })
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (ty in listOf("Auto", "RS41", "DFM", "M10", "RS92")) FilterChip(type == ty, { type = ty; tune() }, { Text(ty) })
        }
        Text(Info.sonde(type), style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(freq, { freq = it }, label = { Text("MHz (400-406)") }, singleLine = true, modifier = Modifier.weight(1f))
            Button(onClick = { tune() }) { Text("Tune") }
        }
        Text("Signal ${"%.0f".format(level)} dBFS", style = MaterialTheme.typography.bodySmall)
        track.lastOrNull()?.let {
            Text("${it.serial.ifEmpty { "?" }}  frame ${it.frame}\n%.5f, %.5f   alt %.0f m   ground speed %.1f m/s   %d sats".format(it.lat, it.lon, it.altM, it.speedMs, it.sats),
                style = MaterialTheme.typography.titleSmall)
        }
        if (info.isNotEmpty()) Text(info, style = MaterialTheme.typography.titleSmall)
        recovery(host)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        GeoPlot(track.takeLast(300).map { GeoPoint(it.lat, it.lon) })
        Text("$rsInfo. Reed-Solomon parameters self-calibrate on a clean frame; untested against a real sonde.",
            style = MaterialTheme.typography.bodySmall)
    }

    /** Ascent/descent rate, predicted landing and distance/bearing from the phone, from the recent track. */
    private fun recovery(host: HostApi): String? {
        val pts = track.takeLast(40)
        if (pts.size < 6) return null
        val a = pts[0]; val b = pts.last()
        val dt = (b.time - a.time) / 1000.0
        if (dt < 5) return null
        val vz = (b.altM - a.altM) / dt
        val dLat = (b.lat - a.lat) / dt; val dLon = (b.lon - a.lon) / dt
        val sb = StringBuilder("Vertical %.1f m/s, altitude %.0f m".format(vz, b.altM))
        var lat = b.lat; var lon = b.lon
        if (vz < -2.0) {
            val ground = 0.0
            val t = (b.altM - ground) / -vz // crude constant-rate descent; real descent is faster at altitude
            lat += dLat * t; lon += dLon * t
            sb.append("\nEstimated landing %.4f, %.4f in about %.0f min (rough)".format(lat, lon, t / 60))
        } else if (vz > 1.0) sb.append("\nAscending; landing estimate appears after burst")
        host.location()?.let { (mLat, mLon) ->
            val r = 6371000.0
            val p1 = Math.toRadians(mLat); val p2 = Math.toRadians(lat)
            val dl = Math.toRadians(lon - mLon)
            val x = Math.sin(dl) * Math.cos(p2); val y = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl)
            val brg = (Math.toDegrees(Math.atan2(x, y)) + 360) % 360
            val dist = r * Math.acos((Math.sin(p1) * Math.sin(p2) + Math.cos(p1) * Math.cos(p2) * Math.cos(dl)).coerceIn(-1.0, 1.0))
            sb.append("\nFrom you: %.1f km, bearing %.0f deg".format(dist / 1000, brg))
        }
        return sb.toString()
    }
}

/** Adapts the RS41 decoder to the common interface. */
class Rs41Adapter(onFix: (SondeFix) -> Unit) : SondeDecoder {
    private val d = Rs41Decoder(onFix)
    override fun push(x: Float) = d.push(x)
    override val syncs get() = d.syncs
    override val frames get() = d.frames
    override val note get() = ""
    val rsCalibrated get() = d.rsCalibrated
    val rsFixed get() = d.rsFixed
}
