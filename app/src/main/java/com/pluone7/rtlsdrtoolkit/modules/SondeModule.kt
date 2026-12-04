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
    private var type by mutableStateOf("RS41")
    private var dec: SondeDecoder? = null
    private var hostRef: HostApi? = null

    private fun tune() {
        val h = hostRef ?: return
        val f = (freq.toDoubleOrNull() ?: return) * 1e6
        h.configure((f - 100_000).toLong(), 1_200_000)
        val sink = { fix: SondeFix -> track = (track + fix).takeLast(2000) }
        val d: SondeDecoder = when (type) {
            "DFM" -> DfmDecoder(sink)
            "M10" -> M10Decoder(sink)
            else -> Rs41Adapter(sink)
        }
        dec = d
        rx = Receiver(Demod.DATA, 1_200_000, -100_000.0) { a, n -> for (i in 0 until n) d.push(a[i]) }
    }
    override fun onSelected(host: HostApi) { hostRef = host; tune(); host.postStatus("Radiosonde: find the sonde frequency with the Scanner on 400-406 MHz (peaks 10 kHz wide), then tune here.") }
    override fun onStart(host: HostApi) { hostRef = host; tune() }
    override fun onStop() { rx = null }
    override fun onIq(buf: ByteArray, len: Int) { rx?.let { it.process(buf, len); level = it.rfDb.toFloat(); syncs = dec?.syncs ?: 0; rsInfo = dec?.let { if (it !is Rs41Adapter) it.note else if (it.rsCalibrated) "Reed-Solomon active, ${it.rsFixed} bytes repaired" else "Reed-Solomon waiting for a clean frame to calibrate" } ?: "" } }

    @Composable
    override fun Content(host: HostApi) {
        Text("$type radiosonde: ${track.size} positions, $syncs frame syncs", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (ty in listOf("RS41", "DFM", "M10")) FilterChip(type == ty, { type = ty; tune() }, { Text(ty) })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(freq, { freq = it }, label = { Text("MHz (400-406)") }, singleLine = true, modifier = Modifier.weight(1f))
            Button(onClick = { tune() }) { Text("Tune") }
        }
        Text("Signal ${"%.0f".format(level)} dBFS", style = MaterialTheme.typography.bodySmall)
        track.lastOrNull()?.let {
            Text("${it.serial.ifEmpty { "?" }}  frame ${it.frame}\n%.5f, %.5f   alt %.0f m   ground speed %.1f m/s   %d sats".format(it.lat, it.lon, it.altM, it.speedMs, it.sats),
                style = MaterialTheme.typography.titleSmall)
        }
        GeoPlot(track.takeLast(300).map { GeoPoint(it.lat, it.lon) })
        Text("$rsInfo. Reed-Solomon parameters self-calibrate on a clean frame; untested against a real sonde.",
            style = MaterialTheme.typography.bodySmall)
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
